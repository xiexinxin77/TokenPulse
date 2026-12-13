import AppKit
import UserNotifications

/// Posts a system notification for each new warning or critical anomaly. Clicking one opens the dashboard
/// on that anomaly. Seen anomalies are remembered by id and severity, so an escalation notifies again.
@MainActor
final class AnomalyNotifier: NSObject, UNUserNotificationCenterDelegate {
    private enum Key {
        static let seen = "seenAnomalies"
        static let baselineDone = "anomalyBaselineDone"
    }

    private static let maxSeen = 1000
    private static let maxPerCheck = 3
    /// Anomalies whose window ended longer ago than this are history (e.g. found while backfilling), not news.
    private static let freshness: TimeInterval = 26 * 3600

    private let settings: AppSettings
    private let onOpen: (String) -> Void
    private var seen: [String]
    private var authorizationRequested = false

    /// UNUserNotificationCenter only works inside an .app bundle, not for `swift run` development builds.
    private var center: UNUserNotificationCenter? {
        Bundle.main.bundlePath.hasSuffix(".app") ? UNUserNotificationCenter.current() : nil
    }

    init(settings: AppSettings, onOpen: @escaping (String) -> Void) {
        self.settings = settings
        self.onOpen = onOpen
        self.seen = UserDefaults.standard.stringArray(forKey: Key.seen) ?? []
        super.init()
        center?.delegate = self
    }

    func requestAuthorizationIfNeeded() {
        guard settings.notificationsEnabled, !authorizationRequested, let center else { return }
        authorizationRequested = true
        center.requestAuthorization(options: [.alert, .sound]) { _, _ in }
    }

    /// Notification permission as the system sees it, for the settings window.
    func authorizationStatus() async -> UNAuthorizationStatus {
        guard let center else { return .denied }
        return await center.notificationSettings().authorizationStatus
    }

    func check(using client: APIClient) async {
        guard let items = try? await client.anomalies() else { return }
        let defaults = UserDefaults.standard
        let seenSet = Set(seen)
        let fresh = items.filter { !seenSet.contains(Self.seenKey($0)) }
        // The first successful check only records what is already there, so installing the app does not flood.
        let baselineDone = defaults.bool(forKey: Key.baselineDone)
        defaults.set(true, forKey: Key.baselineDone)
        guard !fresh.isEmpty else { return }
        remember(fresh)
        guard baselineDone, settings.notificationsEnabled, let center else { return }

        let now = Date()
        let notable = fresh.filter { item in
            guard item.severity == "critical" || item.severity == "warn" else { return false }
            guard let end = item.windowEnd.flatMap(Self.parseDate) else { return true }
            return now.timeIntervalSince(end) < Self.freshness
        }
        for item in notable.prefix(Self.maxPerCheck) {
            post(item, center: center)
        }
        if notable.count > Self.maxPerCheck {
            let content = UNMutableNotificationContent()
            content.title = "另有 \(notable.count - Self.maxPerCheck) 条新异常"
            content.body = "打开仪表盘查看全部"
            content.threadIdentifier = "anomaly"
            try? await center.add(UNNotificationRequest(identifier: "anomaly-more-\(now.timeIntervalSince1970)",
                                                        content: content, trigger: nil))
        }
    }

    private func post(_ item: Anomaly, center: UNUserNotificationCenter) {
        let content = UNMutableNotificationContent()
        content.title = item.title
        let level = item.severity == "critical" ? "严重" : "警告"
        let parts: [String?] = [level, item.module]
        content.subtitle = parts.compactMap { $0 }.joined(separator: " · ")
        content.body = item.description
        content.threadIdentifier = "anomaly"
        content.userInfo = ["anomalyId": item.anomalyId]
        if item.severity == "critical" {
            content.sound = .default
        }
        center.add(UNNotificationRequest(identifier: Self.seenKey(item), content: content, trigger: nil))
    }

    private func remember(_ items: [Anomaly]) {
        seen.append(contentsOf: items.map(Self.seenKey))
        if seen.count > Self.maxSeen {
            seen.removeFirst(seen.count - Self.maxSeen)
        }
        UserDefaults.standard.set(seen, forKey: Key.seen)
    }

    private static func seenKey(_ item: Anomaly) -> String {
        "\(item.anomalyId)|\(item.severity)"
    }

    /// The backend writes Beijing-time ISO dates such as 2026-12-12T10:00+08:00 (seconds may be omitted).
    static func parseDate(_ text: String) -> Date? {
        let iso = ISO8601DateFormatter()
        for options: ISO8601DateFormatter.Options in [[.withInternetDateTime],
                                                      [.withInternetDateTime, .withFractionalSeconds]] {
            iso.formatOptions = options
            if let date = iso.date(from: text) { return date }
        }
        let fallback = DateFormatter()
        fallback.locale = Locale(identifier: "en_US_POSIX")
        fallback.dateFormat = "yyyy-MM-dd'T'HH:mmXXXXX"
        return fallback.date(from: text)
    }

    // MARK: - UNUserNotificationCenterDelegate

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            willPresent notification: UNNotification,
                                            withCompletionHandler completionHandler:
                                                @escaping (UNNotificationPresentationOptions) -> Void) {
        completionHandler([.banner, .list, .sound])
    }

    nonisolated func userNotificationCenter(_ center: UNUserNotificationCenter,
                                            didReceive response: UNNotificationResponse,
                                            withCompletionHandler completionHandler: @escaping () -> Void) {
        let anomalyId = response.notification.request.content.userInfo["anomalyId"] as? String ?? ""
        Task { @MainActor in
            self.onOpen(anomalyId)
            completionHandler()
        }
    }
}
