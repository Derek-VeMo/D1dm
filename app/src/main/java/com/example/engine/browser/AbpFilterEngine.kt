package com.example.engine.browser

import com.example.domain.model.BlockingStrengthMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class RequestResourceType(val label: String) {
    DOCUMENT("Documento"),
    SUBDOCUMENT("Iframe"),
    SCRIPT("Script"),
    XHR("XHR / Fetch"),
    IMAGE("Imagen"),
    MEDIA("Media"),
    STYLESHEET("CSS"),
    PING("Beacon / Ping"),
    POPUP("Pop-up / Redirect"),
    OTHER("Recurso")
}

enum class BlockCategory(val label: String) {
    AD("Anuncio"),
    TRACKER("Rastreador"),
    POPUP_REDIRECT("Pop-up / Redirección"),
    YOUTUBE_AD("YouTube Ad"),
    PARAM_STRIP("Parámetro limpiado")
}

data class BlockedRequestLogEntry(
    val id: Long,
    val timestampMs: Long,
    val tabId: String,
    val pageHost: String,
    val requestUrl: String,
    val resourceType: RequestResourceType,
    val matchedRule: String,
    val category: BlockCategory
)

data class TabShieldStats(
    val blockedAds: Int = 0,
    val blockedPopups: Int = 0,
    val strippedParams: Int = 0
) {
    val totalBlocked: Int get() = blockedAds + blockedPopups + strippedParams
}

data class AdBlockDecision(
    val blocked: Boolean,
    val matchedRule: String = "",
    val category: BlockCategory = BlockCategory.AD,
    val strippedUrl: String? = null,
    val cspPolicy: String? = null
)

enum class ProceduralActionType {
    HAS_TEXT,
    UPWARD,
    REMOVE,
    STYLE
}

data class ProceduralCosmeticRule(
    val selector: String,
    val action: ProceduralActionType,
    val arg: String,
    val includeDomains: Set<String>,
    val excludeDomains: Set<String>
)

private data class CompiledAbpRule(
    val rawRule: String,
    val isException: Boolean,
    val anchoredHost: String?,
    val patternMatcher: AbpPatternMatcher?,
    val thirdPartyOnly: Boolean?,
    val resourceTypes: Set<RequestResourceType>,
    val includeDomains: Set<String>,
    val excludeDomains: Set<String>,
    val category: BlockCategory,
    val cspPolicy: String? = null,
    val indexTokens: List<String> = emptyList()
)

/**
 * Zero-regex fast ABP pattern matcher supporting:
 * - Literal substrings
 * - `||` domain-anchored patterns, `|` start/end anchors
 * - `*` wildcards and `^` ABP separator anchors
 * Falls back to compiled [Regex] only for `/regex/` rules.
 */
private class AbpPatternMatcher(
    val literalNeedle: String? = null,
    val abpGlob: String? = null,
    val regex: Regex? = null
) {
    fun matches(url: String): Boolean {
        if (literalNeedle != null) {
            return url.contains(literalNeedle, ignoreCase = true)
        }
        if (abpGlob != null) {
            return matchAbpGlob(url, abpGlob)
        }
        if (regex != null) {
            if (url.length > MAX_REGEX_URL_LENGTH) return false
            return try {
                regex.containsMatchIn(url)
            } catch (_: Throwable) {
                false
            }
        }
        return true
    }

    companion object {
        private const val MAX_REGEX_URL_LENGTH = 2048
        fun matchAbpGlob(url: String, rawPattern: String): Boolean {
            var p = rawPattern
            var mustMatchDomainBoundary = false
            var mustMatchStart = false
            var mustMatchEnd = false

            if (p.startsWith("||")) {
                mustMatchDomainBoundary = true
                p = p.substring(2)
            } else if (p.startsWith("|")) {
                mustMatchStart = true
                p = p.substring(1)
            }
            if (p.endsWith("|")) {
                mustMatchEnd = true
                p = p.dropLast(1)
            }

            if (p.isEmpty()) return true

            if (mustMatchStart) {
                return matchAt(url, 0, p, 0, mustMatchEnd)
            }

            if (mustMatchDomainBoundary) {
                val schemeIdx = url.indexOf("://")
                val hostStart = if (schemeIdx >= 0) schemeIdx + 3 else 0
                if (matchAt(url, hostStart, p, 0, mustMatchEnd)) return true
                var dotIdx = url.indexOf('.', hostStart)
                val pathLimit = findAuthorityEnd(url, hostStart)
                while (dotIdx in hostStart until pathLimit) {
                    if (matchAt(url, dotIdx + 1, p, 0, mustMatchEnd)) return true
                    dotIdx = url.indexOf('.', dotIdx + 1)
                }
                return false
            }

            // Unanchored glob: find first char or try every offset (trimmed leading/trailing '*')
            val trimmed = p.trim('*')
            if (trimmed.isEmpty()) return true
            val firstChar = trimmed[0]
            val checkEnd = p.endsWith("*") && !mustMatchEnd
            val effectiveEnd = mustMatchEnd && !p.endsWith("*")
            if (firstChar != '^') {
                val lowerFirst = firstChar.lowercaseChar()
                val upperFirst = firstChar.uppercaseChar()
                for (i in 0 until url.length) {
                    val ch = url[i]
                    if ((ch == lowerFirst || ch == upperFirst) &&
                        matchAt(url, i, trimmed, 0, effectiveEnd)
                    ) {
                        return true
                    }
                }
                return false
            }
            for (i in 0..url.length) {
                if (matchAt(url, i, trimmed, 0, if (checkEnd) false else effectiveEnd)) {
                    return true
                }
            }
            return false
        }

        private fun findAuthorityEnd(url: String, start: Int): Int {
            for (i in start until url.length) {
                val c = url[i]
                if (c == '/' || c == '?' || c == '#') return i
            }
            return url.length
        }

        private fun isSeparator(c: Char): Boolean {
            return !(c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
                c == '_' || c == '-' || c == '.' || c == '%')
        }

        private fun matchAt(
            text: String,
            tiStart: Int,
            pat: String,
            piStart: Int,
            mustEnd: Boolean
        ): Boolean {
            var ti = tiStart
            var pi = piStart
            var starPi = -1
            var starTi = -1

            while (ti < text.length) {
                if (pi == pat.length) {
                    if (!mustEnd) return true
                    if (starPi != -1) {
                        pi = starPi + 1
                        starTi++
                        ti = starTi
                        continue
                    }
                    return false
                }
                val pc = pat[pi]
                when {
                    pc == '*' -> {
                        starPi = pi
                        starTi = ti
                        pi++
                        continue
                    }
                    pc == '^' -> {
                        if (isSeparator(text[ti])) {
                            pi++
                            ti++
                            continue
                        }
                    }
                    text[ti].equals(pc, ignoreCase = true) -> {
                        pi++
                        ti++
                        continue
                    }
                }
                if (starPi != -1) {
                    pi = starPi + 1
                    starTi++
                    ti = starTi
                } else {
                    return false
                }
            }

            while (pi < pat.length) {
                val pc = pat[pi]
                if (pc == '*') {
                    pi++
                } else if (pc == '^' && !mustEnd) {
                    // '^' matches end-of-URL at text.length
                    pi++
                } else {
                    break
                }
            }
            if (pi < pat.length) return false
            return !mustEnd || ti == text.length
        }
    }
}

/**
 * High-performance Brave (`adblock-rust`) & 1DM-inspired in-process filter engine:
 * - O(1) flat HashSet fast-path for pure domain & 1DM hosts-file rules (`0.0.0.0 domain`)
 * - Rarest-token inverted bucket index (eliminates linear O(N) scan over general rules)
 * - Zero-regex ABP glob & separator matcher (minimal memory & near-instant compilation)
 * - CSS cosmetic hiding + procedural filters (`:has-text`, `:upward`, `:remove`, `:style`)
 * - `$removeparam`, `$csp`, `@@` exceptions, `+js()` scriptlets, per-tab isolation & pause
 */
class AbpFilterEngine {

    private val entryIdGen = AtomicLong(1L)

    private val _pausedDomains = MutableStateFlow<Set<String>>(emptySet())
    val pausedDomains: StateFlow<Set<String>> = _pausedDomains.asStateFlow()

    private val _incognitoPausedByTab = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val incognitoPausedByTab: StateFlow<Map<String, Set<String>>> = _incognitoPausedByTab.asStateFlow()

    private val _logsByTab = MutableStateFlow<Map<String, List<BlockedRequestLogEntry>>>(emptyMap())
    val logsByTab: StateFlow<Map<String, List<BlockedRequestLogEntry>>> = _logsByTab.asStateFlow()

    private val _statsByTab = MutableStateFlow<Map<String, TabShieldStats>>(emptyMap())
    val statsByTab: StateFlow<Map<String, TabShieldStats>> = _statsByTab.asStateFlow()

    private val _engineRuleStats = MutableStateFlow(EngineRuleStats())
    val engineRuleStats: StateFlow<EngineRuleStats> = _engineRuleStats.asStateFlow()

    private val logDequesByTab = ConcurrentHashMap<String, ArrayDeque<BlockedRequestLogEntry>>()
    private val statsMutableByTab = ConcurrentHashMap<String, TabShieldStats>()
    private val lastTelemetryEmitByTab = ConcurrentHashMap<String, Long>()

    @Volatile
    private var currentListRules: List<String> = emptyList()

    @Volatile
    private var currentCustomRules: List<String> = emptyList()

    @Volatile
    private var compiledIndex: RuleIndex = compileRules(DEFAULT_ABP_RULES).also {
        _engineRuleStats.value = it.stats
    }

    /**
     * uBO-style opt-in third-party blocking intensity. [BlockingStrengthMode.EASY] (default)
     * only applies filter-list rules; stronger modes additionally block third-party scripts,
     * iframes, or all third-party content. Changing it invalidates cached decisions.
     */
    @Volatile
    var blockingStrength: BlockingStrengthMode = BlockingStrengthMode.EASY
        set(value) {
            if (field != value) {
                field = value
                compiledIndex.decisionCache.clear()
            }
        }

    private data class CosmeticRule(
        val selector: String,
        val includeDomains: Set<String>,
        val excludeDomains: Set<String>
    )

    private data class ScriptletRule(
        val parsed: ScriptletLibrary.ParsedScriptlet,
        val includeDomains: Set<String>,
        val excludeDomains: Set<String>
    )

    private class RuleIndex(
        // 1DM / Brave O(1) pure domain HashSets (zero CompiledAbpRule allocation)
        val pureBlockHosts: Set<String>,
        val pureBlock3pHosts: Set<String>,
        val pureAllowHosts: Set<String>,
        // Host-anchored rules with path/options
        val blockByHost: Map<String, List<CompiledAbpRule>>,
        val allowByHost: Map<String, List<CompiledAbpRule>>,
        // Brave adblock-rust style rarest-token inverted buckets
        val blockTokenBuckets: Map<String, List<CompiledAbpRule>>,
        val allowTokenBuckets: Map<String, List<CompiledAbpRule>>,
        // Tiny fallback for rules without >=3 char tokens (e.g., short/wildcard-only)
        val fallbackBlockRules: List<CompiledAbpRule>,
        val fallbackAllowRules: List<CompiledAbpRule>,
        val cspRules: List<CompiledAbpRule>,
        val removeParamNames: Set<String>,
        val genericCosmeticSelectors: List<String>,
        val cosmeticHideByDomain: Map<String, List<CosmeticRule>>,
        val cosmeticExceptByDomain: Map<String, List<String>>,
        val proceduralCosmeticsByDomain: Map<String, List<ProceduralCosmeticRule>>,
        val genericScriptlets: List<ScriptletRule>,
        val scriptletsByDomain: Map<String, List<ScriptletRule>>,
        val scriptletExceptByDomain: Map<String, List<String>>,
        val stats: EngineRuleStats,
        // Version-scoped caches: discarded automatically whenever rules are recompiled
        val decisionCache: ConcurrentHashMap<String, AdBlockDecision> = ConcurrentHashMap(),
        val cosmeticCssCache: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
        val proceduralCache: ConcurrentHashMap<String, String> = ConcurrentHashMap(),
        val scriptletCache: ConcurrentHashMap<String, String> = ConcurrentHashMap()
    )

    @Synchronized
    fun reloadRules(extraRules: List<String>) {
        val nextCustom = extraRules.toList()
        if (nextCustom == currentCustomRules) return
        currentCustomRules = nextCustom
        val nextIndex = compileRules(DEFAULT_ABP_RULES + currentListRules + currentCustomRules)
        compiledIndex = nextIndex
        _engineRuleStats.value = nextIndex.stats
    }

    internal fun getListRulesSnapshot(): List<String> = currentListRules

    @Synchronized
    fun reloadFilterPacks(packRules: List<String>, customRules: List<String>? = null) {
        val nextPacks = packRules.toList()
        val nextCustom = customRules?.toList() ?: currentCustomRules
        if (nextPacks == currentListRules && nextCustom == currentCustomRules) return
        currentListRules = nextPacks
        currentCustomRules = nextCustom
        val nextIndex = compileRules(DEFAULT_ABP_RULES + currentListRules + currentCustomRules)
        compiledIndex = nextIndex
        _engineRuleStats.value = nextIndex.stats
    }

    fun setPersistedPausedDomains(domains: Set<String>) {
        _pausedDomains.value = domains.mapNotNull(::normalizeHost).toSet()
    }

    fun isDomainPaused(
        host: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): Boolean {
        val clean = normalizeHost(host) ?: return false
        if (isIncognito) {
            if (tabId.isNullOrBlank()) return false
            val tabPaused = _incognitoPausedByTab.value[tabId].orEmpty()
            return tabPaused.isNotEmpty() && matchesHostSet(clean, tabPaused)
        }
        val paused = _pausedDomains.value
        if (paused.isEmpty()) return false
        return matchesHostSet(clean, paused)
    }

    fun toggleDomainPause(
        host: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): Boolean {
        val clean = normalizeHost(host) ?: return false
        var nowPaused = false
        if (isIncognito && !tabId.isNullOrBlank()) {
            _incognitoPausedByTab.update { current ->
                val tabSet = current[tabId].orEmpty()
                val nextSet = if (clean in tabSet) {
                    nowPaused = false
                    tabSet - clean
                } else {
                    nowPaused = true
                    tabSet + clean
                }
                if (nextSet.isEmpty()) current - tabId else current + (tabId to nextSet)
            }
            return nowPaused
        }
        _pausedDomains.update { current ->
            if (clean in current) {
                nowPaused = false
                current - clean
            } else {
                nowPaused = true
                current + clean
            }
        }
        return nowPaused
    }

    fun clearTab(tabId: String) {
        logDequesByTab.remove(tabId)
        statsMutableByTab.remove(tabId)
        lastTelemetryEmitByTab.remove(tabId)
        _logsByTab.update { it - tabId }
        _statsByTab.update { it - tabId }
        _incognitoPausedByTab.update { it - tabId }
    }

    fun clearTabLogs(tabId: String) {
        logDequesByTab.remove(tabId)
        _logsByTab.update { it - tabId }
    }

    /**
     * Publishes any buffered blocked-request logs and stats for [tabId] immediately
     * (used when the user opens the Shield Console sheet).
     */
    fun flushTabTelemetry(tabId: String) {
        if (tabId.isBlank()) return
        val deque = logDequesByTab[tabId]
        if (deque != null) {
            val snapshot = synchronized(deque) { deque.toList() }
            _logsByTab.update { current -> current + (tabId to snapshot) }
        }
        statsMutableByTab[tabId]?.let { stats ->
            _statsByTab.update { current -> current + (tabId to stats) }
        }
        lastTelemetryEmitByTab[tabId] = System.currentTimeMillis()
    }

    fun recordCustomEvent(
        tabId: String,
        pageHost: String?,
        requestUrl: String,
        resourceType: RequestResourceType,
        matchedRule: String,
        category: BlockCategory,
        immediateEmit: Boolean = true
    ) {
        if (tabId.isBlank()) return
        val cleanHost = normalizeHost(pageHost).orEmpty()
        val entry = BlockedRequestLogEntry(
            id = entryIdGen.getAndIncrement(),
            timestampMs = System.currentTimeMillis(),
            tabId = tabId,
            pageHost = cleanHost,
            requestUrl = requestUrl,
            resourceType = resourceType,
            matchedRule = matchedRule,
            category = category
        )
        val deque = logDequesByTab.computeIfAbsent(tabId) { ArrayDeque(MAX_LOGS_PER_TAB + 2) }
        synchronized(deque) {
            deque.addFirst(entry)
            while (deque.size > MAX_LOGS_PER_TAB) {
                deque.removeLast()
            }
        }

        val nextStats = statsMutableByTab.compute(tabId) { _, prev ->
            val base = prev ?: TabShieldStats()
            when (category) {
                BlockCategory.POPUP_REDIRECT -> base.copy(blockedPopups = base.blockedPopups + 1)
                BlockCategory.PARAM_STRIP -> base.copy(strippedParams = base.strippedParams + 1)
                else -> base.copy(blockedAds = base.blockedAds + 1)
            }
        }!!

        val now = entry.timestampMs
        val lastEmit = lastTelemetryEmitByTab[tabId] ?: 0L
        val shouldEmit = immediateEmit || nextStats.totalBlocked <= 8 || (now - lastEmit) >= TELEMETRY_THROTTLE_MS
        if (shouldEmit) {
            lastTelemetryEmitByTab[tabId] = now
            val logSnapshot = synchronized(deque) { deque.toList() }
            _logsByTab.update { current -> current + (tabId to logSnapshot) }
            _statsByTab.update { current -> current + (tabId to nextStats) }
        }
    }

    fun evaluateRequest(
        requestUrl: String,
        pageHost: String? = null,
        resourceType: RequestResourceType = RequestResourceType.OTHER,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): AdBlockDecision {
        val cleanPageHost = normalizeHost(pageHost)
        if (cleanPageHost != null && isDomainPaused(cleanPageHost, tabId, isIncognito)) {
            return AdBlockDecision(blocked = false)
        }
        val reqHost = extractHostLower(requestUrl) ?: return AdBlockDecision(blocked = false)
        return evaluateNormalizedRequest(requestUrl, reqHost, cleanPageHost, resourceType)
    }

    /**
     * Hot-path entry point for callers (like [AdBlocker]) that already normalized the page host,
     * checked the per-tab pause state, and extracted the request host once.
     */
    internal fun evaluateNormalizedRequest(
        requestUrl: String,
        reqHost: String,
        cleanPageHost: String?,
        resourceType: RequestResourceType
    ): AdBlockDecision {
        // Never block critical login/SSO/CAPTCHA/payment flows
        if (matchesHostSet(reqHost, AUTH_AND_PAYMENT_ALLOWLIST)) {
            return AdBlockDecision(blocked = false)
        }

        // YouTube ad videoplayback suppression while keeping main video stream intact
        if ((reqHost == "googlevideo.com" || hostMatchesDomain(reqHost, "googlevideo.com")) &&
            isYouTubeAdVideoPlayback(requestUrl)
        ) {
            return AdBlockDecision(
                blocked = true,
                matchedRule = "||googlevideo.com/videoplayback*&ctier=L|oad=|adformat=",
                category = BlockCategory.YOUTUBE_AD
            )
        }

        val idx = compiledIndex
        val isThirdParty = cleanPageHost != null && !isSameSite(reqHost, cleanPageHost)
        val cacheKey = "${cleanPageHost.orEmpty()}|${resourceType.ordinal}|$requestUrl"
        idx.decisionCache[cacheKey]?.let { return it }

        // 0. O(1) pure allowlist domain check
        val matchedPureAllow = findMatchingHostInSet(reqHost, idx.pureAllowHosts)
        if (matchedPureAllow != null) {
            val allowed = AdBlockDecision(blocked = false, matchedRule = "@@||$matchedPureAllow^")
            cacheDecision(idx, cacheKey, allowed)
            return allowed
        }

        // 1. Check exception (@@) host-indexed + token-indexed + tiny fallback rules
        val allowHostCandidates = collectHostEntries(reqHost, idx.allowByHost)
        for (rule in allowHostCandidates) {
            if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                val allowed = AdBlockDecision(blocked = false, matchedRule = rule.rawRule)
                cacheDecision(idx, cacheKey, allowed)
                return allowed
            }
        }
        val urlTokens: List<String>? = if (idx.allowTokenBuckets.isNotEmpty() || idx.blockTokenBuckets.isNotEmpty()) {
            extractUrlTokens(requestUrl)
        } else {
            null
        }
        if (urlTokens != null && idx.allowTokenBuckets.isNotEmpty()) {
            for (token in urlTokens) {
                val bucket = idx.allowTokenBuckets[token] ?: continue
                for (rule in bucket) {
                    if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                        val allowed = AdBlockDecision(blocked = false, matchedRule = rule.rawRule)
                        cacheDecision(idx, cacheKey, allowed)
                        return allowed
                    }
                }
            }
        }
        for (rule in idx.fallbackAllowRules) {
            if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                val allowed = AdBlockDecision(blocked = false, matchedRule = rule.rawRule)
                cacheDecision(idx, cacheKey, allowed)
                return allowed
            }
        }

        // 1b. uBO-style blocking strength: opt-in third-party blocking beyond the filter lists.
        // Runs only after every exception/allow rule has been given a chance to whitelist.
        // isThirdParty is only ever true when cleanPageHost != null.
        if (blockingStrength != BlockingStrengthMode.EASY && isThirdParty) {
            val blockByStrength = when (blockingStrength) {
                BlockingStrengthMode.MEDIUM ->
                    resourceType == RequestResourceType.SCRIPT ||
                        resourceType == RequestResourceType.SUBDOCUMENT
                BlockingStrengthMode.HARD -> true
                BlockingStrengthMode.EASY -> false
            }
            if (blockByStrength) {
                val blocked = AdBlockDecision(
                    blocked = true,
                    matchedRule = "[strength:${blockingStrength.id}] $resourceType 3rd-party",
                    category = BlockCategory.TRACKER
                )
                cacheDecision(idx, cacheKey, blocked)
                return blocked
            }
        }

        // 2. O(1) pure domain / 1DM hosts-file block check
        val matchedPureBlock = findMatchingHostInSet(reqHost, idx.pureBlockHosts)
        if (matchedPureBlock != null) {
            val blocked = AdBlockDecision(
                blocked = true,
                matchedRule = "||$matchedPureBlock^",
                category = categorizeHost(matchedPureBlock)
            )
            cacheDecision(idx, cacheKey, blocked)
            return blocked
        }
        if (isThirdParty) {
            val matchedPure3p = findMatchingHostInSet(reqHost, idx.pureBlock3pHosts)
            if (matchedPure3p != null) {
                val blocked = AdBlockDecision(
                    blocked = true,
                    matchedRule = "||$matchedPure3p^\$third-party",
                    category = categorizeHost(matchedPure3p)
                )
                cacheDecision(idx, cacheKey, blocked)
                return blocked
            }
        }

        // 3. Check host-indexed blocking rules (rules with path or options)
        val hostRules = collectHostEntries(reqHost, idx.blockByHost)
        for (rule in hostRules) {
            if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                val blocked = AdBlockDecision(
                    blocked = true,
                    matchedRule = rule.rawRule,
                    category = rule.category
                )
                cacheDecision(idx, cacheKey, blocked)
                return blocked
            }
        }

        // 4. Brave adblock-rust style token-bucket lookup (O(tokens) instead of O(15,000 rules))
        if (urlTokens != null && idx.blockTokenBuckets.isNotEmpty()) {
            for (token in urlTokens) {
                val bucket = idx.blockTokenBuckets[token] ?: continue
                for (rule in bucket) {
                    if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                        val blocked = AdBlockDecision(
                            blocked = true,
                            matchedRule = rule.rawRule,
                            category = rule.category
                        )
                        cacheDecision(idx, cacheKey, blocked)
                        return blocked
                    }
                }
            }
        }

        // 5. Tiny fallback list for tokenless rules
        for (rule in idx.fallbackBlockRules) {
            if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                val blocked = AdBlockDecision(
                    blocked = true,
                    matchedRule = rule.rawRule,
                    category = rule.category
                )
                cacheDecision(idx, cacheKey, blocked)
                return blocked
            }
        }

        val cleanDecision = AdBlockDecision(blocked = false)
        cacheDecision(idx, cacheKey, cleanDecision)
        return cleanDecision
    }

    fun getCspPoliciesForPage(
        pageUrl: String,
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): List<String> {
        val cleanPageHost = normalizeHost(pageHost)
        if (cleanPageHost != null && isDomainPaused(cleanPageHost, tabId, isIncognito)) return emptyList()
        if (cleanPageHost != null && matchesHostSet(cleanPageHost, AUTH_AND_PAYMENT_ALLOWLIST)) return emptyList()
        val idx = compiledIndex
        if (idx.cspRules.isEmpty()) return emptyList()
        val reqHost = extractHostLower(pageUrl) ?: cleanPageHost ?: return emptyList()
        return idx.cspRules.mapNotNull { rule ->
            if (!rule.isException && matchesRule(rule, pageUrl, reqHost, cleanPageHost, isThirdParty = false, resourceType = RequestResourceType.DOCUMENT)) {
                rule.cspPolicy
            } else null
        }
    }

    fun getCosmeticCssForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String {
        val cleanHost = normalizeHost(pageHost) ?: return ""
        if (isDomainPaused(cleanHost, tabId, isIncognito)) return ""
        if (matchesHostSet(cleanHost, AUTH_AND_PAYMENT_ALLOWLIST)) return ""

        val idx = compiledIndex
        return cachedHostValue(idx.cosmeticCssCache, cleanHost) {
            val excludedSelectors = collectHostEntries(cleanHost, idx.cosmeticExceptByDomain).toHashSet()
            val selectors = LinkedHashSet<String>()

            idx.genericCosmeticSelectors.forEach { sel ->
                if (sel !in excludedSelectors) selectors.add(sel)
            }
            collectHostEntries(cleanHost, idx.cosmeticHideByDomain).forEach { rule ->
                val excluded = rule.excludeDomains.isNotEmpty() && matchesHostSet(cleanHost, rule.excludeDomains)
                if (!excluded && rule.selector !in excludedSelectors) {
                    selectors.add(rule.selector)
                }
            }
            if (selectors.isEmpty()) {
                ""
            } else {
                selectors.take(600).joinToString(",") +
                    "{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important;}"
            }
        }
    }

    fun getProceduralCosmeticJsForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String {
        val cleanHost = normalizeHost(pageHost) ?: return ""
        if (isDomainPaused(cleanHost, tabId, isIncognito)) return ""
        if (matchesHostSet(cleanHost, AUTH_AND_PAYMENT_ALLOWLIST)) return ""

        val idx = compiledIndex
        return cachedHostValue(idx.proceduralCache, cleanHost) {
            val rules = collectHostEntries(cleanHost, idx.proceduralCosmeticsByDomain)
                .filter { rule -> rule.excludeDomains.isEmpty() || !matchesHostSet(cleanHost, rule.excludeDomains) }
                .take(25)
            if (rules.isEmpty()) {
                ""
            } else {
                val specsJson = rules.joinToString(",") { r ->
                    val sel = jsQuote(r.selector)
                    val arg = jsQuote(r.arg)
                    val act = jsQuote(r.action.name)
                    "[$sel,$act,$arg]"
                }
                """
                    (function(){
                        var specs=[$specsJson];
                        if(!specs.length)return;
                        if(window.__d1dmProcGuard)return;
                        window.__d1dmProcGuard=true;
                        function applyProc(){
                            for(var i=0;i<specs.length;i++){
                                var sel=specs[i][0],act=specs[i][1],arg=specs[i][2];
                                try{
                                    var els=document.querySelectorAll(sel);
                                    for(var j=0;j<els.length&&j<60;j++){
                                        var el=els[j];
                                        if(act==='HAS_TEXT'){
                                            if((el.textContent||'').indexOf(arg)!==-1){el.style.setProperty('display','none','important');}
                                        }else if(act==='UPWARD'){
                                            var steps=parseInt(arg,10)||1;
                                            var target=el;
                                            while(steps>0&&target&&target.parentElement&&target.parentElement!==document.body){target=target.parentElement;steps--;}
                                            if(target&&target!==document.body){target.style.setProperty('display','none','important');}
                                        }else if(act==='REMOVE'){
                                            if(el.parentNode)el.parentNode.removeChild(el);
                                        }else if(act==='STYLE'){
                                            el.style.cssText+=';'+arg;
                                        }
                                    }
                                }catch(e){}
                            }
                        }
                        if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',applyProc,{once:true});}else{applyProc();}
                        setTimeout(applyProc,1200);
                    })();
                """.trimIndent()
            }
        }
    }

    fun getScriptletJsForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String {
        val cleanHost = normalizeHost(pageHost) ?: return ""
        if (isDomainPaused(cleanHost, tabId, isIncognito)) return ""
        if (matchesHostSet(cleanHost, AUTH_AND_PAYMENT_ALLOWLIST)) return ""

        val idx = compiledIndex
        return cachedHostValue(idx.scriptletCache, cleanHost) {
            val excludedDirectives = collectHostEntries(cleanHost, idx.scriptletExceptByDomain).toHashSet()
            val active = mutableListOf<ScriptletLibrary.ParsedScriptlet>()

            idx.genericScriptlets.forEach { rule ->
                val excluded = rule.excludeDomains.isNotEmpty() && matchesHostSet(cleanHost, rule.excludeDomains)
                if (!excluded && rule.parsed.rawDirective !in excludedDirectives) {
                    active.add(rule.parsed)
                }
            }
            collectHostEntries(cleanHost, idx.scriptletsByDomain).forEach { rule ->
                val excluded = rule.excludeDomains.isNotEmpty() && matchesHostSet(cleanHost, rule.excludeDomains)
                if (!excluded && rule.parsed.rawDirective !in excludedDirectives) {
                    active.add(rule.parsed)
                }
            }
            ScriptletLibrary.buildCombinedScript(active)
        }
    }

    /**
     * Strips tracking query parameters ($removeparam) safely without altering auth/payment redirects.
     */
    fun stripTrackingParams(
        url: String,
        pageHost: String? = null,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): Pair<String, List<String>> {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return url to emptyList()
        if (isDomainPaused(pageHost, tabId, isIncognito)) return url to emptyList()

        val reqHost = extractHostLower(url)
        if (reqHost != null && matchesHostSet(reqHost, AUTH_AND_PAYMENT_ALLOWLIST)) {
            return url to emptyList()
        }

        val hashIdx = url.indexOf('#', qIdx)
        val base = url.substring(0, qIdx)
        val query = if (hashIdx >= 0) url.substring(qIdx + 1, hashIdx) else url.substring(qIdx + 1)
        val fragment = if (hashIdx >= 0) url.substring(hashIdx) else ""
        if (query.isBlank()) return url to emptyList()

        val trackingParams = compiledIndex.removeParamNames
        val removed = mutableListOf<String>()
        val kept = mutableListOf<String>()

        query.split('&').forEach { part ->
            if (part.isBlank()) return@forEach
            val eqIdx = part.indexOf('=')
            val key = (if (eqIdx >= 0) part.substring(0, eqIdx) else part).lowercase(Locale.ROOT)
            if (key in trackingParams || key.startsWith("utm_")) {
                removed.add(key)
            } else {
                kept.add(part)
            }
        }

        if (removed.isEmpty()) return url to emptyList()
        val rebuilt = buildString {
            append(base)
            if (kept.isNotEmpty()) {
                append('?')
                append(kept.joinToString("&"))
            }
            append(fragment)
        }
        return rebuilt to removed
    }

    private fun cacheDecision(idx: RuleIndex, key: String, decision: AdBlockDecision) {
        val cache = idx.decisionCache
        if (cache.size > MAX_DECISION_CACHE_SIZE) {
            // Evict ~25% of entries instead of wiping the entire hot working set
            var toRemove = MAX_DECISION_CACHE_SIZE / 4
            val iter = cache.keys.iterator()
            while (toRemove > 0 && iter.hasNext()) {
                iter.next()
                iter.remove()
                toRemove--
            }
        }
        cache[key] = decision
    }

    private fun cachedHostValue(
        cache: ConcurrentHashMap<String, String>,
        host: String,
        compute: () -> String
    ): String {
        cache[host]?.let { return it }
        val value = compute()
        if (cache.size >= MAX_HOST_CACHE_SIZE) {
            cache.clear()
        }
        cache.putIfAbsent(host, value)
        return value
    }

    /**
     * Collects entries stored for [host] and any parent domain, returning the direct list
     * directly when no parent entries exist to avoid per-request list copies.
     */
    private fun <T> collectHostEntries(
        host: String,
        map: Map<String, List<T>>
    ): List<T> {
        if (map.isEmpty()) return emptyList()
        val direct = map[host]
        var merged: MutableList<T>? = null
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val list = map[host.substring(dotIdx + 1)]
            if (list != null) {
                if (merged == null) {
                    merged = ArrayList<T>((direct?.size ?: 0) + list.size)
                    if (direct != null) merged.addAll(direct)
                }
                merged.addAll(list)
            }
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return merged ?: direct ?: emptyList()
    }

    private fun matchesRule(
        rule: CompiledAbpRule,
        url: String,
        reqHost: String,
        pageHost: String?,
        isThirdParty: Boolean,
        resourceType: RequestResourceType
    ): Boolean {
        if (rule.thirdPartyOnly == true && !isThirdParty) return false
        if (rule.thirdPartyOnly == false && isThirdParty) return false
        if (rule.resourceTypes.isNotEmpty() && resourceType !in rule.resourceTypes) return false

        if (rule.includeDomains.isNotEmpty()) {
            if (pageHost == null || !matchesHostSet(pageHost, rule.includeDomains)) return false
        }
        if (rule.excludeDomains.isNotEmpty() && pageHost != null) {
            if (matchesHostSet(pageHost, rule.excludeDomains)) return false
        }

        if (rule.anchoredHost != null) {
            if (!hostMatchesDomain(reqHost, rule.anchoredHost)) {
                return false
            }
            if (rule.patternMatcher == null) {
                return true
            }
        }

        return rule.patternMatcher?.matches(url) ?: true
    }

    private fun compileRules(rawRules: List<String>): RuleIndex {
        val pureBlockHosts = HashSet<String>(8192)
        val pureBlock3pHosts = HashSet<String>(2048)
        val pureAllowHosts = HashSet<String>(512)

        val blockByHost = HashMap<String, MutableList<CompiledAbpRule>>(2048)
        val allowByHost = HashMap<String, MutableList<CompiledAbpRule>>(256)
        val rawGeneralBlock = ArrayList<CompiledAbpRule>(2048)
        val rawGeneralAllow = ArrayList<CompiledAbpRule>(256)
        val cspRules = ArrayList<CompiledAbpRule>(64)
        val removeParams = DEFAULT_REMOVE_PARAMS.toMutableSet()

        val genericCosmetics = LinkedHashSet<String>()
        val cosmeticHideByDomain = HashMap<String, MutableList<CosmeticRule>>(1024)
        val cosmeticExceptByDomain = HashMap<String, MutableList<String>>(128)
        val proceduralCosmeticsByDomain = HashMap<String, MutableList<ProceduralCosmeticRule>>(256)

        val genericScriptlets = ArrayList<ScriptletRule>(32)
        val scriptletsByDomain = HashMap<String, MutableList<ScriptletRule>>(256)
        val scriptletExceptByDomain = HashMap<String, MutableList<String>>(64)

        var networkCount = 0
        var cosmeticCount = 0
        var scriptletCount = 0

        for (line in rawRules) {
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("!") || trimmed.startsWith("[")) continue
            if (trimmed.startsWith("#") &&
                !trimmed.startsWith("##") &&
                !trimmed.startsWith("#@#") &&
                !trimmed.startsWith("#?#") &&
                !trimmed.startsWith("#$#") &&
                !trimmed.startsWith("#%#")
            ) {
                continue
            }

            // Check 1DM-style hosts-file rules: "0.0.0.0 domain.com" or "127.0.0.1 domain.com" or "::1 domain.com"
            if (trimmed.startsWith("0.0.0.0 ") || trimmed.startsWith("127.0.0.1 ") ||
                trimmed.startsWith("0.0.0.0\t") || trimmed.startsWith("127.0.0.1\t") ||
                trimmed.startsWith("::1 ") || trimmed.startsWith("::1\t")
            ) {
                val hostToken = parseHostsLineDomain(trimmed)
                if (hostToken != null && !matchesHostSet(hostToken, AUTH_AND_PAYMENT_ALLOWLIST)) {
                    pureBlockHosts.add(hostToken)
                    networkCount++
                }
                continue
            }

            // Skip extended AdGuard/uBO cosmetic, HTML-filtering, and script-injection syntaxes
            // so they never fall through to the network rule parser
            if ("#$#" in trimmed || "#@$#" in trimmed || "#%#" in trimmed ||
                "#@%#" in trimmed || "#?#" in trimmed || "#@?#" in trimmed ||
                "##^" in trimmed || "#@#^" in trimmed
            ) {
                continue
            }

            // Check cosmetic (#@# or ##) and scriptlet rules
            val exceptIdx = trimmed.indexOf("#@#")
            if (exceptIdx >= 0) {
                val domainsPart = trimmed.substring(0, exceptIdx)
                val body = trimmed.substring(exceptIdx + 3).trim()
                val (includes, _) = parseDomainSpec(domainsPart)
                if (body.startsWith("+js(") && body.endsWith(")")) {
                    includes.forEach { d ->
                        scriptletExceptByDomain.getOrPut(d) { mutableListOf() }.add(body)
                    }
                    scriptletCount++
                } else if (isSafeCssSelector(body)) {
                    includes.forEach { d ->
                        cosmeticExceptByDomain.getOrPut(d) { mutableListOf() }.add(body)
                    }
                    cosmeticCount++
                }
                continue
            }

            val hideIdx = trimmed.indexOf("##")
            if (hideIdx >= 0) {
                if (hideIdx > 0 && trimmed[hideIdx - 1] == '#') continue
                val domainsPart = trimmed.substring(0, hideIdx)
                val body = trimmed.substring(hideIdx + 2).trim()
                if (body.isEmpty()) continue
                val (includes, excludes) = parseDomainSpec(domainsPart)

                if (body.startsWith("+js(") && body.endsWith(")")) {
                    val parsed = ScriptletLibrary.parseDirective(body) ?: continue
                    val sRule = ScriptletRule(parsed, includes, excludes)
                    if (includes.isEmpty()) {
                        genericScriptlets.add(sRule)
                    } else {
                        includes.forEach { d ->
                            scriptletsByDomain.getOrPut(d) { mutableListOf() }.add(sRule)
                        }
                    }
                    scriptletCount++
                    continue
                }

                // Procedural cosmetic rules (Brave/uBO style) when domain-scoped
                if (includes.isNotEmpty()) {
                    val procRule = parseProceduralCosmetic(body, includes, excludes)
                    if (procRule != null) {
                        includes.forEach { d ->
                            proceduralCosmeticsByDomain.getOrPut(d) { mutableListOf() }.add(procRule)
                        }
                        cosmeticCount++
                        continue
                    }
                }

                if (isSafeCssSelector(body)) {
                    if (includes.isEmpty() && excludes.isEmpty()) {
                        if (genericCosmetics.size < MAX_GENERIC_COSMETICS) {
                            genericCosmetics.add(body)
                        }
                    } else {
                        val cRule = CosmeticRule(body, includes, excludes)
                        includes.forEach { d ->
                            cosmeticHideByDomain.getOrPut(d) { mutableListOf() }.add(cRule)
                        }
                    }
                    cosmeticCount++
                }
                continue
            }

            // Fast check for pure domain rules (||domain.tld^ or ||domain.tld^$third-party or @@||domain.tld^)
            if (tryParsePureHostRule(trimmed, pureBlockHosts, pureBlock3pHosts, pureAllowHosts)) {
                networkCount++
                continue
            }

            val compiled = parseRuleLine(trimmed, removeParams) ?: continue
            if (compiled.cspPolicy != null) {
                if (!compiled.isException) {
                    cspRules.add(compiled)
                }
                continue
            }
            networkCount++
            val host = compiled.anchoredHost
            if (compiled.isException) {
                if (host != null) {
                    allowByHost.getOrPut(host) { mutableListOf() }.add(compiled)
                } else {
                    rawGeneralAllow.add(compiled)
                }
            } else {
                if (host != null) {
                    blockByHost.getOrPut(host) { mutableListOf() }.add(compiled)
                } else {
                    rawGeneralBlock.add(compiled)
                }
            }
        }

        val (blockBuckets, fallbackBlock) = buildTokenIndex(rawGeneralBlock)
        val (allowBuckets, fallbackAllow) = buildTokenIndex(rawGeneralAllow)

        return RuleIndex(
            pureBlockHosts = pureBlockHosts,
            pureBlock3pHosts = pureBlock3pHosts,
            pureAllowHosts = pureAllowHosts,
            blockByHost = blockByHost,
            allowByHost = allowByHost,
            blockTokenBuckets = blockBuckets,
            allowTokenBuckets = allowBuckets,
            fallbackBlockRules = fallbackBlock,
            fallbackAllowRules = fallbackAllow,
            cspRules = cspRules,
            removeParamNames = removeParams,
            genericCosmeticSelectors = genericCosmetics.toList(),
            cosmeticHideByDomain = cosmeticHideByDomain,
            cosmeticExceptByDomain = cosmeticExceptByDomain,
            proceduralCosmeticsByDomain = proceduralCosmeticsByDomain,
            genericScriptlets = genericScriptlets,
            scriptletsByDomain = scriptletsByDomain,
            scriptletExceptByDomain = scriptletExceptByDomain,
            stats = EngineRuleStats(
                networkRules = networkCount,
                cosmeticRules = cosmeticCount,
                scriptletRules = scriptletCount,
                cspRules = cspRules.size
            )
        )
    }

    /**
     * Brave `adblock-rust` token histogram index:
     * Counts token frequencies across general rules and assigns each rule ONLY to its rarest token bucket.
     * Turns 20,000-rule linear scan into O(1) bucket lookups of 1-15 rules per token.
     */
    private fun buildTokenIndex(rules: List<CompiledAbpRule>): Pair<Map<String, List<CompiledAbpRule>>, List<CompiledAbpRule>> {
        if (rules.isEmpty()) return emptyMap<String, List<CompiledAbpRule>>() to emptyList()
        val freq = HashMap<String, Int>(rules.size * 2)
        for (rule in rules) {
            for (tok in rule.indexTokens) {
                freq[tok] = (freq[tok] ?: 0) + 1
            }
        }
        val buckets = HashMap<String, MutableList<CompiledAbpRule>>(freq.size)
        val fallback = ArrayList<CompiledAbpRule>()
        for (rule in rules) {
            val tokens = rule.indexTokens
            if (tokens.isEmpty()) {
                fallback.add(rule)
                continue
            }
            var bestTok = tokens[0]
            var bestCount = freq[bestTok] ?: Int.MAX_VALUE
            for (i in 1 until tokens.size) {
                val t = tokens[i]
                val c = freq[t] ?: Int.MAX_VALUE
                if (c < bestCount || (c == bestCount && t.length > bestTok.length)) {
                    bestTok = t
                    bestCount = c
                }
            }
            buckets.getOrPut(bestTok) { mutableListOf() }.add(rule)
        }
        return buckets to fallback
    }

    private fun parseHostsLineDomain(line: String): String? {
        val commentStripped = line.substringBefore('#').trim()
        var spaceIdx = commentStripped.indexOf(' ')
        if (spaceIdx < 0) spaceIdx = commentStripped.indexOf('\t')
        if (spaceIdx < 0) return null
        val domainPart = commentStripped.substring(spaceIdx + 1).trim()
        if (domainPart.isEmpty() || domainPart == "localhost" || domainPart == "localhost.localdomain" ||
            domainPart == "broadcasthost" || domainPart == "local"
        ) {
            return null
        }
        val firstHost = domainPart.substringBefore(' ').substringBefore('\t')
        val clean = normalizeHost(firstHost) ?: return null
        return if (clean.contains('.')) clean else null
    }

    private fun tryParsePureHostRule(
        rawLine: String,
        pureBlockHosts: MutableSet<String>,
        pureBlock3pHosts: MutableSet<String>,
        pureAllowHosts: MutableSet<String>
    ): Boolean {
        var isException = false
        var body = rawLine
        if (body.startsWith("@@")) {
            isException = true
            body = body.removePrefix("@@")
        }
        if (!body.startsWith("||")) return false
        val after = body.removePrefix("||")
        val dollarIdx = after.indexOf('$')
        val pat = if (dollarIdx >= 0) after.substring(0, dollarIdx) else after
        val opt = if (dollarIdx >= 0) after.substring(dollarIdx + 1).trim().lowercase(Locale.ROOT) else ""

        if (opt.isNotEmpty() && opt != "third-party" && opt != "3p" && opt != "all") {
            return false
        }
        if (isException && opt.isNotEmpty()) return false

        val cleanPat = pat.removeSuffix("^")
        if (cleanPat.isEmpty() || '/' in cleanPat || '*' in cleanPat || '^' in cleanPat || '|' in cleanPat) {
            return false
        }
        val host = normalizeHost(cleanPat) ?: return false
        if (!host.contains('.')) return false

        if (isException) {
            pureAllowHosts.add(host)
        } else if (opt == "third-party" || opt == "3p") {
            pureBlock3pHosts.add(host)
        } else {
            pureBlockHosts.add(host)
        }
        return true
    }

    private fun parseProceduralCosmetic(
        body: String,
        includes: Set<String>,
        excludes: Set<String>
    ): ProceduralCosmeticRule? {
        val hasTextIdx = body.indexOf(":has-text(")
        if (hasTextIdx > 0 && body.endsWith(")")) {
            val sel = body.substring(0, hasTextIdx).trim()
            val arg = body.substring(hasTextIdx + 10, body.length - 1).trim().trim('"', '\'')
            if (sel.isNotEmpty() && arg.length >= 2 && isSafeCssSelector(sel)) {
                return ProceduralCosmeticRule(sel, ProceduralActionType.HAS_TEXT, arg, includes, excludes)
            }
        }
        val upwardIdx = body.indexOf(":upward(")
        if (upwardIdx > 0 && body.endsWith(")")) {
            val sel = body.substring(0, upwardIdx).trim()
            val arg = body.substring(upwardIdx + 8, body.length - 1).trim()
            val steps = arg.toIntOrNull()
            if (sel.isNotEmpty() && steps != null && steps in 1..6 && isSafeCssSelector(sel)) {
                return ProceduralCosmeticRule(sel, ProceduralActionType.UPWARD, steps.toString(), includes, excludes)
            }
        }
        val styleIdx = body.indexOf(":style(")
        if (styleIdx > 0 && body.endsWith(")")) {
            val sel = body.substring(0, styleIdx).trim()
            val arg = body.substring(styleIdx + 7, body.length - 1).trim()
            if (sel.isNotEmpty() && arg.isNotEmpty() && isSafeCssSelector(sel)) {
                return ProceduralCosmeticRule(sel, ProceduralActionType.STYLE, arg, includes, excludes)
            }
        }
        if (body.endsWith(":remove()")) {
            val sel = body.removeSuffix(":remove()").trim()
            if (sel.isNotEmpty() && isSafeCssSelector(sel)) {
                return ProceduralCosmeticRule(sel, ProceduralActionType.REMOVE, "", includes, excludes)
            }
        }
        return null
    }

    private fun parseDomainSpec(raw: String): Pair<Set<String>, Set<String>> {
        if (raw.isBlank()) return emptySet<String>() to emptySet()
        val includes = hashSetOf<String>()
        val excludes = hashSetOf<String>()
        raw.split(',').forEach { token ->
            val t = token.trim()
            if (t.startsWith("~")) {
                normalizeHost(t.removePrefix("~"))?.let(excludes::add)
            } else if (t.isNotEmpty()) {
                normalizeHost(t)?.let(includes::add)
            }
        }
        return includes to excludes
    }

    private fun isSafeCssSelector(selector: String): Boolean {
        if (selector.isBlank() || selector.length > 180) return false
        if (selector.startsWith("^") || selector.startsWith("+js(")) return false
        val trimmedSel = selector.trim()
        if (trimmedSel.startsWith(",") || trimmedSel.endsWith(",") || ",," in trimmedSel) return false
        val lower = trimmedSel.lowercase(Locale.ROOT)
        if (lower in BARE_DANGEROUS_SELECTORS) return false
        if (":has-text(" in lower ||
            ":-abp-" in lower ||
            ":xpath(" in lower ||
            ":matches-css(" in lower ||
            ":matches-attr(" in lower ||
            ":matches-path(" in lower ||
            ":upward(" in lower ||
            ":remove(" in lower ||
            ":style(" in lower ||
            ":watch-attr(" in lower ||
            ":nth-ancestor(" in lower ||
            "{" in lower ||
            "}" in lower ||
            ";" in lower ||
            "/*" in lower ||
            "*/" in lower ||
            "\n" in lower ||
            "\r" in lower
        ) {
            return false
        }
        return true
    }

    private fun parseRuleLine(
        rawLine: String,
        removeParamsOut: MutableSet<String>
    ): CompiledAbpRule? {
        var isException = false
        var body = rawLine
        if (body.startsWith("@@")) {
            isException = true
            body = body.removePrefix("@@")
        }

        val isBareRegex = body.startsWith("/") && body.endsWith("/") && body.length > 2
        val dollarIdx = if (isBareRegex) -1 else body.lastIndexOf('$')
        val patternPart = if (dollarIdx >= 0) body.substring(0, dollarIdx) else body
        val optionsPart = if (dollarIdx >= 0) body.substring(dollarIdx + 1) else ""

        var thirdParty: Boolean? = null
        val types = mutableSetOf<RequestResourceType>()
        val includeDomains = mutableSetOf<String>()
        val excludeDomains = mutableSetOf<String>()
        var cspPolicy: String? = null
        var hasRemoveParamOnly = false
        var hasUnsupportedModifier = false
        val pendingGlobalRemoveParams = mutableListOf<String>()

        if (optionsPart.isNotBlank()) {
            val opts = optionsPart.split(',')
            for (optRaw in opts) {
                val opt = optRaw.trim().lowercase(Locale.ROOT)
                if (opt.isEmpty()) continue
                when {
                    opt == "badfilter" ||
                        opt == "generichide" || opt == "ghide" ||
                        opt == "elemhide" || opt == "ehide" ||
                        opt == "specifichide" || opt == "shide" ||
                        opt == "genericblock" -> return null
                    opt == "third-party" || opt == "3p" -> thirdParty = true
                    opt == "~third-party" || opt == "1p" || opt == "first-party" -> thirdParty = false
                    opt == "script" -> types.add(RequestResourceType.SCRIPT)
                    opt == "xmlhttprequest" || opt == "xhr" -> types.add(RequestResourceType.XHR)
                    opt == "document" || opt == "doc" -> types.add(RequestResourceType.DOCUMENT)
                    opt == "subdocument" || opt == "frame" -> types.add(RequestResourceType.SUBDOCUMENT)
                    opt == "image" -> types.add(RequestResourceType.IMAGE)
                    opt == "media" -> types.add(RequestResourceType.MEDIA)
                    opt == "stylesheet" || opt == "css" -> types.add(RequestResourceType.STYLESHEET)
                    opt == "ping" || opt == "beacon" -> types.add(RequestResourceType.PING)
                    opt == "popup" -> types.add(RequestResourceType.POPUP)
                    opt == "important" || opt == "all" || opt == "match-case" -> Unit
                    opt.startsWith("domain=") || opt.startsWith("from=") -> {
                        val rawDomains = opt.substringAfter('=')
                        var hasIncludeSpec = false
                        rawDomains.split('|').forEach { d ->
                            val cleanD = d.trim()
                            if (cleanD.isEmpty()) return@forEach
                            if (cleanD.startsWith("~")) {
                                val host = normalizeHost(cleanD.removePrefix("~"))
                                if (host != null && host.contains('.') && '*' !in host && '/' !in host) {
                                    excludeDomains.add(host)
                                }
                            } else {
                                hasIncludeSpec = true
                                val host = normalizeHost(cleanD)
                                if (host != null && host.contains('.') && '*' !in host && '/' !in host) {
                                    includeDomains.add(host)
                                }
                            }
                        }
                        if (hasIncludeSpec && includeDomains.isEmpty()) {
                            return null
                        }
                    }
                    opt.startsWith("removeparam=") -> {
                        if (isException || (patternPart.isNotBlank() && patternPart != "*")) {
                            return null
                        }
                        val paramSpec = opt.removePrefix("removeparam=")
                        paramSpec.split('|').forEach { p ->
                            val cleanP = p.trim().lowercase(Locale.ROOT)
                            if (cleanP.length >= 3 &&
                                !cleanP.startsWith("/") &&
                                !cleanP.startsWith("~") &&
                                cleanP.all { it.isLetterOrDigit() || it == '_' || it == '-' } &&
                                cleanP !in SAFE_QUERY_PARAMS
                            ) {
                                pendingGlobalRemoveParams.add(cleanP)
                            }
                        }
                        hasRemoveParamOnly = true
                    }
                    opt.startsWith("csp=") -> {
                        val policy = optRaw.trim().substringAfter("=").trim()
                        if (policy.isEmpty()) return null
                        cspPolicy = policy
                    }
                    opt.startsWith("redirect=") || opt.startsWith("redirect-rule=") || opt.startsWith("rewrite=") -> {
                        // Safe only when scoped to an anchored host or domain; never allow unscoped wildcard redirects
                        hasUnsupportedModifier = true
                    }
                    else -> {
                        // Reject unknown modifiers (to=, denyallow=, header=, permissions=, method=, ~script, etc.)
                        // so ignoring a narrowing condition never turns a rule into a global blocker.
                        return null
                    }
                }
            }
        }

        if (hasRemoveParamOnly) {
            if (includeDomains.isEmpty() && excludeDomains.isEmpty()) {
                removeParamsOut.addAll(pendingGlobalRemoveParams)
            }
            return null
        }

        var anchoredHost: String? = null
        var matcher: AbpPatternMatcher? = null

        if (patternPart.startsWith("/") && patternPart.endsWith("/") && patternPart.length > 2) {
            val compiledRegex = runCatching {
                Regex(patternPart.substring(1, patternPart.length - 1), RegexOption.IGNORE_CASE)
            }.getOrNull() ?: return null
            matcher = AbpPatternMatcher(regex = compiledRegex)
        } else if (patternPart.startsWith("||")) {
            val afterAnchor = patternPart.removePrefix("||")
            val slashPos = afterAnchor.indexOf('/')
            val caretPos = afterAnchor.indexOf('^')
            val starPos = afterAnchor.indexOf('*')
            val endHost = listOf(slashPos, caretPos, starPos).filter { it >= 0 }.minOrNull() ?: afterAnchor.length
            val candidateHost = normalizeHost(afterAnchor.substring(0, endHost))
            if (candidateHost != null && candidateHost.contains('.')) {
                anchoredHost = candidateHost
                val remainder = afterAnchor.substring(endHost)
                val isPureDomainEnd = remainder.isEmpty() || remainder == "^"
                if (!isPureDomainEnd) {
                    val tailPattern = remainder.trimStart('^')
                    if (tailPattern.isNotEmpty()) {
                        matcher = if (!tailPattern.contains('*') && !tailPattern.contains('^') && !tailPattern.endsWith('|')) {
                            AbpPatternMatcher(literalNeedle = tailPattern)
                        } else {
                            AbpPatternMatcher(abpGlob = patternPart)
                        }
                    }
                }
            } else {
                matcher = AbpPatternMatcher(abpGlob = patternPart)
            }
        } else if (patternPart.isNotEmpty() && patternPart != "*") {
            matcher = if (!patternPart.startsWith("|") && !patternPart.endsWith("|") && !patternPart.contains('*') && !patternPart.contains('^')) {
                AbpPatternMatcher(literalNeedle = patternPart)
            } else {
                AbpPatternMatcher(abpGlob = patternPart)
            }
        }

        if (hasUnsupportedModifier && anchoredHost == null && includeDomains.isEmpty()) {
            return null
        }

        // Guard against unscoped wildcards or overly short/scheme-only patterns that could block normal CSS/JS
        if (anchoredHost == null && matcher == null) {
            if (includeDomains.isEmpty() || (types.isEmpty() && thirdParty != true)) {
                return null
            }
        }
        if (anchoredHost == null && includeDomains.isEmpty()) {
            val meaningful = patternPart
                .removePrefix("||")
                .removePrefix("|")
                .removeSuffix("|")
                .replace("https://", "", ignoreCase = true)
                .replace("http://", "", ignoreCase = true)
                .replace("://", "")
                .filter { it != '*' && it != '^' && it != '|' }
            val significantAlnum = meaningful.count { it.isLetterOrDigit() }
            if (meaningful.length < 4 ||
                significantAlnum < 3 ||
                meaningful.lowercase(Locale.ROOT) in GENERIC_PATTERN_BLOCKLIST
            ) {
                return null
            }
        }

        val lowerRaw = rawLine.lowercase(Locale.ROOT)
        val category = when {
            "youtube" in lowerRaw || "ad_break" in lowerRaw || "midroll" in lowerRaw || "videoplayback" in lowerRaw -> BlockCategory.YOUTUBE_AD
            "pop" in lowerRaw || "afu.php" in lowerRaw || "ntfc" in lowerRaw || "redirect" in lowerRaw || RequestResourceType.POPUP in types -> BlockCategory.POPUP_REDIRECT
            "analytics" in lowerRaw || "collect" in lowerRaw || "beacon" in lowerRaw || "telemetry" in lowerRaw || "pixel" in lowerRaw -> BlockCategory.TRACKER
            else -> BlockCategory.AD
        }

        val tokens = if (anchoredHost == null && cspPolicy == null) {
            extractRuleTokens(patternPart)
        } else {
            emptyList()
        }

        return CompiledAbpRule(
            rawRule = rawLine,
            isException = isException,
            anchoredHost = anchoredHost,
            patternMatcher = matcher,
            thirdPartyOnly = thirdParty,
            resourceTypes = types,
            includeDomains = includeDomains,
            excludeDomains = excludeDomains,
            category = category,
            cspPolicy = cspPolicy,
            indexTokens = tokens
        )
    }

    private fun extractRuleTokens(pattern: String): List<String> {
        if (pattern.isBlank() || pattern.startsWith("/") && pattern.endsWith("/")) return emptyList()
        val tokens = ArrayList<String>(4)
        var start = -1
        for (i in 0..pattern.length) {
            val ch = if (i < pattern.length) pattern[i] else '\u0000'
            val isAlnum = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'
            if (isAlnum) {
                if (start < 0) start = i
            } else if (start >= 0) {
                val len = i - start
                if (len >= 3) {
                    // Only safe if not immediately bounded by '*' wildcard on that side unless len >= 4
                    val leftWild = start > 0 && pattern[start - 1] == '*'
                    val rightWild = i < pattern.length && pattern[i] == '*'
                    if (!leftWild && !rightWild) {
                        val tok = pattern.substring(start, i).lowercase(Locale.ROOT)
                        if (tok !in NOISE_TOKENS) {
                            tokens.add(tok)
                        }
                    }
                }
                start = -1
            }
        }
        return tokens
    }

    private fun extractUrlTokens(url: String): List<String> {
        val tokens = ArrayList<String>(16)
        val seen = HashSet<String>(24)
        var start = -1
        for (i in 0..url.length) {
            val ch = if (i < url.length) url[i] else '\u0000'
            val isAlnum = ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9'
            if (isAlnum) {
                if (start < 0) start = i
            } else if (start >= 0) {
                val len = i - start
                if (len >= 3) {
                    val tok = url.substring(start, i).lowercase(Locale.ROOT)
                    if (tok !in NOISE_TOKENS && seen.add(tok)) {
                        tokens.add(tok)
                    }
                }
                start = -1
            }
        }
        return tokens
    }

    private fun categorizeHost(host: String): BlockCategory {
        return when {
            "analytics" in host || "metrics" in host || "telemetry" in host || "scorecard" in host ||
                "quantserve" in host || "hotjar" in host || "clarity" in host || "yandex" in host -> BlockCategory.TRACKER
            "pop" in host || "click" in host || "redirect" in host -> BlockCategory.POPUP_REDIRECT
            else -> BlockCategory.AD
        }
    }

    private fun isYouTubeAdVideoPlayback(url: String): Boolean {
        val qIdx = url.indexOf('?')
        if (qIdx < 0) return false
        val q = url.substring(qIdx).lowercase(Locale.ROOT)
        return q.contains("&oad=") ||
            q.contains("?oad=") ||
            q.contains("&ctier=l") ||
            q.contains("&adformat=") ||
            q.contains("&ad_type=")
    }

    private fun isSameSite(hostA: String, hostB: String): Boolean {
        if (hostA == hostB) return true
        if (hostMatchesDomain(hostA, hostB) || hostMatchesDomain(hostB, hostA)) return true
        val regA = getRegistrableDomain(hostA)
        val regB = getRegistrableDomain(hostB)
        return regA != null && regA == regB
    }

    private fun hostMatchesDomain(host: String, domain: String): Boolean {
        if (host == domain) return true
        val domainLen = domain.length
        val hostLen = host.length
        if (hostLen <= domainLen || hostLen - domainLen - 1 < 0) return false
        if (host[hostLen - domainLen - 1] != '.') return false
        return host.regionMatches(hostLen - domainLen, domain, 0, domainLen, ignoreCase = false)
    }

    private fun matchesHostSet(host: String, set: Set<String>): Boolean {
        return findMatchingHostInSet(host, set) != null
    }

    private fun findMatchingHostInSet(host: String, set: Set<String>): String? {
        if (set.isEmpty()) return null
        if (host in set) return host
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val parent = host.substring(dotIdx + 1)
            if (parent in set) return parent
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return null
    }

    private fun jsQuote(value: String): String = buildString(value.length + 4) {
        append('"')
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> Unit
                '\t' -> append("\\t")
                '<' -> append("\\u003C")
                '>' -> append("\\u003E")
                else -> append(ch)
            }
        }
        append('"')
    }

    companion object {
        private const val MAX_LOGS_PER_TAB = 160
        private const val TELEMETRY_THROTTLE_MS = 180L
        private const val MAX_DECISION_CACHE_SIZE = 8192
        private const val MAX_HOST_CACHE_SIZE = 1024
        private const val MAX_GENERIC_COSMETICS = 600

        private val MULTI_PART_PUBLIC_SUFFIXES = hashSetOf(
            "co.uk", "org.uk", "ac.uk", "gov.uk",
            "com.mx", "org.mx", "gob.mx", "edu.mx",
            "com.ar", "org.ar", "gov.ar", "com.br", "org.br",
            "com.es", "org.es", "gob.es", "com.co", "com.cl", "com.pe",
            "co.jp", "ne.jp", "or.jp", "com.au", "net.au", "org.au",
            "co.nz", "co.in", "co.za", "co.kr", "com.tw", "com.hk", "com.sg"
        )

        /**
         * Lightweight eTLD+1 registrable domain extractor covering common multi-part ccTLDs
         * so subdomains sharing a real root site (e.g. cdn.site.com + www.site.com) stay
         * first-party while unrelated domains under .co.uk/.com.mx remain third-party.
         */
        fun getRegistrableDomain(host: String?): String? {
            val clean = normalizeHost(host) ?: return null
            if (clean.isEmpty() || clean.all { it.isDigit() || it == '.' }) return clean
            val parts = clean.split('.')
            if (parts.size <= 2) return clean
            val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
            return if (lastTwo in MULTI_PART_PUBLIC_SUFFIXES && parts.size >= 3) {
                "${parts[parts.size - 3]}.$lastTwo"
            } else {
                lastTwo
            }
        }

        private val NOISE_TOKENS = hashSetOf(
            "http", "https", "www", "com", "net", "org", "html", "htm", "php", "asp", "aspx", "jsp"
        )

        private val BARE_DANGEROUS_SELECTORS = hashSetOf(
            "*", "html", "body", "head", "main", "header", "footer", "nav",
            "section", "article", "aside", "div", "span", "p", "a", "img",
            "ul", "ol", "li", "table", "tbody", "tr", "td", "th",
            "script", "style", "link", "iframe", "video", "audio", "source",
            "form", "input", "button", "select", "textarea", "label",
            "#app", "#root", "#main", "#content", "#wrapper", "#container", "#page",
            ".app", ".root", ".main", ".content", ".wrapper", ".container", ".page"
        )

        private val GENERIC_PATTERN_BLOCKLIST = hashSetOf(
            ".com", ".com/", ".net", ".net/", ".org", ".org/",
            ".css", ".js", ".mjs", ".json", ".html", ".htm", ".php", ".xml",
            ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".woff", ".woff2", ".ttf"
        )

        private val SAFE_QUERY_PARAMS = hashSetOf(
            "url", "src", "ref", "tab", "page", "view", "type", "mode", "lang",
            "sort", "next", "redirect", "token", "code", "state", "query", "search"
        )

        fun normalizeHost(host: String?): String? {
            if (host == null) return null
            val trimmed = host.trim()
            if (trimmed.isEmpty()) return null
            var end = trimmed.length
            while (end > 0 && trimmed[end - 1] == '.') end--
            if (end == 0) return null
            var hasUpper = false
            for (i in 0 until end) {
                val c = trimmed[i]
                if (c in 'A'..'Z') {
                    hasUpper = true
                    break
                }
            }
            val clean = if (end == trimmed.length) trimmed else trimmed.substring(0, end)
            return if (hasUpper) clean.lowercase(Locale.ROOT) else clean
        }

        fun extractHostLower(url: String): String? {
            val schemeIdx = url.indexOf("://")
            if (schemeIdx < 0) return null
            val hostStart = schemeIdx + 3
            var authEnd = url.length
            for (i in hostStart until url.length) {
                val c = url[i]
                if (c == '/' || c == '?' || c == '#') {
                    authEnd = i
                    break
                }
            }
            if (authEnd <= hostStart) return null
            var start = hostStart
            val atIdx = url.lastIndexOf('@', authEnd - 1)
            if (atIdx >= start) start = atIdx + 1
            if (start >= authEnd) return null

            val hostEnd: Int
            if (url[start] == '[') {
                val closeIdx = url.indexOf(']', start + 1)
                if (closeIdx < 0 || closeIdx >= authEnd) return null
                hostEnd = closeIdx + 1
            } else {
                var colonIdx = -1
                for (i in start until authEnd) {
                    if (url[i] == ':') {
                        colonIdx = i
                        break
                    }
                }
                hostEnd = if (colonIdx >= 0) colonIdx else authEnd
            }
            var cleanEnd = hostEnd
            while (cleanEnd > start && url[cleanEnd - 1] == '.') cleanEnd--
            if (cleanEnd <= start) return null
            var hasUpper = false
            for (i in start until cleanEnd) {
                val c = url[i]
                if (c in 'A'..'Z') {
                    hasUpper = true
                    break
                }
            }
            val raw = url.substring(start, cleanEnd)
            return if (hasUpper) raw.lowercase(Locale.ROOT) else raw
        }

        // Auth, SSO, CAPTCHA, and payment gateways kept functional automatically
        val AUTH_AND_PAYMENT_ALLOWLIST = hashSetOf(
            "accounts.google.com",
            "apis.google.com",
            "appleid.apple.com",
            "login.microsoftonline.com",
            "login.live.com",
            "auth0.com",
            "okta.com",
            "stripe.com",
            "js.stripe.com",
            "checkout.stripe.com",
            "paypal.com",
            "paypalobjects.com",
            "mercadopago.com",
            "mercadopago.com.mx",
            "mercadopago.com.ar",
            "adyen.com",
            "braintreegateway.com",
            "redsys.es",
            "challenges.cloudflare.com",
            "hcaptcha.com",
            "recaptcha.net",
            "fonts.googleapis.com",
            "fonts.gstatic.com",
            "www.gstatic.com"
        )

        private val DEFAULT_REMOVE_PARAMS = setOf(
            "fbclid", "gclid", "dclid", "msclkid", "yclid", "gbraid", "wbraid",
            "mc_eid", "mc_cid", "_hsenc", "_hsmi", "igshid",
            "s_kwcid", "wickedid", "oly_anon_id", "oly_enc_id", "vero_id", "_ga"
        )

        private val DEFAULT_ABP_RULES = listOf(
            "! --- YouTube ad & tracking rules (preserves main video streams) ---",
            "||youtube.com/youtubei/v1/player/ad_break^",
            "||youtube.com/api/stats/ads^",
            "||youtube.com/api/stats/atr^",
            "||youtube.com/ptracking^",
            "||youtube.com/get_midroll_info^",
            "||youtube.com/pagead/^",
            "||doubleclick.net^",
            "||googleadservices.com^",
            "||googlesyndication.com^",
            "||adtrafficquality.google^",
            "||imasdk.googleapis.com^",
            "@@||googlevideo.com/videoplayback^",
            "@@||ytimg.com^",
            "@@||ggpht.com^",
            "! --- Adult / streaming pop-under, affiliate & push networks ---",
            "||exoclick.com^",
            "||exosrv.com^",
            "||exdynsrv.com^",
            "||realsrv.com^",
            "||realsrv.net^",
            "||magsrv.com^",
            "||tsyndicate.com^",
            "||tsyndicate.net^",
            "||runative-syndicate.com^",
            "||adtng.com^",
            "||juicyads.com^",
            "||trafficjunky.net^",
            "||trafficstars.com^",
            "||trafficfactory.biz^",
            "||traficfactory.com^",
            "||trafficforce.com^",
            "||adsterra.com^",
            "||adsterratools.com^",
            "||highperformanceformat.com^",
            "||profitabledisplaynetwork.com^",
            "||topcreativeformat.com^",
            "||propellerads.com^",
            "||monetag.com^",
            "||onmarshtomorrow.com^",
            "||acscdn.com^",
            "||popads.net^",
            "||popads.media^",
            "||popcash.net^",
            "||popmyads.com^",
            "||popunder.net^",
            "||popunderjs.com^",
            "||clickadu.com^",
            "||clickaine.com^",
            "||clickadilla.com^",
            "||hilltopads.net^",
            "||admaven.com^",
            "||ad-maven.com^",
            "||adcash.com^",
            "||galaksion.com^",
            "||evadav.com^",
            "||richads.com^",
            "||richpush.co^",
            "||rollerads.com^",
            "||pushame.com^",
            "||pushance.com^",
            "||pushground.com^",
            "||mondiad.com^",
            "||zeropark.com^",
            "||adspyglass.com^",
            "||adspyglass.net^",
            "||ero-advertising.com^",
            "||ero-advertising.net^",
            "||ero-ads.com^",
            "||eroadvertising.com^",
            "||plugrush.com^",
            "||adxpansion.com^",
            "||twinred.com^",
            "||twinrdsrv.com^",
            "||twinrdengine.com^",
            "||strpst.com^",
            "||crakrevenue.com^",
            "||irtyd.com^",
            "||betteradsystem.com^",
            "||lospollos.com^",
            "||doublepimp.com^",
            "||adsco.re^",
            "||onclickads.net^",
            "||onclickmax.com^",
            "||onclickalgo.com^",
            "||onclkds.com^",
            "||onclckds.com^",
            "||dolohen.com^",
            "||dtscout.com^",
            "||adnium.com^",
            "||adsupply.com^",
            "||algovid.com^",
            "||buzzonclick.com^",
            "||clksite.com^",
            "||chaturbate.com^\$third-party,subdocument,popup",
            "||stripchat.com^\$third-party,subdocument,popup",
            "||bongacams.com^\$third-party,subdocument,popup",
            "||livejasmin.com^\$third-party,subdocument,popup",
            "||camsoda.com^\$third-party,subdocument,popup",
            "! --- Trackers, CNAME-cloaked endpoints, SSPs & generic 3P ad scripts ---",
            "||googletagmanager.com^",
            "||google-analytics.com^",
            "||taboola.com^",
            "||outbrain.com^",
            "||mgid.com^",
            "||revcontent.com^",
            "||adskeeper.com^",
            "||criteo.com^",
            "||criteo.net^",
            "||pubmatic.com^",
            "||adnxs.com^",
            "||rubiconproject.com^",
            "||openx.net^",
            "||casalemedia.com^",
            "||smartadserver.com^",
            "||scorecardresearch.com^",
            "||hotjar.com^",
            "||clarity.ms^",
            "||mc.yandex.ru^",
            "||2o7.net^",
            "||omtrdc.net^",
            "||eulerian.net^",
            "||pardot.com^",
            "||onesignal.com^\$third-party",
            "||izooto.com^\$third-party",
            "||pushwoosh.com^\$third-party",
            "||*/afu.php^*\$third-party",
            "||*/ntfc.php^*\$third-party",
            "||*/pop.js^*\$third-party,script",
            "||*/popunder.js^*\$third-party,script",
            "||*/popunder^*\$third-party",
            "||*/popmagic^*\$third-party",
            "||*/adframe^*\$third-party,subdocument",
            "||*/popup^*\$third-party,popup",
            "||*/go/*\$third-party,popup",
            "||*/out/*\$third-party,popup",
            "||*/away/*\$third-party,popup",
            "*aff_id=*\$third-party,popup",
            "*click_id=*\$third-party,popup",
            "*clickid=*\$third-party,popup",
            "*zoneid=*\$third-party,popup",
            "*subid=*\$third-party,popup",
            "|https://*/vast.xml\$third-party,xmlhttprequest",
            "|https://*/vmap.xml\$third-party,xmlhttprequest",
            "*\$removeparam=fbclid|gclid|dclid|msclkid|yclid|gbraid|wbraid|mc_eid|mc_cid|_hsenc|_hsmi|igshid",
            "! --- Built-in anti-adblock & YouTube scriptlets ---",
            "##+js(set-constant, canRunAds, true)",
            "##+js(set-constant, isAdBlockActive, false)",
            "##+js(set-constant, adblock_detected, false)",
            "youtube.com##+js(json-prune, adPlacements playerAds adSlots)"
        )
    }
}
