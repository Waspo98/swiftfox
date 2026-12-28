package app.overbay.swiftfox.ui.browser

import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import app.overbay.swiftfox.ui.components.bottomSafeChrome
import app.overbay.swiftfox.ui.components.horizontalSafeChrome
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.overbay.swiftfox.data.prefs.DevicePosture
import app.overbay.swiftfox.data.prefs.ToolbarPlacement
import app.overbay.swiftfox.engine.BrowserSession
import app.overbay.swiftfox.engine.ContextMenuHit
import app.overbay.swiftfox.engine.ExternalAppPrompt
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.features.omnibox.OmniboxSuggestion
import app.overbay.swiftfox.features.reader.ReaderArticle
import app.overbay.swiftfox.ui.components.ContextMenuBottomSheet
import app.overbay.swiftfox.ui.components.ExitBrowserConfirmationDialog
import app.overbay.swiftfox.ui.components.ExternalAppDialog
import app.overbay.swiftfox.ui.components.HttpBasicAuthDialog
import app.overbay.swiftfox.ui.components.HttpsFallbackDialog
import app.overbay.swiftfox.ui.components.SitePermissionDialog
import app.overbay.swiftfox.ui.components.SslCertificateErrorDialog
import app.overbay.swiftfox.ui.components.WebJsDialog
import app.overbay.swiftfox.ui.reader.ReaderModeOverlay
import app.overbay.swiftfox.ui.settings.BookmarksOverlay
import app.overbay.swiftfox.ui.settings.DownloadsOverlay
import app.overbay.swiftfox.ui.settings.FilterListsOverlay
import app.overbay.swiftfox.ui.settings.HistoryOverlay
import app.overbay.swiftfox.ui.settings.SettingsScreen
import app.overbay.swiftfox.ui.settings.UserscriptsOverlay
import app.overbay.swiftfox.ui.sheets.SiteRulesSheet
import app.overbay.swiftfox.ui.sheets.SiteShieldSheet
import app.overbay.swiftfox.ui.sync.FxAAuthWebViewOverlay
import app.overbay.swiftfox.ui.sync.QrPairingOverlay
import app.overbay.swiftfox.ui.sync.SyncOverlay
import app.overbay.swiftfox.ui.sync.SyncedTabsOverlay
import app.overbay.swiftfox.ui.tabs.ClosePinnedTabConfirmationDialog
import app.overbay.swiftfox.ui.tabs.SpacesTabSwitcher
import app.overbay.swiftfox.ui.tabs.WorkspaceItemCallbacks
import app.overbay.swiftfox.ui.theme.rememberReduceMotion
import app.overbay.swiftfox.ui.webapps.WebAppInstallSheet
import app.overbay.swiftfox.ui.webapps.WebAppsOverlay
import app.overbay.swiftfox.ui.zapper.ZappedRulesOverlay
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun BrowserScreen(
    state: BrowserUiState,
    thumbnailsFlow: StateFlow<TabThumbnailsSnapshot>,
    viewModel: BrowserViewModel,
    onShareUrl: (String, Int) -> Unit,
    onCopyText: (String) -> Unit,
    onPrintPage: () -> Unit,
    onEnterPip: () -> Unit,
    onOpenDefaultBrowserSettings: () -> Unit,
    onExitFullscreenVideo: () -> Unit,
    onExitApp: (afterDialogDismiss: Boolean) -> Unit
) {
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    val activeTab = state.activeTab
    val isShieldSheetVisible = state.isShieldSheetOpen &&
        activeTab != null &&
        !activeTab.isStartPage &&
        activeTab.displayHost.isNotBlank()
    val isSiteRulesVisible = state.isSiteRulesOpen &&
        activeTab != null &&
        !activeTab.isStartPage &&
        activeTab.displayHost.isNotBlank()
    val isModalSheetShowing = isShieldSheetVisible || isSiteRulesVisible

    LaunchedEffect(state.snackbarId, state.snackbarMessage, isModalSheetShowing) {
        val msg = state.snackbarMessage
        if (msg == null || isModalSheetShowing) {
            snackbarHostState.currentSnackbarData?.dismiss()
            return@LaunchedEffect
        }
        snackbarHostState.currentSnackbarData?.dismiss()
        val actionLabel = when {
            state.recentlyAutoClearedTabs != null -> "Restore"
            state.recentlyClosedTab != null || state.recentlyResetSiteOverride != null -> "Undo"
            else -> null
        }
        val duration = if (state.recentlyAutoClearedTabs != null) {
            SnackbarDuration.Long
        } else {
            SnackbarDuration.Short
        }
        val result = snackbarHostState.showSnackbar(
            message = msg,
            actionLabel = actionLabel,
            duration = duration
        )
        if (result == SnackbarResult.ActionPerformed) {
            when {
                state.recentlyAutoClearedTabs != null -> viewModel.restoreAutoClearedTabs()
                state.recentlyClosedTab != null -> viewModel.undoCloseTab()
                state.recentlyResetSiteOverride != null -> viewModel.undoResetSiteOverride()
                else -> viewModel.clearSnackbar()
            }
        } else {
            viewModel.clearSnackbar()
        }
    }

    // Predictive & System Back handling
    val shouldHandleBack = state.isFullscreenVideo ||
        state.fxaAuthUrl != null ||
        state.isQrPairingOpen ||
        state.zapper.isActive ||
        state.isReaderLoading ||
        state.readerArticle != null ||
        state.isShieldSheetOpen ||
        state.isSiteRulesOpen ||
        state.isOmniboxFocused ||
        state.activeOverlay != BrowserOverlay.NONE ||
        state.isFoldedSidebarOpen ||
        state.findInPage.visible ||
        state.canActiveTabGoBack ||
        state.canImmediateExternalBackExit ||
        state.settings.confirmExitOnBack

    BackHandler(enabled = shouldHandleBack) {
        // Match visual Z-order: top-most visible overlay/sheet closes before drawer/WebView underneath
        when {
            state.isFullscreenVideo -> onExitFullscreenVideo()
            state.fxaAuthUrl != null -> viewModel.cancelFxAAuth()
            state.isQrPairingOpen -> viewModel.closeQrPairing()
            state.isShieldSheetOpen -> viewModel.toggleShieldSheet(false)
            state.isSiteRulesOpen -> viewModel.toggleSiteRulesSheet(false)
            state.isOmniboxFocused -> viewModel.dismissOmnibox()
            state.isReaderLoading -> viewModel.cancelReaderLoading()
            state.readerArticle != null -> viewModel.closeReaderMode()
            state.activeOverlay != BrowserOverlay.NONE -> viewModel.navigateBackFromOverlay()
            state.isFoldedSidebarOpen -> viewModel.setFoldedSidebarOpen(false)
            state.zapper.isActive -> viewModel.stopElementZapper()
            state.findInPage.visible -> viewModel.closeFindInPage()
            else -> {
                when (viewModel.handleSystemBackNavigation()) {
                    SystemBackOutcome.CONSUMED -> Unit
                    SystemBackOutcome.EXIT_TO_CALLING_APP -> onExitApp(false)
                    SystemBackOutcome.CONFIRM_EXIT -> viewModel.showExitConfirmDialog()
                    SystemBackOutcome.EXIT_IMMEDIATELY -> onExitApp(false)
                }
            }
        }
    }

    val primaryArgb = MaterialTheme.colorScheme.primary.toArgb()
    val primaryAccentHex = remember(primaryArgb) {
        String.format(Locale.ROOT, "#%06X", 0xFFFFFF and primaryArgb)
    }

    val reduceMotion = rememberReduceMotion()

    val posture = state.windowState.posture
    val activeProfile = state.activeProfile
    val effectivePlacement = if (posture == DevicePosture.FOLDED && activeProfile.toolbarPlacement.unfoldedOnly) {
        ToolbarPlacement.SPLIT
    } else {
        activeProfile.toolbarPlacement
    }
    val hideChrome = state.isInPictureInPicture || state.isFullscreenVideo
    val isSidebarToolbarActive = !hideChrome &&
        posture == DevicePosture.UNFOLDED &&
        activeProfile.showSpacesSidebar &&
        activeProfile.toolbarInSidebar
    val isFloatingPillActive = !hideChrome &&
        !isSidebarToolbarActive &&
        posture == DevicePosture.UNFOLDED &&
        effectivePlacement == ToolbarPlacement.FLOATING_PILL
    val hasBottomToolbar = !hideChrome &&
        !isSidebarToolbarActive &&
        !isFloatingPillActive &&
        (effectivePlacement == ToolbarPlacement.SPLIT || effectivePlacement == ToolbarPlacement.BOTTOM)
    val isNonOmniboxFullscreenOverlayOpen = state.activeOverlay != BrowserOverlay.NONE ||
        state.isQrPairingOpen ||
        state.fxaAuthUrl != null ||
        state.readerArticle != null
    val isAnyFullscreenOverlayOpen = isNonOmniboxFullscreenOverlayOpen ||
        state.isOmniboxFocused

    var omniboxLaunchContext by remember { mutableStateOf<OmniboxLaunchContext?>(null) }
    var omniboxClosedByNavigation by remember { mutableStateOf(false) }
    var isOmniboxFadeOnlyExit by remember { mutableStateOf(false) }
    val omniboxProgress = remember { Animatable(if (state.isOmniboxFocused) 1f else 0f) }
    var isOmniboxMounted by remember { mutableStateOf(state.isOmniboxFocused) }

    val density = LocalDensity.current
    val collapseScope = rememberCoroutineScope()
    val collapseBridge = remember(density) {
        with(density) {
            ToolbarCollapseBridge(
                controller = ToolbarScrollCollapseController(
                    topRevealThresholdPx = 8.dp.roundToPx(),
                    reversalDeadzonePx = 10.dp.toPx(),
                    reversalConfirmDistancePx = 14.dp.toPx()
                ),
                sideRailTravelPx = 56.dp.toPx(),
                minExtraOverflowPx = 48.dp.roundToPx(),
                minScrollableFloorPx = 160.dp.roundToPx()
            )
        }
    }
    val pullToRefreshVisualState = remember(density) {
        PullToRefreshVisualState(
            triggerDistancePx = with(density) { 72.dp.toPx() }
        )
    }

    val keepFloatingPillCollapsedForOmnibox = isFloatingPillActive &&
        (state.isOmniboxFocused || isOmniboxMounted) &&
        omniboxLaunchContext?.fromCollapsedFloatingPill == true
    val forceExpandToolbars = hideChrome ||
        isSidebarToolbarActive ||
        !state.settings.hideToolbarsOnScroll ||
        activeTab == null ||
        activeTab.isStartPage ||
        isNonOmniboxFullscreenOverlayOpen ||
        (state.isOmniboxFocused && !keepFloatingPillCollapsedForOmnibox) ||
        state.isShieldSheetOpen ||
        state.isSiteRulesOpen ||
        state.isFoldedSidebarOpen ||
        state.findInPage.visible ||
        state.zapper.isActive ||
        state.isReaderLoading ||
        state.externalAppPrompt != null ||
        state.httpsErrorPrompt != null ||
        state.permissionPrompt != null

    val imeInsets = WindowInsets.ime
    val isImeVisible by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > 0 }
    }
    val suppressFullViewportAtRest = forceExpandToolbars || isImeVisible

    val currentHideToolbarsOnScroll by rememberUpdatedState(state.settings.hideToolbarsOnScroll)
    val currentForceExpandToolbars by rememberUpdatedState(forceExpandToolbars)
    val currentSuppressFullViewportAtRest by rememberUpdatedState(suppressFullViewportAtRest)
    val currentActiveTabId by rememberUpdatedState(activeTab?.id)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)

    fun animateCollapseTo(target: Float, instant: Boolean = false) {
        collapseBridge.snapJob?.cancel()
        collapseBridge.cancelFlingWork()
        val clampedTarget = target.coerceIn(0f, 1f)
        if (instant || currentReduceMotion) {
            collapseBridge.applyProgress(clampedTarget, expandedViewport = clampedTarget > 0.001f)
            return
        }
        val start = collapseBridge.renderedProgress
        if (kotlin.math.abs(start - clampedTarget) < 0.002f) {
            collapseBridge.applyProgress(clampedTarget, expandedViewport = clampedTarget > 0.001f)
            return
        }
        collapseBridge.snapJob = collapseScope.launch {
            val anim = Animatable(start)
            val remainingFraction = kotlin.math.abs(clampedTarget - start)
            val durationMs = (170f * remainingFraction).roundToInt().coerceIn(70, 170)
            anim.animateTo(
                targetValue = clampedTarget,
                animationSpec = tween(durationMillis = durationMs, easing = EmphasizedDecelerateEasing)
            ) {
                collapseBridge.applyProgress(value, expandedViewport = true)
            }
            collapseBridge.applyProgress(clampedTarget, expandedViewport = clampedTarget > 0.001f)
        }
    }

    LaunchedEffect(forceExpandToolbars, activeTab?.id, effectivePlacement, posture) {
        pullToRefreshVisualState.clear()
        if (forceExpandToolbars) {
            animateCollapseTo(0f, instant = true)
        } else if (collapseBridge.renderedProgress > 0f || collapseBridge.controller.collapseProgress > 0f) {
            animateCollapseTo(0f, instant = false)
        }
    }
    LaunchedEffect(activeTab?.id, activeTab?.isLoading) {
        if (activeTab?.isLoading == true &&
            (collapseBridge.renderedProgress > 0f || collapseBridge.controller.collapseProgress > 0f)
        ) {
            animateCollapseTo(0f, instant = false)
        }
    }

    val workspaceItemCallbacks = remember(viewModel) {
        WorkspaceItemCallbacks(
            onRenameSpace = { id, name -> viewModel.renameSpace(id, name) },
            onSetSpaceIcon = { id, iconKey -> viewModel.setSpaceIcon(id, iconKey) },
            onReorderSpaces = { ids -> viewModel.reorderSpaces(ids) },
            onDeleteSpace = { id -> viewModel.deleteSpace(id) },
            onAddEssential = { title, url -> viewModel.addEssential(title, url) },
            onUpdateEssential = { id, title, url -> viewModel.updateEssential(id, title, url) },
            onSetEssentialCustomIcon = { id, spec -> viewModel.setEssentialCustomIcon(id, spec) },
            onReorderEssentials = { ids -> viewModel.reorderEssentials(ids) },
            onRemoveEssential = { id -> viewModel.removeEssential(id) },
            onActivateEssential = { id -> viewModel.activateEssential(id) },
            onCloseEssentialTab = { id -> viewModel.closeEssentialTab(id) },
            onResetEssentialTab = { id -> viewModel.resetEssentialTab(id) },
            onSetTabPinned = { tabId, pinned -> viewModel.setTabPinned(tabId, pinned) },
            onActivatePinnedTab = { tabId -> viewModel.activatePinnedTab(tabId) },
            onClosePinnedTab = { tabId -> viewModel.unloadPinnedTab(tabId) },
            onResetPinnedTab = { tabId -> viewModel.resetPinnedTab(tabId) },
            onDeletePinnedTab = { tabId -> viewModel.deletePinnedTab(tabId) },
            onEditTabTitleAndUrl = { tabId, title, url -> viewModel.editTabTitleAndUrl(tabId, title, url) },
            onSetTabCustomIcon = { tabId, spec -> viewModel.setTabCustomIcon(tabId, spec) },
            onAddTabToEssentials = { tabId -> viewModel.addTabToEssentials(tabId) },
            onReorderTabs = { ids, pinnedSection -> viewModel.reorderTabs(ids, pinnedSection) },
            onCreatePinnedFolder = { name, initialTabId -> viewModel.createPinnedFolder(name, initialTabId) },
            onTogglePinnedFolderExpanded = { folderId -> viewModel.togglePinnedFolderExpanded(folderId) },
            onRenamePinnedFolder = { folderId, newName -> viewModel.renamePinnedFolder(folderId, newName) },
            onSetPinnedFolderCustomIcon = { folderId, spec -> viewModel.setPinnedFolderCustomIcon(folderId, spec) },
            onDeletePinnedFolder = { folderId, deleteContained -> viewModel.deletePinnedFolder(folderId, deleteContained) },
            onMovePinnedTabToFolder = { tabId, folderId -> viewModel.movePinnedTabToFolder(tabId, folderId) },
            onReorderTopLevelPinned = { keys -> viewModel.reorderTopLevelPinned(keys) },
            onReorderFolderPinnedTabs = { folderId, tabIds -> viewModel.reorderFolderPinnedTabs(folderId, tabIds) },
            onToggleZenFolderExpanded = { spaceId, folderName -> viewModel.toggleZenFolderExpanded(spaceId, folderName) },
            onMoveTabToSpace = { tabId, targetSpaceId -> viewModel.moveTabToSpace(tabId, targetSpaceId) },
            onMoveZenPinnedToSpace = { zenPinnedId, targetSpaceId -> viewModel.moveZenPinnedToSpace(zenPinnedId, targetSpaceId) },
            onUpdateZenPinned = { id, title, url -> viewModel.updateZenPinnedItem(id, title, url) },
            onSetZenPinnedCustomIcon = { id, spec -> viewModel.setZenPinnedCustomIcon(id, spec) },
            onAddZenPinnedToEssentials = { id -> viewModel.addZenPinnedToEssentials(id) },
            onDeleteZenPinned = { id -> viewModel.deleteZenPinnedItem(id) },
            onReorderZenPinned = { ids -> viewModel.reorderZenPinnedItems(ids) },
            onActivateZenPinned = { id -> viewModel.activateZenPinned(id) },
            onCloseZenPinnedTab = { id -> viewModel.closeZenPinnedTab(id) },
            onResetZenPinnedTab = { id -> viewModel.resetZenPinnedTab(id) },
            onCloseAllLoadedPinnedAndEssentials = { viewModel.closeAllLoadedEssentialsAndPins() },
            onCloseAllOpenTabsInSpace = { viewModel.closeAllOpenTabsInActiveSpace() },
            onCloseEverythingInSpace = { viewModel.closeEverythingInActiveSpace() }
        )
    }

    val currentActiveTabForOmnibox by rememberUpdatedState(activeTab)
    val currentPlacementForOmnibox by rememberUpdatedState(effectivePlacement)
    val currentToolbarInSidebarForOmnibox by rememberUpdatedState(isSidebarToolbarActive)
    val currentOverlayForOmnibox by rememberUpdatedState(state.activeOverlay)

    LaunchedEffect(state.windowState) {
        omniboxLaunchContext = null
    }
    LaunchedEffect(state.isOmniboxFocused, reduceMotion) {
        if (state.isOmniboxFocused) {
            omniboxClosedByNavigation = false
            isOmniboxFadeOnlyExit = false
            isOmniboxMounted = true
            if (reduceMotion) {
                omniboxProgress.snapTo(1f)
            } else {
                omniboxProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = 520f,
                        visibilityThreshold = 0.001f
                    )
                )
            }
        } else {
            if (!isOmniboxMounted && omniboxProgress.value == 0f) {
                return@LaunchedEffect
            }
            val launchCtx = omniboxLaunchContext
            val liveTab = currentActiveTabForOmnibox
            val liveIsStartPage = liveTab == null || liveTab.isStartPage
            val canReverseMorph = launchCtx != null &&
                !omniboxClosedByNavigation &&
                launchCtx.tabId == liveTab?.id &&
                launchCtx.wasStartPage == liveIsStartPage &&
                launchCtx.placement == currentPlacementForOmnibox &&
                launchCtx.toolbarInSidebar == currentToolbarInSidebarForOmnibox &&
                launchCtx.fromCollapsedFloatingPill == (collapseBridge.renderedProgress >= 0.5f) &&
                currentOverlayForOmnibox == BrowserOverlay.NONE
            isOmniboxFadeOnlyExit = !canReverseMorph
            if (reduceMotion) {
                omniboxProgress.snapTo(0f)
            } else if (canReverseMorph) {
                omniboxProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = 620f,
                        visibilityThreshold = 0.001f
                    )
                )
            } else {
                omniboxProgress.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = 150, easing = EmphasizedAccelerateEasing)
                )
            }
            isOmniboxMounted = false
            omniboxLaunchContext = null
            omniboxClosedByNavigation = false
            isOmniboxFadeOnlyExit = false
        }
    }

    val activeHiddenOmniboxAnchor = if (isOmniboxFadeOnlyExit) {
        OmniboxAnchor.NONE
    } else {
        omniboxLaunchContext?.anchor ?: OmniboxAnchor.NONE
    }

    Box(modifier = Modifier.fillMaxSize()) {
        BrowserShellLayout(
            state = state,
            activeTabProgressFlow = viewModel.activeTabProgress,
            bookmarksFlow = viewModel.bookmarksFlow,
            historyFlow = viewModel.historyFlow,
            chromeHeights = collapseBridge.chromeHeights,
            toolbarCollapseProgressProvider = { collapseBridge.progressState.floatValue },
            pullToRefreshVisualState = pullToRefreshVisualState,
            suppressShellImePadding = state.isOmniboxFocused || isOmniboxMounted,
            hiddenOmniboxAnchor = activeHiddenOmniboxAnchor,
            omniboxMorphProgressProvider = { omniboxProgress.value },
            onChromeHeightsMeasured = { topPx, bottomPx ->
                collapseBridge.onChromeHeightsMeasured(topPx, bottomPx)
            },
            onFocusOmnibox = {
                omniboxLaunchContext = null
                viewModel.focusOmnibox(prefillCurrentUrl = true)
            },
            onFocusOmniboxFromRect = { rect, anchor, prefillCurrentUrl ->
                val tab = activeTab
                omniboxLaunchContext = if (rect != null) {
                    OmniboxLaunchContext(
                        rect = rect,
                        anchor = anchor,
                        tabId = tab?.id,
                        wasStartPage = tab == null || tab.isStartPage,
                        placement = effectivePlacement,
                        toolbarInSidebar = isSidebarToolbarActive,
                        fromCollapsedFloatingPill = anchor == OmniboxAnchor.FLOATING_PILL &&
                            collapseBridge.renderedProgress >= 0.5f
                    )
                } else {
                    null
                }
                viewModel.focusOmnibox(prefillCurrentUrl = prefillCurrentUrl)
            },
            onFocusOmniboxWithScope = { rect, anchor, scope ->
                val tab = activeTab
                omniboxLaunchContext = if (rect != null) {
                    OmniboxLaunchContext(
                        rect = rect,
                        anchor = anchor,
                        tabId = tab?.id,
                        wasStartPage = tab == null || tab.isStartPage,
                        placement = effectivePlacement,
                        toolbarInSidebar = isSidebarToolbarActive,
                        fromCollapsedFloatingPill = anchor == OmniboxAnchor.FLOATING_PILL &&
                            collapseBridge.renderedProgress >= 0.5f
                    )
                } else {
                    null
                }
                viewModel.focusOmnibox(prefillCurrentUrl = false, searchScope = scope)
            },
            onOpenSearchSettings = { viewModel.openSearchSettings() },
            onFocusSearchFresh = {
                omniboxLaunchContext = null
                viewModel.focusOmnibox(prefillCurrentUrl = false)
            },
            itemCallbacks = workspaceItemCallbacks,
            onGoBack = { viewModel.goBack() },
            onGoForward = { viewModel.goForward() },
            onReloadOrStop = { viewModel.reloadOrStop() },
            onDismissLoadError = { viewModel.dismissActiveLoadError() },
            onOpenReaderMode = { viewModel.openReaderMode() },
            onInstallWebApp = { viewModel.openInstallWebAppSheet() },
            onOpenSiteShield = { viewModel.toggleShieldSheet(true) },
            onOpenTabSwitcher = { viewModel.setOverlay(BrowserOverlay.TAB_SWITCHER) },
            onOpenSettings = { viewModel.setOverlay(BrowserOverlay.SETTINGS) },
            onSwitchAdjacentTab = { dir -> viewModel.switchAdjacentTab(dir) },
            onToggleWorkspaceSidebar = { viewModel.toggleWorkspaceSidebar() },
            onToggleUnfoldedRail = { viewModel.toggleUnfoldedRailExpanded() },
            onCloseFoldedSidebar = { viewModel.setFoldedSidebarOpen(false) },
            onExpandFloatingPill = { animateCollapseTo(0f) },
            onShareActiveTab = {
                viewModel.setFoldedSidebarOpen(false)
                viewModel.getCleanSharePayload()?.let { (clean, count) ->
                    onCopyText(clean)
                    onShareUrl(clean, count)
                }
            },
            onSelectSpace = { viewModel.selectSpace(it) },
            onSelectStartPageSpace = { viewModel.switchStartPageSpace(it) },
            onTogglePrivate = { viewModel.togglePrivateView(it) },
            onCreateSpace = { name, icon -> viewModel.createSpace(name, icon) },
            onDeleteSpace = { spaceId -> viewModel.deleteSpace(spaceId) },
            onSelectTab = { viewModel.selectTab(it) },
            onCloseTab = { viewModel.closeTab(it) },
            onCreateTab = { viewModel.createTab() },
            onCreatePrivateTab = { viewModel.createTab(isPrivate = true) },
            onOpenUrl = { viewModel.navigateActiveTab(it) },
            onAddEssential = { title, url -> viewModel.addEssential(title, url) },
            onRemoveEssential = { viewModel.removeEssential(it) },
            onFindQueryChange = { viewModel.updateFindInPageQuery(it) },
            onFindNext = { viewModel.findNextMatch(it) },
            onCloseFind = { viewModel.closeFindInPage() },
            onAdjustZapperScope = { viewModel.adjustZapperScope(it) },
            onSetZapperScopeDepth = { viewModel.setZapperScopeDepth(it) },
            onSetZapperPreview = { viewModel.setZapperPreview(it) },
            onZapOnce = { viewModel.zapSelectedElementOnce() },
            onBlockPermanently = { viewModel.blockSelectedElementPermanently() },
            onUndoTemporaryZap = { viewModel.undoZapperTemporaryZap() },
            onStopZapper = { viewModel.stopElementZapper() },
            tabWebContent = { tab, isExiting ->
                val session: BrowserSession? = remember(tab.id, tab.sessionRevision, isExiting) {
                    if (isExiting) {
                        viewModel.getExistingSession(tab.id)?.takeUnless { it.isDestroyed }
                    } else {
                        viewModel.ensureSession(tab, context)
                    }
                }?.takeUnless { it.isDestroyed }
                if (session != null) {
                    key(tab.id, tab.sessionRevision) {
                        val binder = remember(tab.id, tab.sessionRevision, collapseBridge, pullToRefreshVisualState) {
                            WebViewContainerBinder(
                                collapseBridge = collapseBridge,
                                pullToRefreshVisualState = pullToRefreshVisualState,
                                collapseScope = collapseScope,
                                isHideToolbarsEnabled = { currentHideToolbarsOnScroll },
                                isForceExpandToolbars = { currentForceExpandToolbars },
                                isSuppressFullViewportAtRest = { currentSuppressFullViewportAtRest },
                                onReloadActiveTab = { viewModel.reloadActiveTab() },
                                onAnimateCollapseTo = { target -> animateCollapseTo(target) }
                            )
                        }
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebViewContainer(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                }
                            },
                            update = { webContainer ->
                                if (session.isDestroyed) {
                                    binder.unbind(webContainer)
                                    webContainer.removeAllViews()
                                    return@AndroidView
                                }
                                val shouldEnablePullToRefresh = !isExiting &&
                                    state.settings.pullToRefreshEnabled &&
                                    !state.zapper.isActive &&
                                    state.readerArticle == null
                                webContainer.pullToRefreshEnabled = shouldEnablePullToRefresh
                                webContainer.syncSurfaceBackground(session.surfaceBackgroundColor)

                                val targetWebView = session.webView
                                if (targetWebView.parent !== webContainer) {
                                    (targetWebView.parent as? ViewGroup)?.removeView(targetWebView)
                                    webContainer.removeAllViews()
                                    webContainer.addView(
                                        targetWebView,
                                        ViewGroup.LayoutParams(
                                            ViewGroup.LayoutParams.MATCH_PARENT,
                                            ViewGroup.LayoutParams.MATCH_PARENT
                                        )
                                    )
                                    // Resume & invalidate after re-attaching a warm WebView so Chromium's
                                    // compositor immediately repaints instead of staying blank until scroll.
                                    if (!isExiting) {
                                        session.resumeIfActive()
                                    }
                                    targetWebView.requestLayout()
                                    targetWebView.invalidate()
                                }
                                val isActiveTab = !isExiting && tab.id == currentActiveTabId
                                binder.bind(
                                    webContainer = webContainer,
                                    targetWebView = targetWebView,
                                    isActiveTab = isActiveTab,
                                    isLoading = tab.isLoading,
                                    pageUrl = tab.url,
                                    hideToolbarsEnabled = state.settings.hideToolbarsOnScroll,
                                    suppressFullViewportAtRest = suppressFullViewportAtRest,
                                    topBarHeightPx = collapseBridge.chromeHeights.topPx,
                                    bottomBarHeightPx = collapseBridge.chromeHeights.bottomPx
                                )
                            },
                            onRelease = { webContainer ->
                                binder.unbind(webContainer)
                                webContainer.removeAllViews()
                            }
                        )
                    }
                } else {
                    ExitingTabThumbnailFallback(
                        tabId = tab.id,
                        thumbnailsFlow = thumbnailsFlow,
                        modifier = Modifier.insetByChromeHeights(collapseBridge.chromeHeights)
                    )
                }
            }
        )

        // Fullscreen overlays: clean full-height straight-up / straight-down vertical slide on
        // open & dismiss (no SizeTransform shrink or early fade-out), plus directional horizontal
        // push/pop slides when navigating between sub-overlays (e.g. Settings -> Bookmarks / Sync).
        var lastVisibleOverlay by remember { mutableStateOf(BrowserOverlay.SETTINGS) }
        var lastOverlayDepth by remember { mutableStateOf(0) }
        val isOverlayShowing = state.activeOverlay != BrowserOverlay.NONE
        val displayOverlay = if (isOverlayShowing) state.activeOverlay else lastVisibleOverlay
        val currentDepth = state.overlayBackStack.size
        val overlayPushDirection = when {
            !isOverlayShowing -> 0
            currentDepth > lastOverlayDepth -> 1
            currentDepth < lastOverlayDepth -> -1
            else -> 0
        }
        SideEffect {
            if (isOverlayShowing) {
                lastVisibleOverlay = state.activeOverlay
                lastOverlayDepth = currentDepth
            } else {
                lastOverlayDepth = 0
            }
        }

        AnimatedVisibility(
            visible = isOverlayShowing,
            enter = if (reduceMotion) {
                EnterTransition.None
            } else {
                slideInVertically(tween(280, easing = EmphasizedDecelerateEasing)) { it }
            },
            exit = if (reduceMotion) {
                ExitTransition.None
            } else {
                slideOutVertically(tween(240, easing = EmphasizedAccelerateEasing)) { it }
            },
            modifier = Modifier.fillMaxSize(),
            label = "browser_overlay_sheet_slide"
        ) {
            AnimatedContent(
                targetState = displayOverlay,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    when {
                        reduceMotion ->
                            (EnterTransition.None togetherWith ExitTransition.None) using null
                        overlayPushDirection > 0 ->
                            (slideInHorizontally(tween(260, easing = EmphasizedDecelerateEasing)) { (it * 0.28f).toInt() } +
                                fadeIn(tween(180)) togetherWith
                                slideOutHorizontally(tween(220, easing = EmphasizedAccelerateEasing)) { -(it * 0.14f).toInt() } +
                                fadeOut(tween(140))) using null
                        overlayPushDirection < 0 ->
                            (slideInHorizontally(tween(240, easing = EmphasizedDecelerateEasing)) { -(it * 0.14f).toInt() } +
                                fadeIn(tween(180)) togetherWith
                                slideOutHorizontally(tween(220, easing = EmphasizedAccelerateEasing)) { (it * 0.28f).toInt() } +
                                fadeOut(tween(140))) using null
                        else ->
                            (fadeIn(tween(150)) togetherWith fadeOut(tween(110))) using null
                    }
                },
                label = "browser_overlay_subpage_transition"
            ) { overlay ->
                when (overlay) {
                BrowserOverlay.TAB_SWITCHER -> {
                    val thumbnails by thumbnailsFlow.collectAsStateWithLifecycle()
                    val syncedRemoteTabs by viewModel.syncedRemoteTabsFlow.collectAsStateWithLifecycle()
                    SpacesTabSwitcher(
                        state = state,
                        thumbnails = thumbnails,
                        onClose = { viewModel.navigateBackFromOverlay() },
                        onSelectTab = { viewModel.selectTab(it) },
                        onCloseTab = { viewModel.closeTab(it) },
                        onCreateTab = { priv -> viewModel.createTab(isPrivate = priv) },
                        onSelectSpace = { viewModel.selectSpace(it) },
                        onTogglePrivate = { viewModel.togglePrivateView(it) },
                        onCreateSpace = { name, icon ->
                            viewModel.createSpace(name, icon)
                        },
                        onDeleteSpace = { spaceId ->
                            viewModel.deleteSpace(spaceId)
                        },
                        onOpenSyncedTabs = { viewModel.setOverlay(BrowserOverlay.SYNCED_TABS) },
                        syncedRemoteTabs = syncedRemoteTabs,
                        onToggleTabMute = { viewModel.toggleTabMute(it) },
                        itemCallbacks = workspaceItemCallbacks
                    )
                }
                BrowserOverlay.SETTINGS -> {
                    SettingsScreen(
                        state = state,
                        viewModel = viewModel,
                        primaryAccentHex = primaryAccentHex,
                        onShareCleanUrl = {
                            viewModel.getCleanSharePayload()?.let { (clean, count) ->
                                onShareUrl(clean, count)
                            }
                        },
                        onPrintPage = onPrintPage,
                        onEnterPip = onEnterPip,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onOpenDefaultBrowserSettings = onOpenDefaultBrowserSettings
                    )
                }
                BrowserOverlay.BOOKMARKS -> {
                    val bookmarks by viewModel.bookmarksFlow.collectAsStateWithLifecycle()
                    BookmarksOverlay(
                        bookmarks = bookmarks,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onOpenUrl = { viewModel.navigateActiveTab(it) },
                        onDeleteBookmark = { viewModel.deleteBookmark(it) },
                        onImportBookmarksHtml = { viewModel.triggerImportBookmarksHtml() },
                        onExportBookmarksHtml = { viewModel.triggerExportBookmarksHtml() }
                    )
                }
                BrowserOverlay.HISTORY -> {
                    val history by viewModel.historyFlow.collectAsStateWithLifecycle()
                    HistoryOverlay(
                        history = history,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onOpenUrl = { viewModel.navigateActiveTab(it) },
                        onDeleteEntry = { viewModel.deleteHistoryEntry(it) },
                        onClearAll = { viewModel.clearHistory() }
                    )
                }
                BrowserOverlay.DOWNLOADS -> {
                    val downloads by viewModel.downloadsFlow.collectAsStateWithLifecycle()
                    DownloadsOverlay(
                        downloads = downloads,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onOpenDownload = { viewModel.openDownload(it) },
                        onDeleteDownload = { viewModel.deleteDownloadRecord(it) },
                        onClearAll = { viewModel.clearAllDownloads() }
                    )
                }
                BrowserOverlay.WEB_APPS -> {
                    val webApps by viewModel.webAppsFlow.collectAsStateWithLifecycle()
                    WebAppsOverlay(
                        webApps = webApps,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onLaunchWebApp = { viewModel.launchWebApp(it) },
                        onRepinWebApp = { viewModel.repinWebApp(it) },
                        onUpdateWebApp = { existing, name, standalone, slimHeader, drawBehindStatusBar, customIcon ->
                            viewModel.updateWebApp(
                                existing = existing,
                                name = name,
                                openAsStandalone = standalone,
                                showSlimHeader = slimHeader,
                                drawBehindStatusBar = drawBehindStatusBar,
                                customIconSpec = customIcon
                            )
                        },
                        onRemoveWebApp = { viewModel.removeWebApp(it) }
                    )
                }
                BrowserOverlay.FILTER_LISTS -> {
                    val filterLists by viewModel.filterListsFlow.collectAsStateWithLifecycle()
                    FilterListsOverlay(
                        filterLists = filterLists,
                        adblockStatus = state.adblockStatus,
                        isUpdating = state.isUpdatingFilterLists,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onUpdateAll = { viewModel.updateAllFilterLists() },
                        onToggleList = { id, enabled -> viewModel.toggleFilterList(id, enabled) },
                        onAddCustomList = { name, url -> viewModel.addCustomFilterList(name, url) },
                        onDeleteList = { id -> viewModel.deleteCustomFilterList(id) }
                    )
                }
                BrowserOverlay.USERSCRIPTS -> {
                    val userscripts by viewModel.userscriptsFlow.collectAsStateWithLifecycle()
                    UserscriptsOverlay(
                        scripts = userscripts,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onToggleScript = { id, enabled -> viewModel.toggleUserscript(id, enabled) },
                        onInstallFromUrl = { url -> viewModel.installUserscriptFromUrl(url) },
                        onImportLocalFile = { viewModel.triggerImportUserscriptFile() },
                        onSaveScriptCode = { existingId, code -> viewModel.saveUserscriptCode(existingId, code) },
                        onLoadScriptCode = { id -> viewModel.loadUserscriptCode(id) },
                        onDeleteScript = { id -> viewModel.deleteUserscript(id) },
                        userscriptsEnabled = state.settings.userscriptsEnabled,
                        onEnableUserscripts = { viewModel.setUserscriptsEnabled(true) }
                    )
                }
                BrowserOverlay.ZAPPED_RULES -> {
                    val zappedRules by viewModel.zappedRulesFlow.collectAsStateWithLifecycle()
                    ZappedRulesOverlay(
                        rules = zappedRules,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onToggleRule = { id, enabled -> viewModel.toggleZappedRule(id, enabled) },
                        onDeleteRule = { id -> viewModel.deleteZappedRule(id) },
                        onClearHost = { host -> viewModel.clearZappedRulesForHost(host) }
                    )
                }
                BrowserOverlay.SYNC -> {
                    val bookmarks by viewModel.bookmarksFlow.collectAsStateWithLifecycle()
                    val syncedRemoteTabs by viewModel.syncedRemoteTabsFlow.collectAsStateWithLifecycle()
                    SyncOverlay(
                        state = state,
                        bookmarksCount = bookmarks.size,
                        syncedRemoteTabs = syncedRemoteTabs,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onSignIn = { viewModel.startMozillaSignIn() },
                        onSignInWithSelection = { selection ->
                            viewModel.startMozillaSignInWithSelection(selection)
                        },
                        onPairQrWithSelection = { selection ->
                            viewModel.openQrPairingWithSelection(selection)
                        },
                        onSyncNow = { viewModel.triggerManualSync() },
                        onSignOut = { viewModel.signOutMozillaSync() },
                        onOpenSyncedTabs = { viewModel.setOverlay(BrowserOverlay.SYNCED_TABS) },
                        onToggleSyncBookmarks = { viewModel.setSyncBookmarksEnabled(it) },
                        onToggleSyncHistory = { viewModel.setSyncHistoryEnabled(it) },
                        onToggleSyncTabs = { viewModel.setSyncTabsEnabled(it) },
                        onToggleSyncZenSpaces = { viewModel.setSyncZenSpacesEnabled(it) },
                        onToggleSyncSwiftfox = { viewModel.setSyncSwiftfoxEnabled(it) },
                        onChangeSyncInterval = { viewModel.setSyncPeriodicIntervalMinutes(it) },
                        onImportBookmarksHtml = { viewModel.triggerImportBookmarksHtml() },
                        onExportBookmarksHtml = { viewModel.triggerExportBookmarksHtml() }
                    )
                }
                BrowserOverlay.SYNCED_TABS -> {
                    val syncedRemoteTabs by viewModel.syncedRemoteTabsFlow.collectAsStateWithLifecycle()
                    SyncedTabsOverlay(
                        state = state,
                        syncedRemoteTabs = syncedRemoteTabs,
                        onBack = { viewModel.navigateBackFromOverlay() },
                        onOpenUrl = { url -> viewModel.navigateActiveTab(url) },
                        onSyncNow = { viewModel.triggerManualSync() },
                        onOpenSyncSettings = { viewModel.setOverlay(BrowserOverlay.SYNC) }
                    )
                }
                BrowserOverlay.NONE -> Unit
                }
            }
        }

        // QR Code Pairing Overlay (CameraX + ZXing) — straight-up / straight-down slide
        AnimatedVisibility(
            visible = state.isQrPairingOpen,
            enter = if (reduceMotion) EnterTransition.None else slideInVertically(tween(280, easing = EmphasizedDecelerateEasing)) { it },
            exit = if (reduceMotion) ExitTransition.None else slideOutVertically(tween(240, easing = EmphasizedAccelerateEasing)) { it },
            modifier = Modifier.fillMaxSize(),
            label = "qr_pairing_slide"
        ) {
            QrPairingOverlay(
                onPairingUrlDetected = { url -> viewModel.submitPairingUrl(url) },
                onClose = { viewModel.closeQrPairing() }
            )
        }

        // Mozilla Account OAuth WebView Flow — straight-up / straight-down slide
        // Clears cached OAuth URL immediately once exit animation completes so tokens/state aren't retained.
        val fxaTransitionState = remember { MutableTransitionState(state.fxaAuthUrl != null) }
        var cachedFxaAuthUrl by remember { mutableStateOf(state.fxaAuthUrl) }
        LaunchedEffect(state.fxaAuthUrl) {
            if (state.fxaAuthUrl != null) {
                cachedFxaAuthUrl = state.fxaAuthUrl
                fxaTransitionState.targetState = true
            } else {
                fxaTransitionState.targetState = false
            }
        }
        LaunchedEffect(fxaTransitionState.isIdle, fxaTransitionState.currentState, state.fxaAuthUrl) {
            if (fxaTransitionState.isIdle && !fxaTransitionState.currentState && state.fxaAuthUrl == null) {
                cachedFxaAuthUrl = null
            }
        }
        AnimatedVisibility(
            visibleState = fxaTransitionState,
            enter = if (reduceMotion) EnterTransition.None else slideInVertically(tween(280, easing = EmphasizedDecelerateEasing)) { it },
            exit = if (reduceMotion) ExitTransition.None else slideOutVertically(tween(240, easing = EmphasizedAccelerateEasing)) { it },
            modifier = Modifier.fillMaxSize(),
            label = "fxa_auth_slide"
        ) {
            (state.fxaAuthUrl ?: cachedFxaAuthUrl)?.let { authUrl ->
                FxAAuthWebViewOverlay(
                    authUrl = authUrl,
                    isRedirectUrl = { url -> viewModel.isFxAOAuthRedirectUrl(url) },
                    onRedirectCaptured = { redirect -> viewModel.handleFxAAuthRedirect(redirect) },
                    onCancel = { viewModel.cancelFxAAuth() }
                )
            }
        }

        // Native Reader Mode Overlay — straight-up / straight-down slide
        // Clears cached article immediately after exit animation so private-tab content isn't retained.
        val readerTransitionState = remember { MutableTransitionState(state.readerArticle != null) }
        var cachedReaderArticle by remember { mutableStateOf(state.readerArticle) }
        LaunchedEffect(state.readerArticle) {
            if (state.readerArticle != null) {
                cachedReaderArticle = state.readerArticle
                readerTransitionState.targetState = true
            } else {
                readerTransitionState.targetState = false
            }
        }
        LaunchedEffect(readerTransitionState.isIdle, readerTransitionState.currentState, state.readerArticle) {
            if (readerTransitionState.isIdle && !readerTransitionState.currentState && state.readerArticle == null) {
                cachedReaderArticle = null
            }
        }
        AnimatedVisibility(
            visibleState = readerTransitionState,
            enter = if (reduceMotion) EnterTransition.None else slideInVertically(tween(280, easing = EmphasizedDecelerateEasing)) { it },
            exit = if (reduceMotion) ExitTransition.None else slideOutVertically(tween(240, easing = EmphasizedAccelerateEasing)) { it },
            modifier = Modifier.fillMaxSize(),
            label = "reader_mode_slide"
        ) {
            (state.readerArticle ?: cachedReaderArticle)?.let { article ->
                val tabIsPrivate = activeTab?.isPrivate == true
                ReaderModeOverlay(
                    article = article,
                    settings = state.settings,
                    onClose = { viewModel.closeReaderMode() },
                    onOpenLink = { linkUrl ->
                        if (linkUrl.startsWith("http://", ignoreCase = true) ||
                            linkUrl.startsWith("https://", ignoreCase = true)
                        ) {
                            viewModel.closeReaderMode()
                            viewModel.navigateActiveTab(linkUrl)
                        }
                    },
                    onSurfaceModeChange = { viewModel.setReaderSurfaceMode(it) },
                    onFontFamilyChange = { viewModel.setReaderFontFamily(it) },
                    onFontSizeChange = { viewModel.setReaderFontSizeSp(it) },
                    onLineHeightChange = { viewModel.setReaderLineHeight(it) },
                    pageUrl = article.url.ifBlank { activeTab?.url.orEmpty() },
                    isPrivate = tabIsPrivate,
                    siteAdblockDisabled = state.activeSiteOverride?.adblockDisabled == true,
                    isHostHttpsBypassed = { rawHost ->
                        val norm = OmniboxEngine.normalizeHost(rawHost)
                        val ov = if (tabIsPrivate) {
                            state.privateSiteOverrides[norm] ?: state.siteOverrides[norm]
                        } else {
                            state.siteOverrides[norm]
                        }
                        ov?.httpsOnlyBypass == true
                    }
                )
            }
        }

        // Focused Omnibox overlay with zero-recomposition 120Hz Layout-phase bounds morph
        if (state.isOmniboxFocused || isOmniboxMounted) {
            FocusedOmniboxHost(
                isVisible = state.isOmniboxFocused,
                expandProgressProvider = { omniboxProgress.value },
                sourceRect = omniboxLaunchContext?.rect,
                isFadeOnlyExit = isOmniboxFadeOnlyExit,
                defaultSearchEngine = state.settings.searchEngine,
                customSearchUrlTemplate = state.settings.customSearchUrlTemplate,
                isPrivate = activeTab?.isPrivate == true || state.isPrivateView,
                onMarkNavigationClose = { omniboxClosedByNavigation = true },
                viewModel = viewModel
            )
        }

        // Compact Site Shield Popover Sheet
        if (isShieldSheetVisible) {
            val shieldTab = activeTab
            val blockedCount by viewModel.activeTabBlockedCount.collectAsStateWithLifecycle()
            val zappedRules by viewModel.zappedRulesFlow.collectAsStateWithLifecycle()
            val host = remember(shieldTab.displayHost) {
                OmniboxEngine.normalizeHost(shieldTab.displayHost)
            }
            val persistentRulesForHost = remember(zappedRules, host) {
                zappedRules.filter { it.host.equals(host, ignoreCase = true) }
            }
            val privateHostRules = state.privateZappedRules[host]
            val zappedRuleCount = remember(shieldTab.isPrivate, persistentRulesForHost, privateHostRules) {
                if (shieldTab.isPrivate) {
                    (persistentRulesForHost + privateHostRules.orEmpty())
                        .distinctBy { it.id }
                        .size
                } else {
                    persistentRulesForHost.size
                }
            }
            SiteShieldSheet(
                host = host,
                url = shieldTab.url,
                isSecureHttps = shieldTab.isSecureHttps,
                isPrivate = shieldTab.isPrivate,
                blockedCount = blockedCount,
                override = state.activeSiteOverride,
                zappedRuleCount = zappedRuleCount,
                globalAdblockEnabled = state.settings.adblockEnabled,
                isNativeRust = state.adblockStatus.isNativeRust,
                onDismiss = {
                    viewModel.clearSnackbar()
                    viewModel.toggleShieldSheet(false)
                },
                onSetAdblockDisabled = { viewModel.setSiteAdblockDisabled(host, it) },
                onOpenSiteRules = {
                    viewModel.clearSnackbar()
                    viewModel.toggleSiteRulesSheet(true)
                },
                onCopyUrl = {
                    val (clean, stripped) = viewModel.getCleanSharePayload(shieldTab.url)
                        ?: (shieldTab.url to 0)
                    onCopyText(clean)
                    viewModel.toggleShieldSheet(false)
                    viewModel.showSnackbar(
                        if (stripped > 0) "Copied clean link ($stripped trackers removed)" else "URL copied"
                    )
                },
                snackbarMessage = state.snackbarMessage,
                snackbarId = state.snackbarId,
                onClearSnackbar = { viewModel.clearSnackbar() }
            )
        }

        // Per-Site Rules & Overrides Sheet
        if (isSiteRulesVisible) {
            val siteRulesTab = activeTab
            val zappedRules by viewModel.zappedRulesFlow.collectAsStateWithLifecycle()
            val host = remember(siteRulesTab.displayHost) {
                OmniboxEngine.normalizeHost(siteRulesTab.displayHost)
            }
            val persistentRulesForHost = remember(zappedRules, host) {
                zappedRules.filter { it.host.equals(host, ignoreCase = true) }
            }
            val privateHostRules = state.privateZappedRules[host]
            val rulesForHost = remember(siteRulesTab.isPrivate, persistentRulesForHost, privateHostRules) {
                if (siteRulesTab.isPrivate) {
                    (persistentRulesForHost + privateHostRules.orEmpty())
                        .distinctBy { it.id }
                } else {
                    persistentRulesForHost
                }
            }
            val persistentRuleIds = remember(siteRulesTab.isPrivate, persistentRulesForHost) {
                if (siteRulesTab.isPrivate) {
                    persistentRulesForHost.mapTo(mutableSetOf()) { it.id }
                } else {
                    emptySet()
                }
            }
            SiteRulesSheet(
                host = host,
                override = state.activeSiteOverride,
                zappedRulesForHost = rulesForHost,
                onDismiss = { viewModel.toggleSiteRulesSheet(false) },
                onSetAdblockDisabled = { viewModel.setSiteAdblockDisabled(host, it) },
                onSetWebDarkOverride = { viewModel.setSiteWebDarkOverride(host, it) },
                onSetSiteModeOverride = { viewModel.setSiteModeOverride(host, it) },
                onSetJavascriptEnabled = { viewModel.setSiteJavascriptEnabled(host, it) },
                onSetCookiesEnabled = { viewModel.setSiteCookiesEnabled(host, it) },
                onSetHttpsBypass = { viewModel.setSiteHttpsBypass(host, it) },
                onSetCustomUserAgent = { viewModel.setSiteCustomUserAgent(host, it) },
                onDeleteZappedRule = { viewModel.deleteZappedRule(it) },
                onLaunchZapper = { viewModel.startElementZapper(primaryAccentHex) },
                onResetAll = {
                    viewModel.resetSiteOverride(host)
                    viewModel.toggleSiteRulesSheet(false)
                },
                globalAdblockEnabled = state.settings.adblockEnabled,
                isNativeRust = state.adblockStatus.isNativeRust,
                isPrivate = siteRulesTab.isPrivate,
                darkReaderSkippedNative = siteRulesTab.darkReaderSkippedNative,
                persistentRuleIds = persistentRuleIds,
                snackbarMessage = state.snackbarMessage,
                snackbarId = state.snackbarId,
                onClearSnackbar = { viewModel.clearSnackbar() }
            )
        }

        // Long-Press Context Menu Sheet
        state.contextMenuHit?.let { hit ->
            ContextMenuBottomSheet(
                hit = hit,
                onDismiss = { viewModel.dismissContextMenu() },
                onOpenInNewTab = {
                    viewModel.dismissContextMenu()
                    viewModel.createTab(
                        url = hit.url,
                        selectImmediately = false,
                        parentTabId = state.activeTab?.id
                    )
                    viewModel.showSnackbar("Opened in new tab")
                },
                onOpenInPrivateTab = {
                    viewModel.dismissContextMenu()
                    viewModel.createTab(
                        url = hit.url,
                        isPrivate = true,
                        selectImmediately = true,
                        parentTabId = state.activeTab?.id
                    )
                },
                onCopyCleanLink = {
                    viewModel.dismissContextMenu()
                    val (clean, stripped) = viewModel.getCleanSharePayload(hit.url) ?: (hit.url to 0)
                    onCopyText(clean)
                    viewModel.showSnackbar(
                        if (stripped > 0) "Copied clean link ($stripped trackers removed)" else "Link copied"
                    )
                },
                onShareCleanLink = {
                    viewModel.dismissContextMenu()
                    val (clean, stripped) = viewModel.getCleanSharePayload(hit.url) ?: (hit.url to 0)
                    onShareUrl(clean, stripped)
                },
                onDownloadImage = hit.imageUrl?.let { img ->
                    {
                        viewModel.dismissContextMenu()
                        viewModel.saveContextMenuImage(img)
                    }
                }
            )
        }

        // External App Link Policy Prompt
        state.externalAppPrompt?.let { prompt ->
            ExternalAppDialog(
                prompt = prompt,
                onOpenApp = { viewModel.resolveExternalAppPrompt(openNative = true) },
                onStayInSwiftfox = { viewModel.resolveExternalAppPrompt(openNative = false) }
            )
        }

        // HTTPS-Only Fallback Prompt
        state.httpsErrorPrompt?.let { prompt ->
            HttpsFallbackDialog(
                prompt = prompt,
                onAllowHttp = { viewModel.resolveHttpsErrorPrompt(allowHttpForSite = true) },
                onCancel = { viewModel.resolveHttpsErrorPrompt(allowHttpForSite = false) }
            )
        }

        // SSL Certificate Error Prompt
        SslCertificateErrorDialog(
            prompt = state.sslErrorPrompt,
            onGoBack = { viewModel.resolveSslErrorPrompt(proceedAnyway = false) },
            onProceedAnyway = { viewModel.resolveSslErrorPrompt(proceedAnyway = true) }
        )

        // HTTP Basic / Digest Auth Prompt
        HttpBasicAuthDialog(
            prompt = state.httpAuthPrompt,
            onCancel = { viewModel.resolveHttpAuthPrompt(username = null, password = null) },
            onSubmit = { user, pass -> viewModel.resolveHttpAuthPrompt(user, pass) }
        )

        // JS Alert / Confirm / Prompt / BeforeUnload Dialog
        WebJsDialog(
            prompt = state.jsDialogPrompt,
            onConfirm = { input, suppress ->
                viewModel.resolveJsDialogPrompt(confirm = true, inputText = input, suppressFutureDialogs = suppress)
            },
            onCancel = { suppress ->
                viewModel.resolveJsDialogPrompt(confirm = false, inputText = null, suppressFutureDialogs = suppress)
            }
        )

        // Per-Site Permission Prompt
        state.permissionPrompt?.let { prompt ->
            SitePermissionDialog(
                prompt = prompt,
                onAllowOnce = { viewModel.resolvePermissionPrompt(allow = true, rememberForSite = false) },
                onAlwaysAllow = { viewModel.resolvePermissionPrompt(allow = true, rememberForSite = true) },
                onDeny = { viewModel.resolvePermissionPrompt(allow = false, rememberForSite = true) },
                onDismiss = { viewModel.resolvePermissionPrompt(allow = false, rememberForSite = false) }
            )
        }

        // Second-tap confirmation before closing an already-active Essential or Pinned tab
        state.pendingPinCloseTarget?.let { target ->
            ClosePinnedTabConfirmationDialog(
                target = target,
                onDismiss = { viewModel.dismissPendingPinClose() },
                onConfirm = { dontShowAgain -> viewModel.confirmClosePendingPinTab(dontShowAgain) }
            )
        }

        if (state.isExitConfirmDialogVisible) {
            ExitBrowserConfirmationDialog(
                onDismiss = { viewModel.dismissExitConfirmDialog() },
                onConfirmExit = {
                    viewModel.dismissExitConfirmDialog()
                    onExitApp(true)
                }
            )
        }

        // Install PWA / Add to Home Screen Sheet
        state.installSheetCandidate?.let { candidate ->
            val webApps by viewModel.webAppsFlow.collectAsStateWithLifecycle()
            val existingApp = remember(candidate.existingInstalledAppId, webApps) {
                candidate.existingInstalledAppId?.let { id ->
                    webApps.firstOrNull { it.id == id }
                }
            }
            WebAppInstallSheet(
                candidate = candidate,
                existingApp = existingApp,
                onDismiss = { viewModel.dismissInstallWebAppSheet(installed = false) },
                onConfirm = { name, openAsStandalone, showSlimHeader, drawBehindStatusBar, customIconSpec ->
                    viewModel.confirmInstallWebApp(
                        candidate = candidate,
                        name = name,
                        openAsStandalone = openAsStandalone,
                        showSlimHeader = showSlimHeader,
                        drawBehindStatusBar = drawBehindStatusBar,
                        customIconSpec = customIconSpec
                    )
                }
            )
        }

        // Root SnackbarHost rendered above all fullscreen overlays so Sync, Bookmarks, and Settings feedback is always visible
        RootBrowserSnackbarHost(
            snackbarHostState = snackbarHostState,
            activeOverlay = state.activeOverlay,
            isAnyFullscreenOverlayOpen = isAnyFullscreenOverlayOpen,
            zapperActive = state.zapper.isActive,
            hasBottomToolbar = hasBottomToolbar || isFloatingPillActive,
            collapseProgressProvider = { collapseBridge.progressState.floatValue },
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

private data class OmniboxLaunchContext(
    val rect: Rect,
    val anchor: OmniboxAnchor,
    val tabId: String?,
    val wasStartPage: Boolean,
    val placement: ToolbarPlacement,
    val toolbarInSidebar: Boolean,
    val fromCollapsedFloatingPill: Boolean = false
)

@Composable
private fun FocusedOmniboxHost(
    isVisible: Boolean,
    expandProgressProvider: () -> Float,
    sourceRect: Rect?,
    isFadeOnlyExit: Boolean,
    defaultSearchEngine: app.overbay.swiftfox.data.prefs.SearchEngineId,
    customSearchUrlTemplate: String,
    isPrivate: Boolean,
    onMarkNavigationClose: () -> Unit,
    viewModel: BrowserViewModel
) {
    val omniboxState by viewModel.omniboxState.collectAsStateWithLifecycle()
    OmniboxOverlay(
        isVisible = isVisible,
        expandProgressProvider = expandProgressProvider,
        sourceRect = sourceRect,
        isFadeOnlyExit = isFadeOnlyExit,
        query = omniboxState.query,
        focusVersion = omniboxState.focusVersion,
        externalQueryVersion = omniboxState.externalQueryVersion,
        defaultSearchEngine = defaultSearchEngine,
        customSearchUrlTemplate = customSearchUrlTemplate,
        activeSearchScope = omniboxState.searchScope,
        isPrivate = isPrivate,
        suggestions = omniboxState.suggestions,
        inlineAutocomplete = omniboxState.inlineAutocomplete,
        onQueryChange = { viewModel.onOmniboxQueryChanged(it) },
        onSelectSearchScope = { viewModel.setOmniboxSearchScope(it) },
        onOpenSearchSettings = {
            onMarkNavigationClose()
            viewModel.openSearchSettings()
        },
        onSubmit = {
            onMarkNavigationClose()
            viewModel.submitOmnibox(it)
        },
        onSelectSuggestion = { suggestion: OmniboxSuggestion ->
            if (suggestion.tabId != null) {
                onMarkNavigationClose()
                viewModel.selectTab(suggestion.tabId)
            } else if (suggestion.targetUrl.endsWith(" ")) {
                viewModel.applyOmniboxSuggestionQuery(suggestion.targetUrl)
            } else {
                onMarkNavigationClose()
                viewModel.navigateActiveTab(suggestion.targetUrl)
            }
        }
    )
}

@Composable
private fun RootBrowserSnackbarHost(
    snackbarHostState: SnackbarHostState,
    activeOverlay: BrowserOverlay,
    isAnyFullscreenOverlayOpen: Boolean,
    zapperActive: Boolean,
    hasBottomToolbar: Boolean,
    collapseProgressProvider: () -> Float,
    modifier: Modifier = Modifier
) {
    val toolbarsCollapsed by remember(hasBottomToolbar) {
        derivedStateOf { hasBottomToolbar && collapseProgressProvider() >= 0.5f }
    }
    val snackbarBottomPadding = when {
        activeOverlay == BrowserOverlay.TAB_SWITCHER -> 88.dp
        isAnyFullscreenOverlayOpen -> 16.dp
        zapperActive && hasBottomToolbar -> 156.dp
        zapperActive -> 100.dp
        hasBottomToolbar && !toolbarsCollapsed -> 72.dp
        else -> 12.dp
    }
    SnackbarHost(
        hostState = snackbarHostState,
        modifier = modifier
            .windowInsetsPadding(WindowInsets.horizontalSafeChrome)
            .windowInsetsPadding(WindowInsets.bottomSafeChrome)
            .imePadding()
            .padding(start = 16.dp, end = 16.dp, bottom = snackbarBottomPadding)
    )
}
