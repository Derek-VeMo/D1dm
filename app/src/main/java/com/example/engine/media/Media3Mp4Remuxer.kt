package com.example.engine.media

import android.media.MediaCodec
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.muxer.Mp4Muxer
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs

data class HlsSegmentInput(
    val file: File,
    val discontinuityBefore: Boolean = false
)

/**
 * Pure-Media3 lossless MP4 remuxer built on TsExtractor / FragmentedMp4Extractor / Mp4Extractor
 * and Mp4Muxer. Eliminates native MediaMuxer/MPEG4Writer and MediaCodec/OpenGL re-encoding,
 * preserving exact B-frame presentation timestamps (ctts) and clean ADTS->AAC framing.
 */
@OptIn(UnstableApi::class)
object Media3Mp4Remuxer {

    private data class ExtractedSample(
        val bytes: ByteArray,
        val ptsUs: Long,
        val flags: Int
    )

    private class PendingSampleBuffer {
        private var buf = ByteArray(64 * 1024)
        private var len = 0
        private var scratch = ByteArray(16 * 1024)

        fun readFromDataReader(
            reader: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            isMainPart: Boolean
        ): Int {
            if (length <= 0) return 0
            val toRead = minOf(length, scratch.size)
            val read = reader.read(scratch, 0, toRead)
            if (read == C.RESULT_END_OF_INPUT) {
                if (allowEndOfInput) return C.RESULT_END_OF_INPUT
                throw EOFException("Unexpected end of input while reading sample data")
            }
            if (read > 0 && isMainPart) {
                append(scratch, 0, read)
            }
            return read
        }

        fun readFromParsableByteArray(
            data: ParsableByteArray,
            length: Int,
            isMainPart: Boolean
        ) {
            if (length <= 0) return
            if (isMainPart) {
                ensureCapacity(len + length)
                data.readBytes(buf, len, length)
                len += length
            } else {
                data.skipBytes(length)
            }
        }

        fun commitSample(size: Int, offset: Int): ByteArray? {
            if (size <= 0 || offset < 0) {
                len = 0
                return null
            }
            val tailStart = len - offset
            val sampleStart = tailStart - size
            if (sampleStart < 0 || tailStart > len) {
                len = 0
                return null
            }
            val sample = buf.copyOfRange(sampleStart, tailStart)
            if (offset > 0) {
                System.arraycopy(buf, tailStart, buf, 0, offset)
                len = offset
            } else {
                len = 0
            }
            return sample
        }

        fun clear() {
            len = 0
        }

        private fun append(src: ByteArray, off: Int, count: Int) {
            ensureCapacity(len + count)
            System.arraycopy(src, off, buf, len, count)
            len += count
        }

        private fun ensureCapacity(required: Int) {
            if (required <= buf.size) return
            var nextCap = buf.size.coerceAtLeast(1024)
            while (nextCap < required) nextCap *= 2
            buf = buf.copyOf(nextCap)
        }
    }

    private class SeekableFilesDataReader(private val files: List<File>) : DataReader, Closeable {
        private val fileLengths = LongArray(files.size) { files[it].length() }
        private val cumStarts = LongArray(files.size)
        val totalLength: Long

        private var fileIdx = 0
        private var localOffset = 0L
        private var globalPos = 0L
        private var raf: RandomAccessFile? = null

        init {
            var acc = 0L
            for (i in files.indices) {
                cumStarts[i] = acc
                acc += fileLengths[i]
            }
            totalLength = acc
            advanceToValidFile()
        }

        fun currentFileIndex(): Int = fileIdx.coerceIn(0, (files.size - 1).coerceAtLeast(0))

        fun seekTo(position: Long) {
            closeRaf()
            val clamped = position.coerceIn(0L, totalLength)
            globalPos = clamped
            if (clamped >= totalLength || files.isEmpty()) {
                fileIdx = files.size
                localOffset = 0L
                return
            }
            var idx = 0
            for (i in files.indices) {
                val end = cumStarts[i] + fileLengths[i]
                if (clamped < end) {
                    idx = i
                    break
                }
            }
            fileIdx = idx
            localOffset = clamped - cumStarts[idx]
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (globalPos >= totalLength) return C.RESULT_END_OF_INPUT

            while (fileIdx < files.size) {
                val activeLen = fileLengths[fileIdx]
                val remaining = activeLen - localOffset
                if (remaining <= 0L) {
                    closeRaf()
                    fileIdx++
                    localOffset = 0L
                    continue
                }
                val activeRaf = raf ?: RandomAccessFile(files[fileIdx], "r").also {
                    if (localOffset > 0L) it.seek(localOffset)
                    raf = it
                }
                val toRead = minOf(length.toLong(), remaining).toInt()
                val n = activeRaf.read(buffer, offset, toRead)
                if (n > 0) {
                    localOffset += n
                    globalPos += n
                    return n
                }
                closeRaf()
                fileIdx++
                localOffset = 0L
            }
            return C.RESULT_END_OF_INPUT
        }

        private fun advanceToValidFile() {
            while (fileIdx < files.size && fileLengths[fileIdx] <= 0L) {
                fileIdx++
            }
        }

        private fun closeRaf() {
            runCatching { raf?.close() }
            raf = null
        }

        override fun close() {
            closeRaf()
        }
    }

    private class TrackCollector(
        val isVideo: Boolean,
        private val allowDiscontinuityShift: Boolean,
        private val fileIndexProvider: () -> Int,
        private val onDiscontinuityPtsShift: (fileIdx: Int, rawPtsUs: Long, prevMaxPtsUs: Long) -> Long
    ) : TrackOutput {
        var latestFormat: Format? = null
        val samples = ArrayDeque<ExtractedSample>()
        var seenFirstKeyframe = !isVideo
        var firstSamplePtsUs: Long = C.TIME_UNSET

        private val buffer = PendingSampleBuffer()
        private var lastFileIdx = -1
        private var maxRawOrAdjustedPtsUs = C.TIME_UNSET
        private var runBaseOffsetUs = 0L
        private var localResetOffsetUs = 0L
        private var switchedEpochFileIdx = -1

        override fun format(format: Format) {
            latestFormat = format
        }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int
        ): Int = buffer.readFromDataReader(
            reader = input,
            length = length,
            allowEndOfInput = allowEndOfInput,
            isMainPart = sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN
        )

        override fun sampleData(
            data: ParsableByteArray,
            length: Int,
            sampleDataPart: Int
        ) = buffer.readFromParsableByteArray(
            data = data,
            length = length,
            isMainPart = sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN
        )

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {
            val payload = buffer.commitSample(size, offset) ?: return
            if (timeUs == C.TIME_UNSET) return

            val isKeyframe = (flags and C.BUFFER_FLAG_KEY_FRAME) != 0
            if (isVideo && !seenFirstKeyframe) {
                if (!isKeyframe) return
                seenFirstKeyframe = true
            }

            val curFileIdx = fileIndexProvider()
            if (curFileIdx != lastFileIdx) {
                lastFileIdx = curFileIdx
            }

            // Handle explicit discontinuity runs and silent PTS resets (e.g. broken HLS encoders
            // resetting PTS to 0 at segment boundaries) without disturbing B-frame reordering (< 2s).
            var pts = timeUs + runBaseOffsetUs + localResetOffsetUs
            if (allowDiscontinuityShift &&
                maxRawOrAdjustedPtsUs != C.TIME_UNSET &&
                curFileIdx != switchedEpochFileIdx &&
                (pts < maxRawOrAdjustedPtsUs - 2_000_000L || pts > maxRawOrAdjustedPtsUs + 30_000_000L)
            ) {
                localResetOffsetUs = onDiscontinuityPtsShift(curFileIdx, timeUs + runBaseOffsetUs, maxRawOrAdjustedPtsUs)
                switchedEpochFileIdx = curFileIdx
                pts = timeUs + runBaseOffsetUs + localResetOffsetUs
            }

            if (maxRawOrAdjustedPtsUs == C.TIME_UNSET || pts > maxRawOrAdjustedPtsUs) {
                maxRawOrAdjustedPtsUs = pts
            }
            if (firstSamplePtsUs == C.TIME_UNSET) {
                firstSamplePtsUs = pts
            }

            val muxFlags = if (isKeyframe) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            samples.addLast(ExtractedSample(payload, pts, muxFlags))
        }

        fun resetForNextRun(nextRunBaseOffsetUs: Long) {
            buffer.clear()
            runBaseOffsetUs = nextRunBaseOffsetUs
            localResetOffsetUs = 0L
            lastFileIdx = -1
            switchedEpochFileIdx = -1
        }
    }

    private class SegmentRunSource(
        private val runs: List<List<File>>,
        private val isTs: Boolean,
        private val acceptVideo: Boolean,
        private val acceptAudio: Boolean
    ) : Closeable {
        private var runIndex = 0
        private var reader: SeekableFilesDataReader? = null
        private var extractor: Extractor? = null
        private var input: ExtractorInput? = null
        private val positionHolder = PositionHolder()
        private var eof = runs.isEmpty()

        private var timelineShiftUs = 0L
        private var maxEmittedPtsUs = C.TIME_UNSET
        private var intraRunShiftFileIdx = -1
        private var intraRunShiftUs = 0L

        private val allowDiscontinuityShift = isTs || runs.size > 1 || runs.any { it.size > 1 }

        private val videoCollector = if (acceptVideo) {
            TrackCollector(
                isVideo = true,
                allowDiscontinuityShift = allowDiscontinuityShift,
                fileIndexProvider = { reader?.currentFileIndex() ?: 0 },
                onDiscontinuityPtsShift = ::computeIntraRunShift
            )
        } else null

        private val audioCollector = if (acceptAudio) {
            TrackCollector(
                isVideo = false,
                allowDiscontinuityShift = allowDiscontinuityShift,
                fileIndexProvider = { reader?.currentFileIndex() ?: 0 },
                onDiscontinuityPtsShift = ::computeIntraRunShift
            )
        } else null

        private var videoTrackIdAssigned = -1
        private var audioTrackIdAssigned = -1
        private val discardingTrackOutput = DiscardingTrackOutput()

        private fun computeIntraRunShift(fileIdx: Int, rawPtsUs: Long, trackMaxPtsUs: Long): Long {
            if (intraRunShiftFileIdx != fileIdx) {
                intraRunShiftFileIdx = fileIdx
                val anchor = if (maxEmittedPtsUs != C.TIME_UNSET) maxEmittedPtsUs else trackMaxPtsUs
                intraRunShiftUs = (anchor + 33_333L) - rawPtsUs
            }
            return intraRunShiftUs
        }

        val videoFormat: Format? get() = videoCollector?.latestFormat
        val audioFormat: Format? get() = audioCollector?.latestFormat
        val videoQueue: ArrayDeque<ExtractedSample> get() = videoCollector?.samples ?: ArrayDeque()
        val audioQueue: ArrayDeque<ExtractedSample> get() = audioCollector?.samples ?: ArrayDeque()
        val isEof: Boolean get() = eof

        fun pumpStep(): Boolean {
            if (eof) return false
            if (extractor == null) {
                if (!openCurrentRun()) {
                    eof = true
                    return false
                }
            }

            val ext = extractor ?: return false
            val curInput = input ?: return false
            positionHolder.position = 0L
            val result = ext.read(curInput, positionHolder)

            updateMaxPts(videoCollector)
            updateMaxPts(audioCollector)

            when (result) {
                Extractor.RESULT_CONTINUE -> return true
                Extractor.RESULT_SEEK -> {
                    val activeReader = reader ?: return false
                    activeReader.seekTo(positionHolder.position)
                    input = DefaultExtractorInput(activeReader, positionHolder.position, activeReader.totalLength)
                    return true
                }
                else -> { // RESULT_END_OF_INPUT
                    closeActiveRun()
                    if (maxEmittedPtsUs != C.TIME_UNSET) {
                        timelineShiftUs = maxEmittedPtsUs + 33_333L
                    }
                    runIndex++
                    return runIndex < runs.size
                }
            }
        }

        private fun updateMaxPts(collector: TrackCollector?) {
            val last = collector?.samples?.lastOrNull() ?: return
            if (maxEmittedPtsUs == C.TIME_UNSET || last.ptsUs > maxEmittedPtsUs) {
                maxEmittedPtsUs = last.ptsUs
            }
        }

        fun popShiftedSample(fromVideo: Boolean): ExtractedSample? {
            val q = if (fromVideo) videoQueue else audioQueue
            return q.removeFirstOrNull()
        }

        private fun openCurrentRun(): Boolean {
            while (runIndex < runs.size) {
                val files = runs[runIndex].filter { it.exists() && it.length() > 0L }
                if (files.isEmpty()) {
                    runIndex++
                    continue
                }
                val r = SeekableFilesDataReader(files)
                if (r.totalLength <= 0L) {
                    r.close()
                    runIndex++
                    continue
                }

                val ext = selectExtractor(r)
                if (ext == null) {
                    r.close()
                    return false
                }

                r.seekTo(0L)
                reader = r
                extractor = ext
                input = DefaultExtractorInput(r, 0L, r.totalLength)
                videoTrackIdAssigned = -1
                audioTrackIdAssigned = -1
                intraRunShiftFileIdx = -1
                intraRunShiftUs = 0L
                videoCollector?.resetForNextRun(timelineShiftUs)
                audioCollector?.resetForNextRun(timelineShiftUs)

                ext.init(object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput {
                        return when {
                            type == C.TRACK_TYPE_VIDEO && videoCollector != null &&
                                (videoTrackIdAssigned == -1 || videoTrackIdAssigned == id) -> {
                                videoTrackIdAssigned = id
                                videoCollector
                            }
                            type == C.TRACK_TYPE_AUDIO && audioCollector != null &&
                                (audioTrackIdAssigned == -1 || audioTrackIdAssigned == id) -> {
                                audioTrackIdAssigned = id
                                audioCollector
                            }
                            else -> discardingTrackOutput
                        }
                    }

                    override fun endTracks() {}
                    override fun seekMap(seekMap: SeekMap) {}
                })
                return true
            }
            return false
        }

        private fun selectExtractor(r: SeekableFilesDataReader): Extractor? {
            if (isTs) {
                return TsExtractor(
                    TsExtractor.MODE_HLS,
                    TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET),
                    DefaultTsPayloadReaderFactory(),
                    TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES
                )
            }
            val probeInput = DefaultExtractorInput(r, 0L, r.totalLength)
            val fmp4 = FragmentedMp4Extractor(SubtitleParser.Factory.UNSUPPORTED, 0)
            if (runCatching { fmp4.sniff(probeInput) }.getOrDefault(false)) {
                return fmp4
            }
            fmp4.release()

            r.seekTo(0L)
            val mp4Input = DefaultExtractorInput(r, 0L, r.totalLength)
            val mp4 = Mp4Extractor(SubtitleParser.Factory.UNSUPPORTED, 0)
            if (runCatching { mp4.sniff(mp4Input) }.getOrDefault(false)) {
                return mp4
            }
            mp4.release()
            return null
        }

        private fun closeActiveRun() {
            runCatching { extractor?.release() }
            extractor = null
            input = null
            runCatching { reader?.close() }
            reader = null
        }

        override fun close() {
            closeActiveRun()
        }
    }

    fun remuxMp4Files(
        primaryFile: File,
        secondaryAudioFile: File?,
        outputFile: File
    ): Boolean {
        if (!primaryFile.exists() || primaryFile.length() == 0L) return false
        val hasSeparateAudio = secondaryAudioFile != null && secondaryAudioFile.exists() && secondaryAudioFile.length() > 0L

        val primarySource = SegmentRunSource(
            runs = listOf(listOf(primaryFile)),
            isTs = false,
            acceptVideo = true,
            acceptAudio = !hasSeparateAudio
        )
        val separateAudioSource = if (hasSeparateAudio) {
            SegmentRunSource(
                runs = listOf(listOf(secondaryAudioFile!!)),
                isTs = false,
                acceptVideo = false,
                acceptAudio = true
            )
        } else null

        return remuxSources(primarySource, separateAudioSource, outputFile)
    }

    fun remuxTsSegments(
        videoSegments: List<HlsSegmentInput>,
        audioSegments: List<HlsSegmentInput>?,
        outputFile: File
    ): Boolean {
        if (videoSegments.isEmpty()) return false
        val hasSeparateAudio = !audioSegments.isNullOrEmpty()

        val videoRuns = splitRuns(videoSegments)
        val audioRuns = audioSegments?.let { splitRuns(it) }

        // Note: discontinuity splits into runs. If > 1 run exists, pump per run cleanly via continuous extractor if same codec.
        // We normalize each run smoothly inside remuxSources; for multi-run discontinuities, keep per-run shift.
        val primarySource = SegmentRunSource(
            runs = videoRuns,
            isTs = true,
            acceptVideo = true,
            acceptAudio = true
        )
        val separateAudioSource = if (hasSeparateAudio && audioRuns != null) {
            SegmentRunSource(
                runs = audioRuns,
                isTs = true,
                acceptVideo = false,
                acceptAudio = true
            )
        } else null

        return remuxSources(primarySource, separateAudioSource, outputFile)
    }

    private fun splitRuns(segments: List<HlsSegmentInput>): List<List<File>> {
        if (segments.isEmpty()) return emptyList()
        val runs = mutableListOf<MutableList<File>>()
        for (seg in segments) {
            if (runs.isEmpty() || seg.discontinuityBefore) {
                runs.add(mutableListOf(seg.file))
            } else {
                runs.last().add(seg.file)
            }
        }
        return runs
    }

    private fun isSupportedVideoFormat(fmt: Format?): Boolean {
        if (fmt == null) return false
        val mime = fmt.sampleMimeType ?: return false
        if (!Mp4Muxer.SUPPORTED_VIDEO_SAMPLE_MIME_TYPES.contains(mime)) return false
        return when (mime) {
            MimeTypes.VIDEO_H264 -> fmt.initializationData.size >= 2 &&
                fmt.initializationData[0].isNotEmpty() &&
                fmt.initializationData[1].isNotEmpty()
            MimeTypes.VIDEO_H265,
            MimeTypes.VIDEO_VP9,
            MimeTypes.VIDEO_AV1 -> fmt.initializationData.isNotEmpty() &&
                fmt.initializationData[0].isNotEmpty()
            else -> true
        }
    }

    private fun isSupportedAudioFormat(fmt: Format?): Boolean {
        if (fmt == null) return false
        val mime = fmt.sampleMimeType ?: return false
        if (!Mp4Muxer.SUPPORTED_AUDIO_SAMPLE_MIME_TYPES.contains(mime)) return false
        return when (mime) {
            MimeTypes.AUDIO_AAC -> fmt.initializationData.isNotEmpty() && fmt.initializationData[0].isNotEmpty()
            else -> true
        }
    }

    private fun remuxSources(
        primarySource: SegmentRunSource,
        separateAudioSource: SegmentRunSource?,
        outputFile: File
    ): Boolean {
        var muxer: Mp4Muxer? = null
        var succeeded = false
        try {
            // Pump initial packets until we discover formats and have >= 16 video samples (covering first B-frame GOP)
            var safetySteps = 0
            while (!primarySource.isEof &&
                (primarySource.videoQueue.size < 16 || (separateAudioSource == null && primarySource.audioQueue.isEmpty())) &&
                safetySteps < 2000
            ) {
                if (!primarySource.pumpStep()) break
                safetySteps++
                if (primarySource.videoQueue.size >= 16 && (separateAudioSource != null || primarySource.audioQueue.isNotEmpty())) {
                    break
                }
            }

            if (separateAudioSource != null) {
                var audioSteps = 0
                while (!separateAudioSource.isEof && separateAudioSource.audioQueue.isEmpty() && audioSteps < 1000) {
                    if (!separateAudioSource.pumpStep()) break
                    audioSteps++
                }
            }

            val vFmt = primarySource.videoFormat?.takeIf { primarySource.videoQueue.isNotEmpty() }
            val audioHolder = separateAudioSource ?: primarySource
            val aFmt = audioHolder.audioFormat?.takeIf { audioHolder.audioQueue.isNotEmpty() }

            if (vFmt != null && !isSupportedVideoFormat(vFmt)) return false
            if (aFmt != null && !isSupportedAudioFormat(aFmt)) return false
            if (vFmt == null && aFmt == null) return false

            val minVideoInitialPts = primarySource.videoQueue.minOfOrNull { it.ptsUs }
            // Align leading audio to minimum initial video PTS if on the same clock
            if (minVideoInitialPts != null && aFmt != null) {
                val firstAudioPts = audioHolder.audioQueue.firstOrNull()?.ptsUs
                if (firstAudioPts != null && abs(minVideoInitialPts - firstAudioPts) <= 5_000_000L) {
                    while (audioHolder.audioQueue.isNotEmpty() &&
                        audioHolder.audioQueue.first().ptsUs < minVideoInitialPts - 50_000L
                    ) {
                        audioHolder.audioQueue.removeFirst()
                        if (audioHolder.audioQueue.isEmpty() && !audioHolder.isEof) {
                            audioHolder.pumpStep()
                        }
                    }
                }
            }

            val updatedAudioFmt = if (audioHolder.audioQueue.isNotEmpty()) aFmt else null
            val minVideoPtsFinal = primarySource.videoQueue.minOfOrNull { it.ptsUs }
            val minAudioPtsFinal = audioHolder.audioQueue.minOfOrNull { it.ptsUs }

            val (videoBasePtsUs, audioBasePtsUs) = if (
                minVideoPtsFinal != null &&
                minAudioPtsFinal != null &&
                abs(minVideoPtsFinal - minAudioPtsFinal) <= 5_000_000L
            ) {
                val sharedBase = minOf(minVideoPtsFinal, minAudioPtsFinal)
                sharedBase to sharedBase
            } else {
                (minVideoPtsFinal ?: minAudioPtsFinal ?: 0L) to
                    (minAudioPtsFinal ?: minVideoPtsFinal ?: 0L)
            }

            outputFile.parentFile?.mkdirs()
            if (outputFile.exists()) outputFile.delete()

            val fos = FileOutputStream(outputFile)
            val createdMuxer = Mp4Muxer.Builder(fos)
                .setSampleCopyingEnabled(false)
                .setSampleBatchingEnabled(false)
                .setAttemptStreamableOutputEnabled(true)
                .build()
            muxer = createdMuxer

            val videoTrackIdx = if (vFmt != null) createdMuxer.addTrack(0, vFmt) else -1
            val audioTrackIdx = if (updatedAudioFmt != null) createdMuxer.addTrack(1, updatedAudioFmt) else -1

            val bufferInfo = MediaCodec.BufferInfo()
            var writtenCount = 0

            while (true) {
                if (videoTrackIdx != -1) {
                    while (primarySource.videoQueue.isEmpty() && !primarySource.isEof) {
                        if (!primarySource.pumpStep()) break
                    }
                }
                if (audioTrackIdx != -1) {
                    while (audioHolder.audioQueue.isEmpty() && !audioHolder.isEof) {
                        if (!audioHolder.pumpStep()) break
                    }
                }

                val hasV = videoTrackIdx != -1 && primarySource.videoQueue.isNotEmpty()
                val hasA = audioTrackIdx != -1 && audioHolder.audioQueue.isNotEmpty()
                if (!hasV && !hasA) break

                val writeVideoNext = when {
                    hasV && !hasA -> true
                    !hasV && hasA -> false
                    else -> {
                        val vTime = (primarySource.videoQueue.first().ptsUs - videoBasePtsUs).coerceAtLeast(0L)
                        val aTime = (audioHolder.audioQueue.first().ptsUs - audioBasePtsUs).coerceAtLeast(0L)
                        vTime <= aTime
                    }
                }

                if (writeVideoNext) {
                    val sample = primarySource.popShiftedSample(fromVideo = true) ?: continue
                    val ptsUs = (sample.ptsUs - videoBasePtsUs).coerceAtLeast(0L)
                    bufferInfo.set(0, sample.bytes.size, ptsUs, sample.flags)
                    createdMuxer.writeSampleData(videoTrackIdx, ByteBuffer.wrap(sample.bytes), bufferInfo)
                    writtenCount++
                } else {
                    val sample = audioHolder.popShiftedSample(fromVideo = false) ?: continue
                    val ptsUs = (sample.ptsUs - audioBasePtsUs).coerceAtLeast(0L)
                    bufferInfo.set(0, sample.bytes.size, ptsUs, sample.flags)
                    createdMuxer.writeSampleData(audioTrackIdx, ByteBuffer.wrap(sample.bytes), bufferInfo)
                    writtenCount++
                }
            }

            if (writtenCount <= 0) {
                succeeded = false
                return false
            }

            createdMuxer.close()
            muxer = null
            succeeded = outputFile.exists() && outputFile.length() > 0L
            return succeeded
        } catch (_: Exception) {
            succeeded = false
            return false
        } finally {
            runCatching { muxer?.close() }
            runCatching { primarySource.close() }
            runCatching { separateAudioSource?.close() }
            if (!succeeded && outputFile.exists()) {
                outputFile.delete()
            }
        }
    }
}
