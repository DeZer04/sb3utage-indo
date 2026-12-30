package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Settings > Save Data: the game's save (NAND title 00010000/5333484a, "S3HJ") backed up to a .zip
 * the player picks a place for, and imported back from one. Before an import the current save is
 * zipped to SaveBackups (the last few are kept), and a running game is ended so it cannot write over it.
 */
final class SaveData {
    private static final String TAG = "Basara";
    static final int REQUEST_EXPORT = 21;
    static final int REQUEST_IMPORT = 22;

    private static final String TITLE = "NAND/title/00010000/5333484a/data";
    /** The game's save, under data/ (a .zip and a Wii data.bin hold it by SAVE_NAME). */
    private static final String SAVE = "share/save_h.bin";
    private static final String SAVE_NAME = "save_h.bin";
    private static final String BANNER = "banner.bin";
    /** The extra characters' progress, beside the save (runtime utage_roster.cpp); only there once one was played. */
    private static final String ROSTER = "share/roster_h.bin";
    private static final String ROSTER_NAME = "roster_h.bin";
    /**
     * roster_h.bin on its way (runtime roster_side.h): written whole just before the game's save takes its place, renamed
     * just after. It is there for that moment, or when the app was closed in it; then the save it names says whether it counts.
     */
    private static final String ROSTER_NEW = "share/roster_h.bin.new";
    /** Its entry with the print of that save. */
    private static final String SAVE_MARK = "save#";
    /** What a backup holds, under data/. */
    private static final String[] FILES = {SAVE, ROSTER, BANNER};
    /** save_h.bin is always this size: the game creates it whole. */
    private static final int SAVE_SIZE = 81920;
    /** Back Up's file name, before its date. */
    private static final String BACKUP_PREFIX = "sb3utage-save-";
    private static final long MAX_FILE = 8L << 20;
    private static final int KEEP_BACKUPS = 5;

    private SaveData() {}

    /**
     * The save folder in use. The runtime gives a different game folder its own Saves/<key>/NAND
     * (runtime/include/nand_path.h), so the one whose save was written last wins; NAND/ when none has one.
     */
    static File saveDir(Context context) {
        final File data = AppFiles.dataDir(context);
        File best = new File(data, TITLE);
        long newest = new File(best, SAVE).lastModified();
        final File[] keyed = new File(data, "Saves").listFiles(File::isDirectory);
        if (keyed != null) {
            for (File key : keyed) {
                final File dir = new File(key, TITLE);
                final long time = new File(dir, SAVE).lastModified();
                if (time > newest) {
                    newest = time;
                    best = dir;
                }
            }
        }
        return best;
    }

    static boolean hasSave(Context context) {
        return new File(saveDir(context), SAVE).isFile();
    }

    static long lastSaved(Context context) {
        return new File(saveDir(context), SAVE).lastModified();
    }

    /** Automatic backups made before an import: SB3Utage/Saves/Auto, else (no file access) app storage. */
    static File backupDir(Context context) {
        final File saves = AppFiles.homeSub("Saves");
        return saves != null ? new File(saves, "Auto") : new File(AppFiles.dataDir(context), "SaveBackups");
    }

    /** Where Back Up opens and Import looks first: SB3Utage/Saves (null without file access). */
    static File savesDir() {
        return AppFiles.homeSub("Saves");
    }

    /** Import's first folder: Saves when a backup is there, else Download (where a copied .zip lands). */
    static File importStart() {
        final File saves = savesDir();
        final File[] zips = saves == null ? null : saves.listFiles(f -> f.isFile() && isSaveFile(f));
        return zips != null && zips.length > 0 ? saves : FileBrowser.downloads();
    }

    /** What Import lists: a .zip, a bare save_h.bin, or a Wii SD export data.bin (any .bin). */
    static boolean isSaveFile(File file) {
        final String name = file.getName().toLowerCase(Locale.ROOT);
        return name.endsWith(".zip") || name.endsWith(".bin");
    }

    static void startExport(Activity activity) {
        final Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/zip");
        intent.putExtra(Intent.EXTRA_TITLE, BACKUP_PREFIX + stamp() + ".zip");
        startPicker(activity, intent, REQUEST_EXPORT);
    }

    /** A phone without the system's picker: a message instead of a crash. */
    private static void startPicker(Activity activity, Intent intent, int request) {
        try {
            activity.startActivityForResult(intent, request);
        } catch (android.content.ActivityNotFoundException e) {
            android.widget.Toast.makeText(activity, Tr.t("This phone has no file picker."),
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    static void startImport(Activity activity) {
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra("android.content.extra.SHOW_ADVANCED", true);
        startPicker(activity, intent, REQUEST_IMPORT);
    }

    /**
     * The system picker's answer (GameActivity.onActivityResult, Back Up only). `endGame` runs first on an
     * import (the game must not be running while its save is replaced). True when the request was one of these.
     */
    static boolean onResult(Activity activity, int requestCode, int resultCode, Intent data, Runnable endGame) {
        if (requestCode != REQUEST_EXPORT && requestCode != REQUEST_IMPORT) return false;
        if (resultCode != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        run(activity, requestCode == REQUEST_EXPORT, data.getData(), null, endGame, null);
        return true;
    }

    /** Back Up into a folder chosen in the app's FileBrowser: a new dated .zip there. */
    static void exportToFolder(Activity activity, File folder, Runnable done) {
        final File zip = new File(folder, BACKUP_PREFIX + stamp() + ".zip");
        run(activity, true, Uri.fromFile(zip), zip.getPath(), null, done);
    }

    /** Import from a file chosen in the app's FileBrowser. */
    static void importFile(Activity activity, File file, Runnable endGame, Runnable done) {
        run(activity, false, Uri.fromFile(file), null, endGame, done);
    }

    /** The newest automatic backup made before an import, or null. */
    static File latestBackup(Context context) {
        final File[] all = backupDir(context).listFiles((d, name) -> name.startsWith("before-import-"));
        if (all == null || all.length == 0) return null;
        // The same time (storage that keeps whole seconds): by name, the session's save (SESSION_BACKUP) first.
        Arrays.sort(all, (a, b) -> a.lastModified() != b.lastModified()
                ? Long.compare(b.lastModified(), a.lastModified()) : b.getName().compareTo(a.getName()));
        return all[0];
    }

    /** Puts back the save the last import replaced (itself backed up first, like any import). */
    static void undoLastImport(Activity activity, Runnable endGame, Runnable done) {
        final File backup = latestBackup(activity);
        // Both early ends still run `done`: the launcher hides Play until it does.
        if (backup == null) {
            if (done != null) done.run();
            LogShare.errorSheet(activity, Tr.t("Import failed"), Tr.t("Nothing to undo"), null, null, "save").show();
            return;
        }
        // Copied out first: the import's own backup must not count as the newest one being read.
        final File copy = new File(activity.getCacheDir(), "undo-import.zip");
        try (InputStream in = new FileInputStream(backup); OutputStream out = new FileOutputStream(copy)) {
            copy(in, out);
        } catch (IOException e) {
            if (done != null) done.run();
            LogShare.errorSheet(activity, Tr.t("Import failed"), e.getMessage() != null ? e.getMessage() : e.toString(),
                    backup.getPath(), e, "save").show();
            return;
        }
        //noinspection ResultOfMethodCallIgnored
        backup.delete();
        run(activity, false, Uri.fromFile(copy), null, endGame, done);
    }

    /**
     * Settings > Save Data > Start New Save: the save in use is backed up as an import's is (Undo Last Import brings it
     * back), then removed with its banner, and so is the automatic copy, which would otherwise come back at the next
     * start (autoRestore). The game makes a new save when it starts. `endGame` runs first, as for an import.
     */
    static void startOver(Activity activity, Runnable endGame, Runnable done) {
        if (endGame != null) endGame.run();
        new Thread(() -> {
            String error = null;
            Throwable cause = null;
            final File dir = saveDir(activity);
            try {
                Thread.sleep(600);  // let the ended game's process go before its files are removed
                if (!new File(dir, SAVE).isFile() && sessionDir(activity) == null) {
                    throw new IOException(Tr.t("There is no save yet."));
                }
                backUpBeforeImport(activity, dir);
                endSession(activity);
                finishSave(dir);
                for (String path : FILES) {
                    final File file = new File(dir, path);
                    if (file.isFile() && !file.delete()) throw new IOException("cannot delete " + file);
                }
                final File copy = autoCopy();
                if (copy != null && copy.isFile() && !copy.delete()) throw new IOException("cannot delete " + copy);
            } catch (Exception e) {
                Log.e(TAG, "new save failed", e);
                error = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            }
            final String failure = error;
            final Throwable why = cause;
            activity.runOnUiThread(() -> {
                if (done != null) done.run();
                if (failure != null) {
                    LogShare.errorSheet(activity, Tr.t("New save failed"), failure, dir.getPath(), why, "save").show();
                } else {
                    new Sheet(activity, Tr.t("Ready for a new save"), Tr.t("Start the game: it begins from the start, "
                            + "as on a new Wii. Undo Last Import brings the old save back."))
                            .action(Tr.t("OK"), null, true, false, null).show();
                }
            });
        }, "save-data").start();
    }

    /** Export or import on a worker thread, then a sheet with the outcome. `shownPath`: where an export went. */
    private static void run(Activity activity, boolean export, Uri uri, String shownPath, Runnable endGame,
                            Runnable done) {
        if (!export && endGame != null) endGame.run();
        // Undo Last Import goes through the same import, from its cache copy.
        final boolean restore = !export && "undo-import.zip".equals(uri.getLastPathSegment());
        new Thread(() -> {
            String error;
            Throwable cause = null;
            try {
                if (export) {
                    export(activity, uri);
                } else {
                    Thread.sleep(600);  // let the ended game's process go before its files are replaced
                    importFrom(activity, uri, true, restore);
                }
                error = null;
            } catch (Exception e) {
                Log.e(TAG, "save " + (export ? "backup" : "import") + " failed", e);
                error = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            }
            final String failure = error;
            final Throwable why = cause;
            activity.runOnUiThread(() -> {
                final String title = failure == null
                        ? (export ? Tr.t("Save backed up") : restore ? Tr.t("Save restored") : Tr.t("Save imported"))
                        : (export ? Tr.t("Backup failed") : Tr.t("Import failed"));
                final String about = failure != null ? failure
                        : export ? (shownPath != null ? Tr.t("Saved as ") + shownPath + ". " : "")
                                + Tr.t("Keep the .zip somewhere safe. Import it here to bring the save back.")
                        : restore ? Tr.t("The save from before the last import is back. Start the game to play from it.")
                        : Tr.t("Start the game to play from the imported save. The save it replaced can be put "
                                + "back with Undo Last Import.");
                if (done != null) done.run();  // e.g. Settings > Save Data shows the new dates
                // A failed backup or import goes into launcher.log with its trace, and gets Send Log to Telegram.
                if (failure != null) LogShare.errorSheet(activity, title, about, uri.toString(), why, "save").show();
                else new Sheet(activity, title, about).action(Tr.t("OK"), null, true, false, null).show();
            });
        }, "save-data").start();
    }

    private static void export(Context context, Uri uri) throws IOException {
        final File dir = saveDir(context);
        if (!new File(dir, SAVE).isFile()) throw new IOException(Tr.t("There is no save yet."));
        try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
            if (out == null) throw new IOException("cannot write " + uri);
            zipSave(dir, out);
        }
    }

    // --- the automatic copy: Android deletes Android/data with the app, the save with it -----------

    private static final String AUTO_COPY = "latest.zip";

    /** SB3Utage/Saves/Auto/latest.zip, outside the app's storage; null without "All files access". */
    static File autoCopy() {
        final File saves = AppFiles.homeSub("Saves");
        return saves == null ? null : new File(new File(saves, "Auto"), AUTO_COPY);
    }

    /**
     * Copies the save out when it changed since the last copy (two file checks when it did not), so an
     * uninstall or "Clear data" does not take it. Called when the game starts and when it leaves the screen.
     */
    static void autoBackup(Context context) {
        try {
            final File copy = autoCopy();
            if (copy == null) return;
            final File dir = saveDir(context);
            final File save = new File(dir, SAVE);
            if (!save.isFile() || save.length() != SAVE_SIZE) return;
            // The game writes both at a save; the extra characters' file comes first.
            final long newest = Math.max(save.lastModified(), new File(dir, ROSTER).lastModified());
            if (copy.isFile() && copy.lastModified() >= newest) return;
            final File parent = copy.getParentFile();
            if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) return;
            final File tmp = new File(parent, AUTO_COPY + ".tmp");
            try (OutputStream out = new FileOutputStream(tmp)) {
                zipSave(dir, out);
            }
            if (!tmp.renameTo(copy)) {
                //noinspection ResultOfMethodCallIgnored
                copy.delete();
                if (!tmp.renameTo(copy)) throw new IOException("cannot replace " + copy);
            }
        } catch (Exception e) {
            Log.w(TAG, "automatic save copy failed", e);
        }
    }

    /**
     * After a new install or "Clear data" (no save in the app's storage), the automatic copy comes back
     * before the game starts. Returns true when it did.
     */
    static boolean autoRestore(Context context) {
        try {
            if (hasSave(context)) return false;
            final File copy = autoCopy();
            if (copy == null || !copy.isFile()) return false;
            importFrom(context, Uri.fromFile(copy), false, false);
            Log.i(TAG, "save restored from " + copy);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "automatic save restore failed", e);
            return false;
        }
    }

    /** save_h.bin (and roster_h.bin, banner.bin when there) as a .zip at their own names. */
    private static void zipSave(File dir, OutputStream out) throws IOException {
        final byte[][] pair = readPair(dir);
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (String path : FILES) {
                final File file = new File(dir, path);
                final byte[] bytes = path.equals(SAVE) ? pair[0] : path.equals(ROSTER) ? pair[1] : bytesOf(file);
                if (bytes == null) continue;
                zip.putNextEntry(new ZipEntry(file.getName()));
                zip.write(bytes);
                zip.closeEntry();
            }
        }
    }

    /**
     * The save and the extra characters' progress that belongs to it (null when there is none), also while the game writes
     * them (the automatic copy when it leaves the screen) or after it was closed in between: read again until neither the
     * save nor the .new changed meanwhile.
     */
    private static byte[][] readPair(File dir) throws IOException {
        for (int i = 0; ; ++i) {
            final byte[] fresh = bytesOf(new File(dir, ROSTER_NEW)), save = bytesOf(new File(dir, SAVE));
            final byte[] roster = bytesOf(new File(dir, ROSTER));
            if (save != null && Arrays.equals(fresh, bytesOf(new File(dir, ROSTER_NEW))) && Arrays.equals(save, bytesOf(new File(dir, SAVE)))) {
                return new byte[][] {save, fresh != null && belongsTo(fresh, save) ? fresh : roster};
            }
            if (i >= 100) throw new IOException("cannot read " + dir);  // 5 s: a save takes well under one
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
        }
    }

    /** With the game closed: the save it was writing is finished or its leftover removed, as its next start does it. */
    private static void finishSave(File dir) throws IOException {
        final File fresh = new File(dir, ROSTER_NEW), roster = new File(dir, ROSTER);
        final byte[] mine = bytesOf(fresh);
        if (mine == null) return;
        final byte[] save = bytesOf(new File(dir, SAVE));
        final boolean done = save != null && belongsTo(mine, save) ? fresh.renameTo(roster) : fresh.delete();
        if (!done) throw new IOException("cannot replace " + roster);
    }

    /** Whether the side file names this save: FNV-1a, 64 bits, of its bytes (runtime roster_side.h Print). */
    private static boolean belongsTo(byte[] roster, byte[] save) {
        if (!isRoster(roster)) return false;
        long print = 0xCBF29CE484222325L;
        for (byte b : save) print = (print ^ (b & 0xff)) * 0x100000001B3L;
        final int count = be32(roster, 8);
        int at = 12;
        for (int i = 0; i < count; ++i) {
            final int key = (roster[at] & 0xff) << 8 | (roster[at + 1] & 0xff);
            final String name = new String(roster, at + 2, key, java.nio.charset.StandardCharsets.UTF_8);
            at += 2 + key;
            final int size = be32(roster, at);
            at += 4;
            if (name.equals(SAVE_MARK)) {
                return size == 8 && be32(roster, at) == (int) (print >>> 32) && be32(roster, at + 4) == (int) print;
            }
            at += size;
        }
        return false;
    }

    /** A file's bytes, null when it isn't there. */
    private static byte[] bytesOf(File file) throws IOException {
        if (!file.isFile()) return null;
        try (InputStream in = new FileInputStream(file)) {
            return readAll(in);
        } catch (java.io.FileNotFoundException e) {
            if (file.isFile()) throw e;
            return null;  // it took its place just now
        }
    }

    /**
     * A .zip from Back Up (or any .zip with save_h.bin in it), or a bare save_h.bin. The extra characters' progress comes
     * with it when the .zip has it; from an older backup, or a Wii's save, theirs on this phone stays. `asked`: by the
     * player (not autoRestore), so what it replaces is backed up and an unfinished session's save won't come over it.
     * `undo`: the state before an import comes back whole: when no extra character had been played then, the progress
     * that the import brought goes again.
     */
    private static void importFrom(Context context, Uri uri, boolean asked, boolean undo) throws IOException {
        byte[] save = null, banner = null, roster = null;
        try (InputStream raw = context.getContentResolver().openInputStream(uri)) {
            if (raw == null) throw new IOException("cannot read " + uri);
            final byte[] head = new byte[4];
            final java.io.BufferedInputStream in = new java.io.BufferedInputStream(raw);
            in.mark(8);
            final int got = in.read(head);
            in.reset();
            if (got == 4 && head[0] == 'P' && head[1] == 'K' && head[2] == 3 && head[3] == 4) {
                try (ZipInputStream zip = new ZipInputStream(in)) {
                    for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) {
                        final String name = new File(entry.getName()).getName();
                        if (entry.isDirectory()) continue;
                        if (name.equals(SAVE_NAME)) save = readAll(zip);
                        else if (name.equals(BANNER)) banner = readAll(zip);
                        else if (name.equals(ROSTER_NAME)) roster = readAll(zip);
                        else if (name.equalsIgnoreCase("data.bin") && save == null) save = readAll(zip);
                    }
                }
            } else {
                save = readAll(in);
            }
        }
        if (save != null && isWiiDataBin(save)) {
            final byte[][] parts = fromWiiDataBin(save);
            save = parts[0];
            if (parts[1] != null) banner = parts[1];
        }
        if (save == null) throw new IOException(Tr.t("No save_h.bin in this file: pick a backup made here."));
        if (save.length < 1024) throw new IOException(Tr.t("This is not a Sengoku Basara 3 Utage save."));
        // Checked against the game's own size, not the save already here: an earlier import of a wrong
        // file must not keep a real save out.
        if (save.length != SAVE_SIZE) {
            throw new IOException(String.format(Locale.ROOT,
                    Tr.t("This save is %d bytes, the game's is %d: not a save of this game."),
                    save.length, SAVE_SIZE));
        }

        final File dir = saveDir(context);
        if (asked) {
            backUpBeforeImport(context, dir);
            endSession(context);
        }
        finishSave(dir);
        final File saveFile = new File(dir, SAVE);
        final File saveParent = saveFile.getParentFile();
        if (saveParent != null && !saveParent.isDirectory() && !saveParent.mkdirs()) {
            throw new IOException("cannot create " + saveParent);
        }
        write(saveFile, save);
        if (banner != null) write(new File(dir, BANNER), banner);
        final File rosterFile = new File(dir, ROSTER);
        if (roster != null && isRoster(roster)) write(rosterFile, roster);
        else if (roster != null) Log.w(TAG, "the backup's roster_h.bin is damaged: left out");
        else if (undo && rosterFile.isFile() && !rosterFile.delete()) throw new IOException("cannot delete " + rosterFile);
    }

    /**
     * Whether `d` is a whole roster_h.bin (runtime utage_roster.cpp WriteSide): "SB3R", version 1, a count, then per entry
     * a key and its bytes, each with its length, to the end of the file or to the sums behind them (roster_side.h: "SUMS",
     * the count, a number for each entry, then the print of everything before), which have to fit.
     */
    static boolean isRoster(byte[] d) {
        if (d.length < 12 || d[0] != 'S' || d[1] != 'B' || d[2] != '3' || d[3] != 'R' || be32(d, 4) != 1) return false;
        final int count = be32(d, 8);
        int at = 12;
        for (int i = 0; i < count; ++i) {
            if (at + 2 > d.length) return false;
            at += 2 + ((d[at] & 0xff) << 8 | (d[at + 1] & 0xff));
            if (at + 4 > d.length) return false;
            final int size = be32(d, at);
            at += 4;
            if (size < 0 || size > d.length - at) return false;
            at += size;
        }
        if (count < 0) return false;
        if (at == d.length) return true;  // of an app before the sums
        if (d.length - at != 16 + 4L * count || d[at] != 'S' || d[at + 1] != 'U' || d[at + 2] != 'M' || d[at + 3] != 'S' || be32(d, at + 4) != count) return false;
        long print = 0xCBF29CE484222325L;
        for (int i = 0; i < at; ++i) print = (print ^ (d[i] & 0xff)) * 0x100000001B3L;
        return (((long) be32(d, d.length - 8)) << 32 | (be32(d, d.length - 4) & 0xffffffffL)) == print;
    }

    // Wii SD export (Data Management > copy to SD, or Dolphin's Export Wii Save): private/wii/title/S3HJ/data.bin.
    // Layout as Dolphin's Core/WiiSave.cpp: 0xF0C0 encrypted header (title id, banner), 0x80 "Bk" header,
    // then per file a 0x80 header (size, name, IV) and its data encrypted and padded to 0x40, then certificates.
    private static final int DATABIN_HEADER = 0xF0C0;
    private static final byte[] SD_KEY = {(byte) 0xab, 0x01, (byte) 0xb9, (byte) 0xd8, (byte) 0xe1, 0x62, 0x2b, 0x08,
            (byte) 0xaf, (byte) 0xba, (byte) 0xd8, 0x4d, (byte) 0xbf, (byte) 0xc2, (byte) 0xa5, 0x5d};
    private static final byte[] SD_IV = {0x21, 0x67, 0x12, (byte) 0xe6, (byte) 0xaa, 0x1f, 0x68, (byte) 0x9f,
            (byte) 0x95, (byte) 0xc5, (byte) 0xa2, 0x23, 0x24, (byte) 0xdc, 0x6a, (byte) 0x98};
    private static final long TITLE_ID = 0x000100005333484aL;

    private static boolean isWiiDataBin(byte[] bin) {
        return bin.length > DATABIN_HEADER + 0x100 && be32(bin, DATABIN_HEADER + 4) == 0x426b0001;
    }

    /** { save_h.bin, banner.bin or null } out of a Wii data.bin (where it is named share/save_h.bin). */
    private static byte[][] fromWiiDataBin(byte[] bin) throws IOException {
        final byte[] header = aes(bin, 0, DATABIN_HEADER, SD_IV);
        final long title = ((long) be32(header, 0) << 32) | (be32(header, 4) & 0xffffffffL);
        if (title != TITLE_ID) throw new IOException(Tr.t("This is not a Sengoku Basara 3 Utage save."));
        final int bannerSize = be32(header, 8);
        final byte[] banner = bannerSize > 0 && bannerSize <= DATABIN_HEADER - 0x20
                ? Arrays.copyOfRange(header, 0x20, 0x20 + bannerSize) : null;
        final int files = be32(bin, DATABIN_HEADER + 0xc);
        int at = DATABIN_HEADER + 0x80;
        for (int i = 0; i < files && at + 0x80 <= bin.length; ++i) {
            if (be32(bin, at) != 0x03adf17e) break;
            final int size = be32(bin, at + 4);
            final int type = bin[at + 0xa];
            int end = at + 0xb;
            while (end < at + 0x50 && bin[end] != 0) ++end;
            final String name = new String(bin, at + 0xb, end - (at + 0xb), java.nio.charset.StandardCharsets.US_ASCII);
            final byte[] iv = Arrays.copyOfRange(bin, at + 0x50, at + 0x60);
            at += 0x80;
            if (type != 1) continue;  // a directory: no data follows
            final int padded = (size + 0x3f) & ~0x3f;
            if (size < 0 || at + padded > bin.length) break;
            if (name.equals(SAVE) || name.equals(SAVE_NAME)) return new byte[][] {Arrays.copyOf(aes(bin, at, padded, iv), size), banner};
            at += padded;
        }
        throw new IOException(Tr.t("No save_h.bin in this file: pick a backup made here."));
    }

    private static byte[] aes(byte[] src, int off, int len, byte[] iv) throws IOException {
        try {
            final javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/CBC/NoPadding");
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(SD_KEY, "AES"),
                    new javax.crypto.spec.IvParameterSpec(iv));
            return cipher.doFinal(src, off, len);
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("data.bin: " + e.getMessage());
        }
    }

    private static int be32(byte[] b, int off) {
        return ((b[off] & 0xff) << 24) | ((b[off + 1] & 0xff) << 16) | ((b[off + 2] & 0xff) << 8) | (b[off + 3] & 0xff);
    }

    // --- a co-op session whose host closed the game in the middle ------------------------------------

    /** The end of the name of the backup made of such a session's save: after ".zip" in the order of names. */
    private static final String SESSION_BACKUP = "_coop.zip";

    /**
     * Its save, played on a copy (runtime netplay_start.cpp): at its next start the game puts it over the player's own,
     * told by the file .host (RecoverHostSave). The data/ folder it is in, or null.
     */
    private static File sessionDir(Context context) {
        final File nand = new File(AppFiles.dataDir(context), "Netplay/SessionNAND");
        final File dir = new File(nand, TITLE.substring("NAND/".length()));
        return new File(nand, ".host").isFile() && new File(dir, SAVE).length() == SAVE_SIZE ? dir : null;
    }

    /** That session is over: its save does not come back over the one the player chose. Backed up before. */
    private static void endSession(Context context) throws IOException {
        for (String name : new String[] {"SessionNAND/.host", "session.txt"}) {
            final File file = new File(AppFiles.dataDir(context), "Netplay/" + name);
            if (file.isFile() && !file.delete()) throw new IOException("cannot delete " + file);
        }
    }

    /**
     * "before-import-", the date and the time: a second no backup has yet, so that two imports in a row keep both. Those of
     * older versions, named by the minute, come before it in the order of names too.
     */
    private static String backupName(File backups) {
        final SimpleDateFormat form = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
        for (long time = System.currentTimeMillis(); ; time += 1000) {
            final String name = "before-import-" + form.format(new Date(time));
            if (!new File(backups, name + ".zip").exists() && !new File(backups, name + SESSION_BACKUP).exists()) return name;
        }
    }

    /**
     * The save in use, and after it the one of a session closed in the middle: the later of the two, which the game would
     * have gone on from, so Undo Last Import brings that one back.
     */
    private static void backUpBeforeImport(Context context, File dir) throws IOException {
        final File session = sessionDir(context);
        final boolean own = new File(dir, SAVE).isFile();
        if (!own && session == null) return;
        final File backups = backupDir(context);
        if (!backups.isDirectory() && !backups.mkdirs()) throw new IOException("cannot create " + backups);
        final String start = backupName(backups);
        if (own) {
            try (OutputStream out = new FileOutputStream(new File(backups, start + ".zip"))) {
                zipSave(dir, out);
            }
        }
        if (session != null) {
            try (OutputStream out = new FileOutputStream(new File(backups, start + SESSION_BACKUP))) {
                zipSave(session, out);
            }
        }
        final File[] old = backups.listFiles((d, name) -> name.startsWith("before-import-"));
        if (old != null && old.length > KEEP_BACKUPS) {
            Arrays.sort(old, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < old.length - KEEP_BACKUPS; ++i) {
                //noinspection ResultOfMethodCallIgnored
                old[i].delete();
            }
        }
    }

    /** Through a temporary file and a rename, so a failure leaves the old file whole. */
    private static void write(File file, byte[] bytes) throws IOException {
        final File tmp = new File(file.getPath() + ".import.tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.getFD().sync();
        }
        if (!tmp.renameTo(file)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("cannot replace " + file);
        }
    }

    private static byte[] readAll(InputStream in) throws IOException {
        final java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        final byte[] buffer = new byte[64 * 1024];
        long total = 0;
        for (int n; (n = in.read(buffer)) > 0; ) {
            total += n;
            if (total > MAX_FILE) throw new IOException(Tr.t("This file is too large to be a save."));
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[64 * 1024];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(new Date());
    }
}
