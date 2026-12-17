package app.winters.octo.ui.family

import app.winters.octo.connection.Said
import app.winters.octo.connection.failureSaid
import app.winters.octo.connection.said
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.setFamilyDeviceQuality
import app.winters.octo.subsonic.setFamilyQuality
import app.winters.octo.subsonic.StreamQuality
import app.winters.octo.subsonic.DeviceQualityMode
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.winters.octo.subsonic.Album
import app.winters.octo.subsonic.FamilyDevice
import app.winters.octo.subsonic.FamilyInfo
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.FamilyPreset
import app.winters.octo.subsonic.FamilyWeb
import app.winters.octo.subsonic.FamilyRequest
import app.winters.octo.subsonic.FamilyRequestState
import app.winters.octo.subsonic.MemberFiles
import app.winters.octo.subsonic.Removal
import app.winters.octo.subsonic.RequestQuality
import app.winters.octo.subsonic.Song
import app.winters.octo.subsonic.SubsonicClient
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.alreadyLeft
import app.winters.octo.subsonic.cancelFamilyRequest
import app.winters.octo.subsonic.decideFamilyRequest
import app.winters.octo.subsonic.family
import app.winters.octo.subsonic.FamilyLogin
import app.winters.octo.subsonic.familyLogin
import app.winters.octo.subsonic.forgetFamilyDevice
import app.winters.octo.subsonic.familyDevices
import app.winters.octo.subsonic.familyRequests
import app.winters.octo.subsonic.removeFromMyLibrary
import app.winters.octo.subsonic.requestCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// The outside songs and albums the account saved: hearted songs found
// online, kept as links that play from the source.
data class SavedOutside(val songs: List<Song> = emptyList(), val albums: List<Album> = emptyList()) {
    val isEmpty: Boolean get() = songs.isEmpty() && albums.isEmpty()
}

// The parts of the Family view, in the order they show: a manager's
// waiting requests and members first, then what every member sees, with
// Your login and Leave last.
enum class FamilySection(val managersOnly: Boolean = false) {
    Inbox(managersOnly = true),
    Members(managersOnly = true),
    Start,
    Plan,
    Requests,
    Saved,
    Devices,
    Login,
    Leave,
    ;

    val title: String
        get() = when (this) {
            Start -> GETTING_STARTED
            Inbox -> REQUESTS_WAITING
            Members -> MEMBERS
            Plan -> MY_PLAN
            Requests -> REQUESTS
            Saved -> SAVED
            Devices -> DEVICES
            Login -> YOUR_LOGIN
            Leave -> LEAVE_THE_FAMILY
        }
}

// The Family view's state for the server in use, on the phone and the
// desktop alike. It is there only while the server lists octoFamily
// (`supported`); everything else waits on the server, which decides.
@Stable
class FamilyModel(
    private val client: () -> SubsonicClient?,
    private val supported: () -> Boolean,
    private val scope: CoroutineScope,
    // A request the sheet sent and showed the answer of, so the phone's
    // notices do not tell it again.
    private val answered: (FamilyRequest) -> Unit = {},
    private val pollMs: Long = FAMILY_POLL_MS,
    // The time now in milliseconds, and how often the sign-in QR code looks
    // at its token's expiry.
    private val clock: () -> Long = System::currentTimeMillis,
    private val tickMs: Long = 250,
    private val account: () -> String? = { null },
    private val removingPollMs: Long = FAMILY_REMOVING_POLL_MS,
) {
    // "Sign in on another device": the QR code and the device asking.
    val handOver = HandOverSource(client, scope, { info?.me?.displayName.orEmpty() }, clock, tickMs)

    // The member's one login, for the Your login card; null until read, and
    // for accounts the family does not manage.
    var login by mutableStateOf<FamilyLogin?>(null)
        private set

    var info by mutableStateOf<FamilyInfo?>(null)
        private set

    private val _me = MutableStateFlow<FamilyMe?>(null)

    // Reactive mirror of `me` for non-Compose consumers (e.g. Android StateFlows).
    val meFlow: StateFlow<FamilyMe?> = _me

    private fun updateInfo(next: FamilyInfo?) {
        info = next
        _me.value = next?.me
    }

    private var problemSaid by mutableStateOf<Said?>(null)

    // Why the server could not be read.
    val problem: String? get() = problemSaid?.text()

    // The account's own requests, newest first as the server lists them.
    var requests by mutableStateOf<List<FamilyRequest>>(emptyList())
        private set

    // Every member's waiting requests, for a manager who approves.
    var inbox by mutableStateOf<List<FamilyRequest>>(emptyList())
        private set

    var devices by mutableStateOf<List<FamilyDevice>>(emptyList())
        private set

    var saved by mutableStateOf(SavedOutside())
        private set

    private var heard by mutableStateOf<Said?>(null)

    // What the server said about the last thing asked, in its own words.
    val said: String? get() = heard?.text()

    var working by mutableStateOf(false)
        private set

    // A new member's invite, shown as a QR code with a way to copy it,
    // until closed.
    var invite by mutableStateOf<InviteSheet?>(null)
        private set

    var removeSheet by mutableStateOf<RemoveSheet?>(null)
        private set

    var leaveSheet by mutableStateOf<LeaveSheet?>(null)
        private set

    var left by mutableStateOf<Left?>(null)
        private set

    private var watching: Job? = null

    val available: Boolean get() = supported()

    val me: FamilyMe? get() = info?.me

    val manages: Boolean get() = info?.manager != null

    val approves: Boolean get() = info?.me?.abilities?.approveRequests == true

    // This device, as the server lists it, once read.
    val thisDevice: FamilyDevice? get() = devices.firstOrNull { it.current }

    // Who picks this device's audio quality; null until read.
    val deviceMode: DeviceQualityMode? get() = thisDevice?.quality

    fun gettingStarted(hidden: Boolean): GettingStarted? = me?.let { gettingStarted(it, devices, hidden) }

    // The sections this account sees.
    fun sections(start: GettingStarted? = null): List<FamilySection> = FamilySection.entries.filter { section ->
        when (section) {
            FamilySection.Start -> start != null
            FamilySection.Login -> login != null
            FamilySection.Members -> manages
            FamilySection.Inbox -> approves
            FamilySection.Leave -> me?.mayLeave == true
            else -> true
        }
    }

    // While the view shows: read now, then again now and then, and every
    // few seconds while a member is being removed.
    fun watch() {
        if (watching?.isActive == true) return
        watching = scope.launch {
            while (isActive) {
                refresh()
                delay(if (info?.manager?.members?.any { it.removing } == true) removingPollMs else pollMs)
            }
        }
    }

    fun stop() {
        watching?.cancel()
        watching = null
    }

    // Another server or account: nothing of this one's stays.
    fun forget() {
        stop()
        updateInfo(null)
        problemSaid = null
        requests = emptyList()
        inbox = emptyList()
        devices = emptyList()
        saved = SavedOutside()
        login = null
        handOver.close()
        heard = null
        invite = null
        removeSheet = null
        leaveSheet = null
    }

    // Reads the account's abilities only, for the parts of the app that follow it (song
    // actions, offline copies). Null without a family.
    suspend fun plan(): FamilyMe? {
        if (!supported()) return null
        info?.let { return it.me }
        val client = client() ?: return null
        val read = runCatching { client.family() }.getOrNull() ?: return null
        updateInfo(read)
        // This device's quality mode decides how the app asks for songs.
        runCatching { client.familyDevices() }.getOrNull()?.let { devices = it }
        return read.me
    }

    // The account's own quality at home or away, kept on the server for
    // every app the account uses.
    fun setQuality(home: StreamQuality? = null, away: StreamQuality? = null) = act {
        val now = setFamilyQuality(home, away)
        updateInfo(info?.let { it.copy(me = it.me.copy(quality = now)) })
        null
    }

    // Whether this device follows the account's choice or its own app's.
    fun setDeviceMode(mode: DeviceQualityMode) {
        val device = thisDevice ?: return
        devices = devices.map { if (it.id == device.id) it.copy(quality = mode) else it }
        act {
            setFamilyDeviceQuality(device.id, mode)
            null
        }
    }

    suspend fun refresh() {
        val client = client() ?: return
        if (!supported()) {
            forget()
            return
        }
        try {
            val read = client.family()
            updateInfo(read)
            problemSaid = null
            coroutineScope {
                val mine = async { client.familyRequests() }
                val mineDevices = async { client.familyDevices() }
                val waiting = async { if (read.me.abilities.approveRequests) client.familyRequests(all = true, state = FamilyRequestState.Pending) else emptyList() }
                val starred = async { runCatching { client.starred() }.getOrNull() }
                val own = async { runCatching { client.familyLogin() }.getOrNull() }
                requests = mine.await()
                devices = mineDevices.await()
                inbox = waiting.await()
                starred.await()?.let { found -> saved = SavedOutside(found.song.filter { it.isExternal }, found.album.filter { it.isExternal }) }
                login = own.await()
            }
        } catch (e: SubsonicException) {
            problemSaid = failureSaid(e, ::unreachable) { OctoStrings.t("family.not_read") }
        }
    }

    // Asks for a copy and answers what became of it, or null when it could
    // not be asked (the reason is in `said`).
    suspend fun request(id: String, quality: RequestQuality): FamilyRequest? {
        val client = client() ?: return null
        working = true
        return try {
            client.requestCopy(id, quality).also { made ->
                heard = said { requestAnswerLine(made) }
                answered(made)
                requests = listOf(made) + requests.filterNot { it.id == made.id }
            }
        } catch (e: SubsonicException) {
            heard = failureSaid(e, ::unreachable) { OctoStrings.t("family.request.not_sent") }
            null
        } finally {
            working = false
            scope.launch { refresh() }
        }
    }

    fun requestCopy(id: String, quality: RequestQuality) {
        scope.launch { request(id, quality) }
    }

    fun cancel(id: String) = act {
        cancelFamilyRequest(id)
        said { OctoStrings.t("family.request.canceled_line") }
    }

    fun approve(id: String, note: String? = null) = act {
        val decided = decideFamilyRequest(id, approve = true, note = note)
        said { OctoStrings.t("family.inbox.approved", "title" to requestTitle(decided)) }
    }

    fun decline(id: String, note: String? = null) = act {
        val decided = decideFamilyRequest(id, approve = false, note = note)
        said { OctoStrings.t("family.inbox.declined", "title" to requestTitle(decided)) }
    }

    // Takes a device off the list. It comes back if it signs in again; to
    // sign every device out, the member changes their password.
    fun forget(device: FamilyDevice) = act {
        forgetFamilyDevice(device.id)
        said {
            device.name.takeIf(String::isNotBlank)?.let { OctoStrings.t("family.devices.off_list", "device" to it) }
                ?: OctoStrings.t("family.devices.off_list_unnamed")
        }
    }

    // Takes a song out of this member's own library.
    fun removeFromMyLibrary(id: String, title: String) = act {
        removeFromMyLibrary(id)
        said { OctoStrings.t("family.library.removed", "title" to title) }
    }

    // Takes an outside song or album off the saved list.
    fun unsave(id: String, album: Boolean) = act {
        if (album) unstarAlbums(listOf(id)) else unstar(listOf(id))
        said { OctoStrings.t("family.saved.removed") }
    }

    // A manager adds a member, who may listen away from home or not; their
    // invite shows as a QR code to scan or a link to send.
    fun addMember(username: String, displayName: String, preset: FamilyPreset, away: Boolean = true, onAdded: () -> Unit = {}) = manage { web ->
        val added = web.addMember(username, displayName, preset, away)
        val name = added.member.displayName.ifBlank { displayName.ifBlank { username } }
        val member = added.member.username.ifBlank { username.trim() }
        keptHome = if (away) keptHome - member else keptHome + member
        invite = InviteSheet(
            name,
            member,
            added.inviteLink,
            links = added.links,
            anywhereAvailable = added.anywhereAvailable,
            homeOnly = added.homeOnly,
            awayAllowed = away && added.awayAllowed,
            days = added.inviteDays,
            id = ++nextSheetId,
        )
        onAdded()
        said { OctoStrings.t("family.add.added", "name" to name) }
    }

    private var nextSheetId = 0

    // Members added here who may not listen away from home: their popups
    // offer only the home link.
    private var keptHome = emptySet<String>()

    // A manager resets a member's password: it stops working at once, and
    // a new sign-up link shows in the invite popup for them to choose another.
    fun resetPassword(member: FamilyMember) = manage { web ->
        val fresh = web.resetMember(member.username)
        val name = member.displayName.ifBlank { member.username }
        invite = InviteSheet(
            name,
            member.username,
            fresh.inviteLink,
            links = fresh.links,
            anywhereAvailable = fresh.anywhereAvailable,
            homeOnly = fresh.homeOnly,
            awayAllowed = fresh.awayAllowed && member.username !in keptHome,
            reset = true,
            days = fresh.inviteDays,
            id = ++nextSheetId,
        )
        said { OctoStrings.t("family.member.password_reset", "name" to name) }
    }

    // A new link for the invite that is open, in place of the last one.
    fun sendNewLink() {
        val client = client() ?: return
        val asked = invite ?: return
        invite = asked.copy(loading = true, failed = false)
        scope.launch {
            val got = runCatching { if (asked.reset) client.familyWeb().resetMember(asked.username) else client.familyWeb().newInvite(asked.username) }
            val now = invite?.takeIf { it.username == asked.username } ?: return@launch
            invite = got.fold(
                { now.copy(url = it.inviteLink, links = it.links, anywhereAvailable = it.anywhereAvailable, homeOnly = it.homeOnly, awayAllowed = now.awayAllowed && it.awayAllowed, loading = false, days = it.inviteDays) },
                { now.copy(loading = false, failed = true) },
            )
        }
    }

    fun closeInvite() {
        invite = null
    }

    fun openRemove(member: FamilyMember) {
        if (!manages || !mayRemove(me, member)) return
        removeSheet = RemoveSheet(member, id = ++nextSheetId)
    }

    fun chooseFiles(files: MemberFiles) {
        removeSheet = removeSheet?.takeIf { !it.working }?.copy(files = files) ?: removeSheet
    }

    fun keepAccount(on: Boolean) {
        removeSheet = removeSheet?.takeIf { !it.working }?.copy(keepAccount = on) ?: removeSheet
    }

    fun typeRemove(text: String) {
        removeSheet = removeSheet?.takeIf { !it.working }?.copy(typed = text, error = null) ?: removeSheet
    }

    fun closeRemove() {
        if (removeSheet?.working == true) return
        removeSheet = null
    }

    fun confirmRemove() {
        val sheet = removeSheet ?: return
        if (!sheet.canConfirm) return
        val client = client() ?: return
        removeSheet = sheet.copy(working = true, error = null)
        scope.launch {
            try {
                val done = client.familyWeb().removeMember(sheet.member.username, sheet.typed, sheet.files, sheet.keepAccount)
                removeSheet = null
                heard = said { if (done == Removal.Working) stillMovingLine(sheet.name) else removedLine(sheet.name) }
            } catch (e: SubsonicException) {
                removeSheet = removeSheet?.copy(working = false, error = removalFailure(e) { OctoStrings.t("family.remove.refused") })
            }
            refresh()
        }
    }

    fun openLeave(deviceDownloads: Boolean = false) {
        val me = me ?: return
        if (me.mayLeave != true) return
        leaveSheet = LeaveSheet(me.username, me.ownerName, deviceDownloads, id = ++nextSheetId)
    }

    fun typeLeave(text: String) {
        leaveSheet = leaveSheet?.takeIf { !it.working }?.copy(typed = text, error = null) ?: leaveSheet
    }

    fun closeLeave() {
        if (leaveSheet?.working == true) return
        leaveSheet = null
    }

    fun confirmLeave() {
        val sheet = leaveSheet ?: return
        if (!sheet.canConfirm) return
        val client = client() ?: return
        val accountId = account()
        val host = client.primaryUrl.host
        val wasWatching = watching != null
        stop()
        leaveSheet = sheet.copy(working = true, error = null)
        scope.launch {
            val gone = try {
                client.familyWeb().leave(sheet.typed)
                true
            } catch (e: SubsonicException) {
                if (e.alreadyLeft) {
                    true
                } else {
                    leaveSheet = leaveSheet?.copy(working = false, error = removalFailure(e) { OctoStrings.t("family.leave.refused") })
                    false
                }
            }
            if (gone) {
                leaveSheet = null
                left = Left(accountId, host)
            } else if (wasWatching) {
                watch()
            }
        }
    }

    fun leftHandled() {
        left = null
    }

    private fun removalFailure(e: SubsonicException, fallback: () -> String): Said =
        failureSaid(e, ::unreachable) { if ((e as? SubsonicException.Server)?.code in 500..599) OctoStrings.t("family.remove.busy") else fallback() }

    // A change on the family page, signed as every call this app makes.
    private fun manage(change: suspend (FamilyWeb) -> Said?) {
        val client = client() ?: return
        scope.launch {
            working = true
            try {
                change(client.familyWeb())?.let { heard = it }
            } catch (e: SubsonicException) {
                heard = failureSaid(e, ::unreachable) { OctoStrings.t("family.said_no") }
            } finally {
                working = false
            }
            refresh()
        }
    }

    fun clearSaid() {
        heard = null
    }

    private fun act(call: suspend SubsonicClient.() -> Said?) {
        val client = client() ?: return
        scope.launch {
            working = true
            try {
                client.call()?.let { heard = it }
            } catch (e: SubsonicException) {
                heard = failureSaid(e, ::unreachable) { OctoStrings.t("family.said_no") }
            } finally {
                working = false
            }
            refresh()
        }
    }
}

private fun unreachable(): String = OctoStrings.t("family.unreachable")

// How often the open view reads the server again, and how often while a
// member is being removed.
const val FAMILY_POLL_MS = 30_000L
const val FAMILY_REMOVING_POLL_MS = 5_000L

// What the sheet says once a request is sent.
fun requestAnswerLine(request: FamilyRequest): String = when (request.state) {
    FamilyRequestState.Done -> outcomeLine(request.outcome)
    FamilyRequestState.Approved -> OctoStrings.t("family.request.approved_now")
    FamilyRequestState.Pending -> OctoStrings.t("family.request.requested")
    else -> requestStateLine(request)
}
