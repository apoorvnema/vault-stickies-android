#!/usr/bin/env bash
# Builds the Rust sync engine for iOS and makes its Swift bindings:
#   ios/Generated/VaultStickiesFFI.xcframework   (device + simulator)
#   ios/Generated/vault_stickies_ffi.swift
# Run on a Mac with Xcode and rustup:  ./ios/build-rust.sh
set -euo pipefail
cd "$(dirname "$0")/.."
ROOT=$PWD
OUT=$ROOT/ios/Generated
CRATE=$ROOT/rust
LIB=libvault_stickies_ffi.a
export IPHONEOS_DEPLOYMENT_TARGET=16.0

rustup target add aarch64-apple-ios aarch64-apple-ios-sim >/dev/null

cd "$CRATE"
for t in aarch64-apple-ios aarch64-apple-ios-sim; do
  cargo rustc --lib --release --target "$t" --crate-type staticlib
done

# Bindings come from the library's own metadata: build it for this Mac, then generate.
cargo build --lib --release
rm -rf "$OUT" && mkdir -p "$OUT/headers"
cargo run -q --features cli --bin uniffi-bindgen -- generate \
  --library target/release/libvault_stickies_ffi.dylib --language swift --out-dir "$OUT/gen"
mv "$OUT/gen/vault_stickies_ffi.swift" "$OUT/"
mv "$OUT/gen/vault_stickies_ffiFFI.h" "$OUT/headers/"
mv "$OUT/gen/vault_stickies_ffiFFI.modulemap" "$OUT/headers/module.modulemap"
rm -rf "$OUT/gen"

xcodebuild -create-xcframework \
  -library "target/aarch64-apple-ios/release/$LIB" -headers "$OUT/headers" \
  -library "target/aarch64-apple-ios-sim/release/$LIB" -headers "$OUT/headers" \
  -output "$OUT/VaultStickiesFFI.xcframework"
rm -rf "$OUT/headers"
echo "Built $OUT"
