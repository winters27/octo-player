package app.winters.octo.playback

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

// What a server says it sends, asked before a song goes to another device.
class AskFileTest {
    private val server = MockWebServer()

    @Before
    fun start() = server.start()

    @After
    fun stop() = server.close()

    // The first page of an Ogg file whose first packet starts with `packet`.
    private fun ogg(packet: String): ByteArray = "OggS".toByteArray() + ByteArray(22) + byteArrayOf(1, 30) + packet.toByteArray() + ByteArray(100)

    private fun ask(type: String?, body: ByteArray, code: Int = 206): AnsweredFile? {
        val answer = MockResponse.Builder().code(code).body(Buffer().write(body))
        if (type != null) answer.addHeader("Content-Type", type)
        server.enqueue(answer.build())
        return askFile(OkHttpClient(), Request.Builder().url(server.url("/rest/stream")))
    }

    @Test
    fun anOggAnswerIsOpusByItsBytes() {
        val opus = ask("audio/ogg", ogg("OpusHead"))!!
        assertEquals("audio/ogg" to true, opus.type to opus.opus)
        // Enough is asked for to see past the Ogg page's own header.
        assertEquals("bytes=0-63", server.takeRequest().headers["Range"])
        val vorbis = ask("audio/ogg", ogg("\u0001vorbis"))!!
        assertEquals("audio/ogg" to false, vorbis.type to vorbis.opus)
        // A server that sends the whole file, or names no type, is read the same.
        assertEquals(true, ask("application/ogg", ogg("OpusHead"), code = 200)!!.opus)
        assertEquals(true, ask(null, ogg("OpusHead"))!!.opus)
    }

    @Test
    fun anotherTypeIsTakenAtItsWord() {
        val flac = ask("audio/flac", ogg("OpusHead"))!!
        assertEquals("audio/flac" to false, flac.type to flac.opus)
    }

    @Test
    fun aRefusalSaysNothing() {
        assertNull(ask("audio/ogg", ogg("OpusHead"), code = 404))
    }
}
