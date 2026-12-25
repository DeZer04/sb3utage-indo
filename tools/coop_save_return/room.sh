#!/bin/sh
# room.sh <worktree> <work folder>: two players in a room, one of whom can't write the session (room.cpp), over 127.0.0.1 and through
# the relay (tools/netplay-relay, needs Go). Built with the NDK for x86_64 Linux and run in WSL (DISTRO); about two minutes.
set -u
W=$1; OUT=$2
NDK=${NDK:?the folder of the Android NDK}
XXHASH=${XXHASH:?the folder that holds xxhash.c}
RELAY=${RELAY:-$W/tools/netplay-relay}
DISTRO=${DISTRO:?the name of a WSL distribution}
HERE=$W/tools/coop_save_return
CL="$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin"
mkdir -p "$OUT" && cd "$OUT" || exit 2
TO="--target=x86_64-linux-android28 -O1 -w"
"$CL/clang.exe" $TO -c "$XXHASH/xxhash.c" -o xxhash.o || exit 2
for f in "$HERE/room.cpp" "$W"/runtime/src/netplay/netplay_lobby.cpp "$W"/runtime/src/netplay/netplay_session.cpp "$W"/runtime/src/netplay/netplay_start.cpp \
    "$W"/runtime/src/netplay/net_relay.cpp "$W"/runtime/src/netplay/net_socket.cpp "$W"/runtime/src/netplay/coop_lan.cpp; do
  "$CL/clang++.exe" $TO -std=gnu++20 -include cstdlib -I"$HERE/stub" -I"$W/runtime/include" -I"$W/runtime/src" -I"$W/runtime/src/netplay" -I"$XXHASH" -c "$f" -o "$(basename "$f" .cpp).o" || exit 2
done
"$CL/clang++.exe" $TO -static room.o netplay_lobby.o netplay_session.o netplay_start.o net_relay.o net_socket.o coop_lan.o xxhash.o -o room || exit 2
AT=$PWD; (cd "$RELAY" && GOOS=linux GOARCH=amd64 CGO_ENABLED=0 go build -o "$(cygpath -m "$AT")/relay" .) || exit 2
MSYS_NO_PATHCONV=1 wsl.exe -d "$DISTRO" -u root -e sh -c 'd=$(mktemp -d /dev/shm/room.XXXXXX) || exit 2; cp ./room "$d/room"; cp ./relay "$d/relay"; chmod +x "$d/room" "$d/relay"
  "$d/relay" -listen 127.0.0.1:52199 -create-per-min 100 -join-per-min 100 > relay.txt 2>&1 & r=$!
  "$d/room" "$d/l" > lan.txt 2> lan_err.txt & a=$!; "$d/room" "$d/r" 127.0.0.1:52199 > relayed.txt 2> relayed_err.txt; b=$?
  wait $a; a=$?; kill $r; rm -r -- "${d:?}"; [ $a$b = 00 ]'; BAD=$?
cat lan.txt relayed.txt
exit $BAD
