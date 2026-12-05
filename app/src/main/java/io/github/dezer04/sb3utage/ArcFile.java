package io.github.dezer04.sb3utage;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * An MT Framework ARC, version 7 as the Wii game stores them (big-endian): "\0CRA", u16 version, u16 count, then
 * per member an 80-byte entry (name[64], u32 type hash, u32 stored size, u32 (size << 3 | flags), u32 offset) and
 * the members' zlib streams. Mods (ModLayer, docs/sb3umod-spec.md) change members: an untouched member keeps its
 * stream byte for byte, a changed one is deflated again. One file at a time, in memory (the largest is ~8 MB).
 * Plain Java: the PC test harness runs it as it is.
 */
final class ArcFile {
    static final int ENTRY_SIZE = 80, NAME_SIZE = 64;
    /** Zlib level for the members a mod changed: any level reads the same in the game. */
    static int deflateLevel = Deflater.DEFAULT_COMPRESSION;

    static final class Member {
        final String name;
        final int type;
        int flags;
        long size;            // decompressed
        private byte[] source;  // the file the stream is in (untouched member)
        private int offset, length;
        private byte[] data;    // the new content, decompressed (a changed member); null: the stream as it is

        Member(String name, int type, int flags) {
            this.name = name;
            this.type = type;
            this.flags = flags;
        }

        String key() { return ArcFile.key(name, type); }

        /** Changed: written deflated anew. */
        boolean changed() { return data != null; }

        /** Its new content, `flags` for its entry. */
        void set(byte[] content, int flags) {
            data = content;
            size = content.length;
            this.flags = flags & 7;
            source = null;
        }

        /** The stream as stored, when not changed. */
        boolean sameStream(Member other) {
            if (data != null || other.data != null || length != other.length) return false;
            for (int i = 0; i < length; ++i) if (source[offset + i] != other.source[other.offset + i]) return false;
            return true;
        }

        /** The decompressed content. */
        byte[] content() throws IOException {
            if (data != null) return data;
            return inflate(source, offset, length, size, name);
        }
    }

    int version;
    final List<Member> members = new ArrayList<>();

    /** A member's identity in a mod: its name and type ("motion\\pl008\\pl008:76820d81"). */
    static String key(String name, int type) {
        return name + ":" + String.format(Locale.ROOT, "%08x", type);
    }

    static boolean isArc(byte[] file) {
        return file != null && file.length >= 8 && file[0] == 0 && file[1] == 'C' && file[2] == 'R' && file[3] == 'A';
    }

    /** The ARC in `file` (kept: untouched members point into it). */
    static ArcFile parse(byte[] file) throws IOException {
        if (!isArc(file)) throw new IOException("not an MT ARC");
        final ArcFile arc = new ArcFile();
        arc.version = u16(file, 4);
        final int count = u16(file, 6);
        if (8L + (long) count * ENTRY_SIZE > file.length) throw new IOException("ARC table cut short");
        for (int i = 0; i < count; ++i) {
            final int e = 8 + i * ENTRY_SIZE;
            int end = e;
            while (end < e + NAME_SIZE && file[end] != 0) ++end;
            final String name = new String(file, e, end - e, StandardCharsets.ISO_8859_1);
            final int type = s32(file, e + 64);
            final long stored = s32(file, e + 68) & 0xFFFFFFFFL;
            final long word = s32(file, e + 72) & 0xFFFFFFFFL;
            final long offset = s32(file, e + 76) & 0xFFFFFFFFL;
            if (offset + stored > file.length) throw new IOException("ARC member past the end: " + name);
            final Member m = new Member(name, type, (int) (word & 7));
            m.size = word >>> 3;
            m.source = file;
            m.offset = (int) offset;
            m.length = (int) stored;
            arc.members.add(m);
        }
        return arc;
    }

    /** The member with this identity, or null. */
    Member find(String key) {
        for (Member m : members) if (m.key().equals(key)) return m;
        return null;
    }

    int indexOf(String key) {
        for (int i = 0; i < members.size(); ++i) if (members.get(i).key().equals(key)) return i;
        return -1;
    }

    /** A new member at `index` (its content and flags set). */
    Member insert(int index, String name, int type, int flags, byte[] content) {
        final Member m = new Member(name, type, flags);
        m.set(content, flags);
        members.add(index, m);
        return m;
    }

    /** The whole file: the header, the table, then the streams in member order, no padding. */
    byte[] toBytes() throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        write(out);
        return out.toByteArray();
    }

    void write(OutputStream out) throws IOException {
        final int count = members.size();
        if (count > 0xFFFF) throw new IOException("too many ARC members");
        final byte[][] streams = new byte[count][];
        for (int i = 0; i < count; ++i) {
            final Member m = members.get(i);
            if (m.data != null) streams[i] = deflate(m.data);
        }
        final byte[] table = new byte[8 + count * ENTRY_SIZE];
        table[1] = 'C';
        table[2] = 'R';
        table[3] = 'A';
        put16(table, 4, version);
        put16(table, 6, count);
        long offset = table.length;
        for (int i = 0; i < count; ++i) {
            final Member m = members.get(i);
            final byte[] name = m.name.getBytes(StandardCharsets.ISO_8859_1);
            if (name.length >= NAME_SIZE) throw new IOException("ARC member name too long: " + m.name);
            final int e = 8 + i * ENTRY_SIZE;
            System.arraycopy(name, 0, table, e, name.length);
            final long stored = streams[i] != null ? streams[i].length : m.length;
            if (m.size > 0x1FFFFFFFL) throw new IOException("ARC member too large: " + m.name);
            put32(table, e + 64, m.type);
            put32(table, e + 68, (int) stored);
            put32(table, e + 72, (int) ((m.size << 3) | (m.flags & 7)));
            put32(table, e + 76, (int) offset);
            offset += stored;
            if (offset > 0xFFFFFFFFL) throw new IOException("ARC too large");
        }
        out.write(table);
        for (int i = 0; i < count; ++i) {
            final Member m = members.get(i);
            if (streams[i] != null) out.write(streams[i]);
            else out.write(m.source, m.offset, m.length);
        }
    }

    static byte[] deflate(byte[] data) {
        final Deflater deflater = new Deflater(deflateLevel);
        try {
            deflater.setInput(data);
            deflater.finish();
            final ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, data.length / 2));
            final byte[] buffer = new byte[1 << 16];
            while (!deflater.finished()) {
                final int n = deflater.deflate(buffer);
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } finally {
            deflater.end();
        }
    }

    /**
     * A member's stream inflated to `size` bytes. A stream that is not zlib but already `size` bytes long is stored
     * as it is (the game's packer does that for a few small members).
     */
    static byte[] inflate(byte[] src, int offset, int length, long size, String name) throws IOException {
        if (size > Integer.MAX_VALUE - 16) throw new IOException("ARC member too large: " + name);
        final byte[] out = new byte[(int) size];
        final Inflater inflater = new Inflater();
        boolean ok = false;
        try {
            inflater.setInput(src, offset, length);
            int done = 0;
            while (done < out.length && !inflater.finished()) {
                final int n = inflater.inflate(out, done, out.length - done);
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) break;
                done += n;
            }
            if (done == out.length) {
                // Nothing may be left over: the stream must end here.
                if (!inflater.finished()) {
                    final byte[] probe = new byte[1];
                    ok = inflater.inflate(probe) == 0 && (inflater.finished() || inflater.needsInput());
                } else {
                    ok = true;
                }
            }
        } catch (DataFormatException e) {
            ok = false;
        } finally {
            inflater.end();
        }
        if (ok) return out;
        if (length == size) {
            System.arraycopy(src, offset, out, 0, length);
            return out;
        }
        throw new IOException("ARC member damaged: " + name);
    }

    private static int u16(byte[] b, int p) {
        return ((b[p] & 0xFF) << 8) | (b[p + 1] & 0xFF);
    }

    private static int s32(byte[] b, int p) {
        return ((b[p] & 0xFF) << 24) | ((b[p + 1] & 0xFF) << 16) | ((b[p + 2] & 0xFF) << 8) | (b[p + 3] & 0xFF);
    }

    private static void put16(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 8);
        b[p + 1] = (byte) v;
    }

    private static void put32(byte[] b, int p, int v) {
        b[p] = (byte) (v >>> 24);
        b[p + 1] = (byte) (v >>> 16);
        b[p + 2] = (byte) (v >>> 8);
        b[p + 3] = (byte) v;
    }
}
