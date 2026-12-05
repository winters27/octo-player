import Foundation

/// What one scrub depends on besides the text: the known values (each `server:<value>`,
/// `user:<value>` or a bare value, which is a user), the folders the device itself holds (path
/// prefixes, never known values) and the lines that are section headings (a line equal to one
/// skips the known values).
public struct ScrubConfig: Sendable, Equatable {
    public var needles: [String]
    public var folders: [String]
    public var headings: Set<String>

    public init(needles: [String] = [], folders: [String] = [], headings: Set<String> = []) {
        self.needles = needles
        self.folders = folders
        self.headings = headings
    }
}

/// The headings the app's details text writes. A details builder writes a heading only through
/// `line`, so the heading table (headings.json) and the builders cannot drift apart.
public enum DetailsHeading: String, CaseIterable, Sendable {
    case octoDesktop = "Octo desktop:"
    case lastCrash = "Last crash (raw):"
    case crash = "Crash:"
    case otherThreads = "Other threads:"
    case launches = "Last launches (newest last):"
    case exits = "Exits (last report):"
    case memoryLog = "Memory log (newest last):"

    public var line: String { rawValue }

    /// Every heading line: a line equal to one skips the known values.
    public static let lines: Set<String> = Set(allCases.map(\.rawValue))

    /// The lines of a details text that look like headings: line 1 and any line after a blank
    /// line, when it ends with a colon.
    public static func shaped(_ text: String) -> [String] {
        var found: [String] = []
        var afterBlank = true
        for line in DetailsScrub.splitLines(text) {
            if afterBlank && line.hasSuffix(":") { found.append(line) }
            afterBlank = DetailsScrub.trimWhite(line).isEmpty
        }
        return found
    }
}

/// The known-value filter and the folder cleaning, the same rules as the Kotlin `Needles` and the
/// Rust `needles_from`.
public enum NeedleFilter {
    /// A known value shorter than this many UTF-16 units is never used.
    public static let minUnits = 3

    /// Words that appear in Octo's own code, paths and frames: never a known value.
    public static let codeWords: [String] = [
        "app", "winters", "octo", "octo_audio", "octo_core", "navidrome", "localhost", "iphone", "ipad", "android",
        "ubuntu", "debian", "server", "user", "owner", "admin", "root", "home", "music", "slskd", "lidarr", "windows",
        "linux", "macos", "mac",
    ]

    private static let genericDevices: Set<String> = ["octo device", "android phone", "iphone", "ipad"]

    /// Equal when both are the same ASCII letters in any case.
    static func asciiEquals(_ a: String, _ b: String) -> Bool {
        let x = Array(a.utf16)
        let y = Array(b.utf16)
        guard x.count == y.count else { return false }
        for index in x.indices where x[index] != y[index] {
            let lowerX = (0x41...0x5A).contains(x[index]) ? x[index] + 32 : x[index]
            let lowerY = (0x41...0x5A).contains(y[index]) ? y[index] + 32 : y[index]
            if lowerX != lowerY { return false }
        }
        return true
    }

    /// Whether a known value is usable at all: 3 or more UTF-16 units and not a code word.
    public static func usable(_ value: String) -> Bool {
        let trimmed = DetailsScrub.trimWhite(value)
        return trimmed.utf16.count >= minUnits && !codeWords.contains { asciiEquals($0, trimmed) }
    }

    /// A configured folder as a path prefix: trimmed, without trailing separators, and rooted (`/`,
    /// a drive letter with a separator, or `\\`) with at least one level below the root. Anything
    /// else (a relative path, only `/`, a bare drive) is nil.
    public static func cleanFolder(_ raw: String) -> String? {
        var scalars = Array(DetailsScrub.trimWhite(raw).unicodeScalars)
        while let last = scalars.last, last == "/" || last == "\\" { scalars.removeLast() }
        guard let first = scalars.first else { return nil }
        let second = scalars.count > 1 ? scalars[1] : nil
        let third = scalars.count > 2 ? scalars[2] : nil
        let unix = first == "/"
        let drive = first.isASCII && first.properties.isAlphabetic && second == ":" && (third == "/" || third == "\\")
        let unc = scalars.count >= 2 && scalars[0] == "\\" && scalars[1] == "\\"
        let levels = scalars.count
        let rooted = (unix && levels > 1) || (drive && levels > 3) || (unc && levels > 2)
        guard rooted else { return nil }
        var view = String.UnicodeScalarView()
        view.append(contentsOf: scalars)
        return String(view)
    }

    /// The value of a needle entry: `server:<value>`, `user:<value>` or bare.
    public static func valueOf(_ entry: String) -> String {
        if entry.hasPrefix("server:") { return String(entry.dropFirst("server:".count)) }
        if entry.hasPrefix("user:") { return String(entry.dropFirst("user:".count)) }
        return entry
    }

    /// The host's parent domain when it has 3 or more labels (and is not an IP number).
    static func parentDomain(_ host: String) -> String? {
        let labels = host.components(separatedBy: ".")
        if labels.count < 3 || labels.contains(where: \.isEmpty) { return nil }
        if let last = labels.last, last.utf8.allSatisfy({ $0 >= 0x30 && $0 <= 0x39 }) { return nil }
        return labels.dropFirst().joined(separator: ".")
    }

    /// The known values a report uses: servers first (each host followed by its parent domain),
    /// then users, device names and computer names (all marked `user`), each as `server:<value>`
    /// or `user:<value>`. Dropped: a value under 3 UTF-16 units, a code word, a device name that
    /// equals or is contained in `model`, or is a generic fallback, and a computer name equal to
    /// `osReleaseId`. A value already kept (any case) is not kept twice.
    public static func needles(servers: [String], users: [String], devices: [String], computers: [String], model: String = "",
                               osReleaseId: String? = nil) -> [String] {
        var out: [String] = []
        var seen: Set<String> = []
        func add(_ mark: String, _ value: String) {
            let trimmed = DetailsScrub.trimWhite(value)
            if usable(trimmed) && seen.insert(trimmed.lowercased()).inserted { out.append(mark + trimmed) }
        }
        for host in servers {
            add("server:", host)
            if let parent = parentDomain(DetailsScrub.trimWhite(host)) { add("server:", parent) }
        }
        for user in users { add("user:", user) }
        let lowerModel = model.lowercased()
        for device in devices {
            let name = DetailsScrub.trimWhite(device).lowercased()
            let generic = genericDevices.contains(name) || name.hasPrefix("octo for ")
            if name.isEmpty || generic || lowerModel.contains(name) { continue }
            add("user:", device)
        }
        for computer in computers {
            let same = osReleaseId.map { asciiEquals(DetailsScrub.trimWhite($0), DetailsScrub.trimWhite(computer)) } ?? false
            if !same { add("user:", computer) }
        }
        return out
    }
}

private func scrubRegex(_ pattern: String, _ options: NSRegularExpression.Options = []) -> NSRegularExpression {
    // Every pattern here is a literal of this file; a test fails when one does not compile.
    // swiftlint:disable:next force_try
    try! NSRegularExpression(pattern: pattern, options: options)
}

/// A character that is not a space, tab, line feed, vertical tab, form feed or carriage return.
private let scrubNotSpace = #"[^ \t\n\x0B\x0C\r]"#

private let scrubFrame = scrubRegex(
    #"^[ \t\n\x0B\x0C\r]*(?:at S+\(.*\)\z|at S+\.rs:[0-9]+(?::[0-9]+)?\z|at S+!S.*\+0x[0-9A-Fa-f]+\z|at S+\+0x[0-9A-Fa-f]+\z|at S+(?: .*)? \+ 0x[0-9A-Fa-f]+\z|[0-9]+: (?:0x[0-9A-Fa-f]+ - )?(?:<.+>|[^ \t\n\x0B\x0C\r:<]+)::S+(?:<.*>S*)?\z)"#
        .replacingOccurrences(of: "S", with: "\u{1}")
        .replacingOccurrences(of: "\u{1}", with: scrubNotSpace),
    [.dotMatchesLineSeparators]
)

private let scrubAddressStart = scrubRegex(#"(?:https?|wss?|content|file)(?:://|%3A%2F%2F|:\\/\\/)"#, [.caseInsensitive])
private let scrubEmail = scrubRegex(#"[A-Za-z0-9._%+-]+@[A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)+"#)
private let scrubPathHint = scrubRegex(#"[/\\]|%2F|%5C"#, [.caseInsensitive])

private let scrubSep = #"(?:/|\\/|%2F)"#
private let scrubFixedPath = scrubRegex(
    "(?:" + scrubSep + "(?:storage|sdcard|data" + scrubSep + "user|data" + scrubSep + "data|mnt|var" + scrubSep + "mobile|private" + scrubSep
        + "var|home|Users|root|media|srv|Volumes|var" + scrubSep + "containers)" + scrubSep
        + #"|(?<![A-Za-z0-9_])[A-Za-z](?::|%3A)(?:[\\/]|%5C|%2F)|\\\\[^\\ \t\n\x0B\x0C\r]+\\)"#,
    [.caseInsensitive]
)

private let scrubFolderSep = #"(?:\\\\|\\/|\\|/|%2F|%5C)"#

private let scrubIPv4Hint = scrubRegex(#"[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}\.[0-9]{1,3}"#)
private let scrubIPv4 = scrubRegex(#"(?<![A-Za-z0-9_.])(?:[0-9]{1,3}\.){3}[0-9]{1,3}(?![A-Za-z0-9_]|\.[0-9])"#)
private let scrubHex = "[0-9A-Fa-f]{1,4}"

/// Eight groups, or groups around one :: with at least one group.
private let scrubIPv6 = "(?:(?:\(scrubHex):){7}\(scrubHex)|(?:\(scrubHex)(?::\(scrubHex))*)?::\(scrubHex)(?::\(scrubHex))*|\(scrubHex)(?::\(scrubHex))*::)"
private let scrubIPv6Hint = scrubRegex(#"::|(?:[0-9A-Fa-f]{1,4}:){7}"#)
private let scrubIPv6InBrackets = scrubRegex(#"\["# + scrubIPv6 + #"(?:%[A-Za-z0-9_]+)?\]"#)
private let scrubIPv6Bare = scrubRegex(#"(?<![A-Za-z0-9_:])"# + scrubIPv6 + #"(?:%[A-Za-z0-9_]+)?(?![A-Za-z0-9_:])"#)
private let scrubJWT = scrubRegex(#"(?<![A-Za-z0-9_-])eyJ[A-Za-z0-9_-]*\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+"#)
private let scrubRun = scrubRegex("[A-Za-z0-9_]{32,}")

/// Takes out of a report's text anything that could name the person, their server or their music,
/// in this order: addresses, emails, the known values (when given), paths, IP numbers, JWTs, then
/// any long token. The text is split on every line break kind, each line is scrubbed alone and the
/// lines are joined with LF, so a path at the end of an inner line never reaches past it. The
/// Rust server and the Kotlin apps run the same steps; the cases every port passes are the shared
/// bug-details/scrub-cases.txt.
public enum DetailsScrub {
    /// What a line becomes when a pattern could not finish it.
    public static let removed = "<line removed>"

    private static let serverMark = "<server>"
    private static let userMark = "<user>"
    /// The words inside the scrub's own <...> marks, which a known value equal to one of them
    /// leaves alone.
    static let marks: Set<String> = ["address", "email", "server", "user", "path", "ip", "token", "text", "query"]
    /// A run is a token when one of its pieces between _ is this long (and it holds a digit).
    static let pieceMin = 16
    private static let cacheSize = 4

    /// The text with every line scrubbed: the pattern rules, then the known values of `needles`
    /// (none when nil) and its folders as path prefixes.
    public static func text(_ s: String, needles: ScrubNeedles? = nil) -> String {
        text(s, config: needles?.config ?? ScrubConfig())
    }

    public static func text(_ s: String, config: ScrubConfig) -> String {
        let compiled = Compiled.of(config)
        return splitLines(s).map { scrubLine($0, compiled) }.joined(separator: "\n")
    }

    /// One line, for callers that hold a single line.
    public static func line(_ text: String, needles: ScrubNeedles?) -> String {
        scrubLine(text, Compiled.of(needles?.config ?? ScrubConfig()))
    }

    /// Splits on CRLF, CR, LF, U+0085, U+2028 and U+2029 (never on a form feed), by Unicode
    /// scalars; the lines are the pieces between breaks, with the empty piece after a final break
    /// kept.
    static func splitLines(_ s: String) -> [String] {
        var lines: [String] = []
        var current = String.UnicodeScalarView()
        var afterCR = false
        for scalar in s.unicodeScalars {
            if afterCR && scalar == "\n" {
                afterCR = false
                continue
            }
            afterCR = false
            switch scalar.value {
            case 0x0A, 0x0D, 0x85, 0x2028, 0x2029:
                lines.append(String(current))
                current = String.UnicodeScalarView()
                afterCR = scalar.value == 0x0D
            default:
                current.append(scalar)
            }
        }
        lines.append(String(current))
        return lines
    }

    /// The text without leading and trailing White_Space characters.
    static func trimWhite(_ text: String) -> String {
        var scalars = Array(text.unicodeScalars)
        while let last = scalars.last, last.properties.isWhitespace { scalars.removeLast() }
        var start = 0
        while start < scalars.count, scalars[start].properties.isWhitespace { start += 1 }
        var view = String.UnicodeScalarView()
        view.append(contentsOf: scalars[start...])
        return String(view)
    }

    // MARK: Unit helpers

    private static func scalarAt(_ u: [UInt16], _ i: Int) -> Unicode.Scalar? {
        guard i >= 0, i < u.count else { return nil }
        let end = (UTF16.isLeadSurrogate(u[i]) && i + 1 < u.count) ? i + 2 : i + 1
        return String(decoding: u[i..<end], as: UTF16.self).unicodeScalars.first
    }

    private static func scalarBefore(_ u: [UInt16], _ i: Int) -> Unicode.Scalar? {
        guard i > 0, i <= u.count else { return nil }
        let start = (UTF16.isTrailSurrogate(u[i - 1]) && i >= 2 && UTF16.isLeadSurrogate(u[i - 2])) ? i - 2 : i - 1
        return String(decoding: u[start..<i], as: UTF16.self).unicodeScalars.first
    }

    /// A letter or a digit in any script (Unicode categories L and N).
    static func isLetterOrDigit(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter, .decimalNumber, .letterNumber,
             .otherNumber:
            return true
        default:
            return false
        }
    }

    /// Punctuation in any script (Unicode category P).
    private static func isPunctuation(_ scalar: Unicode.Scalar) -> Bool {
        switch scalar.properties.generalCategory {
        case .connectorPunctuation, .dashPunctuation, .openPunctuation, .closePunctuation, .initialPunctuation, .finalPunctuation,
             .otherPunctuation:
            return true
        default:
            return false
        }
    }

    private static func isAsciiSpace(_ c: UInt16) -> Bool { c == 0x20 || (c >= 0x09 && c <= 0x0D) }

    private static func range(_ from: Int, _ to: Int) -> NSRange { NSRange(location: from, length: to - from) }

    private static let scanOptions: NSRegularExpression.MatchingOptions = [.withTransparentBounds, .withoutAnchoringBounds]

    // MARK: The pattern rules

    private static func openedAfterQuote(_ u: [UInt16], _ start: Int) -> Bool { start > 0 && u[start - 1] == 0x27 }

    /// The last ' at or after `from` that is followed by the end of the line, a space or punctuation.
    private static func closingQuote(_ u: [UInt16], _ from: Int) -> Int? {
        var found: Int?
        var i = from
        while i < u.count {
            if u[i] == 0x27 {
                var closes = i + 1 >= u.count
                if !closes, let next = scalarAt(u, i + 1) { closes = next.properties.isWhitespace || isPunctuation(next) }
                if closes { found = i }
            }
            i += 1
        }
        return found
    }

    /// Where an address that began at `start` and whose scheme ends at `from` ends: just before an
    /// ASCII space, a double quote, < or >; when it began right after a quote, spaces go with it
    /// and it ends at the last quote that closes it.
    private static func addressEnd(_ u: [UInt16], _ start: Int, _ from: Int) -> Int {
        let afterQuote = openedAfterQuote(u, start)
        var end = u.count
        var i = from
        while i < u.count {
            let c = u[i]
            if c == 0x22 || c == 0x3C || c == 0x3E || (!afterQuote && isAsciiSpace(c)) {
                end = i
                break
            }
            i += 1
        }
        if afterQuote { end = min(end, closingQuote(u, from) ?? u.count) }
        return max(end, from)
    }

    /// The first ", or the first ), , or ] followed by a space or the end of the line, at or after
    /// `from`; else the end of the line.
    private static func lazyStop(_ u: [UInt16], _ from: Int) -> Int {
        var i = from
        while i < u.count {
            let c = u[i]
            if c == 0x22 { return i }
            if (c == 0x29 || c == 0x2C || c == 0x5D) && (i + 1 >= u.count || u[i + 1] == 0x20) { return i }
            i += 1
        }
        return u.count
    }

    /// Where a path that began at `start` and whose prefix ends at `from` ends. Spaces inside it go
    /// with it. A path that began right after a quote ends at the last quote that closes it (else
    /// at the end of the line) or at a double quote; any other path ends at `lazyStop`.
    private static func pathEnd(_ u: [UInt16], _ start: Int, _ from: Int) -> Int {
        let end: Int
        if openedAfterQuote(u, start) {
            let closing = closingQuote(u, from) ?? u.count
            let double = u[from...].firstIndex(of: 0x22)
            end = double.map { min(closing, $0) } ?? closing
        } else {
            end = lazyStop(u, from)
        }
        return max(end, from)
    }

    private static func scanAddresses(_ text: String) -> String {
        let ns = text as NSString
        let u = Array(text.utf16)
        var out = ""
        var last = 0
        var pos = 0
        while pos <= u.count {
            guard let found = scrubAddressStart.firstMatch(in: text, options: scanOptions, range: range(pos, u.count)) else { break }
            let end = addressEnd(u, found.range.location, found.range.location + found.range.length)
            out += ns.substring(with: range(last, found.range.location)) + "<address>"
            last = end
            pos = end
        }
        return out + ns.substring(from: last)
    }

    private static func replacing(_ regex: NSRegularExpression, in text: String, with template: String) -> String {
        regex.stringByReplacingMatches(in: text, range: NSRange(location: 0, length: (text as NSString).length), withTemplate: template)
    }

    private static func hinted(_ regex: NSRegularExpression, _ text: String) -> Bool {
        regex.firstMatch(in: text, range: NSRange(location: 0, length: (text as NSString).length)) != nil
    }

    private static func maskEmails(_ text: String) -> String {
        text.contains("@") ? replacing(scrubEmail, in: text, with: "<email>") : text
    }

    /// The path scan alone and how many rule searches it ran: each rule keeps its next match, so
    /// it searches again only once the scan has passed it.
    static func pathScanSearches(_ text: String, config: ScrubConfig) -> Int {
        var searched = 0
        _ = scanPaths(text, Compiled.of(config), searched: &searched)
        return searched
    }

    private static func scanPaths(_ text: String, _ compiled: Compiled) -> String {
        var ignored = 0
        return scanPaths(text, compiled, searched: &ignored)
    }

    private static func scanPaths(_ text: String, _ compiled: Compiled, searched: inout Int) -> String {
        guard hinted(scrubPathHint, text) else { return text }
        let ns = text as NSString
        let u = Array(text.utf16)
        let rules = compiled.folders + [scrubFixedPath]
        var next = [NSTextCheckingResult?](repeating: nil, count: rules.count)
        var done = [Bool](repeating: false, count: rules.count)
        var out = ""
        var last = 0
        var pos = 0
        while pos <= u.count {
            var bestStart = -1
            var bestFrom = -1
            for index in rules.indices where !done[index] {
                var found = next[index]
                if found == nil || found!.range.location < pos {
                    found = rules[index].firstMatch(in: text, options: scanOptions, range: range(pos, u.count))
                    searched += 1
                    next[index] = found
                    if found == nil {
                        done[index] = true
                        continue
                    }
                }
                if let found, bestStart < 0 || found.range.location < bestStart {
                    bestStart = found.range.location
                    bestFrom = found.range.location + found.range.length
                }
            }
            if bestStart < 0 { break }
            let end = pathEnd(u, bestStart, bestFrom)
            out += ns.substring(with: range(last, bestStart)) + "<path>"
            last = end
            pos = end
        }
        return out + ns.substring(from: last)
    }

    private static func maskIps(_ input: String) -> String {
        var line = input
        if hinted(scrubIPv4Hint, line) { line = replacing(scrubIPv4, in: line, with: "<ip>") }
        if hinted(scrubIPv6Hint, line) {
            line = replacing(scrubIPv6InBrackets, in: line, with: "<ip>")
            line = replacing(scrubIPv6Bare, in: line, with: "<ip>")
        }
        return line
    }

    private static func maskTokens(_ input: String) -> String {
        var line = input
        if line.contains("eyJ") { line = replacing(scrubJWT, in: line, with: "<token>") }
        let ns = line as NSString
        var out = ""
        var last = 0
        for match in scrubRun.matches(in: line, range: NSRange(location: 0, length: ns.length)) {
            out += ns.substring(with: range(last, match.range.location))
            let run = ns.substring(with: match.range)
            out += isToken(run) ? "<token>" : run
            last = match.range.location + match.range.length
        }
        return out + ns.substring(from: last)
    }

    /// Words joined by _, such as a launch verdict, and long class names are not tokens: a token
    /// holds a digit and one unbroken piece of `pieceMin` or more.
    private static func isToken(_ run: String) -> Bool {
        run.utf8.contains { $0 >= 0x30 && $0 <= 0x39 }
            && run.split(separator: "_", omittingEmptySubsequences: false).contains { $0.utf16.count >= pieceMin }
    }

    private static func scrubLine(_ line: String, _ compiled: Compiled) -> String {
        let frame = hinted(scrubFrame, line)
        let skipKnown = frame || compiled.headings.contains(line)
        var out = maskEmails(scanAddresses(line))
        if !skipKnown, let set = compiled.needles { out = replaceKnown(out, set) }
        out = scanPaths(out, compiled)
        out = maskIps(out)
        return maskTokens(out)
    }

    // MARK: The known values

    /// One form a known value is written in: the value, percent-encoded, or JSON-escaped.
    private struct Form {
        let text: String
        let mark: String
        let dotted: Bool
        let rule: NSRegularExpression
    }

    /// The known values compiled: one pattern that finds any form, and one pattern per form to tell
    /// which form (and so which mark) a hit is. Longest form first.
    private struct NeedleSet {
        let any: NSRegularExpression
        let forms: [Form]
        let byLower: [String: Int]
    }

    private static func parseNeedle(_ entry: String) -> (mark: String, value: String) {
        if entry.hasPrefix("server:") { return (serverMark, String(entry.dropFirst("server:".count))) }
        if entry.hasPrefix("user:") { return (userMark, String(entry.dropFirst("user:".count))) }
        return (userMark, entry)
    }

    /// Every UTF-8 byte outside A-Z a-z 0-9 - . _ ~ as %XX.
    static func percent(_ value: String) -> String {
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
    static func jsonEscaped(_ value: String) -> String {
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

    private static func buildNeedleSet(_ needles: [String]) -> NeedleSet? {
        var raws: [(text: String, mark: String, dotted: Bool)] = []
        var seen: Set<String> = []
        for entry in needles {
            let parsed = parseNeedle(entry)
            let value = trimWhite(parsed.value)
            guard NeedleFilter.usable(value) else { continue }
            for text in [value, percent(value), jsonEscaped(value)] where seen.insert(text.lowercased()).inserted {
                raws.append((text: text, mark: parsed.mark, dotted: value.contains(".")))
            }
        }
        let ordered = raws.enumerated().sorted { a, b in
            let left = a.element.text.utf16.count
            let right = b.element.text.utf16.count
            return left != right ? left > right : a.offset < b.offset
        }.map(\.element)
        var forms: [Form] = []
        for raw in ordered {
            let pattern = NSRegularExpression.escapedPattern(for: raw.text)
            guard let rule = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { continue }
            forms.append(Form(text: raw.text, mark: raw.mark, dotted: raw.dotted, rule: rule))
        }
        guard !forms.isEmpty else { return nil }
        let alternatives = forms.map { NSRegularExpression.escapedPattern(for: $0.text) }.joined(separator: "|")
        guard let any = try? NSRegularExpression(pattern: "(?:" + alternatives + ")", options: [.caseInsensitive]) else { return nil }
        var byLower: [String: Int] = [:]
        for (index, form) in forms.enumerated() where byLower[form.text.lowercased()] == nil { byLower[form.text.lowercased()] = index }
        return NeedleSet(any: any, forms: forms, byLower: byLower)
    }

    /// The character before `start` is not a letter or digit, or the text before it ends in a
    /// percent escape (%2F).
    private static func leftOk(_ u: [UInt16], _ start: Int) -> Bool {
        guard let before = scalarBefore(u, start) else { return true }
        if !isLetterOrDigit(before) { return true }
        func hex(_ c: UInt16) -> Bool { (c >= 0x30 && c <= 0x39) || (c >= 0x41 && c <= 0x46) || (c >= 0x61 && c <= 0x66) }
        return start >= 3 && u[start - 3] == 0x25 && hex(u[start - 2]) && hex(u[start - 1])
    }

    /// The character at `end` is not a letter or digit.
    private static func rightOk(_ u: [UInt16], _ end: Int) -> Bool {
        guard let after = scalarAt(u, end) else { return true }
        return !isLetterOrDigit(after)
    }

    /// The form that matches at `start`, where `foundEnd` ends the match the pattern for any form
    /// gave: that form when its right boundary holds, else the first form in order that matches
    /// there with its right boundary holding.
    private static func hitAt(_ set: NeedleSet, _ line: String, _ u: [UInt16], _ start: Int, _ foundEnd: Int) -> (end: Int, form: Form)? {
        let ns = line as NSString
        let matched = ns.substring(with: range(start, foundEnd))
        if let index = set.byLower[matched.lowercased()], rightOk(u, foundEnd) { return (foundEnd, set.forms[index]) }
        for form in set.forms {
            guard let found = form.rule.firstMatch(in: line, options: [.anchored], range: range(start, u.count)) else { continue }
            let end = found.range.location + found.range.length
            if rightOk(u, end) { return (end, form) }
        }
        return nil
    }

    /// A hit sitting inside the scrub's own <...> mark, whose word equals a known value.
    private static func inMark(_ u: [UInt16], _ start: Int, _ end: Int, _ matched: String) -> Bool {
        start > 0 && end < u.count && u[start - 1] == 0x3C && u[end] == 0x3E && marks.contains(matched.lowercased())
    }

    private static func isRunChar(_ c: UInt16) -> Bool {
        (c >= 0x41 && c <= 0x5A) || (c >= 0x61 && c <= 0x7A) || (c >= 0x30 && c <= 0x39) || c == 0x5F || c == 0x24 || c == 0x2D || c == 0x2E
    }

    /// The dot rule: a hit with . right before and after it is a package segment of a class name,
    /// and stays, only when every segment before it starts with a lowercase ASCII letter and the
    /// one after it starts with an uppercase ASCII letter. In a host or a file name it goes. A
    /// known value that itself holds a . never stays.
    private static func dotRuleKeeps(_ u: [UInt16], _ start: Int, _ end: Int, _ dotted: Bool) -> Bool {
        if dotted { return false }
        guard start > 0, u[start - 1] == 0x2E, end < u.count, u[end] == 0x2E else { return false }
        let before = start - 1
        var runStart = before
        while runStart > 0 && isRunChar(u[runStart - 1]) { runStart -= 1 }
        let left = u[runStart..<before]
        if left.isEmpty { return false }
        let lowercaseBefore = left.split(separator: 0x2E, omittingEmptySubsequences: false).allSatisfy { segment in
            if let first = segment.first { return first >= 0x61 && first <= 0x7A }
            return false
        }
        var runEnd = end + 1
        while runEnd < u.count && isRunChar(u[runEnd]) { runEnd += 1 }
        let right = u[(end + 1)..<runEnd]
        let first = right.split(separator: 0x2E, omittingEmptySubsequences: false).first
        let uppercaseAfter = first?.first.map { $0 >= 0x41 && $0 <= 0x5A } ?? false
        return lowercaseBefore && uppercaseAfter
    }

    /// Each known value, longest first, case-blind, plain, percent-encoded and JSON-escaped, only
    /// where the character before and after it is not a letter or digit (a percent escape before
    /// it also counts as a boundary). One pass: a replacement is never scanned again.
    private static func replaceKnown(_ line: String, _ set: NeedleSet) -> String {
        let ns = line as NSString
        let u = Array(line.utf16)
        var out = ""
        var last = 0
        var pos = 0
        while pos <= u.count {
            guard let found = set.any.firstMatch(in: line, options: scanOptions, range: range(pos, u.count)) else { break }
            let start = found.range.location
            let foundEnd = start + found.range.length
            let step = (UTF16.isLeadSurrogate(u[start]) && start + 1 < u.count) ? 2 : 1
            let hit = leftOk(u, start) ? hitAt(set, line, u, start, foundEnd) : nil
            guard let hit else {
                pos = start + step
                continue
            }
            let matched = ns.substring(with: range(start, hit.end))
            out += ns.substring(with: range(last, start))
            let keep = inMark(u, start, hit.end, matched) || dotRuleKeeps(u, start, hit.end, hit.form.dotted)
            out += keep ? matched : hit.form.mark
            last = hit.end
            pos = hit.end
        }
        return out + ns.substring(from: last)
    }

    // MARK: The compiled config

    private final class Compiled: @unchecked Sendable {
        let needles: NeedleSet?
        let folders: [NSRegularExpression]
        let headings: Set<String>

        init(_ config: ScrubConfig) {
            needles = DetailsScrub.buildNeedleSet(config.needles)
            folders = config.folders.compactMap { NeedleFilter.cleanFolder($0) }.compactMap { DetailsScrub.folderRegex($0) }
            headings = config.headings
        }

        private static let lock = NSLock()
        nonisolated(unsafe) private static var cache: [(config: ScrubConfig, compiled: Compiled)] = []

        static func of(_ config: ScrubConfig) -> Compiled {
            lock.lock()
            defer { lock.unlock() }
            if let index = cache.firstIndex(where: { $0.config == config }) {
                let entry = cache.remove(at: index)
                cache.insert(entry, at: 0)
                return entry.compiled
            }
            let built = Compiled(config)
            cache.insert((config: config, compiled: built), at: 0)
            if cache.count > DetailsScrub.cacheSize { cache.removeLast() }
            return built
        }
    }

    /// A configured folder as a path prefix: its separators in any form (plain, JSON-escaped,
    /// percent-encoded, either slash), a letter, digit or nothing before it, case-blind.
    private static func folderRegex(_ folder: String) -> NSRegularExpression? {
        var segments: [String] = []
        let parts = folder.split(omittingEmptySubsequences: false) { $0 == "/" || $0 == "\\" }
        for (index, segment) in parts.enumerated() where index == 0 || !segment.isEmpty {
            segments.append(NSRegularExpression.escapedPattern(for: String(segment)))
        }
        let pattern = "(?<![A-Za-z0-9_.-])" + segments.joined(separator: scrubFolderSep) + scrubFolderSep
        return try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive])
    }
}
