package app.winters.octo.diagnostics.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class JvmCrashTextTest {
    private fun frame(cls: String, method: String, line: Int) = StackTraceElement(cls, method, "F.kt", line)

    private class Boom : RuntimeException() {
        override val message: String get() = throw IllegalStateException("no message")
    }

    @Test
    fun theHeaderIsOneLineWithCleanedTokens() {
        assertEquals("time=t thread=main at=5 version=1.0_b build=unknown system=a b", JvmCrashText.header("t", "main", 5, "1.0 b", "", "a\nb"))
    }

    @Test
    fun theEscapesRoundTripBackslashesAndBreaks() {
        assertEquals("a\\\\b\\n", JvmCrashText.escape("a\\b\n"))
        val text = "a\\b\nc\rd C:\\new \"q\" {\"k\":1}"
        assertEquals(text, JvmCrashText.unescape(JvmCrashText.escape(text)))
    }

    @Test
    fun aNoteReadsBackWithItsHeaderMessagesAndCause() {
        val inner = java.io.IOException("inner")
        val error = IllegalStateException("bad\\path C:\\new\nline2 \"q\" {\"k\":1}", inner)
        val note = JvmCrashText.note("12:00", "main", 1L, "1.14.0", "1140", "Android 15", error)
        val read = JvmCrashText.parse(note)!!
        assertEquals("1.14.0", read.header.version)
        assertEquals("Android 15", read.header.system)
        assertEquals(1L, read.header.atMs)
        assertEquals(listOf("java.lang.IllegalStateException", "java.io.IOException"), read.chain.map { it.className })
        assertEquals("bad\\path C:\\new\nline2 \"q\" {\"k\":1}", read.chain[0].message)
        assertEquals("inner", read.chain[1].message)
        assertTrue(read.chain[1].more > 0)
        assertTrue(JvmCrashText.render(read).contains("... ${read.chain[1].more} more"))
    }

    @Test
    fun aHugeMessageIsCutToEightThousandBytesAndTheNoteStaysUnderItsCap() {
        val note = JvmCrashText.write(RuntimeException("m".repeat(20_000)))
        val message = note.lines().first { it.startsWith("message=") }.removePrefix("message=")
        assertTrue(Cuts.utf8Size(message) <= JvmCrashText.MESSAGES_BYTES)
        assertTrue(Cuts.utf8Size(note) <= JvmCrashText.NOTE_BYTES)
    }

    @Test
    fun aJsonInputTailIsLeftOutOfTheMessage() {
        val error = RuntimeException("Unexpected end\nJSON input: {\"secret\":1}")
        assertEquals("Unexpected end", JvmCrashText.messageOf(error))
        assertFalse(JvmCrashText.write(error).contains("secret"))
        assertNull(JvmCrashText.messageOf(Boom()))
    }

    @Test
    fun aCauseLoopEndsAtTheFirstRepeat() {
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        val read = JvmCrashText.parse(JvmCrashText.write(a))!!
        assertEquals(2, read.chain.size)
    }

    @Test
    fun aThrowingGetMessageStillWritesTheBlock() {
        val read = JvmCrashText.parse(JvmCrashText.write(Boom()))!!
        assertNull(read.chain.single().message)
    }

    @Test
    fun anOuterTraceOf1024FramesIsCutTo256AndCountsTheRest() {
        val outer = RuntimeException("outer", java.io.IOException("inner").apply { stackTrace = arrayOf(frame("x.Y", "z", 1)) })
        outer.stackTrace = Array(1_024) { frame("a.B", "m$it", it) }
        val read = JvmCrashText.parse(JvmCrashText.write(outer))!!
        val first = read.chain[0]
        assertTrue(first.frames.size <= JvmCrashText.OUTER_FRAMES)
        assertTrue(first.cut > 0)
        assertEquals(1_024, first.total)
        assertNotNull(read.chain[1].frames.firstOrNull())
    }

    @Test
    fun suppressedThrowablesComeLastAndAtMostThreeAreKept() {
        val error = RuntimeException("main")
        repeat(5) { error.addSuppressed(IllegalArgumentException("s$it")) }
        val read = JvmCrashText.parse(JvmCrashText.write(error))!!
        assertEquals(JvmBlockKind.Suppressed, read.blocks.last().kind)
        assertEquals(JvmCrashText.SUPPRESSED_KEPT, read.blocks.count { it.kind == JvmBlockKind.Suppressed })
        assertEquals(1, read.chain.size)
    }

    @Test
    fun aThreeLevelChainOfLongFramesAndCjkMessagesStaysWithinTheBudgets() {
        fun trace(prefix: String) = Array(200) { StackTraceElement("p.$prefix", "m" + "x".repeat(150) + it, "F.kt", it) }
        val inner = RuntimeException("\u4E2D".repeat(5_000)).apply { stackTrace = trace("C") }
        val mid = RuntimeException("\u6587".repeat(5_000), inner).apply { stackTrace = trace("B") }
        val outer = RuntimeException("\u5B57".repeat(5_000), mid).apply { stackTrace = trace("A") }
        val note = JvmCrashText.write(outer)
        assertTrue(Cuts.utf8Size(note) <= JvmCrashText.NOTE_BYTES)
        val messages = note.lines().filter { it.startsWith("message=") }.map { it.removePrefix("message=") }
        assertEquals(3, messages.size)
        assertTrue(messages.sumOf { Cuts.utf8Size(it) } <= JvmCrashText.MESSAGES_BYTES)
        assertTrue(messages.none { it.contains('�') })
        val read = JvmCrashText.parse(note)!!
        assertEquals(3, read.chain.size)
        assertTrue(read.chain[2].frames.size >= 20)
        assertTrue(read.chain.all { it.frames.isNotEmpty() })
        assertTrue(read.chain[0].cut > 0)
    }

    @Test
    fun aTextWithNoThrowableReadsAsNothing() {
        assertNull(JvmCrashText.parse(""))
        assertNull(JvmCrashText.parse("time=t thread=main at=1"))
    }

    @Test
    fun framesRebuiltFromTheNoteGiveTheLiveSignature() {
        val shared = arrayOf(frame("p.B", "b1", 3), frame("p.B", "b2", 4))
        val inner = IllegalStateException("inner").apply {
            stackTrace = arrayOf(frame("app.winters.octo.audio.Mixer", "ring", 10), frame("p.A", "a2", 11)) + shared
        }
        val outer = RuntimeException(null, inner).apply { stackTrace = arrayOf(frame("p.C", "c1", 1), frame("p.C", "c2", 2)) + shared }
        val read = JvmCrashText.parse(JvmCrashText.note("t", "main", 1, "1", "1", "s", outer))!!
        assertEquals(2, read.chain[1].more)
        val summary = JvmCrashText.summarize("android", "crash", read)!!
        val live = CrashSignature.jvm(
            "android", "crash", outer.javaClass.name, inner.javaClass.name,
            inner.stackTrace.map { JvmFrame.parse(it.toString()) },
        )
        assertEquals(live, summary.signature)
        assertEquals("IllegalStateException", summary.problem)
        assertEquals("Mixer.ring", summary.place)
        assertEquals("ring", summary.placeShort)
        assertEquals("java.lang.IllegalStateException", summary.top.first())
        assertEquals("at app.winters.octo.audio.Mixer.ring(F.kt:10)", summary.top[1])
    }

    @Test
    fun theMessageIsTheInnermostNonBlankElseTheNearestOuter() {
        val inner = RuntimeException("  ")
        val outer = RuntimeException("outer message", inner)
        val read = JvmCrashText.parse(JvmCrashText.write(outer))!!
        assertEquals("outer message", JvmCrashText.summarize("android", "crash", read)!!.message)
    }

    @Test
    fun aNestedClassNameGivesItsSimpleNameAndItsType() {
        assertEquals("Inner", JvmCrashText.simpleName("pkg.Outer\$Inner"))
        assertEquals("Outer", JvmCrashText.simpleName("pkg.Outer\$1"))
        assertEquals("Outer", JvmCrashText.typeName("pkg.Outer\$Inner\$1"))
    }

    @Test
    fun fairSharesKeepWhatFitsAndSplitTheRestAmongTheLarger() {
        assertEquals(listOf(10, 70, 70), JvmCrashText.fairShares(listOf(10, 100, 100), 150))
        assertEquals(listOf(10, 20), JvmCrashText.fairShares(listOf(10, 20), 100))
    }
}
