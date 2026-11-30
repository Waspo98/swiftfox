package app.overbay.swiftfox.ui.sync

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import app.overbay.swiftfox.ui.components.safeChrome
import app.overbay.swiftfox.ui.components.topAppBarSafeChrome
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.overbay.swiftfox.features.sync.MozillaSyncCoordinator
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

private val fxaAuthOverlayGeneration = AtomicLong(0L)

/**
 * Isolated OAuth WebView flow for Mozilla Accounts sign-in and QR pairing.
 * Uses a dedicated WebView profile so FxA sign-in cookies stay isolated from normal browsing,
 * and intercepts Fenix's redirect URI to deliver code/state back to [MozillaSyncCoordinator].
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun FxAAuthWebViewOverlay(
    authUrl: String,
    isRedirectUrl: (String) -> Boolean,
    onRedirectCaptured: (String) -> Unit,
    onCancel: () -> Unit
) {
    val context = LocalContext.current
    var progress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var redirectHandled by remember { mutableStateOf(false) }
    val destroyed = remember { AtomicBoolean(false) }
    val currentIsRedirectUrl by rememberUpdatedState(isRedirectUrl)
    val currentOnRedirectCaptured by rememberUpdatedState(onRedirectCaptured)
    val currentOnCancel by rememberUpdatedState(onCancel)
    val overlayGeneration = remember { fxaAuthOverlayGeneration.incrementAndGet() }

    val webView = remember {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            val cookieManager = if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                runCatching {
                    WebViewCompat.setProfile(this, MozillaSyncCoordinator.FXA_AUTH_PROFILE_NAME)
                    ProfileStore.getInstance()
                        .getOrCreateProfile(MozillaSyncCoordinator.FXA_AUTH_PROFILE_NAME)
                        .cookieManager
                }.getOrElse { CookieManager.getInstance() }
            } else {
                CookieManager.getInstance()
            }
            cookieManager.setAcceptCookie(true)
            cookieManager.setAcceptThirdPartyCookies(this, true)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowContentAccess = false
            settings.allowFileAccess = false
            settings.setSupportMultipleWindows(false)
            settings.userAgentString = settings.userAgentString.replace("; wv", "")
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                    progress = newProgress
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?
                ): Boolean {
                    val uri = request?.url ?: return true
                    val target = uri.toString()
                    if (request.isForMainFrame && currentIsRedirectUrl(target)) {
                        if (!redirectHandled) {
                            redirectHandled = true
                            currentOnRedirectCaptured(target)
                        }
                        return true
                    }
                    // Block non-HTTPS navigations (http://, file://, content://, javascript:) inside auth WebView
                    return !uri.scheme.equals("https", ignoreCase = true)
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    canGoBack = view?.canGoBack() == true
                    val target = url.orEmpty()
                    if (currentIsRedirectUrl(target) && !redirectHandled) {
                        redirectHandled = true
                        view?.stopLoading()
                        currentOnRedirectCaptured(target)
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                    canGoBack = view?.canGoBack() == true
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    canGoBack = view?.canGoBack() == true
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?
                ): Boolean {
                    currentOnCancel()
                    return true
                }
            }
        }
    }

    BackHandler(enabled = canGoBack) {
        webView.goBack()
    }

    LaunchedEffect(authUrl) {
        redirectHandled = false
        webView.loadUrl(authUrl)
    }

    fun cleanupAuthProfileIfStillCurrent() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) return
        if (fxaAuthOverlayGeneration.get() != overlayGeneration) return
        runCatching {
            val store = ProfileStore.getInstance()
            val profile = store.getProfile(MozillaSyncCoordinator.FXA_AUTH_PROFILE_NAME) ?: return
            profile.webStorage.deleteAllData()
            profile.cookieManager.removeAllCookies {
                runCatching {
                    profile.cookieManager.flush()
                    if (fxaAuthOverlayGeneration.get() == overlayGeneration) {
                        store.deleteProfile(MozillaSyncCoordinator.FXA_AUTH_PROFILE_NAME)
                    }
                }
            }
        }
    }

    fun disposeAuthWebView(view: WebView) {
        if (!destroyed.compareAndSet(false, true)) return
        runCatching {
            view.stopLoading()
            view.onPause()
            view.webChromeClient = null
            view.webViewClient = WebViewClient()
            (view.parent as? ViewGroup)?.removeView(view)
            view.clearHistory()
            view.clearCache(true)
            view.destroy()
        }
        cleanupAuthProfileIfStillCurrent()
    }

    DisposableEffect(webView) {
        onDispose {
            disposeAuthWebView(webView)
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeChrome,
        topBar = {
            Column {
                TopAppBar(
                    windowInsets = WindowInsets.topAppBarSafeChrome,
                    title = {
                        Text(
                            text = "Mozilla Account Sign-In",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = onCancel, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.Rounded.Close, contentDescription = "Close sign-in")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                )
                if (progress in 1..99) {
                    LinearProgressIndicator(
                        progress = { progress / 100f },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp),
                        color = MaterialTheme.colorScheme.primary,
                        gapSize = 0.dp,
                        drawStopIndicator = {}
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
        ) {
            AndroidView(
                factory = { webView },
                onRelease = { view -> disposeAuthWebView(view) },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}
