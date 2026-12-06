import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct FoundIssue: Equatable, Sendable {
    public let number: Int64
    public let state: String
    public let reason: String?
    public let url: String

    public init(number: Int64, state: String, reason: String?, url: String) {
        self.number = number
        self.state = state
        self.reason = reason
        self.url = url
    }
}

public enum IssueLookup: Equatable, Sendable {
    /// No issue: a new one opens.
    case none
    /// An open issue for this crash: the details go in as a comment.
    case open(number: Int64, url: String)
    /// A closed issue a maintainer decided (a duplicate, or not planned): also a comment.
    case comment(number: Int64, url: String)
    /// Closed issues only: a new issue that says it looks like #number again.
    case looksLike(Int64)
}

public enum GitHubIssues {
    public static let limitSeconds = 3.0

    /// The search request: a plain GET with the signature and the repo, with no credentials and no `in:body`.
    public static func searchRequest(signature: String, repo: String) -> URLRequest {
        var parts = URLComponents(string: "https://api.github.com/search/issues")!
        parts.queryItems = [URLQueryItem(name: "q", value: "\(signature) repo:\(repo) is:issue")]
        var request = URLRequest(url: parts.url!)
        request.httpMethod = "GET"
        request.timeoutInterval = limitSeconds
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.setValue("Octo", forHTTPHeaderField: "User-Agent")
        return request
    }

    public static func parse(_ data: Data, repo: String) -> [FoundIssue] {
        guard let root = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any], let items = root["items"] as? [Any] else { return [] }
        let prefix = "https://github.com/\(repo)/issues/"
        return items.compactMap { element in
            guard let object = element as? [String: Any], object["pull_request"] == nil,
                  let number = (object["number"] as? Int).map(Int64.init), let url = object["html_url"] as? String, url == prefix + String(number),
                  let state = object["state"] as? String else { return nil }
            return FoundIssue(number: number, state: state, reason: object["state_reason"] as? String, url: url)
        }
    }

    public static func decide(_ found: [FoundIssue]) -> IssueLookup {
        if let open = found.filter({ $0.state == "open" }).min(by: { $0.number < $1.number }) { return .open(number: open.number, url: open.url) }
        let decided = found.filter { $0.state == "closed" && ($0.reason == "duplicate" || $0.reason == "not_planned") }
        if let latest = decided.max(by: { $0.number < $1.number }) { return .comment(number: latest.number, url: latest.url) }
        if let closed = found.filter({ $0.state == "closed" }).max(by: { $0.number < $1.number }) { return .looksLike(closed.number) }
        return .none
    }

    /// The lookup through `fetch` (status and body), raced against `limit` seconds. Any failure, status other than 200, or timeout is `none`.
    public static func lookup(signature: String, repo: String, limit: Double = limitSeconds,
                              fetch: @escaping @Sendable (URLRequest) async throws -> (status: Int, data: Data) = plainFetch) async -> IssueLookup {
        let request = searchRequest(signature: signature, repo: repo)
        return await withTaskGroup(of: IssueLookup?.self) { group in
            group.addTask {
                guard let got = try? await fetch(request), got.status == 200 else { return IssueLookup.none }
                return decide(parse(got.data, repo: repo))
            }
            group.addTask {
                try? await Task.sleep(nanoseconds: UInt64(max(0, limit) * 1_000_000_000))
                return nil
            }
            let first = await group.next() ?? nil
            group.cancelAll()
            return first ?? IssueLookup.none
        }
    }

    /// A plain session of its own (never the app's, whose headers belong to the person's server): no cookies, no stored credentials, no redirect.
    public static let plainFetch: @Sendable (URLRequest) async throws -> (status: Int, data: Data) = { request in
        let configuration = URLSessionConfiguration.ephemeral
        configuration.httpShouldSetCookies = false
        configuration.httpCookieStorage = nil
        configuration.urlCredentialStorage = nil
        configuration.timeoutIntervalForResource = limitSeconds
        let session = URLSession(configuration: configuration, delegate: NoRedirect(), delegateQueue: nil)
        defer { session.finishTasksAndInvalidate() }
        let (data, response) = try await session.data(for: request)
        return ((response as? HTTPURLResponse)?.statusCode ?? 0, data)
    }

    private final class NoRedirect: NSObject, URLSessionTaskDelegate, @unchecked Sendable {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }
}
