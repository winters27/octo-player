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
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .global).minY } action: { y in
                top?.titleSeen(onScreen: y + inset)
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
}

/// The page's whole extent on screen, and its own size.
struct PageFrame: Equatable {
    let screen: CGRect
    let size: CGSize
}

/// Where a page's top parts are, so its title line can sit on the system back button's middle
/// and the bar can name the page once it has scrolled its big title away. Places are read on
/// screen and turned into the page's own points with a clear leaf that fills the screen (a tab
/// switch scales a whole tab, and a push moves the page); how far the page has scrolled is read
/// from its scroll view.
@MainActor
@Observable
final class PageTop {
    /// Whether the page has a back button, and whether its title line sits beside it.
    let hasBack: Bool
    let titleBesideBack: Bool
    /// True once the enclosing window has reported its safe area (which may legitimately be 0 on
    /// open Duo, landscape iPhone or iPad multitasking windows).
    var windowMeasured = false
    /// The window's top safe area (0 on open Duo and landscape iPhone).
    var status: CGFloat = 0
    /// Vertical corner adaptation inset on iOS 26+ (16 pt on open Duo when status == 0).
    var cornerTop: CGFloat = 0
    /// Measured top navigation bar height, or 0 when hidden or relocated into a Duo side column.
    var barHeight: CGFloat = 0
    /// True while the system moved navigation chrome into a vertical side column (iOS 27.1+ Duo).
    var barInSideColumn = false
    /// Leading-edge-relative center of the native back button inside the top navigation bar.
    var backInBar = CGPoint(x: 38, y: 21.7)
    /// The page's whole extent on screen.
    var page: PageFrame? { didSet { measureGap() } }
    /// Where the page's layout puts its `PageHeader` on screen, paired with the `contentTop` that
    /// produced that placement so `headerGap` never latches across a bar-mode transition.
    var headerSlot: CGFloat? { didSet { measureGap() } }
    var headerSlotTop: CGFloat?
    var headerGap: CGFloat?
    /// The header's leading edge in the page (a list or centered readable column may inset it).
    var headerLeft: CGFloat = 0
    /// Whether the header keeps its line's height (in a list whose rows clip what overflows them).
    var headerHoldsHeight = false
    /// The title line's height, and the middle of the title's capitals below the line's top.
    var lineHeight: CGFloat?
    var lineInHeader: CGFloat?
    /// The page's name for the bar: its own, from `inlineTitle`, else its big title's.
    var name: String?
    var titleName: String?
    /// The size the big title is drawn at, once its width is known.
    var titleSize: CGFloat?
    /// How far the page has scrolled from its top.
    var scrolled: CGFloat = 0 {
        didSet {
            measureGap()
            updateGone()
        }
    }
    /// Where the big title's capitals start in the page at rest.
    var titleRest: CGFloat? { didSet { updateGone() } }
    /// The page has scrolled its big title away, and how much of the title still shows.
    private(set) var gone = false
    private(set) var titleShown: CGFloat = 1
    /// Counts the big title's appearances, so the page's scroll view is looked for again when a
    /// page swaps it.
    var titleShowings = 0
    /// The page showed before it was measured, after waiting too long.
    var waited = false
    #if DEBUG
    /// Where the button's room is drawn on screen, how many times the content's top moved while
    /// the page showed, and what moved last (readout).
    var roomOnScreen: CGPoint?
    var moves = 0
    var lastMove = ""
    #endif

    init(back: Bool, titleBesideBack: Bool) {
        self.hasBack = back
        self.titleBesideBack = titleBesideBack
    }

    /// Applies a fresh window/bar reading, invalidating `headerGap` when the bar's visibility or
    /// mode changes while at rest.
    func apply(_ reading: BarProbeReading) {
        let barModeChanged = abs(reading.barHeight - barHeight) > 0.5
            || reading.barInSideColumn != barInSideColumn
        let statusChanged = abs(reading.windowTop - status) > 0.5
        status = reading.windowTop
        cornerTop = reading.cornerTop
        barHeight = reading.barHeight
        barInSideColumn = reading.barInSideColumn
        backInBar = reading.backInBar
        windowMeasured = true
        if barModeChanged || (statusChanged && scrolled.magnitude < 0.5) {
            headerGap = nil
            headerSlot = nil
            headerSlotTop = nil
        }
        measureGap()
        updateGone()
    }

    /// True while a horizontal top navigation bar holds the back button beside this page's title.
    /// False on open Duo when the bar moves into the vertical side column (`barInSideColumn`),
    /// when the top bar has zero height, or when the header is inset clear of the back button.
    var showsBackRoom: Bool {
        hasBack && titleBesideBack && !barInSideColumn && barHeight > 1 && headerLeft < backInBar.x + 22
    }

    /// A height read on screen, in the page's own points.
    func own(_ y: CGFloat) -> CGFloat {
        guard let page, page.screen.height > 0, page.size.height > 0 else { return y }
        return (y - page.screen.minY) * page.size.height / page.screen.height
    }

    /// A leading edge read on screen, in the page's own points (RTL-aware).
    func ownLeading(_ rect: CGRect, isRTL: Bool) -> CGFloat {
        guard let page, page.screen.width > 0, page.size.width > 0 else { return isRTL ? 0 : rect.minX }
        let delta = isRTL ? (page.screen.maxX - rect.maxX) : (rect.minX - page.screen.minX)
        return delta * page.size.width / page.screen.width
    }

    /// The system back button's middle inside the window.
    var back: CGPoint { CGPoint(x: backInBar.x, y: status + backInBar.y) }

    /// The system bar's bottom.
    var barBottom: CGFloat { status + barHeight }

    /// Top inset when no title sits beside a top-bar back button (respects Duo vertical corner adaptation).
    var topInset: CGFloat { max(status, cornerTop) }

    /// Where the page's scrolling content starts. A page whose title shares the top back button's
    /// line draws that line just above its header's place (or, holding the line's height, at its
    /// place), so its content starts where that puts the title's capitals on the button's middle
    /// (until measured, 8 under the bar). Other pages (and open Duo side-column pages) start cleanly
    /// below the status bar / corner adaptation inset.
    var contentTop: CGFloat {
        guard showsBackRoom else { return topInset }
        guard let headerGap, let lineInHeader, headerHoldsHeight || lineHeight != nil else { return barBottom + 8 }
        return back.y - lineInHeader + (headerHoldsHeight ? 0 : lineHeight ?? 0) - headerGap
    }

    /// Whether the page can be shown where it belongs. When pushing an `ownBack` page from a
    /// bar-hidden root (such as Search), waits until the navigation bar unhides (or the side
    /// column is active) before settling so the title never flashes behind the back button.
    var settled: Bool {
        if waited { return true }
        guard windowMeasured else { return false }
        if hasBack && titleBesideBack && !barInSideColumn && barHeight <= 1 {
            return false
        }
        return !showsBackRoom
            || (headerGap != nil && lineInHeader != nil
                && (headerHoldsHeight || lineHeight != nil) && titleSize != nil)
    }

    /// The line the big title's capitals reach when the bar names the page: the top inset, or on
    /// a page under artwork with a horizontal top bar, the bar's bottom so the title never passes
    /// beside the back button.
    var nameLine: CGFloat {
        hasBack && !showsBackRoom && !barInSideColumn && barHeight > 1 ? barBottom : topInset
    }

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

    /// The big title read on screen: kept as its place at rest while the page has not scrolled
    /// (a list may stop reporting its rows while it scrolls).
    func titleSeen(onScreen y: CGFloat) {
        guard scrolled.magnitude < 0.5 else { return }
        let rest = own(y)
        if titleRest != rest { titleRest = rest }
    }

    #if DEBUG
    /// The things the content's top follows (readout).
    var inputs: String {
        func text(_ value: CGFloat?) -> String { value.map { String(format: "%.1f", $0) } ?? "-" }
        return "gap \(text(headerGap)) line \(text(lineInHeader))/\(text(lineHeight)) status \(text(status)) back \(text(back.y))"
    }
    #endif

    /// Takes the header's gap once the header has laid out at rest under `barBottom + 8`.
    private func measureGap() {
        guard headerGap == nil, windowMeasured, showsBackRoom,
              scrolled.magnitude < 0.5, let headerSlot, let headerSlotTop, page != nil,
              abs(headerSlotTop - (barBottom + 8)) < 0.5 else { return }
        headerGap = own(headerSlot) - (barBottom + 8)
    }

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
private struct PageBar: ViewModifier {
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
        content
            .environment(top)
            // While the title shares the button's line it sits where the band would soften it.
            .scrollEdgeEffectStyle(.soft, for: .top)
            .scrollEdgeEffectHidden(top.showsBackRoom && !top.gone, for: .top)
            .safeAreaPadding(.top, max(0, top.contentTop))
            // A start above the screen's top is reached by moving the page up, the page made as
            // much taller so it still reaches the screen's bottom.
            .padding(.bottom, min(0, top.contentTop))
            .offset(y: min(0, top.contentTop))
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
                } scrolled: { offset in
                    if top.scrolled != offset { top.scrolled = offset }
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
    let scrolled: (CGFloat) -> Void

    func makeUIView(context: Context) -> ProbeView {
        let view = ProbeView(report: report, scrolled: scrolled)
        view.needsBack = needsBack
        view.lastReselect = reselect?.count ?? 0
        return view
    }

    func updateUIView(_ view: ProbeView, context: Context) {
        view.report = report
        view.scrolled = scrolled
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
        var scrolled: (CGFloat) -> Void
        var showings = 0
        var needsBack = false
        var lastReselect = 0
        private var last: BarProbeReading?
        private weak var scroll: UIScrollView?
        private var watch: NSKeyValueObservation?
        private weak var observedBar: UINavigationBar?
        private var barHiddenWatch: NSKeyValueObservation?
        private var barBoundsWatch: NSKeyValueObservation?
        private var barTraitRegistration: (any UITraitChangeRegistration)?
        private var backRetries = 0
        private var backRetryPending = false

        init(report: @escaping (BarProbeReading) -> Void, scrolled: @escaping (CGFloat) -> Void) {
            self.report = report
            self.scrolled = scrolled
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
                    let (backPoint, measuredBack) = Self.backCenter(in: bar)
                    let reading = BarProbeReading(
                        windowTop: window.safeAreaInsets.top,
                        cornerTop: cornerTop,
                        barHeight: barHeight,
                        barInSideColumn: barInSideColumn,
                        backInBar: backPoint
                    )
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

        /// Watches a page's scroll view, reporting how far it has scrolled from its top; one that
        /// is gone, or no longer in the window, is let go.
        private func follow(_ found: UIScrollView?) {
            guard let found else {
                if scroll != nil || watch != nil {
                    scroll = nil
                    watch = nil
                    scrolled(0)
                }
                return
            }
            guard found !== scroll || scroll?.window == nil else { return }
            scroll = found
            watch = found.observe(\.contentOffset, options: [.initial, .new]) { [weak self] view, _ in
                MainActor.assumeIsolated {
                    self?.scrolled(view.contentOffset.y + view.adjustedContentInset.top)
                }
            }
        }
    }
}
