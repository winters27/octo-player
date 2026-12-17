package app.winters.octo.ui.imports

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// A song from the web the server is told to wait on (429 with Retry-After in seconds): the player
// says when it tries again, in a minute up to 60 seconds and else in whole minutes rounded up.
class PlayFromWebTest {
    @Test
    fun retryAfterIsWholeSecondsUpToFifteenMinutes() {
        assertEquals(60, retryAfterSeconds("60"))
        assertEquals(900, retryAfterSeconds(" 3600 "))
        assertNull(retryAfterSeconds("0"))
        assertNull(retryAfterSeconds("Wed, 21 Oct 2026 07:28:00 GMT"))
        assertNull(retryAfterSeconds(null))
    }

    @Test
    fun theWaitReadsInMinutes() {
        assertEquals("Songs from the web are paused for now. Octo tries again in a minute.", webRateLimitWords(45))
        assertEquals("Songs from the web are paused for now. Octo tries again in a minute.", webRateLimitWords(60))
        assertEquals("Songs from the web are paused for now. Octo tries again in 2 minutes.", webRateLimitWords(61))
        assertEquals("Songs from the web are paused for now. Octo tries again in 15 minutes.", webRateLimitWords(900))
        assertEquals("Skipped Angel. It couldn't play from the web.", webSkipWords("Angel"))
    }
}
