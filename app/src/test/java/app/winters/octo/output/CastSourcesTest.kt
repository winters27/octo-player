package app.winters.octo.output

import app.winters.octo.output.dlna.sinkAccepts
import app.winters.octo.output.dlna.splitProtocols
import app.winters.octo.playback.StreamRef
import app.winters.octo.playback.StreamRequest
import app.winters.octo.playback.openedFileId
import app.winters.octo.playback.radioId
import app.winters.octo.playback.streamUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class CastSourcesTest {
    @Test
    fun serverSongsAreFetchedFromTheServer() {
        val ref = StreamRef("server:home", "abc 1", "audio/flac", 900_000)
        assertEquals(CastSource.Server(ref), castSourceOf("song-1", streamUri(ref)))
    }

    @Test
    fun phoneFilesAreServedByThePhone() {
        assertEquals(CastSource.PhoneFile("content://media/external/audio/media/42"), castSourceOf("device:42", "content://media/external/audio/media/42"))
        assertEquals(CastSource.PhoneFile("file:///data/octo/downloads/a.flac"), castSourceOf("song-2", "file:///data/octo/downloads/a.flac"))
        // A bare path is a file on the phone too.
        assertEquals(CastSource.PhoneFile("file:///sdcard/Music/a.mp3"), castSourceOf("song-3", "/sdcard/Music/a.mp3"))
    }

    @Test
    fun radioPassesItsAddressStraightThrough() {
        val id = radioId("https://radio.example/stream.mp3", "Example FM")
        assertEquals(CastSource.Web("https://radio.example/stream.mp3", live = true), castSourceOf(id, "https://radio.example/stream.mp3"))
    }

    @Test
    fun aRadioStationThatIsNotOnTheWebIsSkipped() {
        val id = radioId("rtsp://radio.example/live", "Odd")
        assertEquals(CastSource.Skipped(SkipReason.Unservable), castSourceOf(id, "rtsp://radio.example/live"))
    }

    @Test
    fun filesOpenedFromOtherAppsAreSkipped() {
        val id = openedFileId("content://com.other.app/files/1", "A song")
        assertEquals(CastSource.Skipped(SkipReason.OpenedFile), castSourceOf(id, "content://com.other.app/files/1"))
    }

    @Test
    fun songsWithNowhereToFetchFromAreSkipped() {
        assertEquals(CastSource.Skipped(SkipReason.Unservable), castSourceOf("song-4", null))
        assertEquals(CastSource.Skipped(SkipReason.Unservable), castSourceOf("song-5", ""))
        assertEquals(CastSource.Skipped(SkipReason.Unservable), castSourceOf("song-6", "octo-stream://song/"))
        assertEquals(CastSource.Skipped(SkipReason.Unservable), castSourceOf("song-7", "ftp://host/a.mp3"))
    }

    @Test
    fun aTypeTheDeviceCannotPlayIsMadeAnMp3ByTheServer() {
        val cast = { type: String -> type in CastAudioTypes }
        // FLAC plays as it is.
        assertEquals(StreamRequest(null), requestForDevice(StreamRequest(null), "audio/flac", cast))
        // APE does not, so the server converts it.
        assertEquals(StreamRequest(DEVICE_MP3_KBPS), requestForDevice(StreamRequest(null), "audio/x-ape", cast))
        // An MP3 already asked for stays as asked.
        assertEquals(StreamRequest(192), requestForDevice(StreamRequest(192), "audio/x-ape", cast))
    }

    @Test
    fun typesComeFromNamesWhenNothingElseSays() {
        assertEquals("audio/flac", mimeFromName("Song.FLAC"))
        assertEquals("audio/mpeg", mimeFromName("a.b.mp3"))
        assertEquals(null, mimeFromName("noext"))
        assertEquals("flac", extensionFor("audio/x-flac"))
        assertEquals("jpg", extensionFor("image/jpeg"))
    }

    // An Opus download on a speaker that takes only MP3 plays from the
    // server; a file that is no download stays left out.
    @Test
    fun aDownloadTheDeviceRefusesComesFromTheServer() {
        assertEquals(PhoneFileCast.FromServer, phoneFileCast(accepted = false, isDownload = true))
        assertEquals(PhoneFileCast.Serve, phoneFileCast(accepted = true, isDownload = true))
        assertEquals(PhoneFileCast.Refuse, phoneFileCast(accepted = false, isDownload = false))
        val mp3Only = { type: String -> type == "audio/mpeg" }
        val ref = StreamRef("server:home", "abc", "audio/flac", 900_000)
        assertEquals(StreamRequest(DEVICE_MP3_KBPS), requestForDevice(StreamRequest(null), ref.mimeType, mp3Only))
    }

    private val asItIs = StreamRequest(null)
    private val asMp3 = StreamRequest(DEVICE_MP3_KBPS)
    private val oggOnly = { type: String -> sinkAccepts(splitProtocols("http-get:*:audio/mpeg:*,http-get:*:audio/ogg:*,http-get:*:application/ogg:*"), type) }
    private val oggAndOpus = { type: String -> sinkAccepts(splitProtocols("http-get:*:audio/ogg:*,http-get:*:audio/opus:*"), type) }

    // The first page of an Ogg file whose first packet starts with `packet`.
    private fun ogg(packet: String): ByteArray = "OggS".toByteArray() + ByteArray(22) + byteArrayOf(1, 30) + packet.toByteArray() + ByteArray(100)

    @Test
    fun anOggFilesFirstBytesSayWhetherItHoldsOpus() {
        assertTrue(holdsOpus(ByteArrayInputStream(ogg("OpusHead"))))
        assertFalse(holdsOpus(ByteArrayInputStream(ogg("\u0001vorbis"))))
        assertFalse(holdsOpus(ByteArrayInputStream("fLaC".toByteArray())))
        assertFalse(holdsOpus(ByteArrayInputStream(ByteArray(0))))
    }

    // Servers name Opus files audio/ogg, and so do speakers that play only
    // Vorbis in one.
    @Test
    fun anOpusSongIsMadeAnMp3UnlessTheDeviceTakesOpus() {
        assertEquals(asMp3 to "audio/mpeg", deviceMediaFor(asItIs, "audio/ogg", "audio/ogg", oggOnly, opus = true))
        assertEquals(asMp3 to "audio/mpeg", deviceMediaFor(asItIs, "audio/ogg", null, oggOnly, opus = true))
        assertEquals(asItIs to "audio/ogg", deviceMediaFor(asItIs, "audio/ogg", "audio/ogg", oggAndOpus, opus = true))
        // Chromecast plays Opus, and still gets it under the type it had.
        assertEquals(asItIs to "audio/ogg", deviceMediaFor(asItIs, "audio/ogg", "audio/ogg", { it in CastAudioTypes }, opus = true))
        // So does a device that takes any audio, or gave no list.
        for (sink in listOf("http-get:*:audio/*:*", "")) {
            assertEquals(asItIs to "audio/ogg", deviceMediaFor(asItIs, "audio/ogg", "audio/ogg", { sinkAccepts(splitProtocols(sink), it) }, opus = true))
        }
    }

    @Test
    fun aVorbisSongStillPlaysAsItIs() {
        assertEquals(asItIs to "audio/ogg", deviceMediaFor(asItIs, "audio/ogg", "audio/ogg", oggOnly, opus = false))
    }

    // A download is named audio/ogg too when the server's file was Opus.
    @Test
    fun anOpusDownloadComesFromTheServerUnlessTheDeviceTakesOpus() {
        assertEquals(PhoneFileCast.FromServer, phoneFileCast(playsFile("audio/ogg", opus = true, oggOnly), isDownload = true))
        assertEquals(PhoneFileCast.Serve, phoneFileCast(playsFile("audio/ogg", opus = true, oggAndOpus), isDownload = true))
        assertEquals(PhoneFileCast.Serve, phoneFileCast(playsFile("audio/ogg", opus = false, oggOnly), isDownload = true))
    }

    // A saved copy relayed to a speaker is labeled as what it was saved as.
    @Test
    fun aRelayIsLabeledByItsSavedCopy() {
        assertEquals("audio/mp4", relayType("audio/mp4", "audio/mpeg"))
        assertEquals("audio/mpeg", relayType(null, "audio/mpeg"))
        assertEquals("audio/mpeg", relayType("application/octet-stream", "audio/mpeg"))
    }
}
