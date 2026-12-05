package io.github.dezer04.sb3utage;

import android.content.Context;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Mods (.sb3umod, docs/sb3umod-spec.md): characters, weapons and textures laid over the game and the translation
 * patch in use. Each installed mod keeps its folder, SB3Utage/Mods/<id> (the package as it came, a copy of its
 * mod.json, its texture pack unpacked, its preview), and the player ticks and orders them (AppSettings.mods, top
 * wins). At start the launcher merges the ticked ones (ModLayer) into SB3Utage/Mods/.layer/<key>, made again only
 * when the key (patch, mods, order, packages) changes; Config.toml then lays it over the patch (overlay_roots =
 * [layer, patch]). A mod that fails its checks stays off and its row says why.
 */
final class Mods {
    static {
        ModPackage.tr = Tr::t;
    }

    static final String PACKAGE = "package.sb3umod", MANIFEST = "mod.json", INSTALLED = "installed.json",
            TEXTURES = "textures", PREVIEW = "preview.jpg";
    static final String EXTENSION = ".sb3umod";

    private Mods() {}

    /** An installed mod. */
    static final class Installed {
        final String id;
        final ModPackage.Manifest manifest;
        final String sha256;
        final long size;
        final File dir;

        Installed(String id, ModPackage.Manifest manifest, String sha256, long size, File dir) {
            this.id = id;
            this.manifest = manifest;
            this.sha256 = sha256;
            this.size = size;
            this.dir = dir;
        }

        String name() { return manifest.name; }
        String version() { return manifest.version; }
        File packageFile() { return new File(dir, PACKAGE); }
        File preview() { return new File(dir, PREVIEW); }

        /** Its texture pack, when it has one. */
        File textures() {
            final File t = new File(dir, TEXTURES);
            final String[] names = t.list();
            return names != null && names.length > 0 ? t : null;
        }

        ModLayer.Mod layerMod() { return new ModLayer.Mod(id, manifest.version, sha256, packageFile(), manifest); }
    }

    /** One row of the list: a mod and its tick. */
    static final class Entry {
        final Installed mod;
        boolean on;

        Entry(Installed mod, boolean on) {
            this.mod = mod;
            this.on = on;
        }
    }

    /** SB3Utage/Mods once found: AppFiles.modsDir lists the storage's top folder, and Config.toml asks often. */
    private static volatile File knownHome;

    /** SB3Utage/Mods (AppFiles.modsDir), or null without file access. */
    static File home() {
        final File known = knownHome;
        final boolean access = android.os.Build.VERSION.SDK_INT < 30 || android.os.Environment.isExternalStorageManager();
        if (known != null && access && known.isDirectory()) return known;
        return knownHome = AppFiles.modsDir();
    }

    /** SB3Utage/Mods/.layer, or null without file access. */
    static File layerDir() {
        final File home = home();
        return home != null ? new File(home, ".layer") : null;
    }

    // --- the installed mods -------------------------------------------------------------------------

    /** Parsed mod.json by folder, while installed.json stays the same (a list is drawn often). */
    private static final Map<String, Installed> cache = new HashMap<>();

    /** Every installed mod (folders under SB3Utage/Mods with their package and installed.json), by id. */
    static List<Installed> installedAll() {
        final List<Installed> all = new ArrayList<>();
        final File home = home();
        final File[] dirs = home != null ? home.listFiles(f -> f.isDirectory() && !f.getName().startsWith(".")) : null;
        if (dirs == null) return all;
        java.util.Arrays.sort(dirs);
        for (File dir : dirs) {
            final Installed mod = installed(dir);
            if (mod != null) all.add(mod);
        }
        return all;
    }

    static Installed installed(String id) {
        final File home = home();
        return home != null && id.matches(ModPackage.ID) ? installed(new File(home, id)) : null;
    }

    private static Installed installed(File dir) {
        final File marker = new File(dir, INSTALLED);
        if (!marker.isFile() || !new File(dir, PACKAGE).isFile()) return null;
        final String stamp = dir.getPath() + "|" + marker.lastModified() + "|" + marker.length();
        synchronized (cache) {
            final Installed known = cache.get(stamp);
            if (known != null) return known;
        }
        try {
            final Object info = new ModPackage.Json(readText(marker)).document();
            if (!(info instanceof Map)) return null;
            final Object sha = ((Map<?, ?>) info).get("sha256");
            final Object size = ((Map<?, ?>) info).get("size");
            final ModPackage.Manifest manifest = ModPackage.parse(readText(new File(dir, MANIFEST)));
            if (!manifest.id.equals(dir.getName()) || !(sha instanceof String)) return null;
            final Installed mod = new Installed(manifest.id, manifest, (String) sha, size instanceof Long ? (Long) size : 0, dir);
            synchronized (cache) {
                cache.put(stamp, mod);
            }
            return mod;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The list in the player's order (top wins): saved ticks and order, a newly installed mod on top and on. */
    static List<Entry> load(AppSettings settings) {
        final Map<String, Installed> found = new LinkedHashMap<>();
        for (Installed mod : installedAll()) found.put(mod.id, mod);
        final List<Entry> entries = new ArrayList<>();
        for (String line : settings.mods().split("\n")) {
            if (line.length() < 3 || line.charAt(1) != '|') continue;
            final Installed mod = found.remove(line.substring(2));
            if (mod != null) entries.add(new Entry(mod, line.charAt(0) == '1'));
        }
        // Not in the saved list: put in from a file manager, or installed before the list was saved.
        for (Installed mod : found.values()) entries.add(0, new Entry(mod, true));
        return entries;
    }

    static void save(AppSettings settings, List<Entry> entries) {
        final StringBuilder out = new StringBuilder();
        for (Entry e : entries) out.append(e.on ? '1' : '0').append('|').append(e.mod.id).append('\n');
        settings.setMods(out.toString());
    }

    // --- what the game plays --------------------------------------------------------------------------

    /** The ticked mods, lowest priority first (as ModLayer applies them), the base and the key. */
    static final class Plan {
        final List<Entry> entries;
        final List<ModLayer.Mod> applyOrder = new ArrayList<>();
        String baseTag = "jp";
        String patchId = "";
        File patchRoot;
        String key;  // null: no mod ticked

        Plan(List<Entry> entries) { this.entries = entries; }
    }

    static Plan plan(AppSettings settings) {
        final Plan plan = new Plan(load(settings));
        for (int i = plan.entries.size() - 1; i >= 0; --i) {
            final Entry e = plan.entries.get(i);
            if (e.on) plan.applyOrder.add(e.mod.layerMod());
        }
        final String active = settings.activePatch();
        final GamePatch.Info patch = active.isEmpty() ? null : GamePatch.installed(active);
        if (patch != null) {
            plan.patchId = active;
            plan.patchRoot = GamePatch.root(active);
            plan.baseTag = ModLayer.baseTag(active, patch.version);
        }
        if (!plan.applyOrder.isEmpty()) plan.key = ModLayer.key(plan.baseTag, plan.applyOrder);
        return plan;
    }

    /** What the layer was made from: the game file (another dump may differ), noted in layer.json. */
    private static String gameStamp(Context context) {
        final Uri source = AppFiles.gameSource(context);
        return source != null ? source.toString() : "unpacked";
    }

    /** The finished layer for the ticked mods now, made from this game file, or null. */
    static File readyLayer(Context context, Plan plan) {
        if (plan.key == null) return null;
        final File dir = ModLayer.ready(layerDir(), plan.key);
        if (dir == null) return null;
        final ModLayer.Result info = ModLayer.readInfo(dir);
        return info != null && gameStamp(context).equals(info.extra.get("game")) ? dir : null;
    }

    /** What the last build for the ticked mods found (refusals, overrides), or null when not built yet. */
    static ModLayer.Result layerInfo(Context context, Plan plan) {
        return ModLayer.readInfo(readyLayer(context, plan));
    }

    /** Whether the game needs a layer it doesn't have yet: ticked mods, and none built for them. */
    static boolean needsBuild(Context context, AppSettings settings) {
        if (home() == null) return false;
        final Plan plan = plan(settings);
        return plan.key != null && readyLayer(context, plan) == null;
    }

    /** Config.toml's first overlay root: the layer, when it is ready and holds files; else null. */
    static File overlayRoot(Context context, AppSettings settings) {
        if (home() == null) return null;
        final File dir = readyLayer(context, plan(settings));
        final ModLayer.Result info = ModLayer.readInfo(dir);
        return info != null && !info.files.isEmpty() ? dir : null;
    }

    /** The mods' texture packs the game plays, top mod first: only of the mods the layer took. */
    static List<File> texturePacks(Context context, AppSettings settings) {
        final List<File> packs = new ArrayList<>();
        if (home() == null) return packs;
        final ModLayer.Result info = layerInfo(context, plan(settings));
        if (info == null) return packs;
        for (int i = info.kept.size() - 1; i >= 0; --i) {
            final Installed mod = installed(info.kept.get(i));
            final File textures = mod != null ? mod.textures() : null;
            if (textures != null) packs.add(textures);
        }
        return packs;
    }

    /** For the save state tag: "+m:<first 8 of the key>" while a layer is played, else "". */
    static String stateTag(Context context, AppSettings settings) {
        if (home() == null) return "";
        final Plan plan = plan(settings);
        return readyLayer(context, plan) != null ? "+m:" + plan.key.substring(0, 8) : "";
    }

    /** For the log: the ticked mods and the layer, or "none". */
    static String logLine(Context context, AppSettings settings) {
        if (home() == null) return "none (no file access)";
        final Plan plan = plan(settings);
        if (plan.key == null) return "none";
        final StringBuilder s = new StringBuilder();
        for (int i = plan.applyOrder.size() - 1; i >= 0; --i) {
            final ModLayer.Mod m = plan.applyOrder.get(i);
            s.append(s.length() == 0 ? "" : ", ").append(m.id).append(' ').append(m.version);
        }
        final ModLayer.Result info = layerInfo(context, plan);
        s.append(" (layer ").append(plan.key, 0, 8);
        if (info == null) s.append(", not built");
        else s.append(", ").append(info.files.size()).append(" files");
        if (info != null && !info.refused.isEmpty()) s.append(", refused ").append(info.refused.keySet());
        return s.append(')').toString();
    }

    // --- building the layer -------------------------------------------------------------------------

    /**
     * Builds the layer for the ticked mods when it isn't there (off the UI thread). Returns its result (also when
     * it was there already), or null when no mod is ticked or `cancel` was set. Thrown when it can't be made: the
     * game then starts without mods.
     */
    static ModLayer.Result build(Context context, AppSettings settings, ModLayer.Progress progress, AtomicBoolean cancel)
            throws IOException {
        final File layers = layerDir();
        if (layers == null) throw new IOException(Tr.t("Allow file access first."));
        final Plan plan = plan(settings);
        if (plan.key == null) return null;
        final File ready = readyLayer(context, plan);
        if (ready != null) return ModLayer.readInfo(ready);
        if (!AppFiles.gameReady(context)) throw new IOException(Tr.t("Choose your game file first."));
        final Map<String, String> extra = new LinkedHashMap<>();
        extra.put("game", gameStamp(context));
        extra.put("app", BuildConfig.VERSION_NAME);
        try (GamePatch.Originals originals = GamePatch.Originals.open(context)) {
            final ModLayer.Files disc = path -> originals.read("files/" + path);
            final ModLayer.Files patch = plan.patchRoot != null ? patchFiles(plan.patchRoot) : null;
            return ModLayer.build(layers, disc, patch, plan.applyOrder, plan.baseTag, BuildConfig.VERSION_NAME, extra,
                    progress, cancel);
        }
    }

    /** The bytes of the target files, to judge whether a build can run in the game's own start (small ones). */
    static long buildSize(AppSettings settings) {
        long total = 0;
        for (ModLayer.Mod m : plan(settings).applyOrder) {
            for (ModPackage.Target t : m.manifest.files) total += Math.max(0, t.origSize);
        }
        return total;
    }

    /** The installed patch at `root` as a source of files (ModLayer.riivolutionFiles: its XMLs' folder patches). */
    static ModLayer.Files patchFiles(File root) {
        return ModLayer.riivolutionFiles(root);
    }

    /**
     * The launcher couldn't make the layer, or the player chose Start Without Mods: the game's own start doesn't try
     * again (skippedRecently). The marker goes with the next layer made.
     */
    static void skipOnce(AppSettings settings) {
        final File layers = layerDir();
        final Plan plan = plan(settings);
        if (layers == null || plan.key == null || (!layers.isDirectory() && !layers.mkdirs())) return;
        try {
            write(new File(layers, "skip-" + plan.key), String.valueOf(System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // the game's start tries a small build again: no harm
        }
    }

    /** Whether skipOnce was set for the ticked mods in the last few minutes. */
    static boolean skippedRecently(AppSettings settings) {
        final File layers = layerDir();
        final Plan plan = plan(settings);
        if (layers == null || plan.key == null) return false;
        final File marker = new File(layers, "skip-" + plan.key);
        return marker.isFile() && Math.abs(System.currentTimeMillis() - marker.lastModified()) < 10 * 60_000L;
    }

    /** After the game found a file of the layer damaged: it is made again at the next start. */
    static void dropLayers() {
        final File layers = layerDir();
        if (layers != null) ModLayer.deleteRecursively(layers);
    }

    // --- installing ---------------------------------------------------------------------------------

    /** .sb3umod files in Download and SB3Utage/Mods (not their subfolders). */
    static List<File> packageFiles() {
        final List<File> files = new ArrayList<>();
        for (File dir : new File[] {FileBrowser.downloads(), home()}) {
            final File[] found = dir != null ? dir.listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(EXTENSION)) : null;
            if (found != null) for (File f : found) if (f.isFile()) files.add(f);
        }
        return files;
    }

    /** The manifest of the package at `file` (its zip read, checked); thrown when it can't be used. */
    static ModPackage.Manifest read(File file) throws IOException {
        try (ModPackage pkg = ModPackage.open(file)) {
            return pkg.manifest;
        }
    }

    /**
     * Installs the package at `file` as its id's folder (replacing an installed version), its copy checked and its
     * texture pack unpacked; returns it. Off the UI thread.
     */
    static Installed install(File file) throws IOException {
        final File home = home();
        if (home == null) throw new IOException(Tr.t("Allow file access first."));
        final ModPackage.Manifest manifest = read(file);
        final File dir = new File(home, manifest.id);
        final File part = new File(home, "." + manifest.id + ".installing");
        ModLayer.deleteRecursively(part);
        if (!part.mkdirs()) throw new IOException(Tr.t("Couldn't write ") + part);
        if (home.getUsableSpace() < file.length() * 3 + (32L << 20)) {
            throw new IOException(String.format(Locale.ROOT, Tr.t("Not enough space: the mod needs %.0f MB, %.0f MB is free."),
                    file.length() * 3 / 1e6, home.getUsableSpace() / 1e6));
        }
        try {
            final File copy = new File(part, PACKAGE);
            final String sha256 = copy(file, copy);
            try (ModPackage pkg = ModPackage.open(copy)) {
                if (!pkg.manifest.id.equals(manifest.id)) throw new IOException(Tr.t("The mod package is damaged."));
                if (pkg.hasTextures()) {
                    final File textures = new File(part, TEXTURES);
                    if (!textures.mkdirs()) throw new IOException(Tr.t("Couldn't write ") + textures);
                    pkg.extractTextures(textures);
                }
                final byte[] preview = pkg.preview();
                if (preview != null) write(new File(part, PREVIEW), preview);
                write(new File(part, MANIFEST), pkg.json.getBytes(StandardCharsets.UTF_8));
            }
            final String info = "{\"sha256\": " + ModPackage.Json.quote(sha256) + ", \"size\": " + copy.length()
                    + ", \"from\": " + ModPackage.Json.quote(file.getName()) + ", \"installed\": " + System.currentTimeMillis() + "}\n";
            write(new File(part, INSTALLED), info.getBytes(StandardCharsets.UTF_8));
            ModLayer.deleteRecursively(dir);
            if (!part.renameTo(dir)) throw new IOException(Tr.t("Couldn't write ") + dir);
        } catch (IOException | RuntimeException e) {
            ModLayer.deleteRecursively(part);
            throw e;
        }
        final Installed mod = installed(dir);
        if (mod == null) throw new IOException(Tr.t("The mod package is damaged."));
        return mod;
    }

    /** Puts a newly installed mod at the top of the list, ticked. */
    static void addOnTop(AppSettings settings, String id) {
        final List<Entry> entries = load(settings);
        Entry it = null;
        for (Entry e : entries) if (e.mod.id.equals(id)) it = e;
        if (it == null) return;
        entries.remove(it);
        it.on = true;
        entries.add(0, it);
        save(settings, entries);
    }

    /** Deletes mod `id`'s folder and its place in the list. */
    static void remove(AppSettings settings, String id) {
        final List<Entry> entries = load(settings);
        entries.removeIf(e -> e.mod.id.equals(id));
        final File home = home();
        if (home != null && id.matches(ModPackage.ID)) ModLayer.deleteRecursively(new File(home, id));
        save(settings, entries);
    }

    /** Copies `from` to `to`, returning the SHA-256 of what was written. */
    private static String copy(File from, File to) throws IOException {
        final MessageDigest digest = sha256();
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            final byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) {
                digest.update(buffer, 0, n);
                out.write(buffer, 0, n);
            }
        }
        return ModLayer.hex(digest.digest());
    }

    static String sha256(File file) throws IOException {
        final MessageDigest digest = sha256();
        try (InputStream in = new FileInputStream(file)) {
            final byte[] buffer = new byte[1 << 16];
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return ModLayer.hex(digest.digest());
    }

    private static MessageDigest sha256() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException("SHA-256 unavailable");
        }
    }

    private static void write(File file, byte[] bytes) throws IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
    }

    private static String readText(File file) throws IOException {
        if (file.length() > (8 << 20)) throw new IOException("too large: " + file);
        return new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    // --- the online list ------------------------------------------------------------------------------

    /**
     * Downloads `online` into SB3Utage/Mods/.download (going on from a stopped download), checks its size and
     * SHA-256, installs it and deletes the download. Off the UI thread; null when `cancel` was set.
     */
    static Installed download(PatchCatalog.OnlineMod online, Updater.Progress progress, AtomicBoolean cancel) throws IOException {
        final File home = home();
        if (home == null) throw new IOException(Tr.t("Allow file access first."));
        final File dir = new File(home, ".download");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(Tr.t("Couldn't write ") + dir);
        final File file = new File(dir, online.id + "-" + online.version.replaceAll("[^0-9A-Za-z._-]", "_") + EXTENSION);
        final File part = new File(dir, file.getName() + ".part");
        if (online.size > 0 && dir.getUsableSpace() < online.size * 3 - part.length() + (32L << 20)) {
            throw new IOException(String.format(Locale.ROOT, Tr.t("Not enough space: the download needs %.0f MB, %.0f MB is free."),
                    online.size / 1e6, dir.getUsableSpace() / 1e6));
        }
        long have = part.isFile() ? part.length() : 0;
        if (online.size > 0 && have > online.size) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            have = 0;
        }
        final java.net.HttpURLConnection connection = Updater.open(online.url);
        try {
            if (have > 0) connection.setRequestProperty("Range", "bytes=" + have + "-");
            final int code = connection.getResponseCode();
            if (code == java.net.HttpURLConnection.HTTP_OK) {
                have = 0;
            } else if (code != java.net.HttpURLConnection.HTTP_PARTIAL) {
                throw new IOException(Tr.t("The download answered ") + code);
            }
            final long total = online.size > 0 ? online.size : have + connection.getContentLengthLong();
            try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(part, have > 0)) {
                final byte[] buffer = new byte[1 << 16];
                long done = have;
                for (int n; (n = in.read(buffer)) > 0; ) {
                    if (cancel.get()) return null;
                    out.write(buffer, 0, n);
                    done += n;
                    progress.update(done, total);
                }
            }
        } finally {
            connection.disconnect();
        }
        if (online.size > 0 && part.length() != online.size) throw new IOException(Tr.t("The download stopped. Try again."));
        if (online.sha256 != null && !online.sha256.isEmpty() && !online.sha256.equalsIgnoreCase(sha256(part))) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IOException(Tr.t("The download is damaged. Try again."));
        }
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        if (!part.renameTo(file)) throw new IOException(Tr.t("Couldn't write ") + file);
        try {
            return install(file);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    // --- what each row says ---------------------------------------------------------------------------

    /** Per mod id, the warnings its row shows (empty: none), from the rules, the manifests and the last build. */
    static Map<String, List<String>> warnings(Context context, Plan plan) {
        final Map<String, List<String>> out = new HashMap<>();
        final Map<String, String> names = new HashMap<>();
        for (Entry e : plan.entries) names.put(e.mod.id, e.mod.name());
        final ModLayer.Result info = layerInfo(context, plan);
        final Map<String, String> refused = info != null ? info.refused
                : ModLayer.precheck(plan.applyOrder, BuildConfig.VERSION_NAME, plan.baseTag);
        for (Entry e : plan.entries) {
            final List<String> lines = new ArrayList<>();
            final ModPackage.Manifest mf = e.mod.manifest;
            if (!mf.appMin.isEmpty() && ModPackage.compareVersions(BuildConfig.VERSION_NAME, mf.appMin) < 0) {
                lines.add(String.format(Tr.t("Needs SB3Utage %s or newer."), mf.appMin));
            } else if (e.on && refused.containsKey(e.mod.id)) {
                lines.add(Tr.t("Off: ") + refused.get(e.mod.id));
            }
            // Its texture pack made for the other base (the Japanese game, or a patch: TextureBase).
            final File textures = e.on ? e.mod.textures() : null;
            final String base = textures != null ? TexturePacks.modBaseWarning(mf.texturesBase, textures) : null;
            if (base != null) lines.add(base);
            out.put(e.mod.id, lines);
        }
        final Map<String, Set<String>> overrides = info != null ? info.overriddenBy : ModLayer.overrides(plan.applyOrder);
        for (Map.Entry<String, Set<String>> o : overrides.entrySet()) {
            final List<String> lines = out.get(o.getKey());
            if (lines == null) continue;
            final List<String> by = new ArrayList<>();
            for (String id : o.getValue()) by.add(names.containsKey(id) ? names.get(id) : id);
            lines.add(String.format(Tr.t("Partly overridden by %s."), String.join(", ", by)));
        }
        if (info != null) {
            for (Map.Entry<String, Integer> s : info.sharedWithPatch.entrySet()) {
                final List<String> lines = out.get(s.getKey());
                if (lines != null) lines.add(Tr.t("Changes a part the translation also changes: the mod's is used there."));
            }
        }
        return out;
    }

    /** Files a mod changes, for its details ("rom/player/pl008/pl008.arc (3 parts)"). */
    static List<String> describeFiles(ModPackage.Manifest manifest) {
        final List<String> out = new ArrayList<>();
        for (ModPackage.Target t : manifest.files) {
            out.add(ModLayer.display(t.path) + (t.arc ? String.format(Locale.ROOT, Tr.t(" (%d parts)"), t.ops.size()) : ""));
        }
        return Collections.unmodifiableList(out);
    }
}
