import AppKit
import Combine
import SwiftUI
import UserNotifications

/// Actions the settings window needs from the app delegate.
struct SettingsActions {
    let chooseJava: () -> Void
    let autodetectJava: () -> Void
    let restartBackend: () -> Void
    let requestNotifications: () -> Void
    let notificationStatus: () async -> UNAuthorizationStatus
}

@MainActor
struct SettingsView: View {
    @ObservedObject var backend: BackendManager
    @ObservedObject var settings: AppSettings
    let actions: SettingsActions

    @State private var loginStatus = LoginItem.status
    @State private var loginError: String?
    @State private var notificationStatus: UNAuthorizationStatus = .notDetermined
    @State private var sources: [SourceInfo] = []
    @State private var sourceDraft: [String: Bool] = [:]
    @State private var sourcesError: String?
    @State private var portText = ""

    private static let sourceNames = [
        "claude-code": "Claude Code",
        "codex": "Codex",
        "antigravity": "Antigravity",
        "claude-desktop": "Claude Desktop（cc-switch 代理）",
    ]

    var body: some View {
        Form {
            general
            javaSection
            backendSection
        }
        .formStyle(.grouped)
        .frame(width: 500)
        .frame(minHeight: 520, idealHeight: 680)
        .task { await reload() }
        .onReceive(NotificationCenter.default.publisher(for: NSApplication.didBecomeActiveNotification)) { _ in
            Task { await reload() }
        }
        .onChange(of: backend.state) { _ in
            Task { await loadSources() }
        }
    }

    // MARK: - Sections

    private var general: some View {
        Section("通用") {
            Toggle("登录时启动", isOn: Binding(
                get: { loginStatus != .disabled },
                set: { setLoginItem($0) }))
            if loginStatus == .requiresApproval {
                hint("需要在系统设置的“登录项”里允许 TokenPulse。", button: "打开系统设置") {
                    LoginItem.openSystemSettings()
                }
            }
            if !LoginItem.isInApplications {
                hint("当前 app 不在“应用程序”文件夹里，登录项会指向这个位置。建议用 build-app.sh --install 安装。")
            }
            if let loginError {
                hint(loginError, color: .red)
            }

            Toggle("异常通知", isOn: Binding(
                get: { settings.notificationsEnabled },
                set: { enabled in
                    settings.notificationsEnabled = enabled
                    if enabled { actions.requestNotifications() }
                }))
            if settings.notificationsEnabled && notificationStatus == .denied {
                hint("系统设置里关闭了 TokenPulse 的通知。", button: "打开通知设置") {
                    let id = Bundle.main.bundleIdentifier ?? "dev.tokenpulse.app"
                    if let url = URL(string: "x-apple.systempreferences:com.apple.preference.notifications?id=\(id)") {
                        NSWorkspace.shared.open(url)
                    }
                }
            } else {
                hint("出现“警告”或“严重”级别的新异常时提醒，点通知直接打开对应明细。")
            }
        }
    }

    private var javaSection: some View {
        Section("Java") {
            LabeledContent("当前") {
                if let java = backend.java {
                    VStack(alignment: .trailing, spacing: 2) {
                        Text("Java \(java.version)").monospacedDigit()
                        Text(java.executable.path)
                            .font(.caption).foregroundStyle(.secondary)
                            .lineLimit(1).truncationMode(.middle)
                            .textSelection(.enabled)
                    }
                } else {
                    Text("未找到").foregroundStyle(.secondary)
                }
            }
            HStack {
                Spacer()
                Button("自动检测", action: actions.autodetectJava)
                Button("选择…", action: actions.chooseJava)
            }
        }
    }

    private var backendSection: some View {
        Section {
            LabeledContent("端口") {
                HStack(spacing: 8) {
                    if let port = backend.handshake?.port {
                        Text("当前 \(port)").font(.caption).foregroundStyle(.secondary).monospacedDigit()
                    }
                    TextField("", text: $portText, prompt: Text("7788"))
                        .multilineTextAlignment(.trailing)
                        .monospacedDigit()
                        .frame(width: 80)
                }
            }
            if let portError {
                hint(portError, color: .red)
            }

            if sources.isEmpty {
                hint(sourcesError ?? "后端启动后可以设置数据源。")
            }
            ForEach(sources) { source in
                Toggle(isOn: Binding(
                    get: { sourceDraft[source.module] ?? source.enabled },
                    set: { sourceDraft[source.module] = $0 })) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(Self.sourceNames[source.module] ?? source.module)
                        Text(sourceLocation(source))
                            .font(.caption).foregroundStyle(.secondary)
                            .lineLimit(1).truncationMode(.middle)
                    }
                }
            }

            HStack {
                Text("保存后后端会重启，几秒内恢复。").font(.caption).foregroundStyle(.secondary)
                Spacer()
                Button("保存并重启后端", action: save)
                    .keyboardShortcut(.defaultAction)
                    .disabled(!isDirty || portError != nil)
            }
        } header: {
            Text("后端")
        } footer: {
            Text("这里的设置优先于 ~/.tokenpulse/config.yml。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private func hint(_ text: String, color: Color = .secondary,
                      button: String? = nil, action: (() -> Void)? = nil) -> some View {
        HStack(alignment: .firstTextBaseline) {
            Text(text).font(.caption).foregroundStyle(color)
                .fixedSize(horizontal: false, vertical: true)
            if let button, let action {
                Spacer()
                Button(button, action: action).controlSize(.small)
            }
        }
    }

    // MARK: - State

    private var draftPort: Int? {
        let trimmed = portText.trimmingCharacters(in: .whitespaces)
        return trimmed.isEmpty ? nil : Int(trimmed)
    }

    private var portError: String? {
        let trimmed = portText.trimmingCharacters(in: .whitespaces)
        guard !trimmed.isEmpty else { return nil }
        guard let port = Int(trimmed), (1024...65535).contains(port) else {
            return "端口要在 1024 到 65535 之间，留空用默认的 7788。"
        }
        return nil
    }

    private var changedSources: [String: Bool] {
        var changed: [String: Bool] = [:]
        for source in sources {
            if let draft = sourceDraft[source.module], draft != source.enabled {
                changed[source.module] = draft
            }
        }
        return changed
    }

    private var isDirty: Bool {
        draftPort != settings.port || !changedSources.isEmpty
    }

    private func sourceLocation(_ source: SourceInfo) -> String {
        if let db = source.db, !db.isEmpty { return db }
        return (source.roots ?? []).joined(separator: "、")
    }

    private func reload() async {
        loginStatus = LoginItem.status
        notificationStatus = await actions.notificationStatus()
        if portText.isEmpty, let port = settings.port {
            portText = String(port)
        }
        await loadSources()
    }

    private func loadSources() async {
        guard let handshake = backend.handshake else {
            sources = []
            sourcesError = nil
            return
        }
        do {
            let order = ["claude-code", "codex", "antigravity", "claude-desktop"]
            sources = try await APIClient(handshake: handshake).sources().sorted {
                (order.firstIndex(of: $0.module) ?? order.count, $0.module)
                    < (order.firstIndex(of: $1.module) ?? order.count, $1.module)
            }
            sourceDraft = [:]
            sourcesError = nil
        } catch {
            sourcesError = "读取数据源失败：\(error.localizedDescription)"
        }
    }

    private func setLoginItem(_ enabled: Bool) {
        do {
            try LoginItem.setEnabled(enabled)
            loginError = nil
        } catch {
            loginError = "设置登录项失败：\(error.localizedDescription)"
        }
        loginStatus = LoginItem.status
    }

    private func save() {
        let merged = settings.sourceOverrides.merging(changedSources) { _, new in new }
        if settings.saveBackend(port: draftPort, sources: merged) {
            sourceDraft = [:]
            actions.restartBackend()
        }
    }
}

/// Hosts the SwiftUI settings form; one window, reused while open.
final class SettingsWindowController: NSWindowController, NSWindowDelegate {
    private let onClose: () -> Void

    @MainActor
    init(rootView: SettingsView, onClose: @escaping () -> Void) {
        self.onClose = onClose
        let window = NSWindow(contentViewController: NSHostingController(rootView: rootView))
        window.title = "TokenPulse 设置"
        window.styleMask = [.titled, .closable, .resizable]
        window.setContentSize(NSSize(width: 500, height: 680))
        window.isReleasedWhenClosed = false
        window.center()
        super.init(window: window)
        window.delegate = self
    }

    @available(*, unavailable)
    required init?(coder: NSCoder) {
        fatalError("init(coder:) is not supported")
    }

    func windowWillClose(_ notification: Notification) {
        onClose()
    }
}
