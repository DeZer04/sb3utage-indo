#!/bin/sh
# What the arrow keys and Enter of a keyboard mean (keyboard_menu.h). CXX: a C++20 compiler
# for this machine (llvm-mingw clang++ on Windows). Works in build/keyboardtest, which git ignores.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
out=$here/build/keyboardtest
mkdir -p "$out"
for test in keyboard_menu_test; do
    "${CXX:?a C++ compiler for this machine}" -std=c++20 -O1 -Wall -Wextra -static -I"$here/runtime/include" \
        "$here/tools/keyboard/$test.cpp" -o "$out/$test.exe"
    "$out/$test.exe"
done
