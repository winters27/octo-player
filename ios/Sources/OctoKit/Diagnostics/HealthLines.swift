import Foundation

/// The memory log's lines, the same forms on both phones: the time first (handed in formatted),
/// then the kind as one word, then name=value fields, the shared ones first and the iPhone's own
/// after them in the order given. Every value is one word: nil or empty prints ?, each ASCII space,
/// tab or line end becomes _.
public enum HealthLines {
    public static func start(time: String, version: String?, os: String, osVersion: String?, model: String?,
                             extra: [DetailField] = []) -> String {
        join(time, "start", fields([DetailField("version", version), DetailField("os", "\(word(os))_\(word(osVersion))"),
                                    DetailField("model", model)] + extra))
    }

    /// The memory line's fields from footprint on, formatted, as the report's "Memory now:" line shows them.
    public static func memoryFields(footprintMb: Int64?, availableMb: Int64?, app: String?, playing: Bool?, tapHops: Int64?,
                                    extra: [DetailField] = []) -> [DetailField] {
        let shared = [
            DetailField("footprint", footprintMb.map { String($0) }),
            DetailField("available", availableMb.map { String($0) }),
            DetailField("app", app),
            DetailField("playing", playing.map { $0 ? "yes" : "no" }),
            DetailField("tap", tapHops.map { String($0) }),
        ]
        return (shared + extra).map { DetailField($0.name, word($0.value)) }
    }

    /// The memory line has no kind word: the time, then min= and the fields.
    public static func memory(time: String, min: Int64?, footprintMb: Int64?, availableMb: Int64?, app: String?, playing: Bool?,
                              tapHops: Int64?, extra: [DetailField] = []) -> String {
        let shown = memoryFields(footprintMb: footprintMb, availableMb: availableMb, app: app, playing: playing, tapHops: tapHops,
                                 extra: extra)
        return join(time, "min=\(word(min.map { String($0) }))", shown.map { "\($0.name)=\($0.value ?? "?")" }.joined(separator: " "))
    }

    /// `previous` is the earlier launch's verdict as one word, or none.
    public static func launch(time: String, kind: String, previous: LaunchFacts?, extra: [DetailField] = []) -> String {
        let verdict = previous.map {
            BugDetails.verdict($0).replacingOccurrences(of: ", ", with: "_").replacingOccurrences(of: " ", with: "_")
        } ?? "none"
        return join(time, "launch", fields([DetailField("kind", kind), DetailField("previous", verdict)] + extra))
    }

    public static func phase(time: String, name: String, ms: Int64?) -> String {
        join(time, "phase", word(name), "ms=\(word(ms.map { String($0) }))")
    }

    public static func memoryWarning(time: String, beforeMb: Int64?, afterMb: Int64?, extra: [DetailField] = []) -> String {
        join(time, "memory_warning", fields([DetailField("before", beforeMb.map { String($0) }),
                                             DetailField("after", afterMb.map { String($0) })] + extra))
    }

    /// `<side>:<kind>=<n>` in the report's exits order, spaces in a kind as _; nil when no count is
    /// above 0, so no line is written.
    public static func exits(time: String, exits: [ExitCount]) -> String? {
        let counts = BugDetails.orderedExits(exits)
        if counts.isEmpty { return nil }
        return join(time, "exits", counts.map { "\($0.side):\($0.kind.replacingOccurrences(of: " ", with: "_"))=\($0.count)" }
            .joined(separator: " "))
    }

    public static func crash(time: String, extra: [DetailField] = []) -> String {
        join(time, "crash", fields(extra))
    }

    // MARK: The iPhone's own fields and kinds

    /// The copy origins `copy_start` names; any other word prints ?.
    public static let copyOrigins: Set<String> = ["auto", "asked", "signIn", "switched"]
    /// The sides `app=` names; any other word prints ?.
    public static let appSides: Set<String> = ["front", "back"]

    /// The memory line's iPhone fields after the shared ones: the statement cache's count, the
    /// missed columns, the two picture ledgers in MB and the saved-copy writers' pending KB.
    public static func iphoneMemoryFields(statements: Int?, missedColumns: Int?, artworkBytes: Int?, coverBytes: Int?,
                                          pendingBytes: Int?) -> [DetailField] {
        [
            DetailField("stmts", statements.map { String($0) }),
            DetailField("missed", missedColumns.map { String($0) }),
            DetailField("artwork", artworkBytes.map { String($0 / 1_048_576) }),
            DetailField("covers", coverBytes.map { String($0 / 1_048_576) }),
            DetailField("pending", pendingBytes.map { String($0 / 1_024) }),
        ]
    }

    /// The launch line's iPhone field: the unlock probe's latest answer.
    public static func launchExtra(protected answer: UnlockAnswer?) -> [DetailField] {
        [DetailField("protected", answer?.logWord)]
    }

    /// The crash line's iPhone fields: MetricKit's exception type and code, the signal, and (for an
    /// embedded extension) which extension crashed.
    public static func crashExtra(type: Int?, code: Int?, signal: Int?, process: CrashProcessKind? = nil) -> [DetailField] {
        var out = [DetailField("type", type.map { String($0) }), DetailField("code", code.map { String($0) }),
                   DetailField("signal", signal.map { String($0) })]
        if let process, process != .app { out.append(DetailField("process", process.rawValue)) }
        return out
    }

    public static func catalogOpen(time: String, result: CatalogOpenResult, ms: Int, code: Int32, walKB: Int?, tries: Int) -> String {
        join(time, "catalog_open", fields([
            DetailField("result", result.rawValue), DetailField("ms", String(ms)), DetailField("code", String(code)),
            DetailField("wal", walKB.map { String($0) }), DetailField("tries", String(tries)),
        ]))
    }

    public static func catalogSetAside(time: String, kb: Int) -> String {
        join(time, "catalog_set_aside", fields([DetailField("kb", String(kb))]))
    }

    public static func unlock(time: String, answer: UnlockAnswer) -> String {
        join(time, "unlock", fields([DetailField("answer", answer.logWord)]))
    }

    public static func copyStart(time: String, origin: String, app: String?) -> String {
        join(time, "copy_start", fields([
            DetailField("origin", copyOrigins.contains(origin) ? origin : nil),
            DetailField("app", app.flatMap { appSides.contains($0) ? $0 : nil }),
        ]))
    }

    public static func copyEnd(time: String, peakMb: Int64?) -> String {
        join(time, "copy_end", fields([DetailField("peak", peakMb.map { String($0) })]))
    }

    public static func hang(time: String, ms: Int64?, process: CrashProcessKind? = nil) -> String {
        var out = [DetailField("ms", ms.map { String($0) })]
        if let process, process != .app { out.append(DetailField("process", process.rawValue)) }
        return join(time, "hang", fields(out))
    }

    public static func diskWrites(time: String, mb: Int64?) -> String {
        join(time, "disk_writes", fields([DetailField("mb", mb.map { String($0) })]))
    }

    // MARK: Forms

    private static let asciiSpaces: Set<UInt32> = [0x20, 0x09, 0x0A, 0x0B, 0x0C, 0x0D]

    private static func word(_ value: String?) -> String {
        guard let value, !value.isEmpty else { return "?" }
        var out = String.UnicodeScalarView()
        for scalar in value.unicodeScalars { out.append(asciiSpaces.contains(scalar.value) ? "_" : scalar) }
        return String(out)
    }

    private static func fields(_ pairs: [DetailField]) -> String {
        pairs.map { "\($0.name)=\(word($0.value))" }.joined(separator: " ")
    }

    private static func join(_ parts: String...) -> String {
        parts.filter { !$0.isEmpty }.joined(separator: " ")
    }
}
