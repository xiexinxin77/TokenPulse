import SwiftUI

/// Native menu bar panel: no WebView, so nothing heavy stays resident while the dashboard is closed.
struct PopoverView: View {
    @ObservedObject var backend: BackendManager
    @ObservedObject var usage: UsageModel
    let openDashboard: () -> Void
    let chooseJava: () -> Void
    let retry: () -> Void
    let removeLegacyAgent: () -> Void
    let openLog: () -> Void
    let openSettings: () -> Void
    let quit: () -> Void

    private let costColor = Color(red: 0.55, green: 0.42, blue: 0.85)

    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            header
            switch backend.state {
            case .ready:
                stats
            case .starting, .stopped:
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("正在启动后端…").foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, minHeight: 120)
            case .failed(let failure):
                failureView(failure)
            }
            Divider()
            footer
        }
        .padding(16)
        .frame(width: 300)
    }

    private var header: some View {
        HStack {
            Text("TokenPulse").font(.headline)
            Spacer()
            Circle().fill(statusColor).frame(width: 8, height: 8)
        }
    }

    private var statusColor: Color {
        switch backend.state {
        case .ready: return .green
        case .starting, .stopped: return .orange
        case .failed: return .red
        }
    }

    private var stats: some View {
        VStack(alignment: .leading, spacing: 12) {
            section(title: "今日", overview: usage.today)
            section(title: "近 7 天", overview: usage.week)
            if let error = usage.loadError {
                Text(error).font(.caption).foregroundStyle(.red)
            } else if let updated = usage.lastUpdated {
                Text("更新于 \(updated.formatted(date: .omitted, time: .shortened))")
                    .font(.caption).foregroundStyle(.tertiary)
            }
        }
    }

    private func section(title: String, overview: Overview?) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Text(title).font(.caption).foregroundStyle(.secondary)
            HStack(alignment: .firstTextBaseline, spacing: 18) {
                metric(label: "Token",
                       value: overview.map { Format.tokens($0.metrics.totalTokens.value) } ?? "—",
                       change: overview.flatMap { Format.change($0.metrics.totalTokens.changeRate) },
                       color: .primary)
                metric(label: "费用",
                       value: overview.map { Format.cost($0.metrics.costUsd.value) } ?? "—",
                       change: overview.flatMap { Format.change($0.metrics.costUsd.changeRate) },
                       color: costColor)
                metric(label: "请求",
                       value: overview.map { Format.count($0.metrics.requests.value) } ?? "—",
                       change: nil,
                       color: .primary)
            }
        }
    }

    private func metric(label: String, value: String, change: String?, color: Color) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value)
                .font(.system(size: 17, weight: .semibold))
                .monospacedDigit()
                .foregroundStyle(color)
            HStack(spacing: 4) {
                Text(label)
                if let change {
                    Text(change).monospacedDigit()
                }
            }
            .font(.caption2)
            .foregroundStyle(.secondary)
        }
    }

    private func failureView(_ failure: BackendFailure) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(failure.message)
                .font(.callout)
                .fixedSize(horizontal: false, vertical: true)
            HStack {
                if failure.kind == .javaMissing {
                    Button("选择 Java…", action: chooseJava)
                }
                if failure.kind == .alreadyRunning && LegacyLaunchAgent.isInstalled {
                    Button("停用旧 LaunchAgent", action: removeLegacyAgent)
                }
                Button("重试", action: retry)
                Button("查看日志", action: openLog)
            }
            .controlSize(.small)
        }
    }

    private var footer: some View {
        HStack {
            Button("打开仪表盘", action: openDashboard)
                .keyboardShortcut(.defaultAction)
                .disabled(backend.handshake == nil)
            Spacer()
            Button(action: openSettings) {
                Image(systemName: "gearshape")
            }
            .buttonStyle(.borderless)
            .help("设置")
            Button("退出", action: quit)
        }
        .controlSize(.small)
    }
}
