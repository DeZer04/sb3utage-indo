#!/bin/sh
# What the app takes of the admins' messages (MessageList). Needs a JDK 17 (JAVA_HOME, or javac on the PATH) and org.json as a
# jar (ORG_JSON), which Android brings along itself. Works in build/messagetest, which git ignores.
set -e
here=$(cd "$(dirname "$0")/../.." && pwd)
: "${ORG_JSON:?ORG_JSON: the path of the org.json jar}"
sep=:
command -v cygpath > /dev/null && here=$(cygpath -m "$here") && sep=';'
bin=${JAVA_HOME:+$JAVA_HOME/bin/}
out=$here/build/messagetest
mkdir -p "$out"
"${bin}javac" -nowarn -encoding UTF-8 -d "$out" -cp "$ORG_JSON" "$here/app/src/main/java/io/github/dezer04/sb3utage/MessageList.java" "$here/tools/messages/MessageListTest.java"
"${bin}java" -Dfile.encoding=UTF-8 -cp "$out$sep$ORG_JSON" io.github.dezer04.sb3utage.MessageListTest
