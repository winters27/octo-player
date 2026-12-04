import Foundation

public enum CrashSignature {
    /// The first 16 hex characters of SHA-256 over `platform\nkind\n<key lines>` (UTF-8).
    public static func hash(platform: String, kind: String, keyLines: [String]) -> String {
        let text = ([platform, kind] + keyLines).joined(separator: "\n")
        return String(Hashes.hex(Hashes.sha256(Data(text.utf8))).prefix(16))
    }

    public static func foldDigits(_ text: String) -> String {
        var out = ""
        var inRun = false
        for char in text {
            if char.isASCII && char.isNumber {
                if !inRun { out.append("#") }
                inRun = true
            } else if char == "-" {
                out.append(char)
                inRun = false
            } else {
                out.append(char)
                inRun = false
            }
        }
        return out
    }
}
