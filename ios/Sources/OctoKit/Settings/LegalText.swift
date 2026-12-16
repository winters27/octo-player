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

    private static func trimmingEnd(_ text: String) -> String {
        var kept = Substring(text)
        while let last = kept.last, last.isWhitespace { kept.removeLast() }
        return String(kept)
    }
}
