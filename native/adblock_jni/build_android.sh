#!/usr/bin/env bash
set -euo pipefail

# Compiles Brave's adblock-rust JNI bridge for Android ABIs into app/src/main/jniLibs.
# Requires: rustup, cargo-ndk, and ANDROID_NDK_HOME.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
OUT_DIR="${REPO_ROOT}/app/src/main/jniLibs"

mkdir -p "${OUT_DIR}"

cargo ndk \
  -t arm64-v8a \
  -t armeabi-v7a \
  -t x86_64 \
  -o "${OUT_DIR}" \
  build --release --manifest-path "${SCRIPT_DIR}/Cargo.toml"

echo "Built libd1dm_adblock_jni.so into ${OUT_DIR}"
