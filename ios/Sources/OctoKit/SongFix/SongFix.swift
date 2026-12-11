import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public let songFixExtension = "octoSongFix"

public enum FixOrigin: String, Codable, Sendable, Equatable, CaseIterable {
    case library = "library"
    case stream = "stream"
}

public enum FixIssue: String, Codable, Sendable, Equatable, CaseIterable {
    case instrumental = "instrumental"
    case wrongVersion = "wrongVersion"
    case qualityGlitch = "qualityGlitch"
    case metadata = "metadata"

    public var isAudioIssue: Bool { self != .metadata }

    public static let audioCases: [FixIssue] = [.instrumental, .wrongVersion, .qualityGlitch]
}

public enum WrongVersionKind: String, Codable, Sendable, Equatable, CaseIterable {
    case clean = "clean"
    case liveOrAcoustic = "liveOrAcoustic"
    case remixOrSpeed = "remixOrSpeed"
    case differentSong = "differentSong"
}

public enum FixReloadMode: String, Codable, Sendable, Equatable, CaseIterable {
    case none = "none"
    case restart = "restart"
    case keepPosition = "keepPosition"
}

public enum SongFixAction: String, Codable, Sendable, Equatable, CaseIterable {
    case putBack = "putBack"
    case replace = "replace"
    case requestFix = "requestFix"
}

public struct PutBackInfo: Codable, Sendable, Equatable {
    public var available: Bool
    public var action: String?
    public var swappedAt: String?
    public var wasSummary: String?
    public var nowSummary: String?
    public var summary: String?

    enum CodingKeys: String, CodingKey {
        case available, action, swappedAt, wasSummary, nowSummary, summary
    }

    public init(
        available: Bool = false,
        action: String? = nil,
        swappedAt: String? = nil,
        wasSummary: String? = nil,
        nowSummary: String? = nil,
        summary: String? = nil
    ) {
        self.available = available
        self.action = action
        self.swappedAt = swappedAt
        self.wasSummary = wasSummary
        self.nowSummary = nowSummary
        self.summary = summary
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        available = c.bool(.available) ?? false
        action = c.string(.action)
        swappedAt = c.string(.swappedAt)
        wasSummary = c.string(.wasSummary)
        nowSummary = c.string(.nowSummary)
        summary = c.string(.summary)
    }
}

public struct MetadataPaths: Codable, Sendable, Equatable {
    public var canLookupTags: Bool
    public var canSwapCover: Bool
    public var canChooseLyrics: Bool
    public var canOpenManage: Bool

    enum CodingKeys: String, CodingKey {
        case canLookupTags, canSwapCover, canChooseLyrics, canOpenManage
    }

    public init(
        canLookupTags: Bool = false,
        canSwapCover: Bool = false,
        canChooseLyrics: Bool = false,
        canOpenManage: Bool = false
    ) {
        self.canLookupTags = canLookupTags
        self.canSwapCover = canSwapCover
        self.canChooseLyrics = canChooseLyrics
        self.canOpenManage = canOpenManage
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        canLookupTags = c.bool(.canLookupTags) ?? false
        canSwapCover = c.bool(.canSwapCover) ?? false
        canChooseLyrics = c.bool(.canChooseLyrics) ?? false
        canOpenManage = c.bool(.canOpenManage) ?? false
    }

    public var hasAny: Bool {
        canLookupTags || canSwapCover || canChooseLyrics || canOpenManage
    }
}

public struct SongFixSnapshot: Codable, Sendable, Equatable {
    public var fixId: String
    public var id: String
    public var issue: FixIssue?
    public var mismatch: WrongVersionKind?
    public var state: String
    public var stageText: String?
    public var candidateIndex: Int?
    public var candidateTotal: Int?
    public var reloadMode: FixReloadMode
    public var revision: String?
    public var detail: String?
    public var putBackAvailable: Bool
    public var searchId: String?

    enum CodingKeys: String, CodingKey {
        case fixId, id, issue, mismatch, state, stageText, candidateIndex, candidateTotal
        case reloadMode, revision, detail, putBackAvailable, searchId
    }

    public init(
        fixId: String = "",
        id: String = "",
        issue: FixIssue? = nil,
        mismatch: WrongVersionKind? = nil,
        state: String = "",
        stageText: String? = nil,
        candidateIndex: Int? = nil,
        candidateTotal: Int? = nil,
        reloadMode: FixReloadMode = .none,
        revision: String? = nil,
        detail: String? = nil,
        putBackAvailable: Bool = false,
        searchId: String? = nil
    ) {
        self.fixId = fixId
        self.id = id
        self.issue = issue
        self.mismatch = mismatch
        self.state = state
        self.stageText = stageText
        self.candidateIndex = candidateIndex
        self.candidateTotal = candidateTotal
        self.reloadMode = reloadMode
        self.revision = revision
        self.detail = detail
        self.putBackAvailable = putBackAvailable
        self.searchId = searchId
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        fixId = c.string(.fixId) ?? ""
        id = c.string(.id) ?? ""
        issue = c.string(.issue).flatMap(FixIssue.init(rawValue:))
        mismatch = c.string(.mismatch).flatMap(WrongVersionKind.init(rawValue:))
        state = c.string(.state) ?? ""
        stageText = c.string(.stageText)
        candidateIndex = c.int(.candidateIndex)
        candidateTotal = c.int(.candidateTotal)
        reloadMode = c.choice(.reloadMode, .none)
        if let text = try? c.decodeIfPresent(String.self, forKey: .revision) {
            revision = text
        } else if let number = c.int64(.revision) {
            revision = String(number)
        } else {
            revision = nil
        }
        detail = c.string(.detail)
        putBackAvailable = c.bool(.putBackAvailable) ?? false
        searchId = c.string(.searchId)
    }

    private static let activeStates: Set<String> = [
        "queued", "waiting", "working", "searching", "downloading",
        "checking", "replacing", "running", "pending",
        "inprogress", "in_progress", "verifying", "active",
    ]

    private var normalizedState: String {
        state.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    public var isDone: Bool { normalizedState == "done" }
    public var isRequested: Bool { normalizedState == "requested" }
    public var isNotFound: Bool { normalizedState == "notfound" }

    public var isFailed: Bool {
        switch normalizedState {
        case "failed", "error", "busy", "cancelled", "canceled": true
        default: false
        }
    }

    public var hasManualPickSearch: Bool {
        guard let searchId else { return false }
        return !searchId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    public var isActive: Bool {
        !hasManualPickSearch && Self.activeStates.contains(normalizedState)
    }

    public var isTerminal: Bool {
        !isActive
    }
}

public struct SongFixOptions: Codable, Sendable, Equatable {
    public var id: String
    public var origin: FixOrigin
    public var canReplace: Bool
    public var canRequestFix: Bool
    public var canEditMetadata: Bool
    public var canPickManually: Bool
    public var canPickStreamVersion: Bool
    public var canOpenManage: Bool
    public var roleReason: String?
    public var serverMode: String
    public var putBack: PutBackInfo?
    public var activeFix: SongFixSnapshot?
    public var metadataPaths: MetadataPaths

    enum CodingKeys: String, CodingKey {
        case id, origin, canReplace, canRequestFix, canEditMetadata, canPickManually
        case canPickStreamVersion, canOpenManage, roleReason, serverMode, putBack, activeFix, metadataPaths
    }

    public init(
        id: String = "",
        origin: FixOrigin = .library,
        canReplace: Bool = false,
        canRequestFix: Bool = false,
        canEditMetadata: Bool = false,
        canPickManually: Bool = false,
        canPickStreamVersion: Bool = false,
        canOpenManage: Bool = false,
        roleReason: String? = nil,
        serverMode: String = "octo",
        putBack: PutBackInfo? = nil,
        activeFix: SongFixSnapshot? = nil,
        metadataPaths: MetadataPaths = MetadataPaths()
    ) {
        self.id = id
        self.origin = origin
        self.canReplace = canReplace
        self.canRequestFix = canRequestFix
        self.canEditMetadata = canEditMetadata
        self.canPickManually = canPickManually
        self.canPickStreamVersion = canPickStreamVersion
        self.canOpenManage = canOpenManage
        self.roleReason = roleReason
        self.serverMode = serverMode
        self.putBack = putBack
        self.activeFix = activeFix
        self.metadataPaths = metadataPaths
    }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = c.string(.id) ?? ""
        origin = c.choice(.origin, .library)
        canReplace = c.bool(.canReplace) ?? false
        canRequestFix = c.bool(.canRequestFix) ?? false
        canEditMetadata = c.bool(.canEditMetadata) ?? false
        canPickManually = c.bool(.canPickManually) ?? false
        canPickStreamVersion = c.bool(.canPickStreamVersion) ?? false
        canOpenManage = c.bool(.canOpenManage) ?? false
        roleReason = c.string(.roleReason)
        serverMode = c.string(.serverMode) ?? "octo"
        putBack = c.object(.putBack)
        activeFix = c.object(.activeFix)
        metadataPaths = c.object(.metadataPaths) ?? MetadataPaths()
    }
}

extension SubsonicClient {
    public func songFixOptions(id: String) async throws -> SongFixOptions {
        try await answer("getSongFixOptions", [("id", id)], key: "songFixOptions", timeout: 15)
    }

    @discardableResult
    public func fixSong(
        id: String,
        action: SongFixAction,
        issue: FixIssue? = nil,
        mismatch: WrongVersionKind? = nil,
        manualPick: Bool = false,
        note: String? = nil
    ) async throws -> SongFixSnapshot {
        var params: [(String, String)] = [
            ("id", id),
            ("action", action.rawValue),
        ]
        if let issue, issue.isAudioIssue {
            params.append(("issue", issue.rawValue))
        }
        if let mismatch {
            params.append(("mismatch", mismatch.rawValue))
        }
        if manualPick {
            params.append(("manualPick", "true"))
        }
        if let trimmed = note?.trimmingCharacters(in: .whitespacesAndNewlines), !trimmed.isEmpty {
            params.append(("note", trimmed))
        }
        let data = try await postForm("fixSong", params, timeout: 60)
        return try Self.read(data, key: "songFix", fallback: nil)
    }

    public func songFixStatus(fixId: String? = nil, songId: String? = nil) async throws -> SongFixSnapshot {
        var params: [(String, String)] = []
        if let fixId, !fixId.isEmpty {
            params.append(("fixId", fixId))
        }
        if let songId, !songId.isEmpty {
            params.append(("id", songId))
        }
        return try await answer("getSongFixStatus", params, key: "songFix", timeout: 15)
    }
}
