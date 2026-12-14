import Foundation

/// One own frame's reduced name and whether its module is the app's own (rule 10 reads it).
public struct NameFrame: Equatable, Sendable {
    public let name: String
    public let ownModule: Bool

    public init(name: String, ownModule: Bool) {
        self.name = name
        self.ownModule = ownModule
    }
}

public enum SymbolReducer {
    public static let ownModules = ["Octo", "OctoKit", "OctoSystem", "OctoIntents", "ShareInbox"]

    public struct Reduced: Equatable, Sendable {
        public let name: String
        public let ownModule: Bool
    }

    private static let simplePrefixes = ["merged ", "@objc ", "static ", "partial apply forwarder for ", "key path getter for ",
                                         "key path setter for ", "variable initialization expression of "]
    private static let headerPrefixes = ["generic specialization ", "generic not re-abstracted specialization ",
                                         "function signature specialization "]
    private static let resumePattern = pattern("^\\([0-9]+\\) (suspend|await) resume partial function for ")
    private static let argumentPattern = pattern("^default argument [0-9]+ of ")
    private static let closurePattern = pattern("^(implicit )?closure #[0-9]+ ")
    private static let deferPattern = pattern("^\\$defer #[0-9]+ ")
    private static let localPattern = pattern("^[A-Za-z_$][A-Za-z0-9_$]* #[0-9]+ ")
    private static let extensionPattern = pattern("\\(extension in [^)]*\\):")
    private static let privatePattern = pattern("\\(([^()]*?) in _[0-9A-Fa-f]+\\)")
    private static let mangledPattern = pattern("\\$s[A-Za-z0-9_$]+")

    /// Every pattern is a literal of this file, made once: a whole app's names run through them.
    private static func pattern(_ text: String) -> NSRegularExpression {
        // swiftlint:disable:next force_try
        try! NSRegularExpression(pattern: text)
    }

    /// The reduced name, or nil for a thunk with no base name or an empty result.
    public static func reduce(_ symbol: String, demangle: (String) -> String? = { _ in nil }) -> Reduced? {
        var text = Cuts.trim(symbol)
        text = stripWrappers(text)
        text = stripUnmangledSuffix(text)
        if isThunk(text) { return nil }
        let core = reduceCore(text, demangle)
        let name = dropOwnModule(Cuts.trim(core.text))
        return name.isEmpty ? nil : Reduced(name: name, ownModule: core.own)
    }

    /// Rule 10: the first own frame whose module is the app's, else the first with a name.
    public static func place(of frames: [NameFrame]) -> NameFrame? {
        frames.first { $0.ownModule && !$0.name.isEmpty } ?? frames.first { !$0.name.isEmpty }
    }

    // MARK: Scanning

    private static func closer(_ chars: [Character], from i: Int, angleOnly: Bool) -> Int? {
        var depth = 0
        var k = i
        while k < chars.count {
            let c = chars[k]
            if c == "-", k + 1 < chars.count, chars[k + 1] == ">" {
                k += 2
                continue
            }
            if angleOnly {
                if c == "<" { depth += 1 } else if c == ">" {
                    depth -= 1
                    if depth == 0 { return k }
                }
            } else {
                if c == "(" || c == "[" || c == "<" { depth += 1 } else if c == ")" || c == "]" || c == ">" {
                    depth -= 1
                    if depth == 0 { return k }
                }
            }
            k += 1
        }
        return nil
    }

    /// The index of `needle` at bracket depth 0: the first, or the last.
    private static func topLevel(_ needle: String, in chars: [Character], last: Bool = false) -> Int? {
        let target = Array(needle)
        var depth = 0
        var found: Int?
        var k = 0
        while k < chars.count {
            let c = chars[k]
            if c == "-", k + 1 < chars.count, chars[k + 1] == ">" {
                k += 2
                continue
            }
            if depth == 0, c == target[0], k + target.count <= chars.count, chars[k..<k + target.count].elementsEqual(target) {
                if !last { return k }
                found = k
            }
            if c == "(" || c == "[" || c == "<" { depth += 1 } else if (c == ")" || c == "]" || c == ">") && depth > 0 { depth -= 1 }
            k += 1
        }
        return found
    }

    private static func firstMatch(_ pattern: NSRegularExpression, in text: String) -> NSTextCheckingResult? {
        pattern.firstMatch(in: text, range: NSRange(text.startIndex..., in: text))
    }

    private static func removing(_ pattern: NSRegularExpression, from text: String) -> String? {
        guard let match = firstMatch(pattern, in: text), let range = Range(match.range, in: text) else { return nil }
        return String(text[range.upperBound...])
    }

    // MARK: Rules

    /// Rule 1.
    static func stripWrappers(_ text: String) -> String {
        var s = text
        while true {
            let before = s
            for prefix in simplePrefixes where s.hasPrefix(prefix) { s = String(s.dropFirst(prefix.count)) }
            if s.hasPrefix("("), let rest = removing(resumePattern, from: s) { s = rest }
            if s.hasPrefix("default argument "), let rest = removing(argumentPattern, from: s) { s = rest }
            for head in headerPrefixes where s.hasPrefix(head) {
                let chars = Array(s)
                let open = head.count
                guard open < chars.count, chars[open] == "<", let close = closer(chars, from: open, angleOnly: true) else { continue }
                let rest = String(chars[(close + 1)...])
                if rest.hasPrefix(" of ") { s = String(rest.dropFirst(4)) }
            }
            if s == before { return s }
        }
    }

    /// Rule 2.
    static func stripUnmangledSuffix(_ text: String) -> String {
        guard let range = text.range(of: " with unmangled suffix \"", options: .backwards), text.hasSuffix("\"") else { return text }
        return String(text[..<range.lowerBound])
    }

    /// Rule 9.
    static func isThunk(_ text: String) -> Bool {
        text.hasPrefix("reabstraction thunk helper") || text.hasPrefix("outlined ") || text.hasPrefix("__swift_")
    }

    private static func startsOwn(_ text: String) -> Bool {
        for module in ownModules where text.hasPrefix(module + ".") || text.hasPrefix("(extension in \(module)):") { return true }
        return false
    }

    /// Rule 8.
    static func dropOwnModule(_ text: String) -> String {
        for module in ownModules where text.hasPrefix(module + ".") { return String(text.dropFirst(module.count + 1)) }
        return text
    }

    private static func reduceCore(_ text: String, _ demangle: (String) -> String?) -> (text: String, own: Bool) {
        if text.hasPrefix("protocol witness for ") { return witness(String(text.dropFirst("protocol witness for ".count)), demangle) }
        let chars = Array(text)
        let isClosure = firstMatch(closurePattern, in: text) != nil
        let isDefer = firstMatch(deferPattern, in: text) != nil
        let local = firstMatch(localPattern, in: text)
        if isClosure || isDefer || local != nil, let split = topLevel(" in ", in: chars, last: true) {
            let outer = reduceCore(stripUnmangledSuffix(Cuts.trim(String(chars[(split + 4)...]))), demangle)
            if isClosure || isDefer { return (outer.text + " (closure)", outer.own) }
            let name = String(text.prefix { $0 != " " })
            return (outer.text + "." + name, outer.own)
        }
        return basic(text, demangle)
    }

    /// Rule 3.
    private static func witness(_ rest: String, _ demangle: (String) -> String?) -> (text: String, own: Bool) {
        let chars = Array(rest)
        guard let at = topLevel(" in conformance ", in: chars) else { return basic(rest, demangle) }
        let subject = stripUnmangledSuffix(Cuts.trim(String(chars[..<at])))
        var tail = Array(String(chars[(at + " in conformance ".count)...]))
        if tail.first == "<", let close = closer(tail, from: 0, angleOnly: true) {
            tail = Array(String(tail[(close + 1)...]).drop { $0 == " " })
        }
        let end = topLevel(" : ", in: tail) ?? tail.count
        let type = Cuts.trim(String(tail[..<end]))
        let reducedSubject = basic(subject, demangle).text
        let lastPart = reducedSubject.split(separator: ".", omittingEmptySubsequences: true).last.map(String.init) ?? reducedSubject
        let own = startsOwn(type)
        return (cutClauses(type) + "." + lastPart, own)
    }

    /// Rules 5 to 7.
    private static func basic(_ input: String, _ demangle: (String) -> String?) -> (text: String, own: Bool) {
        var own = startsOwn(input)
        var text = input
        while let match = firstMatch(extensionPattern, in: text), let range = Range(match.range, in: text) {
            text.removeSubrange(range)
        }
        text = replacePrivate(text, demangle)
        text = replaceBareMangled(text, demangle)
        own = own || startsOwn(text)
        var out = cutClauses(text)
        if out.hasSuffix(".getter") { out = String(out.dropLast(".getter".count)) }
        for fixity in [" infix", " prefix", " postfix"] where out.hasSuffix(fixity) { out = String(out.dropLast(fixity.count)) }
        return (out, own)
    }

    /// Rule 6: `(x in _<hex>)` is `x`.
    private static func replacePrivate(_ text: String, _ demangle: (String) -> String?) -> String {
        var out = text
        let matches = privatePattern.matches(in: text, range: NSRange(text.startIndex..., in: text)).reversed()
        for match in matches {
            guard let whole = Range(match.range, in: out), let inner = Range(match.range(at: 1), in: out) else { continue }
            var name = String(out[inner])
            if name.hasPrefix("$s") { name = demangle(name).map(cutClauses) ?? name }
            out.replaceSubrange(whole, with: name)
        }
        return out
    }

    /// Rule 6: a bare `$s...` segment.
    private static func replaceBareMangled(_ text: String, _ demangle: (String) -> String?) -> String {
        var out = text
        for match in mangledPattern.matches(in: text, range: NSRange(text.startIndex..., in: text)).reversed() {
            guard let range = Range(match.range, in: out), let base = demangle(String(out[range])) else { continue }
            out.replaceSubrange(range, with: cutClauses(base))
        }
        return out
    }

    /// Rule 7: generic clauses at depth 0 removed, the argument list and all after it cut, a trailing ` : Type` cut.
    static func cutClauses(_ text: String) -> String {
        let chars = Array(text)
        var out = ""
        var k = 0
        while k < chars.count {
            let c = chars[k]
            if c == "<" {
                guard let close = closer(chars, from: k, angleOnly: true) else { break }
                k = close + 1
                continue
            }
            if c == "(" { break }
            if c == " ", k + 2 < chars.count, chars[k + 1] == ":", chars[k + 2] == " " { break }
            out.append(c)
            k += 1
        }
        return out
    }
}
