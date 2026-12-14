package app.winters.octo.ui.family

import app.winters.octo.server.OutsideAdd
import app.winters.octo.server.OutsideMusic
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.RequestQuality

// What an outside song (one found online) offers this account.
data class OutsideActions(
    // The add action's words, or null to keep the app's usual ones.
    val addLabel: String?,
    // Whether "Request a copy" is offered.
    val offersRequest: Boolean,
    // What the add does.
    val add: OutsideAdd,
)

private val USUAL_OUTSIDE_ACTIONS = OutsideActions(addLabel = null, offersRequest = false, add = OutsideAdd.Download)

private val NO_OUTSIDE_ADD = OutsideActions(addLabel = null, offersRequest = false, add = OutsideAdd.None)

// What a song found online offers this account (`me`, null for an account
// outside the family) on a server in `mode`. Stream only keeps a family
// account's Save heart and gives everyone else no add; Off gives no add;
// Stream and save, and an older server, follow the family plan.
fun outsideActions(me: FamilyMe?, mode: OutsideMusic): OutsideActions = when (mode) {
    OutsideMusic.Off -> NO_OUTSIDE_ADD
    OutsideMusic.StreamOnly -> if (me == null) NO_OUTSIDE_ADD else OutsideActions(addLabel = SAVE, offersRequest = false, add = OutsideAdd.Save)
    OutsideMusic.StreamAndSave, OutsideMusic.Unreported -> familyOutsideActions(me)
}

// Without a family, or for an account that adds directly, nothing changes:
// the add downloads and reads as it always has. An account that must ask
// sees its add as Save, and asks for a copy separately; one that may only
// save gets no request.
private fun familyOutsideActions(me: FamilyMe?): OutsideActions {
    val can = me?.abilities ?: return USUAL_OUTSIDE_ACTIONS
    return when (can.addToLibrary) {
        AddToLibrary.Direct -> if (!can.musicGoesToShared && storageFull(me.storageUsedBytes, can.storageLimitGb)) {
            OutsideActions(addLabel = SAVE, offersRequest = true, add = OutsideAdd.Save)
        } else {
            USUAL_OUTSIDE_ACTIONS
        }
        AddToLibrary.Request -> OutsideActions(addLabel = SAVE, offersRequest = true, add = OutsideAdd.Save)
        AddToLibrary.SaveOnly -> OutsideActions(addLabel = SAVE, offersRequest = false, add = OutsideAdd.Save)
    }
}

// Whether this account may ask the server to find higher quality copies.
// SaveOnly members cannot add files to the library, so the server refuses upgrades.
fun upgradeAllowed(me: FamilyMe?): Boolean = me?.abilities?.addToLibrary != AddToLibrary.SaveOnly

// The same on a server in `mode`: a better copy is a saved file, so never
// while saves are off.
fun upgradeAllowed(me: FamilyMe?, mode: OutsideMusic): Boolean = mode.savesOutside && upgradeAllowed(me)

// Plain-language note when a playlist hides songs kept in a member's private
// library because "Owner sees member libraries" is off.
fun hiddenPersonalSongsNote(count: Int): String? = when {
    count <= 0 -> null
    count == 1 -> "1 song is in a member's private library. Turn on \"Owner sees member libraries\" in Family settings to include it."
    else -> "$count songs are in a member's private library. Turn on \"Owner sees member libraries\" in Family settings to include them."
}

// Whether "Remove from my library" can be offered at all: to a member the
// family manages, whose own library sits beside the shared one.
fun offersRemoveFromMyLibrary(me: FamilyMe?): Boolean =
    me != null && me.managed && me.role != FamilyRole.Owner && me.role != FamilyRole.Unmanaged

// Whether "Remove from my library" goes on one song. The server marks the
// songs of the member's own library (octoPersonal), so only those get it.
// A server that marks no song at all gets it on every library song, and
// its refusal of a shared song says why.
fun offersRemoveOn(personal: Boolean, serverMarksPersonal: Boolean): Boolean = personal || !serverMarksPersonal

// Whether this account may keep offline copies. Without a family, always.
fun offlineCopiesAllowed(me: FamilyMe?): Boolean = me?.abilities?.offlineCopies ?: true

// One quality in the request sheet, held back when it is above the account's limit.
data class QualityChoice(val quality: RequestQuality, val enabled: Boolean) {
    val label: String get() = qualityLabel(quality)
    val detail: String get() = if (enabled) qualityDetail(quality) else "Not on your plan"
}

// Everything the request sheet shows, from the account's abilities.
data class RequestSheet(
    val choices: List<QualityChoice>,
    // The quality picked when the sheet opens: the best the account may ask for.
    val initial: RequestQuality,
    // "7 of 10 requests left this week", or null with no limit.
    val quotaLine: String?,
    // Whether this week's requests are all used. The server still adds a
    // song the family already has, so the sheet says so but still sends.
    val quotaUsed: Boolean,
    // "Your library is full (10.2 of 10 GB)", or null while there is room.
    val storageLine: String?,
    // Whether it goes straight through or waits for a manager.
    val approvalLine: String,
)

// Best first, as a person reads the choices.
private val SHEET_ORDER = listOf(RequestQuality.Best, RequestQuality.Flac, RequestQuality.Mp3)

fun requestSheet(me: FamilyMe): RequestSheet {
    val can = me.abilities
    val max = can.requestQuality
    val choices = SHEET_ORDER.map { QualityChoice(it, it.allowedUnder(max)) }
    val limit = can.weeklyRequestLimit
    val left = (limit - me.requestsThisWeek).coerceAtLeast(0)
    return RequestSheet(
        choices = choices,
        initial = choices.first { it.enabled }.quality,
        quotaLine = when {
            limit <= 0 -> null
            left == 0 -> "You have used all ${plural(limit, "request")} this week. Songs the family already has can still be added."
            else -> "$left of ${plural(limit, "request")} left this week"
        },
        quotaUsed = limit > 0 && left == 0,
        // Songs that go to the shared library never fill their own.
        storageLine = if (!can.musicGoesToShared && storageFull(me.storageUsedBytes, can.storageLimitGb)) storageFullLine(me.storageUsedBytes, can.storageLimitGb) else null,
        approvalLine = if (can.autoApprove) "Approved right away" else "Waits for approval",
    )
}
