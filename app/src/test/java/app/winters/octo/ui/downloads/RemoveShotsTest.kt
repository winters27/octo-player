package app.winters.octo.ui.downloads

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import app.winters.octo.design.OctoColors
import app.winters.octo.design.ProvideOctoTheme
import app.winters.octo.subsonic.Acquisition
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.theme.AccentChoice
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.resolvePalette
import java.io.File
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

// The Remove states a unit run can draw: the action line with Keep anyway
// and Remove, Remove alone, a refusal under it, and the question for a song,
// an album holding one track and one holding several, in every theme.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h2000dp-mdpi")
class RemoveShotsTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private fun row(title: String, album: String? = null, kind: String = "download", held: Int? = null) =
        rowOf(Acquisition(id = "a", title = title, album = album, state = "searching", key = "s:a", kind = kind, heldTracks = held, removable = true))

    private fun save(name: String) {
        val file = File("build/shots/downloads/$name.png").apply { parentFile.mkdirs() }
        file.outputStream().use { ui.compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // Draws `content` once in every theme, stacked one above the next, and
    // saves the picture. Compose's test rule takes one setContent per test,
    // so each state is its own test.
    private fun draw(name: String, content: @Composable () -> Unit) {
        assumeTrue(System.getenv("OCTO_SHOTS") == "1")
        ui.compose.setContent {
            Column(Modifier.fillMaxWidth()) {
                for (theme in ThemeChoice.entries) {
                    ProvideOctoTheme(resolvePalette(theme, AccentChoice.Octo, null, false)) {
                        Column(Modifier.fillMaxWidth().background(OctoColors.Background).padding(vertical = 12.dp)) { content() }
                    }
                }
            }
        }
        ui.compose.waitForIdle()
        save("remove-$name")
    }

    @Test
    fun drawKeepAndRemove() = draw("1-keep-and-remove") { DownloadActionsLine("Keep anyway", null, "Remove", null, {}, {}) }

    @Test
    fun drawRemoveAlone() = draw("2-remove-alone") { DownloadActionsLine(null, null, "Remove", null, {}, {}) }

    @Test
    fun drawRefused() = draw("3-refused") { DownloadActionsLine(null, null, "Remove", "Sign in with a username to remove a download", {}, {}) }

    @Test
    fun drawQuestionSong() = draw("4-question-song") { RemoveQuestion(removeWords(row("Help!", "Help!")), {}, {}) }

    @Test
    fun drawQuestionAlbumOne() = draw("5-question-album-one") { RemoveQuestion(removeWords(row("Rubber Soul", "Rubber Soul", "album", held = 1)), {}, {}) }

    @Test
    fun drawQuestionAlbumSeveral() = draw("6-question-album-several") { RemoveQuestion(removeWords(row("Rubber Soul", "Rubber Soul", "album", held = 3)), {}, {}) }
}
