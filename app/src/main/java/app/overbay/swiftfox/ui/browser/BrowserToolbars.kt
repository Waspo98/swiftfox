package app.overbay.swiftfox.ui.browser

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import app.overbay.swiftfox.ui.icons.automirrored.MenuBook
import app.overbay.swiftfox.ui.icons.automirrored.ViewSidebar
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import app.overbay.swiftfox.ui.icons.rounded.DesktopWindows
import app.overbay.swiftfox.ui.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import app.overbay.swiftfox.ui.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import app.overbay.swiftfox.ui.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import app.overbay.swiftfox.ui.icons.rounded.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.ui.components.bottomSafeChrome
import app.overbay.swiftfox.ui.components.horizontalSafeChrome
import app.overbay.swiftfox.ui.components.safeChrome
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import app.overbay.swiftfox.ui.theme.rememberReduceMotion


private class DragAccum(
    var x: Float = 0f,
    var y: Float = 0f
)

@Composable
internal fun FullOmniboxToolbar(
    state: BrowserUiState,
    isTop: Boolean,
    showInlineNav: Boolean,
    showTrailingActions: Boolean,
    onFocusOmnibox: (Rect?) -> Unit,
    onGoBack: () -> Unit,
    onGoForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onOpenReaderMode: () -> Unit,
    onInstallWebApp: () -> Unit,
    onOpenSiteShield: () -> Unit = {},
    onOpenSettings: () -> Unit,
    onOpenTabSwitcher: () -> Unit,
    onSwitchAdjacentTab: (Int) -> Unit,
    activeTabProgressFlow: StateFlow<Int>? = null,
    showUrlPill: Boolean = true,
    showSidebarToggle: Boolean = false,
    isSidebarOpen: Boolean = false,
    horizontalInsets: WindowInsets = WindowInsets.horizontalSafeChrome,
    hideUrlPillProvider: () -> Boolean = { false },
    onToggleSidebar: () -> Unit = {}
) {
    val activeTab = state.activeTab
    val foxColors = LocalSwiftfoxColors.current
    val isPrivate = activeTab?.isPrivate == true || state.isPrivateView
    val tabCount = state.loadedNavigableTabCount().coerceAtLeast(1)
    val accentTint = if (isPrivate) foxColors.privateAccent else MaterialTheme.colorScheme.primary
    val accentContainer = if (isPrivate) foxColors.privateContainer else MaterialTheme.colorScheme.primaryContainer

    val density = LocalDensity.current
    val horizontalSwipeThresholdPx = with(density) { 48.dp.toPx() }
    val verticalSwipeThresholdPx = with(density) { 40.dp.toPx() }
    val dragAccum = remember { DragAccum() }
    val currentOnSwitchAdjacentTab by rememberUpdatedState(onSwitchAdjacentTab)
    val currentOnOpenTabSwitcher by rememberUpdatedState(onOpenTabSwitcher)

    val swipeModifier = if (state.settings.swipeUrlBarSwitchTabs) {
        Modifier.pointerInput(isTop, horizontalSwipeThresholdPx, verticalSwipeThresholdPx) {
            detectDragGestures(
                onDragStart = {
                    dragAccum.x = 0f
                    dragAccum.y = 0f
                },
                onDragEnd = {
                    if (kotlin.math.abs(dragAccum.x) > horizontalSwipeThresholdPx &&
                        kotlin.math.abs(dragAccum.x) > kotlin.math.abs(dragAccum.y)
                    ) {
                        if (dragAccum.x < 0) currentOnSwitchAdjacentTab(1) else currentOnSwitchAdjacentTab(-1)
                    } else if ((isTop && dragAccum.y > verticalSwipeThresholdPx) ||
                        (!isTop && dragAccum.y < -verticalSwipeThresholdPx)
                    ) {
                        currentOnOpenTabSwitcher()
                    }
                    dragAccum.x = 0f
                    dragAccum.y = 0f
                },
                onDrag = { _, dragAmount ->
                    dragAccum.x += dragAmount.x
                    dragAccum.y += dragAmount.y
                }
            )
        }
    } else {
        Modifier
    }

    val transparentStartTopChrome = isTop && !showUrlPill
    Surface(
        color = if (transparentStartTopChrome) {
            MaterialTheme.colorScheme.background
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        tonalElevation = if (transparentStartTopChrome) 0.dp else 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(horizontalInsets)
                .then(
                    if (isTop) {
                        Modifier
                    } else {
                        Modifier.windowInsetsPadding(WindowInsets.bottomSafeChrome)
                    }
                )
        ) {
            if (!isTop) {
                ToolbarProgressSlot(
                    isLoading = activeTab?.isLoading == true,
                    fallbackProgress = activeTab?.progress ?: 0,
                    activeTabProgressFlow = activeTabProgressFlow,
                    dividerAlignment = Alignment.TopCenter
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showSidebarToggle) {
                    Surface(
                        onClick = onToggleSidebar,
                        shape = CircleShape,
                        color = if (isSidebarOpen) accentContainer else Color.Transparent,
                        border = if (isSidebarOpen) BorderStroke(1.dp, accentTint.copy(alpha = 0.45f)) else null,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ViewSidebar,
                                contentDescription = if (isSidebarOpen) {
                                    "Close Spaces sidebar"
                                } else {
                                    "Open Spaces sidebar"
                                },
                                tint = if (isSidebarOpen) accentTint else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.graphicsLayer { scaleX = -1f }
                            )
                        }
                    }
                }

                if (showInlineNav) {
                    IconButton(
                        onClick = onGoBack,
                        enabled = state.canActiveTabGoBack,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                    IconButton(
                        onClick = onGoForward,
                        enabled = activeTab?.canGoForward == true,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Forward"
                        )
                    }
                }

                // Rounded Omnibox Capsule Pill (hidden on Start Page where the Start Page search bar is primary)
                if (showUrlPill) {
                    val urlPillBounds = remember { BoundsHolder() }
                    Surface(
                        onClick = { onFocusOmnibox(urlPillBounds.currentBoundsInRoot()) },
                        shape = RoundedCornerShape(26.dp),
                        color = if (isPrivate) {
                            foxColors.privateContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = if (isPrivate) {
                                foxColors.privateAccent.copy(alpha = 0.55f)
                            } else {
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                            }
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .onPlaced { coords ->
                                urlPillBounds.coordinates = coords
                            }
                            .graphicsLayer {
                                alpha = if (hideUrlPillProvider()) 0f else 1f
                            }
                            .then(swipeModifier)
                    ) {
                        val showDesktopIndicator = activeTab != null &&
                            !activeTab.isStartPage &&
                            activeTab.resolvedSiteMode == SiteMode.DESKTOP
                        val showStopButton = activeTab != null &&
                            !activeTab.isStartPage &&
                            activeTab.isLoading
                        val showInstallPwaButton = activeTab != null &&
                            !activeTab.isStartPage &&
                            !isPrivate &&
                            !showStopButton &&
                            activeTab.isPwaInstallAvailable
                        val showReaderButton = activeTab != null &&
                            !activeTab.isStartPage &&
                            !showStopButton &&
                            activeTab.isReaderAvailable
                        val canOpenSiteShield = activeTab != null &&
                            !activeTab.isStartPage &&
                            activeTab.displayHost.isNotBlank()
                        val isShieldPaused = !state.settings.adblockEnabled ||
                            state.activeSiteOverride?.adblockDisabled == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = if (canOpenSiteShield) 2.dp else 12.dp,
                                    end = if (showReaderButton || showStopButton || showInstallPwaButton) 4.dp else 12.dp
                                ),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (canOpenSiteShield) {
                                IconButton(
                                    onClick = onOpenSiteShield,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = when {
                                            isPrivate -> Icons.Rounded.Shield
                                            activeTab.isSecureHttps -> Icons.Rounded.Security
                                            else -> Icons.Rounded.LockOpen
                                        },
                                        contentDescription = if (isShieldPaused) {
                                            "Site shield (paused)"
                                        } else {
                                            "Site shield and security"
                                        },
                                        tint = when {
                                            !activeTab.isSecureHttps -> MaterialTheme.colorScheme.error
                                            isShieldPaused -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                            isPrivate -> foxColors.privateAccent
                                            else -> MaterialTheme.colorScheme.primary
                                        },
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                            } else {
                                Icon(
                                    imageVector = if (isPrivate) Icons.Rounded.Shield else Icons.Rounded.Search,
                                    contentDescription = "Search",
                                    tint = if (isPrivate) {
                                        foxColors.privateAccent
                                    } else {
                                        MaterialTheme.colorScheme.primary
                                    },
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                            }

                            Text(
                                text = when {
                                    activeTab == null || activeTab.isStartPage ->
                                        "Enter URL or !bang"
                                    else -> activeTab.displayHost
                                },
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = FontWeight.Normal
                                ),
                                color = if (activeTab != null && !activeTab.isStartPage) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )

                            if (showDesktopIndicator) {
                                Icon(
                                    imageVector = Icons.Rounded.DesktopWindows,
                                    contentDescription = "Desktop view active",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .padding(start = 8.dp)
                                        .size(16.dp)
                                )
                            }

                            if (showInstallPwaButton) {
                                IconButton(
                                    onClick = onInstallWebApp,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.InstallMobile,
                                        contentDescription = "Install web app",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            if (showInstallPwaButton && showReaderButton) {
                                Spacer(Modifier.width(8.dp))
                            }

                            if (showReaderButton) {
                                IconButton(
                                    onClick = onOpenReaderMode,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                                        contentDescription = "Reader mode",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }

                            if (showStopButton) {
                                IconButton(
                                    onClick = onReloadOrStop,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "Stop loading",
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        }
                    }
                } else {
                    Spacer(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .then(swipeModifier)
                    )
                }

                if (showTrailingActions) {
                    // Accent-lit Tab Count pill
                    TabCountBadgeButton(
                        count = tabCount,
                        isPrivate = isPrivate,
                        onClick = onOpenTabSwitcher
                    )

                    // Settings & Quick Actions trigger
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings & Quick Actions",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (isTop) {
                ToolbarProgressSlot(
                    isLoading = activeTab?.isLoading == true,
                    fallbackProgress = activeTab?.progress ?: 0,
                    activeTabProgressFlow = activeTabProgressFlow,
                    dividerAlignment = Alignment.BottomCenter,
                    showIdleDivider = !transparentStartTopChrome
                )
            }
        }
    }
}

@Composable
internal fun ToolbarProgressSlot(
    isLoading: Boolean,
    fallbackProgress: Int,
    activeTabProgressFlow: StateFlow<Int>?,
    dividerAlignment: Alignment,
    modifier: Modifier = Modifier,
    showIdleDivider: Boolean = true
) {
    val reduceMotion = rememberReduceMotion()
    val liveProgress = if (isLoading && activeTabProgressFlow != null) {
        activeTabProgressFlow.collectAsStateWithLifecycle().value
    } else {
        fallbackProgress
    }
    val targetFraction = if (isLoading) (liveProgress / 100f).coerceIn(0.08f, 1f) else 1f
    val animatedFraction = animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else 160),
        label = "page_load_progress"
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp)
    ) {
        if (showIdleDivider) {
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
                modifier = Modifier.align(dividerAlignment)
            )
        }
        AnimatedVisibility(
            visible = isLoading,
            enter = if (reduceMotion) EnterTransition.None else fadeIn(tween(80)),
            exit = if (reduceMotion) ExitTransition.None else fadeOut(tween(200)),
            modifier = Modifier.fillMaxSize()
        ) {
            LinearProgressIndicator(
                progress = { animatedFraction.value },
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                gapSize = 0.dp,
                drawStopIndicator = {},
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SplitBottomActionBar(
    state: BrowserUiState,
    isSidebarOpen: Boolean,
    horizontalInsets: WindowInsets = WindowInsets.horizontalSafeChrome,
    onToggleSidebar: () -> Unit,
    onShareActiveTab: () -> Unit,
    onCreateTab: () -> Unit,
    onCreatePrivateTab: () -> Unit,
    onOpenTabSwitcher: () -> Unit,
    onOpenSettings: () -> Unit
) {
    val activeTab = state.activeTab
    val foxColors = LocalSwiftfoxColors.current
    val isPrivate = activeTab?.isPrivate == true || state.isPrivateView
    val tabCount = state.loadedNavigableTabCount().coerceAtLeast(1)
    val accentTint = if (isPrivate) foxColors.privateAccent else MaterialTheme.colorScheme.primary
    val accentContainer = if (isPrivate) foxColors.privateContainer else MaterialTheme.colorScheme.primaryContainer

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(horizontalInsets)
                .windowInsetsPadding(WindowInsets.bottomSafeChrome)
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 1. Leftmost: Arc/Zen left workspace sidebar toggle
                Surface(
                    onClick = onToggleSidebar,
                    shape = CircleShape,
                    color = if (isSidebarOpen) accentContainer else Color.Transparent,
                    border = if (isSidebarOpen) BorderStroke(1.dp, accentTint.copy(alpha = 0.45f)) else null,
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ViewSidebar,
                            contentDescription = if (isSidebarOpen) {
                                "Close Spaces sidebar"
                            } else {
                                "Open Spaces sidebar"
                            },
                            tint = if (isSidebarOpen) accentTint else MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.graphicsLayer { scaleX = -1f }
                        )
                    }
                }

                // 2. Copy & Share clean URL
                IconButton(
                    onClick = onShareActiveTab,
                    enabled = activeTab != null && !activeTab.isStartPage,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "Copy and share link"
                    )
                }

                // 3. Center: New Tab (+) — tap for Start Page tab, long-press for Private tab
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .combinedClickable(
                            onClick = onCreateTab,
                            onLongClick = onCreatePrivateTab,
                            onClickLabel = "New tab",
                            onLongClickLabel = "New private tab"
                        )
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "New tab",
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(24.dp)
                    )
                }

                // 4. Tab switcher count badge
                TabCountBadgeButton(
                    count = tabCount,
                    isPrivate = isPrivate,
                    onClick = onOpenTabSwitcher
                )

                // 5. Settings (with Quick Actions at top)
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                }
            }
        }
    }
}

@Composable
internal fun ErgonomicSideRail(
    state: BrowserUiState,
    hideSearchButtonProvider: () -> Boolean = { false },
    onFocusOmnibox: (Rect?) -> Unit,
    onGoBack: () -> Unit,
    onGoForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onOpenReaderMode: () -> Unit,
    onInstallWebApp: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTabSwitcher: () -> Unit,
    onCreateTab: () -> Unit
) {
    val activeTab = state.activeTab
    val isPrivate = activeTab?.isPrivate == true || state.isPrivateView
    val tabCount = state.loadedNavigableTabCount().coerceAtLeast(1)
    val searchButtonBounds = remember { BoundsHolder() }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxHeight()
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxHeight()
                .windowInsetsPadding(
                    WindowInsets.safeChrome.only(WindowInsetsSides.End + WindowInsetsSides.Vertical)
                )
        ) {
            val minRailHeight = maxHeight
            Column(
                modifier = Modifier
                    .width(68.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
            ) {
                Column(
                    modifier = Modifier
                        .width(68.dp)
                        .heightIn(min = minRailHeight)
                        .padding(vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Surface(
                            onClick = { onFocusOmnibox(searchButtonBounds.currentBoundsInRoot()) },
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier
                                .size(48.dp)
                                .onPlaced { coords ->
                                    searchButtonBounds.coordinates = coords
                                }
                                .graphicsLayer {
                                    alpha = if (hideSearchButtonProvider()) 0f else 1f
                                }
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = "Search or enter URL",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(
                            onClick = onCreateTab,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = "New tab")
                        }
                        if (activeTab != null && !activeTab.isStartPage && !isPrivate && activeTab.isPwaInstallAvailable) {
                            IconButton(
                                onClick = onInstallWebApp,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.InstallMobile,
                                    contentDescription = "Install web app",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (activeTab != null && !activeTab.isStartPage && activeTab.isReaderAvailable) {
                            IconButton(
                                onClick = onOpenReaderMode,
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                                    contentDescription = "Reader mode",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(
                            onClick = onGoBack,
                            enabled = state.canActiveTabGoBack,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                        }
                        IconButton(
                            onClick = onGoForward,
                            enabled = activeTab?.canGoForward == true,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowForward, contentDescription = "Forward")
                        }
                        IconButton(
                            onClick = onReloadOrStop,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = if (activeTab?.isLoading == true) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                contentDescription = if (activeTab?.isLoading == true) "Stop loading" else "Reload page"
                            )
                        }
                        Surface(
                            onClick = onOpenSettings,
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Settings,
                                    contentDescription = "Settings & Quick Actions",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        TabCountBadgeButton(
                            count = tabCount,
                            isPrivate = isPrivate,
                            onClick = onOpenTabSwitcher
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TabCountBadgeButton(
    count: Int,
    isPrivate: Boolean,
    onClick: () -> Unit
) {
    val foxColors = LocalSwiftfoxColors.current
    val reduceMotion = rememberReduceMotion()
    IconButton(
        onClick = onClick,
        modifier = Modifier.size(48.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (isPrivate) {
                foxColors.privateContainer
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
            border = BorderStroke(
                width = 1.5.dp,
                color = if (isPrivate) foxColors.privateAccent else MaterialTheme.colorScheme.primary
            ),
            modifier = Modifier.defaultMinSize(minWidth = 28.dp, minHeight = 28.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
                AnimatedContent(
                    targetState = count,
                    transitionSpec = {
                        when {
                            reduceMotion ->
                                (EnterTransition.None togetherWith ExitTransition.None) using null
                            targetState > initialState ->
                                (slideInVertically(tween(180, easing = EmphasizedDecelerateEasing)) { it / 2 } +
                                    fadeIn(tween(140)) togetherWith
                                    slideOutVertically(tween(140, easing = EmphasizedAccelerateEasing)) { -it / 2 } +
                                    fadeOut(tween(100))) using null
                            else ->
                                (slideInVertically(tween(180, easing = EmphasizedDecelerateEasing)) { -it / 2 } +
                                    fadeIn(tween(140)) togetherWith
                                    slideOutVertically(tween(140, easing = EmphasizedAccelerateEasing)) { it / 2 } +
                                    fadeOut(tween(100))) using null
                        }
                    },
                    label = "tab_count_roll"
                ) { displayedCount ->
                    Text(
                        text = if (displayedCount > 99) "99+" else displayedCount.toString(),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                        color = if (isPrivate) foxColors.onPrivateContainer else MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }
}

@Composable
internal fun FindInPageBar(
    state: FindInPageState,
    horizontalInsets: WindowInsets = WindowInsets.horizontalSafeChrome,
    onQueryChange: (String) -> Unit,
    onFindNext: (Boolean) -> Unit,
    onClose: () -> Unit
) {
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val textFieldState = rememberTextFieldState(initialText = state.query)
    val latestQuery by rememberUpdatedState(state.query)
    val latestVisible by rememberUpdatedState(state.visible)
    var lastDispatchedQuery by remember { mutableStateOf(state.query) }
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }
            .distinctUntilChanged()
            .collect { typed ->
                if (latestVisible && typed != lastDispatchedQuery) {
                    lastDispatchedQuery = typed
                    onQueryChange(typed)
                }
            }
    }
    LaunchedEffect(state.visible) {
        if (state.visible) {
            val initial = latestQuery
            lastDispatchedQuery = initial
            if (textFieldState.text.toString() != initial) {
                textFieldState.setTextAndPlaceCursorAtEnd(initial)
            }
            focusRequester.requestFocus()
        } else {
            focusManager.clearFocus(force = true)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(horizontalInsets)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            BasicTextField(
                state = textFieldState,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = MaterialTheme.colorScheme.onSurface
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { onFindNext(true) },
                decorator = { inner ->
                    val isEmpty by remember { derivedStateOf { textFieldState.text.isEmpty() } }
                    if (isEmpty) {
                        Text(
                            text = "Find in page",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    inner()
                },
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .focusRequester(focusRequester)
            )

            val hasText by remember { derivedStateOf { textFieldState.text.isNotEmpty() } }
            if (hasText) {
                val displayIdx = if (state.totalMatches == 0) 0 else state.activeMatchOrdinal + 1
                Text(
                    text = "$displayIdx / ${state.totalMatches}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            IconButton(
                onClick = { onFindNext(false) },
                enabled = state.totalMatches > 0,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous match")
            }
            IconButton(
                onClick = { onFindNext(true) },
                enabled = state.totalMatches > 0,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next match")
            }
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close find bar")
            }
        }
    }
}

