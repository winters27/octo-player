import OctoKit
import SwiftUI
import UIKit

extension EnvironmentValues {
    /// Active display division (vertical or horizontal fold) in the observing root's coordinates.
    @Entry var duoFold: DuoFold = .none
}

/// Pure helper reading `DuoFold` from a `GeometryProxy` (gated for iOS 27.1+ foldable displays).
enum FoldReader {
    nonisolated static func read(from proxy: GeometryProxy, size: LayoutSize) -> DuoFold {
        if #available(iOS 27.1, *) {
            let rects = proxy.reservedRegions(kind: .division, options: .includeInactive).map { region in
                let rect = region.frame
                return LayoutRect(
                    x: Double(rect.origin.x),
                    y: Double(rect.origin.y),
                    width: Double(rect.size.width),
                    height: Double(rect.size.height)
                )
            }
            return DuoFold.from(regions: rects, container: size)
        }
        return .none
    }
}

/// Reads the container's division regions (iOS 27.1+ foldable displays) without collapsing or
/// forcing extra layout passes, and publishes `DuoFold` into the SwiftUI environment.
struct FoldEnvironment<Content: View>: View {
    @ViewBuilder var content: () -> Content
    @State private var fold: DuoFold = .none

    var body: some View {
        content()
            .environment(\.duoFold, fold)
            .background {
                Color.clear
                    .onGeometryChange(for: DuoFold.self) { proxy in
                        let size = LayoutSize(width: Double(proxy.size.width), height: Double(proxy.size.height))
                        return FoldReader.read(from: proxy, size: size)
                    } action: { next in
                        if next != fold { fold = next }
                    }
                    .ignoresSafeArea()
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
    }
}

/// Centers prose, settings and form bodies to a comfortable reading width on wide flat displays
/// (such as iPad) while leaving compact windows and vertically folded Duo screens full width.
struct ReadableColumn: ViewModifier {
    @Environment(\.duoFold) private var fold
    @State private var containerWidth: CGFloat = 0

    func body(content: Content) -> some View {
        let cap = ReadableWidth.maxWidth(for: Double(containerWidth), fold: fold)
        content
            .frame(maxWidth: cap.map { CGFloat($0) } ?? .infinity, alignment: .leading)
            .frame(maxWidth: .infinity, alignment: .center)
            .background {
                Color.clear
                    .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width in
                        if abs(width - containerWidth) > 0.5 { containerWidth = width }
                    }
                    .allowsHitTesting(false)
                    .accessibilityHidden(true)
            }
    }
}

extension View {
    /// Caps wide flat layouts to a readable column (`ReadableWidth.maximum`) while staying full
    /// width on compact windows and vertically divided screens.
    func readableColumn() -> some View {
        modifier(ReadableColumn())
    }
}

/// Reads the enclosing `UIWindow`'s height without participating in SwiftUI layout sizing,
/// safe for self-sizing popovers (`TimeCard`) that must not create a `GeometryReader` feedback loop.
struct WindowHeightProbe: UIViewRepresentable {
    let onHeight: (CGFloat) -> Void

    func makeUIView(context: Context) -> ProbeView {
        let view = ProbeView()
        view.onHeight = onHeight
        return view
    }

    func updateUIView(_ view: ProbeView, context: Context) {
        view.onHeight = onHeight
        view.report()
    }

    final class ProbeView: UIView {
        var onHeight: ((CGFloat) -> Void)?
        private var last: CGFloat = 0

        override init(frame: CGRect) {
            super.init(frame: frame)
            isUserInteractionEnabled = false
        }

        required init?(coder: NSCoder) { nil }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            report()
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            report()
        }

        func report() {
            guard let height = window?.bounds.height, height > 0, abs(height - last) > 0.5 else { return }
            last = height
            let callback = onHeight
            DispatchQueue.main.async { callback?(height) }
        }
    }
}

/// Anchors a `UIActivityViewController` or `UIAlertController` popover cleanly in the center of
/// `sourceView` on iPad and open Duo so it never pins to `(0, 0)`.
@MainActor
enum SafePopoverAnchor {
    static func configure(_ popover: UIPopoverPresentationController?, in view: UIView) {
        guard let popover else { return }
        popover.sourceView = view
        popover.sourceRect = CGRect(x: view.bounds.midX, y: view.bounds.midY, width: 1, height: 1)
        popover.permittedArrowDirections = []
    }
}
