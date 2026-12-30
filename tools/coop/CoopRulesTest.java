package io.github.dezer04.sb3utage;

/** The co-op window's decisions (CoopRules). tools/coop/coop_test.sh */
final class CoopRulesTest {
    private static int bad, all;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    private static Object trouble(boolean host, int mhz, int dbm, int heat, boolean saver, int fps, int good) {
        final CoopRules.Phone p = new CoopRules.Phone();
        p.wifiMhz = mhz;
        p.wifiDbm = dbm;
        p.heat = heat;
        p.saver = saver;
        p.fps = fps;
        p.goodFps = good;
        return CoopRules.trouble(p, host);
    }

    public static void main(String[] args) {
        // Smoothness: words first, numbers under Advanced.
        is("0 0", CoopRules.frames(CoopRules.AUTO, false) + " " + CoopRules.frames(CoopRules.AUTO, true), "Auto leaves it to the runtime");
        is("2 2", CoopRules.frames(CoopRules.FAST, false) + " " + CoopRules.frames(CoopRules.FAST, true), "Fast Response");
        is("5 8", CoopRules.frames(CoopRules.STEADY, false) + " " + CoopRules.frames(CoopRules.STEADY, true), "Steadiest");
        for (int d : new int[] {2, 3, 4, 5, 6, 8}) is(d, CoopRules.frames(CoopRules.smoothness(d), true), d + " frames stay " + d);
        for (int d : new int[] {-3, 1, 9, 30, Integer.MIN_VALUE, Integer.MAX_VALUE}) is(0, CoopRules.smoothness(d), "a damaged value: Auto (" + d + ")");
        // Battles for two: 30 by the game itself, only a lower limit counts.
        is("30 30 30 20 15", CoopRules.battleFps(60) + " " + CoopRules.battleFps(45) + " " + CoopRules.battleFps(30) + " " + CoopRules.battleFps(20) + " " + CoopRules.battleFps(15), "what the FPS Limit leaves of them");
        is("[]", trouble(true, 5180, -50, 0, false, CoopRules.battleFps(60), 30), "an entry-level phone (30 recommended) with the limit off: battles are at 30 anyway");
        // The room chosen on the start screen, and the last one once more. A wish comes with an Intent: only known ones count.
        for (String w : new String[] {"host", "private", "public", "browse", "join", "code:K7QX2M", "seek:Rangga"}) is(w, CoopRules.wish(w), "a wish: " + w);
        for (String w : new String[] {null, "", "HOST", "code:", "code:K7QX2", "code:K7QX20", "code:k7qx2m", "code:K7QX2M ", "seek:", "seek:" + "x".repeat(90), "start"}) {
            is("", CoopRules.wish(w), "no wish: " + w);
        }
        is("private public seek:Budi", CoopRules.again("private", 0) + " " + CoopRules.again("public", Long.MAX_VALUE) + " " + CoopRules.again("seek:Budi", 9_000_000_000L), "the last room once more");
        is("code:K7QX2M", CoopRules.again("code:K7QX2M", 60_000), "a code a minute later");
        is("join join", CoopRules.again("code:K7QX2M", 16 * 60_000L) + " " + CoopRules.again("code:K7QX2M", -5), "an old code (or a clock set back): the page for a new one");
        is("", CoopRules.again("", 0) + CoopRules.again("browse", 0) + CoopRules.again("x", 0), "nothing to repeat");
        is("true false true false", CoopRules.internet("code:K7QX2M") + " " + CoopRules.internet("seek:Budi") + " " + CoopRules.internet("join") + " " + CoopRules.internet("host"), "which of them need the internet");
        // What will make it stutter: only what is known, the worst first.
        is("[]", trouble(true, 5180, -50, 0, false, 60, 60), "a phone with nothing wrong");
        is("[]", CoopRules.trouble(new CoopRules.Phone(), true), "a phone that tells nothing: nothing said");
        is("[SAVER, HOT, FPS, WEAK_WIFI, WIFI_24]", trouble(true, 2437, -80, 3, true, 60, 30), "all of it, for player 1");
        is("[SAVER, HOT, WEAK_WIFI, WIFI_24]", trouble(false, 2437, -80, 3, true, 60, 30), "player 2 is not told of the FPS Limit");
        is("[]", trouble(true, 0, -90, 1, false, 30, 60), "no Wi-Fi: its signal doesn't matter; warm isn't hot; a limit below is fine");
        is("[]", trouble(true, 5180, -127, -1, false, 60, 60), "a signal of -127 is no signal told");
        is("[WIFI_24]", trouble(true, 2412, 0, -1, false, 45, 45), "channel 1");
        is("[]", trouble(true, 5955, -60, 0, false, 60, 60), "6 GHz");
        final CoopRules.Phone slow = new CoopRules.Phone();
        slow.gxThread = false;
        is("[GX_THREAD] [GX_THREAD]", CoopRules.trouble(slow, true) + " " + CoopRules.trouble(slow, false), "GX Thread off slows either player's phone: both are told");
        slow.saver = true;
        slow.heat = 2;
        slow.fps = 60;
        slow.goodFps = 30;
        is("[SAVER, HOT, GX_THREAD, FPS]", CoopRules.trouble(slow, true), "after what the phone does to itself, before the pictures");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
