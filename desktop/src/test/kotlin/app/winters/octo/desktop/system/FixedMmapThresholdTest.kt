package app.winters.octo.desktop.system

import com.sun.jna.Library
import com.sun.jna.Native
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

class FixedMmapThresholdTest {
    @Test
    fun onlyLinuxUsesTheThreshold() {
        var calls = 0
        for (os in listOf("Windows 11", "Mac OS X", "FreeBSD", null)) {
            assertFalse(useFixedMmapThreshold({ os }, { null }) { ++calls; true })
        }
        assertEquals(0, calls)
        assertTrue(useFixedMmapThreshold({ "Linux" }, { null }) { ++calls; true })
        assertEquals(1, calls)
    }

    @Test
    fun aListenerCanSetEitherFormOfTheThreshold() {
        val overrides = listOf(
            mapOf("MALLOC_MMAP_THRESHOLD_" to "131072"),
            mapOf("MALLOC_MMAP_THRESHOLD_" to ""),
            mapOf("GLIBC_TUNABLES" to "glibc.malloc.arena_max=8:glibc.malloc.mmap_threshold=131072:glibc.malloc.trim_threshold=65536"),
        )
        for (env in overrides) {
            var called = false
            assertFalse(useFixedMmapThreshold({ "Linux" }, env::get) { called = true; true })
            assertFalse(called)
        }
    }

    @Test
    fun unrelatedTunablesDoNotSetTheThreshold() {
        val env = mapOf("GLIBC_TUNABLES" to "glibc.malloc.arena_max=8:glibc.malloc.mmap_threshold_extra=123")
        assertTrue(useFixedMmapThreshold({ "Linux" }, env::get) { true })
    }

    @Test
    fun aMissingOrFailedCallIsHarmless() {
        assertFalse(useFixedMmapThreshold({ "Linux" }, { null }) { throw UnsatisfiedLinkError("no symbol") })
        assertFalse(useFixedMmapThreshold({ "Linux" }, { null }) { error("load failed") })
        assertFalse(useFixedMmapThreshold({ "Linux" }, { null }) { false })
    }

    // Fails without the call: once 16 MiB is freed, glibc keeps 1 MiB blocks in its arenas.
    @Test
    fun aBigFreeNoLongerKeepsLaterBlocksInTheArenas() {
        assumeTrue(System.getProperty("os.name") == "Linux")
        assumeTrue("glibc 2.33 or newer", runCatching { Native.load("c", Glibc::class.java).mallinfo2() }.isSuccess)

        // mallopt also turns off the adaptive threshold. Don't change the
        // allocator that the rest of this test JVM uses to measure memory.
        val java = File(System.getProperty("java.home"), "bin/java")
        val child = ProcessBuilder(java.path, "-cp", System.getProperty("java.class.path"), FixedMmapThresholdProbe::class.java.name)
            .redirectErrorStream(true).apply {
                environment().remove("MALLOC_MMAP_THRESHOLD_")
                environment().remove("GLIBC_TUNABLES")
            }.start()
        try {
            assertTrue("mallopt subprocess timed out", child.waitFor(15, TimeUnit.SECONDS))
            assertEquals(child.inputStream.bufferedReader().use { it.readText() }, 0, child.exitValue())
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }
}

internal interface Glibc : Library {
    fun mallinfo2(): MallInfo2ByValue
}

internal object FixedMmapThresholdProbe {
    private const val MIB = 1024L * 1024

    @JvmStatic
    fun main(args: Array<String>) {
        check(useFixedMmapThreshold()) { "glibc did not accept the mmap threshold" }
        val glibc = Native.load("c", Glibc::class.java)
        Native.free(Native.malloc(16 * MIB))
        val before = glibc.mallinfo2().hblkhd
        val blocks = List(16) { Native.malloc(MIB) }
        val mapped = glibc.mallinfo2().hblkhd - before
        blocks.forEach(Native::free)
        // Not all 16: free space already in an arena may serve some.
        check(mapped >= 8 * MIB) { "only $mapped bytes of 16 MiB were mapped" }
    }
}
