package app.winters.octo.desktop.system

import app.winters.octo.audio.InternalException
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.diagnostics.DetailsHeading
import app.winters.octo.diagnostics.ScrubNeedles
import app.winters.octo.diagnostics.crash.CrashReportStore
import app.winters.octo.diagnostics.crash.CrashState
import app.winters.octo.diagnostics.crash.PassEnd
import app.winters.octo.diagnostics.crash.ServerFacts
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId

class DesktopCrashCollectorTest {
    private lateinit var logs: File
    private val zone = ZoneId.systemDefault()
    private fun ms(h: Int, m: Int, s: Int) = LocalDateTime.of(2026, 12, 3, h, m, s).atZone(zone).toInstant().toEpochMilli()
    private val start = ms(10, 0, 0)
    private var now = ms(10, 0, 10)

    @Before
    fun setUp() {
        logs = Files.createTempDirectory("octo-collect").toFile()
        CrashNote.reset()
        CrashNote.install(File(logs, CrashNote.FOLDER), clock = { now }, processStartMs = start)
    }

    @After
    fun tearDown() {
        CrashNote.reset()
        logs.deleteRecursively()
    }

    private fun store() = CrashReportStore.at(logs, { now })

    private fun collector(hs: List<File> = emptyList(), owner: (File) -> Boolean = { true }) = DesktopCrashCollector(
        logs = logs, store = store(), clock = { now }, processStartMs = start, installId = { "install-1" }, serverId = { "s1" },
        facts = { ServerFacts("home", signedIn = true, apiKey = false, octo = true) }, switchOn = { true },
        needles = { ScrubNeedles(emptyList(), emptyList(), "app.winters.octo") }, os = DesktopOs.Windows,
        hsErrFolders = { hs }, memory = MemoryLog(logs), owner = owner,
    )

    private fun engineNote(atMs: Long, location: String = "audio-engine/src/deck.rs:143:9") {
        val dir = File(logs, CrashNote.FOLDER).apply { mkdirs() }
        File(dir, "engine-panic-$atMs-0.txt").writeText(
            "OCTO-ENGINE-PANIC 1\nversion=1.14.0\nbuild=312\nos=Windows 11\nzone=${zone.id}\nthread=deck\nlocation=$location\npid=1\n" +
                "process_start_ms=$start\nat_ms=$atMs\nmessage=boom\nbacktrace:\n" +
                "   0: octo_audio::panic_note::on_panic\n   1: std::sys::backtrace::__rust_end_short_backtrace\n" +
                "   2: octo_audio::deck::Worker::parse\n   3: octo_audio::deck::spawn_bare::{closure#0}\n",
            Charsets.UTF_8,
        )
    }

    private fun engineText(atMs: Long, location: String = "audio-engine/src/deck.rs:143:9"): String = "OCTO-ENGINE-PANIC 1\nversion=1.14.0\nbuild=312\nos=Windows 11\nzone=${zone.id}\nthread=deck\nlocation=$location\npid=1\nprocess_start_ms=$start\nat_ms=$atMs\nmessage=boom\nbacktrace:\n   0: octo_audio::panic_note::on_panic\n   1: std::sys::backtrace::__rust_end_short_backtrace\n   2: octo_audio::deck::Worker::parse\n   3: octo_audio::deck::spawn_bare::{closure#0}\n"

    @Test
    fun aJvmNoteBecomesOneReportWithItsMemoryWindow() {
        val memory = MemoryLog(logs)
        memory.append("2026-12-03T09:59:00 early line")
        memory.append("2026-12-03T10:00:05 in the window")
        memory.append("2026-12-03T10:00:50 after the note")
        CrashNote.record(Thread.currentThread(), IllegalStateException("boom"), NoteKind.Error)
        val run = collector().run()!!
        assertEquals(1, run.stored)
        val record = store().list().single()
        assertEquals("error", record.report.kind)
        assertEquals(CrashState.Waiting, record.state)
        assertEquals("windows", record.report.os)
        val details = record.report.details
        assertTrue(details, DetailsHeading.OctoDesktop.line in details && DetailsHeading.Crash.line in details && DetailsHeading.MemoryLog.line in details)
        assertTrue(details, "in the window" in details && "early line" !in details && "after the note" !in details)
    }

    @Test
    fun anEngineNoteBecomesAPanicReportWithOwnFrames() {
        engineNote(now)
        collector().run()
        val report = store().list().single().report
        assertEquals("panic", report.kind)
        assertEquals("panic", report.problem)
        assertEquals("Worker.parse", report.place)
        assertEquals(listOf("Worker.parse", "deck.spawn_bare"), report.top)
    }

    @Test
    fun aJavaErrorFromTheEngineWithinTenSecondsFoldsIntoThePanic() {
        engineNote(now)
        val java = RuntimeException("outer", InternalException("engine said no"))
        CrashNote.record(Thread.currentThread(), java, NoteKind.Error)
        collector().run()
        val reports = store().list()
        assertEquals(1, reports.size)
        assertTrue(reports.single().report.details.contains("Related error on the Java side"))
        logs.deleteRecursively()
        logs.mkdirs()
        CrashNote.reset()
        CrashNote.install(File(logs, CrashNote.FOLDER), clock = { now + 30_000 }, processStartMs = start)
        engineNote(now)
        CrashNote.record(Thread.currentThread(), RuntimeException("outer", InternalException("later")), NoteKind.Error)
        collector().run()
        assertEquals(2, store().list().size)
    }

    @Test
    fun anHsErrFileBecomesANativeReportAndIsDeleted() {
        val dir = Files.createTempDirectory("octo-hsdir").toFile()
        try {
            val crashedAt = ms(10, 0, 9)
            val file = File(dir, "hs_err_pid4242.log").apply {
                writeText(HsErrSample.text("jna111.tmp"))
                setLastModified(crashedAt)
            }
            now = crashedAt + 1_000
            collector(listOf(dir)).run()
            val first = store().list().single().report
            assertEquals("native", first.kind)
            assertTrue(!file.exists())
            val other = File(dir, "hs_err_pid4243.log").apply {
                writeText(HsErrSample.text("jna222.tmp").replace("10:00:09", "10:00:10").replace("12.500000", "13.500000"))
                setLastModified(ms(10, 0, 10))
            }
            now = ms(10, 0, 11)
            collector(listOf(dir)).run()
            val both = store().list()
            assertEquals(2, both.size)
            assertTrue(both.all { it.report.signature == first.signature })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFailedStoreWriteEndsTheRunWithNothingMoved() {
        engineNote(now)
        val block = File(logs, "crash-reports").apply { writeText("a file where the folder belongs") }
        val run = collector().run()!!
        assertEquals(PassEnd.WriteFailed, run.ended)
        assertEquals(0, run.stored)
        block.delete()
        collector().run()
        assertEquals(1, store().list().size)
    }

    @Test
    fun aSecondRunStoresNothingAgain() {
        engineNote(now)
        assertEquals(1, collector().run()!!.stored)
        assertEquals(0, collector().run()!!.stored)
    }

    @Test
    fun aStalePartFromAnEarlierProcessIsAdoptedAndATruncatedOneIsPruned() {
        val dir = File(logs, CrashNote.FOLDER).apply { mkdirs() }
        // The earlier process crashed a minute before this one started.
        val at = start - 60_000
        val complete = File(dir, "engine-panic-$at-9.txt.part").apply { writeText(engineText(at)); setLastModified(start - 60_000) }
        val truncated = File(dir, "engine-panic-${at + 1}-9.txt.part").apply { writeText("OCTO-ENGINE-PANIC 1\nversion=1"); setLastModified(start - 60_000) }
        val fresh = File(dir, "error-1-2-3.txt.part").apply { writeText("x"); setLastModified(start + 1_000) }
        assertEquals(1, collector().run()!!.stored)
        assertTrue(!complete.exists() && File(dir, "engine-panic-$at-9.txt").exists())
        assertTrue(!truncated.exists() && !File(dir, "engine-panic-${at + 1}-9.txt").exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun aSecondCallerDuringARunGetsNothing() {
        engineNote(now)
        var inner: Any? = "unset"
        lateinit var c: DesktopCrashCollector
        c = DesktopCrashCollector(
            logs, store(), { now }, start, { "i" }, { "s1" },
            { inner = c.run(); ServerFacts("home", true, false, true) }, { true },
            { ScrubNeedles(emptyList(), emptyList(), "app.winters.octo") }, DesktopOs.Windows, { emptyList() }, MemoryLog(logs), { true },
        )
        c.run()
        assertNull(inner)
        assertNotNull(c.run())
    }
}

internal object HsErrSample {
    fun text(jna: String) = listOf(
        "# A fatal error has been detected by the Java Runtime Environment:",
        "#  SIGSEGV (0xb) at pc=0x00007f0000001234, pid=4242, tid=4243",
        "# JRE version: OpenJDK Runtime Environment (25.0.1+8) (build 25.0.1+8)",
        "# Problematic frame:",
        "# C  [$jna+0x1234]",
        "Command Line: -Docto.version=1.14.0 -Docto.build=312 app.winters.octo.desktop.MainKt",
        "Time: Thu Dec  3 10:00:09 2026 UTC elapsed time: 12.500000 seconds (0d 0h 0m 12s)",
        "Native frames: (J=compiled Java code, j=interpreted, Vv=VM code, C=native code)",
        "C  [$jna+0x1234]",
        "C  [libocto_audio.so+0xabcd]  octo_audio::deck::run+0x10",
        "",
        "Java frames: (J=compiled Java code, j=interpreted, Vv=VM code)",
        "j  com.sun.jna.Native.invokeVoid(JI[Ljava/lang/Object;)V+0",
        "",
        "jvm_args: -Docto.version=1.14.0 -Docto.build=312",
    ).joinToString("\n")
}
