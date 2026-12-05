import Testing
@testable import OctoKit

@Suite struct WashSourceTests {
    @Test func whileALoopPlaysTheWashIsItsPoster() {
        #expect(washSource(coverId: "al-1", loopPoster: "https://x/p.jpg") == .poster("https://x/p.jpg", cover: "al-1"))
    }

    @Test func withNoPosterTheWashIsTheCover() {
        #expect(washSource(coverId: "al-1", loopPoster: nil) == .cover("al-1"))
        #expect(washSource(coverId: "al-1", loopPoster: " ") == .cover("al-1"))
    }

    /// A poster that cannot be had falls back to the song's cover, never to the colors-only blend.
    @Test func aPosterFallsBackToItsCover() {
        #expect(washSource(coverId: "al-1", loopPoster: "https://x/p.jpg").fallback == "al-1")
        #expect(washSource(coverId: "al-1", loopPoster: nil).fallback == "al-1")
    }
}
