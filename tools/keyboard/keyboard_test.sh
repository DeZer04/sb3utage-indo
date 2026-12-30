#!/bin/sh
# The keys of a real keyboard (KeyboardKeys). Needs a JDK 17: JAVA_HOME, or javac on the PATH. Works in build/keyboardtest, which git ignores. The native half: native_test.sh.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/keyboardtest
mkdir -p "$out/classes"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here"/tools/keyboard/*.java
for test in "$here"/tools/keyboard/*Test.java; do
    "${bin}java" -Dfile.encoding=UTF-8 -Djava.io.tmpdir="$out" -cp "$out/classes" "io.github.dezer04.sb3utage.$(basename "$test" .java)"
done
