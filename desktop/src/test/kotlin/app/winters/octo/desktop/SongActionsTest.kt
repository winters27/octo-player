package app.winters.octo.desktop

import app.winters.octo.desktop.player.DesktopPlayer
import app.winters.octo.desktop.player.PlayerState
import app.winters.octo.desktop.player.QueueEntry
import app.winters.octo.desktop.player.SilentPlayer
import app.winters.octo.desktop.secrets.SessionOnlySecrets
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.lyrics.OnlineLyrics
import app.winters.octo.subsonic.ArtistRef
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Ratings, radios and removals from the menus, against a pretend server.
class SongActionsTest {
    @get:Rule val temp = TemporaryFolder()

    private val server = FakeServer()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val player = SilentPlayer()

    @After
    fun stop() {
        scope.cancel()
        server.close()
    }

    private fun app(extensions: List<String> = emptyList(), player: DesktopPlayer = this.player): AppState {
        val settings = SettingsStore(File(temp.root, "settings.json"), 0)
        val http = OkHttpClient()
        return AppState(
            settings,
            Accounts(settings, SessionOnlySecrets(), http),
            http,
            scope,
            DesktopOs.Windows,
            player,
            OnlineLyrics(http, server.address.toHttpUrl()),
            restored = server.connection(extensions),
        )
    }

    // Waits a little for the fake server to hear a call, since the client
    // answers on its own thread.
    private fun waitFor(what: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < until) Thread.sleep(20)
        assertTrue("waited too long", what())
    }

    private fun callsTo(endpoint: String) = server.calls.filter { it.url.pathSegments.last() == endpoint }

    private fun queueIds() = player.state.value.queue.map { it.song.id }

    private val one = Song("s1", "One", artist = "Radiohead", userRating = 2)
    private val two = Song("s2", "Two", artist = "Radiohead")

    @Test
    fun onlyTheOutsideSongThatStartsSoundingAsksForMissingArtists() {
        val playback = MutableStateFlow(PlayerState())
        val audio = object : DesktopPlayer by player {
            override val state = playback
        }
        val app = app(listOf("octoStreamVersions:1"), audio)
        val lead = ArtistRef("a", "A")
        val credits = listOf(lead, ArtistRef("b", "B"))
        val song = one.copy(isExternal = true, artists = listOf(lead))
        server.answer("getSong", """"song":{"id":"s1","isExternal":true,"artists":[{"id":"a","name":"A"},{"id":"b","name":"B"}]}""")
        fun play(key: Long, row: Song, audible: Boolean = true, id: String = row.id) {
            val entry = QueueEntry(key, row)
            playback.value = PlayerState(queue = listOf(entry), current = entry, playing = true, soundPlaying = audible, playId = id)
        }
        play(1, two)
        play(2, two.copy(isExternal = true, artists = credits))
        play(3, two.copy(isExternal = true), id = "library")
        play(4, two.copy(isExternal = true), audible = false)
        play(5, song)
        waitFor { app.songArtists(song).links == credits }
        assertEquals("A, B", app.songArtists(song).line)
        assertEquals("Radiohead", app.songArtists(one).line)
        playback.value = playback.value.copy(playing = false, soundPlaying = false)
        play(5, song)
        assertEquals(listOf(song.id), callsTo("getSong").map { it.url.queryParameter("id") })
        assertEquals(listOf(lead), app.songArtists(song.copy(isExternal = false)).links)
        assertEquals(credits.reversed(), app.songArtists(song.copy(artists = credits.reversed())).links)
        playback.value = PlayerState()
        app.forgetArtists(setOf(song.id))
        assertEquals(listOf(lead), app.songArtists(song).links)
        assertEquals("Radiohead", app.songArtists(song).line)

        val old = song.copy(artists = credits)
        server.answer("getSong", """"song":{"id":"s1","isExternal":true,"artists":[{"id":"a","name":"A"},{"id":"c","name":"C"}]}""")
        play(6, old)
        waitFor { app.songArtists(old).line == "A, C" }
        assertEquals(listOf(lead, ArtistRef("c", "C")), app.songArtists(old).links)
        assertEquals(2, callsTo("getSong").size)
    }

    @Test
    fun aRatingShowsAtOnceAndReachesTheServer() {
        server.answer("setRating")
        val app = app()
        assertEquals(2, app.ratingOf(one))
        assertEquals(0, app.ratingOf(two))
        app.setRating(listOf(one, two), 4)
        assertEquals(4, app.ratingOf(one))
        assertEquals(4, app.ratingOf(two))
        waitFor { callsTo("setRating").size == 2 }
        assertEquals(listOf("s1" to "4", "s2" to "4"), callsTo("setRating").map { it.url.queryParameter("id") to it.url.queryParameter("rating") })
        assertEquals(4, app.ratingOf(one))
        assertNull(app.notice)
    }

    @Test
    fun aRatingTheServerRefusesGoesBackAndSaysSo() {
        server.answerBy("setRating") { request -> if (request.url.queryParameter("id") == "s2") server.failed(50, "Not allowed") else server.ok() }
        val app = app()
        app.setRating(listOf(one, two), 5)
        waitFor { app.notice != null }
        assertEquals(5, app.ratingOf(one))
        assertEquals(0, app.ratingOf(two))
        assertTrue(app.notice!!.startsWith("Couldn't change the rating"))
    }

    @Test
    fun clearingARatingSendsZero() {
        server.answer("setRating")
        val app = app()
        app.setRating(listOf(one), 0)
        assertEquals(0, app.ratingOf(one))
        waitFor { callsTo("setRating").isNotEmpty() }
        assertEquals("0", callsTo("setRating").single().url.queryParameter("rating"))
    }

    @Test
    fun aRadioPlaysTheSongThenSongsLikeIt() {
        // The server sends the seed back and one song twice.
        server.answer("getSimilarSongs2", """"similarSongs2":{"song":[${songJson("s1", "One")},${songJson("s7", "Seven")},${songJson("s8", "Eight")},${songJson("s7", "Seven")}]}""")
        val app = app()
        app.startRadio(one)
        assertEquals("s1", player.state.value.current?.song?.id)
        waitFor { queueIds().size == 3 }
        assertEquals(listOf("s1", "s7", "s8"), queueIds())
        assertEquals("s1", callsTo("getSimilarSongs2").single().url.queryParameter("id"))
        assertEquals("100", callsTo("getSimilarSongs2").single().url.queryParameter("count"))
        assertEquals("50", callsTo("getSimilarSongs2").single().url.queryParameter("octoDiscovery"))
        // Octo answers in its own order of fit, since the app mixes the radio.
        assertEquals("client", callsTo("getSimilarSongs2").single().url.queryParameter("octoMix"))
    }

    @Test
    fun mostlyNewAsksForMoreSongs() {
        server.answer("getSimilarSongs2", """"similarSongs2":{"song":[${songJson("s7", "Seven")}]}""")
        val app = app()
        app.settings.update { it.copy(playback = it.playback.copy(radioDiscoveryPercent = 85)) }
        app.startRadio(one)
        waitFor { callsTo("getSimilarSongs2").isNotEmpty() }
        assertEquals("100", callsTo("getSimilarSongs2").single().url.queryParameter("count"))
    }

    @Test
    fun onlyMyLibraryNeverOpensAnArtistRadioWithAFoundSong() {
        // No library songs by the artist and no top songs: the server's songs
        // found online don't open the radio.
        server.answer("getSimilarSongs2", """"similarSongs2":{"song":[${songJson("y1", "Found")}]}""")
        server.fail("getTopSongs", 70, "Not found")
        val app = app()
        app.settings.update { it.copy(playback = it.playback.copy(radioDiscoveryPercent = 0)) }
        app.startArtistRadio("ar1", "Radiohead")
        waitFor { app.notice != null }
        assertEquals("Couldn't find songs like Radiohead", app.notice)
        assertTrue(queueIds().isEmpty())
    }

    @Test
    fun aRadioWithNothingLikeItKeepsTheSongPlayingAndSaysSo() {
        server.fail("getSimilarSongs2", 70, "Not found")
        val app = app()
        app.startRadio(one)
        waitFor { app.notice != null }
        assertEquals("Couldn't find songs like One", app.notice)
        assertEquals(listOf("s1"), queueIds())
        assertTrue(player.state.value.playing)
    }

    @Test
    fun aRadioAddsNothingOnceTheListenerPutOnSomethingElse() {
        val answered = CountDownLatch(1)
        server.answerBy("getSimilarSongs2") {
            answered.await(5, TimeUnit.SECONDS)
            server.ok(""""similarSongs2":{"song":[${songJson("s7", "Seven")}]}""")
        }
        val app = app()
        app.startRadio(one)
        app.play(listOf(two))
        answered.countDown()
        waitFor { callsTo("getSimilarSongs2").isNotEmpty() }
        Thread.sleep(300)
        assertEquals(listOf("s2"), queueIds())
        assertNull(app.notice)
    }

    @Test
    fun anArtistRadioFallsBackToTheirTopSongs() {
        server.answer("getSimilarSongs2", """"similarSongs2":{}""")
        server.answer("getTopSongs", """"topSongs":{"song":[${songJson("t1", "Top one")},${songJson("t2", "Top two")}]}""")
        val app = app()
        app.startArtistRadio("ar1", "Radiohead")
        waitFor { queueIds().size >= 2 }
        assertEquals(listOf("t1", "t2"), queueIds())
        assertEquals("ar1", callsTo("getSimilarSongs2").single().url.queryParameter("id"))
        assertEquals("Radiohead", callsTo("getTopSongs").single().url.queryParameter("artist"))
    }

    private fun twoPartRadio(followUp: (RecordedRequest) -> String) {
        server.answerBy("getSimilarSongs2") { request ->
            when {
                request.url.queryParameter("octoFollowUp") != null -> followUp(request)
                request.url.queryParameter("id") == "s2" -> server.ok(""""similarSongs2":{"song":[${songJson("t1", "Two's radio")}]}""")
                request.url.queryParameter("octoProgressive") == "true" ->
                    server.ok(""""similarSongs2":{"octoFollowUp":"tok-1","song":[${songJson("s7", "Seven")},${songJson("s8", "Eight")},${songJson("s9", "Nine")}]}""")
                else -> server.ok(""""similarSongs2":{"song":[${songJson("s7", "Seven")},${songJson("r1", "Rest one")}]}""")
            }
        }
    }

    @Test
    fun aTwoPartRadioQueuesItsFirstSongsWhileTheRestIsStillOnItsWay() {
        val rest = CountDownLatch(1)
        twoPartRadio {
            rest.await(10, TimeUnit.SECONDS)
            server.ok(""""similarSongs2":{"song":[${songJson("r1", "Rest one")},${songJson("s8", "Eight")},${songJson("r2", "Rest two")}]}""")
        }
        val app = app(listOf("octoRadioFollowUp:1"))
        app.startRadio(one)
        waitFor { queueIds().size == 4 }
        val firstPart = queueIds()
        assertEquals("s1", firstPart.first())
        assertEquals(setOf("s7", "s8", "s9"), firstPart.drop(1).toSet())
        assertEquals(1L, rest.count)
        val start = callsTo("getSimilarSongs2").first().url
        assertEquals("true", start.queryParameter("octoProgressive"))
        assertEquals("client", start.queryParameter("octoMix"))
        rest.countDown()
        waitFor { queueIds().size == 6 }
        assertEquals(firstPart, queueIds().take(4))
        assertEquals(setOf("r1", "r2"), queueIds().drop(4).toSet())
        assertNull(app.notice)
    }

    @Test
    fun anotherRadioStopsTheFirstRadiosFollowUp() {
        val rest = CountDownLatch(1)
        twoPartRadio {
            rest.await(10, TimeUnit.SECONDS)
            server.ok(""""similarSongs2":{"song":[${songJson("r1", "Rest one")}]}""")
        }
        val app = app(listOf("octoRadioFollowUp:1"))
        app.startRadio(one)
        val firstRadio = app.radioJob
        waitFor { queueIds().size == 4 && callsTo("getSimilarSongs2").any { it.url.queryParameter("octoFollowUp") != null } }
        app.startRadio(two)
        waitFor { firstRadio?.isCompleted == true }
        assertEquals(1L, rest.count)
        waitFor { queueIds() == listOf("s2", "t1") }
        rest.countDown()
        app.radioJob?.let { job -> runBlocking { job.join() } }
        assertEquals(listOf("s2", "t1"), queueIds())
    }

    @Test
    fun aServerWithoutFollowUpsIsAskedForOneList() {
        server.answer("getSimilarSongs2", """"similarSongs2":{"octoFollowUp":"ignored","song":[${songJson("s7", "Seven")}]}""")
        val app = app()
        app.startRadio(one)
        waitFor { queueIds().size == 2 }
        assertEquals(listOf("s1", "s7"), queueIds())
        assertNull(callsTo("getSimilarSongs2").single().url.queryParameter("octoProgressive"))
    }

    @Test
    fun anExpiredFollowUpFallsBackToOneListWithoutRepeatingTheFirstPart() {
        twoPartRadio { server.failed(70, "No such radio") }
        val app = app(listOf("octoRadioFollowUp:1"))
        app.startRadio(one)
        waitFor { queueIds().size == 5 }
        assertEquals(setOf("s7", "s8", "s9"), queueIds().subList(1, 4).toSet())
        assertEquals("r1", queueIds().last())
        val fallback = callsTo("getSimilarSongs2").last().url
        assertEquals("s1", fallback.queryParameter("id"))
        assertNull(fallback.queryParameter("octoProgressive"))
        assertNull(fallback.queryParameter("octoFollowUp"))
    }

    @Test
    fun anArtistRadioPlaysTheirTopSongBeforeTheRadioAnswers() {
        val answered = CountDownLatch(1)
        server.answer("getTopSongs", """"topSongs":{"song":[${songJson("t1", "Top one")},${songJson("t2", "Top two")}]}""")
        server.answerBy("getSimilarSongs2") {
            answered.await(10, TimeUnit.SECONDS)
            server.ok(""""similarSongs2":{"song":[${songJson("s7", "Seven")}]}""")
        }
        val app = app()
        app.startArtistRadio("ar1", "Radiohead")
        waitFor { player.state.value.current?.song?.id == "t1" }
        assertEquals(1L, answered.count)
        answered.countDown()
        waitFor { queueIds().size == 3 }
        assertEquals("t1", queueIds().first())
        assertEquals(setOf("t2", "s7"), queueIds().drop(1).toSet())
    }

    @Test
    fun theRadioSeedIsTheMostPlayedSongOrTheFirst() {
        val songs = listOf(Song("a", playCount = 0), Song("b", playCount = 3), Song("c", playCount = 9), Song("d", playCount = 9))
        assertEquals("c", radioSeed(songs)?.id)
        assertEquals("a", radioSeed(listOf(Song("a"), Song("b")))?.id)
        assertNull(radioSeed(emptyList()))
    }

    @Test
    fun anAlbumRadioShowsANoticeWhenTheAlbumCannotBeReadOrIsEmpty() {
        server.fail("getAlbum", 70, "Album not found")
        val app = app()
        app.startAlbumRadio("al-missing")
        waitFor { app.notice != null }
        assertTrue("expected failure notice, got: ${app.notice}", app.notice!!.startsWith("Couldn't start album radio:"))

        app.notice = null
        server.answer("getAlbum", """"album":{"id":"al-empty","name":"Empty","song":[]}""")
        app.startAlbumRadio("al-empty")
        waitFor { app.notice != null }
        assertEquals("Couldn't find songs for this album", app.notice)
    }

    @Test
    fun rowsComeOutOfAPlaylistInOneCallByTheirPlaces() {
        server.answer("updatePlaylist")
        val app = app()
        app.removeFromPlaylist("p1", listOf(7, 2, 7))
        waitFor { callsTo("updatePlaylist").isNotEmpty() }
        val call = callsTo("updatePlaylist").single()
        assertEquals("GET", call.method)
        assertEquals("p1", call.url.queryParameter("playlistId"))
        assertEquals(listOf("2", "7"), call.url.queryParameterValues("songIndexToRemove"))
        // The sidebar's counts are read again afterwards.
        waitFor { callsTo("getPlaylists").size >= 2 }
    }

    @Test
    fun aServerThatTakesFormsGetsTheRemovalsInTheBody() {
        server.answer("updatePlaylist")
        val app = app(extensions = listOf("formPost:1"))
        app.removeFromPlaylist("p1", listOf(3))
        waitFor { callsTo("updatePlaylist").isNotEmpty() }
        val call = callsTo("updatePlaylist").single()
        assertEquals("POST", call.method)
        assertEquals("playlistId=p1&songIndexToRemove=3", call.body?.utf8())
    }

    @Test
    fun aRemovalTheServerRefusesSaysSo() {
        server.fail("updatePlaylist", 50, "Not allowed")
        val app = app()
        app.removeFromPlaylist("p1", listOf(0))
        waitFor { app.notice != null }
        assertTrue(app.notice!!.startsWith("Couldn't remove from the playlist"))
    }

    // Octo with Family on, a family playlist "f1" that the sidebar says holds
    // `held` songs and whose page lists `listed` of them, and a listener who
    // hears every song or only clean ones.
    private fun familyApp(
        held: Int,
        listed: Int,
        cleanOnly: Boolean = false,
        extensions: List<String> = emptyList(),
        songs: List<String>? = null,
    ): AppState {
        answerFamily(held, listed, cleanOnly, songs)
        val app = app(extensions = listOf("octoFamily:1") + extensions)
        waitFor { app.playlists.any { it.id == "f1" } }
        runBlocking { app.loadPlaylist("f1") }
        return app
    }

    private fun answerFamily(held: Int, listed: Int, cleanOnly: Boolean = false, songs: List<String>? = null) {
        server.answer(
            "getFamily",
            """"family":{"me":{"username":"winters","displayName":"Alex","role":"Listener","managed":false,
            "abilities":{"addToLibrary":"Request","requestQuality":"Flac","autoApprove":false,"weeklyRequestLimit":10,
            "streamCap":0,"awayCap":0,"away":true,"devicesAtOnce":0,"downloadFiles":true,"offlineCopies":true,"share":false,
            "importPlaylists":true,"cleanOnly":$cleanOnly,"familyPlaylistsEdit":true,"manageFamily":false,"approveRequests":false,
            "storageLimitGb":0,"instantFromFamily":true},
            "requestsThisWeek":0,"storageUsedBytes":0,"place":"Home","deviceId":null}}""",
            type = "octo",
        )
        server.answer(
            "getPlaylists",
            """"playlists":{"playlist":[{"id":"f1","name":"Road trip","owner":"Family","songCount":$held,"readonly":false}]}""",
        )
        val ids = songs ?: (1..listed).map { "s$it" }
        val entries = ids.joinToString(",") { songJson(it, "Song $it") }
        server.answer("getPlaylist", """"playlist":{"id":"f1","name":"Road trip","owner":"Family","entry":[$entries]}""")
        server.answer("updatePlaylist")
    }

    @Test
    fun aFamilyRemovalWaitsWhileOctoShowsFewerSongsThanItHolds() {
        val app = familyApp(held = 3, listed = 2)
        app.removeFromPlaylist("f1", listOf(1))
        waitFor { app.notice != null }
        assertTrue(callsTo("updatePlaylist").isEmpty())
        assertEquals(FAMILY_MISCOUNT, app.notice)
    }

    @Test
    fun aFamilyRemovalGoesWhenThePageIsTheServersList() {
        val app = familyApp(held = 3, listed = 3)
        app.removeFromPlaylist("f1", listOf(1))
        waitFor { callsTo("updatePlaylist").isNotEmpty() }
        val call = callsTo("updatePlaylist").single()
        assertEquals(listOf("1"), call.url.queryParameterValues("songIndexToRemove"))
        assertNull(app.notice)
    }

    @Test
    fun aFamilyRemovalWaitsWhenThePlaylistChangedSinceItWasShown() {
        val app = familyApp(held = 3, listed = 3)
        answerFamily(held = 4, listed = 4)
        app.removeFromPlaylist("f1", listOf(1))
        waitFor { app.notice != null }
        assertTrue(callsTo("updatePlaylist").isEmpty())
        assertEquals(FAMILY_CHANGED, app.notice)
    }

    @Test
    fun aCleanOnlyListenerTakesNothingOutOfAFamilyPlaylist() {
        val app = familyApp(held = 3, listed = 3, cleanOnly = true)
        app.removeFromPlaylist("f1", listOf(1))
        waitFor { app.notice != null }
        assertTrue(callsTo("updatePlaylist").isEmpty())
        assertEquals(FAMILY_MISCOUNT, app.notice)
    }

    private val byRule = listOf("octoFamilyPlaylists:1")

    @Test
    fun aFamilyRemovalGoesBySongOnAServerThatTakesThatWithoutAnyCountCheck() {
        val app = familyApp(held = 3, listed = 3, extensions = byRule, songs = listOf("s1", "s2", "s1"))
        val readsBefore = callsTo("getPlaylists").size
        app.removeFromPlaylist("f1", listOf(2))
        waitFor { callsTo("updatePlaylist").isNotEmpty() }
        val call = callsTo("updatePlaylist").single()
        assertEquals(listOf("s1@2"), call.url.queryParameterValues("octoSongToRemove"))
        assertTrue(call.url.queryParameterValues("songIndexToRemove").isEmpty())
        val before = server.calls.takeWhile { it !== call }
        assertEquals(readsBefore, before.count { it.url.pathSegments.last() == "getPlaylists" })
        assertNull(app.notice)
    }

    @Test
    fun aCleanOnlyListenerTakesSongsOutBySongToo() {
        val app = familyApp(held = 3, listed = 3, cleanOnly = true, extensions = byRule)
        app.removeFromPlaylist("f1", listOf(1))
        waitFor { callsTo("updatePlaylist").isNotEmpty() }
        val call = callsTo("updatePlaylist").single()
        assertEquals(listOf("s2@1"), call.url.queryParameterValues("octoSongToRemove"))
        assertNull(app.notice)
    }

    @Test
    fun entriesComeOutOfTheQueueByTheirKeys() {
        val app = app()
        app.play(listOf(one, two, Song("s3", "Three")))
        val keys = player.state.value.queue.drop(1).map { it.key }
        app.removeFromQueue(keys)
        assertEquals(listOf("s1"), queueIds())
    }

    // An artist whose albums are `albums` (id to whether the server found it
    // online), each album holding one song named after it.
    private fun artistWith(vararg albums: Pair<String, Boolean>) {
        val listed = albums.joinToString(",") { (id, outside) -> """{"id":"$id","name":"$id","year":2020,"isExternal":$outside}""" }
        server.answer("getArtist", """"artist":{"id":"ar1","name":"Artist","album":[$listed]}""")
        server.answerBy("getAlbum") { request ->
            val id = request.url.queryParameter("id").orEmpty()
            server.ok(""""album":{"id":"$id","name":"$id","song":[${songJson("song-$id", id, albumId = id)}]}""")
        }
    }

    // Play, Shuffle and the menus' artist songs: a library artist's own
    // albums only, never the outside albums their page shows beside them.
    @Test
    fun aLibraryArtistsSongsAreTheirLibraryAlbumsOnly() {
        artistWith("lib-a" to false, "lib-b" to false, "found" to true)
        val songs = runBlocking { app().artistSongs("ar1") }
        assertEquals(setOf("song-lib-a", "song-lib-b"), songs.map { it.id }.toSet())
    }

    // An artist found online has no library albums: all the server lists.
    @Test
    fun anOnlineArtistsSongsAreAllTheServerLists() {
        artistWith("found-a" to true, "found-b" to true)
        val songs = runBlocking { app().artistSongs("ar1") }
        assertEquals(setOf("song-found-a", "song-found-b"), songs.map { it.id }.toSet())
    }

    // With "Library songs only" on, an artist found online has none.
    @Test
    fun libraryOnlyGivesAnOnlineArtistNoSongs() {
        artistWith("found-a" to true)
        val app = app()
        app.settings.update { it.copy(libraryOnlyChoice = true) }
        val songs = runBlocking { app.artistSongs("ar1") }
        assertEquals(emptyList<Song>(), songs)
    }
}
