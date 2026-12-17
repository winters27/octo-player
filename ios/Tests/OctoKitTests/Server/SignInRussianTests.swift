import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Testing
@testable import OctoKit

/// The sign-in and join words in Russian, the rules the Russian words keep, and the language every
/// sign-in and join request names before an account exists.
@Suite struct SignInRussianTests {
    /// What may stay in Latin letters in a Russian sign-in word: brands, protocols, file kinds, and the
    /// field and page names a gateway shows in English on its own screens.
    static let kept = ["Cloudflare Zero Trust", "Cloudflare Access", "Service Auth", "Access", "Authentik", "Authelia", "Tailscale",
                       "Client Secret", "Client ID", "Tokens and App\u{00A0}passwords",
                       "Octo", "iPhone", "Wi-\u{2060}Fi", "https", "http", "API", "SHA-256", "RSA", "P-256", "P-384", "Ed25519",
                       ".p12", ".pfx", "CSV", "QR", "/\u{2060}rest/"]

    static func latinLeft(_ text: String) -> String {
        var rest = text.replacingOccurrences(of: #"\{[a-zA-Z0-9_]+\}"#, with: " ", options: .regularExpression)
        for word in kept { rest = rest.replacingOccurrences(of: word, with: " ") }
        return String(rest.filter { $0.isASCII && $0.isLetter })
    }

    @Test func everySignInAndGatewayWordReadsInRussian() {
        let signIn = OctoStrings.$taskLocale.withValue(.ru) { SignInWordsTests.swiftWords() }
        let gateway = OctoStrings.$taskLocale.withValue(.ru) { GatewayWordsTests.swiftWords() }
        #expect(signIn.count > 100 && gateway.count > 70)
        for (key, text) in signIn where key != "placeholder.home" {
            #expect(Self.latinLeft(text).isEmpty, "\(key): \(text)")
        }
        for (key, text) in gateway {
            #expect(Self.latinLeft(text).isEmpty, "\(key): \(text)")
        }
    }

    @Test func theHeadAndThePageWordsReadInRussian() {
        let heads = OctoStrings.$taskLocale.withValue(.ru) {
            [signInHead(.plain(host: nil), join: nil), signInHead(.add, join: nil), signInHead(.edit(name: "Дом"), join: nil),
             signInHead(.connection, join: nil), signInHead(.plain(host: nil), join: .invite), signInHead(.plain(host: nil), join: .handOver),
             signInHead(.plain(host: nil), join: .scan)]
        }
        for head in heads {
            #expect(Self.latinLeft(head.title + " " + head.line).isEmpty, "\(head)")
        }
        let words = OctoStrings.$taskLocale.withValue(.ru) {
            [SignInWords.localNetworkOff, SignInWords.tailscaleUnreachable, SignInWords.certNoPasswordOnPhone, SignInWords.certUnreadable,
             SignInWords.certSaved, SignInWords.badHeaders, SignInWords.certificateNotTrusted, SignInWords.trustDetail(SignInWords.thisPhone),
             KeepSecretsError.unreadCertificate.words, KeepSecretsError.unreadSaved.words, KeepSecretsError.unsaved.words,
             KeepSecretsError.halfSaved.words]
        }
        for text in words {
            #expect(Self.latinLeft(text).isEmpty, "\(text)")
        }
    }

    @Test func theGroupsNoteSaysAboveInRussianToo() {
        OctoStrings.$taskLocale.withValue(.ru) {
            let above = [OctoStrings.t("gateway.fill_above"), OctoStrings.t("gateway.otherwise_fill_above")]
            for gateway in Gateway.allCases {
                let failure = GatewayWords.failure(gateway, loginSent: false)
                let inGroup = GatewayWords.inGroup(failure)
                #expect(inGroup != failure, "\(gateway)")
                #expect(above.contains { inGroup.hasSuffix($0) }, "\(gateway): \(inGroup)")
                #expect(GatewayWords.inGroup(GatewayWords.failure(gateway, loginSent: true)) == GatewayWords.failure(gateway, loginSent: true))
            }
        }
    }

    @Test func aServersOwnRefusalShowsOnlyInTheLanguageItIsIn() {
        let refused = OctoError.server(code: 0, message: "Account locked")
        #expect(OctoStrings.$taskLocale.withValue(.en) { SignInWords.describe(refused) } == "The server said: Account locked")
        let russian = OctoStrings.$taskLocale.withValue(.ru) { SignInWords.describe(refused) }
        #expect(russian == catalog(.ru).get("signin.error.server_refused"))
        #expect(!russian.contains("Account locked"))
        #expect(OctoStrings.$taskLocale.withValue(.ru) { SignInWords.describe(OctoError.server(code: 0, message: " ")) }
            == catalog(.ru).get("signin.error.something_wrong"))
    }

    @Test func aKeptServersAccountLineFollowsTheLanguage() {
        let address = "https://music.example.com/"
        #expect(OctoStrings.$taskLocale.withValue(.en) { SignInWords.account(username: "mina", address: address) }
            == accountLine(username: "mina", address: address))
        #expect(OctoStrings.$taskLocale.withValue(.ru) { SignInWords.account(username: "mina", address: address) } == "mina на music.example.com")
        #expect(SignInWords.account(username: " ", address: address) == "music.example.com")
    }

    @Test func theRussianSignInWordsKeepTheHouseRules() {
        let ru = catalog(.ru)
        let en = catalog(.en)
        let keys = ru.stringKeys.filter { $0.hasPrefix("signin.") || $0.hasPrefix("gateway.") }
        #expect(keys.count >= 200)
        #expect(en.stringKeys.filter { $0.hasPrefix("signin.") || $0.hasPrefix("gateway.") } == keys)
        for key in keys {
            let text = ru.rawString(key) ?? ""
            #expect(!text.isEmpty, "\(key)")
            #expect(text != en.rawString(key) || Self.latinLeft(text).isEmpty, "\(key)")
            for banned in ["\"", "\u{201C}", "\u{201D}", "\u{0451}", "\u{0401}", "\u{2014}", "\u{2013}"] {
                #expect(!text.contains(banned), "\(key): \(banned)")
            }
        }
    }

    @Test func aFreshSignInAndAnInviteAskInTheAppsLanguage() async throws {
        let server = FakeServer()
        server.ok()
        server.enqueue(#"{"username":"alex","role":"Member"}"#)
        let client = server.joinClient()
        try await OctoStrings.$taskLocale.withValue(.ru) {
            _ = try await client.ping()
            _ = try await FamilyWeb(client: client).join(token: "t0ken", password: "a-long-secret", displayName: "Alex")
        }
        let asked = server.requests
        #expect(asked.count == 2)
        for request in asked {
            let language = request.headers.first { $0.key.caseInsensitiveCompare(octoLanguageHeader) == .orderedSame }?.value
            #expect(language == "ru", "\(request.path)")
        }
    }
}
