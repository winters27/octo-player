import Foundation

/// A MetricKit crash diagnostic as the app stores it: its JSON with every `arguments` key taken out at any depth, and every
/// `composedMessage` cut to `messageUnits` (the exception's free text, which the report scrubs later) or, with
/// `keepMessage` false, taken out; pretty-printed with sorted keys and cut to whole lines within `capBytes`; the word
/// `unreadable` when the bytes are not a JSON object or array. Parsed only by JSONSerialization, never decoded into a type.
public enum CrashText {
    public static let unreadable = "unreadable"
    public static let removedKeys: Set<String> = ["arguments"]
    public static let messageKey = "composedMessage"
    public static let messageUnits = 4_000
    public static let capBytes = 512 * 1024

    public static func cleaned(_ data: Data, capBytes: Int = CrashText.capBytes, keepMessage: Bool = true) -> String {
        guard let parsed = try? JSONSerialization.jsonObject(with: data), parsed is [String: Any] || parsed is [Any] else {
            return unreadable
        }
        let kept = stripped(parsed, keepMessage: keepMessage)
        guard JSONSerialization.isValidJSONObject(kept),
              let out = try? JSONSerialization.data(withJSONObject: kept, options: [.prettyPrinted, .sortedKeys]) else {
            return unreadable
        }
        return cut(String(decoding: out, as: UTF8.self), capBytes)
    }

    static func stripped(_ value: Any, keepMessage: Bool = true) -> Any {
        if let object = value as? [String: Any] {
            var kept: [String: Any] = [:]
            for (key, inner) in object where !removedKeys.contains(key) {
                if key == messageKey {
                    guard keepMessage, let text = inner as? String else { continue }
                    kept[key] = Cuts.cutUnits(text, messageUnits)
                } else {
                    kept[key] = stripped(inner, keepMessage: keepMessage)
                }
            }
            return kept
        }
        if let array = value as? [Any] { return array.map { stripped($0, keepMessage: keepMessage) } }
        return value
    }

    /// Whole lines within `capBytes`; a first line longer than that is cut inside it.
    static func cut(_ text: String, _ capBytes: Int) -> String {
        if text.utf8.count <= capBytes { return text }
        var kept: [String] = []
        var bytes = 0
        for line in BugDetails.splitOnLF(text) {
            let size = line.utf8.count + 1
            if bytes + size > capBytes { break }
            kept.append(line)
            bytes += size
        }
        if kept.isEmpty { return BugDetails.cutToBytes(text, capBytes) }
        return kept.joined(separator: "\n")
    }
}
