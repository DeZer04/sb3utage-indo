package io.github.dezer04.sb3utage;

/** When the heat message is shown (HeatNotice). Run by heat_notice_test.sh. */
public final class HeatNoticeTest {
    private static int all, bad;

    /** `steps`: "second:stage", with "m" behind it while a menu is open. Gives the seconds at which it is shown. */
    private static void is(String want, String steps, String what) {
        final HeatNotice notice = new HeatNotice();
        final StringBuilder got = new StringBuilder();
        for (String step : steps.split(" ")) {
            final String[] part = step.replace("m", "").split(":");
            if (notice.look(Integer.parseInt(part[1]), !step.endsWith("m"), 5_000_000L + Long.parseLong(part[0]) * 1000)) got.append(part[0]).append(' ');
        }
        ++all;
        final boolean good = want.equals(got.toString().trim());
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": shown at " + got + ", wanted " + want));
    }

    /** The stages at which the message is true. */
    private static void both(String want, int fpsLimit, float lines, String what) {
        final StringBuilder got = new StringBuilder();
        for (int stage = 0; stage <= 3; ++stage) if (HeatNotice.lowersBoth(stage, fpsLimit, lines)) got.append(stage).append(' ');
        ++all;
        final boolean good = want.equals(got.toString().trim());
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": stages " + got + ", wanted " + want));
    }

    public static void main(String[] args) {
        is("", "0:0 10:0 20:0", "a cool phone: nothing");
        is("20", "0:0 10:0 20:1 30:1 40:1", "it begins: once");
        is("20", "0:0 20:1 30:2 40:3 50:2 60:1", "up and down its stages: not again");
        is("10", "0:0 10:3 20:3", "straight to the third stage");
        is("0", "0:2 10:2", "hot from the first look on");
        is("10", "10:1 70:0 80:1 600:0 609:1 610:1 900:1", "begun again within ten minutes: nothing, and not later either while it goes on");
        is("10 610", "10:1 70:0 610:1", "ten minutes later: again");
        is("10 700", "10:1 70:0 80:1 200:0 700:2", "the ten minutes count from the message, not from what was left out");
        is("40", "0:0 10:1m 20:1m 30:2m 40:2 50:2", "the menu is open: shown once it is closed");
        is("", "0:0 10:1m 20:1m 30:0m 40:0", "cooled down before the menu was closed: nothing");
        is("60", "0:0 10:1m 30:0m 50:1m 60:1", "begun twice behind the menu: once");
        is("30", "0:0 10:0 20:0 30:2", "out of a room (0 there) with a hot phone: it begins now");
        both("2 3", 60, 480, "no limit, 1x: from the second stage on");
        both("2 3", 60, 720, "1.5x");
        both("2 3", 50, 480, "a limit of 50");
        both("3", 45, 480, "a limit of 45: only the third stage goes under it");
        both("3", 40, 480, "a limit of 40");
        both("", 30, 480, "a limit of 30: never lowered");
        both("", 60, 360, "0.75x: the guard leaves the resolution");
        both("", 30, 240, "Lightest and Light: nothing is lowered at any stage");
        both("", 30, 360, "and Light on a better GPU");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
