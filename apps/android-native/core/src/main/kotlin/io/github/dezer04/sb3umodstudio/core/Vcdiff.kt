// VCDIFF (RFC 3284) for .sb3umod payloads (port of vcdiff.js + the decoder of docs/patcher/patcher-core.js): no
// secondary compression, no application header, the default code table, VCD_SOURCE windows over the whole original
// member, per-window Adler-32 (xdelta3's bit 4). Greedy LZ77 with one step of lazy matching (hash chains on 4-byte
// prefixes), the same algorithm as tools/sb3umod/vcdiff.py encode().
package io.github.dezer04.sb3umodstudio.core

object Vcdiff {
    private const val WINDOW = 1 shl 22
    private const val MIN_MATCH = 4
    private const val HASH_BITS = 16
    private const val HMASK = (1 shl HASH_BITS) - 1

    fun adler32(b: ByteArray, start: Int, len: Int): Long {
        var a = 1L; var s = 0L
        var i = start; val end = start + len
        while (i < end) {
            val e = minOf(end, i + 3800)
            while (i < e) { a += b[i].toInt() and 0xFF; s += a; i++ }
            a %= 65521; s %= 65521
        }
        return ((s shl 16) or a) and 0xFFFFFFFFL
    }

    private fun vlen(v0: Int): Int { var v = v0; var n = 1; while (v >= 128) { v /= 128; n++ }; return n }
    private fun hash4(b: ByteArray, i: Int): Int {
        val x = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
        return ((x * 0x9E3779B1.toInt()) ushr (32 - HASH_BITS)) and HMASK
    }

    private fun encodeWindow(source: ByteArray, tgt: ByteArray, tFrom: Int, tTo: Int, out: ByteWriter, chain: Int, near: ((Int) -> Int)?) {
        val S = source.size; val tl = tTo - tFrom; val n = S + tl
        val buf = ByteArray(n)
        source.copyInto(buf); tgt.copyInto(buf, S, tFrom, tTo)
        val head = IntArray(1 shl HASH_BITS) { -1 }; val prev = IntArray(n) { -1 }
        fun insert(i: Int) { if (i + MIN_MATCH <= n) { val h = hash4(buf, i); prev[i] = head[h]; head[h] = i } }
        for (i in 0 until S) insert(i)
        var bestLen = 0; var bestAddr = 0
        fun longest(pos: Int) {
            bestLen = 0; bestAddr = 0
            if (pos + MIN_MATCH > n) return
            if (near != null) {                               // a place the caller knows: taken when it holds
                val c = near(pos - S + tFrom)
                if (c >= 0) { val lim = minOf(n - pos, S - c); var k = 0; while (k < lim && buf[c + k] == buf[pos + k]) k++; if (k >= 16) { bestLen = k; bestAddr = c; return } }
            }
            var cand = head[hash4(buf, pos)]; var tries = chain
            val limit = n - pos
            while (cand >= 0 && tries-- > 0) {
                if (buf[cand] == buf[pos] && buf[cand + 1] == buf[pos + 1] && buf[cand + 2] == buf[pos + 2] && buf[cand + 3] == buf[pos + 3]) {
                    val lim = if (cand < S) minOf(limit, S - cand) else limit
                    var k = MIN_MATCH
                    while (k < lim && buf[cand + k] == buf[pos + k]) k++
                    if (k > bestLen) { bestLen = k; bestAddr = cand; if (k >= 258 || k == lim) break }
                }
                cand = prev[cand]
            }
        }
        fun worth(len: Int, a: Int, here: Int) = len >= MIN_MATCH && len > 1 + minOf(vlen(a), vlen(here - a)) + (if (len <= 18) 0 else vlen(len))
        val data = ByteWriter(maxOf(1024, tl shr 2)); val inst = ByteWriter(); val addr = ByteWriter()
        var pendStart = -1; var pendLen = 0
        fun flush() {
            if (pendLen == 0) return
            if (pendLen <= 17) inst.u8(1 + pendLen) else { inst.u8(1); inst.varint(pendLen) }
            data.bytes(buf, pendStart, pendStart + pendLen)
            pendLen = 0; pendStart = -1
        }
        fun addByte(p: Int) { if (pendLen == 0) pendStart = p; pendLen++ }
        fun copy(len: Int, a: Int, here: Int) {
            flush()
            val rel = here - a; val mode = if (vlen(a) <= vlen(rel)) 0 else 1
            if (len in 4..18) inst.u8(19 + mode * 16 + (len - 3)) else { inst.u8(19 + mode * 16); inst.varint(len) }
            addr.varint(if (mode != 0) rel else a)
        }
        var pos = S
        while (pos < n) {
            longest(pos)
            var len = bestLen; var a = bestAddr
            if (worth(len, a, pos)) {
                if (pos + 1 < n) {
                    longest(pos + 1)
                    if (bestLen > len + 1 && worth(bestLen, bestAddr, pos + 1)) { insert(pos); addByte(pos); pos++; len = bestLen; a = bestAddr }
                }
                copy(len, a, pos)
                for (i in pos until pos + len) insert(i)
                pos += len
            } else { insert(pos); addByte(pos); pos++ }
        }
        flush()
        val d = data.result(); val ins = inst.result(); val ad = addr.result()
        val body = ByteWriter(d.size + ins.size + ad.size + 32)
        body.varint(tl); body.u8(0); body.varint(d.size); body.varint(ins.size); body.varint(ad.size)
        val sum = adler32(tgt, tFrom, tl)
        body.u8((sum ushr 24).toInt() and 255); body.u8((sum ushr 16).toInt() and 255); body.u8((sum ushr 8).toInt() and 255); body.u8(sum.toInt() and 255)
        body.bytes(d); body.bytes(ins); body.bytes(ad)
        val b = body.result()
        if (S != 0) { out.u8(1 or 4); out.varint(S); out.varint(0) } else out.u8(4)
        out.varint(b.size); out.bytes(b)
    }

    /**
     * VCDIFF of `target` against `source`; `chain`: hash chain depth (speed vs size); `near(i)`: a place in the source that
     * may hold what the target has at i, or -1 (big files of noise-like data, where a short chain misses it)
     */
    fun encode(source: ByteArray, target: ByteArray, chain: Int = 24, near: ((Int) -> Int)? = null): ByteArray {
        val out = ByteWriter(maxOf(1024, target.size shr 1))
        out.bytes(byteArrayOf(0xD6.toByte(), 0xC3.toByte(), 0xC4.toByte(), 0, 0))
        var w = 0
        while (w < target.size) { encodeWindow(source, target, w, minOf(target.size, w + WINDOW), out, chain, near); w += WINDOW }
        return out.result()
    }

    // -------------------------------------------------------------------------------------------- decode
    private const val NOOP = 0; private const val ADD = 1; private const val RUN = 2; private const val COPY = 3
    private const val S_NEAR = 4; private const val S_SAME = 3
    private val TABLE: Array<IntArray> = run {
        val t = ArrayList<IntArray>()
        t.add(intArrayOf(RUN, 0, 0, NOOP, 0, 0))
        t.add(intArrayOf(ADD, 0, 0, NOOP, 0, 0))
        for (s in 1..17) t.add(intArrayOf(ADD, s, 0, NOOP, 0, 0))
        for (m in 0 until 9) { t.add(intArrayOf(COPY, 0, m, NOOP, 0, 0)); for (s in 4..18) t.add(intArrayOf(COPY, s, m, NOOP, 0, 0)) }
        for (m in 0 until 6) for (a in 1..4) for (c in 4..6) t.add(intArrayOf(ADD, a, 0, COPY, c, m))
        for (m in 6 until 9) for (a in 1..4) t.add(intArrayOf(ADD, a, 0, COPY, 4, m))
        for (m in 0 until 9) t.add(intArrayOf(COPY, 4, m, ADD, 1, 0))
        check(t.size == 256)
        t.toTypedArray()
    }

    class PatchException(what: String) : IllegalArgumentException("patch rusak ($what)")

    /** VCDIFF as xdelta3 writes it with -S none -A: `patch` applied to `source`, `size` bytes out */
    fun decode(source: ByteArray, patch: ByteArray, size: Int): ByteArray {
        var p = 0
        fun u8(): Int { if (p >= patch.size) throw PatchException("terpotong"); return patch[p++].toInt() and 0xFF }
        fun varint(): Long { var v = 0L; var c: Int; do { c = u8(); v = v * 128 + (c and 0x7f) } while (c and 0x80 != 0); return v }
        if (u8() != 0xd6 || u8() != 0xc3 || u8() != 0xc4 || u8() != 0) throw PatchException("header")
        val hdr = u8()
        if (hdr and 1 != 0) throw PatchException("secondary compression")
        if (hdr and 2 != 0) throw PatchException("code table")
        if (hdr and 4 != 0) p += varint().toInt()
        val out = ByteArray(size)
        val near = IntArray(S_NEAR); val same = IntArray(S_SAME * 256)
        var written = 0
        while (p < patch.size) {
            val wi = u8()
            if (wi and 2 != 0) throw PatchException("VCD_TARGET")
            var srcLen = 0; var srcPos = 0
            if (wi and 1 != 0) {
                srcLen = varint().toInt(); srcPos = varint().toInt()
                if (srcPos.toLong() + srcLen > source.size) throw PatchException("source window")
            }
            varint()
            val tgtLen = varint().toInt()
            if (u8() != 0) throw PatchException("compressed sections")
            val dataLen = varint().toInt(); val instLen = varint().toInt(); val addrLen = varint().toInt()
            var sum = -1L
            if (wi and 4 != 0) sum = (u8().toLong() shl 24) + (u8() shl 16) + (u8() shl 8) + u8()
            var dp = p; var ip = dp + dataLen; var ap = ip + instLen
            val instEnd = ap; val end = ap + addrLen
            if (end > patch.size || written + tgtLen > size) throw PatchException("window size")
            near.fill(0); same.fill(0)
            val base = written
            var nextSlot = 0; var t = 0
            fun pv(): Int { var v = 0; var c: Int; do { c = patch[ip++].toInt() and 0xFF; v = v * 128 + (c and 0x7f) } while (c and 0x80 != 0); return v }
            while (ip < instEnd) {
                val e = TABLE[patch[ip++].toInt() and 0xFF]
                for (half in 0 until 2) {
                    val type = e[half * 3]; val mode = e[half * 3 + 2]
                    var n = e[half * 3 + 1]
                    if (type == NOOP) continue
                    if (n == 0) n = pv()
                    if (t + n > tgtLen) throw PatchException("instruction size")
                    when (type) {
                        ADD -> { patch.copyInto(out, base + t, dp, dp + n); dp += n; t += n }
                        RUN -> { out.fill(patch[dp++], base + t, base + t + n); t += n }
                        else -> {
                            val here = srcLen + t
                            var a: Int
                            if (mode < 2 + S_NEAR) {
                                var v = 0; var c: Int
                                do { c = patch[ap++].toInt() and 0xFF; v = v * 128 + (c and 0x7f) } while (c and 0x80 != 0)
                                a = if (mode == 0) v else if (mode == 1) here - v else near[mode - 2] + v
                            } else a = same[(mode - 2 - S_NEAR) * 256 + (patch[ap++].toInt() and 0xFF)]
                            near[nextSlot] = a
                            nextSlot = (nextSlot + 1) % S_NEAR
                            same[Math.floorMod(a, S_SAME * 256)] = a
                            if (a < 0 || a >= here) throw PatchException("copy address")
                            if (a < srcLen) {
                                val k = minOf(n, srcLen - a)
                                source.copyInto(out, base + t, srcPos + a, srcPos + a + k)
                                t += k; n -= k; a = srcLen
                            }
                            val from = base + a - srcLen
                            for (k in 0 until n) out[base + t + k] = out[from + k]
                            t += n
                        }
                    }
                }
            }
            if (t != tgtLen || dp != instEnd - instLen || ap != end) throw PatchException("window end")
            if (sum >= 0 && adler32(out, base, tgtLen) != sum) throw PatchException("window checksum")
            written += tgtLen
            p = end
        }
        if (written != size) throw PatchException("size")
        return out
    }
}
