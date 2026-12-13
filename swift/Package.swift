// swift-tools-version: 5.9
import PackageDescription

// Run ./build-xcframework.sh first: it produces the binary target and the generated source
// of CardKitFFI from the Rust code in ../rust.
let package = Package(
    name: "CardKit",
    platforms: [.iOS(.v15), .macOS(.v12)],
    products: [
        .library(name: "CardKit", targets: ["CardKit"]),
    ],
    targets: [
        // The Rust TLV decoder, compiled as a static library.
        .binaryTarget(name: "CardKitFFIBinary", path: "Generated/CardKitFFIBinary.xcframework"),
        // The Swift interface UniFFI generates for it.
        .target(name: "CardKitFFI", dependencies: ["CardKitFFIBinary"], exclude: ["README.md"]),
        // The library applications use.
        .target(name: "CardKit", dependencies: ["CardKitFFI"]),
        .testTarget(name: "CardKitTests", dependencies: ["CardKit"]),
    ]
)
