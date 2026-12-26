package app.overbay.swiftfox.ui.browser

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.PermissionRequest
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.data.db.ZappedRuleEntity
import app.overbay.swiftfox.data.prefs.ExternalAppLinkPolicy
import app.overbay.swiftfox.engine.BackgroundMediaService
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.ContextMenuHit
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.engine.HttpAuthPrompt
import app.overbay.swiftfox.engine.HttpsUpgradeErrorPrompt
import app.overbay.swiftfox.engine.JsDialogPrompt
import app.overbay.swiftfox.engine.NetworkErrorDiagnostics
import app.overbay.swiftfox.engine.ScriptInjector
import app.overbay.swiftfox.engine.SessionHostCallbacks
import app.overbay.swiftfox.engine.SitePermissionPrompt
import app.overbay.swiftfox.engine.SslErrorPrompt
import app.overbay.swiftfox.features.adblock.NetworkBlockResult
import app.overbay.swiftfox.features.darkreader.DarkReaderConfig
import app.overbay.swiftfox.features.icons.FaviconRepository
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.userscripts.UserscriptParser
import app.overbay.swiftfox.features.userscripts.UserscriptUrlMatcher
import app.overbay.swiftfox.features.webapps.WebAppDetector
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.tabs.WorkspaceTabResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger


internal fun BrowserViewModel.createSessionCallbacks(): SessionHostCallbacks = object : SessionHostCallbacks {
    override fun getHttpsOnlyEnabled(): Boolean = _uiState.value.settings.httpsOnlyMode

    override fun isHttpsBypassedForHost(tabId: String, host: String): Boolean {
        val state = _uiState.value
        val isPrivate = state.tabs.firstOrNull { it.id == tabId }?.isPrivate
            ?: state.activeTab?.isPrivate
            ?: state.isPrivateView
        return effectiveSiteOverride(host, isPrivate)?.httpsOnlyBypass == true
    }

    override fun getExternalAppPolicy(tabId: String, host: String): ExternalAppLinkPolicy {
        val state = _uiState.value
        val isPrivate = state.tabs.firstOrNull { it.id == tabId }?.isPrivate
            ?: state.activeTab?.isPrivate
            ?: state.isPrivateView
        val raw = effectiveSiteOverride(host, isPrivate)?.externalAppPolicyOverride
        return raw?.let { runCatching { ExternalAppLinkPolicy.valueOf(it) }.getOrNull() }
            ?: state.settings.externalAppLinkPolicy
    }

    override fun isOpenedFromExternalApp(tabId: String): Boolean {
        return _uiState.value.tabs.firstOrNull { it.id == tabId }?.openedFromExternalApp == true
    }

    override fun shouldBlockNetworkRequest(
        tabId: String,
        requestUrl: String,
        pageUrl: String,
        headers: Map<String, String>
    ): Boolean {
        val state = _uiState.value
        if (!state.settings.adblockEnabled) return false
        val tabIsPrivate = state.tabs.firstOrNull { it.id == tabId }?.isPrivate == true
        val pageHost = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(pageUrl))
        return shouldBlockNetworkRequest(tabId, tabIsPrivate, requestUrl, pageUrl, pageHost, headers)
    }

    override fun shouldBlockNetworkRequest(
        tabId: String,
        isPrivate: Boolean,
        requestUrl: String,
        pageUrl: String,
        cachedPageHost: String,
        headers: Map<String, String>
    ): Boolean = checkNetworkRequest(tabId, isPrivate, requestUrl, pageUrl, cachedPageHost, headers).blocked

    override fun checkNetworkRequest(
        tabId: String,
        isPrivate: Boolean,
        requestUrl: String,
        pageUrl: String,
        cachedPageHost: String,
        headers: Map<String, String>
    ): NetworkBlockResult {
        val state = _uiState.value
        if (!state.settings.adblockEnabled) return NetworkBlockResult.ALLOWED
        val siteDisabled = if (cachedPageHost.isEmpty()) {
            false
        } else if (isPrivate) {
            (state.privateSiteOverrides[cachedPageHost] ?: state.siteOverrides[cachedPageHost])?.adblockDisabled == true
        } else {
            state.siteOverrides[cachedPageHost]?.adblockDisabled == true
        }
        val result = app.sessionEngineCoordinator.checkNetworkRequest(
            requestUrl = requestUrl,
            pageUrl = pageUrl,
            headers = headers,
            globalEnabled = true,
            siteDisabled = siteDisabled
        )
        if (result.blocked) {
            val newTotal = blockedCountByTab
                .computeIfAbsent(tabId) { AtomicInteger(0) }
                .incrementAndGet()
            if (state.activeTabId == tabId &&
                (state.activeOverlay == BrowserOverlay.SETTINGS || state.isShieldSheetOpen)
            ) {
                scheduleActiveBlockedCountFlush()
            } else if (state.activeTabId == tabId && newTotal == 1) {
                _activeTabBlockedCount.value = 1
            }
        }
        return result
    }

    override fun onPageStarted(
        tabId: String,
        url: String,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        val currentTab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (url == OmniboxEngine.NEW_TAB_URL && pool.getExisting(tabId)?.isDestroyed != false) return
        ScriptInjector.extractOrigin(url)?.let { origin ->
            pool.getExisting(tabId)?.rotateTokensForOrigin(origin)
        }
        val isSameUrl = currentTab.url == url
        if (!isSameUrl) {
            app.userscriptBridge.cancelCallsForTab(tabId)
        }
        if (currentTab.isPrivate) {
            val prevScope = FaviconRepository.privateScopeKey(currentTab.url)
            val nextScope = FaviconRepository.privateScopeKey(url)
            if (prevScope != nextScope) {
                app.faviconRepository.clearPrivateTabIcon(tabId)
            }
        }
        blockedCountByTab.remove(tabId)
        progressByTab[tabId] = 12
        cosmeticExceptionsByTab.remove(tabId)
        spaCheckJobByTab.remove(tabId)?.cancel()
        pageStartedInjectJobByTab.remove(tabId)?.cancel()
        pageFinishedInjectJobByTab.remove(tabId)?.cancel()
        loadErrorDiagJobByTab.remove(tabId)?.cancel()
        if (!isSameUrl && activeMediaTabId == tabId) {
            handoffOrStopMediaService(tabId)
        }
        updateTab(tabId) { tab ->
            tab.copy(
                url = url,
                isLoading = true,
                progress = 12,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                isPlayingMedia = if (isSameUrl) tab.isPlayingMedia else false,
                isPlayingVideo = if (isSameUrl) tab.isPlayingVideo else false,
                isReaderAvailable = false,
                isPwaInstallAvailable = false,
                darkReaderSkippedNative = false,
                loadError = null
            )
        }
        val snap = _uiState.value
        val clearSsl = snap.sslErrorPrompt?.tabId == tabId
        val clearAuth = snap.httpAuthPrompt?.tabId == tabId
        val clearJs = snap.jsDialogPrompt?.tabId == tabId
        if (clearSsl) {
            runCatching { snap.sslErrorPrompt?.handler?.cancel() }
        }
        if (clearAuth) {
            runCatching { snap.httpAuthPrompt?.handler?.cancel() }
        }
        if (clearJs) {
            snap.jsDialogPrompt?.dismissSilently()
        }
        _uiState.update { s ->
            val clearSslState = s.sslErrorPrompt?.tabId == tabId
            val clearAuthState = s.httpAuthPrompt?.tabId == tabId
            val clearJsState = s.jsDialogPrompt?.tabId == tabId
            if (tabId in s.pwaCandidatesByTab || clearSslState || clearAuthState || clearJsState) {
                s.copy(
                    pwaCandidatesByTab = s.pwaCandidatesByTab - tabId,
                    sslErrorPrompt = if (clearSslState) null else s.sslErrorPrompt,
                    httpAuthPrompt = if (clearAuthState) null else s.httpAuthPrompt,
                    jsDialogPrompt = if (clearJsState) null else s.jsDialogPrompt
                )
            } else {
                s
            }
        }
        if (_uiState.value.activeTabId == tabId) {
            _activeTabProgress.value = 12
            _activeTabBlockedCount.value = 0
            readerExtractJob?.cancel()
            readerExtractJob = null
            pool.getExisting(tabId)?.clearFindMatches()
            val pendingPerm = _uiState.value.permissionPrompt
            if (pendingPerm != null && pendingPerm.tabId == tabId) {
                denyPromptSilently(pendingPerm)
            }
            _uiState.update { s ->
                s.copy(
                    zapper = ZapperUiState(),
                    readerArticle = null,
                    isReaderLoading = false,
                    findInPage = FindInPageState(),
                    isShieldSheetOpen = false,
                    isSiteRulesOpen = false,
                    contextMenuHit = null,
                    installSheetCandidate = null,
                    externalAppPrompt = if (s.externalAppPrompt?.tabId == tabId) null else s.externalAppPrompt,
                    httpsErrorPrompt = if (s.httpsErrorPrompt?.tabId == tabId) null else s.httpsErrorPrompt,
                    permissionPrompt = if (s.permissionPrompt?.tabId == tabId) null else s.permissionPrompt
                )
            }
        }
        val isHttpNavigation = url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        // HTTP(S) navigations apply WebView surface/darkening and origin-guarded Dark Reader
        // immediately next in onInjectOnPageStarted; skip redundant unguarded injection here.
        applyResolvedSettingsToTab(
            tabId = tabId,
            reloadIfModeChanged = false,
            updateWebDark = !isHttpNavigation,
            applyIfWebDarkDirty = !isHttpNavigation
        )
    }

    override fun onInjectOnPageStarted(tabId: String, url: String) {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return
        val session = pool.getExisting(tabId) ?: return
        val state = _uiState.value
        val tabIsPrivate = state.tabs.firstOrNull { it.id == tabId }?.isPrivate ?: session.isPrivate
        val normalizedHost = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(url))
        val expectedOrigin = ScriptInjector.extractOrigin(url) ?: return
        val siteOverride = effectiveSiteOverride(normalizedHost, tabIsPrivate)
        val siteAdblockDisabled = siteOverride?.adblockDisabled == true
        val darkState = DarkReaderConfig.resolve(
            settings = state.settings,
            siteOverride = siteOverride,
            isChromeDark = isChromeDark()
        )
        val tokens = session.rotateTokensForOrigin(expectedOrigin)
        session.webDarkDirty = false
        val (isDarkSurface, isAmoledSurface) = resolveWebSurfaceDarkColors(darkState)
        session.applySurfaceBackground(isDarkSurface, isAmoledSurface)
        ScriptInjector.injectDarkReaderOnPageStarted(
            webView = session.webView,
            expectedOrigin = expectedOrigin,
            tokens = tokens,
            darkState = darkState,
            darkReaderInjector = app.darkReaderInjector,
            isDestroyed = { session.isDestroyed }
        )
        pageStartedInjectJobByTab.remove(tabId)?.cancel()
        pageStartedInjectJobByTab[tabId] = viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            val persistedZapped = if (normalizedHost.isNotBlank()) {
                enabledZappedRulesByHost[normalizedHost].orEmpty()
            } else {
                emptyList()
            }
            val zappedRules = if (tabIsPrivate && normalizedHost.isNotBlank()) {
                persistedZapped + _uiState.value.privateZappedRules[normalizedHost].orEmpty().filter { it.enabled }
            } else {
                persistedZapped
            }
            val payload = app.sessionEngineCoordinator.preparePageStartedPayload(
                url = url,
                tokens = tokens,
                settings = state.settings,
                siteAdblockDisabled = siteAdblockDisabled,
                zappedRules = zappedRules,
                mergePrivateStorage = { list ->
                    if (tabIsPrivate) mergePrivateUserscriptStorage(list) else list
                }
            )
            cosmeticExceptionsByTab[tabId] = payload.cosmetic.exceptions.toSet()
            withContext(Dispatchers.Main) {
                if (session.isDestroyed) return@withContext
                // Do not run stale page-started injection after page-finished has already committed
                val liveUrl = session.webView.url.orEmpty()
                if (liveUrl.isNotBlank() && liveUrl != url) {
                    return@withContext
                }
                val skipRedundantDocStartRegistration = !tabIsPrivate && session.hasProactiveDocumentStartUserscripts
                session.updateDocumentStartScripts(
                    origin = expectedOrigin,
                    cosmeticCss = payload.cosmetic.css,
                    cosmeticScriptletJs = payload.cosmetic.injectedScript,
                    zappedCss = payload.zappedCss,
                    gmShimInitJs = if (skipRedundantDocStartRegistration) "" else payload.gmShimInitJs,
                    documentStartUserscriptSnippets = if (skipRedundantDocStartRegistration) {
                        emptyList()
                    } else {
                        payload.docStartSnippets
                    }
                )
                ScriptInjector.injectOnPageStarted(
                    webView = session.webView,
                    tokens = tokens,
                    cosmetic = payload.cosmetic,
                    zappedRules = payload.zappedRules,
                    zapperController = app.zapperController,
                    docStartUserscripts = payload.docStartUserscripts,
                    userscriptBridge = app.userscriptBridge,
                    skipIfClaimedRuntime = if (!tabIsPrivate) {
                        session.proactiveGmKey to session.proactiveGmToken
                    } else {
                        null
                    },
                    gmTokenOverride = if (session.hasProactiveDocumentStartUserscripts) {
                        session.proactiveGmToken
                    } else {
                        null
                    },
                    gmKeyOverride = if (session.hasProactiveDocumentStartUserscripts) {
                        session.proactiveGmKey
                    } else {
                        null
                    },
                    isDestroyed = { session.isDestroyed }
                )
            }
        }
    }

    override fun onPageFinished(
        tabId: String,
        url: String,
        title: String,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        if (_uiState.value.tabs.none { it.id == tabId }) return
        val cleanTitle = title.ifBlank { OmniboxEngine.extractHost(url).ifBlank { "New Tab" } }
        progressByTab[tabId] = 100
        if (_uiState.value.activeTabId == tabId) {
            _activeTabProgress.value = 100
        }
        val accessedAt = System.currentTimeMillis()
        val shouldBumpLastAccessed = _uiState.value.activeTabId == tabId || url.isNotBlank()
        updateTab(tabId) { tab ->
            tab.copy(
                url = url.ifBlank { tab.url },
                title = cleanTitle,
                isLoading = false,
                progress = 100,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                lastAccessedAt = if (shouldBumpLastAccessed && !tab.isUnloaded) accessedAt else tab.lastAccessedAt
            )
        }
        val updatedTab = _uiState.value.tabs.firstOrNull { it.id == tabId }
        if (updatedTab != null && !updatedTab.isPrivate && !updatedTab.isStartPage) {
            persistTab(updatedTab)
            if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                pool.getExisting(tabId)?.let { session ->
                    val now = System.currentTimeMillis()
                    val lastFlush = lastCookieFlushMsByProfile[session.profileName] ?: 0L
                    if (now - lastFlush >= 2_000L) {
                        lastCookieFlushMsByProfile[session.profileName] = now
                        session.flushCookies()
                    }
                }
            }
            if (lastRecordedHistoryUrlByTab[tabId] != updatedTab.url) {
                lastRecordedHistoryUrlByTab[tabId] = updatedTab.url
                lastRecordedHistoryTitleByTab[tabId] = updatedTab.title
                recordHistory(updatedTab.url, updatedTab.title)
            } else if (title.isNotBlank()) {
                maybeUpdateRecordedHistoryTitle(tabId, updatedTab.url, cleanTitle)
            }
        }
    }

    override fun onInjectOnPageFinished(tabId: String, url: String) {
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) return
        val session = pool.getExisting(tabId) ?: return
        val state = _uiState.value
        val tabIsPrivate = state.tabs.firstOrNull { it.id == tabId }?.isPrivate ?: session.isPrivate
        val normalizedHost = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(url))
        val expectedOrigin = ScriptInjector.extractOrigin(url) ?: return
        val siteOverride = effectiveSiteOverride(normalizedHost, tabIsPrivate)
        val siteAdblockDisabled = siteOverride?.adblockDisabled == true
        val runGenericScan = state.settings.adblockEnabled &&
            state.settings.adblockCosmeticEnabled &&
            !siteAdblockDisabled
        val darkState = DarkReaderConfig.resolve(
            settings = state.settings,
            siteOverride = siteOverride,
            isChromeDark = isChromeDark()
        )
        val tokens = session.rotateTokensForOrigin(expectedOrigin)
        // Apply/confirm Dark Reader immediately on Main without waiting on Adblock/Room I/O
        ScriptInjector.injectDarkReaderFastOrFull(
            webView = session.webView,
            tokens = tokens,
            darkState = darkState,
            darkReaderInjector = app.darkReaderInjector,
            isDestroyed = { session.isDestroyed }
        )
        // Cancel any still-pending page-started injection so it cannot wipe generic cosmetic CSS after page-finished
        pageStartedInjectJobByTab.remove(tabId)?.cancel()
        pageFinishedInjectJobByTab.remove(tabId)?.cancel()
        pageFinishedInjectJobByTab[tabId] = viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            val persistedZapped = if (normalizedHost.isNotBlank()) {
                enabledZappedRulesByHost[normalizedHost].orEmpty()
            } else {
                emptyList()
            }
            val zappedRules = if (tabIsPrivate && normalizedHost.isNotBlank()) {
                persistedZapped + _uiState.value.privateZappedRules[normalizedHost].orEmpty().filter { it.enabled }
            } else {
                persistedZapped
            }
            val payload = app.sessionEngineCoordinator.preparePageFinishedPayload(
                url = url,
                settings = state.settings,
                siteAdblockDisabled = siteAdblockDisabled,
                zappedRules = zappedRules,
                mergePrivateStorage = { list ->
                    if (tabIsPrivate) mergePrivateUserscriptStorage(list) else list
                }
            )
            cosmeticExceptionsByTab[tabId] = payload.cosmetic.exceptions.toSet()
            withContext(Dispatchers.Main) {
                if (session.isDestroyed) return@withContext
                val liveUrl = session.webView.url.orEmpty()
                if (liveUrl.isNotBlank() && liveUrl != url) {
                    return@withContext
                }
                ScriptInjector.injectOnPageFinished(
                    webView = session.webView,
                    tokens = tokens,
                    cosmetic = payload.cosmetic,
                    runGenericCosmeticScan = runGenericScan,
                    zappedRules = payload.zappedRules,
                    zapperController = app.zapperController,
                    docEndUserscripts = payload.docEndUserscripts,
                    docIdleUserscripts = payload.docIdleUserscripts,
                    userscriptBridge = app.userscriptBridge,
                    gmTokenOverride = if (session.hasProactiveDocumentStartUserscripts) {
                        session.proactiveGmToken
                    } else {
                        null
                    },
                    gmKeyOverride = if (session.hasProactiveDocumentStartUserscripts) {
                        session.proactiveGmKey
                    } else {
                        null
                    },
                    isDestroyed = { session.isDestroyed }
                )
                session.evaluateJavascript(app.readerExtractor.buildCheckReadableScript()) { raw ->
                    if (session.isDestroyed) return@evaluateJavascript
                    val nowUrl = session.webView.url.orEmpty()
                    if (nowUrl.isNotBlank() && nowUrl != url) {
                        return@evaluateJavascript
                    }
                    val readable = raw?.trim().equals("true", ignoreCase = true)
                    updateTab(tabId) { it.copy(isReaderAvailable = readable) }
                }
                if (!tabIsPrivate) {
                    session.evaluateJavascript(
                        WebAppDetector.buildInspectPageScript(tokens.pwaToken, expectedOrigin)
                    )
                }
            }
        }
    }

    override fun onVisitedHistoryUpdated(
        tabId: String,
        url: String,
        canGoBack: Boolean,
        canGoForward: Boolean
    ) {
        val existingTab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val urlChanged = existingTab.url != url
        ScriptInjector.extractOrigin(url)?.let { origin ->
            pool.getExisting(tabId)?.rotateTokensForOrigin(origin)
        }
        val accessedAt = System.currentTimeMillis()
        updateTab(tabId) { tab ->
            tab.copy(
                url = url,
                canGoBack = canGoBack,
                canGoForward = canGoForward,
                lastAccessedAt = if (urlChanged && !tab.isUnloaded) accessedAt else tab.lastAccessedAt
            )
        }
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val isHttp = url.startsWith("http://", ignoreCase = true) ||
            url.startsWith("https://", ignoreCase = true)
        // Only record SPA route transitions here (when page isn't actively loading);
        // full document navigations record cleanly in onPageFinished once redirects settle and title is known.
        if (!tab.isPrivate && !tab.isStartPage && isHttp && !tab.isLoading && urlChanged &&
            lastRecordedHistoryUrlByTab[tabId] != url
        ) {
            val safeTitle = tab.title
                .takeUnless { it.isBlank() || it.equals("New Tab", ignoreCase = true) }
                ?: OmniboxEngine.extractHost(url).ifBlank { url }
            lastRecordedHistoryUrlByTab[tabId] = url
            lastRecordedHistoryTitleByTab[tabId] = safeTitle
            persistTab(tab)
            recordHistory(url, safeTitle)
        }
        // Client-side SPA route transition: refresh Reader availability and route-matched userscripts
        if (urlChanged && isHttp && !tab.isLoading) {
            scheduleSpaNavigationRefresh(tabId, url)
        }
    }

    override fun onProgressChanged(tabId: String, progress: Int) {
        progressByTab[tabId] = progress
        if (_uiState.value.activeTabId == tabId) {
            _activeTabProgress.value = progress
        }
        val nowLoading = progress in 1..99
        val currentTab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (currentTab.isLoading != nowLoading) {
            updateTab(tabId) { tab ->
                tab.copy(progress = progress, isLoading = nowLoading)
            }
        }
    }

    override fun onTitleChanged(tabId: String, title: String) {
        updateTab(tabId) { tab -> tab.copy(title = title) }
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (!tab.isPrivate && !tab.isStartPage && title.isNotBlank() &&
            lastRecordedHistoryUrlByTab[tabId] == tab.url
        ) {
            maybeUpdateRecordedHistoryTitle(tabId, tab.url, title)
        }
    }

    override fun onFaviconReceived(tabId: String, url: String?, icon: android.graphics.Bitmap) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val targetUrl = url?.takeIf { it.isNotBlank() } ?: tab.url
        if (targetUrl.isBlank() || targetUrl == OmniboxEngine.NEW_TAB_URL) return
        viewModelScope.launch {
            app.faviconRepository.recordWebViewFavicon(
                url = targetUrl,
                bitmap = icon,
                isPrivate = tab.isPrivate,
                tabId = tabId,
                aliasUrl = tab.pinnedUrl
            )
        }
    }

    override fun onShowCustomView(view: View, callback: WebChromeClient.CustomViewCallback) {
        _uiState.update { it.copy(isFullscreenVideo = true, isFoldedSidebarOpen = false) }
        onShowFullscreenViewBridge?.invoke(view, callback)
    }

    override fun onHideCustomView() {
        _uiState.update { it.copy(isFullscreenVideo = false) }
        onHideFullscreenViewBridge?.invoke()
    }

    override fun onShowFileChooser(
        filePathCallback: ValueCallback<Array<Uri>>,
        chooserIntent: Intent
    ): Boolean {
        return onShowFileChooserBridge?.invoke(filePathCallback, chooserIntent) ?: false
    }

    override fun onPermissionRequested(tabId: String, prompt: SitePermissionPrompt) {
        val normalizedHost = OmniboxEngine.normalizeHost(prompt.host)
        val normalizedPrompt = prompt.copy(tabId = tabId, host = normalizedHost)
        if (_uiState.value.activeTabId != tabId) {
            denyPromptSilently(normalizedPrompt)
            return
        }
        val isPrivate = _uiState.value.tabs.firstOrNull { it.id == tabId }?.isPrivate == true
        val saved = effectiveSiteOverride(normalizedHost, isPrivate)
        val decision = app.sessionEngineCoordinator.resolvePermissionPolicyDecision(normalizedPrompt, saved)
        if (decision != null) {
            if (decision) {
                grantPermissionWithRuntimeCheck(normalizedPrompt, rememberForSite = false)
            } else if (normalizedPrompt.isGeolocation) {
                normalizedPrompt.geoCallback?.invoke(normalizedPrompt.geoOrigin, false, false)
            } else {
                normalizedPrompt.webRequest?.deny()
            }
            return
        }
        // Deny any superseded pending prompt so WebView never leaks a hanging callback
        _uiState.value.permissionPrompt?.let { previous ->
            denyPromptSilently(previous)
        }
        _uiState.update { it.copy(permissionPrompt = normalizedPrompt) }
    }

    override fun onPermissionRequestCanceled(
        tabId: String,
        webRequest: PermissionRequest?,
        isGeolocation: Boolean
    ) {
        _uiState.update { state ->
            val current = state.permissionPrompt ?: return@update state
            if (current.tabId.isNotEmpty() && current.tabId != tabId) return@update state
            val matches = if (isGeolocation) {
                current.isGeolocation
            } else {
                webRequest == null || current.webRequest === webRequest
            }
            if (matches) state.copy(permissionPrompt = null) else state
        }
    }

    override fun onOpenNewWindow(parentTabId: String, resultMsg: Message?): Boolean {
        val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
        val snapshot = _uiState.value
        val parent = snapshot.tabs.firstOrNull { it.id == parentTabId }
        val popupIsPrivate = parent?.isPrivate ?: snapshot.isPrivateView
        val newTab = createTab(
            url = OmniboxEngine.NEW_TAB_URL,
            isPrivate = popupIsPrivate,
            spaceId = WorkspaceTabResolver.resolveChildTabSpaceId(
                parentSpaceId = parent?.spaceId,
                activeSpaceId = snapshot.activeSpaceId
            ),
            selectImmediately = true,
            isPopupWindow = true,
            parentTabId = parentTabId
        )
        // TabSessionPool binds the active Activity context via MutableContextWrapper
        val session = ensureSession(newTab, app)
        transport.webView = session.webView
        resultMsg.sendToTarget()
        return true
    }

    override fun onCloseWindow(tabId: String) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.isPopupWindow) {
            closeTab(tabId)
        }
    }

    override fun onExternalAppPrompt(prompt: ExternalAppPrompt) {
        if (prompt.tabId.isNotEmpty() && _uiState.value.activeTabId != prompt.tabId) return
        _uiState.update { it.copy(externalAppPrompt = prompt) }
    }

    override fun onLaunchExternalIntent(intent: Intent): Boolean {
        return onLaunchExternalIntentBridge?.invoke(intent) ?: false
    }

    override fun onHttpsOnlyFailure(prompt: HttpsUpgradeErrorPrompt) {
        if (prompt.tabId.isNotEmpty() && _uiState.value.activeTabId != prompt.tabId) return
        _uiState.update { it.copy(httpsErrorPrompt = prompt) }
    }

    override fun onSslErrorPrompt(prompt: SslErrorPrompt) {
        if (_uiState.value.activeTabId != prompt.tabId) {
            runCatching { prompt.handler.cancel() }
            return
        }
        _uiState.value.sslErrorPrompt?.let { prev ->
            if (prev.handler !== prompt.handler) runCatching { prev.handler.cancel() }
        }
        _uiState.update { it.copy(sslErrorPrompt = prompt) }
    }

    override fun onHttpAuthPrompt(prompt: HttpAuthPrompt) {
        if (_uiState.value.activeTabId != prompt.tabId) {
            runCatching { prompt.handler.cancel() }
            return
        }
        _uiState.value.httpAuthPrompt?.let { prev ->
            if (prev.handler !== prompt.handler) runCatching { prev.handler.cancel() }
        }
        _uiState.update { it.copy(httpAuthPrompt = prompt) }
    }

    override fun onClientCertRequest(request: android.webkit.ClientCertRequest) {
        val bridge = onClientCertRequestBridge
        if (bridge != null) {
            bridge(request)
        } else {
            request.ignore()
        }
    }

    override fun onJsDialogPrompt(prompt: JsDialogPrompt) {
        if (_uiState.value.activeTabId != prompt.tabId) {
            prompt.dismissSilently()
            return
        }
        _uiState.value.jsDialogPrompt?.dismissSilently()
        _uiState.update { it.copy(jsDialogPrompt = prompt) }
    }

    override fun onMainFrameLoadError(
        tabId: String,
        url: String,
        errorCode: Int,
        description: String
    ) {
        val targetTab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        val host = OmniboxEngine.extractHost(url)
        val initialError = MainFrameLoadError(
            url = url,
            host = host,
            description = description.ifBlank { "Connection error ($errorCode)" }
        )
        progressByTab[tabId] = 0
        if (_uiState.value.activeTabId == tabId) {
            _activeTabProgress.value = 0
        }
        updateTab(tabId) { tab ->
            tab.copy(isLoading = false, progress = 0, loadError = initialError)
        }
        loadErrorDiagJobByTab.remove(tabId)?.cancel()
        loadErrorDiagJobByTab[tabId] = viewModelScope.launch(ioExceptionHandler) {
            val result = NetworkErrorDiagnostics.diagnose(
                url = url,
                description = initialError.description,
                baseClient = app.httpClient,
                runDirectProbe = !targetTab.isPrivate,
                isPrivate = targetTab.isPrivate,
                hasInternetConnectivity = NetworkErrorDiagnostics.isNetworkConnected(app)
            )
            updateTab(tabId) { tab ->
                val current = tab.loadError
                if (current == null || current.url != url) {
                    tab
                } else {
                    tab.copy(
                        loadError = current.copy(
                            resolvedIps = result.resolvedIps,
                            hasSinkholeOrLoopbackIp = result.hasSinkholeOrLoopbackIp,
                            directProbeSummary = result.directProbeSummary
                        )
                    )
                }
            }
        }
    }

    override fun onRenderProcessGone(tabId: String, didCrash: Boolean) {
        viewModelScope.launch(Dispatchers.Main) {
            pool.evictCrashedSession(tabId, didCrash = didCrash)
            app.userscriptBridge.cancelCallsForTab(tabId)
            progressByTab[tabId] = 0
            pageStartedInjectJobByTab.remove(tabId)?.cancel()
            pageFinishedInjectJobByTab.remove(tabId)?.cancel()
            spaCheckJobByTab.remove(tabId)?.cancel()
            loadErrorDiagJobByTab.remove(tabId)?.cancel()
            val wasActive = _uiState.value.activeTabId == tabId
            if (wasActive) {
                _activeTabProgress.value = 0
                readerExtractJob?.cancel()
                readerExtractJob = null
                readerRequestCounter.incrementAndGet()
                if (_uiState.value.isFullscreenVideo) {
                    onHideFullscreenViewBridge?.invoke()
                }
            }
            cancelTabSecurityPrompts(tabIds = setOf(tabId), clearAll = wasActive)
            _uiState.update { state ->
                state.copy(
                    tabs = state.tabs.map { tab ->
                        if (tab.id == tabId) {
                            tab.copy(
                                isLoading = false,
                                progress = 0,
                                isPlayingMedia = false,
                                isPlayingVideo = false,
                                sessionRevision = tab.sessionRevision + 1
                            )
                        } else {
                            tab
                        }
                    },
                    zapper = if (wasActive) ZapperUiState() else state.zapper,
                    findInPage = if (wasActive) FindInPageState() else state.findInPage,
                    readerArticle = if (wasActive) null else state.readerArticle,
                    isReaderLoading = if (wasActive) false else state.isReaderLoading,
                    isFullscreenVideo = if (wasActive) false else state.isFullscreenVideo,
                    isShieldSheetOpen = if (wasActive) false else state.isShieldSheetOpen,
                    isSiteRulesOpen = if (wasActive) false else state.isSiteRulesOpen,
                    contextMenuHit = if (wasActive) null else state.contextMenuHit,
                    installSheetCandidate = if (wasActive) null else state.installSheetCandidate,
                    permissionPrompt = if (state.permissionPrompt?.tabId == tabId || wasActive) null else state.permissionPrompt,
                    externalAppPrompt = if (state.externalAppPrompt?.tabId == tabId || wasActive) null else state.externalAppPrompt,
                    httpsErrorPrompt = if (state.httpsErrorPrompt?.tabId == tabId || wasActive) null else state.httpsErrorPrompt,
                    sslErrorPrompt = if (state.sslErrorPrompt?.tabId == tabId || wasActive) null else state.sslErrorPrompt,
                    httpAuthPrompt = if (state.httpAuthPrompt?.tabId == tabId || wasActive) null else state.httpAuthPrompt,
                    jsDialogPrompt = if (state.jsDialogPrompt?.tabId == tabId || wasActive) null else state.jsDialogPrompt
                )
            }
            if (activeMediaTabId == tabId) {
                handoffOrStopMediaService(tabId)
            }
            if (wasActive) {
                showSnackbar(
                    if (didCrash) "Recovered tab after renderer reset" else "Reloaded tab to free memory"
                )
            }
        }
    }

    override fun onDownloadRequested(
        tabId: String,
        url: String,
        userAgent: String,
        contentDisposition: String?,
        mimeType: String?,
        profileName: String,
        isPrivate: Boolean
    ) {
        viewModelScope.launch {
            val pageUrl = _uiState.value.tabs.firstOrNull { it.id == tabId }?.url
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
            val result = app.downloadCoordinator.enqueueHttpDownload(
                url = url,
                userAgent = userAgent,
                contentDisposition = contentDisposition,
                mimeType = mimeType,
                profileName = profileName,
                isPrivate = isPrivate,
                refererUrl = pageUrl,
                onIsolatedResult = { isolated ->
                    isolated.onSuccess { done ->
                        showSnackbar("Saved ${done.fileName} to Downloads")
                    }.onFailure { err ->
                        showSnackbar("Download failed: ${err.message ?: "unknown error"}")
                    }
                }
            )
            result.onSuccess { rec ->
                showSnackbar("Downloading ${rec.fileName}")
            }.onFailure { err ->
                showSnackbar("Download failed: ${err.message ?: "unknown error"}")
            }
        }
    }

    override fun onBlobDownloadReady(
        tabId: String,
        fileName: String,
        mimeType: String,
        base64Data: String,
        sourceUrl: String,
        isPrivate: Boolean
    ) {
        viewModelScope.launch {
            val result = app.downloadCoordinator.saveBase64Blob(
                fileName = fileName,
                mimeType = mimeType,
                base64Payload = base64Data,
                sourceUrl = sourceUrl,
                isPrivate = isPrivate
            )
            result.onSuccess { rec ->
                showSnackbar("Saved ${rec.fileName} to Downloads")
            }.onFailure { err ->
                showSnackbar("Could not save file: ${err.message ?: "error"}")
            }
        }
    }

    override fun onBlobFileReady(
        tabId: String,
        fileName: String,
        mimeType: String,
        tempFile: java.io.File,
        sourceUrl: String,
        isPrivate: Boolean
    ) {
        viewModelScope.launch {
            val result = app.downloadCoordinator.saveTempBlobFile(
                fileName = fileName,
                mimeType = mimeType,
                tempFile = tempFile,
                sourceUrl = sourceUrl,
                isPrivate = isPrivate
            )
            result.onSuccess { rec ->
                showSnackbar("Saved ${rec.fileName} to Downloads")
            }.onFailure { err ->
                showSnackbar("Could not save file: ${err.message ?: "error"}")
            }
        }
    }

    override fun onBlobDownloadFailed(tabId: String, message: String) {
        showSnackbar(message)
    }

    override fun onMediaPlaybackStateChanged(
        tabId: String,
        isPlaying: Boolean,
        hasVideo: Boolean,
        title: String
    ) {
        viewModelScope.launch(Dispatchers.Main) {
            val now = System.currentTimeMillis()
            updateTab(tabId) {
                val stoppedPlaying = it.isPlayingMedia && !isPlaying
                it.copy(
                    isPlayingMedia = isPlaying,
                    isPlayingVideo = isPlaying && hasVideo,
                    lastAccessedAt = if (stoppedPlaying) now else it.lastAccessedAt
                )
            }
            val tab = _uiState.value.tabs.firstOrNull { it.id == tabId }
            if (!isPlaying && tab != null && !tab.isPrivate && !tab.isUnloaded) {
                persistTab(tab)
            }
            if (isPlaying && _uiState.value.settings.backgroundMediaEnabled) {
                maybeRequestNotificationPermissionOnce()
                activeMediaTabId = tabId
                BackgroundMediaService.claimPlayback(
                    owner = this@createSessionCallbacks,
                    context = app,
                    controller = createMediaCommandController(tabId),
                    title = title.ifBlank { tab?.title ?: "Media playback" },
                    host = tab?.displayHost.orEmpty().ifBlank { "Swiftfox" },
                    isPlaying = true,
                    isPrivate = tab?.isPrivate == true
                )
            } else if (!isPlaying && activeMediaTabId == tabId) {
                val otherPlaying = _uiState.value.tabs.firstOrNull { it.id != tabId && it.isPlayingMedia }
                if (otherPlaying != null && _uiState.value.settings.backgroundMediaEnabled) {
                    activeMediaTabId = otherPlaying.id
                    BackgroundMediaService.claimPlayback(
                        owner = this@createSessionCallbacks,
                        context = app,
                        controller = createMediaCommandController(otherPlaying.id),
                        title = otherPlaying.title.ifBlank { "Media playback" },
                        host = otherPlaying.displayHost.ifBlank { "Swiftfox" },
                        isPlaying = true,
                        isPrivate = otherPlaying.isPrivate
                    )
                } else if (_uiState.value.settings.backgroundMediaEnabled) {
                    // Keep notification alive in paused state so user can tap Play to resume
                    BackgroundMediaService.updatePlaybackIfOwner(
                        owner = this@createSessionCallbacks,
                        context = app,
                        title = title.ifBlank { tab?.title ?: "Media playback" },
                        host = tab?.displayHost.orEmpty().ifBlank { "Swiftfox" },
                        isPlaying = false,
                        isPrivate = tab?.isPrivate == true
                    )
                } else {
                    activeMediaTabId = null
                    BackgroundMediaService.releasePlaybackOwner(
                        owner = this@createSessionCallbacks,
                        context = app,
                        stopService = true
                    )
                }
            }
        }
    }

    override fun onFindMatchesUpdated(tabId: String, activeMatchOrdinal: Int, numberOfMatches: Int) {
        if (_uiState.value.activeTabId == tabId) {
            _uiState.update { state ->
                state.copy(
                    findInPage = state.findInPage.copy(
                        activeMatchOrdinal = activeMatchOrdinal,
                        totalMatches = numberOfMatches
                    )
                )
            }
        }
    }

    override fun onContextMenuLongPress(tabId: String, hit: ContextMenuHit) {
        if (_uiState.value.activeTabId == tabId) {
            _uiState.update { it.copy(contextMenuHit = hit) }
        }
    }

    override fun onDomFaviconsDiscovered(tabId: String, pageUrl: String, iconUrls: List<String>) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        app.faviconRepository.recordDiscoveredDomIconUrls(
            pageUrl = pageUrl,
            iconUrls = iconUrls,
            isPrivate = tab.isPrivate
        )
    }

    override fun onZapperSelectionChanged(tabId: String, json: String) {
        val event = app.zapperController.parseSelectionEvent(json) ?: return
        viewModelScope.launch(Dispatchers.Main) {
            val stateSnapshot = _uiState.value
            if (!stateSnapshot.zapper.isActive || stateSnapshot.activeTabId != tabId) return@launch
            _uiState.update { state ->
                state.copy(
                    zapper = state.zapper.copy(
                        isActive = true,
                        selectedSelector = event.selector,
                        selectedSummary = event.summary,
                        scopeDepth = event.scopeDepth,
                        maxScopeDepth = event.maxScopeDepth,
                        matchCount = event.matchCount,
                        selectedViewportCenterY = event.viewportCenterY,
                        isPreviewing = event.isPreviewing
                    )
                )
            }
        }
    }

    override fun onZapperTemporaryZap(tabId: String, json: String) {
        val event = app.zapperController.parseTemporaryZapEvent(json) ?: return
        viewModelScope.launch(Dispatchers.Main) {
            val stateSnapshot = _uiState.value
            if (!stateSnapshot.zapper.isActive || stateSnapshot.activeTabId != tabId) return@launch
            _uiState.update { state ->
                state.copy(
                    zapper = state.zapper.copy(
                        selectedSelector = null,
                        selectedSummary = "",
                        scopeDepth = 0,
                        maxScopeDepth = 0,
                        matchCount = 0,
                        isPreviewing = false,
                        temporaryZapCount = event.temporaryZapCount,
                        lastTemporaryZapSummary = event.summary,
                        lastStatusMessage = "Hid ${event.summary.ifBlank { "element" }}"
                    )
                )
            }
        }
    }

    override fun onZapperUndoTemporaryZap(tabId: String, json: String) {
        val count = app.zapperController.parseUndoCount(json)
        viewModelScope.launch(Dispatchers.Main) {
            val stateSnapshot = _uiState.value
            if (!stateSnapshot.zapper.isActive || stateSnapshot.activeTabId != tabId) return@launch
            _uiState.update { state ->
                state.copy(
                    zapper = state.zapper.copy(
                        temporaryZapCount = count,
                        lastTemporaryZapSummary = if (count == 0) null else state.zapper.lastTemporaryZapSummary,
                        lastStatusMessage = "Restored element"
                    )
                )
            }
        }
    }

    override fun onZapperPermanentRule(tabId: String, json: String) {
        val event = app.zapperController.parsePermanentRuleEvent(json) ?: return
        viewModelScope.launch(Dispatchers.Main) {
            val stateSnapshot = _uiState.value
            if (!stateSnapshot.zapper.isActive || stateSnapshot.activeTabId != tabId) return@launch
            val tab = stateSnapshot.tabs.firstOrNull { it.id == tabId } ?: return@launch
            val host = OmniboxEngine.normalizeHost(tab.displayHost)
            if (host.isBlank()) return@launch
            val blockedLabel = event.label.ifBlank { event.selector }
            if (tab.isPrivate) {
                val existing = stateSnapshot.privateZappedRules[host].orEmpty()
                val rule = ZappedRuleEntity(
                    id = "pzap_${UUID.randomUUID().toString().take(12)}",
                    host = host,
                    selector = event.selector,
                    label = event.label,
                    enabled = true
                )
                val updatedList = existing.filterNot { it.selector == event.selector } + rule
                _uiState.update { state ->
                    state.copy(
                        privateZappedRules = state.privateZappedRules + (host to updatedList),
                        zapper = state.zapper.copy(
                            selectedSelector = null,
                            selectedSummary = "",
                            scopeDepth = 0,
                            maxScopeDepth = 0,
                            matchCount = 0,
                            isPreviewing = false,
                            lastStatusMessage = "Blocked $blockedLabel (Private)"
                        ),
                        snackbarMessage = null
                    )
                }
                pool.clearAllDocumentStartScripts()
                refreshZappedCssForHost(host, isPrivateOnly = true)
                return@launch
            }

            withContext(Dispatchers.IO) {
                val existing = db.zappedRuleDao().getForHost(host)
                    .firstOrNull { it.selector == event.selector }
                val rule = if (existing != null) {
                    existing.copy(enabled = true, label = event.label.ifBlank { existing.label })
                } else {
                    ZappedRuleEntity(
                        id = "zap_${UUID.randomUUID().toString().take(12)}",
                        host = host,
                        selector = event.selector,
                        label = event.label,
                        enabled = true
                    )
                }
                db.zappedRuleDao().upsert(rule)
            }
            app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
            pool.clearAllDocumentStartScripts()
            refreshZappedCssForHost(host, isPrivateOnly = false)
            _uiState.update { state ->
                state.copy(
                    zapper = state.zapper.copy(
                        selectedSelector = null,
                        selectedSummary = "",
                        scopeDepth = 0,
                        maxScopeDepth = 0,
                        matchCount = 0,
                        isPreviewing = false,
                        lastStatusMessage = "Blocked $blockedLabel"
                    ),
                    snackbarMessage = null
                )
            }
        }
    }

    override fun onDarkReaderStatus(tabId: String, json: String) {
        val event = app.darkReaderInjector.parseStatusJson(json) ?: return
        viewModelScope.launch(Dispatchers.Main) {
            updateTab(tabId) { it.copy(darkReaderSkippedNative = event.skippedNativeDark) }
        }
    }

    override fun onCosmeticDomTokens(
        tabId: String,
        pageUrl: String,
        classesJson: String,
        idsJson: String
    ) {
        if (!pageUrl.startsWith("http://", ignoreCase = true) && !pageUrl.startsWith("https://", ignoreCase = true)) {
            return
        }
        if ((classesJson.isBlank() || classesJson == "[]") && (idsJson.isBlank() || idsJson == "[]")) {
            return
        }
        val state = _uiState.value
        if (!state.settings.adblockEnabled || !state.settings.adblockCosmeticEnabled) return
        val host = OmniboxEngine.extractHost(pageUrl)
        val tabIsPrivate = state.tabs.firstOrNull { it.id == tabId }?.isPrivate == true
        if (effectiveSiteOverride(host, tabIsPrivate)?.adblockDisabled == true) return
        val expectedOrigin = ScriptInjector.extractOrigin(pageUrl) ?: return

        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            val exceptions = cosmeticExceptionsByTab[tabId].orEmpty()
            val genericCss = app.adblockEngine.genericCosmeticCssFromJson(
                url = pageUrl,
                classesJson = classesJson,
                idsJson = idsJson,
                exceptions = exceptions,
                globalEnabled = state.settings.adblockEnabled,
                cosmeticEnabled = state.settings.adblockCosmeticEnabled,
                siteDisabled = false
            )
            if (genericCss.isBlank()) return@launch
            val appendJs = ScriptInjector.buildAppendGenericCosmeticCssScript(genericCss)
            withContext(Dispatchers.Main) {
                val session = pool.getExisting(tabId) ?: return@withContext
                if (session.isDestroyed) return@withContext
                val liveUrl = session.webView.url.orEmpty()
                if (liveUrl.isNotBlank() && ScriptInjector.extractOrigin(liveUrl) != expectedOrigin) {
                    return@withContext
                }
                session.evaluateJavascript(appendJs)
            }
        }
    }

    override fun onUserscriptSetValue(
        tabId: String,
        pageUrl: String,
        scriptId: String,
        key: String,
        valueJson: String
    ) {
        val isPrivate = _uiState.value.tabs.firstOrNull { it.id == tabId }?.isPrivate == true
        if (isPrivate) {
            if (scriptId.isBlank() || key.isEmpty() || key == "__proto__" ||
                key.length > 256 || valueJson.toByteArray(Charsets.UTF_8).size > 262_144
            ) {
                return
            }
            val sessionGen = privateSessionGeneration.get()
            viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
                val script = db.userscriptDao().getById(scriptId) ?: return@launch
                if (!script.enabled) return@launch
                val grants = UserscriptParser.decodeStringList(script.grantsJson)
                val allowedGrant = !grants.contains("none") &&
                    (grants.isEmpty() || grants.contains("GM_setValue") || grants.contains("GM.setValue"))
                if (!allowedGrant) return@launch
                val matches = UserscriptParser.decodeStringList(script.matchesJson)
                val excludes = UserscriptParser.decodeStringList(script.excludesJson)
                if (pageUrl.isBlank() || !UserscriptUrlMatcher.matches(pageUrl, matches, excludes)) return@launch
                // Verify private session is still open & same generation before writing
                if (privateSessionGeneration.get() != sessionGen ||
                    _uiState.value.tabs.none { it.isPrivate }
                ) {
                    return@launch
                }

                synchronized(privateUserscriptStorageLock) {
                    if (privateSessionGeneration.get() != sessionGen) return@synchronized
                    val map = privateUserscriptStorage.computeIfAbsent(scriptId) { ConcurrentHashMap() }
                    if (!map.containsKey(key) && map.size >= 100) return@synchronized
                    val totalOther = map.entries
                        .filter { it.key != key }
                        .sumOf { it.key.toByteArray(Charsets.UTF_8).size + it.value.toByteArray(Charsets.UTF_8).size }
                    val delta = key.toByteArray(Charsets.UTF_8).size + valueJson.toByteArray(Charsets.UTF_8).size
                    if (totalOther + delta <= 1024 * 1024) {
                        map[key] = valueJson
                        privateDeletedUserscriptKeys[scriptId]?.remove(key)
                    }
                }
            }
            return
        }
        app.userscriptBridge.handleSetValue(
            scriptId = scriptId,
            key = key,
            valueJson = valueJson,
            pageUrl = pageUrl
        )
    }

    override fun onUserscriptDeleteValue(
        tabId: String,
        pageUrl: String,
        scriptId: String,
        key: String
    ) {
        val isPrivate = _uiState.value.tabs.firstOrNull { it.id == tabId }?.isPrivate == true
        if (isPrivate) {
            if (scriptId.isBlank() || key.isEmpty() || key.length > 256) return
            val sessionGen = privateSessionGeneration.get()
            viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
                val script = db.userscriptDao().getById(scriptId) ?: return@launch
                if (!script.enabled) return@launch
                val grants = UserscriptParser.decodeStringList(script.grantsJson)
                val allowedGrant = !grants.contains("none") &&
                    (grants.isEmpty() || grants.contains("GM_deleteValue") || grants.contains("GM.deleteValue"))
                if (!allowedGrant) return@launch
                val matches = UserscriptParser.decodeStringList(script.matchesJson)
                val excludes = UserscriptParser.decodeStringList(script.excludesJson)
                if (pageUrl.isBlank() || !UserscriptUrlMatcher.matches(pageUrl, matches, excludes)) return@launch
                if (privateSessionGeneration.get() != sessionGen ||
                    _uiState.value.tabs.none { it.isPrivate }
                ) {
                    return@launch
                }
                synchronized(privateUserscriptStorageLock) {
                    if (privateSessionGeneration.get() != sessionGen) return@synchronized
                    privateUserscriptStorage[scriptId]?.remove(key)
                    // Tombstone so keys inherited from normal storage don't resurrect on reload
                    privateDeletedUserscriptKeys.computeIfAbsent(scriptId) { ConcurrentHashMap.newKeySet() }.add(key)
                }
            }
            return
        }
        app.userscriptBridge.handleDeleteValue(
            scriptId = scriptId,
            key = key,
            pageUrl = pageUrl
        )
    }

    override fun onUserscriptXmlHttpRequest(
        tabId: String,
        pageUrl: String,
        scriptId: String,
        reqId: String,
        requestJson: String,
        isProactiveRuntime: Boolean
    ) {
        val session = pool.getExisting(tabId) ?: return
        if (session.isDestroyed) return
        val originAtRequest = ScriptInjector.extractOrigin(pageUrl)
        val tokens = session.tokens
        val targetToken = if (isProactiveRuntime) session.proactiveGmToken else tokens.gmToken
        val targetRuntimeKey = if (isProactiveRuntime) session.proactiveGmKey else tokens.gmKey
        app.userscriptBridge.handleXmlHttpRequest(
            scriptId = scriptId,
            reqId = reqId,
            requestJson = requestJson,
            pageUrl = pageUrl,
            bridgeToken = targetToken,
            tabId = tabId,
            runtimeKey = targetRuntimeKey,
            isPrivate = session.isPrivate,
            profileName = session.profileName
        ) { callbackJs ->
            val liveSession = pool.getExisting(tabId) ?: return@handleXmlHttpRequest
            if (liveSession.isDestroyed) return@handleXmlHttpRequest
            val liveUrl = liveSession.webView.url.orEmpty()
            if (originAtRequest != null && liveUrl.isNotBlank() &&
                ScriptInjector.extractOrigin(liveUrl) != originAtRequest
            ) {
                return@handleXmlHttpRequest
            }
            liveSession.evaluateJavascript(callbackJs)
        }
    }

    override fun onUserscriptAbortXmlHttpRequest(tabId: String, reqId: String) {
        app.userscriptBridge.handleAbortXmlHttpRequest(reqId = reqId, tabId = tabId)
    }

    override fun onPwaChannelMessage(tabId: String, pageUrl: String, event: String, json: String) {
        val tab = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
        if (tab.isPrivate) return
        when (event) {
            "metadata" -> {
                val meta = WebAppDetector.parseMetadataMessage(json) ?: return
                val expectedOrigin = ScriptInjector.extractOrigin(meta.pageUrl) ?: return
                viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
                    val candidate = app.webAppRepository.resolveInstallCandidate(
                        meta = meta,
                        profileName = pool.getExisting(tabId)?.profileName
                            ?: BrowserSession.DEFAULT_PROFILE_NAME,
                        isPrivate = tab.isPrivate
                    )
                    withContext(Dispatchers.Main) {
                        val session = pool.getExisting(tabId)
                        val liveUrl = session?.webView?.url.orEmpty()
                        if (liveUrl.isNotBlank() && ScriptInjector.extractOrigin(liveUrl) != expectedOrigin) {
                            return@withContext
                        }
                        val canInstallPrompt = candidate.isStandaloneCapable &&
                            candidate.existingInstalledAppId == null
                        var tabStillOpen = false
                        _uiState.update { state ->
                            if (state.tabs.none { it.id == tabId }) {
                                state
                            } else {
                                tabStillOpen = true
                                state.copy(
                                    pwaCandidatesByTab = state.pwaCandidatesByTab + (tabId to candidate),
                                    tabs = state.tabs.map { t ->
                                        if (t.id == tabId) t.copy(isPwaInstallAvailable = canInstallPrompt) else t
                                    }
                                )
                            }
                        }
                        if (tabStillOpen && canInstallPrompt && session != null && !session.isDestroyed) {
                            session.evaluateJavascript(
                                WebAppDetector.buildDispatchBeforeInstallPromptScript(
                                    bridgeToken = session.tokens.pwaToken,
                                    expectedOrigin = expectedOrigin
                                )
                            )
                        }
                    }
                }
            }
            "promptInstall" -> {
                if (_uiState.value.activeTabId == tabId) {
                    openInstallWebAppSheet()
                }
            }
        }
    }
}

