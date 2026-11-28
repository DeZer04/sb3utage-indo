package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.OpenableColumns;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Settings > Textures > Import Mod: a texture mod shared as a .zip, picked with the system's file picker
 * and unpacked into Textures/<zip name>/, where it shows in the Mods list, not ticked. The .zip is read
 * as it streams (no copy of it first) into a dot folder the list skips, renamed into place once all of
 * it is out; a .zip holding one folder gives that folder's contents. An entry that would land outside
 * the folder (zip slip), more than MAX_ENTRIES files or MAX_BYTES unpacked stop the import, and what was
 * unpacked so far is deleted.
 */
final class TextureImport {
    private static final String TAG = "Basara";
    static final int REQUEST_IMPORT = 41;  // TouchSkins has 31 and 32
    private static final int MAX_ENTRIES = 100_000;
    /** Unpacked, all files together: packs run to a few hundred MB, a full HD pack to a few GB. */
    private static final long MAX_BYTES = 6L << 30;
    private static final long MAX_FILE = 1L << 30;
    /** Storage left free on the phone. */
    private static final long KEEP_FREE = 256L << 20;
    /** The menu that asked, drawn again once the import is over (a picker's answer comes to the activity). */
    private static Runnable pendingDone;

    private TextureImport() {}

    static void start(Activity activity, Runnable done) {
        pendingDone = done;
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");  // providers name a .zip in several ways: the file itself is checked
        intent.putExtra("android.content.extra.SHOW_ADVANCED", true);  // list the phone's own storage
        try {
            activity.startActivityForResult(intent, REQUEST_IMPORT);
        } catch (android.content.ActivityNotFoundException e) {
            pendingDone = null;
            new Sheet(activity, Tr.t("Import failed"), Tr.t("This phone has no file picker."))
                    .action(Tr.t("OK"), null, true, false, null).show();
        }
    }

    /** The activities' onActivityResult. True when the request was this one. */
    static boolean onResult(Activity activity, int requestCode, int resultCode, Intent data) {
        if (requestCode != REQUEST_IMPORT) return false;
        final Runnable done = pendingDone;
        pendingDone = null;
        if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
            run(activity, data.getData(), done);
        }
        return true;
    }

    /** The unpacking on a worker thread under a progress sheet, then a sheet with the outcome. */
    private static void run(Activity activity, Uri uri, Runnable done) {
        final File root = AppFiles.textureDir();
        if (root == null) {
            new Sheet(activity, Tr.t("Import failed"), Tr.t("Needs \"All files access\" for this app, to read ")
                    + "SB3UtageINDO/Textures.").action(Tr.t("OK"), null, true, false, null).show();
            return;
        }
        String name = null;
        long size = -1;
        try (Cursor c = activity.getContentResolver().query(uri,
                new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                name = c.isNull(0) ? null : c.getString(0);
                size = c.isNull(1) ? -1 : c.getLong(1);
            }
        } catch (RuntimeException e) {
            Log.w(TAG, "no name for " + uri, e);
        }
        final String folder = folderName(name != null ? name : uri.getLastPathSegment());
        final long total = size;

        final ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.GRAB));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.FRAME));
        bar.setIndeterminateTintList(ColorStateList.valueOf(Ui.GRAB));
        bar.setMax(1000);
        bar.setIndeterminate(total <= 0);
        final TextView label = Ui.text(activity, Tr.t("Unpacking…"), 13, Ui.MUTED);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(bar, Ui.matchWidth(Ui.dp(activity, 4)));
        box.addView(label, Ui.matchWidth(Ui.dp(activity, 6)));
        final AtomicBoolean cancel = new AtomicBoolean();
        final Sheet sheet = new Sheet(activity, Tr.t("Importing a texture mod"), folder).view(box).cancelable(false);
        sheet.actionStay(Tr.t("Cancel"), false, button -> {
            cancel.set(true);
            button.setText(Tr.t("Stopping…"));
        });
        sheet.show();

        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            final int[] counts = new int[2];  // files, textures the game can match
            File target = null;
            String failure = null;
            try {
                target = unpack(activity, uri, root, folder, cancel, counts, (read, files, bytes) -> main.post(() -> {
                    if (total > 0) bar.setProgress((int) Math.min(1000, read * 1000 / total));
                    label.setText(String.format(Locale.ROOT, Tr.t("%d files, %d MB"), files, bytes >> 20));
                }));
            } catch (Exception e) {
                Log.e(TAG, "texture mod import failed", e);
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final File imported = target;
            final String error = failure;
            main.post(() -> {
                sheet.dismiss();
                TexturePacks.recount();
                if (done != null && !activity.isFinishing()) done.run();
                if (activity.isFinishing()) return;
                if (imported == null) {
                    new Sheet(activity, cancel.get() ? Tr.t("Import cancelled") : Tr.t("Import failed"),
                            cancel.get() ? Tr.t("Nothing was kept.") : error)
                            .action(Tr.t("OK"), null, true, false, null).show();
                    return;
                }
                final Sheet result = new Sheet(activity, Tr.t("Mod imported"), imported.getName());
                result.paragraph(String.format(Locale.ROOT, Tr.t("%d files, %d of them textures the game can "
                        + "match. It is in the Mods list, not ticked: tick it to use it (in the game, then press "
                        + "Reload Textures)."), counts[0], counts[1]));
                if (counts[1] == 0) {
                    result.warning(Tr.t("No texture names found"), Tr.t("No file in it is named the way the game "
                            + "matches textures (tex1_…png or .dds). It may hold another .zip, or be made for "
                            + "another game."));
                }
                result.action(Tr.t("OK"), null, true, false, null).show();
            });
        }, "texture-import").start();
    }

    interface Progress { void update(long read, int files, long bytes); }

    /** Bytes read so far from the .zip itself (its size is what the progress bar runs to). */
    private static final class Counting extends FilterInputStream {
        long count;

        Counting(InputStream in) { super(in); }

        @Override
        public int read() throws IOException {
            final int b = super.read();
            if (b >= 0) ++count;
            return b;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            final int n = super.read(buffer, offset, length);
            if (n > 0) count += n;
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            final long skipped = super.skip(n);
            count += skipped;
            return skipped;
        }
    }

    private static File unpack(Activity activity, Uri uri, File root, String folder, AtomicBoolean cancel,
                               int[] counts, Progress progress) throws IOException {
        final File temp = new File(root, ".import-" + System.currentTimeMillis());
        if (!temp.mkdirs()) throw new IOException(Tr.t("Could not make a folder in ") + root.getPath());
        final String inside = temp.getCanonicalPath() + File.separator;
        try {
            final InputStream raw = activity.getContentResolver().openInputStream(uri);
            if (raw == null) throw new IOException(Tr.t("The file could not be opened."));
            final Counting counted = new Counting(new BufferedInputStream(raw, 1 << 16));
            int entries = 0;
            long bytes = 0;
            long lastShown = 0;
            try (ZipInputStream zip = new ZipInputStream(counted)) {
                final byte[] buffer = new byte[1 << 16];
                for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                    if (cancel.get()) throw new IOException(Tr.t("Cancelled."));
                    final String name = entry.getName().replace('\\', '/');
                    if (skipped(name)) continue;
                    if (++entries > MAX_ENTRIES) {
                        throw new IOException(String.format(Locale.ROOT, Tr.t("More than %d files in the .zip."),
                                MAX_ENTRIES));
                    }
                    final File out = new File(temp, name);
                    if (!(out.getCanonicalPath() + (entry.isDirectory() ? File.separator : "")).startsWith(inside)) {
                        throw new IOException(Tr.t("The .zip has a file that would land outside its folder: ") + name);
                    }
                    if (entry.isDirectory()) {
                        //noinspection ResultOfMethodCallIgnored
                        out.mkdirs();
                        continue;
                    }
                    final File parent = out.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
                        throw new IOException(Tr.t("Could not make a folder in ") + root.getPath());
                    }
                    long fileBytes = 0;
                    try (OutputStream os = new FileOutputStream(out)) {
                        for (int n; (n = zip.read(buffer)) > 0; ) {
                            fileBytes += n;
                            bytes += n;
                            if (fileBytes > MAX_FILE || bytes > MAX_BYTES) {
                                throw new IOException(Tr.t("The .zip unpacks to more than a texture mod can be."));
                            }
                            os.write(buffer, 0, n);
                            final long now = SystemClock.uptimeMillis();
                            if (now - lastShown > 150) {
                                lastShown = now;
                                progress.update(counted.count, counts[0], bytes);
                                if (cancel.get()) throw new IOException(Tr.t("Cancelled."));
                            }
                        }
                    }
                    ++counts[0];
                    if (TexturePacks.isTextureName(out.getName())) ++counts[1];
                    if ((counts[0] & 63) == 0 && root.getUsableSpace() < KEEP_FREE) {
                        throw new IOException(Tr.t("The phone's storage is almost full."));
                    }
                }
            }
            if (counts[0] == 0) throw new IOException(Tr.t("The file is empty or not a .zip."));
            progress.update(counted.count, counts[0], bytes);
            // One folder at the top (My Mod/...): its contents are the mod.
            File content = temp;
            final File[] top = temp.listFiles();
            if (top != null && top.length == 1 && top[0].isDirectory()) content = top[0];
            File target = new File(root, folder);
            for (int i = 2; target.exists(); ++i) target = new File(root, folder + " (" + i + ")");
            if (!content.renameTo(target)) throw new IOException(Tr.t("Could not make a folder in ") + root.getPath());
            return target;
        } finally {
            AppFiles.deleteRecursively(temp);  // all of it after a failure, the empty shell after a move
        }
    }

    /** What a .zip made on a Mac or Windows carries besides the mod. */
    private static boolean skipped(String name) {
        final String lower = name.toLowerCase(Locale.ROOT);
        final String file = lower.substring(lower.lastIndexOf('/', lower.length() - 2) + 1);
        return name.isEmpty() || lower.startsWith("__macosx/") || file.equals(".ds_store") || file.equals("thumbs.db");
    }

    /** The mod's folder: the .zip's name without .zip, safe on shared storage, never Dump or hidden. */
    static String folderName(String fileName) {
        String name = fileName == null ? "" : fileName;
        name = name.substring(name.lastIndexOf('/') + 1);
        if (name.toLowerCase(Locale.ROOT).endsWith(".zip")) name = name.substring(0, name.length() - 4);
        name = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        while (name.startsWith(".")) name = name.substring(1);
        if (name.length() > 80) name = name.substring(0, 80).trim();
        if (name.isEmpty()) name = "Mod";
        if (name.equalsIgnoreCase("Dump")) name = "Dump mod";
        return name;
    }
}
