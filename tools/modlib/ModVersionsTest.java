package io.github.dezer04.sb3utage;

import java.util.ArrayList;
import java.util.List;

/** Which version of a mod an app gets out of the library's list (ModVersions). tools/modlib/modlib_test.sh */
final class ModVersionsTest {
    private static int bad, all;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    /** "1.0.3 1.1.0" "1.0.2 1.0.9 f5" "1.0 1.0.9 nourl": version, app_min ("-" none), and what is special. */
    private static String pick(String app, int newestFormat, String... versions) {
        final List<ModVersions.One> list = new ArrayList<>();
        for (String s : versions) {
            final String[] w = s.split(" ");
            final ModVersions.One v = new ModVersions.One();
            v.version = w[0];
            v.appMin = w[1].equals("-") ? "" : w[1];
            v.url = s.contains("nourl") ? null : "https://x/" + w[0];
            v.size = s.contains("nosize") ? 0 : 100;
            v.sha256 = s.contains("nosha") ? "" : "a".repeat(64);
            for (String x : w) if (x.matches("f\\d+")) v.format = Integer.parseInt(x.substring(1));
            list.add(v);
        }
        final ModVersions.One got = ModVersions.playable(app, 5, newestFormat, list);
        return got == null ? null : got.version;
    }

    public static void main(String[] args) {
        is("1.0.2", pick("1.0.9", 5, "1.0.3 1.1.0 f5", "1.0.2 1.0.9 f5", "1.0.1 1.0.9 f5"), "1.0.9 gets the newest it can play");
        is("1.0.3", pick("1.1.0", 5, "1.0.3 1.1.0 f5", "1.0.2 1.0.9 f5"), "1.1.0 gets the newest");
        is("1.0.3", pick("1.1.0-rc3", 5, "1.0.3 1.1.0", "1.0.2 1.0.9"), "a candidate counts as its version");
        is(null, pick("1.0.8.1", 5, "1.0.3 1.1.0", "1.0.2 1.0.9"), "nothing plays: nothing");
        is(null, pick("1.0.9", 5, "1.0.3 1.1.0", "1.0.2 1.0.9 nourl"), "no address, as the server has it today: nothing");
        is("1.0.1", pick("1.0.9", 5, "1.0.3 1.1.0", "1.0.2 1.0.9 nourl", "1.0.1 1.0.9"), "the next one with an address");
        is(null, pick("1.0.9", 5, "1.0.2 1.0.9 nosha"), "without a SHA-256 it isn't fetched");
        is(null, pick("1.0.9", 5, "1.0.2 1.0.9 nosize"), "nor without a size");
        is("1.10", pick("1.0.9", 5, "1.9 1.0.9", "1.10 1.0.9", "1.11 2.0"), "by number, whatever the order");
        is("1.0", pick("1.1.0", 6, "2.0 1.1.0 f6", "1.0 1.0.9 f5"), "a package of a kind this app can't read is left out");
        is(null, pick("1.1.0", 6, "2.0 1.1.0", "1.0 1.0.9"), "and when the list doesn't say the kind, it isn't guessed");
        is("1.0", pick("1.0.9", 5, "2.0 1.1.0", "1.0 -"), "no app_min: any app");
        is(null, pick("1.0.9", 5), "an empty list");
        is("true false true", ModVersions.tooNew("1.0.9", 5, "1.1.0", 1) + " " + ModVersions.tooNew("1.1.0", 5, "1.1.0", 5) + " " + ModVersions.tooNew("9", 5, "", 6), "too new by the app, by neither, by the package");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
