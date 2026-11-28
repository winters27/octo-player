import Foundation

/// How the health logs are made: on the phone with no file protection, so a launch's own lines
/// can be written before the phone's first unlock (they hold nothing personal).
enum LogFiles {
    static var folderAttributes: [FileAttributeKey: Any]? {
        #if os(iOS)
        return [.protectionKey: FileProtectionType.none]
        #else
        return nil
        #endif
    }

    static var fileAttributes: [FileAttributeKey: Any]? { folderAttributes }

    static var writeOptions: Data.WritingOptions {
        #if os(iOS)
        return [.atomic, .noFileProtection]
        #else
        return [.atomic]
        #endif
    }
}

/// A log file in a folder that rolls: when the file has passed the cap, the next line first turns
/// it into `<name>.1` (the one before is dropped), so the two files hold the recent past. Every
/// RollingLog of the same folder takes one lock, however the folder is spelled, so two of them
/// never roll twice or mix their lines.
public final class RollingLog: @unchecked Sendable {
    public static let defaultCapBytes = 512 * 1024

    let lock: NSLock
    private let folder: URL
    private let name: String
    private let capBytes: Int

    public init(folder: URL, name: String = "memory.log", capBytes: Int = RollingLog.defaultCapBytes) {
        self.folder = folder
        self.name = name
        self.capBytes = capBytes
        lock = Self.locks.lock(for: folder.standardizedFileURL.resolvingSymlinksInPath().path)
    }

    private var current: URL { folder.appendingPathComponent(name) }
    private var older: URL { folder.appendingPathComponent(name + ".1") }

    /// Adds one line (a line break inside it becomes a space). A failure to write is let go;
    /// the answer says whether the line was written.
    @discardableResult
    public func append(_ line: String) -> Bool {
        lock.withLock {
            let files = FileManager.default
            do {
                try files.createDirectory(at: folder, withIntermediateDirectories: true, attributes: LogFiles.folderAttributes)
                if files.fileExists(atPath: current.path), Self.size(of: current) > capBytes {
                    try? files.removeItem(at: older)
                    try? files.moveItem(at: current, to: older)
                }
                let bytes = Data((Self.oneLine(line) + "\n").utf8)
                guard files.fileExists(atPath: current.path) else {
                    return files.createFile(atPath: current.path, contents: bytes, attributes: LogFiles.fileAttributes)
                }
                let handle = try FileHandle(forWritingTo: current)
                defer { try? handle.close() }
                try handle.seekToEnd()
                try handle.write(contentsOf: bytes)
                return true
            } catch {
                return false
            }
        }
    }

    /// The last `n` lines across both files, oldest first; none when they cannot be read.
    public func lastLines(_ n: Int) -> [String] {
        lock.withLock {
            guard n > 0 else { return [] }
            var lines: [String] = []
            for url in [older, current] where Self.isFile(url) {
                guard let data = try? Data(contentsOf: url) else { return [] }
                lines += Self.readLines(String(decoding: data, as: UTF8.self))
            }
            return Array(lines.suffix(n))
        }
    }

    private static let locks = FolderLocks()

    private static func size(of url: URL) -> Int {
        (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
    }

    private static func isFile(_ url: URL) -> Bool {
        var folder: ObjCBool = false
        return FileManager.default.fileExists(atPath: url.path, isDirectory: &folder) && !folder.boolValue
    }

    /// The line with each CR and LF made a space.
    private static func oneLine(_ line: String) -> String {
        var out = String.UnicodeScalarView()
        for scalar in line.unicodeScalars { out.append(scalar == "\r" || scalar == "\n" ? " " : scalar) }
        return String(out)
    }

    /// Lines ended by LF, CR or CRLF; a final line end makes no empty line after it.
    static func readLines(_ text: String) -> [String] {
        var lines: [String] = []
        var line = String.UnicodeScalarView()
        var afterCR = false
        for scalar in text.unicodeScalars {
            if afterCR {
                afterCR = false
                if scalar == "\n" { continue }
            }
            if scalar == "\n" || scalar == "\r" {
                lines.append(String(line))
                line = String.UnicodeScalarView()
                afterCR = scalar == "\r"
                continue
            }
            line.append(scalar)
        }
        if !line.isEmpty { lines.append(String(line)) }
        return lines
    }
}

/// One lock per folder path, for the whole process.
private final class FolderLocks: @unchecked Sendable {
    private let guardLock = NSLock()
    private var locks: [String: NSLock] = [:]

    func lock(for path: String) -> NSLock {
        guardLock.withLock {
            if let found = locks[path] { return found }
            let made = NSLock()
            locks[path] = made
            return made
        }
    }
}

/// A rolling log that keeps the lines it could not write while it is holding (at most `heldMax`,
/// the first ones) and writes them first, in order, at the next write that works. A new line waits
/// behind any line still held.
public final class HeldLog: @unchecked Sendable {
    public static let heldMax = 64

    private let log: RollingLog
    private let lock = NSLock()
    private var holding = true
    private var held: [String] = []

    public init(log: RollingLog) {
        self.log = log
    }

    public func write(_ line: String) {
        lock.withLock {
            while let first = held.first, log.append(first) { held.removeFirst() }
            if held.isEmpty, log.append(line) { return }
            if holding, held.count < Self.heldMax { held.append(line) }
        }
    }

    /// From now on a line that cannot be written is let go; lines already held still go out first.
    public func stopHolding() {
        lock.withLock { holding = false }
    }

    /// How many lines wait to be written.
    public var heldCount: Int { lock.withLock { held.count } }
}
