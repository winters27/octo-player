import Foundation
import Testing
@testable import OctoKit

@Suite struct CrashTextMessageTests {
    private func json(_ message: String) -> Data {
        let object: [String: Any] = ["diagnosticMetaData": ["exceptionReason": ["composedMessage": message, "arguments": ["secret"], "exceptionName": "X"]]]
        return (try? JSONSerialization.data(withJSONObject: object)) ?? Data()
    }

    @Test func aComposedMessageIsKeptCutTo4000UnitsAndArgumentsAreRemoved() {
        let text = CrashText.cleaned(json(String(repeating: "m", count: 5_000)))
        #expect(text.contains("composedMessage"))
        #expect(!text.contains("arguments"))
        #expect(!text.contains("secret"))
        #expect(!text.contains(String(repeating: "m", count: 4_001)))
        #expect(text.contains(String(repeating: "m", count: 4_000)))
    }

    @Test func withoutKeepMessageTheMessageIsRemovedToo() {
        let text = CrashText.cleaned(json("hello"), keepMessage: false)
        #expect(!text.contains("composedMessage"))
        #expect(!text.contains("hello"))
        #expect(text.contains("exceptionName"))
    }
}
