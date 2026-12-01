package app.winters.octo.desktop.system

import app.winters.octo.audio.HookReport
import app.winters.octo.desktop.audio.EngineQueued
import app.winters.octo.desktop.player.wash.WashCounts
import app.winters.octo.desktop.settings.AppSettings
import com.sun.jna.Library
import com.sun.jna.Native
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.management.ManagementFactory
import javax.management.ObjectName

// The memory log: its line says "?" for what could not be read and adds up
// the memory's parts, its file rolls over at a cap, a live reading holds the
// counters, and bug reports name no other program's module.
class MemoryLogTest {
    @get:Rule val temp = TemporaryFolder()

    private val unknown = MemoryReading(null, null, null, null, null, null, null, null, 120, 256, null)

    @Test
    fun aLineWithNothingReadableShowsQuestionMarksAndTheHeap() {
        val line = memoryLine("2026-01-01T10:00:00", 11, unknown, "tray", false, 3, null, windows = true)
        assertEquals(
            "2026-01-01T10:00:00 min=11 private=? ws=? handles=? threads=? gpu=?/? cpu=? io=? heap=120/256 reopens=? trims=3 trimFreed=? " +
                "gpuc=? swap=? nonheap=?/? direct=?/? mapped=? other=? covers=?/? loops=? streams=?/? infos=? overlays=? window=tray playing=no",
            line,
        )
    }

    private val known = MemoryReading(
        privateMb = 1000, workingSetMb = 800, handles = 2000, threads = 150, gpuDedicatedMb = 200, gpuSharedMb = 40,
        ioOtherMb = 9, cpuSeconds = 60, heapUsedMb = 60, heapCommittedMb = 100, deviceReopens = 0,
        gpuCommittedMb = 300, swapMb = 50, nonHeapUsedMb = 70, nonHeapCommittedMb = 80, directMb = 20, directCount = 12,
        mappedMb = 3, coverMemMb = 40, coverCount = 210, loops = 1, httpStreams = 2, hlsStreams = 0, trackInfos = 4,
        overlays = listOf(OverlayReading("nvidia-overlay", 5, 4600), OverlayReading("rtss", 1, null)),
    )

    @Test
    fun theLineCarriesEveryPartInOrderAsOneWordEach() {
        val line = memoryLine("2026-01-01T10:00:00", 11, known, "shown", true, 0, 5, windows = true)
        assertEquals(
            "2026-01-01T10:00:00 min=11 private=1000 ws=800 handles=2000 threads=150 gpu=200/40 cpu=60 io=9 heap=60/100 reopens=0 " +
                "trims=0 trimFreed=5 gpuc=300 swap=50 nonheap=70/80 direct=20/12 mapped=3 other=500 covers=40/210 loops=1 " +
                "streams=2/0 infos=4 overlays=nvidia-overlay:4600:5,rtss:?:1 window=shown playing=yes",
            line,
        )
        // Every field after the time is key=value with no space inside.
        assertTrue(line.split(' ').drop(1).all { it.count { c -> c == '=' } == 1 })
    }

    @Test
    fun noOverlayRunningShowsADash() {
        val line = memoryLine("t", 1, known.copy(overlays = emptyList()), "shown", true, 0, null, windows = true)
        assertTrue(line.contains(" overlays=- "))
    }

    @Test
    fun otherOnWindowsIsWhatNoPartHolds() {
        // 1000 - 100 heap committed - 80 non-heap committed - 20 direct - 300 graphics committed.
        assertEquals(500L, known.otherMb(windows = true))
        // A driver that counts its memory outside the private bytes shows as negative.
        assertEquals(-100L, known.copy(gpuCommittedMb = 900).otherMb(windows = true))
        assertNull(known.copy(privateMb = null).otherMb(windows = true))
        assertNull(known.copy(gpuCommittedMb = null).otherMb(windows = true))
    }

    @Test
    fun otherOnLinuxCountsSwapAndCommittedMemory() {
        // (600 + 50 swap) - 70 heap committed - 60 non-heap committed - 20 direct; the used
        // figures (30, 40) would give 560.
        val linux = known.copy(privateMb = 600, swapMb = 50, heapUsedMb = 30, heapCommittedMb = 70, nonHeapUsedMb = 40, nonHeapCommittedMb = 60, gpuCommittedMb = null)
        assertEquals(500L, linux.otherMb(windows = false))
        assertNull(linux.copy(swapMb = null).otherMb(windows = false))
    }

    @Test
    fun aReadingHoldsTheJvmsOtherMemoryAndDirectBuffers() {
        val buffer = java.nio.ByteBuffer.allocateDirect(4 * 1024 * 1024)
        val r = readMemory { null }
        assertNotNull(r.nonHeapUsedMb)
        assertTrue((r.nonHeapCommittedMb ?: 0) >= (r.nonHeapUsedMb ?: 0))
        assertTrue("direct ${r.directMb}", (r.directMb ?: 0) >= 4)
        assertTrue((r.directCount ?: 0) >= 1)
        buffer.put(0, 1)
    }

    @Test
    fun theNonHeapSumLeavesTheClassSpaceOut() {
        val pools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == java.lang.management.MemoryType.NON_HEAP }
        val classSpace = pools.first { it.name == "Compressed Class Space" }.usage.committed
        assertTrue(classSpace > 0)
        val expected = (pools.sumOf { it.usage.committed } - classSpace) / (1024 * 1024)
        assertTrue("${nonHeapPools().second} vs $expected", kotlin.math.abs(nonHeapPools().second - expected) <= 1)
    }

    @Test
    fun metaspaceAlreadyHoldsTheClassSpace() {
        // The non-heap sum leaves Compressed Class Space out because the
        // Metaspace pool's committed already holds it: it matches the JVM's
        // own figure for both spaces together.
        val server = ManagementFactory.getPlatformMBeanServer()
        val name = ObjectName("com.sun.management:type=DiagnosticCommand")
        val report = server.invoke(name, "vmMetaspace", arrayOf<Any>(arrayOf<String>()), arrayOf(Array<String>::class.java.name)) as String
        val metaspace = ManagementFactory.getMemoryPoolMXBeans().first { it.name == "Metaspace" }.usage.committed
        val both = Regex("""Both:\s+[\d.]+ [KMG]?B reserved,\s+([\d.]+) ([KMG]?B)""").find(report)
        assertNotNull(report, both)
        val (value, unit) = both!!.destructured
        val bytes = value.toDouble() * when (unit) { "KB" -> 1024.0; "MB" -> 1024.0 * 1024; "GB" -> 1024.0 * 1024 * 1024; else -> 1.0 }
        assertTrue("Metaspace $metaspace vs both $bytes", kotlin.math.abs(metaspace - bytes) <= 1024 * 1024)
    }

    @Test
    fun theHooksLineComesOnlyWhenTheModulesChange() {
        val lines = HookLines()
        val first = lines.next("t1", listOf("nvspcap64.dll"), 2, listOf("a.dll", "b.dll"))
        assertEquals("t1 hooks known=nvspcap64.dll foreign=2" to "t1 a.dll,b.dll", first)
        assertNull(lines.next("t2", listOf("nvspcap64.dll"), 2, listOf("a.dll", "b.dll")))
        assertEquals("t3 hooks known=- foreign=0" to "t3 -", lines.next("t3", emptyList(), 0, emptyList()))
    }

    @Test
    fun theBugDetailsNameKnownHooksButNoOtherModule() {
        val dir = File(temp.root, "logs")
        val log = MemoryLog(dir)
        val modules = MemoryLog(dir, name = "modules.log")
        val report = HookReport(listOf("nvspcap64.dll"), 2u, listOf("secret-a.dll", "secret-b.dll"))
        logHooks("2026-01-01T10:00:00", report, HookLines(), log, modules)
        val text = bugDetails(
            "1.2.3", "Direct3D | NVIDIA", 60_000, known, emptyList(), log.lastLines(24),
            hooks = hooksText(report.hooks, report.foreign.toLong()),
        )
        assertTrue(text.contains("Hooks: known=nvspcap64.dll foreign=2"))
        assertTrue(text.contains("hooks known=nvspcap64.dll foreign=2"))
        assertTrue(text.contains("other=${known.otherMb()} "))
        assertFalse(text.contains("secret-a.dll"))
        assertFalse(File(dir, "memory.log").readText().contains("secret"))
        assertTrue(File(dir, "modules.log").readText().contains("secret-a.dll,secret-b.dll"))
    }

    @Test
    fun anUnreadModuleListSaysSoAndWritesNoNames() {
        val dir = File(temp.root, "logs")
        val log = MemoryLog(dir)
        val modules = MemoryLog(dir, name = "modules.log")
        val lines = HookLines()
        logHooks("t1", null, lines, log, modules)
        logHooks("t2", null, lines, log, modules)
        assertEquals(listOf("t1 hooks ?"), log.lastLines(5))
        assertFalse(File(dir, "modules.log").exists())
        val text = bugDetails("1.2.3", null, 0, known.copy(overlays = null), emptyList(), emptyList(), hooks = null)
        assertTrue(text.contains("Hooks: unknown"))
        // The last field of the "Memory now" line.
        assertTrue(text.contains(" overlays=?\n"))
    }

    @Test
    fun theModulesFileRollsLikeTheMemoryLog() {
        val dir = File(temp.root, "logs")
        val log = MemoryLog(dir, capBytes = 200, name = "modules.log")
        (1..20).forEach { log.append("names-%02d".format(it).padEnd(40, 'x')) }
        assertEquals(listOf("modules.log", "modules.log.1"), dir.list()!!.sorted())
    }

    @Test
    fun theLogRollsOverAtItsCapAndKeepsTheNewestLines() {
        val dir = File(temp.root, "logs")
        val log = MemoryLog(dir, capBytes = 200)
        val lines = (1..20).map { "line-%02d-".format(it).padEnd(40, 'x') }
        lines.forEach(log::append)
        assertEquals(listOf("memory.log", "memory.log.1"), dir.list()!!.sorted())
        assertEquals(lines.takeLast(5), log.lastLines(5))
        assertEquals(lines.subList(13, 20), log.lastLines(7))
    }

    @Test
    fun theBugSettingsHoldNoCertificateOrSearch() {
        val settings = AppSettings(
            trustedCertificates = mapOf("music.example.com" to "ab"),
            recentSearches = listOf("me@example.com"),
        )
        val text = bugDetails("1.2.3", null, 0, unknown, bugSettings(settings, 5), emptyList())
        assertFalse(text.contains("example.com"))
        assertFalse(text.contains("@"))
        assertTrue(text.contains("side panel=none"))
    }

    @Test
    fun aReadingNeverThrowsAndKnowsTheCpuTime() {
        val r = readMemory { 1L }
        assertNotNull(r.cpuSeconds)
    }

    @Test
    fun theBugDetailsHoldTheReportAndNoAccountDetail() {
        val text = bugDetails(
            "1.2.3",
            "Direct3D | NVIDIA",
            3_900_000,
            unknown,
            listOf("ambience" to "Glow", "close to tray" to "false"),
            listOf("first log line", "second log line"),
        )
        assertTrue(text.contains("Renderer: Direct3D | NVIDIA"))
        assertTrue(text.contains("Up for 1 h 5 min"))
        assertTrue(text.contains("Memory now: private=?"))
        assertTrue(text.contains("ambience=Glow, close to tray=false"))
        assertTrue(text.indexOf("first log line") in 0 until text.indexOf("second log line"))
        assertFalse(text.contains("http"))
        assertFalse(text.contains("@"))
    }

    @Test
    fun aLiveReadingHoldsTheCounters() {
        Assume.assumeTrue(System.getProperty("os.name").startsWith("Windows"))
        val r = readMemory { 3L }
        assertNotNull(r.privateMb)
        assertNotNull(r.workingSetMb)
        assertNotNull(r.handles)
        assertNotNull(r.threads)
        assertEquals(3L, r.deviceReopens)
        assertTrue(r.heapCommittedMb >= r.heapUsedMb)
    }

    private class Counts(var now: WashCounts) : WashSource {
        override fun take(): WashCounts = now.also { now = WashCounts(0, 0, 0) }

        override fun peek(): WashCounts = now
    }

    private fun sources(wash: WashSource) = LineSources(
        wash = wash,
        probe = { ProbeFields("freed", 0, "1234", "idle") },
        queued = { EngineQueued(0, 1) },
        trimmed = { 2 },
        dropped = { "0" },
        cheap = { CheapHeap(80L * 1024 * 1024, 180_879_360L) },
    )

    // A soak's gates read 10 values in 40 minutes, so a soak run logs every minute.
    @Test
    fun aSoakRunWritesAMemoryLineEveryMinuteAndTheAppEveryTen() {
        assertEquals(1L, memoryLineMinutes(soakRun = true))
        assertEquals(10L, memoryLineMinutes(soakRun = false))
    }

    @Test
    fun theCheapFieldIsAllocatedOverCommittedInMegabytesWithOneDecimal() {
        assertEquals("80.0/172.5", cheapText(CheapHeap(80L * 1024 * 1024, 180_879_360L)))
        assertEquals("0.0/0.0", cheapText(CheapHeap(0, 0)))
        assertEquals("?", cheapText(null))
    }

    @Test
    fun aCheapReadThatThrowsLeavesTheFieldUnread() {
        val line = memoryLine(
            "t", 1, unknown, "tray", false, 0, null, windows = true,
            extras = LineSources(
                wash = Counts(WashCounts(0, 0, 0)), probe = { null }, queued = { null }, trimmed = { null }, dropped = { null },
                cheap = { error("no heap") },
            ).extras(LineContext("tray", false)),
        )
        assertTrue(line, line.endsWith(" eventsDropped=? cheap=?"))
    }

    // glibc's version, "2.35" for example; null where it cannot be read (musl, or no libc).
    private fun glibcVersion(): Pair<Int, Int>? = runCatching {
        val libc = Native.load("c", GlibcVersion::class.java)
        libc.gnu_get_libc_version().split('.').let { it[0].toInt() to it[1].toInt() }
    }.getOrNull()

    private interface GlibcVersion : Library {
        fun gnu_get_libc_version(): String
    }

    @Test
    fun aReadThatFailedOnceIsNotTriedAgain() {
        var tries = 0
        val reader = ReadOnceFailed<String> {
            tries++
            error("no mallinfo2 in this libc")
        }
        assertNull(reader.get())
        assertNull(reader.get())
        assertNull(reader.get())
        assertEquals(1, tries)
        var reads = 0
        val working = ReadOnceFailed { "read ${++reads}" }
        assertEquals("read 1", working.get())
        assertEquals("read 2", working.get())
    }

    @Test
    fun theCheapHeapReadsSaneNumbersOnWindowsAndLinux() {
        Assume.assumeTrue(System.getProperty("os.name").let { it.startsWith("Windows") || it == "Linux" })
        // mallinfo2 needs glibc 2.33; on an older one, or musl, the field stays "?".
        if (System.getProperty("os.name") == "Linux") {
            val glibc = glibcVersion()
            Assume.assumeTrue("glibc 2.33 or newer", glibc != null && (glibc.first > 2 || glibc.second >= 33))
        }
        val heap = readCheapHeap()
        assertNotNull(heap)
        assertTrue(heap.toString(), heap!!.allocatedBytes > 0)
        assertTrue(heap.toString(), heap.allocatedBytes <= heap.committedBytes)
    }

    private val facts = WindowFacts(full = true, page = "Album", panel = "lyrics", render = "DIRECT3D,mini:OPENGL")

    // Fails without the change: today's line ends at playing=.
    @Test
    fun theLineEndsWithWhatTheWindowShowedAndTheNewCounts() {
        val extras = sources(Counts(WashCounts(3, 120, 1))).extras(LineContext("shown", true, facts))
        val line = memoryLine("2026-01-01T10:00:00", 11, known, "shown", true, 0, 5, windows = true, extras = extras)
        assertEquals(
            "2026-01-01T10:00:00 min=11 private=1000 ws=800 handles=2000 threads=150 gpu=200/40 cpu=60 io=9 heap=60/100 reopens=0 " +
                "trims=0 trimFreed=5 gpuc=300 swap=50 nonheap=70/80 direct=20/12 mapped=3 other=500 covers=40/210 loops=1 " +
                "streams=2/0 infos=4 overlays=nvidia-overlay:4600:5,rtss:?:1 window=shown playing=yes " +
                "render=DIRECT3D,mini:OPENGL full=yes page=Album panel=lyrics probe=freed probesWaiting=0 skiaLive=1234 cleaner=idle " +
                "queued=0/1 trimmed=2 wash=3/120/1 eventsDropped=0 cheap=80.0/172.5",
            line,
        )
        assertTrue(line.split(' ').drop(1).all { it.count { c -> c == '=' } == 1 })
        val unread = memoryLine("t", 1, unknown, "tray", false, 0, null, windows = true, extras = LineExtras())
        assertTrue(
            unread,
            unread.endsWith(
                " window=tray playing=no render=? full=? page=? panel=? probe=? probesWaiting=? skiaLive=? cleaner=? " +
                    "queued=? trimmed=? wash=? eventsDropped=? cheap=?",
            ),
        )
        // The report's "Memory now" stops before the window's parts, as before.
        val report = bugDetails("1.2.3", null, 0, known, emptyList(), emptyList(), wash = Counts(WashCounts(3, 120, 1)))
        assertTrue(report, report.contains("Memory now: private=1000 ws=800 "))
        assertFalse(report, report.contains("render="))
    }

    // Fails without the change: today each log writes on its own, so the
    // second writer finishes while the first log's lock is held.
    @Test
    fun everyLogInTheProcessWritesUnderOneLock() {
        val dir = File(temp.root, "logs")
        val other = MemoryLog(dir)
        val writer = Thread { other.append("waited") }
        synchronized(MemoryLog.lock) {
            writer.start()
            val until = System.nanoTime() + 10_000_000_000L
            while (writer.state != Thread.State.BLOCKED && writer.state != Thread.State.TERMINATED && System.nanoTime() < until) Thread.sleep(5)
            assertEquals(Thread.State.BLOCKED, writer.state)
            assertFalse(File(dir, "memory.log").exists())
        }
        writer.join(10_000)
        assertEquals(listOf("waited"), MemoryLog(dir).lastLines(5))
    }

    // Smoke run beside the step test above: four writers on two logs of one
    // folder across one rollover keep every line whole and lose none.
    @Test
    fun fourWritersOnTwoLogsLoseNoLineAcrossARollover() {
        val dir = File(temp.root, "logs")
        val logs = listOf(MemoryLog(dir, capBytes = 10_000), MemoryLog(dir, capBytes = 10_000))
        val writers = (0 until 4).map { w -> Thread { repeat(500) { n -> logs[w % 2].append("w$w-%04d".format(n)) } } }
        writers.forEach(Thread::start)
        writers.forEach { it.join(10_000) }
        assertEquals(listOf("memory.log", "memory.log.1"), dir.list()!!.sorted())
        val lines = listOf("memory.log.1", "memory.log").flatMap { File(dir, it).readLines() }
        assertTrue(lines.all { Regex("""w[0-3]-\d{4}""").matches(it) })
        assertEquals((0 until 4).flatMap { w -> (0 until 500).map { "w$w-%04d".format(it) } }.toSet(), lines.toSet())
        assertEquals(2_000, lines.size)
    }

    // Fails without the change: today the report quotes the last 24 lines,
    // which here are mostly event lines.
    @Test
    fun theReportKeepsItsMemoryLinesWhateverElseTheLogHolds() {
        val log = MemoryLog(File(temp.root, "logs"))
        val written = ArrayList<String>()
        for (minute in 1..30) {
            written += "t min=$minute private=1"
            if (minute % 3 == 0) repeat(4) { written += "t event display e$minute-$it" }
        }
        written.forEach(log::append)
        val report = log.reportLines()
        assertEquals((7..30).map { "t min=$it private=1" }, report.filter { it.contains(" min=") })
        assertEquals(24, report.count { it.contains(" event ") })
        assertEquals(written.filter { it in report }, report)
    }

    // Fails without the change: the report does not read the counts and the
    // line has no wash part.
    @Test
    fun copyingTheReportLeavesTheNextLineItsWashCounts() {
        val counts = Counts(WashCounts(5, 50, 1))
        val lineSources = sources(counts)
        val text = bugDetails("1.2.3", null, 0, unknown, emptyList(), emptyList(), wash = counts)
        assertTrue(text, text.contains("Wash now: 5 live, 50 kept, 1 made"))
        val context = LineContext("shown", true, null)
        val first = memoryLine("t", 11, unknown, "shown", true, 0, null, windows = true, extras = lineSources.extras(context))
        assertTrue(first, first.contains(" wash=5/50/1 "))
        val second = memoryLine("t", 21, unknown, "shown", true, 0, null, windows = true, extras = lineSources.extras(context))
        assertTrue(second, second.contains(" wash=0/0/0 "))
    }

    // Fails without the change: today's time drops ":00" seconds.
    @Test
    fun timesHaveOneWidth() {
        fun at(instant: String) = java.time.Clock.fixed(java.time.Instant.parse(instant), java.time.ZoneOffset.UTC)
        assertEquals("2026-11-27T10:00:00", nowText(at("2026-11-27T10:00:00Z")))
        assertEquals("2026-11-27T10:00:07", nowText(at("2026-11-27T10:00:07.250Z")))
    }
}
