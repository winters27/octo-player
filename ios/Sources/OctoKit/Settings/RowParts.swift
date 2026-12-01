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
        return baseline - rowControlGuide(height: part.height, capHeight: cap)
    }
    let first = raw.min() ?? 0
    let tops = raw.map { $0 - first }
    let height = zip(tops, parts).map { $0 + $1.height }.max() ?? 0
    return (tops, height)
}

/// How far below its top a part without words (a chevron, a switch, a spinner) meets the baseline of
/// the words it sits beside, so that its middle is on their cap middle: half its height and half
/// their cap height. Laid against a baseline, such a part sits as `rowPartTops` places it.
public func rowControlGuide(height: Double, capHeight: Double) -> Double {
    height / 2 + capHeight / 2
}

/// A stacked row's line under its title: each part's width, and where the line starts from the
/// row's leading edge so it ends at the trailing edge. A title (a share of 1 or more) takes the
/// whole `total`; a part with no share (a chevron, a switch) its own `ideal`; a value what its words
/// need, up to the room the others leave.
public func rowStackedLine(total: Double, ideal: [Double], shares: [Double?], spacing: Double) -> (widths: [Double], lineStart: Double) {
    let rest = shares.indices.filter { (shares[$0] ?? 0) < 1 }
    let fixed = rest.filter { shares[$0] == nil }.map { ideal[$0] }.reduce(0, +)
    let gaps = spacing * Double(max(rest.count - 1, 0))
    let room = max(0, total - fixed - gaps)
    let widths = shares.indices.map { index -> Double in
        guard let share = shares[index] else { return ideal[index] }
        return share >= 1 ? total : min(ideal[index], room)
    }
    let line = rest.map { widths[$0] }.reduce(0, +) + gaps
    return (widths, total - line)
}

/// Whether a row's value and controls go on a line of their own under its title and helper, at the
/// trailing end: at the accessibility text sizes, for a row with a helper, where beside the title
/// they sat lines below it or squeezed it to a word a line.
public func rowStacksValue(accessibilitySize: Bool, hasHelper: Bool) -> Bool {
    accessibilitySize && hasHelper
}
