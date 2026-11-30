import SwiftUI

extension View {
    /// Fades what scrolls here into nothing over the first `top` points and the last `bottom`, so
    /// no line is cut hard. The content keeps its own ends clear by padding itself as much.
    func fadedEnds(top: CGFloat, bottom: CGFloat) -> some View {
        mask {
            VStack(spacing: 0) {
                LinearGradient(colors: [.clear, .black], startPoint: .top, endPoint: .bottom).frame(height: top)
                Color.black
                LinearGradient(colors: [.black, .clear], startPoint: .top, endPoint: .bottom).frame(height: bottom)
            }
        }
    }
}
