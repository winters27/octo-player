import Foundation

/// Whether to ask for Siri: only for a build signed with Siri, and only then is Siri's own state read, asking
/// while it is undecided. A copy re-signed without Siri never reads it.
public func shouldAskSiri(grants: Set<String>, undecided: () -> Bool) -> Bool {
    grants.contains("com.apple.developer.siri") && undecided()
}

/// The day a sideloaded copy's signing ends, as About shows it: "December 4" this year, "December 4, 2027" in
/// another. Nil without an end (TestFlight, the App Store).
public func signedUntilText(_ end: Date?, now: Date, calendar: Calendar = .current, locale: Locale = .current) -> String? {
    guard let end else { return nil }
    let format = DateFormatter()
    format.calendar = calendar
    format.timeZone = calendar.timeZone
    format.locale = locale
    let sameYear = calendar.component(.year, from: end) == calendar.component(.year, from: now)
    format.setLocalizedDateFormatFromTemplate(sameYear ? "MMMMd" : "MMMMdy")
    return format.string(from: end)
}

/// Whether signing ends within a day (or already has).
public func signingEndsSoon(_ end: Date, now: Date) -> Bool { end.timeIntervalSince(now) <= 86_400 }

/// When the notice that signing ends tomorrow goes up: a day before the end, or nil when that moment has passed.
public func signingNoticeDate(_ end: Date?, now: Date) -> Date? {
    guard let end else { return nil }
    let at = end.addingTimeInterval(-86_400)
    return at > now ? at : nil
}

/// Whether a background task id is one the app's Info.plist permits: an exact entry, or an entry ending in
/// ".*" whose start the id begins with.
public func permitsTask(_ id: String, patterns: [String]) -> Bool {
    patterns.contains { pattern in
        pattern.hasSuffix(".*") ? id.hasPrefix(String(pattern.dropLast())) && id.count > pattern.count - 1 : id == pattern
    }
}

/// Where tapping one of Octo's notices leads.
public enum NoticeDestination: Sendable, Equatable {
    case family, about
}

/// Where a notice's `open` entry leads: "family" and "about"; anything else (or none) just brings Octo forward.
public func noticeDestination(_ userInfo: [AnyHashable: Any]) -> NoticeDestination? {
    switch userInfo["open"] as? String {
    case "family": .family
    case "about": .about
    default: nil
    }
}
