package com.example.engine.browser

import android.webkit.WebResourceResponse
import com.example.domain.model.AdBlockBackendKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale

/**
 * Hybrid ad, tracker, pop-up, redirect, service-worker push-ad, and cosmetic blocker.
 * Uses Brave's native `adblock-rust` engine via JNI whenever `libd1dm_adblock_jni.so` is present,
 * and seamlessly falls back to the optimized Kotlin [AbpFilterEngine] otherwise.
 */
class AdBlocker(
    val abpEngine: AbpFilterEngine = AbpFilterEngine(),
    val nativeBackend: AdBlockNativeBackend = NativeAdBlockEngine()
) {

    private val _activeBackend = MutableStateFlow(nativeBackend.backendKind)
    val activeBackend: StateFlow<AdBlockBackendKind> = _activeBackend.asStateFlow()

    val pausedDomains get() = abpEngine.pausedDomains
    val incognitoPausedByTab get() = abpEngine.incognitoPausedByTab
    val logsByTab get() = abpEngine.logsByTab
    val statsByTab get() = abpEngine.statsByTab
    val engineRuleStats get() = abpEngine.engineRuleStats

    private val allowlistedHosts = hashSetOf(
        "googlevideo.com",
        "ytimg.com",
        "ggpht.com",
        "fonts.googleapis.com",
        "fonts.gstatic.com",
        "ajax.googleapis.com",
        "accounts.google.com",
        "apis.google.com",
        "www.gstatic.com",
        "gstatic.com",
        "googleapis.com",
        "challenges.cloudflare.com",
        "cloudflare.com",
        "hcaptcha.com",
        "recaptcha.net",
        "arkoselabs.com",
        "funcaptcha.com",
        "geetest.com",
        "bing.com",
        "www.bing.com",
        "duckduckgo.com",
        "yahoo.com",
        "search.brave.com"
    ) + AbpFilterEngine.AUTH_AND_PAYMENT_ALLOWLIST

    private val blockedHosts = hashSetOf(
        // Google / DoubleClick / Analytics / AdQuality / Consent
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "googletagservices.com",
        "googletagmanager.com",
        "google-analytics.com",
        "adservice.google.com",
        "adtrafficquality.google",
        "ep1.adtrafficquality.google",
        "ep2.adtrafficquality.google",
        "pagead2.googlesyndication.com",
        "tpc.googlesyndication.com",
        "ade.googlesyndication.com",
        "2mdn.net",
        "imasdk.googleapis.com",
        "fundingchoicesmessages.google.com",
        "app-measurement.com",
        "crashlytics.com",
        // Programmatic / SSP / DSP / Native / Mediation
        "ads.pubmatic.com",
        "pubmatic.com",
        "pubmatic.co",
        "adnxs.com",
        "appnexus.com",
        "rubiconproject.com",
        "rubiconproject.net",
        "openx.net",
        "openx.com",
        "openx.org",
        "criteo.com",
        "criteo.net",
        "outbrain.com",
        "outbrainimg.com",
        "taboola.com",
        "taboolasyndication.com",
        "scorecardresearch.com",
        "quantserve.com",
        "quantcount.com",
        "quantcast.com",
        "moatads.com",
        "moatpixel.com",
        "amazon-adsystem.com",
        "ads-twitter.com",
        "analytics.twitter.com",
        "connect.facebook.net",
        "pixel.facebook.com",
        "an.facebook.com",
        "analytics.tiktok.com",
        "ads.tiktok.com",
        "tr.snapchat.com",
        "sc-static.net",
        "ct.pinterest.com",
        "ads.pinterest.com",
        "alb.reddit.com",
        "events.reddit.com",
        "px.ads.linkedin.com",
        "snap.licdn.com",
        "bat.bing.com",
        "ads.bing.com",
        "ads.yahoo.com",
        "adserver.yahoo.com",
        "gemini.yahoo.com",
        "advertising.com",
        "verizonmedia.com",
        "hotjar.com",
        "mixpanel.com",
        "segment.io",
        "segment.com",
        "amplitude.com",
        "appsflyer.com",
        "adjust.com",
        "branch.io",
        "kochava.com",
        "singular.net",
        "tenjin.com",
        "braze.com",
        "clevertap.com",
        "leanplum.com",
        "chartbeat.com",
        "optimizely.com",
        "zedo.com",
        "media.net",
        "bidswitch.net",
        "casalemedia.com",
        "smartadserver.com",
        "sascdn.com",
        "sharethrough.com",
        "teads.tv",
        "teads.com",
        "adroll.com",
        "clarity.ms",
        "sentry.io",
        "bugsnag.com",
        "logrocket.com",
        "datadoghq-browser-agent.com",
        "browser-intake-datadoghq.com",
        "serving-sys.com",
        "adsafeprotected.com",
        "doubleverify.com",
        "omtrdc.net",
        "demdex.net",
        "bluekai.com",
        "krxd.net",
        "rlcdn.com",
        "liadm.com",
        "tapad.com",
        "exelator.com",
        "eyeota.net",
        "crwdcntrl.net",
        "gumgum.com",
        "triplelift.com",
        "3lift.com",
        "sonobi.com",
        "yieldmo.com",
        "indexww.com",
        "spotxchange.com",
        "spotx.tv",
        "springserve.com",
        "innovid.com",
        "flashtalking.com",
        "sizmek.com",
        "smaato.net",
        "smaato.com",
        "inmobi.com",
        "applovin.com",
        "unityads.unity3d.com",
        "vungle.com",
        "chartboost.com",
        "ironsrc.com",
        "fyber.com",
        "adcolony.com",
        "startapp.com",
        "tapjoy.com",
        "mintegral.com",
        "pangleglobal.com",
        "toponad.com",
        "connatix.com",
        "primis.tech",
        "aniview.com",
        "brid.tv",
        "vdo.ai",
        "vidoomy.com",
        "vidazoo.com",
        "sunmedia.tv",
        "seedtag.com",
        "richaudience.com",
        "kargo.com",
        "undertone.com",
        "nativo.com",
        "zemanta.com",
        "skimresources.com",
        "skimlinks.com",
        "viglink.com",
        "33across.com",
        "sovrn.com",
        "lijit.com",
        "rtbhouse.com",
        "adform.net",
        "adform.com",
        "adsrvr.org",
        "thetradedesk.com",
        "mathtag.com",
        "mediamath.com",
        "mediavine.com",
        "adthrive.com",
        "raptive.com",
        "cafemedia.com",
        "ezoic.net",
        "ezojs.com",
        "ezodn.com",
        "snigelweb.com",
        "freestar.com",
        "nitropay.com",
        "playwire.com",
        "carbonads.com",
        "carbonads.net",
        "buysellads.com",
        "setupad.com",
        "optad360.com",
        "adpushup.com",
        "pubgalaxy.com",
        "pubnation.com",
        "dianomi.com",
        "adtelligent.com",
        "bidtellect.com",
        "tremorhub.com",
        "smartclip.net",
        "theadx.com",
        "betterads.co",
        "betterbanners.org",
        "improvedigital.com",
        "districtm.io",
        "1rx.io",
        "adkernel.com",
        "admanmedia.com",
        "admixer.net",
        "admixer.com",
        "adpone.com",
        "adspyglass.com",
        "adspyglass.net",
        "adtarget.me",
        "bidgear.com",
        "betweendigital.com",
        "deepintent.com",
        "deployads.com",
        "emxdgt.com",
        "fwmrm.net",
        "insticator.com",
        "justpremium.com",
        "kiosked.com",
        "lkqd.net",
        "lkqd.com",
        "nextmillennium.io",
        "nobid.io",
        "onetag-sys.com",
        "pixfuture.com",
        "pulsepoint.com",
        "rfihub.com",
        "sitescout.com",
        "stackadapt.com",
        "stickyadstv.com",
        "yieldlab.net",
        "yieldlove.com",
        "yieldmanager.com",
        "zergnet.com",
        "360yield.com",
        "bidr.io",
        "contextweb.com",
        "everesttech.net",
        "fastclick.net",
        "flurry.com",
        "imrworldwide.com",
        "liveintent.com",
        "rhythmone.com",
        "simpli.fi",
        "sojern.com",
        "switchadhub.com",
        "tribalfusion.com",
        "turn.com",
        "xaxis.com",
        "cpmstar.com",
        "exponential.com",
        "crsspxl.com",
        // Push / Pop-under / Redirect / Streaming / Anti-adblock networks
        "propellerads.com",
        "monetag.com",
        "popads.net",
        "popads.media",
        "popcash.net",
        "popmyads.com",
        "popunder.net",
        "popunderjs.com",
        "adsterra.com",
        "adsterratools.com",
        "highperformanceformat.com",
        "profitabledisplaynetwork.com",
        "topcreativeformat.com",
        "exoclick.com",
        "exosrv.com",
        "exdynsrv.com",
        "realsrv.com",
        "realsrv.net",
        "magsrv.com",
        "tsyndicate.com",
        "tsyndicate.net",
        "runative-syndicate.com",
        "adtng.com",
        "juicyads.com",
        "trafficjunky.net",
        "trafficstars.com",
        "trafficfactory.biz",
        "trafficforce.com",
        "mgid.com",
        "mgid.io",
        "mgid.co",
        "marketgid.com",
        "revcontent.com",
        "adskeeper.com",
        "adskeeper.co.uk",
        "hilltopads.net",
        "clickadu.com",
        "clickaine.com",
        "clickadilla.com",
        "admaven.com",
        "ad-maven.com",
        "adcash.com",
        "galaksion.com",
        "evadav.com",
        "richads.com",
        "richpush.co",
        "zeropark.com",
        "mondiad.com",
        "rollerads.com",
        "pushground.com",
        "onesignal.com",
        "pushwoosh.com",
        "izooto.com",
        "a-ads.com",
        "a-ads.org",
        "coinzilla.com",
        "acscdn.com",
        "onmarshtomorrow.com",
        "onclickads.net",
        "onclickmax.com",
        "onclkds.com",
        "onclckds.com",
        "onclickalgo.com",
        "clksite.com",
        "dolohen.com",
        "dtscout.com",
        "adsco.re",
        "pushame.com",
        "pushance.com",
        "bebi.com",
        "bidvertiser.com",
        "adblade.com",
        "ero-advertising.com",
        "ero-advertising.net",
        "ero-ads.com",
        "eroadvertising.com",
        "plugrush.com",
        "traficfactory.com",
        "adxpansion.com",
        "twinred.com",
        "twinrdsrv.com",
        "twinrdengine.com",
        "strpst.com",
        "crakrevenue.com",
        "irtyd.com",
        "betteradsystem.com",
        "lospollos.com",
        "doublepimp.com",
        "prfct.co",
        "yandexadexchange.net",
        "mc.yandex.ru",
        "mc.yandex.com",
        "adfox.ru",
        "an.yandex.ru",
        "tns-counter.ru",
        "top-fwz1.mail.ru",
        "jwpltx.com",
        "permutive.com",
        "newrelic.com",
        "nr-data.net",
        "fullstory.com",
        "heapanalytics.com",
        "mouseflow.com",
        "crazyegg.com",
        "ad-delivery.net",
        "cdn.vidcrunch.com",
        "hips.reatarget.com",
        "statcounter.com",
        "histats.com",
        "clickiocdn.com",
        "infolinks.com",
        "amung.us",
        "avazutracking.net",
        "adhigh.net",
        "adnium.com",
        "adsupply.com",
        "algovid.com",
        "anstrex.com",
        "btrll.com",
        "buzzonclick.com",
        "clkim.com",
        "da-ads.com",
        "directrev.com",
        "dmxleo.com",
        "eyeviewads.com",
        "fidelity-media.com",
        "go2cloud.org",
        "go2speed.org",
        "goadservices.com",
        "gomedia.com",
        "heyzap.com",
        "hubrus.com",
        "ibillboard.com",
        "impressionmonster.com",
        "iqzone.com",
        "leadbolt.net",
        "lfstmedia.com",
        "s7.addthis.com",
        "sharethis.com",
        "blockthrough.com",
        "adrecover.com",
        "getadmiral.com",
        "consent.cookiebot.com",
        "cdn.cookielaw.org",
        // Adult-site house-ad / promo networks (faphouse banners on xhamster & similar)
        "faphouse.com",
        "faphouse.net"
    )

    private val adSubdomainLabels = hashSetOf(
        "ad", "ads", "adserver", "adservice", "adsystem", "adclick", "adtrack", "adtech",
        "adx", "adsense", "adimg", "adcdn", "adsby", "cdn-ads", "staticads",
        "adserv", "adserve", "adtag", "adunit", "adn", "prebid", "pbjs",
        "pop", "popunder", "popups", "popup", "banner", "banners",
        "track", "tracker", "tracking", "analytics", "telemetry", "metrics",
        "pixel", "beacon", "syndication", "vast", "vpaid", "preroll",
        "click", "redirect", "px", "counter", "stat", "stats", "tag", "tags",
        "promo", "sponsor", "sponsored", "trk", "clk"
    )

    // Generic labels that frequently appear on legitimate video/image CDNs (e.g., stats/tags/promo thumbnails)
    private val ambiguousMediaSubdomainLabels = hashSetOf(
        "stat", "stats", "tag", "tags", "promo", "click", "redirect", "px", "counter", "banner", "banners"
    )

    private val blockedHostKeywords = listOf(
        "doubleclick",
        "googlesyndication",
        "adservice",
        "adserver",
        "adsystem",
        "adsterra",
        "exoclick",
        "propellerads",
        "monetag",
        "popads",
        "popcash",
        "popunder",
        "clickadu",
        "hilltopads",
        "juicyads",
        "trafficjunky",
        "trafficstars",
        "tsyndicate",
        "admaven",
        "adcash",
        "taboola",
        "outbrain",
        "mgid",
        "revcontent",
        "adskeeper",
        "strpst",
        "crakrevenue",
        "twinred",
        "ero-advertising",
        "eroadvertising",
        "betteradsystem",
        "adspyglass",
        "rollerads",
        "galaksion",
        "faphouse"
    )

    private val blockedPathFragments = listOf(
        "/aclk",
        "/pagead/",
        "/pagead?",
        "/adservice/",
        "/adserver/",
        "/ad-delivery",
        "/ad_delivery",
        "/adserve",
        "/adload",
        "/adtag",
        "/adclick",
        "/adview",
        "/ads/",
        "/ads.js",
        "/ads?",
        "/ad/",
        "/adframe",
        "/adslot",
        "/adunit/",
        "/adbox",
        "/ads/ga-audiences",
        "/adsbygoogle",
        "/show_ads",
        "/showad",
        "/prebid",
        "/pbjs",
        "/hb.js",
        "/gpt.js",
        "/pubads_impl",
        "/fbevents.js",
        "/gtm.js",
        "/gtag/js",
        "/analytics.js",
        "/g/collect",
        "/j/collect",
        "/popunder",
        "/popmagic",
        "/pop.js",
        "/pops/",
        "/afu.php",
        "/ntfc.php",
        "/adjs.php",
        "/adx.php",
        "/invoke.js",
        "/atoptions",
        "/banner/",
        "/banners/",
        "/sponsored/",
        "/vast.xml",
        "/vmap.xml",
        "/vpaid",
        "/preroll",
        "/midroll",
        "/postroll",
        "/doubleclick/",
        "/pixel.gif",
        "/1x1.gif",
        "/click/",
        "/click?",
        "/click.",
        "/clicks/",
        "/redirect/",
        "/redirect?",
        "/redirect.",
        "/track/",
        "/track?",
        "/track.",
        "/telemetry/",
        "/telemetry?",
        "/metrics/",
        "/metrics?",
        "/beacon/",
        "/beacon?",
        "/ad_",
        "/ads_",
        "/advertisement",
        "/pubmatic",
        "/taboola",
        "/outbrain",
        "/mgid",
        "/exoclick",
        "/adsterra",
        "/propeller",
        "/monetag",
        "/popads",
        "/popcash",
        "/clickadu",
        "/hilltopads",
        "/juicyads",
        "/trafficjunky",
        // YouTube first-party ad endpoints
        "/youtubei/v1/player/ad_break",
        "/api/stats/ads",
        "/api/stats/atr",
        "/ptracking",
        "/get_midroll_info",
        // Query parameters specific to ad networks
        "zoneid=",
        "ad_slot=",
        "adunit=",
        "vast_url=",
        "popunder="
    )

    private val blockedPathRegex = Regex(
        blockedPathFragments.joinToString(separator = "|") { Regex.escape(it) }
    )

    fun setPersistedPausedDomains(domains: Set<String>) = abpEngine.setPersistedPausedDomains(domains)

    fun isDomainPaused(
        host: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): Boolean = abpEngine.isDomainPaused(host, tabId, isIncognito)

    fun toggleDomainPause(
        host: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): Boolean = abpEngine.toggleDomainPause(host, tabId, isIncognito)

    fun clearTab(tabId: String) = abpEngine.clearTab(tabId)

    fun clearTabLogs(tabId: String) = abpEngine.clearTabLogs(tabId)

    fun flushTabTelemetry(tabId: String) = abpEngine.flushTabTelemetry(tabId)

    fun tryLoadNativeBinaryCache(cacheFile: File): Boolean {
        val loaded = nativeBackend.loadFromCache(cacheFile)
        _activeBackend.value = nativeBackend.backendKind
        return loaded
    }

    fun reloadRules(extraRules: List<String>) {
        abpEngine.reloadRules(extraRules)
        if (nativeBackend.isAvailable) {
            nativeBackend.compileAndCache(extraRules, null)
            _activeBackend.value = nativeBackend.backendKind
        }
    }

    fun reloadFilterPacks(
        packRules: List<String>,
        customRules: List<String>? = null,
        nativeCacheFile: File? = null
    ) {
        abpEngine.reloadFilterPacks(packRules, customRules)
        if (nativeBackend.isAvailable) {
            val merged = if (customRules.isNullOrEmpty()) packRules else packRules + customRules
            nativeBackend.compileAndCache(merged, nativeCacheFile)
            _activeBackend.value = nativeBackend.backendKind
        }
    }

    fun getCosmeticCssForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String {
        val cleanHost = AbpFilterEngine.normalizeHost(pageHost) ?: return ""
        if (isDomainPaused(cleanHost, tabId, isIncognito)) return ""
        val nativeCss = nativeBackend.getCosmeticCss("https://$cleanHost/")
        if (!nativeCss.isNullOrBlank()) return nativeCss
        return abpEngine.getCosmeticCssForHost(cleanHost, tabId, isIncognito)
    }

    fun getProceduralCosmeticJsForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String = abpEngine.getProceduralCosmeticJsForHost(pageHost, tabId, isIncognito)

    fun getScriptletJsForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String {
        val cleanHost = AbpFilterEngine.normalizeHost(pageHost) ?: return ""
        if (isDomainPaused(cleanHost, tabId, isIncognito)) return ""
        val nativeJs = nativeBackend.getScriptletJs("https://$cleanHost/")
        if (!nativeJs.isNullOrBlank()) return nativeJs
        return abpEngine.getScriptletJsForHost(cleanHost, tabId, isIncognito)
    }

    fun getCspPoliciesForPage(
        pageUrl: String,
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): List<String> = abpEngine.getCspPoliciesForPage(pageUrl, pageHost, tabId, isIncognito)

    fun stripTrackingParams(
        url: String,
        pageHost: String? = null,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String {
        val (cleaned, removed) = abpEngine.stripTrackingParams(url, pageHost, tabId, isIncognito)
        if (removed.isNotEmpty() && !tabId.isNullOrBlank()) {
            abpEngine.recordCustomEvent(
                tabId = tabId,
                pageHost = pageHost,
                requestUrl = url,
                resourceType = RequestResourceType.DOCUMENT,
                matchedRule = "\$removeparam=${removed.joinToString("|")}",
                category = BlockCategory.PARAM_STRIP
            )
        }
        return cleaned
    }

    fun recordPopupOrRedirectBlocked(
        tabId: String,
        pageHost: String?,
        requestUrl: String,
        matchedRule: String
    ) {
        abpEngine.recordCustomEvent(
            tabId = tabId,
            pageHost = pageHost,
            requestUrl = requestUrl,
            resourceType = RequestResourceType.POPUP,
            matchedRule = matchedRule,
            category = BlockCategory.POPUP_REDIRECT
        )
    }

    fun evaluateRequest(
        requestUrl: String,
        pageHost: String? = null,
        resourceType: RequestResourceType = RequestResourceType.OTHER,
        tabId: String? = null,
        isIncognito: Boolean = false,
        immediateEmit: Boolean = true
    ): AdBlockDecision {
        if (!requestUrl.startsWith("http://", ignoreCase = true) &&
            !requestUrl.startsWith("https://", ignoreCase = true)
        ) {
            return AdBlockDecision(blocked = false)
        }
        val cleanPageHost = AbpFilterEngine.normalizeHost(pageHost)
        if (cleanPageHost != null && abpEngine.isDomainPaused(cleanPageHost, tabId, isIncognito)) {
            return AdBlockDecision(blocked = false)
        }
        val host = extractHostLower(requestUrl) ?: return AdBlockDecision(blocked = false)

        // Native Brave adblock-rust fast path when bundled and loaded
        if (nativeBackend.backendKind == AdBlockBackendKind.NATIVE_RUST && !isAllowlistedHost(host)) {
            val sourceUrl = if (cleanPageHost != null) "https://$cleanPageHost/" else requestUrl
            nativeBackend.checkRequest(requestUrl, sourceUrl, resourceType)?.let { nativeDecision ->
                if (!tabId.isNullOrBlank()) {
                    abpEngine.recordCustomEvent(
                        tabId = tabId,
                        pageHost = cleanPageHost,
                        requestUrl = requestUrl,
                        resourceType = resourceType,
                        matchedRule = nativeDecision.matchedRule,
                        category = nativeDecision.category,
                        immediateEmit = immediateEmit
                    )
                }
                return nativeDecision
            }
        }

        val abpDecision = abpEngine.evaluateNormalizedRequest(requestUrl, host, cleanPageHost, resourceType)
        if (abpDecision.blocked) {
            if (!tabId.isNullOrBlank()) {
                abpEngine.recordCustomEvent(
                    tabId = tabId,
                    pageHost = cleanPageHost,
                    requestUrl = requestUrl,
                    resourceType = resourceType,
                    matchedRule = abpDecision.matchedRule,
                    category = abpDecision.category,
                    immediateEmit = immediateEmit
                )
            }
            return abpDecision
        }
        // Explicit @@ exception rule from ABP engine overrides heuristic fallback
        if (abpDecision.matchedRule.startsWith("@@")) {
            return abpDecision
        }

        if (isAllowlistedHost(host)) return AdBlockDecision(blocked = false)

        val isBlockedHost = isHostBlocked(host)
        val keywordHit = if (isBlockedHost) null else blockedHostKeywords.firstOrNull { host.contains(it) }
        val isAdSubdomain = hasAdSubdomainLabel(
            host = host,
            ignoreAmbiguous = (resourceType == RequestResourceType.MEDIA || resourceType == RequestResourceType.IMAGE) &&
                (cleanPageHost != null && isSameHostOrSite(host, cleanPageHost))
        )
        val isExplicitAdDomain = isBlockedHost || keywordHit != null
        if (resourceType == RequestResourceType.STYLESHEET && !isExplicitAdDomain) {
            return AdBlockDecision(blocked = false)
        }
        val isExplicitAdHost = isExplicitAdDomain || isAdSubdomain
        if (!isExplicitAdHost && (resourceType == RequestResourceType.DOCUMENT ||
            resourceType == RequestResourceType.SUBDOCUMENT ||
            resourceType == RequestResourceType.SCRIPT
        )) {
            return AdBlockDecision(blocked = false)
        }

        val pathStart = findPathStart(requestUrl)
        val pathAndQuery = if (pathStart in 0 until requestUrl.length) {
            requestUrl.substring(pathStart).substringBefore('#').lowercase(Locale.ROOT)
        } else {
            ""
        }

        val matchedRule: String? = when {
            isBlockedHost -> "||$host^"
            isAdSubdomain -> "[subdominio-ad] ||$host^"
            keywordHit != null -> "[host-ad] $host"
            pathAndQuery.length >= 4 && (
                pathAndQuery.contains("/aclk") ||
                    pathAndQuery.contains("/pagead") ||
                    pathAndQuery.contains("/adservice") ||
                    pathAndQuery.contains("/popunder") ||
                    pathAndQuery.contains("/ads.") ||
                    pathAndQuery.contains("/ads/") ||
                    pathAndQuery.contains("/ad_") ||
                    pathAndQuery.contains("/adframe") ||
                    pathAndQuery.contains("/vast.xml") ||
                    pathAndQuery.contains("/vmap.xml")
                ) -> {
                blockedPathRegex.find(pathAndQuery)?.value?.let { "*$it*" }
            }
            else -> null
        }

        if (matchedRule != null) {
            val category = when {
                cleanPageHost?.contains("youtube") == true || matchedRule.contains("youtube") || matchedRule.contains("midroll") -> BlockCategory.YOUTUBE_AD
                matchedRule.contains("pop") || matchedRule.contains("afu.php") || matchedRule.contains("ntfc") -> BlockCategory.POPUP_REDIRECT
                matchedRule.contains("collect") || matchedRule.contains("analytics") || matchedRule.contains("metrics") || matchedRule.contains("telemetry") || matchedRule.contains("pixel") || matchedRule.contains("beacon") -> BlockCategory.TRACKER
                else -> BlockCategory.AD
            }
            if (!tabId.isNullOrBlank()) {
                abpEngine.recordCustomEvent(
                    tabId = tabId,
                    pageHost = cleanPageHost,
                    requestUrl = requestUrl,
                    resourceType = resourceType,
                    matchedRule = matchedRule,
                    category = category,
                    immediateEmit = immediateEmit
                )
            }
            return AdBlockDecision(blocked = true, matchedRule = matchedRule, category = category)
        }

        return AdBlockDecision(blocked = false)
    }

    fun shouldBlock(requestUrl: String, pageHost: String? = null): Boolean {
        return evaluateRequest(requestUrl, pageHost, RequestResourceType.OTHER, tabId = null).blocked
    }

    fun isSameHostOrSite(hostA: String?, hostB: String?): Boolean {
        val a = AbpFilterEngine.normalizeHost(hostA) ?: return false
        val b = AbpFilterEngine.normalizeHost(hostB) ?: return false
        if (a == b || hostMatchesDomain(a, b) || hostMatchesDomain(b, a)) return true
        val regA = AbpFilterEngine.getRegistrableDomain(a)
        val regB = AbpFilterEngine.getRegistrableDomain(b)
        return !regA.isNullOrBlank() && regA == regB
    }

    private fun hostMatchesDomain(host: String, domain: String): Boolean {
        if (host == domain) return true
        val domainLen = domain.length
        val hostLen = host.length
        if (hostLen <= domainLen) return false
        if (host[hostLen - domainLen - 1] != '.') return false
        return host.regionMatches(hostLen - domainLen, domain, 0, domainLen, ignoreCase = false)
    }

    /**
     * Heuristic pop-under / rotating affiliate redirect detector for window.open() and forced
     * top-level redirects where ad networks rotate fresh throwaway domains daily.
     */
    fun isLikelyPopunderRedirect(targetUrl: String, pageHost: String?): Boolean {
        if (!targetUrl.startsWith("http://", ignoreCase = true) &&
            !targetUrl.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val targetHost = extractHostLower(targetUrl) ?: return false
        if (isAllowlistedHost(targetHost)) return false

        val cleanPageHost = AbpFilterEngine.normalizeHost(pageHost)
        if (cleanPageHost != null && isSameHostOrSite(targetHost, cleanPageHost)) {
            return false
        }

        if (isHostBlocked(targetHost) ||
            hasAdSubdomainLabel(targetHost) ||
            blockedHostKeywords.any { targetHost.contains(it) }
        ) {
            return true
        }

        val lower = targetUrl.lowercase(Locale.ROOT)
        val pathAndQuery = findPathStart(targetUrl).let { idx ->
            if (idx in 0 until targetUrl.length) targetUrl.substring(idx).lowercase(Locale.ROOT) else ""
        }

        val hasAffiliateParams = pathAndQuery.contains("zoneid=") ||
            pathAndQuery.contains("clickid=") ||
            pathAndQuery.contains("click_id=") ||
            pathAndQuery.contains("aff_id=") ||
            pathAndQuery.contains("affid=") ||
            pathAndQuery.contains("subid=") ||
            pathAndQuery.contains("sub_id=") ||
            pathAndQuery.contains("banner_id=") ||
            pathAndQuery.contains("campaign_id=") ||
            pathAndQuery.contains("popunder=") ||
            pathAndQuery.contains("punder=") ||
            pathAndQuery.contains("referrer_domain=")
        if (hasAffiliateParams) return true

        val hasRedirectPath = pathAndQuery.startsWith("/go/") ||
            pathAndQuery.startsWith("/out/") ||
            pathAndQuery.startsWith("/away/") ||
            pathAndQuery.startsWith("/jump/") ||
            pathAndQuery.startsWith("/clk/") ||
            pathAndQuery.contains("/afu.php") ||
            pathAndQuery.contains("/ntfc.php") ||
            pathAndQuery.contains("/in.php?") ||
            pathAndQuery.contains("/popunder") ||
            pathAndQuery.contains("/pop/")
        if (hasRedirectPath) return true

        val tld = targetHost.substringAfterLast('.', "")
        val disposablePopTld = tld in setOf("xyz", "top", "cfd", "cyou", "icu", "click", "bid", "buzz", "monster", "cam")
        if (disposablePopTld && cleanPageHost != null && (lower.contains("?") && lower.substringAfter('?').length >= 16)) {
            return true
        }
        return false
    }

    private fun isAllowlistedHost(host: String): Boolean {
        if (host in allowlistedHosts) return true
        var dotIdx = host.indexOf('.')
        while (dotIdx != -1) {
            val parent = host.substring(dotIdx + 1)
            if (parent in allowlistedHosts) return true
            dotIdx = host.indexOf('.', dotIdx + 1)
        }
        return false
    }

    private fun hasAdSubdomainLabel(host: String, ignoreAmbiguous: Boolean = false): Boolean {
        var start = 0
        val len = host.length
        while (start < len) {
            val dot = host.indexOf('.', start)
            if (dot < 0) break // skip final TLD label
            if (dot > start) {
                var end = dot
                while (end > start && host[end - 1] in '0'..'9') {
                    end--
                }
                if (end > start) {
                    val label = host.substring(start, end)
                    if (label in adSubdomainLabels && !(ignoreAmbiguous && label in ambiguousMediaSubdomainLabels)) {
                        return true
                    }
                }
            }
            start = dot + 1
        }
        return false
    }

    fun isHostBlocked(host: String): Boolean {
        val clean = AbpFilterEngine.normalizeHost(host) ?: return false
        if (clean in blockedHosts) return true
        var dotIdx = clean.indexOf('.')
        while (dotIdx != -1) {
            val parent = clean.substring(dotIdx + 1)
            if (parent in blockedHosts) return true
            dotIdx = clean.indexOf('.', dotIdx + 1)
        }
        return false
    }

    fun emptyBlockedResponse(isHtmlDocument: Boolean = false): WebResourceResponse {
        val type = if (isHtmlDocument) RequestResourceType.SUBDOCUMENT else RequestResourceType.OTHER
        return emptyBlockedResponse(type, null)
    }

    fun resolveBlockedResponseSpec(
        resourceType: RequestResourceType,
        acceptHeader: String? = null
    ): Triple<String, String?, ByteArray> {
        val isHtml = resourceType == RequestResourceType.SUBDOCUMENT ||
            resourceType == RequestResourceType.DOCUMENT ||
            acceptHeader?.contains("text/html", ignoreCase = true) == true
        return when {
            isHtml -> Triple("text/html", "utf-8", EMPTY_BLOCKED_HTML_BYTES)
            resourceType == RequestResourceType.IMAGE -> Triple("image/gif", null, TRANSPARENT_1X1_GIF)
            resourceType == RequestResourceType.SCRIPT -> Triple("application/javascript", "utf-8", EMPTY_JS_BYTES)
            resourceType == RequestResourceType.STYLESHEET -> Triple("text/css", "utf-8", EMPTY_BYTES)
            resourceType == RequestResourceType.XHR &&
                acceptHeader?.contains("json", ignoreCase = true) == true -> Triple("application/json", "utf-8", EMPTY_JSON_BYTES)
            else -> Triple("text/plain", "utf-8", EMPTY_BYTES)
        }
    }

    fun emptyBlockedResponse(
        resourceType: RequestResourceType,
        acceptHeader: String? = null
    ): WebResourceResponse {
        // Returning 204 for blocked ad MEDIA lets video players immediately skip preroll slots instead of stalling
        if (resourceType == RequestResourceType.MEDIA) {
            return WebResourceResponse(
                "text/plain",
                "utf-8",
                204,
                "No Content",
                CORS_HEADERS,
                ByteArrayInputStream(EMPTY_BYTES)
            )
        }
        val (mime, encoding, bytes) = resolveBlockedResponseSpec(resourceType, acceptHeader)
        return WebResourceResponse(
            mime,
            encoding,
            200,
            "OK",
            CORS_HEADERS,
            ByteArrayInputStream(bytes)
        )
    }

    companion object {
        private val EMPTY_BYTES = ByteArray(0)
        private val EMPTY_JS_BYTES = "/* blocked */".toByteArray()
        private val EMPTY_JSON_BYTES = "{}".toByteArray()
        // 1x1 transparent GIF (prevents broken image placeholders & fires clean onload in WebView)
        private val TRANSPARENT_1X1_GIF = byteArrayOf(
            0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 0x01, 0x00,
            0x01, 0x00, 0x80.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00,
            0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0x21, 0xf9.toByte(), 0x04,
            0x01, 0x00, 0x00, 0x00, 0x00, 0x2c, 0x00, 0x00,
            0x00, 0x00, 0x01, 0x00, 0x01, 0x00, 0x00, 0x02,
            0x02, 0x44, 0x01, 0x00, 0x3b
        )
        private val EMPTY_BLOCKED_HTML_BYTES =
            "<!doctype html><html><head><style>html,body{display:none!important;margin:0;padding:0;height:0;overflow:hidden;background:transparent!important;}</style></head><body></body></html>"
                .toByteArray()
        private val CORS_HEADERS = mapOf("Access-Control-Allow-Origin" to "*")

        fun extractHostLower(url: String): String? = AbpFilterEngine.extractHostLower(url)

        private fun findPathStart(url: String): Int {
            val schemeIdx = url.indexOf("://")
            if (schemeIdx < 0) return -1
            for (i in (schemeIdx + 3) until url.length) {
                val c = url[i]
                if (c == '/' || c == '?') return i
                if (c == '#') return -1
            }
            return -1
        }

        private val POPUP_JS = """
            (function() {
                if (window.__d1dmPopupBootstrap) {
                    if (typeof window.__d1dmPatchFrames === 'function') {
                        try { window.__d1dmPatchFrames(); } catch (e) {}
                    }
                    return;
                }
                window.__d1dmPopupBootstrap = true;

                var popRe = /(doubleclick|googlesyndication|adsterra|exoclick|propeller|monetag|popads|popcash|clickadu|hilltopads|tsyndicate|realsrv|magsrv|juicyads|trafficjunky|trafficstars|trafficfactory|traficfactory|strpst|crakrevenue|twinred|twinrdsrv|irtyd|adspyglass|rollerads|admaven|galaksion|evadav|richads|onclickmax|onclickalgo|afu\.php|ntfc\.php|zoneid=|clickid=|click_id=|aff_id=|subid=|popunder|\/go\/|\/out\/|\/away\/|^intent:|^market:|^tg:|^whatsapp:)/i;

                function removeMetaRefreshes(doc) {
                    try {
                        if (!doc || !doc.querySelectorAll) return;
                        var metas = doc.querySelectorAll('meta[http-equiv="refresh" i]');
                        for (var i = 0; i < metas.length; i++) {
                            var content = metas[i].getAttribute('content') || '';
                            var m = content.match(/url\s*=\s*['"]?([^'"\s;>]+)/i);
                            if (m && m[1]) {
                                var target = m[1];
                                if (popRe.test(target)) {
                                    metas[i].parentNode && metas[i].parentNode.removeChild(metas[i]);
                                }
                            }
                        }
                    } catch (e) {}
                }

                function patchWin(win) {
                    try {
                        if (!win || win.__d1dmPopupPatched) return;
                        win.__d1dmPopupPatched = true;

                        var stubWin = {
                            closed: false,
                            opener: null,
                            top: win,
                            self: null,
                            close: function(){},
                            focus: function(){},
                            blur: function(){},
                            moveTo: function(){},
                            resizeTo: function(){},
                            scrollTo: function(){},
                            postMessage: function(){},
                            addEventListener: function(){},
                            removeEventListener: function(){},
                            location: { href: '', assign: function(){}, replace: function(){} },
                            document: { open: function(){}, write: function(){}, writeln: function(){}, close: function(){} }
                        };
                        stubWin.self = stubWin;
                        try {
                            Object.defineProperty(win, 'open', {
                                value: function() { return stubWin; },
                                writable: false,
                                configurable: true
                            });
                        } catch (e) {
                            win.open = function() { return stubWin; };
                        }

                        var Anchor = win.HTMLAnchorElement;
                        if (Anchor && Anchor.prototype) {
                            var origAnchorClick = Anchor.prototype.click;
                            if (origAnchorClick) {
                                Anchor.prototype.click = function() {
                                    var href = (this.href || '');
                                    var tgt = (this.target || '').toLowerCase();
                                    if ((tgt === '_blank' && !this.isConnected && href && href.indexOf(location.hostname) === -1) || popRe.test(href)) {
                                        return;
                                    }
                                    return origAnchorClick.apply(this, arguments);
                                };
                            }
                            var origDispatch = Anchor.prototype.dispatchEvent;
                            if (origDispatch) {
                                Anchor.prototype.dispatchEvent = function(evt) {
                                    if (evt && evt.type === 'click') {
                                        var href = (this.href || '');
                                        var tgt = (this.target || '').toLowerCase();
                                        if (popRe.test(href) || (tgt === '_blank' && !this.isConnected && href.indexOf(location.hostname) === -1)) {
                                            return false;
                                        }
                                    }
                                    return origDispatch.apply(this, arguments);
                                };
                            }
                        }

                        if (win.navigator && win.navigator.sendBeacon) {
                            var origBeacon = win.navigator.sendBeacon.bind(win.navigator);
                            var beaconBlockRe = /(doubleclick|google-analytics|googletagmanager|ptracking|api\/stats\/ads|api\/stats\/atr|hotjar|clarity\.ms|mc\.yandex|exoclick|tsyndicate|adsterra|popads|trafficstars|strpst)/i;
                            win.navigator.sendBeacon = function(url, data) {
                                if (typeof url === 'string' && beaconBlockRe.test(url)) {
                                    return true;
                                }
                                return origBeacon(url, data);
                            };
                        }

                        if (win.history) {
                            ['pushState', 'replaceState'].forEach(function(fn) {
                                var orig = win.history[fn];
                                if (typeof orig !== 'function') return;
                                win.history[fn] = function(state, title, url) {
                                    if (typeof url === 'string' && popRe.test(url)) {
                                        return;
                                    }
                                    return orig.apply(win.history, arguments);
                                };
                            });
                        }



                        if (win.WebSocket) {
                            try {
                                var OrigWS = win.WebSocket;
                                var wsAdRe = /(doubleclick|googlesyndication|exoclick|tsyndicate|realsrv|magsrv|trafficstars|trafficjunky|strpst|adsterra|propeller|monetag|popads|adspyglass|hotjar|clarity\.ms|mc\.yandex)/i;
                                var WrappedWS = function(url, protocols) {
                                    if (typeof url === 'string' && wsAdRe.test(url)) {
                                        return {
                                            url: url,
                                            readyState: 3,
                                            bufferedAmount: 0,
                                            extensions: '',
                                            protocol: '',
                                            binaryType: 'blob',
                                            send: function(){},
                                            close: function(){},
                                            addEventListener: function(){},
                                            removeEventListener: function(){}
                                        };
                                    }
                                    return protocols !== undefined ? new OrigWS(url, protocols) : new OrigWS(url);
                                };
                                WrappedWS.prototype = OrigWS.prototype;
                                WrappedWS.CONNECTING = 0;
                                WrappedWS.OPEN = 1;
                                WrappedWS.CLOSING = 2;
                                WrappedWS.CLOSED = 3;
                                win.WebSocket = WrappedWS;
                            } catch (e) {}
                        }

                        if (win.Notification) {
                            try {
                                Object.defineProperty(win.Notification, 'permission', { get: function() { return 'denied'; } });
                                win.Notification.requestPermission = function(cb) {
                                    if (typeof cb === 'function') cb('denied');
                                    return Promise.resolve('denied');
                                };
                            } catch (e) {}
                        }

                        if (win.navigator && win.navigator.serviceWorker && win.navigator.serviceWorker.register) {
                            var origSwReg = win.navigator.serviceWorker.register.bind(win.navigator.serviceWorker);
                            var swAdRe = /(sw\.js|ntfc|push|monetag|propeller|onesignal|izooto|pushwoosh|rollerads|evadav|richads|galaksion)/i;
                            win.navigator.serviceWorker.register = function(scriptURL) {
                                if (typeof scriptURL === 'string' && swAdRe.test(scriptURL)) {
                                    return Promise.reject(new Error('Blocked ad service worker'));
                                }
                                return origSwReg.apply(win.navigator.serviceWorker, arguments);
                            };
                        }

                        removeMetaRefreshes(win.document);
                    } catch (e) {}
                }

                function patchAccessibleFrames() {
                    try {
                        var frames = document.querySelectorAll('iframe');
                        for (var i = 0; i < frames.length && i < 20; i++) {
                            try {
                                if (frames[i].contentWindow) {
                                    patchWin(frames[i].contentWindow);
                                }
                            } catch (e) {}
                        }
                    } catch (e) {}
                }

                window.__d1dmPatchFrames = patchAccessibleFrames;
                patchWin(window);
                patchAccessibleFrames();
                setTimeout(patchAccessibleFrames, 700);
            })();
        """.trimIndent()

        private val YOUTUBE_AD_STRIP_JS = """
            (function() {
                var host = (location.hostname || '').toLowerCase();
                if (host.indexOf('youtube.com') === -1 && host.indexOf('youtu.be') === -1) return;
                if (window.__d1dmYtAdStripInit) return;
                window.__d1dmYtAdStripInit = true;

                function sanitizePlayerPayload(obj) {
                    if (!obj || typeof obj !== 'object') return obj;
                    try {
                        if ('adPlacements' in obj) obj.adPlacements = [];
                        if ('playerAds' in obj) obj.playerAds = [];
                        if ('adSlots' in obj) obj.adSlots = [];
                        if ('adBreakHeartbeatParams' in obj) delete obj.adBreakHeartbeatParams;
                        if (obj.auxiliaryUi && obj.auxiliaryUi.messageRenderers && obj.auxiliaryUi.messageRenderers.bkaEnforcementMessageViewModel) {
                            delete obj.auxiliaryUi.messageRenderers.bkaEnforcementMessageViewModel;
                        }
                    } catch (e) {}
                    return obj;
                }

                if (!window.__d1dmYtAdStripHooked) {
                    window.__d1dmYtAdStripHooked = true;

                    // Trap window.ytInitialPlayerResponse before YouTube player consumes it
                    try {
                        var _ytInitResp = sanitizePlayerPayload(window.ytInitialPlayerResponse);
                        Object.defineProperty(window, 'ytInitialPlayerResponse', {
                            configurable: true,
                            enumerable: true,
                            get: function() { return _ytInitResp; },
                            set: function(val) { _ytInitResp = sanitizePlayerPayload(val); }
                        });
                    } catch (e) {
                        if (window.ytInitialPlayerResponse) sanitizePlayerPayload(window.ytInitialPlayerResponse);
                    }

                    // Strip adPlacements / playerAds inside JSON.parse payloads
                    var origParse = JSON.parse;
                    JSON.parse = function(text, reviver) {
                        var parsed = origParse.call(JSON, text, reviver);
                        if (typeof text === 'string' && text.length > 200 &&
                            (text.indexOf('adPlacements') !== -1 || text.indexOf('playerAds') !== -1 || text.indexOf('adSlots') !== -1)) {
                            sanitizePlayerPayload(parsed);
                        }
                        return parsed;
                    };

                    // Strip ad payloads in fetch Response.json() & Response.text() for YouTube player/next endpoints
                    if (window.Response && Response.prototype) {
                        var origJson = Response.prototype.json;
                        Response.prototype.json = function() {
                            var respUrl = (this.url || '');
                            var p = origJson.apply(this, arguments);
                            if (respUrl.indexOf('/youtubei/v1/player') !== -1 || respUrl.indexOf('/youtubei/v1/next') !== -1) {
                                return p.then(function(data) { return sanitizePlayerPayload(data); });
                            }
                            return p;
                        };
                        var origText = Response.prototype.text;
                        Response.prototype.text = function() {
                            var respUrl = (this.url || '');
                            var p = origText.apply(this, arguments);
                            if (respUrl.indexOf('/youtubei/v1/player') !== -1 || respUrl.indexOf('/youtubei/v1/next') !== -1) {
                                return p.then(function(raw) {
                                    if (!raw || (raw.indexOf('adPlacements') === -1 && raw.indexOf('playerAds') === -1 && raw.indexOf('adSlots') === -1)) {
                                        return raw;
                                    }
                                    try {
                                        return JSON.stringify(sanitizePlayerPayload(origParse.call(JSON, raw)));
                                    } catch (e) {
                                        return raw;
                                    }
                                });
                            }
                            return p;
                        };
                    }
                }
            })();
        """.trimIndent()

        private val AD_COSMETIC_JS = """
            (function() {
                function ensureStyle() {
                    try {
                        if (document.getElementById('__d1dm_ad_css')) return true;
                        var target = document.head || document.documentElement;
                        if (!target) return false;
                        var style = document.createElement('style');
                        style.id = '__d1dm_ad_css';
                        style.textContent = [
                        '#tads',
                        '#tadsb',
                        '.uEierd',
                        '[data-text-ad]',
                        'div[aria-label="Ads"]',
                        'div[aria-label="Anuncios"]',
                        'div[aria-label="Patrocinado"]',
                        'div[aria-label="Sponsored"]',
                        '[aria-label*="Sponsored"]',
                        '[aria-label*="Publicidad"]',
                        '[aria-label*="Advertisement"]',
                        '.commercial-unit-desktop-top',
                        '.pla-unit',
                        '.cu-container',
                        '.b_ad',
                        '.b_adTop',
                        '.b_adBottom',
                        '.sb_add',
                        'ins.adsbygoogle',
                        'ins[data-ad-status]',
                        '.adsbygoogle',
                        '[id^="div-gpt-ad"]',
                        '[id^="google_ads_iframe"]',
                        'iframe[id*="google_ads"]',
                        'iframe[name*="google_ads"]',
                        'amp-ad',
                        'amp-embed',
                        'amp-sticky-ad',
                        'iframe[src*="doubleclick"]',
                        'iframe[src*="googlesyndication"]',
                        'iframe[src*="adnxs"]',
                        'iframe[src*="taboola"]',
                        'iframe[src*="outbrain"]',
                        'iframe[src*="mgid"]',
                        'iframe[src*="exoclick"]',
                        'iframe[src*="adsterra"]',
                        'iframe[src*="highperformanceformat"]',
                        'iframe[src*="profitabledisplaynetwork"]',
                        'iframe[src*="topcreativeformat"]',
                        'iframe[src*="popads"]',
                        'iframe[src*="propeller"]',
                        'iframe[src*="monetag"]',
                        'iframe[src*="admaven"]',
                        'iframe[src*="tsyndicate"]',
                        'iframe[src*="magsrv"]',
                        'iframe[src*="realsrv"]',
                        'iframe[src*="juicyads"]',
                        'iframe[src*="trafficjunky"]',
                        'iframe[src*="hilltopads"]',
                        'iframe[src*="clickadu"]',
                        'iframe[src*="vidoomy"]',
                        'iframe[src*="seedtag"]',
                        'iframe[src*="pubmatic"]',
                        'iframe[src*="criteo"]',
                        'iframe[src*="revcontent"]',
                        'iframe[src*="adskeeper"]',
                        'a[href*="/aclk?"]',
                        'a[href*="doubleclick.net"]',
                        'a[href*="googleadservices.com"]',
                        'a[href*="adsterra"]',
                        'a[href*="exoclick"]',
                        'a[href*="propellerads"]',
                        'a[href*="clickadu"]',
                        'a[href*="monetag"]',
                        'a[href*="popads"]',
                        'a[href*="realsrv"]',
                        'a[href*="tsyndicate"]',
                        'ytd-ad-slot-renderer',
                        'ytd-banner-promo-renderer',
                        'ytd-promoted-sparkles-web-renderer',
                        'ytd-in-feed-ad-layout-renderer',
                        'ytm-ad-slot-renderer',
                        'ytm-companion-slot-renderer',
                        'ytm-promoted-sparkles-web-renderer',
                        'ytm-promoted-video-renderer',
                        '#masthead-ad',
                        '#player-ads',
                        '.ytp-ad-module',
                        '.ytp-ad-player-overlay',
                        '.ytp-ad-overlay-slot',
                        '.ytp-ad-overlay-container',
                        '.ytp-ad-text-overlay',
                        '.video-ads.ytp-ad-module',
                        '.mgbox',
                        '[id*="mgid"]',
                        '[class*="mgid"]',
                        '.OUTBRAIN',
                        '[id*="outbrain"]',
                        '[class*="outbrain"]',
                        '.trc_rbox_container',
                        '[id*="taboola"]',
                        '[class*="taboola"]',
                        '[id*="revcontent"]',
                        '[class*="revcontent"]',
                        '[id*="adsterra"]',
                        '[id*="exoclick"]',
                        '#rcjsload',
                        '[id^="M"][id*="ScriptRoot"]',
                        '.ad-banner',
                        '.ad_banner',
                        '.ad-container',
                        '.adContainer',
                        '.ad-wrapper',
                        '.ad_wrapper',
                        '.ad-slot',
                        '.ad_slot',
                        '.ad-unit',
                        '.ad-box',
                        '.ad-zone',
                        '.adsbox',
                        '.sticky-ad',
                        '.floating-ad',
                        '.bottom-ad',
                        '.top-ad',
                        '.header-ad',
                        '.sidebar-ad',
                        '.native-ad',
                        '[id^="sticky-ad"]',
                        '[class="sticky-ad"]',
                        '[class*=" sticky-ad "]',
                        '[class^="sticky-ad "]',
                        '[class="floating-ad"]',
                        '[class*=" floating-ad "]',
                        '[class="bottom-ad"]',
                        '[class*=" bottom-ad "]',
                        '[class="native-ad"]',
                        '[class*=" native-ad "]',
                        '.sponsored-ad',
                        '.sponsored-post',
                        '[data-ad]',
                        '[data-ads]',
                        '[data-ad-name]',
                        '[data-ad-type]',
                        '[data-ad-slot]',
                        '[data-ad-unit]',
                        '[data-ad-client]',
                        '[data-adunit]',
                        '[data-ad-manager-id]',
                        '[data-dfp]',
                        '[data-revive-zoneid]',
                        '[data-google-query-id]',
                        '[data-testid^="ad-"]',
                        '[data-testid^="ads-"]',
                        '[data-testid*="-ad-"]',
                        '[data-testid$="-ad"]'
                        ].join(',') + ' { display: none !important; visibility: hidden !important; width: 0 !important; height: 0 !important; min-width: 0 !important; min-height: 0 !important; max-height: 0 !important; margin: 0 !important; padding: 0 !important; border: none !important; overflow: hidden !important; pointer-events: none !important; }';
                        target.appendChild(style);
                        return true;
                    } catch (e) {
                        return false;
                    }
                }

                if (!ensureStyle()) {
                    document.addEventListener('DOMContentLoaded', ensureStyle, { once: true });
                }

                var host = (location.hostname || '').toLowerCase();
                if (host.indexOf('youtube.com') === -1 && host.indexOf('youtu.be') === -1) return;

                function skipYouTubeAds() {
                    try {
                        var player = document.getElementById('movie_player');
                        if (!player) return;
                        if (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting')) {
                            var video = player.querySelector('video');
                            if (video) {
                                video.muted = true;
                                video.playbackRate = 16;
                                if (isFinite(video.duration) && video.duration > 0.5 && video.currentTime < video.duration - 0.15) {
                                    video.currentTime = video.duration - 0.08;
                                }
                                if (!video.__d1dmAdHook) {
                                    video.__d1dmAdHook = true;
                                    video.addEventListener('timeupdate', function() {
                                        if (player.classList.contains('ad-showing') || player.classList.contains('ad-interrupting')) {
                                            if (isFinite(video.duration) && video.duration > 0.5 && video.currentTime < video.duration - 0.15) {
                                                video.currentTime = video.duration - 0.08;
                                            }
                                            var b = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button, .ytp-ad-skip-button-modern');
                                            if (b) b.click();
                                        }
                                    });
                                }
                            }
                            var skipBtn = document.querySelector('.ytp-ad-skip-button, .ytp-skip-ad-button, .ytp-ad-skip-button-modern');
                            if (skipBtn) skipBtn.click();
                        }
                        var errScreen = player.querySelector('.ytp-error, .ytp-error-content-wrap');
                        if (errScreen && !window.__d1dmYtErrorRetried) {
                            var txt = (errScreen.textContent || '').toLowerCase();
                            if (txt.indexOf('ad') !== -1 || txt.indexOf('anuncio') !== -1 || txt.indexOf('bloqueador') !== -1 || txt.indexOf('reproduc') !== -1) {
                                window.__d1dmYtErrorRetried = true;
                                setTimeout(function() {
                                    if (typeof player.loadVideoById === 'function') {
                                        var m = location.search.match(/[?&]v=([^&]+)/);
                                        if (m && m[1]) {
                                            player.loadVideoById(m[1]);
                                            return;
                                        }
                                    }
                                    if (location.search.indexOf('d1dm_yt_bypass=1') === -1) {
                                        var sep = location.search ? '&' : '?';
                                        location.replace(location.pathname + location.search + sep + 'd1dm_yt_bypass=1' + location.hash);
                                    }
                                }, 450);
                            }
                        }
                    } catch (e) {}
                }

                window.__d1dmYtAdTick = skipYouTubeAds;

                function observePlayer() {
                    try {
                        var player = document.getElementById('movie_player');
                        if (!player) return;
                        if (!window.__d1dmYtAdObserver && window.MutationObserver) {
                            window.__d1dmYtAdObserver = new MutationObserver(function() { skipYouTubeAds(); });
                            window.__d1dmYtAdObserver.observe(player, { attributes: true, attributeFilter: ['class'] });
                        }
                        skipYouTubeAds();
                    } catch (e) {}
                }

                if (!window.__d1dmYtCosmeticInit) {
                    window.__d1dmYtCosmeticInit = true;
                    if (document.readyState === 'loading') {
                        document.addEventListener('DOMContentLoaded', observePlayer, { once: true });
                    } else {
                        observePlayer();
                    }
                    setTimeout(observePlayer, 1200);
                } else {
                    observePlayer();
                }
            })();
        """.trimIndent()

        private val BOTH_JS = "$POPUP_JS\n$YOUTUBE_AD_STRIP_JS\n$AD_COSMETIC_JS"

        fun buildCosmeticScript(adBlockEnabled: Boolean, blockPopups: Boolean): String = when {
            adBlockEnabled && blockPopups -> BOTH_JS
            adBlockEnabled -> "$YOUTUBE_AD_STRIP_JS\n$AD_COSMETIC_JS"
            blockPopups -> POPUP_JS
            else -> ""
        }

        fun buildCosmeticCssInjectionJs(css: String): String {
            if (css.isBlank()) return ""
            val escaped = buildString(css.length + 16) {
                append('"')
                for (ch in css) {
                    when (ch) {
                        '\\' -> append("\\\\")
                        '"' -> append("\\\"")
                        '\n' -> append("\\n")
                        '\r' -> Unit
                        '\t' -> append("\\t")
                        else -> append(ch)
                    }
                }
                append('"')
            }
            return """
                (function() {
                    var inject = function() {
                        try {
                            if (document.getElementById('__d1dm_abp_css')) return;
                            var st = document.createElement('style');
                            st.id = '__d1dm_abp_css';
                            st.textContent = $escaped;
                            var target = document.head || document.documentElement;
                            if (target) target.appendChild(st);
                        } catch (e) {}
                    };
                    if (document.head || document.documentElement) {
                        inject();
                    } else {
                        document.addEventListener('DOMContentLoaded', inject, { once: true });
                    }
                })();
            """.trimIndent()
        }

        const val SHIELD_BRIDGE_NAME = "D1dmShieldBridge"

        fun buildDocumentStartBootstrapJs(): String {
            return """
                (function() {
                    if (window.__d1dmDocStartRan) return;
                    window.__d1dmDocStartRan = true;
                    var isTopFrame = true;
                    try { isTopFrame = (window === window.top); } catch (e) { isTopFrame = false; }
                    ${JsBridgeScripts.STEALTH_JS}
                    try {
                        var bridge = window.$SHIELD_BRIDGE_NAME;
                        var host = (location && location.hostname) ? String(location.hostname) : '';
                        var lowerHost = host.toLowerCase();
                        var isYtHost = lowerHost.indexOf('youtube.com') !== -1 || lowerHost.indexOf('youtu.be') !== -1;
                        var allowPopups = bridge && typeof bridge.shouldBlockPopups === 'function' ? !!bridge.shouldBlockPopups(host) : true;
                        var allowAds = bridge && typeof bridge.shouldBlockAds === 'function' ? !!bridge.shouldBlockAds(host) : true;

                        if (allowPopups) {
                            $POPUP_JS
                        }
                        if (allowAds) {
                            if (isYtHost) {
                                $YOUTUBE_AD_STRIP_JS
                            }
                            if (bridge && typeof bridge.getScriptlets === 'function') {
                                var scriptletsJs = bridge.getScriptlets(host);
                                if (scriptletsJs) {
                                    try { (0, eval)(scriptletsJs); } catch (e) {}
                                }
                            }
                            if (bridge && typeof bridge.getCosmeticCss === 'function') {
                                var domainCss = bridge.getCosmeticCss(host);
                                if (domainCss) {
                                    var applyCss = function() {
                                        try {
                                            if (document.getElementById('__d1dm_abp_css')) return;
                                            var st = document.createElement('style');
                                            st.id = '__d1dm_abp_css';
                                            st.textContent = domainCss;
                                            var t = document.head || document.documentElement;
                                            if (t) t.appendChild(st);
                                        } catch (e) {}
                                    };
                                    if (document.head || document.documentElement) applyCss();
                                    document.addEventListener('DOMContentLoaded', applyCss, { once: true });
                                }
                            }
                            if (isTopFrame && bridge && typeof bridge.getProceduralCosmeticJs === 'function') {
                                var procJs = bridge.getProceduralCosmeticJs(host);
                                if (procJs) {
                                    try { (0, eval)(procJs); } catch (e) {}
                                }
                            }
                            $AD_COSMETIC_JS
                        }
                    } catch (e) {}
                    try {
                        ${JsBridgeScripts.MEDIA_DETECTOR_JS}
                    } catch (e) {}
                })();
            """.trimIndent()
        }

        fun buildCspInjectionScript(policies: List<String>): String {
            if (policies.isEmpty()) return ""
            val joined = policies.joinToString("; ")
                .replace("\\", "\\\\")
                .replace("'", "\\'")
            return """
                (function() {
                    var inject = function() {
                        try {
                            if (document.getElementById('__d1dm_csp_meta')) return;
                            var target = document.head || document.documentElement;
                            if (!target) return;
                            var meta = document.createElement('meta');
                            meta.id = '__d1dm_csp_meta';
                            meta.httpEquiv = 'Content-Security-Policy';
                            meta.content = '$joined';
                            target.appendChild(meta);
                        } catch (e) {}
                    };
                    if (document.head || document.documentElement) {
                        inject();
                    } else {
                        document.addEventListener('DOMContentLoaded', inject, { once: true });
                    }
                })();
            """.trimIndent()
        }
    }
}
