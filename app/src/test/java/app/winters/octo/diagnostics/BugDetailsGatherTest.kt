package app.winters.octo.diagnostics

import app.winters.octo.connection.StoredConnection
import app.winters.octo.connection.encodeConnection
import app.winters.octo.data.StoredServer
import app.winters.octo.offline.CacheSize
import app.winters.octo.offline.OfflinePrefs
import app.winters.octo.player.PlayerPrefs
import app.winters.octo.player.StreamPrefs
import app.winters.octo.animated.AnimatedArtSetting
import app.winters.octo.playback.BetweenSongs
import app.winters.octo.playback.StreamQuality
import app.winters.octo.sound.ReplayGainMode
import app.winters.octo.sound.SoundSettings
import app.winters.octo.theme.ThemeChoice
import app.winters.octo.theme.ThemeSettings
import java.io.File
import java.io.IOException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

private const val NOW = 1_764_237_600_000L
private val HEADER = DetailsHeader("1.13.0", "113", "Android 16 (API 36), Google Pixel 9", 75)

// Two kept servers as the session store keeps them: a sealed password and
// sealed headers, a home address, a label with a space, and one with no label.
private val SERVERS = listOf(
    StoredServer(
        serverUrl = "https://music.example.com/",
        username = "brandon_w",
        passwordSealed = "sealed-pw-Kq81",
        connection = encodeConnection(StoredConnection(homeUrl = "http://nas.local:4533/", headersSealed = "sealed-token-Zx9")),
        label = "Den Server",
    ),
    StoredServer(serverUrl = "https://other.example.org/", username = "kid2", label = "  "),
)

private open class FakeParts : DetailsParts {
    var lines = listOf<String>()
    var crashText: String? = null
    var snapshot = SettingsSnapshot(PlayerPrefs(), StreamPrefs(), OfflinePrefs(), ThemeSettings(), SoundSettings(), signedIn = false, inFamily = false)

    override suspend fun memoryNow() = MemoryReading(310, 1_200, "front", true, 12, listOf("rss" to "330"))

    override suspend fun settings() = snapshot

    override suspend fun librarySongs() = 1_234

    override suspend fun downloads() = 56

    override suspend fun savedSongs() = 78

    override suspend fun logLines() = lines

    override suspend fun launches() = listOf(LaunchFacts("2026-11-27T09:00:00", KIND_FOREGROUND, PHASE_ACTIVE, 0, null, true))

    override suspend fun exits() = emptyList<ExitCount>()

    override suspend fun crash() = crashText
}

// Gathering the details: the needles taken from the kept servers, none of
// those values left in the text, the settings in the shared order with their
// stored names, a slow or failing part left out and said so, and the files of
// an hour ago gone once gathering starts.
class BugDetailsGatherTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val needles = needlesOf(SERVERS, "app.winters.octo")

    private suspend fun TestScope.gather(parts: DetailsParts, into: File = folder.newFolder()) =
        BugDetailsGather(parts, HEADER, StandardTestDispatcher(testScheduler)).gather(needles, into, NOW)

    @Test
    fun theNeedlesAreTheKnownHostsLabelsAndUsers() {
        assertEquals(listOf("music.example.com", "nas.local", "Den Server", "other.example.org"), needles.servers)
        assertEquals(listOf("brandon_w", "kid2"), needles.users)
        assertEquals("app.winters.octo", needles.packageName)
        assertTrue((needles.servers + needles.users).none { "sealed" in it })
    }

    @Test
    fun theReportHoldsNoKnownHostLabelOrUser() = runTest {
        val parts = FakeParts().apply {
            lines = listOf(
                "2026-11-27T10:00:00 min=5 footprint=310 available=1200 app=front playing=yes tap=12",
                "\"OkHttp music.example.com\" prio=5",
                "signed in as brandon_w on Den Server",
                "host NAS.LOCAL refused",
            )
            crashText = "\"OkHttp https://music.example.com/rest?u=brandon_w\" prio=5\n\tat app.winters.octo.server.ServerSync.run(ServerSync.kt:10)"
        }
        val details = gather(parts)
        listOf("music.example.com", "nas.local", "NAS.LOCAL", "Den Server", "brandon_w", "sealed").forEach { assertFalse(it, it in details.text) }
        assertTrue(details.text, "app.winters.octo.server.ServerSync.run" in details.text)
        assertFalse(details.notReady)
    }

    @Test
    fun theSettingsFollowTheSharedNamesAndTheStoredChoices() = runTest {
        val parts = FakeParts().apply {
            snapshot = SettingsSnapshot(
                PlayerPrefs(betweenSongs = BetweenSongs.Automix, crossfadeSeconds = 6, skipSilence = true, animatedArt = AnimatedArtSetting.FullScreen),
                StreamPrefs(wifi = StreamQuality.Original, mobile = StreamQuality.Kbps128),
                OfflinePrefs(cacheSize = CacheSize.Gb2, wifiOnly = true),
                ThemeSettings(light = ThemeChoice.Daylight, dark = ThemeChoice.Octo, match = true),
                SoundSettings(replayGain = ReplayGainMode.Track),
                signedIn = true,
                inFamily = false,
            )
        }
        val details = gather(parts)
        assertEquals(BugDetailsFiles.lines("settings-names.txt"), details.settings.map { it.first })
        assertEquals(
            listOf(
                "automix", "6", "true", "true", "Original/Kbps128", "Gb2", "true", "full_screen", "true", "Daylight/Octo",
                "true", "false", "1234", "56", "78",
            ),
            details.settings.map { it.second },
        )
    }

    @Test
    fun gaplessAFlatSoundAndOneThemeReadAsTheyAre() {
        val values = settingsValues(
            SettingsSnapshot(
                PlayerPrefs(betweenSongs = BetweenSongs.Gapless),
                StreamPrefs(),
                OfflinePrefs(cacheSize = CacheSize.Off, wifiOnly = false),
                ThemeSettings(theme = ThemeChoice.Octo, match = false),
                SoundSettings(),
                signedIn = false,
                inFamily = true,
            ),
            null,
            0,
            0,
        ).toMap()
        assertEquals("off", values["between songs"])
        assertEquals("false", values["smart automix"])
        assertEquals("Off", values["song cache"])
        assertEquals("false", values["downloads on Wi-Fi only"])
        assertEquals("false", values["sound shaping"])
        assertEquals("Octo", values["theme"])
        assertEquals("true", values["family"])
        assertNull(values["library songs"])
        val shaped = settingsValues(
            SettingsSnapshot(PlayerPrefs(), StreamPrefs(), OfflinePrefs(), ThemeSettings(), SoundSettings(preampDb = 3f), signedIn = false, inFamily = false),
            0,
            0,
            0,
        ).toMap()
        assertEquals("true", shaped["sound shaping"])
    }

    @Test
    fun aSlowPartIsLeftOutAndSaysSo() = runTest {
        val slow = object : FakeParts() {
            override suspend fun savedSongs(): Int = awaitCancellation()
        }
        val details = gather(slow)
        assertTrue(details.notReady)
        assertEquals("unknown", details.settings.toMap()["saved songs"])
        assertNotNull(details.file)
    }

    @Test
    fun aFailingPartIsLeftOutAndSaysSo() = runTest {
        val failing = object : FakeParts() {
            override suspend fun launches(): List<LaunchFacts> = throw IOException("disk")
        }
        val details = gather(failing)
        assertTrue(details.notReady)
        assertFalse(details.text, "kind=foreground ended=active" in details.text)
        // The section is gone, heading and all: never "none reported" for
        // what was not read.
        assertFalse(details.text, "Last launches (newest last):" in details.text)
        assertTrue(details.text, "Exits (last report):" in details.text)
    }

    @Test
    fun aFileOfAnHourAgoGoesOnceGatheringStarts() = runTest {
        val into = folder.newFolder()
        val old = File(into, "octo-details-2026-11-27-0858.txt").apply {
            writeText("old")
            setLastModified(NOW - 61 * 60_000L)
        }
        val details = gather(FakeParts(), into)
        assertFalse(old.exists())
        assertEquals(listOf(details.file!!.name), into.list()!!.toList())
        assertEquals(details.text, details.file.readText())
    }

    @Test
    fun aFileThatCannotBeWrittenLeavesNone() = runTest {
        val notAFolder = folder.newFile("details")
        val details = gather(FakeParts(), notAFolder)
        assertNull(details.file)
        assertTrue(details.text.isNotEmpty())
    }

    @Test
    fun theNewestCrashIsTheOneWritten() {
        assertEquals("anr", newestCrash(10L to "note", 20L to "anr", null))
        assertEquals("native crash, signal 11 (no text trace)", newestCrash(10L to "note", null, ExitRecord(5, 11, 400, 30L, null)))
        assertNull(newestCrash(null, null, null))
    }
}
