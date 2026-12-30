package io.github.dezer04.sb3utage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * Why the mods are prepared now, for the player: players took a sheet that came again after an update for a fault. It
 * reads ModLayer.whyAnew's words for the log, all of them here (tools/sb3umod/PrepareReasonTest.java runs both).
 */
final class PrepareReason {
    private static final int MOST = 3;  // changes named; the others are counted

    private PrepareReason() {}

    /**
     * The sentences under "Preparing mods". `why`: ModLayer.whyAnew's answer; `nameOf`: a mod's shown name by its id, the id
     * itself when it has none; `before`: mods were prepared on this phone before.
     */
    static String words(String why, UnaryOperator<String> nameOf, boolean before) {
        final String once = ModPackage.t("Done once, until something changes again.");
        if (why.equals("there was none")) {
            return before ? ModPackage.t("What was prepared before is gone from the storage, so it is made again.") : once;
        }
        if (why.startsWith("nothing changed") || why.contains("can't be read")) {
            return ModPackage.t("Nothing changed since the last time. If this comes back at every start, send a log: More > Send Log to Telegram.");
        }
        final List<String> changed = new ArrayList<>();
        for (String part : why.split("; ")) {
            if (part.startsWith("the patch changed")) changed.add(ModPackage.t("the patch"));
            else if (part.startsWith("the game file")) changed.add(ModPackage.t("the game file"));
            else if (part.startsWith("the mods changed: their order")) changed.add(ModPackage.t("the order of the mods"));
            else if (part.startsWith("the mods changed")) mods(part, nameOf, changed);
            else changed.add(ModPackage.t("the app"));  // another version of it merges in another way
        }
        final int more = changed.size() - MOST;
        String list = String.join(", ", more > 0 ? changed.subList(0, MOST) : changed);
        if (more > 0) list += " " + String.format(ModPackage.t("and %d more"), more);
        return String.format(ModPackage.t("Changed: %s."), list) + " " + once;
    }

    /** " +azai 1.0.1 1a2b3c4d -azai 1.0 5e6f7a8b": the mods in it, one entry each. */
    private static void mods(String part, UnaryOperator<String> nameOf, List<String> out) {
        final Map<String, String[]> versions = new LinkedHashMap<>();  // id -> version before, version now
        final int colon = part.indexOf(':');
        for (String entry : (colon < 0 ? "" : part.substring(colon + 1)).split(" (?=[+-][a-z0-9_-]+ )")) {
            final String[] words = entry.trim().split(" ");
            if (words.length < 2 || words[0].length() < 2) continue;
            final String[] both = versions.computeIfAbsent(words[0].substring(1), k -> new String[2]);
            both[words[0].charAt(0) == '-' ? 0 : 1] = words.length > 2 ? words[1] : "";
        }
        for (Map.Entry<String, String[]> v : versions.entrySet()) {
            final String shown = nameOf.apply(v.getKey()).trim(), bare = shown.replaceFirst("\\s*\\([^()]*\\)$", "");
            final String name = bare.isEmpty() ? shown : bare, was = v.getValue()[0], now = v.getValue()[1];
            if (was == null) out.add(String.format(ModPackage.t("%s added"), name));
            else if (now == null) out.add(String.format(ModPackage.t("%s off"), name));
            else if (was.equals(now)) out.add(String.format(ModPackage.t("%s installed again"), name));
            else out.add(name + " " + was + " → " + now);
        }
        if (versions.isEmpty()) out.add(ModPackage.t("the mods"));
    }
}
