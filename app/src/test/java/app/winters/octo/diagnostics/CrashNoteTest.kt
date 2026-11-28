package app.winters.octo.diagnostics

import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The crash note: classes and frames, never a message, the handler before it
// still called, the memory log's crash line, and the note read back as the
// memory limit for a crash exit a few seconds later.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashNoteTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val before: Thread.UncaughtExceptionHandler? = Thread.getDefaultUncaughtExceptionHandler()
    private val handed = mutableListOf<Pair<Thread, Throwable>>()
    private val at = 1_764_237_600_000L

    @After
    fun putBack() = Thread.setDefaultUncaughtExceptionHandler(before)

    private fun installed(dir: File): Thread.UncaughtExceptionHandler {
        Thread.setDefaultUncaughtExceptionHandler { thread, error -> handed += thread to error }
        CrashNote(dir, RollingLog(dir), clock = { at }).install()
        return Thread.getDefaultUncaughtExceptionHandler()!!
    }

    @Test
    fun aCrashLeavesClassesAndFramesNeverItsMessage() {
        val dir = folder.newFolder("logs")
        val error = OutOfMemoryError("Failed to allocate for /storage/emulated/0/Music/Song Title.flac")
        error.initCause(IllegalStateException("decoding Song Title.flac"))
        val main = Thread.currentThread()
        installed(dir).uncaughtException(main, error)

        val note = File(dir, CRASH_FILE).readText()
        assertTrue(note.lines().first(), note.lines().first().contains("thread=main"))
        assertTrue(note.contains("\njava.lang.OutOfMemoryError\n"))
        assertTrue(note.contains("\nCaused by: java.lang.IllegalStateException\n"))
        assertTrue(note.contains("\tat app.winters.octo.diagnostics.CrashNoteTest."))
        listOf("/storage", "Song Title", "Failed to allocate", "decoding").forEach { assertFalse(it, it in note) }
        assertEquals(listOf(main to error), handed)
        assertTrue(RollingLog(dir).lastLines(1).single().endsWith(" crash thread=main class=java.lang.OutOfMemoryError"))

        val oomAt = CrashNote.oomAt(File(dir, CRASH_FILE))
        assertEquals(at, oomAt)
        assertEquals("memory limit", ExitKinds.kind(ExitRecord(4, 0, 100, at + 3_000, null), oomAt))
    }

    @Test
    fun anotherThreadAndAnotherErrorAreNoMemoryLimit() {
        val dir = folder.newFolder("logs")
        val worker = Thread("worker")
        installed(dir).uncaughtException(worker, IOException("open failed: /storage/emulated/0/Music/A B.flac"))
        assertTrue(File(dir, CRASH_FILE).readText().lines().first().contains("thread=other"))
        assertNull(CrashNote.oomAt(File(dir, CRASH_FILE)))
        assertEquals("abnormal", ExitKinds.kind(ExitRecord(4, 0, 100, at + 3_000, null), null))
    }

    @Test
    fun aDeepTraceIsCutAt64Kb() {
        val dir = folder.newFolder("logs")
        val error = IllegalStateException("x").apply {
            stackTrace = Array(5_000) { StackTraceElement("app.winters.octo.Deep", "call", "Deep.kt", it) }
        }
        installed(dir).uncaughtException(Thread.currentThread(), error)
        assertTrue(File(dir, CRASH_FILE).length() <= CRASH_NOTE_MAX_BYTES)
    }

    @Test
    fun aNoteThatCannotBeWrittenStillHandsTheCrashOn() {
        val notAFolder = folder.newFile("logs")
        val error = IllegalStateException("x")
        installed(notAFolder).uncaughtException(Thread.currentThread(), error)
        assertEquals(listOf(Thread.currentThread() to error), handed)
    }

    @Test
    fun noNoteIsNoTime() {
        assertNull(CrashNote.read(File(folder.root, CRASH_FILE)))
        assertNull(CrashNote.oomAt(File(folder.root, CRASH_FILE)))
    }
}
