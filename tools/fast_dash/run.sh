#!/bin/sh
# run.sh <worktree> <work folder> [another cheats_extra.cpp]: the fast dash and the camera behind him (world.cpp).
# Built with the NDK for x86_64 Linux and run in WSL (DISTRO). With an older cheats_extra.cpp the camera stays behind.
set -u
W=$1; OUT=$2; FILE=${3:-$1/runtime/src/cheats_extra.cpp}
NDK=${NDK:?the folder of the Android NDK}
DISTRO=${DISTRO:?the name of a WSL distribution}
mkdir -p "$OUT" && cd "$OUT" || exit 2
"$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe" --target=x86_64-linux-android28 -std=gnu++20 -O2 -Wall -Wextra \
  -Wno-missing-designated-field-initializers -Wno-missing-field-initializers -static -I"$W/tools/fast_dash/stub" -I"$W/runtime/include" \
  "$W/tools/fast_dash/world.cpp" "$FILE" -o dash || exit 2
MSYS_NO_PATHCONV=1 wsl.exe -d "$DISTRO" -e sh -c 'cp ./dash /dev/shm/dash.$$ && chmod +x /dev/shm/dash.$$ && /dev/shm/dash.$$; r=$?; rm -f /dev/shm/dash.$$; exit $r'
