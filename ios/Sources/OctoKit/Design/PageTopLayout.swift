import Foundation

/// Window and navigation bar measurements reported by `BarFrameProbe`.
public struct BarProbeMetrics: Equatable, Sendable {
    public let windowTop: Double
    public let cornerTop: Double
    public let barHeight: Double
    public let barInSideColumn: Bool
    public let backInBarX: Double
    public let backInBarY: Double
    public let backMeasured: Bool

    public init(
        windowTop: Double,
        cornerTop: Double,
        barHeight: Double,
        barInSideColumn: Bool,
        backInBarX: Double,
        backInBarY: Double,
        backMeasured: Bool = false
    ) {
        self.windowTop = windowTop
        self.cornerTop = cornerTop
        self.barHeight = barHeight
        self.barInSideColumn = barInSideColumn
        self.backInBarX = backInBarX
        self.backInBarY = backInBarY
        self.backMeasured = backMeasured
    }
}

/// Pure layout math for `PageTop`: decides where a page's scrolling content starts so a pushed
/// page's big title shares the native back button's vertical middle across iPhone, iPad, and
/// iPhone Duo, without ever latching a stale or negative `headerGap` during push or bar transitions.
public struct PageTopLayout: Equatable, Sendable {
    public static let defaultBackX: Double = 38
    public static let defaultBackY: Double = 21.7
    public static let probeOffset: Double = 8

    public let hasBack: Bool
    public let titleBesideBack: Bool
    public var windowMeasured = false
    public var status: Double = 0
    public var cornerTop: Double = 0
    public var barHeight: Double = 0
    public var barInSideColumn = false
    public var backInBarX: Double = PageTopLayout.defaultBackX
    public var backInBarY: Double = PageTopLayout.defaultBackY
    public var headerLeft: Double = 0
    public var headerHoldsHeight = false
    public var headerSlotY: Double?
    public var headerSlotAppliedTop: Double?
    public var slotEpoch: Int = 0
    public var headerGap: Double?
    public var lineHeight: Double?
    public var lineInHeader: Double?
    public var titleSize: Double?
    public var scrolled: Double = 0
    public var scrollInsetTop: Double?
    public var staleScrollInsetTop: Double?
    public var waited = false

    public init(hasBack: Bool, titleBesideBack: Bool) {
        self.hasBack = hasBack
        self.titleBesideBack = titleBesideBack
    }

    /// Seeds initial bar geometry from the same window's last live reading so frame 1 already
    /// applies the expected top padding, while keeping `windowMeasured = false` until this page's
    /// own probe confirms live metrics.
    public mutating func seed(from cached: BarProbeMetrics) {
        guard cached.barHeight > 1 || cached.barInSideColumn else { return }
        status = cached.windowTop
        cornerTop = cached.cornerTop
        barHeight = cached.barHeight
        barInSideColumn = cached.barInSideColumn
        backInBarX = cached.backInBarX
        backInBarY = cached.backInBarY
    }

    /// True while a horizontal top navigation bar holds the back button beside this page's title.
    public var showsBackRoom: Bool {
        hasBack && titleBesideBack && !barInSideColumn && barHeight > 1 && headerLeft < backInBarX + 22
    }

    /// The system back button's vertical middle inside the window.
    public var backY: Double { status + backInBarY }

    /// The system bar's bottom edge.
    public var barBottom: Double { status + barHeight }

    /// Top inset when no title sits beside a top-bar back button (respects Duo corner adaptation).
    public var topInset: Double { max(status, cornerTop) }

    /// Initial top padding used while measuring `headerGap`.
    public var probeTop: Double { barBottom + Self.probeOffset }

    /// Where the page's scrolling content starts.
    public var contentTop: Double {
        guard showsBackRoom else { return topInset }
        guard let headerGap, let lineInHeader, headerHoldsHeight || lineHeight != nil else { return probeTop }
        return backY - lineInHeader + (headerHoldsHeight ? 0 : lineHeight ?? 0) - headerGap
    }

    /// Whether the page can be shown where it belongs.
    public var settled: Bool {
        if waited { return true }
        guard windowMeasured else { return false }
        if hasBack && titleBesideBack && !barInSideColumn && barHeight <= 1 {
            return false
        }
        return !showsBackRoom
            || (headerGap != nil && lineInHeader != nil
                && (headerHoldsHeight || lineHeight != nil) && titleSize != nil)
    }

    /// The line the big title's capitals reach when the bar names the page.
    public var nameLine: Double {
        hasBack && !showsBackRoom && !barInSideColumn && barHeight > 1 ? barBottom : topInset
    }

    /// Applies a fresh window/bar probe reading. Keeps a measured `headerGap` across pure
    /// portrait/landscape bar-height or status-bar resizes on the same scroll container (so
    /// `contentTop` updates in one step without a shrink-race), and resets `headerGap` whenever
    /// horizontal back-room mode is entered or exited. When `headerGap` is still unmeasured and
    /// `contentTop` changes, clears stale slots and marks any mismatched `scrollInsetTop` stale.
    public mutating func apply(_ reading: BarProbeMetrics) {
        let oldAppliedTop = contentTop
        let wasShowingBack = showsBackRoom
        let wasInSideColumn = barInSideColumn
        status = reading.windowTop
        cornerTop = reading.cornerTop
        barHeight = reading.barHeight
        barInSideColumn = reading.barInSideColumn
        backInBarX = reading.backInBarX
        backInBarY = reading.backInBarY
        windowMeasured = true
        if !showsBackRoom || !wasShowingBack || barInSideColumn != wasInSideColumn {
            headerGap = nil
        }
        if headerGap == nil && abs(oldAppliedTop - contentTop) > 0.5 {
            invalidateHeaderSlot()
            if let insetTop = scrollInsetTop, abs(insetTop - max(0, contentTop)) > 0.5 {
                staleScrollInsetTop = insetTop
            } else {
                staleScrollInsetTop = nil
            }
        }
        measureGap()
    }

    /// Resets scroll-container-dependent measurements when a page swaps its scroll container
    /// (for example `ScrollView` <-> `LibraryList` in `FavoritesView`).
    public mutating func resetScrollContainer() {
        let oldAppliedTop = contentTop
        headerGap = nil
        invalidateHeaderSlot()
        scrollInsetTop = nil
        staleScrollInsetTop = (showsBackRoom && oldAppliedTop > probeTop + 0.5) ? oldAppliedTop : nil
        scrolled = 0
    }

    /// Records the header slot measured in the page's own coordinate space together with the
    /// exact `appliedTop` passed down by `PageBar` for that layout pass.
    public mutating func recordHeaderSlot(minY: Double, leading: Double?, appliedTop: Double) {
        let wasShowingBack = showsBackRoom
        let oldAppliedTop = contentTop
        if let leading {
            headerLeft = max(0, leading)
        }
        if !wasShowingBack && showsBackRoom {
            headerGap = nil
            if abs(oldAppliedTop - contentTop) > 0.5 {
                if let insetTop = scrollInsetTop, abs(insetTop - max(0, contentTop)) > 0.5 {
                    staleScrollInsetTop = insetTop
                } else {
                    staleScrollInsetTop = nil
                }
            }
        }
        headerSlotY = minY
        headerSlotAppliedTop = appliedTop
        measureGap()
    }

    /// Updates live scroll offset and top adjusted content inset from the page's scroll view.
    public mutating func updateScroll(offset: Double, insetTop: Double?) {
        scrolled = offset
        scrollInsetTop = insetTop
        if let stale = staleScrollInsetTop {
            if insetTop == nil || abs((insetTop ?? 0) - stale) > 0.5 {
                staleScrollInsetTop = nil
                if stale > probeTop + 0.5 {
                    invalidateHeaderSlot()
                }
            }
        }
        measureGap()
    }

    /// Clears stored slot readings and advances `slotEpoch` so SwiftUI `onGeometryChange` is
    /// guaranteed to re-emit even if `appliedTop` and `minY` return to previously seen values.
    private mutating func invalidateHeaderSlot() {
        if headerSlotY != nil || headerSlotAppliedTop != nil {
            headerSlotY = nil
            headerSlotAppliedTop = nil
            slotEpoch &+= 1
        }
    }

    /// Measures `headerGap` once the header has laid out at rest under `probeTop` with the scroll
    /// view's top inset updated for the current transition. Rejects negative gaps and pre-layout
    /// shrink frames from `UICollectionView`.
    private mutating func measureGap() {
        guard headerGap == nil, windowMeasured, showsBackRoom,
              staleScrollInsetTop == nil,
              abs(scrolled) < 0.5,
              let slotY = headerSlotY,
              let appliedTop = headerSlotAppliedTop,
              abs(appliedTop - probeTop) < 0.5 else { return }
        if let insetTop = scrollInsetTop, insetTop < max(0, probeTop) - 0.5 {
            return
        }
        let candidate = slotY - probeTop
        guard candidate >= -0.5 else { return }
        headerGap = max(0, candidate)
    }
}
