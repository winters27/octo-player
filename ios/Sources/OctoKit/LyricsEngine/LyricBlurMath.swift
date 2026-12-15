import Foundation

/// Pure-math helpers for flowing lyrics blur bucketing and 3-pass box-blur approximation of a
/// Gaussian kernel (used by CPU `vImageBoxConvolve_ARGB8888` blur in `FlowingLayers`).
public enum LyricBlurMath {
    /// Quantizes the engine's continuous blur (in points) into integer blur buckets (`0` = sharp).
    public static func bucket(for blur: Double) -> Int {
        let radius = blur <= 0 ? 0 : blur * 0.57735 + 0.5
        return Int(radius.rounded())
    }

    /// Three odd box-filter widths (`>= 1`) whose cascading convolution matches a Gaussian filter
    /// of standard deviation `sigma` pixels (W3C SVG Gaussian-to-box formula).
    public static func boxKernelWidths(sigma: Double) -> [Int] {
        guard sigma > 0, sigma.isFinite else { return [1, 1, 1] }
        let n = 3.0
        let wIdeal = sqrt((12.0 * sigma * sigma / n) + 1.0)
        var wl = Int(floor(wIdeal))
        if wl % 2 == 0 { wl -= 1 }
        wl = max(1, wl)
        let wu = wl + 2
        let mIdeal = (12.0 * sigma * sigma - n * Double(wl * wl) - 4.0 * n * Double(wl) - 3.0 * n)
            / Double(-4 * wl - 4)
        let m = max(0, min(3, Int(mIdeal.rounded())))
        return (0..<3).map { $0 < m ? wl : wu }
    }
}
