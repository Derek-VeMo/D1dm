package com.example.engine.browser

import com.example.domain.model.AdBlockBackendKind
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Contract shared by the native Brave `adblock-rust` JNI engine and the optimized Kotlin fallback
 * so the browser transparently upgrades to native Rust speed whenever `libd1dm_adblock_jni.so`
 * is bundled in the APK.
 */
interface AdBlockNativeBackend {
    val backendKind: AdBlockBackendKind
    val isAvailable: Boolean

    fun loadFromCache(cacheFile: File): Boolean
    fun compileAndCache(rawRules: List<String>, cacheFile: File?): Boolean
    fun checkRequest(requestUrl: String, sourceUrl: String, resourceType: RequestResourceType): AdBlockDecision?
    fun getCosmeticCss(pageUrl: String): String?
    fun getScriptletJs(pageUrl: String): String?
}

/**
 * Thread-safe JNI wrapper around Brave's `adblock-rust` crate (`native/adblock_jni`).
 * Loads `d1dm_adblock_jni` lazily and degrades cleanly without crashing when the native `.so`
 * binaries have not yet been built for the current ABI.
 */
class NativeAdBlockEngine : AdBlockNativeBackend {

    private val lock = ReentrantReadWriteLock()

    @Volatile
    private var enginePtr: Long = 0L

    override val isAvailable: Boolean = nativeLibraryLoaded

    override val backendKind: AdBlockBackendKind
        get() = if (isAvailable && enginePtr != 0L) {
            AdBlockBackendKind.NATIVE_RUST
        } else {
            AdBlockBackendKind.KOTLIN_FALLBACK
        }

    override fun loadFromCache(cacheFile: File): Boolean {
        if (!isAvailable || !cacheFile.exists()) return false
        val fileLen = cacheFile.length()
        if (fileLen <= 0L || fileLen > MAX_CACHE_FILE_BYTES) return false
        return runCatching {
            val bytes = cacheFile.readBytes()
            val ptr = nativeDeserialize(bytes)
            if (ptr == 0L) return@runCatching false
            swapPointer(ptr)
            true
        }.getOrDefault(false)
    }

    override fun compileAndCache(rawRules: List<String>, cacheFile: File?): Boolean {
        if (!isAvailable) return false
        return runCatching {
            val joined = buildString(minOf(rawRules.size * 32, 4 * 1024 * 1024)) {
                var first = true
                for (line in rawRules) {
                    if (line.isBlank()) continue
                    if (!first) append('\n')
                    append(line)
                    first = false
                }
            }
            if (joined.isEmpty()) return@runCatching false
            val ptr = nativeCreateFromRules(joined)
            if (ptr == 0L) return@runCatching false
            if (cacheFile != null) {
                runCatching {
                    val serialized = nativeSerialize(ptr)
                    if (serialized != null && serialized.isNotEmpty() && serialized.size <= MAX_CACHE_FILE_BYTES) {
                        cacheFile.parentFile?.mkdirs()
                        val tmp = File(cacheFile.parentFile, "${cacheFile.name}.tmp")
                        tmp.writeBytes(serialized)
                        if (cacheFile.exists()) cacheFile.delete()
                        if (!tmp.renameTo(cacheFile)) {
                            tmp.copyTo(cacheFile, overwrite = true)
                            tmp.delete()
                        }
                    }
                }
            }
            swapPointer(ptr)
            true
        }.getOrDefault(false)
    }

    override fun checkRequest(
        requestUrl: String,
        sourceUrl: String,
        resourceType: RequestResourceType
    ): AdBlockDecision? {
        if (!isAvailable) return null
        val typeName = when (resourceType) {
            RequestResourceType.DOCUMENT -> "document"
            RequestResourceType.SUBDOCUMENT -> "sub_frame"
            RequestResourceType.SCRIPT -> "script"
            RequestResourceType.XHR -> "xmlhttprequest"
            RequestResourceType.IMAGE -> "image"
            RequestResourceType.MEDIA -> "media"
            RequestResourceType.STYLESHEET -> "stylesheet"
            RequestResourceType.PING -> "ping"
            RequestResourceType.POPUP -> "popup"
            RequestResourceType.OTHER -> "other"
        }
        return try {
            lock.read {
                val ptr = enginePtr
                if (ptr == 0L) return@read null
                val matched = nativeCheckNetworkRequest(ptr, requestUrl, sourceUrl, typeName)
                if (!matched) {
                    null
                } else {
                    AdBlockDecision(
                        blocked = true,
                        matchedRule = "[adblock-rust] $typeName",
                        category = when (resourceType) {
                            RequestResourceType.POPUP -> BlockCategory.POPUP_REDIRECT
                            RequestResourceType.PING -> BlockCategory.TRACKER
                            else -> BlockCategory.AD
                        }
                    )
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun getCosmeticCss(pageUrl: String): String? {
        if (!isAvailable) return null
        return try {
            lock.read {
                val ptr = enginePtr
                if (ptr == 0L) {
                    null
                } else {
                    nativeGetCosmeticCss(ptr, pageUrl)
                        ?.takeIf { it.isNotBlank() && it.length <= MAX_COSMETIC_CSS_CHARS }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun getScriptletJs(pageUrl: String): String? {
        if (!isAvailable) return null
        return try {
            lock.read {
                val ptr = enginePtr
                if (ptr == 0L) {
                    null
                } else {
                    nativeGetScriptletJs(ptr, pageUrl)
                        ?.takeIf { it.isNotBlank() && it.length <= MAX_SCRIPTLET_JS_CHARS }
                }
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun destroy() {
        swapPointer(0L)
    }

    private fun swapPointer(nextPtr: Long) {
        val oldPtr = lock.write {
            val prev = enginePtr
            enginePtr = nextPtr
            prev
        }
        if (oldPtr != 0L && isAvailable) {
            runCatching { nativeDestroy(oldPtr) }
        }
    }

    private external fun nativeCreateFromRules(rulesText: String): Long
    private external fun nativeDeserialize(bytes: ByteArray): Long
    private external fun nativeSerialize(enginePtr: Long): ByteArray?
    private external fun nativeCheckNetworkRequest(
        enginePtr: Long,
        url: String,
        sourceUrl: String,
        requestType: String
    ): Boolean
    private external fun nativeGetCosmeticCss(enginePtr: Long, pageUrl: String): String?
    private external fun nativeGetScriptletJs(enginePtr: Long, pageUrl: String): String?
    private external fun nativeDestroy(enginePtr: Long)

    companion object {
        const val CACHE_VERSION_FILE = "adblock_rust_engine_v1.dat"
        private const val LIB_NAME = "d1dm_adblock_jni"
        private const val MAX_CACHE_FILE_BYTES = 64L * 1024L * 1024L
        private const val MAX_COSMETIC_CSS_CHARS = 256 * 1024
        private const val MAX_SCRIPTLET_JS_CHARS = 256 * 1024

        val nativeLibraryLoaded: Boolean = try {
            System.loadLibrary(LIB_NAME)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
