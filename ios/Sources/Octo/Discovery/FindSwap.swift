import OctoKit
import SwiftUI

/// A row for a song found online that turns into the library song it became, in the same place
/// and at the same height. Where the row has the add button, the check has its moment first; the
/// turn fades only for a row that showed the find, and not with reduced motion. Works for a song
/// as the server lists it and for a library row of a find.
struct FindSwap<Item, Content: View>: View {
    let find: Item
    /// The find's id on the server, which the downloads know it by.
    let serverId: String
    let offersAdd: Bool
    /// How long the check holds before the turn.
    var holdMs = checkHoldMs
    /// The library song a find became, by its library id, as last read; nil until read.
    let libraryItem: @MainActor (Downloads, String) -> Item?
    let key: (Item) -> String
    @ViewBuilder let content: (Item) -> Content
    @Environment(Downloads.self) private var downloads
    @Environment(Accounts.self) private var accounts
    @Environment(\.octoReduceMotion) private var calm
    @State private var face: FindFace?
    @State private var sawFind = false

    var body: some View {
        let libraryId = downloads.adoptions?[serverId]
        let known: Bool? = downloads.adoptions.map { _ in libraryId != nil }
        let next = nextFindFace(face, adopted: known, offersAdd: offersAdd, add: accounts.family.outside.add)
        let library = next == .library ? libraryId.flatMap { libraryItem(downloads, $0) } : nil
        let shown = library ?? find
        let fade = swapFadeMs(sawFind: sawFind || next == .find, calm: calm)
        ZStack {
            content(shown)
                .id(key(shown))
                .transition(.opacity)
        }
        .animation(fade > 0 ? .easeInOut(duration: Double(fade) / 1_000) : nil, value: key(shown))
        .onChange(of: next, initial: true) { _, value in
            face = value
            if value == .find { sawFind = true }
            // Looked up from the check on, so it is ready when the row turns.
            if value == .check || value == .library, let libraryId { downloads.lookUpLibrarySong(libraryId) }
        }
        .task(id: next == .check) {
            guard next == .check else { return }
            try? await Task.sleep(for: .milliseconds(holdMs))
            guard !Task.isCancelled else { return }
            face = afterCheck(face)
        }
    }
}

extension FindSwap where Item == Song {
    /// A find as the server lists it.
    init(find: Song, offersAdd: Bool, holdMs: Int = checkHoldMs, @ViewBuilder content: @escaping (Song) -> Content) {
        self.init(find: find, serverId: findServerId(find.id), offersAdd: offersAdd, holdMs: holdMs,
                  libraryItem: { $0.librarySong($1) }, key: \.id, content: content)
    }
}

extension FindSwap where Item == LibraryTrack {
    /// A find as a library row.
    init(track: LibraryTrack, offersAdd: Bool, @ViewBuilder content: @escaping (LibraryTrack) -> Content) {
        self.init(find: track, serverId: track.nativeId, offersAdd: offersAdd, libraryItem: { $0.libraryTrack($1) }, key: \.id,
                  content: content)
    }
}

/// The mark just after a song's number in a list mixing library songs with songs found online: the
/// cloud for a song in the library (the arrow for one kept on the phone), the add button for one
/// that is not. Once added, the button's check has its moment, then turns into the cloud.
struct OwnershipMark: View {
    let song: Song
    let track: LibraryTrack
    @Environment(LibraryActions.self) private var actions

    var body: some View {
        ZStack {
            if song.isExternal {
                FindSlot(serverId: findServerId(song.id)) {
                    AddToLibraryButton(song: song, size: 32, iconSize: 20)
                } heart: { _ in
                    cloud
                }
            } else if track.onPhone || actions.state.kept(track.id)?.status == .done {
                IconView(.downloaded, size: 18, color: OctoColor.textMuted)
                    .accessibilityLabel("Downloaded")
            } else {
                cloud
            }
        }
        .frame(width: 32, height: 32)
    }

    private var cloud: some View {
        IconView(.cloud, size: 18, color: OctoColor.textMuted)
            .accessibilityLabel("Streams from your server")
    }
}

/// A player slot for a song found online: shows the add button until adopted, holds the check for
/// `holdMs`, then turns in place into the library song's heart without waiting on a DB song lookup.
/// Empty until `downloads.adoptions` has loaded once, so an already-owned song never flashes the check.
struct FindSlot<Add: View, Heart: View>: View {
    let serverId: String
    var holdMs = checkMomentMs
    @ViewBuilder let add: () -> Add
    @ViewBuilder let heart: (String) -> Heart
    @Environment(Downloads.self) private var downloads
    @Environment(Accounts.self) private var accounts
    @Environment(\.octoReduceMotion) private var calm
    @State private var face: FindFace?
    @State private var sawFind = false

    var body: some View {
        let libraryId = downloads.adoptions?[serverId]
        let known: Bool? = downloads.adoptions.map { _ in libraryId != nil }
        let next = nextFindFace(face, adopted: known, offersAdd: true, add: accounts.family.outside.add)
        let slot: Int = switch next {
        case nil: 0
        case .find, .check: 1
        case .library: libraryId != nil ? 2 : 0
        }
        let fade = swapFadeMs(sawFind: sawFind || next == .find, calm: calm)
        ZStack {
            if slot == 1 {
                add().id("add").transition(.opacity)
            } else if slot == 2, let libraryId {
                heart(libraryId).id("heart").transition(.opacity)
            } else {
                Color.clear.id("empty")
            }
        }
        .animation(fade > 0 ? .easeInOut(duration: Double(fade) / 1_000) : nil, value: slot)
        .onChange(of: next, initial: true) { _, value in
            face = value
            if value == .find { sawFind = true }
        }
        .task(id: next == .check) {
            guard next == .check else { return }
            try? await Task.sleep(for: .milliseconds(holdMs))
            guard !Task.isCancelled else { return }
            face = afterCheck(face)
        }
    }
}

/// The server's id for a song: a queued find's id less its `find:` mark, else the id as it is.
func findServerId(_ id: String) -> String {
    isFind(id) ? String(id.dropFirst(findPrefix.count)) : id
}
