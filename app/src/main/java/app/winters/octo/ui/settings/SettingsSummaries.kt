package app.winters.octo.ui.settings

import app.winters.octo.ambient.AmbientPrefs
import app.winters.octo.ambient.AmbientStrength
import app.winters.octo.connection.Place
import app.winters.octo.device.Access
import app.winters.octo.device.MusicFolder
import app.winters.octo.listening.ListenBrainzPrefs
import app.winters.octo.server.OutsideMusic
import app.winters.octo.offline.CacheSize
import app.winters.octo.offline.OfflinePrefs
import app.winters.octo.playback.BetweenSongs
import app.winters.octo.playback.StreamQuality
import app.winters.octo.playback.speedLabel
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.StreamPrefs
import app.winters.octo.radio.radioDiscoverySummary
import app.winters.octo.server.CopyRunState
import app.winters.octo.server.copyStatus
import app.winters.octo.theme.MATERIAL_LOOK
import app.winters.octo.theme.ThemeChoice

// The one line under each category on the front page, saying how it is set
// now. Parts are joined with a middle dot, and the most telling come first.

private const val DOT = " · "
private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
private const val DAY_MS = 24 * HOUR_MS

// At most this many parts, so the line stays one line.
private const val MOST_PARTS = 3

private fun line(vararg parts: String?): String = parts.filterNotNull().take(MOST_PARTS).joinToString(DOT)

private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "%,d $many".format(n)

// A streaming size as the settings show it.
internal val StreamQuality.label: String get() = kbps?.let { "$it kbps" } ?: "Original"

// A cache size as the settings show it.
internal val CacheSize.label: String get() = if (this == CacheSize.Off) "Off" else "${bytes shr 30} GB"

// What plays between songs, as the front page says it: "Automix",
// "Crossfade 8 s" or "Gapless".
fun betweenSongsSummary(prefs: PlayerPrefs): String = when (prefs.betweenSongs) {
    BetweenSongs.Gapless -> "Gapless"
    BetweenSongs.Crossfade -> "Crossfade ${prefs.crossfadeSeconds} s"
    BetweenSongs.Automix -> "Automix"
}

fun playbackSummary(prefs: PlayerPrefs): String = line(
    betweenSongsSummary(prefs),
    speedLabel(prefs.speed).takeIf { !prefs.paceIsDefault },
    "Autoplay".takeIf { prefs.autoplay },
    "Skip silence".takeIf { prefs.skipSilence },
)

// Radio's two parts, with how song radio is tuned when it is not as it came,
// on a server in `mode`.
fun radioSummary(prefs: PlayerPrefs, mode: OutsideMusic): String = line(
    radioDiscoverySummary(prefs.radioDiscoveryPercent, prefs.libraryOnly(mode)),
    "Live radio",
)

fun appearanceSummary(theme: ThemeChoice, ambient: AmbientPrefs, liveBackground: Boolean, material: Boolean = false): String = line(
    if (material) MATERIAL_LOOK else theme.label,
    if (material) null else when (ambient.strength) {
        AmbientStrength.Off -> "No glow"
        AmbientStrength.Subtle -> "Subtle glow"
        AmbientStrength.Rich -> "Rich glow"
    },
    "Live background".takeIf { liveBackground },
)

fun librarySummary(access: Access, songs: Int, folders: List<MusicFolder>): String {
    if (access != Access.Granted) return "Music on this phone not allowed yet"
    val left = folders.count { !it.included }
    return line(count(songs, "song", "songs"), count(left, "folder", "folders").plus(" left out").takeIf { left > 0 })
}

// The phone's part of the account card, short enough for its one line.
fun phoneLine(access: Access, songs: Int): String =
    if (access == Access.Granted) count(songs, "song", "songs") + " on this phone" else "Allow music on this phone"

// How long ago something happened, in words: "Just now", "5 min ago".
fun timeAgo(at: Long, now: Long): String {
    val gone = (now - at).coerceAtLeast(0)
    return when {
        gone < MINUTE_MS -> "Just now"
        gone < HOUR_MS -> "${gone / MINUTE_MS} min ago"
        gone < DAY_MS -> "${gone / HOUR_MS} hr ago"
        gone < 2 * DAY_MS -> "Yesterday"
        else -> "${gone / DAY_MS} days ago"
    }
}

// When the library was last copied from the server, in words.
fun syncedAgo(at: Long, now: Long): String = "Synced " + timeAgo(at, now).replaceFirstChar { it.lowercase() }

// How the server is doing, for the account card and its category: syncing,
// or where it is reached from and how fresh the copy is. Place is null when
// the server has only one address.
// While a copy runs (`run`), how far it is: "Syncing, 15%".
fun serverStatus(syncing: Boolean, place: Place?, syncedAt: Long?, now: Long, run: CopyRunState? = null): String {
    if (run != null) return copyStatus(run)
    if (syncing) return "Syncing"
    return line(
        when (place) {
            Place.Home -> "Connected at home"
            Place.Away -> "Connected away"
            null -> null
        },
        syncedAt?.let { syncedAgo(it, now) } ?: "Not synced yet",
    )
}

fun streamingSummary(stream: StreamPrefs, offline: OfflinePrefs): String = line(
    "Wi-Fi ${stream.wifi.label}",
    "mobile ${stream.mobile.label}",
    if (offline.cacheSize == CacheSize.Off) "no cache" else "${offline.cacheSize.label} cache",
)

fun lyricsSummary(online: Boolean, keepScreenOn: Boolean): String = line(
    if (online) "Found online" else "From your music only",
    "Screen stays on".takeIf { keepScreenOn },
)

fun scrobblingSummary(prefs: ListenBrainzPrefs): String = when {
    !prefs.enabled -> "Off"
    !prefs.connected -> "Not connected yet"
    prefs.needsAttention -> "Needs a new token"
    prefs.user.isNullOrBlank() -> prefs.serverName
    else -> "${prefs.serverName} as ${prefs.user}"
}

const val BACKUP_SUMMARY = "Settings, playlists, likes and favorites"

fun aboutSummary(version: String, updateReady: String? = null): String =
    if (updateReady != null) "Update ready: $updateReady" else "Version $version"
