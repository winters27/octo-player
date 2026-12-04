import Foundation

public struct DraftInput: Sendable {
    public var platform: String
    public var os: String?
    public var kind: String
    public var title: String
    public var message: String?
    public var top: [String]
    public var count: Int64
    public var firstSeen: String
    public var lastSeen: String
    public var versions: [String]
    public var appVersion: String
    public var build: String
    public var system: String
    public var signature: String
    public var log: String?

    public init(platform: String, os: String?, kind: String, title: String, message: String?, top: [String], count: Int64,
                firstSeen: String, lastSeen: String, versions: [String], appVersion: String, build: String, system: String,
                signature: String, log: String?) {
        self.platform = platform
        self.os = os
        self.kind = kind
        self.title = title
        self.message = message
        self.top = top
        self.count = count
        self.firstSeen = firstSeen
        self.lastSeen = lastSeen
        self.versions = versions
        self.appVersion = appVersion
        self.build = build
        self.system = system
        self.signature = signature
        self.log = log
    }
}

public struct Draft: Sendable, Equatable {
    public let repo: String
    public let title: String
    public let body: String
    public let url: String
    public let urlNoCopy: String
    public let urlPrefix: String
    public let encodedBody: String
    public let clipboard: String

    /// The eight fields in the order the shared case file lists them.
    public var fields: [(String, String)] {
        [("repo", repo), ("title", title), ("body", body), ("url", url), ("urlNoCopy", urlNoCopy), ("urlPrefix", urlPrefix),
         ("encodedBody", encodedBody), ("clipboard", clipboard)]
    }
}

public enum IssueDraft {
    public static let appRepo = "winters27/octo-player"
    public static let serverRepo = "winters27/octo"
    public static let titleUnits = 120
    private static let bodyCopied = "Octo copied them to your clipboard. Paste them below."
    private static let bodyCopiedLog = " The whole log is also a .txt file on this crash's page in Octo, if you want to attach it."
    private static let bodyNotCopied = "Copy them from this crash's page in Octo and paste them below."
    private static let bodyNotCopiedLog = " The whole log is also a .txt file there, if you want to attach it."

    public static func repoFor(_ platform: String) -> String { platform == "server" ? serverRepo : appRepo }

    public static func appWords(_ platform: String, _ os: String?) -> String {
        switch platform {
        case "android": return "Android"
        case "iphone": return "iPhone"
        case "server": return "Server"
        case "desktop":
            switch os {
            case "windows": return "Desktop (Windows)"
            case "linux": return "Desktop (Linux)"
            case "mac": return "Desktop (Mac)"
            default: return "Desktop"
            }
        default: return platform
        }
    }

    public static func looksLikeLine(_ number: String) -> String { "This looks like #\(number) again.\n\n" }

    public static func looksLikeUrl(_ draft: Draft, number: String, copyFailed: Bool) -> String {
        let base = copyFailed ? draft.urlNoCopy : draft.url
        let tail = draft.urlPrefix.utf16.count <= base.utf16.count ? String(base.dropFirst(draft.urlPrefix.count)) : ""
        return draft.urlPrefix + UrlEncode.component(looksLikeLine(number)) + tail
    }

    private static func flat(_ value: String) -> String {
        value.replacingOccurrences(of: "`", with: "").replacingOccurrences(of: "\r\n", with: " ")
            .replacingOccurrences(of: "\r", with: " ").replacingOccurrences(of: "\n", with: " ")
    }

    private static func cell(_ value: String) -> String {
        let cleaned = flat(value).replacingOccurrences(of: "|", with: "\\|")
        return Cuts.trim(cleaned).isEmpty ? "unknown" : cleaned
    }

    private static func fenceFor(_ content: String) -> String {
        var longest = 0
        var run = 0
        for scalar in content.unicodeScalars {
            if scalar == "`" {
                run += 1
                longest = max(longest, run)
            } else {
                run = 0
            }
        }
        return String(repeating: "`", count: max(longest + 1, 3))
    }

    private static func seenText(_ count: Int64, _ first: String, _ last: String) -> String {
        let firstCell = cell(first)
        let lastCell = cell(last)
        if count <= 1 { return "once, \(lastCell)" }
        if firstCell == lastCell { return "\(count) times, \(firstCell)" }
        return "\(count) times, \(firstCell) to \(lastCell)"
    }

    private static func textBlock(_ title: String, _ content: String, _ fence: String) -> String { "**\(title)**\n\n\(fence)text\n\(content)\n\(fence)" }

    private static func detailsBlock(_ fence: String, _ content: String) -> String {
        "<details><summary>Full log</summary>\n\n\(fence)text\n\(content)\n\(fence)\n\n</details>"
    }

    private static func issueBody(_ app: String, _ version: String, _ signature: String, _ words: String) -> String {
        "**What happened:** (a line about what you were doing helps)\n\n`\(app) \(flat(version))` signature `\(flat(signature))`\n\n**Crash details:** \(words)\n"
    }

    public static func build(_ input: DraftInput, table: HeadingTable = .embedded) -> Draft {
        let app = appWords(input.platform, input.os)
        let repo = repoFor(input.platform)
        let title = Cuts.cutAtWord(input.title, titleUnits)
        let hasLog = input.log != nil
        let copied = hasLog ? bodyCopied + bodyCopiedLog : bodyCopied
        let notCopied = hasLog ? bodyNotCopied + bodyNotCopiedLog : bodyNotCopied
        let body = issueBody(app, input.appVersion, input.signature, copied)
        let bodyNoCopy = issueBody(app, input.appVersion, input.signature, notCopied)
        let urlPrefix = "https://github.com/\(repo)/issues/new?title=\(UrlEncode.component(title))&body="
        let encodedBody = UrlEncode.component(body)
        let url = urlPrefix + encodedBody
        let urlNoCopy = urlPrefix + UrlEncode.component(bodyNoCopy)
        let buildPart = input.build.isEmpty ? "" : " (\(cell(input.build)))"
        let versions = input.versions.isEmpty ? "unknown" : input.versions.prefix(3).map(cell).joined(separator: ", ")
        let table1 = "| | |\n|---|---|\n| App | `\(app) \(cell(input.appVersion))\(buildPart)` |\n| Device | `\(cell(input.system))` |\n"
            + "| Kind | `\(cell(input.kind))` |\n| Seen | \(seenText(input.count, input.firstSeen, input.lastSeen)) |\n"
            + "| Versions | `\(versions)` |\n| Signature | `\(cell(input.signature))` |"
        var blocks = [table1]
        if let raw = input.message {
            let message = Cuts.normalizeBreaks(raw)
            blocks.append(textBlock("Message", message, fenceFor(message)))
        }
        if !input.top.isEmpty {
            let top = input.top.map(Cuts.normalizeBreaks).joined(separator: "\n")
            blocks.append(textBlock("Top of the stack", top, fenceFor(top)))
        }
        if let raw = input.log {
            let full = Cuts.normalizeBreaks(raw)
            let fence = fenceFor(full)
            let sized = blocks + [detailsBlock(fence, "")]
            let fixed = Cuts.units("\n" + sized.joined(separator: "\n\n"))
            let budget = max(0, table.total - fixed)
            blocks.append(detailsBlock(fence, LogCut.cut(full, budget: budget, table: table)))
        }
        let clipboard = "\n" + blocks.joined(separator: "\n\n")
        return Draft(repo: repo, title: title, body: body, url: url, urlNoCopy: urlNoCopy, urlPrefix: urlPrefix, encodedBody: encodedBody,
                     clipboard: clipboard)
    }
}
