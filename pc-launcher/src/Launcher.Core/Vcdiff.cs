namespace SB3Utage.Launcher;

/// <summary>
/// VCDIFF (RFC 3284) decoder for the launcher's patches, ported from the Android app's Vcdiff.java: as
/// xdelta3 3.1 writes them with -S none -A (no secondary compression, no application header, per-window
/// Adler-32, copies from the source file only). One game file at a time, all in memory.
/// </summary>
public static class Vcdiff
{
    private const int NOOP = 0, ADD = 1, RUN = 2, COPY = 3;
    private const int S_NEAR = 4, S_SAME = 3;
    // The default code table (RFC 3284 5.6): type1, size1, mode1, type2, size2, mode2.
    private static readonly byte[][] Table = BuildTable();

    private static byte[][] BuildTable()
    {
        var t = new byte[256][];
        var i = 0;
        t[i++] = new byte[] { RUN, 0, 0, NOOP, 0, 0 };
        t[i++] = new byte[] { ADD, 0, 0, NOOP, 0, 0 };
        for (var s = 1; s <= 17; s++) t[i++] = new byte[] { ADD, (byte)s, 0, NOOP, 0, 0 };
        for (var m = 0; m < 9; m++)
        {
            t[i++] = new byte[] { COPY, 0, (byte)m, NOOP, 0, 0 };
            for (var s = 4; s <= 18; s++) t[i++] = new byte[] { COPY, (byte)s, (byte)m, NOOP, 0, 0 };
        }
        for (var m = 0; m < 6; m++)
            for (var a = 1; a <= 4; a++)
                for (var c = 4; c <= 6; c++) t[i++] = new byte[] { ADD, (byte)a, 0, COPY, (byte)c, (byte)m };
        for (var m = 6; m < 9; m++)
            for (var a = 1; a <= 4; a++) t[i++] = new byte[] { ADD, (byte)a, 0, COPY, 4, (byte)m };
        for (var m = 0; m < 9; m++) t[i++] = new byte[] { COPY, 4, (byte)m, ADD, 1, 0 };
        if (i != 256) throw new InvalidOperationException("code table " + i);
        return t;
    }

    /// <summary>`patch` applied to `source`: the new file, `size` bytes. Thrown when the patch is damaged.</summary>
    public static byte[] Decode(byte[] source, byte[] patch, int size) => Decode(source, patch, patch.Length, size);

    /// <summary>As Decode, the patch being the first `patchLength` bytes of `patch` (a pooled buffer).</summary>
    public static byte[] Decode(byte[] source, byte[] patch, int patchLength, int size)
    {
        if (patchLength < 0 || patchLength > patch.Length) throw new ArgumentOutOfRangeException(nameof(patchLength));
        var p = 0;
        int U8()
        {
            if (p >= patchLength) throw Damaged("truncated");
            return patch[p++];
        }
        long Varint()
        {
            long v = 0;
            int c;
            do { c = U8(); v = (v << 7) | (uint)(c & 0x7F); } while ((c & 0x80) != 0);
            return v;
        }

        if (U8() != 0xD6 || U8() != 0xC3 || U8() != 0xC4 || U8() != 0) throw Damaged("header");
        var hdr = U8();
        if ((hdr & 1) != 0) throw Damaged("secondary compression");
        if ((hdr & 2) != 0) throw Damaged("code table");
        if ((hdr & 4) != 0) p += (int)Varint();  // application header
        var output = new byte[size];
        var near = new int[S_NEAR];
        var same = new int[S_SAME * 256];
        var written = 0;
        while (p < patchLength)
        {
            var wi = U8();
            if ((wi & 2) != 0) throw Damaged("VCD_TARGET");
            int srcLen = 0, srcPos = 0;
            if ((wi & 1) != 0)
            {
                srcLen = (int)Varint();
                srcPos = (int)Varint();
                if (srcPos < 0 || srcLen < 0 || (long)srcPos + srcLen > source.Length) throw Damaged("source window");
            }
            Varint();  // the length of the delta encoding
            var tgtLen = (int)Varint();
            if (U8() != 0) throw Damaged("compressed sections");
            int dataLen = (int)Varint(), instLen = (int)Varint(), addrLen = (int)Varint();
            long sum = (wi & 4) != 0 ? ((long)U8() << 24) | ((long)U8() << 16) | ((long)U8() << 8) | (long)U8() : -1;
            int dp = p, ip = dp + dataLen, ap = ip + instLen;
            int instEnd = ap, end = ap + addrLen;
            if (dataLen < 0 || instLen < 0 || addrLen < 0 || tgtLen < 0 || end > patchLength || end < dp
                || (long)written + tgtLen > size)
            {
                throw Damaged("window size");
            }
            Array.Clear(near);
            Array.Clear(same);
            var @base = written;  // the window's first byte in `output`
            int nextSlot = 0, t = 0;
            while (ip < instEnd)
            {
                var e = Table[patch[ip++]];
                for (var half = 0; half < 2; half++)
                {
                    int type = e[half * 3], mode = e[half * 3 + 2];
                    int n = e[half * 3 + 1];
                    if (type == NOOP) continue;
                    if (n == 0)
                    {  // the size follows in the instruction section
                        long v = 0;
                        int c;
                        do
                        {
                            if (ip >= instEnd) throw Damaged("instruction size");
                            c = patch[ip++];
                            v = (v << 7) | (uint)(c & 0x7F);
                        } while ((c & 0x80) != 0);
                        n = (int)v;
                    }
                    if (n < 0 || t + n > tgtLen) throw Damaged("instruction size");
                    if (type == ADD)
                    {
                        if (dp + n > instEnd - instLen) throw Damaged("data size");
                        Buffer.BlockCopy(patch, dp, output, @base + t, n);
                        dp += n;
                        t += n;
                    }
                    else if (type == RUN)
                    {
                        if (dp >= instEnd - instLen) throw Damaged("data size");
                        Array.Fill(output, patch[dp++], @base + t, n);
                        t += n;
                    }
                    else
                    {  // COPY: the address (RFC 3284 5.4)
                        var here = srcLen + t;
                        int a;
                        if (mode < 2 + S_NEAR)
                        {
                            long v = 0;
                            int c;
                            do
                            {
                                if (ap >= end) throw Damaged("copy address");
                                c = patch[ap++];
                                v = (v << 7) | (uint)(c & 0x7F);
                            } while ((c & 0x80) != 0);
                            a = mode == 0 ? (int)v : mode == 1 ? here - (int)v : near[mode - 2] + (int)v;
                        }
                        else
                        {
                            if (ap >= end) throw Damaged("copy address");
                            a = same[(mode - 2 - S_NEAR) * 256 + patch[ap++]];
                        }
                        near[nextSlot] = a;
                        nextSlot = (nextSlot + 1) % S_NEAR;
                        if (a < 0 || a >= here) throw Damaged("copy address");
                        same[a % (S_SAME * 256)] = a;
                        if (a < srcLen)
                        {  // from the source segment, maybe on into the target
                            var k = Math.Min(n, srcLen - a);
                            Buffer.BlockCopy(source, srcPos + a, output, @base + t, k);
                            t += k;
                            n -= k;
                            a = srcLen;
                        }
                        var from = @base + a - srcLen;  // from this window's output: may overlap
                        for (var k = 0; k < n; k++) output[@base + t + k] = output[from + k];
                        t += n;
                    }
                }
            }
            if (t != tgtLen || dp != instEnd - instLen || ap != end) throw Damaged("window end");
            if (sum >= 0 && Adler32(output, @base, tgtLen) != sum) throw Damaged("window checksum");
            written += tgtLen;
            p = end;
        }
        if (written != size) throw Damaged("size");
        return output;
    }

    private static long Adler32(byte[] bytes, int start, int length)
    {
        uint a = 1, s = 0;
        var i = start;
        var stop = start + length;
        while (i < stop)
        {
            var chunk = Math.Min(stop, i + 3800);
            for (; i < chunk; i++)
            {
                a += bytes[i];
                s += a;
            }
            a %= 65521;
            s %= 65521;
        }
        return ((long)s << 16) | a;
    }

    private static IOException Damaged(string what) => new("damaged patch (" + what + ")");
}
