#!/bin/sh
# LayerTest: when the app makes the mods' files anew, and what it logs. OrderTest: which orders count as one. PrepareReasonTest: what the player reads of it. Needs a JDK 17: JAVA_HOME, or javac on the PATH.
# Works in build/layertest, which git ignores.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/layertest
mkdir -p "$out/classes" "$out/tmp"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here/tools/sb3umod/LayerTest.java" "$here/tools/sb3umod/OrderTest.java" "$here/tools/sb3umod/PrepareReasonTest.java"
"${bin}java" -Djava.io.tmpdir="$out/tmp" -Dfile.encoding=UTF-8 -cp "$out/classes" io.github.dezer04.sb3utage.LayerTest
"${bin}java" -Djava.io.tmpdir="$out/tmp" -Dfile.encoding=UTF-8 -cp "$out/classes" io.github.dezer04.sb3utage.OrderTest "$@"
"${bin}java" -Dfile.encoding=UTF-8 -cp "$out/classes" io.github.dezer04.sb3utage.PrepareReasonTest
