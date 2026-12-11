import Foundation

/// Minimal client for the local backend. Every request carries the per-launch token.
struct APIClient {
    let handshake: Handshake

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 5
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        return URLSession(configuration: config)
    }()

    private func request(_ path: String, method: String = "GET", body: Data? = nil) -> URLRequest {
        var req = URLRequest(url: URL(string: path, relativeTo: handshake.baseURL)!)
        req.httpMethod = method
        req.setValue(handshake.token, forHTTPHeaderField: "X-TokenPulse-Token")
        if method != "GET" {
            req.setValue("1", forHTTPHeaderField: "X-TokenPulse")
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = body
        }
        return req
    }

    private func send(_ req: URLRequest) async throws -> Data {
        let (data, response) = try await Self.session.data(for: req)
        guard let http = response as? HTTPURLResponse, (200..<300).contains(http.statusCode) else {
            throw URLError(.badServerResponse)
        }
        return data
    }

    func ping() async throws {
        _ = try await send(request("/api/v1/meta"))
    }

    func overview(from day: String) async throws -> Overview {
        let data = try await send(request("/api/v1/overview?from=\(day)"))
        return try JSONDecoder().decode(Overview.self, from: data)
    }

    /// Tells the backend whether the dashboard window is open; failures are ignored.
    func setForeground(_ foreground: Bool) async {
        let body = try? JSONSerialization.data(withJSONObject: ["foreground": foreground])
        _ = try? await send(request("/api/v1/app/state", method: "POST", body: body))
    }
}

struct Overview: Decodable {
    struct Metric: Decodable {
        let value: Double
        let prev: Double?
        let changeRate: Double?
    }

    struct Metrics: Decodable {
        let totalTokens: Metric
        let costUsd: Metric
        let requests: Metric
    }

    let metrics: Metrics
}
