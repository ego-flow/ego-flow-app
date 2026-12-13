// swift-tools-version: 5.10
import PackageDescription

let providers: [Target] = [
    .target(name: "MetaCapture", dependencies: [
        "CaptureCore",
        .product(name: "MWDATCore", package: "meta-wearables-dat-ios"),
        .product(name: "MWDATCamera", package: "meta-wearables-dat-ios")
    ]),
    .target(name: "PhoneCapture", dependencies: ["CaptureCore"])
]

let package = Package(
    name: "CaptureKit",
    platforms: [.iOS("17.2")],
    products: [.library(name: "CaptureKit", targets: ["CaptureCore"] + providers.map(\.name))],
    dependencies: [
        .package(url: "https://github.com/meta/meta-wearables-dat-ios.git", exact: "1.1.1")
    ],
    targets: [.target(name: "CaptureCore")] + providers
)
