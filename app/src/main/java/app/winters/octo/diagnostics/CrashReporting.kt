package app.winters.octo.diagnostics

import android.content.Context
import android.os.Build
import app.winters.octo.BuildConfig
import app.winters.octo.connection.DeviceIds
import app.winters.octo.connection.ServerClients
import app.winters.octo.connection.modelName
import app.winters.octo.data.CredentialVault
import app.winters.octo.data.KeptServers
import app.winters.octo.data.SessionStore
import app.winters.octo.data.SignInHook
import app.winters.octo.diagnostics.crash.CrashRecord
import app.winters.octo.diagnostics.crash.CrashReportStore
import app.winters.octo.diagnostics.crash.CrashRules
import app.winters.octo.diagnostics.crash.CrashSend
import app.winters.octo.diagnostics.crash.CrashState
import app.winters.octo.diagnostics.crash.CrashTransport
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// How long after the process starts reports are first sent, when no frame
// has been drawn by then.
const val CRASH_SEND_AFTER_MS = 2_000L

// How many memory log lines a report's details are cut from.
const val CRASH_LOG_LINES_READ = 5_000

// The states a person may send from by hand.
private val MANUAL_STATES = setOf(CrashState.Kept, CrashState.GaveUp, CrashState.Refused, CrashState.Waiting)

@Singleton
class CrashReporting @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessionStore: SessionStore,
    private val devices: DeviceIds,
    vault: CredentialVault,
    clients: ServerClients,
    private val settings: CrashSettings,
    private val hook: SignInHook,
) {
    private val logs = logsDir(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var snapshot = KeptServers()

    @Volatile
    private var switch = true

    val store: CrashReportStore get() = CrashReportStore.at(logs)

    val switchOn: Flow<Boolean> = settings.sendReports

    private val send = CrashSend(
        store,
        AndroidCrashClients({ snapshot }, vault, clients),
        CrashTransport,
        { id -> serverFactsOf(snapshot.find(id)) },
        { switch },
    )

    private val collector = CrashCollector(env(), store)

    private fun env() = CollectorEnv(
        logs = logs,
        clock = System::currentTimeMillis,
        processStartMs = System.currentTimeMillis() - sinceProcessStart(),
        sdk = Build.VERSION.SDK_INT,
        installId = { devices.current().id },
        servers = { sessionStore.read() },
        removed = { RemovedNeedles.at(logs).current() },
        deviceName = { devices.current().name },
        model = { modelName(Build.MANUFACTURER, Build.MODEL) },
        appId = BuildConfig.APPLICATION_ID,
        switchOn = { settings.current() },
        exits = { ExitKinds.items(context, it) },
        thisSystem = thisSystemText(),
        logLines = { RollingLog(logs).lastLines(CRASH_LOG_LINES_READ) },
        note = { event, count -> DiagnosticsLog.current?.collector(event, count) },
    )

    // Starts the collector and the sender. Called once, after the memory log
    // has begun, whether or not an upgrade is waiting for space.
    fun start() {
        hook.listener = {
            scope.launch {
                refresh()
                send.onSignIn()
                sendPass()
            }
        }
        DiagnosticsLog.current?.onFirstFrame = { scope.launch { sendPass() } }
        scope.launch {
            collector.run()
            sendPass()
        }
        scope.launch {
            delay((CRASH_SEND_AFTER_MS - sinceProcessStart()).coerceAtLeast(0L))
            sendPass()
        }
    }

    private suspend fun refresh() {
        snapshot = sessionStore.read()
        switch = settings.current()
    }

    private suspend fun sendPass() {
        try {
            refresh()
            send.pass()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Unit
        }
    }

    // The stored reports, newest first.
    suspend fun reports(): List<CrashRecord> = withContext(Dispatchers.IO) { store.list() }

    // The stored servers as the screen should name them.
    suspend fun servers(): KeptServers {
        refresh()
        return snapshot
    }

    // The person's own "Send to <server>"; the state it ends in, or null.
    suspend fun sendNow(id: String): CrashState? {
        refresh()
        return withContext(Dispatchers.IO) { send.sendNow(id) }
    }

    suspend fun remove(id: String): Boolean = withContext(Dispatchers.IO) { store.remove(id) }

    suspend fun setSwitch(on: Boolean) {
        settings.set(on)
        switch = on
        if (on) scope.launch { sendPass() }
    }

    // Whether "Send to <server>" shows for a report: its server qualifies now,
    // the switch is on, and it is waiting, kept, given up on or refused.
    fun canSend(record: CrashRecord): Boolean =
        record.state in MANUAL_STATES && record.serverId != null &&
            !CrashRules.kept(serverFactsOf(snapshot.find(record.serverId)), switch)
}
