package app.winters.octo.desktop.system

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.window.DefaultWindowExceptionHandlerFactory
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import app.winters.octo.desktop.audio.EnginePanic
import app.winters.octo.desktop.server.Accounts
import app.winters.octo.desktop.server.computerName
import app.winters.octo.desktop.server.deviceId
import app.winters.octo.desktop.settings.DesktopOs
import app.winters.octo.desktop.settings.SettingsStore
import app.winters.octo.diagnostics.ScrubNeedles
import app.winters.octo.diagnostics.crash.CrashReportStore
import app.winters.octo.diagnostics.crash.CrashSend
import app.winters.octo.diagnostics.crash.CrashTransport
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

// Every `application {` provides Octo's recorder to its windows through this.
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CrashWindowRoot(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalWindowExceptionHandlerFactory provides CrashNote.windowFactory(DefaultWindowExceptionHandlerFactory),
        content = content,
    )
}

// Where Main reaches the runtime from the recorder's callback and the
// engine's reader before the app exists.
object CrashHooks {
    @Volatile var runtime: DesktopCrashRuntime? = null
}

class DesktopCrashRuntime(
    val store: CrashReportStore,
    private val collector: DesktopCrashCollector,
    private val send: CrashSend,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val delayMs: Long = SEND_DELAY_MS,
) {
    companion object {
        const val SEND_DELAY_MS = 10_000L
    }

    private val pending = AtomicBoolean(false)

    // At start: collect what the last run left, and send.
    fun start() = schedule(0)

    // A JVM note was written, or the engine's count rose.
    fun noteArrived() = schedule(delayMs)

    // A sign-in finished: reports waiting for one go out.
    fun signedIn() {
        scope.launch(io) {
            runCatching { send.onSignIn() }
            runCatching { send.pass() }
        }
    }

    private fun schedule(wait: Long) {
        if (!pending.compareAndSet(false, true)) return
        scope.launch(io) {
            if (wait > 0) delay(wait)
            pending.set(false)
            cycle()
        }
    }

    suspend fun cycle() {
        runCatching { collector.run() }
        runCatching { send.pass() }
    }

    suspend fun sendNow(id: String) {
        runCatching { send.sendNow(id) }
    }

    // The watchdog: one daemon thread, its post going to the event thread.
    fun startWatchdog(): Thread {
        val eventThread = java.util.concurrent.atomic.AtomicReference<Thread?>(null)
        SwingUtilities.invokeLater { eventThread.set(Thread.currentThread()) }
        val dog = EventWatchdog(
            post = { SwingUtilities.invokeLater(it) },
            stackOf = { eventThread.get()?.stackTrace },
            nowMs = System::currentTimeMillis,
            onFreeze = { stack -> eventThread.get()?.let { CrashNote.recordFreeze(it, stack) } },
            engineReader = EnginePanic::written,
            onEngine = { noteArrived() },
        )
        return dog.start()
    }
}

// The values a report is scrubbed by, from what Octo holds now and the
// servers and users removed within 30 days.
fun crashNeedles(settings: SettingsStore, logs: File, os: DesktopOs, now: Long): ScrubNeedles {
    val servers = settings.current.servers
    val currentServers = servers.flatMap {
        listOfNotNull(hostOf(it.address), it.home?.let(::hostOf), it.label)
    }
    val removed = CrashNeedles.load(logs, now)
    val removedServers = removed.mapNotNull { entry ->
        when {
            entry.startsWith(CrashNeedles.SERVER_PREFIX) -> entry.removePrefix(CrashNeedles.SERVER_PREFIX)
            entry.startsWith(CrashNeedles.USER_PREFIX) -> null
            else -> entry
        }
    }
    val removedUsers = removed.mapNotNull { entry ->
        when {
            entry.startsWith(CrashNeedles.USER_PREFIX) -> entry.removePrefix(CrashNeedles.USER_PREFIX)
            entry.startsWith(CrashNeedles.SERVER_PREFIX) -> null
            else -> entry
        }
    }
    return ScrubNeedles(
        servers = (currentServers + removedServers).filter { it.isNotBlank() }.distinct(),
        users = (servers.map { it.username } + removedUsers).filter { it.isNotBlank() }.distinct(),
        packageName = "app.winters.octo",
        folders = listOf(System.getProperty("user.home").orEmpty(), System.getProperty("java.io.tmpdir").orEmpty()),
        devices = emptyList(),
        computers = listOf(computerName()),
    )
}

private fun hostOf(address: String): String = runCatching { java.net.URI(address).host }.getOrNull().orEmpty()

fun desktopCrashRuntime(settings: SettingsStore, accounts: Accounts, os: DesktopOs, scope: CoroutineScope, logs: File): DesktopCrashRuntime {
    val clock = System::currentTimeMillis
    val store = CrashReportStore.at(logs, clock)
    val startMs = ProcessHandle.current().info().startInstant().map { it.toEpochMilli() }.orElse(clock())
    val collector = DesktopCrashCollector(
        logs = logs,
        store = store,
        clock = clock,
        processStartMs = startMs,
        installId = { deviceId(settings) },
        serverId = { settings.current.activeServer ?: settings.current.servers.firstOrNull()?.id },
        facts = accounts::crashFacts,
        switchOn = { settings.current.crash.send },
        needles = { crashNeedles(settings, logs, os, clock()) },
        os = os,
        hsErrFolders = {
            listOfNotNull(
                System.getProperty("user.dir"),
                System.getProperty("java.io.tmpdir"),
                System.getProperty("user.home"),
                System.getProperty(APP_RESOURCES_PROPERTY)?.let { File(it).parentFile?.parent },
            ).map(::File)
        },
    )
    val send = CrashSend(store, DesktopCrashClients(accounts), CrashTransport, accounts::crashFacts, { settings.current.crash.send }, clock)
    return DesktopCrashRuntime(store, collector, send, scope)
}
