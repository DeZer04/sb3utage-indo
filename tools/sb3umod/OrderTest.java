package io.github.dezer04.sb3utage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The order that stands for every order giving the same game (ModLayer.canonical): made-up mods of every kind over a made-up
 * disc, each order of each set merged as it is, and no two that differ may have the same key. tools/sb3umod/layer_test.sh;
 * arguments: how many sets, the first one's seed.
 */
final class OrderTest {
    private static final String[] ARCS = {"nativeWii/rom/a.arc", "nativeWii/rom/b.arc"};
    private static final String PLAIN = "nativeWii/rom/c.bin";
    private static final String TYPE = "241f5deb";
    private static final Map<String, byte[]> disc = new HashMap<>();
    private static File work;
    private static int merged, compared, keys, bad;
    private static final Map<String, Integer> kinds = new TreeMap<>();

    /** What an order made: its files (path -> SHA-1), and the mods it took and left out. */
    private static final class Made {
        final Map<String, String> files = new TreeMap<>();
        List<String> kept;
        Set<String> refused;
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static String sha(byte[] b) { return ModLayer.hex(ModLayer.sha1(b)); }

    private static byte[] arc(String... members) throws IOException {
        final ArcFile arc = new ArcFile();
        arc.version = 0x10;
        for (String m : members) arc.insert(arc.members.size(), m, (int) Long.parseLong(TYPE, 16), 2, bytes("disc " + m));
        return arc.toBytes();
    }

    // --- a made-up mod ------------------------------------------------------------------------------

    /** A mod.json and its payloads as they are written. */
    private static final class Draft {
        final String id;
        final List<String> requires = new ArrayList<>(), conflicts = new ArrayList<>(), former = new ArrayList<>(), files = new ArrayList<>();
        final Map<String, byte[]> payloads = new LinkedHashMap<>();
        String more = "";
        Draft(String id) { this.id = id; }

        String payload(byte[] made) {
            final String name = "payload/" + payloads.size() + ".bin";
            payloads.put(name, made);
            return "\"dst_size\": " + made.length + ", \"dst_sha1\": \"" + sha(made) + "\", \"payload\": \"" + name + "\"";
        }

        void whole(String path, boolean add, boolean wrong) throws IOException {
            final byte[] was = disc.get(path);
            files.add("{\"path\": \"" + path + "\", \"kind\": \"file\", " + (add ? "\"op\": \"add\", " : "\"op\": \"replace\", \"orig_size\": "
                    + was.length + ", \"src_sha1\": \"" + sha(wrong ? bytes("another") : was) + "\", ") + payload(path.endsWith(".arc") ? arc("m0", "m1", id) : bytes(id + " " + path)) + "}");
        }

        void members(String path, String from, List<String> ops) {
            files.add("{\"path\": \"" + path + "\", \"kind\": \"arc\", " + (from == null ? "" : "\"from\": \"" + from + "\", ")
                    + "\"members\": [" + String.join(", ", ops) + "]}");
        }

        String member(String op, String name, boolean wrong) {
            final byte[] was = bytes("disc " + name);
            return "{\"member\": \"" + name + "\", \"type\": \"" + TYPE + "\", \"flags\": 2, \"op\": \"" + op + "\""
                    + (op.equals("add") ? "" : ", \"src_size\": " + was.length + ", \"src_sha1\": \"" + sha(wrong ? bytes("another") : was) + "\"")
                    + (op.equals("remove") ? "" : ", " + payload(bytes(id + " " + name))) + "}";
        }

        private static String list(List<String> ids) {
            final List<String> quoted = new ArrayList<>();
            for (String id : ids) quoted.add('"' + id + '"');
            return "[" + String.join(", ", quoted) + "]";
        }

        ModLayer.Mod write(File dir) throws IOException {
            final String json = "{\"format\": \"sb3umod\", \"format_version\": 3, \"game\": \"S3HJ08\", \"id\": \"" + id + "\", \"version\": \"1.0\", "
                    + "\"requires\": " + list(requires) + ", \"conflicts\": " + list(conflicts)
                    + (former.isEmpty() ? "" : ", \"former_ids\": " + list(former)) + more + ", \"files\": [" + String.join(", ", files) + "]}";
            final File file = new File(dir, id + ".sb3umod");
            try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file.toPath()))) {
                zip.putNextEntry(new ZipEntry("mod.json"));
                zip.write(bytes(json));
                for (Map.Entry<String, byte[]> p : payloads.entrySet()) {
                    zip.putNextEntry(new ZipEntry(p.getKey()));
                    zip.write(p.getValue());
                }
            }
            // (SHA-1 where an app has the package's SHA-256: enough to tell them apart, but the keys here are no real ones)
            return new ModLayer.Mod(id, "1.0", sha(Files.readAllBytes(file.toPath())), file, ModPackage.parse(json));
        }
    }

    private static String own(String character) { return "nativeWii/roster/" + character + "/c/rom/x.arc"; }

    /** A set of `count` mods: characters (also under two ids), skins, mods sharing files or not, with rules between them. */
    private static List<ModLayer.Mod> set(Random random, File dir, int count) throws IOException {
        final List<String> ids = new ArrayList<>(Arrays.asList("ann", "bea", "cho", "dan", "eve", "fay", "gil"));
        Collections.shuffle(ids, random);
        final List<Draft> drafts = new ArrayList<>();
        final List<String> characters = new ArrayList<>();
        final boolean painted = random.nextInt(4) == 0;  // a character with nothing but skins of it
        for (int i = 0; i < count; ++i) {
            final Draft d = new Draft(ids.get(i));
            final int kind = painted ? i == 0 ? 0 : 5 : random.nextInt(10);
            if (kind < (i == 0 ? 6 : 2)) {
                d.more = ", \"characters\": [{\"id\": \"c\", \"base\": " + random.nextInt(30) + ", \"names\": {\"en\": \"" + d.id + "\"}}]";
                if (random.nextInt(3) == 0) d.members(own(d.id), ARCS[0], Arrays.asList(d.member("replace", "m0", false)));
                else d.files.add("{\"path\": \"" + own(d.id) + "\", \"kind\": \"file\", \"op\": \"add\", " + d.payload(arc("m0", "m1", "m2")) + "}");
                if (painted || random.nextBoolean()) d.former.add(random.nextInt(4) == 0 && !characters.isEmpty() ? characters.get(0) : "old");
                characters.add(d.id);
            } else if (kind < 6 && !characters.isEmpty()) {
                final int at = random.nextInt(characters.size());
                final Draft character = drafts.get(at);  // (the characters come first)
                final String owner = character.former.isEmpty() || random.nextBoolean() ? character.id : character.former.get(0);
                d.requires.add(owner);
                d.members(own(owner), null, Arrays.asList(d.member("add", "m" + random.nextInt(2), false)));
                if (random.nextInt(4) == 0) d.whole(PLAIN, false, false);
            } else {
                for (String path : ARCS) {
                    if (random.nextInt(3) == 0) continue;
                    if (random.nextInt(5) == 0) {
                        d.whole(path, false, false);
                        continue;
                    }
                    final String[] ops = {"replace", "add", "remove", "replace"};
                    d.members(path, null, Arrays.asList(d.member(ops[random.nextInt(4)], "m" + random.nextInt(3), random.nextInt(25) == 0)));
                }
                if (random.nextInt(4) == 0) d.whole(PLAIN, random.nextBoolean(), random.nextInt(8) == 0);
                if (d.files.isEmpty()) d.whole("nativeWii/rom/new" + random.nextInt(2) + ".toml", true, false);
            }
            drafts.add(d.more.isEmpty() ? drafts.size() : characters.size() - 1, d);
        }
        if (characters.size() > 0 && random.nextInt(3) == 0) {  // the old package of one of them beside the new one, or a mod that took its id
            for (Draft d : drafts) if (d.more.isEmpty() && d.requires.isEmpty()) {
                final Draft old = new Draft("old");
                if (random.nextBoolean()) {
                    old.more = ", \"characters\": [{\"id\": \"c\", \"base\": 3, \"names\": {\"en\": \"old\"}}]";
                    old.files.add("{\"path\": \"" + own("old") + "\", \"kind\": \"file\", \"op\": \"add\", " + old.payload(arc("m0", "m1", "m2")) + "}");
                } else old.whole("nativeWii/rom/old.bin", true, false);
                drafts.set(drafts.indexOf(d), old);
                break;
            }
        }
        for (Draft d : drafts) {
            final String other = drafts.get(random.nextInt(count)).id;
            if (other.equals(d.id) || d.requires.contains(other) || d.former.contains(other)) continue;
            if (random.nextInt(9) == 0) d.requires.add(other);
            else if (random.nextInt(8) == 0) d.conflicts.add(other);
        }
        final List<ModLayer.Mod> mods = new ArrayList<>();
        for (Draft d : drafts) mods.add(d.write(dir));
        return mods;
    }

    // --- merging the orders -------------------------------------------------------------------------

    private static Made merge(List<ModLayer.Mod> order) throws IOException {
        final File layers = new File(work, "layers");
        final ModLayer.Result result = ModLayer.build(layers, disc::get, null, order, "jp", "1.0.9", null, null, null, null);
        ++merged;
        final Made made = new Made();
        made.kept = result.kept;
        made.refused = new HashSet<>(result.refused.keySet());
        final Path root = new File(layers, result.key).toPath();
        try (Stream<Path> all = Files.walk(root)) {
            for (Path p : (Iterable<Path>) all.filter(Files::isRegularFile)::iterator) {
                final String name = root.relativize(p).toString().replace('\\', '/');
                if (!name.equals(ModLayer.MARKER)) made.files.put(name, sha(Files.readAllBytes(p)));
            }
        }
        return made;
    }

    private static List<String> ids(List<ModLayer.Mod> mods) {
        final List<String> ids = new ArrayList<>();
        for (ModLayer.Mod m : mods) ids.add(m.id);
        return ids;
    }

    private static void orders(List<ModLayer.Mod> rest, List<ModLayer.Mod> head, List<List<ModLayer.Mod>> to) {
        if (rest.isEmpty()) to.add(new ArrayList<>(head));
        for (int i = 0; i < rest.size(); ++i) {
            final List<ModLayer.Mod> less = new ArrayList<>(rest);
            head.add(less.remove(i));
            orders(less, head, to);
            head.remove(head.size() - 1);
        }
    }

    private static void wrong(int seed, String what) {
        if (++bad <= 10) System.out.println("BAD: set " + seed + ": " + what);
    }

    private static void check(int seed) throws IOException {
        final Random random = new Random(seed);
        final File dir = new File(work, "set");
        ModLayer.deleteRecursively(dir);
        Files.createDirectories(dir.toPath());
        final List<List<ModLayer.Mod>> orders = new ArrayList<>();
        orders(set(random, dir, 2 + random.nextInt(3)), new ArrayList<>(), orders);
        final Map<String, Made> byKey = new HashMap<>();
        for (List<ModLayer.Mod> order : orders) {
            final List<ModLayer.Mod> one = ModLayer.canonical(order);
            final String key = ModLayer.key("jp", one);
            if (!ids(ModLayer.canonical(one)).equals(ids(one))) wrong(seed, "the order of " + ids(order) + " doesn't stay");
            Made first = byKey.get(key);
            if (first == null) {
                byKey.put(key, first = merge(one));
                ++keys;
                for (String ignored : first.refused) kinds.merge("left out", 1, Integer::sum);
                if (!ids(one).containsAll(first.kept) || !first.kept.equals(kept(one, first.kept))) kinds.merge("a skin moved up", 1, Integer::sum);
            }
            final Made made = ids(order).equals(ids(one)) ? first : merge(order);
            if (made != first) ++compared;
            if (!made.files.equals(first.files)) wrong(seed, ids(order) + " and " + ids(one) + " have one key and other files");
            if (!made.refused.equals(first.refused)) wrong(seed, ids(order) + " leaves out " + made.refused + ", " + ids(one) + " " + first.refused);
            final List<String> textures = ModLayer.textureOrder(ids(order), ids(one), first.kept);
            if (!textures.equals(made.kept)) wrong(seed, "textures of " + ids(order) + ": " + textures + ", were " + made.kept);
        }
    }

    /** `list` without what isn't in `kept`. */
    private static List<String> kept(List<ModLayer.Mod> list, List<String> kept) {
        final List<String> out = ids(list);
        out.retainAll(kept);
        return out;
    }

    public static void main(String[] args) throws Exception {
        final int count = args.length > 0 ? Integer.parseInt(args[0]) : 30, from = args.length > 1 ? Integer.parseInt(args[1]) : 61;
        work = Files.createTempDirectory("ordertest").toFile();
        for (String path : ARCS) disc.put(path, arc("m0", "m1", "m2"));
        disc.put(PLAIN, bytes("disc plain"));
        try {
            for (int seed = from; seed < from + count; ++seed) check(seed);
            System.out.println(count + " sets, " + merged + " merges, " + keys + " keys, " + compared
                    + " orders compared with another of the same key, " + kinds + ", " + bad + " wrong");
        } finally {
            ModLayer.deleteRecursively(work);
        }
        System.exit(bad == 0 && compared > 0 ? 0 : 1);
    }
}
