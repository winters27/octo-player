import Foundation
import OctoWords

/// A choice kept by its name. Reading a name nothing answers to gives the choice's default.
public protocol StoredChoice: CaseIterable, Sendable, Equatable {
    var storedName: String { get }
}

extension StoredChoice {
    /// The choice saved under `name`, or `fallback` when nothing (or something unknown) is saved.
    public static func stored(_ name: String?, or fallback: Self) -> Self {
        allCases.first { $0.storedName == name } ?? fallback
    }
}

extension StoredChoice where Self: RawRepresentable, RawValue == String {
    public var storedName: String { rawValue }
}

extension KeyedDecodingContainer {
    /// A choice in a saved file, its default when the field is missing or names nothing known.
    func choice<T: StoredChoice>(_ key: Key, or fallback: T) -> T {
        T.stored((try? decodeIfPresent(String.self, forKey: key)) ?? nil, or: fallback)
    }

    func value<T: Decodable>(_ key: Key, or fallback: T) -> T {
        ((try? decodeIfPresent(T.self, forKey: key)) ?? nil) ?? fallback
    }
}

// MARK: Radio

/// The share of a radio kept for songs the library does not have, from the server's suggestions.
/// Balanced is the share Octo's Your Mix keeps.
public enum RadioDiscovery: String, StoredChoice, Codable {
    case libraryOnly = "LibraryOnly"
    case aLittle = "ALittle"
    case balanced = "Balanced"
    case lots = "Lots"
    case mostlyNew = "MostlyNew"

    public var share: Double {
        switch self {
        case .libraryOnly: 0
        case .aLittle: 0.15
        case .balanced: 0.35
        case .lots: 0.6
        case .mostlyNew: 0.85
        }
    }

    public var label: String {
        switch self {
        case .libraryOnly: "Only my library"
        case .aLittle: "A little"
        case .balanced: "Balanced"
        case .lots: "Lots"
        case .mostlyNew: "Mostly new"
        }
    }

    public var detail: String {
        switch self {
        case .libraryOnly: "Never a song from outside your library"
        case .aLittle: "About 1 song in 7 from outside your library"
        case .balanced: "About 1 song in 3 from outside your library"
        case .lots: "About 3 songs in 5 from outside your library"
        case .mostlyNew: "About 5 songs in 6 from outside your library"
        }
    }
}

/// How far down the best matches a pick may land, as a share of their total weight, and how many
/// of the library's matches stay in the running.
public enum RadioAdventure: String, StoredChoice, Codable {
    case focused = "Focused"
    case balanced = "Balanced"
    case wander = "Wander"

    public var reach: Double {
        switch self {
        case .focused: 0.2
        case .balanced: 0.5
        case .wander: 1.0
        }
    }

    public var keep: Double {
        switch self {
        case .focused: 0.5
        case .balanced: 1.0
        case .wander: 2.0
        }
    }

    public var label: String {
        switch self {
        case .focused: "Focused"
        case .balanced: "Balanced"
        case .wander: "Wander"
        }
    }

    public var detail: String {
        switch self {
        case .focused: "Only the closest matches"
        case .balanced: "Close matches, with some surprises"
        case .wander: "Deep cuts and further afield"
        }
    }
}

/// How far apart an album and an artist play, against the usual spacing, which grows with the
/// library. Another version of the same song always waits the usual spacing.
public enum RadioVariety: String, StoredChoice, Codable {
    case tight = "Tight"
    case normal = "Normal"
    case wide = "Wide"

    public var scale: Double {
        switch self {
        case .tight: 0.5
        case .normal: 1.0
        case .wide: 1.6
        }
    }

    public var label: String {
        switch self {
        case .tight: "Tight"
        case .normal: "Normal"
        case .wide: "Wide"
        }
    }

    public var detail: String {
        switch self {
        case .tight: "Artists and albums come back sooner"
        case .normal: "Spaced to suit your library's size"
        case .wide: "Artists and albums come back much later"
        }
    }
}

/// What swiping a song row right does: puts it right after the song that is on, at the end of
/// the queue, or nothing. Kept by name, as the other apps keep it.
public enum SwipeAction: String, StoredChoice, Codable {
    case playNext = "PlayNext"
    case addToQueue = "AddToQueue"
    case off = "Off"

    public var label: String {
        switch self {
        case .playNext: "Play next"
        case .addToQueue: "Add to queue"
        case .off: "Off"
        }
    }

    public var detail: String {
        switch self {
        case .playNext: "After the current song"
        case .addToQueue: "At the end of the queue"
        case .off: "Swiping does nothing"
        }
    }
}

/// Default radio discovery share for new installs and migrated default settings: 50% new songs.
public let defaultRadioDiscoveryPercent = 50

/// Slider snap increment in percentage points.
public let radioDiscoveryStep = 5

/// Quick-mode pills shown alongside the continuous 0..100 discovery slider.
public enum RadioDiscoveryMode: Int, CaseIterable, Sendable, Equatable {
    case library = 0
    case balanced = 50
    case discovery = 75
    case allNew = 100

    public var percent: Int { rawValue }

    public var label: String {
        switch self {
        case .library: "Library"
        case .balanced: "Balanced"
        case .discovery: "Discovery"
        case .allNew: "All New"
        }
    }

    public static func matching(_ percent: Int) -> RadioDiscoveryMode? {
        RadioDiscoveryMode(rawValue: clampDiscoveryPercent(percent))
    }
}

/// Clamps any raw discovery percentage into 0...100.
public func clampDiscoveryPercent(_ percent: Int) -> Int {
    min(max(percent, 0), 100)
}

/// Snaps slider input to the nearest 5% step within 0...100.
public func snapDiscoveryPercent(_ percent: Int) -> Int {
    let clamped = clampDiscoveryPercent(percent)
    let snapped = Int((Double(clamped) / Double(radioDiscoveryStep)).rounded()) * radioDiscoveryStep
    return clampDiscoveryPercent(snapped)
}

/// Target percentage for the "Discovery radio" quick-start action.
public func discoveryQuickStartPercent(globalDefaultPercent: Int) -> Int {
    clampDiscoveryPercent(globalDefaultPercent) >= 75 ? 100 : 75
}

/// Nearest-bucket legacy enum written alongside `radioDiscoveryPercent` so older builds and
/// backups read a sensible preset.
public func legacyRadioDiscoveryMirror(_ percent: Int) -> RadioDiscovery {
    switch clampDiscoveryPercent(percent) {
    case 0: .libraryOnly
    case 1...25: .aLittle
    case 26...54: .balanced
    case 55...74: .lots
    default: .mostlyNew
    }
}

/// Converts a legacy `RadioDiscovery` stored name into its migrated 0...100 percentage.
/// Legacy `"Balanced"` and absent or unrecognized values upgrade to the 50% default;
/// explicit non-default presets preserve their historical percentages.
public func legacyRadioDiscoveryPercent(_ rawLegacy: String?) -> Int {
    switch rawLegacy {
    case RadioDiscovery.libraryOnly.storedName: 0
    case RadioDiscovery.aLittle.storedName: 15
    case RadioDiscovery.balanced.storedName: defaultRadioDiscoveryPercent
    case RadioDiscovery.lots.storedName: 60
    case RadioDiscovery.mostlyNew.storedName: 85
    default: defaultRadioDiscoveryPercent
    }
}

/// True when both persisted keys are present and the legacy enum no longer matches the mirror
/// of `rawPercent`, indicating an older app edited the legacy key after this app wrote both.
public func needsDiscoveryReconcile(rawPercent: Int?, rawLegacy: String?) -> Bool {
    guard let rawPercent, let rawLegacy,
          let legacy = RadioDiscovery.allCases.first(where: { $0.storedName == rawLegacy }) else {
        return false
    }
    return legacy != legacyRadioDiscoveryMirror(rawPercent)
}

/// Resolves the canonical 0...100 discovery percentage from raw persisted values extracted
/// before struct defaulting, so a missing legacy field never triggers downgrade reconciliation.
public func resolveRadioDiscoveryPercent(rawPercent: Int?, rawLegacy: String?) -> Int {
    if let rawPercent {
        return needsDiscoveryReconcile(rawPercent: rawPercent, rawLegacy: rawLegacy)
            ? legacyRadioDiscoveryPercent(rawLegacy)
            : clampDiscoveryPercent(rawPercent)
    }
    if let rawLegacy {
        return legacyRadioDiscoveryPercent(rawLegacy)
    }
    return defaultRadioDiscoveryPercent
}

/// Plain-English ratio translation for the continuous 0...100 slider.
/// Identical 20-bucket mapping across Kotlin, Swift, and JS.
public func discoveryRatioCopy(_ percent: Int, adminCopy: Bool = false) -> String {
    let p = clampDiscoveryPercent(percent)
    let who = adminCopy ? "the listener" : "you"
    switch p {
    case 0: return adminCopy ? "Only familiar songs" : "Only songs already in your library"
    case 1...7: return "About 1 of every 20 songs will be new to \(who)"
    case 8...12: return "About 1 of every 10 songs will be new to \(who)"
    case 13...17: return "About 1 of every 7 songs will be new to \(who)"
    case 18...22: return "About 1 of every 5 songs will be new to \(who)"
    case 23...27: return "About 1 of every 4 songs will be new to \(who)"
    case 28...32: return "About 3 of every 10 songs will be new to \(who)"
    case 33...37: return "About 1 of every 3 songs will be new to \(who)"
    case 38...42: return "About 2 of every 5 songs will be new to \(who)"
    case 43...47: return "Just under half of the songs will be new to \(who)"
    case 48...52: return "About 1 of every 2 songs will be new to \(who)"
    case 53...57: return "Just over half of the songs will be new to \(who)"
    case 58...62: return "About 3 of every 5 songs will be new to \(who)"
    case 63...68: return "About 2 of every 3 songs will be new to \(who)"
    case 69...72: return "About 7 of every 10 songs will be new to \(who)"
    case 73...77: return "About 3 of every 4 songs will be new to \(who)"
    case 78...82: return "About 4 of every 5 songs will be new to \(who)"
    case 83...87: return "About 5 of every 6 songs will be new to \(who)"
    case 88...92: return "About 9 of every 10 songs will be new to \(who)"
    case 93...99: return "Almost all songs will be new to \(who)"
    default: return adminCopy ? "Only songs new to the listener" : "Only songs you do not own yet"
    }
}

/// Compact label for a percentage: preset name when matching a quick-mode pill, else "<N>%".
public func radioDiscoveryLabel(_ percent: Int) -> String {
    let p = clampDiscoveryPercent(percent)
    return RadioDiscoveryMode.matching(p)?.label ?? "\(p)%"
}

/// Settings front-page summary phrase for Song radio.
public func radioDiscoverySummary(_ percent: Int, libraryOnly: Bool) -> String {
    let p = libraryOnly ? 0 : clampDiscoveryPercent(percent)
    switch p {
    case 0: return OctoStrings.t("radio.summary_library")
    case 50: return OctoStrings.t("radio.summary_balanced")
    case 75: return OctoStrings.t("radio.summary_discovery")
    case 100: return OctoStrings.t("radio.summary_all_new")
    default: return OctoStrings.t("radio.summary_percent", ["percent": String(p)])
    }
}

/// How a listener tunes Octo's radio.
public struct RadioTuning: Sendable, Equatable {
    public var discoveryPercent: Int
    public var adventure: RadioAdventure
    public var variety: RadioVariety
    public var favorites: Bool

    public init(discoveryPercent: Int = defaultRadioDiscoveryPercent, adventure: RadioAdventure = .balanced,
                variety: RadioVariety = .normal, favorites: Bool = false) {
        self.discoveryPercent = clampDiscoveryPercent(discoveryPercent)
        self.adventure = adventure
        self.variety = variety
        self.favorites = favorites
    }

    public var clampedDiscoveryPercent: Int { clampDiscoveryPercent(discoveryPercent) }

    /// Desired outside share in `0.0...1.0`.
    public var share: Double { Double(clampedDiscoveryPercent) / 100.0 }

    /// Legacy mirror bucket derived from `discoveryPercent`.
    public var discovery: RadioDiscovery { legacyRadioDiscoveryMirror(clampedDiscoveryPercent) }

    /// How many songs to ask the server for: more at 50% or higher so the outside share can be reached.
    public var suggestions: Int { clampedDiscoveryPercent >= 50 ? 100 : 50 }
}

// MARK: Ambient glow

/// How strongly the artwork's colors show behind the pages.
public enum AmbientStrength: String, StoredChoice, Codable {
    case off = "Off"
    case subtle = "Subtle"
    case rich = "Rich"

    public var label: String { rawValue }

    public var detail: String {
        switch self {
        case .off: "The plain background everywhere."
        case .subtle: "A faint glow of the artwork's colors behind the pages."
        case .rich: "A fuller glow, still kept soft enough for text."
        }
    }

    /// How much of the color shows over the app's near-black background.
    public var glowAlpha: Double {
        switch self {
        case .off: 0
        case .subtle: 0.14
        case .rich: 0.24
        }
    }

    /// How much of the color tints the bar's glass: about half the page's.
    public var barTintAlpha: Double {
        switch self {
        case .off: 0
        case .subtle: 0.06
        case .rich: 0.10
        }
    }
}

/// The parts of the app that can wear the artwork's colors.
public enum AmbientArea: String, Sendable, CaseIterable {
    case home, library, search, settings
}

/// Where the ambient color shows, and how strongly.
public struct AmbientPrefs: Sendable, Equatable, Codable {
    public var strength: AmbientStrength = .subtle
    public var home = true
    public var library = true
    public var search = true
    public var settings = true
    /// A faint tint in the floating bar's glass.
    public var bar = true
    /// Album and artist pages glow with their own artwork, not the song on now.
    public var pageArtwork = true

    public init() {}

    public func shows(_ area: AmbientArea) -> Bool {
        guard strength != .off else { return false }
        switch area {
        case .home: return home
        case .library: return library
        case .search: return search
        case .settings: return settings
        }
    }

    public var tintsBar: Bool { strength != .off && bar }

    enum CodingKeys: String, CodingKey { case strength, home, library, search, settings, bar, pageArtwork }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        strength = c.choice(.strength, or: .subtle)
        home = c.value(.home, or: true)
        library = c.value(.library, or: true)
        search = c.value(.search, or: true)
        settings = c.value(.settings, or: true)
        bar = c.value(.bar, or: true)
        pageArtwork = c.value(.pageArtwork, or: true)
    }
}

// MARK: Player background

/// What fills the full player behind the lyrics and controls.
public enum BackgroundMode: String, StoredChoice, Codable {
    /// The artwork torn into drifting copies, blurred into a slow wash of its colors.
    case immersive = "Default"
    /// The artwork, blurred and still.
    case artwork = "Artwork"
    /// A flat fill of the artwork's main color.
    case color = "Colour"
    /// The moving mesh of four colors.
    case classic = "Classic"

    public var label: String {
        switch self {
        case .immersive: "Immersive"
        case .artwork: "Artwork"
        case .color: "Color"
        case .classic: "Classic"
        }
    }

    public var detail: String {
        switch self {
        case .immersive: "The artwork torn into drifting layers, blurred into a slow wash of its colors."
        case .artwork: "The artwork, blurred and still."
        case .color: "A flat fill of the artwork's main color."
        case .classic: "Four of the artwork's colors, flowing into each other."
        }
    }

    /// Whether this background can drift at all.
    public var canMove: Bool { self == .immersive || self == .classic }
}

/// The player background's settings. The brightness cap, saturation and drift speed are
/// percentages, the contrast a factor, and the frame rate a limit.
public struct BackgroundPrefs: Sendable, Equatable, Codable {
    public static let brightnessCapRange = 20...100
    public static let saturationRange = 0...300
    public static let contrastRange: ClosedRange<Float> = 0.5...2
    public static let fpsChoices = [30, 60, 90, 120]
    public static let speedRange = 5...100

    public var mode: BackgroundMode = .immersive
    public var brightnessCap = 50
    public var saturation = 180
    public var contrast: Float = 1.3
    public var useBpm = true
    public var fps = 60
    /// How fast it drifts, as a share of the full pace.
    public var speed = 25

    public init() {}

    /// Held to the ranges the settings offer, for values read back.
    public func sane() -> BackgroundPrefs {
        var held = self
        held.brightnessCap = brightnessCap.clamped(to: Self.brightnessCapRange)
        held.saturation = saturation.clamped(to: Self.saturationRange)
        held.contrast = min(max(contrast, Self.contrastRange.lowerBound), Self.contrastRange.upperBound)
        held.fps = Self.fpsChoices.contains(fps) ? fps : 60
        held.speed = speed.clamped(to: Self.speedRange)
        return held
    }

    /// Whether the background is drawn from the prepared cover, so the adjustments apply.
    public var prepared: Bool { mode != .classic }

    enum CodingKeys: String, CodingKey { case mode, brightnessCap, saturation, contrast, useBpm, fps, speed }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        mode = c.choice(.mode, or: .immersive)
        brightnessCap = c.value(.brightnessCap, or: 50)
        saturation = c.value(.saturation, or: 180)
        contrast = c.value(.contrast, or: 1.3)
        useBpm = c.value(.useBpm, or: true)
        fps = c.value(.fps, or: 60)
        speed = c.value(.speed, or: 25)
    }
}

extension Int {
    func clamped(to range: ClosedRange<Int>) -> Int { Swift.min(Swift.max(self, range.lowerBound), range.upperBound) }
}

// MARK: Streaming

/// Which copy plays when a song is on the phone and on the server.
public enum CopyPreference: String, StoredChoice, Codable {
    case phoneFirst = "PhoneFirst"
    case bestQuality = "BestQuality"

    public var label: String {
        switch self {
        case .phoneFirst: "Phone copy first"
        case .bestQuality: "Best quality"
        }
    }

    public var detail: String {
        switch self {
        case .phoneFirst: "Plays the phone's file, and streams only songs the phone lacks."
        case .bestQuality: "Plays whichever copy sounds better, even when that means streaming."
        }
    }
}

extension StreamQuality: StoredChoice {
    public static var allCases: [StreamQuality] { choices }

    /// The name a stream size is kept under.
    public var storedName: String {
        switch self {
        case .original: "Original"
        case .mp3(let kbps): "Kbps\(kbps)"
        }
    }

    public var kbps: Int? {
        switch self {
        case .original: nil
        case .mp3(let kbps): kbps
        }
    }

    /// As the settings show it: "Original" or "320 kbps".
    public var label: String { kbps.map { "\($0) kbps" } ?? "Original" }

    /// As the download quality shows it, in the format smaller downloads are made as: "Original" or
    /// "320 kbps Opus".
    public func downloadLabel(_ format: DownloadFormat) -> String { kbps.map { "\($0) kbps \(format.label)" } ?? "Original" }

    /// Original, as the pickers say it.
    public static let originalLabel = "Original (as the file is, FLAC stays FLAC)"
}

/// How much of a song is ready before it starts playing. A second is what players wait by default.
public enum StartAfter: String, StoredChoice, Codable {
    case instant = "Instant"
    case short = "Short"
    case steady = "Steady"
    case safe = "Safe"
    case long = "Long"

    public var ms: Int {
        switch self {
        case .instant: 250
        case .short: 1_000
        case .steady: 2_500
        case .safe: 5_000
        case .long: 10_000
        }
    }

    public var label: String {
        switch self {
        case .instant: "As soon as possible"
        case .short: "1 second"
        case .steady: "2.5 seconds"
        case .safe: "5 seconds"
        case .long: "10 seconds"
        }
    }

    public static let settingName = "Start playing after"
    public static let help = "Waits for this much audio before a song starts. Shorter starts faster on a slow connection; longer stutters less."
}

/// Where songs play from when a server is connected, and how big a stream is on Wi-Fi and on
/// mobile data.
public struct StreamPrefs: Sendable, Equatable, Codable {
    public var copies: CopyPreference = .phoneFirst
    public var wifi: StreamQuality = .original
    public var mobile: StreamQuality = .original
    public var startAfter: StartAfter = .short
    /// The picked Streaming format, nil until one is picked; `sentAs` is the one in use.
    public var format: DownloadFormat?

    public init(copies: CopyPreference = .phoneFirst, wifi: StreamQuality = .original, mobile: StreamQuality = .original,
                startAfter: StartAfter = .short, format: DownloadFormat? = nil) {
        self.copies = copies
        self.wifi = wifi
        self.mobile = mobile
        self.startAfter = startAfter
        self.format = format
    }

    public var hasSmallerStreams: Bool { wifi.kbps != nil || mobile.kbps != nil }

    public var sentAs: DownloadFormat { .forStreams(picked: format, hadSmallerStreams: hasSmallerStreams) }

    /// The format to keep as `quality` is chosen: someone's first smaller stream keeps the one
    /// they were shown as they chose it.
    public func formatKept(choosing quality: StreamQuality) -> DownloadFormat? {
        format ?? (quality.kbps != nil && !hasSmallerStreams ? sentAs : nil)
    }

    enum CodingKeys: String, CodingKey { case copies, wifi, mobile, startAfter, format }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        copies = c.choice(.copies, or: .phoneFirst)
        wifi = c.choice(.wifi, or: .original)
        mobile = c.choice(.mobile, or: .original)
        startAfter = c.choice(.startAfter, or: .short)
        format = ((try? c.decodeIfPresent(String.self, forKey: .format)) ?? nil).flatMap(DownloadFormat.init(rawValue:))
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(copies.storedName, forKey: .copies)
        try c.encode(wifi.storedName, forKey: .wifi)
        try c.encode(mobile.storedName, forKey: .mobile)
        try c.encode(startAfter.storedName, forKey: .startAfter)
        try c.encodeIfPresent(format?.rawValue, forKey: .format)
    }
}

// MARK: Offline

/// How much room recently played server songs may take on the phone. Off keeps nothing.
public enum CacheSize: String, StoredChoice, Codable {
    case off = "Off"
    case gb1 = "Gb1"
    case gb2 = "Gb2"
    case gb5 = "Gb5"
    case gb10 = "Gb10"

    public var bytes: Int64 {
        switch self {
        case .off: 0
        case .gb1: 1 << 30
        case .gb2: 2 << 30
        case .gb5: 5 << 30
        case .gb10: 10 << 30
        }
    }

    /// As the settings show it: "Off" or "2 GB".
    public var label: String { self == .off ? "Off" : "\(bytes >> 30) GB" }
}

/// What to keep on the phone for playing without a connection.
public struct OfflinePrefs: Sendable, Equatable, Codable {
    /// The range each "songs ahead" count can be set to.
    public static let prefetchRange = 0...10

    public var cacheSize: CacheSize = .gb2
    public var prefetchWifi = 3
    public var prefetchMobile = 1
    public var downloadQuality: StreamQuality = .original
    /// The type smaller downloads are made as. Opus for everyone who never chose, older backups included.
    public var downloadFormat: DownloadFormat = .opus
    public var wifiOnly = true
    /// Stream on Wi-Fi even when a downloaded copy is on the phone.
    public var streamOnWifi = false
    public var keepLiked = false
    /// Playlists whose songs are kept downloaded, by id (by name in a backup).
    public var keptPlaylists: [String] = []

    public init() {}

    enum CodingKeys: String, CodingKey {
        case cacheSize, prefetchWifi, prefetchMobile, downloadQuality, downloadFormat, wifiOnly, streamOnWifi, keepLiked, keptPlaylists
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        cacheSize = c.choice(.cacheSize, or: .gb2)
        prefetchWifi = c.value(.prefetchWifi, or: 3)
        prefetchMobile = c.value(.prefetchMobile, or: 1)
        downloadQuality = c.choice(.downloadQuality, or: .original)
        downloadFormat = c.choice(.downloadFormat, or: .opus)
        wifiOnly = c.value(.wifiOnly, or: true)
        streamOnWifi = c.value(.streamOnWifi, or: false)
        keepLiked = c.value(.keepLiked, or: false)
        keptPlaylists = c.value(.keptPlaylists, or: [])
    }

    public func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(cacheSize.storedName, forKey: .cacheSize)
        try c.encode(prefetchWifi, forKey: .prefetchWifi)
        try c.encode(prefetchMobile, forKey: .prefetchMobile)
        try c.encode(downloadQuality.storedName, forKey: .downloadQuality)
        try c.encode(downloadFormat.storedName, forKey: .downloadFormat)
        try c.encode(wifiOnly, forKey: .wifiOnly)
        try c.encode(streamOnWifi, forKey: .streamOnWifi)
        try c.encode(keepLiked, forKey: .keepLiked)
        try c.encode(keptPlaylists, forKey: .keptPlaylists)
    }
}

// MARK: Player

/// How the player looks and plays. The defaults are what a new install gets.
public struct PlayerPrefs: Sendable, Equatable, Codable {
    /// The range Crossfade's length can be set to.
    public static let crossfadeSecondsRange = shortestCrossfadeSeconds...longestCrossfadeSeconds

    public var liveBackground = true
    public var background = BackgroundPrefs()
    /// What plays between two songs, and whether that choice is stored: a device that never chose
    /// shows Automix without storing it. A backup writes these itself.
    public var betweenSongs: BetweenSongs = .automix
    public var betweenSongsStored = false
    /// Crossfade's length in seconds and its curve. Automix picks its own lengths and curves.
    public var crossfadeSeconds = defaultCrossfadeSeconds
    public var crossfadeCurve: FadeCurve = .equalPower
    /// Automix's own two: filter sweeps thin the songs out as they cross, and matching the tempo
    /// nudges the next song's speed.
    public var filterSweeps = true
    public var matchTempo = true
    public var lyricsOnline = true
    public var speed: Float = 1
    public var keepPitch = true
    public var pitchSemitones = 0
    public var skipSilence = false
    public var autoplay = true
    /// Canonical radio discovery share (0...100). `radioDiscovery` is kept mirrored for older
    /// backups and downgrade compatibility.
    public var radioDiscoveryPercent: Int = defaultRadioDiscoveryPercent
    public var radioDiscovery: RadioDiscovery = legacyRadioDiscoveryMirror(defaultRadioDiscoveryPercent)
    public var radioAdventure: RadioAdventure = .balanced
    public var radioVariety: RadioVariety = .normal
    public var radioFavorites = false
    public var resumeWired = false
    public var resumeBluetooth = false
    public var resumeAlways = false
    public var resumeWindow: ResumeWindow = .min10
    public var ambient = AmbientPrefs()
    public var reduceMotion = false
    public var castRenderers = true
    public var castKeepPlaying = false
    /// Octo Connect: control playback across the person's devices on this server.
    public var remoteControl = true
    /// Music here stops when play is pressed on another of the person's devices.
    public var remotePauseElsewhere = true
    /// The person's Library songs only. Read through `libraryOnly(_:)`, which a server with songs
    /// found online off also turns on.
    public var libraryOnlyChoice = false
    /// What swiping a song row right does.
    public var swipeAction: SwipeAction = .playNext
    /// The accent the app is drawn in, or the playing cover's.
    public var accent: AccentChoice = .octo
    /// Whether Octo's glass takes the accent too, or stays Apple's own.
    public var glassTint = false
    /// How an album's animated art shows.
    public var animatedArt: AnimatedArtSetting = .standard
    /// The theme shown while Match the system is off.
    public var theme: ThemeChoice = .octo
    /// The light and dark themes Match the system uses.
    public var themeLight: ThemeChoice = .daylight
    public var themeDark: ThemeChoice = .octo
    /// Whether the theme follows the phone's light or dark mode.
    public var themeMatch = false
    /// The app language code ("system", "en", "ru").
    public var language: String = AppLanguage.system.code

    public init() {}

    /// The four theme fields together.
    public var themes: ThemeSettings {
        get { ThemeSettings(theme: theme, light: themeLight, dark: themeDark, match: themeMatch) }
        set {
            theme = newValue.theme
            themeLight = newValue.light
            themeDark = newValue.dark
            themeMatch = newValue.match
        }
    }

    /// The longest blend the player uses, or 0 for none.
    public var crossfadeMs: Int { crossfadeMsOf(betweenSongs, crossfadeSeconds: crossfadeSeconds) }

    /// How the player plans the blends.
    public var automix: AutomixSettings {
        automixSettingsOf(betweenSongs, crossfadeSeconds: crossfadeSeconds, crossfadeCurve: crossfadeCurve, filterSweeps: filterSweeps,
                          matchTempo: matchTempo)
    }

    /// The speed and pitch the player is set to.
    public var pace: Pace { Pace.of(speed: speed, keepPitch: keepPitch, semitones: pitchSemitones) }

    /// Whether speed and pitch are as they came.
    public var paceIsDefault: Bool { speed == 1 && keepPitch && pitchSemitones == 0 }

    /// Library songs only as it holds on a server in `mode`.
    public func libraryOnly(_ mode: OutsideMusic) -> Bool { effectiveLibraryOnly(libraryOnlyChoice, mode: mode) }

    /// How radio and Autoplay pick their songs on a server in `mode`. Library songs only forces 0%.
    public func radioTuning(_ mode: OutsideMusic) -> RadioTuning {
        RadioTuning(
            discoveryPercent: libraryOnly(mode) ? 0 : radioDiscoveryPercent,
            adventure: radioAdventure,
            variety: radioVariety,
            favorites: radioFavorites)
    }

    /// Held to the ranges the settings offer: Crossfade's length, the speed's steps, the pitch,
    /// discovery percentage, and the background's values.
    public func sane() -> PlayerPrefs {
        var held = self
        held.background = background.sane()
        held.crossfadeSeconds = crossfadeSeconds.clamped(to: Self.crossfadeSecondsRange)
        held.speed = Pace.snapSpeed(speed)
        held.pitchSemitones = pitchSemitones.clamped(to: -Pace.pitchRangeSemitones...Pace.pitchRangeSemitones)
        held.radioDiscoveryPercent = clampDiscoveryPercent(radioDiscoveryPercent)
        held.radioDiscovery = legacyRadioDiscoveryMirror(held.radioDiscoveryPercent)
        let resolvedResume = effectiveResumeWindow(self)
        held.resumeWindow = resolvedResume
        held.resumeAlways = resolvedResume == .always
        held.themes = themeSettings(theme.storedName, themeLight.storedName, themeDark.storedName, themeMatch)
        held.language = AppLanguage.fromCode(language).code
        return held
    }

    /// The fields as a backup names them. The Between songs choice is read from the backup's own
    /// fields as a whole (`PlayerBackup`), never from here.
    enum CodingKeys: String, CodingKey {
        case liveBackground, background, crossfadeSeconds, crossfadeCurve, filterSweeps, matchTempo, lyricsOnline,
             speed, keepPitch, pitchSemitones, skipSilence, autoplay, radioDiscoveryPercent, radioDiscovery, radioAdventure, radioVariety, radioFavorites,
             resumeWired, resumeBluetooth, resumeAlways, resumeWindow, ambient, reduceMotion, castRenderers, castKeepPlaying, swipeAction, accent, glassTint,
             animatedArt, theme, themeLight, themeDark, themeMatch, language, remoteControl, remotePauseElsewhere
        case libraryOnlyChoice = "libraryOnly"
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        let d = PlayerPrefs()
        liveBackground = c.value(.liveBackground, or: d.liveBackground)
        background = c.value(.background, or: d.background)
        crossfadeSeconds = c.value(.crossfadeSeconds, or: d.crossfadeSeconds)
        crossfadeCurve = c.choice(.crossfadeCurve, or: d.crossfadeCurve)
        filterSweeps = c.value(.filterSweeps, or: d.filterSweeps)
        matchTempo = c.value(.matchTempo, or: d.matchTempo)
        lyricsOnline = c.value(.lyricsOnline, or: d.lyricsOnline)
        speed = c.value(.speed, or: d.speed)
        keepPitch = c.value(.keepPitch, or: d.keepPitch)
        pitchSemitones = c.value(.pitchSemitones, or: d.pitchSemitones)
        skipSilence = c.value(.skipSilence, or: d.skipSilence)
        autoplay = c.value(.autoplay, or: d.autoplay)
        let rawPercent: Int? = (try? c.decodeIfPresent(Int.self, forKey: .radioDiscoveryPercent)) ?? nil
        let rawLegacy: String? = (try? c.decodeIfPresent(String.self, forKey: .radioDiscovery)) ?? nil
        let resolvedPercent = resolveRadioDiscoveryPercent(rawPercent: rawPercent, rawLegacy: rawLegacy)
        radioDiscoveryPercent = resolvedPercent
        radioDiscovery = legacyRadioDiscoveryMirror(resolvedPercent)
        radioAdventure = c.choice(.radioAdventure, or: d.radioAdventure)
        radioVariety = c.choice(.radioVariety, or: d.radioVariety)
        radioFavorites = c.value(.radioFavorites, or: d.radioFavorites)
        resumeWired = c.value(.resumeWired, or: d.resumeWired)
        resumeBluetooth = c.value(.resumeBluetooth, or: d.resumeBluetooth)
        let rawResumeWindow: String? = (try? c.decodeIfPresent(String.self, forKey: .resumeWindow)) ?? nil
        let rawResumeAlways: Bool? = (try? c.decodeIfPresent(Bool.self, forKey: .resumeAlways)) ?? nil
        let resolvedResume = resolveResumeWindow(rawWindow: rawResumeWindow, rawLegacyAlways: rawResumeAlways)
        resumeWindow = resolvedResume
        resumeAlways = resolvedResume == .always
        ambient = c.value(.ambient, or: d.ambient)
        reduceMotion = c.value(.reduceMotion, or: d.reduceMotion)
        castRenderers = c.value(.castRenderers, or: d.castRenderers)
        castKeepPlaying = c.value(.castKeepPlaying, or: d.castKeepPlaying)
        remoteControl = c.value(.remoteControl, or: d.remoteControl)
        remotePauseElsewhere = c.value(.remotePauseElsewhere, or: d.remotePauseElsewhere)
        libraryOnlyChoice = c.value(.libraryOnlyChoice, or: d.libraryOnlyChoice)
        swipeAction = c.choice(.swipeAction, or: d.swipeAction)
        accent = c.choice(.accent, or: d.accent)
        glassTint = c.value(.glassTint, or: d.glassTint)
        animatedArt = c.choice(.animatedArt, or: d.animatedArt)
        func name(_ key: CodingKeys) -> String? { (try? c.decodeIfPresent(String.self, forKey: key)) ?? nil }
        themes = themeSettings(name(.theme), name(.themeLight), name(.themeDark), c.value(.themeMatch, or: d.themeMatch))
        language = AppLanguage.fromCode(name(.language)).code
    }
}

// MARK: Library

/// Whether Octo may read the music on this phone.
public enum PhoneAccess: Sendable, Equatable {
    case granted, notAsked, denied, deniedForever

    /// The word on the access row while access is missing.
    public var buttonLabel: String { self == .deniedForever ? "Open settings" : "Allow access" }
}

/// A top-level folder of the phone's music, how many songs it holds, and whether it counts.
public struct MusicFolder: Sendable, Equatable, Hashable {
    public var name: String
    public var songs: Int
    public var included: Bool

    public init(_ name: String, songs: Int, included: Bool) {
        self.name = name
        self.songs = songs
        self.included = included
    }
}

/// The switch that keeps songs found online out of sight, its words the same on every app.
public enum LibraryOnlyWords {
    public static let setting = "Library songs only"
    public static let help = "Shows only songs in your library: albums, search, artists and radio leave out outside songs."
    public static let onlyMySongs = "Only my songs"
}

/// The songs to show: all of them, or with `hide` only those `outside` does not mark, in order.
public func librarySongsOnly<T>(_ songs: [T], hide: Bool, outside: (T) -> Bool) -> [T] {
    hide ? songs.filter { !outside($0) } : songs
}

// MARK: Playlists

/// What a playlist's picture is: artwork designed for it, or the covers of its first albums.
public enum PlaylistCoverStyle: String, StoredChoice, Codable {
    case designed = "Designed"
    case mosaic = "Mosaic"

    public static let settingName = "Playlist covers"

    public var label: String {
        switch self {
        case .designed: OctoStrings.t("covers.designed")
        case .mosaic: OctoStrings.t("covers.mosaic")
        }
    }

    public var help: String {
        switch self {
        case .designed: OctoStrings.t("covers.designed_help")
        case .mosaic: OctoStrings.t("covers.mosaic_help")
        }
    }
}

// MARK: Scrobbling

/// Which plays are sent: all of them, or only those the server never hears, so a server that
/// passes its own plays on does not count them twice.
public enum SendPlays: String, StoredChoice, Codable {
    case all = "All"
    case phoneOnly = "PhoneOnly"

    public var label: String {
        switch self {
        case .all: "All songs"
        case .phoneOnly: "Only songs on this phone"
        }
    }

    public var detail: String {
        switch self {
        case .all: "Every song you play here"
        case .phoneOnly: "Songs your server also has are left out"
        }
    }
}

/// The ListenBrainz settings. `user` is who the saved token belongs to, or nil when none is saved.
/// `server` is where the token goes: blank for ListenBrainz itself, or the address of a server of the
/// listener's own. With no token saved it is one a backup named, for the form to start from.
public struct ListenBrainzPrefs: Sendable, Equatable {
    public var enabled = false
    public var user: String?
    public var needsAttention = false
    public var sendPlays: SendPlays = .all
    public var nowPlaying = true
    public var server = ""

    public init(enabled: Bool = false, user: String? = nil, needsAttention: Bool = false, sendPlays: SendPlays = .all,
                nowPlaying: Bool = true, server: String = "") {
        self.server = server
        self.enabled = enabled
        self.user = user
        self.needsAttention = needsAttention
        self.sendPlays = sendPlays
        self.nowPlaying = nowPlaying
    }

    public var connected: Bool { user != nil }

    /// Plays are kept while switched on and connected, even while the token needs attention.
    public var keepsPlays: Bool { enabled && connected }

    public var sends: Bool { keepsPlays && !needsAttention }

    public var ownServer: Bool { !server.isEmpty }

    public var serverName: String { listenServerName(server) }
}

// MARK: Server

/// Where the server is reached from, when it has a home address.
public enum ServerPlace: Sendable, Equatable {
    case home, away
}
