#!/bin/sh
# The co-op window's decisions (CoopRules). Needs a JDK 17: JAVA_HOME, or javac on the PATH. Works in build/cooptest, which git ignores.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/cooptest
mkdir -p "$out/classes"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here"/tools/coop/*.java
for test in "$here"/tools/coop/*Test.java; do
    "${bin}java" -Dfile.encoding=UTF-8 -Djava.io.tmpdir="$out" -cp "$out/classes" "io.github.dezer04.sb3utage.$(basename "$test" .java)"
done
