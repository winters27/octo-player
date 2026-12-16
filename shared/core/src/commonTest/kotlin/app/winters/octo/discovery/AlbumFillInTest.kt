package app.winters.octo.discovery

import app.winters.octo.i18n.OctoLocale
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.AlbumWithSongs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AlbumFillInTest {
    private data class Listing(val songs: List<String>, val pending: Boolean)

    private data class Track(val id: String, val disc: Int?, val track: Int?)

    private fun slotsOf(songs: List<Track>, listed: Int = songs.size): List<String> =
        albumSlots(songs, listed, Track::disc, Track::track).map {
            when (it) {
                is AlbumSlot.Held -> it.song.id
                is AlbumSlot.Waiting -> "?${it.disc}.${it.track}"
            }
        }

    @Test
    fun albumFillInPendingDecodesTrueFalseAndAbsent() {
        val json = Json { ignoreUnknownKeys = true }
        assertTrue(json.decodeFromString(AlbumWithSongs.serializer(), """{"id":"a","octoFillInPending":true}""").octoFillInPending)
        assertFalse(json.decodeFromString(AlbumWithSongs.serializer(), """{"id":"a","octoFillInPending":false}""").octoFillInPending)
        assertFalse(json.decodeFromString(AlbumWithSongs.serializer(), """{"id":"a"}""").octoFillInPending)
    }

    @Test
    fun waitsWidenToAboutFifteenSeconds() {
        assertEquals(listOf(1_500L, 2_000L, 3_000L, 4_000L, 5_000L), ALBUM_FILL_IN_WAITS_MS)
        assertEquals(15_500L, ALBUM_FILL_IN_WAITS_MS.sum())
    }

    @Test
    fun pollStopsImmediatelyWhenNotPending() = runTest {
        val askedAt = mutableListOf<Long>()
        val shown = mutableListOf<List<String>>()
        val phases = mutableListOf<AlbumFillInPhase>()
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                Listing(listOf("s1", "s2"), pending = false)
            },
            show = { shown += it.songs },
            phase = { phases += it },
        )
        assertEquals(listOf(0L), askedAt)
        assertEquals(listOf(listOf("s1", "s2")), shown)
        assertEquals(listOf(AlbumFillInPhase.Settled), phases)
        assertEquals(0L, currentTime)
    }

    @Test
    fun pollBacksOffAndGivesUpWhenAlwaysPending() = runTest {
        val askedAt = mutableListOf<Long>()
        val phases = mutableListOf<AlbumFillInPhase>()
        var shown = 0
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                Listing(listOf("s1"), pending = true)
            },
            show = { shown++ },
            phase = { phases += it },
        )
        assertEquals(listOf(0L, 1_500L, 3_500L, 6_500L, 10_500L, 15_500L), askedAt)
        assertEquals(6, shown)
        assertEquals(listOf(AlbumFillInPhase.Finding, AlbumFillInPhase.GaveUp), phases)
    }

    @Test
    fun pollStopsOnceFilledInSongsArriveAndSettles() = runTest {
        val answers = ArrayDeque(
            listOf(
                Listing(listOf("lib1"), pending = true),
                Listing(listOf("lib1"), pending = true),
                Listing(listOf("lib1", "find2", "find3"), pending = false),
                Listing(listOf("should-not-read"), pending = false),
            ),
        )
        val askedAt = mutableListOf<Long>()
        val phases = mutableListOf<AlbumFillInPhase>()
        var latest = emptyList<String>()
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                answers.removeFirst()
            },
            show = { latest = it.songs },
            phase = { phases += it },
        )
        assertEquals(listOf(0L, 1_500L, 3_500L), askedAt)
        assertEquals(listOf("lib1", "find2", "find3"), latest)
        assertEquals(listOf(AlbumFillInPhase.Finding, AlbumFillInPhase.Settled), phases)
    }

    @Test
    fun pollGivesUpOnAFailedAskWithoutWipingExistingSongs() = runTest {
        val answers = ArrayDeque<Listing?>(
            listOf(
                Listing(listOf("lib1"), pending = true),
                null,
                Listing(listOf("never-asked"), pending = false),
            ),
        )
        var asks = 0
        var latest = listOf("existing")
        val phases = mutableListOf<AlbumFillInPhase>()
        pollAlbumFillIn(
            pending = { it.pending },
            ask = {
                asks++
                answers.removeFirst()
            },
            show = { latest = it.songs },
            phase = { phases += it },
        )
        assertEquals(2, asks)
        assertEquals(listOf("lib1"), latest)
        assertEquals(listOf(AlbumFillInPhase.Finding, AlbumFillInPhase.GaveUp), phases)
    }

    @Test
    fun pollWhoseFirstAskFailsSaysNothing() = runTest {
        val phases = mutableListOf<AlbumFillInPhase>()
        pollAlbumFillIn<Listing>(
            pending = { it.pending },
            ask = { null },
            show = { error("must not show") },
            phase = { phases += it },
        )
        assertTrue(phases.isEmpty())
    }

    @Test
    fun pollPropagatesCancellationAndStopsAsking() = runTest {
        var asks = 0
        var latest = emptyList<String>()
        val job = launch {
            pollAlbumFillIn(
                pending = { it.pending },
                ask = {
                    asks++
                    Listing(listOf("lib1"), pending = true)
                },
                show = { latest = it.songs },
            )
        }
        advanceTimeBy(1_501L)
        assertEquals(2, asks)
        job.cancel()
        advanceUntilIdle()
        assertEquals(2, asks)
        assertEquals(listOf("lib1"), latest)
    }

    @Test
    fun followSkipsAskingWhenInitialAnswerIsNotPending() = runTest {
        val phases = mutableListOf<AlbumFillInPhase>()
        followAlbumFillIn(
            first = Listing(listOf("lib1", "find2"), pending = false),
            pending = { it.pending },
            ask = { error("must not ask") },
            show = { error("must not show") },
            phase = { phases += it },
        )
        assertEquals(0L, currentTime)
        assertEquals(listOf(AlbumFillInPhase.Settled), phases)
    }

    @Test
    fun followBacksOffOnTheScheduleAndStopsOnNull() = runTest {
        val askedAt = mutableListOf<Long>()
        followAlbumFillIn(
            first = Listing(listOf("lib1"), pending = true),
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                Listing(listOf("lib1"), pending = true)
            },
            show = {},
        )
        assertEquals(listOf(1_500L, 3_500L, 6_500L, 10_500L, 15_500L), askedAt)

        var kept = Listing(listOf("lib1"), pending = true)
        var nullAsks = 0
        val phases = mutableListOf<AlbumFillInPhase>()
        followAlbumFillIn(
            first = kept,
            pending = { it.pending },
            ask = {
                nullAsks++
                null
            },
            show = { kept = it },
            phase = { phases += it },
        )
        assertEquals(1, nullAsks)
        assertEquals(listOf("lib1"), kept.songs)
        assertEquals(listOf(AlbumFillInPhase.Finding, AlbumFillInPhase.GaveUp), phases)
    }

    @Test
    fun followTakesItsOwnSchedule() = runTest {
        val askedAt = mutableListOf<Long>()
        followAlbumFillIn(
            first = Listing(listOf("lib1"), pending = true),
            waitsMs = listOf(10L, 20L),
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                Listing(listOf("lib1"), pending = true)
            },
            show = {},
        )
        assertEquals(listOf(10L, 30L), askedAt)
    }

    @Test
    fun followStopsEarlyOnceFilledInSongsArrive() = runTest {
        val answers = ArrayDeque(
            listOf(
                Listing(listOf("lib1", "find2", "find3"), pending = false),
                Listing(listOf("never-asked"), pending = false),
            ),
        )
        val askedAt = mutableListOf<Long>()
        var latest = listOf("lib1")
        followAlbumFillIn(
            first = Listing(listOf("lib1"), pending = true),
            pending = { it.pending },
            ask = {
                askedAt += currentTime
                answers.removeFirst()
            },
            show = { latest = it.songs },
        )
        assertEquals(listOf(1_500L), askedAt)
        assertEquals(listOf("lib1", "find2", "find3"), latest)
        assertEquals(1, answers.size)
    }

    @Test
    fun followPropagatesCancellationFromAsk() = runTest {
        var caught: CancellationException? = null
        try {
            followAlbumFillIn(
                first = Listing(listOf("lib1"), pending = true),
                pending = { it.pending },
                ask = { throw CancellationException("left page") },
                show = { error("must not show") },
            )
        } catch (e: CancellationException) {
            caught = e
        }
        assertTrue(caught != null)
    }

    @Test
    fun theLineSaysFindingThenGaveUpAndNothingOnceSettled() {
        OctoStrings.setLocale(OctoLocale.En)
        assertEquals("Finding the rest of this album", albumFillInLine(AlbumFillInPhase.Finding))
        assertEquals("Couldn't find the rest right now", albumFillInLine(AlbumFillInPhase.GaveUp))
        assertNull(albumFillInLine(AlbumFillInPhase.Settled))
        assertEquals("Track 3, still being found", albumFillInSlotSpoken(3))
    }

    @Test
    fun theLineIsRussianInRussian() {
        try {
            OctoStrings.setLocale(OctoLocale.Ru)
            assertEquals("Ищем остальные треки альбома", albumFillInLine(AlbumFillInPhase.Finding))
            assertEquals("Пока не удалось найти остальные треки", albumFillInLine(AlbumFillInPhase.GaveUp))
            assertEquals("Трек 3, ещё ищем", albumFillInSlotSpoken(3))
        } finally {
            OctoStrings.setLocale(OctoLocale.En)
        }
    }

    @Test
    fun everyAlbumAsksForItsFillInEvenWithNoLibrarySongs() {
        assertTrue(asksAlbumFillIn(0))
        assertTrue(asksAlbumFillIn(0, most = 500))
        assertTrue(asksAlbumFillIn(12, most = 500))
        assertTrue(asksAlbumFillIn(500, most = 500))
        assertFalse(asksAlbumFillIn(501, most = 500))
    }

    @Test
    fun slotsHoldTheMissingTrackNumbersInPlace() {
        val songs = listOf(Track("a", 1, 1), Track("b", 1, 2), Track("e", 1, 5), Track("g", 1, 7))
        assertEquals(listOf("a", "b", "?1.3", "?1.4", "e", "?1.6", "g"), slotsOf(songs))
    }

    @Test
    fun slotsHoldLeadingTracksAndTheListingsTail() {
        val songs = listOf(Track("c", null, 3), Track("d", null, 4))
        assertEquals(listOf("?1.1", "?1.2", "c", "d", "?1.5", "?1.6"), slotsOf(songs, listed = 6))
    }

    @Test
    fun slotsStartEachDiscAtTrackOne() {
        val songs = listOf(Track("a", 1, 1), Track("c", 1, 3), Track("x", 2, 2))
        assertEquals(listOf("a", "?1.2", "c", "?2.1", "x"), slotsOf(songs))
    }

    @Test
    fun slotsLeaveWideJumpsAndUnnumberedAlbumsAlone() {
        assertEquals(listOf("a", "b"), slotsOf(listOf(Track("a", 1, 1), Track("b", 1, 101))))
        val unnumbered = listOf(Track("a", null, null), Track("b", null, null), Track("c", null, 4))
        assertEquals(listOf("a", "b", "c", "?1.4"), slotsOf(unnumbered, listed = 4))
    }

    @Test
    fun slotsNeverHoldMoreThanTheCap() {
        val songs = listOf(Track("a", 1, 1))
        val slots = slotsOf(songs, listed = 500)
        assertEquals(1 + ALBUM_FILL_IN_MOST_WAITING, slots.size)
    }

    @Test
    fun aCompleteAlbumHoldsNoPlaces() {
        val songs = listOf(Track("a", 1, 1), Track("b", 1, 2), Track("c", 1, 3))
        assertEquals(listOf("a", "b", "c"), slotsOf(songs, listed = 3))
        assertTrue(slotsOf(emptyList(), listed = 0).isEmpty())
    }

    @Test
    fun placesSitAfterTheSongBeforeThemAndBeforeADiscsFirstSong() {
        val songs = listOf(Track("b", 1, 2), Track("d", 1, 4), Track("y", 2, 3))
        val places = slotPlaces(albumSlots(songs, listed = 8, disc = Track::disc, track = Track::track), Track::disc)
        assertEquals(mapOf(0 to listOf(1), 2 to listOf(1, 2)), places.before)
        assertEquals(mapOf(0 to listOf(3), 2 to listOf(4)), places.after)
        assertFalse(places.isEmpty)
    }

    @Test
    fun aCompleteAlbumHasNoPlaces() {
        val songs = listOf(Track("a", 1, 1), Track("b", 1, 2))
        assertTrue(slotPlaces(albumSlots(songs, 2, Track::disc, Track::track), Track::disc).isEmpty)
    }

    @Test
    fun stillPlayingNeedsTheSongOnNowAndEveryShownSongQueued() {
        val shown = listOf("a", "b", "e")
        assertTrue(stillPlayingFromAlbum(shown, listOf("a", "b", "e", "auto1"), "b"))
        assertFalse(stillPlayingFromAlbum(shown, listOf("a", "b", "e"), "z"))
        assertFalse(stillPlayingFromAlbum(shown, listOf("a", "b"), "a"))
        assertFalse(stillPlayingFromAlbum(shown, listOf("a", "b", "e"), null))
        assertFalse(stillPlayingFromAlbum(emptyList(), listOf("a"), "a"))
    }

    @Test
    fun topUpInOrderGoesAfterTheAlbumSongBeforeEach() {
        val album = listOf("a", "b", "c", "d", "e", "f", "g", "h")
        val runs = albumQueueTopUp(album, { it }, queued = setOf("a", "b", "e", "g"), current = "a", upcoming = listOf("b", "e", "g", "auto1"), shuffled = false)
        assertEquals(
            listOf(QueueTopUp("b", listOf("c", "d")), QueueTopUp("e", listOf("f")), QueueTopUp("g", listOf("h"))),
            runs,
        )
    }

    @Test
    fun topUpInOrderLeavesOutThePartAlreadyHeard() {
        val album = listOf("new1", "a", "b", "c", "d", "e")
        val runs = albumQueueTopUp(album, { it }, queued = setOf("a", "b", "d"), current = "b", upcoming = listOf("d"), shuffled = false)
        assertEquals(listOf(QueueTopUp("b", listOf("c")), QueueTopUp("d", listOf("e"))), runs)
    }

    @Test
    fun topUpInOrderPlaysTheAlbumsOpeningSongsNextWhenNoneOfItWasHeard() {
        val album = listOf("t1", "t2", "t7", "t8", "t9", "t10")
        val runs = albumQueueTopUp(album, { it }, queued = setOf("t7", "t9"), current = "t7", upcoming = listOf("t9"), shuffled = false)
        assertEquals(listOf(QueueTopUp("t7", listOf("t1", "t2", "t8")), QueueTopUp("t9", listOf("t10"))), runs)
    }

    @Test
    fun topUpInOrderPlaysOpeningSongsNextWithNoOtherSongPlacedAfterTheOneOnNow() {
        val album = listOf("t1", "t2", "t7", "t9", "t10")
        val runs = albumQueueTopUp(album, { it }, queued = setOf("t7", "t9"), current = "t7", upcoming = listOf("t9"), shuffled = false)
        assertEquals(listOf(QueueTopUp("t7", listOf("t1", "t2")), QueueTopUp("t9", listOf("t10"))), runs)
    }

    @Test
    fun topUpInOrderAddsNothingWhenNothingIsNew() {
        val album = listOf("a", "b")
        assertTrue(albumQueueTopUp(album, { it }, setOf("a", "b"), "a", listOf("b"), shuffled = false).isEmpty())
    }

    @Test
    fun topUpShuffledPutsEachNewSongAfterAPickedSongStillToCome() {
        val album = listOf("a", "b", "c", "d")
        val picks = ArrayDeque(listOf(2, 0))
        val sizes = mutableListOf<Int>()
        val runs = albumQueueTopUp(
            album, { it },
            queued = setOf("a", "c"), current = "c", upcoming = listOf("x", "a"), shuffled = true,
            pick = { n ->
                sizes += n
                picks.removeFirst()
            },
        )
        assertEquals(listOf(QueueTopUp("a", listOf("b")), QueueTopUp("c", listOf("d"))), runs)
        assertEquals(listOf(3, 3), sizes)
    }
}
