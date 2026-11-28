package app.winters.octo.desktop.system

import app.winters.octo.desktop.SidePanel
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.player.wash.WashCounts
import app.winters.octo.desktop.settings.AmbienceStyle
import app.winters.octo.desktop.settings.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.ref.Reference
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

// The memory log's event and look lines: per-kind limits, silent first
// values, lines kept until the log opens, a rolled-over file restating the
// look and renderer, the render API compare and its mini window, and the
// window thread's read.
class MemoryEventsTest {
    @get:Rule val temp = TemporaryFolder()

    private val clock: Clock = Clock.fixed(Instant.parse("2026-11-27T10:00:00Z"), ZoneOffset.UTC)
    private val time = "2026-11-27T10:00:00"

    private fun attached(nanos: () -> Long = { 0L }, cap: Long = 512L * 1024): Pair<MemoryEvents, MemoryLog> {
        val log = MemoryLog(File(temp.root, "logs"), capBytes = cap)
        val events = MemoryEvents(writes = Executor { it.run() }, nanos = nanos, clock = clock)
        events.attach(log) { "DIRECT3D" }
        return events to log
    }

    private fun waitFor(done: () -> Boolean): Boolean {
        val end = System.nanoTime() + 10_000_000_000L
        while (!done()) {
            if (System.nanoTime() > end) return false
            System.gc()
            Thread.sleep(20)
        }
        return true
    }

    @Test
    fun aPageIsNamedByItsKindAndNoneOfWhatItHolds() {
        assertEquals("Album", pageKind(Page.Album("secret-id")))
        assertEquals("Home", pageKind(Page.Home))
        assertEquals("Folder", pageKind(Page.Folder("f-1", "My secret folder")))
        assertEquals("lyrics", panelWord(full = true, playerPanel = SidePanel.Lyrics, sidePanel = SidePanel.Queue))
        assertEquals("queue", panelWord(full = false, playerPanel = SidePanel.Lyrics, sidePanel = SidePanel.Queue))
        assertEquals("none", panelWord(full = true, playerPanel = null, sidePanel = SidePanel.Queue))
        val line = memoryLine("t", 1, MemoryReading(null, null, null, null, null, null, null, null, 1, 2, null), "shown", true, 0, null, extras = LineExtras(page = pageKind(Page.Album("secret-id"))))
        assertFalse(line, line.contains("secret"))
    }

    @Test
    fun aKindWritesTenLinesEachTenMinutesAndThenItsNewest() {
        var now = 0L
        val (events, log) = attached(nanos = { now })
        repeat(10) { events.note("display", if (it % 2 == 0) "off" else "on") }
        events.note("display", "dimmed")
        repeat(3) { events.note("renderer", "main DIRECT3D->OPENGL") }
        val first = log.lastLines(100)
        assertEquals(13, first.size)
        assertEquals(10, first.count { it.startsWith("$time event display ") })
        assertEquals(3, first.count { it == "$time event renderer main DIRECT3D->OPENGL" })
        assertFalse(first.any { it.contains("dimmed") })
        assertEquals("display:1", events.takeDropped())
        assertEquals("0", events.takeDropped())
        // Dropped again, then ten minutes on: the newest dropped state is written.
        events.note("display", "on")
        now = 600_000_000_000L
        assertEquals("display:1", events.takeDropped())
        assertEquals("$time event display on (latest)", log.lastLines(1).single())
        events.note("display", "off")
        assertEquals("$time event display off", log.lastLines(1).single())
    }

    @Test
    fun aLookIsWrittenOnlyWhenItChanges() {
        val (events, log) = attached()
        val look = lookFields(AppSettings())
        assertTrue(look, Regex("""ambience=\S+ glow=\S+ washMoving=\S+ art=\S+ sidePanel=\S+ miniPlayer=\S+ closeToTray=\S+ discord=\S+ startInTray=\S+""").matches(look))
        events.look(look)
        events.look(look)
        assertEquals(listOf("$time look $look"), log.lastLines(10))
        val immersive = AppSettings().let { it.copy(appearance = it.appearance.copy(ambience = AmbienceStyle.Immersive)) }
        events.look(lookFields(immersive))
        assertEquals(2, log.lastLines(10).size)
        assertTrue(log.lastLines(1).single().contains(" ambience=Immersive "))
    }

    @Test
    fun aRendererChangeIsOneLineWhetherOrNotItsCallbackCame() {
        val (events, log) = attached()
        val apis = RenderApis(events)
        val window = Any()
        var api = "DIRECT3D"
        var software = false
        apis.register(RenderApis.Which.Main, window, { api }) { software = isSoftwareApi(it) }
        // The first value, from the callback, writes nothing.
        apis.seen(RenderApis.Which.Main, "DIRECT3D")
        assertEquals(emptyList<String>(), log.lastLines(10))
        // The fallback with no callback: the line's read sees it.
        api = "OPENGL"
        apis.poll()
        assertEquals(listOf("$time event renderer main DIRECT3D->OPENGL"), log.lastLines(10))
        // The callback coming late with the same value writes nothing more.
        apis.seen(RenderApis.Which.Main, "OPENGL")
        assertEquals(1, log.lastLines(10).size)
        assertFalse(software)
        api = "SOFTWARE_FAST"
        apis.poll()
        assertTrue(software)
        assertEquals("SOFTWARE_FAST", apis.text())
        Reference.reachabilityFence(window)
    }

    @Test
    fun aBusyWindowThreadGivesQuestionMarksAndTheLineIsStillWritten() {
        val release = CountDownLatch(1)
        val windowThread = Executors.newSingleThreadExecutor()
        try {
            windowThread.execute { release.await(10, TimeUnit.SECONDS) }
            val facts = readOnWindowThread(timeoutMs = 100, post = { windowThread.execute(it) }, onWindowThread = { false }) {
                WindowFacts(true, "Home", "lyrics", "DIRECT3D")
            }
            assertNull(facts)
            val sources = LineSources(wash = NoWash, probe = { null }, queued = { null }, trimmed = { null }, dropped = { null })
            val log = MemoryLog(File(temp.root, "logs"))
            val reading = MemoryReading(null, null, null, null, null, null, null, null, 1, 2, null)
            log.append(memoryLine("t", 1, reading, "shown", true, 0, null, windows = true, extras = sources.extras(LineContext("shown", true, facts))))
            val line = log.lastLines(1).single()
            assertTrue(line, line.contains(" render=? full=? page=? panel=? "))
        } finally {
            release.countDown()
            windowThread.shutdownNow()
        }
        // A thread that answers gives the read.
        assertEquals(7, readOnWindowThread(post = { Thread(it).start() }, onWindowThread = { false }) { 7 })
    }

    private object NoWash : WashSource {
        override fun take(): WashCounts = WashCounts(0, 0, 0)

        override fun peek(): WashCounts = WashCounts(0, 0, 0)
    }

    @Test
    fun linesBeforeTheLogWaitAndFollowInOrder() {
        val log = MemoryLog(File(temp.root, "logs"))
        val events = MemoryEvents(writes = Executor { it.run() }, clock = clock)
        repeat(70) { events.note("renderer", "main A->B$it") }
        assertFalse(File(log.dir, "memory.log").exists())
        events.attach(log) { "?" }
        assertEquals((6 until 70).map { "$time event renderer main A->B$it" }, log.lastLines(100))
        assertEquals("renderer:6", events.takeDropped())
    }

    @Test
    fun firstValuesAreRecordedSilently() {
        val (events, log) = attached()
        events.noteChange("screen", "main", "main 2560x1440 scale=1.5")
        events.noteChange("screen", "main", "main 2560x1440 scale=1.5")
        events.noteChange("output", "main", "changed", value = "device-a")
        // The power state the shim sends at registration.
        events.noteChange("display", "power", "on")
        assertEquals(emptyList<String>(), log.lastLines(10))
        events.noteChange("screen", "main", "main 1920x1080 scale=1.0")
        events.noteChange("output", "main", "changed", value = "device-b")
        events.noteChange("display", "power", "off")
        assertEquals(
            listOf("$time event screen main 1920x1080 scale=1.0", "$time event output changed", "$time event display off"),
            log.lastLines(10),
        )
        assertFalse(log.lastLines(10).any { it.contains("device-") })
        // A window gone and back: its first screen is silent again.
        events.noteChange("screen", "mini", "mini 2560x1440 scale=1.5")
        events.forget("screen", "mini")
        events.noteChange("screen", "mini", "mini 1920x1080 scale=1.0")
        assertEquals(3, log.lastLines(10).size)
    }

    @Test
    fun aRolledOverLogStartsWithTheLookAndTheRenderer() {
        val (events, log) = attached(cap = 300)
        events.look("ambience=Glow glow=true")
        repeat(20) { log.append("line-%02d".format(it).padEnd(40, 'x')) }
        assertTrue(File(log.dir, "memory.log.1").exists())
        assertEquals(listOf("$time look ambience=Glow glow=true", "$time render DIRECT3D"), File(log.dir, "memory.log").readLines().take(2))
    }

    private fun registerLoose(apis: RenderApis) {
        apis.register(RenderApis.Which.Mini, Any(), { "OPENGL" })
    }

    @Test
    fun theMiniWindowIsReadOnlyWhileItIsThere() {
        val (events, log) = attached()
        val apis = RenderApis(events)
        val main = Any()
        apis.register(RenderApis.Which.Main, main, { "DIRECT3D" })
        var miniApi = "OPENGL"
        val mini = Any()
        apis.register(RenderApis.Which.Mini, mini, { miniApi })
        apis.poll()
        assertEquals("DIRECT3D,mini:OPENGL", apis.text())
        miniApi = "DIRECT3D"
        apis.poll()
        apis.poll()
        assertEquals(listOf("$time event renderer mini OPENGL->DIRECT3D"), log.lastLines(10))
        apis.unregister(RenderApis.Which.Mini, mini)
        assertEquals("DIRECT3D", apis.text())
        // A window dropped without its dispose reads as none once collected.
        registerLoose(apis)
        assertTrue("the dropped window was never collected", waitFor { apis.text() == "DIRECT3D" })
        apis.poll()
        assertEquals("DIRECT3D", apis.text())
        Reference.reachabilityFence(main)
        Reference.reachabilityFence(mini)
    }
}
