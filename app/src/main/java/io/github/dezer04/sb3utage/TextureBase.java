package io.github.dezer04.sb3utage;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Which base (the original Japanese game, or a translation patch) a texture pack was made for. A patch redraws many
 * UI textures, which changes their names: a pack made on the Japanese game misses those on the patch (of Sin-Nohara's
 * original Dolphin pack, 45 of 680 names still match on Full Indo 1.4.0), and one made on the patch misses them on the
 * Japanese game. The app ships a map per patch version, assets/texture_bases/<id>@<version>.bin, written at build
 * time by tools/u_texture_basemap.py from the disc's and the patched game's archives: the names only the disc has and
 * those only the patch has, each as the first 8 bytes of SHA-1 of the name, sorted. Plain Java (the Mods harness
 * tests it on a PC); the app opens the assets (TexturePacks).
 */
final class TextureBase {
    /** The original game's base tag (ModLayer.baseTag). */
    static final String JP = "jp";
    private static final byte[] MAGIC = "SB3UTB1\n".getBytes(StandardCharsets.US_ASCII);

    /** One map: the names only the disc has and those only the patch has. */
    static final class Map {
        final String tag;  // <id>@<version>
        final long[] discOnly;
        final long[] patchOnly;

        Map(String tag, long[] discOnly, long[] patchOnly) {
            this.tag = tag;
            this.discOnly = discOnly;
            this.patchOnly = patchOnly;
        }

        boolean discOnly(long h) { return Arrays.binarySearch(discOnly, h) >= 0; }
        boolean patchOnly(long h) { return Arrays.binarySearch(patchOnly, h) >= 0; }
    }

    static Map read(String tag, InputStream stream) throws IOException {
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(stream))) {
            final byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) throw new IOException("not a texture base map: " + tag);
            final int discs = in.readInt(), patches = in.readInt();
            if (discs < 0 || patches < 0 || discs > (1 << 22) || patches > (1 << 22)) {
                throw new IOException("damaged texture base map: " + tag);
            }
            final long[] disc = new long[discs], patch = new long[patches];
            for (int i = 0; i < discs; ++i) disc[i] = in.readLong();
            for (int i = 0; i < patches; ++i) patch[i] = in.readLong();
            Arrays.sort(disc);  // stored as unsigned order; binarySearch needs Java's signed order
            Arrays.sort(patch);
            return new Map(tag, disc, patch);
        }
    }

    /** A name (TextureNames.key) as the maps hold it: the first 8 bytes of its SHA-1, big-endian. */
    static long hash(String key) {
        try {
            final byte[] d = MessageDigest.getInstance("SHA-1").digest(key.getBytes(StandardCharsets.UTF_8));
            long h = 0;
            for (int i = 0; i < 8; ++i) h = (h << 8) | (d[i] & 0xFF);
            return h;
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** "full@1.4.0" -> "full". */
    static String id(String tag) {
        final int at = tag.indexOf('@');
        return at < 0 ? tag : tag.substring(0, at);
    }

    /** "full@1.4.0" -> "1.4.0". */
    static String version(String tag) {
        final int at = tag.indexOf('@');
        return at < 0 ? "" : tag.substring(at + 1);
    }

    /**
     * The shipped map for base `tag` among `available` (map names without .bin): that version's, else the newest of
     * that patch's (a patch's UI textures rarely change between versions), else the newest of its family's (Full Indo
     * for Full Indo + Sin-Nohara), else null (no map: no warning). The Japanese game has none of its own.
     */
    static String pick(String tag, Collection<String> available) {
        if (JP.equals(family(tag))) return null;
        if (available.contains(tag)) return tag;
        String best = newest(available, id(tag), false);
        return best != null ? best : newest(available, family(tag), true);
    }

    private static String newest(Collection<String> available, String want, boolean byFamily) {
        String best = null;
        for (String a : available) {
            if (!(byFamily ? family(a) : id(a)).equals(want)) continue;
            if (best == null || ModPackage.compareVersions(version(a), version(best)) > 0) best = a;
        }
        return best;
    }

    /** What a pack's names say about its base, against the base in use. */
    static final class Verdict {
        int otherBase;    // its names only the other base has: they can't show here
        int thisBase;     // its names only this base has
        boolean onPatch;  // the base in use is a patch (else the Japanese game)

        /** Most of its names that differ between the two bases are the other base's: made for it. */
        boolean madeForOther() { return otherBase >= 5 && otherBase > 2 * thisBase; }
    }

    /**
     * The pack's keys against the base in use: on a patch, its map's disc-only names are the other base's; on the
     * Japanese game, the patch-only names of the shipped maps are (and their disc-only names this base's).
     */
    static Verdict verdict(Set<String> keys, boolean onPatch, List<Map> maps) {
        final Verdict v = new Verdict();
        v.onPatch = onPatch;
        if (maps.isEmpty()) return v;
        for (String k : keys) {
            final long h = hash(k);
            boolean other = false, mine = false;
            for (Map m : maps) {
                other |= onPatch ? m.discOnly(h) : m.patchOnly(h);
                mine |= onPatch ? m.patchOnly(h) : m.discOnly(h);
            }
            if (other) ++v.otherBase;
            else if (mine) ++v.thisBase;
        }
        return v;
    }

    /**
     * A base tag ("jp", "<patch id>@<version>", or an .sb3umod's "textures_base") reduced to what decides the names:
     * "jp", or the patch id without "-sn" (Full Indo + Sin-Nohara is Full Indo's game files plus a texture pack).
     */
    static String family(String tag) {
        if (tag == null || tag.isEmpty() || JP.equals(tag)) return JP;
        final String id = id(tag);
        return id.endsWith("-sn") ? id.substring(0, id.length() - 3) : id;
    }

    /** The map names among asset file names. */
    static List<String> names(String[] files) {
        final List<String> out = new ArrayList<>();
        if (files == null) return out;
        for (String f : files) if (f.endsWith(".bin")) out.add(f.substring(0, f.length() - 4));
        return out;
    }
}
