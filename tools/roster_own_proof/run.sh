#!/bin/sh
# run.sh <worktree> <main.dol> <work folder> [key] [number] [an existing roster_h.bin]: the offline tests of an extra character
# (key "azai/azai", number = the general he is built on). Exit code 0 = all right; otherwise one line "FAIL ..." for each failure.
#   proof     his record and the general's: every place that asks, against main.dol's own code, with a guard for foreign writes
#   together  the two save files: ended at every step, disk full, old files, 300 rounds
#   bounds    the whole of utage_roster.cpp with every number from the game, 0..255, 0xFFFF, 0xFFFFFFFF
#   item      his own item: the game's code for shop, stock, wearing and status against the copies in utage_roster_item.inc, call by call,
#             in a co-op session and without; MOVESET=<a moveset.toml with [item]> takes its values along
#   starts    four words of a move file, frame by frame: a mode that is on from the start (from_start), one that a hit ends (end_hurt), a level
#             that fills at once (up_full), a hit that takes it (reset_hurt); without them and in a room nothing changes; the saved state's
#             shape stays 1.0.9's
#   archives  with ROM=<the disc's nativeWii/rom> ROSTER=<roster.toml of a run>: whose names each archive of the disc has inside, for every
#             character as player 1, player 2, beside his general, and without an extra character
#   given     a character made in Mod Studio beside his general: each gets his own look, in every order; a converted one: nothing changes.
#             With GIVEN="<folder the applier wrote>=<key> .." and ROM also with real packages. OLDTREE=<a worktree from before
#             utage_roster_given.inc>: the answers for converted characters and in a session with an older app must be the same there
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
sh "$HERE/bounds.sh" "$W" item || exit 2
sh "$HERE/bounds.sh" "$W" given || exit 2
sh "$HERE/bounds.sh" "$W" starts || exit 2
BAD=0
./proof.exe "$DOL" 20000 "$KEY" "$NUMBER" > proof.txt 2>&1 || { BAD=1; echo "proof: failed"; }
./together.exe tg 300 $OLD > together.txt 2>&1 || { BAD=1; echo "together: failed"; }
./bounds.exe "$DOL" "$KEY" "$NUMBER" > bounds.txt 2> /dev/null || { BAD=1; echo "bounds: failed"; }
./item.exe "$DOL" "$KEY" "$NUMBER" "${MOVESET:-}" 100 > item.txt 2>&1 || { BAD=1; echo "item: failed"; }
./starts.exe "$DOL" ${MOVESET:-} > starts.txt 2>&1 || { BAD=1; echo "starts: failed"; }
if [ -n "${ROM:-}" ] && [ -n "${ROSTER:-}" ]; then
  python -I "$HERE/arcnames.py" "$ROM" --list > arcs.txt
  ./bounds.exe "$DOL" --archives arcs.txt "$ROSTER" > archives.txt 2>&1 || { BAD=1; echo "archives: failed"; }
else echo "not run: ROM and ROSTER are not given" > archives.txt; fi
python -I "$HERE/given.py" given_made.txt --made > /dev/null; LISTS=given_made
if [ -n "${ROM:-}" ]; then for g in ${GIVEN:-}; do k=${g##*=}; l=given_${k##*/}; python -I "$HERE/given.py" $l.txt "$ROM" "${g%=*}" "$k" > /dev/null && LISTS="$LISTS $l"; done; fi
[ -z "${OLDTREE:-}" ] || { mkdir -p old && (cd old && python -I "$HERE/gen.py" "$OLDTREE" && NEWTREE=$W sh "$HERE/bounds.sh" "$OLDTREE" given); } || exit 2
for l in $LISTS; do
  ./given.exe "$DOL" $l.txt $l.answers $l.state > $l.out 2>&1 || { BAD=1; echo "given: failed for $l"; }
  cat $l.out
  [ -n "${OLDTREE:-}" ] || continue
  ./old/given.exe "$DOL" $l.txt $l.before > /dev/null 2>&1
  only=^session; grep -q "nothing is changed" $l.out && only=.
  grep "$only" $l.answers > a.txt; grep "$only" $l.before | cmp -s - a.txt || { BAD=1; echo "FAIL: $l: other answers than before the change"; }
done > given.txt 2>&1
BASARA_ROSTER_GIVE_NAMES=0 ./given.exe "$DOL" given_made.txt off.answers > off.txt 2>&1 && { BAD=1; echo "FAIL: given: it doesn't notice that nothing is renamed" >> given.txt; }
grep -h "FAIL" proof.txt together.txt bounds.txt item.txt starts.txt archives.txt given.txt
tail -qn 1 proof.txt together.txt bounds.txt item.txt starts.txt archives.txt given.txt
exit $BAD
