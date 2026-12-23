// swift-tools-version: 6.2
import PackageDescription

let package = Package(
  name: "Core", platforms: [.macOS(.v15), .iOS(.v26)],
  products: [
    .library(name: "SABSession", targets: ["SABSession"]),
    .library(name: "SABProtocol", targets: ["SABProtocol"]),
  ],
  targets: [
    .target(name: "SABProtocol"),
    .target(name: "SABSession", dependencies: ["SABProtocol"]),
    .testTarget(
      name: "SABTests", dependencies: ["SABSession", "SABProtocol"],
      resources: [.copy("SABVectors.json")]),
  ])
