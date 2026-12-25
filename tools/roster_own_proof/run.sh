#!/bin/sh
# run.sh <worktree> <main.dol> <work folder> [key] [number] [an existing roster_h.bin]: the offline tests of an extra character
# (key "azai/azai", number = the general he is built on). Exit code 0 = all right; otherwise one line "FAIL ..." for each failure.
#   proof     his record and the general's: every place that asks, against main.dol's own code, with a guard for foreign writes
#   together  the two save files: ended at every step, disk full, old files, 300 rounds
#   bounds    the whole of utage_roster.cpp with every number from the game, 0..255, 0xFFFF, 0xFFFFFFFF
#   archives  with ROM=<the disc's nativeWii/rom> ROSTER=<roster.toml of a run>: whose names each archive of the disc has inside, for every
#             character as player 1, player 2, beside his general, and without an extra character
set -u
W=$1; DOL=$2; OUT=$3; KEY=${4:-azai/azai}; NUMBER=${5:-16}; OLD=${6:-}
CXX=${CXX:?clang++ of llvm-mingw for x86_64}
DEPS=${DEPS:?}  # a tree with third_party/deps and generated/win-build
HERE=$W/tools/roster_own_proof
mkdir -p "$OUT" && cd "$OUT" || exit 2
python -I "$HERE/gen.py" "$W" || exit 2
$CXX -std=gnu++20 -O2 -w -static -I. -I"$W/runtime/include" -I"$W/runtime/src/hle" -I"$DEPS/third_party/deps/xxhash" "$HERE/proof.cpp" -o proof.exe || exit 2
$CXX -std=gnu++20 -O1 -w -static -I. -I"$W/runtime/include" "$HERE/together.cpp" -o together.exe || exit 2
sh "$HERE/bounds.sh" "$W" || exit 2
BAD=0
./proof.exe "$DOL" 20000 "$KEY" "$NUMBER" > proof.txt 2>&1 || { BAD=1; echo "proof: failed"; }
./together.exe tg 300 $OLD > together.txt 2>&1 || { BAD=1; echo "together: failed"; }
./bounds.exe "$DOL" "$KEY" "$NUMBER" > bounds.txt 2> /dev/null || { BAD=1; echo "bounds: failed"; }
if [ -n "${ROM:-}" ] && [ -n "${ROSTER:-}" ]; then
  python -I "$HERE/arcnames.py" "$ROM" --list > arcs.txt
  ./bounds.exe "$DOL" --archives arcs.txt "$ROSTER" > archives.txt 2>&1 || { BAD=1; echo "archives: failed"; }
else echo "not run: ROM and ROSTER are not given" > archives.txt; fi
grep -h "FAIL" proof.txt together.txt bounds.txt archives.txt
tail -qn 1 proof.txt together.txt bounds.txt archives.txt
exit $BAD
