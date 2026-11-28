package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch

class RollingLogTest {
    @get:Rule
    val tmp = TemporaryFolder()

    // 63 characters and the LF: 64 bytes a line.
    private fun line(n: Int) = "line-${n.toString().padStart(4, '0')}".padEnd(63, '.')

    // 3 KB of lines at a 1 KB cap: the file stays within the cap plus one
    // line, the one before it is memory.log.1, nothing older is kept, and the
    // last lines read across both, oldest first.
    @Test
    fun rollsAtTheCapAndReadsBothFilesOldestFirst() {
        val dir = tmp.newFolder("logs")
        val log = RollingLog(dir, capBytes = 1024)
        for (n in 1..48) log.append(line(n))
        val current = File(dir, "memory.log")
        assertTrue("memory.log is ${current.length()} bytes", current.length() <= 1024 + 64)
        assertTrue(File(dir, "memory.log.1").isFile)
        assertFalse(File(dir, "memory.log.2").exists())
        assertEquals((29..48).map(::line), log.lastLines(20))
        assertEquals((44..48).map(::line), log.lastLines(5))
        log.append("a\nb")
        assertEquals(listOf("a b"), log.lastLines(1))
    }

    // A folder that cannot be made: lines are lost, nothing throws, nothing
    // is read.
    @Test
    fun aFolderThatCannotBeMadeLosesLinesWithoutThrowing() {
        val blocker = tmp.newFile("not-a-folder")
        val log = RollingLog(File(blocker, "logs"), capBytes = 1024)
        log.append(line(1))
        assertEquals(emptyList<String>(), log.lastLines(5))
    }

    // Every log of one folder, however the folder is spelled, takes the same
    // lock; another folder's log takes its own.
    @Test
    fun logsOfOneFolderShareOneLock() {
        val dir = tmp.newFolder("logs")
        val other = tmp.newFolder("other")
        val first = RollingLog(dir)
        assertSame(first.lock, RollingLog(File(dir, "../${dir.name}"), name = "other.log").lock)
        assertSame(first.lock, RollingLog(dir.absoluteFile).lock)
        assertNotSame(first.lock, RollingLog(other).lock)
    }

    // A stress run beside the lock pin above: two logs on one folder,
    // appended to from four threads. Every kept line is whole and appears
    // once, each thread's lines stay in order, and the number kept equals one
    // log's alone, so no roll happened twice or was skipped. Lines are all the
    // same length, which makes that number depend only on how many lines were
    // written.
    @Test
    fun twoLogsOnOneFolderNeverLoseSplitOrDoubleALine() {
        val threads = 4
        val perThread = 1_500
        val width = 31
        fun line(thread: Int, n: Int) = "t$thread-${n.toString().padStart(5, '0')}".padEnd(width, '.')
        val alone = tmp.newFolder("alone")
        val one = RollingLog(alone, capBytes = 512)
        repeat(threads * perThread) { one.append(line(0, it)) }
        val expected = one.lastLines(Int.MAX_VALUE).size

        val shared = tmp.newFolder("shared")
        val logs = listOf(RollingLog(shared, capBytes = 512), RollingLog(shared, capBytes = 512))
        val go = CountDownLatch(1)
        val workers = (0 until threads).map { thread ->
            Thread {
                go.await()
                repeat(perThread) { logs[thread % 2].append(line(thread, it)) }
            }
        }
        workers.forEach { it.start() }
        go.countDown()
        workers.forEach { it.join(10_000) }
        assertFalse(workers.any { it.isAlive })

        val kept = logs[0].lastLines(Int.MAX_VALUE)
        assertEquals(expected, kept.size)
        val whole = Regex("t\\d-\\d{5}\\.+")
        assertTrue(kept.filterNot { it.length == width && whole.matches(it) }.toString(), kept.all { it.length == width && whole.matches(it) })
        assertEquals(kept.size, kept.toSet().size)
        for (thread in 0 until threads) {
            val mine = kept.filter { it.startsWith("t$thread-") }
            assertEquals(mine.sorted(), mine)
        }
        assertFalse(File(shared, "memory.log.2").exists())
    }
}
