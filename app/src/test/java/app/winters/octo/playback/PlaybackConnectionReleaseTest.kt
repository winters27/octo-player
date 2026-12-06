package app.winters.octo.playback

import android.content.Context
import android.os.Bundle
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSession.ConnectionResult
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.ui.common.Feedback
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

// The app's connection to the playback service, against a session in the
// test whose play answers wait for the test: behind the screen it lets go
// once no answer is still to come and the settle time has passed since the
// last thing asked or answered, never while an answer is on its way;
// coming back to the front keeps it; and letting go is never taken for the
// service going away.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@OptIn(UnstableApi::class)
class PlaybackConnectionReleaseTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = openTestCatalog()
    private val player = ExoPlayer.Builder(context).build()
    private val starting = StartingPlays()

    // The answers to the plays asked of the session, held until sent.
    private val held = mutableListOf<SettableFuture<SessionResult>>()
    private val answers = mutableListOf<PlayAnswer>()

    private val session = MediaSession.Builder(context, player)
        .setId("background-release")
        .setCallback(
            object : MediaSession.Callback {
                override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): ConnectionResult =
                    ConnectionResult.AcceptedResultBuilder(session, controller)
                        .setAvailableSessionCommands(ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(PLAY_LIST).build())
                        .build()

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> = SettableFuture.create<SessionResult>().also { held += it }
            },
        )
        .build()

    private val connection = PlaybackConnection(context, RealLengths(), QueueStore(db), starting, { Feedback() }).apply {
        connector = { heard -> MediaController.Builder(context, session.token).setListener(heard).buildAsync() }
        settleMs = 5_000
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    // Moves the main looper's clock on, running what falls due.
    private fun pass(seconds: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(seconds))

    // Turns the main looper until `done`, while the queue's own thread does
    // its part; bounded, so a regression fails instead of hanging.
    private fun turnUntil(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            check(System.nanoTime() < until) { "never: $what" }
            idle()
            Thread.sleep(2)
        }
        idle()
    }

    private fun connectInFront() {
        connection.connect()
        turnUntil("the connection is up") { connection.connected }
    }

    private fun play() {
        connection.playList(ListSpec.Ids(listOf("a")), answered = { answers += it })
        turnUntil("the play reaches the session") { held.isNotEmpty() }
    }

    private fun answer() {
        held.single().set(SessionResult(SessionResult.RESULT_SUCCESS, Bundle().apply { putBoolean(ARG_STARTED, true) }))
        turnUntil("the play is answered") { answers.isNotEmpty() }
    }

    @After
    fun close() {
        held.filterNot { it.isDone }.forEach { it.set(SessionResult(SessionResult.RESULT_SUCCESS)) }
        connection.release()
        pass(10)
        session.release()
        player.release()
        idle()
        db.close()
    }

    // Leaving with nothing asked lets go at once, as before.
    @Test
    fun leavingWithNothingInFlightLetsGoAtOnce() {
        connectInFront()
        connection.release()
        idle()
        assertFalse(connection.holding)
    }

    // A play asked from behind the screen connects, holds while its answer
    // is on its way, and lets go the settle time after the answer.
    @Test
    fun aPlayFromBehindTheScreenLetsGoOnceAnswered() {
        connectInFront()
        connection.release()
        idle()
        assertFalse(connection.holding)
        play()
        assertTrue(connection.holding)
        pass(30)
        assertTrue("let go while the answer was on its way", connection.holding)
        answer()
        pass(1)
        assertTrue("let go before the settle time", connection.holding)
        pass(5)
        assertFalse("still held after the answer and the settle time", connection.holding)
    }

    // Leaving just after a play keeps its answer: it arrives as a success,
    // and the connection lets go after it.
    @Test
    fun leavingWhileAPlayIsAnsweredKeepsItsAnswer() {
        connectInFront()
        play()
        connection.release()
        idle()
        assertTrue("let go with an answer on its way", connection.holding)
        pass(30)
        assertTrue(connection.holding)
        answer()
        assertEquals(listOf(true), answers.map { it.started })
        pass(6)
        assertFalse(connection.holding)
    }

    // Coming back to the front during the settle time keeps the connection.
    @Test
    fun comingBackKeepsTheConnection() {
        connectInFront()
        connection.seekTo(0)
        connection.release()
        idle()
        pass(2)
        assertTrue("let go before the settle time", connection.holding)
        connection.connect()
        pass(10)
        assertTrue("let go after coming back", connection.holding)
    }

    // Letting go is not the service going away: a play answered as started
    // keeps its starting state, and the connection made on coming back ends
    // it once the player holds its first song.
    @Test
    fun lettingGoDoesNotSayAStartedPlayFailed() {
        connectInFront()
        play()
        connection.release()
        answer()
        pass(6)
        assertFalse(connection.holding)
        val play = starting.starting.value
        assertNotNull("letting go ended the play as failed", play)
        player.setMediaItem(MediaItem.Builder().setMediaId("a").setUri("http://server/a").build().withEntry(play!!.startKey))
        idle()
        connectInFront()
        assertNull(starting.starting.value)
    }

    @Test
    fun unexpectedDisconnectClearsControllerFailsStartingPlayAndAllowsReconnect() {
        val player1 = ExoPlayer.Builder(context).build()
        val player2 = ExoPlayer.Builder(context).build()
        val held1 = mutableListOf<SettableFuture<SessionResult>>()
        val session1 = MediaSession.Builder(context, player1)
            .setId("unexpected-disconnect-1")
            .setCallback(
                object : MediaSession.Callback {
                    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): ConnectionResult =
                        ConnectionResult.AcceptedResultBuilder(session, controller)
                            .setAvailableSessionCommands(ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().add(PLAY_LIST).build())
                            .build()

                    override fun onCustomCommand(
                        session: MediaSession,
                        controller: MediaSession.ControllerInfo,
                        customCommand: SessionCommand,
                        args: Bundle,
                    ): ListenableFuture<SessionResult> = SettableFuture.create<SessionResult>().also { held1 += it }
                },
            )
            .build()
        val session2 = MediaSession.Builder(context, player2)
            .setId("unexpected-disconnect-2")
            .build()
        try {
            var activeSession = session1
            connection.connector = { heard -> MediaController.Builder(context, activeSession.token).setListener(heard).buildAsync() }
            connectInFront()
            assertTrue(connection.connected)

            connection.playList(ListSpec.Ids(listOf("a")))
            turnUntil("the play reaches session1") { held1.isNotEmpty() }
            assertNotNull(starting.starting.value)

            // Releasing the session triggers an unexpected onDisconnected on the live controller.
            session1.release()
            turnUntil("unexpected disconnect clears controller") { !connection.connected && !connection.holding }
            assertFalse(connection.connected)
            assertFalse(connection.holding)
            assertNull(starting.starting.value)

            // Reconnecting opens a fresh controller against session2.
            activeSession = session2
            connectInFront()
            assertTrue(connection.connected)
        } finally {
            held1.filterNot { it.isDone }.forEach { it.set(SessionResult(SessionResult.RESULT_SUCCESS)) }
            connection.release()
            pass(10)
            session1.release()
            session2.release()
            player1.release()
            player2.release()
            idle()
        }
    }

    @Test
    fun openResolvingAlreadyDisconnectedControllerDoesNotWedgeConnection() {
        val deadPlayer = ExoPlayer.Builder(context).build()
        val deadSession = MediaSession.Builder(context, deadPlayer)
            .setId("dead-controller")
            .build()
        try {
            val deadFuture = MediaController.Builder(context, deadSession.token).buildAsync()
            turnUntil("standalone controller connects") { deadFuture.isDone }
            val deadController = deadFuture.get()
            assertTrue(deadController.isConnected)
            deadSession.release()
            turnUntil("standalone controller disconnects") { !deadController.isConnected }

            connection.connector = { SettableFuture.create<MediaController>().apply { set(deadController) } }
            connection.connect()
            idle()
            assertFalse("already-disconnected controller must not be stored", connection.connected)
            assertFalse("connection must not remain wedged", connection.holding)

            // Subsequent connect against the live session succeeds.
            connection.connector = { heard -> MediaController.Builder(context, session.token).setListener(heard).buildAsync() }
            connectInFront()
            assertTrue(connection.connected)
        } finally {
            deadSession.release()
            deadPlayer.release()
            idle()
        }
    }

    @Test
    fun lateSupersededPendingFutureDoesNotClobberNewerFuture() {
        val first = ManualFuture<MediaController>()
        val second = SettableFuture.create<MediaController>()
        var attempts = 0
        connection.connector = {
            if (attempts++ == 0) first else second
        }

        // Start first open, then go behind screen.
        connection.connect()
        assertTrue(connection.holding)
        connection.release()

        // Complete first with an error and run only its `tracked` listener (index 0) so
        // letGoNow() clears `future` before first's `open` listener (index 1) executes.
        first.setException(RuntimeException("stale"))
        first.runListener(0)
        idle()
        assertFalse(connection.holding)

        // Coming back to front opens `second`.
        connection.connect()
        assertTrue(connection.holding)
        assertEquals(2, attempts)

        // Now run first's late `open` listener: it must NOT clobber `second`.
        first.runListener(1)
        idle()
        assertTrue("stale pending listener clobbered newer future", connection.holding)

        // Resolving `second` with a live controller connects normally.
        val liveFuture = MediaController.Builder(context, session.token).buildAsync()
        turnUntil("live controller ready") { liveFuture.isDone }
        second.set(liveFuture.get())
        turnUntil("connection uses second future") { connection.connected }
        assertTrue(connection.connected)
    }

    private class ManualFuture<T> : ListenableFuture<T> {
        private val delegate = SettableFuture.create<T>()
        val listeners = mutableListOf<Pair<Runnable, Executor>>()

        override fun addListener(listener: Runnable, executor: Executor) {
            listeners += listener to executor
        }

        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = delegate.cancel(mayInterruptIfRunning)
        override fun isCancelled(): Boolean = delegate.isCancelled
        override fun isDone(): Boolean = delegate.isDone
        override fun get(): T = delegate.get()
        override fun get(timeout: Long, unit: TimeUnit): T = delegate.get(timeout, unit)

        fun set(value: T): Boolean = delegate.set(value)
        fun setException(throwable: Throwable): Boolean = delegate.setException(throwable)

        fun runListener(index: Int) {
            val (runnable, executor) = listeners[index]
            executor.execute(runnable)
        }
    }
}
