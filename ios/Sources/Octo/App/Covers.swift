import ImageIO
import OctoKit
import os
import SwiftUI
import Synchronization
import UIKit

/// Covers for the views that take a cover by its id on the server in use, or by a stored artwork
/// reference. A server cover is kept under what the picture is (its server and id; Octo's painted
/// covers by the day), never its signed address, and asked for at 150, 300, 600 or 1 200 pixels.
/// A server's stand-in picture is never kept: the cover's fallback is drawn instead, or none.
/// Covers inside the phone's own music come from `ArtworkCache`.
///
/// A request is answered by a larger copy of the same cover when one is at hand (in memory, on
/// its way, or on disk), so one song is not fetched again for each place it shows. The covers of
/// the playing song and the next ones (`coming`) are fetched ahead at the largest size and go
/// straight to the server; every other cover waits for one of a few lanes, newest request first,
/// so a screen full of covers never holds up the player's.
actor Covers {
    static let shared = Covers()

    /// The server in use, which a bare cover id belongs to. Kept up to date by the app.
    nonisolated static let signedInSource = Mutex<String?>(nil)

    /// The pixel sizes asked of the server.
    static let steps = serverCoverSizes
    /// How many covers other than the player's load at once.
    private static let lanes = 4

    private nonisolated(unsafe) let memory = NSCache<NSString, UIImage>()
    /// The memory's delegate, kept here since the cache does not keep it, with the ledger of what
    /// the decoded covers hold.
    private nonisolated let evictions = PictureEvictions(cost: { ($0 as? UIImage).map { PictureBudget.cost($0) } ?? 0 })
    /// The ledger of the one `Covers`, once it is made, for the memory log.
    private nonisolated static let ledger = Mutex<PictureLedger?>(nil)
    private let folder: URL
    private var loading: [String: Task<(UIImage?, Bool), Never>] = [:]
    private var ahead: Task<Void, Never>?
    /// The covers of the playing song and the next ones, by what they are kept under.
    private nonisolated let soon = Mutex<[String]>([])
    private var busyLanes = 0
    private var waiting: [CheckedContinuation<Void, Never>] = []
    /// Downloads the server answered with its stand-in this run, by their key; the newest 4,096.
    private nonisolated let standIns = Mutex(CappedSet<String>(capacity: PictureBudget.standInsKept))

    init() {
        folder = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("covers")
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        memory.countLimit = PictureBudget.coversCount
        memory.totalCostLimit = PictureBudget.coversBytes
        memory.delegate = evictions
        let kept = evictions.ledger
        Covers.ledger.withLock { $0 = kept }
    }

    /// What the decoded covers in memory hold, in bytes, for the memory log; nil before the covers
    /// are first used.
    static func ledgerBytes() -> Int? { ledger.withLock { $0?.bytes } }

    /// Lets every cover in memory go (a memory warning). A cover on screen stays, since its view
    /// holds its own; one asked for again is read from disk.
    nonisolated func clearMemory() {
        memory.removeAllObjects()
    }

    nonisolated func clearStandIns() {
        standIns.withLock { $0.removeAll() }
    }

    func drop(coverIds: [String], sourceId: String) {
        let ids = expandedServerCoverIds(coverIds)
        guard !ids.isEmpty else { return }
        for coverId in ids {
            for online in [false, true] {
                let base = serverCoverKey(sourceId: sourceId, coverId: coverId, online: online)
                for step in Covers.steps {
                    let key = "\(base)|\(step)"
                    memory.removeObject(forKey: key as NSString)
                    standIns.withLock { _ = $0.remove(key) }
                    try? FileManager.default.removeItem(at: file(key))
                }
            }
        }
    }

    /// The size a request of `size` pixels is fetched at.
    static func step(for size: Int) -> Int { serverCoverSize(wanted: size) }

    /// A server cover as a reference names it: its server, its id, whether it was found online,
    /// and its fallback.
    fileprivate struct ServerCover: Sendable {
        var source: String
        var coverId: String
        var online: Bool
        var fallback: String?

        /// What the cover is kept under, without its size.
        var base: String { serverCoverKey(sourceId: source, coverId: coverId, online: online) }

        func key(_ step: Int) -> String { "\(base)|\(step)" }

        func fallingBack() -> ServerCover? {
            fallback.map { ServerCover(source: source, coverId: $0, online: online) }
        }
    }

    /// The server cover a reference names; nil for a picture from the phone, or a bare id with no
    /// server in use.
    private nonisolated static func serverCover(_ reference: String, online: Bool, signedInSource: String? = nil) -> ServerCover? {
        if let ref = ArtworkRef.decode(reference) {
            guard case .server(let source, let coverId, let isOnline, let fallback) = ref else { return nil }
            return ServerCover(source: source, coverId: coverId, online: isOnline, fallback: fallback)
        }
        guard let bare = bareCoverId(reference),
              let source = signedInSource ?? Self.signedInSource.withLock({ $0 }) else { return nil }
        return ServerCover(source: source, coverId: bare, online: online)
    }

    /// The covers of the playing song and the next ones, in play order, each with whether it was
    /// found online. They are fetched ahead at once, and from now on any request for them skips
    /// the lanes.
    nonisolated func coming(_ covers: [(reference: String, online: Bool)], client: SubsonicClient?) {
        let picked = covers.compactMap { Covers.serverCover($0.reference, online: $0.online) }
        let bases = picked.map(\.base)
        let changed = soon.withLock { held in
            guard held != bases else { return false }
            held = bases
            return true
        }
        if changed { Task { await warm(picked, client: client) } }
    }

    /// A copy already in memory, without waiting: the one for `size` or a larger one, else the
    /// largest smaller one, so a view can show something at once while the sharp one loads.
    nonisolated func cached(_ reference: String, size: Int, online: Bool = false, signedInSource: String? = nil) -> (image: UIImage, sharp: Bool)? {
        let activeSource = signedInSource ?? Self.signedInSource.withLock({ $0 })
        guard var cover = Covers.serverCover(reference, online: online, signedInSource: activeSource),
              cover.source == activeSource else { return nil }
        let wanted = Covers.step(for: size)
        while true {
            for step in Covers.steps where step >= wanted {
                if let hit = memory.object(forKey: cover.key(step) as NSString) { return (hit, true) }
            }
            for step in Covers.steps.reversed() where step < wanted {
                if let hit = memory.object(forKey: cover.key(step) as NSString) { return (hit, false) }
            }
            guard let next = cover.fallingBack() else { return nil }
            cover = next
        }
    }

    /// The picture for `reference` at `size` pixels: a stored artwork reference as it is, or a
    /// bare cover id of the server in use (`online` for a song or album found online). A cover
    /// from a server other than the one in use is not drawn.
    func image(_ reference: String, size: Int, client: SubsonicClient?, online: Bool = false, signedInSource: String? = nil) async -> UIImage? {
        if case .device = ArtworkRef.decode(reference) {
            return await ArtworkCache.shared.image(reference, px: size, client: client, signedInSource: nil)
        }
        let activeSource = signedInSource ?? Covers.signedInSource.withLock({ $0 })
        guard let client, var cover = Covers.serverCover(reference, online: online, signedInSource: activeSource),
              cover.source == activeSource else { return nil }
        let urgent = soon.withLock { $0.contains(cover.base) }
        let wanted = urgent ? Covers.steps[Covers.steps.count - 1] : Covers.step(for: size)
        while true {
            if let image = await load(cover, wanted, urgent: urgent, client: client) { return image }
            guard !Task.isCancelled, let next = cover.fallingBack() else { return nil }
            cover = next
        }
    }

    fileprivate func load(_ cover: ServerCover, _ wanted: Int, urgent: Bool, client: SubsonicClient) async -> UIImage? {
        let key = cover.key(wanted)
        if standIns.withLock({ $0.contains(key) }) { return nil }
        let larger = Covers.steps.filter { $0 >= wanted }
        if let hit = await atHand(cover, larger) { return hit }
        let files = larger.map { file(cover.key($0)) }
        let saved = await Task.detached(priority: .userInitiated, operation: { Covers.read(files, step: wanted) }).value
        if let image = saved.image {
            evictions.keep(image, forKey: key as NSString, in: memory)
            return image
        }
        if saved.standIn {
            standIns.withLock { $0.insert(key) }
            return nil
        }
        if !urgent {
            await enterLane()
            if Task.isCancelled {
                leaveLane()
                return nil
            }
        }
        defer { if !urgent { leaveLane() } }
        if let hit = await atHand(cover, larger) { return hit }
        let task = Task<(UIImage?, Bool), Never> { await Covers.fetch(cover.coverId, step: wanted, client: client, saveTo: files[0]) }
        loading[key] = task
        let (image, standIn) = await task.value
        loading[key] = nil
        if let image { evictions.keep(image, forKey: key as NSString, in: memory) }
        // The stand-in is not asked for again this run.
        if standIn { standIns.withLock { $0.insert(key) } }
        return image
    }

    /// The cover at one of these sizes already in memory, or on its way.
    private func atHand(_ cover: ServerCover, _ steps: [Int]) async -> UIImage? {
        for step in steps {
            if let hit = memory.object(forKey: cover.key(step) as NSString) { return hit }
        }
        for step in steps {
            if let running = loading[cover.key(step)], let image = await running.value.0 { return image }
        }
        return nil
    }

    private func enterLane() async {
        if busyLanes < Covers.lanes {
            busyLanes += 1
            return
        }
        await withCheckedContinuation { waiting.append($0) }
    }

    /// Hands the lane to the newest waiting request, the one most likely still on screen.
    private func leaveLane() {
        if let next = waiting.popLast() { next.resume() } else { busyLanes -= 1 }
    }

    /// The first of these saved files that opens, decoded for `step` (`decodePicture`) and marked
    /// as used. A saved file that is the server's stand-in is let go, and said so.
    private static func read(_ files: [URL], step: Int) -> (image: UIImage?, standIn: Bool) {
        for file in files {
            guard let data = try? Data(contentsOf: file) else { continue }
            // A web page an older version kept as a cover (a sign-in page) is let go and fetched
            // again.
            if looksLikeHtmlFile(data.prefix(64)) {
                try? FileManager.default.removeItem(at: file)
                continue
            }
            if serverCoverMayBeStandIn(length: Int64(data.count)) && serverCoverIsStandIn([UInt8](data)) {
                try? FileManager.default.removeItem(at: file)
                return (nil, true)
            }
            guard let image = decodePicture(data, step: step) else { continue }
            touchIfOld(file)
            return (image, false)
        }
        return (nil, false)
    }

    /// One cover from the server at one size, saved on the phone; the server's stand-in is never
    /// saved, and said so.
    private static func fetch(_ coverId: String, step: Int, client: SubsonicClient, saveTo file: URL) async -> (UIImage?, Bool) {
        let request = URLRequest(url: client.coverURL(coverId, size: step))
        #if DEBUG
        let started = Date()
        defer { coverLog.notice("cover fetch \(coverId, privacy: .public) \(step) \(Int(Date().timeIntervalSince(started) * 1000)) ms") }
        #endif
        // Through the server's own connection, which refuses a sign-in page answering in the
        // server's place, so none is ever kept as a cover.
        guard let (data, response) = try? await ServerExchange.media(for: request, client: client, endpoint: "getCoverArt"),
              response.statusCode == 200
        else { return (nil, false) }
        if serverCoverIsStandIn([UInt8](data)) { return (nil, true) }
        guard let image = decodePicture(data, step: step) else { return (nil, false) }
        try? data.write(to: file, options: .atomic)
        return (image, false)
    }

    /// Fetches these covers together at the largest size, so the player has them the moment
    /// their songs play. A new call replaces the one before.
    private func warm(_ covers: [ServerCover], client: SubsonicClient?) {
        ahead?.cancel()
        guard let client else { return }
        let size = Covers.steps[Covers.steps.count - 1]
        ahead = Task {
            await withTaskGroup(of: Void.self) { group in
                for cover in covers {
                    group.addTask {
                        var current: ServerCover? = cover
                        while let next = current, !Task.isCancelled {
                            if await self.load(next, size, urgent: true, client: client) != nil { break }
                            current = next.fallingBack()
                        }
                    }
                }
            }
        }
    }

    private func file(_ key: String) -> URL { folder.appendingPathComponent(Hashes.sha1Hex(key)) }
}

/// A cover from the server, or from the phone's own music, in a rounded square, on the plain tile
/// while it loads or when there is none. Covers 96 points and larger carry a faint rim on the
/// picture.
struct Cover: View {
    let id: String?
    var size: CGFloat
    var radius: CGFloat = OctoRadius.artS
    /// A song or album found online keeps its covers apart.
    var online = false
    /// Optional symbol centered on the placeholder tile when no picture is loaded.
    var fallback: OctoIcon? = nil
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
                    .overlay {
                        if size >= 96 {
                            RoundedRectangle(cornerRadius: radius, style: .continuous)
                                .strokeBorder(Color(hex: 0xC8C8C8, opacity: 0.16), lineWidth: 1)
                        }
                    }
                    .transition(.opacity)
            } else if let fallback {
                IconView(fallback, size: min(max(size * 0.42, 14), 48), color: OctoColor.third)
                    .accessibilityHidden(true)
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .strokeBorder(OctoColor.edge, lineWidth: 0.5)
                    .accessibilityHidden(true)
            }
        }
        .frame(width: size, height: size)
        .clipShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        .task(id: "\(id ?? "")|\(session.inUse?.sourceId ?? "")|\(session.generation)") {
            guard let id else { image = nil; return }
            let pixels = Int(size * scale)
            let sourceId = session.inUse?.sourceId
            let quick = Covers.shared.cached(id, size: pixels, online: online, signedInSource: sourceId)
            if let quick {
                image = quick.image
                if quick.sharp { return }
            } else if image != nil {
                image = nil
            }
            let loaded = await Covers.shared.image(id, size: pixels, client: session.client, online: online, signedInSource: sourceId)
            if let loaded {
                if loaded !== image { withAnimation(.easeOut(duration: 0.2)) { image = loaded } }
            } else if quick == nil {
                withAnimation(.easeOut(duration: 0.2)) { image = nil }
            }
        }
    }
}

#if DEBUG
private let coverLog = Logger(subsystem: "app.winters.octo", category: "covers")
#endif

/// Expands bare cover ids and encoded server `ArtworkRef` strings into every server cover id
/// (primary and fallback) that needs to be evicted.
func expandedServerCoverIds<S: Sequence>(_ coverIds: S) -> Set<String> where S.Element == String {
    var ids = Set<String>()
    for raw in coverIds where !raw.isEmpty {
        if let ref = ArtworkRef.decode(raw) {
            if case .server(_, let coverId, _, let fallbackId) = ref {
                if !coverId.isEmpty { ids.insert(coverId) }
                if let fallbackId, !fallbackId.isEmpty { ids.insert(fallbackId) }
            }
        } else if let bare = bareCoverId(raw) {
            ids.insert(bare)
        }
    }
    return ids
}

/// Whether a cover id is a cover inside the phone's own music rather than one on the server.
func isPhoneCover(_ id: String) -> Bool { id.hasPrefix("device:") }

extension PictureBudget {
    /// The bytes a decoded picture holds, as every picture cache counts it.
    static func cost(_ image: UIImage) -> Int {
        cost(width: Int((image.size.width * image.scale).rounded()), height: Int((image.size.height * image.scale).rounded()))
    }
}

/// A picture's bytes decoded, upright, at the size a step calls for (`PictureBudget.decodeSide`):
/// the short side on `step`, or the picture's own size when that is within a quarter of it. Every
/// picture cache decodes through here, so none holds a picture larger than it is drawn. A picture
/// that does not say its size is decoded with its long side at the step. Nil when the bytes are no
/// picture.
func decodePicture(_ data: Data, step: Int) -> UIImage? {
    guard let source = pictureSource(data) else { return nil }
    let properties = CGImageSourceCopyPropertiesAtIndex(source, 0, nil) as? [CFString: Any]
    let width = (properties?[kCGImagePropertyPixelWidth] as? NSNumber)?.intValue ?? 0
    let height = (properties?[kCGImagePropertyPixelHeight] as? NSNumber)?.intValue ?? 0
    let side = width > 0 && height > 0 ? PictureBudget.decodeSide(step: step, width: width, height: height) : step
    return thumbnail(source, maxSide: side)
}

/// A picture's bytes decoded, upright, with its long side at most `maxSide` pixels (a logo drawn
/// whole inside its square).
func decodePicture(_ data: Data, maxSide: Int) -> UIImage? {
    guard let source = pictureSource(data) else { return nil }
    return thumbnail(source, maxSide: maxSide)
}

/// A picture already made at a size its source chose (the phone's media library), drawn again no
/// larger than `step` calls for (`PictureBudget.decodeSide`), upright; as it is when not larger.
func fitPicture(_ image: UIImage, step: Int) -> UIImage {
    let width = Int((image.size.width * image.scale).rounded())
    let height = Int((image.size.height * image.scale).rounded())
    let long = max(width, height)
    let side = PictureBudget.decodeSide(step: step, width: width, height: height)
    guard long > 0, side < long else { return image }
    let scale = CGFloat(side) / CGFloat(long)
    let size = CGSize(width: (CGFloat(width) * scale).rounded(), height: (CGFloat(height) * scale).rounded())
    let format = UIGraphicsImageRendererFormat()
    format.scale = 1
    return UIGraphicsImageRenderer(size: size, format: format).image { _ in image.draw(in: CGRect(origin: .zero, size: size)) }
}

/// Marks a cached file as used now once its date is more than a day old
/// (`PictureBudget.shouldTouch`), so the folder trims let go of the files used longest ago: at
/// most one write per file a day, and a failed one is let go.
func touchIfOld(_ file: URL, now: Date = Date()) {
    guard let modified = (try? file.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate,
          PictureBudget.shouldTouch(modified: modified, now: now) else { return }
    try? FileManager.default.setAttributes([.modificationDate: now], ofItemAtPath: file.path)
}

private func pictureSource(_ data: Data) -> CGImageSource? {
    CGImageSourceCreateWithData(data as CFData, [kCGImageSourceShouldCache: false] as CFDictionary)
}

/// ImageIO's picture: at most `maxSide` on its long side, decoded now rather than when first
/// drawn, and turned upright by the picture's own orientation (without the last option a turned
/// photo draws turned).
private func thumbnail(_ source: CGImageSource, maxSide: Int) -> UIImage? {
    let options: [CFString: Any] = [
        kCGImageSourceThumbnailMaxPixelSize: max(1, maxSide),
        kCGImageSourceCreateThumbnailFromImageAlways: true,
        kCGImageSourceShouldCacheImmediately: true,
        kCGImageSourceCreateThumbnailWithTransform: true,
    ]
    guard let image = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
    return UIImage(cgImage: image)
}
