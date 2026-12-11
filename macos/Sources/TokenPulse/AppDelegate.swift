import AppKit
import Combine
import SwiftUI

@MainActor
final class AppDelegate: NSObject, NSApplicationDelegate {
    private let backend = BackendManager()
    private let usage = UsageModel()
    private var statusItem: NSStatusItem!
    private let popover = NSPopover()
    private var dashboard: DashboardWindowController?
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

        backend.$state
            .receive(on: RunLoop.main)
            .sink { [weak self] state in self?.backendStateChanged(state) }
            .store(in: &cancellables)

        refreshTimer = Timer.scheduledTimer(withTimeInterval: 60, repeats: true) { [weak self] _ in
            Task { @MainActor in await self?.refreshUsage() }
        }
        backend.start()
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
            openLog: { NSWorkspace.shared.open(AppPaths.backendLog) },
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
            if dashboard != nil {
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
        await usage.refresh(using: APIClient(handshake: handshake))
        updateStatusTitle()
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
        popover.performClose(nil)
        guard let handshake = backend.handshake else {
            backend.start()
            return
        }
        if dashboard == nil {
            dashboard = DashboardWindowController(handshake: handshake) { [weak self] in
                self?.dashboardClosed()
            }
            sendForeground(true)
        }
        NSApp.setActivationPolicy(.regular)
        dashboard?.showWindow(nil)
        NSApp.activate(ignoringOtherApps: true)
    }

    private func dashboardClosed() {
        dashboard = nil
        NSApp.setActivationPolicy(.accessory)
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
}
