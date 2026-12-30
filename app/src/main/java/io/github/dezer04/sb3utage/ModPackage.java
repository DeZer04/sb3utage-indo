package io.github.dezer04.sb3utage;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * A .sb3umod package (docs/sb3umod-spec.md): a zip with mod.json, payload/ (VCDIFFs against the original disc's
 * members, or whole new content), textures/ (a Dolphin-style texture pack) and preview.jpg. open() reads and
 * checks the manifest; ModLayer applies it. Plain Java (no org.json: it is a stub off Android), so the PC test
 * harness runs it as it is.
 */
final class ModPackage implements Closeable {
    static final String GAME = "S3HJ08";
    static final int FORMAT_VERSION = 5;  // 2 (spec draft 3): `from` copies and `characters`; 3: `former_ids`; 4: `patch` in a skin; 5: `copy`
    /** Of RESERVED, those that 1.0.9 knows already: a folder of one of these in SB3Utage/Mods was put there by hand (Mods.byHand). */
    static final List<String> RESERVED_109 = Arrays.asList("azai", "hanbei", "katsuie", "ashikaga");
    /**
     * The ids of the project's own extra characters, also of those still to come: a released app takes a mod of these ids from
     * the Mod Library only (Mods.checkOrigin), signed (ModSign). One that isn't in the list is ours by its signature all the
     * same (ModSign.marked), so a new character needs no new app. What players make has other ids: Mod Studio adds letters by
     * chance to a name ("musashi-x4k2"). The same list as in the PC launcher's ModPackage.cs.
     */
    static final List<String> RESERVED = Arrays.asList("azai", "hanbei", "katsuie", "ashikaga",
            // Basara 4 Sumeragi
            "sakon", "matabei", "shikanosuke", "naotora", "maria", "mitsuhide", "rikyu", "hideyoshi",
            // Basara 2 Heroes
            "nohime", "ranmaru", "itsuki", "zabi", "yoshimoto", "musashi", "kennyo",
            // Sanada Yukimura-den
            "masayuki", "nobuyuki", "benmaru", "bontenmaru", "yd-yukimura", "yd-masamune", "ydyuki", "ydmasa");
    static final String ID = "[a-z0-9_-]{1,40}";
    /** The languages a file entry may bring its own ops for (`lang`); which one plays: ModLayer.language. */
    static final List<String> LANGS = Arrays.asList("id", "en", "ja");
    /** The player's language for the messages here (Mods sets it to Tr::t; English on the PC). */
    static volatile UnaryOperator<String> tr = s -> s;
    /** This app's version (Mods sets it), for a package that isn't understood because it is for a later one; empty: not known. */
    static volatile String app = "";

    static String t(String english) { return tr.apply(english); }

    /** One op on an ARC member, or on a whole file (kind "file": member and type unused). */
    static final class Op {
        String member;        // as stored, backslashes
        int type;
        int flags;
        String op;            // patch | replace | add | remove
        long srcSize = -1, dstSize = -1;
        String srcSha1, dstSha1;
        String payload;
        String copyPath;      // add, instead of a payload: the ARC of the player's own disc that has the member already, else null
        String copyKey;       //   and the member in it (ArcFile.key)
        String after;         // add: "name:type" to insert after, or null

        String key() { return ArcFile.key(member, type); }
    }

    static final class Target {
        String path;          // "nativeWii/rom/..." below files/
        String from;          // draft 3: a new file made from this disc file (an extra character's copy), else null
        boolean arc;          // kind "arc"; else "file"
        long origSize = -1;   // the original JP file's size (-1: a new file); with `from`, the source's
        String skinOf;        // a skin: the mod whose extra character's file this changes (null: none)
        String lower;         // `path` in small letters: what says that two mods change the same file
        final List<Op> ops = new ArrayList<>();
        Map<String, List<Op>> lang;  // language (LANGS) -> the ops that stand for `ops` in it; null: `ops` in every one

        /** The disc file its ops were made against: `from`, else its own path. */
        String source() { return from != null ? from : path; }

        /** This target as it plays in `language`. */
        Target in(String language) {
            final List<Op> own = lang == null ? null : lang.get(language);
            if (own == null) return this;
            final Target n = new Target();
            n.path = path;
            n.from = from;
            n.arc = arc;
            n.origSize = origSize;
            n.skinOf = skinOf;
            n.lower = lower;
            n.ops.addAll(own);
            return n;
        }
    }

    /** Draft 3: an extra playable character on a base character's moveset (runtime: utage_roster.cpp). */
    static final class ExtraCharacter {
        String id, nameEn = "", nameId = "", nameJa = "", unlock = "always";
        /** Its select page group (roster.toml group; modpkg.ROSTER_GROUPS): b4s, b2h, yd, npc or mod (default). */
        String group = "mod";
        int base, costume = 1;
        /** Its battle files carry resource names of their own (roster.toml name_tag; modpkg.name_tag). */
        boolean ownNames;
        /** Weapon sub-model slots of the base it has no weapon in (roster.toml hide_weapon_slots). */
        final List<Integer> hideWeaponSlots = new ArrayList<>();
        /** Its weapons' level-1 attack by weapon type 0..6, -1 = the game's (roster.toml weapon_attack). */
        final List<Integer> weaponAttack = new ArrayList<>();
        /** Its own element on the select screen (roster.toml element; modpkg.ROSTER_ELEMENTS), null = the base's. */
        String element;
        /** Its own level-1 HP, attack and defense (roster.toml stats), null = the base's. */
        double[] stats;
        /** What the package asks for and only a later app has, null = nothing: its page (here "mod") and its element (here the base's). */
        String laterGroup, laterElement;
        /** Its move file has words this app's game doesn't know (look): it plays, but not as it is meant. */
        boolean laterWords;
    }

    static final class Manifest {
        String id, name, version, author = "", description = "", license = "", appMin = "";
        /** The bases its textures/ names fit ("jp", "<patch id>@<version>"); empty when not said. */
        final List<String> texturesBase = new ArrayList<>();
        boolean basesAny = true;
        final List<String> tested = new ArrayList<>();
        final List<String> requires = new ArrayList<>();
        final List<String> conflicts = new ArrayList<>();
        /** The ids its characters had before, the oldest first (docs/sb3umod-spec.md "A new id"). */
        final List<String> formerIds = new ArrayList<>();
        /** A skin: the version of each character it was made with (spec "What a skin carries"), only for what is said to the player. */
        final Map<String, String> madeFor = new HashMap<>();
        final List<Target> files = new ArrayList<>();
        final List<ExtraCharacter> characters = new ArrayList<>();
        /** Read in full, not only its names (Mods.namedAll). */
        boolean whole;
        /** A character's move file is of a format this app's game doesn't take (look): the mod stays off (ModLayer.weigh). */
        boolean laterMoves;

        /** The id the resource names of its characters are made from: the oldest one, so they never change (modpkg.names_id). */
        String namesId() { return formerIds.isEmpty() ? id : formerIds.get(0); }

        /** Whether it calls itself one of RESERVED, now or before: whoever takes such an id also gets that character's progress and skins. */
        boolean reserved() { return RESERVED.contains(id) || !Collections.disjoint(formerIds, RESERVED); }

        /** The same of the ids 1.0.9 knows already. */
        boolean reserved109() { return RESERVED_109.contains(id) || !Collections.disjoint(formerIds, RESERVED_109); }

        /** Whether the two are one mod with an old and a new id: they are never on together. */
        boolean sameAs(Manifest other) {
            final Set<String> ids = new HashSet<>(formerIds);
            ids.add(id);
            return ids.contains(other.id) || !Collections.disjoint(ids, other.formerIds);
        }

        /** Whether a character of it plays without a page or an element that only a later app has. */
        boolean asksForLater() {
            for (ExtraCharacter c : characters) if (c.laterGroup != null || c.laterElement != null) return true;
            return false;
        }

        /** The mods whose characters its files change ("" : a file that is no skin's). */
        Set<String> skinOwners() {
            final Set<String> owners = new HashSet<>();
            for (Target t : files) owners.add(t.skinOf == null ? "" : t.skinOf);
            return owners;
        }

        /** This mod as it plays in `language`: a file with ops of its own for it takes those. */
        Manifest in(String language) {
            boolean any = false;
            for (Target t : files) any |= t.lang != null && t.lang.containsKey(language);
            if (!any) return this;
            final Manifest m = without(Collections.emptyMap());
            for (Target t : files) m.files.add(t.in(language));
            return m;
        }

        /** All of this but its files, the mods in `names` (old -> new) under their new ids. */
        private Manifest without(Map<String, String> names) {
            final Manifest m = new Manifest();
            m.id = id;
            m.name = name;
            m.version = version;
            m.author = author;
            m.description = description;
            m.license = license;
            m.appMin = appMin;
            m.texturesBase.addAll(texturesBase);
            m.basesAny = basesAny;
            m.tested.addAll(tested);
            for (String r : requires) m.requires.add(names.getOrDefault(r, r));
            m.conflicts.addAll(conflicts);
            m.formerIds.addAll(formerIds);
            for (Map.Entry<String, String> e : madeFor.entrySet()) m.madeFor.put(names.getOrDefault(e.getKey(), e.getKey()), e.getValue());
            m.characters.addAll(characters);
            m.laterMoves = laterMoves;
            return m;
        }

        /** This skin with the characters of other mods under the ids they have now: `names` old -> new. */
        Manifest repainting(Map<String, String> names) {
            final Manifest m = without(names);
            for (Target t : files) {
                final String now = t.skinOf == null ? null : names.get(t.skinOf);
                if (now == null) {
                    m.files.add(t);
                    continue;
                }
                final Target n = new Target();
                n.path = ROSTER_DIR + now + t.path.substring(ROSTER_DIR.length() + t.skinOf.length());
                n.arc = t.arc;
                n.skinOf = now;
                n.lower = n.path.toLowerCase(Locale.ROOT);
                n.ops.addAll(t.ops);
                m.files.add(n);
            }
            return m;
        }

        /**
         * How many times the size of the original one its biggest 3D model is, when that is far more than phones with
         * little memory take well (the mod library's rule, server/modlib/validate.py heavy()); else 0.
         */
        double heavy() {
            double most = 0;
            for (Target f : files) {
                for (Op o : f.arc ? f.ops : new ArrayList<Op>()) {
                    if (o.type == MODEL_TYPE && o.srcSize > 0 && o.dstSize >= 3 * o.srcSize && o.dstSize - o.srcSize >= 150_000) {
                        most = Math.max(most, (double) o.dstSize / o.srcSize);
                    }
                }
            }
            return most;
        }
    }

    private static final int MODEL_TYPE = 0x58A15856;
    private static final String ROSTER_DIR = "nativeWii/roster/";

    final File file;
    final Manifest manifest;
    /** mod.json as written. */
    final String json;
    private final ZipFile zip;

    private ModPackage(File file, ZipFile zip, Manifest manifest, String json) {
        this.file = file;
        this.zip = zip;
        this.manifest = manifest;
        this.json = json;
    }

    /** The package at `file`, its manifest checked; thrown (in the player's language) when it can't be used. */
    static ModPackage open(File file) throws IOException {
        final ZipFile zip;
        try {
            zip = new ZipFile(file);
        } catch (IOException e) {
            throw new IOException(t("Not a mod package (.sb3umod), or it is damaged."));
        }
        try {
            final ZipEntry entry = zip.getEntry("mod.json");
            if (entry == null || entry.getSize() > (4 << 20)) throw new IOException(t("Not a mod package (.sb3umod), or it is damaged."));
            final String json;
            try (InputStream in = zip.getInputStream(entry)) {
                json = new String(readAll(in, 4 << 20, entry.getSize()), StandardCharsets.UTF_8);
            }
            final Manifest manifest = parse(json);
            for (Target target : manifest.files) {
                final List<List<Op>> lists = new ArrayList<>(Collections.singletonList(target.ops));
                if (target.lang != null) lists.addAll(target.lang.values());
                for (List<Op> ops : lists) {
                    for (Op op : ops) {
                        if (op.payload != null && zip.getEntry(op.payload) == null) {
                            throw new IOException(t("The mod package is damaged: a file is missing in it.") + " (" + op.payload + ")");
                        }
                    }
                }
            }
            return new ModPackage(file, zip, manifest, json);
        } catch (IOException | RuntimeException e) {
            try {
                zip.close();
            } catch (IOException ignored) {
            }
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException(t("The mod package is damaged.") + " (" + e + ")");
        }
    }

    /**
     * The id and the version of the package at `file`, read from the start of its mod.json and checked no further: enough
     * to tell which of many packages is worth reading in full (ModIndex). Thrown when it is none.
     */
    static String[] idAndVersion(File file) throws IOException {
        try (ZipFile zip = new ZipFile(file)) {
            final ZipEntry entry = zip.getEntry("mod.json");
            if (entry == null || entry.getSize() > (4 << 20)) throw new IOException("no mod.json");
            Map<String, Object> top = null;
            try (InputStream in = zip.getInputStream(entry)) {
                final byte[] start = new byte[8 << 10];
                int have = 0;
                for (int n; have < start.length && (n = in.read(start, have, start.length - have)) > 0; ) have += n;
                top = new Json(new String(start, 0, have, StandardCharsets.UTF_8)).first("id", "version");
            } catch (IllegalArgumentException e) {
                // cut short before both were there: the whole of it, below
            }
            if (top == null) {
                try (InputStream in = zip.getInputStream(entry)) {
                    top = new Json(new String(readAll(in, 4 << 20, entry.getSize()), StandardCharsets.UTF_8)).first("id", "version");
                } catch (IllegalArgumentException e) {
                    throw new IOException("mod.json: " + e.getMessage());
                }
            }
            final String id = string(top.get("id"));
            if (id == null || !id.matches(ID)) throw new IOException("no id");
            return new String[] {id, orEmpty(top.get("version"))};
        } catch (RuntimeException e) {
            throw new IOException(e.toString());
        }
    }

    /**
     * discs.json: how this mod's changes are made on a game file that has our translation in it already (docs/sb3umod-spec.md
     * "Translated discs"). A way leads from the member such a disc has to the same result as from the original one.
     */
    static final class Discs {
        private static final int MAX_WAYS = 20_000, MAX_ORDERS = 2_000, MAX_NAMES = 200_000;
        /** The SHA-1 of what the disc has ("" for no such member) + '>' + goal(op) -> the payload ("" for a remove). */
        private final Map<String, String> ways = new HashMap<>();
        /** The members of an ARC of the original disc in their order, where a translated one lacks some (keys: ArcFile.key). */
        final Map<String, List<String>> order = new HashMap<>();

        /** What `op` makes, as a way names it: its result, or for a remove '-' and the original it takes away. */
        private static String goal(Op op) { return op.op.equals("remove") ? "-" + op.srcSha1 : op.dstSha1; }

        /** The payload of the way from `have` (a SHA-1, "" for no such member) to what `op` makes, or null. */
        String way(String have, Op op) { return ways.get(have + ">" + goal(op)); }
    }

    private Discs discs;

    /** Its ways for translated discs, read when they are first asked for; empty when it has none. Thrown when they are damaged. */
    Discs discs() throws IOException {
        if (discs != null) return discs;
        final Discs d = new Discs();
        final ZipEntry entry = zip.getEntry("discs.json");
        if (entry == null) return discs = d;
        final Map<?, ?> o;
        try (InputStream in = zip.getInputStream(entry)) {
            final Object top = new Json(new String(readAll(in, 4 << 20, entry.getSize()), StandardCharsets.UTF_8)).document();
            if (!(top instanceof Map)) throw damaged("discs.json");
            o = (Map<?, ?>) top;
        } catch (RuntimeException e) {
            throw damaged("discs.json: " + e.getMessage());
        }
        final long format = number(o.get("format"), -1);
        if (format < 1) throw damaged("discs.json: format");
        if (format > 1) return discs = d;  // of a later tool: as if there were none
        // Only for what this mod does: each way makes the result of one of its changes, each order is of a file it changes.
        final Set<String> goals = new HashSet<>(), sources = new HashSet<>();
        for (Target target : manifest.files) {
            if (target.skinOf != null) continue;
            sources.add(target.source());
            final List<List<Op>> lists = new ArrayList<>(Collections.singletonList(target.ops));
            if (target.lang != null) lists.addAll(target.lang.values());
            for (List<Op> ops : lists) for (Op op : ops) if (!op.op.equals("add")) goals.add(Discs.goal(op));
        }
        final List<?> ways = list(o.get("ways"));
        if (ways.size() > Discs.MAX_WAYS) throw damaged("discs.json: ways");
        for (Object w : ways) {
            if (!(w instanceof Map)) throw damaged("discs.json: ways");
            final Map<?, ?> way = (Map<?, ?>) w;
            final String have = way.containsKey("src_sha1") ? sha1Hex(way.get("src_sha1")) : "";
            final boolean remove = way.containsKey("orig_sha1");
            final String to = sha1Hex(way.get(remove ? "orig_sha1" : "dst_sha1"));
            final String payload = remove ? "" : string(way.get("payload"));
            if (have == null || to == null || !goals.contains(remove ? "-" + to : to) || remove && have.isEmpty()) throw damaged("discs.json: way");
            if (!remove && (payload == null || !(payload.startsWith("discs/") || payload.startsWith("payload/")) || payload.contains("..")
                    || !payload.endsWith(".bin") && (have.isEmpty() || !payload.endsWith(".vcdiff")) || zip.getEntry(payload) == null)) {
                throw damaged("discs.json: payload");
            }
            if (d.ways.put(have + ">" + (remove ? "-" + to : to), payload) != null) throw damaged("discs.json: a way twice");
        }
        final Object orders = o.get("order");
        if (orders != null && !(orders instanceof Map) || orders != null && ((Map<?, ?>) orders).size() > Discs.MAX_ORDERS) throw damaged("discs.json: order");
        int names = 0;
        if (orders != null) for (Map.Entry<?, ?> e : ((Map<?, ?>) orders).entrySet()) {
            final List<String> order = new ArrayList<>();
            for (Object n : list(e.getValue())) {
                if (!(n instanceof String) || ((String) n).indexOf(':') < 0 || ++names > Discs.MAX_NAMES) throw damaged("discs.json: order");
                order.add((String) n);
            }
            if (!(e.getKey() instanceof String) || !sources.contains(e.getKey())) throw damaged("discs.json: order");
            d.order.put((String) e.getKey(), order);
        }
        return discs = d;
    }

    /** A payload's bytes (at most `limit`). */
    byte[] payload(String name, long limit) throws IOException {
        final ZipEntry entry = zip.getEntry(name);
        if (entry == null) throw new IOException(t("The mod package is damaged: a file is missing in it.") + " (" + name + ")");
        try (InputStream in = zip.getInputStream(entry)) {
            return readAll(in, limit, entry.getSize());
        }
    }

    /** The image to show in mod lists, or null. */
    byte[] preview() {
        final ZipEntry entry = zip.getEntry("preview.jpg");
        if (entry == null || entry.getSize() > (1 << 20)) return null;
        try (InputStream in = zip.getInputStream(entry)) {
            return readAll(in, 1 << 20, entry.getSize());
        } catch (IOException e) {
            return null;
        }
    }

    /** Whether it has a texture pack (textures/...png or .dds). */
    boolean hasTextures() {
        final Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            final ZipEntry e = entries.nextElement();
            if (!e.isDirectory() && e.getName().startsWith("textures/")) return true;
        }
        return false;
    }

    /** Unpacks textures/ into `dir` (made; what it held is replaced). Returns the number of files. */
    int extractTextures(File dir) throws IOException {
        int files = 0;
        final Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            final ZipEntry e = entries.nextElement();
            final String name = e.getName();
            if (e.isDirectory() || !name.startsWith("textures/")) continue;
            final String rel = name.substring("textures/".length());
            if (rel.isEmpty() || rel.contains("..") || rel.startsWith("/") || rel.contains("\\") || rel.contains(":")) {
                throw new IOException(t("The mod package is damaged.") + " (" + name + ")");
            }
            final File out = new File(dir, rel);
            final File parent = out.getParentFile();
            if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("cannot create " + parent);
            try (InputStream in = zip.getInputStream(e); OutputStream o = new FileOutputStream(out)) {
                final byte[] buffer = new byte[1 << 16];
                for (int n; (n = in.read(buffer)) > 0; ) o.write(buffer, 0, n);
            }
            ++files;
        }
        return files;
    }

    @Override
    public void close() {
        try {
            zip.close();
        } catch (IOException ignored) {
        }
    }

    // --- mod.json -------------------------------------------------------------------------------------

    /**
     * Only who the mod of an installed mod.json is (id, name, version; no files, no characters), from its first bytes, for
     * what needs no more: which mods play, their key. Null when `start` doesn't say it all or parse() may refuse it.
     */
    static Manifest name(String start) {
        final Map<String, Object> top;
        try {
            top = new Json(start).first("format", "format_version", "game", "id", "name", "version");
        } catch (IllegalArgumentException e) {
            return null;
        }
        final long format = number(top.get("format_version"), -1);
        if (!"sb3umod".equals(top.get("format")) || format < 1 || format > FORMAT_VERSION || !GAME.equals(top.get("game"))) return null;
        final Manifest m = new Manifest();
        m.id = string(top.get("id"));
        m.name = string(top.get("name"));
        m.version = string(top.get("version"));
        return m.id == null || !m.id.matches(ID) || m.name == null || m.name.trim().isEmpty() || m.version == null ? null : m;
    }

    /** The manifest in `json`; thrown (in the player's language) when it can't be used. One that is for a later app is said to be. */
    static Manifest parse(String json) throws IOException {
        try {
            return read(json);
        } catch (IOException e) {
            String min = "";
            try {
                final Object root = new Json(json).document();
                if (root instanceof Map && "sb3umod".equals(((Map<?, ?>) root).get("format"))) min = orEmpty(((Map<?, ?>) root).get("app_min"));
            } catch (IllegalArgumentException ignored) {
                // no JSON: damaged
            }
            if (!min.isEmpty() && !app.isEmpty() && compareVersions(app, min) < 0) {
                throw new IOException(String.format(t("Needs SB3Utage %s or newer."), min));
            }
            throw e;
        }
    }

    private static Manifest read(String json) throws IOException {
        final Object root;
        try {
            root = new Json(json).document();
        } catch (IllegalArgumentException e) {
            throw new IOException(t("The mod package is damaged.") + " (mod.json: " + e.getMessage() + ")");
        }
        if (!(root instanceof Map)) throw new IOException(t("The mod package is damaged.") + " (mod.json)");
        final Map<?, ?> o = (Map<?, ?>) root;
        if (!"sb3umod".equals(o.get("format"))) throw new IOException(t("Not a mod package (.sb3umod), or it is damaged."));
        final long format = number(o.get("format_version"), -1);
        if (format < 1) throw new IOException(t("The mod package is damaged.") + " (format_version)");
        if (format > FORMAT_VERSION) throw new IOException(t("This mod needs a newer SB3Utage."));
        if (!GAME.equals(o.get("game"))) throw new IOException(t("This mod is for another game, not Sengoku Basara 3 Utage (S3HJ08)."));
        final Manifest m = new Manifest();
        m.id = string(o.get("id"));
        if (m.id == null || !m.id.matches(ID)) throw new IOException(t("The mod package is damaged.") + " (id)");
        m.name = string(o.get("name"));
        if (m.name == null || m.name.trim().isEmpty()) m.name = m.id;
        m.version = string(o.get("version"));
        if (m.version == null) m.version = "";
        m.author = orEmpty(o.get("author"));
        m.description = orEmpty(o.get("description"));
        m.license = orEmpty(o.get("license"));
        m.appMin = orEmpty(o.get("app_min"));
        // "textures_base": one tag, or a list (Mod Studio writes every base its HD names fit).
        final Object texturesBase = o.get("textures_base");
        if (texturesBase instanceof String && !((String) texturesBase).trim().isEmpty()) {
            m.texturesBase.add(((String) texturesBase).trim());
        }
        for (Object t : list(texturesBase)) if (t instanceof String && !((String) t).trim().isEmpty()) m.texturesBase.add(((String) t).trim());
        final Object bases = o.get("bases");
        if (bases instanceof Map) {
            final Object any = ((Map<?, ?>) bases).get("any");
            m.basesAny = !(any instanceof Boolean) || (Boolean) any;
            for (Object t : list(((Map<?, ?>) bases).get("tested"))) if (t instanceof String) m.tested.add((String) t);
        }
        for (Object r : list(o.get("requires"))) if (r instanceof String && ((String) r).matches(ID)) m.requires.add((String) r);
        for (Object c : list(o.get("conflicts"))) if (c instanceof String && ((String) c).matches(ID)) m.conflicts.add((String) c);
        final Set<String> paths = new HashSet<>();
        for (Object f : list(o.get("files"))) {
            if (!(f instanceof Map)) throw damaged("files");
            final Map<?, ?> fo = (Map<?, ?>) f;
            final Target target = new Target();
            target.path = string(fo.get("path"));
            if (target.path == null || !validPath(target.path)) throw damaged("path");
            target.from = string(fo.get("from"));
            if (target.from != null && (!validPath(target.from) || target.from.equals(target.path)
                    || !target.path.startsWith("nativeWii/roster/"))) {
                throw damaged("from: " + target.path);
            }
            target.lower = target.path.toLowerCase(Locale.ROOT);
            if (!paths.add(target.lower)) throw damaged("path twice: " + target.path);
            final String kind = string(fo.get("kind"));
            target.origSize = number(fo.get("orig_size"), -1);
            target.arc = "arc".equals(kind);
            if (!target.arc && !"file".equals(kind)) throw damaged("kind");
            ops(target, fo, target.ops, format);
            final Object lang = fo.get("lang");
            if (lang != null) {
                if (!(lang instanceof Map)) throw damaged("lang: " + target.path);
                target.lang = new HashMap<>();
                for (String l : LANGS) {   // (one this app doesn't know is passed over: its players have the normal list)
                    final Object own = ((Map<?, ?>) lang).get(l);
                    if (own == null) continue;
                    if (!(own instanceof Map)) throw damaged("lang: " + target.path);
                    final List<Op> ops = new ArrayList<>();
                    ops(target, (Map<?, ?>) own, ops, format);
                    target.lang.put(l, ops);
                }
            }
            m.files.add(target);
        }
        final Set<String> charIds = new HashSet<>();
        for (Object c : list(o.get("characters"))) {
            if (!(c instanceof Map)) throw damaged("characters");
            final Map<?, ?> co = (Map<?, ?>) c;
            final ExtraCharacter ch = new ExtraCharacter();
            ch.id = string(co.get("id"));
            if (ch.id == null || !ch.id.matches("[a-z0-9_]{1,24}") || !charIds.add(ch.id)) throw damaged("character id");
            ch.base = (int) number(co.get("base"), -1);
            ch.costume = (int) number(co.get("costume"), 1);
            if (ch.base < 0 || ch.base >= 30 || (ch.costume != 0 && ch.costume != 1)) throw damaged("character " + ch.id);
            final Object names = co.get("names");
            if (names instanceof Map) {
                ch.nameEn = orEmpty(((Map<?, ?>) names).get("en"));
                ch.nameId = orEmpty(((Map<?, ?>) names).get("id"));
                ch.nameJa = orEmpty(((Map<?, ?>) names).get("ja"));
            }
            if (ch.nameEn.trim().isEmpty()) throw damaged("character name " + ch.id);
            final String unlock = string(co.get("unlock"));
            if (unlock != null) ch.unlock = unlock;
            if (!ch.unlock.equals("with_base")) ch.unlock = "always";  // (a later app's rule: open from the start, as the game takes it)
            final String group = string(co.get("group"));
            if (group != null && ModLayer.ROSTER_GROUP_IDS.contains(group)) ch.group = group;
            else if (group != null) ch.laterGroup = group;
            final Object own = co.get("own_names");
            if (own != null && !(own instanceof Boolean)) throw damaged("character own_names " + ch.id);
            ch.ownNames = Boolean.TRUE.equals(own);
            for (Object k : list(co.get("hide_weapon_slots"))) {
                final long slot = number(k, -1);
                if (slot < 0 || slot >= 12) throw damaged("character hide_weapon_slots " + ch.id);
                ch.hideWeaponSlots.add((int) slot);
            }
            for (Object v : list(co.get("weapon_attack"))) {
                final long attack = number(v, -2);
                if (attack < -1 || attack > 9999 || ch.weaponAttack.size() >= 7) throw damaged("character weapon_attack " + ch.id);
                ch.weaponAttack.add((int) attack);
            }
            if (co.containsKey("element")) {
                ch.element = string(co.get("element"));
                if (ch.element == null) throw damaged("character element " + ch.id);
                if (!ModLayer.ROSTER_ELEMENTS.contains(ch.element)) {
                    ch.laterElement = ch.element;
                    ch.element = null;
                }
            }
            if (co.containsKey("stats")) {
                final Object st = co.get("stats");
                if (!(st instanceof Map) || ((Map<?, ?>) st).size() != 3) throw damaged("character stats " + ch.id);
                final Map<?, ?> sm = (Map<?, ?>) st;
                final double hp = real(sm.get("hp")), atk = real(sm.get("attack")), def = real(sm.get("defense"));
                if (!(hp >= 1000 && hp <= 99999 && atk >= 0 && atk <= 2000 && def >= 0 && def <= 2000)) {
                    throw damaged("character stats " + ch.id);
                }
                ch.stats = new double[] {hp, atk, def};
            }
            m.characters.add(ch);
        }
        // Files below nativeWii/roster/ belong to a character of this mod, or (a skin) of a mod it requires: then members
        // put into the character's ARC, whole or as a difference from the character's own; nothing is measured against the disc.
        final List<String> folders = new ArrayList<>();
        for (ExtraCharacter ch : m.characters) folders.add(characterDir(m.id, ch.id) + "/");
        for (Target t : m.files) {
            if (!t.path.startsWith("nativeWii/roster/")) continue;
            boolean owned = false;
            for (String folder : folders) owned = owned || t.path.startsWith(folder);
            if (owned) continue;
            final String[] parts = t.path.split("/");
            if (parts.length < 5 || parts[2].equals(m.id) || !m.requires.contains(parts[2])) {
                throw damaged("no character owns " + t.path);
            }
            if (!t.arc || !t.path.endsWith(".arc") || t.from != null || t.origSize >= 0 || t.lang != null) throw damaged("skin: " + t.path);
            for (Op op : t.ops) {
                if (!op.op.equals("add") && !op.op.equals("patch")) throw damaged("skin: " + t.path);
                if (op.op.equals("patch") && format < 4) throw damaged("format_version");
            }
            t.skinOf = parts[2];
            if (format < 2) throw damaged("format_version");
        }
        if ((format < 2) && (!m.characters.isEmpty())) throw damaged("format_version");
        if (o.get("made_for") != null) {
            if (!(o.get("made_for") instanceof Map)) throw damaged("made_for");
            for (Map.Entry<?, ?> e : ((Map<?, ?>) o.get("made_for")).entrySet()) {
                final String made = string(e.getValue());
                if (!(e.getKey() instanceof String) || !m.requires.contains(e.getKey()) || made == null || made.isEmpty() || made.length() > 40) {
                    throw damaged("made_for");
                }
                m.madeFor.put((String) e.getKey(), made);
            }
        }
        if (o.get("former_ids") != null) {
            for (Object f : list(o.get("former_ids"))) {
                if (!(f instanceof String) || !((String) f).matches(ID) || f.equals(m.id) || m.formerIds.contains(f)
                        || m.requires.contains(f) || m.conflicts.contains(f)) throw damaged("former_ids");
                m.formerIds.add((String) f);
            }
            if (m.formerIds.isEmpty() || m.formerIds.size() > 4 || m.characters.isEmpty() || format < 3) throw damaged("former_ids");
        }
        m.whole = true;
        return m;
    }

    /** An extra character's folder on the disc: its files mirror its base's paths below it. */
    static String characterDir(String modId, String charId) {
        return "nativeWii/roster/" + modId + "/" + charId;
    }

    /**
     * Looks into the move files of the characters in the package at `file` for what this app's game doesn't know: laterMoves,
     * laterWords. Returns the words, for the log ("kojiro: phase/drag"). `words` null: the app has no list, only the format counts.
     */
    static List<String> look(Manifest m, File file, MoveWords words) throws IOException {
        final List<String> found = new ArrayList<>();
        if (m.characters.isEmpty()) return found;
        try (ZipFile zip = new ZipFile(file)) {
            for (ExtraCharacter c : m.characters) {
                final String path = characterDir(m.id, c.id) + "/moveset.toml";
                for (Target t : m.files) {
                    if (!t.path.equals(path) || t.arc || t.ops.isEmpty() || t.ops.get(0).payload == null) continue;
                    final ZipEntry entry = zip.getEntry(t.ops.get(0).payload);
                    if (entry == null) continue;
                    final String toml;
                    try (InputStream in = zip.getInputStream(entry)) {
                        toml = new String(readAll(in, 8 << 20), StandardCharsets.UTF_8);
                    }
                    if (MoveWords.format(toml) > MoveWords.FORMAT) m.laterMoves = true;
                    final List<String> unknown = words != null ? words.unknown(toml) : Collections.emptyList();
                    if (unknown.isEmpty()) continue;
                    c.laterWords = true;
                    found.add(c.id + ": " + String.join(", ", unknown));
                }
            }
        }
        return found;
    }

    /** What the player is told about a character that asks for something only a later app has; it plays without it. */
    static List<String> later(Manifest m) {
        final List<String> lines = new ArrayList<>();
        boolean group = false, element = false, words = false;  // (each said once, also of a mod with several characters)
        for (ExtraCharacter c : m.characters) {
            group |= c.laterGroup != null;
            element |= c.laterElement != null;
            words |= c.laterWords;
        }
        if (group) lines.add(t("Its page on the select screen needs a newer SB3Utage. For now it is on the page Mods."));
        if (element) lines.add(t("Its element needs a newer SB3Utage."));
        if (words) lines.add(t("Some of its moves need a newer SB3Utage."));
        return lines;
    }

    /** The ops written in `o` for `target`: its "members" (kind "arc"), or `o` itself as the one op of a whole file. */
    private static void ops(Target target, Map<?, ?> o, List<Op> ops, long format) throws IOException {
        if (!target.arc) {
            final Op op = op(o, false, format);
            if (op.op.equals("remove")) throw damaged("op");
            if (!op.op.equals("add") && target.origSize < 0) throw damaged("orig_size");
            op.srcSize = op.op.equals("add") ? -1 : target.origSize;
            ops.add(op);
            return;
        }
        final Set<String> keys = new HashSet<>();
        for (Object mo : list(o.get("members"))) {
            if (!(mo instanceof Map)) throw damaged("members");
            final Op op = op((Map<?, ?>) mo, true, format);
            if (!keys.add(op.key())) throw damaged("member twice: " + op.member);
            ops.add(op);
        }
        if (ops.isEmpty()) throw damaged("no members: " + target.path);
    }

    private static Op op(Map<?, ?> o, boolean member, long format) throws IOException {
        final Op op = new Op();
        op.op = string(o.get("op"));
        if (op.op == null || !(op.op.equals("patch") || op.op.equals("replace") || op.op.equals("add") || op.op.equals("remove"))) {
            throw damaged("op");
        }
        if (member) {
            op.member = string(o.get("member"));
            if (op.member == null || op.member.isEmpty() || op.member.length() >= ArcFile.NAME_SIZE || !latin1(op.member)) {
                throw damaged("member");
            }
            final String type = string(o.get("type"));
            if (type == null || !hex(type, 0, 8)) throw damaged("type");
            op.type = (int) Long.parseLong(type, 16);
            op.flags = (int) number(o.get("flags"), 0);
            if (op.flags < 0 || op.flags > 7) throw damaged("flags");
            op.srcSize = number(o.get("src_size"), -1);
            final String after = string(o.get("after"));
            if (after != null && !after.isEmpty()) {
                final int colon = after.lastIndexOf(':');
                if (colon <= 0 || !hex(after, colon + 1, 8)) throw damaged("after");
                op.after = after.substring(0, colon + 1) + after.substring(colon + 1).toLowerCase(Locale.ROOT);
            }
        }
        op.srcSha1 = sha1Hex(o.get("src_sha1"));
        op.dstSha1 = sha1Hex(o.get("dst_sha1"));
        op.dstSize = number(o.get("dst_size"), -1);
        op.payload = string(o.get("payload"));
        final boolean needsSource = !op.op.equals("add");
        final boolean needsResult = !op.op.equals("remove");
        if (needsSource && (op.srcSha1 == null || (member && op.srcSize < 0))) throw damaged("src_sha1");
        if (needsResult && (op.dstSha1 == null || op.dstSize < 0 || op.dstSize > (256L << 20))) throw damaged("dst_sha1");
        if (o.get("copy") != null) {
            // A piece the game has already: named, not carried. Only into an ARC; a whole file is made by `from`.
            if (format < 5) throw damaged("format_version");
            if (!member || !op.op.equals("add") || op.payload != null || !(o.get("copy") instanceof Map)) throw damaged("copy");
            final Map<?, ?> copy = (Map<?, ?>) o.get("copy");
            final String name = string(copy.get("member")), type = string(copy.get("type"));
            op.copyPath = string(copy.get("path"));
            if (op.copyPath == null || !validPath(op.copyPath) || op.copyPath.startsWith(ROSTER_DIR) || name == null || name.isEmpty()
                    || name.length() >= ArcFile.NAME_SIZE || !latin1(name) || type == null || !hex(type, 0, 8)) {
                throw damaged("copy");
            }
            op.copyKey = ArcFile.key(name, (int) Long.parseLong(type, 16));
            return op;
        }
        if (needsResult && (op.payload == null || op.payload.isEmpty() || op.payload.contains(".."))) throw damaged("payload");
        return op;
    }

    /** A disc path below files/ the layer can hold: under nativeWii/, plain names. */
    private static boolean validPath(String path) {
        if (!path.startsWith("nativeWii/") || path.length() <= "nativeWii/".length()) return false;
        if (path.contains("\\") || path.contains("//") || path.endsWith("/") || path.contains(":")) return false;
        for (int from = 0; from < path.length(); ) {
            int to = path.indexOf('/', from);
            if (to < 0) to = path.length();
            if (to == from || path.charAt(from) == '.' && (to - from == 1 || to - from == 2 && path.charAt(from + 1) == '.')) return false;
            from = to + 1;
        }
        return true;
    }

    /**
     * Whether `s` from `from` on is `digits` hex digits and nothing more. By hand, as latin1: a pattern compiled for each
     * of a big mod's thousands of checksums and types took most of the time its mod.json needs.
     */
    private static boolean hex(String s, int from, int digits) {
        if (s.length() - from != digits) return false;
        for (int i = from; i < s.length(); ++i) {
            final char c = s.charAt(i);
            if (!(c >= '0' && c <= '9' || c >= 'a' && c <= 'f' || c >= 'A' && c <= 'F')) return false;
        }
        return true;
    }

    /** Whether every character of `s` is one of ISO 8859-1 (one byte in the game's files). */
    private static boolean latin1(String s) {
        for (int i = 0; i < s.length(); ++i) if (s.charAt(i) > 0xFF) return false;
        return true;
    }

    private static IOException damaged(String what) {
        return new IOException(t("The mod package is damaged.") + " (mod.json: " + what + ")");
    }

    private static String string(Object o) { return o instanceof String ? (String) o : null; }

    private static String orEmpty(Object o) { return o instanceof String ? (String) o : ""; }

    private static long number(Object o, long fallback) {
        if (o instanceof Long) return (Long) o;
        if (o instanceof Double && (Double) o == Math.rint((Double) o)) return (long) (double) (Double) o;
        return fallback;
    }

    private static List<?> list(Object o) { return o instanceof List ? (List<?>) o : Collections.emptyList(); }

    /** A JSON number as a double, NaN when it is none. */
    private static double real(Object o) {
        if (o instanceof Long) return (Long) o;
        if (o instanceof Double) return (Double) o;
        return Double.NaN;
    }

    private static String sha1Hex(Object o) {
        final String s = string(o);
        return s != null && hex(s, 0, 40) ? s.toLowerCase(Locale.ROOT) : null;
    }

    static byte[] readAll(InputStream in, long limit) throws IOException { return readAll(in, limit, -1); }

    /** `in` to its end, at most `limit` bytes; `size` is how many to expect (-1: not known), so the buffer needn't grow. */
    private static byte[] readAll(InputStream in, long limit, long size) throws IOException {
        if (size > 0 && size <= limit && size <= (16 << 20)) {
            final byte[] all = new byte[(int) size];
            int have = 0;
            for (int n; have < all.length && (n = in.read(all, have, all.length - have)) > 0; ) have += n;
            if (have == all.length && in.read() < 0) return all;
            throw new IOException(t("The mod package is damaged.") + " (size)");
        }
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] buffer = new byte[1 << 16];
        long total = 0;
        for (int n; (n = in.read(buffer)) > 0; ) {
            total += n;
            if (total > limit) throw new IOException(t("The mod package is damaged.") + " (too large)");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    /** "1.10" > "1.9": numbers compared part by part (text after a part's digits is ignored). */
    static int compareVersions(String a, String b) {
        final String[] x = a.split("\\."), y = b.split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); ++i) {
            final long p = i < x.length ? leadingNumber(x[i]) : 0, q = i < y.length ? leadingNumber(y[i]) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    private static long leadingNumber(String part) {
        long v = 0;
        int i = 0;
        while (i < part.length() && Character.isDigit(part.charAt(i)) && i < 15) v = v * 10 + (part.charAt(i++) - '0');
        return v;
    }

    /** A small JSON reader: objects as LinkedHashMap, arrays as List, numbers as Long or Double. */
    static final class Json {
        private final String s;
        private int p;

        Json(String s) { this.s = s; }

        Object document() {
            ws();
            final Object v = value(0);
            ws();
            if (p != s.length()) throw new IllegalArgumentException("text after the end at " + p);
            return v;
        }

        /**
         * The members `names` of the object this text starts with, read no further than to the last of them (one that isn't
         * there is missing in the map); what lies between is stepped over, not made.
         */
        Map<String, Object> first(String... names) {
            final List<String> wanted = java.util.Arrays.asList(names);
            final Map<String, Object> out = new LinkedHashMap<>();
            ws();
            expect('{');
            ws();
            if (peek('}')) return out;
            while (out.size() < names.length) {
                ws();
                if (p >= s.length() || s.charAt(p) != '"') throw new IllegalArgumentException("key expected at " + p);
                final String key = str();
                ws();
                expect(':');
                ws();
                if (wanted.contains(key)) out.put(key, value(1));
                else skip();
                ws();
                if (peek('}')) break;
                expect(',');
            }
            return out;
        }

        /** Steps over one value. */
        private void skip() {
            int depth = 0;
            do {
                if (p >= s.length()) throw new IllegalArgumentException("cut short");
                final char c = s.charAt(p);
                if (c == '"') {
                    ++p;
                    while (p < s.length() && s.charAt(p) != '"') p += s.charAt(p) == '\\' ? 2 : 1;
                    if (p >= s.length()) throw new IllegalArgumentException("string cut short");
                    ++p;
                } else if (c == '{' || c == '[') {
                    ++depth;
                    ++p;
                } else if (c == '}' || c == ']') {
                    --depth;
                    ++p;
                } else if (depth > 0) {
                    ++p;
                } else {
                    while (p < s.length() && ",}] \n\r\t".indexOf(s.charAt(p)) < 0) ++p;
                }
            } while (depth > 0);
        }

        private Object value(int depth) {
            if (depth > 64) throw new IllegalArgumentException("nested too deep");
            if (p >= s.length()) throw new IllegalArgumentException("cut short");
            final char c = s.charAt(p);
            if (c == '{') {
                ++p;
                final Map<String, Object> map = new LinkedHashMap<>();
                ws();
                if (peek('}')) return map;
                while (true) {
                    ws();
                    if (p >= s.length() || s.charAt(p) != '"') throw new IllegalArgumentException("key expected at " + p);
                    final String key = str();
                    ws();
                    expect(':');
                    ws();
                    map.put(key, value(depth + 1));
                    ws();
                    if (peek('}')) return map;
                    expect(',');
                }
            }
            if (c == '[') {
                ++p;
                final List<Object> list = new ArrayList<>();
                ws();
                if (peek(']')) return list;
                while (true) {
                    ws();
                    list.add(value(depth + 1));
                    ws();
                    if (peek(']')) return list;
                    expect(',');
                }
            }
            if (c == '"') return str();
            if (s.startsWith("true", p)) { p += 4; return Boolean.TRUE; }
            if (s.startsWith("false", p)) { p += 5; return Boolean.FALSE; }
            if (s.startsWith("null", p)) { p += 4; return null; }
            final int start = p;
            if (c == '-') ++p;
            while (p < s.length() && "0123456789+-.eE".indexOf(s.charAt(p)) >= 0) ++p;
            final String n = s.substring(start, p);
            if (n.isEmpty() || n.equals("-")) throw new IllegalArgumentException("value expected at " + start);
            try {
                // By hand: a pattern made for every number took most of a big mod.json's time.
                final int digits = n.charAt(0) == '-' ? 1 : 0;
                boolean whole = n.length() > digits && n.length() - digits <= 18;
                for (int i = digits; whole && i < n.length(); ++i) whole = n.charAt(i) >= '0' && n.charAt(i) <= '9';
                return whole ? (Object) Long.parseLong(n) : (Object) Double.parseDouble(n);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("bad number at " + start);
            }
        }

        private String str() {
            ++p;  // the quote
            int end = p;
            while (end < s.length() && s.charAt(end) != '"' && s.charAt(end) != '\\') ++end;
            if (end < s.length() && s.charAt(end) == '"') {  // nothing escaped, as nearly always
                final String plain = s.substring(p, end);
                p = end + 1;
                return plain;
            }
            final StringBuilder out = new StringBuilder();
            while (true) {
                if (p >= s.length()) throw new IllegalArgumentException("string cut short");
                final char c = s.charAt(p++);
                if (c == '"') return out.toString();
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                if (p >= s.length()) throw new IllegalArgumentException("string cut short");
                final char e = s.charAt(p++);
                switch (e) {
                    case '"': out.append('"'); break;
                    case '\\': out.append('\\'); break;
                    case '/': out.append('/'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (p + 4 > s.length()) throw new IllegalArgumentException("bad escape");
                        try {
                            out.append((char) Integer.parseInt(s.substring(p, p + 4), 16));
                        } catch (NumberFormatException ex) {
                            throw new IllegalArgumentException("bad escape");
                        }
                        p += 4;
                        break;
                    default: throw new IllegalArgumentException("bad escape");
                }
            }
        }

        private void ws() {
            while (p < s.length() && (s.charAt(p) == ' ' || s.charAt(p) == '\n' || s.charAt(p) == '\r'
                    || s.charAt(p) == '\t' || s.charAt(p) == '﻿')) ++p;
        }

        private boolean peek(char c) {
            if (p < s.length() && s.charAt(p) == c) {
                ++p;
                return true;
            }
            return false;
        }

        private void expect(char c) {
            if (!peek(c)) throw new IllegalArgumentException("'" + c + "' expected at " + p);
        }

        /** `value` as JSON text (strings escaped), for the files ModLayer writes. */
        static String quote(String value) {
            final StringBuilder out = new StringBuilder("\"");
            for (int i = 0; i < value.length(); ++i) {
                final char c = value.charAt(i);
                if (c == '"' || c == '\\') out.append('\\').append(c);
                else if (c < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                else out.append(c);
            }
            return out.append('"').toString();
        }
    }
}
