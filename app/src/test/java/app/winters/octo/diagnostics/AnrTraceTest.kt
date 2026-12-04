package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnrTraceTest {
    @Test
    fun theSubjectAndTheMainThreadBlockAreKept() {
        val r = AnrTrace.read(ANR_TRACE)
        assertEquals("input", r.subjectKind)
        assertTrue(r.lines.first().startsWith("Subject: Input dispatching timed out"))
        assertTrue(r.lines.contains("\"main\" prio=5 tid=1 Waiting"))
        assertFalse(r.lines.any { "Binder" in it || "BinderProxy" in it })
        assertEquals(
            listOf("java.lang.Object.wait(Native method)", "app.winters.octo.sync.Waiter.block(Waiter.kt:12)", "app.winters.octo.MainActivity.onResume(MainActivity.kt:40)"),
            r.frames,
        )
    }

    @Test
    fun theKeyLinesNameTheMainThreadsFirstFramesAndNoKindWhenTheAppIsInThem() {
        val keys = AnrTrace.keyLines(AnrTrace.read(ANR_TRACE))
        assertEquals("anr", keys.first())
        assertTrue(keys.contains("app.winters.octo.sync.Waiter.block"))
        assertFalse(keys.contains("input"))
    }

    @Test
    fun aStallWithNoAppFrameAddsTheKindOfWork() {
        val text = "Subject: Broadcast of Intent { act=x }\n\n\"main\" prio=5 tid=1 Waiting\n  at android.os.MessageQueue.nativePollOnce(Native method)\n"
        val keys = AnrTrace.keyLines(AnrTrace.read(text))
        assertEquals("broadcast", keys.last())
    }

    @Test
    fun aServiceStallNamesItsClassWithDigitsFolded() {
        val a = AnrTrace.read("Subject: executing service app.winters.octo/.sync.SyncService7\n")
        val b = AnrTrace.read("Subject: executing service app.winters.octo/.sync.SyncService12\n")
        assertTrue(a.subjectKind, a.subjectKind.startsWith("service SyncService"))
        assertEquals(a.subjectKind, b.subjectKind)
    }

    @Test
    fun theLinesAreCappedAt200AndTheSubjectAt300Characters() {
        val frames = (1..300).joinToString("\n") { "  at app.winters.octo.A.m$it(A.kt:$it)" }
        val r = AnrTrace.read("Subject: ${"s".repeat(500)}\n\n\"main\" prio=5 tid=1 Waiting\n$frames\n")
        assertEquals(200, r.lines.size)
        assertEquals(300, r.subject?.length)
    }

    @Test
    fun windowsLineEndsAndAnEmptyTraceRead() {
        assertEquals(3, AnrTrace.read(ANR_TRACE.replace("\n", "\r\n")).frames.size)
        val none = AnrTrace.read("")
        assertTrue(none.lines.isEmpty())
        assertNull(none.subject)
        assertEquals("other", none.subjectKind)
    }
}
