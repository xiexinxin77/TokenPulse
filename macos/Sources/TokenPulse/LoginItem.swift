import AppKit
import ServiceManagement

/// "Open at login" through SMAppService (macOS 13+), which replaces the old LaunchAgent.
enum LoginItem {
    enum Status: Equatable {
        case enabled, disabled, requiresApproval
    }

    static var status: Status {
        switch SMAppService.mainApp.status {
        case .enabled: return .enabled
        case .requiresApproval: return .requiresApproval
        default: return .disabled
        }
    }

    /// The login item points at this copy of the app, so it should run from /Applications.
    static var isInApplications: Bool {
        Bundle.main.bundlePath.hasPrefix("/Applications/")
    }

    static func setEnabled(_ enabled: Bool) throws {
        if enabled {
            try SMAppService.mainApp.register()
        } else {
            try SMAppService.mainApp.unregister()
        }
    }

    static func openSystemSettings() {
        SMAppService.openSystemSettingsLoginItems()
    }
}

/// The CLI version installed `~/Library/LaunchAgents/dev.tokenpulse.plist`, which starts its own backend and
/// holds the single-instance lock. The app offers to remove it before starting its backend.
enum LegacyLaunchAgent {
    static let label = "dev.tokenpulse"

    static var plist: URL {
        FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/LaunchAgents/\(label).plist")
    }

    static var isInstalled: Bool {
        FileManager.default.fileExists(atPath: plist.path)
    }

    /// Asks once per launch while the plist exists. Returns true when it was removed.
    @MainActor
    static func offerMigration() -> Bool {
        guard isInstalled else { return false }
        let alert = NSAlert()
        alert.messageText = "停用旧的 TokenPulse 后台服务？"
        alert.informativeText = "检测到之前用命令行安装的 LaunchAgent（\(plist.path)）。"
            + "它会单独运行一个后端，和 app 冲突。停用后由 app 负责启动后端，"
            + "需要开机启动可以在设置里打开“登录时启动”。数据目录 ~/.tokenpulse 不受影响。"
        alert.addButton(withTitle: "停用并移到废纸篓")
        alert.addButton(withTitle: "暂不")
        NSApp.activate(ignoringOtherApps: true)
        guard alert.runModal() == .alertFirstButtonReturn else { return false }
        return remove()
    }

    @discardableResult
    static func remove() -> Bool {
        let bootout = Process()
        bootout.executableURL = URL(fileURLWithPath: "/bin/launchctl")
        bootout.arguments = ["bootout", "gui/\(getuid())", plist.path]
        bootout.standardOutput = FileHandle.nullDevice
        bootout.standardError = FileHandle.nullDevice
        // bootout fails when the agent is not loaded; the plist is removed either way.
        if (try? bootout.run()) != nil {
            bootout.waitUntilExit()
        }
        do {
            try FileManager.default.trashItem(at: plist, resultingItemURL: nil)
        } catch {
            try? FileManager.default.removeItem(at: plist)
        }
        return !isInstalled
    }
}
