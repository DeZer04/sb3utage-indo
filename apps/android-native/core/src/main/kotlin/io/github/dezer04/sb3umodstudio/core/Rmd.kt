// MT rModel ("\0DMR" v56) around a Nintendo MDL0 v11 (port of rmd.js): what the viewer and the editors need.
//   DMR: +0x0C texture count, +0x18/+0x1C joint/node counts, +0x130 joint records, +0x134 local / +0x138 inverse-bind
//   matrices, +0x148 texture path table (count x {u32 0, u32 offset}), +0x154/+0x15C BRRES offset/size.
//   MDL0: bones, matrix ids (bones and NodeMix envelopes), materials and texture layers, objects (vertex arrays + GX
//   display lists with matrix loads), DrawOpa/DrawXlu.
package io.github.dezer04.sb3umodstudio.core

class JointRecord(val joint: Int, val parent: Int, val sym: Int, val index: Int, val node: Int, val mtx: Int, val offset: FloatArray, val local: FloatArray)

class RmdWrapper(val version: Long, val texCount: Int, val joints: Int, val nodes: Int, val texTable: Int, val texPaths: List<String>,
                 val bres: Int, val bresSize: Int, val records: List<JointRecord>)

class Bone(val name: String, val off: Int, val index: Int, val mtx: Int, val flags: Long, val scale: FloatArray, val rot: FloatArray,
           val trans: FloatArray, val bind: FloatArray, val parentOff: Int) { var parent = -1 }

class TexLayer(val tex: String, val map: Int, val wrapS: Int, val wrapT: Int, val minFilter: Int, val magFilter: Int) : JsonValue {
    override fun toJson() = jo("tex" to tex, "map" to map, "wrapS" to wrapS, "wrapT" to wrapT, "minFilter" to minFilter, "magFilter" to magFilter)
}
class Material(val name: String, val off: Int, val index: Int, val xlu: Boolean, val cull: Int, val layers: List<TexLayer>, val gx: GxState?)

class Geometry(val pos: FloatArray, val nrm: FloatArray?, val uv: FloatArray?, val uv1: FloatArray?, val col: FloatArray?,
               val skinI: IntArray, val skinW: FloatArray, val index: IntArray, val uvi: IntArray)
class RmdObject(val name: String, val off: Int, val index: Int, val single: Int, val geometry: Geometry, val tris: Int)
class Draw(val mat: Int, val obj: Int, val bone: Int, val prio: Int, val xlu: Boolean)

class RmdModel(val wrapper: RmdWrapper, val bones: List<Bone>, val mtxToBone: IntArray, val blends: LinkedHashMap<Int, List<Pair<Int, Float>>>,
               val materials: List<Material>, val objects: List<RmdObject>, val draws: List<Draw>, val textures: List<String>, val numViewMtx: Int,
               val mdl0: Int)

object Rmd {
    private val SECTIONS = arrayOf("Defs", "Bones", "Vertices", "Normals", "Colors", "UVs", "FurVec", "FurPos", "Materials", "Shaders",
        "Objects", "Textures", "Palettes", "UserData")

    class Entry(val name: String, val off: Int)
    fun resDict(d: ByteArray, o: Int): List<Entry> {
        val n = d.s32(o + 4)
        return (1..n).map { i -> val e = o + 8 + i * 16; Entry(d.cstr(o + d.s32(e + 8)), o + d.s32(e + 12)) }
    }

    fun isRmd(d: ByteArray) = d.size > 4 && d[1].toInt() == 0x44 && d[2].toInt() == 0x4D && d[3].toInt() == 0x52

    /** the DMR wrapper alone (cheap): texture paths, joints, BRRES range */
    fun parseWrapper(d: ByteArray): RmdWrapper {
        if (!isRmd(d)) throw IllegalArgumentException("not an RMD (DMR) member")
        val texCount = d.s32(0x0C); val joints = d.s32(0x18)
        val tab = d.s32(0x148)
        val paths = (0 until texCount).map { d.cstr(d.s32(tab + 8 * it + 4)) }
        val rec = d.s32(0x130); val loc = d.s32(0x134)
        val records = (0 until joints).map { i ->
            val o = rec + 0x1C * i; val l = loc + 0x40 * i
            JointRecord(d.u8(o), d.u8(o + 1), d.u8(o + 2), d.u8(o + 3), d.be16(o + 4), d.be16(o + 6),
                floatArrayOf(d.f32(o + 16), d.f32(o + 20), d.f32(o + 24)), FloatArray(16) { d.f32(l + 4 * it) })
        }
        return RmdWrapper(d.be32(4), texCount, joints, d.s32(0x1C), tab, paths, d.s32(0x154), d.s32(0x15C), records)
    }

    /** rewrite the texture path table (+0x148), same count: in place when it fits, else moved to the end (32-aligned) */
    fun setTexPaths(d: ByteArray, paths: List<String>): ByteArray {
        val w = parseWrapper(d)
        if (paths.size != w.texCount) throw IllegalArgumentException("texture count differs")
        val enc = paths.map { latin1(it) }
        val need = 8 * paths.size + enc.sumOf { (it.size + 4) and 3.inv() }
        val start = w.texTable
        var have = 0
        for (off in intArrayOf(w.bres, d.s32(0x14C), d.s32(0x150))) if (off > start && (have == 0 || off - start < have)) have = off - start
        val out: ByteArray; val at: Int
        if (need <= have) { out = d.copyOf(); at = start; out.fill(0, start, start + have) }
        else {
            val base = (d.size + 31) and 31.inv()
            out = ByteArray(base + ((need + 31) and 31.inv())); d.copyInto(out); at = base; out.put32(0x148, at)
        }
        var s = at + 8 * paths.size
        enc.forEachIndexed { i, b ->
            out.put32(at + 8 * i, 0); out.put32(at + 8 * i + 4, s)
            b.copyInto(out, s); s += (b.size + 4) and 3.inv()
        }
        return out
    }

    // -------------------------------------------------------------------------------------------- MDL0
    class VArray(val index: Int, val n: Int, val count: Int, val data: FloatArray)
    class CArray(val index: Int, val comp: Int, val fmt: Int, val stride: Int, val count: Int, val dataOff: Int)

    private fun readArray(d: ByteArray, o: Int, kind: String): VArray {
        val dataOff = o + d.s32(o + 8); val index = d.s32(o + 0x10)
        val comp = d.s32(o + 0x14); val type = d.s32(o + 0x18); val frac = d.u8(o + 0x1C); val stride = d.u8(o + 0x1D); val count = d.be16(o + 0x1E)
        val n = when (kind) { "pos" -> if (comp != 0) 3 else 2; "nrm" -> if (comp != 0) 9 else 3; else -> if (comp != 0) 2 else 1 }
        val out = FloatArray(count * n)
        val scale = 1.0 / (1 shl frac)
        for (i in 0 until count) {
            var p = dataOff + i * stride
            for (k in 0 until n) {
                val v: Double
                when (type) {
                    0 -> { v = d.u8(p).toDouble(); p += 1 }
                    1 -> { v = d.s8(p).toDouble(); p += 1 }
                    2 -> { v = d.be16(p).toDouble(); p += 2 }
                    3 -> { v = d.s16(p).toDouble(); p += 2 }
                    else -> { v = d.f32(p).toDouble(); p += 4 }
                }
                out[i * n + k] = (if (type == 4) v else v * scale).toFloat()
            }
        }
        return VArray(index, n, count, out)
    }
    private fun readColorArray(d: ByteArray, o: Int) = CArray(d.s32(o + 0x10), d.s32(o + 0x14), d.s32(o + 0x18), d.u8(o + 0x1C), d.be16(o + 0x1E), o + d.s32(o + 8))

    private fun readColor(d: ByteArray, a: CArray, i: Int, out: FloatArray, o: Int) {
        val p = a.dataOff + i * a.stride
        var r: Double; var g: Double; var b: Double; var al = 255.0
        when (a.fmt) {
            0 -> { val v = d.be16(p); r = (v shr 11) * 255.0 / 31; g = ((v shr 5) and 63) * 255.0 / 63; b = (v and 31) * 255.0 / 31 }
            1, 2 -> { r = d.u8(p).toDouble(); g = d.u8(p + 1).toDouble(); b = d.u8(p + 2).toDouble() }
            3 -> { val v = d.be16(p); r = (v shr 12) * 17.0; g = ((v shr 8) and 15) * 17.0; b = ((v shr 4) and 15) * 17.0; al = (v and 15) * 17.0 }
            4 -> {
                val v = (d.u8(p) shl 16) or (d.u8(p + 1) shl 8) or d.u8(p + 2)
                r = (v shr 18) * 255.0 / 63; g = ((v shr 12) and 63) * 255.0 / 63; b = ((v shr 6) and 63) * 255.0 / 63; al = (v and 63) * 255.0 / 63
            }
            else -> { r = d.u8(p).toDouble(); g = d.u8(p + 1).toDouble(); b = d.u8(p + 2).toDouble(); al = d.u8(p + 3).toDouble() }
        }
        out[o] = (r / 255).toFloat(); out[o + 1] = (g / 255).toFloat(); out[o + 2] = (b / 255).toFloat(); out[o + 3] = (al / 255).toFloat()
    }

    private fun vcdRegs(d: ByteArray, ob: Int): Map<Int, Int> {
        val size2 = d.s32(ob + 0x1C)
        var p = ob + 0x18 + d.s32(ob + 0x20)
        val end = p + size2
        val regs = HashMap<Int, Int>()
        while (p < end) {
            when (d.u8(p)) {
                0x08 -> { regs[d.u8(p + 1)] = d.s32(p + 2); p += 6 }
                0x10 -> p += 5 + 4 * (d.be16(p + 1) + 1)
                else -> p++
            }
        }
        return regs
    }

    /** attribute layout of a polygon: [name, index size] in GX order */
    fun layout(regs: Map<Int, Int>): List<Pair<String, Int>> {
        val lo = regs[0x50] ?: 0; val hi = regs[0x60] ?: 0
        val out = ArrayList<Pair<String, Int>>()
        if (lo and 1 != 0) out.add("pnmtx" to 1)
        for (t in 0 until 8) if ((lo shr (1 + t)) and 1 != 0) out.add("texmtx$t" to 1)
        for ((nm, sh) in listOf("pos" to 9, "nrm" to 11, "clr0" to 13, "clr1" to 15)) {
            val t = (lo shr sh) and 3
            if (t == 1) throw IllegalArgumentException("direct $nm attributes are not supported")
            if (t != 0) out.add(nm to (if (t == 2) 1 else 2))
        }
        for (t in 0 until 8) {
            val ty = (hi shr (2 * t)) and 3
            if (ty == 1) throw IllegalArgumentException("direct uv attributes are not supported")
            if (ty != 0) out.add("uv$t" to (if (ty == 2) 1 else 2))
        }
        return out
    }

    /** bytes per vertex in an object's display list */
    fun vertexSize(d: ByteArray, ob: Int): Int = layout(vcdRegs(d, ob)).sumOf { it.second }

    private fun mat3x4(d: ByteArray, o: Int) = FloatArray(12) { d.f32(o + 4 * it) }

    /** a vertex of a display list: attribute indices (null = not present), its matrix id (null = undefined in JS) */
    private class Vtx(val a: IntArray, val mtx: Int?) {
        // keyOf: pos, nrm, clr0, uv0, uv1, mtx
        fun key(ix: IntArray): List<Int?> = listOf(get(ix[0]), get(ix[1]), get(ix[2]), get(ix[3]), get(ix[4]), mtx)
        fun get(slot: Int): Int? = if (slot < 0) null else a[slot].takeIf { it != Int.MIN_VALUE }
    }

    /** parse the whole model: geometry in model space (bind pose), up to 4 skin influences */
    fun parse(d: ByteArray): RmdModel {
        val w = parseWrapper(d)
        var m = -1
        run {
            var i = w.bres
            while (i < d.size - 4) { if (d[i].toInt() == 0x4D && d[i + 1].toInt() == 0x44 && d[i + 2].toInt() == 0x4C && d[i + 3].toInt() == 0x30) { m = i; return@run }; i += 4 }
        }
        if (m < 0) throw IllegalArgumentException("MDL0 not found")
        val secs = HashMap<String, List<Entry>>()
        SECTIONS.forEachIndexed { i, nm -> val r = d.s32(m + 16 + 4 * i); if (r > 0) secs[nm] = resDict(d, m + r) }
        val info = m + 0x4C; val numViewMtx = d.s32(info + 0x1C)
        val tab = info + d.s32(info + 0x24); val nMtx = d.s32(tab)
        val mtxToBone = IntArray(nMtx) { d.s32(tab + 4 + 4 * it) }

        val bones = ArrayList<Bone>()
        val boneAt = HashMap<Int, Bone>()
        for (e in secs["Bones"] ?: emptyList()) {
            val off = e.off
            val b = Bone(e.name, off, d.s32(off + 0x0C), d.s32(off + 0x10), d.be32(off + 0x14),
                floatArrayOf(d.f32(off + 0x20), d.f32(off + 0x24), d.f32(off + 0x28)),
                floatArrayOf(d.f32(off + 0x2C), d.f32(off + 0x30), d.f32(off + 0x34)),
                floatArrayOf(d.f32(off + 0x38), d.f32(off + 0x3C), d.f32(off + 0x40)),
                mat3x4(d, off + 0x70), if (d.s32(off + 0x5C) != 0) off + d.s32(off + 0x5C) else 0)
            bones.add(b); boneAt[off] = b
        }
        bones.sortWith { a, b -> a.index - b.index }
        for (b in bones) b.parent = if (b.parentOff != 0) boneAt[b.parentOff]!!.index else -1
        fun boneOfMtx(id: Int?): Int = if (id != null && id in 0 until nMtx && mtxToBone[id] >= 0) mtxToBone[id] else -1

        val blends = LinkedHashMap<Int, List<Pair<Int, Float>>>()
        val defs = (secs["Defs"] ?: emptyList()).associate { it.name to it.off }
        defs["NodeMix"]?.let { start ->
            var p = start
            while (true) {
                val op = d.u8(p++)
                if (op == 1) break
                if (op == 5) { p += 4; continue }
                if (op != 3) throw IllegalArgumentException("NodeMix op $op")
                val id = d.be16(p); val n = d.u8(p + 2); p += 3
                val ws = ArrayList<Pair<Int, Float>>()
                for (k in 0 until n) { ws.add(boneOfMtx(d.be16(p)) to d.f32(p + 2)); p += 6 }
                blends[id] = ws
            }
        }
        val draws = ArrayList<Draw>()
        for ((nm, xlu) in listOf("DrawOpa" to false, "DrawXlu" to true)) {
            var p = defs[nm] ?: continue
            while (d.u8(p) == 4) { draws.add(Draw(d.be16(p + 1), d.be16(p + 3), d.be16(p + 5), d.u8(p + 7), xlu)); p += 8 }
        }

        val materials = ArrayList<Material>()
        for (e in secs["Materials"] ?: emptyList()) {
            val off = e.off
            val nl = d.s32(off + 0x2C); val lo = off + d.s32(off + 0x30)
            val layers = (0 until nl).map { k ->
                val L = lo + 0x34 * k
                TexLayer(d.cstr(L + d.s32(L)), d.s32(L + 0x10), d.s32(L + 0x18), d.s32(L + 0x1C), d.s32(L + 0x20), d.s32(L + 0x24))
            }
            val gx = try { Gx.parse(d, off) } catch (ex: Exception) { null }
            materials.add(Material(e.name, off, d.s32(off + 0x0C), (d.s32(off + 0x10) and Int.MIN_VALUE) != 0, d.s32(off + 0x18), layers, gx))
        }
        materials.sortWith { a, b -> a.index - b.index }

        fun posArrays(sec: String, kind: String): Map<Int, VArray> {
            val out = HashMap<Int, VArray>()
            for (e in secs[sec] ?: emptyList()) { val a = readArray(d, e.off, kind); out[a.index] = a }
            return out
        }
        val P = posArrays("Vertices", "pos"); val N = posArrays("Normals", "nrm"); val U = posArrays("UVs", "uv")
        val C = HashMap<Int, CArray>().also { out -> for (e in secs["Colors"] ?: emptyList()) { val a = readColorArray(d, e.off); out[a.index] = a } }

        val objects = ArrayList<RmdObject>()
        for (e in secs["Objects"] ?: emptyList()) {
            val ob = e.off; val name = e.name
            val single = d.s32(ob + 0x08)
            val lay = layout(vcdRegs(d, ob))
            val vsz = lay.sumOf { it.second }
            val pa = P[d.s16(ob + 0x48)]; val na = N[d.s16(ob + 0x4A)]; val ca = C[d.s16(ob + 0x4C)]; val ua = U[d.s16(ob + 0x50)]; val ub = U[d.s16(ob + 0x52)]
            fun has(nm: String) = lay.any { it.first == nm }
            val slotOf = HashMap<String, Int>().also { mm -> lay.forEachIndexed { i, (n, _) -> mm[n] = i } }
            val ix = intArrayOf(slotOf["pos"] ?: -1, slotOf["nrm"] ?: -1, slotOf["clr0"] ?: -1, slotOf["uv0"] ?: -1, slotOf["uv1"] ?: -1)
            val pnSlot = slotOf["pnmtx"] ?: -1
            val psz2 = d.s32(ob + 0x28)
            var p = ob + 0x24 + d.s32(ob + 0x2C)
            val end = p + psz2
            val slot = IntArray(10) { single }
            val tri = ArrayList<Vtx>()
            while (p < end) {
                val op = d.u8(p++)
                if (op == 0) continue
                if (op == 0x20 || op == 0x28 || op == 0x30 || op == 0x38) {
                    val idx = d.be16(p); val addr = d.be16(p + 2); p += 4
                    if (op == 0x20) { val k = (addr and 0xFFF) / 12; if (k < 10) slot[k] = idx }
                    continue
                }
                if (op != 0x90 && op != 0x98 && op != 0xA0) throw IllegalArgumentException("$name: display list op ${Integer.toHexString(op)}")
                val n = d.be16(p); p += 2
                val pts = ArrayList<Vtx>(n)
                for (k in 0 until n) {
                    val a = IntArray(lay.size)
                    var q = p
                    lay.forEachIndexed { li, (_, s) -> a[li] = if (s == 1) d.u8(q) else d.be16(q); q += s }
                    p += vsz
                    val mtx: Int? = if (pnSlot >= 0) { val v = a[pnSlot]; if (v % 3 == 0 && v / 3 < 10) slot[v / 3] else null } else single
                    pts.add(Vtx(a, mtx))
                }
                // GX front faces wind clockwise; emitted counter-clockwise (GL front faces)
                when (op) {
                    0x90 -> { var k = 0; while (k + 2 < n) { tri.add(pts[k]); tri.add(pts[k + 2]); tri.add(pts[k + 1]); k += 3 } }
                    0x98 -> for (k in 0 until n - 2) { if (k and 1 != 0) { tri.add(pts[k]); tri.add(pts[k + 1]); tri.add(pts[k + 2]) } else { tri.add(pts[k]); tri.add(pts[k + 2]); tri.add(pts[k + 1]) } }
                    else -> for (k in 1 until n - 1) { tri.add(pts[0]); tri.add(pts[k + 1]); tri.add(pts[k]) }
                }
            }
            val map = HashMap<List<Int?>, Int>()
            val verts = ArrayList<Vtx>()
            val index = IntArray(tri.size)
            tri.forEachIndexed { i, a ->
                val k = a.key(ix)
                var v = map[k]
                if (v == null) { v = verts.size; map[k] = v; verts.add(a) }
                index[i] = v
            }
            val nv = verts.size
            val pos = FloatArray(nv * 3)
            val nrm = if (has("nrm") && na != null) FloatArray(nv * 3) else null
            val uv = if (has("uv0") && ua != null) FloatArray(nv * 2) else null
            val uv1 = if (has("uv1") && ub != null) FloatArray(nv * 2) else null
            val col = if (has("clr0") && ca != null) FloatArray(nv * 4) else null
            val skinI = IntArray(nv * 4); val skinW = FloatArray(nv * 4); val uvi = IntArray(nv) { -1 }
            verts.forEachIndexed { i, a ->
                val env = a.mtx?.let { blends[it] }
                val bone = if (env != null) -1 else boneOfMtx(a.mtx)
                val pi = a.get(ix[0])!!
                var x = pa!!.data[pi * pa.n].toDouble(); var y = pa.data[pi * pa.n + 1].toDouble(); var z = if (pa.n > 2) pa.data[pi * pa.n + 2].toDouble() else 0.0
                var nx = 0.0; var ny = 0.0; var nz = 1.0
                if (nrm != null) { val ni = a.get(ix[1])!!; nx = na!!.data[ni * na.n].toDouble(); ny = na.data[ni * na.n + 1].toDouble(); nz = na.data[ni * na.n + 2].toDouble() }
                if (env == null && bone >= 0) {
                    val B = bones[bone].bind
                    val x2 = B[0] * x + B[1] * y + B[2] * z + B[3]; val y2 = B[4] * x + B[5] * y + B[6] * z + B[7]; val z2 = B[8] * x + B[9] * y + B[10] * z + B[11]
                    x = x2; y = y2; z = z2
                    if (nrm != null) {
                        val aa = B[0] * nx + B[1] * ny + B[2] * nz; val bb = B[4] * nx + B[5] * ny + B[6] * nz; val cc = B[8] * nx + B[9] * ny + B[10] * nz
                        val l = JsMath.hypot(aa, bb, cc).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
                        nx = aa / l; ny = bb / l; nz = cc / l
                    }
                }
                pos[i * 3] = x.toFloat(); pos[i * 3 + 1] = y.toFloat(); pos[i * 3 + 2] = z.toFloat()
                if (nrm != null) { nrm[i * 3] = nx.toFloat(); nrm[i * 3 + 1] = ny.toFloat(); nrm[i * 3 + 2] = nz.toFloat() }
                if (uv != null) { val u0 = a.get(ix[3])!!; uv[i * 2] = ua!!.data[u0 * ua.n]; uv[i * 2 + 1] = if (ua.n > 1) ua.data[u0 * ua.n + 1] else 0f; uvi[i] = u0 }
                if (uv1 != null) { val u1 = a.get(ix[4])!!; uv1[i * 2] = ub!!.data[u1 * ub.n]; uv1[i * 2 + 1] = if (ub.n > 1) ub.data[u1 * ub.n + 1] else 0f }
                if (col != null) readColor(d, ca!!, a.get(ix[2])!!, col, i * 4)
                if (env != null) {
                    val ws = env.filter { it.first >= 0 }.sortedWith { p0, p1 -> jsCmp(p1.second.toDouble() - p0.second.toDouble()) }.take(4)
                    var sum = 0.0
                    for ((_, wt) in ws) sum += wt
                    if (sum == 0.0 || sum.isNaN()) sum = 1.0
                    ws.forEachIndexed { k, (b, wt) -> skinI[i * 4 + k] = b; skinW[i * 4 + k] = (wt / sum).toFloat() }
                } else { skinI[i * 4] = maxOf(0, bone); skinW[i * 4] = 1f }
            }
            objects.add(RmdObject(name, ob, d.s32(ob + 0x3C), single, Geometry(pos, nrm, uv, uv1, col, skinI, skinW, index, uvi), tri.size / 3))
        }
        objects.sortWith { a, b -> a.index - b.index }
        val textures = (secs["Textures"] ?: emptyList()).map { it.name }
        return RmdModel(w, bones, mtxToBone, blends, materials, objects, draws, textures, numViewMtx, m)
    }

    /** a JS sort comparator's number result -> Comparator int (NaN counts as 0, as Array.prototype.sort does) */
    fun jsCmp(v: Double): Int = if (v < 0) -1 else if (v > 0) 1 else 0
}
