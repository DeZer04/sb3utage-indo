#!/bin/sh
# run.sh <worktree> <work folder>: the lost sound output offline, in WSL (DISTRO) with its clang++ and ThreadSanitizer.
# SDL: SDL's include folder; NDK: the Android NDK (for the AAudio header).
set -u
W=$1; OUT=$2
mkdir -p "$OUT/inc/aaudio" && cd "$OUT" || exit 2
cp "${NDK:?the folder of the Android NDK}"/toolchains/llvm/prebuilt/windows-x86_64/sysroot/usr/include/aaudio/AAudio.h inc/aaudio/ || exit 2
cp -r "$W/runtime/include" "$W/runtime/src/audio_backend.cpp" "$W/runtime/src/audio_stretcher.cpp" "$W/tools/audio_reconnect" . || exit 2
cp -r "${SDL:?SDL include folder}/SDL3" inc/ || exit 2
MSYS_NO_PATHCONV=1 wsl.exe -d "${DISTRO:?the name of a WSL distribution}" -e sh -c '
  D=$(mktemp -d /tmp/audio.XXXXXX) && cp -r . "$D" && cd "$D" || exit 2
  F="-std=gnu++20 -g -O1 -w -D__ANDROID__ -D__INTRODUCED_IN(x)= -D__BEGIN_DECLS=extern\"C\"{ -D__END_DECLS=} -Iaudio_reconnect/stub -Iinclude -Iinc"
  clang++ $F -fsanitize=thread audio_reconnect/test.cpp audio_backend.cpp audio_stretcher.cpp -lpthread -o test || exit 2
  TSAN_OPTIONS=handle_abort=1 timeout -s ABRT 90 ./test; a=$?
  BASARA_AUDIO_RECONNECT=0 timeout 60 ./test old; b=$?
  cd / && rm -rf "$D"; [ $a = 0 ] && [ $b = 0 ]'
