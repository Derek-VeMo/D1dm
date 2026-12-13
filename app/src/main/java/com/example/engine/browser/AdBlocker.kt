package com.example.engine.browser

import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale

/**
 * On-device ad, tracker, pop-up, redirect, and cosmetic ad-container blocker
 * with empty-slot collapsing so removed ads do not leave black or blank gaps.
 */
class AdBlocker {

    private val blockedHosts = hashSetOf(
        // Google / DoubleClick / Analytics / AdQuality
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
        // Programmatic / SSP / DSP / Native / Mediation
        "ads.pubmatic.com",
        "pubmatic.com",
        "pubmatic.co",
        "adnxs.com",
        "rubiconproject.com",
        "openx.net",
        "openx.com",
        "criteo.com",
        "criteo.net",
        "outbrain.com",
        "outbrainimg.com",
        "taboola.com",
        "scorecardresearch.com",
        "quantserve.com",
        "quantcount.com",
        "moatads.com",
        "amazon-adsystem.com",
        "ads-twitter.com",
        "analytics.twitter.com",
        "connect.facebook.net",
        "pixel.facebook.com",
        "an.facebook.com",
        "analytics.tiktok.com",
        "ads.tiktok.com",
        "tr.snapchat.com",
        "ct.pinterest.com",
        "ads.pinterest.com",
        "alb.reddit.com",
        "events.reddit.com",
        "px.ads.linkedin.com",
        "snap.licdn.com",
        "bat.bing.com",
        "ads.bing.com",
        "ads.yahoo.com",
        "gemini.yahoo.com",
        "hotjar.com",
        "mixpanel.com",
        "segment.io",
        "segment.com",
        "amplitude.com",
        "appsflyer.com",
        "adjust.com",
        "branch.io",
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
        "viglink.com",
        "33across.com",
        "sovrn.com",
        "lijit.com",
        "rtbhouse.com",
        "adform.net",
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
        "dianomi.com",
        "adtelligent.com",
        "bidtellect.com",
        "tremorhub.com",
        "smartclip.net",
        "theadx.com",
        "betterads.co",
        "improvedigital.com",
        "districtm.io",
        "1rx.io",
        "adkernel.com",
        "admanmedia.com",
        "admixer.net",
        "admixer.com",
        "adpone.com",
        "adspyglass.com",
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
        "zergnet.com",
        // Push / Pop-under / Redirect / Streaming ad networks
        "propellerads.com",
        "monetag.com",
        "popads.net",
        "popcash.net",
        "popmyads.com",
        "adsterra.com",
        "adsterratools.com",
        "highperformanceformat.com",
        "profitabledisplaynetwork.com",
        "topcreativeformat.com",
        "exoclick.com",
        "exosrv.com",
        "realsrv.com",
        "magsrv.com",
        "tsyndicate.com",
        "runative-syndicate.com",
        "adtng.com",
        "juicyads.com",
        "trafficjunky.net",
        "trafficstars.com",
        "trafficfactory.biz",
        "mgid.com",
        "mgid.io",
        "marketgid.com",
        "revcontent.com",
        "adskeeper.com",
        "hilltopads.net",
        "clickadu.com",
        "clickaine.com",
        "admaven.com",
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
        "coinzilla.com",
        "acscdn.com",
        "onmarshtomorrow.com",
        "onclickads.net",
        "onclickmax.com",
        "pushame.com",
        "pushance.com",
        "bebi.com",
        "bidvertiser.com",
        "adblade.com",
        "ero-advertising.com",
        "plugrush.com",
        "traficfactory.com",
        "adxpansion.com",
        "twinred.com",
        "prfct.co",
        "yandexadexchange.net",
        "mc.yandex.ru",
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
        "tsyndicate.com",
        "exoclick.com",
        "exosrv.com",
        "realsrv.com",
        "magsrv.com",
        "juicyads.com",
        "trafficjunky.net",
        "trafficstars.com",
        "clickadu.com",
        "adsterra.com",
        "propellerads.com",
        "monetag.com",
        "hilltopads.net",
        "popads.net",
        "popcash.net",
        "admaven.com",
        "adcash.com",
        "evadav.com",
        "richads.com",
        "zeropark.com",
        "bebi.com",
        "bidvertiser.com",
        "adblade.com",
        "plugrush.com",
        "twinred.com",
        "yandexadexchange.net",
        "mc.yandex.ru",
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
        "syndication.realsrv.com",
        "a.realsrv.com",
        "b.realsrv.com",
        "hips.reatarget.com",
        "statcounter.com",
        "histats.com",
        "clickiocdn.com",
        "infolinks.com",
        "onclickads.net",
        "onclickmax.com",
        "highperformanceformat.com",
        "profitabledisplaynetwork.com",
        "topcreativeformat.com",
        "acscdn.com",
        "onmarshtomorrow.com"
    )

    private val adSubdomainLabels = hashSetOf(
        "ad", "ads", "adserver", "adservice", "adsystem", "adclick", "adtrack", "adtech",
        "adx", "adsense", "adimg", "adcdn", "adsby", "cdn-ads", "staticads",
        "pop", "popunder", "popup", "banner", "banners",
        "track", "tracker", "tracking", "analytics", "telemetry", "metrics",
        "pixel", "beacon", "syndication", "vast", "vpaid", "preroll",
        "click", "redirect", "px", "pixel", "counter", "stat", "stats", "tag", "tags"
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
        "/prebid",
        "/pbjs",
        "/fbevents.js",
        "/gtm.js",
        "/gtag/js",
        "/analytics.js",
        "/g/collect",
        "/j/collect",
        "/popunder",
        "/pop.js",
        "/pops/",
        "/banner/",
        "/banners/",
        "/sponsored/",
        "/vast.xml",
        "/vmap.xml",
        "/vpaid",
        "/preroll",
        "/doubleclick/",
        "/pixel.gif",
        "/1x1.gif",
        "/click",
        "/redirect",
        "/track",
        "/telemetry",
        "/collect",
        "/metrics",
        "/beacon",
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
        "/trafficjunky"
    )

    private val blockedPathRegex = Regex(
        blockedPathFragments.joinToString(separator = "|") { Regex.escape(it) }
    )

    fun shouldBlock(requestUrl: String, pageHost: String? = null): Boolean {
        if (!requestUrl.startsWith("http://", ignoreCase = true) &&
            !requestUrl.startsWith("https://", ignoreCase = true)
        ) {
            return false
        }
        val host = extractHostLower(requestUrl) ?: return false
        val pathStart = findPathStart(requestUrl)
        val pathAndQuery = if (pathStart in 0 until requestUrl.length) {
            requestUrl.substring(pathStart).substringBefore('#').lowercase(Locale.ROOT)
        } else {
            ""
        }

        // For first-party document host, only block explicit ad/tracking endpoints (e.g., /aclk, /pagead, /ads/)
        val cleanPageHost = pageHost?.lowercase(Locale.ROOT)?.trimEnd('.')
        if (cleanPageHost != null && host == cleanPageHost) {
            return pathAndQuery.length >= 4 && blockedPathRegex.containsMatchIn(pathAndQuery)
        }

        if (isHostBlocked(host)) return true

        if (hasAdSubdomainLabel(host)) return true

        if (pathAndQuery.length >= 4 && blockedPathRegex.containsMatchIn(pathAndQuery)) return true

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
        val mime = if (isHtmlDocument) "text/html" else "text/plain"
        val bodyBytes = if (isHtmlDocument) EMPTY_BLOCKED_HTML_BYTES else EMPTY_BYTES
        return WebResourceResponse(
            mime,
            "utf-8",
            200,
            "OK",
            CORS_HEADERS,
            ByteArrayInputStream(bodyBytes)
        )
    }

    companion object {
        private val EMPTY_BYTES = ByteArray(0)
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
                if (!window.__d1dmPopupPatched) {
                    window.__d1dmPopupPatched = true;
                    var stubWin = { closed: false, close: function(){}, focus: function(){}, blur: function(){}, location: { href: '' }, document: { write: function(){}, close: function(){} } };
                    try {
                        Object.defineProperty(window, 'open', {
                            value: function() { return stubWin; },
                            writable: false,
                            configurable: true
                        });
                    } catch (e) {
                        window.open = function() { return stubWin; };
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
                        '.commercial-unit-desktop-top',
                        '.pla-unit',
                        '.cu-container',
                        '.b_ad',
                        '.b_adTop',
                        '.b_adBottom',
                        '.sb_add',
                        'ins.adsbygoogle',
                        '.adsbygoogle',
                        '[id^="div-gpt-ad"]',
                        '[id^="google_ads_iframe"]',
                        'iframe[id*="google_ads"]',
                        'iframe[name*="google_ads"]',
                        'amp-ad',
                        'amp-embed',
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
                        'ytd-ad-slot-renderer',
                        'ytd-banner-promo-renderer',
                        'ytd-promoted-sparkles-web-renderer',
                        'ytm-promoted-sparkles-web-renderer',
                        '#masthead-ad',
                        '#player-ads',
                        '.ytp-ad-overlay-container',
                        '.ytp-ad-text-overlay',
                        '.video-ads.ytp-ad-module',
                        '.mgbox',
                        '.OUTBRAIN',
                        '.trc_rbox_container',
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
                        '.sponsored-ad',
                        '.sponsored-post',
                        '[data-ad-slot]',
                        '[data-ad-unit]',
                        '[data-ad-client]',
                        '[data-adunit]',
                        '[data-dfp]',
                        '[data-revive-zoneid]',
                        '[data-google-query-id]',
                        '[aria-label="Advertisement"]',
                        '[aria-label="Publicidad"]'
                    ].join(',') + ' { display: none !important; visibility: hidden !important; width: 0 !important; height: 0 !important; min-width: 0 !important; min-height: 0 !important; max-height: 0 !important; margin: 0 !important; padding: 0 !important; border: none !important; overflow: hidden !important; pointer-events: none !important; }';
                    var target = document.head || document.documentElement;
                    if (target) target.appendChild(style);
                }

                if (window.__d1dmAdSweepInit) return;
                window.__d1dmAdSweepInit = true;

                var host = (location.hostname || '').toLowerCase();
                if (host === 'youtube.com' || host.endsWith('.youtube.com') || host === 'youtu.be') {
                    return;
                }

                var adUrlRe = /(^|[/.])(doubleclick|googlesyndication|googleadservices|adservice|adserver|adsystem|adnxs|criteo|taboola|outbrain|mgid|exoclick|adsterra|highperformanceformat|profitabledisplaynetwork|topcreativeformat|popads|popcash|propellerads|monetag|admaven|adcash|tsyndicate|magsrv|realsrv|juicyads|trafficjunky|hilltopads|clickadu|revcontent|adskeeper|pubmatic|openx|rubiconproject|smartadserver|mediavine|ezoic|freestar|nitropay|vidoomy|seedtag|teads|connatix|aniview|adspyglass|bidgear|galaksion|evadav|richads|aclk|pagead|popunder|preroll|vast|vpaid)([/.?=&]|$)/i;

                function isProtected(el) {
                    if (!el) return true;
                    var tag = el.tagName;
                    if (tag === 'BODY' || tag === 'HTML' || tag === 'MAIN' || tag === 'ARTICLE' || tag === 'NAV' || tag === 'HEADER' || tag === 'VIDEO' || tag === 'AUDIO') return true;
                    var id = (el.id || '').toLowerCase();
                    return id === 'movie_player' || id === 'player' || id === 'app' || id === 'content';
                }

                function hideNode(el) {
                    if (isProtected(el) || el.__d1dmHidden) return;
                    el.__d1dmHidden = true;
                    el.style.setProperty('display', 'none', 'important');
                    el.style.setProperty('height', '0', 'important');
                    el.style.setProperty('min-height', '0', 'important');
                    el.style.setProperty('margin', '0', 'important');
                    el.style.setProperty('padding', '0', 'important');
                }

                function hasRealContent(el) {
                    if (el.children && el.children.length > 3) return true;
                    if (el.querySelector && el.querySelector('video, audio, input, textarea, select, canvas, article, main')) return true;
                    var txt = (el.textContent || '').trim();
                    return txt.length > 36;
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

                function sweepAdNodes() {
                    try {
                        var candidates = document.querySelectorAll('iframe, ins.adsbygoogle, amp-ad, amp-embed, [data-ad-slot], [data-google-query-id], .ad-banner, .ad-container, .ad-wrapper, .ad-slot, .adsbox');
                        for (var i = 0; i < candidates.length && i < 80; i++) {
                            var el = candidates[i];
                            if (el.__d1dmHidden || isProtected(el)) continue;
                            if (el.tagName === 'IFRAME') {
                                var src = el.getAttribute('src') || el.getAttribute('data-src') || '';
                                if (adUrlRe.test(src)) collapseWithParents(el);
                            } else if (!hasRealContent(el)) {
                                collapseWithParents(el);
                            }
                        }
                    } catch (e) {}
                }

                sweepAdNodes();
                setTimeout(sweepAdNodes, 1200);
            })();
        """.trimIndent()

        private val BOTH_JS = "$POPUP_JS\n$AD_COSMETIC_JS"

        fun buildCosmeticScript(adBlockEnabled: Boolean, blockPopups: Boolean): String = when {
            adBlockEnabled && blockPopups -> BOTH_JS
            adBlockEnabled -> AD_COSMETIC_JS
            blockPopups -> POPUP_JS
            else -> ""
        }
    }
}
