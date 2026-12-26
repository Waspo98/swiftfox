package app.overbay.swiftfox.ui.browser

import android.content.Context
import android.view.View
import android.webkit.WebView
import androidx.lifecycle.viewModelScope
import app.overbay.swiftfox.data.db.SwiftfoxDatabase
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.data.prefs.TabAutoClearDuration
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.features.darkreader.DarkReaderConfig
import app.overbay.swiftfox.features.foldable.SiteModeResolver
import app.overbay.swiftfox.features.icons.FaviconRepository
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.zapper.ZapperUiState
import app.overbay.swiftfox.ui.tabs.AutoClearedTabsSnapshot
import app.overbay.swiftfox.ui.tabs.PendingPinCloseTarget
import app.overbay.swiftfox.ui.tabs.TabAutoClearPolicy
import app.overbay.swiftfox.ui.tabs.WorkspacePinnedFolderLogic
import app.overbay.swiftfox.ui.tabs.WorkspaceTabResolver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import java.util.UUID


internal fun BrowserViewModel.ensureSessionImpl(tab: BrowserTabUi, context: Context): BrowserSession {
    val existed = pool.getExisting(tab.id) != null
    val initialHost = OmniboxEngine.normalizeHost(tab.displayHost)
    val initialOverride = if (initialHost.isBlank()) null else effectiveSiteOverride(initialHost, tab.isPrivate)
    val initialDarkState = DarkReaderConfig.resolve(
        settings = _uiState.value.settings,
        siteOverride = initialOverride,
        isChromeDark = isChromeDark()
    )
    val (initialDarkSurface, initialAmoledSurface) = resolveWebSurfaceDarkColors(initialDarkState)
    val initialPrepaintConfig = buildGlobalPrepaintDarkConfig(tab.isPrivate)
    val initialPrepaintScript = getCachedPrepaintDarkScript(tab.isPrivate, initialPrepaintConfig)
    val initialSubframeDarkEnabled = shouldEnableSubframeDarkRuntime(initialPrepaintConfig)
    val subframeRuntimeReady = app.darkReaderInjector.isSubframeRuntimeWarmed
    if (initialSubframeDarkEnabled && !subframeRuntimeReady) {
        scheduleSubframeDarkRuntimeWarmup()
    }
    val session = pool.getOrCreate(
        tabId = tab.id,
        isPrivate = tab.isPrivate,
        context = context,
        callbacks = sessionCallbacks,
        beforeRestore = { created ->
            created.applySurfaceBackground(initialDarkSurface, initialAmoledSurface)
            if (!initialSubframeDarkEnabled || subframeRuntimeReady) {
                created.updateSubframeDarkReaderRuntime(initialSubframeDarkEnabled, app.darkReaderInjector)
            }
            created.updateGlobalPrepaintDarkScript(initialPrepaintScript)
            applyProactiveDocumentStartUserscriptsToSession(created)
            applySettingsToSession(
                tab = tab,
                session = created,
                reloadIfModeChanged = false,
                updateWebDark = false,
                applyIfWebDarkDirty = false
            )
        },
        onDiskRestoreFailed = { restoredSession ->
            if (!tab.isStartPage && !tab.isPopupWindow && restoredSession.webView.url.isNullOrBlank()) {
                applyProactiveDocumentStartUserscriptsToSession(restoredSession)
                val target = resolveHttpsOnlyForProgrammaticLoad(tab.id, tab.url, restoredSession)
                restoredSession.loadUrl(target)
            }
        }
    )
    if (!existed && _uiState.value.settings.userscriptsEnabled && !proactiveDocStartCacheLoaded) {
        syncProactiveDocumentStartUserscripts()
    }
    session.applySurfaceBackground(initialDarkSurface, initialAmoledSurface)
    if (!initialSubframeDarkEnabled || subframeRuntimeReady) {
        session.updateSubframeDarkReaderRuntime(initialSubframeDarkEnabled, app.darkReaderInjector)
    }
    session.updateGlobalPrepaintDarkScript(initialPrepaintScript)
    if (_uiState.value.activeTabId == tab.id) {
        pool.setActiveTab(tab.id)
    }
    applySettingsToSession(tab, session, reloadIfModeChanged = false)
    pendingProgrammaticHttpsUpgrades.remove(tab.id)?.let { (upgraded, originalHttp) ->
        session.webViewClient.registerProgrammaticHttpsUpgrade(upgraded, originalHttp)
    }
    if (!existed && !tab.isStartPage && !tab.isPopupWindow && !pool.isDiskRestorePending(tab.id) && session.webView.url.isNullOrBlank()) {
        val target = resolveHttpsOnlyForProgrammaticLoad(tab.id, tab.url, session)
        session.loadUrl(target)
    }
    return session
}

internal fun BrowserViewModel.applyTabSelectionTransition(
    state: BrowserUiState,
    tabs: List<BrowserTabUi>,
    selectedTabId: String,
    isPrivate: Boolean,
    spaceId: String,
    updateActiveSpace: Boolean,
    selectImmediately: Boolean,
    closeFoldedSidebar: Boolean,
    closeTabSwitcher: Boolean,
    dismissAllOverlays: Boolean,
    parentTabId: String? = null
): BrowserUiState {
    val nextActiveSpaceId = if (
        selectImmediately &&
        updateActiveSpace &&
        !isPrivate &&
        spaceId != WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID
    ) {
        spaceId
    } else {
        state.activeSpaceId
    }
    return state.copy(
        tabs = tabs,
        activeTabId = if (selectImmediately) selectedTabId else state.activeTabId,
        isPrivateView = if (selectImmediately) isPrivate else state.isPrivateView,
        activeSpaceId = nextActiveSpaceId,
        isFoldedSidebarOpen = if (selectImmediately && closeFoldedSidebar) false else state.isFoldedSidebarOpen,
        activeOverlay = if (selectImmediately && (dismissAllOverlays || (closeTabSwitcher && state.activeOverlay == BrowserOverlay.TAB_SWITCHER))) {
            BrowserOverlay.NONE
        } else {
            state.activeOverlay
        },
        overlayBackStack = if (selectImmediately && dismissAllOverlays) {
            emptyList()
        } else {
            state.overlayBackStack
        },
        isShieldSheetOpen = if (selectImmediately) false else state.isShieldSheetOpen,
        isSiteRulesOpen = if (selectImmediately) false else state.isSiteRulesOpen,
        contextMenuHit = if (selectImmediately) null else state.contextMenuHit,
        installSheetCandidate = if (selectImmediately) null else state.installSheetCandidate,
        isQrPairingOpen = if (selectImmediately && dismissAllOverlays) false else state.isQrPairingOpen,
        fxaAuthUrl = if (selectImmediately && dismissAllOverlays) null else state.fxaAuthUrl,
        isOmniboxFocused = false,
        findInPage = if (selectImmediately) FindInPageState() else state.findInPage,
        readerArticle = if (selectImmediately) null else state.readerArticle,
        isReaderLoading = if (selectImmediately) false else state.isReaderLoading,
        zapper = if (selectImmediately) ZapperUiState() else state.zapper,
        externalAppPrompt = if (selectImmediately) null else state.externalAppPrompt,
        httpsErrorPrompt = if (selectImmediately) null else state.httpsErrorPrompt,
        permissionPrompt = if (selectImmediately) null else state.permissionPrompt,
        sslErrorPrompt = if (selectImmediately) null else state.sslErrorPrompt,
        httpAuthPrompt = if (selectImmediately) null else state.httpAuthPrompt,
        jsDialogPrompt = if (selectImmediately) null else state.jsDialogPrompt,
        pendingPinCloseTarget = if (selectImmediately) null else state.pendingPinCloseTarget,
        immediateExternalReturnTabId = if (
            !selectImmediately ||
            selectedTabId == state.immediateExternalReturnTabId ||
            (parentTabId != null && parentTabId == state.immediateExternalReturnTabId)
        ) {
            state.immediateExternalReturnTabId
        } else {
            null
        },
        isExitConfirmDialogVisible = if (selectImmediately) false else state.isExitConfirmDialogVisible
    )
}

internal fun BrowserViewModel.createTabImpl(
    url: String = OmniboxEngine.NEW_TAB_URL,
    isPrivate: Boolean = _uiState.value.isPrivateView,
    spaceId: String = _uiState.value.activeSpaceId,
    selectImmediately: Boolean = true,
    isPopupWindow: Boolean = false,
    parentTabId: String? = null,
    closeFoldedSidebar: Boolean = true,
    closeTabSwitcher: Boolean = true,
    dismissAllOverlays: Boolean = false,
    isPinned: Boolean = false,
    customIcon: String? = null,
    customTitle: String? = null,
    essentialId: String? = null,
    zenPinnedId: String? = null,
    pinnedUrl: String? = null,
    folderId: String? = null,
    openedFromExternalApp: Boolean = false
): BrowserTabUi {
    if (selectImmediately) {
        stopActiveZapperIfRunning()
        omniboxHolder.cancelJobsAndClearSuggestions()
        readerExtractJob?.cancel()
        readerExtractJob = null
        readerRequestCounter.incrementAndGet()
        _uiState.value.activeTabId?.let { prevId ->
            touchTabLastAccessed(prevId)
            pool.getExisting(prevId)?.clearFindMatches()
            if (_uiState.value.tabs.firstOrNull { it.id == prevId }?.isStartPage == false) {
                captureThumbnailFor(prevId)
            }
            pool.snapshotSessionState(prevId)
        }
    }
    val currentState = _uiState.value
    val isReusableBlankRequest = !isPopupWindow &&
        selectImmediately &&
        !isPinned &&
        essentialId == null &&
        zenPinnedId == null &&
        (url.isBlank() || url == OmniboxEngine.NEW_TAB_URL)
    if (isReusableBlankRequest) {
        val existingBlank = WorkspaceTabResolver.findReusableBlankTab(
            tabs = currentState.tabs,
            activeTabId = currentState.activeTabId,
            spaceId = spaceId,
            isPrivate = isPrivate
        )
        if (existingBlank != null) {
            val updatedBlank = existingBlank.copy(
                lastAccessedAt = System.currentTimeMillis(),
                loadError = null
            )
            if (selectImmediately) {
                cancelTabSecurityPrompts(clearAll = true)
            }
            _uiState.update { state ->
                applyTabSelectionTransition(
                    state = state,
                    tabs = state.tabs.map { if (it.id == existingBlank.id) updatedBlank else it },
                    selectedTabId = existingBlank.id,
                    isPrivate = isPrivate,
                    spaceId = spaceId,
                    updateActiveSpace = true,
                    selectImmediately = true,
                    closeFoldedSidebar = closeFoldedSidebar,
                    closeTabSwitcher = closeTabSwitcher,
                    dismissAllOverlays = dismissAllOverlays
                )
            }
            if (!isPrivate) {
                persistTab(updatedBlank)
            }
            pool.setActiveTab(existingBlank.id)
            syncActiveTabProgressAndBlocked(existingBlank.id)
            return updatedBlank
        }
    }
    val host = OmniboxEngine.extractHost(url)
    val siteOverride = SiteModeResolver.parseOrNull(
        effectiveSiteOverride(host, isPrivate)?.siteModeOverride
    )
    val resolvedMode = SiteModeResolver.resolve(null, siteOverride, currentState.activeProfile)
    val effectivePinned = !isPrivate && essentialId == null && zenPinnedId == null && isPinned
    val isBoundWorkspace = !isPrivate && (essentialId != null || zenPinnedId != null)
    val effectivePinnedUrl = when {
        isPrivate -> null
        pinnedUrl != null -> pinnedUrl
        effectivePinned -> url
        else -> null
    }

    val effectiveFolderId = if (effectivePinned && !folderId.isNullOrBlank() &&
        currentState.pinnedFolders.any { it.id == folderId && it.spaceId == spaceId }
    ) {
        folderId
    } else {
        null
    }
    val tabSortOrder = if (effectivePinned) {
        if (effectiveFolderId != null) {
            WorkspacePinnedFolderLogic.nextFolderTabSortOrder(currentState.tabs, spaceId, effectiveFolderId)
        } else {
            WorkspacePinnedFolderLogic.nextTopLevelSortOrder(
                currentState.pinnedFolders,
                currentState.tabs,
                spaceId
            )
        }
    } else {
        0
    }
    val tab = BrowserTabUi(
        id = UUID.randomUUID().toString(),
        spaceId = spaceId,
        title = if (url == OmniboxEngine.NEW_TAB_URL) "New Tab" else host.ifBlank { url },
        url = url,
        isPrivate = isPrivate,
        isPinned = effectivePinned,
        essentialId = if (isPrivate) null else essentialId,
        zenPinnedId = if (isPrivate) null else zenPinnedId,
        isUnloaded = false,
        pinnedUrl = effectivePinnedUrl,
        customIcon = if (isPrivate) null else customIcon,
        customTitle = if (isPrivate) null else customTitle,
        folderId = effectiveFolderId,
        sortOrder = tabSortOrder,
        isPopupWindow = isPopupWindow,
        parentTabId = parentTabId,
        openedFromExternalApp = openedFromExternalApp && !isPrivate && !effectivePinned && !isBoundWorkspace,
        resolvedSiteMode = resolvedMode,
        lastAccessedAt = System.currentTimeMillis()
    )

    if (selectImmediately) {
        cancelTabSecurityPrompts(clearAll = true)
    }
    _uiState.update { state ->
        val updatedTabs = if (effectivePinned) {
            val spacePinned = state.tabs.filter {
                !it.isPrivate && !it.isBoundWorkspaceTab && it.spaceId == spaceId && it.isPinned
            }
            val insertAfterId = spacePinned.lastOrNull()?.id
            if (insertAfterId != null) {
                val idx = state.tabs.indexOfFirst { it.id == insertAfterId } + 1
                state.tabs.toMutableList().apply { add(idx, tab) }
            } else {
                listOf(tab) + state.tabs
            }
        } else {
            state.tabs + tab
        }
        applyTabSelectionTransition(
            state = state,
            tabs = updatedTabs,
            selectedTabId = tab.id,
            isPrivate = isPrivate,
            spaceId = spaceId,
            updateActiveSpace = (essentialId == null),
            selectImmediately = selectImmediately,
            closeFoldedSidebar = closeFoldedSidebar,
            closeTabSwitcher = closeTabSwitcher,
            dismissAllOverlays = dismissAllOverlays,
            parentTabId = tab.parentTabId
        )
    }

    if (!isPrivate) {
        if (effectivePinned && !isBoundWorkspace) {
            persistTabsForSpace(spaceId, scheduleSwiftfoxPush = true)
        } else {
            persistTab(tab)
        }
    }
    if (selectImmediately) {
        pool.setActiveTab(tab.id)
        syncActiveTabProgressAndBlocked(tab.id)
    }
    return tab
}

internal fun BrowserViewModel.selectTabImpl(tabId: String) {
    omniboxHolder.cancelJobsAndClearSuggestions()
    val previousActive = _uiState.value.activeTabId
    if (previousActive != null && previousActive != tabId) {
        touchTabLastAccessed(previousActive)
        val prevTab = _uiState.value.tabs.firstOrNull { it.id == previousActive }
        val prevSession = pool.getExisting(previousActive)
        prevSession?.clearFindMatches()
        if (_uiState.value.zapper.isActive && prevSession != null) {
            prevSession.evaluateInIsolatedWorldOrPage(
                script = app.zapperController.buildStopScript(prevSession.tokens.zapperKey),
                isStop = true
            )
        }
        if (prevTab != null && !prevTab.isStartPage) {
            captureThumbnailFor(previousActive)
        }
        pool.snapshotSessionState(previousActive)
    }
    val target = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    val wasUnloaded = target.isUnloaded
    val restoredUrl = if (wasUnloaded) {
        target.pinnedUrl?.takeIf { it.isNotBlank() } ?: target.url
    } else {
        target.url
    }
    if (wasUnloaded) {
        pool.discardHibernatedState(tabId)
        progressByTab[tabId] = if (restoredUrl != OmniboxEngine.NEW_TAB_URL) 10 else 0
        blockedCountByTab.remove(tabId)
    }
    val accessedAt = System.currentTimeMillis()
    readerExtractJob?.cancel()
    readerExtractJob = null
    readerRequestCounter.incrementAndGet()
    if (previousActive != null && previousActive != tabId) {
        cancelTabSecurityPrompts(clearAll = true)
    }
    _uiState.update { state ->
        val nextActiveSpaceId = if (
            !target.isPrivate &&
            !target.isEssentialTab &&
            target.spaceId != WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID
        ) {
            target.spaceId
        } else {
            state.activeSpaceId
        }
        state.copy(
            tabs = state.tabs.map {
                if (it.id == tabId) {
                    it.copy(
                        url = restoredUrl,
                        isUnloaded = false,
                        isLoading = if (wasUnloaded) restoredUrl != OmniboxEngine.NEW_TAB_URL else it.isLoading,
                        progress = if (wasUnloaded && restoredUrl != OmniboxEngine.NEW_TAB_URL) 10 else it.progress,
                        lastAccessedAt = accessedAt
                    )
                } else {
                    it
                }
            },
            activeTabId = tabId,
            isPrivateView = target.isPrivate,
            activeSpaceId = nextActiveSpaceId,
            isFoldedSidebarOpen = false,
            activeOverlay = BrowserOverlay.NONE,
            overlayBackStack = emptyList(),
            isOmniboxFocused = false,
            isShieldSheetOpen = if (previousActive != tabId) false else state.isShieldSheetOpen,
            isSiteRulesOpen = if (previousActive != tabId) false else state.isSiteRulesOpen,
            contextMenuHit = if (previousActive != tabId) null else state.contextMenuHit,
            installSheetCandidate = if (previousActive != tabId) null else state.installSheetCandidate,
            findInPage = FindInPageState(),
            zapper = ZapperUiState(),
            readerArticle = null,
            isReaderLoading = false,
            externalAppPrompt = if (previousActive != tabId) null else state.externalAppPrompt,
            httpsErrorPrompt = if (previousActive != tabId) null else state.httpsErrorPrompt,
            permissionPrompt = if (previousActive != tabId) null else state.permissionPrompt,
            sslErrorPrompt = if (previousActive != tabId) null else state.sslErrorPrompt,
            httpAuthPrompt = if (previousActive != tabId) null else state.httpAuthPrompt,
            jsDialogPrompt = if (previousActive != tabId) null else state.jsDialogPrompt,
            pendingPinCloseTarget = null,
            immediateExternalReturnTabId = if (tabId != state.immediateExternalReturnTabId) {
                null
            } else {
                state.immediateExternalReturnTabId
            },
            isExitConfirmDialogVisible = false
        )
    }
    if (!target.isPrivate) {
        _uiState.value.tabs.firstOrNull { it.id == tabId }?.let { persistTab(it) }
    }
    pool.setActiveTab(tabId)
    syncActiveTabProgressAndBlocked(tabId)
    applyResolvedSettingsToTab(tabId, reloadIfModeChanged = true)
}

internal fun BrowserViewModel.switchAdjacentTabImpl(direction: Int) {
    val list = _uiState.value.loadedNavigableTabs
    if (list.size < 2) return
    val currentIdx = list.indexOfFirst { it.id == _uiState.value.activeTabId }
    if (currentIdx < 0) return
    val nextIdx = (currentIdx + direction).coerceIn(0, list.lastIndex)
    if (nextIdx != currentIdx) {
        selectTab(list[nextIdx].id)
    }
}

internal fun BrowserViewModel.closeTabImpl(tabId: String) {
    closeTabInternal(tabId, allowDeletingPinned = false)
}

internal fun BrowserViewModel.deletePinnedTabImpl(tabId: String) {
    closeTabInternal(tabId, allowDeletingPinned = true)
}

internal fun BrowserViewModel.closeTabInternal(
    tabId: String,
    allowDeletingPinned: Boolean,
    showClosedSnackbar: Boolean = true,
    explicitPreferredTabId: String? = null,
    allowCrossModePreferred: Boolean = false,
    selectStartPageAfterClose: Boolean = false
) {
    val state = _uiState.value
    val closing = state.tabs.firstOrNull { it.id == tabId } ?: return
    if (!allowDeletingPinned && !closing.isPrivate && (closing.isPinned || closing.isBoundWorkspaceTab)) {
        closePinnedOrBoundTab(tabId)
        return
    }
    val remaining = state.tabs.filterNot { it.id == tabId }
    val wasActiveClosing = state.activeTabId == tabId
    val clearAllPrivateState = closing.isPrivate && remaining.none { it.isPrivate }
    val keepExitingThumbnailBriefly = wasActiveClosing && !closing.isStartPage && !clearAllPrivateState

    if (wasActiveClosing) {
        stopActiveZapperIfRunning()
        readerExtractJob?.cancel()
        readerExtractJob = null
        pool.getExisting(tabId)?.clearFindMatches()
        if (keepExitingThumbnailBriefly) {
            captureThumbnailFor(tabId)
        }
    }
    pool.remove(tabId)
    app.userscriptBridge.cancelCallsForTab(tabId)
    progressByTab.remove(tabId)
    blockedCountByTab.remove(tabId)
    lastRecordedHistoryUrlByTab.remove(tabId)
    lastRecordedHistoryTitleByTab.remove(tabId)
    pendingProgrammaticHttpsUpgrades.remove(tabId)
    cosmeticExceptionsByTab.remove(tabId)
    spaCheckJobByTab.remove(tabId)?.cancel()
    pageStartedInjectJobByTab.remove(tabId)?.cancel()
    pageFinishedInjectJobByTab.remove(tabId)?.cancel()
    loadErrorDiagJobByTab.remove(tabId)?.cancel()
    if (keepExitingThumbnailBriefly) {
        // Keep the final snapshot long enough for the 280ms tab-strip slide-out transition
        viewModelScope.launch {
            delay(350)
            _thumbnails.update { current ->
                if (tabId in current.bitmaps && _uiState.value.tabs.none { it.id == tabId }) {
                    current.copy(bitmaps = current.bitmaps - tabId)
                } else {
                    current
                }
            }
        }
    } else {
        _thumbnails.update { current ->
            if (tabId in current.bitmaps) current.copy(bitmaps = current.bitmaps - tabId) else current
        }
    }

    if (activeMediaTabId == tabId || closing.isPlayingMedia) {
        handoffOrStopMediaService(tabId, candidateTabs = remaining)
    }

    if (!closing.isPrivate) {
        val shouldPushPinnedDelete = closing.isPinned && !closing.isBoundWorkspaceTab
        viewModelScope.launch {
            tabDbMutex.withLock {
                db.tabDao().deleteById(tabId)
            }
            if (shouldPushPinnedDelete) {
                app.mozillaSyncCoordinator.scheduleSwiftfoxPush()
            }
        }
    } else {
        app.faviconRepository.clearPrivateTabIcon(tabId)
        if (clearAllPrivateState) {
            app.faviconRepository.clearAllPrivateIcons()
            synchronized(privateUserscriptStorageLock) {
                privateSessionGeneration.incrementAndGet()
                privateUserscriptStorage.clear()
                privateDeletedUserscriptKeys.clear()
            }
            pool.clearPrivateProfileData()
        }
    }

    val fallbackSpaceId = if (closing.isEssentialTab || closing.spaceId == WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID) {
        state.activeSpaceId
    } else {
        closing.spaceId
    }
    var tabsAfterClose = remaining
    var persistedStartPageTab: BrowserTabUi? = null
    val nextActiveId = when {
        state.activeTabId != tabId -> state.activeTabId
        selectStartPageAfterClose -> {
            val existingBlank = WorkspaceTabResolver.findReusableBlankTab(
                tabs = remaining,
                activeTabId = null,
                spaceId = fallbackSpaceId,
                isPrivate = closing.isPrivate
            )
            if (existingBlank != null) {
                val updatedBlank = existingBlank.copy(
                    lastAccessedAt = System.currentTimeMillis(),
                    loadError = null
                )
                persistedStartPageTab = updatedBlank
                tabsAfterClose = remaining.map { if (it.id == existingBlank.id) updatedBlank else it }
                updatedBlank.id
            } else {
                val resolvedMode = SiteModeResolver.resolve(null, null, state.activeProfile)
                val freshStartTab = BrowserTabUi(
                    id = UUID.randomUUID().toString(),
                    spaceId = fallbackSpaceId,
                    title = "New Tab",
                    url = OmniboxEngine.NEW_TAB_URL,
                    isPrivate = closing.isPrivate,
                    resolvedSiteMode = resolvedMode,
                    lastAccessedAt = System.currentTimeMillis()
                )
                persistedStartPageTab = freshStartTab
                tabsAfterClose = remaining + freshStartTab
                freshStartTab.id
            }
        }
        else -> WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = remaining,
            activeSpaceId = fallbackSpaceId,
            isPrivateView = closing.isPrivate,
            preferredTabId = explicitPreferredTabId ?: closing.parentTabId,
            allowCrossModePreferred = allowCrossModePreferred
        )
    }
    val nextTab = nextActiveId?.let { id -> tabsAfterClose.firstOrNull { it.id == id } }

    cancelTabSecurityPrompts(tabIds = setOf(tabId), clearAll = state.activeTabId == tabId)

    val prevRecentlyClosedIcon = _uiState.value.recentlyClosedTab?.customIcon
    val prevAutoClearedIcons = _uiState.value.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
    val shouldShowClosedSnackbar = showClosedSnackbar && !closing.isPrivate && !closing.isStartPage
    _uiState.update { current ->
        val wasActive = current.activeTabId == tabId
        val nextIsPrivateView = if (wasActive && nextTab != null) {
            nextTab.isPrivate
        } else {
            current.isPrivateView
        }
        val nextActiveSpaceId = if (
            wasActive &&
            nextTab != null &&
            !nextTab.isPrivate &&
            nextTab.spaceId != WorkspaceTabResolver.ESSENTIAL_GLOBAL_SPACE_ID &&
            current.spaces.any { it.id == nextTab.spaceId } &&
            (
                !nextTab.isEssentialTab ||
                    current.essentialsForSpace(current.activeSpaceId).none { it.id == nextTab.essentialId }
                )
        ) {
            nextTab.spaceId
        } else {
            current.activeSpaceId
        }
        current.copy(
            tabs = tabsAfterClose,
            activeTabId = nextActiveId,
            isPrivateView = nextIsPrivateView,
            activeSpaceId = nextActiveSpaceId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - tabId,
            privateSiteOverrides = if (clearAllPrivateState) emptyMap() else current.privateSiteOverrides,
            privateZappedRules = if (clearAllPrivateState) emptyMap() else current.privateZappedRules,
            recentlyClosedTab = if (shouldShowClosedSnackbar) closing else null,
            recentlyResetSiteOverride = null,
            recentlyAutoClearedTabs = null,
            snackbarMessage = if (shouldShowClosedSnackbar) "Closed ${closing.displayTitle}" else null,
            snackbarId = if (shouldShowClosedSnackbar) snackbarCounter.incrementAndGet() else current.snackbarId,
            zapper = if (wasActive) ZapperUiState() else current.zapper,
            readerArticle = if (wasActive) null else current.readerArticle,
            isReaderLoading = if (wasActive) false else current.isReaderLoading,
            findInPage = if (wasActive) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (wasActive) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (wasActive) false else current.isSiteRulesOpen,
            contextMenuHit = if (wasActive) null else current.contextMenuHit,
            installSheetCandidate = if (wasActive) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId == tabId || wasActive) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId == tabId || wasActive) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId == tabId || wasActive) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId == tabId || wasActive) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId == tabId || wasActive) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId == tabId || wasActive) null else current.jsDialogPrompt,
            immediateExternalReturnTabId = if (
                current.immediateExternalReturnTabId == tabId ||
                (wasActive && nextActiveId != current.immediateExternalReturnTabId)
            ) {
                null
            } else {
                current.immediateExternalReturnTabId
            },
            isExitConfirmDialogVisible = false
        )
    }
    if (!closing.isPrivate) {
        persistedStartPageTab?.let { persistTab(it) }
    }
    // Clean up after _uiState has dropped the closing tab (and any superseded recentlyClosedTab)
    cleanupUnusedCustomImage(prevRecentlyClosedIcon)
    prevAutoClearedIcons.forEach(::cleanupUnusedCustomImage)
    if (!closing.isPrivate && !shouldShowClosedSnackbar) {
        cleanupUnusedCustomImage(closing.customIcon)
    }

    if (nextActiveId != null && nextActiveId != state.activeTabId) {
        pool.setActiveTab(nextActiveId)
        syncActiveTabProgressAndBlocked(nextActiveId)
        applyResolvedSettingsToTab(nextActiveId, reloadIfModeChanged = true)
    } else if (nextActiveId == null) {
        if (closing.isPrivate) {
            val validSpaceId = _uiState.value.spaces
                .firstOrNull { it.id == _uiState.value.activeSpaceId }?.id
                ?: _uiState.value.spaces.firstOrNull()?.id
                ?: SwiftfoxDatabase.DEFAULT_SPACE_ID
            // Exit Private view cleanly back to the active normal Space so activeTab is never null
            selectSpace(validSpaceId)
        } else {
            createTab(spaceId = fallbackSpaceId, isPrivate = false, selectImmediately = true)
        }
    } else {
        syncActiveTabProgressAndBlocked(nextActiveId)
    }
}

internal fun BrowserViewModel.undoCloseTabImpl() {
    val closed = _uiState.value.recentlyClosedTab ?: return
    val validSpaceId = _uiState.value.spaces
        .firstOrNull { it.id == closed.spaceId }?.id
        ?: _uiState.value.activeSpaceId
    _uiState.update { it.copy(recentlyClosedTab = null, snackbarMessage = null) }
    createTab(
        url = closed.url,
        isPrivate = false,
        spaceId = validSpaceId,
        selectImmediately = true,
        isPinned = closed.isPinned,
        customIcon = closed.customIcon,
        customTitle = closed.customTitle,
        pinnedUrl = closed.pinnedUrl,
        folderId = closed.folderId,
        openedFromExternalApp = closed.openedFromExternalApp
    )
}

/**
 * Switches the active workspace shown on the New Tab / Start Page (updating Essentials & Pins)
 * without opening a new tab or leaving the Start Page.
 */

internal fun BrowserViewModel.touchTabLastAccessed(
    tabId: String,
    persistIfNormal: Boolean = true,
    nowMs: Long = System.currentTimeMillis()
) {
    val existing = _uiState.value.tabs.firstOrNull { it.id == tabId } ?: return
    if (existing.isUnloaded) return
    val updated = existing.copy(lastAccessedAt = nowMs)
    updateTab(tabId) {
        if (it.isUnloaded) it else it.copy(lastAccessedAt = nowMs)
    }
    if (persistIfNormal && !updated.isPrivate) {
        persistTab(updated)
    }
}

internal fun BrowserViewModel.runAutoClearStaleTabsIfNeededImpl(nowMs: Long = System.currentTimeMillis()) {
    val state = _uiState.value
    val plan = TabAutoClearPolicy.evaluate(
        tabs = state.tabs,
        activeTabId = state.activeTabId,
        normalThresholdMs = state.settings.tabAutoClearDuration.durationMs,
        nowMs = nowMs
    )
    if (!plan.hasAnyChanges) return

    val expiredPrivateIds = plan.expiredPrivateTabIds.toSet()
    val expiredRegularIds = plan.expiredRegularTabs.mapTo(mutableSetOf()) { it.id }
    val boundIdsToUnload = plan.expiredPinnedOrBoundTabs
        .filter { it.isBoundWorkspaceTab }
        .mapTo(mutableSetOf()) { it.id }
    val localPinIdsToUnload = plan.expiredPinnedOrBoundTabs
        .filter { !it.isBoundWorkspaceTab && it.isPinned }
        .mapTo(mutableSetOf()) { it.id }
    val allRemovedIds = expiredPrivateIds + expiredRegularIds + boundIdsToUnload
    val allAffectedIds = allRemovedIds + localPinIdsToUnload

    allAffectedIds.forEach { id ->
        releaseTabSessionResources(id, wasActive = id == state.activeTabId)
    }
    expiredPrivateIds.forEach { app.faviconRepository.clearPrivateTabIcon(it) }
    _thumbnails.update { current ->
        current.copy(bitmaps = current.bitmaps - allAffectedIds)
    }

    val unloadedLocals = mutableListOf<BrowserTabUi>()
    val updatedTabs = buildList {
        for (tab in state.tabs) {
            when {
                tab.id in allRemovedIds -> Unit
                tab.id in localPinIdsToUnload -> {
                    val unloaded = WorkspaceTabResolver.toUnloadedPinnedTab(tab)
                    unloadedLocals += unloaded
                    add(unloaded)
                }
                else -> add(tab)
            }
        }
    }

    val hadPrivate = state.tabs.any { it.isPrivate }
    val remainingHasPrivate = updatedTabs.any { it.isPrivate }
    val clearAllPrivateState = hadPrivate && !remainingHasPrivate && expiredPrivateIds.isNotEmpty()
    if (clearAllPrivateState) {
        app.faviconRepository.clearAllPrivateIcons()
        synchronized(privateUserscriptStorageLock) {
            privateSessionGeneration.incrementAndGet()
            privateUserscriptStorage.clear()
            privateDeletedUserscriptKeys.clear()
        }
        pool.clearPrivateProfileData()
    }

    if (activeMediaTabId in allAffectedIds || state.tabs.any { it.id in allAffectedIds && it.isPlayingMedia }) {
        handoffOrStopMediaService(
            activeMediaTabId ?: "",
            candidateTabs = updatedTabs.filter { !it.isUnloaded }
        )
    }
    val activeWasAffected = state.activeTabId != null && state.activeTabId in allAffectedIds

    val exitedPrivateView = state.isPrivateView && !remainingHasPrivate
    val validSpaceId = state.spaces.firstOrNull { it.id == state.activeSpaceId }?.id
        ?: state.spaces.firstOrNull()?.id
        ?: SwiftfoxDatabase.DEFAULT_SPACE_ID
    val nextIsPrivateView = if (exitedPrivateView) false else state.isPrivateView
    val nextActiveId = when {
        !activeWasAffected && !exitedPrivateView -> state.activeTabId
        else -> WorkspaceTabResolver.resolveFallbackTabId(
            remainingTabs = updatedTabs,
            activeSpaceId = validSpaceId,
            isPrivateView = nextIsPrivateView
        )
    }

    val autoClearMsg = TabAutoClearPolicy.formatAutoClearMessage(
        regularCount = plan.expiredRegularTabs.size,
        pinnedOrBoundCount = plan.expiredPinnedOrBoundTabs.size
    )
    val newSnapshot = if (autoClearMsg != null) {
        AutoClearedTabsSnapshot(
            regularTabs = plan.expiredRegularTabs,
            pinnedOrBoundTabs = plan.expiredPinnedOrBoundTabs
        )
    } else {
        null
    }
    val prevClosedIcon = if (autoClearMsg != null) state.recentlyClosedTab?.customIcon else null
    val prevAutoClearedIcons = if (autoClearMsg != null) {
        state.recentlyAutoClearedTabs?.allCustomIcons.orEmpty()
    } else {
        emptyList()
    }

    cancelTabSecurityPrompts(tabIds = allAffectedIds, clearAll = activeWasAffected || exitedPrivateView)
    _uiState.update { current ->
        current.copy(
            tabs = updatedTabs,
            activeTabId = nextActiveId,
            pwaCandidatesByTab = current.pwaCandidatesByTab - allAffectedIds,
            activeSpaceId = if (exitedPrivateView) validSpaceId else current.activeSpaceId,
            isPrivateView = nextIsPrivateView,
            privateSiteOverrides = if (clearAllPrivateState) emptyMap() else current.privateSiteOverrides,
            privateZappedRules = if (clearAllPrivateState) emptyMap() else current.privateZappedRules,
            pendingPinCloseTarget = if (current.pendingPinCloseTarget?.tabId in allAffectedIds) null else current.pendingPinCloseTarget,
            recentlyClosedTab = if (autoClearMsg != null) null else current.recentlyClosedTab,
            recentlyResetSiteOverride = if (autoClearMsg != null) null else current.recentlyResetSiteOverride,
            recentlyAutoClearedTabs = newSnapshot ?: current.recentlyAutoClearedTabs,
            snackbarMessage = autoClearMsg ?: current.snackbarMessage,
            snackbarId = if (autoClearMsg != null) snackbarCounter.incrementAndGet() else current.snackbarId,
            zapper = if (activeWasAffected || exitedPrivateView) ZapperUiState() else current.zapper,
            readerArticle = if (activeWasAffected || exitedPrivateView) null else current.readerArticle,
            isReaderLoading = if (activeWasAffected || exitedPrivateView) false else current.isReaderLoading,
            findInPage = if (activeWasAffected || exitedPrivateView) FindInPageState() else current.findInPage,
            isShieldSheetOpen = if (activeWasAffected || exitedPrivateView) false else current.isShieldSheetOpen,
            isSiteRulesOpen = if (activeWasAffected || exitedPrivateView) false else current.isSiteRulesOpen,
            contextMenuHit = if (activeWasAffected || exitedPrivateView) null else current.contextMenuHit,
            installSheetCandidate = if (activeWasAffected || exitedPrivateView) null else current.installSheetCandidate,
            externalAppPrompt = if (current.externalAppPrompt?.tabId in allAffectedIds || activeWasAffected || exitedPrivateView) null else current.externalAppPrompt,
            httpsErrorPrompt = if (current.httpsErrorPrompt?.tabId in allAffectedIds || activeWasAffected || exitedPrivateView) null else current.httpsErrorPrompt,
            permissionPrompt = if (current.permissionPrompt?.tabId in allAffectedIds || activeWasAffected || exitedPrivateView) null else current.permissionPrompt,
            sslErrorPrompt = if (current.sslErrorPrompt?.tabId in allAffectedIds || activeWasAffected || exitedPrivateView) null else current.sslErrorPrompt,
            httpAuthPrompt = if (current.httpAuthPrompt?.tabId in allAffectedIds || activeWasAffected || exitedPrivateView) null else current.httpAuthPrompt,
            jsDialogPrompt = if (current.jsDialogPrompt?.tabId in allAffectedIds || activeWasAffected || exitedPrivateView) null else current.jsDialogPrompt
        )
    }

    cleanupUnusedCustomImage(prevClosedIcon)
    prevAutoClearedIcons.forEach(::cleanupUnusedCustomImage)

    val dbDeletes = (expiredRegularIds + boundIdsToUnload).toList()
    if (dbDeletes.isNotEmpty() || unloadedLocals.isNotEmpty()) {
        val unloadedEntities = unloadedLocals.map { unloaded ->
            toTabEntity(unloaded, computeNormalTabOrderIndex(updatedTabs, unloaded))
        }
        viewModelScope.launch {
            tabDbMutex.withLock {
                if (dbDeletes.isNotEmpty()) {
                    db.tabDao().deleteByIds(dbDeletes)
                }
                if (unloadedEntities.isNotEmpty()) {
                    val liveIds = _uiState.value.tabs.mapTo(mutableSetOf()) { it.id }
                    val liveUnloaded = unloadedEntities.filter { it.id in liveIds }
                    if (liveUnloaded.isNotEmpty()) {
                        db.tabDao().upsertAll(liveUnloaded)
                    }
                }
            }
        }
    }

    if (activeWasAffected || exitedPrivateView) {
        if (nextActiveId != null) {
            pool.setActiveTab(nextActiveId)
            syncActiveTabProgressAndBlocked(nextActiveId)
            applyResolvedSettingsToTab(nextActiveId, reloadIfModeChanged = true)
        } else if (!nextIsPrivateView) {
            createTab(
                spaceId = validSpaceId,
                isPrivate = false,
                selectImmediately = true,
                closeFoldedSidebar = false,
                closeTabSwitcher = false
            )
        }
    }
}

internal fun BrowserViewModel.restoreAutoClearedTabsImpl() {
    val state = _uiState.value
    val snapshot = state.recentlyAutoClearedTabs ?: return
    val now = System.currentTimeMillis()
    val validSpaceIds = state.spaces.mapTo(mutableSetOf()) { it.id }
    val fallbackSpaceId = state.spaces.firstOrNull { it.id == state.activeSpaceId }?.id
        ?: state.spaces.firstOrNull()?.id
        ?: SwiftfoxDatabase.DEFAULT_SPACE_ID
    val validEssIds = state.essentials.mapTo(mutableSetOf()) { it.id }
    val validZenIds = state.zenPinnedItems.mapTo(mutableSetOf()) { it.id }
    val profile = state.activeProfile
    val existingIds = state.tabs.mapTo(mutableSetOf()) { it.id }
    val existingEssIds = state.tabs.mapNotNullTo(mutableSetOf()) { if (!it.isPrivate) it.essentialId else null }
    val existingZenIds = state.tabs.mapNotNullTo(mutableSetOf()) { if (!it.isPrivate) it.zenPinnedId else null }

    val restoredAdditions = mutableListOf<BrowserTabUi>()
    val wokenLocalPinsById = mutableMapOf<String, BrowserTabUi>()
    val droppedIcons = mutableListOf<String>()

    fun restoreTabSnapshot(
        source: BrowserTabUi,
        spaceId: String = source.spaceId,
        url: String = source.url,
        title: String = source.title,
        siteModeOverride: SiteMode? = source.siteModeOverride,
        nextRevision: Int = source.sessionRevision + 1
    ): BrowserTabUi {
        val host = OmniboxEngine.normalizeHost(OmniboxEngine.extractHost(url))
        val siteOverride = SiteModeResolver.parseOrNull(effectiveSiteOverride(host, false)?.siteModeOverride)
        return source.copy(
            spaceId = spaceId,
            url = url,
            title = title,
            siteModeOverride = siteModeOverride,
            isUnloaded = false,
            isLoading = false,
            progress = 0,
            isPlayingMedia = false,
            isPlayingVideo = false,
            isReaderAvailable = false,
            darkReaderSkippedNative = false,
            loadError = null,
            resolvedSiteMode = SiteModeResolver.resolve(siteModeOverride, siteOverride, profile),
            lastAccessedAt = now,
            sessionRevision = nextRevision
        )
    }

    for (tab in snapshot.regularTabs) {
        if (tab.id in existingIds) {
            tab.customIcon?.let(droppedIcons::add)
            continue
        }
        val resolvedSpaceId = if (tab.spaceId in validSpaceIds) tab.spaceId else fallbackSpaceId
        restoredAdditions += restoreTabSnapshot(tab, spaceId = resolvedSpaceId)
    }

    for (tab in snapshot.pinnedOrBoundTabs) {
        when {
            tab.essentialId != null -> {
                if (tab.essentialId in validEssIds && tab.essentialId !in existingEssIds) {
                    existingEssIds += tab.essentialId
                    restoredAdditions += restoreTabSnapshot(tab)
                } else {
                    tab.customIcon?.let(droppedIcons::add)
                }
            }
            tab.zenPinnedId != null -> {
                if (tab.zenPinnedId in validZenIds && tab.zenPinnedId !in existingZenIds && tab.spaceId in validSpaceIds) {
                    existingZenIds += tab.zenPinnedId
                    restoredAdditions += restoreTabSnapshot(tab)
                } else {
                    tab.customIcon?.let(droppedIcons::add)
                }
            }
            tab.isPinned -> {
                val currentUnloaded = state.tabs.firstOrNull {
                    it.id == tab.id && !it.isPrivate && it.isPinned && it.isUnloaded
                }
                if (currentUnloaded != null) {
                    wokenLocalPinsById[tab.id] = restoreTabSnapshot(
                        source = currentUnloaded,
                        url = tab.url,
                        title = tab.title,
                        siteModeOverride = currentUnloaded.siteModeOverride,
                        nextRevision = currentUnloaded.sessionRevision + 1
                    )
                }
            }
        }
    }

    val nextTabs = state.tabs.map { wokenLocalPinsById[it.id] ?: it } + restoredAdditions
    _uiState.update {
        it.copy(
            tabs = nextTabs,
            recentlyAutoClearedTabs = null,
            snackbarMessage = null
        )
    }
    droppedIcons.forEach(::cleanupUnusedCustomImage)

    val toPersist = wokenLocalPinsById.values + restoredAdditions
    if (toPersist.isNotEmpty()) {
        val entities = toPersist.map { restored ->
            toTabEntity(restored, computeNormalTabOrderIndex(nextTabs, restored))
        }
        viewModelScope.launch {
            tabDbMutex.withLock {
                val liveIds = _uiState.value.tabs.mapTo(mutableSetOf()) { it.id }
                val liveEntities = entities.filter { it.id in liveIds }
                if (liveEntities.isNotEmpty()) {
                    db.tabDao().upsertAll(liveEntities)
                }
            }
        }
    }
}

// Mozilla / Zen Sync & Chrome Bookmark Interop actions
