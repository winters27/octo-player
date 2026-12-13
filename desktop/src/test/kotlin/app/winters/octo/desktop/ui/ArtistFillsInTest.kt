package app.winters.octo.desktop.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import app.winters.octo.desktop.FakeServer
import app.winters.octo.desktop.a11y.A11yScene
import app.winters.octo.desktop.a11y.name
import app.winters.octo.desktop.nav.Page
import app.winters.octo.desktop.pages.LocalAlbumFollowing
import app.winters.octo.discovery.AlbumFollowing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.sign

// An open artist page, in the whole window, while its server is still finding their albums.
@OptIn(ExperimentalComposeUiApi::class)
class ArtistFillsInTest {
    @get:Rule val folder = TemporaryFolder()

    private enum class Stage { First, Whole, Failing }

    @Volatile private var stage = Stage.First
    private val asked = AtomicInteger()
    private val windowShown = mutableStateOf(true)

    private fun album(id: String, year: Int, type: String = "Album") =
        """{"id":"$id","name":"$id","artist":"Hans Zimmer","artistId":"hz","year":$year,"songCount":10,"isExternal":true,"releaseTypes":["$type"]}"""

    private val first = (1..40).map { album("Score $it", 2020 - it) } + (1..3).map { album("Single $it", 2000 - it, "Single") }
    private val found = listOf(album("Inception", 2021), album("Dune", 2005), album("Live in Prague", 2017, "Live"), album("Late single", 1990, "Single"))

    private fun serve(server: FakeServer, marks: Boolean) {
        server.answer("getTopSongs", """"topSongs":{"song":[]}""")
        server.answer("getArtistInfo2", """"artistInfo2":{}""")
        server.answerBy("getArtist") {
            asked.incrementAndGet()
            val albums = if (stage == Stage.Whole) first + found else first
            val mark = if (marks && stage != Stage.Whole) ""","octoAlbumsPending":true""" else ""
            if (stage == Stage.Failing) server.failed(0, "busy")
            else server.ok(""""artist":{"id":"hz","name":"Hans Zimmer","albumCount":${albums.size},"album":[${albums.joinToString(",")}]$mark}""", type = "octo")
        }
    }

    private fun window(marks: Boolean = true, gapMs: Long = 40, test: A11yScene.() -> Unit) =
        A11yScene(
            folder.newFolder(),
            reduceMotion = true,
            serve = { serve(it, marks) },
            look = { it.copy(libraryOnlyChoice = false) },
            wrap = { page ->
                CompositionLocalProvider(
                    LocalAlbumFollowing provides AlbumFollowing(tries = 1_000, gapMs = gapMs, longestGaps = 1),
                    LocalWindowShown provides windowShown.value,
                ) { page() }
            },
        ).use { scene ->
            scene.onUi { scene.app.navigator.go(Page.Artist("hz", "Hans Zimmer")) }
            scene.until { "Score 1" in scene.names() }
            scene.test()
        }

    private fun A11yScene.until(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 10_000
        while (!what()) {
            check(System.currentTimeMillis() < end) { "waited too long; on screen: ${names().filter(String::isNotBlank)}" }
            render(2)
        }
        render(4)
    }

    private fun A11yScene.names(): List<String> = nodes().map { it.name() }

    private fun A11yScene.places(): Map<String, Offset> =
        nodes().filter { it.boundsInWindow.height > 0 }.associate { it.name() to it.positionInWindow }

    private fun A11yScene.scores(): Map<String, Offset> = places().filterKeys { it.startsWith("Score") }

    private fun A11yScene.scroll(lines: Int) {
        val spot = Offset(width * 0.5f, height * 0.5f)
        onUi {
            scene.sendPointerEvent(PointerEventType.Move, spot)
            repeat(abs(lines)) { scene.sendPointerEvent(PointerEventType.Scroll, spot, scrollDelta = Offset(0f, lines.sign.toFloat())) }
        }
        settle(400).close()
    }

    @Test
    fun theWholeListJoinsWithoutMovingTheCardsOnScreen() = window {
        shot("artist-fills-in-1-first")
        val cards = scores()
        assertTrue(cards.size > 3)
        assertTrue("43 albums" in names())
        val links = places().filterKeys { it in setOf("Singles and EPs", "All songs") }
        assertEquals(2, links.size)
        stage = Stage.Whole
        until { "47 albums" in names() }
        assertEquals(cards, scores().filterKeys { it in cards })
        assertEquals(links, places().filterKeys { it in links })
        assertTrue("Live" in names())
        shot("artist-fills-in-2-joined")
        val asks = asked.get()
        render(30)
        assertEquals("a whole list is not asked for again", asks, asked.get())

        repeat(60) { if ("Live in Prague" !in names()) scroll(6) }
        assertTrue("Live" in names())
        shot("artist-fills-in-3-further-down")
        repeat(12) { scroll(-20) }
        until { "Inception" in names() }
        val at = places()
        assertTrue("seen again, the newest album leads", at.getValue("Inception").x < at.getValue("Score 1").x)
        shot("artist-fills-in-4-in-order")
    }

    @Test
    fun aPersonFurtherDownKeepsTheirPlace() = window {
        repeat(20) { if ("Score 1" in scores()) scroll(3) }
        val cards = scores()
        assertTrue(cards.size > 3)
        assertFalse("Hans Zimmer's first row is still there", "Score 1" in cards)
        stage = Stage.Whole
        val asks = asked.get()
        until { asked.get() > asks }
        render(20)
        assertEquals(cards, scores().filterKeys { it in cards })
    }

    @Test
    fun aServerThatDoesNotSendTheMarkIsAskedOnce() = window(marks = false) {
        render(40)
        assertEquals(1, asked.get())
    }

    @Test
    fun aFailureKeepsTheFirstListAndEndsTheAsking() = window {
        val cards = scores()
        stage = Stage.Failing
        val asks = asked.get()
        until { asked.get() > asks }
        render(10)
        val ended = asked.get()
        render(40)
        assertEquals(ended, asked.get())
        assertEquals(cards, scores())
        assertTrue("43 albums" in names())
    }

    @Test
    fun aHiddenWindowAndALeftPageAskNothing() = window(gapMs = 250) {
        onUi { windowShown.value = false }
        render(4)
        val hidden = asked.get()
        render(60)
        assertEquals(hidden, asked.get())
        onUi { windowShown.value = true }
        until { asked.get() > hidden }
        onUi { app.navigator.go(Page.Search) }
        render(4)
        val left = asked.get()
        render(60)
        assertEquals(left, asked.get())
    }
}
