import Foundation
import Testing
@testable import OctoKit

/// The words table every app and the server read (`library-health-words.json`), rendered through
/// the functions this app uses.
@Suite struct HealthWordsTableTests {
    /// One input value of a row, as the table writes it.
    private enum Value: Decodable {
        case null
        case bool(Bool)
        case number(Double)
        case string(String)
        case array([Value])
        case object([String: Value])

        init(from decoder: Decoder) throws {
            let c = try decoder.singleValueContainer()
            if c.decodeNil() {
                self = .null
            } else if let bool = try? c.decode(Bool.self) {
                self = .bool(bool)
            } else if let number = try? c.decode(Double.self) {
                self = .number(number)
            } else if let string = try? c.decode(String.self) {
                self = .string(string)
            } else if let array = try? c.decode([Value].self) {
                self = .array(array)
            } else {
                self = .object(try c.decode([String: Value].self))
            }
        }

        /// The value as JSONSerialization writes it, so it can be decoded again as the wire type.
        var plain: Any {
            switch self {
            case .null: NSNull()
            case .bool(let value): value
            case .number(let value): value
            case .string(let value): value
            case .array(let values): values.map(\.plain)
            case .object(let values): values.mapValues(\.plain)
            }
        }
    }

    private struct Row: Decodable {
        let id: String
        let fn: String
        let input: [String: Value]
        let text: String

        enum CodingKeys: String, CodingKey { case id, fn, input = "in", text }
    }

    private struct Table: Decodable {
        let rows: [Row]
    }

    private struct TableProblem: Error, CustomStringConvertible {
        let description: String
    }

    /// A row's inputs, read strictly: a key of the wrong type, or a key the row's function does
    /// not take, fails the row by name.
    private struct Inputs {
        let id: String
        let values: [String: Value]

        func problem(_ what: String) -> TableProblem { TableProblem(description: "row \(id): \(what)") }

        func only(_ keys: Set<String>) throws {
            let strange = Set(values.keys).subtracting(keys)
            guard strange.isEmpty else { throw problem("unknown in keys \(strange.sorted())") }
        }

        func has(_ key: String) -> Bool { values[key] != nil }

        /// A string, or nil when the key is absent or null.
        func string(_ key: String) throws -> String? {
            switch values[key] {
            case nil, .some(.null): return nil
            case .some(.string(let text)): return text
            default: throw problem("\(key) is not a string")
            }
        }

        func bool(_ key: String) throws -> Bool? {
            switch values[key] {
            case nil, .some(.null): return nil
            case .some(.bool(let value)): return value
            default: throw problem("\(key) is not a bool")
            }
        }

        func int(_ key: String) throws -> Int? {
            switch values[key] {
            case nil, .some(.null): return nil
            case .some(.number(let value)) where value == value.rounded(): return Int(value)
            default: throw problem("\(key) is not a whole number")
            }
        }

        func array(_ key: String) throws -> [Value]? {
            switch values[key] {
            case nil, .some(.null): return nil
            case .some(.array(let items)): return items
            default: throw problem("\(key) is not an array")
            }
        }

        func object(_ key: String) throws -> Inputs? {
            switch values[key] {
            case nil, .some(.null): return nil
            case .some(.object(let inner)): return Inputs(id: "\(id) \(key)", values: inner)
            default: throw problem("\(key) is not an object")
            }
        }

        func required<T>(_ value: T?, _ key: String) throws -> T {
            guard let value else { throw problem("\(key) is missing") }
            return value
        }
    }

    /// What the app makes of one row: the texts it computes (each must equal the row's), and the
    /// groups the row stands for, which the table must keep. No texts: the server's own words.
    private struct Rendered {
        var texts: [String] = []
        var groups: [String] = []
    }

    /// The table found by walking up from this file to the repository root, the way the backup
    /// tests find their shared files.
    private static func rows() throws -> [Row] {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        var found: URL?
        while dir.path != "/" && !dir.path.isEmpty {
            let candidate = dir.appendingPathComponent("shared/core/src/commonTest/resources/library-health-words.json")
            if FileManager.default.fileExists(atPath: candidate.path) { found = candidate; break }
            dir = dir.deletingLastPathComponent()
        }
        guard let url = found else {
            throw TableProblem(description: "shared/core/src/commonTest/resources/library-health-words.json not found above \(#filePath)")
        }
        return try JSONDecoder().decode(Table.self, from: Data(contentsOf: url)).rows
    }

    private static func checkOf(_ input: Inputs) throws -> HealthCheck {
        let name = try input.required(input.string("check"), "check")
        guard let check = HealthCheck(rawValue: name) else { throw input.problem("check \(name) is not one this app knows") }
        return check
    }

    private static func ruleOf(_ input: Inputs) throws -> AlbumRule? {
        guard let name = try input.string("rule") else { return nil }
        guard let rule = AlbumRule(rawValue: name) else { throw input.problem("rule \(name) is not one this app knows") }
        return rule
    }

    /// A check's own action, the one a setting can turn off: Delete for copies, Better quality for
    /// songs with no length.
    private static func ownAction(_ check: HealthCheck) -> ActionBlocker? {
        switch check {
        case .duplicates: .delete
        case .noLength: .betterQuality
        default: nil
        }
    }

    private static func blockersOf(_ input: Inputs, _ check: HealthCheck) throws -> AdminBlockers {
        let blockers = try input.required(input.object("blockers"), "blockers")
        try blockers.only(["off", "action", "notListed", "rehearsal"])
        let action: ActionBlocker? = switch try blockers.string("action") {
        case nil: nil
        case "delete": .delete
        case "betterQuality": .betterQuality
        case let other?: throw blockers.problem("action \(other) is not one this app knows")
        }
        if let action, action != ownAction(check) { throw blockers.problem("action \(action) is not \(check.rawValue)'s own") }
        return AdminBlockers(off: try blockers.required(blockers.bool("off"), "off"), action: action,
                             notListed: try blockers.required(blockers.bool("notListed"), "notListed"),
                             rehearsal: try blockers.required(blockers.bool("rehearsal"), "rehearsal"))
    }

    private static func refusalOf(_ name: String, _ input: Inputs, _ check: HealthCheck) throws -> HealthRefusal {
        let sources = try input.string("sources") ?? ""
        switch name {
        case "OwnerOnly": return .ownerOnly
        case "Unknown": return .unknown
        case "NoUsername": return .noUsername
        case "OffListener": return .offListener
        case "AdminBlockers": return .adminBlockers(try blockersOf(input, check))
        case "CannotCovers": return .cannotCovers
        case "CannotTags": return .cannotTags
        case "CannotRemove": return .cannotRemove
        case "NoSource": return .noSource(sources: sources)
        case "NoSourceListener": return .noSourceListener(sources: sources)
        case "NotListedListener": return .notListedListener
        case "RehearsalListener": return .rehearsalListener
        case "ActionOffListener": return .actionOffListener
        default: throw input.problem("refusal \(name) is not one this app knows")
        }
    }

    /// A run row: whether it stopped, its join steps in order, and each step's answer, decoded as
    /// the app decodes the server's.
    private struct Run {
        let stopped: Bool
        let steps: [FixStep]
        let answers: [String: FileActionResult]
    }

    private static func runOf(_ input: Inputs) throws -> Run {
        try input.only(["stopped", "answers"])
        let stopped = try input.required(input.bool("stopped"), "stopped")
        let items = try input.required(input.array("answers"), "answers")
        guard !items.isEmpty else { throw input.problem("answers is empty") }
        var steps: [FixStep] = []
        var answers: [String: FileActionResult] = [:]
        for (index, item) in items.enumerated() {
            guard case .object(let values) = item else { throw input.problem("answers[\(index)] is not an object") }
            let answer = Inputs(id: "\(input.id) answers[\(index)]", values: values)
            try answer.only(["id", "action", "title", "like", "state", "detail", "unchanged", "merges", "mergeReason"])
            let id = try answer.required(answer.string("id"), "id")
            guard try answer.string("action") == "joinAlbum" else { throw answer.problem("action is not joinAlbum") }
            steps.append(.joinAlbum(id: id, title: try answer.required(answer.string("title"), "title"),
                                    like: try answer.required(answer.string("like"), "like")))
            let data = try JSONSerialization.data(withJSONObject: item.plain)
            answers[id] = try JSONDecoder().decode(FileActionResult.self, from: data)
        }
        return Run(stopped: stopped, steps: steps, answers: answers)
    }

    /// The run cases every surface renders the same way.
    private static let runCases: Set<String> = [
        "run.all-unchanged-apart-folder", "run.all-unchanged-no-reason", "run.cross-library-skip-only", "run.cross-library-and-failure",
        "run.two-reasons-one-album", "run.folder-and-applied-unknown", "run.unknown-only-from-written", "run.stopped-with-after-lines",
        "run.old-server-no-merges", "run.future-reason", "run.future-reason-unchanged", "run.skipped-other-reason",
        "run.failed-already-beside-unchanged",
    ]

    // Fails when the app's rule for a run's head or after-lines drifts from the server's. A
    // stopped case runs one more step after its answers, which the run's stop refuses.
    @Test @MainActor func everyRunCaseReadsAsTheTableSaysIt() async throws {
        var wrong: [String] = []
        var seen = Set<String>()
        for row in try Self.rows() where row.fn == "run" {
            seen.insert(row.id)
            let run = try Self.runOf(Inputs(id: row.id, values: row.input))
            let extra = FixStep.joinAlbum(id: "after", title: "After", like: "l9")
            var sent = 0
            let outcome = await runFix(run.stopped ? run.steps + [extra] : run.steps, send: { step in
                sent += 1
                guard let answer = run.answers[step.id] else { throw TableProblem(description: "\(row.id): no answer for \(step.id)") }
                return answer
            }, stop: { run.stopped && sent == run.steps.count })
            if outcome.stopped != run.stopped { wrong.append("\(row.id): stopped is \(outcome.stopped)") }
            let text = outcome.summary()
            if text != row.text { wrong.append("\(row.id): table says \(row.text.debugDescription), app says \(text.debugDescription)") }
        }
        #expect(wrong.isEmpty, "\(wrong.joined(separator: "\n"))")
        #expect(seen == Self.runCases)
    }

    /// The join reasons whose albums still show apart, as `after` rows name them.
    private static let apartKinds = ["folder", "folderOnly", "releaseIds", "libraries"]

    private static func render(_ row: Row) throws -> Rendered {
        let input = Inputs(id: row.id, values: row.input)
        switch row.fn {
        case "who":
            // A null refusal is the check's own advice, which the page says when nothing stops a fix.
            try input.only(["check", "refusal", "mixed", "blockers", "sources", "rule", "banner", "n", "crossLibrary"])
            let check = try checkOf(input)
            guard input.has("refusal") else { throw input.problem("refusal is missing") }
            let mixed = try input.bool("mixed") ?? false
            let cross = try input.bool("crossLibrary") ?? false
            guard let name = try input.string("refusal") else {
                guard !mixed, !cross, !input.has("blockers"), !input.has("sources") else { throw input.problem("no refusal takes no other inputs") }
                let rule = try ruleOf(input)
                let count = try input.int("n") ?? 2
                var group = rule.map { "who.none.\(check.rawValue).\($0.rawValue)" } ?? "who.none.\(check.rawValue)"
                if count == 1 { group = "who.none.one.\(check.rawValue)" }
                // The page's paragraph with what the check means taken off the front.
                let primary = checkWords(check: check, refusal: nil, rule: rule, fixable: false, mixed: false, count: count).primary
                let lead = "\(check.meaningFor(count: count)) "
                let advice = primary.hasPrefix(lead) ? String(primary.dropFirst(lead.count)) : primary
                return Rendered(texts: [advice], groups: [group])
            }
            guard !input.has("rule") else { throw input.problem("a refusal takes no rule") }
            let refusal = try refusalOf(name, input, check)
            var groups = ["who.\(name)", "who.\(name).\(check.rawValue)"]
            if mixed { groups.append("who.mixed") }
            let banner = try input.bool("banner") ?? false
            if banner { groups.append("who.banner.\(check.rawValue)") }
            if let sources = try input.string("sources") {
                groups.append("who.\(name).sources.\(sources.trimmingCharacters(in: .whitespaces).isEmpty ? "blank" : "named")")
            }
            if case .adminBlockers(let blockers) = refusal {
                groups.append("who.AdminBlockers.items\(min(blockers.items.count, 3))")
                switch blockers.action {
                case .some(.delete): groups.append("who.AdminBlockers.delete")
                case .some(.betterQuality): groups.append("who.AdminBlockers.betterQuality")
                case nil: break
                }
            }
            let count = try input.int("n") ?? 2
            if count == 1 { groups.append("who.one.\(check.rawValue)") }
            if cross {
                // Albums all kept apart by libraries: the page's words are what they mean and
                // nothing after it, so there is no who line to draw.
                guard check == .splitAlbums else { throw input.problem("crossLibrary is for split albums") }
                let primary = checkWords(check: check, refusal: refusal, rule: nil, fixable: false, mixed: mixed, banner: banner,
                                         count: count, crossLibrary: true).primary
                let lead = check.meaningFor(count: count, crossLibrary: true)
                guard primary.hasPrefix(lead) else { throw input.problem("the page's words do not start with what the albums mean: \(primary)") }
                let rest = String(primary.dropFirst(lead.count))
                return Rendered(texts: [rest.hasPrefix(" ") ? String(rest.dropFirst()) : rest],
                                groups: groups.map { "\($0).crossLibrary" } + ["who.crossLibrary\(count == 1 ? ".one" : "")"])
            }
            guard let said = whoLine(check, refusal, mixed: mixed, banner: banner, count: count) else { throw input.problem("the banner says it all, so the row has no words") }
            // The page's words end with the same sentence.
            let primary = checkWords(check: check, refusal: refusal, rule: nil, fixable: false, mixed: mixed, banner: banner, count: count).primary
            guard primary == "\(check.meaningFor(count: count)) \(said)" else { throw input.problem("the page's words do not end with the who line: \(primary)") }
            return Rendered(texts: [said], groups: groups)
        case "hand":
            try input.only(["check", "rule", "crossLibrary", "n"])
            let check = try checkOf(input)
            let rule = try ruleOf(input)
            let cross = try input.bool("crossLibrary") ?? false
            let count = try input.int("n") ?? 2
            var group = cross ? (count == 1 ? "hand.crossLibrary.one" : "hand.crossLibrary") : (rule.map { "hand.\(check.rawValue).\($0.rawValue)" } ?? "hand.\(check.rawValue)")
            if count == 1 && !cross { group = "hand.one.\(check.rawValue)" }
            return Rendered(texts: [handLine(check, rule: rule, crossLibrary: cross, count: count)], groups: [group])
        case "meaning":
            try input.only(["check", "crossLibrary", "n"])
            let check = try checkOf(input)
            let cross = try input.bool("crossLibrary") ?? false
            let count = try input.int("n") ?? 2
            return Rendered(texts: [check.meaningFor(count: count, crossLibrary: cross)],
                            groups: ["meaning.\(check.rawValue)\(cross ? ".crossLibrary" : "")\(count == 1 ? ".one" : "")"])
        case "fix":
            // The sentence over a check's preview, for the check's count of findings.
            try input.only(["check", "n"])
            let check = try checkOf(input)
            let count = try input.int("n") ?? 2
            return Rendered(texts: [check.fixMeaning(count: count)], groups: ["fix.\(check.rawValue)\(count == 1 ? ".one" : "")"])
        case "after":
            // `n` distinct albums, each one join answering why it still shows apart.
            try input.only(["kind", "n"])
            let kind = try input.required(input.string("kind"), "kind")
            let n = try input.required(input.int("n"), "n")
            guard n > 0 else { throw input.problem("n must be at least 1") }
            let merges: JoinMerges
            let reason: MergeReason?
            if kind == "unknown" {
                merges = .unknown
                reason = nil
            } else if apartKinds.contains(kind), let known = MergeReason(rawValue: kind) {
                merges = .no
                reason = known
            } else {
                throw input.problem("kind \(kind) is not one this app knows")
            }
            let answers = (0..<n).map { index in
                JoinAnswer(step: .joinAlbum(id: "t\(index)", title: "T", like: "lead\(index)"), merges: merges, reason: reason)
            }
            let group = kind == "unknown" ? "after.unknown" : "after.\(kind).\(n == 1 ? "1" : "many")"
            return Rendered(texts: [afterLines(answers).joined(separator: " ")], groups: [group])
        case "split":
            // Both folder rules give the one sentence.
            try input.only([])
            let only = SplitAlbum<LibraryTrack>(title: "A", artist: "B", parts: [], differences: [AlbumDifferenceValues(kind: .other, values: [])])
            return Rendered(texts: [only.summary(rule: .folder), only.summary(rule: .folderOnly)], groups: ["split"])
        case "sheet":
            try input.only(["rule"])
            let rule = try input.required(ruleOf(input), "rule")
            return Rendered(texts: [joinSheetRuleLine(rule) ?? ""], groups: ["sheet.\(rule.rawValue)"])
        case "head":
            if input.has("unchanged") {
                try input.only(["unchanged"])
                guard try input.bool("unchanged") == true else { throw input.problem("unchanged must be true") }
                return Rendered(texts: [albumTagsMatchedLine], groups: ["head.matched"])
            }
            try input.only(["n", "allMerged"])
            let n = try input.required(input.int("n"), "n")
            let merged = try input.required(input.bool("allMerged"), "allMerged")
            return Rendered(texts: [joinHead(n, merged: merged)], groups: ["head.\(merged ? "moved" : "gave").\(n == 1 ? "1" : "many")"])
        case "old":
            try input.only([])
            return Rendered(texts: [oldJoinLine], groups: ["old"])
        case "join":
            // A join's detail is the server's own words; the app says only the cross-library one,
            // on a row in place of Join.
            try input.only(["merges", "reason", "album", "unchanged"])
            let merges = try input.required(input.string("merges"), "merges")
            guard JoinMerges(rawValue: merges) != nil else { throw input.problem("merges \(merges) is not one this app knows") }
            let reason = try input.string("reason")
            if let reason, MergeReason(rawValue: reason) == nil { throw input.problem("reason \(reason) is not one this app knows") }
            guard merges == "no" && reason == "libraries" else { return Rendered() }
            return Rendered(texts: [crossLibraryJoinLine], groups: ["join.libraries"])
        case "run":
            // A whole run's summary, which needs the run itself: rendered by the run test below.
            _ = try runOf(input)
            return Rendered()
        default:
            throw input.problem("no renderer for fn \(row.fn)")
        }
    }

    // Fails without the change: none of the functions exist. The twin is every join row the app
    // leaves to the server.
    @Test func everyRowTheAppComputesReadsTheSameInTheTable() throws {
        let rows = try Self.rows()
        #expect(!rows.isEmpty)
        var rendered = 0
        var wrong: [String] = []
        for row in rows {
            let texts = try Self.render(row).texts
            if !texts.isEmpty { rendered += 1 }
            for text in texts where text != row.text {
                wrong.append("\(row.id): table says \(row.text.debugDescription), app says \(text.debugDescription)")
            }
        }
        #expect(wrong.isEmpty, "\(wrong.joined(separator: "\n"))")
        #expect(rendered > 0)
    }

    @Test func theTableHoldsEveryGroupTheAppComputes() throws {
        var have = Set<String>()
        for row in try Self.rows() {
            let rendered = try Self.render(row)
            if !rendered.texts.isEmpty { have.formUnion(rendered.groups) }
        }
        var needed: Set<String> = [
            "who.mixed", "who.AdminBlockers.items1", "who.AdminBlockers.items2", "who.AdminBlockers.items3",
            "who.AdminBlockers.delete", "who.AdminBlockers.betterQuality",
            "who.banner.Duplicates", "who.banner.NoLength", "hand.crossLibrary", "hand.crossLibrary.one",
            "meaning.SplitAlbums.crossLibrary", "meaning.SplitAlbums.crossLibrary.one",
            "split", "sheet.folder", "sheet.folderOnly", "sheet.tags", "sheet.unknown",
            "head.moved.1", "head.moved.many", "head.gave.1", "head.gave.many", "head.matched",
            "old", "join.libraries", "after.unknown",
            "who.NoSource.sources.blank", "who.NoSource.sources.named",
            "who.NoSourceListener.sources.blank", "who.NoSourceListener.sources.named",
        ]
        for refusal in ["OwnerOnly", "Unknown", "NoUsername", "OffListener", "AdminBlockers", "CannotCovers", "CannotTags", "CannotRemove",
                        "NoSource", "NoSourceListener", "NotListedListener", "RehearsalListener", "ActionOffListener"] {
            needed.insert("who.\(refusal)")
        }
        for check in HealthCheck.allCases where check != .duplicates {
            needed.insert("who.one.\(check.rawValue)")
        }
        // Albums all kept apart by libraries under every refusal a split albums page can show,
        // for one album and several, and the fill-in fixes' sentence for one song and several.
        for refusal in ["OwnerOnly", "Unknown", "NoUsername", "OffListener", "AdminBlockers", "CannotTags"] {
            needed.insert("who.\(refusal).crossLibrary")
        }
        needed.formUnion(["who.crossLibrary", "who.crossLibrary.one", "who.one.SplitAlbums.crossLibrary"])
        for check in [HealthCheck.noAlbumArtist, .noYear, .noGenre] {
            needed.insert("fix.\(check.rawValue)")
            needed.insert("fix.\(check.rawValue).one")
        }
        for group in ["who.none.one.NoLength", "hand.one.NoLength"] {
            needed.insert(group)
        }
        for check in HealthCheck.allCases {
            // Every verb, the advice with no refusal, and the hand line.
            needed.insert("who.OwnerOnly.\(check.rawValue)")
            needed.insert("who.Unknown.\(check.rawValue)")
            needed.insert("who.none.\(check.rawValue)")
            needed.insert("hand.\(check.rawValue)")
        }
        for rule in [AlbumRule.tags, .folder, .folderOnly, .unknown] {
            needed.insert("who.none.SplitAlbums.\(rule.rawValue)")
            needed.insert("hand.SplitAlbums.\(rule.rawValue)")
        }
        for kind in Self.apartKinds {
            needed.insert("after.\(kind).1")
            needed.insert("after.\(kind).many")
        }
        let missing = needed.subtracting(have)
        #expect(missing.isEmpty, "the table has no row for \(missing.sorted())")
    }
}
