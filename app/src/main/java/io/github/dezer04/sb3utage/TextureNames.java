package io.github.dezer04.sb3utage;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Texture replacement names and the order texture packs play in, in plain Java (no Android types: the Mods harness
 * tests it on a PC). The names are read as aurora's texture_replacement_util.hpp parse_name reads them.
 */
final class TextureNames {
    private TextureNames() {}

    /**
     * tex1_<w>x<h>[_m]_<hash>[_<palette hash>]_<format>.png|.dds once "_arb" is taken out (Dolphin's arbitrary-mipmap
     * tag, anywhere in the name). "$" stands for any hash.
     */
    private static final Pattern NAME = Pattern.compile(
            "(?i)tex1_[1-9]\\d*x[1-9]\\d*_(m_)?([0-9a-f]{1,16}|\\$)(_([0-9a-f]{1,16}|\\$))?_\\d+\\.(png|dds)");
    private static final String ARB = "_arb";

    /** The name without Dolphin's "_arb" (the last one, as Dolphin takes it out). */
    private static String withoutArb(String name) {
        final int arb = name.toLowerCase(Locale.ROOT).lastIndexOf(ARB);
        return arb < 0 ? name : name.substring(0, arb) + name.substring(arb + ARB.length());
    }

    /** A replacement the game can match (not a _mipN level file). */
    static boolean isTextureName(String name) {
        return NAME.matcher(withoutArb(name)).matches();
    }

    /**
     * The texture a file replaces: lower case, without the extension, "_arb" and "_m" (the game matches with and
     * without them), so a .png and a .dds, a dump and a Dolphin or Mod Studio file of one texture are one key.
     */
    static String key(String fileName) {
        String s = withoutArb(fileName);
        final int dot = s.lastIndexOf('.');
        if (dot >= 0) s = s.substring(0, dot);
        s = s.toLowerCase(Locale.ROOT);
        return s.replaceFirst("^(tex1_\\d+x\\d+)_m_", "$1_");
    }

    // --- the order packs play in ----------------------------------------------------------------------------------

    static final int MOD_FILE = 0, FOLDER = 1, PATCH = 2;

    /** One texture pack as the game gets it: an .sb3umod mod's, a texture mod folder, or the patch's. */
    static final class Layer {
        final String id;     // folder name (or "*") for a texture mod folder, the folder's full path otherwise
        final String path;   // what the game is told (BASARA_TEXTURE_PACKS line)
        final int kind;
        final String label;  // shown to the player

        Layer(String id, String path, int kind, String label) {
            this.id = id;
            this.path = path;
            this.kind = kind;
            this.label = label;
        }
    }

    /**
     * The player's choices win: the .sb3umod mods' packs (top mod first), then the ticked texture mod folders in the
     * player's order, then the active patch's textures. The HD cache comes after all of them (aurora index_all).
     */
    static List<Layer> order(List<Layer> modFiles, List<Layer> folders, Layer patch) {
        final List<Layer> out = new ArrayList<>(modFiles);
        out.addAll(folders);
        if (patch != null) out.add(patch);
        return out;
    }

    /** BASARA_TEXTURE_PACKS: one pack a line, first wins (aurora index_all, try_emplace). */
    static String envValue(List<Layer> layers) {
        final StringBuilder out = new StringBuilder();
        for (Layer l : layers) out.append(l.path).append('\n');
        return out.toString();
    }

    /**
     * Of each layer, how many of its textures a layer before it already replaces (that one shows), and by which
     * layers. Layers without keys yet count 0.
     */
    static Map<String, Integer> overridden(List<Layer> layers, Map<String, Set<String>> keys) {
        final Map<String, Integer> out = new HashMap<>();
        final Set<String> taken = new HashSet<>();
        for (Layer l : layers) {
            final Set<String> k = keys.get(l.id);
            if (k == null) continue;
            int n = 0;
            for (String key : k) if (!taken.add(key)) ++n;
            out.put(l.id, n);
        }
        return out;
    }
}
