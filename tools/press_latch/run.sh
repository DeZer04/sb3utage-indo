#!/bin/sh
# run.sh <worktree> <work folder> <SDL include folder> <SDL import library or .dll>: the press latch offline, built for this PC.
# CXX: a clang++ (or g++). About a minute and a half; SDL's .dll has to be found beside the work folder's programs.
set -u
W=$1; OUT=$2; INC=$3; LIB=$4; CXX=${CXX:?a C++20 compiler for this PC}
mkdir -p "$OUT" && cd "$OUT" || exit 2
BAD=0
"$CXX" -std=gnu++20 -O1 -Wall -Wextra -static -I"$W/runtime/include" "$W/tools/press_latch/rule_test.cpp" -o rule_test.exe || exit 2
./rule_test.exe || BAD=1
"$CXX" -std=gnu++20 -O1 -Wall -Wextra -static -I"$W/runtime/include" -I"$W/runtime/src" -I"$INC" "$W/tools/press_latch/sdl_test.cpp" \
  "$W/runtime/src/press_latch.cpp" "$LIB" -o sdl_test.exe || exit 2
./sdl_test.exe on || BAD=1
BASARA_PRESS_LATCH=0 ./sdl_test.exe off || BAD=1
[ $BAD = 0 ] && echo "press latch: all right" || echo "press latch: WRONG"
exit $BAD
