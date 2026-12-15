// Edits on an MDL0 document (port of mdl0build.js): new meshes (rigid on a joint or skinned to the skeleton), material
// clones, hiding / removing parts, new texture paths. Everything works on the document; Mdl0Docs.writeModel lays it out.
// Rules (Dolphin-proven): a draw batch loads at most 10 matrices (position XF 12*s, normal 0x400 + 9*s, texture
// 0x78 + 12*s); a vertex on a bone's own matrix is in that bone's space, on an envelope in model space; envelopes are
// NodeMix op 3 and every bone in one needs an op 5; GX front faces wind clockwise: a glTF triangle (a, b, c) is written
// (a, c, b); single-matrix objects (weapons) have no matrix indices.
package io.github.dezer04.sb3umodstudio.core

import java.math.BigDecimal
import java.math.RoundingMode

class BoneInfo(val name: String, val i: Int, val index: Int, val mtx: Int, val flags: Long, val parent: Int, val bind: DoubleArray, val inv: DoubleArray)
class MixOp(val op: Int, val mtx: Int, val bone: Int = 0, val w: List<Pair<Int, Double>> = emptyList())
class DrawEntry(val list: String, val mat: Int, val obj: Int, val bone: Int, val prio: Int)

/** a mesh to add: model space, bind pose; triangles counter-clockwise (glTF); bone (rigid) or joints + weights (4 / vertex) */
class MeshInput(val pos: FloatArray, val nrm: FloatArray? = null, val uv: FloatArray? = null, val col: FloatArray? = null, val index: IntArray,
                val bone: Int? = null, val joints: IntArray? = null, val weights: FloatArray? = null)
class MeshOptions(val name: String? = null, val material: Int, val maxInfluences: Int = 4, val doubleSided: Boolean = false, val visBone: Int? = null,
                  val refObject: Int? = null, val ref: DocObject? = null, val refDrawn: Boolean? = null, val cloneOf: Int? = null)
class MeshReport(val obj: Int, val name: String, val tris: Int, val verts: Int, val batches: Int, val slotsMax: Int, val envelopesNew: Int,
                 val numViewMtx: Long, val warnings: List<String>, val single: Boolean, val rigidBone: Int)
class CloneOptions(val name: String? = null, val layer: Int? = null, val tex: String? = null, val noEnv: Boolean = false, val bright2x: Boolean? = null,
                   val alphaTest: Boolean = false, val cull: Int? = null)

object Mdl0Build {
    private const val MAX_SLOTS = 10
    private fun m34(r: ByteArray, o: Int) = DoubleArray(12) { r.f32(o + 4 * it).toDouble() }
    private fun xf(m: DoubleArray, x: Double, y: Double, z: Double) = doubleArrayOf(m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11])
    private fun xfn(m: DoubleArray, x: Double, y: Double, z: Double): DoubleArray {
        val a = m[0] * x + m[1] * y + m[2] * z; val b = m[4] * x + m[5] * y + m[6] * z; val c = m[8] * x + m[9] * y + m[10] * z
        val l = JsMath.hypot(a, b, c).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
        return doubleArrayOf(a / l, b / l, c / l)
    }
    private fun u32(b: ByteArray, o: Int) = b.be32(o)

    fun boneTable(doc: Mdl0Doc): List<BoneInfo> = doc.bones.mapIndexed { i, b ->
        BoneInfo(b.name, i, b.raw.s32(0x0C), b.raw.s32(0x10), b.raw.be32(0x14), b.parent, m34(b.raw, 0x70), m34(b.raw, 0xA0))
    }
    private fun defIndex(doc: Mdl0Doc, name: String) = doc.defs.indexOfFirst { it.name == name }

    fun readMix(doc: Mdl0Doc): MutableList<MixOp> {
        val i = defIndex(doc, "NodeMix"); val ops = ArrayList<MixOp>()
        if (i < 0) return ops
        val d = doc.defs[i].data
        var p = 0
        while (d.u8(p) != 1) {
            when (d.u8(p)) {
                5 -> { ops.add(MixOp(5, d.be16(p + 1), d.be16(p + 3))); p += 5 }
                3 -> {
                    val n = d.u8(p + 3)
                    ops.add(MixOp(3, d.be16(p + 1), w = (0 until n).map { k -> d.be16(p + 4 + 6 * k) to d.f32(p + 6 + 6 * k).toDouble() }))
                    p += 4 + 6 * n
                }
                else -> throw IllegalArgumentException("NodeMix op ${d.u8(p)}")
            }
        }
        return ops
    }
    private fun writeMix(doc: Mdl0Doc, ops: List<MixOp>) {
        var n = 1
        for (o in ops) n += if (o.op == 5) 5 else 4 + 6 * o.w.size
        val d = ByteArray(n); var p = 0
        for (o in ops) {
            if (o.op == 5) { d[p] = 5; d.put16(p + 1, o.mtx); d.put16(p + 3, o.bone); p += 5; continue }
            d[p] = 3; d.put16(p + 1, o.mtx); d[p + 3] = o.w.size.toByte()
            o.w.forEachIndexed { k, (m, w) -> d.put16(p + 4 + 6 * k, m); d.putf32(p + 6 + 6 * k, w) }
            p += 4 + 6 * o.w.size
        }
        d[p] = 1
        setDef(doc, "NodeMix", d)
    }
    private fun setDef(doc: Mdl0Doc, name: String, data: ByteArray) {
        val i = defIndex(doc, name)
        if (i >= 0) doc.defs[i].data = data else doc.defs.add(DocDef(name, data))
    }

    fun readDraws(doc: Mdl0Doc): MutableList<DrawEntry> {
        val out = ArrayList<DrawEntry>()
        for (list in listOf("DrawOpa", "DrawXlu")) {
            val i = defIndex(doc, list); if (i < 0) continue
            val d = doc.defs[i].data
            var p = 0
            while (d.u8(p) == 4) { out.add(DrawEntry(list, d.be16(p + 1), d.be16(p + 3), d.be16(p + 5), d.u8(p + 7))); p += 8 }
        }
        return out
    }
    fun writeDraws(doc: Mdl0Doc, draws: List<DrawEntry>) {
        for (list in listOf("DrawOpa", "DrawXlu")) {
            val ds = draws.filter { it.list == list }; val i = defIndex(doc, list)
            if (ds.isEmpty()) { if (i >= 0) { doc.defs.removeAt(i); doc.order.remove("Defs") }; continue }
            val d = ByteArray(8 * ds.size + 1)
            ds.forEachIndexed { k, x -> d[8 * k] = 4; d.put16(8 * k + 1, x.mat); d.put16(8 * k + 3, x.obj); d.put16(8 * k + 5, x.bone); d[8 * k + 7] = x.prio.toByte() }
            d[d.size - 1] = 1
            setDef(doc, list, d)
        }
    }
    fun objIndex(o: DocObject) = o.head.s32(0x3C)
    fun matIndex(m: DocMaterial) = m.raw.s32(0x0C)
    private fun arrIndex(a: DocArray) = a.head.s32(0x10)

    /** the vertex attribute layout of an object's display list (CP VCD order) */
    fun vtxLayout(o: DocObject): List<Pair<String, Int>> {
        val lo = o.head.s32(0x0C); val hi = o.head.s32(0x10); val out = ArrayList<Pair<String, Int>>()
        if (lo and 1 != 0) out.add("pnmtx" to 1)
        for (t in 0 until 8) if ((lo shr (1 + t)) and 1 != 0) out.add("texmtx$t" to 1)
        for ((nm, sh) in listOf("pos" to 9, "nrm" to 11, "clr0" to 13, "clr1" to 15)) { val t = (lo shr sh) and 3; if (t != 0) out.add(nm to (if (t == 3) 2 else 1)) }
        for (t in 0 until 8) { val ty = (hi shr (2 * t)) and 3; if (ty != 0) out.add("uv$t" to (if (ty == 3) 2 else 1)) }
        return out
    }

    /** the Textures / Palettes dictionaries from the materials' layers */
    fun relinkTextures(doc: Mdl0Doc) {
        val T = LinkedHashMap<String, MutableList<IntArray>>(); val P = LinkedHashMap<String, MutableList<IntArray>>()
        doc.materials.forEachIndexed { i, mt -> mt.layers.forEachIndexed { k, L ->
            T.getOrPut(L.tex) { ArrayList() }.add(intArrayOf(i, k))
            L.pal?.let { P.getOrPut(it) { ArrayList() }.add(intArrayOf(i, k)) }
        } }
        doc.textures.clear(); T.keys.sorted().forEach { doc.textures.add(DocLink(it, T.getValue(it))) }
        doc.palettes.clear(); P.keys.sorted().forEach { doc.palettes.add(DocLink(it, P.getValue(it))) }
    }
    private fun recount(doc: Mdl0Doc) {
        var v = 0L; var f = 0L
        for (o in doc.objects) { v += o.head.be32(0x40); f += o.head.be32(0x44) }
        doc.info.put32(0x10, v); doc.info.put32(0x14, f)
    }
    private fun growBounds(doc: Mdl0Doc, min: DoubleArray, max: DoubleArray) {
        val I = doc.info
        val lo = DoubleArray(3) { k -> minOf(I.f32(0x28 + 4 * k).toDouble(), min[k]) }; val hi = DoubleArray(3) { k -> maxOf(I.f32(0x34 + 4 * k).toDouble(), max[k]) }
        for (k in 0 until 3) I.putf32(0x28 + 4 * k, lo[k])
        for (k in 0 until 3) I.putf32(0x34 + 4 * k, hi[k])
        doc.head = doc.head.copyOf(); val H = doc.head
        val blo = DoubleArray(3) { k -> minOf(H.f32(0x170 + 4 * k).toDouble(), min[k]) }; val bhi = DoubleArray(3) { k -> maxOf(H.f32(0x180 + 4 * k).toDouble(), max[k]) }
        val c = DoubleArray(3) { k -> (blo[k] + bhi[k]) / 2 }
        val r = JsMath.hypot(bhi[0] - blo[0], bhi[1] - blo[1], bhi[2] - blo[2]) / 2
        if (r > H.f32(0x16C) || (0 until 3).any { k -> blo[k] < H.f32(0x170 + 4 * k) || bhi[k] > H.f32(0x180 + 4 * k) }) {
            for (k in 0 until 3) H.putf32(0x160 + 4 * k, c[k])
            H.putf32(0x16C, maxOf(r, H.f32(0x16C).toDouble()))
            for (k in 0 until 3) H.putf32(0x170 + 4 * k, blo[k])
            for (k in 0 until 3) H.putf32(0x180 + 4 * k, bhi[k])
        }
    }

    fun addTexturePath(doc: Mdl0Doc, path: String) { if (path !in doc.texPaths) doc.texPaths = (doc.texPaths + path).toMutableList() }

    // -------------------------------------------------------------------------------------------- materials
    private const val TEV_C0 = 0x08f8af; private const val TEV_C1 = 0x18f0b0; private const val TEV_C1X1 = 0x08f0b0
    private const val TEV_A0 = 0x08ffc0; private const val TEV_A1 = 0x081ff0

    /** clone material `src`; returns the new material's document index */
    fun cloneMaterial(doc: Mdl0Doc, src: Int, opts: CloneOptions = CloneOptions()): Int {
        val s = doc.materials.getOrNull(src) ?: throw IllegalArgumentException("material tidak ada")
        val name = uniqueName(opts.name ?: (s.name + "_acc"), doc.materials.map { it.name })
        val raw = s.raw.copyOf(); val dl = s.dl.copyOf()
        raw.put32(0x0C, maxOf(-1L, doc.materials.maxOfOrNull { it.raw.be32(0x0C) } ?: -1L) + 1)
        val layers = s.layers.mapTo(ArrayList()) { DocLayer(it.tex, it.pal) }
        val colour = opts.layer ?: colourLayer(doc, src)
        if (opts.tex != null) layers[colour] = DocLayer(opts.tex, null)
        var shader = s.shader
        if (opts.noEnv) {
            val gx = Gx.parse(materialBytes(doc, src), 0)
            val map = raw.s32(Mdl0Docs.layerOff(s) + 0x34 * colour + 0x10)
            val st = gx?.stages?.firstOrNull { it.tex != 0 && it.map == map }
            val coord = st?.coord ?: 0
            val sh = doc.shaders[s.shader].raw.copyOf()
            basicShader(sh, map, coord, opts.bright2x != false)   // x2 as the game's materials, also for new textures
            sh.put32(0x08, doc.shaders.size)
            doc.shaders.add(DocShader(sh))
            shader = doc.shaders.size - 1
            doc.shaderNames.add(DocShaderName(name, shader))
            raw[0x16] = 2
        }
        if (opts.alphaTest) { setBP(dl, 0xF3, 0x3E0080); raw[0x1C] = 0 }
        if (opts.cull != null) raw.put32(0x18, opts.cull)
        doc.materials.add(DocMaterial(name, raw, dl, shader, layers))
        relinkTextures(doc)
        return doc.materials.size - 1
    }

    /**
     * the layer that carries the colour: the texture of the stage Gx.colourStage finds (the _BM of the METAL / ALPHA
     * materials, not the _MM that only masks the sphere map), else a _BM / _MM, else 0
     */
    fun colourLayer(doc: Mdl0Doc, mi: Int): Int {
        val mt = doc.materials[mi]; val gx = Gx.parse(materialBytes(doc, mi), 0)
        val lo = Mdl0Docs.layerOff(mt)
        fun mapOf(k: Int) = mt.raw.s32(lo + 0x34 * k + 0x10)
        val st = Gx.colourStage(gx)
        if (st >= 0) { val k = mt.layers.indices.indexOfFirst { mapOf(it) == gx!!.stages[st].map }; if (k >= 0) return k }
        val k = mt.layers.indexOfFirst { Regex("_BM\\d*$", RegexOption.IGNORE_CASE).containsMatchIn(it.tex) }
        return if (k >= 0) k else maxOf(0, mt.layers.indexOfFirst { Regex("_MM\\d*$", RegexOption.IGNORE_CASE).containsMatchIn(it.tex) })
    }
    /** the material as one block (raw + DL at +0x3C) with its shader at +0x28, as Gx.parse expects */
    fun materialBytes(doc: Mdl0Doc, mi: Int): ByteArray {
        val mt = doc.materials[mi]; val dlAt = (mt.raw.size + 31) and 31.inv(); val sh = if (mt.shader >= 0) doc.shaders[mt.shader].raw else null
        val b = ByteArray(dlAt + mt.dl.size + (sh?.size ?: 0))
        mt.raw.copyInto(b); mt.dl.copyInto(b, dlAt)
        b.put32(0, dlAt + mt.dl.size); b.put32(0x3C, dlAt)
        if (sh != null) { sh.copyInto(b, dlAt + mt.dl.size); b.put32(0x28, dlAt + mt.dl.size) } else b.put32(0x28, 0)
        return b
    }
    /**
     * two stages: texture (map, coord) x light, then x2 / x1. +0x10 is the texture map of each texture coordinate
     * (ResTev texCoordToTexMapID, 0xFF unused): the game sets the coordinate's scale from that map's size, so the map
     * goes in the coordinate's slot (a coordinate left at 0xFF keeps the previous draw's scale: the Kasuga bunny bug)
     */
    private fun basicShader(sh: ByteArray, map: Int, coord: Int, x2: Boolean) {
        val out = ByteArray(sh.size)
        sh.copyInto(out, 0, 0, 0x20)
        out[0x0C] = 2
        out.fill(0xFF.toByte(), 0x10, 0x18); out[0x10 + coord] = map.toByte()
        var p = 0x20; var q = 0x20
        while (p < sh.size && !(sh.u8(p) == 0x61 && p + 1 < sh.size && sh.u8(p + 1) == 0x27)) {
            if (sh.u8(p) == 0x61) { sh.copyInto(out, q, p, minOf(sh.size, p + 5)); q += 5; p += 5 } else p++
        }
        fun bp(r: Int, v: Int) { out[q] = 0x61; out[q + 1] = r.toByte(); out[q + 2] = (v shr 16).toByte(); out[q + 3] = (v shr 8).toByte(); out[q + 4] = v.toByte(); q += 5 }
        bp(0x27, 0xFFFFFF)
        bp(0xFE, 0xFFFFF0); bp(0xF6, 0)
        bp(0x28, (0x03F shl 12) or (0 shl 7) or (1 shl 6) or (coord shl 3) or map)
        bp(0xC0, TEV_C0); bp(0xC2, if (x2) TEV_C1 else TEV_C1X1); bp(0xC1, TEV_A0); bp(0xC3, TEV_A1)
        bp(0x10, 0); bp(0x11, 0)
        out.copyInto(sh)
    }
    private fun setBP(dl: ByteArray, reg: Int, v: Int) {
        var p = 0
        while (p + 5 <= dl.size) {
            if (dl.u8(p) == 0x61 && dl.u8(p + 1) == reg) { dl[p + 2] = (v shr 16).toByte(); dl[p + 3] = (v shr 8).toByte(); dl[p + 4] = v.toByte(); return }
            p += if (dl.u8(p) == 0x61) 5 else if (dl.u8(p) == 0x10) 5 + 4 * (dl.be16(p + 1) + 1) else 1
        }
        throw IllegalArgumentException("register BP ${Integer.toHexString(reg)} tidak ada di material")
    }
    fun uniqueName(base: String, taken: List<String>): String {
        var n = base.take(48); var k = 1
        while (n in taken) n = "${base.take(44)}_${k++}"
        return n
    }

    // -------------------------------------------------------------------------------------------- meshes
    private fun toFixed3(x: Double): String = BigDecimal(x).setScale(3, RoundingMode.HALF_UP).toPlainString().let { if (it.startsWith("-") && it.trimStart('-').all { c -> c == '0' || c == '.' }) it.substring(1) else it }

    fun addMesh(doc: Mdl0Doc, mesh: MeshInput, opts: MeshOptions): MeshReport {
        val bones = boneTable(doc); val warnings = ArrayList<String>()
        val draws = readDraws(doc)
        val mi = opts.material
        if (doc.materials.getOrNull(mi) == null) throw IllegalArgumentException("material tidak ada")
        val multi = if (opts.ref != null) vtxLayout(opts.ref).any { it.first == "pnmtx" } else doc.objects.any { o -> vtxLayout(o).any { it.first == "pnmtx" } }
        val ref = opts.ref ?: doc.objects.getOrNull(opts.refObject ?: refObjectFor(doc, draws, mi, opts.cloneOf, multi)) ?: throw IllegalArgumentException("model tanpa objek acuan")
        val single = !multi
        val refDrawn = opts.refDrawn ?: draws.any { x -> x.obj == objIndex(ref) && listOfNotNull(mi, opts.cloneOf).any { i -> doc.materials.getOrNull(i) != null && x.mat == matIndex(doc.materials[i]) } }
        val texmtx: List<Int> = if (!multi) emptyList() else if (refDrawn) vtxLayout(ref).filter { it.first.startsWith("texmtx") }.map { it.first.substring(6).toInt() } else envTexgens(doc, mi)
        var index = mesh.index; var nv = mesh.pos.size / 3
        val nrm0 = mesh.nrm ?: computeNormals(mesh.pos, index)
        var pos = mesh.pos; var nrm = nrm0; var uv = mesh.uv; var col = mesh.col; var joints = mesh.joints; var weights = mesh.weights
        // a material lit from the vertex colour (the game's hair) gets white ones when the mesh has none (else the GPU
        // reads whatever colour it last had: Dolphin white, the Wii undefined)
        if (col == null && vertexColourLit(doc, mi)) col = FloatArray(nv * 4) { 1f }
        if (opts.doubleSided) {
            fun dup(a: FloatArray, neg: Boolean = false): FloatArray { val o = FloatArray(a.size * 2); a.copyInto(o); for (i in a.indices) o[a.size + i] = if (neg) -a[i] else a[i]; return o }
            pos = dup(pos); nrm = dup(nrm, true); uv = uv?.let { dup(it) }; col = col?.let { dup(it) }
            if (joints != null) { val j = IntArray(joints.size * 2); joints.copyInto(j); joints.copyInto(j, joints.size); joints = j; weights = dup(weights!!) }
            val idx = IntArray(index.size * 2)
            index.copyInto(idx)
            var t = 0
            while (t < index.size) { idx[index.size + t] = index[t] + nv; idx[index.size + t + 1] = index[t + 2] + nv; idx[index.size + t + 2] = index[t + 1] + nv; t += 3 }
            index = idx; nv *= 2
        }
        val maxInf = maxOf(1, minOf(4, if (opts.maxInfluences == 0) 4 else opts.maxInfluences))
        val mix = readMix(doc)
        fun envKey(w: List<Pair<Int, Double>>) = w.joinToString("|") { (m, x) -> "$m:${toFixed3(x)}" }
        val envByKey = HashMap<String, Int>()
        for (o in mix) if (o.op == 3) envByKey[envKey(o.w.sortedWith { a, b -> a.first - b.first })] = o.mtx
        val op5 = mix.filter { it.op == 5 }.map { it.mtx }.toHashSet()
        val vMtx = IntArray(nv)
        var envNew = 0; var rigidBone = -1
        if (single) {
            rigidBone = mesh.bone ?: joints?.get(0) ?: bones.indexOfFirst { it.mtx == ref.head.s32(0x08) }
            vMtx.fill(bones.getOrNull(rigidBone)?.mtx ?: ref.head.s32(0x08))
            if (joints != null && (0 until nv).map { joints[4 * it] }.toSet().size > 1) warnings.add("Objek ini hanya bisa ikut satu tulang: semua titik dipasang ke ${bones[rigidBone].name}.")
        } else for (v in 0 until nv) {
            var inf = ArrayList<Pair<Int, Double>>()
            if (joints != null) {
                for (k in 0 until 4) if (weights!![4 * v + k] > 0.001) inf.add(joints[4 * v + k] to weights[4 * v + k].toDouble())
                inf.sortWith { a, b -> Rmd.jsCmp(b.second - a.second) }
                if (inf.size > maxInf) inf = ArrayList(inf.subList(0, maxInf))
                if (inf.isEmpty()) inf.add((mesh.bone ?: 0) to 1.0)
            } else inf.add((mesh.bone ?: 0) to 1.0)
            var sum = 0.0
            for (x in inf) sum += x.second
            var q = inf.map { (b, w) -> intArrayOf(b, JsMath.roundI(w / sum * 100)) }.filter { it[1] > 0 }.toMutableList()
            if (q.isEmpty()) q = mutableListOf(intArrayOf(inf[0].first, 100))
            val tot = q.sumOf { it[1] }
            q[0][1] += 100 - tot
            if (q.size == 1) { vMtx[v] = bones[q[0][0]].mtx; continue }
            val w = q.map { (b, x) -> bones[b].mtx to x / 100.0 }.sortedWith { a, b -> a.first - b.first }
            val key = envKey(w)
            var id = envByKey[key]
            if (id == null) {
                id = doc.mtx.size; doc.mtx.add(-1)
                mix.add(MixOp(3, id, w = w))
                envByKey[key] = id; envNew++
                for ((m) in w) if (m !in op5) {
                    val b = bones.first { it.mtx == m }
                    val at = mix.indexOfFirst { it.op == 3 }
                    mix.add(if (at < 0) mix.size else at, MixOp(5, m, b.index))
                    op5.add(m)
                }
            }
            vMtx[v] = id
        }
        if (envNew != 0) writeMix(doc, mix)
        val isEnv = mix.filter { it.op == 3 }.map { it.mtx }.toHashSet()
        val boneOfMtx = HashMap<Int, BoneInfo>().also { m -> bones.forEach { m[it.mtx] = it } }
        val P = FloatArray(nv * 3); val N = FloatArray(nv * 3)
        val min = doubleArrayOf(1e9, 1e9, 1e9); val max = doubleArrayOf(-1e9, -1e9, -1e9)
        for (v in 0 until nv) {
            var p = doubleArrayOf(pos[3 * v].toDouble(), pos[3 * v + 1].toDouble(), pos[3 * v + 2].toDouble())
            var n = doubleArrayOf(nrm[3 * v].toDouble(), nrm[3 * v + 1].toDouble(), nrm[3 * v + 2].toDouble())
            for (k in 0 until 3) { min[k] = minOf(min[k], p[k]); max[k] = maxOf(max[k], p[k]) }
            if (vMtx[v] !in isEnv) { val b = boneOfMtx[vMtx[v]]; if (b != null) { p = xf(b.inv, p[0], p[1], p[2]); n = xfn(b.inv, n[0], n[1], n[2]) } }
            for (k in 0 until 3) { P[3 * v + k] = p[k].toFloat(); N[3 * v + k] = n[k].toFloat() }
        }
        val tris = ArrayList<IntArray>()
        var t0 = 0
        while (t0 < index.size) { tris.add(intArrayOf(index[t0], index[t0 + 1], index[t0 + 2])); t0 += 3 }
        tris.sortWith { a, b -> vMtx[a[0]] - vMtx[b[0]] }
        class Batch { val slots = ArrayList<Int>(); val tris = ArrayList<IntArray>() }
        val batches = ArrayList<Batch>()
        var cur: Batch? = null
        for (tri in tris) {
            val ms = LinkedHashSet<Int>(); for (v in tri) ms.add(vMtx[v])
            val c0 = cur
            val c = if (c0 == null || ms.count { it !in c0.slots } + c0.slots.size > MAX_SLOTS) Batch().also { batches.add(it) } else c0
            cur = c
            for (m in ms) if (m !in c.slots) c.slots.add(m)
            c.tris.add(tri)
        }
        if (single) batches.forEach { it.slots.clear(); it.slots.add(vMtx[0]) }
        if (nv > 65535) throw IllegalArgumentException("terlalu banyak titik ($nv); maksimal 65535 per objek")
        val name = uniqueName(opts.name ?: "acc", doc.objects.map { it.name })
        val arrName = "${name}__${doc.materials[mi].name}"
        val posA = newArray(doc, "Vertices", arrName, P, 3, minmax = true)
        val nrmA = newArray(doc, "Normals", arrName, N, 3, normal = true)
        val uvA = uv?.let { newArray(doc, "UVs", "#${doc.arrays.getValue("UVs").size}", it, 2, minmax = true) }
        val clrA = col?.let { newColorArray(doc, arrName, it) }
        if (uv == null) warnings.add("Model tidak punya UV: tekstur akan tampil satu warna.")
        val hasPn = !single; val nTex = texmtx.size
        val attrs = ArrayList<String>()
        if (hasPn) attrs.add("pnmtx")
        for (t in texmtx) attrs.add("texmtx$t")
        attrs.add("pos"); attrs.add("nrm")
        if (clrA != null) attrs.add("clr0")
        if (uvA != null) attrs.add("uv0")
        val vsz: Int = attrs.sumOf { if (it.contains("mtx")) 1.toInt() else 2.toInt() }
        val parts = ArrayList<ByteArray>()
        var nVtx = 0; var nTri = 0; var slotsMax = 0
        for (b in batches) {
            slotsMax = maxOf(slotsMax, b.slots.size)
            if (hasPn) {
                val loads = ArrayList<IntArray>()
                if (nTex != 0) b.slots.forEachIndexed { s, m -> loads.add(intArrayOf(0x30, m, 0xB000 or (0x78 + 12 * s))) }
                b.slots.forEachIndexed { s, m -> loads.add(intArrayOf(0x20, m, 0xB000 or (12 * s))) }
                b.slots.forEachIndexed { s, m -> loads.add(intArrayOf(0x28, m, 0x8000 or (0x400 + 9 * s))) }
                val L = ByteArray(5 * loads.size)
                loads.forEachIndexed { k, (op, m, a) -> L[5 * k] = op.toByte(); L.put16(5 * k + 1, m); L.put16(5 * k + 3, a) }
                parts.add(L)
            }
            var i = 0
            while (i < b.tris.size) {
                val chunk = b.tris.subList(i, minOf(b.tris.size, i + 21000))
                val B = ByteArray(3 + chunk.size * 3 * vsz)
                B[0] = 0x90.toByte(); B.put16(1, chunk.size * 3)
                var o = 3
                for (t in chunk) for (v in intArrayOf(t[0], t[2], t[1])) {
                    val s = if (hasPn) b.slots.indexOf(vMtx[v]) else 0
                    for (at in attrs) {
                        when {
                            at == "pnmtx" -> B[o++] = (3 * s).toByte()
                            at.startsWith("texmtx") -> B[o++] = (30 + 3 * s).toByte()
                            else -> { B.put16(o, v); o += 2 }
                        }
                    }
                }
                parts.add(B); nVtx += chunk.size * 3; nTri += chunk.size
                i += 21000
            }
        }
        val dlLen = parts.sumOf { it.size }
        val prim = ByteArray((dlLen + 31) and 31.inv())
        var o = 0
        for (x in parts) { x.copyInto(prim, o); o += x.size }
        val texBits = texmtx.fold(0) { v, t -> v or (1 shl (1 + t)) }
        val vcdLo = (if (hasPn) 1 else 0) or texBits or (3 shl 9) or (3 shl 11) or (if (clrA != null) 3 shl 13 else 0)
        val vcdHi = if (uvA != null) 3 else 0
        val xfSpec = (if (clrA != null) 1 else 0) or (1 shl 2) or ((if (uvA != null) 1 else 0) shl 4)
        val flags = (if (hasPn) 1 else 0) or texBits or (1 shl 9) or (1 shl 10) or (if (clrA != null) 1 shl 11 else 0) or (if (uvA != null) 1 shl 13 else 0)
        val head = ref.head.copyOf()
        head.put32(0x08, if (single) vMtx[0] else -1)
        head.put32(0x0C, vcdLo); head.put32(0x10, vcdHi); head.put32(0x14, xfSpec); head.put32(0x30, flags)
        head.put32(0x3C, maxOf(-1L, doc.objects.maxOfOrNull { it.head.be32(0x3C) } ?: -1L) + 1)
        head.put32(0x24, prim.size); head.put32(0x28, prim.size)
        head.put32(0x40, nVtx); head.put32(0x44, nTri)
        head.put16(0x48, arrIndex(posA.first)); head.put16(0x4A, arrIndex(nrmA.first)); head.put16(0x4C, clrA?.let { arrIndex(it) } ?: 0xFFFF); head.put16(0x4E, 0xFFFF)
        head.put16(0x50, uvA?.let { arrIndex(it.first) } ?: 0xFFFF)
        var k = 0x52
        while (k < 0x64) { head.put16(k, 0xFFFF); k += 2 }
        val setup = setupDL(ref.setup, vcdLo, vcdHi, xfSpec, posA.third, uvA?.second ?: 3, uvA?.third ?: 0, clrA != null)
        val mtxList = if (single) ArrayList() else batches.flatMap { it.slots }.toSortedSet().toMutableList()
        doc.objects.add(DocObject(name, head, mtxList, setup, prim))
        val newObj = doc.objects.size - 1
        val mat = doc.materials[mi]; val xlu = (mat.raw.s32(0x10) and Int.MIN_VALUE) != 0
        val visBone = opts.visBone ?: defaultVisBone(doc, draws)
        draws.add(DrawEntry(if (xlu) "DrawXlu" else "DrawOpa", matIndex(mat), objIndex(doc.objects[newObj]), visBone, 0))
        writeDraws(doc, draws)
        val maxId = batches.flatMap { it.slots }.maxOrNull() ?: Int.MIN_VALUE
        if (maxId.toLong() >= doc.info.be32(0x1C)) doc.info.put32(0x1C, doc.mtx.size)
        recount(doc)
        growBounds(doc, min, max)
        return MeshReport(newObj, name, nTri, nv, batches.size, slotsMax, envNew, doc.info.be32(0x1C), warnings, single, rigidBone)
    }

    fun refObjectFor(doc: Mdl0Doc, draws: List<DrawEntry>, mi: Int, cloneOf: Int?, multi: Boolean): Int {
        fun fits(o: DocObject) = vtxLayout(o).any { it.first == "pnmtx" } == multi
        val want = listOfNotNull(mi, cloneOf).map { matIndex(doc.materials[it]) }
        for (w in want) for (d in draws.filter { it.mat == w }) {
            val k = doc.objects.indexOfFirst { objIndex(it) == d.obj && fits(it) }
            if (k >= 0) return k
        }
        var best = -1
        doc.objects.forEachIndexed { i, o -> if (fits(o) && (best < 0 || o.head.be32(0x44) > doc.objects[best].head.be32(0x44))) best = i }
        return maxOf(0, best)
    }
    /** whether a material's light channel 0 takes its material colour or alpha from the vertex colour */
    fun vertexColourLit(doc: Mdl0Doc, mi: Int): Boolean {
        val ch = Gx.parse(materialBytes(doc, mi), 0)?.chans?.getOrNull(0) ?: return false
        return (ch.ctrlC and 1L) != 0L || (ch.ctrlA and 1L) != 0L
    }
    fun envTexgens(doc: Mdl0Doc, mi: Int): List<Int> {
        val gx = Gx.parse(materialBytes(doc, mi), 0) ?: return emptyList()
        return gx.texgens.mapIndexed { i, t -> if (t.src == 1 || t.src == 3 || t.src == 4) i else -1 }.filter { it >= 0 }
    }
    private fun defaultVisBone(doc: Mdl0Doc, draws: List<DrawEntry>): Int {
        var bestF = -1L; var bone = 0; var found = false
        for (d in draws) { val o = doc.objects.firstOrNull { objIndex(it) == d.obj }; if (o != null && (!found || o.head.be32(0x44) > bestF)) { found = true; bestF = o.head.be32(0x44); bone = d.bone } }
        return if (found) bone else 0
    }
    fun computeNormals(pos: FloatArray, index: IntArray): FloatArray {
        val n = FloatArray(pos.size)
        var t = 0
        while (t < index.size) {
            val a = index[t]; val b = index[t + 1]; val c = index[t + 2]
            val ux = pos[3 * b].toDouble() - pos[3 * a]; val uy = pos[3 * b + 1].toDouble() - pos[3 * a + 1]; val uz = pos[3 * b + 2].toDouble() - pos[3 * a + 2]
            val vx = pos[3 * c].toDouble() - pos[3 * a]; val vy = pos[3 * c + 1].toDouble() - pos[3 * a + 1]; val vz = pos[3 * c + 2].toDouble() - pos[3 * a + 2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            for (v in intArrayOf(a, b, c)) { n[3 * v] = (n[3 * v] + nx).toFloat(); n[3 * v + 1] = (n[3 * v + 1] + ny).toFloat(); n[3 * v + 2] = (n[3 * v + 2] + nz).toFloat() }
            t += 3
        }
        var i = 0
        while (i < n.size) {
            val l = JsMath.hypot(n[i].toDouble(), n[i + 1].toDouble(), n[i + 2].toDouble()).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
            n[i] = (n[i] / l).toFloat(); n[i + 1] = (n[i + 1] / l).toFloat(); n[i + 2] = (n[i + 2] / l).toFloat()
            i += 3
        }
        return n
    }

    /** a new vertex array (s16 with fraction bits for the range; normals s16 / 14; UVs in 0..2 u16 / 15): (array, type, frac) */
    private fun newArray(doc: Mdl0Doc, sec: String, name: String, data: FloatArray, comps: Int, minmax: Boolean = false, normal: Boolean = false): Triple<DocArray, Int, Int> {
        val n = data.size / comps
        var maxAbs = 0.0; var allPos = true
        for (v in data) { maxAbs = maxOf(maxAbs, Math.abs(v.toDouble())); if (v < 0) allPos = false }
        var type = 3; var frac: Int
        if (normal) frac = 14
        else if (sec == "UVs" && allPos && maxAbs < 1.99) { type = 2; frac = 15 }
        else { frac = 0; while (frac < 15 && maxAbs * (1 shl (frac + 1)) <= 32767) frac++ }
        val stride = 2 * comps; val raw = ByteArray((n * stride + 31) and 31.inv()); val sc = (1 shl frac).toDouble()
        for (i in data.indices) {
            var q = JsMath.round(data[i] * sc)
            q = if (type == 2) maxOf(0.0, minOf(65535.0, q)) else maxOf(-32768.0, minOf(32767.0, q))
            raw.put16(2 * i, q.toInt() and 0xFFFF)
        }
        val hlen = if (normal) 0x20 else 0x40; val head = ByteArray(hlen)
        val list = doc.arrays.getValue(sec)
        val idx = maxOf(-1, list.maxOfOrNull { arrIndex(it) } ?: -1) + 1
        head.put32(0x10, idx); head.put32(0x14, if (normal) 0 else 1); head.put32(0x18, type)
        head[0x1C] = frac.toByte(); head[0x1D] = stride.toByte(); head.put16(0x1E, n)
        if (minmax) for (k in 0 until comps) {
            var lo = 1e9; var hi = -1e9
            var i = k
            while (i < data.size) { lo = minOf(lo, data[i].toDouble()); hi = maxOf(hi, data[i].toDouble()); i += comps }
            head.putf32(0x20 + 4 * k, lo); head.putf32(0x20 + 4 * comps + 4 * k, hi)
        }
        val a = DocArray(uniqueName(name, list.map { it.name }), head, raw)
        list.add(a)
        return Triple(a, type, frac)
    }
    private fun newColorArray(doc: Mdl0Doc, name: String, col: FloatArray): DocArray {
        val n = col.size / 4; val raw = ByteArray((4 * n + 31) and 31.inv())
        for (i in col.indices) raw[i] = maxOf(0.0, minOf(255.0, JsMath.round(col[i] * 255.0))).toInt().toByte()
        val head = ByteArray(0x20)
        val list = doc.arrays.getValue("Colors")
        head.put32(0x10, maxOf(-1, list.maxOfOrNull { arrIndex(it) } ?: -1) + 1); head.put32(0x14, 1); head.put32(0x18, 5)
        head[0x1C] = 4; head.put16(0x1E, n)
        val a = DocArray(uniqueName(name, list.map { it.name }), head, raw)
        list.add(a)
        return a
    }

    /** the object setup display list (NW4R ResPrePrimDL at fixed offsets): the reference's copy with the values patched */
    fun setupDL(refSetup: ByteArray, vcdLo: Int, vcdHi: Int, xfSpec: Int, posFrac: Int, uvFmt: Int, uvFrac: Int, colour: Boolean): ByteArray {
        val r = refSetup
        val ok = r.size >= 0x32 && r.u8(0x0A) == 0x08 && r.u8(0x0B) == 0x50 && r.u8(0x10) == 0x08 && r.u8(0x11) == 0x60 &&
            r.u8(0x16) == 0x10 && r.be16(0x19) == 0x1008 && r.u8(0x20) == 0x08 && r.u8(0x21) == 0x70 && r.u8(0x26) == 0x08 && r.u8(0x27) == 0x80 &&
            r.u8(0x2C) == 0x08 && r.u8(0x2D) == 0x90
        if (!ok) throw IllegalArgumentException("setup display list objek acuan tak dikenal")
        val out = r.copyOf()
        var a = out.s32(0x22)
        fun set(v: Int, sh: Int, bits: Int, x: Int) = (v and (((1 shl bits) - 1) shl sh).inv()) or ((x and ((1 shl bits) - 1)) shl sh)
        a = set(a, 0, 1, 1); a = set(a, 1, 3, 3); a = set(a, 4, 5, posFrac)
        a = set(a, 9, 1, 0); a = set(a, 10, 3, 3)
        if (colour) { a = set(a, 13, 1, 1); a = set(a, 14, 3, 5) }
        a = set(a, 21, 1, 1); a = set(a, 22, 3, uvFmt); a = set(a, 25, 5, uvFrac)
        a = set(a, 30, 1, 1)
        out.put32(0x0C, vcdLo); out.put32(0x12, vcdHi); out.put32(0x1B, xfSpec); out.put32(0x22, a)
        return out
    }

    // -------------------------------------------------------------------------------------------- hide / remove
    /** hide an object: its draw entries go */
    fun hideObject(doc: Mdl0Doc, k: Int) {
        val id = objIndex(doc.objects[k])
        writeDraws(doc, readDraws(doc).filter { it.obj != id })
    }
    /** remove an object and the vertex arrays only it uses; objects, draws and arrays renumbered */
    fun removeObject(doc: Mdl0Doc, k: Int) {
        val ob = doc.objects[k]; val id = objIndex(ob)
        val draws = readDraws(doc).filter { it.obj != id }.map { d -> DrawEntry(d.list, d.mat, if (d.obj > id) d.obj - 1 else d.obj, d.bone, d.prio) }
        doc.objects.removeAt(k)
        for (o in doc.objects) if (objIndex(o) > id) { o.head = o.head.copyOf(); o.head.put32(0x3C, objIndex(o) - 1) }
        writeDraws(doc, draws)
        doc.order.remove("Objects")
        val fields = mapOf("Vertices" to listOf(0x48), "Normals" to listOf(0x4A), "Colors" to listOf(0x4C, 0x4E), "UVs" to listOf(0x50, 0x52, 0x54, 0x56, 0x58, 0x5A, 0x5C, 0x5E))
        for (sec in Mdl0Docs.ARRAYS) for (f in fields.getValue(sec)) {
            val ai = ob.head.s16(f)
            if (ai < 0 || doc.objects.any { o -> fields.getValue(sec).any { g -> o.head.s16(g) == ai } }) continue
            val list = doc.arrays.getValue(sec)
            val at = list.indexOfFirst { arrIndex(it) == ai }
            if (at < 0) continue
            list.removeAt(at)
            for (a in list) if (arrIndex(a) > ai) { a.head = a.head.copyOf(); a.head.put32(0x10, arrIndex(a) - 1) }
            for (o in doc.objects) for (g in fields.getValue(sec)) { val v = o.head.s16(g); if (v > ai) { o.head = o.head.copyOf(); o.head.put16(g, v - 1) } }
            doc.order.remove(sec)
        }
        recount(doc)
    }
    fun objectDraws(doc: Mdl0Doc, k: Int): List<DrawEntry> { val id = objIndex(doc.objects[k]); return readDraws(doc).filter { it.obj == id } }
}
