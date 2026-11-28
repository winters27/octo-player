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

/// The height a view that takes up to `cap` points is offered: what its parent proposes, never
/// more than the cap, and the cap itself when the parent names no height. A one-line notice then
/// asks for its own height, and only a long one grows to the cap.
public func heightUpTo(proposed: Double?, cap: Double) -> Double {
    min(proposed ?? cap, cap)
}

/// The height a notice's words take of what they are offered: their own, up to the offer.
public func wordsHeightTaken(content: Double, proposed: Double?, cap: Double) -> Double {
    min(content, heightUpTo(proposed: proposed, cap: cap))
}

/// Whether a song row puts its source mark, length and button on a second line under the title:
/// at the accessibility text sizes, where beside the title they would be cut to a letter or two.
public func songRowStacksTail(accessibilitySize: Bool) -> Bool {
    accessibilitySize
}
