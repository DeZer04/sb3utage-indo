package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Touch skins: the player's own pictures for the touch controls. Each skin is a folder in
 * SB3Utage/TouchSkins (AppFiles.touchSkinDir) with one PNG, WebP or JPG per control named by its id
 * (IDS), and <id>_pressed for its look while held. A control without a picture keeps its vector icon
 * (TouchIcons), so a skin can change just the stick. Settings > Controls > Button Skin picks one
 * (AppSettings.touchSkin) or imports a .zip; the layout editor's Change image puts single pictures in
 * the Custom skin. TouchControlsView decodes the skin in use (load) and draws it.
 */
final class TouchSkins {
    private TouchSkins() {}

    private static final String TAG = "Basara";

    static final String[] IDS = TouchSkinFile.IDS;
    /** The skin that Change image makes, for the player's own pictures. */
    static final String CUSTOM = "Custom";
    /** A picture's longest side in memory, px: larger ones are shrunk to it as they load. */
    static final int MAX_SIDE = 512;
    /** A picture that says it is longer than this isn't opened: no control needs it, and reading it takes for ever. */
    private static final int MAX_FILE_SIDE = 8192;
    private static final String PRESSED = TouchSkinFile.PRESSED;
    private static final List<String> EXTENSIONS = TouchSkinFile.EXTENSIONS;
    private static final int REQUEST_ZIP = 31, REQUEST_IMAGE = 32;

    /**
     * The skin folder called `name`, or null for "" (the built-in look). Nothing is read here (it runs on
     * every settings change): a missing folder, or no file access, loads as a skin without pictures.
     */
    static File dir(String name) {
        if (name == null || name.isEmpty()) return null;
        return new File(new File(android.os.Environment.getExternalStorageDirectory(), AppFiles.HOME),
                "TouchSkins/" + name);
    }

    /** The skins in TouchSkins, by name (empty without file access). */
    static List<String> names() {
        final File root = AppFiles.touchSkinDir();
        final File[] dirs = root == null ? null : root.listFiles(f -> f.isDirectory() && !f.getName().startsWith("."));
        final List<String> names = new ArrayList<>();
        if (dirs != null) for (File d : dirs) names.add(d.getName());
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    /** The pictures in `dir`: id or id_pressed (lower case) -> its file, a .png before a .webp or .jpg. */
    static Map<String, File> pictures(File dir) {
        final Map<String, File> found = new TreeMap<>();
        final File[] files = dir == null ? null : dir.listFiles(File::isFile);
        if (files == null) return found;
        final Map<String, Integer> ranks = new HashMap<>();
        for (File f : files) {
            final String file = f.getName().toLowerCase(Locale.ROOT);
            final int dot = file.lastIndexOf('.');
            if (dot <= 0) continue;
            final String name = file.substring(0, dot);
            final int rank = EXTENSIONS.indexOf(file.substring(dot + 1));
            if (rank < 0 || !TouchSkinFile.isPictureName(name)) continue;
            final Integer had = ranks.get(name);
            if (had != null && had <= rank) continue;
            ranks.put(name, rank);
            found.put(name, f);
        }
        return found;
    }

    /** How many of IDS have a picture (held or not) in `pictures`. */
    static int covered(Map<String, File> pictures) {
        int n = 0;
        for (String id : IDS) if (pictures.containsKey(id) || pictures.containsKey(id + PRESSED)) ++n;
        return n;
    }

    // --- decoding ----------------------------------------------------------------------------------

    /** The side to decode a control `size` px across at: never under 16 px, nor over MAX_SIDE. */
    static int side(int size) {
        return Math.max(16, Math.min(MAX_SIDE, size));
    }

    /** A picture decoded at `had` px still looks right at `want`: not much bigger (blurry), nor far smaller (memory). */
    static boolean near(int want, int had) {
        return want <= had * 1.25f && want >= had * 0.6f;
    }

    /** A picture decoded at `side` px on its longest side (or smaller), or null when it cannot be read (logged). */
    static Bitmap decode(File file, int side) {
        try {
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), bounds);
            final BitmapFactory.Options options = sampled(bounds, side);
            if (options == null) {
                Log.w(TAG, "touch skin: not a picture the app can read, left out: " + file);
                return null;
            }
            return fit(BitmapFactory.decodeFile(file.getPath(), options), side, file.getPath());
        } catch (OutOfMemoryError | RuntimeException e) {
            Log.w(TAG, "touch skin: could not decode " + file + ", left out", e);
            return null;
        }
    }

    /** A picture from the system's picker at MAX_SIDE px at most, or null when it cannot be read (logged). */
    private static Bitmap decode(Context context, Uri uri) {
        try {
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, bounds);
            }
            final BitmapFactory.Options options = sampled(bounds, MAX_SIDE);
            if (options == null) {
                Log.w(TAG, "touch skin: not a picture the app can read: " + uri);
                return null;
            }
            try (InputStream in = context.getContentResolver().openInputStream(uri)) {
                return fit(BitmapFactory.decodeStream(in, null, options), MAX_SIDE, uri.toString());
            }
        } catch (IOException | OutOfMemoryError | RuntimeException e) {
            Log.w(TAG, "touch skin: could not read " + uri, e);
            return null;
        }
    }

    /**
     * Options that halve a picture of `bounds` as often as it stays at least `side` px long (inSampleSize,
     * so a large file never comes into memory whole), or null when it has no size: not a picture.
     */
    private static BitmapFactory.Options sampled(BitmapFactory.Options bounds, int side) {
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0 || Math.max(bounds.outWidth, bounds.outHeight) > MAX_FILE_SIDE) return null;
        final int longest = Math.max(bounds.outWidth, bounds.outHeight);
        final BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        while (longest / (options.inSampleSize * 2) >= side) options.inSampleSize *= 2;
        return options;
    }

    /** `bitmap` scaled down to `side` px on its longest side when it is longer; null (logged) stays null. */
    private static Bitmap fit(Bitmap bitmap, int side, String what) {
        if (bitmap == null) {
            Log.w(TAG, "touch skin: could not decode " + what + ", left out");
            return null;
        }
        final int longest = Math.max(bitmap.getWidth(), bitmap.getHeight());
        if (longest <= side) return bitmap;
        final float k = (float) side / longest;
        final Bitmap scaled = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * k)),
                Math.max(1, Math.round(bitmap.getHeight() * k)), true);
        if (scaled != bitmap) bitmap.recycle();
        return scaled;
    }

    /** One skin's pictures, decoded for its controls' sizes on screen; TouchControlsView draws them. */
    static final class Skin {
        static final Skin EMPTY = new Skin("", Collections.emptyMap(), Collections.emptyMap(), Collections.emptyMap());

        /** The folder as it was read (signature): a skin whose files did not change is not decoded again. */
        final String signature;
        /** id -> the side its pictures were decoded at. */
        final Map<String, Integer> sides;
        private final Map<String, Bitmap> normal, held;  // id -> its picture, and its _pressed one

        private Skin(String signature, Map<String, Bitmap> normal, Map<String, Bitmap> held, Map<String, Integer> sides) {
            this.signature = signature;
            this.normal = normal;
            this.held = held;
            this.sides = sides;
        }

        /** The picture for `id`, or null. */
        Bitmap get(String id) { return normal.get(id); }

        /** The _pressed picture for `id`, or null. */
        Bitmap pressed(String id) { return held.get(id); }

        /** A picture for `id`, held or not. */
        boolean has(String id) { return normal.containsKey(id) || held.containsKey(id); }

        /** Every picture was decoded near the size `sizes` (id -> px on screen) asks for now. */
        boolean fits(Map<String, Integer> sizes) {
            for (Map.Entry<String, Integer> e : sides.entrySet()) {
                final Integer size = sizes.get(e.getKey());
                if (size == null || !near(side(size), e.getValue())) return false;
            }
            return true;
        }

        /** Lets go of the pictures (a new skin took its place). */
        void recycle() {
            for (Bitmap b : normal.values()) b.recycle();
            for (Bitmap b : held.values()) b.recycle();
        }
    }

    /** `dir`'s pictures as a string that changes when one is added, removed or replaced. */
    static String signature(File dir) {
        final StringBuilder out = new StringBuilder(dir.getPath());
        for (File f : pictures(dir).values()) {
            out.append('|').append(f.getName()).append(':').append(f.length()).append(':').append(f.lastModified());
        }
        return out.toString();
    }

    /**
     * Decodes every picture of `dir` for `sizes` (id -> its control's size on screen, px), each once, at
     * about that size. Off the UI thread. A picture that cannot be read is left out (its control keeps its
     * vector icon) with a line in the log.
     */
    static Skin load(File dir, String signature, Map<String, Integer> sizes) {
        final Map<String, Bitmap> normal = new HashMap<>(), held = new HashMap<>();
        final Map<String, Integer> sides = new HashMap<>();
        for (Map.Entry<String, File> e : pictures(dir).entrySet()) {
            final String name = e.getKey();
            final boolean pressed = name.endsWith(PRESSED);
            final String id = pressed ? name.substring(0, name.length() - PRESSED.length()) : name;
            final Integer size = sizes.get(id);
            final int side = size != null ? side(size) : MAX_SIDE;
            final Bitmap bitmap = decode(e.getValue(), side);
            if (bitmap == null) continue;
            (pressed ? held : normal).put(id, bitmap);
            sides.put(id, side);
        }
        Log.i(TAG, "touch skin " + dir.getName() + ": " + (normal.size() + held.size()) + " pictures");
        return new Skin(signature, normal, held, sides);
    }

    // --- the layout editor's pictures ----------------------------------------------------------------

    /** The pictures of a layout editor control (TouchLayout.KEYS): one, or a stick's or the D-pad's parts. */
    static String[] parts(String key) {
        switch (key) {
            case "lstick": return new String[] {"lstick_base", "lstick_knob"};
            case "rstick": return new String[] {"rstick_base", "rstick_knob"};
            case "pad": return new String[] {"dpad", "dpad_up", "dpad_down", "dpad_left", "dpad_right"};
            case "rec": return new String[] {"record"};
            default: return new String[] {key.toLowerCase(Locale.ROOT)};
        }
    }

    /** The picture both sticks share for one stick's part ("stick_base" for "lstick_base"), else null. */
    static String shared(String id) {
        if (id.equals("lstick_base") || id.equals("rstick_base")) return "stick_base";
        if (id.equals("lstick_knob") || id.equals("rstick_knob")) return "stick_knob";
        return null;
    }

    /** A part's name in the editor's chooser (parts with more than one). */
    static String partName(String id) {
        if (id.equals("stick_base")) return Tr.t("Stick base (both sticks)");
        if (id.equals("stick_knob")) return Tr.t("Stick knob (both sticks)");
        if (id.endsWith("_base")) return Tr.t("Stick base");
        if (id.endsWith("_knob")) return Tr.t("Stick knob");
        switch (id) {
            case "dpad": return Tr.t("Whole D-pad");
            case "dpad_up": return Tr.t("Up");
            case "dpad_down": return Tr.t("Down");
            case "dpad_left": return Tr.t("Left");
            case "dpad_right": return Tr.t("Right");
            default: return id;
        }
    }

    /**
     * The Custom skin's folder. While it has no pictures yet, it starts as a copy of the skin in use
     * (`from`), so changing one picture keeps the others the player sees now; once it has some, it is
     * the player's own and is never overwritten.
     */
    private static File customDir(String from) throws IOException {
        final File root = AppFiles.touchSkinDir();
        if (root == null) throw new IOException(noAccess());
        final File custom = new File(root, CUSTOM);
        if (!custom.isDirectory() && !custom.mkdirs()) throw new IOException(Tr.t("Could not make the skin's folder."));
        final File source = CUSTOM.equals(from) ? null : dir(from);
        if (source != null && pictures(custom).isEmpty()) {
            for (File f : pictures(source).values()) {
                try (InputStream in = new FileInputStream(f);
                     OutputStream out = new FileOutputStream(new File(custom, f.getName().toLowerCase(Locale.ROOT)))) {
                    AppFiles.copy(in, out);
                }
            }
        }
        return custom;
    }

    /** Change image: the picture at `uri` becomes Custom/<id>.png, MAX_SIDE px at most. */
    static void setCustomPicture(Context context, String from, String id, Uri uri) throws IOException {
        final Bitmap bitmap = decode(context, uri);
        if (bitmap == null) throw new IOException(Tr.t("That is not a picture the app can read (PNG, WebP or JPG)."));
        final File custom;
        final File temp;
        try {
            custom = customDir(from);
            temp = new File(custom, id + ".png.tmp");
            try (OutputStream out = new FileOutputStream(temp)) {
                if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) throw new IOException(Tr.t("Could not save the picture."));
            }
        } finally {
            bitmap.recycle();
        }
        // The control's old pictures go, its held one too: that one went with the old picture.
        removePictures(custom, id);
        if (!temp.renameTo(new File(custom, id + ".png"))) {
            //noinspection ResultOfMethodCallIgnored
            temp.delete();
            throw new IOException(Tr.t("Could not save the picture."));
        }
    }

    /** Deletes `id`'s pictures (held one included) from `dir`, whatever their case and type. */
    private static void removePictures(File dir, String id) {
        final File[] files = dir.listFiles(File::isFile);
        if (files == null) return;
        for (File f : files) {
            final String file = f.getName().toLowerCase(Locale.ROOT);
            final int dot = file.lastIndexOf('.');
            if (dot <= 0 || !EXTENSIONS.contains(file.substring(dot + 1))) continue;
            final String name = file.substring(0, dot);
            //noinspection ResultOfMethodCallIgnored
            if (name.equals(id) || name.equals(id + PRESSED)) f.delete();
        }
    }

    /** Reset image, off the UI thread: the pictures of `ids` leave the Custom skin, which is then in use. */
    static void resetPictures(Activity activity, String[] ids, Runnable changed) {
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            final AppSettings settings = new AppSettings(app);
            String problem = null;
            try {
                final File custom = customDir(settings.touchSkin());
                for (String id : ids) removePictures(custom, id);
                settings.setTouchSkin(CUSTOM);
            } catch (IOException e) {
                Log.w(TAG, "touch skin: reset image: " + e.getMessage());
                problem = e.getMessage();
            }
            final String why = problem;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                if (why != null) Toast.makeText(activity, why, Toast.LENGTH_LONG).show();
                changed.run();
            });
        }, "touch-skin").start();
    }

    private static String noAccess() {
        return Tr.t("Needs \"All files access\" for this app, to write ") + AppFiles.HOME + "/TouchSkins.";
    }

    // --- the system's file picker --------------------------------------------------------------------

    /** Button Skin > Import: the system's picker for a .zip; onResult hands it to TouchSkinSheet. */
    static void pickZip(Activity activity) {
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        // Some file managers give a .zip its older Windows type, or none.
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"application/zip", "application/x-zip-compressed", "application/octet-stream"});
        start(activity, intent, REQUEST_ZIP);
    }

    /** The control the next REQUEST_IMAGE result is for (the game's process outlives the picker). */
    private static String pendingId;

    /** Change image: the system's picker for a picture of `id`; onResult copies it into Custom. */
    static void pickImage(Activity activity, String id) {
        pendingId = id;
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        start(activity, intent, REQUEST_IMAGE);
    }

    private static void start(Activity activity, Intent intent, int request) {
        try {
            activity.startActivityForResult(intent, request);
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(activity, Tr.t("This phone has no file picker."), Toast.LENGTH_LONG).show();
        }
    }

    /**
     * The activities' onActivityResult: a picked .zip goes to TouchSkinSheet, which asks and puts it in use; a picked picture
     * is copied into Custom off the UI thread, then `changed` runs (the overlay and an open menu follow it). True when the
     * request was one of these.
     */
    static boolean onResult(Activity activity, int requestCode, int resultCode, Intent data, Runnable changed) {
        if (requestCode != REQUEST_ZIP && requestCode != REQUEST_IMAGE) return false;
        final String id = pendingId;
        pendingId = null;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        final Uri uri = data.getData();
        if (requestCode == REQUEST_ZIP) {
            TouchSkinSheet.received(activity, uri, changed);
            return true;
        }
        if (id == null) return true;
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            final AppSettings settings = new AppSettings(app);
            String problem = null;
            try {
                setCustomPicture(app, settings.touchSkin(), id, uri);
                settings.setTouchSkin(CUSTOM);
            } catch (IOException e) {
                Log.w(TAG, "touch skin: " + e.getMessage());
                problem = e.getMessage();
            }
            final String why = problem;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                changed.run();
                if (why != null) {
                    new Sheet(activity, Tr.t("Image not changed"), why).action(Tr.t("OK"), null, true, false, null).show();
                } else {
                    Toast.makeText(activity, Tr.t("Image changed (Custom skin)."), Toast.LENGTH_SHORT).show();
                }
            });
        }, "touch-skin").start();
        return true;
    }

    // --- importing a .zip ----------------------------------------------------------------------------

    /** A skin taken out of its .zip into a folder of its own, not in use yet: TouchSkinSheet asks first. */
    static final class Received {
        final File dir;
        final String name, author;
        final int covered, unreadable, ignored;
        final TouchSkinFile.Layout layout;  // null: it brings none

        Received(File dir, String name, String author, int covered, int unreadable, int ignored, TouchSkinFile.Layout layout) {
            this.dir = dir;
            this.name = name;
            this.author = author;
            this.covered = covered;
            this.unreadable = unreadable;
            this.ignored = ignored;
            this.layout = layout;
        }
    }

    /**
     * Takes the skin out of the .zip at `uri` (TouchSkinFile.unzip: only the controls' pictures, within the limits), each
     * picture's size looked at. The IOException's message says what is wrong with the file. Off the UI thread.
     */
    static Received receive(Context context, Uri uri) throws IOException {
        final File root = AppFiles.touchSkinDir();
        if (root == null) throw new IOException(noAccess());
        if (!"content".equals(uri.getScheme())) throw new IOException(Tr.t("The file could not be opened."));
        // A folder of its own each time: one may still be asked about while the next comes in. Old ones were never answered.
        final File[] left = root.listFiles(f -> f.getName().startsWith(".importing") && System.currentTimeMillis() - f.lastModified() > 3600_000L);
        if (left != null) for (File f : left) AppFiles.deleteRecursively(f);
        final File temp = new File(root, ".importing" + System.nanoTime());
        if (!temp.mkdirs()) throw new IOException(Tr.t("Could not make the skin's folder."));
        boolean kept = false;
        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException(Tr.t("The file could not be opened."));
            final String inside = temp.getCanonicalPath() + File.separator;
            final TouchSkinFile.Unzipped found = TouchSkinFile.unzip(raw, name -> {
                final File file = new File(temp, name);
                // Zip slip: the name comes from the known ones, never the entry's path, and must stay inside the folder.
                if (!file.getCanonicalPath().startsWith(inside)) throw new IOException(Tr.t("It has a file that points outside its folder."));
                return new FileOutputStream(file);
            });
            int unreadable = 0;
            for (File f : pictures(temp).values()) {
                final BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(f.getPath(), bounds);
                if (sampled(bounds, MAX_SIDE) != null) continue;
                Log.w(TAG, "touch skin: not a picture the app can read, left out: " + f.getName());
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                ++unreadable;
            }
            final TouchSkinFile.Info info = TouchSkinFile.read(found.info);
            final int covered = covered(pictures(temp));
            if (covered == 0 && (info == null || info.layout == null)) {
                throw new IOException(Tr.t("It has no pictures named for the controls (a.png, stick_base.png …): "
                        + "the names are in README.txt in ") + AppFiles.HOME + "/TouchSkins.");
            }
            final String name = info != null && !info.name.isEmpty() ? TouchSkinFile.folderName(info.name)
                    : TouchSkinFile.skinName(displayName(context, uri));
            kept = true;
            return new Received(temp, name, info != null ? info.author : "", covered, unreadable, found.ignored,
                    info != null ? info.layout : null);
        } catch (SecurityException e) {
            throw new IOException(Tr.t("The file could not be opened."));  // the app that sent it took it back
        } finally {
            if (!kept) AppFiles.deleteRecursively(temp);
        }
    }

    /** The skin called `name` whatever its case (the phone's storage makes no difference), or null. */
    static String existing(String name) {
        for (String n : names()) if (n.equalsIgnoreCase(name)) return n;
        return null;
    }

    /** "Name 2", "Name 3" ...: the first that no skin has. */
    static String freeName(String name) {
        for (int i = 2; ; ++i) {
            final String next = (name.length() > TouchSkinFile.MAX_NAME - 4 ? name.substring(0, TouchSkinFile.MAX_NAME - 4).trim() : name) + " " + i;
            if (existing(next) == null) return next;
        }
    }

    /** The received skin becomes TouchSkins/<name>, in place of one that has the name. */
    static void keep(Received skin, String name) throws IOException {
        final File root = AppFiles.touchSkinDir();
        if (root == null) throw new IOException(noAccess());
        // The old one goes last: whatever fails, one of the two is there.
        final String had = existing(name);
        final File old = had == null ? null : new File(root, had), aside = new File(root, ".replaced");
        AppFiles.deleteRecursively(aside);
        if (old != null && !old.renameTo(aside)) throw new IOException(Tr.t("Could not make the skin's folder."));
        if (!skin.dir.renameTo(new File(root, name))) {
            //noinspection ResultOfMethodCallIgnored
            if (old != null) aside.renameTo(old);
            throw new IOException(Tr.t("Could not make the skin's folder."));
        }
        AppFiles.deleteRecursively(aside);
        Log.i(TAG, "touch skin imported: " + name + " (" + skin.covered + " controls)");
    }

    static void drop(Received skin) { AppFiles.deleteRecursively(skin.dir); }

    // --- sharing -------------------------------------------------------------------------------------

    /**
     * The skin `name` ("": the built-in look, whose icons are not files: only the layout goes) as a .zip in `dir`. The
     * pictures are written anew, MAX_SIDE at most, so nothing but the picture itself goes out (a photo's place, its camera).
     */
    static File export(String name, TouchSkinFile.Info info, File dir) throws IOException {
        final Map<String, byte[]> pictures = new TreeMap<>();
        for (Map.Entry<String, File> e : pictures(dir(name)).entrySet()) {
            final Bitmap bitmap = decode(e.getValue(), MAX_SIDE);
            if (bitmap == null) continue;
            final java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            final boolean written = bitmap.compress(Bitmap.CompressFormat.PNG, 100, png);
            bitmap.recycle();
            if (written) pictures.put(e.getKey() + ".png", png.toByteArray());
        }
        if (pictures.isEmpty() && info.layout == null) throw new IOException(Tr.t("This skin has no pictures to share."));
        final String base = TouchSkinFile.folderName(info.name);
        File file = new File(dir, base + TouchSkinFile.SUFFIX);
        for (int i = 2; file.exists(); ++i) file = new File(dir, base + " " + i + TouchSkinFile.SUFFIX);
        final File temp = new File(dir, ".skin.tmp");
        try (OutputStream out = new java.io.BufferedOutputStream(new FileOutputStream(temp))) {
            TouchSkinFile.zip(out, info, pictures);
        }
        if (!temp.renameTo(file)) throw new IOException(Tr.t("Could not save the file."));
        return file;
    }

    /** Up to `most` of the skin's pictures, small, for the list: the ones players know first. Off the UI thread. */
    static List<Bitmap> preview(String name, int most, int side) {
        final Map<String, File> all = pictures(dir(name));
        final List<Bitmap> out = new ArrayList<>();
        final List<String> order = new ArrayList<>(Arrays.asList("a", "stick_base", "lstick_base", "l", "dpad", "y", "zr"));
        for (String id : all.keySet()) if (!order.contains(id) && !id.endsWith(PRESSED)) order.add(id);
        for (String id : order) {
            if (out.size() >= most) break;
            final Bitmap b = all.containsKey(id) ? decode(all.get(id), side) : null;
            if (b != null) out.add(b);
        }
        return out;
    }

    /** The picked file's name, as its app shows it ("" when it gives none). */
    private static String displayName(Context context, Uri uri) {
        try (Cursor c = context.getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) return c.getString(0);
        } catch (RuntimeException ignored) {
            // a provider without names: the URI's own
        }
        final String last = uri.getLastPathSegment();
        return last != null ? last : "";
    }
}
