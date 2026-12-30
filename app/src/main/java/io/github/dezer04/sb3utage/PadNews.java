package io.github.dezer04.sb3utage;

/**
 * What GameActivity.nativePadNews tells of gamepads that came or went, as the lines the game shows. Pure Java
 * (tools/gamepad/PadNewsTest.java).
 */
final class PadNews {
    private PadNews() {}

    /** `news`: lines "+2|name" (connected, plays player 2), "+0|name" (connected, plays nobody), "-0|name" (gone). */
    static String text(String news) {
        final StringBuilder out = new StringBuilder();
        for (String line : news.split("\n")) {
            final int bar = line.indexOf('|');
            if (bar != 2 || line.length() < 4) continue;
            final String name = line.substring(3).trim();
            final char player = line.charAt(1);
            if (out.length() > 0) out.append('\n');
            out.append((line.charAt(0) == '-' ? ModPackage.t("Gamepad disconnected: {name}")
                    : player == '0' ? ModPackage.t("Gamepad: {name}")
                    : ModPackage.t("Gamepad: {name}, player {n}").replace("{n}", String.valueOf(player))).replace("{name}", name));
        }
        return out.toString();
    }
}
