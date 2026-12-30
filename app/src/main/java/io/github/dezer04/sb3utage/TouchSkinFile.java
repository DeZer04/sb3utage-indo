package io.github.dezer04.sb3utage;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * A touch skin as one file, "its name.sb3uskin.zip": the pictures (a.png, stick_base.png ...) and skin.json with its name, who
 * made it, the app's version and, when the player gives it along, the layout. An ordinary .zip: an older app takes the
 * pictures out of it. What comes in is a stranger's: only known names, few and small enough, every value checked. Pure Java
 * (tools/touch/TouchSkinFileTest.java).
 */
final class TouchSkinFile {
    private TouchSkinFile() {}

    /** Every picture a skin can hold, as TouchControlsView draws them (AppFiles' TouchSkins/README.txt lists them). */
    static final String[] IDS = {"a", "b", "x", "y", "lx", "lb", "l", "zl", "r", "zr", "minus", "plus", "menu", "zoom",
        "lock", "dpad", "dpad_up", "dpad_down", "dpad_left", "dpad_right", "stick_base", "stick_knob",
        "lstick_base", "lstick_knob", "rstick_base", "rstick_knob", "record",
        "ougi_switch", "kai", "page_back", "page_next"};
    static final String PRESSED = "_pressed";
    static final List<String> EXTENSIONS = Arrays.asList("png", "webp", "jpg", "jpeg");
    static final String SUFFIX = ".sb3uskin.zip", INFO = "skin.json";
    static final long MAX_ZIP_BYTES = 30L << 20;
    static final int MAX_ZIP_ENTRIES = 200, MAX_INFO_BYTES = 64 << 10, MAX_NAME = 48;
    private static final String FORMAT = "sb3u-touchskin";
    private static final int VERSION = 1;

    /** What the player can give along with the pictures: TouchLayout's text for each way up, and how the controls look. */
    static final class Layout {
        String landscape = "", portrait = "";
        int opacity = 60;  // percent
        int symbols;       // Button Symbols: 0 Default, 1 PlayStation 3, 2 Xbox
        boolean fixedStick;
    }

    static final class Info {
        String name = "", author = "", app = "";
        Layout layout;  // null: none given along
    }

    // --- skin.json --------------------------------------------------------------------------------

    static String write(Info info) {
        final StringBuilder s = new StringBuilder("{\n  \"format\": \"").append(FORMAT).append("\",\n  \"format_version\": ").append(VERSION)
                .append(",\n  \"name\": ").append(ModPackage.Json.quote(clean(info.name, MAX_NAME)))
                .append(",\n  \"author\": ").append(ModPackage.Json.quote(clean(info.author, MAX_NAME)))
                .append(",\n  \"app\": ").append(ModPackage.Json.quote(clean(info.app, 24)));
        if (info.layout != null) {
            final Layout l = info.layout;
            s.append(",\n  \"layout\": {\n    \"landscape\": ").append(ModPackage.Json.quote(TouchLayout.parse(l.landscape).text()))
                    .append(",\n    \"portrait\": ").append(ModPackage.Json.quote(TouchLayout.parse(l.portrait).text()))
                    .append(",\n    \"opacity\": ").append(l.opacity).append(",\n    \"symbols\": ").append(l.symbols)
                    .append(",\n    \"fixed_stick\": ").append(l.fixedStick).append("\n  }");
        }
        return s.append("\n}\n").toString();
    }

    /** The skin.json, every value checked; null when it isn't one, or one of a newer app. */
    static Info read(byte[] json) {
        if (json == null || json.length > MAX_INFO_BYTES) return null;
        final Object root;
        try {
            root = new ModPackage.Json(new String(json, StandardCharsets.UTF_8)).document();
        } catch (RuntimeException e) {
            return null;
        }
        if (!(root instanceof Map)) return null;
        final Map<?, ?> o = (Map<?, ?>) root;
        if (!FORMAT.equals(o.get("format")) || whole(o.get("format_version"), 1, VERSION, 0) == 0) return null;
        final Info info = new Info();
        info.name = clean(o.get("name"), MAX_NAME);
        info.author = clean(o.get("author"), MAX_NAME);
        info.app = clean(o.get("app"), 24);
        if (o.get("layout") instanceof Map) {
            final Map<?, ?> l = (Map<?, ?>) o.get("layout");
            final Layout layout = info.layout = new Layout();
            layout.landscape = layoutText(l.get("landscape"));
            layout.portrait = layoutText(l.get("portrait"));
            layout.opacity = whole(l.get("opacity"), 0, 100, 60);
            layout.symbols = whole(l.get("symbols"), 0, 2, 0);
            layout.fixedStick = Boolean.TRUE.equals(l.get("fixed_stick"));
        }
        return info;
    }

    /** A stranger's layout as it may be used: the gear stays, and the controls can be seen. Whoever wants otherwise sets it. */
    static Layout usable(Layout given) {
        final Layout out = new Layout();
        out.landscape = TouchLayout.with(given.landscape, "menu", true);
        out.portrait = TouchLayout.with(given.portrait, "menu", true);
        out.opacity = Math.max(20, given.opacity);
        out.symbols = given.symbols;
        out.fixedStick = given.fixedStick;
        return out;
    }

    /** Through TouchLayout: only known controls, places on the screen and sizes within the limits come out. */
    private static String layoutText(Object v) { return v instanceof String ? TouchLayout.parse((String) v).text() : ""; }

    private static int whole(Object v, int least, int most, int otherwise) {
        return v instanceof Long && (Long) v >= least && (Long) v <= most ? (int) (long) (Long) v : otherwise;
    }

    /** One line to show: no control characters, none that turn the text's direction round, at most `most` long. */
    static String clean(Object v, int most) {
        if (!(v instanceof String)) return "";
        final StringBuilder out = new StringBuilder();
        ((String) v).codePoints().filter(c -> !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT
                && Character.getType(c) != Character.SURROGATE && Character.getType(c) != Character.LINE_SEPARATOR
                && Character.getType(c) != Character.PARAGRAPH_SEPARATOR).limit(4L * most).forEach(out::appendCodePoint);
        final String line = out.toString().trim();
        return line.codePointCount(0, line.length()) <= most ? line : line.substring(0, line.offsetByCodePoints(0, most)).trim();
    }

    /** A skin's folder name from its .zip's name: without the type and what a folder name cannot hold. */
    static String skinName(String file) {
        String name = clean(file, 400);
        final int cut = Math.max(name.lastIndexOf('/'), name.lastIndexOf(':'));
        if (cut >= 0) name = name.substring(cut + 1);
        final String lower = name.toLowerCase(Locale.ROOT);
        if (lower.endsWith(SUFFIX)) name = name.substring(0, name.length() - SUFFIX.length());
        else if (lower.endsWith(".zip")) name = name.substring(0, name.length() - 4);
        return folderName(name);
    }

    /** `name` as a folder can be called: no path in it, not hidden, not too long; "Skin" when nothing is left. */
    static String folderName(String name) {
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]+", "_").trim();
        while (name.startsWith(".")) name = name.substring(1).trim();
        name = clean(name, MAX_NAME);
        while (name.endsWith(".")) name = name.substring(0, name.length() - 1).trim();
        return name.isEmpty() ? "Skin" : name;
    }

    // --- the .zip ---------------------------------------------------------------------------------

    /** Where a picture goes, by its checked name ("a.png"). */
    interface Pictures { OutputStream open(String name) throws IOException; }

    /** What unzip found besides the pictures: skin.json as it was (null: none), and how many files were left out. */
    static final class Unzipped {
        byte[] info;
        int ignored;
    }

    /** `name` (a file name without its type, lower case) is one of IDS or an id's _pressed picture. */
    static boolean isPictureName(String name) {
        final String id = name.endsWith(PRESSED) ? name.substring(0, name.length() - PRESSED.length()) : name;
        return Arrays.asList(IDS).contains(id);
    }

    /** The controls' pictures of the .zip in `raw`, within the limits. The IOException's message says what is wrong. */
    static Unzipped unzip(InputStream raw, Pictures pictures) throws IOException {
        final Unzipped found = new Unzipped();
        final byte[] buffer = new byte[1 << 16];
        int entries = 0;
        long total = 0;
        try {
            final ZipInputStream in = new ZipInputStream(new BufferedInputStream(raw));
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (++entries > MAX_ZIP_ENTRIES) {
                    throw new IOException(String.format(Locale.ROOT, ModPackage.t("It has more than %d files: a skin "
                            + "needs one picture per control."), MAX_ZIP_ENTRIES));
                }
                final String name = entry.isDirectory() ? null : fileName(entry.getName());
                final boolean info = INFO.equals(name) && found.info == null;
                final boolean picture = name != null && !info && picture(name);
                if (!entry.isDirectory() && !info && !picture) ++found.ignored;
                final ByteArrayOutputStream text = info ? new ByteArrayOutputStream() : null;
                try (OutputStream out = picture ? pictures.open(name) : null) {
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        total += read;  // every entry counts, pictures or not, so no zip bomb gets through
                        if (total > MAX_ZIP_BYTES) {
                            throw new IOException(ModPackage.t("It is larger than 30 MB unpacked: make the pictures smaller "
                                    + "(512 px is plenty)."));
                        }
                        if (out != null) out.write(buffer, 0, read);
                        if (text != null && text.size() <= MAX_INFO_BYTES) text.write(buffer, 0, read);
                    }
                }
                if (text != null) found.info = text.toByteArray();
            }
        } catch (ZipException | EOFException | IllegalArgumentException e) {
            throw new IOException(ModPackage.t("It is not a .zip file that can be read."));
        }
        if (entries == 0) throw new IOException(ModPackage.t("It is not a .zip file that can be read."));
        return found;
    }

    /**
     * An entry's file name in lower case, at the zip's root or in one folder; else null (left out). Never a path: what is
     * written gets its name from here only when picture() knows it.
     */
    private static String fileName(String entryName) {
        final String[] parts = entryName.replace('\\', '/').split("/", -1);
        if (parts.length > 2) return null;
        for (String part : parts) {
            // Also leaves out "..", hidden files and the ._ copies macOS adds.
            if (part.isEmpty() || part.startsWith(".")) return null;
        }
        if (parts.length == 2 && parts[0].equalsIgnoreCase("__MACOSX")) return null;
        return parts[parts.length - 1].toLowerCase(Locale.ROOT);
    }

    private static boolean picture(String file) {
        final int dot = file.lastIndexOf('.');
        return dot > 0 && EXTENSIONS.contains(file.substring(dot + 1)) && isPictureName(file.substring(0, dot));
    }

    /** The skin as one .zip: skin.json first, then `pictures` ("a.png" -> its bytes). */
    static void zip(OutputStream to, Info info, Map<String, byte[]> pictures) throws IOException {
        final ZipOutputStream out = new ZipOutputStream(to);
        out.putNextEntry(new ZipEntry(INFO));
        out.write(write(info).getBytes(StandardCharsets.UTF_8));
        out.closeEntry();
        for (Map.Entry<String, byte[]> e : pictures.entrySet()) {
            if (!picture(e.getKey())) continue;
            out.putNextEntry(new ZipEntry(e.getKey()));
            out.write(e.getValue());
            out.closeEntry();
        }
        out.finish();
    }
}
