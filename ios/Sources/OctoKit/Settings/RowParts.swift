import Foundation

/// One part of a settings row as its layout measured it: its height, and for a part with words its
/// first line's baseline from its top and its font's cap height.
public struct RowPart: Equatable, Sendable {
    public var height: Double
    public var baseline: Double?
    public var capHeight: Double?

    public init(height: Double, baseline: Double? = nil, capHeight: Double? = nil) {
        self.height = height
        self.baseline = baseline
        self.capHeight = capHeight
    }
}

/// Where each of a row's parts starts from the line's top, and how tall the line is. Every part sits
/// on the cap middle (the baseline less half the cap height) of the `anchor` part's first line: a
/// part with words puts its own first line's cap middle there, a part without words (a chevron, a
/// switch, a spinner) its middle. A value or a control beside a title with a helper under it then
/// sits on the title's line, never on the middle of the whole block. Without the anchor's words
/// every part is centered.
public func rowPartTops(_ parts: [RowPart], anchor: Int) -> (tops: [Double], height: Double) {
    guard parts.indices.contains(anchor), let baseline = parts[anchor].baseline, let cap = parts[anchor].capHeight else {
        let height = parts.map(\.height).max() ?? 0
        return (parts.map { (height - $0.height) / 2 }, height)
    }
    let middle = baseline - cap / 2
    let raw = parts.enumerated().map { index, part -> Double in
        if index == anchor { return 0 }
        if let own = part.baseline, let ownCap = part.capHeight { return middle - (own - ownCap / 2) }
        return middle - part.height / 2
    }
    let first = raw.min() ?? 0
    let tops = raw.map { $0 - first }
    let height = zip(tops, parts).map { $0 + $1.height }.max() ?? 0
    return (tops, height)
}

/// Whether a row's value and controls go on a line of their own under its title and helper, at the
/// trailing end: at the accessibility text sizes, for a row with a helper, where beside the title
/// they sat lines below it or squeezed it to a word a line.
public func rowStacksValue(accessibilitySize: Bool, hasHelper: Bool) -> Bool {
    accessibilitySize && hasHelper
}
