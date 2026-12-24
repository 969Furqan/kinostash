#!/bin/bash
# Builds FFmpeg's decoders for what phones have none for, and the way to them from Kotlin (decoders.c), as one library:
#   NDK=<android-ndk-r27c> decoders/build.sh app/src/phone/jniLibs              for the phone
#   NDK=<android-ndk-r27c> SOUND=1 decoders/build.sh tv/src/main/jniLibs        for the TV: only the sound (TVs can decode every picture a film may come with)
#   WINDOWS=1 decoders/build.sh desktop/resources/windows-x64                  for Windows (decoders.dll, with mingw-w64): only for the small pictures over the seek bar, VLC does the rest
#   HOST=1 decoders/build.sh <folder>       the same for this machine (libdecoders-host.so), for the tests; CHECKED=1: with checks for mistakes in memory
# FFmpeg is under the LGPL 2.1 or later (nothing in it that needs the GPL is built), see THIRD_PARTY_NOTICES.md.
set -e
V=8.1.4; SHA=8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac
here=$(cd "$(dirname "$0")" && pwd); out=$(mkdir -p "$1" && cd "$1" && pwd); work=${WORK:-$here/build}; mkdir -p "$work"; cd "$work"
[ -f ffmpeg-$V.tar.xz ] || curl -fsSLo ffmpeg-$V.tar.xz https://ffmpeg.org/releases/ffmpeg-$V.tar.xz
echo "$SHA  ffmpeg-$V.tar.xz" | sha256sum -c --quiet
[ -d ffmpeg-$V ] || tar -xJf ffmpeg-$V.tar.xz
JOBS=${JOBS:-$(nproc)}
WANTED="ac3,eac3,dca,truehd,mp2,alac"; [ -n "$SOUND" ] || WANTED="$WANTED,h264,hevc,mpeg4,mpeg2video,vc1"
[ -n "$WINDOWS" ] && WANTED="h264,hevc,mpeg4,mpeg2video"

build() { # <name> <cc> <prefix of ar and the others> <configure's options> <options of the compiler>
    local dir="$work/$1${SOUND:+-sound}"; mkdir -p "$dir"; cd "$dir"
    [ -f config.h ] || ../ffmpeg-$V/configure --cc="$2" --ar="$3ar" --nm="$3nm" --ranlib="$3ranlib" --strip="$3strip" $4 \
        --disable-everything --disable-autodetect --disable-programs --disable-doc --disable-avdevice --disable-avformat --disable-avfilter --disable-swscale --disable-swresample --disable-network --disable-debug \
        --enable-pic --enable-static --disable-shared --enable-decoder="$WANTED" --extra-cflags="-fvisibility=hidden -ffunction-sections -fdata-sections $5" --extra-ldflags="$6" > configure.out || { tail -20 configure.out ffbuild/config.log; exit 1; }
    grep -q "^License: LGPL" configure.out
    make -s -j$JOBS libavcodec/libavcodec.a libavutil/libavutil.a
}

if [ -n "$HOST" ]; then
    flags=""; [ -n "$CHECKED" ] && flags="-fsanitize=address,undefined -fno-omit-frame-pointer -g"
    build "host${CHECKED:+-checked}" gcc "" "$([ -n "$CHECKED" ] && echo --disable-asm)" "$flags" "$flags"
    J=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}
    gcc -O2 $flags -Wall -fPIC -shared -I. -I../ffmpeg-$V -I"$J/include" -I"$J/include/linux" "$here/decoders.c" -o "$out/libdecoders-host${CHECKED:+-checked}.so" -Wl,--gc-sections -Wl,-Bsymbolic libavcodec/libavcodec.a libavutil/libavutil.a -lm -lpthread
    ls -la "$out"/libdecoders-host*.so; exit
fi

if [ -n "$WINDOWS" ]; then
    cc=x86_64-w64-mingw32-gcc-posix
    build windows $cc x86_64-w64-mingw32- "--target-os=mingw32 --arch=x86_64 --enable-cross-compile --enable-w32threads --disable-pthreads --disable-x86asm --enable-small" ""
    # Java's own headers, but for how Windows says things.
    J=${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}; mkdir -p java; cp "$J/include/jni.h" java/
    printf '#ifndef _JAVASOFT_JNI_MD_H_\n#define _JAVASOFT_JNI_MD_H_\n#define JNIEXPORT __declspec(dllexport)\n#define JNIIMPORT __declspec(dllimport)\n#define JNICALL __stdcall\ntypedef long jint;\ntypedef __int64 jlong;\ntypedef signed char jbyte;\n#endif\n' > java/jni_md.h
    $cc -O2 -Wall -shared -Ijava -I. -I../ffmpeg-$V "$here/decoders.c" -o "$out/decoders.dll" -Wl,--gc-sections -Wl,--kill-at -static -static-libgcc libavcodec/libavcodec.a libavutil/libavutil.a -lm -lbcrypt
    x86_64-w64-mingw32-strip "$out/decoders.dll"; ls -la "$out/decoders.dll"; exit
fi

T="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"
for abi in ${ABIS:-arm64-v8a armeabi-v7a}; do
    case $abi in
        arm64-v8a) cc="$T/aarch64-linux-android28-clang"; how="--arch=aarch64 --cpu=armv8-a"; own="" ;;
        armeabi-v7a) cc="$T/armv7a-linux-androideabi28-clang"; how="--arch=arm --cpu=armv7-a"; own="-mfpu=neon -mfloat-abi=softfp" ;;
    esac
    build $abi "$cc" "$T/llvm-" "--target-os=android --enable-cross-compile $how" "$own"
    mkdir -p "$out/$abi"
    "$cc" -O3 $own -Wall -fPIC -shared -fvisibility=hidden -I. -I../ffmpeg-$V "$here/decoders.c" -o "$out/$abi/libdecoders.so" -Wl,--gc-sections -Wl,-Bsymbolic -Wl,--exclude-libs,ALL -Wl,-z,max-page-size=16384 -Wl,-soname,libdecoders.so libavcodec/libavcodec.a libavutil/libavutil.a -lm
    "$T/llvm-strip" "$out/$abi/libdecoders.so"
    ls -la "$out/$abi/libdecoders.so"
done
