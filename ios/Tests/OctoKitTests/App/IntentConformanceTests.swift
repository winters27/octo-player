import Foundation
import Testing

/// A non-public App Intent that reaches `AppIntent` only through a refinement such as
/// `AudioPlaybackIntent` is left out of a Linux-built (xtool) app: only `AppIntent` carries
/// `@_alwaysEmitConformanceMetadata`, and Linux Swift keeps it for direct conformers alone. Siri
/// and Shortcuts would then list an action the app has no code for, and TestFlight's validator
/// refuses the upload.
struct IntentConformanceTests {
    static let refinements = ["AudioPlaybackIntent", "AudioRecordingIntent", "SystemIntent", "LiveActivityIntent",
                              "ForegroundContinuableIntent", "ProgressReportingIntent", "URLRepresentableIntent",
                              "PredictableIntent", "DeprecatedAppIntent"]

    static func sourcesFolder() throws -> URL {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while dir.path != "/" && !dir.path.isEmpty {
            let sources = dir.appendingPathComponent("Sources")
            if FileManager.default.fileExists(atPath: sources.appendingPathComponent("Octo").path) { return sources }
            dir = dir.deletingLastPathComponent()
        }
        throw SourceText.Missing(what: "Sources")
    }

    /// Every type declaration in `text` that names a refinement but not `AppIntent` and is not public.
    static func strays(in text: String) -> [String] {
        let declaration = #/^\s*(?:(?:public|open|internal|fileprivate|private|final|@\w+)\s+)*(?:struct|class|enum|actor)\s+(?<name>\w+)\s*:\s*(?<conformances>[^{]+)\{/#
            .anchorsMatchLineEndings()
        var found: [String] = []
        for match in text.matches(of: declaration) {
            let head = String(match.output.0)
            if head.contains("public ") || head.contains("open ") { continue }
            let names = match.output.conformances.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            if names.contains(where: refinements.contains), !names.contains("AppIntent") {
                found.append(String(match.output.name))
            }
        }
        return found
    }

    @Test func aNonPublicIntentNamesAppIntentDirectly() throws {
        let sources = try Self.sourcesFolder()
        let files = FileManager.default.enumerator(at: sources, includingPropertiesForKeys: nil)?
            .compactMap { $0 as? URL }
            .filter { $0.pathExtension == "swift" } ?? []
        #expect(!files.isEmpty)
        var strays: [String] = []
        for file in files {
            let text = try String(contentsOf: file, encoding: .utf8)
            strays += Self.strays(in: text).map { "\(file.lastPathComponent): \($0)" }
        }
        #expect(strays.isEmpty, "add AppIntent to: \(strays.joined(separator: ", "))")
    }

    @Test func theCheckSeesAStrayAndPassesAFixedOne() {
        #expect(Self.strays(in: "struct PlayIntent: AudioPlaybackIntent {\n}") == ["PlayIntent"])
        #expect(Self.strays(in: "struct PlayIntent: AppIntent, AudioPlaybackIntent {\n}").isEmpty)
        #expect(Self.strays(in: "public struct PlayIntent: AudioPlaybackIntent {\n}").isEmpty)
        #expect(Self.strays(in: "private struct Stop: SystemIntent, Sendable {\n}") == ["Stop"])
    }
}
