// A part of a model (an MDL0 object of Mdl0Doc) as an indexed mesh and back (port of objmesh.js): what "Ringankan" works
// on, later also "Edit bentuk" and "Kuas bobot". Every vertex keeps the numbers of its position / normal / colour / UV
// in the model's arrays and its matrix id, so whatever an edit leaves alone is written back exactly.
//   val E = MeshEdit(doc); val m = E.mesh(k)     the k-th object
//   m.index = ...                                fewer triangles, or E.move(m, v, xyz, nrm) / E.setMatrix(m, v, id)
//   E.touch(m); E.finish()                       the arrays and display lists of the touched parts go into the document
// Writing: an array used only by touched parts is rebuilt (equal and unused entries go), one that an untouched part also
// uses only grows; triangles go out in batches of at most 10 matrices as triangle strips, like the game's files. Numbers
// 255 / 65535 are never used as an index: the GPU skips such a vertex.
package io.github.dezer04.sb3umodstudio.core

private const val MAX_SLOTS = 10
private val SIZE = intArrayOf(1, 1, 2, 2, 4)
private val FIELD = mapOf("pos" to 0x48, "nrm" to 0x4A, "clr0" to 0x4C, "clr1" to 0x4E, "uv0" to 0x50, "uv1" to 0x52, "uv2" to 0x54, "uv3" to 0x56,
    "uv4" to 0x58, "uv5" to 0x5A, "uv6" to 0x5C, "uv7" to 0x5E)
private val FIELDS = mapOf("Vertices" to listOf("pos"), "Normals" to listOf("nrm"), "Colors" to listOf("clr0", "clr1"), "UVs" to (0 until 8).map { "uv$it" })
private fun secOf(a: String) = if (a == "pos") "Vertices" else if (a == "nrm") "Normals" else if (a.startsWith("clr")) "Colors" else "UVs"
private fun xf(m: DoubleArray, x: Double, y: Double, z: Double) = doubleArrayOf(m[0] * x + m[1] * y + m[2] * z + m[3], m[4] * x + m[5] * y + m[6] * z + m[7], m[8] * x + m[9] * y + m[10] * z + m[11])
private fun xfn(m: DoubleArray, x: Double, y: Double, z: Double): DoubleArray {
    val a = m[0] * x + m[1] * y + m[2] * z; val b = m[4] * x + m[5] * y + m[6] * z; val c = m[8] * x + m[9] * y + m[10] * z
    val l = JsMath.hypot(a, b, c).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
    return doubleArrayOf(a / l, b / l, c / l)
}

/** rows of `w` whole numbers -> a running number per different row (open addressing: large models, no strings) */
class RowSet(val w: Int, expect: Int = 1024) {
    var n = 0; private set
    var rows: IntArray; private set
    private var tab: IntArray
    init { var c = 1024; while (c < expect * 2) c *= 2; rows = IntArray(w * (c shr 1)); tab = IntArray(c).also { it.fill(-1) } }
    private fun hash(r: IntArray, o: Int): Int { var h = 0x811c9dc5.toInt(); for (i in 0 until w) { h = (h xor r[o + i]) * 0x01000193; h = h xor (h ushr 15) }; return h }
    /** the number of row r[o ..], added when new */
    fun add(r: IntArray, o: Int = 0): Int {
        if (n * 2 >= tab.size) {
            tab = IntArray(tab.size * 2).also { it.fill(-1) }
            rows = rows.copyOf(w * (tab.size shr 1))
            val m = tab.size - 1
            for (k in 0 until n) { var i = hash(rows, k * w) and m; while (tab[i] >= 0) i = (i + 1) and m; tab[i] = k }
        }
        val m = tab.size - 1
        var i = hash(r, o) and m
        while (true) {
            val k = tab[i]
            if (k < 0) { tab[i] = n; r.copyInto(rows, n * w, o, o + w); return n++ }
            var same = true
            for (j in 0 until w) if (rows[k * w + j] != r[o + j]) { same = false; break }
            if (same) return k
            i = (i + 1) and m
        }
    }
}
/** whole numbers -> whole numbers without boxing (directed edges of a mesh) */
private class LongMap(expect: Int) {
    private var c = 64
    init { while (c < expect * 2) c *= 2 }
    private val keys = LongArray(c); private val vals = IntArray(c).also { it.fill(-1) }
    private fun at(k: Long): Int { var i = ((k * -7046029254386353131L) ushr 33).toInt() and (c - 1); while (vals[i] >= 0 && keys[i] != k) i = (i + 1) and (c - 1); return i }
    fun set(k: Long, v: Int) { val i = at(k); keys[i] = k; vals[i] = v }
    fun get(k: Long): Int = vals[at(k)]
}
class IntList(n: Int = 16) {
    var a = IntArray(n); var size = 0
    fun add(v: Int) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
    fun removeLast(): Int = a[--size]
    fun toArray(): IntArray = a.copyOf(size)
}

// ------------------------------------------------------------------------------------------------ arrays
/** type, fraction bits, components, stride, count of a vertex array (colours: type, stride and count only) */
class ArrFormat(val type: Int, val frac: Int, val comps: Int, val stride: Int, val count: Int)

object ObjMesh {
    fun arrOf(doc: Mdl0Doc, sec: String, i: Int): DocArray? = if (i < 0) null else doc.arrays.getValue(sec).firstOrNull { it.head.s32(0x10) == i }
    fun format(sec: String, a: DocArray): ArrFormat {
        val h = a.head
        if (sec == "Colors") return ArrFormat(h.s32(0x18), 0, 0, h.u8(0x1C), h.be16(0x1E))
        val comp = h.s32(0x14)
        val comps = when (sec) { "Vertices" -> if (comp != 0) 3 else 2; "Normals" -> if (comp != 0) 9 else 3; else -> if (comp != 0) 2 else 1 }
        return ArrFormat(h.s32(0x18), h.u8(0x1C), comps, h.u8(0x1D), h.be16(0x1E))
    }
    internal fun readRow(d: ByteArray, p: Int, f: ArrFormat, out: FloatArray, o: Int) {
        for (k in 0 until f.comps) {
            val q = p + k * SIZE[f.type]
            out[o + k] = if (f.type == 4) d.f32(q) else ((when (f.type) { 0 -> d.u8(q); 1 -> d.s8(q); 2 -> d.be16(q); else -> d.s16(q) }).toDouble() / (1 shl f.frac)).toFloat()
        }
    }
    /** every row as floats */
    fun floats(sec: String, a: DocArray): FloatArray {
        val f = format(sec, a); val out = FloatArray(f.count * f.comps)
        for (i in 0 until f.count) readRow(a.data, i * f.stride, f, out, i * f.comps)
        return out
    }
    private val LO = doubleArrayOf(0.0, -128.0, 0.0, -32768.0)
    private val HI = doubleArrayOf(255.0, 127.0, 65535.0, 32767.0)
    internal fun fits(v: Double, f: ArrFormat): Boolean { if (f.type == 4) return true; val q = JsMath.round(v * (1 shl f.frac)); return q >= LO[f.type] && q <= HI[f.type] }
    internal fun writeValue(d: ByteArray, p: Int, v: Double, f: ArrFormat) {
        if (f.type == 4) { d.putf32(p, v); return }
        val q = maxOf(LO[f.type], minOf(HI[f.type], JsMath.round(v * (1 shl f.frac)))).toInt()
        if (f.type < 2) d[p] = q.toByte() else d.put16(p, q and 0xFFFF)
    }

    // -------------------------------------------------------------------------------------------- display list -> mesh
    /** the k-th object as an indexed mesh: triangles counter-clockwise, no empty ones */
    fun read(doc: Mdl0Doc, k: Int): PartMesh {
        val o = doc.objects[k]; val lay = Mdl0Build.vtxLayout(o); val d = o.prim; val multi = lay.any { it.first == "pnmtx" }
        val attrs = lay.filter { !it.first.contains("mtx") }.map { it.first }; val texs = lay.filter { it.first.startsWith("texmtx") }.map { it.first }
        val vsz = lay.sumOf { it.second }; val nA = attrs.size; val single = o.head.s32(0x08); val corners = o.head.s32(0x40)
        if (texs.isNotEmpty() && !multi) throw IllegalArgumentException("Bagian ${o.name} memakai susunan titik yang belum didukung.")
        val rows = RowSet(nA + 1, maxOf(256, corners shr 1)); val row = IntArray(nA + 1); val slot = IntArray(MAX_SLOTS).also { it.fill(if (multi) -1 else single) }
        val off = IntArray(lay.size); var sum = 0
        lay.forEachIndexed { i, (_, s) -> off[i] = sum; sum += s }
        val at = attrs.map { a -> lay.indexOfFirst { it.first == a } }
        val pn = lay.indexOfFirst { it.first == "pnmtx" }; val tx = texs.map { t -> lay.indexOfFirst { it.first == t } }
        val texBase = LinkedHashMap<String, Int>()
        val wide = BooleanArray(nA) { lay[at[it]].second == 2 }; val aOff = IntArray(nA) { off[at[it]] }
        var index = IntArray(maxOf(3, corners * 3)); var n = 0; var texLoads = false; var run = IntArray(256)
        fun tri(a: Int, b: Int, c: Int) {
            if (a == b || b == c || a == c) return
            if (n + 3 > index.size) index = index.copyOf(index.size * 2)
            index[n++] = a; index[n++] = b; index[n++] = c
        }
        var p = 0
        while (p < d.size) {
            val op = d.u8(p)
            if (op == 0) { p++; continue }
            if (op == 0x20 || op == 0x28 || op == 0x30) {
                val id = d.be16(p + 1); val a = d.be16(p + 3) and 0xFFF
                if (op == 0x20) slot[a / 12] = id else if (op == 0x30) texLoads = true
                p += 5; continue
            }
            if (op != 0x90 && op != 0x98 && op != 0xA0) throw IllegalArgumentException("Bagian ${o.name}: perintah gambar ${Integer.toHexString(op)} belum didukung.")
            val cnt = d.be16(p + 1); p += 3
            if (run.size < cnt) run = IntArray(cnt)
            for (i in 0 until cnt) {
                for (j in 0 until nA) row[j] = if (wide[j]) d.be16(p + aOff[j]) else d.u8(p + aOff[j])
                row[nA] = if (multi) slot[d.u8(p + off[pn]) / 3] else single
                for (j in tx.indices) {
                    val b = d.u8(p + off[tx[j]]) - d.u8(p + off[pn]); val was = texBase[texs[j]]
                    if ((b != 0 && b != 30) || (was != null && was != b)) throw IllegalArgumentException("Bagian ${o.name} memakai matriks tekstur yang belum didukung.")
                    texBase[texs[j]] = b
                }
                run[i] = rows.add(row)
                p += vsz
            }
            // GX front faces wind clockwise: counter-clockwise here, as Rmd
            if (op == 0x90) { var i = 0; while (i + 2 < cnt) { tri(run[i], run[i + 2], run[i + 1]); i += 3 } }
            else if (op == 0x98) for (i in 0 until cnt - 2) { if (i and 1 != 0) tri(run[i], run[i + 1], run[i + 2]) else tri(run[i], run[i + 2], run[i + 1]) }
            else for (i in 1 until cnt - 1) tri(run[0], run[i + 1], run[i])
        }
        val nv = rows.n; val r = rows.rows
        val m = PartMesh(k, o.name, attrs, texBase, texLoads, multi, single, nv, IntArray(nv) { r[it * (nA + 1) + nA] }, index.copyOf(n))
        attrs.forEachIndexed { j, a -> m.at[a] = IntArray(nv) { r[it * (nA + 1) + j] } }
        return m
    }

    // -------------------------------------------------------------------------------------------- mesh -> display list
    class Batch(val slots: IntArray, val tris: IntArray)
    /**
     * the triangles in batches of at most 10 matrices. Triangles with the same matrices stay together; a batch takes the
     * group that adds the fewest new matrices until none fits.
     */
    fun makeBatches(index: IntArray, mtx: IntArray, multi: Boolean, max: Int = MAX_SLOTS): List<Batch> {
        val nt = index.size / 3
        if (!multi) return if (nt > 0) listOf(Batch(IntArray(0), IntArray(nt) { it })) else emptyList()
        val sets = RowSet(3, 256); val gOf = IntArray(nt); val r = IntArray(3); val s = IntArray(3)
        for (t in 0 until nt) {
            s[0] = mtx[index[3 * t]]; s[1] = mtx[index[3 * t + 1]]; s[2] = mtx[index[3 * t + 2]]; s.sort()
            var c = 0
            for (i in 0 until 3) if (i == 0 || s[i] != s[i - 1]) r[c++] = s[i]
            while (c < 3) r[c++] = -1
            gOf[t] = sets.add(r)
        }
        class Group(val m: IntArray) { val tris = IntList(); var done = false }
        val groups = Array(sets.n) { g -> Group((0 until 3).map { sets.rows[3 * g + it] }.filter { it >= 0 }.toIntArray()) }
        for (t in 0 until nt) groups[gOf[t]].tris.add(t)
        val byMtx = HashMap<Int, IntList>()
        groups.forEachIndexed { i, g -> for (m in g.m) byMtx.getOrPut(m) { IntList() }.add(i) }
        val order = groups.indices.sortedWith { a, b -> groups[b].tris.size - groups[a].tris.size }
        val out = ArrayList<Batch>()
        var left = groups.size; var head = 0
        val seen = IntArray(groups.size); var mark = 0
        while (left > 0) {
            while (groups[order[head]].done) head++
            val slots = IntList(max); val tris = IntList(); val have = HashSet<Int>()
            fun take(i: Int) {
                val g = groups[i]; g.done = true; left--
                for (m in g.m) if (have.add(m)) slots.add(m)
                for (t in 0 until g.tris.size) tris.add(g.tris.a[t])
            }
            take(order[head])
            while (true) {
                var best = -1; var bn = 9; var bt = -1
                mark++
                for (q in 0 until slots.size) {
                    val l = byMtx.getValue(slots.a[q])
                    for (z in 0 until l.size) {
                        val i = l.a[z]; val g = groups[i]
                        if (g.done || seen[i] == mark) continue
                        seen[i] = mark
                        var add = 0
                        for (x in g.m) if (x !in have) add++
                        if (slots.size + add <= max && (add < bn || (add == bn && g.tris.size > bt))) { best = i; bn = add; bt = g.tris.size }
                    }
                }
                if (best < 0) for (h in head until order.size) { val g = groups[order[h]]; if (!g.done && slots.size + g.m.size <= max) { best = order[h]; break } }
                if (best < 0) break
                take(best)
            }
            out.add(Batch(slots.toArray(), tris.toArray()))
        }
        return out
    }

    class Strips(val strips: List<IntArray>, val alone: IntArray)
    /** triangles (numbers into index) -> strips of vertex numbers in GX order (clockwise first) + the ones left alone */
    fun makeStrips(index: IntArray, tris: IntArray): Strips {
        val n = tris.size; val edge = LongMap(3 * n); val used = BooleanArray(n); val next = IntArray(3 * n).also { it.fill(-1) }
        val strips = ArrayList<IntArray>(); val alone = IntList()
        // GX order: (a, c, b); the directed edges of a triangle, and the neighbour that runs the same edge the other way
        val V = IntArray(3 * n)
        for (i in 0 until n) { val t = 3 * tris[i]; V[3 * i] = index[t]; V[3 * i + 1] = index[t + 2]; V[3 * i + 2] = index[t + 1] }
        fun key(a: Int, b: Int) = a * 4194304L + b
        for (i in 0 until n) for (e in 0 until 3) edge.set(key(V[3 * i + e], V[3 * i + (e + 1) % 3]), 3 * i + e)
        for (i in 0 until n) for (e in 0 until 3) { val o = edge.get(key(V[3 * i + (e + 1) % 3], V[3 * i + e])); if (o >= 0 && o / 3 != i) next[3 * i + e] = o }
        fun deg(i: Int): Int { var d = 0; for (e in 0 until 3) { val o = next[3 * i + e]; if (o >= 0 && !used[o / 3]) d++ }; return d }
        val stamp = IntArray(n).also { it.fill(-1) }
        var mark = 0
        val list = IntList(); val out = IntList()
        // the strip that starts with triangle i and leaves it over its edge e. A strip's even triangles are (s0, s1, s2),
        // its odd ones (s1, s0, s2): an odd triangle entered over its edge q goes on over q + 2, an even one over q + 1
        fun walk(i: Int, e: Int, keep: Boolean): Int {
            mark++
            out.size = 0; list.size = 0
            out.add(V[3 * i + (e + 2) % 3]); out.add(V[3 * i + e]); out.add(V[3 * i + (e + 1) % 3]); list.add(i)
            stamp[i] = mark
            var h = 3 * i + e; var odd = true
            while (true) {
                val o = next[h]
                if (o < 0) break
                val t = o / 3; val q = o % 3
                if (used[t] || stamp[t] == mark) break
                stamp[t] = mark; list.add(t); out.add(V[3 * t + (q + 2) % 3])
                h = 3 * t + (q + (if (odd) 2 else 1)) % 3
                odd = !odd
            }
            if (keep) for (x in 0 until list.size) used[list.a[x]] = true
            return list.size
        }
        // start where the fewest neighbours are left
        val buckets = Array(4) { IntList() }
        for (i in n - 1 downTo 0) buckets[deg(i)].add(i)
        while (true) {
            var i = -1
            var d = 0
            while (d < 4 && i < 0) {
                var again = false
                while (buckets[d].size > 0) {
                    val t = buckets[d].removeLast()
                    if (used[t]) continue
                    val now = deg(t)
                    if (now < d) { buckets[now].add(t); again = true; break }
                    i = t; break
                }
                d = if (again) 0 else d + 1
            }
            if (i < 0) break
            var bn = 0; var be = 0
            for (e in 0 until 3) { val c = walk(i, e, false); if (e == 0 || c > bn) { bn = c; be = e } }
            if (bn < 2) { used[i] = true; alone.add(V[3 * i]); alone.add(V[3 * i + 1]); alone.add(V[3 * i + 2]); continue }
            walk(i, be, true)
            strips.add(out.toArray())
        }
        return Strips(strips, alone.toArray())
    }

    // -------------------------------------------------------------------------------------------- for the 3D view
    /** a mesh in the form Rmd gives the viewer (model space, up to 4 influences), vertex for vertex as in `m` */
    fun geometryOf(E: MeshEdit, m: PartMesh): Geometry {
        E.model(m)
        val n = m.nv
        fun uvOf(a: String): FloatArray? = m.at[a]?.let { ix ->
            val v = E.values(m, a)!!; val c = format("UVs", E.array(m, a)!!).comps; val o = FloatArray(2 * n)
            for (i in 0 until n) { o[2 * i] = v[c * ix[i]]; o[2 * i + 1] = if (c > 1) v[c * ix[i] + 1] else 0f }
            o
        }
        val col = m.at["clr0"]?.let { ix ->
            val A = E.array(m, "clr0")!!; val f = format("Colors", A); val c = Rmd.CArray(0, 0, f.type, f.stride, f.count, 0); val o = FloatArray(4 * n)
            for (v in 0 until n) Rmd.readColor(A.data, c, ix[v], o, 4 * v)
            o
        }
        val skinI = IntArray(4 * n); val skinW = FloatArray(4 * n); val memo = HashMap<Int, List<Pair<Int, Double>>>()
        for (v in 0 until n) {
            val w = memo.getOrPut(m.mtx[v]) {
                val l = E.weights(m.mtx[v]).take(4); val s = l.fold(0.0) { x, y -> x + y.second }.let { if (it == 0.0) 1.0 else it }
                l.map { (b, x) -> E.bones[b].index to x / s }
            }
            for (q in w.indices) { skinI[4 * v + q] = w[q].first; skinW[4 * v + q] = w[q].second.toFloat() }
        }
        return Geometry(m.P!!.copyOf(), if (m.at.containsKey("nrm")) m.N!!.copyOf() else null, uvOf("uv0"), uvOf("uv1"), col, skinI, skinW, m.index, m.at["uv0"] ?: IntArray(n) { -1 })
    }

    class Welded(val of: List<IntArray>, val n: Int, val pos: FloatArray)
    /** vertices at the same place (within eps, across all given meshes) as groups: seams of the UVs or normals, and parts that touch */
    fun weld(E: MeshEdit, meshes: List<PartMesh>, eps: Double = 0.02): Welded {
        val of = ArrayList<IntArray>(); var pos = DoubleArray(3072); val cells = HashMap<Double, IntList>(); val c = 4 * eps
        fun key(x: Double, y: Double, z: Double) = (x + 32768) * 4294967296.0 + (y + 32768) * 65536.0 + (z + 32768)
        var n = 0
        for (m in meshes) {
            E.model(m)
            val g = IntArray(m.nv); val P = m.P!!
            for (v in 0 until m.nv) {
                val x = P[3 * v].toDouble(); val y = P[3 * v + 1].toDouble(); val z = P[3 * v + 2].toDouble()
                val x0 = Math.floor((x - eps) / c); val y0 = Math.floor((y - eps) / c); val z0 = Math.floor((z - eps) / c)
                val x1 = Math.floor((x + eps) / c); val y1 = Math.floor((y + eps) / c); val z1 = Math.floor((z + eps) / c)
                var r = -1
                var i = x0
                while (i <= x1 && r < 0) {
                    var j = y0
                    while (j <= y1 && r < 0) {
                        var k = z0
                        while (k <= z1 && r < 0) {
                            val l = cells[key(i, j, k)]
                            if (l != null) for (w in 0 until l.size) {
                                val q = l.a[w]
                                if (Math.abs(pos[3 * q] - x) <= eps && Math.abs(pos[3 * q + 1] - y) <= eps && Math.abs(pos[3 * q + 2] - z) <= eps) { r = q; break }
                            }
                            k++
                        }
                        j++
                    }
                    i++
                }
                if (r < 0) {
                    r = n++
                    if (3 * n > pos.size) pos = pos.copyOf(pos.size * 2)
                    pos[3 * r] = x; pos[3 * r + 1] = y; pos[3 * r + 2] = z
                    cells.getOrPut(key(Math.floor(x / c), Math.floor(y / c), Math.floor(z / c))) { IntList(4) }.add(r)
                }
                g[v] = r
            }
            of.add(g)
        }
        return Welded(of, n, FloatArray(3 * n) { pos[it].toFloat() })
    }
}

/** one object as an indexed mesh: mtx = the matrix id of every vertex, at = the array numbers per attribute */
class PartMesh(val k: Int, val name: String, val attrs: List<String>, val texBase: Map<String, Int>, val texLoads: Boolean, val multi: Boolean, val single: Int,
               var nv: Int, var mtx: IntArray, var index: IntArray) {
    val at = LinkedHashMap<String, IntArray>()
    var P: FloatArray? = null; var N: FloatArray? = null                  // model space, bind pose (MeshEdit.model)
    var newP: BooleanArray? = null; var newN: BooleanArray? = null
    internal var posFormat: ArrFormat? = null; internal var nrmFormat: ArrFormat? = null
    var stats: Stats? = null
    class Stats(val batches: Int, val slotsMax: Int, val corners: Int, val tris: Int, val bytes: Int)
}

class MeshEdit(val doc: Mdl0Doc) {
    private val meshes = arrayOfNulls<PartMesh>(doc.objects.size)
    private val touched = LinkedHashSet<PartMesh>()
    val bones: List<BoneInfo> = Mdl0Build.boneTable(doc)
    private val boneOfMtx = HashMap<Int, BoneInfo>().also { m -> bones.forEach { m[it.mtx] = it } }
    private val env = HashMap<Int, List<Pair<Int, Double>>>().also { m -> for (o in Mdl0Build.readMix(doc)) if (o.op == 3) m[o.mtx] = o.w }
    private val floats = java.util.IdentityHashMap<DocArray, FloatArray>()

    fun mesh(k: Int): PartMesh = meshes[k] ?: ObjMesh.read(doc, k).also { meshes[k] = it }
    fun array(m: PartMesh, a: String): DocArray? = ObjMesh.arrOf(doc, secOf(a), doc.objects[m.k].head.s16(FIELD.getValue(a)))
    fun values(m: PartMesh, a: String): FloatArray? { val A = array(m, a) ?: return null; return floats.getOrPut(A) { ObjMesh.floats(secOf(a), A) } }
    /** the bone whose own space the matrix's vertices are stored in, or null (an envelope: model space) */
    fun boneSpace(id: Int): BoneInfo? = if (env.containsKey(id)) null else boneOfMtx[id]
    /** (document bone index, weight) of a matrix, the strongest first */
    fun weights(id: Int): List<Pair<Int, Double>> {
        val w = env[id] ?: return listOf((boneOfMtx[id]?.i ?: 0) to 1.0)
        val l = w.map { (m, x) -> (boneOfMtx[m]?.i ?: 0) to x }.sortedWith { a, b -> Rmd.jsCmp(b.second - a.second) }
        val s = l.fold(0.0) { n, x -> n + x.second }.let { if (it == 0.0) 1.0 else it }
        return l.map { (b, x) -> b to x / s }
    }
    /** model-space positions and normals of a mesh (bind pose) */
    fun model(m: PartMesh): PartMesh {
        if (m.P != null) return m
        val pa = values(m, "pos")!!; val na = if (m.at.containsKey("nrm")) values(m, "nrm") else null
        val pc = ObjMesh.format("Vertices", array(m, "pos")!!).comps
        if (na != null && ObjMesh.format("Normals", array(m, "nrm")!!).comps != 3) throw IllegalArgumentException("Bagian ${m.name} memakai normal yang belum didukung.")
        val P = FloatArray(3 * m.nv); val N = FloatArray(3 * m.nv); val pi = m.at.getValue("pos"); val ni = m.at["nrm"]
        for (v in 0 until m.nv) {
            val i = pc * pi[v]; val b = boneSpace(m.mtx[v])
            var p = doubleArrayOf(pa[i].toDouble(), pa[i + 1].toDouble(), if (pc > 2) pa[i + 2].toDouble() else 0.0); var n = doubleArrayOf(0.0, 0.0, 1.0)
            if (na != null) { val j = 3 * ni!![v]; n = doubleArrayOf(na[j].toDouble(), na[j + 1].toDouble(), na[j + 2].toDouble()) }
            if (b != null) { p = xf(b.bind, p[0], p[1], p[2]); if (na != null) n = xfn(b.bind, n[0], n[1], n[2]) }
            for (c in 0 until 3) { P[3 * v + c] = p[c].toFloat(); N[3 * v + c] = n[c].toFloat() }
        }
        m.P = P; m.N = N
        return m
    }
    fun touch(m: PartMesh) { touched.add(m) }
    /** a vertex gets a new model-space position and / or normal (null = as it was) */
    fun move(m: PartMesh, v: Int, p: DoubleArray?, n: DoubleArray?) {
        model(m); touch(m)
        if (p != null) { val f = m.newP ?: BooleanArray(m.nv).also { m.newP = it }; f[v] = true; for (c in 0 until 3) m.P!![3 * v + c] = p[c].toFloat() }
        if (n != null && m.at.containsKey("nrm")) { val f = m.newN ?: BooleanArray(m.nv).also { m.newN = it }; f[v] = true; for (c in 0 until 3) m.N!![3 * v + c] = n[c].toFloat() }
    }
    /** a vertex goes to another matrix: its position and normal move to that matrix's space when it differs */
    fun setMatrix(m: PartMesh, v: Int, id: Int) {
        if (m.mtx[v] == id) return
        if (!m.multi) throw IllegalArgumentException("Bagian ${m.name} hanya bisa ikut satu tulang.")
        model(m); touch(m)
        if (boneSpace(m.mtx[v]) !== boneSpace(id)) move(m, v, DoubleArray(3) { m.P!![3 * v + it].toDouble() }, DoubleArray(3) { m.N!![3 * v + it].toDouble() })
        m.mtx[v] = id
    }

    // -------------------------------------------------------------------------------------------- write
    fun finish() {
        val T = touched.toList()
        if (T.isEmpty()) return
        // vertices nobody uses go
        for (m in T) {
            val map = IntArray(m.nv).also { it.fill(-1) }; val idx = IntArray(m.index.size); var n = 0
            for (i in idx.indices) { val v = m.index[i]; if (map[v] < 0) map[v] = n++; idx[i] = map[v] }
            fun pick(a: IntArray): IntArray { val o = IntArray(n); for (v in 0 until m.nv) if (map[v] >= 0) o[map[v]] = a[v]; return o }
            fun pick3(a: FloatArray): FloatArray { val o = FloatArray(3 * n); for (v in 0 until m.nv) if (map[v] >= 0) a.copyInto(o, 3 * map[v], 3 * v, 3 * v + 3); return o }
            fun pickB(a: BooleanArray): BooleanArray { val o = BooleanArray(n); for (v in 0 until m.nv) if (map[v] >= 0) o[map[v]] = a[v]; return o }
            m.index = idx; m.mtx = pick(m.mtx); m.P = m.P?.let { pick3(it) }; m.N = m.N?.let { pick3(it) }; m.newP = m.newP?.let { pickB(it) }; m.newN = m.newN?.let { pickB(it) }
            for (a in m.attrs) m.at[a] = pick(m.at.getValue(a))
            m.nv = n
        }
        for (sec in Mdl0Docs.ARRAYS) writeArrays(sec, T)
        for (m in T) writeList(m)
        // totals of the model
        var v = 0L; var f = 0L
        for (o in doc.objects) { v += o.head.be32(0x40); f += o.head.be32(0x44) }
        doc.info.put32(0x10, v); doc.info.put32(0x14, f)
        touched.clear(); floats.clear()
    }

    /** the arrays of one kind that touched parts use: rebuilt when only touched parts use them, else only added to */
    private fun writeArrays(sec: String, T: List<PartMesh>) {
        val mine = java.util.IdentityHashMap<DocArray, MutableList<Pair<PartMesh, String>>>(); val keys = ArrayList<DocArray>()
        val seen = T.map { it.k }.toHashSet(); val pos = sec == "Vertices"; val flagged = pos || sec == "Normals"
        fun flag(m: PartMesh) = if (pos) m.newP else if (flagged) m.newN else null
        for (m in T) for (a in FIELDS.getValue(sec)) if (m.at.containsKey(a)) {
            val A = array(m, a) ?: throw IllegalArgumentException("Bagian ${m.name}: data titik tidak ada.")
            mine.getOrPut(A) { keys.add(A); ArrayList() }.add(m to a)
        }
        for (A in keys) {
            val uses = mine.getValue(A)
            val id = A.head.s32(0x10)
            val shared = doc.objects.withIndex().any { (k, o) -> k !in seen && FIELDS.getValue(sec).any { a -> o.head.s16(FIELD.getValue(a)) == id && Mdl0Build.vtxLayout(o).any { it.first == a } } }
            val edited = flagged && uses.any { (m) -> flag(m)?.any { it } == true }
            if (shared && !edited) continue                       // another part needs every number as it is
            val f = ObjMesh.format(sec, A); var out = f
            // positions / normals in the space of their matrix
            fun local(m: PartMesh, v: Int): DoubleArray {
                val src = if (pos) m.P!! else m.N!!; val b = boneSpace(m.mtx[v]); val x = src[3 * v].toDouble(); val y = src[3 * v + 1].toDouble(); val z = src[3 * v + 2].toDouble()
                return if (b != null) (if (pos) xf(b.inv, x, y, z) else xfn(b.inv, x, y, z)) else doubleArrayOf(x, y, z)
            }
            if (edited) {
                // a value outside the array's number range, or a flat 2D position: floats keep the old values exactly
                val bad = uses.any { (m) ->
                    val w = flag(m)
                    w != null && (0 until m.nv).any { v -> w[v] && local(m, v).let { p -> (f.comps < 3 && p[2] != 0.0) || !p.all { ObjMesh.fits(it, f) } } }
                }
                if (bad) { val c = maxOf(3, f.comps); out = ArrFormat(4, 0, c, 4 * c, f.count) }
            }
            val same = out.type == f.type && out.stride == f.stride
            if (shared && !same) ownArray(sec, A, uses)          // the untouched part keeps the old array and its format
            val rows = RowSet((out.stride + 3) / 4, f.count); val word = IntArray(rows.w); val buf = ByteArray(4 * rows.w); val tmp = FloatArray(9)
            fun put(): Int { for (i in word.indices) word[i] = buf.s32(4 * i); return rows.add(word) }
            fun oldRow(i: Int) {
                buf.fill(0)
                if (i >= f.count) throw IllegalArgumentException("titik di luar datanya")
                if (same) A.data.copyInto(buf, 0, i * f.stride, i * f.stride + f.stride)
                else { tmp.fill(0f); ObjMesh.readRow(A.data, i * f.stride, f, tmp, 0); for (k in 0 until out.comps) ObjMesh.writeValue(buf, k * SIZE[out.type], tmp[k].toDouble(), out) }
            }
            val keepAll = shared && same; val extra = ArrayList<ByteArray>(); val known = HashMap<Int, Int>()
            if (keepAll) for (i in 0 until f.count) { oldRow(i); val r = put(); if (!known.containsKey(r)) known[r] = i }
            for ((m, a) in uses) {
                val w = flag(m); val idx = m.at.getValue(a); val res = IntArray(m.nv)
                for (v in 0 until m.nv) {
                    if (w != null && w[v]) { buf.fill(0); val p = local(m, v); for (k in 0 until out.comps) ObjMesh.writeValue(buf, k * SIZE[out.type], p[k], out) }
                    else if (keepAll) { res[v] = idx[v]; continue }
                    else oldRow(idx[v])
                    val r = put()
                    if (keepAll) { if (!known.containsKey(r)) { known[r] = f.count + extra.size; extra.add(buf.copyOf(out.stride)) }; res[v] = known.getValue(r) } else res[v] = r
                }
                m.at[a] = res
            }
            if (!keepAll && rows.n == 0) { oldRow(0); put() }     // a part without triangles keeps one entry
            val n = if (keepAll) f.count + extra.size else rows.n
            if (n > 65535) throw IllegalArgumentException("Terlalu banyak titik: paling banyak 65.535 per bagian.")
            val B = array(uses[0].first, uses[0].second)!!; val data = ByteArray((n * out.stride + 31) and 31.inv())
            if (keepAll) { A.data.copyInto(data, 0, 0, f.count * f.stride); extra.forEachIndexed { i, x -> x.copyInto(data, (f.count + i) * f.stride) } }
            else for (i in 0 until n) for (b in 0 until out.stride) data[i * out.stride + b] = (rows.rows[i * rows.w + (b shr 2)] ushr (24 - 8 * (b and 3))).toByte()
            val head = B.head.copyOf()
            B.head = head; B.data = data
            head.put16(0x1E, n)
            if (sec != "Colors") { head.put32(0x18, out.type); head[0x1C] = out.frac.toByte(); head[0x1D] = out.stride.toByte(); if (pos) head.put32(0x14, 1) }
            if (head.size >= 0x40 && n > 0 && out.comps in 1..3) {    // the box of the values
                val F = ObjMesh.floats(sec, B)
                for (k in 0 until out.comps) {
                    var lo = Double.POSITIVE_INFINITY; var hi = Double.NEGATIVE_INFINITY; var i = k
                    while (i < F.size) { if (F[i] < lo) lo = F[i].toDouble(); if (F[i] > hi) hi = F[i].toDouble(); i += out.comps }
                    head.putf32(0x20 + 4 * k, lo); head.putf32(0x20 + 4 * out.comps + 4 * k, hi)
                }
            }
            if (pos && !same) for ((m) in uses) m.posFormat = out
            if (sec == "Normals" && !same) for ((m) in uses) m.nrmFormat = out
        }
    }
    /** a copy of array A for the touched parts alone */
    private fun ownArray(sec: String, A: DocArray, uses: List<Pair<PartMesh, String>>) {
        val list = doc.arrays.getValue(sec); val id = list.maxOf { it.head.s32(0x10) } + 1; val head = A.head.copyOf(); val names = list.map { it.name }.toHashSet()
        head.put32(0x10, id)
        var name = A.name + "_e"; var i = 2
        while (name in names) name = A.name + "_e" + i++
        list.add(DocArray(name, head, A.data))
        for ((m, a) in uses) { val o = doc.objects[m.k]; o.head = o.head.copyOf(); o.head.put16(FIELD.getValue(a), id) }
    }

    private fun writeList(m: PartMesh) {
        val o = doc.objects[m.k]; val head = o.head.copyOf(); val setup = o.setup.copyOf()
        o.head = head; o.setup = setup
        // number sizes: one byte while they stay below 255
        val nA = m.attrs.size; val wide = BooleanArray(nA); val ats = Array(nA) { m.at.getValue(m.attrs[it]) }
        var lo = head.s32(0x0C); var hi = head.s32(0x10)
        val sh = mapOf("pos" to 9, "nrm" to 11, "clr0" to 13, "clr1" to 15)
        m.attrs.forEachIndexed { j, a ->
            wide[j] = (ats[j].maxOrNull() ?: 0) > 254
            val t = if (wide[j]) 3 else 2; val s = sh[a]
            if (s != null) lo = (lo and (3 shl s).inv()) or (t shl s) else { val s2 = 2 * a.substring(2).toInt(); hi = (hi and (3 shl s2).inv()) or (t shl s2) }
        }
        if (setup.size < 0x32 || setup.u8(0x0A) != 0x08 || setup.u8(0x0B) != 0x50 || setup.u8(0x10) != 0x08 || setup.u8(0x11) != 0x60 || setup.u8(0x20) != 0x08 || setup.u8(0x21) != 0x70)
            throw IllegalArgumentException("Bagian ${m.name}: susunan gambarnya belum didukung.")
        head.put32(0x0C, lo); head.put32(0x10, hi); setup.put32(0x0C, lo); setup.put32(0x12, hi)
        var vat = setup.s32(0x22)
        fun set(s: Int, bits: Int, x: Int) { vat = (vat and (((1 shl bits) - 1) shl s).inv()) or (x shl s) }
        m.posFormat?.let { set(0, 1, 1); set(1, 3, it.type); set(4, 5, it.frac) }
        m.nrmFormat?.let { set(10, 3, it.type) }
        setup.put32(0x22, vat)
        // the vertex bytes: matrix numbers first, then the attribute numbers
        val texs = m.texBase.values.toIntArray(); val vsz = (if (m.multi) 1 else 0) + texs.size + wide.sumOf { if (it) 2.toInt() else 1.toInt() }
        val batches = ObjMesh.makeBatches(m.index, m.mtx, m.multi); val parts = ArrayList<ByteArray>(); val slotOf = HashMap<Int, Int>()
        var corners = 0; var tris = 0; var slotsMax = 0
        fun emit(op: Int, vs: IntArray) {
            val step = if (op == 0x90) 65535 else vs.size
            var at = 0
            while (at < vs.size) {
                val n = minOf(step, vs.size - at); val B = ByteArray(3 + n * vsz)
                B[0] = op.toByte(); B.put16(1, n)
                var p = 3
                for (i in 0 until n) {
                    val v = vs[at + i]
                    if (m.multi) { val s = 3 * slotOf.getValue(m.mtx[v]); B[p++] = s.toByte(); for (b in texs) B[p++] = (b + s).toByte() }
                    for (j in 0 until nA) { val x = ats[j][v]; if (wide[j]) B[p++] = (x shr 8).toByte(); B[p++] = x.toByte() }
                }
                parts.add(B); corners += n; tris += if (op == 0x90) n / 3 else n - 2
                at += step
            }
        }
        for (b in batches) {
            slotOf.clear(); b.slots.forEachIndexed { s, id -> slotOf[id] = s }; slotsMax = maxOf(slotsMax, b.slots.size)
            if (m.multi) {
                val loads = ArrayList<IntArray>()
                if (m.texLoads) b.slots.forEachIndexed { s, id -> loads.add(intArrayOf(0x30, id, 0xB000 or (0x78 + 12 * s))) }
                b.slots.forEachIndexed { s, id -> loads.add(intArrayOf(0x20, id, 0xB000 or (12 * s))) }
                b.slots.forEachIndexed { s, id -> loads.add(intArrayOf(0x28, id, 0x8000 or (0x400 + 9 * s))) }
                val L = ByteArray(5 * loads.size)
                loads.forEachIndexed { i, (op, id, a) -> L[5 * i] = op.toByte(); L.put16(5 * i + 1, id); L.put16(5 * i + 3, a) }
                parts.add(L)
            }
            val s = ObjMesh.makeStrips(m.index, b.tris)
            for (st in s.strips) { var i = 0; while (i < st.size - 2) { emit(0x98, st.copyOfRange(i, minOf(st.size, i + 65534))); i += 65532 } }   // an even step keeps the winding
            if (s.alone.isNotEmpty()) emit(0x90, s.alone)
        }
        val len = parts.sumOf { it.size }; val prim = ByteArray(maxOf(32, (len + 31) and 31.inv()))
        var p = 0
        for (x in parts) { x.copyInto(prim, p); p += x.size }
        o.prim = prim
        o.mtx.clear(); if (m.multi) o.mtx.addAll(m.mtx.toSortedSet())
        head.put32(0x24, prim.size); head.put32(0x28, prim.size); head.put32(0x40, corners); head.put32(0x44, tris)
        m.stats = PartMesh.Stats(batches.size, slotsMax, corners, tris, prim.size)
    }
}
