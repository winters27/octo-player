package app.winters.octo.diagnostics.crash

import app.winters.octo.subsonic.CrashAnswer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import java.io.IOException

// What one answer means for the report.
sealed interface CrashOutcome {
    data object Sent : CrashOutcome

    // Waiting: `until` is a time in milliseconds, Long.MAX_VALUE for the next
    // sign-in, 0 for the next start; `counted` adds a failed try.
    data class Wait(val until: Long, val counted: Boolean) : CrashOutcome

    data class Refused(val words: String?) : CrashOutcome

    data object TooOld : CrashOutcome

    // Too large: send again once with the details cut.
    data object Resend : CrashOutcome
}

object CrashAnswers {
    const val RESEND_BYTES = 128 * 1024
    const val DEFAULT_RETRY_SECONDS = 3_600.0
    const val MAX_RETRY_SECONDS = 7 * 86_400.0
    const val WORDS_UNITS = 300

    // The one table of answers.
    fun classify(answer: CrashAnswer, now: Long, canResend: Boolean): CrashOutcome {
        val code = answer.code
        return when {
            code == 200 -> if (storedJson(answer.body)) CrashOutcome.Sent else CrashOutcome.Wait(Long.MAX_VALUE, false)
            code in 300..399 -> CrashOutcome.Wait(Long.MAX_VALUE, false)
            code == 400 -> CrashOutcome.Refused(words(answer.body))
            code == 401 || code == 403 -> CrashOutcome.Wait(Long.MAX_VALUE, false)
            code == 404 || code == 405 || code == 410 -> CrashOutcome.TooOld
            code == 413 -> if (canResend) CrashOutcome.Resend else CrashOutcome.Refused(null)
            code == 429 -> CrashOutcome.Wait(now + (retrySeconds(answer) * 1000).toLong(), false)
            code in 400..599 -> CrashOutcome.Wait(0, true)
            else -> CrashOutcome.Wait(Long.MAX_VALUE, false)
        }
    }

    private fun parseObject(body: String): JsonObject? =
        runCatching { CrashJson.json.parseToJsonElement(body).jsonObject }.getOrNull()

    // A 200 that holds a JSON `stored` boolean: the server's own answer, not a
    // gateway's sign-in page or a captive portal.
    fun storedJson(body: String): Boolean =
        (parseObject(body)?.get("stored") as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull != null

    // The server's words for a refusal: its `message` or `error`, else the body's
    // text, cut; null when there is none.
    fun words(body: String): String? {
        val obj = parseObject(body)
        val said = obj?.let { (it["message"] as? JsonPrimitive)?.contentOrNull ?: (it["error"] as? JsonPrimitive)?.contentOrNull }
        val text = Cuts.trim(Cuts.singleLine(said ?: body))
        return Cuts.cutUnits(text, WORDS_UNITS).ifEmpty { null }
    }

    private fun retrySeconds(answer: CrashAnswer): Double {
        val fromBody = (parseObject(answer.body)?.get("retryAfter") as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        val fromHeader = answer.retryAfterHeader?.trim()?.toDoubleOrNull()
        return (fromBody ?: fromHeader ?: DEFAULT_RETRY_SECONDS).coerceIn(1.0, MAX_RETRY_SECONDS)
    }
}

class CrashSend(
    private val store: CrashReportStore,
    private val clients: CrashClients,
    private val poster: CrashPoster,
    private val facts: (String) -> ServerFacts?,
    private val switchOn: () -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
    // Where the post's network call runs; a test passes its own scheduler.
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val running = Mutex()
    private val tooOldTried = HashSet<String>()
    private val failedHere = HashSet<String>()

    data class PassResult(val sent: Int, val stoppedByNetwork: Boolean)

    // After a sign-in: reports waiting for one are due again, and everything that
    // failed in this process may be tried once more.
    fun onSignIn() {
        store.clearSignInWaits()
        synchronized(this) {
            failedHere.clear()
            tooOldTried.clear()
        }
    }

    private fun due(record: CrashRecord, now: Long): Boolean = synchronized(this) {
        when (record.state) {
            CrashState.Waiting -> record.retryAfter <= now && record.report.id !in failedHere
            CrashState.ServerTooOld -> record.serverId != null && record.serverId !in tooOldTried
            else -> false
        }
    }

    // One pass over what is due, one at a time: `launch` reports first, then the
    // oldest. One client per server, released in a `finally`; the pass stops at
    // the first network failure. Does nothing with the switch off.
    suspend fun pass(): PassResult = running.withLock {
        if (!switchOn()) return@withLock PassResult(0, false)
        var sent = 0
        val now = clock()
        for (record in store.list()) {
            if (record.state == CrashState.Waiting && now - record.storedAt > GIVE_UP_MS) {
                store.update(record.report.id) { it.copy(state = CrashState.GaveUp) }
            }
        }
        val candidates = store.list().filter { due(it, now) }.sortedWith(
            compareBy<CrashRecord> { if (it.report.kind == "launch") 0 else 1 }.thenBy { it.report.happenedAt }.thenBy { it.storedAt },
        )
        for ((serverId, records) in candidates.groupBy { it.serverId }) {
            val serverFacts = serverId?.let(facts)
            if (serverId == null || CrashRules.kept(serverFacts, true)) {
                for (record in records) store.update(record.report.id) { it.copy(state = CrashState.Kept) }
                continue
            }
            when (val opened = clients.open(serverId)) {
                ClientOpen.NoPassword -> {
                    for (record in records) store.update(record.report.id) { it.copy(state = CrashState.Waiting, retryAfter = Long.MAX_VALUE) }
                }
                ClientOpen.NeedsHttps -> Unit
                is ClientOpen.Ready -> try {
                    for ((index, record) in records.withIndex()) {
                        when (val step = sendOne(record, opened.client, serverFacts?.label)) {
                            Step.Sent -> sent++
                            Step.Went -> Unit
                            Step.TooOld -> {
                                for (rest in records.drop(index + 1)) {
                                    store.update(rest.report.id) { it.copy(state = CrashState.ServerTooOld) }
                                }
                                break
                            }
                            is Step.WaitServer -> {
                                for (rest in records.drop(index + 1)) {
                                    store.update(rest.report.id) { it.copy(state = CrashState.Waiting, retryAfter = step.until) }
                                }
                                break
                            }
                            Step.Stop -> return@withLock PassResult(sent, true)
                        }
                    }
                } finally {
                    opened.client.letGo()
                }
            }
        }
        PassResult(sent, false)
    }

    // The person's own "Send to <server label>" on one report that is kept, given
    // up on, refused or waiting. Null when the switch is off, the server does not
    // qualify, it cannot be opened, or the report is gone; else the state it ends
    // in.
    suspend fun sendNow(id: String): CrashState? = running.withLock {
        val record = store.get(id) ?: return@withLock null
        val serverId = record.serverId ?: return@withLock null
        val serverFacts = facts(serverId)
        if (CrashRules.kept(serverFacts, switchOn())) return@withLock null
        val opened = clients.open(serverId) as? ClientOpen.Ready ?: return@withLock null
        try {
            sendOne(record, opened.client, serverFacts?.label)
        } finally {
            opened.client.letGo()
        }
        store.get(id)?.state
    }

    private sealed interface Step {
        data object Sent : Step
        data object Went : Step
        data object TooOld : Step
        data class WaitServer(val until: Long) : Step
        data object Stop : Step
    }

    // Sends one report: the answer's row of the table, then the record's new
    // state. Stop when the server could not be reached.
    private suspend fun sendOne(record: CrashRecord, client: CrashClient, label: String?): Step {
        var report = record.report
        var resent = false
        while (true) {
            val answer = try {
                withContext(io) { poster.post(client, CrashJson.encode(report)) }
            } catch (e: IOException) {
                val tls = CrashTransport.isTls(e)
                markFailed(record, counted = tls)
                return Step.Stop
            }
            when (val outcome = CrashAnswers.classify(answer, clock(), canResend = !resent)) {
                CrashOutcome.Sent -> {
                    store.update(record.report.id) {
                        it.copy(state = CrashState.Sent, sentAt = clock(), sentTo = label, retryAfter = 0, words = null)
                    }
                    return Step.Sent
                }
                CrashOutcome.Resend -> {
                    report = report.copy(details = Cuts.cutBytes(report.details, CrashAnswers.RESEND_BYTES))
                    resent = true
                }
                is CrashOutcome.Refused -> {
                    store.update(record.report.id) { it.copy(state = CrashState.Refused, words = outcome.words) }
                    return Step.Went
                }
                CrashOutcome.TooOld -> {
                    synchronized(this) { record.serverId?.let { tooOldTried.add(it) } }
                    store.update(record.report.id) { it.copy(state = CrashState.ServerTooOld) }
                    return Step.TooOld
                }
                is CrashOutcome.Wait -> {
                    val now = clock()
                    if (outcome.counted || outcome.until == 0L) synchronized(this) { failedHere.add(record.report.id) }
                    store.update(record.report.id) { current ->
                        val tries = current.tries + if (outcome.counted) 1 else 0
                        val gaveUp = tries >= MAX_TRIES || now - current.storedAt > GIVE_UP_MS
                        current.copy(
                            state = if (gaveUp) CrashState.GaveUp else CrashState.Waiting,
                            tries = tries,
                            retryAfter = outcome.until,
                        )
                    }
                    return if (!outcome.counted && (outcome.until == Long.MAX_VALUE || outcome.until > now)) Step.WaitServer(outcome.until) else Step.Went
                }
            }
        }
    }

    // A network failure: waiting until the next start; a TLS one also counts as
    // a failed try.
    private fun markFailed(record: CrashRecord, counted: Boolean) {
        synchronized(this) { failedHere.add(record.report.id) }
        store.update(record.report.id) { current ->
            val tries = current.tries + if (counted) 1 else 0
            val gaveUp = tries >= MAX_TRIES || clock() - current.storedAt > GIVE_UP_MS
            current.copy(state = if (gaveUp) CrashState.GaveUp else CrashState.Waiting, tries = tries, retryAfter = 0)
        }
    }

    companion object {
        const val MAX_TRIES = 10
        const val GIVE_UP_MS = 30L * 86_400_000L
    }
}
