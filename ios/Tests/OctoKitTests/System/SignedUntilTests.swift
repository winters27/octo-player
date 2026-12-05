import Foundation
import Testing
@testable import OctoSystem

/// A sideloaded copy's signing end: read from its profile, shown in About, a notice the day before; Siri asked only
/// by a build signed with it; copy tasks registered only under an id the app permits; and tapped notices opening
/// the page they name once the library is on screen.
@Suite struct SignedUntilTests {
    private func date(_ text: String) throws -> Date {
        try #require(ISO8601DateFormatter().date(from: text))
    }

    private var utc: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        return calendar
    }

    @Test func siriStatusIsNeverReadWithoutTheGrant() {
        var read = false
        #expect(!shouldAskSiri(grants: ["com.apple.security.application-groups"], undecided: { read = true; return true }))
        #expect(!read, "a copy re-signed without Siri never reads Siri's state")
        #expect(shouldAskSiri(grants: ["com.apple.developer.siri"], undecided: { read = true; return true }))
        #expect(read)
        #expect(!shouldAskSiri(grants: ["com.apple.developer.siri"], undecided: { false }))
    }

    @Test func profileExpiryReadsTheEndAndNothingWithoutAProfile() throws {
        let profile = Data("""
            junk<?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict>\
            <key>ExpirationDate</key><date>2026-12-04T10:00:00Z</date><key>Entitlements</key><dict/>\
            </dict></plist>junk
            """.utf8)
        #expect(ProvisioningProfile.expiry(profile) == (try date("2026-12-04T10:00:00Z")))
        #expect(ProvisioningProfile.grants(profile).isEmpty)
        #expect(ProvisioningProfile.expiry(nil) == nil)
        #expect(ProvisioningProfile.expiry(Data("no plist".utf8)) == nil)
    }

    @Test func signedUntilWordsAndNoticeDay() throws {
        let end = try date("2026-12-04T10:00:00Z")
        let posix = Locale(identifier: "en_US_POSIX")
        #expect(signedUntilText(end, now: try date("2026-11-28T09:00:00Z"), calendar: utc, locale: posix) == "December 4")
        #expect(signedUntilText(end, now: try date("2025-11-28T09:00:00Z"), calendar: utc, locale: posix) == "December 4, 2026")
        #expect(signedUntilText(nil, now: end, calendar: utc, locale: posix) == nil, "TestFlight and the App Store show no line")
        #expect(signingNoticeDate(end, now: try date("2026-11-28T09:00:00Z")) == (try date("2026-12-03T10:00:00Z")))
        #expect(signingNoticeDate(end, now: try date("2026-12-03T11:00:00Z")) == nil, "past the notice's moment")
        #expect(signingNoticeDate(nil, now: end) == nil)
        #expect(signingEndsSoon(end, now: end.addingTimeInterval(-23 * 3600)))
        #expect(!signingEndsSoon(end, now: end.addingTimeInterval(-25 * 3600)))
        #expect(signingEndsSoon(end, now: end.addingTimeInterval(60)), "already ended")
    }

    @Test func taskIdsOnlyWhenPermitted() {
        let patterns = ["app.winters.octo.family-notices", "app.winters.octo.copy.*"]
        #expect(permitsTask("app.winters.octo.copy.7", patterns: patterns))
        #expect(!permitsTask("XTL-C84UQRPAQ2.app.winters.octo.copy.7", patterns: patterns))
        #expect(!permitsTask("app.winters.octo.copy.", patterns: patterns), "a pattern's start alone is no id")
        #expect(permitsTask("app.winters.octo.family-notices", patterns: patterns))
        #expect(!permitsTask("app.winters.octo.family-notices.2", patterns: patterns))
        #expect(!permitsTask("app.winters.octo.copy.7", patterns: []), "a copy with no list permits nothing")
    }

    @Test func aNoticeOpensOnlyThePageItNames() {
        #expect(noticeDestination(["open": "family"]) == .family)
        #expect(noticeDestination(["open": "about"]) == .about)
        #expect(noticeDestination([:]) == nil, "the copy notice names nothing and opens nothing")
        #expect(noticeDestination(["open": "elsewhere"]) == nil)
        #expect(noticeDestination(["open": 3]) == nil)
    }

    /// No artwork draws a plus; only an album card has the add button, never an artist's picture.
    /// VoiceOver still hears that it is not in the library.
    @Test func anArtistsPictureHasNoPlus() throws {
        let sources = try LaunchSourceTests.sources()
        let parts = try LaunchSourceTests.code(at: "Octo/Discovery/DiscoveryParts.swift", in: sources)
        #expect(LaunchSourceTests.count(#"OutsideCover\([^)]*outside: outside\)"#, in: parts) == 2)
        #expect(LaunchSourceTests.count(#"AlbumAddButton\("#, in: parts) == 1)
        let components = try LaunchSourceTests.code(at: "Octo/Screens/Components.swift", in: sources)
        #expect(components.contains("BadgedCover(id: coverArt, size: size, radius: size / 2, external: external)"))
        #expect(!components.contains("NotInLibraryMark"))
        // Search marks where its finds begin with a divider, not a plus.
        let search = try LaunchSourceTests.code(at: "Octo/Screens/SearchView.swift", in: sources)
        #expect(!search.contains(#"systemName: "plus""#))
        #expect(search.contains("if look == .found {"))
    }

    /// The app's wiring, which no unit test reaches.
    @Test func theAppAsksSiriSchedulesTheNoticeAndRoutesTapsThroughLaunch() throws {
        let sources = try LaunchSourceTests.sources()
        let entries = try LaunchSourceTests.code(at: "Octo/System/SystemEntries.swift", in: sources)
        let tapped = try #require(LaunchSourceTests.block("didReceive response: UNNotificationResponse", in: entries))
        #expect(tapped.contains("let to = noticeDestination(response.notification.request.content.userInfo)"))
        #expect(tapped.contains("Launch.shared.noticeTapped(to)"))
        #expect(!tapped.contains("family.open(.family)"), "a tap waits for the library through Launch")
        let launching = try #require(LaunchSourceTests.block("didFinishLaunchingWithOptions", in: entries))
        #expect(launching.contains("SigningNotice.schedule()"))
        let opens = try #require(LaunchSourceTests.block("func openNotice(_ to: NoticeDestination)", in: entries))
        #expect(opens.contains("case .about: router.openInSettings(.about)"))

        let launch = try LaunchSourceTests.code(at: "Octo/App/Launch.swift", in: sources)
        let shown = try #require(LaunchSourceTests.block("func libraryShown()", in: launch))
        #expect(shown.contains("for to in tapped { built.entries.openNotice(to) }"))
        let held = try #require(LaunchSourceTests.block("func noticeTapped(_ to: NoticeDestination)", in: launch))
        #expect(held.contains("if let built, libraryOnScreen {"))
        #expect(held.contains("noticesTapped.append(to)"))

        let notice = try LaunchSourceTests.code(at: "Octo/System/SigningNotice.swift", in: sources)
        #expect(notice.contains(#"content.userInfo = ["open": "about"]"#))
        #expect(notice.contains("removePendingNotificationRequests(withIdentifiers: [id])"))
        #expect(notice.contains("removeDeliveredNotifications(withIdentifiers: [id])"))
        #expect(!notice.contains("requestAuthorization"), "the notice never asks for permission")

        let siri = try LaunchSourceTests.code(at: "Octo/System/SiriMedia.swift", in: sources)
        let ask = try #require(LaunchSourceTests.block("static func askWhenReady", in: siri))
        #expect(ask.contains("shouldAskSiri(grants: ProvisioningProfile.grants(), undecided: { INPreferences.siriAuthorizationStatus() == .notDetermined })"))
        #expect(LaunchSourceTests.count(#"siriAuthorizationStatus\(\)"#, in: siri) == 1)

        let copies = try LaunchSourceTests.code(at: "Octo/Data/CopyNotices.swift", in: sources)
        let keep = try #require(LaunchSourceTests.block("static func keepGoing", in: copies))
        let guarded = try #require(keep.range(of: "guard permitsTask(id, patterns: permitted) else { return }"))
        let register = try #require(keep.range(of: "BGTaskScheduler.shared.register("))
        #expect(guarded.upperBound < register.lowerBound)

        let routes = try LaunchSourceTests.code(at: "Octo/Settings/Server/Accounts.swift", in: sources)
        #expect(routes.contains("SettingsDestination(route: SettingsRoute(.about))"))
    }
}
