import Foundation

/// The tallest a run's long notice may make its words, in points: under half of the screen, so
/// the glass keeps clear of the clock above it and the bar below it, and the words scroll inside
/// it past that.
public func longNoticeWordsHeight(screen: Double) -> Double {
    (screen * 0.45).rounded(.down)
}

/// Whether a notice's action goes under its words, at their end, instead of beside them: for a
/// run's long notice at the accessibility text sizes, where beside them it would take two fifths
/// of the width and leave the words a word or two to a line.
public func longNoticeStacksAction(long: Bool, accessibilitySize: Bool) -> Bool {
    long && accessibilitySize
}

/// Whether a health sheet opens at its full height instead of half: at the accessibility text
/// sizes, where half a screen holds only the sheet's first paragraph.
public func healthSheetOpensLarge(accessibilitySize: Bool) -> Bool {
    accessibilitySize
}
