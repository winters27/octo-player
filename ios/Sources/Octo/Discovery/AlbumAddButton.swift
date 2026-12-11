import OctoKit
import SwiftUI

/// The add button in the bottom right of an album card's cover, for an album on the server not
/// wholly in the library: a glass disc holding a plus that asks for the whole album (or the songs
/// the library lacks), which becomes the download ring, then the check, then fades. A tap on it
/// never opens the card, in any state; a failed one asks again; one on its way follows it in the
/// server downloads sheet. An account whose add does not download (a family save, or a server that
/// does not save songs found online) gets none.
struct AlbumAddButton: View {
    let albumId: String
    let title: String
    let songCount: Int
    let ownedCount: Int?
    @Environment(Downloads.self) private var downloads
    @Environment(Discovery.self) private var discovery
    @Environment(Router.self) private var router
    @Environment(Accounts.self) private var accounts
    @Environment(\.octoReduceMotion) private var calm
    @State private var doneAtFirst: Bool?
    @State private var held = false

    /// The glass disc, the area a finger can press (hanging over the cover from its corner), how
    /// far in the disc sits, the ring inside it (the song button's), and the plus at rest, the
    /// size the ring draws its own plus, so the ring appears around it with no jump.
    private static let disc: CGFloat = 30
    private static let target: CGFloat = 44
    private static let inset: CGFloat = 6
    private static let ring: CGFloat = 24
    private static let glyph: CGFloat = 12

    var body: some View {
        if !albumAddShown(accounts.family.outside.add) {
            EmptyView()
        } else if let known = downloads.albumFindIds, let asks = downloads.albumAsks {
            face(ids: known[albumId] ?? [], lastAsk: asks[albumId])
        }
        // Unknown until the finds asked for have been read once: nothing drawn, and nothing
        // decided about the check, so a card never replays it.
    }

    private func face(ids: Set<String>, lastAsk: Set<String>?) -> some View {
        let missing = albumMissing(expected: downloads.expectedAlbums[albumId], lastAsk: lastAsk, songCount: songCount,
                                   ownedCount: ownedCount)
        let phase = albumAddPhase(missing: missing, asked: ids.map { downloads.phase($0) }, asking: downloads.askingAlbums.contains(albumId))
        let done = phase == .done
        let shows = albumButtonShows(done: done, doneAtFirst: doneAtFirst ?? done, held: held)
        let failed = { if case .failed = phase { true } else { false } }()
        let follows = downloads.keepsLog && !ids.isEmpty && phase != .none && !done && !failed
        let partly = (ownedCount ?? 0) > 0
        let acts = shows && (phase == .none || failed || follows)
        // Always enabled, so the press is always taken and never reaches the link under it;
        // without an action the tap does nothing and VoiceOver hears no button.
        return Button {
            guard acts else { return }
            if follows, let first = ids.sorted().first {
                router.showServerDownloads(songId: first)
            } else {
                Task { await downloads.addOutsideAlbum(albumId, title: title, songs: { try await discovery.album(albumId)?.songs.map(\.asSong) ?? [] }) }
            }
        } label: {
            ZStack {
                switch phase {
                case .none:
                    Image(systemName: "plus").font(.system(size: Self.glyph, weight: .regular)).foregroundStyle(.white)
                case .failed:
                    DownloadAlert(ink: .white).frame(width: Self.ring, height: Self.ring)
                default:
                    DownloadRing(phase: phase, calm: calm, ink: .white).frame(width: Self.ring, height: Self.ring).id(albumId)
                }
            }
            .frame(width: Self.disc, height: Self.disc)
            .octoGlass(Circle(), film: .black.opacity(0.42), interactive: true)
            .padding(.trailing, Self.inset)
            .padding(.bottom, Self.inset)
            .frame(width: Self.target, height: Self.target, alignment: .bottomTrailing)
            .contentShape(Rectangle())
        }
        .buttonStyle(NoPress())
        .opacity(shows ? 1 : 0)
        .allowsHitTesting(shows)
        .animation(calm ? nil : .easeInOut(duration: Double(swapFadeDurationMs) / 1_000), value: shows)
        .accessibilityLabel(partly ? addMissingLabel(missing) : "Add the album to your library")
        .accessibilityValue(phase.spoken)
        .accessibilityHint(failed ? "Tries again" : follows ? "Shows it in the server's downloads" : "")
        .accessibilityRemoveTraits(acts ? [] : .isButton)
        .accessibilityHidden(!shows)
        .onAppear { if doneAtFirst == nil { doneAtFirst = done } }
        .task(id: ids.sorted()) {
            let releases = ids.map { downloads.showing($0) }
            defer { releases.forEach { $0() } }
            try? await Task.sleep(for: .seconds(86_400 * 365))
        }
        .task(id: done) {
            guard done else {
                held = false
                return
            }
            guard doneAtFirst == false, !held else { return }
            try? await Task.sleep(for: .milliseconds(checkMomentMs))
            guard !Task.isCancelled else { return }
            held = true
        }
    }
}
