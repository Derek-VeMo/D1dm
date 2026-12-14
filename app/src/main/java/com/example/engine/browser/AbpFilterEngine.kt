package com.example.engine.browser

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

private data class CompiledAbpRule(
    val rawRule: String,
    val isException: Boolean,
    val anchoredHost: String?,
    val regex: Regex?,
    val literalNeedle: String?,
    val thirdPartyOnly: Boolean?,
    val resourceTypes: Set<RequestResourceType>,
    val includeDomains: Set<String>,
    val excludeDomains: Set<String>,
    val category: BlockCategory,
    val cspPolicy: String? = null
)

/**
 * In-process ABP/uBO rule compiler and microsecond request evaluator with:
 * - ||, ^, @@, $third-party, $script, $xmlhttprequest, $document, $subdocument, $domain, $removeparam, $csp
 * - O(1) host-suffix hash buckets + compiled fallback patterns
 * - Auth & payment gateway compatibility allowlist
 * - Per-tab isolation, per-domain pause, and bounded ring-buffer debug console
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

    @Volatile
    private var currentListRules: List<String> = emptyList()

    @Volatile
    private var currentCustomRules: List<String> = emptyList()

    // Compiled rule stores swapped atomically on hot-reload
    @Volatile
    private var compiledIndex: RuleIndex = compileRules(DEFAULT_ABP_RULES).also {
        _engineRuleStats.value = it.stats
    }

    // Small per-host negative/positive LRU cache bounded to avoid memory leaks in long sessions
    private val decisionCache = ConcurrentHashMap<String, AdBlockDecision>()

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
        val blockByHost: Map<String, List<CompiledAbpRule>>,
        val allowByHost: Map<String, List<CompiledAbpRule>>,
        val generalBlockRules: List<CompiledAbpRule>,
        val generalAllowRules: List<CompiledAbpRule>,
        val cspRules: List<CompiledAbpRule>,
        val removeParamNames: Set<String>,
        val genericCosmeticSelectors: List<String>,
        val cosmeticHideByDomain: Map<String, List<CosmeticRule>>,
        val cosmeticExceptByDomain: Map<String, List<String>>,
        val genericScriptlets: List<ScriptletRule>,
        val scriptletsByDomain: Map<String, List<ScriptletRule>>,
        val scriptletExceptByDomain: Map<String, List<String>>,
        val stats: EngineRuleStats
    )

    fun reloadRules(extraRules: List<String>) {
        currentCustomRules = extraRules
        val nextIndex = compileRules(DEFAULT_ABP_RULES + currentListRules + currentCustomRules)
        compiledIndex = nextIndex
        _engineRuleStats.value = nextIndex.stats
        decisionCache.clear()
    }

    fun reloadFilterPacks(packRules: List<String>, customRules: List<String>? = null) {
        currentListRules = packRules
        if (customRules != null) {
            currentCustomRules = customRules
        }
        val nextIndex = compileRules(DEFAULT_ABP_RULES + currentListRules + currentCustomRules)
        compiledIndex = nextIndex
        _engineRuleStats.value = nextIndex.stats
        decisionCache.clear()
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
        _logsByTab.update { it - tabId }
        _statsByTab.update { it - tabId }
        _incognitoPausedByTab.update { it - tabId }
    }

    fun clearTabLogs(tabId: String) {
        _logsByTab.update { it - tabId }
    }

    fun recordCustomEvent(
        tabId: String,
        pageHost: String?,
        requestUrl: String,
        resourceType: RequestResourceType,
        matchedRule: String,
        category: BlockCategory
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
        _logsByTab.update { current ->
            val prev = current[tabId].orEmpty()
            val updated = (listOf(entry) + prev).take(MAX_LOGS_PER_TAB)
            current + (tabId to updated)
        }
        _statsByTab.update { current ->
            val prev = current[tabId] ?: TabShieldStats()
            val next = when (category) {
                BlockCategory.POPUP_REDIRECT -> prev.copy(blockedPopups = prev.blockedPopups + 1)
                BlockCategory.PARAM_STRIP -> prev.copy(strippedParams = prev.strippedParams + 1)
                else -> prev.copy(blockedAds = prev.blockedAds + 1)
            }
            current + (tabId to next)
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

        // Never block critical login/SSO/CAPTCHA/payment flows unless explicit ad path
        if (matchesHostSet(reqHost, AUTH_AND_PAYMENT_ALLOWLIST)) {
            return AdBlockDecision(blocked = false)
        }

        // YouTube ad videoplayback suppression while keeping main video stream intact
        if (reqHost.endsWith("googlevideo.com") && isYouTubeAdVideoPlayback(requestUrl)) {
            return AdBlockDecision(
                blocked = true,
                matchedRule = "||googlevideo.com/videoplayback*&ctier=L|oad=|adformat=",
                category = BlockCategory.YOUTUBE_AD
            )
        }

        val isThirdParty = cleanPageHost != null && !isSameSite(reqHost, cleanPageHost)
        val cacheKey = "${reqHost}|${cleanPageHost.orEmpty()}|${resourceType.ordinal}|${requestUrl.length}|${requestUrl.hashCode()}"
        decisionCache[cacheKey]?.let { return it }

        val idx = compiledIndex

        // 1. Check exception (@@) rules first
        val allowCandidates = collectHostRules(reqHost, idx.allowByHost) + idx.generalAllowRules
        for (rule in allowCandidates) {
            if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                val allowed = AdBlockDecision(blocked = false, matchedRule = rule.rawRule)
                cacheDecision(cacheKey, allowed)
                return allowed
            }
        }

        // 2. Check host-indexed blocking rules
        val hostRules = collectHostRules(reqHost, idx.blockByHost)
        for (rule in hostRules) {
            if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                val blocked = AdBlockDecision(
                    blocked = true,
                    matchedRule = rule.rawRule,
                    category = rule.category
                )
                cacheDecision(cacheKey, blocked)
                return blocked
            }
        }

        // 3. Check general path/pattern blocking rules
        for (rule in idx.generalBlockRules) {
            if (matchesRule(rule, requestUrl, reqHost, cleanPageHost, isThirdParty, resourceType)) {
                val blocked = AdBlockDecision(
                    blocked = true,
                    matchedRule = rule.rawRule,
                    category = rule.category
                )
                cacheDecision(cacheKey, blocked)
                return blocked
            }
        }

        val cleanDecision = AdBlockDecision(blocked = false)
        cacheDecision(cacheKey, cleanDecision)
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
        val excludedSelectors = collectHostStrings(cleanHost, idx.cosmeticExceptByDomain).toHashSet()
        val selectors = LinkedHashSet<String>()

        idx.genericCosmeticSelectors.forEach { sel ->
            if (sel !in excludedSelectors) selectors.add(sel)
        }
        collectHostCosmetics(cleanHost, idx.cosmeticHideByDomain).forEach { rule ->
            val excluded = rule.excludeDomains.isNotEmpty() && matchesHostSet(cleanHost, rule.excludeDomains)
            if (!excluded && rule.selector !in excludedSelectors) {
                selectors.add(rule.selector)
            }
        }
        if (selectors.isEmpty()) return ""
        return selectors.take(600).joinToString(",") +
            "{display:none!important;visibility:hidden!important;height:0!important;min-height:0!important;margin:0!important;padding:0!important;}"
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
        val excludedDirectives = collectHostStrings(cleanHost, idx.scriptletExceptByDomain).toHashSet()
        val active = mutableListOf<ScriptletLibrary.ParsedScriptlet>()

        idx.genericScriptlets.forEach { rule ->
            val excluded = rule.excludeDomains.isNotEmpty() && matchesHostSet(cleanHost, rule.excludeDomains)
            if (!excluded && rule.parsed.rawDirective !in excludedDirectives) {
                active.add(rule.parsed)
            }
        }
        collectHostScriptlets(cleanHost, idx.scriptletsByDomain).forEach { rule ->
            val excluded = rule.excludeDomains.isNotEmpty() && matchesHostSet(cleanHost, rule.excludeDomains)
            if (!excluded && rule.parsed.rawDirective !in excludedDirectives) {
                active.add(rule.parsed)
            }
        }
        return ScriptletLibrary.buildCombinedScript(active)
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

    private fun cacheDecision(key: String, decision: AdBlockDecision) {
        if (decisionCache.size > MAX_DECISION_CACHE_SIZE) {
            decisionCache.clear()
        }
        decisionCache[key] = decision
    }

    private fun collectHostRules(
        host: String,
        map: Map<String, List<CompiledAbpRule>>
    ): List<CompiledAbpRule> {
        val direct = map[host]
        var result: MutableList<CompiledAbpRule>? = direct?.toMutableList()
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val parent = host.substring(dotIdx + 1)
            val list = map[parent]
            if (list != null) {
                if (result == null) result = mutableListOf()
                result.addAll(list)
            }
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return result ?: emptyList()
    }

    private fun collectHostStrings(
        host: String,
        map: Map<String, List<String>>
    ): List<String> {
        if (map.isEmpty()) return emptyList()
        var result: MutableList<String>? = map[host]?.toMutableList()
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val parent = host.substring(dotIdx + 1)
            map[parent]?.let { list ->
                if (result == null) result = mutableListOf()
                result!!.addAll(list)
            }
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return result ?: emptyList()
    }

    private fun collectHostCosmetics(
        host: String,
        map: Map<String, List<CosmeticRule>>
    ): List<CosmeticRule> {
        if (map.isEmpty()) return emptyList()
        var result: MutableList<CosmeticRule>? = map[host]?.toMutableList()
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val parent = host.substring(dotIdx + 1)
            map[parent]?.let { list ->
                if (result == null) result = mutableListOf()
                result!!.addAll(list)
            }
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return result ?: emptyList()
    }

    private fun collectHostScriptlets(
        host: String,
        map: Map<String, List<ScriptletRule>>
    ): List<ScriptletRule> {
        if (map.isEmpty()) return emptyList()
        var result: MutableList<ScriptletRule>? = map[host]?.toMutableList()
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val parent = host.substring(dotIdx + 1)
            map[parent]?.let { list ->
                if (result == null) result = mutableListOf()
                result!!.addAll(list)
            }
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return result ?: emptyList()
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
            if (reqHost != rule.anchoredHost && !reqHost.endsWith(".${rule.anchoredHost}")) {
                return false
            }
            if (rule.regex == null && rule.literalNeedle == null) {
                return true
            }
        }

        if (rule.literalNeedle != null && !url.contains(rule.literalNeedle, ignoreCase = true)) {
            return false
        }

        return rule.regex?.containsMatchIn(url) ?: true
    }

    private fun compileRules(rawRules: List<String>): RuleIndex {
        val blockByHost = mutableMapOf<String, MutableList<CompiledAbpRule>>()
        val allowByHost = mutableMapOf<String, MutableList<CompiledAbpRule>>()
        val generalBlock = mutableListOf<CompiledAbpRule>()
        val generalAllow = mutableListOf<CompiledAbpRule>()
        val cspRules = mutableListOf<CompiledAbpRule>()
        val removeParams = DEFAULT_REMOVE_PARAMS.toMutableSet()

        val genericCosmetics = LinkedHashSet<String>()
        val cosmeticHideByDomain = mutableMapOf<String, MutableList<CosmeticRule>>()
        val cosmeticExceptByDomain = mutableMapOf<String, MutableList<String>>()

        val genericScriptlets = mutableListOf<ScriptletRule>()
        val scriptletsByDomain = mutableMapOf<String, MutableList<ScriptletRule>>()
        val scriptletExceptByDomain = mutableMapOf<String, MutableList<String>>()

        var networkCount = 0
        var cosmeticCount = 0
        var scriptletCount = 0

        rawRules.forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("!") || trimmed.startsWith("[")) return@forEach

            // Check cosmetic (#@# or ##) and scriptlet (##+js / #@#+js) rules first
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
                return@forEach
            }

            val hideIdx = trimmed.indexOf("##")
            if (hideIdx >= 0) {
                // Skip extended AdGuard/uBO procedural operators like #?# or ##^
                if (hideIdx > 0 && trimmed[hideIdx - 1] == '#') return@forEach
                val domainsPart = trimmed.substring(0, hideIdx)
                val body = trimmed.substring(hideIdx + 2).trim()
                if (body.isEmpty()) return@forEach
                val (includes, excludes) = parseDomainSpec(domainsPart)

                if (body.startsWith("+js(") && body.endsWith(")")) {
                    val parsed = ScriptletLibrary.parseDirective(body) ?: return@forEach
                    val sRule = ScriptletRule(parsed, includes, excludes)
                    if (includes.isEmpty()) {
                        genericScriptlets.add(sRule)
                    } else {
                        includes.forEach { d ->
                            scriptletsByDomain.getOrPut(d) { mutableListOf() }.add(sRule)
                        }
                    }
                    scriptletCount++
                    return@forEach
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
                return@forEach
            }

            val compiled = parseRuleLine(trimmed, removeParams) ?: return@forEach
            if (compiled.cspPolicy != null) {
                cspRules.add(compiled)
                return@forEach
            }
            networkCount++
            val host = compiled.anchoredHost
            if (compiled.isException) {
                if (host != null) {
                    allowByHost.getOrPut(host) { mutableListOf() }.add(compiled)
                } else {
                    generalAllow.add(compiled)
                }
            } else {
                if (host != null) {
                    blockByHost.getOrPut(host) { mutableListOf() }.add(compiled)
                } else {
                    generalBlock.add(compiled)
                }
            }
        }

        return RuleIndex(
            blockByHost = blockByHost,
            allowByHost = allowByHost,
            generalBlockRules = generalBlock,
            generalAllowRules = generalAllow,
            cspRules = cspRules,
            removeParamNames = removeParams,
            genericCosmeticSelectors = genericCosmetics.toList(),
            cosmeticHideByDomain = cosmeticHideByDomain,
            cosmeticExceptByDomain = cosmeticExceptByDomain,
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
        val lower = selector.lowercase(Locale.ROOT)
        // Skip procedural uBO/ABP/AdGuard pseudo-selectors unsupported in native <style>
        if (":has-text(" in lower ||
            ":-abp-" in lower ||
            ":xpath(" in lower ||
            ":matches-css(" in lower ||
            ":matches-attr(" in lower ||
            ":upward(" in lower ||
            ":remove(" in lower ||
            ":style(" in lower ||
            "{" in lower ||
            "}" in lower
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

        val dollarIdx = body.lastIndexOf('$')
        val patternPart = if (dollarIdx >= 0) body.substring(0, dollarIdx) else body
        val optionsPart = if (dollarIdx >= 0) body.substring(dollarIdx + 1) else ""

        var thirdParty: Boolean? = null
        val types = mutableSetOf<RequestResourceType>()
        val includeDomains = mutableSetOf<String>()
        val excludeDomains = mutableSetOf<String>()
        var cspPolicy: String? = null
        var hasRemoveParamOnly = false

        if (optionsPart.isNotBlank()) {
            optionsPart.split(',').forEach { optRaw ->
                val opt = optRaw.trim().lowercase(Locale.ROOT)
                when {
                    opt == "third-party" || opt == "3p" -> thirdParty = true
                    opt == "~third-party" || opt == "1p" || opt == "first-party" -> thirdParty = false
                    opt == "script" -> types.add(RequestResourceType.SCRIPT)
                    opt == "xmlhttprequest" || opt == "xhr" -> types.add(RequestResourceType.XHR)
                    opt == "document" -> types.add(RequestResourceType.DOCUMENT)
                    opt == "subdocument" -> types.add(RequestResourceType.SUBDOCUMENT)
                    opt == "image" -> types.add(RequestResourceType.IMAGE)
                    opt == "media" -> types.add(RequestResourceType.MEDIA)
                    opt == "stylesheet" -> types.add(RequestResourceType.STYLESHEET)
                    opt == "ping" || opt == "beacon" -> types.add(RequestResourceType.PING)
                    opt == "popup" -> types.add(RequestResourceType.POPUP)
                    opt.startsWith("domain=") -> {
                        opt.removePrefix("domain=").split('|').forEach { d ->
                            val cleanD = d.trim()
                            if (cleanD.startsWith("~")) {
                                normalizeHost(cleanD.removePrefix("~"))?.let(excludeDomains::add)
                            } else {
                                normalizeHost(cleanD)?.let(includeDomains::add)
                            }
                        }
                    }
                    opt.startsWith("removeparam=") -> {
                        val paramSpec = opt.removePrefix("removeparam=")
                        paramSpec.split('|').forEach { p ->
                            val cleanP = p.trim().lowercase(Locale.ROOT)
                            if (cleanP.isNotBlank() && !cleanP.startsWith("/")) {
                                removeParamsOut.add(cleanP)
                            }
                        }
                        if (patternPart.isBlank() || patternPart == "*") {
                            hasRemoveParamOnly = true
                        }
                    }
                    opt.startsWith("csp=") -> {
                        cspPolicy = optRaw.trim().substringAfter("=")
                    }
                }
            }
        }

        if (hasRemoveParamOnly) return null

        var anchoredHost: String? = null
        var regex: Regex? = null
        var literalNeedle: String? = null

        if (patternPart.startsWith("||")) {
            val afterAnchor = patternPart.removePrefix("||")
            // Pure domain rule like ||doubleclick.net^ or ||example.com/path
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
                        if (!tailPattern.contains('*') && !tailPattern.contains('^')) {
                            literalNeedle = tailPattern
                        } else {
                            regex = compileAbpPattern(patternPart)
                        }
                    }
                }
            } else {
                regex = compileAbpPattern(patternPart)
            }
        } else if (patternPart.isNotEmpty() && patternPart != "*") {
            if (!patternPart.startsWith("|") && !patternPart.contains('*') && !patternPart.contains('^')) {
                literalNeedle = patternPart
            } else {
                regex = compileAbpPattern(patternPart)
            }
        }

        val lowerRaw = rawLine.lowercase(Locale.ROOT)
        val category = when {
            "youtube" in lowerRaw || "ad_break" in lowerRaw || "midroll" in lowerRaw || "videoplayback" in lowerRaw -> BlockCategory.YOUTUBE_AD
            "pop" in lowerRaw || "afu.php" in lowerRaw || "ntfc" in lowerRaw || "redirect" in lowerRaw || RequestResourceType.POPUP in types -> BlockCategory.POPUP_REDIRECT
            "analytics" in lowerRaw || "collect" in lowerRaw || "beacon" in lowerRaw || "telemetry" in lowerRaw || "pixel" in lowerRaw -> BlockCategory.TRACKER
            else -> BlockCategory.AD
        }

        return CompiledAbpRule(
            rawRule = rawLine,
            isException = isException,
            anchoredHost = anchoredHost,
            regex = regex,
            literalNeedle = literalNeedle,
            thirdPartyOnly = thirdParty,
            resourceTypes = types,
            includeDomains = includeDomains,
            excludeDomains = excludeDomains,
            category = category,
            cspPolicy = cspPolicy
        )
    }

    private fun compileAbpPattern(pattern: String): Regex {
        val sb = StringBuilder()
        var p = pattern
        if (p.startsWith("||")) {
            sb.append("""^https?://(?:[^/]+\.)?""")
            p = p.removePrefix("||")
        } else if (p.startsWith("|")) {
            sb.append("^")
            p = p.removePrefix("|")
        }
        val endsAnchor = p.endsWith("|")
        if (endsAnchor) p = p.dropLast(1)

        for (ch in p) {
            when (ch) {
                '*' -> sb.append(".*")
                '^' -> sb.append("""(?:[^\w\-.%]|$)""")
                '.', '?', '+', '(', ')', '[', ']', '{', '}', '\\', '$', '|' -> {
                    sb.append('\\').append(ch)
                }
                else -> sb.append(ch)
            }
        }
        if (endsAnchor) sb.append("$")
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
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
        return hostA.endsWith(".$hostB") || hostB.endsWith(".$hostA")
    }

    private fun matchesHostSet(host: String, set: Set<String>): Boolean {
        if (host in set) return true
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val parent = host.substring(dotIdx + 1)
            if (parent in set) return true
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return false
    }

    companion object {
        private const val MAX_LOGS_PER_TAB = 120
        private const val MAX_DECISION_CACHE_SIZE = 2048
        private const val MAX_GENERIC_COSMETICS = 500

        fun normalizeHost(host: String?): String? {
            val clean = host?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.')
            return if (clean.isNullOrBlank()) null else clean
        }

        fun extractHostLower(url: String): String? {
            val schemeIdx = url.indexOf("://")
            if (schemeIdx < 0) return null
            val hostStart = schemeIdx + 3
            var hostEnd = url.length
            for (i in hostStart until url.length) {
                val c = url[i]
                if (c == '/' || c == '?' || c == '#' || c == ':') {
                    hostEnd = i
                    break
                }
            }
            if (hostEnd <= hostStart) return null
            val rawHost = url.substring(hostStart, hostEnd).lowercase(Locale.ROOT).trimEnd('.')
            val atIdx = rawHost.lastIndexOf('@')
            return if (atIdx >= 0) rawHost.substring(atIdx + 1).ifEmpty { null } else rawHost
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
            "fbclid", "gclid", "dclid", "msclkid", "yclid",
            "mc_eid", "mc_cid", "_hsenc", "_hsmi", "igshid",
            "s_kwcid", "wickedid", "oly_anon_id", "oly_enc_id"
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
            "! --- Trackers, SSPs, native ads & generic 3P ad scripts ---",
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
            "*\$removeparam=fbclid|gclid|dclid|msclkid|yclid|mc_eid|mc_cid|_hsenc|_hsmi|igshid",
            "! --- Built-in anti-adblock & YouTube scriptlets ---",
            "##+js(set-constant, canRunAds, true)",
            "##+js(set-constant, isAdBlockActive, false)",
            "##+js(set-constant, adblock_detected, false)",
            "youtube.com##+js(json-prune, adPlacements playerAds adSlots)"
        )
    }
}
