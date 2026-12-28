package app.overbay.swiftfox.ui.browser

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.ui.icons.automirrored.MenuBook
import app.overbay.swiftfox.ui.icons.automirrored.ViewSidebar
import app.overbay.swiftfox.ui.icons.rounded.DesktopWindows
import app.overbay.swiftfox.ui.icons.rounded.InstallMobile
import app.overbay.swiftfox.ui.icons.rounded.LockOpen
import app.overbay.swiftfox.ui.icons.rounded.Security
import app.overbay.swiftfox.ui.icons.rounded.Shield
import app.overbay.swiftfox.ui.icons.rounded.TravelExplore
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private class FloatingPillDragAccum(
    var x: Float = 0f,
    var y: Float = 0f
)

/**
 * Unfolded floating bottom navigation pill rendered inside `hudOverlay` so
 * `BrowserChromeViewportLayout` keeps `topBarH == 0` and `bottomBarH == 0`.
 * Because the host `WebView` never translates or resizes, sticky headers stay rock-solid.
 *
 * Uses a single 100%-opaque container that physically morphs between the centered floating
 * navigation pill (`max 560dp × 56dp`) and the bottom-right `48×48dp` circular `TravelExplore`
 * button (tap to expand pill, long-press to jump straight into the focused Omnibox).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FloatingBottomPillBar(
    state: BrowserUiState,
    collapseProgressProvider: () -> Float,
    hideUrlPillProvider: () -> Boolean,
    showSidebarToggle: Boolean,
    onToggleSidebar: () -> Unit,
    onFocusOmnibox: (Rect?) -> Unit,
    onExpandFloatingPill: () -> Unit,
    onGoBack: () -> Unit,
    onGoForward: () -> Unit,
    onReloadOrStop: () -> Unit,
    onOpenReaderMode: () -> Unit,
    onInstallWebApp: () -> Unit,
    onOpenSiteShield: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTabSwitcher: () -> Unit,
    onSwitchAdjacentTab: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeTab = state.activeTab
    val isStartPage = activeTab == null || activeTab.isStartPage
    val isPrivate = activeTab?.isPrivate == true || state.isPrivateView
    val foxColors = LocalSwiftfoxColors.current
    val tabCount = state.loadedNavigableTabCount().coerceAtLeast(1)
    val accentTint = if (isPrivate) foxColors.privateAccent else MaterialTheme.colorScheme.primary
    val outerContainer = if (isPrivate) foxColors.privateContainer else MaterialTheme.colorScheme.surfaceContainerLow
    val outerBorderColor = if (isPrivate) {
        foxColors.privateAccent.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    }

    val density = LocalDensity.current
    val horizontalSwipeThresholdPx = with(density) { 48.dp.toPx() }
    val verticalSwipeThresholdPx = with(density) { 40.dp.toPx() }
    val dragAccum = remember { FloatingPillDragAccum() }
    val currentOnSwitchAdjacentTab by rememberUpdatedState(onSwitchAdjacentTab)
    val currentOnOpenTabSwitcher by rememberUpdatedState(onOpenTabSwitcher)

    val fullPillInteractive by remember(collapseProgressProvider) {
        derivedStateOf { collapseProgressProvider() < 0.5f }
    }
    val showExpandedContent by remember(collapseProgressProvider) {
        derivedStateOf { collapseProgressProvider() < 0.55f }
    }
    val showCollapsedContent by remember(collapseProgressProvider) {
        derivedStateOf { collapseProgressProvider() > 0.35f }
    }
    val cornerInteractive by remember(collapseProgressProvider) {
        derivedStateOf { collapseProgressProvider() >= 0.5f }
    }

    val swipeModifier = if (state.settings.swipeUrlBarSwitchTabs && fullPillInteractive) {
        Modifier.pointerInput(horizontalSwipeThresholdPx, verticalSwipeThresholdPx) {
            detectDragGestures(
                onDragStart = {
                    dragAccum.x = 0f
                    dragAccum.y = 0f
                },
                onDragEnd = {
                    if (abs(dragAccum.x) > horizontalSwipeThresholdPx &&
                        abs(dragAccum.x) > abs(dragAccum.y)
                    ) {
                        if (dragAccum.x < 0) currentOnSwitchAdjacentTab(1) else currentOnSwitchAdjacentTab(-1)
                    } else if (dragAccum.y < -verticalSwipeThresholdPx) {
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

    if (isStartPage) {
        Box(
            modifier = modifier,
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                shape = RoundedCornerShape(28.dp),
                color = outerContainer,
                tonalElevation = 3.dp,
                shadowElevation = 4.dp,
                border = BorderStroke(1.dp, outerBorderColor)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (state.canActiveTabGoBack) {
                        IconButton(
                            onClick = onGoBack,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = "Back"
                            )
                        }
                    }
                    if (showSidebarToggle) {
                        Surface(
                            onClick = onToggleSidebar,
                            shape = CircleShape,
                            color = Color.Transparent,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.ViewSidebar,
                                    contentDescription = "Open Spaces sidebar",
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.graphicsLayer { scaleX = -1f }
                                )
                            }
                        }
                    }
                    TabCountBadgeButton(
                        count = tabCount,
                        isPrivate = isPrivate,
                        onClick = onOpenTabSwitcher
                    )
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Settings,
                            contentDescription = "Settings & Quick Actions",
                            tint = accentTint
                        )
                    }
                }
            }
        }
        return
    }

    val canOpenSiteShield = activeTab.displayHost.isNotBlank()
    val isShieldPaused = !state.settings.adblockEnabled ||
        state.activeSiteOverride?.adblockDisabled == true
    val showDesktopIndicator = activeTab.resolvedSiteMode == SiteMode.DESKTOP
    val showStopButton = activeTab.isLoading
    val showInstallPwaButton = !isPrivate && !showStopButton && activeTab.isPwaInstallAvailable
    val showReaderButton = !showStopButton && activeTab.isReaderAvailable
    val morphSurfaceBounds = remember { BoundsHolder() }
    val urlPillBounds = remember { BoundsHolder() }

    BoxWithConstraints(modifier = modifier) {
        val maxContainerWidthPx = with(density) { maxWidth.roundToPx() }
        val maxPillWidthPx = with(density) { 560.dp.roundToPx() }
        val collapsedSizePx = with(density) { 48.dp.roundToPx() }
        val expandedWPx = min(maxContainerWidthPx, maxPillWidthPx).coerceAtLeast(collapsedSizePx)
        val expandedHPx = with(density) { 56.dp.roundToPx() }
        val showBackButton = maxWidth >= 400.dp
        val showForwardButton = maxWidth >= 480.dp
        val showPwaInPill = showInstallPwaButton && maxWidth >= 380.dp

        Layout(
            content = {
                Surface(
                    shape = RoundedCornerShape(28.dp),
                    color = outerContainer,
                    tonalElevation = 3.dp,
                    shadowElevation = 4.dp,
                    border = BorderStroke(1.dp, outerBorderColor),
                    modifier = Modifier
                        .layoutId("morphSurface")
                        .onPlaced { coords ->
                            morphSurfaceBounds.coordinates = coords
                        }
                        .graphicsLayer {
                            val hideForMorph = hideUrlPillProvider() &&
                                collapseProgressProvider() >= 0.5f
                            alpha = if (hideForMorph) 0f else 1f
                        }
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Layer 1 (inside morphing surface): Fixed-width expanded toolbar row so it never squishes
                        if (showExpandedContent) {
                            Layout(
                                content = {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .padding(horizontal = 6.dp, vertical = 4.dp)
                                            .graphicsLayer {
                                                val p = collapseProgressProvider().coerceIn(0f, 1f)
                                                val expandFade = (1f - (p / 0.45f)).coerceIn(0f, 1f)
                                                alpha = expandFade
                                                val s = lerp(0.92f, 1f, expandFade)
                                                scaleX = s
                                                scaleY = s
                                            },
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        if (showSidebarToggle) {
                                            IconButton(
                                                onClick = onToggleSidebar,
                                                enabled = fullPillInteractive,
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.ViewSidebar,
                                                    contentDescription = "Open Spaces sidebar",
                                                    tint = MaterialTheme.colorScheme.onSurface,
                                                    modifier = Modifier.graphicsLayer { scaleX = -1f }
                                                )
                                            }
                                        }
                                        if (showBackButton) {
                                            IconButton(
                                                onClick = onGoBack,
                                                enabled = fullPillInteractive && state.canActiveTabGoBack,
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                                    contentDescription = "Back"
                                                )
                                            }
                                        }
                                        if (showForwardButton) {
                                            IconButton(
                                                onClick = onGoForward,
                                                enabled = fullPillInteractive && activeTab.canGoForward,
                                                modifier = Modifier.size(48.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                                    contentDescription = "Forward"
                                                )
                                            }
                                        }

                                        // Inner omnibox capsule (100% opaque)
                                        Surface(
                                            onClick = {
                                                if (fullPillInteractive) {
                                                    onFocusOmnibox(urlPillBounds.currentBoundsInRoot())
                                                }
                                            },
                                            enabled = fullPillInteractive,
                                            shape = RoundedCornerShape(22.dp),
                                            color = if (isPrivate) {
                                                MaterialTheme.colorScheme.surfaceContainerLow
                                            } else {
                                                MaterialTheme.colorScheme.surfaceContainerHigh
                                            },
                                            border = BorderStroke(
                                                width = 1.dp,
                                                color = if (isPrivate) {
                                                    foxColors.privateAccent.copy(alpha = 0.45f)
                                                } else {
                                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                                                }
                                            ),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 48.dp)
                                                .onPlaced { coords ->
                                                    urlPillBounds.coordinates = coords
                                                }
                                                .graphicsLayer {
                                                    val hideForMorph = hideUrlPillProvider() &&
                                                        collapseProgressProvider() < 0.5f
                                                    alpha = if (hideForMorph) 0f else 1f
                                                }
                                                .then(swipeModifier)
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(
                                                        start = if (canOpenSiteShield) 0.dp else 12.dp,
                                                        end = 2.dp
                                                    ),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (canOpenSiteShield) {
                                                    IconButton(
                                                        onClick = onOpenSiteShield,
                                                        enabled = fullPillInteractive,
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
                                                                isShieldPaused ->
                                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                                                isPrivate -> foxColors.privateAccent
                                                                else -> MaterialTheme.colorScheme.primary
                                                            },
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                    }
                                                } else {
                                                    Icon(
                                                        imageVector = if (isPrivate) Icons.Rounded.Shield else Icons.Rounded.Search,
                                                        contentDescription = "Search",
                                                        tint = accentTint,
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                    Spacer(Modifier.width(8.dp))
                                                }

                                                Text(
                                                    text = activeTab.displayHost,
                                                    style = MaterialTheme.typography.bodyMedium.copy(
                                                        fontWeight = FontWeight.Normal
                                                    ),
                                                    color = MaterialTheme.colorScheme.onSurface,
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
                                                            .padding(start = 6.dp)
                                                            .size(16.dp)
                                                    )
                                                }

                                                if (showPwaInPill) {
                                                    IconButton(
                                                        onClick = onInstallWebApp,
                                                        enabled = fullPillInteractive,
                                                        modifier = Modifier.size(48.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Rounded.InstallMobile,
                                                            contentDescription = "Install web app",
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.size(19.dp)
                                                        )
                                                    }
                                                }

                                                if (showReaderButton) {
                                                    IconButton(
                                                        onClick = onOpenReaderMode,
                                                        enabled = fullPillInteractive,
                                                        modifier = Modifier.size(48.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                                                            contentDescription = "Reader mode",
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.size(19.dp)
                                                        )
                                                    }
                                                }

                                                IconButton(
                                                    onClick = onReloadOrStop,
                                                    enabled = fullPillInteractive,
                                                    modifier = Modifier.size(48.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = if (showStopButton) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                                        contentDescription = if (showStopButton) "Stop loading" else "Reload page",
                                                        modifier = Modifier.size(19.dp)
                                                    )
                                                }
                                            }
                                        }

                                        TabCountBadgeButton(
                                            count = tabCount,
                                            isPrivate = isPrivate,
                                            onClick = { if (fullPillInteractive) onOpenTabSwitcher() }
                                        )
                                        IconButton(
                                            onClick = onOpenSettings,
                                            enabled = fullPillInteractive,
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Settings,
                                                contentDescription = "Settings & Quick Actions",
                                                tint = accentTint
                                            )
                                        }
                                    }
                                }
                            ) { measurables, constraints ->
                                val placeable = measurables.first().measure(
                                    Constraints.fixed(expandedWPx, expandedHPx)
                                )
                                layout(constraints.maxWidth, constraints.maxHeight) {
                                    val x = (constraints.maxWidth - placeable.width) / 2
                                    val y = (constraints.maxHeight - placeable.height) / 2
                                    placeable.placeRelative(x, y)
                                }
                            }
                        }

                        // Layer 2 (inside morphing surface): Collapsed TravelExplore button content
                        if (showCollapsedContent) {
                            val iconClickModifier = if (cornerInteractive) {
                                Modifier.combinedClickable(
                                    role = Role.Button,
                                    onClickLabel = "Show navigation bar",
                                    onLongClickLabel = "Search or enter URL",
                                    onClick = onExpandFloatingPill,
                                    onLongClick = {
                                        onFocusOmnibox(morphSurfaceBounds.currentBoundsInRoot())
                                    }
                                )
                            } else {
                                Modifier
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape)
                                    .then(iconClickModifier)
                                    .graphicsLayer {
                                        val p = collapseProgressProvider().coerceIn(0f, 1f)
                                        val iconP = ((p - 0.35f) / 0.65f).coerceIn(0f, 1f)
                                        alpha = iconP
                                        val s = lerp(0.65f, 1f, iconP)
                                        scaleX = s
                                        scaleY = s
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.TravelExplore,
                                    contentDescription = "Show navigation bar",
                                    tint = accentTint,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) { measurables, constraints ->
            val p = collapseProgressProvider().coerceIn(0f, 1f)
            val safeExpandedW = min(constraints.maxWidth, maxPillWidthPx).coerceAtLeast(collapsedSizePx)
            val currentW = lerp(safeExpandedW.toFloat(), collapsedSizePx.toFloat(), p)
                .roundToInt()
                .coerceAtLeast(collapsedSizePx)
            val currentH = lerp(expandedHPx.toFloat(), collapsedSizePx.toFloat(), p)
                .roundToInt()
                .coerceAtLeast(collapsedSizePx)
            val expandedX = ((constraints.maxWidth - safeExpandedW) / 2f).coerceAtLeast(0f)
            val collapsedX = (constraints.maxWidth - collapsedSizePx).toFloat().coerceAtLeast(0f)
            val currentX = lerp(expandedX, collapsedX, p).roundToInt()
            val currentY = lerp(0f, (expandedHPx - collapsedSizePx).toFloat(), p).roundToInt()

            val placeable = measurables.first { it.layoutId == "morphSurface" }
                .measure(Constraints.fixed(currentW, currentH))
            layout(constraints.maxWidth, expandedHPx) {
                placeable.placeRelative(currentX, currentY)
            }
        }
    }
}
