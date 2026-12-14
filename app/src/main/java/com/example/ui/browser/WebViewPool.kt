package com.example.ui.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import com.example.engine.browser.AdBlocker
import com.example.engine.browser.JsBridgeScripts
import com.example.engine.browser.MediaSniffer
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
    private val isAdBlockEnabled: () -> Boolean,
    private val isPopupBlockEnabled: () -> Boolean
) {
    private val views = mutableMapOf<String, WebView>()
    private val lastRequestedUrls = mutableMapOf<String, String>()
    private val justLoadedOnCreate = mutableMapOf<String, String>()
    private val backgroundTabIds = mutableSetOf<String>()
    private var cachedBrowserUa: String? = null
    private var cookiePolicyInitialized = false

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

        val currentPageUrl = AtomicReference(if (initialUrl == BrowserViewModel.HOME_URL) "" else initialUrl)
        val currentPageHost = AtomicReference(AdBlocker.extractHostLower(initialUrl).orEmpty())
        val currentPageTitle = AtomicReference("")
        val lastMainDocumentBase = AtomicReference("")
        val lastCosmeticUrl = AtomicReference("")
        var lastReportedProgress = -1

        val userAgent = if (isDesktopMode) {
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        } else {
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        }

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
                useWideViewPort = true
                loadWithOverviewMode = true
                mediaPlaybackRequiresUserGesture = true
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                setGeolocationEnabled(false)
                savePassword = false
                saveFormData = !isIncognito
                userAgentString = userAgent
                setSupportMultipleWindows(true)
                javaScriptCanOpenWindowsAutomatically = false
                cacheMode = if (isIncognito) WebSettings.LOAD_NO_CACHE else WebSettings.LOAD_DEFAULT
            }

            val cookieManager = CookieManager.getInstance()
            if (!cookiePolicyInitialized) {
                cookieManager.setAcceptCookie(true)
                cookiePolicyInitialized = true
            }
            cookieManager.setAcceptThirdPartyCookies(this, !isIncognito)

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
                },
                JsBridgeScripts.BRIDGE_NAME
            )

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

                    // Keep browser inside D1dm instead of throwing ERR_UNKNOWN_URL_SCHEME on deep links
                    if (!lower.startsWith("http://") &&
                        !lower.startsWith("https://") &&
                        !lower.startsWith("about:") &&
                        !lower.startsWith("blob:") &&
                        !lower.startsWith("data:")
                    ) {
                        if (isPopupBlockEnabled()) {
                            onPopupBlocked()
                        }
                        return true
                    }

                    // Block explicit ad/popunder navigations (never blocks legitimate redirects like youtube.com -> m.youtube.com)
                    if (isAdBlockEnabled() && adBlocker.shouldBlock(reqUrl, pageHost)) {
                        onAdBlocked()
                        return true
                    }

                    return false
                }

                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?
                ): WebResourceResponse? {
                    val reqUrl = request?.url?.toString() ?: return null
                    if (request.isForMainFrame) {
                        val nextBase = reqUrl.substringBefore('#')
                        val prevBase = lastMainDocumentBase.getAndSet(nextBase)
                        if (prevBase.isNotBlank() && prevBase != nextBase) {
                            mediaSniffer.clearTab(tabId)
                        }
                        currentPageUrl.set(reqUrl)
                        currentPageHost.set(AdBlocker.extractHostLower(reqUrl).orEmpty())
                    }
                    val pageUrl = currentPageUrl.get()
                    val pageHost = currentPageHost.get().ifBlank { null }

                    // Never block main-frame document unless it's a known ad domain/path (already handled by pageHost check)
                    if (!request.isForMainFrame && isAdBlockEnabled() && adBlocker.shouldBlock(reqUrl, pageHost)) {
                        onAdBlocked()
                        val accept = request.requestHeaders["Accept"].orEmpty()
                        val isDoc = accept.contains("text/html", ignoreCase = true)
                        return adBlocker.emptyBlockedResponse(isHtmlDocument = isDoc)
                    }

                    // Sniff direct media/stream requests at network layer without redundant AdBlocker/URI parsing
                    if (request.method.equals("GET", ignoreCase = true)) {
                        mediaSniffer.inspectRequestUrl(
                            tabId = tabId,
                            url = reqUrl,
                            pageUrl = pageUrl,
                            pageTitle = currentPageTitle.get(),
                            mimeHint = null,
                            pageHost = pageHost,
                            adAlreadyChecked = isAdBlockEnabled()
                        )
                    }
                    return super.shouldInterceptRequest(view, request)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    val currentUrl = url ?: return
                    currentPageUrl.set(currentUrl)
                    currentPageHost.set(AdBlocker.extractHostLower(currentUrl).orEmpty())
                    currentPageTitle.set(view?.title.orEmpty())
                    lastCosmeticUrl.set("")
                    lastReportedProgress = 10
                    view?.evaluateJavascript(JsBridgeScripts.STEALTH_JS, null)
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
                    currentPageHost.set(AdBlocker.extractHostLower(currentUrl).orEmpty())
                    currentPageTitle.set(view?.title.orEmpty())
                    lastCosmeticUrl.set(currentUrl)
                    lastReportedProgress = 100
                    val cosmetic = AdBlocker.buildCosmeticScript(isAdBlockEnabled(), isPopupBlockEnabled())
                    if (cosmetic.isNotBlank()) {
                        view?.evaluateJavascript(cosmetic, null)
                    }
                    view?.evaluateJavascript(JsBridgeScripts.MEDIA_DETECTOR_JS, null)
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

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    super.doUpdateVisitedHistory(view, url, isReload)
                    val currentUrl = url ?: return
                    if (currentUrl == BrowserViewModel.HOME_URL || currentUrl.startsWith("about:")) return
                    currentPageUrl.set(currentUrl)
                    currentPageHost.set(AdBlocker.extractHostLower(currentUrl).orEmpty())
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

                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    val currentUrl = view?.url ?: return
                    if (newProgress >= 35 && lastCosmeticUrl.get() != currentUrl) {
                        lastCosmeticUrl.set(currentUrl)
                        val cosmetic = AdBlocker.buildCosmeticScript(isAdBlockEnabled(), isPopupBlockEnabled())
                        if (cosmetic.isNotBlank()) {
                            view.evaluateJavascript(cosmetic, null)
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
                    if (isPopupBlockEnabled() && !isUserGesture) {
                        onPopupBlocked()
                        return false
                    }
                    val hitResult = view?.hitTestResult
                    val extraUrl = hitResult?.extra
                    val pageHost = currentPageHost.get().ifBlank { null }

                    if (!extraUrl.isNullOrBlank() &&
                        (extraUrl.startsWith("http://", true) || extraUrl.startsWith("https://", true))
                    ) {
                        if (isAdBlockEnabled() && adBlocker.shouldBlock(extraUrl, pageHost)) {
                            onAdBlocked()
                            onPopupBlocked()
                            return false
                        }
                        onOpenNewTab(extraUrl, isIncognito)
                        return false
                    }
                    if (isPopupBlockEnabled()) {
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
        wv.onPause()
    }

    fun resumeTab(tabId: String) {
        backgroundTabIds.remove(tabId)
        views[tabId]?.onResume()
    }

    fun pauseAll() {
        views.values.forEach { wv ->
            pauseWebViewMedia(wv)
            wv.onPause()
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
        val webView = views.remove(tabId) ?: return
        pauseWebViewMedia(webView)
        webView.onPause()
        webView.stopLoading()
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        if (isIncognito) {
            webView.clearHistory()
            webView.clearCache(true)
            webView.clearFormData()
            CookieManager.getInstance().removeSessionCookies(null)
            WebStorage.getInstance().deleteAllData()
        }
        webView.removeAllViews()
        webView.destroy()
    }

    fun destroyAll() {
        lastRequestedUrls.clear()
        justLoadedOnCreate.clear()
        backgroundTabIds.clear()
        views.values.forEach { wv ->
            pauseWebViewMedia(wv)
            wv.onPause()
            wv.stopLoading()
            (wv.parent as? android.view.ViewGroup)?.removeView(wv)
            wv.removeAllViews()
            wv.destroy()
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
}
