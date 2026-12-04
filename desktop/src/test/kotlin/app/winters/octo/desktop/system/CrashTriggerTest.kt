package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CrashTriggerTest {
    private fun logs(word: String?): File {
        val dir = Files.createTempDirectory("octo-trigger").toFile()
        if (word != null) File(dir, CrashTrigger.FILE).writeText(word, Charsets.UTF_8)
        return dir
    }

    @Test
    fun theFileIsReadOnceAndDeletedFirst() {
        val dir = logs("engine-panic")
        assertEquals("engine-panic", CrashTrigger.read(dir))
        assertFalse(File(dir, CrashTrigger.FILE).exists())
        assertNull(CrashTrigger.read(dir))
        dir.deleteRecursively()
    }

    @Test
    fun aFileThatCannotBeDeletedDoesNothing() {
        val dir = logs("native")
        assertNull(CrashTrigger.read(dir) { false })
        dir.deleteRecursively()
    }

    @Test
    fun aBomAndSpacesAreTrimmed() {
        val dir = logs("﻿  freeze \r\n")
        assertEquals("freeze", CrashTrigger.read(dir))
        dir.deleteRecursively()
    }

    @Test
    fun anUnknownWordDoesNothing() {
        val dir = logs("explode")
        assertNull(CrashTrigger.read(dir))
        assertFalse(File(dir, CrashTrigger.FILE).exists())
        dir.deleteRecursively()
    }

    @Test
    fun anUnknownHeadlessCrashTestWordEndsWithTwo() {
        val said = ArrayList<String>()
        assertEquals(2, app.winters.octo.desktop.runHeadlessCrashTest(listOf("--crash-test", "wrong")) { said += it })
        assertEquals(listOf("unknown crash test"), said)
    }
}
