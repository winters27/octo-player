package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The queue's edits give a first value with no write at all, once Room's
// observer is in place, so a removal written before watching started is
// still asked about.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class QueueEditsFirstValueTest {
    private val rig = QueueRig()

    @After
    fun close() = rig.close()

    // Fails with `emitInitialState = false`: Room then keeps the tables'
    // state as its silent baseline, no write comes, and the bounded wait
    // ends with nothing.
    @Test
    fun theQueueEditsGiveAFirstValueWithNoWrite() {
        rig.settle()
        val first = rig.run { withTimeoutOrNull(5_000) { rig.window.edits.first() } }
        assertNotNull("the queue's edits gave nothing with no write", first)
    }
}
