import Foundation
import Testing

/// The English-text guard (`scripts/i18n_guard.py`) gates every Swift test run, as `:i18nGuard`
/// gates every Gradle test task: an `OCTO_KIT_ONLY` run on the build server never touches Gradle,
/// so without this a new hardcoded English string in an iPhone-only file (an App Intent, the
/// widget, the share extension, CarPlay) would pass.
struct I18nGuardTests {
    @Test func noNewEnglishTextOutsideTheCatalog() throws {
        let sources = try IntentConformanceTests.sourcesFolder()
        let repo = sources.deletingLastPathComponent().deletingLastPathComponent()
        let guardScript = repo.appendingPathComponent("scripts/i18n_guard.py")
        try #require(FileManager.default.fileExists(atPath: guardScript.path), "no guard at \(guardScript.path)")
        let run = Process()
        run.executableURL = URL(fileURLWithPath: "/usr/bin/env")
        run.arguments = ["python3", "-I", guardScript.path]
        run.currentDirectoryURL = repo
        let out = Pipe()
        run.standardOutput = out
        run.standardError = out
        try run.run()
        let said = String(decoding: out.fileHandleForReading.readDataToEndOfFile(), as: UTF8.self)
        run.waitUntilExit()
        #expect(run.terminationStatus == 0, "i18n guard failed:\n\(said)")
    }
}
