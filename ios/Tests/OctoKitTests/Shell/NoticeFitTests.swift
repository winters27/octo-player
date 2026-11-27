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
}
