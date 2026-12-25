package io.github.dezer04.sb3utage;

import android.app.Activity;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Comparator;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/** The save's ways through Import, Undo Last Import and Start New Save, with a session closed in the middle: tools/savedata/test.sh. */
final class SaveDataTest {
    private static final String DATA = "title/00010000/5333484a/data/";
    private static int bad, all;
    private static File root;
    private static final Activity phone = new Activity();

    private static void ok(boolean good, String what) {
        ++all;
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what);
    }

    private static File own(String name) { return new File(root, "data/NAND/" + DATA + name); }
    private static File session(String name) { return new File(root, "data/Netplay/SessionNAND/" + DATA + name); }
    private static File host() { return new File(root, "data/Netplay/SessionNAND/.host"); }

    /** A save of the game's size, all of one letter. */
    private static byte[] save(char letter) {
        final byte[] b = new byte[81920];
        Arrays.fill(b, (byte) letter);
        return b;
    }
    /** roster_h.bin with one entry named by the letter. */
    private static byte[] roster(char letter) { return new byte[] {'S', 'B', '3', 'R', 0, 0, 0, 1, 0, 0, 0, 1, 0, 1, (byte) letter, 0, 0, 0, 0}; }

    /** The same with the print of the save it belongs to, as the game writes it beside the old one (roster_h.bin.new). */
    private static byte[] rosterOf(char letter, byte[] save) {
        long h = 0xCBF29CE484222325L;
        for (byte b : save) h = (h ^ (b & 0xff)) * 0x100000001B3L;
        final java.nio.ByteBuffer d = java.nio.ByteBuffer.allocate(19 + 2 + 5 + 4 + 8);
        d.put(roster(letter)).putInt(8, 2);
        return withSums(d.putShort((short) 5).put(new byte[] {'s', 'a', 'v', 'e', '#'}).putInt(8).putLong(h).array(), 2);
    }

    /** The sums the game writes behind the entries (runtime roster_side.h Whole); the app looks at the last one only. */
    private static byte[] withSums(byte[] d, int count) {
        long h = 0xCBF29CE484222325L;
        for (byte b : d) h = (h ^ (b & 0xff)) * 0x100000001B3L;
        final java.nio.ByteBuffer all = java.nio.ByteBuffer.allocate(d.length + 16 + 4 * count);
        return all.put(d).put(new byte[] {'S', 'U', 'M', 'S'}).putInt(count).putLong(all.capacity() - 8, h).array();
    }

    private static void sums() {
        final byte[] old = roster('O'), whole = withSums(old, 1);
        ok(SaveData.isRoster(old), "a side file without sums (an app before them)");
        ok(SaveData.isRoster(whole), "one with sums");
        int missed = 0;
        for (int i = 0; i < whole.length; ++i) {
            if (i >= old.length + 8 && i < whole.length - 8) continue;  // (the entries' own sums: the game's business)
            final byte[] hurt = whole.clone();
            hurt[i] ^= 0x10;
            if (SaveData.isRoster(hurt)) ++missed;
        }
        ok(missed == 0, "a byte changed anywhere is seen (" + missed + " missed)");
        int cut = 0;
        for (int n = 0; n < whole.length; ++n) if (n != old.length && SaveData.isRoster(java.util.Arrays.copyOf(whole, n))) ++cut;
        ok(cut == 0, "cut off anywhere is seen (" + cut + " missed)");
    }

    private static void put(File f, byte[] b) throws IOException {
        Files.createDirectories(f.getParentFile().toPath());
        Files.write(f.toPath(), b);
    }
    /** The letter of a save, '-' for none. */
    private static char at(File f) throws IOException { return f.isFile() ? (char) Files.readAllBytes(f.toPath())[0] : '-'; }
    private static char rosterAt(File f) throws IOException { return f.isFile() ? (char) Files.readAllBytes(f.toPath())[14] : '-'; }

    /** What a backup holds: the letters of the save and of the extra characters' file. */
    private static String inside(File zip) throws IOException {
        try (ZipFile z = new ZipFile(zip)) {
            final ZipEntry r = z.getEntry("roster_h.bin");
            return "" + (char) z.getInputStream(z.getEntry("save_h.bin")).read() + (r == null ? '-' : (char) z.getInputStream(r).readAllBytes()[14]);
        }
    }
    /** As Android's rename: Windows refuses while a reader has the file open, so once more then. */
    private static void replace(File from, File to) throws Exception {
        while (true) {
            try {
                Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (java.nio.file.FileSystemException e) {
                Thread.sleep(1);
            }
        }
    }
    private static void write(File f, byte[] b) throws Exception {
        while (true) {
            try {
                put(f, b);
                return;
            } catch (java.nio.file.FileSystemException e) {
                Thread.sleep(1);
            }
        }
    }
    private static File fresh() { return own("share/roster_h.bin.new"); }
    private static File onlyBackup() { return SaveData.latestBackup(phone); }

    private static File zip(char letter) throws IOException {
        final File f = new File(root, "import-" + letter + ".zip");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(f.toPath()))) {
            z.putNextEntry(new ZipEntry("save_h.bin")); z.write(save(letter)); z.closeEntry();
            z.putNextEntry(new ZipEntry("roster_h.bin")); z.write(roster(letter)); z.closeEntry();
        }
        return f;
    }

    /** A bare save_h.bin. */
    private static File plain(char letter) throws IOException {
        final File f = new File(root, "import-" + letter + ".bin");
        Files.write(f.toPath(), save(letter));
        return f;
    }

    private static void clear() throws IOException {
        if (root != null) {
            try (Stream<Path> s = Files.walk(root.toPath())) { s.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        }
        root = Files.createTempDirectory("savedata").toFile();
        AppFiles.data = new File(root, "data");
        AppFiles.home = new File(root, "SB3Utage");
        AppFiles.cache = new File(root, "cache");
        Files.createDirectories(AppFiles.cache.toPath());
    }

    /** Own save O; with `closed`, a session hosted with it was closed in the middle, its save is S. */
    private static void scene(boolean closed) throws IOException {
        clear();
        put(own("share/save_h.bin"), save('O'));
        put(own("share/roster_h.bin"), roster('O'));
        put(session("share/save_h.bin"), save('S'));  // stays on the disk after every session
        put(session("share/roster_h.bin"), roster('S'));
        if (closed) put(host(), new byte[] {'1', '\n'});
    }

    /** What the game does when it starts without a session (netplay_start.cpp RecoverHostSave, BringHome). */
    private static void gameStarts() throws IOException {
        SaveData.autoRestore(phone);
        SaveData.autoBackup(phone);
        if (!host().isFile()) return;
        for (String f : new String[] {"share/save_h.bin", "share/roster_h.bin"}) {
            if (!session(f).isFile()) continue;
            Files.createDirectories(own(f).getParentFile().toPath());
            Files.copy(session(f).toPath(), own(f).toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        Files.delete(host().toPath());
    }

    private interface Step { void run(Runnable endGame, Runnable done); }
    /** Runs one of the launcher's actions and waits for its message: the title. */
    private static String act(Step step) throws InterruptedException {
        synchronized (Sheet.class) {
            Sheet.last = null;
            LogShare.lastError = null;
            step.run(() -> {}, () -> {});
            while (Sheet.last == null) Sheet.class.wait(5000);
            return Sheet.last;
        }
    }
    private static String take(File zip) throws InterruptedException { return act((e, d) -> SaveData.importFile(phone, zip, e, d)); }
    private static String undo() throws InterruptedException { return act((e, d) -> SaveData.undoLastImport(phone, e, d)); }
    private static String startOver() throws InterruptedException { return act((e, d) -> SaveData.startOver(phone, e, d)); }
    private static int backups() {
        final File[] f = SaveData.backupDir(phone).listFiles((d, n) -> n.startsWith("before-import-"));
        return f == null ? 0 : f.length;
    }

    /** The letters of the saves in the backups, in the order of their names. */
    private static String backedUp() throws IOException {
        final File[] f = SaveData.backupDir(phone).listFiles((d, n) -> n.startsWith("before-import-"));
        if (f == null) return "";
        Arrays.sort(f);
        final StringBuilder s = new StringBuilder();
        for (File zip : f) {
            try (ZipFile z = new ZipFile(zip)) { s.append((char) z.getInputStream(z.getEntry("save_h.bin")).read()); }
        }
        return s.toString();
    }

    public static void main(String[] args) throws Exception {
        final char none = '-';
        sums();
        scene(true);
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'S' && rosterAt(own("share/roster_h.bin")) == 'S' && !host().exists(),
                "a normal start after the session was closed: what was played in it is kept");
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'S', "and it stays at the next start");

        scene(true);
        put(new File(root, "data/Netplay/session.txt"), new byte[] {'x'});
        ok(take(zip('I')).equals("Save imported") && at(own("share/save_h.bin")) == 'I' && rosterAt(own("share/roster_h.bin")) == 'I', "import after a closed session");
        ok(!host().exists() && !new File(root, "data/Netplay/session.txt").exists(), "the session is over");
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'I' && rosterAt(own("share/roster_h.bin")) == 'I', "the next start plays the imported save");
        ok(backups() == 2, "both older saves were backed up");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'S' && rosterAt(own("share/roster_h.bin")) == 'S',
                "undo brings back what was played in the session");
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'S', "and it stays");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'I', "undo once more: the imported one");

        scene(true);
        for (File f : new File[] {zip('I')}) take(f);
        for (File f : SaveData.backupDir(phone).listFiles()) f.setLastModified(1700000000000L);  // storage without finer times
        ok(SaveData.latestBackup(phone).getName().endsWith("_coop.zip"), "with the same time on both, undo still takes the session's");

        scene(true);
        ok(startOver().equals("Ready for a new save") && at(own("share/save_h.bin")) == none && !host().exists(), "a new save after a closed session");
        gameStarts();
        ok(at(own("share/save_h.bin")) == none, "the next start begins anew");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'S', "undo brings back what was played in the session");

        scene(false);
        ok(take(zip('I')).equals("Save imported") && backups() == 1, "without such a session: one backup, as before");
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'I', "the imported save stays");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'O', "undo brings back the player's own");
        scene(false);
        ok(startOver().equals("Ready for a new save") && at(own("share/save_h.bin")) == none && undo().equals("Save restored")
                && at(own("share/save_h.bin")) == 'O', "a new save and undo");

        // The save and the extra characters' progress are a pair: Undo brings back the state before, whole.
        scene(false);
        Files.delete(own("share/roster_h.bin").toPath());  // no extra character was played yet
        ok(take(zip('I')).equals("Save imported") && rosterAt(own("share/roster_h.bin")) == 'I', "an import brings an extra character's progress");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'O' && rosterAt(own("share/roster_h.bin")) == none,
                "undo to a save from before the first extra character: his imported progress goes with the imported save");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'I' && rosterAt(own("share/roster_h.bin")) == 'I', "undo once more: both are back");
        scene(false);
        ok(take(plain('I')).equals("Save imported") && at(own("share/save_h.bin")) == 'I' && rosterAt(own("share/roster_h.bin")) == 'O',
                "an import without such progress (a Wii's save) leaves the phone's own");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'O' && rosterAt(own("share/roster_h.bin")) == 'O', "and undo");

        scene(false);  // one import after the other, all within a second or two
        for (char c : new char[] {'A', 'B', 'C'}) take(zip(c));
        ok(at(own("share/save_h.bin")) == 'C' && backedUp().equals("OAB"), "three imports in a row: every save they replaced is kept (" + backedUp() + ")");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'B' && backedUp().equals("OAC"), "undo takes the last one and keeps the others (" + backedUp() + ")");
        scene(true);
        take(zip('A'));
        take(zip('B'));
        ok(backedUp().equals("OSA"), "the same after a closed session (" + backedUp() + ")");
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'A', "and undo");

        scene(false);  // backups of the versions before, named by the minute
        final File minute = new File(SaveData.backupDir(phone), "before-import-20261224-2310.zip");
        Files.createDirectories(minute.getParentFile().toPath());
        Files.copy(zip('M').toPath(), minute.toPath());
        ok(SaveData.latestBackup(phone).equals(minute), "a backup of an older version is found");
        final File second = new File(minute.getParentFile(), "before-import-20261224-231005.zip");
        Files.copy(zip('N').toPath(), second.toPath());
        minute.setLastModified(1700000000000L);
        second.setLastModified(1700000000000L);
        ok(SaveData.latestBackup(phone).equals(second), "and comes before one of the same minute with its second");
        second.delete();
        ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == 'M', "undo with it");
        for (char c : new char[] {'A', 'B', 'C', 'D', 'E', 'F'}) take(zip(c));
        ok(backedUp().equals("ABCDE"), "the last five are kept (" + backedUp() + ")");

        scene(true);
        final File wrong = new File(root, "wrong.zip");
        try (ZipOutputStream z = new ZipOutputStream(Files.newOutputStream(wrong.toPath()))) { z.putNextEntry(new ZipEntry("x")); z.closeEntry(); }
        ok(take(wrong).equals("Import failed") && at(own("share/save_h.bin")) == 'O' && host().exists() && backups() == 0, "a wrong file changes nothing");
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'S', "and the session's save is still kept at the next start");

        scene(true);  // straight to co-op on a new install: no own save yet
        Files.delete(own("share/save_h.bin").toPath());
        Files.delete(own("share/roster_h.bin").toPath());
        ok(take(zip('I')).equals("Save imported") && backups() == 1, "import when only the session has a save");
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'I' && undo().equals("Save restored") && at(own("share/save_h.bin")) == 'S', "it stays, and undo gives the session's");
        clear();
        ok(startOver().equals("New save failed"), "a new save without any save: the message");

        // The app was closed while the game saved: the extra characters' new file still lies beside the old one.
        for (boolean through : new boolean[] {false, true}) {  // did the game's save take its place?
            final String when = through ? "closed when the save was in, the side file not yet: " : "closed before the save was in: ";
            final char then = through ? 'N' : 'O';
            for (int way = 0; way < 4; ++way) {
                scene(false);
                put(own("share/save_h.bin"), save(then));
                put(fresh(), rosterOf('N', save('N')));
                if (way == 0) {
                    SaveData.autoBackup(phone);
                    ok(inside(SaveData.autoCopy()).equals("" + then + then) && fresh().isFile(), when + "the automatic copy has both of one save, and leaves the files to the game");
                } else if (way == 1) {
                    ok(take(zip('I')).equals("Save imported") && inside(onlyBackup()).equals("" + then + then), when + "the backup before an import has both of one save");
                    ok(at(own("share/save_h.bin")) == 'I' && rosterAt(own("share/roster_h.bin")) == 'I' && !fresh().exists(), when + "the import leaves nothing of it");
                    ok(undo().equals("Save restored") && at(own("share/save_h.bin")) == then && rosterAt(own("share/roster_h.bin")) == then, when + "and undo brings both back");
                } else if (way == 2) {
                    ok(take(plain('I')).equals("Save imported") && rosterAt(own("share/roster_h.bin")) == then && !fresh().exists(),
                            when + "an import without such progress leaves the phone's own, of the save that counted");
                } else {
                    ok(startOver().equals("Ready for a new save") && !own("share/save_h.bin").exists() && !own("share/roster_h.bin").exists() && !fresh().exists(),
                            when + "a new save leaves nothing of it");
                }
            }
        }
        scene(false);
        put(fresh(), Arrays.copyOf(rosterOf('N', save('O')), 20));  // cut off while it was written
        ok(take(zip('I')).equals("Save imported") && inside(onlyBackup()).equals("OO") && !fresh().exists(), "a half written one never counts");
        scene(false);  // the game writes while the copy is made
        final boolean[] stop = {false};
        final Thread game = new Thread(() -> {
            try {
                for (int n = 0; !stop[0]; ++n) {
                    final char c = (char) ('A' + n % 20);
                    final File temp = new File(root, "save.tmp");
                    put(temp, save(c));
                    write(fresh(), rosterOf(c, save(c)));
                    Thread.sleep(3);
                    replace(temp, own("share/save_h.bin"));
                    Thread.sleep(3);
                    replace(fresh(), own("share/roster_h.bin"));
                    Thread.sleep(40 + n % 7);
                }
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        game.setDaemon(true);
        game.start();
        int whole = 0, copies = 0;
        for (int i = 0; i < 60; ++i) {
            if (SaveData.autoCopy().isFile()) Files.delete(SaveData.autoCopy().toPath());
            SaveData.autoBackup(phone);
            if (!SaveData.autoCopy().isFile()) continue;  // it says so in the log and is made the next time
            final String two = inside(SaveData.autoCopy());
            ++copies;
            if (two.charAt(0) == two.charAt(1)) ++whole;
        }
        stop[0] = true;
        game.join(5000);
        ok(copies > 10 && whole == copies, "copies made while the game saves: " + whole + " of " + copies + " have both of one save");

        scene(false);  // the app was removed: only the automatic copy is left
        gameStarts();
        Files.delete(own("share/save_h.bin").toPath());
        put(host(), new byte[] {'1'});
        Files.delete(session("share/save_h.bin").toPath());
        gameStarts();
        ok(at(own("share/save_h.bin")) == 'O' && backups() == 0, "the automatic copy comes back by itself, without a backup");
        clear();
        AppFiles.cache.delete();
        root.delete();
        System.out.println(bad == 0 ? "all " + all + " checks passed" : bad + " of " + all + " FAILED");
        if (bad != 0) System.exit(1);
    }
}
