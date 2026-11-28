package app.winters.octo.desktop.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// A log that writes down what it was given, one line each.
internal class RecordingSystemLog : SystemEventLog {
    val lines = ArrayList<String>()

    override fun note(kind: String, detail: String) {
        lines += "note $kind $detail"
    }

    override fun noteChange(kind: String, key: String, detail: String) {
        lines += "change $kind $key $detail"
    }
}

// A log that keeps nothing, for tests that do not look.
internal object NoSystemLog : SystemEventLog {
    override fun note(kind: String, detail: String) {}

    override fun noteChange(kind: String, key: String, detail: String) {}
}

class DisplayEventsTest {
    private fun pack(width: Long, height: Long, bits: Long, hertz: Long): Long =
        (width shl 40) or (height shl 24) or (bits shl 16) or hertz

    // Fails without the change: event 10 is unknown and decodes to null.
    @Test
    fun aDisplayModeCarriesItsRate() {
        // The same numbers the system library's own tests pack.
        assertEquals(SystemEvent.DisplayMode(2560, 1440, 32, 144), systemEventOf(10, 2_814_773_928_394_896))
        assertEquals(SystemEvent.DisplayMode(2560, 1440, 32, 59), systemEventOf(10, 2_814_773_928_394_811))
        assertEquals(SystemEvent.DisplayMode(1080, 1920, 32, 60), systemEventOf(10, pack(1080, 1920, 32, 60)))
        assertEquals(SystemEvent.DisplayMode(65_535, 1, 255, 65_535), systemEventOf(10, pack(65_535, 1, 255, 65_535)))
        assertNull(systemEventOf(10, -1))
    }

    // Fails without the change: event 11 is unknown and decodes to null.
    @Test
    fun theDisplaysPowerHasThreeStates() {
        assertEquals(SystemEvent.DisplayState(DisplayPower.Off), systemEventOf(11, 0))
        assertEquals(SystemEvent.DisplayState(DisplayPower.On), systemEventOf(11, 1))
        assertEquals(SystemEvent.DisplayState(DisplayPower.Dimmed), systemEventOf(11, 2))
        assertNull(systemEventOf(11, 3))
        assertNull(systemEventOf(11, -1))
        assertNull(systemEventOf(12, 0))
    }

    // Fails without the change: nothing writes these events down.
    @Test
    fun displayEventsAreWrittenDownAsTheLogReadsThem() {
        val log = RecordingSystemLog()
        logSystemEvent(SystemEvent.DisplayMode(2560, 1440, 32, 144), log)
        logSystemEvent(SystemEvent.DisplayMode(2560, 1440, 32, 144), log)
        logSystemEvent(SystemEvent.DisplayState(DisplayPower.On), log)
        logSystemEvent(SystemEvent.DisplayState(DisplayPower.Dimmed), log)
        logSystemEvent(SystemEvent.Sleep, log)
        logSystemEvent(SystemEvent.Wake, log)
        logSystemEvent(SystemEvent.Play, log)
        logSystemEvent(SystemEvent.SeekTo(5_000), log)
        assertEquals(
            listOf(
                "note display mode 2560x1440x32@144",
                "note display mode 2560x1440x32@144",
                "change display power on",
                "change display power dimmed",
                "note machine sleep",
                "note machine wake",
            ),
            log.lines,
        )
    }
}
