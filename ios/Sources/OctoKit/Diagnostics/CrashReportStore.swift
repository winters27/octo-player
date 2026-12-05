import Foundation

public enum CrashPut: Equatable, Sendable {
    case stored(CrashRecord)
    case duplicate
    case failed(String)
}

public final class CrashReportStore: @unchecked Sendable {
    public static let folderName = "crash-reports"
    public static let kept = 20
    private static let openLock = NSLock()
    nonisolated(unsafe) private static var open: [String: CrashReportStore] = [:]

    private let folder: URL
    private let clock: @Sendable () -> Int64
    private let write: CrashWriter
    private let lock = NSLock()

    private init(folder: URL, clock: @escaping @Sendable () -> Int64, write: @escaping CrashWriter) {
        self.folder = folder
        self.clock = clock
        self.write = write
    }

    /// One store per folder in a process.
    public static func at(logsDir: URL, clock: @escaping @Sendable () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1_000) },
                          write: @escaping CrashWriter = CrashFiles.systemWrite) -> CrashReportStore {
        let folder = logsDir.appending(path: folderName, directoryHint: .isDirectory)
        return openLock.withLock {
            if let known = open[folder.standardizedFileURL.path] { return known }
            let made = CrashReportStore(folder: folder, clock: clock, write: write)
            open[folder.standardizedFileURL.path] = made
            return made
        }
    }

    /// A store that is never shared (tests).
    public static func standalone(folder: URL, clock: @escaping @Sendable () -> Int64, write: @escaping CrashWriter = CrashFiles.systemWrite) -> CrashReportStore {
        CrashReportStore(folder: folder, clock: clock, write: write)
    }

    private func fileOf(_ id: String) -> URL { folder.appending(path: "\(id).json") }
    private func safe(_ id: String) -> Bool { !id.isEmpty && id.count <= 64 && id.allSatisfy { $0.isASCII && ($0.isHexDigit || $0 == "-") } && id == id.lowercased() }

    public func get(_ id: String) -> CrashRecord? { lock.withLock { read(id) } }

    private func read(_ id: String) -> CrashRecord? {
        guard safe(id), let data = try? Data(contentsOf: fileOf(id)) else { return nil }
        return CrashJson.decodeRecord(data)
    }

    public func list() -> [CrashRecord] { lock.withLock { readAll() } }

    private func readAll() -> [CrashRecord] {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        return names.filter { $0.hasSuffix(".json") }.compactMap { name in
            (try? Data(contentsOf: folder.appending(path: name))).flatMap(CrashJson.decodeRecord)
        }.sorted { a, b in
            if a.report.happenedAt != b.report.happenedAt { return a.report.happenedAt > b.report.happenedAt }
            if a.storedAt != b.storedAt { return a.storedAt > b.storedAt }
            return a.report.id < b.report.id
        }
    }

    private func save(_ record: CrashRecord) -> Bool {
        try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        return write(Data(CrashJson.encode(record).utf8), fileOf(record.report.id), true)
    }

    public func put(_ report: CrashReport, state: CrashState, serverId: String?, words: String? = nil, releaseAt: Int64 = 0) -> CrashPut {
        lock.withLock {
            guard safe(report.id) else { return .failed("the report's id is not a file name") }
            if read(report.id) != nil { return .duplicate }
            let record = CrashRecord(report: report, serverId: serverId, state: state, releaseAt: releaseAt, words: words, storedAt: clock())
            guard save(record) else { return .failed("the report could not be written") }
            trim()
            return .stored(record)
        }
    }

    @discardableResult
    public func update(_ id: String, _ change: (CrashRecord) -> CrashRecord) -> Bool {
        lock.withLock {
            guard let record = read(id) else { return false }
            return save(change(record))
        }
    }

    @discardableResult
    public func remove(_ id: String) -> Bool {
        lock.withLock { safe(id) && (try? FileManager.default.removeItem(at: fileOf(id))) != nil }
    }

    public func count() -> Int { list().count }

    /// Every `held` record becomes `decide(record)` with no release time; answers the released ids.
    @discardableResult
    public func releaseHeld(_ decide: (CrashRecord) -> CrashState = { _ in .waiting }) -> [String] {
        lock.withLock {
            var released: [String] = []
            for record in readAll() where record.state == .held {
                var next = record
                next.state = decide(record)
                next.releaseAt = 0
                if save(next) { released.append(record.report.id) }
            }
            return released
        }
    }

    /// A wait for a sign-in (`retryAfter` at the far end) becomes a wait for the next pass.
    @discardableResult
    public func clearSignInWaits() -> Int {
        lock.withLock {
            var changed = 0
            for record in readAll() where record.state == .waiting && record.retryAfter == Int64.max {
                var next = record
                next.retryAfter = 0
                if save(next) { changed += 1 }
            }
            return changed
        }
    }

    private func trim() {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: folder.path)) ?? []
        for name in names where name.hasSuffix(".part") { try? FileManager.default.removeItem(at: folder.appending(path: name)) }
        for name in names where name.hasSuffix(".json") {
            guard let data = try? Data(contentsOf: folder.appending(path: name)) else { continue }
            if CrashJson.decodeRecord(data) == nil { try? FileManager.default.removeItem(at: folder.appending(path: name)) }
        }
        let records = readAll()
        guard records.count > Self.kept else { return }
        let order = records.sorted { a, b in
            let left = (a.state == .held || a.state == .waiting) ? 1 : 0
            let right = (b.state == .held || b.state == .waiting) ? 1 : 0
            if left != right { return left < right }
            if a.report.happenedAt != b.report.happenedAt { return a.report.happenedAt < b.report.happenedAt }
            return a.storedAt < b.storedAt
        }
        for old in order.prefix(records.count - Self.kept) { try? FileManager.default.removeItem(at: fileOf(old.report.id)) }
    }
}
