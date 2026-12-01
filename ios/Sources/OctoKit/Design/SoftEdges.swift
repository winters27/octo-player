import Foundation

/// One stop of a soft edge: how far along the edge it is (0 at the clear end) and how much of what
/// it covers shows there.
public struct SoftEdgeStop: Equatable, Sendable {
    public let location: Double
    public let opacity: Double
}

/// The stops of every soft edge, from nothing to full: eased, so the words come in slowly and end
/// gently. A straight ramp shows both of its ends as lines.
public let softEdgeStops: [SoftEdgeStop] = [
    SoftEdgeStop(location: 0, opacity: 0),
    SoftEdgeStop(location: 0.3, opacity: 0.12),
    SoftEdgeStop(location: 0.6, opacity: 0.5),
    SoftEdgeStop(location: 1, opacity: 1),
]
