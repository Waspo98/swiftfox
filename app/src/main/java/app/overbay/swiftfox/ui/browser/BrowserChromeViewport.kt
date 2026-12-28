package app.overbay.swiftfox.ui.browser

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.overbay.swiftfox.engine.SwiftfoxWebView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.abs

internal class ChromeBarHeights {
    var topPx by mutableIntStateOf(0)
    var bottomPx by mutableIntStateOf(0)

    fun update(top: Int, bottom: Int) {
        if (topPx != top) topPx = top
        if (bottomPx != bottom) bottomPx = bottom
    }
}

internal fun Modifier.insetByChromeHeights(chromeHeights: ChromeBarHeights): Modifier =
    layout { measurable, constraints ->
        val top = chromeHeights.topPx.coerceAtLeast(0)
        val bottom = chromeHeights.bottomPx.coerceAtLeast(0)
        val availableH = (constraints.maxHeight - top - bottom).coerceAtLeast(0)
        val placeable = measurable.measure(
            constraints.copy(minHeight = availableH, maxHeight = availableH)
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.placeRelative(0, top)
        }
    }

@Composable
internal fun BrowserChromeViewportLayout(
    modifier: Modifier,
    collapseProgressProvider: () -> Float,
    onChromeHeightsMeasured: (topBarPx: Int, bottomBarPx: Int) -> Unit,
    statusBarStrip: @Composable () -> Unit,
    findBar: @Composable () -> Unit,
    topBar: @Composable () -> Unit,
    bottomBar: @Composable () -> Unit,
    content: @Composable () -> Unit,
    hudOverlay: @Composable () -> Unit,
    foldedDrawer: @Composable () -> Unit
) {
    Layout(
        modifier = modifier,
        content = {
            Box(modifier = Modifier.layoutId("content")) { content() }
            Box(modifier = Modifier.layoutId("hud")) { hudOverlay() }
            Box(modifier = Modifier.layoutId("topBar")) { topBar() }
            Box(modifier = Modifier.layoutId("statusBar")) { statusBarStrip() }
            Box(modifier = Modifier.layoutId("findBar")) { findBar() }
            Box(modifier = Modifier.layoutId("drawer")) { foldedDrawer() }
            Box(modifier = Modifier.layoutId("bottomBar")) { bottomBar() }
        }
    ) { measurables, constraints ->
        val maxW = constraints.maxWidth
        val maxH = constraints.maxHeight
        val looseW = constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = 0, maxHeight = maxH)

        val statusPlaceable = measurables.first { it.layoutId == "statusBar" }.measure(looseW)
        val findPlaceable = measurables.first { it.layoutId == "findBar" }.measure(looseW)
        val topBarPlaceable = measurables.first { it.layoutId == "topBar" }.measure(looseW)
        val bottomBarPlaceable = measurables.first { it.layoutId == "bottomBar" }.measure(looseW)

        val statusH = statusPlaceable.height
        val findH = findPlaceable.height
        val topBarH = topBarPlaceable.height
        val bottomBarH = bottomBarPlaceable.height
        val viewportTop = (statusH + findH).coerceAtMost(maxH)
        val viewportH = (maxH - viewportTop).coerceAtLeast(0)

        // Publish chrome heights BEFORE measuring content so StartPage & WebViewContainer align on frame 1
        onChromeHeightsMeasured(topBarH, bottomBarH)

        val contentPlaceable = measurables.first { it.layoutId == "content" }.measure(
            constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = viewportH, maxHeight = viewportH)
        )
        val hudH = (viewportH - topBarH - bottomBarH).coerceAtLeast(0)
        val hudPlaceable = measurables.first { it.layoutId == "hud" }.measure(
            constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = hudH, maxHeight = hudH)
        )
        val drawerH = (maxH - bottomBarH).coerceAtLeast(0)
        val drawerPlaceable = measurables.first { it.layoutId == "drawer" }.measure(
            constraints.copy(minWidth = maxW, maxWidth = maxW, minHeight = drawerH, maxHeight = drawerH)
        )

        layout(maxW, maxH) {
            // Z-order: content < hud < topBar < statusBar & findBar < foldedDrawer < bottomBar
            contentPlaceable.placeRelative(0, viewportTop)
            hudPlaceable.placeRelative(0, viewportTop + topBarH)
            if (topBarH > 0) {
                topBarPlaceable.placeRelativeWithLayer(0, viewportTop) {
                    val p = collapseProgressProvider().coerceIn(0f, 1f)
                    translationY = computeWebViewTranslationYPx(topBarH, bottomBarH, p) - topBarH
                }
            }
            if (statusH > 0) {
                statusPlaceable.placeRelative(0, 0)
            }
            if (findH > 0) {
                findPlaceable.placeRelative(0, statusH)
            }
            drawerPlaceable.placeRelative(0, 0)
            if (bottomBarH > 0) {
                bottomBarPlaceable.placeRelativeWithLayer(0, maxH - bottomBarH) {
                    val p = collapseProgressProvider().coerceIn(0f, 1f)
                    translationY = computeBottomBarTranslationYPx(topBarH, bottomBarH, p)
                }
            }
        }
    }
}

@Composable
internal fun ExitingTabThumbnailFallback(
    tabId: String,
    thumbnailsFlow: StateFlow<TabThumbnailsSnapshot>,
    modifier: Modifier = Modifier
) {
    val thumbnails by thumbnailsFlow.collectAsStateWithLifecycle()
    val fallbackBitmap = remember(thumbnails.bitmaps[tabId]) {
        thumbnails.bitmaps[tabId]?.asImageBitmap()
    }
    if (fallbackBitmap != null) {
        Image(
            bitmap = fallbackBitmap,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize()
        )
    } else {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        )
    }
}

internal interface FrameCallbackScheduler {
    fun postOnNextFrame(action: Runnable)
    fun cancelFrameCallback(action: Runnable)
    fun postDelayedSettler(delayMs: Long, action: Runnable): Boolean = false
    fun cancelDelayedSettler(action: Runnable) {}
}

internal class ToolbarCollapseBridge(
    val controller: ToolbarScrollCollapseController,
    val sideRailTravelPx: Float,
    val minExtraOverflowPx: Int,
    val minScrollableFloorPx: Int
) {
    val progressState = mutableFloatStateOf(0f)
    val chromeHeights = ChromeBarHeights()

    val renderedProgress: Float
        get() = progressState.floatValue

    val hasTopBar: Boolean
        get() = topBarHeightPx > 0

    var topBarHeightPx: Int = 0
    var bottomBarHeightPx: Int = 0
    var activeWebContainer: WebViewContainer? = null
    var keepFullViewportAtRest: Boolean = false
    var isUserDragging: Boolean = false
    var snapJob: Job? = null

    private var flingSettleJob: Job? = null
    private var flingSettleHost: FrameCallbackScheduler? = null
    private var settleEnabledProvider: (() -> Boolean)? = null
    private var settleForceExpandedProvider: (() -> Boolean)? = null
    private var settleHostActiveProvider: (() -> Boolean)? = null
    private var settleAnimateCallback: ((Float) -> Unit)? = null
    private val flingSettleRunnable = Runnable {
        flingSettleHost = null
        val hostActive = settleHostActiveProvider?.invoke() ?: false
        if (hostActive && !isUserDragging && snapJob?.isActive != true) {
            val current = controller.collapseProgress
            if (current > EXPANDED_EPSILON && current < FULL_COLLAPSE_EPSILON) {
                val settledTarget = controller.resolveSettledSnapTarget(
                    enabled = settleEnabledProvider?.invoke() ?: false,
                    forceExpanded = settleForceExpandedProvider?.invoke() ?: true
                )
                settleAnimateCallback?.invoke(settledTarget)
            }
        }
    }

    private var pendingFlingProgress: Float? = null
    private var pendingFlingRunnable: Runnable? = null
    private var pendingFlingHost: FrameCallbackScheduler? = null
    private var pendingFlingIsSnap: Boolean = false
    internal var snapshotFlushQueuedOnFrame: Boolean = false
        private set
    private var snapshotFlushHost: FrameCallbackScheduler? = null
    private val resetSnapshotFlushGuard = Runnable {
        snapshotFlushQueuedOnFrame = false
        snapshotFlushHost = null
    }

    private fun resetSnapshotFlushGuardState() {
        snapshotFlushHost?.cancelFrameCallback(resetSnapshotFlushGuard)
        snapshotFlushHost = null
        snapshotFlushQueuedOnFrame = false
    }

    fun effectiveTravelDistancePx(): Float = computeCollapseTravelDistancePx(
        topBarHeightPx = topBarHeightPx,
        bottomBarHeightPx = bottomBarHeightPx,
        sideRailTravelPx = sideRailTravelPx
    )

    fun minScrollableOverflowPx(): Int =
        (topBarHeightPx + bottomBarHeightPx + minExtraOverflowPx).coerceAtLeast(minScrollableFloorPx)

    fun attachActiveContainer(webContainer: WebViewContainer) {
        if (activeWebContainer !== webContainer) {
            cancelFlingWork()
        }
        activeWebContainer = webContainer
    }

    fun detachContainer(webContainer: WebViewContainer?) {
        if (webContainer == null) return
        if (snapshotFlushHost === webContainer) {
            resetSnapshotFlushGuardState()
        }
        if (pendingFlingHost === webContainer) {
            cancelFlingWork()
        }
        if (activeWebContainer === webContainer) {
            isUserDragging = false
            cancelFlingWork()
            activeWebContainer = null
        }
    }

    fun cancelFlingWork() {
        resetSnapshotFlushGuardState()
        flingSettleJob?.cancel()
        flingSettleJob = null
        flingSettleHost?.cancelDelayedSettler(flingSettleRunnable)
        flingSettleHost = null
        val runnable = pendingFlingRunnable
        val host = pendingFlingHost
        pendingFlingRunnable = null
        pendingFlingHost = null
        pendingFlingIsSnap = false
        if (runnable != null) {
            host?.cancelFrameCallback(runnable)
        }
        if (pendingFlingProgress != null) {
            pendingFlingProgress = null
            controller.setProgress(progressState.floatValue)
        }
    }

    fun onFlingScrollMetrics(
        host: FrameCallbackScheduler,
        scrollY: Int,
        deltaY: Int,
        scrollRange: Int,
        scrollExtent: Int,
        enabled: Boolean,
        forceExpanded: Boolean,
        isEnabledProvider: () -> Boolean,
        isForceExpandedProvider: () -> Boolean,
        coroutineScope: CoroutineScope,
        onAnimateCollapseTo: (Float) -> Unit,
        isHostActive: () -> Boolean = { activeWebContainer === host },
        settleDelayMs: Long = 120L
    ) {
        if (isUserDragging || snapJob?.isActive == true) return
        val snapTarget = controller.onFlingScroll(
            scrollY = scrollY,
            deltaY = deltaY,
            travelDistancePx = effectiveTravelDistancePx(),
            scrollRange = scrollRange,
            scrollExtent = scrollExtent,
            minScrollableOverflowPx = minScrollableOverflowPx(),
            enabled = enabled,
            forceExpanded = forceExpanded
        )
        if (snapTarget != null) {
            cancelFlingWork()
            // Defer off computeScroll()/draw so Compose and WebView animate in lockstep.
            lateinit var runnable: Runnable
            runnable = Runnable {
                if (pendingFlingRunnable !== runnable) return@Runnable
                pendingFlingRunnable = null
                pendingFlingHost = null
                pendingFlingIsSnap = false
                if (isHostActive() && !isUserDragging && snapJob?.isActive != true) {
                    onAnimateCollapseTo(snapTarget)
                }
            }
            pendingFlingRunnable = runnable
            pendingFlingHost = host
            pendingFlingIsSnap = true
            host.postOnNextFrame(runnable)
            return
        }

        val next = controller.collapseProgress
        if (progressState.floatValue == next && pendingFlingProgress == null) return

        // If a snap runnable was queued earlier on this same frame, cancel it before scheduling
        // a progress runnable so the two runnable types never collide in one slot.
        if (pendingFlingIsSnap) {
            val prevRunnable = pendingFlingRunnable
            val prevHost = pendingFlingHost
            pendingFlingRunnable = null
            pendingFlingHost = null
            pendingFlingIsSnap = false
            if (prevRunnable != null) {
                prevHost?.cancelFrameCallback(prevRunnable)
            }
        }

        pendingFlingProgress = next
        if (pendingFlingRunnable == null) {
            lateinit var runnable: Runnable
            runnable = Runnable {
                if (pendingFlingRunnable !== runnable) return@Runnable
                pendingFlingRunnable = null
                pendingFlingHost = null
                pendingFlingIsSnap = false
                val pending = pendingFlingProgress ?: return@Runnable
                pendingFlingProgress = null
                if (!isHostActive() || isUserDragging || snapJob?.isActive == true) {
                    controller.setProgress(progressState.floatValue)
                    return@Runnable
                }
                applyProgress(
                    progress = pending,
                    expandedViewport = pending > EXPANDED_EPSILON
                )
            }
            pendingFlingRunnable = runnable
            pendingFlingHost = host
            pendingFlingIsSnap = false
            host.postOnNextFrame(runnable)
        }

        flingSettleJob?.cancel()
        flingSettleJob = null
        flingSettleHost?.cancelDelayedSettler(flingSettleRunnable)
        flingSettleHost = null
        if (next > EXPANDED_EPSILON && next < FULL_COLLAPSE_EPSILON) {
            settleEnabledProvider = isEnabledProvider
            settleForceExpandedProvider = isForceExpandedProvider
            settleHostActiveProvider = isHostActive
            settleAnimateCallback = onAnimateCollapseTo
            if (host.postDelayedSettler(settleDelayMs, flingSettleRunnable)) {
                flingSettleHost = host
            } else {
                flingSettleJob = coroutineScope.launch {
                    delay(settleDelayMs)
                    flingSettleJob = null
                    flingSettleRunnable.run()
                }
            }
        }
    }

    fun onChromeHeightsMeasured(topPx: Int, bottomPx: Int) {
        val changed = topBarHeightPx != topPx || bottomBarHeightPx != bottomPx
        topBarHeightPx = topPx
        bottomBarHeightPx = bottomPx
        chromeHeights.update(topPx, bottomPx)
        if (changed) {
            val container = activeWebContainer
            val applyViewMetrics = {
                val progress = renderedProgress
                container?.updateChromeMetrics(
                    topBarHeightPx = topBarHeightPx,
                    bottomBarHeightPx = bottomBarHeightPx,
                    collapseProgress = progress,
                    expandedViewport = progress > 0.001f || (isUserDragging && container.isViewportExpanded),
                    keepFullViewportAtRest = keepFullViewportAtRest
                )
            }
            if (container != null && container.isInLayout) {
                container.post { applyViewMetrics() }
            } else {
                applyViewMetrics()
            }
        }
    }

    fun updateKeepFullViewportAtRest(keepFull: Boolean) {
        keepFullViewportAtRest = keepFull
        val container = activeWebContainer ?: return
        val progress = renderedProgress
        container.updateChromeMetrics(
            topBarHeightPx = topBarHeightPx,
            bottomBarHeightPx = bottomBarHeightPx,
            collapseProgress = progress,
            expandedViewport = progress > 0.001f || (isUserDragging && container.isViewportExpanded),
            keepFullViewportAtRest = keepFull
        )
    }

    fun applyProgress(progress: Float, expandedViewport: Boolean) {
        val clamped = progress.coerceIn(0f, 1f)
        controller.setProgress(clamped)
        val changed = progressState.floatValue != clamped
        progressState.floatValue = clamped
        activeWebContainer?.updateChromeMetrics(
            topBarHeightPx = topBarHeightPx,
            bottomBarHeightPx = bottomBarHeightPx,
            collapseProgress = clamped,
            expandedViewport = expandedViewport,
            keepFullViewportAtRest = keepFullViewportAtRest
        )
        if (changed) {
            // Flush Compose layer observers synchronously (coalesced to at most once per VSync frame
            // when driven by a live WebViewContainer) so topBar/bottomBar RenderNodes update cleanly.
            flushSnapshotForHost(activeWebContainer)
        }
    }

    internal fun flushSnapshotForHost(host: FrameCallbackScheduler?): Boolean {
        if (host == null) {
            resetSnapshotFlushGuardState()
            Snapshot.sendApplyNotifications()
            return true
        }
        if (!snapshotFlushQueuedOnFrame || snapshotFlushHost !== host) {
            resetSnapshotFlushGuardState()
            snapshotFlushQueuedOnFrame = true
            snapshotFlushHost = host
            Snapshot.sendApplyNotifications()
            host.postOnNextFrame(resetSnapshotFlushGuard)
            return true
        }
        return false
    }
}

internal enum class GestureAxis {
    UNDECIDED,
    VERTICAL,
    IGNORED
}

internal data class PointerUpOutcome(
    val shouldFinish: Boolean,
    val cancelled: Boolean
)

/**
 * Pure touch gesture state machine for [WebViewContainer] vertical scroll-collapse tracking.
 * Ensures multi-touch (`ACTION_POINTER_DOWN`) and horizontal drags (`GestureAxis.IGNORED`)
 * always cancel active tracking cleanly so `isUserDragging` and `VelocityTracker` never leak
 * and horizontal swipes or simple taps never fling toolbars hidden/open.
 */
internal class VerticalDragGestureState(private val touchSlop: Int) {
    var trackingActive: Boolean = false
        private set
    var axis: GestureAxis = GestureAxis.UNDECIDED
        private set
    var lastMoveShiftedWebView: Boolean = false

    private var downRawX: Float = 0f
    private var downRawY: Float = 0f
    private var prevRawY: Float = 0f
    private var lastRawY: Float = 0f

    sealed class MoveResult {
        data object Ignored : MoveResult()
        data object LockedHorizontalCancel : MoveResult()
        data class VerticalDelta(val rawDy: Float) : MoveResult()
    }

    fun onDown(rawX: Float, rawY: Float) {
        downRawX = rawX
        downRawY = rawY
        prevRawY = rawY
        lastRawY = rawY
        axis = GestureAxis.UNDECIDED
        lastMoveShiftedWebView = false
        trackingActive = true
    }

    fun onPointerDown(): Boolean {
        val shouldFinish = trackingActive
        axis = GestureAxis.IGNORED
        trackingActive = false
        lastMoveShiftedWebView = false
        return shouldFinish
    }

    fun onMove(rawX: Float, rawY: Float): MoveResult {
        if (!trackingActive || axis == GestureAxis.IGNORED) return MoveResult.Ignored
        val totalDx = rawX - downRawX
        val totalDy = rawY - downRawY
        if (axis == GestureAxis.UNDECIDED) {
            val absDx = abs(totalDx)
            val absDy = abs(totalDy)
            // Cross past Android touchSlop so Chromium already exited tap/long-press detection
            if (absDy > touchSlop + 2 && absDy > absDx) {
                axis = GestureAxis.VERTICAL
                lastRawY = if (totalDy < 0f) {
                    minOf(downRawY - touchSlop.toFloat(), prevRawY)
                } else {
                    maxOf(downRawY + touchSlop.toFloat(), prevRawY)
                }
            } else if (absDx > touchSlop && absDx >= absDy) {
                axis = GestureAxis.IGNORED
                trackingActive = false
                lastMoveShiftedWebView = false
                return MoveResult.LockedHorizontalCancel
            } else {
                prevRawY = rawY
            }
        }
        if (axis == GestureAxis.VERTICAL) {
            val rawDy = lastRawY - rawY // > 0 when dragging finger up (scrolling down)
            lastRawY = rawY
            prevRawY = rawY
            return if (rawDy != 0f) MoveResult.VerticalDelta(rawDy) else MoveResult.Ignored
        }
        return MoveResult.Ignored
    }

    fun shouldRecordVelocityOnMove(): Boolean = trackingActive && axis != GestureAxis.IGNORED

    fun onUpOrCancel(isCancel: Boolean): PointerUpOutcome {
        if (!trackingActive) return PointerUpOutcome(shouldFinish = false, cancelled = true)
        val cancelled = isCancel || axis != GestureAxis.VERTICAL
        trackingActive = false
        axis = GestureAxis.UNDECIDED
        return PointerUpOutcome(shouldFinish = true, cancelled = cancelled)
    }

    fun reset() {
        trackingActive = false
        axis = GestureAxis.UNDECIDED
        lastMoveShiftedWebView = false
    }
}

internal const val STAGGER_RASTER_BUFFER_PX = 24

internal enum class ViewportHeightMode {
    /** Resting expanded: inset by both bars so fixed web footers stay above the bottom bar (or screen bottom on short/static pages). */
    INSET_BOTH,
    /** Phase 1 of Split mode (bottom bar >= top bar covers rising bottom edge): inset by top bar only so WebView never overhangs. */
    INSET_TOP_ONLY,
    /** Phase 2 / fully collapsed / bottom-only / Top-only scrollable pages: full viewport height with zero mid-scroll relayouts. */
    FULL
}

internal fun computeBottomBarPhase1OverlapPx(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int
): Int {
    if (topBarHeightPx <= 0 || bottomBarHeightPx <= 0) return 0
    return (bottomBarHeightPx - topBarHeightPx - STAGGER_RASTER_BUFFER_PX).coerceAtLeast(0)
}

internal fun computeCollapseTravelDistancePx(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    sideRailTravelPx: Float
): Float = when {
    topBarHeightPx > 0 && bottomBarHeightPx > 0 -> {
        val overlap = computeBottomBarPhase1OverlapPx(topBarHeightPx, bottomBarHeightPx)
        (topBarHeightPx + (bottomBarHeightPx - overlap)).toFloat()
    }
    topBarHeightPx > 0 -> topBarHeightPx.toFloat()
    bottomBarHeightPx > 0 -> bottomBarHeightPx.toFloat()
    else -> sideRailTravelPx
}

internal fun computeTopBarCollapseSplitProgress(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int
): Float {
    if (topBarHeightPx <= 0) return 0f
    if (bottomBarHeightPx <= 0) return 1f
    val overlap = computeBottomBarPhase1OverlapPx(topBarHeightPx, bottomBarHeightPx)
    val total = topBarHeightPx + (bottomBarHeightPx - overlap)
    if (total <= 0) return 1f
    return (topBarHeightPx.toFloat() / total.toFloat()).coerceIn(0f, 1f)
}

internal fun computeTopBarCollapseProgress(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    collapseProgress: Float
): Float {
    if (topBarHeightPx <= 0) return 1f
    val p = collapseProgress.coerceIn(0f, 1f)
    if (p >= FULL_COLLAPSE_EPSILON) return 1f
    val split = computeTopBarCollapseSplitProgress(topBarHeightPx, bottomBarHeightPx)
    if (split <= 0f) return 1f
    val topP = (p / split).coerceIn(0f, 1f)
    return if (topP >= FULL_COLLAPSE_EPSILON) 1f else topP
}

internal fun computeBottomBarTranslationYPx(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    collapseProgress: Float
): Float {
    if (bottomBarHeightPx <= 0) return 0f
    val p = collapseProgress.coerceIn(0f, 1f)
    if (p >= FULL_COLLAPSE_EPSILON) return bottomBarHeightPx.toFloat()
    if (topBarHeightPx <= 0) return bottomBarHeightPx * p

    val split = computeTopBarCollapseSplitProgress(topBarHeightPx, bottomBarHeightPx)
    val overlap = computeBottomBarPhase1OverlapPx(topBarHeightPx, bottomBarHeightPx).toFloat()
    return if (p <= split) {
        val phase1 = if (split > 0f) (p / split).coerceIn(0f, 1f) else 1f
        overlap * phase1
    } else {
        val phase2 = if (split < 1f) ((p - split) / (1f - split)).coerceIn(0f, 1f) else 1f
        overlap + (bottomBarHeightPx - overlap) * phase2
    }
}

internal fun resolveViewportHeightMode(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    collapseProgress: Float,
    expandedViewport: Boolean,
    keepFullViewportAtRest: Boolean = false
): ViewportHeightMode {
    if (topBarHeightPx <= 0 && bottomBarHeightPx <= 0) {
        return ViewportHeightMode.FULL
    }
    val isTopOnlyOrShortBottom = topBarHeightPx > 0 && bottomBarHeightPx < topBarHeightPx
    if (!expandedViewport) {
        return if (keepFullViewportAtRest && isTopOnlyOrShortBottom) {
            ViewportHeightMode.FULL
        } else {
            ViewportHeightMode.INSET_BOTH
        }
    }
    val p = collapseProgress.coerceIn(0f, 1f)
    // When there is no bottom bar tall enough to mask the rising WebView bottom edge
    // (e.g., unfolded Top-only placement where bottomBarHeightPx == 0), keep FULL
    // during active collapse/reveal so the container clips cleanly with zero bottom gap.
    if (topBarHeightPx <= 0 || isTopOnlyOrShortBottom) {
        return ViewportHeightMode.FULL
    }
    val topP = computeTopBarCollapseProgress(topBarHeightPx, bottomBarHeightPx, p)
    return if (topP >= FULL_COLLAPSE_EPSILON) {
        ViewportHeightMode.FULL
    } else {
        ViewportHeightMode.INSET_TOP_ONLY
    }
}

/**
 * Determines whether a Top-only / short-bottom page should stay in [ViewportHeightMode.FULL]
 * even at rest (`collapseProgress == 0f`) to avoid mid-scroll `WebView.onSizeChanged()` reflows
 * that cause web sticky headers to overshoot and snap back during fast scrolls.
 *
 * Returns `false` when [hideToolbarsEnabled] is off, for placements with a full bottom bar, or
 * when a measured page lacks enough scrollable overflow to ever collapse the toolbar—keeping
 * short / `100vh` web apps cleanly inset above the screen bottom.
 */
internal fun shouldKeepFullViewportAtRest(
    hideToolbarsEnabled: Boolean,
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    scrollRange: Int,
    scrollExtent: Int,
    minScrollableOverflowPx: Int,
    isFullViewportMeasured: Boolean
): Boolean {
    if (!hideToolbarsEnabled) return false
    if (topBarHeightPx <= 0 || bottomBarHeightPx >= topBarHeightPx) return false
    if (scrollExtent <= 0) return true
    val overflow = (scrollRange - scrollExtent).coerceAtLeast(0)
    val threshold = if (isFullViewportMeasured) {
        (minScrollableOverflowPx - topBarHeightPx).coerceAtLeast(0)
    } else {
        minScrollableOverflowPx.coerceAtLeast(0)
    }
    return overflow >= threshold
}

internal data class TopOnlyRestBindOutcome(
    val keepFullViewportAtRest: Boolean,
    val shouldScheduleSettleCheck: Boolean,
    val shouldCancelSettleCheck: Boolean
)

/**
 * Per-tab state machine deciding whether a Top-only / short-bottom tab should keep
 * [ViewportHeightMode.FULL] at rest (`collapseProgress == 0f`) to avoid mid-scroll reflows,
 * while safely dropping back to [ViewportHeightMode.INSET_BOTH] for short/`100vh` pages,
 * forced-expanded chrome (Find-in-Page, Zapper), and active soft keyboards (IME).
 */
internal class TopOnlyRestViewportState {
    var tabAllowsFullViewportAtRest: Boolean = true
        private set
    var hasCheckedSettledScrollability: Boolean = false
        private set

    private var lastObservedUrl: String? = null
    private var lastObservedLoading: Boolean = false
    private var lastObservedIsTopOnly: Boolean = false

    fun onBind(
        targetChanged: Boolean,
        isLoading: Boolean,
        pageUrl: String?,
        hideToolbarsEnabled: Boolean,
        suppressFullViewportAtRest: Boolean,
        topBarHeightPx: Int,
        bottomBarHeightPx: Int,
        scrollRange: Int,
        scrollExtent: Int,
        minScrollableOverflowPx: Int
    ): TopOnlyRestBindOutcome {
        val isTopOnly = topBarHeightPx > 0 && bottomBarHeightPx < topBarHeightPx
        val navigationStarted = (pageUrl != null && pageUrl != lastObservedUrl) ||
            (isLoading && !lastObservedLoading)
        if (navigationStarted) {
            hasCheckedSettledScrollability = false
            tabAllowsFullViewportAtRest = true
        }
        if (isTopOnly && !lastObservedIsTopOnly) {
            hasCheckedSettledScrollability = false
        }
        lastObservedUrl = pageUrl
        lastObservedLoading = isLoading
        lastObservedIsTopOnly = isTopOnly

        val effectiveAllowed = isTopOnly && hideToolbarsEnabled && !suppressFullViewportAtRest
        if (targetChanged && !isLoading && effectiveAllowed && scrollExtent > 0) {
            // Use the FULL-measured threshold optimistically on warm tab switches so scrollable
            // tabs do not shrink and bounce before the fresh WebViewContainer lays out, while
            // keeping hasCheckedSettledScrollability false so the post-layout settle check still
            // verifies after fold/unfold or container resizes.
            tabAllowsFullViewportAtRest = shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = true,
                topBarHeightPx = topBarHeightPx,
                bottomBarHeightPx = bottomBarHeightPx,
                scrollRange = scrollRange,
                scrollExtent = scrollExtent,
                minScrollableOverflowPx = minScrollableOverflowPx,
                isFullViewportMeasured = true
            )
            hasCheckedSettledScrollability = false
        }

        val keepFull = effectiveAllowed && tabAllowsFullViewportAtRest
        val shouldCancel = navigationStarted || !effectiveAllowed
        val shouldSchedule = !isLoading && effectiveAllowed && !hasCheckedSettledScrollability
        return TopOnlyRestBindOutcome(
            keepFullViewportAtRest = keepFull,
            shouldScheduleSettleCheck = shouldSchedule,
            shouldCancelSettleCheck = shouldCancel
        )
    }

    fun onToolbarCollapsedDuringScroll() {
        tabAllowsFullViewportAtRest = true
        hasCheckedSettledScrollability = true
    }

    fun onSettledMeasurement(
        hideToolbarsEnabled: Boolean,
        suppressFullViewportAtRest: Boolean,
        topBarHeightPx: Int,
        bottomBarHeightPx: Int,
        scrollRange: Int,
        scrollExtent: Int,
        minScrollableOverflowPx: Int,
        isFullViewportMeasured: Boolean
    ): Boolean {
        if (!hideToolbarsEnabled || suppressFullViewportAtRest) {
            return false
        }
        val keep = shouldKeepFullViewportAtRest(
            hideToolbarsEnabled = true,
            topBarHeightPx = topBarHeightPx,
            bottomBarHeightPx = bottomBarHeightPx,
            scrollRange = scrollRange,
            scrollExtent = scrollExtent,
            minScrollableOverflowPx = minScrollableOverflowPx,
            isFullViewportMeasured = isFullViewportMeasured
        )
        tabAllowsFullViewportAtRest = keep
        hasCheckedSettledScrollability = true
        return keep
    }

    fun canScheduleSettleAfterGesture(
        isLoading: Boolean,
        hideToolbarsEnabled: Boolean,
        suppressFullViewportAtRest: Boolean,
        topBarHeightPx: Int,
        bottomBarHeightPx: Int
    ): Boolean {
        val isTopOnly = topBarHeightPx > 0 && bottomBarHeightPx < topBarHeightPx
        return !isLoading &&
            isTopOnly &&
            hideToolbarsEnabled &&
            !suppressFullViewportAtRest &&
            !hasCheckedSettledScrollability
    }
}

internal fun computeWebViewTranslationYPx(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    collapseProgress: Float
): Float {
    if (topBarHeightPx <= 0) return 0f
    val topP = computeTopBarCollapseProgress(topBarHeightPx, bottomBarHeightPx, collapseProgress)
    if (topP >= FULL_COLLAPSE_EPSILON) return 0f
    return topBarHeightPx * (1f - topP)
}

internal fun computeWebViewHeightInsetPx(
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    mode: ViewportHeightMode
): Int = when (mode) {
    ViewportHeightMode.FULL -> 0
    ViewportHeightMode.INSET_TOP_ONLY -> topBarHeightPx.coerceAtLeast(0)
    ViewportHeightMode.INSET_BOTH -> (topBarHeightPx + bottomBarHeightPx).coerceAtLeast(0)
}

internal fun computeWebViewHeightPx(
    containerHeightPx: Int,
    topBarHeightPx: Int,
    bottomBarHeightPx: Int,
    mode: ViewportHeightMode
): Int {
    if (containerHeightPx <= 0) return 0
    return (containerHeightPx - computeWebViewHeightInsetPx(topBarHeightPx, bottomBarHeightPx, mode))
        .coerceAtLeast(1)
}

internal class WebViewContainer(context: Context) : FrameLayout(context), FrameCallbackScheduler {
    private var lastContainerBgArgb: Int? = null

    var pullToRefreshEnabled: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (!value) {
                cancelActivePullToRefresh()
            }
        }

    fun syncSurfaceBackground(colorArgb: Int) {
        if (lastContainerBgArgb == colorArgb) return
        lastContainerBgArgb = colorArgb
        setBackgroundColor(colorArgb)
    }

    override fun postOnNextFrame(action: Runnable) {
        postOnAnimation(action)
    }

    override fun cancelFrameCallback(action: Runnable) {
        removeCallbacks(action)
    }

    override fun postDelayedSettler(delayMs: Long, action: Runnable): Boolean {
        removeCallbacks(action)
        postDelayed(action, delayMs)
        return true
    }

    override fun cancelDelayedSettler(action: Runnable) {
        removeCallbacks(action)
    }

    private var topBarHeightPx: Int = 0
    private var bottomBarHeightPx: Int = 0
    var currentCollapseProgress: Float = 0f
        private set
    var isViewportExpanded: Boolean = false
        private set
    var keepFullViewportAtRest: Boolean = false
        private set
    private var viewportHeightMode: ViewportHeightMode = ViewportHeightMode.INSET_BOTH

    val isViewportFullHeight: Boolean
        get() = viewportHeightMode == ViewportHeightMode.FULL

    var onGestureStart: (() -> Unit)? = null
    var onGestureDragDelta: ((rawDeltaY: Float, webView: SwiftfoxWebView) -> Float)? = null
    var onGestureEnd: ((velocityY: Float, webView: SwiftfoxWebView, handoffFling: Boolean) -> Unit)? = null
    var onPullToRefreshProgress: ((pullPx: Float, isDragging: Boolean) -> Unit)? = null
    var onPullToRefreshTrigger: (() -> Unit)? = null

    private var density = context.resources.displayMetrics.density
    private var touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    var minFlingVelocityPx = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
        private set
    private var maxFlingVelocityPx = ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()

    private var gestureState = VerticalDragGestureState(touchSlop)
    private val pullToRefreshController = PullToRefreshController(
        triggerDistancePx = 72f * density,
        showDeadzonePx = 8f * density
    )
    private var pullClaimedTouch: Boolean = false
    private var velocityTracker: VelocityTracker? = null

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        val newDensity = resources.displayMetrics.density
        if (newDensity != density) {
            density = newDensity
            val vc = ViewConfiguration.get(context)
            touchSlop = vc.scaledTouchSlop
            minFlingVelocityPx = vc.scaledMinimumFlingVelocity.toFloat()
            maxFlingVelocityPx = vc.scaledMaximumFlingVelocity.toFloat()
            gestureState = VerticalDragGestureState(touchSlop)
            pullToRefreshController.updateDensityMetrics(72f * newDensity, 8f * newDensity)
        }
    }

    fun clearGestureCallbacks() {
        cancelActivePullToRefresh()
        pullClaimedTouch = false
        onGestureStart = null
        onGestureDragDelta = null
        onGestureEnd = null
        onPullToRefreshProgress = null
        onPullToRefreshTrigger = null
        pullToRefreshController.reset()
        gestureState.reset()
        recycleVelocityTracker()
    }

    fun handleDomPullToRefreshBlocked() {
        if (pullToRefreshController.blockByDom()) {
            onPullToRefreshProgress?.invoke(0f, false)
        }
    }

    private fun cancelActivePullToRefresh() {
        if (pullToRefreshController.cancelPull()) {
            onPullToRefreshProgress?.invoke(0f, false)
        }
    }

    fun updateChromeMetrics(
        topBarHeightPx: Int,
        bottomBarHeightPx: Int,
        collapseProgress: Float,
        expandedViewport: Boolean,
        keepFullViewportAtRest: Boolean = this.keepFullViewportAtRest
    ) {
        val clampedProgress = collapseProgress.coerceIn(0f, 1f)
        val nextMode = resolveViewportHeightMode(
            topBarHeightPx = topBarHeightPx,
            bottomBarHeightPx = bottomBarHeightPx,
            collapseProgress = clampedProgress,
            expandedViewport = expandedViewport,
            keepFullViewportAtRest = keepFullViewportAtRest
        )
        val prevInset = computeWebViewHeightInsetPx(
            topBarHeightPx = this.topBarHeightPx,
            bottomBarHeightPx = this.bottomBarHeightPx,
            mode = this.viewportHeightMode
        )
        val nextInset = computeWebViewHeightInsetPx(
            topBarHeightPx = topBarHeightPx,
            bottomBarHeightPx = bottomBarHeightPx,
            mode = nextMode
        )
        val layoutChanged = prevInset != nextInset
        this.topBarHeightPx = topBarHeightPx
        this.bottomBarHeightPx = bottomBarHeightPx
        this.currentCollapseProgress = clampedProgress
        this.isViewportExpanded = expandedViewport
        this.keepFullViewportAtRest = keepFullViewportAtRest
        this.viewportHeightMode = nextMode

        syncChildTranslation()
        if (layoutChanged) {
            if (isInLayout) {
                post { requestLayout() }
            } else {
                requestLayout()
            }
        }
    }

    private fun syncChildTranslation() {
        val child = getChildAt(0) ?: return
        val targetTy = computeWebViewTranslationYPx(
            topBarHeightPx = topBarHeightPx,
            bottomBarHeightPx = bottomBarHeightPx,
            collapseProgress = currentCollapseProgress
        )
        if (child.translationY != targetTy) {
            child.translationY = targetTy
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(width, height)

        val child = getChildAt(0) ?: return
        val childHeight = computeWebViewHeightPx(
            containerHeightPx = height,
            topBarHeightPx = topBarHeightPx,
            bottomBarHeightPx = bottomBarHeightPx,
            mode = viewportHeightMode
        )
        child.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(childHeight, MeasureSpec.EXACTLY)
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        val child = getChildAt(0) ?: return
        child.layout(0, 0, child.measuredWidth, child.measuredHeight)
        syncChildTranslation()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val childWebView = getChildAt(0) as? SwiftfoxWebView
        val dragCallback = onGestureDragDelta
        if (childWebView == null || dragCallback == null) {
            cancelActivePullToRefresh()
            pullClaimedTouch = false
            pullToRefreshController.reset()
            gestureState.reset()
            recycleVelocityTracker()
            return super.dispatchTouchEvent(ev)
        }

        val action = ev.actionMasked
        var hadActivePullAtEnd = false
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                pullClaimedTouch = false
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain()
                addScreenVelocityEvent(ev)
                childWebView.beginDomTouchGesture()
                gestureState.onDown(ev.rawX, ev.rawY)
                pullToRefreshController.onTouchDown(
                    initialScrollY = childWebView.scrollY,
                    canWebViewScrollUp = childWebView.canScrollVertically(-1),
                    initialCollapseProgress = currentCollapseProgress,
                    enabled = pullToRefreshEnabled
                )
                onGestureStart?.invoke()
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                cancelActivePullToRefresh()
                if (gestureState.onPointerDown()) {
                    finishGesture(childWebView, cancelled = true)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (gestureState.shouldRecordVelocityOnMove()) {
                    addScreenVelocityEvent(ev)
                }
                when (val result = gestureState.onMove(ev.rawX, ev.rawY)) {
                    VerticalDragGestureState.MoveResult.Ignored -> Unit
                    VerticalDragGestureState.MoveResult.LockedHorizontalCancel -> {
                        cancelActivePullToRefresh()
                        finishGesture(childWebView, cancelled = true)
                    }
                    is VerticalDragGestureState.MoveResult.VerticalDelta -> {
                        val wasPulling = pullToRefreshController.pullDistancePx > 0f
                        val pullHandled = pullToRefreshController.onVerticalDragDelta(
                            rawDy = result.rawDy,
                            currentScrollY = childWebView.scrollY,
                            canWebViewScrollUp = childWebView.canScrollVertically(-1),
                            currentCollapseProgress = currentCollapseProgress,
                            hasDomTouchGate = childWebView.hasDomTouchGate,
                            domGateState = childWebView.domTouchGateState
                        )
                        val nextPullPx = pullToRefreshController.pullDistancePx
                        if (!pullClaimedTouch && nextPullPx > 0f) {
                            pullClaimedTouch = true
                            val cancelEvent = MotionEvent.obtain(ev).apply {
                                setAction(MotionEvent.ACTION_CANCEL)
                            }
                            try {
                                super.dispatchTouchEvent(cancelEvent)
                            } finally {
                                cancelEvent.recycle()
                            }
                        }
                        if (nextPullPx > 0f || wasPulling) {
                            onPullToRefreshProgress?.invoke(nextPullPx, nextPullPx > 0f)
                        }
                        if (!pullHandled && !pullClaimedTouch && nextPullPx <= 0.5f) {
                            val prevTy = childWebView.translationY
                            dragCallback(result.rawDy, childWebView)
                            // Sync child translationY synchronously BEFORE super.dispatchTouchEvent
                            // so Android transforms ev into childWebView with zero frame lag.
                            syncChildTranslation()
                            gestureState.lastMoveShiftedWebView =
                                topBarHeightPx > 0 && abs(childWebView.translationY - prevTy) > 0.5f
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Intentionally skip feeding ACTION_UP into VelocityTracker: capacitive centroid
                // peel-off on finger lift creates 1-2 px reverse spikes amplified by LSQ2.
                val isCancel = action == MotionEvent.ACTION_CANCEL
                hadActivePullAtEnd = pullToRefreshController.pullDistancePx > 0.5f
                val shouldTrigger = pullToRefreshController.onTouchEnd(
                    isCancel = isCancel,
                    hasDomTouchGate = childWebView.hasDomTouchGate,
                    domGateState = childWebView.domTouchGateState
                )
                if (shouldTrigger) {
                    onPullToRefreshTrigger?.invoke()
                } else if (hadActivePullAtEnd) {
                    onPullToRefreshProgress?.invoke(0f, false)
                }
            }
        }

        val handled = if (pullClaimedTouch) {
            true
        } else {
            super.dispatchTouchEvent(ev)
        }

        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            val wasClaimedByPull = pullClaimedTouch
            pullClaimedTouch = false
            val outcome = gestureState.onUpOrCancel(isCancel = (action == MotionEvent.ACTION_CANCEL))
            if (outcome.shouldFinish) {
                finishGesture(
                    childWebView,
                    cancelled = outcome.cancelled || hadActivePullAtEnd || wasClaimedByPull
                )
            }
        }
        return handled
    }

    private fun addScreenVelocityEvent(ev: MotionEvent) {
        val tracker = velocityTracker ?: return
        val copy = MotionEvent.obtain(ev)
        copy.setLocation(ev.rawX, ev.rawY)
        tracker.addMovement(copy)
        copy.recycle()
    }

    private fun finishGesture(childWebView: SwiftfoxWebView, cancelled: Boolean) {
        val vy = if (!cancelled) {
            velocityTracker?.let { vt ->
                vt.computeCurrentVelocity(1000, maxFlingVelocityPx)
                vt.yVelocity
            } ?: 0f
        } else {
            0f
        }
        val shouldHandoffFling = !cancelled &&
            gestureState.lastMoveShiftedWebView &&
            abs(vy) >= minFlingVelocityPx
        gestureState.lastMoveShiftedWebView = false
        recycleVelocityTracker()
        onGestureEnd?.invoke(vy, childWebView, shouldHandoffFling)
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    override fun onDetachedFromWindow() {
        cancelActivePullToRefresh()
        pullClaimedTouch = false
        pullToRefreshController.reset()
        gestureState.reset()
        recycleVelocityTracker()
        super.onDetachedFromWindow()
    }
}
