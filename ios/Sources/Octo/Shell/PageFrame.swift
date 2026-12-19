import CoreText
import OctoKit
import SwiftUI
import UIKit

/// A page's big title: 32 point Black, scrolling with the page under the bar. Always whole:
/// never cut short and never broken inside a word. A title too wide for its line is set just
/// small enough to fit on one line, at every text size, and never wraps. It names its page for the bar, which shows the name once the page has scrolled
/// these capitals up to the status bar; the title fades out just before.
struct ScreenTitle: View {
    let text: String
    /// The largest size the title may take, when its line has a limit (beside the bar's back button).
    var maxSize: CGFloat?
    @State private var width: CGFloat = 0
    @Environment(PageTop.self) private var top: PageTop?
    @ScaledMetric(relativeTo: .largeTitle) private var size: CGFloat = 32

    init(_ text: String, maxSize: CGFloat? = nil) {
        self.text = text
        self.maxSize = maxSize
    }

    var body: some View {
        let base = min(size, maxSize ?? size)
        let scale = TitleFit.scale(text, size: base, weight: .black, tracking: octoDisplayTracking, width: width)
        let font = UIFont.systemFont(ofSize: base * scale, weight: .black)
        let drawn = width > 0 ? base * scale : nil
        Text(breakableText(text))
            .font(.system(size: base * scale, weight: .black))
            .tracking(octoDisplayTracking)
            .foregroundStyle(OctoColor.textPrimary)
            .fixedSize(horizontal: false, vertical: true)
            .modifier(TitlePlace(inset: font.ascender - font.capHeight))
            .frame(maxWidth: .infinity, alignment: .leading)
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
            .padding(.horizontal, 20)
            .padding(.top, 8)
            .padding(.bottom, 16)
            .accessibilityLabel(text)
            .accessibilityAddTraits(.isHeader)
            .onChange(of: text, initial: true) { _, now in top?.titleName = now }
            // Only a measured size is passed on: a title being built again keeps the last one.
            .onChange(of: drawn, initial: true) { _, now in if let now { top?.titleSize = now } }
    }
}

/// A page's big title: reports where its capitals start (`inset` below the view's top) while the
/// page is at rest, for the bar to name the page once the page has scrolled them to the line the
/// bar names it at, and fades the title out over the last 8 points before.
struct TitlePlace: ViewModifier {
    var inset: CGFloat = 0
    @Environment(PageTop.self) private var top: PageTop?

    func body(content: Content) -> some View {
        content
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(PageBar.space)).minY } action: { y in
                top?.titleSeen(inPage: y + inset)
            }
            .opacity(Double(top?.titleShown ?? 1))
            .onAppear { top?.titleShowings &+= 1 }
    }
}

/// The big title's report under its earlier name, for `bigTitle()`.
typealias TitleTopReport = TitlePlace

/// A section's title inside a page: 18 point Bold, in the theme's words.
struct SectionTitle: View {
    let text: String

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .font(.octoSection)
            .foregroundStyle(OctoColor.textPrimary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.horizontal, 20)
            .padding(.vertical, 10)
            .accessibilityAddTraits(.isHeader)
    }
}

/// How small a title's type must be for its widest unbreakable stretch to fit the line.
enum TitleFit {
    static func scale(_ text: String, size: CGFloat, weight: UIFont.Weight, tracking: CGFloat, width: CGFloat) -> CGFloat {
        guard width > 0, !text.isEmpty else { return 1 }
        // The whole title on one line, at any text size: it is set just small enough to fit.
        let one = text.replacingOccurrences(of: "\n", with: " ")
        return CGFloat(oneLineTitleScale(width: Double(width)) { share in
            let font = UIFont.systemFont(ofSize: size * share, weight: weight)
            return Double((one as NSString).size(withAttributes: [.font: font, .kern: tracking]).width)
        })
    }

    /// The widest stretch of the text a line may not break inside: a word, the part of one a line
    /// may end after (a hyphen's), or one character of a script written without spaces.
    static func widestStretch(_ text: String, font: UIFont, tracking: CGFloat) -> Double {
        let string = text as NSString
        let tokenizer = CFStringTokenizerCreate(nil, string as CFString, CFRange(location: 0, length: string.length),
                                                kCFStringTokenizerUnitLineBreak, nil)
        var widest = 0.0
        var kind = CFStringTokenizerAdvanceToNextToken(tokenizer)
        while kind != [] {
            let range = CFStringTokenizerGetCurrentTokenRange(tokenizer)
            let piece = string.substring(with: NSRange(location: range.location, length: range.length))
                .trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: "\u{200B}")))
            if !piece.isEmpty {
                let measured = (piece as NSString).size(withAttributes: [.font: font, .kern: tracking]).width
                widest = max(widest, Double(measured))
            }
            kind = CFStringTokenizerAdvanceToNextToken(tokenizer)
        }
        return widest
    }
}

extension View {
    /// A pushed page under the system bar: the bar's glass back button at its top left, the
    /// system's soft edge over whatever scrolls under the bar, and the page's name in the bar once
    /// the page has scrolled its big title's capitals to the status bar (on a page under artwork,
    /// to the bar's bottom). A page with `ownBack` has its title on the button's line: its
    /// `PageHeader` draws that line just above its own place, and the page's content starts where
    /// that puts the title's capitals on the button's middle. Other pages start under the status bar.
    func detailPage(ownBack: Bool = false) -> some View {
        modifier(PageBar(back: true, titleBesideBack: ownBack))
    }

    /// A tab's first page: no back button, the page starting under the status bar, and its name in
    /// the system bar once the page has scrolled its big title's capitals to the status bar.
    /// Without `showsBar` the bar stays hidden, for a page whose top never scrolls.
    func rootPage(showsBar: Bool = true) -> some View {
        modifier(PageBar(back: false, titleBesideBack: false, showsBar: showsBar))
    }

    /// Room under a page's content for the floating bar.
    func barClearance() -> some View {
        contentMargins(.bottom, ShellMeasures.clearance, for: .scrollContent)
    }
}

/// Space a page under artwork leaves at its top, clear of the bar's back button.
let detailTopGap: CGFloat = 56

/// What `PageBar` measures from the enclosing window and navigation bar.
struct BarProbeReading: Equatable {
    let windowTop: CGFloat
    let cornerTop: CGFloat
    let barHeight: CGFloat
    let barInSideColumn: Bool
    let backInBar: CGPoint
    let backMeasured: Bool

    var metrics: BarProbeMetrics {
        BarProbeMetrics(
            windowTop: Double(windowTop),
            cornerTop: Double(cornerTop),
            barHeight: Double(barHeight),
            barInSideColumn: barInSideColumn,
            backInBarX: Double(backInBar.x),
            backInBarY: Double(backInBar.y),
            backMeasured: backMeasured
        )
    }
}

/// In-memory per-window cache of the most recent live `BarFrameProbe` reading and measured back
/// button centers, keyed by live `UIWindow` identity so multi-window iPad and open/closed Duo
/// never cross-contaminate while pushed pages on the same window start with exact bar metrics on
/// frame 1.
@MainActor
private final class BarProbeCache {
    static let shared = BarProbeCache()

    private struct Entry {
        weak var window: UIWindow?
        var metrics: BarProbeMetrics?
        var measuredBacks: [Int: CGPoint]
    }

    private var entries: [ObjectIdentifier: Entry] = [:]

    func record(_ reading: BarProbeReading, for window: UIWindow) {
        prune()
        let key = ObjectIdentifier(window)
        let existing = entries[key]?.window === window ? entries[key] : nil
        var backs = existing?.measuredBacks ?? [:]
        let bucket = Int(reading.barHeight.rounded())
        if reading.backMeasured && bucket > 1 {
            backs[bucket] = reading.backInBar
        }
        var nextMetrics = existing?.metrics
        if reading.barHeight > 1 || reading.barInSideColumn {
            nextMetrics = reading.metrics
        } else if let prev = nextMetrics,
                  prev.barInSideColumn
                      || abs(Double(reading.windowTop) - prev.windowTop) > 0.5
                      || abs(Double(reading.cornerTop) - prev.cornerTop) > 0.5 {
            // Window insets or Duo side-column state changed while on a bar-hidden tab: drop stale metrics.
            nextMetrics = nil
        }
        entries[key] = Entry(window: window, metrics: nextMetrics, measuredBacks: backs)
    }

    func cachedBack(for window: UIWindow, barHeight: CGFloat) -> CGPoint? {
        let bucket = Int(barHeight.rounded())
        guard bucket > 1, let entry = entries[ObjectIdentifier(window)], entry.window === window else { return nil }
        return entry.measuredBacks[bucket]
    }

    func seedForActiveWindow() -> BarProbeMetrics? {
        prune()
        let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
        let activeScenes = scenes.filter { $0.activationState == .foregroundActive }
        let keyWindow = activeScenes.compactMap { $0.windows.first(where: \.isKeyWindow) }.first
            ?? scenes.compactMap { $0.windows.first(where: \.isKeyWindow) }.first
            ?? activeScenes.first?.windows.first
            ?? scenes.first?.windows.first
        guard let window = keyWindow,
              let entry = entries[ObjectIdentifier(window)],
              entry.window === window,
              let metrics = entry.metrics else { return nil }
        let bucket = Int(metrics.barHeight.rounded())
        if let back = entry.measuredBacks[bucket] {
            return BarProbeMetrics(
                windowTop: metrics.windowTop,
                cornerTop: metrics.cornerTop,
                barHeight: metrics.barHeight,
                barInSideColumn: metrics.barInSideColumn,
                backInBarX: Double(back.x),
                backInBarY: Double(back.y),
                backMeasured: true
            )
        }
        return metrics
    }

    private func prune() {
        entries = entries.filter { $0.value.window != nil }
    }
}

private struct PageAppliedTopKey: EnvironmentKey {
    static let defaultValue: CGFloat = 0
}

private struct PageSlotEpochKey: EnvironmentKey {
    static let defaultValue: Int = 0
}

extension EnvironmentValues {
    /// The exact `contentTop` value `PageBar` passed to `.safeAreaPadding` / `.offset` for this
    /// layout pass, so `PageHeader` never pairs an older geometry frame with a newer `top.contentTop`.
    var pageAppliedTop: CGFloat {
        get { self[PageAppliedTopKey.self] }
        set { self[PageAppliedTopKey.self] = newValue }
    }

    /// Monotonic invalidation counter advanced whenever `PageTop` discards a stored header slot,
    /// forcing SwiftUI `onGeometryChange` to re-report even when coordinates coalesce back to prior values.
    var pageSlotEpoch: Int {
        get { self[PageSlotEpochKey.self] }
        set { self[PageSlotEpochKey.self] = newValue }
    }
}

/// The page's whole extent on screen, and its own size.
struct PageFrame: Equatable {
    let screen: CGRect
    let size: CGSize
}

/// Where a page's top parts are, so its title line can sit on the system back button's middle
/// and the bar can name the page once it has scrolled its big title away. Places are read in
/// `PageBar`'s own coordinate space (so a push translation or tab-switch scale never distorts
/// them); how far the page has scrolled is read from its scroll view.
@MainActor
@Observable
final class PageTop {
    /// View-facing snapshot of `PageTopLayout`. High-frequency scratch fields (`scrolled`,
    /// `scrollInsetTop`, `headerSlotY`) stay `@ObservationIgnored` inside `layout` so scrolling at
    /// 120Hz never triggers `@Observable` invalidations on `PageBar` or its child views.
    private struct ObservedLayout: Equatable {
        let windowMeasured: Bool
        let status: Double
        let cornerTop: Double
        let barHeight: Double
        let barInSideColumn: Bool
        let backInBarX: Double
        let backInBarY: Double
        let headerGap: Double?
        let headerLeft: Double
        let slotEpoch: Int
        let headerHoldsHeight: Bool
        let lineHeight: Double?
        let lineInHeader: Double?
        let titleSize: Double?
        let waited: Bool
        let showsBackRoom: Bool
        let contentTop: Double
        let settled: Bool
        let nameLine: Double
        let barBottom: Double
        let topInset: Double
        let backY: Double

        init(_ layout: PageTopLayout) {
            self.windowMeasured = layout.windowMeasured
            self.status = layout.status
            self.cornerTop = layout.cornerTop
            self.barHeight = layout.barHeight
            self.barInSideColumn = layout.barInSideColumn
            self.backInBarX = layout.backInBarX
            self.backInBarY = layout.backInBarY
            self.headerGap = layout.headerGap
            self.headerLeft = layout.headerLeft
            self.slotEpoch = layout.slotEpoch
            self.headerHoldsHeight = layout.headerHoldsHeight
            self.lineHeight = layout.lineHeight
            self.lineInHeader = layout.lineInHeader
            self.titleSize = layout.titleSize
            self.waited = layout.waited
            self.showsBackRoom = layout.showsBackRoom
            self.contentTop = layout.contentTop
            self.settled = layout.settled
            self.nameLine = layout.nameLine
            self.barBottom = layout.barBottom
            self.topInset = layout.topInset
            self.backY = layout.backY
        }
    }

    @ObservationIgnored private var layout: PageTopLayout
    private var observed: ObservedLayout
    /// The page's whole extent on screen (kept for `FirstRowMark` and `PageBarReadout`).
    var page: PageFrame?
    /// The page's name for the bar: its own, from `inlineTitle`, else its big title's.
    var name: String?
    var titleName: String?
    /// Where the big title's capitals start in the page at rest.
    var titleRest: CGFloat? { didSet { updateGone() } }
    /// The page has scrolled its big title away, and how much of the title still shows.
    private(set) var gone = false
    private(set) var titleShown: CGFloat = 1
    /// Counts the big title's appearances, so the page's scroll view is looked for again when a
    /// page swaps it.
    var titleShowings = 0
    #if DEBUG
    /// Where the button's room is drawn on screen, how many times the content's top moved while
    /// the page showed, and what moved last (readout).
    var roomOnScreen: CGPoint?
    var moves = 0
    var lastMove = ""
    #endif

    init(back: Bool, titleBesideBack: Bool) {
        var initial = PageTopLayout(hasBack: back, titleBesideBack: titleBesideBack)
        if back && titleBesideBack, let cached = BarProbeCache.shared.seedForActiveWindow() {
            initial.seed(from: cached)
        }
        self.layout = initial
        self.observed = ObservedLayout(initial)
    }

    private func syncObserved() {
        let next = ObservedLayout(layout)
        if next != observed { observed = next }
    }

    var hasBack: Bool { layout.hasBack }
    var titleBesideBack: Bool { layout.titleBesideBack }
    var windowMeasured: Bool { observed.windowMeasured }
    var status: CGFloat { CGFloat(observed.status) }
    var cornerTop: CGFloat { CGFloat(observed.cornerTop) }
    var barHeight: CGFloat { CGFloat(observed.barHeight) }
    var barInSideColumn: Bool { observed.barInSideColumn }
    var backInBar: CGPoint { CGPoint(x: observed.backInBarX, y: observed.backInBarY) }
    var headerGap: CGFloat? { observed.headerGap.map { CGFloat($0) } }
    var headerLeft: CGFloat { CGFloat(observed.headerLeft) }
    var slotEpoch: Int { observed.slotEpoch }
    var headerHoldsHeight: Bool {
        get { observed.headerHoldsHeight }
        set {
            guard layout.headerHoldsHeight != newValue else { return }
            layout.headerHoldsHeight = newValue
            syncObserved()
        }
    }
    var lineHeight: CGFloat? {
        get { observed.lineHeight.map { CGFloat($0) } }
        set {
            let next = newValue.map { Double($0) }
            guard layout.lineHeight != next else { return }
            layout.lineHeight = next
            syncObserved()
        }
    }
    var lineInHeader: CGFloat? {
        get { observed.lineInHeader.map { CGFloat($0) } }
        set {
            let next = newValue.map { Double($0) }
            guard layout.lineInHeader != next else { return }
            layout.lineInHeader = next
            syncObserved()
        }
    }
    var titleSize: CGFloat? {
        get { observed.titleSize.map { CGFloat($0) } }
        set {
            let next = newValue.map { Double($0) }
            guard layout.titleSize != next else { return }
            layout.titleSize = next
            syncObserved()
        }
    }
    var scrolled: CGFloat { CGFloat(layout.scrolled) }
    var waited: Bool {
        get { observed.waited }
        set {
            guard layout.waited != newValue else { return }
            layout.waited = newValue
            syncObserved()
        }
    }

    /// Applies a fresh window/bar reading, invalidating `headerGap` when the bar's visibility or
    /// mode changes while at rest.
    func apply(_ reading: BarProbeReading) {
        layout.apply(reading.metrics)
        syncObserved()
        updateGone()
    }

    /// Records the header slot measured in `PageBar`'s own coordinate space alongside the exact
    /// `appliedTop` value `PageBar` passed down for that layout pass.
    func recordHeaderSlot(minY: CGFloat, leading: CGFloat?, appliedTop: CGFloat) {
        layout.recordHeaderSlot(
            minY: Double(minY),
            leading: leading.map { Double($0) },
            appliedTop: Double(appliedTop)
        )
        syncObserved()
        updateGone()
    }

    /// Updates how far the page has scrolled and the scroll view's top adjusted content inset.
    func updateScroll(offset: CGFloat, insetTop: CGFloat?) {
        let nextOffset = Double(offset)
        let nextInset = insetTop.map { Double($0) }
        guard nextOffset != layout.scrolled || nextInset != layout.scrollInsetTop else { return }
        layout.updateScroll(offset: nextOffset, insetTop: nextInset)
        syncObserved()
        updateGone()
    }

    /// Resets scroll-container-dependent measurements when a page swaps between distinct scroll
    /// containers (such as `ScrollView` <-> `LibraryList` in `FavoritesView`).
    func resetScrollContainer() {
        layout.resetScrollContainer()
        syncObserved()
        updateGone()
    }

    /// True while a horizontal top navigation bar holds the back button beside this page's title.
    var showsBackRoom: Bool { observed.showsBackRoom }

    /// A height read on screen, in the page's own points (used by `FirstRowMark`).
    func own(_ y: CGFloat) -> CGFloat {
        guard let page, page.screen.height > 0, page.size.height > 0 else { return y }
        return (y - page.screen.minY) * page.size.height / page.screen.height
    }

    /// The system back button's middle inside the window.
    var back: CGPoint { CGPoint(x: observed.backInBarX, y: observed.backY) }

    /// The system bar's bottom.
    var barBottom: CGFloat { CGFloat(observed.barBottom) }

    /// Top inset when no title sits beside a top-bar back button (respects Duo vertical corner adaptation).
    var topInset: CGFloat { CGFloat(observed.topInset) }

    /// Where the page's scrolling content starts.
    var contentTop: CGFloat { CGFloat(observed.contentTop) }

    /// Whether the page can be shown where it belongs.
    var settled: Bool { observed.settled }

    /// The line the big title's capitals reach when the bar names the page.
    var nameLine: CGFloat { CGFloat(observed.nameLine) }

    /// What the bar's title shows: the page's name once the big title has gone, and nothing
    /// before, since a named bar softens everything under it, line one too.
    var barTitle: String { gone ? (name ?? titleName ?? "") : "" }

    /// The largest big title whose capitals, on the button's middle, stay 4 points under the
    /// status bar.
    var titleRoom: CGFloat? {
        guard windowMeasured, showsBackRoom else { return nil }
        let halfCap = back.y - status - 4
        guard halfCap > 8 else { return nil }
        let capShare = UIFont.systemFont(ofSize: 100, weight: .black).capHeight / 100
        return 2 * halfCap / capShare
    }

    /// The big title read in `PageBar`'s coordinate space: kept as its place at rest while the
    /// page has not scrolled (a list may stop reporting its rows while it scrolls).
    func titleSeen(inPage y: CGFloat) {
        guard scrolled.magnitude < 0.5 else { return }
        if titleRest != y { titleRest = y }
    }

    #if DEBUG
    /// The things the content's top follows (readout).
    var inputs: String {
        func text(_ value: CGFloat?) -> String { value.map { String(format: "%.1f", $0) } ?? "-" }
        return "gap \(text(headerGap)) line \(text(lineInHeader))/\(text(lineHeight)) status \(text(status)) back \(text(back.y))"
    }
    #endif

    private func updateGone() {
        guard let titleRest else {
            if gone { gone = false }
            if titleShown != 1 { titleShown = 1 }
            return
        }
        // The fade takes the last 8 points, or the whole way when the title starts nearer.
        let fade = min(8, max(0, titleRest - nameLine))
        let left = titleRest - scrolled - nameLine
        let nowGone = left < 0
        let nowShown: CGFloat = left >= fade ? 1 : (fade > 0 ? max(0, left / fade) : 0)
        if nowGone != gone { gone = nowGone }
        if nowShown != titleShown { titleShown = nowShown }
    }
}

/// A page under the system bar: the bar holds the native back button on a pushed page and the
/// page's name once the page has scrolled its big title away; the page runs under the bar, where
/// the system softens whatever scrolls there. The page waits unseen until it can be drawn where
/// it belongs (a fraction of a second at most), and once shown it stays shown.
struct PageBar: ViewModifier {
    nonisolated static let space = "pageBar"

    let back: Bool
    var showsBar = true
    @State private var top: PageTop
    @State private var shown = false
    @Environment(\.tabReselect) private var reselect
    @Environment(\.tabID) private var tabID
    #if DEBUG
    @State private var movedFrom = ""
    /// The content's top when the page settled, to count later moves against.
    @State private var settledTop: CGFloat?
    #endif

    init(back: Bool, titleBesideBack: Bool, showsBar: Bool = true) {
        self.back = back
        self.showsBar = showsBar
        _top = State(initialValue: PageTop(back: back, titleBesideBack: titleBesideBack))
    }

    func body(content: Content) -> some View {
        let appliedContentTop = top.contentTop
        content
            .environment(top)
            .environment(\.pageAppliedTop, appliedContentTop)
            .environment(\.pageSlotEpoch, top.slotEpoch)
            // While the title shares the button's line it sits where the band would soften it.
            .scrollEdgeEffectStyle(.soft, for: .top)
            .scrollEdgeEffectHidden(top.showsBackRoom && !top.gone, for: .top)
            .safeAreaPadding(.top, max(0, appliedContentTop))
            // A start above the screen's top is reached by moving the page up, the page made as
            // much taller so it still reaches the screen's bottom.
            .padding(.bottom, min(0, appliedContentTop))
            .offset(y: min(0, appliedContentTop))
            .coordinateSpace(.named(PageBar.space))
            .ignoresSafeArea(.container, edges: .top)
            .opacity(shown || top.settled ? 1 : 0)
            .background {
                // The page's whole extent on screen: a leaf that fills the screen, moved by a push
                // and scaled by a tab switch with the page.
                Color.clear
                    .onGeometryChange(for: PageFrame.self) { PageFrame(screen: $0.frame(in: .global), size: $0.size) } action: { frame in
                        top.page = frame
                    }
                    .ignoresSafeArea()
            }
            .background {
                BarFrameProbe(showings: top.titleShowings, needsBack: top.hasBack && top.titleBesideBack, reselect: reselect, tabID: tabID) { reading in
                    top.apply(reading)
                } scrolled: { offset, insetTop in
                    top.updateScroll(offset: offset, insetTop: insetTop)
                } containerChanged: {
                    top.resetScrollContainer()
                }
            }
            #if DEBUG
            .overlay(alignment: .bottom) { if PageBarReadout.shown.on { PageBarReadout(top: top) } }
            #endif
            .navigationTitle(top.barTitle)
            .toolbarTitleDisplayMode(.inline)
            .toolbar(showsBar ? .visible : .hidden, for: .navigationBar)
            .onChange(of: top.settled, initial: true) { _, settled in if settled { shown = true } }
            #if DEBUG
            .onChange(of: top.contentTop) { _, now in
                guard let settledTop, now != settledTop else { return }
                top.moves += 1
                top.lastMove = "\(movedFrom) -> \(top.inputs)"
                self.settledTop = now
                movedFrom = top.inputs
            }
            .onChange(of: top.settled, initial: true) { _, settled in
                guard settled, settledTop == nil else { return }
                settledTop = top.contentTop
                movedFrom = top.inputs
            }
            #endif
            .task {
                try? await Task.sleep(for: .milliseconds(300))
                guard !Task.isCancelled else { return }
                if !top.settled { top.waited = true }
            }
    }
}

/// Makes the navigation controller's own view transparent, so a native interactive pop that
/// springs the page off the edge shows the backdrop behind the stack instead of a dark seam.
struct NavigationBackdrop: UIViewRepresentable {
    func makeUIView(context: Context) -> ProbeView { ProbeView() }

    func updateUIView(_ view: ProbeView, context: Context) { view.apply() }

    final class ProbeView: UIView {
        override func didMoveToWindow() {
            super.didMoveToWindow()
            apply()
        }

        func apply() {
            guard window != nil else { return }
            var next: UIResponder? = self
            while let responder = next {
                if let navigation = responder as? UINavigationController {
                    if navigation.view.backgroundColor != .clear { navigation.view.backgroundColor = .clear }
                    if navigation.view.isOpaque { navigation.view.isOpaque = false }
                    return
                }
                next = responder.next
            }
        }
    }
}

/// Reads the enclosing window's top safe area, corner adaptation, and navigation bar geometry
/// dynamically (adapting across iPhone, iPad, and iPhone Duo's vertical side column), watches the
/// page's scroll view, and handles active-tab reselect scroll-to-top.
private struct BarFrameProbe: UIViewRepresentable {
    /// The big title's appearances: a new one may come with a new scroll view.
    var showings = 0
    /// Whether this page needs a native top-bar back button measurement (`detailPage(ownBack: true)`).
    var needsBack = false
    /// A tap on the tab already in use, and the tab this page belongs to.
    var reselect: TabReselect?
    var tabID: AppTab = .home
    let report: (BarProbeReading) -> Void
    let scrolled: (CGFloat, CGFloat?) -> Void
    let containerChanged: () -> Void

    func makeUIView(context: Context) -> ProbeView {
        let view = ProbeView(report: report, scrolled: scrolled, containerChanged: containerChanged)
        view.needsBack = needsBack
        view.lastReselect = reselect?.count ?? 0
        return view
    }

    func updateUIView(_ view: ProbeView, context: Context) {
        view.report = report
        view.scrolled = scrolled
        view.containerChanged = containerChanged
        view.needsBack = needsBack
        view.measure()
        if let reselect, reselect.count != view.lastReselect {
            view.lastReselect = reselect.count
            if reselect.tab == tabID {
                view.scrollToTop()
            }
        }
        if view.showings != showings {
            view.showings = showings
            // The new scroll view joins the window after this update.
            DispatchQueue.main.async { view.measure() }
        }
    }

    final class ProbeView: UIView {
        var report: (BarProbeReading) -> Void
        var scrolled: (CGFloat, CGFloat?) -> Void
        var containerChanged: () -> Void
        var showings = 0
        var needsBack = false
        var lastReselect = 0
        private var last: BarProbeReading?
        private var lastScrollOffset: CGFloat?
        private var lastScrollInset: CGFloat?
        private var pendingContainerSwap = false
        private weak var scroll: UIScrollView?
        private var watch: NSKeyValueObservation?
        private var insetWatch: NSKeyValueObservation?
        private weak var observedBar: UINavigationBar?
        private var barHiddenWatch: NSKeyValueObservation?
        private var barBoundsWatch: NSKeyValueObservation?
        private var barTraitRegistration: (any UITraitChangeRegistration)?
        private var backRetries = 0
        private var backRetryPending = false

        init(
            report: @escaping (BarProbeReading) -> Void,
            scrolled: @escaping (CGFloat, CGFloat?) -> Void,
            containerChanged: @escaping () -> Void
        ) {
            self.report = report
            self.scrolled = scrolled
            self.containerChanged = containerChanged
            super.init(frame: .zero)
            isUserInteractionEnabled = false
            if #available(iOS 27.1, *) {
                barTraitRegistration = registerForTraitChanges(UITraitCollection.systemTraitsAffectingVerticalBarEdge) { (view: ProbeView, _: UITraitCollection) in
                    view.measure()
                }
            }
        }

        required init?(coder: NSCoder) { nil }

        override func didMoveToWindow() {
            super.didMoveToWindow()
            if window == nil {
                barHiddenWatch = nil
                barBoundsWatch = nil
                observedBar = nil
                watch = nil
                insetWatch = nil
                scroll = nil
                pendingContainerSwap = false
                backRetries = 0
                backRetryPending = false
                return
            }
            measure()
            DispatchQueue.main.async { [weak self] in self?.measure() }
        }

        override func layoutSubviews() {
            super.layoutSubviews()
            measure()
        }

        override func safeAreaInsetsDidChange() {
            super.safeAreaInsetsDidChange()
            measure()
        }

        private func observeBar(_ bar: UINavigationBar) {
            guard bar !== observedBar else { return }
            observedBar = bar
            backRetries = 0
            barHiddenWatch = bar.observe(\.isHidden, options: [.new]) { [weak self] _, _ in
                MainActor.assumeIsolated { self?.measure() }
            }
            barBoundsWatch = bar.observe(\.bounds, options: [.new]) { [weak self] _, _ in
                MainActor.assumeIsolated { self?.measure() }
            }
        }

        func measure() {
            guard let window else { return }
            let barInSideColumn: Bool
            if #available(iOS 27.1, *) {
                barInSideColumn = traitCollection.verticalBarEdge != .unspecified
            } else {
                barInSideColumn = false
            }
            let cornerTop = window.edgeInsets(for: .safeArea(cornerAdaptation: .vertical)).top
            var next: UIResponder? = self
            while let responder = next {
                if let controller = responder as? UIViewController, let bar = controller.navigationController?.navigationBar {
                    observeBar(bar)
                    let barHeight: CGFloat = (!bar.isHidden && !barInSideColumn && bar.bounds.height > 1) ? bar.bounds.height : 0
                    let (rawBack, measuredBack) = Self.backCenter(in: bar)
                    let backPoint: CGPoint
                    if measuredBack {
                        backPoint = rawBack
                    } else if let cachedBack = BarProbeCache.shared.cachedBack(for: window, barHeight: barHeight) {
                        backPoint = cachedBack
                    } else {
                        backPoint = rawBack
                    }
                    let reading = BarProbeReading(
                        windowTop: window.safeAreaInsets.top,
                        cornerTop: cornerTop,
                        barHeight: barHeight,
                        barInSideColumn: barInSideColumn,
                        backInBar: backPoint,
                        backMeasured: measuredBack
                    )
                    BarProbeCache.shared.record(reading, for: window)
                    follow(pageScroll(in: controller.view))
                    if measuredBack || barHeight <= 1 {
                        backRetries = 0
                    } else if needsBack && !backRetryPending && backRetries < 6 {
                        backRetryPending = true
                        backRetries += 1
                        DispatchQueue.main.asyncAfter(deadline: .now() + .milliseconds(50)) { [weak self] in
                            guard let self else { return }
                            self.backRetryPending = false
                            self.measure()
                        }
                    }
                    guard reading != last else { return }
                    last = reading
                    let report = report
                    DispatchQueue.main.async { report(reading) }
                    return
                }
                next = responder.next
            }
        }

        private static func backCenter(in bar: UINavigationBar) -> (point: CGPoint, measured: Bool) {
            let fallback = CGPoint(x: 38, y: 21.7)
            guard !bar.isHidden, bar.bounds.width > 0, bar.bounds.height > 1 else { return (fallback, false) }
            let isRTL = bar.effectiveUserInterfaceLayoutDirection == .rightToLeft
            var best: (lead: CGFloat, center: CGPoint)?
            var queue: [UIView] = bar.subviews
            while !queue.isEmpty {
                let view = queue.removeFirst()
                guard !view.isHidden, view.alpha > 0.01 else { continue }
                if let control = view as? UIControl, control.bounds.width >= 20, control.bounds.width <= 80, control.bounds.height >= 20 {
                    let frame = control.convert(control.bounds, to: bar)
                    let lead = isRTL ? bar.bounds.width - frame.midX : frame.midX
                    if lead > 0, lead < bar.bounds.width * 0.45 {
                        if best == nil || lead < best!.lead {
                            best = (lead, CGPoint(x: lead, y: frame.midY))
                        }
                    }
                }
                queue.append(contentsOf: view.subviews)
            }
            if let best { return (best.center, true) }
            return (fallback, false)
        }

        /// The page's own scroll view: the first one that scrolls up and down and is at least half
        /// as tall as the page (a shelf of covers scrolls sideways).
        private func pageScroll(in root: UIView?) -> UIScrollView? {
            guard let root else { return nil }
            var queue: [UIView] = [root]
            while !queue.isEmpty {
                let view = queue.removeFirst()
                if let found = view as? UIScrollView, found.bounds.height >= root.bounds.height / 2,
                   found.contentSize.width <= found.bounds.width + 1 {
                    return found
                }
                queue.append(contentsOf: view.subviews)
            }
            return nil
        }

        /// Scrolls the page back to its top, as a second tap on the tab does on iOS.
        func scrollToTop() {
            guard let scroll else { return }
            scroll.setContentOffset(CGPoint(x: 0, y: -scroll.adjustedContentInset.top), animated: true)
        }

        /// Reports scroll offset and top adjusted content inset asynchronously so SwiftUI
        /// `@Observable` state is never mutated synchronously inside `updateUIView`/`layoutSubviews`.
        private func emitScroll(_ offset: CGFloat, insetTop: CGFloat?) {
            guard offset != lastScrollOffset || insetTop != lastScrollInset else { return }
            lastScrollOffset = offset
            lastScrollInset = insetTop
            let scrolled = scrolled
            DispatchQueue.main.async { scrolled(offset, insetTop) }
        }

        private func syncScroll(_ view: UIScrollView) {
            let insetTop = view.adjustedContentInset.top
            emitScroll(view.contentOffset.y + insetTop, insetTop: insetTop)
        }

        /// Watches a page's scroll view, reporting how far it has scrolled from its top and its
        /// current top adjusted content inset; one that is gone, or no longer in the window, is
        /// let go.
        private func follow(_ found: UIScrollView?) {
            guard let found else {
                if let existing = scroll, existing.window != nil {
                    syncScroll(existing)
                    return
                }
                if scroll != nil || watch != nil || insetWatch != nil {
                    scroll = nil
                    watch = nil
                    insetWatch = nil
                    pendingContainerSwap = true
                    emitScroll(0, insetTop: nil)
                }
                return
            }
            if found === scroll && scroll?.window != nil {
                // Re-read adjustedContentInset on layout/safe-area passes since UIKit does not
                // guarantee KVO delivery for adjustedContentInset.
                syncScroll(found)
                return
            }
            let swapped = pendingContainerSwap
                || (scroll != nil && scroll !== found)
                || (scroll == nil && (watch != nil || insetWatch != nil))
            pendingContainerSwap = false
            scroll = found
            if swapped {
                lastScrollOffset = nil
                lastScrollInset = nil
                let containerChanged = containerChanged
                DispatchQueue.main.async { containerChanged() }
            }
            watch = found.observe(\.contentOffset, options: [.initial, .new]) { [weak self] view, _ in
                MainActor.assumeIsolated { self?.syncScroll(view) }
            }
            insetWatch = found.observe(\.adjustedContentInset, options: [.initial, .new]) { [weak self] view, _ in
                MainActor.assumeIsolated { self?.syncScroll(view) }
            }
        }
    }
}
