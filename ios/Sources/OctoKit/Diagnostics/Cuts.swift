import Foundation

/// The text cutting every crash report limit uses. Lengths count UTF-16 units, storage counts UTF-8 bytes.
public enum Cuts {
    public static func units(_ text: String) -> Int { text.utf16.count }

    public static func isWhite(_ cp: UInt32) -> Bool {
        (9...13).contains(cp) || cp == 0x20 || cp == 0x85 || cp == 0xA0 || cp == 0x1680 || (0x2000...0x200A).contains(cp)
            || cp == 0x2028 || cp == 0x2029 || cp == 0x202F || cp == 0x205F || cp == 0x3000
    }

    private static func width(_ scalar: Unicode.Scalar) -> Int { scalar.value > 0xFFFF ? 2 : 1 }

    public static func trim(_ text: String) -> String {
        if let first = text.unicodeScalars.first, let last = text.unicodeScalars.last, !isWhite(first.value), !isWhite(last.value) {
            return text
        }
        var scalars = Array(text.unicodeScalars)
        while let first = scalars.first, isWhite(first.value) { scalars.removeFirst() }
        while let last = scalars.last, isWhite(last.value) { scalars.removeLast() }
        var out = String.UnicodeScalarView()
        out.append(contentsOf: scalars)
        return String(out)
    }

    public static func cutUnits(_ text: String, _ limit: Int) -> String {
        var used = 0
        var out = String.UnicodeScalarView()
        for scalar in text.unicodeScalars {
            if used + width(scalar) > limit { break }
            used += width(scalar)
            out.append(scalar)
        }
        return String(out)
    }

    public static func tailUnits(_ text: String, _ limit: Int) -> String {
        var used = 0
        var kept: [Unicode.Scalar] = []
        for scalar in text.unicodeScalars.reversed() {
            if used + width(scalar) > limit { break }
            used += width(scalar)
            kept.append(scalar)
        }
        var out = String.UnicodeScalarView()
        out.append(contentsOf: kept.reversed())
        return String(out)
    }

    /// The text cut at the last U+0020 within `limit`, or inside a word when there is none.
    public static func cutAtWord(_ text: String, _ limit: Int) -> String {
        if units(text) <= limit { return text }
        var lastSpace = -1
        var at = 0
        for scalar in text.unicodeScalars {
            if at > limit { break }
            if scalar == " " { lastSpace = at }
            at += width(scalar)
        }
        if lastSpace > 0 {
            var head = cutUnits(text, lastSpace)
            while head.hasSuffix(" ") { head.removeLast() }
            if !head.isEmpty { return head }
        }
        return cutUnits(text, limit)
    }

    public static func utf8Size(_ text: String) -> Int { text.utf8.count }

    public static func utf8Width(_ cp: UInt32) -> Int {
        cp < 0x80 ? 1 : cp < 0x800 ? 2 : cp < 0x10000 ? 3 : 4
    }

    public static func cutBytes(_ text: String, _ limit: Int) -> String {
        if units(text) <= limit / 3 || utf8Size(text) <= limit { return text }
        var bytes = 0
        var out = String.UnicodeScalarView()
        for scalar in text.unicodeScalars {
            let size = utf8Width(scalar.value)
            if bytes + size > limit { break }
            bytes += size
            out.append(scalar)
        }
        return String(out)
    }

    public static func singleLine(_ text: String) -> String {
        var out = String.UnicodeScalarView()
        for scalar in text.unicodeScalars {
            let cp = scalar.value
            let control = cp <= 0x1F || (0x7F...0x9F).contains(cp) || cp == 0x2028 || cp == 0x2029
            out.append(control ? " " : scalar)
        }
        return trim(String(out))
    }

    public static func normalizeBreaks(_ text: String) -> String {
        var out = String.UnicodeScalarView()
        var previousReturn = false
        for scalar in text.unicodeScalars {
            if scalar == "\r" {
                out.append("\n")
                previousReturn = true
                continue
            }
            if scalar == "\n" && previousReturn {
                previousReturn = false
                continue
            }
            previousReturn = false
            out.append(scalar)
        }
        return String(out)
    }

    public static func cleanToken(_ value: String, allowPlusMinus: Bool, max: Int) -> String {
        var out = ""
        var count = 0
        for scalar in value.unicodeScalars {
            if count >= max { break }
            let cp = scalar.value
            let keep = cp < 0x80 && ((0x41...0x5A).contains(cp) || (0x61...0x7A).contains(cp) || (0x30...0x39).contains(cp) || cp == 0x2E
                || (allowPlusMinus && (cp == 0x2B || cp == 0x2D)))
            out.append(keep ? Character(scalar) : "_")
            count += 1
        }
        return out
    }
}
