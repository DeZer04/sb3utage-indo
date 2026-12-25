#!/bin/sh
# SignTest: the app's own check of signed packages, with keys made for the run. Needs a JDK 17: JAVA_HOME, or javac on the PATH.
# Works in build/signtest, which git ignores.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/signtest
mkdir -p "$out/classes" "$out/tmp"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here/tools/sign/SignTest.java"
"${bin}java" -Djava.io.tmpdir="$out/tmp" -Dfile.encoding=UTF-8 -cp "$out/classes" io.github.dezer04.sb3utage.SignTest
