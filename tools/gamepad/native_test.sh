#!/bin/sh
# The native half of the gamepad rules: whose port is whose (pad_order.hpp) and the mappings (pad_automap.h). CXX: a C++20 compiler
# for this machine (llvm-mingw's clang++ on Windows). Works in build/gamepadtest, which git ignores.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
out=$here/build/gamepadtest
mkdir -p "$out"
for test in pad_order_test pad_automap_test; do
    "${CXX:?a C++ compiler for this machine}" -std=c++20 -O1 -Wall -Wextra -static -I"$here/aurora/lib" -I"$here/runtime/include" \
        "$here/tools/gamepad/$test.cpp" -o "$out/$test.exe"
    "$out/$test.exe"
done
