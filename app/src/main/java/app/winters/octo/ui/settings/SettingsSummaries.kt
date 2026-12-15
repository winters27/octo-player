package app.winters.octo.ui.settings

import app.winters.octo.ambient.AmbientPrefs
import app.winters.octo.ambient.AmbientStrength
import app.winters.octo.connection.Place
import app.winters.octo.device.Access
import app.winters.octo.device.MusicFolder
import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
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
internal val StreamQuality.label: String get() = kbps?.let { "$it kbps" } ?: OctoStrings.t("quality.original")

// A cache size as the settings show it.
internal val CacheSize.label: String get() = if (this == CacheSize.Off) OctoStrings.t("common.off") else "${bytes shr 30} GB"

// What plays between songs, as the front page says it: "Automix",
// "Crossfade 8 s" or "Gapless".
fun betweenSongsSummary(prefs: PlayerPrefs): String = when (prefs.betweenSongs) {
    BetweenSongs.Gapless -> OctoStrings.t("between_songs.gapless")
    BetweenSongs.Crossfade -> if (OctoStrings.currentLocale == OctoLocale.Ru) "${OctoStrings.t("between_songs.crossfade")} ${prefs.crossfadeSeconds} с" else "Crossfade ${prefs.crossfadeSeconds} s"
    BetweenSongs.Automix -> OctoStrings.t("between_songs.automix")
}

fun playbackSummary(prefs: PlayerPrefs): String = line(
    betweenSongsSummary(prefs),
    speedLabel(prefs.speed).takeIf { !prefs.paceIsDefault },
    OctoStrings.t("settings.autoplay").takeIf { prefs.autoplay },
    OctoStrings.t("settings.skip_silence").takeIf { prefs.skipSilence },
)

// Radio's two parts, with how song radio is tuned when it is not as it came,
// on a server in `mode`.
fun radioSummary(prefs: PlayerPrefs, mode: OutsideMusic): String = line(
    radioDiscoverySummary(prefs.radioDiscoveryPercent, prefs.libraryOnly(mode)),
    OctoStrings.t("radio.live_radio"),
)

fun appearanceSummary(theme: ThemeChoice, ambient: AmbientPrefs, liveBackground: Boolean, material: Boolean = false): String {
    val ru = OctoStrings.currentLocale == OctoLocale.Ru
    return line(
        if (material) MATERIAL_LOOK else theme.label,
        if (material) null else when (ambient.strength) {
            AmbientStrength.Off -> if (ru) "Без подсветки" else "No glow"
            AmbientStrength.Subtle -> if (ru) "Мягкая подсветка" else "Subtle glow"
            AmbientStrength.Rich -> if (ru) "Насыщенная подсветка" else "Rich glow"
        },
        OctoStrings.t("settings.background_live").takeIf { liveBackground },
    )
}

fun librarySummary(access: Access, songs: Int, folders: List<MusicFolder>): String {
    val ru = OctoStrings.currentLocale == OctoLocale.Ru
    if (access != Access.Granted) return if (ru) "Нет доступа к музыке на телефоне" else "Music on this phone not allowed yet"
    val left = folders.count { !it.included }
    val songsText = if (ru) OctoStrings.p("count.songs", songs) else count(songs, "song", "songs")
    val foldersText = if (left > 0) {
        if (ru) "${OctoStrings.p("count.folders", left)} скрыто" else count(left, "folder", "folders") + " left out"
    } else null
    return line(songsText, foldersText)
}

// The phone's part of the account card, short enough for its one line.
fun phoneLine(access: Access, songs: Int): String {
    val ru = OctoStrings.currentLocale == OctoLocale.Ru
    return if (access == Access.Granted) {
        if (ru) "${OctoStrings.p("count.songs", songs)} на телефоне" else count(songs, "song", "songs") + " on this phone"
    } else {
        if (ru) "Разрешить доступ к музыке" else "Allow music on this phone"
    }
}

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

fun streamingSummary(stream: StreamPrefs, offline: OfflinePrefs): String {
    val ru = OctoStrings.currentLocale == OctoLocale.Ru
    val mobilePrefix = if (ru) "моб." else "mobile"
    val cachePart = if (offline.cacheSize == CacheSize.Off) {
        if (ru) "без кэша" else "no cache"
    } else {
        if (ru) "кэш ${offline.cacheSize.bytes shr 30} ГБ" else "${offline.cacheSize.label} cache"
    }
    return line(
        "Wi-Fi ${stream.wifi.label}",
        "$mobilePrefix ${stream.mobile.label}",
        cachePart,
    )
}

fun lyricsSummary(online: Boolean, keepScreenOn: Boolean): String {
    val ru = OctoStrings.currentLocale == OctoLocale.Ru
    return line(
        if (online) (if (ru) "Поиск в сети" else "Found online") else (if (ru) "Только из медиатеки" else "From your music only"),
        (if (ru) "Экран не гаснет" else "Screen stays on").takeIf { keepScreenOn },
    )
}

fun scrobblingSummary(prefs: ListenBrainzPrefs): String = when {
    !prefs.enabled -> OctoStrings.t("common.off")
    !prefs.connected -> if (OctoStrings.currentLocale == OctoLocale.Ru) "Не подключен" else "Not connected yet"
    prefs.needsAttention -> if (OctoStrings.currentLocale == OctoLocale.Ru) "Нужен новый токен" else "Needs a new token"
    prefs.user.isNullOrBlank() -> prefs.serverName
    else -> "${prefs.serverName} as ${prefs.user}"
}

const val BACKUP_SUMMARY = "Settings, playlists, likes and favorites"

fun aboutSummary(version: String, updateReady: String? = null): String {
    val ru = OctoStrings.currentLocale == OctoLocale.Ru
    return if (updateReady != null) {
        if (ru) "Доступно обновление: $updateReady" else "Update ready: $updateReady"
    } else {
        "${OctoStrings.t("about.version")} $version"
    }
}
