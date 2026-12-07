// Port of the parts of fflate 0.8.2 (MIT, docs/modstudio/vendor/fflate-0.8.2) the studio writes with: DEFLATE (dflt),
// zlibSync and zipSync, so an ARC rebuilt or a package zipped here has the same bytes as the web studio's.
// Reading (inflate / unzip) uses java.util.zip: the decoded bytes are the same whatever the decoder.
package io.github.dezer04.sb3umodstudio.core

import java.util.zip.Adler32
import java.util.zip.CRC32
import java.util.zip.Inflater

object Fflate {
    private val fleb = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0, 0, 0, 0)
    private val fdeb = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13, 0, 0)
    private val clim = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)

    private fun freb(eb: IntArray, start0: Int): Pair<IntArray, IntArray> {
        val b = IntArray(31)
        var start = start0
        for (i in 0 until 31) { start += 1 shl (if (i == 0) 0 else eb[i - 1]); b[i] = start and 0xFFFF }
        val r = IntArray(b[30])
        for (i in 1 until 30) for (j in b[i] until b[i + 1]) r[j] = ((j - b[i]) shl 5) or i
        return b to r
    }
    private val revfl: IntArray
    private val revfd: IntArray
    private val rev = IntArray(32768)
    private val flt = IntArray(288)
    private val fdt = IntArray(32) { 5 }
    private val flm: IntArray
    private val fdm: IntArray
    private val et = IntArray(0)

    init {
        val (fl, rfl) = freb(fleb, 2); fl[28] = 258; rfl[258] = 28; revfl = rfl
        revfd = freb(fdeb, 0).second
        for (i in 0 until 32768) {
            var x = ((i and 0xAAAA) shr 1) or ((i and 0x5555) shl 1)
            x = ((x and 0xCCCC) shr 2) or ((x and 0x3333) shl 2)
            x = ((x and 0xF0F0) shr 4) or ((x and 0x0F0F) shl 4)
            rev[i] = (((x and 0xFF00) shr 8) or ((x and 0x00FF) shl 8)) shr 1
        }
        for (i in 0 until 144) flt[i] = 8
        for (i in 144 until 256) flt[i] = 9
        for (i in 256 until 280) flt[i] = 7
        for (i in 280 until 288) flt[i] = 8
        flm = hMap(flt, 9)
        fdm = hMap(fdt, 5)
    }

    /** code lengths -> codes (bit-reversed), fflate hMap(cd, mb, 0) */
    private fun hMap(cd: IntArray, mb: Int): IntArray {
        val s = cd.size
        val l = IntArray(mb)
        for (i in 0 until s) if (cd[i] != 0) l[cd[i] - 1] = (l[cd[i] - 1] + 1) and 0xFFFF
        val le = IntArray(mb)
        for (i in 1 until mb) le[i] = ((le[i - 1] + l[i - 1]) shl 1) and 0xFFFF
        val co = IntArray(s)
        for (i in 0 until s) if (cd[i] != 0) {
            val k = le[cd[i] - 1]
            le[cd[i] - 1] = (k + 1) and 0xFFFF
            co[i] = (if (k < 32768) rev[k] else 0) shr (15 - cd[i])
        }
        return co
    }

    private class Node(@JvmField val s: Int, @JvmField val f: Int, @JvmField val l: Node? = null, @JvmField val r: Node? = null)

    private fun ln(n: Node, l: IntArray, d: Int): Int =
        if (n.s == -1) maxOf(ln(n.l!!, l, d + 1), ln(n.r!!, l, d + 1)) else { l[n.s] = d; d }

    /** code lengths from a frequency table (UZIP.js algorithm, as fflate) */
    private fun hTree(d: IntArray, mb: Int): Pair<IntArray, Int> {
        val t = ArrayList<Node>()
        for (i in d.indices) if (d[i] != 0) t.add(Node(i, d[i]))
        val s = t.size
        val t2 = ArrayList(t)
        if (s == 0) return et to 0
        if (s == 1) { val v = IntArray(t[0].s + 1); v[t[0].s] = 1; return v to 1 }
        t.sortWith { a, b -> a.f - b.f }
        t.add(Node(-1, 25001))
        var l = t[0]; var r = t[1]; var i0 = 0; var i1 = 1; var i2 = 2
        t[0] = Node(-1, l.f + r.f, l, r)
        while (i1 != s - 1) {
            l = t[if (t[i0].f < t[i2].f) i0++ else i2++]
            r = t[if (i0 != i1 && t[i0].f < t[i2].f) i0++ else i2++]
            t[i1++] = Node(-1, l.f + r.f, l, r)
        }
        var maxSym = t2[0].s
        for (i in 1 until s) if (t2[i].s > maxSym) maxSym = t2[i].s
        val tr = IntArray(maxSym + 1)
        var mbt = ln(t[i1 - 1], tr, 0)
        if (mbt > mb) {
            var i = 0
            var dt = 0
            val lft = mbt - mb
            val cst = 1 shl lft
            t2.sortWith { a, b -> val x = tr[b.s] - tr[a.s]; if (x != 0) x else a.f - b.f }
            while (i < s) {
                val k = t2[i].s
                if (tr[k] > mb) { dt += cst - (1 shl (mbt - tr[k])); tr[k] = mb } else break
                i++
            }
            dt = dt shr lft
            while (dt > 0) {
                val k = t2[i].s
                if (tr[k] < mb) { val old = tr[k]; tr[k] = old + 1; dt -= 1 shl (mb - old - 1) } else ++i
            }
            while (i >= 0 && dt != 0) {
                val k = t2[i].s
                if (tr[k] == mb) { --tr[k]; ++dt }
                --i
            }
            mbt = mb
        }
        for (i in tr.indices) tr[i] = tr[i] and 0xFF
        return tr to mbt
    }

    /** run-length code lengths (fflate lc) -> codes, count */
    private fun lc(c: IntArray): Pair<IntArray, Int> {
        var s = c.size
        while (s != 0 && c[--s] == 0) { }
        val cl = IntArray(++s)
        var cli = 0
        var cln = c.getOrElse(0) { 0 }
        var cls = 1
        fun w(v: Int) { cl[cli++] = v and 0xFFFF }
        for (i in 1..s) {
            val ci = c.getOrElse(i) { -1 }
            if (ci == cln && i != s) ++cls
            else {
                if (cln == 0 && cls > 2) {
                    while (cls > 138) { w(32754); cls -= 138 }
                    if (cls > 2) { w(if (cls > 10) ((cls - 11) shl 5) or 28690 else ((cls - 3) shl 5) or 12305); cls = 0 }
                } else if (cls > 3) {
                    w(cln); --cls
                    while (cls > 6) { w(8304); cls -= 6 }
                    if (cls > 2) { w(((cls - 3) shl 5) or 8208); cls = 0 }
                }
                while (cls-- != 0) w(cln)
                cls = 1
                cln = if (ci < 0) 0 else ci
            }
        }
        return cl.copyOf(cli) to s
    }

    private fun clen(cf: IntArray, cl: IntArray): Int { var l = 0; for (i in cl.indices) l += cf[i] * cl[i]; return l }

    /** the output window (fflate's `w`, a subarray of the output: writes past its end are dropped) */
    private class Out(@JvmField val b: ByteArray, @JvmField val base: Int, @JvmField val end: Int) {
        fun or(o: Int, v: Int) { val k = base + o; if (o >= 0 && k < end) b[k] = (b[k].toInt() or v).toByte() }
        fun set(o: Int, v: Int) { val k = base + o; if (o >= 0 && k < end) b[k] = v.toByte() }
        fun get(o: Int): Int = b[base + o].toInt() and 0xFF
        fun wbits(p: Int, v0: Int) { val v = v0 shl (p and 7); val o = p / 8; or(o, v and 0xFF); or(o + 1, (v shr 8) and 0xFF) }
        fun wbits16(p: Int, v0: Int) { val v = v0 shl (p and 7); val o = p / 8; or(o, v and 0xFF); or(o + 1, (v shr 8) and 0xFF); or(o + 2, (v shr 16) and 0xFF) }
    }

    private fun shft(p: Int) = (p + 7) / 8

    private fun wfblk(out: Out, pos: Int, dat: ByteArray, from: Int, to: Int): Int {
        val s = to - from
        val o = shft(pos + 2)
        out.set(o, s and 255); out.set(o + 1, s shr 8)
        out.set(o + 2, out.get(o) xor 255); out.set(o + 3, out.get(o + 1) xor 255)
        for (i in 0 until s) out.set(o + i + 4, dat[from + i].toInt())
        return (o + 4 + s) * 8
    }

    private fun wblk(dat: ByteArray, out: Out, final: Int, syms: IntArray, lf: IntArray, df: IntArray, eb: Int, li: Int, bs: Int, bl: Int, p0: Int): Int {
        var p = p0
        out.wbits(p++, final)
        lf[256] = (lf[256] + 1) and 0xFFFF
        val (dlt, mlb) = hTree(lf, 15)
        val (ddt, mdb) = hTree(df, 15)
        val (lclt, nlc) = lc(dlt)
        val (lcdt, ndc) = lc(ddt)
        val lcfreq = IntArray(19)
        for (v in lclt) ++lcfreq[v and 31]
        for (v in lcdt) ++lcfreq[v and 31]
        val (lct, mlcb) = hTree(lcfreq, 7)
        var nlcc = 19
        while (nlcc > 4 && lct.getOrElse(clim[nlcc - 1]) { 0 } == 0) --nlcc
        val flen = (bl + 5) shl 3
        val ftlen = clen(lf, flt) + clen(df, fdt) + eb
        val dtlen = clen(lf, dlt) + clen(df, ddt) + eb + 14 + 3 * nlcc + clen(lcfreq, lct) + 2 * lcfreq[16] + 3 * lcfreq[17] + 7 * lcfreq[18]
        if (bs >= 0 && flen <= ftlen && flen <= dtlen) return wfblk(out, p, dat, bs, bs + bl)
        val lm: IntArray; val ll: IntArray; val dm: IntArray; val dl: IntArray
        out.wbits(p, 1 + (if (dtlen < ftlen) 1 else 0)); p += 2
        if (dtlen < ftlen) {
            lm = hMap(dlt, mlb); ll = dlt; dm = hMap(ddt, mdb); dl = ddt
            val llm = hMap(lct, mlcb)
            out.wbits(p, nlc - 257)
            out.wbits(p + 5, ndc - 1)
            out.wbits(p + 10, nlcc - 4)
            p += 14
            for (i in 0 until nlcc) out.wbits(p + 3 * i, lct.getOrElse(clim[i]) { 0 })
            p += 3 * nlcc
            for (clct in arrayOf(lclt, lcdt)) {
                for (v in clct) {
                    val len = v and 31
                    out.wbits(p, llm[len]); p += lct[len]
                    if (len > 15) { out.wbits(p, (v shr 5) and 127); p += v shr 12 }
                }
            }
        } else { lm = flm; ll = flt; dm = fdm; dl = fdt }
        for (i in 0 until li) {
            val sym = syms[i]
            if (sym > 255) {
                val len = (sym shr 18) and 31
                out.wbits16(p, lm[len + 257]); p += ll[len + 257]
                if (len > 7) { out.wbits(p, (sym shr 23) and 31); p += fleb[len] }
                val dst = sym and 31
                out.wbits16(p, dm[dst]); p += dl[dst]
                if (dst > 3) { out.wbits16(p, (sym shr 5) and 8191); p += fdeb[dst] }
            } else { out.wbits16(p, lm[sym]); p += ll[sym] }
        }
        out.wbits16(p, lm[256])
        return p + ll[256]
    }

    private val deo = intArrayOf(65540, 131080, 131088, 131104, 262176, 1048704, 1048832, 2114560, 2117632)

    /** raw DEFLATE of dat with `pre` / `post` free bytes around it (fflate dflt, one final block run) */
    private fun dflt(dat: ByteArray, lvl: Int, plvl: Int, pre: Int, post: Int): ByteArray {
        val s = dat.size
        val o = ByteArray(pre + s + 5 * (1 + Math.ceil(s / 7000.0).toInt()) + post)
        val w = Out(o, pre, o.size - post)
        val lst = 1
        var pos = 0
        if (lvl != 0) {
            val opt = deo[lvl - 1]
            val n = opt shr 13
            val c = opt and 8191
            val msk = (1 shl plvl) - 1
            val prev = ShortArray(32768)
            val head = ShortArray(msk + 1)
            val bs1 = Math.ceil(plvl / 3.0).toInt()
            val bs2 = 2 * bs1
            fun d(k: Int): Int = dat[k].toInt() and 0xFF
            fun hsh(i: Int): Int = (d(i) xor (d(i + 1) shl bs1) xor (d(i + 2) shl bs2)) and msk
            val syms = IntArray(25000)
            val lf = IntArray(288)
            val df = IntArray(32)
            var lcN = 0; var eb = 0; var i = 0; var li = 0; var wi = 0; var bs = 0
            while (i + 2 < s) {
                val hv = hsh(i)
                var imod = i and 32767
                var pimod = head[hv].toInt()
                prev[imod] = pimod.toShort()
                head[hv] = imod.toShort()
                if (wi <= i) {
                    val rem = s - i
                    if ((lcN > 7000 || li > 24576) && rem > 423) {
                        pos = wblk(dat, w, 0, syms, lf, df, eb, li, bs, i - bs, pos)
                        li = 0; lcN = 0; eb = 0; bs = i
                        for (j in 0 until 286) lf[j] = 0
                        for (j in 0 until 30) df[j] = 0
                    }
                    var l = 2; var dd = 0; var ch = c
                    var dif = (imod - pimod) and 32767
                    if (rem > 2 && hv == hsh(i - dif)) {
                        val maxn = minOf(n, rem) - 1
                        val maxd = minOf(32767, i)
                        val ml = minOf(258, rem)
                        while (dif <= maxd && --ch != 0 && imod != pimod) {
                            val a = i + l
                            if (a < s && dat[a] == dat[a - dif]) {
                                var nl = 0
                                while (nl < ml && dat[i + nl] == dat[i + nl - dif]) ++nl
                                if (nl > l) {
                                    l = nl; dd = dif
                                    if (nl > maxn) break
                                    val mmd = minOf(dif, nl - 2)
                                    var md = 0
                                    for (j in 0 until mmd) {
                                        val ti = (i - dif + j) and 32767
                                        val pti = prev[ti].toInt()
                                        val cd = (ti - pti) and 32767
                                        if (cd > md) { md = cd; pimod = ti }
                                    }
                                }
                            }
                            imod = pimod; pimod = prev[imod].toInt()
                            dif += (imod - pimod) and 32767
                        }
                    }
                    if (dd != 0) {
                        syms[li++] = 268435456 or (revfl[l] shl 18) or revfd[dd]
                        val lin = revfl[l] and 31; val din = revfd[dd] and 31
                        eb += fleb[lin] + fdeb[din]
                        ++lf[257 + lin]
                        ++df[din]
                        wi = i + l
                        ++lcN
                    } else {
                        syms[li++] = d(i)
                        ++lf[d(i)]
                    }
                }
                ++i
            }
            i = maxOf(i, wi)
            while (i < s) { syms[li++] = d(i); ++lf[d(i)]; ++i }
            pos = wblk(dat, w, lst, syms, lf, df, eb, li, bs, i - bs, pos)
        } else {
            var i = 0
            while (i < s + lst) {
                var e = i + 65535
                if (e >= s) { w.set(pos / 8, lst); e = s }
                pos = wfblk(w, pos + 1, dat, i, e)
                i += 65535
            }
        }
        return o.copyOf(pre + shft(pos) + post)
    }

    private fun memLevel(n: Int): Int = Math.ceil(maxOf(8.0, minOf(13.0, StrictMath.log(n.toDouble()))) * 1.5).toInt()

    /** fflate deflateSync: raw DEFLATE */
    fun deflate(data: ByteArray, level: Int = 6): ByteArray = dflt(data, level, memLevel(data.size), 0, 0)

    /** fflate zlibSync (no dictionary) */
    fun zlib(data: ByteArray, level: Int = 6): ByteArray {
        val d = dflt(data, level, memLevel(data.size), 2, 4)
        val fl = if (level == 0) 0 else if (level < 6) 1 else if (level == 9) 3 else 2
        d[0] = 120
        var c1 = fl shl 6
        c1 = c1 or (31 - ((120 shl 8) or c1) % 31)
        d[1] = c1.toByte()
        val a = Adler32(); a.update(data)
        d.put32(d.size - 4, a.value.toInt())
        return d
    }

    /** zlib stream -> bytes (header checked like fflate; the Adler-32 is not, as fflate) */
    fun unzlib(d: ByteArray, sizeHint: Int = -1): ByteArray {
        val h0 = d.u8(0); val h1 = d.u8(1)
        if ((h0 and 15) != 8 || (h0 shr 4) > 7 || ((h0 shl 8) or h1) % 31 != 0) throw IllegalArgumentException("invalid zlib data")
        if (h1 and 32 != 0) throw IllegalArgumentException("invalid zlib data: need dictionary")
        return inflateRaw(d, 2, d.size, sizeHint)
    }

    fun inflateRaw(d: ByteArray, from: Int, to: Int, sizeHint: Int = -1): ByteArray {
        val inf = Inflater(true)
        try {
            inf.setInput(d, from, to - from)
            var out = ByteArray(if (sizeHint >= 0) maxOf(sizeHint, 1) else maxOf(64, (to - from) * 3))
            var n = 0
            while (!inf.finished()) {
                if (n == out.size) out = out.copyOf(out.size * 2)
                val k = inf.inflate(out, n, out.size - n)
                if (k == 0) {
                    if (inf.needsInput()) { // a raw stream may need one extra byte to finish; past the data it is truncated
                        if (inf.finished()) break
                        throw IllegalArgumentException("unexpected EOF")
                    }
                    if (inf.needsDictionary()) throw IllegalArgumentException("invalid zlib data: need dictionary")
                }
                n += k
            }
            return if (n == out.size) out else out.copyOf(n)
        } catch (e: java.util.zip.DataFormatException) {
            throw IllegalArgumentException("invalid deflate data: " + e.message)
        } finally { inf.end() }
    }

    // ---------------------------------------------------------------------------------------------- zip
    class ZipEntry(val name: String, val data: ByteArray, val level: Int, val mtimeMs: Long)

    /** fflate zipSync: entries in the given order; the DOS time is the local time of mtime (as the browser's Date) */
    fun zip(entries: List<ZipEntry>, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): ByteArray {
        class F(val e: ZipEntry, val fn: ByteArray, val c: ByteArray, val crc: Int, val o: Int, val u: Boolean, val compression: Int)
        val files = ArrayList<F>()
        var o = 0
        var tot = 0
        for (e in entries) {
            val compression = if (e.level == 0) 0 else 8
            val f = e.name.toByteArray(Charsets.UTF_8)
            val s = f.size
            require(s <= 65535) { "zip: name too long" }
            val d = if (compression != 0) deflate(e.data, e.level) else e.data
            val crc = CRC32().also { it.update(e.data) }.value.toInt()
            files.add(F(e, f, d, crc, o, s != e.name.length, compression))
            o += 30 + s + d.size
            tot += 76 + 2 * s + d.size
        }
        val out = ByteArray(tot + 22)
        val oe = o
        val cdl = tot - o
        fun le(b: Int, v: Int, n: Int) { for (k in 0 until n) out[b + k] = (v ushr (8 * k)).toByte() }
        fun wzh(b0: Int, f: F, ce: Int?): Int {
            var b = b0
            le(b, if (ce != null) 0x2014B50 else 0x4034B50, 4); b += 4
            if (ce != null) { out[b++] = 20; out[b++] = 0 }
            out[b] = 20; b += 2
            out[b++] = 0; out[b++] = if (f.u) 8 else 0
            out[b++] = (f.compression and 255).toByte(); out[b++] = (f.compression shr 8).toByte()
            val dt = java.time.Instant.ofEpochMilli(f.e.mtimeMs).atZone(zone)
            val y = dt.year - 1980
            require(y in 0..119) { "zip: date out of range" }
            le(b, (y shl 25) or (dt.monthValue shl 21) or (dt.dayOfMonth shl 16) or (dt.hour shl 11) or (dt.minute shl 5) or (dt.second shr 1), 4); b += 4
            le(b, f.crc, 4); le(b + 4, f.c.size, 4); le(b + 8, f.e.data.size, 4)
            le(b + 12, f.fn.size, 2)
            le(b + 14, 0, 2); b += 16
            if (ce != null) { le(b + 10, ce, 4); b += 14 }
            f.fn.copyInto(out, b); b += f.fn.size
            return b
        }
        for (f in files) {
            wzh(f.o, f, null)
            val badd = 30 + f.fn.size
            f.c.copyInto(out, f.o + badd)
            wzh(o, f, f.o); o += 16 + badd
        }
        le(o, 0x6054B50, 4)
        le(o + 8, files.size, 2); le(o + 10, files.size, 2)
        le(o + 12, cdl, 4); le(o + 16, oe, 4)
        return out
    }

    /** a zip's files (stored or deflated), in central directory order */
    fun unzip(data: ByteArray): LinkedHashMap<String, ByteArray> {
        fun b2(b: Int) = (data.u8(b)) or (data.u8(b + 1) shl 8)
        fun b4(b: Int) = b2(b) or (b2(b + 2) shl 16)
        val files = LinkedHashMap<String, ByteArray>()
        var e = data.size - 22
        while (b4(e) != 0x6054B50) { if (e == 0 || data.size - e > 65558) throw IllegalArgumentException("invalid zip data"); --e }
        val c = b2(e + 8)
        if (c == 0) return files
        var o = b4(e + 16)
        for (i in 0 until c) {
            val fnl = b2(o + 28)
            val utf = b2(o + 8) and 2048 != 0
            val fn = if (utf) String(data, o + 46, fnl, Charsets.UTF_8) else latin1Str(data, o + 46, o + 46 + fnl)
            val es = o + 46 + fnl
            val comp = b2(o + 10)
            val sc = b4(o + 20); val su = b4(o + 24); val off = b4(o + 42)
            o = es + b2(o + 30) + b2(o + 32)
            val b = off + 30 + b2(off + 26) + b2(off + 28)
            files[fn] = when (comp) {
                0 -> data.copyOfRange(b, b + sc)
                8 -> inflateRaw(data, b, b + sc, su)
                else -> throw IllegalArgumentException("unknown compression type $comp")
            }
        }
        return files
    }
}
