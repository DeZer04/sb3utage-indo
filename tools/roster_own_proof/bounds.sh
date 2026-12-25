#!/bin/sh
# bounds.sh <worktree>: compiles bounds.cpp into bounds.exe in the current folder (gen.py's pieces must be there). What the test doesn't
# reach (pictures, sound, windows) stays unresolved on purpose: a call into it is a failure of the test, with its place.
W=$1; CXX=${CXX:?clang++ of llvm-mingw for x86_64}
DEPS=${DEPS:?}  # a tree with third_party/deps and generated/win-build
rm -f bounds.exe
$CXX -c -std=gnu++20 -O0 -gline-tables-only -w -march=x86-64-v3 -D_LIBCPP_HARDENING_MODE=_LIBCPP_HARDENING_MODE_EXTENSIVE -fsanitize=bounds -fsanitize-trap=bounds \
    -include cstdlib -DAURORA -DAURORA_ENABLE_GX -DCRYPTOPP_DISABLE_ASM -DCRYPTOPP_NO_GLOBAL_BYTE -DIMGUI_ENABLE_FREETYPE '-DIMGUI_USER_CONFIG="aurora/imgui_config.h"' \
    -DNOMINMAX -DSDL_MAIN_HANDLED -DTARGET_PC -DWEBGPU_DAWN -I. -I"$W/runtime/include" -I"$W/runtime/src" -I"$W/runtime/src/hle" -I"$W" -I"$W/aurora/include" -I"$W/aurora/lib" \
    -I"$W/runtime/third_party/pugixml" -I"$DEPS/third_party/deps/fmt/include" -I"$DEPS/generated/win-build/_deps/sdl-build/include-revision" -I"$DEPS/third_party/deps/SDL/include" \
    -I"$DEPS/third_party/deps/xxhash" -I"$DEPS/third_party/deps/imgui" -isystem "$W/runtime/third_party/toml11" -isystem "$W/runtime/third_party" "$W/tools/roster_own_proof/bounds.cpp" -o bounds.o || exit 1
$CXX -static bounds.o -o bounds.exe -Wl,-Xlink=-force:unresolved -lole32 -luuid -lshell32 2>/dev/null; [ -f bounds.exe ]
