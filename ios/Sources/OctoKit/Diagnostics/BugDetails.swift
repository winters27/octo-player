import Foundation

/// One name and its value in the report: a setting, or a field of the memory reading. A nil value
/// is one that was not read.
public struct DetailField: Sendable, Equatable {
    public let name: String
    public let value: String?

    public init(_ name: String, _ value: String?) {
        self.name = name
        self.value = value
    }
}

/// One launch as the report shows it. The time comes in already formatted
/// (yyyy-MM-dd'T'HH:mm:ss, local time); nothing here formats or parses a time.
public struct LaunchFacts: Codable, Sendable, Equatable {
    public let time: String
    public let kind: String
    public let phase: String
    public let minutes: Int64
    public let footprintMb: Int64?
    public let current: Bool

    public init(time: String, kind: String, phase: String, minutes: Int64, footprintMb: Int64?, current: Bool) {
        self.time = time
        self.kind = kind
        self.phase = phase
        self.minutes = minutes
        self.footprintMb = footprintMb
        self.current = current
    }
}

/// How many exits of one kind the system reported on one side, front or back.
public struct ExitCount: Codable, Sendable, Equatable {
    public let side: String
    public let kind: String
    public let count: Int

    public init(side: String, kind: String, count: Int) {
        self.side = side
        self.kind = kind
        self.count = count
    }
}

/// The known values the scrub replaces in the memory log and the crash text: server hosts and
/// labels, user names, and the app's bundle id, whose dot-separated parts are never replaced.
public struct ScrubNeedles: Sendable, Equatable {
    public let servers: [String]
    public let users: [String]
    public let packageName: String

    public init(servers: [String], users: [String], packageName: String) {
        self.servers = servers
        self.users = users
        self.packageName = packageName
    }
}

/// The report's sections after its first lines. A section left out is not written at all, its
/// heading included.
public enum BugDetailsSection: Sendable, Hashable {
    case launches, exits, memoryLog, crash
}

/// Everything a bug report is made from. A nil value is one that was not read.
public struct BugDetailsInput: Sendable, Equatable {
    public var version: String?
    public var build: String?
    public var system: String?
    public var upMinutes: Int64?
    public var memoryNow: [DetailField]
    public var settings: [DetailField]
    public var launches: [LaunchFacts]
    public var exits: [ExitCount]
    public var logLines: [String]
    public var crash: String?
    public var needles: ScrubNeedles
    public var leftOut: Set<BugDetailsSection>

    public init(version: String?, build: String?, system: String?, upMinutes: Int64?, memoryNow: [DetailField], settings: [DetailField],
                launches: [LaunchFacts], exits: [ExitCount], logLines: [String], crash: String?, needles: ScrubNeedles,
                leftOut: Set<BugDetailsSection> = []) {
        self.version = version
        self.build = build
        self.system = system
        self.upMinutes = upMinutes
        self.memoryNow = memoryNow
        self.settings = settings
        self.launches = launches
        self.exits = exits
        self.logLines = logLines
        self.crash = crash
        self.needles = needles
        self.leftOut = leftOut
    }
}

/// The settings the report names, as the phone holds them.
public struct BugDetailsChoices: Sendable, Equatable {
    public var player: PlayerPrefs
    public var stream: StreamPrefs
    public var offline: OfflinePrefs
    /// The sound in use: the current output's own settings when each output keeps its own.
    public var sound: SoundSettings
    public var serverSignedIn: Bool
    /// Nil while the family's account is not read yet.
    public var family: Bool?

    public init(player: PlayerPrefs, stream: StreamPrefs, offline: OfflinePrefs, sound: SoundSettings, serverSignedIn: Bool, family: Bool?) {
        self.player = player
        self.stream = stream
        self.offline = offline
        self.sound = sound
        self.serverSignedIn = serverSignedIn
        self.family = family
    }
}

/// The report's three counts; nil for one not read.
public struct BugDetailsCounts: Sendable, Equatable {
    public var librarySongs: Int?
    public var downloads: Int?
    public var savedSongs: Int?

    public init(librarySongs: Int? = nil, downloads: Int? = nil, savedSongs: Int? = nil) {
        self.librarySongs = librarySongs
        self.downloads = downloads
        self.savedSongs = savedSongs
    }
}

/// The text of "Details for a bug report", the same on both phones.
public enum BugDetails {
    public static let settingsNames: [String] = [
        "between songs",
        "crossfade seconds",
        "smart automix",
        "skip silence",
        "stream quality",
        "song cache",
        "downloads on Wi-Fi only",
        "animated art",
        "sound shaping",
        "theme",
        "server signed in",
        "family",
        "library songs",
        "downloads",
        "saved songs",
    ]

    public static let exitKinds: [String] = [
        "normal",
        "abnormal",
        "watchdog",
        "memory limit",
        "memory pressure",
        "locked file",
        "bad access",
        "illegal instruction",
        "CPU limit",
        "background task timeout",
    ]

    public static let launchesKept = 10
    public static let logLinesKept = 200
    public static let crashCapBytes = 256 * 1024
    /// The word for a header value or setting that was not read.
    public static let unknown = "unknown"

    static let sides = ["front", "back"]
    static let phasesPastLaunch: Set<String> = ["firstFrame", "active"]
    static let noneReported = "none reported"
    static let cutLine = "(cut at 256 KB)"

    /// The launch now running is active; a foreground launch that never drew its first frame
    /// stopped during launch; any other ran for its minutes.
    public static func verdict(_ launch: LaunchFacts) -> String {
        if launch.current { return "active" }
        if launch.kind == "foreground" && !phasesPastLaunch.contains(launch.phase) { return "during launch at \(launch.phase)" }
        return "ran \(launch.minutes) min, last footprint \(launch.footprintMb.map { "\($0) MB" } ?? unknown)"
    }

    /// One `<side> <kind>=<n>` line per side and kind with a count above 0, front before back,
    /// kinds in `exitKinds` order, or the one line `none reported`.
    public static func exitLines(_ exits: [ExitCount]) -> [String] {
        let lines = orderedExits(exits).map { "\($0.side) \($0.kind)=\($0.count)" }
        return lines.isEmpty ? [noneReported] : lines
    }

    /// Adds up entries of the same side and kind and keeps those above 0, in report order. An
    /// unknown side or kind is left out.
    static func orderedExits(_ exits: [ExitCount]) -> [(side: String, kind: String, count: Int)] {
        var sums: [String: [String: Int]] = [:]
        for exit in exits where exit.count > 0 && sides.contains(exit.side) && exitKinds.contains(exit.kind) {
            sums[exit.side, default: [:]][exit.kind, default: 0] += exit.count
        }
        var out: [(side: String, kind: String, count: Int)] = []
        for side in sides {
            for kind in exitKinds {
                if let count = sums[side]?[kind] { out.append((side: side, kind: kind, count: count)) }
            }
        }
        return out
    }

    /// The whole file: LF line ends and one final LF. Every line is scrubbed; the known values are
    /// replaced only in the memory log and the crash text.
    public static func text(_ input: BugDetailsInput) -> String {
        var values: [String: String?] = [:]
        for field in input.settings { values[field.name] = .some(field.value) }
        let now = input.memoryNow.map { "\($0.name)=\(orAsk($0.value))" }.joined(separator: " ")
        var fixed: [String] = [
            "Octo \(orUnknown(input.version)) (\(orUnknown(input.build)))",
            orUnknown(input.system),
            input.upMinutes.map { "Up for \($0 / 60) h \($0 % 60) min" } ?? "Up for \(unknown)",
            "Memory now: " + (now.isEmpty ? "?" : now),
            "Settings: " + settingsNames.map { "\($0)=\(orUnknown(values[$0] ?? nil))" }.joined(separator: ", "),
        ]
        if !input.leftOut.contains(.launches) {
            let launches = input.launches.suffix(launchesKept).map { "\($0.time) kind=\($0.kind) ended=\(verdict($0))" }
            fixed += ["", "Last launches (newest last):"] + (launches.isEmpty ? [noneReported] : Array(launches))
        }
        if !input.leftOut.contains(.exits) {
            fixed += ["", "Exits (last report):"] + exitLines(input.exits)
        }
        if !input.leftOut.contains(.memoryLog) {
            fixed += ["", "Memory log (newest last):"]
        }
        var lines = fixed.map { DetailsScrub.line($0, needles: nil) }
        if !input.leftOut.contains(.memoryLog) {
            let log = input.logLines.suffix(logLinesKept).map { DetailsScrub.line($0, needles: input.needles) }
            lines += log.isEmpty ? [noneReported] : Array(log)
        }
        if !input.leftOut.contains(.crash) {
            lines += ["", "Last crash (raw):"] + crashLines(input.crash, input.needles)
        }
        return lines.joined(separator: "\n") + "\n"
    }

    /// The crash text scrubbed line by line, then cut to whole lines within `crashCapBytes` (a
    /// first line longer than that is cut inside it), ending with the cut line when anything was
    /// left out. CRLF and a lone CR become LF first.
    static func crashLines(_ crash: String?, _ needles: ScrubNeedles) -> [String] {
        guard let crash, !crash.allSatisfy(\.isWhitespace) else { return [noneReported] }
        var text = lfOnly(crash)
        if text.unicodeScalars.last == "\n" { text.unicodeScalars.removeLast() }
        var kept: [String] = []
        var bytes = 0
        for raw in splitOnLF(text) {
            let line = DetailsScrub.line(raw, needles: needles)
            let size = line.utf8.count + 1
            if bytes + size > crashCapBytes {
                if kept.isEmpty { kept.append(cutToBytes(line, crashCapBytes - 1)) }
                kept.append(cutLine)
                return kept
            }
            kept.append(line)
            bytes += size
        }
        return kept
    }

    /// CRLF and a lone CR made LF, scalar by scalar.
    static func lfOnly(_ text: String) -> String {
        var out = String.UnicodeScalarView()
        var afterCR = false
        for scalar in text.unicodeScalars {
            if afterCR && scalar == "\n" {
                afterCR = false
                continue
            }
            afterCR = scalar == "\r"
            out.append(afterCR ? "\n" : scalar)
        }
        return String(out)
    }

    /// The pieces between LFs, empty ones kept.
    static func splitOnLF(_ text: String) -> [String] {
        text.unicodeScalars.split(separator: "\n", omittingEmptySubsequences: false).map { String(Substring($0)) }
    }

    /// The longest start of the line, whole scalars only, within `limit` UTF-8 bytes.
    static func cutToBytes(_ line: String, _ limit: Int) -> String {
        var out = String.UnicodeScalarView()
        var bytes = 0
        for scalar in line.unicodeScalars {
            let size = UTF8.width(scalar)
            if bytes + size > limit { break }
            bytes += size
            out.append(scalar)
        }
        return String(out)
    }

    private static func orUnknown(_ value: String?) -> String {
        guard let value, !value.isEmpty else { return unknown }
        return value
    }

    private static func orAsk(_ value: String?) -> String {
        guard let value, !value.isEmpty else { return "?" }
        return value
    }

    // MARK: Settings

    /// The 15 settings in `settingsNames` order: choices and counts only. Nil `choices` (nothing
    /// of the app read) leaves every choice unknown.
    public static func settings(_ choices: BugDetailsChoices?, counts: BugDetailsCounts) -> [DetailField] {
        let values: [String?] = [
            choices.map { betweenSongsWord($0.player.betweenSongs) },
            choices.map { String($0.player.crossfadeSeconds) },
            choices.map { String($0.player.betweenSongs == .automix) },
            choices.map { String($0.player.skipSilence) },
            choices.map { "\($0.stream.wifi.storedName)/\($0.stream.mobile.storedName)" },
            choices.map { $0.offline.cacheSize.storedName },
            choices.map { String($0.offline.wifiOnly) },
            choices.map { $0.player.animatedArt.storedName },
            choices.map { String(soundShaping($0.sound)) },
            choices.map { themeValue($0.player.themes) },
            choices.map { String($0.serverSignedIn) },
            choices?.family.map { String($0) },
            counts.librarySongs.map { String($0) },
            counts.downloads.map { String($0) },
            counts.savedSongs.map { String($0) },
        ]
        return zip(settingsNames, values).map { DetailField($0.0, $0.1) }
    }

    /// Between songs as the report words it: `off` for Gapless.
    public static func betweenSongsWord(_ choice: BetweenSongs) -> String {
        switch choice {
        case .gapless: "off"
        case .crossfade: "crossfade"
        case .automix: "automix"
        }
    }

    /// Whether anything shapes the sound in use: the equalizer is on, a headphone correction is
    /// chosen, loudness leveling is not Off, or the preamp is not 0.
    public static func soundShaping(_ sound: SoundSettings) -> Bool {
        sound.eqEnabled || sound.correction != nil || sound.replayGain != .off || sound.preampDb != 0
    }

    /// The theme's stored name, or `<light>/<dark>` while it follows the phone.
    public static func themeValue(_ themes: ThemeSettings) -> String {
        themes.match ? "\(themes.light.storedName)/\(themes.dark.storedName)" : themes.theme.storedName
    }

    /// Whether this phone's account is in a family: false on a server with no family, nil while
    /// the account is not read yet, else whether its role is anything but Unmanaged.
    public static func family(supported: Bool, roleName: String?) -> Bool? {
        guard supported else { return false }
        guard let roleName else { return nil }
        return roleName != FamilyRole.unmanaged.rawValue
    }

    // MARK: Needles

    /// The scrub's known values from every kept server: its address's host, its home address's
    /// host, its label when not blank, and every user name; never a path, port or scheme.
    public static func needles(from servers: [StoredServer], packageName: String) -> ScrubNeedles {
        var hosts: [String] = []
        var users: [String] = []
        for server in servers {
            if let host = server.address.host, !host.isEmpty { hosts.append(host) }
            if let host = server.homeAddress?.host, !host.isEmpty { hosts.append(host) }
            if let label = server.label, !label.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { hosts.append(label) }
            if !server.username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { users.append(server.username) }
        }
        return ScrubNeedles(servers: hosts, users: users, packageName: packageName)
    }
}

// MARK: Waiting for a part

/// One answer, the first that comes: the work's or the deadline's.
private final class FirstAnswer<T: Sendable>: @unchecked Sendable {
    private let lock = NSLock()
    private var continuation: CheckedContinuation<T?, Never>?
    private var tasks: [Task<Void, Never>] = []
    private var done = false

    init(_ continuation: CheckedContinuation<T?, Never>) {
        self.continuation = continuation
    }

    func hold(_ task: Task<Void, Never>) {
        let late = lock.withLock { () -> Bool in
            if done { return true }
            tasks.append(task)
            return false
        }
        if late { task.cancel() }
    }

    func answer(_ value: T?) {
        let (waiting, running) = lock.withLock { () -> (CheckedContinuation<T?, Never>?, [Task<Void, Never>]) in
            if done { return (nil, []) }
            done = true
            let pending = (continuation, tasks)
            continuation = nil
            tasks = []
            return pending
        }
        waiting?.resume(returning: value)
        for task in running { task.cancel() }
    }
}

/// A part of the report that must answer in time.
public enum DetailsWait {
    /// The work's answer when it comes within `seconds`, else nil; the loser is canceled and a
    /// late answer is dropped.
    public static func first<T: Sendable>(within seconds: Double, _ work: @escaping @Sendable () async -> T) async -> T? {
        await withCheckedContinuation { (continuation: CheckedContinuation<T?, Never>) in
            let answer = FirstAnswer<T>(continuation)
            answer.hold(Task.detached(priority: .utility) { answer.answer(await work()) })
            answer.hold(Task.detached(priority: .utility) {
                try? await Task.sleep(nanoseconds: UInt64(max(0, seconds) * 1_000_000_000))
                answer.answer(nil)
            })
        }
    }
}

// MARK: The scrub

private func scrubRegex(_ pattern: String, _ options: NSRegularExpression.Options = []) -> NSRegularExpression {
    try! NSRegularExpression(pattern: pattern, options: options)
}

/// `word` with each ASCII letter as a class of both its cases: case-blind for ASCII only, the same
/// as the Android scrub's words.
private func caseBlind(_ word: String) -> String {
    word.map { character -> String in
        guard character.isASCII, character.isLetter else { return NSRegularExpression.escapedPattern(for: String(character)) }
        return "[\(character.uppercased())\(character.lowercased())]"
    }.joined()
}

/// A slash, plain, JSON-escaped or percent-encoded.
private let scrubSlash = #"(?:/|\\/|%2[Ff])"#
/// Any character but a line end (LF, CR, NEL, LS, PS), as the Android scrub's `.` reads it.
private let scrubAnyButLineEnd = #"[^\n\r\x{85}\x{2028}\x{2029}]"#
/// The end of the text, or just before a line end that ends it (never between a final CRLF's two
/// characters), as the Android scrub's `$` reads it.
private let scrubTextEnd = #"(?:\z|(?=\r\n\z)|(?=[\r\x{85}\x{2028}\x{2029}]\z)|(?<!\r)(?=\n\z))"#

/// A scheme and ://, also percent-encoded or with JSON-escaped slashes, up to just before an
/// ASCII space, a quote, < or >.
private let scrubAddress = scrubRegex([
    "(?:", caseBlind("http"), "[Ss]?|", caseBlind("ws"), "[Ss]?|", caseBlind("content"), "|", caseBlind("file"), ")",
    #"(?:://|%3[Aa]%2[Ff]%2[Ff]|:\\/\\/)[^ \t\n\x0B\f\r"'<>]*"#,
].joined())

private let scrubEmail = scrubRegex(#"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+"#)

/// A path under a folder that holds the person's files, up to just before a quote, the line end,
/// or a ), , or ] followed by a space or the line end; spaces inside it go with it.
private let scrubPath = scrubRegex([
    scrubSlash, "(?:", caseBlind("storage"), "|", caseBlind("sdcard"), "|", caseBlind("data"), scrubSlash, caseBlind("user"), "|",
    caseBlind("data"), scrubSlash, caseBlind("data"), "|", caseBlind("mnt"), "|", caseBlind("var"), scrubSlash, caseBlind("mobile"),
    "|", caseBlind("private"), scrubSlash, caseBlind("var"), ")", scrubSlash, scrubAnyButLineEnd, #"*?(?=["']|[),\]](?: |"#,
    scrubTextEnd, ")|", scrubTextEnd, ")",
].joined())

private let scrubIPv4 = scrubRegex(#"(?<![A-Za-z0-9_.])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![A-Za-z0-9_]|\.[0-9])"#)

private let scrubHex = "[0-9A-Fa-f]{1,4}"

/// Eight groups, or groups around one :: with at least one group.
private let scrubIPv6 = "(?:(?:\(scrubHex):){7}\(scrubHex)|(?:\(scrubHex)(?::\(scrubHex))*)?::\(scrubHex)(?::\(scrubHex))*|\(scrubHex)(?::\(scrubHex))*::)"

private let scrubIPv6InBrackets = scrubRegex(#"\["# + scrubIPv6 + #"(?:%[A-Za-z0-9_]+)?\]"#)

private let scrubIPv6Bare = scrubRegex(#"(?<![A-Za-z0-9_:])"# + scrubIPv6 + #"(?:%[A-Za-z0-9_]+)?(?![A-Za-z0-9_:])"#)

private let scrubJWT = scrubRegex(#"(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]*\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+"#)

/// A run of 32 or more ASCII letters, digits and _.
private let scrubRun = scrubRegex("[A-Za-z0-9_]{32,}")

/// The known values compiled once for the last set of them.
private struct KnownNeedles: Sendable {
    let needles: ScrubNeedles
    let regex: NSRegularExpression?
    let marks: [String: String]
}

private final class KnownNeedlesCache: @unchecked Sendable {
    let lock = NSLock()
    var known: KnownNeedles?
}

private let knownNeedlesCache = KnownNeedlesCache()

/// Takes out of a bug report line anything that could name the person, their server or their
/// music, in this order: addresses, emails, the known values (when given), paths, IP numbers,
/// JWTs, then any long token. Both phones run these steps; the cases are in the shared
/// bug-details/scrub-cases.txt.
public enum DetailsScrub {
    /// A run is a token when one of its pieces between _ is this long (and it holds a digit).
    static let pieceMin = 16
    /// A known value shorter than this is never replaced: it would hit ordinary words.
    static let needleMin = 3
    /// The words inside the scrub's own <...> marks, which a known value equal to one of them
    /// leaves alone.
    static let marks: Set<String> = ["address", "email", "server", "user", "path", "ip", "token"]

    public static func line(_ text: String, needles: ScrubNeedles?) -> String {
        var out = replacing(scrubAddress, in: text, with: "<address>")
        out = replacing(scrubEmail, in: out, with: "<email>")
        if let needles { out = replacingKnown(out, needles) }
        out = replacing(scrubPath, in: out, with: "<path>")
        out = replacing(scrubIPv4, in: out, with: "<ip>")
        out = replacing(scrubIPv6InBrackets, in: out, with: "<ip>")
        out = replacing(scrubIPv6Bare, in: out, with: "<ip>")
        out = replacing(scrubJWT, in: out, with: "<token>")
        return replacingEach(scrubRun, in: out) { run in isToken(run) ? "<token>" : run }
    }

    /// Words joined by _, such as a launch verdict, and long class names are not tokens: a token
    /// holds a digit and one unbroken piece of `pieceMin` or more.
    private static func isToken(_ run: String) -> Bool {
        run.unicodeScalars.contains { $0.value >= 0x30 && $0.value <= 0x39 }
            && run.split(separator: "_", omittingEmptySubsequences: false).contains { $0.utf16.count >= pieceMin }
    }

    private static func replacing(_ regex: NSRegularExpression, in text: String, with template: String) -> String {
        regex.stringByReplacingMatches(in: text, range: NSRange(location: 0, length: (text as NSString).length), withTemplate: template)
    }

    private static func replacingEach(_ regex: NSRegularExpression, in text: String, _ make: (String) -> String) -> String {
        let source = text as NSString
        var out = ""
        var last = 0
        for match in regex.matches(in: text, range: NSRange(location: 0, length: source.length)) {
            out += source.substring(with: NSRange(location: last, length: match.range.location - last))
            out += make(source.substring(with: match.range))
            last = match.range.location + match.range.length
        }
        return out + source.substring(from: last)
    }

    /// Each known value of `needleMin` or more UTF-16 units, longest first, case-blind, plain,
    /// percent-encoded and JSON-escaped, only where the character before and after it is not a
    /// letter or digit. A value equal to a part of the bundle id is skipped. One pass: a
    /// replacement is never scanned again.
    private static func replacingKnown(_ text: String, _ needles: ScrubNeedles) -> String {
        let known = compiled(needles)
        guard let regex = known.regex else { return text }
        let source = text as NSString
        var out = ""
        var last = 0
        for match in regex.matches(in: text, range: NSRange(location: 0, length: source.length)) {
            let range = match.range
            let end = range.location + range.length
            let value = source.substring(with: range)
            out += source.substring(with: NSRange(location: last, length: range.location - last))
            let inMark = range.location > 0 && end < source.length && source.character(at: range.location - 1) == 0x3C
                && source.character(at: end) == 0x3E && marks.contains(value.lowercased())
            out += inMark ? value : (known.marks[value.lowercased()] ?? value)
            last = end
        }
        return out + source.substring(from: last)
    }

    private static func compiled(_ needles: ScrubNeedles) -> KnownNeedles {
        knownNeedlesCache.lock.withLock {
            if let known = knownNeedlesCache.known, known.needles == needles { return known }
            let parts = needles.packageName.split(separator: ".").map { String($0).lowercased() }
            var forms: [(form: String, mark: String)] = []
            var seen: Set<String> = []
            for (values, mark) in [(needles.servers, "<server>"), (needles.users, "<user>")] {
                for raw in values {
                    let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard value.utf16.count >= needleMin, !parts.contains(value.lowercased()) else { continue }
                    for form in [value, percent(value), jsonEscaped(value)] where seen.insert(form.lowercased()).inserted {
                        forms.append((form: form, mark: mark))
                    }
                }
            }
            let ordered = forms.enumerated().sorted { a, b in
                let left = a.element.form.utf16.count
                let right = b.element.form.utf16.count
                return left != right ? left > right : a.offset < b.offset
            }.map(\.element)
            var regex: NSRegularExpression?
            if !ordered.isEmpty {
                let alternatives = ordered.map { NSRegularExpression.escapedPattern(for: $0.form) }.joined(separator: "|")
                regex = try? NSRegularExpression(pattern: #"(?<![\p{L}\p{N}])(?:"# + alternatives + #")(?![\p{L}\p{N}])"#,
                                                 options: [.caseInsensitive])
            }
            var marks: [String: String] = [:]
            for item in ordered where marks[item.form.lowercased()] == nil { marks[item.form.lowercased()] = item.mark }
            let known = KnownNeedles(needles: needles, regex: regex, marks: marks)
            knownNeedlesCache.known = known
            return known
        }
    }

    /// Every UTF-8 byte outside A-Z a-z 0-9 - . _ ~ as %XX.
    private static func percent(_ value: String) -> String {
        let digits = Array("0123456789ABCDEF")
        var out = ""
        for byte in value.utf8 {
            let unreserved = (byte >= 0x41 && byte <= 0x5A) || (byte >= 0x61 && byte <= 0x7A) || (byte >= 0x30 && byte <= 0x39)
                || byte == 0x2D || byte == 0x2E || byte == 0x5F || byte == 0x7E
            if unreserved {
                out.append(Character(Unicode.Scalar(byte)))
            } else {
                out.append("%")
                out.append(digits[Int(byte >> 4)])
                out.append(digits[Int(byte & 0x0F)])
            }
        }
        return out
    }

    /// The value as it sits inside a JSON string: \ as \\, " as \" and / as \/.
    private static func jsonEscaped(_ value: String) -> String {
        var out = String.UnicodeScalarView()
        for scalar in value.unicodeScalars {
            switch scalar {
            case "\\": out.append(contentsOf: #"\\"#.unicodeScalars)
            case "\"": out.append(contentsOf: #"\""#.unicodeScalars)
            case "/": out.append(contentsOf: #"\/"#.unicodeScalars)
            default: out.append(scalar)
            }
        }
        return String(out)
    }
}
