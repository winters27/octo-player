package app.winters.octo.ui.settings

import app.winters.octo.ambient.AmbientPrefs
import app.winters.octo.ambient.AmbientStrength
import app.winters.octo.connection.Place
import app.winters.octo.server.CopyRunState
import app.winters.octo.server.CopyStep
import app.winters.octo.device.Access
import app.winters.octo.device.MusicFolder
import app.winters.octo.listening.ListenBrainzPrefs
import app.winters.octo.offline.CacheSize
import app.winters.octo.offline.OfflinePrefs
import app.winters.octo.playback.BetweenSongs
import app.winters.octo.playback.StreamQuality
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.StreamPrefs
import app.winters.octo.server.OutsideMusic
import app.winters.octo.theme.MaterialColorChoice
import app.winters.octo.theme.MaterialColorSettings
import app.winters.octo.theme.ThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSummariesTest {
    private val minute = 60_000L
    private val now = 1_758_000_000_000L

    @Test
    fun playback() {
        // A new install, which never chose, shows Automix.
        assertEquals("Automix · Autoplay", playbackSummary(PlayerPrefs()))
        assertEquals("Gapless · Autoplay", playbackSummary(PlayerPrefs(betweenSongs = BetweenSongs.Gapless)))
        assertEquals("Crossfade 8 s · Autoplay", playbackSummary(PlayerPrefs(betweenSongs = BetweenSongs.Crossfade)))
        assertEquals(
            "Crossfade 4 s · 1.25x · Skip silence",
            playbackSummary(PlayerPrefs(betweenSongs = BetweenSongs.Crossfade, crossfadeSeconds = 4, speed = 1.25f, autoplay = false, skipSilence = true)),
        )
        // Automix picks its own lengths, so it names none.
        assertEquals("Automix", betweenSongsSummary(PlayerPrefs(betweenSongs = BetweenSongs.Automix, crossfadeSeconds = 12)))
        // Never more than three parts.
        assertEquals(
            "Gapless · 2x · Autoplay",
            playbackSummary(PlayerPrefs(betweenSongs = BetweenSongs.Gapless, speed = 2f, skipSilence = true)),
        )
    }

    @Test
    fun appearance() {
        assertEquals("Octo · Subtle glow · Live background", appearanceSummary(ThemeChoice.Octo, AmbientPrefs(), liveBackground = true))
        assertEquals("Moss · No glow", appearanceSummary(ThemeChoice.Moss, AmbientPrefs(strength = AmbientStrength.Off), liveBackground = false))
        assertEquals("Paper · Rich glow", appearanceSummary(ThemeChoice.Paper, AmbientPrefs(strength = AmbientStrength.Rich), liveBackground = false))
        assertEquals(
            "Material You · Coral · Live background",
            appearanceSummary(
                ThemeChoice.Octo,
                AmbientPrefs(),
                liveBackground = true,
                material = true,
                materialColor = MaterialColorSettings(MaterialColorChoice.Coral),
            ),
        )
        assertEquals(
            "Material You · #E05A47",
            appearanceSummary(
                ThemeChoice.Octo,
                AmbientPrefs(),
                liveBackground = false,
                material = true,
                materialColor = MaterialColorSettings(MaterialColorChoice.Custom, 0xFFE05A47.toInt(), hasCustom = true),
            ),
        )
    }

    @Test
    fun library() {
        val folders = listOf(MusicFolder("Music", 2_000, true), MusicFolder("Podcasts", 40, false))
        assertEquals("2,357 songs · 1 folder left out", librarySummary(Access.Granted, 2_357, folders))
        assertEquals("1 song", librarySummary(Access.Granted, 1, emptyList()))
        assertEquals("Music on this phone not allowed yet", librarySummary(Access.Denied, 0, folders))
        assertEquals("2,357 songs on this phone", phoneLine(Access.Granted, 2_357))
        assertEquals("Allow music on this phone", phoneLine(Access.NotAsked, 0))
    }

    @Test
    fun howLongAgo() {
        assertEquals("Synced just now", syncedAgo(now - 20_000, now))
        assertEquals("Synced 5 min ago", syncedAgo(now - 5 * minute, now))
        assertEquals("Synced 3 hr ago", syncedAgo(now - 3 * 60 * minute, now))
        assertEquals("Synced yesterday", syncedAgo(now - 30 * 60 * minute, now))
        assertEquals("Synced 4 days ago", syncedAgo(now - 4 * 24 * 60 * minute, now))
        // A clock that moved back is not "in the future".
        assertEquals("Just now", timeAgo(now + minute, now))
    }

    @Test
    fun server() {
        assertEquals("Syncing", serverStatus(syncing = true, place = Place.Home, syncedAt = now, now = now))
        val reading = CopyRunState(1, 1, "acc", "Home", true, true, CopyStep.Read, 300, 2_000, 0.15f, null, 0, 0, false)
        assertEquals("Syncing, 15%", serverStatus(syncing = true, place = Place.Home, syncedAt = now, now = now, run = reading))
        assertEquals("Syncing", serverStatus(true, null, now, now, run = reading.copy(step = CopyStep.Settle)))
        assertEquals("Connected at home · Synced 5 min ago", serverStatus(false, Place.Home, now - 5 * minute, now))
        assertEquals("Connected away · Not synced yet", serverStatus(false, Place.Away, null, now))
        assertEquals("Synced just now", serverStatus(false, null, now, now))
    }

    @Test
    fun streaming() {
        assertEquals("Wi-Fi Original · mobile Original · 2 GB cache", streamingSummary(StreamPrefs(), OfflinePrefs()))
        assertEquals(
            "Wi-Fi 320 kbps · mobile 128 kbps · no cache",
            streamingSummary(StreamPrefs(wifi = StreamQuality.Kbps320, mobile = StreamQuality.Kbps128), OfflinePrefs(cacheSize = CacheSize.Off)),
        )
    }

    @Test
    fun lyrics() {
        assertEquals("Found online · Screen stays on", lyricsSummary(online = true, keepScreenOn = true))
        assertEquals("From your music only", lyricsSummary(online = false, keepScreenOn = false))
    }

    @Test
    fun scrobbling() {
        assertEquals("Off", scrobblingSummary(ListenBrainzPrefs()))
        assertEquals("Not connected yet", scrobblingSummary(ListenBrainzPrefs(enabled = true)))
        assertEquals("Needs a new token", scrobblingSummary(ListenBrainzPrefs(enabled = true, user = "me", needsAttention = true)))
        assertEquals("ListenBrainz as me", scrobblingSummary(ListenBrainzPrefs(enabled = true, user = "me")))
        val own = ListenBrainzPrefs(enabled = true, user = "me", server = "http://koito.lan:4110/apis/listenbrainz/")
        assertEquals("koito.lan:4110 as me", scrobblingSummary(own))
        assertEquals("koito.lan:4110", scrobblingSummary(own.copy(user = "")))
    }

    @Test
    fun aboutAndBackup() {
        assertEquals("Version 1.2", aboutSummary("1.2"))
        assertTrue(BACKUP_SUMMARY.isNotBlank())
    }

    @Test
    fun radio() {
        val usual = OutsideMusic.Unreported
        assertEquals("Song radio balanced (50%) · Live radio", radioSummary(PlayerPrefs(), usual))
        assertEquals("Song radio from your library · Live radio", radioSummary(PlayerPrefs(radioDiscoveryPercent = 0), usual))
        assertEquals("Song radio from your library · Live radio", radioSummary(PlayerPrefs(radioDiscoveryPercent = 80, libraryOnlyChoice = true), usual))
        assertEquals("Song radio discovery (75%) · Live radio", radioSummary(PlayerPrefs(radioDiscoveryPercent = 75), usual))
        assertEquals("Song radio all new (100%) · Live radio", radioSummary(PlayerPrefs(radioDiscoveryPercent = 100), usual))
        assertEquals("Song radio 35% new · Live radio", radioSummary(PlayerPrefs(radioDiscoveryPercent = 35), usual))
        assertEquals("Song radio from your library · Live radio", radioSummary(PlayerPrefs(radioDiscoveryPercent = 80), OutsideMusic.Off))
        assertEquals("Song radio discovery (75%) · Live radio", radioSummary(PlayerPrefs(radioDiscoveryPercent = 75), OutsideMusic.StreamOnly))
    }

    @Test
    fun linesUseTheMiddleDotAndNoDashes() {
        val lines = listOf(
            playbackSummary(PlayerPrefs(betweenSongs = BetweenSongs.Crossfade, speed = 1.5f)),
            radioSummary(PlayerPrefs(radioDiscoveryPercent = 75), OutsideMusic.Unreported),
            streamingSummary(StreamPrefs(), OfflinePrefs()),
            serverStatus(false, Place.Home, now, now),
        )
        lines.forEach { line ->
            assertTrue(line, " · " in line)
            assertTrue(line, Char(0x2014) !in line && Char(0x2013) !in line)
        }
    }
}
