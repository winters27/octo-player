import Foundation

/// Writes `data` to `url`; `protected` asks for the class C option (complete until first user authentication). True when it worked.
public typealias CrashWriter = @Sendable (Data, URL, Bool) -> Bool

public enum CrashFileKind: Sendable { case crash, hang }

public struct CrashFile: Equatable, Sendable {
    public let url: URL
    public let kind: CrashFileKind
    public let stamp: String
    public let writeMs: Int64
    public let serial: Int
    public let unprotected: Bool

    /// The file's name without `.json`: the item key.
    public var key: String { url.deletingPathExtension().lastPathComponent }
}

public struct CrashFiles: Sendable {
    public static let crashPrefix = "raw-crash-"
    public static let hangPrefix = "raw-hang-"
    public static let readablePrefix = "crash-"
    public static let crashesKept = 5
    public static let hangsKept = 5
    public static let orphanDays: Int64 = 7
    public static let maxBytes = 4_000_000

    public let folder: URL
    public let write: CrashWriter

    public init(folder: URL, write: @escaping CrashWriter = CrashFiles.systemWrite) {
        self.folder = folder
        self.write = write
    }

    public static let systemWrite: CrashWriter = { data, url, protected in
        #if os(iOS)
        let options: Data.WritingOptions = protected ? [.atomic, .completeFileProtectionUntilFirstUserAuthentication] : [.atomic, .noFileProtection]
        #else
        let options: Data.WritingOptions = [.atomic]
        #endif
        return (try? data.write(to: url, options: options)) != nil
    }

    /// 2026-11-27-100419, in the phone's own time zone.
    public static func stamp(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.timeZone = .current
        formatter.dateFormat = "yyyy-MM-dd-HHmmss"
        return formatter.string(from: date)
    }

    // MARK: Names

    public static func parse(_ url: URL) -> CrashFile? {
        guard url.pathExtension == "json" else { return nil }
        let stem = url.deletingPathExtension().lastPathComponent
        let kind: CrashFileKind
        let rest: Substring
        if stem.hasPrefix(crashPrefix) {
            kind = .crash
            rest = stem.dropFirst(crashPrefix.count)
        } else if stem.hasPrefix(hangPrefix) {
            kind = .hang
            rest = stem.dropFirst(hangPrefix.count)
        } else {
            return nil
        }
        let parts = rest.split(separator: "-", omittingEmptySubsequences: false).map(String.init)
        guard parts.count >= 5, let writeMs = Int64(parts[4]) else { return nil }
        var serial = 1
        var unprotected = false
        for extra in parts.dropFirst(5) {
            if extra == "np" { unprotected = true } else if let n = Int(extra) { serial = n } else { return nil }
        }
        return CrashFile(url: url, kind: kind, stamp: parts[0..<4].joined(separator: "-"), writeMs: writeMs, serial: serial, unprotected: unprotected)
    }

    /// The readable file's address for a machine copy.
    public func twin(of file: CrashFile) -> URL {
        folder.appending(path: Self.readablePrefix + file.url.lastPathComponent.dropFirst(Self.crashPrefix.count))
    }

    /// The machine copies of `kind`, oldest first.
    public func files(kind: CrashFileKind) -> [CrashFile] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        return names.compactMap { Self.parse(folder.appending(path: $0)) }.filter { $0.kind == kind }.sorted {
            ($0.writeMs, $0.serial, $0.url.lastPathComponent) < ($1.writeMs, $1.serial, $1.url.lastPathComponent)
        }
    }

    /// The readable crash files, newest first. `raw-crash-` never matches: the filter wants the `crash-` prefix at the start.
    public func readable() -> [URL] {
        let found = (try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: [.contentModificationDateKey])) ?? []
        func modified(_ url: URL) -> Date {
            (try? url.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
        }
        return found.filter { $0.lastPathComponent.hasPrefix(Self.readablePrefix) && $0.pathExtension == "json" }.sorted { a, b in
            let left = modified(a)
            let right = modified(b)
            return left != right ? left > right : a.lastPathComponent > b.lastPathComponent
        }
    }

    public func newestCrash() -> String? {
        guard let file = readable().first, let data = try? Data(contentsOf: file) else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    // MARK: Payload shaping

    /// The payload with `diagnosticMetaData.pid` set from the typed value (the JSON representation may lack it).
    public static func withPid(_ data: Data, _ pid: Int32?) -> Data {
        guard let pid, var object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return data }
        var meta = object["diagnosticMetaData"] as? [String: Any] ?? [:]
        meta["pid"] = Int(pid)
        object["diagnosticMetaData"] = meta
        return (try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys])) ?? data
    }

    /// Over `maxBytes`: the stacks of threads that did not crash are dropped; still over: only the metadata is kept.
    public static func shrunk(_ data: Data) -> Data {
        if data.count <= maxBytes { return data }
        guard var object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return data }
        if var tree = object["callStackTree"] as? [String: Any], let stacks = tree["callStacks"] as? [[String: Any]] {
            tree["callStacks"] = stacks.filter { ($0["threadAttributed"] as? Bool) == true }
            object["callStackTree"] = tree
            if let out = try? JSONSerialization.data(withJSONObject: object, options: [.sortedKeys]), out.count <= maxBytes { return out }
        }
        let meta: [String: Any] = ["diagnosticMetaData": object["diagnosticMetaData"] ?? [:]]
        return (try? JSONSerialization.data(withJSONObject: meta, options: [.sortedKeys])) ?? Data()
    }

    /// The payload with every `composedMessage` and `arguments` removed.
    public static func removingMessage(_ data: Data) -> Data {
        guard let parsed = try? JSONSerialization.jsonObject(with: data) else { return data }
        let kept = CrashText.stripped(parsed, keepMessage: false)
        guard JSONSerialization.isValidJSONObject(kept) else { return data }
        return (try? JSONSerialization.data(withJSONObject: kept, options: [.sortedKeys])) ?? data
    }

    // MARK: Writing

    private func taken(_ base: String) -> Bool {
        let files = FileManager.default
        for prefix in [Self.crashPrefix, Self.hangPrefix, Self.readablePrefix] {
            for suffix in ["", "-np"] where files.fileExists(atPath: folder.appending(path: "\(prefix)\(base)\(suffix).json").path) { return true }
        }
        return false
    }

    /// Stores one delivery. The machine copy goes first, then (for a crash) the readable file; no readable file when the machine
    /// copy failed. The protected write is tried first; when that write itself fails, the unprotected pair is written, marked `-np`,
    /// with the exception message removed. Answers the machine copy, or nil when nothing could be written.
    @discardableResult
    public func save(payload: Data, kind: CrashFileKind, endedAt: Date, nowMs: Int64, pid: Int32?) -> CrashFile? {
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let data = Self.shrunk(Self.withPid(payload, pid))
        let stamp = Self.stamp(endedAt)
        var base = "\(stamp)-\(nowMs)"
        var next = 2
        while taken(base) {
            base = "\(stamp)-\(nowMs)-\(next)"
            next += 1
        }
        let prefix = kind == .crash ? Self.crashPrefix : Self.hangPrefix
        let protectedFile = folder.appending(path: "\(prefix)\(base).json")
        if write(data, protectedFile, true) {
            if kind == .crash { _ = write(Data(CrashText.cleaned(data).utf8), folder.appending(path: "\(Self.readablePrefix)\(base).json"), true) }
            sweep(nowMs: nowMs)
            return Self.parse(protectedFile)
        }
        let bare = Self.removingMessage(data)
        let plain = folder.appending(path: "\(prefix)\(base)-np.json")
        guard write(bare, plain, false) else { return nil }
        if kind == .crash {
            _ = write(Data(CrashText.cleaned(bare, keepMessage: false).utf8), folder.appending(path: "\(Self.readablePrefix)\(base)-np.json"), false)
        }
        sweep(nowMs: nowMs)
        return Self.parse(plain)
    }

    func remove(_ url: URL) { try? FileManager.default.removeItem(at: url) }

    /// Keeps the newest 5 readable crashes (a machine copy goes with its readable file), the newest 5 `raw-hang` files, and deletes a
    /// machine copy with no readable file once it is older than 7 days.
    public func sweep(nowMs: Int64) {
        for old in readable().dropFirst(Self.crashesKept) {
            remove(old)
            remove(folder.appending(path: Self.crashPrefix + old.lastPathComponent.dropFirst(Self.readablePrefix.count)))
        }
        for file in files(kind: .crash) where !FileManager.default.fileExists(atPath: twin(of: file).path) {
            if nowMs - file.writeMs > Self.orphanDays * 86_400_000 { remove(file.url) }
        }
        for old in files(kind: .hang).dropLast(Self.hangsKept) { remove(old.url) }
    }
}
