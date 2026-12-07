package app.winters.octo.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ContentDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.HttpDataSource
import app.winters.octo.sound.MixTuning
import app.winters.octo.subsonic.gateway.SignInPageAnswer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class PlaybackCraftTest {
    private fun httpError(code: Int): HttpDataSource.InvalidResponseCodeException {
        val spec = DataSpec.Builder().setUri(Uri.parse("https://music.example.com/rest/stream?id=1")).build()
        return HttpDataSource.InvalidResponseCodeException(code, "HTTP $code", null, emptyMap(), spec, ByteArray(0))
    }

    @Test
    fun permanentHttpErrorsFailFastWithoutRetrying() {
        assertTrue(finalLoadError(httpError(404), online = true))
        assertTrue(finalLoadError(httpError(410), online = true))
        // Non-sign-in-page auth refusals (401) and transient errors still retry when online.
        assertFalse(finalLoadError(httpError(401), online = true))
        assertFalse(finalLoadError(httpError(408), online = true))
        assertFalse(finalLoadError(httpError(429), online = true))
        assertFalse(finalLoadError(httpError(503), online = true))
        assertFalse(finalLoadError(IOException("Connection reset"), online = true))
    }

    @Test
    fun streamShapeParsesServerDurationHeadersWithoutBreakingDiff() {
        val withMs = streamShapeOf(
            mapOf(
                "Content-Type" to listOf("audio/mp4"),
                "Content-Length" to listOf("4000000"),
                "X-Octo-Duration-Ms" to listOf("252000"),
            ),
        )
        assertEquals(252_000L, withMs.durationMs)
        assertFalse(withMs.differsFrom(StreamShape("audio/mp4", 4_000_000)))

        val withContentDuration = streamShapeOf(mapOf("X-Content-Duration" to listOf("215.4")))
        assertEquals(215_400L, withContentDuration.durationMs)

        val withOctoSeconds = streamShapeOf(mapOf("X-Octo-Seconds" to listOf("180.0")))
        assertEquals(180_000L, withOctoSeconds.durationMs)
    }

    @Test
    fun chooseMeasuredLengthMsRejectsWildUnconfirmedEstimatesAndPrefersServerHeader() {
        // Server header wins over any container estimate.
        assertEquals(
            252_000L,
            chooseMeasuredLengthMs(listedMs = 210_000, playerMs = 10_000, serverMs = 252_000, ended = false),
        )
        // Wild VBR / fragment estimate (< 50% or > 200% of listed) is not persisted before EOF.
        assertNull(
            chooseMeasuredLengthMs(listedMs = 210_000, playerMs = 10_000, serverMs = null, ended = false),
        )
        assertNull(
            chooseMeasuredLengthMs(listedMs = 210_000, playerMs = 450_000, serverMs = null, ended = false),
        )
        // Once confirmed at EOF, the real length is accepted.
        assertEquals(
            252_000L,
            chooseMeasuredLengthMs(listedMs = 210_000, playerMs = 252_000, serverMs = null, ended = true),
        )
        // Normal small drift (e.g., 296 s listed vs 291 s measured) is still learned right away.
        assertEquals(
            291_000L,
            chooseMeasuredLengthMs(listedMs = 296_000, playerMs = 291_000, serverMs = null, ended = false),
        )
    }

    @Test
    fun songLengthMsStretchesPastUnderestimatedPlayerDuration() {
        assertEquals(140_000L, songLengthMs(listedMs = 210_000, playerMs = 140_000, positionMs = 100_000))
        // Once playback runs more than 1 s past an underestimated playerMs, fall back to listed/position.
        assertEquals(210_000L, songLengthMs(listedMs = 210_000, playerMs = 140_000, positionMs = 145_000))
        assertEquals(225_000L, songLengthMs(listedMs = 210_000, playerMs = C.TIME_UNSET, positionMs = 225_000))
    }

    @Test
    fun mixerWatchdogDefaultRecoversFasterThanTenSeconds() {
        assertEquals(4_000L, MixTuning().watchdogMs)
    }

    @Test
    fun offlineNetworkErrorsWaitInPlaceWhileSongSpecificErrorsSkip() {
        val unavailable = PlaybackException(
            "offline",
            StreamUnavailable("No connection"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val netDrop = PlaybackException(
            "drop",
            IOException("Network is unreachable"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        assertEquals(PlaybackErrorAction.WaitOffline, playbackErrorAction(unavailable, online = false))
        assertEquals(PlaybackErrorAction.WaitOffline, playbackErrorAction(netDrop, online = false))
        // When online, network errors follow normal skip/retry behavior.
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(netDrop, online = true))

        // Song-specific failures (404, 410, sign-in page, missing local file, unsupported format)
        // must always skip and count toward the skip cap even if offline.
        val missing404 = PlaybackException("404", httpError(404), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        val gone410 = PlaybackException("410", httpError(410), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        val signIn = PlaybackException("signin", SignInPageAnswer(null, 200), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        val unsupported = PlaybackException("fmt", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        val localMissing = PlaybackException("file", null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        val noServer = PlaybackException(
            "no-server",
            StreamUnavailable("No server signed in"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val otherServer = PlaybackException(
            "other-server",
            StreamUnavailable("Another server's song"),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val localFileIo = PlaybackException(
            "local-io",
            FileDataSource.FileDataSourceException(IOException("EIO"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        val contentIo = PlaybackException(
            "content-io",
            ContentDataSource.ContentDataSourceException(IOException("revoked"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        )
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(missing404, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(gone410, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(signIn, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(unsupported, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(localMissing, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(noServer, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(otherServer, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(localFileIo, online = false))
        assertEquals(PlaybackErrorAction.SkipSong, playbackErrorAction(contentIo, online = false))
    }
}
