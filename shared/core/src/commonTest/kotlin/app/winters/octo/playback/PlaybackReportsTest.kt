package app.winters.octo.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackReportsTest {
    @Serializable
    private data class FixtureFile(
        val version: Int,
        val cases: List<FixtureCase>,
    )

    @Serializable
    private data class FixtureCase(
        val name: String,
        val steps: List<FixtureStep>,
    )

    @Serializable
    private data class FixtureStep(
        val event: String,
        val nowMs: Long = 0L,
        val id: String? = null,
        val token: String? = null,
        val positionMs: Long = 0L,
        val soundPlaying: Boolean = false,
        val rate: Double = 1.0,
        val previousPositionMs: Long? = null,
        val mayStopBeats: Boolean = false,
        val listening: Boolean = false,
        val expect: List<ExpectedReport> = emptyList(),
        val nextBeatAtMs: Long? = null,
    )

    @Serializable
    private data class ExpectedReport(
        val mediaId: String,
        val octoPlay: String,
        val state: String,
        val positionMs: Long,
        val rate: Double,
        val mayStopBeats: Boolean,
        val isBeat: Boolean = false,
    ) {
        fun toReport() = PlaybackReport(mediaId, octoPlay, state, positionMs, rate, mayStopBeats, isBeat)
    }

    private fun loadFixture(): FixtureFile {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "fixtures/playback-reports.json") }
            .firstOrNull(File::isFile)
            ?: error("fixtures/playback-reports.json not found above ${File("").absolutePath}")
        return Json { ignoreUnknownKeys = false }.decodeFromString(FixtureFile.serializer(), file.readText())
    }

    @Test
    fun sharedFixtureVectorsMatchEveryStepAndDeadline() {
        val fixture = loadFixture()
        assertEquals(1, fixture.version)
        assertTrue(fixture.cases.isNotEmpty())
        for (case in fixture.cases) {
            val machine = PlaybackReports()
            case.steps.forEachIndexed { index, step ->
                val actual = when (step.event) {
                    "track" -> machine.track(
                        nowMs = step.nowMs,
                        id = step.id!!,
                        token = step.token!!,
                        positionMs = step.positionMs,
                        soundPlaying = step.soundPlaying,
                        rate = step.rate,
                        previousPositionMs = step.previousPositionMs,
                    )
                    "restart" -> machine.restart(
                        nowMs = step.nowMs,
                        id = step.id!!,
                        newToken = step.token!!,
                        positionMs = step.positionMs,
                        rate = step.rate,
                    )
                    "sound" -> machine.sound(step.nowMs, step.positionMs, step.rate)
                    "pause" -> machine.pause(step.nowMs, step.positionMs, step.rate)
                    "seek" -> machine.seek(step.nowMs, step.positionMs, step.rate)
                    "rate" -> machine.rate(step.nowMs, step.positionMs, step.rate)
                    "tick" -> machine.tick(step.nowMs, step.positionMs, step.rate)
                    "stop" -> machine.stop(step.nowMs, step.positionMs, step.rate)
                    "answer" -> {
                        machine.answer(step.id!!, step.token!!, step.mayStopBeats, step.listening)
                        emptyList()
                    }
                    else -> error("Unknown event ${step.event}")
                }
                assertEquals(
                    "case=${case.name} step=$index (${step.event}) reports",
                    step.expect.map(ExpectedReport::toReport),
                    actual,
                )
                assertEquals(
                    "case=${case.name} step=$index (${step.event}) nextBeatAtMs",
                    step.nextBeatAtMs,
                    machine.nextBeatAtMs(),
                )
            }
        }
    }

    @Test
    fun isRestartTokenDetectsSameEntryHigherCountOnly() {
        assertTrue(PlaybackReports.isRestartToken("e7.0", "e7.1"))
        assertTrue(PlaybackReports.isRestartToken("r:1:2.0", "r:1:2.3"))
        assertFalse(PlaybackReports.isRestartToken("e7.0", "e7.0"))
        assertFalse(PlaybackReports.isRestartToken("e7.1", "e7.0"))
        assertFalse(PlaybackReports.isRestartToken("e7.0", "e8.1"))
        assertFalse(PlaybackReports.isRestartToken("plain", "plain.1"))
    }

    @Test
    fun senderClearsWaitingBeatWhenStateChangeArrives() = runTest {
        var clock = 0L
        val releaseFirst = CompletableDeferred<Boolean?>()
        val sent = mutableListOf<Pair<String, PlaybackReport>>()
        val sender = PlaybackReportSender<String>(
            scope = this,
            nowMs = { clock },
            send = { client, report ->
                sent += client to report
                if (sent.size == 1) releaseFirst.await() else true
            },
            onAnswer = { _, _ -> },
        )
        val first = PlaybackReport("s1", "e1.0", "playing", 0L, 1.0, mayStopBeats = true)
        val staleBeat = PlaybackReport("s1", "e1.0", "playing", 10_000L, 1.0, mayStopBeats = true, isBeat = true)
        val pause = PlaybackReport("s1", "e1.0", "paused", 12_000L, 1.0, mayStopBeats = true)
        sender.enqueue("srv-A", first)
        advanceUntilIdle()
        assertEquals(1, sent.size)

        // While the first call is in flight, enqueue a beat and then a pause:
        // the pause must clear the waiting beat so no beat runs after pause.
        sender.enqueue("srv-A", staleBeat)
        sender.enqueue("srv-A", pause)
        releaseFirst.complete(true)
        advanceUntilIdle()

        assertEquals(listOf("srv-A" to first, "srv-A" to pause), sent)
    }

    @Test
    fun senderCapsStateChangeFifoAt16DropsStaleCapturesClientAndSurvivesErrors() = runTest {
        var clock = 1_000L
        val releaseFirst = CompletableDeferred<Boolean?>()
        val sent = mutableListOf<Pair<String, PlaybackReport>>()
        val answers = mutableListOf<Pair<String, Boolean>>()
        val sender = PlaybackReportSender<String>(
            scope = this,
            nowMs = { clock },
            send = { client, report ->
                sent += client to report
                when (sent.size) {
                    1 -> releaseFirst.await()
                    2 -> throw RuntimeException("network boom")
                    3 -> null
                    else -> false
                }
            },
            onAnswer = { report, listening -> answers += report.octoPlay to listening },
        )

        // 1 in-flight report on srv-A.
        val inflight = PlaybackReport("s1", "t0", "starting", 0L, 1.0, mayStopBeats = false)
        sender.enqueue("srv-A", inflight)
        advanceUntilIdle()
        assertEquals(1, sent.size)

        // Enqueue 18 state changes while first is in flight: oldest 2 (t1, t2) drop,
        // leaving t3..t18 (16 items). Also mix clients srv-A and srv-B.
        for (i in 1..18) {
            val client = if (i <= 10) "srv-A" else "srv-B"
            sender.enqueue(client, PlaybackReport("s1", "t$i", "playing", i * 1000L, 1.0, mayStopBeats = true))
        }
        // Enqueue a beat at the end; it must drain AFTER the FIFO.
        val beat = PlaybackReport("s1", "t18", "playing", 25_000L, 1.0, mayStopBeats = true, isBeat = true)
        sender.enqueue("srv-B", beat)

        releaseFirst.complete(true)
        advanceUntilIdle()

        // First was t0 (srv-A), then t3..t18 (16 items), then beat (srv-B).
        assertEquals(18, sent.size)
        assertEquals("t0", sent[0].second.octoPlay)
        assertEquals("t3", sent[1].second.octoPlay)
        assertEquals("srv-A", sent[1].first)
        assertEquals("t11", sent[9].second.octoPlay)
        assertEquals("srv-B", sent[9].first)
        assertEquals("t18", sent[16].second.octoPlay)
        assertTrue(sent[17].second.isBeat)
        // t0 answered true, t3 threw (no answer), t4 returned null (no answer), t5..beat answered false.
        assertEquals("t0" to true, answers.first())
        assertFalse(answers.any { it.first == "t3" || it.first == "t4" })
        assertEquals("t5" to false, answers[1])

        // Now verify > 30s staleness drop while another request is in flight.
        val hold = CompletableDeferred<Boolean?>()
        val staleSent = mutableListOf<String>()
        var staleClock = 0L
        val staleSender = PlaybackReportSender<String>(
            scope = this,
            nowMs = { staleClock },
            send = { _, report ->
                staleSent += report.octoPlay
                if (staleSent.size == 1) hold.await() else true
            },
            onAnswer = { _, _ -> },
        )
        staleSender.enqueue("c", PlaybackReport("s", "first", "playing", 0L, 1.0, true))
        advanceUntilIdle()
        staleSender.enqueue("c", PlaybackReport("s", "old", "paused", 100L, 1.0, true))
        staleClock = 30_001L
        staleSender.enqueue("c", PlaybackReport("s", "fresh", "playing", 200L, 1.0, true))
        hold.complete(true)
        advanceUntilIdle()
        assertEquals(listOf("first", "fresh"), staleSent)
    }
}
