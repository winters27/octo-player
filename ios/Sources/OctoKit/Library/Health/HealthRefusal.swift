import Foundation

// Who can fix what Library health finds, worked out from what the signed-in Octo server says the
// listener may do, in the order the server's words are written in.

/// Whether the call that read the permissions carried a username; an API key alone has none.
public enum CallerKind: Sendable, Equatable {
    case named, unnamed
}

/// Where Better quality stands on the server: off, on with no download source ready, or on.
public enum UpgradeState: String, Sendable, Equatable {
    case off, noSource, on
}

/// How the server groups the songs of an album into one album.
public enum AlbumRule: String, Sendable, Equatable {
    case tags, folder, folderOnly, unknown
}

/// What the server knows about some songs of a split album, by their ids on the server.
public struct SplitNote: Decodable, Sendable, Equatable {
    public enum Reason: Sendable, Equatable {
        case crossLibrary, other
    }

    public var songs: [String]
    public var reason: Reason

    enum CodingKeys: String, CodingKey { case songs, reason }

    public init(songs: [String], reason: Reason) {
        self.songs = songs
        self.reason = reason
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        songs = (try? c.decodeIfPresent([String].self, forKey: .songs)) ?? []
        reason = c.string(.reason) == "crossLibrary" ? .crossLibrary : .other
    }
}

extension FileActions {
    /// Where Better quality stands: what the server said, or, for a server that does not say, on when
    /// the action is listed. Nil when it cannot be told.
    public var upgradeState: UpgradeState? { upgrade ?? (actions.contains("upgrade") ? UpgradeState.on : nil) }
}

/// What reading the server's permissions came to.
public enum ActionsRead: Sendable, Equatable {
    /// The server is not an Octo server: nothing is said about who can fix.
    case notOcto
    /// Not answered yet.
    case notRead
    /// The read failed and nothing was read before.
    case failed
    case read(FileActions)

    public var actions: FileActions? {
        if case .read(let actions) = self { actions } else { nil }
    }
}

/// What a check page goes by: the read as it is, a read still to come as nil until `waited`, and
/// then as failed.
public func settleRead(_ read: ActionsRead, waited: Bool) -> ActionsRead? {
    guard case .notRead = read else { return read }
    return waited ? .failed : nil
}

/// How many of a check's songs are on the signed-in server, of how many.
public struct ServerRows: Equatable, Sendable {
    public var onServer: Int
    public var total: Int

    public init(onServer: Int, total: Int) {
        self.onServer = onServer
        self.total = total
    }

    public var hasServer: Bool { onServer > 0 }
    /// Some of the songs are on the server and some are not.
    public var mixed: Bool { onServer > 0 && onServer < total }
}

extension PhoneHealth {
    /// How many of the check's songs the signed-in server has a copy of.
    public func serverRows(_ check: HealthCheck, serverIds: [String: String]) -> ServerRows {
        var seen = Set<String>()
        let songs = report.songs(check).filter { seen.insert($0.id).inserted }
        return ServerRows(onServer: songs.filter { serverIds[$0.id] != nil }.count, total: songs.count)
    }
}

/// The action of a check that a setting can turn off.
public enum ActionBlocker: Equatable, Sendable {
    case delete, betterQuality
}

/// What an admin has to change on the dashboard before a check can be fixed from the app.
public struct AdminBlockers: Equatable, Sendable {
    /// Library actions are off.
    public var off: Bool
    /// The check's own action is off: Delete for copies, Better quality for songs with no length.
    public var action: ActionBlocker?
    /// The admin is not on the allowed list.
    public var notListed: Bool
    public var rehearsal: Bool

    public init(off: Bool = false, action: ActionBlocker? = nil, notListed: Bool = false, rehearsal: Bool = false) {
        self.off = off
        self.action = action
        self.notListed = notListed
        self.rehearsal = rehearsal
    }

    /// What to do, in the order they are told; Library actions and the check's action off together are one.
    public var items: [String] {
        var out: [String] = []
        switch (off, action) {
        case (true, .some(.delete)): out.append("turn library actions and the Delete action on")
        case (true, .some(.betterQuality)): out.append("turn library actions and the Better quality action on")
        case (true, nil): out.append("turn library actions on")
        case (false, .some(.delete)): out.append("turn on the Delete action")
        case (false, .some(.betterQuality)): out.append("turn on the Better quality action")
        case (false, nil): break
        }
        if notListed { out.append("add yourself to the allowed list") }
        if rehearsal { out.append("turn rehearsal off") }
        return out
    }
}

/// Why a check's findings cannot be fixed from here.
public enum HealthRefusal: Equatable, Sendable {
    /// The user is not an admin.
    case ownerOnly
    /// The server could not say, or nothing was read: only where to go.
    case unknown
    case noUsername
    case offListener
    case adminBlockers(AdminBlockers)
    case cannotCovers
    case cannotTags
    /// Only the dashboard says this; the apps never produce it.
    case cannotRemove
    case noSource(sources: String)
    case noSourceListener(sources: String)
    case notListedListener
    case rehearsalListener
    case actionOffListener
}

/// Why the check's findings on the signed-in server cannot be fixed from here, from one read; nil
/// when they can, and when the server is not Octo.
public func healthRefusal(_ check: HealthCheck, read: ActionsRead) -> HealthRefusal? {
    switch read {
    case .notOcto: nil
    case .notRead, .failed: .unknown
    case .read(let actions): healthRefusal(check, actions)
    }
}

/// The refusal order: no username, then owner only or unknown, then an admin's blockers, then a
/// listener's (NoLength, or any check for a managed Family member with personalEdits).
public func healthRefusal(_ check: HealthCheck, _ actions: FileActions) -> HealthRefusal? {
    if actions.caller == .unnamed { return .noUsername }
    if check != .noLength && !actions.personalEdits {
        if !actions.adminKnown { return .unknown }
        if !actions.admin { return .ownerOnly }
    }
    if actions.adminKnown && actions.admin { return adminRefusal(check, actions) }
    return listenerRefusal(check, actions)
}

private func adminRefusal(_ check: HealthCheck, _ actions: FileActions) -> HealthRefusal? {
    let state = actions.upgradeState
    let action: ActionBlocker? = switch check {
    case .duplicates: actions.actions.contains("remove") ? nil : .delete
    case .noLength: state == .off ? .betterQuality : nil
    default: nil
    }
    let blockers = AdminBlockers(off: !actions.enabled, action: action, notListed: !actions.allowed, rehearsal: actions.dryRun)
    if !blockers.items.isEmpty { return .adminBlockers(blockers) }
    let has = { (name: String) in actions.actions.contains(name) }
    switch check {
    case .noLength:
        switch state {
        case .some(.on): return nil
        case .some(.noSource): return .noSource(sources: actions.upgradeSources)
        default: return .unknown
        }
    case .duplicates: return nil
    case .noCover: return has("cover") ? nil : .cannotCovers
    case .splitAlbums: return has("joinAlbum") ? nil : .cannotTags
    case .noYear, .noGenre, .noAlbumArtist: return has("retag") && has("undo") ? nil : .cannotTags
    case .noTrackNumber: return has("retag") && has("undo") && has("lookup") ? nil : .cannotTags
    }
}

private func listenerRefusal(_ check: HealthCheck, _ actions: FileActions) -> HealthRefusal? {
    if !actions.enabled { return .offListener }
    if !actions.allowed { return .notListedListener }
    if actions.dryRun { return .rehearsalListener }
    let has = { (name: String) in actions.actions.contains(name) }
    switch check {
    case .noLength:
        switch actions.upgradeState {
        case .some(.on): return nil
        case .some(.off): return .actionOffListener
        case .some(.noSource): return .noSourceListener(sources: actions.upgradeSources)
        case nil: return .unknown
        }
    case .duplicates: return has("remove") ? nil : .actionOffListener
    case .noCover: return has("cover") ? nil : .cannotCovers
    case .splitAlbums: return has("joinAlbum") ? nil : .cannotTags
    case .noYear, .noGenre, .noAlbumArtist: return has("retag") && has("undo") ? nil : .cannotTags
    case .noTrackNumber: return has("retag") && has("undo") && has("lookup") ? nil : .cannotTags
    }
}

/// Which words a check's page says first.
public enum CheckPageStage: Sendable, Equatable {
    /// Only what the check means: the server's answer may still come, so the words do not change twice.
    case pending
    /// The page as the read left it: who can fix, the by-hand line, or that the read failed.
    case settled
}

/// The stage of a check's page: pending only while songs of the signed-in server are on it and
/// the read of what the user may do has not answered, nor been waited for as long as it may.
/// `hasServer` comes from the server in use, which is known before that answer.
public func checkPageStage(hasServer: Bool, read: ActionsRead, waited: Bool) -> CheckPageStage {
    hasServer && settleRead(read, waited: waited) == nil ? .pending : .settled
}
