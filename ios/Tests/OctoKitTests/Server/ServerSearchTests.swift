import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Testing
@testable import OctoKit

@Suite struct ServerSearchTests {
    private struct Shared: Decodable {
        struct Search: Decodable {
            let name: String
            let typed: String
            let scheme: String
            let source: String
            let kept: [String]
            let plainRefused: Bool
            let tries: [String]?
            let looks: [String: String]
            let kind: String?
            let url: String?
        }

        let home: [String]
        let `public`: [String]
        let automatic: [String: String]
        let searches: [Search]
        let typing: [Typing]

        struct Typing: Decodable {
            let source: String
            let scheme: String
            let named: String?
            let rest: String
            let then: String
        }
    }

    private func shared() throws -> Shared { try JSONDecoder().decode(Shared.self, from: gatewayFixture("address-search.json")) }

    private func look(_ text: String) throws -> AddressLook {
        let parts = text.split(separator: ">").map(String.init)
        return AddressLook(try #require(AddressAnswer(rawValue: parts[0])), movedTo: parts.count > 1 ? ServerAddress.normalized(parts[1]) : nil)
    }

    private func kind(_ result: AddressResult) -> String {
        switch result {
        case .found: "Found"
        case .asksFirst: "AsksFirst"
        case .notFound: "NotFound"
        }
    }

    @Test func homeAndPublicAddressesMatchTheSharedFile() throws {
        let file = try shared()
        for host in file.home { #expect(ServerAddress.isPrivate(try #require(URL(string: "http://\(host)/"))), "\(host)") }
        for host in file.public { #expect(!ServerAddress.isPrivate(try #require(URL(string: "http://\(host)/"))), "\(host)") }
    }

    @Test func theSchemeShownWhileTypingMatchesTheSharedFile() throws {
        for (typed, scheme) in try shared().automatic { #expect(ServerAddress.automaticScheme(typed).rawValue == scheme.lowercased(), "\(typed)") }
    }

    @Test func whereTheSchemeComesFromAfterTypingMatchesTheSharedFile() throws {
        for item in try shared().typing {
            let source = try #require(SchemeSource(rawValue: item.source))
            let after = source.afterTyping(item.rest, named: item.named.flatMap { ServerAddress.Scheme(rawValue: $0.lowercased()) },
                                           scheme: try #require(ServerAddress.Scheme(rawValue: item.scheme.lowercased())))
            #expect(after.rawValue == item.then, "\(item)")
        }
    }

    @Test func wordsOfAFailedTryGiveWayOnlyWhenNothingAnswered() {
        #expect(wordsAfterSearch(SignInWords.unreachable, missed: "tried") == "tried")
        #expect(wordsAfterSearch(SignInWords.unreachable, missed: nil) == SignInWords.unreachable)
        #expect(wordsAfterSearch(SignInWords.wrongPassword, missed: "tried") == SignInWords.wrongPassword)
    }

    @Test func everySearchMatchesTheSharedFile() throws {
        for item in try shared().searches {
            let search = AddressSearch(rest: item.typed, scheme: try #require(ServerAddress.Scheme(rawValue: item.scheme.lowercased())),
                                       source: try #require(SchemeSource(rawValue: item.source)), kept: item.kept.compactMap(ServerAddress.normalized),
                                       plainRefused: item.plainRefused)
            guard let tries = item.tries else {
                #expect(search == nil, "\(item.name)")
                continue
            }
            let asked = try #require(search, "\(item.name)")
            #expect(asked.tries.map(ServerAddress.written) == tries, "\(item.name)")
            var looks: [URL: AddressLook] = [:]
            for url in asked.tries { if let text = item.looks[ServerAddress.written(url)] { looks[url] = try look(text) } }
            let settled = asked.settle(looks)
            #expect(settled.map(kind) == item.kind, "\(item.name)")
            #expect((settled?.url).map(ServerAddress.written) == item.url, "\(item.name)")
        }
    }

    @Test func aBetterPlaceIsWaitedForOnlyAMoment() async throws {
        let search = try #require(AddressSearch(rest: "192.168.1.50", scheme: .http, source: .automatic))
        let found = await search.run(betterAnswer: .milliseconds(10)) { url in
            if url.port == 5274 { return AddressLook(.music) }
            try? await Task.sleep(for: .seconds(600))
            return AddressLook(.nothing)
        }
        #expect(found == .found(try #require(URL(string: "http://192.168.1.50:5274"))))
    }

    @Test func httpsAcrossTheInternetIsAlwaysWaitedFor() async throws {
        let search = try #require(AddressSearch(rest: "music.example.com:5274", scheme: .https, source: .automatic))
        let found = await search.run(betterAnswer: .zero) { url in
            guard url.scheme == "https" else { return AddressLook(.music) }
            try? await Task.sleep(for: .milliseconds(50))
            return AddressLook(.guarded)
        }
        #expect(found == .found(try #require(URL(string: "https://music.example.com:5274"))))
    }

    @Test func theQuestionNamesNobody() throws {
        let server = try #require(URL(string: "http://nas:5274/octo"))
        let asked = try #require(AddressLooker.question(server))
        #expect(asked.absoluteString == "http://nas:5274/octo/rest/ping.view?v=1.16.1&c=Octo&f=json")
    }

    private func read(_ body: String, status: Int = 200, type: String = "application/json", base: String = "http://nas:5274", ended: String? = nil) throws -> AddressLook {
        let url = try #require(URL(string: base))
        let asked = try #require(AddressLooker.question(url))
        let end = ended.flatMap { URL(string: $0) } ?? asked
        return AddressLooker.read(Data(body.utf8), hops: [AnswerHop(url: end, status: status, headers: [("Content-Type", type)])], type: type, base: url, asked: asked)
    }

    @Test func whatAnAnswerMeans() throws {
        #expect(try read(#"{"subsonic-response":{"status":"failed","error":{"code":10}}}"#) == AddressLook(.music))
        #expect(try read("<html>My router</html>", type: "text/html") == AddressLook(.other))
        #expect(try read("", status: 404) == AddressLook(.other))
        #expect(try read("<ak-flow aria-label=\"authentik\">", status: 401, type: "text/html") == AddressLook(.guarded))
        #expect(try read("", status: 502) == AddressLook(.guarded))
        #expect(try read(#"{"subsonic-response":{}}"#, ended: "https://nas/rest/ping.view?v=1")
            == AddressLook(.music, movedTo: try #require(URL(string: "https://nas"))))
    }

    @Test func onlyACertificateCountsAsHttpsStandingThere() {
        #expect(AddressLooker.metTls(URLError(.serverCertificateUntrusted)))
        #expect(AddressLooker.metTls(URLError(.clientCertificateRequired)))
        #expect(!AddressLooker.metTls(URLError(.secureConnectionFailed)))
        #expect(!AddressLooker.metTls(URLError(.cannotConnectToHost)))
    }

    @Test func aSearchThatFoundNothingSaysWhatItTried() throws {
        func missed(_ rest: String, refused: Bool = false, kept: [String] = []) throws -> String? {
            SignInWords.missed(try #require(AddressSearch(rest: rest, scheme: .https, source: .automatic, kept: kept.compactMap(ServerAddress.normalized), plainRefused: refused)))
        }
        #expect(try missed("nas:5274") == SignInWords.nowhere("nas:5274"))
        #expect(try missed("music.example.com") == SignInWords.nowhereOnPorts("music.example.com"))
        #expect(try missed("music.example.com", kept: ["https://music.example.com"]) == SignInWords.usedHttps("music.example.com"))
        #expect(try missed("music.example.com", refused: true) == nil)
    }
}
