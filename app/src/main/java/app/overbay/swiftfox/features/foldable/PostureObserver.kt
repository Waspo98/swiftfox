package app.overbay.swiftfox.features.foldable

import android.app.Activity
import android.content.pm.PackageManager
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowLayoutInfo
import androidx.window.layout.WindowMetricsCalculator
import app.overbay.swiftfox.data.prefs.DevicePosture
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf

data class FoldableWindowState(
    val posture: DevicePosture = DevicePosture.FOLDED,
    val windowWidthDp: Int = 412,
    val windowHeightDp: Int = 915,
    val isInMultiWindowMode: Boolean = false,
    val supportsLargeDisplay: Boolean = false
)

object PostureObserver {

    internal fun classifyWindowState(
        widthDp: Int,
        heightDp: Int,
        isVerticalHingeActive: Boolean,
        isInMultiWindowMode: Boolean,
        hasHingeSensorFeature: Boolean = false,
        hasFoldingFeature: Boolean = false,
        smallestScreenWidthDp: Int = minOf(widthDp.coerceAtLeast(0), heightDp.coerceAtLeast(0))
    ): FoldableWindowState {
        val safeWidthDp = widthDp.coerceAtLeast(0)
        val safeHeightDp = heightDp.coerceAtLeast(0)
        val smallestWidthDp = minOf(safeWidthDp, safeHeightDp)

        val isVerticalHingeUnfolded = isVerticalHingeActive &&
            safeWidthDp >= 600 &&
            safeHeightDp >= 480

        // Require smallestWidthDp >= 600 or an active wide+tall vertical-hinge book/flat layout so
        // clamshell flip foldables, rotated cover screens, and compact-height split panes stay FOLDED.
        val isUnfolded = smallestWidthDp >= 600 || isVerticalHingeUnfolded
        val isLargeLandscape = safeWidthDp >= 600 && safeHeightDp >= 480
        val supportsLargeDisplay = isUnfolded ||
            hasHingeSensorFeature ||
            hasFoldingFeature ||
            smallestScreenWidthDp >= 600 ||
            isLargeLandscape

        return FoldableWindowState(
            posture = if (isUnfolded) DevicePosture.UNFOLDED else DevicePosture.FOLDED,
            windowWidthDp = safeWidthDp,
            windowHeightDp = safeHeightDp,
            isInMultiWindowMode = isInMultiWindowMode,
            supportsLargeDisplay = supportsLargeDisplay
        )
    }

    fun computeCurrentState(
        activity: Activity,
        layoutInfo: WindowLayoutInfo? = null
    ): FoldableWindowState {
        val metrics = WindowMetricsCalculator.getOrCreate()
            .computeCurrentWindowMetrics(activity)
        val density = activity.resources.displayMetrics.density.coerceAtLeast(0.5f)
        val widthDp = (metrics.bounds.width() / density).toInt()
        val heightDp = (metrics.bounds.height() / density).toInt()

        val foldingFeature = layoutInfo?.displayFeatures
            ?.filterIsInstance<FoldingFeature>()
            ?.firstOrNull()

        val isVerticalHingeActive = foldingFeature != null &&
            foldingFeature.orientation == FoldingFeature.Orientation.VERTICAL &&
            (foldingFeature.state == FoldingFeature.State.FLAT ||
                foldingFeature.state == FoldingFeature.State.HALF_OPENED)
        val hasHingeSensorFeature = runCatching {
            activity.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE)
        }.getOrDefault(false)
        val hasFoldingFeature = foldingFeature != null
        val smallestScreenWidthDp = activity.resources.configuration.smallestScreenWidthDp
            .takeIf { it > 0 } ?: minOf(widthDp, heightDp)

        return classifyWindowState(
            widthDp = widthDp,
            heightDp = heightDp,
            isVerticalHingeActive = isVerticalHingeActive,
            isInMultiWindowMode = activity.isInMultiWindowMode,
            hasHingeSensorFeature = hasHingeSensorFeature,
            hasFoldingFeature = hasFoldingFeature,
            smallestScreenWidthDp = smallestScreenWidthDp
        )
    }

    fun observe(
        activity: Activity,
        configChanges: Flow<Int> = flowOf(0)
    ): Flow<FoldableWindowState> {
        return combine(
            WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity),
            configChanges
        ) { layoutInfo, _ ->
            computeCurrentState(activity, layoutInfo)
        }.distinctUntilChanged()
    }
}
