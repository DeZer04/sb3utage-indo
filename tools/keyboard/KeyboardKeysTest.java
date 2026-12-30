package io.github.dezer04.sb3utage;

import java.util.List;
import java.util.Map;

/** The keyboard's keys as they are kept, written to the game's file and changed (KeyboardKeys). Run by keyboard_test.sh. */
public final class KeyboardKeysTest {
    private static int all, bad;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    private static String of(String kept, String action) { return String.valueOf(KeyboardKeys.parse(kept).get(action)); }

    public static void main(String[] args) {
        final Map<String, List<String>> usual = KeyboardKeys.parse("");
        // The default.
        is("[W] [S] [A] [D]", of("", "lstick_up") + " " + of("", "lstick_down") + " " + of("", "lstick_left") + " " + of("", "lstick_right"), "W A S D walk");
        is("[J] [K] [L] [Space, Backspace] [Left Shift, H]", of("", "classic_y") + " " + of("", "classic_x") + " " + of("", "classic_a") + " " + of("", "classic_b") + " " + of("", "classic_l"), "attack, skill, BASARA, jump, guard");
        is("[]", KeyboardKeys.twice(usual), "no key plays two buttons");
        int unknown = 0;
        for (List<String> keys : usual.values()) for (String key : keys) {
            boolean found = false;
            for (int code = 0; code < 300; ++code) found |= key.equals(KeyboardKeys.name(code));
            if (!found) ++unknown;
        }
        is(0, unknown, "every default key is one Android sends");
        is(23, usual.size() + 1, "every button of the runtime's list but HOME, which the game never gets");
        // Keys that must not reach the game.
        is("null null null null", KeyboardKeys.name(111) + " " + KeyboardKeys.name(140) + " " + KeyboardKeys.name(137) + " " + KeyboardKeys.name(24), "Esc, F10, F7 and the volume can't be chosen");
        is("true false false", KeyboardKeys.bound(usual, 38) + " " + KeyboardKeys.bound(usual, 54) + " " + KeyboardKeys.bound(usual, 141), "J is the game's, Z and F11 aren't");
        is("true true", KeyboardKeys.bound(usual, 66) + " " + KeyboardKeys.bound(usual, 23), "Enter and a remote's OK");
        // Changing.
        final String moved = KeyboardKeys.bind("", "classic_y", "K");
        is("[K] []", of(moved, "classic_y") + " " + of(moved, "classic_x"), "K for the attack: it leaves the skill");
        is("[W] [Left, Q]", of(moved, "lstick_up") + " " + of(moved, "rstick_left"), "the rest stays");
        is("", KeyboardKeys.bind(KeyboardKeys.bind(moved, "classic_y", "J"), "classic_x", "K"), "all put back: the default again");
        is("[]", of(KeyboardKeys.bind("", "minus", null), "minus"), "a button without a key");
        for (String key : new String[] {"=", ",", ";", "\\", "-", "Keypad +", "'"}) {
            is("[" + key + "]", of(KeyboardKeys.bind("", "classic_b", key), "classic_b"), "a sign as a key: " + key);
        }
        is(moved, KeyboardKeys.text(KeyboardKeys.parse(moved)), "kept and read again: the same");
        is(usual, KeyboardKeys.parse("nothing=Q\nclassic_a\n=\nclassic_zz=J\nclassic_y=+F1"), "what isn't ours is left out");
        is("[]", of("classic_a=F11", "classic_a"), "a key that can't be chosen isn't taken from the settings either");
        // What the game reads.
        final String toml = KeyboardKeys.toml(KeyboardKeys.bind("", "classic_b", "\\"));
        is(true, toml.startsWith("\n[keyboard]\n") && toml.contains("\nclassic_b = \"\\\\\"\n") && toml.contains("\nrstick_left = \"Left,Q\"\n") && toml.contains("\nclassic_x = \"K\"\n"), "Config.toml: a backslash, two keys, one");
        is(true, KeyboardKeys.toml(KeyboardKeys.bind("", "minus", null)).contains("\nminus = \"None\"\n"), "a button without a key");
        is(true, KeyboardKeys.live("").contains("classic_l=Left Shift,H\n") && KeyboardKeys.live("").contains("plus=Return,Keypad Enter\n"), "the running game gets the same");
        // A remote.
        is("162 163 159 161 259 259 38", KeyboardKeys.remoteKey(19) + " " + KeyboardKeys.remoteKey(20) + " " + KeyboardKeys.remoteKey(21) + " " + KeyboardKeys.remoteKey(22) + " "
                + KeyboardKeys.remoteKey(23) + " " + KeyboardKeys.remoteKey(66) + " " + KeyboardKeys.remoteKey(38), "a remote's arrows and OK go as keys of their own");
        final String remote = "up=Keypad (\ndown=Keypad )\nleft=Keypad ,\nright=Keypad =\nclassic_home=Help\n";
        is(true, KeyboardKeys.live("").endsWith(remote), "the D-pad and START, as ever");
        final String own = KeyboardKeys.bind(KeyboardKeys.bind("", "left", "4"), "plus", "P");
        is(true, KeyboardKeys.live(own).contains("\nleft=Keypad ,,4\n") && KeyboardKeys.live(own).endsWith("classic_home=Help\n") && KeyboardKeys.live(own).contains("\nplus=P\n"), "also when the player changes both");
        is("false false null", KeyboardKeys.bound(usual, 162) + " " + KeyboardKeys.bound(usual, 259) + " " + KeyboardKeys.name(161), "a keyboard's own keys of those names do nothing and can't be chosen");
        int most = 0;
        for (String line : KeyboardKeys.live(own).split("\n")) most = Math.max(most, line.split(",").length);
        is(true, most <= 3, "two keys at most (a comma is one's name)");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
