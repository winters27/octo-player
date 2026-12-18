import Foundation

/// A pure-Swift rectangle in container points, usable in Linux `OctoKitTests`.
public struct LayoutRect: Equatable, Sendable {
    public var x: Double
    public var y: Double
    public var width: Double
    public var height: Double

    public init(x: Double, y: Double, width: Double, height: Double) {
        self.x = x
        self.y = y
        self.width = width
        self.height = height
    }

    public var minX: Double { x }
    public var maxX: Double { x + max(0, width) }
    public var minY: Double { y }
    public var maxY: Double { y + max(0, height) }
}

/// A pure-Swift size in container points.
public struct LayoutSize: Equatable, Sendable {
    public var width: Double
    public var height: Double

    public init(width: Double, height: Double) {
        self.width = width
        self.height = height
    }
}

/// Safe-area insets in container points.
public struct LayoutInsets: Equatable, Sendable {
    public var top: Double
    public var leading: Double
    public var bottom: Double
    public var trailing: Double

    public init(top: Double = 0, leading: Double = 0, bottom: Double = 0, trailing: Double = 0) {
        self.top = top
        self.leading = leading
        self.bottom = bottom
        self.trailing = trailing
    }
}

/// A display division reported by the system (`reservedRegions(kind: .division, options: .includeInactive)`),
/// classified in its observing container's coordinates.
public enum DuoFold: Equatable, Sendable {
    case none
    /// A vertical crease or bent hinge band splitting the container left-to-right.
    case vertical(minX: Double, maxX: Double)
    /// A horizontal crease or bent hinge band splitting the container top-to-bottom.
    case horizontal(minY: Double, maxY: Double)

    /// True while a vertical crease or bent band splits the container left-to-right.
    public var isVertical: Bool {
        if case .vertical = self { return true }
        return false
    }

    /// True while a horizontal crease or bent band splits the container top-to-bottom.
    public var isHorizontal: Bool {
        if case .horizontal = self { return true }
        return false
    }

    /// Resolves the active division inside `container` from raw system division rects.
    /// Zero-width vertical creases (flat open Duo) and zero-height horizontal creases (flat tall Duo)
    /// are preserved when they lie strictly inside the container; rects completely outside or covering
    /// the container edge are ignored.
    public static func from(regions: [LayoutRect], container: LayoutSize) -> DuoFold {
        guard container.width > 1, container.height > 1 else { return .none }
        let edgeMargin = 40.0
        for rect in regions {
            let finite = rect.x.isFinite && rect.y.isFinite && rect.width.isFinite && rect.height.isFinite
            guard finite else { continue }
            let clampedMinX = max(0, min(container.width, rect.minX))
            let clampedMaxX = max(0, min(container.width, rect.maxX))
            let clampedMinY = max(0, min(container.height, rect.minY))
            let clampedMaxY = max(0, min(container.height, rect.maxY))
            let spanW = clampedMaxX - clampedMinX
            let spanH = clampedMaxY - clampedMinY

            // Vertical division: spans most of container height, narrow relative to width, inside horizontal edges.
            if spanH >= container.height * 0.5, spanW < container.width * 0.4,
               rect.minX >= edgeMargin, rect.maxX <= container.width - edgeMargin {
                return .vertical(minX: clampedMinX, maxX: clampedMaxX)
            }
            // Horizontal division: spans most of container width, narrow relative to height, inside vertical edges.
            if spanW >= container.width * 0.5, spanH < container.height * 0.4,
               rect.minY >= edgeMargin, rect.maxY <= container.height - edgeMargin {
                return .horizontal(minY: clampedMinY, maxY: clampedMaxY)
            }
        }
        return .none
    }

    /// Shifts a root-space fold into safe-area-inset usable coordinates.
    public func inset(by insets: LayoutInsets, usable: LayoutSize, isRTL: Bool = false) -> DuoFold {
        guard usable.width > 1, usable.height > 1 else { return .none }
        switch self {
        case .none:
            return .none
        case .vertical(let minX, let maxX):
            // In RTL, SwiftUI's `insets.leading` is the physical RIGHT edge while `reservedRegions`
            // reports physical left-to-right X; convert to leading-to-trailing usable coordinates.
            let physicalLeftInset = isRTL ? insets.trailing : insets.leading
            let shiftedMin = minX - physicalLeftInset
            let shiftedMax = maxX - physicalLeftInset
            guard shiftedMin > 40, shiftedMax < usable.width - 40 else { return .none }
            if isRTL {
                return .vertical(minX: usable.width - shiftedMax, maxX: usable.width - shiftedMin)
            }
            return .vertical(minX: shiftedMin, maxX: shiftedMax)
        case .horizontal(let minY, let maxY):
            let shiftedMin = minY - insets.top
            let shiftedMax = maxY - insets.top
            guard shiftedMin > 40, shiftedMax < usable.height - 40 else { return .none }
            return .horizontal(minY: shiftedMin, maxY: shiftedMax)
        }
    }
}

/// Column count and cell width for album, artist, playlist and discovery grids across phone, Duo and iPad.
public struct AdaptiveGridLayout: Equatable, Sendable {
    public let columns: Int
    public let cellWidth: Double

    public init(columns: Int, cellWidth: Double) {
        self.columns = columns
        self.cellWidth = cellWidth
    }
}

public enum AdaptiveGrid {
    /// Computes the responsive column count and card width from the measured container width.
    /// When a centered vertical fold is present, snaps to an even column count (2, 4, 6) so
    /// flat split grids align cleanly on both sides of the crease.
    public static func layout(
        containerWidth: Double,
        horizontalPadding: Double = 20,
        spacing: Double = 14,
        minimumItemWidth: Double = 150,
        minColumns: Int = 2,
        maxColumns: Int = 6,
        fold: DuoFold = .none
    ) -> AdaptiveGridLayout {
        let usable = max(0, containerWidth - horizontalPadding * 2)
        guard usable > 0 else {
            return AdaptiveGridLayout(columns: max(1, minColumns), cellWidth: 0)
        }
        let step = max(1, minimumItemWidth + spacing)
        var columns = Int(((usable + spacing) / step).rounded(.down))
        columns = min(max(columns, max(1, minColumns)), max(max(1, minColumns), maxColumns))
        if fold.isVertical, columns > 1, columns % 2 != 0 {
            let evenUp = columns + 1
            let evenDown = columns - 1
            let upWidth = (usable - spacing * Double(evenUp - 1)) / Double(evenUp)
            if evenUp <= maxColumns, upWidth >= minimumItemWidth * 0.88 {
                columns = evenUp
            } else if evenDown >= max(2, minColumns) {
                columns = evenDown
            }
        }
        let cell = max(0, (usable - spacing * Double(columns - 1)) / Double(columns))
        return AdaptiveGridLayout(columns: columns, cellWidth: cell)
    }
}

/// Full-player layout mode driven purely by measured container geometry and fold regions.
public enum PlayerArrangement: Equatable, Sendable {
    case stacked
    case sideBySide
}

/// Layout geometry for `NowPlayingView` and `RemotePlayerView`, keeping a single stable view tree
/// (`AnyLayout`) across fold/unfold and iPad Split View resizes.
public struct PlayerSplitLayout: Equatable, Sendable {
    public let arrangement: PlayerArrangement
    public let roomy: Bool
    /// Explicit leading (artwork) pane width in side-by-side mode, or nil to let layout share space.
    public let leadingPaneWidth: Double?
    /// Explicit trailing (controls/lyrics) pane width in side-by-side mode, or nil to share space.
    public let trailingPaneWidth: Double?
    /// Horizontal gap between artwork and controls in side-by-side mode (expands cleanly over a bent vertical hinge).
    public let horizontalGap: Double
    /// Maximum artwork side length in points.
    public let artMaxSide: Double
    /// Maximum artwork pane height when stacked above a horizontal fold (open tall Duo), else nil.
    public let stackedArtMaxHeight: Double?
    /// Extra vertical gap inserted across a horizontal fold in stacked mode.
    public let verticalFoldGap: Double

    public var isSideBySide: Bool { arrangement == .sideBySide }

    /// Computes player geometry from the full stage `size`, safe-area `insets`, and root-space `fold`.
    public static func resolve(
        size: LayoutSize,
        insets: LayoutInsets,
        fold: DuoFold,
        horizontalPadding: Double = 24,
        topChromeHeight: Double = 44,
        isRTL: Bool = false
    ) -> PlayerSplitLayout {
        let usable = LayoutSize(
            width: max(0, size.width - insets.leading - insets.trailing),
            height: max(0, size.height - insets.top - insets.bottom)
        )
        let localFold = fold.inset(by: insets, usable: usable, isRTL: isRTL)
        let contentWidth = max(0, usable.width - horizontalPadding * 2)

        switch localFold {
        case .vertical(let minX, let maxX) where usable.width >= 560 && usable.height >= 320:
            let creaseW = max(0, maxX - minX)
            let margin = 12.0
            let gutter = creaseW + margin * 2
            let leftEdge = horizontalPadding
            let rightEdge = usable.width - horizontalPadding
            let rawLeft = max(0, (minX - margin) - leftEdge)
            let rawRight = max(0, rightEdge - (maxX + margin))
            let availPanes = max(0, contentWidth - gutter)
            let leadingW: Double
            let trailingW: Double
            if rawLeft >= 180 && rawRight >= 180 {
                leadingW = rawLeft
                trailingW = rawRight
            } else {
                let sum = max(1, rawLeft + rawRight)
                leadingW = availPanes * (rawLeft / sum)
                trailingW = availPanes - leadingW
            }
            let artCap = min(440, min(leadingW, max(160, usable.height - 24)))
            return PlayerSplitLayout(
                arrangement: .sideBySide,
                roomy: usable.height >= 360,
                leadingPaneWidth: leadingW,
                trailingPaneWidth: trailingW,
                horizontalGap: gutter,
                artMaxSide: artCap,
                stackedArtMaxHeight: nil,
                verticalFoldGap: 0
            )
        case .horizontal(let minY, let maxY) where usable.height >= 520:
            let creaseH = max(0, maxY - minY)
            let margin = 8.0
            let foldGap = creaseH + margin * 2
            let topPaneHeight = max(160 + topChromeHeight, minY - margin)
            let artBudget = max(160, topPaneHeight - topChromeHeight)
            let artCap = min(contentWidth, artBudget)
            return PlayerSplitLayout(
                arrangement: .stacked,
                roomy: true,
                leadingPaneWidth: nil,
                trailingPaneWidth: nil,
                horizontalGap: 0,
                artMaxSide: artCap,
                stackedArtMaxHeight: topPaneHeight,
                verticalFoldGap: foldGap
            )
        default:
            let sideBySide = usable.width > usable.height && usable.width >= 560
            if sideBySide {
                let gutter = 32.0
                let paneWidth = max(180, (contentWidth - gutter) / 2)
                let artCap = min(460, min(paneWidth, max(160, usable.height - 24)))
                return PlayerSplitLayout(
                    arrangement: .sideBySide,
                    roomy: usable.height >= 360,
                    leadingPaneWidth: nil,
                    trailingPaneWidth: nil,
                    horizontalGap: gutter,
                    artMaxSide: artCap,
                    stackedArtMaxHeight: nil,
                    verticalFoldGap: 0
                )
            }
            return PlayerSplitLayout(
                arrangement: .stacked,
                roomy: true,
                leadingPaneWidth: nil,
                trailingPaneWidth: nil,
                horizontalGap: 0,
                artMaxSide: min(max(120, contentWidth), 520),
                stackedArtMaxHeight: nil,
                verticalFoldGap: 0
            )
        }
    }
}

/// Readable column width cap for settings, forms and text-heavy pages on wide flat displays.
public enum ReadableWidth {
    public static let threshold: Double = 760
    public static let maximum: Double = 720

    /// Returns `720` on wide flat displays (`containerWidth > 760`), or `nil` (full width)
    /// on compact windows and when a vertical fold splits a scrolling list.
    public static func maxWidth(for containerWidth: Double, fold: DuoFold) -> Double? {
        guard !fold.isVertical, containerWidth > threshold else { return nil }
        return maximum
    }
}
