#!/bin/sh
# Builds runtime/tests/disc_read_bench.cpp (Windows, llvm-mingw) with this checkout's runtime/disc and zstd's
# decoder (no assembly, as on the phone).
#   tools/b-disc-bench.sh OUT.exe [THIRD_PARTY]
# THIRD_PARTY: the folder holding llvm-mingw and deps/zstd (default: this checkout's, else the main one's).
# DISC_DIR=folder: build with that folder's disc_extract.cpp/.h instead (an older reader, for before/after).
set -e
repo=$(cd "$(dirname "$0")/.." && pwd)
out=${1:?usage: b-disc-bench.sh OUT.exe [THIRD_PARTY]}
tp=${2:-$repo/third_party}
[ -d "$tp/llvm-mingw" ] || tp=/f/basara_work/U3Wii-Android/third_party
cxx="$tp/llvm-mingw/bin/clang++.exe"
cc="$tp/llvm-mingw/bin/clang.exe"
zstd="$tp/deps/zstd/lib"
objs=$(dirname "$out")/zstd_obj
mkdir -p "$objs"
set --
for source in common/debug.c common/entropy_common.c common/error_private.c common/fse_decompress.c common/xxhash.c \
              common/zstd_common.c decompress/huf_decompress.c decompress/zstd_ddict.c decompress/zstd_decompress.c \
              decompress/zstd_decompress_block.c; do
    object="$objs/$(basename "$source" .c).o"
    [ -f "$object" ] || "$cc" -c -O2 -DZSTD_DISABLE_ASM=1 -DZSTD_LEGACY_SUPPORT=0 -I"$zstd" -I"$zstd/common" \
        "$zstd/$source" -o "$object"
    set -- "$@" "$object"
done
disc=${DISC_DIR:-$repo/runtime/disc}
"$cxx" -std=c++20 -O2 -static -I"$zstd" -I"$disc" "$repo/runtime/tests/disc_read_bench.cpp" "$disc/disc_extract.cpp" \
    "$@" -o "$out"
echo "built $out"
