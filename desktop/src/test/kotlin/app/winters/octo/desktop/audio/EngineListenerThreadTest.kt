package app.winters.octo.desktop.audio

import app.winters.octo.audio.EngineEvent
import app.winters.octo.audio.PlaybackState
import app.winters.octo.audio.QueueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Collections
import java.util.IdentityHashMap

// The engine's events reach the app on one Java thread for as long as the
// engine runs, not a new one for every event, and that thread ends with the
// engine. On the real Rust engine with its silent device.
class EngineListenerThreadTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun everyEventComesOnOneThreadThatEndsWithTheEngine() {
        val tone = folder.newFile("tone.wav").also { writeSine(it, seconds = 30) }
        val engine = NativeAudioEngine.open(silent = true)
        val threads = Collections.synchronizedList(mutableListOf<Thread>())
        val events = Collections.synchronizedList(mutableListOf<EngineEvent>())
        try {
            engine.setListener { event ->
                threads += Thread.currentThread()
                events += event
            }
            engine.load(listOf(QueueItem(id = "tone", source = tone.path)), 0, 0, play = true)
            waitFor("playing") { states(events, PlaybackState.PLAYING) >= 1 }
            engine.pause()
            waitFor("paused") { states(events, PlaybackState.PAUSED) >= 1 }
            engine.play()
            waitFor("playing again") { states(events, PlaybackState.PLAYING) >= 2 }
        } finally {
            engine.close()
        }
        val seen = threads.toList()
        assertTrue("only ${seen.size} events", seen.size >= 3)
        val distinct = Collections.newSetFromMap(IdentityHashMap<Thread, Boolean>()).apply { addAll(seen) }
        assertEquals("${seen.size} events came on ${seen.map { it.name }}", 1, distinct.size)
        val thread = distinct.single()
        waitFor("the event thread to end") { !thread.isAlive }
    }

    private fun states(events: List<EngineEvent>, state: PlaybackState): Int =
        synchronized(events) { events.count { it is EngineEvent.StateChanged && it.state == state } }

    // Polls until `done`, failing after 10 seconds.
    private fun waitFor(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 10_000_000_000L
        while (!done()) {
            assertTrue("waited 10 s for $what", System.nanoTime() < until)
            Thread.sleep(10)
        }
    }
}
