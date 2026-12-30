package io.github.dezer04.sb3utage;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.net.URI;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The admins' messages as the server lists them (server/modlib/messages.py, FORMAT.md "Messages"), and what this app takes of
 * them: plain text only, not too long, a link only to the project's own places, nothing that is over, and nothing with a
 * condition it doesn't know. The server has the same limits; these hold for a list that didn't come from it as well.
 */
final class MessageList {
    static final int LIMIT = 128 << 10;
    private static final int FORMAT_VERSION = 1, MOST = 30, TITLE = 80, TEXT = 1000, LINES = 20, LABEL = 30, LINK = 200;
    /** Where a button may lead: the host, and how the path begins. */
    private static final String[][] LINKS = {{"basaraserver.ai.id", "/"}, {"tools.basaraserver.ai.id", "/"}, {"t.me", "/"},
            {"github.com", "/dezer04/"}, {"saweria.co", "/"}, {"youtube.com", "/"}, {"www.youtube.com", "/"}, {"youtu.be", "/"}};
    private static final Pattern VERSION = Pattern.compile("\\d{1,4}(?:\\.\\d{1,4}){0,5}");

    static final class Message {
        String id, title, text;
        /** The button under it, or null: none. */
        String url, label;
        long time, until;
        boolean important;
        /** Only for this account: it came with the member's code. */
        boolean own;
    }

    private MessageList() {}

    /** What `json` has for this phone at `now` (ms); thrown when it is no such list. `version`: this app's, for the conditions. */
    static List<Message> parse(String json, boolean own, String version, boolean english, long now) throws JSONException {
        final JSONObject root;
        try {
            root = new JSONObject(json);
        } catch (StackOverflowError e) {  // Android's reader goes down one call for each bracket: a damaged list must not end the app
            throw new JSONException("nested too deep");
        }
        if (!"sb3u-messages".equals(root.optString("format"))) throw new JSONException("not a list of messages");
        if (root.optInt("format_version", 0) != FORMAT_VERSION) throw new JSONException("another version");
        final List<Message> out = new ArrayList<>();
        final JSONArray all = root.getJSONArray("messages");
        for (int i = 0; i < all.length() && out.size() < MOST; ++i) {
            final JSONObject o = all.optJSONObject(i);
            final Message m = o == null ? null : message(o, version, english, now);
            if (m == null) continue;
            m.own = own;
            out.add(m);
        }
        return out;
    }

    /** One of them, or null: not for this phone, not now, or not something this app knows. */
    private static Message message(JSONObject o, String version, boolean english, long now) {
        final Message m = new Message();
        m.id = o.optString("id", "");
        if (!m.id.matches("[0-9]{1,12}") || !"notice".equals(o.optString("kind"))) return null;  // a chat, one day
        if (o.has("if") && !holds(o.optJSONArray("if"), version)) return null;
        m.time = time(o.optString("time"));
        m.until = time(o.optString("until"));
        if (m.time == 0 || m.time > now || m.until <= now) return null;
        final boolean translated = english && !o.optString("title_en").trim().isEmpty() && !o.optString("text_en").trim().isEmpty();
        m.title = plain(o.optString(translated ? "title_en" : "title"), TITLE, 1);
        m.text = plain(o.optString(translated ? "text_en" : "text"), TEXT, LINES);
        if (m.title.isEmpty() || m.text.isEmpty()) return null;
        m.important = "important".equals(o.optString("level"));
        final JSONObject link = o.optJSONObject("link");
        final String url = link == null ? "" : link.optString("url");
        if (allowed(url)) {
            m.url = url;
            final String label = english ? plain(link.optString("label_en"), LABEL, 1) : "";
            m.label = label.isEmpty() ? plain(link.optString("label"), LABEL, 1) : label;
            if (m.label.isEmpty()) m.label = URI.create(url).getHost();
        }
        return m;
    }

    /** All of the conditions are known here and true: [{"what": "app", "op": "<" or ">=", "value": "1.0.9.1"}]. */
    static boolean holds(JSONArray conditions, String version) {
        if (conditions == null) return false;
        for (int i = 0; i < conditions.length(); ++i) {
            final JSONObject c = conditions.optJSONObject(i);
            if (c == null || !"app".equals(c.optString("what"))) return false;
            final String op = c.optString("op"), value = c.optString("value");
            final Matcher mine = VERSION.matcher(version);  // a test build's "1.0.9.1-t3" counts as 1.0.9.1
            if (!mine.lookingAt() || !VERSION.matcher(value).matches()) return false;
            final int by = compare(mine.group(), value);
            if (!("<".equals(op) ? by < 0 : ">=".equals(op) && by >= 0)) return false;
        }
        return true;
    }

    /** Two versions number by number; one that is missing counts as 0. */
    static int compare(String a, String b) {
        final String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); ++i) {
            final int by = Integer.compare(i < x.length ? Integer.parseInt(x[i]) : 0, i < y.length ? Integer.parseInt(y[i]) : 0);
            if (by != 0) return by;
        }
        return 0;
    }

    /** A button may open it: https, one of LINKS, no other port, no name before an @. */
    static boolean allowed(String url) {
        if (url == null || url.length() > LINK || !url.matches("https://[A-Za-z0-9.-]+(?:/[!-~]*)?")) return false;
        try {
            final URI at = new URI(url);
            if (at.getHost() == null || at.getPort() != -1 || at.getRawUserInfo() != null) return false;
            final String host = at.getHost().toLowerCase(Locale.ROOT);
            final String path = (at.getRawPath() == null || at.getRawPath().isEmpty() ? "/" : at.getRawPath()).toLowerCase(Locale.ROOT);
            if (path.contains("..") || path.contains("%2e")) return false;
            for (String[] ok : LINKS) if (host.equals(ok[0]) && path.startsWith(ok[1])) return true;
        } catch (java.net.URISyntaxException e) {
            // no address
        }
        return false;
    }

    /** `text` without control, invisible and direction characters, at most so many letters and lines. */
    static String plain(String text, int letters, int lines) {
        final StringBuilder out = new StringBuilder();
        int line = 1, count = 0;
        for (int i = 0; i < text.length(); ) {
            final int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (c == '\r') continue;
            if (c == '\n') {
                if (line == lines && lines > 1 || out.length() >= 2 && out.charAt(out.length() - 1) == '\n' && out.charAt(out.length() - 2) == '\n') continue;
                ++line;
                out.append(lines > 1 ? '\n' : ' ');
                continue;
            }
            final int kind = Character.getType(c);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c)) out.append(' ');
            else if (kind == Character.CONTROL || kind == Character.FORMAT || kind == Character.SURROGATE || kind == Character.PRIVATE_USE || kind == Character.UNASSIGNED) continue;
            else out.appendCodePoint(c);
            if (++count == letters) break;
        }
        return out.toString().trim();
    }

    private static long time(String at) {
        try {
            return Instant.parse(at).toEpochMilli();
        } catch (DateTimeParseException e) {
            return 0;
        }
    }
}
