import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Testing
@testable import OctoKit

/// The language header every server request carries, and the server's words read with the
/// language they came in (PLAN §4.14b A1, A2; §4.14f F6).
@Suite struct ServerWordsTests {
    private struct Heard: Decodable {
        let note: String
        let language: String

        enum CodingKeys: String, CodingKey { case note }

        init(from decoder: Decoder) throws {
            let c = try decoder.container(keyedBy: CodingKeys.self)
            note = try c.decode(String.self, forKey: .note)
            language = decoder.serverLanguage
        }
    }

    private static func reply(_ body: String, language: String?) -> FakeServer.Reply {
        var headers = ["Content-Type": "application/json"]
        if let language { headers["Content-Language"] = language }
        return FakeServer.Reply(status: 200, body: Data(body.utf8), headers: headers)
    }

    @Test func aLanguageTagReadsAsItsPrimarySubtag() {
        #expect(primaryLanguage(nil) == "en")
        #expect(primaryLanguage("") == "en")
        #expect(primaryLanguage("  ") == "en")
        #expect(primaryLanguage("ru") == "ru")
        #expect(primaryLanguage("RU-ru") == "ru")
        #expect(primaryLanguage("ru_RU") == "ru")
        #expect(primaryLanguage(" en-US ") == "en")
        #expect(primaryLanguage("ru, en") == "ru")
    }

    @Test func theServersWordsShowOnlyInTheirOwnLanguage() {
        let russian = ServerWords("Готово на сервере", language: "ru-RU")
        #expect(russian.shown("common.ok", catalog: catalog(.ru)) == "Готово на сервере")
        #expect(russian.shown("common.ok", catalog: catalog(.en)) == "OK")
        let unmarked = ServerWords("Done on the server")
        #expect(unmarked.language == "en")
        #expect(unmarked.shown("common.ok", catalog: catalog(.en)) == "Done on the server")
        #expect(unmarked.shown("common.ok", catalog: catalog(.ru)) == catalog(.ru).get("common.ok"))
        #expect(ServerWords("  ", language: "ru").shown("common.ok", catalog: catalog(.ru)) == catalog(.ru).get("common.ok"))
    }

    @Test func onlyTheServersOwnRefusalsCarryWords() {
        let said = ServerSaid(failure: .server(code: 0, message: "Нет"), words: ServerWords("Нет", language: "ru"))
        #expect(ServerWords.of(said) == ServerWords("Нет", language: "ru"))
        #expect(ServerWords.of(SubsonicError.server(code: 0, message: "No")) == ServerWords("No"))
        #expect(ServerWords.of(SubsonicError.notFound("Gone")) == ServerWords("Gone"))
        #expect(ServerWords.of(SubsonicError.server(code: 0, message: " ")) == nil)
        #expect(ServerWords.of(SubsonicError.unreachable("offline", certificate: false)) == nil)
        #expect(ServerWords.of(SubsonicError.notSubsonic("page", status: 502)) == nil)
        #expect(ServerWords.of(URLError(.timedOut)) == nil)
        #expect(SubsonicError(said) == .server(code: 0, message: "Нет"))
        #expect(plainError(said) as? OctoError == .server(code: 0, message: "Нет"))
    }

    @Test func aKeptSentenceRendersInTheCatalogItIsShownIn() {
        #expect(Said.key("common.ok").text(catalog(.ru)) == catalog(.ru).get("common.ok"))
        #expect(Said.count("count.songs", 1_234).text(catalog(.en)) == "1,234 songs")
        #expect(Said.count("count.songs", 1_234).text(catalog(.ru)) == "1\u{00A0}234 песни")
        let words = ServerWords("Готово", language: "ru")
        #expect(Said.server(words, fallback: "common.ok").text(catalog(.ru)) == "Готово")
        #expect(Said.server(words, fallback: "common.ok").text(catalog(.en)) == "OK")
        #expect(Said.joined([.key("common.ok"), .key("common.on")]).text(catalog(.en)) == "OK On")
        #expect(Said.failure(SubsonicError.unreachable("x", certificate: false), fallback: "common.error") == .key("common.error"))
        #expect(Said.failure(SubsonicError.server(code: 0, message: "No"), fallback: "common.error")
            == .server(ServerWords("No"), fallback: "common.error"))
    }

    @Test func theLanguageGoesOnlyToTheServersOwnAddresses() {
        let client = SubsonicClient(baseURL: URL(string: "https://music.example.com")!, credentials: Credentials(username: "a", password: "b"),
                                    device: DeviceIdentity(id: "d", name: "n"), appVersion: "1.0")
        OctoStrings.$taskLocale.withValue(.ru) {
            #expect(client.headers(for: URL(string: "https://music.example.com/rest/ping")!)[octoLanguageHeader] == "ru")
            #expect(client.headers(for: URL(string: "https://cdn.example.net/cover.jpg")!)[octoLanguageHeader] == nil)
            #expect(SubsonicClient.languageCode == "ru")
        }
        OctoStrings.$taskLocale.withValue(.en) {
            #expect(client.headers(for: URL(string: "https://music.example.com/rest/ping")!)[octoLanguageHeader] == "en")
        }
    }

    @Test func twoCallsOnOneClientNameTheLanguageOfTheirMoment() async throws {
        let server = FakeServer()
        let client = server.client()
        server.ok()
        server.ok()
        try await OctoStrings.$taskLocale.withValue(.ru) { try await client.answerOK("ping") }
        try await OctoStrings.$taskLocale.withValue(.en) { try await client.answerOK("ping") }
        #expect(server.requests.map { $0.headers[octoLanguageHeader] } == ["ru", "en"])
    }

    @Test func aHeardRefusalCarriesTheAnswersLanguage() async throws {
        let server = FakeServer()
        let client = server.client()
        let refusal = #"{"subsonic-response":{"status":"failed","version":"1.16.1","error":{"code":0,"message":"Нельзя"}}}"#
        server.route { _ in Self.reply(refusal, language: "ru-RU") }
        do {
            let _: Heard = try await client.heard("probe", key: "probe")
            Issue.record("A refusal must throw")
        } catch let said as ServerSaid {
            #expect(said.words == ServerWords("Нельзя", language: "ru"))
            #expect(said.failure == .server(code: 0, message: "Нельзя"))
        }
        do {
            let _: Heard = try await client.answer("probe", key: "probe")
            Issue.record("A refusal must throw")
        } catch let failure as SubsonicError {
            #expect(failure == .server(code: 0, message: "Нельзя"))
        }
    }

    @Test func aHeardAnswerIsReadInItsLanguage() async throws {
        let server = FakeServer()
        let client = server.client()
        let ok = FakeServer.okBody(#""probe":{"note":"Привет"}"#)
        server.route { request in Self.reply(ok, language: request.query["lang"] == "ru" ? "ru" : nil) }
        let russian: Heard = try await client.heard("probe", [("lang", "ru")], key: "probe")
        #expect(russian.language == "ru")
        let unmarked: Heard = try await client.heard("probe", key: "probe")
        #expect(unmarked.language == "en")
        let (_, language) = try await client.postFormHeard("probe", [("lang", "x")])
        #expect(language == "en")
    }
}
