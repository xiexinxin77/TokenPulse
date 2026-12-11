import Foundation

/// Today's and the last 7 days' totals for the menu bar and popover.
@MainActor
final class UsageModel: ObservableObject {
    @Published private(set) var today: Overview?
    @Published private(set) var week: Overview?
    @Published private(set) var lastUpdated: Date?
    @Published private(set) var loadError: String?

    private static let beijing = TimeZone(identifier: "Asia/Shanghai")!

    static func day(offset: Int, from date: Date = Date()) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = beijing
        let shifted = calendar.date(byAdding: .day, value: offset, to: date) ?? date
        let formatter = DateFormatter()
        formatter.calendar = calendar
        formatter.timeZone = beijing
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        return formatter.string(from: shifted)
    }

    func refresh(using client: APIClient) async {
        do {
            async let todayResult = client.overview(from: Self.day(offset: 0))
            async let weekResult = client.overview(from: Self.day(offset: -6))
            today = try await todayResult
            week = try await weekResult
            lastUpdated = Date()
            loadError = nil
        } catch {
            loadError = "读取数据失败"
        }
    }

    func clear() {
        today = nil
        week = nil
        lastUpdated = nil
    }
}

enum Format {
    static func tokens(_ value: Double) -> String {
        let abs = Swift.abs(value)
        switch abs {
        case 1_000_000_000...: return String(format: "%.2fB", value / 1_000_000_000)
        case 1_000_000...: return String(format: "%.1fM", value / 1_000_000)
        case 1_000...: return String(format: "%.1fK", value / 1_000)
        default: return String(format: "%.0f", value)
        }
    }

    static func cost(_ value: Double) -> String {
        String(format: "$%.2f", value)
    }

    static func count(_ value: Double) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .decimal
        formatter.maximumFractionDigits = 0
        return formatter.string(from: NSNumber(value: value)) ?? String(Int(value))
    }

    /// "+12%" / "−8%" against the previous period, or nil when there is no baseline.
    static func change(_ rate: Double?) -> String? {
        guard let rate else { return nil }
        let pct = Int((rate * 100).rounded())
        return pct >= 0 ? "+\(pct)%" : "−\(-pct)%"
    }
}
