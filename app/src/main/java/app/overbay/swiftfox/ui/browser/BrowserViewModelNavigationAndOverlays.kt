package app.overbay.swiftfox.ui.browser

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Message
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebView
import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.data.db.DownloadRecordEntity
import app.overbay.swiftfox.data.db.WebAppEntity
import app.overbay.swiftfox.data.prefs.DevicePosture
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.features.icons.CustomIconSpec
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.omnibox.OmniboxSearchScope
import app.overbay.swiftfox.features.webapps.PageInstallCandidate
import app.overbay.swiftfox.features.webapps.WebAppDetector
import app.overbay.swiftfox.features.webapps.WebAppManifestParser
import app.overbay.swiftfox.features.webapps.WebAppShortcutManager
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.tabs.WorkspaceTabResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale


internal fun BrowserViewModel.submitOmniboxImpl(rawInput: String) {
    omniboxHolder.submit(
        rawInput = rawInput,
        isOmniboxStillFocused = { _uiState.value.isOmniboxFocused },
        onSelectTab = ::selectTab,
        onNavigateUrl = ::navigateActiveTab
    )
}

internal fun BrowserViewModel.navigateActiveTabImpl(url: String) {
    stopActiveZapperIfRunning()
    omniboxHolder.reset()
    readerExtractJob?.cancel()
    readerExtractJob = null
    readerRequestCounter.incrementAndGet()
    val active = _uiState.value.activeTab ?: createTab(url = url, selectImmediately = true)
    val targetSpaceId = WorkspaceTabResolver.resolveNavigationTabSpaceId(
        activeTab = active,
        activeSpaceId = _uiState.value.activeSpaceId
    )
    loadErrorDiagJobByTab.remove(active.id)?.cancel()
    app.userscriptBridge.cancelCallsForTab(active.id)
    // Discard any hibernated WebView bundle so re-creating the session loads the new URL
    pool.discardHibernatedState(active.id)

    val existingSession = pool.getExisting(active.id)
    existingSession?.clearFindMatches()
    val effectiveUrl = resolveHttpsOnlyForProgrammaticLoad(active.id, url, existingSession)

    if (activeMediaTabId == active.id) {
        handoffOrStopMediaService(active.id)
    }

    val initialProgress = if (effectiveUrl == OmniboxEngine.NEW_TAB_URL) 0 else 10
    progressByTab[active.id] = initialProgress
    blockedCountByTab.remove(active.id)
    _activeTabProgress.value = initialProgress
    _activeTabBlockedCount.value = 0
    cancelTabSecurityPrompts(clearAll = true)

    _uiState.update {
        it.copy(
            isOmniboxFocused = false,
            isFoldedSidebarOpen = false,
            isShieldSheetOpen = false,
            isSiteRulesOpen = false,
            contextMenuHit = null,
            installSheetCandidate = null,
            activeOverlay = BrowserOverlay.NONE,
            overlayBackStack = emptyList(),
            findInPage = FindInPageState(),
            readerArticle = null,
            isReaderLoading = false,
            zapper = ZapperUiState(),
            externalAppPrompt = null,
            httpsErrorPrompt = null,
            permissionPrompt = null,
            sslErrorPrompt = null,
            httpAuthPrompt = null,
            jsDialogPrompt = null,
            immediateExternalReturnTabId = null,
            isExitConfirmDialogVisible = false
        )
    }
    updateTab(active.id) {
        it.copy(
            spaceId = targetSpaceId,
            url = effectiveUrl,
            title = if (effectiveUrl == OmniboxEngine.NEW_TAB_URL) {
                "New Tab"
            } else {
                OmniboxEngine.extractHost(effectiveUrl).ifBlank { effectiveUrl }
            },
            openedFromExternalApp = false,
            isLoading = effectiveUrl != OmniboxEngine.NEW_TAB_URL,
            progress = initialProgress,
            isPlayingMedia = false,
            isPlayingVideo = false,
            isReaderAvailable = false,
            darkReaderSkippedNative = false,
            loadError = null
        )
    }
    if (!active.isPrivate) {
        _uiState.value.tabs.firstOrNull { it.id == active.id }?.let { persistTab(it) }
    }
    existingSession?.let { session ->
        val currentTab = _uiState.value.tabs.firstOrNull { it.id == active.id } ?: active
        applySettingsToSession(
            currentTab,
            session,
            reloadIfModeChanged = false
        )
        session.loadUrl(effectiveUrl)
    }
}

internal fun BrowserViewModel.resolveHttpsOnlyForProgrammaticLoad(
    tabId: String,
    rawUrl: String,
    session: BrowserSession?
): String {
    if (!rawUrl.startsWith("http://", ignoreCase = true)) return rawUrl
    if (!_uiState.value.settings.httpsOnlyMode) return rawUrl
    val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return rawUrl
    val rawHost = uri.host?.lowercase(Locale.ROOT).orEmpty()
    val canonicalHost = OmniboxEngine.normalizeHost(rawHost)
    val tabIsPrivate = _uiState.value.tabs.firstOrNull { it.id == tabId }?.isPrivate
        ?: session?.isPrivate
        ?: _uiState.value.isPrivateView
    if (rawHost.isBlank() ||
        OmniboxEngine.isLocalHostOrLan(rawHost) ||
        effectiveSiteOverride(canonicalHost, tabIsPrivate)?.httpsOnlyBypass == true
    ) {
        return rawUrl
    }
    val upgraded = uri.buildUpon().scheme("https").build().toString()
    if (session != null) {
        session.webViewClient.registerProgrammaticHttpsUpgrade(upgraded, rawUrl)
    } else {
        pendingProgrammaticHttpsUpgrades[tabId] = upgraded to rawUrl
    }
    return upgraded
}

internal fun BrowserViewModel.openExternalIncomingIntentImpl(intent: Intent?) {
    if (intent == null) return
    if (intent.action == Intent.ACTION_MAIN ||
        (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
    ) {
        _uiState.update {
            if (it.immediateExternalReturnTabId != null) {
                it.copy(immediateExternalReturnTabId = null)
            } else {
                it
            }
        }
        return
    }
    val launchedWebAppId = intent.getStringExtra(WebAppShortcutManager.EXTRA_WEB_APP_ID)
        ?.takeIf { it.isNotBlank() }
    if (launchedWebAppId != null) {
        viewModelScope.launch(Dispatchers.IO) {
            app.webAppRepository.markLaunched(launchedWebAppId)
        }
    }
    val targetUrl = when (intent.action) {
        Intent.ACTION_VIEW -> {
            val uri = intent.dataString ?: return
            if (uri.startsWith("http://", ignoreCase = true) ||
                uri.startsWith("https://", ignoreCase = true)
            ) {
                uri
            } else {
                return
            }
        }
        Intent.ACTION_WEB_SEARCH -> {
            val query = intent.getStringExtra("query").orEmpty()
            if (query.isNotBlank()) {
                val enqueueRaw = synchronized(incomingIntentLock) {
                    if (!initialTabsLoaded) {
                        pendingIncomingIntents += BrowserViewModel.PendingIncomingIntent(
                            searchQuery = query,
                            isExternalApp = true
                        )
                        true
                    } else {
                        false
                    }
                }
                if (enqueueRaw) return
                OmniboxEngine.resolveInput(query, lastLoadedSettings ?: _uiState.value.settings)
            } else {
                return
            }
        }
        else -> return
    }

    val isExternalApp = launchedWebAppId == null
    val enqueueOnly = synchronized(incomingIntentLock) {
        if (!initialTabsLoaded) {
            pendingIncomingIntents += BrowserViewModel.PendingIncomingIntent(
                url = targetUrl,
                isExternalApp = isExternalApp
            )
            true
        } else {
            false
        }
    }
    if (!enqueueOnly) {
        val previousActiveId = _uiState.value.activeTab?.takeIf { !it.isPrivate }?.id
        val created = createTab(
            url = targetUrl,
            isPrivate = false,
            selectImmediately = true,
            parentTabId = if (isExternalApp) previousActiveId else null,
            dismissAllOverlays = true,
            openedFromExternalApp = isExternalApp
        )
        if (isExternalApp) {
            _uiState.update { it.copy(immediateExternalReturnTabId = created.id) }
        }
    }
}

internal fun BrowserViewModel.focusOmniboxImpl(
    prefillCurrentUrl: Boolean = true,
    searchScope: OmniboxSearchScope? = null
) {
    stopActiveZapperIfRunning()
    val snapshot = _uiState.value
    val current = snapshot.activeTab
    val isPrivateContext = snapshot.isPrivateView || current?.isPrivate == true
    val initialText = if (searchScope == null && prefillCurrentUrl && current != null && !current.isStartPage) {
        current.url
    } else {
        ""
    }
    val effectiveScope = if (isPrivateContext && searchScope == OmniboxSearchScope.History) {
        null
    } else {
        searchScope
    }
    _uiState.update {
        it.copy(
            isOmniboxFocused = true,
            isFoldedSidebarOpen = false,
            isShieldSheetOpen = false,
            isSiteRulesOpen = false
        )
    }
    omniboxHolder.onFocused(initialText = initialText, effectiveScope = effectiveScope)
}

internal fun BrowserViewModel.setOmniboxSearchScopeImpl(scope: OmniboxSearchScope?) {
    val snapshot = _uiState.value
    val isPrivateContext = snapshot.isPrivateView || snapshot.activeTab?.isPrivate == true
    val effectiveScope = if (isPrivateContext && scope == OmniboxSearchScope.History) {
        null
    } else {
        scope
    }
    omniboxHolder.setSearchScope(effectiveScope)
}

internal fun BrowserViewModel.openSearchSettingsImpl() {
    omniboxHolder.reset()
    stopActiveZapperIfRunning()
    syncActiveTabProgressAndBlocked()
    _uiState.update { current ->
        current.copy(
            activeOverlay = BrowserOverlay.SETTINGS,
            activeSettingsCategory = SettingsCategory.SEARCH_GESTURES,
            overlayBackStack = emptyList(),
            isFoldedSidebarOpen = false,
            isShieldSheetOpen = false,
            isSiteRulesOpen = false,
            isOmniboxFocused = false
        )
    }
}

internal fun BrowserViewModel.dismissOmniboxImpl() {
    omniboxHolder.reset()
    _uiState.update {
        it.copy(isOmniboxFocused = false)
    }
}

internal fun BrowserViewModel.onOmniboxQueryChangedImpl(query: String) {
    omniboxHolder.onQueryChanged(query)
}

internal fun BrowserViewModel.applyOmniboxSuggestionQueryImpl(query: String) {
    omniboxHolder.applyExternalQuery(query)
}

enum class SystemBackOutcome {
    /** Handled inside Swiftfox (WebView back, closed tab, or returned to a New Tab page). */
    CONSUMED,
    /** Closed an immediate external-launch tab and should return immediately to the calling app. */
    EXIT_TO_CALLING_APP,
    /** On the New Tab page with exit confirmation enabled: prompt user before leaving Swiftfox. */
    CONFIRM_EXIT,
    /** On the New Tab page with exit confirmation disabled: leave Swiftfox immediately. */
    EXIT_IMMEDIATELY
}

private fun BrowserViewModel.performBackCloseAction(
    state: BrowserUiState,
    active: BrowserTabUi
): Boolean = when (val action = WorkspaceTabResolver.resolveBackCloseAction(state)) {
    is WorkspaceTabResolver.BackCloseAction.CloseAndSelectTab -> {
        closeTabInternal(
            tabId = active.id,
            allowDeletingPinned = false,
            showClosedSnackbar = false,
            explicitPreferredTabId = action.targetTab.id,
            allowCrossModePreferred = true
        )
        true
    }
    WorkspaceTabResolver.BackCloseAction.CloseToStartPage -> {
        closeTabInternal(
            tabId = active.id,
            allowDeletingPinned = false,
            showClosedSnackbar = true,
            explicitPreferredTabId = null,
            allowCrossModePreferred = false,
            selectStartPageAfterClose = true
        )
        true
    }
    WorkspaceTabResolver.BackCloseAction.SwitchToStartPage -> {
        val targetSpaceId = if (active.isEssentialTab || active.spaceId == WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID) {
            state.activeSpaceId
        } else {
            active.spaceId
        }
        createTab(
            url = OmniboxEngine.NEW_TAB_URL,
            isPrivate = active.isPrivate,
            spaceId = targetSpaceId,
            selectImmediately = true
        )
        true
    }
    null -> false
}

internal fun BrowserViewModel.goBackImpl(): Boolean {
    val state = _uiState.value
    val active = state.activeTab ?: return false
    if (active.isStartPage) return false
    val session = pool.getExisting(active.id)
    if (session != null && session.canGoBack()) {
        session.goBack()
        return true
    }
    return performBackCloseAction(state, active)
}

internal fun BrowserViewModel.handleSystemBackNavigationImpl(): SystemBackOutcome {
    val state = _uiState.value
    val active = state.activeTab
    if (active != null && !active.isStartPage) {
        val session = pool.getExisting(active.id)
        if (session != null && session.canGoBack()) {
            session.goBack()
            return SystemBackOutcome.CONSUMED
        }
        if (WorkspaceTabResolver.isImmediateExternalReturnTab(state)) {
            closeTabInternal(
                tabId = active.id,
                allowDeletingPinned = false,
                showClosedSnackbar = false,
                explicitPreferredTabId = active.parentTabId,
                allowCrossModePreferred = true
            )
            return SystemBackOutcome.EXIT_TO_CALLING_APP
        }
        if (performBackCloseAction(state, active)) {
            return SystemBackOutcome.CONSUMED
        }
    }
    return if (state.settings.confirmExitOnBack) {
        SystemBackOutcome.CONFIRM_EXIT
    } else {
        SystemBackOutcome.EXIT_IMMEDIATELY
    }
}

internal fun BrowserViewModel.goForwardImpl() {
    val active = _uiState.value.activeTab ?: return
    pool.getExisting(active.id)?.goForward()
}

internal fun BrowserViewModel.reloadOrStopImpl() {
    val active = _uiState.value.activeTab ?: return
    val session = pool.getExisting(active.id) ?: return
    if (active.isLoading) {
        session.stopLoading()
        progressByTab[active.id] = 0
        _activeTabProgress.value = 0
        updateTab(active.id) { it.copy(isLoading = false, progress = 0) }
    } else {
        loadErrorDiagJobByTab.remove(active.id)?.cancel()
        updateTab(active.id) { it.copy(loadError = null) }
        session.reload()
    }
}

internal fun BrowserViewModel.reloadActiveTabImpl() {
    val active = _uiState.value.activeTab ?: return
    loadErrorDiagJobByTab.remove(active.id)?.cancel()
    updateTab(active.id) { it.copy(loadError = null) }
    pool.getExisting(active.id)?.reload()
}

internal fun BrowserViewModel.dismissActiveLoadErrorImpl() {
    val active = _uiState.value.activeTab ?: return
    loadErrorDiagJobByTab.remove(active.id)?.cancel()
    updateTab(active.id) { it.copy(loadError = null) }
}

internal fun BrowserViewModel.saveContextMenuImageImpl(imageUrl: String) {
    val active = _uiState.value.activeTab ?: return
    val session = pool.getExisting(active.id)
    val profileName = session?.profileName ?: BrowserSession.DEFAULT_PROFILE_NAME
    val ua = session?.userAgentString ?: ""
    when {
        imageUrl.startsWith("data:", ignoreCase = true) -> {
            val meta = if (imageUrl.length >= 5) imageUrl.substring(5).substringBefore(",") else ""
            val mime = meta.substringBefore(";").trim().ifBlank { "image/png" }
            val ext = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "png"
            val fileName = "swiftfox_image_${System.currentTimeMillis()}.$ext"
            sessionCallbacks.onBlobDownloadReady(active.id, fileName, mime, imageUrl, imageUrl, active.isPrivate)
        }
        imageUrl.startsWith("blob:", ignoreCase = true) -> {
            val fileName = "swiftfox_image_${System.currentTimeMillis()}.png"
            session?.triggerBlobDownload(imageUrl, fileName, "image/png")
        }
        else -> {
            val ext = MimeTypeMap.getFileExtensionFromUrl(imageUrl)?.lowercase(Locale.ROOT).orEmpty()
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "image/jpeg"
            val guessed = URLUtil.guessFileName(imageUrl, null, mime)
            sessionCallbacks.onDownloadRequested(
                tabId = active.id,
                url = imageUrl,
                userAgent = ua,
                contentDisposition = "attachment; filename=\"$guessed\"",
                mimeType = mime,
                profileName = profileName,
                isPrivate = active.isPrivate
            )
        }
    }
}

internal fun BrowserViewModel.setFoldedSidebarOpenImpl(open: Boolean) {
    _uiState.update { it.copy(isFoldedSidebarOpen = open) }
}

internal fun BrowserViewModel.toggleWorkspaceSidebarImpl() {
    val current = _uiState.value
    if (current.windowState.posture == DevicePosture.FOLDED) {
        _uiState.update { it.copy(isFoldedSidebarOpen = !it.isFoldedSidebarOpen) }
    } else {
        if (!current.activeProfile.showSpacesSidebar) {
            setUnfoldedSpacesSidebar(true)
            _uiState.update { it.copy(isUnfoldedRailExpanded = true) }
        } else {
            _uiState.update { it.copy(isUnfoldedRailExpanded = !it.isUnfoldedRailExpanded) }
        }
    }
}

internal fun BrowserViewModel.toggleShieldSheetImpl(open: Boolean) {
    if (open) {
        syncActiveTabProgressAndBlocked()
    }
    _uiState.update {
        it.copy(
            isShieldSheetOpen = open,
            isSiteRulesOpen = if (open) false else it.isSiteRulesOpen,
            isFoldedSidebarOpen = if (open) false else it.isFoldedSidebarOpen,
            activeOverlay = if (open) BrowserOverlay.NONE else it.activeOverlay,
            overlayBackStack = if (open) emptyList() else it.overlayBackStack
        )
    }
}

internal fun BrowserViewModel.toggleSiteRulesSheetImpl(open: Boolean) {
    _uiState.update {
        it.copy(
            isSiteRulesOpen = open,
            isShieldSheetOpen = if (open) false else it.isShieldSheetOpen,
            isFoldedSidebarOpen = if (open) false else it.isFoldedSidebarOpen,
            activeOverlay = if (open) BrowserOverlay.NONE else it.activeOverlay,
            overlayBackStack = if (open) emptyList() else it.overlayBackStack
        )
    }
}

internal fun BrowserViewModel.setOverlayImpl(overlay: BrowserOverlay) {
    omniboxHolder.cancelJobsAndClearSuggestions()
    if (overlay != BrowserOverlay.NONE) {
        stopActiveZapperIfRunning()
    }
    if (overlay == BrowserOverlay.SETTINGS) {
        syncActiveTabProgressAndBlocked()
    }
    if (overlay == BrowserOverlay.TAB_SWITCHER) {
        val snap = _uiState.value
        snap.activeTabId?.let { activeId ->
            if (snap.tabs.firstOrNull { it.id == activeId }?.isStartPage == false) {
                captureThumbnailFor(activeId)
            }
        }
        thumbnailHydrationJob?.cancel()
        thumbnailHydrationJob = viewModelScope.launch(Dispatchers.Main) {
            val missingTabs = snap.tabSwitcherTabs.filter { tab ->
                !tab.isUnloaded &&
                    !tab.isStartPage &&
                    tab.id != snap.activeTabId &&
                    tab.id !in _thumbnails.value.bitmaps
            }
            if (missingTabs.isEmpty()) return@launch
            // Hydrate hibernated tabs asynchronously from disk first (never racing with live captures).
            missingTabs.forEach { tab ->
                if (!tab.isPrivate && pool.getExisting(tab.id) == null) {
                    pool.loadThumbnailFromDiskAsync(
                        tabId = tab.id,
                        isPrivate = false,
                        isTabStillLive = { _uiState.value.tabs.any { it.id == tab.id } }
                    ) { bmp ->
                        _thumbnails.update { current ->
                            if (current.bitmaps[tab.id] === bmp) current
                            else current.copy(bitmaps = current.bitmaps + (tab.id to bmp))
                        }
                    }
                }
            }
            for (tab in missingTabs) {
                if (_uiState.value.activeOverlay != BrowserOverlay.TAB_SWITCHER) break
                if (tab.id in _thumbnails.value.bitmaps) continue
                if (pool.getExisting(tab.id) != null) {
                    val captured = pool.captureAndStoreThumbnail(tab.id)
                    if (!captured && !tab.isPrivate) {
                        pool.loadThumbnailFromDiskAsync(
                            tabId = tab.id,
                            isPrivate = false,
                            isTabStillLive = { _uiState.value.tabs.any { it.id == tab.id } }
                        ) { bmp ->
                            _thumbnails.update { current ->
                                if (current.bitmaps[tab.id] === bmp) current
                                else current.copy(bitmaps = current.bitmaps + (tab.id to bmp))
                            }
                        }
                    }
                    delay(20)
                }
            }
        }
    } else {
        thumbnailHydrationJob?.cancel()
        thumbnailHydrationJob = null
    }
    if (overlay == BrowserOverlay.DOWNLOADS) {
        viewModelScope.launch { app.downloadCoordinator.refreshAllStatuses() }
    }
    _uiState.update { current ->
        val nextStack = when {
            overlay == BrowserOverlay.NONE -> emptyList()
            current.activeOverlay == overlay -> current.overlayBackStack
            current.activeOverlay == BrowserOverlay.SETTINGS &&
                overlay in setOf(
                    BrowserOverlay.FILTER_LISTS,
                    BrowserOverlay.USERSCRIPTS,
                    BrowserOverlay.ZAPPED_RULES,
                    BrowserOverlay.SYNC,
                    BrowserOverlay.SYNCED_TABS,
                    BrowserOverlay.BOOKMARKS,
                    BrowserOverlay.HISTORY,
                    BrowserOverlay.DOWNLOADS,
                    BrowserOverlay.WEB_APPS
                ) -> current.overlayBackStack + BrowserOverlay.SETTINGS
            current.activeOverlay == BrowserOverlay.SYNC &&
                overlay == BrowserOverlay.SYNCED_TABS ->
                current.overlayBackStack + BrowserOverlay.SYNC
            current.activeOverlay == BrowserOverlay.TAB_SWITCHER &&
                overlay == BrowserOverlay.SYNCED_TABS ->
                current.overlayBackStack + BrowserOverlay.TAB_SWITCHER
            else -> emptyList()
        }
        val preserveSettingsCategory = when {
            overlay == BrowserOverlay.SETTINGS && current.activeOverlay == BrowserOverlay.SETTINGS -> true
            current.activeOverlay == BrowserOverlay.SETTINGS &&
                overlay in setOf(
                    BrowserOverlay.FILTER_LISTS,
                    BrowserOverlay.USERSCRIPTS,
                    BrowserOverlay.ZAPPED_RULES,
                    BrowserOverlay.SYNC,
                    BrowserOverlay.SYNCED_TABS,
                    BrowserOverlay.BOOKMARKS,
                    BrowserOverlay.HISTORY,
                    BrowserOverlay.DOWNLOADS,
                    BrowserOverlay.WEB_APPS
                ) -> true
            else -> false
        }
        current.copy(
            activeOverlay = overlay,
            activeSettingsCategory = if (preserveSettingsCategory) current.activeSettingsCategory else null,
            overlayBackStack = nextStack,
            isFoldedSidebarOpen = if (overlay != BrowserOverlay.NONE) false else current.isFoldedSidebarOpen,
            isShieldSheetOpen = false,
            isSiteRulesOpen = false,
            isOmniboxFocused = false
        )
    }
}

internal fun BrowserViewModel.setSettingsCategoryImpl(category: SettingsCategory?) {
    _uiState.update { it.copy(activeSettingsCategory = category) }
}

internal fun BrowserViewModel.navigateBackFromOverlayImpl() {
    _uiState.update { current ->
        if (current.activeOverlay == BrowserOverlay.SETTINGS && current.activeSettingsCategory != null) {
            return@update current.copy(activeSettingsCategory = null)
        }
        val prev = current.overlayBackStack.lastOrNull() ?: BrowserOverlay.NONE
        val remaining = if (current.overlayBackStack.isNotEmpty()) {
            current.overlayBackStack.dropLast(1)
        } else {
            emptyList()
        }
        current.copy(
            activeOverlay = prev,
            activeSettingsCategory = if (prev == BrowserOverlay.SETTINGS) current.activeSettingsCategory else null,
            overlayBackStack = remaining
        )
    }
}

internal fun BrowserViewModel.openDownloadImpl(record: DownloadRecordEntity) {
    viewModelScope.launch {
        val intent = withContext(Dispatchers.IO) {
            app.downloadCoordinator.createOpenIntent(record)
        }
        if (intent == null) {
            showSnackbar("File not found in Downloads")
            return@launch
        }
        val launched = onLaunchExternalIntentBridge?.invoke(intent) ?: false
        if (!launched) {
            showSnackbar("No app found to open ${record.fileName}")
        }
    }
}

internal fun BrowserViewModel.deleteDownloadRecordImpl(record: DownloadRecordEntity) {
    viewModelScope.launch {
        app.downloadCoordinator.deleteRecord(record)
    }
}

internal fun BrowserViewModel.clearAllDownloadsImpl() {
    viewModelScope.launch {
        app.downloadCoordinator.clearAllRecords()
        showSnackbar("Cleared download history")
    }
}

internal fun BrowserViewModel.openInstallWebAppSheetImpl() {
    val state = _uiState.value
    val active = state.activeTab ?: return
    val isHttpUrl = active.url.startsWith("http://", ignoreCase = true) ||
        active.url.startsWith("https://", ignoreCase = true)
    if (active.isPrivate || active.isStartPage || !isHttpUrl) {
        showSnackbar(
            if (active.isPrivate) "Switch out of Private mode to install web apps"
            else "Open a webpage first"
        )
        return
    }
    val existingCandidate = state.pwaCandidatesByTab[active.id]
    if (existingCandidate != null) {
        val matchedApp = _webApps.value.firstOrNull {
            it.startUrl == existingCandidate.startUrl || it.startUrl == active.url
        }
        _uiState.update {
            it.copy(
                installSheetCandidate = existingCandidate.copy(
                    existingInstalledAppId = matchedApp?.id ?: existingCandidate.existingInstalledAppId
                ),
                activeOverlay = BrowserOverlay.NONE,
                overlayBackStack = emptyList(),
                isShieldSheetOpen = false,
                isSiteRulesOpen = false,
                isFoldedSidebarOpen = false
            )
        }
        return
    }
    val fallbackName = active.title.trim()
        .takeUnless { it.isBlank() || it.equals("New Tab", ignoreCase = true) }
        ?: active.displayHost.ifBlank { "Web App" }
    val existingApp = _webApps.value.firstOrNull { it.startUrl == active.url }
    val fallback = PageInstallCandidate(
        pageUrl = active.url,
        pageTitle = active.title,
        suggestedName = fallbackName,
        suggestedShortName = fallbackName,
        startUrl = active.url,
        scopeUrl = WebAppManifestParser.defaultScopeForStartUrl(active.url),
        existingInstalledAppId = existingApp?.id
    )
    _uiState.update {
        it.copy(
            installSheetCandidate = fallback,
            activeOverlay = BrowserOverlay.NONE,
            overlayBackStack = emptyList(),
            isShieldSheetOpen = false,
            isSiteRulesOpen = false,
            isFoldedSidebarOpen = false
        )
    }
}

internal fun BrowserViewModel.dismissInstallWebAppSheetImpl(installed: Boolean = false) {
    val activeId = _uiState.value.activeTabId
    _uiState.update { it.copy(installSheetCandidate = null) }
    if (activeId != null) {
        pool.getExisting(activeId)?.let { session ->
            session.evaluateJavascript(
                WebAppDetector.buildResolveBeforeInstallChoiceScript(installed, session.tokens.pwaToken)
            )
        }
    }
}

internal fun BrowserViewModel.confirmInstallWebAppImpl(
    candidate: PageInstallCandidate,
    name: String,
    openAsStandalone: Boolean,
    showSlimHeader: Boolean,
    drawBehindStatusBar: Boolean = false,
    customIconSpec: String?
) {
    val activeId = _uiState.value.activeTabId
    _uiState.update { it.copy(installSheetCandidate = null) }
    if (activeId != null) {
        pool.getExisting(activeId)?.let { session ->
            session.evaluateJavascript(
                WebAppDetector.buildResolveBeforeInstallChoiceScript(accepted = true, bridgeToken = session.tokens.pwaToken)
            )
        }
    }
    val activeTab = _uiState.value.activeTab
    viewModelScope.launch {
        val result = app.webAppRepository.installOrUpdateFromCandidate(
            candidate = candidate,
            customName = name,
            openAsStandalone = openAsStandalone,
            showSlimHeader = showSlimHeader,
            drawBehindStatusBar = drawBehindStatusBar,
            customIconSpec = customIconSpec,
            pinToHomeScreen = true,
            profileName = activeTab?.let { pool.getExisting(it.id)?.profileName }
                ?: BrowserSession.DEFAULT_PROFILE_NAME,
            isPrivate = activeTab?.isPrivate == true
        )
        result.onSuccess { (entity, pinned) ->
            showSnackbar(
                if (pinned) "Adding ${entity.name} to Home screen"
                else "Saved ${entity.name} in Web Apps"
            )
        }.onFailure { err ->
            showSnackbar("Could not install web app: ${err.message ?: "error"}")
        }
    }
}

internal fun BrowserViewModel.launchWebAppImpl(webApp: WebAppEntity) {
    viewModelScope.launch {
        app.webAppRepository.markLaunched(webApp.id)
    }
    if (webApp.openAsStandalone) {
        if (!WebAppShortcutManager.launchWebApp(app, webApp)) {
            showSnackbar("Could not launch ${webApp.name}")
        }
    } else {
        navigateActiveTab(webApp.startUrl)
    }
}

internal fun BrowserViewModel.repinWebAppImpl(webApp: WebAppEntity) {
    viewModelScope.launch {
        val ok = app.webAppRepository.repinWebApp(webApp)
        showSnackbar(
            if (ok) "Requested Home screen pin for ${webApp.name}"
            else "Home screen pinning is unsupported on this launcher"
        )
    }
}

internal fun BrowserViewModel.updateWebAppImpl(
    existing: WebAppEntity,
    name: String,
    openAsStandalone: Boolean,
    showSlimHeader: Boolean,
    drawBehindStatusBar: Boolean = existing.drawBehindStatusBar,
    customIconSpec: String?
) {
    viewModelScope.launch {
        val updated = app.webAppRepository.updateExistingWebApp(
            existing = existing,
            name = name,
            openAsStandalone = openAsStandalone,
            showSlimHeader = showSlimHeader,
            drawBehindStatusBar = drawBehindStatusBar,
            customIconSpec = customIconSpec
        )
        showSnackbar("Updated ${updated.name}")
    }
}

internal fun BrowserViewModel.removeWebAppImpl(webApp: WebAppEntity) {
    viewModelScope.launch {
        app.webAppRepository.removeWebApp(webApp)
        showSnackbar("Removed ${webApp.name}")
    }
}

internal fun BrowserViewModel.toggleUnfoldedRailExpandedImpl() {
    _uiState.update { it.copy(isUnfoldedRailExpanded = !it.isUnfoldedRailExpanded) }
}

