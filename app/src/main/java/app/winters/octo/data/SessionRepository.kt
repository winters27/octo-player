package app.winters.octo.data

import app.winters.octo.connection.ConnectionChooser
import app.winters.octo.connection.ConnectionSecurity
import app.winters.octo.connection.ConnectionSettings
import app.winters.octo.connection.FolderChoice
import app.winters.octo.connection.GatewayDraft
import app.winters.octo.connection.GatewayWords
import app.winters.octo.connection.ResolvedHeaders
import app.winters.octo.connection.ServerClients
import app.winters.octo.connection.SignInWords
import app.winters.octo.connection.StoredConnection
import app.winters.octo.connection.decodeConnection
import app.winters.octo.connection.encodeConnection
import app.winters.octo.connection.fingerprint
import app.winters.octo.connection.letGo
import app.winters.octo.connection.mask
import app.winters.octo.connection.needsHttps
import app.winters.octo.connection.normalizePin
import app.winters.octo.connection.opened
import app.winters.octo.connection.pin
import app.winters.octo.connection.pinKey
import app.winters.octo.connection.resolveConnectionHeaders
import app.winters.octo.connection.sealed
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.server.PasswordChange
import app.winters.octo.server.ServerCheck
import app.winters.octo.server.Reach
import app.winters.octo.server.changeOwnPassword
import app.winters.octo.server.freshServerId
import app.winters.octo.server.passwordRefusedWords
import app.winters.octo.server.serverName
import app.winters.octo.server.OutsideMusic
import app.winters.octo.server.ReturnReads
import app.winters.octo.server.keepExtensions
import app.winters.octo.server.outsideMusicOf
import app.winters.octo.server.serverSourceId
import app.winters.octo.server.switchFailedWords
import app.winters.octo.subsonic.AuthMode
import app.winters.octo.subsonic.Credentials
import app.winters.octo.subsonic.MusicFolder
import app.winters.octo.subsonic.ScanStatus
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.gateway.GatewayKind
import app.winters.octo.subsonic.gateway.savedGatewayKind
import app.winters.octo.subsonic.gateway.savedGatewayNames
import app.winters.octo.subsonic.isPrivateHost
import app.winters.octo.subsonic.normalizeServerUrl
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

// The OpenSubsonic extension a server lists when it takes API keys.
const val API_KEY_EXTENSION = "apiKeyAuthentication"

// How long the home address gets to answer before the main one is used.
internal const val HOME_PING_SECONDS = 2L

// How long a kept server not in use gets to answer a quick look.
private const val GLANCE_SECONDS = 6L

class Session(
    val client: SubsonicClient,
    val serverType: String?,
    val serverVersion: String?,
    val isOcto: Boolean,
    val adminReachable: Boolean,
    val extensions: Set<String>,
    val connection: ConnectionSettings = ConnectionSettings(),
    // Which kept server this is: everything the phone keeps for the account
    // is kept under it.
    val id: String = "",
    // The name the listener gave it.
    val label: String = "",
) {
    // The source the library is kept under: from the main address, whichever
    // address calls go to.
    val sourceId: String get() = serverSourceId(client.primaryUrl)

    val takesApiKeys: Boolean get() = extensions.any { it.startsWith("$API_KEY_EXTENSION:") }

    // What the server does with songs it does not own (octoOutsideMusic).
    val outsideMusic: OutsideMusic get() = outsideMusicOf(extensions)

    // What the server is called: its name, else its host.
    val name: String get() = serverName(label, client.primaryUrl.toString())
}

sealed interface SessionState {
    data object Loading : SessionState
    data object SignedOut : SessionState
    class SignedIn(val session: Session) : SessionState
}

// Whose things are in use: the kept server's id, or null with none in use.
// Null too while the saved sign-in is still being read.
val SessionState.accountId: String? get() = (this as? SessionState.SignedIn)?.session?.id

// The Outside music of the server in use; an older server's (Stream and
// save, as today) while none is signed in.
val SessionState.outsideMusic: OutsideMusic get() = (this as? SessionState.SignedIn)?.session?.outsideMusic ?: OutsideMusic.Unreported

// Whether coming back to the app sends a read of the server's extensions:
// only while signed in, at most once a minute (ReturnReads). A read sent is
// stamped; a check while still signing in is not, so it never holds back
// the next.
internal fun returnReadSent(signedIn: Boolean, reads: ReturnReads, nowMs: Long): Boolean {
    if (!signedIn || !reads.due(nowMs)) return false
    reads.sent(nowMs)
    return true
}

// What the sign-in form sends. The secret is the password, or the key when
// signing in with an API key. When editing the connection, an empty secret
// keeps the saved one, and so does a header left without a value.
class SignInRequest(
    val address: String,
    val username: String,
    val secret: String,
    val authMode: AuthMode = AuthMode.Token,
    val home: String = "",
    val headers: List<HeaderDraft> = emptyList(),
    val pins: Map<String, String> = emptyMap(),
    val clientCertAlias: String? = null,
    // A name of the listener's own, or null to keep the one it has.
    val label: String? = null,
    // The sign-in page in front of the server, as the form has it.
    val gateway: GatewayDraft = GatewayDraft(),
) {
    override fun toString() = "SignInRequest(address=$address, username=$username, secret=${mask(secret)}, authMode=$authMode)"
}

// A kept server's connection, as the form starts from when editing it. No
// secret is in here: the password, key and header values stay sealed.
// `gateway` is the kind of sign-in page saved for it; the headers that make
// it up are not among `headers`.
class ConnectionDraft(
    val address: String,
    val username: String,
    val authMode: AuthMode,
    val home: String,
    val headers: List<HeaderDraft>,
    val pins: Map<String, String>,
    val clientCertAlias: String?,
    val takesApiKeys: Boolean,
    val label: String = "",
    val gateway: GatewayKind = GatewayKind.None,
)

// The library sources a kept server's address had before, once it is kept
// at `address`: the one it had before this change joins them when the new
// address is another source, and the new one is never among them, so a
// song kept under any older address still streams from this server.
internal fun formerSourceIds(before: StoredServer?, address: HttpUrl): List<String> {
    val now = serverSourceId(address)
    val old = before?.serverUrl?.toHttpUrlOrNull()?.let(::serverSourceId)
    return (before?.formerSourceIds.orEmpty() + listOfNotNull(old)).distinct().filter { it != now }
}

// A quick look at the signed-in server: how long it took to answer (null
// when it did not), and its folders scan, when it says.
class ServerLook(val answerMs: Long?, val scan: ScanStatus?)

sealed interface SignInError {
    data object BadAddress : SignInError
    data object BadHomeAddress : SignInError

    // Editing the connection in a way that needs a secret not saved yet.
    data object MissingSecret : SignInError
    class Failed(val cause: SubsonicException) : SignInError

    // The server showed a certificate the phone does not trust. The user
    // may choose to trust it, for this host only: its fingerprint is what
    // they compare, and its pin (the key's) what is kept.
    // A pin left out is the whole certificate's, the fingerprint itself.
    class Untrusted(val host: String, val fingerprint: String, val pin: String = fingerprint) : SignInError {
        constructor(host: String, leaf: X509Certificate) : this(host, leaf.fingerprint(), leaf.pin())
    }

    // Another kept server already has this address and username.
    class AlreadyKept(val name: String) : SignInError

    // The server being edited is no longer in the list.
    data object Gone : SignInError

    // The form's headers or sign-in page fields can't be used as they are;
    // `text` says why, in the words to show.
    class Problem(val text: String) : SignInError
}

// How moving to another kept server went.
sealed interface SwitchResult {
    // `from` is the server in use before, if any.
    class Done(val session: Session, val from: Session?) : SwitchResult

    // Its password is not kept here (signed out), or the server no longer
    // takes it: ask for it.
    class NeedsPassword(val server: StoredServer, val note: String? = null) : SwitchResult

    class Failed(val message: String) : SwitchResult
}

// What a start does with the server that was in use when the app closed.
internal sealed interface AtStart {
    // Its secrets can no longer be opened (a backup restored on a new
    // phone): signed out, kept in the list to sign in to again.
    data object Lost : AtStart

    // Its sign-in page password would cross the internet readable, so it
    // is never sent: kept as it is, out of use, its sign-in form asked for.
    data object NeedsHttps : AtStart

    class SignIn(val main: HttpUrl, val settings: ConnectionSettings, val secret: String) : AtStart
}

internal fun atStart(secret: String?, settings: ConnectionSettings?, main: HttpUrl?): AtStart = when {
    secret == null || settings == null || main == null -> AtStart.Lost
    needsHttps(main, settings.headers) -> AtStart.NeedsHttps
    else -> AtStart.SignIn(main, settings, secret)
}

// How the server in use reads before it is asked anything: NeedsHttps when
// its sign-in page password would cross the internet readable, which is
// never sent; null to ask it.
internal fun inUseReach(session: Session): Reach? =
    if (needsHttps(session.client.primaryUrl, session.connection.headers)) Reach.NeedsHttps else null

// What a sign-in form's keep builds on.
internal sealed interface KeepBase {
    // A server not kept yet.
    data object New : KeepBase

    // This kept server: the one the form was opened for (an edit, or
    // signing in to it again), whatever its address is now; for any other
    // form, the kept one with the same address and username.
    data class Kept(val server: StoredServer) : KeepBase

    // The server the form was opened for is no longer kept.
    data object Gone : KeepBase

    // Another kept server already has this address and username.
    data class AlreadyKept(val twin: StoredServer) : KeepBase
}

// What a keep at `address` for `username` builds on. `formFor` is the id
// of the kept server the form was opened for, null for a new sign-in or an
// add.
internal fun keepBase(formFor: String?, address: String, username: String, servers: List<StoredServer>): KeepBase {
    val base = formFor?.let { id -> servers.firstOrNull { it.id == id } ?: return KeepBase.Gone }
    val twin = servers.firstOrNull { it.serverUrl == address && it.username == username && it.id != base?.id }
    if (base != null && twin != null) return KeepBase.AlreadyKept(twin)
    return (base ?: twin)?.let(KeepBase::Kept) ?: KeepBase.New
}

// A kept server's sign-in form for the app to open by itself, with the
// words to show first, if any: the server in use at the last start that
// could not be signed in to as kept, or one a switch needs the password
// for. Each ask is its own object.
class SignInAsk(val serverId: String, val note: String?)

// The servers kept on the phone, and the one in use: signing in, adding
// another, switching between them, editing, signing out and removing. Each
// server's password, key, header values and client certificate name are
// stored only sealed.
@Singleton
class SessionRepository @Inject constructor(
    private val store: SessionStore,
    private val vault: CredentialVault,
    private val checks: ConnectionCheck,
    private val http: OkHttpClient,
    private val security: ConnectionSecurity,
    private val chooser: ConnectionChooser,
    private val clients: ServerClients,
    private val handoff: SessionHandoff,
    private val signInHook: SignInHook = SignInHook(),
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<SessionState>(SessionState.Loading)
    val state: StateFlow<SessionState> = _state

    // The server in use's Outside music, as its extensions report it.
    val outsideMusic: StateFlow<OutsideMusic> = _state.map { it.outsideMusic }.stateIn(scope, SharingStarted.Eagerly, OutsideMusic.Unreported)

    // Every kept server in order, and the one in use.
    private val _servers = MutableStateFlow(KeptServers())
    val servers: StateFlow<KeptServers> = _servers

    // A kept server's sign-in form to open by itself, until it is open.
    private val _signInAsk = MutableStateFlow<SignInAsk?>(null)
    val signInAsk: StateFlow<SignInAsk?> = _signInAsk

    // The form asked for is open.
    fun signInAsked(ask: SignInAsk) {
        _signInAsk.compareAndSet(ask, null)
    }

    // Asks for a kept server's sign-in form again ("Sign in" on its notice):
    // the shell routes it as it routes every ask.
    fun ask(ask: SignInAsk) {
        _signInAsk.value = ask
    }

    // A switch that needs the password asks for the server's sign-in form
    // itself, here, where nothing on screen can cut it short.
    private fun asked(result: SwitchResult.NeedsPassword): SwitchResult.NeedsPassword {
        _signInAsk.value = SignInAsk(result.server.id, result.note)
        return result
    }

    // A quick client for asking whether the home address answers.
    private val quick: OkHttpClient by lazy { http.newBuilder().callTimeout(HOME_PING_SECONDS, TimeUnit.SECONDS).build() }

    // Changes to the session happen one at a time.
    private val changes = Mutex()

    // The sign-in in use, kept for rebuilding the client when a setting changes.
    @Volatile private var credentials: Credentials? = null

    private val passwordChanged = MutableStateFlow(0L)

    /** Counts the password changes made here: the client signs in with the new one from then on. */
    val passwordChanges: StateFlow<Long> get() = passwordChanged

    // When the server's extensions were last read on coming back to the
    // app, and the clock that says when now is.
    private val returnReads = ReturnReads()
    internal var now: () -> Long = System::currentTimeMillis

    init {
        scope.launch {
            _state.value = changes.withLock { restore() }
            if (_state.value is SessionState.SignedIn) synchronized(returnReads) { returnReads.sent(now()) }
            rereadExtensions()
        }
    }

    // Reads the server's extensions again on coming back to the app, at most
    // once a minute, so a server whose Outside music changed is followed
    // without a restart. Only a list that changed is kept.
    fun refreshExtensions() {
        val sent = synchronized(returnReads) { returnReadSent(_state.value is SessionState.SignedIn, returnReads, now()) }
        if (sent) scope.launch { rereadExtensions() }
    }

    // What the server offers is saved at sign-in, and a server gains
    // extensions over time: an Octo signed in to before it listed its own
    // ones would never be known as Octo. So each start asks again, and keeps
    // what was saved when the server does not answer.
    private suspend fun rereadExtensions() {
        val session = (_state.value as? SessionState.SignedIn)?.session ?: return
        val read = runCatching { session.client.extensionsWithRetry() }.getOrNull()
            ?.flatMap { ext -> ext.versions.map { "${ext.name}:$it" } }?.toSet() ?: return
        val fresh = keepExtensions(session.extensions, read)
        if (fresh == session.extensions) return
        changes.withLock {
            // Only while the same session is still the one in use.
            val current = (_state.value as? SessionState.SignedIn)?.session
            if (current !== session) return@withLock
            _servers.value.find(session.id)?.let { saved ->
                _servers.value = store.update { it.replacing(saved.copy(extensions = fresh)) }
            }
            _state.value = SessionState.SignedIn(session.withExtensions(fresh))
        }
    }

    // Asks the server in use what it is again, after it changed: an update
    // brings a new version, and can bring new extensions. What it does not
    // say stays as it was.
    suspend fun refreshServerFacts() {
        val session = current ?: return
        val info = runCatching { session.client.ping() }.getOrNull() ?: return
        val read = runCatching { session.client.extensionsWithRetry() }.getOrNull()
            ?.flatMap { ext -> ext.versions.map { "${ext.name}:$it" } }?.toSet()
        val fresh = keepExtensions(session.extensions, read.orEmpty())
        changes.withLock {
            // Only while the same session is still the one in use.
            if (current !== session) return@withLock
            val type = info.type ?: session.serverType
            val version = info.serverVersion ?: session.serverVersion
            _servers.value.find(session.id)?.let { saved ->
                _servers.value = store.update { it.replacing(saved.copy(serverType = type, serverVersion = version, extensions = fresh)) }
            }
            _state.value = SessionState.SignedIn(
                Session(session.client, type, version, session.isOcto, session.adminReachable, fresh, session.connection, session.id, session.label),
            )
        }
    }

    private val current: Session? get() = (_state.value as? SessionState.SignedIn)?.session

    suspend fun signIn(address: String, username: String, password: String): SignInError? =
        signIn(SignInRequest(address, username, password))

    // Signs in and makes the server the one in use: a new server joins the
    // list, one already kept is brought up to date. Returns null on success.
    suspend fun signIn(request: SignInRequest): SignInError? = changes.withLock { keep(request, formFor = null, use = true) }

    // Keeps a server beside the others without leaving the one in use. The
    // same account again is brought up to date rather than kept twice.
    suspend fun add(request: SignInRequest): SignInError? = changes.withLock { keep(request, formFor = null, use = false) }

    // Signs in again to a kept server, which then is the one in use: the
    // same server, brought up to date with the form's details (an address
    // moved to https, say), its saved headers and sign-in page values kept
    // where the form leaves them empty.
    suspend fun signInAgain(id: String, request: SignInRequest): SignInError? = changes.withLock {
        keep(request, formFor = id, use = true)
    }

    // Changes a kept server's address, username, headers or way of signing
    // in, after signing in with the new details works. Empty secrets keep
    // the saved ones. The server in use is signed in to again.
    suspend fun edit(id: String, request: SignInRequest): SignInError? = changes.withLock {
        keep(request, formFor = id, use = id == _servers.value.active && current != null)
    }

    // Gives a kept server a name of its own; an empty one shows its host.
    suspend fun rename(id: String, label: String) = changes.withLock {
        val kept = _servers.value.find(id) ?: return@withLock
        _servers.value = store.update { it.replacing(kept.copy(label = label.trim())) }
        current?.takeIf { it.id == id }?.let { now ->
            _state.value = SessionState.SignedIn(now.relabelled(label.trim()))
        }
    }

    suspend fun setStartHidden(id: String, hidden: Boolean) = changes.withLock {
        val kept = _servers.value.find(id) ?: return@withLock
        if (kept.startHidden == hidden) return@withLock
        _servers.value = store.update { it.replacing(kept.copy(startHidden = hidden)) }
    }

    private suspend fun keep(request: SignInRequest, formFor: String?, use: Boolean): SignInError? {
        val kept = _servers.value
        val main = normalizeServerUrl(request.address) ?: return SignInError.BadAddress
        val home = if (request.home.isBlank()) null
        else (normalizeServerUrl(request.home) ?: return SignInError.BadHomeAddress).takeIf { it != main }
        val username = request.username.trim()
        val before = when (val found = keepBase(formFor, main.toString(), username, kept.servers)) {
            KeepBase.New -> null
            KeepBase.Gone -> return SignInError.Gone
            is KeepBase.AlreadyKept -> return SignInError.AlreadyKept(found.twin.name)
            is KeepBase.Kept -> found.server
        }
        val savedConnection = before?.let(::openedConnection)
        val secret = request.secret.ifEmpty { before?.let { savedSecret(it, request.authMode) } ?: return SignInError.MissingSecret }
        // The headers typed, and the sign-in page's, built from its fields
        // or kept as saved.
        val resolved = resolveConnectionHeaders(request.headers, request.gateway, savedConnection?.headers.orEmpty(), main.isHttps, isPrivateHost(main))
        val headers = when (resolved) {
            is ResolvedHeaders.Ready -> resolved.headers
            is ResolvedHeaders.Problem -> return SignInError.Problem(resolved.text)
        }
        val settings = ConnectionSettings(
            home = home,
            authMode = request.authMode,
            headers = headers,
            pins = request.pins,
            clientCertAlias = request.clientCertAlias,
            // The folder stays when only the way in changed.
            folder = savedConnection?.takeIf { before?.serverUrl == main.toString() }?.folder,
        )
        val inUse = current

        // The server is looked at through a client of its own; the shared
        // one stays with the server in use until this one is activated.
        val found = when (val checked = checks.look(main, settings, Credentials(username, secret, request.authMode))) {
            is Checked.Found -> checked
            is Checked.Refused -> return checked.error
        }
        val creds = found.creds
        val taken = kept.servers.map { it.id }.toSet() - setOfNotNull(before?.id)
        val id = when {
            before == null -> freshServerId(creds.username, main.toString(), taken)
            // Another account on the server gets its own plays and queue.
            before.username != creds.username -> freshServerId(creds.username, main.toString(), taken)
            else -> before.id
        }
        val saved = StoredServer(
            serverUrl = main.toString(),
            username = creds.username,
            passwordSealed = vault.seal(secret),
            serverType = found.info.type,
            serverVersion = found.info.serverVersion,
            // The status page is the only Octo signal for now, so the two match.
            isOcto = found.octo,
            octoAdminReachable = found.octo,
            extensions = found.extensions,
            connection = encodeConnection(settings.sealed(vault::seal)),
            id = id,
            label = request.label?.trim() ?: before?.label.orEmpty(),
            formerSourceIds = formerSourceIds(before, main),
        )
        if (!use) {
            _servers.value = store.update { now ->
                val list = if (before == null) now.servers + saved else now.servers.map { if (it.id == before.id) saved else it }
                now.copy(servers = list)
            }
            signInHook.signedIn()
            return null
        }
        // Another account in use puts its things away first.
        if (inUse != null && inUse.id != id) handoff.leave(inUse, id)
        _servers.value = store.update { now ->
            val list = if (before == null) now.servers + saved else now.servers.map { if (it.id == before.id) saved else it }
            now.copy(servers = list, active = id)
        }
        _state.value = SessionState.SignedIn(activate(main, settings, creds, saved))
        signInHook.signedIn()
        return null
    }

    // Makes another kept server the one in use, signed in with its saved
    // secret. It is asked first, with a client of its own, so one out of
    // reach leaves everything as it was; what it says about itself is kept
    // fresh. The server in use puts its things away before the new one is.
    suspend fun switchTo(id: String): SwitchResult = changes.withLock {
        val server = _servers.value.find(id) ?: return@withLock SwitchResult.Failed(SignInWords.GONE)
        val from = current
        if (from?.id == id) return@withLock SwitchResult.Done(from, null)
        if (server.signedOut || server.passwordSealed.isEmpty()) return@withLock asked(SwitchResult.NeedsPassword(server))
        val secret = vault.open(server.passwordSealed) ?: return@withLock asked(SwitchResult.NeedsPassword(server))
        val settings = openedConnection(server) ?: return@withLock asked(SwitchResult.NeedsPassword(server))
        val main = server.serverUrl.toHttpUrlOrNull()
            ?: return@withLock SwitchResult.Failed(OctoStrings.t("signin.page.address_unreadable"))
        val creds = Credentials(server.username, secret, settings.authMode)
        // A sign-in page's password that would cross the internet readable
        // is never sent: its sign-in form opens saying why.
        if (needsHttps(main, settings.headers)) return@withLock asked(SwitchResult.NeedsPassword(server, GatewayWords.NEEDS_HTTPS))
        // Asked through a client of its own, let go once it has answered.
        val own = clients.forServer(main, settings, GLANCE_SECONDS)
        val (info, extensions) = try {
            val info = try {
                reachWith(own, main, settings.home, creds).info
            } catch (e: SubsonicException) {
                if (e is SubsonicException.WrongCredentials) return@withLock asked(SwitchResult.NeedsPassword(server, passwordRefusedWords(server.name)))
                return@withLock SwitchResult.Failed(switchFailedWords(server.name, e.userMessage()))
            }
            info to runCatching { SubsonicClient(main, creds, own).extensionsWithRetry() }.getOrNull()
                ?.flatMap { ext -> ext.versions.map { "${ext.name}:$it" } }?.toSet()
        } finally {
            own.letGo()
        }
        val fresh = server.copy(
            serverType = info.type ?: server.serverType,
            serverVersion = info.serverVersion ?: server.serverVersion,
            extensions = extensions?.let { keepExtensions(server.extensions, it) } ?: server.extensions,
        )
        if (from != null) handoff.leave(from, id)
        _servers.value = store.update { it.replacing(fresh).copy(active = id) }
        val session = activate(main, settings, creds, fresh)
        _state.value = SessionState.SignedIn(session)
        signInHook.signedIn()
        SwitchResult.Done(session, from)
    }

    // How a kept server answers a quick look: the one in use through its
    // own client, any other through a client of its own, let go after. One
    // signed out of is not asked, and neither is one whose sign-in page
    // password would cross the internet readable, in use or not. A sign-in
    // page in front of it is named, never taken for a refused password.
    suspend fun check(id: String): ServerCheck {
        val server = _servers.value.find(id) ?: return ServerCheck(Reach.Unknown)
        val inUse = current?.takeIf { it.id == id }
        if (inUse != null) {
            inUseReach(inUse)?.let { return ServerCheck(it) }
            return glance(inUse.client)
        }
        if (server.signedOut || server.passwordSealed.isEmpty()) return ServerCheck(Reach.Unknown)
        val secret = vault.open(server.passwordSealed) ?: return ServerCheck(Reach.Unknown)
        val settings = openedConnection(server) ?: return ServerCheck(Reach.Unknown)
        val main = server.serverUrl.toHttpUrlOrNull() ?: return ServerCheck(Reach.Unreachable)
        if (needsHttps(main, settings.headers)) return ServerCheck(Reach.NeedsHttps)
        val own = clients.forServer(main, settings, GLANCE_SECONDS)
        return try {
            glance(SubsonicClient(main, Credentials(server.username, secret, settings.authMode), own))
        } finally {
            own.letGo()
        }
    }

    // Pings a kept server through `client` and says how it answered.
    private suspend fun glance(client: SubsonicClient): ServerCheck {
        val start = System.nanoTime()
        return try {
            client.ping()
            ServerCheck(Reach.Answers, (System.nanoTime() - start) / 1_000_000)
        } catch (e: SubsonicException) {
            ServerCheck(reachOf(e))
        }
    }

    // Signs out of the server in use: disconnecting keeps it in the list,
    // without its password.
    suspend fun signOut() = signOut(null)

    // Signs out of a kept server, the one in use when `id` is null. It stays
    // in the list without its password, so signing in again needs only that;
    // its header values stay sealed.
    suspend fun signOut(id: String?) = changes.withLock {
        val kept = _servers.value
        val server = kept.find(id ?: kept.active) ?: return@withLock
        val inUse = current?.takeIf { it.id == server.id }
        if (inUse != null) handoff.leave(inUse, null)
        _servers.value = store.update { now ->
            val out = now.replacing(server.copy(signedOut = true, passwordSealed = ""))
            if (now.active == server.id) out.copy(active = null) else out
        }
        if (inUse != null) leaveSession()
    }

    // Takes a server off the list, with its password. Its music and
    // playlists stay on the server. Answers the server removed, if it was kept.
    suspend fun remove(id: String): StoredServer? = changes.withLock {
        val server = _servers.value.find(id) ?: return@withLock null
        val inUse = current?.takeIf { it.id == id }
        if (inUse != null) handoff.leave(inUse, null)
        _servers.value = store.update { now ->
            now.copy(servers = now.servers.filterNot { it.id == id }, active = now.active.takeIf { it != id })
        }
        if (inUse != null) leaveSession()
        // With no server kept, nothing sealed is left to open.
        if (_servers.value.servers.isEmpty()) vault.forget()
        server
    }

    private fun leaveSession() {
        credentials = null
        chooser.clear()
        security.clear()
        app.winters.octo.server.ServerArtworkFetcher.clearStandIns()
        _state.value = SessionState.SignedOut
    }

    // Changes the signed-in user's password on the server. The current one is
    // checked first; on success the new one is sealed in place of the old,
    // and the client in use already signs in with it. The sign-in kept for
    // rebuilding the client takes it only while that server is still the one
    // in use (a switch may have come in meanwhile).
    // A family member's password goes through the family's own call, which
    // signs every other app and device out.
    suspend fun changePassword(current: String, new: String, family: Boolean = false): PasswordChange {
        val session = this.current ?: return PasswordChange.Failed(OctoStrings.t("signin.page.connect_first"))
        val result = changeOwnPassword(session.client, current, new, family)
        if (result != PasswordChange.Changed) return result
        changes.withLock {
            _servers.value.find(session.id)?.let { saved ->
                _servers.value = store.update { it.replacing(saved.copy(passwordSealed = vault.seal(new))) }
            }
            if (this.current?.id == session.id) credentials = credentials?.let { Credentials(it.username, new, it.mode) }
        }
        passwordChanged.value += 1
        return result
    }

    // How quickly the signed-in server answers, in milliseconds, and how its
    // folders scan stands; null for what it would not say.
    suspend fun look(): ServerLook? {
        val session = current ?: return null
        val start = System.nanoTime()
        val answered = runCatching { session.client.ping() }.isSuccess
        val ms = if (answered) (System.nanoTime() - start) / 1_000_000 else null
        val scan = runCatching { session.client.scanStatus() }.getOrNull()
        return ServerLook(ms, scan)
    }

    // The library folders on the signed-in server.
    suspend fun musicFolders(): List<MusicFolder> {
        val session = current ?: return emptyList()
        return session.client.musicFolders()
    }

    // Limits the library to one folder, or null for all of them. The caller
    // copies the library again afterwards.
    suspend fun chooseMusicFolder(folder: FolderChoice?) = changes.withLock {
        val session = current ?: return@withLock
        val creds = credentials ?: return@withLock
        val saved = _servers.value.find(session.id) ?: return@withLock
        val settings = session.connection.copy(folder = folder)
        val updated = saved.copy(connection = encodeConnection(settings.sealed(vault::seal)))
        _servers.value = store.update { it.replacing(updated) }
        _state.value = SessionState.SignedIn(activate(session.client.primaryUrl, settings, creds, updated))
    }

    // Trusts the certificate a host of the server in use showed in place of
    // the one trusted there before, for that host only, and keeps it with
    // the server's connection. Only a host that had a pin is changed, so a
    // question left over from another server changes nothing.
    suspend fun trustChangedCertificate(host: String, pin: String) = changes.withLock {
        val session = current ?: return@withLock
        val pins = session.connection.pins.mapKeys { pinKey(it.key) }
        if (pinKey(host) !in pins) return@withLock
        val saved = _servers.value.find(session.id) ?: return@withLock
        val settings = session.connection.copy(pins = pins + (pinKey(host) to normalizePin(pin)))
        val updated = saved.copy(connection = encodeConnection(settings.sealed(vault::seal)))
        _servers.value = store.update { it.replacing(updated) }
        applySecurity(session.client.primaryUrl, settings)
        _state.value = SessionState.SignedIn(
            Session(
                session.client, session.serverType, session.serverVersion, session.isOcto, session.adminReachable,
                session.extensions, settings, session.id, session.label,
            ),
        )
    }

    // A kept server's connection for the edit form, the one in use when `id`
    // is null, with no secrets in it.
    fun connectionDraft(id: String? = null): ConnectionDraft? {
        val server = _servers.value.find(id ?: current?.id) ?: return null
        val connection = openedConnection(server) ?: decodeConnection(server.connection.orEmpty())?.let { stored ->
            // Secrets that can no longer be opened are asked for again.
            ConnectionSettings(home = stored.homeUrl?.toHttpUrlOrNull(), authMode = stored.authMode, pins = stored.pins, folder = stored.folder)
        } ?: ConnectionSettings()
        // The headers that make up the saved sign-in page show in its own
        // section, not among the headers.
        val pairs = connection.headers.map { it.name to it.value }
        val gateway = savedGatewayKind(pairs)
        val hidden = savedGatewayNames(pairs, gateway)
        return ConnectionDraft(
            address = server.serverUrl.removeSuffix("/"),
            username = server.username,
            authMode = connection.authMode,
            home = connection.home?.toString()?.removeSuffix("/").orEmpty(),
            headers = connection.headers.filterNot { it.name in hidden }.map { HeaderDraft(it.name, "", saved = true) },
            pins = connection.pins,
            clientCertAlias = connection.clientCertAlias,
            takesApiKeys = server.extensions.any { it.startsWith("$API_KEY_EXTENSION:") },
            label = server.label,
            gateway = gateway,
        )
    }

    private suspend fun restore(): SessionState {
        val kept = store.read()
        _servers.value = kept
        val saved = kept.inUse ?: return SessionState.SignedOut
        val secret = vault.open(saved.passwordSealed)
        val settings = openedConnection(saved)
        val main = saved.serverUrl.toHttpUrlOrNull()
        return when (val step = atStart(secret, settings, main)) {
            // The keystore lost its key (a backup restored on a new phone):
            // the server stays in the list, to sign in to again.
            AtStart.Lost -> {
                _servers.value = store.update { now -> now.replacing(saved.copy(signedOut = true, passwordSealed = "")).copy(active = null) }
                SessionState.SignedOut
            }
            // Its sign-in page password would cross the internet readable,
            // so it is never sent: the server stays as kept, out of use, and
            // its sign-in form opens saying why.
            AtStart.NeedsHttps -> {
                _servers.value = store.update { it.copy(active = null) }
                _signInAsk.value = SignInAsk(saved.id, GatewayWords.NEEDS_HTTPS)
                SessionState.SignedOut
            }
            is AtStart.SignIn -> {
                applySecurity(step.main, step.settings)
                SessionState.SignedIn(activate(step.main, step.settings, Credentials(saved.username, step.secret, step.settings.authMode), saved))
            }
        }
    }

    // Makes a signed-in session: the network set up for the server, the
    // address chooser started, and a client whose calls follow it.
    private suspend fun activate(main: HttpUrl, settings: ConnectionSettings, creds: Credentials, saved: StoredServer): Session {
        applySecurity(main, settings)
        credentials = creds
        chooser.use(main, settings.home) { url -> answersAt(url, creds) }
        val client = SubsonicClient(main, creds, http, musicFolderId = settings.folder?.id, route = { chooser.activeUrl(main) })
        return Session(
            client,
            saved.serverType,
            saved.serverVersion,
            saved.isOcto,
            saved.octoAdminReachable,
            saved.extensions,
            settings,
            id = saved.id,
            label = saved.label,
        )
    }

    private fun Session.relabelled(label: String) =
        Session(client, serverType, serverVersion, isOcto, adminReachable, extensions, connection, id, label)

    private fun Session.withExtensions(fresh: Set<String>) =
        Session(client, serverType, serverVersion, isOcto, adminReachable, fresh, connection, id, label)

    private suspend fun applySecurity(main: HttpUrl, settings: ConnectionSettings) {
        security.configure(main, settings)
        // Open connections were made under the old trust; start fresh. Closing
        // an HTTPS connection sends its goodbye over the network, which Android
        // refuses on the main thread, so it happens on the IO threads.
        withContext(Dispatchers.IO) { http.connectionPool.evictAll() }
    }

    // A kept server's connection with its secrets opened, or null when one
    // can no longer be opened.
    private fun openedConnection(server: StoredServer): ConnectionSettings? {
        val stored = server.connection?.let { decodeConnection(it) } ?: StoredConnection()
        return stored.opened(vault::open)
    }

    // A kept server's saved secret, when it fits the way of signing in
    // asked for: a saved password serves token or legacy sign-in, a saved
    // key only a key.
    private fun savedSecret(server: StoredServer, mode: AuthMode): String? {
        if (server.passwordSealed.isEmpty()) return null
        val stored = server.connection?.let { decodeConnection(it) } ?: StoredConnection()
        val sameKind = (stored.authMode == AuthMode.ApiKey) == (mode == AuthMode.ApiKey)
        return if (sameKind) vault.open(server.passwordSealed) else null
    }

    // Whether the home address answers like the server does.
    private suspend fun answersAt(url: HttpUrl, creds: Credentials): Boolean = try {
        SubsonicClient(url, creds, quick).ping()
        true
    } catch (e: SubsonicException) {
        // An error from the server itself still means it is there.
        e !is SubsonicException.Unreachable && e !is SubsonicException.NotSubsonic
    }
}
