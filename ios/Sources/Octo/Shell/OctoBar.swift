import OctoKit
import SwiftUI
import UIKit

/// Octo's floating bar: two pieces of Liquid Glass, 10 points apart. The tab tray sits on the
/// leading side and the round now-playing button on the trailing side. Tapping that button grows
/// it into the small player while the tray folds into a circle: the two swap sizes in one spring
/// that overshoots a little. Tapping the folded circle brings the tabs back. The tab tray's lighter
/// glass selection pill can also be dragged across the bar from tab to tab.
struct OctoBar: View {
    let tab: AppTab
    let playerMode: Bool
    /// A tab tapped, the one in use or another.
    let select: (AppTab) -> Void
    /// A tab reached by dragging the selection across the tray.
    let dragSelect: (AppTab) -> Void
    /// The round button tapped.
    let roundButton: () -> Void
    /// The folded tray tapped.
    let showTabs: () -> Void
    let openPlayer: () -> Void
    /// The glass's film, which can carry a trace of the song's color.
    var film: Color?
    @Environment(Player.self) private var player
    @Environment(ConnectBridge.self) private var connect
    @State private var language = LanguageState.shared

    static let height = ShellMeasures.barHeight
    static let gap = ShellMeasures.barGap
    /// How far the bar sits from the screen's bottom edge.
    static let bottomGap = ShellMeasures.barEdgeGap
    /// Room pages leave under their content for the bar.
    static let clearance = ShellMeasures.clearance
    /// The bar's shape change: damping 0.75, stiffness 200. Reduce motion leaves it as it is.
    static let morph = Animation.octoSpring(0.75, 200)

    private var hasSong: Bool { player.current != nil || connect.shown != nil }
    private var showsPlayer: Bool { playerMode && hasSong }

    var body: some View {
        GeometryReader { box in
            BarFrame(width: box.size.width, tab: tab, folded: showsPlayer, hasSong: hasSong, locale: language.locale, film: film,
                     select: select, dragSelect: dragSelect, roundButton: roundButton, showTabs: showTabs, openPlayer: openPlayer)
        }
        .frame(height: Self.height)
        .frame(maxWidth: ShellMeasures.maxWidth)
        .padding(.horizontal, ShellMeasures.sideMargin)
        .animation(Self.morph, value: showsPlayer)
        .onChange(of: showsPlayer) { FullRate.hold(ms: 700) }
        .onChange(of: tab) { FullRate.hold(ms: 600) }
    }
}

/// The bar at either end of its change, the tabs open or the small player shown. It is built once
/// for each change and the springs carry the widths, places and fades in Core Animation layers, so
/// nothing here is built again frame by frame.
private struct BarFrame: View {
    let width: CGFloat
    let tab: AppTab
    let folded: Bool
    let hasSong: Bool
    let locale: OctoLocale
    let film: Color?
    let select: (AppTab) -> Void
    let dragSelect: (AppTab) -> Void
    let roundButton: () -> Void
    let showTabs: () -> Void
    let openPlayer: () -> Void

    var body: some View {
        let height = ShellMeasures.barHeight
        let full = max(height, width - height - ShellMeasures.barGap)
        let tray = folded ? height : full
        GlassEffectContainer(spacing: ShellMeasures.barGap) {
            ZStack(alignment: .topLeading) {
                TabTray(fullWidth: full, folded: folded, tab: tab, locale: locale, select: select, dragSelect: dragSelect)
                    .equatable()
                    .frame(width: max(0, tray), height: height, alignment: .leading)
                    .clipShape(Capsule())
                    .octoGlass(Capsule(), film: film, interactive: true)
                    .background { BarShadow() }
                    .overlay {
                        if folded {
                            Button(action: showTabs) {
                                Color.clear.contentShape(Capsule())
                            }
                            .buttonStyle(NoHighlight())
                            .accessibilityLabel(OctoStrings.shared.forLocale(locale).get("player.show_tabs"))
                        }
                    }
                NowPlayingGlass(fullWidth: full, shown: folded, hasSong: hasSong,
                                roundButton: roundButton, openPlayer: openPlayer)
                    .equatable()
                    .frame(width: max(0, width - tray - ShellMeasures.barGap), height: height, alignment: .trailing)
                    .clipShape(Capsule())
                    .octoGlass(Capsule(), film: film, interactive: true)
                    .background { BarShadow() }
                    .offset(x: tray + ShellMeasures.barGap)
            }
            .frame(width: width, height: height, alignment: .topLeading)
        }
    }
}

/// The shadow pooled under a piece of the bar, cast by the shape 12 points smaller all round.
private struct BarShadow: View {
    var body: some View {
        Capsule()
            .inset(by: 12)
            .fill(OctoShade(0.45))
            .blur(radius: shadowRadius(24))
            .offset(y: 8)
            .mask {
                Rectangle().padding(-48).overlay { Capsule().fill(OctoColor.background).blendMode(.destinationOut) }.compositingGroup()
            }
            .allowsHitTesting(false)
    }
}

/// The tabs in their glass, the selected one in a lighter glass pill that glides between them. A tap
/// chooses a tab; pressing and dragging carries the pill with the finger across the bar and
/// changes tabs as it passes them. Folding, the tabs slide under the shrinking edge and fade, while
/// the pill slides to the leading side and swells into the whole circle carrying the selected tab's
/// icon, which turns from the accent to the theme's words.
private struct TabTray: View, Equatable {
    let fullWidth: CGFloat
    let folded: Bool
    let tab: AppTab
    let locale: OctoLocale
    let select: (AppTab) -> Void
    let dragSelect: (AppTab) -> Void

    nonisolated static func == (a: TabTray, b: TabTray) -> Bool {
        a.fullWidth == b.fullWidth && a.folded == b.folded && a.tab == b.tab && a.locale == b.locale
    }

    @State private var updates = ServerUpdates.shared
    @State private var unfolding = false
    @State private var drag: Drag?
    @State private var tick = 0
    @GestureState private var isDragging = false
    @Environment(\.octoReduceMotion) private var calm
    @Environment(\.layoutDirection) private var layoutDirection

    private struct Drag: Equatable {
        let originTab: AppTab
        let startTab: AppTab
        let startCenter: CGFloat
        var translation: CGFloat = 0
        var moved = false
        var didLeaveStart = false
        var cancelled = false
    }

    private static let iconSize: CGFloat = 23
    private static let pillWidth: CGFloat = 62
    private static let pillHeight: CGFloat = 44
    private static let inset: CGFloat = 6

    private var count: Int { AppTab.allCases.count }
    private var isRTL: Bool { layoutDirection == .rightToLeft }

    private func slotWidth(_ width: CGFloat) -> CGFloat {
        (width - Self.inset * 2) / CGFloat(count)
    }

    private func slotCenter(_ item: AppTab, column: CGFloat) -> CGFloat {
        Self.inset + column * (CGFloat(item.index) + 0.5)
    }

    private func clampedCenter(_ x: CGFloat, column: CGFloat) -> CGFloat {
        min(max(x, slotCenter(.home, column: column)), slotCenter(.settings, column: column))
    }

    private func leadingX(from rawX: CGFloat) -> CGFloat {
        isRTL ? fullWidth - rawX : rawX
    }

    private func leadingDelta(from rawDelta: CGFloat) -> CGFloat {
        isRTL ? -rawDelta : rawDelta
    }

    private func tab(at leadingPosition: CGFloat, column: CGFloat) -> AppTab {
        guard column > 0 else { return tab }
        let raw = Int(((leadingPosition - Self.inset) / column).rounded(.down))
        return AppTab.allCases[min(max(raw, 0), count - 1)]
    }

    var body: some View {
        let height = ShellMeasures.barHeight
        let gliding = folded || unfolding
        let column = slotWidth(fullWidth)
        let activePillWidth = min(Self.pillWidth, max(44, column - 2))
        let restingX = Self.inset + column * CGFloat(tab.index) + (column - activePillWidth) / 2
        let dragCenter = drag.flatMap { state -> CGFloat? in
            guard state.moved, !state.cancelled else { return nil }
            return clampedCenter(state.startCenter + state.translation, column: column)
        }
        let dragging = dragCenter != nil && !folded
        let pillX = folded ? 0 : (dragCenter.map { $0 - activePillWidth / 2 } ?? restingX)
        let pillW = folded ? height : activePillWidth
        let iconX = dragCenter.map { $0 - Self.iconSize / 2 } ?? (restingX + (activePillWidth - Self.iconSize) / 2)
        ZStack(alignment: .leading) {
            TabSelectionFill()
                .frame(width: pillW, height: folded ? height : Self.pillHeight)
                .opacity(folded ? 0 : 1)
                .offset(x: pillX)
            HStack(spacing: 0) {
                ForEach(AppTab.allCases, id: \.self) { item in
                    TabSlot(item: item, selected: item == tab, gliding: gliding,
                            marked: item == .settings && item != tab && updates.showsDot,
                            canFocus: !folded) {
                        select(item)
                    }
                    .frame(width: column, height: height)
                }
            }
            .padding(.horizontal, Self.inset)
            .frame(width: fullWidth, height: height, alignment: .leading)
            .opacity(folded ? 0 : 1)
            .accessibilityHidden(folded)
            GlidingIcon(icon: tab.selectedIcon, size: Self.iconSize, folded: folded, gliding: gliding)
                .offset(x: folded ? (height - Self.iconSize) / 2 : iconX)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
        .frame(width: fullWidth, height: height, alignment: .leading)
        .contentShape(Rectangle())
        .gesture(dragGesture(column: column))
        .sensoryFeedback(.selection, trigger: tick)
        .animation(dragging ? nil : Animation.octoSpring(0.8, 350), value: tab)
        .onChange(of: isDragging) { _, active in
            if !active, let state = drag {
                // System cancelled the gesture (e.g. Home Indicator swipe): restore origin tab.
                drag = nil
                if state.moved && tab != state.originTab {
                    dragSelect(state.originTab)
                }
            }
        }
        .onChange(of: folded, initial: true) { _, now in
            if now {
                unfolding = true
                drag = nil
            }
        }
        .onChange(of: tab) { _, _ in
            if !folded, unfolding {
                withAnimation(.linear(duration: 0.05)) { unfolding = false }
            }
        }
        .task(id: folded) {
            guard !folded, unfolding else { return }
            try? await Task.sleep(for: .milliseconds(550))
            if !Task.isCancelled, !folded {
                withAnimation(.linear(duration: 0.05)) { unfolding = false }
            }
        }
    }

    private func dragGesture(column: CGFloat) -> some Gesture {
        DragGesture(minimumDistance: 0)
            .updating($isDragging) { _, active, _ in active = true }
            .onChanged { value in
                guard !folded, column > 0 else { return }
                var state: Drag
                if let current = drag {
                    state = current
                } else {
                    let pressed = tab(at: leadingX(from: value.startLocation.x), column: column)
                    state = Drag(originTab: tab, startTab: pressed, startCenter: slotCenter(pressed, column: column))
                }
                let dx = value.translation.width
                let dy = value.translation.height
                // Sliding vertically off the bar cancels the press/scrub (standard iOS escape and
                // Home Indicator protection).
                if abs(dy) > 48 {
                    state.cancelled = true
                    if tab != state.originTab { dragSelect(state.originTab) }
                    drag = state
                    return
                }
                if state.cancelled { return }
                if !state.moved {
                    let distanceSq = dx * dx + dy * dy
                    if distanceSq > 100 && abs(dx) > abs(dy) * 1.2 {
                        state.moved = true
                    }
                }
                state.translation = state.moved ? leadingDelta(from: dx) : 0
                if state.moved {
                    let hovered = tab(at: clampedCenter(state.startCenter + state.translation, column: column), column: column)
                    if hovered != state.startTab { state.didLeaveStart = true }
                    if hovered != tab {
                        tick += 1
                        dragSelect(hovered)
                    }
                }
                drag = state
            }
            .onEnded { value in
                guard !folded, column > 0, let state = drag else { return }
                let cancelled = state.cancelled || abs(value.translation.height) > 48
                if cancelled {
                    drag = nil
                    if tab != state.originTab { dragSelect(state.originTab) }
                    return
                }
                if !state.moved {
                    drag = nil
                    tick += 1
                    select(state.startTab)
                } else {
                    let hovered = tab(at: clampedCenter(state.startCenter + leadingDelta(from: value.translation.width), column: column),
                                      column: column)
                    if !state.didLeaveStart && hovered == state.startTab {
                        drag = nil
                        tick += 1
                        select(state.startTab)
                    } else {
                        if hovered != tab {
                            tick += 1
                            dragSelect(hovered)
                        }
                        if calm {
                            drag = nil
                        } else {
                            withAnimation(.spring(response: 0.32, dampingFraction: 0.78)) { drag = nil }
                        }
                    }
                }
            }
    }
}

/// The chosen tab's pill: a lighter Liquid Glass layer inside the tray so what is behind the bar
/// blurs and shows through instead of a solid fill.
private struct TabSelectionFill: View {
    @Environment(\.octoPalette) private var palette

    var body: some View {
        Color.clear
            .octoGlass(Capsule(), film: Color.white.opacity(palette.light ? 0.28 : 0.06))
            .overlay(Capsule().strokeBorder(Color.white.opacity(palette.light ? 0.55 : 0.18), lineWidth: 0.5))
            .shadow(color: palette.shadowColor(0.16), radius: 3, y: 1)
    }
}

/// The selected tab's icon on its way between its column and the middle of the folded circle,
/// turning from the accent to the theme's words via GPU-composited layer crossfades.
private struct GlidingIcon: View {
    let icon: OctoIcon
    let size: CGFloat
    let folded: Bool
    let gliding: Bool

    var body: some View {
        ZStack {
            IconView(icon, size: size, color: OctoColor.accent)
            IconView(icon, size: size, color: OctoColor.textPrimary)
                .opacity(folded ? 1 : 0)
        }
        .animation(OctoBar.morph, value: folded)
        .opacity(gliding ? 1 : 0)
        .animation(.linear(duration: 0.04), value: gliding)
    }
}

/// One tab: its icon only, in the theme's words, or filled in the accent while selected. The whole
/// column answers taps, drags across the tray, VoiceOver and hardware keyboard focus.
private struct TabSlot: View {
    let item: AppTab
    let selected: Bool
    /// True while the tray is folded or finishing its unfold glide (`GlidingIcon` draws the icon).
    let gliding: Bool
    /// Something waits on the tab: a small dot on the icon's corner.
    var marked = false
    var canFocus = true
    let action: () -> Void
    @State private var language = LanguageState.shared

    var body: some View {
        let _ = language.locale
        IconView(selected ? item.selectedIcon : item.icon, size: 23,
                 color: selected ? AnyShapeStyle(OctoColor.accent) : AnyShapeStyle(OctoColor.textPrimary))
            // The outline and filled symbols swap at once; only the color moves. The system's
            // own symbol replace would shrink the icon out of sight and back.
            .contentTransition(.identity)
            .overlay(alignment: .topTrailing) {
                if marked {
                    Circle().fill(OctoColor.accent).frame(width: 7, height: 7).offset(x: 3, y: -2)
                }
            }
            .opacity(selected && gliding ? 0 : 1)
            .animation(.linear(duration: 0.04), value: gliding)
            .animation(.octo(OctoSprings.state), value: selected)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
            .focusable(canFocus)
            .onKeyPress(.return) {
                action()
                return .handled
            }
            .onKeyPress(.space) {
                action()
                return .handled
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(marked ? "\(item.title), \(ServerUpdateWords.mark)" : item.title)
            .accessibilityAddTraits(selected ? [.isButton, .isSelected] : .isButton)
            .accessibilityAction { action() }
    }
}

/// A press that shows nothing.
struct NoHighlight: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View { configuration.label }
}

/// The right-hand glass: the round now-playing button, or the small player grown from it. Its
/// contents lean with a swipe; sideways skips, up opens the player. With no song, no swipes.
/// Both faces stay built, the one out of sight at rest, so a tap never waits for one to be made.
/// The player takes only the glass's own width, so the round button keeps its place in the glass.
private struct NowPlayingGlass: View, Equatable {
    let fullWidth: CGFloat
    let shown: Bool
    let hasSong: Bool
    let roundButton: () -> Void
    let openPlayer: () -> Void

    nonisolated static func == (a: NowPlayingGlass, b: NowPlayingGlass) -> Bool {
        a.fullWidth == b.fullWidth && a.shown == b.shown && a.hasSong == b.hasSong
    }

    var body: some View {
        ZStack(alignment: .leading) {
            NowPlayingFace(rests: shown, tap: roundButton)
                .frame(width: ShellMeasures.barHeight, height: ShellMeasures.barHeight)
                .opacity(shown ? 0 : 1)
                .allowsHitTesting(!shown)
                .accessibilityHidden(shown)
                .frame(maxWidth: .infinity, alignment: .leading)
            if hasSong {
                MiniPlayerPill(shown: shown, open: openPlayer)
                    .frame(width: fullWidth, height: ShellMeasures.barHeight)
                    .frame(minWidth: 0, maxWidth: .infinity, alignment: .trailing)
                    .clipShape(Capsule())
                    .opacity(shown ? 1 : 0)
                    .allowsHitTesting(shown)
                    .accessibilityHidden(!shown)
            }
        }
        .barSwipes(enabled: hasSong, openPlayer: openPlayer)
    }
}

extension AppTab {
    var index: Int { AppTab.allCases.firstIndex(of: self) ?? 0 }

    var icon: OctoIcon {
        switch self {
        case .home: .home
        case .search: .search
        case .library: .library
        case .settings: .settings
        }
    }

    var selectedIcon: OctoIcon {
        switch self {
        case .home: .homeSelected
        case .search: .searchSelected
        case .library: .librarySelected
        case .settings: .settingsSelected
        }
    }
}

extension View {
    /// The bar's swipes: sideways skips (left to the next song, right to the one before), and up
    /// opens the player. The axis is taken once, at the first clear movement; then the drag is
    /// the swipe's, and the tap under it does not fire. The contents lean with the finger and
    /// spring back; one tick as the finger passes the point where letting go acts.
    func barSwipes(enabled: Bool, openPlayer: @escaping () -> Void) -> some View {
        modifier(BarSwipes(enabled: enabled, openPlayer: openPlayer))
    }
}

private struct BarSwipes: ViewModifier {
    let enabled: Bool
    let openPlayer: () -> Void
    @Environment(Player.self) private var player
    @State private var axis: DragAxis = .undecided
    @State private var lean: CGSize = .zero
    @State private var armed = false
    @State private var ticks = 0
    @GestureState private var dragging = false

    func body(content: Content) -> some View {
        content
            .offset(x: lean.width * BarSwipe.lean, y: lean.height * BarSwipe.lean)
            .contentShape(Capsule())
            .highPriorityGesture(swipe, including: enabled ? .all : .subviews)
            .sensoryFeedback(.impact(flexibility: .rigid, intensity: 0.8), trigger: ticks)
            .onChange(of: dragging) { _, now in
                // A drag taken over by something else ends as if it went nowhere.
                guard !now, axis != .undecided else { return }
                axis = .undecided
                armed = false
                withAnimation(.octoSpring(0.8, 400)) { lean = .zero }
            }
    }

    private var swipe: some Gesture {
        DragGesture(minimumDistance: BarSwipe.slop)
            .updating($dragging) { _, state, _ in state = true }
            .onChanged { drag in
                if axis == .undecided {
                    axis = dragAxis(drag.translation.width, drag.translation.height, slop: BarSwipe.slop)
                }
                switch axis {
                case .horizontal:
                    lean = CGSize(width: drag.translation.width, height: 0)
                    mark(abs(drag.translation.width) >= BarSwipe.skipAt)
                case .vertical:
                    lean = CGSize(width: 0, height: min(0, drag.translation.height))
                    mark(drag.translation.height <= -BarSwipe.openAt)
                case .undecided:
                    break
                }
            }
            .onEnded { drag in
                let taken = axis
                axis = .undecided
                armed = false
                switch taken {
                case .horizontal:
                    switch swipeSkip(offset: drag.translation.width, velocity: drag.velocity.width,
                                     distance: BarSwipe.skipAt, fling: BarSwipe.fling) {
                    case .next: PlayControls.next(player)
                    case .previous: PlayControls.previous(player)
                    case .stay: break
                    }
                    withAnimation(.octoSpring(0.8, 400)) { lean = .zero }
                case .vertical:
                    if swipeUp(offset: drag.translation.height, velocity: drag.velocity.height,
                               distance: BarSwipe.openAt, fling: BarSwipe.fling) {
                        lean = .zero
                        openPlayer()
                    } else {
                        withAnimation(.octoSpring(0.8, 400)) { lean = .zero }
                    }
                case .undecided:
                    withAnimation(.octoSpring(0.8, 400)) { lean = .zero }
                }
            }
    }

    /// A tick when the finger first passes the point where letting go acts.
    private func mark(_ past: Bool) {
        guard past != armed else { return }
        armed = past
        if past { ticks += 1 }
    }
}

/// The round now-playing button: the song's artwork in a circle with a thin ring round it showing
/// how far through the song it is (the whole ring for a station), which breathes while paused.
/// A tap opens the small player, which has play and pause. With nothing loaded it shows the play
/// sign, since the button then shuffles the library.
struct NowPlayingFace: View {
    /// The small player shows in its place: its ring holds still.
    let rests: Bool
    let tap: () -> Void
    @Environment(Player.self) private var player
    @Environment(ConnectBridge.self) private var connect
    /// Where the sound goes when it is not the phone itself: AirPlay, for one.
    @State private var route = AudioRoute()

    var body: some View {
        if let remote = connect.shown {
            remoteFace(remote)
        } else {
            localFace
        }
    }

    /// While another device is controlled: its song's cover with the connected mark, and its name first for VoiceOver.
    private func remoteFace(_ remote: RemotePlayback) -> some View {
        let words = OctoStrings.shared.forLocale(LanguageState.shared.locale)
        let current = remote.device.current
        return Button(action: tap) {
            Cover(id: current?.coverArtId, size: OctoBar.height - 12, radius: (OctoBar.height - 12) / 2,
                  online: current?.kind == ConnectTrackKind.outside,
                  fallback: current?.kind == ConnectTrackKind.radio ? .radio : .songs)
                .frame(width: OctoBar.height, height: OctoBar.height)
                .overlay(alignment: .bottomTrailing) {
                    IconView(.castConnected, size: 11, color: .white)
                        .frame(width: 18, height: 18)
                        .background(Circle().fill(Color.black.opacity(0.72)))
                        .padding(2)
                }
                .contentShape(Circle())
        }
        .buttonStyle(NoHighlight())
        .accessibilityLabel(words.get("connect.controlling_device", ["device": remote.device.name]) + ". "
                            + nowPlayingWords(title: current?.title, artist: current?.artist, loaded: current != nil))
        .accessibilityValue(nowPlayingState(loaded: current != nil, paused: !remote.device.playing,
                                            live: current?.kind == ConnectTrackKind.radio))
    }

    private var localFace: some View {
        let song = player.current
        return Button(action: tap) {
            ZStack {
                if let live = player.live {
                    LiveCover(live, coverArt: song?.coverArt, size: OctoBar.height - 12, radius: (OctoBar.height - 12) / 2)
                } else if let song {
                    Cover(id: song.coverArt, size: OctoBar.height - 12, radius: (OctoBar.height - 12) / 2, online: song.isExternal,
                          fallback: .songs)
                }
                if song == nil {
                    IconView(.play, size: 22, color: OctoColor.textPrimary)
                } else {
                    ProgressRing(rests: rests).padding(3)
                }
            }
            .frame(width: OctoBar.height, height: OctoBar.height)
            .overlay(alignment: .bottomTrailing) {
                // Playing on another device: its mark in the corner.
                if route.elsewhere != nil {
                    IconView(.castConnected, size: 11, color: .white)
                        .frame(width: 18, height: 18)
                        .background(Circle().fill(Color.black.opacity(0.72)))
                        .padding(2)
                }
            }
            .contentShape(Circle())
        }
        .buttonStyle(NoHighlight())
        .accessibilityLabel(nowPlayingWords(title: song?.title, artist: song?.byline, loaded: song != nil))
        .accessibilityValue(nowPlayingState(loaded: song != nil, paused: !player.liveOn, live: player.live != nil))
    }
}

/// The mini player in the bar: the cover with its progress ring, the song, and previous, play
/// and next. A tap anywhere else opens the player, and the cover flies up into it.
struct MiniPlayerPill: View {
    /// False while the round button shows in its place: its ring holds still, its cover has no
    /// place for a flight to start from, and no picture is made ready for one.
    let shown: Bool
    let open: () -> Void
    @Environment(Player.self) private var player
    @Environment(Session.self) private var session
    @Environment(\.displayScale) private var scale
    @State private var flight = CoverFlight.shared
    /// Where the cover is on screen, kept as it moves.
    @State private var place = CoverPlace()

    private final class CoverPlace { var frame: CGRect? }
    @Environment(ConnectBridge.self) private var connect

    var body: some View {
        if let remote = connect.shown {
            RemoteMiniPill(remote: remote, shown: shown, open: open)
        } else {
            local
        }
    }

    private var local: some View {
        HStack(spacing: 0) {
            ZStack {
                Group {
                    if let live = player.live {
                        LiveCover(live, coverArt: player.current?.coverArt, size: 36, radius: 18)
                    } else {
                        BadgedCover(id: player.current?.coverArt, size: 36, radius: 18, external: player.current?.isExternal ?? false,
                                    fallback: .songs)
                    }
                }
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { frame in
                    place.frame = frame
                    if shown { flight.barFrame = frame }
                }
                .opacity(flight.hidesBar ? 0 : 1)
                .onChange(of: shown, initial: true) { _, now in flight.barFrame = now ? place.frame : nil }
                .onDisappear { flight.barFrame = nil }
                if player.current != nil {
                    ProgressRing(rests: !shown).padding(1)
                }
            }
            .frame(width: MiniPillInsets.coverFrame, height: MiniPillInsets.coverFrame)
            VStack(alignment: .leading, spacing: 0) {
                SongTitleLine(player.current?.title ?? "", explicit: player.current?.isExplicit ?? false, font: .octoLabel,
                              color: nil)
                Text(player.current?.byline ?? "")
                    .font(.octo(11, .regular, .caption1))
                    .foregroundStyle(OctoColor.textMuted)
                    .lineLimit(1)
            }
            .padding(.horizontal, 10)
            .frame(maxWidth: .infinity, alignment: .leading)
            if let lineup = player.lineup {
                // A live station: Back and Next change station, and Play and Stop rejoin and
                // leave what is on air.
                if lineup.shows {
                    transport(.previous, "Previous station", action: player.previous).disabled(!lineup.hasPrevious)
                }
                transport(player.liveOn ? .stop : .play, player.liveOn ? "Stop" : "Play", action: player.toggle)
                if lineup.shows {
                    transport(.next, "Next station", action: player.next).disabled(!lineup.hasNext)
                }
            } else {
                transport(.previous, "Previous", action: player.previous)
                transport(player.liveOn ? .pause : .play, player.liveOn ? "Pause" : "Play", action: player.toggle)
                transport(.next, "Next", action: player.next)
            }
        }
        .padding(.leading, MiniPillInsets.leading)
        .padding(.trailing, MiniPillInsets.trailing)
        .contentShape(Capsule())
        .onTapGesture(perform: open)
        .focusable(shown)
        .onKeyPress(.return) { open(); return .handled }
        .onKeyPress(.space) { open(); return .handled }
        .task(id: shown ? flightKey(player.current) : nil) {
            guard shown else { return }
            // The player's card is at most the phone's width less its margins, under 430 points;
            // the flight draws the cover at that size.
            if let live = player.live {
                await flight.prepare(live: live, coverArt: player.current?.coverArt, size: Int(430 * scale), client: session.client)
            } else {
                await flight.prepare(player.current?.coverArt, size: Int(430 * scale), client: session.client)
            }
        }
        .accessibilityAction(named: "Open player", open)
    }

    private func transport(_ icon: OctoIcon, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            TransportIcon(icon: icon)
        }
        .buttonStyle(NoHighlight())
        .accessibilityLabel(label)
    }
}

/// The song's progress as an accent ring that starts at twelve o'clock, the whole circle for a
/// station. Playing, it holds steady and steps once a second, on the clock's whole seconds, so
/// every small ring on screen moves in the same frame; a seek or a new song moves it at once.
/// Paused, a faint track shows the full circle and the arc breathes for a minute, about twelve
/// times a second, then settles into a still dimmed look; with motion reduced it holds that look
/// at once. Nothing ticks while the app is out of sight. `scrub` shows a place being dragged to
/// instead. With `speaks`, a screen reader hears the song (`speaks`) and how much has played.
struct ProgressRing: View {
    var scrub: Double?
    var speaks: String?
    /// Out of sight behind something else: once it has faded out, nothing ticks.
    var rests = false
    @State private var resting = false
    @Environment(Player.self) private var player
    @Environment(\.octoReduceMotion) private var calm
    @Environment(\.scenePhase) private var phase
    @Environment(\.octoPalette) private var palette
    @Environment(\.barCovered) private var covered
    @State private var settled = false
    /// The whole second the playing ring steps from.
    @State private var wholeSeconds = wholeSecondAtOrBefore(.now)

    private var hidden: Bool { rests || covered }

    var body: some View {
        let live = player.live != nil
        let paused = player.current != nil && !player.liveOn
        let away = phase != .active || resting
        // A seek, a new song, play or pause: drawn again at once.
        let _ = player.timeEvents
        ZStack {
            if let scrub {
                ring(sweep: scrub, paused: false, track: false, breathes: false)
            } else if paused {
                let still = calm || settled || away
                ring(sweep: sweep(live: live), paused: true, track: true, breathes: !still)
            } else if live || away {
                ring(sweep: sweep(live: live), paused: false, track: false, breathes: false)
            } else {
                TimelineView(.periodic(from: wholeSeconds, by: RingLook.stepSeconds)) { _ in
                    ring(sweep: sweep(live: false), paused: false, track: false, breathes: false)
                }
            }
        }
        .task(id: hidden) {
            if hidden { try? await Task.sleep(for: .seconds(1)) }
            if !Task.isCancelled { resting = hidden }
        }
        .task(id: BreathKey(paused: paused, active: !away && !calm)) {
            // Each pause breathes from its start, for a minute; coming back to the app starts it
            // over. Core Animation drives the breath on GPU; this only settles it after a minute.
            settled = false
            guard paused, !away, !calm else { return }
            try? await Task.sleep(for: .seconds(breathSettleSeconds()))
            if !Task.isCancelled { settled = true }
        }
    }

    private func sweep(live: Bool) -> Double {
        ringSweep(position: player.livePosition, length: max(player.duration, player.livePosition), live: live)
    }

    @ViewBuilder
    private func ring(sweep: Double, paused: Bool, track: Bool, breathes: Bool) -> some View {
        let drawn = RingShape(sweep: sweep, color: UIColor(palette.color(.accent)), paused: paused, track: track, breathes: breathes, calm: calm)
        if let speaks {
            drawn
                .accessibilityElement()
                .accessibilityLabel(speaks)
                .accessibilityValue(playedWords(playedSeconds: Int(player.livePosition), lengthSeconds: Int(player.duration),
                                                live: player.live != nil))
        } else {
            drawn.accessibilityHidden(true)
        }
    }

    private struct BreathKey: Equatable {
        let paused: Bool
        let active: Bool
    }
}

/// Core Animation ring layers: GPU handles the paused breath so SwiftUI never rebuilds every frame.
private struct RingShape: UIViewRepresentable {
    let sweep: Double
    let color: UIColor
    let paused: Bool
    let track: Bool
    let breathes: Bool
    let calm: Bool

    func makeUIView(context: Context) -> RingShapeView { RingShapeView() }

    func updateUIView(_ view: RingShapeView, context: Context) {
        view.configure(sweep: sweep, color: color, paused: paused, track: track, breathes: breathes, calm: calm)
    }
}

private final class RingShapeView: UIView {
    private let trackLayer = CAShapeLayer()
    private let arcLayer = CAShapeLayer()
    private var color: UIColor = .label
    private var lastBounds: CGRect = .zero
    private var breathes = false

    override init(frame: CGRect) {
        super.init(frame: frame)
        isUserInteractionEnabled = false
        backgroundColor = .clear
        isAccessibilityElement = false
        accessibilityElementsHidden = true

        trackLayer.fillColor = nil
        trackLayer.lineWidth = RingLook.thinWidth
        arcLayer.fillColor = nil
        arcLayer.lineWidth = RingLook.thinWidth
        arcLayer.lineCap = .round
        layer.addSublayer(trackLayer)
        layer.addSublayer(arcLayer)

        registerForTraitChanges([UITraitUserInterfaceStyle.self]) { (self: RingShapeView, _) in
            MainActor.assumeIsolated {
                self.applyColors()
            }
        }
    }

    required init?(coder: NSCoder) { nil }

    override func didMoveToWindow() {
        super.didMoveToWindow()
        let scale = window?.screen.scale ?? 3
        trackLayer.contentsScale = scale
        arcLayer.contentsScale = scale
        if window != nil, breathes, arcLayer.animation(forKey: "breathFade") == nil {
            startBreath()
        }
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        guard bounds != lastBounds else { return }
        lastBounds = bounds
        let radius = min(bounds.width, bounds.height) / 2
        let path = UIBezierPath(arcCenter: CGPoint(x: bounds.midX, y: bounds.midY), radius: radius,
                                startAngle: -.pi / 2, endAngle: 1.5 * .pi, clockwise: true).cgPath
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        trackLayer.frame = bounds
        arcLayer.frame = bounds
        trackLayer.path = path
        arcLayer.path = path
        CATransaction.commit()
    }

    func configure(sweep: Double, color: UIColor, paused: Bool, track: Bool, breathes: Bool, calm: Bool) {
        self.color = color
        let breathChanged = self.breathes != breathes
        self.breathes = breathes

        CATransaction.begin()
        CATransaction.setDisableActions(true)
        trackLayer.isHidden = !track
        let clamped = min(max(sweep, 0), 1)
        arcLayer.isHidden = clamped <= 0
        arcLayer.strokeEnd = CGFloat(clamped)
        applyColors()
        let targetOpacity: Float = !paused ? 1 : (breathes ? Float(RingLook.pausedLowAlpha) : Float(RingLook.pausedStillAlpha))
        let targetWidth = RingLook.thinWidth
        if breathChanged && !breathes {
            let liveOpacity = arcLayer.presentation()?.opacity ?? arcLayer.opacity
            let liveWidth = arcLayer.presentation()?.lineWidth ?? arcLayer.lineWidth
            arcLayer.removeAnimation(forKey: "breathFade")
            arcLayer.removeAnimation(forKey: "breathWiden")
            arcLayer.opacity = targetOpacity
            arcLayer.lineWidth = targetWidth
            if !calm {
                settleAnimation(keyPath: "opacity", key: "breathFade", from: liveOpacity, to: targetOpacity)
                settleAnimation(keyPath: "lineWidth", key: "breathWiden", from: liveWidth, to: targetWidth)
            }
        } else {
            arcLayer.opacity = targetOpacity
            arcLayer.lineWidth = targetWidth
            if breathChanged && breathes {
                startBreath()
            }
        }
        CATransaction.commit()
    }

    private func settleAnimation(keyPath: String, key: String, from: Any, to: Any) {
        let ease = CABasicAnimation(keyPath: keyPath)
        ease.fromValue = from
        ease.toValue = to
        ease.duration = 0.25
        ease.timingFunction = CAMediaTimingFunction(name: .easeOut)
        arcLayer.add(ease, forKey: key)
    }

    private func applyColors() {
        let resolved = color.resolvedColor(with: traitCollection)
        trackLayer.strokeColor = resolved.withAlphaComponent(RingLook.pausedTrackAlpha).cgColor
        arcLayer.strokeColor = resolved.cgColor
    }

    private func startBreath() {
        let half = RingLook.breathSeconds / 2
        let timing = CAMediaTimingFunction(controlPoints: 0.37, 0, 0.63, 1)

        let fade = CABasicAnimation(keyPath: "opacity")
        fade.fromValue = 1.0
        fade.toValue = Float(RingLook.pausedLowAlpha)
        fade.duration = half
        fade.autoreverses = true
        fade.repeatCount = .greatestFiniteMagnitude
        fade.timingFunction = timing

        let widen = CABasicAnimation(keyPath: "lineWidth")
        widen.fromValue = RingLook.wideWidth
        widen.toValue = RingLook.thinWidth
        widen.duration = half
        widen.autoreverses = true
        widen.repeatCount = .greatestFiniteMagnitude
        widen.timingFunction = timing

        arcLayer.add(fade, forKey: "breathFade")
        arcLayer.add(widen, forKey: "breathWiden")
    }
}

extension View {
    /// Kept for callers inside the bar; the bar's glass takes the swipes (see `barSwipes`).
    func swipeToSkip(open: @escaping () -> Void) -> some View { self }
}

/// The small E after the title of a song marked explicit: a muted tile with the letter cut out
/// of it, so whatever is behind shows through. As tall as a line of small text, so it grows with
/// the text size. Screen readers hear "Explicit".
struct ExplicitMark: View {
    var size: CGFloat = 14
    /// The tile's color; nil takes the theme's muted words.
    var color: Color?
    @ScaledMetric(relativeTo: .caption) private var grow: CGFloat = 1
    @Environment(\.octoPalette) private var palette

    var body: some View {
        let side = size * grow
        RoundedRectangle(cornerRadius: side * 3 / 14, style: .continuous)
            .fill(color ?? palette.color(.textMuted))
            .frame(width: side, height: side)
            .overlay {
                Text("E")
                    .font(.system(size: side * 9.5 / 14, weight: .bold))
                    .blendMode(.destinationOut)
            }
            .compositingGroup()
            .accessibilityElement()
            .accessibilityLabel("Explicit")
    }
}

/// The mini player's side insets. The cover's 44-point frame and the last button's 36-point frame
/// both sit centered on their end of the capsule's round, so the two ends mirror each other.
enum MiniPillInsets {
    static let endRadius = ShellMeasures.barHeight / 2
    static let coverFrame: CGFloat = 44
    static let buttonFrame: CGFloat = 36
    static let leading = endRadius - coverFrame / 2
    static let trailing = endRadius - buttonFrame / 2
}

/// A mini player button's icon, dimmed while the button cannot be used.
private struct TransportIcon: View {
    let icon: OctoIcon
    @Environment(\.isEnabled) private var enabled

    var body: some View {
        IconView(icon, size: 28, color: OctoColor.textPrimary.opacity(enabled ? 1 : 0.35))
            .frame(width: MiniPillInsets.buttonFrame, height: MiniPillInsets.buttonFrame)
            .contentShape(Rectangle())
    }
}
