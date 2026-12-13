package app.winters.octo.player

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import app.winters.octo.playback.DownloadFormat
import app.winters.octo.playback.StreamQuality
import org.junit.Assert.assertEquals
import org.junit.Test

// The streaming quality choices as they are stored and read back.
class StreamPrefsTest {
    @Test
    fun nothingStoredMeansOriginalOnBoth() {
        val prefs = streamPrefsOf(emptyPreferences())
        assertEquals(StreamQuality.Original, prefs.wifi)
        assertEquals(StreamQuality.Original, prefs.mobile)
    }

    @Test
    fun aPickIsReadBack() {
        val stored = mutablePreferencesOf(STREAM_WIFI to StreamQuality.Kbps320.name, STREAM_MOBILE to StreamQuality.Kbps128.name)
        val prefs = streamPrefsOf(stored)
        assertEquals(StreamQuality.Kbps320, prefs.wifi)
        assertEquals(StreamQuality.Kbps128, prefs.mobile)
        // A stored Original stays Original.
        assertEquals(StreamQuality.Original, streamPrefsOf(mutablePreferencesOf(STREAM_MOBILE to "Original")).mobile)
    }
}

class StreamFormatPrefsTest {
    @Test
    fun someoneNewIsSentOpus() {
        assertEquals(DownloadFormat.Opus, streamPrefsOf(emptyPreferences()).sentAs)
    }

    @Test
    fun someoneOnASmallerStreamBeforeThereWasAChoiceKeepsMp3() {
        assertEquals(DownloadFormat.Mp3, streamPrefsOf(mutablePreferencesOf(STREAM_MOBILE to StreamQuality.Kbps128.name)).sentAs)
        assertEquals(DownloadFormat.Mp3, streamPrefsOf(mutablePreferencesOf(STREAM_WIFI to StreamQuality.Kbps320.name)).sentAs)
    }

    @Test
    fun aFirstSmallerStreamFromNowOnIsOpusAndStaysOpus() {
        val stored = mutablePreferencesOf()
        stored.putStreamSize(STREAM_MOBILE, StreamQuality.Kbps128)
        assertEquals(DownloadFormat.Opus, streamPrefsOf(stored).sentAs)
        stored.putStreamSize(STREAM_WIFI, StreamQuality.Kbps256)
        assertEquals(DownloadFormat.Opus, streamPrefsOf(stored).sentAs)
    }

    @Test
    fun anotherSizeDoesNotMoveSomeoneOffMp3() {
        val stored = mutablePreferencesOf(STREAM_MOBILE to StreamQuality.Kbps128.name)
        stored.putStreamSize(STREAM_WIFI, StreamQuality.Kbps256)
        assertEquals(DownloadFormat.Mp3, streamPrefsOf(stored).sentAs)
    }

    @Test
    fun aPickedFormatIsKept() {
        val stored = mutablePreferencesOf(STREAM_MOBILE to StreamQuality.Kbps128.name, STREAM_FORMAT to DownloadFormat.Aac.name)
        assertEquals(DownloadFormat.Aac, streamPrefsOf(stored).sentAs)
    }
}
