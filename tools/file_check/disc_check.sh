#!/bin/sh
# Check Game Files on real discs, with the app's own disc reader (runtime/disc) built for the PC. Windows, Git Bash.
#   JAVA_HOME=<JDK 17 or later with include/> LLVM_MINGW=<llvm-mingw> ZSTD=<libzstd.a> ZSTD_H=<zstd/lib> \
#   sh tools/file_check/disc_check.sh IMAGE-or-FOLDER [id@version PATCH-FOLDER]
set -e
here=$(cygpath -m "$(cd "$(dirname "$0")/../.." && pwd)")
out=$here/build/disccheck
mkdir -p "$out/classes"
if [ ! -f "$out/basara_disc.dll" ] || [ "$here/tools/file_check/host/disc_host.cpp" -nt "$out/basara_disc.dll" ] \
        || [ "$here/runtime/disc/disc_extract.cpp" -nt "$out/basara_disc.dll" ]; then
    "$LLVM_MINGW/bin/clang++.exe" -std=c++20 -O2 -fexceptions -shared -static -I"$ZSTD_H" -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/win32" \
        -I"$here/runtime/disc" "$here/tools/file_check/host/disc_host.cpp" "$here/runtime/disc/disc_extract.cpp" "$ZSTD" -o "$out/basara_disc.dll"
fi
"$JAVA_HOME/bin/javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here/tools/file_check/DiscCheck.java"
MSYS_NO_PATHCONV=1 "$JAVA_HOME/bin/java" -Xmx${HEAP:-512m} -Dfile.encoding=UTF-8 -Djava.library.path="$out" -cp "$out/classes" \
    io.github.dezer04.sb3utage.DiscCheck "${SUMS:-$here/app/src/main/assets/file_sums.bin}" "$@"
