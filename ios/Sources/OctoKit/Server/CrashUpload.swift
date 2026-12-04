import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The crash report upload: a signed POST like the Family ones, no redirect followed except one to the request's own https twin.
public enum CrashUpload {
    public static let path = ["api", "apps", "crash-reports"]
    public static let maxBody = 64 * 1024

    public static func endpoint(_ base: URL) -> URL { path.reduce(base) { $0.appending(path: $1) } }

    /// The https address at port 443 for a plain http one; nil for any other.
    public static func httpsTwin(_ url: URL) -> URL? {
        guard url.scheme?.lowercased() == "http", var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return nil }
        parts.scheme = "https"
        parts.port = nil
        return parts.url
    }

    private static func origin(_ url: URL) -> String {
        let scheme = url.scheme?.lowercased() ?? ""
        let port = url.port ?? (scheme == "https" ? 443 : 80)
        return "\(scheme)://\(url.host?.lowercased() ?? ""):\(port)"
    }

    /// The signed request for `address`, as `ServerExchange.answer` will send it (it adds the client's headers).
    public static func request(address: URL, json: String, client: SubsonicClient) -> URLRequest {
        var request = URLRequest(url: client.signed(address))
        request.httpMethod = "POST"
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = Data(json.utf8)
        return request
    }

    /// The real send: the exchange with redirects refused, so a 3xx is the answer.
    public static func exchange(_ client: SubsonicClient) -> @Sendable (URLRequest) async throws -> CrashAnswer {
        { request in
            let got = try await ServerExchange.answer(for: request, client: client, redirects: .refuse)
            return CrashAnswer(code: got.status, body: String(decoding: got.data.prefix(maxBody), as: UTF8.self),
                               retryAfterHeader: got.response.value(forHTTPHeaderField: "Retry-After"),
                               location: got.response.value(forHTTPHeaderField: "Location"))
        }
    }

    /// Posts the report; a 3xx to the request's own https twin (same host, same path, any query) is posted once more to the twin,
    /// signed again from its unsigned address; any other 3xx is the answer.
    public static func post(base: URL, json: String, client: SubsonicClient,
                            send: (URLRequest) async throws -> CrashAnswer) async throws -> CrashAnswer {
        let plain = endpoint(base)
        let first = try await send(request(address: plain, json: json, client: client))
        guard (300...399).contains(first.code), let location = first.location, let target = URL(string: location, relativeTo: plain)?.absoluteURL,
              let twin = httpsTwin(plain), origin(target) == origin(twin), target.path == plain.path else { return first }
        return try await send(request(address: twin, json: json, client: client))
    }
}
