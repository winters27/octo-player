import Foundation

/// Turns whatever someone typed into a server's base address, the way the other Octo apps do:
/// "192.168.50.21:5274",
/// "https://music.example.com/" and ".../rest" all work. With no scheme typed, plain http on
/// the home network, where servers seldom have a certificate, and https anywhere else.
public enum ServerAddress {
    public static func parse(_ typed: String) -> URL? {
        var text = typed.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty else { return nil }
        if !text.contains("://") {
            guard let probe = normalize("http://" + text) else { return nil }
            text = (isPrivate(probe) ? "http://" : "https://") + text
        }
        return normalize(text)
    }

    /// The base address: no name or password, no query, and a pasted `/rest` or `/app` dropped.
    static func normalize(_ text: String) -> URL? {
        guard var parts = URLComponents(string: text),
              let scheme = parts.scheme?.lowercased(), scheme == "http" || scheme == "https",
              let host = parts.host, !host.isEmpty
        else { return nil }
        parts.scheme = scheme
        parts.user = nil
        parts.password = nil
        parts.query = nil
        parts.fragment = nil
        var segments = parts.path.split(separator: "/").map(String.init)
        if let last = segments.last, last == "rest" || last == "app" { segments.removeLast() }
        parts.path = segments.isEmpty ? "" : "/" + segments.joined(separator: "/")
        return parts.url
    }

    /// Names that never leave a home network or a private one like Tailscale.
    private static let homeSuffixes = [".local", ".lan", ".home", ".home.arpa", ".internal", ".localdomain", ".ts.net"]

    /// True when the address is on a Tailscale tailnet: CGNAT IPv4 (100.64.0.0/10),
    /// MagicDNS (.ts.net), or Tailscale IPv6 ULA (fd7a:115c:a1e0::/48).
    public static func isTailscale(_ url: URL) -> Bool {
        guard var host = url.host?.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]")), !host.isEmpty else { return false }
        if host.hasSuffix(".") { host.removeLast() }
        guard !host.isEmpty else { return false }
        if host.contains(":") {
            return host.hasPrefix("fd7a:115c:a1e0:")
        }
        if host.hasSuffix(".ts.net") && host.count > 7 { return true }
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        let parts = labels.compactMap { Int($0) }
        guard labels.count == 4, parts.count == 4, parts.allSatisfy({ (0...255).contains($0) }) else { return false }
        return parts[0] == 100 && (64...127).contains(parts[1])
    }

    /// True when the address stays inside a home network or a private one, going only by the address
    /// itself. A name of one word ("nas") is one the home's own router knows.
    public static func isPrivate(_ url: URL) -> Bool {
        if isTailscale(url) { return true }
        guard let host = url.host?.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: "[]")), !host.isEmpty else { return false }
        if host.contains(":") {
            return host == "::1" || host.hasPrefix("fc") || host.hasPrefix("fd") || host.hasPrefix("fe80")
        }
        if !host.contains(".") || homeSuffixes.contains(where: host.hasSuffix) { return true }
        let labels = host.split(separator: ".", omittingEmptySubsequences: false)
        let parts = labels.compactMap { Int($0) }
        guard labels.count == 4, parts.count == 4 else { return false }
        let (a, b) = (parts[0], parts[1])
        return a == 10 || a == 127 || (a == 172 && (16...31).contains(b))
            || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && (64...127).contains(b))
    }

    /// How the sign-in page reaches a server: encrypted or plain.
    public enum Scheme: String, Sendable, CaseIterable {
        case https, http

        public var prefix: String { rawValue + "://" }
    }

    /// A typed or pasted address split into the scheme it starts with (nil when it names none)
    /// and the rest: "HTTP://music.lan" gives http and "music.lan".
    public static func split(_ typed: String) -> (Scheme?, String) {
        let text = typed.drop { $0 == " " }
        for scheme in Scheme.allCases where text.lowercased().hasPrefix(scheme.prefix) {
            return (scheme, String(text.dropFirst(scheme.prefix.count)))
        }
        return (nil, typed)
    }

    /// The scheme for an address nobody picked one for: http on the home network, https elsewhere. One
    /// word with no port may be the start of a longer name, so it waits for more as https.
    public static func automaticScheme(_ rest: String) -> Scheme {
        guard let url = normalize("http://" + rest.trimmingCharacters(in: .whitespaces)), let host = url.host else { return .https }
        if !host.contains("."), !host.contains(":"), host.lowercased() != "localhost", url.port == nil { return .https }
        return isPrivate(url) ? .http : .https
    }

    /// The server's address from a chosen scheme and the rest, or nil when the rest is not one.
    public static func url(_ scheme: Scheme, _ rest: String) -> URL? {
        let text = rest.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !text.isEmpty, !text.contains("://") else { return nil }
        return normalize(scheme.prefix + text)
    }

    /// What the home network address field holds.
    public enum HomeReading: Equatable, Sendable {
        /// Blank, or the main address again: no home address.
        case none
        case address(URL)
        /// Text that is not an address.
        case unreadable
    }

    /// The home network address as typed. A missing scheme is read as http, since the home
    /// network is where servers seldom have a certificate.
    public static func home(_ typed: String, main: URL?) -> HomeReading {
        if typed.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return .none }
        guard let home = normalized(typed) else { return .unreadable }
        if let main, home == normalized(main.absoluteString) { return .none }
        return .address(home)
    }

    /// An address as people read it: no slash at the end.
    public static func shown(_ url: URL) -> String {
        var text = url.absoluteString
        while text.hasSuffix("/") { text.removeLast() }
        return text
    }
}
