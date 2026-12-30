package io.github.dezer04.sb3utage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes out of a log what is nobody's business before it leaves the phone (LogZip): the member's code and the other secrets it is
 * given, web addresses' queries, e-mail, IP and MAC addresses, and the names co-op players gave themselves. A room's code becomes
 * a short mark, the same in both players' logs. An IP address is numbered, so that a log still tells one from the other. Bytes
 * that aren't ASCII stay as they are. Pure Java (tools/report/ReportScrubTest.java).
 */
final class ReportScrub {
    private static final Pattern QUERY = Pattern.compile("(?i)(\\bhttps?://)(?:[^\\s/?#\"'<>@]*@)?([^\\s?#\"'<>]*)([?#][^\\s\"'<>]*)?");
    private static final Pattern MAIL = Pattern.compile("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]{1,63}(?:\\.[A-Za-z0-9-]{1,63})*\\.[A-Za-z]{2,24}\\b");
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9-]{1,63}(?:\\.[A-Za-z0-9-]{1,63})*\\.[A-Za-z]{2,24}\\b");
    private static final Pattern IP4 = Pattern.compile("(?<![\\w.])(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})(?![\\w]|\\.\\d)(:\\d{1,5})?");
    private static final Pattern IP6 = Pattern.compile("(?<![\\w:.])[0-9A-Fa-f]{0,4}(?::[0-9A-Fa-f]{0,4}){2,7}(?![\\w:])");
    private static final Pattern MAC = Pattern.compile("(?<![\\w:-])[0-9A-Fa-f]{2}(?:[:-][0-9A-Fa-f]{2}){5}(?![\\w:-])");
    /** The Library's code (ModLibrary.setEarlyKey, SB3-XXXXX-XXXXX-XXXXX) and the website's, and what a request says of the sender. */
    private static final Pattern CODE = Pattern.compile("(?i)\\bSB3[A-Z]?-[0-9A-Z]{4,}(?:-[0-9A-Z]{2,})*|(?<=\\bbearer )\\S+|(?<=\\bx-device[:=] ?)[^\\s,;]+|(?<=\\bauthorization[:=] ?)[^\\s,;]+");
    // runtime/src/netplay: what the lobby says of the players and the room.
    private static final Pattern PLAYER = Pattern.compile("^(.*?\\bnetplay: )(?!(?:the|in|relay|making|joining|opened|removed|refused|will|ignoring|cannot|player)\\b)(.+?)( (?:joined the room as player|left the room|has the save and is ready)\\b.*)$");
    private static final Pattern NAMED = Pattern.compile("^(.*?\\bnetplay: (?:refused|removed) )(.+?)( (?:\\([^()]*\\):|from the room).*)$");
    private static final Pattern OPENED = Pattern.compile("^(.*?(?:opened|joining) ')(.*)('.*)$");
    /** The co-op test's status, as JSON: the players, the room, its code. */
    private static final Pattern STATUS = Pattern.compile("\"(name|room|refusedName|code|asking)\":\"[^\"]+\"");
    private static final Pattern ROOM = Pattern.compile("\\b(room (?:code )?)([A-Z0-9]{4,8})(?![\\w-])");
    /** Longer than any line of a log: what is longer is cut at a blank, and at MOST in any case. */
    private static final int LINE = 64 << 10, MOST = 1 << 20;

    private final List<String> secrets = new ArrayList<>();
    private final Map<String, Integer> addresses = new HashMap<>();

    /** `secrets`: values to take out wherever they stand (null and very short ones don't count). */
    ReportScrub(Collection<String> secrets) {
        for (String s : secrets) {
            if (s == null || s.trim().length() < 6) continue;
            this.secrets.add(s.trim());
            if (s.indexOf('-') >= 0) this.secrets.add(s.trim().replace("-", ""));
        }
    }

    /** One line without its end. */
    String line(String line) {
        String s = line;
        for (String secret : secrets) s = swap(s, secret);
        // Nearly every line of a log has a colon, a dash and a dot: counted first, so that the patterns only see what may be one.
        int colons = 0, dashes = 0, dots = 0;
        boolean at = false;
        for (int i = 0; i < s.length(); ++i) {
            final char ch = s.charAt(i);
            if (ch == ':') ++colons;
            else if (ch == '-') ++dashes;
            else if (ch == '.') ++dots;
            else if (ch == '@') at = true;
        }
        if (colons > 0 && s.indexOf("://") >= 0) s = QUERY.matcher(s).replaceAll("$1$2");
        if (at) s = mail(s);
        if (colons >= 5 || dashes >= 5) s = MAC.matcher(s).replaceAll("[mac]");
        if (dashes > 0 && (s.indexOf("SB3") >= 0 || s.indexOf("sb3") >= 0) || s.indexOf("earer ") >= 0 || s.indexOf("-D") >= 0 || s.indexOf("-d") >= 0 || s.indexOf("uthorization") >= 0) {
            s = CODE.matcher(s).replaceAll("[code]");
        }
        if (s.indexOf("netplay") >= 0 || s.indexOf("co-op") >= 0) s = rooms(s);
        if (dots >= 3) s = ip4(s);
        if (colons >= 7 || colons >= 2 && s.indexOf("::") >= 0) s = ip6(s);
        return s;
    }

    /** From each @ to both sides: a pattern would try every letter before it anew. */
    private static String mail(String s) {
        StringBuilder out = null;
        int done = 0;
        for (int at = s.indexOf('@'); at >= 0; at = s.indexOf('@', at + 1)) {
            int from = at;
            while (from > done && at - from < 64 && (Character.isLetterOrDigit(s.charAt(from - 1)) && s.charAt(from - 1) < 128 || "._%+-".indexOf(s.charAt(from - 1)) >= 0)) --from;
            if (from == at) continue;
            final Matcher m = HOST.matcher(s);
            m.region(at + 1, s.length());
            if (!m.lookingAt()) continue;
            if (out == null) out = new StringBuilder();
            out.append(s, done, from).append("[e-mail]");
            done = m.end();
        }
        return out == null ? s : out.append(s, done, s.length()).toString();
    }

    private static String rooms(String s) {
        s = PLAYER.matcher(s).replaceFirst("$1[player]$3");
        s = NAMED.matcher(s).replaceFirst("$1[player]$3");
        s = OPENED.matcher(s).replaceFirst("$1[player]$3");
        if (s.indexOf("\":\"") >= 0) s = STATUS.matcher(s).replaceAll("\"$1\":\"[player]\"");
        final Matcher m = ROOM.matcher(s);
        final StringBuffer out = new StringBuffer();
        while (m.find()) {
            // Every letter counts: 16 bits tell a night's rooms apart and give no code back.
            final int mark = m.group(2).hashCode() * 0x9E3779B1 >>> 16;
            m.appendReplacement(out, Matcher.quoteReplacement(m.group(1) + String.format(Locale.ROOT, "#%04x", mark)));
        }
        return m.appendTail(out).toString();
    }

    private String ip4(String s) {
        final Matcher m = IP4.matcher(s);
        final StringBuffer out = new StringBuffer();
        while (m.find()) {
            final int[] n = new int[4];
            boolean address = true;
            for (int i = 0; i < 4; ++i) address &= (n[i] = Integer.parseInt(m.group(i + 1))) <= 255;
            // "1.0.8.1 (code 200)": a version, ours or a driver's. An address of the co-op always comes with its port.
            if (n[0] <= 2 && n[1] <= 30 && m.group(5) == null) address = false;
            final boolean home = n[0] == 10 || n[0] == 127 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1] >= 16 && n[1] < 32 || n[0] == 169 && n[1] == 254;
            m.appendReplacement(out, Matcher.quoteReplacement(!address ? m.group()
                    : "[" + (home ? "home ip " : "ip ") + number(m.group().replaceAll(":.*", "")) + "]" + (m.group(5) == null ? "" : m.group(5))));
        }
        return m.appendTail(out).toString();
    }

    private String ip6(String s) {
        final Matcher m = IP6.matcher(s);
        final StringBuffer out = new StringBuffer();
        while (m.find()) {
            final String a = m.group();
            // A time of day has three groups and no "::"; between two names of C++ there is one as well.
            int groups = 0;
            for (String group : a.split(":")) if (!group.isEmpty()) ++groups;
            final boolean address = a.indexOf("::") >= 0 ? groups >= 3 : groups == 8;
            m.appendReplacement(out, Matcher.quoteReplacement(address ? "[ip " + number(a) + "]" : a));
        }
        return m.appendTail(out).toString();
    }

    private int number(String address) { return addresses.computeIfAbsent(address, a -> addresses.size() + 1); }

    /** The secret as it is, in small and in large letters. */
    private static String swap(String s, String secret) {
        if (s.length() < secret.length()) return s;
        return s.replace(secret, "[code]").replace(secret.toLowerCase(Locale.ROOT), "[code]").replace(secret.toUpperCase(Locale.ROOT), "[code]");
    }

    /** A text file, line by line; the ends of the lines stay. */
    void text(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[64 << 10];
        final ByteArrayOutputStream line = new ByteArrayOutputStream(512);
        for (int n; (n = in.read(buffer)) > 0; ) {
            int from = 0;
            for (int i = 0; i < n; ++i) {
                final byte b = buffer[i];
                if (b != '\n' && b != '\r') {
                    final int length = line.size() + i - from;
                    if (length < LINE || b != ' ' && length < MOST) continue;
                }
                line.write(buffer, from, i - from);
                flush(line, out);
                out.write(b);
                from = i + 1;
            }
            line.write(buffer, from, n - from);
        }
        flush(line, out);
    }

    private void flush(ByteArrayOutputStream line, OutputStream out) throws IOException {
        if (line.size() == 0) return;
        // ISO 8859-1: a character a byte, so that whatever else is in there comes out as it went in.
        out.write(line(new String(line.toByteArray(), StandardCharsets.ISO_8859_1)).getBytes(StandardCharsets.ISO_8859_1));
        line.reset();
    }

    /**
     * A file that isn't text (Android's own crash report has the last lines of the system's log in it): the same things,
     * written over with x, since every length in it has to stay.
     */
    void binary(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[1 << 20];
        int have = 0;
        for (;;) {
            int n = 0;
            while (have < buffer.length && (n = in.read(buffer, have, buffer.length - have)) > 0) have += n;
            final byte[] clean = binary(java.util.Arrays.copyOf(buffer, have));
            // The end waits for what follows it: a thing may go on there.
            final int done = n < 0 ? have : have - KEPT;
            out.write(clean, 0, done);
            if (n < 0) return;
            System.arraycopy(clean, done, buffer, 0, KEPT);
            have = KEPT;
        }
    }

    private static final int KEPT = 512;

    byte[] binary(byte[] data) {
        final char[] c = new String(data, StandardCharsets.ISO_8859_1).toCharArray();
        final String s = new String(c);
        for (Pattern p : new Pattern[] {MAIL, CODE, MAC, IP4}) {
            for (final Matcher m = p.matcher(s); m.find(); ) {
                if (p == IP4 && Integer.parseInt(m.group(1)) <= 2 && m.group(5) == null) continue;
                java.util.Arrays.fill(c, m.start(), m.end(), 'x');
            }
        }
        for (String secret : secrets) {
            for (String way : new String[] {secret, secret.toLowerCase(Locale.ROOT), secret.toUpperCase(Locale.ROOT)}) {
                for (int at = -1; (at = s.indexOf(way, at + 1)) >= 0; ) java.util.Arrays.fill(c, at, at + way.length(), 'x');
            }
        }
        return new String(c).getBytes(StandardCharsets.ISO_8859_1);
    }
}
