package app.winters.octo.desktop.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.a11y.name
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

// The player bar's seek line is on screen before anything plays and stays
// there from song to song, so a seek must use the length of the song playing
// now, not the length (none at first) it was first drawn with.
@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class SeekBarTest {
    @get:Rule val folder = TemporaryFolder()

    @Test(timeout = 180_000)
    fun seekingUsesTheLengthOfTheSongPlayingNow() {
        A11yScene(folder.root).use { s ->
            assertTrue("the line is there with nothing playing", s.app.player.state.value.durationMs == 0L && line(s) != null)
            val songs = s.app.library!!.index!!.songs
            for (id in listOf("s1", "s2")) {
                val song = songs.first { it.id == id }
                val length = song.duration * 1000L
                s.onUi { s.app.player.play(listOf(song)) }
                s.render(4)

                drag(s, from = 0.1f, to = 0.5f)
                near("a drag in $id", length / 2, s.app.player.positionMs())

                click(s, 0.25f)
                near("a click in $id", length / 4, s.app.player.positionMs())

                // As a screen reader sets it.
                val node = s.nodes().first { it.name() == "Song position" }
                s.onUi { node.config[SemanticsActions.SetProgress].action!!.invoke(0.75f) }
                near("a set value in $id", length * 3 / 4, s.app.player.positionMs())
            }
        }
    }

    // The song plays on while the window is drawn, so a little later is fine.
    private fun near(what: String, wanted: Long, at: Long) = assertTrue("$what: wanted $wanted, was at $at", at in wanted - 3_000..wanted + 15_000)

    private fun line(s: A11yScene): Rect? = s.nodes().firstOrNull { it.name() == "Song position" }?.boundsInRoot

    private fun at(s: A11yScene, fraction: Float): Offset = line(s)!!.let { Offset(it.left + it.width * fraction, it.center.y) }

    private val pressed = PointerButtons(isPrimaryPressed = true)

    private fun drag(s: A11yScene, from: Float, to: Float) {
        val places = (0..8).map { at(s, from + (to - from) * it / 8) }
        s.onUi {
            s.scene.sendPointerEvent(PointerEventType.Move, places.first())
            s.scene.sendPointerEvent(PointerEventType.Press, places.first(), buttons = pressed)
            places.drop(1).forEach { s.scene.sendPointerEvent(PointerEventType.Move, it, buttons = pressed) }
            s.scene.sendPointerEvent(PointerEventType.Release, places.last())
        }
        s.render(4)
    }

    private fun click(s: A11yScene, fraction: Float) {
        val place = at(s, fraction)
        s.onUi {
            s.scene.sendPointerEvent(PointerEventType.Move, place)
            s.scene.sendPointerEvent(PointerEventType.Press, place, buttons = pressed)
            s.scene.sendPointerEvent(PointerEventType.Release, place)
        }
        s.render(4)
    }
}
