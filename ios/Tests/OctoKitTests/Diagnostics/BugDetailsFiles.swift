import Foundation
@testable import OctoKit

/// The bug report's shared files, which the Android tests read too, found by walking up from this
/// file to the repository's shared/core test resources, the way the health words table is found. A
/// leading BOM is dropped and CRLF becomes LF before anything is compared, so a checkout made with
/// other line ends reads the same lines; a missing file fails by its name.
enum BugDetailsFiles {
    struct Problem: Error, CustomStringConvertible {
        let description: String
    }

    static let folder = "shared/core/src/commonTest/resources/bug-details"

    static func url(_ name: String) throws -> URL {
        var dir = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
        while dir.path != "/" && !dir.path.isEmpty {
            let candidate = dir.appendingPathComponent(folder).appendingPathComponent(name)
            if FileManager.default.fileExists(atPath: candidate.path) { return candidate }
            dir = dir.deletingLastPathComponent()
        }
        throw Problem(description: "\(folder)/\(name) not found above \(#filePath)")
    }

    static func text(_ name: String) throws -> String {
        let raw = String(decoding: try Data(contentsOf: url(name)), as: UTF8.self)
        var scalars = Array(raw.unicodeScalars)
        if scalars.first?.value == 0xFEFF { scalars.removeFirst() }
        var out = String.UnicodeScalarView()
        for (index, scalar) in scalars.enumerated() {
            if scalar == "\r" && index + 1 < scalars.count && scalars[index + 1] == "\n" { continue }
            out.append(scalar)
        }
        return String(out)
    }

    static func lines(_ name: String) throws -> [String] { split(try text(name)) }

    /// The text's lines: the pieces between LFs, less the empty one after a final LF.
    static func split(_ text: String) -> [String] {
        var pieces = text.unicodeScalars.split(separator: "\n", omittingEmptySubsequences: false).map { String(Substring($0)) }
        if pieces.last == "" { pieces.removeLast() }
        return pieces
    }

    /// Blocks separated by an empty line, with # lines left out.
    static func blocks(_ name: String) throws -> [[String]] {
        var blocks: [[String]] = []
        var block: [String] = []
        for line in try lines(name) {
            if line.hasPrefix("#") { continue }
            if line.isEmpty {
                if !block.isEmpty { blocks.append(block) }
                block = []
            } else {
                block.append(line)
            }
        }
        if !block.isEmpty { blocks.append(block) }
        return blocks
    }

    /// What follows "<label>: " on a line, kept exactly.
    static func value(_ line: String, _ label: String) throws -> String {
        guard line.hasPrefix("\(label): "), let colon = line.range(of: ": ") else {
            throw Problem(description: "expected \"\(label): \" in: \(line)")
        }
        return String(line[colon.upperBound...])
    }

    /// A key the case must carry; a missing one fails by its name.
    static func need<T>(_ value: T?, _ key: String) throws -> T {
        guard let value else { throw Problem(description: "missing \"\(key)\"") }
        return value
    }

    /// An array of [name, value] pairs, value a string or null.
    static func fields(_ pairs: [[String?]]?) throws -> [DetailField] {
        try (pairs ?? []).map { pair in
            guard pair.count == 2, let name = pair[0] else { throw Problem(description: "a pair is [name, value]: \(pair)") }
            return DetailField(name, pair[1])
        }
    }

    /// phone-inputs.json as written.
    struct Inputs: Decodable {
        struct Needles: Decodable {
            let servers: [String]
            let users: [String]
            let package: String
        }

        let version: String?
        let build: String?
        let system: String?
        let upMinutes: Int64
        let memoryNow: [[String?]]
        let settings: [[String?]]
        let launches: [LaunchFacts]
        let exits: [ExitCount]
        let logLines: [String]
        let crash: String?
        let needles: Needles
    }

    static func inputs() throws -> BugDetailsInput {
        let root = try JSONDecoder().decode(Inputs.self, from: Data(try text("phone-inputs.json").utf8))
        return BugDetailsInput(
            version: root.version, build: root.build, system: root.system, upMinutes: root.upMinutes,
            memoryNow: try fields(root.memoryNow), settings: try fields(root.settings), launches: root.launches, exits: root.exits,
            logLines: root.logLines, crash: root.crash,
            needles: ScrubNeedles(servers: root.needles.servers, users: root.needles.users, packageName: root.needles.package))
    }

    /// One log-lines.txt case's inputs; each kind reads its own keys.
    struct LineInput: Decodable {
        let time: String
        let version: String?
        let os: String?
        let osVersion: String?
        let model: String?
        let extra: [[String?]]?
        let min: Int64?
        let footprintMb: Int64?
        let availableMb: Int64?
        let app: String?
        let playing: Bool?
        let tapHops: Int64?
        let kind: String?
        let previous: LaunchFacts?
        let name: String?
        let ms: Int64?
        let beforeMb: Int64?
        let afterMb: Int64?
        let exits: [ExitCount]?
    }
}
