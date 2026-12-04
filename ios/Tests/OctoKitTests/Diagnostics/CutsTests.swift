import Foundation
import Testing
@testable import OctoKit

@Suite struct CutsTests {
    @Test func unitCutsNeverSplitAPair() {
        let text = "ab\u{1F600}cd"
        #expect(Cuts.units(text) == 6)
        #expect(Cuts.cutUnits(text, 3) == "ab")
        #expect(Cuts.cutUnits(text, 4) == "ab\u{1F600}")
        #expect(Cuts.tailUnits(text, 3) == "cd")
        #expect(Cuts.tailUnits(text, 4) == "\u{1F600}cd")
    }

    @Test func aWordCutBreaksAtTheLastSpaceWithinTheLimit() {
        #expect(Cuts.cutAtWord("alpha beta gamma", 12) == "alpha beta")
        #expect(Cuts.cutAtWord("alpha beta gamma", 16) == "alpha beta gamma")
        #expect(Cuts.cutAtWord("abcdefghij", 4) == "abcd")
        #expect(Cuts.cutAtWord("alpha  beta", 8) == "alpha")
    }

    @Test func byteCutsStopAtWholeCharacters() {
        #expect(Cuts.cutBytes("ab\u{00E9}c", 3) == "ab")
        #expect(Cuts.cutBytes("ab\u{00E9}c", 4) == "ab\u{00E9}")
        #expect(Cuts.cutBytes("short", 100) == "short")
        #expect(Cuts.utf8Size("\u{1F600}") == 4)
    }

    @Test func normalizeBreaksTurnsCrLfIntoOneBreak() {
        #expect(Cuts.normalizeBreaks("a\r\nb\rc\nd") == "a\nb\nc\nd")
        #expect(Cuts.singleLine("a\tb\nc") == "a b c")
        #expect(Cuts.cleanToken("1.14.0-beta+7 x", allowPlusMinus: true, max: 40) == "1.14.0-beta+7_x")
        #expect(Cuts.cleanToken("20+3", allowPlusMinus: false, max: 20) == "20_3")
    }
}
