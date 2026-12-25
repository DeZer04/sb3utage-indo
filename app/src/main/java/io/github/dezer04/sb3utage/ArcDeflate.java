package io.github.dezer04.sb3utage;

import java.util.Arrays;

/**
 * zlib's compression at level 6 in plain Java, for the ARC members a mod changed. The phone's own zlib
 * (java.util.zip.Deflater) packs the same bytes differently from one Android version to the next: two phones with the
 * same mods then have ARCs of other sizes, which co-op compares (and the game's memory feels). This one gives the
 * same stream on every device: the algorithm and the numbers are zlib's deflate_slow and trees.c, so the size is
 * zlib's too. Never change what it writes without raising ModLayer.MERGE. One object per thread.
 */
final class ArcDeflate {
    private static final int GOOD = 8, LAZY = 16, NICE = 128, CHAIN = 128;  // level 6
    private static final int WINDOW = 1 << 15, WMASK = WINDOW - 1, HASH = 1 << 15, HMASK = HASH - 1;
    private static final int MIN = 3, MAX = 258, MAX_DIST = WINDOW - MAX - MIN - 1, TOO_FAR = 4096;
    private static final int SYMBOLS = (1 << 14) - 1;  // in one block

    private static final int LITERALS = 256, END = 256, LENGTHS = 29, L_CODES = LITERALS + 1 + LENGTHS, D_CODES = 30, BL_CODES = 19;
    private static final int HEAP = 2 * L_CODES + 1;
    private static final int[] L_EXTRA = {0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0};
    private static final int[] D_EXTRA = {0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13};
    private static final int[] BL_EXTRA = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 2, 3, 7};
    private static final int[] BL_ORDER = {16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15};
    private static final int[] L_CODE = new int[256], L_BASE = new int[LENGTHS];  // of a length - 3
    private static final int[] D_CODE = new int[512], D_BASE = new int[D_CODES];  // of a distance - 1
    private static final int[] FIXED_L_LEN = new int[L_CODES + 2], FIXED_L_CODE = new int[L_CODES + 2];
    private static final int[] FIXED_D_LEN = new int[D_CODES], FIXED_D_CODE = new int[D_CODES];

    static {
        int n = 0;
        for (int c = 0; c < LENGTHS - 1; ++c) {
            L_BASE[c] = n;
            for (int i = 0; i < 1 << L_EXTRA[c]; ++i) L_CODE[n++] = c;
        }
        L_CODE[255] = LENGTHS - 1;  // 258 has its own code; its base stays 0, as nothing follows it
        int d = 0;
        for (int c = 0; c < 16; ++c) {
            D_BASE[c] = d;
            for (int i = 0; i < 1 << D_EXTRA[c]; ++i) D_CODE[d++] = c;
        }
        d >>= 7;
        for (int c = 16; c < D_CODES; ++c) {
            D_BASE[c] = d << 7;
            for (int i = 0; i < 1 << (D_EXTRA[c] - 7); ++i) D_CODE[256 + d++] = c;
        }
        for (int i = 0; i < FIXED_L_LEN.length; ++i) FIXED_L_LEN[i] = i <= 143 ? 8 : i <= 255 ? 9 : i <= 279 ? 7 : 8;
        final int[] count = new int[16];
        for (int l : FIXED_L_LEN) ++count[l];
        codes(FIXED_L_LEN, FIXED_L_CODE, L_CODES + 1, count);
        for (int i = 0; i < D_CODES; ++i) {
            FIXED_D_LEN[i] = 5;
            FIXED_D_CODE[i] = reverse(i, 5);
        }
    }

    private static int dCode(int dist) { return dist < 256 ? D_CODE[dist] : D_CODE[256 + (dist >>> 7)]; }

    private final int[] head = new int[HASH], prev = new int[WINDOW];
    private final byte[] symLength = new byte[SYMBOLS];
    private final short[] symDist = new short[SYMBOLS];
    private int symbols;

    /** The symbols of one alphabet: how often each comes, its code and the code's length. */
    private static final class Tree {
        final int[] freq, code, len, dad, extra, fixed;
        final int size, extraBase, maxLength;
        int maxCode;

        Tree(int size, int[] extra, int extraBase, int maxLength, int[] fixed) {
            this.size = size;
            this.extra = extra;
            this.extraBase = extraBase;
            this.maxLength = maxLength;
            this.fixed = fixed;
            freq = new int[2 * size + 1];
            code = new int[2 * size + 1];
            len = new int[2 * size + 2];
            dad = new int[2 * size + 1];
        }
    }

    private final Tree literals = new Tree(L_CODES, L_EXTRA, LITERALS + 1, 15, FIXED_L_LEN);
    private final Tree distances = new Tree(D_CODES, D_EXTRA, 0, 15, FIXED_D_LEN);
    private final Tree lengths = new Tree(BL_CODES, BL_EXTRA, 0, 7, null);
    private final int[] heap = new int[HEAP], depth = new int[HEAP], count = new int[16];
    private int heapLength, heapMax;
    private int optLen, fixedLen;  // the block's bits with its own codes and with the fixed ones

    private byte[] in, out;
    private int outLength;
    private long bits;
    private int bitCount;

    /** `data` as a zlib stream. */
    byte[] pack(byte[] data) {
        in = data;
        out = new byte[Math.max(64, data.length / 2)];
        outLength = 0;
        bits = 0;
        bitCount = 0;
        put(0x78);
        put(0x9C);
        Arrays.fill(head, 0);
        startBlock();
        parse();
        windUp();
        final java.util.zip.Adler32 sum = new java.util.zip.Adler32();
        sum.update(data, 0, data.length);
        final int adler = (int) sum.getValue();
        for (int shift = 24; shift >= 0; shift -= 8) put(adler >>> shift);
        final byte[] made = Arrays.copyOf(out, outLength);
        in = out = null;
        return made;
    }

    // --- finding what repeats (deflate_slow) ----------------------------------------------------------

    /** Puts the string at `at` first in its chain; returns the one that was (0: none, as zlib: the first byte is never found). */
    private int insert(int at) {
        final int h = ((in[at] & 0xFF) << 10 ^ (in[at + 1] & 0xFF) << 5 ^ (in[at + 2] & 0xFF)) & HMASK;
        final int first = head[h];
        prev[at & WMASK] = first;
        head[h] = at;
        return first;
    }

    private int matchStart;

    private int longest(int at, int candidate, int best, int left) {
        final byte[] b = in;
        final int longest = Math.min(MAX, left), nice = Math.min(NICE, left);
        final int limit = at > MAX_DIST ? at - MAX_DIST : 0;
        int chain = best >= GOOD ? CHAIN >> 2 : CHAIN;
        // `best` may be as long as what is left: then nothing is longer.
        if (best >= longest) return Math.min(best, left);
        byte end1 = b[at + best - 1], end = b[at + best];
        final byte first = b[at], second = b[at + 1];
        do {
            if (b[candidate + best] == end && b[candidate + best - 1] == end1 && b[candidate] == first && b[candidate + 1] == second) {
                int n = 2;
                while (n < longest && b[candidate + n] == b[at + n]) ++n;
                if (n > best) {
                    matchStart = candidate;
                    best = n;
                    if (n >= nice) break;
                    end1 = b[at + best - 1];
                    end = b[at + best];
                }
            }
            candidate = prev[candidate & WMASK];
        } while (candidate > limit && --chain != 0);
        return Math.min(best, left);
    }

    private void parse() {
        final int size = in.length;
        int at = 0, block = 0, length = MIN - 1;
        boolean waiting = false;  // the byte before `at` isn't written yet: a longer match may start here
        matchStart = 0;
        while (at < size) {
            final int left = size - at;
            final int first = left >= MIN ? insert(at) : 0;
            int before = length;
            final int beforeStart = matchStart;
            length = MIN - 1;
            if (first != 0 && before < LAZY && at - first <= MAX_DIST) {
                length = longest(at, first, before, left);
                if (length == MIN && at - matchStart > TOO_FAR) length = MIN - 1;
            }
            if (before >= MIN && length <= before) {
                final int last = size - MIN;
                final boolean full = match(at - 1 - beforeStart, before - MIN);
                before -= 2;
                do {
                    if (++at <= last) insert(at);
                } while (--before != 0);
                waiting = false;
                length = MIN - 1;
                ++at;
                if (full) {
                    endBlock(block, at - block, false);
                    block = at;
                }
            } else if (waiting) {
                if (literal(in[at - 1])) {
                    endBlock(block, at - block, false);
                    block = at;
                }
                ++at;
            } else {
                waiting = true;
                ++at;
            }
        }
        if (waiting) literal(in[at - 1]);
        endBlock(block, at - block, true);
    }

    private boolean literal(byte b) {
        symDist[symbols] = 0;
        symLength[symbols++] = b;
        ++literals.freq[b & 0xFF];
        return symbols == SYMBOLS;
    }

    private boolean match(int dist, int length) {
        symDist[symbols] = (short) dist;
        symLength[symbols++] = (byte) length;
        ++literals.freq[L_CODE[length] + LITERALS + 1];
        ++distances.freq[dCode(dist - 1)];
        return symbols == SYMBOLS;
    }

    // --- writing a block (trees.c) --------------------------------------------------------------------

    private void startBlock() {
        Arrays.fill(literals.freq, 0, L_CODES, 0);
        Arrays.fill(distances.freq, 0, D_CODES, 0);
        Arrays.fill(lengths.freq, 0, BL_CODES, 0);
        literals.freq[END] = 1;
        optLen = fixedLen = 0;
        symbols = 0;
    }

    private void endBlock(int start, int size, boolean last) {
        build(literals);
        build(distances);
        final int order = lengthTree();
        int best = (optLen + 3 + 7) >>> 3;
        final int fixed = (fixedLen + 3 + 7) >>> 3;
        if (fixed <= best) best = fixed;
        if (size + 4 <= best && size <= 0xFFFF) {
            send(last ? 1 : 0, 3);
            windUp();
            put(size);
            put(size >>> 8);
            put(~size);
            put(~size >>> 8);
            room(size);
            System.arraycopy(in, start, out, outLength, size);
            outLength += size;
        } else if (fixed == best) {
            send((1 << 1) + (last ? 1 : 0), 3);
            sendSymbols(FIXED_L_CODE, FIXED_L_LEN, FIXED_D_CODE, FIXED_D_LEN);
        } else {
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

    private void sendSymbols(int[] lCode, int[] lLen, int[] dCode, int[] dLen) {
        for (int i = 0; i < symbols; ++i) {
            int dist = symDist[i] & 0xFFFF;
            final int length = symLength[i] & 0xFF;
            if (dist == 0) {
                send(lCode[length], lLen[length]);
                continue;
            }
            int c = L_CODE[length];
            send(lCode[c + LITERALS + 1], lLen[c + LITERALS + 1]);
            if (L_EXTRA[c] != 0) send(length - L_BASE[c], L_EXTRA[c]);
            --dist;
            c = dCode(dist);
            send(dCode[c], dLen[c]);
            if (D_EXTRA[c] != 0) send(dist - D_BASE[c], D_EXTRA[c]);
        }
        send(lCode[END], lLen[END]);
    }

    private boolean smaller(int[] freq, int n, int m) {
        return freq[n] < freq[m] || freq[n] == freq[m] && depth[n] <= depth[m];
    }

    private void down(int[] freq, int k) {
        final int v = heap[k];
        int j = k << 1;
        while (j <= heapLength) {
            if (j < heapLength && smaller(freq, heap[j + 1], heap[j])) ++j;
            if (smaller(freq, v, heap[j])) break;
            heap[k] = heap[j];
            k = j;
            j <<= 1;
        }
        heap[k] = v;
    }

    private void build(Tree t) {
        final int[] freq = t.freq;
        int max = -1;
        heapLength = 0;
        heapMax = HEAP;
        for (int n = 0; n < t.size; ++n) {
            if (freq[n] != 0) {
                heap[++heapLength] = max = n;
                depth[n] = 0;
            } else {
                t.len[n] = 0;
            }
        }
        while (heapLength < 2) {  // at least two codes
            final int n = heap[++heapLength] = max < 2 ? ++max : 0;
            freq[n] = 1;
            depth[n] = 0;
            --optLen;
            if (t.fixed != null) fixedLen -= t.fixed[n];
        }
        t.maxCode = max;
        for (int n = heapLength / 2; n >= 1; --n) down(freq, n);
        int node = t.size;
        do {
            final int n = heap[1];
            heap[1] = heap[heapLength--];
            down(freq, 1);
            final int m = heap[1];
            heap[--heapMax] = n;
            heap[--heapMax] = m;
            freq[node] = freq[n] + freq[m];
            depth[node] = Math.max(depth[n], depth[m]) + 1;
            t.dad[n] = t.dad[m] = node;
            heap[1] = node++;
            down(freq, 1);
        } while (heapLength >= 2);
        heap[--heapMax] = heap[1];
        bitLengths(t);
        codes(t.len, t.code, max, count);
    }

    private void bitLengths(Tree t) {
        Arrays.fill(count, 0);
        int overflow = 0, h = heapMax + 1;
        t.len[heap[heapMax]] = 0;
        for (; h < HEAP; ++h) {
            final int n = heap[h];
            int l = t.len[t.dad[n]] + 1;
            if (l > t.maxLength) {
                l = t.maxLength;
                ++overflow;
            }
            t.len[n] = l;
            if (n > t.maxCode) continue;  // not a leaf
            ++count[l];
            final int extra = n >= t.extraBase ? t.extra[n - t.extraBase] : 0;
            optLen += t.freq[n] * (l + extra);
            if (t.fixed != null) fixedLen += t.freq[n] * (t.fixed[n] + extra);
        }
        if (overflow == 0) return;
        do {
            int l = t.maxLength - 1;
            while (count[l] == 0) --l;
            --count[l];
            count[l + 1] += 2;
            --count[t.maxLength];
            overflow -= 2;
        } while (overflow > 0);
        for (int l = t.maxLength; l != 0; --l) {
            int n = count[l];
            while (n != 0) {
                final int m = heap[--h];
                if (m > t.maxCode) continue;
                if (t.len[m] != l) {
                    optLen += (l - t.len[m]) * t.freq[m];
                    t.len[m] = l;
                }
                --n;
            }
        }
    }

    private static void codes(int[] len, int[] code, int max, int[] count) {
        final int[] next = new int[16];
        int c = 0;
        for (int l = 1; l <= 15; ++l) {
            c = (c + count[l - 1]) << 1;
            next[l] = c;
        }
        for (int n = 0; n <= max; ++n) if (len[n] != 0) code[n] = reverse(next[len[n]]++, len[n]);
    }

    private static int reverse(int code, int length) { return Integer.reverse(code) >>> (32 - length); }

    /** Counts what sendTree writes of both alphabets; returns the last entry of BL_ORDER needed. */
    private int lengthTree() {
        walk(literals, false);
        walk(distances, false);
        build(lengths);
        int last = BL_CODES - 1;
        while (last >= 3 && lengths.len[BL_ORDER[last]] == 0) --last;
        optLen += 3 * (last + 1) + 5 + 5 + 4;
        return last;
    }

    private void sendTree(Tree t) { walk(t, true); }

    /** The code lengths of an alphabet in runs: counted (scan_tree) or written (send_tree). */
    private void walk(Tree t, boolean write) {
        int previous = -1, next = t.len[0], n = 0;
        int most = next == 0 ? 138 : 7, least = next == 0 ? 3 : 4;
        for (int i = 0; i <= t.maxCode; ++i) {
            final int l = next;
            next = i < t.maxCode ? t.len[i + 1] : -1;  // no run goes past the last one
            if (++n < most && l == next) continue;
            if (n < least) {
                if (write) while (n-- != 0) send(lengths.code[l], lengths.len[l]);
                else lengths.freq[l] += n;
            } else if (l != 0) {
                if (l != previous) {
                    if (write) send(lengths.code[l], lengths.len[l]);
                    else ++lengths.freq[l];
                    --n;
                }
                run(16, n - 3, 2, write);
            } else if (n <= 10) {
                run(17, n - 3, 3, write);
            } else {
                run(18, n - 11, 7, write);
            }
            n = 0;
            previous = l;
            if (next == 0) {
                most = 138;
                least = 3;
            } else if (l == next) {
                most = 6;
                least = 3;
            } else {
                most = 7;
                least = 4;
            }
        }
    }

    private void run(int symbol, int extra, int extraBits, boolean write) {
        if (!write) {
            ++lengths.freq[symbol];
            return;
        }
        send(lengths.code[symbol], lengths.len[symbol]);
        send(extra, extraBits);
    }

    // --- bits -----------------------------------------------------------------------------------------

    private void send(int value, int length) {
        bits |= (long) value << bitCount;
        bitCount += length;
        if (bitCount >= 32) {
            room(4);
            final int w = (int) bits;
            out[outLength] = (byte) w;
            out[outLength + 1] = (byte) (w >>> 8);
            out[outLength + 2] = (byte) (w >>> 16);
            out[outLength + 3] = (byte) (w >>> 24);
            outLength += 4;
            bits >>>= 32;
            bitCount -= 32;
        }
    }

    private void windUp() {
        for (; bitCount > 0; bitCount -= 8, bits >>>= 8) put((int) bits);
        bits = 0;
        bitCount = 0;
    }

    private void put(int b) {
        room(1);
        out[outLength++] = (byte) b;
    }

    private void room(int more) {
        if (outLength + more > out.length) out = Arrays.copyOf(out, Math.max(outLength + more, out.length + (out.length >> 1)));
    }
}
