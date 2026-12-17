package app.winters.octo.ui.family

import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.FamilyLinkChoices
import java.time.Instant

// The words and rules of the family popups and sheets (an invite, a
// sign-in handed to another device, and the Your login card), the same on
// the phone and the desktop.

// A new member's invite popup, or the new sign-in link after a manager
// resets a member's password: who it is for, their link once made, and how
// asking for a new one goes.
data class InviteSheet(
    val name: String,
    val username: String,
    val url: String?,
    val loading: Boolean = false,
    val failed: Boolean = false,
    // The invite's two links, when the server gives them.
    val links: FamilyLinkChoices? = null,
    val anywhereAvailable: Boolean = true,
    // The server has no public address: the link works only at home.
    val homeOnly: Boolean = false,
    // Whether they may listen away from home.
    val awayAllowed: Boolean = true,
    // A reset: the member had a password, which no longer works.
    val reset: Boolean = false,
    val days: Int = INVITE_DAYS,
    val id: Int = 0,
) {
    val title: String
        get() = if (reset) OctoStrings.t("family.invite.title_reset", "name" to name) else OctoStrings.t("family.invite.title", "name" to name)

    val subtitle: String get() = inviteLifetime(days)

    val error: String? get() = if (failed) LINK_FAILED else null

    val next: String get() = inviteNext(name, reset)

    val options: LinkOptions get() = inviteLinkOptions(url, links, anywhereAvailable, homeOnly, awayAllowed)

    override fun toString() = "InviteSheet(name=$name, loading=$loading, reset=$reset)"
}

const val INVITE_DAYS = 7

// When `expires` (an ISO time) falls, in milliseconds, or null without one.
fun expiresAtMs(expires: String?): Long? = expires?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

// Seconds left until `expires` (an ISO time), or null when the server set
// no expiry.
fun secondsLeft(expires: String?, now: Instant): Long? {
    val at = expires?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    return (at.epochSecond - now.epochSecond).coerceAtLeast(0)
}

// "9:42": minutes and seconds.
fun minutesSeconds(seconds: Long): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

// The header's line under the title: "Works once · expires in 1:42", or
// without an expiry "Works once". At the end a new code is on its way.
fun countdownLine(seconds: Long?): String = when {
    seconds == null -> OctoStrings.t("family.handover.works_once")
    seconds <= 0 -> OctoStrings.t("family.handover.works_once_renewing")
    else -> OctoStrings.t("family.handover.works_once_expires", "time" to minutesSeconds(seconds))
}

// Under 30 seconds the countdown shows in the warning color.
fun countdownWarns(seconds: Long?): Boolean = seconds != null && seconds < 30

// What a screen reader is told about the countdown: only near the end,
// so it is not read every second.
fun countdownAnnouncement(seconds: Long?): String? = when {
    seconds == null -> null
    seconds <= 0 -> OctoStrings.t("family.handover.code_expired")
    seconds <= 30 -> OctoStrings.t("family.handover.thirty_seconds")
    else -> null
}

// A long text with its middle left out, so its start and its end show.
fun middleEllipsized(text: String, max: Int = 48): String {
    if (text.length <= max) return text
    val keep = max - 1
    val head = (keep + 1) / 2
    val tail = keep - head
    return text.take(head) + "…" + text.takeLast(tail)
}

// A link as a popup shows it: where it goes, without the scheme, then its
// middle left out and its telling end kept, the first part after #:
// "music.example.com/family/join…#invite=tok_sam". The whole link is in the
// tooltip and what is copied.
fun shownLink(url: String, max: Int = 52): String {
    val bare = url.substringAfter("://")
    val base = bare.substringBefore('#').removeSuffix("/")
    val first = bare.substringAfter('#', "").substringBefore('&').take(20)
    if (first.isEmpty()) return middleEllipsized(base, max)
    val tail = "…#$first"
    val room = (max - tail.length).coerceAtLeast(10)
    if (base.length <= room) return base + tail
    // Cut at a slash, so the address keeps whole parts: "music.example.com…#t=x".
    val cut = base.take(room)
    val slash = cut.lastIndexOf('/')
    return (if (slash > 0) cut.take(slash) else cut) + tail
}

// A server address as people read it: no scheme, no slash at the end.
fun shownServer(server: String): String = server.substringAfter("://").removeSuffix("/")

// The server a family link goes to, path and all: everything before
// /family/. A bare address is its own server.
fun linkServer(url: String): String? =
    url.substringBefore('#').substringBefore("/family/").removeSuffix("/").takeIf { it.contains("://") }

val INVITE_SUBTITLE: String get() = inviteLifetime(INVITE_DAYS)

fun inviteLifetime(days: Int): String = OctoStrings.pGrouped("family.invite.lifetime", days)

fun inviteCaption(name: String): String = OctoStrings.t("family.invite.scans", "name" to name)

fun inviteNext(name: String, reset: Boolean = false): String =
    if (reset) OctoStrings.t("family.invite.next_reset", "name" to name) else OctoStrings.t("family.invite.next_join", "name" to name)

fun inviteHereTitle(name: String): String = OctoStrings.t("family.invite.here", "name" to name)

fun inviteElsewhereTitle(name: String): String = OctoStrings.t("family.invite.elsewhere", "name" to name)

val SEND_IN_A_MESSAGE: String get() = OctoStrings.t("family.invite.send_message")

fun inviteReachQuestion(name: String): String = OctoStrings.t("family.invite.away_question", "name" to name)

fun inviteReachLabel(reach: LinkReach): String = when (reach) {
    LinkReach.Anywhere -> OctoStrings.t("family.invite.anywhere")
    LinkReach.Home -> OctoStrings.t("family.invite.only_home")
}

fun inviteHomeLine(name: String): String = OctoStrings.t("family.invite.home_address", "name" to name)

data class FarPanel(val title: String, val line: String, val setAddressFirst: Boolean = false)

fun farPanel(name: String, options: LinkOptions, reach: LinkReach): FarPanel {
    val homeOnly = options.home != null && options.linkFor(reach) == options.home
    return when {
        !homeOnly -> FarPanel(inviteElsewhereTitle(name), SEND_IN_A_MESSAGE)
        !options.awayAllowed -> FarPanel(OctoStrings.t("family.invite.send_to", "name" to name), OctoStrings.t("family.invite.home_only_member", "name" to name))
        options.choosable && options.anywhereAvailable ->
            FarPanel(OctoStrings.t("family.invite.send_to", "name" to name), OctoStrings.t("family.invite.home_wifi_pick"))
        else -> FarPanel(OctoStrings.t("family.invite.send_to", "name" to name), OctoStrings.t("family.invite.home_wifi"), setAddressFirst = true)
    }
}

val SEND_NEW_LINK: String get() = OctoStrings.t("family.invite.new_link")
val COPIED: String get() = OctoStrings.t("family.invite.copied")
val LINK_FAILED: String get() = OctoStrings.t("family.invite.link_failed")
val TRY_AGAIN: String get() = OctoStrings.t("family.common.try_again")
val MORE_BELOW: String get() = OctoStrings.t("family.common.more_below")
val MAKE_NEW_CODE: String get() = OctoStrings.t("family.handover.make_new_code")
val STILL_THERE: String get() = OctoStrings.t("family.handover.still_there")
val NEW_CODE: String get() = OctoStrings.t("family.handover.new_code")
val RENEW_FAILED: String get() = OctoStrings.t("family.handover.renew_failed")

// Which of a link's two forms shows: through the server's outside address,
// which works anywhere, or through its home address.
enum class LinkReach {
    Anywhere,
    Home,
    ;

    val label: String
        get() = when (this) {
            Anywhere -> OctoStrings.t("family.reach.anywhere")
            Home -> OctoStrings.t("family.reach.home")
        }
}

// The question over the two choices: the new device is one's own, or
// someone else's.
fun reachQuestion(own: Boolean): String = if (own) OctoStrings.t("family.reach.question_own") else OctoStrings.t("family.reach.question_other")

// The line under the choices: which address the link goes through.
fun reachLine(reach: LinkReach, options: LinkOptions): String? {
    val link = options.linkFor(reach) ?: return null
    val server = linkServer(link) ?: return null
    return if (reach == LinkReach.Home && options.home != null) {
        OctoStrings.t("family.reach.uses_home", "host" to shownServer(server))
    } else {
        OctoStrings.t("family.reach.uses", "address" to originOf(server))
    }
}

// An address's scheme and host, without a path: "https://music.example.com".
private fun originOf(server: String): String {
    val scheme = server.substringBefore("://", "https")
    return "$scheme://" + server.substringAfter("://").substringBefore('/')
}

// A link's two forms, as the server answered them, and whether the person
// it is for may listen away from home at all.
data class LinkOptions(
    val anywhere: String?,
    val home: String?,
    val anywhereAvailable: Boolean = true,
    val awayAllowed: Boolean = true,
) {
    // The choice shows when there are two ways to choose between.
    val choosable: Boolean get() = awayAllowed && home != null

    // Anywhere when it can be had, else home.
    val default: LinkReach
        get() = if (home == null || (awayAllowed && anywhereAvailable && anywhere != null)) LinkReach.Anywhere else LinkReach.Home

    // The link for a choice; null for Anywhere before the server has an
    // outside address.
    fun linkFor(reach: LinkReach): String? = when {
        home == null -> anywhere
        reach == LinkReach.Home || !awayAllowed -> home
        anywhereAvailable -> anywhere
        else -> null
    }

    override fun toString() = "LinkOptions(anywhereAvailable=$anywhereAvailable, awayAllowed=$awayAllowed)"
}

// An invite's links: the server's two when it gives them, else the one
// link, which is home only when the server says so.
fun inviteLinkOptions(url: String?, choices: FamilyLinkChoices?, anywhereAvailable: Boolean, homeOnly: Boolean, awayAllowed: Boolean = true): LinkOptions {
    if (choices != null) return LinkOptions(choices.anywhere, choices.home, anywhereAvailable && choices.anywhere != null && !homeOnly, awayAllowed)
    return if (homeOnly || !anywhereAvailable) LinkOptions(null, url, false, awayAllowed) else LinkOptions(url, null, true, awayAllowed)
}

// In place of a QR code when the outside address is missing.
val SET_OUTSIDE_FIRST: String get() = OctoStrings.t("family.invite.set_address_first")
val ASK_OWNER_OUTSIDE: String get() = OctoStrings.t("family.invite.ask_owner_address")
val OPEN_STATUS: String get() = OctoStrings.t("family.invite.open_status")

// The dashboard's Status page, where the owner sets the outside address.
fun dashboardStatusPage(server: String): String = "${server.trim().removeSuffix("/")}/admin/#status"

val ALLOW_AWAY: String get() = OctoStrings.t("family.add.allow_away")
val ALLOW_AWAY_LINE: String get() = OctoStrings.t("family.add.allow_away_line")

// How long "Copied" shows after a copy, and "New code" after a renewal.
const val COPIED_MS = 2_000L
const val NEW_CODE_MS = 3_000L

// How to sign in from an app, by app: a few numbered steps each. Octo
// comes first; every other Subsonic app takes the same login.
data class AppSteps(val app: String, val steps: List<String>)

fun loginSteps(server: String, username: String): List<AppSteps> = listOf(
    AppSteps(
        "Octo",
        listOf(
            OctoStrings.t("family.login.octo_step_open"),
            OctoStrings.t("family.login.octo_step_type", "server" to server, "username" to username),
            OctoStrings.t("family.login.octo_step_password"),
        ),
    ),
    AppSteps(
        "Symfonium",
        listOf(
            OctoStrings.t("family.login.symfonium_step_open"),
            OctoStrings.t("family.login.symfonium_step_type", "server" to server, "username" to username),
            OctoStrings.t("family.login.symfonium_step_password"),
        ),
    ),
    AppSteps(
        "Feishin",
        listOf(
            OctoStrings.t("family.login.feishin_step_open"),
            OctoStrings.t("family.login.feishin_step_type", "server" to server, "username" to username),
            OctoStrings.t("family.login.feishin_step_password"),
        ),
    ),
    AppSteps(
        "Amperfy",
        listOf(
            OctoStrings.t("family.login.amperfy_step_server", "server" to server),
            OctoStrings.t("family.login.amperfy_step_login", "username" to username),
        ),
    ),
    AppSteps(
        "Substreamer",
        listOf(
            OctoStrings.t("family.login.substreamer_step_open"),
            OctoStrings.t("family.login.substreamer_step_type", "server" to server, "username" to username),
        ),
    ),
    AppSteps(
        "Tempo",
        listOf(
            OctoStrings.t("family.login.tempo_step_type", "server" to server, "username" to username),
            OctoStrings.t("family.login.tempo_step_password"),
        ),
    ),
)
