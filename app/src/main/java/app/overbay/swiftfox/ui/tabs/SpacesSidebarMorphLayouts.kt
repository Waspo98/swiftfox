package app.overbay.swiftfox.ui.tabs

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import app.overbay.swiftfox.ui.browser.EmphasizedDecelerateEasing
import app.overbay.swiftfox.ui.components.horizontalFadingEdges
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal const val SIDEBAR_MORPH_DURATION_MS = 260

internal fun sidebarRevealAlpha(progress: Float, startAt: Float = 0.28f): Float {
    if (progress <= startAt) return 0f
    if (progress >= 0.98f) return 1f
    return ((progress - startAt) / (0.98f - startAt)).coerceIn(0f, 1f)
}

/**
 * Unified sidebar header that morphs smoothly between:
 * - Collapsed (`progress = 0f`): emblem centered above the 48dp expand toggle button.
 * - Expanded (`progress = 1f`): single horizontal row `[emblem] [space title] [toggle/close button]`.
 */
@Composable
internal fun MorphingSidebarHeader(
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    emblem: @Composable () -> Unit,
    title: @Composable () -> Unit,
    actionButton: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    Layout(
        content = {
            Box(Modifier.layoutId("emblem")) { emblem() }
            Box(Modifier.layoutId("title")) { title() }
            Box(Modifier.layoutId("action")) { actionButton() }
        },
        modifier = modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val p = expandProgressProvider().coerceIn(0f, 1f)
        val gapVerticalPx = 8.dp.roundToPx()
        val gapHorizontalPx = 10.dp.roundToPx()
        val widthPx = constraints.maxWidth
        val targetExpandedWidthPx = max(widthPx, expandedContentWidthDp.roundToPx())

        val emblemMeasurable = measurables.first { it.layoutId == "emblem" }
        val titleMeasurable = measurables.first { it.layoutId == "title" }
        val actionMeasurable = measurables.first { it.layoutId == "action" }

        val looseConstraints = constraints.copy(minWidth = 0, minHeight = 0)
        val emblemPlaceable = emblemMeasurable.measure(looseConstraints)
        val actionPlaceable = actionMeasurable.measure(looseConstraints)

        val titleMaxWidthPx = (
            targetExpandedWidthPx - emblemPlaceable.width - actionPlaceable.width - gapHorizontalPx * 2
            ).coerceAtLeast(0)
        val titlePlaceable = titleMeasurable.measure(
            Constraints(minWidth = 0, maxWidth = titleMaxWidthPx, minHeight = 0, maxHeight = actionPlaceable.height.coerceAtLeast(48.dp.roundToPx()))
        )

        val collapsedHeight = emblemPlaceable.height + gapVerticalPx + actionPlaceable.height
        val expandedHeight = max(emblemPlaceable.height, actionPlaceable.height)
        val layoutHeight = lerp(collapsedHeight.toFloat(), expandedHeight.toFloat(), p).roundToInt()

        val collapsedBaseWidthPx = min(widthPx, 56.dp.roundToPx())
        val collapsedEmblemX = ((collapsedBaseWidthPx - emblemPlaceable.width) / 2f).coerceAtLeast(0f)
        val expandedEmblemX = 0f
        val collapsedEmblemY = 0f
        val expandedEmblemY = ((expandedHeight - emblemPlaceable.height) / 2f).coerceAtLeast(0f)

        val collapsedActionX = ((collapsedBaseWidthPx - actionPlaceable.width) / 2f).coerceAtLeast(0f)
        val expandedActionX = (widthPx - actionPlaceable.width).toFloat().coerceAtLeast(0f)
        val collapsedActionY = (emblemPlaceable.height + gapVerticalPx).toFloat()
        val expandedActionY = ((expandedHeight - actionPlaceable.height) / 2f).coerceAtLeast(0f)

        val titleX = emblemPlaceable.width + gapHorizontalPx
        val titleY = ((layoutHeight - titlePlaceable.height) / 2f).roundToInt().coerceAtLeast(0)
        val titleAlpha = sidebarRevealAlpha(p, startAt = 0.34f)
        val titleSlidePx = (1f - p) * (-8.dp.toPx())

        layout(widthPx, layoutHeight) {
            emblemPlaceable.placeRelative(
                x = lerp(collapsedEmblemX, expandedEmblemX, p).roundToInt(),
                y = lerp(collapsedEmblemY, expandedEmblemY, p).roundToInt()
            )
            if (titleAlpha > 0.001f) {
                titlePlaceable.placeRelativeWithLayer(
                    x = titleX,
                    y = titleY
                ) {
                    alpha = titleAlpha
                    translationX = titleSlidePx
                }
            }
            actionPlaceable.placeRelative(
                x = lerp(collapsedActionX, expandedActionX, p).roundToInt(),
                y = lerp(collapsedActionY, expandedActionY, p).roundToInt()
            )
        }
    }
}

/**
 * Reflows Essentials tiles smoothly along (x, y) between:
 * - Collapsed (`progress = 0f`): 1-column centered vertical stack of 48dp square tiles.
 * - Expanded (`progress = 1f`): 4-column equal-width grid of 48dp tiles.
 */
@Composable
internal fun MorphingEssentialsGrid(
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    draggingIndex: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val placeablesBuffer = remember { ArrayList<Placeable>(8) }
    Layout(
        content = content,
        modifier = modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val count = measurables.size
        if (count == 0) {
            return@Layout layout(constraints.maxWidth, 0) {}
        }

        val p = expandProgressProvider().coerceIn(0f, 1f)
        val tileHeightPx = 48.dp.roundToPx()
        val collapsedTileWidthPx = 48.dp.roundToPx()
        val gapPx = 8.dp.roundToPx()
        val widthPx = constraints.maxWidth
        val expandedWidthPx = max(widthPx, expandedContentWidthDp.roundToPx())
        val expandedColWidthPx = ((expandedWidthPx - gapPx * 3) / 4f).coerceAtLeast(collapsedTileWidthPx.toFloat())
        val tileWidthPx = lerp(collapsedTileWidthPx.toFloat(), expandedColWidthPx, p)
            .roundToInt()
            .coerceAtLeast(1)

        val tileConstraints = Constraints.fixed(tileWidthPx, tileHeightPx)
        placeablesBuffer.clear()
        placeablesBuffer.ensureCapacity(count)
        for (i in 0 until count) {
            placeablesBuffer.add(measurables[i].measure(tileConstraints))
        }

        val collapsedBaseWidthPx = min(widthPx, 56.dp.roundToPx())
        val collapsedX = ((collapsedBaseWidthPx - collapsedTileWidthPx) / 2f).coerceAtLeast(0f)
        val collapsedTotalHeight = count * tileHeightPx + (count - 1) * gapPx

        val rows = (count + 3) / 4
        val expandedTotalHeight = rows * tileHeightPx + (rows - 1) * gapPx
        val layoutHeight = lerp(collapsedTotalHeight.toFloat(), expandedTotalHeight.toFloat(), p).roundToInt()

        layout(widthPx, layoutHeight) {
            for (index in 0 until placeablesBuffer.size) {
                val placeable = placeablesBuffer[index]
                val collapsedY = index * (tileHeightPx + gapPx).toFloat()
                val col = index % 4
                val row = index / 4
                val expandedX = col * (expandedColWidthPx + gapPx)
                val expandedY = row * (tileHeightPx + gapPx).toFloat()

                val x = lerp(collapsedX, expandedX, p).roundToInt()
                val y = lerp(collapsedY, expandedY, p).roundToInt()
                val z = if (index == draggingIndex) 12f else 0f
                placeable.placeRelative(x = x, y = y, zIndex = z)
            }
        }
    }
}

/**
 * Smoothly expands/collapses expanded-only chrome (section headers, dividers) in vertical height
 * without leaving phantom spacing when collapsed (`progress = 0f` reports 0 height).
 */
@Composable
internal fun MorphingExpandHeightSlot(
    expandProgressProvider: () -> Float,
    expandedContentWidthDp: Dp,
    bottomSpacingDp: Dp = 0.dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val isComposed by remember(expandProgressProvider) {
        derivedStateOf { expandProgressProvider() > 0.001f }
    }
    if (!isComposed) return

    Layout(
        content = content,
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                clip = expandProgressProvider() < 0.999f
            }
    ) { measurables, constraints ->
        val p = expandProgressProvider().coerceIn(0f, 1f)
        if (measurables.isEmpty() || p <= 0.001f) {
            return@Layout layout(constraints.maxWidth, 0) {}
        }
        val targetWidthPx = max(constraints.maxWidth, expandedContentWidthDp.roundToPx())
        val childConstraints = Constraints(
            minWidth = targetWidthPx,
            maxWidth = targetWidthPx,
            minHeight = 0,
            maxHeight = constraints.maxHeight
        )
        val placeable = measurables[0].measure(childConstraints)
        val fullHeight = placeable.height + bottomSpacingDp.roundToPx()
        val currentHeight = (fullHeight * p).roundToInt()
        val revealAlpha = sidebarRevealAlpha(p, startAt = 0.30f)

        layout(constraints.maxWidth, currentHeight) {
            if (revealAlpha > 0.001f) {
                placeable.placeRelativeWithLayer(0, 0) {
                    alpha = revealAlpha
                    translationY = (1f - p) * (-6.dp.toPx())
                }
            }
        }
    }
}

/**
 * Animated folder-children container that emerges child tabs smoothly out of the folder icon
 * on expand and tucks them cleanly back into the folder icon on collapse — both when toggling a
 * folder directly and when collapsing/expanding the unfolded sidebar.
 */
@Composable
internal fun FolderChildrenExpandBox(
    isFolderExpanded: Boolean,
    sidebarExpandProgressProvider: () -> Float,
    isReorderingChildren: Boolean,
    reduceMotion: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable (effectiveProgressProvider: () -> Float) -> Unit
) {
    val folderProgressState = animateFloatAsState(
        targetValue = if (isFolderExpanded) 1f else 0f,
        animationSpec = if (reduceMotion) snap() else tween(SIDEBAR_MORPH_DURATION_MS, easing = EmphasizedDecelerateEasing),
        label = "folder_children_expand_progress"
    )
    val effectiveProgressProvider = remember(folderProgressState, sidebarExpandProgressProvider) {
        { (folderProgressState.value * sidebarExpandProgressProvider()).coerceIn(0f, 1f) }
    }
    val shouldCompose by remember(isFolderExpanded, folderProgressState, sidebarExpandProgressProvider) {
        derivedStateOf {
            (isFolderExpanded || folderProgressState.value > 0.001f) &&
                sidebarExpandProgressProvider() > 0.001f
        }
    }
    if (!shouldCompose) return

    Layout(
        content = { content(effectiveProgressProvider) },
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                clip = effectiveProgressProvider() < 0.999f && !isReorderingChildren
            }
    ) { measurables, constraints ->
        val eff = effectiveProgressProvider()
        if (measurables.isEmpty() || eff <= 0.001f) {
            return@Layout layout(constraints.maxWidth, 0) {}
        }
        val placeable = measurables[0].measure(constraints.copy(minHeight = 0))
        val fullHeight = placeable.height
        val currentHeight = (fullHeight * eff).roundToInt()
        val pullUpPx = min(fullHeight * 0.30f, 38.dp.toPx())

        layout(constraints.maxWidth, currentHeight) {
            placeable.placeRelativeWithLayer(0, 0) {
                translationY = -(1f - eff) * pullUpPx
            }
        }
    }
}

/**
 * Per-child geometric unfold modifier anchored to the folder icon at top-start, so each child tab
 * glides smoothly down and right from behind the folder icon instead of fading in place.
 */
internal fun Modifier.folderChildUnfold(
    index: Int,
    effectiveProgressProvider: () -> Float,
    enabled: Boolean = true
): Modifier {
    if (!enabled) return this
    return this.graphicsLayer {
        val eff = effectiveProgressProvider().coerceIn(0f, 1f)
        if (eff >= 0.999f) return@graphicsLayer
        val stagger = (index.coerceAtMost(5) * 0.045f)
        val localP = if (stagger > 0f) {
            ((eff - stagger) / (1f - stagger)).coerceIn(0f, 1f)
        } else {
            eff
        }
        transformOrigin = TransformOrigin(0.08f, 0f)
        scaleX = lerp(0.84f, 1f, localP)
        scaleY = lerp(0.82f, 1f, localP)
        translationX = -((1f - localP) * 16.dp.toPx())
        translationY = -((1f - localP) * 14.dp.toPx())
        // Reaches full solid opacity quickly so motion reads as physical unfolding, not fading.
        alpha = (localP / 0.18f).coerceIn(0f, 1f)
    }
}

/**
 * Morphs bottom tab creation actions between:
 * - Collapsed (`progress = 0f`): Private shield (48dp) stacked above New Tab `+` (48dp).
 * - Expanded (`progress = 1f`): Side-by-side `[New tab pill]` + `[Private shield 48dp]`.
 */
@Composable
internal fun MorphingNewTabActions(
    showPrivateButton: Boolean,
    expandProgressProvider: () -> Float,
    newTabButton: @Composable () -> Unit,
    privateButton: @Composable () -> Unit,
    modifier: Modifier = Modifier
) {
    Layout(
        content = {
            Box(Modifier.layoutId("new_tab")) { newTabButton() }
            if (showPrivateButton) {
                Box(Modifier.layoutId("private_tab")) { privateButton() }
            }
        },
        modifier = modifier.fillMaxWidth()
    ) { measurables, constraints ->
        val p = expandProgressProvider().coerceIn(0f, 1f)
        val widthPx = constraints.maxWidth
        val buttonSizePx = 48.dp.roundToPx()
        val gapPx = 8.dp.roundToPx()

        val newTabMeasurable = measurables.first { it.layoutId == "new_tab" }
        val privateMeasurable = measurables.firstOrNull { it.layoutId == "private_tab" }

        val expandedNewTabWidthPx = if (privateMeasurable != null) {
            (widthPx - buttonSizePx - gapPx).coerceAtLeast(buttonSizePx)
        } else {
            widthPx.coerceAtLeast(buttonSizePx)
        }
        val newTabWidthPx = lerp(buttonSizePx.toFloat(), expandedNewTabWidthPx.toFloat(), p)
            .roundToInt()
            .coerceIn(1, widthPx.coerceAtLeast(1))

        val newTabPlaceable = newTabMeasurable.measure(Constraints.fixed(newTabWidthPx, buttonSizePx))
        val privatePlaceable = privateMeasurable?.measure(Constraints.fixed(buttonSizePx, buttonSizePx))

        val collapsedHeight = if (privatePlaceable != null) buttonSizePx * 2 + gapPx else buttonSizePx
        val expandedHeight = buttonSizePx
        val layoutHeight = lerp(collapsedHeight.toFloat(), expandedHeight.toFloat(), p).roundToInt()

        val collapsedBaseWidthPx = min(widthPx, 56.dp.roundToPx())
        val collapsedCenterX = ((collapsedBaseWidthPx - buttonSizePx) / 2f).coerceAtLeast(0f)
        val newTabX = lerp(collapsedCenterX, 0f, p).roundToInt()
        val newTabY = if (privatePlaceable != null) {
            lerp((buttonSizePx + gapPx).toFloat(), 0f, p).roundToInt()
        } else {
            0
        }

        // Tracks the trailing edge smoothly from centered-in-rail (4dp) to flush-right with zero overlap
        val privateEndInset = lerp(collapsedCenterX, 0f, p)
        val privateX = (widthPx - buttonSizePx - privateEndInset)
            .coerceAtLeast(collapsedCenterX)
            .roundToInt()

        layout(widthPx, layoutHeight) {
            privatePlaceable?.placeRelative(x = privateX, y = 0)
            newTabPlaceable.placeRelative(x = newTabX, y = newTabY)
        }
    }
}

/**
 * Anchored bottom Spaces switcher that morphs smoothly in place between:
 * - Collapsed (`progress = 0f`): compact vertical scrollable column of Spaces + Private shield.
 * - Expanded (`progress = 1f`): horizontal scrollable strip `[Spaces...] | [Private] [+ New Space]`.
 */
@Composable
internal fun MorphingBottomSpacesSwitcher(
    expandProgressProvider: () -> Float,
    isExpandedTarget: Boolean,
    isReorderingSpaces: Boolean,
    spacesCount: Int,
    verticalScrollState: ScrollState,
    horizontalScrollState: ScrollState,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    // Shared synchronously within the same measure pass so inner Layout reads the exact outer viewport
    // width with zero 1-frame lag and zero extra layout passes.
    val viewportWidthRef = remember { intArrayOf(0) }
    val spacePlaceablesBuffer = remember { ArrayList<Placeable>(8) }
    val canScrollBackward by remember(horizontalScrollState) {
        derivedStateOf { horizontalScrollState.canScrollBackward }
    }
    val canScrollForward by remember(horizontalScrollState) {
        derivedStateOf { horizontalScrollState.canScrollForward }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .layout { measurable, constraints ->
                if (constraints.hasBoundedWidth) {
                    viewportWidthRef[0] = constraints.maxWidth
                }
                val p = expandProgressProvider().coerceIn(0f, 1f)
                val maxH = if (isReorderingSpaces) {
                    constraints.maxHeight
                } else {
                    val targetMax = lerp(220.dp.toPx(), 56.dp.toPx(), p).roundToInt()
                    min(constraints.maxHeight, targetMax).coerceAtLeast(constraints.minHeight)
                }
                val placeable = measurable.measure(constraints.copy(maxHeight = maxH))
                layout(placeable.width, placeable.height) {
                    placeable.placeRelative(0, 0)
                }
            }
            .horizontalFadingEdges(
                showStartFadeProvider = {
                    isExpandedTarget && !isReorderingSpaces && canScrollBackward && expandProgressProvider() > 0.7f
                },
                showEndFadeProvider = {
                    isExpandedTarget && !isReorderingSpaces && canScrollForward && expandProgressProvider() > 0.7f
                },
                startFadeWidth = 14.dp,
                endFadeWidth = 22.dp
            )
            .verticalScroll(
                state = verticalScrollState,
                enabled = !isExpandedTarget && !isReorderingSpaces
            )
            .horizontalScroll(
                state = horizontalScrollState,
                enabled = isExpandedTarget && !isReorderingSpaces
            )
    ) {
        Layout(content = content) { measurables, _ ->
            val p = expandProgressProvider().coerceIn(0f, 1f)
            val glyphSizePx = 48.dp.roundToPx()
            val gapPx = 8.dp.roundToPx()
            val stridePx = glyphSizePx + gapPx
            val verticalPadPx = 2.dp.roundToPx()

            spacePlaceablesBuffer.clear()
            spacePlaceablesBuffer.ensureCapacity(spacesCount)
            var dividerPlaceable: Placeable? = null
            var privatePlaceable: Placeable? = null
            var addSpacePlaceable: Placeable? = null

            val glyphConstraints = Constraints.fixed(glyphSizePx, glyphSizePx)
            val loose = Constraints()

            for (i in 0 until measurables.size) {
                val measurable = measurables[i]
                when (measurable.layoutId) {
                    "space_divider" -> dividerPlaceable = measurable.measure(loose)
                    "space_private" -> privatePlaceable = measurable.measure(glyphConstraints)
                    "space_add" -> addSpacePlaceable = measurable.measure(glyphConstraints)
                    else -> spacePlaceablesBuffer.add(measurable.measure(glyphConstraints))
                }
            }

            val spaceCount = spacePlaceablesBuffer.size
            val effectiveViewportPx = viewportWidthRef[0].coerceAtLeast(glyphSizePx)
            val collapsedBaseWidthPx = min(effectiveViewportPx, 56.dp.roundToPx())
            val collapsedCenterX = ((collapsedBaseWidthPx - glyphSizePx) / 2f).coerceAtLeast(0f)

            val collapsedItemCount = spaceCount + if (privatePlaceable != null) 1 else 0
            val collapsedHeight = if (collapsedItemCount > 0) {
                collapsedItemCount * glyphSizePx + (collapsedItemCount - 1) * gapPx + verticalPadPx * 2
            } else {
                0
            }
            val expandedHeight = glyphSizePx + verticalPadPx * 2

            // Compute expanded X coordinates in order: spaces, divider, private, add
            var cursorX = spaceCount * stridePx
            val dividerExpandedX = cursorX
            if (dividerPlaceable != null) {
                cursorX += dividerPlaceable.width + gapPx
            }
            val privateExpandedX = cursorX
            if (privatePlaceable != null) {
                cursorX += stridePx
            }
            val addExpandedX = cursorX
            if (addSpacePlaceable != null) {
                cursorX += glyphSizePx
            } else if (cursorX > 0) {
                cursorX -= gapPx
            }

            val expandedTotalWidth = max(cursorX, effectiveViewportPx)
            val layoutWidth = lerp(effectiveViewportPx.toFloat(), expandedTotalWidth.toFloat(), p).roundToInt()
            val layoutHeight = lerp(collapsedHeight.toFloat(), expandedHeight.toFloat(), p).roundToInt()
            val utilityAlpha = sidebarRevealAlpha(p, startAt = 0.35f)

            layout(layoutWidth, layoutHeight) {
                for (i in 0 until spaceCount) {
                    val collapsedY = verticalPadPx + i * stridePx
                    val expandedX = i * stridePx
                    val x = lerp(collapsedCenterX, expandedX.toFloat(), p).roundToInt()
                    val y = lerp(collapsedY.toFloat(), verticalPadPx.toFloat(), p).roundToInt()
                    spacePlaceablesBuffer[i].placeRelative(x = x, y = y)
                }

                if (dividerPlaceable != null && utilityAlpha > 0.001f) {
                    val divY = ((expandedHeight - dividerPlaceable.height) / 2f).roundToInt()
                    dividerPlaceable.placeRelativeWithLayer(x = dividerExpandedX, y = divY) {
                        alpha = utilityAlpha
                        scaleY = lerp(0.4f, 1f, p)
                    }
                }

                if (privatePlaceable != null) {
                    val collapsedY = verticalPadPx + spaceCount * stridePx
                    val x = lerp(collapsedCenterX, privateExpandedX.toFloat(), p).roundToInt()
                    val y = lerp(collapsedY.toFloat(), verticalPadPx.toFloat(), p).roundToInt()
                    privatePlaceable.placeRelative(x = x, y = y)
                }

                if (addSpacePlaceable != null && utilityAlpha > 0.001f) {
                    addSpacePlaceable.placeRelativeWithLayer(x = addExpandedX, y = verticalPadPx) {
                        alpha = utilityAlpha
                        val s = lerp(0.7f, 1f, p)
                        scaleX = s
                        scaleY = s
                    }
                }
            }
        }
    }
}
