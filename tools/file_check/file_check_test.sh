#!/bin/sh
# Check Game Files (FileSums, FileCheck) on a small game made by the test, and the app's list of sums. Needs a JDK 17: JAVA_HOME,
# or javac on the PATH. Works in build/filechecktest, which git ignores. With real discs: disc_check.sh.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/filechecktest
mkdir -p "$out/classes" "$out/tmp"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here"/tools/file_check/FileCheckTest.java
"${bin}java" -Dfile.encoding=UTF-8 -Djava.io.tmpdir="$out/tmp" -cp "$out/classes" io.github.dezer04.sb3utage.FileCheckTest "$here/app/src/main/assets/file_sums.bin"
