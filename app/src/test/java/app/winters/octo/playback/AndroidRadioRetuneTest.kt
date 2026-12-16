package app.winters.octo.playback

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import app.winters.octo.catalog.AlbumEntity
import app.winters.octo.catalog.OnlineSongEntity
import app.winters.octo.catalog.PlaylistSets
import app.winters.octo.catalog.WorkOwners
import app.winters.octo.data.Drains
import app.winters.octo.discovery.asTrack
import app.winters.octo.listening.NOW
import app.winters.octo.listening.PlayTotals
import app.winters.octo.listening.TotalsRig
import app.winters.octo.listening.timed
import app.winters.octo.livelists.LivePicks
import app.winters.octo.output.OutputSwitch
import app.winters.octo.player.MemoryPrefs
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.PlayerSettings
import app.winters.octo.radio.ALL_NEW_EMPTY_NOTICE
import app.winters.octo.radio.DualBucketCache
import app.winters.octo.radio.RadioSessionKind
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.testing.openTestCatalog
import app.winters.octo.testing.testMerge
import app.winters.octo.ui.library.health.HealthBuild
import app.winters.octo.ui.paging.ListLoaders
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException
import java.nio.file.Files
import kotlin.random.Random

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AndroidRadioRetuneTest {
    private val scope = MainScope()

    @After
    fun close() {
        scope.cancel()
        PlayerRig.closeAll()
    }

    private fun onlineSong(id: String, title: String = "Online $id") = OnlineSongEntity(
        id = id,
        sourceId = "server:test",
        nativeId = id.removePrefix("find:"),
        title = title,
        artist = "Artist",
        album = "Album",
        albumId = null,
        artistId = null,
        durationMs = 200_000L,
        coverId = null,
        mimeType = null,
        bitrate = null,
        seenAt = 1_000L,
    )

    @Test
    fun findsFromTheServerKeepTheSlidersShareThoughTheyHaveNoAlbum() = timed(30) {
        val db = openTestCatalog()
        try {
            val library = (0 until 40).map { i ->
                radioTrack("lib$i", artist = "Band$i", artistId = "ar$i", albumId = "al$i", genre = "Rap")
            }
            db.putTracks(library)
            val finds = (0 until 40).map { i -> onlineSong("find:o$i").copy(artist = "Outside$i").asTrack() }
            assertTrue(finds.all { it.albumId.isEmpty() })
            val rig = RadioRig(db = db, prefs = PlayerPrefs(radioDiscoveryPercent = 80)).started()
            rig.suggestions = finds.take(32) + library.drop(1).take(8)
            val radios = (0 until 20).map { run ->
                rig.radio.songsLike(listOf(library[0]), count = 25, random = Random(run))
                    .joinToString("") { if (it.startsWith("find:")) "O" else "L" }
            }
            val share = radios.sumOf { it.count { kind -> kind == 'O' } } / radios.sumOf { it.length }.toDouble()
            assertTrue("$share $radios", share in 0.72..0.88)
            assertTrue(radios.toString(), radios.none { "LLL" in it })
        } finally {
            db.close()
        }
    }

    @Test
    fun ownedFindsAreExcludedAt100PercentAndNeverCountAsOutside() = timed(30) {
        val db = openTestCatalog()
        try {
            val library = (0 until 20).map { i ->
                radioTrack("lib$i", artist = "Band$i", artistId = "ar$i", albumId = "al$i", genre = "Rock")
            }
            db.putTracks(library)
            val ownedFindId = "find:owned1"
            val ownedFind = radioTrack(ownedFindId, artist = "OwnedArtist", artistId = "arOwned", albumId = "alOwned", genre = "Rock")
            val unowned1 = radioTrack("find:new1", artist = "NewArtist1", artistId = "arNew1", albumId = "alNew1", genre = "Rock")
            val unowned2 = radioTrack("find:new2", artist = "NewArtist2", artistId = "arNew2", albumId = "alNew2", genre = "Rock")

            val rig = RadioRig(
                db = db,
                prefs = PlayerPrefs(radioDiscoveryPercent = 100),
                owned = { setOf(ownedFindId) },
            ).started()
            rig.suggestions = listOf(ownedFind, unowned1, unowned2, library[1])

            val detailed = rig.radio.songsLikeDetailed(listOf(library[0]), count = 10, random = Random(7))
            assertEquals(100, detailed.effectivePercent)
            assertEquals(setOf("find:new1", "find:new2"), detailed.ids.toSet())
            assertFalse(ownedFindId in detailed.ids)
            assertEquals(setOf("find:new1", "find:new2"), detailed.fetchedOutside.map { it.id }.toSet())
            assertTrue(ownedFindId in detailed.fetchedLibrary.map { it.id })

            val balancedRig = RadioRig(
                db = db,
                prefs = PlayerPrefs(radioDiscoveryPercent = 50),
                owned = { setOf(ownedFindId) },
            ).started()
            balancedRig.suggestions = listOf(unowned1, unowned2)
            val picksAfterOwned = balancedRig.radio.songsLike(
                seeds = listOf(library[0]),
                count = 4,
                before = listOf(ownedFindId, ownedFindId),
                random = Random(3),
            )
            assertTrue("first pick after two owned finds should allow an outside track: $picksAfterOwned", picksAfterOwned.firstOrNull()?.startsWith("find:") == true)
        } finally {
            db.close()
        }
    }

    @Test
    fun queueBuildRadioSeedsResolvesFindSeedsFromOnlineDaoAndFindMap() {
        val rig = QueueRig()
        val mapScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val fromDb = onlineSong("find:inDb", "From DB")
            val fromMap = onlineSong("find:inMap", "From Map")
            rig.run { rig.db.onlineDao().insert(listOf(fromDb)) }
            val findMap = FindMap(rig.db.onlineDao(), RealLengths(), mapScope)
            findMap.hold(1L, listOf(fromMap))

            val builds = QueueBuilds(
                rig.store,
                { rig.loaders },
                { rig.live },
                { rig.health },
                rig.merge,
                rig.totals,
                { Long.MAX_VALUE },
                rig.owners,
                { error("no radio") },
                finds = findMap,
            )

            val dbSeeds = rig.run { builds.radioSeeds("find:inDb", null) }
            assertEquals(listOf("find:inDb"), dbSeeds.map { it.id })
            assertEquals("From DB", dbSeeds.single().title)

            val mapSeeds = rig.run { builds.radioSeeds("find:inMap", null) }
            assertEquals(listOf("find:inMap"), mapSeeds.map { it.id })
            assertEquals("From Map", mapSeeds.single().title)
        } finally {
            mapScope.cancel()
            rig.close()
        }
    }

    @Test
    fun autoplayPickerSkipsFallbacksAt100Percent() = timed(30) {
        val db = openTestCatalog()
        try {
            val tracks = (0 until 12).map { i ->
                radioTrack("a$i", artist = "SameArtist", artistId = "ar1", albumId = "al1", genre = "Rock")
            }
            db.putTracks(tracks)
            db.dao().insertAlbums(
                listOf(
                    AlbumEntity(
                        id = "al1", sourceId = "device", nativeId = "al1", title = "Album 1", searchKey = "album 1", sortKey = "album 1",
                        artist = "SameArtist", artistId = "ar1", year = 2000, songCount = 12, durationMs = 0, addedAt = 0, artwork = null,
                    ),
                ),
            )

            val rig100 = RadioRig(db, prefs = PlayerPrefs(radioDiscoveryPercent = 100)).started()
            val picker100 = AutoplayPicker(rig100.radio, db, rig100.totals.merge, rig100.totals.history, QueueStore(db)).also { it.random = Random(1) }
            val mix100 = picker100.picksAfterDetailed("a0", before = listOf("a0"), anchors = emptyList(), held = setOf("a0"))
            assertEquals(100, mix100.effectivePercent)
            assertTrue("100% must never fall back to library songs: ${mix100.ids}", mix100.ids.isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun autoplayOpensSessionAt100PercentEmptyAndClearDoneForAllowsRetry() {
        val playerRig = PlayerRig(listOf(PcmSong("a", 2_000), PcmSong("b", 2_000)))
        val sessions = RadioSessionController(PlayerSettings(MemoryPrefs()))
        val notices = ArrayList<String>()
        var calls = 0
        var returnEmpty100 = true
        val refill = StationRefill({ false }, { _, _ -> emptyList() }, { emptyList() })
        val autoplay = Autoplay(
            turnedOn = flowOf(true),
            picksDetailed = { _, _, _, _, _ ->
                calls++
                if (returnEmpty100) {
                    LibraryRadio.MixResult(emptyList(), 100, emptyList(), emptyList())
                } else {
                    LibraryRadio.MixResult(listOf("b"), 50, emptyList(), emptyList())
                }
            },
            playable = { ids -> ids.map { playerRig.song(it).item() } },
            stations = refill,
            show = { notices += it },
            radioSessions = sessions,
        )
        autoplay.attach(OutputSwitch(playerRig.player) { null }, scope)
        playerRig.play("a")
        assertTrue(playerRig.runUntil(2_000) { playerRig.player.isPlaying })
        autoplay.check()
        playerRig.runFor(50)

        assertEquals(1, calls)
        assertEquals(listOf(ALL_NEW_EMPTY_NOTICE), notices)
        val created = sessions.session.value
        assertNotNull(created)
        assertEquals(RadioSessionKind.AutoplayRadio, created!!.kind)
        assertEquals(100, created.appliedPercent)
        assertEquals(ALL_NEW_EMPTY_NOTICE, created.shortfallNotice)
        assertEquals(1, playerRig.player.mediaItemCount)

        returnEmpty100 = false
        autoplay.check()
        playerRig.runFor(50)
        assertEquals(1, calls)

        autoplay.clearDoneFor(recheck = false)
        playerRig.runFor(50)
        assertEquals(1, calls)

        autoplay.check()
        playerRig.runFor(50)
        assertEquals(1, calls)

        sessions.clear()
        autoplay.check()
        playerRig.runFor(50)
        assertEquals(2, calls)
        assertEquals(listOf("a", "b"), List(playerRig.player.mediaItemCount) { playerRig.player.getMediaItemAt(it).mediaId })
        autoplay.detach()
    }

    @Test
    fun autoplayStandsDownWhileRadioRetunesOrBuildsAndNeverClobbersRetune() {
        val playerRig = PlayerRig(listOf(PcmSong("a", 2_000), PcmSong("b", 2_000)))
        val sessions = RadioSessionController(PlayerSettings(MemoryPrefs()))
        val notices = ArrayList<String>()
        var calls = 0
        var gate: CompletableDeferred<Unit>? = null
        var entered: CompletableDeferred<Unit>? = null
        val refill = StationRefill({ false }, { _, _ -> emptyList() }, { emptyList() })
        val autoplay = Autoplay(
            turnedOn = flowOf(true),
            picksDetailed = { _, _, _, _, _ ->
                calls++
                entered?.complete(Unit)
                gate?.await()
                LibraryRadio.MixResult(listOf("b"), 50, emptyList(), emptyList())
            },
            playable = { ids -> ids.map { playerRig.song(it).item() } },
            stations = refill,
            show = { notices += it },
            radioSessions = sessions,
        )
        autoplay.attach(OutputSwitch(playerRig.player) { null }, scope)
        playerRig.play("a")
        assertTrue(playerRig.runUntil(2_000) { playerRig.player.isPlaying })

        val emptyExplicit = sessions.beginSession(
            queueId = 0L,
            kind = RadioSessionKind.SongRadio,
            seedId = "a",
            sourceName = "a radio",
            around = null,
            excludeIds = setOf("a"),
            overridePercent = 100,
            appliedPercent = 100,
            fetchedOutside = emptyList(),
            fetchedLibrary = emptyList(),
            shortfallNotice = ALL_NEW_EMPTY_NOTICE,
        )
        autoplay.check()
        playerRig.runFor(50)
        assertEquals(0, calls)
        assertTrue(notices.isEmpty())

        val gen1 = sessions.markRetuning(emptyExplicit.sessionId, 50)!!
        autoplay.check()
        playerRig.runFor(50)
        assertEquals(0, calls)

        sessions.updateAfterRetune(emptyExplicit.sessionId, gen1, 50, DualBucketCache(), null)
        entered = CompletableDeferred()
        gate = CompletableDeferred()
        autoplay.check()
        assertTrue(playerRig.runUntil(2_000) { entered!!.isCompleted })
        assertEquals(1, calls)

        val raceGen = sessions.markRetuning(emptyExplicit.sessionId, 75)!!
        gate!!.complete(Unit)
        playerRig.runFor(50)
        assertEquals(1, playerRig.player.mediaItemCount)
        assertTrue(sessions.session.value!!.isRetuning)
        assertEquals(raceGen, sessions.session.value!!.retuneGen)

        entered = null
        gate = null
        sessions.clearRetuningIfCurrent(emptyExplicit.sessionId, raceGen)
        autoplay.check()
        playerRig.runFor(50)
        assertEquals(2, calls)
        assertEquals(listOf("a", "b"), List(playerRig.player.mediaItemCount) { playerRig.player.getMediaItemAt(it).mediaId })
        autoplay.detach()

        val db = openTestCatalog()
        val store = QueueStore(db)
        val buildScope = MainScope()
        val buildRig = PlayerRig(listOf(PcmSong("s0", 2_000), PcmSong("s1", 2_000)))
        var window: QueueWindow? = null
        val output = OutputSwitch(buildRig.player) { window }
        var buildAutoplay: Autoplay? = null
        try {
            db.songs(2)
            val merge = db.testMerge(null)
            val owners = WorkOwners()
            val totals = PlayTotals(db, merge, { Long.MAX_VALUE }, MutableStateFlow("home"), {}, 500)
            val sets = PlaylistSets(db)
            val live = LivePicks(db, merge, totals, owners, { Long.MAX_VALUE }, { System.currentTimeMillis() }, 500)
            val health = HealthBuild(db, merge, owners, { Long.MAX_VALUE }, 500, 100)
            val loaders = ListLoaders(
                db, merge, { Long.MAX_VALUE }, sets, owners, Drains(Files.createTempDirectory("drain").toFile()), totals, { null },
                { error("no downloads") }, { error("no sorted library") }, { health }, { live }, server = { null },
            )
            val builds = QueueBuilds(store, { loaders }, { live }, { health }, merge, totals, { Long.MAX_VALUE }, owners, { error("no radio") })
            val buildGate = CompletableDeferred<Unit>()
            builds.pool = { _, _, _, _ ->
                buildGate.await()
                emptyList()
            }
            val starts = QueueStarts(db, { loaders }, { live }, { health }, owners)
            val guard = PlayGuard({ output.replacements }, { "home" })
            val w = QueueWindow(
                player = output,
                inner = { buildRig.player },
                store = store,
                fill = builds,
                starts = starts,
                items = { ids -> ids.map { id -> buildRig.song(id).item() } },
                account = { "home" },
                guard = guard,
                scope = buildScope,
                sizes = WindowSizes(window = 20, ahead = 12, topUpAt = 6, behind = 4, trimAt = 8),
            )
            window = w
            var buildCalls = 0
            buildAutoplay = Autoplay(
                turnedOn = flowOf(true),
                picksDetailed = { _, _, _, _, _ ->
                    buildCalls++
                    LibraryRadio.MixResult(listOf("s1"), 50, emptyList(), emptyList())
                },
                playable = { ids -> ids.map { buildRig.song(it).item() } },
                stations = refill,
                show = {},
                radioSessions = null,
            )
            buildAutoplay.attach(output, buildScope, w)

            var started: PlayAnswer? = null
            val playJob = buildScope.launch {
                started = w.play(PlayRequest(ListSpec.Radio("s0", "Song 0 radio")))
            }
            val deadline = System.currentTimeMillis() + 5_000L
            while ((started == null || !playJob.isCompleted) && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals(true, started?.started)
            assertTrue(buildRig.runUntil(2_000) { buildRig.player.isPlaying && w.building.value.isNotEmpty() })

            buildAutoplay.check()
            buildRig.runFor(50)
            assertEquals(0, buildCalls)

            buildGate.complete(Unit)
            val joinDeadline = System.currentTimeMillis() + 5_000L
            while ((w.building.value.isNotEmpty() || !w.atLogicalEnd) && System.currentTimeMillis() < joinDeadline) {
                shadowOf(Looper.getMainLooper()).idle()
                runBlocking { store.inTurn { } }
                Thread.sleep(5)
            }
            assertTrue(w.building.value.isEmpty())
            assertTrue(w.atLogicalEnd)

            buildAutoplay.check()
            buildRig.runFor(50)
            assertEquals(1, buildCalls)
            assertEquals(listOf("s0", "s1"), List(output.mediaItemCount) { output.getMediaItemAt(it).mediaId })
        } finally {
            buildAutoplay?.detach()
            window?.release()
            buildScope.cancel()
            store.scope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            db.close()
        }
    }

    @Test
    fun whenNotBlendingRunsImmediatelyDuringPreloadAndDefersStrictlyDuringActiveHandover() {
        val crossfade = AutomixSettings(maxOverlapMs = 1_500, smart = false)
        val rig = PlayerRig(listOf(PcmSong("a", 5_000), PcmSong("b", 2_500, sign = -1)))
        rig.play("a", "b", settings = crossfade)

        assertTrue(rig.runUntil(4_000) { rig.decks[1].playbackState != Player.STATE_IDLE })
        assertFalse("spare preload is not an active audible blend", rig.player.isBlending)

        var upkeepRanDuringPreload = false
        var blendSafeRanDuringPreload = false
        rig.player.upkeep { upkeepRanDuringPreload = true }
        rig.player.whenNotBlending { blendSafeRanDuringPreload = true }
        assertTrue("whenNotBlending must run immediately during preload", blendSafeRanDuringPreload)
        assertFalse("upkeep still defers during preload", upkeepRanDuringPreload)

        assertTrue(rig.runUntil(9_000) { rig.player.isBlending })
        var blendSafeRanDuringHandover = false
        rig.player.whenNotBlending { blendSafeRanDuringHandover = true }
        assertFalse("whenNotBlending must defer while two decks are audibly blending", blendSafeRanDuringHandover)

        assertTrue(rig.runUntil(6_000) { !rig.player.isBlending })
        rig.runFor(20)
        assertTrue("whenNotBlending must drain right after finishFade", blendSafeRanDuringHandover)
    }

    @Test
    fun cancelledRetuneQueuedDuringActiveCrossfadeNeverCommitsAfterFinishFade() {
        val db = openTestCatalog()
        val store = QueueStore(db)
        val testScope = MainScope()
        val crossfade = AutomixSettings(maxOverlapMs = 1_500, smart = false)
        val playerRig = PlayerRig(
            listOf(
                PcmSong("s0", 5_000),
                PcmSong("s1", 2_500, sign = -1),
                PcmSong("s2", 2_500),
                PcmSong("s3", 2_500),
                PcmSong("s4", 2_500),
            ),
        )
        var window: QueueWindow? = null
        val output = OutputSwitch(playerRig.player) { window }
        var queuedOnBlendWait = 0
        val trackedInner: EditableQueue = object : EditableQueue by playerRig.player {
            override fun whenNotBlending(write: () -> Unit) {
                queuedOnBlendWait++
                playerRig.player.whenNotBlending(write)
            }
        }
        try {
            db.songs(5)
            val merge = db.testMerge(null)
            val owners = WorkOwners()
            val totals = PlayTotals(db, merge, { Long.MAX_VALUE }, MutableStateFlow("home"), {}, 500)
            val sets = PlaylistSets(db)
            val live = LivePicks(db, merge, totals, owners, { Long.MAX_VALUE }, { System.currentTimeMillis() }, 500)
            val health = HealthBuild(db, merge, owners, { Long.MAX_VALUE }, 500, 100)
            val loaders = ListLoaders(
                db, merge, { Long.MAX_VALUE }, sets, owners, Drains(Files.createTempDirectory("drain").toFile()), totals, { null },
                { error("no downloads") }, { error("no sorted library") }, { health }, { live }, server = { null },
            )
            val builds = QueueBuilds(store, { loaders }, { live }, { health }, merge, totals, { Long.MAX_VALUE }, owners, { error("no radio") })
            val starts = QueueStarts(db, { loaders }, { live }, { health }, owners)
            val guard = PlayGuard({ output.replacements }, { "home" })
            val radioSource = QueueSource.Played("Song 0 radio")
            val w = QueueWindow(
                player = output,
                inner = { trackedInner },
                store = store,
                fill = builds,
                starts = starts,
                items = { ids -> ids.map { id -> playerRig.song(id).item() } },
                account = { "home" },
                guard = guard,
                scope = testScope,
                sizes = WindowSizes(window = 20, ahead = 12, topUpAt = 6, behind = 4, trimAt = 8),
            )
            window = w
            playerRig.player.automix = crossfade

            var played: PlayAnswer? = null
            val playJob = testScope.launch {
                played = w.play(PlayRequest(ListSpec.Ids(listOf("s0", "s1", "s2")), word = radioSource.encoded()))
            }
            val startDeadline = System.currentTimeMillis() + 5_000L
            while (played == null && !playJob.isCompleted && System.currentTimeMillis() < startDeadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals(true, played?.started)
            runBlocking { store.inTurn { } }
            shadowOf(Looper.getMainLooper()).idle()
            val activeQueueId = w.queueId
            assertTrue(activeQueueId != 0L)

            assertTrue(playerRig.runUntil(9_000) { playerRig.player.isBlending })
            assertTrue(playerRig.player.isBlending)

            val cancelledJob = testScope.launch {
                w.replaceRadioUpcoming(
                    expectedQueueId = activeQueueId,
                    isReplaceable = { it.queueSource == radioSource },
                    newTrackIds = listOf("s3"),
                    source = radioSource.encoded(),
                    autoplay = false,
                    isStillValid = { true },
                )
            }
            val wait1Deadline = System.currentTimeMillis() + 5_000L
            while (queuedOnBlendWait < 1 && System.currentTimeMillis() < wait1Deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals(1, queuedOnBlendWait)

            var staleGenValid = true
            var staleGenResult: Boolean? = null
            val staleGenJob = testScope.launch {
                staleGenResult = w.replaceRadioUpcoming(
                    expectedQueueId = activeQueueId,
                    isReplaceable = { it.queueSource == radioSource },
                    newTrackIds = listOf("s4"),
                    source = radioSource.encoded(),
                    autoplay = false,
                    isStillValid = { staleGenValid },
                )
            }
            val wait2Deadline = System.currentTimeMillis() + 5_000L
            while (queuedOnBlendWait < 2 && System.currentTimeMillis() < wait2Deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(5)
            }
            assertEquals(2, queuedOnBlendWait)
            assertTrue("player must still be blending before cancellation", playerRig.player.isBlending)

            cancelledJob.cancel()
            staleGenValid = false
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(playerRig.runUntil(6_000) { !playerRig.player.isBlending })
            playerRig.runFor(20)
            runBlocking { store.inTurn { } }
            shadowOf(Looper.getMainLooper()).idle()

            assertTrue(cancelledJob.isCancelled)
            assertTrue(staleGenJob.isCompleted)
            assertEquals(false, staleGenResult)
            assertEquals(
                listOf("s0", "s1", "s2"),
                List(output.mediaItemCount) { output.getMediaItemAt(it).mediaId },
            )
            val persisted = runBlocking {
                store.inTurn { store.page(activeQueueId, QueueOrder.Play, null, true, Int.MAX_VALUE, Floors.NONE) }
            }.map { it.trackId }
            assertEquals(listOf("s0", "s1", "s2"), persisted)
        } finally {
            window?.release()
            testScope.cancel()
            store.scope.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            db.close()
        }
    }

    @Test
    fun replaceRadioUpcomingPreservesSeedPendingEditsAndInterleavedUserTracks() {
        val rig = QueueRig(sizes = WindowSizes(window = 50, ahead = 30, topUpAt = 10, behind = 10, trimAt = 20))
        try {
            rig.db.songs(12)
            val gate = CompletableDeferred<Unit>()
            rig.builds.pool = { _, _, _, _ ->
                gate.await()
                listOf("s2", "s3", "s4")
            }

            val answer = rig.play(PlayRequest(ListSpec.Radio("s0", "Song 0 radio")))
            assertTrue(answer.started)
            rig.until("radio list is building in places") { rig.window.building.value.size == 1 }
            val radioListId = rig.window.building.value.single().listId
            val radioQueueId = rig.window.queueId

            var addedNext: Added? = null
            val addJob = rig.scope.launch { addedNext = rig.window.addList(ListSpec.Ids(listOf("s1")), next = true, source = null) }
            rig.until("user play-next added") { addedNext != null || addJob.isCompleted }
            rig.settle()
            val pendingBefore = rig.run { rig.store.inTurn { rig.store.dao.pending(radioListId) } }
            assertTrue("expected pending user edit while radio builds", pendingBefore.isNotEmpty())

            val radioSource = QueueSource.Played("Song 0 radio")
            var replaced: Boolean? = null
            val retuneJob = rig.scope.launch {
                replaced = rig.window.replaceRadioUpcoming(
                    expectedQueueId = radioQueueId,
                    isReplaceable = { it.queueSource == radioSource || it.isAutoplay },
                    newTrackIds = listOf("s5", "s6", "s7"),
                    source = radioSource.encoded(),
                    autoplay = false,
                )
            }
            rig.until("retune committed") { replaced != null || retuneJob.isCompleted }
            assertEquals(true, replaced)
            rig.settle()

            assertTrue("cancelled builder removed from places", rig.window.building.value.isEmpty())
            assertEquals("s0", rig.current())
            assertEquals(listOf("s0", "s1", "s5", "s6", "s7"), rig.held())
            assertEquals(listOf("s0", "s1", "s5", "s6", "s7"), rig.songs(QueueOrder.Play))
            val seedRowAfter = rig.run { rig.store.inTurn { rig.store.dao.entry(radioQueueId, entryOf(radioListId, 0)) } }
            assertNotNull("seed row entryOf(listId, 0) must be preserved", seedRowAfter)
            assertEquals("s0", seedRowAfter!!.trackId)
            val pendingAfter = rig.run { rig.store.inTurn { rig.store.dao.pending(radioListId) } }
            assertTrue("pending edits must be drained and applied", pendingAfter.isEmpty())

            var addedTail1: Added? = null
            val tail1Job = rig.scope.launch { addedTail1 = rig.window.addList(ListSpec.Ids(listOf("s8")), next = false, source = null) }
            rig.until("s8 added") { addedTail1 != null || tail1Job.isCompleted }
            rig.settle()
            rig.player.moveMediaItem(5, 3)
            rig.settle()
            var addedTail2: Added? = null
            val tail2Job = rig.scope.launch { addedTail2 = rig.window.addList(ListSpec.Ids(listOf("s9")), next = false, source = null) }
            rig.until("s9 added") { addedTail2 != null || tail2Job.isCompleted }
            rig.settle()
            assertEquals(listOf("s0", "s1", "s5", "s8", "s6", "s7", "s9"), rig.held())

            var replaced2: Boolean? = null
            val retune2 = rig.scope.launch {
                replaced2 = rig.window.replaceRadioUpcoming(
                    expectedQueueId = radioQueueId,
                    isReplaceable = { it.queueSource == radioSource || it.isAutoplay },
                    newTrackIds = listOf("s10", "s11"),
                    source = radioSource.encoded(),
                    autoplay = false,
                )
            }
            rig.until("second retune committed") { replaced2 != null || retune2.isCompleted }
            assertEquals(true, replaced2)
            rig.settle()
            assertEquals(listOf("s0", "s1", "s10", "s11", "s8", "s9"), rig.held())
            assertEquals(listOf("s0", "s1", "s10", "s11", "s8", "s9"), rig.songs(QueueOrder.Play))

            rig.player.shuffleModeEnabled = true
            rig.settle()
            val expectedOrderBefore = upcoming(rig.player).map { rig.player.getMediaItemAt(it) }
            val leadingBefore = expectedOrderBefore.takeWhile { it.queueSource != radioSource && !it.isAutoplay }.map { it.mediaId }
            val trailingBefore = expectedOrderBefore.drop(leadingBefore.size).filter { it.queueSource != radioSource && !it.isAutoplay }.map { it.mediaId }

            var replaced3: Boolean? = null
            val retune3 = rig.scope.launch {
                replaced3 = rig.window.replaceRadioUpcoming(
                    expectedQueueId = radioQueueId,
                    isReplaceable = { it.queueSource == radioSource || it.isAutoplay },
                    newTrackIds = listOf("s2", "s3"),
                    source = radioSource.encoded(),
                    autoplay = false,
                )
            }
            rig.until("shuffle retune committed") { replaced3 != null || retune3.isCompleted }
            assertEquals(true, replaced3)
            rig.settle()

            val shuffledUpcoming = upcoming(rig.player).map { rig.player.getMediaItemAt(it).mediaId }
            assertEquals(leadingBefore + listOf("s2", "s3") + trailingBefore, shuffledUpcoming)
            assertEquals("s0", rig.current())
        } finally {
            rig.close()
        }
    }

    @Test
    fun radioSessionControllerEnforcesMonotonicRetuneGenAndClearing() = runBlocking {
        val controller = RadioSessionController(PlayerSettings(MemoryPrefs()))
        val s1 = controller.beginSession(
            queueId = 10L,
            kind = RadioSessionKind.AlbumRadio,
            seedId = "t0",
            sourceName = "Album radio",
            around = RadioAround.Album("al1"),
            excludeIds = setOf("t0"),
            overridePercent = 75,
            appliedPercent = 75,
            fetchedOutside = emptyList(),
            fetchedLibrary = emptyList(),
            shortfallNotice = null,
        )
        assertEquals(RadioAround.Album("al1"), controller.activeAround)

        val gen1 = controller.markRetuning(s1.sessionId, overridePercent = 80)
        assertEquals(1L, gen1)
        assertTrue(controller.session.value!!.isRetuning)

        val gen2 = controller.markRetuning(s1.sessionId, overridePercent = 100)
        assertEquals(2L, gen2)

        controller.updateAfterRetune(s1.sessionId, gen1!!, 80, DualBucketCache(), null)
        assertTrue(controller.session.value!!.isRetuning)
        assertEquals(75, controller.session.value!!.appliedPercent)

        controller.updateAfterRetune(s1.sessionId, gen2!!, 100, DualBucketCache(), ALL_NEW_EMPTY_NOTICE)
        assertFalse(controller.session.value!!.isRetuning)
        assertEquals(100, controller.session.value!!.appliedPercent)
        assertEquals(100, controller.session.value!!.overridePercent)
        assertEquals(ALL_NEW_EMPTY_NOTICE, controller.session.value!!.shortfallNotice)

        controller.onSavedAsDefault(100)
        assertNull(controller.session.value!!.overridePercent)

        val gen3 = controller.markRetuning(s1.sessionId, overridePercent = 75)
        assertEquals(3L, gen3)
        assertEquals(75, controller.session.value!!.overridePercent)
        controller.onSavedAsDefault(75)
        assertNull(controller.session.value!!.overridePercent)
        controller.updateAfterRetune(s1.sessionId, gen3!!, 75, DualBucketCache(), null)
        assertFalse(controller.session.value!!.isRetuning)
        assertEquals(75, controller.session.value!!.appliedPercent)
        assertNull(controller.session.value!!.overridePercent)

        controller.setOverride(s1.sessionId, 60)
        assertEquals(60, controller.session.value!!.overridePercent)
        assertEquals(3L, controller.session.value!!.retuneGen)

        val gen4 = controller.markRetuning(s1.sessionId, overridePercent = 100)!!
        assertNull("an older change never ends a newer one", controller.retuneFailed(s1.sessionId, gen3, 60, 75))
        assertTrue(controller.session.value!!.isRetuning)
        val words = controller.retuneFailed(s1.sessionId, gen4, previousOverride = 60, globalDefaultPercent = 75)
        assertEquals("Couldn't update this radio, so it stays at 75%", words)
        assertFalse(controller.session.value!!.isRetuning)
        assertEquals(75, controller.session.value!!.appliedPercent)
        assertEquals(75, controller.session.value!!.overridePercent)
        assertEquals(words, controller.session.value!!.shownNotice)
        controller.markRetuning(s1.sessionId, overridePercent = 100)
        assertNull(controller.session.value!!.shownNotice)

        controller.clearIfQueueChanged(10L)
        assertNotNull(controller.session.value)
        controller.clearIfQueueChanged(11L)
        assertNull(controller.session.value)
        assertNull(controller.activeAround)
    }

    @Test
    fun failedInitialSuggestionFetchDoesNotPoisonDualBucketCache() = timed(30) {
        val db = openTestCatalog()
        try {
            val library = (0 until 10).map { i ->
                radioTrack("lib$i", artist = "Band$i", artistId = "ar$i", albumId = "al$i", genre = "Rock")
            }
            db.putTracks(library)
            val merge = db.testMerge(null)
            val totals = TotalsRig(db, merge).also { it.started() }
            val radio = LibraryRadio(
                db = db,
                totals = totals.totals,
                suggestions = { _, _, _ -> throw SubsonicException.Unreachable(IOException("offline")) },
                prefs = flowOf(PlayerPrefs(radioDiscoveryPercent = 75)),
                page = RADIO_PAGE,
                owned = { emptySet() },
                clock = { NOW },
            )
            val mix = radio.songsLikeDetailed(listOf(library[0]), count = 10, random = Random(1))
            assertFalse("network failure must report serverFetched = false", mix.serverFetched)
            assertEquals(75, mix.effectivePercent)

            val controller = RadioSessionController(PlayerSettings(MemoryPrefs()))
            val session = controller.beginSession(
                queueId = 42L,
                kind = RadioSessionKind.SongRadio,
                seedId = library[0].id,
                sourceName = "Song radio",
                around = null,
                excludeIds = setOf(library[0].id),
                overridePercent = null,
                appliedPercent = mix.effectivePercent,
                fetchedOutside = mix.fetchedOutside,
                fetchedLibrary = mix.fetchedLibrary,
                shortfallNotice = null,
                serverFetched = mix.serverFetched,
            )
            assertNull("failed fetch must not record fetchedOutsideAtPercent", session.cache.fetchedOutsideAtPercent)
            assertTrue(session.cache.needsOutsideFetch(75))
            assertTrue(session.cache.needsLibraryFetch(50))
        } finally {
            db.close()
        }
    }
}
