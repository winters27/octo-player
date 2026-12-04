import Foundation
import Testing
@testable import OctoKit

@Suite struct GitHubIssuesTests {
    private let repo = "winters27/octo-player"

    private func item(_ number: Int, _ state: String, reason: String? = nil, url: String? = nil, pull: Bool = false) -> [String: Any] {
        var object: [String: Any] = ["number": number, "state": state, "html_url": url ?? "https://github.com/\(repo)/issues/\(number)"]
        if let reason { object["state_reason"] = reason }
        if pull { object["pull_request"] = [String: Any]() }
        return object
    }

    private func body(_ items: [[String: Any]]) -> Data {
        (try? JSONSerialization.data(withJSONObject: ["total_count": items.count, "items": items])) ?? Data()
    }

    private func found(_ items: [[String: Any]]) -> [FoundIssue] { GitHubIssues.parse(body(items), repo: repo) }

    @Test func theLowestNumberedOpenIssueIsTheOneToCommentOn() {
        let pick = GitHubIssues.decide(found([item(30, "open"), item(12, "open"), item(40, "closed", reason: "completed")]))
        #expect(pick == .open(number: 12, url: "https://github.com/\(repo)/issues/12"))
    }

    @Test func withNoOpenOneTheHighestDuplicateOrNotPlannedClosedOneTakesTheComment() {
        let pick = GitHubIssues.decide(found([item(5, "closed", reason: "duplicate"), item(9, "closed", reason: "not_planned"),
                                              item(20, "closed", reason: "completed")]))
        #expect(pick == .comment(number: 9, url: "https://github.com/\(repo)/issues/9"))
    }

    @Test func withOnlyCompletedClosedOnesANewIssueSaysItLooksLikeTheHighest() {
        #expect(GitHubIssues.decide(found([item(5, "closed", reason: "completed"), item(20, "closed", reason: "completed"), item(7, "closed")])) == .looksLike(20))
    }

    @Test func nothingFoundIsNone() {
        #expect(GitHubIssues.decide([]) == .none)
    }

    @Test func pullRequestsAndForeignAddressesAreDropped() {
        let list = found([item(1, "open", pull: true), item(2, "open", url: "https://evil.example.com/\(repo)/issues/2"),
                          item(3, "open", url: "https://github.com/other/repo/issues/3"),
                          item(4, "open", url: "https://github.com/\(repo)/issues/4/../5"), item(6, "open")])
        #expect(list.map(\.number) == [6])
    }

    @Test func garbageAndMissingFieldsAreNothing() {
        #expect(GitHubIssues.parse(Data("not json".utf8), repo: repo).isEmpty)
        #expect(GitHubIssues.parse(Data("{\"items\":[1,\"a\",{\"number\":3}]}".utf8), repo: repo).isEmpty)
        #expect(GitHubIssues.parse(Data("{\"message\":\"rate limited\"}".utf8), repo: repo).isEmpty)
    }

    @Test func theSearchRequestIsAnUnauthenticatedGetWithTheSignatureAndNoInBody() {
        let request = GitHubIssues.searchRequest(signature: "0123456789abcdef", repo: repo)
        #expect(request.httpMethod == "GET")
        #expect(request.url?.host == "api.github.com")
        #expect(request.url?.path == "/search/issues")
        let query = URLComponents(url: request.url!, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "q" }?.value
        #expect(query == "0123456789abcdef repo:\(repo) is:issue")
        #expect(!(query ?? "").contains("in:"))
        #expect(request.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(request.value(forHTTPHeaderField: "Cookie") == nil)
        #expect(request.timeoutInterval == 3)
        #expect(request.httpBody == nil)
    }

    @Test func theLookupAsksOnceAndDecidesFromTheAnswer() async {
        let calls = OrderBox()
        let answer = body([item(8, "open")])
        let found = await GitHubIssues.lookup(signature: "0123456789abcdef", repo: repo, fetch: { _ in
            calls.add("fetch")
            return (200, answer)
        })
        #expect(found == .open(number: 8, url: "https://github.com/\(repo)/issues/8"))
        #expect(calls.items == ["fetch"])
    }

    @Test func aFailureAnswerOrAThrownErrorIsNone() async {
        let refused = await GitHubIssues.lookup(signature: "s", repo: repo, fetch: { _ in (403, Data("{\"message\":\"rate limit\"}".utf8)) })
        #expect(refused == .none)
        let moved = await GitHubIssues.lookup(signature: "s", repo: repo, fetch: { _ in (302, Data()) })
        #expect(moved == .none)
        let thrown = await GitHubIssues.lookup(signature: "s", repo: repo, fetch: { _ in throw URLError(.notConnectedToInternet) })
        #expect(thrown == .none)
    }

    @Test func aSlowAnswerIsNoneAtTheLimit() async {
        let slow = await GitHubIssues.lookup(signature: "s", repo: repo, limit: 0.05, fetch: { _ in
            try await Task.sleep(nanoseconds: 30_000_000_000)
            return (200, self.body([self.item(8, "open")]))
        })
        #expect(slow == .none)
    }

    @Test func theTokenFreeLookupIsTheOnlyPlaceTheGitHubApiAddressIsWritten() throws {
        let lookup = try SourceText.read("OctoKit/Diagnostics/GitHubIssues.swift")
        #expect(lookup.contains("https://api.github.com/search/issues"))
        #expect(!lookup.contains("Authorization"))
        for path in ["OctoKit/Server/CrashUpload.swift", "Octo/App/CrashSender.swift", "Octo/Settings/CrashReportsView.swift"] {
            #expect(!(try SourceText.read(path)).contains("api.github.com"), "\(path)")
        }
    }

    @Test func theAlreadyOnGitHubWordsAreThePlansExactSentenceAndButton() {
        #expect(CrashWords.already(31) == "This crash is already on GitHub as #31. The crash details are on your clipboard. Open #31 and paste them as a comment.")
        #expect(CrashWords.openIssue(31) == "Open #31")
    }
}

@Suite struct CrashWordsTests {
    private func record(_ state: CrashState, sentTo: String? = nil) -> CrashRecord {
        CrashRecord(report: CrashReport(id: "aaaa", platform: "iphone", os: nil, appVersion: "1.14.0", build: "200", system: "iOS", kind: "crash",
                                        happenedAt: "2026-12-03T10:00:00Z", signature: "s", title: "t", problem: "p", place: "", message: nil, top: [],
                                        details: "d"), serverId: "s", state: state, sentTo: sentTo)
    }

    @Test func theStateWordsAreThePlansExactWords() {
        #expect(CrashWords.state(record(.sent, sentTo: "Home"), label: "Home") == "Sent to Home")
        #expect(CrashWords.state(record(.waiting), label: "Home") == "Waiting to send")
        #expect(CrashWords.state(record(.serverTooOld), label: "Home") == "Home needs an Octo update to take these")
        #expect(CrashWords.state(record(.serverTooOld), label: "") == "Your server needs an Octo update to take these")
        #expect(CrashWords.state(record(.kept), label: "Home") == "Kept on this phone")
        #expect(CrashWords.state(record(.refused), label: "Home") == "Not sent (the server refused it)")
        #expect(CrashWords.state(record(.held), label: "Home") == "Waiting a moment")
        #expect(CrashWords.state(record(.gaveUp), label: "Home") == "Couldn't send, kept on this phone")
    }

    @Test func theRowSubtitleIsNoneYetOrTheNewestStateWithACountOfSent() {
        #expect(CrashWords.summary(newest: nil, count: 0) == "None yet")
        #expect(CrashWords.summary(newest: record(.sent, sentTo: "Home"), count: 1) == "Sent to Home")
        #expect(CrashWords.summary(newest: record(.sent, sentTo: "Home"), count: 2) == "2 sent to Home")
        #expect(CrashWords.summary(newest: record(.kept), count: 3) == "Kept on this phone")
    }
}
