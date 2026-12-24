#!/usr/bin/env bash
# Builds libstyled.so (what the app calls, see StyledNative.kt) for each ABI.
#   NDK=/path/to/android-ndk  LIBASS=/path/to/unpacked/ass-kt.aar  ./build.sh  <out jniLibs dir>
#
# libass itself comes from Maven Central when the app is built (unpackLibass in app/build.gradle.kts); it has to be the same version
# as here. Its headers (ass/ass.h, ass/ass_types.h) are expected in $LIBASS/include.
# On a computer: see test/try.c.
set -euo pipefail
OUT=${1:?output jniLibs dir}
HERE=$(cd "$(dirname "$0")" && pwd)
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
for abi in arm64-v8a armeabi-v7a; do
  case $abi in
    arm64-v8a) target=aarch64-linux-android28 ;;
    armeabi-v7a) target=armv7a-linux-androideabi28 ;;
  esac
  mkdir -p "$OUT/$abi"
  "$TC/clang" --target=$target -O3 -Wall -Wextra -fPIC -shared -fvisibility=hidden -fstack-protector-strong -D_FORTIFY_SOURCE=2 \
    -Wl,-z,max-page-size=16384 -Wl,-z,relro -Wl,-z,now -Wl,--no-undefined -Wl,-soname,libstyled.so \
    -I"$LIBASS/include" -o "$OUT/$abi/libstyled.so" "$HERE/styled.c" "$HERE/jni.c" \
    -L"$LIBASS/jni/$abi" -lass -ljnigraphics
  "$TC/llvm-strip" "$OUT/$abi/libstyled.so"
done
