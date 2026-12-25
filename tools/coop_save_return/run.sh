#!/bin/sh
# run.sh <worktree> <work folder> [another netplay_start.cpp]: the offline test of the host's save after a co-op session.
# Built with the NDK for x86_64 Linux (Android's own C++ library) and run in WSL (DISTRO), then a short round on Windows.
# QUICK=1: without closing the app a second time in the start that follows (a minute instead of about eight).
# With another netplay_start.cpp (an older one) the test must find what was wrong with it.
set -u
W=$1; OUT=$2; FILE=${3:-$1/runtime/src/netplay/netplay_start.cpp}
NDK=${NDK:?the folder of the Android NDK}
WIN=${WIN:?clang++ of llvm-mingw for x86_64}
DISTRO=${DISTRO:?the name of a WSL distribution}
HERE=$W/tools/coop_save_return
mkdir -p "$OUT/win" && cd "$OUT" || exit 2
python -I "$HERE/gen.py" "$W" || exit 2
FLAGS="-std=gnu++20 -O2 -w -static -I. -I$HERE/stub -I$W/runtime/include -I$W/runtime/src -I$W/runtime/src/netplay"
"$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe" --target=x86_64-linux-android28 $FLAGS "$HERE/coop_save_return.cpp" "$FILE" -o coop_save_return || exit 2
"$WIN" $FLAGS "$HERE/coop_save_return.cpp" "$FILE" -o win/coop_save_return.exe || exit 2
BAD=0
MSYS_NO_PATHCONV=1 wsl.exe -d "$DISTRO" -u root -e sh -c 'd=$(mktemp -d /dev/shm/coop.XXXXXX) || exit 2; mkdir "$d/small"; mount -t tmpfs -o size=1200k tmpfs "$d/small" || exit 2
  cp ./coop_save_return "$d/t"; chmod +x "$d/t"; "$d/t" "$d/small" disk; a=$?; umount "$d/small"; "$d/t" "$d" $1; b=$?; rm -rf -- "${d:?}"; [ $a$b = 00 ]' test "${QUICK:-0}" > linux.txt 2> linux_err.txt || BAD=1
./win/coop_save_return.exe win/run > windows.txt 2>&1 || BAD=1
cat linux.txt; echo "Windows: $(grep -h WRONG windows.txt | head -5; tail -n 1 windows.txt)"
exit $BAD
