import SwiftUI

/// An album's facts under its title, centered, with a dot between two on the same line. A line
/// breaks only between facts, so a fact never splits and a dot never ends a line; a fact wider
/// than the whole line wraps alone.
struct FactsLine: View {
    let facts: [String]

    var body: some View {
        FactsFlow {
            ForEach(Array(facts.enumerated()), id: \.offset) { _, fact in
                Text(fact).multilineTextAlignment(.center)
            }
            ForEach(0..<max(facts.count - 1, 0), id: \.self) { _ in
                Text(" • ").accessibilityHidden(true)
            }
        }
        .font(.octoCaption)
        .foregroundStyle(OctoColor.textMuted)
        .accessibilityElement(children: .combine)
    }
}

/// Lays out `n` facts then `n - 1` dots: as many facts to a line as fit with a dot between them,
/// each line centered. Dots not needed (where a line breaks) are placed out of sight.
private struct FactsFlow: Layout {
    private struct Lines {
        var rows: [[Int]] = []
        var widths: [CGFloat] = []
        var heights: [CGFloat] = []
    }

    private func sizes(_ subviews: Subviews, width: CGFloat) -> (items: [CGSize], dot: CGSize) {
        let count = (subviews.count + 1) / 2
        let items = subviews.prefix(count).map { view -> CGSize in
            let natural = view.sizeThatFits(.unspecified)
            return natural.width <= width ? natural : view.sizeThatFits(ProposedViewSize(width: width, height: nil))
        }
        let dot = subviews.count > count ? subviews[count].sizeThatFits(.unspecified) : .zero
        return (items, dot)
    }

    private func lines(_ items: [CGSize], dot: CGSize, width: CGFloat) -> Lines {
        var lines = Lines()
        var row: [Int] = []
        var rowWidth: CGFloat = 0
        var rowHeight: CGFloat = 0
        for (index, item) in items.enumerated() {
            let joined = rowWidth + dot.width + item.width
            if row.isEmpty {
                row = [index]
                rowWidth = item.width
                rowHeight = item.height
            } else if joined > width {
                lines.rows.append(row)
                lines.widths.append(rowWidth)
                lines.heights.append(rowHeight)
                row = [index]
                rowWidth = item.width
                rowHeight = item.height
            } else {
                row.append(index)
                rowWidth = joined
                rowHeight = max(rowHeight, item.height)
            }
        }
        if !row.isEmpty {
            lines.rows.append(row)
            lines.widths.append(rowWidth)
            lines.heights.append(rowHeight)
        }
        return lines
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? .infinity
        let (items, dot) = sizes(subviews, width: width)
        let laid = lines(items, dot: dot, width: width)
        return CGSize(width: laid.widths.max() ?? 0, height: laid.heights.reduce(0, +))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let (items, dot) = sizes(subviews, width: bounds.width)
        let laid = lines(items, dot: dot, width: bounds.width)
        let count = items.count
        var used = Set<Int>()
        var y = bounds.minY
        for (at, row) in laid.rows.enumerated() {
            var x = bounds.minX + (bounds.width - laid.widths[at]) / 2
            for (place, index) in row.enumerated() {
                if place > 0 {
                    let dotIndex = count + index - 1
                    subviews[dotIndex].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(dot))
                    used.insert(dotIndex)
                    x += dot.width
                }
                subviews[index].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(items[index]))
                x += items[index].width
            }
            y += laid.heights[at]
        }
        for index in count..<subviews.count where !used.contains(index) {
            subviews[index].place(at: CGPoint(x: -10_000, y: -10_000), proposal: ProposedViewSize(dot))
        }
    }
}
