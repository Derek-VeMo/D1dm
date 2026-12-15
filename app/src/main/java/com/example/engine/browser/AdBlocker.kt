package com.example.engine.browser

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.util.Locale

/**
 * On-device ad, tracker, pop-up, redirect, service-worker push-ad, and cosmetic
 * ad-container blocker with MutationObserver support and empty-slot collapsing.
 */
class AdBlocker(
    val abpEngine: AbpFilterEngine = AbpFilterEngine()
) {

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
        "cdn.cookielaw.org"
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
        "galaksion"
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

    fun reloadRules(extraRules: List<String>) = abpEngine.reloadRules(extraRules)

    fun reloadFilterPacks(packRules: List<String>, customRules: List<String>? = null) =
        abpEngine.reloadFilterPacks(packRules, customRules)

    fun getCosmeticCssForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String = abpEngine.getCosmeticCssForHost(pageHost, tabId, isIncognito)

    fun getProceduralCosmeticJsForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String = abpEngine.getProceduralCosmeticJsForHost(pageHost, tabId, isIncognito)

    fun getScriptletJsForHost(
        pageHost: String?,
        tabId: String? = null,
        isIncognito: Boolean = false
    ): String = abpEngine.getScriptletJsForHost(pageHost, tabId, isIncognito)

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
        isIncognito: Boolean = false
    ): AdBlockDecision {
        if (!requestUrl.startsWith("http://", ignoreCase = true) &&
            !requestUrl.startsWith("https://", ignoreCase = true)
        ) {
            return AdBlockDecision(blocked = false)
        }
        if (abpEngine.isDomainPaused(pageHost, tabId, isIncognito)) {
            return AdBlockDecision(blocked = false)
        }

        val abpDecision = abpEngine.evaluateRequest(requestUrl, pageHost, resourceType, tabId, isIncognito)
        if (abpDecision.blocked) {
            if (!tabId.isNullOrBlank()) {
                abpEngine.recordCustomEvent(
                    tabId = tabId,
                    pageHost = pageHost,
                    requestUrl = requestUrl,
                    resourceType = resourceType,
                    matchedRule = abpDecision.matchedRule,
                    category = abpDecision.category
                )
            }
            return abpDecision
        }
        // Explicit @@ exception rule from ABP engine overrides heuristic fallback
        if (abpDecision.matchedRule.startsWith("@@")) {
            return abpDecision
        }

        val host = extractHostLower(requestUrl) ?: return AdBlockDecision(blocked = false)
        if (isAllowlistedHost(host)) return AdBlockDecision(blocked = false)

        val isExplicitAdDomain = isHostBlocked(host) || blockedHostKeywords.any { host.contains(it) }
        if (resourceType == RequestResourceType.STYLESHEET && !isExplicitAdDomain) {
            return AdBlockDecision(blocked = false)
        }
        val isExplicitAdHost = isExplicitAdDomain || hasAdSubdomainLabel(host)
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

        val cleanPageHost = pageHost?.lowercase(Locale.ROOT)?.trimEnd('.')
        val matchedRule: String? = when {
            isHostBlocked(host) -> "||$host^"
            hasAdSubdomainLabel(host) -> "[subdominio-ad] ||$host^"
            blockedHostKeywords.any { host.contains(it) } -> "[host-ad] $host"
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
                    pageHost = pageHost,
                    requestUrl = requestUrl,
                    resourceType = resourceType,
                    matchedRule = matchedRule,
                    category = category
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
        val a = hostA?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        val b = hostB?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return a == b || a.endsWith(".$b") || b.endsWith(".$a")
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

        val cleanPageHost = pageHost?.lowercase(Locale.ROOT)?.trimEnd('.')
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

    private fun hasAdSubdomainLabel(host: String): Boolean {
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
                if (end > start && host.substring(start, end) in adSubdomainLabels) {
                    return true
                }
            }
            start = dot + 1
        }
        return false
    }

    fun isHostBlocked(host: String): Boolean {
        val clean = host.lowercase(Locale.ROOT).trimEnd('.')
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
                                if (popRe.test(target) || (target.indexOf('http') === 0 && doc.location && target.indexOf(doc.location.hostname) === -1)) {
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
                                    if ((tgt === '_blank' && !this.isConnected) || popRe.test(href)) {
                                        return;
                                    }
                                    return origAnchorClick.apply(this, arguments);
                                };
                            }
                            var origDispatch = Anchor.prototype.dispatchEvent;
                            if (origDispatch) {
                                Anchor.prototype.dispatchEvent = function(evt) {
                                    if (evt && (evt.type === 'click' || evt.type === 'mousedown' || evt.type === 'mouseup')) {
                                        var href = (this.href || '');
                                        var tgt = (this.target || '').toLowerCase();
                                        if (tgt === '_blank' || !this.isConnected || popRe.test(href)) {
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

                patchWin(window);
                patchAccessibleFrames();
                setTimeout(patchAccessibleFrames, 700);
            })();
        """.trimIndent()

        private val YOUTUBE_AD_STRIP_JS = """
            (function() {
                var host = (location.hostname || '').toLowerCase();
                if (host.indexOf('youtube.com') === -1 && host.indexOf('youtu.be') === -1) return;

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
                if (!document.getElementById('__d1dm_ad_css')) {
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
                    var target = document.head || document.documentElement;
                    if (target) target.appendChild(style);
                }

                if (window.__d1dmAdSweepInit) {
                    if (window.__d1dmSweepAdNodes) window.__d1dmSweepAdNodes();
                    return;
                }
                window.__d1dmAdSweepInit = true;

                var adUrlRe = /(^|[/.])(doubleclick|googlesyndication|googleadservices|adservice|adserver|adsystem|adnxs|criteo|taboola|outbrain|mgid|exoclick|exdynsrv|adsterra|highperformanceformat|profitabledisplaynetwork|topcreativeformat|popads|popcash|propellerads|monetag|admaven|adcash|tsyndicate|magsrv|realsrv|juicyads|trafficjunky|trafficstars|hilltopads|clickadu|revcontent|adskeeper|pubmatic|openx|rubiconproject|smartadserver|mediavine|ezoic|freestar|nitropay|vidoomy|seedtag|teads|connatix|aniview|adspyglass|bidgear|galaksion|evadav|richads|aclk|pagead|popunder|preroll|vast|vpaid|afu\.php|ntfc\.php)([/.?=&]|$)/i;

                function isProtected(el) {
                    if (!el) return true;
                    var tag = el.tagName;
                    if (tag === 'BODY' || tag === 'HTML' || tag === 'MAIN' || tag === 'ARTICLE' || tag === 'NAV' ||
                        tag === 'HEADER' || tag === 'FOOTER' || tag === 'SECTION' || tag === 'FORM' ||
                        tag === 'UL' || tag === 'OL' || tag === 'TABLE' || tag === 'TBODY' || tag === 'TR' || tag === 'TD' ||
                        tag === 'VIDEO' || tag === 'AUDIO') return true;
                    var id = (el.id || '').toLowerCase();
                    if (id === 'movie_player' || id === 'player' || id === 'app' || id === 'content') return true;
                    var role = (el.getAttribute && el.getAttribute('role') || '').toLowerCase();
                    return role === 'main' || role === 'navigation' || role === 'region';
                }

                function hideNode(el) {
                    if (isProtected(el) || el.__d1dmHidden) return;
                    el.__d1dmHidden = true;
                    el.style.setProperty('display', 'none', 'important');
                    el.style.setProperty('height', '0', 'important');
                    el.style.setProperty('min-height', '0', 'important');
                    el.style.setProperty('margin', '0', 'important');
                    el.style.setProperty('padding', '0', 'important');
                    el.style.setProperty('pointer-events', 'none', 'important');
                }

                function hasRealContent(el) {
                    if (el.children && el.children.length > 1) return true;
                    if (el.querySelector && el.querySelector('video, audio, input, textarea, select, canvas, article, main, img, h1, h2, h3, p')) return true;
                    var txt = (el.textContent || '').trim();
                    return txt.length > 24;
                }

                function collapseWithParents(el) {
                    if (isProtected(el)) return;
                    hideNode(el);
                    var parent = el.parentElement;
                    for (var depth = 0; depth < 2 && parent; depth++) {
                        if (isProtected(parent) || hasRealContent(parent)) break;
                        hideNode(parent);
                        parent = parent.parentElement;
                    }
                }

                function rectsOverlapRatio(a, b) {
                    var ix = Math.max(0, Math.min(a.right, b.right) - Math.max(a.left, b.left));
                    var iy = Math.max(0, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
                    var area = b.width * b.height;
                    return area > 0 ? (ix * iy) / area : 0;
                }

                function isPlayerControlNode(el) {
                    if (!el) return false;
                    var tag = el.tagName;
                    if (tag === 'BUTTON' || tag === 'INPUT' || tag === 'SELECT') return true;
                    var role = (el.getAttribute && el.getAttribute('role') || '').toLowerCase();
                    if (role === 'slider' || role === 'progressbar' || role === 'button') return true;
                    var cls = (typeof el.className === 'string' ? el.className : '').toLowerCase();
                    if ((cls.indexOf('vjs-') !== -1 || cls.indexOf('plyr') !== -1 || cls.indexOf('jw-') !== -1 ||
                        cls.indexOf('ytp-') !== -1 || cls.indexOf('mejs-') !== -1 || cls.indexOf('shaka-') !== -1) &&
                        cls.indexOf('-ad') === -1 && cls.indexOf('ad-') === -1 && cls.indexOf('overlay-ad') === -1) {
                        return true;
                    }
                    return !!(el.closest && el.closest('.vjs-control-bar, .plyr__controls, .jw-controls, .ytp-chrome-bottom, .ytp-chrome-top'));
                }

                var checkedOverlays = typeof WeakSet === 'function' ? new WeakSet() : null;

                function neutralizeTransparentOverlays() {
                    try {
                        var videos = document.querySelectorAll('video');
                        var hasVideo = videos.length > 0;
                        var vw = window.innerWidth || 360;
                        var vh = window.innerHeight || 640;
                        var videoRects = [];
                        for (var v = 0; v < videos.length && v < 6; v++) {
                            var vr = videos[v].getBoundingClientRect();
                            if (vr.width > 120 && vr.height > 80) {
                                videoRects.push(vr);
                            }
                        }

                        var candidateSet = [];
                        var seenSet = typeof Set === 'function' ? new Set() : null;
                        function addCandidate(node) {
                            if (!node || node.__d1dmHidden) return;
                            if (checkedOverlays && checkedOverlays.has(node)) return;
                            if (seenSet) {
                                if (seenSet.has(node)) return;
                                seenSet.add(node);
                            }
                            candidateSet.push(node);
                        }

                        var baseNodes = document.querySelectorAll(
                            'body > div[style*="fixed"], body > a[target="_blank"], body > aside[style*="fixed"], ' +
                            '[class*="overlay" i], [class*="interstitial" i], [id*="overlay" i], ' +
                            'div[style*="z-index"]'
                        );
                        for (var i = 0; i < baseNodes.length && i < 60; i++) addCandidate(baseNodes[i]);

                        if (hasVideo) {
                            for (var v2 = 0; v2 < videos.length && v2 < 4; v2++) {
                                var p = videos[v2].parentElement;
                                for (var d = 0; d < 2 && p && p !== document.body; d++) {
                                    var kids = p.children || [];
                                    for (var k = 0; k < kids.length && k < 15; k++) {
                                        if (kids[k] !== videos[v2] && !kids[k].contains(videos[v2])) {
                                            addCandidate(kids[k]);
                                        }
                                    }
                                    p = p.parentElement;
                                }
                            }
                        }

                        for (var idx = 0; idx < candidateSet.length && idx < 80; idx++) {
                            var el = candidateSet[idx];
                            if (checkedOverlays) checkedOverlays.add(el);
                            if (isProtected(el) || isPlayerControlNode(el)) continue;
                            if (el.querySelector && el.querySelector('video, .vjs-control-bar, .plyr__controls, .jw-controls')) continue;
                            var cs = window.getComputedStyle(el);
                            if (cs.position !== 'fixed' && cs.position !== 'absolute') continue;
                            var z = parseInt(cs.zIndex, 10);
                            if (isNaN(z) || z < 5) continue;
                            var r = el.getBoundingClientRect();
                            if (r.width < 24 || r.height < 24) continue;

                            var coversScreen = cs.position === 'fixed' && r.width >= vw * 0.7 && r.height >= vh * 0.5;
                            var coversAnyVideo = false;
                            for (var vrIdx = 0; vrIdx < videoRects.length; vrIdx++) {
                                if (rectsOverlapRatio(r, videoRects[vrIdx]) >= 0.45) {
                                    coversAnyVideo = true;
                                    break;
                                }
                            }
                            if (!coversScreen && !coversAnyVideo) continue;

                            var hasControlsInside = !!(el.querySelector && el.querySelector('input, button, [role="slider"], .vjs-control-bar, .plyr__controls'));
                            var isInvisible = !hasControlsInside && (
                                parseFloat(cs.opacity) < 0.1 ||
                                (cs.backgroundColor === 'rgba(0, 0, 0, 0)' && (el.textContent || '').trim().length === 0 && !el.querySelector('img, video, input, button'))
                            );
                            var hrefAttr = (el.getAttribute && el.getAttribute('href')) || '';
                            var isAdLink = el.tagName === 'A' && (el.target === '_blank' || hrefAttr.indexOf('http') === 0 || adUrlRe.test(hrefAttr));
                            var innerAdHref = false;
                            if (!isAdLink && el.querySelector) {
                                var adAnchor = el.querySelector('a[target="_blank"], a[href*="http"]');
                                if (adAnchor && !hasControlsInside && ((adAnchor.textContent || '').trim().length < 24 || adUrlRe.test(adAnchor.href || ''))) {
                                    innerAdHref = true;
                                }
                            }
                            var clsId = ((typeof el.className === 'string' ? el.className : '') + ' ' + (el.id || '')).toLowerCase();
                            var looksLikeAdOverlay = /pop|ad-|_ad|adsbox|banner|sponsor|promo|interstitial/.test(clsId) && !hasControlsInside;

                            if (isInvisible || isAdLink || innerAdHref || looksLikeAdOverlay) {
                                hideNode(el);
                            }
                        }
                    } catch (e) {}
                }

                function skipYouTubeAds() {
                    try {
                        var host = (location.hostname || '').toLowerCase();
                        if (host.indexOf('youtube.com') === -1) return;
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

                function sweepAdNodes() {
                    try {
                        var candidates = document.querySelectorAll(
                            'iframe, ins.adsbygoogle, ins[data-ad-status], amp-ad, amp-embed, amp-sticky-ad, ' +
                            '[data-ad-slot], [data-google-query-id], [data-ad], [data-ads], ' +
                            '.ad-banner, .ad-container, .ad-wrapper, .ad-slot, .adsbox, ' +
                            '.sticky-ad, .floating-ad, .bottom-ad, .top-ad, .mgbox, .OUTBRAIN, .trc_rbox_container, ' +
                            'ytm-ad-slot-renderer, ytm-companion-slot-renderer, ytd-ad-slot-renderer'
                        );
                        for (var i = 0; i < candidates.length && i < 120; i++) {
                            var el = candidates[i];
                            if (el.__d1dmHidden || isProtected(el)) continue;
                            if (el.tagName === 'IFRAME') {
                                var src = el.getAttribute('src') || el.getAttribute('data-src') || '';
                                if (adUrlRe.test(src) || !src) collapseWithParents(el);
                            } else if (el.matches && el.matches('ins.adsbygoogle, ins[data-ad-status], amp-ad, amp-embed, amp-sticky-ad, .mgbox, .OUTBRAIN, .trc_rbox_container, ytm-ad-slot-renderer, ytm-companion-slot-renderer, ytd-ad-slot-renderer')) {
                                collapseWithParents(el);
                            } else if (!hasRealContent(el)) {
                                collapseWithParents(el);
                            }
                        }
                        neutralizeTransparentOverlays();
                        skipYouTubeAds();
                    } catch (e) {}
                }

                window.__d1dmSweepAdNodes = sweepAdNodes;
                if (document.readyState === 'loading') {
                    document.addEventListener('DOMContentLoaded', sweepAdNodes, { once: true });
                } else {
                    sweepAdNodes();
                }

                if (window.MutationObserver && !window.__d1dmAdObserver) {
                    var timer = null;
                    var scheduleSweep = function() {
                        if (timer) return;
                        timer = setTimeout(function() {
                            timer = null;
                            if (typeof requestIdleCallback === 'function') {
                                requestIdleCallback(sweepAdNodes, { timeout: 600 });
                            } else {
                                sweepAdNodes();
                            }
                        }, 1100);
                    };
                    window.__d1dmAdObserver = new MutationObserver(function(mutations) {
                        for (var m = 0; m < mutations.length; m++) {
                            var added = mutations[m].addedNodes;
                            for (var n = 0; n < added.length; n++) {
                                if (added[n].nodeType === 1) {
                                    scheduleSweep();
                                    return;
                                }
                            }
                        }
                    });
                    var rootNode = document.documentElement || document.body;
                    if (rootNode) {
                        window.__d1dmAdObserver.observe(rootNode, { childList: true, subtree: true });
                    }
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
                    ${JsBridgeScripts.STEALTH_JS}
                    try {
                        var bridge = window.$SHIELD_BRIDGE_NAME;
                        var host = (location && location.hostname) ? String(location.hostname) : '';
                        var allowPopups = bridge && typeof bridge.shouldBlockPopups === 'function' ? !!bridge.shouldBlockPopups(host) : true;
                        var allowAds = bridge && typeof bridge.shouldBlockAds === 'function' ? !!bridge.shouldBlockAds(host) : true;

                        if (allowPopups) {
                            $POPUP_JS
                        }
                        if (allowAds) {
                            $YOUTUBE_AD_STRIP_JS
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
                            if (bridge && typeof bridge.getProceduralCosmeticJs === 'function') {
                                var procJs = bridge.getProceduralCosmeticJs(host);
                                if (procJs) {
                                    try { (0, eval)(procJs); } catch (e) {}
                                }
                            }
                            var runCosmetic = function() {
                                $AD_COSMETIC_JS
                            };
                            if (document.readyState === 'loading') {
                                document.addEventListener('DOMContentLoaded', runCosmetic, { once: true });
                            } else {
                                runCosmetic();
                            }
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
                    if (document.getElementById('__d1dm_csp_meta')) return;
                    var meta = document.createElement('meta');
                    meta.id = '__d1dm_csp_meta';
                    meta.httpEquiv = 'Content-Security-Policy';
                    meta.content = '$joined';
                    var target = document.head || document.documentElement;
                    if (target) target.appendChild(meta);
                })();
            """.trimIndent()
        }
    }
}
