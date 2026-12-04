import Foundation

public enum LogRole: String, Sendable { case head, crash, history, log }

public struct HeadingTable: Sendable {
    public let total: Int
    private let head: Int
    private let crash: Int
    private let history: Int
    public let cutRest: String
    public let cutOlder: String
    private let roles: [(String, LogRole)]

    public func roleOf(_ line: String) -> LogRole? { roles.first { $0.0 == line }?.1 }
    public func headings() -> [(String, LogRole)] { roles }

    public func budget(_ role: LogRole) -> Int? {
        switch role {
        case .head: head
        case .crash: crash
        case .history: history
        case .log: nil
        }
    }

    public static let json = """
    {
     "version": 1,
     "total": 58000,
     "budgets": {"head": 2000, "crash": 30000, "history": 6000},
     "cut": {"rest": "(cut, the .txt file has the rest)", "older": "(older lines cut, the .txt file has them)"},
     "headings": {
      "Octo desktop:": "head",
      "Server:": "head",
      "Last crash (raw):": "crash",
      "Crash:": "crash",
      "Panic:": "crash",
      "Other threads:": "crash",
      "Last launches (newest last):": "history",
      "Exits (last report):": "history",
      "Memory log (newest last):": "log",
      "Log (newest last):": "log"
     }
    }

    """

    public static func parse(_ text: String) -> HeadingTable? {
        guard let data = text.data(using: .utf8), let root = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              (root["version"] as? Int) == 1, let total = root["total"] as? Int, let budgets = root["budgets"] as? [String: Int],
              let cut = root["cut"] as? [String: String], let rest = cut["rest"], let older = cut["older"],
              let headings = root["headings"] as? [String: String], let head = budgets["head"], let crash = budgets["crash"],
              let history = budgets["history"] else { return nil }
        var roles: [(String, LogRole)] = []
        for (heading, word) in headings.sorted(by: { $0.key < $1.key }) {
            guard let role = LogRole(rawValue: word) else { return nil }
            roles.append((heading, role))
        }
        return HeadingTable(total: total, head: head, crash: crash, history: history, cutRest: rest, cutOlder: older, roles: roles)
    }

    public static let embedded: HeadingTable = parse(json) ?? HeadingTable(
        total: 58_000, head: 2_000, crash: 30_000, history: 6_000, cutRest: "(cut, the .txt file has the rest)",
        cutOlder: "(older lines cut, the .txt file has them)", roles: [])
}

public enum LogCut {
    private struct Section {
        var heading: String?
        var role: LogRole
        var body: [String]
    }

    private static func cost(_ line: String) -> Int { Cuts.units(line) + 1 }

    private static func split(_ lines: [String], _ table: HeadingTable) -> [Section] {
        var sections: [Section] = []
        var current = Section(heading: nil, role: .head, body: [])
        for line in lines {
            if let role = table.roleOf(line) {
                if current.heading != nil || !current.body.isEmpty { sections.append(current) }
                current = Section(heading: line, role: role, body: [])
            } else {
                current.body.append(line)
            }
        }
        sections.append(current)
        return sections
    }

    private static func takeStart(_ lines: [String], _ remaining: Int, headingFirst: Bool, cutLine: String) -> ([String], Int) {
        let total = lines.reduce(0) { $0 + cost($1) }
        if total <= remaining { return (lines, total) }
        let cutCost = cost(cutLine)
        let room = remaining - cutCost
        if room < 0 { return ([], 0) }
        if headingFirst, let first = lines.first, cost(first) > room { return ([], 0) }
        var out: [String] = []
        var used = 0
        for line in lines {
            let lineCost = cost(line)
            if used + lineCost <= room {
                out.append(line)
                used += lineCost
            } else {
                let left = room - used
                if left >= 2 {
                    let part = Cuts.cutUnits(line, left - 1)
                    if !part.isEmpty {
                        used += cost(part)
                        out.append(part)
                    }
                }
                break
            }
        }
        out.append(cutLine)
        used += cutCost
        return (out, used)
    }

    private static func takeNewest(_ heading: String, _ body: [String], _ remaining: Int, cutLine: String) -> ([String], Int) {
        let headingCost = cost(heading)
        if headingCost > remaining { return ([], 0) }
        let rest = remaining - headingCost
        let totalBody = body.reduce(0) { $0 + cost($1) }
        if totalBody <= rest { return ([heading] + body, headingCost + totalBody) }
        let cutCost = cost(cutLine)
        let room = rest - cutCost
        if room < 0 { return ([heading], headingCost) }
        var kept: [String] = []
        var used = 0
        for line in body.reversed() {
            let lineCost = cost(line)
            if used + lineCost <= room {
                kept.append(line)
                used += lineCost
            } else {
                let left = room - used
                if left >= 2 {
                    let part = Cuts.tailUnits(line, left - 1)
                    if !part.isEmpty {
                        used += cost(part)
                        kept.append(part)
                    }
                }
                break
            }
        }
        kept.reverse()
        return ([heading, cutLine] + kept, headingCost + cutCost + used)
    }

    /// The log cut to `budget` units: the fixed sections (head, crash, history) first, each within its own budget and the
    /// whole one, then the log sections get what is left, newest lines kept.
    public static func cut(_ text: String, budget: Int, table: HeadingTable = .embedded) -> String {
        var trimmed = text
        while trimmed.hasSuffix("\n") { trimmed.removeLast() }
        let lines = trimmed.components(separatedBy: "\n")
        let sections = split(lines, table)
        let anyHeading = sections.contains { $0.heading != nil }
        var emitted = [[String]](repeating: [], count: sections.count)
        var global = budget
        for role in [LogRole.head, .crash, .history] {
            let roleBudget = table.budget(role) ?? 0
            var remaining = anyHeading ? min(roleBudget, global) : global
            for (index, section) in sections.enumerated() where section.role == role {
                var sectionLines: [String] = []
                if let heading = section.heading { sectionLines.append(heading) }
                sectionLines += section.body
                let (out, used) = takeStart(sectionLines, remaining, headingFirst: section.heading != nil, cutLine: table.cutRest)
                emitted[index] = out
                remaining -= used
                global -= used
            }
        }
        var remaining = global
        for (index, section) in sections.enumerated() where section.role == .log {
            guard let heading = section.heading else { continue }
            let (out, used) = takeNewest(heading, section.body, remaining, cutLine: table.cutOlder)
            emitted[index] = out
            remaining -= used
        }
        return emitted.flatMap { $0 }.joined(separator: "\n")
    }
}
