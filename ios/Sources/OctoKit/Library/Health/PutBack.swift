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
