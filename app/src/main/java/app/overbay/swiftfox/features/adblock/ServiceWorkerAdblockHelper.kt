package app.overbay.swiftfox.features.adblock

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.ProfileStore
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewFeature
import app.overbay.swiftfox.engine.SwiftfoxWebViewClient
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Wires Android WebView Service Worker fetch interception to `adblock-rust` using lock-free
 * state snapshots so PWA and background Service Worker requests stay ad-blocked without blocking
 * Chromium's SW background threads on Room/DataStore I/O.
 */
class ServiceWorkerAdblockHelper(
    private val adblockEngine: AdblockEngine
) {
    private val globalAdblockEnabled = AtomicBoolean(true)
    private val adblockDisabledHosts = AtomicReference<Set<String>>(emptySet())
    private val installed = AtomicBoolean(false)
    private val installedProfiles = ConcurrentHashMap.newKeySet<String>()

    fun updatePolicy(globalEnabled: Boolean, disabledHosts: Set<String>) {
        globalAdblockEnabled.set(globalEnabled)
        adblockDisabledHosts.set(disabledHosts)
    }

    fun shouldBlockServiceWorkerRequest(
        requestUrl: String,
        isForMainFrame: Boolean,
        headers: Map<String, String>
    ): Boolean = checkServiceWorkerRequest(requestUrl, isForMainFrame, headers).blocked

    fun checkServiceWorkerRequest(
        requestUrl: String,
        isForMainFrame: Boolean,
        headers: Map<String, String>
    ): NetworkBlockResult {
        if (isForMainFrame || !globalAdblockEnabled.get()) return NetworkBlockResult.ALLOWED
        val scheme = requestUrl.substringBefore(':', "").lowercase()
        if (scheme != "https" && scheme != "http") return NetworkBlockResult.ALLOWED
        val refererOrOrigin = headers.entries.firstOrNull {
            it.key.equals("referer", ignoreCase = true) ||
                it.key.equals("origin", ignoreCase = true)
        }?.value.orEmpty()
        val pageUrl = refererOrOrigin.ifBlank { requestUrl }
        val pageHost = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(pageUrl))
        if (pageHost.isNotEmpty() && pageHost in adblockDisabledHosts.get()) {
            return NetworkBlockResult.ALLOWED
        }
        val resourceType = adblockEngine.inferResourceType(requestUrl, headers)
        return adblockEngine.checkNetworkRequest(
            requestUrl = requestUrl,
            pageUrl = pageUrl,
            resourceType = resourceType,
            globalEnabled = true,
            siteDisabled = false
        )
    }

    fun installIfSupported() {
        if (!installed.compareAndSet(false, true)) return
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        ) {
            return
        }
        runCatching {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                createServiceWorkerClient()
            )
        }
    }

    /**
     * Must be called on the Main thread (per `ProfileStore.getInstance()` contract).
     * Wires Service Worker adblocking for non-default profiles (such as Private tabs).
     */
    fun installForProfile(profileName: String) {
        if (profileName.isBlank() ||
            profileName == androidx.webkit.Profile.DEFAULT_PROFILE_NAME ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        ) {
            return
        }
        if (profileName in installedProfiles) return
        val ok = runCatching {
            val controller = ProfileStore.getInstance().getProfile(profileName)?.serviceWorkerController
                ?: return@runCatching false
            controller.setServiceWorkerClient(object : android.webkit.ServiceWorkerClient() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                    interceptRequest(request)
            })
            true
        }.getOrDefault(false)
        if (ok) {
            installedProfiles.add(profileName)
        }
    }

    fun onProfileDeleted(profileName: String) {
        if (profileName.isNotBlank()) {
            installedProfiles.remove(profileName)
        }
    }

    private fun createServiceWorkerClient(): ServiceWorkerClientCompat =
        object : ServiceWorkerClientCompat() {
            override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? =
                interceptRequest(request)
        }

    private fun interceptRequest(request: WebResourceRequest): WebResourceResponse? {
        if (request.isForMainFrame || !globalAdblockEnabled.get()) return null
        val uri = request.url ?: return null
        val requestUrl = uri.toString()
        val headers = request.requestHeaders ?: emptyMap()
        val result = checkServiceWorkerRequest(requestUrl, isForMainFrame = false, headers = headers)
        return if (result.blocked) {
            SwiftfoxWebViewClient.buildSurrogateOrBlockedResponse(requestUrl, headers, result.redirectDataUri)
        } else {
            null
        }
    }
}
