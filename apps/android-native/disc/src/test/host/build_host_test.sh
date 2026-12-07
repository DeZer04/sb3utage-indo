#!/bin/sh
# Builds disc_host_test.exe (the copied disc reader + zstd, for the PC) with the llvm-mingw of U3Wii-Android:
#   sh apps/android-native/disc/src/test/host/build_host_test.sh [out dir]
# then: disc_host_test.exe <image> files/nativeWii/rom > list.tsv; node compare_extracted.mjs list.tsv <extracted DATA>
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
CPP="$HERE/../../main/cpp"
OUT=${1:-$HERE/../../../build/host}
TC=${LLVM_MINGW:-F:/basara_work/U3Wii-Android/third_party/llvm-mingw}
mkdir -p "$OUT/obj"
for c in "$CPP"/zstd/common/*.c "$CPP"/zstd/decompress/*.c; do
  "$TC/bin/x86_64-w64-mingw32-clang" -O2 -DZSTD_DISABLE_ASM=1 -I"$CPP/zstd" -c "$c" -o "$OUT/obj/$(basename "$c" .c).o"
done
"$TC/bin/x86_64-w64-mingw32-clang++" -std=c++20 -O2 -fexceptions -I"$CPP" -I"$CPP/zstd" "$HERE/disc_host_test.cpp" "$OUT"/obj/*.o -static -o "$OUT/disc_host_test.exe"
echo "built $OUT/disc_host_test.exe"
