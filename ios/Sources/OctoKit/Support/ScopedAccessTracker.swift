import Foundation

/// Tracks active security-scoped resources so every `startAccessingSecurityScopedResource`
/// is paired with a matching `stopAccessingSecurityScopedResource` once the file leaves the
/// active playback set, while protecting in-flight async handoffs from premature revocation.
public struct ScopedAccessTracker<Resource: Sendable>: Sendable {
    public static var defaultMaxHeld: Int { 64 }

    public let maxHeld: Int
    private var held: [String: Resource] = [:]
    private var heldOrder: [String] = []
    private var pendingCounts: [String: Int] = [:]

    public init(maxHeld: Int = defaultMaxHeld) {
        self.maxHeld = max(1, maxHeld)
    }

    public var heldCount: Int { held.count }

    public func isHeld(_ uri: String) -> Bool { held[uri] != nil }

    public func isPending(_ uri: String) -> Bool { (pendingCounts[uri] ?? 0) > 0 }

    /// Adopts a resource after calling `startAccessingSecurityScopedResource`.
    /// Returns every resource that should have `stopAccessingSecurityScopedResource` called right away:
    /// - When `started` is false, does nothing and returns `[]`.
    /// - When `uri` is already held, refreshes LRU recency and returns `[resource]` to balance the
    ///   redundant second start immediately.
    /// - Otherwise inserts `uri` and evicts the oldest non-pending entry(s) past `maxHeld`.
    @discardableResult
    public mutating func adopt(_ uri: String, resource: Resource, started: Bool) -> [Resource] {
        guard started else { return [] }
        if held[uri] != nil {
            heldOrder.removeAll { $0 == uri }
            heldOrder.append(uri)
            return [resource]
        }
        held[uri] = resource
        heldOrder.append(uri)
        var toStop: [Resource] = []
        while held.count > maxHeld {
            guard let victimIndex = heldOrder.firstIndex(where: { (pendingCounts[$0] ?? 0) == 0 && $0 != uri }) else {
                break
            }
            let victim = heldOrder.remove(at: victimIndex)
            if let removed = held.removeValue(forKey: victim) {
                toStop.append(removed)
            }
        }
        return toStop
    }

    /// Protects `uri` across an async playback handoff.
    public mutating func beginPending(_ uri: String) {
        pendingCounts[uri, default: 0] += 1
    }

    /// Ends one pending handoff lease for `uri`.
    public mutating func endPending(_ uri: String) {
        guard let count = pendingCounts[uri] else { return }
        if count <= 1 {
            pendingCounts.removeValue(forKey: uri)
        } else {
            pendingCounts[uri] = count - 1
        }
    }

    /// Releases every held resource not in `activeUris` and not pending, returning them so the
    /// caller calls `stopAccessingSecurityScopedResource` on each.
    @discardableResult
    public mutating func sync(keepingActiveUris activeUris: Set<String>) -> [Resource] {
        var toStop: [Resource] = []
        var remainingOrder: [String] = []
        remainingOrder.reserveCapacity(heldOrder.count)
        for uri in heldOrder {
            if activeUris.contains(uri) || (pendingCounts[uri] ?? 0) > 0 {
                remainingOrder.append(uri)
            } else if let removed = held.removeValue(forKey: uri) {
                toStop.append(removed)
            }
        }
        heldOrder = remainingOrder
        return toStop
    }
}
