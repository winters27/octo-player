import Foundation
import OctoKit
import Testing

/// Verifies responsive grid, fold classification, player split geometry and readable column rules
/// across iPhone, iPhone Duo poses (cover, open wide flat/bent, open tall, left/right side column)
/// and iPad / Split View windows.
@Suite struct AdaptiveLayoutTests {
    @Test func duoFoldClassifiesFlatAndBentVerticalAndHorizontalDivisions() {
        let wide = LayoutSize(width: 951, height: 669)
        let flatVertical = DuoFold.from(
            regions: [LayoutRect(x: 475.5, y: 0, width: 0, height: 669)],
            container: wide
        )
        #expect(flatVertical == .vertical(minX: 475.5, maxX: 475.5))

        let bentVertical = DuoFold.from(
            regions: [LayoutRect(x: 455.5, y: 0, width: 40, height: 669)],
            container: wide
        )
        #expect(bentVertical == .vertical(minX: 455.5, maxX: 495.5))

        let tall = LayoutSize(width: 669, height: 951)
        let bentHorizontal = DuoFold.from(
            regions: [LayoutRect(x: 0, y: 455.5, width: 669, height: 40)],
            container: tall
        )
        #expect(bentHorizontal == .horizontal(minY: 455.5, maxY: 495.5))
    }

    @Test func duoFoldIgnoresOutOfBoundsEdgeAndNonFiniteRegions() {
        let wide = LayoutSize(width: 951, height: 669)
        #expect(DuoFold.from(regions: [], container: wide) == .none)
        #expect(DuoFold.from(regions: [LayoutRect(x: -50, y: 0, width: 10, height: 669)], container: wide) == .none)
        #expect(DuoFold.from(regions: [LayoutRect(x: 12, y: 0, width: 4, height: 669)], container: wide) == .none)
        #expect(DuoFold.from(regions: [LayoutRect(x: 940, y: 0, width: 4, height: 669)], container: wide) == .none)
        #expect(DuoFold.from(regions: [LayoutRect(x: .nan, y: 0, width: 40, height: 669)], container: wide) == .none)
        #expect(DuoFold.from(regions: [LayoutRect(x: 455.5, y: 0, width: 40, height: 669)], container: LayoutSize(width: 0, height: 0)) == .none)
    }

    @Test func adaptiveGridScalesCleanlyAcrossPhoneDuoAndIpad() {
        let phone = AdaptiveGrid.layout(containerWidth: 393, fold: .none)
        #expect(phone.columns == 2)
        #expect(phone.cellWidth > 160)

        let cover = AdaptiveGrid.layout(containerWidth: 466, fold: .none)
        #expect(cover.columns == 2)

        // Open wide Duo usable width (951 - 84 side column = 867) would naturally fit 5 columns;
        // vertical fold snaps to an even count (4 or 6) so cards align around a vertical crease.
        let duoWide = AdaptiveGrid.layout(
            containerWidth: 867,
            fold: .vertical(minX: 455.5, maxX: 495.5)
        )
        #expect(duoWide.columns % 2 == 0)
        #expect(duoWide.columns >= 4 && duoWide.columns <= 6)

        let ipadSplitNarrow = AdaptiveGrid.layout(containerWidth: 375, fold: .none)
        #expect(ipadSplitNarrow.columns == 2)

        let ipadLandscape = AdaptiveGrid.layout(containerWidth: 1024, fold: .none)
        #expect(ipadLandscape.columns == 6)

        let ipadLarge = AdaptiveGrid.layout(containerWidth: 1366, fold: .none)
        #expect(ipadLarge.columns == 6)
    }

    @Test func playerSplitRespectsLeftAndRightSideColumnsOnOpenWideDuo() {
        let wide = LayoutSize(width: 951, height: 669)
        let bentFold = DuoFold.vertical(minX: 455.5, maxX: 495.5)

        // Side column on trailing edge (right).
        let rightColumn = PlayerSplitLayout.resolve(
            size: wide,
            insets: LayoutInsets(top: 0, leading: 0, bottom: 0, trailing: 84),
            fold: bentFold
        )
        #expect(rightColumn.isSideBySide)
        #expect(rightColumn.horizontalGap >= 64)
        let rightLead = try! #require(rightColumn.leadingPaneWidth)
        let rightTrail = try! #require(rightColumn.trailingPaneWidth)
        #expect(rightLead + rightTrail + rightColumn.horizontalGap <= (951 - 84 - 48) + 0.5)

        // Side column on leading edge (left, rotated right / Split View Left):
        // fold shifts by insets.leading = 84 so leading pane shrinks cleanly and never crosses the crease.
        let leftColumn = PlayerSplitLayout.resolve(
            size: wide,
            insets: LayoutInsets(top: 0, leading: 84, bottom: 0, trailing: 0),
            fold: bentFold
        )
        #expect(leftColumn.isSideBySide)
        let leftLead = try! #require(leftColumn.leadingPaneWidth)
        let leftTrail = try! #require(leftColumn.trailingPaneWidth)
        #expect(leftLead < rightLead)
        #expect(leftTrail > rightTrail)
        #expect(leftLead + leftTrail + leftColumn.horizontalGap <= (951 - 84 - 48) + 0.5)
        // Leading pane must end before the bent crease in usable-area coordinates (455.5 - 84 = 371.5).
        #expect(24 + leftLead <= 371.5)
    }

    @Test func playerSplitStacksCleanlyAboveHorizontalFoldOnTallDuo() {
        let tall = LayoutSize(width: 669, height: 951)
        let split = PlayerSplitLayout.resolve(
            size: tall,
            insets: LayoutInsets(top: 54, leading: 0, bottom: 34, trailing: 0),
            fold: .horizontal(minY: 455.5, maxY: 495.5)
        )
        #expect(!split.isSideBySide)
        #expect(split.verticalFoldGap >= 56)
        let artHeight = try! #require(split.stackedArtMaxHeight)
        // Artwork + top chrome must stay above the crease in usable coordinates (455.5 - 54 = 401.5).
        #expect(artHeight + 44 <= 401.5)
    }

    @Test func playerSplitAdaptsBetweenCoverIpadFullAndIpadSplitView() {
        let coverPortrait = PlayerSplitLayout.resolve(
            size: LayoutSize(width: 466, height: 678),
            insets: LayoutInsets(top: 54, leading: 0, bottom: 34, trailing: 84),
            fold: .none
        )
        #expect(!coverPortrait.isSideBySide)

        let coverLandscape = PlayerSplitLayout.resolve(
            size: LayoutSize(width: 678, height: 466),
            insets: LayoutInsets(top: 0, leading: 0, bottom: 20, trailing: 84),
            fold: .none
        )
        #expect(coverLandscape.isSideBySide)
        #expect(coverLandscape.roomy)

        let ipadSplitNarrow = PlayerSplitLayout.resolve(
            size: LayoutSize(width: 375, height: 1024),
            insets: LayoutInsets(top: 24, leading: 0, bottom: 20, trailing: 0),
            fold: .none
        )
        #expect(!ipadSplitNarrow.isSideBySide)

        let ipadFull = PlayerSplitLayout.resolve(
            size: LayoutSize(width: 1024, height: 768),
            insets: LayoutInsets(top: 24, leading: 0, bottom: 20, trailing: 0),
            fold: .none
        )
        #expect(ipadFull.isSideBySide)
        #expect(ipadFull.artMaxSide >= 400)
    }

    @Test func readableWidthCapsFlatWideScreensAndStaysFullWidthOnCompactAndFolded() {
        #expect(ReadableWidth.maxWidth(for: 393, fold: .none) == nil)
        #expect(ReadableWidth.maxWidth(for: 760, fold: .none) == nil)
        #expect(ReadableWidth.maxWidth(for: 1024, fold: .none) == 720)
        #expect(ReadableWidth.maxWidth(for: 951, fold: .vertical(minX: 455.5, maxX: 495.5)) == nil)
        #expect(ReadableWidth.maxWidth(for: 800, fold: .horizontal(minY: 455.5, maxY: 495.5)) == 720)
    }
}
