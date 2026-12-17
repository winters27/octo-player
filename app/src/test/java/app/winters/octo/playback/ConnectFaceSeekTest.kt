// A seek through the phone's player while another device is controlled: nothing is sent while the
// song there has no known length, so a drag or a lock screen scrub never starts it over.
package app.winters.octo.playback

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectFaceSeekTest {
    @Test
    fun anUnknownLengthSendsNoSeek() {
        assertNull(remoteSeekTarget(0, 0))
        assertNull(remoteSeekTarget(42_000, 0))
        assertNull(remoteSeekTarget(C.TIME_UNSET, 200_000))
    }

    @Test
    fun aKnownLengthSeeksInsideTheSong() {
        assertEquals(42_000L, remoteSeekTarget(42_000, 200_000))
        assertEquals(200_000L, remoteSeekTarget(260_000, 200_000))
    }
}
