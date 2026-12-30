package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongPredicate;

/**
 * "Check Game Files": reads every file of the game, of the patch in use and the packages of the ticked mods, and compares
 * them with the sums the app knows (FileSums, and the mods' own from when they were installed). It only reads.
 *
 * The game's files are read through the same reader as when it is played, so an ISO, RVZ, WBFS, NKit or the unpacked game
 * give the same answer, and what differs in an image but is never read (padding, the hash blocks) is no damage. Nothing is
 * called damaged that may be right: a game with a file table we don't know is "not a version we know", a patch we have
 * no list of is not checked, a file that doesn't match is read a second time, textures that differ are only noted in the log.
 *
 * Plain Java, without the texts (FileCheckSheet has them): tools/file_check tests it on a PC with the real discs.
 */
final class FileCheck {
    /** Where the game's files come from. Asked from two threads. */
    interface Source {
        /** The file at `path` ("sys/fst.bin", "files/nativeWii/..."), or null when there is none. */
        byte[] read(String path) throws IOException;

        /** The first four bytes of the SHA-1 of the file, as FileSums keeps them. Throws Missing when there is none. */
        int sum(String path, long size) throws IOException;

        /** Whether it can still be read at all: not when the memory card was taken out meanwhile. */
        boolean alive();

        /** "RVZ", "unpacked": for the log. */
        String kind();
    }

    /** A file isn't there. */
    static final class Missing extends IOException {
        Missing(String path) { super(path); }
    }

    /** The patch in use: its folder, what patch.json says, and whether the player copied it there by hand. */
    static final class PatchAt {
        final File root;
        final String id, version, name;

        PatchAt(File root, String id, String version, String name) {
            this.root = root;
            this.id = id;
            this.version = version;
            this.name = name;
        }
    }

    static final class ModAt {
        final String name, sha256;
        final File file;

        ModAt(String name, String sha256, File file) {
            this.name = name;
            this.sha256 = sha256;
            this.file = file;
        }
    }

    interface Progress {
        /** From the checking threads, a few times a second. */
        void at(long done, long total);
    }

    enum PatchState { NONE, COMPLETE, CHANGED, UNLISTED }

    static final class Report {
        /** The game could not be checked: why, in the reader's or the launcher's words, GONE or TABLE; or null. */
        String failure;
        String kind = "";
        int files;
        /** The disc it is ("" the original), or null for one we don't know. */
        String game;
        /** The files that don't match, or can't be read. */
        final List<String> bad = new ArrayList<>();
        int unreadable;
        /** Of a disc we don't know: how many files are in none of those we know. */
        int unknown;
        /** Films this phone hasn't the memory for. */
        final List<String> tooBig = new ArrayList<>();

        PatchState patch = PatchState.NONE;
        String patchName = "";
        int patchFiles, patchTextures;
        /** Game files of the patch that are missing (only counted: their names aren't in the list) or changed. */
        int patchBad;
        final List<String> patchChanged = new ArrayList<>();
        int texturesBad;

        int modsRight;
        final List<String> modsBad = new ArrayList<>();
        long millis;

        boolean gameGood() { return failure == null && game != null && bad.isEmpty(); }
        /** Something is wrong and the player should do something about it. */
        boolean damaged() { return failure != null || !bad.isEmpty() || patch == PatchState.CHANGED || !modsBad.isEmpty(); }
        /** Everything was checked and matches. */
        boolean allGood() { return !damaged() && game != null && tooBig.isEmpty() && patch != PatchState.UNLISTED; }

        /** One line for the log the player sends. */
        String logLine() {
            final StringBuilder s = new StringBuilder("file check: game ").append(kind);
            if (failure != null) {
                s.append(" can't be read: ").append(failure.replace('\n', ' '));
            } else {
                s.append(", ").append(game == null ? "unknown version" : game.isEmpty() ? "original" : game).append(", ").append(files)
                        .append(" files, ").append(bad.size()).append(" bad");
                if (unreadable > 0) s.append(" (").append(unreadable).append(" unreadable)");
                if (game == null) s.append(", ").append(unknown).append(" in no list");
                names(s, bad);
                if (!tooBig.isEmpty()) {
                    s.append(", too large for this phone's memory");
                    names(s, tooBig);
                }
            }
            s.append("; patch ").append(patch == PatchState.NONE ? "none" : patchName);
            if (patch == PatchState.UNLISTED) s.append(" not in the list");
            if (patch == PatchState.COMPLETE || patch == PatchState.CHANGED) {
                s.append(", ").append(patchFiles).append(" files, ").append(patchBad).append(" bad");
                names(s, patchChanged);
                if (patchTextures > 0) s.append(", ").append(texturesBad).append(" of ").append(patchTextures).append(" textures differ");
            }
            s.append("; mods ").append(modsRight).append(" right, ").append(modsBad.size()).append(" bad");
            names(s, modsBad);
            return s.append("; ").append(String.format(Locale.ROOT, "%.0f s", millis / 1000.0)).toString();
        }

        private static final int NAMED = 20;

        private static void names(StringBuilder s, List<String> names) {
            if (names.isEmpty()) return;
            s.append(": ");
            for (int i = 0; i < names.size() && i < NAMED; ++i) s.append(i == 0 ? "" : ", ").append(names.get(i));
            if (names.size() > NAMED) s.append(", and ").append(names.size() - NAMED).append(" more");
        }
    }

    private final FileSums sums;
    private final Progress progress;
    /** Whether a file of this size may be held in memory whole now. */
    private final LongPredicate fits;

    FileCheck(FileSums sums, LongPredicate fits, Progress progress) {
        this.sums = sums;
        this.fits = fits;
        this.progress = progress;
    }

    // --- stop and go on: from any thread -------------------------------------------------------------

    private boolean cancelled, paused;

    synchronized void cancel() {
        cancelled = true;
        notifyAll();
    }

    /** While the app is left: no reading, and no heat, behind another app. */
    synchronized void pause(boolean pause) {
        paused = pause;
        notifyAll();
    }

    synchronized boolean cancelled() { return cancelled; }

    /** Waits while paused; false once it was cancelled. */
    private synchronized boolean goOn() {
        while (paused && !cancelled) {
            try {
                wait();
            } catch (InterruptedException e) {
                cancelled = true;
            }
        }
        return !cancelled;
    }

    // --- the check -------------------------------------------------------------------------------------

    private final AtomicLong done = new AtomicLong();
    private long total;
    private long told;

    private void step(long bytes) {
        final long now = done.addAndGet(bytes);
        final long time = System.nanoTime() / 1_000_000;
        synchronized (progress) {
            if (time - told < 100 && now < total) return;
            told = time;
        }
        progress.at(Math.min(now, total), total);
    }

    /** One file to read, and what came of it. */
    private static final class Item {
        final String path;
        final long size;
        static final int RIGHT = 0, UNREADABLE = 1, MISSING = 2, TOO_BIG = 3;
        int state, sum;

        Item(String path, long size) {
            this.path = path;
            this.size = size;
        }
    }

    /** The whole check, on the caller's thread and one more; null when it was cancelled. */
    Report run(Source source, String failure, PatchAt patch, List<ModAt> mods) {
        final long start = System.nanoTime();
        final Report report = new Report();
        final List<FileSums.Entry> table = failure == null ? table(source, report) : null;
        if (failure != null) report.failure = failure;

        final List<Item> game = new ArrayList<>();
        if (table != null) {
            for (FileSums.Entry e : table) game.add(new Item("files/" + e.path, e.size));
            game.add(new Item("sys/main.dol", 0));
        }
        final FileSums.Patch listed = patch == null ? null : sums.patch(patch.id, patch.version);
        final List<Item> patched = new ArrayList<>();
        if (listed != null) {
            for (String top : new String[] {"S3HJ08", "Textures"}) list(new File(patch.root, top), top, patched);
        }
        total = 0;
        for (Item i : game) total += i.size;
        for (Item i : patched) total += i.size;
        for (ModAt m : mods) total += m.file.length();
        step(0);

        if (table != null) {
            // In the order they lie on the disc: storage reads that fastest.
            final List<Item> order = new ArrayList<>();
            final Integer[] by = new Integer[table.size()];
            for (int i = 0; i < by.length; ++i) by[i] = i;
            java.util.Arrays.sort(by, (a, b) -> Long.compare(table.get(a).offset, table.get(b).offset));
            for (int i : by) order.add(game.get(i));
            order.add(game.get(game.size() - 1));
            if (!read(order, source)) return null;
            if (!judge(game, FileSums.key(table), source, report)) return null;
            report.files = table.size();
        }

        if (patch != null) {
            report.patchName = patch.name;
            report.patch = PatchState.UNLISTED;
            if (listed != null && !patch(patch, listed, patched, report)) return null;
        }
        for (ModAt m : mods) {
            if (!goOn()) return null;
            // Compared twice before it is called damaged, as the game's files are.
            if (m.sha256.equalsIgnoreCase(sha256(m.file)) || m.sha256.equalsIgnoreCase(sha256(m.file))) ++report.modsRight;
            else report.modsBad.add(m.name);
            step(m.file.length());
        }
        if (!goOn()) return null;
        report.millis = (System.nanoTime() - start) / 1_000_000;
        return report;
    }

    /** The disc's file table; null, with the report's failure set, when the game has none that can be read. */
    private static List<FileSums.Entry> table(Source source, Report report) {
        report.kind = source.kind();
        String why = TABLE;
        for (int attempt = 0; attempt < 2; ++attempt) {
            try {
                final List<FileSums.Entry> table = FileSums.table(source.read("sys/fst.bin"));
                if (table != null && !table.isEmpty()) return table;
            } catch (IOException | RuntimeException e) {
                if (!(source instanceof Folder) && e.getMessage() != null) why = e.getMessage();
            }
        }
        report.failure = why;
        return null;
    }

    /** Reads `items` in turn on two threads; false when cancelled. */
    private boolean read(List<Item> items, Source source) {
        final AtomicInteger next = new AtomicInteger();
        final Object large = new Object();
        final Runnable work = () -> {
            for (int i; (i = next.getAndIncrement()) < items.size() && goOn(); ) {
                final Item item = items.get(i);
                if (item.size > LARGE) {
                    synchronized (large) {  // one film at a time in memory
                        look(item, source);
                    }
                } else {
                    look(item, source);
                }
                step(item.size);
            }
        };
        final Thread second = new Thread(work, "file-check-2");
        second.start();
        work.run();
        boolean interrupted = false;
        while (true) {
            try {
                second.join();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
                cancel();
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
        return !cancelled();
    }

    private static final long LARGE = 16L << 20;

    private void look(Item item, Source source) {
        if (item.size > LARGE && !fits.test(item.size)) {
            item.state = Item.TOO_BIG;
            return;
        }
        try {
            item.sum = source.sum(item.path, item.size);
            item.state = Item.RIGHT;
        } catch (OutOfMemoryError e) {
            item.state = Item.TOO_BIG;
        } catch (Missing e) {
            item.state = Item.MISSING;
        } catch (IOException | RuntimeException e) {  // (a file provider may throw the second)
            item.state = Item.UNREADABLE;
        }
    }

    private static boolean right(Item item, int want) { return item.state == Item.RIGHT && item.sum == want; }

    /** What the sums say; false when cancelled. */
    private boolean judge(List<Item> game, long key, Source source, Report report) {
        final int files = game.size() - 1;
        final Item dol = game.get(files);
        // Two of our discs may have the same table (1.0 and 1.0.1 of the English patch): the one it matches best.
        FileSums.Game best = null;
        int fewest = Integer.MAX_VALUE;
        for (FileSums.Game g : sums.games) {
            if (g.key != key || g.sums.length != files) continue;
            int wrong = right(dol, g.dol) ? 0 : 1;
            for (int i = 0; i < files; ++i) if (!right(game.get(i), g.sums[i])) ++wrong;
            if (wrong < fewest) {
                fewest = wrong;
                best = g;
            }
        }
        if (best != null) report.game = best.name;
        // Of the disc's header only whose game it is: the rest says where things lie, which differs between forms of the disc.
        int name = Item.UNREADABLE;
        for (int attempt = 0; attempt < 2 && name != Item.RIGHT; ++attempt) {
            try {
                final byte[] boot = source.read("sys/boot.bin");
                name = boot == null || boot.length >= 6 && new String(boot, 0, 6, java.nio.charset.StandardCharsets.ISO_8859_1).equals("S3HJ08")
                        ? Item.RIGHT : Item.MISSING;
            } catch (IOException | RuntimeException e) {
                name = Item.UNREADABLE;
            }
        }
        if (name != Item.RIGHT) report.bad.add("sys/boot.bin");
        if (name == Item.UNREADABLE) ++report.unreadable;
        int again = 0;
        for (int i = 0; i <= files; ++i) {
            final Item item = game.get(i);
            if (item.state == Item.TOO_BIG) {
                report.tooBig.add(name(item.path));
                continue;
            }
            final int want = best == null ? 0 : i < files ? best.sums[i] : best.dol;
            if (best != null ? right(item, want) : item.state == Item.RIGHT) {
                if (best == null && i < files && item.size > 0 && !sums.known(item.sum)) ++report.unknown;
                continue;
            }
            // A second look before a word like "damaged": a slow memory card can fail once.
            if (again++ < 200) {
                if (!goOn()) return false;
                look(item, source);
                if (best != null ? right(item, want) : item.state == Item.RIGHT) {
                    if (best == null && i < files && item.size > 0 && !sums.known(item.sum)) ++report.unknown;
                    continue;
                }
                if (item.state == Item.TOO_BIG) {
                    report.tooBig.add(name(item.path));
                    continue;
                }
            }
            report.bad.add(name(item.path));
            if (item.state == Item.UNREADABLE) ++report.unreadable;
        }
        // The memory card or the file went away meanwhile: that is not a damaged game.
        if (!report.bad.isEmpty() && !source.alive()) {
            report.bad.clear();
            report.tooBig.clear();
            report.game = null;
            report.failure = GONE;
        }
        return true;
    }

    /** Report.failure when the game file can't be opened any more, and when the game has no usable list of its files. */
    static final String GONE = "gone", TABLE = "no file table";

    /** "movie/op016_00.mo": as a player finds it in the log, without what all have in common. */
    private static String name(String path) {
        for (String start : new String[] {"files/nativeWii/", "files/", "S3HJ08/nativeWii/", "S3HJ08/"}) {
            if (path.startsWith(start)) return path.substring(start.length());
        }
        return path;
    }

    // --- the patch ---------------------------------------------------------------------------------------

    private static void list(File dir, String path, List<Item> out) {
        final File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) list(f, path + '/' + f.getName(), out);
            else out.add(new Item(path + '/' + f.getName(), f.length()));
        }
    }

    private boolean patch(PatchAt patch, FileSums.Patch listed, List<Item> items, Report report) {
        final Source folder = new Folder(patch.root, "");
        // Files that aren't in the list are the player's own, or left by something else: none of our business.
        final List<Item> ours = new ArrayList<>();
        for (Item i : items) {
            if (listed.game.find(i.path) >= 0 || listed.textures.find(i.path) >= 0) ours.add(i);
            else step(i.size);
        }
        if (!read(ours, folder)) return false;
        report.patchFiles = listed.game.sums.length;
        report.patchTextures = listed.textures.sums.length;
        int right = 0, textures = 0;
        for (Item i : ours) {
            final int row = listed.game.find(i.path);
            if (row < 0) {
                if (right(i, listed.textures.sums[listed.textures.find(i.path)])) ++textures;
                continue;
            }
            if (!right(i, listed.game.sums[row])) look(i, folder);
            if (right(i, listed.game.sums[row])) ++right;
            else report.patchChanged.add(name(i.path));
        }
        report.patchBad = report.patchFiles - right;
        report.texturesBad = report.patchTextures - textures;
        report.patch = report.patchBad == 0 ? PatchState.COMPLETE : PatchState.CHANGED;
        return true;
    }

    // --- reading -------------------------------------------------------------------------------------------

    /** A folder with the files in it: the unpacked game, or a patch. */
    static final class Folder implements Source {
        private final File root;
        private final String kind;

        Folder(File root, String kind) {
            this.root = root;
            this.kind = kind;
        }

        @Override
        public byte[] read(String path) throws IOException {
            final File file = new File(root, path);
            if (!file.isFile()) return null;
            final byte[] bytes = new byte[(int) Math.min(file.length(), 64 << 20)];
            try (InputStream in = new FileInputStream(file)) {
                int have = 0;
                for (int n; have < bytes.length && (n = in.read(bytes, have, bytes.length - have)) > 0; ) have += n;
                if (have != bytes.length) throw new IOException(path);
            }
            return bytes;
        }

        @Override
        public int sum(String path, long size) throws IOException {
            final File file = new File(root, path);
            if (!file.isFile()) {
                if (size == 0 && !path.startsWith("sys/")) return EMPTY;  // an empty file, which a copy may leave out
                throw new Missing(path);
            }
            return FileSums.sum(digest(file, FileSums.sha1()));
        }

        @Override
        public boolean alive() { return root.isDirectory() && root.list() != null; }

        @Override
        public String kind() { return kind; }
    }

    private static final int EMPTY = FileSums.sum(FileSums.sha1().digest());

    /** The game inside an ISO, RVZ, WBFS or NKit image, through the disc reader. */
    abstract static class Image implements Source {
        @Override
        public int sum(String path, long size) throws IOException {
            final byte[] bytes = read(path);
            if (bytes == null) throw new Missing(path);
            return FileSums.sum(FileSums.sha1().digest(bytes));
        }
    }

    private static byte[] digest(File file, MessageDigest digest) throws IOException {
        final byte[] buffer = new byte[1 << 18];
        try (InputStream in = new FileInputStream(file)) {
            for (int n; (n = in.read(buffer)) > 0; ) digest.update(buffer, 0, n);
        }
        return digest.digest();
    }

    /** Of a mod's package, in hex; "" when it can't be read. */
    private static String sha256(File file) {
        try {
            return ModLayer.hex(digest(file, MessageDigest.getInstance("SHA-256")));
        } catch (IOException | java.security.NoSuchAlgorithmException e) {
            return "";
        }
    }
}
