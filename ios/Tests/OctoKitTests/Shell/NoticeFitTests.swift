import Foundation
import Testing
@testable import OctoKit

/// How a run's long notice and a health sheet are laid out at the largest text.
@Suite struct NoticeFitTests {
    /// Fails without the change: the words took any height they asked for, past the glass.
    @Test func aLongNoticesWordsKeepUnderHalfOfTheScreen() {
        #expect(longNoticeWordsHeight(screen: 852) == 383)
        #expect(longNoticeWordsHeight(screen: 667) == 300)
        for screen in [568.0, 667, 852, 932, 1_366] {
            #expect(longNoticeWordsHeight(screen: screen) < screen / 2)
        }
    }

    /// Fails without the change: the action sat beside the words at every size and took two fifths
    /// of their width. Twin: a line or two, or the usual sizes, keep it beside.
    @Test func theActionGoesUnderALongNoticesWordsOnlyAtTheAccessibilitySizes() {
        #expect(longNoticeStacksAction(long: true, accessibilitySize: true))
        #expect(!longNoticeStacksAction(long: true, accessibilitySize: false))
        #expect(!longNoticeStacksAction(long: false, accessibilitySize: true))
        #expect(!longNoticeStacksAction(long: false, accessibilitySize: false))
    }

    /// Fails without the change: the sheet opened at half height at every size.
    @Test func aHealthSheetOpensFullHeightOnlyAtTheAccessibilitySizes() {
        #expect(healthSheetOpensLarge(accessibilitySize: true))
        #expect(!healthSheetOpensLarge(accessibilitySize: false))
    }

    /// Fails without the change: the words were given a frame as tall as the cap, so a one-line
    /// notice's glass filled 45% of the screen. A one-line notice takes its own height; a long
    /// one takes the cap and scrolls.
    @Test func aOneLineNoticeTakesItsOwnHeightAndALongOneTheCap() {
        let cap = longNoticeWordsHeight(screen: 852)
        #expect(heightUpTo(proposed: nil, cap: cap) == cap)
        #expect(heightUpTo(proposed: 120, cap: cap) == 120)
        #expect(heightUpTo(proposed: 900, cap: cap) == cap)
        #expect(wordsHeightTaken(content: 40, proposed: 900, cap: cap) == 40)
        #expect(wordsHeightTaken(content: 40, proposed: nil, cap: cap) == 40)
        #expect(wordsHeightTaken(content: 2_000, proposed: 900, cap: cap) == cap)
    }

    /// Fails without the change: the length and button sat beside the title at every size and were
    /// cut to "2:..." at the largest. Twin: at the default size the row is as it was.
    @Test func aSongRowPutsItsTailOnASecondLineOnlyAtTheAccessibilitySizes() {
        #expect(songRowStacksTail(accessibilitySize: true))
        #expect(!songRowStacksTail(accessibilitySize: false))
    }

    /// Fails without the change: a capsule kept its fixed height while its words grew, so the
    /// words were cut. At the largest size the capsule is at least its words and their room; at
    /// the default size it is as tall as it was.
    @Test func aButtonsCapsuleHoldsItsWordsAtTheLargestTextAndIsUnchangedAtTheDefault() {
        #expect(buttonCapsuleHeight(minimum: 50, labelHeight: 60, accessibilitySize: true) >= 60)
        #expect(buttonCapsuleHeight(minimum: 50, labelHeight: 60, accessibilitySize: true) == 80)
        #expect(buttonCapsuleHeight(minimum: 50, labelHeight: 18, accessibilitySize: false) == 50)
        #expect(buttonCapsuleHeight(minimum: 40, labelHeight: 17, accessibilitySize: false) == 40)
        #expect(buttonVerticalPadding(accessibilitySize: false) == 0)
    }

    /// Fails without the change: the short label never showed (the line gave it unlimited
    /// width), so the long one pushed the title off the line at the largest text.
    @Test func theFixAllButtonSaysItShortAtTheAccessibilitySizesOnly() {
        #expect(fixAllLabelFor(.noGenre, count: 1, accessibilitySize: false) == "Fill in 1 song from its album")
        #expect(fixAllLabelFor(.noGenre, count: 1, accessibilitySize: true) == "Fill in 1 song")
        #expect(fixAllLabelFor(.noLength, count: 3, accessibilitySize: true) == "Find better copies")
        #expect(fixAllLabelFor(.duplicates, count: 2, accessibilitySize: true) == HealthCheck.duplicates.fixAllLabel(2))
    }

    /// Fails without the change: a song's title took one line at every size. Twin: at the usual
    /// sizes the row is as it was.
    @Test func aSongRowsTitleTakesTwoLinesOnlyAtTheAccessibilitySizes() {
        #expect(songRowTextLines(accessibilitySize: true) == 2)
        #expect(songRowTextLines(accessibilitySize: false) == 1)
    }

    /// Fails without the change: "Undid the changes to 4 / songs." stranded one word on a line. The
    /// last two words are joined at display time; one word, or none, is left alone.
    @Test func aNoticesLastTwoWordsAreJoinedForDisplay() {
        #expect("Undid the changes to 4 songs.".withoutLoneWord == "Undid the changes to 4\u{00A0}songs.")
        #expect("then let the server rescan.".withoutLoneWord == "then let the server\u{00A0}rescan.")
        #expect("Done".withoutLoneWord == "Done")
        #expect("".withoutLoneWord == "")
        #expect("a b".withoutLoneWord == "a\u{00A0}b")
        #expect("Undid the changes".withoutLoneWord.replacingOccurrences(of: "\u{00A0}", with: " ") == "Undid the changes")
    }

    /// Fails without the change: the pill's label was a fixed 12 pt and its veil a fixed 56 pt,
    /// a speck over words 50 pt tall at the largest text. At the default size it is as it was.
    @Test func theMoreBelowPillGrowsWithTheText() {
        let usual = moreBelowMetrics(scale: 1)
        #expect(usual.label == 12 && usual.chevron == 11 && usual.veil == 56)
        let largest = moreBelowMetrics(scale: 3)
        #expect(largest.label == 36 && largest.chevron == 33 && largest.veil == 168)
    }

    /// Fails without the change: "Wren Alder / • Demos" put a dot at the end of a line.
    @Test func aSubtitleStacksWithoutItsDotAtTheAccessibilitySizes() {
        #expect(stackedSubtitle("Wren Alder • Demos") == "Wren Alder\nDemos")
        #expect(stackedSubtitle("Wren Alder") == "Wren Alder")
        #expect(!stackedSubtitle("A • B • C").contains("•"))
    }

    /// Fails without the change: the started-over notice with its downloads part, 41 words, went
    /// after 7.5 s like any long one. Twin: short notices and the shorter long ones keep their time.
    @Test func aLongNoticeStaysAsLongAsItsWordsTakeToRead() {
        let downloads = LaunchWords.startedOver(keptServer: true, heldDownloads: true)
        #expect(noticeSeconds(words: downloads, action: false, long: true) == 12.25)
        #expect(noticeSeconds(words: LaunchWords.startedOver(keptServer: true, heldDownloads: false), action: false, long: true) == 7.5)
        #expect(noticeSeconds(words: LaunchWords.startedOver(keptServer: false, heldDownloads: false), action: false, long: true) == 7.5)
        #expect(noticeSeconds(words: downloads, action: false, long: false) == 3.5)
        #expect(noticeSeconds(words: "Added to the queue", action: false, long: false) == 3.5)
        #expect(noticeSeconds(words: "Removed", action: true, long: false) == 6)
        #expect(noticeSeconds(words: "Two words", action: true, long: true) == 10)
    }

    /// Fails without the change: the notice went on its timer while its words were being scrolled.
    /// A scroll holds it; when the scroll stops it stays to be read on, longer with more below.
    @Test func aNoticeStaysWhileItsWordsAreScrolledAndLeavesTimeToReadOn() {
        var hold = NoticeHold(shownAt: 10, seconds: 7.5)
        #expect(hold.left(at: 11) == 6.5)
        hold.scrollStarted()
        #expect(hold.left(at: 30) == nil)
        hold.scrollStopped(at: 30, moreBelow: true)
        #expect(hold.left(at: 30) == NoticeHold.readOn)
        hold.scrollStarted()
        hold.scrollStopped(at: 35, moreBelow: false)
        #expect(hold.left(at: 35) == NoticeHold.readEnd)
        #expect(hold.left(at: 39) == 0)
        var quick = NoticeHold(shownAt: 0, seconds: 12.25)
        quick.scrollStarted()
        quick.scrollStopped(at: 1, moreBelow: false)
        #expect(quick.left(at: 1) == 11.25)
        #expect(NoticeHold.readOn == 8 && NoticeHold.readEnd == 4)
    }

    /// Fails without the change: the bar kept its words at the largest text, and its title, held to
    /// half its size, sat at half the buttons' height.
    @Test func aSheetsBarShowsIconsOnlyAtTheAccessibilitySizes() {
        #expect(sheetBarShowsIcons(accessibilitySize: true))
        #expect(!sheetBarShowsIcons(accessibilitySize: false))
    }

    /// Fails without the change: the fades were straight ramps, which show both of their ends as
    /// lines. The stops run from nothing to full, each inner one under the straight line.
    @Test func softEdgesAreEased() {
        #expect(softEdgeStops.first == SoftEdgeStop(location: 0, opacity: 0))
        #expect(softEdgeStops.last == SoftEdgeStop(location: 1, opacity: 1))
        #expect(softEdgeStops.count == 4)
        for (a, b) in zip(softEdgeStops, softEdgeStops.dropFirst()) {
            #expect(a.location < b.location && a.opacity < b.opacity)
        }
        for stop in softEdgeStops.dropFirst().dropLast() {
            #expect(stop.opacity < stop.location, "\(stop)")
        }
    }
}
