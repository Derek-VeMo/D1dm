package com.example.ui.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.os.Build
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.example.engine.browser.AdBlockDecision
import com.example.engine.browser.AdBlocker
import com.example.engine.browser.JsBridgeScripts
import com.example.engine.browser.MediaSniffer
import com.example.engine.browser.RequestResourceType
import java.util.concurrent.atomic.AtomicReference

/**
 * Manages reusable WebView instances per tab so switching tabs preserves scroll/page state
 * without reloading, while properly isolating and wiping incognito tabs upon close.
 */
class WebViewPool(
    private val adBlocker: AdBlocker,
    private val mediaSniffer: MediaSniffer,
    private val onPageState: (
        tabId: String,
        url: String,
        title: String?,
        isLoading: Boolean,
        progress: Int,
        canGoBack: Boolean,
        canGoForward: Boolean,
        finished: Boolean
    ) -> Unit,
    private val onDownloadTriggered: (url: String, contentDisposition: String?, mimeType: String?) -> Unit,
    private val onAdBlocked: () -> Unit,
    private val onPopupBlocked: () -> Unit,
    private val onOpenNewTab: (url: String, isIncognito: Boolean) -> Unit,
    private val onLinkLongPressed: (linkUrl: String, linkText: String, imageUrl: String?) -> Unit = { _, _, _ -> },
    private val onYouTubeBridgeState: (
        tabId: String,
        pageUrl: String,
        visitorData: String?,
        playerJson: String?,
        playerJsUrl: String?
    ) -> Unit = { _, _, _, _, _ -> },
    private val onLoginFormState: (tabId: String, pageUrl: String, hasLoginForm: Boolean) -> Unit = { _, _, _ -> },
    private val onCredentialsSubmitted: (
        tabId: String,
        pageUrl: String,
        siteTitle: String,
        username: String,
        password: String
    ) -> Unit = { _, _, _, _, _ -> },
    private val onPageError: (
        tabId: String,
        url: String,
        errorCode: Int,
        description: String
    ) -> Unit = { _, _, _, _ -> },
    private val onShowFullscreenView: (
        view: android.view.View,
        callback: WebChromeClient.CustomViewCallback
    ) -> Unit = { _, _ -> },
    private val onHideFullscreenView: () -> Unit = {},
    private val onJsonMediaPayload: (
        tabId: String,
        pageUrl: String,
        pageTitle: String,
        payload: String
    ) -> Unit = { _, _, _, _ -> },
    private val isAdBlockEnabled: () -> Boolean,
    private val isPopupBlockEnabled: () -> Boolean,
    private val isIncognitoThirdPartyCookiesAllowed: () -> Boolean = { true },
    private val isAutoDetectJsonMediaEnabled: () -> Boolean = { true }
) {
    private val views = mutableMapOf<String, WebView>()
    private val lastRequestedUrls = mutableMapOf<String, String>()
    private val justLoadedOnCreate = mutableMapOf<String, String>()
    private val backgroundTabIds = mutableSetOf<String>()
    private val desktopModeByTab = mutableMapOf<String, Boolean>()
    private val lastActiveMsByTab = mutableMapOf<String, Long>()
    private var cookiePolicyInitialized = false
    private var serviceWorkerHookInitialized = false
    private var resolvedMobileUa: String? = null
    private var resolvedDesktopUa: String? = null

    private fun resolveUserAgent(context: android.content.Context, isDesktopMode: Boolean): String {
        if (resolvedMobileUa == null || resolvedDesktopUa == null) {
            val defaultUa = runCatching { WebSettings.getDefaultUserAgent(context) }.getOrNull().orEmpty()
            val versionMatch = CHROME_VERSION_REGEX.find(defaultUa)?.groupValues?.getOrNull(1)
            if (defaultUa.isNotBlank() && versionMatch != null) {
                resolvedMobileUa = defaultUa.replace("; wv)", ")").replace(" Version/4.0", "")
                resolvedDesktopUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$versionMatch Safari/537.36"
            } else {
                resolvedMobileUa = MOBILE_USER_AGENT
                resolvedDesktopUa = DESKTOP_USER_AGENT
            }
        }
        return if (isDesktopMode) resolvedDesktopUa ?: DESKTOP_USER_AGENT else resolvedMobileUa ?: MOBILE_USER_AGENT
    }

    private fun ensureServiceWorkerAdBlockHook() {
        if (serviceWorkerHookInitialized) return
        serviceWorkerHookInitialized = true
        runCatching {
            ServiceWorkerController.getInstance().setServiceWorkerClient(
                object : ServiceWorkerClient() {
                    override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                        return try {
                            val reqUrl = request.url?.toString() ?: return null
                            val headers = request.requestHeaders ?: emptyMap()
                            val resType = inferResourceType(request, reqUrl, headers)
                            val decision = runCatching {
                                adBlocker.evaluateRequest(reqUrl, null, resType)
                            }.getOrDefault(AdBlockDecision(blocked = false))
                            if (decision.blocked) {
                                onAdBlocked()
                                val accept = findHeaderValue(headers, "Accept")
                                return adBlocker.emptyBlockedResponse(resType, accept)
                            }
                            null
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            )
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun getOrCreate(
        context: android.content.Context,
        tabId: String,
        isIncognito: Boolean,
        isDesktopMode: Boolean,
        initialUrl: String,
        deferLoad: Boolean = false
    ): WebView {
        views[tabId]?.let { return it }
        ensureServiceWorkerAdBlockHook()

        desktopModeByTab[tabId] = isDesktopMode
        val currentPageUrl = AtomicReference(if (initialUrl == BrowserViewModel.HOME_URL) "" else initialUrl)
        val currentPageHost = AtomicReference(AdBlocker.extractHostLower(initialUrl).orEmpty())
        val currentPageTitle = AtomicReference("")
        val lastMainDocumentBase = AtomicReference("")
        val lastCosmeticUrl = AtomicReference("")
        val lastMediaHookUrl = AtomicReference("")
        val lastProceduralUrl = AtomicReference("")
        val lastYouTubeHookUrl = AtomicReference("")
        val lastPasswordHookUrl = AtomicReference("")
        var lastReportedProgress = -1
        var docStartInjected = false

        val userAgent = resolveUserAgent(context, isDesktopMode)

        val webView = WebView(context).apply {
            isScrollbarFadingEnabled = true
            scrollBarStyle = android.view.View.SCROLLBARS_INSIDE_OVERLAY
            settings.apply {
                javaScriptEnabled = true
                // SPAs like YouTube, Google, Reddit require DOM Storage to boot even in incognito;
                // incognito data is wiped on tab close.
                domStorageEnabled = true
                @Suppress("DEPRECATION")
                databaseEnabled = !isIncognito
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = isDesktopMode
                loadWithOverviewMode = isDesktopMode
                textZoom = 100
                layoutAlgorithm = WebSettings.LayoutAlgorithm.NORMAL
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setGeolocationEnabled(false)
                savePassword = false
                saveFormData = !isIncognito
                userAgentString = userAgent
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = false
                // Use LOAD_DEFAULT even in incognito (wiped on close) so adaptive video/previews don't re-fetch constantly.
                cacheMode = WebSettings.LOAD_DEFAULT
            }

            runCatching {
                val cookieManager = CookieManager.getInstance()
                if (!cookiePolicyInitialized) {
                    cookieManager.setAcceptCookie(true)
                    cookiePolicyInitialized = true
                }
                cookieManager.setAcceptThirdPartyCookies(
                    this,
                    if (isIncognito) isIncognitoThirdPartyCookiesAllowed() else true
                )
            }

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onMediaDetected(
                        url: String,
                        mime: String,
                        durationSec: Double,
                        width: Int,
                        height: Int,
                        isPlaying: Boolean,
                        isLoopMuted: Boolean,
                        label: String
                    ) {
                        post {
                            val latestUrl = this@apply.url.orEmpty().ifBlank { currentPageUrl.get() }
                            val latestTitle = this@apply.title.orEmpty().ifBlank { currentPageTitle.get() }
                            mediaSniffer.registerJsDetectedMedia(
                                tabId = tabId,
                                url = url,
                                mimeType = mime.ifBlank { null },
                                pageUrl = latestUrl,
                                pageTitle = latestTitle,
                                durationSec = durationSec,
                                width = width,
                                height = height,
                                isPlaying = isPlaying,
                                isLoopMuted = isLoopMuted,
                                label = label.ifBlank { null }
                            )
                        }
                    }

                    @JavascriptInterface
                    fun onYouTubeState(
                        pageUrl: String,
                        visitorData: String,
                        playerJson: String,
                        playerJsUrl: String
                    ) {
                        post {
                            val resolvedUrl = pageUrl.ifBlank { this@apply.url.orEmpty() }.ifBlank { currentPageUrl.get() }
                            if (resolvedUrl.isNotBlank()) {
                                currentPageUrl.set(resolvedUrl)
                                currentPageHost.set(AdBlocker.extractHostLower(resolvedUrl).orEmpty())
                            }
                            onYouTubeBridgeState(
                                tabId,
                                resolvedUrl,
                                visitorData.takeIf { it.isNotBlank() },
                                playerJson.takeIf { it.isNotBlank() },
                                playerJsUrl.takeIf { it.isNotBlank() }
                            )
                        }
                    }

                    @JavascriptInterface
                    fun onJsonMediaPayload(payload: String) {
                        runCatching {
                            if (!isAutoDetectJsonMediaEnabled() || payload.isBlank()) return
                            val latestUrl = currentPageUrl.get()
                            val latestTitle = currentPageTitle.get()
                            onJsonMediaPayload(tabId, latestUrl, latestTitle, payload)
                        }
                    }
                },
                JsBridgeScripts.BRIDGE_NAME
            )

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun onLoginFormState(pageUrl: String, hasLoginForm: Boolean) {
                        post {
                            val resolvedUrl = pageUrl.ifBlank { this@apply.url.orEmpty() }.ifBlank { currentPageUrl.get() }
                            onLoginFormState(tabId, resolvedUrl, hasLoginForm)
                        }
                    }

                    @JavascriptInterface
                    fun onCredentialsSubmitted(
                        pageUrl: String,
                        siteTitle: String,
                        username: String,
                        password: String
                    ) {
                        if (isIncognito || password.isBlank()) return
                        post {
                            val resolvedUrl = pageUrl.ifBlank { this@apply.url.orEmpty() }.ifBlank { currentPageUrl.get() }
                            val resolvedTitle = siteTitle.ifBlank { this@apply.title.orEmpty() }.ifBlank { currentPageTitle.get() }
                            onCredentialsSubmitted(tabId, resolvedUrl, resolvedTitle, username, password)
                        }
                    }
                },
                JsBridgeScripts.PASSWORD_BRIDGE_NAME
            )

            addJavascriptInterface(
                object {
                    @JavascriptInterface
                    fun shouldBlockAds(frameHost: String?): Boolean {
                        return try {
                            if (!isAdBlockEnabled()) return false
                            val resolvedPage = currentPageHost.get().ifBlank { frameHost.orEmpty() }
                            !adBlocker.isDomainPaused(resolvedPage, tabId, isIncognito)
                        } catch (_: Throwable) {
                            false
                        }
                    }

                    @JavascriptInterface
                    fun shouldBlockPopups(frameHost: String?): Boolean {
                        return try {
                            if (!isPopupBlockEnabled()) return false
                            val resolvedPage = currentPageHost.get().ifBlank { frameHost.orEmpty() }
                            !adBlocker.isDomainPaused(resolvedPage, tabId, isIncognito)
                        } catch (_: Throwable) {
                            false
                        }
                    }

                    @JavascriptInterface
                    fun getCosmeticCss(frameHost: String?): String {
                        return try {
                            if (!isAdBlockEnabled()) return ""
                            val pageHost = currentPageHost.get().ifBlank { frameHost.orEmpty() }
                            if (adBlocker.isDomainPaused(pageHost, tabId, isIncognito)) return ""
                            val targetHost = frameHost?.takeIf { it.isNotBlank() } ?: pageHost
                            adBlocker.getCosmeticCssForHost(targetHost, tabId, isIncognito)
                        } catch (_: Throwable) {
                            ""
                        }
                    }

                    @JavascriptInterface
                    fun getProceduralCosmeticJs(frameHost: String?): String {
                        return try {
                            if (!isAdBlockEnabled()) return ""
                            val pageHost = currentPageHost.get().ifBlank { frameHost.orEmpty() }
                            if (adBlocker.isDomainPaused(pageHost, tabId, isIncognito)) return ""
                            val targetHost = frameHost?.takeIf { it.isNotBlank() } ?: pageHost
                            adBlocker.getProceduralCosmeticJsForHost(targetHost, tabId, isIncognito)
                        } catch (_: Throwable) {
                            ""
                        }
                    }

                    @JavascriptInterface
                    fun getScriptlets(frameHost: String?): String {
                        return try {
                            if (!isAdBlockEnabled()) return ""
                            val pageHost = currentPageHost.get().ifBlank { frameHost.orEmpty() }
                            if (adBlocker.isDomainPaused(pageHost, tabId, isIncognito)) return ""
                            val targetHost = frameHost?.takeIf { it.isNotBlank() } ?: pageHost
                            adBlocker.getScriptletJsForHost(targetHost, tabId, isIncognito)
                        } catch (_: Throwable) {
                            ""
                        }
                    }
                },
                AdBlocker.SHIELD_BRIDGE_NAME
            )

            val docStartSupported = runCatching {
                WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            }.getOrDefault(false)
            if (docStartSupported) {
                docStartInjected = runCatching {
                    WebViewCompat.addDocumentStartJavaScript(
                        this,
                        AdBlocker.buildDocumentStartBootstrapJs(),
                        setOf("*")
                    )
                }.isSuccess
            }

            setDownloadListener(DownloadListener { dlUrl, _, contentDisposition, mimeType, _ ->
                onDownloadTriggered(dlUrl, contentDisposition, mimeType)
            })

            setOnLongClickListener { view ->
                val wv = view as? WebView ?: return@setOnLongClickListener false
                val hit = wv.hitTestResult
                val type = hit.type
                if (type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                    type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                ) {
                    val handler = Handler(Looper.getMainLooper()) { msg ->
                        val data = msg.data
                        val href = data.getString("url").orEmpty().ifBlank { hit.extra.orEmpty() }
                        val title = data.getString("title").orEmpty().trim()
                        val imgSrc = data.getString("src")?.takeIf { it.isNotBlank() }
                        if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
                            onLinkLongPressed(href, title, imgSrc)
                        }
                        true
                    }
                    val msg = handler.obtainMessage()
                    wv.requestFocusNodeHref(msg)
                    return@setOnLongClickListener true
                } else if (type == WebView.HitTestResult.IMAGE_TYPE) {
                    val imgUrl = hit.extra.orEmpty()
                    if (imgUrl.startsWith("http://", true) || imgUrl.startsWith("https://", true)) {
                        onLinkLongPressed(imgUrl, "", imgUrl)
                        return@setOnLongClickListener true
                    }
                }
                false
            }

            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val reqUrl = request?.url?.toString() ?: return false
                    val lower = reqUrl.lowercase()
                    val pageHost = currentPageHost.get().ifBlank { null }

                    // Keep browser inside D1dm instead of throwing ERR_UNKNOWN_URL_SCHEME on intent:// / market:// deep links
                    if (!lower.startsWith("http://") &&
                        !lower.startsWith("https://") &&
                        !lower.startsWith("about:") &&
                        !lower.startsWith("blob:") &&
                        !lower.startsWith("data:")
                    ) {
                        val scheme = lower.substringBefore(':', "custom")
                        adBlocker.recordPopupOrRedirectBlocked(
                            tabId = tabId,
                            pageHost = pageHost,
                            requestUrl = reqUrl,
                            matchedRule = "[scheme-block] $scheme://"
                        )
                        if (isPopupBlockEnabled()) {
                            onPopupBlocked()
                        }
                        return true
                    }

                    // Evaluate main-frame pop-under redirects & $removeparam tracking cleanup cleanly
                    if (request?.isForMainFrame == true) {
                        if (isPopupBlockEnabled() &&
                            !adBlocker.isDomainPaused(pageHost, tabId, isIncognito) &&
                            adBlocker.isLikelyPopunderRedirect(reqUrl, pageHost)
                        ) {
                            adBlocker.recordPopupOrRedirectBlocked(
                                tabId = tabId,
                                pageHost = pageHost,
                                requestUrl = reqUrl,
                                matchedRule = "[redirect-heuristic] $reqUrl"
                            )
                            onPopupBlocked()
                            return true
                        }

                        if (isAdBlockEnabled() && view != null) {
                            val stripped = adBlocker.stripTrackingParams(reqUrl, pageHost, tabId, isIncognito)
                            if (stripped != reqUrl) {
                                view.post { view.loadUrl(stripped) }
                                return true
                            }
                        }

                        return false
                    }

                    return false
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    return try {
                        val reqUrl = request?.url?.toString() ?: return null
                        if (request.isForMainFrame) {
                            val nextBase = reqUrl.substringBefore('#')
                            val prevBase = lastMainDocumentBase.getAndSet(nextBase)
                            if (prevBase.isNotBlank() && prevBase != nextBase) {
                                mediaSniffer.clearTabForNavigation(tabId, reqUrl)
                            }
                            currentPageUrl.set(reqUrl)
                            currentPageHost.set(AdBlocker.extractHostLower(reqUrl).orEmpty())
                        }
                        val pageUrl = currentPageUrl.get()
                        val pageHost = currentPageHost.get().ifBlank { null }
                        val headers = request.requestHeaders ?: emptyMap()
                        val resType = inferResourceType(request, reqUrl, headers)

                        // Block subresource ad/tracker requests and ad iframes
                        if (!request.isForMainFrame && isAdBlockEnabled()) {
                            val decision = runCatching {
                                adBlocker.evaluateRequest(
                                    requestUrl = reqUrl,
                                    pageHost = pageHost,
                                    resourceType = resType,
                                    tabId = tabId,
                                    isIncognito = isIncognito,
                                    immediateEmit = false
                                )
                            }.getOrDefault(AdBlockDecision(blocked = false))
                            if (decision.blocked) {
                                onAdBlocked()
                                val accept = findHeaderValue(headers, "Accept")
                                return adBlocker.emptyBlockedResponse(resType, accept)
                            }
                        }

                        // Sniff direct media/stream requests at network layer including extensionless Sec-Fetch-Dest=video/audio CDNs
                        if (request.method.equals("GET", ignoreCase = true)) {
                            val secDest = findHeaderValue(headers, "Sec-Fetch-Dest")
                            val inferredMimeHint = when {
                                secDest == null -> null
                                secDest.equals("video", ignoreCase = true) -> "video/mp4"
                                secDest.equals("audio", ignoreCase = true) -> "audio/mp4"
                                else -> null
                            }
                            runCatching {
                                mediaSniffer.inspectRequestUrl(
                                    tabId = tabId,
                                    url = reqUrl,
                                    pageUrl = pageUrl,
                                    pageTitle = currentPageTitle.get(),
                                    mimeHint = inferredMimeHint,
                                    pageHost = pageHost,
                                    adAlreadyChecked = isAdBlockEnabled()
                                )
                            }
                        }
                        super.shouldInterceptRequest(view, request)
                    } catch (_: Throwable) {
                        null
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    val crashedUrl = currentPageUrl.get()
                    val didCrash = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        detail?.didCrash() == true
                    } else {
                        true
                    }
                    discardWebView(tabId, view)
                    val description = if (didCrash) {
                        "El motor web se detuvo inesperadamente al cargar esta página."
                    } else {
                        "Android cerró la pestaña para liberar memoria."
                    }
                    onPageError(tabId, crashedUrl, -1, description)
                    return true
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    val currentUrl = url ?: return
                    currentPageUrl.set(currentUrl)
                    val host = AdBlocker.extractHostLower(currentUrl).orEmpty()
                    currentPageHost.set(host)
                    currentPageTitle.set(view?.title.orEmpty())
                    lastCosmeticUrl.set("")
                    lastMediaHookUrl.set("")
                    lastProceduralUrl.set("")
                    lastYouTubeHookUrl.set("")
                    lastPasswordHookUrl.set("")
                    lastReportedProgress = 10
                    if (!docStartInjected) {
                        view?.evaluateJavascript(JsBridgeScripts.STEALTH_JS, null)
                    }
                    if (!adBlocker.isDomainPaused(host, tabId, isIncognito)) {
                        if (isAdBlockEnabled()) {
                            val cspPolicies = adBlocker.getCspPoliciesForPage(currentUrl, host, tabId, isIncognito)
                            val cspScript = AdBlocker.buildCspInjectionScript(cspPolicies)
                            if (cspScript.isNotBlank()) {
                                view?.evaluateJavascript(cspScript, null)
                            }
                            if (!docStartInjected) {
                                val cosmeticCss = adBlocker.getCosmeticCssForHost(host, tabId, isIncognito)
                                val cssScript = AdBlocker.buildCosmeticCssInjectionJs(cosmeticCss)
                                if (cssScript.isNotBlank()) {
                                    view?.evaluateJavascript(cssScript, null)
                                }
                                val scriptlets = adBlocker.getScriptletJsForHost(host, tabId, isIncognito)
                                if (scriptlets.isNotBlank()) {
                                    view?.evaluateJavascript(scriptlets, null)
                                }
                            }
                        }
                        if (!docStartInjected) {
                            val cosmetic = AdBlocker.buildCosmeticScript(isAdBlockEnabled(), isPopupBlockEnabled())
                            if (cosmetic.isNotBlank()) {
                                view?.evaluateJavascript(cosmetic, null)
                                lastCosmeticUrl.set(currentUrl)
                            }
                        }
                    }
                    onPageState(
                        tabId,
                        currentUrl,
                        view?.title,
                        true,
                        view?.progress ?: 10,
                        view?.canGoBack() ?: false,
                        view?.canGoForward() ?: false,
                        false
                    )
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    val currentUrl = url ?: return
                    currentPageUrl.set(currentUrl)
                    val host = AdBlocker.extractHostLower(currentUrl).orEmpty()
                    currentPageHost.set(host)
                    currentPageTitle.set(view?.title.orEmpty())
                    lastReportedProgress = 100
                    if (!docStartInjected) {
                        if (!adBlocker.isDomainPaused(host, tabId, isIncognito)) {
                            if (isAdBlockEnabled() && lastProceduralUrl.get() != currentUrl) {
                                lastProceduralUrl.set(currentUrl)
                                val procJs = adBlocker.getProceduralCosmeticJsForHost(host, tabId, isIncognito)
                                if (procJs.isNotBlank()) {
                                    view?.evaluateJavascript(procJs, null)
                                }
                            }
                            if (lastCosmeticUrl.get() != currentUrl) {
                                val cosmetic = AdBlocker.buildCosmeticScript(isAdBlockEnabled(), isPopupBlockEnabled())
                                if (cosmetic.isNotBlank()) {
                                    view?.evaluateJavascript(cosmetic, null)
                                    lastCosmeticUrl.set(currentUrl)
                                }
                            }
                        }
                        if (lastMediaHookUrl.get() != currentUrl) {
                            lastMediaHookUrl.set(currentUrl)
                            view?.evaluateJavascript(JsBridgeScripts.MEDIA_DETECTOR_JS, null)
                        }
                    }
                    if ((host.contains("youtube.com") || host.contains("youtu.be")) &&
                        lastYouTubeHookUrl.get() != currentUrl
                    ) {
                        lastYouTubeHookUrl.set(currentUrl)
                        view?.evaluateJavascript(JsBridgeScripts.YOUTUBE_SPA_HOOK_JS, null)
                    }
                    if (lastPasswordHookUrl.get() != currentUrl) {
                        lastPasswordHookUrl.set(currentUrl)
                        view?.evaluateJavascript(JsBridgeScripts.PASSWORD_AUTOFILL_JS, null)
                    }
                    onPageState(
                        tabId,
                        currentUrl,
                        view?.title,
                        false,
                        100,
                        view?.canGoBack() ?: false,
                        view?.canGoForward() ?: false,
                        true
                    )
                    if (view != null && !view.isAttachedToWindow && backgroundTabIds.contains(tabId)) {
                        pauseWebViewMedia(view)
                        view.onPause()
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?
                ) {
                    if (request?.isForMainFrame != true) return
                    val failUrl = request.url?.toString().orEmpty()
                    val code = error?.errorCode ?: -1
                    val desc = error?.description?.toString().orEmpty()
                    if (desc.contains("ERR_ABORTED", ignoreCase = true) ||
                        desc.contains("ERR_BLOCKED_BY_CLIENT", ignoreCase = true) ||
                        failUrl.startsWith("about:", ignoreCase = true)
                    ) {
                        return
                    }
                    onPageError(tabId, failUrl, code, desc)
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    val currentUrl = url ?: return
                    if (currentUrl == BrowserViewModel.HOME_URL || currentUrl.startsWith("about:")) return
                    currentPageUrl.set(currentUrl)
                    val host = AdBlocker.extractHostLower(currentUrl).orEmpty()
                    currentPageHost.set(host)
                    if ((host.contains("youtube.com") || host.contains("youtu.be")) &&
                        lastYouTubeHookUrl.get() != currentUrl
                    ) {
                        lastYouTubeHookUrl.set(currentUrl)
                        view?.evaluateJavascript(JsBridgeScripts.YOUTUBE_SPA_HOOK_JS, null)
                    }
                    if (lastPasswordHookUrl.get() != currentUrl) {
                        lastPasswordHookUrl.set(currentUrl)
                        view?.evaluateJavascript(JsBridgeScripts.PASSWORD_AUTOFILL_JS, null)
                    }
                    onPageState(
                        tabId,
                        currentUrl,
                        view?.title,
                        (view?.progress ?: 100) < 100,
                        view?.progress ?: 100,
                        view?.canGoBack() ?: false,
                        view?.canGoForward() ?: false,
                        !isReload
                    )
                }
            }

            webChromeClient = object : WebChromeClient() {
                private var emptyPoster: Bitmap? = null

                override fun getDefaultVideoPoster(): Bitmap {
                    return emptyPoster ?: Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also {
                        emptyPoster = it
                    }
                }

                override fun onShowCustomView(
                    view: android.view.View?,
                    callback: CustomViewCallback?
                ) {
                    if (view != null && callback != null) {
                        onShowFullscreenView(view, callback)
                    } else {
                        super.onShowCustomView(view, callback)
                    }
                }

                override fun onHideCustomView() {
                    onHideFullscreenView()
                }

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    val currentUrl = view?.url ?: return
                    val host = AdBlocker.extractHostLower(currentUrl).orEmpty()
                    if (newProgress >= 5 && !docStartInjected && lastCosmeticUrl.get() != currentUrl) {
                        if (!adBlocker.isDomainPaused(host, tabId, isIncognito)) {
                            val cosmetic = AdBlocker.buildCosmeticScript(isAdBlockEnabled(), isPopupBlockEnabled())
                            if (cosmetic.isNotBlank()) {
                                lastCosmeticUrl.set(currentUrl)
                                view.evaluateJavascript(cosmetic, null)
                            }
                        }
                    }
                    if (newProgress >= 25) {
                        if (!docStartInjected && lastMediaHookUrl.get() != currentUrl) {
                            lastMediaHookUrl.set(currentUrl)
                            view.evaluateJavascript(JsBridgeScripts.MEDIA_DETECTOR_JS, null)
                        }
                        if ((host.contains("youtube.com") || host.contains("youtu.be")) &&
                            lastYouTubeHookUrl.get() != currentUrl
                        ) {
                            lastYouTubeHookUrl.set(currentUrl)
                            view.evaluateJavascript(JsBridgeScripts.YOUTUBE_SPA_HOOK_JS, null)
                        }
                    }
                    if (newProgress != 100 && lastReportedProgress >= 0 && kotlin.math.abs(newProgress - lastReportedProgress) < 10) {
                        return
                    }
                    lastReportedProgress = newProgress
                    currentPageUrl.set(currentUrl)
                    currentPageTitle.set(view.title.orEmpty())
                    onPageState(
                        tabId,
                        currentUrl,
                        view.title,
                        newProgress < 100,
                        newProgress,
                        view.canGoBack(),
                        view.canGoForward(),
                        false
                    )
                }

                override fun onReceivedTitle(view: WebView?, title: String?) {
                    val currentUrl = view?.url ?: return
                    currentPageUrl.set(currentUrl)
                    currentPageTitle.set(title.orEmpty())
                    onPageState(
                        tabId,
                        currentUrl,
                        title,
                        (view.progress < 100),
                        view.progress,
                        view.canGoBack(),
                        view.canGoForward(),
                        false
                    )
                }

                override fun onCreateWindow(
                    view: WebView?,
                    isDialog: Boolean,
                    isUserGesture: Boolean,
                    resultMsg: Message?
                ): Boolean {
                    val hitResult = view?.hitTestResult
                    val hitType = hitResult?.type ?: WebView.HitTestResult.UNKNOWN_TYPE
                    val extraUrl = hitResult?.extra
                    val pageHost = currentPageHost.get().ifBlank { null }
                    val popupActive = isPopupBlockEnabled() && !adBlocker.isDomainPaused(pageHost, tabId, isIncognito)

                    if (popupActive && (!isUserGesture || isDialog)) {
                        adBlocker.recordPopupOrRedirectBlocked(
                            tabId = tabId,
                            pageHost = pageHost,
                            requestUrl = extraUrl ?: "about:blank",
                            matchedRule = if (!isUserGesture) "[no-user-gesture] window.open" else "[dialog-popup] window.open"
                        )
                        onPopupBlocked()
                        return false
                    }

                    val isRealLinkAnchor = hitType == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                        hitType == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
                    if (popupActive && !isRealLinkAnchor) {
                        adBlocker.recordPopupOrRedirectBlocked(
                            tabId = tabId,
                            pageHost = pageHost,
                            requestUrl = extraUrl ?: "about:blank",
                            matchedRule = "[js-window-open] hitType=$hitType"
                        )
                        onPopupBlocked()
                        return false
                    }

                    if (!extraUrl.isNullOrBlank() &&
                        (extraUrl.startsWith("http://", true) || extraUrl.startsWith("https://", true))
                    ) {
                        val decision = runCatching {
                            adBlocker.evaluateRequest(
                                requestUrl = extraUrl,
                                pageHost = pageHost,
                                resourceType = RequestResourceType.POPUP,
                                tabId = tabId,
                                isIncognito = isIncognito
                            )
                        }.getOrDefault(AdBlockDecision(blocked = false))
                        if (decision.blocked) {
                            onAdBlocked()
                            onPopupBlocked()
                            return false
                        }
                        if (popupActive && adBlocker.isLikelyPopunderRedirect(extraUrl, pageHost)) {
                            adBlocker.recordPopupOrRedirectBlocked(
                                tabId = tabId,
                                pageHost = pageHost,
                                requestUrl = extraUrl,
                                matchedRule = "[popunder-heuristic] $extraUrl"
                            )
                            onPopupBlocked()
                            return false
                        }
                        onOpenNewTab(extraUrl, isIncognito)
                        return false
                    }
                    if (popupActive) {
                        adBlocker.recordPopupOrRedirectBlocked(
                            tabId = tabId,
                            pageHost = pageHost,
                            requestUrl = extraUrl ?: "about:blank",
                            matchedRule = "[popup] window.open"
                        )
                        onPopupBlocked()
                        return false
                    }
                    return false
                }
            }

            if (!deferLoad && initialUrl != BrowserViewModel.HOME_URL) {
                lastRequestedUrls[tabId] = initialUrl
                justLoadedOnCreate[tabId] = initialUrl
                loadUrl(initialUrl)
            }
        }

        views[tabId] = webView
        return webView
    }

    fun get(tabId: String): WebView? = views[tabId]

    fun fillCredentials(tabId: String, username: String, password: String) {
        val wv = views[tabId] ?: return
        wv.evaluateJavascript(JsBridgeScripts.buildFillCredentialsJs(username, password), null)
    }

    fun setDesktopMode(tabId: String, isDesktopMode: Boolean, reloadIfLoaded: Boolean = false) {
        desktopModeByTab[tabId] = isDesktopMode
        val wv = views[tabId] ?: return
        wv.settings.userAgentString = resolveUserAgent(wv.context, isDesktopMode)
        wv.settings.useWideViewPort = isDesktopMode
        wv.settings.loadWithOverviewMode = isDesktopMode
        if (reloadIfLoaded) {
            wv.reload()
        }
    }

    fun requestMediaRescan(tabId: String) {
        val wv = views[tabId] ?: return
        wv.evaluateJavascript(
            "(function(){try{if(typeof window.__d1dmForceMediaRescan==='function'){window.__d1dmForceMediaRescan();}}catch(e){}})();",
            null
        )
        wv.evaluateJavascript(JsBridgeScripts.MEDIA_DETECTOR_JS, null)
    }

    fun requestYouTubeSnapshot(tabId: String) {
        val wv = views[tabId] ?: return
        wv.evaluateJavascript("window.__d1dmLastYtSig = '';", null)
        wv.evaluateJavascript(JsBridgeScripts.YOUTUBE_SPA_HOOK_JS, null)
    }

    fun ensureInitialLoad(tabId: String, url: String) {
        if (url == BrowserViewModel.HOME_URL || url.isBlank()) return
        val wv = views[tabId] ?: return
        if (lastRequestedUrls.containsKey(tabId)) return
        lastRequestedUrls[tabId] = url
        justLoadedOnCreate[tabId] = url
        wv.loadUrl(url)
    }

    fun pauseTab(tabId: String) {
        val wv = views[tabId] ?: return
        pauseWebViewMedia(wv)
        runCatching { wv.onPause() }
    }

    fun resumeTab(tabId: String) {
        lastActiveMsByTab[tabId] = System.currentTimeMillis()
        backgroundTabIds.remove(tabId)
        val wv = views[tabId] ?: return
        runCatching {
            wv.onResume()
            wv.resumeTimers()
        }
    }

    /**
     * Frees memory the Brave/1DM way: keeps at most [maxWarmTabs] WebViews alive (the active tab
     * plus the most-recently-active background tabs) and destroys the WebView of older background
     * tabs. Discarded tabs keep their URL/title and transparently reload when the user returns to
     * them, so the active/heavy tab always has enough memory to load.
     */
    fun discardInactiveBackgroundTabs(
        activeTabId: String,
        maxWarmTabs: Int = MAX_WARM_WEBVIEWS
    ) {
        val toDiscard = computeTabsToDiscard(views.keys, activeTabId, lastActiveMsByTab, maxWarmTabs)
        if (toDiscard.isEmpty()) return
        toDiscard.forEach { discardWebView(it) }
    }

    private fun discardWebView(tabId: String, expectedView: WebView? = null) {
        val current = views[tabId]
        val wv = if (expectedView == null || current === expectedView) {
            views.remove(tabId)
        } else {
            expectedView
        } ?: return
        if (current === wv || expectedView == null) {
            lastActiveMsByTab.remove(tabId)
            lastRequestedUrls.remove(tabId)
            justLoadedOnCreate.remove(tabId)
            backgroundTabIds.remove(tabId)
        }
        runCatching {
            pauseWebViewMedia(wv)
            wv.onPause()
            wv.stopLoading()
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            wv.removeAllViews()
            wv.destroy()
        }
    }

    fun pauseAll() {
        views.values.forEach { wv ->
            pauseWebViewMedia(wv)
            wv.onPause()
            wv.pauseTimers()
        }
    }

    fun preloadBackgroundTab(
        context: android.content.Context,
        tabId: String,
        isIncognito: Boolean,
        isDesktopMode: Boolean,
        url: String
    ) {
        if (url == BrowserViewModel.HOME_URL || url.isBlank()) return
        backgroundTabIds.add(tabId)
        getOrCreate(
            context = context,
            tabId = tabId,
            isIncognito = isIncognito,
            isDesktopMode = isDesktopMode,
            initialUrl = url,
            deferLoad = false
        )
        justLoadedOnCreate.remove(tabId)
    }

    fun loadUrlIfNeeded(tabId: String, url: String) {
        if (url == BrowserViewModel.HOME_URL) {
            lastRequestedUrls.remove(tabId)
            justLoadedOnCreate.remove(tabId)
            return
        }
        val wv = views[tabId] ?: return
        if (justLoadedOnCreate.remove(tabId) == url) {
            return
        }
        lastRequestedUrls[tabId] = url
        wv.loadUrl(url)
    }

    fun destroyTab(tabId: String, isIncognito: Boolean) {
        lastRequestedUrls.remove(tabId)
        justLoadedOnCreate.remove(tabId)
        backgroundTabIds.remove(tabId)
        desktopModeByTab.remove(tabId)
        lastActiveMsByTab.remove(tabId)
        adBlocker.clearTab(tabId)
        val webView = views.remove(tabId) ?: return
        runCatching {
            pauseWebViewMedia(webView)
            webView.onPause()
            webView.stopLoading()
            (webView.parent as? android.view.ViewGroup)?.removeView(webView)
            if (isIncognito) {
                webView.clearHistory()
                webView.clearCache(true)
                webView.clearFormData()
                runCatching { CookieManager.getInstance().removeSessionCookies(null) }
                runCatching { WebStorage.getInstance().deleteAllData() }
            }
            webView.removeAllViews()
            webView.destroy()
        }
    }

    fun destroyAll() {
        lastRequestedUrls.clear()
        justLoadedOnCreate.clear()
        backgroundTabIds.clear()
        desktopModeByTab.clear()
        lastActiveMsByTab.clear()
        views.keys.toList().forEach { adBlocker.clearTab(it) }
        views.values.forEach { wv ->
            runCatching {
                pauseWebViewMedia(wv)
                wv.onPause()
                wv.stopLoading()
                (wv.parent as? android.view.ViewGroup)?.removeView(wv)
                wv.removeAllViews()
                wv.destroy()
            }
        }
        views.clear()
    }

    private fun pauseWebViewMedia(webView: WebView) {
        runCatching {
            webView.evaluateJavascript(
                "(function(){try{document.querySelectorAll('video,audio').forEach(function(m){m.pause();});}catch(e){}})();",
                null
            )
        }
    }

    private fun findHeaderValue(headers: Map<String, String>, key: String): String? {
        headers[key]?.let { return it }
        for ((k, v) in headers) {
            if (k.equals(key, ignoreCase = true)) return v
        }
        return null
    }

    private fun inferResourceType(
        request: WebResourceRequest,
        url: String,
        headers: Map<String, String> = request.requestHeaders ?: emptyMap()
    ): RequestResourceType {
        if (request.isForMainFrame) return RequestResourceType.DOCUMENT
        val dest = findHeaderValue(headers, "Sec-Fetch-Dest")
        if (dest != null) {
            when {
                dest.equals("script", ignoreCase = true) -> return RequestResourceType.SCRIPT
                dest.equals("iframe", ignoreCase = true) ||
                    dest.equals("frame", ignoreCase = true) -> return RequestResourceType.SUBDOCUMENT
                dest.equals("image", ignoreCase = true) -> return RequestResourceType.IMAGE
                dest.equals("style", ignoreCase = true) -> return RequestResourceType.STYLESHEET
                dest.equals("video", ignoreCase = true) ||
                    dest.equals("audio", ignoreCase = true) -> return RequestResourceType.MEDIA
                dest.equals("empty", ignoreCase = true) -> return RequestResourceType.XHR
            }
        }
        val pathEnd = urlPathEnd(url)
        val schemeSep = url.indexOf("://")
        val pathStart = if (schemeSep >= 0) {
            val slash = url.indexOf('/', schemeSep + 3)
            if (slash in 0 until pathEnd) slash else -1
        } else {
            0
        }
        if (pathStart >= 0) {
            return when {
                hasPathSuffix(url, pathEnd, pathStart, ".js") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".mjs") -> RequestResourceType.SCRIPT
                hasPathSuffix(url, pathEnd, pathStart, ".css") -> RequestResourceType.STYLESHEET
                hasPathSuffix(url, pathEnd, pathStart, ".png") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".jpg") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".jpeg") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".gif") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".webp") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".svg") -> RequestResourceType.IMAGE
                hasPathSuffix(url, pathEnd, pathStart, ".mp4") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".m3u8") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".mpd") ||
                    hasPathSuffix(url, pathEnd, pathStart, ".webm") -> RequestResourceType.MEDIA
                headers.containsKey("X-Requested-With") -> RequestResourceType.XHR
                else -> RequestResourceType.OTHER
            }
        }
        return if (headers.containsKey("X-Requested-With")) RequestResourceType.XHR else RequestResourceType.OTHER
    }

    private fun urlPathEnd(url: String): Int {
        val queryIdx = url.indexOf('?')
        val hashIdx = url.indexOf('#')
        return when {
            queryIdx < 0 -> if (hashIdx < 0) url.length else hashIdx
            hashIdx < 0 -> queryIdx
            else -> minOf(queryIdx, hashIdx)
        }
    }

    private fun hasPathSuffix(url: String, pathEnd: Int, pathStart: Int, suffix: String): Boolean {
        val start = pathEnd - suffix.length
        return start > pathStart &&
            url.regionMatches(start, suffix, 0, suffix.length, ignoreCase = true)
    }

    companion object {
        private val CHROME_VERSION_REGEX = Regex("""Chrome/([0-9.]+)""")

        const val DESKTOP_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36"
        const val MOBILE_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"

        /** Maximum WebViews kept alive at once (active tab + recent background tabs). */
        const val MAX_WARM_WEBVIEWS = 6

        /**
         * Pure LRU selection used by [discardInactiveBackgroundTabs]: returns the background tabs
         * whose WebView should be destroyed so that no more than [maxWarmTabs] WebViews (including
         * [activeTabId]) stay warm. The active tab is never discarded. Returns an empty set when
         * the count is already within budget or [maxWarmTabs] is not positive.
         */
        fun computeTabsToDiscard(
            warmTabIds: Collection<String>,
            activeTabId: String,
            lastActiveMs: Map<String, Long>,
            maxWarmTabs: Int
        ): Set<String> {
            if (maxWarmTabs < 1) return emptySet()
            val background = warmTabIds.filter { it != activeTabId }
            val totalWarm = background.size + 1
            if (totalWarm <= maxWarmTabs) return emptySet()
            val excess = totalWarm - maxWarmTabs
            return background
                .sortedBy { lastActiveMs[it] ?: 0L }
                .take(excess)
                .toSet()
        }
    }
}
