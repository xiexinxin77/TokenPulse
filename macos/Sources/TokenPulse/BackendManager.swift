import Foundation

enum BackendState: Equatable {
    case stopped
    case starting
    case ready(Handshake)
    case failed(BackendFailure)
}

struct BackendFailure: Equatable {
    enum Kind: Equatable { case javaMissing, alreadyRunning, crashed, other }
    let kind: Kind
    let message: String
}

/// Launches the Java backend as a child process, waits for its handshake, and restarts it with backoff when
/// it crashes. The backend watches this process's PID and exits on its own if the app dies.
@MainActor
final class BackendManager: ObservableObject {
    @Published private(set) var state: BackendState = .stopped
    /// The Java the backend runs on, once one was found.
    @Published private(set) var java: JavaInstallation?

    /// Extra Spring arguments (port, data source switches) read at every launch.
    var extraArguments: @MainActor () -> [String] = { [] }

    /// Low-memory JVM flags measured for TokenPulse (see the macOS app plan).
    static let jvmFlags = [
        "-XX:+UseSerialGC", "-Xms16m", "-Xmx128m", "-Xss512k",
        "-XX:MaxMetaspaceSize=96m", "-XX:ReservedCodeCacheSize=48m",
        "-XX:CICompilerCount=2", "-XX:TieredStopAtLevel=1",
        "-XX:MinHeapFreeRatio=10", "-XX:MaxHeapFreeRatio=30",
        "-Dapple.awt.UIElement=true",
    ]

    private static let restartDelays: [TimeInterval] = [1, 5, 30]
    private static let readyTimeout: TimeInterval = 90

    private var process: Process?
    private var launchedAt = Date()
    private var stopping = false
    private var becameReady = false
    private var crashCount = 0
    private var readyTask: Task<Void, Never>?
    private var restartTask: Task<Void, Never>?

    var handshake: Handshake? {
        if case .ready(let hs) = state { return hs }
        return nil
    }

    func start() {
        guard process == nil, state != .starting else { return }
        stopping = false
        restartTask?.cancel()
        state = .starting
        Task {
            let located = await Task.detached(priority: .userInitiated) { JavaLocator.locate() }.value
            switch located {
            case .success(let java):
                self.java = java
                launch(java: java)
            case .failure(let error):
                state = .failed(BackendFailure(kind: .javaMissing, message: error.message))
            }
        }
    }

    /// Restarts from a clean slate, e.g. after the user picked a different Java.
    func restart() {
        crashCount = 0
        if process != nil {
            stopAndWait(timeout: 5)
        }
        state = .stopped
        start()
    }

    private func launch(java: JavaInstallation) {
        guard let jar = AppPaths.backendJar, FileManager.default.fileExists(atPath: jar.path) else {
            state = .failed(BackendFailure(kind: .other, message: "找不到后端程序 tokenpulse.jar，请重新构建 app。"))
            return
        }
        try? FileManager.default.removeItem(at: AppPaths.handshake)

        let proc = Process()
        proc.executableURL = java.executable
        proc.arguments = Self.jvmFlags + [
            "-jar", jar.path,
            "--tokenpulse.app.enabled=true",
            "--tokenpulse.app.parent-pid=\(ProcessInfo.processInfo.processIdentifier)",
        ] + extraArguments()
        if let log = openLog() {
            proc.standardOutput = log
            proc.standardError = log
        }
        proc.terminationHandler = { [weak self] finished in
            let pid = finished.processIdentifier
            let status = finished.terminationStatus
            Task { @MainActor in self?.handleExit(pid: pid, status: status) }
        }

        do {
            try proc.run()
        } catch {
            state = .failed(BackendFailure(kind: .other, message: "无法启动 Java：\(error.localizedDescription)"))
            return
        }
        process = proc
        launchedAt = Date()
        becameReady = false
        let pid = proc.processIdentifier
        readyTask = Task { await waitForReady(pid: pid) }
    }

    private func waitForReady(pid: Int32) async {
        let deadline = Date().addingTimeInterval(Self.readyTimeout)
        while Date() < deadline, !Task.isCancelled {
            if let hs = Handshake.read(), hs.pid == pid {
                do {
                    try await APIClient(handshake: hs).ping()
                    becameReady = true
                    state = .ready(hs)
                    return
                } catch {
                    // Server not answering yet; keep polling.
                }
            }
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        if !Task.isCancelled, process?.processIdentifier == pid {
            state = .failed(BackendFailure(kind: .other,
                message: "后端启动超时，日志在 \(AppPaths.backendLog.path)"))
        }
    }

    private func handleExit(pid: Int32, status: Int32) {
        // Ignore exits of a process we already stopped and replaced.
        guard let current = process, current.processIdentifier == pid else { return }
        process = nil
        readyTask?.cancel()
        readyTask = nil
        if stopping {
            state = .stopped
            return
        }
        let uptime = Date().timeIntervalSince(launchedAt)
        // A clean exit before becoming ready means another instance holds the single-instance lock.
        if status == 0 && !becameReady {
            state = .failed(BackendFailure(kind: .alreadyRunning, message:
                "已有另一个 TokenPulse 后端在运行（可能是旧的 LaunchAgent，或终端里用 java -jar 启动的）。"
                + "结束它之后点重试。"))
            return
        }
        if uptime > 120 {
            crashCount = 0
        }
        crashCount += 1
        guard crashCount <= Self.restartDelays.count else {
            state = .failed(BackendFailure(kind: .crashed,
                message: "后端多次异常退出，日志在 \(AppPaths.backendLog.path)"))
            return
        }
        let delay = Self.restartDelays[crashCount - 1]
        state = .starting
        restartTask = Task {
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            guard !Task.isCancelled else { return }
            state = .stopped
            start()
        }
    }

    /// Sends SIGTERM so Spring closes DuckDB cleanly, then SIGKILL if it does not exit in time.
    func stopAndWait(timeout: TimeInterval) {
        stopping = true
        restartTask?.cancel()
        readyTask?.cancel()
        guard let proc = process, proc.isRunning else {
            process = nil
            return
        }
        proc.terminate()
        let deadline = Date().addingTimeInterval(timeout)
        while proc.isRunning && Date() < deadline {
            Thread.sleep(forTimeInterval: 0.05)
        }
        if proc.isRunning {
            kill(proc.processIdentifier, SIGKILL)
            proc.waitUntilExit()
        }
        process = nil
        state = .stopped
    }

    private func openLog() -> FileHandle? {
        let fm = FileManager.default
        try? fm.createDirectory(at: AppPaths.logsDir, withIntermediateDirectories: true,
                                attributes: [.posixPermissions: 0o700])
        let logPath = AppPaths.backendLog.path
        if let size = (try? fm.attributesOfItem(atPath: logPath))?[.size] as? Int, size > 5_000_000 {
            let rotated = logPath + ".1"
            try? fm.removeItem(atPath: rotated)
            try? fm.moveItem(atPath: logPath, toPath: rotated)
        }
        if !fm.fileExists(atPath: logPath) {
            fm.createFile(atPath: logPath, contents: nil, attributes: [.posixPermissions: 0o600])
        }
        guard let handle = try? FileHandle(forWritingTo: AppPaths.backendLog) else { return nil }
        handle.seekToEndOfFile()
        return handle
    }
}
