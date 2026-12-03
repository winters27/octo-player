package app.winters.octo.diagnostics.crash

import app.winters.octo.diagnostics.DetailsScrub
import app.winters.octo.diagnostics.ScrubConfig
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest
import java.time.Instant
import java.time.temporal.ChronoUnit

// The report, the one shape every app sends. `os` is the desktop's operating
// system and null elsewhere; `message` is null when the error had none.
@Serializable
data class CrashReport(
    val schema: Int = 1,
    val id: String,
    val platform: String,
    val os: String? = null,
    val appVersion: String,
    val build: String,
    val system: String,
    val kind: String,
    val happenedAt: String,
    val signature: String,
    val title: String,
    val problem: String,
    val place: String,
    val message: String? = null,
    val top: List<String>,
    val details: String,
)

@Serializable
enum class CrashState {
    @SerialName("held") Held,
    @SerialName("waiting") Waiting,
    @SerialName("sent") Sent,
    @SerialName("refused") Refused,
    @SerialName("serverTooOld") ServerTooOld,
    @SerialName("kept") Kept,
    @SerialName("gaveUp") GaveUp,
}

// A report as the device keeps it: the uploaded report fields in `report` (only
// those are sent) and the sending state around them. `retryAfter` is a time in
// milliseconds; Long.MAX_VALUE means until the next sign-in. `releaseAt` is
// the time a held report may be released, 0 for none. `storedAt` is when the
// record was first stored.
@Serializable
data class CrashRecord(
    val report: CrashReport,
    val serverId: String? = null,
    val state: CrashState,
    val tries: Int = 0,
    val retryAfter: Long = 0,
    val releaseAt: Long = 0,
    val sentAt: Long? = null,
    val sentTo: String? = null,
    val words: String? = null,
    val storedAt: Long = 0,
)

object CrashJson {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = true
    }

    fun encode(report: CrashReport): String = json.encodeToString(CrashReport.serializer(), report)

    fun encode(record: CrashRecord): String = json.encodeToString(CrashRecord.serializer(), record)

    fun decodeRecord(text: String): CrashRecord? = runCatching { json.decodeFromString(CrashRecord.serializer(), text) }.getOrNull()
}

object CrashIds {
    // The namespace every report id is made under.
    const val NAMESPACE = "6ba7b811-9dad-11d1-80b4-00c04fd430c8"

    // The id of one item of one install: a name-based (version 5) UUID of
    // `<install id>:<item key>`, lowercase and hyphenated. Collecting the same
    // item again gives the same id; another install gives another.
    fun reportId(installId: String, itemKey: String): String = uuidV5(NAMESPACE, "$installId:$itemKey")

    fun uuidV5(namespace: String, name: String): String {
        val digest = MessageDigest.getInstance("SHA-1")
        val ns = namespace.replace("-", "")
        for (i in 0 until 16) digest.update(ns.substring(i * 2, i * 2 + 2).toInt(16).toByte())
        digest.update(name.toByteArray(Charsets.UTF_8))
        val bytes = digest.digest().copyOf(16)
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x50).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        val hex = bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
    }
}

object CrashTitle {
    const val UNITS = 120
    const val KEPT_RUNNING = " (kept running)"

    // `<App> <version>: <problem> in <place>`; `error` titles end with ` (kept
    // running)`. Over 120 units: drop the place's type (`placeShort`), then drop
    // ` in <place>`, then cut at a word to 120 (the suffix stays whole). A report
    // with no place has no ` in <place>`.
    fun make(app: String, version: String, problem: String, place: String, placeShort: String = place, keptRunning: Boolean = false): String {
        val suffix = if (keptRunning) KEPT_RUNNING else ""
        val head = "$app $version: $problem"
        val candidates = ArrayList<String>()
        if (place.isEmpty()) {
            candidates.add(head)
        } else {
            candidates.add("$head in $place")
            if (placeShort != place) candidates.add("$head in $placeShort")
            candidates.add(head)
        }
        for (candidate in candidates) {
            val whole = candidate + suffix
            if (whole.length <= UNITS) return whole
        }
        return Cuts.cutAtWord(head, UNITS - suffix.length) + suffix
    }
}

// What a collector hands over to make a report: the facts it read from the
// item, still unscrubbed except `details`, which the item's builder has already
// scrubbed with the known values.
data class CrashFacts(
    val platform: String,
    val os: String?,
    val kind: String,
    val installId: String,
    val itemKey: String,
    val appVersion: String,
    val build: String,
    val system: String,
    val happenedAtMs: Long,
    val signature: String,
    val problem: String,
    val place: String,
    val placeShort: String = place,
    val message: String?,
    val top: List<String>,
    val details: String,
)

object CrashReports {
    const val MESSAGE_UNITS = 1_000
    const val SYSTEM_UNITS = 120
    const val TOP_LINES = 24
    const val TOP_LINE_UNITS = 300
    const val DETAILS_BYTES = 400_000
    const val VERSION_CHARS = 40
    const val BUILD_CHARS = 20

    // `yyyy-MM-ddTHH:mm:ssZ` (UTC) of a time in milliseconds.
    fun timestamp(ms: Long): String = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

    // The report: the id from the install and item, the message scrubbed with
    // the known values then cut to 1,000 units at a word (blank is null), the
    // top lines and the system scrubbed by the pattern rules, the version and
    // build cleaned the way the server cleans them, and `details` cut to
    // 400,000 UTF-8 bytes. `details` is not scrubbed again here: its builder did,
    // and a second pass with the known values would hit the settings values.
    fun make(facts: CrashFacts, config: ScrubConfig): CrashReport {
        val patternsOnly = config.copy(needles = emptyList())
        val message = facts.message?.let { raw ->
            val scrubbed = DetailsScrub.text(raw, config)
            if (Cuts.trim(scrubbed).isEmpty()) null else Cuts.cutAtWord(scrubbed, MESSAGE_UNITS)
        }
        val top = facts.top.take(TOP_LINES).map { Cuts.singleLine(it) }.let { lines ->
            if (lines.isEmpty()) lines else DetailsScrub.text(lines.joinToString("\n"), patternsOnly).split('\n')
        }.map { Cuts.cutUnits(it, TOP_LINE_UNITS) }
        val app = IssueDraft.appWords(facts.platform, facts.os)
        val version = Cuts.cleanToken(facts.appVersion, true, VERSION_CHARS)
        return CrashReport(
            id = CrashIds.reportId(facts.installId, facts.itemKey),
            platform = facts.platform,
            os = facts.os,
            appVersion = version,
            build = Cuts.cleanToken(facts.build, false, BUILD_CHARS),
            system = Cuts.cutUnits(Cuts.singleLine(DetailsScrub.text(facts.system, patternsOnly)), SYSTEM_UNITS),
            kind = facts.kind,
            happenedAt = timestamp(facts.happenedAtMs),
            signature = facts.signature,
            title = CrashTitle.make(app, version, facts.problem, facts.place, facts.placeShort, keptRunning = facts.kind == "error"),
            problem = Cuts.cutUnits(Cuts.singleLine(facts.problem), 200),
            place = Cuts.cutUnits(Cuts.singleLine(facts.place), 200),
            message = message,
            top = top,
            details = Cuts.cutBytes(facts.details, DETAILS_BYTES),
        )
    }

    // The draft input of one local report (count 1, its own day).
    fun draftInput(report: CrashReport, log: String?): DraftInput {
        val day = report.happenedAt.take(10)
        return DraftInput(
            platform = report.platform,
            os = report.os,
            kind = report.kind,
            title = report.title,
            message = report.message,
            top = report.top,
            count = 1,
            firstSeen = day,
            lastSeen = day,
            versions = listOf(report.appVersion),
            appVersion = report.appVersion,
            build = report.build,
            system = report.system,
            signature = report.signature,
            log = log,
        )
    }
}
