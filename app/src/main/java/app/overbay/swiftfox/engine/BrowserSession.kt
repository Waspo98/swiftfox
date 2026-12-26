package app.overbay.swiftfox.engine

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.MutableContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.print.PrintDocumentAdapter
import android.util.Log
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.JavaScriptExecutionException
import androidx.webkit.JavaScriptExecutionWorld
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.ScriptHandler
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebMessageCompat
import androidx.webkit.WebMessagePortCompat
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import androidx.webkit.WebViewOutcomeReceiver
import app.overbay.swiftfox.data.prefs.ExternalAppLinkPolicy
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.features.darkreader.DarkReaderInjector
import app.overbay.swiftfox.features.darkreader.ResolvedWebDarkState
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

data class ContextMenuHit(
    val type: Int,
    val url: String,
    val imageUrl: String? = null
)

data class BridgeTokenSet(
    val mediaToken: String,
    val zapperToken: String,
    val darkReaderToken: String,
    val cosmeticToken: String,
    val gmToken: String,
    val readerToken: String,
    val pwaToken: String
) {
    val darkReaderKey: String = "__sfDr_${darkReaderToken.take(12)}"
    val gmKey: String = "__sfGm_${gmToken.take(12)}"
    val zapperKey: String = "__sfZap_${zapperToken.take(12)}"
    val readerKey: String = "__sfRd_${readerToken.take(12)}"
    val cosmeticKey: String = "__sfCosm_${cosmeticToken.take(12)}"

    companion object {
        fun generate(): BridgeTokenSet = BridgeTokenSet(
            mediaToken = BrowserSession.generateHexToken(),
            zapperToken = BrowserSession.generateHexToken(),
            darkReaderToken = BrowserSession.generateHexToken(),
            cosmeticToken = BrowserSession.generateHexToken(),
            gmToken = BrowserSession.generateHexToken(),
            readerToken = BrowserSession.generateHexToken(),
            pwaToken = BrowserSession.generateHexToken()
        )
    }
}

interface SessionHostCallbacks : WebNavigationCallbacks, WebChromeCallbacks {
    fun onDownloadRequested(
        tabId: String,
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mimeType: String?,
        profileName: String,
        isPrivate: Boolean
    )
    fun onBlobDownloadReady(
        tabId: String,
        fileName: String,
        mimeType: String,
        base64Data: String,
        sourceUrl: String,
        isPrivate: Boolean
    )
    fun onBlobFileReady(
        tabId: String,
        fileName: String,
        mimeType: String,
        tempFile: File,
        sourceUrl: String,
        isPrivate: Boolean
    ) {}
    fun onBlobDownloadFailed(tabId: String, message: String)
    fun onMediaPlaybackStateChanged(tabId: String, isPlaying: Boolean, hasVideo: Boolean, title: String)
    fun onFindMatchesUpdated(tabId: String, activeMatchOrdinal: Int, numberOfMatches: Int)
    fun onContextMenuLongPress(tabId: String, hit: ContextMenuHit)

    // Milestone 2 JS Bridges
    fun onZapperSelectionChanged(tabId: String, json: String)
    fun onZapperTemporaryZap(tabId: String, json: String)
    fun onZapperUndoTemporaryZap(tabId: String, json: String)
    fun onZapperPermanentRule(tabId: String, json: String)
    fun onDarkReaderStatus(tabId: String, json: String)
    fun onCosmeticDomTokens(tabId: String, pageUrl: String, classesJson: String, idsJson: String)
    fun onUserscriptSetValue(tabId: String, pageUrl: String, scriptId: String, key: String, valueJson: String)
    fun onUserscriptDeleteValue(tabId: String, pageUrl: String, scriptId: String, key: String)
    fun onUserscriptXmlHttpRequest(
        tabId: String,
        pageUrl: String,
        scriptId: String,
        reqId: String,
        requestJson: String,
        isProactiveRuntime: Boolean = false
    )
    fun onUserscriptAbortXmlHttpRequest(tabId: String, reqId: String)
    fun onPwaChannelMessage(tabId: String, pageUrl: String, event: String, json: String) {}
    override fun onSslErrorPrompt(prompt: SslErrorPrompt) {
        prompt.handler.cancel()
    }
    override fun onHttpAuthPrompt(prompt: HttpAuthPrompt) {
        prompt.handler.cancel()
    }
    override fun onClientCertRequest(request: android.webkit.ClientCertRequest) {
        request.ignore()
    }
    override fun onJsDialogPrompt(prompt: JsDialogPrompt) {
        prompt.dismissSilently()
    }
    fun onDomFaviconsDiscovered(tabId: String, pageUrl: String, iconUrls: List<String>) {}
}

class BrowserSession(
    val tabId: String,
    val isPrivate: Boolean,
    val profileName: String,
    context: Context,
    hostCallbacks: SessionHostCallbacks,
    private val forceMobileViewport: Boolean = false
) {
    internal data class SiteOverrideSnapshot(
        val effectiveMode: SiteMode,
        val customUa: String?,
        val jsEnabled: Boolean,
        val cookiesEnabled: Boolean
    )

    private data class PendingBlobDownload(
        val blobUrl: String,
        val fileName: String,
        val mimeType: String,
        val expiresAtMs: Long,
        val sourceOrigin: String = ""
    )

    @Volatile
    private var currentCallbacks: SessionHostCallbacks = hostCallbacks

    private val callbackProxy: SessionHostCallbacks = object : SessionHostCallbacks {
        override fun getHttpsOnlyEnabled(): Boolean = currentCallbacks.getHttpsOnlyEnabled()
        override fun isHttpsBypassedForHost(tabId: String, host: String): Boolean =
            currentCallbacks.isHttpsBypassedForHost(tabId, host)
        override fun getExternalAppPolicy(tabId: String, host: String): ExternalAppLinkPolicy =
            currentCallbacks.getExternalAppPolicy(tabId, host)
        override fun isOpenedFromExternalApp(tabId: String): Boolean =
            currentCallbacks.isOpenedFromExternalApp(tabId)
        override fun shouldBlockNetworkRequest(
            tabId: String,
            requestUrl: String,
            pageUrl: String,
            headers: Map<String, String>
        ): Boolean = currentCallbacks.shouldBlockNetworkRequest(tabId, requestUrl, pageUrl, headers)
        override fun shouldBlockNetworkRequest(
            tabId: String,
            isPrivate: Boolean,
            requestUrl: String,
            pageUrl: String,
            cachedPageHost: String,
            headers: Map<String, String>
        ): Boolean = currentCallbacks.shouldBlockNetworkRequest(
            tabId,
            isPrivate,
            requestUrl,
            pageUrl,
            cachedPageHost,
            headers
        )
        override fun checkNetworkRequest(
            tabId: String,
            isPrivate: Boolean,
            requestUrl: String,
            pageUrl: String,
            cachedPageHost: String,
            headers: Map<String, String>
        ) = currentCallbacks.checkNetworkRequest(
            tabId,
            isPrivate,
            requestUrl,
            pageUrl,
            cachedPageHost,
            headers
        )
        override fun shouldOverrideMainFrameNavigation(
            tabId: String,
            url: String,
            isRedirect: Boolean,
            hasGesture: Boolean
        ): Boolean = currentCallbacks.shouldOverrideMainFrameNavigation(tabId, url, isRedirect, hasGesture)
        override fun onPageStarted(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean) {
            abortAllActiveBlobStreams(reason = null)
            mainFrameIsolatedReplyProxy = null
            activeZapperInIsolatedWorld = null
            if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                committedOverrideSnapshot = currentOverrideSnapshot()
            }
            currentCallbacks.onPageStarted(tabId, url, canGoBack, canGoForward)
        }
        override fun onInjectOnPageStarted(tabId: String, url: String) =
            currentCallbacks.onInjectOnPageStarted(tabId, url)
        override fun onPageFinished(
            tabId: String,
            url: String,
            title: String,
            canGoBack: Boolean,
            canGoForward: Boolean
        ) = currentCallbacks.onPageFinished(tabId, url, title, canGoBack, canGoForward)
        override fun onInjectOnPageFinished(tabId: String, url: String) =
            currentCallbacks.onInjectOnPageFinished(tabId, url)
        override fun onVisitedHistoryUpdated(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean) =
            currentCallbacks.onVisitedHistoryUpdated(tabId, url, canGoBack, canGoForward)
        override fun onExternalAppPrompt(prompt: ExternalAppPrompt) =
            currentCallbacks.onExternalAppPrompt(prompt)
        override fun onLaunchExternalIntent(intent: android.content.Intent): Boolean =
            currentCallbacks.onLaunchExternalIntent(intent)
        override fun onHttpsOnlyFailure(prompt: HttpsUpgradeErrorPrompt) =
            currentCallbacks.onHttpsOnlyFailure(prompt)
        override fun onMainFrameLoadError(tabId: String, url: String, errorCode: Int, description: String) =
            currentCallbacks.onMainFrameLoadError(tabId, url, errorCode, description)
        override fun onRenderProcessGone(tabId: String, didCrash: Boolean) {
            abortAllActiveBlobStreams(reason = null)
            mainFrameIsolatedReplyProxy = null
            activeZapperInIsolatedWorld = null
            currentCallbacks.onRenderProcessGone(tabId, didCrash)
        }
        override fun onProgressChanged(tabId: String, progress: Int) =
            currentCallbacks.onProgressChanged(tabId, progress)
        override fun onTitleChanged(tabId: String, title: String) =
            currentCallbacks.onTitleChanged(tabId, title)
        override fun onFaviconReceived(tabId: String, url: String?, icon: Bitmap) =
            currentCallbacks.onFaviconReceived(tabId, url, icon)
        override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) =
            currentCallbacks.onShowCustomView(view, callback)
        override fun onHideCustomView() = currentCallbacks.onHideCustomView()
        override fun onShowFileChooser(
            filePathCallback: ValueCallback<Array<android.net.Uri>>,
            chooserIntent: android.content.Intent
        ): Boolean = currentCallbacks.onShowFileChooser(filePathCallback, chooserIntent)
        override fun onPermissionRequested(tabId: String, prompt: SitePermissionPrompt) =
            currentCallbacks.onPermissionRequested(tabId, prompt)
        override fun onPermissionRequestCanceled(
            tabId: String,
            webRequest: PermissionRequest?,
            isGeolocation: Boolean
        ) = currentCallbacks.onPermissionRequestCanceled(tabId, webRequest, isGeolocation)
        override fun onOpenNewWindow(parentTabId: String, resultMsg: android.os.Message?): Boolean =
            currentCallbacks.onOpenNewWindow(parentTabId, resultMsg)
        override fun onCloseWindow(tabId: String) = currentCallbacks.onCloseWindow(tabId)
        override fun onDownloadRequested(
            tabId: String,
            url: String,
            userAgent: String,
            contentDisposition: String?,
            mimeType: String?,
            profileName: String,
            isPrivate: Boolean
        ) = currentCallbacks.onDownloadRequested(
            tabId,
            url,
            userAgent,
            contentDisposition,
            mimeType,
            profileName,
            isPrivate
        )
        override fun onBlobDownloadReady(
            tabId: String,
            fileName: String,
            mimeType: String,
            base64Data: String,
            sourceUrl: String,
            isPrivate: Boolean
        ) = currentCallbacks.onBlobDownloadReady(tabId, fileName, mimeType, base64Data, sourceUrl, isPrivate)
        override fun onBlobFileReady(
            tabId: String,
            fileName: String,
            mimeType: String,
            tempFile: File,
            sourceUrl: String,
            isPrivate: Boolean
        ) = currentCallbacks.onBlobFileReady(tabId, fileName, mimeType, tempFile, sourceUrl, isPrivate)
        override fun onBlobDownloadFailed(tabId: String, message: String) =
            currentCallbacks.onBlobDownloadFailed(tabId, message)
        override fun onMediaPlaybackStateChanged(tabId: String, isPlaying: Boolean, hasVideo: Boolean, title: String) =
            currentCallbacks.onMediaPlaybackStateChanged(tabId, isPlaying, hasVideo, title)
        override fun onFindMatchesUpdated(tabId: String, activeMatchOrdinal: Int, numberOfMatches: Int) =
            currentCallbacks.onFindMatchesUpdated(tabId, activeMatchOrdinal, numberOfMatches)
        override fun onContextMenuLongPress(tabId: String, hit: ContextMenuHit) =
            currentCallbacks.onContextMenuLongPress(tabId, hit)
        override fun onZapperSelectionChanged(tabId: String, json: String) =
            currentCallbacks.onZapperSelectionChanged(tabId, json)
        override fun onZapperTemporaryZap(tabId: String, json: String) =
            currentCallbacks.onZapperTemporaryZap(tabId, json)
        override fun onZapperUndoTemporaryZap(tabId: String, json: String) =
            currentCallbacks.onZapperUndoTemporaryZap(tabId, json)
        override fun onZapperPermanentRule(tabId: String, json: String) =
            currentCallbacks.onZapperPermanentRule(tabId, json)
        override fun onDarkReaderStatus(tabId: String, json: String) =
            currentCallbacks.onDarkReaderStatus(tabId, json)
        override fun onCosmeticDomTokens(tabId: String, pageUrl: String, classesJson: String, idsJson: String) =
            currentCallbacks.onCosmeticDomTokens(tabId, pageUrl, classesJson, idsJson)
        override fun onUserscriptSetValue(
            tabId: String,
            pageUrl: String,
            scriptId: String,
            key: String,
            valueJson: String
        ) = currentCallbacks.onUserscriptSetValue(tabId, pageUrl, scriptId, key, valueJson)
        override fun onUserscriptDeleteValue(tabId: String, pageUrl: String, scriptId: String, key: String) =
            currentCallbacks.onUserscriptDeleteValue(tabId, pageUrl, scriptId, key)
        override fun onUserscriptXmlHttpRequest(
            tabId: String,
            pageUrl: String,
            scriptId: String,
            reqId: String,
            requestJson: String,
            isProactiveRuntime: Boolean
        ) = currentCallbacks.onUserscriptXmlHttpRequest(
            tabId,
            pageUrl,
            scriptId,
            reqId,
            requestJson,
            isProactiveRuntime
        )
        override fun onUserscriptAbortXmlHttpRequest(tabId: String, reqId: String) =
            currentCallbacks.onUserscriptAbortXmlHttpRequest(tabId, reqId)
        override fun onPwaChannelMessage(tabId: String, pageUrl: String, event: String, json: String) =
            currentCallbacks.onPwaChannelMessage(tabId, pageUrl, event, json)
        override fun onSslErrorPrompt(prompt: SslErrorPrompt) =
            currentCallbacks.onSslErrorPrompt(prompt)
        override fun onHttpAuthPrompt(prompt: HttpAuthPrompt) =
            currentCallbacks.onHttpAuthPrompt(prompt)
        override fun onClientCertRequest(request: android.webkit.ClientCertRequest) =
            currentCallbacks.onClientCertRequest(request)
        override fun onJsDialogPrompt(prompt: JsDialogPrompt) =
            currentCallbacks.onJsDialogPrompt(prompt)
        override fun onDomFaviconsDiscovered(tabId: String, pageUrl: String, iconUrls: List<String>) =
            currentCallbacks.onDomFaviconsDiscovered(tabId, pageUrl, iconUrls)
    }

    private val mutableContext = MutableContextWrapper(context)
    val webView: SwiftfoxWebView = SwiftfoxWebView(mutableContext)

    @Volatile
    var tokens: BridgeTokenSet = BridgeTokenSet.generate()
        private set

    val proactiveGmToken: String = generateHexToken()
    val proactiveGmKey: String = "__sfGmPro_${proactiveGmToken.take(12)}"

    private val originTokensLock = Any()
    private val originTokens = LinkedHashMap<String, BridgeTokenSet>(8, 0.75f, true)

    @Volatile
    private var lastTokenOrigin: String = ""

    val webViewClient: SwiftfoxWebViewClient = SwiftfoxWebViewClient(
        tabId = tabId,
        callbacks = callbackProxy,
        mediaTokenProvider = { tokens.mediaToken },
        isPrivate = isPrivate
    )
    val chromeClient: SwiftfoxChromeClient = SwiftfoxChromeClient(tabId, callbackProxy)
    private val rawDefaultUserAgent: String
    private val defaultMobileUserAgent: String
    private val desktopUserAgent: String
    private val linuxDesktopUserAgent: String
    private val defaultUserAgentMetadata: UserAgentMetadata?
    private val documentStartHandlers = mutableListOf<ScriptHandler>()
    private val proactiveUserscriptHandlers = mutableListOf<ScriptHandler>()
    private val isolatedWorld: JavaScriptExecutionWorld? = IsolatedWorldBridge.createWorldOrNull(webView)
    private var mainFrameIsolatedReplyProxy: JavaScriptReplyProxy? = null
    @Volatile
    private var activeZapperInIsolatedWorld: Boolean? = null
    private var subframeDarkInjectorRef: DarkReaderInjector? = null
    private var touchScrollGateHandler: ScriptHandler? = null
    private var isolatedMediaHandler: ScriptHandler? = null
    private var domFaviconHandler: ScriptHandler? = null
    private var mobileViewportHandler: ScriptHandler? = null
    private var wideViewportHandler: ScriptHandler? = null
    private var prepaintDarkHandler: ScriptHandler? = null
    private var lastPrepaintDarkScript: String? = null
    private var subframeDarkRuntimeHandler: ScriptHandler? = null
    private var isSubframeDarkRuntimeRegistered: Boolean = false
    private val pendingBlobDownloads = ConcurrentHashMap<String, PendingBlobDownload>()
    private val activeBlobStreams = ConcurrentHashMap<String, ActiveBlobStream>()
    private val blobIoExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())

    private class ActiveBlobStream(
        val pending: PendingBlobDownload,
        val tempFile: File,
        val output: BufferedOutputStream,
        val nativePort: WebMessagePortCompat
    ) {
        @Volatile
        var mimeType: String = pending.mimeType
        @Volatile
        var bytesWritten: Long = 0L
        @Volatile
        var closed: Boolean = false
        @Volatile
        var idleTimeoutRunnable: Runnable? = null
    }

    @Volatile
    var isDestroyed: Boolean = false
        private set

    @Volatile
    var webDarkDirty: Boolean = false

    @Volatile
    var isBackgrounded: Boolean = false
        private set

    @Volatile
    var isPausedForBackground: Boolean = false
        private set

    private var lastSurfaceBgColor: Int? = null

    var currentSiteMode: SiteMode = SiteMode.MOBILE
        private set

    private var currentCustomUa: String? = null
    private var currentJsEnabled: Boolean = true
    private var currentCookiesEnabled: Boolean = true
    @Volatile
    private var committedOverrideSnapshot: SiteOverrideSnapshot? = null

    private fun currentOverrideSnapshot(): SiteOverrideSnapshot = SiteOverrideSnapshot(
        effectiveMode = if (currentCustomUa != null) SiteMode.MOBILE else currentSiteMode,
        customUa = currentCustomUa,
        jsEnabled = currentJsEnabled,
        cookiesEnabled = currentCookiesEnabled
    )

    val userAgentString: String
        get() = runCatching { webView.settings.userAgentString }.getOrDefault(defaultMobileUserAgent)

    init {
        configureProfile()
        rawDefaultUserAgent = runCatching { webView.settings.userAgentString }.getOrDefault("")
        defaultMobileUserAgent = sanitizeMobileUserAgent(rawDefaultUserAgent)
        desktopUserAgent = buildDesktopUserAgent(rawDefaultUserAgent)
        linuxDesktopUserAgent = buildLinuxDesktopUserAgent(rawDefaultUserAgent)
        defaultUserAgentMetadata = if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            runCatching { WebSettingsCompat.getUserAgentMetadata(webView.settings) }.getOrNull()
        } else {
            null
        }
        configureSettings()
        if (forceMobileViewport) {
            mobileViewportHandler = ScriptInjector.registerGlobalMobileViewportScript(webView, isolatedWorld)
        }
        configureClients()
    }

    fun rotateTokensForOrigin(origin: String): BridgeTokenSet {
        val normalized = origin.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty() || normalized == lastTokenOrigin) {
            return tokens
        }
        val resolved = synchronized(originTokensLock) {
            selectTokensForOrigin(normalized, originTokens, MAX_CACHED_ORIGINS_PER_TAB)
        }
        lastTokenOrigin = normalized
        tokens = resolved
        pendingBlobDownloads.clear()
        return resolved
    }

    fun rebindCallbacks(newCallbacks: SessionHostCallbacks) {
        if (!isDestroyed) {
            currentCallbacks = newCallbacks
        }
    }

    fun rebindContext(newContext: Context) {
        if (!isDestroyed) {
            mutableContext.baseContext = newContext
        }
    }

    private fun cookieManagerForProfile(): CookieManager {
        if (profileName != DEFAULT_PROFILE_NAME &&
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        ) {
            val profileCm = runCatching {
                ProfileStore.getInstance().getProfile(profileName)?.cookieManager
            }.getOrNull()
            if (profileCm != null) return profileCm
        }
        return CookieManager.getInstance()
    }

    private fun configureProfile() {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            runCatching {
                WebViewCompat.setProfile(webView, profileName)
                if (profileName != DEFAULT_PROFILE_NAME) {
                    (mutableContext.applicationContext as? app.overbay.swiftfox.SwiftfoxApp)
                        ?.serviceWorkerAdblockHelper
                        ?.installForProfile(profileName)
                }
            }.onFailure { err ->
                Log.w("BrowserSession", "Failed to bind WebView profile '$profileName': ${err.message}")
            }
        } else if (profileName != DEFAULT_PROFILE_NAME) {
            Log.w("BrowserSession", "WebView MULTI_PROFILE unsupported; cannot isolate '$profileName'")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureSettings() {
        webView.importantForAutofill = if (isPrivate) {
            View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        } else {
            View.IMPORTANT_FOR_AUTOFILL_YES
        }
        webView.isVerticalScrollBarEnabled = true
        webView.isHorizontalScrollBarEnabled = false
        webView.overScrollMode = View.OVER_SCROLL_ALWAYS

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            setSupportZoom(true)
            useWideViewPort = true
            loadWithOverviewMode = !forceMobileViewport
            mediaPlaybackRequiresUserGesture = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(true)
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            if (isPrivate) {
                cacheMode = WebSettings.LOAD_NO_CACHE
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_AUTHENTICATION)) {
            runCatching {
                WebSettingsCompat.setWebAuthenticationSupport(
                    webView.settings,
                    WebSettingsCompat.WEB_AUTHENTICATION_SUPPORT_FOR_BROWSER
                )
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.PAYMENT_REQUEST)) {
            runCatching {
                WebSettingsCompat.setPaymentRequestEnabled(webView.settings, true)
            }
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.BACK_FORWARD_CACHE)) {
            runCatching {
                WebSettingsCompat.setBackForwardCacheEnabled(webView.settings, true)
            }
        }
        applyUserAgentAndClientHints(mode = SiteMode.MOBILE, customUserAgent = null)

        // Dark Reader is the single web darkening engine; keep Chromium algorithmic darkening off
        // so Android WebView never double-darkens or overrides Appearance & Theme settings.
        disableAlgorithmicDarkening()

        runCatching {
            val cm = cookieManagerForProfile()
            // Do not blindly call cm.setAcceptCookie(true) here because CookieManager.setAcceptCookie
            // is profile-wide and background tab creation would override an active tab's site block.
            // Allow third-party cookies by default in normal tabs until applySiteOverrides() applies
            // the user's setting so OAuth popups (Sign in with Google / SSO) receive existing session
            // cookies cleanly, while keeping Private tabs strict by default.
            cm.setAcceptThirdPartyCookies(webView, !isPrivate)
        }
        setRendererPriority(important = true)
    }

    private fun configureClients() {
        webView.webViewClient = webViewClient
        webView.webChromeClient = chromeClient

        webView.setFindListener { activeMatchOrdinal, numberOfMatches, _ ->
            if (!isDestroyed) callbackProxy.onFindMatchesUpdated(tabId, activeMatchOrdinal, numberOfMatches)
        }

        webView.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            if (isDestroyed) return@setDownloadListener
            // A main-frame download response never commits onPageStarted; revert pending URL
            // so adblock subresource matching stays anchored to the currently displayed page.
            webViewClient.resetPendingMainFrameUrl()
            if (url.startsWith("blob:", ignoreCase = true)) {
                triggerBlobDownload(url, URLUtil.guessFileName(url, contentDisposition, mimeType), mimeType)
            } else if (url.startsWith("data:", ignoreCase = true)) {
                if (url.length > MAX_BLOB_BASE64_CHARS + 128) return@setDownloadListener
                val headerLimit = minOf(url.length, 256)
                val commaIdx = url.indexOf(',').let { if (it in 5 until headerLimit) it else headerLimit }
                val meta = if (commaIdx > 5) url.substring(5, commaIdx) else ""
                val guessedMime = meta.substringBefore(";").trim().ifBlank { "application/octet-stream" }
                val safeName = URLUtil.guessFileName("data:$meta,", contentDisposition, guessedMime)
                callbackProxy.onBlobDownloadReady(tabId, safeName, guessedMime, url, "data:$guessedMime", isPrivate)
            } else {
                callbackProxy.onDownloadRequested(
                    tabId = tabId,
                    url = url,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    mimeType = mimeType,
                    profileName = profileName,
                    isPrivate = isPrivate
                )
            }
        }

        webView.setOnLongClickListener {
            if (isDestroyed) return@setOnLongClickListener false
            val result = webView.hitTestResult
            val extra = result.extra
            when (result.type) {
                WebView.HitTestResult.SRC_ANCHOR_TYPE -> {
                    if (!extra.isNullOrBlank()) {
                        callbackProxy.onContextMenuLongPress(
                            tabId,
                            ContextMenuHit(type = result.type, url = extra, imageUrl = null)
                        )
                        return@setOnLongClickListener true
                    }
                }
                WebView.HitTestResult.IMAGE_TYPE -> {
                    if (!extra.isNullOrBlank()) {
                        callbackProxy.onContextMenuLongPress(
                            tabId,
                            ContextMenuHit(type = result.type, url = extra, imageUrl = extra)
                        )
                        return@setOnLongClickListener true
                    }
                }
                WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE -> {
                    // Request both the anchor href and image src asynchronously from Chromium
                    val handler = Handler(Looper.getMainLooper()) { msg ->
                        if (isDestroyed) return@Handler true
                        val anchorUrl = msg.data.getString("url")?.takeIf { it.isNotBlank() }
                        val srcUrl = msg.data.getString("src")?.takeIf { it.isNotBlank() } ?: extra
                        val resolvedUrl = anchorUrl ?: srcUrl
                        if (!resolvedUrl.isNullOrBlank()) {
                            callbackProxy.onContextMenuLongPress(
                                tabId,
                                ContextMenuHit(
                                    type = result.type,
                                    url = resolvedUrl,
                                    imageUrl = srcUrl
                                )
                            )
                        }
                        true
                    }
                    webView.requestFocusNodeHref(handler.obtainMessage())
                    return@setOnLongClickListener true
                }
            }
            false
        }

        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            runCatching {
                WebViewCompat.addWebMessageListener(
                    webView,
                    NATIVE_CHANNEL_NAME,
                    setOf("*")
                ) { _, message, sourceOrigin, isMainFrame, _ ->
                    if (isDestroyed || !isMainFrame) return@addWebMessageListener
                    val raw = message.data ?: return@addWebMessageListener
                    val originStr = sourceOrigin.toString()
                    if (raw.length > LARGE_BRIDGE_MESSAGE_CHARS) {
                        CompletableFuture.runAsync {
                            if (isDestroyed) return@runAsync
                            val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return@runAsync
                            mainHandler.post {
                                if (!isDestroyed) {
                                    handleNativeChannelMessage(parsed, originStr)
                                }
                            }
                        }
                    } else {
                        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@addWebMessageListener
                        handleNativeChannelMessage(obj, originStr)
                    }
                }
            }
            touchScrollGateHandler = ScriptInjector.registerGlobalTouchScrollGateScript(webView, isolatedWorld)
            if (isolatedWorld != null) {
                isolatedMediaHandler = IsolatedWorldBridge.addDocumentStartScript(
                    webView = webView,
                    script = IsolatedWorldBridge.buildIsolatedMediaObserverScript(),
                    allowedOrigins = setOf("*"),
                    world = isolatedWorld
                )
                domFaviconHandler = IsolatedWorldBridge.addDocumentStartScript(
                    webView = webView,
                    script = IsolatedWorldBridge.buildDomFaviconObserverScript(),
                    allowedOrigins = setOf("*"),
                    world = isolatedWorld
                )
                IsolatedWorldBridge.registerIsolatedMessageListener(webView, isolatedWorld) { raw, _, isMainFrame, replyProxy ->
                    if (isDestroyed) return@registerIsolatedMessageListener
                    val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return@registerIsolatedMessageListener
                    handleIsolatedChannelMessage(obj, isMainFrame, replyProxy)
                }
            }
        }
    }

    private fun handleIsolatedChannelMessage(
        obj: JSONObject,
        isMainFrame: Boolean,
        replyProxy: JavaScriptReplyProxy
    ) {
        when (obj.optString("channel")) {
            "touchGateReady" -> if (isMainFrame) {
                mainFrameIsolatedReplyProxy = replyProxy
                webView.markDomTouchGateReady()
            }
            "touchGate" -> if (isMainFrame) {
                mainFrameIsolatedReplyProxy = replyProxy
                webView.updateDomTouchGate(obj.optBoolean("blocked", false))
            }
            "mediaIso" -> if (isMainFrame) {
                mainFrameIsolatedReplyProxy = replyProxy
                val isPlaying = obj.optBoolean("isPlaying", false)
                val hasVideo = obj.optBoolean("hasVideo", false)
                val title = obj.optString("title", "")
                webView.isMediaCurrentlyPlaying = isPlaying
                if (isBackgrounded) {
                    val keepImportant = TabMemoryPolicy.shouldKeepRendererImportant(
                        isBackgrounded = true,
                        allowBackgroundPlayback = webView.allowBackgroundPlayback,
                        isMediaPlaying = isPlaying
                    )
                    setRendererPriority(important = keepImportant)
                    if (!keepImportant && !isPausedForBackground) {
                        isPausedForBackground = true
                        runCatching { webView.onPause() }
                    }
                }
                callbackProxy.onMediaPlaybackStateChanged(tabId, isPlaying, hasVideo, title)
            }
            "subframeDarkRequest" -> if (!isMainFrame && isSubframeDarkRuntimeRegistered) {
                val injector = subframeDarkInjectorRef ?: return
                val bundle = injector.buildSubframeRuntimeScript()
                if (bundle.isNotBlank()) {
                    runCatching {
                        replyProxy.executeJavaScript(bundle, NO_OP_JS_RECEIVER)
                    }
                }
            }
            "domFavicons" -> if (isMainFrame) {
                mainFrameIsolatedReplyProxy = replyProxy
                val pageUrl = obj.optString("pageUrl", "")
                val arr = obj.optJSONArray("urls") ?: return
                val urls = buildList(arr.length()) {
                    for (i in 0 until arr.length()) {
                        val u = arr.optString(i, "")
                        if (u.isNotBlank()) add(u)
                    }
                }
                if (pageUrl.isNotBlank() && urls.isNotEmpty()) {
                    callbackProxy.onDomFaviconsDiscovered(tabId, pageUrl, urls)
                }
            }
            "zapper" -> if (isMainFrame && activeZapperInIsolatedWorld == true) {
                val payload = obj.optString("json", "")
                when (obj.optString("event")) {
                    "onSelectionChanged" -> callbackProxy.onZapperSelectionChanged(tabId, payload)
                    "onTemporaryZap" -> callbackProxy.onZapperTemporaryZap(tabId, payload)
                    "onUndoTemporaryZap" -> callbackProxy.onZapperUndoTemporaryZap(tabId, payload)
                    "onPermanentRule" -> callbackProxy.onZapperPermanentRule(tabId, payload)
                }
            }
        }
    }

    private fun handleNativeChannelMessage(obj: JSONObject, sourceOriginRaw: String) {
        val channel = obj.optString("channel")
        when (channel) {
            "touchGateReady" -> {
                webView.markDomTouchGateReady()
                return
            }
            "touchGate" -> {
                webView.updateDomTouchGate(obj.optBoolean("blocked", false))
                return
            }
        }
        val token = obj.optString("token")
        val curTokens = tokens
        val committedUrl = webViewClient.committedMainFrameUrl
        val committedOrigin = ScriptInjector.extractOrigin(committedUrl)
        val msgOrigin = ScriptInjector.extractOrigin(sourceOriginRaw)

        when (channel) {
            "media" -> {
                if (token.isEmpty() || token != curTokens.mediaToken) return
                val isPlaying = obj.optBoolean("isPlaying", false)
                val hasVideo = obj.optBoolean("hasVideo", false)
                val title = obj.optString("title", "")
                webView.isMediaCurrentlyPlaying = isPlaying
                if (isBackgrounded) {
                    val keepImportant = TabMemoryPolicy.shouldKeepRendererImportant(
                        isBackgrounded = true,
                        allowBackgroundPlayback = webView.allowBackgroundPlayback,
                        isMediaPlaying = isPlaying
                    )
                    setRendererPriority(important = keepImportant)
                    if (!keepImportant && !isPausedForBackground) {
                        isPausedForBackground = true
                        runCatching { webView.onPause() }
                    }
                }
                callbackProxy.onMediaPlaybackStateChanged(tabId, isPlaying, hasVideo, title)
            }

            "blob_port_ready" -> {
                pruneExpiredBlobDownloads()
                val nonce = obj.optString("nonce")
                val pending = if (nonce.isNotEmpty()) pendingBlobDownloads.remove(nonce) else null
                if (pending == null || System.currentTimeMillis() > pending.expiresAtMs) return
                val originToSend = msgOrigin ?: pending.sourceOrigin
                startBinaryBlobPortTransfer(nonce, pending.copy(sourceOrigin = originToSend))
            }

            "blob" -> {
                pruneExpiredBlobDownloads()
                val nonce = obj.optString("nonce")
                val pending = if (nonce.isNotEmpty()) pendingBlobDownloads.remove(nonce) else null
                if (pending == null || System.currentTimeMillis() > pending.expiresAtMs) return
                val base64Data = obj.optString("base64Data", "")
                if (base64Data.isBlank() || base64Data.length > MAX_BLOB_BASE64_CHARS) {
                    callbackProxy.onBlobDownloadFailed(tabId, "Blob download exceeds 25 MB limit")
                    return
                }
                val resolvedMime = obj.optString("mimeType", "").ifBlank { pending.mimeType }
                callbackProxy.onBlobDownloadReady(
                    tabId = tabId,
                    fileName = pending.fileName,
                    mimeType = resolvedMime,
                    base64Data = base64Data,
                    sourceUrl = pending.blobUrl,
                    isPrivate = isPrivate
                )
            }

            "blob_error" -> {
                pruneExpiredBlobDownloads()
                val nonce = obj.optString("nonce")
                val pending = if (nonce.isNotEmpty()) pendingBlobDownloads.remove(nonce) else null
                if (pending != null) {
                    val msg = obj.optString("message", "").ifBlank { "Download failed" }
                    callbackProxy.onBlobDownloadFailed(tabId, msg)
                }
            }

            "zapper" -> {
                // Accept main-world zapper messages only when zapper explicitly fell back to page world.
                if (activeZapperInIsolatedWorld != false) return
                if (token.isEmpty() || token != curTokens.zapperToken) return
                val payload = obj.optString("json", "")
                when (obj.optString("event")) {
                    "onSelectionChanged" -> callbackProxy.onZapperSelectionChanged(tabId, payload)
                    "onTemporaryZap" -> callbackProxy.onZapperTemporaryZap(tabId, payload)
                    "onUndoTemporaryZap" -> callbackProxy.onZapperUndoTemporaryZap(tabId, payload)
                    "onPermanentRule" -> callbackProxy.onZapperPermanentRule(tabId, payload)
                }
            }

            "darkReader" -> {
                if (token.isEmpty() || token != curTokens.darkReaderToken) return
                callbackProxy.onDarkReaderStatus(tabId, obj.optString("json", ""))
            }

            "cosmetic" -> {
                if (token.isEmpty() || token != curTokens.cosmeticToken) return
                if (committedOrigin == null || msgOrigin != committedOrigin) return
                callbackProxy.onCosmeticDomTokens(
                    tabId = tabId,
                    pageUrl = committedUrl,
                    classesJson = obj.optString("classesJson", "[]"),
                    idsJson = obj.optString("idsJson", "[]")
                )
            }

            "gm" -> {
                val isProactiveRuntime = token.isNotEmpty() && token == proactiveGmToken && token != curTokens.gmToken
                if (token.isEmpty() || (token != curTokens.gmToken && !isProactiveRuntime)) return
                val effectivePageUrl = resolveGmMessagePageUrl(
                    sourceOriginRaw = sourceOriginRaw,
                    reportedPageUrl = obj.optString("pageUrl", ""),
                    committedUrl = committedUrl,
                    lastRequestedUrl = webViewClient.lastRequestedMainFrameUrl,
                    liveWebViewUrl = webView.url.orEmpty(),
                    isProactiveRuntime = isProactiveRuntime
                ) ?: return
                when (obj.optString("action")) {
                    "setValue" -> callbackProxy.onUserscriptSetValue(
                        tabId = tabId,
                        pageUrl = effectivePageUrl,
                        scriptId = obj.optString("scriptId", ""),
                        key = obj.optString("key", ""),
                        valueJson = obj.optString("valueJson", "")
                    )
                    "deleteValue" -> callbackProxy.onUserscriptDeleteValue(
                        tabId = tabId,
                        pageUrl = effectivePageUrl,
                        scriptId = obj.optString("scriptId", ""),
                        key = obj.optString("key", "")
                    )
                    "xhr" -> callbackProxy.onUserscriptXmlHttpRequest(
                        tabId = tabId,
                        pageUrl = effectivePageUrl,
                        scriptId = obj.optString("scriptId", ""),
                        reqId = obj.optString("reqId", ""),
                        requestJson = obj.optString("requestJson", ""),
                        isProactiveRuntime = isProactiveRuntime
                    )
                    "abortXhr" -> callbackProxy.onUserscriptAbortXmlHttpRequest(
                        tabId = tabId,
                        reqId = obj.optString("reqId", "")
                    )
                }
            }

            "pwa" -> {
                if (token.isEmpty() || token != curTokens.pwaToken) return
                if (committedOrigin == null || msgOrigin != committedOrigin) return
                val event = obj.optString("event", "")
                if (event.isNotEmpty()) {
                    callbackProxy.onPwaChannelMessage(tabId, committedUrl, event, obj.toString())
                }
            }
        }
    }

    private fun pruneExpiredBlobDownloads() {
        val now = System.currentTimeMillis()
        pendingBlobDownloads.entries.removeIf { it.value.expiresAtMs < now }
        if (pendingBlobDownloads.size > 32) {
            pendingBlobDownloads.clear()
        }
    }

    private fun startBinaryBlobPortTransfer(nonce: String, pending: PendingBlobDownload) {
        if (isDestroyed) return
        if (activeBlobStreams.size >= MAX_CONCURRENT_BLOB_STREAMS) {
            callbackProxy.onBlobDownloadFailed(tabId, "Too many concurrent blob downloads")
            return
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.CREATE_WEB_MESSAGE_CHANNEL) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)
        ) {
            callbackProxy.onBlobDownloadFailed(tabId, "Binary blob channel unsupported")
            return
        }
        val tempFile = runCatching {
            File.createTempFile("sf_blob_${nonce.take(8)}_", ".tmp", mutableContext.applicationContext.cacheDir)
        }.getOrNull()
        if (tempFile == null) {
            callbackProxy.onBlobDownloadFailed(tabId, "Could not allocate temporary file")
            return
        }
        val output = runCatching {
            BufferedOutputStream(FileOutputStream(tempFile), 64 * 1024)
        }.getOrNull()
        if (output == null) {
            runCatching { tempFile.delete() }
            callbackProxy.onBlobDownloadFailed(tabId, "Could not open temporary file")
            return
        }
        val ports = runCatching { WebViewCompat.createWebMessageChannel(webView) }.getOrNull()
        if (ports == null || ports.size < 2) {
            runCatching { output.close() }
            runCatching { tempFile.delete() }
            callbackProxy.onBlobDownloadFailed(tabId, "Could not create blob message channel")
            return
        }
        val nativePort = ports[0]
        val jsPort = ports[1]
        val stream = ActiveBlobStream(
            pending = pending,
            tempFile = tempFile,
            output = output,
            nativePort = nativePort
        )
        val timeoutRunnable = Runnable {
            blobIoExecutor.execute {
                abortBlobStream(nonce, stream, "Blob download timed out")
            }
        }
        stream.idleTimeoutRunnable = timeoutRunnable
        activeBlobStreams[nonce] = stream
        mainHandler.postDelayed(timeoutRunnable, BLOB_STREAM_IDLE_TIMEOUT_MS)

        nativePort.setWebMessageCallback(object : WebMessagePortCompat.WebMessageCallbackCompat() {
            override fun onMessage(port: WebMessagePortCompat, message: WebMessageCompat?) {
                if (message == null || stream.closed || isDestroyed) return
                stream.idleTimeoutRunnable?.let { r ->
                    mainHandler.removeCallbacks(r)
                    mainHandler.postDelayed(r, BLOB_STREAM_IDLE_TIMEOUT_MS)
                }
                when (message.type) {
                    WebMessageCompat.TYPE_ARRAY_BUFFER -> {
                        val chunk = message.arrayBuffer
                        if (chunk.isEmpty()) return
                        blobIoExecutor.execute {
                            if (stream.closed) return@execute
                            val nextTotal = stream.bytesWritten + chunk.size
                            if (nextTotal > MAX_STREAMED_BLOB_BYTES) {
                                abortBlobStream(nonce, stream, "Blob download exceeds 512 MB limit")
                                return@execute
                            }
                            runCatching {
                                stream.output.write(chunk)
                                stream.bytesWritten = nextTotal
                            }.onFailure { err ->
                                abortBlobStream(nonce, stream, err.message ?: "Failed to write blob data")
                            }
                        }
                    }
                    WebMessageCompat.TYPE_STRING -> {
                        val text = message.data ?: return
                        when {
                            text.startsWith("meta:") -> {
                                val resolved = text.substring(5).trim()
                                if (resolved.isNotEmpty()) {
                                    stream.mimeType = resolved
                                }
                            }
                            text == "done" -> {
                                stream.idleTimeoutRunnable?.let(mainHandler::removeCallbacks)
                                stream.idleTimeoutRunnable = null
                                blobIoExecutor.execute {
                                    if (stream.closed) return@execute
                                    stream.closed = true
                                    activeBlobStreams.remove(nonce)
                                    val flushed = runCatching {
                                        stream.output.flush()
                                        stream.output.close()
                                    }.isSuccess
                                    mainHandler.post {
                                        runCatching { stream.nativePort.close() }
                                        if (flushed && !isDestroyed) {
                                            callbackProxy.onBlobFileReady(
                                                tabId = tabId,
                                                fileName = stream.pending.fileName,
                                                mimeType = stream.mimeType,
                                                tempFile = stream.tempFile,
                                                sourceUrl = stream.pending.blobUrl,
                                                isPrivate = isPrivate
                                            )
                                        } else {
                                            runCatching { stream.tempFile.delete() }
                                            if (!isDestroyed) {
                                                callbackProxy.onBlobDownloadFailed(tabId, "Failed to finalize blob download")
                                            }
                                        }
                                    }
                                }
                            }
                            text.startsWith("error:") -> {
                                val msg = text.substring(6).trim().ifBlank { "Download failed" }
                                blobIoExecutor.execute {
                                    abortBlobStream(nonce, stream, msg)
                                }
                            }
                        }
                    }
                }
            }
        })

        val targetOrigin = pending.sourceOrigin
            .takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
            ?: "*"
        runCatching {
            WebViewCompat.postWebMessage(
                webView,
                WebMessageCompat("swiftfox-blob:$nonce", arrayOf(jsPort)),
                Uri.parse(targetOrigin)
            )
        }.onFailure {
            blobIoExecutor.execute {
                abortBlobStream(nonce, stream, "Failed to transfer blob channel")
            }
        }
    }

    private fun abortBlobStream(nonce: String, stream: ActiveBlobStream, message: String?) {
        if (stream.closed) return
        stream.closed = true
        activeBlobStreams.remove(nonce)
        stream.idleTimeoutRunnable?.let(mainHandler::removeCallbacks)
        stream.idleTimeoutRunnable = null
        runCatching { stream.output.close() }
        runCatching { stream.tempFile.delete() }
        mainHandler.post {
            runCatching { stream.nativePort.close() }
            if (message != null && !isDestroyed) {
                callbackProxy.onBlobDownloadFailed(tabId, message)
            }
        }
    }

    private fun abortAllActiveBlobStreams(reason: String?) {
        pendingBlobDownloads.clear()
        val streamsToClose = activeBlobStreams.entries.toList()
        if (streamsToClose.isEmpty()) return
        activeBlobStreams.clear()
        streamsToClose.forEach { (_, stream) ->
            stream.closed = true
            stream.idleTimeoutRunnable?.let(mainHandler::removeCallbacks)
            stream.idleTimeoutRunnable = null
            runCatching { stream.nativePort.close() }
            runCatching {
                blobIoExecutor.execute {
                    runCatching { stream.output.close() }
                    runCatching { stream.tempFile.delete() }
                }
            }
            if (reason != null && !isDestroyed) {
                callbackProxy.onBlobDownloadFailed(tabId, reason)
            }
        }
    }

    fun triggerBlobDownload(blobUrl: String, fileName: String, mimeType: String?) {
        if (isDestroyed) return
        pruneExpiredBlobDownloads()
        val safeName = fileName.ifBlank { "download_${System.currentTimeMillis()}" }
        val safeMime = mimeType?.takeIf { it.isNotBlank() } ?: "application/octet-stream"
        val nonce = generateHexToken()
        pendingBlobDownloads[nonce] = PendingBlobDownload(
            blobUrl = blobUrl,
            fileName = safeName,
            mimeType = safeMime,
            expiresAtMs = System.currentTimeMillis() + BLOB_PENDING_TTL_MS
        )

        val quotedUrl = JSONObject.quote(blobUrl)
        val quotedNonce = JSONObject.quote(nonce)
        val quotedMime = JSONObject.quote(safeMime)
        val supportsBinaryChannel = WebViewFeature.isFeatureSupported(WebViewFeature.CREATE_WEB_MESSAGE_CHANNEL) &&
            WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_ARRAY_BUFFER)

        val js = if (supportsBinaryChannel) {
            """
            (function() {
              var ch = window.SwiftfoxNativeChannel;
              if (!ch || typeof ch.postMessage !== 'function') return;
              var expected = 'swiftfox-blob:' + $quotedNonce;
              var handled = false;
              function onPortMsg(e) {
                if (handled || !e || e.data !== expected || !e.ports || !e.ports[0]) return;
                handled = true;
                window.removeEventListener('message', onPortMsg, false);
                var port = e.ports[0];
                fetch($quotedUrl)
                  .then(function(r) {
                    if (!r.ok) throw new Error('HTTP ' + r.status);
                    return r.blob();
                  })
                  .then(function(blob) {
                    if (blob.size > $MAX_STREAMED_BLOB_BYTES) {
                      port.postMessage('error:Blob download exceeds 512 MB limit');
                      port.close();
                      return;
                    }
                    port.postMessage('meta:' + (blob.type || $quotedMime));
                    var chunkSize = 512 * 1024;
                    var offset = 0;
                    function nextChunk() {
                      if (offset >= blob.size) {
                        port.postMessage('done');
                        port.close();
                        return;
                      }
                      var end = Math.min(offset + chunkSize, blob.size);
                      blob.slice(offset, end).arrayBuffer().then(function(buf) {
                        offset = end;
                        port.postMessage(buf, [buf]);
                        nextChunk();
                      }).catch(function() {
                        port.postMessage('error:Failed to read blob chunk');
                        port.close();
                      });
                    }
                    nextChunk();
                  })
                  .catch(function() {
                    port.postMessage('error:Blob download failed');
                    port.close();
                  });
              }
              window.addEventListener('message', onPortMsg, false);
              ch.postMessage(JSON.stringify({
                channel: 'blob_port_ready',
                nonce: $quotedNonce
              }));
            })();
            """.trimIndent()
        } else {
            """
            (function() {
              var ch = window.SwiftfoxNativeChannel;
              if (!ch || typeof ch.postMessage !== 'function') return;
              fetch($quotedUrl)
                .then(function(r) {
                  if (!r.ok) throw new Error('HTTP ' + r.status);
                  return r.blob();
                })
                .then(function(blob) {
                  if (blob.size > $MAX_BLOB_BYTES) {
                    ch.postMessage(JSON.stringify({
                      channel: 'blob_error',
                      nonce: $quotedNonce,
                      message: 'Blob download exceeds 25 MB limit'
                    }));
                    return;
                  }
                  var reader = new FileReader();
                  reader.onloadend = function() {
                    ch.postMessage(JSON.stringify({
                      channel: 'blob',
                      nonce: $quotedNonce,
                      mimeType: blob.type || $quotedMime,
                      base64Data: typeof reader.result === 'string' ? reader.result : ''
                    }));
                  };
                  reader.onerror = function() {
                    ch.postMessage(JSON.stringify({
                      channel: 'blob_error',
                      nonce: $quotedNonce,
                      message: 'Failed to read blob data'
                    }));
                  };
                  reader.readAsDataURL(blob);
                })
                .catch(function() {
                  ch.postMessage(JSON.stringify({
                    channel: 'blob_error',
                    nonce: $quotedNonce,
                    message: 'Blob download failed'
                  }));
                });
            })();
            """.trimIndent()
        }
        webView.evaluateJavascript(js, null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun applySiteOverrides(
        mode: SiteMode,
        customUserAgent: String?,
        javascriptEnabled: Boolean,
        cookiesEnabled: Boolean,
        blockThirdParty: Boolean,
        reloadIfChanged: Boolean,
        applyProfileCookiePolicy: Boolean = true
    ): Boolean {
        if (isDestroyed) return false
        val effectiveMode = if (forceMobileViewport) SiteMode.MOBILE else mode
        val normalizedCustomUa = if (forceMobileViewport) {
            null
        } else {
            customUserAgent?.trim()?.takeIf { it.isNotEmpty() }
        }
        val prevSnapshot = currentOverrideSnapshot()

        currentSiteMode = effectiveMode
        currentCustomUa = normalizedCustomUa
        currentJsEnabled = javascriptEnabled
        currentCookiesEnabled = cookiesEnabled
        val nextSnapshot = currentOverrideSnapshot()

        webView.settings.apply {
            javaScriptEnabled = javascriptEnabled
            useWideViewPort = true
            loadWithOverviewMode = !forceMobileViewport
        }
        applyUserAgentAndClientHints(mode = effectiveMode, customUserAgent = normalizedCustomUa)
        val wantsWideViewport = !forceMobileViewport &&
            (effectiveMode == SiteMode.DESKTOP || normalizedCustomUa == LINUX_DESKTOP_UA_PRESET)
        if (wantsWideViewport && wideViewportHandler == null) {
            wideViewportHandler = ScriptInjector.registerGlobalWideViewportScript(webView, world = isolatedWorld)
        } else if (!wantsWideViewport && wideViewportHandler != null) {
            runCatching { wideViewportHandler?.remove() }
            wideViewportHandler = null
        }

        runCatching {
            val cm = cookieManagerForProfile()
            // CookieManager.setAcceptCookie is profile-wide; only the active tab should drive it
            if (applyProfileCookiePolicy) {
                cm.setAcceptCookie(cookiesEnabled)
            }
            cm.setAcceptThirdPartyCookies(webView, cookiesEnabled && !blockThirdParty)
        }

        val currentUrl = webView.url.orEmpty()
        val (shouldReload, nextCommitted) = shouldReloadForOverrideTransition(
            committedSnapshot = committedOverrideSnapshot,
            previousAppliedSnapshot = prevSnapshot,
            nextSnapshot = nextSnapshot,
            reloadIfChanged = reloadIfChanged,
            currentUrl = currentUrl
        )
        committedOverrideSnapshot = nextCommitted
        if (shouldReload) {
            webView.reload()
            return true
        }
        return false
    }

    private fun applyUserAgentAndClientHints(mode: SiteMode, customUserAgent: String?) {
        webView.settings.userAgentString = when {
            customUserAgent == LINUX_DESKTOP_UA_PRESET -> linuxDesktopUserAgent
            customUserAgent != null -> customUserAgent
            mode == SiteMode.DESKTOP -> desktopUserAgent
            else -> defaultMobileUserAgent
        }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) return
        val supportsFormFactors = WebViewFeature.isFeatureSupported(
            WebViewFeature.USER_AGENT_METADATA_FORM_FACTORS
        )
        val metadata = when {
            customUserAgent == LINUX_DESKTOP_UA_PRESET -> buildLinuxDesktopUserAgentMetadata(
                rawUa = rawDefaultUserAgent,
                baseMetadata = defaultUserAgentMetadata,
                includeDesktopFormFactor = supportsFormFactors
            )
            customUserAgent != null -> buildCustomUserAgentMetadata(
                customUa = customUserAgent,
                rawUa = rawDefaultUserAgent,
                baseMetadata = defaultUserAgentMetadata,
                includeFormFactors = supportsFormFactors
            )
            mode == SiteMode.DESKTOP -> buildDesktopUserAgentMetadata(
                rawUa = rawDefaultUserAgent,
                baseMetadata = defaultUserAgentMetadata,
                includeDesktopFormFactor = supportsFormFactors
            )
            else -> buildMobileUserAgentMetadata(
                rawUa = rawDefaultUserAgent,
                baseMetadata = defaultUserAgentMetadata
            )
        }
        if (metadata != null) {
            runCatching {
                WebSettingsCompat.setUserAgentMetadata(webView.settings, metadata)
            }
        }
    }

    @Volatile
    var isAudioMuted: Boolean = false
        private set

    fun setAudioMuted(muted: Boolean) {
        if (isDestroyed) return
        isAudioMuted = muted
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
            runCatching { WebViewCompat.setAudioMuted(webView, muted) }
        }
    }

    fun restoreProfileCookiesDefault() {
        if (isDestroyed) return
        runCatching {
            cookieManagerForProfile().setAcceptCookie(true)
        }
    }

    private fun disableAlgorithmicDarkening() {
        if (isDestroyed) return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            runCatching {
                WebSettingsCompat.setAlgorithmicDarkeningAllowed(webView.settings, false)
            }
        }
    }

    val surfaceBackgroundColor: Int
        get() = lastSurfaceBgColor ?: Color.WHITE

    fun applySurfaceBackground(isDarkSurface: Boolean, isAmoled: Boolean) {
        if (isDestroyed) return
        val bgColor = when {
            !isDarkSurface -> Color.WHITE
            isAmoled -> Color.BLACK
            else -> 0xFF181818.toInt()
        }
        if (lastSurfaceBgColor == bgColor) return
        lastSurfaceBgColor = bgColor
        runCatching { webView.setBackgroundColor(bgColor) }
    }

    fun setRendererPriority(important: Boolean) {
        if (isDestroyed) return
        runCatching {
            if (important) {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            } else {
                webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_BOUND, true)
            }
        }
    }

    fun pauseIfBackground() {
        if (isDestroyed) return
        isBackgrounded = true
        val keepImportant = TabMemoryPolicy.shouldKeepRendererImportant(
            isBackgrounded = true,
            allowBackgroundPlayback = webView.allowBackgroundPlayback,
            isMediaPlaying = webView.isMediaCurrentlyPlaying
        )
        if (keepImportant) {
            setRendererPriority(important = true)
            return
        }
        if (isPausedForBackground) return
        isPausedForBackground = true
        setRendererPriority(important = false)
        runCatching { webView.onPause() }
    }

    fun resumeIfActive() {
        if (isDestroyed) return
        isBackgrounded = false
        setRendererPriority(important = true)
        if (isPausedForBackground) {
            isPausedForBackground = false
            runCatching { webView.onResume() }
        }
    }

    fun applyWebDarkMode(state: ResolvedWebDarkState, darkReaderInjector: DarkReaderInjector) {
        if (isDestroyed) return
        webDarkDirty = false
        val curTokens = tokens
        if (state.enabled) {
            val currentUrl = webView.url.orEmpty()
            val originAtCall = ScriptInjector.extractOrigin(currentUrl)
            if (originAtCall != null) {
                // Attempt single-shot fast apply; only inject full runtime if missing on this window.
                val fastScript = darkReaderInjector.buildFastApplyScript(state, curTokens.darkReaderKey)
                evaluateJavascript(fastScript) { result ->
                    if (isDestroyed) return@evaluateJavascript
                    if (result?.trim() == "\"ok\"") return@evaluateJavascript
                    if (ScriptInjector.extractOrigin(webView.url.orEmpty()) != originAtCall) return@evaluateJavascript
                    val guarded = darkReaderInjector.buildApplyScript(
                        state = state,
                        bridgeToken = curTokens.darkReaderToken,
                        runtimeKey = curTokens.darkReaderKey,
                        expectedOrigin = originAtCall
                    )
                    if (guarded.isNotEmpty()) {
                        evaluateJavascript(guarded)
                    }
                }
            }
        } else {
            evaluateJavascript(darkReaderInjector.buildDisableScript(curTokens.darkReaderKey))
        }
    }

    fun flushCookies() {
        if (isDestroyed || isPrivate) return
        runCatching {
            cookieManagerForProfile().flush()
        }
    }

    fun applyBackgroundPlayback(enabled: Boolean) {
        webView.allowBackgroundPlayback = enabled
        if (isBackgrounded) {
            val keepImportant = TabMemoryPolicy.shouldKeepRendererImportant(
                isBackgrounded = true,
                allowBackgroundPlayback = enabled,
                isMediaPlaying = webView.isMediaCurrentlyPlaying
            )
            setRendererPriority(important = keepImportant)
            if (!keepImportant && !isPausedForBackground) {
                isPausedForBackground = true
                runCatching { webView.onPause() }
            }
        }
    }

    fun clearDocumentStartScripts() {
        documentStartHandlers.forEach { runCatching { it.remove() } }
        documentStartHandlers.clear()
    }

    fun updateGlobalPrepaintDarkScript(script: String) {
        if (isDestroyed) return
        if (lastPrepaintDarkScript == script) return
        lastPrepaintDarkScript = script
        prepaintDarkHandler = ScriptInjector.registerGlobalPrepaintDarkScript(
            webView = webView,
            previousHandler = prepaintDarkHandler,
            script = script,
            world = isolatedWorld
        )
    }

    fun clearGlobalPrepaintDarkScript() {
        lastPrepaintDarkScript = null
        runCatching { prepaintDarkHandler?.remove() }
        prepaintDarkHandler = null
    }

    fun updateSubframeDarkReaderRuntime(enabled: Boolean, darkReaderInjector: DarkReaderInjector) {
        if (isDestroyed) return
        subframeDarkInjectorRef = darkReaderInjector
        if (enabled == isSubframeDarkRuntimeRegistered) return
        if (enabled) {
            val script = if (isolatedWorld != null) {
                IsolatedWorldBridge.buildSubframeDarkStubScript()
            } else {
                darkReaderInjector.buildSubframeRuntimeScript()
            }
            if (script.isBlank()) return
            subframeDarkRuntimeHandler = ScriptInjector.registerGlobalPrepaintDarkScript(
                webView = webView,
                previousHandler = subframeDarkRuntimeHandler,
                script = script,
                world = isolatedWorld
            )
            isSubframeDarkRuntimeRegistered = subframeDarkRuntimeHandler != null
        } else {
            clearSubframeDarkReaderRuntime()
        }
    }

    fun clearSubframeDarkReaderRuntime() {
        isSubframeDarkRuntimeRegistered = false
        runCatching { subframeDarkRuntimeHandler?.remove() }
        subframeDarkRuntimeHandler = null
    }

    fun updateDocumentStartScripts(
        origin: String,
        cosmeticCss: String,
        cosmeticScriptletJs: String = "",
        zappedCss: String,
        gmShimInitJs: String,
        documentStartUserscriptSnippets: List<String>
    ) {
        if (isDestroyed) return
        val newHandlers = ScriptInjector.registerDocumentStartScripts(
            webView = webView,
            previousHandlers = documentStartHandlers,
            origin = origin,
            cosmeticCss = cosmeticCss,
            cosmeticScriptletJs = cosmeticScriptletJs,
            cosmeticKey = tokens.cosmeticKey,
            zappedCss = zappedCss,
            gmShimInitJs = gmShimInitJs,
            documentStartUserscriptSnippets = documentStartUserscriptSnippets
        )
        documentStartHandlers.clear()
        documentStartHandlers.addAll(newHandlers)
    }

    val hasProactiveDocumentStartUserscripts: Boolean
        get() = proactiveUserscriptHandlers.isNotEmpty()

    fun updateProactiveDocumentStartUserscripts(
        gmShimInitJs: String,
        documentStartSnippets: List<String>
    ) {
        if (isDestroyed) return
        val newHandlers = ScriptInjector.registerProactiveDocumentStartUserscripts(
            webView = webView,
            previousHandlers = proactiveUserscriptHandlers,
            gmShimInitJs = gmShimInitJs,
            documentStartSnippets = documentStartSnippets
        )
        proactiveUserscriptHandlers.clear()
        proactiveUserscriptHandlers.addAll(newHandlers)
    }

    fun evaluateJavascript(script: String, onResult: ((String?) -> Unit)? = null) {
        if (isDestroyed || script.isBlank()) return
        webView.evaluateJavascript(script) { result ->
            onResult?.invoke(result)
        }
    }

    fun evaluateInIsolatedWorldOrPage(
        script: String,
        isStart: Boolean = false,
        isStop: Boolean = false
    ) {
        if (isDestroyed || script.isBlank()) {
            if (isStop) activeZapperInIsolatedWorld = null
            return
        }
        val proxy = mainFrameIsolatedReplyProxy
        if (isStart) {
            val dispatchedIsolated = if (proxy != null && isolatedWorld != null) {
                runCatching {
                    proxy.executeJavaScript(script, NO_OP_JS_RECEIVER)
                    true
                }.getOrDefault(false)
            } else {
                false
            }
            if (dispatchedIsolated) {
                activeZapperInIsolatedWorld = true
            } else {
                activeZapperInIsolatedWorld = false
                webView.evaluateJavascript(script, null)
            }
            return
        }
        when (activeZapperInIsolatedWorld) {
            true -> {
                if (proxy != null && isolatedWorld != null) {
                    runCatching { proxy.executeJavaScript(script, NO_OP_JS_RECEIVER) }
                }
            }
            false -> webView.evaluateJavascript(script, null)
            null -> Unit
        }
        if (isStop) {
            activeZapperInIsolatedWorld = null
        }
    }

    fun loadUrl(url: String) {
        if (!isDestroyed) webView.loadUrl(url)
    }

    fun reload() {
        if (!isDestroyed) webView.reload()
    }

    fun stopLoading() {
        if (!isDestroyed) {
            webViewClient.resetPendingMainFrameUrl()
            webView.stopLoading()
        }
    }

    fun canGoBack(): Boolean = !isDestroyed && webView.canGoBack()
    fun canGoForward(): Boolean = !isDestroyed && webView.canGoForward()
    fun goBack() {
        if (!isDestroyed) webView.goBack()
    }

    fun goForward() {
        if (!isDestroyed) webView.goForward()
    }

    fun findAllAsync(query: String) {
        if (isDestroyed) return
        if (query.isBlank()) {
            webView.clearMatches()
        } else {
            webView.findAllAsync(query)
        }
    }

    fun findNext(forward: Boolean) {
        if (!isDestroyed) webView.findNext(forward)
    }

    fun clearFindMatches() {
        if (!isDestroyed) webView.clearMatches()
    }

    fun setMediaPaused(pause: Boolean) {
        if (isDestroyed) return
        if (!pause) {
            // Wake background-paused WebViews so Chromium executes e.play() and media timers run
            // without clearing isBackgrounded so subsequent notification pauses can sleep again.
            setRendererPriority(important = true)
            if (isPausedForBackground) {
                isPausedForBackground = false
                runCatching { webView.onResume() }
            }
        }
        val proxy = mainFrameIsolatedReplyProxy
        if (proxy != null && isolatedWorld != null) {
            val dispatched = runCatching {
                proxy.executeJavaScript("window.__sfControlMedia && window.__sfControlMedia($pause);", NO_OP_JS_RECEIVER)
                true
            }.getOrDefault(false)
            if (dispatched) return
        }
        val js = if (pause) {
            "document.querySelectorAll('audio,video').forEach(function(e){ try { e.pause(); } catch(err){} });"
        } else {
            "(function(){ var e = (window.__swiftfoxLastMedia && window.__swiftfoxLastMedia.isConnected) ? window.__swiftfoxLastMedia : document.querySelector('video,audio'); if(e){ var p = e.play(); if(p && p.catch) p.catch(function(){}); } })();"
        }
        webView.evaluateJavascript(js, null)
    }

    fun createPrintAdapter(title: String): PrintDocumentAdapter =
        webView.createPrintDocumentAdapter(title.ifBlank { "Swiftfox Page" })

    fun saveState(bundle: Bundle) {
        if (isDestroyed) return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAVE_STATE)) {
            runCatching {
                WebViewCompat.saveState(webView, bundle, MAX_SAVED_STATE_BYTES, true)
                return
            }
        }
        webView.saveState(bundle)
    }

    fun restoreState(bundle: Bundle): Boolean {
        if (isDestroyed) return false
        val restored = runCatching { webView.restoreState(bundle) }.getOrNull()
        val ok = restored != null && restored.size > 0
        val restoredUrl = webView.url.orEmpty()
        if (ok &&
            committedOverrideSnapshot == null &&
            (restoredUrl.startsWith("http://", ignoreCase = true) ||
                restoredUrl.startsWith("https://", ignoreCase = true))
        ) {
            committedOverrideSnapshot = currentOverrideSnapshot()
        }
        return ok
    }

    fun captureThumbnailAsync(
        targetWidth: Int = 360,
        targetHeight: Int = 480,
        onResult: (Bitmap?) -> Unit
    ) {
        if (isDestroyed || webView.width <= 0 || webView.height <= 0) {
            onResult(null)
            return
        }
        val window = (mutableContext.baseContext as? Activity)?.window
        if (window != null && webView.isAttachedToWindow && webView.windowVisibility == View.VISIBLE) {
            val scale = targetWidth.toFloat() / webView.width.toFloat()
            val scaledH = (webView.height * scale).toInt().coerceIn(180, targetHeight)
            val loc = IntArray(2)
            webView.getLocationInWindow(loc)
            val srcRect = Rect(loc[0], loc[1], loc[0] + webView.width, loc[1] + webView.height)
            if (srcRect.width() > 0 && srcRect.height() > 0) {
                val bitmap = runCatching {
                    Bitmap.createBitmap(targetWidth, scaledH, Bitmap.Config.RGB_565)
                }.getOrNull()
                if (bitmap != null) {
                    val requested = runCatching {
                        PixelCopy.request(
                            window,
                            srcRect,
                            bitmap,
                            { copyResult ->
                                if (copyResult == PixelCopy.SUCCESS && !isDestroyed) {
                                    onResult(bitmap)
                                } else {
                                    bitmap.recycle()
                                    onResult(captureThumbnail(targetWidth, targetHeight))
                                }
                            },
                            mainHandler
                        )
                        true
                    }.getOrDefault(false)
                    if (requested) return
                    bitmap.recycle()
                }
            }
        }
        onResult(captureThumbnail(targetWidth, targetHeight))
    }

    fun captureThumbnail(targetWidth: Int = 360, targetHeight: Int = 480): Bitmap? {
        if (isDestroyed || webView.width <= 0 || webView.height <= 0) return null
        return runCatching {
            val scale = targetWidth.toFloat() / webView.width.toFloat()
            val scaledH = (webView.height * scale).toInt().coerceIn(180, targetHeight)
            val bitmap = Bitmap.createBitmap(targetWidth, scaledH, Bitmap.Config.RGB_565)
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
            webView.draw(canvas)
            bitmap
        }.getOrNull()
    }

    fun destroy() {
        if (isDestroyed) return
        isDestroyed = true
        currentCallbacks = NoOpSessionHostCallbacks
        synchronized(originTokensLock) {
            originTokens.clear()
        }
        mutableContext.baseContext = mutableContext.baseContext.applicationContext
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.isMediaCurrentlyPlaying = false
        webView.onScrollMetricsChanged = null
        webView.onDomPullToRefreshBlocked = null
        runCatching { touchScrollGateHandler?.remove() }
        touchScrollGateHandler = null
        runCatching { isolatedMediaHandler?.remove() }
        isolatedMediaHandler = null
        runCatching { domFaviconHandler?.remove() }
        domFaviconHandler = null
        runCatching { mobileViewportHandler?.remove() }
        mobileViewportHandler = null
        runCatching { wideViewportHandler?.remove() }
        wideViewportHandler = null
        proactiveUserscriptHandlers.forEach { runCatching { it.remove() } }
        proactiveUserscriptHandlers.clear()
        mainFrameIsolatedReplyProxy = null
        activeZapperInIsolatedWorld = null
        subframeDarkInjectorRef = null
        IsolatedWorldBridge.removeIsolatedMessageListener(webView, isolatedWorld)
        webViewClient.cancelPendingPrompts()
        chromeClient.clearSuppressedJsDialogs()
        clearDocumentStartScripts()
        clearGlobalPrepaintDarkScript()
        clearSubframeDarkReaderRuntime()
        pendingBlobDownloads.clear()
        val streamsToClose = activeBlobStreams.entries.toList()
        activeBlobStreams.clear()
        streamsToClose.forEach { (_, stream) ->
            stream.closed = true
            stream.idleTimeoutRunnable?.let(mainHandler::removeCallbacks)
            stream.idleTimeoutRunnable = null
            runCatching { stream.nativePort.close() }
            blobIoExecutor.execute {
                runCatching { stream.output.close() }
                runCatching { stream.tempFile.delete() }
            }
        }
        blobIoExecutor.shutdown()
        // Detach all clients, listeners, and bridges BEFORE teardown
        // so hibernation/disposal never fires stale callbacks into BrowserViewModel.
        webView.setFindListener(null)
        webView.setDownloadListener(null)
        webView.setOnLongClickListener(null)
        webView.webViewClient = WebViewClient()
        webView.webChromeClient = null
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            runCatching {
                WebViewCompat.removeWebMessageListener(webView, NATIVE_CHANNEL_NAME)
            }
        }
        if (isPrivate) {
            runCatching {
                webView.clearCache(true)
                webView.clearHistory()
                webView.clearFormData()
            }
        }
        runCatching { webView.stopLoading() }
        runCatching { webView.onPause() }
        webView.removeAllViews()
        webView.destroy()
    }

    companion object {
        const val DEFAULT_PROFILE_NAME = Profile.DEFAULT_PROFILE_NAME
        const val PRIVATE_PROFILE_NAME = "swiftfox_private_session"
        const val LINUX_DESKTOP_UA_PRESET = "preset:linux_desktop"
        private const val NATIVE_CHANNEL_NAME = "SwiftfoxNativeChannel"
        private const val MAX_BLOB_BYTES = 25 * 1024 * 1024
        private const val MAX_STREAMED_BLOB_BYTES = 512L * 1024L * 1024L
        private const val MAX_CONCURRENT_BLOB_STREAMS = 4
        private const val BLOB_STREAM_IDLE_TIMEOUT_MS = 60_000L
        private const val MAX_BLOB_BASE64_CHARS = 36_000_000
        private const val LARGE_BRIDGE_MESSAGE_CHARS = 65_536
        private const val BLOB_PENDING_TTL_MS = 60_000L
        private const val MAX_CACHED_ORIGINS_PER_TAB = 16
        private const val MAX_SAVED_STATE_BYTES = 1024 * 1024
        private const val FALLBACK_DESKTOP_CHROME_MAJOR = "136"
        private val NO_OP_JS_RECEIVER = WebViewOutcomeReceiver<String, JavaScriptExecutionException> { }
        private val CHROME_VERSION_REGEX = Regex("""\bChrome/(\d+)((?:\.\d+)*)""")
        private val WEBVIEW_WV_TOKEN_REGEX = Regex(""";\s*wv\b""", RegexOption.IGNORE_CASE)
        private val WEBVIEW_VERSION_TOKEN_REGEX = Regex("""\bVersion/\d+(?:\.\d+)*\s+""", RegexOption.IGNORE_CASE)
        private val MOBILE_UA_TOKEN_REGEX = Regex("""\bMobile\b""", RegexOption.IGNORE_CASE)
        private val MOBILE_STANDALONE_TOKEN_REGEX = Regex("""\s*\bMobile\b""", RegexOption.IGNORE_CASE)
        private val secureRandom = SecureRandom()
        private val HEX_CHARS = charArrayOf(
            '0', '1', '2', '3', '4', '5', '6', '7',
            '8', '9', 'a', 'b', 'c', 'd', 'e', 'f'
        )

        internal fun extractChromiumVersion(rawUa: String): Pair<String, String>? {
            val match = CHROME_VERSION_REGEX.find(rawUa) ?: return null
            val major = match.groupValues[1].takeIf { it.isNotBlank() } ?: return null
            val suffix = match.groupValues[2]
            val full = if (suffix.isNotEmpty()) "$major$suffix" else "$major.0.0.0"
            return major to full
        }

        /**
         * Validates a main-frame `gm` channel message origin and resolves the authoritative page URL.
         * Proactive `@run-at document-start` scripts execute at document commit before
         * `WebViewClient.onPageStarted` updates `committedMainFrameUrl`, so they may match
         * `lastRequestedMainFrameUrl` or `webView.url` in addition to `committedUrl`.
         */
        internal fun resolveGmMessagePageUrl(
            sourceOriginRaw: String,
            reportedPageUrl: String,
            committedUrl: String,
            lastRequestedUrl: String,
            liveWebViewUrl: String,
            isProactiveRuntime: Boolean
        ): String? {
            val msgOrigin = ScriptInjector.extractOrigin(sourceOriginRaw) ?: return null
            val committedOrigin = ScriptInjector.extractOrigin(committedUrl)
            val originAllowed = when {
                committedOrigin != null && msgOrigin == committedOrigin -> true
                isProactiveRuntime -> {
                    val requestedOrigin = ScriptInjector.extractOrigin(lastRequestedUrl)
                    val liveOrigin = ScriptInjector.extractOrigin(liveWebViewUrl)
                    (requestedOrigin != null && msgOrigin == requestedOrigin) ||
                        (liveOrigin != null && msgOrigin == liveOrigin)
                }
                else -> false
            }
            if (!originAllowed) return null
            // Never trust JS-reported pageUrl for same-origin path authorization; prefer native URLs.
            if (ScriptInjector.extractOrigin(liveWebViewUrl) == msgOrigin && liveWebViewUrl.isNotBlank()) {
                return liveWebViewUrl
            }
            if (committedOrigin == msgOrigin && committedUrl.isNotBlank()) {
                return committedUrl
            }
            if (isProactiveRuntime &&
                ScriptInjector.extractOrigin(lastRequestedUrl) == msgOrigin &&
                lastRequestedUrl.isNotBlank()
            ) {
                return lastRequestedUrl
            }
            return null
        }

        /**
         * Builds an honest Android Tablet User-Agent for Desktop mode: strips `; wv`, `Version/4.0`,
         * and the `Mobile` token while preserving the real Android OS and Chromium version.
         */
        internal fun buildDesktopUserAgent(rawUa: String): String {
            if (rawUa.isBlank()) {
                return "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$FALLBACK_DESKTOP_CHROME_MAJOR.0.0.0 Safari/537.36"
            }
            return rawUa
                .replace(WEBVIEW_WV_TOKEN_REGEX, "")
                .replace(WEBVIEW_VERSION_TOKEN_REGEX, "")
                .replace(MOBILE_STANDALONE_TOKEN_REGEX, "")
                .replace(Regex("""\s{2,}"""), " ")
                .trim()
        }

        internal fun buildLinuxDesktopUserAgent(rawUa: String): String {
            val major = extractChromiumVersion(rawUa)?.first ?: FALLBACK_DESKTOP_CHROME_MAJOR
            return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
        }

        internal fun buildNormalizedBrandVersions(
            baseBrands: List<UserAgentMetadata.BrandVersion>,
            majorVersion: String,
            fullVersion: String
        ): List<UserAgentMetadata.BrandVersion> {
            val result = mutableListOf<UserAgentMetadata.BrandVersion>()
            var hasChromium = false
            var hasChrome = false
            var hasGrease = false

            for (bv in baseBrands) {
                val brand = bv.brand
                when {
                    brand.equals("Android WebView", ignoreCase = true) -> {
                        if (!hasChrome) {
                            result += UserAgentMetadata.BrandVersion.Builder()
                                .setBrand("Google Chrome")
                                .setMajorVersion(majorVersion)
                                .setFullVersion(fullVersion)
                                .build()
                            hasChrome = true
                        }
                    }
                    brand.equals("Google Chrome", ignoreCase = true) -> {
                        if (!hasChrome) {
                            result += UserAgentMetadata.BrandVersion.Builder()
                                .setBrand("Google Chrome")
                                .setMajorVersion(majorVersion)
                                .setFullVersion(fullVersion)
                                .build()
                            hasChrome = true
                        }
                    }
                    brand.equals("Chromium", ignoreCase = true) -> {
                        if (!hasChromium) {
                            result += UserAgentMetadata.BrandVersion.Builder()
                                .setBrand("Chromium")
                                .setMajorVersion(majorVersion)
                                .setFullVersion(fullVersion)
                                .build()
                            hasChromium = true
                        }
                    }
                    else -> {
                        hasGrease = true
                        result += bv
                    }
                }
            }
            if (!hasGrease) {
                result += UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Not_A Brand")
                    .setMajorVersion("24")
                    .setFullVersion("24.0.0.0")
                    .build()
            }
            if (!hasChromium) {
                result += UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Chromium")
                    .setMajorVersion(majorVersion)
                    .setFullVersion(fullVersion)
                    .build()
            }
            if (!hasChrome) {
                result += UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome")
                    .setMajorVersion(majorVersion)
                    .setFullVersion(fullVersion)
                    .build()
            }
            return result
        }

        internal fun buildDesktopUserAgentMetadata(
            rawUa: String,
            baseMetadata: UserAgentMetadata?,
            includeDesktopFormFactor: Boolean
        ): UserAgentMetadata {
            val (majorVer, fullVer) = resolveChromiumVersionPair(rawUa, baseMetadata)
            val builder = if (baseMetadata != null) {
                UserAgentMetadata.Builder(baseMetadata)
            } else {
                UserAgentMetadata.Builder()
            }
            builder
                .setBrandVersionList(
                    buildNormalizedBrandVersions(
                        baseBrands = baseMetadata?.brandVersionList.orEmpty(),
                        majorVersion = majorVer,
                        fullVersion = fullVer
                    )
                )
                .setFullVersion(fullVer)
                .setMobile(false)
            if (baseMetadata == null || baseMetadata.platform.isNullOrBlank()) {
                builder.setPlatform("Android")
            }
            if (includeDesktopFormFactor) {
                builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_TABLET))
            }
            return builder.build()
        }

        internal fun buildLinuxDesktopUserAgentMetadata(
            rawUa: String,
            baseMetadata: UserAgentMetadata?,
            includeDesktopFormFactor: Boolean
        ): UserAgentMetadata {
            val (majorVer, fullVer) = resolveChromiumVersionPair(rawUa, baseMetadata)
            val builder = if (baseMetadata != null) {
                UserAgentMetadata.Builder(baseMetadata)
            } else {
                UserAgentMetadata.Builder()
            }
            builder
                .setBrandVersionList(
                    buildNormalizedBrandVersions(
                        baseBrands = baseMetadata?.brandVersionList.orEmpty(),
                        majorVersion = majorVer,
                        fullVersion = fullVer
                    )
                )
                .setFullVersion(fullVer)
                .setPlatform("Linux")
                .setPlatformVersion("")
                .setArchitecture("x86")
                .setBitness(64)
                .setModel("")
                .setMobile(false)
                .setWow64(false)
            if (includeDesktopFormFactor) {
                builder.setFormFactors(listOf(UserAgentMetadata.FORM_FACTOR_DESKTOP))
            }
            return builder.build()
        }

        internal fun buildCustomUserAgentMetadata(
            customUa: String,
            rawUa: String,
            baseMetadata: UserAgentMetadata?,
            includeFormFactors: Boolean
        ): UserAgentMetadata {
            val (majorVer, fullVer) = resolveChromiumVersionPair(
                rawUa = if (extractChromiumVersion(customUa) != null) customUa else rawUa,
                baseMetadata = baseMetadata
            )
            val builder = if (baseMetadata != null) {
                UserAgentMetadata.Builder(baseMetadata)
            } else {
                UserAgentMetadata.Builder()
            }
            val lower = customUa.lowercase(Locale.ROOT)
            val inferredMobile = MOBILE_UA_TOKEN_REGEX.containsMatchIn(customUa) ||
                lower.contains("iphone") ||
                (lower.contains("android") && lower.contains("mobile"))
            val inferredPlatform = when {
                lower.contains("windows") -> "Windows"
                lower.contains("iphone") || lower.contains("ipad") -> "iOS"
                lower.contains("macintosh") || lower.contains("mac os x") -> "macOS"
                lower.contains("android") -> "Android"
                lower.contains("linux") || lower.contains("x11") -> "Linux"
                else -> baseMetadata?.platform?.takeIf { !it.isNullOrBlank() } ?: "Android"
            }
            builder
                .setBrandVersionList(
                    buildNormalizedBrandVersions(
                        baseBrands = baseMetadata?.brandVersionList.orEmpty(),
                        majorVersion = majorVer,
                        fullVersion = fullVer
                    )
                )
                .setFullVersion(fullVer)
                .setPlatform(inferredPlatform)
                .setMobile(inferredMobile)
            if (inferredPlatform != "Android") {
                builder.setModel("")
            }
            if (includeFormFactors) {
                builder.setFormFactors(
                    listOf(
                        if (inferredMobile) UserAgentMetadata.FORM_FACTOR_MOBILE
                        else UserAgentMetadata.FORM_FACTOR_DESKTOP
                    )
                )
            }
            return builder.build()
        }

        internal fun buildMobileUserAgentMetadata(
            rawUa: String,
            baseMetadata: UserAgentMetadata?
        ): UserAgentMetadata? {
            if (baseMetadata == null) return null
            val (majorVer, fullVer) = resolveChromiumVersionPair(rawUa, baseMetadata)
            return UserAgentMetadata.Builder(baseMetadata)
                .setBrandVersionList(
                    buildNormalizedBrandVersions(
                        baseBrands = baseMetadata.brandVersionList,
                        majorVersion = majorVer,
                        fullVersion = fullVer
                    )
                )
                .setFullVersion(fullVer)
                .setMobile(true)
                .build()
        }

        private fun resolveChromiumVersionPair(
            rawUa: String,
            baseMetadata: UserAgentMetadata?
        ): Pair<String, String> {
            val (uaMajor, uaFull) = extractChromiumVersion(rawUa)
                ?: (FALLBACK_DESKTOP_CHROME_MAJOR to "$FALLBACK_DESKTOP_CHROME_MAJOR.0.0.0")
            val fullVer = baseMetadata?.fullVersion?.takeIf { it.isNotBlank() } ?: uaFull
            val majorVer = fullVer.substringBefore('.').takeIf { it.isNotBlank() } ?: uaMajor
            return majorVer to fullVer
        }

        /**
         * Strips Android WebView's `; wv` and `Version/4.0` markers and preserves a standard
         * `Mobile` Chromium UA token so OAuth providers and responsive websites treat Swiftfox
         * as a mobile Chromium browser instead of an embedded WebView or desktop/tablet agent.
         */
        internal fun sanitizeMobileUserAgent(rawUa: String): String {
            if (rawUa.isBlank()) return rawUa
            val cleaned = rawUa
                .replace(WEBVIEW_WV_TOKEN_REGEX, "")
                .replace(WEBVIEW_VERSION_TOKEN_REGEX, "")
                .replace("  ", " ")
                .trim()
            if (cleaned.contains("Android", ignoreCase = true) && !MOBILE_UA_TOKEN_REGEX.containsMatchIn(cleaned)) {
                return if (cleaned.contains("Safari/")) {
                    cleaned.replaceFirst("Safari/", "Mobile Safari/")
                } else {
                    "$cleaned Mobile"
                }
            }
            return cleaned
        }

        internal fun generateHexToken(): String {
            val bytes = ByteArray(16)
            secureRandom.nextBytes(bytes)
            val chars = CharArray(32)
            for (i in 0 until 16) {
                val b = bytes[i].toInt() and 0xFF
                chars[i * 2] = HEX_CHARS[b ushr 4]
                chars[i * 2 + 1] = HEX_CHARS[b and 0x0F]
            }
            return String(chars)
        }

        internal fun selectTokensForOrigin(
            normalizedOrigin: String,
            cache: LinkedHashMap<String, BridgeTokenSet>,
            maxEntries: Int = MAX_CACHED_ORIGINS_PER_TAB
        ): BridgeTokenSet {
            cache[normalizedOrigin]?.let { return it }
            val created = BridgeTokenSet.generate()
            cache[normalizedOrigin] = created
            while (cache.size > maxEntries) {
                val eldestKey = cache.entries.firstOrNull()?.key ?: break
                cache.remove(eldestKey)
            }
            return created
        }

        internal fun shouldReloadForOverrideTransition(
            committedSnapshot: SiteOverrideSnapshot?,
            previousAppliedSnapshot: SiteOverrideSnapshot,
            nextSnapshot: SiteOverrideSnapshot,
            reloadIfChanged: Boolean,
            currentUrl: String
        ): Pair<Boolean, SiteOverrideSnapshot?> {
            val isHttpLoaded = currentUrl.startsWith("http://", ignoreCase = true) ||
                currentUrl.startsWith("https://", ignoreCase = true)
            if (!isHttpLoaded) {
                return false to committedSnapshot
            }
            val baseline = committedSnapshot ?: previousAppliedSnapshot
            if (baseline == nextSnapshot) {
                return false to nextSnapshot
            }
            return if (reloadIfChanged) {
                true to nextSnapshot
            } else {
                false to baseline
            }
        }
    }
}

internal object NoOpSessionHostCallbacks : SessionHostCallbacks {
    override fun getHttpsOnlyEnabled(): Boolean = false
    override fun isHttpsBypassedForHost(tabId: String, host: String): Boolean = false
    override fun getExternalAppPolicy(tabId: String, host: String): ExternalAppLinkPolicy =
        ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX
    override fun isOpenedFromExternalApp(tabId: String): Boolean = false
    override fun shouldBlockNetworkRequest(
        tabId: String,
        requestUrl: String,
        pageUrl: String,
        headers: Map<String, String>
    ): Boolean = false
    override fun onPageStarted(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
    override fun onInjectOnPageStarted(tabId: String, url: String) = Unit
    override fun onPageFinished(
        tabId: String,
        url: String,
        title: String,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) = Unit
    override fun onInjectOnPageFinished(tabId: String, url: String) = Unit
    override fun onVisitedHistoryUpdated(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
    override fun onExternalAppPrompt(prompt: ExternalAppPrompt) = Unit
    override fun onLaunchExternalIntent(intent: android.content.Intent): Boolean = false
    override fun onHttpsOnlyFailure(prompt: HttpsUpgradeErrorPrompt) = Unit
    override fun onRenderProcessGone(tabId: String, didCrash: Boolean) = Unit
    override fun onProgressChanged(tabId: String, progress: Int) = Unit
    override fun onTitleChanged(tabId: String, title: String) = Unit
    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) = Unit
    override fun onHideCustomView() = Unit
    override fun onShowFileChooser(
        filePathCallback: ValueCallback<Array<android.net.Uri>>,
        chooserIntent: android.content.Intent
    ): Boolean = false
    override fun onPermissionRequested(tabId: String, prompt: SitePermissionPrompt) {
        runCatching { prompt.webRequest?.deny() }
        runCatching { prompt.geoCallback?.invoke(prompt.geoOrigin, false, false) }
    }
    override fun onPermissionRequestCanceled(
        tabId: String,
        webRequest: PermissionRequest?,
        isGeolocation: Boolean
    ) = Unit
    override fun onOpenNewWindow(parentTabId: String, resultMsg: android.os.Message?): Boolean = false
    override fun onCloseWindow(tabId: String) = Unit
    override fun onDownloadRequested(
        tabId: String,
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mimeType: String?,
        profileName: String,
        isPrivate: Boolean
    ) = Unit
    override fun onBlobDownloadReady(
        tabId: String,
        fileName: String,
        mimeType: String,
        base64Data: String,
        sourceUrl: String,
        isPrivate: Boolean
    ) = Unit
    override fun onBlobDownloadFailed(tabId: String, message: String) = Unit
    override fun onMediaPlaybackStateChanged(tabId: String, isPlaying: Boolean, hasVideo: Boolean, title: String) = Unit
    override fun onFindMatchesUpdated(tabId: String, activeMatchOrdinal: Int, numberOfMatches: Int) = Unit
    override fun onContextMenuLongPress(tabId: String, hit: ContextMenuHit) = Unit
    override fun onZapperSelectionChanged(tabId: String, json: String) = Unit
    override fun onZapperTemporaryZap(tabId: String, json: String) = Unit
    override fun onZapperUndoTemporaryZap(tabId: String, json: String) = Unit
    override fun onZapperPermanentRule(tabId: String, json: String) = Unit
    override fun onDarkReaderStatus(tabId: String, json: String) = Unit
    override fun onCosmeticDomTokens(tabId: String, pageUrl: String, classesJson: String, idsJson: String) = Unit
    override fun onUserscriptSetValue(
        tabId: String,
        pageUrl: String,
        scriptId: String,
        key: String,
        valueJson: String
    ) = Unit
    override fun onUserscriptDeleteValue(tabId: String, pageUrl: String, scriptId: String, key: String) = Unit
    override fun onUserscriptXmlHttpRequest(
        tabId: String,
        pageUrl: String,
        scriptId: String,
        reqId: String,
        requestJson: String,
        isProactiveRuntime: Boolean
    ) = Unit
    override fun onUserscriptAbortXmlHttpRequest(tabId: String, reqId: String) = Unit
}
