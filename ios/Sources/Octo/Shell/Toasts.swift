import OctoKit
import SwiftUI

/// The message line: a small glass pill just above the bar, in the bar's glass. It grows in
/// from a little smaller and lower and fades; a newer message swaps its words in at once. It
/// stays `Router.Toast.seconds` once it has come in, never goes while its words are being
/// scrolled, and leaves time to read on after (`NoticeHold`), then fades away. Tapping a message
/// with no action puts it away. It keeps its place whether the bar shows or not, and the keyboard
/// does not move it. It is drawn in a window of its own (see `ToastWindow`), so it shows over
/// sheets, popovers and menus too.
struct ToastHost: View {
    @Environment(Router.self) private var router
    @Environment(ToastSpot.self) private var spot: ToastSpot?
    @Environment(\.accessibilityReduceMotion) private var calm
    @State private var shown: Router.Toast?
    @State private var progress: Double = 0
    @State private var timer = NoticeTimer()

    var body: some View {
        GeometryReader { box in
            ZStack(alignment: .bottom) {
                Color.clear
                if let toast = shown {
                    ToastPill(toast: toast, screenHeight: box.size.height, scrolled: { moving, moreBelow in
                        if moving {
                            timer.hold.scrollStarted()
                        } else {
                            timer.hold.scrollStopped(at: timer.now, moreBelow: moreBelow)
                        }
                    }) { router.dismiss(toast) }
                        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { spot?.frame = $0 }
                        .onDisappear {
                            if let frame = spot?.frame { spot?.lateTap.start(at: frame) }
                            spot?.frame = nil
                        }
                        .opacity(min(1, max(0, progress)))
                        .scaleEffect(calm ? 1 : 0.92 + 0.08 * progress, anchor: .bottom)
                        .offset(y: calm ? 0 : (1 - progress) * 10)
                        .frame(maxWidth: 520)
                        .padding(.horizontal, 20)
                        .padding(.leading, box.safeAreaInsets.leading)
                        .padding(.trailing, box.safeAreaInsets.trailing)
                        .padding(.bottom, ShellMeasures.aboveBar)
                }
            }
            .ignoresSafeArea(.container, edges: .bottom)
        }
        .ignoresSafeArea(.keyboard)
        .task(id: router.toast?.id) { await follow() }
    }

    private func follow() async {
        guard let toast = router.toast else {
            guard shown != nil else { return }
            withAnimation(calm ? .linear(duration: 0.12) : .octoTween(fixed: 160, OctoEasing.accelerate)) { progress = 0 }
            try? await Task.sleep(for: .milliseconds(calm ? 120 : 160))
            if router.toast == nil { shown = nil }
            return
        }
        shown = toast
        AccessibilityNotification.Announcement(toast.text).post()
        withAnimation(calm ? .linear(duration: 0.12) : .octoSpring(0.85, 500)) { progress = 1 }
        // Counted from when the entrance has settled.
        do {
            try await Task.sleep(for: .milliseconds(calm ? 120 : 250))
            timer.hold = NoticeHold(shownAt: timer.now, seconds: toast.seconds)
            while true {
                guard let left = timer.hold.left(at: timer.now) else {
                    // Held while its words are scrolled: looked at again a moment later.
                    try await Task.sleep(for: .milliseconds(250))
                    continue
                }
                if left <= 0 { break }
                try await Task.sleep(for: .seconds(left))
            }
        } catch {
            return
        }
        router.dismiss(toast)
    }
}

/// The showing notice's clock, shared by the host's wait and the pill's scroll.
@MainActor
private final class NoticeTimer {
    var hold = NoticeHold(shownAt: 0, seconds: 0)
    private let started = ContinuousClock.now

    /// Seconds since this host was made.
    var now: Double {
        let elapsed = ContinuousClock.now - started
        return Double(elapsed.components.seconds) + Double(elapsed.components.attoseconds) / 1e18
    }
}

/// One message: an optional icon, the words, and an optional action as a small accent button.
private struct ToastPill: View {
    let toast: Router.Toast
    /// The screen's height, which a long notice's words keep under half of.
    let screenHeight: CGFloat
    /// The person started (true) or stopped (false) scrolling the words, and whether more of them
    /// lie below.
    let scrolled: (_ moving: Bool, _ moreBelow: Bool) -> Void
    let dismiss: () -> Void
    @Environment(\.dynamicTypeSize) private var textSize
    /// The depth of each cut edge's fade: a line and a half of the words, growing with the text.
    @ScaledMetric(relativeTo: .subheadline) private var fade: CGFloat = 24
    /// Which sides of the scrolled words have more of them beyond the glass.
    @State private var more = WordsBeyond(above: false, below: false)

    /// Fades the words out at each edge that has more words beyond it, and leaves a clear edge
    /// alone, so the words never fade where there is nothing more to read.
    private var fadeMask: some View {
        VStack(spacing: 0) {
            LinearGradient(gradient: .softEdge(fades: more.above), startPoint: .top, endPoint: .bottom)
                .frame(height: fade)
            Rectangle()
            LinearGradient(gradient: .softEdge(fades: more.below), startPoint: .bottom, endPoint: .top)
                .frame(height: fade)
        }
    }

    var body: some View {
        if toast.long { pill(RoundedRectangle(cornerRadius: 24, style: .continuous)) } else { pill(Capsule()) }
    }

    /// The words and the action in the glass of `shape`: a capsule for a line or two, a rounded
    /// rectangle for a run's outcome, whose words may take more lines than a capsule's ends hold.
    /// At the largest text the action goes under the words, at their end, so they keep the width.
    @ViewBuilder
    private func pill<S: InsettableShape>(_ shape: S) -> some View {
        let stacked = longNoticeStacksAction(long: toast.long, accessibilitySize: textSize.isAccessibilitySize)
        Group {
            if stacked {
                VStack(alignment: .trailing, spacing: 0) {
                    words
                    actionButton
                }
            } else {
                HStack(spacing: 10) {
                    if let icon = toast.icon { IconView(icon, size: 18, color: OctoColor.textPrimary) }
                    words
                    actionButton
                }
            }
        }
        .padding(.leading, toast.icon != nil ? 16 : 20)
        // The action's capsule brings 7 pt of its own: under the words it ends where they do.
        .padding(.trailing, toast.action == nil ? 20 : (stacked ? 13 : 0))
        .frame(minHeight: 48)
        .floatingGlass(shape)
        .contentShape(shape)
        .onTapGesture { if toast.action == nil { dismiss() } }
        .accessibilityElement(children: toast.action == nil ? .combine : .contain)
    }

    private var text: some View {
        Text(toast.text.withoutLoneWord)
            .font(.octo(14, .medium, .subheadline))
            .foregroundStyle(OctoColor.textPrimary)
            .lineLimit(toast.long ? nil : 2)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.vertical, 12)
    }

    /// The words: a long notice's scroll inside the glass, their cut edges fading, once they are
    /// taller than the glass may be.
    @ViewBuilder
    private var words: some View {
        if toast.long {
            UpToHeight(cap: CGFloat(longNoticeWordsHeight(screen: Double(screenHeight)))) {
                ViewThatFits(in: .vertical) {
                    text.frame(maxWidth: .infinity, alignment: .leading)
                    ScrollView { text.frame(maxWidth: .infinity, alignment: .leading) }
                        .scrollBounceBehavior(.basedOnSize)
                        .onScrollGeometryChange(for: WordsBeyond.self) { geometry in
                            WordsBeyond(
                                above: geometry.contentOffset.y + geometry.contentInsets.top > 1,
                                below: geometry.contentOffset.y + geometry.containerSize.height < geometry.contentSize.height - 1
                            )
                        } action: { _, beyond in
                            more = beyond
                        }
                        .onScrollPhaseChange { _, phase in
                            scrolled(phase != .idle, more.below)
                        }
                        .mask(fadeMask)
                }
            }
        } else {
            text
        }
    }

    @ViewBuilder
    private var actionButton: some View {
        if let action = toast.action {
            Button {
                toast.perform?()
                dismiss()
            } label: {
                Text(action)
                    .font(.octo(14, .semibold, .subheadline))
                    .foregroundStyle(OctoColor.onAccent)
                    .lineLimit(1)
                    .padding(.horizontal, 14)
                    .frame(minHeight: 34)
            }
            .buttonStyle(ToastActionPress())
        }
    }
}

/// The action as a button: a capsule of the accent with the page's dark ink, which every accent
/// keeps at AA, sitting in from the pill's end as far as from its top and bottom. Its fill dims a
/// little under the finger. The capsule and the space around it, up to the pill's round end,
/// take the tap.
private struct ToastActionPress: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .background(OctoColor.accent.opacity(configuration.isPressed ? 0.82 : 1), in: Capsule())
            .animation(.easeOut(duration: 0.1), value: configuration.isPressed)
            .padding(7)
            .contentShape(Capsule())
    }
}

/// Which sides of a scrolled notice have more words beyond them.
private struct WordsBeyond: Equatable {
    var above: Bool
    var below: Bool
}

/// Offers its one child up to `cap` points of height: what the parent proposes, never more, so a
/// one-line notice is as tall as its words and a long one grows to the cap and scrolls.
private struct UpToHeight: Layout {
    let cap: CGFloat

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        guard let child = subviews.first else { return .zero }
        let height = CGFloat(heightUpTo(proposed: proposal.height.map(Double.init), cap: Double(cap)))
        return child.sizeThatFits(ProposedViewSize(width: proposal.width, height: height))
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: bounds.origin, proposal: ProposedViewSize(width: bounds.width, height: bounds.height))
    }
}
