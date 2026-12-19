import Foundation
import OctoKit
import Testing

@Suite struct LyricBlurMathTest {
    @Test func blurBucketQuantizesCalmlyAndKeepsActiveLinesSharp() {
        #expect(LyricBlurMath.bucket(for: -1.0) == 0)
        #expect(LyricBlurMath.bucket(for: 0.0) == 0)
        #expect(LyricBlurMath.bucket(for: 1.0) == 1)
        #expect(LyricBlurMath.bucket(for: 2.0) == 2)
        #expect(LyricBlurMath.bucket(for: 3.0) == 2)
        #expect(LyricBlurMath.bucket(for: 5.0) == 3)
    }

    @Test func boxKernelWidthsAlwaysStayOddPositiveAndApproximateSigma() {
        #expect(LyricBlurMath.boxKernelWidths(sigma: 0) == [1, 1, 1])
        #expect(LyricBlurMath.boxKernelWidths(sigma: -3) == [1, 1, 1])
        for sigma in [0.5, 1.5, 3.0, 6.0, 9.0, 12.0] {
            let widths = LyricBlurMath.boxKernelWidths(sigma: sigma)
            #expect(widths.count == 3)
            for width in widths {
                #expect(width >= 1)
                #expect(width % 2 == 1)
            }
            let effectiveVariance = widths.reduce(0.0) { $0 + Double($1 * $1 - 1) / 12.0 }
            let targetVariance = sigma * sigma
            if sigma >= 1.5 {
                #expect(abs(effectiveVariance - targetVariance) <= max(2.0, targetVariance * 0.25))
            }
        }
    }

    @Test func flowingLayersUsesDeterministicCpuBlurAndAppliesFinishedCopiesWhenPaused() throws {
        let code = try MemorySourceTests.code("Octo/Lyrics/FlowingLayers.swift")
        #expect(!code.contains("import CoreImage"))
        #expect(!code.contains("CIContext"))
        #expect(!code.contains("CIImage"))
        #expect(code.contains("import Accelerate"))
        #expect(code.contains("vImageBoxConvolve_ARGB8888"))
        #expect(code.contains("kvImageBackgroundColorFill"))
        #expect(code.contains("format.preferredRange = .standard"))
        #expect(code.contains("if self.wantedBlur == blur && self.shownBlur != blur"))
        #expect(code.contains("override func layoutSubviews()"))
    }

    @Test func nowPlayingAndLyricsPanePreventToggleStaleCloseAndSpinnerFlash() throws {
        let nowPlaying = try MemorySourceTests.code("Octo/Player/NowPlayingView.swift")
        #expect(nowPlaying.contains("@State private var lyricsTransitionId = 0"))
        #expect(nowPlaying.contains("if self.lyricsTransitionId == transitionId, !lyrics.open { lyricsLayer = false }"))
        #expect(nowPlaying.contains(".allowsHitTesting(lyrics.open)"))
        #expect(nowPlaying.contains(".onChange(of: sideways)"))

        let pane = try MemorySourceTests.code("Octo/Lyrics/LyricsPane.swift")
        #expect(pane.contains("@State private var hold = LyricsHold.empty"))
        #expect(pane.contains("let displayed = hold.shown(state, songId: songId)"))
    }
}
