import Foundation

public struct CrashReport: Codable, Equatable, Sendable {
    public var schema: Int
    public var id: String
    public var platform: String
    public var os: String?
    public var appVersion: String
    public var build: String
    public var system: String
    public var kind: String
    public var happenedAt: String
    public var signature: String
    public var title: String
    public var problem: String
    public var place: String
    public var message: String?
    public var top: [String]
    public var details: String

    public init(schema: Int = 1, id: String, platform: String, os: String?, appVersion: String, build: String, system: String, kind: String,
                happenedAt: String, signature: String, title: String, problem: String, place: String, message: String?, top: [String],
                details: String) {
        self.schema = schema
        self.id = id
        self.platform = platform
        self.os = os
        self.appVersion = appVersion
        self.build = build
        self.system = system
        self.kind = kind
        self.happenedAt = happenedAt
        self.signature = signature
        self.title = title
        self.problem = problem
        self.place = place
        self.message = message
        self.top = top
        self.details = details
    }

    private enum Keys: String, CodingKey {
        case schema, id, platform, os, appVersion, build, system, kind, happenedAt, signature, title, problem, place, message, top, details
    }

    /// Optional fields are written as explicit nulls, as the other apps and the server write them.
    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: Keys.self)
        try c.encode(schema, forKey: .schema)
        try c.encode(id, forKey: .id)
        try c.encode(platform, forKey: .platform)
        try c.encode(os, forKey: .os)
        try c.encode(appVersion, forKey: .appVersion)
        try c.encode(build, forKey: .build)
        try c.encode(system, forKey: .system)
        try c.encode(kind, forKey: .kind)
        try c.encode(happenedAt, forKey: .happenedAt)
        try c.encode(signature, forKey: .signature)
        try c.encode(title, forKey: .title)
        try c.encode(problem, forKey: .problem)
        try c.encode(place, forKey: .place)
        try c.encode(message, forKey: .message)
        try c.encode(top, forKey: .top)
        try c.encode(details, forKey: .details)
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: Keys.self)
        schema = try c.decodeIfPresent(Int.self, forKey: .schema) ?? 1
        id = try c.decode(String.self, forKey: .id)
        platform = try c.decode(String.self, forKey: .platform)
        os = try c.decodeIfPresent(String.self, forKey: .os)
        appVersion = try c.decode(String.self, forKey: .appVersion)
        build = try c.decode(String.self, forKey: .build)
        system = try c.decode(String.self, forKey: .system)
        kind = try c.decode(String.self, forKey: .kind)
        happenedAt = try c.decode(String.self, forKey: .happenedAt)
        signature = try c.decode(String.self, forKey: .signature)
        title = try c.decode(String.self, forKey: .title)
        problem = try c.decode(String.self, forKey: .problem)
        place = try c.decode(String.self, forKey: .place)
        message = try c.decodeIfPresent(String.self, forKey: .message)
        top = try c.decode([String].self, forKey: .top)
        details = try c.decode(String.self, forKey: .details)
    }
}

public enum CrashState: String, Codable, Sendable, CaseIterable {
    case held, waiting, sent, refused, serverTooOld, kept, gaveUp
}

public struct CrashRecord: Codable, Equatable, Sendable {
    public var report: CrashReport
    public var serverId: String?
    public var state: CrashState
    public var tries: Int
    public var retryAfter: Int64
    public var releaseAt: Int64
    public var sentAt: Int64?
    public var sentTo: String?
    public var words: String?
    public var storedAt: Int64

    public init(report: CrashReport, serverId: String?, state: CrashState, tries: Int = 0, retryAfter: Int64 = 0, releaseAt: Int64 = 0,
                sentAt: Int64? = nil, sentTo: String? = nil, words: String? = nil, storedAt: Int64 = 0) {
        self.report = report
        self.serverId = serverId
        self.state = state
        self.tries = tries
        self.retryAfter = retryAfter
        self.releaseAt = releaseAt
        self.sentAt = sentAt
        self.sentTo = sentTo
        self.words = words
        self.storedAt = storedAt
    }

    public init(from decoder: Decoder) throws {
        enum K: String, CodingKey { case report, serverId, state, tries, retryAfter, releaseAt, sentAt, sentTo, words, storedAt }
        let c = try decoder.container(keyedBy: K.self)
        report = try c.decode(CrashReport.self, forKey: .report)
        serverId = try c.decodeIfPresent(String.self, forKey: .serverId)
        state = try c.decode(CrashState.self, forKey: .state)
        tries = try c.decodeIfPresent(Int.self, forKey: .tries) ?? 0
        retryAfter = try c.decodeIfPresent(Int64.self, forKey: .retryAfter) ?? 0
        releaseAt = try c.decodeIfPresent(Int64.self, forKey: .releaseAt) ?? 0
        sentAt = try c.decodeIfPresent(Int64.self, forKey: .sentAt)
        sentTo = try c.decodeIfPresent(String.self, forKey: .sentTo)
        words = try c.decodeIfPresent(String.self, forKey: .words)
        storedAt = try c.decodeIfPresent(Int64.self, forKey: .storedAt) ?? 0
    }
}

public enum CrashJson {
    private static func encoder() -> JSONEncoder {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
        return encoder
    }

    public static func encode(_ report: CrashReport) -> String { String(decoding: (try? encoder().encode(report)) ?? Data(), as: UTF8.self) }
    public static func encode(_ record: CrashRecord) -> String { String(decoding: (try? encoder().encode(record)) ?? Data(), as: UTF8.self) }

    public static func decodeRecord(_ data: Data) -> CrashRecord? { try? JSONDecoder().decode(CrashRecord.self, from: data) }
}

public enum CrashIds {
    public static let namespace = "6ba7b811-9dad-11d1-80b4-00c04fd430c8"

    public static func reportId(installId: String, itemKey: String) -> String { uuidV5(namespace: namespace, name: "\(installId):\(itemKey)") }

    public static func uuidV5(namespace: String, name: String) -> String {
        var bytes: [UInt8] = []
        let ns = Array(namespace.replacingOccurrences(of: "-", with: ""))
        for index in 0..<16 { bytes.append(UInt8(String(ns[index * 2...index * 2 + 1]), radix: 16) ?? 0) }
        bytes += Array(name.utf8)
        var digest = Array(Hashes.sha1(Data(bytes)).prefix(16))
        digest[6] = (digest[6] & 0x0F) | 0x50
        digest[8] = (digest[8] & 0x3F) | 0x80
        let hex = digest.map { String(format: "%02x", $0) }.joined()
        let h = Array(hex)
        func part(_ from: Int, _ to: Int) -> String { String(h[from..<to]) }
        return "\(part(0, 8))-\(part(8, 12))-\(part(12, 16))-\(part(16, 20))-\(part(20, 32))"
    }
}

public enum CrashTitle {
    public static let units = 120
    public static let keptRunning = " (kept running)"

    public static func make(app: String, version: String, problem: String, place: String, placeShort: String? = nil,
                            keptRunning isKept: Bool = false) -> String {
        let short = placeShort ?? place
        let suffix = isKept ? keptRunning : ""
        let head = "\(app) \(version): \(problem)"
        var candidates: [String] = []
        if place.isEmpty {
            candidates.append(head)
        } else {
            candidates.append("\(head) in \(place)")
            if short != place { candidates.append("\(head) in \(short)") }
            candidates.append(head)
        }
        for candidate in candidates where Cuts.units(candidate + suffix) <= units { return candidate + suffix }
        return Cuts.cutAtWord(head, units - Cuts.units(suffix)) + suffix
    }
}

public struct CrashFacts: Sendable {
    public var platform: String
    public var os: String?
    public var kind: String
    public var installId: String
    public var itemKey: String
    public var appVersion: String
    public var build: String
    public var system: String
    public var happenedAtMs: Int64
    public var signature: String
    public var problem: String
    public var place: String
    public var placeShort: String
    public var message: String?
    public var top: [String]
    public var details: String

    public init(platform: String = "iphone", os: String? = nil, kind: String, installId: String, itemKey: String, appVersion: String,
                build: String, system: String, happenedAtMs: Int64, signature: String, problem: String, place: String,
                placeShort: String? = nil, message: String?, top: [String], details: String) {
        self.platform = platform
        self.os = os
        self.kind = kind
        self.installId = installId
        self.itemKey = itemKey
        self.appVersion = appVersion
        self.build = build
        self.system = system
        self.happenedAtMs = happenedAtMs
        self.signature = signature
        self.problem = problem
        self.place = place
        self.placeShort = placeShort ?? place
        self.message = message
        self.top = top
        self.details = details
    }
}

public enum CrashReports {
    public static let messageUnits = 1_000
    public static let systemUnits = 120
    public static let topLines = 24
    public static let topLineUnits = 300
    public static let detailsBytes = 400_000
    public static let versionChars = 40
    public static let buildChars = 20

    public static func timestamp(_ ms: Int64) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        formatter.timeZone = TimeZone(identifier: "UTC")
        return formatter.string(from: Date(timeIntervalSince1970: Double(ms / 1_000)))
    }

    /// The report: the message scrubbed with the person's needles then cut at a word to 1,000 units; top lines, system and place
    /// scrubbed by patterns only (a frame never meets a needle).
    public static func make(_ facts: CrashFacts, config: ScrubConfig) -> CrashReport {
        let patternsOnly = ScrubConfig(needles: [], folders: config.folders, headings: config.headings)
        var message: String?
        if let raw = facts.message {
            let scrubbed = DetailsScrub.text(raw, config: config)
            message = Cuts.trim(scrubbed).isEmpty ? nil : Cuts.cutAtWord(scrubbed, messageUnits)
        }
        var top = facts.top.prefix(topLines).map { Cuts.singleLine($0) }
        if !top.isEmpty { top = DetailsScrub.text(top.joined(separator: "\n"), config: patternsOnly).components(separatedBy: "\n") }
        top = top.map { Cuts.cutUnits($0, topLineUnits) }
        let app = IssueDraft.appWords(facts.platform, facts.os)
        let version = Cuts.cleanToken(facts.appVersion, allowPlusMinus: true, max: versionChars)
        return CrashReport(
            id: CrashIds.reportId(installId: facts.installId, itemKey: facts.itemKey), platform: facts.platform, os: facts.os,
            appVersion: version, build: Cuts.cleanToken(facts.build, allowPlusMinus: false, max: buildChars),
            system: Cuts.cutUnits(Cuts.singleLine(DetailsScrub.text(facts.system, config: patternsOnly)), systemUnits), kind: facts.kind,
            happenedAt: timestamp(facts.happenedAtMs), signature: facts.signature,
            title: CrashTitle.make(app: app, version: version, problem: facts.problem, place: facts.place, placeShort: facts.placeShort),
            problem: Cuts.cutUnits(Cuts.singleLine(facts.problem), 200), place: Cuts.cutUnits(Cuts.singleLine(facts.place), 200),
            message: message, top: top, details: Cuts.cutBytes(facts.details, detailsBytes))
    }

    public static func draftInput(_ report: CrashReport, log: String?) -> DraftInput {
        let day = String(report.happenedAt.prefix(10))
        return DraftInput(platform: report.platform, os: report.os, kind: report.kind, title: report.title, message: report.message,
                          top: report.top, count: 1, firstSeen: day, lastSeen: day, versions: [report.appVersion],
                          appVersion: report.appVersion, build: report.build, system: report.system, signature: report.signature, log: log)
    }
}

/// Every word of this feature people read. No em dashes; phones say "this phone".
public enum CrashWords {
    public static let switchTitle = "Send crash reports to your Octo server"
    public static let switchSearchId = "crash_send"
    public static let rowTitle = "Crash reports"
    public static let rowSearchId = "crash_reports"
    public static let rowHelper = "Crashes and freezes Octo found, and where they went"
    public static let none = "None yet"
    public static let listTitle = "Crash reports"
    public static let empty = "Nothing has crashed. When Octo crashes or freezes, it shows up here."
    public static let keptHere = "Kept on this phone"
    public static let reportOnGitHub = "Report on GitHub"
    public static let copyDetails = "Copy details"
    public static let shareLog = "Share log file"
    public static let remove = "Remove"
    public static let removeConfirm = "Remove this report from this phone?"
    public static let copied = "Copied"
    public static let heldWords = "Waiting a moment"
    public static let gaveUpWords = "Couldn't send, kept on this phone"
    public static let refusedWords = "Not sent (the server refused it)"
    public static let waitingWords = "Waiting to send"
    public static let yourServer = "Your server"
    public static func tooOldWords(_ label: String) -> String { "\(label.isEmpty ? yourServer : label) needs an Octo update to take these" }
    public static func already(_ number: Int64) -> String {
        "This crash is already on GitHub as #\(number). The crash details are on your clipboard. Open #\(number) and paste them as a comment."
    }
    public static func openIssue(_ number: Int64) -> String { "Open #\(number)" }
    public static func hangsInOneDelivery(_ n: Int) -> String { "\(n) hangs like this in one delivery" }
    public static let rolledPast = "The memory log has rolled past this crash."
    public static let keywords = ["crash", "freeze", "hang", "bug", "report", "send", "problem", "error"]

    public static func switchHelper(server label: String) -> String {
        "When Octo crashes or freezes, the details go to \(label)'s dashboard, with your user name. Its owner can share them on GitHub to get it fixed. Addresses and file paths are taken out; a song, artist, album or playlist name inside an error can stay."
    }

    public static func send(to label: String) -> String { "Send to \(label)" }
    public static func sentTo(_ label: String) -> String { "Sent to \(label)" }

    /// A report's state in words; `label` names the server it goes to.
    public static func state(_ record: CrashRecord, label: String) -> String {
        switch record.state {
        case .sent: sentTo(record.sentTo ?? (label.isEmpty ? yourServer : label))
        case .waiting: waitingWords
        case .serverTooOld: tooOldWords(label)
        case .kept: keptHere
        case .refused: refusedWords
        case .held: heldWords
        case .gaveUp: gaveUpWords
        }
    }

    /// The row's subtitle: none yet, or the newest report's state (a count of the sent ones when the newest was sent). `records` are newest first.
    public static func summary(newest: CrashRecord?, count: Int, label: String = "") -> String {
        guard let newest else { return none }
        if newest.state == .sent, count > 1 { return "\(count) sent to \(newest.sentTo ?? (label.isEmpty ? yourServer : label))" }
        return state(newest, label: label)
    }
}
