using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.IO.Compression;
using System.Runtime.ExceptionServices;
using System.Text;

namespace SB3Utage.Launcher;

/// <summary>
/// An MT Framework ARC, version 7 as the Wii game stores them (big-endian): "\0CRA", u16 version, u16 count, then per
/// member an 80-byte entry (name[64], u32 type hash, u32 stored size, u32 (size &lt;&lt; 3 | flags), u32 offset) and
/// the members' zlib streams. Mods (ModLayer, docs/sb3umod-spec.md) change members: an untouched member keeps its
/// stream byte for byte, a changed one is deflated again, to the same bytes as the Android app's (ArcDeflate). One file at
/// a time, in memory (the largest is ~8 MB). Ported from the Android app's ArcFile.java.
/// </summary>
public sealed class ArcFile
{
    public const int EntrySize = 80, NameSize = 64;

    public sealed class Member
    {
        public readonly string Name;
        public readonly uint Type;
        public int Flags;
        /// <summary>Decompressed.</summary>
        public long Size;
        private byte[]? source;  // the file the stream is in (untouched member)
        private int offset, length;
        private byte[]? data;    // the new content, decompressed (a changed member); null: the stream as it is

        public Member(string name, uint type, int flags)
        {
            Name = name;
            Type = type;
            Flags = flags;
        }

        internal Member(string name, uint type, int flags, long size, byte[] source, int offset, int length) : this(name, type, flags)
        {
            Size = size;
            this.source = source;
            this.offset = offset;
            this.length = length;
        }

        public string Key => ArcFile.Key(Name, Type);

        /// <summary>Whether Key is `key`, without making it: a merge asks every member of an ARC for every one it changes.</summary>
        public bool Is(string key)
        {
            var n = Name.Length;
            if (key.Length != n + 9 || key[n] != ':' || !key.StartsWith(Name, StringComparison.Ordinal)) return false;
            for (var i = 0; i < 8; ++i) if (key[n + 1 + i] != "0123456789abcdef"[(int)(Type >> (28 - 4 * i)) & 15]) return false;
            return true;
        }

        /// <summary>Changed: written deflated anew.</summary>
        public bool Changed => data != null;

        /// <summary>The stream's length as stored (an untouched member).</summary>
        public int StoredLength => length;

        /// <summary>Its new content, `flags` for its entry.</summary>
        public void Set(byte[] content, int flags)
        {
            data = content;
            Size = content.Length;
            Flags = flags & 7;
            source = null;
        }

        /// <summary>The stream as stored, when neither is changed.</summary>
        public bool SameStream(Member other)
        {
            if (data != null || other.data != null || length != other.length) return false;
            return source.AsSpan(offset, length).SequenceEqual(other.source.AsSpan(other.offset, other.length));
        }

        /// <summary>The decompressed content.</summary>
        public byte[] Content() => data ?? Inflate(source!, offset, length, Size, Name);

        internal void WriteStream(Stream output, byte[]? deflated)
        {
            if (deflated != null) output.Write(deflated);
            else output.Write(source!, offset, length);
        }

        internal byte[]? NewContent => data;
    }

    public int Version;
    public readonly List<Member> Members = new();

    /// <summary>A member's identity in a mod: its name and type ("motion\\pl008\\pl008:76820d81").</summary>
    public static string Key(string name, uint type) => name + ":" + type.ToString("x8");

    public static bool IsArc(byte[]? file) =>
        file != null && file.Length >= 8 && file[0] == 0 && file[1] == 'C' && file[2] == 'R' && file[3] == 'A';

    /// <summary>The ARC in `file` (kept: untouched members point into it).</summary>
    public static ArcFile Parse(byte[] file)
    {
        if (!IsArc(file)) throw new InvalidDataException("not an MT ARC");
        var arc = new ArcFile { Version = BinaryPrimitives.ReadUInt16BigEndian(file.AsSpan(4)) };
        int count = BinaryPrimitives.ReadUInt16BigEndian(file.AsSpan(6));
        if (8L + (long)count * EntrySize > file.Length) throw new InvalidDataException("ARC table cut short");
        for (var i = 0; i < count; ++i)
        {
            var e = 8 + i * EntrySize;
            var end = e;
            while (end < e + NameSize && file[end] != 0) ++end;
            var name = Encoding.Latin1.GetString(file, e, end - e);
            var type = BinaryPrimitives.ReadUInt32BigEndian(file.AsSpan(e + 64));
            long stored = BinaryPrimitives.ReadUInt32BigEndian(file.AsSpan(e + 68));
            long word = BinaryPrimitives.ReadUInt32BigEndian(file.AsSpan(e + 72));
            long offset = BinaryPrimitives.ReadUInt32BigEndian(file.AsSpan(e + 76));
            if (offset + stored > file.Length) throw new InvalidDataException("ARC member past the end: " + name);
            arc.Members.Add(new Member(name, type, (int)(word & 7), word >> 3, file, (int)offset, (int)stored));
        }
        return arc;
    }

    /// <summary>The member with this identity, or null.</summary>
    public Member? Find(string key)
    {
        foreach (var m in Members) if (m.Is(key)) return m;
        return null;
    }

    public int IndexOf(string key)
    {
        for (var i = 0; i < Members.Count; ++i) if (Members[i].Is(key)) return i;
        return -1;
    }

    /// <summary>A new member at `index` (its content and flags set).</summary>
    public Member Insert(int index, string name, uint type, int flags, byte[] content)
    {
        var m = new Member(name, type, flags);
        m.Set(content, flags);
        Members.Insert(index, m);
        return m;
    }

    /// <summary>The whole file: the header, the table, then the streams in member order, no padding.</summary>
    public byte[] ToBytes()
    {
        using var output = new MemoryStream();
        Write(output);
        return output.ToArray();
    }

    public void Write(Stream output)
    {
        var count = Members.Count;
        if (count > 0xFFFF) throw new InvalidDataException("too many ARC members");
        var streams = Pack();
        var table = new byte[8 + count * EntrySize];
        table[1] = (byte)'C';
        table[2] = (byte)'R';
        table[3] = (byte)'A';
        BinaryPrimitives.WriteUInt16BigEndian(table.AsSpan(4), (ushort)Version);
        BinaryPrimitives.WriteUInt16BigEndian(table.AsSpan(6), (ushort)count);
        long offset = table.Length;
        for (var i = 0; i < count; ++i)
        {
            var m = Members[i];
            var name = Encoding.Latin1.GetBytes(m.Name);
            if (name.Length >= NameSize) throw new InvalidDataException("ARC member name too long: " + m.Name);
            var e = 8 + i * EntrySize;
            name.CopyTo(table, e);
            long stored = streams[i]?.Length ?? m.StoredLength;
            if (m.Size > 0x1FFFFFFFL) throw new InvalidDataException("ARC member too large: " + m.Name);
            BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 64), m.Type);
            BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 68), (uint)stored);
            BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 72), (uint)((m.Size << 3) | (uint)(m.Flags & 7)));
            BinaryPrimitives.WriteUInt32BigEndian(table.AsSpan(e + 76), (uint)offset);
            offset += stored;
            if (offset > 0xFFFFFFFFL) throw new InvalidDataException("ARC too large");
        }
        output.Write(table);
        for (var i = 0; i < count; ++i) Members[i].WriteStream(output, streams[i]);
    }

    /// <summary>Threads packing one ARC's members. What they write doesn't depend on how many there are.</summary>
    private static readonly int Packers = Math.Clamp(Environment.ProcessorCount / 2, 1, 4);
    /// <summary>Their work arrays, for the next ARC (a layer has hundreds); dropped by DonePacking.</summary>
    private static readonly ConcurrentBag<ArcDeflate> Spare = new();

    public static void DonePacking() => Spare.Clear();

    /// <summary>Zlib, as the game's own members and as the Android app packs them.</summary>
    public static byte[] Deflate(byte[] data)
    {
        if (!Spare.TryTake(out var deflater)) deflater = new ArcDeflate();
        var stream = deflater.Pack(data);
        Spare.Add(deflater);
        return stream;
    }

    /// <summary>The changed members' streams, by index (null: an untouched one).</summary>
    private byte[]?[] Pack()
    {
        var streams = new byte[]?[Members.Count];
        var changed = Enumerable.Range(0, streams.Length).Where(i => Members[i].Changed).ToList();
        // Small ones aren't worth a thread.
        if (changed.Sum(i => Members[i].Size) < 64 << 10)
        {
            foreach (var i in changed) streams[i] = Deflate(Members[i].NewContent!);
            return streams;
        }
        try
        {
            Parallel.ForEach(changed, new ParallelOptions { MaxDegreeOfParallelism = Packers }, i => streams[i] = Deflate(Members[i].NewContent!));
        }
        catch (AggregateException e) when (e.InnerException != null)
        {
            ExceptionDispatchInfo.Capture(e.InnerException).Throw();
        }
        return streams;
    }

    /// <summary>
    /// A member's stream inflated to `size` bytes. A stream that is not zlib but already `size` bytes long is stored as
    /// it is (the game's packer does that for a few small members).
    /// </summary>
    public static byte[] Inflate(byte[] src, int offset, int length, long size, string name)
    {
        if (size > Array.MaxLength) throw new InvalidDataException("ARC member too large: " + name);
        var output = new byte[size];
        var ok = false;
        try
        {
            using var zlib = new ZLibStream(new MemoryStream(src, offset, length, writable: false), CompressionMode.Decompress);
            var done = zlib.ReadAtLeast(output, output.Length, throwOnEndOfStream: false);
            // Nothing may be left over: the stream must end here.
            ok = done == output.Length && zlib.ReadByte() < 0;
        }
        catch (InvalidDataException)
        {
            ok = false;
        }
        if (ok) return output;
        if (length == size)
        {
            Buffer.BlockCopy(src, offset, output, 0, length);
            return output;
        }
        throw new InvalidDataException("ARC member damaged: " + name);
    }
}
