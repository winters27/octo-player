import Foundation
import OctoKit
import Testing

@Suite("PageTopLayout")
struct PageTopLayoutTests {
    private static let iphonePortraitBar = BarProbeMetrics(
        windowTop: 62,
        cornerTop: 0,
        barHeight: 54,
        barInSideColumn: false,
        backInBarX: 38,
        backInBarY: 22,
        backMeasured: true
    )

    @Test func race1StalePreLayoutCollectionViewFrameNeverLatchesNegativeHeaderGap() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32

        // Frame 1: List lays out before bar probe reports (appliedTop = 0, slotY = 47.2)
        layout.recordHeaderSlot(minY: 47.2, leading: 0, appliedTop: 0)
        #expect(layout.headerGap == nil)

        // Bar probe reports real iPhone portrait bar (probeTop = 62 + 54 + 8 = 124)
        layout.apply(Self.iphonePortraitBar)
        #expect(layout.probeTop == 124)
        #expect(layout.headerGap == nil)

        // Stale frame arrives during push animation while UICollectionView is still at old Y=47.2
        // even though PageBar has already started passing appliedTop=124
        layout.recordHeaderSlot(minY: 47.2, leading: 0, appliedTop: 124)
        #expect(layout.headerGap == nil, "stale minY < probeTop must never latch a negative headerGap")
        #expect(layout.contentTop == 124)

        // UICollectionView finishes applying safeAreaPadding(.top, 124) and moves cell 0 to 147.8
        layout.updateScroll(offset: 0, insetTop: 124)
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)

        #expect(layout.headerGap != nil)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        // back.y (84.0) - lineInHeader (27.1) + lineHeight (62.3) - headerGap (23.8) = 95.4
        #expect(abs(layout.contentTop - 95.4) < 0.01)
        #expect(layout.settled)
    }

    @Test func race2NilLeadingDuringOffscreenPushNeverHidesBackRoomOrTriggersNegativeGap() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32

        // Even if coordinate space bounds are nil on the very first pass, leading stays 0 (not 393)
        layout.recordHeaderSlot(minY: 8, leading: nil, appliedTop: 0)
        #expect(layout.headerLeft == 0)

        layout.apply(Self.iphonePortraitBar)
        #expect(layout.showsBackRoom)
        #expect(layout.contentTop == 124)

        // ScrollView page (AlbumsView) places headerSlot at probeTop + 8 = 132
        layout.updateScroll(offset: 0, insetTop: 124)
        layout.recordHeaderSlot(minY: 132, leading: 0, appliedTop: 124)
        #expect(abs((layout.headerGap ?? -1) - 8.0) < 0.01)
        #expect(abs(layout.contentTop - 111.2) < 0.01)
        #expect(layout.settled)
    }

    @Test func race3DelayedAdjustedContentInsetDefersMeasurementUntilScrollViewCatchesUp() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32
        layout.apply(Self.iphonePortraitBar)

        // ScrollView still reports insetTop = 0 while safeAreaPadding(.top, 124) is in flight
        layout.updateScroll(offset: 0, insetTop: 0)
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        #expect(layout.headerGap == nil, "must wait until UIScrollView adjustedContentInset catches up")

        // adjustedContentInset KVO fires once UIKit applies top padding
        layout.updateScroll(offset: 0, insetTop: 124)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - 95.4) < 0.01)
        #expect(layout.settled)
    }

    @Test func warmCacheSeedMeasuresImmediatelyOnFrame1WithoutZeroToProbeJump() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.seed(from: Self.iphonePortraitBar)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32

        // Frame 1 already renders with appliedTop = 124, while settled waits for live probe
        #expect(layout.contentTop == 124)
        #expect(!layout.settled)
        layout.updateScroll(offset: 0, insetTop: 124)
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        #expect(layout.headerGap == nil, "must still wait for live window probe")

        // Live probe confirms identical metrics -> keeps stored slot and measures immediately
        layout.apply(Self.iphonePortraitBar)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - 95.4) < 0.01)
        #expect(layout.settled)
    }

    @Test func portraitToLandscapeRotationPreservesMeasuredGapAndNeverOverMeasures() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32
        layout.apply(Self.iphonePortraitBar)
        layout.updateScroll(offset: 0, insetTop: 124)
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - 95.4) < 0.01)

        // Rotate to compact landscape bar (status 0, barHeight 32, backInBarY 16 -> probeTop 40)
        // while UICollectionView still holds portrait scrollInsetTop = 95.4 and slotY = 119.2.
        layout.updateScroll(offset: 0, insetTop: 95.4)
        let landscape = BarProbeMetrics(
            windowTop: 0,
            cornerTop: 0,
            barHeight: 32,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 16,
            backMeasured: true
        )
        layout.apply(landscape)
        // Same scroll container keeps its exact gap (23.8) and jumps directly to landscape contentTop
        // without passing through a shrink re-measurement race.
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        let expectedLandscapeTop = 16.0 - 27.1 + 62.3 - 23.8
        #expect(abs(layout.contentTop - expectedLandscapeTop) < 0.01)

        // Stale portrait slot frame arriving mid-rotation cannot corrupt headerGap or contentTop
        layout.recordHeaderSlot(minY: 119.2, leading: 0, appliedTop: expectedLandscapeTop)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - expectedLandscapeTop) < 0.01)
    }

    @Test func duoOpenToClosedRemeasuresCleanlyWithoutStaleInset() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32

        // Start on open Duo (barInSideColumn = true, cornerTop = 16)
        layout.apply(BarProbeMetrics(
            windowTop: 0,
            cornerTop: 16,
            barHeight: 0,
            barInSideColumn: true,
            backInBarX: 38,
            backInBarY: 21.7
        ))
        layout.updateScroll(offset: 0, insetTop: 16)
        #expect(!layout.showsBackRoom)
        #expect(layout.contentTop == 16)

        // Fold to cover screen (barInSideColumn = false, iPhone portrait bar -> probeTop = 124)
        layout.apply(Self.iphonePortraitBar)
        #expect(layout.showsBackRoom)
        #expect(layout.headerGap == nil)
        #expect(layout.staleScrollInsetTop == 16)

        // Stale frame while scrollInsetTop is still 16 must be rejected
        layout.recordHeaderSlot(minY: 39.8, leading: 0, appliedTop: 124)
        #expect(layout.headerGap == nil)

        // Once scrollInsetTop updates to 124 and cell 0 lays out at 147.8, gap measures cleanly
        let epochBefore = layout.slotEpoch
        layout.updateScroll(offset: 0, insetTop: 124)
        #expect(layout.staleScrollInsetTop == nil)
        #expect(layout.slotEpoch > epochBefore, "clearing staleScrollInsetTop invalidates any slot recorded while stale")
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - 95.4) < 0.01)
    }

    @Test func duoOpenToLandscapeSmallGrowInvalidatesPreGrowSlot() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32

        layout.apply(BarProbeMetrics(
            windowTop: 0,
            cornerTop: 16,
            barHeight: 0,
            barInSideColumn: true,
            backInBarX: 38,
            backInBarY: 21.7
        ))
        layout.updateScroll(offset: 0, insetTop: 16)

        // Fold directly into compact landscape cover screen (probeTop = 40; delta = 24 <= gap 23.8 + 0.5)
        layout.apply(BarProbeMetrics(
            windowTop: 0,
            cornerTop: 0,
            barHeight: 32,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 16,
            backMeasured: true
        ))
        #expect(layout.staleScrollInsetTop == 16)

        // Pre-grow LibraryList slot (16 + 23.8 = 39.8) arrives before updateScroll(0, 40)
        layout.recordHeaderSlot(minY: 39.8, leading: 0, appliedTop: 40)
        #expect(layout.headerGap == nil)
        let epochBefore = layout.slotEpoch

        // updateScroll clears staleScrollInsetTop AND invalidates the stale 39.8 slot (no false 0 gap)
        layout.updateScroll(offset: 0, insetTop: 40)
        #expect(layout.headerGap == nil)
        #expect(layout.slotEpoch > epochBefore)

        layout.recordHeaderSlot(minY: 63.8, leading: 0, appliedTop: 40)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
    }

    @Test func scrollContainerSwapResetsHeaderGapBetweenScrollViewAndLibraryList() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32
        layout.apply(Self.iphonePortraitBar)
        layout.updateScroll(offset: 0, insetTop: 124)
        layout.recordHeaderSlot(minY: 132.0, leading: 0, appliedTop: 124)
        #expect(abs((layout.headerGap ?? -1) - 8.0) < 0.01)

        // FavoritesView switches from ScrollView (gap 8.0, contentTop 111.2) to LibraryList (gap 23.8)
        layout.resetScrollContainer()
        #expect(layout.headerGap == nil)
        #expect(layout.contentTop == 124)
        #expect(layout.staleScrollInsetTop != nil)
        #expect(abs((layout.staleScrollInsetTop ?? 0) - 111.2) < 0.01)

        // Pre-grow LibraryList cell 0 frame (111.2 + 23.8 = 135.0) arrives while insetTop is still 111.2
        layout.updateScroll(offset: 0, insetTop: 111.2)
        layout.recordHeaderSlot(minY: 135.0, leading: 0, appliedTop: 124)
        #expect(layout.headerGap == nil)
        let epochBeforeGrow = layout.slotEpoch

        // When adjustedContentInset grows to 124, staleScrollInsetTop clears and advances slotEpoch
        // so the pre-grow 135.0 frame is invalidated instead of latching a false 11.0 gap
        layout.updateScroll(offset: 0, insetTop: 124)
        #expect(layout.staleScrollInsetTop == nil)
        #expect(layout.headerGap == nil)
        #expect(layout.slotEpoch > epochBeforeGrow)

        // Post-grow slot at 147.8 measures exact gap 23.8
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - 95.4) < 0.01)
    }

    @Test func holdsHeightInsetGroupedListAndDuoSideColumnAndIpadInsetWorkCleanly() {
        // Inset-grouped List with holdsHeight: true (HomeSectionsPage)
        var home = PageTopLayout(hasBack: true, titleBesideBack: true)
        home.headerHoldsHeight = true
        home.lineInHeader = 27.1
        home.titleSize = 32
        home.apply(Self.iphonePortraitBar)
        home.updateScroll(offset: 0, insetTop: 124)
        home.recordHeaderSlot(minY: 159.0, leading: 0, appliedTop: 124)
        #expect(abs((home.headerGap ?? -1) - 35.0) < 0.01)
        #expect(abs(home.contentTop - (84.0 - 27.1 - 35.0)) < 0.01)
        #expect(home.settled)

        // Open iPhone Duo with vertical side column
        var duo = PageTopLayout(hasBack: true, titleBesideBack: true)
        duo.apply(BarProbeMetrics(
            windowTop: 0,
            cornerTop: 16,
            barHeight: 0,
            barInSideColumn: true,
            backInBarX: 38,
            backInBarY: 21.7
        ))
        #expect(!duo.showsBackRoom)
        #expect(duo.contentTop == 16)
        #expect(duo.settled)

        // iPad centered readable column clear of back button (leading = 120 >= 38 + 22)
        var ipad = PageTopLayout(hasBack: true, titleBesideBack: true)
        ipad.apply(BarProbeMetrics(
            windowTop: 24,
            cornerTop: 0,
            barHeight: 50,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 25
        ))
        ipad.recordHeaderSlot(minY: 82, leading: 120, appliedTop: 82)
        #expect(!ipad.showsBackRoom)
        #expect(ipad.contentTop == 24)
        #expect(ipad.settled)
    }

    @Test func searchPushWaitsUntilHiddenBarUnhidesAndNeverSeedsZeroHeight() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        // A bar-hidden Search root cache must NOT be seeded
        layout.seed(from: BarProbeMetrics(
            windowTop: 62,
            cornerTop: 0,
            barHeight: 0,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 21.7
        ))
        #expect(layout.barHeight == 0)

        // Probe initially sees bar hidden -> does not settle early
        layout.apply(BarProbeMetrics(
            windowTop: 62,
            cornerTop: 0,
            barHeight: 0,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 21.7
        ))
        #expect(!layout.settled)
    }

    @Test func warmSeededSearchPushBarHiddenToVisibleNeverDeadlocksStaleScrollInset() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.seed(from: Self.iphonePortraitBar)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32

        // Frame 1 applies seeded probeTop = 124; scroll view reports adjustedContentInset = 124
        layout.updateScroll(offset: 0, insetTop: 124)
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        let epochBefore = layout.slotEpoch

        // Probe sees Search's still-hidden bar (barHeight = 0) before toolbar unhides
        layout.apply(BarProbeMetrics(
            windowTop: 62,
            cornerTop: 0,
            barHeight: 0,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 21.7
        ))
        #expect(layout.staleScrollInsetTop == 124)
        #expect(layout.slotEpoch > epochBefore, "clearing headerSlotY must advance slotEpoch so onGeometryChange re-emits")

        // Next runloop turn: bar unhides (barHeight = 54 -> probeTop = 124) while scrollInsetTop
        // is ALREADY 124. staleScrollInsetTop clears and advanced slotEpoch forces SwiftUI to
        // re-emit LocalHeaderSlot even though (147.8, 0, 124) matches frame 1's coordinates.
        layout.apply(Self.iphonePortraitBar)
        #expect(layout.staleScrollInsetTop == nil)
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - 95.4) < 0.01)
        #expect(layout.settled)
    }

    @Test func landscapeFavoritesSwapAdvancesSlotEpochAfterShrinkInsetSettles() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32
        let landscape = BarProbeMetrics(
            windowTop: 0,
            cornerTop: 0,
            barHeight: 32,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 16,
            backMeasured: true
        )
        layout.apply(landscape)
        layout.updateScroll(offset: 0, insetTop: 40)
        // Settled on .albums ScrollView (headerGap = 8.0 -> contentTop = 43.2 > probeTop 40)
        layout.recordHeaderSlot(minY: 48.0, leading: 0, appliedTop: 40)
        #expect(abs((layout.headerGap ?? -1) - 8.0) < 0.01)
        #expect(abs(layout.contentTop - 43.2) < 0.01)

        // Swap to .songs LibraryList -> resetScrollContainer marks 43.2 stale
        layout.resetScrollContainer()
        #expect(layout.staleScrollInsetTop != nil)
        #expect(abs((layout.staleScrollInsetTop ?? 0) - 43.2) < 0.01)

        // New LibraryList lays out at post-shrink minY = 63.8 before async updateScroll(0, 40) arrives
        layout.recordHeaderSlot(minY: 63.8, leading: 0, appliedTop: 40)
        #expect(layout.headerGap == nil)
        let epochBeforeInset = layout.slotEpoch

        // Async updateScroll(0, 40) clears staleScrollInsetTop AND advances slotEpoch so SwiftUI
        // re-emits the settled slot cleanly instead of stranding headerSlotY == nil
        layout.updateScroll(offset: 0, insetTop: 40)
        #expect(layout.staleScrollInsetTop == nil)
        #expect(layout.slotEpoch > epochBeforeInset)

        // Post-settle re-emission triggered by slotEpoch measures exact gap 23.8
        layout.recordHeaderSlot(minY: 63.8, leading: 0, appliedTop: 40)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - (16.0 - 27.1 + 62.3 - 23.8)) < 0.01)
        #expect(layout.settled)
    }

    @Test func portraitSeededPageIntoLandscapeBeforeFirstSettleRejectsStaleShrinkSlot() {
        var layout = PageTopLayout(hasBack: true, titleBesideBack: true)
        layout.seed(from: Self.iphonePortraitBar)
        layout.lineHeight = 62.3
        layout.lineInHeader = 27.1
        layout.titleSize = 32

        // Frame 1 applies seeded portrait probeTop = 124 before live probe confirms
        layout.updateScroll(offset: 0, insetTop: 124)
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 124)
        #expect(layout.headerGap == nil)

        // Live probe arrives with compact landscape bar (probeTop = 40) while headerGap is still nil
        let landscape = BarProbeMetrics(
            windowTop: 0,
            cornerTop: 0,
            barHeight: 32,
            barInSideColumn: false,
            backInBarX: 38,
            backInBarY: 16,
            backMeasured: true
        )
        layout.apply(landscape)
        #expect(layout.headerSlotY == nil)
        #expect(layout.staleScrollInsetTop == 124)

        // Stale frame with old Y=147.8 and new appliedTop=40 must be rejected
        layout.recordHeaderSlot(minY: 147.8, leading: 0, appliedTop: 40)
        #expect(layout.headerGap == nil)

        // Once UIScrollView shrinks inset to 40 and moves cell 0 to 63.8, gap measures 23.8
        layout.updateScroll(offset: 0, insetTop: 40)
        #expect(layout.staleScrollInsetTop == nil)
        layout.recordHeaderSlot(minY: 63.8, leading: 0, appliedTop: 40)
        #expect(abs((layout.headerGap ?? -1) - 23.8) < 0.01)
        #expect(abs(layout.contentTop - (16.0 - 27.1 + 62.3 - 23.8)) < 0.01)
        #expect(layout.settled)
    }

    @Test func pageFrameAndHeaderUsePageLocalCoordinateSpaceAndAppliedTopEnvironment() throws {
        let pageFrame = try MemorySourceTests.code("Octo/Shell/PageFrame.swift")
        let pageHeader = try MemorySourceTests.code("Octo/Shell/PageHeader.swift")
        #expect(pageFrame.contains("@ObservationIgnored private var layout: PageTopLayout"))
        #expect(pageFrame.contains(".coordinateSpace(.named(PageBar.space))"))
        #expect(pageFrame.contains(".environment(\\.pageAppliedTop, appliedContentTop)"))
        #expect(pageFrame.contains(".environment(\\.pageSlotEpoch, top.slotEpoch)"))
        #expect(pageFrame.contains("\\.adjustedContentInset"))
        #expect(pageHeader.contains("@Environment(\\.pageAppliedTop)"))
        #expect(pageHeader.contains("@Environment(\\.pageSlotEpoch)"))
        #expect(pageHeader.contains(".named(PageBar.space)"))
        #expect(!pageHeader.contains("top.headerSlotTop = top.contentTop"))
    }
}
