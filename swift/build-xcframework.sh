#!/bin/sh
# Compiles the Rust decoder for macOS, iOS and the iOS simulator, generates its Swift interface
# with UniFFI and packs the three static libraries into one XCFramework.
#
# Run this once before `swift build` or `swift test`, and again after changing Rust code.
# Outputs (both ignored by git):
#   Generated/CardKitFFIBinary.xcframework
#   Sources/CardKitFFI/CardKitFFI.swift
#
# Apple silicon only: add x86_64 targets and `lipo` them in if Intel Macs must be supported.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
rust="$here/../rust"
out="$here/Generated"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# rustup installed by Homebrew is not on PATH by default.
PATH="$PATH:$HOME/.cargo/bin:/opt/homebrew/opt/rustup/bin"

targets="aarch64-apple-darwin aarch64-apple-ios aarch64-apple-ios-sim"

cd "$rust"
for target in $targets; do
    rustup target add "$target" >/dev/null
    cargo build --release --locked -p cardkit-ffi --target "$target"
done

cargo run --quiet --release --locked -p cardkit-ffi --features cli --bin uniffi-bindgen -- \
    generate --library "target/aarch64-apple-darwin/release/libcardkit_ffi.dylib" \
    --language swift --out-dir "$work/bindings"

# An XCFramework wants a directory of headers with a file named module.modulemap.
mkdir "$work/headers"
cp "$work/bindings/CardKitFFIBinary.h" "$work/headers/"
cp "$work/bindings/CardKitFFIBinary.modulemap" "$work/headers/module.modulemap"

rm -rf "$out/CardKitFFIBinary.xcframework"
mkdir -p "$out"
set --
for target in $targets; do
    set -- "$@" -library "target/$target/release/libcardkit_ffi.a" -headers "$work/headers"
done
xcodebuild -create-xcframework "$@" -output "$out/CardKitFFIBinary.xcframework"

cp "$work/bindings/CardKitFFI.swift" "$here/Sources/CardKitFFI/CardKitFFI.swift"
echo "Wrote $out/CardKitFFIBinary.xcframework"
