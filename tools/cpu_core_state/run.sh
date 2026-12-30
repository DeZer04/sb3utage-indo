#!/bin/sh
# run.sh <worktree> <work folder> [another cpu_boost.cpp]: the core placement on a pretended phone (phone.cpp).
# Built with the NDK for x86_64 Linux and run in WSL (DISTRO). With an older cpu_boost.cpp the expected lines are missing.
set -u
W=$1; OUT=$2; FILE=${3:-$1/runtime/src/cpu_boost.cpp}
NDK=${NDK:?the folder of the Android NDK}
DISTRO=${DISTRO:?the name of a WSL distribution}
mkdir -p "$OUT" && cd "$OUT" || exit 2
WRAP=""; for f in fopen sched_getcpu sched_setaffinity sched_getaffinity clock_gettime; do WRAP="$WRAP -Wl,--wrap=$f"; done
"$NDK/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe" --target=x86_64-linux-android28 -std=gnu++20 -O2 -Wall -Wextra \
  -Wno-unused-parameter -static -I"$W/tools/coop_save_return/stub" -I"$W/runtime/include" $WRAP \
  "$W/tools/cpu_core_state/phone.cpp" "$FILE" -ldl -o phone || exit 2
BAD=0
one() {  # <case> <environment> <lines wanted, one a pattern>...
  c=$1; e=$2; shift 2
  MSYS_NO_PATHCONV=1 wsl.exe -d "$DISTRO" -e sh -c 'cp ./phone /dev/shm/phone.$$ && chmod +x /dev/shm/phone.$$ && env $2 /dev/shm/phone.$$ $1; rm -f /dev/shm/phone.$$' test "$c" "$e" > "$c.txt" 2>&1
  for p in "$@"; do
    case $p in
      !*) if grep -q -e "${p#!}" "$c.txt"; then echo "WRONG $c: there is '${p#!}'"; BAD=1; fi;;
      *) if ! grep -q -e "$p" "$c.txt"; then echo "WRONG $c: no '$p'"; BAD=1; fi;;
    esac
  done
}
START='cores at the start: allowed 7 of 0-7'
LITTLE='cores only the little ones left to the app: allowed 0-3 of 0-7 (group /top-app, online 0-7), 0/0/1[0-9] frames'
one logic A=1 'logic done' '!WRONG'
one f4 A=1 "$START" "$LITTLE" 'cores normal, after 6[0-9] s only the little ones left to the app: allowed 7 of' 'core at the end: 7' '!the phone closed' '!affinity was reset'
one forgets A=1 "$LITTLE" 'cores normal, after 6[0-9] s only' 'core at the end: 7'
one pin0 BASARA_CPU_PIN=0 'cores at the start: allowed 0-7' "$LITTLE" 'not pinned' 'cores normal, after 6[0-9] s only'
one off BASARA_CPU_BOOST=0 "$LITTLE" 'cores normal, after 6[0-9] s only'
one prime A=1 'the phone closed the fastest cores' 'cores fastest closed' 'core in the fall: 6' 'core at the end: 7' 'cores normal, after' '!little ones'
one silent A=1 'cores on the little ones although others are allowed' 'core at the end: 7'
one slowed A=1 'cores slowed down: allowed 7 .*, 7 1305/1305/3187' 'cores normal, after [56][0-9] s slowed down'
one cut6 A=1 'cores fastest closed: allowed 4-6' 'core in the fall: 6' 'core at the end: 7' '!affinity was reset'
one away A=1 '!little ones' '!cores normal' 'core at the end: 7'
BEGIN='little cores: at most 30 fps and 80% of the resolution'
for c in prime silent slowed cut6 away; do one $c A=1 'hold in this case' '!little cores:' '!WRONG'; done
one f4 A=1 "$BEGIN" 'little cores: over after 11[0-9] s' 'little cores: over after 1[67][0-9] s' '!WRONG'
one pin0 BASARA_CPU_PIN=0 "$BEGIN" '!WRONG'
one off BASARA_CPU_BOOST=0 "$BEGIN" '!WRONG'
one longpause A=1 "$BEGIN" 'little cores: over after 3[0-9][0-9] s' '!WRONG'
one shortpause A=1 "$BEGIN" 'little cores: over after 7[0-9] s' '!WRONG'
one noframes A=1 "$BEGIN" '!WRONG'
one stays A=1 "$BEGIN" 'little cores: over after 2[0-9][0-9] s' '!WRONG'
one light A=1 'cores only the little ones left to the app' '!little cores:' '!WRONG'
one session A=1 "$LITTLE" '!little cores:' '!WRONG'
one leftalone BASARA_LITTLE_CORES=0 'left alone' '!at most 30 fps' '!WRONG'
one test BASARA_LITTLE_CORES=20:30 'a test, from second 20 for 30 s' "$BEGIN" 'little cores: over after 9[0-9] s' '!WRONG'
grep -h 'little cores:' f4.txt
grep -h 'cores ' f4.txt prime.txt slowed.txt
[ $BAD = 0 ] && echo "core placement: all as expected" || echo "core placement: WRONG"
exit $BAD
