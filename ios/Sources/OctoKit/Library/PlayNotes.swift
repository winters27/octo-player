import Foundation

/// Work still running for something noted, such as a play being written and sent, so a wait can
/// cover all of it. Each piece starts at once with the owner its caller read at that moment.
@MainActor
public final class PlayNotes {
    private var running: [Int: Task<Void, Never>] = [:]
    private var nextKey = 0

    public init() {}

    /// Pieces started and not yet ended.
    public var pending: Int { running.count }

    /// Starts `work` now for `owner`: the one the caller read, never one read later, so a change
    /// made while the work waits does not move it.
    public func note<Owner: Sendable>(for owner: Owner, _ work: @escaping @MainActor (Owner) async -> Void) {
        let key = nextKey
        nextKey += 1
        running[key] = Task { @MainActor [weak self] in
            await work(owner)
            self?.running[key] = nil
        }
    }

    /// Waits until no piece is left running, also pieces started while it waits.
    public func noted() async {
        while let task = running.values.first { await task.value }
    }
}
