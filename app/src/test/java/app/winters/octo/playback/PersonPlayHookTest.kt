// The person-play hook at the queue's own seam: a list the app plays (the path every Play in the
// app, the widget and a voice request takes) tells Octo Connect a person started it, and a list
// another device asked this phone to play does not.
package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import app.winters.octo.discovery.libraryTrack
import app.winters.octo.discovery.putLibrary
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class PersonPlayHookTest {
    private val rig = ServerStartRig(mapOf("srv1" to Song("srv1", title = "One", artist = "Artist")))

    @After
    fun close() = rig.close()

    @Test
    fun personPlayHookRunsFromARealUiPlay() {
        rig.db.putLibrary(listOf(libraryTrack("t1", "One", "Artist"))) { "srv1" }
        var heard = 0
        rig.window.personPlayed = { heard += 1 }
        var answer: PlayAnswer? = null
        rig.scope.launch { answer = rig.window.play(PlayRequest(ListSpec.Ids(listOf("t1")))) }
        rig.until("the app's play answers") { answer != null }
        assertTrue(answer!!.started)
        assertEquals("the app's play is a person's", 1, heard)

        answer = null
        rig.scope.launch { answer = rig.window.play(PlayRequest(ListSpec.Ids(listOf("t1"))), explicit = false) }
        rig.until("the asked-for play answers") { answer != null }
        assertEquals("a play another device asked for is not", 1, heard)
    }

    @Test
    fun widgetPlayWithASongLoadedPlaysItAtOnce() = kotlinx.coroutines.runBlocking {
        var asked = 0
        val ask: suspend () -> Boolean = {
            asked += 1
            true
        }
        assertEquals(false, widgetTakesElsewhere(resume = true, loaded = true, holdPromise = {}, systemResume = ask))
        assertEquals(false, widgetTakesElsewhere(resume = false, loaded = false, holdPromise = {}, systemResume = ask))
        assertEquals("a loaded song or another button never waits on Connect", 0, asked)
        assertEquals(true, widgetTakesElsewhere(resume = true, loaded = false, holdPromise = {}, systemResume = ask))
        assertEquals(1, asked)
    }

    @Test
    fun widgetPlayKeepsTheForegroundPromiseBeforeItWaits() = kotlinx.coroutines.runBlocking {
        val steps = mutableListOf<String>()
        widgetTakesElsewhere(resume = true, loaded = false, holdPromise = { steps += "foreground" }, systemResume = {
            steps += "wait"
            false
        })
        assertEquals("the notification is up before the wait for Connect starts", listOf("foreground", "wait"), steps)
        steps.clear()
        widgetTakesElsewhere(resume = true, loaded = true, holdPromise = { steps += "foreground" }, systemResume = { true })
        assertEquals("nothing to wait for, nothing posted early", emptyList<String>(), steps)
    }
}
