// The scrubber for a device being controlled: a click goes nowhere while the song's length is
// unknown, so it never starts the song over there, and its total stays blank instead of "0:00".
package app.winters.octo.desktop.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteScrubTest {
    @Test
    fun anUnknownLengthSendsNoSeekAndShowsNoTotal() {
        assertNull(remoteSeekTarget(0.6f, 0))
        assertNull(remoteSeekTarget(0f, -1))
        assertEquals("", remoteTotalText(0))
    }

    @Test
    fun aKnownLengthSeeksWithinTheSong() {
        assertEquals(120_000L, remoteSeekTarget(0.5f, 240_000))
        assertEquals(240_000L, remoteSeekTarget(1.4f, 240_000))
        assertEquals("4:00", remoteTotalText(240_000))
    }
}
