import Foundation

private let markdownLink = try! NSRegularExpression(pattern: #"\[([^\]]+)\]\([^)\s]*\)"#)
private let autoLink = try! NSRegularExpression(pattern: #"<(https?://[^>\s]+)>"#)

/// Octo's license and trademark notice as About shows them: the face the text reads in, the
/// trademark notice made plain, and the text Copy puts on the clipboard. The phone and desktop
/// apps share the same rules (`LegalText.kt`).
public enum LegalText {
    /// The PolyForm Noncommercial 1.0.0 terms, named when the bundled license cannot be read.
    public static let polyformURL = "https://polyformproject.org/licenses/noncommercial/1.0.0"

    /// Up to this text scale the license reads in monospace; above it, the body face fits more words on a line.
    public static let monospaceUpToScale = 1.3

    /// Whether the license and trademark text read in monospace at this text scale.
    public static func monospaced(textScale: Double) -> Bool { textScale <= monospaceUpToScale }

    /// The text with every line break as "\n".
    public static func lines(_ raw: String) -> String {
        raw.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
    }

    /// The repo's TRADEMARK.md as read in the app: each link reads as its words, each bare address as itself.
    public static func trademark(_ raw: String) -> String {
        var text = lines(raw)
        for pattern in [markdownLink, autoLink] {
            text = pattern.stringByReplacingMatches(in: text, range: NSRange(text.startIndex..., in: text), withTemplate: "$1")
        }
        return text.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    /// What Copy puts on the clipboard: the license, then the trademark notice under its heading.
    public static func copyText(license: String, heading: String, trademark: String) -> String {
        "\(trimmingEnd(license))\n\n\n\(heading)\n\n\(trademark.trimmingCharacters(in: .whitespacesAndNewlines))\n"
    }

    /// A line at least this long in the bundled texts was broken only to fit a 72 to 80 column file.
    public static let wrappedAt = 50

    /// The text as a screen shows it: lines broken only to fit the file run on as one paragraph, so a
    /// narrow phone never shows half lines; short lines, list items, numbered clauses and capital
    /// headings keep their breaks; ruler lines of = or - go; a markdown heading loses its # marks.
    /// Copy keeps the file's own text.
    public static func readable(_ text: String) -> String {
        var kept: [String] = []
        var joinsNext = false
        for raw in lines(text).components(separatedBy: "\n") {
            let trimmed = raw.trimmingCharacters(in: .whitespaces)
            if trimmed.wholeMatch(of: ruler) != nil {
                joinsNext = false
                continue
            }
            let heading = raw.prefixMatch(of: headingMark)
            let line = heading.map { String(raw[$0.range.upperBound...]) } ?? raw
            let continues = joinsNext && !trimmed.isEmpty && heading == nil && line.prefixMatch(of: listItem) == nil
            if continues, let last = kept.last {
                kept[kept.count - 1] = trimmingEnd(last) + " " + trimmed
            } else {
                kept.append(trimmingEnd(line))
            }
            joinsNext = heading == nil && trimmed.count >= wrappedAt && trimmed != trimmed.uppercased()
        }
        return kept.joined(separator: "\n").replacing(inlineCode) { String($0.output.1) }
    }

    private nonisolated(unsafe) static let inlineCode = #/`([^`\n]+)`/#
    private nonisolated(unsafe) static let ruler = #/[=\-_*]{3,}/#
    private nonisolated(unsafe) static let headingMark = #/#{1,6}\s+/#
    private nonisolated(unsafe) static let listItem = #/\s*(?:[-*\u{2022}]\s|\d+[.)]\s|\([a-z0-9]+\)\s)/#

    private static func trimmingEnd(_ text: String) -> String {
        var kept = Substring(text)
        while let last = kept.last, last.isWhitespace { kept.removeLast() }
        return String(kept)
    }
}
