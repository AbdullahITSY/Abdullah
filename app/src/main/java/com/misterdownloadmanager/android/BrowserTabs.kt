package com.misterdownloadmanager.android

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.SslErrorHandler
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.ProfileStore
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

interface TabScreen {
    fun tabChanged(tab: BrowserTab)
    fun openTab(url: String, private: Boolean, from: BrowserTab?): BrowserTab
    fun download(tab: BrowserTab, url: String, userAgent: String?, disposition: String?, mime: String?, length: Long)
    fun linkMenu(tab: BrowserTab, link: String?, image: String?)
    fun fullScreen(view: View?, done: WebChromeClient.CustomViewCallback?)
    fun pickFiles(callback: ValueCallback<Array<Uri>>, params: WebChromeClient.FileChooserParams): Boolean
    fun openOutside(url: String): Boolean
    fun closeTab(tab: BrowserTab)
    fun startPageSearch(tab: BrowserTab, query: String) {}
    fun startPageAddShortcut() {}
    fun startPageMenuShortcut(id: String) {}
    fun isDarkTheme(): Boolean = true
}

object BrowserTabs {
    const val LIVE = 2
    private val tabs = ArrayList<BrowserTab>()
    var current: BrowserTab? = null
        private set

    @Volatile
    var webViewInitialized: Boolean = false
        private set

    internal fun markWebViewInitialized() {
        webViewInitialized = true
    }

    fun all(): List<BrowserTab> = tabs.toList()
    fun of(private: Boolean): List<BrowserTab> = tabs.filter { it.private == private }

    fun add(tab: BrowserTab, after: BrowserTab?) {
        val at = after?.let { tabs.indexOf(it) }?.takeIf { it >= 0 }
        if (at != null) tabs.add(at + 1, tab) else tabs.add(tab)
    }

    fun select(tab: BrowserTab?) {
        current = tab
        tab?.used = SystemClock.elapsedRealtime()
        val live = tabs.filter { it.web != null && it !== tab }.sortedByDescending { it.used }
        live.drop(LIVE - 1).forEach { it.sleep() }
    }

    fun remove(tab: BrowserTab) {
        val i = tabs.indexOf(tab)
        tabs.remove(tab)
        tab.destroy()
        if (tab.private && tabs.none { it.private }) Browser.clearPrivate()
        if (current === tab) {
            current = tabs.filter { it.private == tab.private }.getOrNull((i - 1).coerceAtLeast(0))
                ?: tabs.lastOrNull()
        }
    }

    fun removeAll(private: Boolean) {
        of(private).forEach { remove(it) }
    }

    fun saved(): String {
        val a = org.json.JSONArray()
        for (t in tabs.filter { !it.private && it.url.isNotEmpty() }) {
            a.put(JSONObject().put("u", t.url).put("t", t.title).put("c", t === current))
        }
        return a.toString()
    }

    /**
     * Persists all non-private tab URLs and active selection, destroys every live WebView and
     * thumbnail bitmap, and clears the in-memory tab list so Chromium can release renderer memory
     * immediately during MOVIE_FOCUS_MODE. Tabs restore lazily when BrowserActivity next opens.
     */
    fun saveAndDestroyAll(context: Context) {
        if (tabs.isEmpty() && !webViewInitialized) return
        val hasPrivate = tabs.any { it.private }
        val nonPrivate = tabs.filter { !it.private && it.url.isNotEmpty() }
        if (nonPrivate.isNotEmpty()) {
            val serialized = saved()
            context.getSharedPreferences("browser", Context.MODE_PRIVATE)
                .edit()
                .putString("tabs", serialized)
                .apply()
        }
        val snapshot = tabs.toList()
        tabs.clear()
        current = null
        snapshot.forEach { tab ->
            runCatching { tab.destroy() }
        }
        if (hasPrivate) {
            runCatching { Browser.clearPrivate() }
        }
        webViewInitialized = false
    }
}

class BrowserTab(val private: Boolean, var url: String, var title: String = "") {
    var web: WebView? = null
        private set
    private var state: Bundle? = null
    var screen: TabScreen? = null
    var used = SystemClock.elapsedRealtime()
    var thumb: Bitmap? = null
    var progress = 100
    var loading = false
    var desktop = Browser.desktopDefault
    var error: String? = null
    var certError = false
    var sslError: SslError? = null

    @Volatile
    var page: String = url

    val requests = AtomicInteger()
    val blocked = AtomicInteger()
    val blockNanos = AtomicLong()
    val blockMax = AtomicLong()
    val checks = AtomicInteger()

    val media = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    val streams = java.util.concurrent.CopyOnWriteArrayList<String>()

    @Volatile
    var player = false

    fun view(context: Context): WebView {
        web?.let {
            (it.context as? MutableContextWrapper)?.baseContext = context
            return it
        }
        BrowserTabs.markWebViewInitialized()
        val w = WebView(MutableContextWrapper(context))
        if (private && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try {
                ProfileStore.getInstance().getOrCreateProfile(Browser.PRIVATE_PROFILE)
                WebViewCompat.setProfile(w, Browser.PRIVATE_PROFILE)
            } catch (e: Throwable) {
                Log.w(Browser.TAG, "the private profile", e)
            }
        }
        setUp(w)
        web = w
        val saved = state
        state = null
        if (saved != null && w.restoreState(saved) != null) {
            // restored
        } else if (url.isNotEmpty()) {
            if (url == Browser.START_PAGE_URL) {
                loadStartPage(w, context)
            } else if (AdultContentBlocker.isBlocked(url)) {
                w.loadDataWithBaseURL(
                    "https://vdm-blocked.invalid/",
                    AdultContentBlocker.buildBlockedHtmlPage(Browser.rtl),
                    "text/html",
                    "utf-8",
                    null,
                )
            } else {
                val safe = AdultContentBlocker.enforceSafeSearch(url)
                url = safe
                w.loadUrl(safe)
            }
        }
        return w
    }

    fun loadStartPage(w: WebView, context: Context) {
        url = Browser.START_PAGE_URL
        page = Browser.START_PAGE_URL
        title = context.getString(R.string.browser_start_title)
        loading = false
        error = null
        certError = false
        sslError = null
        val dark = screen?.isDarkTheme() ?: true
        val html = BrowserShortcuts.buildStartPageHtml(
            shortcuts = BrowserShortcuts.list(context),
            dark = dark,
            rtl = Browser.rtl,
            title = context.getString(R.string.browser_start_title),
            searchHint = context.getString(R.string.browser_search_hint),
            shortcutsSection = context.getString(R.string.browser_shortcuts_section),
            addSiteLabel = context.getString(R.string.browser_add_site),
        )
        w.loadDataWithBaseURL(BrowserShortcuts.START_PAGE_BASE_URL, html, "text/html", "utf-8", null)
        screen?.tabChanged(this)
    }

    fun sleep() {
        val w = web ?: return
        val b = Bundle()
        w.saveState(b)
        state = b
        (w.parent as? android.view.ViewGroup)?.removeView(w)
        w.destroy()
        web = null
    }

    fun destroy() {
        val w = web ?: return
        (w.parent as? android.view.ViewGroup)?.removeView(w)
        w.stopLoading()
        w.destroy()
        web = null
        thumb = null
    }

    fun detach(app: Context) {
        val w = web ?: return
        (w.parent as? android.view.ViewGroup)?.removeView(w)
        (w.context as? MutableContextWrapper)?.baseContext = app
    }

    fun detach(screen: Context, app: Context) {
        val w = web ?: return
        if ((w.context as? MutableContextWrapper)?.baseContext !== screen) return
        detach(app)
    }

    fun cookies(of: String): String? = try {
        if (private && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            ProfileStore.getInstance().getProfile(Browser.PRIVATE_PROFILE)?.cookieManager?.getCookie(of)
        } else {
            CookieManager.getInstance().getCookie(of)
        }
    } catch (e: Throwable) {
        null
    }

    fun userAgent(): String = web?.settings?.userAgentString ?: ""

    private fun newPage(address: String) {
        page = address
        requests.set(0)
        blocked.set(0)
        blockNanos.set(0)
        blockMax.set(0)
        checks.set(0)
        media.clear()
        streams.clear()
        player = false
        error = null
        certError = false
        sslError = null
        tappedRedirect = false
        redirectsLogged.clear()
        appLinkBack.pageStarted(address, SystemClock.elapsedRealtime())
    }

    private var tappedRedirect = false
    private val redirectsLogged = HashSet<String>()

    private fun logRedirect(what: String, host: String) {
        if (redirectsLogged.add("$what $host")) Log.i(Browser.TAG, "app redirect ${Browser.host(page)}: $what $host")
    }

    private fun stopAppRedirect(u: Uri, gesture: Boolean, redirect: Boolean): Boolean {
        if (!redirect) tappedRedirect = false
        val host = u.host?.lowercase() ?: return false
        if (!AppRedirects.isRedirect(host, u.path)) return false
        if (gesture && !redirect) {
            tappedRedirect = true
            return false
        }
        if (redirect && tappedRedirect) return false
        logRedirect(if (redirect) "stopped a server redirect to" else "stopped (not tapped)", host)
        if (redirect) redirectStopped = true
        return true
    }

    private var redirectStopped = false

    fun intentFallback(view: WebView, url: String): Boolean {
        if (!url.startsWith("intent:")) return false
        val fallback = try {
            Intent.parseUri(url, Intent.URI_INTENT_SCHEME).getStringExtra("browser_fallback_url")
        } catch (e: Exception) {
            null
        } ?: return false
        val f = Uri.parse(fallback)
        val host = f.host?.lowercase()
        if (f.scheme?.lowercase() !in setOf("http", "https") || host.isNullOrEmpty()) return false
        if (AppRedirects.isRedirect(host, f.path) || fallback == view.url) return false
        logRedirect("went to its web fallback", host)
        view.post { view.loadUrl(fallback) }
        return true
    }

    private val appLinkBack = AppLinkBack()

    fun backFromAppLink(view: WebView) {
        val host = Browser.host(page)
        if (!view.canGoBack() || !appLinkBack.back(host, SystemClock.elapsedRealtime())) return
        view.post { view.goBack() }
    }

    private fun logFigures() {
        val n = checks.get()
        if (n == 0) return
        Log.i(
            Browser.TAG,
            "shield ${Browser.host(page)}: ${blocked.get()} of ${requests.get()} requests blocked ($n checks)",
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setUp(w: WebView) {
        val s = w.settings
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.mediaPlaybackRequiresUserGesture = true
        s.setSupportMultipleWindows(true)
        s.javaScriptCanOpenWindowsAutomatically = false
        s.builtInZoomControls = true
        s.displayZoomControls = false
        s.loadWithOverviewMode = true
        s.useWideViewPort = true
        s.allowFileAccess = false
        s.allowContentAccess = false
        s.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        if (private) s.cacheMode = WebSettings.LOAD_NO_CACHE
        s.userAgentString = agent(WebSettings.getDefaultUserAgent(w.context), desktop)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(s, true)
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, false)
        w.addJavascriptInterface(Shield(this), "MdmShield")
        w.addJavascriptInterface(StartPageBridge(this), "VdmStartPage")
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(w, COSMETIC_JS, setOf("*"))
        }
        w.webViewClient = Client(this)
        w.webChromeClient = Chrome(this)
        w.setDownloadListener { address, ua, disposition, mime, length ->
            val shown = w.url
            if (!shown.isNullOrEmpty() && shown != address && (url == address || page == address)) {
                url = shown
                page = shown
                loading = false
                screen?.tabChanged(this)
            }
            screen?.download(this, address, ua, disposition, mime, length)
        }
        w.setOnLongClickListener {
            val hit = w.hitTestResult
            when (hit.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> { screen?.linkMenu(this, hit.extra, null); true }
                WebView.HitTestResult.IMAGE_TYPE -> { screen?.linkMenu(this, null, hit.extra); true }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    val image = hit.extra
                    val answer = android.os.Handler(android.os.Looper.getMainLooper()) { m ->
                        screen?.linkMenu(this, m.data.getString("url"), image)
                        true
                    }
                    w.requestFocusNodeHref(answer.obtainMessage())
                    true
                }
                else -> false
            }
        }
    }

    fun useDesktop(on: Boolean) {
        desktop = on
        val w = web ?: return
        w.settings.userAgentString = agent(WebSettings.getDefaultUserAgent(w.context), on)
        w.reload()
    }

    private class Shield(private val tab: BrowserTab) {
        @JavascriptInterface
        fun cosmetic(url: String): String =
            if (Browser.blocking(Browser.host(tab.page))) BrowserNative.nativeCosmetic(url) else NONE

        @JavascriptInterface
        fun hidden(classes: String, ids: String, exceptions: String): String =
            if (Browser.blocking(Browser.host(tab.page))) BrowserNative.nativeHidden(classes, ids, exceptions) else ""

        @JavascriptInterface
        fun player(sources: String) {
            var added = false
            for (a in sources.split(' ')) {
                val u = a.trim()
                if ((u.startsWith("http://") || u.startsWith("https://")) && tab.media.add(u)) added = true
            }
            if (!tab.player || added) {
                tab.player = true
                tab.web?.post { tab.screen?.tabChanged(tab) }
            }
        }
    }

    private class StartPageBridge(private val tab: BrowserTab) {
        private fun isOnStartPage(): Boolean = tab.url == Browser.START_PAGE_URL

        @JavascriptInterface
        fun search(query: String) {
            if (!isOnStartPage()) return
            val q = query.trim()
            if (q.isEmpty()) return
            tab.web?.post { tab.screen?.startPageSearch(tab, q) }
        }

        @JavascriptInterface
        fun openShortcut(rawUrl: String) {
            if (!isOnStartPage()) return
            val valid = BrowserShortcuts.normalizeAndValidateUrl(rawUrl) ?: return
            tab.web?.post { tab.screen?.startPageSearch(tab, valid) }
        }

        @JavascriptInterface
        fun addShortcut() {
            if (!isOnStartPage()) return
            tab.web?.post { tab.screen?.startPageAddShortcut() }
        }

        @JavascriptInterface
        fun menuShortcut(id: String) {
            if (!isOnStartPage()) return
            val cleanId = id.trim()
            if (cleanId.isEmpty()) return
            tab.web?.post { tab.screen?.startPageMenuShortcut(cleanId) }
        }
    }

    private class Client(private val tab: BrowserTab) : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url
            return when (u.scheme?.lowercase()) {
                "http", "https" -> {
                    val rawUrl = u.toString()
                    if (AdultContentBlocker.isBlocked(rawUrl)) {
                        if (request.isForMainFrame) {
                            view.loadDataWithBaseURL(
                                "https://vdm-blocked.invalid/",
                                AdultContentBlocker.buildBlockedHtmlPage(Browser.rtl),
                                "text/html",
                                "utf-8",
                                null,
                            )
                        }
                        return true
                    }
                    val safeUrl = AdultContentBlocker.enforceSafeSearch(rawUrl)
                    if (request.isForMainFrame && safeUrl != rawUrl) {
                        view.post { view.loadUrl(safeUrl) }
                        return true
                    }
                    if (!request.isForMainFrame) return false
                    val gesture = request.hasGesture()
                    val stop = tab.stopAppRedirect(u, gesture, request.isRedirect)
                    if (!stop) tab.appLinkBack.navigation(rawUrl, gesture, request.isRedirect, SystemClock.elapsedRealtime())
                    stop
                }
                "about", "data", "blob", "javascript" -> false
                else -> {
                    val gesture = request.hasGesture()
                    val opened = gesture && tab.screen?.openOutside(u.toString()) == true
                    if (!opened && request.isForMainFrame && !tab.intentFallback(view, u.toString()) && !gesture) {
                        tab.backFromAppLink(view)
                    }
                    true
                }
            }
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            if (url.startsWith(BrowserShortcuts.START_PAGE_BASE_URL)) {
                tab.url = Browser.START_PAGE_URL
                tab.page = Browser.START_PAGE_URL
                tab.loading = false
                tab.error = null
                tab.screen?.tabChanged(tab)
                return
            }
            if (url.startsWith("https://vdm-blocked.invalid")) {
                tab.loading = false
                tab.screen?.tabChanged(tab)
                return
            }
            if (AdultContentBlocker.isBlocked(url)) {
                view.stopLoading()
                tab.loading = false
                view.loadDataWithBaseURL(
                    "https://vdm-blocked.invalid/",
                    AdultContentBlocker.buildBlockedHtmlPage(Browser.rtl),
                    "text/html",
                    "utf-8",
                    null,
                )
                return
            }
            val safeUrl = AdultContentBlocker.enforceSafeSearch(url)
            if (safeUrl != url) {
                view.stopLoading()
                view.post { view.loadUrl(safeUrl) }
                return
            }
            tab.newPage(url)
            tab.url = url
            tab.loading = true
            tab.screen?.tabChanged(tab)
        }

        override fun onPageFinished(view: WebView, url: String) {
            if (url.startsWith(BrowserShortcuts.START_PAGE_BASE_URL)) {
                tab.url = Browser.START_PAGE_URL
                tab.page = Browser.START_PAGE_URL
                tab.loading = false
                tab.error = null
                tab.screen?.tabChanged(tab)
                return
            }
            if (url.startsWith("https://vdm-blocked.invalid")) {
                tab.loading = false
                tab.screen?.tabChanged(tab)
                return
            }
            if (AdultContentBlocker.isBlocked(url)) {
                view.loadDataWithBaseURL(
                    "https://vdm-blocked.invalid/",
                    AdultContentBlocker.buildBlockedHtmlPage(Browser.rtl),
                    "text/html",
                    "utf-8",
                    null,
                )
                return
            }
            tab.loading = false
            val shown = view.url
            if (tab.redirectStopped && shown != null && shown != url) {
                tab.redirectStopped = false
                tab.url = shown
                tab.screen?.tabChanged(tab)
                return
            }
            tab.redirectStopped = false
            tab.url = url
            view.title?.let { if (it.isNotBlank()) tab.title = it }
            if (!tab.private && tab.error == null) Browser.History.add(url, tab.title)
            view.evaluateJavascript(COSMETIC_JS, null)
            view.evaluateJavascript(PLAYER_JS, null)
            if (AdultContentBlocker.isSearchResultsPage(url)) {
                view.evaluateJavascript(AdultContentBlocker.buildSearchDomFilterJs(), null)
            }
            // Auto-sync signed-in YouTube/Google cookies for yt-dlp whenever user browses YouTube/Google
            val host = Browser.host(url).orEmpty()
            if (!tab.private && (host == "youtube.com" || host.endsWith(".youtube.com") || host == "accounts.google.com" || host.endsWith(".google.com"))) {
                val nowMs = SystemClock.elapsedRealtime()
                val lastMs = lastCookieSyncMs[host] ?: 0L
                if (nowMs - lastMs >= COOKIE_SYNC_COOLDOWN_MS) {
                    lastCookieSyncMs[host] = nowMs
                    val appCtx = view.context.applicationContext
                    cookieSyncExecutor.execute {
                        runCatching { CookieManager.getInstance().flush() }
                        val synced = com.misterdownloadmanager.android.engine.YtDlpCookieManager.syncFromWebViewCookieManager(appCtx)
                        if (synced.isSuccess) {
                            com.misterdownloadmanager.android.engine.DownloadManagerCore.getInstance(appCtx).ytDlpManager.refreshCookieFlag()
                        }
                    }
                }
            }
            tab.logFigures()
            tab.screen?.tabChanged(tab)
        }

        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
            val address = request.url.toString()
            if (AdultContentBlocker.isBlocked(address)) {
                return if (request.isForMainFrame) {
                    WebResourceResponse(
                        "text/html",
                        "utf-8",
                        ByteArrayInputStream(AdultContentBlocker.buildBlockedHtmlPage(Browser.rtl).toByteArray(Charsets.UTF_8)),
                    )
                } else {
                    WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
            }
            if (request.isForMainFrame) return null

            val page = tab.page
            if (AdultContentBlocker.isBlocked(page)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }

            tab.requests.incrementAndGet()
            val accept = request.requestHeaders["Accept"] ?: request.requestHeaders["accept"] ?: ""
            if (isMedia(address, accept) && tab.media.add(address)) {
                if (isStream(address)) tab.streams.add(address)
                view.post { tab.screen?.tabChanged(tab) }
            }

            // Hybrid on-device image filter on search result pages
            if (AdultContentBlocker.isSearchResultsPage(page) &&
                isSearchImageRequest(address, accept) &&
                SkinToneImageFilter.shouldInspectImageUrl(address)
            ) {
                val blockedPng = SkinToneImageFilter.inspectAndMaybeBlock(address, request.requestHeaders)
                if (blockedPng != null) {
                    tab.blocked.incrementAndGet()
                    return WebResourceResponse("image/png", null, ByteArrayInputStream(blockedPng))
                }
            }

            if (!Browser.blocking(Browser.host(page))) return null
            val t0 = System.nanoTime()
            val block = BrowserNative.nativeBlock(address, page, accept, 0) == 1
            val dt = System.nanoTime() - t0
            tab.blockNanos.addAndGet(dt)
            tab.checks.incrementAndGet()
            tab.blockMax.accumulateAndGet(dt) { a, b -> maxOf(a, b) }
            if (!block) return null
            if (tab.blocked.incrementAndGet() % 4 == 1) view.post { tab.screen?.tabChanged(tab) }
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }

        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            tab.certError = true
            tab.sslError = error
            tab.error = Browser.tr("This site's certificate isn't valid. The page wasn't loaded.")
            tab.screen?.tabChanged(tab)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (!request.isForMainFrame) return
            tab.error = Browser.tr("This page couldn't be loaded: {error}", "error" to error.description)
            tab.screen?.tabChanged(tab)
        }

        override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
            Log.w(Browser.TAG, "a tab's page process ended (crashed: ${detail.didCrash()})")
            tab.destroy()
            tab.screen?.tabChanged(tab)
            return true
        }
    }

    private class Chrome(private val tab: BrowserTab) : WebChromeClient() {
        override fun onProgressChanged(view: WebView, newProgress: Int) {
            tab.progress = newProgress
            tab.screen?.tabChanged(tab)
        }

        override fun onReceivedTitle(view: WebView, title: String?) {
            if (!title.isNullOrBlank()) tab.title = title
            tab.screen?.tabChanged(tab)
        }

        override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
            if (!isUserGesture) return false
            val screen = tab.screen ?: return false
            val opened = screen.openTab("", tab.private, tab)
            val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
            transport.webView = opened.view(view.context.let { (it as? MutableContextWrapper)?.baseContext ?: it })
            resultMsg.sendToTarget()
            return true
        }

        override fun onCloseWindow(window: WebView) {
            tab.screen?.closeTab(tab)
        }

        override fun onShowCustomView(view: View, callback: CustomViewCallback) {
            tab.screen?.fullScreen(view, callback)
        }

        override fun onHideCustomView() {
            tab.screen?.fullScreen(null, null)
        }

        override fun onShowFileChooser(webView: WebView, filePathCallback: ValueCallback<Array<Uri>>, fileChooserParams: FileChooserParams): Boolean =
            tab.screen?.pickFiles(filePathCallback, fileChooserParams) ?: false

        override fun onGeolocationPermissionsShowPrompt(origin: String, callback: android.webkit.GeolocationPermissions.Callback) {
            callback.invoke(origin, false, false)
        }

        override fun onPermissionRequest(request: android.webkit.PermissionRequest) {
            request.deny()
        }
    }

    companion object {
        const val NONE = """{"css":"","generic":false,"exceptions":[]}"""
        private const val COOKIE_SYNC_COOLDOWN_MS = 30_000L
        private val lastCookieSyncMs = ConcurrentHashMap<String, Long>()
        private val cookieSyncExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "vdm-cookie-sync").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }

        fun isMedia(url: String, accept: String): Boolean {
            if (accept.startsWith("video/") || accept.startsWith("audio/")) return true
            val path = Uri.parse(url).path?.lowercase() ?: return false
            return path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".m3u8") ||
                path.endsWith(".mpd") || path.endsWith(".mov") || path.endsWith(".m4v") || path.endsWith(".mkv")
        }

        fun isStream(url: String): Boolean {
            if (!url.startsWith("http://") && !url.startsWith("https://")) return false
            val path = Uri.parse(url).path?.lowercase() ?: return false
            return path.endsWith(".m3u8") || path.endsWith(".mpd")
        }

        fun isSearchImageRequest(url: String, accept: String): Boolean {
            if (!url.startsWith("http://") && !url.startsWith("https://")) return false
            if (accept.contains("image/", ignoreCase = true)) return true
            val lower = url.lowercase()
            if (lower.contains("encrypted-tbn") || lower.contains(".mm.bing.net/th") || lower.contains("external-content.duckduckgo.com")) {
                return true
            }
            val path = Uri.parse(url).path?.lowercase() ?: return false
            return path.endsWith(".jpg") || path.endsWith(".jpeg") || path.endsWith(".png") || path.endsWith(".webp") || path.endsWith(".gif")
        }

        fun agent(default: String, desktop: Boolean): String {
            val mobile = default.replace("; wv)", ")").replace(Regex(" Version/\\d+(\\.\\d+)*"), "")
            if (!desktop) return mobile
            val chrome = Regex("Chrome/[\\d.]+").find(mobile)?.value ?: "Chrome/130.0.0.0"
            return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) $chrome Safari/537.36"
        }

        fun fileName(url: String, disposition: String?, mime: String?): String {
            return IntentCaptureParser.resolveSmartFileName(
                url = url,
                contentDisposition = disposition,
                mimeType = mime,
                candidateTitle = null,
                streamKind = com.misterdownloadmanager.android.data.StreamKind.DIRECT,
            )
        }

        val COSMETIC_JS = """
            (function(){
              if (window.__mdmShield || !window.MdmShield) return; window.__mdmShield = 1;
              var r; try { r = JSON.parse(MdmShield.cosmetic(location.href)); } catch (e) { return; }
              function add(css) { if (!css) return; var s = document.createElement('style'); s.textContent = css;
                (document.head || document.documentElement).appendChild(s); }
              add(r.css);
              if (!r.generic) return;
              var seenC = {}, seenI = {}, ex = (r.exceptions || []).join('\n'), t = null, scans = 0, maxScans = 12, mo = null;
              function scan() {
                t = null;
                if (scans >= maxScans) { if (mo) mo.disconnect(); return; }
                scans++;
                var c = [], i = [], all = document.querySelectorAll('[class],[id]');
                for (var k = 0; k < all.length; k++) { var e = all[k];
                  if (e.id && !seenI[e.id]) { seenI[e.id] = 1; i.push(e.id); }
                  var cl = e.classList; if (cl) for (var j = 0; j < cl.length; j++) { var n = cl[j]; if (!seenC[n]) { seenC[n] = 1; c.push(n); } } }
                if (c.length || i.length) add(MdmShield.hidden(c.join('\n'), i.join('\n'), ex));
                if (scans >= maxScans && mo) mo.disconnect();
              }
              function runIdle() { if (window.requestIdleCallback) requestIdleCallback(scan, { timeout: 1000 }); else scan(); }
              function later() { if (!t && scans < maxScans) t = setTimeout(runIdle, 800); }
              function go() { scan(); mo = new MutationObserver(later); mo.observe(document.documentElement,
                { childList: true, subtree: true }); }
              if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', go); else go();
            })();
        """.trimIndent()

        val PLAYER_JS = """
            (function(){ if (!window.MdmShield) return;
              function look() {
                var vs = document.querySelectorAll('video'); if (!vs.length) return;
                var a = [];
                vs.forEach(function(v){ a.push(v.currentSrc || '', v.src || '');
                  v.querySelectorAll('source').forEach(function(x){ a.push(x.src || ''); }); });
                MdmShield.player(a.join(' '));
              }
              look(); setTimeout(look, 2000); })();
        """.trimIndent()
    }
}
