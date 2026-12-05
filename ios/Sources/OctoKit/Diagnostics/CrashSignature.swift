import Foundation

public enum CrashSignature {
    /// The first 16 hex characters of SHA-256 over `platform\nkind\n<key lines>` (UTF-8).
    public static func hash(platform: String, kind: String, keyLines: [String]) -> String {
        let text = ([platform, kind] + keyLines).joined(separator: "\n")
        return String(Hashes.hex(Hashes.sha256(Data(text.utf8))).prefix(16))
    }

    public static func foldDigits(_ text: String) -> String {
        let chars = Array(text)
        var out = ""
        var inRun = false
        var i = 0
        while i < chars.count {
            let char = chars[i]
            if char.isASCII && char.isNumber {
                if !inRun { out.append("#") }
                inRun = true
            } else if char == "-", i + 1 < chars.count, chars[i + 1].isASCII && chars[i + 1].isNumber {
                out.append("#")
                inRun = true
                i += 1
            } else {
                out.append(char)
                inRun = false
            }
            i += 1
        }
        return out
    }
}
