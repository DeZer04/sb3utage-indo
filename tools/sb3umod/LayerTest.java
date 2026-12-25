package io.github.dezer04.sb3utage;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** When the app makes the mods' files anew and what it says about it (ModLayer): tools/sb3umod/layer_test.sh. */
final class LayerTest {
    private static int bad, all;
    private static File layers;

    private static void is(String want, String got, String what) {
        ++all;
        final boolean good = want == null ? got == null : want.equals(got);
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + ": " + got + (good ? "" : "\n     wanted " + want));
    }

    private static ModLayer.Mod mod(String id, String version, String sha) { return new ModLayer.Mod(id, version, sha, null, null); }

    private static Map<String, String> now(String... pairs) {
        final Map<String, String> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put(pairs[i], pairs[i + 1]);
        return m;
    }

    /** A finished layer in the folder, as a build leaves it. */
    private static ModLayer.Result made(String base, List<ModLayer.Mod> mods, Map<String, String> from, boolean noted, long date) throws Exception {
        final ModLayer.Result r = new ModLayer.Result();
        r.base = base;
        r.key = ModLayer.key(base, mods);
        for (ModLayer.Mod m : mods) r.kept.add(m.id);
        r.extra.putAll(from);
        if (noted) r.extra.put("mods", ModLayer.names(mods));
        final File dir = new File(layers, r.key);
        Files.createDirectories(dir.toPath());
        final File marker = new File(dir, ModLayer.MARKER);
        Files.write(marker.toPath(), ModLayer.toJson(r).getBytes(StandardCharsets.UTF_8));
        if (!marker.setLastModified(date)) throw new IllegalStateException("no date");
        return ModLayer.readInfo(dir);
    }

    private static String why(String base, List<ModLayer.Mod> mods, Map<String, String> now) {
        return ModLayer.whyAnew(layers, ModLayer.key(base, mods), base, mods, now);
    }

    private static void clean() { ModLayer.deleteRecursively(layers); }

    private static final String TALK = "nativeWii/rom/jpn/id/msg_m001_pl000.arc", FILE = "nativeWii/rom/player/pl016/pl016.arc";
    private static final String NEEDS_ORIGINAL = "This mod needs the original Japanese game file, and yours has a patch in it already. Choose the "
            + "original game file, then turn on the language patch in the app.";

    private static void u16(java.io.ByteArrayOutputStream b, int v) {
        b.write(v >> 8);
        b.write(v);
    }

    /** A talk file whose glyph numbers are the letters' places in `text` (a space: a glyph that is no letter). */
    private static byte[] talk(String text) throws java.io.IOException {
        final java.io.ByteArrayOutputStream asc = new java.io.ByteArrayOutputStream(), msg = new java.io.ByteArrayOutputStream();
        asc.writeBytes(new byte[] {0, 'C', 'S', 'A', 0, 0, 0, 0});
        for (int c = 0; c < 128; ++c) u16(asc, Character.isLetter(c) ? 0x200 + c : 0xFFFF);
        msg.writeBytes(new byte[] {0, 'G', 'S', 'M', 0, 0, 0, 0});
        u16(msg, text.length() >> 16);
        u16(msg, text.length());
        for (int i = 0; i < 6; ++i) u16(msg, 1);  // the table of its strings
        for (int i = 0; i < text.length(); ++i) u16(msg, Character.isLetter(text.charAt(i)) ? 0x200 + text.charAt(i) : 0x300);
        return arc("msg\\m001_00\\jpn\\m001_00", 0x10C460E6, msg.toByteArray(), 0x5E0EF076, asc.toByteArray());
    }

    private static byte[] arc(String name, Object... members) throws java.io.IOException {
        final ArcFile a = new ArcFile();
        a.version = 7;
        for (int i = 0; i < members.length; i += 2) a.insert(a.members.size(), name, (Integer) members[i], 2, (byte[]) members[i + 1]);
        return a.toBytes();
    }

    private static String sha1(byte[] b) throws Exception { return ModLayer.hex(java.security.MessageDigest.getInstance("SHA-1").digest(b)); }

    /** What a disc with this talk file and this FILE says to a mod that takes the member `was` out of FILE. */
    private static String said(File work, byte[] talk, byte[] file, byte[] original, byte[] was, String more) throws Exception {
        final String json = "{\"format\": \"sb3umod\", \"format_version\": 3, \"game\": \"S3HJ08\", \"id\": \"test-mod\", \"name\": \"Test\", \"version\": \"1.0\", "
                + "\"author\": \"test\", " + more + "\"files\": [{\"path\": \"" + FILE + "\", \"kind\": \"arc\", \"orig_size\": " + original.length
                + ", \"members\": [{\"member\": \"model\\\\pl016\", \"type\": \"0000abcd\", \"flags\": 2, \"op\": \"remove\", \"src_size\": " + was.length
                + ", \"src_sha1\": \"" + sha1(was) + "\"}]}]}";
        final File pkg = new File(work, "p.sb3umod");
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(pkg.toPath()))) {
            z.putNextEntry(new java.util.zip.ZipEntry("mod.json"));
            z.write(json.getBytes(StandardCharsets.UTF_8));
        }
        final ModLayer.Mod mod;
        try (ModPackage p = ModPackage.open(pkg)) {
            mod = new ModLayer.Mod(p.manifest.id, p.manifest.version, "0", pkg, p.manifest);
        }
        clean();
        final ModLayer.Files disc = path -> path.equals(TALK) ? talk : path.equals(FILE) ? file : null;
        final ModLayer.Result r = ModLayer.build(layers, disc, null, Arrays.asList(mod), "jp", "1.0.9", null, null, null, null);
        return r.refused.isEmpty() ? "taken" : r.refused.get("test-mod");
    }

    /** A game file that is our translation already: said so, and only then. */
    private static void patchedDisc(File work) throws Exception {
        final byte[] japanese = talk("H hu m ok the d a t b ".repeat(20)), indonesian = talk("Aku  yang menang KAU jangan ".repeat(60)),
                english = talk("the end is near and you ".repeat(60));
        final byte[] was = "the body of the general".getBytes(StandardCharsets.UTF_8), other = "another body of the man".getBytes(StandardCharsets.UTF_8);
        final byte[] file = arc("model\\pl016", 0xABCD, was), changed = arc("model\\pl016", 0xABCD, other), longer = arc("model\\pl016", 0xABCD, was, 0x1234, other);
        final byte[] cut = Arrays.copyOf(indonesian, 40), broken = indonesian.clone();
        for (int i = broken.length - 60; i < broken.length; ++i) broken[i] ^= 0x55;
        final String old = "Your game's rom/player/pl016/pl016.arc isn't the original disc's, so the mod can't be put on it.";
        is("taken", said(work, japanese, file, file, was, ""), "the original disc");
        is("taken", said(work, indonesian, file, file, was, ""), "a patched disc, a file the patch leaves alone");
        is("taken", said(work, indonesian, longer, file, was, ""), "a patched disc, another member of the file changed");
        is(NEEDS_ORIGINAL, said(work, indonesian, changed, file, was, ""), "a disc patched to Indonesian, this member changed");
        is(NEEDS_ORIGINAL, said(work, english, changed, file, was, ""), "a disc patched to English");
        is(old, said(work, japanese, changed, file, was, ""), "a Japanese disc with another file");
        is(old, said(work, japanese, new byte[file.length], file, was, ""), "a damaged Japanese disc");
        is(old, said(work, null, changed, file, was, ""), "no talk file");
        is(old, said(work, cut, changed, file, was, ""), "a talk file that was cut off");
        is(old, said(work, broken, changed, file, was, ""), "a damaged talk file");
        final String base = said(work, indonesian, changed, file, was, "\"bases\": {\"any\": false, \"tested\": [\"full\"]}, ");
        is("false", String.valueOf(base.equals(NEEDS_ORIGINAL) || base.equals(old) || base.equals("taken")), "a patched disc, but refused for another reason (" + base + ")");
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    /** An ARC of these members, "name=content" each. */
    private static byte[] named(String... members) throws Exception {
        final ArcFile a = new ArcFile();
        a.version = 7;
        for (String m : members) a.insert(a.members.size(), m.split("=")[0], 0xABCD, 2, bytes(m.split("=")[1]));
        return a.toBytes();
    }

    private static String op(String member, String op, String was, String result) throws Exception {
        return "{\"member\": \"" + member + "\", \"type\": \"0000abcd\", \"flags\": 2, \"op\": \"" + op + "\", \"src_size\": " + was.length() + ", \"src_sha1\": \"" + sha1(bytes(was)) + "\""
                + (result == null ? "}" : ", \"dst_size\": " + result.length() + ", \"dst_sha1\": \"" + sha1(bytes(result)) + "\", \"payload\": \"payload/" + member + ".bin\"}");
    }

    private static String way(String has, String result, String payload) throws Exception {
        return "{" + (has == null ? "" : "\"src_sha1\": \"" + sha1(bytes(has)) + "\", \"src_size\": " + has.length() + ", ")
                + "\"dst_sha1\": \"" + sha1(bytes(result)) + "\", \"payload\": \"" + payload + "\"}";
    }

    private static final ModLayer.Files[] ON = new ModLayer.Files[2];  // the disc, the in-app patch

    /** What the mod with this discs.json (null: none) makes of FILE on ON: its members, or why it was refused. */
    private static String ways(File work, String discs, String... more) throws Exception {
        final String json = "{\"format\": \"sb3umod\", \"format_version\": 3, \"game\": \"S3HJ08\", \"id\": \"test-mod\", \"name\": \"Test\", \"version\": \"1.0\", \"author\": \"test\", "
                + "\"files\": [{\"path\": \"" + FILE + "\", \"kind\": \"arc\", \"orig_size\": 1, \"members\": [" + op("b", "replace", "b original", "b result") + ", "
                + op("c", "replace", "c original", "c result") + ", " + op("d", "replace", "d original", "d result") + ", " + op("e", "remove", "e original", null) + ", "
                + op("f", "remove", "f original", null) + "]}]}";
        final File pkg = new File(work, "ways.sb3umod");
        final List<String> entries = new java.util.ArrayList<>(Arrays.asList("mod.json", json, "payload/b.bin", "b result", "payload/c.bin", "c result", "payload/d.bin", "d result"));
        if (discs != null) entries.addAll(Arrays.asList("discs.json", discs));
        entries.addAll(Arrays.asList(more));
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(pkg.toPath()))) {
            for (int i = 0; i < entries.size(); i += 2) {
                z.putNextEntry(new java.util.zip.ZipEntry(entries.get(i)));
                z.write(bytes(entries.get(i + 1)));
            }
        }
        final ModLayer.Mod mod;
        try (ModPackage p = ModPackage.open(pkg)) {
            mod = new ModLayer.Mod(p.manifest.id, p.manifest.version, "0", pkg, p.manifest);
        }
        clean();
        final ModLayer.Result r = ModLayer.build(layers, ON[0], ON[1], Arrays.asList(mod), ON[1] == null ? "jp" : "full@1", "1.0.9", null, null, null, null);
        if (!r.refused.isEmpty()) return r.refused.get("test-mod");
        final StringBuilder s = new StringBuilder(ModLayer.hex(java.security.MessageDigest.getInstance("SHA-1").digest(Files.readAllBytes(new File(layers, r.key + "/sb3umods/rom/player/pl016/pl016.arc").toPath()))).substring(0, 8));
        for (ArcFile.Member m : ArcFile.parse(Files.readAllBytes(new File(layers, r.key + "/sb3umods/rom/player/pl016/pl016.arc").toPath())).members) s.append(", ").append(new String(m.content(), StandardCharsets.UTF_8));
        return s.toString();
    }

    /** discs.json: the same file on a translated disc as on the Japanese one with that translation as an in-app patch. */
    private static void translatedDisc(File work) throws Exception {
        final byte[] japanese = talk("H hu m ok the d a t b ".repeat(20)), indonesian = talk("Aku  yang menang KAU jangan ".repeat(60));
        final byte[] original = named("a=a original", "b=b original", "c=c original", "d=d original", "e=e original", "f=f original");
        // The translation changed b and e, took c and f away, and has d as the mod makes it.
        final byte[] translated = named("a=a original", "b=b Indonesian", "d=d result", "e=e Indonesian");
        final String order = ", \"order\": {\"" + FILE + "\": [\"a:0000abcd\", \"b:0000abcd\", \"c:0000abcd\", \"d:0000abcd\", \"e:0000abcd\", \"f:0000abcd\"]}}";
        final String b = way("b Indonesian", "b result", "payload/b.bin"), c = way(null, "c result", "payload/c.bin");
        final String e = "{\"src_sha1\": \"" + sha1(bytes("e Indonesian")) + "\", \"src_size\": 12, \"orig_sha1\": \"" + sha1(bytes("e original")) + "\"}";
        final String good = "{\"format\": 1, \"ways\": [" + b + ", " + c + ", " + e + "]" + order;
        ON[0] = path -> path.equals(TALK) ? japanese : path.equals(FILE) ? original : null;
        ON[1] = path -> path.equals(TALK) ? indonesian : path.equals(FILE) ? translated : null;
        final String patched = ways(work, null), damaged = "The mod package is damaged. (";
        is("a original, b result, c result, d result", patched.substring(10), "the Japanese disc and an in-app patch");
        is(patched, ways(work, "no JSON at all"), "what isn't needed isn't read");
        ON[1] = null;
        is("a original, b result, c result, d result", ways(work, good).substring(10), "the Japanese disc alone");
        ON[0] = path -> path.equals(TALK) ? indonesian : path.equals(FILE) ? translated : null;
        is(patched, ways(work, good), "a translated disc: the same file, byte for byte");
        is("a original, b result, d result, c result", ways(work, "{\"format\": 1, \"ways\": [" + b + ", " + c + ", " + e + "]}").substring(10), "without the order a member goes last");
        is(NEEDS_ORIGINAL, ways(work, null), "no discs.json");
        is(NEEDS_ORIGINAL, ways(work, good.replace("\"format\": 1", "\"format\": 2")), "discs.json of a later tool");
        is(NEEDS_ORIGINAL, ways(work, "{\"format\": 1, \"ways\": [" + b + ", " + c + "]" + order), "one change without a way: the whole mod stays off");
        is(damaged + "mod.json: discs.json: Not", ways(work, "Not JSON").replaceAll("(discs.json: ).*", "$1Not"), "discs.json that is no JSON");
        is(damaged + "mod.json: discs.json: way)", ways(work, good.replace(sha1(bytes("b result")), sha1(bytes("else")))), "a way to something the mod doesn't make");
        is(damaged + "mod.json: discs.json: payload)", ways(work, good.replace("payload/b.bin", "discs/b.bin")), "a way whose file is missing");
        is(damaged + "mod.json: discs.json: payload)", ways(work, good.replace("payload/b.bin", "mod.json")), "a way to another entry");
        is(damaged + "mod.json: discs.json: a way twice)", ways(work, good.replace("[" + b, "[" + b + ", " + b)), "a way twice");
        is(damaged + "mod.json: discs.json: order)", ways(work, good.replace("{\"" + FILE, "{\"nativeWii/rom/else.arc")), "the order of another file");
        is(damaged + "rom/player/pl016/pl016.arc)", ways(work, good.replace("payload/b.bin", "discs/b.bin"), "discs/b.bin", "b damaged"), "a way that makes something else");
        is(damaged + "rom/player/pl016/pl016.arc)", ways(work, good.replace("payload/b.bin", "discs/b.vcdiff"), "discs/b.vcdiff", "no VCDIFF"), "a damaged difference");
        is(damaged + "mod.json: discs.json: ways)", ways(work, "{\"format\": 1, \"ways\": [" + "1,".repeat(20_000) + "1]}"), "too many ways");
        is(damaged + "mod.json: discs.json: order)", ways(work, "{\"format\": 1, \"order\": {\"" + FILE + "\": [" + "\"a:1\",".repeat(200_000) + "\"a:1\"]}}"), "too many names");
        is(damaged + "too large)", ways(work, "{\"format\": 1}" + " ".repeat(5 << 20)).replace("size)", "too large)"), "discs.json of 5 MB");
        final byte[] others = named("a=a original", "b=b of somebody else", "d=d result", "e=e Indonesian");
        ON[0] = path -> path.equals(TALK) ? indonesian : path.equals(FILE) ? others : null;
        is(NEEDS_ORIGINAL, ways(work, good), "somebody else's translated disc");
    }

    private static final String ENEMY = "nativeWii/rom/enemy/m038.arc", BARE = "\"payload\": \"payload/x.bin\"";

    /** An add of `content` as member `name`, its bytes from `source` ("payload": ..., or "copy": ...). */
    private static String add(String name, String content, String source) throws Exception {
        return "{\"member\": \"" + name + "\", \"type\": \"0000abcd\", \"flags\": 2, \"op\": \"add\", \"dst_size\": " + content.length() + ", \"dst_sha1\": \""
                + sha1(bytes(content)) + "\", " + source + "}";
    }

    private static String copy(String path, String member) {
        return "\"copy\": {\"path\": \"" + path + "\", \"member\": \"" + member + "\", \"type\": \"0000abcd\"}";
    }

    private static final List<String> READ = new ArrayList<>();  // what the last build read of those two on the disc

    /** What a mod of this format with these members for FILE (its x: payload/x.bin) makes of it on ON, or why it was refused. */
    private static String pieces(File work, int format, String... members) throws Exception {
        final String json = "{\"format\": \"sb3umod\", \"format_version\": " + format + ", \"game\": \"S3HJ08\", \"id\": \"test-mod\", \"name\": \"Test\", \"version\": \"1.0\", \"author\": \"test\", "
                + "\"files\": [{\"path\": \"" + FILE + "\", \"kind\": \"arc\", \"orig_size\": 1, \"members\": [" + String.join(", ", members) + "]}]}";
        return pieces(work, json);
    }

    private static String pieces(File work, String json) throws Exception {
        final File pkg = new File(work, "pieces.sb3umod");
        try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(Files.newOutputStream(pkg.toPath()))) {
            z.putNextEntry(new java.util.zip.ZipEntry("mod.json"));
            z.write(bytes(json));
            z.putNextEntry(new java.util.zip.ZipEntry("payload/x.bin"));
            z.write(bytes("the piece"));
        }
        final ModLayer.Mod mod;
        try (ModPackage p = ModPackage.open(pkg)) {
            mod = new ModLayer.Mod(p.manifest.id, p.manifest.version, "0", pkg, p.manifest);
        } catch (java.io.IOException e) {
            return "not opened: " + e.getMessage();
        }
        clean();
        READ.clear();
        final ModLayer.Files disc = path -> {
            if (path.equals(FILE) || path.equals(ENEMY)) READ.add(path.substring(path.lastIndexOf('/') + 1));
            return ON[0].read(path);
        };
        final ModLayer.Result r = ModLayer.build(layers, disc, ON[1], Arrays.asList(mod), ON[1] == null ? "jp" : "full@1", "1.0.9", null, null, null, null);
        final File made = new File(layers, r.key + "/sb3umods/rom/player/pl016/pl016.arc");
        final String[] left = layers.list();
        if (left == null || left.length != 1) return "left behind: " + Arrays.toString(left);
        if (!r.refused.isEmpty()) return (made.exists() || !r.files.isEmpty() ? "HALF INSTALLED: " : "") + r.refused.get("test-mod");
        final byte[] file = Files.readAllBytes(made.toPath());
        final StringBuilder s = new StringBuilder(sha1(file).substring(0, 8));
        for (ArcFile.Member m : ArcFile.parse(file).members) s.append(", ").append(new String(m.content(), StandardCharsets.UTF_8));
        return s.toString();
    }

    /** `copy`: a piece of the game named in the package and taken from the player's disc (docs/sb3umod-spec.md). */
    private static void discPieces(File work) throws Exception {
        final byte[] japanese = talk("H hu m ok the d a t b ".repeat(20)), indonesian = talk("Aku  yang menang KAU jangan ".repeat(60));
        final byte[] file = named("a=a original", "own=the piece"), enemy = named("z=z", "far=the piece", "b=another"), translated = named("a=a Indonesian", "own=its piece");
        final java.util.function.BiFunction<byte[], byte[], ModLayer.Files> disc = (t, e) -> path -> path.equals(TALK) ? t : path.equals(FILE) ? file : path.equals(ENEMY) ? e : null;
        ON[0] = disc.apply(japanese, enemy);
        ON[1] = null;
        final String carried = pieces(work, 3, add("x", "the piece", BARE)), far = add("x", "the piece", copy(ENEMY, "far"));
        is("a original, the piece, the piece", carried.substring(10), "a piece in the package");
        is(carried, pieces(work, 5, add("x", "the piece", BARE)), "the same in the newest format");
        is(carried, pieces(work, 5, far), "taken from another file of the disc: the same file, byte for byte");
        is("[pl016.arc, m038.arc]", READ.toString(), "what was read for it");
        is(carried, pieces(work, 5, add("x", "the piece", copy(FILE, "own"))), "taken from the file itself");
        is("[pl016.arc]", READ.toString(), "which was open already");
        final String more = pieces(work, 5, far, add("y", "another", copy(ENEMY, "b")), add("v", "the piece", copy(FILE, "own")), add("w", "z", copy(ENEMY, "z")));
        is("a original, the piece, the piece, another, the piece, z", more.substring(10), "four pieces");
        is("[pl016.arc, m038.arc]", READ.toString(), "each file read once");
        ON[1] = path -> path.equals(TALK) ? indonesian : path.equals(FILE) ? translated : path.equals(ENEMY) ? named0("far=not this one") : null;
        final String over = pieces(work, 3, add("x", "the piece", BARE));
        is("a Indonesian, its piece, the piece", over.substring(10), "over a patch that changed all of them");
        is(over, pieces(work, 5, far), "the piece is the disc's, not the patch's");
        is(over, pieces(work, 5, add("x", "the piece", copy(FILE, "own"))), "also from the file itself");
        ON[1] = null;
        ON[0] = disc.apply(indonesian, enemy);
        is(carried, pieces(work, 5, far), "a translated disc that left the piece alone");

        final String not = "Your game's rom/enemy/m038.arc isn't the original disc's, so the mod can't be put on it.";
        final byte[] cut = Arrays.copyOf(enemy, enemy.length - 9), broken = enemy.clone(), many = enemy.clone(), other = named("z=z", "far=the pleco", "b=another");
        for (int i = 8 + 3 * ArcFile.ENTRY_SIZE; i < broken.length; ++i) broken[i] ^= 0x55;
        many[6] = 0x7F;
        ON[0] = disc.apply(indonesian, other);
        is(NEEDS_ORIGINAL, pieces(work, 5, far), "a translated disc that changed it");
        final Object[][] wrong = {{other, "another content of the same size"}, {named("z=z", "far=the piece and more"), "another size"}, {named("z=z", "b=another"), "no such member"},
                {null, "no such file"}, {new byte[0], "an empty file"}, {new byte[enemy.length], "a file of zeros"}, {cut, "a file that was cut off"}, {broken, "damaged contents"},
                {many, "a damaged table"}};
        for (Object[] w : wrong) {
            ON[0] = disc.apply(japanese, (byte[]) w[0]);
            is(not, pieces(work, 5, far), (String) w[1]);
            is(not, pieces(work, 5, op("a", "remove", "a original", null), far), w[1] + ", after a change that fits");
        }
        ON[0] = disc.apply(japanese, enemy);
        is(not, pieces(work, 5, add("x", "the pleco", copy(ENEMY, "far"))), "a wrong checksum in the package");
        is(not, pieces(work, 5, add("x", "the piece", copy(ENEMY, "Far"))), "another spelling of the member");
        is(not, pieces(work, 5, add("x", "the piece", copy(ENEMY, "far").replace("0000abcd", "0000abce"))), "another type");

        final String damaged = "not opened: The mod package is damaged. (mod.json: ";
        for (String path : new String[] {"../" + ENEMY, "nativeWii/../../secret.arc", "nativeWii/rom/../../../secret.arc", "/" + ENEMY, "nativeWii/./rom/enemy/m038.arc",
                "nativeWii\\\\..\\\\secret.arc", "nativeWii//rom/enemy/m038.arc", "C:/" + ENEMY, "nativeWii/c:/x.arc", "rom/enemy/m038.arc", "nativeWii/", "",
                "nativeWii/roster/azai/azai/ui.arc"}) {
            is(damaged + "copy)", pieces(work, 5, add("x", "the piece", copy(path, "far"))), "from the path " + path);
        }
        is(damaged + "copy)", pieces(work, 5, add("x", "the piece", copy(ENEMY, ""))), "a member without a name");
        for (int n : new int[] {64, 300, 1_000_000}) is(damaged + "copy)", pieces(work, 5, add("x", "the piece", copy(ENEMY, "f".repeat(n)))), "a name of " + n + " letters");
        is(not, pieces(work, 5, add("x", "the piece", copy(ENEMY, "f".repeat(63)))), "one of 63, the most an ARC has");
        is(damaged + "copy)", pieces(work, 5, add("x", "the piece", copy(ENEMY, "\u6d45\u4e95"))), "a name no ARC can have");
        is(damaged + "copy)", pieces(work, 5, add("x", "the piece", copy(ENEMY, "far").replace("0000abcd", "abcd"))), "a type that is none");
        is(damaged + "copy)", pieces(work, 5, add("x", "the piece", "\"copy\": \"" + ENEMY + "\"")), "a copy that is only a path");
        is(damaged + "copy)", pieces(work, 5, add("x", "the piece", copy(ENEMY, "far") + ", " + BARE)), "a copy and a payload");
        is(damaged + "copy)", pieces(work, 5, op("a", "replace", "a original", "the piece").replace("\"payload\": \"payload/a.bin\"", copy(ENEMY, "far"))), "a replace with a copy");
        is(damaged + "copy)", pieces(work, 5, op("a", "remove", "a original", null).replace("}", ", " + copy(ENEMY, "far") + "}")), "a remove with a copy");
        is(damaged + "format_version)", pieces(work, 4, far), "a copy in format 4");
        is(damaged + "payload)", pieces(work, 5, add("x", "the piece", "\"flags\": 2")), "neither a payload nor a copy");
        final String whole = "{\"format\": \"sb3umod\", \"format_version\": 5, \"game\": \"S3HJ08\", \"id\": \"test-mod\", \"name\": \"Test\", \"version\": \"1.0\", \"author\": \"test\", \"files\": [{\"path\": \"nativeWii/rom/new.arc\", \"kind\": \"file\", ";
        is(damaged + "copy)", pieces(work, whole + add("x", "the piece", copy(ENEMY, "far")).substring(1) + "]}"), "a whole file");
        is("not opened: This mod needs a newer SB3Utage.", pieces(work, ModPackage.FORMAT_VERSION + 1, far), "the format after this one");
    }

    private static byte[] named0(String... members) {
        try {
            return named(members);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static void main(String[] args) throws Exception {
        final File work = Files.createTempDirectory("sb3u-layer").toFile();
        layers = new File(work, ".layer");
        final String jp = "jp", full = "full@1.4.0";
        final Map<String, String> from = now("game", "content://a/1", "disc", "100 7", "signed", "all 7c7d");
        final List<ModLayer.Mod> one = Arrays.asList(mod("azai", "0.96", "11112222333")), two = Arrays.asList(mod("azai", "0.96", "11112222333"), mod("red", "1.0", "5555666677"));
        try {
            final ModLayer.Result r = made(jp, two, from, true, 1000_000);
            is(null, ModLayer.changed(r, from), "the same as it was made from");
            is(null, ModLayer.changed(r, now("game", "content://a/1", "disc", "")), "a game file whose size and date can't be told");
            is("the game file changed (size and date 100 7 -> 100 9)", ModLayer.changed(r, now("game", "content://a/1", "disc", "100 9")), "another file under the same name");
            is("the game file was chosen anew", ModLayer.changed(r, now("game", "content://a/2", "disc", "100 7")), "another address");
            is("the rule of signed mods changed (all 7c7d -> test 7c7d)", ModLayer.changed(r, now("game", "content://a/1", "signed", "test 7c7d")), "a test build instead of the released app");
            final ModLayer.Result old = made(full, one, now("game", "content://a/1"), false, 1000_000);
            is(null, ModLayer.changed(old, now("game", "content://a/1", "disc", "100 7")), "a layer from before the game file's date was noted");
            is("the rule of signed mods changed (null -> all 7c7d)", ModLayer.changed(old, now("signed", "all 7c7d")), "a layer from before the signatures");

            clean();
            is("there was none", why(jp, one, from), "no folder at all");
            made(jp, one, from, true, 1000_000);
            is("the mods changed: +red 1.0 55556666", why(jp, two, from), "a mod more");
            is("the patch changed: jp -> full@1.4.0", why(full, one, from), "a patch turned on");
            is("the mods changed: +azai 0.97 99998888 -azai 0.96 11112222", why(jp, Arrays.asList(mod("azai", "0.97", "9999888877")), from), "a new version");
            is("the mods changed: +azai 0.96 99998888 -azai 0.96 11112222", why(jp, Arrays.asList(mod("azai", "0.96", "9999888877")), from), "the same version with other contents");
            is("the patch changed: jp -> full@1.4.0; the mods changed: +red 1.0 55556666", why(full, two, from), "both");
            made(jp, two, from, true, 2000_000);
            is("the mods changed: their order", why(jp, Arrays.asList(two.get(1), two.get(0)), from), "another order, against the newest of two");
            is("the game file changed (size and date 100 7 -> 5 5)", why(jp, two, now("game", "content://a/1", "disc", "5 5", "signed", "all 7c7d")), "there, but of another game file");

            clean();
            made(jp, one, from, false, 1000_000);
            is("the mods changed", why(jp, two, from), "against a layer that didn't note its mods");
            // one of another way of merging has another key for the same mods
            clean();
            final File moved = new File(layers, ModLayer.key(jp, one));
            made(jp, one, from, true, 1000_000);
            if (!moved.renameTo(new File(layers, "0123"))) throw new IllegalStateException("not renamed");
            is("this app merges in another way", why(jp, one, from), "the same mods under another key");

            clean();
            made(jp, one, from, true, 1000_000);
            final File marker = new File(new File(layers, ModLayer.key(jp, one)), ModLayer.MARKER);
            Files.write(marker.toPath(), "{\"key\": ".getBytes(StandardCharsets.UTF_8));
            is("its layer.json can't be read (8 B)", why(jp, one, from), "a list that was cut off");

            // A list over 1 MiB was taken for none, so the layer was made again at every start.
            clean();
            final ModLayer.Result big = new ModLayer.Result();
            big.key = ModLayer.key(jp, one);
            big.base = jp;
            big.extra.putAll(from);
            for (int i = 0; i < 20_000; ++i) big.files.add("nativeWii/roster/azai/azai/rom/jpn/id/msg_m000_pl016_" + i + ".arc");
            final File dir = new File(layers, big.key);
            Files.createDirectories(dir.toPath());
            Files.write(new File(dir, ModLayer.MARKER).toPath(), ModLayer.toJson(big).getBytes(StandardCharsets.UTF_8));
            final ModLayer.Result read = ModLayer.readInfo(dir);
            is("20000", read == null ? null : String.valueOf(read.files.size()), "the files of a list of " + (new File(dir, ModLayer.MARKER).length() >> 10) + " KB");
            is(null, read == null ? "unread" : ModLayer.changed(read, from), "and it is ready");
            is("azai 0.96 11112222, red 1.0 55556666", ModLayer.names(two), "the notes of a list");
            is("", ModLayer.names(new ArrayList<>()), "of none");
            patchedDisc(work);
            translatedDisc(work);
            discPieces(work);
            System.out.println((all - bad) + "/" + all + " ok");
        } finally {
            ModLayer.deleteRecursively(work);
        }
        System.exit(bad == 0 ? 0 : 1);
    }
}
