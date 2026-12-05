package io.github.dezer04.sb3utage;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Texture mods: each folder in Textures/ is one mod (Dump/ is not), and the files left directly in Textures/ are one
 * more, LOOSE. Settings > Textures ticks them and puts them in order. The game gets, first wins, in
 * BASARA_TEXTURE_PACKS (aurora texture_replacement.cpp index_all): the .sb3umod mods' texture packs, the ticked
 * texture mods in the player's order, then the active patch's own textures (TextureNames.order): the player's choices
 * win over the patch.
 */
final class TexturePacks {
    private TexturePacks() {}

    /** The files directly in Textures/, as the game is told them. */
    static final String LOOSE = "*";

    static final class Pack {
        final String name;  // folder name, or LOOSE
        boolean on;

        Pack(String name, boolean on) {
            this.name = name;
            this.on = on;
        }
    }

    static boolean isTextureName(String name) {
        return TextureNames.isTextureName(name);
    }

    private static boolean isImage(String name) {
        final String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".dds");
    }

    /** Not Dump (dumps and snapshots, in subfolders too) and not a dot folder (an import unpacking, TextureImport). */
    private static boolean isPackFolder(File f) {
        return f.isDirectory() && !f.getName().startsWith(".") && !f.getName().equalsIgnoreCase("Dump");
    }

    /**
     * The saved order and ticks ("1|name" or "0|name" per line) with what is in `root` now: a mod no
     * longer there is dropped, a new one is added at the bottom, not ticked: the player turns it on.
     */
    static List<Pack> load(AppSettings settings, File root) {
        final List<String> found = new ArrayList<>();
        final File[] children = root == null ? null : root.listFiles();
        boolean loose = false;
        if (children != null) {
            java.util.Arrays.sort(children);
            for (File f : children) {
                if (isPackFolder(f)) found.add(f.getName());
                else if (f.isFile() && isImage(f.getName())) loose = true;
            }
        }
        if (loose) found.add(LOOSE);
        final List<Pack> packs = new ArrayList<>();
        for (String line : settings.texturePacks().split("\n")) {
            if (line.length() < 3 || line.charAt(1) != '|') continue;
            final String name = line.substring(2);
            if (found.remove(name)) packs.add(new Pack(name, line.charAt(0) == '1'));
        }
        for (String name : found) packs.add(new Pack(name, false));
        return packs;
    }

    static void save(AppSettings settings, List<Pack> packs) {
        final StringBuilder out = new StringBuilder();
        for (Pack p : packs) out.append(p.on ? '1' : '0').append('|').append(p.name).append('\n');
        settings.setTexturePacks(out.toString());
    }

    // --- what the game plays ------------------------------------------------------------------------------------

    /** The .sb3umod mods' texture packs (Mods.texturePacks: only of the mods the layer took), top mod first. */
    static List<TextureNames.Layer> modFileLayers(android.content.Context context, AppSettings settings) {
        final List<TextureNames.Layer> out = new ArrayList<>();
        for (File pack : Mods.texturePacks(context, settings)) {
            final Mods.Installed mod = Mods.installed(pack.getParentFile().getName());
            final String path = pack.getAbsolutePath();
            out.add(new TextureNames.Layer(path, path, TextureNames.MOD_FILE,
                    mod != null ? mod.name() : pack.getParentFile().getName()));
        }
        return out;
    }

    /** The ticked texture mod folders, in the player's order (none while Use Texture Mods is off). */
    static List<TextureNames.Layer> folderLayers(AppSettings settings, File root, List<Pack> packs) {
        final List<TextureNames.Layer> out = new ArrayList<>();
        if (!settings.customTextures() || root == null) return out;
        for (Pack p : packs) {
            if (!p.on) continue;
            final boolean loose = p.name.equals(LOOSE);
            out.add(new TextureNames.Layer(p.name, loose ? LOOSE : new File(root, p.name).getAbsolutePath(),
                    TextureNames.FOLDER, loose ? Tr.t("(Loose files)") : p.name));
        }
        return out;
    }

    /** The active patch's own textures (GamePatch.textures), played with the patch, Use Texture Mods on or off. */
    static TextureNames.Layer patchLayer(AppSettings settings) {
        final String active = settings.activePatch();
        final File dir = GamePatch.textures(active);
        if (dir == null) return null;
        final GamePatch.Info info = GamePatch.installed(active);
        final String path = dir.getAbsolutePath();
        return new TextureNames.Layer(path, path, TextureNames.PATCH, info != null ? info.name : active);
    }

    /** Every pack the game plays, in its order: .sb3umod mods, ticked texture mods, the patch's textures. */
    static List<TextureNames.Layer> layers(android.content.Context context, AppSettings settings, File root,
                                           List<Pack> packs) {
        return TextureNames.order(modFileLayers(context, settings), folderLayers(settings, root, packs),
                patchLayer(settings));
    }

    /** BASARA_TEXTURE_PACKS, at the start and again by Reload Textures (TextureTools). */
    static String gamePacks(android.content.Context context, AppSettings settings, File root) {
        final List<Pack> packs = root != null ? load(settings, root) : new ArrayList<>();
        return TextureNames.envValue(layers(context, settings, root, packs));
    }

    // --- what is in each pack -----------------------------------------------------------------------------------

    /** What a scan found in one mod (or in the loose files, or a pack outside Textures/). */
    static final class Info {
        int valid;           // names the game can match
        int bad;             // .png/.dds whose name it cannot match
        String badSample;    // one of them, to show
        int duplicates;      // the same texture twice in this mod (png + dds, or two folders)
        int dds;             // real .dds files (unpacked while loading on a GPU without BC textures)
        int renamed;         // .dds files that are PNG inside (Dolphin reads by content, so do we)
        int unreadable;      // named right, but neither PNG nor DDS inside (often a JPEG): skipped
        String unreadableSample;
        int seen = -1;       // of `valid`, how many the game has shown (names in Dump/); -1: no dump
        long bytes;          // size of the valid files
        final java.util.Set<String> keys = new java.util.HashSet<>();
        List<TextureBase.Map> verdictMaps;  // what `verdict` was worked out against (TexturePacks.verdict)
        TextureBase.Verdict verdict;
    }

    /** Per mod (folder name, or a pack's full path), filled off the UI thread (mods hold thousands of files). */
    private static final Map<String, Info> infos = new ConcurrentHashMap<>();
    private static volatile boolean counting;
    private static volatile boolean rootScanned;
    /** Archives left in Textures/ (a mod not unpacked yet), and the names in Dump/. */
    private static volatile List<String> archives = new ArrayList<>();
    private static volatile java.util.Set<String> dumpKeys = new java.util.HashSet<>();

    /** null while not scanned yet. */
    static Info info(String name) {
        return infos.get(name);
    }

    /** -1 while not counted yet. */
    static int count(String name) {
        final Info i = infos.get(name);
        return i == null ? -1 : i.valid;
    }

    static List<String> archives() { return archives; }

    static void recount() {
        infos.clear();
        rootScanned = false;
        baseLoaded = null;
    }

    /** Of each layer, how many of its textures a layer before it already replaces (that one shows). */
    static Map<String, Integer> overridden(List<TextureNames.Layer> layers) {
        final Map<String, java.util.Set<String>> keys = new java.util.HashMap<>();
        for (TextureNames.Layer l : layers) {
            final Info i = infos.get(l.id);
            if (i != null) keys.put(l.id, i.keys);
        }
        return TextureNames.overridden(layers, keys);
    }

    /**
     * Counts what is missing (the packs in Textures/, and the .sb3umod and patch packs among `layers`, by full path),
     * loads the base maps for the patch in use, then runs `done` on the UI thread (only when something was done).
     */
    static void countMissing(android.app.Activity activity, File root, List<Pack> packs,
                             List<TextureNames.Layer> layers, Runnable done) {
        if (counting) return;
        final AppSettings settings = new AppSettings(activity);
        final List<String> missing = new ArrayList<>();
        if (root != null) for (Pack p : packs) if (!infos.containsKey(p.name)) missing.add(p.name);
        final List<String> missingOthers = new ArrayList<>();
        for (TextureNames.Layer l : layers) {
            if (l.kind != TextureNames.FOLDER && !infos.containsKey(l.id)) missingOthers.add(l.id);
        }
        final String tag = baseTag(settings);
        final boolean needBase = !tag.equals(baseLoaded);
        if (missing.isEmpty() && missingOthers.isEmpty() && (rootScanned || root == null) && !needBase) return;
        counting = true;
        final android.content.Context app = activity.getApplicationContext();
        new Thread(() -> {
            if (needBase) loadBase(app, tag);
            if (!rootScanned && root != null) {
                final List<String> zips = new ArrayList<>();
                final File[] children = root.listFiles();
                if (children != null) {
                    for (File f : children) {
                        final String n = f.getName().toLowerCase(java.util.Locale.ROOT);
                        if (f.isFile() && (n.endsWith(".zip") || n.endsWith(".rar") || n.endsWith(".7z"))) {
                            zips.add(f.getName());
                        }
                    }
                }
                final java.util.Set<String> dump = new java.util.HashSet<>();
                collectKeys(new File(root, "Dump"), dump);
                archives = zips;
                dumpKeys = dump;
                rootScanned = true;
            }
            for (String name : missing) {
                final Info i = new Info();
                if (name.equals(LOOSE)) scan(root, false, i);
                else scan(new File(root, name), true, i);
                noteSeen(i);
                infos.put(name, i);
            }
            for (String path : missingOthers) {
                final Info i = new Info();
                scan(new File(path), true, i);
                noteSeen(i);
                infos.put(path, i);
            }
            activity.runOnUiThread(() -> {
                counting = false;
                if (!activity.isFinishing()) done.run();
            });
        }, "texture-pack-count").start();
    }

    private static void noteSeen(Info i) {
        if (dumpKeys.isEmpty()) return;
        i.seen = 0;
        for (String k : i.keys) if (dumpKeys.contains(k)) ++i.seen;
    }

    /** The texture a file replaces: TextureNames.key (lower case, no extension, no _m or _arb). */
    private static String key(String fileName) {
        return TextureNames.key(fileName);
    }

    private static void collectKeys(File dir, java.util.Set<String> out) {
        final File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) collectKeys(f, out);
            else if (isTextureName(f.getName())) out.add(key(f.getName()));
        }
    }

    // --- the base a pack was made for (TextureBase) ------------------------------------------------------------

    /** The base tag the maps were loaded for, and the maps (empty: no map for this base). */
    private static volatile String baseLoaded;
    private static volatile List<TextureBase.Map> baseMaps = Collections.emptyList();
    private static volatile boolean baseOnPatch;

    /** The base the game plays now: "jp", or "<patch id>@<version>" (ModLayer.baseTag); "" for a hand-made patch. */
    static String baseTag(AppSettings settings) {
        final String active = settings.activePatch();
        if (active.isEmpty()) return TextureBase.JP;
        if (GamePatch.MANUAL.equals(active)) return "";
        final GamePatch.Info info = GamePatch.installed(active);
        return info == null ? TextureBase.JP : ModLayer.baseTag(active, info.version);
    }

    private static final String MAPS = "texture_bases";

    /** Off the UI thread: the maps for base `tag` (that patch's; on the Japanese game, every patch's). */
    private static void loadBase(android.content.Context context, String tag) {
        final List<TextureBase.Map> maps = new ArrayList<>();
        try {
            final List<String> available = TextureBase.names(context.getAssets().list(MAPS));
            final List<String> wanted = new ArrayList<>();
            if (TextureBase.JP.equals(tag)) {
                wanted.addAll(available);
            } else if (!tag.isEmpty()) {
                final String pick = TextureBase.pick(tag, available);
                if (pick != null) wanted.add(pick);
            }
            for (String name : wanted) {
                try (java.io.InputStream in = context.getAssets().open(MAPS + "/" + name + ".bin")) {
                    maps.add(TextureBase.read(name, in));
                }
            }
        } catch (java.io.IOException e) {
            android.util.Log.w("Basara", "texture base maps: " + e.getMessage());
            maps.clear();
        }
        baseOnPatch = !TextureBase.JP.equals(tag);
        baseMaps = maps;
        baseLoaded = tag;
    }

    /**
     * What a pack's names say about its base against the base in use, or null while the maps are not loaded or there
     * is none for this base (a hand-made patch, a patch the app has no map for).
     */
    static TextureBase.Verdict verdict(Info i) {
        final List<TextureBase.Map> maps = baseMaps;
        if (i == null || baseLoaded == null || maps.isEmpty()) return null;
        synchronized (i) {  // kept per pack until the maps change: a redraw asks several times
            if (i.verdictMaps != maps) {
                i.verdict = TextureBase.verdict(i.keys, baseOnPatch, maps);
                i.verdictMaps = maps;
            }
            return i.verdict;
        }
    }

    /** "⚠ for the Japanese game" / "⚠ for the Indo patch", or null when the pack fits the base in use. */
    static String baseShort(Info i) {
        final TextureBase.Verdict v = verdict(i);
        if (v == null || !v.madeForOther()) return null;
        return v.onPatch ? Tr.t("⚠ for the Japanese game") : Tr.t("⚠ for the Indo patch");
    }

    /** One sentence on a pack made for the other base, or null. */
    static String baseWarning(Info i, String label) {
        final TextureBase.Verdict v = verdict(i);
        if (v == null || !v.madeForOther()) return null;
        return v.onPatch
                ? String.format(java.util.Locale.ROOT, Tr.t("⚠ %s was made for the Japanese game: %d of its textures "
                        + "are ones the patch in use redrew, so they can't show here."), label, v.otherBase)
                : String.format(java.util.Locale.ROOT, Tr.t("⚠ %s was made for the Indo patch: %d of its textures are "
                        + "the patch's own and show only with it on."), label, v.otherBase);
    }

    /**
     * For an .sb3umod with textures: what its names say about its base, else its declared bases ("textures_base")
     * against the base in use. null when they fit.
     */
    static String modBaseWarning(List<String> declared, File textures) {
        final Info i = textures != null ? infos.get(textures.getAbsolutePath()) : null;
        final TextureBase.Verdict v = verdict(i);
        if (v != null && v.madeForOther()) {
            return v.onPatch
                    ? String.format(java.util.Locale.ROOT, Tr.t("Its textures were made for the Japanese game: %d "
                            + "can't show on this patch."), v.otherBase)
                    : String.format(java.util.Locale.ROOT, Tr.t("Its textures were made for the Indo patch: %d show "
                            + "only with it on."), v.otherBase);
        }
        final String now = baseLoaded;
        if (declared == null || declared.isEmpty() || now == null || now.isEmpty()) return null;
        for (String d : declared) if (TextureBase.family(d).equals(TextureBase.family(now))) return null;
        if (v != null && v.otherBase == 0) return null;  // none of its names differ between the two bases: all show
        return String.format(Tr.t("Its textures were made for %s; the game plays %s."), baseName(declared.get(0)),
                baseName(now));
    }

    private static String baseName(String tag) {
        return TextureBase.JP.equals(TextureBase.family(tag)) ? Tr.t("the Japanese game") : tag;
    }

    // --- files -------------------------------------------------------------------------------------------------

    private static final int PNG = 0, DDS = 1, OTHER = 2;

    /** What a file really is, from its first bytes (aurora load_texture_file reads it the same way). */
    private static int kind(File f) {
        final byte[] magic = new byte[4];
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            if (in.read(magic) != 4) return OTHER;
        } catch (java.io.IOException e) {
            return OTHER;
        }
        if ((magic[0] & 0xFF) == 0x89 && magic[1] == 'P' && magic[2] == 'N' && magic[3] == 'G') return PNG;
        if (magic[0] == 'D' && magic[1] == 'D' && magic[2] == 'S' && magic[3] == ' ') return DDS;
        return OTHER;
    }

    /** What the game loaded, per mod, from Textures/Loaded.txt (aurora note_loaded). */
    static final class Used {
        int ok;
        int failed;
        String failedSample;
    }

    /**
     * Empty when the game has not loaded a replacement yet (or custom textures were off). Keyed like the layers: a
     * folder name (or LOOSE) for the mods in Textures/, the pack's full path for one outside it (the game writes
     * those files' full paths), found among `layers`.
     */
    static Map<String, Used> used(File root, List<TextureNames.Layer> layers) {
        final Map<String, Used> out = new java.util.HashMap<>();
        if (root == null) return out;
        final java.util.Set<String> seenLines = new java.util.HashSet<>();
        try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.FileInputStream(new File(root, "Loaded.txt")), java.nio.charset.StandardCharsets.UTF_8))) {
            for (String line; (line = in.readLine()) != null; ) {
                final int tab = line.indexOf('\t');
                if (tab < 0 || !seenLines.add(line)) continue;
                final String path = line.substring(tab + 1).replace('\\', '/');
                String pack = null;
                if (path.startsWith("/")) {
                    for (TextureNames.Layer l : layers) {
                        if (l.kind != TextureNames.FOLDER && path.startsWith(l.path.replace('\\', '/') + "/")) {
                            pack = l.id;
                            break;
                        }
                    }
                } else if (!path.startsWith("../")) {
                    final int slash = path.indexOf('/');
                    pack = slash < 0 ? LOOSE : path.substring(0, slash);
                }
                if (pack == null) continue;
                final Used u = out.computeIfAbsent(pack, k -> new Used());
                if (line.startsWith("ok")) {
                    ++u.ok;
                } else {
                    ++u.failed;
                    if (u.failedSample == null) u.failedSample = path.substring(path.lastIndexOf('/') + 1);
                }
            }
        } catch (java.io.IOException e) {
            // no file yet
        }
        return out;
    }

    private static void scan(File dir, boolean recursive, Info info) {
        final File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            final String name = f.getName();
            if (f.isDirectory()) {
                if (recursive && !name.startsWith(".")) scan(f, true, info);
            } else if (isTextureName(name)) {
                final int kind = kind(f);
                if (kind == OTHER) {
                    ++info.unreadable;
                    if (info.unreadableSample == null) info.unreadableSample = name;
                    continue;
                }
                ++info.valid;
                info.bytes += f.length();
                if (kind == DDS) ++info.dds;
                else if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".dds")) ++info.renamed;
                if (!info.keys.add(key(name))) ++info.duplicates;
            } else if (isImage(name) && !name.toLowerCase(java.util.Locale.ROOT).contains("_mip")) {
                ++info.bad;
                if (info.badSample == null) info.badSample = name;
            }
        }
    }
}
