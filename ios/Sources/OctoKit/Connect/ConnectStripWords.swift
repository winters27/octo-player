// The words the Connect strip, the Earlier rows and the Devices pill show, built from facts only:
// which device, which song and where in it, how long ago, and what a refused tap means. Every
// word comes from the catalog; a place and an age are joined in code, so no key holds both.
import Foundation

/// Two lines of the strip: what it is about, and the song under it.
public struct StripLines: Sendable, Equatable {
    public var title: String
    public var detail: String?

    public init(title: String, detail: String?) {
        self.title = title
        self.detail = detail
    }
}

/// The Devices pill's words and whether it is lit.
public struct PillLook: Sendable, Equatable {
    public var text: String
    public var lit: Bool

    public init(text: String, lit: Bool) {
        self.text = text
        self.lit = lit
    }
}

public enum ConnectStripWords {
    /// "1:05" for a place in a song, hours first when it has them.
    public static func place(_ ms: Int64) -> String {
        let seconds = max(0, ms / 1_000)
        let hours = seconds / 3_600
        let minutes = (seconds % 3_600) / 60
        let rest = seconds % 60
        let tail = String(format: "%02d", rest)
        return hours > 0 ? "\(hours):\(String(format: "%02d", minutes)):\(tail)" : "\(minutes):\(tail)"
    }

    /// How long ago, in the catalog's words: just now, minutes, hours, yesterday, days.
    public static func age(_ ms: Int64, _ words: OctoCatalog) -> String {
        let minutes = max(0, ms) / 60_000
        if minutes < 1 { return words.get("time.just_now") }
        if minutes < 60 { return words.get("time.min_ago", ["count": "\(minutes)"]) }
        let hours = minutes / 60
        if hours < 24 { return words.get("time.hr_ago", ["count": "\(hours)"]) }
        let days = hours / 24
        if days < 2 { return words.get("time.yesterday") }
        return words.get("time.days_ago", ["count": "\(days)"])
    }

    private static func named(_ name: String?, _ words: OctoCatalog) -> String {
        let clean = (name ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        return clean.isEmpty ? words.get("connect.devices") : clean
    }

    private static func songLine(_ title: String?, _ artist: String?) -> String? {
        let parts = [title, artist].compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }.filter { !$0.isEmpty }
        return parts.isEmpty ? nil : parts.joined(separator: " · ")
    }

    private static func songAt(_ title: String?, _ placeMs: Int64?, _ words: OctoCatalog) -> String? {
        let song = (title ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        guard !song.isEmpty else { return nil }
        guard let placeMs, placeMs > 0 else { return song }
        return words.get("connect.song_at", ["song": song, "place": place(placeMs)])
    }

    /// The words of a move on its way: to `name`, or here when nil; once it has taken 3 s
    /// (`starting`), that it is still starting there.
    public static func moving(_ name: String?, starting: Bool, _ words: OctoCatalog) -> String {
        if let name { return words.get(starting ? "connect.starting_on" : "connect.moving_to", ["device": named(name, words)]) }
        return words.get(starting ? "connect.starting_here" : "connect.moving_here")
    }

    /// The strip's two lines for `offer`. `savedAgeMs` is how old a saved queue is on the server's
    /// clock; `starting` says a move has shown for 3 s.
    public static func lines(_ offer: ConnectOffer, _ words: OctoCatalog, savedAgeMs: Int64? = nil, starting: Bool = false) -> StripLines? {
        switch offer {
        case .none: return nil
        case .moving(let name):
            return StripLines(title: moving(name, starting: starting, words), detail: nil)
        case .lost(let lost):
            return StripLines(title: words.get("connect.device_offline", ["device": named(lost.name, words)]),
                              detail: songAt(lost.title, lost.positionMs, words))
        case .playing(let place):
            return StripLines(title: words.get("connect.playing_on", ["device": named(place.name, words)]),
                              detail: songLine(place.current?.title, place.current?.artist))
        case .resume(let place, let live, let ageMs):
            var title = words.get(live ? "connect.paused_on" : "connect.last_played_on", ["device": named(place.name, words)])
            if let ageMs { title += " · " + age(ageMs, words) }
            return StripLines(title: title, detail: songAt(place.current?.title, place.positionMs, words))
        case .saved(let saved):
            let device = (saved.changedBy ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            var title = device.isEmpty ? words.get("connect.last_played_elsewhere") : words.get("connect.last_played_on", ["device": device])
            if let savedAgeMs { title += " · " + age(savedAgeMs, words) }
            return StripLines(title: title, detail: songLine(saved.title, saved.artist))
        }
    }

    /// The words a refused or failed tap shows on the strip: the music was to come `here` (this
    /// device's name), from the device the notice names.
    public static func notice(_ notice: OfferNotice, _ words: OctoCatalog, here: String) -> String {
        if let key = offerNoticeKey(notice.code) { return words.get(key, ["device": named(notice.device, words)]) }
        if let message = notice.message?.trimmingCharacters(in: .whitespacesAndNewlines), !message.isEmpty { return message }
        return ConnectWords.moveFailed(words, notice.code, to: named(here, words), from: named(notice.device, words))
    }

    /// An Earlier row: the device over "{song} · {place} in · {age}".
    public static func earlier(_ place: ConnectPlace, serverNowMs: Int64, _ words: OctoCatalog) -> StripLines {
        let song = songAt(place.current?.title, place.positionMs, words)
        let when = age(serverNowMs - place.playedAtServerMs, words)
        return StripLines(title: named(place.name, words), detail: [song, when].compactMap { $0 }.joined(separator: " · "))
    }

    /// The Devices pill: the controlled device; a move on its way; this device playing separately;
    /// lit "Playing on" while another live device plays; "Paused on" while another device holds the
    /// music paused; else this device. `starting` says the move has taken 3 s.
    public static func pill(_ view: ConnectView, controlled: String?, movingTo: String?, starting: Bool = false,
                            localPlaying: Bool = false, playSeparately: Bool = false, _ words: OctoCatalog) -> PillLook {
        if let controlled { return PillLook(text: named(controlled, words), lit: true) }
        if let movingTo { return PillLook(text: moving(movingTo, starting: starting, words), lit: false) }
        let activeOther = view.active.flatMap { $0.deviceId != view.selfDeviceId && $0.online ? $0 : nil }
        let playingOther = (activeOther?.playing == true ? activeOther : nil) ?? view.others.first(where: { $0.online && $0.playing })
        if localPlaying {
            if playSeparately {
                return PillLook(text: words.get("connect.playing_separately"), lit: playingOther != nil)
            }
            return PillLook(text: words.get("connect.this_device"), lit: false)
        }
        if let playingOther {
            return PillLook(text: words.get("connect.playing_on", ["device": named(playingOther.name, words)]), lit: true)
        }
        if let activeOther, activeOther.current != nil {
            return PillLook(text: words.get("connect.paused_on", ["device": named(activeOther.name, words)]), lit: false)
        }
        return PillLook(text: words.get("connect.this_device"), lit: false)
    }
}
