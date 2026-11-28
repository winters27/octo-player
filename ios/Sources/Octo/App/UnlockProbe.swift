import Foundation
import OctoKit

/// Whether this process can read the app's stores yet: a one-byte file kept with the protection
/// the stores have (readable from the phone's first unlock after it starts), and a UserDefaults
/// canary written with it, which a process started before that unlock may still read as missing.
/// The rule is `ProtectedDataProbe`'s; this reads and writes the two, and the canary is the one
/// UserDefaults key read before the app's parts exist.
enum UnlockProbe {
    private static let canaryKey = "launch.unlock-canary"

    static func probe(startedLocked: Bool) -> UnlockAnswer {
        let folder = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        let file = folder.appendingPathComponent("unlock-check")
        let made = folder.appendingPathComponent("unlock-check.new")
        return ProtectedDataProbe.unlocked(
            read: { read(file) },
            make: { make(made, in: folder) },
            rename: { (try? FileManager.default.moveItem(at: made, to: file)) != nil },
            canary: UnlockCanary(read: { UserDefaults.standard.bool(forKey: canaryKey) },
                                 write: { UserDefaults.standard.set(true, forKey: canaryKey) }),
            startedLocked: startedLocked)
    }

    private static func read(_ file: URL) -> UnlockFileRead {
        do {
            _ = try Data(contentsOf: file)
            return .read
        } catch CocoaError.fileReadNoSuchFile {
            return .missing
        } catch {
            return .failed
        }
    }

    /// Writes the new file, replacing one a crash left, with the stores' own protection.
    private static func make(_ made: URL, in folder: URL) -> Bool {
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            try Data([1]).write(to: made, options: .completeFileProtectionUntilFirstUserAuthentication)
            return true
        } catch {
            return false
        }
    }
}
