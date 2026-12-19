package app.winters.octo.connection

import app.winters.octo.i18n.OctoStrings
import app.winters.octo.subsonic.SubsonicException
import app.winters.octo.subsonic.gateway.Gateway
import app.winters.octo.subsonic.gateway.GatewayKind

// Every word the phone and desktop apps say about a sign-in page in front
// of a server, read from the catalog (gateway.*) when it is shown. The
// iPhone app says the same; the English catalog values are checked against
// fixtures/gateway/words.json.
object GatewayWords {
    val LABEL_SECTION: String get() = OctoStrings.t("gateway.label_section")
    val LABEL_CAPTION: String get() = OctoStrings.t("gateway.label_caption")
    val LABEL_CLIENT_ID: String get() = OctoStrings.t("gateway.label_client_id")
    val LABEL_CLIENT_SECRET: String get() = OctoStrings.t("gateway.label_client_secret")
    val JOIN_HINT: String get() = OctoStrings.t("gateway.join_hint")
    val SHARE_LINE: String get() = OctoStrings.t("gateway.share_line")
    val PLAY_FAILURE: String get() = OctoStrings.t("gateway.play_failure")
    val NEEDS_HTTPS: String get() = OctoStrings.t("gateway.needs_https")
    val ROW_NEEDS_HTTPS: String get() = OctoStrings.t("gateway.row_needs_https")
    val PROBLEM_BOTH_PASSWORD: String get() = OctoStrings.t("gateway.problem_both_password")
    val PROBLEM_BOTH_TOKEN: String get() = OctoStrings.t("gateway.problem_both_token")
    val PROBLEM_COLON: String get() = OctoStrings.t("gateway.problem_colon")
    val PROBLEM_CONTROL: String get() = OctoStrings.t("gateway.problem_control")
    val PROBLEM_RESERVED_ROW: String get() = OctoStrings.t("gateway.problem_reserved_row")

    // The line under Sign in while the sign-in page's group calls out a
    // failure: a button that brings the group back into view. A no-break
    // space keeps its last two words together, so a wrapped line never ends
    // on one word.
    val POINTER: String get() = OctoStrings.t("gateway.pointer")

    fun name(gateway: Gateway): String = when (gateway) {
        Gateway.Authentik -> OctoStrings.t("gateway.name_authentik")
        Gateway.Authelia -> OctoStrings.t("gateway.name_authelia")
        Gateway.CloudflareAccess -> OctoStrings.t("gateway.name_cloudflare_access")
        Gateway.PasswordPrompt -> OctoStrings.t("gateway.name_password_prompt")
        Gateway.SignInPage -> OctoStrings.t("gateway.name_sign_in_page")
    }

    // What answered in the server's place, and what to do. `loginSent`: the
    // app's own sign-in for it went along, and it said no.
    fun failure(gateway: Gateway, loginSent: Boolean): String = if (loginSent) {
        when (gateway) {
            Gateway.Authentik -> OctoStrings.t("gateway.refused_authentik")
            Gateway.Authelia -> OctoStrings.t("gateway.refused_authelia")
            Gateway.CloudflareAccess -> OctoStrings.t("gateway.refused_cloudflare_access")
            Gateway.PasswordPrompt -> OctoStrings.t("gateway.refused_password_prompt")
            Gateway.SignInPage -> OctoStrings.t("gateway.refused_sign_in_page")
        }
    } else {
        when (gateway) {
            Gateway.Authentik -> "${OctoStrings.t("gateway.in_front_authentik")} ${OctoStrings.t("gateway.fill_under_advanced")}"
            Gateway.Authelia -> "${OctoStrings.t("gateway.in_front_authelia")} ${OctoStrings.t("gateway.fill_under_advanced")}"
            Gateway.CloudflareAccess -> "${OctoStrings.t("gateway.in_front_cloudflare_access")} ${OctoStrings.t("gateway.fill_under_advanced")}"
            Gateway.PasswordPrompt -> "${OctoStrings.t("gateway.in_front_password_prompt")} ${OctoStrings.t("gateway.fill_under_advanced")}"
            Gateway.SignInPage -> "${OctoStrings.t("gateway.in_front_sign_in_page")} ${OctoStrings.t("gateway.otherwise_fill_under_advanced")}"
        }
    }

    // A failure's words as the sign-in page group's own error note shows
    // them, under the fields it names: "under Advanced" there reads "above",
    // kept with "fields" so it never ends a wrapped note alone.
    fun inGroup(text: String): String = text
        .replace(OctoStrings.t("gateway.otherwise_fill_under_advanced"), OctoStrings.t("gateway.otherwise_fill_above"))
        .replace(OctoStrings.t("gateway.fill_under_advanced"), OctoStrings.t("gateway.fill_above"))

    // The same, short enough for a server's row in the list.
    fun row(gateway: Gateway, loginSent: Boolean): String =
        if (loginSent) OctoStrings.t("gateway.row_refused", "gateway" to name(gateway)) else OctoStrings.t("gateway.row_in_front", "gateway" to name(gateway))

    // How to fill in the fields for that gateway.
    fun hint(gateway: Gateway): String = when (gateway) {
        Gateway.Authentik -> OctoStrings.t("gateway.hint_authentik")
        Gateway.Authelia -> OctoStrings.t("gateway.hint_authelia")
        Gateway.CloudflareAccess -> OctoStrings.t("gateway.hint_cloudflare_access")
        Gateway.PasswordPrompt -> OctoStrings.t("gateway.hint_password_prompt")
        Gateway.SignInPage -> OctoStrings.t("gateway.hint_sign_in_page")
    }

    // The note under the sign-in page group when a kind is picked and no
    // sign-in page was met: how to get a service token. Null when there is
    // nothing to add.
    fun tip(kind: GatewayKind): String? = if (kind == GatewayKind.CloudflareToken) hint(Gateway.CloudflareAccess) else null

    fun kindLabel(kind: GatewayKind): String = when (kind) {
        GatewayKind.None -> OctoStrings.t("gateway.kind_none")
        GatewayKind.Password -> OctoStrings.t("gateway.kind_password")
        GatewayKind.CloudflareToken -> OctoStrings.t("gateway.kind_service_token")
    }

    // The line under a kind in the choice: what each is for. None has none.
    fun kindHelper(kind: GatewayKind): String? = when (kind) {
        GatewayKind.None -> null
        GatewayKind.Password -> OctoStrings.t("gateway.kind_password_helper")
        GatewayKind.CloudflareToken -> name(Gateway.CloudflareAccess)
    }

    // The names of a kind's two field rows: Cloudflare's own for a service
    // token, the met sign-in page's own when it is one whose words are
    // known, and otherwise names that never read like the server's own
    // username and password.
    fun fieldLabels(kind: GatewayKind, detected: Gateway?): Pair<String, String> = when {
        kind == GatewayKind.CloudflareToken -> LABEL_CLIENT_ID to LABEL_CLIENT_SECRET
        detected == Gateway.Authentik -> OctoStrings.t("gateway.field_authentik_username") to OctoStrings.t("gateway.field_app_password")
        detected == Gateway.Authelia -> OctoStrings.t("gateway.field_authelia_username") to OctoStrings.t("gateway.field_authelia_password")
        else -> OctoStrings.t("gateway.field_page_username") to OctoStrings.t("gateway.field_page_password")
    }

    // The words for an error a sign-in page in front of the server caused,
    // or null when none did.
    fun failureFor(error: Throwable): String? {
        val page = error as? SubsonicException.NotSubsonic ?: return null
        return page.gateway?.let { failure(it, page.loginSent) }
    }
}
