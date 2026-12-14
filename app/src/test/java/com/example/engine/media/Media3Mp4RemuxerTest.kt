package com.example.engine.media

import android.media.MediaCodec
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.muxer.Mp4Muxer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Media3Mp4RemuxerTest {

    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("d1dm_remux_test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun remuxMp4Files_preservesBFramePtsAndProducesPlayableMp4() {
        val videoSrc = File(tempDir, "video_only.mp4")
        val audioSrc = File(tempDir, "audio_only.mp4")
        val outputFile = File(tempDir, "merged.mp4")

        // Valid 1280x720 H.264 Baseline Annex-B SPS & PPS NAL units
        val sps = byteArrayOf(
            0x00, 0x00, 0x00, 0x01, 0x67, 0x42, 0xC0.toByte(), 0x1F,
            0xF4.toByte(), 0x02, 0x80.toByte(), 0x2D, 0xC8.toByte()
        )
        val pps = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x68, 0xCE.toByte(), 0x3C, 0x80.toByte())
        val videoFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_H264)
            .setWidth(1280)
            .setHeight(720)
            .setInitializationData(listOf(sps, pps))
            .build()

        // Write video MP4 with B-frame reordering: IDR at pts=66_667us followed by B-frames at 0us and 33_333us
        FileOutputStream(videoSrc).use { fos ->
            val muxer = Mp4Muxer.Builder(fos).build()
            val trackIdx = muxer.addTrack(0, videoFormat)
            val info = MediaCodec.BufferInfo()

            val idr = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x65, 0x88.toByte(), 0x84.toByte(), 0x21)
            val nonIdr = byteArrayOf(0x00, 0x00, 0x00, 0x01, 0x41, 0x9A.toByte(), 0x22, 0x11)

            val frames = listOf(
                Triple(idr, 66_667L, MediaCodec.BUFFER_FLAG_KEY_FRAME),
                Triple(nonIdr, 0L, 0),
                Triple(nonIdr, 33_333L, 0),
                Triple(nonIdr, 100_000L, 0)
            )
            frames.forEach { (data, pts, flags) ->
                info.set(0, data.size, pts, flags)
                muxer.writeSampleData(trackIdx, ByteBuffer.wrap(data), info)
            }
            muxer.close()
        }

        val aacConfig = byteArrayOf(0x12, 0x10) // AAC-LC 44100Hz Stereo AudioSpecificConfig
        val audioFormat = Format.Builder()
            .setSampleMimeType(MimeTypes.AUDIO_AAC)
            .setChannelCount(2)
            .setSampleRate(44100)
            .setInitializationData(listOf(aacConfig))
            .build()

        FileOutputStream(audioSrc).use { fos ->
            val muxer = Mp4Muxer.Builder(fos).build()
            val trackIdx = muxer.addTrack(0, audioFormat)
            val info = MediaCodec.BufferInfo()
            val aacFrame = byteArrayOf(0x21, 0x10, 0x04, 0x60, 0x8C.toByte(), 0x1C)
            for (i in 0 until 5) {
                info.set(0, aacFrame.size, i * 23_219L, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                muxer.writeSampleData(trackIdx, ByteBuffer.wrap(aacFrame), info)
            }
            muxer.close()
        }

        val ok = Media3Mp4Remuxer.remuxMp4Files(
            primaryFile = videoSrc,
            secondaryAudioFile = audioSrc,
            outputFile = outputFile
        )
        assertTrue("Remuxer should succeed", ok)
        assertTrue("Merged MP4 must be non-empty", outputFile.exists() && outputFile.length() > 0L)

        // Verify output MP4 is readable by Media3 Mp4Extractor and B-frame PTS values are NOT collapsed to 0
        val extractedVideoPts = mutableListOf<Long>()
        val extractedAudioPts = mutableListOf<Long>()
        var foundVideoFormat: Format? = null
        var foundAudioFormat: Format? = null

        val bytes = outputFile.readBytes()
        val byteReader = object : DataReader {
            var pos = 0
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (pos >= bytes.size) return C.RESULT_END_OF_INPUT
                val count = minOf(length, bytes.size - pos)
                System.arraycopy(bytes, pos, buffer, offset, count)
                pos += count
                return count
            }
        }

        val extractor = Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, 0)
        var input: ExtractorInput = DefaultExtractorInput(byteReader, 0L, bytes.size.toLong())
        assertTrue("Output MP4 must sniff cleanly", extractor.sniff(input))

        byteReader.pos = 0
        input = DefaultExtractorInput(byteReader, 0L, bytes.size.toLong())

        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
                override fun format(format: Format) {
                    if (type == C.TRACK_TYPE_VIDEO) foundVideoFormat = format
                    if (type == C.TRACK_TYPE_AUDIO) foundAudioFormat = format
                }

                override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                    val tmp = ByteArray(minOf(length, 4096))
                    return input.read(tmp, 0, tmp.size)
                }

                override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
                    data.skipBytes(length)
                }

                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                    if (type == C.TRACK_TYPE_VIDEO) extractedVideoPts.add(timeUs)
                    if (type == C.TRACK_TYPE_AUDIO) extractedAudioPts.add(timeUs)
                }
            }

            override fun endTracks() {}
            override fun seekMap(seekMap: SeekMap) {}
        })

        val posHolder = PositionHolder()
        var steps = 0
        while (steps++ < 500) {
            val res = extractor.read(input, posHolder)
            if (res == Extractor.RESULT_SEEK) {
                byteReader.pos = posHolder.position.toInt()
                input = DefaultExtractorInput(byteReader, posHolder.position, bytes.size.toLong())
            } else if (res == Extractor.RESULT_END_OF_INPUT) {
                break
            }
        }
        extractor.release()

        assertEquals(MimeTypes.VIDEO_H264, foundVideoFormat?.sampleMimeType)
        assertEquals(MimeTypes.AUDIO_AAC, foundAudioFormat?.sampleMimeType)
        assertEquals(4, extractedVideoPts.size)
        assertEquals(5, extractedAudioPts.size)
        assertEquals("Distinct B-frame PTS values must be preserved", 4, extractedVideoPts.distinct().size)
    }
}
