import CoreGraphics
import Observation
import OctoKit
import SwiftUI
import UIKit

// The Horizon scene behind the sign-in page: two pictures painted once off the main actor by
// OctoKit's HorizonPaint, moved with the page's scroll by whole pixels, and let go with the page.
// Only the streak along the rim is drawn each frame, and only while the form is busy.

/// The screen the page fills: the scene's geometry on it, and the height of its status bar.
struct HorizonFit: Equatable {
    var geometry = HorizonGeometry(width: 402, height: 874)
    var top: CGFloat = 62

    /// The key window's, which the page fills; nil with none on screen.
    @MainActor
    static var now: HorizonFit? {
        let window = UIApplication.shared.connectedScenes.compactMap { ($0 as? UIWindowScene)?.keyWindow }.first
        guard let window, window.bounds.width > 0 else { return nil }
        return HorizonFit(geometry: HorizonGeometry(width: Double(window.bounds.width), height: Double(window.bounds.height)),
                          top: window.safeAreaInsets.top)
    }

    /// The room over the title, from the status bar's foot.
    var titleRoom: CGFloat { max(0, CGFloat(geometry.titleTop) - top) }
}

/// How far the page has scrolled, in points. Read only by the view that moves the scene, so a scroll
/// draws nothing else again.
@MainActor
@Observable
final class HorizonScroll {
    var moved: CGFloat = 0
}

struct HorizonBackdrop: View {
    let geometry: HorizonGeometry
    let scroll: HorizonScroll
    let busy: Bool
    @Environment(\.octoPalette) private var palette
    @Environment(\.displayScale) private var scale
    @Environment(\.motionScale) private var motion
    @State private var art: HorizonArt?

    var body: some View {
        let order = HorizonArt.Order(geometry: geometry, page: palette.page, light: palette.light, scale: Double(scale))
        Rectangle()
            .fill(OctoColor.background)
            .overlay(alignment: .topLeading) {
                MovedByScroll(scroll: scroll) {
                    ZStack(alignment: .topLeading) {
                        if let art, art.order == order { HorizonScene(art: art).id(order) }
                        if busy {
                            RimStreak(geometry: geometry, look: .of(light: palette.light))
                                .transition(.opacity.animation(.octoTween(OctoDuration.scrub, OctoEasing.standard, scale: motion)))
                        }
                    }
                }
            }
            .ignoresSafeArea()
            .allowsHitTesting(false)
            .accessibilityHidden(true)
            .task(id: order) {
                guard art?.order != order else { return }
                let made = await Task.detached(priority: .userInitiated) { HorizonArt(order) }.value
                if !Task.isCancelled { art = made }
            }
    }
}

/// Its content moved up by the page's scroll, on whole pixels.
private struct MovedByScroll<Content: View>: View {
    let scroll: HorizonScroll
    @ViewBuilder let content: Content
    @Environment(\.displayScale) private var scale

    var body: some View {
        content.offset(y: CGFloat(onPixel(-Double(scroll.moved), scale: Double(scale))))
    }
}

/// The painted pictures in their places: the light fading in, and the octopus rising into it.
private struct HorizonScene: View {
    let art: HorizonArt
    @Environment(\.motionScale) private var motion
    @State private var shown = false

    var body: some View {
        ZStack(alignment: .topLeading) {
            placed(art.scene)
                .opacity(shown ? 1 : 0)
                .animation(.octoTween(520, OctoEasing.standard, scale: motion), value: shown)
            placed(art.octopus)
                .opacity(shown ? 1 : 0)
                .offset(y: shown ? 0 : CGFloat(motion.travel(12)))
                .animation(.octoTween(620, scale: motion, delay: 60), value: shown)
        }
        .onAppear { shown = true }
    }

    @ViewBuilder
    private func placed(_ picture: HorizonArt.Placed) -> some View {
        if let image = picture.image {
            Image(decorative: image, scale: picture.scale)
                .interpolation(.none)
                .offset(x: picture.x, y: picture.y)
        }
    }
}

/// The scene's two pictures, ready to show.
private struct HorizonArt: @unchecked Sendable {
    /// What they were painted for.
    struct Order: Hashable, Sendable {
        let geometry: HorizonGeometry
        let page: UInt32
        let light: Bool
        let scale: Double
    }

    struct Placed {
        let image: CGImage?
        let scale: CGFloat
        let x: CGFloat
        let y: CGFloat

        init(_ picture: HorizonPicture, opaque: Bool) {
            scale = CGFloat(picture.scale)
            x = CGFloat(picture.x)
            y = CGFloat(picture.y)
            let alpha: CGImageAlphaInfo = opaque ? .noneSkipFirst : .premultipliedFirst
            let bytes = picture.pixels.withUnsafeBytes { Data($0) }
            image = CGDataProvider(data: bytes as CFData).flatMap { provider in
                CGImage(width: picture.width, height: picture.height, bitsPerComponent: 8, bitsPerPixel: 32,
                        bytesPerRow: picture.width * 4, space: CGColorSpace(name: CGColorSpace.sRGB) ?? CGColorSpaceCreateDeviceRGB(),
                        bitmapInfo: CGBitmapInfo(rawValue: alpha.rawValue).union(.byteOrder32Little), provider: provider,
                        decode: nil, shouldInterpolate: false, intent: .defaultIntent)
            }
        }
    }

    let order: Order
    let scene: Placed
    let octopus: Placed

    init(_ order: Order) {
        self.order = order
        let look = HorizonLook.of(light: order.light)
        let octopus = HorizonOctopus(parts: OctopusArt.parts.map {
            HorizonOctopus.Part(top: $0.top, bottom: $0.bottom, from: Double($0.from), to: Double($0.to), path: $0.path)
        })
        scene = Placed(HorizonPaint.scene(order.geometry, look: look, page: RGBA(argb: order.page), scale: order.scale, grain: HorizonGrain()),
                       opaque: true)
        self.octopus = Placed(HorizonPaint.octopus(octopus, order.geometry, look: look, scale: order.scale), opaque: false)
    }
}

/// The streak of light along the rim while the form is busy; under reduced motion the whole rim
/// holds a steady brighter look instead.
private struct RimStreak: View {
    let geometry: HorizonGeometry
    let look: HorizonLook
    @Environment(\.motionScale) private var motion
    @State private var started = Date()

    private static let room = 36.0

    var body: some View {
        Group {
            if motion.still {
                Canvas { context, _ in draw(in: &context, center: geometry.width / 2, reach: geometry.width * 0.6, strength: 0.8) }
            } else {
                TimelineView(.animation(minimumInterval: 1 / 60)) { time in
                    Canvas { context, _ in
                        guard let center = HorizonStreak.center(time.date.timeIntervalSince(started), width: geometry.width) else { return }
                        let shown = geometry.rimStrength(x: center, y: geometry.horizon + geometry.drop(at: center))
                        draw(in: &context, center: center, reach: HorizonStreak.length / 2, strength: 0.35 + 0.65 * shown)
                    }
                }
            }
        }
        .frame(width: CGFloat(geometry.width), height: CGFloat(geometry.drop(at: 0) + 2 * Self.room))
        .offset(y: CGFloat(geometry.horizon - Self.room))
    }

    /// Lights the rim `reach` points to either side of `center`, fading to nothing at both ends.
    private func draw(in context: inout GraphicsContext, center: Double, reach: Double, strength: Double) {
        let middle = CGPoint(x: geometry.width / 2, y: geometry.radius + Self.room)
        let turn = asin(min(1, geometry.width / 2 / geometry.radius)) + 0.02
        var rim = Path()
        rim.addArc(center: middle, radius: CGFloat(geometry.radius - 0.8), startAngle: .radians(-.pi / 2 - turn),
                   endAngle: .radians(-.pi / 2 + turn), clockwise: false)
        func light(_ color: RGBA) -> GraphicsContext.Shading {
            let full = Color(color.opacity(color.alpha * strength))
            let half = Color(color.opacity(color.alpha * strength * 0.45))
            let none = Color(color.opacity(0))
            return .linearGradient(Gradient(stops: [.init(color: none, location: 0), .init(color: half, location: 0.28),
                                                    .init(color: full, location: 0.5), .init(color: half, location: 0.72),
                                                    .init(color: none, location: 1)]),
                                   startPoint: CGPoint(x: center - reach, y: 0), endPoint: CGPoint(x: center + reach, y: 0))
        }
        context.drawLayer { glow in
            glow.addFilter(.blur(radius: CGFloat(HorizonStreak.glowBlur)))
            glow.stroke(rim, with: light(look.streakGlow), lineWidth: CGFloat(HorizonStreak.glow))
        }
        context.stroke(rim, with: light(look.streak), lineWidth: CGFloat(HorizonStreak.line))
    }
}

extension View {
    /// The page's parts coming in a beat apart: a fade with a short rise, or the fade alone under
    /// reduced motion.
    func arrives(_ shown: Bool, after ms: Int) -> some View { modifier(Arrives(shown: shown, delay: ms)) }
}

private struct Arrives: ViewModifier {
    let shown: Bool
    let delay: Int
    @Environment(\.motionScale) private var motion

    func body(content: Content) -> some View {
        content
            .opacity(shown ? 1 : 0)
            .offset(y: shown ? 0 : CGFloat(motion.travel(10)))
            .animation(.octoTween(460, scale: motion, delay: delay), value: shown)
    }
}
