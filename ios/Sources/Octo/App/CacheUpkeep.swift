import Foundation
import OctoKit
import UIKit

/// Lets every picture cache's memory go at once (a memory warning): the covers, the library's
/// artwork, the station logos and the designed playlist covers. Pictures on screen stay, since each
/// view holds its own; one shown again later is read from disk.
@MainActor
func clearPictureCaches() async {
    Covers.shared.clearMemory()
    await ArtworkCache.shared.clearMemory()
    await StationLogos.shared.clearMemory()
    await PlaylistArt.shared.clearMemory()
    WashArtwork.shared.clearMemory()
}

/// Keeps the cover folders in the app's caches within their room: each folder past its limit is
/// trimmed back to its target, the files used longest ago first (`CacheTrimPlan`, by the date the
/// readers touch). A trim runs 30 seconds after the app is first active in a run, then at a move to
/// the background once more than a day has passed since the last one; never during a launch, nor
/// in a launch the person does not see.
@MainActor
enum CacheUpkeep {
    /// The folders under the app's caches, and the room each has.
    nonisolated static let folders: [(name: String, trim: DiskTrim)] = [
        ("covers", PictureBudget.coversDisk),
        ("artwork", PictureBudget.artworkDisk),
        ("playlist-art", PictureBudget.playlistArtDisk),
    ]
    private static var started = false
    private static var watch: NSObjectProtocol?
    private static let marks = Prefs("cache_upkeep")

    static func start(activity: AppActivityGate) {
        guard !started else { return }
        started = true
        activity.whenFirstActive {
            Task { @MainActor in
                try? await Task.sleep(for: .seconds(30))
                CacheUpkeep.trimNow()
            }
        }
        watch = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil,
                                                       queue: .main) { _ in
            MainActor.assumeIsolated {
                let nowMs = Int64(Date().timeIntervalSince1970 * 1_000)
                guard PictureBudget.trimDue(lastMs: CacheUpkeep.marks.int64("last_trim"), nowMs: nowMs) else { return }
                CacheUpkeep.trimNow()
            }
        }
    }

    /// Trims every folder now, away from the main thread, with the time the system allows should
    /// the app be on its way to the background; the time is given back when the trim ends.
    private static func trimNow() {
        marks.set(Int64(Date().timeIntervalSince1970 * 1_000), "last_trim")
        let time = TrimTime()
        Task.detached(priority: .utility) {
            CacheUpkeep.trimFolders()
            await time.end()
        }
    }

    /// Trims each folder to its room.
    nonisolated static func trimFolders() {
        guard let caches = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first else { return }
        for folder in folders { trim(caches.appendingPathComponent(folder.name), within: folder.trim) }
    }

    /// Lists a folder's files with their sizes and last-used dates and deletes those the plan names.
    /// A file deleted under a reader makes that read miss and fetch again; one written after the
    /// listing is not in the plan.
    nonisolated static func trim(_ folder: URL, within room: DiskTrim) {
        let keys: [URLResourceKey] = [.fileSizeKey, .contentModificationDateKey, .isRegularFileKey]
        guard let urls = try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: keys) else { return }
        var files: [CacheFile] = []
        for url in urls {
            guard let values = try? url.resourceValues(forKeys: Set(keys)), values.isRegularFile == true else { continue }
            files.append(CacheFile(name: url.lastPathComponent, bytes: Int64(values.fileSize ?? 0),
                                   modified: values.contentModificationDate ?? .distantPast))
        }
        for name in CacheTrimPlan.deletions(files, within: room) {
            try? FileManager.default.removeItem(at: folder.appendingPathComponent(name))
        }
    }
}

/// The background time asked for while a trim runs: given back when the trim ends or when the
/// time is up, whichever comes first.
@MainActor
private final class TrimTime {
    private var id = UIBackgroundTaskIdentifier.invalid

    init() {
        id = UIApplication.shared.beginBackgroundTask(withName: "Cover trim") { [weak self] in
            MainActor.assumeIsolated { self?.end() }
        }
    }

    func end() {
        guard id != .invalid else { return }
        UIApplication.shared.endBackgroundTask(id)
        id = .invalid
    }
}
