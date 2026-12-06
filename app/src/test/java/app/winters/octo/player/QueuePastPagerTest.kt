package app.winters.octo.player

import app.winters.octo.playback.QueueEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class QueuePastPagerTest {
    private fun entry(index: Int): QueueEntry = QueueEntry(
        key = "q:$index",
        index = index,
        trackId = "t:$index",
        title = "Song $index",
        artist = "Artist",
        artwork = null,
        durationMs = 180_000L,
    )

    @Test
    fun moreTailAndMoreHeadStopAtExactMaxPastEvenAfterRowRemoval() = runTest {
        val allTail = (1..400).map { entry(1000 + it) }
        val allHead = (1..400).map { entry(500 - it) } // nearest first: 499, 498, ...
        val upNext = listOf(entry(1000))
        val played = listOf(entry(500))
        var tailCalls = 0
        var headCalls = 0

        val pager = QueuePastPager(
            scope = this,
            upNext = { upNext },
            played = { played },
            tailCount = { allTail.size },
            queueRows = { fromKey, forward, limit ->
                if (forward) {
                    tailCalls++
                    val idx = allTail.indexOfFirst { it.key == fromKey }
                    val start = if (idx < 0) 0 else idx + 1
                    allTail.drop(start).take(limit)
                } else {
                    headCalls++
                    val idx = allHead.indexOfFirst { it.key == fromKey }
                    val start = if (idx < 0) 0 else idx + 1
                    allHead.drop(start).take(limit)
                }
            },
        )

        // Load first page (50), remove one row (-> 49), then paginate to the cap.
        pager.moreTail()
        advanceUntilIdle()
        assertEquals(QUEUE_SHEET_PAGE, pager.tail.value.size)
        assertTrue(pager.removeTail(pager.tail.value[10].key))
        assertEquals(QUEUE_SHEET_PAGE - 1, pager.tail.value.size)

        // Four more calls reach 99, 149, 199, then request limit=1 to hit exact 200.
        repeat(6) {
            pager.moreTail()
            advanceUntilIdle()
        }
        assertEquals(QUEUE_SHEET_MAX_PAST, pager.tail.value.size)
        // Once cap is hit, extra calls do not query again.
        val callsAtCap = tailCalls
        pager.moreTail()
        advanceUntilIdle()
        assertEquals(callsAtCap, tailCalls)

        // Head also stops cleanly at exact QUEUE_SHEET_MAX_PAST.
        repeat(6) {
            pager.moreHead()
            advanceUntilIdle()
        }
        assertEquals(QUEUE_SHEET_MAX_PAST, pager.head.value.size)
        val headCallsAtCap = headCalls
        pager.moreHead()
        advanceUntilIdle()
        assertEquals(headCallsAtCap, headCalls)
    }

    @Test
    fun clearQueuePastResetsLatchesSoReopeningPaginatesAgain() = runTest {
        val allTail = (1..300).map { entry(1000 + it) }
        val allHead = (1..300).map { entry(500 - it) }
        val upNext = listOf(entry(1000))
        val played = listOf(entry(500))

        val pager = QueuePastPager(
            scope = this,
            upNext = { upNext },
            played = { played },
            tailCount = { allTail.size },
            queueRows = { fromKey, forward, limit ->
                val src = if (forward) allTail else allHead
                val idx = src.indexOfFirst { it.key == fromKey }
                val start = if (idx < 0) 0 else idx + 1
                src.drop(start).take(limit)
            },
        )

        // Paginate both sides all the way to the cap (latches become done).
        repeat(5) {
            pager.moreTail()
            pager.moreHead()
            advanceUntilIdle()
        }
        assertEquals(QUEUE_SHEET_MAX_PAST, pager.tail.value.size)
        assertEquals(QUEUE_SHEET_MAX_PAST, pager.head.value.size)

        // Closing the sheet clears rows and resets latches.
        pager.clear()
        assertTrue(pager.tail.value.isEmpty())
        assertTrue(pager.head.value.isEmpty())

        // Reopening on the same song paginates fresh pages again.
        pager.moreTail()
        pager.moreHead()
        advanceUntilIdle()
        assertEquals(QUEUE_SHEET_PAGE, pager.tail.value.size)
        assertEquals(QUEUE_SHEET_PAGE, pager.head.value.size)
    }

    @Test
    fun staleInFlightPageFromOldWindowIsIgnored() = runTest {
        val gate = CompletableDeferred<List<QueueEntry>>()
        var upNext = listOf(entry(1))
        val played = emptyList<QueueEntry>()

        val pager = QueuePastPager(
            scope = this,
            upNext = { upNext },
            played = { played },
            tailCount = { 10 },
            queueRows = { _, _, _ -> gate.await() },
        )

        pager.moreTail()
        runCurrent()

        // Window moves before the old query resolves.
        upNext = listOf(entry(2))
        pager.resetWindow(last = "q:2", first = "q:2")
        pager.onTailCount(last = "q:2", count = 10)

        gate.complete(listOf(entry(10), entry(11)))
        advanceUntilIdle()
        assertTrue("stale page from previous window must not land", pager.tail.value.isEmpty())
    }

    @Test
    fun moreHeadAndMoreTailRunConcurrentlyWithoutBlockingEachOther() = runTest {
        val tailGate = CompletableDeferred<List<QueueEntry>>()
        val headGate = CompletableDeferred<List<QueueEntry>>()
        val upNext = listOf(entry(100))
        val played = listOf(entry(99))
        var tailStarted = false
        var headStarted = false

        val pager = QueuePastPager(
            scope = this,
            upNext = { upNext },
            played = { played },
            tailCount = { 50 },
            queueRows = { _, forward, _ ->
                if (forward) {
                    tailStarted = true
                    tailGate.await()
                } else {
                    headStarted = true
                    headGate.await()
                }
            },
        )

        pager.moreTail()
        pager.moreHead()
        runCurrent()
        assertTrue(tailStarted)
        assertTrue(headStarted)

        headGate.complete(listOf(entry(98), entry(97)))
        runCurrent()
        assertEquals(listOf("q:97", "q:98"), pager.head.value.map { it.key })
        assertTrue(pager.tail.value.isEmpty())

        tailGate.complete(listOf(entry(101), entry(102)))
        advanceUntilIdle()
        assertEquals(listOf("q:101", "q:102"), pager.tail.value.map { it.key })
    }
}
