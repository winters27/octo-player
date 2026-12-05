package app.winters.octo.desktop.system

import java.lang.management.ManagementFactory

fun isDebugging(): Boolean =
    ManagementFactory.getRuntimeMXBean().inputArguments.any { it.startsWith("-agentlib:jdwp") || it.startsWith("-Xrunjdwp") }

class EventWatchdog(
    private val post: (Runnable) -> Unit,
    private val stackOf: () -> Array<StackTraceElement>?,
    private val nowMs: () -> Long,
    private val onFreeze: (Array<StackTraceElement>) -> Unit,
    private val engineReader: () -> Long,
    private val onEngine: (Long) -> Unit,
    private val debugging: Boolean = isDebugging(),
    private val tickMs: Long = 1000,
    private val freezeMs: Long = 5000,
    private val lateMs: Long = 2000,
) {
    private var lastTick = Long.MIN_VALUE
    @Volatile private var postedAt = Long.MIN_VALUE
    @Volatile private var answeredAt = Long.MIN_VALUE
    private var reported = false
    private var lastEngine = 0L

    fun tick() {
        val now = nowMs()
        val onTime = lastTick == Long.MIN_VALUE || now - lastTick <= tickMs + lateMs
        lastTick = now
        val count = runCatching { engineReader() }.getOrDefault(lastEngine)
        if (count > lastEngine) {
            lastEngine = count
            runCatching { onEngine(count) }
        }
        if (debugging) return
        if (!onTime) {
            postedAt = Long.MIN_VALUE
            reported = false
            return
        }
        val pending = postedAt
        if (pending == Long.MIN_VALUE) {
            postedAt = now
            reported = false
            post(Runnable { postedAt = Long.MIN_VALUE; answeredAt = nowMs() })
            return
        }
        if (!reported && now - pending >= freezeMs) {
            val stack = stackOf() ?: return
            if (idle(stack)) return
            reported = true
            runCatching { onFreeze(stack) }
        }
    }

    // A thread waiting for its next event is not stuck.
    private fun idle(stack: Array<StackTraceElement>): Boolean =
        stack.take(6).any { it.className == "java.awt.EventQueue" && it.methodName == "getNextEvent" }

    fun start(): Thread = Thread({
        while (!Thread.currentThread().isInterrupted) {
            runCatching { tick() }
            try {
                Thread.sleep(tickMs)
            } catch (_: InterruptedException) {
                return@Thread
            }
        }
    }, "octo-watchdog").apply { isDaemon = true; start() }
}
