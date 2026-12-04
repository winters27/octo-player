import Foundation
import Testing
@testable import OctoKit

@Suite struct CrashTextTests {
    private let crash = """
        {"callStackTree": {"callStackPerThread": true, "callStacks": [{"threadAttributed": true, "callStackRootFrames": \
        [{"binaryName": "Octo", "offsetIntoBinaryTextSegment": 123456, "sampleCount": 1}]}]}, \
        "diagnosticMetaData": {"appVersion": "1.13.0", "exceptionType": 1, "signal": 6, \
        "exceptionReason": {"composedMessage": "index 3 beyond bounds for brandon_w", "arguments": ["3", "brandon_w"], \
        "className": "brandon_w.Session", "exceptionName": "NSRangeException", "formatString": "index %@ beyond bounds"}, \
        "extra": {"deeper": {"composedMessage": "signed in on Den Server", "arguments": [1, 2], "kept": "yes"}, \
        "list": [{"arguments": "x", "stays": true}]}}, "version": "1.0.0"}
        """

    private let kept = """
        {"callStackTree": {"callStackPerThread": true, "callStacks": [{"threadAttributed": true, "callStackRootFrames": \
        [{"binaryName": "Octo", "offsetIntoBinaryTextSegment": 123456, "sampleCount": 1}]}]}, \
        "diagnosticMetaData": {"appVersion": "1.13.0", "exceptionType": 1, "signal": 6, \
        "exceptionReason": {"composedMessage": "index 3 beyond bounds for brandon_w", \
        "className": "brandon_w.Session", "exceptionName": "NSRangeException", "formatString": "index %@ beyond bounds"}, \
        "extra": {"deeper": {"composedMessage": "signed in on Den Server", "kept": "yes"}, "list": [{"stays": true}]}}, "version": "1.0.0"}
        """

    private func canonical(_ text: String) throws -> String {
        let object = try JSONSerialization.jsonObject(with: Data(text.utf8))
        return String(decoding: try JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]), as: UTF8.self)
    }

    /// Red when a free-text key is left at any depth, or another key is lost.
    @Test func theFreeTextKeysGoAtEveryDepthAndEverythingElseStays() throws {
        let cleaned = CrashText.cleaned(Data(crash.utf8))
        #expect(cleaned.contains("composedMessage"))
        #expect(!cleaned.contains("\"arguments\""))
        let got = try canonical(cleaned)
        let want = try canonical(kept)
        #expect(got == want)
    }

    /// Red when bytes that are not a JSON object or array give anything but the word.
    @Test func whatIsNotJsonIsUnreadable() {
        #expect(CrashText.cleaned(Data("not json".utf8)) == "unreadable")
        #expect(CrashText.cleaned(Data("\"just text\"".utf8)) == "unreadable")
        #expect(CrashText.cleaned(Data([0xFF, 0xFE, 0x00])) == "unreadable")
        #expect(CrashText.cleaned(Data()) == "unreadable")
    }

    /// Red when a user or host inside a class name gets past the scrub the report runs on the
    /// stored text.
    @Test func aKnownValueInAClassNameIsScrubbedAfterwards() {
        let needles = ScrubNeedles(servers: ["Den Server"], users: ["brandon_w"], packageName: "app.winters.octo")
        let lines = BugDetails.splitOnLF(CrashText.cleaned(Data(crash.utf8))).map { DetailsScrub.line($0, needles: needles) }
        #expect(lines.contains { $0.contains("<user>.Session") })
        #expect(!lines.contains { $0.contains("brandon_w") || $0.contains("Den Server") })
    }

    /// Red when a long report is cut inside a line or past the cap.
    @Test func aLongReportIsCutToWholeLinesWithinTheCap() {
        let frames = (0..<5_000).map { "{\"frame\": \($0)}" }.joined(separator: ", ")
        let data = Data("[\(frames)]".utf8)
        let whole = BugDetails.splitOnLF(CrashText.cleaned(data, capBytes: .max))
        let cut = CrashText.cleaned(data, capBytes: 1_024)
        let kept = BugDetails.splitOnLF(cut)
        #expect(cut.utf8.count <= 1_024)
        #expect(!kept.isEmpty)
        #expect(Array(whole.prefix(kept.count)) == kept)
        #expect(CrashText.cleaned(data).utf8.count <= CrashText.capBytes)
    }
}
