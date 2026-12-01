import OctoKit
import SwiftUI

extension Gradient {
    /// A soft edge, clear at its start and black at its end on the eased stops of `softEdgeStops`;
    /// all black, with no edge, when `fades` is false.
    static func softEdge(fades: Bool = true) -> Gradient {
        Gradient(stops: softEdgeStops.map { .init(color: .black.opacity(fades ? $0.opacity : 1), location: $0.location) })
    }
}

extension View {
    /// Fades what scrolls here into nothing over the first `top` points and the last `bottom`, so
    /// no line is cut hard. The content keeps its own ends clear by padding itself as much.
    func fadedEnds(top: CGFloat, bottom: CGFloat) -> some View {
        mask {
            VStack(spacing: 0) {
                LinearGradient(gradient: .softEdge(), startPoint: .top, endPoint: .bottom).frame(height: top)
                Color.black
                LinearGradient(gradient: .softEdge(), startPoint: .bottom, endPoint: .top).frame(height: bottom)
            }
        }
    }
}
