import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import Testing
@testable import OctoKit

@Suite struct CrashUploadTests {
    private func client(_ address: String = "http://music.test") -> SubsonicClient {
        SubsonicClient(baseURL: URL(string: address)!, credentials: Credentials(username: "winters", password: "pw"),
                       device: DeviceIdentity(id: "dev-1", name: "Phone"), appVersion: "1.14.0")
    }

    @Test func theRequestIsASignedPostWithTheClientsHeaders() throws {
        let c = client()
        let request = c.prepared(CrashUpload.request(address: CrashUpload.endpoint(URL(string: "http://music.test")!), json: "{\"a\":1}", client: c))
        #expect(request.httpMethod == "POST")
        #expect(request.url?.path == "/api/apps/crash-reports")
        let names = Set(URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?.map(\.name) ?? [])
        #expect(["u", "t", "s", "v", "c"].allSatisfy(names.contains))
        #expect(request.value(forHTTPHeaderField: "X-Octo-Device-Id") == "dev-1")
        #expect(request.value(forHTTPHeaderField: "Content-Type") == "application/json")
        #expect(request.value(forHTTPHeaderField: "Accept") == "application/json")
        #expect(request.httpBody == Data("{\"a\":1}".utf8))
        #expect(request.value(forHTTPHeaderField: "User-Agent")?.isEmpty == false)
    }

    private func post(_ answers: [CrashAnswer]) async throws -> (CrashAnswer, [URLRequest]) {
        let box = RequestBox(answers)
        let c = client()
        let answer = try await CrashUpload.post(base: URL(string: "http://music.test")!, json: "{}", client: c) { try box.next($0) }
        return (answer, box.requests)
    }

    @Test func aRedirectToTheHttpsTwinIsPostedOnceMoreSignedAgain() async throws {
        let (answer, sent) = try await post([CrashAnswer(code: 301, body: "", location: "https://music.test/api/apps/crash-reports?u=x&t=old"),
                                             CrashAnswer(code: 200, body: "{\"stored\":true}")])
        #expect(answer.code == 200)
        #expect(sent.count == 2)
        #expect(sent[1].url?.scheme == "https")
        #expect(sent[1].url?.port == nil)
        #expect(sent[1].httpBody == Data("{}".utf8))
        let first = URLComponents(url: sent[0].url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "t" }?.value
        let second = URLComponents(url: sent[1].url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "t" }?.value
        #expect(first != nil && second != nil)
        #expect(second != "old")
    }

    @Test func anotherRedirectIsTheAnswer() async throws {
        let (answer, sent) = try await post([CrashAnswer(code: 302, body: "", location: "https://evil.example/api/apps/crash-reports")])
        #expect(answer.code == 302)
        #expect(sent.count == 1)
        let (again, more) = try await post([CrashAnswer(code: 302, body: "", location: "https://music.test/other")])
        #expect(again.code == 302)
        #expect(more.count == 1)
    }

    @Test func aTwinThatRedirectsAgainIsNotFollowed() async throws {
        let (answer, sent) = try await post([CrashAnswer(code: 301, body: "", location: "https://music.test/api/apps/crash-reports"),
                                             CrashAnswer(code: 301, body: "", location: "https://music.test/api/apps/crash-reports")])
        #expect(answer.code == 301)
        #expect(sent.count == 2)
    }

    @Test func theTwinOfAnHttpsAddressIsNone() {
        #expect(CrashUpload.httpsTwin(URL(string: "https://music.test/x")!) == nil)
        #expect(CrashUpload.httpsTwin(URL(string: "http://music.test:4533/x")!)?.absoluteString == "https://music.test/x")
    }

    @Test func theExchangeRefusesRedirects() throws {
        let code = try SourceText.read("OctoKit/Server/CrashUpload.swift")
        #expect(code.contains("redirects: .refuse"))
    }
}

final class RequestBox: @unchecked Sendable {
    private let lock = NSLock()
    private var answers: [CrashAnswer]
    private(set) var requests: [URLRequest] = []

    init(_ answers: [CrashAnswer]) { self.answers = answers }

    func next(_ request: URLRequest) throws -> CrashAnswer {
        lock.withLock {
            requests.append(request)
            return answers.isEmpty ? CrashAnswer(code: 500, body: "") : answers.removeFirst()
        }
    }
}
