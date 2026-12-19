import Foundation
import OctoWords

/// The one line under each category on the front page, saying how it is set now. Parts are
/// joined with a middle dot, and the most telling come first.
public enum SettingsSummaries {
    static let dot = " · "
    static let minuteMs: Int64 = 60_000
    static let hourMs = 60 * minuteMs
    static let dayMs = 24 * hourMs

    /// At most this many parts, so the line stays one line.
    static let mostParts = 3

    static func line(_ parts: String?...) -> String {
        parts.compactMap { $0 }.prefix(mostParts).joined(separator: dot)
    }

    /// "1 song", or "2,357 songs" with the thousands grouped.
    public static func count(_ n: Int, one: String, many: String) -> String {
        n == 1 ? "1 \(one)" : "\(grouped(n)) \(many)"
    }

    /// A number with its thousands grouped by the phone's own separator: "2,357", or "2.357" on a
    /// German phone.
    public static func grouped(_ n: Int, locale: Locale = .current) -> String {
        let separator = locale.groupingSeparator ?? ","
        let digits = String(n.magnitude)
        var out = ""
        for (i, ch) in digits.enumerated() {
            if i > 0, (digits.count - i) % 3 == 0 { out += separator }
            out.append(ch)
        }
        return (n < 0 ? "-" : "") + out
    }

    /// What plays between songs, as the front page says it: "Automix", "Crossfade 8 s" or "Gapless".
    public static func betweenSongs(_ prefs: PlayerPrefs) -> String {
        switch prefs.betweenSongs {
        case .gapless: OctoStrings.t("between_songs.gapless")
        case .crossfade: OctoStrings.t("playback.crossfade_seconds", ["seconds": String(prefs.crossfadeSeconds)])
        case .automix: OctoStrings.t("between_songs.automix")
        }
    }

    public static func playback(_ prefs: PlayerPrefs) -> String {
        line(
            betweenSongs(prefs),
            prefs.paceIsDefault ? nil : Pace.speedLabel(prefs.speed),
            prefs.autoplay ? OctoStrings.t("settings.autoplay") : nil,
            prefs.skipSilence ? OctoStrings.t("settings.skip_silence") : nil
        )
    }

    /// Radio's two parts, with how song radio is tuned.
    public static func radio(_ prefs: PlayerPrefs, mode: OutsideMusic) -> String {
        line(
            radioDiscoverySummary(prefs.radioDiscoveryPercent, libraryOnly: prefs.libraryOnly(mode)),
            OctoStrings.t("radio.live_radio")
        )
    }

    public static func appearance(_ ambient: AmbientPrefs, liveBackground: Bool) -> String {
        let glow = switch ambient.strength {
        case .off: OctoStrings.t("settings.ambient_no_glow")
        case .subtle: OctoStrings.t("settings.ambient_subtle_glow")
        case .rich: OctoStrings.t("settings.ambient_rich_glow")
        }
        return line(glow, liveBackground ? OctoStrings.t("settings.background_live") : nil)
    }

    public static func library(_ access: PhoneAccess, songs: Int, folders: [MusicFolder]) -> String {
        if access != .granted { return OctoStrings.t("library.no_phone_access") }
        let left = folders.filter { !$0.included }.count
        let songsText = OctoStrings.pGrouped("count.songs", count: songs)
        let foldersText = left > 0 ? OctoStrings.t("library.folders_left_out", ["folders": OctoStrings.pGrouped("count.folders", count: left)]) : nil
        return line(songsText, foldersText)
    }

    /// The phone's part of the account card.
    public static func phoneLine(_ access: PhoneAccess, songs: Int) -> String {
        access == .granted
            ? OctoStrings.t("library.on_this_phone", ["songs": OctoStrings.pGrouped("count.songs", count: songs)])
            : OctoStrings.t("library.allow_phone_music")
    }

    /// How long ago something happened, in words: "Just now", "5 min ago". Times are in ms.
    public static func timeAgo(_ at: Int64, now: Int64) -> String {
        let gone = max(now - at, 0)
        if gone < minuteMs { return OctoStrings.t("time.just_now") }
        if gone < hourMs { return OctoStrings.t("time.min_ago", ["count": String(gone / minuteMs)]) }
        if gone < dayMs { return OctoStrings.t("time.hr_ago", ["count": String(gone / hourMs)]) }
        if gone < 2 * dayMs { return OctoStrings.t("time.yesterday") }
        return OctoStrings.t("time.days_ago", ["count": String(gone / dayMs)])
    }

    /// When the library was last copied from the server, in words.
    public static func syncedAgo(_ at: Int64, now: Int64) -> String {
        let ago = timeAgo(at, now: now)
        let lowered = ago.prefix(1).lowercased() + ago.dropFirst()
        return OctoStrings.t("server.synced_ago", ["ago": lowered])
    }

    /// How the server is doing, for the account card and its category: syncing (how far, while a
    /// copy `run` can tell), or where it is reached from and how fresh the copy is. Place is nil
    /// when the server has one address.
    public static func serverStatus(syncing: Bool, place: ServerPlace?, syncedAt: Int64?, now: Int64, run: CopyRunState? = nil) -> String {
        if let run { return CopyWords.status(run) }
        if syncing { return OctoStrings.t("server.syncing") }
        let where_: String? = switch place {
        case .home: OctoStrings.t("server.connected_home")
        case .away: OctoStrings.t("server.connected_away")
        case nil: nil
        }
        return line(where_, syncedAt.map { syncedAgo($0, now: now) } ?? OctoStrings.t("server.not_synced"))
    }

    public static func streaming(_ stream: StreamPrefs, _ offline: OfflinePrefs) -> String {
        let wifiLabel = stream.wifi.kbps.map { "\($0) \(OctoStrings.t("unit.kbps"))" } ?? OctoStrings.t("quality.original")
        let mobileLabel = stream.mobile.kbps.map { "\($0) \(OctoStrings.t("unit.kbps"))" } ?? OctoStrings.t("quality.original")
        let cachePart = if offline.cacheSize == .off {
            OctoStrings.t("streaming.no_cache")
        } else {
            OctoStrings.t("streaming.cache_amount", ["size": "\(offline.cacheSize.bytes >> 30) \(OctoStrings.t("unit.gb"))"])
        }
        return line(
            "Wi-Fi \(wifiLabel)",
            "\(OctoStrings.t("streaming.mobile")) \(mobileLabel)",
            cachePart
        )
    }

    public static func lyrics(online: Bool, keepScreenOn: Bool) -> String {
        line(
            OctoStrings.t(online ? "lyrics.found_online" : "lyrics.from_music_only"),
            keepScreenOn ? OctoStrings.t("lyrics.screen_stays_on") : nil
        )
    }

    public static func scrobbling(_ prefs: ListenBrainzPrefs) -> String {
        if !prefs.enabled { return OctoStrings.t("common.off") }
        if !prefs.connected { return OctoStrings.t("scrobbling.not_connected") }
        if prefs.needsAttention { return OctoStrings.t("scrobbling.needs_token") }
        guard let user = prefs.user, !user.isEmpty else { return prefs.serverName }
        return OctoStrings.t("scrobbling.as_user", ["server": prefs.serverName, "user": user])
    }

    public static var backup: String { OctoStrings.t("backup.summary") }

    public static var audioQuality: String { OctoStrings.t("settings.audio_quality_summary") }

    public static func about(version: String, updateReady: String? = nil) -> String {
        if let updateReady {
            return OctoStrings.t("about.update_ready", ["version": updateReady])
        }
        return OctoStrings.t("about.version_value", ["version": version])
    }
}

/// Words the settings pages print for sizes and counts.
public enum SettingsWords {
    /// A size in the units people read: "850 KB", "12.4 MB", "3.1 GB".
    public static func sizeLabel(_ bytes: Int64) -> String {
        if bytes >= 1 << 30 {
            return String(format: "%.1f %@", locale: Locale(identifier: "en_US_POSIX"), Double(bytes) / Double(1 << 30), OctoStrings.t("unit.gb"))
        }
        if bytes >= 1 << 20 {
            return String(format: "%.1f %@", locale: Locale(identifier: "en_US_POSIX"), Double(bytes) / Double(1 << 20), OctoStrings.t("unit.mb"))
        }
        return "\((bytes + 1023) / 1024) \(OctoStrings.t("unit.kb"))"
    }

    /// How many songs ahead: "Off", "1 song", "3 songs".
    public static func ahead(_ count: Int) -> String {
        count == 0 ? OctoStrings.t("common.off") : OctoStrings.p("count.songs", count: count)
    }

    /// The counts the fetch ahead lists offer, with a stored one not among them put in its place.
    public static func aheadCounts(including current: Int) -> [Int] {
        let counts = [0, 1, 2, 3, 5, 10]
        return counts.contains(current) ? counts : (counts + [current]).sorted()
    }

    /// The speed as the Playback page's row shows it: "1x", or "1.25x, voices keep their pitch".
    public static func paceLabel(_ prefs: PlayerPrefs) -> String {
        var text = Pace.speedLabel(prefs.speed)
        if prefs.speed != 1 { text += OctoStrings.t(prefs.keepPitch ? "playback.pitch_kept" : "playback.pitch_follows") }
        if prefs.pitchSemitones != 0 { text += OctoStrings.t("playback.pitch_shifted", ["st": String(prefs.pitchSemitones)]) }
        return text
    }

    /// A download size's line in its list: about how big a 4 minute song is.
    public static func downloadDetail(_ quality: StreamQuality) -> String? {
        quality.kbps.map { "About \(Int((Double($0) * 0.03).rounded())) MB for a 4 minute song" }
    }

    /// A stream size's line in its list: about how much data an hour uses.
    public static func streamDetail(_ quality: StreamQuality, sentAs format: DownloadFormat) -> String? {
        quality.kbps.map { "\(format.label), about \(Int((Double($0) * 0.45).rounded())) MB an hour" }
    }
}

