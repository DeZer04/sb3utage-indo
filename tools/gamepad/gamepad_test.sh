#!/bin/sh
# What counts as a gamepad (PadRule), what the game says of them (PadNews), when they hide the touch controls (TouchHide), and their Quick Save (PadQuick, QuickState). Needs a JDK 17: JAVA_HOME, or javac on the PATH. Works in build/gamepadtest, which git ignores. The native half: native_test.sh.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/gamepadtest
mkdir -p "$out/classes"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here"/tools/gamepad/*.java
d=io.github.dezer04.sb3utage
for test in org.libsdl.app.PadRuleTest $d.PadNewsTest $d.TouchHideTest $d.PadQuickTest $d.QuickStateTest; do
    "${bin}java" -Dfile.encoding=UTF-8 -Djava.io.tmpdir="$out" -cp "$out/classes" "$test"
done
