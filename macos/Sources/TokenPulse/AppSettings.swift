import Foundation

/// Settings the user changes in the app. They live in UserDefaults, not in `~/.tokenpulse/config.yml`: the app
/// passes them to the backend as command-line arguments, which win over config.yml, and only when they are set.
@MainActor
final class AppSettings: ObservableObject {
    static let shared = AppSettings()

    private enum Key {
        static let notifications = "notificationsEnabled"
        static let port = "backendPort"
        static let sources = "sourceOverrides"
    }

    private let defaults = UserDefaults.standard

    @Published var notificationsEnabled: Bool {
        didSet { defaults.set(notificationsEnabled, forKey: Key.notifications) }
    }

    /// Backend port; nil means the backend default (7788, with fallback to a free port when it is taken).
    @Published private(set) var port: Int?

    /// Data sources switched on or off in the app, by module id (claude-code, codex, ...).
    @Published private(set) var sourceOverrides: [String: Bool]

    private init() {
        notificationsEnabled = defaults.object(forKey: Key.notifications) as? Bool ?? true
        let savedPort = defaults.integer(forKey: Key.port)
        port = savedPort > 0 ? savedPort : nil
        sourceOverrides = defaults.dictionary(forKey: Key.sources) as? [String: Bool] ?? [:]
    }

    /// Saves backend settings. Returns true when they changed, so the caller knows to restart the backend.
    @discardableResult
    func saveBackend(port: Int?, sources: [String: Bool]) -> Bool {
        let changed = port != self.port || sources != sourceOverrides
        self.port = port
        sourceOverrides = sources
        if let port { defaults.set(port, forKey: Key.port) } else { defaults.removeObject(forKey: Key.port) }
        defaults.set(sources, forKey: Key.sources)
        return changed
    }

    /// Spring arguments appended to the backend command line.
    var backendArguments: [String] {
        var args: [String] = []
        if let port {
            args.append("--server.port=\(port)")
        }
        for (module, enabled) in sourceOverrides.sorted(by: { $0.key < $1.key }) {
            args.append("--sources.\(module).enabled=\(enabled)")
        }
        return args
    }
}
