package app.winters.octo.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// The playback service gives and takes back car cover grants only through
// CarArtGrants: none of its own, none taken back as it starts, all as it
// ends. Reads the sources, as the project's other source checks do.
class CarArtGrantsSourceTest {
    private fun source(path: String) = File("src/main/java/app/winters/octo/$path").readText()

    // The text from `start` up to the next `end` after it.
    private fun between(text: String, start: String, end: String): String {
        val from = text.indexOf(start)
        assertTrue("no $start", from >= 0)
        val to = text.indexOf(end, from + start.length)
        assertTrue("no $end after $start", to > from)
        return text.substring(from, to)
    }

    @Test
    fun theServiceGrantsOnlyThroughCarArtGrants() {
        val service = source("playback/OctoPlaybackService.kt")
        assertFalse("the service grants by itself", service.contains("grantUriPermission("))
        assertFalse("the service takes back by itself", service.contains("revokeUriPermission("))
        assertFalse("the car library still grants", source("playback/CarLibrary.kt").contains("grantUriPermission("))
        assertTrue(service.contains("private val grants = CarArtGrants.of(this)"))
        assertEquals(3, Regex("""grants\.grant\(browser\.packageName, car\.artworkUris\(""").findAll(service).count())
    }

    @Test
    fun startingTakesBackNothingAndEndingTakesBackEverything() {
        val service = source("playback/OctoPlaybackService.kt")
        val start = between(service, "override fun onCreate()", "override fun onGetSession(")
        assertFalse("starting takes grants back", start.contains("grants.close()") || start.contains("revoke"))
        val end = between(service, "override fun onDestroy()", "private fun showButtons(")
        assertTrue("ending keeps the grants", end.contains("grants.close()"))
    }

    @Test
    fun queueCoverGrantsStayCappedAtQueueWindow() {
        val service = source("playback/OctoPlaybackService.kt")
        val body = between(service, "private fun playingArtUris(): List<Uri>", "private fun grantArtNow(")
        assertTrue("playingArtUris must cap at QUEUE_WINDOW", body.contains("QUEUE_WINDOW"))
        assertFalse("playingArtUris must not fill MAX_PER_PACKAGE", body.contains("MAX_PER_PACKAGE"))
    }
}
