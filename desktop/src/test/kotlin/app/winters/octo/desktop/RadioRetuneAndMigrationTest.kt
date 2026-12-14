package app.winters.octo.desktop

import app.winters.octo.desktop.library.LibraryIndex
import app.winters.octo.desktop.player.PlayQueue
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.queue.autoplaySongs
import app.winters.octo.desktop.queue.mixAutoplaySongs
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.PlaybackPrefs
import app.winters.octo.desktop.settings.RealSettingsDisk
import app.winters.octo.desktop.settings.SettingsClock
import app.winters.octo.desktop.settings.SettingsOpening
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.desktop.settings.decodeSettings
import app.winters.octo.desktop.settings.mirrored
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.playback.QueueSource
import app.winters.octo.radio.ALL_NEW_EMPTY_NOTICE
import app.winters.octo.radio.DEFAULT_RADIO_DISCOVERY_PERCENT
import app.winters.octo.radio.RadioDiscovery
import app.winters.octo.radio.RadioTuning
import app.winters.octo.radio.settingsDiscoveryConflict
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

class RadioRetuneAndMigrationTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val player = SilentPlayer()

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun app(extensions: List<String> = emptyList(), playerOverride: SilentPlayer = player): AppState {
        val settings = SettingsStore(File(temp.root, "settings.json"), 0)
        val http = OkHttpClient()
        return AppState(
            settings,
            Accounts(settings, SessionOnlySecrets(), http),
            http,
            scope,
            DesktopOs.Windows,
            playerOverride,
            OnlineLyrics(http, server.address.toHttpUrl()),
            restored = server.connection(extensions),
        )
    }

    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("waited too long", what())
    }

    private fun callsTo(endpoint: String) = server.calls.filter { it.url.pathSegments.last() == endpoint }

    private fun extSongJson(id: String, title: String, artist: String = "Out Artist", genre: String = "Rock") =
        """{"id":"$id","title":"$title","artist":"$artist","album":"Out Album","albumId":"al-out","duration":200,"genre":"$genre","isExternal":true}"""

    private fun libSongJson(id: String, title: String, artist: String = "Lib Artist", genre: String = "Rock") =
        """{"id":"$id","title":"$title","artist":"$artist","album":"Lib Album","albumId":"al-lib","duration":200,"genre":"$genre","isExternal":false}"""

    @Test
    fun decodeSettingsHandlesRawPresenceAndDowngradeReconciliation() {
        val percentOnly = decodeSettings("""{"settingsVersion":1,"playback":{"radioDiscoveryPercent":75}}""")
        assertFalse(percentOnly.discoveryReconciled)
        assertEquals(75, percentOnly.settings.playback.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.MostlyNew, percentOnly.settings.playback.radioDiscovery)

        val legacyBalanced = decodeSettings("""{"settingsVersion":1,"playback":{"radioDiscovery":"Balanced"}}""")
        assertFalse(legacyBalanced.discoveryReconciled)
        assertEquals(DEFAULT_RADIO_DISCOVERY_PERCENT, legacyBalanced.settings.playback.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.Balanced, legacyBalanced.settings.playback.radioDiscovery)

        val mismatch = decodeSettings("""{"settingsVersion":1,"playback":{"radioDiscoveryPercent":80,"radioDiscovery":"ALittle"}}""")
        assertTrue(mismatch.discoveryReconciled)
        assertEquals(15, mismatch.settings.playback.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.ALittle, mismatch.settings.playback.radioDiscovery)

        val file = File(temp.root, "reconcile-settings.json")
        file.writeText("""{"settingsVersion":1,"playback":{"radioDiscoveryPercent":80,"radioDiscovery":"ALittle"}}""")
        val opening = SettingsOpening(file, 0, SettingsClock.Real, 1_000, 10, 10, RealSettingsDisk)
        val ready = opening.look() as SettingsOpening.Look.Ready
        assertTrue(ready.start.write)
        assertEquals(15, ready.start.settings.playback.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.ALittle, ready.start.settings.playback.radioDiscovery)

        val clampedHigh = PlaybackPrefs(radioDiscoveryPercent = 140).mirrored()
        assertEquals(100, clampedHigh.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.MostlyNew, clampedHigh.radioDiscovery)

        val clampedLow = PlaybackPrefs(radioDiscoveryPercent = -5).mirrored()
        assertEquals(0, clampedLow.radioDiscoveryPercent)
        assertEquals(RadioDiscovery.LibraryOnly, clampedLow.radioDiscovery)
    }

    @Test
    fun replaceUpcomingMatchingPreservesPlayedCurrentPinnedKeysAndUserTracksInShuffle() {
        val radio = QueueSource.Played("Radio: Seed")
        val queue = PlayQueue(Random(7))
        val playedSong = Song("p0", "Played")
        val currentSong = Song("c0", "Current")
        val r1 = Song("r1", "Radio 1")
        val r2 = Song("r2", "Radio 2")
        val r3 = Song("r3", "Radio 3")
        val userLead = Song("u1", "User Lead")
        val userTrail = Song("u2", "User Trail")

        queue.replace(listOf(playedSong, currentSong, r1, r2, r3), start = 0, shuffle = false, source = radio)
        queue.moveTo(1)
        queue.playNext(listOf(userLead), QueueSource.You)
        val r3Key = queue.upcoming.first { it.song.id == "r3" }.key
        queue.insertBefore(listOf(userTrail), r3Key)
        assertTrue(queue.canUndo)

        val r1Key = queue.upcoming.first { it.song.id == "r1" }.key
        val fresh = listOf(Song("n1", "New 1"), Song("n2", "New 2"))
        val changed = queue.replaceUpcomingMatching(
            isReplaceable = { it.source == radio },
            replacement = fresh,
            source = radio,
            pinnedKeys = setOf(r1Key),
        )
        assertTrue(changed)
        assertFalse("retune edit is non-undoable", queue.canUndo)
        assertEquals(listOf("p0"), queue.played.map { it.song.id })
        assertEquals("c0", queue.currentEntry?.song?.id)
        assertEquals(listOf("u1", "r1", "n1", "n2", "u2"), queue.upcoming.map { it.song.id })

        val shuffled = PlayQueue(Random(11))
        shuffled.replace(listOf(currentSong, r1, r2, r3), start = 0, shuffle = true, source = radio)
        shuffled.playNext(listOf(userLead), QueueSource.You)
        shuffled.add(listOf(userTrail), QueueSource.You)
        val shufChanged = shuffled.replaceUpcomingMatching(
            isReplaceable = { it.source == radio },
            replacement = fresh,
            source = radio,
        )
        assertTrue(shufChanged)
        assertEquals("c0", shuffled.currentEntry?.song?.id)
        assertEquals(listOf("u1", "n1", "n2", "u2"), shuffled.upcoming.map { it.song.id })
    }

    @Test
    fun allNewNeverLeaksOwnedSongsWhenIndexIsNullAndNeverFallsBackToLocalLibraryInAutoplay() = runBlocking {
        val seed = Song("seed", "Seed", artist = "Band", artistId = "ar1", genre = "Rock", duration = 200)
        val owned = Song("lib1", "Owned", artist = "Band", artistId = "ar1", genre = "Rock", duration = 200, isExternal = false)
        val external = Song("ext1", "External", artist = "Other", artistId = "ar2", genre = "Rock", duration = 200, isExternal = true)
        val allNew = RadioTuning(discoveryPercent = 100)

        val radioWithOnlyOwned = radioSongs(seed, listOf(seed), listOf(owned), index = null, exclude = emptySet(), rating = { 0 }, tuning = allNew, random = Random(1))
        assertTrue("100% radio with index==null must never leak owned tracks: $radioWithOnlyOwned", radioWithOnlyOwned.isEmpty())

        val radioMixed = radioSongs(seed, listOf(seed), listOf(owned, external), index = null, exclude = emptySet(), rating = { 0 }, tuning = allNew, random = Random(1))
        assertEquals(listOf("ext1"), radioMixed.map { it.id })

        val autoWithNullIndexOwned = autoplaySongs(
            seed = seed,
            exclude = emptySet(),
            client = null,
            index = null,
            tuning = allNew,
            random = Random(1),
        )
        assertTrue(autoWithNullIndexOwned.isEmpty())

        val localIndex = LibraryIndex(
            listOf(
                Song("a1", "A1", artist = "Band", artistId = "ar1", genre = "Rock", duration = 200),
                Song("g1", "G1", artist = "Other", artistId = "ar2", genre = "Rock", duration = 200),
            ),
            emptyList(),
            emptyList(),
        )
        val autoNoLocalFallback = autoplaySongs(
            seed = seed,
            exclude = emptySet(),
            client = null,
            index = localIndex,
            tuning = allNew,
            random = Random(1),
        )
        assertTrue("100% autoplay must never fall back to local library tracks: $autoNoLocalFallback", autoNoLocalFallback.isEmpty())
    }

    @Test
    fun liveRetunePreservesCurrentCancelsStaleRaceRespectsLibraryOnlyAndUpdatesConflict() {
        val slowFirstRetune = CountDownLatch(1)
        val firstRetuneEntered = CountDownLatch(1)
        server.answerBy("getSimilarSongs2") { req ->
            val disc = req.url.queryParameter("octoDiscovery")
            when (disc) {
                "50" -> server.ok(""""similarSongs2":{"song":[${libSongJson("l1", "Lib 1")},${extSongJson("e1", "Ext 1")}]}""")
                "80" -> {
                    firstRetuneEntered.countDown()
                    slowFirstRetune.await(5, TimeUnit.SECONDS)
                    server.ok(""""similarSongs2":{"song":[${extSongJson("stale1", "Stale 1")}]}""")
                }
                "100" -> server.ok(""""similarSongs2":{"song":[${extSongJson("new1", "New 1")},${extSongJson("new2", "New 2")}]}""")
                "0" -> server.ok(""""similarSongs2":{"song":[${libSongJson("l1", "Lib 1")},${libSongJson("l2", "Lib 2")}]}""")
                else -> server.ok(""""similarSongs2":{"song":[${libSongJson("l1", "Lib 1")},${extSongJson("e1", "Ext 1")}]}""")
            }
        }

        val app = app()
        val seed = Song("seed", "Seed", artist = "Band", genre = "Rock", duration = 200)
        app.startRadio(seed)
        waitFor { app.activeRadioSession != null && player.state.value.upcoming.size == 2 }
        assertEquals("seed", player.state.value.current?.song?.id)
        assertEquals(50, app.activeRadioSession?.appliedPercent)

        try {
            app.retuneActiveRadio(80, isSessionOverride = true)
            assertTrue(firstRetuneEntered.await(5, TimeUnit.SECONDS))
            app.retuneActiveRadio(100, isSessionOverride = true)
            waitFor { app.activeRadioSession?.isRetuning == false && app.activeRadioSession?.appliedPercent == 100 }
        } finally {
            slowFirstRetune.countDown()
        }
        Thread.sleep(150)
        assertEquals("seed", player.state.value.current?.song?.id)
        assertEquals(100, app.activeRadioSession?.appliedPercent)
        assertEquals(100, app.activeRadioSession?.overridePercent)
        val upcomingAtAllNew = player.state.value.upcoming
        assertTrue(upcomingAtAllNew.none { it.song.id == "stale1" })
        assertTrue(upcomingAtAllNew.all { it.song.isExternal })
        assertEquals(setOf("new1", "new2", "e1"), upcomingAtAllNew.map { it.song.id }.toSet())

        app.settings.update { it.copy(playback = it.playback.copy(radioDiscoveryPercent = 30)) }
        val conflict = settingsDiscoveryConflict(30, app.activeRadioSession, app.libraryOnlyNow)
        assertNotNull(conflict)
        assertEquals("Active radio stays at 100% for this session", conflict?.message)
        assertEquals(100, app.activeRadioSession?.appliedPercent)

        app.setLibraryOnly(true)
        waitFor { app.activeRadioSession?.isRetuning == false && app.activeRadioSession?.appliedPercent == 0 }
        assertEquals(100, app.activeRadioSession?.overridePercent)
        assertNull(settingsDiscoveryConflict(30, app.activeRadioSession, true))

        app.setLibraryOnly(false)
        waitFor { app.activeRadioSession?.isRetuning == false && app.activeRadioSession?.appliedPercent == 100 }
        assertEquals(100, app.activeRadioSession?.overridePercent)

        app.applyGlobalRadioDefaultNow()
        waitFor { app.activeRadioSession?.isRetuning == false && app.activeRadioSession?.appliedPercent == 30 }
        assertNull(app.activeRadioSession?.overridePercent)
        assertNull(settingsDiscoveryConflict(30, app.activeRadioSession, false))

        app.clearUpcoming()
        waitFor { app.activeRadioSession == null }
    }

    @Test
    fun emptyAllNewStartKeepsSessionAliveForLiveDialDown() {
        server.answerBy("getSimilarSongs2") { req ->
            when (req.url.queryParameter("octoDiscovery")) {
                "100" -> server.ok(""""similarSongs2":{"song":[]}""")
                "0" -> server.ok(""""similarSongs2":{"song":[${libSongJson("l1", "Lib 1")}]}""")
                else -> server.ok(""""similarSongs2":{"song":[${libSongJson("l1", "Lib 1")}]}""")
            }
        }
        val app = app()
        val seed = Song("seed", "Seed", artist = "Band", genre = "Rock", duration = 200)
        app.startRadio(seed, overridePercent = 100)
        waitFor { app.activeRadioSession != null && app.notice == ALL_NEW_EMPTY_NOTICE }
        assertEquals(ALL_NEW_EMPTY_NOTICE, app.activeRadioSession?.shortfallNotice)
        assertEquals("true", callsTo("getSimilarSongs2").single().url.queryParameter("octoOutsideOnly"))

        app.retuneActiveRadio(50, isSessionOverride = true)
        waitFor { app.activeRadioSession?.isRetuning == false && player.state.value.upcoming.isNotEmpty() }
        assertEquals(listOf("l1"), player.state.value.upcoming.map { it.song.id })
        assertTrue(callsTo("getSimilarSongs2").any { it.url.queryParameter("octoDiscovery") == "0" })
    }

    @Test
    fun aFailedChangeKeepsUpNextAndTheShareItHadThenWorksOnceTheServerAnswers() {
        val down = AtomicBoolean(false)
        server.answerBy("getSimilarSongs2") { req ->
            when {
                down.get() -> server.failed(0, "busy")
                req.url.queryParameter("octoDiscovery") == "100" -> server.ok(""""similarSongs2":{"song":[${extSongJson("new1", "New 1")}]}""")
                else -> server.ok(""""similarSongs2":{"song":[${libSongJson("l1", "Lib 1")},${extSongJson("e1", "Ext 1")}]}""")
            }
        }
        val app = app()
        app.startRadio(Song("seed", "Seed", artist = "Band", genre = "Rock", duration = 200))
        waitFor { app.activeRadioSession != null && player.state.value.upcoming.size == 2 }
        val before = player.state.value.upcoming.map { it.key }

        down.set(true)
        for (share in listOf(100, 75)) {
            app.notice = null
            app.retuneActiveRadio(share, isSessionOverride = true)
            waitFor { app.activeRadioSession?.isRetuning == false && app.notice != null }
            assertEquals(before, player.state.value.upcoming.map { it.key })
            assertEquals(50, app.activeRadioSession?.appliedPercent)
            assertNull(app.activeRadioSession?.overridePercent)
            assertEquals("Couldn't update this radio, so it stays at 50%", app.notice)
            assertEquals(app.notice, app.activeRadioSession?.shownNotice)
        }

        down.set(false)
        app.retuneActiveRadio(100, isSessionOverride = true)
        waitFor { app.activeRadioSession?.isRetuning == false && app.activeRadioSession?.appliedPercent == 100 }
        assertEquals(setOf("new1", "e1"), player.state.value.upcoming.map { it.song.id }.toSet())
        assertNull(app.activeRadioSession?.retuneNotice)
    }

    @Test
    fun unsyncedServerOwnedSongNeverLeaksIntoAllNewWhenIndexIsPresent() {
        val seed = Song("seed", "Seed", artist = "Band", artistId = "ar1", genre = "Rock", duration = 200)
        val indexed = Song("lib1", "Indexed", artist = "Band", artistId = "ar1", genre = "Rock", duration = 200, isExternal = false)
        val unsyncedOwned = Song("lib-unsynced", "Unsynced Owned", artist = "Other Band", artistId = "ar2", genre = "Rock", duration = 200, isExternal = false)
        val unsyncedFiller = Song("lib-intro", "Intro", artist = "Other Band", artistId = "ar2", genre = "Rock", duration = 50, isExternal = false)
        val external = Song("ext1", "External", artist = "Fresh Artist", artistId = "ar3", genre = "Rock", duration = 200, isExternal = true)
        val index = LibraryIndex(listOf(seed, indexed), emptyList(), emptyList())
        val allNew = RadioTuning(discoveryPercent = 100)

        val onlyUnsynced = radioSongs(
            first = seed,
            seeds = listOf(seed),
            similar = listOf(unsyncedOwned, unsyncedFiller),
            index = index,
            exclude = emptySet(),
            rating = { 0 },
            tuning = allNew,
            random = Random(1),
        )
        assertTrue("unsynced server-owned songs must never leak into 100% All New: $onlyUnsynced", onlyUnsynced.isEmpty())

        val mixed = radioSongs(
            first = seed,
            seeds = listOf(seed),
            similar = listOf(unsyncedOwned, external),
            index = index,
            exclude = emptySet(),
            rating = { 0 },
            tuning = allNew,
            random = Random(1),
        )
        assertEquals(listOf("ext1"), mixed.map { it.id })

        val autoOnlyUnsynced = mixAutoplaySongs(
            seed = seed,
            skip = setOf(seed.id),
            similar = listOf(unsyncedOwned, unsyncedFiller),
            index = index,
            tuning = allNew,
            random = Random(1),
        )
        assertTrue("unsynced server-owned songs must never leak into 100% Autoplay: $autoOnlyUnsynced", autoOnlyUnsynced.isEmpty())

        val autoMixed = mixAutoplaySongs(
            seed = seed,
            skip = setOf(seed.id),
            similar = listOf(unsyncedOwned, external),
            index = index,
            tuning = allNew,
            random = Random(1),
        )
        assertEquals(listOf("ext1"), autoMixed.map { it.id })

        val (outOnlyUnsynced, libOnlyUnsynced) = partitionSuggestions(listOf(unsyncedOwned), index)
        assertTrue(outOnlyUnsynced.isEmpty())
        assertEquals(listOf("lib-unsynced"), libOnlyUnsynced.map { it.id })

        val (outMixed, libMixed) = partitionSuggestions(listOf(unsyncedOwned, external), index)
        assertEquals(listOf("ext1"), outMixed.map { it.id })
        assertEquals(listOf("lib-unsynced"), libMixed.map { it.id })
    }

    @Test
    fun dialDownFromEndedAllNewRadioResumesPlaybackAutomatically() {
        var nowMs = 0L
        val timedPlayer = SilentPlayer(clock = { nowMs })
        server.answerBy("getSimilarSongs2") { req ->
            when (req.url.queryParameter("octoDiscovery")) {
                "100" -> server.ok(""""similarSongs2":{"song":[]}""")
                else -> server.ok(""""similarSongs2":{"song":[${libSongJson("l1", "Lib 1")},${libSongJson("l2", "Lib 2")}]}""")
            }
        }
        val app = app(playerOverride = timedPlayer)
        val seed = Song("seed", "Seed", artist = "Band", genre = "Rock", duration = 10)
        app.startRadio(seed, overridePercent = 100)
        waitFor { app.activeRadioSession != null && app.notice == ALL_NEW_EMPTY_NOTICE }

        nowMs = 10_500L
        timedPlayer.tick()
        assertFalse(timedPlayer.state.value.playing)
        assertTrue(timedPlayer.state.value.upcoming.isEmpty())
        assertEquals(10_000L, timedPlayer.positionMs())

        app.retuneActiveRadio(50, isSessionOverride = true)
        waitFor { app.activeRadioSession?.isRetuning == false && timedPlayer.state.value.playing }
        assertTrue(timedPlayer.state.value.current?.song?.id in setOf("l1", "l2"))
        assertNotNull(app.activeRadioSession)

        timedPlayer.pause()
        assertFalse(timedPlayer.state.value.playing)
        app.retuneActiveRadio(0, isSessionOverride = true)
        waitFor { app.activeRadioSession?.isRetuning == false && app.activeRadioSession?.appliedPercent == 0 }
        assertFalse(timedPlayer.state.value.playing)
    }
}
