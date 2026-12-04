package app.winters.octo.diagnostics

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HeldSpansTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun spans() = HeldSpans(File(folder.root, "launch-held.json"))

    @Test
    fun aSpanIsKeptAndReadBackExactly() {
        assertTrue(spans().add("a", 1_000, 5_000))
        assertTrue(spans().add("b", 2_000, 9_000))
        assertEquals(mapOf("a" to (1_000L to 5_000L), "b" to (2_000L to 9_000L)), spans().read())
    }

    @Test
    fun keepOnlyDropsTheOthers() {
        spans().add("a", 1, 2)
        spans().add("b", 3, 4)
        assertTrue(spans().keepOnly(setOf("b")))
        assertEquals(setOf("b"), spans().read().keys)
    }

    @Test
    fun anUnreadableFileIsNoSpans() {
        File(folder.root, "launch-held.json").writeText("not json")
        assertTrue(spans().read().isEmpty())
    }

    @Test
    fun aFileThatCannotBeWrittenAnswersFalse() {
        val blocked = HeldSpans(File(folder.newFile("in-the-way"), "launch-held.json"))
        assertFalse(blocked.add("a", 1, 2))
    }
}
