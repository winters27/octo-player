package app.winters.octo.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import app.winters.octo.ui.imports.webRateLimitWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class WebWaitTest {
    private fun answer(code: Int, headers: Map<String, List<String>> = emptyMap()): HttpDataSource.InvalidResponseCodeException {
        val spec = DataSpec.Builder().setUri(Uri.parse("https://music.example.com/rest/stream?id=find1")).build()
        return HttpDataSource.InvalidResponseCodeException(code, "HTTP $code", null, headers, spec, ByteArray(0))
    }

    private fun played(cause: Throwable) = PlaybackException("load", cause, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)

    @Test
    fun aTurnedAwaySongWaitsAsLongAsTheServerSays() {
        assertEquals(120, webWaitIn(played(answer(429, mapOf("Retry-After" to listOf("120"))))))
        assertEquals(45, webWaitIn(played(answer(429, mapOf("retry-after" to listOf(" 45 "))))))
        assertEquals(900, webWaitIn(played(answer(429, mapOf("Retry-After" to listOf("86400"))))))
    }

    @Test
    fun withoutAnAnswerItWaitsAMinute() {
        assertEquals(60, webWaitIn(played(answer(429))))
        assertEquals(60, webWaitIn(played(answer(429, mapOf("Retry-After" to listOf("Wed, 21 Oct 2026 07:28:00 GMT"))))))
    }

    @Test
    fun everyOtherFailureIsNotAWait() {
        assertNull(webWaitIn(played(answer(404))))
        assertNull(webWaitIn(played(answer(503, mapOf("Retry-After" to listOf("30"))))))
        assertNull(webWaitIn(IOException("Connection reset")))
    }

    @Test
    fun thePlayerSaysWhenItTriesAgain() {
        assertEquals("Songs from the web are paused for now. Octo tries again in a minute.", webRateLimitWords(webWaitIn(played(answer(429)))!!))
        assertEquals(
            "Songs from the web are paused for now. Octo tries again in 3 minutes.",
            webRateLimitWords(webWaitIn(played(answer(429, mapOf("Retry-After" to listOf("150")))))!!),
        )
    }
}
