package io.github.dezer04.sb3utage;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Whether this SB3Utage knows every word of an extra character's move file (moveset.toml). The game passes over a word it
 * doesn't know, so a character made for a later version plays wrongly without a sign of it; the launcher says so at the mod.
 * The words it knows are assets/roster_words.txt, made from the game's own source together with the list the game itself
 * compiles in (tools/roster_words.py): one word a line, "table/word" with the nearest named table above it, "table/*" when
 * the names below it are the author's own (then the words below such a name count as the table's), "*_item" when every known
 * word may have that ending; what follows a tab is for the tools. Plain Java: tools/modlib tests it. The same in the PC launcher
 * (MoveWords.cs) and, as UnknownWords, in the game.
 */
final class MoveWords {
    /** The highest `format` of a move file the game takes (kMovesetFormat in utage_roster.cpp); a file without one is 1. */
    static final int FORMAT = 1;

    /** "&lt;word&gt;_item": the word's second value, for the time the character wears his own item. */
    private static final String ENDING = "_item";

    private final Set<String> known = new HashSet<>();

    static MoveWords read(InputStream stream) throws IOException {
        final MoveWords w = new MoveWords();
        try (BufferedReader in = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                final int tab = line.indexOf('\t');
                final String word = (tab < 0 ? line : line.substring(0, tab)).trim();
                if (!word.isEmpty() && !word.startsWith("#")) w.known.add(word);
            }
        }
        return w;
    }

    /** The words of `toml` that this list doesn't have, each once, as the list would write them; also those below such a one. */
    List<String> unknown(String toml) {
        final Set<String> out = new LinkedHashSet<>();
        if (known.isEmpty()) return new ArrayList<>();
        final boolean ending = known.contains("*" + ENDING);
        for (List<String> path : new Scan(toml).paths) {
            String table = "";
            boolean free = false;  // the last name was the author's own: what comes now is a word of `table`
            for (String name : path) {
                final String word = table.isEmpty() ? name : table + "/" + name;
                if (ending && word.endsWith(ENDING) && known.contains(word.substring(0, word.length() - ENDING.length()))) {
                    table = name.substring(0, name.length() - ENDING.length());
                } else if (known.contains(word)) {
                    table = name;
                } else if (!free && known.contains(table.isEmpty() ? "*" : table + "/*")) {
                    free = true;
                    continue;
                } else {
                    out.add(word);
                    table = name;
                }
                free = false;
            }
        }
        return new ArrayList<>(out);
    }

    /** The `format` at the top of `toml`; 1 when there is none. */
    static long format(String toml) {
        final String value = new Scan(toml).format;
        try {
            return value == null ? 1 : Long.parseLong(value.replace("_", ""));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    /** Every key of a TOML text with the tables it is in. It goes as far as it understands the text and never throws. */
    static final class Scan {
        final Set<List<String>> paths = new LinkedHashSet<>();
        String format;
        private final String s;
        private int at;

        Scan(String toml) {
            s = toml;
            try {
                document();
            } catch (IndexOutOfBoundsException | NumberFormatException e) {
                // cut short, or no TOML: the game says so itself
            }
        }

        private void document() {
            List<String> table = new ArrayList<>();
            while (blank(true)) {
                if (s.charAt(at) == '[') {
                    final boolean many = s.charAt(at + 1) == '[';
                    at += many ? 2 : 1;
                    table = key(new ArrayList<>());
                    if (s.charAt(at) != ']') return;
                    at += many ? 2 : 1;
                } else {
                    final List<String> key = key(table);
                    if (s.charAt(at++) != '=') return;
                    blank(false);
                    final int from = at;
                    if (!value(key)) return;
                    if (key.size() == 1 && key.get(0).equals("format")) format = s.substring(from, at).trim();
                }
            }
        }

        /** To the next thing that means something (`lines`: also in later lines); false at the end. */
        private boolean blank(boolean lines) {
            for (; at < s.length(); ++at) {
                final char c = s.charAt(at);
                if (c == '#') {
                    while (at < s.length() && s.charAt(at) != '\n') ++at;
                    if (at == s.length()) return false;
                    if (!lines) return true;
                } else if (c == '\n' ? !lines : c != ' ' && c != '\t' && c != '\r' && c != 0xFEFF) {
                    return true;
                }
            }
            return false;
        }

        /** A key, perhaps with dots, below `table`; it and the tables it names are noted. */
        private List<String> key(List<String> table) {
            final List<String> path = new ArrayList<>(table);
            while (true) {
                blank(false);
                final char c = s.charAt(at);
                final int from;
                if (c == '"' || c == '\'') {
                    from = ++at;
                    while (s.charAt(at) != c) ++at;
                    path.add(s.substring(from, at++));
                } else {
                    from = at;
                    while (Character.isLetterOrDigit(s.charAt(at)) || s.charAt(at) == '_' || s.charAt(at) == '-') ++at;
                    if (at == from) throw new IndexOutOfBoundsException();
                    path.add(s.substring(from, at));
                }
                paths.add(new ArrayList<>(path));
                blank(false);
                if (s.charAt(at) != '.') return path;
                ++at;
            }
        }

        /** Over a value; the keys of inline tables in it are below `path`. False when it isn't understood. */
        private boolean value(List<String> path) {
            final char c = s.charAt(at);
            if (c == '{' || c == '[') {
                final char end = c == '{' ? '}' : ']';
                ++at;
                while (true) {
                    if (!blank(true)) return false;
                    if (s.charAt(at) == ',') {
                        ++at;
                    } else if (s.charAt(at) == end) {
                        ++at;
                        return true;
                    } else if (c == '{') {
                        final List<String> key = key(path);
                        if (s.charAt(at++) != '=' || !blank(false) || !value(key)) return false;
                    } else if (!value(path)) {
                        return false;
                    }
                }
            }
            if (c == '"' || c == '\'') {
                final String three = "" + c + c + c;
                if (s.startsWith(three, at)) {
                    int end = s.indexOf(three, at + 3);
                    while (c == '"' && end > 0 && escaped(end)) end = s.indexOf(three, end + 1);
                    if (end < 0) return false;
                    at = end + 3;
                    while (at < s.length() && s.charAt(at) == c) ++at;
                    return true;
                }
                for (++at; s.charAt(at) != c; ++at) {
                    if (s.charAt(at) == '\n') return false;
                    if (s.charAt(at) == '\\' && c == '"') ++at;
                }
                ++at;
                return true;
            }
            final int from = at;
            while (at < s.length() && ",]}#\n".indexOf(s.charAt(at)) < 0) ++at;
            return at > from;
        }

        private boolean escaped(int quote) {
            int n = 0;
            while (s.charAt(quote - 1 - n) == '\\') ++n;
            return n % 2 == 1;
        }
    }
}
