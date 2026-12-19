import OctoKit
import SwiftUI
import UIKit

/// The top a page whose title sits on the back button's line leaves above that line.
let pageTopGap: CGFloat = 8

/// Line one of a page: on a pushed page the room the bar's back button sits over, then the big
/// title, alone on its line, the button on the middle of the title's capitals. `count`, when
/// given, follows the title in muted words only while both fit on the line; otherwise the title
/// stands alone. On a pushed page the header takes no height: its line sits just above its place.
struct PageHeader: View {
    let title: String
    var count: String?
    var back = true
    /// Keeps the line's height, for a list whose rows clip what overflows them (an inset-grouped
    /// one): the page then starts high enough for the line to sit on the button.
    var holdsHeight = false
    @Environment(PageTop.self) private var top: PageTop?
    @Environment(\.pageAppliedTop) private var appliedTop
    @Environment(\.pageSlotEpoch) private var slotEpoch
    @Environment(\.layoutDirection) private var layoutDirection
    @State private var width: CGFloat = 0
    @ScaledMetric(relativeTo: .largeTitle) private var size: CGFloat = 32

    init(_ title: String, count: String? = nil, back: Bool = true, holdsHeight: Bool = false) {
        self.title = title
        self.count = count
        self.back = back
        self.holdsHeight = holdsHeight
    }

    /// True when the native top-bar back button shares this header's line (false when the bar
    /// moved into Duo's vertical side column or when the header is inset clear of the button).
    private var showsBack: Bool {
        back && (top?.showsBackRoom ?? false)
    }

    var body: some View {
        let isRTL = layoutDirection == .rightToLeft
        let currentAppliedTop = appliedTop
        let currentSlotEpoch = slotEpoch
        // On a pushed page with a horizontal top bar the header takes no height: its line is drawn
        // just above its place, and the page starts where that puts the title on the button's middle.
        VStack(alignment: .leading, spacing: 0) {
            Color.clear
                .frame(height: 0)
                .onGeometryChange(for: LocalHeaderSlot.self) { proxy in
                    let frame = proxy.frame(in: .named(PageBar.space))
                    let bounds = proxy.bounds(of: .named(PageBar.space))
                    return LocalHeaderSlot(
                        minY: frame.minY,
                        leading: bounds.map { isRTL ? max(0, $0.width - frame.maxX) : max(0, frame.minX) },
                        appliedTop: currentAppliedTop,
                        slotEpoch: currentSlotEpoch
                    )
                } action: { slot in
                    top?.recordHeaderSlot(minY: slot.minY, leading: slot.leading, appliedTop: slot.appliedTop)
                }
            if showsBack && !holdsHeight {
                line
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { top?.lineHeight = $0 }
                    .padding(.top, -(top?.lineHeight ?? 0))
            } else {
                line
            }
        }
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .onChange(of: holdsHeight, initial: true) { _, holds in top?.headerHoldsHeight = holds }
    }

    private var line: some View {
        let halfCap = capHeight / 2
        return HStack(alignment: .pageTitleLine, spacing: 0) {
            if showsBack {
                // The bar's back button sits over this room, its middle on the title's capitals.
                Color.clear
                    .frame(width: barButtonSide, height: barButtonSide)
                    .alignmentGuide(.pageTitleLine) { d in d[VerticalAlignment.center] }
                    .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(PageHeader.space)).midY } action: { top?.lineInHeader = $0 }
                    #if DEBUG
                    .onGeometryChange(for: CGPoint.self) { CGPoint(x: $0.frame(in: .global).midX, y: $0.frame(in: .global).midY) } action: { top?.roomOnScreen = $0 }
                    #endif
                    .padding(.leading, roomLead)
                    .accessibilityHidden(true)
            }
            ScreenTitle(title, maxSize: top?.titleRoom)
                .padding(.leading, showsBack ? -8 : 0)
                .fixedSize(horizontal: showsCount, vertical: false)
                .alignmentGuide(.pageTitleLine) { d in d[.firstTextBaseline] - halfCap }
            if showsCount, let count {
                Text(count)
                    .font(.octoBodySmall)
                    .foregroundStyle(OctoColor.textMuted)
                    .lineLimit(1)
                    .fixedSize()
                    .padding(.leading, -8)
                    .padding(.trailing, 20)
                    .alignmentGuide(.pageTitleLine) { d in d[.firstTextBaseline] - halfCap }
                    // It leaves with the title as the bar's name arrives.
                    .opacity(Double(top?.titleShown ?? 1))
                Spacer(minLength: 0)
            }
        }
        .coordinateSpace(.named(PageHeader.space))
    }

    nonisolated private static let space = "pageHeader"

    private struct LocalHeaderSlot: Equatable {
        let minY: CGFloat
        let leading: CGFloat?
        let appliedTop: CGFloat
        let slotEpoch: Int
    }

    /// The room before the button's place, so the button's middle sits where the bar puts it.
    private var roomLead: CGFloat { max(0, (top?.backInBar.x ?? 38) - barButtonSide / 2 - (top?.headerLeft ?? 0)) }

    /// Whether the count fits on the title's line beside the whole title.
    private var showsCount: Bool {
        guard let count, width > 0 else { return false }
        let titleFont = UIFont.systemFont(ofSize: min(size, top?.titleRoom ?? size), weight: .black)
        let titleWidth = (breakableText(title) as NSString).size(withAttributes: [.font: titleFont, .kern: octoDisplayTracking]).width
        let countFont = UIFontMetrics(forTextStyle: .subheadline).scaledFont(for: .systemFont(ofSize: 14, weight: .regular))
        let countWidth = (count as NSString).size(withAttributes: [.font: countFont]).width
        let lead = showsBack ? roomLead + barButtonSide - 8 : 0
        return lead + 20 + ceil(titleWidth) + 20 - 8 + ceil(countWidth) + 20 <= width
    }

    /// The title's cap height at the size it is drawn, for the button to sit on the middle of its
    /// capitals.
    private var capHeight: CGFloat {
        UIFont.systemFont(ofSize: top?.titleSize ?? min(size, top?.titleRoom ?? size), weight: .black).capHeight
    }
}

/// The side of the system bar's round glass buttons.
private let barButtonSide: CGFloat = 44

extension VerticalAlignment {
    private enum PageTitleLine: AlignmentID {
        static func defaultValue(in dimensions: ViewDimensions) -> CGFloat { dimensions[VerticalAlignment.center] }
    }

    /// The middle of a page title's capitals, for the back button beside it.
    static let pageTitleLine = VerticalAlignment(PageTitleLine.self)
}

/// An item of a control line that may move into More when the line runs out of room, lowest
/// `priority` first, with the More row that stands in for it there and does the same thing
/// ("Sort: Date liked"). It sits before the segments, or with `trailing` just before the actions.
struct LineOverflow: Identifiable {
    let id: String
    let priority: Int
    var trailing = false
    let item: AnyView
    let row: AnyView

    init<Item: View, Row: View>(_ id: String, priority: Int, trailing: Bool = false,
                                @ViewBuilder item: () -> Item, @ViewBuilder row: () -> Row) {
        self.id = id
        self.priority = priority
        self.trailing = trailing
        self.item = AnyView(item())
        self.row = AnyView(row())
    }
}

/// Line two of a page: everything under the title on one line, never scrolling sideways, fitted
/// to the phone it is on. The page's own control first, then its overflow items, then its chips
/// or segments (its main choice), then its actions held at the right (Play, Shuffle). The main
/// choice and the actions never move. When the line runs out of room the overflow items move into
/// More, which shows for them even on a page with no More of its own, in their order; only then
/// do the segments' labels give way, and past that the segments are `chipsMenu`, a menu button.
struct ControlLine<Lead: View, Chips: View, Actions: View>: View {
    let lead: Lead
    let chips: Chips
    let actions: Actions
    /// Chips that take the room left, like segments, rather than their own width.
    var fills = false
    var overflow: [LineOverflow] = []
    /// The page's own More rows, under any items moved there.
    var more: AnyView?
    /// The segments as one menu button, for when even shrunk they do not fit.
    var chipsMenu: AnyView?
    @State private var room: CGFloat = 0
    @State private var fixedWidth: CGFloat = 0
    @State private var chipsWidth: CGFloat = 0
    @State private var widths: [String: CGFloat] = [:]

    init(fills: Bool = false, overflow: [LineOverflow] = [], more: AnyView? = nil, chipsMenu: AnyView? = nil,
         @ViewBuilder lead: () -> Lead, @ViewBuilder chips: () -> Chips, @ViewBuilder actions: () -> Actions) {
        self.fills = fills
        self.overflow = overflow
        self.more = more
        self.chipsMenu = chipsMenu
        self.lead = lead()
        self.chips = chips()
        self.actions = actions()
    }

    var body: some View {
        let fit = currentFit
        HStack(spacing: 8) {
            lead
            ForEach(overflow.filter { !$0.trailing && !fit.moved.contains($0.id) }) { piece in piece.item }
            if fit.segmentsAsMenu, let chipsMenu {
                chipsMenu
                Spacer(minLength: 0)
            } else if fills {
                chips.frame(maxWidth: .infinity)
            } else {
                HStack(spacing: 8) { chips }
                Spacer(minLength: 0)
            }
            ForEach(overflow.filter { $0.trailing && !fit.moved.contains($0.id) }) { piece in piece.item }
            HStack(spacing: 0) {
                actions
                if fit.showsMore {
                    GlassMoreMenu {
                        ForEach(overflow.filter { fit.moved.contains($0.id) }) { piece in piece.row }
                        if let more { more }
                    }
                }
            }
            .fixedSize()
        }
        // The line always spans its room, so what it measures is the room, not what it holds.
        .frame(maxWidth: .infinity, alignment: .leading)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { room = $0 }
        .background(alignment: .leading) { measures }
        .padding(.leading, 20)
        // Round buttons' targets reach 7 past their glass, so the glass ends 20 in.
        .padding(.trailing, 13)
        .padding(.bottom, 12)
    }

    /// What goes where at the room measured; everything shows until the room is known.
    private var currentFit: LineFit {
        guard room > 0 else { return LineFit(showsMore: more != nil) }
        let pieces = overflow.map { LinePiece($0.id, width: Double(widths[$0.id] ?? 0), priority: $0.priority) }
        let fixed = fixedWidth + (fills ? 0 : chipsWidth + 8)
        return fitControlLine(width: Double(room), fixed: Double(fixed), segments: fills ? Double(chipsWidth) : nil,
                              pieces: pieces, ownMore: more != nil)
    }

    /// Each part at its natural width, unseen, for the fit.
    private var measures: some View {
        ZStack(alignment: .leading) {
            HStack(spacing: 8) {
                lead
                HStack(spacing: 0) { actions }
            }
            .fixedSize()
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { fixedWidth = $0 }
            HStack(spacing: 8) { chips }
                .fixedSize()
                .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { chipsWidth = $0 }
            ForEach(overflow) { piece in
                piece.item
                    .fixedSize()
                    .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { widths[piece.id] = $0 }
            }
        }
        .hidden()
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

extension ControlLine where Chips == EmptyView {
    init(overflow: [LineOverflow] = [], more: AnyView? = nil, @ViewBuilder lead: () -> Lead, @ViewBuilder actions: () -> Actions) {
        self.init(overflow: overflow, more: more, lead: lead, chips: { EmptyView() }, actions: actions)
    }
}

extension ControlLine where Lead == EmptyView {
    /// No control of the page's own: `fills` is asked for so the chips are never taken for one.
    init(fills: Bool, overflow: [LineOverflow] = [], more: AnyView? = nil, chipsMenu: AnyView? = nil,
         @ViewBuilder chips: () -> Chips, @ViewBuilder actions: () -> Actions) {
        self.init(fills: fills, overflow: overflow, more: more, chipsMenu: chipsMenu, lead: { EmptyView() }, chips: chips,
                  actions: actions)
    }
}

extension ControlLine where Lead == EmptyView, Chips == EmptyView {
    init(overflow: [LineOverflow] = [], more: AnyView? = nil, @ViewBuilder actions: () -> Actions) {
        self.init(overflow: overflow, more: more, lead: { EmptyView() }, chips: { EmptyView() }, actions: actions)
    }
}

/// Play and Shuffle as round glass buttons, Play lit, for the end of a control line. Faint and
/// out of reach while there is nothing to play; Play turns while `loading`.
struct RoundPlayShuffle: View {
    var enabled = true
    var loading = false
    let play: () -> Void
    let shuffle: () -> Void

    var body: some View {
        HStack(spacing: 0) {
            if loading {
                Spinner(size: 18)
                    .frame(width: 34, height: 34)
                    .octoGlass(Circle(), interactive: true, lifted: true)
                    .frame(width: 48, height: 48)
            } else {
                GlassIconButton(icon: .play, label: "Play", lit: true, action: play)
            }
            GlassIconButton(icon: .shuffle, label: "Shuffle", action: shuffle)
        }
        .disabled(!enabled || loading)
        .opacity(enabled || loading ? 1 : OctoInkColor.disabled)
    }
}

/// More, a round glass button that opens the system menu with a page's other actions; with
/// another icon and label, any such menu (a "+" with the ways to make something).
struct GlassMoreMenu<Content: View>: View {
    var icon: OctoIcon = .more
    var label = "More"
    var quiet = false
    let content: Content

    init(icon: OctoIcon = .more, label: String = "More", quiet: Bool = false, @ViewBuilder content: () -> Content) {
        self.icon = icon
        self.label = label
        self.quiet = quiet
        self.content = content()
    }

    var body: some View {
        Menu {
            content
        } label: {
            if quiet {
                IconView(icon, size: 28, color: OctoColor.textPrimary.opacity(quietIconOpacity))
                    .frame(width: 48, height: 48)
                    .contentShape(Circle())
            } else {
                IconView(icon, size: 17, color: OctoColor.textPrimary)
                    .frame(width: 34, height: 34)
                    .octoGlass(Circle(), interactive: true)
                    .frame(width: 48, height: 48)
                    .contentShape(Circle())
            }
        }
        .accessibilityLabel(label)
    }
}

/// "Keep downloaded" as a switch in a More menu, for a playlist, or for Liked songs when
/// `playlistId` is nil: their songs only on a server download to the phone and follow the list.
/// Left out when there is nothing to download and it is off.
struct KeepDownloadedToggle: View {
    let tracks: [LibraryTrack]
    var playlistId: String?
    @Environment(OfflineDownloads.self) private var offline

    var body: some View {
        let checked = keptDownloaded(offline, playlistId: playlistId)
        if offersKeepDownloaded(offline, tracks: tracks, playlistId: playlistId) {
            Toggle(isOn: Binding(get: { checked }, set: { on in
                if let playlistId { offline.setPlaylistKept(playlistId, on) } else { offline.setKeepLiked(on) }
            })) {
                Label {
                    Text(keepDownloadedTitle)
                    Text(keepDetail(checked: checked, keepCounts(offline, tracks: tracks)))
                } icon: {
                    Image(systemName: OctoIcon.download.symbol)
                }
            }
            if checked, let retry = keepRetryLabel(keepCounts(offline, tracks: tracks)) {
                Button {
                    offline.retry(failedTrackIds(offline, tracks: tracks))
                } label: {
                    Label(retry, systemImage: OctoIcon.download.symbol)
                }
            }
        }
    }
}

/// A list's songs as Keep downloaded counts them.
@MainActor
func keepCounts(_ offline: OfflineDownloads, tracks: [LibraryTrack]) -> KeepCounts {
    KeepCounts(tracks: tracks.map { (id: $0.id, onPhone: $0.onPhone, isFound: $0.isFound) },
               isDone: { offline.byTrack[$0]?.state == .done },
               isFailed: { offline.byTrack[$0]?.state == .failed })
}

/// The songs of a list whose download gave up, to try again.
@MainActor
func failedTrackIds(_ offline: OfflineDownloads, tracks: [LibraryTrack]) -> [String] {
    var seen = Set<String>()
    return tracks.compactMap { track in
        guard !track.onPhone, !track.isFound, offline.byTrack[track.id]?.state == .failed,
              seen.insert(track.id).inserted else { return nil }
        return track.id
    }
}

/// While a list is kept downloaded and songs are still on their way, how far they are, for its
/// details line; nil while it is not kept or once they are all on the phone.
@MainActor
func keptDownloadedWords(_ offline: OfflineDownloads, tracks: [LibraryTrack], playlistId: String?) -> String? {
    guard keptDownloaded(offline, playlistId: playlistId) else { return nil }
    return keepingNote(keepCounts(offline, tracks: tracks))
}

/// Whether Keep downloaded is offered: while it is on, or while some songs are only on a server.
@MainActor
func offersKeepDownloaded(_ offline: OfflineDownloads, tracks: [LibraryTrack], playlistId: String?) -> Bool {
    keptDownloaded(offline, playlistId: playlistId) || tracks.contains { !$0.onPhone && !$0.isFound }
}

/// Whether a playlist, or Liked songs when `playlistId` is nil, is kept downloaded.
@MainActor
func keptDownloaded(_ offline: OfflineDownloads, playlistId: String?) -> Bool {
    let prefs = offline.settings.offline
    return playlistId.map { prefs.keptPlaylists.contains($0) } ?? prefs.keepLiked
}
