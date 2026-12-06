package app.overbay.swiftfox.ui.tabs

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.overbay.swiftfox.data.db.ZenPinnedItemEntity
import app.overbay.swiftfox.data.prefs.SiteMode
import app.overbay.swiftfox.features.icons.CustomIconSpec
import app.overbay.swiftfox.features.omnibox.OmniboxEngine
import app.overbay.swiftfox.ui.browser.BrowserTabUi
import app.overbay.swiftfox.ui.components.SiteIconBadge
import app.overbay.swiftfox.ui.components.SpaceIconGlyph
import app.overbay.swiftfox.ui.icons.automirrored.VolumeUp
import app.overbay.swiftfox.ui.icons.rounded.DesktopWindows
import app.overbay.swiftfox.ui.icons.rounded.DragIndicator
import app.overbay.swiftfox.ui.icons.rounded.ExpandMore
import app.overbay.swiftfox.ui.icons.rounded.Folder
import app.overbay.swiftfox.ui.icons.rounded.FolderOpen
import app.overbay.swiftfox.ui.icons.rounded.PushPin
import app.overbay.swiftfox.ui.icons.rounded.Tab
import app.overbay.swiftfox.ui.theme.rememberReduceMotion

/**
 * Unified morphing synced Zen pinned item row (`48dp` collapsed tile <-> full-width row).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MorphingSidebarZenPinnedRow(
    item: ZenPinnedItemEntity,
    boundTab: BrowserTabUi?,
    isActive: Boolean,
    isReorderMode: Boolean,
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    showFolderSubtitle: Boolean = true,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val isLoaded = boundTab != null
    val containerColor = when {
        isActive -> MaterialTheme.colorScheme.primaryContainer
        isLoaded -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val contentColor = when {
        isActive -> MaterialTheme.colorScheme.onPrimaryContainer
        isLoaded -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f)
    }
    val border = when {
        isReorderMode -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        isActive -> BorderStroke(1.6.dp, MaterialTheme.colorScheme.primary)
        isLoaded -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f))
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.28f))
    }
    val statusLabel = when {
        isActive -> "Active"
        isLoaded -> "Loaded"
        else -> "Unloaded"
    }
    val iconAlpha = if (isLoaded || isActive || isReorderMode) 1f else 0.68f
    val badgeBg = if (isActive) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val badgeTint = if (isActive || isLoaded) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
    val isLocalImageCustomIcon = remember(item.customIcon) {
        CustomIconSpec.parse(item.customIcon) is CustomIconSpec.LocalImage
    }

    MorphingCardRowScaffold(
        expandProgressProvider = expandProgressProvider,
        expandedContentWidthDp = expandedContentWidthDp,
        expandedHeightDp = 48.dp,
        expandedStartPaddingDp = 10.dp,
        expandedEndPaddingDp = 10.dp,
        iconToBodyGapDp = 10.dp,
        hasLeadingExtra = false,
        shape = FolderCardShape,
        containerColor = containerColor,
        border = border,
        cardInteractionModifier = Modifier
            .then(
                if (!isReorderMode) {
                    Modifier.combinedClickable(
                        onClick = onClick,
                        onLongClick = onLongPress
                    )
                } else {
                    Modifier
                }
            )
            .semantics {
                contentDescription = "${item.title}, $statusLabel"
            },
        icon = {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                if (isLocalImageCustomIcon) {
                    SiteIconBadge(
                        url = item.url,
                        fallbackLabel = item.title,
                        customIcon = item.customIcon,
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
                        url = item.url,
                        fallbackLabel = item.title,
                        customIcon = item.customIcon,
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
        collapsedBottomPill = if (isLoaded) {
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
                        text = item.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subtitle = when {
                        boundTab != null && boundTab.displayHost.isNotBlank() -> boundTab.displayHost
                        showFolderSubtitle && !item.folderName.isNullOrBlank() -> item.folderName
                        else -> OmniboxEngine.extractHost(item.url)
                    }
                    if (subtitle.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isActive) {
                                    contentColor.copy(alpha = 0.78f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (isLoaded) 1f else 0.72f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (boundTab?.resolvedSiteMode == SiteMode.DESKTOP) {
                                Icon(
                                    imageVector = Icons.Rounded.DesktopWindows,
                                    contentDescription = "Desktop mode",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                            if (boundTab?.isPlayingMedia == true) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                    contentDescription = "Playing media",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp)
                                )
                            }
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (isLoaded && !isReorderMode) {
                        Box(
                            modifier = Modifier
                                .size(if (isActive) 8.dp else 7.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                    }
                    Icon(
                        imageVector = when {
                            isReorderMode -> Icons.Rounded.DragIndicator
                            item.isPinned -> Icons.Rounded.PushPin
                            else -> Icons.Rounded.Tab
                        },
                        contentDescription = if (isReorderMode) "Drag to reorder" else "Pinned item",
                        tint = when {
                            isReorderMode || isActive -> MaterialTheme.colorScheme.primary
                            isLoaded -> MaterialTheme.colorScheme.primary.copy(alpha = 0.78f)
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                        },
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        },
        modifier = modifier
    )
}

/**
 * Unified morphing collapsible folder row (`48dp` collapsed folder tile <-> full-width folder row).
 * When collapsed, tapping opens the quick-pick sheet; when expanded, tapping expands/collapses children.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MorphingSidebarFolderRow(
    name: String,
    itemCount: Int,
    customIcon: String?,
    isFolderExpanded: Boolean,
    isSyncedZenFolder: Boolean,
    hasActiveChild: Boolean,
    hasLoadedChild: Boolean,
    isReorderMode: Boolean,
    isExpandedTarget: Boolean,
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    onToggleExpand: () -> Unit,
    onOpenQuickPick: () -> Unit,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier
) {
    val reduceMotion = rememberReduceMotion()
    val chevronRotation by animateFloatAsState(
        targetValue = if (isFolderExpanded) 0f else -90f,
        animationSpec = if (reduceMotion) snap() else tween(180),
        label = "folder_chevron_rotation"
    )
    val showCollapsedExpandedState = isFolderExpanded && isExpandedTarget
    val showCollapsedIndicator = !showCollapsedExpandedState && !isReorderMode && (hasActiveChild || hasLoadedChild)
    val containerColor = when {
        hasActiveChild && !showCollapsedExpandedState -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isExpandedTarget) 0.72f else 1f)
        showCollapsedExpandedState || hasLoadedChild -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainerLow
    }
    val border = when {
        isReorderMode -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
        hasActiveChild && !showCollapsedExpandedState -> BorderStroke(
            if (isExpandedTarget) 1.2.dp else 1.8.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = if (isExpandedTarget) 0.7f else 1f)
        )
        hasLoadedChild && !showCollapsedExpandedState -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.42f))
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
    }

    MorphingCardRowScaffold(
        expandProgressProvider = expandProgressProvider,
        expandedContentWidthDp = expandedContentWidthDp,
        expandedHeightDp = 48.dp,
        expandedStartPaddingDp = 10.dp,
        expandedEndPaddingDp = 10.dp,
        iconToBodyGapDp = 8.dp,
        hasLeadingExtra = true,
        leadingExtraWidthDp = 18.dp,
        leadingExtraGapDp = 8.dp,
        shape = FolderCardShape,
        containerColor = containerColor,
        border = border,
        cardInteractionModifier = Modifier
            .then(
                if (!isReorderMode) {
                    Modifier.combinedClickable(
                        onClick = if (isExpandedTarget) onToggleExpand else onOpenQuickPick,
                        onLongClick = onLongPress
                    )
                } else {
                    Modifier
                }
            )
            .semantics {
                val stateWord = if (showCollapsedExpandedState) "Expanded" else "Collapsed"
                contentDescription = "$name folder, $itemCount items, $stateWord"
            },
        leadingExtra = {
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = chevronRotation }
            )
        },
        icon = {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .graphicsLayer {
                            alpha = sidebarRevealAlpha(expandProgressProvider(), startAt = 0.12f)
                        }
                        .clip(InnerBadgeShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                )
                val iconTint = if (isExpandedTarget || hasActiveChild || hasLoadedChild) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
                val iconScaleModifier = Modifier.graphicsLayer {
                    val p = expandProgressProvider().coerceIn(0f, 1f)
                    val s = lerp(1f, 18f / 22f, p)
                    scaleX = s
                    scaleY = s
                }
                if (customIcon != null) {
                    SpaceIconGlyph(
                        iconKey = customIcon,
                        tint = iconTint,
                        size = 22.dp,
                        modifier = iconScaleModifier
                    )
                } else {
                    Icon(
                        imageVector = if (showCollapsedExpandedState) Icons.Rounded.FolderOpen else Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier
                            .size(22.dp)
                            .then(iconScaleModifier)
                    )
                }
            }
        },
        collapsedBottomPill = if (hasLoadedChild) {
            { CollapsedLoadedPill(isActive = hasActiveChild) }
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
                        text = name,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = buildString {
                            append("$itemCount ${if (itemCount == 1) "item" else "items"}")
                            if (isSyncedZenFolder) append(" · Synced")
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (isReorderMode) {
                    Icon(
                        imageVector = Icons.Rounded.DragIndicator,
                        contentDescription = "Drag to reorder",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                } else if (showCollapsedIndicator) {
                    Box(
                        modifier = Modifier
                            .size(if (hasActiveChild) 8.dp else 7.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
        },
        modifier = modifier
    )
}
