package app.winters.octo.ui.family

import app.winters.octo.connection.shown
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.i18n.formatGroupedNumber
import app.winters.octo.server.OutsideMusic
import app.winters.octo.songfix.SongFixWords
import app.winters.octo.subsonic.AddToLibrary
import app.winters.octo.subsonic.FamilyAbilities
import app.winters.octo.subsonic.FamilyDevice
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.FamilyPreset
import app.winters.octo.subsonic.FamilyPlace
import app.winters.octo.subsonic.FamilyRequest
import app.winters.octo.subsonic.FamilyRequestKind
import app.winters.octo.subsonic.FamilyRequestOutcome
import app.winters.octo.subsonic.FamilyRequestState
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.RequestQuality
import app.winters.octo.subsonic.familyRole
import java.util.Locale

// The family's words, the same on the phone and the desktop, read from the
// catalog (family.*) when they are shown.
val FAMILY: String get() = OctoStrings.t("family.title")
val MY_PLAN: String get() = OctoStrings.t("family.section.plan")
val YOUR_LOGIN: String get() = OctoStrings.t("family.section.login")
val USE_IN_ANY_APP: String get() = OctoStrings.t("family.login.use_in_any_app")
val CHANGE_PASSWORD: String get() = OctoStrings.t("family.login.change_password")
val SIGN_OUT_EVERYWHERE: String get() = OctoStrings.t("family.login.sign_out_everywhere")
val SIGN_OUT_EVERYWHERE_LINE: String get() = OctoStrings.t("family.login.sign_out_everywhere_line")
val REMOVE_FROM_LIST: String get() = OctoStrings.t("family.devices.remove_from_list")
val RESET_PASSWORD: String get() = OctoStrings.t("family.member.reset_password")
val PASSWORD_LINE: String get() = OctoStrings.t("family.login.password_line")
val OPEN_IN_OCTO: String get() = OctoStrings.t("family.login.open_in_octo")
val HOME_ONLY_LOGIN: String get() = OctoStrings.t("family.login.home_only")
val SAVED: String get() = OctoStrings.t("family.section.saved")
val REQUESTS: String get() = OctoStrings.t("family.section.requests")
val DEVICES: String get() = OctoStrings.t("family.section.devices")
val MEMBERS: String get() = OctoStrings.t("family.section.members")
val REQUESTS_WAITING: String get() = OctoStrings.t("family.section.inbox")
val GETTING_STARTED: String get() = OctoStrings.t("family.section.start")
val LEAVE_THE_FAMILY: String get() = OctoStrings.t("family.section.leave")
val REQUEST_A_COPY: String get() = OctoStrings.t("family.request.request_a_copy")
val SAVE: String get() = OctoStrings.t("family.request.save")
val REMOVE_FROM_MY_LIBRARY: String get() = OctoStrings.t("family.library.remove_from_mine")
val OFFLINE_COPIES_OFF: String get() = OctoStrings.t("family.plan.offline_off_account")
val ADD_SOMEONE: String get() = OctoStrings.t("family.members.add_someone")
val NO_MEMBERS_YET: String get() = OctoStrings.t("family.members.none_yet")
val SEE_ALL: String get() = OctoStrings.t("family.plan.see_all")
val WHAT_YOU_CAN_DO: String get() = OctoStrings.t("family.plan.what_you_can_do")

fun roleLabel(role: FamilyRole): String = when (role) {
    FamilyRole.Owner -> OctoStrings.t("family.role.owner")
    FamilyRole.CoAdmin -> OctoStrings.t("family.role.co_admin")
    FamilyRole.Member -> OctoStrings.t("family.role.member")
    FamilyRole.Listener -> OctoStrings.t("family.role.listener")
    FamilyRole.Kid -> OctoStrings.t("family.role.kid")
    FamilyRole.Unmanaged -> OctoStrings.t("family.role.unmanaged")
}

// A role by the server's name for it: this app's words for the roles it
// knows, and the server's own name, spaced out, for one it does not
// ("FamilyGuest" reads "Family Guest").
fun roleLabel(name: String): String =
    familyRole(name)?.let(::roleLabel) ?: name.replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").trim().ifEmpty { roleLabel(FamilyRole.Member) }

fun qualityLabel(quality: RequestQuality): String = when (quality) {
    RequestQuality.Best -> OctoStrings.t("family.quality.best")
    RequestQuality.Flac -> OctoStrings.t("family.quality.flac")
    RequestQuality.Mp3 -> OctoStrings.t("family.quality.mp3")
}

// What each quality means, under its name in the request sheet.
fun qualityDetail(quality: RequestQuality): String = when (quality) {
    RequestQuality.Best -> OctoStrings.t("family.quality.best_detail")
    RequestQuality.Flac -> OctoStrings.t("family.quality.flac_detail")
    RequestQuality.Mp3 -> OctoStrings.t("family.quality.mp3_detail")
}

// One thing an account can or cannot do, in plain words. `on` is false for
// what is held back, so a screen can draw it quieter.
data class AbilityLine(val text: String, val on: Boolean = true)

// The My plan card: abilityLines, with its first line saying what the
// server does with songs found online while it does not save them, and the
// request and approval lines left out then.
fun familyPlanLines(can: FamilyAbilities, mode: OutsideMusic): List<AbilityLine> {
    val lines = abilityLines(can)
    val first = when (mode) {
        OutsideMusic.StreamOnly -> OctoStrings.t("family.plan.stream_only")
        OutsideMusic.Off -> OctoStrings.t("family.plan.outside_off")
        OutsideMusic.StreamAndSave, OutsideMusic.Unreported -> return lines
    }
    val requestLines = if (can.addToLibrary == AddToLibrary.Request) 3 else 0
    val approves = approvesRequestsLine()
    return listOf(AbilityLine(first)) + lines.drop(1 + requestLines).filter { it != approves }
}

private fun approvesRequestsLine() = AbilityLine(OctoStrings.t("family.ability.approves_requests"))

fun allowedPlanLines(can: FamilyAbilities, mode: OutsideMusic): List<AbilityLine> = familyPlanLines(can, mode).filter { it.on }

fun spaceLine(me: FamilyMe): String =
    if (me.abilities.storageLimitGb > 0) {
        OctoStrings.t("family.plan.space_of", "size" to usedOf(me.storageUsedBytes, me.abilities.storageLimitGb))
    } else {
        OctoStrings.t("family.plan.space_used", "size" to gigabytes(me.storageUsedBytes))
    }

// Everything this account may do, in the order a person cares
// about: adding music, listening, devices, then the rest.
fun abilityLines(can: FamilyAbilities): List<AbilityLine> = buildList {
    add(
        when (can.addToLibrary) {
            AddToLibrary.Direct -> AbilityLine(
                if (can.musicGoesToShared) OctoStrings.t("family.ability.add_direct_shared") else OctoStrings.t("family.ability.add_direct_own"),
            )
            AddToLibrary.Request -> AbilityLine(
                if (can.musicGoesToShared) OctoStrings.t("family.ability.add_request_shared") else OctoStrings.t("family.ability.add_request_own"),
            )
            AddToLibrary.SaveOnly -> AbilityLine(OctoStrings.t("family.ability.add_save_only"))
        },
    )
    if (can.addToLibrary == AddToLibrary.Request) {
        add(
            AbilityLine(
                when (can.requestQuality) {
                    RequestQuality.Best -> OctoStrings.t("family.ability.copies_best")
                    RequestQuality.Flac -> OctoStrings.t("family.ability.copies_flac")
                    RequestQuality.Mp3 -> OctoStrings.t("family.ability.copies_mp3")
                },
            ),
        )
        add(AbilityLine(if (can.autoApprove) OctoStrings.t("family.ability.approved_at_once") else OctoStrings.t("family.ability.wait_for_approval")))
        add(
            AbilityLine(
                if (can.weeklyRequestLimit > 0) {
                    OctoStrings.pGrouped("family.ability.requests_a_week", can.weeklyRequestLimit)
                } else {
                    OctoStrings.t("family.ability.no_request_limit")
                },
            ),
        )
    }
    if (can.instantFromFamily) add(AbilityLine(OctoStrings.t("family.ability.instant_from_family")))
    // Their own library's size says nothing when their songs go to the
    // shared one.
    if (!can.musicGoesToShared) {
        add(
            AbilityLine(
                if (can.storageLimitGb > 0) {
                    OctoStrings.t("family.ability.room", "size" to gigabyteLimit(can.storageLimitGb))
                } else {
                    OctoStrings.t("family.ability.no_room_limit")
                },
            ),
        )
    }
    // Quality is each person's own choice (Audio quality); only a limit the
    // family set is a line here. An away limit of 0 is the same as at home,
    // and so is one no lower.
    if (can.streamCap > 0) add(AbilityLine(OctoStrings.t("family.ability.stream_cap", "kbps" to grouped(can.streamCap)), on = false))
    val awayLower = can.awayCap > 0 && (can.streamCap == 0 || can.awayCap < can.streamCap)
    when {
        !can.away -> add(AbilityLine(OctoStrings.t("family.ability.away_off"), on = false))
        awayLower -> add(AbilityLine(OctoStrings.t("family.ability.away_cap", "kbps" to grouped(can.awayCap)), on = false))
        else -> add(AbilityLine(OctoStrings.t("family.ability.away_on")))
    }
    add(
        AbilityLine(
            if (can.devicesAtOnce > 0) OctoStrings.pGrouped("family.ability.devices_at_once", can.devicesAtOnce) else OctoStrings.t("family.ability.any_devices"),
        ),
    )
    add(AbilityLine(if (can.offlineCopies) OctoStrings.t("family.ability.offline_on") else OctoStrings.t("family.ability.offline_off"), can.offlineCopies))
    add(AbilityLine(if (can.downloadFiles) OctoStrings.t("family.ability.download_on") else OctoStrings.t("family.ability.download_off"), can.downloadFiles))
    add(AbilityLine(if (can.share) OctoStrings.t("family.ability.share_on") else OctoStrings.t("family.ability.share_off"), can.share))
    add(AbilityLine(if (can.importPlaylists) OctoStrings.t("family.ability.bring_on") else OctoStrings.t("family.ability.bring_off"), can.importPlaylists))
    add(
        AbilityLine(
            if (can.familyPlaylistsEdit) OctoStrings.t("family.ability.playlists_edit") else OctoStrings.t("family.ability.playlists_listen"),
            can.familyPlaylistsEdit,
        ),
    )
    if (can.cleanOnly) add(AbilityLine(OctoStrings.t("family.ability.clean_only")))
    if (can.approveRequests) add(approvesRequestsLine())
    if (can.manageFamily) add(AbilityLine(OctoStrings.t("family.ability.manages")))
}

fun grouped(count: Int): String = formatGroupedNumber(count.toLong(), OctoStrings.currentLocale)

// "5.4 GB": a size in decimal gigabytes, one place after the point below 100,
// with the decimal mark and unit of the language shown.
fun gigabytes(bytes: Long): String {
    val gb = bytes / 1_000_000_000.0
    val locale = Locale.forLanguageTag(OctoStrings.currentLocale.code)
    val gbUnit = OctoStrings.t("unit.gb")
    return when {
        bytes <= 0 -> "0 $gbUnit"
        gb < 0.1 -> "${String.format(locale, "%.0f", bytes / 1_000_000.0)} ${OctoStrings.t("unit.mb")}"
        gb < 100 -> "${trimZero(String.format(locale, "%.1f", gb))} $gbUnit"
        else -> "${String.format(locale, "%.0f", gb)} $gbUnit"
    }
}

private fun trimZero(text: String) = text.removeSuffix(".0").removeSuffix(",0")

private fun gigabyteLimit(gb: Int): String = "${grouped(gb)} ${OctoStrings.t("unit.gb")}"

// "5.4 of 10 GB used", or with no limit "5.4 GB used".
fun storageLine(usedBytes: Long, limitGb: Int): String =
    OctoStrings.t("family.storage.used", "size" to if (limitGb > 0) usedOf(usedBytes, limitGb) else gigabytes(usedBytes))

// "5.4 of 10 GB": the part before "used", also for the full library line.
fun usedOf(usedBytes: Long, limitGb: Int): String {
    val used = gigabytes(usedBytes)
    val unit = " ${OctoStrings.t("unit.gb")}"
    return OctoStrings.t("family.storage.of", "used" to used.removeSuffix(unit), "limit" to gigabyteLimit(limitGb))
}

// A member whose songs go to the shared library: what My plan says in
// place of their library's size and meter, and what a manager's member
// list says in place of their storage.
val MUSIC_TO_SHARED: String get() = OctoStrings.t("family.plan.music_to_shared")
val MEMBER_MUSIC_TO_SHARED: String get() = OctoStrings.t("family.member.music_to_shared")

// My plan's library row: where the member's songs go and, for their own
// library, how much of it is used and how full it is (null with no limit).
data class LibraryRow(val title: String, val value: String?, val share: Float?)

fun libraryRow(me: FamilyMe): LibraryRow =
    if (me.abilities.musicGoesToShared) {
        LibraryRow(MUSIC_TO_SHARED, null, null)
    } else {
        LibraryRow(
            OctoStrings.t("family.plan.your_library"),
            storageLine(me.storageUsedBytes, me.abilities.storageLimitGb),
            storageShare(me.storageUsedBytes, me.abilities.storageLimitGb),
        )
    }

// A member's storage as a manager's list shows it.
fun memberStorageLine(member: FamilyMember): String =
    if (member.musicGoesToShared) MEMBER_MUSIC_TO_SHARED else storageLine(member.storageUsedBytes, member.storageLimitGb)

// What the request sheet says when the library is full: requests still
// go, and an approver can still let them in.
fun storageFullLine(usedBytes: Long, limitGb: Int): String = OctoStrings.t("family.request.library_full", "size" to usedOf(usedBytes, limitGb))

// How full the library is, 0 to 1, or null with no limit.
fun storageShare(usedBytes: Long, limitGb: Int): Float? =
    if (limitGb <= 0) null else (usedBytes / (limitGb * 1_000_000_000.0)).coerceIn(0.0, 1.0).toFloat()

fun storageFull(usedBytes: Long, limitGb: Int): Boolean = limitGb > 0 && usedBytes >= limitGb * 1_000_000_000L

// "3 of 10 requests used this week", or with no limit "3 requests this week".
fun weeklyLine(used: Int, limit: Int): String =
    if (limit > 0) {
        OctoStrings.pGrouped("family.requests.weekly_of", limit, "used" to grouped(used))
    } else {
        OctoStrings.pGrouped("family.requests.weekly", used)
    }

// What became of a request, in a few words.
fun requestStateLine(request: FamilyRequest): String = when (request.state) {
    FamilyRequestState.Pending -> OctoStrings.t("family.request.pending")
    FamilyRequestState.Approved -> OctoStrings.t("family.request.approved")
    FamilyRequestState.Declined -> OctoStrings.t("family.request.declined")
    FamilyRequestState.Cancelled -> OctoStrings.t("family.request.cancelled")
    FamilyRequestState.Failed -> failureWords(request)?.let { OctoStrings.t("family.request.failed_why", "reason" to it) }
        ?: OctoStrings.t("family.request.failed")
    FamilyRequestState.Done -> outcomeLine(request.outcome)
}

fun failureWords(request: FamilyRequest): String? = request.failure?.let { words -> shown(words) { "" } }?.takeIf(String::isNotBlank)

fun outcomeLine(outcome: FamilyRequestOutcome?): String = when (outcome) {
    FamilyRequestOutcome.AlreadyShared -> OctoStrings.t("family.request.already_shared")
    FamilyRequestOutcome.AddedFromFamily -> OctoStrings.t("family.request.added_from_family")
    FamilyRequestOutcome.Downloaded -> OctoStrings.t("family.request.downloaded")
    null -> OctoStrings.t("family.request.in_library")
}

// What a request asks for: "Song", "Album" and so on, with its quality.
fun requestKindLine(request: FamilyRequest): String {
    if (request.kind == FamilyRequestKind.Fix) {
        val detail = SongFixWords.fixRequestIssueLabel(request.fix)
        return if (detail.isNotEmpty()) "${SongFixWords.SONG_FIX_REQUEST_KIND} · $detail" else SongFixWords.SONG_FIX_REQUEST_KIND
    }
    val kind = when (request.kind) {
        FamilyRequestKind.Song -> OctoStrings.t("family.request.kind_song")
        FamilyRequestKind.Album -> OctoStrings.t("family.request.kind_album")
        FamilyRequestKind.Upgrade -> OctoStrings.t("family.request.kind_upgrade")
        FamilyRequestKind.Import -> OctoStrings.t("family.request.kind_import")
        FamilyRequestKind.PlaylistAdd -> OctoStrings.t("family.request.kind_playlist")
        FamilyRequestKind.Fix -> SongFixWords.SONG_FIX_REQUEST_KIND
    }
    return "$kind · ${qualityLabel(request.quality)}"
}

// The request's title and artist as one line. A request for every list at
// once has words for its title, in the reader's language when the server
// has them.
fun requestTitle(request: FamilyRequest): String = shown(request.titleWords) {
    listOf(request.title, request.artist).filter(String::isNotBlank).joinToString(" · ").ifEmpty { request.target }
}

// A device's second line: the app, home or away, and what it plays.
fun deviceLine(device: FamilyDevice): String = buildList {
    add(device.app.ifBlank { OctoStrings.t("family.devices.a_music_app") })
    add(if (device.place == FamilyPlace.Away) OctoStrings.t("family.devices.away") else OctoStrings.t("family.devices.home"))
    device.playing?.let { playing ->
        add(
            when {
                playing.title.isNotBlank() && playing.artist.isNotBlank() ->
                    OctoStrings.t("family.devices.playing_by", "title" to playing.title, "artist" to playing.artist)
                else -> OctoStrings.t("family.devices.playing", "title" to playing.title.ifBlank { playing.artist })
            },
        )
    }
}.joinToString(" · ")

// A member's line for a manager: role, devices, playing, waiting requests.
fun memberLine(member: FamilyMember): String = buildList {
    add(roleLabel(member.roleName))
    if (member.suspended) add(OctoStrings.t("family.member.paused"))
    add(OctoStrings.pGrouped("family.member.devices", member.devices))
    if (member.playingNow) add(OctoStrings.t("family.member.playing_now"))
    if (member.pendingRequests > 0) add(OctoStrings.pGrouped("family.member.requests_waiting", member.pendingRequests))
}.joinToString(" · ")

fun memberRemovalLine(member: FamilyMember): String? = when {
    member.removing -> OctoStrings.t("family.member.being_removed")
    member.removeProblem != null -> OctoStrings.t(
        "family.member.removing_stopped",
        "reason" to shown(member.removeProblem) { OctoStrings.t("family.remove.busy") },
    )
    else -> null
}

fun membersSummary(members: Int, playingNow: Int): String = listOfNotNull(
    OctoStrings.pGrouped("family.members.count", members),
    if (playingNow > 0) OctoStrings.pGrouped("family.members.playing_now", playingNow) else null,
).joinToString(", ")

fun devicesSummary(count: Int): String = OctoStrings.pGrouped("family.devices.count", count)

fun savedSummary(saved: SavedOutside): String =
    if (saved.isEmpty) {
        OctoStrings.t("family.saved.none")
    } else {
        listOfNotNull(
            saved.songs.size.takeIf { it > 0 }?.let { OctoStrings.pGrouped("family.saved.songs", it) },
            saved.albums.size.takeIf { it > 0 }?.let { OctoStrings.pGrouped("family.saved.albums", it) },
        ).joinToString(", ")
    }

fun requestsSummary(requests: List<FamilyRequest>): String {
    val waiting = requests.count { it.state == FamilyRequestState.Pending }
    return when {
        requests.isEmpty() -> OctoStrings.t("family.requests.none")
        waiting > 0 -> OctoStrings.pGrouped("family.requests.waiting", waiting)
        else -> OctoStrings.pGrouped("family.requests.count", requests.size)
    }
}

fun inboxSummary(waiting: Int): String =
    if (waiting == 0) OctoStrings.t("family.inbox.none") else OctoStrings.pGrouped("family.requests.waiting", waiting)

// "Alex, Listener": who this plan is for.
fun planTitle(me: FamilyMe): String = OctoStrings.t("family.plan.title", "name" to me.displayName.ifBlank { me.username }, "role" to roleLabel(me.roleName))

fun presetName(preset: FamilyPreset): String = when (preset) {
    FamilyPreset.CoAdmin -> OctoStrings.t("family.role.co_admin")
    FamilyPreset.Member -> OctoStrings.t("family.role.member")
    FamilyPreset.Listener -> OctoStrings.t("family.role.listener")
    FamilyPreset.Kid -> OctoStrings.t("family.role.kid")
}

// What a new member of each kind may do, in a line, before they are added.
fun presetLine(preset: FamilyPreset): String = when (preset) {
    FamilyPreset.CoAdmin -> OctoStrings.t("family.preset.co_admin_line")
    FamilyPreset.Member -> OctoStrings.t("family.preset.member_line")
    FamilyPreset.Listener -> OctoStrings.t("family.preset.listener_line")
    FamilyPreset.Kid -> OctoStrings.t("family.preset.kid_line")
}
