#!/usr/bin/env bash
# Rebuild src/test/resources/libjnitest.so (arm64) and src/test/resources/libjnitest32.so (arm32)
# from fixtures/jnitest.S and fixtures/jnitest32.S. Prefers the GNU binutils (aarch64-linux-gnu-*,
# arm-linux-gnueabi-*); falls back to the NDK's clang when they are not on PATH (set NDK to your
# toolchain dir, e.g. $ANDROID_SDK/ndk/<v>/toolchains/llvm/prebuilt/linux-x86_64/bin).
set -eu
HERE="$(cd "$(dirname "$0")/.." && pwd)"
T="$(mktemp -d)"
trap 'rm -rf "$T"' EXIT
as64() { aarch64-linux-gnu-as -o "$T/jnitest.o" "$HERE/fixtures/jnitest.S"; ld64() { aarch64-linux-gnu-ld -shared --hash-style=both -z noexecstack -soname libjnitest.so -o "$HERE/src/test/resources/libjnitest.so" "$T/jnitest.o"; }; ld64; }
as32() { arm-linux-gnueabi-as -mcpu=cortex-a8 -o "$T/jnitest32.o" "$HERE/fixtures/jnitest32.S"; arm-linux-gnueabi-ld -shared --hash-style=both -z noexecstack -soname libjnitest32.so -o "$HERE/src/test/resources/libjnitest32.so" "$T/jnitest32.o"; }
if [ -x "${NDK:-/nonexistent}/clang" ]; then
  "$NDK/clang" -target aarch64-linux-android29 -c "$HERE/fixtures/jnitest.S" -o "$T/jnitest.o"
  "$NDK/ld.lld" -shared --hash-style=both -z noexecstack -soname libjnitest.so -o "$HERE/src/test/resources/libjnitest.so" "$T/jnitest.o"
  "$NDK/clang" -target armv7a-linux-androideabi23 -c "$HERE/fixtures/jnitest32.S" -o "$T/jnitest32.o"
  "$NDK/ld.lld" -shared --hash-style=both -z noexecstack -soname libjnitest32.so -o "$HERE/src/test/resources/libjnitest32.so" "$T/jnitest32.o"
  echo "used the NDK toolchain at $NDK"
else
  as64; as32
fi
# the field and buffer fixture is C, and the NDK's clang is the only toolchain it is built with
if [ -x "${NDK:-/nonexistent}/clang" ]; then
  "$NDK/clang" -target aarch64-linux-android29 -shared -fPIC -O1 -Wl,-soname,libjnifields.so -Wl,-z,noexecstack -o "$HERE/src/test/resources/libjnifields.so" "$HERE/fixtures/jnifields.c"
  echo "built $HERE/src/test/resources/libjnifields.so ($(wc -c < "$HERE/src/test/resources/libjnifields.so") bytes)"
fi
echo "built $HERE/src/test/resources/libjnitest.so ($(wc -c < "$HERE/src/test/resources/libjnitest.so") bytes)"
echo "built $HERE/src/test/resources/libjnitest32.so ($(wc -c < "$HERE/src/test/resources/libjnitest32.so") bytes)"
