import Foundation

/// RFC 3986 percent-encoding of a string's UTF-8 bytes; only `A-Z a-z 0-9 - . _ ~` stay as they are.
public enum UrlEncode {
    private static let hex = Array("0123456789ABCDEF")

    public static func component(_ text: String) -> String {
        var out = ""
        out.reserveCapacity(text.utf8.count)
        for byte in text.utf8 {
            let char = Character(Unicode.Scalar(byte))
            let plain = byte < 0x80 && (char.isASCII && (char.isLetter || char.isNumber) || char == "-" || char == "." || char == "_" || char == "~")
            if plain {
                out.append(char)
            } else {
                out.append("%")
                out.append(hex[Int(byte >> 4)])
                out.append(hex[Int(byte & 0x0F)])
            }
        }
        return out
    }
}
