package app.winters.octo.ui.settings

import android.content.Context
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.AppLook
import app.winters.octo.theme.MATERIAL_LOOK
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.ThemeStore
import app.winters.octo.theme.resolvePalette
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(org.robolectric.RobolectricTestRunner::class)
@Config(qualifiers = "w320dp-h900dp")
class ThemePickerTest {
    @Before
    fun startEmpty() {
        ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("octo_theme", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private data class LaidOutNames(
        val themes: Map<ThemeChoice, TextLayoutResult>,
        val material: TextLayoutResult?,
    )

    // Draws the picker on a 320 dp wide screen at `fontScale` and returns
    // how each theme's name was laid out, with the theme or Material look showing as given.
    private fun laidOut(fontScale: Float, showing: ThemeChoice, materialSelected: Boolean = false): LaidOutNames {
        RuntimeEnvironment.setFontScale(fontScale)
        val store = ThemeStore(ApplicationProvider.getApplicationContext())
        store.pick(showing)
        if (materialSelected) store.pickLook(AppLook.Material)
        val names = mutableMapOf<ThemeChoice, TextLayoutResult>()
        var materialLayout: TextLayoutResult? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            ProvideOctoTheme(resolvePalette(showing, AccentChoice.Octo, null, false)) {
                ThemePicker(
                    store = store,
                    deviceDark = true,
                    onNameLayout = { theme, layout -> names[theme] = layout },
                    onMaterialNameLayout = { layout -> materialLayout = layout },
                )
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        return LaidOutNames(names, materialLayout)
    }

    private fun assertEveryNameFullyDrawn(fontScale: Float) {
        try {
            val cases = ThemeChoice.entries.map { it to false } +
                if (AppLook.materialOffered) listOf(ThemeChoice.Octo to true) else emptyList()
            for ((showing, materialSelected) in cases) {
                val (names, material) = laidOut(fontScale, showing, materialSelected)
                val stateLabel = if (materialSelected) MATERIAL_LOOK else showing.label
                assertEquals("every theme has a card", ThemeChoice.entries.toSet(), names.keys)
                for ((theme, layout) in names) {
                    val label = "${theme.label} at $fontScale showing $stateLabel"
                    assertEquals("$label fits on one line", 1, layout.lineCount)
                    assertFalse("$label overflows its height", layout.didOverflowHeight)
                    assertFalse("$label overflows its width", layout.didOverflowWidth)
                    assertEquals("$label is drawn whole", theme.label.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = false))
                }
                if (AppLook.materialOffered) {
                    val layout = requireNotNull(material) { "Material You card laid out" }
                    val label = "$MATERIAL_LOOK at $fontScale showing $stateLabel"
                    assertEquals("$label fits on one line", 1, layout.lineCount)
                    assertFalse("$label overflows its height", layout.didOverflowHeight)
                    assertFalse("$label overflows its width", layout.didOverflowWidth)
                    assertEquals("$label is drawn whole", MATERIAL_LOOK.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = false))
                }
            }
        } finally {
            RuntimeEnvironment.setFontScale(1.0f)
        }
    }

    @Test
    fun everyNameIsFullyDrawnAtNormalTextSize() = assertEveryNameFullyDrawn(1.0f)

    @Test
    fun everyNameIsFullyDrawnAtTwiceTheTextSize() = assertEveryNameFullyDrawn(2.0f)

    @Test
    fun everyRussianNameIsFullyDrawnAtNormalAndTwiceTextSize() {
        try {
            OctoStrings.setLocale(OctoLocale.Ru)
            assertEveryNameFullyDrawn(1.0f)
            assertEveryNameFullyDrawn(2.0f)
        } finally {
            OctoStrings.setLocale(OctoLocale.En)
        }
    }
}
