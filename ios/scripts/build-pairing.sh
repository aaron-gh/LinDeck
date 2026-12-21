#!/bin/bash
# Builds ios/pairing (Rust; idevice's Remote Pairing) as a static library for iOS devices:
# pairing/target/aarch64-apple-ios/release/liblindeck_pairing.a. Needs rustup's aarch64-apple-ios target.
set -euo pipefail
cd "$(dirname "$0")/../pairing"
cargo build --release --target aarch64-apple-ios
