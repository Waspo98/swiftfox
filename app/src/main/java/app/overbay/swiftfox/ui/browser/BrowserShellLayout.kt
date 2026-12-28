package app.overbay.swiftfox.ui.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import app.overbay.swiftfox.ui.icons.rounded.LockOpen
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.data.db.BookmarkEntity
import app.overbay.swiftfox.data.db.HistoryEntity
import app.overbay.swiftfox.data.prefs.DevicePosture
import app.overbay.swiftfox.data.prefs.ToolbarPlacement
import app.overbay.swiftfox.engine.SwiftfoxWebView
import app.overbay.swiftfox.features.omnibox.OmniboxSearchScope
import app.overbay.swiftfox.features.reader.ReaderArticle
import app.overbay.swiftfox.ui.components.bottomSafeChrome
import app.overbay.swiftfox.ui.components.horizontalSafeChromeForEdges
import app.overbay.swiftfox.ui.components.safeChrome
import app.overbay.swiftfox.ui.components.topSafeChrome
import app.overbay.swiftfox.ui.tabs.SidebarToolbarCallbacks
import app.overbay.swiftfox.ui.tabs.SpacesSidebar
import app.overbay.swiftfox.ui.tabs.WorkspaceItemCallbacks
import app.overbay.swiftfox.ui.theme.rememberReduceMotion
import app.overbay.swiftfox.ui.zapper.ZapperHudOverlay
import kotlin.math.roundToInt


private class TabStripNavTracker {
    var lastTabId: String? = null
    var lastVisibleIds: List<String> = emptyList()
    var lastSpaceKey: String = ""
    var lastFullscreenOverlayOpen: Boolean = false
    var lastTabsRef: List<BrowserTabUi>? = null
    val cachedTabsById = LinkedHashMap<String, BrowserTabUi>(32)
}

@Composable
internal fun BrowserShellLayout(
    state: BrowserUiState,
    onFocusOmnibox: () -> Unit,
    onFocusSearchFresh: () -> Unit,
    onFocusOmniboxFromRect: (Rect?, OmniboxAnchor, Boolean) -> Unit = { _, _, prefill ->
        if (prefill) onFocusOmnibox() else onFocusSearchFresh()
    },
    onFocusOmniboxWithScope: (Rect?, OmniboxAnchor, OmniboxSearchScope) -> Unit = { rect, anchor, _ ->
        onFocusOmniboxFromRect(rect, anchor, false)
    },
    onOpenSearchSettings: () -> Unit = {},
    suppressShellImePadding: Boolean = false,
    hiddenOmniboxAnchor: OmniboxAnchor = OmniboxAnchor.NONE,
    omniboxMorphProgressProvider: () -> Float = { 0f },
    onGoBack: () -> Unit,
    onGoForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onDismissLoadError: () -> Unit = {},
    onOpenReaderMode: () -> Unit,
    onInstallWebApp: () -> Unit = {},
    onOpenSiteShield: () -> Unit = {},
    onOpenTabSwitcher: () -> Unit,
    onOpenSettings: () -> Unit,
    onSwitchAdjacentTab: (Int) -> Unit,
    onToggleWorkspaceSidebar: () -> Unit,
    onToggleUnfoldedRail: () -> Unit,
    onCloseFoldedSidebar: () -> Unit,
    onExpandFloatingPill: () -> Unit = {},
    onShareActiveTab: () -> Unit,
    onSelectSpace: (String) -> Unit,
    onSelectStartPageSpace: (String) -> Unit = onSelectSpace,
    onTogglePrivate: (Boolean) -> Unit,
    onCreateSpace: (String, String) -> Unit,
    onDeleteSpace: (String) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCreateTab: () -> Unit,
    onCreatePrivateTab: () -> Unit = {},
    onOpenUrl: (String) -> Unit,
    onAddEssential: (String, String) -> Unit,
    onRemoveEssential: (String) -> Unit,
    onFindQueryChange: (String) -> Unit,
    onFindNext: (Boolean) -> Unit,
    onCloseFind: () -> Unit,
    onAdjustZapperScope: (Int) -> Unit,
    onSetZapperScopeDepth: (Int) -> Unit,
    onSetZapperPreview: (Boolean) -> Unit,
    onZapOnce: () -> Unit,
    onBlockPermanently: () -> Unit,
    onUndoTemporaryZap: () -> Unit,
    onStopZapper: () -> Unit,
    tabWebContent: @Composable (tab: BrowserTabUi, isExiting: Boolean) -> Unit,
    itemCallbacks: WorkspaceItemCallbacks = WorkspaceItemCallbacks(
        onDeleteSpace = onDeleteSpace,
        onAddEssential = onAddEssential,
        onRemoveEssential = onRemoveEssential
    ),
    activeTabProgressFlow: StateFlow<Int>? = null,
    bookmarksFlow: StateFlow<List<BookmarkEntity>>? = null,
    historyFlow: StateFlow<List<HistoryEntity>>? = null,
    chromeHeights: ChromeBarHeights = remember { ChromeBarHeights() },
    toolbarCollapseProgressProvider: () -> Float = { 0f },
    pullToRefreshVisualState: PullToRefreshVisualState? = null,
    onChromeHeightsMeasured: (topBarPx: Int, bottomBarPx: Int) -> Unit = { _, _ -> }
) {
    val reduceMotion = rememberReduceMotion()
    val posture = state.windowState.posture
    val profile = state.activeProfile
    val placement = if (posture == DevicePosture.FOLDED && profile.toolbarPlacement.unfoldedOnly) {
        ToolbarPlacement.SPLIT
    } else {
        profile.toolbarPlacement
    }
    val showUnfoldedSidebar = posture == DevicePosture.UNFOLDED && profile.showSpacesSidebar && !state.isInPictureInPicture
    val hideChrome = state.isInPictureInPicture || state.isFullscreenVideo
    val activeTab = state.activeTab
    val isStartPage = activeTab == null || activeTab.isStartPage

    val isSidebarToolbarActive = !hideChrome && showUnfoldedSidebar && profile.toolbarInSidebar
    val isFloatingPillActive = !hideChrome &&
        !isSidebarToolbarActive &&
        posture == DevicePosture.UNFOLDED &&
        placement == ToolbarPlacement.FLOATING_PILL
    val hasTopToolbar = !hideChrome &&
        !isSidebarToolbarActive &&
        !isFloatingPillActive &&
        (placement == ToolbarPlacement.TOP || (placement == ToolbarPlacement.SPLIT && !isStartPage))
    val hasBottomToolbar = !hideChrome &&
        !isSidebarToolbarActive &&
        !isFloatingPillActive &&
        (placement == ToolbarPlacement.SPLIT || placement == ToolbarPlacement.BOTTOM)
    val hasDockedSidebar = showUnfoldedSidebar && !hideChrome
    val hasSideRail = !hideChrome && !isSidebarToolbarActive && placement == ToolbarPlacement.SIDE_RAIL
    val isFullscreenOverlayOpen = state.activeOverlay != BrowserOverlay.NONE ||
        state.isQrPairingOpen ||
        state.fxaAuthUrl != null ||
        state.readerArticle != null ||
        state.isOmniboxFocused

    val navTracker = remember { TabStripNavTracker() }

    val currentTabId = activeTab?.id
    val currentVisibleIds = remember(state.tabs, state.essentials, state.zenPinnedItems, state.activeSpaceId, state.isPrivateView) {
        state.loadedNavigableTabs.map { it.id }
    }
    val currentSpaceKey = if (state.isPrivateView) "private" else state.activeSpaceId
    val slideDirection = resolveTabSlideDirection(
        previousTabId = navTracker.lastTabId,
        nextTabId = currentTabId,
        previousVisibleIds = navTracker.lastVisibleIds,
        nextVisibleIds = currentVisibleIds,
        previousSpaceKey = navTracker.lastSpaceKey,
        nextSpaceKey = currentSpaceKey,
        wasFullscreenOverlayOpen = navTracker.lastFullscreenOverlayOpen,
        reduceMotion = reduceMotion
    )

    SideEffect {
        val prevId = navTracker.lastTabId
        val tabsChanged = state.tabs !== navTracker.lastTabsRef
        if (tabsChanged) {
            navTracker.lastTabsRef = state.tabs
            val hasAnyPrivateTabs = state.tabs.any { it.isPrivate }
            state.tabs.forEach { navTracker.cachedTabsById[it.id] = it }
            if (navTracker.cachedTabsById.size > state.tabs.size) {
                val openIds = state.tabs.mapTo(HashSet(state.tabs.size * 2)) { it.id }
                val iterator = navTracker.cachedTabsById.entries.iterator()
                while (iterator.hasNext()) {
                    val (id, cachedTab) = iterator.next()
                    if (id !in openIds) {
                        // Purge closed private tabs immediately once all private tabs are gone,
                        // and keep at most the single currently-exiting tab during its 280ms transition.
                        val keepBriefly = id == prevId && (!cachedTab.isPrivate || hasAnyPrivateTabs)
                        if (!keepBriefly) {
                            iterator.remove()
                        }
                    }
                }
            }
        }
        navTracker.lastTabId = currentTabId
        navTracker.lastVisibleIds = currentVisibleIds
        navTracker.lastSpaceKey = currentSpaceKey
        navTracker.lastFullscreenOverlayOpen = isFullscreenOverlayOpen
    }

    val currentOpenTabs by rememberUpdatedState(state.tabs)
    LaunchedEffect(currentTabId, state.tabs.size) {
        if (navTracker.cachedTabsById.size <= currentOpenTabs.size) return@LaunchedEffect
        delay(350)
        val openIds = currentOpenTabs.mapTo(HashSet(currentOpenTabs.size * 2)) { it.id }
        navTracker.cachedTabsById.keys.retainAll(openIds)
    }

    Surface(
        modifier = Modifier
            .fillMaxSize()
            .then(if (!suppressShellImePadding) Modifier.imePadding() else Modifier),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground
    ) {
        val barHorizontalInsets = WindowInsets.horizontalSafeChromeForEdges(
            includeStart = !hasDockedSidebar,
            includeEnd = !hasSideRail
        )
        val contentHorizontalInsets = if (hideChrome) {
            WindowInsets(0, 0, 0, 0)
        } else {
            barHorizontalInsets
        }
        val layoutDirection = LocalLayoutDirection.current
        val sidebarStartInsetDp = if (hasDockedSidebar) {
            WindowInsets.safeChrome
                .only(WindowInsetsSides.Start)
                .asPaddingValues()
                .calculateStartPadding(layoutDirection)
                .value
                .toInt()
        } else {
            0
        }
        val sidebarOccupiedWidthDp = if (hasDockedSidebar) {
            (if (state.isUnfoldedRailExpanded) {
                if (state.windowState.windowWidthDp < 780) 240 else 264
            } else {
                72
            }) + sidebarStartInsetDp
        } else {
            0
        }
        val availableBrowserWidthDp = (state.windowState.windowWidthDp - sidebarOccupiedWidthDp).coerceAtLeast(0)
        val showInlineTopNav = posture == DevicePosture.UNFOLDED && availableBrowserWidthDp >= 460

        Row(modifier = Modifier.fillMaxSize()) {
            // Optional collapsible Arc/Zen vertical Spaces sidebar when unfolded
            if (hasDockedSidebar) {
                SpacesSidebar(
                    state = state,
                    expanded = state.isUnfoldedRailExpanded,
                    isOverlayDrawer = false,
                    bottomBarPresent = false,
                    onToggleExpanded = onToggleUnfoldedRail,
                    onCloseDrawer = onCloseFoldedSidebar,
                    onSelectSpace = onSelectSpace,
                    onTogglePrivate = onTogglePrivate,
                    onSelectTab = onSelectTab,
                    onCloseTab = onCloseTab,
                    onCreateTab = onCreateTab,
                    onCreatePrivateTab = onCreatePrivateTab,
                    onCreateSpace = onCreateSpace,
                    onDeleteSpace = onDeleteSpace,
                    itemCallbacks = itemCallbacks,
                    showToolbarInSidebar = isSidebarToolbarActive,
                    toolbarCallbacks = if (isSidebarToolbarActive) {
                        SidebarToolbarCallbacks(
                            onFocusOmnibox = { rect ->
                                onFocusOmniboxFromRect(
                                    rect,
                                    OmniboxAnchor.SIDEBAR_OMNIBOX,
                                    !isStartPage
                                )
                            },
                            onGoBack = onGoBack,
                            onGoForward = onGoForward,
                            onReloadOrStop = onReloadOrStop,
                            onOpenSiteShield = onOpenSiteShield,
                            onOpenReaderMode = onOpenReaderMode,
                            onInstallWebApp = onInstallWebApp,
                            onOpenSettings = onOpenSettings,
                            hideOmniboxProvider = {
                                hiddenOmniboxAnchor == OmniboxAnchor.SIDEBAR_OMNIBOX &&
                                    omniboxMorphProgressProvider() > 0.001f
                            }
                        )
                    } else {
                        null
                    }
                )
            }

            // Main browser column with 1:1 scroll-linked overlay toolbars & edge-to-edge transparent nav bar
            BrowserChromeViewportLayout(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .clipToBounds(),
                collapseProgressProvider = toolbarCollapseProgressProvider,
                onChromeHeightsMeasured = { topPx, bottomPx ->
                    chromeHeights.update(topPx, bottomPx)
                    onChromeHeightsMeasured(topPx, bottomPx)
                },
                statusBarStrip = {
                    if (!hideChrome) {
                        val stripColor = when {
                            hasTopToolbar && !(placement == ToolbarPlacement.TOP && isStartPage) ->
                                MaterialTheme.colorScheme.surfaceContainerLow
                            isStartPage -> MaterialTheme.colorScheme.background
                            else -> MaterialTheme.colorScheme.surface
                        }
                        Spacer(
                            modifier = Modifier
                                .fillMaxWidth()
                                .windowInsetsTopHeight(WindowInsets.topSafeChrome)
                                .background(stripColor)
                        )
                    }
                },
                findBar = {
                    AnimatedVisibility(
                        visible = state.findInPage.visible && !hideChrome,
                        enter = if (reduceMotion) EnterTransition.None else (slideInVertically { -it } + fadeIn()),
                        exit = if (reduceMotion) ExitTransition.None else (slideOutVertically { -it } + fadeOut())
                    ) {
                        FindInPageBar(
                            state = state.findInPage,
                            horizontalInsets = barHorizontalInsets,
                            onQueryChange = onFindQueryChange,
                            onFindNext = onFindNext,
                            onClose = onCloseFind
                        )
                    }
                },
                topBar = {
                    if (!hideChrome && !isSidebarToolbarActive && !isFloatingPillActive) {
                        when (placement) {
                            ToolbarPlacement.TOP -> {
                                FullOmniboxToolbar(
                                    state = state,
                                    activeTabProgressFlow = activeTabProgressFlow,
                                    isTop = true,
                                    showInlineNav = showInlineTopNav,
                                    showTrailingActions = true,
                                    showUrlPill = !isStartPage,
                                    showSidebarToggle = posture == DevicePosture.FOLDED,
                                    isSidebarOpen = state.isFoldedSidebarOpen,
                                    horizontalInsets = barHorizontalInsets,
                                    hideUrlPillProvider = {
                                        hiddenOmniboxAnchor == OmniboxAnchor.TOP_BAR &&
                                            omniboxMorphProgressProvider() > 0.001f
                                    },
                                    onToggleSidebar = onToggleWorkspaceSidebar,
                                    onFocusOmnibox = { rect ->
                                        onFocusOmniboxFromRect(rect, OmniboxAnchor.TOP_BAR, true)
                                    },
                                    onGoBack = onGoBack,
                                    onGoForward = onGoForward,
                                    onReloadOrStop = onReloadOrStop,
                                    onOpenReaderMode = onOpenReaderMode,
                                    onInstallWebApp = onInstallWebApp,
                                    onOpenSiteShield = onOpenSiteShield,
                                    onOpenSettings = onOpenSettings,
                                    onOpenTabSwitcher = onOpenTabSwitcher,
                                    onSwitchAdjacentTab = onSwitchAdjacentTab
                                )
                            }
                            ToolbarPlacement.SPLIT -> {
                                if (!isStartPage) {
                                    FullOmniboxToolbar(
                                        state = state,
                                        activeTabProgressFlow = activeTabProgressFlow,
                                        isTop = true,
                                        showInlineNav = false,
                                        showTrailingActions = false,
                                        horizontalInsets = barHorizontalInsets,
                                        hideUrlPillProvider = {
                                            hiddenOmniboxAnchor == OmniboxAnchor.TOP_BAR &&
                                                omniboxMorphProgressProvider() > 0.001f
                                        },
                                        onFocusOmnibox = { rect ->
                                            onFocusOmniboxFromRect(rect, OmniboxAnchor.TOP_BAR, true)
                                        },
                                        onGoBack = onGoBack,
                                        onGoForward = onGoForward,
                                        onReloadOrStop = onReloadOrStop,
                                        onOpenReaderMode = onOpenReaderMode,
                                        onInstallWebApp = onInstallWebApp,
                                        onOpenSiteShield = onOpenSiteShield,
                                        onOpenSettings = onOpenSettings,
                                        onOpenTabSwitcher = onOpenTabSwitcher,
                                        onSwitchAdjacentTab = onSwitchAdjacentTab
                                    )
                                }
                            }
                            ToolbarPlacement.BOTTOM,
                            ToolbarPlacement.SIDE_RAIL,
                            ToolbarPlacement.FLOATING_PILL -> Unit
                        }
                    }
                },
                bottomBar = {
                    if (!hideChrome && !isSidebarToolbarActive && !isFloatingPillActive) {
                        when (placement) {
                            ToolbarPlacement.SPLIT -> {
                                SplitBottomActionBar(
                                    state = state,
                                    isSidebarOpen = if (posture == DevicePosture.FOLDED) {
                                        state.isFoldedSidebarOpen
                                    } else {
                                        profile.showSpacesSidebar && state.isUnfoldedRailExpanded
                                    },
                                    horizontalInsets = barHorizontalInsets,
                                    onToggleSidebar = onToggleWorkspaceSidebar,
                                    onShareActiveTab = onShareActiveTab,
                                    onCreateTab = onCreateTab,
                                    onCreatePrivateTab = onCreatePrivateTab,
                                    onOpenTabSwitcher = onOpenTabSwitcher,
                                    onOpenSettings = onOpenSettings
                                )
                            }
                            ToolbarPlacement.BOTTOM -> {
                                FullOmniboxToolbar(
                                    state = state,
                                    activeTabProgressFlow = activeTabProgressFlow,
                                    isTop = false,
                                    showInlineNav = false,
                                    showTrailingActions = true,
                                    showUrlPill = !isStartPage,
                                    showSidebarToggle = posture == DevicePosture.FOLDED,
                                    isSidebarOpen = state.isFoldedSidebarOpen,
                                    horizontalInsets = barHorizontalInsets,
                                    hideUrlPillProvider = {
                                        hiddenOmniboxAnchor == OmniboxAnchor.BOTTOM_BAR &&
                                            omniboxMorphProgressProvider() > 0.001f
                                    },
                                    onToggleSidebar = onToggleWorkspaceSidebar,
                                    onFocusOmnibox = { rect ->
                                        onFocusOmniboxFromRect(rect, OmniboxAnchor.BOTTOM_BAR, true)
                                    },
                                    onGoBack = onGoBack,
                                    onGoForward = onGoForward,
                                    onReloadOrStop = onReloadOrStop,
                                    onOpenReaderMode = onOpenReaderMode,
                                    onInstallWebApp = onInstallWebApp,
                                    onOpenSiteShield = onOpenSiteShield,
                                    onOpenSettings = onOpenSettings,
                                    onOpenTabSwitcher = onOpenTabSwitcher,
                                    onSwitchAdjacentTab = onSwitchAdjacentTab
                                )
                            }
                            ToolbarPlacement.TOP,
                            ToolbarPlacement.SIDE_RAIL,
                            ToolbarPlacement.FLOATING_PILL -> Unit
                        }
                    }
                },
                content = {
                    AnimatedContent(
                        targetState = currentTabId,
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(contentHorizontalInsets),
                        transitionSpec = {
                            when {
                                reduceMotion || navTracker.lastFullscreenOverlayOpen ->
                                    (EnterTransition.None togetherWith ExitTransition.None) using SizeTransform(clip = false)
                                slideDirection > 0 ->
                                    (slideInHorizontally(tween(280, easing = EmphasizedDecelerateEasing)) { it } togetherWith
                                        slideOutHorizontally(tween(280, easing = EmphasizedDecelerateEasing)) { -it }) using
                                        SizeTransform(clip = false)
                                slideDirection < 0 ->
                                    (slideInHorizontally(tween(280, easing = EmphasizedDecelerateEasing)) { -it } togetherWith
                                        slideOutHorizontally(tween(280, easing = EmphasizedDecelerateEasing)) { it }) using
                                        SizeTransform(clip = false)
                                else ->
                                    (fadeIn(tween(140)) togetherWith fadeOut(tween(120))) using SizeTransform(clip = false)
                            }
                        },
                        label = "tab_strip_slide"
                    ) { renderedTabId ->
                        val renderedTab = if (renderedTabId == currentTabId) {
                            activeTab
                        } else {
                            state.tabs.firstOrNull { it.id == renderedTabId }
                                ?: renderedTabId?.let { navTracker.cachedTabsById[it] }
                        }
                        if (renderedTab == null || renderedTab.isStartPage) {
                            StartPageContent(
                                state = state,
                                onFocusOmnibox = onFocusSearchFresh,
                                onFocusOmniboxFromRect = { rect ->
                                    onFocusOmniboxFromRect(rect, OmniboxAnchor.START_PAGE, false)
                                },
                                onFocusOmniboxWithScope = { rect, scope ->
                                    onFocusOmniboxWithScope(rect, OmniboxAnchor.START_PAGE, scope)
                                },
                                onOpenSearchSettings = onOpenSearchSettings,
                                hideSearchCapsuleProvider = {
                                    hiddenOmniboxAnchor == OmniboxAnchor.START_PAGE &&
                                        omniboxMorphProgressProvider() > 0.001f
                                },
                                onOpenUrl = onOpenUrl,
                                onSelectSpace = onSelectSpace,
                                onSelectStartPageSpace = onSelectStartPageSpace,
                                onSelectTab = onSelectTab,
                                onAddEssential = onAddEssential,
                                onRemoveEssential = onRemoveEssential,
                                onCloseTab = onCloseTab,
                                bookmarksFlow = bookmarksFlow,
                                historyFlow = historyFlow,
                                itemCallbacks = itemCallbacks,
                                addBottomNavInset = !hasBottomToolbar && !hideChrome,
                                extraBottomPadding = if (isFloatingPillActive) 80.dp else 0.dp,
                                modifier = Modifier.insetByChromeHeights(chromeHeights)
                            )
                        } else {
                            tabWebContent(renderedTab, renderedTabId != currentTabId)
                        }
                    }
                },
                hudOverlay = {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(contentHorizontalInsets)
                    ) {
                        if (!hideChrome && pullToRefreshVisualState != null) {
                            PullToRefreshIndicatorOverlay(
                                visualState = pullToRefreshVisualState,
                                modifier = Modifier.align(Alignment.TopCenter)
                            )
                        }

                        // Loading progress indicator when no top/bottom bar is docked
                        if (!hideChrome &&
                            (hasSideRail || isFloatingPillActive || isSidebarToolbarActive) &&
                            !isStartPage
                        ) {
                            ToolbarProgressSlot(
                                isLoading = activeTab?.isLoading == true,
                                fallbackProgress = activeTab?.progress ?: 0,
                                activeTabProgressFlow = activeTabProgressFlow,
                                dividerAlignment = Alignment.TopCenter,
                                showIdleDivider = false,
                                modifier = Modifier.align(Alignment.TopCenter)
                            )
                        }

                        // Compact top domain badge when Side Rail placement is active on unfolded display
                        if (hasSideRail && activeTab != null && !activeTab.isStartPage) {
                            val sideRailBadgeBounds = remember { BoundsHolder() }
                            val sideRailBadgeEnabled by remember {
                                derivedStateOf { toolbarCollapseProgressProvider() < 0.5f }
                            }
                            Surface(
                                onClick = {
                                    onFocusOmniboxFromRect(
                                        sideRailBadgeBounds.currentBoundsInRoot(),
                                        OmniboxAnchor.SIDE_RAIL_BADGE,
                                        true
                                    )
                                },
                                enabled = sideRailBadgeEnabled,
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 8.dp)
                                    .heightIn(min = 48.dp)
                                    .onPlaced { coords ->
                                        sideRailBadgeBounds.coordinates = coords
                                    }
                                    .graphicsLayer {
                                        val progress = toolbarCollapseProgressProvider().coerceIn(0f, 1f)
                                        translationY = -(size.height + 24f) * progress
                                        val hideForMorph = hiddenOmniboxAnchor == OmniboxAnchor.SIDE_RAIL_BADGE &&
                                            omniboxMorphProgressProvider() > 0.001f
                                        alpha = if (hideForMorph) 0f else (1f - progress).coerceIn(0f, 1f)
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (activeTab.isSecureHttps) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = activeTab.displayHost,
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = state.isReaderLoading,
                            enter = if (reduceMotion) {
                                EnterTransition.None
                            } else {
                                fadeIn(tween(150)) + scaleIn(tween(180, easing = EmphasizedDecelerateEasing), initialScale = 0.92f)
                            },
                            exit = if (reduceMotion) {
                                ExitTransition.None
                            } else {
                                fadeOut(tween(120)) + scaleOut(tween(140, easing = EmphasizedAccelerateEasing), targetScale = 0.94f)
                            },
                            modifier = Modifier.align(Alignment.Center),
                            label = "reader_loading_pill"
                        ) {
                            Surface(
                                shape = RoundedCornerShape(24.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                tonalElevation = 4.dp,
                                modifier = Modifier.padding(20.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                    Text("Preparing Reader Mode", style = MaterialTheme.typography.labelLarge)
                                }
                            }
                        }

                        // Unfolded Floating Bottom Pill overlay (topBarH == 0, bottomBarH == 0 -> zero WebView resize/overscroll)
                        if (isFloatingPillActive && !state.zapper.isActive) {
                            FloatingBottomPillBar(
                                state = state,
                                collapseProgressProvider = toolbarCollapseProgressProvider,
                                hideUrlPillProvider = {
                                    hiddenOmniboxAnchor == OmniboxAnchor.FLOATING_PILL &&
                                        omniboxMorphProgressProvider() > 0.001f
                                },
                                showSidebarToggle = !showUnfoldedSidebar,
                                onToggleSidebar = onToggleWorkspaceSidebar,
                                onFocusOmnibox = { rect ->
                                    onFocusOmniboxFromRect(rect, OmniboxAnchor.FLOATING_PILL, true)
                                },
                                onExpandFloatingPill = onExpandFloatingPill,
                                onGoBack = onGoBack,
                                onGoForward = onGoForward,
                                onReloadOrStop = onReloadOrStop,
                                onOpenReaderMode = onOpenReaderMode,
                                onInstallWebApp = onInstallWebApp,
                                onOpenSiteShield = onOpenSiteShield,
                                onOpenSettings = onOpenSettings,
                                onOpenTabSwitcher = onOpenTabSwitcher,
                                onSwitchAdjacentTab = onSwitchAdjacentTab,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .windowInsetsPadding(WindowInsets.bottomSafeChrome)
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                            )
                        }

                        val loadError = activeTab?.loadError
                        if (!hideChrome &&
                            loadError != null &&
                            !activeTab.isStartPage &&
                            !activeTab.isLoading &&
                            !state.zapper.isActive
                        ) {
                            MainFrameLoadErrorCard(
                                error = loadError,
                                onRetry = onReloadOrStop,
                                onDismiss = onDismissLoadError,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .then(
                                        if (!hasBottomToolbar) {
                                            Modifier.windowInsetsPadding(WindowInsets.bottomSafeChrome)
                                        } else {
                                            Modifier
                                        }
                                    )
                                    .padding(
                                        start = 16.dp,
                                        end = 16.dp,
                                        top = 12.dp,
                                        bottom = if (isFloatingPillActive) 80.dp else 12.dp
                                    )
                            )
                        }

                        val dockZapperTop = state.zapper.selectedSelector != null &&
                            state.zapper.selectedViewportCenterY > 0.55f
                        androidx.compose.animation.AnimatedVisibility(
                            visible = state.zapper.isActive && !hideChrome,
                            enter = if (reduceMotion) {
                                EnterTransition.None
                            } else {
                                fadeIn(tween(180)) + slideInVertically(tween(220, easing = EmphasizedDecelerateEasing)) {
                                    if (dockZapperTop) -it else it
                                }
                            },
                            exit = if (reduceMotion) {
                                ExitTransition.None
                            } else {
                                fadeOut(tween(150)) + slideOutVertically(tween(180, easing = EmphasizedAccelerateEasing)) {
                                    if (dockZapperTop) -it else it
                                }
                            },
                            modifier = Modifier
                                .align(if (dockZapperTop) Alignment.TopCenter else Alignment.BottomCenter)
                                .then(
                                    if (!dockZapperTop && !hasBottomToolbar) {
                                        Modifier.windowInsetsPadding(WindowInsets.bottomSafeChrome)
                                    } else {
                                        Modifier
                                    }
                                ),
                            label = "zapper_hud_visibility"
                        ) {
                            ZapperHudOverlay(
                                state = state.zapper,
                                onAdjustScope = onAdjustZapperScope,
                                onSetScopeDepth = onSetZapperScopeDepth,
                                onSetPreview = onSetZapperPreview,
                                onZapOnce = onZapOnce,
                                onBlockPermanently = onBlockPermanently,
                                onUndoTemporaryZap = onUndoTemporaryZap,
                                onDone = onStopZapper
                            )
                        }
                    }
                },
                foldedDrawer = {
                    if (posture == DevicePosture.FOLDED && !hideChrome) {
                        Box(modifier = Modifier.fillMaxSize()) {
                            FoldedSidebarDrawerOverlay(
                                state = state,
                                reduceMotion = reduceMotion,
                                hasBottomToolbar = hasBottomToolbar,
                                onCloseFoldedSidebar = onCloseFoldedSidebar,
                                onSelectSpace = onSelectSpace,
                                onTogglePrivate = onTogglePrivate,
                                onSelectTab = onSelectTab,
                                onCloseTab = onCloseTab,
                                onCreateTab = onCreateTab,
                                onCreatePrivateTab = onCreatePrivateTab,
                                onOpenUrl = onOpenUrl,
                                onCreateSpace = onCreateSpace,
                                onDeleteSpace = onDeleteSpace,
                                itemCallbacks = itemCallbacks
                            )
                        }
                    }
                }
            )

            // Unfolded right-edge ergonomic Side Rail
            if (hasSideRail) {
                ErgonomicSideRail(
                    state = state,
                    hideSearchButtonProvider = {
                        hiddenOmniboxAnchor == OmniboxAnchor.SIDE_RAIL_BUTTON &&
                            omniboxMorphProgressProvider() > 0.001f
                    },
                    onFocusOmnibox = { rect ->
                        onFocusOmniboxFromRect(rect, OmniboxAnchor.SIDE_RAIL_BUTTON, true)
                    },
                    onGoBack = onGoBack,
                    onGoForward = onGoForward,
                    onReloadOrStop = onReloadOrStop,
                    onOpenReaderMode = onOpenReaderMode,
                    onInstallWebApp = onInstallWebApp,
                    onOpenSettings = onOpenSettings,
                    onOpenTabSwitcher = onOpenTabSwitcher,
                    onCreateTab = onCreateTab
                )
            }
        }
    }
}

@Composable
private fun BoxScope.FoldedSidebarDrawerOverlay(
    state: BrowserUiState,
    reduceMotion: Boolean,
    hasBottomToolbar: Boolean,
    onCloseFoldedSidebar: () -> Unit,
    onSelectSpace: (String) -> Unit,
    onTogglePrivate: (Boolean) -> Unit,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onCreateTab: () -> Unit,
    onCreatePrivateTab: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onCreateSpace: (String, String) -> Unit,
    onDeleteSpace: (String) -> Unit,
    itemCallbacks: WorkspaceItemCallbacks
) {
    AnimatedVisibility(
        visible = state.isFoldedSidebarOpen,
        enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(240)),
        exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(200))
    ) {
        val scrimInteractionSource = remember { MutableInteractionSource() }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.48f))
                .clickable(
                    interactionSource = scrimInteractionSource,
                    indication = null,
                    onClick = onCloseFoldedSidebar
                )
        )
    }

    var drawerDragOffsetPx by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val drawerScope = rememberCoroutineScope()
    val dismissThresholdPx = with(LocalDensity.current) { 72.dp.toPx() }
    val currentOnCloseFoldedSidebar by rememberUpdatedState(onCloseFoldedSidebar)
    val currentReduceMotion by rememberUpdatedState(reduceMotion)
    LaunchedEffect(state.isFoldedSidebarOpen) {
        if (state.isFoldedSidebarOpen) {
            settleJob?.cancel()
            drawerDragOffsetPx = 0f
        }
    }

    fun settleDrawerBackToOrigin() {
        settleJob?.cancel()
        val startOffset = drawerDragOffsetPx
        if (currentReduceMotion || kotlin.math.abs(startOffset) < 0.5f) {
            drawerDragOffsetPx = 0f
            return
        }
        settleJob = drawerScope.launch {
            val anim = Animatable(startOffset)
            anim.animateTo(
                targetValue = 0f,
                animationSpec = tween(180, easing = EmphasizedDecelerateEasing)
            ) {
                drawerDragOffsetPx = value
            }
            drawerDragOffsetPx = 0f
        }
    }

    AnimatedVisibility(
        visible = state.isFoldedSidebarOpen,
        enter = if (reduceMotion) {
            EnterTransition.None
        } else {
            slideInHorizontally(tween(280, easing = EmphasizedDecelerateEasing)) { -it }
        },
        exit = if (reduceMotion) {
            ExitTransition.None
        } else {
            slideOutHorizontally(tween(220, easing = EmphasizedAccelerateEasing)) { -it }
        },
        modifier = Modifier.align(Alignment.CenterStart)
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .offset { IntOffset(drawerDragOffsetPx.roundToInt(), 0) }
                .pointerInput(dismissThresholdPx) {
                    detectHorizontalDragGestures(
                        onDragStart = {
                            settleJob?.cancel()
                        },
                        onDragEnd = {
                            if (drawerDragOffsetPx < -dismissThresholdPx) {
                                currentOnCloseFoldedSidebar()
                            } else {
                                settleDrawerBackToOrigin()
                            }
                        },
                        onDragCancel = {
                            settleDrawerBackToOrigin()
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            drawerDragOffsetPx = (drawerDragOffsetPx + dragAmount).coerceAtMost(0f)
                        }
                    )
                }
        ) {
            SpacesSidebar(
                state = state,
                expanded = true,
                isOverlayDrawer = true,
                bottomBarPresent = hasBottomToolbar,
                onToggleExpanded = onCloseFoldedSidebar,
                onCloseDrawer = onCloseFoldedSidebar,
                onSelectSpace = onSelectSpace,
                onTogglePrivate = onTogglePrivate,
                onSelectTab = onSelectTab,
                onCloseTab = onCloseTab,
                onCreateTab = onCreateTab,
                onCreatePrivateTab = onCreatePrivateTab,
                onCreateSpace = onCreateSpace,
                onDeleteSpace = onDeleteSpace,
                itemCallbacks = itemCallbacks
            )
        }
    }
}

internal class WebViewContainerBinder(
    private val collapseBridge: ToolbarCollapseBridge,
    private val pullToRefreshVisualState: PullToRefreshVisualState,
    private val collapseScope: CoroutineScope,
    private val isHideToolbarsEnabled: () -> Boolean,
    private val isForceExpandToolbars: () -> Boolean,
    private val isSuppressFullViewportAtRest: () -> Boolean = isForceExpandToolbars,
    private val onReloadActiveTab: () -> Unit,
    private val onAnimateCollapseTo: (Float) -> Unit
) {
    private var boundContainer: WebViewContainer? = null
    private var boundWebView: SwiftfoxWebView? = null
    private var boundActiveState: Boolean? = null
    private var lastObservedIsLoading: Boolean = false
    private val restViewportState = TopOnlyRestViewportState()
    private var settleScrollabilityJob: Job? = null

    private fun cancelSettleScrollabilityCheck() {
        settleScrollabilityJob?.cancel()
        settleScrollabilityJob = null
    }

    private fun scheduleSettleScrollabilityCheck(
        webContainer: WebViewContainer,
        targetWebView: SwiftfoxWebView
    ) {
        if (settleScrollabilityJob?.isActive == true) return
        settleScrollabilityJob = collapseScope.launch {
            try {
                for (attempt in 0 until MAX_SETTLE_MEASUREMENT_ATTEMPTS) {
                    delay(SETTLE_SCROLLABILITY_DELAY_MS)
                    if (boundActiveState != true ||
                        boundContainer !== webContainer ||
                        boundWebView !== targetWebView ||
                        lastObservedIsLoading
                    ) {
                        return@launch
                    }
                    if (collapseBridge.renderedProgress > EXPANDED_EPSILON) {
                        restViewportState.onToolbarCollapsedDuringScroll()
                        val allowFull = isHideToolbarsEnabled() && !isSuppressFullViewportAtRest()
                        collapseBridge.updateKeepFullViewportAtRest(allowFull)
                        return@launch
                    }
                    if (collapseBridge.isUserDragging || collapseBridge.snapJob?.isActive == true) {
                        continue
                    }
                    val extent = targetWebView.verticalScrollExtentPx
                    if (extent <= 0) {
                        continue
                    }
                    val stillHideEnabled = isHideToolbarsEnabled()
                    val suppressAtRest = isSuppressFullViewportAtRest()
                    val keep = restViewportState.onSettledMeasurement(
                        hideToolbarsEnabled = stillHideEnabled,
                        suppressFullViewportAtRest = suppressAtRest,
                        topBarHeightPx = collapseBridge.topBarHeightPx,
                        bottomBarHeightPx = collapseBridge.bottomBarHeightPx,
                        scrollRange = targetWebView.verticalScrollRangePx,
                        scrollExtent = extent,
                        minScrollableOverflowPx = collapseBridge.minScrollableOverflowPx(),
                        isFullViewportMeasured = webContainer.isViewportFullHeight
                    )
                    collapseBridge.updateKeepFullViewportAtRest(keep)
                    return@launch
                }
            } finally {
                if (settleScrollabilityJob === coroutineContext[Job]) {
                    settleScrollabilityJob = null
                }
            }
        }
    }

    private val pullProgressCallback: (Float, Boolean) -> Unit = { pullPx, dragging ->
        pullToRefreshVisualState.updatePull(pullPx, dragging)
    }
    private val pullTriggerCallback: () -> Unit = {
        pullToRefreshVisualState.triggerRefreshPulse()
        onReloadActiveTab()
    }
    private val gestureStartCallback: () -> Unit = {
        cancelSettleScrollabilityCheck()
        collapseBridge.isUserDragging = true
        collapseBridge.snapJob?.cancel()
        collapseBridge.cancelFlingWork()
        collapseBridge.controller.onGestureStart()
    }
    private val gestureDragDeltaCallback: (Float, SwiftfoxWebView) -> Float = { rawDeltaY, wv ->
        val consumed = collapseBridge.controller.onDragDelta(
            rawDeltaY = rawDeltaY,
            travelDistancePx = collapseBridge.effectiveTravelDistancePx(),
            scrollRange = wv.verticalScrollRangePx,
            scrollExtent = wv.verticalScrollExtentPx,
            minScrollableOverflowPx = collapseBridge.minScrollableOverflowPx(),
            enabled = isHideToolbarsEnabled(),
            forceExpanded = isForceExpandToolbars()
        )
        val next = collapseBridge.controller.collapseProgress
        if (next > EXPANDED_EPSILON && !restViewportState.tabAllowsFullViewportAtRest) {
            restViewportState.onToolbarCollapsedDuringScroll()
            collapseBridge.keepFullViewportAtRest =
                isHideToolbarsEnabled() && !isSuppressFullViewportAtRest()
        }
        val host = boundContainer
        collapseBridge.applyProgress(
            progress = next,
            expandedViewport = (host?.isViewportExpanded == true) || next > 0.001f
        )
        consumed
    }
    private val gestureEndCallback: (Float, SwiftfoxWebView, Boolean) -> Unit = { velocityY, wv, handoffFling ->
        collapseBridge.isUserDragging = false
        val minFling = boundContainer?.minFlingVelocityPx ?: 0f
        val effectiveVelocityY = collapseBridge.controller.sanitizeSnapVelocity(
            velocityY = velocityY,
            minFlingVelocityPxPerSec = minFling
        )
        val target = collapseBridge.controller.resolveSnapTarget(
            velocityY = effectiveVelocityY,
            minFlingVelocityPxPerSec = minFling,
            scrollY = wv.scrollY,
            scrollRange = wv.verticalScrollRangePx,
            scrollExtent = wv.verticalScrollExtentPx,
            minScrollableOverflowPx = collapseBridge.minScrollableOverflowPx(),
            enabled = isHideToolbarsEnabled(),
            forceExpanded = isForceExpandToolbars(),
            webViewTranslatesWithTopBar = collapseBridge.hasTopBar
        )
        onAnimateCollapseTo(target)
        val host = boundContainer
        if (host != null &&
            target <= EXPANDED_EPSILON &&
            restViewportState.canScheduleSettleAfterGesture(
                isLoading = lastObservedIsLoading,
                hideToolbarsEnabled = isHideToolbarsEnabled(),
                suppressFullViewportAtRest = isSuppressFullViewportAtRest(),
                topBarHeightPx = collapseBridge.topBarHeightPx,
                bottomBarHeightPx = collapseBridge.bottomBarHeightPx
            )
        ) {
            scheduleSettleScrollabilityCheck(host, wv)
        }
        if (handoffFling && kotlin.math.abs(effectiveVelocityY) >= minFling) {
            val flingVy = (-effectiveVelocityY).roundToInt()
            val canScrollInFlingDirection = if (flingVy > 0) {
                wv.canScrollVertically(1)
            } else {
                wv.scrollY > 0 && wv.canScrollVertically(-1)
            }
            if (canScrollInFlingDirection) {
                wv.flingScroll(0, flingVy)
            }
        }
    }
    private val domPullBlockedCallback: () -> Unit = {
        boundContainer?.handleDomPullToRefreshBlocked()
    }
    private val scrollMetricsCallback: (Int, Int, Int, Int) -> Unit = { scrollY, deltaY, scrollRange, scrollExtent ->
        val host = boundContainer
        if (host != null) {
            collapseBridge.onFlingScrollMetrics(
                host = host,
                scrollY = scrollY,
                deltaY = deltaY,
                scrollRange = scrollRange,
                scrollExtent = scrollExtent,
                enabled = isHideToolbarsEnabled(),
                forceExpanded = isForceExpandToolbars(),
                isEnabledProvider = isHideToolbarsEnabled,
                isForceExpandedProvider = isForceExpandToolbars,
                coroutineScope = collapseScope,
                onAnimateCollapseTo = onAnimateCollapseTo
            )
        }
    }

    fun bind(
        webContainer: WebViewContainer,
        targetWebView: SwiftfoxWebView,
        isActiveTab: Boolean,
        isLoading: Boolean = false,
        pageUrl: String? = null,
        hideToolbarsEnabled: Boolean = isHideToolbarsEnabled(),
        suppressFullViewportAtRest: Boolean = isSuppressFullViewportAtRest(),
        topBarHeightPx: Int = collapseBridge.topBarHeightPx,
        bottomBarHeightPx: Int = collapseBridge.bottomBarHeightPx
    ) {
        val targetChanged = boundContainer !== webContainer ||
            boundWebView !== targetWebView ||
            boundActiveState != isActiveTab

        boundContainer = webContainer
        boundWebView = targetWebView
        boundActiveState = isActiveTab
        lastObservedIsLoading = isLoading

        if (isActiveTab) {
            collapseBridge.attachActiveContainer(webContainer)
            val outcome = restViewportState.onBind(
                targetChanged = targetChanged,
                isLoading = isLoading,
                pageUrl = pageUrl,
                hideToolbarsEnabled = hideToolbarsEnabled,
                suppressFullViewportAtRest = suppressFullViewportAtRest,
                topBarHeightPx = topBarHeightPx,
                bottomBarHeightPx = bottomBarHeightPx,
                scrollRange = targetWebView.verticalScrollRangePx,
                scrollExtent = targetWebView.verticalScrollExtentPx,
                minScrollableOverflowPx = collapseBridge.minScrollableOverflowPx()
            )
            if (outcome.shouldCancelSettleCheck) {
                cancelSettleScrollabilityCheck()
            }

            collapseBridge.keepFullViewportAtRest = outcome.keepFullViewportAtRest

            val progress = collapseBridge.renderedProgress
            webContainer.updateChromeMetrics(
                topBarHeightPx = topBarHeightPx,
                bottomBarHeightPx = bottomBarHeightPx,
                collapseProgress = progress,
                expandedViewport = progress > 0.001f ||
                    (collapseBridge.isUserDragging && webContainer.isViewportExpanded),
                keepFullViewportAtRest = outcome.keepFullViewportAtRest
            )

            if (outcome.shouldScheduleSettleCheck) {
                scheduleSettleScrollabilityCheck(webContainer, targetWebView)
            }

            if (targetChanged) {
                webContainer.onPullToRefreshProgress = pullProgressCallback
                webContainer.onPullToRefreshTrigger = pullTriggerCallback
                webContainer.onGestureStart = gestureStartCallback
                webContainer.onGestureDragDelta = gestureDragDeltaCallback
                webContainer.onGestureEnd = gestureEndCallback
                targetWebView.onDomPullToRefreshBlocked = domPullBlockedCallback
                targetWebView.onScrollMetricsChanged = scrollMetricsCallback
            }
        } else if (targetChanged) {
            cancelSettleScrollabilityCheck()
            collapseBridge.detachContainer(webContainer)
            webContainer.pullToRefreshEnabled = false
            webContainer.clearGestureCallbacks()
            targetWebView.onScrollMetricsChanged = null
            targetWebView.onDomPullToRefreshBlocked = null
            webContainer.updateChromeMetrics(
                topBarHeightPx = collapseBridge.topBarHeightPx,
                bottomBarHeightPx = collapseBridge.bottomBarHeightPx,
                collapseProgress = 0f,
                expandedViewport = false,
                keepFullViewportAtRest = webContainer.keepFullViewportAtRest
            )
        }
    }

    fun unbind(webContainer: WebViewContainer) {
        cancelSettleScrollabilityCheck()
        collapseBridge.detachContainer(webContainer)
        webContainer.pullToRefreshEnabled = false
        webContainer.clearGestureCallbacks()
        (webContainer.getChildAt(0) as? SwiftfoxWebView)?.apply {
            onScrollMetricsChanged = null
            onDomPullToRefreshBlocked = null
            translationY = 0f
        }
        if (boundContainer === webContainer) {
            boundContainer = null
            boundWebView = null
            boundActiveState = null
        }
    }

    private companion object {
        const val SETTLE_SCROLLABILITY_DELAY_MS = 250L
        const val MAX_SETTLE_MEASUREMENT_ATTEMPTS = 3
    }
}
