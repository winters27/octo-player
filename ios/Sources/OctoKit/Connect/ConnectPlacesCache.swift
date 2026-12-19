// The places this device last heard, kept per account on disk so the strip can say where the
// music was before Connect is online, and the strip offers the person said Not now to. Each
// account has its own files, named by a hash of its server and user name, written whole to a
// temporary file and renamed, and deleted with the account. The same files as the other apps'.
import Foundation

/// The places as the server sent them at `serverNowMs`, heard when this device's clock read `deviceWallMs`.
public struct CachedPlaces: Codable, Sendable, Equatable {
    public var serverNowMs: Int64
    public var deviceWallMs: Int64
    public var selfBase: String
    public var places: [ConnectPlace]

    public init(serverNowMs: Int64 = 0, deviceWallMs: Int64 = 0, selfBase: String = "", places: [ConnectPlace] = []) {
        self.serverNowMs = serverNowMs
        self.deviceWallMs = deviceWallMs
        self.selfBase = selfBase
        self.places = places
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        serverNowMs = c.whole("serverNowMs") ?? 0
        deviceWallMs = c.whole("deviceWallMs") ?? 0
        selfBase = c.text("selfBase") ?? ""
        places = ConnectPlace.rows(c, "places") ?? []
    }

    /// The server's clock now, read from this device's clock and the two clocks the cache keeps.
    public func serverNow(at deviceNowMs: Int64) -> Int64 { serverNowMs + (deviceNowMs - deviceWallMs) }
}

/// Where one account's cache and dismissals live.
public protocol ConnectOfferStore: AnyObject, Sendable {
    func readCache() -> CachedPlaces?
    func writeCache(_ cache: CachedPlaces)
    func deleteCache()
    func readDismissed() -> [String]
    func writeDismissed(_ keys: [String])
    /// Deletes everything kept for the account.
    func forget()
}

/// One account's files in `folder`: the places cache and the dismissals.
public final class ConnectOfferFiles: ConnectOfferStore {
    public let cacheFile: URL
    public let dismissedFile: URL
    private let folder: URL

    public init(folder: URL, server: String, username: String) {
        self.folder = folder
        let name = placesFileKey(server: server, username: username)
        cacheFile = folder.appendingPathComponent("connect-places-\(name).json")
        dismissedFile = folder.appendingPathComponent("connect-dismissed-\(name).json")
    }

    public func readCache() -> CachedPlaces? {
        read(cacheFile).flatMap { try? JSONDecoder().decode(CachedPlaces.self, from: $0) }
    }

    public func writeCache(_ cache: CachedPlaces) {
        if let data = try? JSONEncoder().encode(cache) { write(cacheFile, data) }
    }

    public func deleteCache() {
        try? FileManager.default.removeItem(at: cacheFile)
    }

    public func readDismissed() -> [String] {
        read(dismissedFile).flatMap { try? JSONDecoder().decode([String].self, from: $0) } ?? []
    }

    public func writeDismissed(_ keys: [String]) {
        if let data = try? JSONEncoder().encode(keys) { write(dismissedFile, data) }
    }

    public func forget() {
        try? FileManager.default.removeItem(at: cacheFile)
        try? FileManager.default.removeItem(at: dismissedFile)
    }

    private func read(_ file: URL) -> Data? {
        guard let data = try? Data(contentsOf: file), !data.isEmpty,
              !(String(data: data, encoding: .utf8) ?? "").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return data
    }

    private func write(_ file: URL, _ data: Data) {
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        try? data.write(to: file, options: .atomic)
    }
}

/// The FNV-1a hash (32 bits, hex) of `server|username` that names an account's files.
public func placesFileKey(server: String, username: String) -> String {
    var hash: UInt32 = 0x811C_9DC5
    for byte in "\(server)|\(username)".utf8 {
        hash ^= UInt32(byte)
        hash = hash &* 0x0100_0193
    }
    let hex = String(hash, radix: 16)
    return String(repeating: "0", count: max(0, 8 - hex.count)) + hex
}

/// Whether two lists of places say the same thing, leaving out what a live row changes on every
/// report (its position, when that was, and when it last played), so the cache is written only
/// when something a person would see changed.
public func samePlaces(_ a: [ConnectPlace]?, _ b: [ConnectPlace]?) -> Bool {
    guard let a, let b else { return a == nil && b == nil }
    func still(_ place: ConnectPlace) -> ConnectPlace {
        guard place.live else { return place }
        var kept = place
        kept.positionMs = 0
        kept.positionAtServerMs = 0
        kept.playedAtServerMs = 0
        return kept
    }
    return a.count == b.count && zip(a, b).allSatisfy { still($0) == still($1) }
}
