// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "TokenPulse",
    platforms: [.macOS(.v13)],
    targets: [
        .executableTarget(
            name: "TokenPulse",
            path: "Sources/TokenPulse"
        )
    ]
)
