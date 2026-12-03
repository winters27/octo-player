package app.winters.octo.diagnostics.crash

import app.winters.octo.diagnostics.ScrubConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportsTest {
    @Test
    fun aTitleDropsThePlaceTypeThenThePlaceThenCutsAtAWord() {
        assertEquals("Android 1.14.0: NullPointerException in MixAudioOutput.ringAt", CrashTitle.make("Android", "1.14.0", "NullPointerException", "MixAudioOutput.ringAt"))
        assertEquals("Android 1.14.0: X", CrashTitle.make("Android", "1.14.0", "X", ""))
        assertEquals("Android 1.14.0: X in Y.z (kept running)", CrashTitle.make("Android", "1.14.0", "X", "Y.z", keptRunning = true))
        val problem = "P".repeat(70)
        val place = "T".repeat(30) + ".method"
        assertEquals("Android 1.14.0: $problem in method", CrashTitle.make("Android", "1.14.0", problem, place, "method"))
        val words = "word ".repeat(22).trim()
        val cut = CrashTitle.make("Android", "1.14.0", words, "A.b", "b")
        assertTrue(cut.length <= 120)
        assertTrue(!cut.endsWith(" "))
        assertTrue(cut.startsWith("Android 1.14.0: word word"))
        val kept = CrashTitle.make("Android", "1.14.0", words, "A.b", "b", keptRunning = true)
        assertTrue(kept.length <= 120)
        assertTrue(kept.endsWith(" (kept running)"))
    }

    private val facts = CrashFacts(
        platform = "android",
        os = null,
        kind = "error",
        installId = "install-1",
        itemKey = "crash-1700000000000.txt",
        appVersion = "1.14.0 beta",
        build = "11 40",
        system = "Pixel\n8 at https://music.example.com/x",
        happenedAtMs = 1_796_299_200_000,
        signature = "a1b2c3d4e5f60718",
        problem = "IllegalStateException",
        place = "Mixer.run",
        placeShort = "run",
        message = "brandon_w said no at music.example.com",
        top = listOf("java.lang.IllegalStateException", "at a.b.C.m(C.kt:1)\nsecond"),
        details = "details text",
    )

    private val config = ScrubConfig(needles = listOf("user:brandon_w", "server:music.example.com"))

    @Test
    fun aReportIsMadeFromFactsWithEachFieldCleanedAndCut() {
        val report = CrashReports.make(facts, config)
        assertEquals(CrashIds.reportId("install-1", "crash-1700000000000.txt"), report.id)
        assertEquals("1.14.0_beta", report.appVersion)
        assertEquals("11_40", report.build)
        assertEquals("Pixel 8 at <address>", report.system)
        assertEquals("<user> said no at <server>", report.message)
        assertEquals(listOf("java.lang.IllegalStateException", "at a.b.C.m(C.kt:1) second"), report.top)
        assertEquals("Android 1.14.0_beta: IllegalStateException in Mixer.run (kept running)", report.title)
        assertEquals("2026-12-03T12:00:00Z", report.happenedAt)
        assertEquals("details text", report.details)
        assertEquals(1, report.schema)
    }

    @Test
    fun aBlankOrEmptiedMessageIsNull() {
        assertNull(CrashReports.make(facts.copy(message = "  \n "), config).message)
        assertNull(CrashReports.make(facts.copy(message = null), config).message)
    }

    @Test
    fun theDetailsAreCutToFourHundredThousandBytesAndTheMessageToAThousandUnits() {
        val report = CrashReports.make(facts.copy(details = "x".repeat(400_001), message = "word ".repeat(400)), config)
        assertEquals(400_000, Cuts.utf8Size(report.details))
        assertTrue(report.message!!.length <= 1_000)
        assertEquals(24, CrashReports.make(facts.copy(top = List(40) { "line $it" }), config).top.size)
    }

    @Test
    fun aReportRoundTripsThroughItsJson() {
        val report = CrashReports.make(facts, config)
        val record = CrashRecord(report = report, serverId = "s1", state = CrashState.Waiting, storedAt = 5)
        val text = CrashJson.encode(record)
        assertTrue(text.contains("\"state\":\"waiting\""))
        assertEquals(record, CrashJson.decodeRecord(text))
        assertNotNull(CrashJson.decodeRecord(text.replace("}", ",\"future\":1}")))
        assertNull(CrashJson.decodeRecord("not json"))
        assertTrue(CrashJson.encode(report).contains("\"schema\":1"))
    }
}
