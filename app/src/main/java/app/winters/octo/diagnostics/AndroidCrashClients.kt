package app.winters.octo.diagnostics

import app.winters.octo.connection.ServerClients
import app.winters.octo.connection.StoredConnection
import app.winters.octo.connection.decodeConnection
import app.winters.octo.connection.letGo
import app.winters.octo.connection.needsHttps
import app.winters.octo.connection.opened
import app.winters.octo.data.CredentialVault
import app.winters.octo.data.KeptServers
import app.winters.octo.data.StoredServer
import app.winters.octo.diagnostics.crash.ClientOpen
import app.winters.octo.diagnostics.crash.CrashClient
import app.winters.octo.diagnostics.crash.CrashClients
import app.winters.octo.diagnostics.crash.CrashRules
import app.winters.octo.diagnostics.crash.ServerFacts
import app.winters.octo.diagnostics.crash.isOctoServer
import app.winters.octo.subsonic.AuthMode
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.SubsonicClient
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

// What the keep-or-send rule reads about a stored server, from the stored
// list alone: its name, whether it is signed in, whether that sign-in is an
// API key, and whether it is Octo by the shared rule.
fun serverFactsOf(server: StoredServer?): ServerFacts? = server?.let {
    ServerFacts(
        label = it.name,
        signedIn = !it.signedOut && it.passwordSealed.isNotEmpty(),
        apiKey = it.connection?.let(::decodeConnection)?.authMode == AuthMode.ApiKey,
        octo = isOctoServer(it.isOcto, it.serverType, it.extensions),
    )
}

// Whether the "Send crash reports" switch shows: the server in use passes the
// same rule that decides whether a report is kept on the phone.
fun crashSwitchShown(kept: KeptServers): Boolean =
    serverFactsOf(kept.inUse)?.let { !CrashRules.kept(it, switchOn = true) } ?: false

private const val CALL_SECONDS = 60L
private const val CONNECT_SECONDS = 10L

class AndroidCrashClients(
    private val servers: () -> KeptServers,
    private val vault: CredentialVault,
    private val clients: ServerClients,
) : CrashClients {
    override suspend fun open(serverId: String): ClientOpen = withContext(Dispatchers.IO) {
        val server = servers().find(serverId) ?: return@withContext ClientOpen.NoPassword
        if (server.signedOut || server.passwordSealed.isEmpty()) return@withContext ClientOpen.NoPassword
        val secret = vault.open(server.passwordSealed) ?: return@withContext ClientOpen.NoPassword
        val stored = server.connection?.let(::decodeConnection) ?: StoredConnection()
        val settings = stored.opened(vault::open) ?: return@withContext ClientOpen.NoPassword
        val main = server.serverUrl.toHttpUrlOrNull() ?: return@withContext ClientOpen.NoPassword
        if (needsHttps(main, settings.headers)) return@withContext ClientOpen.NeedsHttps
        val own = clients.forServer(main, settings, CALL_SECONDS).newBuilder()
            .connectTimeout(CONNECT_SECONDS, TimeUnit.SECONDS)
            .followRedirects(false)
            .build()
        val subsonic = SubsonicClient(main, Credentials(server.username, secret, settings.authMode), own)
        ClientOpen.Ready(Opened(main, settings.home, own, subsonic))
    }

    // A client for one send pass: signs with the stored sign-in and lets go of
    // its threads and connections when the pass is done.
    private class Opened(
        override val main: HttpUrl,
        override val home: HttpUrl?,
        override val http: OkHttpClient,
        private val subsonic: SubsonicClient,
    ) : CrashClient {
        override fun sign(url: HttpUrl): HttpUrl = subsonic.signed(url)

        override fun letGo() {
            runBlocking(Dispatchers.IO) { http.letGo() }
        }
    }
}
