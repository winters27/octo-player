import Foundation
import OctoWords
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// A member just added by a manager, and the link that invites them.
public struct FamilyMemberAdded: Decodable, Sendable, Equatable, CustomStringConvertible {
    public var member = FamilyMember()
    public var inviteLink = ""
    public var links: FamilyLinkChoices?
    public var inviteDays = 7
    public var anywhereAvailable = true
    public var awayAllowed = true
    public var homeOnly = false
    public var publicUrl: String?

    enum CodingKeys: String, CodingKey { case member, inviteLink, links, inviteDays, anywhereAvailable, awayAllowed, homeOnly, publicUrl }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        member = c.object(.member) ?? FamilyMember()
        inviteLink = c.string(.inviteLink) ?? ""
        links = c.object(.links)
        inviteDays = c.int(.inviteDays) ?? 7
        anywhereAvailable = c.bool(.anywhereAvailable) ?? true
        awayAllowed = c.bool(.awayAllowed) ?? true
        homeOnly = c.bool(.homeOnly) ?? false
        publicUrl = c.string(.publicUrl)
    }

    public var description: String { "FamilyMemberAdded(member=\(member.username))" }
}

/// A fresh sign-up link: a new invite for a member who has not signed up yet, or, after a
/// manager resets their password, one to choose a new one.
public struct FamilyNewInvite: Decodable, Sendable, Equatable, CustomStringConvertible {
    public var inviteLink = ""
    public var links: FamilyLinkChoices?
    public var inviteDays = 7
    public var expires: String?
    public var anywhereAvailable = true
    public var awayAllowed = true
    public var homeOnly = false
    public var publicUrl: String?

    enum CodingKeys: String, CodingKey { case inviteLink, links, inviteDays, expires, anywhereAvailable, awayAllowed, homeOnly, publicUrl }

    public init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        inviteLink = c.string(.inviteLink) ?? ""
        links = c.object(.links)
        inviteDays = c.int(.inviteDays) ?? 7
        expires = c.string(.expires)
        anywhereAvailable = c.bool(.anywhereAvailable) ?? true
        awayAllowed = c.bool(.awayAllowed) ?? true
        homeOnly = c.bool(.homeOnly) ?? false
        publicUrl = c.string(.publicUrl)
    }

    public var description: String { "FamilyNewInvite(anywhereAvailable=\(anywhereAvailable))" }
}

/// The presets a manager picks for a new member.
public enum FamilyPreset: String, CaseIterable, Sendable {
    case coAdmin = "CoAdmin", member = "Member", listener = "Listener", kid = "Kid"
}

/// The family page's own calls (/api/family): JSON both ways, through the client's connection
/// (`ServerExchange`). From an app signed in to the server, each call carries the same sign-in
/// as every Subsonic call, so no password is ever asked for. Without one (joining with an
/// invite) the page's cookies, kept only by this object, sign the new member in once the invite
/// is accepted. A sign-in page's cookies are the client's, never kept here.
public final class FamilyWeb: @unchecked Sendable {
    private let client: SubsonicClient
    private let signs: Bool
    private let lock = NSLock()
    private var cookies: [String: String] = [:]

    /// `signs`: each call carries the client's sign-in in its address. A client made for an
    /// invite (no account yet) leaves it out.
    public init(client: SubsonicClient, signs: Bool = false) {
        self.client = client
        self.signs = signs
    }

    /// Accepts an invite: the new member's name and the password they chose. Answers their username.
    public func join(token: String, password: String, displayName: String) async throws -> String {
        let user: FamilyWebUser = try await call("POST", "join", body: [
            "token": token, "password": password, "displayName": displayName.trimmingCharacters(in: .whitespacesAndNewlines),
        ])
        return user.username
    }

    /// A manager adds a member, and gets the link that invites them. Then whether they may listen
    /// away from home is set as an edit to their abilities.
    public func addMember(username: String, displayName: String, preset: FamilyPreset, away: Bool = true) async throws -> FamilyMemberAdded {
        let added: FamilyMemberAdded = try await call("POST", "members", body: [
            "username": username.trimmingCharacters(in: .whitespacesAndNewlines),
            "displayName": displayName.trimmingCharacters(in: .whitespacesAndNewlines),
            "preset": preset.rawValue,
        ])
        let name = added.member.username.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? username.trimmingCharacters(in: .whitespacesAndNewlines) : added.member.username
        let _: FamilyMember = try await call("PUT", "members/\(encodeComponent(name))", body: ["edits": ["away": away]])
        return added
    }

    /// A new invite link for a member, in place of the last one.
    public func newInvite(username: String) async throws -> FamilyNewInvite {
        try await call("POST", "members/\(encodeComponent(username))/invite", body: nil)
    }

    /// A manager resets a member's password: it stops working at once, and the answer is a new
    /// single-use link to choose another.
    public func resetMember(username: String) async throws -> FamilyNewInvite {
        try await call("POST", "members/\(encodeComponent(username))/reset", body: nil)
    }

    /// A manager takes a member out of the family, with what becomes of their own songs and
    /// whether their account stays. The server finishes at once, keeps going in the background
    /// (`working`), or no longer has them (`gone`).
    public func removeMember(username: String, confirm: String, files: MemberFiles, keepAccount: Bool) async throws -> RemoveAnswer {
        let answer = try await send("DELETE", "members/\(encodeComponent(username))", body: [
            "confirm": confirm.trimmingCharacters(in: .whitespacesAndNewlines), "files": files.rawValue, "keepAccount": keepAccount,
        ])
        if answer.got.status == 202 { return .working }
        if answer.got.status == 404 && answer.got.gateway == nil { return .gone }
        try check(answer, path: "members")
        return .removed
    }

    /// A member leaves the family: their account goes, their own songs stay with the owner. A
    /// sign-in the server no longer takes (401), or one it says is not a member, means they had
    /// already gone.
    public func leave(confirm: String) async throws -> LeaveAnswer {
        let answer = try await send("POST", "me/leave", body: ["confirm": confirm.trimmingCharacters(in: .whitespacesAndNewlines)])
        if answer.got.gateway == nil {
            if answer.got.status == 202 { return .working }
            if answer.got.status == 401 { return .alreadyLeft }
            if answer.got.status == 403 && Self.code(answer.got.data) == notMemberCode { return .alreadyLeft }
        }
        try check(answer, path: "me/leave")
        return .left
    }

    private func call<T: Decodable>(_ method: String, _ path: String, body: [String: Any]?) async throws -> T {
        let answer = try await send(method, path, body: body)
        try check(answer, path: path)
        let json = answer.got.isBlank ? Data("{}".utf8) : answer.got.data
        do {
            let decoder = JSONDecoder()
            decoder.userInfo[.serverLanguage] = answer.language
            return try decoder.decode(T.self, from: json)
        } catch {
            throw SubsonicError.notSubsonic(OctoStrings.t("family.web.not_octo"), status: nil)
        }
    }

    /// The answer refused or not readable as the family page's, as an error.
    private func check(_ answer: Heard, path: String) throws {
        let got = answer.got
        if !got.isOK {
            if got.gateway != nil { throw ServerExchange.notSubsonic(got, endpoint: path) }
            throw failure(got.status, got.data, language: answer.language)
        }
        if !got.isBlank && !looksLikeJson(got.data) { throw ServerExchange.notSubsonic(got, endpoint: path) }
    }

    private struct Heard {
        let got: ServerAnswer
        let language: String
    }

    private func send(_ method: String, _ path: String, body: [String: Any]?) async throws -> Heard {
        let server = client.baseURL
        guard var parts = URLComponents(url: server, resolvingAgainstBaseURL: false) else {
            throw SubsonicError.unreachable(server.absoluteString, certificate: false)
        }
        let basePath = parts.percentEncodedPath.hasSuffix("/") ? String(parts.percentEncodedPath.dropLast()) : parts.percentEncodedPath
        parts.percentEncodedPath = basePath + "/api/family/" + path
        guard let plain = parts.url else { throw SubsonicError.unreachable(server.absoluteString, certificate: false) }
        var request = URLRequest(url: signs ? client.signed(plain) : plain, timeoutInterval: 20)
        request.httpMethod = method
        request.setValue("1", forHTTPHeaderField: "X-Octo-Family")
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        // The page's cookies live only in this object, never in the phone's cookie store.
        let cookieHeader = lock.withLock { cookies.map { "\($0.key)=\($0.value)" }.sorted().joined(separator: "; ") }
        if !cookieHeader.isEmpty { request.setValue(cookieHeader, forHTTPHeaderField: "Cookie") }
        if method != "GET" {
            request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject: body ?? [:])
        }
        let answer: ServerAnswer
        do {
            answer = try await ServerExchange.answer(for: request, client: client)
        } catch is CancellationError {
            throw CancellationError()
        } catch {
            throw SubsonicError(error)
        }
        keep(answer.response)
        return Heard(got: answer, language: primaryLanguage(answer.response.value(forHTTPHeaderField: "Content-Language")))
    }

    /// The page's cookies, a later one with the same name replacing the earlier. A sign-in
    /// page's are the client's store's, never kept here, so a request never carries one twice.
    private func keep(_ response: HTTPURLResponse) {
        guard let url = response.url else { return }
        let fields = response.allHeaderFields.reduce(into: [String: String]()) { out, pair in
            if let name = pair.key as? String, let value = pair.value as? String { out[name] = value }
        }
        let found = HTTPCookie.cookies(withResponseHeaderFields: fields, for: url).filter { !isGatewayCookie($0.name) }
        guard !found.isEmpty else { return }
        lock.withLock { for cookie in found { cookies[cookie.name] = cookie.value } }
    }

    /// The server's own words when it gives them, with their language, else plain ones in the
    /// app's language.
    private func failure(_ status: Int, _ body: Data, language: String) -> Error {
        let object = try? JSONSerialization.jsonObject(with: body) as? [String: Any]
        let said = ((object?["message"] ?? object?["error"]) as? String).flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
        let failure: SubsonicError = switch status {
        case 401, 403: .wrongCredentials(said ?? OctoStrings.t("family.web.refused"))
        case 404: .notSubsonic(said ?? OctoStrings.t("family.web.no_page"), status: status)
        case 410: .notFound(said ?? OctoStrings.t("family.web.invite_used"))
        default: .server(code: status, message: said ?? OctoStrings.t("family.web.said_no", ["status": String(status)]))
        }
        guard let said else { return failure }
        return ServerSaid(failure: failure, words: ServerWords(said, language: language))
    }

    static func code(_ body: Data) -> String? {
        (try? JSONSerialization.jsonObject(with: body) as? [String: Any])?["code"] as? String
    }
}

/// The code a family route gives for a person who is not (or no longer) a member.
public let notMemberCode = "not_member"

/// How a removal went: done, still running on the server, or the member was already gone.
public enum RemoveAnswer: Sendable, Equatable {
    case removed, working, gone
}

/// How leaving went: done, still running on the server, or already done before.
public enum LeaveAnswer: Sendable, Equatable {
    case left, working, alreadyLeft
}

/// Who a family page sign-in is.
struct FamilyWebUser: Decodable {
    let username: String
    let role: String

    enum CodingKeys: String, CodingKey { case username, role }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        username = c.string(.username) ?? ""
        role = c.string(.role) ?? ""
    }
}

extension SubsonicClient {
    /// The family page's calls on this server, through this client's connection, each signed as
    /// every Subsonic call is.
    public func familyWeb() -> FamilyWeb {
        FamilyWeb(client: self, signs: true)
    }
}
