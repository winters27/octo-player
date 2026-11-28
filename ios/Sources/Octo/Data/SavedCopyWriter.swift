import Foundation
import OctoKit
import os
import Synchronization

/// What a saved copy is told besides its bytes.
enum SavedCopyNote: Sendable {
    /// The whole length, type and video as the server gave them, or the length a stream really had
    /// once it ended.
    case describe(contentLength: Int64?, mimeType: String?, video: String?)
    /// The server answered with another file than the one saved: the saved copy goes, then the song
    /// is described as the server gave it.
    case answered(contentLength: Int64?, mimeType: String?, video: String?)
}

/// Writes one stream's saved copy in the order things happened: its chunks gathered into runs of
/// 1 MiB (`SavedCopyRuns`), its descriptions and answers in their place among them, all through one
/// stream that a single task hands to `StreamCache` one item at a time. The end of a request only
/// sends the run being gathered on; `close` sends it and ends the stream, so a later request's
/// chunks on the same source are never lost. Past 16 MiB waiting, the copy stops being saved
/// (logged once) and stays partial, as when a stream stops.
final class SavedCopyWriter: @unchecked Sendable {
    typealias Item = SavedCopyRuns<SavedCopyNote>.Item

    private let lock = NSLock()
    private var runs = SavedCopyRuns<SavedCopyNote>()
    private var closed = false
    private var toldStop = false
    private let continuation: AsyncStream<Item>.Continuation

    /// What every writer has waiting for `StreamCache`, for the memory log; nil before the first
    /// writer.
    private static let waiting = Mutex<Int?>(nil)

    /// The bytes every saved copy has waiting now, or nil when no song was saved in this run.
    static func pendingBytes() -> Int? { waiting.withLock { $0 } }

    init(key: String, generation: Int, cache: StreamCache = .shared) {
        let (stream, continuation) = AsyncStream.makeStream(of: Item.self)
        self.continuation = continuation
        Self.waiting.withLock { $0 = $0 ?? 0 }
        Task.detached(priority: .medium) { [self] in
            for await item in stream {
                switch item {
                case .write(let offset, let data):
                    if !self.stopped { await cache.write(key, offset: offset, data: data, generation: generation) }
                case .note(.describe(let length, let mime, let video)):
                    await cache.describe(key, contentLength: length, mimeType: mime, video: video, generation: generation)
                case .note(.answered(let length, let mime, let video)):
                    await cache.answered(key, contentLength: length, mimeType: mime, video: video, generation: generation)
                }
                self.done(item)
            }
        }
    }

    /// A chunk of the stream at `offset`.
    func add(_ data: Data, at offset: Int64) {
        hand { $0.add(data, at: offset) }
    }

    /// A description or an answer, after every chunk before it.
    func note(_ note: SavedCopyNote) {
        hand { $0.note(note) }
    }

    /// A request ended: the run being gathered goes on.
    func flush() {
        hand { $0.flush() }
    }

    /// The source closed: the run being gathered goes on, then the stream ends. Later calls do
    /// nothing.
    func close() {
        lock.withLock {
            guard !closed else { return }
            handLocked { $0.flush() }
            closed = true
            continuation.finish()
        }
    }

    private var stopped: Bool { lock.withLock { runs.stopped } }

    private func hand(_ change: (inout SavedCopyRuns<SavedCopyNote>) -> [Item]) {
        lock.lock()
        defer { lock.unlock() }
        handLocked(change)
    }

    /// With the lock held: makes the change, counts what now waits and yields what it handed on,
    /// so items leave in the order their changes were made.
    private func handLocked(_ change: (inout SavedCopyRuns<SavedCopyNote>) -> [Item]) {
        guard !closed else { return }
        let before = runs.pending
        let items = change(&runs)
        count(runs.pending - before)
        if runs.stopped && !toldStop {
            toldStop = true
            savedCopyLog.notice("saved copy stopped: more than \(savedCopyPendingLimit >> 20) MiB waiting")
        }
        for item in items { continuation.yield(item) }
    }

    /// The task is done with an item: it no longer waits.
    private func done(_ item: Item) {
        lock.withLock {
            let before = runs.pending
            runs.done(item)
            count(runs.pending - before)
        }
    }

    private func count(_ change: Int) {
        guard change != 0 else { return }
        Self.waiting.withLock { $0 = max(0, ($0 ?? 0) + change) }
    }
}

private let savedCopyLog = Logger(subsystem: "app.winters.octo", category: "saved-copy")
