// Removing someone from the family (managers) and leaving it (members), as every app shows it:
// each sheet's state (choices, the typed name that confirms, whether the call runs, and an error
// shown inside the sheet) and its words. A manager may remove anyone but themselves, and only the
// owner may remove a co-admin. Typing the username confirms, compared case-insensitively after
// trimming. While the call runs the sheet cannot close. The server may answer 202 when moving
// songs takes longer than ten seconds: the member then shows as being removed until it is done.
// After leaving, the app takes the account off this device and its sign-in screen says so.
package app.winters.octo.ui.family

import app.winters.octo.connection.Said
import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyMember
import app.winters.octo.subsonic.FamilyRole
import app.winters.octo.subsonic.MemberFiles

fun mayRemove(me: FamilyMe?, member: FamilyMember): Boolean =
    me != null &&
        !member.username.equals(me.username, ignoreCase = true) &&
        !member.removing &&
        (me.role == FamilyRole.Owner || member.role != FamilyRole.CoAdmin)

fun typedMatches(typed: String, username: String): Boolean = username.isNotBlank() && typed.trim().equals(username, ignoreCase = true)

data class RemoveSheet(
    val member: FamilyMember,
    val files: MemberFiles = MemberFiles.Keep,
    val keepAccount: Boolean = false,
    val typed: String = "",
    val working: Boolean = false,
    val error: Said? = null,
    val id: Int = 0,
) {
    val name: String get() = member.displayName.ifBlank { member.username }
    val canConfirm: Boolean get() = !working && typedMatches(typed, member.username)
    val title: String get() = OctoStrings.t("family.remove.title", "name" to name)
    val line: String get() = OctoStrings.t("family.remove.sub")
    val filesTitle: String get() = OctoStrings.t("family.remove.their_songs")
    val keepAccountTitle: String get() = OctoStrings.t("family.remove.keep_account")
    val keepAccountLine: String get() = OctoStrings.t("family.remove.keep_account_help")
    val typeLabel: String get() = OctoStrings.t("family.remove.type_to_confirm", "username" to member.username)
    val button: String get() = OctoStrings.t("family.remove.button", "name" to name)
    val errorText: String? get() = error?.text()
}

val REMOVE_FROM_FAMILY: String get() = OctoStrings.t("family.member.remove")
val CANCEL: String get() = OctoStrings.t("family.common.cancel")

fun filesTitle(files: MemberFiles): String = when (files) {
    MemberFiles.Keep -> OctoStrings.t("family.remove.keep")
    MemberFiles.Promote -> OctoStrings.t("family.remove.promote")
    MemberFiles.Delete -> OctoStrings.t("family.remove.delete")
}

fun filesLine(files: MemberFiles): String = when (files) {
    MemberFiles.Keep -> OctoStrings.t("family.remove.keep_help")
    MemberFiles.Promote -> OctoStrings.t("family.remove.promote_help")
    MemberFiles.Delete -> OctoStrings.t("family.remove.delete_help")
}

fun removedLine(name: String): String = OctoStrings.t("family.remove.gone", "name" to name)

fun stillMovingLine(name: String): String = OctoStrings.t("family.remove.moving", "name" to name)

data class LeaveSheet(
    val username: String,
    val ownerName: String? = null,
    val deviceDownloads: Boolean = false,
    val typed: String = "",
    val working: Boolean = false,
    val error: Said? = null,
    val id: Int = 0,
) {
    val canConfirm: Boolean get() = !working && typedMatches(typed, username)
    val title: String get() = OctoStrings.t("family.leave.sheet_title")
    val lines: List<String>
        get() = listOfNotNull(
            OctoStrings.t("family.leave.desc"),
            OctoStrings.t("family.leave.line_deleted"),
            ownerName?.trim()?.takeIf(String::isNotEmpty)?.let { OctoStrings.t("family.leave.stay_with", "owner" to it) }
                ?: OctoStrings.t("family.leave.stay_with_owner"),
            OctoStrings.t("family.leave.line_copies"),
            if (deviceDownloads) OctoStrings.t("family.leave.line_downloads") else null,
            OctoStrings.t("family.leave.line_again"),
        )
    val typeLabel: String get() = OctoStrings.t("family.leave.type_to_confirm", "username" to username)
    val button: String get() = OctoStrings.t("family.leave.title")
    val errorText: String? get() = error?.text()
}

data class Left(val accountId: String?, val host: String) {
    val line: String get() = leftLine(host)
}

fun leftLine(host: String): String = OctoStrings.t("family.leave.left", "host" to host)
