package io.github.dezer04.sb3utage;

import android.content.Context;
import android.net.Uri;
import android.os.SystemClock;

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
 * <p>
 * The project's own characters (ModPackage.RESERVED, and whatever the project signed: ModSign.marked) are only to be had by
 * download, so they aren't kept where a file manager gets at them: they and every layer with one of them are in this app's
 * own storage (ownHome), laid out alike.
 */
final class Mods {
    static {
        ModPackage.tr = Tr::t;
        ModPackage.app = BuildConfig.VERSION_NAME;
    }

    static final String PACKAGE = "package.sb3umod", MANIFEST = "mod.json", INSTALLED = "installed.json",
            TEXTURES = "textures", PREVIEW = "preview.jpg";
    static final String EXTENSION = ".sb3umod";
    /** The most a download may bring when the list doesn't give its size. */
    private static final long DOWNLOAD_LIMIT = 1L << 30;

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

        private Boolean textured;

        /** Its texture pack, when it has one. */
        File textures() {
            final File t = new File(dir, TEXTURES);
            if (textured == null) {  // looked into once: a pack holds thousands of names, and its row asks at every drawing
                final String[] names = t.list();
                textured = names != null && names.length > 0;
            }
            return textured && t.isDirectory() ? t : null;
        }

        private long targetBytes = -1;

        /** The bytes of the files it changes (what a merge reads). */
        long targetBytes() {
            if (targetBytes < 0) {
                targetBytes = 0;
                for (ModPackage.Target t : manifest.files) targetBytes += Math.max(0, t.origSize);
            }
            return targetBytes;
        }

        ModLayer.Mod layerMod() { return new ModLayer.Mod(id, manifest.version, sha256, packageFile(), manifest); }
        CoopMods.Mod coopMod() { return new CoopMods.Mod(id, manifest.version, sha256); }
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

    /** Mods/ in this app's own storage, or null before start(). */
    private static volatile File ownHome;
    private static volatile Context app;
    private static volatile boolean launcher;

    /** Both processes, before anything asks for a mod. `inLauncher`: this one isn't the game's. */
    static void start(Context context, boolean inLauncher) {
        app = context.getApplicationContext();
        ownHome = new File(app.getFilesDir(), "Mods");
        launcher = inLauncher;
    }

    /** Whether files the game may be reading can go: asked in the launcher's process while the game's isn't there. */
    private static boolean gameIsOff() {
        if (!launcher) return false;
        final android.app.ActivityManager am = app.getSystemService(android.app.ActivityManager.class);
        final List<android.app.ActivityManager.RunningAppProcessInfo> all = am != null ? am.getRunningAppProcesses() : null;
        if (all != null) for (android.app.ActivityManager.RunningAppProcessInfo info : all) {
            if ((app.getPackageName() + ":game").equals(info.processName)) return false;
        }
        return true;
    }

    /** Where the package at `file` is installed, or null without file access. */
    private static File homeOf(ModPackage.Manifest manifest, File file) { return ModSign.ours(manifest, file) ? ownHome : home(); }

    /** Whether it is one of the project's own characters, installed from the Mod Library. */
    static boolean ours(Installed mod) { return own(mod.dir); }

    /**
     * Whether the package in `dir` is one of ours in SB3Utage/Mods, which only a hand can have put there. Not a mod that a
     * player installed before 1.1.0 under an id that is reserved since: it stays what it was.
     */
    private static boolean byHand(File dir, boolean reserved109) { return !own(dir) && (reserved109 || ModSign.marked(new File(dir, PACKAGE))); }

    /**
     * The installed mods' folders: those in SB3Utage/Mods and those in this app's own storage. One of the project's own
     * characters in SB3Utage/Mods isn't one of them, unless this app put it there itself before 1.0.9-rc7 (toMove).
     */
    private static List<File> folders() {
        final java.util.TreeMap<String, File> dirs = new java.util.TreeMap<>();
        for (File home : new File[] {home(), ownHome}) {
            final File[] found = home != null ? home.listFiles(f -> f.isDirectory() && !f.getName().startsWith(".")) : null;
            if (found != null) for (File dir : found) dirs.put(dir.getName(), dir);
        }
        return new ArrayList<>(dirs.values());
    }

    /** The folder of mod `id`, which may not be there; null without file access. */
    private static File folder(String id) {
        final File home = home();
        if (home == null || !id.matches(ModPackage.ID)) return null;
        final File own = ownHome != null ? new File(ownHome, id) : null;
        return own != null && own.isDirectory() ? own : new File(home, id);
    }

    private static boolean own(File dir) { return ownHome != null && ownHome.equals(dir.getParentFile()); }

    /** Where the layer of `plan` is or will be, or null without file access. */
    private static File layerDir(Plan plan) {
        File home = home();
        if (home == null) return null;
        for (ModLayer.Mod m : plan.applyOrder) {
            if (ownHome != null && (ModPackage.RESERVED_109.contains(m.id) || own(m.packageFile.getParentFile()))) home = ownHome;
        }
        return new File(home, ".layer");
    }

    /** Both places a layer may be. */
    private static List<File> layerDirs() {
        final List<File> dirs = new ArrayList<>();
        for (File home : new File[] {home(), ownHome}) if (home != null) dirs.add(new File(home, ".layer"));
        return dirs;
    }

    // --- the project's own characters from before (1.0.9-rc6) ---------------------------------------

    /** Whether this app itself installed character `id` in SB3Utage/Mods and hasn't moved it yet: it plays from there until then. */
    private static boolean toMove(String id) {
        if (app == null || !ModPackage.RESERVED_109.contains(id) || new File(ownHome, id).isDirectory()) return false;
        final AppSettings settings = new AppSettings(app);
        return !settings.ownModsMoved() && listed(settings, id);
    }

    private static boolean listed(AppSettings settings, String id) {
        return settings.mods().matches("(?s)(.*\n)?[01]\\|" + id + "(\n.*)?");
    }

    /**
     * Moves them into this app's own storage, once in the life of an installed app: a folder that is put into SB3Utage/Mods
     * by hand later is no way to install one. Off the UI thread; one that can't be moved now (no space) is tried again.
     * One this app doesn't take (a test build's, without a signature) stays where it is, unused.
     */
    private static void moveOwn() {
        final File home = home();
        if (app == null || home == null) return;
        final AppSettings settings = new AppSettings(app);
        if (settings.ownModsMoved() || !gameIsOff()) return;
        boolean all = true;
        for (String id : ModPackage.RESERVED_109) {
            final File from = new File(home, id), file = new File(from, PACKAGE);
            if (new File(ownHome, id).isDirectory()) {  // the app was closed before the old one was gone, or it was downloaded again
                if (listed(settings, id)) ModLayer.deleteRecursively(from);
            } else if (listed(settings, id) && file.isFile()) {
                try {
                    ModSign.check(file, read(file), BuildConfig.VERSION_NAME);
                } catch (IOException | RuntimeException e) {
                    ErrorLog.write(app, "mod " + id + ": left in SB3Utage/Mods, not used: " + e.getMessage(), null, null);
                    continue;
                }
                try {
                    install(file, true);
                    ModLayer.deleteRecursively(from);
                    ErrorLog.write(app, "mod " + id + ": moved into the app's own storage", null, null);
                } catch (IOException | RuntimeException e) {
                    all = false;
                    ErrorLog.write(app, "mod " + id + ": not moved into the app's own storage: " + e.getMessage(), null, null);
                }
            }
        }
        if (!all) return;
        // What is left of them there: the layers (made again), stopped downloads.
        ModLayer.deleteRecursively(new File(home, ".layer"));
        final File[] downloads = new File(home, ".download").listFiles();
        if (downloads != null) for (File file : downloads) {
            for (String id : ModPackage.RESERVED_109) if (file.getName().startsWith(id + "-")) ModLayer.deleteRecursively(file);
        }
        settings.setOwnModsMoved();
    }

    /** The layers in this app's own storage go with the last character there: nobody else can delete them. */
    private static void tidyOwn() {
        if (ownHome == null) return;
        final File[] left = ownHome.listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
        final File layers = new File(ownHome, ".layer");
        if (left != null && left.length == 0 && layers.isDirectory() && gameIsOff()) ModLayer.deleteRecursively(layers);
    }

    // --- the installed mods -------------------------------------------------------------------------

    /** Parsed mod.json by folder, while installed.json stays the same (a list is drawn often). */
    private static final Map<String, Installed> cache = new HashMap<>();
    /**
     * The same for a mod this app can't use (a newer format): why, by folder and stamp. Without it such a mod's mod.json was
     * read again at every drawing; a tester's (1 MB, 2,941 files) held each tab of the launcher back 1.3 s (2026-12-22).
     */
    private static final Map<String, String> refusals = new HashMap<>();
    /** The mods installedAll left out the last time: "id: why". */
    private static volatile List<String> refused = new ArrayList<>();
    /** The installed mods have been read once: from now on they come from memory, and a screen may ask for them. */
    private static volatile boolean ready;

    static boolean ready() { return ready; }

    static List<String> refused() { return refused; }

    /** The installed mods as last looked up, and the date SB3Utage/Mods had then (installing and removing change it). */
    private static final class Looked {
        final String of;
        final List<Installed> mods;

        Looked(String of, List<Installed> mods) {
            this.of = of;
            this.mods = mods;
        }
    }

    /** The two folders of mods with their dates. */
    private static String homes(File home) {
        return home + " " + home.lastModified() + (ownHome != null ? " " + ownHome.lastModified() : "");
    }

    private static volatile Looked looked;
    /** One thread at a time reads a mod's mod.json: two at once (each reload starts two) read the same ones twice. */
    private static final Object READING = new Object();

    /** Looks up the installed mods anew (off the UI thread: a big mod's list takes a while the first time). */
    static void warm() {
        final File home = home();
        synchronized (READING) {
            if (home != null) {
                moveOwn();
                tidyOwn();
                lookUp(home);
            }
        }
        ready = true;
    }

    /** Every installed mod (folders with their package and installed.json), by id. */
    static List<Installed> installedAll() {
        final File home = home();
        if (home == null) return new ArrayList<>();
        final Looked known = looked;
        // The launcher's pages ask several times a drawing: one date instead of four of each mod.
        if (known != null && known.of.equals(homes(home))) return new ArrayList<>(known.mods);
        return lookUp(home);
    }

    private static List<Installed> lookUp(File home) {
        final String of = homes(home);  // before the look: what comes in meanwhile is looked up again
        final List<Installed> all = new ArrayList<>();
        final List<String> left = new ArrayList<>();
        for (File dir : folders()) {
            final Installed mod = installed(dir);
            if (mod != null) {
                all.add(mod);
                continue;
            }
            final String why;
            synchronized (cache) {
                why = refusals.get(stamp(dir));
            }
            if (why != null) left.add(dir.getName() + ": " + why);
        }
        refused = left;
        looked = new Looked(of, all);
        return new ArrayList<>(all);
    }

    static Installed installed(String id) {
        final File dir = folder(id);
        return dir != null ? installed(dir) : null;
    }

    /**
     * The installed mods for what only asks which ones play (their id, name, version, checksum): the start of the game, whose
     * process has read none. Four new characters' mod.json (1 MB each) took it past 5 s on the UI thread there ("not
     * responding", POCO X6, 2026-12-22); here it reads BRIEF, or the first bytes of a mod.json. No files, no characters
     * in their manifests, unless they were read already.
     */
    private static List<Installed> namedAll() {
        if (ready) return installedAll();
        final List<Installed> all = new ArrayList<>();
        if (home() == null) return all;
        for (File dir : folders()) {
            final Installed mod = named(dir);
            if (mod != null) all.add(mod);
        }
        return all;
    }

    /** As installed(id), its manifest perhaps with the names only (namedAll). */
    static Installed named(String id) {
        final File dir = folder(id);
        return dir != null ? named(dir) : null;
    }

    private static final Map<String, Installed> names = new HashMap<>();

    private static Installed named(File dir) {
        final File marker = new File(dir, INSTALLED);
        if (!marker.isFile() || !new File(dir, PACKAGE).isFile()) return null;
        if (ModPackage.RESERVED_109.contains(dir.getName()) && !own(dir) && !toMove(dir.getName())) return null;
        final String stamp = stamp(dir);
        synchronized (cache) {
            final Installed known = cache.containsKey(stamp) ? cache.get(stamp) : names.get(stamp);
            if (known != null) return known;
            if (refusals.containsKey(stamp)) return null;
        }
        if (byHand(dir, false) && !toMove(dir.getName())) return installed(dir);  // refused there, with a reason
        final Installed brief = brief(dir, stamp);
        if (brief != null) return brief;
        synchronized (cache) {
            if (refusals.containsKey(stamp)) return null;
        }
        final byte[] start = new byte[8 << 10];
        int have = 0;
        try (InputStream in = new FileInputStream(new File(dir, MANIFEST))) {
            for (int n; have < start.length && (n = in.read(start, have, start.length - have)) > 0; ) have += n;
            final ModPackage.Manifest manifest = ModPackage.name(new String(start, 0, have, StandardCharsets.UTF_8));
            final Object info = new ModPackage.Json(readText(marker)).document();
            final Object sha = info instanceof Map ? ((Map<?, ?>) info).get("sha256") : null;
            final Object size = info instanceof Map ? ((Map<?, ?>) info).get("size") : null;
            if (manifest != null && manifest.id.equals(dir.getName()) && sha instanceof String) {
                final Installed mod = new Installed(manifest.id, manifest, (String) sha, size instanceof Long ? (Long) size : 0, dir);
                synchronized (cache) {
                    names.put(stamp, mod);
                }
                return mod;
            }
        } catch (IOException | RuntimeException e) {
            // read in full, below
        }
        return installed(dir);
    }

    /** Written beside installed.json once this app has read the mod.json: who the mod is, or why it can't be used. */
    private static final String BRIEF = "brief.json";
    private static final String APP = BuildConfig.VERSION_NAME + " " + BuildConfig.VERSION_CODE;

    /** The mod by its BRIEF; null when there is none of this app and this mod.json, or it can't be used (then in refusals). */
    private static Installed brief(File dir, String stamp) {
        final File file = new File(dir, BRIEF);
        if (!file.isFile()) return null;
        try {
            final Object o = new ModPackage.Json(readText(file)).document();
            if (!(o instanceof Map)) return null;
            final Map<?, ?> m = (Map<?, ?>) o;
            if (!APP.equals(m.get("app")) || !manifestStamp(dir).equals(m.get("manifest"))) return null;
            if (m.get("why") instanceof String) {
                synchronized (cache) {
                    refusals.put(stamp, (String) m.get("why"));
                }
                return null;
            }
            final Object id = m.get("id"), name = m.get("name"), version = m.get("version"), sha = m.get("sha256");
            final Object size = m.get("size"), targets = m.get("targets");
            if (!dir.getName().equals(id) || !(name instanceof String) || !(version instanceof String) || !(sha instanceof String)
                    || !(size instanceof Long) || !(targets instanceof Long)) return null;
            final ModPackage.Manifest manifest = new ModPackage.Manifest();
            manifest.id = (String) id;
            manifest.name = (String) name;
            manifest.version = (String) version;
            final Installed mod = new Installed(manifest.id, manifest, (String) sha, (Long) size, dir);
            mod.targetBytes = (Long) targets;
            synchronized (cache) {
                names.put(stamp, mod);
            }
            return mod;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Writes the BRIEF of the mod just read: `mod`, or null and `why` it can't be used. */
    private static void writeBrief(File dir, Installed mod, String why) {
        final StringBuilder s = new StringBuilder("{\"app\": ").append(ModPackage.Json.quote(APP)).append(", \"manifest\": ")
                .append(ModPackage.Json.quote(manifestStamp(dir)));
        if (mod == null) {
            s.append(", \"why\": ").append(ModPackage.Json.quote(why != null ? why : ""));
        } else {
            s.append(", \"id\": ").append(ModPackage.Json.quote(mod.id)).append(", \"name\": ").append(ModPackage.Json.quote(mod.name()))
                    .append(", \"version\": ").append(ModPackage.Json.quote(mod.version())).append(", \"sha256\": ")
                    .append(ModPackage.Json.quote(mod.sha256)).append(", \"size\": ").append(mod.size).append(", \"targets\": ")
                    .append(mod.targetBytes());
        }
        final byte[] text = s.append("}\n").toString().getBytes(StandardCharsets.UTF_8);
        try {
            final File file = new File(dir, BRIEF);
            if (file.isFile() && java.util.Arrays.equals(java.nio.file.Files.readAllBytes(file.toPath()), text)) return;
            write(file, text);
        } catch (IOException | RuntimeException ignored) {
            // the game's start looks at the first bytes instead
        }
    }

    private static String manifestStamp(File dir) {
        final File json = new File(dir, MANIFEST), marker = new File(dir, INSTALLED);
        return json.length() + "|" + json.lastModified() + "|" + marker.length() + "|" + marker.lastModified();
    }

    private static String stamp(File dir) {
        final File marker = new File(dir, INSTALLED);
        return dir.getPath() + "|" + marker.lastModified() + "|" + marker.length();
    }

    private static Installed installed(File dir) {
        final File marker = new File(dir, INSTALLED);
        if (!marker.isFile() || !new File(dir, PACKAGE).isFile()) return null;
        final String stamp = stamp(dir);
        synchronized (cache) {
            final Installed known = cache.get(stamp);
            if (known != null) return known;
            if (refusals.containsKey(stamp)) return null;
        }
        synchronized (READING) {
            return read(dir, marker, stamp);
        }
    }

    private static MoveWords words;
    private static boolean wordsRead;

    /** The words this app's game knows (assets/roster_words.txt), or null when the app has no list. */
    private static synchronized MoveWords words() {
        if (!wordsRead && app != null) {
            wordsRead = true;
            try {
                words = MoveWords.read(app.getAssets().open("roster_words.txt"));
            } catch (IOException e) {
                android.util.Log.w("Basara", "no list of the move files' words", e);
            }
        }
        return words;
    }

    /** Notes in `manifest` what its characters' move files ask for and only a later app's game has. */
    private static void lookAtMoves(ModPackage.Manifest manifest, File dir) {
        try {
            for (String line : ModPackage.look(manifest, new File(dir, PACKAGE), words())) {
                android.util.Log.w("Basara", "mod " + manifest.id + ": words this app doesn't know: " + line);
            }
        } catch (IOException | RuntimeException e) {
            android.util.Log.w("Basara", "mod " + manifest.id + ": its move file", e);
        }
    }

    /** The mod in `dir`, from its files; READING held. */
    private static Installed read(File dir, File marker, String stamp) {
        synchronized (cache) {
            final Installed known = cache.get(stamp);  // read by another thread while this one waited
            if (known != null) return known;
            if (refusals.containsKey(stamp)) return null;
        }
        try {
            final Object info = new ModPackage.Json(readText(marker)).document();
            if (!(info instanceof Map)) return null;
            final Object sha = ((Map<?, ?>) info).get("sha256");
            final Object size = ((Map<?, ?>) info).get("size");
            final String json = readText(new File(dir, MANIFEST));
            final ModPackage.Manifest manifest;
            try {
                manifest = ModPackage.parse(json);
            } catch (IOException e) {
                synchronized (cache) {
                    refusals.put(stamp, e.getMessage());  // the file was read: it stays unusable until it is installed anew
                }
                writeBrief(dir, null, e.getMessage());
                return null;
            }
            if (!manifest.id.equals(dir.getName()) || !(sha instanceof String)) return null;
            lookAtMoves(manifest, dir);
            if (byHand(dir, manifest.reserved109())) {
                if (!toMove(manifest.id)) {  // put there by hand
                    synchronized (cache) {
                        refusals.put(stamp, String.format(Tr.t("%s only comes from the Mod Library. Install it there."), manifest.name));
                    }
                    return null;
                }
                // It moves soon: nothing about it is kept, here or in its folder.
                return new Installed(manifest.id, manifest, (String) sha, size instanceof Long ? (Long) size : 0, dir);
            }
            final Installed mod = new Installed(manifest.id, manifest, (String) sha, size instanceof Long ? (Long) size : 0, dir);
            synchronized (cache) {
                cache.put(stamp, mod);
            }
            writeBrief(dir, mod, null);
            return mod;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** The list in the player's order (top wins): saved ticks and order, a newly installed mod on top and on. */
    static List<Entry> load(AppSettings settings) { return load(settings, installedAll()); }

    private static List<Entry> load(AppSettings settings, List<Installed> mods) {
        final Map<String, Installed> found = new LinkedHashMap<>();
        for (Installed mod : mods) found.put(mod.id, mod);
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

    /** How many mods are ticked; quick, their lists read or not. */
    static int on(AppSettings settings) {
        int on = 0;
        for (Entry e : load(settings, namedAll())) if (e.on) ++on;
        return on;
    }

    static void save(AppSettings settings, List<Entry> entries) {
        final StringBuilder out = new StringBuilder();
        for (Entry e : entries) out.append(e.on ? '1' : '0').append('|').append(e.mod.id).append('\n');
        settings.setMods(out.toString());
    }

    // --- what the game plays --------------------------------------------------------------------------

    /** The ticked mods, lowest priority first (as ModLayer applies them), the base and the key. */
    static final class Plan {
        final List<Entry> entries;  // as the player has them, the top one first
        /** Not always the player's order: where it makes no difference, every order is this one (ModLayer.canonical). */
        List<ModLayer.Mod> applyOrder = new ArrayList<>();
        boolean ordered = true;  // false: that order isn't known from the mods' names alone; the player's then
        String baseTag = "jp";
        String patchId = "";
        File patchRoot;
        String key;  // null: no mod ticked

        Plan(List<Entry> entries) { this.entries = entries; }
    }

    static Plan plan(AppSettings settings) { return plan(settings, installedAll()); }

    /**
     * plan() for its key and the mods' names only (namedAll). While the layer of that key isn't there and a mod has no
     * BRIEF, plan() itself: it leaves out a mod this app can't use, which the first bytes of its mod.json don't tell.
     * What the game plays: in a co-op session as player 2 these are player 1's mods (playing).
     */
    private static Plan named(Context context, AppSettings settings) {
        final Plan plan = playing(context, settings, namedAll());
        if (!plan.ordered) return playing(context, settings, installedAll());
        if (ready || plan.key == null || ModLayer.ready(layerDir(plan), plan.key) != null) return plan;
        for (Entry e : plan.entries) {
            if (e.on && e.mod.targetBytes < 0 && e.mod.manifest.files.isEmpty()) return playing(context, settings, installedAll());
        }
        return plan;
    }

    /** The plan the game plays: the ticked mods, or player 1's in their order while CoopFollow has them noted. */
    private static Plan playing(Context context, AppSettings settings, List<Installed> mods) {
        final List<CoopMods.Mod> session = CoopFollow.mods(context);
        // Theirs as it is told: the key must be the one they have, also when their app merges in the order of their list.
        return session == null ? plan(settings, mods) : plan(sessionEntries(session, mods), settings.activePatch(), null);
    }

    /** Player 1's mods as rows, all ticked. One that went or changed since is left out: the room then says so (another key). */
    static List<Entry> sessionEntries(List<CoopMods.Mod> session, List<Installed> mods) {
        final List<Entry> entries = new ArrayList<>();
        for (CoopMods.Mod want : session) {
            for (Installed mod : mods) if (want.equals(mod.coopMod())) entries.add(new Entry(mod, true));
        }
        return entries;
    }

    private static Plan plan(AppSettings settings, List<Installed> mods) {
        return plan(load(settings, mods), settings.activePatch(), settings);
    }

    /**
     * `player` (lowest priority first) in the order it is merged in, or null when that isn't known from the names alone.
     * It is noted in the settings with the list it is for, so the game's process finds it without reading every mod's list.
     */
    private static List<ModLayer.Mod> mergeOrder(AppSettings settings, List<ModLayer.Mod> player) {
        if (player.size() < 2) return player;
        final String list = "1 " + ModLayer.key("", player);  // (1: the rule; another number when canonical() changes)
        final String[] noted = settings.modsOrder().split("\\|");
        if (noted.length == 2 && noted[0].equals(list)) {
            final Map<String, ModLayer.Mod> byId = new HashMap<>();
            for (ModLayer.Mod m : player) byId.put(m.id, m);
            final List<ModLayer.Mod> out = new ArrayList<>();
            for (String id : noted[1].split(",")) if (byId.containsKey(id)) out.add(byId.remove(id));
            if (byId.isEmpty()) return out;
        }
        for (ModLayer.Mod m : player) if (!m.manifest.whole) return null;
        final List<ModLayer.Mod> out = ModLayer.canonical(player);
        final StringBuilder ids = new StringBuilder(list).append('|');
        for (int i = 0; i < out.size(); ++i) ids.append(i == 0 ? "" : ",").append(out.get(i).id);
        settings.setModsOrder(ids.toString());
        return out;
    }

    /** `settings` null: the mods are merged as they are listed. */
    private static Plan plan(List<Entry> entries, String active, AppSettings settings) {
        final Plan plan = new Plan(entries);
        for (int i = plan.entries.size() - 1; i >= 0; --i) {
            final Entry e = plan.entries.get(i);
            if (e.on) plan.applyOrder.add(e.mod.layerMod());
        }
        final List<ModLayer.Mod> order = settings != null ? mergeOrder(settings, plan.applyOrder) : plan.applyOrder;
        plan.ordered = order != null;
        if (order != null) plan.applyOrder = order;
        final String patch = active.isEmpty() ? null : GamePatch.installedVersion(active);
        if (patch != null) {
            plan.patchId = active;
            plan.patchRoot = GamePatch.root(active);
            plan.baseTag = ModLayer.baseTag(active, patch);
        }
        if (!plan.applyOrder.isEmpty()) plan.key = ModLayer.key(plan.baseTag, plan.applyOrder);
        return plan;
    }

    /**
     * What the layer of `plan` is made from besides the mods and the patch, noted in layer.json: the game file (another dump
     * may differ), the app's version, and its rule of signed mods when one of the mods must be signed (ModLayer.changed
     * compares them).
     */
    private static Map<String, String> madeFrom(Context context, Plan plan) {
        final Map<String, String> from = new LinkedHashMap<>();
        final Uri source = AppFiles.gameSource(context);
        from.put("game", source != null ? source.toString() : "unpacked");
        from.put("disc", AppFiles.gameStamp(context));
        from.put("app", BuildConfig.VERSION_NAME);
        for (ModLayer.Mod m : plan.applyOrder) {
            if (m.manifest.reserved109() || own(m.packageFile.getParentFile())) from.put("signed", ModSign.rule(BuildConfig.VERSION_NAME));
        }
        return from;
    }

    /** The finished layer for the ticked mods now, made from this game file and by this app's rule of signed mods, or null. */
    static File readyLayer(Context context, Plan plan) {
        if (plan.key == null) return null;
        final File dir = ModLayer.ready(layerDir(plan), plan.key);
        if (dir == null) return null;
        final ModLayer.Result info = ModLayer.readInfo(dir);
        return info != null && ModLayer.changed(info, madeFrom(context, plan)) == null ? dir : null;
    }

    /** What the last build for the ticked mods found (refusals, overrides), or null when not built yet. */
    static ModLayer.Result layerInfo(Context context, Plan plan) {
        return ModLayer.readInfo(readyLayer(context, plan));
    }

    /**
     * The language the game file itself was translated to, "id" or "en", while mods are played; else "". The game then shows
     * their names as it does with the in-app patch (utage_roster.cpp).
     */
    static String translatedDisc(Context context, AppSettings settings) {
        final ModLayer.Result info = home() == null ? null : layerInfo(context, named(context, settings));
        final String language = info == null ? null : info.extra.get("disc_language");
        return language == null || language.equals("ja") ? "" : language;
    }

    /** Whether the game needs a layer it doesn't have yet: ticked mods, and none built for them. */
    static boolean needsBuild(Context context, AppSettings settings) {
        if (home() == null) return false;
        final Plan plan = named(context, settings);
        return plan.key != null && readyLayer(context, plan) == null;
    }

    /** Why needsBuild says so, in ModLayer.whyAnew's words for the log (PrepareReason has the player's); "": it doesn't. */
    static String whyAnew(Context context, AppSettings settings) {
        final Plan plan = named(context, settings);
        final File layers = layerDir(plan);
        if (plan.key == null || layers == null) return "";
        final Map<String, String> now = madeFrom(context, plan);
        String why = ModLayer.whyAnew(layers, plan.key, plan.baseTag, plan.applyOrder, now);
        // The first of the project's own characters, or the last one switched off: the layer before is in the other place.
        for (File other : layerDirs()) {
            if (why.equals("there was none") && !other.equals(layers)) {
                why = ModLayer.whyAnew(other, plan.key, plan.baseTag, plan.applyOrder, now);
            }
        }
        return why;
    }

    /** Config.toml's first overlay root: the layer, when it is ready and holds files; else null. */
    static File overlayRoot(Context context, AppSettings settings) {
        if (home() == null) return null;
        final File dir = readyLayer(context, named(context, settings));
        final ModLayer.Result info = ModLayer.readInfo(dir);
        return info != null && !info.files.isEmpty() ? dir : null;
    }

    /** The mods' texture packs the game plays, top mod first: only of the mods the layer took. */
    static List<File> texturePacks(Context context, AppSettings settings) {
        final List<File> packs = new ArrayList<>();
        if (home() == null) return packs;
        final Plan plan = named(context, settings);
        final ModLayer.Result info = layerInfo(context, plan);
        if (info == null) return packs;
        final List<String> player = new ArrayList<>(), applied = new ArrayList<>();
        for (Entry e : plan.entries) if (e.on) player.add(0, e.mod.id);
        for (ModLayer.Mod m : plan.applyOrder) applied.add(m.id);
        final List<String> order = ModLayer.textureOrder(player, applied, info.kept);
        for (int i = order.size() - 1; i >= 0; --i) {
            final Installed mod = named(order.get(i));
            final File textures = mod != null ? mod.textures() : null;
            if (textures != null) packs.add(textures);
        }
        return packs;
    }

    /** For the save state tag: "+m:<first 8 of the key>" while a layer is played, else "". */
    static String stateTag(Context context, AppSettings settings) {
        if (home() == null) return "";
        final Plan plan = named(context, settings);
        return readyLayer(context, plan) != null ? "+m:" + plan.key.substring(0, 8) : "";
    }

    /** Co-op's check between two phones (BASARA_MODS): the mods played, "id version" each, or "" for none. */
    static String playedNames(Context context, AppSettings settings) {
        if (home() == null) return "";
        final Plan plan = named(context, settings);
        if (readyLayer(context, plan) == null) return "";
        final StringBuilder s = new StringBuilder();
        for (int i = plan.applyOrder.size() - 1; i >= 0; --i) {
            final ModLayer.Mod m = plan.applyOrder.get(i);
            s.append(s.length() == 0 ? "" : ", ").append(m.id).append(' ').append(m.version);
        }
        return s.toString();
    }

    /**
     * The mods played, exactly (BASARA_MODS_SET): what the other phone of a room has to play too. Top first, none: empty. In
     * the order they are merged in: a phone that takes this list as it is gets this phone's key.
     */
    static List<CoopMods.Mod> played(Context context, AppSettings settings) {
        final List<CoopMods.Mod> mods = new ArrayList<>();
        if (home() == null) return mods;
        final Plan plan = named(context, settings);
        if (readyLayer(context, plan) == null) return mods;
        for (ModLayer.Mod m : plan.applyOrder) mods.add(0, new CoopMods.Mod(m.id, m.version, m.sha256));
        return mods;
    }

    /** Every mod on this phone, ticked or not, by id. */
    static Map<String, CoopMods.Mod> onPhone() {
        final Map<String, CoopMods.Mod> mods = new HashMap<>();
        for (Installed mod : namedAll()) mods.put(mod.id, mod.coopMod());
        return mods;
    }

    /** For the log: the ticked mods and the layer, or "none". */
    static String logLine(Context context, AppSettings settings) {
        if (home() == null) return "none (no file access)";
        final Plan plan = named(context, settings);
        if (plan.key == null) return CoopFollow.mods(context) != null ? "none (player 1's list)" : "none";
        final StringBuilder s = new StringBuilder();
        for (int i = plan.applyOrder.size() - 1; i >= 0; --i) {
            final ModLayer.Mod m = plan.applyOrder.get(i);
            s.append(s.length() == 0 ? "" : ", ").append(m.id).append(' ').append(m.version);
        }
        final ModLayer.Result info = layerInfo(context, plan);
        s.append(" (layer ").append(plan.key, 0, 8);
        if (info == null) s.append(", not built");
        else s.append(", ").append(info.files.size()).append(" files, disc: ").append(info.extra.get("disc_name"));
        if (info != null && !info.refused.isEmpty()) s.append(", refused ").append(info.refused.keySet());
        if (CoopFollow.mods(context) != null) s.append(", player 1's list");
        return s.append(')').toString();
    }

    // --- building the layer -------------------------------------------------------------------------

    /**
     * Builds the layer for the mods the game plays when it isn't there (off the UI thread). Returns its result (also when
     * it was there already), or null when no mod is ticked or `cancel` was set. Thrown when it can't be made: the
     * game then starts without mods. The layer of the player's own list stays while a co-op session plays another one.
     */
    static ModLayer.Result build(Context context, AppSettings settings, ModLayer.Progress progress, AtomicBoolean cancel)
            throws IOException {
        if (home() == null) throw new IOException(Tr.t("Allow file access first."));
        synchronized (READING) {
            moveOwn();
        }
        final List<Installed> installed = installedAll();
        final Plan plan = playing(context, settings, installed);
        if (plan.key == null) return null;
        final File layers = layerDir(plan);
        final String own = CoopFollow.ownPatch(context);
        final String keep = own != null ? plan(load(settings, installed), own, settings).key : null;
        final File ready = readyLayer(context, plan);
        if (ready != null) return ModLayer.readInfo(ready);
        if (!AppFiles.gameReady(context)) throw new IOException(Tr.t("Choose your game file first."));
        final Map<String, String> now = madeFrom(context, plan), extra = new LinkedHashMap<>(now);
        extra.put("signed", ModSign.rule(BuildConfig.VERSION_NAME));
        for (ModLayer.Mod m : plan.applyOrder) if (m.manifest.asksForLater()) extra.put(ModLayer.LATER, "yes");
        extra.put("mods", ModLayer.names(plan.applyOrder));
        // One line in the log each time, with the reason: a player says the mods are prepared again and again (2026-12-25).
        final String why = "because " + ModLayer.whyAnew(layers, plan.key, plan.baseTag, plan.applyOrder, now)
                + (own != null ? " (player 1's list)" : "") + " [" + plan.key.substring(0, 8) + "]";
        final long start = SystemClock.elapsedRealtime();
        String done = "layer: not made: ";
        try (GamePatch.Originals originals = GamePatch.Originals.open(context)) {
            final ModLayer.Files disc = path -> originals.read("files/" + path);
            final ModLayer.Files patch = plan.patchRoot != null ? patchFiles(plan.patchRoot) : null;
            final ModLayer.Result result = ModLayer.build(layers, disc, patch, plan.applyOrder, plan.baseTag,
                    BuildConfig.VERSION_NAME, extra, keep, progress, cancel);
            if (result != null) for (File other : layerDirs()) if (!other.equals(layers)) ModLayer.tidy(other, null, keep);
            if (result == null) done = "layer: stopped by the player, was to be made ";
            else done = String.format(Locale.ROOT, "layer: made in %.1f s, %d files, disc: %s, ", (SystemClock.elapsedRealtime() - start) / 1000.0,
                    result.files.size(), result.extra.get("disc_name"));
            return result;
        } finally {
            ErrorLog.write(context, done + why, null, null);
        }
    }

    /** The bytes of the target files, to judge whether a build can run in the game's own start (small ones). */
    static long buildSize(Context context, AppSettings settings) {
        long total = 0;
        for (Entry e : named(context, settings).entries) if (e.on) total += e.mod.targetBytes();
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
    static void skipOnce(Context context, AppSettings settings) {
        final Plan plan = named(context, settings);
        final File layers = layerDir(plan);
        if (layers == null || plan.key == null || (!layers.isDirectory() && !layers.mkdirs())) return;
        try {
            write(new File(layers, "skip-" + plan.key), String.valueOf(System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
            // the game's start tries a small build again: no harm
        }
    }

    /** Whether skipOnce was set for the ticked mods in the last few minutes. */
    static boolean skippedRecently(Context context, AppSettings settings) {
        final Plan plan = named(context, settings);
        final File layers = layerDir(plan);
        if (layers == null || plan.key == null) return false;
        final File marker = new File(layers, "skip-" + plan.key);
        return marker.isFile() && Math.abs(System.currentTimeMillis() - marker.lastModified()) < 10 * 60_000L;
    }

    /** After the game found a file of the layer damaged: it is made again at the next start. */
    static void dropLayers() {
        for (File layers : layerDirs()) ModLayer.deleteRecursively(layers);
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

    private static ModIndex index;
    private static final Object OFFERS = new Object();

    /** The packages on the phone to install or to update with (ModIndex); one reader at a time, off the UI thread. */
    static List<ModIndex.Pack> offers(Context context) {
        synchronized (OFFERS) {
            if (index == null) {
                index = new ModIndex(new File(context.getCacheDir(), "mod-packages.json"),
                        BuildConfig.VERSION_NAME + " " + BuildConfig.VERSION_CODE);
            }
            final Map<String, String> installed = new HashMap<>();
            for (Installed mod : installedAll()) installed.put(mod.id, mod.version());
            final List<ModIndex.Pack> offers = index.offers(packageFiles(), installed);
            // checkOrigin refuses these: no row that can only end in an error.
            if (ModSign.released(BuildConfig.VERSION_NAME)) offers.removeIf(p -> ModPackage.RESERVED.contains(p.id) || ModSign.marked(p.file));
            LauncherTimes.packages(index);
            return offers;
        }
    }

    /** The manifest of the package at `file` (its zip read, checked); thrown when it can't be used. */
    static ModPackage.Manifest read(File file) throws IOException {
        try (ModPackage pkg = ModPackage.open(file)) {
            return pkg.manifest;
        }
    }

    /**
     * Thrown when the package at `file` is no download of the Mod Library and one of the project's characters, by its id or by
     * its signature; a test build takes it.
     */
    static void checkOrigin(ModPackage.Manifest manifest, File file, boolean fromLibrary, String appVersion) throws IOException {
        if (!fromLibrary && ModSign.released(appVersion) && ModSign.ours(manifest, file)) {
            throw new IOException(String.format(Tr.t("%s only comes from the Mod Library. Install it there."), manifest.name));
        }
    }

    /** Installs a package that the player has as a file. */
    static Installed install(File file) throws IOException { return install(file, false); }

    /**
     * Installs the package at `file` as its id's folder (replacing an installed version), its copy checked and its
     * texture pack unpacked; returns it. Off the UI thread. `fromLibrary`: download() got it and its SHA-256 fits.
     */
    private static Installed install(File file, boolean fromLibrary) throws IOException {
        if (home() == null || ownHome == null) throw new IOException(Tr.t("Allow file access first."));
        final ModPackage.Manifest manifest = read(file);
        checkOrigin(manifest, file, fromLibrary, BuildConfig.VERSION_NAME);
        final File home = homeOf(manifest, file);
        final File dir = new File(home, manifest.id);
        final File part = new File(home, "." + manifest.id + ".installing");
        ModLayer.deleteRecursively(part);
        if (!part.mkdirs()) throw new IOException(Tr.t("Couldn't write ") + part);
        if (home.getUsableSpace() < file.length() * 3 + (32L << 20)) {
            ModLayer.deleteRecursively(part);
            throw new IOException(String.format(Locale.ROOT, Tr.t("Not enough space: the mod needs %.0f MB, %.0f MB is free."),
                    file.length() * 3 / 1e6, home.getUsableSpace() / 1e6));
        }
        try {
            final File copy = new File(part, PACKAGE);
            final String sha256 = copy(file, copy);
            try (ModPackage pkg = ModPackage.open(copy)) {
                if (!pkg.manifest.id.equals(manifest.id)) throw new IOException(Tr.t("The mod package is damaged."));
                ModSign.check(copy, pkg.manifest, BuildConfig.VERSION_NAME);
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
            // The installed version steps aside until the new one is in its place: a failure here keeps it.
            final File old = new File(home, "." + manifest.id + ".old");
            ModLayer.deleteRecursively(old);
            if (dir.exists() && !dir.renameTo(old)) throw new IOException(Tr.t("Couldn't write ") + dir);
            if (!part.renameTo(dir)) {
                //noinspection ResultOfMethodCallIgnored
                old.renameTo(dir);
                throw new IOException(Tr.t("Couldn't write ") + dir);
            }
            ModLayer.deleteRecursively(old);
        } catch (IOException | RuntimeException e) {
            ModLayer.deleteRecursively(part);
            throw e;
        }
        looked = null;
        final Installed mod = installed(dir);
        if (mod == null) throw new IOException(Tr.t("The mod package is damaged."));
        return mod;
    }

    /**
     * Puts a newly installed mod at the top of the list, ticked. An update (or the same mod installed again) keeps
     * its tick and its place: the order is part of the layer's key, which co-op compares. Returns whether it is on.
     */
    static boolean addOnTop(AppSettings settings, String id) {
        for (String line : settings.mods().split("\n")) {
            if (line.equals("1|" + id)) return true;
            if (line.equals("0|" + id)) return false;
        }
        final List<Entry> entries = load(settings);
        Entry it = null;
        for (Entry e : entries) if (e.mod.id.equals(id)) it = e;
        if (it == null) return false;
        entries.remove(it);
        it.on = true;
        entries.add(0, it);
        save(settings, entries);
        return true;
    }

    /** Deletes mod `id`'s folder and its place in the list. */
    static void remove(AppSettings settings, String id) {
        final List<Entry> entries = load(settings);
        entries.removeIf(e -> e.mod.id.equals(id));
        final File dir = folder(id);
        if (dir != null) ModLayer.deleteRecursively(dir);
        tidyOwn();
        looked = null;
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
     * Downloads `online` into .download beside where it will be installed (going on from a stopped download), checks its size
     * and SHA-256, installs it and deletes the download. A broken connection is gone on from by itself (Download); `again` hears
     * of it. Off the UI thread; null when `cancel` was set.
     */
    static Installed download(PatchCatalog.OnlineMod online, Updater.Progress progress, Download.Again again, AtomicBoolean cancel)
            throws IOException {
        if (home() == null || ownHome == null) throw new IOException(Tr.t("Allow file access first."));
        // (one that only the app may fetch is one of ours, or a member's: not where a file manager gets at it)
        final File dir = new File(ModPackage.RESERVED.contains(online.id) || !online.headers.isEmpty() ? ownHome : home(), ".download");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(Tr.t("Couldn't write ") + dir);
        final File file = new File(dir, online.id + "-" + online.version.replaceAll("[^0-9A-Za-z._-]", "_") + EXTENSION);
        final File part = new File(dir, file.getName() + ".part");
        if (online.size > 0 && dir.getUsableSpace() < online.size * 3 - part.length() + (32L << 20)) {
            throw new IOException(String.format(Locale.ROOT, Tr.t("Not enough space: the download needs %.0f MB, %.0f MB is free."),
                    online.size / 1e6, dir.getUsableSpace() / 1e6));
        }
        if (online.size > 0 && part.length() > online.size) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
        final boolean[] opened = new boolean[1];
        try (Download.Part to = new Download.Part(part)) {
            if (!Download.run(() -> {
                if (opened[0] && online.renew != null) online.renew.run();  // its link is good for minutes only
                opened[0] = true;
                final java.net.HttpURLConnection connection = Updater.open(online.url);
                for (Map.Entry<String, String> h : online.headers.entrySet()) connection.setRequestProperty(h.getKey(), h.getValue());
                if (!online.headers.isEmpty()) connection.setInstanceFollowRedirects(false);
                return connection;
            }, to, online.size, online.size > 0 ? online.size : DOWNLOAD_LIMIT, cancel::get, progress::update, again)) return null;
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
            // The list (online list, mod library) names the mod: a package of another id or version is not it.
            final ModPackage.Manifest got = read(file);
            if (!got.id.equals(online.id) || ModPackage.compareVersions(got.version, online.version) != 0) {
                throw new IOException(String.format(Tr.t("The download is %s v%s, not the %s v%s the list names."),
                        got.id, got.version, online.id, online.version));
            }
            return install(file, online.sha256 != null && !online.sha256.isEmpty());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    // --- what each row says ---------------------------------------------------------------------------

    private static final Object OVERRIDES = new Object();
    private static String overridesKey, overridesAsked;  // Plan.key: of `overrides`; of what a thread works out now
    private static Map<String, Set<String>> overrides;

    /**
     * ModLayer.overrides of the ticked mods, or null while it isn't known: then a thread works it out (once per list of
     * mods) and `redraw` runs on the UI thread. Never on the UI thread itself: with four new characters on it took
     * seconds there at every drawing ("not responding", POCO X6, 2026-12-22).
     */
    private static Map<String, Set<String>> overrides(Plan plan, Runnable redraw) {
        if (plan.key == null) return Collections.emptyMap();
        synchronized (OVERRIDES) {
            if (plan.key.equals(overridesKey)) return overrides;
            if (plan.key.equals(overridesAsked)) return null;
            overridesAsked = plan.key;
        }
        new Thread(() -> {
            workOut(plan);
            new android.os.Handler(android.os.Looper.getMainLooper()).post(redraw);
        }, "mod-overrides").start();
        return null;
    }

    private static void workOut(Plan plan) {
        final Map<String, Set<String>> made = ModLayer.overrides(plan.applyOrder);
        synchronized (OVERRIDES) {
            overrides = made;
            overridesKey = plan.key;
            if (plan.key.equals(overridesAsked)) overridesAsked = null;
        }
    }

    /** Reads what warnings() needs for the ticked mods, so that drawing them only looks it up. Off the UI thread. */
    static void prepareWarnings(Context context, AppSettings settings) {
        if (home() == null) return;
        final Plan plan = plan(settings);
        if (plan.key == null || layerInfo(context, plan) != null) return;
        synchronized (OVERRIDES) {
            if (plan.key.equals(overridesKey)) return;
        }
        workOut(plan);
    }

    /**
     * Per mod id, the warnings its row shows (empty: none), from the rules, the manifests and the last build. Quick: what
     * would take a while is left out at first, and `redraw` runs on the UI thread once it is known.
     */
    static Map<String, List<String>> warnings(Context context, Plan plan, Runnable redraw) {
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
            lines.addAll(ModPackage.later(mf));
            // Its texture pack made for the other base (the Japanese game, or a patch: TextureBase).
            final File textures = e.on ? e.mod.textures() : null;
            final String base = textures != null ? TexturePacks.modBaseWarning(mf.texturesBase, textures) : null;
            if (base != null) lines.add(base);
            out.put(e.mod.id, lines);
        }
        Map<String, Set<String>> overrides = info != null ? info.overriddenBy : overrides(plan, redraw);
        if (overrides == null) overrides = Collections.emptyMap();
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
