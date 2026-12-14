import AVFoundation
import MediaPlayer
import OctoKit
import SwiftUI
import Synchronization
import UIKit

/// The pictures library rows carry (`LibraryTrack.artwork` and the like): covers from the server
/// in use, found online or painted by Octo, and covers inside the phone's own music. Server covers
/// are kept on disk under what the picture is, never its signed address; a server's stand-in
/// picture is let go and the cover's fallback drawn instead.
actor ArtworkCache {
    static let shared = ArtworkCache()

    private let memory = NSCache<NSString, UIImage>()
    /// The memory's delegate, kept here since the cache does not keep it, with the ledger of what
    /// the decoded pictures hold.
    private let evictions = PictureEvictions(cost: { ($0 as? UIImage).map { PictureBudget.cost($0) } ?? 0 })
    /// The ledger of the one `ArtworkCache`, once it is made, for the memory log.
    private static let ledger = Mutex<PictureLedger?>(nil)
    private let folder: URL
    /// Downloads the server answered with its stand-in this run, by their disk key; the newest
    /// 4,096.
    private nonisolated let standIns = Mutex(CappedSet<String>(capacity: PictureBudget.standInsKept))
    private var loading: [String: Task<(UIImage?, Bool), Never>] = [:]
    private var droppedGenerations = ForgetCounts<String>()

    init() {
        folder = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("artwork")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        memory.countLimit = PictureBudget.artworkCount
        memory.totalCostLimit = PictureBudget.artworkBytes
        memory.delegate = evictions
        let kept = evictions.ledger
        ArtworkCache.ledger.withLock { $0 = kept }
    }

    /// What the decoded pictures in memory hold, in bytes, for the memory log; nil before the
    /// artwork is first used.
    static func ledgerBytes() -> Int? { ledger.withLock { $0?.bytes } }

    /// Lets every picture in memory go (a memory warning). A picture on screen stays, since its
    /// view holds its own; one asked for again is read from disk.
    func clearMemory() {
        memory.removeAllObjects()
    }

    nonisolated func clearStandIns() {
        standIns.withLock { $0.removeAll() }
    }

    func drop(coverIds: Set<String>, sourceId: String) {
        let ids = expandedServerCoverIds(coverIds)
        guard !ids.isEmpty, !sourceId.isEmpty else { return }
        for coverId in ids {
            for online in [false, true] {
                let base = serverCoverKey(sourceId: sourceId, coverId: coverId, online: online)
                for step in serverCoverSizes {
                    let key = "\(base)|\(step)"
                    droppedGenerations.forget(key)
                    loading.removeValue(forKey: key)?.cancel()
                    memory.removeObject(forKey: key as NSString)
                    standIns.withLock { _ = $0.remove(key) }
                    try? FileManager.default.removeItem(at: folder.appendingPathComponent(Hashes.sha1Hex(key)))
                }
            }
        }
    }

    /// The picture for a stored artwork reference at `px` pixels, or nil when there is none.
    func image(_ artwork: String?, px: Int, client: SubsonicClient?, signedInSource: String?) async -> UIImage? {
        guard let ref = ArtworkRef.decode(artwork) else { return nil }
        switch ref {
        case .server:
            guard let tries = serverCoverTries(ref, signedInSource: signedInSource, wantedPx: px)?
                      .filter({ attempt in !standIns.withLock { $0.contains(attempt.diskKey) } }),
                  let client
            else { return nil }
            for attempt in tries {
                if let image = await load(attempt, client: client) { return image }
            }
            return nil
        case .device(let key, let uri):
            let size = min(max(px > 0 ? px : 512, 96), 1024)
            let memoryKey = "device-art:\(key)|\(size)" as NSString
            if let hit = memory.object(forKey: memoryKey) { return hit }
            guard let image = await Self.devicePicture(uri: uri, size: size) else { return nil }
            evictions.keep(image, forKey: memoryKey, in: memory)
            return image
        }
    }

    private func load(_ attempt: ServerCoverTry, client: SubsonicClient) async -> UIImage? {
        if let hit = memory.object(forKey: attempt.diskKey as NSString) { return hit }
        if let running = loading[attempt.diskKey] { return await running.value.0 }
        let generation = droppedGenerations.count(attempt.diskKey)
        let file = folder.appendingPathComponent(Hashes.sha1Hex(attempt.diskKey))
        let task = Task<(UIImage?, Bool), Never> {
            if let data = try? Data(contentsOf: file) {
                if looksLikeHtmlFile(data.prefix(64)) {
                    // A web page an older version kept as a cover (a sign-in page) is let go and
                    // fetched again.
                    try? FileManager.default.removeItem(at: file)
                } else {
                    if serverCoverMayBeStandIn(length: Int64(data.count)) && serverCoverIsStandIn([UInt8](data)) {
                        try? FileManager.default.removeItem(at: file)
                        return (nil, true)
                    }
                    if let image = decodePicture(data, step: attempt.px) {
                        touchIfOld(file)
                        return (image, false)
                    }
                }
            }
            // Through the server's own connection, which refuses a sign-in page answering in the
            // server's place, so none is ever kept as a cover.
            let request = URLRequest(url: client.coverURL(attempt.coverId, size: attempt.px))
            guard let (data, response) = try? await ServerExchange.media(for: request, client: client, endpoint: "getCoverArt"),
                  response.statusCode == 200
            else { return (nil, false) }
            if serverCoverIsStandIn([UInt8](data)) { return (nil, true) }
            guard let image = decodePicture(data, step: attempt.px) else { return (nil, false) }
            if !Task.isCancelled {
                try? data.write(to: file, options: .atomic)
            }
            return (image, false)
        }
        loading[attempt.diskKey] = task
        let (image, standIn) = await task.value
        if loading[attempt.diskKey] == task {
            loading[attempt.diskKey] = nil
        }
        guard droppedGenerations.stillCurrent(attempt.diskKey, since: generation) else { return nil }
        if let image { evictions.keep(image, forKey: attempt.diskKey as NSString, in: memory) }
        // The stand-in is not asked for again this run.
        if standIn { standIns.withLock { $0.insert(attempt.diskKey) } }
        return image
    }

    /// The cover inside a song on the phone: the media library's, or a file's own, no larger than
    /// `size` calls for.
    private static func devicePicture(uri: String, size: Int) async -> UIImage? {
        guard let url = URL(string: uri) else { return nil }
        if url.scheme == "ipod-library" {
            guard let id = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first(where: { $0.name == "id" })?.value,
                  let persistent = UInt64(id)
            else { return nil }
            let picture = await MainActor.run {
                let query = MPMediaQuery.songs()
                query.addFilterPredicate(MPMediaPropertyPredicate(value: NSNumber(value: persistent),
                                                                  forProperty: MPMediaItemPropertyPersistentID))
                return query.items?.first?.artwork?.image(at: CGSize(width: size, height: size))
            }
            return picture.map { fitPicture($0, step: size) }
        }
        let asset = AVURLAsset(url: url)
        guard let items = try? await asset.load(.commonMetadata) else { return nil }
        for item in AVMetadataItem.metadataItems(from: items, filteredByIdentifier: .commonIdentifierArtwork) {
            if let data = try? await item.load(.dataValue), let image = decodePicture(data, step: size) { return image }
        }
        return nil
    }
}

/// A library row's picture in a rounded square, with a quiet stand-in while it loads or when
/// there is none.
struct ArtworkView: View {
    let artwork: String?
    var size: CGFloat
    var radius: CGFloat = OctoRadius.artM
    @Environment(Session.self) private var session
    @Environment(\.displayScale) private var scale
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: radius, style: .continuous)
                .fill(OctoColor.backgroundTertiary)
            if let image {
                Image(uiImage: image)
                    .resizable()
                    .scaledToFill()
                    .transition(.opacity)
            } else {
                Image(systemName: "music.note")
                    .font(.system(size: size * 0.3, weight: .semibold))
                    .foregroundStyle(OctoColor.third)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        .task(id: "\(artwork ?? "")|\(session.inUse?.sourceId ?? "")|\(session.generation)") {
            let loaded = await ArtworkCache.shared.image(artwork, px: Int(size * scale), client: session.client,
                                                         signedInSource: session.inUse?.sourceId)
            withAnimation(.easeOut(duration: 0.2)) { image = loaded }
        }
    }
}
