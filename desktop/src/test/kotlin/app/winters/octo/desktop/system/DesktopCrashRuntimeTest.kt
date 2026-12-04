package app.winters.octo.desktop.system

import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.diagnostics.ScrubNeedles
import app.winters.octo.diagnostics.crash.ClientOpen
import app.winters.octo.diagnostics.crash.CrashClient
import app.winters.octo.diagnostics.crash.CrashClients
import app.winters.octo.diagnostics.crash.CrashPoster
import app.winters.octo.diagnostics.crash.CrashReportStore
import app.winters.octo.diagnostics.crash.CrashSend
import app.winters.octo.diagnostics.crash.ServerFacts
import app.winters.octo.subsonic.CrashAnswer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class DesktopCrashRuntimeTest {
    private val posted = ArrayList<String>()

    private val clients = CrashClients {
        ClientOpen.Ready(
            object : CrashClient {
                override val main: HttpUrl = "https://octo.example/".toHttpUrl()
                override val home: HttpUrl? = null
                override val http: OkHttpClient = OkHttpClient()
                override fun sign(url: HttpUrl) = url
                override fun letGo() {}
            },
        )
    }
    private val poster = CrashPoster { _, json -> posted += json; CrashAnswer(200, """{"stored":true}""", null, null) }

    private fun runtime(logs: File, scope: TestScope): DesktopCrashRuntime {
        val store = CrashReportStore.at(logs, { 5_000L })
        val facts = { _: String -> ServerFacts("home", signedIn = true, apiKey = false, octo = true) }
        val collector = DesktopCrashCollector(
            logs, store, { 5_000L }, 1_000L, { "i" }, { "s1" }, facts, { true },
            { ScrubNeedles(emptyList(), emptyList(), "app.winters.octo") }, DesktopOs.Windows, { emptyList() }, MemoryLog(logs), { true },
        )
        val io = StandardTestDispatcher(scope.testScheduler)
        val send = CrashSend(store, clients, poster, facts, { true }, { 5_000L }, io)
        return DesktopCrashRuntime(store, collector, send, scope, io = io, delayMs = 10_000)
    }

    private fun engineNote(logs: File) {
        val dir = File(logs, CrashNote.FOLDER).apply { mkdirs() }
        File(dir, "engine-panic-4000-0.txt").writeText(
            "OCTO-ENGINE-PANIC 1\nversion=1.14.0\nbuild=312\nos=Windows\nzone=${ZoneId.systemDefault().id}\nthread=deck\nlocation=audio-engine/src/deck.rs:1:1\n" +
                "pid=1\nprocess_start_ms=1000\nat_ms=4000\nmessage=boom\nbacktrace:\n   0: std::sys::backtrace::__rust_end_short_backtrace\n   1: octo_audio::deck::Worker::parse\n",
        )
    }

    @Test
    fun anEnginePanicIsSentWithinTheSetDelay() = runTest {
        val logs = Files.createTempDirectory("octo-runtime").toFile()
        try {
            engineNote(logs)
            val r = runtime(logs, this)
            r.noteArrived()
            advanceTimeBy(9_000)
            runCurrent()
            assertEquals(0, posted.size)
            advanceTimeBy(1_500)
            runCurrent()
            assertEquals(1, posted.size)
        } finally {
            logs.deleteRecursively()
        }
    }

    @Test
    fun aSignInSendsWhatWaited() = runTest {
        val logs = Files.createTempDirectory("octo-runtime").toFile()
        try {
            engineNote(logs)
            val r = runtime(logs, this)
            r.cycle()
            val before = posted.size
            r.signedIn()
            runCurrent()
            assertEquals(before, posted.size)
        } finally {
            logs.deleteRecursively()
        }
    }
}
