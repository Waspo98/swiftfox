package app.overbay.swiftfox.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.ui.browser.BoundsHolder
import app.overbay.swiftfox.ui.browser.BrowserUiState
import app.overbay.swiftfox.ui.icons.automirrored.MenuBook
import app.overbay.swiftfox.ui.icons.rounded.DesktopWindows
import app.overbay.swiftfox.ui.icons.rounded.InstallMobile
import app.overbay.swiftfox.ui.icons.rounded.LockOpen
import app.overbay.swiftfox.ui.icons.rounded.Security
import app.overbay.swiftfox.ui.icons.rounded.Shield
import app.overbay.swiftfox.ui.icons.rounded.TravelExplore
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class SidebarToolbarCallbacks(
    val onFocusOmnibox: (Rect?) -> Unit,
    val onGoBack: () -> Unit,
    val onGoForward: () -> Unit,
    val onReloadOrStop: () -> Unit,
    val onOpenSiteShield: () -> Unit,
    val onOpenReaderMode: () -> Unit,
    val onInstallWebApp: () -> Unit,
    val onOpenSettings: () -> Unit,
    val hideOmniboxProvider: () -> Boolean = { false }
)

/**
 * Zen-inspired single-toolbar section embedded directly inside the docked `SpacesSidebar`.
 *
 * Smoothly morphs with zero allocations between:
 * - Collapsed (`progress = 0f`, `48dp` inner rail): single `[TravelExplore]` button (`48dp` tall)
 *   that opens the focused Omnibox overlay directly.
 * - Expanded (`progress = 1f`, `208–240dp` inner width): full-width omnibox capsule anchored at
 *   row 1 **above** the `[Back] [Forward] [Reload/Stop] [Settings]` page controls row.
 */
@Composable
internal fun MorphingSidebarToolbarSection(
    state: BrowserUiState,
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    callbacks: SidebarToolbarCallbacks,
    modifier: Modifier = Modifier
) {
    val activeTab = state.activeTab
    val isStartPage = activeTab == null || activeTab.isStartPage
    val isPrivate = activeTab?.isPrivate == true || state.isPrivateView
    val foxColors = LocalSwiftfoxColors.current
    val accentTint = if (isPrivate) foxColors.privateAccent else MaterialTheme.colorScheme.primary
    val omniboxBounds = remember { BoundsHolder() }

    val isExpandedInteractive by remember(expandProgressProvider) {
        derivedStateOf { expandProgressProvider() > 0.5f }
    }
    val showExpandedOmniboxContent by remember(expandProgressProvider) {
        derivedStateOf { expandProgressProvider() > 0.22f }
    }
    val showCollapsedOmniboxIcon by remember(expandProgressProvider) {
        derivedStateOf { expandProgressProvider() < 0.72f }
    }

    val canOpenSiteShield = activeTab != null &&
        !activeTab.isStartPage &&
        activeTab.displayHost.isNotBlank()
    val isShieldPaused = !state.settings.adblockEnabled ||
        state.activeSiteOverride?.adblockDisabled == true
    val showDesktopIndicator = activeTab != null &&
        !activeTab.isStartPage &&
        activeTab.resolvedSiteMode == SiteMode.DESKTOP
    val showStopButton = activeTab?.isLoading == true
    val showInstallPwaButton = activeTab != null &&
        !activeTab.isStartPage &&
        !isPrivate &&
        !showStopButton &&
        activeTab.isPwaInstallAvailable
    val showReaderButton = activeTab != null &&
        !activeTab.isStartPage &&
        !showStopButton &&
        activeTab.isReaderAvailable
    val shieldTint = when {
        canOpenSiteShield && !activeTab.isSecureHttps -> MaterialTheme.colorScheme.error
        canOpenSiteShield && isShieldPaused -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
        else -> accentTint
    }
    val shieldIcon = when {
        isPrivate -> Icons.Rounded.Shield
        canOpenSiteShield && !activeTab.isSecureHttps -> Icons.Rounded.LockOpen
        else -> Icons.Rounded.Security
    }

    Layout(
        content = {
            // Row 1: Omnibox capsule / collapsed TravelExplore trigger (anchored at y = 0)
            Box(modifier = Modifier.layoutId("omnibox")) {
                Surface(
                    onClick = { callbacks.onFocusOmnibox(omniboxBounds.currentBoundsInRoot()) },
                    shape = RoundedCornerShape(22.dp),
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
                        .fillMaxSize()
                        .onPlaced { coords ->
                            omniboxBounds.coordinates = coords
                        }
                        .graphicsLayer {
                            alpha = if (callbacks.hideOmniboxProvider()) 0f else 1f
                        }
                ) {
                    val textAlphaProvider = {
                        sidebarRevealAlpha(expandProgressProvider(), startAt = 0.25f)
                    }
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        // Collapsed centered TravelExplore icon (fades out as bar widens)
                        if (showCollapsedOmniboxIcon) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(48.dp)
                                    .graphicsLayer {
                                        alpha = (1f - sidebarRevealAlpha(expandProgressProvider(), startAt = 0.08f))
                                            .coerceIn(0f, 1f)
                                    }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.TravelExplore,
                                    contentDescription = "Search or enter URL",
                                    tint = accentTint,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        // Expanded omnibox row content — omitted when collapsed so child IconButtons never steal taps
                        if (showExpandedOmniboxContent) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = if (canOpenSiteShield) 0.dp else 12.dp,
                                        end = if (showReaderButton || showInstallPwaButton) 2.dp else 12.dp
                                    )
                                    .graphicsLayer {
                                        alpha = textAlphaProvider()
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (canOpenSiteShield && isExpandedInteractive) {
                                    IconButton(
                                        onClick = callbacks.onOpenSiteShield,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = shieldIcon,
                                            contentDescription = if (isShieldPaused) {
                                                "Site shield (paused)"
                                            } else {
                                                "Site shield and security"
                                            },
                                            tint = shieldTint,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else if (canOpenSiteShield) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = shieldIcon,
                                            contentDescription = null,
                                            tint = shieldTint,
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
                                    text = if (isStartPage) "Search or URL" else activeTab.displayHost,
                                    style = MaterialTheme.typography.bodyMedium.copy(
                                        fontWeight = FontWeight.Normal
                                    ),
                                    color = if (isStartPage) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else {
                                        MaterialTheme.colorScheme.onSurface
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
                                            .padding(start = 6.dp)
                                            .size(16.dp)
                                    )
                                }
                                if (showInstallPwaButton && isExpandedInteractive) {
                                    IconButton(
                                        onClick = callbacks.onInstallWebApp,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.InstallMobile,
                                            contentDescription = "Install web app",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                                if (showReaderButton && isExpandedInteractive) {
                                    IconButton(
                                        onClick = callbacks.onOpenReaderMode,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                                            contentDescription = "Reader mode",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Row 2: Page controls (shown only when expanded)
            Box(modifier = Modifier.layoutId("back")) {
                IconButton(
                    onClick = callbacks.onGoBack,
                    enabled = isExpandedInteractive && state.canActiveTabGoBack,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back"
                    )
                }
            }

            Box(modifier = Modifier.layoutId("forward")) {
                IconButton(
                    onClick = callbacks.onGoForward,
                    enabled = isExpandedInteractive && activeTab?.canGoForward == true,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                        contentDescription = "Forward"
                    )
                }
            }

            Box(modifier = Modifier.layoutId("reload")) {
                IconButton(
                    onClick = callbacks.onReloadOrStop,
                    enabled = isExpandedInteractive && !isStartPage,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = if (showStopButton) Icons.Rounded.Close else Icons.Rounded.Refresh,
                        contentDescription = if (showStopButton) "Stop loading" else "Reload page"
                    )
                }
            }

            Box(modifier = Modifier.layoutId("settings")) {
                IconButton(
                    onClick = callbacks.onOpenSettings,
                    enabled = isExpandedInteractive,
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings & Quick Actions",
                        tint = accentTint
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
    ) { measurables, constraints ->
        val p = expandProgressProvider().coerceIn(0f, 1f)
        val btnSizePx = 48.dp.roundToPx()
        val gapPx = 6.dp.roundToPx()
        val rowSlidePx = 8.dp.toPx()
        val widthPx = constraints.maxWidth
        val targetExpandedWidthPx = max(widthPx, expandedContentWidthDp.roundToPx())
        val collapsedWidthPx = min(widthPx, btnSizePx).toFloat()

        val omniboxWidthPx = lerp(collapsedWidthPx, widthPx.toFloat(), p)
            .roundToInt()
            .coerceIn(min(btnSizePx, widthPx), max(btnSizePx, widthPx))
        val exactBtnConstraints = Constraints.fixed(btnSizePx, btnSizePx)

        val omniboxPlaceable = measurables.first { it.layoutId == "omnibox" }
            .measure(Constraints.fixed(omniboxWidthPx, btnSizePx))
        val backPlaceable = measurables.first { it.layoutId == "back" }.measure(exactBtnConstraints)
        val forwardPlaceable = measurables.first { it.layoutId == "forward" }.measure(exactBtnConstraints)
        val reloadPlaceable = measurables.first { it.layoutId == "reload" }.measure(exactBtnConstraints)
        val settingsPlaceable = measurables.first { it.layoutId == "settings" }.measure(exactBtnConstraints)

        val collapsedHeight = btnSizePx.toFloat()
        val expandedHeight = (btnSizePx * 2 + gapPx).toFloat()
        val layoutHeight = lerp(collapsedHeight, expandedHeight, p).roundToInt()

        val rowStepPx = ((targetExpandedWidthPx - btnSizePx) / 3f).coerceAtLeast(0f)
        val rowAlpha = sidebarRevealAlpha(p, startAt = 0.28f)
        val rowY = (btnSizePx + gapPx) - (1f - rowAlpha) * rowSlidePx

        val dir = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
        layout(widthPx, layoutHeight) {
            omniboxPlaceable.placeRelative(0, 0)
            if (rowAlpha > 0.001f) {
                backPlaceable.placeRelativeWithLayer(0, 0) {
                    alpha = rowAlpha
                    translationX = 0f
                    translationY = rowY
                }
                forwardPlaceable.placeRelativeWithLayer(0, 0) {
                    alpha = rowAlpha
                    translationX = dir * rowStepPx
                    translationY = rowY
                }
                reloadPlaceable.placeRelativeWithLayer(0, 0) {
                    alpha = rowAlpha
                    translationX = dir * rowStepPx * 2f
                    translationY = rowY
                }
                settingsPlaceable.placeRelativeWithLayer(0, 0) {
                    alpha = rowAlpha
                    translationX = dir * rowStepPx * 3f
                    translationY = rowY
                }
            }
        }
    }
}
