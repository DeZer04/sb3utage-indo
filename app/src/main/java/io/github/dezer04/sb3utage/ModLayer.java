package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The mods' merged files (docs/sb3umod-spec.md, "Applying"): for each game file the active mods change, the
 * active patch's file (or the original disc's) with each mod's members put in, lowest priority first, every
 * member checked against the original disc by SHA-1. Written as a Riivolution root, SB3Utage/Mods/.layer/<key>
 * (riivolution/S3HJ08_mods.xml, sb3umods/...), which the runtime lays over the patch (Config.toml overlay_roots =
 * [layer, patch]: the first root wins). A mod whose check fails is refused whole: the layer is built again
 * without it, and layer.json says why. Plain Java: the PC test harness runs it as it is.
 */
final class ModLayer {
    static final String XML_NAME = "S3HJ08_mods.xml";
    static final String FOLDER = "sb3umods";
    static final String MARKER = "layer.json";
    private static final String MERGE = "sb3umod-merge-1";

    private ModLayer() {}

    private static String t(String english) { return ModPackage.t(english); }

    /** A source of game files: the original disc, or the active patch. */
    interface Files {
        /** The file at `path` ("nativeWii/..." below files/), or null when it has none. */
        byte[] read(String path) throws IOException;
    }

    interface Progress {
        void update(int done, int total, String path);
    }

    /** An installed mod as the layer takes it: its package and what identifies this copy of it. */
    static final class Mod {
        final String id, version, sha256;
        final File packageFile;
        final ModPackage.Manifest manifest;

        Mod(String id, String version, String sha256, File packageFile, ModPackage.Manifest manifest) {
            this.id = id;
            this.version = version;
            this.sha256 = sha256;
            this.packageFile = packageFile;
            this.manifest = manifest;
        }

        String name() { return manifest != null ? manifest.name : id; }
    }

    /** What a build made (also read back from layer.json). */
    static final class Result {
        String key = "", base = "";
        final List<String> kept = new ArrayList<>();                     // apply order
        final Map<String, String> refused = new LinkedHashMap<>();        // id -> why
        final Map<String, Set<String>> overriddenBy = new LinkedHashMap<>();  // id -> mods that win some of its parts
        final Map<String, Integer> sharedWithPatch = new LinkedHashMap<>();   // id -> members the patch changed too
        final List<String> files = new ArrayList<>();                    // disc paths in the layer
        final Map<String, String> extra = new LinkedHashMap<>();         // the caller's own notes (game file...)
        boolean create;
    }

    /** A mod refused while merging: the build starts again without it. */
    private static final class Refusal extends Exception {
        final String id;

        Refusal(String id, String reason) {
            super(reason);
            this.id = id;
        }
    }

    /** "jp" for the original game, else "<patch id>@<version>". */
    static String baseTag(String patchId, String patchVersion) {
        return patchId == null || patchId.isEmpty() ? "jp" : patchId + "@" + (patchVersion == null ? "" : patchVersion);
    }

    /** The layer key: sha1(MERGE + base + per mod in apply order id@version:sha256), hex. */
    static String key(String baseTag, List<Mod> applyOrder) {
        final StringBuilder s = new StringBuilder(MERGE).append(baseTag);
        for (Mod m : applyOrder) s.append(m.id).append('@').append(m.version).append(':').append(m.sha256);
        return hex(sha1(s.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * The rules checked before merging (app version, base, conflicts, requires): id -> why, for the mods that stay
     * off. `applyOrder` lowest priority first; a conflict keeps the higher one.
     */
    static Map<String, String> precheck(List<Mod> applyOrder, String appVersion, String baseTag) {
        return precheck(applyOrder, appVersion, baseTag, Collections.emptyMap());
    }

    /** precheck, with `already` refused (while merging) before the conflicts and requires are weighed. */
    private static Map<String, String> precheck(List<Mod> applyOrder, String appVersion, String baseTag,
                                                Map<String, String> already) {
        final Map<String, String> refused = new LinkedHashMap<>(already);
        final String baseId = baseTag.contains("@") ? baseTag.substring(0, baseTag.indexOf('@')) : baseTag;
        for (Mod m : applyOrder) {
            final ModPackage.Manifest mf = m.manifest;
            if (refused.containsKey(m.id)) continue;
            if (mf == null) {
                refused.put(m.id, t("The mod package is damaged."));
            } else if (!mf.appMin.isEmpty() && appVersion != null && ModPackage.compareVersions(appVersion, mf.appMin) < 0) {
                refused.put(m.id, String.format(t("Needs SB3Utage %s or newer."), mf.appMin));
            } else if (!mf.basesAny && !mf.tested.contains(baseTag) && !mf.tested.contains(baseId)) {
                refused.put(m.id, String.format(t("Made only for: %s."), String.join(", ", mf.tested)));
            }
        }
        // Conflicts: from the top of the list down, a mod is kept unless it clashes with one kept already.
        final List<Mod> kept = new ArrayList<>();
        for (int i = applyOrder.size() - 1; i >= 0; --i) {
            final Mod m = applyOrder.get(i);
            if (refused.containsKey(m.id)) continue;
            Mod clash = null;
            for (Mod k : kept) {
                if (m.manifest.conflicts.contains(k.id) || k.manifest.conflicts.contains(m.id)) clash = k;
            }
            if (clash != null) refused.put(m.id, String.format(t("Can't be on together with %s."), clash.name()));
            else kept.add(0, m);
        }
        // Requires: each one on and lower in priority; refusing one may break another, so until nothing changes.
        for (boolean again = true; again; ) {
            again = false;
            for (int i = 0; i < kept.size(); ++i) {
                final Mod m = kept.get(i);
                for (String need : m.manifest.requires) {
                    int at = -1;
                    for (int j = 0; j < kept.size(); ++j) if (kept.get(j).id.equals(need)) at = j;
                    if (at >= 0 && at < i) continue;
                    String needName = need;
                    for (Mod a : applyOrder) if (a.id.equals(need)) needName = a.name();
                    refused.put(m.id, at < 0 ? String.format(t("Needs the mod %s, turned on."), needName)
                            : String.format(t("Needs %s below it in the list."), needName));
                    kept.remove(i);
                    again = true;
                    break;
                }
                if (again) break;
            }
        }
        return refused;
    }

    /**
     * Which mods win parts of each mod (the same member, or the whole file), from the manifests alone: id -> the
     * ids above it that override some of it. `applyOrder` lowest priority first.
     */
    static Map<String, Set<String>> overrides(List<Mod> applyOrder) {
        final Map<String, Set<String>> out = new LinkedHashMap<>();
        final Map<String, String> owner = new HashMap<>();  // "path|member key" or "path|*" -> id
        for (Mod m : applyOrder) {
            if (m.manifest == null) continue;
            for (ModPackage.Target target : m.manifest.files) {
                final String path = target.path.toLowerCase(Locale.ROOT);
                if (!target.arc) {
                    // The whole file: every earlier part of it goes.
                    for (Map.Entry<String, String> e : owner.entrySet()) {
                        if (e.getKey().startsWith(path + "|") && !e.getValue().equals(m.id)) {
                            out.computeIfAbsent(e.getValue(), k -> new LinkedHashSet<>()).add(m.id);
                        }
                    }
                    owner.keySet().removeIf(k -> k.startsWith(path + "|"));
                    owner.put(path + "|*", m.id);
                    continue;
                }
                final String whole = owner.get(path + "|*");
                if (whole != null && !whole.equals(m.id)) out.computeIfAbsent(whole, k -> new LinkedHashSet<>()).add(m.id);
                for (ModPackage.Op op : target.ops) {
                    final String prev = owner.put(path + "|" + op.key(), m.id);
                    if (prev != null && !prev.equals(m.id)) out.computeIfAbsent(prev, k -> new LinkedHashSet<>()).add(m.id);
                }
            }
        }
        return out;
    }

    private static final Pattern FOLDER_TAG = Pattern.compile("<folder\\b[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTERNAL = Pattern.compile("\\bexternal\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern DISC = Pattern.compile("\\bdisc\\s*=\\s*\"([^\"]*)\"");

    /**
     * A Riivolution package at `root` (riivolution/*.xml beside its folders: an installed patch) as a source of
     * files: its XMLs' folder patches with a disc path (external -> disc; XMLs in name order, the later mapping
     * wins, as the runtime takes them), else its S3HJ08 folder (every patch the app installs).
     */
    static Files riivolutionFiles(File root) {
        final List<String[]> folders = new ArrayList<>();  // {external, disc}, both without outer slashes
        final File[] xmls = new File(root, "riivolution").listFiles((d, n) -> n.toLowerCase(Locale.ROOT).endsWith(".xml"));
        if (xmls != null) {
            Arrays.sort(xmls);
            for (File xml : xmls) {
                try {
                    final String text = new String(java.nio.file.Files.readAllBytes(xml.toPath()), StandardCharsets.UTF_8);
                    final Matcher tag = FOLDER_TAG.matcher(text);
                    while (tag.find()) {
                        final Matcher e = EXTERNAL.matcher(tag.group()), d = DISC.matcher(tag.group());
                        if (e.find() && d.find()) folders.add(new String[] {trimSlashes(e.group(1)), trimSlashes(d.group(1))});
                    }
                } catch (IOException ignored) {
                    // an unreadable XML maps nothing
                }
            }
        }
        if (folders.isEmpty()) folders.add(new String[] {"S3HJ08/nativeWii", "nativeWii"});
        return path -> {
            final String lower = path.toLowerCase(Locale.ROOT);
            for (int i = folders.size() - 1; i >= 0; --i) {
                final String disc = folders.get(i)[1];
                final String rest;
                if (disc.isEmpty()) rest = path;  // the whole disc
                else if (lower.startsWith(disc.toLowerCase(Locale.ROOT) + "/")) rest = path.substring(disc.length() + 1);
                else continue;
                final File file = new File(new File(root, folders.get(i)[0]), rest);
                if (file.isFile()) return java.nio.file.Files.readAllBytes(file.toPath());
            }
            return null;
        };
    }

    private static String trimSlashes(String s) {
        String out = s.replace('\\', '/');
        while (out.startsWith("/")) out = out.substring(1);
        while (out.endsWith("/")) out = out.substring(0, out.length() - 1);
        return out;
    }

    /** The finished layer for `key` under `layers` (its marker written last), or null. */
    static File ready(File layers, String key) {
        if (layers == null || key == null) return null;
        final File dir = new File(layers, key);
        return new File(dir, MARKER).isFile() ? dir : null;
    }

    /**
     * Builds the layer for `applyOrder` (lowest priority first) over `patch` (null: the original game) into
     * `layers`/<key>, written to a temporary folder first and renamed when whole; the other layers there are
     * deleted. Thrown when it can't be made at all (the game file can't be read, no space); a mod that fails its
     * checks is only left out (Result.refused). Returns null when `cancel` was set.
     */
    static Result build(File layers, Files disc, Files patch, List<Mod> applyOrder, String baseTag, String appVersion,
                        Map<String, String> extra, Progress progress, AtomicBoolean cancel) throws IOException {
        final String key = key(baseTag, applyOrder);
        if (!layers.isDirectory() && !layers.mkdirs()) throw new IOException(t("Couldn't write ") + layers);
        final File temp = new File(layers, key + ".tmp-" + Long.toHexString(System.nanoTime()));
        final Map<String, String> failedMerge = new LinkedHashMap<>();
        Result result;
        try {
            while (true) {
                deleteRecursively(temp);
                // A mod refused while merging may break another's "requires": the rules are weighed again.
                final Map<String, String> refused = precheck(applyOrder, appVersion, baseTag, failedMerge);
                final List<Mod> active = new ArrayList<>();
                for (Mod m : applyOrder) if (!refused.containsKey(m.id)) active.add(m);
                result = new Result();
                result.refused.putAll(refused);
                try {
                    if (!merge(temp, disc, patch, active, result, progress, cancel)) {
                        deleteRecursively(temp);
                        return null;
                    }
                    break;
                } catch (Refusal r) {
                    failedMerge.put(r.id, r.getMessage());
                }
            }
            result.key = key;
            result.base = baseTag;
            if (extra != null) result.extra.putAll(extra);
            writeXml(new File(temp, "riivolution"), result.create);
            writeText(new File(temp, MARKER), toJson(result));
            final File done = new File(layers, key);
            deleteRecursively(done);
            if (!temp.renameTo(done)) throw new IOException(t("Couldn't write ") + done);
        } catch (IOException | RuntimeException | Error e) {
            deleteRecursively(temp);
            throw e;
        }
        // Layers of other mod lists or patches: made again when they come back (they are small).
        final File[] others = layers.listFiles();
        if (others != null) {
            for (File other : others) {
                if (other.getName().equals(key)) continue;
                // Another process's build in progress (the game's own, as a fallback) is left alone for a while.
                if (other.getName().contains(".tmp-") && System.currentTimeMillis() - other.lastModified() < 10 * 60_000L) continue;
                deleteRecursively(other);
            }
        }
        return result;
    }

    /** The merge into `out`; false when cancelled. */
    private static boolean merge(File out, Files disc, Files patch, List<Mod> active, Result result, Progress progress,
                                 AtomicBoolean cancel) throws IOException, Refusal {
        final TreeSet<String> paths = new TreeSet<>();
        for (Mod m : active) for (ModPackage.Target target : m.manifest.files) paths.add(target.path);
        final Map<String, ModPackage> packages = new HashMap<>();
        final Map<String, Set<String>> overriddenBy = new LinkedHashMap<>();
        final Map<String, Integer> shared = new LinkedHashMap<>();
        boolean create = false;
        try {
            for (Mod m : active) {
                try {
                    packages.put(m.id, ModPackage.open(m.packageFile));
                } catch (IOException e) {
                    throw new Refusal(m.id, e.getMessage());
                }
            }
            int done = 0;
            for (String path : paths) {
                if (cancel != null && cancel.get()) return false;
                if (progress != null) progress.update(done, paths.size(), path);
                final byte[] original = disc.read(path);
                final byte[] fromPatch = patch != null ? patch.read(path) : null;
                byte[] current = fromPatch != null ? fromPatch : original;
                final boolean patched = fromPatch != null;
                ArcFile arc = null, originalArc = null;
                final Map<String, String> owner = new HashMap<>();
                String wholeOwner = null;
                for (Mod m : active) {
                    ModPackage.Target target = null;
                    for (ModPackage.Target t : m.manifest.files) if (t.path.equals(path)) target = t;
                    if (target == null) continue;
                    final ModPackage pkg = packages.get(m.id);
                    if (target.origSize >= 0 && (original == null || original.length != target.origSize)) {
                        throw new Refusal(m.id, notOriginal(path));
                    }
                    if (!target.arc) {
                        final ModPackage.Op op = target.ops.get(0);
                        byte[] source = null;
                        if (!op.op.equals("add")) {
                            if (original == null || original.length != op.srcSize || !hex(sha1(original)).equals(op.srcSha1)) {
                                throw new Refusal(m.id, notOriginal(path));
                            }
                            source = original;
                        }
                        final byte[] made = result(m, pkg, op, source, path);
                        if (wholeOwner != null && !wholeOwner.equals(m.id)) addTo(overriddenBy, wholeOwner, m.id);
                        for (String prev : owner.values()) if (!prev.equals(m.id)) addTo(overriddenBy, prev, m.id);
                        owner.clear();
                        if (wholeOwner == null && patched && !Arrays.equals(fromPatch, original)) shared.merge(m.id, 1, Integer::sum);
                        wholeOwner = m.id;
                        if (original == null && fromPatch == null) create = true;
                        current = made;
                        arc = null;
                        continue;
                    }
                    if (original == null) throw new Refusal(m.id, notOriginal(path));
                    if (originalArc == null) {
                        try {
                            originalArc = ArcFile.parse(original);
                        } catch (IOException e) {
                            throw new Refusal(m.id, notOriginal(path));
                        }
                    }
                    if (arc == null) {
                        if (current == null) throw new Refusal(m.id, notOriginal(path));
                        try {
                            arc = ArcFile.parse(current);
                        } catch (IOException e) {
                            if (current == original) throw new Refusal(m.id, notOriginal(path));
                            throw new IOException(String.format(t("The patch's %s is damaged. Install the patch again."),
                                    display(path)));
                        }
                    }
                    if (wholeOwner != null && !wholeOwner.equals(m.id)) addTo(overriddenBy, wholeOwner, m.id);
                    for (ModPackage.Op op : target.ops) {
                        final String key = op.key();
                        ArcFile.Member source = null;
                        byte[] sourceBytes = null;
                        if (!op.op.equals("add")) {
                            source = originalArc.find(key);
                            if (source == null) {
                                throw new Refusal(m.id, String.format(t("Your game's %s has no %s: the mod is for another "
                                        + "version of the game."), display(path), op.member));
                            }
                            try {
                                sourceBytes = source.content();
                            } catch (IOException e) {
                                throw new Refusal(m.id, notOriginal(path));
                            }
                            if (sourceBytes.length != op.srcSize || !hex(sha1(sourceBytes)).equals(op.srcSha1)) {
                                throw new Refusal(m.id, notOriginal(path));
                            }
                        }
                        final byte[] made = op.op.equals("remove") ? null : result(m, pkg, op, sourceBytes, path);
                        final String prev = owner.put(key, m.id);
                        if (prev != null && !prev.equals(m.id)) addTo(overriddenBy, prev, m.id);
                        final ArcFile.Member base = arc.find(key);
                        if (base != null && prev == null && wholeOwner == null && patched
                                && changedByPatch(base, originalArc.find(key))) {
                            shared.merge(m.id, 1, Integer::sum);
                        }
                        if (op.op.equals("remove")) {
                            if (base != null) arc.members.remove(base);
                        } else if (base != null) {
                            base.set(made, op.flags);
                        } else {
                            arc.insert(insertAt(arc, originalArc, op), op.member, op.type, op.flags, made);
                        }
                    }
                }
                final byte[] bytes = arc != null ? arc.toBytes() : current;
                if (bytes == null) continue;  // nothing to write (cannot happen: a target always makes a file)
                final File file = new File(new File(out, FOLDER), path.substring("nativeWii/".length()));
                writeFile(file, bytes);
                result.files.add(path);
                ++done;
            }
            if (progress != null) progress.update(done, paths.size(), "");
        } finally {
            for (ModPackage p : packages.values()) p.close();
        }
        for (Mod m : active) result.kept.add(m.id);
        result.overriddenBy.putAll(overriddenBy);
        result.sharedWithPatch.putAll(shared);
        result.create = create;
        return true;
    }

    /** The checked result of a patch, replace or add op. */
    private static byte[] result(Mod m, ModPackage pkg, ModPackage.Op op, byte[] source, String path) throws Refusal {
        final byte[] made;
        try {
            final byte[] payload = pkg.payload(op.payload, 256L << 20);
            made = op.op.equals("patch") ? Vcdiff.decode(source, payload, (int) op.dstSize) : payload;
        } catch (IOException | RuntimeException e) {
            throw new Refusal(m.id, t("The mod package is damaged.") + " (" + display(path) + ")");
        }
        if (made.length != op.dstSize || !hex(sha1(made)).equals(op.dstSha1)) {
            throw new Refusal(m.id, t("The mod package is damaged.") + " (" + display(path) + ")");
        }
        return made;
    }

    /** Whether the patch's member differs from the original's (its content, not only its stream). */
    private static boolean changedByPatch(ArcFile.Member base, ArcFile.Member original) {
        if (original == null) return true;
        if (base.sameStream(original)) return false;
        if (base.size != original.size) return true;
        try {
            return !Arrays.equals(base.content(), original.content());
        } catch (IOException e) {
            return true;
        }
    }

    /** Where a member the base lacks goes: after `after`, else after its neighbour in the original, else last. */
    private static int insertAt(ArcFile arc, ArcFile originalArc, ModPackage.Op op) {
        if (op.after != null) {
            final int at = arc.indexOf(op.after);
            if (at >= 0) return at + 1;
        }
        final int inOriginal = op.op.equals("add") ? -1 : originalArc.indexOf(op.key());
        for (int i = inOriginal - 1; i >= 0; --i) {
            final int at = arc.indexOf(originalArc.members.get(i).key());
            if (at >= 0) return at + 1;
        }
        return op.op.equals("add") || inOriginal < 0 ? arc.members.size() : 0;
    }

    private static void addTo(Map<String, Set<String>> map, String id, String by) {
        map.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(by);
    }

    private static String notOriginal(String path) {
        return String.format(t("Your game's %s isn't the original disc's, so the mod can't be put on it."), display(path));
    }

    /** A disc path as players know it: rom/player/pl008/pl008.arc. */
    static String display(String path) {
        return path.startsWith("nativeWii/") ? path.substring("nativeWii/".length()) : path;
    }

    private static void writeXml(File dir, boolean create) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException(t("Couldn't write ") + dir);
        final String xml = "<wiidisc version=\"1\" root=\"\">\n"
                + "  <id game=\"S3H\" disc=\"0\" version=\"0\" />\n"
                + "  <options>\n"
                + "    <section name=\"Sengoku Basara 3 Utage (Mods)\">\n"
                + "      <option name=\"Mods\" default=\"1\">\n"
                + "        <choice name=\"Aktif\">\n"
                + "          <patch id=\"sb3umods\" />\n"
                + "        </choice>\n"
                + "      </option>\n"
                + "    </section>\n"
                + "  </options>\n"
                + "  <patch id=\"sb3umods\">\n"
                + "    <folder external=\"/" + FOLDER + "\" disc=\"/nativeWii\" create=\"" + create + "\" recursive=\"true\" />\n"
                + "  </patch>\n"
                + "</wiidisc>\n";
        writeText(new File(dir, XML_NAME), xml);
    }

    // --- layer.json -----------------------------------------------------------------------------------

    static String toJson(Result r) {
        final StringBuilder s = new StringBuilder("{\n");
        s.append(" \"key\": ").append(q(r.key)).append(",\n");
        s.append(" \"base\": ").append(q(r.base)).append(",\n");
        s.append(" \"kept\": ").append(list(r.kept)).append(",\n");
        s.append(" \"refused\": {");
        boolean first = true;
        for (Map.Entry<String, String> e : r.refused.entrySet()) {
            s.append(first ? "" : ", ").append(q(e.getKey())).append(": ").append(q(e.getValue()));
            first = false;
        }
        s.append("},\n \"overridden_by\": {");
        first = true;
        for (Map.Entry<String, Set<String>> e : r.overriddenBy.entrySet()) {
            s.append(first ? "" : ", ").append(q(e.getKey())).append(": ").append(list(new ArrayList<>(e.getValue())));
            first = false;
        }
        s.append("},\n \"shared_with_patch\": {");
        first = true;
        for (Map.Entry<String, Integer> e : r.sharedWithPatch.entrySet()) {
            s.append(first ? "" : ", ").append(q(e.getKey())).append(": ").append(e.getValue());
            first = false;
        }
        s.append("},\n \"extra\": {");
        first = true;
        for (Map.Entry<String, String> e : r.extra.entrySet()) {
            s.append(first ? "" : ", ").append(q(e.getKey())).append(": ").append(q(e.getValue()));
            first = false;
        }
        s.append("},\n \"create\": ").append(r.create).append(",\n");
        s.append(" \"files\": ").append(list(r.files)).append("\n}\n");
        return s.toString();
    }

    /** layer.json of the layer at `dir`, or null. */
    static Result readInfo(File dir) {
        if (dir == null) return null;
        final File marker = new File(dir, MARKER);
        if (!marker.isFile() || marker.length() > (1 << 20)) return null;
        try {
            final Object root = new ModPackage.Json(new String(java.nio.file.Files.readAllBytes(marker.toPath()),
                    StandardCharsets.UTF_8)).document();
            if (!(root instanceof Map)) return null;
            final Map<?, ?> o = (Map<?, ?>) root;
            final Result r = new Result();
            r.key = String.valueOf(o.get("key"));
            r.base = String.valueOf(o.get("base"));
            for (Object v : asList(o.get("kept"))) r.kept.add(String.valueOf(v));
            for (Object v : asList(o.get("files"))) r.files.add(String.valueOf(v));
            for (Map.Entry<?, ?> e : asMap(o.get("refused")).entrySet()) r.refused.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            for (Map.Entry<?, ?> e : asMap(o.get("overridden_by")).entrySet()) {
                final Set<String> by = new LinkedHashSet<>();
                for (Object v : asList(e.getValue())) by.add(String.valueOf(v));
                r.overriddenBy.put(String.valueOf(e.getKey()), by);
            }
            for (Map.Entry<?, ?> e : asMap(o.get("shared_with_patch")).entrySet()) {
                if (e.getValue() instanceof Long) r.sharedWithPatch.put(String.valueOf(e.getKey()), (int) (long) (Long) e.getValue());
            }
            for (Map.Entry<?, ?> e : asMap(o.get("extra")).entrySet()) r.extra.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            r.create = Boolean.TRUE.equals(o.get("create"));
            return r;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static List<?> asList(Object o) { return o instanceof List ? (List<?>) o : Collections.emptyList(); }

    private static Map<?, ?> asMap(Object o) { return o instanceof Map ? (Map<?, ?>) o : Collections.emptyMap(); }

    private static String q(String s) { return ModPackage.Json.quote(s == null ? "" : s); }

    private static String list(List<String> items) {
        final StringBuilder s = new StringBuilder("[");
        for (int i = 0; i < items.size(); ++i) s.append(i == 0 ? "" : ", ").append(q(items.get(i)));
        return s.append(']').toString();
    }

    // --- files ----------------------------------------------------------------------------------------

    private static void writeFile(File file, byte[] bytes) throws IOException {
        final File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException(t("Couldn't write ") + dir);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
    }

    private static void writeText(File file, String text) throws IOException {
        writeFile(file, text.getBytes(StandardCharsets.UTF_8));
    }

    static void deleteRecursively(File file) {
        final File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    static byte[] sha1(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-1").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] bytes) {
        final StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(Character.forDigit((b >> 4) & 15, 16)).append(Character.forDigit(b & 15, 16));
        return s.toString();
    }
}
