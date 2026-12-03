package io.github.dezer04.sb3utage;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Settings > Cheats > Gecko Codes: the codes kept as a Dolphin game INI (S3HJ08.ini: [Gecko] and
 * [Gecko_Enabled]), so a Dolphin file can come in as it is. runtime/src/gecko.cpp runs them; check() here
 * is its Check(), so the launcher shows what can run without the game. Keep the two the same.
 */
final class GeckoCodes {
    static final class Code {
        String name = "";
        String creator = "";
        final List<String> notes = new ArrayList<>();
        final List<String> lines = new ArrayList<>();
        boolean enabled;
        /** R can run, A changes the game's code or runs PowerPC code (not in this port), I invalid, O turned off. */
        char state = 'R';
        String detail = "";
    }

    /** [Gecko]: "$Name [Creator]" starts a code, "*" lines are notes; [Gecko_Enabled]: "$Name" per code on. */
    static List<Code> parseIni(String text) {
        final List<Code> codes = new ArrayList<>();
        final List<String> enabled = new ArrayList<>();
        int section = 0;  // 1 [Gecko], 2 [Gecko_Enabled]
        for (String raw : text.replace("﻿", "").split("\n", -1)) {
            final String line = trim(raw);
            if (line.isEmpty()) continue;
            if (line.charAt(0) == '[') {
                final String name = line.toLowerCase(Locale.ROOT);
                section = name.equals("[gecko]") ? 1 : name.equals("[gecko_enabled]") ? 2 : 0;
                continue;
            }
            if (section == 2) {
                if (line.charAt(0) == '$') enabled.add(trim(line.substring(1)));
                continue;
            }
            if (section != 1) continue;
            if (line.charAt(0) == '$') {
                final Code code = new Code();
                final String rest = line.substring(1);
                final int bracket = rest.indexOf('[');
                code.name = trim(bracket < 0 ? rest : rest.substring(0, bracket));
                if (bracket >= 0) {
                    final int close = rest.indexOf(']', bracket);
                    code.creator = trim(close < 0 ? rest.substring(bracket + 1) : rest.substring(bracket + 1, close));
                }
                codes.add(code);
                continue;
            }
            if (codes.isEmpty()) continue;  // before the first name: Dolphin drops these
            final Code code = codes.get(codes.size() - 1);
            if (line.charAt(0) == '*') {
                code.notes.add(line.substring(1));
            } else {
                code.lines.add(line);
            }
        }
        for (Code code : codes) code.enabled = enabled.contains(code.name);
        return codes;
    }

    static String toIni(List<Code> codes) {
        final StringBuilder out = new StringBuilder("[Gecko]\n");
        for (Code code : codes) {
            out.append('$').append(code.name);
            if (!code.creator.isEmpty()) out.append(" [").append(code.creator).append(']');
            out.append('\n');
            for (String note : code.notes) out.append('*').append(note).append('\n');
            for (String line : code.lines) out.append(line).append('\n');
        }
        out.append("[Gecko_Enabled]\n");
        for (Code code : codes) {
            if (code.enabled) out.append('$').append(code.name).append('\n');
        }
        return out.toString();
    }

    /**
     * Codes from pasted text or a .txt file: a Dolphin INI as it is, else a code list as web pages give it
     * (each code's name on the line before its lines; full-width letters and U+3000 are read as ASCII).
     */
    static List<Code> parseText(String text, String fallbackName) {
        if (text.toLowerCase(Locale.ROOT).contains("[gecko]")) return parseIni(text);
        final List<Code> codes = new ArrayList<>();
        Code current = null;
        String name = null;
        for (String raw : text.split("\n", -1)) {
            final String line = trim(ascii(raw)).replaceAll("\\s+", " ");
            if (line.isEmpty()) {
                current = null;
                continue;
            }
            if (line.matches("[0-9A-Fa-fXx]{8} [0-9A-Fa-fXx]{8}")) {
                if (current == null) {
                    current = new Code();
                    current.name = name != null ? name
                            : fallbackName + (codes.isEmpty() ? "" : " " + (codes.size() + 1));
                    codes.add(current);
                    name = null;
                }
                current.lines.add(line.toUpperCase(Locale.ROOT).replace('X', 'x'));
            } else {
                name = cleanName(line);
                current = null;
            }
        }
        for (Code code : codes) {
            check(code);
            code.enabled = code.state == 'R';
        }
        return codes;
    }

    /** A .gct (the Wii's code file: 00D0C0DE 00D0C0DE, the lines, F0000000 00000000) as one code. */
    static List<Code> parseGct(byte[] bytes, String name) {
        final List<Code> codes = new ArrayList<>();
        if (bytes.length < 16 || word(bytes, 0) != 0x00D0C0DE || word(bytes, 4) != 0x00D0C0DE) return codes;
        final Code code = new Code();
        code.name = cleanName(name);
        for (int i = 8; i + 8 <= bytes.length; i += 8) {
            final int a = word(bytes, i), d = word(bytes, i + 4);
            if (a == 0xF0000000 && d == 0) break;
            code.lines.add(String.format(Locale.ROOT, "%08X %08X", a, d));
        }
        if (code.lines.isEmpty()) return codes;
        check(code);
        code.enabled = code.state == 'R';
        codes.add(code);
        return codes;
    }

    /** Adds `added` after `codes`, renaming any whose name is taken ([Gecko_Enabled] goes by name). */
    static void addAll(List<Code> codes, List<Code> added) {
        for (Code code : added) {
            final String base = code.name.isEmpty() ? "Code" : code.name;
            String name = base;
            for (int n = 2; taken(codes, name); ++n) name = base + " (" + n + ")";
            code.name = name;
            codes.add(code);
        }
    }

    private static boolean taken(List<Code> codes, String name) {
        for (Code code : codes) {
            if (code.name.equals(name)) return true;
        }
        return false;
    }

    /** The game's states (nativeSetGeckoCodes / nativeGeckoStates) over check()'s, when they are for these codes. */
    static void applyStates(List<Code> codes, String states) {
        if (states == null) return;
        final String[] lines = states.split("\n");
        if (lines.length != codes.size() || states.isEmpty()) return;
        for (int i = 0; i < lines.length; ++i) {
            final int tab = lines[i].indexOf('\t');
            if (tab != 1) continue;
            codes.get(i).state = lines[i].charAt(0);
            codes.get(i).detail = lines[i].substring(2);
        }
    }

    // --- check(): gecko.cpp's Check() -----------------------------------------------------------------

    private static final int CODE_LO = 0x80004000, CODE_HI = 0x808335E0;   // .init and .text
    private static final long[][] GAME_DATA = {
            {0x8086C600L, 0x808F41C0L},  // .data, .sdata, .sbss
            {0x808FFD20L, 0x809C25D0L},  // .bss
            {0x809F45D0L, 0x81778F60L},  // the MEM1 heap, as on a Wii
    };

    static void checkAll(List<Code> codes) {
        for (Code code : codes) check(code);
    }

    static void check(Code code) {
        code.state = 'R';
        code.detail = "";
        final int n = code.lines.size();
        if (n == 0) {
            verdict(code, 'I', -1, 0, "it has no code lines");
            return;
        }
        final int[] a = new int[n], d = new int[n];
        for (int i = 0; i < n; ++i) {
            final String line = code.lines.get(i).trim().replaceAll("\\s+", " ");
            if (!line.matches("[0-9A-Fa-fXx]{8} [0-9A-Fa-fXx]{8}")) {
                verdict(code, 'I', -1, 0, String.format(Locale.ROOT, "line %d is not two 8-digit hex numbers", i + 1));
                return;
            }
            if (line.indexOf('x') >= 0 || line.indexOf('X') >= 0) {
                verdict(code, 'I', -1, 0, String.format(Locale.ROOT, "line %d still has x's to fill in", i + 1));
                return;
            }
            a[i] = (int) Long.parseLong(line.substring(0, 8), 16);
            d[i] = (int) Long.parseLong(line.substring(9), 16);
        }
        boolean baMoved = false;
        for (int i = 0; i < n; ++i) {
            final int type = a[i] >>> 29, sub = (a[i] >>> 25) & 7;
            final boolean po = ((a[i] >>> 28) & 1) != 0;
            final long literal = 0x80000000L + (a[i] & 0x01FFFFFFL);
            switch (type) {
                case 0: {
                    if (sub > 4) { verdict(code, 'I', i, a[i], "not a Gecko code type"); return; }
                    long extra = sub == 3 ? ((d[i] & 0xFFFFFFFFL) + 7) / 8 : sub == 4 ? 1 : 0;
                    if (extra > n - 1 - i) { verdict(code, 'I', i, a[i], "the code ends before this line's data"); return; }
                    long size = 0;
                    if (sub == 0) size = (d[i] >>> 16) + 1;
                    if (sub == 1) size = 2L * ((d[i] >>> 16) + 1);
                    if (sub == 2) size = 4;
                    if (sub == 3) size = d[i] & 0xFFFFFFFFL;
                    if (sub == 4) {
                        final int next = a[i + 1], kind = next >>> 28;
                        if (kind > 2) { verdict(code, 'I', i, a[i], "a serial write of an unknown size"); return; }
                        final long count = ((next >>> 16) & 0xFFF) + 1;
                        size = (count - 1) * (next & 0xFFFF) + (1L << kind);
                    }
                    if (!po && !baMoved && !inGameData(literal, size)) {
                        if (literal < (CODE_HI & 0xFFFFFFFFL) && literal + size > (CODE_LO & 0xFFFFFFFFL)) {
                            verdict(code, 'A', i, a[i], String.format(Locale.ROOT,
                                    "changes the game's code at %08X (recompiled in this port)", literal));
                        } else {
                            verdict(code, 'I', i, a[i], String.format(Locale.ROOT,
                                    "writes at %08X, outside the game's data", literal));
                        }
                        return;
                    }
                    i += (int) extra;
                    break;
                }
                case 1: {
                    final long addr = literal & ~1L, size = (sub & 4) != 0 ? 2 : 4;
                    final boolean ram = (addr >= 0x80000000L && addr + size <= 0x81800000L)
                            || (addr >= 0x90000000L && addr + size <= 0x94000000L);
                    if (!po && !baMoved && !ram) {
                        verdict(code, 'I', i, a[i], String.format(Locale.ROOT, "reads %08X, outside the game's memory", addr));
                        return;
                    }
                    break;
                }
                case 2:
                    if ((sub & 3) == 3) { verdict(code, 'A', i, a[i], "needs the code's own place in the Wii's memory"); return; }
                    if ((sub & 4) == 0) baMoved = true;
                    break;
                case 3:
                    if (sub > 4) { verdict(code, 'I', i, a[i], "not a Gecko code type"); return; }
                    break;
                case 4: {
                    final int t = (a[i] >>> 20) & 0xF;
                    if (sub == 7) { verdict(code, 'I', i, a[i], "not a Gecko code type"); return; }
                    if ((sub == 1 || sub == 2) && t > 2) {
                        verdict(code, 'I', i, a[i], "a register load or store of an unknown size");
                        return;
                    }
                    if ((sub == 3 || sub == 4) && t > 0xA) { verdict(code, 'I', i, a[i], "an unknown register operation"); return; }
                    break;
                }
                case 5:
                    break;
                case 6:
                    if (sub <= 3) {
                        verdict(code, 'A', i, a[i], "runs or inserts PowerPC code (C0/C2): not possible in this port");
                        return;
                    }
                    if (sub < 6) { verdict(code, 'I', i, a[i], "not a Gecko code type"); return; }
                    break;
                default:
                    if (!po && sub > 1) { verdict(code, 'I', i, a[i], "not a Gecko code type"); return; }
                    if (po && sub >= 1 && sub <= 3) {
                        verdict(code, 'A', i, a[i], "a checksum or search code of the Wii's code handler");
                        return;
                    }
                    if (po && sub != 0 && sub != 7) { verdict(code, 'I', i, a[i], "not a Gecko code type"); return; }
                    if ((d[i] >>> 16) != 0 && (d[i] & 0xFE000000) != 0x80000000) baMoved = true;
                    break;
            }
        }
    }

    private static boolean inGameData(long addr, long size) {
        for (long[] range : GAME_DATA) {
            if (addr >= range[0] && addr < range[1] && size <= range[1] - addr) return true;
        }
        return false;
    }

    private static void verdict(Code code, char state, int line, int a, String why) {
        code.state = state;
        code.detail = line < 0 ? why : String.format(Locale.ROOT, "line %d (%08X): %s", line + 1, a, why);
    }

    // --- text ----------------------------------------------------------------------------------------

    private static String trim(String s) {
        return s.replace('　', ' ').trim();
    }

    /** Full-width ASCII (U+FF01-U+FF5E) and U+3000, as Japanese code pages write them, to ASCII. */
    private static String ascii(String s) {
        final StringBuilder out = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); ++i) {
            final char c = s.charAt(i);
            out.append(c >= '！' && c <= '～' ? (char) (c - 0xFEE0) : c == '　' ? ' ' : c);
        }
        return out.toString();
    }

    /** A name as code pages give it: without leading marks ($ ● ◆ ★ ■ ...); [ ] would cut it in the INI. */
    private static String cleanName(String line) {
        String name = line.replaceAll("^[\\s$●○◆◇★☆■□・*#>-]+", "").trim();
        name = name.replace('[', '(').replace(']', ')');
        return name.length() > 80 ? name.substring(0, 80) : name;
    }

    private static int word(byte[] b, int i) {
        return (b[i] & 0xFF) << 24 | (b[i + 1] & 0xFF) << 16 | (b[i + 2] & 0xFF) << 8 | (b[i + 3] & 0xFF);
    }

    private GeckoCodes() {}
}
