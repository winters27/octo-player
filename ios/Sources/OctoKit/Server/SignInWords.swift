import Foundation
import OctoWords
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The sign-in page's words and the words a sign-in that went wrong ends with, the same as the
/// phone and desktop apps' SignInWords. All three are checked against
/// fixtures/gateway/signin-words.json, where a template carries `{name}` in place of a name and a
/// blank name has a form of its own. Each word is a `signin.*` key, read in the language of the
/// moment.
public enum SignInWords {
    /// The page's title, by what brought the person to it. Adding and editing a kept server say
    /// their own heading instead.
    public static func title(_ visit: SignInVisit) -> String {
        switch visit {
        case .new: OctoStrings.t("signin.title.new")
        case .known: OctoStrings.t("signin.title.known")
        case .invite: OctoStrings.t("signin.title.invite")
        case .handOver: OctoStrings.t("signin.title.hand_over")
        case .scan: OctoStrings.t("signin.title.scan")
        case .connection: OctoStrings.t("signin.title.connection")
        }
    }

    /// The line under Welcome back: where a page that starts with a server filled in signs in, by
    /// that server's host alone; and which kept server is signed in to again, by its name.
    public static func musicAt(_ host: String) -> String { OctoStrings.t("signin.line.music_at", ["host": host]) }

    public static func signInTo(_ name: String) -> String { OctoStrings.t("signin.line.sign_in_to", ["server": name]) }

    /// A kept server's account line under its name: the username where it signs in, or the place
    /// alone when no username is kept.
    public static func account(username: String, address: String) -> String {
        let place = accountLine(username: "", address: address)
        let name = username.trimmingCharacters(in: .whitespacesAndNewlines)
        return name.isEmpty ? place : OctoStrings.t("signin.head.account", ["username": name, "address": place])
    }

    /// Advanced: its title, the line under it naming what is inside, and its three groups.
    public static var advanced: String { OctoStrings.t("signin.advanced.title") }
    /// The line keeps to one line on a 390 pt phone; at larger text a no-break space keeps its last
    /// two words together, so a wrapped line never ends on one word.
    public static var advancedLine: String { OctoStrings.t("signin.advanced.line") }
    public static var groupGettingThere: String { OctoStrings.t("signin.group.getting_there") }
    public static var groupSigningIn: String { OctoStrings.t("signin.group.signing_in") }
    public static var groupSpecialSetups: String { OctoStrings.t("signin.group.special_setups") }

    /// The rows' titles.
    public static var serverAddress: String { OctoStrings.t("signin.row.server_address") }
    public static var serverName: String { OctoStrings.t("signin.row.server_name") }
    public static var username: String { OctoStrings.t("signin.row.username") }
    public static var password: String { OctoStrings.t("signin.row.password") }
    public static var apiKey: String { OctoStrings.t("signin.row.api_key") }
    public static var yourName: String { OctoStrings.t("signin.row.your_name") }
    public static var passwordAgain: String { OctoStrings.t("signin.row.password_again") }
    public static var homeAddress: String { OctoStrings.t("signin.row.home_address") }
    public static var method: String { OctoStrings.t("signin.row.method") }
    public static var customHeaders: String { OctoStrings.t("signin.row.custom_headers") }
    public static var headerName: String { OctoStrings.t("signin.row.header_name") }
    public static var headerValue: String { OctoStrings.t("signin.row.header_value") }
    public static var addHeader: String { OctoStrings.t("signin.add_header") }

    /// What an empty field shows: one that must be filled in, a secret whose saved value stays, an
    /// example home address, and examples of a name.
    public static var required: String { OctoStrings.t("signin.placeholder.required") }
    public static var unchanged: String { OctoStrings.t("signin.placeholder.unchanged") }
    public static let homePlaceholder = "192.168.1.20:4533"
    public static var namePlaceholder: String { OctoStrings.t("signin.placeholder.name") }

    /// The quiet tag after the name of a field that may stay empty, and that field's name as
    /// VoiceOver says it, the tag included.
    public static var optionalTag: String { OctoStrings.t("signin.tag.optional") }

    public static func optionalName(_ title: String) -> String { OctoStrings.t("signin.tag.optional_name", ["title": title]) }

    /// What the home address and the custom headers are for, and the danger note for an API key
    /// over plain http across the internet.
    public static var homeNote: String { OctoStrings.t("signin.note.home") }
    public static var headersDescription: String { OctoStrings.t("signin.description.headers") }
    public static var apiKeyInTheOpen: String { OctoStrings.t("signin.note.api_key_in_the_open") }

    /// The Method choice: each way of signing in, and the line under it in the list.
    /// `takesApiKeys` is nil until the server is known.
    public static func methodLabel(_ mode: AuthMode) -> String {
        switch mode {
        case .token: OctoStrings.t("signin.method.token")
        case .legacyPassword: OctoStrings.t("signin.method.legacy_password")
        case .apiKey: OctoStrings.t("signin.method.api_key")
        }
    }

    public static func methodHelper(_ mode: AuthMode, takesApiKeys: Bool?) -> String {
        switch mode {
        case .token: OctoStrings.t("signin.method.helper.token")
        case .legacyPassword: OctoStrings.t("signin.method.helper.legacy_password")
        case .apiKey: takesApiKeys == true ? OctoStrings.t("signin.method.helper.api_key_known") : OctoStrings.t("signin.method.helper.api_key")
        }
    }

    /// The name a header row's Remove button reads: the row's name, trimmed, or none for a row
    /// still blank.
    public static func removeHeader(_ name: String) -> String {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return trimmed.isEmpty ? OctoStrings.t("signin.remove_header.blank") : OctoStrings.t("signin.remove_header.named", ["header": trimmed])
    }

    /// What a sign-in that went wrong says.
    public static var unreachable: String { OctoStrings.t("signin.error.unreachable") }
    public static var restarting: String { OctoStrings.t("signin.error.restarting") }
    public static var notMusic: String { OctoStrings.t("signin.error.not_music") }
    public static var wrongPassword: String { OctoStrings.t("signin.error.wrong_password") }
    public static var wayRefused: String { OctoStrings.t("signin.error.way_refused") }
    public static var somethingWrong: String { OctoStrings.t("signin.error.something_wrong") }
    public static var badAddress: String { OctoStrings.t("signin.error.bad_address") }
    public static var badHomeAddress: String { OctoStrings.t("signin.error.bad_home_address") }
    public static var missingSecret: String { OctoStrings.t("signin.error.missing_secret") }
    public static var gone: String { OctoStrings.t("signin.error.gone") }
    public static var badHeaders: String { OctoStrings.t("signin.error.bad_headers") }
    public static var notTrusted: String { OctoStrings.t("signin.trust.refused") }
    public static var certificateNotTrusted: String { OctoStrings.t("signin.error.certificate_untrusted") }

    public static func alreadyKept(_ name: String) -> String {
        OctoStrings.t("signin.error.already_kept", ["server": name])
    }

    /// A search for the server that found none: over https and http where the address names a port,
    /// on the usual ports too where it names none, and never over http for a server that used https
    /// before.
    public static func nowhere(_ address: String) -> String {
        OctoStrings.t("signin.search.nowhere", ["address": address])
    }

    public static func nowhereOnPorts(_ address: String) -> String {
        OctoStrings.t("signin.search.nowhere_on_ports", ["address": address])
    }

    public static func usedHttps(_ address: String) -> String {
        OctoStrings.t("signin.search.used_https", ["address": address])
    }

    /// Nil where the plain words say it as well.
    public static func missed(_ search: AddressSearch) -> String? {
        let address = namedAddress(search.otherwise)
        if search.usedHttps { return usedHttps(address) }
        if !search.triesPlain { return nil }
        return search.triesUsualPorts ? nowhereOnPorts(address) : nowhere(address)
    }

    /// The phone kept the app off the home network. The iPhone's alone, so not among the shared words.
    public static var localNetworkOff: String { OctoStrings.t("signin.error.local_network_off") }

    /// Tailscale did not become reachable in time. The iPhone's alone, so not among the shared words.
    public static var tailscaleUnreachable: String { OctoStrings.t("signin.error.tailscale_unreachable") }

    /// The question before plain http is used where the person has to agree: across the internet, and
    /// at home once they picked https.
    public static var plainTitle: String { OctoStrings.t("signin.plain.title") }
    public static var plainConfirm: String { OctoStrings.t("signin.plain.confirm") }

    public static func plainDetail(_ address: String, home: Bool, mode: AuthMode) -> String {
        if home { return OctoStrings.t("signin.plain.detail.home", ["address": address]) }
        switch mode {
        case .legacyPassword: return OctoStrings.t("signin.plain.detail.legacy_password", ["address": address])
        case .apiKey: return OctoStrings.t("signin.plain.detail.api_key", ["address": address])
        case .token: return OctoStrings.t("signin.plain.detail.token", ["address": address])
        }
    }

    public static func plainRefused(_ address: String) -> String { OctoStrings.t("signin.plain.refused", ["address": address]) }

    /// A server that cannot check a token, and one that needs the password itself where it would
    /// cross the internet unencrypted.
    public static var legacyHint: String { OctoStrings.t("signin.legacy.hint") }
    public static var legacyUnsafe: String { OctoStrings.t("signin.legacy.unsafe") }

    /// The client certificate row, and the popup that asks for its file's password.
    public static var certTitle: String { OctoStrings.t("signin.cert.title") }
    public static var certNone: String { OctoStrings.t("signin.cert.none") }
    public static var certChoose: String { OctoStrings.t("signin.cert.choose") }
    public static var certChange: String { OctoStrings.t("signin.cert.change") }
    public static var certRemove: String { OctoStrings.t("signin.cert.remove") }
    public static var certSaved: String { OctoStrings.t("signin.cert.saved") }
    public static var certPasswordTitle: String { OctoStrings.t("signin.cert.password.title") }
    public static var certPasswordHint: String { OctoStrings.t("signin.cert.password.hint") }
    public static var certPasswordField: String { OctoStrings.t("signin.cert.password.field") }
    public static var certPasswordUse: String { OctoStrings.t("signin.cert.password.use") }
    /// The iPhone's password question says this after its hint: the question opens only once the
    /// file did not open with an empty password, so a file saved with none has to be exported again
    /// with one. The iPhone's alone, so not among the shared words.
    public static var certNoPasswordOnPhone: String { OctoStrings.t("signin.cert.no_password_on_phone") }
    /// A picked file that did not open with the password typed for it. The iPhone's alone.
    public static var certUnreadable: String { OctoStrings.t("signin.cert.unreadable") }

    public static func certificateLine(_ name: String, date: String) -> String {
        OctoStrings.t("signin.cert.line", ["certificate": name, "date": date])
    }

    /// A server that asked for a client certificate, or turned one down.
    public static var certAsked: String { OctoStrings.t("signin.cert.asked") }
    public static var certRefused: String { OctoStrings.t("signin.cert.refused") }

    /// A certificate file refused when it is picked.
    public static var certKeyKind: String { OctoStrings.t("signin.cert.key_kind") }
    public static var certWrongPassword: String { OctoStrings.t("signin.cert.wrong_password") }
    public static var certNotAFile: String { OctoStrings.t("signin.cert.not_a_file") }
    public static var certNoKey: String { OctoStrings.t("signin.cert.no_key") }
    public static var certNotForClients: String { OctoStrings.t("signin.cert.not_for_clients") }
    public static var certExpired: String { OctoStrings.t("signin.cert.expired") }
    public static var certNotYetValid: String { OctoStrings.t("signin.cert.not_yet_valid") }
    public static var certTooBig: String { OctoStrings.t("signin.cert.too_big") }

    /// A family link refused by the form it came to, and the words for an outside link or one of
    /// Octo's own sign-in asks while a sign-in is open.
    public static var linkWhileBusy: String { OctoStrings.t("signin.link.while_busy") }
    public static var linkForAnotherAccount: String { OctoStrings.t("signin.link.for_another_account") }
    public static var linkForAnotherServer: String { OctoStrings.t("signin.link.for_another_server") }
    public static var codeElsewhere: String { OctoStrings.t("signin.link.code_elsewhere") }
    public static var linkAfterAddressChange: String { OctoStrings.t("signin.link.after_address_change") }
    public static var linkWhileSignInOpen: String { OctoStrings.t("signin.link.while_sign_in_open") }

    public static func askWhileSignInOpen(_ name: String) -> String { OctoStrings.t("signin.link.ask_while_sign_in_open", ["server": name]) }

    /// The question about a server certificate the device does not trust: asked while signing in,
    /// and again in use when a host Octo trusted a certificate for shows a different one.
    public static var trustTitle: String { OctoStrings.t("signin.trust.title") }
    public static var trustChangedTitle: String { OctoStrings.t("signin.trust.changed.title") }
    public static var trustHost: String { OctoStrings.t("signin.trust.host") }
    public static var trustFingerprint: String { OctoStrings.t("signin.trust.fingerprint") }
    public static var trustConfirm: String { OctoStrings.t("signin.trust.confirm") }
    /// The device word the iPhone's trust question names itself by.
    public static var thisPhone: String { OctoStrings.t("signin.trust.device_phone") }

    /// `device` is the device word, "phone" or "computer" in English.
    public static func trustDetail(_ device: String) -> String {
        OctoStrings.t("signin.trust.detail", ["device": device])
    }

    public static var trustChangedDetail: String { OctoStrings.t("signin.trust.changed.detail") }

    /// The words for any error a sign-in can end with.
    public static func describe(_ error: Error) -> String {
        if let octo = error as? OctoError {
            switch octo {
            case .wrongCredentials: return wrongPassword
            case .authUnsupported(41, _): return legacyHint
            case .authUnsupported: return wayRefused
            case .notFound(let message), .server(_, let message):
                return serverSaid(message)
            case .notSubsonic(let gateway?, let loginSent), .http(_, let gateway?, let loginSent):
                return GatewayWords.failure(gateway, loginSent: loginSent)
            case .notSubsonic: return notMusic
            case .http(let status, _, _):
                return [502, 503, 504, 520, 521, 522, 523, 524, 530].contains(status) ? restarting : notMusic
            }
        }
        if error is URLError { return unreachable }
        return somethingWrong
    }

    static func serverSaid(_ message: String) -> String {
        let words = ServerWords(message)
        if words.isBlank { return somethingWrong }
        guard words.speaks(OctoStrings.shared.currentLocale) else { return OctoStrings.t("signin.error.server_refused") }
        return OctoStrings.t("signin.error.server_said", ["message": message])
    }
}
