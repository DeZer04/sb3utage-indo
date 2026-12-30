package io.github.dezer04.sb3utage;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * What the game's files should be: assets/file_sums.bin, written by tools/u_file_sums.py (the format is described there)
 * from the original disc, the discs our patches make and the .patch files the app installs. Sums only, no game data.
 * Plain Java: tools/file_check tests it on a PC with the real discs.
 */
final class FileSums {
    private static final byte[] MAGIC = "SB3USUM1".getBytes(StandardCharsets.US_ASCII);

    /** One file of the disc's file table. */
    static final class Entry {
        final String path;  // below files/
        final long offset, size;

        Entry(String path, long offset, long size) {
            this.path = path;
            this.offset = offset;
            this.size = size;
        }
    }

    /** A disc we know: "" is the original Japanese one, the others are it with a patch put on. */
    static final class Game {
        final String name;
        final long key;
        final int dol;
        final int[] sums;  // per file, in the table's order

        Game(String name, long key, int dol, int[] sums) {
            this.name = name;
            this.key = key;
            this.dol = dol;
            this.sums = sums;
        }
    }

    /** A patch the app installs, as the .patch file describes it. */
    static final class Patch {
        final String tag;  // <id>@<version>
        final Rows game, textures;

        Patch(String tag, Rows game, Rows textures) {
            this.tag = tag;
            this.game = game;
            this.textures = textures;
        }
    }

    /** Files by their path's hash. */
    static final class Rows {
        final long[] paths;
        final int[] sums;

        Rows(long[] paths, int[] sums) {
            this.paths = paths;
            this.sums = sums;
        }

        /** The row of `path` ("S3HJ08/nativeWii/..."), or a negative number. */
        int find(String path) { return Arrays.binarySearch(paths, pathHash(path)); }
    }

    final List<Game> games = new ArrayList<>();
    final List<Patch> patches = new ArrayList<>();
    private int[] all;

    static FileSums read(InputStream stream) throws IOException {
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(stream, 1 << 16))) {
            final byte[] magic = new byte[MAGIC.length];
            in.readFully(magic);
            if (!Arrays.equals(magic, MAGIC)) throw new IOException("not a list of sums");
            final FileSums out = new FileSums();
            final int games = in.readUnsignedShort();
            for (int g = 0; g < games; ++g) {
                final String name = in.readUTF();
                final long key = in.readLong();
                final int dol = in.readInt(), files = in.readInt(), rows = in.readInt();
                if (files < 0 || files > 1 << 16 || rows < 0 || rows > files) throw new IOException("damaged list of sums");
                final int[] sums = g == 0 ? new int[files] : out.games.get(0).sums.clone();
                if (sums.length != files) throw new IOException("damaged list of sums");
                for (int i = 0; i < rows; ++i) sums[g == 0 ? i : in.readUnsignedShort()] = in.readInt();
                out.games.add(new Game(name, key, dol, sums));
            }
            final int patches = in.readUnsignedShort();
            for (int p = 0; p < patches; ++p) out.patches.add(new Patch(in.readUTF(), rows(in), rows(in)));
            return out;
        }
    }

    private static Rows rows(DataInputStream in) throws IOException {
        final int count = in.readInt();
        if (count < 0 || count > 1 << 20) throw new IOException("damaged list of sums");
        final long[] paths = new long[count];
        final int[] sums = new int[count];
        for (int i = 0; i < count; ++i) {
            paths[i] = (long) in.readUnsignedByte() << 32 | in.readInt() & 0xFFFFFFFFL;
            sums[i] = in.readInt();
        }
        return new Rows(paths, sums);
    }

    /** The patch `id` of `version`, or null when it is none of those listed. */
    Patch patch(String id, String version) {
        for (Patch p : patches) if (p.tag.equals(id + "@" + version)) return p;
        return null;
    }

    /** Whether any disc we know has a file with this sum. */
    boolean known(int sum) {
        if (all == null) {
            int n = 0;
            for (Game g : games) n += g.sums.length;
            all = new int[n];
            n = 0;
            for (Game g : games) {
                System.arraycopy(g.sums, 0, all, n, g.sums.length);
                n += g.sums.length;
            }
            Arrays.sort(all);
        }
        return Arrays.binarySearch(all, sum) >= 0;
    }

    // --- the disc's file table -------------------------------------------------------------------------

    /** The files of the disc's table (sys/fst.bin) in its order, or null when it can't be one. */
    static List<Entry> table(byte[] fst) {
        if (fst == null || fst.length < 12) return null;
        final long entries = u32(fst, 8);
        if (entries < 2 || entries > fst.length / 12) return null;
        final int names = (int) entries * 12;
        final List<Entry> out = new ArrayList<>();
        // The folders open at an entry: where each ends, and its path.
        final java.util.ArrayDeque<Object[]> open = new java.util.ArrayDeque<>();
        String at = "";
        for (int i = 1; i < entries; ++i) {
            while (!open.isEmpty() && i >= (Long) open.peek()[0]) at = (String) open.pop()[1];
            final int e = i * 12;
            final int from = names + ((fst[e + 1] & 0xFF) << 16 | (fst[e + 2] & 0xFF) << 8 | fst[e + 3] & 0xFF);
            int to = from;
            while (to < fst.length && fst[to] != 0) ++to;
            if (to >= fst.length || to == from) return null;
            final String name = new String(fst, from, to - from, StandardCharsets.ISO_8859_1);
            if (name.indexOf('/') >= 0 || name.equals("..")) return null;
            if (fst[e] == 0) {
                out.add(new Entry(at + name, u32(fst, e + 4) << 2, u32(fst, e + 8)));
            } else {
                final long end = u32(fst, e + 8);
                if (end <= i || end > entries) return null;
                open.push(new Object[] {end, at});
                at += name + "/";
            }
        }
        return out;
    }

    private static long u32(byte[] b, int at) {
        return (b[at] & 0xFFL) << 24 | (b[at + 1] & 0xFF) << 16 | (b[at + 2] & 0xFF) << 8 | b[at + 3] & 0xFF;
    }

    /**
     * Which disc a table is of: the paths and sizes, not where the files lie. The same for every form the disc is kept
     * in (ISO, RVZ, WBFS, NKit, which moves the files together, or unpacked).
     */
    static long key(List<Entry> table) {
        final MessageDigest digest = sha1();
        for (Entry e : table) {
            digest.update(e.path.getBytes(StandardCharsets.ISO_8859_1));
            digest.update(new byte[] {0, (byte) (e.size >> 24), (byte) (e.size >> 16), (byte) (e.size >> 8), (byte) e.size});
        }
        final byte[] d = digest.digest();
        return (long) sum(d) << 32 | u32(d, 4);
    }

    // --- sums ------------------------------------------------------------------------------------------

    static MessageDigest sha1() {
        try {
            return MessageDigest.getInstance("SHA-1");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** What the list keeps of a SHA-1: its first four bytes. */
    static int sum(byte[] digest) { return (int) u32(digest, 0); }

    /** What the list keeps of a path in a patch: the first five bytes of its SHA-1. */
    static long pathHash(String path) {
        final byte[] d = sha1().digest(path.getBytes(StandardCharsets.UTF_8));
        return (d[0] & 0xFFL) << 32 | u32(d, 1);
    }
}
