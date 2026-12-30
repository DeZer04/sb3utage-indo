package io.github.dezer04.sb3utage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A real keyboard's keys: which one presses each Classic Controller button. The runtime has them already, from the PC version
 * (keybinds.cpp, Config.toml [keyboard]: "classic_a = \"L\"", SDL's names of the keys, two at most); the defaults here are the
 * phone's own. Kept as lines "classic_a=L" (AppSettings.keyboardKeys, "" the default). Pure Java
 * (tools/keyboard/KeyboardKeysTest.java).
 */
final class KeyboardKeys {
    private KeyboardKeys() {}

    /** Config key, the button (as in Gamepad Buttons) or the direction, what it does, the default keys. */
    static final String[][] ACTIONS = {
        {"lstick_up", "L Stick Up", null, "W"}, {"lstick_down", "L Stick Down", null, "S"},
        {"lstick_left", "L Stick Left", null, "A"}, {"lstick_right", "L Stick Right", null, "D"},
        // The right hand: the attacks in the middle row, what needs more thought over them.
        {"classic_y", "□", "ATTACK", "J"}, {"classic_x", "△", "SKILL 1", "K"}, {"classic_a", "○", "BASARA", "L"},
        {"classic_r", "R1", "SKILL 3 (□+△)", "U"}, {"classic_zr", "R2", "OUGI", "I"}, {"classic_zl", "L2", "BOOST / DRIVE", "O"},
        // Backspace: "back" in the menus, where × cancels.
        {"classic_b", "×", "JUMP", "Space\nBackspace"}, {"classic_l", "L1", "GUARD", "Left Shift\nH"},
        // The arrows choose in menus (keyboard_menu.h). Q and E turn the camera without letting go of the attacks.
        {"rstick_up", "R Stick Up", null, "Up"}, {"rstick_down", "R Stick Down", null, "Down"},
        {"rstick_left", "R Stick Left", null, "Left\nQ"}, {"rstick_right", "R Stick Right", null, "Right\nE"},
        {"plus", "START", null, "Return\nKeypad Enter"}, {"minus", "SELECT", null, "Tab\nT"},
        {"up", "D-pad Up", null, ""}, {"down", "D-pad Down", null, ""}, {"left", "D-pad Left", null, ""},
        {"right", "D-pad Right", null, ""},
    };
    private static final int MOST_KEYS = 2;  // keybinds.h kKeysPerAction

    /** Android's key codes (android.view.KeyEvent) and SDL's names of the same keys. Not Esc (our menu) nor F1 to F12. */
    private static final Map<Integer, String> NAMES = new LinkedHashMap<>();
    static {
        for (int i = 0; i < 26; ++i) NAMES.put(29 + i, String.valueOf((char) ('A' + i)));  // KEYCODE_A
        for (int i = 0; i < 10; ++i) NAMES.put(7 + i, String.valueOf(i));                  // KEYCODE_0
        for (int i = 0; i < 10; ++i) NAMES.put(144 + i, "Keypad " + i);                    // KEYCODE_NUMPAD_0
        final Object[] more = {19, "Up", 20, "Down", 21, "Left", 22, "Right", 66, "Return", 23, "Return", 67, "Backspace", 61, "Tab",
            62, "Space", 59, "Left Shift", 60, "Right Shift", 113, "Left Ctrl", 114, "Right Ctrl", 57, "Left Alt", 58, "Right Alt",
            69, "-", 70, "=", 71, "[", 72, "]", 73, "\\", 74, ";", 75, "'", 68, "`", 55, ",", 56, ".", 76, "/", 115, "CapsLock",
            124, "Insert", 112, "Delete", 122, "Home", 123, "End", 92, "PageUp", 93, "PageDown", 154, "Keypad /", 155, "Keypad *",
            156, "Keypad -", 157, "Keypad +", 158, "Keypad .", 160, "Keypad Enter"};
        for (int i = 0; i < more.length; i += 2) NAMES.put((Integer) more[i], (String) more[i + 1]);
    }

    /** SDL's name of a key that can be chosen, null for any other. */
    static String name(int keyCode) { return NAMES.get(keyCode); }

    /** The key as its cap says it. */
    static String label(String name) {
        switch (name) {
            case "Up": return "↑";
            case "Down": return "↓";
            case "Left": return "←";
            case "Right": return "→";
            case "Return": return "Enter";
            case "Left Shift": return "Shift";
            case "Left Ctrl": return "Ctrl";
            case "Left Alt": return "Alt";
            default: return name;
        }
    }

    /** Every action with its keys, in ACTIONS' order: `kept`, or the default where it says nothing. */
    static Map<String, List<String>> parse(String kept) {
        final Map<String, List<String>> map = new LinkedHashMap<>();
        for (String[] action : ACTIONS) map.put(action[0], keys(action[3]));
        if (kept.trim().isEmpty()) return map;
        for (String line : kept.split("\n")) {
            final int eq = line.indexOf('=');
            if (eq <= 0 || !map.containsKey(line.substring(0, eq))) continue;
            // Two keys are two lines, the second with a +: every sign can be a key's own name, so none can stand between two.
            final List<String> now = map.get(line.substring(0, eq));
            final String key = line.substring(eq + 1);
            if (key.startsWith("+")) {
                if (NAMES.containsValue(key.substring(1)) && now.size() < MOST_KEYS) now.add(key.substring(1));
            } else {
                now.clear();
                if (NAMES.containsValue(key)) now.add(key);
            }
        }
        return map;
    }

    private static List<String> keys(String lines) {
        return lines.isEmpty() ? new ArrayList<>() : new ArrayList<>(java.util.Arrays.asList(lines.split("\n")));
    }

    /** As parse reads it; "" when it is the default. */
    static String text(Map<String, List<String>> map) {
        if (map.equals(parse(""))) return "";
        final StringBuilder out = new StringBuilder();
        for (Map.Entry<String, List<String>> e : map.entrySet()) {
            if (out.length() > 0) out.append('\n');
            out.append(e.getKey()).append('=').append(e.getValue().isEmpty() ? "" : e.getValue().get(0));
            for (int i = 1; i < e.getValue().size(); ++i) out.append('\n').append(e.getKey()).append("=+").append(e.getValue().get(i));
        }
        return out.toString();
    }

    /** `kept` with `key` (null: none) as the only one of `action`. A key plays one button: it leaves the one that had it. */
    static String bind(String kept, String action, String key) {
        final Map<String, List<String>> map = parse(kept);
        for (List<String> keys : map.values()) keys.remove(key);
        map.put(action, key == null ? new ArrayList<>() : new ArrayList<>(Collections.singletonList(key)));
        return text(map);
    }

    /** Whether the game gets this key; the runtime does things of the PC version's for some others (F7, F8, F10, F11). */
    static boolean bound(Map<String, List<String>> map, int keyCode) {
        final String name = name(keyCode);
        if (name == null) return false;
        for (List<String> keys : map.values()) if (keys.contains(name)) return true;
        return false;
    }

    /** Config.toml's [keyboard]. An empty value would mean the PC's default there: none is "None". */
    static String toml(String kept) {
        final StringBuilder out = new StringBuilder("\n[keyboard]\n");
        for (Map.Entry<String, List<String>> e : withRemote(kept).entrySet()) {
            out.append(e.getKey()).append(" = \"").append(value(e.getValue()).replace("\\", "\\\\").replace("\"", "\\\"")).append("\"\n");
        }
        return out.toString();
    }

    /** For the running game (GameActivity.nativeSetKeyboardKeys): "classic_a=L" lines, the keys as in the file. */
    static String live(String kept) {
        final StringBuilder out = new StringBuilder();
        for (Map.Entry<String, List<String>> e : withRemote(kept).entrySet()) out.append(e.getKey()).append('=').append(value(e.getValue())).append('\n');
        return out.toString();
    }

    private static final String REMOTE_OK = "classic_home";  // the game never gets HOME; START here (virtual_remote.cpp KeyboardIntent)

    /** What the game is given: the keys, and a remote's own before them. */
    private static Map<String, List<String>> withRemote(String kept) {
        final Map<String, List<String>> map = parse(kept);
        for (Object[] key : REMOTE) {
            final List<String> keys = map.computeIfAbsent((String) key[3], k -> new ArrayList<>());
            if (!keys.contains((String) key[2])) keys.add(0, (String) key[2]);
        }
        return map;
    }

    private static String value(List<String> keys) { return keys.isEmpty() ? "None" : String.join(",", keys); }

    /**
     * A remote has arrows and OK, and no letters. They stay what they always were in the game, the D-pad and START, whatever the
     * keyboard's keys are: they go to it as five keys no keyboard is used for (Android's code, SDL's name, the action).
     */
    private static final Object[][] REMOTE = {{19, 162, "Keypad (", "up"}, {20, 163, "Keypad )", "down"}, {21, 159, "Keypad ,", "left"},
        {22, 161, "Keypad =", "right"}, {23, 259, "Help", REMOTE_OK}, {66, 259, "Help", REMOTE_OK}};

    /** The key a remote's `keyCode` goes to the game as; the same code when it is none of those. */
    static int remoteKey(int keyCode) {
        for (Object[] key : REMOTE) if ((Integer) key[0] == keyCode) return (Integer) key[1];
        return keyCode;
    }

    /** Keys that two buttons have. */
    static Set<String> twice(Map<String, List<String>> map) {
        final Set<String> seen = new HashSet<>(), twice = new HashSet<>();
        for (List<String> keys : map.values()) for (String key : keys) if (!seen.add(key)) twice.add(key);
        return twice;
    }
}
