// "Ringankan": fewer triangles for a model or one part of it, from its own vertices (port of m3dlight.js; meshoptimizer's
// simplifier only picks which ones stay), so positions, normals, UVs, colours and bone weights of what stays are exactly
// as they were. The smaller file also comes from writing the part the way the game's models are (ObjMesh.kt).
package io.github.dezer04.sb3umodstudio.core

/** meshoptimizer 1.3 (disc module, libsb3ums_mesh.so); the JVM tests load a build of the same source for the PC */
object Simplifier {
    @Volatile private var loaded = false
    /** a test sets another way to load the library */
    @Volatile var loader: () -> Unit = { System.loadLibrary("sb3ums_mesh") }
    private external fun simplify(index: IntArray, pos: FloatArray, attr: FloatArray, attrs: Int, weights: FloatArray, lock: ByteArray, target: Int, error: Float, options: Int): IntArray
    const val PERMISSIVE = 32
    const val REGULARIZE_LIGHT = 64
    fun run(index: IntArray, pos: FloatArray, attr: FloatArray, attrs: Int, weights: FloatArray, lock: ByteArray, target: Int): IntArray {
        if (!loaded) synchronized(this) { if (!loaded) { loader(); loaded = true } }
        return simplify(index, pos, attr, attrs, weights, lock, target, 1f, PERMISSIVE or REGULARIZE_LIGHT)
    }
}

class Lighten(val rmd: ByteArray) {
    companion object {
        /** the size from which the studio and the mod library call a model heavy: its first byte too many */
        fun heavyFrom(original: Int) = maxOf(3L * original, original + 150000L)
        /** the corners the game draws; the mod check (RMD_BERAT) asks for care above twice the original's */
        fun cornersOf(doc: Mdl0Doc) = doc.info.be32(0x10)
        fun cornersMany(now: Long, original: Long) = now > 2 * original && now - original > 6000
        // how much a change of these counts against a change of the shape (1 / weight per distance)
        private const val W_NORMAL = 0.35; private const val W_UV = 0.6; private const val W_SKIN = 0.35

        /** a number per different colour of a colour array (files from Blender repeat the same white for every vertex) */
        private fun colourNumbers(a: DocArray): IntArray {
            val f = ObjMesh.format("Colors", a); val seen = HashMap<Long, Int>()
            return IntArray(f.count) { i -> var h = 0L; for (b in 0 until f.stride) h = h * 256 + a.data.u8(i * f.stride + b); seen.getOrPut(h) { seen.size } }
        }
    }

    val doc = Mdl0Docs.readModel(rmd)
    val E = MeshEdit(doc)
    val meshes: List<PartMesh> = doc.objects.indices.map { E.mesh(it) }
    val drawn: List<Boolean>
    var corners = 0L; private set
    private val sets = HashMap<String, Set3>()
    private var welded: ObjMesh.Welded? = null
    init { val on = Mdl0Build.readDraws(doc).map { it.obj }.toHashSet(); drawn = doc.objects.map { it.head.s32(0x3C) in on } }

    fun triangles(k: Int = -1): Int { var n = 0; meshes.forEachIndexed { i, m -> if (k < 0 || k == i) n += m.index.size / 3 }; return n }

    class Set3(val pos: FloatArray, val attr: FloatArray, val lock: ByteArray, val index: IntArray, val from: IntArray, val base: Map<Int, Int>, val weights: FloatArray)
    private class Seen(val k: Int, val u: Double, val v: Double, val mtx: Int, val col: Int)
    /** the chosen parts as one mesh for the simplifier: parts that touch keep the same edge between them */
    fun set(ks: List<Int>): Set3 = sets.getOrPut(ks.joinToString(",")) {
        val all = meshes; val w = welded ?: ObjMesh.weld(E, all).also { welded = it }
        val nv = ks.sumOf { all[it].nv }; val ni = ks.sumOf { all[it].index.size }
        val pos = FloatArray(3 * nv); val attr = FloatArray(8 * nv); val lock = ByteArray(nv); val index = IntArray(ni); val from = IntArray(nv); val base = HashMap<Int, Int>()
        var v0 = 0; var i0 = 0
        val lo = doubleArrayOf(1e9, 1e9, 1e9); val hi = doubleArrayOf(-1e9, -1e9, -1e9)
        val inside = ks.toHashSet(); val outside = BooleanArray(w.n)
        all.forEachIndexed { k, m -> if (k !in inside) for (v in 0 until m.nv) outside[w.of[k][v]] = true }
        // one group, two different UVs / parts / matrices: a seam, which may only be followed, never crossed
        val seen = arrayOfNulls<Seen>(w.n); val seam = BooleanArray(w.n); val centre = HashMap<Int, DoubleArray>()
        for (k in ks) {
            val m = E.model(all[k]); val uvI = m.at["uv0"]; val uv = if (uvI != null) E.values(m, "uv0") else null
            val clr = m.at["clr0"]; val col = if (clr != null) colourNumbers(E.array(m, "clr0")!!) else null
            base[k] = v0
            for (v in 0 until m.nv) {
                val g = w.of[k][v]; val o = v0 + v
                // the web takes the UV as pairs, whatever the array's own components are
                val u0 = if (uv != null) (uv.getOrNull(2 * uvI!![v])?.toDouble() ?: Double.NaN) else 0.0; val u1 = if (uv != null) (uv.getOrNull(2 * uvI!![v] + 1)?.toDouble() ?: Double.NaN) else 0.0
                for (c in 0 until 3) { val x = w.pos[3 * g + c]; pos[3 * o + c] = x; if (x < lo[c]) lo[c] = x.toDouble(); if (x > hi[c]) hi[c] = x.toDouble(); attr[8 * o + c] = m.N!![3 * v + c] }
                attr[8 * o + 3] = u0.toFloat(); attr[8 * o + 4] = u1.toFloat()
                // where the vertex's bones pull it: a joint's bend is not flattened although it is straight in the bind pose
                val c = centre.getOrPut(m.mtx[v]) { val c = DoubleArray(3); for ((b, x) in E.weights(m.mtx[v])) { val B = E.bones[b].bind; c[0] += x * B[3]; c[1] += x * B[7]; c[2] += x * B[11] }; c }
                attr[8 * o + 5] = c[0].toFloat(); attr[8 * o + 6] = c[1].toFloat(); attr[8 * o + 7] = c[2].toFloat()
                from[o] = k
                if (outside[g]) lock[o] = 1
                val was = seen[g]; val c4 = if (col != null) col[clr!![v]] else -1
                if (was == null) seen[g] = Seen(k, u0, u1, m.mtx[v], c4)
                else if (was.k != k || Math.abs(was.u - u0) > 1e-3 || Math.abs(was.v - u1) > 1e-3 || was.mtx != m.mtx[v] || was.col != c4) seam[g] = true
            }
            for (i in m.index.indices) index[i0 + i] = m.index[i] + v0
            v0 += m.nv; i0 += m.index.size
        }
        for (k in ks) { val o = base.getValue(k); for (v in 0 until all[k].nv) if (lock[o + v].toInt() == 0 && seam[w.of[k][v]]) lock[o + v] = 2 }
        val size = maxOf(1e-3, hi[0] - lo[0], maxOf(hi[1] - lo[1], hi[2] - lo[2]))
        val ws = (W_SKIN / size).toFloat()
        Set3(pos, attr, lock, index, from, base, floatArrayOf(W_NORMAL.toFloat(), W_NORMAL.toFloat(), W_NORMAL.toFloat(), W_UV.toFloat(), W_UV.toFloat(), ws, ws, ws))
    }

    /**
     * ks: the parts (numbers); keep: 0..1 of their triangles. -> part -> index, what the part's mesh draws then.
     * A part never vanishes: one that would lose its last triangle stays as it is.
     */
    fun plan(ks: List<Int>, keep: Double): Map<Int, IntArray> {
        val out = LinkedHashMap<Int, IntArray>()
        for (k in ks) out[k] = meshes[k].index
        if (keep >= 1 || ks.isEmpty()) return out
        val s = set(ks); val want = 3 * maxOf(1, JsMath.roundI(keep * s.index.size / 3))
        if (want >= s.index.size) return out
        val res = Simplifier.run(s.index, s.pos, s.attr, 8, s.weights, s.lock, want)
        val per = LinkedHashMap<Int, IntList>()
        for (k in ks) per[k] = IntList()
        var i = 0
        while (i < res.size) {
            val k = s.from[res[i]]
            if (s.from[res[i + 1]] == k && s.from[res[i + 2]] == k) {     // always so: a seam between parts is never crossed
                val b = s.base.getValue(k); val l = per.getValue(k)
                l.add(res[i] - b); l.add(res[i + 1] - b); l.add(res[i + 2] - b)
            }
            i += 3
        }
        for ((k, l) in per) if (l.size > 0) out[k] = l.toArray()
        return out
    }

    /** the model's bytes with a plan (and without the parts of `drop`); every part is written the compact way */
    fun bytes(plan: Map<Int, IntArray>, drop: List<Int> = emptyList()): ByteArray {
        val doc = Mdl0Docs.readModel(rmd); val E = MeshEdit(doc)
        for (k in doc.objects.indices) { val m = E.mesh(k); plan[k]?.let { m.index = it }; E.touch(m) }
        E.finish()
        for (k in drop.sortedDescending()) Mdl0Build.removeObject(doc, k)
        corners = cornersOf(doc)
        return Mdl0Docs.writeModel(doc)
    }

    class Fit(val keep: Double, val plan: Map<Int, IntArray>, val bytes: ByteArray)
    /**
     * the most triangles (in steps of 1 %) with which the model stays below `limit` bytes, or null when even the smallest
     * step is too big; tick(i) is called before every try
     */
    fun fitBelow(ks: List<Int>, limit: Double, drop: List<Int> = emptyList(), least: Double = 0.05, tick: ((Int) -> Unit)? = null): Fit? {
        var i = 0
        fun at(keep: Double): Fit { tick?.invoke(++i); val plan = plan(ks, keep); return Fit(keep, plan, bytes(plan, drop)) }
        var best = at(1.0)
        if (best.bytes.size < limit) return best
        var lo = JsMath.roundI(least * 100); var hi = 100
        best = at(least)
        if (best.bytes.size >= limit) return null
        while (hi - lo > 1) { val mid = (lo + hi) shr 1; val r = at(mid / 100.0); if (r.bytes.size < limit) { lo = mid; best = r } else hi = mid }
        return best
    }
}
