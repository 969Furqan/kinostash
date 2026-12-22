#!/usr/bin/env bash
# Builds libstremionode.so (the launcher) for each ABI.
#   NDK=/path/to/android-ndk  NODE_LIBS=/path/to/nodejs-mobile/bin  ./build.sh  <out jniLibs dir>
#
# libc++_shared.so is libnode.so's, not the launcher's, but it's linked here as well: the launcher is
# the one that looks in its own folder ($ORIGIN). LD_LIBRARY_PATH alone isn't enough where the ARM code
# is translated (emulators, Chromebooks): it isn't passed on to the translated program.
set -euo pipefail
OUT=${1:?output jniLibs dir}
TC=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
for abi in arm64-v8a armeabi-v7a; do
  case $abi in
    arm64-v8a) target=aarch64-linux-android24 ;;
    armeabi-v7a) target=armv7a-linux-androideabi24 ;;
  esac
  mkdir -p "$OUT/$abi"
  "$TC/clang" --target=$target -O2 -fPIE -pie \
    -Wl,-z,max-page-size=16384 -Wl,-rpath,'$ORIGIN' \
    -o "$OUT/$abi/libstremionode.so" "$(dirname "$0")/launcher.c" \
    -L"$NODE_LIBS/$abi" -lnode -Wl,--no-as-needed -lc++_shared
  "$TC/llvm-strip" "$OUT/$abi/libstremionode.so"
done
