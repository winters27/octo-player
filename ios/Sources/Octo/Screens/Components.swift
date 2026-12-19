import OctoKit
import SwiftUI

// Octo's rows and cards, the same sizes as the other apps'.

/// A cover that says to VoiceOver when the item is not in the library. Nothing is drawn for it; an
/// album card adds its own button.
struct BadgedCover: View {
    let id: String?
    var size: CGFloat
    var radius: CGFloat = OctoRadius.artM
    var external = false
    var fallback: OctoIcon? = nil

    var body: some View {
        let cover = Cover(id: id, size: size, radius: radius, online: external, fallback: fallback)
        if external {
            cover.accessibilityElement().accessibilityLabel(notInLibraryText)
        } else {
            cover
        }
    }
}

/// Three small bars that mark the song playing now: moving and softly lit while it plays,
/// still and quiet while it is paused. With Reduce motion a playing song's bars rest, still lit.
struct NowPlayingBars: View {
    let playing: Bool
    var size: CGFloat = 16
    @Environment(\.motionScale) private var motion
    @Environment(\.octoPalette) private var palette

    private static let rest: [Double] = [0.45, 0.8, 0.6]
    private static let speeds: [Double] = [2, 3, 4]
    private static let offsets: [Double] = [0, 0.3, 0.65]

    var body: some View {
        let lit = palette.color(.complement)
        Group {
            if playing && !motion.still {
                TimelineView(.animation) { time in
                    let phase = time.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 2.4) / 2.4
                    ZStack {
                        bars(phase: phase, color: lit).blur(radius: 4).opacity(0.7)
                        bars(phase: phase, color: lit)
                    }
                }
            } else {
                bars(phase: nil, color: playing ? lit : palette.color(.textMuted))
            }
        }
        .frame(width: size, height: size)
        .accessibilityHidden(true)
    }

    private func bars(phase: Double?, color: Color) -> some View {
        Canvas { context, canvas in
            let gap = canvas.width / 7
            let width = (canvas.width - gap * 2) / 3
            for i in 0..<3 {
                let share = phase.map { 0.25 + 0.75 * abs(sin(($0 * Self.speeds[i] + Self.offsets[i]) * .pi)) } ?? Self.rest[i]
                let height = canvas.height * share
                let rect = CGRect(x: CGFloat(i) * (width + gap), y: canvas.height - height, width: width, height: height)
                context.fill(Path(roundedRect: rect, cornerRadius: width / 2), with: .color(color))
            }
        }
    }
}

/// What sits at the start of a song row.
enum SongLead: Equatable {
    case artwork
    case number(Int?)
    /// A place in a ranking, then the artwork.
    case ranked(Int)
}

/// A song row's swipe right, as Settings say: play next, add to the queue, or none at all.
@MainActor
func queueSwipe(for song: Song, actions: LibraryActions) -> RowSwipe {
    let action = AppSettings.shared.player.swipeAction
    switch action {
    case .off: return .none
    case .playNext: return .queue(action) { actions.playNextUndoable(song) }
    case .addToQueue: return .queue(action) { actions.addToQueueUndoable(song) }
    }
}

/// One song in a list, from the library or found online. A tap plays (or picks it while the list
/// is picking); a long press opens its menu; a swipe right plays it next or adds it to the queue,
/// as Settings say, on lists where a swipe does nothing else.
struct TrackRow: View {
    var track: LibraryTrack
    var lead: SongLead = .artwork
    /// Words under the title in place of "Artist • Album"; empty leaves the line out.
    var subtitle: String?
    var context = SongMenuContext()
    /// The row's key for picking: its id, or its playlist row on a playlist page.
    var selectKey: String?
    var swipe: SwipeKind = .queue
    /// Whether this list offers add: a find gets the add button in the row's status place.
    var offersAdd = false
    /// A list mixing library songs with finds, such as an album with songs found online: a find
    /// gets the add button whether or not the list offers it elsewhere.
    var ownership = false
    /// An album's main song, starred before its number.
    var highlighted = false
    var trailing: AnyView?
    /// A song found online turns into the library song it became, in the same place; the turned
    /// row draws as that song and does not turn again.
    var turns = true
    let onTap: () -> Void

    /// What a swipe does on this row.
    enum SwipeKind {
        case none
        /// Plays the song next or adds it to the queue, as Settings say.
        case queue
        case remove(() -> Void)
    }

    @Environment(Player.self) private var player
    @Environment(LibraryActions.self) private var actions
    @Environment(Downloads.self) private var downloads
    @Environment(Accounts.self) private var accounts
    @Environment(\.songSelection) private var selection
    @Environment(\.octoPalette) private var palette
    @Environment(\.dynamicTypeSize) private var textSize

    private var key: String { selectKey ?? track.id }
    private var song: Song { track.asSong }
    private var selecting: Bool { selection?.active == true }
    private var picked: Bool { selection?.isPicked(key) == true }
    /// Whether this row's song is the one playing: the queue holds a library song by its library
    /// id, the row by the same id.
    private var isNow: Bool {
        if let item = player.currentItem, item.trackId == track.id { return true }
        return player.current.map { $0.id == song.id && $0.isExternal == song.isExternal } ?? false
    }

    /// One stack whatever the row shows: a system list counts such rows without making them, where
    /// a bare choice between two views has it make every song of a library before the page opens.
    var body: some View {
        VStack(spacing: 0) {
            if turns && track.isFound {
                // The check has its moment first where the row offers the add button; once turned,
                // the row's menu, swipe and what plays are the library song's.
                FindSwap(track: track, offersAdd: offersAdd || ownership) { shown in
                    turned(shown)
                }
            } else {
                row
            }
        }
    }

    /// This row as it draws `shown`: the find itself, or the library song it became.
    private func turned(_ shown: LibraryTrack) -> TrackRow {
        var copy = self
        copy.turns = false
        copy.track = shown
        return copy
    }

    /// Whether the find has reached the library.
    private var adopted: Bool { track.isFound && downloads.phase(track.nativeId) == .done }

    /// What an add on a song found online does for this account.
    private var outsideAdd: OutsideAdd { accounts.family.outside.add }

    private var row: some View {
        Button {
            if selecting { selection?.toggle(key) } else { onTap() }
        } label: {
            face
                .octoOnSelectedFill(picked)
                .padding(.horizontal, ListRow.side)
                .padding(.vertical, 4)
                .frame(minHeight: 56)
                .contentShape(Rectangle())
                .opacity(outOfReach ? 0.4 : 1)
        }
        .buttonStyle(SqueezeStyle())
        .background {
            if picked {
                RoundedRectangle(cornerRadius: OctoRadius.row)
                    .fill(OctoColor.accentSelected)
                    .overlay {
                        RoundedRectangle(cornerRadius: OctoRadius.row)
                            .strokeBorder(LinearGradient(colors: [palette.color(.textPrimary).opacity(0.12), palette.shadowColor(0.25)],
                                                         startPoint: .top, endPoint: .bottom),
                                          lineWidth: 1)
                    }
                    .padding(.horizontal, ListRow.pickInset)
                    .padding(.vertical, 2)
            }
        }
        .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: OctoRadius.row))
        .contextMenu { SongMenuItems(subject: menuSubject) }
        .songSwipes(rowSwipe, enabled: !selecting)
        .accessibilityAddTraits(selecting && picked ? .isSelected : [])
        .accessibilityAction(named: "Play next") { actions.playNextUndoable(song) }
        .accessibilityAction(named: "Add to queue") { actions.addToQueueUndoable(song) }
    }

    private var menuSubject: SongSubject {
        var context = context
        if context.selectKey == nil, selection != nil { context.selectKey = key }
        return SongSubject(track: track, song: song, context: context, selection: selection)
    }

    private var rowSwipe: RowSwipe {
        switch swipe {
        case .none: .none
        case .queue: queueSwipe(for: song, actions: actions)
        case .remove(let run): .remove(run)
        }
    }

    /// With no connection, a song that cannot play is drawn faint.
    private var outOfReach: Bool { actions.state.isOutOfReach(track) }

    private var shownSubtitle: String {
        subtitle ?? songSubtitle(title: track.title, artist: track.artist, album: track.album, find: track.isFound)
    }

    private var face: some View {
        SongRowLayout(title: track.title, explicit: track.explicit == true, subtitle: shownSubtitle,
                      lengthMs: shownLengthMs(track.durationMs, learnedMs: player.learnedLengths[track.id].map(Int64.init))) {
            leadView
        } status: {
            RowStatusPlace(status: status, song: song, ownership: ownership)
        } trailing: {
            if let trailing { trailing }
        }
    }

    private var status: RowStatus {
        rowStatus(rowAddSign(isFind: track.isFound, adopted: adopted, offersAdd: offersAdd, add: outsideAdd), isFind: track.isFound,
                  ownership: ownership, downloaded: actions.state.kept(track.id)?.status == .done, onPhone: track.onPhone)
    }

    @ViewBuilder
    private var leadView: some View {
        switch lead {
        case .artwork:
            artwork
        case .ranked(let rank):
            HStack(spacing: 10) {
                Text("\(rank)")
                    .font(.octoCaption)
                    .foregroundStyle(OctoColor.textMuted)
                    .frame(width: 20, alignment: .trailing)
                artwork
            }
        case .number(let number):
            SongRowNumberLead(number: number, starred: highlighted, picked: picked, playingNow: isNow)
        }
    }

    private var artwork: some View {
        ArtCover(artwork: track.artwork, size: 44, radius: OctoRadius.artS)
            .accessibilityElement()
            .accessibilityLabel(notInLibraryText)
            .accessibilityHidden(rowAddSign(isFind: track.isFound, adopted: adopted, offersAdd: offersAdd, add: outsideAdd) != .spoken)
            .overlay {
                if picked || isNow {
                    ZStack {
                        RoundedRectangle(cornerRadius: OctoRadius.artS).fill(.black.opacity(0.5))
                        if picked {
                            IconView(.select, size: 22, color: OctoColor.textPrimary)
                        } else {
                            NowPlayingBars(playing: player.isPlaying)
                        }
                    }
                    .octoOverArt()
                }
            }
    }

}

/// A song row's sizes: its status place is as wide as the add button, and a numbered row's lead
/// holds the star place before the number.
enum SongRowMetrics {
    static let statusWidth: CGFloat = 40
    static let statusIcon: CGFloat = 18
    /// The filled arrow is drawn smaller than the outline cloud, so both carry the same weight.
    static let statusDisc: CGFloat = 15
    /// The length sits close to the status place, as the number sits close to the title.
    static let statusGap: CGFloat = 4
    static let starPlace: CGFloat = 14
    static let star: CGFloat = 12
    static let numberLead: CGFloat = starPlace + 20
}

/// The places every song row has, left to right: the lead (artwork, rank, or the star place and the
/// number), the title and the line under it, the length, the status place at the very end, then
/// the list's own end such as a drag handle. A list whose songs have no library status, such as the
/// queue, passes `EmptyView` and has no status place. At the accessibility text sizes the length, status and
/// end sit on a second line under the title, so none is cut beside it.
struct SongRowLayout<Lead: View, Status: View, Trailing: View>: View {
    let title: String
    let explicit: Bool
    let subtitle: String
    let lengthMs: Int64?
    @ViewBuilder let lead: () -> Lead
    @ViewBuilder let status: () -> Status
    @ViewBuilder var trailing: () -> Trailing
    @Environment(\.dynamicTypeSize) private var textSize

    private var stacksTail: Bool { songRowStacksTail(accessibilitySize: textSize.isAccessibilitySize) }

    var body: some View {
        HStack(alignment: stacksTail ? .top : .center, spacing: 12) {
            lead()
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 6) {
                    Text(title)
                        .font(.octoBodySmall)
                        .foregroundStyle(OctoColor.textPrimary)
                        .lineLimit(songRowTextLines(accessibilitySize: stacksTail))
                    if explicit { ExplicitMark().layoutPriority(1) }
                }
                if !subtitle.isEmpty {
                    Text(stacksTail ? stackedSubtitle(subtitle) : subtitle)
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textMuted)
                        .lineLimit(songRowTextLines(accessibilitySize: stacksTail))
                }
                if stacksTail {
                    HStack(spacing: 12) {
                        tail
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !stacksTail { tail }
        }
    }

    @ViewBuilder
    private var tail: some View {
        if let lengthMs {
            ZStack(alignment: .trailing) {
                Text(lengthSlotSample).hidden()
                Text(rowLength(lengthMs) ?? "")
            }
            .font(.octoCaption.monospacedDigit())
            .foregroundStyle(OctoColor.textMuted)
            .lineLimit(1)
        }
        if Status.self != EmptyView.self {
            status()
                .frame(width: SongRowMetrics.statusWidth, height: SongRowMetrics.statusWidth)
                .padding(.leading, lengthMs == nil ? 0 : SongRowMetrics.statusGap - 12)
        }
        trailing()
    }
}

extension SongRowLayout where Trailing == EmptyView {
    init(title: String, explicit: Bool, subtitle: String, lengthMs: Int64?,
         @ViewBuilder lead: @escaping () -> Lead, @ViewBuilder status: @escaping () -> Status) {
        self.init(title: title, explicit: explicit, subtitle: subtitle, lengthMs: lengthMs, lead: lead, status: status,
                  trailing: { EmptyView() })
    }
}

/// A numbered row's lead: the star place (the album's most popular song), then the number, or the
/// pick or playing mark in its place.
struct SongRowNumberLead: View {
    let number: Int?
    var starred = false
    var picked = false
    var playingNow = false
    @Environment(Player.self) private var player

    var body: some View {
        HStack(spacing: 0) {
            ZStack {
                if starred {
                    IconView(.starFilled, size: SongRowMetrics.star, color: OctoColor.complement)
                        .accessibilityLabel("Most popular")
                }
            }
            .frame(width: SongRowMetrics.starPlace, alignment: .trailing)
            ZStack(alignment: .trailing) {
                if picked {
                    IconView(.select, size: 22, color: OctoColor.selectedWords)
                } else if playingNow {
                    NowPlayingBars(playing: player.isPlaying, size: 14)
                } else {
                    Text(number.map(String.init) ?? "")
                        .font(.octoCaption.monospacedDigit())
                        .foregroundStyle(OctoColor.textMuted)
                        .lineLimit(1)
                }
            }
            .frame(maxWidth: .infinity, alignment: .trailing)
        }
        .frame(width: SongRowMetrics.numberLead)
    }
}

/// The one place a song row says what the song is to the library (`RowStatus`). In a list mixing
/// library songs with finds (`ownership`), an added find's check has its moment, then turns into
/// the cloud.
struct RowStatusPlace: View {
    let status: RowStatus
    let song: Song
    var ownership = false

    var body: some View {
        switch status {
        case .add:
            if ownership {
                FindSlot(serverId: findServerId(song.id)) {
                    AddToLibraryButton(song: song, size: SongRowMetrics.statusWidth, iconSize: 22)
                } heart: { _ in
                    cloud
                }
            } else {
                AddToLibraryButton(song: song, size: SongRowMetrics.statusWidth, iconSize: 22)
            }
        case .downloaded:
            IconView(.downloaded, size: SongRowMetrics.statusDisc, color: OctoColor.textMuted)
                .accessibilityLabel("Downloaded")
        case .cloud:
            cloud
        case .empty:
            Color.clear
        }
    }

    private var cloud: some View {
        IconView(.cloud, size: SongRowMetrics.statusIcon, color: OctoColor.textMuted)
            .accessibilityLabel("Streams from your server")
    }
}

/// One song as the server lists it, in a list. Tapping plays `list` from this song; holding opens
/// its menu; swiping right puts it next in the queue.
struct SongRow: View {
    let song: Song
    let list: [Song]
    let position: Int
    var showsCover = true
    var number: Int?
    /// Words under the title in place of "Artist • Album".
    var subtitle: String?
    /// Whether this list offers add: a find gets the add button in the row's status place.
    var offersAdd = false
    /// A place in a ranking, shown before the artwork.
    var rank: Int?
    /// The words under the title for the song the row shows, in place of `subtitle`, so a find
    /// that turns into its library song says the library song's.
    var describe: ((Song) -> String)?
    /// Stars the album's main song, before its number.
    var highlight = false
    /// A list mixing library songs with finds: a find gets the add button whether or not the list
    /// offers it elsewhere.
    var ownership = false
    /// What a tap does in place of playing `list` from this song.
    var tap: (() -> Void)?
    /// Where the row's menu was opened from.
    var context = SongMenuContext()
    /// The name of the list the song plays in, for the queue's headings.
    var listName: String?
    @Environment(Player.self) private var player
    @Environment(Router.self) private var router
    @Environment(Downloads.self) private var downloads
    @Environment(Accounts.self) private var accounts
    @Environment(LibraryActions.self) private var actions
    @Environment(\.songSelection) private var selection
    @Environment(\.octoPalette) private var palette
    @Environment(\.dynamicTypeSize) private var textSize

    /// The row is picked by the song it was given, whichever song it shows.
    private var key: String { song.id }
    private var selecting: Bool { selection?.active == true }
    private var picked: Bool { selection?.isPicked(key) == true }

    var body: some View {
        if song.isExternal {
            FindSwap(find: song, offersAdd: offersAdd || ownership) { shown in line(shown) }
        } else {
            line(song)
        }
    }

    private func line(_ shown: Song) -> some View {
        Button {
            if selecting {
                selection?.toggle(key)
            } else if let tap {
                tap()
            } else {
                player.play(list, from: position, source: .played(listName))
            }
        } label: {
            SongRowLayout(title: shown.title, explicit: shown.explicitStatus == "explicit",
                          subtitle: describe?(shown) ?? subtitle ?? songSubtitle(shown), lengthMs: lengthMs(shown)) {
                lead(shown)
            } status: {
                RowStatusPlace(status: status(shown), song: shown, ownership: ownership)
            }
            .octoOnSelectedFill(picked)
            .padding(.horizontal, ListRow.side)
            .padding(.vertical, 4)
            .frame(minHeight: 56)
            .contentShape(Rectangle())
            // With no connection, a song that cannot play is drawn faint.
            .opacity(actions.state.isOutOfReach(actions.state.provisional(shown)) ? 0.4 : 1)
        }
        .buttonStyle(SqueezeStyle())
        .background {
            if picked {
                RoundedRectangle(cornerRadius: OctoRadius.row)
                    .fill(OctoColor.accentSelected)
                    .overlay {
                        RoundedRectangle(cornerRadius: OctoRadius.row)
                            .strokeBorder(LinearGradient(colors: [palette.color(.textPrimary).opacity(0.12), palette.shadowColor(0.25)],
                                                         startPoint: .top, endPoint: .bottom),
                                          lineWidth: 1)
                    }
                    .padding(.horizontal, ListRow.pickInset)
                    .padding(.vertical, 2)
            }
        }
        .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: OctoRadius.row))
        .contextMenu { SongMenuItems(subject: menuSubject(shown)) }
        .songSwipes(queueSwipe(for: shown, actions: actions), enabled: !selecting)
        .accessibilityAddTraits(selecting && picked ? .isSelected : [])
        .accessibilityAction(named: "Play next") { actions.playNextUndoable(shown) }
        .accessibilityAction(named: "Add to queue") { actions.addToQueueUndoable(shown) }
    }

    /// The length learned by playing, when the listing was off, else the listed one.
    private func lengthMs(_ shown: Song) -> Int64 {
        let listedMs = shown.isExternal ? knownLengthMs(shown) : Int64(max(shown.duration, 0)) * 1_000
        let learned = (player.learnedLengths[actions.state.libraryId(shown) ?? shown.id] ?? player.learnedLengths[shown.id])
            .map(Int64.init)
        return shownLengthMs(listedMs, learnedMs: learned)
    }

    private func status(_ shown: Song) -> RowStatus {
        let track = actions.state.provisional(shown)
        return rowStatus(sign(shown), isFind: shown.isExternal, ownership: ownership,
                         downloaded: actions.state.kept(track.id)?.status == .done, onPhone: track.onPhone)
    }

    /// The song's menu, which offers Select on a list that can pick.
    private func menuSubject(_ shown: Song) -> SongSubject {
        var context = context
        if context.selectKey == nil, selection != nil { context.selectKey = key }
        return SongSubject(track: actions.state.provisional(shown), song: shown, context: context, selection: selection)
    }

    /// What an add on a song found online does for this account.
    private var outsideAdd: OutsideAdd { accounts.family.outside.add }

    /// How the row says its song is not in the library.
    private func sign(_ shown: Song) -> AddSign {
        rowAddSign(isFind: shown.isExternal, adopted: downloads.phase(shown.id) == .done, offersAdd: offersAdd, add: outsideAdd)
    }

    /// Whether the shown song is the one playing. A song from the server carries the server's id
    /// while the queue holds a library song by its library id, so both are compared.
    private func isCurrent(_ shown: Song) -> Bool {
        if player.current?.id == shown.id || player.current?.id == song.id { return true }
        guard let playing = player.currentItem?.trackId else { return false }
        return [shown, song].contains { playing == $0.id || playing == actions.state.libraryId($0) }
    }

    @ViewBuilder
    private func lead(_ shown: Song) -> some View {
        if showsCover {
            HStack(spacing: 10) {
                if let rank {
                    Text("\(rank)")
                        .font(.octoCaption.monospacedDigit())
                        .foregroundStyle(OctoColor.textMuted)
                        .frame(width: 20, alignment: .trailing)
                }
                BadgedCover(id: shown.coverArt, size: 44, radius: OctoRadius.artS, external: sign(shown) == .spoken)
                    .overlay {
                        if picked || isCurrent(shown) {
                            ZStack {
                                RoundedRectangle(cornerRadius: OctoRadius.artS).fill(.black.opacity(0.5))
                                if picked {
                                    IconView(.check, size: 20, color: OctoColor.textPrimary)
                                } else {
                                    NowPlayingBars(playing: player.isPlaying)
                                }
                            }
                            .octoOverArt()
                        }
                    }
            }
        } else {
            SongRowNumberLead(number: number, starred: highlight, picked: picked, playingNow: isCurrent(shown))
        }
    }
}

/// An album as a card: square cover, title and artist. A library album opens its menu on a long
/// press; one found online says so to VoiceOver and shows how much of it the library has.
struct AlbumCard: View {
    let album: Album
    var width: CGFloat = 150
    /// The library's album, for its menu.
    var library: LibraryAlbum?
    @Environment(LibraryActions.self) private var actions

    var body: some View {
        let card = NavigationLink(value: Route.album(album)) {
            VStack(alignment: .leading, spacing: 8) {
                BadgedCover(id: album.coverArt, size: width, external: album.isExternal)
                VStack(alignment: .leading, spacing: 1) {
                    Text(album.name)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(OctoColor.textPrimary)
                        .lineLimit(1)
                    Text(album.byline)
                        .font(.octoCaption)
                        .foregroundStyle(OctoColor.textMuted)
                        .lineLimit(1)
                    if album.isExternal, let owned = album.ownedCount, owned > 0, owned < album.songCount {
                        Text("\(owned) of \(album.songCount) in your library")
                            .font(.octoCaption)
                            .foregroundStyle(OctoColor.textMuted)
                            .lineLimit(1)
                    }
                }
            }
            .frame(width: width, alignment: .leading)
        }
        .buttonStyle(PressScale(scale: 0.97))
        card
            .contextMenu {
                if !album.isExternal { CollectionMenuItems(subject: .album(library ?? actions.state.provisionalAlbum(album))) }
            }
            .onAppear { if let id = library?.id { actions.loadAlbumFacts(id) } }
    }
}

/// An album card that fills its grid cell.
struct GridAlbumCard: View {
    let album: LibraryAlbum

    var body: some View {
        GeometryReader { box in AlbumCard(album: album.asAlbum, width: box.size.width, library: album) }
            .aspectRatio(0.78, contentMode: .fit)
    }
}

/// A song as a card, for shelves of songs: tap plays, long press opens its menu.
struct SongCard: View {
    let song: Song
    let list: [Song]
    let position: Int
    var width: CGFloat = 150
    @Environment(Player.self) private var player
    @Environment(LibraryActions.self) private var actions

    var body: some View {
        let track = actions.state.provisional(song)
        Button { player.play(list, from: position) } label: {
            VStack(alignment: .leading, spacing: 8) {
                BadgedCover(id: song.coverArt, size: width, external: song.isExternal)
                VStack(alignment: .leading, spacing: 1) {
                    HStack(spacing: 5) {
                        Text(song.title).font(.system(size: 14, weight: .semibold)).lineLimit(1)
                        if song.explicitStatus == "explicit" { ExplicitMark(size: 12) }
                    }
                    HStack(spacing: 4) {
                        Text(song.byline).font(.octoCaption).foregroundStyle(OctoColor.textMuted).lineLimit(1)
                        if actions.state.isDownloaded(track) {
                            IconView(.downloaded, size: 12, color: OctoColor.textMuted)
                                .accessibilityLabel("Downloaded")
                        } else if !track.onPhone && !track.isFound {
                            IconView(.cloud, size: 12, color: OctoColor.textMuted)
                                .accessibilityLabel("Streams from your server")
                        }
                    }
                }
            }
            .frame(width: width, alignment: .leading)
            .opacity(actions.state.isOutOfReach(track) ? 0.4 : 1)
        }
        .buttonStyle(PressScale(scale: 0.97))
        .contextMenu { SongMenuItems(subject: SongSubject(track: track, song: song)) }
    }
}

/// A station or a Made for you list. With `open`, tapping opens its songs and the round play
/// button on its cover plays them at once; without, as for an internet radio station added to the
/// server, which has no list, tapping plays it. It dims while it starts.
struct StationCard: View {
    let name: String
    let coverArt: String?
    var songCount: Int?
    var loading = false
    /// The page of its songs.
    var open: Route?
    let play: () -> Void

    private static let size: CGFloat = 150

    var body: some View {
        if let open {
            NavigationLink(value: open) { card }
                .buttonStyle(PressScale(scale: 0.97))
                .accessibilityHint("Open \(name)")
                .overlay(alignment: .topLeading) {
                    playButton.frame(width: Self.size, height: Self.size, alignment: .bottomTrailing)
                }
        } else {
            Button(action: play) { card }
                .buttonStyle(PressScale(scale: 0.97))
        }
    }

    private var card: some View {
        VStack(alignment: .leading, spacing: 8) {
            Cover(id: coverArt, size: Self.size)
            Text(name).font(.system(size: 14, weight: .semibold)).foregroundStyle(OctoColor.textPrimary).lineLimit(1)
            if let songCount {
                Text(songCount == 1 ? "1 song" : "\(songCount) songs")
                    .font(.octoBodySmall)
                    .foregroundStyle(OctoColor.textSecondary)
            }
        }
        .frame(width: Self.size, alignment: .leading)
        .opacity(loading ? 0.5 : 1)
    }

    /// Plays the list at once, a spinner in its place while it starts. The glass circle is smaller
    /// than the 44 by 44 points it answers taps across.
    private var playButton: some View {
        Button(action: play) {
            ZStack {
                if loading {
                    LoadingSpinner(size: 18)
                } else {
                    Image(systemName: "play.fill").font(.system(size: 15, weight: .semibold))
                }
            }
            .frame(width: 22, height: 22)
            .foregroundStyle(OctoColor.textPrimary)
            .padding(8)
            .octoGlass(Circle(), interactive: true)
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(loading)
        .padding(4)
        .accessibilityLabel("Play \(name)")
    }
}

/// An artist as a circle with the name under it. A library artist opens its menu on a long
/// press; one only on the server opens as the server has it, with no plus (never added itself).
struct ArtistCircle: View {
    let id: String
    let name: String
    let coverArt: String?
    var size: CGFloat = 96
    var external = false
    var library: LibraryArtist?
    @Environment(LibraryActions.self) private var actions

    var body: some View {
        NavigationLink(value: external ? Route.onlineArtist(id: id, name: name) : Route.artist(id: id, name: name)) {
            VStack(spacing: 8) {
                BadgedCover(id: coverArt, size: size, radius: size / 2, external: external)
                Text(name).font(.octoCaption).foregroundStyle(OctoColor.textPrimary).lineLimit(1).frame(width: size)
            }
        }
        .buttonStyle(PressScale(scale: 0.97))
        .contextMenu { if let library { CollectionMenuItems(subject: .artist(library)) } }
    }
}

/// An artist line: round picture, name, album count. A long press opens the artist's menu.
struct ArtistRow: View {
    let artist: LibraryArtist
    @Environment(LibraryActions.self) private var actions

    var body: some View {
        NavigationLink(value: Route.artist(id: artist.id, name: artist.name)) {
            HStack(spacing: 12) {
                ArtCover(artwork: artist.artwork, size: 48, radius: 24)
                VStack(alignment: .leading, spacing: 2) {
                    Text(artist.name).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary).lineLimit(1)
                    Text(albumsCount(artist.albumCount)).font(.octoCaption).foregroundStyle(OctoColor.textMuted)
                }
                Spacer(minLength: 0)
            }
            .padding(.horizontal, ListRow.side)
            .padding(.vertical, 4)
            .frame(minHeight: 64)
            .contentShape(Rectangle())
        }
        .buttonStyle(SqueezeStyle())
        .contentShape(.contextMenuPreview, RoundedRectangle(cornerRadius: OctoRadius.row))
        .contextMenu { CollectionMenuItems(subject: .artist(artist)) }
    }
}

/// A playlist's picture: its first cover, or with four, a 2 by 2 grid of quarter-size covers.
struct PlaylistCover: View {
    let covers: [String]
    var size: CGFloat
    var radius: CGFloat = OctoRadius.artS
    var notice: String?
    /// The list itself, for its designed cover; without it the mosaic is drawn.
    var id: String?
    var name = ""
    var footer: String?
    var line: String? = playlistCoverLine

    var body: some View {
        if AppSettings.shared.playlistCovers == .designed, let id {
            DesignedCover(id: id, name: name, covers: covers, size: size, radius: radius, line: line, footer: footer,
                          glyph: playlistGlyph(octoNotice: notice))
        } else {
            mosaic
        }
    }

    /// The covers of its first albums in a square.
    private var mosaic: some View {
        ZStack {
            if covers.count >= 4 {
                VStack(spacing: 0) {
                    HStack(spacing: 0) { quarter(0); quarter(1) }
                    HStack(spacing: 0) { quarter(2); quarter(3) }
                }
            } else {
                ArtCover(artwork: covers.first, size: size, radius: 0)
            }
            if let glyph = noticeGlyph {
                Rectangle().fill(.black.opacity(0.35))
                IconView(glyph, size: size * 0.36, color: .white)
            }
        }
        .frame(width: size, height: size)
        .background(OctoColor.backgroundTertiary)
        .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        .overlay {
            if size >= 96 || covers.count >= 4 {
                RoundedRectangle(cornerRadius: radius, style: .continuous).strokeBorder(OctoInkColor.quaternary, lineWidth: 1)
            }
        }
    }

    /// Octo's own lists draw their kind: the review list a magnifier, the duplicates list two
    /// squares, a liked list a heart.
    private var noticeGlyph: OctoIcon? {
        switch notice {
        case "review": .search
        case "duplicates": .copy
        case "liked": .liked
        default: nil
        }
    }

    private func quarter(_ index: Int) -> some View {
        ArtCover(artwork: covers[index], size: size / 2, radius: 0)
    }
}

extension PlaylistCover {
    init(playlist: PlaylistSummary, size: CGFloat, radius: CGFloat = OctoRadius.artS) {
        self.init(covers: playlist.covers, size: size, radius: radius, notice: playlist.octoNotice, id: playlist.id, name: playlist.name,
                  footer: playlistCoverFooter(playlist.songCount))
    }
}

/// A playlist line: its picture, the name, and a line under it with a cloud for one kept with
/// the server.
struct PlaylistLine<Picture: View>: View {
    let name: String
    var subtitle: String?
    var onServer = false
    @ViewBuilder var picture: Picture

    var body: some View {
        HStack(spacing: 14) {
            picture.frame(width: 56, height: 56)
            VStack(alignment: .leading, spacing: 2) {
                Text(name).font(.octoBodySmall).foregroundStyle(OctoColor.textPrimary).lineLimit(1)
                if subtitle != nil || onServer {
                    HStack(spacing: 4) {
                        if let subtitle { Text(subtitle).font(.octoCaption).foregroundStyle(OctoColor.textMuted).lineLimit(1) }
                        if onServer {
                            IconView(.cloud, size: 14, color: OctoColor.textMuted)
                                .accessibilityLabel("On your server")
                        }
                    }
                }
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, ListRow.side)
        .padding(.vertical, 4)
        .frame(minHeight: 72)
        .contentShape(Rectangle())
    }
}

/// A titled row of cards that scrolls sideways. A title that leads to its own page carries a
/// chevron.
struct Shelf<Content: View>: View {
    let title: String
    var destination: Route?
    @ViewBuilder var content: Content

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Group {
                if let destination {
                    NavigationLink(value: destination) {
                        HStack(spacing: 2) {
                            Text(title).font(.octoSection)
                            IconView(.chevron, size: 20, color: OctoColor.textMuted)
                        }
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("Open \(title)")
                } else {
                    Text(title).font(.octoSection)
                }
            }
            .padding(.horizontal, 20)
            .padding(.top, 18)
            .padding(.bottom, 10)
            ScrollView(.horizontal) {
                LazyHStack(alignment: .top, spacing: 14) { content }
                    .scrollTargetLayout()
                    .padding(.horizontal, 20)
            }
            .scrollIndicators(.hidden)
            .scrollTargetBehavior(.viewAligned)
            .clipped()
        }
    }
}

/// Play and Shuffle side by side, as glass capsules of equal width.
struct PlayButtons: View {
    let songs: [Song]
    /// The name of the list, for the queue's headings.
    var listName: String?
    @Environment(Player.self) private var player

    var body: some View {
        PlayShuffle(enabled: !songs.isEmpty) { player.play(songs, source: .played(listName)) } shuffle: {
            player.play(songs, source: .played(listName), shuffled: true)
        }
    }
}

/// A message in place of a page that could not load, with Try again.
struct LoadFailed: View {
    let message: String
    let retry: () async -> Void

    var body: some View {
        FailedView(message: message) { Task { await retry() } }
    }
}

extension Int {
    /// "1 hr 12 min" or "48 min", for an album's or playlist's length.
    var spokenLength: String { asLength(self) }
}

extension LibraryState {
    /// A library album as a plain server album shows it, before the library is asked.
    func provisionalAlbum(_ album: Album) -> LibraryAlbum {
        let source = library.serverInUse ?? ""
        let prefixed: (String?) -> String = { id in
            guard let id, !id.isEmpty else { return "" }
            return id.hasPrefix(source + ":") ? id : "\(source):\(id)"
        }
        let art = artworkOf(cover: album.coverArt, source: source)
        let isLibraryId = album.id.hasPrefix(source + ":") || source.isEmpty
        return LibraryAlbum(
            id: isLibraryId ? album.id : prefixed(album.id), sourceId: source,
            nativeId: isLibraryId ? String(album.id.dropFirst(source.isEmpty ? 0 : source.count + 1)) : album.id,
            title: album.name, searchKey: searchKey(album.name), sortKey: sortKey(album.name), artist: album.byline,
            artistId: prefixed(album.artistId), year: album.year, songCount: album.songCount,
            durationMs: Int64(album.duration) * 1_000, addedAt: 0, artwork: art)
    }
}

/// How far list rows sit from the screen's sides: songs, artists and playlists run close to the
/// edges, and a picked row's pill closer still.
enum ListRow {
    static let side: CGFloat = 12
    static let pickInset: CGFloat = 4
}
