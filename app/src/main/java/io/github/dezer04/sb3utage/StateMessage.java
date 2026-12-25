package io.github.dezer04.sb3utage;

import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What the player reads when the game refuses to load a save state: one sentence a reason, all of them here. */
final class StateMessage {
    /** "<mod id>/<character id>", as the game names an extra character. */
    private static final Pattern CHARACTER = Pattern.compile("([a-z0-9_-]+)/[a-z0-9_-]+");

    private StateMessage() {}

    /**
     * The sentence for a refused load. detail, code: the third and fourth part of nativeStateResult's answer (code "" for a
     * reason without one; runtime/src/hle/utage_roster_state.inc, CarryCheck). nameOf: the shown name of a mod by its id;
     * the id itself when it has none.
     */
    static String loadRefused(String detail, String code, UnaryOperator<String> nameOf) {
        switch (code) {
            case "roster-old":
            case "roster-app":
                return String.format(Tr.t("This state was made with another app version while %s was fighting, so it can't be loaded."),
                        character(detail, nameOf));
            case "roster-newer":
                return Tr.t("This state was made with a newer app version. Update the app first.");
            case "roster-missing":
                return String.format(Tr.t("This state needs %s. Install the character and turn it on in the Mods tab, then try again."),
                        character(detail, nameOf));
            case "roster-version":
                return String.format(Tr.t("This state was made with another version of %s, so it can't be loaded."),
                        character(detail, nameOf));
            default:
                // Compared before the characters (savestate.cpp Request), so also after a mod was updated, switched off or removed.
                return detail.startsWith("the state belongs to patch ")
                        ? Tr.t("This state was made with another patch or other mods, so it can't be loaded.")
                        : Tr.t("The state can't be loaded.");
        }
    }

    /**
     * The shown name of the character `detail` speaks of, never its key: the mod's title without a "(where from)" at its end;
     * "an extra character" when no name is known.
     */
    private static String character(String detail, UnaryOperator<String> nameOf) {
        final Matcher key = CHARACTER.matcher(detail);
        if (key.find()) {
            final String id = key.group(1), name = nameOf.apply(id);
            if (name != null && !name.trim().isEmpty() && !name.equals(id)) {
                final String bare = name.trim().replaceFirst("\\s*\\([^()]*\\)$", "");
                return bare.isEmpty() ? name.trim() : bare;
            }
        }
        return Tr.t("an extra character");
    }
}
