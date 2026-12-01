import Foundation
import Testing
@testable import OctoKit

/// Where a settings row puts its value and controls beside its title.
@Suite struct RowPartsTests {
    /// A 16 pt title with two lines of helper under it, as the Help row's.
    let title = RowPart(height: 63, baseline: 16, capHeight: 11.4)
    /// A 14 pt value, as its Share.
    let value = RowPart(height: 17, baseline: 13.5, capHeight: 9.9)

    func capMiddle(_ part: RowPart, top: Double) -> Double {
        top + (part.baseline ?? 0) - (part.capHeight ?? 0) / 2
    }

    /// Fails without the change: Share was centered on the title and its helper, 15 pt under the
    /// title's line. Its cap middle is now the title's, and the row is no taller.
    @Test func aValueSitsOnItsTitlesLineNotOnTheMiddleOfTheBlock() {
        let placed = rowPartTops([title, value], anchor: 0)
        #expect(placed.tops[0] == 0)
        #expect(abs(capMiddle(value, top: placed.tops[1]) - capMiddle(title, top: placed.tops[0])) < 1e-9)
        #expect(placed.tops[1] < (63 - 17) / 2 - 15)
        #expect(placed.height == 63)
    }

    /// Fails without the change: a chevron or a spinner beside a title with a helper sat on the
    /// block's middle. A part without words now has its middle on the title's cap middle.
    @Test func aControlCentersOnItsTitlesCapMiddle() {
        let chevron = RowPart(height: 20)
        let placed = rowPartTops([title, value, chevron], anchor: 0)
        #expect(abs(placed.tops[2] + 10 - capMiddle(title, top: placed.tops[0])) < 1e-9)
        #expect(abs(capMiddle(value, top: placed.tops[1]) - (placed.tops[2] + 10)) < 1e-9)
    }

    /// Fails without the change: a switch taller than its one-line title was centered on the line
    /// box. It now centers on the title's cap middle, and the line grows to hold it, starting at 0.
    @Test func aTallControlBesideOneLineMovesTheTitleDownNotOutOfTheRow() {
        let name = RowPart(height: 21, baseline: 16, capHeight: 11.4)
        let toggle = RowPart(height: 31)
        let placed = rowPartTops([name, toggle], anchor: 0)
        #expect(placed.tops.min() == 0)
        #expect(abs(placed.tops[1] + 15.5 - capMiddle(name, top: placed.tops[0])) < 1e-9)
        #expect(placed.height == 31)
        #expect(placed.tops[0] > 0)
    }

    /// Twin: with no words on the anchor every part is centered, as before.
    @Test func withoutTheAnchorsWordsEveryPartIsCentered() {
        let placed = rowPartTops([RowPart(height: 40), RowPart(height: 20)], anchor: 0)
        #expect(placed.tops == [0, 10])
        #expect(placed.height == 40)
    }

    /// Fails without the change: the busy spinner was centered on its word's block, so beside a word
    /// of two lines it sat between them, under the title's line. Laid on the word's first baseline by
    /// `rowControlGuide`, its middle is the word's first-line cap middle, which `rowPartTops` puts on
    /// the title's cap middle; and it lands where `rowPartTops` puts any part without words.
    @Test func aSpinnerOnItsWordsBaselineSitsOnTheTitlesLine() {
        let spinner = 18.0
        for word in [value, RowPart(height: 37, baseline: 13.5, capHeight: 9.9)] {
            let placed = rowPartTops([title, word], anchor: 0)
            let wordTop = placed.tops[1]
            let spinnerTop = wordTop + (word.baseline ?? 0) - rowControlGuide(height: spinner, capHeight: word.capHeight ?? 0)
            #expect(abs(spinnerTop + spinner / 2 - capMiddle(title, top: placed.tops[0])) < 1e-9, "\(word)")
            #expect(abs(spinnerTop + spinner / 2 - (wordTop + word.height / 2)) > 1 || word.height < 20, "\(word)")
        }
        let beside = rowPartTops([title, RowPart(height: spinner)], anchor: 0)
        #expect(abs(beside.tops[1] - (beside.tops[0] + 16 - rowControlGuide(height: spinner, capHeight: 11.4))) < 1e-9)
        #expect(rowControlGuide(height: 18, capHeight: 10) == 14)
    }

    /// Fails without the change: a stacked row's line is laid out by the rule. The title takes the
    /// whole width, a chevron its own, the value what its words need up to what is left, and the line
    /// ends at the row's trailing edge.
    @Test func aStackedRowsLineEndsAtTheTrailingEdge() {
        let line = rowStackedLine(total: 300, ideal: [500, 90, 18], shares: [1, 0.8, nil], spacing: 12)
        #expect(line.widths == [300, 90, 18])
        #expect(line.lineStart == 300 - (90 + 12 + 18))
        let long = rowStackedLine(total: 300, ideal: [500, 400, 18], shares: [1, 0.8, nil], spacing: 12)
        #expect(long.widths == [300, 270, 18])
        #expect(long.lineStart == 0)
        let alone = rowStackedLine(total: 300, ideal: [120, 60], shares: [1, 0.8], spacing: 12)
        #expect(alone.widths == [300, 60] && alone.lineStart == 240)
    }

    /// Fails without the change: at the largest text Share sat five lines under its title, under the
    /// bar at rest. A row with a helper puts its value under the helper there; others keep it beside.
    @Test func theValueGoesUnderTheHelperOnlyAtTheAccessibilitySizes() {
        #expect(rowStacksValue(accessibilitySize: true, hasHelper: true))
        #expect(!rowStacksValue(accessibilitySize: true, hasHelper: false))
        #expect(!rowStacksValue(accessibilitySize: false, hasHelper: true))
        #expect(!rowStacksValue(accessibilitySize: false, hasHelper: false))
    }
}
