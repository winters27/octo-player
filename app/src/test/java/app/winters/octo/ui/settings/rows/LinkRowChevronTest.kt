package app.winters.octo.ui.settings.rows

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.test.onAllNodesWithTag
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.design.material.MaterialAwareTheme
import app.winters.octo.design.material.MaterialKit
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A row that opens a page or a sheet ends in a chevron in both looks, and a
// row that acts where it is, reads a value or flips a switch has none: a
// first-timer can tell "Home sections" opens a page in the Material look too.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h914dp-xxhdpi")
class LinkRowChevronTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private fun chevrons() = ui.compose.onAllNodesWithTag(ROW_CHEVRON_TAG, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun rows(kit: MaterialKit?) {
        val palette = kit?.palette ?: resolvePalette(ThemeChoice.Octo, AccentChoice.Octo, null, false)
        ui.compose.setContent {
            ProvideOctoTheme(palette, kit) {
                MaterialAwareTheme {
                    PageLocals {
                        Column {
                            ActionRow(null, onClick = {}, title = "Opens a page")
                            ChoiceRow(null, value = "One", onClick = {}, title = "Opens a sheet", answers = listOf("One", "Two"))
                            ActionRow(null, onClick = {}, title = "Acts here", chevron = false)
                            ActionRow(null, onClick = {}, title = "Reads", trailing = "Read", chevron = false)
                            SwitchRow(null, checked = true, onChange = {}, title = "Flips")
                            InfoRow(null, value = "1.18.0", title = "Version")
                        }
                    }
                }
            }
        }
        ui.compose.waitForIdle()
    }

    @Test
    fun materialLookMarksOnlyTheRowsThatOpenSomething() {
        rows(MaterialKit(darkColorScheme(), light = false))
        assertEquals(2, chevrons())
    }

    @Test
    fun octoLookKeepsItsChevronsOnTheSameRows() {
        rows(null)
        assertEquals(2, chevrons())
    }
}
