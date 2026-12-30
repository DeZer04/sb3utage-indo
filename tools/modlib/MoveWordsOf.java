package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.TreeSet;

/** MoveWordsOf roster_words.txt M.toml ..: the words of these move files the app doesn't know, sorted; for tools/roster_words_test.sh. */
public final class MoveWordsOf {
    public static void main(String[] args) throws Exception {
        final MoveWords words = MoveWords.read(new FileInputStream(args[0]));
        for (int i = 1; i < args.length; ++i) {
            final TreeSet<String> unknown = new TreeSet<>(words.unknown(new String(Files.readAllBytes(new File(args[i]).toPath()), StandardCharsets.UTF_8)));
            System.out.print(new File(args[i]).getName() + ": " + unknown.size() + " unknown\n");
            for (String w : unknown) System.out.print("  " + w + "\n");
        }
    }
}
