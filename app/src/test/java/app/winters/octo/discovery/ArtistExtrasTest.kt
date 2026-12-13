package app.winters.octo.discovery

import app.winters.octo.catalog.ReleaseGroup
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ArtistExtrasTest {
    @Test
    fun theServersIdComesFromItsOwnArtistRows() {
        val source = "server:music.example"
        assertEquals("ar1", serverArtistIdOf("server:music.example:ar1", source))
        // The library named this artist itself; the server gave no id.
        assertNull(serverArtistIdOf("server:music.example:artist:kavinsky", source))
        assertNull(serverArtistIdOf("device:artist:kavinsky", source))
        assertNull(serverArtistIdOf("server:other.example:ar1", source))
        assertNull(serverArtistIdOf("server:music.example:", source))
    }

    @Test
    fun topSongsByNameKeepOnlyTheArtistsOwn() {
        val songs = listOf(
            Song(id = "1", title = "Nightcall", artist = "Kavinsky"),
            Song(id = "2", title = "Odd Look", artist = "Kavinsky feat. The Weeknd"),
            Song(id = "3", title = "Something", artist = "Kavinsky Tribute Band"),
            Song(id = "4", title = "Nothing", artist = null),
        )
        assertEquals(listOf("1", "2"), ownSongs(songs, "Kavinsky").map { it.id })
    }

    // An artist's page answers and its top songs are kept through the store
    // that keeps only the last few hundred artists, and a forget goes
    // through it too, so an answer on its way never undoes one.
    @Test
    fun bothPageSourcesKeepTheirAnswersBounded() {
        val main = System.getProperty("octo.mainSources")!!
        val extras = File(main, "app/winters/octo/discovery/ArtistExtras.kt").readText()
        val top = File(main, "app/winters/octo/discovery/AlbumHighlight.kt").readText()
        assertTrue(extras.contains("private val cache = PageAnswers<ArtistExtras>(PAGE_ANSWERS_KEPT, kept)"))
        assertTrue(extras.contains("        cache.forget { it.endsWith(\"|\$artistId\") }"))
        assertFalse(extras.contains("ConcurrentHashMap<String, ArtistExtras>"))
        // The releases outside the library go through a store of their own,
        // bounded the same way, forgotten with the rest, and a failed id
        // lookup keeps nothing.
        assertTrue(
            extras.contains(
                "private val outsideCache = PageAnswers<OutsideReleases>(PAGE_ANSWERS_KEPT, outsideKept)",
            ),
        )
        assertTrue(extras.contains("outsideCache.forget { it.endsWith(\"|\$artistId\") }"))
        assertTrue(extras.contains("?: return@answer null"))
        assertFalse(extras.contains("ConcurrentHashMap<String, List<Pair<ReleaseGroup"))
        assertTrue(top.contains("private val cache = PageAnswers<List<RankedSong>>(PAGE_ANSWERS_KEPT, kept)"))
        assertFalse(top.contains("ConcurrentHashMap<String, List<RankedSong>>"))
    }

    // The plus on artwork says it can be added, so an artist's picture never
    // has one (TalkBack still hears it is not in the library), nor does an
    // online artist's tile in the car.
    @Test
    fun anArtistsPictureHasNoPlus() {
        val main = System.getProperty("octo.mainSources")!!
        val items = File(main, "app/winters/octo/ui/common/Items.kt").readText()
        assertEquals(2, Regex("""shape = CircleShape, outside = outside\)""").findAll(items).count())
        // Only an online album's card carries the add button; no artist does.
        assertEquals(1, Regex("""AlbumAddButton\(album\)""").findAll(items).count())
        val artwork = File(main, "app/winters/octo/ui/common/Artwork.kt").readText()
        assertFalse(artwork.contains("NotInLibraryMark"))
        val car = File(main, "app/winters/octo/playback/CarItems.kt").readText()
        // The car's online artist: its own glyph for no picture, and no mark.
        val artist = car.substringAfter("fun onlineArtist(").substringBefore("\n    fun ")
        assertTrue(artist.contains(".setArtworkUri(coverOr(artist.artwork, CarGlyph.Artist))"))
        assertFalse(artist.contains("outside"))
        assertFalse(artist.contains("round = true"))
        // Search marks where its finds begin with a divider, not a plus.
        val search = File(main, "app/winters/octo/ui/search/SearchScreen.kt").readText()
        assertFalse(search.contains("OctoIcons.NotInLibrary"))
        assertTrue(search.contains("if (look == OutsideLook.Found) {"))
    }

    // The artist page's ViewModel takes its extras through extrasAsTheyCome,
    // so the kept shelves are on its first frame and the outside answer is
    // asked beside the other extras.
    @Test
    fun theArtistPageTakesItsExtrasAsTheyCome() {
        val main = System.getProperty("octo.mainSources")!!
        val screen = File(main, "app/winters/octo/ui/artist/ArtistScreen.kt").readText().replace("\r\n", "\n")
        assertTrue(screen.contains(".let { artists -> extrasAsTheyCome(artists, ::quickExtras, ::outsideReleases, extrasSource::keptOutside, ::moreReleases) }"))
        assertFalse(screen.contains(".transformLatest"))
    }

    @Test
    fun outsideReleasesAreTheOnesTheServerMarksOnShelvesByKind() {
        val albums = listOf(
            Album(id = "lib", name = "Owned", isExternal = false, releaseTypes = listOf("album")),
            Album(id = "x1", name = "Brat", isExternal = true, releaseTypes = listOf("album"), songCount = 15, ownedCount = 2),
            Album(id = "x2", name = "Boys", isExternal = true, releaseTypes = listOf("single")),
            Album(id = "x3", name = "Vroom Vroom", isExternal = true, releaseTypes = listOf("ep")),
        )
        val shelves = outsideAlbumShelves(albums, "server:music.example")
        assertEquals(listOf(ReleaseGroup.Albums, ReleaseGroup.SinglesAndEps), shelves.map { it.first })
        assertEquals(listOf("x1"), shelves[0].second.map { it.id })
        assertEquals(2, shelves[0].second.single().ownedCount)
        assertEquals(listOf("x2", "x3"), shelves[1].second.map { it.id })
    }

    @Test
    fun aServerThatMarksNothingOutsideHasNoOutsideShelves() {
        val albums = listOf(Album(id = "a", name = "One"), Album(id = "b", name = "Two"))
        assertEquals(emptyList<Any>(), outsideAlbumShelves(albums, "server:music.example"))
    }

    @Test
    fun libraryOnlyLeavesOutTheOutsideReleases() {
        val extras = ArtistExtras(outside = listOf(ReleaseGroup.Albums to listOf(OnlineAlbum("x1", "Brat", "Charli xcx", null, 2024, 15, null))))
        assertEquals(emptyList<Any>(), extras.inLibraryOnly().outside)
    }

    @Test
    fun outsideShelvesAreNewestFirst() {
        val albums = listOf(
            Album(id = "old", name = "Old", isExternal = true, releaseTypes = listOf("album"), year = 2019),
            Album(id = "none", name = "None", isExternal = true, releaseTypes = listOf("album")),
            Album(id = "new", name = "New", isExternal = true, releaseTypes = listOf("album"), year = 2024),
        )
        val shelves = outsideAlbumShelves(albums, "server:music.example")
        assertEquals(listOf("new", "old", "none"), shelves.single().second.map { it.id })
    }

    private val shelvesS = listOf(ReleaseGroup.Albums to listOf(OnlineAlbum("x1", "Brat", "Charli xcx", null, 2024, 15, null)))
    private val shelvesS2 = listOf(ReleaseGroup.Albums to listOf(OnlineAlbum("x2", "Boys", "Charli xcx", null, 2017, 1, null)))
    private val quick: suspend (String) -> ArtistExtras? = { ArtistExtras(about = "a") }

    @Test
    fun theFirstValueAlreadyHasTheKeptShelves() = runTest {
        val first = extrasAsTheyCome(flowOf("x"), quick, { shelvesS }, { ArtistExtrasSource.Kept("s1", shelvesS) }).first()
        assertEquals(shelvesS, first!!.outside)
    }

    // Two opens of one artist: the second answer is `second`, and what is
    // kept for the second open is `keptLater`. The values shown, as they come.
    private fun TestScope.twoOpens(
        second: CompletableDeferred<List<Pair<ReleaseGroup, List<OnlineAlbum>>>?>,
        keptLater: ArtistExtrasSource.Kept?,
    ): Pair<MutableList<ArtistExtras?>, suspend () -> Unit> {
        val artists = MutableSharedFlow<String>()
        var asks = 0
        var keptNow: ArtistExtrasSource.Kept? = ArtistExtrasSource.Kept("s1", null)
        val seen = mutableListOf<ArtistExtras?>()
        backgroundScope.launch {
            extrasAsTheyCome(artists, quick, { asks++; if (asks == 1) shelvesS else second.await() }, { keptNow }).toList(seen)
        }
        runCurrent()
        val open: suspend () -> Unit = {
            artists.emit("x")
            runCurrent()
        }
        return seen to suspend {
            open()
            assertEquals(shelvesS, seen.last()!!.outside)
            keptNow = keptLater
            open()
        }
    }

    @Test
    fun aPullKeepsTheShelvesUntilTheNewAnswer() = runTest {
        val second = CompletableDeferred<List<Pair<ReleaseGroup, List<OnlineAlbum>>>?>()
        val (seen, run) = twoOpens(second, ArtistExtrasSource.Kept("s1", null))
        run()
        assertEquals(shelvesS, seen.last()!!.outside)
        second.complete(shelvesS2)
        runCurrent()
        assertEquals(shelvesS2, seen.last()!!.outside)
    }

    @Test
    fun aFailedAnswerKeepsWhatWasShown() = runTest {
        val second = CompletableDeferred<List<Pair<ReleaseGroup, List<OnlineAlbum>>>?>()
        val (seen, run) = twoOpens(second, ArtistExtrasSource.Kept("s1", null))
        run()
        second.complete(null)
        runCurrent()
        assertEquals(shelvesS, seen.last()!!.outside)
    }

    @Test
    fun anotherServerNeverShowsTheOldShelves() = runTest {
        val (seen, run) = twoOpens(CompletableDeferred(), ArtistExtrasSource.Kept("s2", null))
        run()
        assertEquals(emptyList<Any>(), seen.last()!!.outside)
    }

    @Test
    fun signedOutShowsNoOldShelves() = runTest {
        val (seen, run) = twoOpens(CompletableDeferred(), null)
        run()
        assertEquals(emptyList<Any>(), seen.last()!!.outside)
    }

    @Test
    fun aLongerListFollowsTheFirstAndSaysItGrew() = runTest {
        val seen = mutableListOf<ArtistExtras?>()
        backgroundScope.launch {
            extrasAsTheyCome(flowOf("x"), quick, { shelvesS }, { ArtistExtrasSource.Kept("s1", null) }, { flowOf(shelvesS + shelvesS2) }).toList(seen)
        }
        runCurrent()
        assertEquals(listOf(emptyList<Any>(), shelvesS, shelvesS + shelvesS2), seen.map { it!!.outside })
        assertEquals(listOf(false, false, true), seen.map { it!!.outsideGrown })
        assertEquals("a", seen.last()!!.about)
    }

    @Test
    fun noAnswerIsFollowedByNoAsking() = runTest {
        val seen = mutableListOf<ArtistExtras?>()
        backgroundScope.launch {
            extrasAsTheyCome(flowOf("x"), quick, { null }, { ArtistExtrasSource.Kept("s1", shelvesS) }, { flowOf(shelvesS2) }).toList(seen)
        }
        runCurrent()
        assertEquals(listOf<Any>(shelvesS), seen.map { it!!.outside })
    }

    @Test
    fun theShelvesKeptFromAListStillComingGrowInPlace() = runTest {
        val seen = mutableListOf<ArtistExtras?>()
        backgroundScope.launch {
            extrasAsTheyCome(flowOf("x"), quick, { shelvesS + shelvesS2 }, { ArtistExtrasSource.Kept("s1", shelvesS) }).toList(seen)
        }
        runCurrent()
        assertEquals(listOf(false, true), seen.map { it!!.outsideGrown })
    }

    @Test
    fun bothAnswersAreAskedAtOnce() = runTest {
        val extrasDone = CompletableDeferred<Unit>()
        var outsideStarted = false
        backgroundScope.launch {
            extrasAsTheyCome(
                flowOf("x"),
                { extrasDone.await(); ArtistExtras() },
                { outsideStarted = true; shelvesS },
                { null },
            ).toList(mutableListOf())
        }
        runCurrent()
        assertTrue("the releases are asked for while the other extras still wait", outsideStarted)
        extrasDone.complete(Unit)
    }
}
