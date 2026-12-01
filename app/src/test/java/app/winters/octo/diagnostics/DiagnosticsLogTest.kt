package app.winters.octo.diagnostics

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Debug
import androidx.test.core.app.ApplicationProvider
import app.winters.octo.OctoApp
import app.winters.octo.playback.OctoPlaybackService
import app.winters.octo.sound.LiveTapFeed
import java.io.File
import java.io.IOException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// Every field of a memory line, in the order the line writes them.
private val MEMORY_KEYS = listOf(
    "min", "footprint", "available", "app", "playing", "tap",
    "rss", "java", "native", "graphics", "code", "stack", "heap", "heapMax", "threads", "fds",
    "covers", "playlistArt", "standIns", "artistPages", "artistOutside", "topSongs", "lengths", "fenced", "carGrants", "services",
)

// Android's memory log on the test's clock: the start line, a reading every
// five minutes with every field in order and one memory summary each, a
// failed read leaving only its own fields unknown, `playing` from the
// service's own value, a line that builds nothing, a memory warning read
// again two seconds later, and the exits logged once per start.
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DiagnosticsLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private var memoryReads = 0
    private var pssKb = 300 * 1024

    @Before
    fun clean() {
        OctoApp.coverLoader = null
        OctoPlaybackService.live.set(0)
        OctoPlaybackService.playingNow = false
        LiveTapFeed.lastHops = 0
    }

    private fun reader(status: () -> String = { "VmRSS:\t  204800 kB\nThreads:\t42\n" }) = MemoryReader(
        context,
        memoryInfo = {
            memoryReads++
            Debug.MemoryInfo().apply { otherPss = pssKb }
        },
        procStatus = status,
        openFiles = { 64 },
        importance = { 100 },
    )

    private val started = mutableListOf<DiagnosticsLog>()

    private fun TestScope.log(reader: MemoryReader = reader(), exits: () -> List<ExitRecord> = { emptyList() }) = DiagnosticsLog(
        folder.root,
        reader,
        StandardTestDispatcher(testScheduler),
        wallClock = { 1_764_237_600_000L + testScheduler.currentTime },
        sinceStart = { testScheduler.currentTime },
        exitRecords = exits,
        launchKind = { KIND_FOREGROUND },
    ).also { started += it }

    // A test whose every log is stopped however it ends: a failed check
    // leaves no log reading every five minutes, which would keep the test's
    // clock from ever going idle.
    private fun logTest(body: suspend TestScope.() -> Unit) = runTest {
        try {
            body()
        } finally {
            started.forEach { it.stop() }
        }
    }

    private fun lines() = RollingLog(folder.root).lastLines(1_000)

    private fun memoryLines() = lines().filter { " min=" in it }

    private fun keys(line: String) = line.split(' ').drop(1).map { it.substringBefore('=') }

    @Test
    fun theStartLinesNameTheApiLevelTheLaunchAndItsFirstPhase() = logTest {
        val log = log()
        log.start(initMs = 120)
        runCurrent()
        assertTrue(lines().first { " start " in it }.endsWith(" api=35"))
        assertTrue(lines().any { it.endsWith(" launch kind=foreground previous=none") })
        assertTrue(lines().any { it.endsWith(" phase init ms=120") })
        log.stop()
    }

    @Test
    fun aMemoryLineEveryFiveMinutesWithEveryFieldInOrder() = logTest {
        val log = log()
        log.start(initMs = 0)
        runCurrent()
        advanceTimeBy(MEMORY_LINE_EVERY_MS)
        runCurrent()
        assertEquals(1, memoryLines().size)
        advanceTimeBy(MEMORY_LINE_EVERY_MS)
        runCurrent()
        val memory = memoryLines()
        assertEquals(2, memory.size)
        assertTrue(memory[0], " min=5 " in memory[0])
        assertTrue(memory[1], " min=10 " in memory[1])
        assertEquals(MEMORY_KEYS, keys(memory[1]))
        assertTrue(memory[1], " footprint=300 " in memory[1])
        assertTrue(memory[1], " rss=200 " in memory[1])
        assertTrue(memory[1], " threads=42 " in memory[1])
        assertEquals(2, memoryReads)
        log.stop()
    }

    @Test
    fun aFailedReadLeavesOnlyItsOwnFieldsUnknown() = logTest {
        val log = log(reader = reader(status = { throw IOException("no proc") }))
        log.memoryNow()
        val line = memoryLines().single()
        assertTrue(line, " rss=? " in line)
        assertTrue(line, " threads=? " in line)
        assertTrue(line, " fds=64 " in line)
        assertTrue(line, " footprint=300 " in line)
        log.stop()
    }

    @Test
    fun playingIsTheServicesOwnValue() = logTest {
        val log = log()
        OctoPlaybackService.playingNow = false
        log.memoryNow()
        OctoPlaybackService.playingNow = true
        log.memoryNow()
        val (paused, playing) = memoryLines()
        assertTrue(paused, " playing=no " in paused)
        assertTrue(playing, " playing=yes " in playing)
        log.stop()
    }

    @Test
    fun aLineBuildsNothing() = logTest {
        val log = log()
        LiveTapFeed.lastHops = 37
        log.memoryNow()
        val line = memoryLines().single()
        assertTrue(line, " covers=? " in line)
        assertTrue(line, " tap=37 " in line)
        assertTrue(line, line.endsWith(" services=0"))
        assertNull(OctoApp.coverLoader)
        log.stop()
    }

    @Test
    fun aMemoryWarningReadsAgainTwoSecondsLater() = logTest {
        val log = log()
        log.trimmed(15)
        runCurrent()
        pssKb = 250 * 1024
        advanceTimeBy(MEMORY_WARNING_AFTER_MS)
        runCurrent()
        assertTrue(lines().single { " memory_warning " in it }.endsWith(" memory_warning before=300 after=250 level=15"))
        log.stop()
    }

    @Test
    fun theLevelsEveryHomePressBringsAreNoWarning() {
        assertFalse(DiagnosticsLog.warnsAt(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, sdk = 33))
        assertFalse(DiagnosticsLog.warnsAt(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, sdk = 33))
        listOf(5, 10, 15, 60, 80).forEach { assertTrue("level $it", DiagnosticsLog.warnsAt(it, sdk = 33)) }
        // From Android 14 on only 20 and 40 arrive: 40 is the warning then.
        assertFalse(DiagnosticsLog.warnsAt(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, sdk = 34))
        assertTrue(DiagnosticsLog.warnsAt(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, sdk = 34))
        assertTrue(DiagnosticsLog.warnsAt(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, sdk = 36))
        val app = File(System.getProperty("octo.mainSources")!!, "app/winters/octo/OctoApp.kt").readText()
        assertTrue(app.substringAfter("override fun onTrimMemory").substringBefore("\n    }"), "if (DiagnosticsLog.warnsAt(level)) DiagnosticsLog.memoryWarning(level)" in app)
    }

    @Test
    fun exitsAreLoggedOncePerStart() = logTest {
        val records = mutableListOf(ExitRecord(3, 0, 400, 1_000, null), ExitRecord(6, 0, 100, 2_000, null))
        repeat(2) {
            val log = log(exits = { records })
            log.start(initMs = 0)
            runCurrent()
            log.stop()
        }
        records += ExitRecord(3, 0, 400, 3_000, null)
        val third = log(exits = { records })
        third.start(initMs = 0)
        runCurrent()
        third.stop()
        val exits = lines().filter { " exits " in it }
        assertEquals(2, exits.size)
        assertTrue(exits[0], exits[0].endsWith(" exits front:watchdog=1 back:memory_pressure=1"))
        assertTrue(exits[1], exits[1].endsWith(" exits back:memory_pressure=1"))
        assertEquals("3000", File(folder.root, EXITS_SEEN_FILE).readText())
    }
}
