package io.github.dezer04.sb3utage;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** ModSign with keys made for each run and never written: tools/sign/test.sh. */
final class SignTest {
    private static final String RELEASED = "1.0.9", TEST = "1.0.9-rc6";
    private static final String UNSIGNED = "has no signature", CHANGED = "was changed or damaged", OTHER_KEY = "a key this SB3Utage doesn't know";
    private static int bad, all;
    private static File work;

    private static void ok(boolean good, String what) {
        ++all;
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what);
    }

    /** What the app says to the package: "taken", or the message. */
    private static String said(byte[] pkg, String appVersion) {
        try {
            final File f = file("p.sb3umod", pkg);
            final ModPackage.Manifest m;
            try (ModPackage p = ModPackage.open(f)) {
                m = p.manifest;
            }
            ModSign.check(f, m, appVersion);
            return "taken";
        } catch (IOException e) {
            return String.valueOf(e.getMessage());
        }
    }

    /** Whether the app takes it for one of the project's own: then it is taken from the Mod Library only. */
    private static boolean ours(byte[] pkg) throws IOException {
        final File f = file("o.sb3umod", pkg);
        try (ModPackage p = ModPackage.open(f)) {
            return ModSign.ours(p.manifest, f);
        }
    }

    private static void is(String want, byte[] pkg, String appVersion, String what) {
        final String got = said(pkg, appVersion);
        ok(got.contains(want), what + " in " + appVersion + ": " + got);
    }

    private static File file(String name, byte[] bytes) throws IOException {
        final File f = new File(work, name);
        Files.write(f.toPath(), bytes);
        return f;
    }

    private static String sha1(byte[] b) throws Exception { return ModLayer.hex(MessageDigest.getInstance("SHA-1").digest(b)); }

    /** A package: a character with one file of its own, or (`skinOf`) a mod that puts another picture into that character's. */
    private static byte[] zip(String id, String more, String skinOf) throws Exception {
        final ArcFile arc = ArcFile.parse(Base64.getDecoder().decode(ModLayer.SELECT_ARC_B64));
        final byte[] payload = skinOf == null ? arc.toBytes() : ("skin " + id).getBytes(StandardCharsets.UTF_8);
        final String done = "\"op\": \"add\", \"dst_size\": " + payload.length + ", \"dst_sha1\": \"" + sha1(payload) + "\", \"payload\": \"payload/0001.bin\"";
        final String json = "{\"format\": \"sb3umod\", \"format_version\": 3, \"game\": \"S3HJ08\", \"id\": \"" + id + "\", \"name\": \"Test " + id + "\", \"version\": \"1.0\", "
                + "\"author\": \"test\", " + more + (skinOf == null
                ? " \"characters\": [{\"id\": \"azai\", \"base\": 16, \"names\": {\"en\": \"Test\"}}], \"files\": [{\"path\": \"nativeWii/roster/" + id + "/azai/portrait.arc\", \"kind\": \"file\", " + done + "}]}"
                : " \"requires\": [\"" + skinOf + "\"], \"files\": [{\"path\": \"nativeWii/roster/" + skinOf + "/azai/portrait.arc\", \"kind\": \"arc\", \"members\": [{\"member\": \"roster\\\\t\\\\cg\", "
                + "\"type\": \"241f5deb\", \"flags\": 2, " + done + "}]}]}");
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            final byte[] text = json.getBytes(StandardCharsets.UTF_8);
            final ZipEntry manifest = new ZipEntry("mod.json");
            final java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(text);
            manifest.setMethod(ZipEntry.STORED);
            manifest.setSize(text.length);
            manifest.setCrc(crc.getValue());
            z.putNextEntry(manifest);
            z.write(json.getBytes(StandardCharsets.UTF_8));
            z.putNextEntry(new ZipEntry("payload/0001.bin"));
            z.write(payload);
        }
        return b.toByteArray();
    }

    private static byte[] join(byte[] a, byte[] b) {
        final byte[] c = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, c, a.length, b.length);
        return c;
    }

    /** As tools/sign/sign.ps1 does it. */
    private static byte[] sign(byte[] zip, KeyPair key) throws Exception {
        final byte[] what = zip.clone();
        what[what.length - 2] = (byte) ModSign.LENGTH;
        final Signature s = Signature.getInstance("SHA256withECDSAinP1363Format");
        s.initSign(key.getPrivate());
        s.update(what);
        return join(what, ("SB3UMOD-SIGN 1 " + ModSign.signer(key.getPublic().getEncoded()) + " " + ModLayer.hex(s.sign())).getBytes(StandardCharsets.US_ASCII));
    }

    /** The same package with another id everywhere (mod.json isn't packed here, and Java doesn't check a CRC). */
    private static byte[] relabelled(byte[] pkg, String from, String to) {
        return new String(pkg, StandardCharsets.ISO_8859_1).replace(from, to).getBytes(StandardCharsets.ISO_8859_1);
    }

    private static void trust(KeyPair... pairs) {
        final List<String> k = new ArrayList<>();
        for (KeyPair p : pairs) k.add(Base64.getEncoder().encodeToString(p.getPublic().getEncoded()));
        ModSign.keys = k;
    }

    /** The mods of a layer made of these packages: "kept [..] refused {..}". */
    private static String layer(String appVersion, byte[]... packages) throws Exception {
        final List<ModLayer.Mod> mods = new ArrayList<>();
        for (int i = 0; i < packages.length; ++i) {
            final File f = file("layer" + i + ".sb3umod", packages[i]);
            try (ModPackage p = ModPackage.open(f)) {
                mods.add(new ModLayer.Mod(p.manifest.id, p.manifest.version, "0", f, p.manifest));
            }
        }
        final File out = new File(work, "layers");
        ModLayer.deleteRecursively(out);
        final ModLayer.Result r = ModLayer.build(out, path -> null, null, mods, "jp", appVersion, null, null, null, null);
        return "kept " + r.kept + " refused " + new TreeMap<>(r.refused);
    }

    public static void main(String[] args) throws Exception {
        work = Files.createTempDirectory("sb3u-sign").toFile();
        final KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
        g.initialize(new ECGenParameterSpec("secp256r1"));
        final KeyPair ours = g.generateKeyPair(), next = g.generateKeyPair(), theirs = g.generateKeyPair();
        final byte[] azai = zip("azai", "", null), taker = zip("someone", "\"former_ids\": [\"hanbei\"],", null), other = zip("other", "", null);
        final byte[] signed = sign(azai, ours);
        try {
            ModSign.keys = Collections.emptyList();
            for (String v : new String[] {RELEASED, TEST}) {
                is("taken", azai, v, "no key in the app: unsigned");
                is("taken", signed, v, "no key in the app: signed");
            }
            trust(ours);
            is(UNSIGNED, azai, RELEASED, "unsigned");
            is("taken", azai, TEST, "unsigned");
            is(UNSIGNED, taker, RELEASED, "unsigned, a reserved id among former_ids");
            for (String v : new String[] {RELEASED, TEST}) {
                is("taken", signed, v, "signed");
                is("taken", sign(taker, ours), v, "signed, a reserved id among former_ids");
                is(OTHER_KEY, sign(azai, theirs), v, "signed with another key");
                is("taken", other, v, "another mod, unsigned");
                is("taken", sign(other, theirs), v, "another mod, signed with another key");
                is("taken", join(Arrays.copyOf(other, other.length - 2), "\5\0hello".getBytes(StandardCharsets.US_ASCII)), v, "another mod with a comment in its zip");
                is(CHANGED, relabelled(signed, "azai", "azaj"), v, "a signed character under another id");
                is(CHANGED, join(Arrays.copyOf(signed, signed.length - ModSign.LENGTH), Arrays.copyOfRange(sign(taker, ours), sign(taker, ours).length - ModSign.LENGTH, sign(taker, ours).length)),
                        v, "the signature of another package");
                // the name of our key over a signature that another key made
                final byte[] forged = sign(azai, theirs);
                System.arraycopy(signed, signed.length - 128 - 17, forged, forged.length - 128 - 17, 16);
                is(CHANGED, forged, v, "our key's name on another key's signature");
                final byte[] zero = signed.clone();
                Arrays.fill(zero, zero.length - 128, zero.length, (byte) '0');
                is(CHANGED, zero, v, "a signature of zeros");
                int taken = 0;
                String first = "";
                for (int i = 0; i < signed.length; ++i) {
                    final byte[] one = signed.clone();
                    one[i] ^= 1;
                    if (said(one, v).equals("taken")) {
                        ++taken;
                        first += " " + i;
                    }
                }
                ok(taken == 0, "one byte changed, at each of the " + signed.length + " places in " + v + ": " + taken + " taken" + first);
            }
            // characters still to come, one this app has never heard of, and what players make
            for (String id : new String[] {"sakon", "matabei", "hideyoshi", "nohime", "musashi", "masayuki", "yd-masamune"}) {
                final byte[] pkg = zip(id, "", null);
                is(UNSIGNED, pkg, RELEASED, "unsigned, planned: " + id);
                is("taken", sign(pkg, ours), RELEASED, "signed, planned: " + id);
                ok(ours(pkg) && ours(sign(pkg, ours)), id + " is ours, signed or not");
            }
            for (String id : new String[] {"musashi-x4k2", "sakonji", "nohime_2", "sasuke-uchiha-jstars", "kamen-rider-zio-heisei"}) {
                final byte[] pkg = zip(id, "", null);
                is("taken", pkg, RELEASED, "a player's, unsigned: " + id);
                ok(!ours(pkg), id + " is the player's own: it can be installed from a file");
            }
            final byte[] later = zip("somebody-new", "", null);
            ok(!ours(later) && ours(sign(later, ours)), "a character this app has never heard of is ours by its signature");
            ok(!ours(sign(later, theirs)) && !ours(sign(later, next)), "not by the signature of another key");
            is("taken", sign(later, ours), RELEASED, "and it is taken");
            final byte[] cut = sign(later, ours), broken = cut.clone();
            broken[broken.length - 200] ^= 1;
            ok(ours(broken) && said(broken, RELEASED).contains(CHANGED), "changed after it was signed: still ours, and refused");
            ok(!ModSign.marked(file("short", new byte[5])) && !ModSign.marked(new File(work, "none")) && !ModSign.marked(file("text", new byte[5000])), "no package, no file: nobody's");

            trust(next, ours);
            is("taken", signed, RELEASED, "two keys in the app: signed with the older one");
            is("taken", sign(azai, next), RELEASED, "two keys in the app: signed with the newer one");
            trust(ours);

            final byte[] skin = zip("red", "", "azai");
            ok(layer(RELEASED, signed, skin).equals("kept [azai, red] refused {}"), "layer: a signed character with an unsigned skin: " + layer(RELEASED, signed, skin));
            final String none = layer(RELEASED, azai, skin, other);
            ok(none.startsWith("kept [other] refused {azai=Test azai has no signature") && none.contains("red="), "layer: an unsigned character is left out, and its skin: " + none);
            ok(layer(TEST, azai, skin).equals("kept [azai, red] refused {}"), "layer: a test build takes both");
            ok(layer(RELEASED, zip("musashi", "", null)).equals("kept [musashi] refused {}"), "layer: a player's own mod from before its id was reserved still plays");
            System.out.println((all - bad) + "/" + all + " ok");
        } finally {
            ModLayer.deleteRecursively(work);
        }
        System.exit(bad == 0 ? 0 : 1);
    }
}
