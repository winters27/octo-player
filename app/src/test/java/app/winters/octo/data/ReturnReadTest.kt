package app.winters.octo.data

import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.RETURN_READ_GAP_MS
import app.winters.octo.server.ReturnReads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Coming back to the app reads the server's extensions again: only while
// signed in, at most once a minute, a check while signing in never holding
// back the next.
class ReturnReadTest {
    @Test
    fun aCheckWhileSigningInSendsNothingAndHoldsNothingBack() {
        val reads = ReturnReads()
        assertFalse(returnReadSent(signedIn = false, reads, nowMs = 1_000))
        assertTrue(returnReadSent(signedIn = true, reads, nowMs = 1_000))
    }

    @Test
    fun aReadIsSentAtMostOnceAMinute() {
        val reads = ReturnReads()
        assertTrue(returnReadSent(signedIn = true, reads, nowMs = 0))
        assertFalse(returnReadSent(signedIn = true, reads, nowMs = RETURN_READ_GAP_MS - 1))
        assertTrue(returnReadSent(signedIn = true, reads, nowMs = RETURN_READ_GAP_MS))
    }

    @Test
    fun noServerReadsAsAnOlderServer() {
        assertEquals(OutsideMusic.Unreported, SessionState.Loading.outsideMusic)
    }
}
