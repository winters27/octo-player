import Foundation

/// How much memory and disk each picture cache may hold, the size a picture is decoded at, what a
/// decoded picture costs, and when a cached file counts as used again.
public enum PictureBudget {
    /// Server covers in memory: how many, and their decoded bytes.
    public static let coversCount = 300
    public static let coversBytes = 120 << 20
    /// Library artwork in memory (server covers and the pictures in the phone's own music).
    public static let artworkCount = 400
    public static let artworkBytes = 48 << 20
    /// Station logos in memory.
    public static let stationLogoBytes = 16 << 20
    /// Designed playlist covers in memory.
    public static let playlistArtBytes = 24 << 20
    /// Covers the server answered with its stand-in, remembered for the run so they are not asked
    /// for again.
    public static let standInsKept = 4_096
    /// Playlists' colors, read from their covers.
    public static let palettesKept = 512
    /// The cover folders in the app's caches: each is trimmed back to its target once it grows
    /// past its limit.
    public static let coversDisk = DiskTrim(limit: 400 << 20, target: 300 << 20)
    public static let artworkDisk = DiskTrim(limit: 400 << 20, target: 300 << 20)
    public static let playlistArtDisk = DiskTrim(limit: 64 << 20, target: 48 << 20)

    private static let dayMs: Int64 = 24 * 60 * 60 * 1_000

    /// The longest side, in pixels, to decode a `width` by `height` picture at for a size step: its
    /// own size when its short side is at most a quarter more than the step, else the long side
    /// that puts the short side on the step, never above the picture's own long side. A decoder's
    /// size limit applies to the long side, so using the step itself as the limit would make a
    /// wide picture's short side softer than its step.
    public static func decodeSide(step: Int, width: Int, height: Int) -> Int {
        let long = max(width, height)
        let short = min(width, height)
        guard step > 0, short > 0 else { return max(1, step) }
        if short * 4 <= step * 5 { return long }
        return min(long, (step * long + short - 1) / short)
    }

    /// The bytes a decoded picture of this many pixels holds.
    public static func cost(width: Int, height: Int) -> Int { max(0, width) * max(0, height) * 4 }

    /// Whether a cached file just read should count as used now: once its date is more than a day
    /// old, so a file is touched at most once a day.
    public static func shouldTouch(modified: Date, now: Date) -> Bool {
        now.timeIntervalSince(modified) * 1_000 > Double(dayMs)
    }

    /// Whether the cover folders are due a trim: never trimmed, more than a day since the last, or
    /// a last trim that reads as later than now (the clock moved back).
    public static func trimDue(lastMs: Int64?, nowMs: Int64) -> Bool {
        guard let lastMs else { return true }
        return nowMs - lastMs > dayMs || lastMs > nowMs
    }
}

/// The room a cache folder has: past `limit` it is trimmed back to `target`.
public struct DiskTrim: Sendable, Equatable {
    public let limit: Int64
    public let target: Int64

    public init(limit: Int64, target: Int64) {
        self.limit = limit
        self.target = target
    }
}

/// A file in a cache folder: its name, size and the date it was last used.
public struct CacheFile: Sendable, Equatable {
    public let name: String
    public let bytes: Int64
    public let modified: Date

    public init(name: String, bytes: Int64, modified: Date) {
        self.name = name
        self.bytes = bytes
        self.modified = modified
    }
}

/// Which files a cache folder's trim lets go.
public enum CacheTrimPlan {
    /// The names to delete: none while the folder is at or under its limit; past it, the files used
    /// longest ago first (the same date in name order) until what is left is at or under the
    /// target.
    public static func deletions(_ files: [CacheFile], within trim: DiskTrim) -> [String] {
        var left = files.reduce(Int64(0)) { $0 + max(0, $1.bytes) }
        guard left > trim.limit else { return [] }
        var gone: [String] = []
        for file in files.sorted(by: { ($0.modified, $0.name) < ($1.modified, $1.name) }) {
            if left <= trim.target { break }
            gone.append(file.name)
            left -= max(0, file.bytes)
        }
        return gone
    }
}

/// The decoded bytes a picture cache holds, for the memory log: what each insert adds, less what
/// each eviction or removal takes off, never below 0. Its lock covers only its own sums.
public final class PictureLedger: @unchecked Sendable {
    private let lock = NSLock()
    private var held = 0

    public init() {}

    public var bytes: Int { lock.withLock { held } }

    public func add(_ cost: Int) {
        lock.withLock { held += max(0, cost) }
    }

    public func subtract(_ cost: Int) {
        lock.withLock { held = max(0, held - max(0, cost)) }
    }
}

#if canImport(Darwin)
/// A picture cache's delegate and its one way in: every picture the cache lets go, evicted or
/// removed, has its cost taken off `ledger`, and `keep` adds the cost of each picture put in, with
/// the same `cost` function. A cache does not keep its delegate, so the cache's owner keeps this in
/// a stored property for as long as the cache lives.
public final class PictureEvictions: NSObject, NSCacheDelegate, @unchecked Sendable {
    public let ledger = PictureLedger()
    private let cost: @Sendable (Any) -> Int

    public init(cost: @escaping @Sendable (Any) -> Int) {
        self.cost = cost
    }

    public func cache(_ cache: NSCache<AnyObject, AnyObject>, willEvictObject obj: Any) {
        ledger.subtract(cost(obj))
    }

    /// Puts `object` in `cache` at its cost, counted on the ledger. A picture already held under
    /// `key` is removed first, so the delegate takes its cost off as for any removal, whatever
    /// `setObject` does with a key already held. The cost is added before `setObject`, which may
    /// evict at once; no lock is held around either call, since the cache calls the delegate from
    /// inside them.
    public func keep<Key: AnyObject, Object: AnyObject>(_ object: Object, forKey key: Key, in cache: NSCache<Key, Object>) {
        cache.removeObject(forKey: key)
        let price = cost(object)
        ledger.add(price)
        cache.setObject(object, forKey: key, cost: price)
    }
}
#endif
