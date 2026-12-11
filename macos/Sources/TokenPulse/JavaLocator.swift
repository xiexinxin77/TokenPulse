import Foundation

struct JavaInstallation: Equatable {
    let executable: URL
    let version: String
    let major: Int
}

struct JavaLocatorError: Error {
    let message: String
}

/// Finds a local Java 17+ runtime. Apps launched from Finder or as a login item do not inherit the shell's
/// JAVA_HOME, so this searches the usual install locations instead.
enum JavaLocator {
    static let minimumMajor = 17
    static let defaultsKey = "javaPath"

    /// Tries the saved path first, then well-known locations. The first usable runtime is remembered.
    static func locate() -> Result<JavaInstallation, JavaLocatorError> {
        for candidate in candidates() {
            if let java = inspect(candidate), java.major >= minimumMajor {
                UserDefaults.standard.set(java.executable.path, forKey: defaultsKey)
                return .success(java)
            }
        }
        return .failure(JavaLocatorError(message:
            "没有找到 Java \(minimumMajor) 或更高版本。请安装 JDK，或在菜单里选择 Java 的位置。"))
    }

    /// Validates a user-picked file or folder (a `java` binary, a JDK home, or a `.jdk` bundle) and saves it.
    static func usePicked(_ url: URL) -> Result<JavaInstallation, JavaLocatorError> {
        guard let executable = normalize(url), let java = inspect(executable) else {
            return .failure(JavaLocatorError(message: "所选位置不是可用的 Java：\(url.path)"))
        }
        guard java.major >= minimumMajor else {
            return .failure(JavaLocatorError(message:
                "所选 Java 版本是 \(java.version)，需要 \(minimumMajor) 或更高版本。"))
        }
        UserDefaults.standard.set(java.executable.path, forKey: defaultsKey)
        return .success(java)
    }

    static func candidates() -> [URL] {
        var result: [URL] = []
        let fm = FileManager.default
        let home = fm.homeDirectoryForCurrentUser

        if let saved = UserDefaults.standard.string(forKey: defaultsKey) {
            result.append(URL(fileURLWithPath: saved))
        }
        if let javaHome = run("/usr/libexec/java_home", ["-v", "\(minimumMajor)+"])?
            .trimmingCharacters(in: .whitespacesAndNewlines), !javaHome.isEmpty {
            result.append(URL(fileURLWithPath: javaHome).appendingPathComponent("bin/java"))
        }
        for brew in ["/opt/homebrew/opt", "/usr/local/opt"] {
            let names = ((try? fm.contentsOfDirectory(atPath: brew)) ?? [])
                .filter { $0.hasPrefix("openjdk") }
                .sorted(by: >)
            result += names.map { URL(fileURLWithPath: brew).appendingPathComponent("\($0)/bin/java") }
        }
        for vmDir in [home.appendingPathComponent("Library/Java/JavaVirtualMachines"),
                      URL(fileURLWithPath: "/Library/Java/JavaVirtualMachines")] {
            let names = ((try? fm.contentsOfDirectory(atPath: vmDir.path)) ?? []).sorted(by: >)
            result += names.map { vmDir.appendingPathComponent("\($0)/Contents/Home/bin/java") }
        }
        result.append(home.appendingPathComponent(".sdkman/candidates/java/current/bin/java"))

        var seen = Set<String>()
        return result.filter { fm.isExecutableFile(atPath: $0.path) && seen.insert($0.path).inserted }
    }

    static func normalize(_ url: URL) -> URL? {
        let fm = FileManager.default
        var isDir: ObjCBool = false
        guard fm.fileExists(atPath: url.path, isDirectory: &isDir) else { return nil }
        if !isDir.boolValue {
            return fm.isExecutableFile(atPath: url.path) ? url : nil
        }
        for sub in ["bin/java", "Contents/Home/bin/java", "Home/bin/java"] {
            let candidate = url.appendingPathComponent(sub)
            if fm.isExecutableFile(atPath: candidate.path) {
                return candidate
            }
        }
        return nil
    }

    /// Runs `java -version` and parses the version string, e.g. `openjdk version "21.0.5"`.
    static func inspect(_ executable: URL) -> JavaInstallation? {
        guard let output = run(executable.path, ["-version"], captureStderr: true),
              let version = parseVersion(output) else { return nil }
        return JavaInstallation(executable: executable, version: version, major: majorVersion(version))
    }

    static func parseVersion(_ output: String) -> String? {
        guard let start = output.range(of: "version \"") else { return nil }
        let rest = output[start.upperBound...]
        guard let end = rest.firstIndex(of: "\"") else { return nil }
        return String(rest[..<end])
    }

    /// "1.8.0_202" -> 8, "17.0.2" -> 17, "21" -> 21, "25-ea" -> 25
    static func majorVersion(_ version: String) -> Int {
        let parts = version.split(whereSeparator: { ".-+_".contains($0) })
        guard let first = parts.first, let firstNum = Int(first) else { return 0 }
        if firstNum == 1, parts.count > 1, let second = Int(parts[1]) {
            return second
        }
        return firstNum
    }

    private static func run(_ path: String, _ args: [String], captureStderr: Bool = false) -> String? {
        guard FileManager.default.isExecutableFile(atPath: path) else { return nil }
        let process = Process()
        process.executableURL = URL(fileURLWithPath: path)
        process.arguments = args
        let pipe = Pipe()
        if captureStderr {
            process.standardError = pipe
            process.standardOutput = FileHandle.nullDevice
        } else {
            process.standardOutput = pipe
            process.standardError = FileHandle.nullDevice
        }
        do {
            try process.run()
        } catch {
            return nil
        }
        let data = pipe.fileHandleForReading.readDataToEndOfFile()
        process.waitUntilExit()
        guard process.terminationStatus == 0 else { return nil }
        return String(data: data, encoding: .utf8)
    }
}
