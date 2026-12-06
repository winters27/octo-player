import Foundation
import Testing
@testable import OctoKit

@Suite struct ScopedAccessTrackerTests {
    @Test func adoptIgnoresUnstartedResources() {
        var tracker = ScopedAccessTracker<String>(maxHeld: 4)
        let stopped = tracker.adopt("file:///inbox/a.flac", resource: "a", started: false)
        #expect(stopped.isEmpty)
        #expect(tracker.heldCount == 0)
        #expect(!tracker.isHeld("file:///inbox/a.flac"))
    }

    @Test func duplicateAdoptBalancesSecondStartAndRefreshesRecency() {
        var tracker = ScopedAccessTracker<String>(maxHeld: 2)
        #expect(tracker.adopt("file:///a.flac", resource: "a1", started: true).isEmpty)
        #expect(tracker.adopt("file:///b.flac", resource: "b1", started: true).isEmpty)

        // Second start on already-held URI immediately returns the duplicate resource to stop,
        // and refreshes "a" as newest so "b" is evicted next.
        let balanced = tracker.adopt("file:///a.flac", resource: "a2", started: true)
        #expect(balanced == ["a2"])
        #expect(tracker.heldCount == 2)

        let evicted = tracker.adopt("file:///c.flac", resource: "c1", started: true)
        #expect(evicted == ["b1"])
        #expect(tracker.isHeld("file:///a.flac"))
        #expect(!tracker.isHeld("file:///b.flac"))
        #expect(tracker.isHeld("file:///c.flac"))
    }

    @Test func pendingLeaseProtectsAcrossSyncAndEviction() {
        var tracker = ScopedAccessTracker<String>(maxHeld: 2)
        #expect(tracker.adopt("file:///a.flac", resource: "a", started: true).isEmpty)
        tracker.beginPending("file:///a.flac")
        #expect(tracker.isPending("file:///a.flac"))

        // Concurrent queue restore with empty active set must not revoke pending URI.
        let duringHandoff = tracker.sync(keepingActiveUris: [])
        #expect(duringHandoff.isEmpty)
        #expect(tracker.isHeld("file:///a.flac"))

        // Eviction past cap skips pending "a" and evicts non-pending "b".
        #expect(tracker.adopt("file:///b.flac", resource: "b", started: true).isEmpty)
        let evicted = tracker.adopt("file:///c.flac", resource: "c", started: true)
        #expect(evicted == ["b"])
        #expect(tracker.isHeld("file:///a.flac"))
        #expect(tracker.isHeld("file:///c.flac"))

        // Once handoff finishes and queue keeps only "a", sync drops "c" and retains "a".
        tracker.endPending("file:///a.flac")
        #expect(!tracker.isPending("file:///a.flac"))
        let released = tracker.sync(keepingActiveUris: ["file:///a.flac"])
        #expect(released == ["c"])
        #expect(tracker.isHeld("file:///a.flac"))
        #expect(!tracker.isHeld("file:///c.flac"))

        // Clearing queue releases "a" too.
        let finalRelease = tracker.sync(keepingActiveUris: [])
        #expect(finalRelease == ["a"])
        #expect(tracker.heldCount == 0)
    }
}
