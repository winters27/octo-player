package app.winters.octo.listening

import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

// A timed body that ignores its cancel is handed on once its limits and the
// grace have passed, never waited for without end: a loop that never
// suspends, and a child that swallows its cancel. Each body runs on a thread
// of its own and ends once handed on, so without the hand-on the test fails
// on its wait rather than hanging.
class TimedStuckTest {
    private val savedStuck = onStuck
    private val savedGrace = stuckGraceMs

    @After
    fun reset() {
        onStuck = savedStuck
        stuckGraceMs = savedGrace
    }

    private fun handedOn(body: suspend (AtomicBoolean) -> Unit) {
        val release = AtomicBoolean(false)
        val stuckOn = CompletableFuture<Thread>()
        onStuck = { thread, _ ->
            stuckOn.complete(thread)
            release.set(true)
        }
        stuckGraceMs = 200
        val started = System.nanoTime()
        val runner = Thread {
            try {
                timed(1) { body(release) }
            } catch (e: CancellationException) {
                // The limit's own cancel, once the body has let go.
            }
        }
        runner.start()
        try {
            val thread = runCatching { stuckOn.get(60, TimeUnit.SECONDS) }.getOrNull()
            val ms = (System.nanoTime() - started) / 1_000_000
            assertEquals("the stuck body is handed on, with its thread", runner, thread)
            assertTrue("handed on after $ms ms, past both 1 s limits", ms >= 2_000)
        } finally {
            release.set(true)
            runner.join(60_000)
        }
        assertTrue("the body ends once handed on", !runner.isAlive)
    }

    @Test
    fun aLoopThatNeverSuspendsIsHandedOn() = handedOn { release ->
        while (!release.get()) {
            Thread.onSpinWait()
        }
    }

    @Test
    fun aChildThatSwallowsItsCancelIsHandedOn() = handedOn { release ->
        coroutineScope {
            launch(Dispatchers.Default) {
                while (!release.get()) {
                    try {
                        delay(10)
                    } catch (e: CancellationException) {
                        // Swallowed: the child goes on.
                    }
                }
            }
        }
    }
}
