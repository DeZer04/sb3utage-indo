#!/bin/sh
# bounds.sh <worktree> [bounds | item | given | limits | starts]: compiles bounds.cpp (or item.cpp, given.cpp, limits.cpp, starts.cpp) into an .exe in the current folder (gen.py's pieces must be there).
# What the test doesn't reach (pictures, sound, windows) stays unresolved on purpose: a call into it is a failure of the test, with its place.
# NEWTREE: the test's source and the libraries come from there (an older tree has no given.cpp).
W=$1; N=${NEWTREE:-$W}; T=${2:-bounds}; O=-O0; [ $T = item ] && O=-O1; CXX=${CXX:?clang++ of llvm-mingw for x86_64}
DEPS=${DEPS:?}  # a tree with third_party/deps and generated/win-build
rm -f $T.exe
$CXX -c -std=gnu++20 $O -gline-tables-only -w -march=x86-64-v3 -D_LIBCPP_HARDENING_MODE=_LIBCPP_HARDENING_MODE_EXTENSIVE -fsanitize=bounds -fsanitize-trap=bounds \
    -include cstdlib -DAURORA -DAURORA_ENABLE_GX -DCRYPTOPP_DISABLE_ASM -DCRYPTOPP_NO_GLOBAL_BYTE -DIMGUI_ENABLE_FREETYPE '-DIMGUI_USER_CONFIG="aurora/imgui_config.h"' \
    -DNOMINMAX -DSDL_MAIN_HANDLED -DTARGET_PC -DWEBGPU_DAWN -I. -I"$W/runtime/include" -I"$W/runtime/src" -I"$W/runtime/src/hle" -I"$W" -I"$N/aurora/include" -I"$N/aurora/lib" \
    -I"$N/runtime/third_party/pugixml" -I"$DEPS/third_party/deps/fmt/include" -I"$DEPS/generated/win-build/_deps/sdl-build/include-revision" -I"$DEPS/third_party/deps/SDL/include" \
    -I"$DEPS/third_party/deps/xxhash" -I"$DEPS/third_party/deps/imgui" -isystem "$N/runtime/third_party/toml11" -isystem "$N/runtime/third_party" "$N/tools/roster_own_proof/$T.cpp" -o $T.o || exit 1
$CXX -static $T.o -o $T.exe -Wl,-Xlink=-force:unresolved -lole32 -luuid -lshell32 2>/dev/null; [ -f $T.exe ]
