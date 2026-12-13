import Foundation
import Testing
@testable import OctoKit
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// A listen server of the listener's own: the rules shared with the Android app
/// (fixtures/listens/listen-servers.json), and how its answers are taken.
@Suite struct ListenServerTests {
    private func shared() throws -> [String: Any] {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while dir.path != "/" && !dir.path.isEmpty {
            let candidate = dir.appendingPathComponent("fixtures/listens/listen-servers.json")
            if FileManager.default.fileExists(atPath: candidate.path) {
                return try #require(try JSONSerialization.jsonObject(with: Data(contentsOf: candidate)) as? [String: Any])
            }
            dir = dir.deletingLastPathComponent()
        }
        throw FixtureMissing(name: "listen-servers.json")
    }

    private func rows(_ name: String) throws -> [[String: Any]] { try #require(try shared()[name] as? [[String: Any]]) }

    private func words() throws -> [String: String] { try #require(try shared()["words"] as? [String: String]) }

    @Test func typedAddressesReadAsOnAndroid() throws {
        let words = try words()
        for row in try rows("addresses") {
            let typed = try #require(row["typed"] as? String)
            let read = ListenAddress(typed)
            if row["listenBrainz"] != nil {
                #expect(read == .listenBrainz, "\(typed)")
            } else if let refused = row["refused"] as? String {
                #expect(read == .refused(try #require(words[refused])), "\(typed)")
            } else {
                guard case .own(let server) = read else {
                    Issue.record("\(typed): \(read)")
                    continue
                }
                #expect(server.tries.map(\.absoluteString) == row["tries"] as? [String], "\(typed)")
                #expect(server.home == row["home"] as? Bool, "\(typed)")
                #expect(server.asksForPlain == row["asksForPlain"] as? Bool, "\(typed)")
                #expect(server.name == row["name"] as? String, "\(typed)")
            }
        }
    }

    @Test func basesAndNamesMatchAndroid() throws {
        for row in try rows("bases") {
            let address = try #require(URL(string: row["address"] as? String ?? ""))
            #expect(possibleBases(address).map(\.absoluteString) == row["bases"] as? [String])
        }
        for row in try rows("shown") {
            let base = try #require(row["base"] as? String)
            #expect(shownListenAddress(base) == row["address"] as? String)
            #expect(listenServerName(base) == row["name"] as? String)
        }
    }

    @Test func answersReadAsOnAndroid() throws {
        let base = URL(string: "http://koito.lan/apis/listenbrainz/")!
        for row in try rows("answers") {
            let look = ListenLook.read(base: base, asked: base.appendingPathComponent("1/validate-token"), status: row["status"] as! Int,
                                       body: Data((row["body"] as! String).utf8), location: row["location"] as? String)
            let said = switch look {
            case .takes: "takes"
            case .trouble(let status): "trouble \(status)"
            case .moved(let to): "moved \(to.scheme!)://\(listenServerName(to))"
            default: "next"
            }
            #expect(said == row["look"] as? String, "\(row)")
        }
    }

    private func look(_ words: String, _ url: URL) -> ListenLook {
        let parts = words.split(separator: " ", maxSplits: 1).map(String.init)
        return switch parts[0] {
        case "takes": .takes(possibleBases(url)[0])
        case "moved": .moved(URL(string: parts[1])!)
        case "trouble": .trouble(Int(parts[1])!)
        case "untrusted": .untrusted
        case "other": .other
        default: .nothing
        }
    }

    @Test func aSearchSettlesAsOnAndroid() async throws {
        for row in try rows("settles") {
            guard case .own(let server) = ListenAddress(row["typed"] as! String) else {
                Issue.record("\(row)")
                continue
            }
            let looks = Dictionary(uniqueKeysWithValues: server.tries.map { ($0, look(row[$0.scheme!] as! String, $0)) })
            let found = await server.find { looks[$0]! }
            #expect(found == server.settle(looks))
            switch found {
            case .found(let base): #expect(base.absoluteString == row["found"] as? String, "\(row)")
            case .asksFirst(let base, let address):
                #expect(base.absoluteString == row["asks"] as? String, "\(row)")
                #expect(address.scheme == "http")
            case .missed(let said): #expect(said == row["missed"] as? String, "\(row)")
            }
        }
    }

    @Test func theWordsMatchAndroid() throws {
        let name = "koito.lan"
        #expect(try words() == [
            "address": ListenWords.notAnAddress, "signIn": ListenWords.signInInAddress, "keyNote": ListenWords.keyNote,
            "keyRefused": ListenWords.keyRefused(name), "keyStopped": ListenWords.keyStopped(name),
            "notAnswering": ListenWords.notAnswering(name), "answersOtherwise": ListenWords.answersOtherwise(name),
            "serverSendsHere": ListenWords.serverSendsHere(name), "serverSendsMaybeHere": ListenWords.serverSendsMaybeHere(name),
            "serverSendsItsOwn": ListenWords.serverSendsItsOwn(name),
        ])
    }

    @Test func whatTheMusicServerSendsIsComparedAsOnAndroid() throws {
        for row in try rows("overlaps") {
            let links = try JSONDecoder().decode(ScrobbleLinks.self, from: JSONSerialization.data(withJSONObject: row["links"]!))
            let overlap = listenOverlap(links.listens, server: row["server"] as! String, account: row["account"] as! String)
            #expect(overlap.rawValue == row["overlap"] as? String, "\(row)")
        }
    }

    private static let base = URL(string: "http://koito.lan:4110/apis/listenbrainz/")!
    private let play = Listen(1_700_000_000, "Roads", "Portishead", album: "Dummy", durationMs: 305_000)

    private func api(_ status: Int, _ body: String) -> ListenBrainzApi {
        ListenBrainzApi(send: { request in
            #expect(request.url?.absoluteString.hasPrefix("http://koito.lan:4110/apis/listenbrainz/1/") == true)
            return ListenBrainzAnswer(status: status, body: Data(body.utf8))
        }, base: Self.base, ownServer: true, sleep: { _ in })
    }

    @Test func anOwnServersAnswersCountOnlyAsJson() async {
        let key = "Koito.key_1"
        #expect(await api(200, #"{"code":200,"valid":true,"user_name":"admin"}"#).validate(key) == .valid(user: "admin"))
        #expect(await api(200, #"{"code":200,"valid":true}"#).validate(key) == .valid(user: ""))
        #expect(await api(401, #"{"error":"unauthorized"}"#).validate(key) == .invalid)
        #expect(await api(200, "<!DOCTYPE html>").validate(key) == .unreachable)
        #expect(await api(200, #"{"status": "ok"}"#).submit(key, [play], clientVersion: "1") == .sent)
        #expect(await api(200, "<!DOCTYPE html>").submit(key, [play], clientVersion: "1") == .notListening)
        #expect(await api(404, #"{"error":"not found"}"#).submit(key, [play], clientVersion: "1") == .notListening)
        #expect(await api(401, "Sign in").submit(key, [play], clientVersion: "1") == .notListening)
        #expect(await api(401, #"{"error":"unauthorized"}"#).submit(key, [play], clientVersion: "1") == .unauthorized)
        #expect(await api(409, #"{"error":"Scrobble exists"}"#).submit(key, [play], clientVersion: "1") == .rejected)
        #expect(await api(503, "starting").submit(key, [play], clientVersion: "1") == .failed)
    }

    @Test func aKeyNeverLeavesForAnotherServer() {
        let transport = ListenBrainzTransport(userAgent: "Octo/test", allowed: Self.base)
        #expect(transport.allows(URL(string: "http://koito.lan:4110/apis/listenbrainz/1/submit-listens")))
        for other in ["http://koito.lan/1/submit-listens", "https://koito.lan:4110/1/submit-listens", "https://api.listenbrainz.org/1/submit-listens"] {
            #expect(!transport.allows(URL(string: other)), "\(other)")
        }
    }

    @Test func keysMayHoldMoreThanAListenBrainzToken() {
        #expect(looksLikeKey("Koito.key_1"))
        #expect(!looksLikeToken("Koito.key_1"))
        for bad in ["", "two words", "line\nbreak", String(repeating: "a", count: 257)] { #expect(!looksLikeKey(bad)) }
    }

    /// With OCTO_KOITO (its address) and OCTO_KOITO_KEY set, against a real Koito.
    @Test func aRealKoitoTakesThePlays() async throws {
        let env = ProcessInfo.processInfo.environment
        guard let typed = env["OCTO_KOITO"], let key = env["OCTO_KOITO_KEY"] else { return }
        guard case .own(let server) = ListenAddress(typed) else { throw FixtureMissing(name: typed) }
        let looker = ListenLooker(version: "1", waits: false)
        let found = await server.find { await looker.look($0) }
        looker.finish()
        guard case .found(let base) = found else {
            Issue.record("\(found)")
            return
        }
        let transport = ListenBrainzTransport(userAgent: "Octo/test", allowed: base)
        let api = ListenBrainzApi(send: { await transport.send($0) }, base: base, ownServer: true, sleep: { _ in })
        #expect(await api.validate("not-the-key") == .invalid)
        #expect(await api.validate(key) == .valid(user: "admin"))
        let now = Int64(Date().timeIntervalSince1970) - 20_000
        let plays = (0..<10).map { Listen(now + $0, "Sour Times", "Portishead", album: "Dummy", durationMs: 254_000) }
        #expect(await api.submit(key, plays, clientVersion: "1") == .sent)
        #expect(await api.submit(key, plays, clientVersion: "1") == .sent)
    }
}
