import Foundation

/// File locations shared with the Java backend.
enum AppPaths {
    static let dataDir = FileManager.default.homeDirectoryForCurrentUser.appendingPathComponent(".tokenpulse")
    static let handshake = dataDir.appendingPathComponent("app.json")
    static let logsDir = dataDir.appendingPathComponent("logs")
    static let backendLog = logsDir.appendingPathComponent("backend.log")

    /// The bundled backend jar. `TOKENPULSE_JAR` overrides it for development runs outside the .app bundle.
    static var backendJar: URL? {
        if let override = ProcessInfo.processInfo.environment["TOKENPULSE_JAR"], !override.isEmpty {
            return URL(fileURLWithPath: override)
        }
        return Bundle.main.resourceURL?.appendingPathComponent("backend/tokenpulse.jar")
    }
}

/// Contents of `~/.tokenpulse/app.json`, written by the backend once it is ready.
struct Handshake: Codable, Equatable {
    let pid: Int32
    let port: Int
    let token: String
    let startedAt: String?

    var baseURL: URL { URL(string: "http://127.0.0.1:\(port)")! }

    static func read() -> Handshake? {
        guard let data = try? Data(contentsOf: AppPaths.handshake) else { return nil }
        return try? JSONDecoder().decode(Handshake.self, from: data)
    }
}
