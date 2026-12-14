import Foundation

// Octo's two-part radio (`octoRadioFollowUp`): a radio start answers its first songs at once with
// a follow-up token, and the follow-up answers the rest. Every name the server reads or writes for
// it lives here, so a change to the contract is a change to this file.

public enum RadioFollowUp {
    public static let extensionName = "octoRadioFollowUp"
    public static let version = 1
    static let progressiveParam = "octoProgressive"
    static let tokenField = "octoFollowUp"
    static let readTimeout: TimeInterval = 40
    static let claims = 2
}

public let radioFirstPicks = 10

public func firstRadioPicks(_ count: Int) -> Int { min(count, radioFirstPicks) }

public struct RadioStart: Sendable {
    public var songs: [Song]
    public var followUp: String?

    public init(songs: [Song], followUp: String?) {
        self.songs = songs
        self.followUp = followUp
    }
}

public struct RadioCalls: Sendable {
    public var start: @Sendable () async throws -> RadioStart
    public var followUp: @Sendable (String) async throws -> [Song]
    public var whole: @Sendable () async throws -> [Song]

    public init(start: @escaping @Sendable () async throws -> RadioStart,
                followUp: @escaping @Sendable (String) async throws -> [Song],
                whole: @escaping @Sendable () async throws -> [Song]) {
        self.start = start
        self.followUp = followUp
        self.whole = whole
    }

    public static func on(_ client: SubsonicClient, id: String, count: Int, discoveryPercent: Int?, progressive: Bool) -> RadioCalls {
        RadioCalls(
            start: {
                if progressive {
                    return try await client.radioStart(from: id, count: count, discoveryPercent: discoveryPercent)
                }
                return RadioStart(songs: try await client.radio(from: id, count: count, discoveryPercent: discoveryPercent), followUp: nil)
            },
            followUp: { try await client.radioFollowUp($0) },
            whole: { try await client.radio(from: id, count: count, discoveryPercent: discoveryPercent) })
    }
}

public func radioInParts(
    _ calls: RadioCalls,
    seedId: String,
    isolation: isolated (any Actor)? = #isolation,
    first: ([Song], Bool) async -> Void
) async throws -> [Song] {
    let start = try await calls.start()
    guard let token = start.followUp else {
        await first(start.songs, false)
        return []
    }
    async let rest = radioRest(calls, token: token, seedId: seedId, sent: start.songs)
    await first(start.songs, true)
    return try await rest
}

func radioRest(_ calls: RadioCalls, token: String, seedId: String, sent: [Song]) async throws -> [Song] {
    let whole: [Song]
    if let claimed = try await claimRadioRest(calls, token: token) {
        whole = claimed
    } else {
        do {
            whole = try await calls.whole()
        } catch {
            try Task.checkCancellation()
            whole = []
        }
    }
    return radioRest(whole, after: sent, seedId: seedId)
}

func claimRadioRest(_ calls: RadioCalls, token: String) async throws -> [Song]? {
    for claim in 1...RadioFollowUp.claims {
        do {
            let songs = try await calls.followUp(token)
            return songs.isEmpty ? nil : songs
        } catch {
            try Task.checkCancellation()
            guard let lost = error as? URLError, lost.code != .timedOut, lost.code != .cancelled,
                  claim < RadioFollowUp.claims else { return nil }
        }
    }
    return nil
}

func radioRest(_ rest: [Song], after sent: [Song], seedId: String) -> [Song] {
    let ids = Set(sent.map(\.id)).union([seedId])
    let names = Set(sent.compactMap(sameSongKey))
    var seen = Set<String>()
    return rest.filter { song in
        guard !ids.contains(song.id), sameSongKey(song).map({ !names.contains($0) }) ?? true else { return false }
        return seen.insert(song.id).inserted
    }
}

private func sameSongKey(_ song: Song) -> String? {
    let title = song.title.trimmingCharacters(in: .whitespaces).lowercased()
    guard !title.isEmpty else { return nil }
    return (song.artist ?? "").trimmingCharacters(in: .whitespaces).lowercased() + "\u{0}" + title
}

struct RadioFirstPartBody: Decodable {
    let song: [Song]
    let followUp: String?

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: AnyKey.self)
        song = (try? c.decodeIfPresent([Song].self, forKey: AnyKey("song"))) ?? []
        let token = (try? c.decodeIfPresent(String.self, forKey: AnyKey(RadioFollowUp.tokenField)))?
            .trimmingCharacters(in: .whitespaces)
        followUp = token?.isEmpty == false ? token : nil
    }
}
