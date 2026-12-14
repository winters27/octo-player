// The sign-in page's Horizon scene as numbers: where the planet, the octopus and the words sit,
// the lights, the grain, the rim and every color on the page that is the scene's own. The pictures
// are painted from these in HorizonPaint.swift; the app only places them.

import Foundation

/// Where the scene and the page under it sit, in points from the screen's top left.
public struct HorizonGeometry: Sendable, Equatable, Hashable {
    public enum Shape: Sendable, Hashable { case compact, wide, short }

    public let width: Double
    public let height: Double
    public let shape: Shape
    /// The top of the planet's edge.
    public let horizon: Double
    public let radius: Double
    public let octopusWidth: Double
    public let titleTop: Double

    /// How far over the rim the octopus's feet stand, and how far under it the title starts.
    public static let footGap = 24.0
    public static let titleGap = 36.0
    public static let sideMargin = 24.0
    public static let formWidth = 420.0
    public static let wideFrom = 700.0
    /// The octopus keeps at most this share of the sky over the rim.
    public static let octopusOfSky = 0.62

    public init(width: Double, height: Double) {
        self.width = width
        self.height = height
        if width > height, height < 500 {
            shape = .short
            horizon = Self.least(height, most: 196)
            radius = 1200
            octopusWidth = horizon * Self.octopusOfSky
            titleTop = horizon + 30
        } else if width < Self.wideFrom {
            shape = .compact
            horizon = Self.least(height, most: 236)
            radius = 750
            octopusWidth = min(138, horizon * Self.octopusOfSky)
            titleTop = horizon + Self.titleGap
        } else {
            shape = .wide
            horizon = max(196, (height * 0.39).rounded())
            radius = 1200
            octopusWidth = 164
            titleTop = horizon + 42
        }
    }

    /// The rim comes down with the screen's height, so a short one still shows the button.
    private static func least(_ height: Double, most: Double) -> Double { min(most, max(112, (height * 0.35 - 44).rounded())) }

    public var octopusHeight: Double { octopusWidth * HorizonOctopus.artHeight / HorizonOctopus.artWidth }
    public var octopusLeft: Double { (width - octopusWidth) / 2 }
    public var octopusTop: Double { horizon - Self.footGap - octopusHeight }

    /// How far under the horizon the planet's edge is, `x` points from the left.
    public func drop(at x: Double) -> Double {
        let dx = min(abs(x - width / 2), radius)
        return radius - (radius * radius - dx * dx).squareRoot()
    }

    /// The scene's lights in this geometry, the top one first.
    public var lights: [HorizonLight.Place] {
        let mid = width / 2
        switch shape {
        case .compact:
            return [
                .init(.violet, x: mid, y: horizon, rx: 330, ry: 250, knee: 0.34, far: 0.64),
                .init(.blue, x: 0, y: horizon + 20, rx: 260, ry: 300),
                .init(.rose, x: width, y: horizon + 20, rx: 260, ry: 300),
            ]
        case .wide, .short:
            let unit = horizon / 39
            return [
                .init(.violet, x: mid, y: horizon, rx: 0.46 * width, ry: 40 * unit, knee: 0.30, far: 0.60),
                .init(.blue, x: 0.22 * width, y: horizon + 4 * unit, rx: 0.38 * width, ry: 44 * unit, knee: 0.55),
                .init(.rose, x: 0.78 * width, y: horizon + 4 * unit, rx: 0.38 * width, ry: 44 * unit, knee: 0.55),
            ]
        }
    }

    /// The violet glow inside the planet's top.
    public var innerGlow: HorizonLight.Place { .init(.inner, x: width / 2, y: horizon, rx: 640, ry: 150) }

    /// How far the rim shows to either side, and where it starts to fade, as a share of that.
    var rimReach: (rx: Double, ry: Double, full: Double) {
        shape == .compact ? (340, 200, 0.30) : (0.52 * width, 40 * horizon / 39, 0.10)
    }

    /// How strongly the rim shows at a point, from 1 at its top to 0 at its ends.
    public func rimStrength(x: Double, y: Double) -> Double {
        let reach = rimReach
        let dx = (x - width / 2) / reach.rx
        let dy = (y - horizon) / reach.ry
        let t = (dx * dx + dy * dy).squareRoot()
        return min(1, max(0, (1 - t) / (1 - reach.full)))
    }

    /// The picture's top, at or above the screen's, where no light is left: pulling the page down
    /// shows the rest of the light and then the page's own color.
    public var pictureTop: Double { min(0, lights.map { $0.y - $0.ry }.min() ?? 0).rounded(.down) - 1 }

    /// The picture's foot, under the inner glow and the last of the sky beside the planet.
    public var pictureBottom: Double { (horizon + max(innerGlow.ry, drop(at: 0)) + 2).rounded(.up) }
}

/// One light: its colors are the look's, its place the geometry's.
public enum HorizonLight: Sendable, Hashable {
    case violet, blue, rose, inner

    /// An ellipse of light; `knee` and `far` are where its second and third colors sit, when it
    /// has them, as a share of the way out.
    public struct Place: Sendable, Equatable, Hashable {
        public let light: HorizonLight
        public let x: Double
        public let y: Double
        public let rx: Double
        public let ry: Double
        public let knee: Double?
        public let far: Double?

        init(_ light: HorizonLight, x: Double, y: Double, rx: Double, ry: Double, knee: Double? = nil, far: Double? = nil) {
            self.light = light
            self.x = x
            self.y = y
            self.rx = rx
            self.ry = ry
            self.knee = knee
            self.far = far
        }
    }
}

/// The scene's and the form's own colors, one set for dark themes and one for light ones. The page
/// under them is always the theme's.
public struct HorizonLook: Sendable, Equatable {
    /// Each light's colors from its middle outward; past the last it is clear.
    public let violet: [RGBA]
    public let blue: [RGBA]
    public let rose: [RGBA]
    public let inner: [RGBA]
    /// The smooth light's strength in the sky and inside the planet.
    public let smooth: Double
    public let innerSmooth: Double
    /// The specks: how much of the light's red, green and blue they carry, how strong they are, and
    /// whether they are laid on as light (a dark page) or as ink (a light one).
    public let speckTint: RGBA
    public let speck: Double
    public let speckAsLight: Bool
    /// The page's own color laid back through the shifted grain.
    public let shade: Double
    /// The rim: its line, its two shoulders, and what surrounds it outside the planet.
    public let rim: RGBA
    public let rimLeft: RGBA
    public let rimRight: RGBA
    public let bloom: RGBA
    public let bloomSigma: Double
    /// A thin line just over the rim that sets it off from a light sky; clear on a dark one.
    public let rimShade: RGBA
    /// The octopus against the light: how dark and how saturated its own colors are, and its halo.
    public let octopusBrightness: Double
    public let octopusSaturation: Double
    public let halo: RGBA
    public let haloSigma: Double
    /// The main button.
    public let buttonTop: RGBA
    public let buttonBottom: RGBA
    public let buttonInk: RGBA
    public let buttonShadow: RGBA
    /// Laid into the fields panel's glass, over the row that has focus, and between two rows.
    public let panelFilm: RGBA
    public let focusedRow: RGBA
    public let divider: RGBA
    /// The streak along the rim while the form is busy.
    public let streak: RGBA
    public let streakGlow: RGBA

    public static func of(light: Bool) -> HorizonLook { light ? dawn : night }

    public static let night = HorizonLook(
        violet: [RGBA(168, 140, 255, alpha: 0.98), RGBA(104, 70, 232, alpha: 0.72), RGBA(52, 40, 150, alpha: 0.40)],
        blue: [RGBA(54, 150, 196, alpha: 0.62), RGBA(24, 78, 110, alpha: 0.28)],
        rose: [RGBA(226, 110, 170, alpha: 0.55), RGBA(120, 46, 96, alpha: 0.26)],
        inner: [RGBA(120, 88, 240, alpha: 0.42)],
        smooth: 0.72, innerSmooth: 0.5, speckTint: RGBA(red: 1.32, green: 1.32, blue: 1.32), speck: 0.86, speckAsLight: true, shade: 0.26,
        rim: .white, rimLeft: RGBA(hex: 0x7FE7FF, alpha: 0.75), rimRight: RGBA(hex: 0xFF7AD9, alpha: 0.75),
        bloom: RGBA(190, 170, 255, alpha: 0.28), bloomSigma: 9, rimShade: .clear,
        octopusBrightness: 0.34, octopusSaturation: 1.15, halo: RGBA(200, 185, 255, alpha: 0.55), haloSigma: 15,
        buttonTop: .white, buttonBottom: RGBA(hex: 0xE9E7F0), buttonInk: RGBA(hex: 0x131019),
        buttonShadow: RGBA(118, 84, 250, alpha: 0.68),
        panelFilm: RGBA.white.opacity(0.03), focusedRow: RGBA.white.opacity(0.05), divider: RGBA.white.opacity(0.10),
        streak: .white, streakGlow: RGBA(206, 190, 255, alpha: 0.9))

    public static let dawn = HorizonLook(
        violet: [RGBA(138, 104, 250, alpha: 0.92), RGBA(156, 130, 250, alpha: 0.66), RGBA(186, 170, 250, alpha: 0.34)],
        blue: [RGBA(88, 178, 232, alpha: 0.66), RGBA(146, 206, 238, alpha: 0.34)],
        rose: [RGBA(244, 120, 178, alpha: 0.60), RGBA(248, 168, 202, alpha: 0.32)],
        inner: [RGBA(138, 104, 250, alpha: 0.26)],
        smooth: 0.80, innerSmooth: 0.6, speckTint: RGBA(red: 0.52, green: 0.46, blue: 0.80), speck: 0.34, speckAsLight: false, shade: 0.30,
        rim: .white, rimLeft: RGBA(hex: 0x58C8EC, alpha: 0.60), rimRight: RGBA(hex: 0xF27CC4, alpha: 0.60),
        bloom: RGBA.white.opacity(0.28), bloomSigma: 9, rimShade: RGBA(92, 62, 190, alpha: 0.42),
        octopusBrightness: 0.60, octopusSaturation: 1.10, halo: RGBA(255, 250, 255, alpha: 0.62), haloSigma: 15,
        buttonTop: RGBA(hex: 0x241C36), buttonBottom: RGBA(hex: 0x1A1426), buttonInk: .white,
        buttonShadow: RGBA(26, 20, 38, alpha: 0.30),
        panelFilm: RGBA.white.opacity(0.62), focusedRow: RGBA.white.opacity(0.70), divider: RGBA(26, 20, 38, alpha: 0.12),
        streak: .white, streakGlow: RGBA(112, 78, 232, alpha: 0.85))

    /// A light's colors with where each sits, from 0 at its middle to 1 at its edge.
    func stops(_ place: HorizonLight.Place) -> [(at: Double, color: RGBA)] {
        let colors: [RGBA] = switch place.light {
        case .violet: violet
        case .blue: blue
        case .rose: rose
        case .inner: inner
        }
        var stops: [(at: Double, color: RGBA)] = [(0, colors[0])]
        if let knee = place.knee, colors.count > 1 { stops.append((knee, colors[1])) }
        if let far = place.far, colors.count > 2 { stops.append((far, colors[2])) }
        stops.append((1, .clear))
        return stops
    }
}

/// The joined fields, the words and the button, in points.
public enum HorizonForm {
    public static let panelRadius = 20.0
    public static let rowHeight = 64.0
    public static let rowPadding = 18.0
    public static let iconSize = 20.0
    /// A row's icon grows with the text size only this far, so large words keep their room.
    public static let iconLimit = 32.0
    public static let iconGap = 14.0
    public static let touch = 44.0
    public static let buttonHeight = 54.0
    public static let titleSize = 34.0
    /// The title's tracking as a share of its size.
    public static let titleTracking = -0.032
    /// The notes under the panel and the button: their glyphs center under the rows' icons, and
    /// their words start under the rows' words.
    public static let noteMargin = 20.0
    public static let noteGap = 16.0
    /// Where a row's words and the hairline over the next one start, beside an icon of `icon` points.
    public static func wordsLeft(icon: Double) -> Double { rowPadding + min(icon, iconLimit) + iconGap }
}

/// The streak that runs along the rim while the form is busy.
public enum HorizonStreak {
    public static let period = 1.6
    /// The share of each period the streak is crossing; the rest of it the rim is at rest.
    public static let crossing = 0.82
    public static let length = 190.0
    /// The streak's line, and the soft light round it with its blur.
    public static let line = 3.4
    public static let glow = 18.0
    public static let glowBlur = 8.0

    /// The streak's middle `seconds` after it started, as points from the left; it starts and ends
    /// off the screen's sides. Nil while the rim rests between two.
    public static func center(_ seconds: Double, width: Double) -> Double? {
        let turn = max(0, seconds).truncatingRemainder(dividingBy: period) / period
        guard turn < crossing else { return nil }
        let along = OctoEasing.smooth.at(turn / crossing)
        return -length + along * (width + 2 * length)
    }
}

/// How far the page has to move up so the button clears the keyboard with the field being typed in
/// still under the top fade; nil when it shows already, or when both do not fit.
public func horizonButtonLift(buttonBottom: Double, fieldTop: Double, visibleTop: Double, visibleBottom: Double) -> Double? {
    let lift = buttonBottom - visibleBottom
    guard lift > 0.5, fieldTop - lift >= visibleTop else { return nil }
    return lift
}

/// `value` points on the nearest whole pixel.
public func onPixel(_ value: Double, scale: Double) -> Double {
    scale > 0 ? (value * scale).rounded() / scale : value
}
