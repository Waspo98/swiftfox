package app.overbay.swiftfox

import androidx.compose.runtime.snapshots.Snapshot
import app.overbay.swiftfox.data.prefs.BrowserSettings
import app.overbay.swiftfox.engine.DomTouchGateState
import app.overbay.swiftfox.engine.ScriptInjector
import app.overbay.swiftfox.ui.browser.FrameCallbackScheduler
import app.overbay.swiftfox.ui.browser.GestureAxis
import app.overbay.swiftfox.ui.browser.PullToRefreshController
import app.overbay.swiftfox.ui.browser.PullToRefreshVisualState
import app.overbay.swiftfox.ui.browser.ToolbarCollapseBridge
import app.overbay.swiftfox.ui.browser.ToolbarScrollCollapseController
import app.overbay.swiftfox.ui.browser.TopOnlyRestViewportState
import app.overbay.swiftfox.ui.browser.VerticalDragGestureState
import app.overbay.swiftfox.ui.browser.ViewportHeightMode
import app.overbay.swiftfox.ui.browser.computeBottomBarPhase1OverlapPx
import app.overbay.swiftfox.ui.browser.computeBottomBarTranslationYPx
import app.overbay.swiftfox.ui.browser.computeTopBarCollapseSplitProgress
import app.overbay.swiftfox.ui.browser.computeWebViewHeightPx
import app.overbay.swiftfox.ui.browser.computeWebViewTranslationYPx
import app.overbay.swiftfox.ui.browser.resolveViewportHeightMode
import app.overbay.swiftfox.ui.browser.shouldKeepFullViewportAtRest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ToolbarScrollCollapseControllerTest {

    private class FakeFrameScheduler : FrameCallbackScheduler {
        val posted = mutableListOf<Runnable>()
        val cancelled = mutableListOf<Runnable>()

        override fun postOnNextFrame(action: Runnable) {
            posted += action
        }

        override fun cancelFrameCallback(action: Runnable) {
            cancelled += action
            posted.remove(action)
        }

        fun runPendingFrames() {
            val batch = posted.toList()
            posted.clear()
            batch.forEach { it.run() }
        }
    }

    @Test
    fun hideToolbarsOnScrollDefaultsToEnabled() {
        assertTrue(BrowserSettings().hideToolbarsOnScroll)
    }

    @Test
    fun tracksFingerDragOneToOneAndClampsWithinZeroToOne() {
        val controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20)
        val travel = 200f

        // Drag up 50px -> 0.25 progress, exact 50px consumed
        val consumed1 = controller.onDragDelta(
            rawDeltaY = 50f,
            travelDistancePx = travel,
            scrollRange = 3000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(50f, consumed1, 0.001f)
        assertEquals(0.25f, controller.collapseProgress, 0.001f)

        // Drag up 200px more -> clamps at 1.0, only 150px consumed (remainder passes to WebView scroll)
        val consumed2 = controller.onDragDelta(
            rawDeltaY = 200f,
            travelDistancePx = travel,
            scrollRange = 3000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(150f, consumed2, 0.001f)
        assertEquals(1f, controller.collapseProgress, 0.001f)

        // Drag back down 80px -> 0.60 progress, -80px consumed
        val consumed3 = controller.onDragDelta(
            rawDeltaY = -80f,
            travelDistancePx = travel,
            scrollRange = 3000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(-80f, consumed3, 0.001f)
        assertEquals(0.6f, controller.collapseProgress, 0.001f)
    }

    @Test
    fun resolvesSnapTargetFromVelocityMidpointTopAndScrollability() {
        val controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20, snapMidpoint = 0.45f)

        // Low-velocity release below midpoint -> snaps back open
        controller.setProgress(0.30f)
        assertEquals(
            0f,
            controller.resolveSnapTarget(
                velocityY = -50f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 400,
                scrollRange = 3000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )

        // Fast upward flick (negative velocityY) on scrollable page -> snaps hidden even below midpoint
        assertEquals(
            1f,
            controller.resolveSnapTarget(
                velocityY = -600f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 0,
                scrollRange = 3000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )

        // Fast upward flick on short / 100vh non-scrollable page -> MUST stay expanded (0f)
        assertEquals(
            0f,
            controller.resolveSnapTarget(
                velocityY = -900f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 0,
                scrollRange = 1200,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )

        // Low-velocity release above midpoint away from top -> snaps hidden
        controller.setProgress(0.55f)
        assertEquals(
            1f,
            controller.resolveSnapTarget(
                velocityY = 0f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 400,
                scrollRange = 3000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false,
                webViewTranslatesWithTopBar = false
            ),
            0.001f
        )

        // Top/split mode: low-velocity release above midpoint right at top of page (scrollY stayed ~0
        // due to 1:1 top-bar WebView translation) -> finishes collapsing to 1f instead of springing open
        assertEquals(
            1f,
            controller.resolveSnapTarget(
                velocityY = 0f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 10,
                scrollRange = 3000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false,
                webViewTranslatesWithTopBar = true
            ),
            0.001f
        )

        // Bottom-only / side-rail mode: WebView scrolls directly without top-bar translation, so
        // releasing right at the top of the page (scrollY <= threshold) reveals the bar to 0f
        assertEquals(
            0f,
            controller.resolveSnapTarget(
                velocityY = 0f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 10,
                scrollRange = 3000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false,
                webViewTranslatesWithTopBar = false
            ),
            0.001f
        )

        // Fast downward flick (positive velocityY) -> snaps expanded
        controller.setProgress(0.85f)
        assertEquals(
            0f,
            controller.resolveSnapTarget(
                velocityY = 500f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 800,
                scrollRange = 3000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )
    }

    @Test
    fun shortNonScrollablePagesNeverCollapseAndFlingToTopRevealsBars() {
        val controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20)

        val consumedShort = controller.onDragDelta(
            rawDeltaY = 120f,
            travelDistancePx = 200f,
            scrollRange = 1200,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, consumedShort, 0.001f)
        assertEquals(0f, controller.collapseProgress, 0.001f)

        // Coasting downward advances collapse 1:1
        val snapDuringDownFling = controller.onFlingScroll(
            scrollY = 200,
            deltaY = 100,
            travelDistancePx = 200f,
            scrollRange = 3000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertNull(snapDuringDownFling)
        assertEquals(0.5f, controller.collapseProgress, 0.001f)

        // Coasting back to top requests animated reveal to 0f
        val snapAtTop = controller.onFlingScroll(
            scrollY = 0,
            deltaY = -200,
            travelDistancePx = 200f,
            scrollRange = 3000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, snapAtTop)
    }

    @Test
    fun disablingSettingOrForcingExpandedResetsProgress() {
        val controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20)
        controller.setProgress(0.8f)

        assertEquals(
            0f,
            controller.onDragDelta(
                rawDeltaY = 40f,
                travelDistancePx = 200f,
                scrollRange = 3000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = false,
                forceExpanded = false
            ),
            0.001f
        )
        assertEquals(0f, controller.collapseProgress, 0.001f)
    }

    @Test
    fun multiTouchBeforeVerticalLockAlwaysCancelsTrackingCleanly() {
        val gesture = VerticalDragGestureState(touchSlop = 16)
        gesture.onDown(rawX = 200f, rawY = 500f)
        assertTrue(gesture.trackingActive)
        assertEquals(GestureAxis.UNDECIDED, gesture.axis)

        // Second finger touches down immediately for pinch-zoom before crossing vertical slop
        assertTrue(gesture.onPointerDown())
        assertFalse(gesture.trackingActive)
        assertEquals(GestureAxis.IGNORED, gesture.axis)
        assertFalse(gesture.shouldRecordVelocityOnMove())

        // Subsequent moves & pointer-up must be ignored without re-triggering finish
        assertEquals(VerticalDragGestureState.MoveResult.Ignored, gesture.onMove(200f, 300f))
        assertFalse(gesture.onUpOrCancel(isCancel = false).shouldFinish)
    }

    @Test
    fun horizontalSwipeCancelsImmediatelyAndSimpleTapNeverAppliesVelocity() {
        val gesture = VerticalDragGestureState(touchSlop = 16)

        // Horizontal carousel swipe with slight diagonal drift cancels immediately on lock
        gesture.onDown(rawX = 200f, rawY = 500f)
        assertEquals(
            VerticalDragGestureState.MoveResult.LockedHorizontalCancel,
            gesture.onMove(rawX = 240f, rawY = 485f)
        )
        assertFalse(gesture.trackingActive)
        assertEquals(GestureAxis.IGNORED, gesture.axis)
        assertFalse(gesture.shouldRecordVelocityOnMove())
        assertFalse(gesture.onUpOrCancel(isCancel = false).shouldFinish)

        // Quick tap without crossing vertical slop finishes as cancelled (zero fling velocity)
        gesture.onDown(rawX = 200f, rawY = 500f)
        assertEquals(VerticalDragGestureState.MoveResult.Ignored, gesture.onMove(202f, 496f))
        val tapUp = gesture.onUpOrCancel(isCancel = false)
        assertTrue(tapUp.shouldFinish)
        assertTrue(tapUp.cancelled)
    }

    @Test
    fun verticalDragTracksDeltaAndFinishesWithVelocity() {
        val gesture = VerticalDragGestureState(touchSlop = 16)
        gesture.onDown(rawX = 200f, rawY = 500f)

        val move1 = gesture.onMove(rawX = 202f, rawY = 460f) // dy = -40 -> exceeds slop + 2 (18)
        assertTrue(move1 is VerticalDragGestureState.MoveResult.VerticalDelta)
        assertEquals(24f, (move1 as VerticalDragGestureState.MoveResult.VerticalDelta).rawDy, 0.001f)
        assertEquals(GestureAxis.VERTICAL, gesture.axis)
        assertTrue(gesture.shouldRecordVelocityOnMove())

        val up = gesture.onUpOrCancel(isCancel = false)
        assertTrue(up.shouldFinish)
        assertFalse(up.cancelled)
    }

    @Test
    fun splitModeUsesTopBarHeightAsTravelDistanceForOneToOneWebViewTracking() {
        val bridge = ToolbarCollapseBridge(
            controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20),
            sideRailTravelPx = 150f,
            minExtraOverflowPx = 120,
            minScrollableFloorPx = 400
        )

        // Split mode: travel spans Phase 1 (topBar 1:1) + Phase 2 (remaining bottomBar after overlap 1:1)
        bridge.topBarHeightPx = 175
        bridge.bottomBarHeightPx = 245
        val expectedOverlap = computeBottomBarPhase1OverlapPx(175, 245)
        assertEquals((175 + (245 - expectedOverlap)).toFloat(), bridge.effectiveTravelDistancePx(), 0.001f)

        // Top-only mode: no bottom bar -> tracks topBar 1:1
        bridge.topBarHeightPx = 175
        bridge.bottomBarHeightPx = 0
        assertEquals(175f, bridge.effectiveTravelDistancePx(), 0.001f)

        // Bottom-only mode: no top bar -> tracks bottomBar 1:1
        bridge.topBarHeightPx = 0
        bridge.bottomBarHeightPx = 245
        assertEquals(245f, bridge.effectiveTravelDistancePx(), 0.001f)

        // Side-rail mode: neither top nor bottom bar -> falls back to sideRailTravelPx
        bridge.topBarHeightPx = 0
        bridge.bottomBarHeightPx = 0
        assertEquals(150f, bridge.effectiveTravelDistancePx(), 0.001f)
    }

    @Test
    fun applyProgressFlushesComposeSnapshotNotificationsSynchronously() {
        val bridge = ToolbarCollapseBridge(
            controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20),
            sideRailTravelPx = 150f,
            minExtraOverflowPx = 120,
            minScrollableFloorPx = 400
        )
        // Flush any unrelated prior global writes before registering our observer
        Snapshot.sendApplyNotifications()
        var progressStateNotified = false
        val handle = Snapshot.registerApplyObserver { changed, _ ->
            if (bridge.progressState in changed) {
                progressStateNotified = true
            }
        }
        try {
            bridge.applyProgress(0.65f, expandedViewport = true)
            assertTrue(
                "Expected applyProgress to flush Compose snapshot notifications synchronously so topBar/bottomBar stay on the exact same VSync frame as WebView.translationY",
                progressStateNotified
            )
        } finally {
            handle.dispose()
        }
    }

    @Test
    fun downwardFlingNearTopDoesNotSpringToolbarsBackOpen() {
        val controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20)
        controller.setProgress(1f)

        // Downward scroll (deltaY > 0) while scrollY is still within topRevealThresholdPx must stay collapsed
        val snapOnDownScroll = controller.onFlingScroll(
            scrollY = 12,
            deltaY = 8,
            travelDistancePx = 175f,
            scrollRange = 3000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertNull(snapOnDownScroll)
        assertEquals(1f, controller.collapseProgress, 0.001f)

        // Upward fling back to top (deltaY < 0, scrollY <= threshold) still reveals toolbars to 0f
        val snapOnUpScrollToTop = controller.onFlingScroll(
            scrollY = 12,
            deltaY = -12,
            travelDistancePx = 175f,
            scrollRange = 3000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, snapOnUpScrollToTop)

        // Settling a mid-collapse fling snaps cleanly to 0f or 1f around midpoint
        controller.setProgress(0.40f)
        assertEquals(0f, controller.resolveSettledSnapTarget(enabled = true, forceExpanded = false), 0.001f)
        controller.setProgress(0.50f)
        assertEquals(1f, controller.resolveSettledSnapTarget(enabled = true, forceExpanded = false), 0.001f)
        assertEquals(0f, controller.resolveSettledSnapTarget(enabled = true, forceExpanded = true), 0.001f)
    }

    @Test
    fun verticalLockDoesNotReversePastPreviousUndecidedMove() {
        val gesture = VerticalDragGestureState(touchSlop = 16)
        gesture.onDown(rawX = 200f, rawY = 500f)

        // Intermediate move lands at dy = -17 (past touchSlop=16, but <= touchSlop+2=18 so still UNDECIDED)
        assertEquals(VerticalDragGestureState.MoveResult.Ignored, gesture.onMove(rawX = 200f, rawY = 483f))

        // Next move advances 2px further to 481 (dy = -19 -> locks VERTICAL).
        // Delta must be 2px (from 483 -> 481), never 3px (484 -> 481) which would shift WebView backwards by 1px.
        val move = gesture.onMove(rawX = 200f, rawY = 481f)
        assertTrue(move is VerticalDragGestureState.MoveResult.VerticalDelta)
        assertEquals(2f, (move as VerticalDragGestureState.MoveResult.VerticalDelta).rawDy, 0.001f)
    }

    @Test
    fun cancelFlingWorkResyncsControllerToRenderedProgressAndCancelsExactHost() = runTest {
        val bridge = ToolbarCollapseBridge(
            controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20),
            sideRailTravelPx = 150f,
            minExtraOverflowPx = 120,
            minScrollableFloorPx = 400
        ).apply {
            topBarHeightPx = 100
            bottomBarHeightPx = 100
        }
        val hostA = FakeFrameScheduler()
        val animatedTargets = mutableListOf<Float>()

        // Queue a deferred fling progress update (0.0 -> 0.30) without running the next frame yet
        bridge.onFlingScrollMetrics(
            host = hostA,
            scrollY = 100,
            deltaY = 60,
            scrollRange = 3000,
            scrollExtent = 1000,
            enabled = true,
            forceExpanded = false,
            isEnabledProvider = { true },
            isForceExpandedProvider = { false },
            coroutineScope = this,
            onAnimateCollapseTo = { animatedTargets += it },
            isHostActive = { true }
        )
        assertEquals(0.30f, bridge.controller.collapseProgress, 0.001f)
        assertEquals(0f, bridge.renderedProgress, 0.001f)
        assertEquals(1, hostA.posted.size)

        // Cancelling fling work must remove the callback from hostA, cancel settle timer,
        // and resync controller back to renderedProgress (0f) so animations never jump to 0.30f.
        bridge.cancelFlingWork()
        assertTrue(hostA.posted.isEmpty())
        assertEquals(1, hostA.cancelled.size)
        assertEquals(0f, bridge.controller.collapseProgress, 0.001f)

        advanceTimeBy(200)
        runCurrent()
        assertTrue(animatedTargets.isEmpty())
    }

    @Test
    fun staleHostRunnableCannotStealActiveHostFlingProgressOrTriggerStaleSnap() = runTest {
        val bridge = ToolbarCollapseBridge(
            controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20),
            sideRailTravelPx = 150f,
            minExtraOverflowPx = 120,
            minScrollableFloorPx = 400
        ).apply {
            topBarHeightPx = 100
            bottomBarHeightPx = 100
        }
        val hostA = FakeFrameScheduler()
        val hostB = FakeFrameScheduler()
        var activeHost: FrameCallbackScheduler = hostA
        val animatedTargets = mutableListOf<Float>()

        // Host A schedules a deferred fling progress update
        bridge.onFlingScrollMetrics(
            host = hostA,
            scrollY = 100,
            deltaY = 50,
            scrollRange = 3000,
            scrollExtent = 1000,
            enabled = true,
            forceExpanded = false,
            isEnabledProvider = { true },
            isForceExpandedProvider = { false },
            coroutineScope = this,
            onAnimateCollapseTo = { animatedTargets += it },
            isHostActive = { activeHost === hostA }
        )
        val staleRunnableFromA = hostA.posted.single()

        // Switch to host B, cancelling host A's work and queuing host B's fling progress (0.0 -> 0.40)
        activeHost = hostB
        bridge.cancelFlingWork()
        bridge.onFlingScrollMetrics(
            host = hostB,
            scrollY = 200,
            deltaY = 80,
            scrollRange = 3000,
            scrollExtent = 1000,
            enabled = true,
            forceExpanded = false,
            isEnabledProvider = { true },
            isForceExpandedProvider = { false },
            coroutineScope = this,
            onAnimateCollapseTo = { animatedTargets += it },
            isHostActive = { activeHost === hostB }
        )

        // Even if host A's stale runnable still fires, it must be a complete no-op for host B
        staleRunnableFromA.run()
        assertEquals(0f, bridge.renderedProgress, 0.001f)
        assertEquals(1, hostB.posted.size)

        // Host B's runnable still applies its full 0.40f progress cleanly
        hostB.runPendingFrames()
        assertEquals(0.40f, bridge.renderedProgress, 0.001f)

        // After settle delay, mid-collapse fling snaps cleanly to 0f (0.40 < 0.45 midpoint)
        advanceTimeBy(125)
        runCurrent()
        assertEquals(listOf(0f), animatedTargets)
    }

    @Test
    fun sameFrameSnapAndProgressCallbacksNeverCollideInSingleSlot() = runTest {
        val bridge = ToolbarCollapseBridge(
            controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20),
            sideRailTravelPx = 150f,
            minExtraOverflowPx = 120,
            minScrollableFloorPx = 400
        ).apply {
            topBarHeightPx = 100
            bottomBarHeightPx = 100
        }
        val host = FakeFrameScheduler()
        val animatedTargets = mutableListOf<Float>()

        // Start rendered at 0.50f
        bridge.applyProgress(0.50f, expandedViewport = true)

        // Event 1 on same frame: upward coast near top queues a snap-to-0f runnable
        bridge.onFlingScrollMetrics(
            host = host,
            scrollY = 10,
            deltaY = -20,
            scrollRange = 3000,
            scrollExtent = 1000,
            enabled = true,
            forceExpanded = false,
            isEnabledProvider = { true },
            isForceExpandedProvider = { false },
            coroutineScope = this,
            onAnimateCollapseTo = { animatedTargets += it },
            isHostActive = { true }
        )
        assertEquals(1, host.posted.size)

        // Event 2 on same frame: downward delta supersedes the snap runnable with progress 0.65f
        bridge.onFlingScrollMetrics(
            host = host,
            scrollY = 40,
            deltaY = 30,
            scrollRange = 3000,
            scrollExtent = 1000,
            enabled = true,
            forceExpanded = false,
            isEnabledProvider = { true },
            isForceExpandedProvider = { false },
            coroutineScope = this,
            onAnimateCollapseTo = { animatedTargets += it },
            isHostActive = { true }
        )
        assertEquals(1, host.cancelled.size)
        assertEquals(1, host.posted.size)

        // Frame executes progress update (0.65f), NOT the cancelled snap-to-0f
        host.runPendingFrames()
        assertEquals(0.65f, bridge.renderedProgress, 0.001f)
        assertTrue(animatedTargets.isEmpty())

        // After settle delay, mid-collapse fling settles to 1f (0.65 >= 0.45 midpoint)
        advanceTimeBy(125)
        runCurrent()
        assertEquals(listOf(1f), animatedTargets)
    }

    @Test
    fun webViewBottomAlwaysReachesChromeAndSplitNeverOverhangsAcrossAllProgress() {
        val containerH = 2206
        val placements = listOf(
            // Split (top + bottom, gesture nav)
            182 to 264,
            // Split (top + bottom, 3-button nav)
            182 to 327,
            // Split (equal heights, zero overlap)
            182 to 182,
            // Top-only (default unfolded posture)
            182 to 0,
            // Bottom-only
            0 to 264,
            // Side-rail
            0 to 0
        )
        val progressSamples = listOf(
            0f, 0.001f, 0.002f, 0.05f, 0.24f, 0.45f, 0.468f, 0.469f, 0.47f, 0.5f, 0.75f, 0.85f, 0.99f, 0.998f, 0.999f, 1f
        )

        for ((topH, bottomH) in placements) {
            for (expanded in listOf(false, true)) {
                for (p in progressSamples) {
                    val mode = resolveViewportHeightMode(
                        topBarHeightPx = topH,
                        bottomBarHeightPx = bottomH,
                        collapseProgress = p,
                        expandedViewport = expanded
                    )
                    val childH = computeWebViewHeightPx(containerH, topH, bottomH, mode)
                    val ty = computeWebViewTranslationYPx(topH, bottomH, p)

                    // Strict zero overhang when Split (B >= T), Bottom-only, Side-rail, or at either resting state
                    val isRestingState = !expanded || p >= 0.999f
                    if (topH == 0 || bottomH >= topH || isRestingState) {
                        assertTrue(
                            "WebView bottom (${ty + childH}) must never overhang container ($containerH) for top=$topH bottom=$bottomH expanded=$expanded p=$p mode=$mode",
                            ty + childH <= containerH + 0.001f
                        )
                    } else {
                        // Top-only / short-bottom active transition keeps FULL height and clips overhang <= topH
                        assertTrue(
                            "WebView overhang (${ty + childH - containerH}) must never exceed topBarHeight ($topH) for top=$topH bottom=$bottomH p=$p mode=$mode",
                            ty + childH <= containerH + topH + 0.001f
                        )
                    }

                    // Zero blank bottom gap across EVERY placement (including unfolded Top-only)
                    if (expanded) {
                        val bottomBarTy = computeBottomBarTranslationYPx(topH, bottomH, p)
                        val bottomBarTop = containerH - bottomH + bottomBarTy
                        assertTrue(
                            "WebView bottom (${ty + childH}) must reach bottom bar/screen bottom ($bottomBarTop) for top=$topH bottom=$bottomH p=$p mode=$mode",
                            ty + childH >= bottomBarTop - 0.5f
                        )
                    }
                }
            }
        }
    }

    @Test
    fun unfoldedTopOnlyModeUsesFullViewportDuringCollapseAndRevealWithZeroBottomGap() {
        val containerH = 2206
        val topH = 182
        val bottomH = 0

        // Resting expanded: inset by top bar so fixed web footers sit at exact screen bottom with zero overhang
        val restMode = resolveViewportHeightMode(topH, bottomH, collapseProgress = 0f, expandedViewport = false)
        assertEquals(ViewportHeightMode.INSET_BOTH, restMode)
        val restH = computeWebViewHeightPx(containerH, topH, bottomH, restMode)
        val restTy = computeWebViewTranslationYPx(topH, bottomH, 0f)
        assertEquals(containerH - topH, restH)
        assertEquals(topH.toFloat(), restTy, 0.001f)
        assertEquals(containerH.toFloat(), restTy + restH, 0.001f)

        // Mid-collapse (scrolling down): FULL height prevents blank artifact at bottom of unfolded screen
        val collapseMode = resolveViewportHeightMode(topH, bottomH, collapseProgress = 0.5f, expandedViewport = true)
        assertEquals(ViewportHeightMode.FULL, collapseMode)
        val collapseH = computeWebViewHeightPx(containerH, topH, bottomH, collapseMode)
        val collapseTy = computeWebViewTranslationYPx(topH, bottomH, 0.5f)
        assertEquals(containerH, collapseH)
        assertEquals(topH * 0.5f, collapseTy, 0.1f)
        assertTrue("WebView must cover down to container bottom", collapseTy + collapseH >= containerH)

        // Fully collapsed: FULL height at ty == 0f with zero overhang and zero relayout
        val fullMode = resolveViewportHeightMode(topH, bottomH, collapseProgress = 1f, expandedViewport = true)
        assertEquals(ViewportHeightMode.FULL, fullMode)
        assertEquals(0f, computeWebViewTranslationYPx(topH, bottomH, 1f), 0.001f)
        assertEquals(containerH, computeWebViewHeightPx(containerH, topH, bottomH, fullMode))

        // Mid-reveal (scrolling up from 1f -> 0.90f): stays FULL with zero relayout and zero bottom blank flash
        val revealMode = resolveViewportHeightMode(topH, bottomH, collapseProgress = 0.90f, expandedViewport = true)
        assertEquals(ViewportHeightMode.FULL, revealMode)
        val revealH = computeWebViewHeightPx(containerH, topH, bottomH, revealMode)
        val revealTy = computeWebViewTranslationYPx(topH, bottomH, 0.90f)
        assertEquals(containerH, revealH)
        assertTrue("WebView must cover down to container bottom during reveal", revealTy + revealH >= containerH)
    }

    @Test
    fun topOnlyScrollablePageKeepsFullViewportAcrossRestAndScrollWithZeroRelayout() {
        val containerH = 2206
        val topH = 182
        val bottomH = 0

        // When keepFullViewportAtRest is true in Top-only mode, height stays FULL across every state
        // (resting expanded, mid-collapse, collapsed, mid-reveal, settled expanded) — zero WebView.onSizeChanged().
        val states = listOf(
            0f to false,
            0.05f to true,
            0.5f to true,
            1f to true,
            0.5f to true,
            0f to false
        )
        for ((p, expanded) in states) {
            val mode = resolveViewportHeightMode(
                topBarHeightPx = topH,
                bottomBarHeightPx = bottomH,
                collapseProgress = p,
                expandedViewport = expanded,
                keepFullViewportAtRest = true
            )
            assertEquals("Expected FULL for p=$p expanded=$expanded", ViewportHeightMode.FULL, mode)
            assertEquals(containerH, computeWebViewHeightPx(containerH, topH, bottomH, mode))
        }

        // Split mode and Bottom-only mode must still stay INSET_BOTH at rest so fixed footers clear the bottom bar
        assertEquals(
            ViewportHeightMode.INSET_BOTH,
            resolveViewportHeightMode(
                topBarHeightPx = 182,
                bottomBarHeightPx = 264,
                collapseProgress = 0f,
                expandedViewport = false,
                keepFullViewportAtRest = true
            )
        )
        assertEquals(
            ViewportHeightMode.INSET_BOTH,
            resolveViewportHeightMode(
                topBarHeightPx = 0,
                bottomBarHeightPx = 264,
                collapseProgress = 0f,
                expandedViewport = false,
                keepFullViewportAtRest = true
            )
        )
    }

    @Test
    fun shouldKeepFullViewportAtRestGuardsShortPagesAndDisabledSettingWithoutPingPong() {
        val containerH = 2206
        val topH = 182
        val minOverflow = 440

        // Disabled hide-on-scroll -> never keep FULL at rest
        assertFalse(
            shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = false,
                topBarHeightPx = topH,
                bottomBarHeightPx = 0,
                scrollRange = 5000,
                scrollExtent = containerH,
                minScrollableOverflowPx = minOverflow,
                isFullViewportMeasured = true
            )
        )

        // Split / Bottom-only / Side-rail -> never keep FULL at rest
        assertFalse(
            shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = true,
                topBarHeightPx = topH,
                bottomBarHeightPx = 264,
                scrollRange = 5000,
                scrollExtent = containerH,
                minScrollableOverflowPx = minOverflow,
                isFullViewportMeasured = true
            )
        )
        assertFalse(
            shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = true,
                topBarHeightPx = 0,
                bottomBarHeightPx = 264,
                scrollRange = 5000,
                scrollExtent = containerH,
                minScrollableOverflowPx = minOverflow,
                isFullViewportMeasured = true
            )
        )

        // Unmeasured WebView (scrollExtent == 0) stays optimistically FULL
        assertTrue(
            shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = true,
                topBarHeightPx = topH,
                bottomBarHeightPx = 0,
                scrollRange = 0,
                scrollExtent = 0,
                minScrollableOverflowPx = minOverflow,
                isFullViewportMeasured = true
            )
        )

        // 100vh non-scrollable page -> shrinks cleanly to INSET_BOTH
        assertFalse(
            shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = true,
                topBarHeightPx = topH,
                bottomBarHeightPx = 0,
                scrollRange = containerH,
                scrollExtent = containerH,
                minScrollableOverflowPx = minOverflow,
                isFullViewportMeasured = true
            )
        )

        // Short page with overflow < (minOverflow - topH) shrinks to INSET_BOTH and still cannot collapse (no ping-pong)
        val shortRange = containerH + (minOverflow - topH - 10)
        assertFalse(
            shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = true,
                topBarHeightPx = topH,
                bottomBarHeightPx = 0,
                scrollRange = shortRange,
                scrollExtent = containerH,
                minScrollableOverflowPx = minOverflow,
                isFullViewportMeasured = true
            )
        )
        assertTrue(
            "After shrinking to INSET_BOTH, short page must still stay below collapse threshold",
            shortRange - (containerH - topH) < minOverflow
        )

        // Normal scrollable page stays FULL at rest
        assertTrue(
            shouldKeepFullViewportAtRest(
                hideToolbarsEnabled = true,
                topBarHeightPx = topH,
                bottomBarHeightPx = 0,
                scrollRange = 5000,
                scrollExtent = containerH,
                minScrollableOverflowPx = minOverflow,
                isFullViewportMeasured = true
            )
        )
    }

    @Test
    fun topOnlyRestViewportStateRecoversAfterCancelledSettleAndHonorsSuppression() {
        val containerH = 2206
        val topH = 182
        val minOverflow = 440
        val state = TopOnlyRestViewportState()

        // 1. Fresh load in progress: optimistic FULL, no settle job yet
        val loadingOutcome = state.onBind(
            targetChanged = true,
            isLoading = true,
            pageUrl = "https://app.example.com",
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = false,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = 0,
            scrollExtent = 0,
            minScrollableOverflowPx = minOverflow
        )
        assertTrue(loadingOutcome.keepFullViewportAtRest)
        assertFalse(loadingOutcome.shouldScheduleSettleCheck)

        // 2. Load finishes on a 100vh non-scrollable page: schedules settle check
        val finishedOutcome = state.onBind(
            targetChanged = false,
            isLoading = false,
            pageUrl = "https://app.example.com",
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = false,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = containerH,
            scrollExtent = containerH,
            minScrollableOverflowPx = minOverflow
        )
        assertTrue(finishedOutcome.keepFullViewportAtRest)
        assertTrue(finishedOutcome.shouldScheduleSettleCheck)

        // 3. User taps within 250ms (cancelling settle job): gestureEnd MUST still be eligible to reschedule
        assertTrue(
            state.canScheduleSettleAfterGesture(
                isLoading = false,
                hideToolbarsEnabled = true,
                suppressFullViewportAtRest = false,
                topBarHeightPx = topH,
                bottomBarHeightPx = 0
            )
        )

        // 4. Rescheduled settle measurement shrinks 100vh page cleanly to INSET_BOTH
        val settledKeep = state.onSettledMeasurement(
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = false,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = containerH,
            scrollExtent = containerH,
            minScrollableOverflowPx = minOverflow,
            isFullViewportMeasured = true
        )
        assertFalse(settledKeep)
        assertFalse(state.tabAllowsFullViewportAtRest)
        assertTrue(state.hasCheckedSettledScrollability)
        assertFalse(
            state.canScheduleSettleAfterGesture(
                isLoading = false,
                hideToolbarsEnabled = true,
                suppressFullViewportAtRest = false,
                topBarHeightPx = topH,
                bottomBarHeightPx = 0
            )
        )

        // 5. Navigate to a scrollable page, then open IME / Find-in-Page (suppressFullViewportAtRest = true)
        val navOutcome = state.onBind(
            targetChanged = false,
            isLoading = false,
            pageUrl = "https://news.example.com",
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = false,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = 5000,
            scrollExtent = containerH,
            minScrollableOverflowPx = minOverflow
        )
        assertTrue(navOutcome.keepFullViewportAtRest)
        assertTrue(navOutcome.shouldScheduleSettleCheck)

        val suppressedOutcome = state.onBind(
            targetChanged = false,
            isLoading = false,
            pageUrl = "https://news.example.com",
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = true,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = 5000,
            scrollExtent = containerH,
            minScrollableOverflowPx = minOverflow
        )
        assertFalse("IME / Find-in-Page / Zapper must force INSET_BOTH at rest", suppressedOutcome.keepFullViewportAtRest)
        assertTrue(suppressedOutcome.shouldCancelSettleCheck)
        assertFalse(suppressedOutcome.shouldScheduleSettleCheck)

        // Closing IME restores FULL and schedules the deferred settle check
        val unsuppressedOutcome = state.onBind(
            targetChanged = false,
            isLoading = false,
            pageUrl = "https://news.example.com",
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = false,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = 5000,
            scrollExtent = containerH,
            minScrollableOverflowPx = minOverflow
        )
        assertTrue(unsuppressedOutcome.keepFullViewportAtRest)
        assertTrue(unsuppressedOutcome.shouldScheduleSettleCheck)
    }

    @Test
    fun topOnlyRestViewportStateWarmTabSwitchUsesFullThresholdAndStillVerifiesPostLayout() {
        val containerH = 2206
        val topH = 182
        val minOverflow = 440
        val state = TopOnlyRestViewportState()

        // Warm tab with overflow = 300px (between minOverflow - topH = 258 and minOverflow = 440)
        // previously measured at FULL height must NOT shrink on tab switch, and must still schedule
        // post-layout settle verification in case container/posture dimensions changed.
        val warmScrollableOutcome = state.onBind(
            targetChanged = true,
            isLoading = false,
            pageUrl = "https://article.example.com",
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = false,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = containerH + 300,
            scrollExtent = containerH,
            minScrollableOverflowPx = minOverflow
        )
        assertTrue(
            "Warm scrollable tab with overflow in [minOverflow - topH, minOverflow) must stay FULL",
            warmScrollableOutcome.keepFullViewportAtRest
        )
        assertTrue(
            "Warm tab switch must still run post-layout settle verification",
            warmScrollableOutcome.shouldScheduleSettleCheck
        )

        // Warm non-scrollable 100vh tab starts INSET_BOTH immediately with zero flash, yet still
        // schedules post-layout verification (e.g. if folded/unfolded layout changes scrollability).
        val shortTabState = TopOnlyRestViewportState()
        val warmShortOutcome = shortTabState.onBind(
            targetChanged = true,
            isLoading = false,
            pageUrl = "https://short.example.com",
            hideToolbarsEnabled = true,
            suppressFullViewportAtRest = false,
            topBarHeightPx = topH,
            bottomBarHeightPx = 0,
            scrollRange = containerH,
            scrollExtent = containerH,
            minScrollableOverflowPx = minOverflow
        )
        assertFalse(warmShortOutcome.keepFullViewportAtRest)
        assertTrue(warmShortOutcome.shouldScheduleSettleCheck)
    }

    @Test
    fun splitModeStaggersTopBarBeforeBottomBarWithHiddenHandoff() {
        val containerH = 2206
        val topH = 182
        val bottomH = 264
        val split = computeTopBarCollapseSplitProgress(topH, bottomH)

        // Resting expanded: inset by both bars so fixed web footers clear the bottom bar
        val restMode = resolveViewportHeightMode(topH, bottomH, collapseProgress = 0f, expandedViewport = false)
        assertEquals(ViewportHeightMode.INSET_BOTH, restMode)
        assertEquals(containerH - topH - bottomH, computeWebViewHeightPx(containerH, topH, bottomH, restMode))

        // Phase 1 (0 < p < split): top bar translates with WebView in INSET_TOP_ONLY (zero overhang)
        // while bottom bar starts tucking slightly yet keeps a raster buffer above WebView bottom
        val phase1P = split * 0.5f
        val phase1Mode = resolveViewportHeightMode(topH, bottomH, collapseProgress = phase1P, expandedViewport = true)
        assertEquals(ViewportHeightMode.INSET_TOP_ONLY, phase1Mode)
        assertEquals(containerH - topH, computeWebViewHeightPx(containerH, topH, bottomH, phase1Mode))
        assertEquals(topH * 0.5f, computeWebViewTranslationYPx(topH, bottomH, phase1P), 0.1f)

        // Handoff at p == split: top bar is fully off-screen (ty == 0f) so FULL activates with zero
        // overhang while bottom bar still covers [containerH - topH, containerH]
        val handoffMode = resolveViewportHeightMode(topH, bottomH, collapseProgress = split, expandedViewport = true)
        assertEquals(ViewportHeightMode.FULL, handoffMode)
        assertEquals(0f, computeWebViewTranslationYPx(topH, bottomH, split), 0.001f)
        assertEquals(containerH, computeWebViewHeightPx(containerH, topH, bottomH, handoffMode))
        val handoffBottomBarTop = containerH - bottomH + computeBottomBarTranslationYPx(topH, bottomH, split)
        assertTrue(
            "Bottom bar top ($handoffBottomBarTop) must stay above WebView INSET_TOP_ONLY bottom (${containerH - topH}) at handoff",
            handoffBottomBarTop <= containerH - topH
        )

        // Phase 2 (split < p <= 1): WebView stays FULL at ty == 0f while bottom bar slides off-screen
        val phase2P = (split + 1f) * 0.5f
        val phase2Mode = resolveViewportHeightMode(topH, bottomH, collapseProgress = phase2P, expandedViewport = true)
        assertEquals(ViewportHeightMode.FULL, phase2Mode)
        assertEquals(0f, computeWebViewTranslationYPx(topH, bottomH, phase2P), 0.001f)
        assertEquals(bottomH.toFloat(), computeBottomBarTranslationYPx(topH, bottomH, 1f), 0.001f)

        // Bottom-only mode (topH == 0): translationY is always 0f, FULL immediately
        val bottomOnlyMode = resolveViewportHeightMode(0, bottomH, collapseProgress = 0.25f, expandedViewport = true)
        assertEquals(ViewportHeightMode.FULL, bottomOnlyMode)
        assertEquals(0f, computeWebViewTranslationYPx(0, bottomH, 0.25f), 0f)
    }

    @Test
    fun pullToRefreshControllerEnforcesDomScrollTopZeroGateAndCrossOriginPendingGuard() {
        val ptr = PullToRefreshController(
            triggerDistancePx = 100f,
            dragRate = 0.5f,
            showDeadzonePx = 10f
        )

        // Case 1: Scrolled inner container (e.g. fi.google.com .SSPGKf with scrollTop > 1),
        // nested overscroll-behavior-y: contain modal, or overscroll-behavior-y: none -> BLOCKED
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertFalse(
            ptr.onVerticalDragDelta(
                rawDy = -90f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.BLOCKED
            )
        )
        assertEquals(0f, ptr.pullDistancePx, 0.001f)
        assertFalse(ptr.eligible)
        assertFalse(
            ptr.onTouchEnd(
                isCancel = false,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.BLOCKED
            )
        )

        // Case 2: Cross-origin iframe / unacked touch stays PENDING while DOM gate is active:
        // downward drag must NOT pull while PENDING, and releasing never triggers refresh
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertFalse(
            ptr.onVerticalDragDelta(
                rawDy = -120f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.PENDING
            )
        )
        assertEquals(0f, ptr.pullDistancePx, 0.001f)
        assertTrue(ptr.eligible)
        assertFalse(
            ptr.onTouchEnd(
                isCancel = false,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.PENDING
            )
        )

        // Case 3: Async DOM touchGate block (e.g. capture scroll event or JS preventDefault())
        // arriving mid-pull immediately cancels and disqualifies the active pull
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = -120f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertTrue(ptr.pullDistancePx > 0f)
        assertTrue(ptr.blockByDom())
        assertEquals(0f, ptr.pullDistancePx, 0.001f)
        assertFalse(ptr.eligible)
        assertFalse(
            ptr.onTouchEnd(
                isCancel = false,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.BLOCKED
            )
        )

        // Case 4: JS-disabled / error page fallback (hasDomTouchGate = false) uses native scrollY == 0
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = -230f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = false,
                domGateState = DomTouchGateState.PENDING
            )
        )
        assertTrue(ptr.isThresholdReached)
        assertTrue(
            ptr.onTouchEnd(
                isCancel = false,
                hasDomTouchGate = false,
                domGateState = DomTouchGateState.PENDING
            )
        )
    }

    @Test
    fun pullToRefreshControllerTriggersAtScrollTopZeroRetractsSmoothlyAndResetsOnCancel() {
        val ptr = PullToRefreshController(
            triggerDistancePx = 100f,
            dragRate = 0.5f,
            showDeadzonePx = 10f
        )
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )

        // Small downward pull inside deadzone stays invisible
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = -8f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertEquals(0f, ptr.pullDistancePx, 0.001f)

        // Pull past trigger threshold (raw 8 + 220 = 228 -> (228 - 10) * 0.5 = 109 >= 100)
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = -220f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertTrue(ptr.isThresholdReached)

        // Pushing finger upward retracts smoothly below threshold while remaining above 0
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = 100f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertFalse(ptr.isThresholdReached)
        assertTrue(ptr.pullDistancePx > 0f)

        // Releasing below threshold does NOT trigger refresh
        assertFalse(
            ptr.onTouchEnd(
                isCancel = false,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )

        // Retracting all the way back to 0 disqualifies the rest of that gesture
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = -80f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = 100f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertEquals(0f, ptr.pullDistancePx, 0.001f)
        assertFalse(ptr.eligible)
        assertFalse(
            ptr.onVerticalDragDelta(
                rawDy = -250f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )

        // Full pull at scrollTop == 0 released cleanly triggers refresh
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertTrue(
            ptr.onVerticalDragDelta(
                rawDy = -260f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertTrue(ptr.isThresholdReached)
        assertTrue(
            ptr.onTouchEnd(
                isCancel = false,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )

        // Full pull cancelled (ACTION_CANCEL or pinch-zoom) never triggers refresh
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        ptr.onVerticalDragDelta(
            rawDy = -260f,
            currentScrollY = 0,
            canWebViewScrollUp = false,
            currentCollapseProgress = 0f,
            hasDomTouchGate = true,
            domGateState = DomTouchGateState.ALLOWED
        )
        assertTrue(ptr.isThresholdReached)
        assertFalse(
            ptr.onTouchEnd(
                isCancel = true,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
    }

    @Test
    fun pullToRefreshControllerDisqualifiesNonTopStartsCollapsedBarsUpwardScrollsAndAborts() {
        val ptr = PullToRefreshController(
            triggerDistancePx = 100f
        )

        // Non-zero initial scrollY disqualifies immediately
        ptr.onTouchDown(
            initialScrollY = 120,
            canWebViewScrollUp = true,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertFalse(ptr.eligible)
        assertFalse(
            ptr.onVerticalDragDelta(
                rawDy = -80f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )

        // canWebViewScrollUp == true disqualifies even when scrollY reports 0
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = true,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertFalse(ptr.eligible)

        // Collapsed toolbars disqualify immediately
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0.8f,
            enabled = true
        )
        assertFalse(ptr.eligible)

        // Dragging finger UP (scrolling down into the page) disqualifies reversal without lifting
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        assertTrue(ptr.eligible)
        assertFalse(
            ptr.onVerticalDragDelta(
                rawDy = 40f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )
        assertFalse(ptr.eligible)
        assertFalse(
            ptr.onVerticalDragDelta(
                rawDy = -160f,
                currentScrollY = 0,
                canWebViewScrollUp = false,
                currentCollapseProgress = 0f,
                hasDomTouchGate = true,
                domGateState = DomTouchGateState.ALLOWED
            )
        )

        // Multi-touch cancelPull resets pull and disqualifies gesture
        ptr.onTouchDown(
            initialScrollY = 0,
            canWebViewScrollUp = false,
            initialCollapseProgress = 0f,
            enabled = true
        )
        ptr.onVerticalDragDelta(
            rawDy = -120f,
            currentScrollY = 0,
            canWebViewScrollUp = false,
            currentCollapseProgress = 0f,
            hasDomTouchGate = true,
            domGateState = DomTouchGateState.ALLOWED
        )
        assertTrue(ptr.cancelPull())
        assertFalse(ptr.eligible)
        assertEquals(0f, ptr.pullDistancePx, 0.001f)
    }

    @Test
    fun pullToRefreshVisualStateClearsPulseOnRePullPreservesRetractOriginAndBumpsClearGeneration() {
        val visualState = PullToRefreshVisualState(triggerDistancePx = 100f)
        assertEquals(0, visualState.clearGeneration)

        // Normal drag + release below threshold preserves activePullPx so overlay animates back smoothly
        visualState.updatePull(pullPx = 48f, dragging = true)
        assertTrue(visualState.isDragging)
        assertEquals(48f, visualState.activePullPx.floatValue, 0.001f)
        visualState.updatePull(pullPx = 0f, dragging = false)
        assertFalse(visualState.isDragging)
        assertEquals(48f, visualState.activePullPx.floatValue, 0.001f)

        // Starting a new pull during an active refresh pulse clears isRefreshingPulse so
        // cancelling/releasing below threshold never replays a phantom pulse
        visualState.triggerRefreshPulse()
        assertTrue(visualState.isRefreshingPulse)
        assertFalse(visualState.isDragging)
        visualState.updatePull(pullPx = 24f, dragging = true)
        assertTrue(visualState.isDragging)
        assertFalse(visualState.isRefreshingPulse)
        assertEquals(24f, visualState.activePullPx.floatValue, 0.001f)
        visualState.updatePull(pullPx = 0f, dragging = false)
        assertFalse(visualState.isDragging)
        assertFalse(visualState.isRefreshingPulse)

        // Explicit clear (tab switch / Start Page / posture change) resets everything and bumps generation
        visualState.triggerRefreshPulse()
        visualState.clear()
        assertFalse(visualState.isDragging)
        assertFalse(visualState.isRefreshingPulse)
        assertEquals(0f, visualState.activePullPx.floatValue, 0.001f)
        assertEquals(1, visualState.clearGeneration)
    }

    @Test
    fun flushSnapshotForHostCoalescesPerFrameAndClearsOnCancelOrHostSwap() {
        val bridge = ToolbarCollapseBridge(
            controller = ToolbarScrollCollapseController(topRevealThresholdPx = 20),
            sideRailTravelPx = 150f,
            minExtraOverflowPx = 120,
            minScrollableFloorPx = 400
        )
        val hostA = FakeFrameScheduler()
        val hostB = FakeFrameScheduler()

        // First flush on hostA queues a single VSync reset callback; second on same frame coalesces
        assertTrue(bridge.flushSnapshotForHost(hostA))
        assertTrue(bridge.snapshotFlushQueuedOnFrame)
        assertEquals(1, hostA.posted.size)
        assertFalse(bridge.flushSnapshotForHost(hostA))
        assertEquals(1, hostA.posted.size)

        // Running the scheduled frame callback clears the latch so the next frame flushes again
        hostA.runPendingFrames()
        assertFalse(bridge.snapshotFlushQueuedOnFrame)
        assertTrue(bridge.flushSnapshotForHost(hostA))
        assertEquals(1, hostA.posted.size)

        // Swapping to hostB while hostA's reset callback is still pending cancels hostA's callback
        // and immediately flushes on hostB (never permanently latching if hostA is detached)
        assertTrue(bridge.flushSnapshotForHost(hostB))
        assertEquals(1, hostA.cancelled.size)
        assertTrue(hostA.posted.isEmpty())
        assertEquals(1, hostB.posted.size)
        assertTrue(bridge.snapshotFlushQueuedOnFrame)

        // cancelFlingWork() (invoked on attachActiveContainer/detachContainer) cancels hostB and clears latch
        bridge.cancelFlingWork()
        assertFalse(bridge.snapshotFlushQueuedOnFrame)
        assertEquals(1, hostB.cancelled.size)
        assertTrue(hostB.posted.isEmpty())
    }

    @Test
    fun touchScrollGateScriptAttachesWindowBubbleListenersAndChecksBodyAndRootOverscroll() {
        val script = ScriptInjector.buildTouchScrollGateScript()
        assertTrue(script.contains("if (window !== window.top) return;"))
        assertTrue(script.contains("window.addEventListener('touchstart', onTouchBubble, { passive: true })"))
        assertTrue(script.contains("window.addEventListener('touchmove', onTouchBubble, { passive: true })"))
        assertTrue(script.contains("window.addEventListener('load', attachWindowBubbleListeners"))
        assertTrue(script.contains("[document.body, document.documentElement]"))
    }

    @Test
    fun downwardScrollWithLiftOffReboundWobbleStaysHiddenAndSuppressesSpuriousVelocity() {
        val controller = ToolbarScrollCollapseController(
            topRevealThresholdPx = 24,
            reversalDeadzonePx = 30f,
            reversalConfirmDistancePx = 42f
        )
        // Case 1: Toolbars already collapsed (1f), user scrolls down 300px, then thumb wobbles 4px down on lift
        controller.setProgress(1f)
        controller.onGestureStart()
        val consumedDown = controller.onDragDelta(
            rawDeltaY = 300f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, consumedDown, 0.001f)

        val wobbleConsumed = controller.onDragDelta(
            rawDeltaY = -4f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, wobbleConsumed, 0.001f)
        assertEquals(1f, controller.collapseProgress, 0.001f)

        // Spurious positive velocity from lift rebound must be sanitized to 0f and stay hidden (1f)
        assertEquals(0f, controller.sanitizeSnapVelocity(velocityY = 260f, minFlingVelocityPxPerSec = 150f), 0.001f)
        assertEquals(
            1f,
            controller.resolveSnapTarget(
                velocityY = 260f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 600,
                scrollRange = 4000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )

        // Case 2: Mid-collapse drag (0f -> 0.67f), 3px lift wobble + spurious positive velocity finishes collapsing
        controller.setProgress(0f)
        controller.onGestureStart()
        controller.onDragDelta(
            rawDeltaY = 120f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        controller.onDragDelta(
            rawDeltaY = -3f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, controller.sanitizeSnapVelocity(velocityY = 220f, minFlingVelocityPxPerSec = 150f), 0.001f)
        assertEquals(
            1f,
            controller.resolveSnapTarget(
                velocityY = 220f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 120,
                scrollRange = 4000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )
    }

    @Test
    fun upwardScrollWithLiftOffReboundWobbleStaysExpanded() {
        val controller = ToolbarScrollCollapseController(
            topRevealThresholdPx = 24,
            reversalDeadzonePx = 30f,
            reversalConfirmDistancePx = 42f
        )
        controller.setProgress(0f)
        controller.onGestureStart()

        // Drag finger down 250px (scrolling up the page), then wobble 5px up before lifting
        controller.onDragDelta(
            rawDeltaY = -250f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        val wobbleConsumed = controller.onDragDelta(
            rawDeltaY = 5f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, wobbleConsumed, 0.001f)
        assertEquals(0f, controller.collapseProgress, 0.001f)
        assertEquals(0f, controller.sanitizeSnapVelocity(velocityY = -240f, minFlingVelocityPxPerSec = 150f), 0.001f)
        assertEquals(
            0f,
            controller.resolveSnapTarget(
                velocityY = -240f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 900,
                scrollRange = 4000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )
    }

    @Test
    fun midGestureDeliberateReversalPastThresholdRevealsAndSnapsOpen() {
        val controller = ToolbarScrollCollapseController(
            topRevealThresholdPx = 24,
            reversalDeadzonePx = 30f,
            reversalConfirmDistancePx = 42f
        )
        controller.setProgress(1f)
        controller.onGestureStart()

        // Scroll down 300px, then without lifting drag down 20px (inside 30px deadzone) -> stays 1f
        controller.onDragDelta(
            rawDeltaY = 300f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        val consumedInsideDeadzone = controller.onDragDelta(
            rawDeltaY = -20f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, consumedInsideDeadzone, 0.001f)
        assertEquals(1f, controller.collapseProgress, 0.001f)

        // Continue dragging down another 30px (total reversal 50px -> 20px past deadzone, > 42px confirm)
        val consumedPastDeadzone = controller.onDragDelta(
            rawDeltaY = -30f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(-20f, consumedPastDeadzone, 0.001f)
        assertEquals(160f / 180f, controller.collapseProgress, 0.001f)

        // Subsequent moves while already unlocked track 1:1 without subtracting deadzone again
        val consumedAfterUnlock = controller.onDragDelta(
            rawDeltaY = -20f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(-20f, consumedAfterUnlock, 0.001f)
        assertEquals(140f / 180f, controller.collapseProgress, 0.001f)

        // Downward flick past confirm threshold is preserved and snaps open (0f)
        assertEquals(480f, controller.sanitizeSnapVelocity(velocityY = 480f, minFlingVelocityPxPerSec = 150f), 0.001f)
        assertEquals(
            0f,
            controller.resolveSnapTarget(
                velocityY = 480f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 900,
                scrollRange = 4000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )
    }

    @Test
    fun freshDownwardFlickRevealsResponsivelyWhileWeakDriftNearHiddenStaysHidden() {
        val controller = ToolbarScrollCollapseController(
            topRevealThresholdPx = 24,
            reversalDeadzonePx = 30f,
            reversalConfirmDistancePx = 42f
        )
        controller.setProgress(1f)
        controller.onGestureStart()

        // Fresh downward drag immediately moves 1:1 without reversal deadzone lag
        val consumed = controller.onDragDelta(
            rawDeltaY = -18f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(-18f, consumed, 0.001f)
        assertEquals(0.90f, controller.collapseProgress, 0.001f)

        // Weak downward drift right near hidden (0.90f >= 0.85f) stays hidden (1f)
        assertEquals(
            1f,
            controller.resolveSnapTarget(
                velocityY = 200f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 900,
                scrollRange = 4000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )

        // Decisive downward flick (>= 2.5x minFlingVelocity) snaps open (0f)
        assertEquals(
            0f,
            controller.resolveSnapTarget(
                velocityY = 600f,
                minFlingVelocityPxPerSec = 150f,
                scrollY = 900,
                scrollRange = 4000,
                scrollExtent = 1000,
                minScrollableOverflowPx = 400,
                enabled = true,
                forceExpanded = false
            ),
            0.001f
        )

        // And starting a new gesture resets prior upward scroll tracking cleanly
        controller.setProgress(1f)
        controller.onGestureStart()
        controller.onDragDelta(
            rawDeltaY = 200f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        controller.onGestureStart()
        val freshConsumed = controller.onDragDelta(
            rawDeltaY = -18f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(-18f, freshConsumed, 0.001f)
    }

    @Test
    fun multiReversalInSingleGestureReanchorsDeadzoneAndSuppressesWobble() {
        val controller = ToolbarScrollCollapseController(
            topRevealThresholdPx = 24,
            reversalDeadzonePx = 30f,
            reversalConfirmDistancePx = 42f
        )

        // Case 1: Collapsed -> scroll down 300 -> reverse up 100 -> scroll back down 80 (re-collapses to 1f) -> -5px wobble
        controller.setProgress(1f)
        controller.onGestureStart()
        controller.onDragDelta(300f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        controller.onDragDelta(-100f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        assertTrue(controller.collapseProgress < 0.9f)
        controller.onDragDelta(80f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        assertEquals(1f, controller.collapseProgress, 0.001f)

        val wobbleAfterRecollapse = controller.onDragDelta(
            rawDeltaY = -5f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, wobbleAfterRecollapse, 0.001f)
        assertEquals(1f, controller.collapseProgress, 0.001f)
        assertEquals(0f, controller.sanitizeSnapVelocity(260f, 150f), 0.001f)
        assertEquals(1f, controller.resolveSnapTarget(260f, 150f, 900, 4000, 1000, 400, true, false), 0.001f)

        // Case 2: Collapsed -> scroll down 300 -> reverse up 230 (fully reveals 0f while net delta > 0) -> +5px wobble
        controller.setProgress(1f)
        controller.onGestureStart()
        controller.onDragDelta(300f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        controller.onDragDelta(-230f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        assertEquals(0f, controller.collapseProgress, 0.001f)

        val wobbleAfterFullReveal = controller.onDragDelta(
            rawDeltaY = 5f,
            travelDistancePx = 180f,
            scrollRange = 4000,
            scrollExtent = 1000,
            minScrollableOverflowPx = 400,
            enabled = true,
            forceExpanded = false
        )
        assertEquals(0f, wobbleAfterFullReveal, 0.001f)
        assertEquals(0f, controller.collapseProgress, 0.001f)
        assertEquals(0f, controller.sanitizeSnapVelocity(-240f, 150f), 0.001f)
        assertEquals(0f, controller.resolveSnapTarget(-240f, 150f, 900, 4000, 1000, 400, true, false), 0.001f)

        // Case 3: Mid-travel reversal back and forth preserves real downward fling and suppresses wobble
        controller.setProgress(0.90f)
        controller.onGestureStart()
        controller.onDragDelta(-10f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        controller.onDragDelta(30f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        assertEquals(1f, controller.collapseProgress, 0.001f)
        // Downward-scroll fling in the final direction is preserved
        assertEquals(-200f, controller.sanitizeSnapVelocity(-200f, 150f), 0.001f)
        // Lift-off rebound wobble in the opposite direction is suppressed
        controller.onDragDelta(-4f, 180f, 4000, 1000, 400, enabled = true, forceExpanded = false)
        assertEquals(0f, controller.sanitizeSnapVelocity(220f, 150f), 0.001f)
    }

    @Test
    fun zeroChromeHeightsKeepWebViewUntranslatedAndFullViewportAcrossCollapse() {
        for (progress in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
            assertEquals(
                0f,
                computeWebViewTranslationYPx(
                    topBarHeightPx = 0,
                    bottomBarHeightPx = 0,
                    collapseProgress = progress
                ),
                0.0001f
            )
            assertEquals(
                ViewportHeightMode.FULL,
                resolveViewportHeightMode(
                    topBarHeightPx = 0,
                    bottomBarHeightPx = 0,
                    collapseProgress = progress,
                    expandedViewport = progress > 0f,
                    keepFullViewportAtRest = true
                )
            )
            assertEquals(
                ViewportHeightMode.FULL,
                resolveViewportHeightMode(
                    topBarHeightPx = 0,
                    bottomBarHeightPx = 0,
                    collapseProgress = progress,
                    expandedViewport = true
                )
            )
        }
    }
}
