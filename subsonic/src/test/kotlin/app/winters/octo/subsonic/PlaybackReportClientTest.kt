package app.winters.octo.subsonic

import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PlaybackReportClientTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    private fun client() = SubsonicClient(server.url("/"), Credentials("winters", "secret"), OkHttpClient())

    private fun answer(body: String) = server.enqueue(MockResponse.Builder().body(body).build())

    @Test
    fun reportPlaybackSendsExactParametersAndReadsOctoListening() = runTest {
        answer("""{"subsonic-response":{"status":"ok","version":"1.16.1","octoListening":true}}""")
        assertEquals(true, client().reportPlayback("ext-1", "e4.0", "playing", 12_345L, 1.5))
        val url = server.takeRequest().url
        assertEquals("/rest/reportPlayback", url.encodedPath)
        assertEquals("ext-1", url.queryParameter("mediaId"))
        assertEquals("e4.0", url.queryParameter(PLAY_TOKEN_PARAM))
        assertEquals("song", url.queryParameter("mediaType"))
        assertEquals("12345", url.queryParameter("positionMs"))
        assertEquals("playing", url.queryParameter("state"))
        assertEquals("1.5", url.queryParameter("playbackRate"))
        assertEquals("true", url.queryParameter("ignoreScrobble"))
        assertEquals("1", url.queryParameter(OCTO_BEATS_PARAM))
        assertEquals("json", url.queryParameter("f"))

        answer("""{"subsonic-response":{"status":"ok","version":"1.16.1","octoListening":false}}""")
        assertFalse(client().reportPlayback("ext-1", "e4.0", "paused", -10L, 2.0)!!)
        val second = server.takeRequest().url
        assertEquals("0", second.queryParameter("positionMs"))
        assertEquals("2", second.queryParameter("playbackRate"))

        answer("""{"subsonic-response":{"status":"ok","version":"1.16.1"}}""")
        assertNull(client().reportPlayback("ext-1", "e4.0", "stopped", 0L, 1.0))
    }

    @Test
    fun constantsAndRateFormattingMatchWireContract() {
        assertEquals("octoPlaybackReport", OCTO_PLAYBACK_REPORT)
        assertEquals("octoBeats", OCTO_BEATS_PARAM)
        assertEquals("1", formatPlaybackRate(1.0))
        assertEquals("1.25", formatPlaybackRate(1.25))
        assertEquals("0.75", formatPlaybackRate(0.75))
        assertEquals("2", formatPlaybackRate(2.0))
        assertEquals("1", formatPlaybackRate(Double.NaN))
        assertTrue(formatPlaybackRate(1.5).indexOf(',') < 0)
    }
}
