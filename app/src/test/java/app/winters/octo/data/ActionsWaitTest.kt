package app.winters.octo.data

import app.winters.octo.subsonic.ActionsRead
import app.winters.octo.subsonic.LibraryActions
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

// How long a check page waits for the read of what the user may do: not at
// all for a server that is not Octo, until the answer for one that is, and
// no longer than the limit.
class ActionsWaitTest {
    private val read = ActionsRead.Read(LibraryActions(enabled = true, allowed = true, dryRun = false, actions = listOf("remove")))

    // Red when a page that has nothing to wait for waits the limit anyway.
    @Test
    fun aServerThatIsNotOctoPaintsAtOnce() = runTest {
        val flow = MutableStateFlow<ActionsRead>(ActionsRead.NotOcto)
        assertEquals(ActionsRead.NotOcto, flow.settledWithin(5_000))
        assertEquals(0L, currentTime)
    }

    @Test
    fun aFailedReadSettlesAtOnce() = runTest {
        val flow = MutableStateFlow<ActionsRead>(ActionsRead.Failed)
        assertEquals(ActionsRead.Failed, flow.settledWithin(5_000))
        assertEquals(0L, currentTime)
    }

    // Positive twin: an answer that comes inside the limit is the answer.
    @Test
    fun anAnswerInsideTheLimitIsReturnedWhenItComes() = runTest {
        val flow = MutableStateFlow<ActionsRead>(ActionsRead.NotRead)
        launch {
            delay(3_000)
            flow.value = read
        }
        assertEquals(read, flow.settledWithin(5_000))
        assertEquals(3_000L, currentTime)
    }

    // Red when the wait has no end.
    @Test
    fun noAnswerPastTheLimitLeavesItNotRead() = runTest {
        val flow = MutableStateFlow<ActionsRead>(ActionsRead.NotRead)
        assertEquals(ActionsRead.NotRead, flow.settledWithin(5_000))
        assertEquals(5_000L, currentTime)
    }
}
