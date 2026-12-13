// Paints the sign-in page's Horizon scene into pixels: the lights with their grain, the planet, its
// rim, and the octopus with its halo. One speck of grain is one pixel of the picture, and the
// picture is made at the screen's own scale, so nothing is ever resampled. Foundation only: the
// tests paint on Linux what the phone shows.

import Dispatch
import Foundation

/// A picture as `0xAARRGGBB` pixels, premultiplied, at `scale` pixels to a point, with its top left
/// corner at `x`, `y` points of the scene.
public struct HorizonPicture: Sendable, Equatable {
    public let width: Int
    public let height: Int
    public let scale: Double
    public let x: Double
    public let y: Double
    public let pixels: [UInt32]
}

/// The fine grain: a square tile of opacities, the same on every app and the web sign-in.
public struct HorizonGrain: Sendable, Equatable {
    public static let side = 512
    /// The second layer reads the tile from here, so its specks never sit on the first's.
    public static let shift = (x: 131, y: 77)

    public let alpha: [UInt8]

    public init() {
        var state: UInt32 = 0x9E37_79B9
        func next() -> Double {
            state &+= 0x6D2B_79F5
            var t = (state ^ (state >> 15)) &* (1 | state)
            t = (t &+ ((t ^ (t >> 7)) &* (61 | t))) ^ t
            return Double(t ^ (t >> 14)) / 4_294_967_296
        }
        alpha = (0..<(Self.side * Self.side)).map { _ in
            let reach = (-2 * log(next() + 1e-9)).squareRoot()
            let level = min(1, max(0, 0.34 + 0.30 * reach * cos(6.28318 * next())))
            return UInt8((level * 15).rounded()) * 17
        }
    }

    /// The tile's opacity under a pixel, from 0 to 1.
    @inline(__always) func at(_ x: Int, _ y: Int) -> Float {
        Float(alpha[(y & (Self.side - 1)) * Self.side + (x & (Self.side - 1))]) * (1 / 255)
    }
}

public enum HorizonPaint {
    /// The whole scene behind the octopus on `page`, from `pictureTop` to `pictureBottom`.
    /// `grain` nil paints the smooth light alone.
    public static func scene(_ geometry: HorizonGeometry, look: HorizonLook, page: RGBA, scale: Double, grain: HorizonGrain?) -> HorizonPicture {
        let width = Int((geometry.width * scale).rounded(.up))
        let top = geometry.pictureTop
        let height = Int(((geometry.pictureBottom - top) * scale).rounded(.up))
        let sky = geometry.lights.map { Glow($0, look) }
        let inner = [Glow(geometry.innerGlow, look)]
        let ground = Tint(page)
        let rim = Rim(geometry, look)
        var pixels = [UInt32](repeating: 0, count: width * height)
        pixels.withUnsafeMutableBufferPointer { buffer in
            let out = Rows(buffer)
            DispatchQueue.concurrentPerform(iterations: height) { row in
                let y = Float(top + (Double(row) + 0.5) / scale)
                let grainY = row + Int((top * scale).rounded())
                for column in 0..<width {
                    let x = Float((Double(column) + 0.5) / scale)
                    let away = rim.distance(x, y)
                    let planet = min(1, max(0, 0.5 - away * Float(scale)))
                    let specks = grain.map { ($0.at(column, grainY), $0.at(column - HorizonGrain.shift.x, grainY - HorizonGrain.shift.y)) }
                    var color = ground
                    if planet < 1 {
                        color = lit(ground, by: sky, x, y, smooth: Float(look.smooth), look, specks)
                    }
                    if planet > 0 {
                        let under = lit(ground, by: inner, x, y, smooth: Float(look.innerSmooth), look, specks)
                        color = color.toward(under, planet)
                    }
                    rim.paint(&color, x, y, away: away, scale: Float(scale))
                    let still = grain == nil ? 0.5 : Float((column &* 73 &+ grainY &* 151) & 255) / 256
                    out.pixels[row * width + column] = color.packed(dither: still)
                }
            }
        }
        return HorizonPicture(width: width, height: height, scale: scale, x: 0, y: top, pixels: pixels)
    }

    /// The light over `ground` at a point: smooth, then through the grain, then the ground laid back
    /// through the shifted grain. Where no light reaches, the ground as it is.
    private static func lit(_ ground: Tint, by glows: [Glow], _ x: Float, _ y: Float, smooth: Float, _ look: HorizonLook,
                            _ specks: (Float, Float)?) -> Tint {
        var light = Tint.Clear()
        for glow in glows { glow.add(to: &light, x, y) }
        guard light.alpha > 0.0005 else { return ground }
        var color = ground.under(light, strength: smooth)
        guard let specks else { return color }
        let grained = light.solid(tint: SIMD3(Float(look.speckTint.red), Float(look.speckTint.green), Float(look.speckTint.blue)))
        let amount = light.alpha * specks.0 * Float(look.speck)
        color = color.toward(look.speckAsLight ? color.screened(grained) : grained, amount)
        return color.toward(ground, specks.1 * Float(look.shade))
    }
}

/// One light ready to be read at any point: its colors premultiplied, as a style sheet mixes them.
private struct Glow: Sendable {
    let x, y, overRx, overRy: Float
    let stops: [(at: Float, color: SIMD4<Float>)]

    init(_ place: HorizonLight.Place, _ look: HorizonLook) {
        x = Float(place.x)
        y = Float(place.y)
        overRx = 1 / Float(place.rx)
        overRy = 1 / Float(place.ry)
        stops = look.stops(place).map { stop in
            let a = Float(stop.color.alpha)
            return (Float(stop.at), SIMD4(Float(stop.color.red) * a, Float(stop.color.green) * a, Float(stop.color.blue) * a, a))
        }
    }

    /// Lays this light under what `light` already holds.
    @inline(__always) func add(to light: inout Tint.Clear, _ px: Float, _ py: Float) {
        let dx = (px - x) * overRx
        let dy = (py - y) * overRy
        let squared = dx * dx + dy * dy
        guard squared < 1 else { return }
        let t = squared.squareRoot()
        var i = 1
        while i < stops.count - 1, t > stops[i].at { i += 1 }
        let a = stops[i - 1]
        let b = stops[i]
        let color = a.color + (b.color - a.color) * ((t - a.at) / (b.at - a.at))
        light.value += color * (1 - light.value.w)
    }
}

/// The planet's edge: how far a point is from it, and the line, the shoulders and the bloom along it.
private struct Rim: Sendable {
    let geometry: HorizonGeometry
    let middleX, middleY, radius: Float
    let line, left, right, bloom, shade: (color: Tint, alpha: Float)
    let bloomSigma: Float
    let reach: (overRx: Float, overRy: Float, full: Float)

    private static let thickness: Float = 1.6
    private static let shadeReach: Float = 3.2
    private static let shoulder = (x: Float(14), y: Float(5), spread: Float(1), sigma: Float(3.5))

    init(_ geometry: HorizonGeometry, _ look: HorizonLook) {
        self.geometry = geometry
        middleX = Float(geometry.width / 2)
        middleY = Float(geometry.horizon + geometry.radius)
        radius = Float(geometry.radius)
        func part(_ color: RGBA) -> (color: Tint, alpha: Float) { (Tint(color), Float(color.alpha)) }
        line = part(look.rim)
        left = part(look.rimLeft)
        right = part(look.rimRight)
        bloom = part(look.bloom)
        bloomSigma = Float(look.bloomSigma)
        shade = part(look.rimShade)
        let reach = geometry.rimReach
        self.reach = (1 / Float(reach.rx), 1 / Float(reach.ry), Float(reach.full))
    }

    /// Points outside the planet, negative inside it.
    @inline(__always) func distance(_ x: Float, _ y: Float) -> Float {
        let dx = x - middleX
        let dy = y - middleY
        return (dx * dx + dy * dy).squareRoot() - radius
    }

    @inline(__always) func paint(_ color: inout Tint, _ x: Float, _ y: Float, away: Float, scale: Float) {
        guard away > -26, away < 4 * bloomSigma else { return }
        let sx = (x - middleX) * reach.overRx
        let sy = (y - Float(geometry.horizon)) * reach.overRy
        let shown = min(1, max(0, (1 - (sx * sx + sy * sy).squareRoot()) / (1 - reach.full)))
        guard shown > 0 else { return }
        let outside = min(1, max(0, 0.5 + away * scale))
        if outside > 0 {
            color = color.toward(bloom.color, bloom.alpha * 2 * Self.beyond(away / bloomSigma) * outside * shown)
            if shade.alpha > 0 {
                color = color.toward(shade.color, shade.alpha * exp(-max(0, away) / Self.shadeReach) * outside * max(0.35, shown))
            }
        }
        let inside = 1 - outside
        guard inside > 0 else { return }
        let across = (x - middleX) / radius
        let up = (middleY - y) / radius
        let rise = Self.shoulder.y * up - Self.shoulder.spread
        let toLeft = away + rise - Self.shoulder.x * across
        let toRight = away + rise + Self.shoulder.x * across
        color = color.toward(right.color, right.alpha * Self.beyond(-toRight / Self.shoulder.sigma) * inside * shown)
        color = color.toward(left.color, left.alpha * Self.beyond(-toLeft / Self.shoulder.sigma) * inside * shown)
        let depth = away + Self.thickness * up
        color = color.toward(line.color, line.alpha * min(1, max(0, 0.5 + depth * max(1, scale * 0.7))) * inside * shown)
    }

    /// The share of a soft edge still showing `sigmas` past it: a half on the edge itself.
    @inline(__always) private static func beyond(_ sigmas: Float) -> Float { 0.5 * erfc(sigmas * 0.707_106_8) }
}

/// The octopus's outline and its gradients, as the app's own art gives them.
public struct HorizonOctopus: Sendable {
    public static let artWidth = 537.0
    public static let artHeight = 494.0

    public struct Part: Sendable {
        public let top: UInt32
        public let bottom: UInt32
        public let from: Double
        public let to: Double
        public let path: String

        public init(top: UInt32, bottom: UInt32, from: Double, to: Double, path: String) {
            self.top = top
            self.bottom = bottom
            self.from = from
            self.to = to
            self.path = path
        }
    }

    public let parts: [Part]

    public init(parts: [Part]) { self.parts = parts }
}

extension HorizonPaint {
    /// The octopus against the light, with its halo around it: a picture with clear corners, placed
    /// by its `x` and `y`.
    public static func octopus(_ art: HorizonOctopus, _ geometry: HorizonGeometry, look: HorizonLook, scale: Double) -> HorizonPicture {
        let room = (look.haloSigma * 3).rounded(.up)
        let x = onPixel(geometry.octopusLeft - room, scale: scale)
        let y = onPixel(geometry.octopusTop - room, scale: scale)
        let width = Int(((geometry.octopusWidth + 2 * room) * scale).rounded(.up))
        let height = Int(((geometry.octopusHeight + 2 * room) * scale).rounded(.up))
        let zoom = geometry.octopusWidth / HorizonOctopus.artWidth * scale
        let atX = (geometry.octopusLeft - x) * scale
        let atY = (geometry.octopusTop - y) * scale
        var color = [SIMD4<Float>](repeating: .zero, count: width * height)
        for part in art.parts {
            let shape = coverage(PathData.steps(part.path), zoom: zoom, x: atX, y: atY, width: width, height: height)
            let top = backlit(RGBA(hex: part.top), look)
            let bottom = backlit(RGBA(hex: part.bottom), look)
            for row in 0..<height {
                let along = ((Double(row) + 0.5 - atY) / zoom - part.from) / (part.to - part.from)
                let paint = mix(top, bottom, min(1, max(0, along)))
                let ink = SIMD4(Float(paint.red), Float(paint.green), Float(paint.blue), 1)
                for column in 0..<width where shape[row * width + column] > 0 {
                    let i = row * width + column
                    color[i] = color[i] * (1 - shape[i]) + ink * shape[i]
                }
            }
        }
        let soft = blurred(color.map(\.w), width: width, height: height, sigma: look.haloSigma * scale)
        let halo = SIMD4(Float(look.halo.red), Float(look.halo.green), Float(look.halo.blue), 1) * Float(look.halo.alpha)
        let pixels = (0..<(width * height)).map { i -> UInt32 in
            let c = color[i] + halo * soft[i] * (1 - color[i].w)
            func byte(_ v: Float) -> UInt32 { UInt32(min(255, max(0, v * 255 + 0.5))) }
            return byte(c.w) << 24 | byte(c.x) << 16 | byte(c.y) << 8 | byte(c.z)
        }
        return HorizonPicture(width: width, height: height, scale: scale, x: x, y: y, pixels: pixels)
    }

    /// One of the octopus's colors with the light behind it: darker, and a little more saturated.
    static func backlit(_ color: RGBA, _ look: HorizonLook) -> RGBA {
        let r = color.red * look.octopusBrightness
        let g = color.green * look.octopusBrightness
        let b = color.blue * look.octopusBrightness
        let gray = 0.213 * r + 0.715 * g + 0.072 * b
        func push(_ v: Double) -> Double { min(1, max(0, gray + (v - gray) * look.octopusSaturation)) }
        return RGBA(red: push(r), green: push(g), blue: push(b))
    }

    /// How much of each pixel an outline covers, from 0 to 1, by its winding: five lines to a pixel
    /// down, exact across.
    private static func coverage(_ steps: [PathStep], zoom: Double, x: Double, y: Double, width: Int, height: Int) -> [Float] {
        struct Edge { let x0, y0, x1, y1: Double, turn: Int }
        var edges: [Edge] = []
        var at = (x: 0.0, y: 0.0)
        var start = at
        func line(to x1: Double, _ y1: Double) {
            let a = (x: x + at.x * zoom, y: y + at.y * zoom)
            let b = (x: x + x1 * zoom, y: y + y1 * zoom)
            if a.y < b.y { edges.append(Edge(x0: a.x, y0: a.y, x1: b.x, y1: b.y, turn: 1)) }
            if a.y > b.y { edges.append(Edge(x0: b.x, y0: b.y, x1: a.x, y1: a.y, turn: -1)) }
            at = (x1, y1)
        }
        for step in steps {
            switch step {
            case .move(let px, let py):
                line(to: start.x, start.y)
                at = (px, py)
                start = at
            case .line(let px, let py):
                line(to: px, py)
            case .cubic(let ax, let ay, let bx, let by, let px, let py):
                let from = at
                for i in 1...12 {
                    let t = Double(i) / 12, u = 1 - t
                    line(to: u * u * u * from.x + 3 * u * u * t * ax + 3 * u * t * t * bx + t * t * t * px,
                         u * u * u * from.y + 3 * u * u * t * ay + 3 * u * t * t * by + t * t * t * py)
                }
            case .close:
                line(to: start.x, start.y)
            }
        }
        line(to: start.x, start.y)

        let lines = 5
        let share = Float(1) / Float(lines)
        var out = [Float](repeating: 0, count: width * height)
        var crossings: [(x: Double, turn: Int)] = []
        for row in 0..<height {
            let near = edges.filter { $0.y0 < Double(row + 1) && $0.y1 > Double(row) }
            if near.isEmpty { continue }
            for sub in 0..<lines {
                let sy = Double(row) + (Double(sub) + 0.5) / Double(lines)
                crossings.removeAll(keepingCapacity: true)
                for edge in near where edge.y0 <= sy && sy < edge.y1 {
                    crossings.append((edge.x0 + (edge.x1 - edge.x0) * (sy - edge.y0) / (edge.y1 - edge.y0), edge.turn))
                }
                crossings.sort { $0.x < $1.x }
                var winding = 0
                for (i, crossing) in crossings.enumerated() {
                    winding += crossing.turn
                    guard winding != 0, i + 1 < crossings.count else { continue }
                    let a = max(0, crossing.x), b = min(Double(width), crossings[i + 1].x)
                    guard b > a else { continue }
                    for column in Int(a)...min(width - 1, Int(b)) {
                        let part = min(b, Double(column + 1)) - max(a, Double(column))
                        if part > 0 { out[row * width + column] = min(1, out[row * width + column] + Float(part) * share) }
                    }
                }
            }
        }
        return out
    }

    /// A Gaussian blur of `sigma` pixels, as three runs of a box each way.
    private static func blurred(_ source: [Float], width: Int, height: Int, sigma: Double) -> [Float] {
        let radius = max(1, Int(((4 * sigma * sigma + 1).squareRoot() / 2 - 0.5).rounded()))
        var a = source
        var b = source
        func run(_ from: [Float], _ to: inout [Float], lines: Int, length: Int, stride: Int, lineStride: Int) {
            let over = 1 / Float(2 * radius + 1)
            for line in 0..<lines {
                let base = line * lineStride
                var sum: Float = 0
                for i in 0..<min(radius, length) { sum += from[base + i * stride] }
                for i in 0..<length {
                    if i + radius < length { sum += from[base + (i + radius) * stride] }
                    to[base + i * stride] = sum * over
                    if i - radius >= 0 { sum -= from[base + (i - radius) * stride] }
                }
            }
        }
        for _ in 0..<3 {
            run(a, &b, lines: height, length: width, stride: 1, lineStride: width)
            run(b, &a, lines: width, length: height, stride: width, lineStride: 1)
        }
        return a
    }
}

/// An opaque color while it is being mixed.
private struct Tint: Sendable {
    var value: SIMD3<Float>

    init(_ value: SIMD3<Float>) { self.value = value }
    init(_ color: RGBA) { value = SIMD3(Float(color.red), Float(color.green), Float(color.blue)) }

    /// Light with an opacity, premultiplied.
    struct Clear {
        var value = SIMD4<Float>.zero
        var alpha: Float { value.w }

        /// The light's own color at full opacity, each channel times `tint`'s.
        @inline(__always) func solid(tint: SIMD3<Float>) -> Tint {
            let color = SIMD3(value.x, value.y, value.z) / value.w * tint
            return Tint(SIMD3(min(1, color.x), min(1, color.y), min(1, color.z)))
        }
    }

    @inline(__always) func toward(_ other: Tint, _ amount: Float) -> Tint { Tint(value + (other.value - value) * amount) }

    @inline(__always) func under(_ light: Clear, strength: Float) -> Tint {
        Tint(value * (1 - light.value.w * strength) + SIMD3(light.value.x, light.value.y, light.value.z) * strength)
    }

    @inline(__always) func screened(_ other: Tint) -> Tint { Tint(value + other.value - value * other.value) }

    /// The color as a pixel. `dither`, from 0 to 1, decides which way a value between two steps goes,
    /// so a slow fade has no bands; a value on a step stays on it.
    @inline(__always) func packed(dither: Float) -> UInt32 {
        func byte(_ v: Float) -> UInt32 { UInt32(min(255, max(0, v * 255 + min(0.996, max(0.004, dither))))) }
        return 0xFF00_0000 | byte(value.x) << 16 | byte(value.y) << 8 | byte(value.z)
    }
}

/// The picture's pixels while its rows are painted side by side, each row by one thread alone.
private struct Rows: @unchecked Sendable {
    let pixels: UnsafeMutablePointer<UInt32>

    init(_ buffer: UnsafeMutableBufferPointer<UInt32>) { pixels = buffer.baseAddress! }
}
