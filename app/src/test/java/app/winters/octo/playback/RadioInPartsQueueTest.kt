package app.winters.octo.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// A radio whose server answers in two parts: the first part's songs join the
// queue after the seed while the rest is still on its way, the rest follows
// them in its own order, and a new play stops the wait for the rest.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class RadioInPartsQueueTest {
    private var queue: QueueRig? = null

    @After
    fun close() {
        queue?.close()
    }

    private fun rig(): QueueRig = QueueRig(random = java.util.Random(5)).also { queue = it }

    private fun ids(range: IntRange) = range.map { "s$it" }

    @Test
    fun theFirstPartJoinsBeforeTheRestAndTheRestFollowsItInOrder() {
        val rig = rig()
        rig.db.songs(60)
        val rest = CompletableDeferred<List<String>>()
        rig.builds.poolInParts = { _, _, _, before, first ->
            assertEquals(listOf("s5"), before)
            first(ids(10..19) + "s5")
            rest.await()
        }
        rig.play(PlayRequest(ListSpec.Radio("s5", "s5 radio")))
        rig.until("the first part is in the queue") { rig.songs() == listOf("s5") + ids(10..19) }
        assertTrue(rig.window.building.value.isNotEmpty())
        rest.complete(ids(20..29) + "s12")
        rig.joined()
        assertEquals(listOf("s5") + ids(10..29), rig.songs())
    }

    @Test
    fun aNewPlayStopsTheWaitForTheRest() {
        val rig = rig()
        rig.db.songs(60)
        val stopped = CompletableDeferred<Unit>()
        rig.builds.poolInParts = { seeds, _, _, _, first ->
            if (seeds.first().id == "s40") {
                emptyList()
            } else {
                first(ids(10..19))
                try {
                    awaitCancellation()
                } finally {
                    stopped.complete(Unit)
                }
            }
        }
        rig.play(PlayRequest(ListSpec.Radio("s5", "s5 radio")))
        rig.until("the first part is in the queue") { rig.songs().size == 11 }
        rig.play(PlayRequest(ListSpec.Radio("s40", "s40 radio")))
        rig.until("the first radio stopped waiting for its rest") { stopped.isCompleted }
        rig.until("the new radio plays") { rig.current() == "s40" }
    }
}
