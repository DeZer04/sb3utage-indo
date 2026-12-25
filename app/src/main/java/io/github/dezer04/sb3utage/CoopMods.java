package io.github.dezer04.sb3utage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The mods of a co-op room: exactly what a player plays, as the phones tell each other (runtime NetplayCompat::Mod), and
 * whether this phone could play the same. The order counts: a higher mod wins over the ones below it, so the same mods in
 * another order can be another game. Orders that can't are told as one (ModLayer.canonical).
 * Plain Java: the PC test harness runs it as it is.
 */
final class CoopMods {
    /** Nothing played, told as such: "" would say that it isn't known. */
    static final String NONE = "none";
    /** The hexadecimal digits of a SHA-256 the room compares: the first 16 of its 32 bytes. */
    private static final int DIGITS = 32;

    private CoopMods() {}

    static final class Mod {
        final String id, version, sha;

        Mod(String id, String version, String sha) {
            this.id = id;
            this.version = version;
            this.sha = sha.length() > DIGITS ? sha.substring(0, DIGITS) : sha;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Mod && id.equals(((Mod) o).id) && version.equals(((Mod) o).version) && sha.equals(((Mod) o).sha);
        }

        @Override
        public int hashCode() { return id.hashCode() * 31 + sha.hashCode(); }
    }

    /** What keeps this phone from playing one of player 1's mods. */
    enum Why { MISSING, OLDER, NEWER, OTHER_FILE }

    static final class Need {
        final Mod theirs;
        final String ours;  // this phone's version, "" without the mod
        final Why why;

        Need(Mod theirs, String ours, Why why) {
            this.theirs = theirs;
            this.ours = ours;
            this.why = why;
        }
    }

    /** The list as text (BASARA_MODS_SET): "id<tab>version<tab>SHA-256" a line, the top mod first. */
    static String text(List<Mod> mods) {
        if (mods.isEmpty()) return NONE;
        final StringBuilder s = new StringBuilder();
        for (Mod m : mods) s.append(m.id).append('\t').append(m.version).append('\t').append(m.sha).append('\n');
        return s.toString();
    }

    /** text() back; null when it isn't one: not known, or not from an app that says it. It may come from another phone. */
    static List<Mod> parse(String text) {
        if (text == null || text.isEmpty()) return null;
        final List<Mod> mods = new ArrayList<>();
        if (NONE.equals(text)) return mods;
        for (String line : text.split("\n")) {
            final String[] parts = line.split("\t", -1);
            if (parts.length != 3 || !parts[0].matches(ModPackage.ID) || !parts[2].matches("[0-9a-f]{" + DIGITS + ",64}")) return null;
            final Mod mod = new Mod(parts[0], parts[1], parts[2]);
            for (Mod m : mods) if (m.id.equals(mod.id)) return null;
            mods.add(mod);
        }
        return mods.isEmpty() ? null : mods;
    }

    /** What this phone lacks to play `theirs`; `installed` has every mod on it by id, ticked or not. */
    static List<Need> needs(List<Mod> theirs, Map<String, Mod> installed) {
        final List<Need> needs = new ArrayList<>();
        for (Mod t : theirs) {
            final Mod ours = installed.get(t.id);
            if (ours == null) {
                needs.add(new Need(t, "", Why.MISSING));
            } else if (!ours.equals(t)) {
                final int by = ModPackage.compareVersions(ours.version, t.version);
                needs.add(new Need(t, ours.version, by < 0 ? Why.OLDER : by > 0 ? Why.NEWER : Why.OTHER_FILE));
            }
        }
        return needs;
    }
}
