import Foundation

/// How many bytes of a stream are gathered before one write of its saved copy goes out.
public let savedCopyRunBytes = 1 << 20

/// How many bytes of a saved copy may wait at once (handed on and not yet written, plus the run
/// being gathered) before the copy stops being saved.
public let savedCopyPendingLimit = 16 << 20

/// Gathers one stream's chunks, in the order they arrive, into runs of contiguous bytes up to
/// `runBytes` long for its saved copy, with the notes about the copy kept in their place among
/// them: a jump to another offset, a note and a flush each send the run being gathered on first.
/// What waits is counted (`pending`): items handed on until their `done`, and the run being
/// gathered. Once it passes `pendingLimit` the copy stops being saved: the run being gathered and
/// every later chunk are dropped, while notes still go on in order, and the copy stays partial.
public struct SavedCopyRuns<Note: Sendable>: Sendable {
    public enum Item: Sendable {
        case write(offset: Int64, data: Data)
        case note(Note)
    }

    public let runBytes: Int
    public let pendingLimit: Int
    public private(set) var stopped = false
    public private(set) var pending = 0
    private var openAt: Int64 = 0
    private var open = Data()

    public init(runBytes: Int = savedCopyRunBytes, pendingLimit: Int = savedCopyPendingLimit) {
        self.runBytes = max(1, runBytes)
        self.pendingLimit = pendingLimit
    }

    /// The bytes gathered and not handed on yet.
    public var openBytes: Int { open.count }

    /// A chunk of the stream at `offset`; answers what to hand on now, in order.
    public mutating func add(_ data: Data, at offset: Int64) -> [Item] {
        guard !stopped, !data.isEmpty else { return [] }
        var out: [Item] = []
        if !open.isEmpty && offset != openAt + Int64(open.count) {
            out.append(.write(offset: openAt, data: open))
            open = Data()
        }
        if open.isEmpty {
            openAt = offset
            open.reserveCapacity(runBytes)
        }
        open.append(data)
        pending += data.count
        while open.count >= runBytes {
            out.append(.write(offset: openAt, data: Data(open.prefix(runBytes))))
            open = Data(open.dropFirst(runBytes))
            openAt += Int64(runBytes)
        }
        if pending > pendingLimit {
            stopped = true
            for case .write(_, let run) in out { pending -= run.count }
            pending -= open.count
            open = Data()
            return []
        }
        return out
    }

    /// A note about the copy, after every chunk before it.
    public mutating func note(_ note: Note) -> [Item] {
        var out = flush()
        out.append(.note(note))
        return out
    }

    /// The run being gathered, handed on now (a request ended, or the stream closes).
    public mutating func flush() -> [Item] {
        guard !open.isEmpty else { return [] }
        let run = open
        open = Data()
        return [.write(offset: openAt, data: run)]
    }

    /// An item handed on is written (or dropped): it no longer waits.
    public mutating func done(_ item: Item) {
        if case .write(_, let data) = item { pending = max(0, pending - data.count) }
    }
}
