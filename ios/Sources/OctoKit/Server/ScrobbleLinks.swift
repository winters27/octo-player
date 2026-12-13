// What an Octo server itself sends on for the signed-in person, so the app does not send the same
// plays to the same place. The other apps' ScrobbleLinks.kt is the same.

import Foundation

public struct ScrobbleLinks: Decodable, Sendable, Equatable {
    public struct ListenBrainz: Decodable, Sendable, Equatable {
        public var linked: Bool?
        public var sharedToken: Bool?
        public var server: String?
        public var sending: Bool?
        public var valid: Bool?
        public var account: String?
    }

    public var scrobblingAllowed: Bool?
    public var listenBrainz: ListenBrainz?

    public var listens: ServerListens? {
        guard scrobblingAllowed != false, let link = listenBrainz, link.sending == true,
              link.sharedToken == true || (link.linked == true && link.valid != false)
        else { return nil }
        let account = link.account?.trimmingCharacters(in: .whitespaces)
        return ServerListens(server: link.server ?? listenBrainzName, account: account?.isEmpty == false ? account : nil)
    }
}

/// `account` is nil where the server did not say whose the token is.
public struct ServerListens: Sendable, Equatable {
    public var server: String
    public var account: String?

    public init(server: String, account: String?) {
        self.server = server
        self.account = account
    }
}

public enum ListenOverlap: String, Sendable { case none, maybe, same }

public func listenOverlap(_ listens: ServerListens?, server: String, account: String) -> ListenOverlap {
    guard let listens, listens.server.caseInsensitiveCompare(server) == .orderedSame else { return .none }
    guard let theirs = listens.account, !account.trimmingCharacters(in: .whitespaces).isEmpty else { return .maybe }
    return theirs.caseInsensitiveCompare(account) == .orderedSame ? .same : .none
}

extension SubsonicClient {
    public func scrobbleLinks(timeout: TimeInterval = 8) async throws -> ScrobbleLinks {
        try await answer("getScrobbleLinks", [("verify", "true")], key: "scrobbleLinks", timeout: timeout)
    }
}
