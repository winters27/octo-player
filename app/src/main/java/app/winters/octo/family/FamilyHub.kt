package app.winters.octo.family

import androidx.compose.runtime.snapshotFlow
import app.winters.octo.catalog.ArtworkRef
import app.winters.octo.data.outsideMusic
import app.winters.octo.server.OutsideMusic
import app.winters.octo.subsonic.parseFamilyLink
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import app.winters.octo.subsonic.FamilyLink
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.winters.octo.catalog.FIND_PREFIX
import app.winters.octo.catalog.isFind
import app.winters.octo.connection.failureSaid
import app.winters.octo.data.Session
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.server.sourceId
import app.winters.octo.data.SessionRepository
import app.winters.octo.data.SessionState
import app.winters.octo.data.accountId
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.OCTO_FAMILY
import app.winters.octo.subsonic.RequestQuality
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.removeFromMyLibrary
import app.winters.octo.ui.common.Feedback
import app.winters.octo.ui.family.FamilyModel
import app.winters.octo.ui.family.OutsideActions
import app.winters.octo.ui.family.offersRemoveFromMyLibrary
import app.winters.octo.ui.family.outsideActions
import app.winters.octo.ui.family.upgradeAllowed
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

// Whether a session's server has Family on.
val Session.family: Boolean get() = "$OCTO_FAMILY:1" in extensions

// What the app was opened for from outside: the Family screen (a notice
// tapped), or a family link (an invite, or a sign-in from another device).
sealed interface FamilyOpen {
    data object Family : FamilyOpen
    data class Join(val link: FamilyLink) : FamilyOpen
}

// A song found online to ask a copy of, for the request sheet.
data class CopyAsk(val id: String, val title: String)

// Family for the server in use: the shared model the Family screen shows,
// the account's abilities that song menus and offline copies follow, and
// the request sheet that is open. Started with the app; another account in
// use starts it over.
@Singleton
class FamilyHub @Inject constructor(
    @ApplicationContext private val context: Context,
    private val sessions: SessionRepository,
    private val notices: FamilyNoticeStore,
    private val feedback: Feedback,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun session(): Session? = (sessions.state.value as? SessionState.SignedIn)?.session

    val model = FamilyModel(
        client = { session()?.client },
        supported = { session()?.family == true },
        scope = scope,
        answered = { request -> scope.launch { notices.alreadyTold(session()?.id.orEmpty(), request) } },
        account = { session()?.id },
    )

    val startHidden: StateFlow<Boolean> = combine(sessions.state, sessions.servers) { state, kept ->
        val id = (state as? SessionState.SignedIn)?.session?.id
        kept.find(id)?.startHidden == true
    }.stateIn(scope, SharingStarted.Eagerly, false)

    fun hideStart() {
        val id = session()?.id ?: return
        scope.launch { sessions.setStartHidden(id, true) }
    }

    fun leaveRemovesDownloads(): Boolean {
        val gone = sessions.servers.value.find(session()?.id) ?: return false
        return sessions.servers.value.servers.none { it.id != gone.id && it.sourceId == gone.sourceId }
    }

    private val _opens = MutableStateFlow<FamilyOpen?>(null)

    // Waiting to be opened by the app's screens, once.
    val opens: StateFlow<FamilyOpen?> = _opens

    fun open(what: FamilyOpen) {
        _opens.value = what
    }

    fun opened() {
        _opens.value = null
    }

    // The clipboard text last offered, so the same link is offered once.
    private var offered: String? = null

    // A family link on the clipboard when the app comes to the front is
    // offered once, with a way to use it.
    fun offerClipboard(text: String?) {
        val clip = text?.trim()?.takeIf(String::isNotEmpty) ?: return
        if (clip == offered) return
        val link = parseFamilyLink(clip) ?: return
        offered = clip
        val words = if (link is app.winters.octo.subsonic.FamilyInviteLink) OctoStrings.t("family.page.clip_invite") else OctoStrings.t("family.page.clip_signin")
        feedback.show(words, OctoStrings.t("family.page.use_it"), { open(FamilyOpen.Join(link)) })
    }

    // The address of the server in use, as people read it.
    fun serverAddress(): String? = session()?.client?.primaryUrl?.toString()?.removeSuffix("/")

    // A cover by its id on the server in use, for a request's row.
    fun coverRef(coverId: String?): String? {
        val id = coverId?.takeIf(String::isNotEmpty) ?: return null
        val source = session()?.sourceId ?: return null
        return ArtworkRef.Server(source, id, online = id.startsWith("ext-")).encode()
    }

    // The song the request sheet is open for, or null while it is shut.
    var asking by mutableStateOf<CopyAsk?>(null)
        private set

    // Outside songs saved here, shown before the server's lists catch up.
    var savedHere by mutableStateOf<Set<String>>(emptySet())
        private set

    fun start() {
        scope.launch {
            sessions.state.filter { it !is SessionState.Loading }.map { it.accountId }.distinctUntilChanged().collect {
                model.forget()
                savedHere = emptySet()
                asking = null
                // Requests are checked in the background only for a server
                // with Family on.
                if (session()?.family == true) FamilyNoticeWorker.schedule(context) else FamilyNoticeWorker.cancel(context)
                model.plan()
            }
        }
    }

    val me: FamilyMe? get() = model.me

    // Whether the signed-in account may ask the server for higher quality
    // copies: its Family plan permits it, and the server saves songs.
    val canUpgrade: StateFlow<Boolean> = combine(sessions.state, model.meFlow) { state, me ->
        val familyOn = (state as? SessionState.SignedIn)?.session?.family == true
        upgradeAllowed(if (familyOn) me else null, state.outsideMusic)
    }.stateIn(scope, SharingStarted.Eagerly, true)

    // The abilities, read now if they are not yet, for code that must
    // follow them (offline copies). Null without a family.
    suspend fun plan(): FamilyMe? = model.plan()

    // The server in use's Outside music.
    val mode: StateFlow<OutsideMusic> = sessions.outsideMusic

    // What a song found online offers this account: its family plan (with
    // Family on) under the server's Outside music.
    val outside: StateFlow<OutsideActions> = combine(sessions.state, model.meFlow) { state, me ->
        val familyOn = (state as? SessionState.SignedIn)?.session?.family == true
        outsideActions(if (familyOn) me else null, state.outsideMusic)
    }.stateIn(scope, SharingStarted.Eagerly, outsideActions(null, OutsideMusic.Unreported))

    // The songs found online saved to Family's Saved, by find id, as that
    // changes: saved here, or on the server's list.
    val savedIds: Flow<Set<String>> = snapshotFlow { savedHere + model.saved.songs.map { FIND_PREFIX + it.id } }

    val removesFromMine: Boolean get() = session()?.family == true && offersRemoveFromMyLibrary(model.me)

    fun ask(trackId: String, title: String) {
        if (model.me == null) return
        asking = CopyAsk(trackId.removePrefix(FIND_PREFIX), title)
    }

    fun closeSheet() {
        asking = null
    }

    fun isSaved(trackId: String): Boolean = trackId in savedHere || model.saved.songs.any { it.id == trackId.removePrefix(FIND_PREFIX) }

    // Saves a song found online, or takes it off Saved: it plays from the
    // internet, and a copy can be asked for from Family.
    fun toggleSaved(trackId: String, title: String) {
        if (!isFind(trackId)) return
        val client = session()?.client ?: return
        val saving = !isSaved(trackId)
        scope.launch {
            try {
                if (saving) client.star(listOf(trackId.removePrefix(FIND_PREFIX))) else client.unstar(listOf(trackId.removePrefix(FIND_PREFIX)))
                savedHere = if (saving) savedHere + trackId else savedHere - trackId
                feedback.show(if (saving) OctoStrings.t("family.page.saved_song", "title" to title) else OctoStrings.t("family.page.unsaved_song", "title" to title))
            } catch (e: SubsonicException) {
                feedback.show(failureSaid(e, ::unreachable) { OctoStrings.t("family.page.not_saved") }.text())
            }
            model.refresh()
        }
    }

    // Sends the request from the sheet, and says what became of it.
    fun request(ask: CopyAsk, quality: RequestQuality) {
        asking = null
        scope.launch {
            model.request(ask.id, quality)
            model.said?.let { feedback.show(it) }
        }
    }

    // Takes library songs out of this member's own library.
    fun removeFromMyLibrary(serverId: String, title: String) {
        val client = session()?.client ?: return
        scope.launch {
            try {
                client.removeFromMyLibrary(serverId)
                feedback.done(OctoStrings.t("family.library.removed", "title" to title))
            } catch (e: SubsonicException) {
                feedback.show(failureSaid(e, ::unreachable) { OctoStrings.t("family.page.kept_song", "title" to title) }.text())
            }
        }
    }
}

private fun unreachable(): String = OctoStrings.t("family.unreachable")
