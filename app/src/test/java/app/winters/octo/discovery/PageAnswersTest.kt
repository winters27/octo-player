package app.winters.octo.discovery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

// The answers an artist's page and an album's top songs keep: the last few
// hundred artists, a forget dropping only its own, and an answer on its way
// across a forget handed back but not kept.
class PageAnswersTest {
    @Test
    fun anAnswerThatIsNotWholeIsKeptToShowButAskedForAgain() = runBlocking {
        val answers = PageAnswers<String>(PAGE_ANSWERS_KEPT, AtomicInteger())
        val whole: (String) -> Boolean = { !it.endsWith("...") }
        assertEquals("levels...", answers.answer("a", whole) { "levels..." })
        assertEquals("levels...", answers.peek("a"))
        assertEquals(null, answers.answer("a", whole) { null })
        assertEquals("levels...", answers.peek("a"))
        assertEquals("levels, covers", answers.answer("a", whole) { "levels, covers" })
        assertEquals("levels, covers", answers.answer("a", whole) { error("a whole answer is not asked for again") })
    }

    @Test
    fun theLastFewHundredAreKeptAndTheOldestAsksAgain() = runBlocking {
        val count = AtomicInteger()
        val answers = PageAnswers<String>(PAGE_ANSWERS_KEPT, count)
        var asks = 0
        suspend fun read(id: Int) = answers.answer("me@server|ar$id") {
            asks++
            "extras $id"
        }
        for (id in 0..PAGE_ANSWERS_KEPT) read(id)
        assertEquals(PAGE_ANSWERS_KEPT + 1, asks)
        assertEquals(PAGE_ANSWERS_KEPT, answers.size)
        assertEquals(PAGE_ANSWERS_KEPT, count.get())
        // The newest asks nothing; the oldest went and asks again.
        assertEquals("extras $PAGE_ANSWERS_KEPT", read(PAGE_ANSWERS_KEPT))
        assertEquals(PAGE_ANSWERS_KEPT + 1, asks)
        assertEquals("extras 0", read(0))
        assertEquals(PAGE_ANSWERS_KEPT + 2, asks)
    }

    @Test
    fun aForgetDropsOnlyItsOwnAnswers() = runBlocking {
        val count = AtomicInteger()
        val answers = PageAnswers<String>(PAGE_ANSWERS_KEPT, count)
        var asks = 0
        for (key in listOf("me@a|ar1", "me@b|ar1", "me@a|ar12")) {
            answers.answer(key) {
                asks++
                key
            }
        }
        answers.forget { it.endsWith("|ar1") }
        assertEquals(1, answers.size)
        assertEquals(1, count.get())
        assertEquals("me@a|ar12", answers.answer("me@a|ar12") {
            asks++
            "asked again"
        })
        assertEquals(3, asks)
    }

    @Test
    fun anAnswerOnItsWayAcrossAForgetIsHandedBackButNotKept() = runBlocking {
        val answers = PageAnswers<String>(PAGE_ANSWERS_KEPT, AtomicInteger())
        val asked = CompletableDeferred<Unit>()
        val held = CompletableDeferred<String>()
        var asks = 0
        val late = async {
            answers.answer("me@a|ar1") {
                asks++
                asked.complete(Unit)
                held.await()
            }
        }
        asked.await()
        answers.forget { it.endsWith("|ar1") }
        held.complete("old extras")
        assertEquals("old extras", late.await())
        assertEquals(0, answers.size)
        assertEquals("new extras", answers.answer("me@a|ar1") {
            asks++
            "new extras"
        })
        assertEquals(2, asks)
    }

    @Test
    fun noAnswerIsNotKept() = runBlocking {
        val answers = PageAnswers<String>(PAGE_ANSWERS_KEPT, AtomicInteger())
        assertNull(answers.answer("me@a|ar1") { null })
        assertEquals(0, answers.size)
    }
}
