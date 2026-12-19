// What opens from the player bar sits clear of it: a pop-up from a bar button floats 8 px above
// the bar's top edge instead of over its rim, and a notice moves so its middle meets the bar's.
package app.winters.octo.desktop.ui

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import app.winters.octo.design.clearOfBar
import app.winters.octo.design.placePopupAt
import org.junit.Assert.assertEquals
import org.junit.Test

class BarPlacementTest {
    private val window = IntSize(1600, 1000)
    private val bar = IntRect(602, 904, 1240, 984)
    private val button = IntRect(1150, 924, 1182, 956)
    private val menu = IntSize(340, 300)

    @Test
    fun aBarPopupFloatsEightPixelsAboveTheBarsTopEdge() {
        val placed = placePopupAt(null, button.clearOfBar(bar), menu, window, margin = 10, gap = 8)
        assertEquals(bar.top - 8, placed.y + menu.height)
        val before = placePopupAt(null, button, menu, window, margin = 10, gap = 6)
        assertEquals("from the button alone it sat on the rim", button.top - 6, before.y + menu.height)
    }

    @Test
    fun aControlOutsideAnyBarKeepsItsOwnBounds() {
        assertEquals(button, button.clearOfBar(null))
        assertEquals(button, button.clearOfBar(IntRect.Zero))
    }

    @Test
    fun aNoticeMovesToTheBarsMiddleWithinItsRoom() {
        assertEquals(121, noticeShift(barCenterX = 921, windowWidth = 1600, roomWidth = 1552, noticeWidth = 268))
        assertEquals("never past its room", 100, noticeShift(barCenterX = 1500, windowWidth = 1600, roomWidth = 1000, noticeWidth = 800))
        assertEquals(0, noticeShift(barCenterX = 800, windowWidth = 1600, roomWidth = 1552, noticeWidth = 268))
    }
}
