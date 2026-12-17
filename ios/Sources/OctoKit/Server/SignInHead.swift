// What the top of the sign-in page says: its title and the line or two under it, for every way
// someone can come to it, each a `signin.*` key read in the language of the moment.

import Foundation
import OctoWords

/// What brought someone to the sign-in page: signing in with nothing filled in; with a server filled
/// in, or to a kept one again; an invite; a sign-in sent from another device; scanning a family
/// code; or changing how the server in use is reached. The raw value is the other apps' name for it.
public enum SignInVisit: String, CaseIterable, Sendable {
    case new = "New"
    case known = "Known"
    case invite = "Invite"
    case handOver = "HandOver"
    case scan = "Scan"
    case connection = "Connection"
}

/// The form the page shows, with the names its head reads.
public enum SignInPageForm: Sendable, Equatable {
    /// Signing in from scratch; `host` is the server's that was filled in for the person, if one was.
    case plain(host: String?)
    case add
    case edit(name: String)
    case again(name: String, account: String)
    case connection
}

/// What a family link on the page is doing.
public enum SignInJoin: Sendable, Equatable {
    case invite, handOver, scan
}

public struct SignInHead: Sendable, Equatable {
    public let title: String
    public let line: String
    /// The account a kept server signs in with, on a line of its own.
    public let account: String?

    public init(title: String, line: String, account: String? = nil) {
        self.title = title
        self.line = line
        self.account = account
    }
}

public func signInHead(_ form: SignInPageForm, join: SignInJoin?) -> SignInHead {
    switch form {
    case .add:
        return SignInHead(title: OctoStrings.t("signin.head.add_title"), line: OctoStrings.t("signin.head.add_line"))
    case .edit(let name):
        return SignInHead(title: OctoStrings.t("signin.head.edit_title", ["server": name]), line: OctoStrings.t("signin.head.edit_line"))
    case .again(let name, let account):
        return SignInHead(title: SignInWords.title(.known), line: SignInWords.signInTo(name), account: account)
    case .plain, .connection:
        break
    }
    switch join {
    case .invite:
        return SignInHead(title: SignInWords.title(.invite), line: OctoStrings.t("signin.head.invite_line"))
    case .handOver:
        return SignInHead(title: SignInWords.title(.handOver), line: OctoStrings.t("signin.head.hand_over_line"))
    case .scan:
        return SignInHead(title: SignInWords.title(.scan), line: OctoStrings.t("signin.head.scan_line"))
    case nil:
        break
    }
    if case .plain(let host) = form {
        guard let host, !host.isEmpty else { return SignInHead(title: SignInWords.title(.new), line: OctoStrings.t("signin.head.new_line")) }
        return SignInHead(title: SignInWords.title(.known), line: SignInWords.musicAt(host))
    }
    return SignInHead(title: SignInWords.title(.connection), line: OctoStrings.t("signin.head.connection_line"))
}
