package app.winters.octo.desktop.system

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.util.Locale

// The C heap that Skia and the JVM's own allocations share: the bytes handed
// out and the bytes the system holds committed for it. The two differ when
// freed blocks stay committed.
data class CheapHeap(val allocatedBytes: Long, val committedBytes: Long) {
    // As the memory line writes it: allocated/committed in MB, one decimal.
    fun text(): String = "${mb(allocatedBytes)}/${mb(committedBytes)}"

    private fun mb(bytes: Long) = String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))
}

// The field as the memory line writes it, "?" when it could not be read.
internal fun cheapText(heap: CheapHeap?): String = heap?.text() ?: "?"

// The C heap now, or null where it cannot be read (macOS, or a failed call).
// On Windows this is the summary of the process heap; the heap is never
// walked, because a walk holds the heap's lock and a thread of the JVM that
// needs the lock at its next safepoint waits for it forever.
fun readCheapHeap(): CheapHeap? = runCatching {
    when {
        Platform.isWindows() -> windowsCheapHeap()
        Platform.isLinux() -> linuxCheapHeap()
        else -> null
    }
}.getOrNull()

private interface Kernel32 : Library {
    fun GetProcessHeap(): Pointer?

    fun HeapSummary(heap: Pointer?, flags: Int, summary: Pointer?): Boolean
}

private val kernel32: Kernel32 by lazy { Native.load("kernel32", Kernel32::class.java) }

// HEAP_SUMMARY on 64-bit Windows: cb (4 bytes and 4 of padding), then
// cbAllocated, cbCommitted, cbReserved and cbMaxReserve (8 bytes each).
private fun windowsCheapHeap(): CheapHeap {
    val summary = Memory(40)
    summary.clear()
    summary.setInt(0, 40)
    check(kernel32.HeapSummary(kernel32.GetProcessHeap(), 0, summary)) { "the process heap could not be read" }
    return CheapHeap(allocatedBytes = summary.getLong(8), committedBytes = summary.getLong(16))
}

// glibc's mallinfo2: ten size_t counters.
@Structure.FieldOrder("arena", "ordblks", "smblks", "hblks", "hblkhd", "usmblks", "fsmblks", "uordblks", "fordblks", "keepcost")
open class MallInfo2 : Structure() {
    @JvmField var arena: Long = 0

    @JvmField var ordblks: Long = 0

    @JvmField var smblks: Long = 0

    @JvmField var hblks: Long = 0

    @JvmField var hblkhd: Long = 0

    @JvmField var usmblks: Long = 0

    @JvmField var fsmblks: Long = 0

    @JvmField var uordblks: Long = 0

    @JvmField var fordblks: Long = 0

    @JvmField var keepcost: Long = 0

}

// The same counters as a return value.
class MallInfo2ByValue : MallInfo2(), Structure.ByValue

private interface LibC : Library {
    fun mallinfo2(): MallInfo2ByValue
    fun gnu_get_libc_version(): String
    fun mallopt(option: Int, value: Int): Int
}

private val libc: LibC by lazy { Native.load("c", LibC::class.java) }

private const val M_MMAP_THRESHOLD = -3

// glibc raises its mmap threshold when a big mapped block is freed, and its
// trim threshold with it. After startup, cover-sized buffers were going into
// arenas that held onto their freed space. With the mmap threshold fixed at
// 256 KiB, neither rises, and the app held 205 to 216 MiB less (about 705 to
// 495) in two pairs of 4-minute runs with the window open. Capping the
// arenas from here came too late on the PC measured: the JVM had 23 by now,
// past the 8 where glibc settles its limit. Leaves a threshold the listener
// set alone.
internal fun useFixedMmapThreshold(
    osName: () -> String? = { System.getProperty("os.name") },
    env: (String) -> String? = System::getenv,
    setThreshold: () -> Boolean = {
        libc.gnu_get_libc_version()
        libc.mallopt(M_MMAP_THRESHOLD, 256 * 1024) == 1
    },
): Boolean = runCatching {
    osName() == "Linux" &&
        env("MALLOC_MMAP_THRESHOLD_") == null &&
        env("GLIBC_TUNABLES")?.split(':')?.none { it.substringBefore('=') == "glibc.malloc.mmap_threshold" } != false &&
        setThreshold()
}.getOrDefault(false)

// A read that is tried until it fails once and not again: mallinfo2 needs
// glibc 2.33, and on an older glibc or musl the missing function would
// otherwise be looked up again at every memory line.
internal class ReadOnceFailed<T : Any>(private val read: () -> T) {
    @Volatile private var failed = false

    fun get(): T? {
        if (failed) return null
        return try {
            read()
        } catch (e: Throwable) {
            failed = true
            null
        }
    }
}

private val linuxReader = ReadOnceFailed {
    val info = libc.mallinfo2()
    CheapHeap(allocatedBytes = info.uordblks + info.hblkhd, committedBytes = info.arena + info.hblkhd)
}

private fun linuxCheapHeap(): CheapHeap? = linuxReader.get()
