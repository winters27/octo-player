package app.winters.octo.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.winters.octo.ui.imports.BRAND_MARKS
import app.winters.octo.ui.imports.BRAND_MARK_BOX
import app.winters.octo.ui.imports.IMPORT_SERVICE_IDS
import app.winters.octo.ui.imports.MarkFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrandMarkTest {
    @Test
    fun aMarkKeepsItsOwnColoursAndInkFollowsTheTheme() {
        val ink = Color(0xFF151517)
        assertEquals(Color(0xFFFA243C), markColor(MarkFill.Brand("#FA243C"), ink))
        assertEquals(Color(0xFF1DB954), markColor(MarkFill.Brand("1DB954"), ink))
        assertEquals(Color.White, markColor(MarkFill.White, ink))
        assertEquals(ink, markColor(MarkFill.Ink, ink))
    }

    @Test
    fun everyServiceTileHasAMarkThatDraws() {
        IMPORT_SERVICE_IDS.forEach { id -> assertTrue("$id has a mark", id in BRAND_MARKS) }
        BRAND_MARKS.values.forEach { mark ->
            val vector = brandVector(mark, Color.Black)
            assertEquals(BRAND_MARK_BOX, vector.viewportWidth)
            assertEquals(MARK_SIDE, vector.defaultWidth)
            assertEquals(mark.layers.size, vector.root.size)
        }
        assertEquals(32.dp, brandVector(BRAND_MARKS.values.first(), Color.Black, 32.dp).defaultHeight)
    }
}
