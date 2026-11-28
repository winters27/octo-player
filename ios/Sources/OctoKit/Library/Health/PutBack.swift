import Foundation

/// What an Undo says the moment it is tapped, before the server has answered.
public let puttingBackWords = "Putting back…"

/// Puts a run back and says so at once: "Putting back…" when it is tapped, how it went as soon as
/// the server has answered, and only after that the library copy `syncAfter` starts, which
/// nothing waits for, so a copy that never finishes can never hold the words back.
@MainActor
public func putBack(
    working: () -> Void,
    undo: () async -> FixOutcome,
    show: (FixOutcome) -> Void,
    syncAfter: (FixOutcome) -> Void
) async {
    working()
    let outcome = await undo()
    show(outcome)
    syncAfter(outcome)
}

/// What a run says of how far it is: "n of m done", and for a run of one step only that it is
/// working, since a step already sent cannot be stopped between two and has no count to show.
public func runningWords(done: Int, total: Int) -> String {
    total == 1 ? "Working on it…" : "\(done) of \(total) done"
}

/// Whether a run can be stopped between two of its steps: only one of more than one.
public func runStoppable(total: Int) -> Bool { total > 1 }
