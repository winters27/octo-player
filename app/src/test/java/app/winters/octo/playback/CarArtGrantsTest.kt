package app.winters.octo.playback

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// The car's cover grants: nothing is taken back as a service starts, every
// grant under the authority goes in one call as it ends, and nothing is
// granted after that, also for a grant already under way.
@RunWith(RobolectricTestRunner::class)
class CarArtGrantsTest {
    private val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val root = CarArtGrants.authorityRoot()

    private fun cover(name: String): Uri = Uri.parse("content://${ArtworkProvider.AUTHORITY}/512/$name")

    private fun recorded() = CarArtGrants({ p, u -> calls += "grant $p $u" }, { calls += "revoke $it" }, root)

    private fun waitUntil(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 5_000_000_000L
        while (!done()) {
            check(System.nanoTime() < until) { "never: $what" }
            Thread.sleep(1)
        }
    }

    @Before
    fun noGrantsYet() {
        CarArtGrants.packagesHeld.set(0)
    }

    @Test
    fun stopTakesBackTheWholeAuthorityAndStartTakesBackNothing() {
        val grants = recorded()
        assertTrue("making the grants took something back", calls.isEmpty())
        grants.close()
        assertEquals(listOf("revoke content://${ArtworkProvider.AUTHORITY}"), calls)
        grants.close()
        assertEquals("a second close took back again", 1, calls.size)
    }

    @Test
    fun everyGrantIsRecordedAndNoneAfterTheClose() {
        val grants = recorded()
        grants.grant("car.one", listOf(cover("a"), cover("b")))
        grants.grant("car.one", listOf(cover("a")))
        grants.grant("car.two", listOf(cover("a")))
        grants.grant("car.three", emptyList())
        assertEquals(2, CarArtGrants.packagesHeld.get())
        grants.close()
        assertEquals(0, CarArtGrants.packagesHeld.get())
        grants.grant("car.four", listOf(cover("c")))
        assertEquals(
            listOf("grant car.one ${cover("a")}", "grant car.one ${cover("b")}", "grant car.two ${cover("a")}", "revoke $root"),
            calls,
        )
        assertEquals(0, CarArtGrants.packagesHeld.get())
    }

    @Test
    fun theCloseWaitsForAGrantUnderWayAndTakesItBackAfter() {
        val inside = CountDownLatch(1)
        val goOn = CountDownLatch(1)
        val grants = CarArtGrants(
            { p, u ->
                inside.countDown()
                goOn.await(5, TimeUnit.SECONDS)
                calls += "grant $p $u"
            },
            { calls += "revoke $it" },
            root,
        )
        val granting = thread { grants.grant("car", listOf(cover("a"))) }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        val closing = thread { grants.close() }
        waitUntil("the close waits for the grant") { closing.state == Thread.State.BLOCKED || !closing.isAlive }
        goOn.countDown()
        granting.join(5_000)
        closing.join(5_000)
        assertEquals(listOf("grant car ${cover("a")}", "revoke $root"), calls)
    }
}
