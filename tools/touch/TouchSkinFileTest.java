package io.github.dezer04.sb3utage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** A shared touch skin there and back, and what a stranger's file may hold (TouchSkinFile). tools/touch/touch_test.sh */
final class TouchSkinFileTest {
    private static int bad, all;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = want == null ? got == null : want.equals(got);
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + "\n     wanted " + want));
    }

    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    private static byte[] zip(Object... namesAndBytes) throws IOException {
        final ByteArrayOutputStream b = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(b)) {
            for (int i = 0; i < namesAndBytes.length; i += 2) {
                z.putNextEntry(new ZipEntry((String) namesAndBytes[i]));
                z.write((byte[]) namesAndBytes[i + 1]);
            }
        }
        return b.toByteArray();
    }

    /** What unzip takes out of `file`: "names|info|ignored", or the reason it refuses. */
    private static String take(byte[] file) {
        final Map<String, ByteArrayOutputStream> out = new TreeMap<>();
        try {
            final TouchSkinFile.Unzipped u = TouchSkinFile.unzip(new ByteArrayInputStream(file), name -> {
                final ByteArrayOutputStream b = new ByteArrayOutputStream();
                out.put(name, b);
                return b;
            });
            return out.keySet() + "|" + (u.info == null ? "none" : u.info.length > TouchSkinFile.MAX_INFO_BYTES ? "too long" : new String(u.info, StandardCharsets.UTF_8)) + "|" + u.ignored;
        } catch (IOException e) {
            return "refused: " + e.getMessage();
        }
    }

    private static String info(String layout) {
        return "{\"format\":\"sb3u-touchskin\",\"format_version\":1,\"name\":\"N\",\"author\":\"A\",\"app\":\"1.0.9\"" + (layout == null ? "" : ",\"layout\":" + layout) + "}";
    }

    private static String shown(String json) {
        final TouchSkinFile.Info i = TouchSkinFile.read(bytes(json));
        if (i == null) return null;
        final TouchSkinFile.Layout l = i.layout;
        return i.name + "/" + i.author + "/" + i.app + (l == null ? "" : "/" + l.landscape + "/" + l.portrait + "/" + l.opacity + "/" + l.symbols + "/" + l.fixedStick);
    }

    public static void main(String[] args) throws Exception {
        // There and back.
        final TouchSkinFile.Info mine = new TouchSkinFile.Info();
        mine.name = "Merah \"Besar\"";
        mine.author = "Budi 武田";
        mine.app = "1.0.9";
        mine.layout = new TouchSkinFile.Layout();
        mine.layout.landscape = "A=0.9000,0.5000,1.200;off=ZL,menu";
        mine.layout.opacity = 35;
        mine.layout.symbols = 1;
        mine.layout.fixedStick = true;
        final Map<String, byte[]> pictures = new LinkedHashMap<>();
        pictures.put("a.png", new byte[] {1, 2, 3});
        pictures.put("stick_base_pressed.webp", new byte[] {4});
        pictures.put("evil.exe", new byte[] {5});
        final ByteArrayOutputStream file = new ByteArrayOutputStream();
        TouchSkinFile.zip(file, mine, pictures);
        is("[a.png, stick_base_pressed.webp]|" + TouchSkinFile.write(mine) + "|0", take(file.toByteArray()), "shared and taken in again; only known pictures go out");
        is("Merah \"Besar\"/Budi 武田/1.0.9/A=0.9000,0.5000,1.200;off=ZL,menu//35/1/true", shown(TouchSkinFile.write(mine)), "its skin.json");
        // skin.json, a stranger's.
        is("N/A/1.0.9", shown(info(null)), "without a layout");
        is("N/A/1.0.9///60/0/false", shown(info("{}")), "an empty layout: the defaults");
        is("N/A/1.0.9/B=0.5000,0.5000,1.000//60/0/false", shown(info("{\"landscape\":\"A=NaN,0.5,1;B=0.5,0.5,1;C=1,1,1;off=nope\",\"portrait\":5,\"opacity\":101,\"symbols\":-1,\"fixed_stick\":\"yes\"}")), "numbers and kinds that can't be");
        is("N/A/1.0.9///60/0/false", shown(info("{\"opacity\":1e2,\"symbols\":1.5}")), "no whole numbers");
        is("N/A/1.0.9", shown(info("[1,2]")), "a layout that is a list");
        final TouchSkinFile.Layout trap = new TouchSkinFile.Layout();
        trap.landscape = "A=0.5000,0.5000,1.000;off=ZL,menu";
        trap.portrait = "off=menu";
        trap.opacity = 0;
        final TouchSkinFile.Layout safe = TouchSkinFile.usable(trap);
        is("A=0.5000,0.5000,1.000;off=ZL||20", safe.landscape + "|" + safe.portrait + "|" + safe.opacity, "a layout that hides everything: the gear stays, the controls can be seen");
        for (String junk : new String[] {"", "{", "[]", "null", "\"x\"", "{}", "{\"format\":\"sb3umod\",\"format_version\":1}", "{\"format\":\"sb3u-touchskin\"}",
                "{\"format\":\"sb3u-touchskin\",\"format_version\":2}", "{\"format\":\"sb3u-touchskin\",\"format_version\":\"1\"}", "[".repeat(60000)}) {
            is(null, shown(junk), "no skin.json of ours: " + (junk.length() > 60 ? junk.length() + " brackets" : junk));
        }
        is(null, TouchSkinFile.read(new byte[TouchSkinFile.MAX_INFO_BYTES + 1]), "one that is too long");
        is("abc", TouchSkinFile.clean("a\u0000b\u202Ec\n", 48), "no control characters, none that turn the text round");
        is(48, TouchSkinFile.clean("x".repeat(500), 48).length(), "a long name is cut");
        is("", TouchSkinFile.clean(7L, 48), "a name that is a number");
        // The folder's name.
        is("Merah", TouchSkinFile.skinName("Merah.sb3uskin.zip"), "the name of a shared one");
        is("Merah", TouchSkinFile.skinName("primary:Download/Merah.ZIP"), "an ordinary .zip's");
        is("Skin", TouchSkinFile.skinName("....zip"), "nothing left of it");
        for (String evil : new String[] {"../../etc", "..", "a/../b", "..\\x", "C:\\x", ".hidden", "a\u0000b", "/abs", "x/", "con.", "a*?b"}) {
            final String name = TouchSkinFile.folderName(evil);
            is(true, !name.isEmpty() && !name.startsWith(".") && !name.endsWith(".") && name.matches("[^\\\\/:*?\"<>|\\u0000]+") && name.length() <= 48, "a folder's name out of " + evil.replace('\u0000', '0') + ": " + name);
        }
        // The .zip, a stranger's.
        final byte[] x = {1};
        is("[a.png, b_pressed.jpg]|none|0", take(zip("A.PNG", x, "Skin/b_pressed.jpg", x)), "at the root or in one folder, any case");
        is("[]|none|7", take(zip("../a.png", x, "/a.png", x, "..\\a.png", x, "x/y/a.png", x, "__MACOSX/a.png", x, ".a.png", x, "a.png/", new byte[0], "a.png.exe", x)), "no path, nothing hidden, nothing else");
        is("[]|none|3", take(zip("a.svg", x, "z.png", x, "readme.txt", x)), "unknown pictures and types");
        is("[]|{}|1", take(zip("skin.json", bytes("{}"), "s/skin.json", bytes("[]"))), "the first skin.json counts");
        is("[]|too long|0", take(zip("skin.json", new byte[200_000])), "a skin.json that is too long is not kept whole");
        is("refused: It is not a .zip file that can be read.", take(bytes("hello")), "no .zip");
        is("refused: It is not a .zip file that can be read.", take(new byte[0]), "an empty file");
        final byte[] whole = zip("a.png", new byte[5000]);
        is(true, take(Arrays.copyOf(whole, whole.length / 3)).startsWith("refused: "), "one that is cut short");
        final byte[] broken = whole.clone();
        broken[40] ^= 0x55;
        is(true, !take(broken).isEmpty(), "a damaged one ends with an answer");
        final Object[] many = new Object[2 * 201];
        for (int i = 0; i < 201; ++i) {
            many[2 * i] = i + ".txt";
            many[2 * i + 1] = x;
        }
        is("refused: It has more than 200 files: a skin needs one picture per control.", take(zip(many)), "too many files");
        is("refused: It is larger than 30 MB unpacked: make the pictures smaller (512 px is plenty).", take(zip("a.png", new byte[31 << 20])), "a picture that unpacks to 31 MB");
        is("refused: It is larger than 30 MB unpacked: make the pictures smaller (512 px is plenty).", take(zip("junk.bin", new byte[16 << 20], "more.bin", new byte[16 << 20])), "so do files that are left out");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
