import Foundation
import Testing
@testable import OctoKit

/// Where the launch shell puts its words and its pinned button.
@Suite struct LaunchPlaceTests {
    /// Fails without the change: the words start right under the picture, which the launch screen
    /// centers on the whole screen. The launch picture is 168 by 154 points.
    @Test func theWordsStartWhereTheCenteredPictureEnds() {
        #expect(launchPictureEnd(screen: 874, picture: 154) == 514)
        #expect(launchPictureEnd(screen: 844, picture: 154) == 499)
        for screen in [667.0, 844, 874, 956] {
            let end = launchPictureEnd(screen: screen, picture: 154)
            #expect(end - 154 == screen - end, "\(screen)")
        }
    }

    /// Fails without the change: the pinned button sat on the home indicator (10 pt from the edge).
    /// It keeps the bottom inset and 12 points more; a phone with no inset still gets 12.
    @Test func thePinnedButtonStaysAboveTheHomeIndicator() {
        #expect(launchButtonBottom(safeBottom: 34) == 46)
        #expect(launchButtonBottom(safeBottom: 0) == 12)
        for inset in [0.0, 21, 34] { #expect(launchButtonBottom(safeBottom: inset) > inset) }
    }
}
