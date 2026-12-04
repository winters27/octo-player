package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Test

class EventWatchdogTest {
    private class Rig(debugging: Boolean = false, val stack: Array<StackTraceElement> = arrayOf(StackTraceElement("app.Main", "run", "Main.kt", 1))) {
        var now = 0L
        var count = 0L
        val frozen = ArrayList<Array<StackTraceElement>>()
        val engine = ArrayList<Long>()
        val dog = EventWatchdog(
            post = { },
            stackOf = { stack },
            nowMs = { now },
            onFreeze = { frozen += it },
            engineReader = { count },
            onEngine = { engine += it },
            debugging = debugging,
        )

        fun tickTo(end: Long, step: Long = 1000) {
            while (now < end) {
                now += step
                dog.tick()
            }
        }
    }

    @Test
    fun aPostThatWaitsFiveSecondsOnTimeIsAFreeze() {
        val r = Rig()
        r.dog.tick()
        r.tickTo(4000)
        assertEquals(0, r.frozen.size)
        r.tickTo(5000)
        assertEquals(1, r.frozen.size)
        r.tickTo(9000)
        assertEquals(1, r.frozen.size)
    }

    @Test
    fun aLateTickDropsThePendingPostAndRearms() {
        val r = Rig()
        r.dog.tick()
        r.tickTo(2000)
        r.now = 20_000
        r.dog.tick()
        r.tickTo(25_000)
        assertEquals(0, r.frozen.size)
        r.tickTo(26_000)
        assertEquals(1, r.frozen.size)
    }

    @Test
    fun aStackIdleInGetNextEventIsNotAFreeze() {
        val r = Rig(stack = arrayOf(StackTraceElement("java.awt.EventQueue", "getNextEvent", "EventQueue.java", 1)))
        r.dog.tick()
        r.tickTo(9000)
        assertEquals(0, r.frozen.size)
    }

    @Test
    fun underTheDebuggerNoFreezeIsDeclaredButTheEngineIsStillRead() {
        val r = Rig(debugging = true)
        r.dog.tick()
        r.tickTo(9000)
        r.count = 2
        r.tickTo(10_000)
        assertEquals(0, r.frozen.size)
        assertEquals(listOf(2L), r.engine)
    }

    @Test
    fun aRiseInTheEngineCountIsReportedOnce() {
        val r = Rig()
        r.dog.tick()
        r.count = 3
        r.tickTo(1000)
        r.tickTo(2000)
        assertEquals(listOf(3L), r.engine)
    }
}
