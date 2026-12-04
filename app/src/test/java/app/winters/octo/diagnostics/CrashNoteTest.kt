package app.winters.octo.diagnostics

import java.io.File
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The crash note: the shared text in a file of its own, the handler before
// it still called, the memory log's crash line with a class and no message,
// and the note read back as the memory limit for a crash exit a few seconds
// later.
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
        CrashNote(dir, RollingLog(dir), "1.13.0", "113", "Android 16, Pixel 9", clock = { at }).install()
        return Thread.getDefaultUncaughtExceptionHandler()!!
    }

    private fun notes(dir: File) = CrashNotes.list(dir)

    @Test
    fun aCrashLeavesAHeaderClassesFramesAndItsMessageEscaped() {
        val dir = folder.newFolder("logs")
        val error = OutOfMemoryError("Failed to allocate\nfor Song Title.flac")
        error.initCause(IllegalStateException("decoding Song Title.flac"))
        val main = Thread.currentThread()
        installed(dir).uncaughtException(main, error)

        val text = notes(dir).single().file.readText()
        val header = text.lines().first()
        assertTrue(header, "thread=main" in header)
        assertTrue(header, "at=$at" in header)
        assertTrue(header, "version=1.13.0" in header)
        assertTrue(header, "build=113" in header)
        assertTrue(header, "system=Android 16, Pixel 9" in header)
        assertTrue(text.contains("\njava.lang.OutOfMemoryError\n"))
        assertTrue(text.contains("message=Failed to allocate\\nfor Song Title.flac"))
        assertTrue(text.contains("\nCaused by: java.lang.IllegalStateException\n"))
        assertTrue(text.contains("\tat app.winters.octo.diagnostics.CrashNoteTest."))
        assertEquals(listOf(main to error), handed)
        assertEquals(listOf(at), CrashNotes.oomAts(dir))
        assertEquals("memory limit", ExitKinds.kind(ExitRecord(4, 0, 100, at + 3_000, null), CrashNotes.oomAts(dir)))
    }

    @Test
    fun theMemoryLogGetsAClassAndNoMessage() {
        val dir = folder.newFolder("logs")
        installed(dir).uncaughtException(Thread.currentThread(), OutOfMemoryError("Failed to allocate for Song Title.flac"))
        val line = RollingLog(dir).lastLines(1).single()
        assertTrue(line, line.endsWith(" crash thread=main class=java.lang.OutOfMemoryError"))
        assertFalse(line, "Song Title" in line)
    }

    @Test
    fun anotherThreadIsOtherAndNeverNamed() {
        val dir = folder.newFolder("logs")
        val worker = Thread("Song Title worker")
        installed(dir).uncaughtException(worker, IOException("open failed"))
        val text = notes(dir).single().file.readText()
        assertTrue(text.lines().first(), "thread=other" in text.lines().first())
        assertFalse(text, "Song Title worker" in text)
        assertTrue(CrashNotes.oomAts(dir).isEmpty())
        assertEquals("abnormal", ExitKinds.kind(ExitRecord(4, 0, 100, at + 3_000, null), CrashNotes.oomAts(dir)))
    }

    @Test
    fun aSecondCrashDoesNotReplaceTheFirst() {
        val dir = folder.newFolder("logs")
        val handler = installed(dir)
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("one"))
        handler.uncaughtException(Thread.currentThread(), IllegalStateException("two"))
        assertEquals(2, notes(dir).size)
    }

    @Test
    fun aThreeLevelChainStaysWithinTheNoteCap() {
        val dir = folder.newFolder("logs")
        val deep = Array(5_000) { StackTraceElement("app.winters.octo.Deep", "call", "Deep.kt", it) }
        val inner = IllegalStateException("c".repeat(30_000)).apply { stackTrace = deep }
        val middle = IllegalStateException("b".repeat(30_000), inner).apply { stackTrace = deep }
        val outer = IllegalStateException("a".repeat(30_000), middle).apply { stackTrace = deep }
        installed(dir).uncaughtException(Thread.currentThread(), outer)
        val note = notes(dir).single().file
        assertTrue("${note.length()}", note.length() <= 65_536)
        assertTrue(note.readText().contains("java.lang.IllegalStateException"))
    }

    @Test
    fun aDeepTraceIsCutAt64Kb() {
        val dir = folder.newFolder("logs")
        val error = IllegalStateException("x").apply {
            stackTrace = Array(5_000) { StackTraceElement("app.winters.octo.Deep", "call", "Deep.kt", it) }
        }
        installed(dir).uncaughtException(Thread.currentThread(), error)
        assertTrue(notes(dir).single().file.length() <= 65_536)
    }

    @Test
    fun aNoteThatCannotBeWrittenStillHandsTheCrashOn() {
        val notAFolder = folder.newFile("logs")
        val error = IllegalStateException("x")
        installed(notAFolder).uncaughtException(Thread.currentThread(), error)
        assertEquals(listOf(Thread.currentThread() to error), handed)
    }

    @Test
    fun installingMovesTheOldCrashFileToANoteFirst() {
        val dir = folder.newFolder("logs")
        File(dir, CRASH_FILE).writeText(noteText(5_000))
        installed(dir)
        assertFalse(File(dir, CRASH_FILE).exists())
        assertEquals(listOf(5_000L), notes(dir).map { it.at })
    }
}
