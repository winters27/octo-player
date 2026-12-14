import QuartzCore

/// Asks for the screen's full rate while something moves. The system runs moves it draws by itself
/// at 80 frames a second on a 120 one; asked for, they keep the rate a scroll has. The asking ends
/// with the move, so a still screen rests as before.
@MainActor
final class FullRate: NSObject {
    private static let shared = FullRate()
    private var link: CADisplayLink?
    private var until: CFTimeInterval = 0

    static func hold(ms: Int) { shared.hold(ms: ms) }

    private func hold(ms: Int) {
        until = max(until, CACurrentMediaTime() + Double(ms) / 1_000)
        guard link == nil else { return }
        let made = CADisplayLink(target: self, selector: #selector(tick(_:)))
        made.preferredFrameRateRange = CAFrameRateRange(minimum: 120, maximum: 120, preferred: 120)
        made.add(to: .main, forMode: .common)
        link = made
    }

    @objc private func tick(_ sender: CADisplayLink) {
        guard sender.timestamp >= until else { return }
        sender.invalidate()
        link = nil
    }
}
