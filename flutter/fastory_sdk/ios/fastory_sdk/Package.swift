// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "fastory_sdk",
    defaultLocalization: "en",
    platforms: [
        .iOS(.v15)
    ],
    products: [
        .library(name: "fastory-sdk", targets: ["fastory_sdk"])
    ],
    dependencies: [
        .package(name: "FlutterFramework", path: "../FlutterFramework"),
        .package(url: "https://github.com/openid/AppAuth-iOS.git", .upToNextMinor(from: "1.7.5"))
    ],
    targets: [
        .target(
            name: "fastory_sdk",
            dependencies: [
                .product(name: "FlutterFramework", package: "FlutterFramework"),
                .product(name: "AppAuth", package: "AppAuth-iOS")
            ],
            resources: [.process("Resources")]
        )
    ]
)
