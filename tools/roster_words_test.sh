#!/bin/sh
# The words of a character's move file: whether the list is as new as the program's source, whether the program, the app and the PC
# launcher take the same highest format, and whether the app's reader names the same unknown words as the tool.
#   roster_words_test.sh [M.toml ..]      more move files to compare; without, one made here
# Needs Python 3.11 or later (PYTHON, default python) and a JDK 17 (JAVA_HOME, or javac on the PATH). Works in build/rosterwords.
set -e
here=$(cd "$(dirname "$0")/.." && pwd)
command -v cygpath > /dev/null && here=$(cygpath -m "$here")
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
py="${PYTHON:-python} -X utf8 -I"
out=$here/build/rosterwords
mkdir -p "$out/classes"
$py "$here/tools/roster_words.py" --check
number() { sed -n "s/.*$2 = \([0-9][0-9]*\);.*/\1/p" "$here/$1" | head -1; }
game=$(number runtime/src/hle/utage_roster.cpp kMovesetFormat)
app=$(number app/src/main/java/io/github/dezer04/sb3utage/MoveWords.java FORMAT)
pc=$(number pc-launcher/src/Launcher.Core/MoveWords.cs HighestFormat)
echo "highest format: program $game, app $app, PC launcher $pc"
[ -n "$game" ] && [ "$game" = "$app" ] && [ "$game" = "$pc" ] || { echo "NOT the same"; exit 1; }
cat > "$out/made.toml" <<'T'
format = 1
no_such_word = 1
[item]
name = "x"
name_item = "y"
[[state]]
id = 1
strange_item = 2
[[state.phase]]
strange = {deep = 1, deeper = [{a = 1}, {b.c = 2}]}
[lock.more]
x = "[[state]]"
T
"${bin}javac" -nowarn -encoding UTF-8 -d "$out/classes" -sourcepath "$here/app/src/main/java" "$here/tools/modlib/MoveWordsOf.java"
$py "$here/tools/roster_words.py" --file "$out/made.toml" "$@" | tr -d '\r' | sed 's/ ([0-9]* x)$//' > "$out/tool.txt" || true
"${bin}java" -Dfile.encoding=UTF-8 -cp "$out/classes" io.github.dezer04.sb3utage.MoveWordsOf "$here/app/src/main/assets/roster_words.txt" "$out/made.toml" "$@" | tr -d '\r' > "$out/app.txt"
grep ": [0-9]* unknown" "$out/app.txt"
cmp "$out/tool.txt" "$out/app.txt" && echo "the app names the same words as the tool"
