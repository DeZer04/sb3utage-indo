namespace SB3Utage.Launcher;

/// <summary>
/// zlib's compression at level 6, for the ARC members a mod changed: the Android app's ArcDeflate.java line by line, the
/// same stream for the same bytes. .NET's own (ZLibStream) packs them differently, and from one .NET to the next; phones
/// and PCs with the same mods must have the same ARCs, which co-op compares (and the game's memory feels). The algorithm
/// and the numbers are zlib's deflate_slow and trees.c, so the size is zlib's too. Never change what it writes without
/// raising ModLayer.Merge, here and in the app. One object per thread.
/// </summary>
internal sealed class ArcDeflate
{
    private const int GOOD = 8, LAZY = 16, NICE = 128, CHAIN = 128;  // level 6
    private const int WINDOW = 1 << 15, WMASK = WINDOW - 1, HASH = 1 << 15, HMASK = HASH - 1;
    private const int MIN = 3, MAX = 258, MAX_DIST = WINDOW - MAX - MIN - 1, TOO_FAR = 4096;
    private const int SYMBOLS = (1 << 14) - 1;  // in one block

    private const int LITERALS = 256, END = 256, LENGTHS = 29, L_CODES = LITERALS + 1 + LENGTHS, D_CODES = 30, BL_CODES = 19;
    private const int HEAP = 2 * L_CODES + 1;
    private static readonly int[] L_EXTRA = { 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0 };
    private static readonly int[] D_EXTRA = { 0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13 };
    private static readonly int[] BL_EXTRA = { 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 3, 7 };
    private static readonly int[] BL_ORDER = { 16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15 };
    private static readonly int[] L_CODE = new int[256], L_BASE = new int[LENGTHS];  // of a length - 3
    private static readonly int[] D_CODE = new int[512], D_BASE = new int[D_CODES];  // of a distance - 1
    private static readonly int[] FIXED_L_LEN = new int[L_CODES + 2], FIXED_L_CODE = new int[L_CODES + 2];
    private static readonly int[] FIXED_D_LEN = new int[D_CODES], FIXED_D_CODE = new int[D_CODES];

    static ArcDeflate()
    {
        int n = 0;
        for (int c = 0; c < LENGTHS - 1; ++c)
        {
            L_BASE[c] = n;
            for (int i = 0; i < 1 << L_EXTRA[c]; ++i) L_CODE[n++] = c;
        }
        L_CODE[255] = LENGTHS - 1;  // 258 has its own code; its base stays 0, as nothing follows it
        int d = 0;
        for (int c = 0; c < 16; ++c)
        {
            D_BASE[c] = d;
            for (int i = 0; i < 1 << D_EXTRA[c]; ++i) D_CODE[d++] = c;
        }
        d >>= 7;
        for (int c = 16; c < D_CODES; ++c)
        {
            D_BASE[c] = d << 7;
            for (int i = 0; i < 1 << (D_EXTRA[c] - 7); ++i) D_CODE[256 + d++] = c;
        }
        for (int i = 0; i < FIXED_L_LEN.Length; ++i) FIXED_L_LEN[i] = i <= 143 ? 8 : i <= 255 ? 9 : i <= 279 ? 7 : 8;
        int[] count = new int[16];
        foreach (var l in FIXED_L_LEN) ++count[l];
        codes(FIXED_L_LEN, FIXED_L_CODE, L_CODES + 1, count);
        for (int i = 0; i < D_CODES; ++i)
        {
            FIXED_D_LEN[i] = 5;
            FIXED_D_CODE[i] = reverse(i, 5);
        }
    }

    private static int distCode(int dist) { return dist < 256 ? D_CODE[dist] : D_CODE[256 + (dist >>> 7)]; }

    private readonly int[] head = new int[HASH], prev = new int[WINDOW];
    private readonly byte[] symLength = new byte[SYMBOLS];
    private readonly ushort[] symDist = new ushort[SYMBOLS];
    private int symbols;

    /// <summary>The symbols of one alphabet: how often each comes, its code and the code's length.</summary>
    private sealed class Tree
    {
        public readonly int[] freq, code, len, dad, extra;
        public readonly int[]? fixedLengths;
        public readonly int size, extraBase, maxLength;
        public int maxCode;

        public Tree(int size, int[] extra, int extraBase, int maxLength, int[]? fixedLengths)
        {
            this.size = size;
            this.extra = extra;
            this.extraBase = extraBase;
            this.maxLength = maxLength;
            this.fixedLengths = fixedLengths;
            freq = new int[2 * size + 1];
            code = new int[2 * size + 1];
            len = new int[2 * size + 2];
            dad = new int[2 * size + 1];
        }
    }

    private readonly Tree literals = new Tree(L_CODES, L_EXTRA, LITERALS + 1, 15, FIXED_L_LEN);
    private readonly Tree distances = new Tree(D_CODES, D_EXTRA, 0, 15, FIXED_D_LEN);
    private readonly Tree lengths = new Tree(BL_CODES, BL_EXTRA, 0, 7, null);
    private readonly int[] heap = new int[HEAP], depth = new int[HEAP], count = new int[16];
    private int heapLength, heapMax;
    private int optLen, fixedLen;  // the block's bits with its own codes and with the fixed ones

    private byte[] input = Array.Empty<byte>(), output = Array.Empty<byte>();
    private int outLength;
    private long bits;
    private int bitCount;

    /// <summary>`data` as a zlib stream.</summary>
    public byte[] Pack(byte[] data)
    {
        input = data;
        output = new byte[Math.Max(64, data.Length / 2)];
        outLength = 0;
        bits = 0;
        bitCount = 0;
        put(0x78);
        put(0x9C);
        Array.Clear(head);
        startBlock();
        parse();
        windUp();
        int adler = Adler32(data);
        for (int shift = 24; shift >= 0; shift -= 8) put(adler >>> shift);
        byte[] made = output[..outLength];
        input = output = Array.Empty<byte>();
        return made;
    }

    private static int Adler32(byte[] data)
    {
        uint a = 1, b = 0;
        for (int i = 0; i < data.Length;)
        {
            for (int end = Math.Min(data.Length, i + 5552); i < end; ++i)
            {
                a += data[i];
                b += a;
            }
            a %= 65521;
            b %= 65521;
        }
        return (int)(b << 16 | a);
    }

    // --- finding what repeats (deflate_slow) ----------------------------------------------------------

    /// <summary>Puts the string at `at` first in its chain; returns the one that was (0: none, as zlib: the first byte is never found).</summary>
    private int insert(int at)
    {
        int h = ((input[at] & 0xFF) << 10 ^ (input[at + 1] & 0xFF) << 5 ^ (input[at + 2] & 0xFF)) & HMASK;
        int first = head[h];
        prev[at & WMASK] = first;
        head[h] = at;
        return first;
    }

    private int matchStart;

    private int longest(int at, int candidate, int best, int left)
    {
        byte[] b = input;
        int longest = Math.Min(MAX, left), nice = Math.Min(NICE, left);
        int limit = at > MAX_DIST ? at - MAX_DIST : 0;
        int chain = best >= GOOD ? CHAIN >> 2 : CHAIN;
        // `best` may be as long as what is left: then nothing is longer.
        if (best >= longest) return Math.Min(best, left);
        byte end1 = b[at + best - 1], end = b[at + best];
        byte first = b[at], second = b[at + 1];
        do
        {
            if (b[candidate + best] == end && b[candidate + best - 1] == end1 && b[candidate] == first && b[candidate + 1] == second)
            {
                int n = 2;
                while (n < longest && b[candidate + n] == b[at + n]) ++n;
                if (n > best)
                {
                    matchStart = candidate;
                    best = n;
                    if (n >= nice) break;
                    end1 = b[at + best - 1];
                    end = b[at + best];
                }
            }
            candidate = prev[candidate & WMASK];
        } while (candidate > limit && --chain != 0);
        return Math.Min(best, left);
    }

    private void parse()
    {
        int size = input.Length;
        int at = 0, block = 0, length = MIN - 1;
        bool waiting = false;  // the byte before `at` isn't written yet: a longer match may start here
        matchStart = 0;
        while (at < size)
        {
            int left = size - at;
            int first = left >= MIN ? insert(at) : 0;
            int before = length;
            int beforeStart = matchStart;
            length = MIN - 1;
            if (first != 0 && before < LAZY && at - first <= MAX_DIST)
            {
                length = longest(at, first, before, left);
                if (length == MIN && at - matchStart > TOO_FAR) length = MIN - 1;
            }
            if (before >= MIN && length <= before)
            {
                int last = size - MIN;
                bool full = match(at - 1 - beforeStart, before - MIN);
                before -= 2;
                do
                {
                    if (++at <= last) insert(at);
                } while (--before != 0);
                waiting = false;
                length = MIN - 1;
                ++at;
                if (full)
                {
                    endBlock(block, at - block, false);
                    block = at;
                }
            }
            else if (waiting)
            {
                if (literal(input[at - 1]))
                {
                    endBlock(block, at - block, false);
                    block = at;
                }
                ++at;
            }
            else
            {
                waiting = true;
                ++at;
            }
        }
        if (waiting) literal(input[at - 1]);
        endBlock(block, at - block, true);
    }

    private bool literal(byte b)
    {
        symDist[symbols] = 0;
        symLength[symbols++] = b;
        ++literals.freq[b & 0xFF];
        return symbols == SYMBOLS;
    }

    private bool match(int dist, int length)
    {
        symDist[symbols] = (ushort)dist;
        symLength[symbols++] = (byte)length;
        ++literals.freq[L_CODE[length] + LITERALS + 1];
        ++distances.freq[distCode(dist - 1)];
        return symbols == SYMBOLS;
    }

    // --- writing a block (trees.c) --------------------------------------------------------------------

    private void startBlock()
    {
        Array.Clear(literals.freq, 0, L_CODES);
        Array.Clear(distances.freq, 0, D_CODES);
        Array.Clear(lengths.freq, 0, BL_CODES);
        literals.freq[END] = 1;
        optLen = fixedLen = 0;
        symbols = 0;
    }

    private void endBlock(int start, int size, bool last)
    {
        build(literals);
        build(distances);
        int order = lengthTree();
        int best = (optLen + 3 + 7) >>> 3;
        int fixedLengths = (fixedLen + 3 + 7) >>> 3;
        if (fixedLengths <= best) best = fixedLengths;
        if (size + 4 <= best && size <= 0xFFFF)
        {
            send(last ? 1 : 0, 3);
            windUp();
            put(size);
            put(size >>> 8);
            put(~size);
            put(~size >>> 8);
            room(size);
            Buffer.BlockCopy(input, start, output, outLength, size);
            outLength += size;
        }
        else if (fixedLengths == best)
        {
            send((1 << 1) + (last ? 1 : 0), 3);
            sendSymbols(FIXED_L_CODE, FIXED_L_LEN, FIXED_D_CODE, FIXED_D_LEN);
        }
        else
        {
            send((2 << 1) + (last ? 1 : 0), 3);
            send(literals.maxCode + 1 - 257, 5);
            send(distances.maxCode + 1 - 1, 5);
            send(order + 1 - 4, 4);
            for (int i = 0; i <= order; ++i) send(lengths.len[BL_ORDER[i]], 3);
            sendTree(literals);
            sendTree(distances);
            sendSymbols(literals.code, literals.len, distances.code, distances.len);
        }
        startBlock();
    }

    private void sendSymbols(int[] lCode, int[] lLen, int[] dCode, int[] dLen)
    {
        for (int i = 0; i < symbols; ++i)
        {
            int dist = symDist[i] & 0xFFFF;
            int length = symLength[i] & 0xFF;
            if (dist == 0)
            {
                send(lCode[length], lLen[length]);
                continue;
            }
            int c = L_CODE[length];
            send(lCode[c + LITERALS + 1], lLen[c + LITERALS + 1]);
            if (L_EXTRA[c] != 0) send(length - L_BASE[c], L_EXTRA[c]);
            --dist;
            c = distCode(dist);
            send(dCode[c], dLen[c]);
            if (D_EXTRA[c] != 0) send(dist - D_BASE[c], D_EXTRA[c]);
        }
        send(lCode[END], lLen[END]);
    }

    private bool smaller(int[] freq, int n, int m)
    {
        return freq[n] < freq[m] || freq[n] == freq[m] && depth[n] <= depth[m];
    }

    private void down(int[] freq, int k)
    {
        int v = heap[k];
        int j = k << 1;
        while (j <= heapLength)
        {
            if (j < heapLength && smaller(freq, heap[j + 1], heap[j])) ++j;
            if (smaller(freq, v, heap[j])) break;
            heap[k] = heap[j];
            k = j;
            j <<= 1;
        }
        heap[k] = v;
    }

    private void build(Tree t)
    {
        int[] freq = t.freq;
        int max = -1;
        heapLength = 0;
        heapMax = HEAP;
        for (int n = 0; n < t.size; ++n)
        {
            if (freq[n] != 0)
            {
                heap[++heapLength] = max = n;
                depth[n] = 0;
            }
            else
            {
                t.len[n] = 0;
            }
        }
        while (heapLength < 2)  // at least two codes
        {
            int n = heap[++heapLength] = max < 2 ? ++max : 0;
            freq[n] = 1;
            depth[n] = 0;
            --optLen;
            if (t.fixedLengths != null) fixedLen -= t.fixedLengths[n];
        }
        t.maxCode = max;
        for (int n = heapLength / 2; n >= 1; --n) down(freq, n);
        int node = t.size;
        do
        {
            int n = heap[1];
            heap[1] = heap[heapLength--];
            down(freq, 1);
            int m = heap[1];
            heap[--heapMax] = n;
            heap[--heapMax] = m;
            freq[node] = freq[n] + freq[m];
            depth[node] = Math.Max(depth[n], depth[m]) + 1;
            t.dad[n] = t.dad[m] = node;
            heap[1] = node++;
            down(freq, 1);
        } while (heapLength >= 2);
        heap[--heapMax] = heap[1];
        bitLengths(t);
        codes(t.len, t.code, max, count);
    }

    private void bitLengths(Tree t)
    {
        Array.Clear(count);
        int overflow = 0, h = heapMax + 1;
        t.len[heap[heapMax]] = 0;
        for (; h < HEAP; ++h)
        {
            int n = heap[h];
            int l = t.len[t.dad[n]] + 1;
            if (l > t.maxLength)
            {
                l = t.maxLength;
                ++overflow;
            }
            t.len[n] = l;
            if (n > t.maxCode) continue;  // not a leaf
            ++count[l];
            int extra = n >= t.extraBase ? t.extra[n - t.extraBase] : 0;
            optLen += t.freq[n] * (l + extra);
            if (t.fixedLengths != null) fixedLen += t.freq[n] * (t.fixedLengths[n] + extra);
        }
        if (overflow == 0) return;
        do
        {
            int l = t.maxLength - 1;
            while (count[l] == 0) --l;
            --count[l];
            count[l + 1] += 2;
            --count[t.maxLength];
            overflow -= 2;
        } while (overflow > 0);
        for (int l = t.maxLength; l != 0; --l)
        {
            int n = count[l];
            while (n != 0)
            {
                int m = heap[--h];
                if (m > t.maxCode) continue;
                if (t.len[m] != l)
                {
                    optLen += (l - t.len[m]) * t.freq[m];
                    t.len[m] = l;
                }
                --n;
            }
        }
    }

    private static void codes(int[] len, int[] code, int max, int[] count)
    {
        int[] next = new int[16];
        int c = 0;
        for (int l = 1; l <= 15; ++l)
        {
            c = (c + count[l - 1]) << 1;
            next[l] = c;
        }
        for (int n = 0; n <= max; ++n) if (len[n] != 0) code[n] = reverse(next[len[n]]++, len[n]);
    }

    private static int reverse(int code, int length)
    {
        int r = 0;
        for (int i = 0; i < length; ++i) r |= ((code >>> i) & 1) << (length - 1 - i);
        return r;
    }

    /// <summary>Counts what sendTree writes of both alphabets; returns the last entry of BL_ORDER needed.</summary>
    private int lengthTree()
    {
        walk(literals, false);
        walk(distances, false);
        build(lengths);
        int last = BL_CODES - 1;
        while (last >= 3 && lengths.len[BL_ORDER[last]] == 0) --last;
        optLen += 3 * (last + 1) + 5 + 5 + 4;
        return last;
    }

    private void sendTree(Tree t) { walk(t, true); }

    /// <summary>The code lengths of an alphabet in runs: counted (scan_tree) or written (send_tree).</summary>
    private void walk(Tree t, bool write)
    {
        int previous = -1, next = t.len[0], n = 0;
        int most = next == 0 ? 138 : 7, least = next == 0 ? 3 : 4;
        for (int i = 0; i <= t.maxCode; ++i)
        {
            int l = next;
            next = i < t.maxCode ? t.len[i + 1] : -1;  // no run goes past the last one
            if (++n < most && l == next) continue;
            if (n < least)
            {
                if (write) while (n-- != 0) send(lengths.code[l], lengths.len[l]);
                else lengths.freq[l] += n;
            }
            else if (l != 0)
            {
                if (l != previous)
                {
                    if (write) send(lengths.code[l], lengths.len[l]);
                    else ++lengths.freq[l];
                    --n;
                }
                run(16, n - 3, 2, write);
            }
            else if (n <= 10)
            {
                run(17, n - 3, 3, write);
            }
            else
            {
                run(18, n - 11, 7, write);
            }
            n = 0;
            previous = l;
            if (next == 0)
            {
                most = 138;
                least = 3;
            }
            else if (l == next)
            {
                most = 6;
                least = 3;
            }
            else
            {
                most = 7;
                least = 4;
            }
        }
    }

    private void run(int symbol, int extra, int extraBits, bool write)
    {
        if (!write)
        {
            ++lengths.freq[symbol];
            return;
        }
        send(lengths.code[symbol], lengths.len[symbol]);
        send(extra, extraBits);
    }

    // --- bits -----------------------------------------------------------------------------------------

    private void send(int value, int length)
    {
        bits |= (long)value << bitCount;
        bitCount += length;
        if (bitCount >= 32)
        {
            room(4);
            int w = (int)bits;
            output[outLength] = (byte)w;
            output[outLength + 1] = (byte)(w >>> 8);
            output[outLength + 2] = (byte)(w >>> 16);
            output[outLength + 3] = (byte)(w >>> 24);
            outLength += 4;
            bits >>>= 32;
            bitCount -= 32;
        }
    }

    private void windUp()
    {
        for (; bitCount > 0; bitCount -= 8, bits >>>= 8) put((int)bits);
        bits = 0;
        bitCount = 0;
    }

    private void put(int b)
    {
        room(1);
        output[outLength++] = (byte)b;
    }

    private void room(int more)
    {
        if (outLength + more > output.Length) Array.Resize(ref output, Math.Max(outLength + more, output.Length + (output.Length >> 1)));
    }
}
