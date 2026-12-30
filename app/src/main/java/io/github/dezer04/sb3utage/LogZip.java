package io.github.dezer04.sb3utage;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The zip that Share Log, Send Log to Telegram and Report a Problem send (LogShare says what goes in): every log goes through
 * ReportScrub, and for a report it stays under a limit: the shader list goes first, then the older games' logs get shorter, then
 * the newest one's, always with their beginning and their end. Pure Java (tools/report/LogZipTest.java).
 */
final class LogZip {
    /** In the order in which they give way: never, the newest game, an older one, the shader list. */
    static final int WHOLE = 0, NEWEST = 1, OLDER = 2, SHADERS = 3;
    /** How long a log may be, attempt after attempt: of an older game and of the newest one, in KB. */
    private static final int[][] CAPS = {{0, 0}, {0, 0}, {2048, 0}, {512, 0}, {128, 0}, {128, 8192}, {128, 2048}, {64, 512}, {16, 128}};
    static final String SKIPPED = "skipped.txt";

    private static final class Part {
        final String name;
        final File file;
        final byte[] data;
        final int kind;

        Part(String name, File file, byte[] data, int kind) {
            this.name = name;
            this.file = file;
            this.data = data;
            this.kind = kind;
        }
    }

    private final ReportScrub scrub;
    private final List<Part> parts = new ArrayList<>();
    private final StringBuilder skipped = new StringBuilder();

    LogZip(ReportScrub scrub) { this.scrub = scrub; }

    LogZip add(String name, String text) {
        parts.add(new Part(name, null, text.getBytes(StandardCharsets.UTF_8), WHOLE));
        return this;
    }

    /** `max`: a larger one is only named in skipped.txt. */
    LogZip add(String name, File file, int kind, long max) {
        if (!file.isFile()) return this;
        if (file.length() > max) skip(skipped, name, file.length(), "");
        else parts.add(new Part(name, file, null, kind));
        return this;
    }

    /** Named in skipped.txt alone. */
    LogZip leaveOut(String name, File file) {
        skip(skipped, name, file.length(), "");
        return this;
    }

    private static void skip(StringBuilder out, String name, long length, String why) {
        out.append(name).append(" (").append(length >= 1 << 20 ? (length >> 20) + " MB" : (length + 1023 >> 10) + " KB").append(why).append(")\n");
    }

    /** `limit`: the zip's size in bytes, 0 for none. */
    void write(File zip, long limit) throws IOException {
        for (int i = 0; ; ++i) {
            final boolean last = i == CAPS.length - 1;
            if (attempt(zip, limit, i > 0, CAPS[i][0] * 1024L, CAPS[i][1] * 1024L, last) || last) return;
        }
    }

    /** False: over the limit. `strict`: whatever would go over it is left out instead. */
    private boolean attempt(File zip, long limit, boolean noShaders, long older, long newest, boolean strict) throws IOException {
        final StringBuilder left = new StringBuilder(skipped);
        try (Count count = new Count(new FileOutputStream(zip)); ZipOutputStream out = new ZipOutputStream(count)) {
            for (Part p : parts) {
                final long length = p.file == null ? p.data.length : p.file.length();
                long cap = p.kind == OLDER ? older : p.kind == NEWEST ? newest : 0;
                // What it takes at worst: nothing in a zip grows by more than a thousandth, and its name is in there twice.
                final long room = !strict || limit <= 0 ? Long.MAX_VALUE : (limit - 64 * 1024 - count.written - 2L * p.name.length() - 512) * 1000 / 1001;
                if (cap > room) cap = room;
                if (noShaders && p.kind == SHADERS || (cap > 0 ? Math.min(cap, length) : length) > room || room < 4096) {
                    skip(left, p.name, length, ", over the limit");
                    continue;
                }
                put(out, p, length, cap, left);
                if (!strict && limit > 0 && count.written > limit) return false;
            }
            if (left.length() > 0) put(out, new Part(SKIPPED, null, left.toString().getBytes(StandardCharsets.UTF_8), WHOLE), left.length(), 0, left);
            out.finish();
            return limit <= 0 || count.written <= limit;
        }
    }

    private void put(ZipOutputStream out, Part p, long length, long cap, StringBuilder left) throws IOException {
        // The game's own memory (crash/mem1.bin): nothing of the player's, and far too much to look through.
        final boolean plain = p.kind == SHADERS || p.name.endsWith(".bin"), text = !plain && isText(p);
        final boolean shorter = cap > 0 && length > cap;
        if (shorter && !text) {
            skip(left, p.name, length, ", over the limit");
            return;
        }
        InputStream in;
        try {
            in = shorter ? ends(p.file, length, cap) : p.file != null ? new BufferedInputStream(new FileInputStream(p.file)) : new ByteArrayInputStream(p.data);
        } catch (IOException e) {  // gone meanwhile, or not to be read: the rest is worth sending all the same
            skip(left, p.name, length, ", can't be read");
            return;
        }
        out.putNextEntry(new ZipEntry(p.name));
        try (InputStream from = in) {
            if (text) scrub.text(from, out);
            else if (plain) copy(from, out);
            else scrub.binary(from, out);
        }
        out.closeEntry();
        if (shorter) skip(left, p.name, length, ", shortened to " + (cap >> 10) + " KB");
    }

    private static boolean isText(Part p) throws IOException {
        if (p.file == null) return true;
        final byte[] head = new byte[8192];
        int n = 0;
        try (InputStream in = new FileInputStream(p.file)) {
            for (int got; n < head.length && (got = in.read(head, n, head.length - n)) > 0; ) n += got;
        } catch (IOException e) {
            return true;
        }
        for (int i = 0; i < n; ++i) if (head[i] == 0) return false;
        return true;
    }

    /** The first quarter of `cap` and the rest from the file's end, both cut between two lines. */
    private static InputStream ends(File file, long length, long cap) throws IOException {
        final byte[] first = new byte[(int) (cap / 4)], end = new byte[(int) (cap - first.length)];
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            in.readFully(first);
            in.seek(length - end.length);
            in.readFully(end);
        }
        int a = first.length, b = 0;
        while (a > 0 && first[a - 1] != '\n') --a;
        while (b < end.length && end[b] != '\n') ++b;
        if (a == 0) a = first.length;  // one endless line
        b = b == end.length ? 0 : b + 1;
        final ByteArrayOutputStream out = new ByteArrayOutputStream((int) cap + 64);
        out.write(first, 0, a);
        out.write(("\n... " + (length - a - (end.length - b) >> 10) + " KB left out ...\n").getBytes(StandardCharsets.UTF_8));
        out.write(end, b, end.length - b);
        return new ByteArrayInputStream(out.toByteArray());
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        final byte[] buffer = new byte[64 << 10];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
    }

    private static final class Count extends OutputStream {
        private final OutputStream to;
        long written;

        Count(OutputStream to) { this.to = to; }
        @Override public void write(int b) throws IOException { to.write(b); ++written; }
        @Override public void write(byte[] b, int from, int n) throws IOException { to.write(b, from, n); written += n; }
        @Override public void close() throws IOException { to.close(); }
    }
}
