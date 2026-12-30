package io.github.dezer04.sb3utage;

import java.util.List;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** What the app takes of the admins' messages (MessageList). tools/messages/message_test.sh */
final class MessageListTest {
    private static final long NOW = java.time.Instant.parse("2027-01-10T12:00:00Z").toEpochMilli();
    private static int bad, all;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    private static JSONObject message() {
        return new JSONObject().put("id", "17").put("kind", "notice").put("thread", "17").put("time", "2027-01-10T11:00:00Z").put("until", "2027-01-20T11:00:00Z")
                .put("level", "info").put("title", "Judul").put("text", "Isi\nbaris dua").put("title_en", "Title").put("text_en", "Text");
    }

    private static String list(Object... messages) {
        final JSONArray l = new JSONArray();
        for (Object m : messages) l.put(m);
        return new JSONObject().put("format", "sb3u-messages").put("format_version", 1).put("messages", l).toString();
    }

    private static List<MessageList.Message> parse(String json, boolean english) {
        return MessageList.parse(json, false, "1.0.9.1", english, NOW);
    }

    private static int shown(JSONObject m) { return parse(list(m), false).size(); }

    private static String thrown(String json) {
        try {
            return "a list of " + parse(json, false).size();
        } catch (JSONException e) {
            return "thrown";
        }
    }

    private static JSONArray when(String what, String op, String value) {
        return new JSONArray().put(new JSONObject().put("what", what).put("op", op).put("value", value));
    }

    public static void main(String[] args) {
        MessageList.Message m = parse(list(message()), false).get(0);
        is("17|Judul|Isi\nbaris dua|null|false|" + (NOW - 3600000), m.id + "|" + m.title + "|" + m.text + "|" + m.url + "|" + m.important + "|" + m.time, "an ordinary message");
        m = parse(list(message()), true).get(0);
        is("Title|Text", m.title + "|" + m.text, "in English");
        m = parse(list(message().put("title_en", " ")), true).get(0);
        is("Judul", m.title, "no English: the Indonesian one");

        // Not a list.
        for (String x : new String[] {"", "x", "[]", "<!DOCTYPE html><html>", "{}", "{\"format\":\"sb3u-messages\"}", "{\"format\":\"sb3umod-library\",\"format_version\":1,\"messages\":[]}",
                "{\"format\":\"sb3u-messages\",\"format_version\":2,\"messages\":[]}", "{\"format\":\"sb3u-messages\",\"format_version\":1,\"messages\":{}}", list().substring(0, 30)}) is("thrown", thrown(x), "not a list: " + x);
        is("a list of 0", thrown(list()), "an empty list");
        is("a list of 1", thrown(list(1, "x", JSONObject.NULL, new JSONObject(), new JSONArray(), message())), "damaged entries don't take the good one along");

        // Not for this phone, or not now.
        is(0, shown(message().put("kind", "chat")), "a kind from later");
        is(0, shown(message().put("id", "../x")), "an odd id");
        is(0, shown(message().put("title", "")), "no title");
        is(0, shown(message().put("text", "\u200b\u202e")), "nothing to read in it");
        is(0, shown(message().put("until", "2027-01-10T12:00:00Z")), "over");
        is(0, shown(message().put("time", "2027-01-10T12:00:01Z")), "not begun");
        is(0, shown(message().put("until", "soon")), "no end");
        final Object[] many = new Object[200];
        for (int i = 0; i < many.length; ++i) many[i] = message().put("id", String.valueOf(i));
        is(30, parse(list(many), false).size(), "never more than 30");

        // Conditions.
        final String[][] versions = {{"<", "1.0.9.2", "1"}, {"<", "1.0.9.1", "0"}, {"<", "1.0.9", "0"}, {"<", "1.0.10", "1"}, {"<", "2", "1"}, {">=", "1.0.9.1", "1"}, {">=", "1.0.9.1.0", "1"}, {">=", "1.0.9", "1"}, {">=", "1.0.10", "0"},
                {"=", "1.0.9.1", "0"}, {"", "1.0.9.1", "0"}, {"<", "", "0"}, {"<", "baru", "0"}, {"<", "99999999999", "0"}, {"<", "-1", "0"}};
        for (String[] v : versions) is(v[2], shown(message().put("if", when("app", v[0], v[1]))), "1.0.9.1 " + v[0] + " " + v[1]);
        is(0, shown(message().put("if", when("platform", "<", "2"))), "a condition from later");
        is(0, shown(message().put("if", "app<2")), "a condition that isn't one");
        is(1, shown(message().put("if", new JSONArray())), "no condition in the list");
        is(0, shown(message().put("if", when("app", "<", "2").put(new JSONObject().put("what", "moon")))), "one known, one unknown");
        is(true, MessageList.holds(when("app", ">=", "1.0.9.1"), "1.0.9.1-t3"), "a test build");
        is(false, MessageList.holds(when("app", "<", "9"), "dev"), "a build without a number");

        // Links.
        for (String x : new String[] {"https://basaraserver.ai.id", "https://basaraserver.ai.id/m/azai", "https://t.me/deoexp", "https://github.com/DeZer04/sb3utage-indo/releases", "https://youtu.be/x", "https://www.youtube.com/watch?v=1", "https://saweria.co/deozz"}) {
            is(true, MessageList.allowed(x), x);
        }
        for (String x : new String[] {null, "", "http://basaraserver.ai.id/", "https://evil.com/", "https://basaraserver.ai.id.evil.com/", "https://basaraserver.ai.id@evil.com/", "https://evil.com/https://basaraserver.ai.id/", "https://basaraserver.ai.id:8443/",
                "https://github.com/evil/x", "https://github.com/DeZer04/../evil/x", "https://github.com/dezer04/%2e%2e/evil", "https://github.com/DeZer04evil/x", "javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/x", "https://basaraserver.ai.id/a b",
                "https://basaraserver.ai.id\\@evil.com/", "HTTPS://evil.com/", "https://-/", "https://youtu.be/" + "x".repeat(200)}) is(false, MessageList.allowed(x), "not " + x);
        m = parse(list(message().put("link", new JSONObject().put("url", "https://t.me/deoexp").put("label", "Tanya").put("label_en", "Ask"))), true).get(0);
        is("https://t.me/deoexp Ask", m.url + " " + m.label, "a button");
        m = parse(list(message().put("link", new JSONObject().put("url", "https://t.me/deoexp"))), true).get(0);
        is("t.me", m.label, "a button without a name");
        m = parse(list(message().put("link", new JSONObject().put("url", "https://evil.com/").put("label", "Tanya"))), false).get(0);
        is("Judul null", m.title + " " + m.url, "another place: the message without a button");

        // Words.
        is(80, parse(list(message().put("title", "x".repeat(500))), false).get(0).title.length(), "a long title is cut");
        is(1000, parse(list(message().put("text", "x".repeat(5000))), false).get(0).text.length(), "a long text is cut");
        is(20, parse(list(message().put("text", "x\n".repeat(90))), false).get(0).text.split("\n").length, "too many lines");
        is("a\n\nb", MessageList.plain("a\r\n\n\n\n\nb", 99, 20), "empty lines");
        is("a b", MessageList.plain("a\nb", 99, 1), "a title has one line");
        is("abc", MessageList.plain("a\u202eb\u0007c\u200f", 99, 1), "no direction or control characters");
        is("<b>x</b>", MessageList.plain("<b>x</b>", 99, 1), "HTML is text like any other");
        is("\ud83d\ude00", MessageList.plain("\ud83d\ude00\ud83d\ude00", 1, 1), "no half emoji");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
