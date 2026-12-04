package app.winters.octo.desktop.system

import app.winters.octo.diagnostics.crash.JvmCrashText
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CrashNoteTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("octo-notes").toFile()
        CrashNote.reset()
        CrashNote.install(dir, clock = { 1_000L }, processStartMs = 500L)
    }

    @After
    fun tearDown() {
        CrashNote.reset()
        dir.deleteRecursively()
    }

    private fun boom(): Throwable = IllegalStateException("boom")

    @Test
    fun aRecordedErrorWritesOneNoteWithTheKindInItsName() {
        val file = CrashNote.record(Thread.currentThread(), IllegalStateException("boom"), NoteKind.Error)
        assertNotNull(file)
        val name = NoteName.parse(file!!.name)!!
        assertEquals(NoteKind.Error, name.kind)
        assertEquals(1_000L, name.atMs)
        assertEquals(500L, name.startMs)
        val note = JvmCrashText.parse(file.readText(Charsets.UTF_8))!!
        assertEquals("java.lang.IllegalStateException", note.blocks.first().className)
        assertEquals("boom", note.blocks.first().message)
    }

    @Test
    fun aRepeatedSignatureInOneRunWritesOneNote() {
        assertNotNull(CrashNote.record(null, boom(), NoteKind.Error))
        assertNull(CrashNote.record(null, boom(), NoteKind.Error))
        assertEquals(1, dir.listFiles().orEmpty().size)
    }

    @Test
    fun aThrowableReachingTwoHandlersIsRecordedOnce() {
        val error = RuntimeException("twice")
        assertNotNull(CrashNote.record(null, error, NoteKind.Crash))
        assertNull(CrashNote.record(null, error, NoteKind.Crash))
    }

    @Test
    fun twentyNotesAreTheLimitPerRun() {
        val names = listOf(
            "java.lang.IllegalStateException", "java.lang.IllegalArgumentException", "java.lang.ArithmeticException", "java.lang.ArrayStoreException",
            "java.lang.ClassCastException", "java.lang.NegativeArraySizeException", "java.lang.NullPointerException", "java.lang.NumberFormatException",
            "java.lang.UnsupportedOperationException", "java.lang.IndexOutOfBoundsException", "java.lang.SecurityException",
            "java.util.ConcurrentModificationException", "java.util.NoSuchElementException", "java.util.EmptyStackException",
            "java.util.InputMismatchException", "java.lang.IllegalMonitorStateException", "java.lang.IllegalCallerException",
            "java.lang.invoke.WrongMethodTypeException", "java.nio.BufferOverflowException", "java.nio.BufferUnderflowException",
            "java.nio.ReadOnlyBufferException", "java.util.concurrent.RejectedExecutionException",
        )
        val results = names.map { CrashNote.record(null, Class.forName(it).getDeclaredConstructor().newInstance() as Throwable, NoteKind.Error) }
        assertEquals(20, results.count { it != null })
        assertNull(results[20])
        assertNull(results[21])
    }

    @Test
    fun aNoteIsWrittenAsPartThenRenamed() {
        CrashNote.record(null, boom(), NoteKind.Error)
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".part") })
        assertNull(NoteName.parse("error-1-2-3.txt.part"))
        assertEquals(NoteName(NoteKind.Freeze, 7, 5, 2), NoteName.parse(NoteName(NoteKind.Freeze, 7, 5, 2).fileName()))
    }

    @Test
    fun theRecorderHandsOnWhenNothingIsInstalledOrTheFolderIsGone() {
        var handedOn = 0
        val handler = CrashNote.chain({ _, _ -> handedOn++ }, NoteKind.Error)
        CrashNote.reset()
        handler.uncaughtException(Thread.currentThread(), RuntimeException("a"))
        val blocker = File.createTempFile("octo", "x")
        CrashNote.install(File(blocker, "notes"))
        handler.uncaughtException(Thread.currentThread(), RuntimeException("b"))
        blocker.delete()
        assertEquals(2, handedOn)
    }
}
