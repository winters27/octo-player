package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.file.Files

class CrashNeedlesTest {
    @Test
    fun removedValuesLiveThirtyDays() {
        val dir = Files.createTempDirectory("octo-needles").toFile()
        CrashNeedles.record(dir, listOf("old.example", "x"), 1_000)
        CrashNeedles.record(dir, listOf("new.example"), 1_000 + CrashNeedles.KEPT_MS)
        assertEquals(setOf("old.example", "x", "new.example"), CrashNeedles.load(dir, 1_000 + CrashNeedles.KEPT_MS).toSet())
        assertEquals(listOf("new.example"), CrashNeedles.load(dir, 2_000 + CrashNeedles.KEPT_MS))
        dir.deleteRecursively()
    }

    @Test
    fun aThrowingWriterLosesOnlyThatUpdate() {
        val dir = Files.createTempDirectory("octo-needles").toFile()
        CrashNeedles.record(dir, listOf("kept.example"), 5)
        CrashNeedles.record(dir, listOf("lost.example"), 6) { _, _ -> error("disk full") }
        assertEquals(listOf("kept.example"), CrashNeedles.load(dir, 7))
        dir.deleteRecursively()
    }
}
