/// How often a live tap's worker drains: every `busyMs` while sound or a song start comes in,
/// every `idleMs` once `idleAfter` drains in a row took nothing, and every `busyMs` again from the
/// first drain that takes anything. The ring holds about 2.7 s of 48 kHz stereo, so sound that
/// starts during an idle wait reaches the tap within `idleMs + busyMs` and never overflows it.
public struct TapDrainPace: Sendable, Equatable {
    public static let busyMs = tapDrainMs
    public static let idleMs = 1_000
    public static let idleAfter = 10

    /// Drains in a row that took nothing, counted up to `idleAfter`.
    public private(set) var emptyDrains = 0

    public init() {}

    /// After a drain that took sound or a song start (`moved`), or took nothing: the wait until
    /// the next drain, in milliseconds.
    public mutating func after(moved: Bool) -> Int {
        if moved {
            emptyDrains = 0
            return Self.busyMs
        }
        emptyDrains = min(emptyDrains + 1, Self.idleAfter)
        return emptyDrains == Self.idleAfter ? Self.idleMs : Self.busyMs
    }
}
