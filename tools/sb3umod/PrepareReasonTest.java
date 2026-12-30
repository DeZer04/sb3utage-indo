package io.github.dezer04.sb3utage;

/** What the player reads for each of ModLayer.whyAnew's answers; the answers themselves are LayerTest's. tools/sb3umod/layer_test.sh */
final class PrepareReasonTest {
    private static int bad, all;
    private static final String ONCE = "Done once, until something changes again.";

    private static String name(String id) {
        return id.equals("azai") ? "Azai Nagamasa (Basara 4 Sumeragi)" : id.equals("red") ? "Red Cape" : id;
    }

    private static void is(String want, String why, boolean before) {
        ++all;
        final String got = PrepareReason.words(why, PrepareReasonTest::name, before);
        if (!got.equals(want)) ++bad;
        System.out.println((got.equals(want) ? "ok   " : "FAIL ") + why + ": " + got + (got.equals(want) ? "" : "\n     wanted " + want));
    }

    public static void main(String[] args) {
        is(ONCE, "there was none", false);
        is("What was prepared before is gone from the storage, so it is made again.", "there was none", true);
        is("Changed: Azai Nagamasa 0.96 → 0.97. " + ONCE, "the mods changed: +azai 0.97 99998888 -azai 0.96 11112222", true);
        is("Changed: Azai Nagamasa installed again. " + ONCE, "the mods changed: +azai 0.96 99998888 -azai 0.96 11112222", true);
        is("Changed: Red Cape added. " + ONCE, "the mods changed: +red 1.0 55556666", true);
        is("Changed: old-one off. " + ONCE, "the mods changed: -old-one 1.0 55556666", true);
        is("Changed: the patch. " + ONCE, "the patch changed: jp -> full@1.4.0", true);
        is("Changed: the patch, Red Cape added. " + ONCE, "the patch changed: jp -> full@1.4.0; the mods changed: +red 1.0 55556666", true);
        is("Changed: the order of the mods. " + ONCE, "the mods changed: their order", true);
        is("Changed: the mods. " + ONCE, "the mods changed", true);
        is("Changed: a added, b added, c off and 2 more. " + ONCE, "the mods changed: +a 1 x +b 1 x -c 1 x -d 1 x -e 1 x", true);
        is("Changed: Red Cape added. " + ONCE, "the mods changed: +red  55556666", true);  // a mod without a version
        is("Changed: the game file. " + ONCE, "the game file changed (size and date 100 7 -> 5 5)", true);
        is("Changed: the game file. " + ONCE, "the game file was chosen anew", true);
        is("Changed: the app. " + ONCE, "the rule of signed mods changed (all 7c7d -> all 1111)", true);
        is("Changed: the app. " + ONCE, "this app merges in another way", true);
        final String nothing = "Nothing changed since the last time. If this comes back at every start, send a log: More > Send Log to Telegram.";
        is(nothing, "its layer.json can't be read (8 B)", true);
        is(nothing, "nothing changed (?)", true);
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
