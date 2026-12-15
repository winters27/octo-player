package app.winters.octo.radio

import app.winters.octo.discovery.LIBRARY_ONLY_SETTING
import app.winters.octo.server.DiscoveryLock
import app.winters.octo.server.OUTSIDE_OFF_NOTE
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.discoveryHelperCause
import kotlin.math.roundToInt

const val DEFAULT_RADIO_DISCOVERY_PERCENT = 50
const val RADIO_DISCOVERY_STEP = 5

enum class RadioDiscoveryMode(val percent: Int, val label: String) {
    Library(0, "Library"),
    Balanced(50, "Balanced"),
    Discovery(75, "Discovery"),
    AllNew(100, "All New"),
}

fun clampDiscoveryPercent(percent: Int): Int = percent.coerceIn(0, 100)

fun snapDiscoveryPercent(percent: Int): Int =
    (((percent.coerceIn(0, 100)) / RADIO_DISCOVERY_STEP.toDouble()).roundToInt() * RADIO_DISCOVERY_STEP)
        .coerceIn(0, 100)

fun discoveryQuickStartPercent(globalDefaultPercent: Int): Int =
    if (clampDiscoveryPercent(globalDefaultPercent) >= 75) 100 else 75

fun legacyRadioDiscoveryMirror(percent: Int): RadioDiscovery = when (clampDiscoveryPercent(percent)) {
    0 -> RadioDiscovery.LibraryOnly
    in 1..25 -> RadioDiscovery.ALittle
    in 26..54 -> RadioDiscovery.Balanced
    in 55..74 -> RadioDiscovery.Lots
    else -> RadioDiscovery.MostlyNew
}

fun legacyRadioDiscoveryPercent(rawLegacy: String?): Int = when (rawLegacy) {
    RadioDiscovery.LibraryOnly.name -> 0
    RadioDiscovery.ALittle.name -> 15
    RadioDiscovery.Balanced.name -> DEFAULT_RADIO_DISCOVERY_PERCENT
    RadioDiscovery.Lots.name -> 60
    RadioDiscovery.MostlyNew.name -> 85
    else -> DEFAULT_RADIO_DISCOVERY_PERCENT
}

fun needsDiscoveryReconcile(rawPercent: Int?, rawLegacy: String?): Boolean {
    if (rawPercent == null || rawLegacy == null) return false
    val legacyEnum = RadioDiscovery.entries.firstOrNull { it.name == rawLegacy } ?: return false
    return legacyEnum != legacyRadioDiscoveryMirror(rawPercent)
}

fun resolveRadioDiscoveryPercent(rawPercent: Int?, rawLegacy: String?): Int = when {
    rawPercent != null && needsDiscoveryReconcile(rawPercent, rawLegacy) -> legacyRadioDiscoveryPercent(rawLegacy)
    rawPercent != null -> clampDiscoveryPercent(rawPercent)
    rawLegacy != null -> legacyRadioDiscoveryPercent(rawLegacy)
    else -> DEFAULT_RADIO_DISCOVERY_PERCENT
}

fun discoveryRatioCopy(percent: Int, adminCopy: Boolean = false): String {
    val p = clampDiscoveryPercent(percent)
    val who = if (adminCopy) "the listener" else "you"
    return when (p) {
        0 -> if (adminCopy) "Only familiar songs" else "Only songs already in your library"
        in 1..7 -> "About 1 of every 20 songs will be new to $who"
        in 8..12 -> "About 1 of every 10 songs will be new to $who"
        in 13..17 -> "About 1 of every 7 songs will be new to $who"
        in 18..22 -> "About 1 of every 5 songs will be new to $who"
        in 23..27 -> "About 1 of every 4 songs will be new to $who"
        in 28..32 -> "About 3 of every 10 songs will be new to $who"
        in 33..37 -> "About 1 of every 3 songs will be new to $who"
        in 38..42 -> "About 2 of every 5 songs will be new to $who"
        in 43..47 -> "Just under half of the songs will be new to $who"
        in 48..52 -> "About 1 of every 2 songs will be new to $who"
        in 53..57 -> "Just over half of the songs will be new to $who"
        in 58..62 -> "About 3 of every 5 songs will be new to $who"
        in 63..68 -> "About 2 of every 3 songs will be new to $who"
        in 69..72 -> "About 7 of every 10 songs will be new to $who"
        in 73..77 -> "About 3 of every 4 songs will be new to $who"
        in 78..82 -> "About 4 of every 5 songs will be new to $who"
        in 83..87 -> "About 5 of every 6 songs will be new to $who"
        in 88..92 -> "About 9 of every 10 songs will be new to $who"
        in 93..99 -> "Almost all songs will be new to $who"
        else -> if (adminCopy) "Only songs new to the listener" else "Only songs you do not own yet"
    }
}

fun radioDiscoveryLabel(percent: Int): String = when (val p = clampDiscoveryPercent(percent)) {
    0 -> RadioDiscoveryMode.Library.label
    50 -> RadioDiscoveryMode.Balanced.label
    75 -> RadioDiscoveryMode.Discovery.label
    100 -> RadioDiscoveryMode.AllNew.label
    else -> "$p%"
}

fun radioDiscoverySummary(percent: Int, libraryOnly: Boolean): String {
    val p = if (libraryOnly) 0 else clampDiscoveryPercent(percent)
    return when (p) {
        0 -> app.winters.octo.i18n.OctoStrings.t("radio.summary_library")
        50 -> app.winters.octo.i18n.OctoStrings.t("radio.summary_balanced")
        75 -> app.winters.octo.i18n.OctoStrings.t("radio.summary_discovery")
        100 -> app.winters.octo.i18n.OctoStrings.t("radio.summary_all_new")
        else -> app.winters.octo.i18n.OctoStrings.t("radio.summary_percent", "percent" to p.toString())
    }
}

data class RadioTuning(
    val discoveryPercent: Int = DEFAULT_RADIO_DISCOVERY_PERCENT,
    val adventure: RadioAdventure = RadioAdventure.Balanced,
    val variety: RadioVariety = RadioVariety.Normal,
    val favorites: Boolean = false,
) {
    val clampedDiscoveryPercent: Int get() = clampDiscoveryPercent(discoveryPercent)

    val discoveryShare: Double get() = clampedDiscoveryPercent / 100.0

    val suggestions: Int get() = if (clampedDiscoveryPercent >= 50) 100 else 50
}

enum class RadioDiscovery(val share: Double, val label: String, val detail: String) {
    LibraryOnly(0.0, "Only my library", "Never a song from outside your library"),
    ALittle(0.15, "A little", "About 1 song in 7 from outside your library"),
    Balanced(0.35, "Balanced", "About 1 song in 3 from outside your library"),
    Lots(0.6, "Lots", "About 3 songs in 5 from outside your library"),
    MostlyNew(0.85, "Mostly new", "About 5 songs in 6 from outside your library"),
}

enum class RadioAdventure(val reach: Double, val keep: Double, val label: String, val detail: String) {
    Focused(0.2, 0.5, "Focused", "Only the closest matches"),
    Balanced(0.5, 1.0, "Balanced", "Close matches, with some surprises"),
    Wander(1.0, 2.0, "Wander", "Deep cuts and further afield"),
}

enum class RadioVariety(val scale: Double, val label: String, val detail: String) {
    Tight(0.5, "Tight", "Artists and albums come back sooner"),
    Normal(1.0, "Normal", "Spaced to suit your library's size"),
    Wide(1.6, "Wide", "Artists and albums come back much later"),
}

data class DiscoveryRowLook(val choosable: Boolean, val value: String, val helper: String)

// The Discovery row. With songs found online off on the server, or Library
// songs only (`libraryOnly`, the person's choice) on, radio keeps to the
// library, so Discovery is held at 0%; the line names the server, or that
// setting and `where` it is.
fun discoveryRowLook(discoveryPercent: Int, libraryOnly: Boolean, mode: OutsideMusic, where: String): DiscoveryRowLook =
    when (discoveryHelperCause(mode, libraryOnly)) {
        DiscoveryLock.Server -> DiscoveryRowLook(
            choosable = false,
            value = "0% (${RadioDiscoveryMode.Library.label})",
            helper = OUTSIDE_OFF_NOTE,
        )
        DiscoveryLock.Setting -> DiscoveryRowLook(
            choosable = false,
            value = "0% (${RadioDiscoveryMode.Library.label})",
            helper = "$LIBRARY_ONLY_SETTING is on in $where, so radio keeps to your library. Turn it off there to choose.",
        )
        null -> {
            val p = clampDiscoveryPercent(discoveryPercent)
            val label = radioDiscoveryLabel(p)
            val value = if (label.endsWith("%")) label else "$p% ($label)"
            DiscoveryRowLook(choosable = true, value = value, helper = discoveryRatioCopy(p))
        }
    }

const val SONG_RADIO = "Song radio"

const val SONG_RADIO_ABOUT = "Radio started from a song, album or artist, and Autoplay when the queue ends, mixed from your music."

const val LIVE_RADIO_ABOUT = "Stations on the air: the ones your server keeps, and ones near you."
