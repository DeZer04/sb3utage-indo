package io.github.dezer04.sb3utage;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Check Game Files (FileSums, FileCheck) on a small game made here. Run by file_check_test.sh; the real discs: DiscCheck. */
public final class FileCheckTest {
    private static int all, bad;

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + ", wanted " + want));
    }

    // --- a small game ----------------------------------------------------------------------------------

    private static final String[] PATHS = {"opening.bnr", "nativeWii/a/one.arc", "nativeWii/a/two.arc", "nativeWii/a/empty.bin",
            "nativeWii/movie/op016_00.mo", "nativeWii/movie/adv00.mo", "nativeWii/z.bin"};
    private static final int[] SIZES = {300, 70000, 1234, 0, 17 << 20, 18 << 20, 5};

    private static byte[] content(int file, int version) {
        final byte[] b = new byte[SIZES[file]];
        new Random(file * 31L + version).nextBytes(b);
        return b;
    }

    /** The table; `spread` moves the files, as another form of the disc may. */
    private static byte[] table(int[] sizes, int spread) {
        // root, opening.bnr, nativeWii/, a/, one, two, empty, movie/, op016, adv00, z.bin
        final String[] names = {"", "opening.bnr", "nativeWii", "a", "one.arc", "two.arc", "empty.bin", "movie", "op016_00.mo", "adv00.mo", "z.bin"};
        final int[] ends = {11, 0, 11, 7, 0, 0, 0, 10, 0, 0, 0};  // of the folders
        final ByteBuffer out = ByteBuffer.allocate(names.length * 12 + 200);
        final ByteBuffer text = ByteBuffer.allocate(200);
        int file = 0, at = 0x40000;
        for (int i = 0; i < names.length; ++i) {
            out.putInt((ends[i] != 0 ? 1 << 24 : 0) | text.position());
            text.put(names[i].getBytes(StandardCharsets.US_ASCII)).put((byte) 0);
            if (ends[i] != 0) {
                out.putInt(0).putInt(ends[i]);
            } else {
                out.putInt(at >> 2).putInt(sizes[file]);
                at += (sizes[file++] + spread + 0x7FFF) & ~0x7FFF;
            }
        }
        return out.put(text.array()).array();
    }

    private static void write(File root, String path, byte[] bytes) throws IOException {
        final File f = new File(root, path);
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), bytes);
    }

    private static int sum(byte[] b) { return FileSums.sum(FileSums.sha1().digest(b)); }

    private static FileSums.Game known(String name, int[] versions, int dol) {
        final int[] sums = new int[PATHS.length];
        for (int i = 0; i < sums.length; ++i) sums[i] = sum(content(i, versions[i]));
        return new FileSums.Game(name, FileSums.key(FileSums.table(table(SIZES, 0))), sum(new byte[] {(byte) dol}), sums);
    }

    private static File unpack(File root, int[] versions, int dol) throws IOException {
        ModLayer.deleteRecursively(root);
        for (int i = 0; i < PATHS.length; ++i) write(root, "files/" + PATHS[i], content(i, versions[i]));
        write(root, "sys/fst.bin", table(SIZES, 0));
        write(root, "sys/main.dol", new byte[] {(byte) dol});
        return root;
    }

    private static FileCheck.Report run(FileSums sums, File game, FileCheck.PatchAt patch, FileCheck.ModAt... mods) {
        return new FileCheck(sums, size -> true, (done, total) -> { }).run(new FileCheck.Folder(game, "unpacked"), null, patch, Arrays.asList(mods));
    }

    private static String told(FileCheck.Report r) {
        return (r.failure != null ? "failure" : r.game == null ? "unknown " + r.unknown : "\"" + r.game + "\"") + " bad " + r.bad + (r.allGood() ? " good" : "")
                + (r.damaged() ? " damaged" : "");
    }

    public static void main(String[] args) throws Exception {
        final File tmp = Files.createTempDirectory("filecheck").toFile();
        final int[] jp = {0, 0, 0, 0, 0, 0, 0}, id = {0, 1, 0, 0, 1, 0, 0}, id2 = {0, 1, 2, 0, 1, 0, 0};
        final FileSums sums = new FileSums();
        sums.games.add(known("", jp, 1));
        sums.games.add(known("Patch 1.0", id, 2));
        sums.games.add(known("Patch 1.0.1", id2, 2));

        // the table
        final List<FileSums.Entry> table = FileSums.table(table(SIZES, 0));
        final List<String> paths = new ArrayList<>();
        for (FileSums.Entry e : table) paths.add(e.path);
        is(Arrays.asList(PATHS), paths, "the disc's file table: paths in folders and beside them");
        is(18 << 20, table.get(5).size, "the disc's file table: sizes");
        is(FileSums.key(table), FileSums.key(FileSums.table(table(SIZES, 0x9000))), "the same key when the files lie elsewhere (NKit)");
        final int[] other = SIZES.clone();
        other[2] = 1235;
        is(true, FileSums.key(table) != FileSums.key(FileSums.table(table(other, 0))), "another key for another size");
        int crashed = 0, taken = 0;
        final Random random = new Random(5);
        for (int i = 0; i < 20000; ++i) {
            final byte[] broken = table(SIZES, 0);
            for (int n = random.nextInt(4); n >= 0; --n) broken[random.nextInt(broken.length)] = (byte) random.nextInt();
            try {
                if (FileSums.table(i % 3 == 0 ? Arrays.copyOf(broken, random.nextInt(broken.length)) : broken) != null) ++taken;
            } catch (RuntimeException e) {
                ++crashed;
            }
        }
        is(0, crashed, "20,000 broken tables: none crashes (" + taken + " still read)");

        // the game
        final File game = new File(tmp, "game");
        is("\"\" bad [] good", told(run(sums, unpack(game, jp, 1), null)), "the original, unpacked");
        is("\"Patch 1.0\" bad [] good", told(run(sums, unpack(game, id, 2), null)), "a patched disc, unpacked");
        is("\"Patch 1.0.1\" bad [] good", told(run(sums, unpack(game, id2, 2), null)), "its next version, with the same sizes");
        unpack(game, id2, 2);
        final byte[] film = content(4, 1);
        film[9_000_000] ^= 1;
        write(game, "files/" + PATHS[4], film);
        FileCheck.Report r = run(sums, game, null);
        is("\"Patch 1.0.1\" bad [movie/op016_00.mo] damaged", told(r), "one flipped bit in a film of it");
        is(true, r.logLine().startsWith("file check: game unpacked, Patch 1.0.1, 7 files, 1 bad: movie/op016_00.mo; patch none; mods 0 right, 0 bad; "), "its line for the log: " + r.logLine());
        unpack(game, jp, 1);
        write(game, "files/" + PATHS[1], Arrays.copyOf(content(1, 0), 60000));
        new File(game, "files/" + PATHS[6]).delete();
        is("\"\" bad [a/one.arc, z.bin] damaged", told(run(sums, game, null)), "a file cut short and one missing");
        unpack(game, jp, 1);
        new File(game, "files/" + PATHS[3]).delete();
        is("\"\" bad [] good", told(run(sums, game, null)), "an empty file that a copy left out is no damage");
        write(game, "files/nativeWii/mine.txt", new byte[9]);
        is("\"\" bad [] good", told(run(sums, game, null)), "the player's own file beside them is no damage");
        write(game, "sys/main.dol", new byte[] {7});
        is("\"\" bad [sys/main.dol] damaged", told(run(sums, game, null)), "the program itself");
        unpack(game, jp, 1);
        write(game, "sys/boot.bin", "S3HJ08\0\0 and where things lie".getBytes(StandardCharsets.US_ASCII));
        is("\"\" bad [] good", told(run(sums, game, null)), "the disc's header with the right game");
        write(game, "sys/boot.bin", "S3?J08\0\0".getBytes(StandardCharsets.US_ASCII));
        is("\"\" bad [sys/boot.bin] damaged", told(run(sums, game, null)), "and with a garbled name");
        unpack(game, jp, 1);
        write(game, "sys/fst.bin", table(other, 0));
        write(game, "files/" + PATHS[2], new byte[1235]);
        r = run(sums, game, null);
        is("unknown 1 bad []", told(r), "a game changed by somebody: an unknown version, never damaged");
        is(true, r.logLine().contains("unknown version, 7 files, 0 bad, 1 in no list"), "its line for the log");
        write(game, "sys/fst.bin", new byte[40]);
        is("failure bad [] damaged", told(run(sums, game, null)), "no file table");

        // an image: a source that fails
        unpack(game, jp, 1);
        final class Wrapped extends FileCheck.Image {
            final FileCheck.Folder in = new FileCheck.Folder(game, "");
            String fails = "", oom = "", provider = "";
            int once, reads;
            boolean there = true;
            @Override public synchronized byte[] read(String path) throws IOException {
                ++reads;
                if (path.equals(oom)) throw new OutOfMemoryError();
                if (provider.contains(path)) {
                    provider = provider.replace(path, "");
                    throw new SecurityException("provider");
                }
                if (fails.equals("*") && !path.startsWith("sys/fst") || path.equals(fails) && (once == 0 || --once > 0)) throw new IOException(path + ": damaged");
                return in.read(path);
            }
            @Override public boolean alive() { return there; }
            @Override public String kind() { return "RVZ"; }
        }
        final FileCheck.Progress quiet = (done, total) -> { };
        Wrapped image = new Wrapped();
        is("\"\" bad [] good", told(new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList())), "the original in an image");
        image.fails = "files/" + PATHS[5];
        r = new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList());
        is("\"\" bad [movie/adv00.mo] damaged 1", told(r) + " " + r.unreadable, "a film the reader can't decode");
        image.once = 2;
        is("\"\" bad [] good", told(new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList())), "a file that failed once is read again");
        image.fails = "sys/boot.bin";
        image.once = 2;
        is("\"\" bad [] good", told(new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList())), "the disc's header that failed once is read again");
        image.once = 0;
        r = new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList());
        is("\"\" bad [sys/boot.bin] damaged 1", told(r) + " " + r.unreadable, "a header that can't be read");
        image = new Wrapped();
        image.provider = "sys/boot.bin sys/fst.bin files/" + PATHS[0];
        is("\"\" bad [] good", told(new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList())), "a file provider that throws its own errors once");
        image = new Wrapped();
        image.oom = "files/" + PATHS[5];
        r = new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList());
        is("\"\" bad [] [movie/adv00.mo]", told(r) + " " + r.tooBig, "a film this phone has no memory for: said, not called damaged");
        image = new Wrapped();
        r = new FileCheck(sums, s -> s < 18 << 20, quiet).run(image, null, null, Collections.emptyList());
        is("\"\" bad [] [movie/adv00.mo]", told(r) + " " + r.tooBig, "the same, known before it is read");
        image.fails = "*";
        image.there = false;
        r = new FileCheck(sums, s -> true, quiet).run(image, null, null, Collections.emptyList());
        is("failure bad [] damaged gone", told(r) + " " + r.failure, "the memory card taken out: not a damaged game");
        is("failure bad [] damaged", told(new FileCheck(sums, s -> true, quiet).run(null, "That disc image looks damaged.", null, Collections.emptyList())), "an image that doesn't open");

        // the patch
        final File patch = new File(tmp, "full");
        final String[] files = {"S3HJ08/nativeWii/a/one.arc", "S3HJ08/nativeWii/movie/op016_00.mo", "Textures/x/tex1_1.png", "Textures/x/tex1_2.png"};
        final FileSums.Rows[] rows = new FileSums.Rows[2];
        for (int part = 0; part < 2; ++part) {
            final java.util.TreeMap<Long, Integer> sorted = new java.util.TreeMap<>();
            for (int i = part * 2; i < part * 2 + 2; ++i) sorted.put(FileSums.pathHash(files[i]), sum(content(1, 10 + i)));
            final long[] hashes = new long[2];
            final int[] want = new int[2];
            int n = 0;
            for (java.util.Map.Entry<Long, Integer> e : sorted.entrySet()) {
                hashes[n] = e.getKey();
                want[n++] = e.getValue();
            }
            rows[part] = new FileSums.Rows(hashes, want);
        }
        sums.patches.add(new FileSums.Patch("full@1.4.0", rows[0], rows[1]));
        for (int i = 0; i < 4; ++i) write(patch, files[i], content(1, 10 + i));
        write(patch, "patch.json", new byte[3]);
        final FileCheck.PatchAt at = new FileCheck.PatchAt(patch, "full", "1.4.0", "Full 1.4.0");
        unpack(game, jp, 1);
        r = run(sums, game, at);
        is("COMPLETE 0 0 true", r.patch + " " + r.patchBad + " " + r.texturesBad + " " + r.allGood(), "a patch as it was installed");
        write(patch, "S3HJ08/nativeWii/mine.arc", new byte[5]);
        write(patch, "Textures/mine.png", new byte[5]);
        write(patch, files[2], new byte[5]);
        new File(patch, files[3]).delete();
        r = run(sums, game, at);
        is("COMPLETE 0 2 true", r.patch + " " + r.patchBad + " " + r.texturesBad + " " + r.allGood(), "the player's own files and textures in it are no damage");
        is(true, r.logLine().contains("patch Full 1.4.0, 2 files, 0 bad, 2 of 2 textures differ;"), "the textures only in the log");
        write(patch, files[0], new byte[5]);
        new File(patch, files[1]).delete();
        r = run(sums, game, at);
        is("CHANGED 2 [a/one.arc] true", r.patch + " " + r.patchBad + " " + r.patchChanged + " " + r.damaged(), "one file changed, one missing");
        r = run(sums, game, new FileCheck.PatchAt(patch, "full", "1.3.2", "Full 1.3.2"));
        is("UNLISTED false false", r.patch + " " + r.damaged() + " " + r.allGood(), "a version not in the list: not checked, never damaged");

        // the mods
        final File mod = new File(tmp, "package.sb3umod");
        Files.write(mod.toPath(), content(1, 50));
        final String right = ModLayer.hex(java.security.MessageDigest.getInstance("SHA-256").digest(content(1, 50)));
        r = run(sums, game, null, new FileCheck.ModAt("Good", right, mod), new FileCheck.ModAt("Upper", right.toUpperCase(java.util.Locale.ROOT), mod),
                new FileCheck.ModAt("Changed", right.replace(right.charAt(0), right.charAt(0) == 'a' ? 'b' : 'a'), mod), new FileCheck.ModAt("Gone", right, new File(tmp, "none")));
        is("2 [Changed, Gone] true", r.modsRight + " " + r.modsBad + " " + r.damaged(), "mods: two right, one changed, one missing");

        // the names in the log
        final FileCheck.Report many = new FileCheck.Report();
        many.game = "";
        for (int i = 1; i <= 25; ++i) many.bad.add("f" + i);
        is(true, many.logLine().contains("f19, f20, and 5 more;") && !many.logLine().contains("f21"), "at most 20 names in the log");

        // stop and wait
        final long[] last = new long[2];
        final FileCheck[] running = new FileCheck[1];
        running[0] = new FileCheck(sums, s -> true, (done, total) -> {
            last[0] = Math.max(last[0], done);
            last[1] = total;
        });
        running[0].run(new FileCheck.Folder(game, ""), null, at, Collections.emptyList());
        is(last[1], last[0], "the progress ends at the end");
        running[0] = new FileCheck(sums, s -> true, (done, total) -> { if (done > 0) running[0].cancel(); });
        is(null, running[0].run(new FileCheck.Folder(game, ""), null, at, Collections.emptyList()), "cancelled: no result");
        final Wrapped slow = new Wrapped();
        final FileCheck held = new FileCheck(sums, s -> true, quiet);
        held.pause(true);
        final FileCheck.Report[] end = new FileCheck.Report[1];
        final Thread t = new Thread(() -> end[0] = held.run(slow, null, null, Collections.emptyList()));
        t.start();
        Thread.sleep(300);
        final int before = slow.reads;
        Thread.sleep(300);
        is("true true", (slow.reads == before && before <= 1) + " " + t.isAlive(), "while the app is left nothing is read");
        held.pause(false);
        t.join(20000);
        is("\"\" bad [] good", end[0] == null ? "none" : told(end[0]), "and it goes on when the player is back");
        final FileCheck dropped = new FileCheck(sums, s -> true, quiet);
        dropped.pause(true);
        final Thread u = new Thread(() -> dropped.run(slow, null, null, Collections.emptyList()));
        u.start();
        Thread.sleep(100);
        dropped.cancel();
        u.join(5000);
        is(false, u.isAlive(), "cancelled while it waits: it ends");

        // the app's own list
        final File asset = new File(args[0]);
        if (asset.isFile()) {
            final FileSums real = FileSums.read(new FileInputStream(asset));
            is("", real.games.get(0).name, "the app's list: the original is its first game");
            is(19580, real.games.get(0).sums.length, "the app's list: 19,580 files");
            for (String tag : new String[] {"full@1.4.0", "full-sn@1.4.0", "desc@1.0", "full-en@1.0.1"}) {
                is(true, real.patch(tag.substring(0, tag.indexOf('@')), tag.substring(tag.indexOf('@') + 1)) != null, "the app's list has " + tag);
            }
            System.out.println("     " + asset.length() + " bytes; games:");
            for (FileSums.Game g : real.games) System.out.println("     \"" + g.name + "\" " + Long.toHexString(g.key));
        } else {
            is(true, false, "the app's list is missing: " + asset);
        }
        ModLayer.deleteRecursively(tmp);
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
