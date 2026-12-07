// The parts of a 3D import that need no UI (port of m3dmesh.js): a glTF import merged into one mesh in model space,
// its texture encoded, and applied to a model document (texture path + TEX member, material clone, replace, addMesh).
package io.github.dezer04.sb3umodstudio.core

class MergedMesh(val pos: FloatArray, val nrm: FloatArray, val uv: FloatArray?, val col: FloatArray?, val index: IntArray,
                 val jointNames: MutableList<String>?, val jointIdx: IntArray?, val weights: FloatArray?)
class EncodedTex(val data: ByteArray, val w: Int, val h: Int, val mips: Int, val rgba: ByteArray)
class ImportParams(val mesh: MergedMesh, val skin: Boolean, val joint: String?, val baseMat: String, val tex: EncodedTex?, val noEnv: Boolean = false,
                   val alphaTest: Boolean = false, val doubleSided: Boolean = false, val maxInf: Int = 4, val replace: String? = null, val name: String? = null)
class ImportResult(val report: MeshReport, val texName: String?, val texPath: String?)

object M3dMesh {
    private fun short(n: String) = n.substringAfterLast('\\')

    /** all primitives of an import as one mesh in model space (cm, the gizmo transform T, column-major 4x4, baked in) */
    fun mergeImport(prims: List<GlbPrim>, unit: Double, T: DoubleArray?, skin: Boolean): MergedMesh {
        var nv = 0; var ni = 0
        for (p in prims) { nv += p.pos.size / 3; ni += p.index.size }
        val pos = FloatArray(nv * 3); val nrm = FloatArray(nv * 3); val uv = FloatArray(nv * 2); val index = IntArray(ni)
        val hasUV = prims.any { it.uv != null }; val hasCol = prims.all { it.col != null }
        val col = if (hasCol) FloatArray(nv * 4) else null
        val jointNames: MutableList<String>? = if (skin && prims.any { it.joints != null }) ArrayList() else null
        val jointIdx = if (jointNames != null) IntArray(nv * 4) else null; val weights = if (jointNames != null) FloatArray(nv * 4) else null
        val e = T ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        var vo = 0; var io = 0
        for (p in prims) {
            val n = p.pos.size / 3
            val nr = p.nrm ?: computeN(p.pos, p.index)
            for (v in 0 until n) {
                val x = p.pos[3 * v] * unit; val y = p.pos[3 * v + 1] * unit; val z = p.pos[3 * v + 2] * unit
                pos[3 * (vo + v)] = (e[0] * x + e[4] * y + e[8] * z + e[12]).toFloat(); pos[3 * (vo + v) + 1] = (e[1] * x + e[5] * y + e[9] * z + e[13]).toFloat()
                pos[3 * (vo + v) + 2] = (e[2] * x + e[6] * y + e[10] * z + e[14]).toFloat()
                val a = nr[3 * v].toDouble(); val b = nr[3 * v + 1].toDouble(); val c = nr[3 * v + 2].toDouble()
                val q0 = e[0] * a + e[4] * b + e[8] * c; val q1 = e[1] * a + e[5] * b + e[9] * c; val q2 = e[2] * a + e[6] * b + e[10] * c
                val l = JsMath.hypot(q0, q1, q2).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
                nrm[3 * (vo + v)] = (q0 / l).toFloat(); nrm[3 * (vo + v) + 1] = (q1 / l).toFloat(); nrm[3 * (vo + v) + 2] = (q2 / l).toFloat()
                p.uv?.let { u -> uv[2 * (vo + v)] = u[2 * v]; uv[2 * (vo + v) + 1] = u[2 * v + 1] }
                if (col != null) for (k in 0 until 4) col[4 * (vo + v) + k] = p.col!![4 * v + k]
                if (jointNames != null) for (k in 0 until 4) {
                    val w = if (p.joints != null) p.weights!![4 * v + k] else (if (k != 0) 0f else 1f)
                    val nm: String? = if (p.joints != null) p.joints.getOrNull(p.jointIdx!![4 * v + k]) else (p.parentJoint ?: p.ancestors.firstOrNull())
                    var j = if (nm == null) 0 else jointNames.indexOf(nm)
                    if (nm != null && j < 0) { jointNames.add(nm); j = jointNames.size - 1 }
                    jointIdx!![4 * (vo + v) + k] = maxOf(0, j); weights!![4 * (vo + v) + k] = w
                }
            }
            for (t in p.index.indices) index[io + t] = p.index[t] + vo
            vo += n; io += p.index.size
        }
        val det = e[0] * (e[5] * e[10] - e[9] * e[6]) - e[4] * (e[1] * e[10] - e[9] * e[2]) + e[8] * (e[1] * e[6] - e[5] * e[2])
        if (det < 0) { var t = 0; while (t + 2 < index.size) { val s = index[t + 1]; index[t + 1] = index[t + 2]; index[t + 2] = s; t += 3 } }
        return MergedMesh(pos, nrm, if (hasUV) uv else null, col, index, jointNames, jointIdx, weights)
    }

    private fun computeN(pos: FloatArray, index: IntArray): FloatArray {
        val n = FloatArray(pos.size)
        var t = 0
        while (t + 2 < index.size) {
            val a = index[t]; val b = index[t + 1]; val c = index[t + 2]
            val u0 = pos[3 * b].toDouble() - pos[3 * a]; val u1 = pos[3 * b + 1].toDouble() - pos[3 * a + 1]; val u2 = pos[3 * b + 2].toDouble() - pos[3 * a + 2]
            val w0 = pos[3 * c].toDouble() - pos[3 * a]; val w1 = pos[3 * c + 1].toDouble() - pos[3 * a + 1]; val w2 = pos[3 * c + 2].toDouble() - pos[3 * a + 2]
            val x = u1 * w2 - u2 * w1; val y = u2 * w0 - u0 * w2; val z = u0 * w1 - u1 * w0
            for (v in intArrayOf(a, b, c)) { n[3 * v] = (n[3 * v] + x).toFloat(); n[3 * v + 1] = (n[3 * v + 1] + y).toFloat(); n[3 * v + 2] = (n[3 * v + 2] + z).toFloat() }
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

    /** nearest-neighbour resize (the JS's Node path; the app may pass a smoother one, like the browser's canvas) */
    fun resizeNearest(src: ByteArray, sw: Int, sh: Int, w: Int, h: Int): ByteArray {
        val out = ByteArray(w * h * 4)
        for (y in 0 until h) for (x in 0 until w) {
            val sx = Math.floor(x * sw.toDouble() / w).toInt(); val sy = Math.floor(y * sh.toDouble() / h).toInt()
            src.copyInto(out, (y * w + x) * 4, (sy * sw + sx) * 4, (sy * sw + sx) * 4 + 4)
        }
        return out
    }

    /** an image -> a power-of-two CMPR texture (longest side `size`), mips that keep level 0's alpha coverage */
    fun encodeTexture(img: Rgba, size: Int, alphaTest: Boolean, resize: (ByteArray, Int, Int, Int, Int) -> ByteArray = ::resizeNearest): EncodedTex {
        fun pot(v: Int): Int { var p = 8; while (p * 2 <= v && p < 1024) p *= 2; return p }
        val k = size.toDouble() / maxOf(img.w, img.h)
        fun side(s: Int): Int { val r = JsMath.roundI(s * minOf(1.0, k)); return minOf(1024, pot(maxOf(8, if (r == 0) 8 else r))) }
        val w = side(img.w); val h = side(img.h)
        var rgba = img.rgba
        if (w != img.w || h != img.h) rgba = resize(img.rgba, img.w, img.h, w, h)
        val mips = maxOf(1, minOf(6, 1 + (31 - Integer.numberOfLeadingZeros(minOf(w, h) / 8))))
        fun cover(a: ByteArray): Double { var n = 0; var i = 3; while (i < a.size) { if (a.u8(i) >= 128) n++; i += 4 }; return n / (a.size / 4.0) }
        val c0 = cover(rgba); val parts = ArrayList<ByteArray>()
        var cur = rgba; var cw = w; var ch = h
        for (i in 0 until mips) {
            if (i > 0) {
                cur = Tex.downsample(cur, cw, ch); cw = maxOf(1, cw shr 1); ch = maxOf(1, ch shr 1)
                if (alphaTest && c0 > 0 && c0 < 1) {
                    val al = ArrayList<Int>(); var q = 3
                    while (q < cur.size) { al.add(cur.u8(q)); q += 4 }
                    al.sortWith { a, b -> b - a }
                    val t = maxOf(1, minOf(254, al[minOf(al.size - 1, maxOf(0, JsMath.roundI(c0 * al.size) - 1))]))
                    q = 3
                    while (q < cur.size) { cur[q] = if (cur.u8(q) >= t) 255.toByte() else 0; q += 4 }
                }
            }
            parts.add(Tex.encodeLevel(cur, cw, ch, 14))
        }
        return EncodedTex(concat(parts), w, h, mips, rgba)
    }

    /** apply an import to `doc` (RMD member `rmdName` of `arc`; a new TEX member is added to the ARC) */
    fun applyImport(doc: Mdl0Doc, arc: Arc, rmdName: String, p0: ImportParams): ImportResult {
        var p = p0
        val bones = Mdl0Build.boneTable(doc); val byName = HashMap<String, Int>().also { m -> bones.forEach { m[it.name] = it.i } }
        val dir = rmdName.substring(0, rmdName.lastIndexOf('\\') + 1)
        val baseMat = doc.materials.indexOfFirst { it.name == p.baseMat }
        if (baseMat < 0) throw IllegalArgumentException("material dasar tidak ada: ${p.baseMat}")
        var texName: String? = null; var texPath: String? = null
        if (p.tex != null) {
            val prefix = short(rmdName)
            var k = 0
            do { texName = "${prefix}_m3d${k++}_BM" } while (doc.texPaths.any { short(it) == texName } || arc.get(dir + texName, ArcTypes.TEX) != null)
            texPath = dir + texName
            Mdl0Build.addTexturePath(doc, texPath)
            val t = Tex.build(texName!!, 14, p.tex!!.w, p.tex!!.h, p.tex!!.mips, p.tex!!.data)
            var at = -1
            for (q in doc.texPaths) { val i = arc.find(q, ArcTypes.TEX); if (i > at) at = i }
            arc.members.add(if (at >= 0) at + 1 else arc.members.size, Member(texPath, ArcTypes.TEX, 2, data = t))
        }
        val needClone = texName != null || p.noEnv || p.alphaTest
        val mi = if (needClone) Mdl0Build.cloneMaterial(doc, baseMat, CloneOptions(name = "${p.baseMat}_m3d", tex = texName, noEnv = p.noEnv, alphaTest = p.alphaTest)) else baseMat
        var visBone: Int? = null; var ref: DocObject? = null; var refDrawn: Boolean? = null
        if (p.replace != null) {
            val draws = Mdl0Build.readDraws(doc); val multi = doc.objects.any { o -> Mdl0Build.vtxLayout(o).any { it.first == "pnmtx" } }
            val r = doc.objects[Mdl0Build.refObjectFor(doc, draws, baseMat, null, multi)]
            ref = r
            refDrawn = draws.any { x -> x.obj == Mdl0Build.objIndex(r) && x.mat == Mdl0Build.matIndex(doc.materials[baseMat]) }
            val names = if (p.replace == "*") doc.objects.map { it.name } else listOf(p.replace!!)
            val k0 = doc.objects.indexOfFirst { it.name == names[0] }
            if (k0 < 0) throw IllegalArgumentException("bagian tidak ditemukan: ${names[0]}")
            Mdl0Build.readDraws(doc).firstOrNull { it.obj == Mdl0Build.objIndex(doc.objects[k0]) }?.let { visBone = it.bone }
            if (!p.skin && (p.joint == null || p.joint == "auto")) p = ImportParams(p.mesh, p.skin, partBone(bones, doc.objects[k0]), p.baseMat, p.tex, p.noEnv, p.alphaTest, p.doubleSided, p.maxInf, p.replace, p.name)
            for (nm in names) Mdl0Build.removeObject(doc, doc.objects.indexOfFirst { it.name == nm })
        }
        val mesh = p.mesh
        val input: MeshInput
        if (p.skin && mesh.jointNames != null) {
            val joints = IntArray(mesh.jointIdx!!.size) { i -> byName[mesh.jointNames[mesh.jointIdx[i]]] ?: nearestBone(bones, mesh.pos, i shr 2) }
            input = MeshInput(mesh.pos, mesh.nrm, mesh.uv, mesh.col, mesh.index, joints = joints, weights = mesh.weights)
        } else {
            val b = byName[p.joint] ?: throw IllegalArgumentException("tulang tidak ada: ${p.joint}")
            input = MeshInput(mesh.pos, mesh.nrm, mesh.uv, mesh.col, mesh.index, bone = b)
        }
        val report = Mdl0Build.addMesh(doc, input, MeshOptions(name = p.name, material = mi, cloneOf = baseMat, maxInfluences = if (p.maxInf == 0) 4 else p.maxInf,
            doubleSided = p.doubleSided, visBone = visBone, ref = ref, refDrawn = if (ref != null) refDrawn else null))
        return ImportResult(report, texName, texPath)
    }

    /** the bone a part is drawn with: its single matrix id, else the first matrix its display list loads */
    fun partBone(bones: List<BoneInfo>, o: DocObject): String {
        val single = o.head.s32(8)
        var id = if (single >= 0) single else -1
        if (id < 0) { var q = 0; while (q + 5 <= o.prim.size) { if (o.prim.u8(q) == 0x20) { id = (o.prim.u8(q + 1) shl 8) or o.prim.u8(q + 2); break }; q++ } }
        return (bones.firstOrNull { it.mtx == id } ?: bones[0]).name
    }
    private fun nearestBone(bones: List<BoneInfo>, pos: FloatArray, v: Int): Int {
        var best = 0; var bd = 1e18
        for (b in bones) {
            val dx = b.bind[3] - pos[3 * v]; val dy = b.bind[7] - pos[3 * v + 1]; val dz = b.bind[11] - pos[3 * v + 2]
            val d = dx * dx + dy * dy + dz * dz
            if (d < bd) { bd = d; best = b.i }
        }
        return best
    }
}
