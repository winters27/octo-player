import Foundation
import OctoWords

// The server's Outside music mode, as `octoOutsideMusic` reports it, and every rule the app draws
// from it: what an add on a song found online does, the words a person reads where a control is
// missing, and what leaves the queue, the library views and the saved songs while the server does
// not save songs found online.

public let outsideMusicExtension = "octoOutsideMusic"

/// What the server does with songs it does not own.
public enum OutsideMusic: Sendable, Equatable, Hashable, CaseIterable {
    /// Songs found online are off: no outside row, stream or save.
    case off
    /// Songs found online stream; nothing from outside is ever saved.
    case streamOnly
    /// Songs found online stream and save.
    case streamAndSave
    /// The server does not say: an older one, which streams and saves.
    case unreported

    public var showsOutside: Bool { self != .off }
    public var savesOutside: Bool { self == .streamAndSave || self == .unreported }
}

public let STREAM_ONLY_NOTE = "This server plays songs found online but doesn't save them."
public let OUTSIDE_OFF_NOTE = "Songs found online are off on this server."
public let STREAM_ONLY_SAVE_NOTE = "This server doesn't keep songs found online. Save one to find it in Saved; it plays from where it was found."
public let STREAM_ONLY_OFFERS = "Plays songs found online. This server doesn't save them."
public let STREAM_ONLY_PLAN_LINE = "Songs you save play from the internet. This server doesn't keep copies."
public let IMPORT_NO_SAVE_NOTE = "This server doesn't save songs found online, so missing songs play from the internet."
public let FAMILY_SAVES_NOTE = "Your family plan saves songs found online instead of adding them. Use Save on the song."
public let OUTSIDE_SAVED_HIDDEN = "Saved songs found online are hidden while outside music is off."

/// The mode an extension list reports: one version of `octoOutsideMusic` names it (1 Off, 2 Stream
/// only, 3 Stream and save); none is an older server; any other value, or several, reads as Stream
/// and save.
public func outsideMusicOf(_ extensions: [String]) -> OutsideMusic {
    let prefix = outsideMusicExtension + ":"
    let versions = Set(extensions.filter { $0.hasPrefix(prefix) }.map { String($0.dropFirst(prefix.count)) })
    guard let only = versions.first else { return .unreported }
    guard versions.count == 1 else { return .streamAndSave }
    switch only {
    case "1": return .off
    case "2": return .streamOnly
    default: return .streamAndSave
    }
}

/// What an add on a song found online does for this account.
public enum OutsideAdd: Sendable, Equatable, Hashable {
    /// Asks the server to download it into the library.
    case download
    /// Saves it to Family's Saved, where it plays from the internet.
    case save
    /// Nothing: no add control shows.
    case none
}

/// Where an add on a song found online goes.
public enum OutsideRoute: Sendable, Equatable {
    case askDownload, toggleSave, refuse
}

public func outsideRoute(_ add: OutsideAdd) -> OutsideRoute {
    switch add {
    case .download: .askDownload
    case .save: .toggleSave
    case .none: .refuse
    }
}

/// Whether the server may be asked to download a song found online for this account.
public func mayDownloadOutside(_ add: OutsideAdd) -> Bool { add == .download }

/// Why an add that `mayDownloadOutside` refuses was not asked for, in the words a person reads.
public func refusalNote(_ mode: OutsideMusic, _ add: OutsideAdd) -> String {
    switch mode {
    case .off: OUTSIDE_OFF_NOTE
    case .streamOnly: add == .save ? STREAM_ONLY_SAVE_NOTE : STREAM_ONLY_NOTE
    case .streamAndSave, .unreported: FAMILY_SAVES_NOTE
    }
}

/// Library songs only as it holds: the person's choice, or a server with songs found online off.
public func effectiveLibraryOnly(_ choice: Bool, mode: OutsideMusic) -> Bool { choice || !mode.showsOutside }

/// Whether a song stays in the queue: a song found online leaves while the server has them off.
public func keepsInQueue(isFind: Bool, mode: OutsideMusic) -> Bool { !isFind || mode.showsOutside }

/// The words for songs found online that left the queue, nil when none did.
public func queueModeNotice(_ left: Int) -> String? {
    guard left > 0 else { return nil }
    return "Songs found online are off on this server, so \(left == 1 ? "1 song" : "\(left) songs") left the queue."
}

/// A queue after the server's mode: the songs kept, the songs found online that left, and the words.
public struct QueueAfterMode<Item> {
    public var kept: [Item]
    public var left: [Item]

    public var dropped: Int { left.count }
    public var notice: String? { queueModeNotice(left.count) }
}

public func queueAfterMode<Item>(_ items: [Item], mode: OutsideMusic, isFind: (Item) -> Bool) -> QueueAfterMode<Item> {
    var out = QueueAfterMode<Item>(kept: [], left: [])
    for item in items {
        if keepsInQueue(isFind: isFind(item), mode: mode) { out.kept.append(item) } else { out.left.append(item) }
    }
    return out
}

/// Whether album adds show (a card's plus, an album page's Add, Add the missing songs): only for an
/// account whose adds download.
public func albumAddShown(_ add: OutsideAdd) -> Bool { add == .download }

/// Whether an import's Get missing songs switch and its "Get the N missing songs now" show.
public func importGetMissingShown(_ mode: OutsideMusic) -> Bool { mode.savesOutside }

/// Whether the trickle's Go on and its Try again buttons show: they fetch songs.
public func importRetryShown(_ mode: OutsideMusic) -> Bool { mode.savesOutside }

/// What stands where the imports' fetching controls were, nil while they show.
public func importMissingNote(_ mode: OutsideMusic) -> String? {
    switch mode {
    case .streamOnly: IMPORT_NO_SAVE_NOTE
    case .off: OUTSIDE_OFF_NOTE
    case .streamAndSave, .unreported: nil
    }
}

/// Settings' "Songs found online" group: whether Library songs only shows, and the line in it.
public struct FoundOnlineGroup: Sendable, Equatable {
    public var showsSwitch: Bool
    public var note: String?
}

public func librarySongsFoundOnlineGroup(_ mode: OutsideMusic) -> FoundOnlineGroup {
    switch mode {
    case .off: FoundOnlineGroup(showsSwitch: false, note: OUTSIDE_OFF_NOTE)
    case .streamOnly: FoundOnlineGroup(showsSwitch: true, note: STREAM_ONLY_NOTE)
    case .streamAndSave, .unreported: FoundOnlineGroup(showsSwitch: true, note: nil)
    }
}

/// What holds radio's Discovery at 0%: the server, or the person's Library songs only.
public enum DiscoveryLock: Sendable, Equatable {
    case server, setting
}

public func discoveryHelperCause(_ mode: OutsideMusic, choice: Bool) -> DiscoveryLock? {
    if !mode.showsOutside { return .server }
    return choice ? .setting : nil
}

/// The line under a held Discovery slider, naming what holds it.
public func discoveryLockLine(_ lock: DiscoveryLock?) -> String? {
    switch lock {
    case .server?: OUTSIDE_OFF_NOTE
    case .setting?: "\(LibraryOnlyWords.setting) is on in Library settings. Turn it off there to choose."
    case nil: nil
    }
}

/// The extensions to keep after reading them again: a read that lists none keeps the last ones.
public func keepExtensions(old: [String], new: [String]) -> [String] { new.isEmpty ? old : new }

/// When the server's extensions are read again on coming back to the app: at most once a minute,
/// counted from the last read actually sent.
public struct ReturnReads: Sendable, Equatable {
    public static let gapSeconds: TimeInterval = 60
    public private(set) var lastSent: Date?

    public init() {}

    public func due(at now: Date) -> Bool { lastSent.map { now.timeIntervalSince($0) >= Self.gapSeconds } ?? true }

    public mutating func sent(at now: Date) { lastSent = now }
}

/// Whether a song found online may be written to the phone's saved songs.
public func cachesFoundSongs(_ mode: OutsideMusic) -> Bool { mode.savesOutside }

/// The kinds of fix Fix this song offers: every one while the server saves songs found online,
/// else only the details, since every other fix fetches a copy.
public func songFixIssues(savesOutside: Bool) -> [FixIssue] { savesOutside ? FixIssue.allCases : [.metadata] }

/// Family's Saved page with nothing on it.
public func familySavedEmptyLine(_ mode: OutsideMusic) -> String {
    (mode.showsOutside ? OctoStrings.t("family.saved.empty") : OctoStrings.t("family.saved.hidden"))
}

/// Family's Requests with none yet.
public func familyRequestsEmptyLine(_ mode: OutsideMusic) -> String {
    switch mode {
    case .streamAndSave, .unreported: OctoStrings.t("family.requests.empty", ["action": FamilyText.requestACopy])
    case .streamOnly: OctoStrings.t("family.requests.stream_only")
    case .off: OctoStrings.t("family.plan.outside_off")
    }
}
