// What an artist's page uses to fill in while its server is still finding their albums: the view that
// asks again while the page is in front, and the note of which cards are on screen.
import OctoKit
import SwiftUI

/// Asks again while `answer` says more albums are coming, only while the page is in front and the app is
/// open. A view of its own, so the page is not laid out again whenever those change.
struct AlbumsFollow<Answer>: View {
    let answer: Answer?
    let round: Int
    let moreComing: (Answer) -> Bool
    let ask: () async -> Answer?
    let show: (Answer) -> Void
    @Environment(\.tabWake) private var tabWake
    @Environment(\.shellAwake) private var fallbackAwake
    @Environment(\.scenePhase) private var scenePhase

    private struct Turn: Hashable {
        let round: Int
        let open: Bool
    }

    var body: some View {
        let awake = tabWake?.awake ?? fallbackAwake
        Color.clear
            .accessibilityHidden(true)
            .task(id: Turn(round: round, open: awake && scenePhase != .background && answer.map(moreComing) == true)) {
                guard awake, scenePhase != .background, let answer else { return }
                await followAlbums(answer, moreComing: moreComing, ask: ask, show: show)
            }
    }
}

/// Which album cards are on screen, noted as they scroll. Nothing watches it, so noting a card draws nothing.
@MainActor
final class AlbumSights<Shelf: Hashable> {
    private var sights: [Shelf: ShelfSight] = [:]
    private var afterSeen: [String: Bool] = [:]
    private var scrolls = true
    /// Whether albums are waiting for their place to leave the screen; nothing is compared while none are.
    var waiting = false

    func note(_ shelf: Shelf, _ sight: ShelfSight, join: () -> Void) {
        sights[shelf] = sight
        if waiting { join() }
    }

    func noteAfter(_ section: String, _ seen: Bool, join: () -> Void) {
        afterSeen[section] = seen
        if waiting { join() }
    }

    func noteScrolls(_ now: Bool) { scrolls = now }

    func seen(_ order: [Shelf]) -> ShelvesSeen<Shelf> {
        shelvesSeen(sights, order: order, after: afterSeen.values.contains(true), scrolls: scrolls)
    }
}

/// The height a shelf's title takes above its cards.
private let shelfTitleRoom: CGFloat = 64

extension View {
    func notesAlbums(cards: Int, columns: Int, screenBottom: CGFloat, spacing: CGFloat = 18, _ note: @escaping (ShelfSight) -> Void) -> some View {
        onGeometryChange(for: ShelfSight.self) { proxy in
            let frame = proxy.frame(in: .global)
            return ShelfSight(top: frame.minY, bottom: frame.maxY, screen: 0...max(1, screenBottom), cards: cards, columns: columns,
                              spacing: spacing, titleRoom: shelfTitleRoom)
        } action: { note($0) }
    }

    func notesReached(screenBottom: CGFloat, _ note: @escaping (Bool) -> Void) -> some View {
        onGeometryChange(for: Bool.self) { $0.frame(in: .global).minY < screenBottom } action: { note($0) }
    }
}
