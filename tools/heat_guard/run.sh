#!/bin/sh
# run.sh <worktree> <work folder>: the heat guard offline, built for this PC. CXX: a clang++ of llvm-mingw.
set -u
W=$1; OUT=$2; CXX=${CXX:?a clang++ for this PC}
mkdir -p "$OUT/stub" && cd "$OUT" || exit 2
BAD=0
"$CXX" -std=gnu++20 -O1 -Wall -Wextra -static -I"$W/runtime/include" "$W/tools/heat_guard/rule_test.cpp" -o rule_test.exe || exit 2
./rule_test.exe || BAD=1
# the fps functions as they stand in basara_frameskip.cpp
awk '/^int (CapOf|ValidMode|ThermalMode|HeldMode)\(int /{p=1} p{print} p&&(/^}/||/^int CapOf.*}$/){p=0}' "$W/runtime/src/hle/basara_frameskip.cpp" > modes.inc
[ "$(grep -c '^int ' modes.inc)" = 4 ] || { echo "WRONG modes.inc: $(grep -c '^int ' modes.inc) functions of 4"; exit 2; }
"$CXX" -std=gnu++20 -O1 -w -static -include "$W/tools/heat_guard/fast_clock.h" -I. -I"$W/tools/cpu_core_state/stub" -I"$W/runtime/include" \
  -I"$W/runtime/src" -I"$W/aurora/include" -isystem "$W/runtime/third_party/toml11" -isystem "$W/runtime/third_party" \
  "$W/tools/heat_guard/run_test.cpp" "$W/runtime/src/heat_guard.cpp" -lole32 -luuid -o run_test.exe || exit 2
rm -f flag
one() { echo "-- $1"; c=$1; shift; env "$@" ./run_test.exe "$c" > "$c.txt" 2>&1 || BAD=1; cat "$c.txt"; }
one new BASARA_HEAT_FILE=flag
[ -s flag ] || { echo "WRONG: no file kept"; BAD=1; }
one known BASARA_HEAT_FILE=flag BASARA_GAME_MODE=performance
one off BASARA_HEAT_GUARD=0 BASARA_HEAT_FILE=flag
one test "BASARA_HEAT_TEST=0:43@120,20:43.6,40:44.3@60,60:45.2L,120:44,200:41@120"
one modes A=1
[ $BAD = 0 ] && echo "heat guard: all as expected" || echo "heat guard: WRONG"
exit $BAD
