import AppKit
import Combine
import SwiftUI
import UserNotifications

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private let backend = BackendManager()
    private let usage = UsageModel()
    private let settings = AppSettings.shared
    private var notifier: AnomalyNotifier!
    private var settingsWindow: SettingsWindowController?
    private var statusItem: NSStatusItem!
    private let popover = NSPopover()
    private var dashboard: DashboardWindowController?
    /// A dashboard route asked for before the backend was ready (e.g. a notification clicked at launch).
    private var pendingDashboardPath: String?
    private var refreshTimer: Timer?
    private var cancellables = Set<AnyCancellable>()
    private var foregroundChain: Task<Void, Never>?

    func applicationDidFinishLaunching(_ notification: Notification) {
        if activateExistingInstance() {
            NSApp.terminate(nil)
            return
        }
        NSApp.mainMenu = MainMenu.build(target: self)
        setUpStatusItem()
        setUpPopover()
        notifier = AnomalyNotifier(settings: settings) { [weak self] anomalyId in
            self?.openAnomaly(anomalyId)
        }
        backend.extraArguments = { AppSettings.shared.backendArguments }

        backend.$state
            .receive(on: RunLoop.main)
            .sink { [weak self] state in self?.backendStateChanged(state) }
            .store(in: &cancellables)

        refreshTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.refreshUsage() }
        }

        // The old LaunchAgent backend holds the single-instance lock; give it a moment to exit after removal.
        let migrated = LegacyLaunchAgent.offerMigration()
        notifier.requestAuthorizationIfNeeded()
        if migrated {
            Task { [weak self] in
                try? await Task.sleep(nanoseconds: 1_500_000_000)
                self?.backend.start()
            }
        } else {
            backend.start()
        }
    }

    func applicationWillTerminate(_ notification: Notification) {
        refreshTimer?.invalidate()
        backend.stopAndWait(timeout: 5)
    }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows flag: Bool) -> Bool {
        openDashboard()
        return true
    }

    // MARK: - Single instance

    private func activateExistingInstance() -> Bool {
        guard let bundleID = Bundle.main.bundleIdentifier else { return false }
        let me = ProcessInfo.processInfo.processIdentifier
        let others = NSRunningApplication.runningApplications(withBundleIdentifier: bundleID)
            .filter { $0.processIdentifier != me }
        guard let other = others.first else { return false }
        other.activate(options: [.activateAllWindows])
        return true
    }

    // MARK: - Status item and popover

    private func setUpStatusItem() {
        statusItem = NSStatusBar.system.statusItem(withLength: NSStatusItem.variableLength)
        guard let button = statusItem.button else { return }
        let image = NSImage(systemSymbolName: "chart.bar.xaxis", accessibilityDescription: "TokenPulse")
        image?.isTemplate = true
        button.image = image
        button.imagePosition = .imageLeading
        button.font = NSFont.monospacedDigitSystemFont(ofSize: NSFont.systemFontSize - 1, weight: .regular)
        button.target = self
        button.action = #selector(togglePopover(_:))
    }

    private func setUpPopover() {
        popover.behavior = .transient
        popover.animates = false
        let view = PopoverView(
            backend: backend,
            usage: usage,
            openDashboard: { [weak self] in self?.openDashboard() },
            chooseJava: { [weak self] in self?.chooseJava() },
            retry: { [weak self] in self?.backend.restart() },
            removeLegacyAgent: { [weak self] in
                LegacyLaunchAgent.remove()
                Task {
                    try? await Task.sleep(nanoseconds: 1_500_000_000)
                    self?.backend.restart()
                }
            },
            openLog: { NSWorkspace.shared.open(AppPaths.backendLog) },
            openSettings: { [weak self] in self?.openSettings() },
            quit: { NSApp.terminate(nil) })
        popover.contentViewController = NSHostingController(rootView: view)
    }

    @objc private func togglePopover(_ sender: Any?) {
        guard let button = statusItem.button else { return }
        if popover.isShown {
            popover.performClose(sender)
        } else {
            Task { await refreshUsage() }
            popover.show(relativeTo: button.bounds, of: button, preferredEdge: .minY)
            popover.contentViewController?.view.window?.makeKey()
        }
    }

    private func updateStatusTitle() {
        guard let button = statusItem?.button else { return }
        if let cost = usage.today?.metrics.costUsd.value, backend.handshake != nil {
            button.title = " " + Format.cost(cost)
        } else {
            button.title = ""
        }
    }

    // MARK: - Backend

    private func backendStateChanged(_ state: BackendState) {
        switch state {
        case .ready:
            // A restarted backend has a new token: reopen the dashboard against it.
            if let path = pendingDashboardPath {
                pendingDashboardPath = nil
                dashboard?.close()
                openDashboard(path: path)
            } else if dashboard != nil {
                dashboard?.close()
                openDashboard()
            } else {
                sendForeground(false)
            }
            Task { await refreshUsage() }
        case .failed, .stopped:
            usage.clear()
            updateStatusTitle()
        case .starting:
            break
        }
    }

    private func refreshUsage() async {
        guard let handshake = backend.handshake else { return }
        let client = APIClient(handshake: handshake)
        await usage.refresh(using: client)
        updateStatusTitle()
        await notifier.check(using: client)
    }

    private func chooseJava() {
        popover.performClose(nil)
        let panel = NSOpenPanel()
        panel.title = "选择 Java"
        panel.message = "选择 java 可执行文件，或 JDK 目录（需要 17 或更高版本）"
        panel.canChooseFiles = true
        panel.canChooseDirectories = true
        panel.treatsFilePackagesAsDirectories = true
        panel.allowsMultipleSelection = false
        NSApp.activate(ignoringOtherApps: true)
        guard panel.runModal() == .OK, let url = panel.url else { return }
        switch JavaLocator.usePicked(url) {
        case .success:
            backend.restart()
        case .failure(let error):
            let alert = NSAlert()
            alert.messageText = "无法使用这个 Java"
            alert.informativeText = error.message
            alert.runModal()
        }
    }

    // MARK: - Dashboard window

    @objc func openDashboard() {
        openDashboard(path: nil)
    }

    /// Opens the dashboard; with a path, also navigates an already open window there.
    private func openDashboard(path: String?) {
        popover.performClose(nil)
        guard let handshake = backend.handshake else {
            pendingDashboardPath = path ?? "overview"
            backend.start()
            return
        }
        if dashboard == nil {
            dashboard = DashboardWindowController(handshake: handshake, path: path ?? "overview") { [weak self] in
                self?.dashboardClosed()
            }
            sendForeground(true)
        } else if let path {
            dashboard?.open(path: path)
        }
        NSApp.setActivationPolicy(.regular)
        dashboard?.showWindow(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func dashboardClosed() {
        dashboard = nil
        if settingsWindow == nil {
            NSApp.setActivationPolicy(.accessory)
        }
        sendForeground(false)
    }

    /// Sends foreground changes one after another so they reach the backend in order.
    private func sendForeground(_ foreground: Bool) {
        guard let handshake = backend.handshake else { return }
        let previous = foregroundChain
        foregroundChain = Task {
            await previous?.value
            await APIClient(handshake: handshake).setForeground(foreground)
        }
    }

    @objc func reloadDashboard() {
        dashboard?.reload()
    }

    private func openAnomaly(_ anomalyId: String) {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-_.")
        let encoded = anomalyId.addingPercentEncoding(withAllowedCharacters: allowed) ?? ""
        openDashboard(path: encoded.isEmpty ? "overview" : "overview?anomaly=\(encoded)")
    }

    // MARK: - Settings

    @objc func openSettings() {
        popover.performClose(nil)
        if settingsWindow == nil {
            let actions = SettingsActions(
                chooseJava: { [weak self] in self?.chooseJava() },
                autodetectJava: { [weak self] in
                    UserDefaults.standard.removeObject(forKey: JavaLocator.defaultsKey)
                    self?.backend.restart()
                },
                restartBackend: { [weak self] in self?.backend.restart() },
                requestNotifications: { [weak self] in self?.notifier.requestAuthorizationIfNeeded() },
                notificationStatus: { [weak self] in
                    await self?.notifier.authorizationStatus() ?? .notDetermined
                })
            let view = SettingsView(backend: backend, settings: settings, actions: actions)
            settingsWindow = SettingsWindowController(rootView: view) { [weak self] in
                self?.settingsWindowClosed()
            }
        }
        NSApp.setActivationPolicy(.regular)
        settingsWindow?.showWindow(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func settingsWindowClosed() {
        settingsWindow = nil
        if dashboard == nil {
            NSApp.setActivationPolicy(.accessory)
        }
    }
}
