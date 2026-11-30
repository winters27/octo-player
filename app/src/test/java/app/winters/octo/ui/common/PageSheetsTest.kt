package app.winters.octo.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import app.winters.octo.design.GlassSheet
import app.winters.octo.design.LocalPageSheets
import app.winters.octo.testing.RobolectricComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// A page's open sheets are counted while they are open, so what floats over
// the pages steps aside: each sheet once, let go as it closes or its page
// goes.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-mdpi")
class PageSheetsTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val open = mutableIntStateOf(0)
    private val first = mutableStateOf(false)
    private val second = mutableStateOf(false)
    private val page = mutableStateOf(true)

    private fun settled(change: () -> Unit): Int {
        change()
        ui.compose.waitForIdle()
        return open.intValue
    }

    @Test
    fun everyOpenSheetOfAPageCountsOnceUntilItClosesOrItsPageGoes() {
        ui.compose.setContent {
            CompositionLocalProvider(LocalPageSheets provides open) {
                if (page.value) {
                    Box(Modifier.fillMaxSize()) {
                        GlassSheet(first.value, onDismiss = { first.value = false }) { Box(Modifier) }
                        GlassSheet(second.value, onDismiss = { second.value = false }) { Box(Modifier) }
                    }
                }
            }
        }
        assertEquals("none open", 0, settled { })
        assertEquals("one open", 1, settled { first.value = true })
        assertEquals("two open", 2, settled { second.value = true })
        assertEquals("one closed", 1, settled { first.value = false })
        assertEquals("the page gone", 0, settled { page.value = false })
    }
}
