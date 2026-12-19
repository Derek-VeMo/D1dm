package com.example.domain.model

enum class SearchEngineOption(
    val id: String,
    val displayName: String,
    val searchTemplate: String,
    val homeUrl: String
) {
    DUCKDUCKGO(
        id = "duckduckgo",
        displayName = "DuckDuckGo",
        searchTemplate = "https://duckduckgo.com/?q=%s",
        homeUrl = "https://duckduckgo.com/"
    ),
    GOOGLE(
        id = "google",
        displayName = "Google",
        searchTemplate = "https://www.google.com/search?q=%s",
        homeUrl = "https://www.google.com/"
    ),
    BRAVE(
        id = "brave",
        displayName = "Brave Search",
        searchTemplate = "https://search.brave.com/search?q=%s",
        homeUrl = "https://search.brave.com/"
    ),
    BING(
        id = "bing",
        displayName = "Bing",
        searchTemplate = "https://www.bing.com/search?q=%s",
        homeUrl = "https://www.bing.com/"
    ),
    STARTPAGE(
        id = "startpage",
        displayName = "Startpage",
        searchTemplate = "https://www.startpage.com/do/search?q=%s",
        homeUrl = "https://www.startpage.com/"
    );

    companion object {
        fun fromId(id: String?): SearchEngineOption =
            entries.firstOrNull { it.id == id } ?: DUCKDUCKGO
    }
}

enum class ThemeMode(val id: String, val displayName: String) {
    SYSTEM("system", "Sistema"),
    LIGHT("light", "Claro"),
    DARK("dark", "Oscuro");

    companion object {
        fun fromId(id: String?): ThemeMode =
            entries.firstOrNull { it.id == id } ?: SYSTEM
    }
}

/**
 * Intensity of third-party blocking, inspired by uBlock Origin's blocking modes.
 * [EASY] only applies the downloaded filter lists (current behavior). [MEDIUM] also
 * blocks third-party scripts and iframes everywhere. [HARD] blocks all third-party
 * content except explicitly allowlisted hosts.
 */
enum class BlockingStrengthMode(
    val id: String,
    val displayName: String,
    val description: String
) {
    EASY(
        id = "easy",
        displayName = "Fácil",
        description = "Bloquea anuncios y rastreadores conocidos mediante las listas de filtros."
    ),
    MEDIUM(
        id = "medium",
        displayName = "Medio",
        description = "Además bloquea scripts y marcos (iframes) de terceros en todas las webs."
    ),
    HARD(
        id = "hard",
        displayName = "Difícil",
        description = "Bloquea todo el contenido de terceros salvo lo permitido. Máxima privacidad; puede romper algunas webs."
    );

    companion object {
        fun fromId(id: String?): BlockingStrengthMode =
            entries.firstOrNull { it.id == id } ?: EASY
    }
}

enum class OmnibarPosition(val id: String, val displayName: String) {
    BOTTOM("bottom", "Inferior (una mano)"),
    TOP("top", "Superior (clásica)");

    companion object {
        fun fromId(id: String?): OmnibarPosition =
            entries.firstOrNull { it.id == id } ?: BOTTOM
    }
}

enum class AdBlockBackendKind(val displayName: String) {
    NATIVE_RUST("Nativo adblock-rust (JNI)"),
    KOTLIN_FALLBACK("Respaldo Kotlin optimizado")
}

enum class MediaDetectionSource(val label: String) {
    NETWORK("Red"),
    PLAYER_HOOK("Reproductor"),
    JSON_EXTRACTOR("Extractor JSON"),
    YOUTUBE_EXTRACTOR("YouTube")
}

data class AppSettings(
    val searchEngine: SearchEngineOption = SearchEngineOption.DUCKDUCKGO,
    val maxConnections: Int = 8,
    val maxConcurrentDownloads: Int = 2,
    val speedLimitKBps: Int = 0,
    val wifiOnlyDefault: Boolean = false,
    val adBlockEnabled: Boolean = true,
    val blockPopups: Boolean = true,
    val blockingStrength: BlockingStrengthMode = BlockingStrengthMode.EASY,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val githubToken: String = "",
    val customAdBlockRules: String = "",
    val omnibarPosition: OmnibarPosition = OmnibarPosition.BOTTOM,
    val incognitoAllowMediaThirdPartyCookies: Boolean = true,
    val autoDetectJsonMedia: Boolean = true
)

data class BrowserTab(
    val id: String,
    val title: String,
    val url: String,
    val isIncognito: Boolean = false,
    val isDesktopMode: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val parentTabId: String? = null
)

data class BookmarkItem(
    val id: Long = 0,
    val title: String,
    val url: String,
    val createdAt: Long = System.currentTimeMillis()
)

data class HistoryItem(
    val id: Long = 0,
    val title: String,
    val url: String,
    val visitedAt: Long = System.currentTimeMillis()
)

data class PasswordItem(
    val id: Long = 0,
    val siteName: String,
    val url: String,
    val username: String,
    val password: String,
    val notes: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

data class StreamVariant(
    val label: String,
    val url: String,
    val bandwidth: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val codecs: String? = null,
    val isAudioOnly: Boolean = false,
    val audioUrl: String? = null,
    val sizeBytes: Long = -1L,
    val formatOverride: StreamFormat? = null,
    val mimeType: String? = null,
    val headers: Map<String, String> = emptyMap()
)

data class SubtitleTrack(
    val label: String,
    val languageCode: String,
    val url: String,
    val mimeType: String = "text/vtt"
)

enum class DownloadContainer(
    val label: String,
    val extension: String,
    val mimeType: String
) {
    MP4("MP4 (Video)", "mp4", "video/mp4"),
    M4A("M4A (Audio)", "m4a", "audio/mp4")
}

data class MediaCandidate(
    val id: String,
    val url: String,
    val title: String,
    val mimeType: String,
    val sizeBytes: Long = -1L,
    val format: StreamFormat = StreamFormat.DIRECT,
    val sourcePageUrl: String = "",
    val headers: Map<String, String> = emptyMap(),
    val variants: List<StreamVariant> = emptyList(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val durationSec: Double = 0.0,
    val width: Int = 0,
    val height: Int = 0,
    val isPlaying: Boolean = false,
    val isShortOrGif: Boolean = false,
    val author: String = "",
    val source: MediaDetectionSource = MediaDetectionSource.NETWORK,
    val canonicalKey: String = "",
    val detectedAt: Long = System.currentTimeMillis()
) {
    val qualityBadge: String?
        get() = when {
            height > 0 -> "${height}p"
            variants.isNotEmpty() -> variants.firstOrNull { it.height > 0 }?.let { "${it.height}p+" }
            else -> null
        }

    val durationBadge: String?
        get() {
            if (durationSec <= 0.0) return null
            val totalSec = durationSec.toInt()
            val h = totalSec / 3600
            val m = (totalSec % 3600) / 60
            val s = totalSec % 60
            return if (h > 0) {
                String.format("%d:%02d:%02d", h, m, s)
            } else {
                String.format("%d:%02d", m, s)
            }
        }
}
