#!/bin/sh
# Download against a server on this machine that breaks off. Needs a JDK 17: JAVA_HOME, or javac on the PATH. Works in build/downloadtest, which git ignores.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/downloadtest
mkdir -p "$out/classes"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here"/tools/download/*.java
for test in "$here"/tools/download/*Test.java; do
    "${bin}java" -Dfile.encoding=UTF-8 -Djava.io.tmpdir="$out" -cp "$out/classes" "io.github.dezer04.sb3utage.$(basename "$test" .java)"
done
