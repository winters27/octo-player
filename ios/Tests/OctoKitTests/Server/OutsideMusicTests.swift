import Foundation
import Testing
@testable import OctoKit

/// The server's Outside music mode, read from the extensions it lists.
@Suite struct OutsideMusicTests {
    @Test func theReportNamesTheMode() {
        #expect(outsideMusicOf([]) == .unreported)
        #expect(outsideMusicOf(["octoAcquisitions:2", "octoFamily:1"]) == .unreported)
        #expect(outsideMusicOf(["octoOutsideMusicX:2"]) == .unreported)
        #expect(outsideMusicOf(["octoOutsideMusic:1"]) == .off)
        #expect(outsideMusicOf(["octoAcquisitions:2", "octoOutsideMusic:2"]) == .streamOnly)
        #expect(outsideMusicOf(["octoOutsideMusic:3"]) == .streamAndSave)
    }

    @Test func anythingElseReadsAsStreamAndSave() {
        #expect(outsideMusicOf(["octoOutsideMusic:9"]) == .streamAndSave)
        #expect(outsideMusicOf(["octoOutsideMusic:"]) == .streamAndSave)
        #expect(outsideMusicOf(["octoOutsideMusic:1", "octoOutsideMusic:2"]) == .streamAndSave)
        #expect(outsideMusicOf(["octoOutsideMusic:2", "octoOutsideMusic:2"]) == .streamOnly)
    }

    @Test func whatEachModeShowsAndSaves() {
        #expect(!OutsideMusic.off.showsOutside && !OutsideMusic.off.savesOutside)
        #expect(OutsideMusic.streamOnly.showsOutside && !OutsideMusic.streamOnly.savesOutside)
        #expect(OutsideMusic.streamAndSave.showsOutside && OutsideMusic.streamAndSave.savesOutside)
        #expect(OutsideMusic.unreported.showsOutside && OutsideMusic.unreported.savesOutside)
    }
}
