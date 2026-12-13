package app.winters.octo.discovery

import app.winters.octo.subsonic.ArtistWithAlbums
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class ArtistAlbumsTest {
    private data class Card(val id: String, val name: String = id)

    private data class Answer(val albums: Int, val more: Boolean)

    private fun cards(vararg ids: String) = ids.map { Card(it) }

    private fun join(shown: Shelves<String, Card>, fresh: Shelves<String, Card>, seen: ShelvesSeen<String>, mayJoinAbove: Int = CARDS_JOINING_ABOVE) =
        joinShelves(shown, fresh, seen, { it.id }, { it.name }, mayJoinAbove)

    @Test
    fun theMarkIsReadAndMissingMeansTheListIsWhole() {
        val json = Json { ignoreUnknownKeys = true }
        assertTrue(json.decodeFromString(ArtistWithAlbums.serializer(), """{"id":"a","octoAlbumsPending":true}""").octoAlbumsPending)
        assertFalse(json.decodeFromString(ArtistWithAlbums.serializer(), """{"id":"a"}""").octoAlbumsPending)
    }

    @Test
    fun itAsksAgainUntilTheListIsWhole() = runTest {
        val answers = ArrayDeque(listOf(Answer(1, true), Answer(5, true), Answer(9, false), Answer(99, true)))
        val askedAt = mutableListOf<Long>()
        val shown = mutableListOf<Int>()
        followAlbums(Answer(1, true), { it.more }, ask = { askedAt += currentTime; answers.removeFirst() }, show = { shown += it.albums })
        assertEquals(listOf(1_500L, 4_500L, 9_000L), askedAt)
        assertEquals(listOf(1, 5, 9), shown)
    }

    @Test
    fun aServerThatDoesNotSendTheMarkIsNeverAskedAgain() = runTest {
        followAlbums(Answer(1, false), { it.more }, ask = { error("asked") }, show = { error("shown") })
        assertEquals(0L, currentTime)
    }

    @Test
    fun itAsksEightTimesAtMost() = runTest {
        val askedAt = mutableListOf<Long>()
        followAlbums(Answer(1, true), { it.more }, ask = { askedAt += currentTime; Answer(1, true) }, show = {})
        assertEquals(listOf(1_500L, 4_500L, 9_000L, 13_500L, 18_000L, 22_500L, 27_000L, 31_500L), askedAt)
    }

    @Test
    fun noAnswerEndsTheAskingAndKeepsTheFirstList() = runTest {
        var asks = 0
        followAlbums(Answer(1, true), { it.more }, ask = { asks++; null }, show = { error("shown") })
        assertEquals(1, asks)
    }

    @Test
    fun aPageOutOfSightAsksNothingUntilItIsBack() = runTest {
        val open = MutableStateFlow(true)
        var asks = 0
        val follow = launch { followAlbums(Answer(1, true), { it.more }, pageOpen = open, ask = { asks++; Answer(1, true) }, show = {}) }
        advanceTimeBy(1_501)
        assertEquals(1, asks)
        open.value = false
        advanceTimeBy(600_000)
        assertEquals(1, asks)
        open.value = true
        runCurrent()
        assertEquals(2, asks)
        follow.cancel()
        advanceUntilIdle()
        assertEquals(2, asks)
    }

    @Test
    fun anotherServerIsNeitherAskedNorShown() = runTest {
        var server: String? = "a"
        assertEquals("albums", askWhileOn("a", { server }) { "albums" })
        assertNull(askWhileOn("a", { server }) { server = "b"; "albums" })
        assertNull(askWhileOn<String>("a", { server }) { error("asked the other server") })
        server = null
        assertNull(askWhileOn<String>("a", { server }) { error("asked signed out") })
    }

    @Test
    fun aShelfOffTheScreenTakesTheWholeListInItsOrder() {
        val fresh = listOf("Albums" to cards("new", "a", "mid", "b"), "Live" to cards("l"))
        assertEquals(fresh, join(listOf("Albums" to cards("a", "b")), fresh, ShelvesSeen(before = true, emptyMap(), after = false)))
        assertEquals(fresh, join(listOf("Albums" to cards("a", "b")), fresh, ShelvesSeen(before = false, emptyMap(), after = true)))
    }

    @Test
    fun cardsOnScreenStayWhereTheyAreAndTheRestFollowInOrder() {
        val shown = listOf("Albums" to cards("a", "b", "c", "d"))
        val fresh = listOf("Albums" to cards("new", "a", "b", "mid", "c", "d", "old"))
        val joined = join(shown, fresh, ShelvesSeen(before = true, mapOf("Albums" to 0..1), after = false))
        assertEquals(cards("a", "b", "new", "mid", "c", "d", "old"), joined.single().second)
        assertEquals(fresh, join(joined, fresh, ShelvesSeen(before = true, mapOf("Albums" to ShelfTitle), after = false)))
    }

    @Test
    fun scrollingOnPutsTheNewCardsWhereTheyBelong() {
        val fresh = listOf("Albums" to cards("new", "a", "b", "mid", "c", "d", "old"))
        val joined = listOf("Albums" to cards("a", "b", "new", "mid", "c", "d", "old"))
        val further = join(joined, fresh, ShelvesSeen(before = false, mapOf("Albums" to 4..5), after = true))
        assertEquals(fresh, further)
        val middle = join(listOf("Albums" to cards("a", "b", "c", "d")), fresh, ShelvesSeen(before = false, mapOf("Albums" to 2..3), after = false))
        assertEquals(cards("new", "a", "c", "d", "b", "mid", "old"), middle.single().second)
        assertEquals(fresh, join(middle, fresh, ShelvesSeen(before = true, mapOf("Albums" to 0..1), after = false)))
    }

    @Test
    fun aShelfWithSomethingOnScreenUnderItWaits() {
        val shown = listOf("Albums" to cards("a"), "Live" to cards("l"))
        val fresh = listOf("Albums" to cards("a", "b"), "Singles" to cards("s"), "Live" to cards("l", "m"))
        val between = join(shown, fresh, ShelvesSeen(before = false, mapOf("Albums" to 0..0, "Live" to 0..0), after = false))
        assertEquals(listOf("Albums" to cards("a"), "Live" to cards("l", "m")), between)
        assertEquals(fresh, join(between, fresh, ShelvesSeen(before = false, mapOf("Live" to 0..1), after = false)))
        assertEquals(fresh, join(shown, fresh, ShelvesSeen(before = true, mapOf("Albums" to 0..0, "Live" to 0..0), after = true, scrolls = false)))
    }

    @Test
    fun moreThanTheListCanKeepItsPlaceThroughWaitsAbove() {
        val shown = listOf("Albums" to cards("a"))
        val fresh = listOf("Albums" to cards("a") + (1..101).map { Card("x$it") })
        val past = ShelvesSeen<String>(before = false, emptyMap(), after = true)
        assertEquals(shown, join(shown, fresh, past))
        assertEquals(fresh, join(shown, fresh, past, mayJoinAbove = 101))
    }

    @Test
    fun anotherEditionTakesThePlaceOfTheOneItReplaced() {
        val shown = listOf("Albums" to listOf(Card("1", "At Folsom Prison"), Card("2", "San Quentin"), Card("3", "Gone")))
        val fresh = listOf("Albums" to listOf(Card("9", "New"), Card("8", "At Folsom prison"), Card("2", "San Quentin")))
        val seen = join(shown, fresh, ShelvesSeen(before = true, mapOf("Albums" to 0..2), after = false))
        assertEquals(listOf("8", "2", "3", "9"), seen.single().second.map { it.id })
        assertEquals(fresh, join(seen, fresh, ShelvesSeen(before = true, emptyMap(), after = false)))
    }

    private fun lines(shelves: Shelves<String, Card>): List<Pair<String, Card?>> =
        shelves.flatMap { (shelf, all) -> listOf(shelf to null) + all.map { shelf to it } }

    @Test
    fun nothingOnScreenEverMovesAndNothingIsLostOrDoubled() {
        val random = Random(214)
        repeat(20_000) {
            val fresh = listOf("Albums", "Singles", "Compilations", "Live").filter { random.nextInt(4) > 0 }
                .map { shelf -> shelf to (0..random.nextInt(12)).map { Card("$shelf$it") } }
            val shown = fresh.mapNotNull { (shelf, all) -> all.filter { random.nextBoolean() }.ifEmpty { null }?.let { shelf to it } }
            val page = listOf("before" to null) + lines(shown) + listOf("after" to null)
            val from = random.nextInt(page.size)
            val onScreen = page.subList(from, random.nextInt(from, page.size) + 1)
            val cards = onScreen.filter { it.first != "before" && it.first != "after" }.groupBy({ it.first }, { it.second })
                .mapValues { (shelf, cards) ->
                    val all = shown.first { it.first == shelf }.second
                    cards.filterNotNull().ifEmpty { null }?.let { all.indexOf(it.first())..all.indexOf(it.last()) } ?: ShelfTitle
                }
            val seen = ShelvesSeen(before = onScreen.first().first == "before", cards, after = onScreen.last().first == "after")

            val joined = join(shown, fresh, seen)

            val now = listOf("before" to null) + lines(joined) + listOf("after" to null)
            val start = now.indexOf(onScreen.first())
            assertEquals(onScreen, now.subList(start, start + onScreen.size))
            joined.forEach { (_, all) -> assertEquals(all.size, all.distinct().size) }
            cards.filterValues { !it.isEmpty() }.forEach { (shelf, at) ->
                assertEquals(shown.first { it.first == shelf }.second.slice(at), joined.first { it.first == shelf }.second.slice(at))
            }
            if (!seen.after && cards.isNotEmpty()) {
                val last = cards.keys.last()
                assertEquals(fresh.first { it.first == last }.second.toSet(), joined.first { it.first == last }.second.toSet())
            }
            assertEquals(fresh, join(joined, fresh, ShelvesSeen(before = true, emptyMap(), after = false)))
        }
    }
}
