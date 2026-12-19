package com.example.engine.browser

enum class FilterListId(
    val id: String,
    val title: String,
    val description: String,
    val downloadUrl: String,
    val licenseName: String,
    val defaultEnabled: Boolean
) {
    EASYLIST(
        id = "easylist",
        title = "EasyList",
        description = "Reglas principales de red y ocultación cosmética de anuncios web.",
        downloadUrl = "https://easylist.to/easylist/easylist.txt",
        licenseName = "GPL-3.0 / CC BY-SA 3.0",
        defaultEnabled = true
    ),
    EASYPRIVACY(
        id = "easyprivacy",
        title = "EasyPrivacy",
        description = "Bloqueo de rastreadores, píxeles de seguimiento y telemetría.",
        downloadUrl = "https://easylist.to/easylist/easyprivacy.txt",
        licenseName = "GPL-3.0 / CC BY-SA 3.0",
        defaultEnabled = true
    ),
    UBLOCK_FILTERS(
        id = "ublock_filters",
        title = "uBlock Origin Filters",
        description = "Scriptlets anti-popunder, defensas anti-adblock y filtros de video.",
        downloadUrl = "https://ublockorigin.github.io/uAssets/filters/filters.txt",
        licenseName = "GPL-3.0",
        defaultEnabled = true
    ),
    BRAVE_SHIELDS(
        id = "brave_shields",
        title = "Brave Unbreak & Shields",
        description = "Reglas de compatibilidad y refuerzo inspiradas en brave-core.",
        downloadUrl = "https://raw.githubusercontent.com/brave/adblock-lists/master/brave-unbreak.txt",
        licenseName = "MPL-2.0",
        defaultEnabled = true
    ),
    UBLOCK_QUICK_FIXES(
        id = "ublock_quick_fixes",
        title = "uBlock Quick Fixes",
        description = "Parches rápidos contra anuncios en streaming, YouTube y reproductores.",
        downloadUrl = "https://ublockorigin.github.io/uAssets/filters/quick-fixes.txt",
        licenseName = "GPL-3.0",
        defaultEnabled = true
    ),
    PETER_LOWE(
        id = "peter_lowe",
        title = "Peter Lowe Hosts",
        description = "Lista compacta de servidores de anuncios y rastreo estilo 1DM/Brave.",
        downloadUrl = "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext",
        licenseName = "ISC",
        defaultEnabled = true
    ),
    SPANISH_REGIONAL(
        id = "spanish_regional",
        title = "EasyList Español",
        description = "Filtros regionales adicionales para portales y sitios en español.",
        downloadUrl = "https://easylist-downloads.adblockplus.org/easylistspanish.txt",
        licenseName = "GPL-3.0 / CC BY-SA 3.0",
        defaultEnabled = false
    ),
    ANTI_CIRCUMVENTION(
        id = "anti_circumvention",
        title = "ABP Anti-Circumvention",
        description = "Bloquea anuncios de circunvención que evaden a los bloqueadores (eyeo/ABP).",
        downloadUrl = "https://gitlab.com/eyeo/anti-cv/abp-filters-anti-cv/-/raw/master/english.txt",
        licenseName = "GPL-3.0",
        defaultEnabled = true
    ),
    UBLOCK_BADWARE(
        id = "ublock_badware",
        title = "uBlock Badware Risks",
        description = "Avisa y bloquea sitios que instalan adware/crapware/malware o roban credenciales.",
        downloadUrl = "https://ublockorigin.github.io/uAssets/filters/badware.txt",
        licenseName = "GPL-3.0",
        defaultEnabled = true
    ),
    FANBOY_ANNOYANCES(
        id = "fanboy_annoyances",
        title = "Fanboy Annoyances & Pop-ups",
        description = "Elimina overlays molestos, pop-ups de cookies, widgets flotantes y desvíos intrusivos.",
        downloadUrl = "https://easylist-downloads.adblockplus.org/fanboy-annoyance.txt",
        licenseName = "GPL-3.0 / CC BY-SA 3.0",
        defaultEnabled = false
    );

    companion object {
        fun fromId(id: String): FilterListId? = entries.firstOrNull { it.id == id }
    }
}

data class FilterListState(
    val id: FilterListId,
    val enabled: Boolean,
    val ruleCount: Int = 0,
    val lastUpdatedMs: Long = 0L,
    val isUpdating: Boolean = false,
    val lastError: String? = null
)

data class EngineRuleStats(
    val networkRules: Int = 0,
    val cosmeticRules: Int = 0,
    val scriptletRules: Int = 0,
    val cspRules: Int = 0
) {
    val totalRules: Int get() = networkRules + cosmeticRules + scriptletRules + cspRules
}
