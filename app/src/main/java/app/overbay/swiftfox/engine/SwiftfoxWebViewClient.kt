package app.overbay.swiftfox.engine

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.webkit.ClientCertRequest
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import app.overbay.swiftfox.data.prefs.ExternalAppLinkPolicy
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Collections
import java.util.Locale

data class ExternalAppPrompt(
    val tabId: String = "",
    val url: String,
    val appLabel: String,
    val fallbackUrl: String?,
    val launchIntent: Intent,
    val closeTabOnLaunch: Boolean = false
)

data class HttpsUpgradeErrorPrompt(
    val tabId: String = "",
    val host: String,
    val originalHttpUrl: String,
    val reason: String
)

interface WebNavigationCallbacks {
    fun getHttpsOnlyEnabled(): Boolean
    fun isHttpsBypassedForHost(tabId: String, host: String): Boolean
    fun getExternalAppPolicy(tabId: String, host: String): ExternalAppLinkPolicy
    fun isOpenedFromExternalApp(tabId: String): Boolean = false
    fun shouldBlockNetworkRequest(
        tabId: String,
        requestUrl: String,
        pageUrl: String,
        headers: Map<String, String>
    ): Boolean
    fun shouldBlockNetworkRequest(
        tabId: String,
        isPrivate: Boolean,
        requestUrl: String,
        pageUrl: String,
        cachedPageHost: String,
        headers: Map<String, String>
    ): Boolean = shouldBlockNetworkRequest(tabId, requestUrl, pageUrl, headers)
    fun checkNetworkRequest(
        tabId: String,
        isPrivate: Boolean,
        requestUrl: String,
        pageUrl: String,
        cachedPageHost: String,
        headers: Map<String, String>
    ): app.overbay.swiftfox.features.adblock.NetworkBlockResult =
        if (shouldBlockNetworkRequest(tabId, isPrivate, requestUrl, pageUrl, cachedPageHost, headers)) {
            app.overbay.swiftfox.features.adblock.NetworkBlockResult.BLOCKED
        } else {
            app.overbay.swiftfox.features.adblock.NetworkBlockResult.ALLOWED
        }
    fun onPageStarted(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean)
    fun onInjectOnPageStarted(tabId: String, url: String)
    fun onPageFinished(tabId: String, url: String, title: String, canGoBack: Boolean, canGoForward: Boolean)
    fun onInjectOnPageFinished(tabId: String, url: String)
    fun onVisitedHistoryUpdated(tabId: String, url: String, canGoBack: Boolean, canGoForward: Boolean)
    fun onExternalAppPrompt(prompt: ExternalAppPrompt)
    fun onLaunchExternalIntent(intent: Intent): Boolean
    fun onHttpsOnlyFailure(prompt: HttpsUpgradeErrorPrompt)
    fun onMainFrameLoadError(tabId: String, url: String, errorCode: Int, description: String) {}
    fun onRenderProcessGone(tabId: String, didCrash: Boolean)
    fun shouldOverrideMainFrameNavigation(
        tabId: String,
        url: String,
        isRedirect: Boolean,
        hasGesture: Boolean
    ): Boolean = false
    fun onSslErrorPrompt(prompt: SslErrorPrompt) {
        prompt.handler.cancel()
    }
    fun onHttpAuthPrompt(prompt: HttpAuthPrompt) {
        prompt.handler.cancel()
    }
    fun onClientCertRequest(request: ClientCertRequest) {
        request.ignore()
    }
}

class SwiftfoxWebViewClient(
    private val tabId: String,
    private val callbacks: WebNavigationCallbacks,
    private val mediaTokenProvider: () -> String = { "" },
    private val isPrivate: Boolean = false
) : WebViewClient() {

    private val mediaHookKey: String = "__sfMedia_" + BrowserSession.generateHexToken().take(12)

    @Volatile
    private var cachedPageUrlAndHost: Pair<String, String> = "" to ""

    private val upgradedFromHttpByUrl: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 32
        }
    )
    private val upgradedFromHttpByHost: MutableMap<String, String> = Collections.synchronizedMap(
        object : LinkedHashMap<String, String>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 32
        }
    )
    private val oneShotInAppUrls: MutableMap<String, Boolean> = Collections.synchronizedMap(
        object : LinkedHashMap<String, Boolean>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean = size > 16
        }
    )
    private val approvedSslErrors: MutableSet<Pair<String, Int>> = Collections.synchronizedSet(HashSet())

    @Volatile
    private var pendingSslHandler: SslErrorHandler? = null

    @Volatile
    private var pendingHttpAuthHandler: HttpAuthHandler? = null

    fun approveSslErrorForSession(host: String, primaryError: Int) {
        val norm = OmniboxEngine.normalizeHost(host)
        if (norm.isNotBlank()) {
            approvedSslErrors.add(norm to primaryError)
        }
    }

    fun cancelPendingPrompts() {
        pendingSslHandler?.let { runCatching { it.cancel() } }
        pendingSslHandler = null
        pendingHttpAuthHandler?.let { runCatching { it.cancel() } }
        pendingHttpAuthHandler = null
    }

    @Volatile
    var committedMainFrameUrl: String = ""
        internal set

    @Volatile
    var lastRequestedMainFrameUrl: String = ""
        internal set

    fun registerProgrammaticHttpsUpgrade(upgradedUrl: String, originalHttpUrl: String) {
        upgradedFromHttpByUrl[upgradedUrl] = originalHttpUrl
        val canonicalHost = OmniboxEngine.extractHost(upgradedUrl)
        if (canonicalHost.isNotBlank()) {
            upgradedFromHttpByHost[canonicalHost] = originalHttpUrl
        }
    }

    fun allowNextLoadInApp(url: String) {
        oneShotInAppUrls[url] = true
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url ?: return false
        val url = uri.toString()
        val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()

        if (scheme == "http" || scheme == "https") {
            val rawHost = uri.host?.lowercase(Locale.ROOT).orEmpty()
            val canonicalHost = OmniboxEngine.normalizeHost(rawHost)
            if (scheme == "http" &&
                request.isForMainFrame &&
                callbacks.getHttpsOnlyEnabled() &&
                !OmniboxEngine.isLocalHostOrLan(rawHost) &&
                !callbacks.isHttpsBypassedForHost(tabId, canonicalHost)
            ) {
                val upgraded = uri.buildUpon().scheme("https").build().toString()
                val alreadyUpgraded = upgradedFromHttpByUrl.containsKey(upgraded) ||
                    (canonicalHost.isNotBlank() && upgradedFromHttpByHost.containsKey(canonicalHost))
                if (alreadyUpgraded) {
                    // Server redirected https:// back down to http:// — break infinite loop and prompt user
                    upgradedFromHttpByUrl.remove(upgraded)
                    if (canonicalHost.isNotBlank()) {
                        upgradedFromHttpByHost.remove(canonicalHost)
                    }
                    resetPendingMainFrameUrl()
                    callbacks.onHttpsOnlyFailure(
                        HttpsUpgradeErrorPrompt(
                            tabId = tabId,
                            host = canonicalHost.ifBlank { rawHost },
                            originalHttpUrl = url,
                            reason = "Site redirected HTTPS back to an unencrypted HTTP address"
                        )
                    )
                    return true
                }
                registerProgrammaticHttpsUpgrade(upgraded, url)
                view.loadUrl(upgraded)
                return true
            }

            if (request.isForMainFrame) {
                if (oneShotInAppUrls.remove(url) != null) {
                    return false
                }
                if (request.hasGesture() && handleHttpExternalAppLink(view, uri, url, canonicalHost)) {
                    resetPendingMainFrameUrl()
                    return true
                }
                if (callbacks.shouldOverrideMainFrameNavigation(
                        tabId = tabId,
                        url = url,
                        isRedirect = request.isRedirect,
                        hasGesture = request.hasGesture()
                    )
                ) {
                    resetPendingMainFrameUrl()
                    return true
                }
            }
            return false
        }

        if (scheme == "about" || scheme == "data" || scheme == "blob" || scheme == "javascript") {
            return false
        }

        val openedFromExternalApp = callbacks.isOpenedFromExternalApp(tabId)
        val allowWithoutGesture = shouldAllowNonHttpNavigationWithoutGesture(
            scheme = scheme,
            url = url,
            isForMainFrame = request.isForMainFrame,
            openedFromExternalApp = openedFromExternalApp
        )
        if (!request.isForMainFrame || (!request.hasGesture() && !allowWithoutGesture)) {
            if (request.isForMainFrame) resetPendingMainFrameUrl()
            return true
        }

        return handleNonHttpUri(
            view = view,
            uri = uri,
            url = url,
            openedFromExternalApp = openedFromExternalApp,
            hasGesture = request.hasGesture()
        )
    }

    internal fun resolveCachedPageHost(pageUrl: String): String {
        val cached = cachedPageUrlAndHost
        if (pageUrl == cached.first) {
            return cached.second
        }
        val computed = OmniboxEngine.extractHost(pageUrl)
        cachedPageUrlAndHost = pageUrl to computed
        return computed
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val uri = request.url ?: return null
        val scheme = uri.scheme
        val isHttp = scheme.equals("https", ignoreCase = true) || scheme.equals("http", ignoreCase = true)
        if (!isHttp) return null

        val url = uri.toString()
        if (url.isEmpty()) return null

        if (request.isForMainFrame) {
            lastRequestedMainFrameUrl = url
            resolveCachedPageHost(url)
            return null
        }

        val pageUrl = lastRequestedMainFrameUrl.ifBlank { committedMainFrameUrl }.ifBlank { url }
        val pageHost = resolveCachedPageHost(pageUrl)
        val headers = request.requestHeaders ?: emptyMap()
        val result = callbacks.checkNetworkRequest(tabId, isPrivate, url, pageUrl, pageHost, headers)
        if (result.blocked) {
            return buildSurrogateOrBlockedResponse(url, headers, result.redirectDataUri)
        }

        return null
    }

    private fun buildBlockedSubresourceResponse(
        url: String,
        headers: Map<String, String>
    ): WebResourceResponse = Companion.buildBlockedSubresourceResponse(url, headers)

    private fun handleHttpExternalAppLink(
        view: WebView,
        uri: Uri,
        url: String,
        targetHost: String
    ): Boolean {
        val currentHost = OmniboxEngine.extractHost(view.url.orEmpty())
        val policy = callbacks.getExternalAppPolicy(tabId, targetHost.ifBlank { currentHost })
        if (policy == ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX) return false

        // Don't prompt on same-site in-page navigation if the user is already browsing that host
        if (currentHost.isNotBlank() && currentHost == targetHost && policy == ExternalAppLinkPolicy.ASK) {
            return false
        }

        val target = ExternalAppResolver.resolveForHttpUri(view.context, uri) ?: return false

        return when (policy) {
            ExternalAppLinkPolicy.NATIVE_APP -> {
                callbacks.onLaunchExternalIntent(target.launchIntent)
            }
            ExternalAppLinkPolicy.ASK -> {
                callbacks.onExternalAppPrompt(
                    ExternalAppPrompt(
                        tabId = tabId,
                        url = url,
                        appLabel = target.appLabel,
                        fallbackUrl = url,
                        launchIntent = target.launchIntent
                    )
                )
                true
            }
            ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX -> false
        }
    }

    private fun sanitizeExternalIntent(context: Context, uri: Uri, url: String): Pair<Intent, String?>? {
        val isIntentScheme = uri.scheme.equals("intent", ignoreCase = true)
        val parsed = if (isIntentScheme) {
            runCatching { Intent.parseUri(url, Intent.URI_INTENT_SCHEME) }.getOrNull() ?: return null
        } else {
            Intent(Intent.ACTION_VIEW, uri)
        }

        // Security: restrict to ACTION_VIEW, strip explicit component/selector/extras, and
        // force browsable category so webpages cannot invoke arbitrary Android components or actions.
        if (parsed.action.isNullOrBlank()) {
            parsed.action = Intent.ACTION_VIEW
        } else if (parsed.action != Intent.ACTION_VIEW) {
            return null
        }
        parsed.component = null
        parsed.selector = null
        parsed.addCategory(Intent.CATEGORY_BROWSABLE)
        // Replace (not OR) flags so attacker-controlled intent:// launchFlags cannot survive
        parsed.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REQUIRE_NON_BROWSER

        // Block targeting Swiftfox itself or local file/content/packageless http(s) URIs
        if (parsed.`package` == context.packageName) return null
        val dataScheme = parsed.data?.scheme?.lowercase(Locale.ROOT)
        if (dataScheme == "file" || dataScheme == "content" || dataScheme == "javascript") {
            return null
        }
        if ((dataScheme == "http" || dataScheme == "https") && parsed.`package`.isNullOrBlank()) {
            return null
        }

        val rawFallback = parsed.getStringExtra("browser_fallback_url")
        val safeFallback = rawFallback?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
        if (isIntentScheme) {
            parsed.replaceExtras(filterSafeScalarExtras(parsed.extras))
        }
        return parsed to safeFallback
    }

    @Suppress("DEPRECATION")
    private fun filterSafeScalarExtras(source: Bundle?): Bundle? {
        if (source == null || source.isEmpty) return null
        val safe = Bundle()
        for (key in source.keySet()) {
            if (key == "browser_fallback_url") continue
            val value = source.get(key) ?: continue
            when (value) {
                is String -> safe.putString(key, value)
                is Int -> safe.putInt(key, value)
                is Long -> safe.putLong(key, value)
                is Boolean -> safe.putBoolean(key, value)
                is Float -> safe.putFloat(key, value)
                is Double -> safe.putDouble(key, value)
                is CharSequence -> safe.putCharSequence(key, value)
            }
        }
        return if (safe.isEmpty) null else safe
    }

    private fun loadFallbackUrlRespectingHttpsOnly(view: WebView, fallbackUrl: String) {
        val parsedUri = runCatching { Uri.parse(fallbackUrl) }.getOrNull()
        val scheme = parsedUri?.scheme?.lowercase(Locale.ROOT)
        val rawHost = parsedUri?.host?.lowercase(Locale.ROOT).orEmpty()
        val canonicalHost = OmniboxEngine.normalizeHost(rawHost)
        val targetUrl = if (
            scheme == "http" &&
            callbacks.getHttpsOnlyEnabled() &&
            !OmniboxEngine.isLocalHostOrLan(rawHost) &&
            !callbacks.isHttpsBypassedForHost(tabId, canonicalHost)
        ) {
            val upgraded = parsedUri.buildUpon().scheme("https").build().toString()
            registerProgrammaticHttpsUpgrade(upgraded, fallbackUrl)
            upgraded
        } else {
            fallbackUrl
        }
        allowNextLoadInApp(targetUrl)
        view.loadUrl(targetUrl)
    }

    private fun handleNonHttpUri(
        view: WebView,
        uri: Uri,
        url: String,
        openedFromExternalApp: Boolean,
        hasGesture: Boolean
    ): Boolean {
        val context = view.context
        val host = OmniboxEngine.extractHost(view.url.orEmpty())
        val policy = callbacks.getExternalAppPolicy(tabId, host)
        val effectivePolicy = resolveNonHttpEffectivePolicy(policy = policy, hasGesture = hasGesture)

        val (parsedIntent, fallbackUrl) = sanitizeExternalIntent(context, uri, url) ?: run {
            resetPendingMainFrameUrl()
            return true
        }

        val schemeLower = uri.scheme?.lowercase(Locale.ROOT)
        if (effectivePolicy == ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX) {
            if (!fallbackUrl.isNullOrBlank()) {
                loadFallbackUrlRespectingHttpsOnly(view, fallbackUrl)
                return true
            }
            if (!shouldPromptNonHttpUnderAlwaysInSwiftfox(schemeLower, fallbackUrl, openedFromExternalApp, url)) {
                resetPendingMainFrameUrl()
                return true
            }
        }
        val isExternalAppCallback = shouldCloseTabOnExternalAppLaunch(
            openedFromExternalApp = openedFromExternalApp,
            scheme = schemeLower,
            fallbackUrl = fallbackUrl,
            url = url
        )

        val resolved = runCatching {
            context.packageManager.resolveActivity(parsedIntent, PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()

        val appLabel = runCatching {
            resolved?.loadLabel(context.packageManager)?.toString()
        }.getOrNull().orEmpty().ifBlank {
            parsedIntent.`package`?.substringAfterLast('.')
                ?.replaceFirstChar { it.uppercase(Locale.ROOT) }
                ?: uri.scheme?.uppercase(Locale.ROOT)?.takeIf { it != "INTENT" }
                ?: "External app"
        }

        return when (effectivePolicy) {
            ExternalAppLinkPolicy.NATIVE_APP -> {
                if (!callbacks.onLaunchExternalIntent(parsedIntent)) {
                    if (!fallbackUrl.isNullOrBlank()) {
                        loadFallbackUrlRespectingHttpsOnly(view, fallbackUrl)
                    } else {
                        resetPendingMainFrameUrl()
                    }
                } else {
                    resetPendingMainFrameUrl()
                }
                true
            }
            ExternalAppLinkPolicy.ASK,
            ExternalAppLinkPolicy.ALWAYS_IN_SWIFTFOX -> {
                // Even if package visibility hides resolveActivity on custom schemes,
                // prompt when resolved OR when intent specifies a package/standard custom scheme.
                if (resolved == null && parsedIntent.`package`.isNullOrBlank() && uri.scheme.equals("intent", true)) {
                    if (!fallbackUrl.isNullOrBlank()) {
                        loadFallbackUrlRespectingHttpsOnly(view, fallbackUrl)
                    } else {
                        resetPendingMainFrameUrl()
                    }
                    return true
                }
                resetPendingMainFrameUrl()
                callbacks.onExternalAppPrompt(
                    ExternalAppPrompt(
                        tabId = tabId,
                        url = url,
                        appLabel = appLabel,
                        fallbackUrl = fallbackUrl,
                        launchIntent = parsedIntent,
                        closeTabOnLaunch = isExternalAppCallback
                    )
                )
                true
            }
        }
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        cancelPendingPrompts()
        (view as? SwiftfoxWebView)?.apply {
            isMediaCurrentlyPlaying = false
            onPageNavigationStarted()
        }
        if (!url.isNullOrBlank()) {
            oneShotInAppUrls.remove(url)
            committedMainFrameUrl = url
            lastRequestedMainFrameUrl = url
            callbacks.onPageStarted(tabId, url, view.canGoBack(), view.canGoForward())
            callbacks.onInjectOnPageStarted(tabId, url)
        }
    }

    fun resetPendingMainFrameUrl() {
        lastRequestedMainFrameUrl = committedMainFrameUrl
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        val safeUrl = url.orEmpty()
        if (safeUrl.isNotBlank()) {
            committedMainFrameUrl = safeUrl
            lastRequestedMainFrameUrl = safeUrl
        }
        upgradedFromHttpByUrl.remove(safeUrl)
        val finishedHost = OmniboxEngine.extractHost(safeUrl)
        if (finishedHost.isNotBlank()) {
            upgradedFromHttpByHost.remove(finishedHost)
        }
        // Rotate origin tokens inside onInjectOnPageFinished BEFORE capturing mediaTokenProvider()
        // so cross-origin redirects and restored loads embed the active post-rotation media token.
        callbacks.onInjectOnPageFinished(tabId, safeUrl)
        if (!IsolatedWorldBridge.isIsolatedWorldSupported()) {
            injectRuntimeHelpers(view, mediaTokenProvider())
        }
        callbacks.onPageFinished(
            tabId = tabId,
            url = safeUrl,
            title = view.title.orEmpty(),
            canGoBack = view.canGoBack(),
            canGoForward = view.canGoForward()
        )
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        super.doUpdateVisitedHistory(view, url, isReload)
        if (!url.isNullOrBlank()) {
            committedMainFrameUrl = url
            lastRequestedMainFrameUrl = url
            callbacks.onVisitedHistoryUpdated(tabId, url, view.canGoBack(), view.canGoForward())
        }
    }

    private fun consumeUpgradedOriginal(failedUrl: String): Pair<String, String>? {
        val canonicalHost = OmniboxEngine.extractHost(failedUrl)
        val original = upgradedFromHttpByUrl.remove(failedUrl)
            ?: if (canonicalHost.isNotBlank()) upgradedFromHttpByHost.remove(canonicalHost) else null
        if (original == null) return null
        if (canonicalHost.isNotBlank()) {
            upgradedFromHttpByHost.remove(canonicalHost)
        }
        return canonicalHost to original
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        super.onReceivedError(view, request, error)
        if (!request.isForMainFrame) return
        lastRequestedMainFrameUrl = committedMainFrameUrl
        val failedUrl = request.url?.toString().orEmpty()
        val description = error.description?.toString().orEmpty()
        val match = consumeUpgradedOriginal(failedUrl)
        if (match != null) {
            val (host, originalHttp) = match
            callbacks.onHttpsOnlyFailure(
                HttpsUpgradeErrorPrompt(
                    tabId = tabId,
                    host = host,
                    originalHttpUrl = originalHttp,
                    reason = description.ifBlank { "HTTPS unavailable" }
                )
            )
            return
        }
        if (description.contains("ERR_ABORTED", ignoreCase = true)) {
            return
        }
        if (failedUrl.startsWith("http://", ignoreCase = true) ||
            failedUrl.startsWith("https://", ignoreCase = true)
        ) {
            callbacks.onMainFrameLoadError(
                tabId = tabId,
                url = failedUrl,
                errorCode = error.errorCode,
                description = description
            )
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        callbacks.onRenderProcessGone(tabId, detail.didCrash())
        return true
    }

    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        val failedUrl = error.url.orEmpty()
        val requestedBeforeReset = lastRequestedMainFrameUrl
        if (failedUrl.isNotBlank() && failedUrl == lastRequestedMainFrameUrl) {
            lastRequestedMainFrameUrl = committedMainFrameUrl
        }
        val match = consumeUpgradedOriginal(failedUrl)
        if (match != null) {
            handler.cancel()
            val (host, originalHttp) = match
            callbacks.onHttpsOnlyFailure(
                HttpsUpgradeErrorPrompt(
                    tabId = tabId,
                    host = host,
                    originalHttpUrl = originalHttp,
                    reason = "Certificate validation failed"
                )
            )
            return
        }
        val host = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(failedUrl))
        if (host.isNotBlank() && (host to error.primaryError) in approvedSslErrors) {
            handler.proceed()
            return
        }
        if (!isMainFrameSslError(
                failedUrl = failedUrl,
                lastRequestedMainFrameUrl = requestedBeforeReset,
                committedMainFrameUrl = committedMainFrameUrl,
                viewUrl = view.url.orEmpty()
            )
        ) {
            handler.cancel()
            return
        }
        pendingSslHandler?.let { if (it !== handler) runCatching { it.cancel() } }
        pendingSslHandler = handler
        callbacks.onSslErrorPrompt(
            SslErrorPrompt(
                tabId = tabId,
                host = host.ifBlank { failedUrl },
                url = failedUrl,
                primaryError = error.primaryError,
                reason = describeSslPrimaryError(error.primaryError),
                handler = handler
            )
        )
    }

    override fun onReceivedHttpAuthRequest(
        view: WebView,
        handler: HttpAuthHandler,
        host: String,
        realm: String
    ) {
        pendingHttpAuthHandler?.let { if (it !== handler) runCatching { it.cancel() } }
        pendingHttpAuthHandler = handler
        callbacks.onHttpAuthPrompt(
            HttpAuthPrompt(
                tabId = tabId,
                host = host,
                realm = realm,
                handler = handler
            )
        )
    }

    override fun onReceivedClientCertRequest(view: WebView, request: ClientCertRequest) {
        callbacks.onClientCertRequest(request)
    }

    private fun injectRuntimeHelpers(view: WebView, mediaToken: String) {
        val tokenLit = JSONObject.quote(mediaToken)
        val hookKeyLit = JSONObject.quote(mediaHookKey)
        val js = """
            (function() {
              var hookKey = $hookKeyLit;
              var mediaToken = $tokenLit;
              var state = Object.prototype.hasOwnProperty.call(window, hookKey) ? window[hookKey] : null;
              if (!state || typeof state.notify !== 'function') {
                var ch = window.SwiftfoxNativeChannel;
                var boundPost = (ch && typeof ch.postMessage === 'function') ? ch.postMessage.bind(ch) : null;
                state = {
                  token: mediaToken,
                  notify: function(evt) {
                    try {
                      if (evt && evt.target && (evt.target.tagName === 'VIDEO' || evt.target.tagName === 'AUDIO')) {
                        if (evt.type === 'play' || evt.type === 'playing') {
                          window.__swiftfoxLastMedia = evt.target;
                        }
                      }
                      var els = document.querySelectorAll('audio, video');
                      var playing = false;
                      var hasVideo = false;
                      for (var i = 0; i < els.length; i++) {
                        var el = els[i];
                        var isActive = !el.paused && !el.ended && (el.readyState >= 1 || (evt && evt.type === 'playing' && evt.target === el));
                        if (isActive) {
                          playing = true;
                          window.__swiftfoxLastMedia = el;
                          if (el.tagName === 'VIDEO' && (el.videoWidth > 0 || el.clientHeight > 60)) {
                            hasVideo = true;
                          }
                        }
                      }
                      if (!boundPost) {
                        var curCh = window.SwiftfoxNativeChannel;
                        if (curCh && typeof curCh.postMessage === 'function') {
                          boundPost = curCh.postMessage.bind(curCh);
                        }
                      }
                      if (state.token && boundPost) {
                        boundPost(JSON.stringify({
                          channel: 'media',
                          token: state.token,
                          isPlaying: playing,
                          hasVideo: hasVideo,
                          title: document.title || ''
                        }));
                      }
                    } catch (e) {}
                  }
                };
                document.addEventListener('play', state.notify, true);
                document.addEventListener('playing', state.notify, true);
                document.addEventListener('pause', state.notify, true);
                document.addEventListener('ended', state.notify, true);
                document.addEventListener('emptied', state.notify, true);
                try {
                  Object.defineProperty(window, hookKey, {
                    value: state,
                    writable: false,
                    configurable: false,
                    enumerable: false
                  });
                } catch (e) {
                  window[hookKey] = state;
                }
              } else {
                state.token = mediaToken;
              }
              state.notify(null);
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    companion object {
        private val SYSTEM_UTILITY_SCHEMES = setOf("tel", "mailto", "sms", "smsto", "geo")
        private val BLOCKED_CUSTOM_CALLBACK_SCHEMES = setOf(
            "http",
            "https",
            "about",
            "data",
            "blob",
            "javascript",
            "file",
            "content",
            "intent",
            "android-app",
            "market",
            "view-source",
            "ws",
            "wss"
        )

        private val AUTH_CALLBACK_PATH_TOKENS = setOf(
            "auth",
            "oauth",
            "oauth2",
            "oidc",
            "callback",
            "login",
            "signin",
            "sso",
            "saml",
            "authorize",
            "oauth2redirect",
            "authcallback",
            "oauthcallback",
            "logincallback",
            "ssocallback"
        )
        private val AUTH_CALLBACK_PARAM_KEYS = setOf(
            "code",
            "state",
            "access_token",
            "id_token",
            "refresh_token",
            "token",
            "oauth_token",
            "oauth_verifier",
            "error_description",
            "session_state",
            "ticket"
        )

        private fun normalizeValidScheme(scheme: String?): String? {
            val normalized = scheme?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
            if (normalized[0] !in 'a'..'z') return null
            val valid = normalized.all { c ->
                c in 'a'..'z' || c in '0'..'9' || c == '+' || c == '-' || c == '.'
            }
            return if (valid) normalized else null
        }

        internal fun isEligibleExternalAppCallbackScheme(scheme: String?): Boolean {
            val normalized = normalizeValidScheme(scheme) ?: return false
            return normalized !in BLOCKED_CUSTOM_CALLBACK_SCHEMES && normalized !in SYSTEM_UTILITY_SCHEMES
        }

        internal fun isLikelyExternalAppAuthCallback(scheme: String?, url: String?): Boolean {
            if (!isEligibleExternalAppCallbackScheme(scheme)) return false
            val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return false
            val colonIdx = raw.indexOf(':')
            if (colonIdx <= 0 || colonIdx + 1 >= raw.length) return false
            val afterScheme = raw.substring(colonIdx + 1)

            val queryIdx = afterScheme.indexOf('?')
            val fragIdx = afterScheme.indexOf('#')
            val authorityPathEnd = when {
                queryIdx >= 0 && fragIdx >= 0 -> minOf(queryIdx, fragIdx)
                queryIdx >= 0 -> queryIdx
                fragIdx >= 0 -> fragIdx
                else -> afterScheme.length
            }
            val authorityAndPath = afterScheme.substring(0, authorityPathEnd)
                .trimStart('/')
                .lowercase(Locale.ROOT)
            if (authorityAndPath.isNotEmpty()) {
                val pathTokens = authorityAndPath.split('/', '-', '_', '.')
                if (pathTokens.any { it in AUTH_CALLBACK_PATH_TOKENS }) {
                    return true
                }
            }

            val queryPart = if (queryIdx >= 0) {
                val end = if (fragIdx > queryIdx) fragIdx else afterScheme.length
                afterScheme.substring(queryIdx + 1, end)
            } else {
                ""
            }
            val fragmentPart = if (fragIdx >= 0) {
                afterScheme.substring(fragIdx + 1)
            } else {
                ""
            }
            return hasAuthCallbackParam(queryPart) || hasAuthCallbackParam(fragmentPart)
        }

        private fun hasAuthCallbackParam(encodedParams: String): Boolean {
            if (encodedParams.isBlank()) return false
            val normalized = encodedParams.lowercase(Locale.ROOT)
            for (pair in normalized.split('&')) {
                val eqIdx = pair.indexOf('=')
                if (eqIdx <= 0) continue
                val key = pair.substring(0, eqIdx).trim()
                if (key in AUTH_CALLBACK_PARAM_KEYS) return true
            }
            return false
        }

        internal fun resolveNonHttpEffectivePolicy(
            policy: ExternalAppLinkPolicy,
            hasGesture: Boolean
        ): ExternalAppLinkPolicy {
            // Never auto-launch an external app without an explicit user gesture.
            return if (!hasGesture && policy == ExternalAppLinkPolicy.NATIVE_APP) {
                ExternalAppLinkPolicy.ASK
            } else {
                policy
            }
        }

        internal fun shouldAllowNonHttpNavigationWithoutGesture(
            scheme: String?,
            url: String?,
            isForMainFrame: Boolean,
            openedFromExternalApp: Boolean
        ): Boolean {
            if (!isForMainFrame || !openedFromExternalApp) return false
            return isLikelyExternalAppAuthCallback(scheme, url)
        }

        internal fun shouldPromptNonHttpUnderAlwaysInSwiftfox(
            scheme: String?,
            fallbackUrl: String?,
            openedFromExternalApp: Boolean = false,
            url: String? = null
        ): Boolean {
            if (!fallbackUrl.isNullOrBlank()) return false
            val normalized = normalizeValidScheme(scheme) ?: return false
            if (normalized in SYSTEM_UTILITY_SCHEMES) return true
            return openedFromExternalApp && isLikelyExternalAppAuthCallback(normalized, url)
        }

        internal fun shouldCloseTabOnExternalAppLaunch(
            openedFromExternalApp: Boolean,
            scheme: String?,
            fallbackUrl: String?,
            url: String?
        ): Boolean {
            if (!openedFromExternalApp || !fallbackUrl.isNullOrBlank()) return false
            return isLikelyExternalAppAuthCallback(scheme, url)
        }

        private val BLOCKED_CORS_HEADERS = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "no-store"
        )
        private val EMPTY_BYTES = ByteArray(0)

        // Minimal 1x1 transparent PNG so blocked ad/tracker images never render broken-image boxes
        private val TRANSPARENT_1X1_PNG = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
            0x00, 0x00, 0x00, 0x0D, 0x49, 0x48, 0x44, 0x52,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x01,
            0x08, 0x06, 0x00, 0x00, 0x00, 0x1F, 0x15, 0xC4.toByte(),
            0x89.toByte(), 0x00, 0x00, 0x00, 0x0A, 0x49, 0x44, 0x41,
            0x54, 0x78, 0x9C.toByte(), 0x63, 0x00, 0x01, 0x00, 0x00,
            0x05, 0x00, 0x01, 0x0D, 0x0A, 0x2D, 0xB4.toByte(), 0x00,
            0x00, 0x00, 0x00, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(),
            0x42, 0x60, 0x82.toByte()
        )
        private val EMPTY_JS_BYTES = "/* blocked */".toByteArray(Charsets.UTF_8)
        private val TRANSPARENT_EMPTY_HTML_BYTES =
            "<!doctype html><html><head><style>html,body{margin:0;padding:0;background:transparent!important;}</style></head><body></body></html>"
                .toByteArray(Charsets.UTF_8)

        internal fun isMainFrameSslError(
            failedUrl: String,
            lastRequestedMainFrameUrl: String,
            committedMainFrameUrl: String,
            viewUrl: String
        ): Boolean {
            val cleanFailed = normalizeUrlForMainFrameCompare(failedUrl)
            if (cleanFailed.isEmpty()) return false
            val cleanRequested = normalizeUrlForMainFrameCompare(lastRequestedMainFrameUrl)
            val cleanCommitted = normalizeUrlForMainFrameCompare(committedMainFrameUrl)
            val cleanView = normalizeUrlForMainFrameCompare(viewUrl)
            if (cleanRequested.isEmpty() && cleanCommitted.isEmpty() && cleanView.isEmpty()) {
                return true
            }
            if (cleanFailed == cleanRequested || cleanFailed == cleanView || cleanFailed == cleanCommitted) {
                return true
            }
            if (cleanRequested.isNotEmpty() && cleanRequested != cleanCommitted) {
                val failedHost = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(failedUrl))
                val requestedHost = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(lastRequestedMainFrameUrl))
                if (failedHost.isNotBlank() && failedHost == requestedHost) {
                    return true
                }
            }
            return false
        }

        private fun normalizeUrlForMainFrameCompare(url: String): String =
            url.trim().substringBefore('#').trimEnd('/')

        internal data class DecodedSurrogate(
            val mimeType: String,
            val encoding: String?,
            val bytes: ByteArray
        )

        internal fun decodeSurrogateDataUri(redirectDataUri: String?): DecodedSurrogate? {
            if (redirectDataUri.isNullOrBlank() || !redirectDataUri.startsWith("data:", ignoreCase = true)) {
                return null
            }
            val commaIdx = redirectDataUri.indexOf(',')
            if (commaIdx <= 5) return null
            val meta = redirectDataUri.substring(5, commaIdx)
            val mime = meta.substringBefore(';').trim().ifBlank { "text/plain" }
            val payload = redirectDataUri.substring(commaIdx + 1)
            val bytes = runCatching {
                if (meta.contains(";base64", ignoreCase = true)) {
                    java.util.Base64.getDecoder().decode(payload)
                } else {
                    java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
                }
            }.getOrNull() ?: return null
            val encoding = if (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json")) {
                "UTF-8"
            } else {
                null
            }
            return DecodedSurrogate(mimeType = mime, encoding = encoding, bytes = bytes)
        }

        internal fun buildSurrogateOrBlockedResponse(
            url: String,
            headers: Map<String, String>,
            redirectDataUri: String?
        ): WebResourceResponse {
            val decoded = decodeSurrogateDataUri(redirectDataUri)
            if (decoded != null) {
                return WebResourceResponse(
                    decoded.mimeType,
                    decoded.encoding,
                    200,
                    "OK",
                    mapOf("Access-Control-Allow-Origin" to "*"),
                    ByteArrayInputStream(decoded.bytes)
                )
            }
            return buildBlockedSubresourceResponse(url, headers)
        }

        internal fun buildBlockedSubresourceResponse(
            url: String,
            headers: Map<String, String>
        ): WebResourceResponse {
            val accept = headers.entries.firstOrNull { it.key.equals("accept", ignoreCase = true) }?.value
                ?.lowercase(Locale.ROOT).orEmpty()
            val dest = headers.entries.firstOrNull { it.key.equals("sec-fetch-dest", ignoreCase = true) }?.value
                ?.lowercase(Locale.ROOT).orEmpty()
            val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)

            return when {
                dest == "image" || accept.startsWith("image/") ||
                    path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg") ||
                    path.endsWith(".gif") || path.endsWith(".webp") || path.endsWith(".svg") ||
                    path.endsWith(".ico") -> {
                    WebResourceResponse(
                        "image/png",
                        null,
                        200,
                        "OK",
                        BLOCKED_CORS_HEADERS,
                        ByteArrayInputStream(TRANSPARENT_1X1_PNG)
                    )
                }
                dest == "script" || path.endsWith(".js") || path.endsWith(".mjs") -> {
                    WebResourceResponse(
                        "application/javascript",
                        "utf-8",
                        200,
                        "OK",
                        BLOCKED_CORS_HEADERS,
                        ByteArrayInputStream(EMPTY_JS_BYTES)
                    )
                }
                dest == "style" || accept.contains("text/css") || path.endsWith(".css") -> {
                    WebResourceResponse(
                        "text/css",
                        "utf-8",
                        200,
                        "OK",
                        BLOCKED_CORS_HEADERS,
                        ByteArrayInputStream(EMPTY_BYTES)
                    )
                }
                dest == "iframe" || dest == "frame" || dest == "document" || accept.contains("text/html") -> {
                    WebResourceResponse(
                        "text/html",
                        "utf-8",
                        200,
                        "OK",
                        BLOCKED_CORS_HEADERS,
                        ByteArrayInputStream(TRANSPARENT_EMPTY_HTML_BYTES)
                    )
                }
                else -> {
                    WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        200,
                        "OK",
                        BLOCKED_CORS_HEADERS,
                        ByteArrayInputStream(EMPTY_BYTES)
                    )
                }
            }
        }
    }
}
