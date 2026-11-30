package app.overbay.swiftfox

import app.overbay.swiftfox.data.prefs.DevicePosture
import app.overbay.swiftfox.features.foldable.PostureObserver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PostureObserverTest {

    @Test
    fun foldedPhonePortraitAndLandscapeStayFolded() {
        val portrait = PostureObserver.classifyWindowState(
            widthDp = 412,
            heightDp = 915,
            isVerticalHingeActive = false,
            isInMultiWindowMode = false
        )
        assertEquals(DevicePosture.FOLDED, portrait.posture)
        assertEquals(412, portrait.windowWidthDp)
        assertEquals(915, portrait.windowHeightDp)
        assertFalse(portrait.isInMultiWindowMode)

        val landscape = PostureObserver.classifyWindowState(
            widthDp = 915,
            heightDp = 412,
            isVerticalHingeActive = false,
            isInMultiWindowMode = false
        )
        assertEquals(DevicePosture.FOLDED, landscape.posture)
        assertEquals(915, landscape.windowWidthDp)
        assertEquals(412, landscape.windowHeightDp)
    }

    @Test
    fun unfoldedFullscreenIsUnfolded() {
        val unfolded = PostureObserver.classifyWindowState(
            widthDp = 840,
            heightDp = 760,
            isVerticalHingeActive = true,
            isInMultiWindowMode = false
        )
        assertEquals(DevicePosture.UNFOLDED, unfolded.posture)
        assertFalse(unfolded.isInMultiWindowMode)
    }

    @Test
    fun unfoldedSideBySideSplitScreenClassifiesAsFolded() {
        val splitPane = PostureObserver.classifyWindowState(
            widthDp = 415,
            heightDp = 760,
            isVerticalHingeActive = false,
            isInMultiWindowMode = true
        )
        assertEquals(DevicePosture.FOLDED, splitPane.posture)
        assertTrue(splitPane.isInMultiWindowMode)
    }

    @Test
    fun compactHeightTopBottomSplitWithVerticalHingeStaysFolded() {
        val topBottomSplit = PostureObserver.classifyWindowState(
            widthDp = 840,
            heightDp = 375,
            isVerticalHingeActive = true,
            isInMultiWindowMode = true
        )
        assertEquals(DevicePosture.FOLDED, topBottomSplit.posture)
        assertTrue(topBottomSplit.isInMultiWindowMode)
    }

    @Test
    fun tallWideVerticalHingeBookModeIsUnfolded() {
        val bookMode = PostureObserver.classifyWindowState(
            widthDp = 680,
            heightDp = 540,
            isVerticalHingeActive = true,
            isInMultiWindowMode = false
        )
        assertEquals(DevicePosture.UNFOLDED, bookMode.posture)
    }
}
