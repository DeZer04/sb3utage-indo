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
import java.util.HashSet;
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
    /**
     * Raised when the same mods give other files: every layer is made anew. 2: ArcDeflate, the same bytes on every phone;
     * 3: a package's ops for the language in use.
     */
    private static final String MERGE = "sb3umod-merge-3";
    /** A talk file that every translation of the game's texts brings, and a patch of the item descriptions doesn't. */
    private static final String TALK = "nativeWii/rom/jpn/id/msg_m001_pl000.arc";
    private static final Pattern ENGLISH = Pattern.compile("(^|[_-])en([_-]|$)");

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

        Mod in(String language) {
            final ModPackage.Manifest m = manifest.in(language);
            return m == manifest ? this : new Mod(id, version, sha256, packageFile, m);
        }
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
        boolean disc;  // because of what the game file has, not because of the mod or the other mods

        Refusal(String id, String reason) {
            super(reason);
            this.id = id;
        }

        static Refusal disc(String id, String reason) {
            final Refusal r = new Refusal(id, reason);
            r.disc = true;
            return r;
        }
    }

    /** Common words of the two translations. A game file with one of them has hundreds in TALK, the Japanese one at most a few. */
    private static final Set<String> INDONESIAN = new HashSet<>(Arrays.asList("yang", "aku", "kau", "ini", "itu", "jangan", "kalau",
            "tidak", "nggak", "dari"));
    private static final Set<String> ENGLISH_WORDS = new HashSet<>(Arrays.asList("the", "you", "to", "that", "is", "your", "this", "my",
            "and", "of"));
    private static final int TRANSLATED = 100;
    private static final int MSG = 0x10C460E6, ASC = 0x5E0EF076;

    /**
     * The language of the game file itself: "id" or "en" when it is a translated one (our ISO patch put into the disc), by the
     * words of its TALK: its first MSG is glyph numbers, its ASC says which of them are letters. Else "ja", also when that can't
     * be read (a damaged file).
     */
    static String discLanguage(Files disc) {
        try {
            final byte[] file = disc.read(TALK);
            if (!ArcFile.isArc(file)) return "ja";
            byte[] text = null, letters = null;
            for (ArcFile.Member m : ArcFile.parse(file).members) {
                if (text == null && m.type == MSG) text = m.content();
                if (letters == null && m.type == ASC) letters = m.content();
            }
            if (text == null || letters == null || text.length < 16) return "ja";
            final char[] glyphs = new char[0x1000];
            for (int c = 'A'; c <= 'z' && 8 + 2 * c + 1 < letters.length; ++c) {
                final int glyph = (letters[8 + 2 * c] & 0xFF) << 8 | letters[8 + 2 * c + 1] & 0xFF;
                if (Character.isLetter(c) && glyph < glyphs.length) glyphs[glyph] = Character.toLowerCase((char) c);
            }
            final long units = ArcFile.s32(text, 8) & 0xFFFFFFFFL;
            if (units * 2 > text.length - 16) return "ja";
            int indonesian = 0, english = 0;
            final StringBuilder word = new StringBuilder();
            for (int at = text.length - (int) units * 2; at + 1 < text.length; at += 2) {
                final int code = (text[at] & 0xFF) << 8 | text[at + 1] & 0xFF;
                final char letter = code < glyphs.length ? glyphs[code] : 0;
                if (letter != 0) {
                    word.append(letter);
                    continue;
                }
                if (INDONESIAN.contains(word.toString())) ++indonesian;
                else if (ENGLISH_WORDS.contains(word.toString())) ++english;
                word.setLength(0);
            }
            return Math.max(indonesian, english) < TRANSLATED ? "ja" : indonesian > english ? "id" : "en";
        } catch (IOException | RuntimeException e) {
            return "ja";
        }
    }

    /** What tells our released translated discs apart: a caption file that is another one in each, and the smithy's texts. */
    private static final String CAPTIONS = "nativeWii/rom/demo/evm/evm029_01.arc", SMITHY = "nativeWii/rom/jpn/tenka/smith.arc";
    private static final String[][] DISCS = {
            {"961cb9058c9b4a2bab5e2b59b35c28e1c6e91e48", "Indonesian 1.3.2"},
            {"b559afc1a9124f3deb90c8e0833e2a5cb53a5bef", "Indonesian 1.4.1"},
            {"b2f569329ab6c7c2ee6c20ca10a97d21f8a90974", "English 1.0"},
            {"0902e930d36dc155abfa2f59cf61e688b9708240", "English 1.0.1"},
            {"dc6514a5576af60d6f38b4e38532389e7c66c1f2", "Japanese"},
            {"8d7572e701299a48128e786149a039e91951c684", "Japanese with Indonesian item texts 1.0"}};

    /** Which game file this is, for the log: "Japanese", "Indonesian 1.4.1", or that it is none of ours. */
    static String discName(Files disc, String language) {
        for (String path : new String[] {CAPTIONS, SMITHY}) {
            try {
                final byte[] file = disc.read(path);
                final String is = file == null ? "" : hex(sha1(file));
                for (String[] d : DISCS) if (is.equals(d[0])) return d[1];
            } catch (IOException ignored) {
                // no name for it, then
            }
        }
        return (language.equals("id") ? "Indonesian" : language.equals("en") ? "English" : "Japanese") + ", but none this app knows";
    }

    /** "jp" for the original game, else "<patch id>@<version>". */
    static String baseTag(String patchId, String patchVersion) {
        return patchId == null || patchId.isEmpty() ? "jp" : patchId + "@" + (patchVersion == null ? "" : patchVersion);
    }

    /**
     * The language the game talks on this base, which says what a package with `lang` ops plays: the game file's own without a
     * patch or with one that leaves the talk alone, "en" for a patch with "en" as a part of its id (full-en), "id" for every
     * other. It follows from the patch, its version and the game file, so it needs no place in the key.
     */
    static String language(String baseTag, Files patch, String discLanguage) throws IOException {
        if (patch == null || patch.read(TALK) == null) return discLanguage;
        return ENGLISH.matcher(baseTag.split("@", 2)[0]).find() ? "en" : "id";
    }

    /** The layer key: sha1(MERGE + base + per mod in apply order id@version:sha256), hex. */
    static String key(String baseTag, List<Mod> applyOrder) {
        final StringBuilder s = new StringBuilder(MERGE).append(baseTag);
        for (Mod m : applyOrder) s.append(m.id).append('@').append(m.version).append(':').append(m.sha256);
        return hex(sha1(s.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * `applyOrder` in the one order that stands for every order that gives the same game: most mods have nothing to do with
     * each other, and moving one of those must not make the files anew. Where the order says something, a pair stays as the
     * player has it (tied); among the rest the smallest id comes first. Needs the mods' whole manifests.
     * docs/sb3umod-spec.md "The order that counts"
     */
    static List<Mod> canonical(List<Mod> applyOrder) {
        // A skin made for a former id moves with its character past others (follow), which may be tied to the skin: as it is.
        for (Mod skin : applyOrder) for (Mod m : applyOrder) {
            if (skin.manifest != null && m.manifest != null && !Collections.disjoint(skin.manifest.skinOwners(), m.manifest.formerIds)) return applyOrder;
        }
        final int count = applyOrder.size();
        final List<Set<Integer>> after = new ArrayList<>();  // for each mod: those below it that must stay below it
        final Map<String, Integer> last = new HashMap<>();   // a file, or what else ties mods -> the highest one so far
        for (int i = 0; i < count; ++i) {
            final Mod m = applyOrder.get(i);
            final Set<Integer> below = new HashSet<>();
            after.add(below);
            final Set<String> ties = new HashSet<>();
            if (m.manifest != null) {
                for (ModPackage.Target target : m.manifest.files) {
                    ties.add(target.lower);
                    if (target.skinOf != null) ties.add("skins");
                }
                if (!m.manifest.characters.isEmpty()) ties.add("characters");
            }
            for (String tie : ties) {
                final Integer other = last.put(tie, i);
                if (other != null) below.add(other);
            }
            for (int j = 0; j < i; ++j) if (tied(m.manifest, applyOrder.get(j).manifest)) below.add(j);
        }
        final List<Mod> out = new ArrayList<>();
        final Set<Integer> placed = new HashSet<>();
        while (placed.size() < count) {
            int next = -1;
            for (int i = 0; i < count; ++i) {
                if (placed.contains(i) || !placed.containsAll(after.get(i))) continue;
                if (next < 0 || applyOrder.get(i).id.compareTo(applyOrder.get(next).id) < 0) next = i;
            }
            placed.add(next);
            out.add(applyOrder.get(next));
        }
        return out;
    }

    /**
     * Whether one of the two names the other: needs it, can't be on with it, is it under another id, or is a skin of it.
     * One that can't be read (null) could be anything.
     */
    private static boolean tied(ModPackage.Manifest a, ModPackage.Manifest b) {
        return a == null || b == null || names(a, b) || names(b, a) || a.sameAs(b);
    }

    private static boolean names(ModPackage.Manifest a, ModPackage.Manifest b) {
        return a.requires.contains(b.id) || a.conflicts.contains(b.id) || a.skinOwners().contains(b.id);
    }

    /**
     * The mods whose texture packs play, lowest priority first: a pack is no part of the layer, so those the layer `kept`
     * (merged in the order `applied`) go as the player has them. Only the skins that follow() moved go with their character.
     */
    static List<String> textureOrder(List<String> player, List<String> applied, List<String> kept) {
        if (player.equals(applied)) return kept;
        final List<String> out = new ArrayList<>(player);  // another order than the player's: follow() had nothing to move
        out.retainAll(kept);
        return out;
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
        return weigh(applyOrder, appVersion, baseTag, already, new ArrayList<>());
    }

    /**
     * Skins made for a former id of a character that is on (that id's own package being off): they paint the character
     * under its present id, their paths and `requires` renamed. A mod that is nothing but such a skin comes right above
     * the character when it is below. A former id stands for nothing else in `requires` (modpkg._follow).
     */
    private static List<Mod> follow(List<Mod> kept) {
        final Map<String, Integer> at = new HashMap<>();
        for (int i = 0; i < kept.size(); ++i) at.put(kept.get(i).id, i);
        final Map<String, String> now = new HashMap<>();
        for (Mod m : kept) if (m.manifest != null) for (String old : m.manifest.formerIds) if (!at.containsKey(old)) now.put(old, m.id);
        if (now.isEmpty()) return kept;
        final List<Mod> out = new ArrayList<>();
        final Map<String, List<Mod>> above = new HashMap<>();
        for (int i = 0; i < kept.size(); ++i) {
            Mod m = kept.get(i);
            final Set<String> owners = m.manifest == null ? Collections.emptySet() : m.manifest.skinOwners();
            final Map<String, String> names = new HashMap<>();
            for (String o : owners) if (now.containsKey(o) && !m.manifest.requires.contains(now.get(o))) names.put(o, now.get(o));
            if (!names.isEmpty()) m = new Mod(m.id, m.version, m.sha256, m.packageFile, m.manifest.repainting(names));
            final String owner = owners.size() == 1 ? names.get(owners.iterator().next()) : null;
            if (owner != null && at.get(owner) > i) above.computeIfAbsent(owner, k -> new ArrayList<>()).add(m);
            else out.add(m);
            final List<Mod> skins = above.remove(m.id);
            if (skins != null) out.addAll(skins);
        }
        return out;
    }

    /** precheck's answer, and in `active` the mods that stay on in the order they are merged (follow). */
    private static Map<String, String> weigh(List<Mod> applyOrder, String appVersion, String baseTag,
                                             Map<String, String> already, List<Mod> active) {
        final Map<String, String> refused = new LinkedHashMap<>(already);
        final String baseId = baseTag.contains("@") ? baseTag.substring(0, baseTag.indexOf('@')) : baseTag;
        for (Mod m : applyOrder) {
            final ModPackage.Manifest mf = m.manifest;
            if (refused.containsKey(m.id)) continue;
            if (mf == null) {
                refused.put(m.id, t("The mod package is damaged."));
            } else if (!mf.appMin.isEmpty() && appVersion != null && ModPackage.compareVersions(appVersion, mf.appMin) < 0) {
                refused.put(m.id, String.format(t("Needs SB3Utage %s or newer."), mf.appMin));
            } else if (mf.laterMoves) {
                refused.put(m.id, t("This mod needs a newer SB3Utage."));
            } else if (!mf.basesAny && !mf.tested.contains(baseTag) && !mf.tested.contains(baseId)) {
                refused.put(m.id, String.format(t("Made only for: %s."), String.join(", ", mf.tested)));
            }
        }
        // Conflicts: from the top of the list down, a mod is kept unless it clashes with one kept already.
        List<Mod> kept = new ArrayList<>();
        for (int i = applyOrder.size() - 1; i >= 0; --i) {
            final Mod m = applyOrder.get(i);
            if (refused.containsKey(m.id)) continue;
            Mod clash = null;
            for (Mod k : kept) {
                if (m.manifest.conflicts.contains(k.id) || k.manifest.conflicts.contains(m.id) || m.manifest.sameAs(k.manifest)) clash = k;
            }
            if (clash != null) refused.put(m.id, String.format(t("Can't be on together with %s."), clash.name()));
            else kept.add(0, m);
        }
        kept = follow(kept);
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
        active.addAll(kept);
        return refused;
    }

    /**
     * Which mods win parts of each mod (the same member, or the whole file), from the manifests alone: id -> the
     * ids above it that override some of it. `applyOrder` lowest priority first.
     */
    static Map<String, Set<String>> overrides(List<Mod> applyOrder) {
        applyOrder = follow(applyOrder);
        final Map<String, Set<String>> out = new LinkedHashMap<>();
        // Only a file two mods change can be won by one of them: a new character's own files, nearly all of a big mod's,
        // are nobody else's. (Every file against every member of every mod took seconds with four characters on.)
        final Map<String, String> first = new HashMap<>();
        final Set<String> shared = new HashSet<>();
        for (Mod m : applyOrder) {
            if (m.manifest == null) continue;
            for (ModPackage.Target target : m.manifest.files) {
                final String other = first.putIfAbsent(target.lower, m.id);
                if (other != null && !other.equals(m.id)) shared.add(target.lower);
            }
        }
        if (shared.isEmpty()) return out;
        final Map<String, Map<String, String>> owners = new HashMap<>();  // path -> member key, or "*": the whole file -> id
        for (Mod m : applyOrder) {
            if (m.manifest == null) continue;
            for (ModPackage.Target target : m.manifest.files) {
                if (!shared.contains(target.lower)) continue;
                final Map<String, String> owner = owners.computeIfAbsent(target.lower, k -> new HashMap<>());
                if (!target.arc) {
                    // The whole file: every earlier part of it goes.
                    for (String id : owner.values()) {
                        if (!id.equals(m.id)) out.computeIfAbsent(id, k -> new LinkedHashSet<>()).add(m.id);
                    }
                    owner.clear();
                    owner.put("*", m.id);
                    continue;
                }
                final String whole = owner.get("*");
                if (whole != null && !whole.equals(m.id) && !whole.equals(target.skinOf)) out.computeIfAbsent(whole, k -> new LinkedHashSet<>()).add(m.id);
                for (ModPackage.Op op : target.ops) {
                    final String prev = owner.put(op.key(), m.id);
                    if (prev != null && !prev.equals(m.id) && !prev.equals(target.skinOf)) out.computeIfAbsent(prev, k -> new LinkedHashSet<>()).add(m.id);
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

    /** Noted with a layer (Result.extra) in which a character plays without something that only a later app knows. */
    static final String LATER = "later";

    /** The finished layer for `key` under `layers` (its marker written last), or null. */
    static File ready(File layers, String key) {
        if (layers == null || key == null) return null;
        final File dir = new File(layers, key);
        return new File(dir, MARKER).isFile() ? dir : null;
    }

    /** The layer's list for its notes (Result.extra "mods"): "id version checksum" each, lowest priority first. */
    static String names(List<Mod> applyOrder) {
        final StringBuilder s = new StringBuilder();
        for (Mod m : applyOrder) {
            s.append(s.length() == 0 ? "" : ", ").append(m.id).append(' ').append(m.version).append(' ')
                    .append(m.sha256, 0, Math.min(8, m.sha256.length()));
        }
        return s.toString();
    }

    /**
     * What a finished layer was made from (its notes, Result.extra) that isn't so any more, in words for the log; null: it can
     * be played. `now`: "game" the game file's address, "disc" its size and date, "signed" the rule of signed mods, each only
     * when it counts. A "disc" that can't be told now ("") or wasn't noted (a layer from before) is no reason. "app": another
     * version of the app counts when the one that made the layer left a mod out or didn't know what one asks for (LATER): this
     * one may (a mod for 1.1.0, installed with 1.0.9, stayed off after the update).
     */
    static String changed(Result made, Map<String, String> now) {
        for (Map.Entry<String, String> e : now.entrySet()) {
            final String was = made.extra.get(e.getKey()), is = e.getValue();
            if (is.equals(was)) continue;
            switch (e.getKey()) {
                case "disc":
                    if (is.isEmpty() || was == null || was.isEmpty()) continue;
                    return "the game file changed (size and date " + was + " -> " + is + ")";
                case "app":
                    if (made.refused.isEmpty() && !made.extra.containsKey(LATER)) continue;
                    return "the app changed (" + was + " -> " + is + "), and it left something out before";
                case "signed": return "the rule of signed mods changed (" + was + " -> " + is + ")";
                case "game": return "the game file was chosen anew";  // not its name: the log is sent around
                default: return e.getKey() + " changed";
            }
        }
        return null;
    }

    /** Why the layer of `key` has to be made, in words for the log ("the mods changed: +azai 0.97 1a2b3c4d"). */
    static String whyAnew(File layers, String key, String base, List<Mod> applyOrder, Map<String, String> now) {
        final File dir = ready(layers, key);
        if (dir != null) {
            final Result made = readInfo(dir);
            if (made == null) return "its " + MARKER + " can't be read (" + new File(dir, MARKER).length() + " B)";
            final String why = changed(made, now);
            return why != null ? why : "nothing changed (?)";
        }
        Result last = null;
        long date = Long.MIN_VALUE;
        final File[] others = layers.listFiles();
        if (others != null) {
            for (File other : others) {
                final File marker = new File(other, MARKER);
                final Result made = marker.isFile() && marker.lastModified() > date ? readInfoFile(marker) : null;
                if (made == null) continue;
                last = made;
                date = marker.lastModified();
            }
        }
        if (last == null) return "there was none";
        final StringBuilder why = new StringBuilder();
        if (!last.base.equals(base)) why.append("the patch changed: ").append(last.base).append(" -> ").append(base);
        final String was = last.extra.get("mods"), is = names(applyOrder);
        if (was == null || !was.equals(is)) {
            if (why.length() > 0) why.append("; ");
            why.append("the mods changed");
            if (was != null) {
                final List<String> old = Arrays.asList(was.split(", ")), list = Arrays.asList(is.split(", "));
                final StringBuilder diff = new StringBuilder();
                for (String m : list) if (!old.contains(m)) diff.append(" +").append(m);
                for (String m : old) if (!list.contains(m)) diff.append(" -").append(m);
                why.append(diff.length() > 0 ? ":" + diff : ": their order");
            }
        }
        return why.length() > 0 ? why.toString() : "this app merges in another way";
    }

    /**
     * Builds the layer for `applyOrder` (lowest priority first) over `patch` (null: the original game) into
     * `layers`/<key>, written to a temporary folder first and renamed when whole; the other layers there are
     * deleted, but for the one of the key `keep` (null: none). Thrown when it can't be made at all (the game file can't be read, no space); a mod that fails its
     * checks is only left out (Result.refused). Returns null when `cancel` was set.
     */
    static Result build(File layers, Files disc, Files patch, List<Mod> applyOrder, String baseTag, String appVersion,
                        Map<String, String> extra, String keep, Progress progress, AtomicBoolean cancel) throws IOException {
        final String key = key(baseTag, applyOrder);
        if (!layers.isDirectory() && !layers.mkdirs()) throw new IOException(t("Couldn't write ") + layers);
        final File temp = new File(layers, key + ".tmp-" + Long.toHexString(System.nanoTime()));
        final Map<String, String> failedMerge = new LinkedHashMap<>();
        final String discLanguage = discLanguage(disc), language = language(baseTag, patch, discLanguage);
        Result result;
        try {
            while (true) {
                deleteRecursively(temp);
                // A mod refused while merging may break another's "requires": the rules are weighed again.
                final List<Mod> active = new ArrayList<>();
                final Map<String, String> refused = weigh(applyOrder, appVersion, baseTag, failedMerge, active);
                active.replaceAll(m -> m.in(language));
                result = new Result();
                result.refused.putAll(refused);
                try {
                    if (!merge(temp, disc, patch, active, appVersion, result, progress, cancel)) {
                        deleteRecursively(temp);
                        return null;
                    }
                    break;
                } catch (Refusal r) {
                    failedMerge.put(r.id, r.disc && !discLanguage.equals("ja") ? t("This mod needs the original Japanese game file, and yours "
                            + "has a patch in it already. Choose the original game file, then turn on the language patch in the "
                            + "app.") : r.getMessage());
                }
            }
            result.key = key;
            result.base = baseTag;
            if (extra != null) result.extra.putAll(extra);
            result.extra.put("disc_name", discName(disc, discLanguage));
            result.extra.put("disc_language", discLanguage);
            writeXml(new File(temp, "riivolution"), result.create);
            writeText(new File(temp, MARKER), toJson(result));
            final File done = new File(layers, key);
            deleteRecursively(done);
            if (!temp.renameTo(done)) throw new IOException(t("Couldn't write ") + done);
        } catch (IOException | RuntimeException | Error e) {
            deleteRecursively(temp);
            throw e;
        }
        tidy(layers, key, keep);
        return result;
    }

    /** Deletes the layers of other mod lists or patches (made again when they come back: they are small). */
    static void tidy(File layers, String key, String keep) {
        final File[] others = layers.listFiles();
        if (others == null) return;
        for (File other : others) {
            if (other.getName().equals(key) || other.getName().equals(keep)) continue;
            // Another process's build in progress (the game's own, as a fallback) is left alone for a while.
            if (other.getName().contains(".tmp-") && System.currentTimeMillis() - other.lastModified() < 10 * 60_000L) continue;
            deleteRecursively(other);
        }
    }

    /** The merge into `out`; false when cancelled. */
    private static boolean merge(File out, Files disc, Files patch, List<Mod> active, String appVersion, Result result, Progress progress,
                                 AtomicBoolean cancel) throws IOException, Refusal {
        final TreeSet<String> paths = new TreeSet<>();
        final Map<String, Map<String, ModPackage.Target>> targets = new HashMap<>();  // mod id -> path -> what it does to it
        for (Mod m : active) {
            final Map<String, ModPackage.Target> own = new HashMap<>();
            for (ModPackage.Target target : m.manifest.files) {
                paths.add(target.path);
                own.put(target.path, target);
            }
            targets.put(m.id, own);
        }
        final Map<String, ModPackage> packages = new HashMap<>();
        final Pieces pieces = new Pieces(disc);
        final Map<String, Set<String>> overriddenBy = new LinkedHashMap<>();
        final Map<String, Integer> shared = new LinkedHashMap<>();
        boolean create = false;
        try {
            for (Mod m : active) {
                try {
                    packages.put(m.id, ModPackage.open(m.packageFile));
                    ModSign.check(m.packageFile, m.manifest, appVersion, m.manifest.reserved109());  // (a player's own from before an id was reserved stays)
                } catch (IOException e) {
                    throw new Refusal(m.id, e.getMessage());
                }
            }
            int done = 0;
            for (String path : paths) {
                if (cancel != null && cancel.get()) return false;
                if (progress != null) progress.update(done, paths.size(), path);
                pieces.drop();
                // Draft 3: a copy (`from`) starts from its source as the base has it; its ops are the source's.
                String sourcePath = path, copier = null;
                for (Mod m : active) {
                    final ModPackage.Target t = targets.get(m.id).get(path);
                    if (t != null && t.from != null) {
                        sourcePath = t.from;
                        copier = m.id;
                    }
                }
                if (copier != null) {
                    if (disc.read(path) != null) throw new Refusal(copier, notOriginal(path));
                    create = true;
                }
                // What a skin's differences are measured against: these members as the character's own package makes them.
                final Set<String> measured = new HashSet<>();
                for (Mod m : active) {
                    final ModPackage.Target t = targets.get(m.id).get(path);
                    if (t == null || t.skinOf == null) continue;
                    for (ModPackage.Op op : t.ops) if (op.op.equals("patch")) measured.add(op.key());
                }
                final Map<String, byte[]> own = new HashMap<>();
                final byte[] original = disc.read(sourcePath);
                final byte[] fromPatch = patch != null ? patch.read(sourcePath) : null;
                byte[] current = fromPatch != null ? fromPatch : original;
                final boolean patched = fromPatch != null;
                ArcFile arc = null, originalArc = null;
                List<String> originalKeys = null;
                final Map<String, String> owner = new HashMap<>();
                String wholeOwner = null;
                for (Mod m : active) {
                    final ModPackage.Target target = targets.get(m.id).get(path);
                    if (target == null) continue;
                    final ModPackage pkg = packages.get(m.id);
                    if (target.origSize >= 0 && original == null) throw Refusal.disc(m.id, notOriginal(path));
                    if (!target.arc) {
                        final ModPackage.Op op = target.ops.get(0);
                        final byte[] made = made(m, pkg, op, original, path);
                        if (wholeOwner != null && !wholeOwner.equals(m.id)) addTo(overriddenBy, wholeOwner, m.id);
                        for (String prev : owner.values()) if (!prev.equals(m.id)) addTo(overriddenBy, prev, m.id);
                        owner.clear();
                        if (wholeOwner == null && patched && !Arrays.equals(fromPatch, original)) shared.merge(m.id, 1, Integer::sum);
                        wholeOwner = m.id;
                        if (original == null && fromPatch == null) create = true;
                        current = made;
                        arc = null;
                        if (!measured.isEmpty()) ownMembers(made, measured, own);
                        continue;
                    }
                    if (target.skinOf != null) {
                        // A skin: members into the ARC of an extra character lower in the order.
                        final Map<String, ModPackage.Target> owned = targets.get(target.skinOf);
                        if (owned == null || !owned.containsKey(path) || current == null) {
                            throw new Refusal(m.id, String.format(t("The mod %s has no %s: this mod is for another version of it."),
                                    target.skinOf, display(path)));
                        }
                        if (arc == null) {
                            try {
                                arc = ArcFile.parse(current);
                            } catch (IOException e) {
                                throw new Refusal(m.id, notOriginal(path));
                            }
                        }
                        for (ModPackage.Op op : target.ops) {
                            byte[] source = null;
                            if (op.op.equals("patch")) {
                                source = own.get(op.key());
                                if (source == null || source.length != op.srcSize || !hex(sha1(source)).equals(op.srcSha1)) {
                                    throw new Refusal(m.id, otherVersion(m, target.skinOf, active, path));
                                }
                            }
                            final byte[] made = op.copyPath != null ? pieces.read(m, op, null) : result(m, pkg, op, source, path);
                            final String prev = owner.put(op.key(), m.id);
                            // (the character itself is meant to be changed: only another skin's work is "overridden")
                            if (prev != null && !prev.equals(m.id) && !prev.equals(target.skinOf)) addTo(overriddenBy, prev, m.id);
                            final ArcFile.Member base = arc.find(op.key());
                            if (base != null) base.set(made, op.flags);
                            else arc.insert(insertAt(arc, Collections.emptyList(), op), op.member, op.type, op.flags, made);
                        }
                        continue;
                    }
                    if (original == null) throw Refusal.disc(m.id, notOriginal(path));
                    if (originalArc == null) {
                        try {
                            originalArc = ArcFile.parse(original);
                        } catch (IOException e) {
                            throw Refusal.disc(m.id, notOriginal(path));
                        }
                    }
                    if (arc == null) {
                        if (current == null) throw Refusal.disc(m.id, notOriginal(path));
                        try {
                            arc = ArcFile.parse(current);
                        } catch (IOException e) {
                            if (current == original) throw Refusal.disc(m.id, notOriginal(path));
                            throw new IOException(String.format(t("The patch's %s is damaged. Install the patch again."),
                                    display(path)));
                        }
                    }
                    if (wholeOwner != null && !wholeOwner.equals(m.id)) addTo(overriddenBy, wholeOwner, m.id);
                    if (!measured.isEmpty()) ownMembers(original, measured, own);
                    for (ModPackage.Op op : target.ops) {
                        final String key = op.key();
                        final ArcFile.Member source = op.op.equals("add") ? null : originalArc.find(key);
                        final byte[] made;
                        if (op.copyPath != null) {
                            made = pieces.read(m, op, op.copyPath.equals(sourcePath) ? originalArc : null);
                        } else {
                            try {
                                made = made(m, pkg, op, source == null ? null : source.content(), path);
                            } catch (IOException e) {
                                throw Refusal.disc(m.id, notOriginal(path));
                            }
                        }
                        if (measured.contains(key)) own.put(key, made);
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
                            // Where it stood in the original: a translated disc may lack it, then the package says it.
                            List<String> order = source == null && !op.op.equals("add") ? pkg.discs().order.get(sourcePath) : null;
                            if (order == null) order = originalKeys != null ? originalKeys : (originalKeys = keys(originalArc));
                            arc.insert(insertAt(arc, order, op), op.member, op.type, op.flags, made);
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
            ArcFile.donePacking();
        }
        for (Mod m : active) result.kept.add(m.id);
        // Draft 3: the extra characters of the applied mods, for the runtime (utage_roster.cpp).
        final String roster = rosterToml(active);
        if (roster != null) {
            writeText(new File(new File(out, FOLDER), "roster/roster.toml"), roster);
            result.files.add("nativeWii/roster/roster.toml");
            // the select pages' title canvas (the runtime draws each page's title into it)
            writeFile(new File(new File(out, FOLDER), "roster/select.arc"), java.util.Base64.getDecoder().decode(SELECT_ARC_B64));
            result.files.add("nativeWii/roster/select.arc");
            // element 7's (quake, 揺) icon for the element panes (utage_element7.cpp)
            writeFile(new File(new File(out, FOLDER), "roster/element7.arc"), java.util.Base64.getDecoder().decode(ELEMENT7_ARC_B64));
            result.files.add("nativeWii/roster/element7.arc");
            create = true;
        }
        result.overriddenBy.putAll(overriddenBy);
        result.sharedWithPatch.putAll(shared);
        result.create = create;
        return true;
    }

    /** The select screen's page groups in page order after the game's own page (modpkg.ROSTER_GROUPS). */
    static final String ROSTER_BASE_TITLE = "Basara 3 Utage";
    static final String[][] ROSTER_GROUPS = {{"b4s", "Basara 4 Sumeragi"}, {"b2h", "Basara 2 Heroes"},
            {"yd", "Sanada Yukimura-den"}, {"npc", "Utage NPC Generals"}, {"mod", "Mods"}};
    static final List<String> ROSTER_GROUP_IDS = Arrays.asList("b4s", "b2h", "yd", "npc", "mod");
    /** A character's own element on the select screen (modpkg.ROSTER_ELEMENTS). */
    static final List<String> ROSTER_ELEMENTS = Arrays.asList("fire", "lightning", "dark", "light", "ice", "wind", "quake");
    /** nativeWii/roster/element7.arc, element 7's (quake) icon: the bytes of modpkg.ELEMENT7_ARC_B64 (sha1 16fc49f4…072e). */
    static final String ELEMENT7_ARC_B64 = "AENSQQAHAAFyb3N0ZXJcZWxlbWVudDdcaWNvbgAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d"
            + "6wAABKAABAoCAAAAWHja7dnBa9tWAAZweaI4l23Jf5AsYUluHhvsmikuTcwYoWQstwXJGp69NpBm0GOaWJu8auCDDj740KRWiMEq"
            + "8cEHHXSwizV0UIYHOTSHwOxNAQeU4kIHOSx7T7KytY3pxugY9PsJ50nW05Pa8L2n98IsXV1kGOZb8hllLsGvird+P6d7d0aZYeaN"
            + "1ZWVNXKwRD5T5BM5p+cif7nghv+TfLNe6de5vN4XF/UKpJxhBli8uhQjdeh59vz8fD2ou77kn1xn6PGV51r+DwzTW47EGJkLjmP+"
            + "dwuMqs0wSlJP1z1t2vQMvWiF/6mqtuBfZXrlhCLMMEXXcMz9raFBd5C5GLkDAwCvTOy5VNOMBgmWOZrgWmWUWY4Ujw1H1WoVkt35"
            + "ulfNFDSFL1p5gWyb5r42RPfULD26ZCPfalOm5+/zpNamuun/zPrXZw29YC2TrldPkJYVlbRc0Kp3615wvuiGzxb0Hgyjp2nvMcwY"
            + "5Gm06bD/edm/DOD1NcMUrKDUM/0y0S/TZBR2tqJ5wagEWSX58lNazSh8mN+XbWH2Sa+wTY54M+6lFKH08Gm5l1O43U6VzfOO1pMP"
            + "LHPizO6mbNGRejl30hZt0b+a3KW4EbRhi5WGSkpHaibVDXpmK2o6hhM8CX1KNavwejq4H+mLrODVSc/0y0S/TM/gFw/Qz/mgMsz5"
            + "oPIi4cFev1Q4P7P3dxsK1xSflr2Uyh9Fad53H9KjA6spduccySbnjqIk55J7jR79uTlSuBnjeZ7mfa9D3iI2W1KpQVs3JyqderzA"
            + "hzl/oRRoP1DNhDkfVAIg/383/2pYZmmp+lkvbHSvHUYVoTbhj+dkJCcJlwsb7lyv3CtXWYM1J2yxmzqK1pN7nV7uzG6TkZ2O745G"
            + "k16P19i9zl5nt1HpdFOOVGMP3DPbkSod0kLOjLcnH7n1OG2b9BCSJ3sp2lP0cvQ9wZZK23lBEaoZWp/m3ZHq8fxHtDTGFQ75B/gH"
            + "+U88Ow8oWH7Os4oQvPcrfDAPUDfDeUGVpWlvkyyT8ZzkudSosc1kS1Lo7Hx7t9HaCUZzmtVwVLfpqM4243aSvMXHa+O0nzBYe4f2"
            + "DJVOq9nSmmKNbT9wFTvZkx+59Fq/hSTZpOass/NkuBlvZ35773AozPnBDwarcHq6W6k06FPu/Vz6xSDzgou8J56dB4TzAoDXXmTw"
            + "apg8G6zz0bW/fDboF0bJfqhoKYLM3fuV1Pnup4/dU33uyfV2qzz/zhg/plqGc/h9d7/5jTFh5Gqy++PJiMLJY2qJ1tdI76HwpyP1"
            + "k+aJ99jIyWMyp00qHJ1L+O8cwr1jw/FOuw9qbOm+/m7xjj5vnpLZvlfTC5bpbQ3RvwFU08a+Ni3PVu/ms3QNcLn/Zxr2/XCdLxLB"
            + "LxjgVb4/KMKVT+ne8Avngt6jaAW9h+nR3mO5v9749uMYE6zmlxOmv7q/wBSPgwSHPRJdzb+8ZQAAAAAAAAAAAAAAAAAAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAID/hbcWxdtrX6+Kt6Y++eyD69P+d2+KX4k3xJtrH37+pbBy8180/gdgt/Hw";
    /** nativeWii/roster/select.arc, the page title canvas: the bytes of modpkg.SELECT_ARC_B64 (sha1 a99ef745…dede). */
    static final String SELECT_ARC_B64 = "AENSQQAHAAFyb3N0ZXJcc2VsZWN0XHRpdGxlAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAJB9d"
            + "6wAAAOMACAoCAAAAWHja7c09SgQxGAbgb1bsRDzClmtn4QFstrWQAadSUFIIKwszWbC08woewjMas1FEZKxsnyfk78ubJIZ1HxEv"
            + "tS9jxt2YpvdSF123jJNYjNttrruh9tW+WtrZjwuPbexqe/vKzOduvnOvdb6IP/Tr4axm9ucHpZTnlu3a/7H4vHf462UAAAAAAAAA"
            + "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAACYc9ynp7wb07S6vD6/Om21oylt"
            + "0n2+zQ95k/7z+Af+PB4b";

    /** roster.toml: the page groups, then one [[character]] per extra character of `active`, lowest priority first;
     *  null when none. */
    static String rosterToml(List<Mod> active) {
        final StringBuilder s = new StringBuilder(
                "# Extra playable characters of the active mods (written by the mod applier; docs/sb3umod-spec.md).\nformat = 1\n");
        s.append("base_title = ").append(q(ROSTER_BASE_TITLE)).append("\n\n");
        for (String[] g : ROSTER_GROUPS) {
            s.append("[[group]]\nid = ").append(q(g[0])).append("\ntitle = ").append(q(g[1])).append("\n\n");
        }
        int n = 0;
        for (Mod m : active) {
            for (ModPackage.ExtraCharacter c : m.manifest.characters) {
                final String prefix = ModPackage.characterDir(m.id, c.id) + "/";
                final List<String> files = new ArrayList<>();
                for (ModPackage.Target t : m.manifest.files) if (t.path.startsWith(prefix)) files.add(t.path.substring(prefix.length()));
                java.util.Collections.sort(files);
                final StringBuilder list = new StringBuilder();
                for (String f : files) list.append(list.length() == 0 ? "" : ", ").append(q(f));
                s.append("[[character]]\n")
                        .append("key = ").append(q(m.id + "/" + c.id)).append('\n')
                        .append("mod_version = ").append(q(m.version)).append('\n')
                        .append("base = ").append(c.base).append('\n')
                        .append("costume = ").append(c.costume).append('\n')
                        .append("name_en = ").append(q(c.nameEn)).append('\n')
                        .append("name_id = ").append(q(c.nameId.isEmpty() ? c.nameEn : c.nameId)).append('\n')
                        .append("name_ja = ").append(q(c.nameJa)).append('\n')
                        .append("unlock = ").append(q(c.unlock)).append('\n')
                        .append("group = ").append(q(c.group)).append('\n')
                        .append(c.element == null ? "" : "element = " + q(c.element) + "\n")
                        .append(c.stats == null ? "" : "stats = [" + (long) c.stats[0] + ", " + c.stats[1] + ", "
                                + c.stats[2] + "]\n")
                        .append("ui_tag = ").append(q(uiTag(m.manifest.namesId(), c.id))).append('\n')
                        .append(c.ownNames ? "name_tag = " + q(nameTag(m.manifest.namesId(), c.id)) + "\n" : "")
                        .append(c.hideWeaponSlots.isEmpty() ? "" : "hide_weapon_slots = " + c.hideWeaponSlots.toString() + "\n")
                        .append(c.weaponAttack.isEmpty() ? "" : "weapon_attack = " + c.weaponAttack.toString() + "\n")
                        .append("dir = ").append(q("/" + prefix.substring(0, prefix.length() - 1))).append('\n')
                        .append("files = [").append(list).append("]\n\n");
                ++n;
            }
        }
        return n == 0 ? null : s.toString();
    }

    /** The member names of a character's ui.arc / portrait.arc: roster\<tag>\face, \cg, \name. */
    static String uiTag(String modId, String charId) {
        return hex(sha1((modId + "/" + charId).getBytes(StandardCharsets.UTF_8))).substring(0, 10);
    }

    /** A character's own resource-name token: 'r' + 4 base-36 digits of its ui tag (modpkg.name_tag). */
    static String nameTag(String modId, String charId) {
        long v = Long.parseLong(uiTag(modId, charId), 16) % (36L * 36 * 36 * 36);
        final String d = "0123456789abcdefghijklmnopqrstuvwxyz";
        final char[] s = new char[4];
        for (int i = 3; i >= 0; --i) { s[i] = d.charAt((int) (v % 36)); v /= 36; }
        if (s[0] == 'p') s[0] = 'q';
        return "r" + new String(s);
    }

    /** The members of `arc` (a file's bytes) that skins are measured against, into `own`. */
    private static void ownMembers(byte[] arc, Set<String> measured, Map<String, byte[]> own) {
        try {
            final ArcFile file = ArcFile.parse(arc);
            for (String key : measured) {
                final ArcFile.Member member = file.find(key);
                if (member != null) own.put(key, member.content());
            }
        } catch (IOException e) {
            own.clear();  // no ARC: the skin says that it doesn't fit
        }
    }

    /** Why a skin's difference doesn't fit the character that is on, and which of the two is the older one. */
    private static String otherVersion(Mod skin, String character, List<Mod> active, String path) {
        String name = character, have = "";
        for (Mod m : active) {
            if (!m.id.equals(character)) continue;
            name = m.name();
            have = m.version;
        }
        final String made = skin.manifest.madeFor.get(character);
        if (made == null || made.equals(have)) {
            return String.format(t("This mod is for another version of %1$s: %2$s is different in it."), name, display(path));
        }
        return String.format(t("Made for %1$s %2$s. You have %3$s, and what this mod changes is different in it."), name, made, have) + " "
                + (ModPackage.compareVersions(have, made) < 0 ? String.format(t("Update %s first."), name)
                        : t("The mod needs an update from its maker."));
    }

    /**
     * What `op` makes on this disc, whose member (or whole file) is `have`, null when it has none (null for a remove). Told by
     * checksums alone: from the original; on a translated disc also when it has the result already, or by a way in the package.
     */
    private static byte[] made(Mod m, ModPackage pkg, ModPackage.Op op, byte[] have, String path) throws Refusal {
        if (op.op.equals("add")) return result(m, pkg, op, null, path);
        final boolean remove = op.op.equals("remove");
        final String sha1 = have == null ? "" : hex(sha1(have));
        if (sha1.equals(op.srcSha1) && have.length == op.srcSize) return remove ? null : result(m, pkg, op, have, path);
        if (remove ? have == null : sha1.equals(op.dstSha1)) return have;
        final String way;
        try {
            way = pkg.discs().way(sha1, op);
        } catch (IOException e) {
            throw new Refusal(m.id, e.getMessage());
        }
        if (way != null) return remove ? null : result(m, pkg, op, way, way.endsWith(".vcdiff"), have, path);
        throw Refusal.disc(m.id, have != null ? notOriginal(path) : String.format(t("Your game's %s has no %s: the mod is for another "
                + "version of the game."), display(path), op.member));
    }

    /**
     * The members an `add` takes from the player's own disc (`copy`), never from the patch over it. Of the ARCs it has to open for
     * them only the last one is held, and none once the file they go into is made.
     */
    private static final class Pieces {
        private final Files disc;
        private String path;
        private ArcFile arc;

        Pieces(Files disc) { this.disc = disc; }

        void drop() {
            path = null;
            arc = null;
        }

        /** The member `op` names, checked; `open`: the original's ARC of that path when it is read already, else null. */
        byte[] read(Mod m, ModPackage.Op op, ArcFile open) throws IOException, Refusal {
            if (open == null && !op.copyPath.equals(path)) {
                drop();
                final byte[] file = disc.read(op.copyPath);
                try {
                    if (file != null) arc = ArcFile.parse(file);
                } catch (IOException e) {
                    // no ARC: it has no such member
                }
                path = op.copyPath;
            }
            final ArcFile from = open != null ? open : arc;
            final ArcFile.Member member = from == null ? null : from.find(op.copyKey);
            byte[] made = null;
            try {
                if (member != null && member.size == op.dstSize) made = member.content();
            } catch (IOException e) {
                // a damaged one
            }
            if (made == null || !hex(sha1(made)).equals(op.dstSha1)) throw Refusal.disc(m.id, notOriginal(op.copyPath));
            return made;
        }
    }

    /** The checked result of a patch, replace or add op. */
    private static byte[] result(Mod m, ModPackage pkg, ModPackage.Op op, byte[] source, String path) throws Refusal {
        return result(m, pkg, op, op.payload, op.op.equals("patch"), source, path);
    }

    /** The same from `name` in the package: a difference from `source`, or the result whole. */
    private static byte[] result(Mod m, ModPackage pkg, ModPackage.Op op, String name, boolean difference, byte[] source, String path)
            throws Refusal {
        final byte[] made;
        try {
            final byte[] payload = pkg.payload(name, 256L << 20);
            made = difference ? Vcdiff.decode(source, payload, (int) op.dstSize) : payload;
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
    private static int insertAt(ArcFile arc, List<String> original, ModPackage.Op op) {
        if (op.after != null) {
            final int at = arc.indexOf(op.after);
            if (at >= 0) return at + 1;
        }
        final int inOriginal = op.op.equals("add") ? -1 : original.indexOf(op.key());
        for (int i = inOriginal - 1; i >= 0; --i) {
            final int at = arc.indexOf(original.get(i));
            if (at >= 0) return at + 1;
        }
        return op.op.equals("add") || inOriginal < 0 ? arc.members.size() : 0;
    }

    /** The members' keys, in their order. */
    private static List<String> keys(ArcFile arc) {
        final List<String> keys = new ArrayList<>();
        for (ArcFile.Member m : arc.members) keys.add(m.key());
        return keys;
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

    /** The most a layer.json is read of. It names every file of the layer: four characters have about 200 KB. */
    private static final long INFO_MAX = 32L << 20;

    /** The layer.json read last: its path, date and size, and what it said (the pages ask at every drawing). */
    private static String infoStamp;
    private static Result info;

    /** layer.json of the layer at `dir`, or null. Read once while the file stays the same: not to be changed by the caller. */
    static Result readInfo(File dir) {
        if (dir == null) return null;
        final File marker = new File(dir, MARKER);
        final long size = marker.length();
        if (size > INFO_MAX || !marker.isFile()) return null;
        final String stamp = marker.getPath() + "|" + marker.lastModified() + "|" + size;
        synchronized (ModLayer.class) {
            if (stamp.equals(infoStamp)) return info;
        }
        final Result read = readInfoFile(marker);
        if (read != null) {
            synchronized (ModLayer.class) {
                infoStamp = stamp;
                info = read;
            }
        }
        return read;
    }

    private static Result readInfoFile(File marker) {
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
