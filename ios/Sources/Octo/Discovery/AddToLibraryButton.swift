import OctoKit
import SwiftUI

/// Where a heart would be for a song not in the library: a plus that asks the server to download
/// the song into the library (the download arrow is kept for saving to the phone). A ring around
/// the plus shows the song on its way and turns into a check once it is in the library. A failed
/// one shows an alert: a tap tries again, a long press says why. A family member whose songs are
/// saved rather than added gets a heart that saves the song instead. On a server that does not save
/// songs found online, an account with no add gets a quiet globe whose tap says so.
struct AddToLibraryButton: View {
    let song: Song
    var size: CGFloat = 44
    var iconSize: CGFloat = 24
    /// The color of its plus and heart: the theme's words, or the player's dark words over a light
    /// background.
    var ink: Color?

    var body: some View {
        AddButton(song: song, size: size, iconSize: iconSize, ink: ink)
    }
}

private struct AddButton: View {
    let song: Song
    let size: CGFloat
    let iconSize: CGFloat
    let ink: Color?
    @Environment(\.octoPalette) private var palette
    @Environment(\.titleIcons) private var titleIcons
    @Environment(Downloads.self) private var downloads
    @Environment(Router.self) private var router
    @Environment(Accounts.self) private var accounts
    @Environment(\.octoReduceMotion) private var calm
    @State private var release: (@Sendable () -> Void)?

    var body: some View {
        switch accounts.family.outside.add {
        case .save: saveHeart
        case .download: addButton
        case .none: foundOnline
        }
    }

    /// How strongly the plus and the empty heart show: the player's title row's quiet step, else
    /// 60%.
    private var quiet: Double { titleIcons?.alpha ?? 0.6 }

    /// The bare server id, stripping any `"find:"` prefix carried from a queue item.
    private var serverId: String { findServerId(song.id) }

    /// For a family member whose songs are saved rather than added: a heart that saves the song or
    /// takes it off Saved.
    private var saveHeart: some View {
        let id = findId(serverId)
        let saved = accounts.family.isSaved(id)
        let words = ink ?? palette.color(.textPrimary)
        return Button { accounts.family.toggleSaved(id, title: song.title) } label: {
            IconView(saved ? .liked : .like, size: iconSize, color: saved ? (ink ?? palette.color(.highlight)) : words.opacity(quiet))
                .iconGlow(saved)
                .frame(width: size, height: size)
                .contentShape(Rectangle())
        }
        .buttonStyle(NoPress())
        .accessibilityLabel("Save")
        .accessibilityValue(saved ? "Saved" : "Not saved")
    }

    /// For an account that cannot add songs found online on this server: the song's found-online
    /// mark where the plus would be; a tap says why there is no add.
    private var foundOnline: some View {
        let words = ink ?? palette.color(.textPrimary)
        let note = refusalNote(downloads.outsideMusic, .none)
        return Button { router.show(note) } label: {
            IconView(.globe, size: iconSize * 0.84, color: words.opacity(quiet))
                .frame(width: size, height: size)
                .contentShape(Rectangle())
        }
        .buttonStyle(NoPress())
        .accessibilityLabel("Found online")
        .accessibilityHint(note)
    }

    @ViewBuilder
    private var addButton: some View {
        let phase = downloads.phase(serverId)
        let onItsWay = phase.state == .requested
        let follows = onItsWay && downloads.keepsLog
        let failed = isFailed(phase)
        let asks = phase == .none || failed
        Button {
            if follows {
                router.showServerDownloads(songId: serverId)
            } else if asks {
                ask()
            } else {
                router.show(phase.spoken)
            }
        } label: {
            ZStack {
                switch phase {
                case .none:
                    Image(systemName: "plus")
                        .font(.system(size: iconSize * 0.84, weight: .regular))
                        .foregroundStyle((ink ?? palette.color(.textPrimary)).opacity(quiet))
                case .failed:
                    DownloadAlert(ink: ink).frame(width: iconSize, height: iconSize)
                default:
                    DownloadRing(phase: phase, calm: calm, ink: ink).frame(width: iconSize, height: iconSize)
                }
            }
            .frame(width: size, height: size)
            .contentShape(Rectangle())
        }
        .buttonStyle(NoPress())
        .id(serverId)
        // Only a failed one has a long press: it says why, in place of the tap.
        .highPriorityGesture(LongPressGesture().onEnded { _ in explain() }, including: failed ? .all : .subviews)
        .accessibilityLabel("Add to your library")
        .accessibilityValue(phase.spoken)
        .accessibilityActions {
            if failed {
                Button("Try again") { ask() }
                Button("Why") { explain() }
            } else if follows {
                Button("Follow it") { router.showServerDownloads(songId: serverId) }
            }
        }
        .onAppear { release = downloads.showing(serverId) }
        .onDisappear {
            release?()
            release = nil
        }
        .onChange(of: serverId) { _, id in
            release?()
            release = downloads.showing(id)
        }
    }

    private func ask() {
        let phase = downloads.phase(serverId)
        guard phase == .none || isFailed(phase) else { return }
        var normalized = song
        normalized.id = serverId
        Task { _ = await downloads.addOutside(normalized) }
    }

    private func explain() {
        if case .failed(let reason) = downloads.phase(serverId) { router.show("Could not download: \(reason)") }
    }

    private func isFailed(_ phase: DownloadPhase) -> Bool {
        if case .failed = phase { return true }
        return false
    }
}

/// A button with no press look of its own.
struct NoPress: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { configuration.label }
}

/// A song on its way into the library: a thin ring around a glyph that says what step it is on
/// (`ringGlyph`), the glyphs fading into each other: a dim plus while it waits, a magnifier while a
/// source is looked for, an arrow while it downloads, a waveform while it is checked, the library
/// while it is added, then a check once it is in. With reduced motion nothing turns, pulses, fades
/// or draws in; only the states change. `ink` is the color of its lines and glyphs.
struct DownloadRing: View {
    let phase: DownloadPhase
    let calm: Bool
    var ink: Color?

    /// The fill never goes back, even when an answer does.
    @State private var fillFrom = 0.0
    @State private var fillTo = 0.0
    @State private var fillAt = Date.distantPast
    /// When the song arrived while shown; nil when it was already in, or is not.
    @State private var doneAt: Date?
    @State private var doneFirst: Bool?
    @State private var tick = 0
    @Environment(\.octoPalette) private var palette

    private static let waitTurnSeconds = 2.4
    private static let turnSeconds = 1.6
    private static let fillSeconds = 1.2
    private static let checkPulseSeconds = 1.2
    private static let pulseSeconds = 0.9
    private static let drawSeconds = 0.3
    private static let glowRise = 0.3
    private static let glowHold = 0.5
    private static let glowFade = 0.7
    private static let glyphFade = 0.2

    /// How long one turn of the arc takes, or nil when it does not turn.
    private var turn: Double? {
        switch phase {
        case .none, .waiting: Self.waitTurnSeconds
        case .searching, .downloading(nil): Self.turnSeconds
        default: nil
        }
    }

    /// How low the pulse dims the full ring, and over how long, while the song is checked or added.
    private var pulse: (low: Double, seconds: Double)? {
        switch phase {
        case .checking: (0.7, Self.checkPulseSeconds)
        case .adding: (0.45, Self.pulseSeconds)
        default: nil
        }
    }

    var body: some View {
        let moving = !calm && (turn != nil || pulse != nil)
        let settling = Date() < settledAt
        let glyph = ringGlyph(phase)
        ZStack {
            TimelineView(.animation(paused: !(moving || settling))) { context in
                Canvas { canvas, size in draw(canvas, size, at: context.date) }
            }
            // The step's glyph, fading into the next one's; the check draws in the canvas.
            GeometryReader { box in
                let side = min(box.size.width, box.size.height)
                Group {
                    if let symbol = ringSymbol(glyph) {
                        Image(systemName: symbol)
                            .font(.system(size: side * 0.5 * 0.84, weight: .regular))
                            .foregroundStyle(inkColor)
                    } else if glyph == .plus {
                        Canvas { canvas, size in drawPlus(canvas, size) }
                    }
                }
                .frame(width: box.size.width, height: box.size.height)
                .id(glyph)
                .transition(.opacity)
            }
            .animation(calm ? nil : .easeInOut(duration: Self.glyphFade), value: glyph)
        }
        .onAppear {
            if doneFirst == nil {
                doneFirst = phase == .done
                if phase == .done { fillTo = 1; fillFrom = 1 }
            }
            fill(animated: false)
        }
        .onChange(of: phase) { old, new in
            fill(animated: !calm)
            if new == .done, old != .done {
                doneAt = calm ? nil : Date()
            } else if new != .done {
                doneAt = nil
            }
            tick += 1
        }
        .task(id: tick) {
            let wait = settledAt.timeIntervalSinceNow
            if wait > 0 {
                try? await Task.sleep(for: .seconds(wait + 0.05))
                tick += 1
            }
        }
    }

    /// When every tween in flight has finished.
    private var settledAt: Date {
        let fillEnd = fillAt.addingTimeInterval(Self.fillSeconds)
        let doneEnd = doneAt?.addingTimeInterval(Self.glowRise + Self.glowHold + Self.glowFade) ?? .distantPast
        return max(fillEnd, doneEnd)
    }

    private func fill(animated: Bool) {
        let target: Double = switch phase {
        case .checking, .adding, .done: 1
        case .downloading(let progress): progress ?? 0
        default: 0
        }
        let current = fillValue(at: Date())
        let goal = max(target, fillTo)
        guard goal != fillTo else { return }
        if animated {
            fillFrom = current
            fillAt = Date()
        } else {
            fillFrom = goal
            fillAt = .distantPast
        }
        fillTo = goal
    }

    private func fillValue(at date: Date) -> Double {
        let t = date.timeIntervalSince(fillAt) / Self.fillSeconds
        if t >= 1 { return fillTo }
        return fillFrom + (fillTo - fillFrom) * Easing.linearOutSlowIn(max(0, t))
    }

    private func draw(_ canvas: GraphicsContext, _ size: CGSize, at date: Date) {
        let stroke: CGFloat = 2
        let side = min(size.width, size.height)
        let center = CGPoint(x: size.width / 2, y: size.height / 2)
        let radius = side / 2 - stroke / 2
        let ink = inkColor
        let t = date.timeIntervalSinceReferenceDate

        // How far the check has drawn in, and how bright its glow is.
        var morph = 0.0
        var glow = 0.0
        if phase == .done {
            if let doneAt {
                let since = date.timeIntervalSince(doneAt)
                morph = Easing.fastOutSlowIn(min(1, max(0, since / Self.drawSeconds)))
                if since < Self.glowRise {
                    glow = Easing.fastOutSlowIn(since / Self.glowRise)
                } else if since < Self.glowRise + Self.glowHold {
                    glow = 1
                } else {
                    glow = 1 - Easing.fastOutSlowIn(min(1, (since - Self.glowRise - Self.glowHold) / Self.glowFade))
                }
            } else {
                morph = 1
            }
        }

        let fade = 1 - morph
        if fade > 0 {
            let ring = Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2))
            canvas.stroke(ring, with: .color(ink.opacity(0.2 * fade)), lineWidth: stroke)

            var arc = Path()
            var alpha = 1.0
            if let turn = self.turn {
                let angle = calm ? 0 : (t.truncatingRemainder(dividingBy: turn) / turn) * 360
                arc.addArc(center: center, radius: radius, startAngle: .degrees(angle - 90), endAngle: .degrees(angle), clockwise: false)
            } else {
                let fill = fillValue(at: date)
                if fill > 0 {
                    arc.addArc(center: center, radius: radius, startAngle: .degrees(-90), endAngle: .degrees(-90 + 360 * fill), clockwise: false)
                }
                if let pulse, !calm {
                    var p = t.truncatingRemainder(dividingBy: pulse.seconds * 2) / pulse.seconds
                    if p > 1 { p = 2 - p }
                    alpha = 1 - (1 - pulse.low) * Easing.fastOutSlowIn(p)
                }
            }
            canvas.stroke(arc, with: .color(ink.opacity(fade * alpha)), style: StrokeStyle(lineWidth: stroke, lineCap: .round))
        }

        if morph > 0 {
            var check = Path()
            check.move(to: CGPoint(x: size.width * 0.24, y: size.height * 0.52))
            check.addLine(to: CGPoint(x: size.width * 0.42, y: size.height * 0.70))
            check.addLine(to: CGPoint(x: size.width * 0.78, y: size.height * 0.33))
            let drawn = check.trimmedPath(from: 0, to: morph)
            let style = StrokeStyle(lineWidth: stroke, lineCap: .round, lineJoin: .round)
            if glow > 0 {
                var wide = canvas
                wide.addFilter(.blur(radius: 10))
                wide.opacity = 0.6 * glow
                wide.stroke(drawn, with: .color(ink), style: style)
                var near = canvas
                near.addFilter(.blur(radius: 3))
                near.opacity = 0.7 * glow
                near.stroke(drawn, with: .color(ink), style: style)
            }
            canvas.stroke(drawn, with: .color(ink), style: style)
        }
    }

    private var inkColor: Color { ink ?? palette.color(.textPrimary) }

    /// The plus the button showed, dim inside the ring, so it is still the same action, waiting.
    private func drawPlus(_ canvas: GraphicsContext, _ size: CGSize) {
        let side = min(size.width, size.height)
        let center = CGPoint(x: size.width / 2, y: size.height / 2)
        let arm = side * 0.18
        var plus = Path()
        plus.move(to: CGPoint(x: center.x - arm, y: center.y))
        plus.addLine(to: CGPoint(x: center.x + arm, y: center.y))
        plus.move(to: CGPoint(x: center.x, y: center.y - arm))
        plus.addLine(to: CGPoint(x: center.x, y: center.y + arm))
        canvas.stroke(plus, with: .color(inkColor.opacity(0.6)), style: StrokeStyle(lineWidth: 2, lineCap: .round))
    }
}

/// A download that failed: a circle with an exclamation mark, in the theme's words.
struct DownloadAlert: View {
    @Environment(\.octoPalette) private var palette
    var ink: Color?

    var body: some View {
        let ink = self.ink ?? palette.color(.textPrimary)
        Canvas { canvas, size in
            let stroke: CGFloat = 2
            let center = CGPoint(x: size.width / 2, y: size.height / 2)
            let radius = min(size.width, size.height) * 0.42 - stroke / 2
            canvas.stroke(Path(ellipseIn: CGRect(x: center.x - radius, y: center.y - radius, width: radius * 2, height: radius * 2)),
                          with: .color(ink), lineWidth: stroke)
            var bar = Path()
            bar.move(to: CGPoint(x: center.x, y: center.y - radius * 0.5))
            bar.addLine(to: CGPoint(x: center.x, y: center.y + radius * 0.1))
            canvas.stroke(bar, with: .color(ink), style: StrokeStyle(lineWidth: stroke, lineCap: .round))
            let dot = stroke * 0.7
            canvas.fill(Path(ellipseIn: CGRect(x: center.x - dot, y: center.y + radius * 0.48 - dot, width: dot * 2, height: dot * 2)),
                        with: .color(ink))
        }
    }
}
