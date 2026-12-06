package app.overbay.swiftfox.ui.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.features.icons.CustomIconSpec
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.components.SiteIconBadge
import app.overbay.swiftfox.ui.icons.automirrored.VolumeUp
import app.overbay.swiftfox.ui.icons.rounded.DesktopWindows
import app.overbay.swiftfox.ui.icons.rounded.DragIndicator
import app.overbay.swiftfox.ui.icons.rounded.PushPin
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxBrandAppearance
import app.overbay.swiftfox.ui.theme.LocalSwiftfoxColors
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblem
import app.overbay.swiftfox.ui.theme.SwiftfoxEmblemVariant
import kotlin.math.max
import kotlin.math.roundToInt

internal val TabCardShape = RoundedCornerShape(15.dp)
internal val FolderCardShape = RoundedCornerShape(14.dp)
internal val InnerBadgeShape = RoundedCornerShape(8.dp)
internal val FullBleedIconShape = RoundedCornerShape(14.dp)

/**
 * Shared morphing card layout for sidebar rows (open tabs, pinned tabs, synced Zen pins, folders).
 *
 * Smoothly stretches a single `48dp × 48dp` collapsed rail tile into a full-width expanded row
 * driven by [expandProgressProvider] (`0f` collapsed -> `1f` expanded), keeping the icon continuously
 * mounted without fading or recomposing per frame while the expanded body reveals horizontally.
 */
@Composable
internal fun MorphingCardRowScaffold(
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    expandedHeightDp: Dp,
    expandedStartPaddingDp: Dp,
    expandedEndPaddingDp: Dp,
    iconToBodyGapDp: Dp,
    hasLeadingExtra: Boolean,
    leadingExtraWidthDp: Dp = 0.dp,
    leadingExtraGapDp: Dp = 0.dp,
    bottomSpacingCollapsedDp: Dp = 6.dp,
    bottomSpacingExpandedDp: Dp = 6.dp,
    shape: Shape,
    containerColor: Color,
    border: BorderStroke?,
    cardInteractionModifier: Modifier,
    leadingExtra: (@Composable () -> Unit)? = null,
    icon: @Composable () -> Unit,
    collapsedBottomPill: (@Composable () -> Unit)? = null,
    expandedBody: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    Layout(
        content = {
            Surface(
                shape = shape,
                color = containerColor,
                border = border
            ) {
                Layout(
                    content = {
                        if (hasLeadingExtra && leadingExtra != null) {
                            Box(
                                modifier = Modifier.layoutId("leading_extra"),
                                contentAlignment = Alignment.Center
                            ) {
                                leadingExtra()
                            }
                        }
                        Box(
                            modifier = Modifier.layoutId("icon"),
                            contentAlignment = Alignment.Center
                        ) {
                            icon()
                        }
                        if (collapsedBottomPill != null) {
                            Box(
                                modifier = Modifier.layoutId("collapsed_pill"),
                                contentAlignment = Alignment.Center
                            ) {
                                collapsedBottomPill()
                            }
                        }
                        Box(
                            modifier = Modifier.layoutId("expanded_body"),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            expandedBody()
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .then(cardInteractionModifier)
                ) { innerMeasurables, innerConstraints ->
                    val p = expandProgressProvider().coerceIn(0f, 1f)
                    val cardW = innerConstraints.maxWidth
                    val cardH = innerConstraints.maxHeight
                    val startPadPx = expandedStartPaddingDp.toPx()
                    val endPadPx = expandedEndPaddingDp.toPx()
                    val iconGapPx = iconToBodyGapDp.toPx()
                    val extraWidthPx = if (hasLeadingExtra) leadingExtraWidthDp.toPx() else 0f
                    val extraGapPx = if (hasLeadingExtra) leadingExtraGapDp.toPx() else 0f
                    val expandedBadgeSizePx = 28.dp.toPx()

                    val extraMeasurable = innerMeasurables.firstOrNull { it.layoutId == "leading_extra" }
                    val iconMeasurable = innerMeasurables.first { it.layoutId == "icon" }
                    val pillMeasurable = innerMeasurables.firstOrNull { it.layoutId == "collapsed_pill" }
                    val bodyMeasurable = innerMeasurables.first { it.layoutId == "expanded_body" }

                    val loose = Constraints()
                    val extraPlaceable = extraMeasurable?.measure(loose)
                    val iconPlaceable = iconMeasurable.measure(Constraints.fixed(48.dp.roundToPx(), 48.dp.roundToPx()))
                    val pillPlaceable = pillMeasurable?.measure(loose)

                    // Measure expanded body at final expanded width so text never wraps/jitters mid-morph
                    val targetExpandedCardW = max(cardW, expandedContentWidthDp.roundToPx())
                    val bodyExpandedStartX = startPadPx + extraWidthPx + extraGapPx + expandedBadgeSizePx + iconGapPx
                    val bodyTargetWidthPx = (targetExpandedCardW - bodyExpandedStartX - endPadPx)
                        .roundToInt()
                        .coerceAtLeast(0)
                    val bodyPlaceable = bodyMeasurable.measure(
                        Constraints(
                            minWidth = bodyTargetWidthPx,
                            maxWidth = bodyTargetWidthPx,
                            minHeight = 0,
                            maxHeight = max(cardH, expandedHeightDp.roundToPx())
                        )
                    )

                    // Icon box is 48dp fixed (its visual contents scale cleanly inside via graphicsLayer)
                    // Center of the 48dp icon box moves smoothly from center of 48dp collapsed card
                    // to center of the 28dp expanded badge at (startPad + extra + 14dp).
                    val collapsedIconCenterX = 24.dp.toPx()
                    val expandedIconCenterX = startPadPx + extraWidthPx + extraGapPx + expandedBadgeSizePx / 2f
                    val iconCenterX = lerp(collapsedIconCenterX, expandedIconCenterX, p)
                    val iconX = iconCenterX - iconPlaceable.width / 2f
                    val iconY = (cardH - iconPlaceable.height) / 2f

                    val bodyAlpha = sidebarRevealAlpha(p, startAt = 0.24f)
                    val bodySlidePx = (1f - p) * (-10.dp.toPx())
                    val bodyX = bodyExpandedStartX.roundToInt()
                    val bodyY = ((cardH - bodyPlaceable.height) / 2f).roundToInt()

                    val collapsedPillAlpha = (1f - p / 0.35f).coerceIn(0f, 1f)

                    val dir = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
                    layout(cardW, cardH) {
                        if (extraPlaceable != null && bodyAlpha > 0.001f) {
                            val extraX = startPadPx.roundToInt()
                            val extraY = ((cardH - extraPlaceable.height) / 2f).roundToInt()
                            extraPlaceable.placeRelativeWithLayer(extraX, extraY) {
                                alpha = bodyAlpha
                                val s = lerp(0.65f, 1f, p)
                                scaleX = s
                                scaleY = s
                            }
                        }

                        iconPlaceable.placeRelativeWithLayer(0, 0) {
                            translationX = dir * iconX
                            translationY = iconY
                        }

                        if (pillPlaceable != null && collapsedPillAlpha > 0.001f) {
                            val pillX = ((48.dp.toPx() - pillPlaceable.width) / 2f).roundToInt()
                            val pillY = (cardH - pillPlaceable.height - 3.5.dp.toPx()).roundToInt()
                            pillPlaceable.placeRelativeWithLayer(pillX, pillY) {
                                alpha = collapsedPillAlpha
                                scaleX = collapsedPillAlpha
                            }
                        }

                        if (bodyAlpha > 0.001f) {
                            bodyPlaceable.placeRelativeWithLayer(bodyX, bodyY) {
                                alpha = bodyAlpha
                                translationX = dir * bodySlidePx
                            }
                        }
                    }
                }
            }
        },
        modifier = modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val p = expandProgressProvider().coerceIn(0f, 1f)
        val availWidthPx = constraints.maxWidth
        val collapsedTilePx = 48.dp.roundToPx()
        val cardWidthPx = lerp(collapsedTilePx.toFloat(), availWidthPx.toFloat(), p)
            .roundToInt()
            .coerceIn(1, availWidthPx.coerceAtLeast(1))
        val cardHeightPx = lerp(collapsedTilePx.toFloat(), expandedHeightDp.toPx(), p).roundToInt()
        val bottomSpacingPx = lerp(bottomSpacingCollapsedDp.toPx(), bottomSpacingExpandedDp.toPx(), p).roundToInt()

        val cardPlaceable = measurables[0].measure(Constraints.fixed(cardWidthPx, cardHeightPx))

        layout(availWidthPx, cardHeightPx + bottomSpacingPx) {
            cardPlaceable.placeRelative(0, 0)
        }
    }
}

@Composable
internal fun CollapsedLoadedPill(isActive: Boolean) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.primary,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)),
        modifier = Modifier
            .width(if (isActive) 20.dp else 12.dp)
            .height(3.5.dp)
    ) {}
}

/**
 * Unified morphing tab row for Open Tabs, Private Tabs, Standalone Pinned Tabs, and Folder Child Tabs.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MorphingSidebarTabRow(
    tab: BrowserTabUi,
    isActive: Boolean,
    isPinnedStyle: Boolean,
    isLoaded: Boolean = true,
    isReorderMode: Boolean,
    isExpandedTarget: Boolean,
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    onSelect: () -> Unit,
    onLongPress: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val foxColors = LocalSwiftfoxColors.current
    val brandAppearance = LocalSwiftfoxBrandAppearance.current
    val isPrivate = tab.isPrivate
    val containerColor = when {
        isActive && isPrivate -> foxColors.privateContainer
        isActive -> MaterialTheme.colorScheme.primaryContainer
        isPinnedStyle && !isLoaded -> MaterialTheme.colorScheme.surfaceContainerLow
        isPinnedStyle -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val contentColor = when {
        isActive && isPrivate -> foxColors.onPrivateContainer
        isActive -> MaterialTheme.colorScheme.onPrimaryContainer
        isPinnedStyle && !isLoaded -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    val border = when {
        isReorderMode -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        isActive && isPrivate -> BorderStroke(1.2.dp, foxColors.privateAccent.copy(alpha = 0.75f))
        isActive -> BorderStroke(1.6.dp, MaterialTheme.colorScheme.primary)
        isPinnedStyle && isLoaded -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        isPinnedStyle -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f))
        else -> null
    }
    val badgeBg = when {
        isPrivate -> foxColors.privateContainer
        isActive -> MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val badgeTint = if (isPrivate) foxColors.privateAccent else MaterialTheme.colorScheme.primary
    val iconAlpha = if (isLoaded || isActive || isReorderMode || !isPinnedStyle) 1f else 0.68f
    val effectiveCustomIcon = if (isPrivate) null else tab.customIcon
    val isLocalImageCustomIcon = remember(effectiveCustomIcon) {
        CustomIconSpec.parse(effectiveCustomIcon) is CustomIconSpec.LocalImage
    }

    val fontScale = LocalDensity.current.fontScale
    val expandedTabRowHeightDp = if (fontScale > 1.2f) {
        (48f * (fontScale / 1.2f)).dp.coerceAtMost(64.dp)
    } else {
        48.dp
    }

    MorphingCardRowScaffold(
        expandProgressProvider = expandProgressProvider,
        expandedContentWidthDp = expandedContentWidthDp,
        expandedHeightDp = expandedTabRowHeightDp,
        expandedStartPaddingDp = 10.dp,
        expandedEndPaddingDp = if (isPinnedStyle || isReorderMode) 12.dp else 2.dp,
        iconToBodyGapDp = 8.dp,
        hasLeadingExtra = false,
        shape = TabCardShape,
        containerColor = containerColor,
        border = border,
        cardInteractionModifier = Modifier
            .then(
                if (!isReorderMode) {
                    Modifier.combinedClickable(
                        onClick = onSelect,
                        onLongClick = onLongPress
                    )
                } else {
                    Modifier
                }
            )
            .semantics {
                contentDescription = "Switch to ${tab.displayTitle} (${tab.displayHost.ifBlank { "Start Page" }})"
            },
        icon = {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                if (tab.isStartPage && effectiveCustomIcon == null) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .graphicsLayer {
                                alpha = sidebarRevealAlpha(expandProgressProvider(), startAt = 0.12f) * iconAlpha
                            }
                            .clip(InnerBadgeShape)
                            .background(badgeBg)
                    )
                    SwiftfoxEmblem(
                        size = 22.dp,
                        variant = if (isPrivate) {
                            SwiftfoxEmblemVariant.PURPLE
                        } else {
                            brandAppearance.effectiveEmblemVariant
                        },
                        isLightBackground = !isPrivate && brandAppearance.isLightChrome,
                        modifier = Modifier.graphicsLayer {
                            val p = expandProgressProvider().coerceIn(0f, 1f)
                            val s = lerp(1f, 16f / 22f, p)
                            scaleX = s
                            scaleY = s
                            alpha = iconAlpha
                        }
                    )
                } else if (isLocalImageCustomIcon) {
                    // Full-bleed 48dp custom image when collapsed -> cleanly scales down to 28dp rounded-8dp badge
                    SiteIconBadge(
                        url = tab.url,
                        fallbackLabel = tab.displayHost.ifBlank { tab.displayTitle },
                        customIcon = effectiveCustomIcon,
                        privateTabId = if (isPrivate) tab.id else null,
                        size = 48.dp,
                        iconSize = 24.dp,
                        shape = FullBleedIconShape,
                        tint = badgeTint,
                        fillImageToContainer = true,
                        modifier = Modifier.graphicsLayer {
                            val p = expandProgressProvider().coerceIn(0f, 1f)
                            val s = lerp(1f, 28f / 48f, p)
                            scaleX = s
                            scaleY = s
                            alpha = iconAlpha
                        }
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .graphicsLayer {
                                alpha = sidebarRevealAlpha(expandProgressProvider(), startAt = 0.12f) * iconAlpha
                            }
                            .clip(InnerBadgeShape)
                            .background(badgeBg)
                    )
                    SiteIconBadge(
                        url = tab.url,
                        fallbackLabel = tab.displayHost.ifBlank { tab.displayTitle },
                        customIcon = effectiveCustomIcon,
                        privateTabId = if (isPrivate) tab.id else null,
                        size = 26.dp,
                        iconSize = 24.dp,
                        shape = InnerBadgeShape,
                        containerColor = Color.Transparent,
                        tint = badgeTint,
                        fillImageToContainer = false,
                        modifier = Modifier.graphicsLayer {
                            val p = expandProgressProvider().coerceIn(0f, 1f)
                            val s = lerp(1f, 18f / 24f, p)
                            scaleX = s
                            scaleY = s
                            alpha = iconAlpha
                        }
                    )
                }
            }
        },
        collapsedBottomPill = if (isPinnedStyle && !isPrivate && isLoaded) {
            { CollapsedLoadedPill(isActive = isActive) }
        } else {
            null
        },
        expandedBody = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = tab.displayTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = tab.displayHost.ifBlank { "Start Page" },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isActive) {
                                contentColor.copy(alpha = 0.78f)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                    alpha = if (isLoaded || !isPinnedStyle) 1f else 0.72f
                                )
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (isLoaded && tab.resolvedSiteMode == SiteMode.DESKTOP) {
                            Icon(
                                imageVector = Icons.Rounded.DesktopWindows,
                                contentDescription = "Desktop mode",
                                tint = badgeTint,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                        if (isLoaded && tab.isPlayingMedia) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = "Playing media",
                                tint = badgeTint,
                                modifier = Modifier.size(12.dp)
                            )
                        }
                    }
                }
                when {
                    isReorderMode -> {
                        Icon(
                            imageVector = Icons.Rounded.DragIndicator,
                            contentDescription = "Drag to reorder",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    isPinnedStyle -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (isLoaded) {
                                Box(
                                    modifier = Modifier
                                        .size(if (isActive) 8.dp else 7.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primary)
                                )
                            }
                            Icon(
                                imageVector = Icons.Rounded.PushPin,
                                contentDescription = if (isLoaded) "Loaded pinned tab" else "Unloaded pinned tab",
                                tint = when {
                                    isActive -> badgeTint
                                    isLoaded -> badgeTint.copy(alpha = 0.78f)
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                },
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    else -> {
                        IconButton(
                            onClick = onClose,
                            enabled = isExpandedTarget,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Close ${tab.displayTitle}",
                                tint = contentColor,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        },
        modifier = modifier
    )
}
