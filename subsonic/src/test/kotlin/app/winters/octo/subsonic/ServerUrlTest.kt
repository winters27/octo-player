package app.winters.octo.subsonic

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerUrlTest {
    @Test
    fun bareHostAndPortGetsHttp() {
        assertEquals("http://192.168.50.21:5274/", normalizeServerUrl("192.168.50.21:5274").toString())
    }

    @Test
    fun pastedApiPathIsDropped() {
        assertEquals("https://x.com/", normalizeServerUrl("https://x.com/rest").toString())
    }

    @Test
    fun subPathIsKept() {
        assertEquals("https://x.com/music", normalizeServerUrl("https://x.com/music/").toString())
        // A pasted name and password are dropped, never saved with the address.
        assertEquals("https://x.com/music", normalizeServerUrl("https://bob:secret@x.com/music/").toString())
    }

    @Test
    fun webPlayerAddressIsTrimmed() {
        assertEquals("https://x.com/", normalizeServerUrl("https://x.com/app/#/album").toString())
    }

    @Test
    fun nonsenseIsRejected() {
        assertNull(normalizeServerUrl(""))
        assertNull(normalizeServerUrl("http://"))
    }

    @Test
    fun privateHosts() {
        listOf("192.168.50.21", "10.0.0.2", "172.20.1.1", "nas.local", "localhost").forEach {
            assertTrue(it, isPrivateHost("http://$it/".toHttpUrl()))
        }
        listOf("172.32.0.1", "navidrome.winters.app", "8.8.8.8").forEach {
            assertFalse(it, isPrivateHost("http://$it/".toHttpUrl()))
        }
    }

    private data class StreamCase(
        val id: String,
        val params: Map<String, String>,
        val token: String,
        val reports: Boolean,
    )

    @Test
    fun streamUrlStringMatchesHttpUrlBuilder() {
        val cases = listOf(
            StreamCase("song-123_abc.45", mapOf("format" to "flac", "maxBitRate" to "0"), "tok_1", true),
            StreamCase("song-123_abc.tilde~", mapOf("format" to "mp3"), "tok~2", false),
            StreamCase("song with spaces & + %", mapOf("format" to "mp3", "custom" to "h\u00e9llo=world"), "tok+2", false),
        )
        for (creds in listOf(
            Credentials("alice", "secret", AuthMode.LegacyPassword),
            Credentials("", "api-key-123", AuthMode.ApiKey),
        )) {
            val client = SubsonicClient("https://music.example.com/rest/".toHttpUrl(), creds, OkHttpClient(), musicFolderId = "3")
            for (case in cases) {
                val expected = client.url("stream", buildMap {
                    put("id", case.id)
                    putAll(case.params)
                    put(PLAY_TOKEN_PARAM, case.token)
                    if (case.reports) put(OCTO_BEATS_PARAM, "1")
                }).toString()
                assertEquals(expected, client.streamUrlString(case.id, case.params, case.token, case.reports))
            }
        }
        val tokenCreds = Credentials("alice", "secret", AuthMode.Token)
        val tokenClient = SubsonicClient("https://music.example.com/rest/".toHttpUrl(), tokenCreds, OkHttpClient())
        val parsed = tokenClient.streamUrlString("song-99", mapOf("format" to "opus", "maxBitRate" to "192"), "p_1", true).toHttpUrl()
        val s = parsed.queryParameter("s")!!
        val t = parsed.queryParameter("t")!!
        assertEquals("alice", parsed.queryParameter("u"))
        assertEquals(32, t.length)
        assertEquals(16, s.length)
        assertEquals(tokenCreds.sign(s), t)
        assertEquals("song-99", parsed.queryParameter("id"))
        assertEquals("opus", parsed.queryParameter("format"))
        assertEquals("192", parsed.queryParameter("maxBitRate"))
        assertEquals("p_1", parsed.queryParameter(PLAY_TOKEN_PARAM))
        assertEquals("1", parsed.queryParameter(OCTO_BEATS_PARAM))
    }
}
