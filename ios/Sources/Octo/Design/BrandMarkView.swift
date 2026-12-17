import OctoKit
import SwiftUI

/// A music service's own mark in its brand colours, drawn on the service tiles and the heads-up
/// sheet. `ink` layers take the theme's words colour, so the black-or-white marks show on every
/// theme. A service with no mark draws nothing and takes no room.
struct BrandMarkView: View {
    let serviceId: String
    let size: CGFloat
    @Environment(\.octoPalette) private var palette

    init(_ serviceId: String, size: CGFloat = 22) {
        self.serviceId = serviceId
        self.size = size
    }

    static func has(_ serviceId: String) -> Bool { !BrandMarks.layers(serviceId).isEmpty }

    var body: some View {
        let layers = BrandMarks.layers(serviceId)
        if !layers.isEmpty {
            ZStack {
                ForEach(layers.indices, id: \.self) { index in
                    MarkShape(commands: parseMarkPath(layers[index].path) ?? [])
                        .fill(color(layers[index].fill))
                }
            }
            .frame(width: size, height: size)
            .accessibilityHidden(true)
        }
    }

    private func color(_ fill: MarkFill) -> Color {
        switch fill {
        case .brand(let red, let green, let blue): Color(red: red, green: green, blue: blue)
        case .white: Color.white
        case .ink: palette.color(.textPrimary)
        }
    }
}

private struct MarkShape: Shape {
    let commands: [MarkCommand]

    func path(in rect: CGRect) -> Path {
        let box = CGFloat(BrandMarks.viewBox)
        let scale = min(rect.width, rect.height) / box
        let left = rect.minX + (rect.width - box * scale) / 2
        let top = rect.minY + (rect.height - box * scale) / 2
        func point(_ x: Double, _ y: Double) -> CGPoint { CGPoint(x: left + CGFloat(x) * scale, y: top + CGFloat(y) * scale) }
        var path = Path()
        for command in commands {
            switch command {
            case .move(let x, let y): path.move(to: point(x, y))
            case .line(let x, let y): path.addLine(to: point(x, y))
            case .curve(let x1, let y1, let x2, let y2, let x, let y): path.addCurve(to: point(x, y), control1: point(x1, y1), control2: point(x2, y2))
            case .close: path.closeSubpath()
            }
        }
        return path
    }
}
