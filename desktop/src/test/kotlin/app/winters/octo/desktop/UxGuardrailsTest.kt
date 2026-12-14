package app.winters.octo.desktop

import app.winters.octo.desktop.player.PlayQueue
import app.winters.octo.desktop.search.LibraryResults
import app.winters.octo.desktop.search.OmniItem
import app.winters.octo.desktop.search.OutsideResults
import app.winters.octo.desktop.search.SearchFound
import app.winters.octo.desktop.search.omniSections
import app.winters.octo.desktop.ui.DownloadsPillHeight
import app.winters.octo.desktop.ui.downloadsPillBottomDp
import app.winters.octo.desktop.ui.noticeBottomDp
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.Artist
import app.winters.octo.subsonic.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

// Automated UX & craft guardrails for Desktop (Check #23).
class UxGuardrailsTest {
    private val root = File("src/main/kotlin/app/winters/octo/desktop")

    @Test
    fun shellHoistsNoticeAboveFullPlayerAndPopupsAndThemesDragLabelOverArt() {
        val shell = File(root, "ui/Shell.kt").readText()
        val signedInStart = shell.indexOf("private fun SignedInFrame(")
        val signedInEnd = shell.indexOf("private fun OmniboxOver(")
        assertTrue("Expected SignedInFrame and OmniboxOver in Shell.kt", signedInStart > 0 && signedInEnd > signedInStart)
        val topShell = shell.substring(0, signedInStart)
        val signedInBody = shell.substring(signedInStart, signedInEnd)

        assertFalse("Notice must not be mounted inside SignedInFrame", signedInBody.contains("Notice("))
        val fullPlayerAt = topShell.indexOf("FullPlayer(")
        val popupLayerAt = topShell.indexOf("PopupLayer(")
        val noticeAt = topShell.indexOf("Notice(")
        assertTrue("FullPlayer must exist in top shell", fullPlayerAt > 0)
        assertTrue("PopupLayer must exist in top shell", popupLayerAt > fullPlayerAt)
        assertTrue("Notice must be mounted after PopupLayer at top level", noticeAt > popupLayerAt)
        assertTrue("DragLabel must receive OverArt(enabled = playerShows)", topShell.contains("OverArt(enabled = playerShows) { DragLabel(drag) }"))
    }

    @Test
    fun noticeBottomClearsStackedDownloadsPillOnNarrowWindows() {
        val stackedPillBottom = downloadsPillBottomDp(beside = false)
        val stackedPillTop = stackedPillBottom + DownloadsPillHeight
        val noticeWhenStacked = noticeBottomDp(
            beside = false,
            downloadsVisible = true,
            fullPlayer = false,
            signedIn = true,
        )
        assertTrue(
            "Notice bottom ($noticeWhenStacked) must clear stacked DownloadsPill top ($stackedPillTop)",
            noticeWhenStacked > stackedPillTop,
        )
    }

    @Test
    fun omniboxNeverEmitsEmptyOutsideSectionForArtistOrPartAlbumOnlyResults() {
        val artistOnly = SearchFound(
            library = LibraryResults(),
            outside = OutsideResults(artists = listOf(Artist("ar-1", "Outside Artist"))),
        )
        val artistSections = omniSections("outside", artistOnly, emptyList(), emptyList())
        assertTrue("No section should have empty items", artistSections.all { it.items.isNotEmpty() })
        val outsideArtistSection = artistSections.first { it.title == "Not in your library" }
        assertTrue(outsideArtistSection.items.any { it is OmniItem.ArtistHit && it.outside })

        val partAlbumOnly = SearchFound(
            library = LibraryResults(),
            outside = OutsideResults(partAlbums = listOf(Album("al-1", "Partial Album"))),
        )
        val partSections = omniSections("partial", partAlbumOnly, emptyList(), emptyList())
        assertTrue("No section should have empty items", partSections.all { it.items.isNotEmpty() })
        val outsidePartSection = partSections.first { it.title == "Not in your library" }
        assertTrue(outsidePartSection.items.any { it is OmniItem.AlbumHit && it.outside })
    }

    // Fetches' download asks take a grant only OutsideAdds.kt holds, so
    // every ask goes through the dispatcher; counted, never `contains`.
    @Test
    fun outsideDownloadsAreAskedOnlyThroughTheDispatcher() {
        val sources = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .associate { it.relativeTo(root).invariantSeparatorsPath to it.readText() }
        fun count(text: String, pattern: String) = Regex(pattern).findAll(text).count()
        fun filesWith(pattern: String) = sources.filterValues { count(it, pattern) > 0 }.keys
        assertEquals(setOf("OutsideAdds.kt"), filesWith("""\bDownloadGranted\b"""))
        assertEquals(setOf("OutsideAdds.kt"), filesWith("""(object|class)\s+\w+[^\n{]*:\s*OutsideDownloadOk\b"""))
        val dispatcher = sources.getValue("OutsideAdds.kt")
        assertEquals(3, count(dispatcher, """\.request(Album)?\([^\n]*DownloadGranted\)"""))
        assertEquals(1, sources.values.sumOf { count(it, """\bdownloadGrantForTests\(""") })
        assertEquals(1, sources.values.sumOf { count(it, """\boutsideActions\(""") })
        assertEquals(1, count(sources.getValue("AppState.kt"), """\boutsideActions\("""))
    }

    @Test
    fun playQueueCachesSnapshotsBetweenMutations() {
        val queue = PlayQueue()
        queue.replace(listOf(Song("a", "A"), Song("b", "B"), Song("c", "C")), start = 1, shuffle = false)
        val songs1 = queue.songs
        val upcoming1 = queue.upcoming
        val played1 = queue.played
        assertSame(songs1, queue.songs)
        assertSame(upcoming1, queue.upcoming)
        assertSame(played1, queue.played)

        queue.moveTo(2)
        assertEquals(listOf("a", "b"), queue.played.map { it.song.id })
        assertTrue(queue.upcoming.isEmpty())
    }

    // Red when the Genres page builds every cover in one frame again, or a
    // long list's covers each measure for a size the list already knows.
    @Test
    fun longListsOfCoversNeverHoldTheWindow() {
        val genres = File(root, "pages/GenrePages.kt").readText()
        assertTrue(genres.contains("withFrameNanos { }\n                filled += GENRES_A_FRAME") || genres.contains("withFrameNanos { }\r\n                filled += GENRES_A_FRAME"))
        assertTrue(genres.contains("side = PageSize.Mosaic"))
        for (list in listOf("ui/SongTable.kt", "ui/SidePanels.kt", "ui/Omnibox.kt")) {
            val covers = File(root, list).readLines().filter { Regex("""\bCover\([a-z.]*song""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
            assertTrue(list, covers.isNotEmpty())
            for (cover in covers) assertTrue("$list: $cover", cover.contains("side = "))
        }
    }

    @Test
    fun gridAndShelfListsPassExplicitCoverSides() {
        for (page in listOf("pages/LibraryPages.kt", "pages/ShelfPage.kt", "pages/HomePage.kt", "pages/SearchPage.kt")) {
            val text = File(root, page).readText()
            assertTrue("$page should pass explicit pictureSide", text.contains("pictureSide ="))
        }
    }

    @Test
    fun playQueueBatchRemovalsStayConsistent() {
        val queue = PlayQueue()
        val songs = (1..12).map { Song("s$it", "Song $it") }
        queue.replace(songs, start = 4, shuffle = false)
        val keys = queue.upcoming.take(3).map { it.key } + queue.played.take(2).map { it.key }
        assertTrue(!queue.remove(keys))
        assertEquals(listOf("s3", "s4"), queue.played.map { it.song.id })
        assertEquals("s5", queue.currentEntry?.song?.id)
        assertEquals(listOf("s9", "s10", "s11", "s12"), queue.upcoming.map { it.song.id })
        assertTrue(queue.removePlayed())
        assertTrue(queue.played.isEmpty())
        assertTrue(queue.clearUpcoming())
        assertTrue(queue.upcoming.isEmpty())
    }

    @Test
    fun playQueueBatchRemovalsHandleRemovingCurrentAndShuffle() {
        val linear = PlayQueue()
        val songs = (1..10).map { Song("s$it", "Song $it") }
        linear.replace(songs, start = 4, shuffle = false)
        val linearRemove = listOf(linear.played[1].key, linear.currentEntry!!.key, linear.upcoming[0].key)
        assertTrue(linear.remove(linearRemove))
        assertEquals(7, linear.size)
        assertEquals("s7", linear.currentEntry?.song?.id)
        assertEquals(listOf("s1", "s3", "s4"), linear.played.map { it.song.id })
        assertEquals(listOf("s8", "s9", "s10"), linear.upcoming.map { it.song.id })

        val shuffled = PlayQueue(kotlin.random.Random(42))
        shuffled.replace(songs, start = 2, shuffle = true)
        val currentKey = shuffled.currentEntry!!.key
        val batch = setOf(shuffled.songs[0].key, currentKey, shuffled.songs.last().key)
        val expectedRemaining = shuffled.songs.map { it.key }.filter { it !in batch }.toSet()
        assertTrue(shuffled.remove(batch))
        assertEquals(expectedRemaining.size, shuffled.size)
        assertEquals(expectedRemaining, shuffled.songs.map { it.key }.toSet())
        assertTrue(shuffled.current in 0 until shuffled.size)
        assertTrue(shuffled.shuffled)
        assertEquals((0 until shuffled.size).toSet(), shuffled.playOrder.toSet())
        assertEquals(expectedRemaining, (shuffled.played + listOfNotNull(shuffled.currentEntry) + shuffled.upcoming).map { it.key }.toSet())
    }
}
