// The Getting started checklist at the top of a member's Family page in the apps: in the family
// (always done), bring your music (when the account may, done once lists are in and no song
// waits), and Octo on another device (done at two devices). It shows only for a member the
// family manages, never for the owner, never once every item is done, and never after "Hide
// these steps" for that account (each app keeps the flag per server and username). The first
// item not done is the current one; once only the device item is left the card folds to one
// line with a close button.
package app.winters.octo.ui.family

import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.FamilyDevice
import app.winters.octo.subsonic.FamilyMe
import app.winters.octo.subsonic.FamilyRole

enum class StartStep { Joined, Music, Devices }

data class StartItem(val step: StartStep, val done: Boolean, val waiting: Int = 0, val ownerName: String? = null, val cleanOnly: Boolean = false) {
    val title: String
        get() = when (step) {
            StartStep.Joined -> ownerName?.let { OctoStrings.t("family.start.joined_owner", "ownerName" to it) } ?: OctoStrings.t("family.start.joined")
            StartStep.Music -> if (waiting > 0) OctoStrings.pGrouped("family.start.waiting", waiting) else OctoStrings.t("family.start.bring_title")
            StartStep.Devices -> OctoStrings.t("family.start.devices_title")
        }

    val detail: String?
        get() = when (step) {
            StartStep.Joined -> null
            StartStep.Music -> when {
                waiting == 0 -> OctoStrings.t("family.start.bring_desc")
                !cleanOnly -> OctoStrings.t("family.start.turn_on_web")
                ownerName != null -> OctoStrings.t("family.start.ask_owner_named", "ownerName" to ownerName)
                else -> OctoStrings.t("family.start.ask_owner")
            }
            StartStep.Devices -> OctoStrings.t("family.start.devices_desc")
        }

    val action: String?
        get() = when (step) {
            StartStep.Joined -> null
            StartStep.Music -> OctoStrings.t("family.start.bring_button")
            StartStep.Devices -> OctoStrings.t("family.start.devices_button")
        }
}

data class GettingStarted(val items: List<StartItem>) {
    val current: StartItem get() = items.first { !it.done }

    val collapsed: Boolean get() = current.step == StartStep.Devices

    val collapsedLine: String get() = OctoStrings.t("family.start.collapsed")
}

val GETTING_STARTED_HIDE: String get() = OctoStrings.t("family.start.hide")
val GETTING_STARTED_DONE: String get() = OctoStrings.t("family.start.done")

fun gettingStarted(me: FamilyMe, devices: List<FamilyDevice>, hidden: Boolean): GettingStarted? {
    if (!me.managed || me.role == FamilyRole.Owner || hidden) return null
    val owner = me.ownerName?.trim()?.takeIf(String::isNotEmpty)
    val items = buildList {
        add(StartItem(StartStep.Joined, done = true, ownerName = owner))
        if (me.abilities.importPlaylists) {
            val imported = (me.listsImported ?: 0) > 0
            val waiting = if (imported) (me.songsWaiting ?: 0).coerceAtLeast(0) else 0
            add(StartItem(StartStep.Music, done = imported && waiting == 0, waiting = waiting, ownerName = owner, cleanOnly = me.abilities.cleanOnly))
        }
        add(StartItem(StartStep.Devices, done = devices.size >= 2))
    }
    return if (items.all { it.done }) null else GettingStarted(items)
}
