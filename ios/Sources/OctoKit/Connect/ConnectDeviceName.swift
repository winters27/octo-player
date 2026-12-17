// The name this phone shows to its owner's other devices, kept in a file of its own that the
// system's backups leave out: a backup put on another phone must not make it this one. A name
// kept before in a backed-up defaults suite moves here once and leaves that suite.
import Foundation

public final class ConnectDeviceName: @unchecked Sendable {
    public static let fileName = "connect-device-name.txt"

    private let folder: URL
    private let legacy: UserDefaults?
    private let legacyKey: String
    private let lock = NSLock()

    public init(folder: URL, legacy: UserDefaults?, legacyKey: String) {
        self.folder = folder
        self.legacy = legacy
        self.legacyKey = legacyKey
    }

    /// Application Support's own folder for what belongs to this phone alone.
    public static func defaultFolder() -> URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("ThisDevice", isDirectory: true)
    }

    public var file: URL { folder.appendingPathComponent(Self.fileName) }

    /// The name kept, empty when none; an older kept name moves here first.
    public func read() -> String {
        lock.withLock {
            if let data = try? Data(contentsOf: file) { return String(decoding: data, as: UTF8.self) }
            guard let old = legacy?.string(forKey: legacyKey) else { return "" }
            if store(old) { legacy?.removeObject(forKey: legacyKey) }
            return old
        }
    }

    @discardableResult
    public func write(_ name: String) -> Bool {
        lock.withLock {
            let kept = store(name)
            if kept { legacy?.removeObject(forKey: legacyKey) }
            return kept
        }
    }

    private func store(_ name: String) -> Bool {
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data(name.utf8).write(to: file, options: .atomic)
            leaveOutOfBackups(folder)
            leaveOutOfBackups(file)
            return true
        } catch {
            return false
        }
    }

    private func leaveOutOfBackups(_ url: URL) {
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var marked = url
        try? marked.setResourceValues(values)
    }
}
