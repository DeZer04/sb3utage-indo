// Giving a part of a model its own texture (port of mdl0edit.js), by appending, never moving: the part's material is
// cloned (colour layer renamed to the new texture), the Materials and Textures dictionaries are rebuilt and appended,
// optionally the part's UVs are stretched to 0..1, the rModel's texture path table gets the new ARC path; or only some
// UV islands of the part move to a new object drawn with the clone (splitIslands).
package io.github.dezer04.sb3umodstudio.core

class SplitTarget(val obj: Int, val name: String, val tris: Int, val materials: List<String>, val draws: Int)
class SplitResult(val data: ByteArray, val uvBox: DoubleArray?, val material: String, val materialIndex: Int,
                  val obj: String? = null, val objectIndex: Int = -1, val moved: Int = 0, val kept: Int = 0)

object Mdl0Edit {
    private val NAMES = Mdl0Docs.SECTIONS

    private class Growing(d: ByteArray) {
        var b: ByteArray = d.copyOf(d.size + 65536); var n = d.size
        fun align(a: Int = 32) { n = (n + a - 1) and (a - 1).inv(); ensure(0) }
        fun ensure(k: Int) { if (n + k > b.size) b = b.copyOf((n + k) * 2) }
        fun put(bytes: ByteArray): Int { ensure(bytes.size); val at = n; bytes.copyInto(b, at); n += bytes.size; return at }
        fun str(s: String): Int { val c = latin1(s); val blk = ByteArray((4 + c.size + 1 + 3) and 3.inv()); blk.put32(0, c.size); c.copyInto(blk, 4); return put(blk) + 4 }
        fun result() = b.copyOf(n)
    }
    private class DictE(val name: String, val nameAbs: Int, val data: Int)
    private fun readDict(d: ByteArray, o: Int): List<DictE> {
        val n = d.s32(o + 4)
        return (1..n).map { i -> val e = o + 8 + 16 * i; DictE(d.cstr(o + d.s32(e + 8)), o + d.s32(e + 8), o + d.s32(e + 12)) }
    }
    private fun dictBytes(at: Int, nameAbs: List<Int>, dataAbs: List<Int>, tree: List<IntArray>): ByteArray {
        val n = nameAbs.size; val out = ByteArray(8 + 16 * (n + 1))
        out.put32(0, out.size); out.put32(4, n)
        tree.forEachIndexed { i, (bit, l, r) ->
            val o = 8 + 16 * i
            out.put16(o, bit); out.put16(o + 4, l); out.put16(o + 6, r)
            if (i > 0) { out.put32(o + 8, nameAbs[i - 1] - at); out.put32(o + 12, dataAbs[i - 1] - at) }
        }
        return out
    }
    private fun findMdl0(d: ByteArray, bres: Int): Int {
        var i = bres
        while (i + 4 <= d.size) { if (d[i].toInt() == 0x4D && d[i + 1].toInt() == 0x44 && d[i + 2].toInt() == 0x4C && d[i + 3].toInt() == 0x30) return i; i += 4 }
        return -1
    }

    /** what a model offers for a split */
    fun splitTargets(model: RmdModel): List<SplitTarget> = model.objects.map { o ->
        val draws = model.draws.filter { it.obj == o.index }
        val mats = draws.map { it.mat }.distinct().map { i -> model.materials.first { it.index == i } }
        SplitTarget(o.index, o.name, o.tris, mats.map { it.name }, draws.size)
    }

    fun splitPart(rmd: ByteArray, objIndex: Int, layerTex: String, newTex: String, newPath: String, fillUV: Boolean = false): SplitResult {
        val w = Rmd.parseWrapper(rmd)
        if (newPath in w.texPaths) throw IllegalArgumentException("jalur tekstur sudah ada: $newPath")
        val bres = w.bres
        if (w.bres.toLong() + w.bresSize != rmd.size.toLong()) throw IllegalArgumentException("BRRES bukan blok terakhir rModel ini")
        val m = findMdl0(rmd, bres)
        if (m < 0 || rmd.s32(m + 8) != 11) throw IllegalArgumentException("MDL0 v11 tidak ditemukan")
        fun sec(k: String) = m + rmd.s32(m + 16 + 4 * NAMES.indexOf(k))
        val mats = readDict(rmd, sec("Materials")); val texs = readDict(rmd, sec("Textures")); val objs = readDict(rmd, sec("Objects"))
        val defs = readDict(rmd, sec("Defs"))
        val draws = ArrayList<Int>()
        for (nm in listOf("DrawOpa", "DrawXlu")) {
            val e = defs.firstOrNull { it.name == nm } ?: continue
            var p = e.data
            while (rmd.u8(p) == 4) { if (rmd.be16(p + 3) == objIndex) draws.add(p); p += 8 }
        }
        if (draws.isEmpty()) throw IllegalArgumentException("bagian ini tidak digambar (tidak ada di DrawOpa/DrawXlu)")
        val matIdx = rmd.be16(draws[0] + 1)
        val src = mats.first { rmd.be32(it.data + 0x0C) == matIdx.toLong() }
        val mo = src.data; val msize = rmd.s32(mo); val nl = rmd.s32(mo + 0x2C); val lrel = rmd.s32(mo + 0x30)
        var target = -1
        for (k in 0 until nl) { val L = mo + lrel + 0x34 * k; if (rmd.cstr(L + rmd.s32(L)) == layerTex) target = k }
        if (target < 0) throw IllegalArgumentException("material ${src.name} tidak memakai tekstur $layerTex")
        if (texs.any { it.name == newTex }) throw IllegalArgumentException("nama tekstur sudah dipakai di model: $newTex")
        val g = Growing(rmd)
        g.align(32)
        if (mo and 31 != 0) g.put(ByteArray(mo and 31))                 // its GPU commands stay 32-aligned, as in the original
        val newIdx = mats.size; val newName = "${src.name}_$newTex".take(60)
        val at = g.put(rmd.copyOfRange(mo, mo + msize))
        g.b.put32(at + 4, m - at)
        g.b.put32(at + 0x0C, newIdx)
        g.b.put32(at + 0x28, (mo + rmd.s32(mo + 0x28)) - at)
        for (off in intArrayOf(0x34, 0x38)) { val r = rmd.s32(mo + off); if (r != 0) g.b.put32(at + off, (mo + r) - at) }
        val strName = g.str(newName); val strTex = g.str(newTex)
        g.b.put32(at + 8, strName - at)
        for (k in 0 until nl) {
            val Lo = mo + lrel + 0x34 * k; val Ln = at + lrel + 0x34 * k
            g.b.put32(Ln, (if (k == target) strTex else Lo + rmd.s32(Lo)) - Ln)
            val pr = rmd.s32(Lo + 4)
            if (pr != 0) g.b.put32(Ln + 4, (Lo + pr) - Ln)
        }
        g.align(4)
        val mNames = mats.map { it.name } + newName
        val mDictAt = g.n
        g.put(dictBytes(mDictAt, mats.map { it.nameAbs } + strName, mats.map { it.data } + at, Mdl0Docs.dictTree(mNames.map { latin1(it) })))
        fun layersOf(name: String): List<Int> {
            val out = ArrayList<Int>()
            for (k in 0 until nl) { if (k == target) continue; val Lo = mo + lrel + 0x34 * k; if (rmd.cstr(Lo + rmd.s32(Lo)) == name) out.add(at + lrel + 0x34 * k) }
            return out
        }
        val tBlocks = ArrayList<List<IntArray>>()
        for (t in texs) {
            val c = rmd.s32(t.data); val refs = ArrayList<IntArray>()
            for (k in 0 until c) refs.add(intArrayOf(t.data + rmd.s32(t.data + 4 + 8 * k), t.data + rmd.s32(t.data + 8 + 8 * k)))
            for (L in layersOf(t.name)) refs.add(intArrayOf(at, L))
            tBlocks.add(refs)
        }
        tBlocks.add(listOf(intArrayOf(at, at + lrel + 0x34 * target)))
        val tData = tBlocks.map { refs ->
            g.align(4)
            val blk = ByteArray(4 + 8 * refs.size); val base = g.n
            blk.put32(0, refs.size)
            refs.forEachIndexed { k, (ma, la) -> blk.put32(4 + 8 * k, ma - base); blk.put32(8 + 8 * k, la - base) }
            g.put(blk)
        }
        g.align(4)
        val tNames = texs.map { it.name } + newTex
        val tDictAt = g.n
        g.put(dictBytes(tDictAt, texs.map { it.nameAbs } + strTex, tData, Mdl0Docs.dictTree(tNames.map { latin1(it) })))
        g.b.put32(m + 16 + 4 * NAMES.indexOf("Materials"), mDictAt - m)
        g.b.put32(m + 16 + 4 * NAMES.indexOf("Textures"), tDictAt - m)
        for (p in draws) g.b.put16(p + 1, newIdx)
        var uvBox: DoubleArray? = null
        val ob = objs.first { rmd.be32(it.data + 0x3C) == objIndex.toLong() }.data; val uvId = rmd.s16(ob + 0x50)
        val uvs = readDict(rmd, sec("UVs"))
        val ua = uvs.firstOrNull { rmd.be32(it.data + 0x10) == uvId.toLong() }
        if (ua != null) {
            val o = ua.data; val doff = o + rmd.s32(o + 8); val type = rmd.s32(o + 0x18); val frac = rmd.u8(o + 0x1C); val stride = rmd.u8(o + 0x1D); val cnt = rmd.be16(o + 0x1E)
            val comps = if (rmd.s32(o + 0x14) != 0) 2 else 1
            val size = intArrayOf(1, 1, 2, 2, 4)
            fun read(i: Int, k: Int): Double {
                val p = doff + i * stride + k * size.getOrElse(type) { 0 }
                if (type == 4) return rmd.f32(p).toDouble()
                val v = when (type) { 0 -> rmd.u8(p); 1 -> rmd.s8(p); 2 -> rmd.be16(p); 3 -> rmd.s16(p); else -> return Double.NaN }
                return v / (1 shl frac).toDouble()
            }
            var u0 = 1e9; var v0 = 1e9; var u1 = -1e9; var v1 = -1e9
            for (i in 0 until cnt) { val u = read(i, 0); val v = if (comps > 1) read(i, 1) else 0.0; u0 = minOf(u0, u); u1 = maxOf(u1, u); v0 = minOf(v0, v); v1 = maxOf(v1, v) }
            uvBox = doubleArrayOf(u0, v0, u1, v1)
            if (fillUV) {
                val shared = objs.any { it.data != ob && rmd.s16(it.data + 0x50) == uvId }
                if (shared) throw IllegalArgumentException("UV bagian ini dipakai bagian lain: tidak bisa direntangkan (pakai tanpa merentangkan UV)")
                if (type == 4 || (type == 3 && frac > 14) || (type == 2 && frac > 15) || type < 2) throw IllegalArgumentException("format UV ini tidak cukup presisi untuk direntangkan")
                val W = (u1 - u0).let { if (it == 0.0) 1.0 else it }; val H = (v1 - v0).let { if (it == 0.0) 1.0 else it }
                for (i in 0 until cnt) for (k in 0 until comps) {
                    val p = doff + i * stride + k * 2; val v = read(i, k); val n = if (k != 0) (v - v0) / H else (v - u0) / W
                    g.b.put16(p, JsMath.toInt32(JsMath.round(n * (1 shl frac))) and 0xFFFF)
                }
            }
        }
        val paths = w.texPaths + newPath
        val enc = paths.map { latin1(it) }
        g.align(32)
        val tabAt = g.n
        val tab = ByteArray(8 * paths.size + enc.sumOf { (it.size + 4) and 3.inv() })
        var sp = 8 * paths.size
        enc.forEachIndexed { i, s -> tab.put32(8 * i + 4, tabAt + sp); s.copyInto(tab, sp); sp += (s.size + 4) and 3.inv() }
        g.put(tab)
        g.align(32)
        val res = g.result(); val end = res.size
        res.put32(m + 4, end - m)
        res.put32(bres + 8, end - bres)
        res.put32(0x15C, end - bres)
        res.put32(0x08, mNames.size)                                    // the wrapper counts the materials: the game makes room by it
        res.put32(0x0C, paths.size)
        res.put32(0x148, tabAt)
        return SplitResult(res, uvBox, newName, newIdx)
    }

    private fun isLoad(op: Int) = op == 0x20 || op == 0x28 || op == 0x30 || op == 0x38
    private class Chunk(val load: ByteArray? = null, val tris: List<Array<ByteArray>> = emptyList())
    private fun triDL(chunks: List<Chunk>): ByteArray {
        val parts = ArrayList<ByteArray>()
        for (c in chunks) {
            if (c.load != null) { parts.add(c.load); continue }
            var i = 0
            while (i < c.tris.size) {
                val part = c.tris.subList(i, minOf(c.tris.size, i + 21845)); val vsz = part[0][0].size
                val b = ByteArray(3 + part.size * 3 * vsz)
                b[0] = 0x90.toByte(); b.put16(1, part.size * 3)
                var o = 3
                for (t in part) for (v in t) { v.copyInto(b, o); o += vsz }
                parts.add(b)
                i += 21845
            }
        }
        val n = parts.sumOf { it.size }; val out = ByteArray((n + 31) and 31.inv())
        var o = 0
        for (x in parts) { x.copyInto(out, o); o += x.size }
        return out
    }

    /** only the triangles `tris` (display-list order, as Rmd.parse emits them) of a part move to a new object */
    fun splitIslands(rmd: ByteArray, objIndex: Int, tris: Collection<Int>, layerTex: String, newTex: String, newPath: String): SplitResult {
        if (tris.isEmpty()) throw IllegalArgumentException("belum ada pulau yang dipilih")
        val first = splitPart(rmd, objIndex, layerTex, newTex, newPath, false)
        val d0 = first.data; val w = Rmd.parseWrapper(d0); val bres = w.bres
        val m = findMdl0(d0, bres)
        fun sec(k: String) = m + d0.s32(m + 16 + 4 * NAMES.indexOf(k))
        val objs = readDict(d0, sec("Objects")); val defsAt = sec("Defs"); val defs = readDict(d0, defsAt)
        val src = objs.firstOrNull { d0.be32(it.data + 0x3C) == objIndex.toLong() } ?: throw IllegalArgumentException("bagian tidak ditemukan")
        val ob = src.data
        var oldMat = -1; var drawList: DictE? = null; var drawAt = -1; var bone = 0; var prio = 0
        for (nm in listOf("DrawOpa", "DrawXlu")) {
            val e = defs.firstOrNull { it.name == nm } ?: continue
            var p = e.data
            while (d0.u8(p) == 4) {
                if (d0.be16(p + 3) == objIndex) {
                    if (oldMat < 0) { oldMat = rmd.be16(p + 1); drawList = e; drawAt = p; bone = d0.be16(p + 5); prio = d0.u8(p + 7) }
                    d0.put16(p + 1, rmd.be16(p + 1))
                }
                p += 8
            }
        }
        val dl = drawList ?: throw IllegalArgumentException("bagian ini tidak digambar")
        val vsz = Rmd.vertexSize(d0, ob); val want = tris.toHashSet()
        var p = ob + 0x24 + d0.s32(ob + 0x2C)
        val end = p + d0.s32(ob + 0x28)
        val keep = ArrayList<Chunk>(); val mine = ArrayList<Chunk>()
        var t = 0; var nKeep = 0; var nMine = 0
        while (p < end) {
            val op = d0.u8(p)
            if (op == 0) { p++; continue }
            if (isLoad(op)) { val c = Chunk(load = d0.copyOfRange(p, p + 5)); keep.add(c); mine.add(c); p += 5; continue }
            if (op != 0x90 && op != 0x98 && op != 0xA0) throw IllegalArgumentException("display list op ${Integer.toHexString(op)}")
            val n = d0.be16(p + 1); val v0 = p + 3
            fun vert(k: Int) = d0.copyOfRange(v0 + k * vsz, v0 + (k + 1) * vsz)
            val ks = ArrayList<Array<ByteArray>>(); val ms = ArrayList<Array<ByteArray>>()
            fun add(a: Int, b: Int, c: Int) { val tri = arrayOf(vert(a), vert(b), vert(c)); if (t++ in want) ms.add(tri) else ks.add(tri) }
            when (op) {
                0x90 -> { var k = 0; while (k + 2 < n) { add(k, k + 1, k + 2); k += 3 } }
                0x98 -> for (k in 0 until n - 2) { if (k and 1 != 0) add(k, k + 2, k + 1) else add(k, k + 1, k + 2) }
                else -> for (k in 1 until n - 1) add(0, k, k + 1)
            }
            if (ks.isNotEmpty()) keep.add(Chunk(tris = ks))
            if (ms.isNotEmpty()) mine.add(Chunk(tris = ms))
            nKeep += ks.size; nMine += ms.size
            p = v0 + n * vsz
        }
        if (nMine == 0) throw IllegalArgumentException("segitiga pulau tidak ditemukan di bagian ini")
        val keepDL = triDL(keep); val mineDL = triDL(mine)
        val g = Growing(d0)
        val sOff = ob + 0x24 + d0.s32(ob + 0x2C); val sBuf = d0.s32(ob + 0x24)
        if (keepDL.size <= sBuf) { keepDL.copyInto(g.b, sOff); g.b.fill(0, sOff + keepDL.size, sOff + sBuf) }
        else { g.align(32); val keepAt = g.put(keepDL); g.b.put32(ob + 0x24, keepDL.size); g.b.put32(ob + 0x2C, keepAt - (ob + 0x24)) }
        g.b.put32(ob + 0x28, keepDL.size)
        g.b.put32(ob + 0x40, nKeep * 3); g.b.put32(ob + 0x44, nKeep)
        val pDL = ob + 0x18 + d0.s32(ob + 0x20); val pBuf = d0.s32(ob + 0x18); val headLen = pDL + pBuf - ob
        g.align(32)
        val nob = g.put(d0.copyOfRange(ob, ob + headLen))
        g.align(32)
        val mineAt = g.put(mineDL)
        val newIdx = objs.size; val newName = "${src.name}_$newTex".take(60)
        val strName = g.str(newName)
        val b = g.b
        b.put32(nob, mineAt + mineDL.size - nob)
        b.put32(nob + 4, m - nob)
        b.put32(nob + 0x24, mineDL.size); b.put32(nob + 0x28, mineDL.size); b.put32(nob + 0x2C, mineAt - (nob + 0x24))
        b.put32(nob + 0x38, strName - nob)
        b.put32(nob + 0x3C, newIdx)
        b.put32(nob + 0x40, nMine * 3); b.put32(nob + 0x44, nMine)
        val listStart = dl.data
        var q = listStart
        while (d0.u8(q) == 4) q += 8
        val oldList = d0.copyOfRange(listStart, q); val ins = drawAt - listStart + 8; val entry = ByteArray(8)
        entry[0] = 4; entry.put16(1, first.materialIndex); entry.put16(3, newIdx); entry.put16(5, bone); entry[7] = prio.toByte()
        val list = ByteArray(oldList.size + 8 + 1)
        oldList.copyInto(list, 0, 0, ins); entry.copyInto(list, ins); oldList.copyInto(list, ins + 8, ins, oldList.size); list[list.size - 1] = 1
        g.align(4)
        val listAt = g.put(list)
        val di = defs.indexOf(dl) + 1
        g.b.put32(defsAt + 8 + 16 * di + 12, listAt - defsAt)
        g.align(4)
        val oNames = objs.map { it.name } + newName
        val oDictAt = g.n
        g.put(dictBytes(oDictAt, objs.map { it.nameAbs } + strName, objs.map { it.data } + nob, Mdl0Docs.dictTree(oNames.map { latin1(it) })))
        g.align(32)
        val res = g.result(); val e = res.size
        res.put32(m + 16 + 4 * NAMES.indexOf("Objects"), oDictAt - m)
        res.put32(m + 4, e - m)
        res.put32(bres + 8, e - bres)
        res.put32(0x15C, e - bres)
        res.put32(if (dl.name == "DrawXlu") 0x2C else 0x28, (list.size - 1) / 8)       // and the solid / see-through draws
        return SplitResult(res, first.uvBox, first.material, first.materialIndex, newName, newIdx, nMine, nKeep)
    }
}
