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

/// Points of room above and below a button's words at the accessibility text sizes, so the
/// capsule holds its words as they grow instead of cutting them at a fixed height.
public func buttonVerticalPadding(accessibilitySize: Bool) -> Double {
    accessibilitySize ? 10 : 0
}

/// How tall a button's capsule is: at least its own height, and at the accessibility sizes at
/// least its words and their room above and below.
public func buttonCapsuleHeight(minimum: Double, labelHeight: Double, accessibilitySize: Bool) -> Double {
    max(minimum, labelHeight + 2 * buttonVerticalPadding(accessibilitySize: accessibilitySize))
}

/// The label of the page's fix-all button for `count` items: the whole one at the usual text
/// sizes, the short one at the accessibility sizes, where the whole one would push the page's
/// title off the line.
public func fixAllLabelFor(_ check: HealthCheck, count: Int, accessibilitySize: Bool) -> String {
    accessibilitySize ? check.fixAllShortLabel(count) : check.fixAllLabel(count)
}

/// How many lines a song row's title and artist take: two at the accessibility sizes, where one
/// would leave a word or two, one at the usual sizes. A title may end in an ellipsis; the row's
/// length, count and button never do.
public func songRowTextLines(accessibilitySize: Bool) -> Int {
    accessibilitySize ? 2 : 1
}
