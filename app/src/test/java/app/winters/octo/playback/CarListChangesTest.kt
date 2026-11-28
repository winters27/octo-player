package app.winters.octo.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// The signal that a car list changed: it holds nothing of a collector that
// ended, keeps nothing for a service that is not collecting, and loses
// nothing for one that is, however many changes come at once.
@OptIn(ExperimentalCoroutinesApi::class)
class CarListChangesTest {
    @Test
    fun aCollectorThatEndsLeavesNoSubscriber() = runTest {
        val changes = CarListChanges()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { changes.changes.collect { } }
        assertEquals(1, changes.subscriptionCount.value)
        job.cancelAndJoin()
        assertEquals(0, changes.subscriptionCount.value)
    }

    @Test
    fun aChangeWithNoCollectorIsDropped() = runTest {
        val changes = CarListChanges()
        repeat(100) { changes.changed("list$it") }
        val got = mutableListOf<String>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) { changes.changes.collect { got += it } }
        advanceUntilIdle()
        assertTrue("a later collector got old changes: $got", got.isEmpty())
        job.cancelAndJoin()
    }

    @Test
    fun aBurstReachesABusyCollectorWhole() = runTest {
        val changes = CarListChanges()
        val busy = CompletableDeferred<Unit>()
        val got = mutableListOf<String>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            changes.changes.collect {
                got += it
                busy.await()
            }
        }
        changes.changed("first")
        repeat(100) { changes.changed("list$it") }
        busy.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("first") + List(100) { "list$it" }, got)
        job.cancelAndJoin()
    }
}
