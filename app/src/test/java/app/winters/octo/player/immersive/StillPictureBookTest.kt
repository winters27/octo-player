package app.winters.octo.player.immersive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StillPictureBookTest {
    private class FakePicture(val id: String) {
        var releases = 0
        fun release() {
            releases++
        }
    }

    @Test
    fun rapidAskForgetAskDeduplicatesInFlightAndReleasesDisplacedPicture() {
        val book = StillPictureBook<String, FakePicture> { it.release() }
        assertTrue(book.ask("k1"))
        book.forget("k1")
        // Render is still in flight; asking again re-registers interest without starting a duplicate render.
        assertFalse(book.ask("k1"))

        val first = FakePicture("first")
        book.finish("k1", first)
        assertSame(first, book["k1"])
        assertEquals(0, first.releases)

        // If a second picture ever finishes for an already-cached key, the displaced picture is released.
        val second = FakePicture("second")
        book.finish("k1", second)
        assertSame(second, book["k1"])
        assertEquals(1, first.releases)
        assertEquals(0, second.releases)
    }

    @Test
    fun synchronousNullFinishClearsInFlightSoLaterAskRetries() {
        val book = StillPictureBook<String, FakePicture> { it.release() }
        var attempts = 0

        fun request(key: String, picture: FakePicture?) {
            if (book.ask(key)) {
                attempts++
                book.finish(key, picture)
            }
        }

        request("k1", null)
        assertEquals(1, attempts)
        assertNull(book["k1"])

        val retry = FakePicture("retry")
        request("k1", retry)
        assertEquals(2, attempts)
        assertSame(retry, book["k1"])
        assertEquals(0, retry.releases)
    }

    @Test
    fun closeBeforeLateFinishReleasesLatePictureAndExistingEntries() {
        val book = StillPictureBook<String, FakePicture> { it.release() }
        assertTrue(book.ask("kept"))
        val kept = FakePicture("kept")
        book.finish("kept", kept)
        assertTrue(book.ask("inflight"))

        book.markClosed()
        val late = FakePicture("late")
        book.finish("inflight", late)
        assertEquals(1, late.releases)
        assertNull(book["inflight"])

        book.clear()
        assertEquals(1, kept.releases)
        assertNull(book["kept"])
        assertFalse(book.ask("after-close"))
    }
}
