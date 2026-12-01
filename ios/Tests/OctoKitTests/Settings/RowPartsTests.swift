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

    /// Fails without the change: at the largest text Share sat five lines under its title, under the
    /// bar at rest. A row with a helper puts its value under the helper there; others keep it beside.
    @Test func theValueGoesUnderTheHelperOnlyAtTheAccessibilitySizes() {
        #expect(rowStacksValue(accessibilitySize: true, hasHelper: true))
        #expect(!rowStacksValue(accessibilitySize: true, hasHelper: false))
        #expect(!rowStacksValue(accessibilitySize: false, hasHelper: true))
        #expect(!rowStacksValue(accessibilitySize: false, hasHelper: false))
    }
}
