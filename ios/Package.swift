// swift-tools-version:5.9
// The app's Foundation-only core (Listen/Core), built as a package so it can be compiled and tested on Linux:
//   swift test                       offline unit tests
//   swift run ListenSmoke            live checks against YouTube and the music services
import PackageDescription

let package = Package(
    name: "ListenCore",
    platforms: [.iOS(.v15), .macOS(.v12)],
    targets: [
        .target(name: "ListenCore", path: "Listen/Core"),
        .executableTarget(name: "ListenSmoke", dependencies: ["ListenCore"], path: "Tests/Smoke"),
        .testTarget(name: "ListenCoreTests", dependencies: ["ListenCore"], path: "Tests/ListenCoreTests"),
    ]
)
