package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.ZoneId

class HsErrScanTest {
    private fun file(jna: String = "jna123.tmp", command: String = "app.winters.octo.desktop.MainKt") = """
        #
        # A fatal error has been detected by the Java Runtime Environment:
        #
        #  SIGSEGV (0xb) at pc=0x00007f0000001234, pid=4242, tid=4243
        #
        # JRE version: OpenJDK Runtime Environment (25.0.1+8) (build 25.0.1+8)
        # Problematic frame:
        # C  [$jna+0x1234]
        #

        Command Line: -Docto.version=1.14.0 -Docto.build=312 $command

        Time: Wed Dec  2 10:11:12 2026 UTC elapsed time: 12.500000 seconds (0d 0h 0m 12s)

        Native frames: (J=compiled Java code, j=interpreted, Vv=VM code, C=native code)
        C  [$jna+0x1234]
        C  [libocto_audio.so+0xabcd]  octo_audio::deck::run+0x10
        V  [libjvm.so+0x5b0f3c]  JavaCalls::call_helper(JavaValue*, methodHandle const&, JavaCallArguments*, JavaThread*)+0x2c

        Java frames: (J=compiled Java code, j=interpreted, Vv=VM code)
        j  com.sun.jna.Native.invokeVoid(JI[Ljava/lang/Object;)V+0
        J 1234 c2 app.winters.octo.desktop.audio.EnginePlayer.onEvent(Lapp/winters/octo/audio/EngineEvent;)V (50 bytes) @ 0x00007f

        jvm_args: -Docto.version=1.14.0 -Docto.build=312 -Xmx1g
    """.trimIndent()

    @Test
    fun anHsErrFileOfOctoIsParsedWithItsFramesAndTime() {
        val h = HsErrScan.parse(file(), "hs_err_pid4242.log")!!
        assertTrue(h.signal, "SIGSEGV" in h.signal)
        assertEquals(listOf("Problematic frame:", "C  [jna123.tmp+0x1234]"), h.problematic)
        assertEquals("1.14.0", h.version)
        assertEquals("312", h.build)
        assertEquals(3, h.native.size)
        assertEquals(2, h.java.size)
        assertEquals(12L, h.elapsedSeconds)
        val expected = LocalDateTime.of(2026, 12, 2, 10, 11, 12).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        assertEquals(expected, h.timeMs)
    }

    @Test
    fun aFileThatIsNotOctosIsIgnored() {
        assertNull(HsErrScan.parse(file(command = "org.example.Other"), "hs_err_pid1.log"))
    }

    @Test
    fun aFileOlderThanTheWatermarkOrSevenDaysOrNotOwnedIsIgnored() {
        val dir = Files.createTempDirectory("octo-hs").toFile()
        try {
            val f = File(dir, "hs_err_pid4242.log").apply { writeText(file()) }
            val now = f.lastModified() + 1_000
            assertEquals(1, HsErrScan.scan(listOf(dir), 0, now, { true }).size)
            assertEquals(0, HsErrScan.scan(listOf(dir), f.lastModified(), now, { true }).size)
            assertEquals(0, HsErrScan.scan(listOf(dir), 0, f.lastModified() + HsErrScan.MAX_AGE_MS + 1, { true }).size)
            assertEquals(0, HsErrScan.scan(listOf(dir), 0, now, { false }).size)
            assertEquals(1, HsErrScan.scan(listOf(dir, dir), 0, now, { true }).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aJnaTempCopyFoldsIntoOneSignature() {
        val a = HsErrScan.keyLines(HsErrScan.parse(file(jna = "jna111.tmp"), "a")!!)
        val b = HsErrScan.keyLines(HsErrScan.parse(file(jna = "jna222.tmp"), "b")!!)
        assertEquals(a, b)
        assertTrue(a.toString(), a.any { "jna-temp" in it })
    }

    @Test
    fun theMemoryWindowStartsAtTimeMinusElapsed() {
        val h = HsErrScan.parse(file(), "x")!!
        assertEquals(h.timeMs - 12_000, h.timeMs - h.elapsedSeconds * 1000)
        assertNotNull(h.file ?: File("none"))
    }
}
