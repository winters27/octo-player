package app.winters.octo.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// The rule for when a connection behind the screen lets go, on a clock the
// test gives.
class BackgroundReleaseTest {
    @Test
    fun neverWhileInFront() {
        val rule = BackgroundRelease()
        rule.inFront = true
        assertNull(rule.dueAt(1_000))
        rule.acted(0)
        assertNull(rule.dueAt(60_000))
    }

    @Test
    fun atOnceWhenNothingWasAsked() {
        assertEquals(100L, BackgroundRelease().dueAt(100))
    }

    @Test
    fun theSettleTimeAfterTheLastThingAsked() {
        val rule = BackgroundRelease()
        rule.acted(1_000)
        assertEquals(6_000L, rule.dueAt(2_000))
        assertEquals(9_000L, rule.dueAt(9_000))
    }

    @Test
    fun neverWhileAnAnswerIsToCome() {
        val rule = BackgroundRelease()
        rule.acted(1_000)
        rule.started()
        rule.started()
        rule.answered(2_000)
        assertNull(rule.dueAt(60_000))
    }

    @Test
    fun theSettleTimeRestartsAtEachAnswer() {
        val rule = BackgroundRelease()
        rule.acted(1_000)
        rule.started()
        rule.answered(61_000)
        assertEquals(66_000L, rule.dueAt(62_000))
        assertEquals(70_000L, rule.dueAt(70_000))
    }

    @Test
    fun theConnectionComingUpStartsNoSettleTime() {
        val rule = BackgroundRelease()
        rule.started()
        assertNull(rule.dueAt(10))
        rule.finished()
        assertEquals(20L, rule.dueAt(20))
    }

    @Test
    fun moreEndsThanStartsNeverHideALaterStart() {
        val rule = BackgroundRelease()
        rule.finished()
        rule.answered(0)
        rule.started()
        assertNull(rule.dueAt(100_000))
    }

    @Test
    fun theSettleTimeIsSettable() {
        val rule = BackgroundRelease(settleMs = 50)
        rule.acted(0)
        assertEquals(50L, rule.dueAt(10))
    }
}
