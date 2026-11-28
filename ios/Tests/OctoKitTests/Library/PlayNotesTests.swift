import Foundation
import Testing
@testable import OctoKit

/// A point a piece of work waits at until the test lets it on; `reached` answers once it waits.
@MainActor
private final class NoteGate {
    private var waiting: CheckedContinuation<Void, Never>?
    private var arrival: CheckedContinuation<Void, Never>?
    private var arrived = false
    private var open = false

    func wait() async {
        arrived = true
        arrival?.resume()
        arrival = nil
        guard !open else { return }
        await withCheckedContinuation { waiting = $0 }
    }

    func reached() async {
        guard !arrived else { return }
        await withCheckedContinuation { arrival = $0 }
    }

    func letThrough() {
        open = true
        waiting?.resume()
        waiting = nil
    }
}

@MainActor
private final class NoteLog {
    var lines: [String] = []
}

@MainActor
private final class NoteOwner {
    var name: String
    init(_ name: String) { self.name = name }
}

/// Plays being noted keep the server they were heard on, and every wait covers them.
@MainActor
@Suite struct PlayNotesTests {
    // Red when the owner is read inside the work after its wait: it reads "B".
    @Test func aPlayNotedBeforeASwitchGoesToTheServerItWasHeardOn() async {
        let notes = PlayNotes()
        let log = NoteLog()
        let gate = NoteGate()
        let inUse = NoteOwner("A")
        notes.note(for: inUse.name) { server in
            await gate.wait()
            log.lines.append("sent \(server)")
        }
        let switching = Task { @MainActor in
            await notes.noted()
            inUse.name = "B"
            log.lines.append("switched")
        }
        await gate.reached()
        gate.letThrough()
        await switching.value
        #expect(log.lines == ["sent A", "switched"])
        #expect(notes.pending == 0)
    }

    // Red when a removal with "forget here" forgets before the play's pending add.
    @Test func aPlayNotedBeforeARemovalIsAddedBeforeTheForget() async {
        let notes = PlayNotes()
        let log = NoteLog()
        let gate = NoteGate()
        notes.note(for: "A") { server in
            await gate.wait()
            log.lines.append("pending \(server)")
        }
        let removing = Task { @MainActor in
            await notes.noted()
            log.lines.append("forgot A")
        }
        await gate.reached()
        gate.letThrough()
        await removing.value
        #expect(log.lines == ["pending A", "forgot A"])
    }

    // Red when the wait looks at the noted work once: work noted while it waits is missed.
    @Test func workNotedWhileAWaitRunsIsWaitedForToo() async {
        let notes = PlayNotes()
        let log = NoteLog()
        let first = NoteGate()
        let second = NoteGate()
        notes.note(for: "A") { _ in
            await first.wait()
            notes.note(for: "B") { _ in
                await second.wait()
                log.lines.append("second")
            }
            log.lines.append("first")
        }
        let waiting = Task { @MainActor in
            await notes.noted()
            log.lines.append("noted")
        }
        await first.reached()
        first.letThrough()
        await second.reached()
        second.letThrough()
        await waiting.value
        #expect(log.lines == ["first", "second", "noted"])
    }

    // Red when the wait with nothing noted does not end at once.
    @Test func withNothingNotedTheWaitEndsAtOnce() async {
        let notes = PlayNotes()
        await notes.noted()
        #expect(notes.pending == 0)
    }

    // Red when `pending` miscounts work started and not ended.
    @Test func pendingCountsWorkStartedAndNotEnded() async {
        let notes = PlayNotes()
        let gate = NoteGate()
        let other = NoteGate()
        notes.note(for: 1) { _ in await gate.wait() }
        notes.note(for: 2) { _ in await other.wait() }
        #expect(notes.pending == 2)
        await gate.reached()
        await other.reached()
        #expect(notes.pending == 2)
        gate.letThrough()
        other.letThrough()
        await notes.noted()
        #expect(notes.pending == 0)
    }
}
