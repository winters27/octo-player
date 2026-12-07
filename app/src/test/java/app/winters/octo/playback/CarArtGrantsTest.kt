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
        waitUntil("the close waits for the grant") {
            closing.state == Thread.State.BLOCKED || closing.state == Thread.State.WAITING || !closing.isAlive
        }
        goOn.countDown()
        granting.join(5_000)
        closing.join(5_000)
        assertEquals(listOf("grant car ${cover("a")}", "revoke $root"), calls)
    }

    @Test
    fun oversizedBatchGrantsFirstCapAndKeepsFirstUriMostRecent() {
        val grants = CarArtGrants(
            grantOne = { p, u -> calls += "grant $p $u" },
            revokeEvery = { calls += "revokeAll $it" },
            root = root,
            revokeOne = { p, u -> calls += "revokeOne $p $u" },
            maxPerPackage = 3,
            maxPackages = 4,
        )
        // Duplicates are removed before capping; only first 3 distinct URIs are granted in order.
        grants.grant("car.one", listOf(cover("a"), cover("b"), cover("a"), cover("c"), cover("d"), cover("e")))
        assertEquals(
            listOf(
                "grant car.one ${cover("a")}",
                "grant car.one ${cover("b")}",
                "grant car.one ${cover("c")}",
            ),
            calls,
        )
        // Adding one more cover evicts the lowest-priority URI ("c"), never "a".
        calls.clear()
        grants.grant("car.one", listOf(cover("x")))
        assertEquals(
            listOf(
                "grant car.one ${cover("x")}",
                "revokeOne car.one ${cover("c")}",
            ),
            calls,
        )
        // Adding two more evicts "b", then "a" only after "b" (and "x" was newer than "c"/"b").
        calls.clear()
        grants.grant("car.one", listOf(cover("y")))
        assertEquals(
            listOf(
                "grant car.one ${cover("y")}",
                "revokeOne car.one ${cover("b")}",
            ),
            calls,
        )
    }

    @Test
    fun perPackageCapEvictsOldestWhileTouchedUrisStay() {
        val grants = CarArtGrants(
            grantOne = { p, u -> calls += "grant $p $u" },
            revokeEvery = { calls += "revokeAll $it" },
            root = root,
            revokeOne = { p, u -> calls += "revokeOne $p $u" },
            maxPerPackage = 3,
            maxPackages = 4,
        )
        grants.grant("car.one", listOf(cover("a")))
        grants.grant("car.one", listOf(cover("b")))
        grants.grant("car.one", listOf(cover("c")))
        // Touch "a" so "b" becomes the oldest.
        calls.clear()
        grants.grant("car.one", listOf(cover("a")))
        assertTrue("re-granting an active cover should not re-issue IPC", calls.isEmpty())

        grants.grant("car.one", listOf(cover("d")))
        assertEquals(
            listOf(
                "grant car.one ${cover("d")}",
                "revokeOne car.one ${cover("b")}",
            ),
            calls,
        )
        // "a" is still held, so requesting it again issues no grant IPC; "b" was evicted so it grants again.
        calls.clear()
        grants.grant("car.one", listOf(cover("a")))
        assertTrue(calls.isEmpty())
        grants.grant("car.one", listOf(cover("b")))
        assertEquals(
            listOf(
                "grant car.one ${cover("b")}",
                "revokeOne car.one ${cover("c")}",
            ),
            calls,
        )
    }

    @Test
    fun packageCapEvictsOldestPackageAndUpdatesPackagesHeld() {
        val grants = CarArtGrants(
            grantOne = { p, u -> calls += "grant $p $u" },
            revokeEvery = { calls += "revokeAll $it" },
            root = root,
            revokeOne = { p, u -> calls += "revokeOne $p $u" },
            maxPerPackage = 4,
            maxPackages = 2,
        )
        grants.grant("car.one", listOf(cover("a"), cover("b")))
        grants.grant("car.two", listOf(cover("c")))
        assertEquals(2, CarArtGrants.packagesHeld.get())
        // Refresh car.one so car.two becomes the oldest package.
        grants.grant("car.one", listOf(cover("a")))
        calls.clear()
        grants.grant("car.three", listOf(cover("d")))
        assertEquals(2, CarArtGrants.packagesHeld.get())
        assertEquals(
            listOf(
                "grant car.three ${cover("d")}",
                "revokeOne car.two ${cover("c")}",
            ),
            calls,
        )
    }

    @Test
    fun concurrentGrantsDoNotHoldLockDuringSlowIpc() {
        val firstInside = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val secondDone = CountDownLatch(1)
        val grants = CarArtGrants(
            grantOne = { p, u ->
                if (p == "car.slow") {
                    firstInside.countDown()
                    releaseFirst.await(5, TimeUnit.SECONDS)
                }
                calls += "grant $p $u"
            },
            revokeEvery = { calls += "revoke $it" },
            root = root,
        )
        val slow = thread { grants.grant("car.slow", listOf(cover("a"))) }
        assertTrue(firstInside.await(5, TimeUnit.SECONDS))
        val fast = thread {
            grants.grant("car.fast", listOf(cover("b")))
            secondDone.countDown()
        }
        assertTrue("second grant must not block while first is in IPC", secondDone.await(2, TimeUnit.SECONDS))
        releaseFirst.countDown()
        slow.join(5_000)
        fast.join(5_000)
        assertTrue(calls.contains("grant car.fast ${cover("b")}"))
        assertTrue(calls.contains("grant car.slow ${cover("a")}"))
    }

    @Test
    fun closeStillClearsTrackedStateWhenRevokeEveryThrows() {
        val grants = CarArtGrants(
            grantOne = { p, u -> calls += "grant $p $u" },
            revokeEvery = { throw SecurityException("binder failure") },
            root = root,
        )
        grants.grant("car.one", listOf(cover("a")))
        assertEquals(1, CarArtGrants.packagesHeld.get())
        val failed = runCatching { grants.close() }.exceptionOrNull()
        assertTrue(failed is SecurityException)
        assertEquals(0, CarArtGrants.packagesHeld.get())
        // Subsequent grants are still refused after close.
        calls.clear()
        grants.grant("car.two", listOf(cover("b")))
        assertTrue(calls.isEmpty())
    }
}
