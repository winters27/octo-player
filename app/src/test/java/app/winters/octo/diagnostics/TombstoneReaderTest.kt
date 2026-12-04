package app.winters.octo.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TombstoneReaderTest {
    @Test
    fun theSignalAbortMessageCausesAndCrashingThreadAreRead() {
        val t = checkNotNull(TombstoneReader.read(tombstoneSample()))
        assertEquals("SIGABRT", t.signal)
        assertEquals("SI_TKILL", t.codeName)
        assertEquals("Fatal signal 6 (SIGABRT), code -1 in tid 4242 at 0x7f12ab34cd (RenderThread)", t.abortMessage)
        assertEquals(listOf("cause 1"), t.causes)
        assertEquals(100L, t.threadId)
        assertEquals("RenderThread", t.threadName)
        assertEquals(2, t.frames.size)
        assertEquals("AudioEngine::render(float*)", t.frames[1].function)
    }

    @Test
    fun keyLinesFoldTheAbortMessageAndSkipTheSystemLibraries() {
        val t = checkNotNull(TombstoneReader.read(tombstoneSample()))
        assertEquals(
            listOf("SIGABRT", "Fatal signal # (SIGABRT), code # in tid # at # (RenderThread)", "libaudio.so!AudioEngine::render(float*)"),
            TombstoneReader.keyLines(t),
        )
        assertEquals("libaudio.so!AudioEngine::render(float*)", TombstoneReader.place(t))
        assertEquals("AudioEngine::render(float*)", TombstoneReader.placeShort(t))
    }

    @Test
    fun aFrameIsATextTheScrubKeepsWhole() {
        val t = checkNotNull(TombstoneReader.read(tombstoneSample()))
        assertEquals("at libaudio.so!AudioEngine::render(float*)+0x40", TombstoneReader.frameText(t.frames[1]))
        assertEquals("at libc.so+0x1234", TombstoneReader.frameText(NativeFrame(LIBC, null, 0, 0x1234)))
        assertEquals("at unknown+0x0", TombstoneReader.frameText(NativeFrame(null, "", 0, 0)))
    }

    @Test
    fun fieldsInAnyOrderAndUnknownWireTypesStillRead() {
        val t = checkNotNull(TombstoneReader.read(tombstoneSample(threadFirst = true)))
        assertEquals("RenderThread", t.threadName)
        assertEquals("SIGABRT", t.signal)
    }

    @Test
    fun truncatedBytesReturnWhatWasRead() {
        val whole = tombstoneSample()
        val cut = whole.copyOf(whole.size - 30)
        val t = checkNotNull(TombstoneReader.read(cut))
        assertEquals("SIGABRT", t.signal)
    }

    @Test
    fun noBytesAndGarbageAreNoTombstone() {
        assertNull(TombstoneReader.read(ByteArray(0)))
        assertNull(TombstoneReader.read(ByteArray(10) { 0xFF.toByte() }))
        assertNull(TombstoneReader.read(ByteArray(5 * 1024 * 1024)))
    }

    @Test
    fun framesAndCausesAreCapped() {
        val t = checkNotNull(TombstoneReader.read(tombstoneSample(extraFrames = 100, causes = 12)))
        assertEquals(64, t.frames.size)
        assertEquals(8, t.causes.size)
    }

    @Test
    fun anAbortWithNoSignalNameStillKeysOnTheMessage() {
        val bytes = Proto.str(14, "no signal here") + Proto.num(6, 1)
        val t = checkNotNull(TombstoneReader.read(bytes))
        assertNull(t.signal)
        assertEquals("unknown", TombstoneReader.keyLines(t).first())
    }

    @Test
    fun withoutATombstoneTheKeyLinesAreTheSignalAlone() {
        assertEquals(listOf("SIGSEGV"), TombstoneReader.keyLinesFor("SIGSEGV"))
    }

    @Test
    fun theRenderedTextHasTheSignalCausesAndFrames() {
        val text = TombstoneReader.render(checkNotNull(TombstoneReader.read(tombstoneSample())))
        assertTrue(text, text.startsWith("Signal: SIGABRT (SI_TKILL)\nAbort message: Fatal signal 6"))
        assertTrue(text, "Cause: cause 1" in text)
        assertTrue(text, "Crashing thread: RenderThread" in text)
        assertNotNull(Regex("\tat libaudio.so!AudioEngine::render\\(float\\*\\)\\+0x40").find(text))
    }
}
