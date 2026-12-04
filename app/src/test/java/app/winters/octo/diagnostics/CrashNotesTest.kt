package app.winters.octo.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CrashNotesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun logs(): File = folder.newFolder("logs")

    @Test
    fun aNoteIsNamedForItsTimeAndAnotherInTheSameMillisecondGetsASuffix() {
        val dir = logs()
        val first = checkNotNull(CrashNotes.write(dir, 1_000, "a".toByteArray()))
        val second = checkNotNull(CrashNotes.write(dir, 1_000, "b".toByteArray()))
        assertEquals("crash-1000.txt", first.name)
        assertEquals("crash-1000-1.txt", second.name)
        assertEquals("a", first.readText())
    }

    @Test
    fun onlyTheNewestFiveNotesAreKept() {
        val dir = logs()
        (1..8).forEach { CrashNotes.write(dir, it * 1_000L, "n$it".toByteArray()) }
        assertEquals(listOf(8_000L, 7_000L, 6_000L, 5_000L, 4_000L), CrashNotes.list(dir).map { it.at })
    }

    @Test
    fun aNoteIsCutAt64KbAndALeftoverPartFileIsNoNote() {
        val dir = logs()
        val written = checkNotNull(CrashNotes.write(dir, 1_000, ByteArray(100_000) { 'x'.code.toByte() }))
        assertEquals(65_536L, written.length())
        File(dir, "crash-2000.txt.part").writeText("half")
        assertEquals(listOf(1_000L), CrashNotes.list(dir).map { it.at })
        CrashNotes.prune(dir)
        assertFalse(File(dir, "crash-2000.txt.part").exists())
    }

    @Test
    fun aWriteThatCannotBeDoneAnswersNullAndLeavesNoPart() {
        val notAFolder = folder.newFile("logs-as-file")
        assertNull(CrashNotes.write(notAFolder, 1_000, "a".toByteArray()))
    }

    @Test
    fun theOldCrashFileBecomesANoteAtItsOwnTime() {
        val dir = logs()
        File(dir, CRASH_FILE).writeText(noteText(5_000))
        CrashNotes.renameLegacy(dir)
        assertFalse(File(dir, CRASH_FILE).exists())
        assertEquals(listOf(5_000L), CrashNotes.list(dir).map { it.at })
    }

    @Test
    fun anOldCrashFileWithNoTimeTakesItsFileTime() {
        val dir = logs()
        val old = File(dir, CRASH_FILE).apply { writeText("no header") }
        old.setLastModified(7_000_000)
        CrashNotes.renameLegacy(dir)
        assertEquals(listOf(7_000_000L), CrashNotes.list(dir).map { it.at })
    }

    @Test
    fun theTimeAndTextOfANoteReadBackAndAnUnreadableOneIsNull() {
        val dir = logs()
        val note = writeNote(dir, 9_000)
        assertEquals(9_000L, CrashNotes.read(note)?.first)
        assertNull(CrashNotes.read(File(dir, "crash-1.txt")))
        val bare = File(dir, "crash-2.txt").apply { writeText("no header line") }
        assertNull(CrashNotes.read(bare))
    }

    @Test
    fun onlyNotesNamingAnOutOfMemoryErrorAreMemoryLimitTimes() {
        val dir = logs()
        writeNote(dir, 1_000, OutOfMemoryError("x"))
        writeNote(dir, 2_000, errorWith())
        val chained = IllegalStateException("outer", OutOfMemoryError("inner")).apply { stackTrace = errorWith().stackTrace }
        writeNote(dir, 3_000, chained)
        assertEquals(setOf(1_000L, 3_000L), CrashNotes.oomAts(dir).toSet())
    }

    @Test
    fun theNewestNoteIsShownRenderedWithNoRawMessageLine() {
        val dir = logs()
        writeNote(dir, 1_000, errorWith("older"))
        writeNote(dir, 2_000, errorWith("newer one"))
        val (at, text) = checkNotNull(CrashNotes.newestRendered(dir))
        assertEquals(2_000L, at)
        assertTrue(text, "newer one" in text)
        assertFalse(text, "message=" in text)
    }
}
