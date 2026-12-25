#!/bin/sh
# SaveDataTest: the app's own SaveData.java (import, undo, new save, a session closed in the middle) on folders of the PC,
# with stand-ins for the few Android classes it uses (stubs/). Needs a JDK 17: JAVA_HOME, or javac on the PATH.
# Works in build/savedata, which git ignores.
#
# On Android File.renameTo replaces an existing file, and SaveData counts on it. On Windows that depends on the JDK:
# Eclipse Temurin 21 returns false, the JetBrains runtime of Android Studio replaces. With a JDK that doesn't, the test
# compiles a copy of SaveData.java whose renames go through stubs/.../Rename.java; the app's file itself stays as it is.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/savedata
stubs=$here/tools/savedata/stubs
save=$here/app/src/main/java/io/github/dezer04/sb3utage/SaveData.java
mkdir -p "$out/classes" "$out/tmp"

"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" "$stubs/io/github/dezer04/sb3utage/Rename.java"
case $("${bin}java" -Djava.io.tmpdir="$out/tmp" -cp "$out/classes" io.github.dezer04.sb3utage.Rename) in
    replaces*) ;;
    refuses*)
        sed 's/\([A-Za-z_]*\)\.renameTo(\([A-Za-z_]*\))/Rename.to(\1, \2)/g' "$save" > "$out/SaveData.java"
        if grep -q '\.renameTo(' "$out/SaveData.java" || ! grep -q 'Rename\.to(' "$out/SaveData.java"; then
            echo "NOT TESTED: this JDK's File.renameTo doesn't replace a file as Android's does, and test.sh can't change" >&2
            echo "the renames in SaveData.java any more. Use another JDK, or bring the sed line in test.sh up to date." >&2
            exit 2
        fi
        save=$out/SaveData.java
        echo "note: this JDK's File.renameTo doesn't replace a file as Android's does; the test's copy of SaveData does" ;;
    *)
        echo "NOT TESTED: couldn't find out what this JDK's File.renameTo does with an existing file" >&2
        exit 2 ;;
esac

"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -implicit:class -sourcepath "$stubs" "$save" "$here/tools/savedata/SaveDataTest.java"
"${bin}java" -Djava.io.tmpdir="$out/tmp" -Dfile.encoding=UTF-8 -cp "$out/classes" io.github.dezer04.sb3utage.SaveDataTest
