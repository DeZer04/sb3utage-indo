#!/bin/sh
# lines.sh <worktree> <work folder>: the render lines while the game eases off for the little cores (lines.cpp).
# AURORA: a full aurora folder; DEPS: the folder with fmt and SDL (third_party/deps); SDL_REV: SDL's include-revision.
set -u
W=$1; OUT=$2
NDK=${NDK:?the folder of the Android NDK}
DISTRO=${DISTRO:?the name of a WSL distribution}
T=${THIRD_PARTY:-$W/runtime/third_party}
mkdir -p "$OUT" && cd "$OUT" || exit 2
"$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe" --target=x86_64-linux-android29 -std=gnu++20 -O2 -w -static -include cstdlib \
  -DAURORA -DAURORA_ENABLE_GX -DSDL_MAIN_HANDLED -DWEBGPU_DAWN -DTARGET_PC -Wl,--wrap=clock_gettime -I"$W/tools/cpu_core_state/stub" \
  -I"$W/runtime/include" -I"$W/runtime/src" -I"${AURORA:?a full aurora folder}/include" -I"$AURORA/lib" -I"${DEPS:?third_party/deps}/fmt/include" \
  -I"$DEPS/SDL/include" -I"${SDL_REV:?SDL include-revision}" -isystem "$T/toml11" -isystem "$T" \
  "$W/tools/cpu_core_state/lines.cpp" "$W/runtime/src/display_settings.cpp" -ldl -o lines || exit 2
MSYS_NO_PATHCONV=1 wsl.exe -d "$DISTRO" -e sh -c 'cp ./lines /dev/shm/lines.$$ && chmod +x /dev/shm/lines.$$ && BASARA_SURFACE_FPS=0 /dev/shm/lines.$$; r=$?; rm -f /dev/shm/lines.$$; exit $r'
