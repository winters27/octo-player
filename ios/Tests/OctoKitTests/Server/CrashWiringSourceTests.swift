import Foundation
import Testing
@testable import OctoKit

@Suite struct CrashWiringSourceTests {
    private static func code(_ path: String) throws -> String {
        try SourceText.read(path).components(separatedBy: "\n").filter { !$0.trimmingCharacters(in: .whitespaces).hasPrefix("//") }.joined(separator: "\n")
    }

    @Test func theDiagnosticsFileNamesNoStoreNoServerAndNoKeychain() throws {
        let code = try Self.code("Octo/App/Diagnostics.swift")
        for word in ["Session", "Keychain", "ServerTrust", "UserDefaults"] { #expect(!code.contains(word), "\(word)") }
        #expect(code.contains("CrashCollectorHost.shared.unlock(answer)"))
        #expect(code.contains("kind: .crash"))
        #expect(code.contains("kind: .hang"))
        #expect(code.contains("static let crashesKept = CrashFiles.crashesKept"))
    }

    @Test func serverTrustIsReachedOnlyInsideTheClientBuilder() throws {
        let code = try Self.code("Octo/App/CrashSender.swift")
        #expect(SourceText.count("ServerTrust.shared", in: code) == 1)
        let open = try SourceText.slice(code, from: "func open(_ serverId: String) -> ClientOpen {", to: "\n    }\n")
        #expect(open.contains("ServerTrust.shared.ownSession("))
        #expect(open.contains("scope: scope"))
        #expect(code.contains("PhoneCrashClient"))
        #expect(!code.contains("URLSession(configuration:"))
    }

    @Test func theCollectorSendsAnExplicitRefuseAndNoGithubToken() throws {
        for path in ["Octo/App/CrashSender.swift", "Octo/Settings/CrashReportsView.swift", "OctoKit/Server/CrashUpload.swift"] {
            let code = try Self.code(path).lowercased()
            for word in ["oauth", "authorization:", "ghp_", "github_token"] { #expect(!code.contains(word), "\(path) \(word)") }
        }
        #expect(try Self.code("OctoKit/Server/CrashUpload.swift").contains("redirects: .refuse"))
    }

    @Test func theLaunchScreenLineIsRecordedFromMirror() throws {
        let code = try Self.code("Octo/App/Launch.swift")
        #expect(code.contains("Diagnostics.shared.launchScreen(shown.rawValue)"))
    }

    @Test func theSettingsSearchFiltersOnTheServerInUse() throws {
        let code = try Self.code("Octo/Screens/SettingsView.swift")
        #expect(code.contains("octoServer: CrashServers.inUse().map { !CrashRules.kept($0.facts, switchOn: true) } ?? false"))
        let about = try Self.code("Octo/Settings/AboutSettingsPage.swift")
        #expect(about.contains("SettingsIndex.crashSend"))
        #expect(about.contains("SettingsIndex.crashReports"))
        #expect(about.contains("if let server = CrashServers.inUse(), !CrashRules.kept(server.facts, switchOn: true)"))
    }

    @Test func theInstallIdAccessorWaitsOnAFailedReadAndMintsOnMissing() throws {
        let code = try Self.code("Octo/App/Session.swift")
        let read = try SourceText.slice(code, from: "static func installIdRead() -> InstallIdRead {", to: "\n    }\n")
        #expect(read.contains("case .failed:\n            return .failed"))
        #expect(read.contains("case .missing:"))
        #expect(read.contains("Keychain.save(made, for: deviceKey)"))
    }

    @Test func theDetailsTextViewIsInternalAndTheReportsViewUsesIt() throws {
        #expect(try Self.code("Octo/Settings/BugDetailsSheet.swift").contains("\nstruct DetailsTextView: UIViewRepresentable {"))
        #expect(try Self.code("Octo/Settings/CrashReportsView.swift").contains("DetailsTextView(text: record.report.details"))
    }

    @Test func theReportOnGitHubButtonCopiesFirstThenOpensTheDraftsAddress() throws {
        let view = try Self.code("Octo/Settings/CrashReportsView.swift")
        let flow = try SourceText.slice(view, from: "private func reportOnGitHub() {", to: "\n    }\n")
        #expect(try SourceText.at("copy(draft.clipboard)", in: flow) < SourceText.at("GitHubIssues.lookup(", in: flow))
        #expect(flow.contains("open(copied ? draft.url : draft.urlNoCopy)"))
        #expect(flow.contains("open(IssueDraft.looksLikeUrl(draft, number: String(n), copyFailed: !copied))"))
        #expect(view.contains("Text(CrashWords.already(issue.number))"))
        #expect(view.contains("Button(CrashWords.openIssue(issue.number)) { safari = issue.url }"))
    }

    @Test func theRedirectDefaultIsFollowForEveryOtherCaller() throws {
        let code = try Self.code("OctoKit/Server/ServerExchange.swift")
        #expect(SourceText.count("redirects: RedirectPolicy = .follow", in: code) == 1)
        #expect(SourceText.count("policy: RedirectPolicy = .follow", in: code) == 2)
        #expect(code.contains("public enum RedirectPolicy: Sendable { case follow, refuse }"))
    }
}
