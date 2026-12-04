import Foundation

public struct HangGroup: Equatable, Sendable {
    public let files: [CrashFile]
    public let signature: String

    public var count: Int { files.count }
    /// The group's report id comes from the lowest file name, compared without `.json` so `-100` comes before `-100-2`.
    public var lowest: CrashFile { files.min { $0.key < $1.key } ?? files[0] }
}

public enum HangFilter {
    public static let minMs: Int64 = 3_000

    public static func counts(ms: Int64) -> Bool { ms >= minMs }

    /// Hangs of one delivery (the same `writeMs`) with the same signature become one group, oldest group first.
    public static func group(_ items: [(file: CrashFile, signature: String)]) -> [HangGroup] {
        var order: [String] = []
        var buckets: [String: (signature: String, files: [CrashFile])] = [:]
        for item in items {
            let key = "\(item.file.writeMs)|\(item.signature)"
            if buckets[key] == nil { order.append(key) }
            buckets[key, default: (item.signature, [])].files.append(item.file)
        }
        return order.compactMap { key in buckets[key].map { HangGroup(files: $0.files, signature: $0.signature) } }
            .sorted { ($0.lowest.writeMs, $0.lowest.key) < ($1.lowest.writeMs, $1.lowest.key) }
    }
}
