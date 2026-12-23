#!/usr/bin/env bash
# Rebuilds Omadesk's native Wallpaper Engine scene renderer (apolline-scene + JNI wrapper)
# and installs the resulting libapolline_android.so into app/src/main/jniLibs/<abi>/.
#
# The compiled libraries are committed so normal Gradle builds do not need Rust or the NDK.
# Only run this when third_party/apolline-scene or third_party/apolline-android changes.
#
# Requires: Rust (stable), rustup target aarch64-linux-android / x86_64-linux-android,
# Android NDK r27+ (ANDROID_NDK_HOME, or a default under $ANDROID_HOME/ndk), clang/libclang,
# and network access the first time cargo fetches crates.
# Usage: scripts/build-apolline-android.sh [aarch64|x86_64|all]
set -euo pipefail

cd "$(dirname "$0")/.."
ROOT="$PWD"
ARCHES=("${1:-all}")
if [ "${ARCHES[0]}" = "all" ]; then ARCHES=(aarch64 x86_64); fi

NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  for candidate in \
    "${ANDROID_HOME:-/nonexistent}/ndk/27.0.12077973" \
    "$HOME/Android/Sdk/ndk/27.0.12077973" \
    "${ANDROID_SDK_ROOT:-/nonexistent}/ndk/27.0.12077973"; do
    if [ -d "$candidate" ]; then NDK="$candidate"; break; fi
  done
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  echo "Android NDK 27 not found (set ANDROID_NDK_HOME)" >&2
  exit 1
fi
TC="$NDK/toolchains/llvm/prebuilt/linux-x86_64"
API="${ANDROID_API:-33}"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$HOME/Downloads/apolline-build/target/android16k}"
# 16 KiB ELF segment alignment for Android 15+ 16 KiB page-size devices.
export RUSTFLAGS="${RUSTFLAGS:-} -C link-arg=-Wl,-z,max-page-size=16384"

for ARCH in "${ARCHES[@]}"; do
  case "$ARCH" in
    aarch64)
      TRIPLE="aarch64-linux-android"; CLANG_PREFIX="aarch64-linux-android"
      ENV_SUFFIX="aarch64_linux_android"; CARGO_ENV="AARCH64_LINUX_ANDROID"; ABI="arm64-v8a" ;;
    x86_64)
      TRIPLE="x86_64-linux-android"; CLANG_PREFIX="x86_64-linux-android"
      ENV_SUFFIX="x86_64_linux_android"; CARGO_ENV="X86_64_LINUX_ANDROID"; ABI="x86_64" ;;
    *) echo "unknown arch: $ARCH" >&2; exit 2 ;;
  esac
  CC_BIN="$TC/bin/${CLANG_PREFIX}${API}-clang"
  export "CC_${ENV_SUFFIX}=$CC_BIN"
  export "AR_${ENV_SUFFIX}=$TC/bin/llvm-ar"
  export "CARGO_TARGET_${CARGO_ENV}_LINKER=$CC_BIN"
  # rquickjs-sys generates Android bindings at build time; it needs the NDK sysroot.
  export "BINDGEN_EXTRA_CLANG_ARGS_${ENV_SUFFIX}=--target=${TRIPLE}${API} --sysroot=$TC/sysroot"
  export LIBCLANG_PATH="${LIBCLANG_PATH:-/usr/lib}"

  (cd "$ROOT/third_party/apolline-android" && cargo build --locked --release --lib --target "$TRIPLE")
  SRC="$CARGO_TARGET_DIR/$TRIPLE/release/libapolline_android.so"
  DEST="$ROOT/app/src/main/jniLibs/$ABI/libapolline_android.so"
  mkdir -p "$(dirname "$DEST")"
  cp "$SRC" "$DEST"
  echo "Installed $DEST ($(stat -c%s "$DEST") bytes)"
done
