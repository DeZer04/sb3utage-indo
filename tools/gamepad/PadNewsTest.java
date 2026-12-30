package io.github.dezer04.sb3utage;

/** The lines the game shows for gamepads that come and go (PadNews). Run by gamepad_test.sh. */
public final class PadNewsTest {
    private static int all, bad;

    private static void is(String want, String news, String what) {
        ++all;
        final String got = PadNews.text(news);
        final boolean good = want.equals(got);
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + ", wanted " + want));
    }

    public static void main(String[] args) {
        is("Gamepad: Xbox Wireless Controller, player 1", "+1|Xbox Wireless Controller", "player 1's");
        is("Gamepad: Wireless Controller, player 2", "+2|Wireless Controller", "player 2's");
        is("Gamepad: Third", "+0|Third", "one that plays nobody");
        is("Gamepad disconnected: Wireless Controller", "-1|Wireless Controller", "gone");
        is("Gamepad: A, player 1\nGamepad: B, player 2", "+1|A\n+2|B", "two at the start");
        is("Gamepad: Pad | {n}, player 1", "+1|Pad | {n}", "a name with signs of our own");
        is("", "", "nothing");
        is("", "x\n+\n|1\n+1|", "what isn't ours is left out");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
