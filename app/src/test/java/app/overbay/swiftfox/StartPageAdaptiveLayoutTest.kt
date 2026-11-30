package app.overbay.swiftfox

import app.overbay.swiftfox.ui.browser.resolveJumpBackInColumns
import app.overbay.swiftfox.ui.browser.resolveStartPageTileColumns
import org.junit.Assert.assertEquals
import org.junit.Test

class StartPageAdaptiveLayoutTest {

    @Test
    fun tileColumnsAdaptToAvailablePaneWidth() {
        assertEquals(3, resolveStartPageTileColumns(280))
        assertEquals(3, resolveStartPageTileColumns(339))
        assertEquals(4, resolveStartPageTileColumns(340))
        assertEquals(4, resolveStartPageTileColumns(412))
        assertEquals(4, resolveStartPageTileColumns(539))
        assertEquals(5, resolveStartPageTileColumns(540))
        assertEquals(5, resolveStartPageTileColumns(720))
    }

    @Test
    fun jumpBackInColumnsAdaptToAvailablePaneWidth() {
        assertEquals(1, resolveJumpBackInColumns(280))
        assertEquals(1, resolveJumpBackInColumns(319))
        assertEquals(2, resolveJumpBackInColumns(320))
        assertEquals(2, resolveJumpBackInColumns(412))
        assertEquals(2, resolveJumpBackInColumns(599))
        assertEquals(3, resolveJumpBackInColumns(600))
        assertEquals(3, resolveJumpBackInColumns(720))
    }
}
