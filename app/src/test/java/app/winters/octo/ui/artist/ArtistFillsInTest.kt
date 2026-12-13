package app.winters.octo.ui.artist

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.winters.octo.catalog.ReleaseGroup
import app.winters.octo.discovery.OnlineAlbum
import app.winters.octo.testing.PageLocals
import app.winters.octo.testing.RobolectricComposeRule
import app.winters.octo.ui.online.rememberOnlineAlbums
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// The artist pages' own grid while a longer list joins: what is on the screen keeps its place.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp")
class ArtistFillsInTest {
    @get:Rule
    val ui = RobolectricComposeRule()

    private val grid = LazyGridState()
    private var outside by mutableStateOf(emptyList<Pair<ReleaseGroup, List<OnlineAlbum>>>())
    private var grown by mutableStateOf(false)

    private fun album(id: String) = OnlineAlbum(id, id, "Hans Zimmer", "hz", 2010, 10, null)

    private fun albums(prefix: String, count: Int) = (1..count).map { album("$prefix$it") }

    private fun onScreen(): Map<Any, IntOffset> = grid.layoutInfo.visibleItemsInfo.associate { it.key to it.offset }

    private fun scrollTo(index: Int, offset: Int = 0) {
        ui.compose.runOnIdle { runBlocking { grid.scrollToItem(index, offset) } }
        ui.compose.waitForIdle()
    }

    private fun openLibraryArtist(first: List<Pair<ReleaseGroup, List<OnlineAlbum>>>) {
        outside = first
        ui.compose.setContent {
            PageLocals {
                val shown = rememberOutsideShelves(outside, grown, grid)
                ArtistGrid(grid) {
                    item(key = "header", span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(500.dp)) }
                    shown.forEach { (shelf, albums) ->
                        item(key = outsideTitleKey(shelf), span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(50.dp)) }
                        items(albums, key = ::outsideCardKey) { Box(Modifier.fillMaxWidth().height(220.dp)) }
                    }
                    item(key = ABOUT_KEY, span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(600.dp)) }
                }
            }
        }
        ui.compose.waitForIdle()
    }

    private fun grow(to: List<Pair<ReleaseGroup, List<OnlineAlbum>>>) {
        ui.compose.runOnIdle {
            outside = to
            grown = true
        }
        ui.compose.waitForIdle()
    }

    private val first = listOf(ReleaseGroup.Albums to albums("a", 20), ReleaseGroup.Live to albums("l", 3))
    private val whole = listOf(
        ReleaseGroup.Albums to listOf(album("new")) + albums("a", 10) + listOf(album("mid")) + albums("a", 20).drop(10),
        ReleaseGroup.SinglesAndEps to albums("s", 5),
        ReleaseGroup.Live to albums("l", 4),
    )

    private val wholeInOrder = listOf("header") + whole.flatMap { (shelf, all) -> listOf(outsideTitleKey(shelf)) + all.map(::outsideCardKey) } + ABOUT_KEY

    private fun keysDownThePage(): List<String> {
        val all = mutableListOf<String>()
        scrollTo(0)
        while (true) {
            onScreen().keys.map(Any::toString).filterNot(all::contains).forEach(all::add)
            if (!grid.canScrollForward) return all
            scrollTo(grid.firstVisibleItemIndex + 2)
        }
    }

    @Test
    fun cardsOnScreenStayAndTheOrderIsRightOnceTheyWereScrolledAway() {
        openLibraryArtist(first)
        val before = onScreen()
        assertTrue("outside:a2" in before)
        grow(whole)
        assertEquals(before, onScreen())
        scrollTo(grid.layoutInfo.totalItemsCount - 1)
        assertEquals(wholeInOrder, keysDownThePage())
    }

    @Test
    fun aPersonInTheMiddleOfAShelfKeepsTheirPlace() {
        openLibraryArtist(first)
        scrollTo(8, 37)
        val before = onScreen()
        assertTrue("outside:a7" in before)
        grow(whole)
        assertEquals(before, onScreen())
    }

    @Test
    fun aPersonPastTheShelvesKeepsTheirPlace() {
        openLibraryArtist(first)
        scrollTo(grid.layoutInfo.totalItemsCount - 1)
        val before = onScreen()
        grow(whole)
        assertEquals(before, onScreen())
    }

    @Test
    fun aListChangedForAnotherReasonShowsAtOnce() {
        openLibraryArtist(first)
        ui.compose.runOnIdle { outside = emptyList() }
        ui.compose.waitForIdle()
        assertEquals(setOf<Any>("header", ABOUT_KEY), onScreen().keys)
    }

    @Test
    fun anOnlineArtistsCardsStayAndEveryAlbumIsThere() {
        var found by mutableStateOf(albums("a", 30))
        var count = 0
        ui.compose.setContent {
            PageLocals {
                val shown = rememberOnlineAlbums(found, grid)
                count = shown.size
                ArtistGrid(grid) {
                    item(key = "header", span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.fillMaxWidth().height(250.dp)) }
                    items(shown, key = { it.id }) { Box(Modifier.fillMaxWidth().height(220.dp)) }
                }
            }
        }
        ui.compose.waitForIdle()
        scrollTo(11, 20)
        val before = onScreen()
        ui.compose.runOnIdle { found = listOf(album("new")) + albums("a", 30) + albums("b", 60) }
        ui.compose.waitForIdle()
        assertEquals(before, onScreen())
        assertEquals(91, count)
    }
}
