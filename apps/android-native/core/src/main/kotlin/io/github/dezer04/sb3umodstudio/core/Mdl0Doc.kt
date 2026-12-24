// An RMD's model as an editable document, and the writer that lays it out again (port of mdl0doc.js; dictTree from
// mdl0edit.js). readModel splits the BRRES/MDL0 into its blocks with every offset turned into a reference; writeModel
// lays them out the way the game's files are (root, MDL0 header + info + matrix table, dictionaries, texture links,
// defs, bones, materials, shaders, objects, vertices, normals, colours, UVs, sorted string table). An unedited
// document writes the same bytes as the disc.
package io.github.dezer04.sb3umodstudio.core

class DocDef(var name: String, var data: ByteArray)
class DocBone(var name: String, var raw: ByteArray, var parent: Int, var child: Int, var next: Int, var prev: Int)
class DocArray(var name: String, var head: ByteArray, var data: ByteArray)
class DocLayer(var tex: String, var pal: String?)
class DocMaterial(var name: String, var raw: ByteArray, var dl: ByteArray, var shader: Int, val layers: MutableList<DocLayer>)
class DocShader(var raw: ByteArray)
class DocShaderName(var name: String, var block: Int)
class DocObject(var name: String, var head: ByteArray, val mtx: MutableList<Int>, var setup: ByteArray, var prim: ByteArray)
class DocLink(var name: String, val refs: MutableList<IntArray>)      // [material, layer]

class Mdl0Doc(
    var head: ByteArray, var texPaths: MutableList<String>, var texTable: Int,
    val bresHead: ByteArray, val folder: String, val name: String, val mdl0Name: String, val header: ByteArray, val info: ByteArray,
    val mtx: MutableList<Int> = ArrayList(), val defs: MutableList<DocDef> = ArrayList(), val bones: MutableList<DocBone> = ArrayList(),
    val arrays: Map<String, MutableList<DocArray>> = Mdl0Docs.ARRAYS.associateWith { ArrayList() },
    val materials: MutableList<DocMaterial> = ArrayList(), val shaders: MutableList<DocShader> = ArrayList(),
    val shaderNames: MutableList<DocShaderName> = ArrayList(), val objects: MutableList<DocObject> = ArrayList(),
    val textures: MutableList<DocLink> = ArrayList(), val palettes: MutableList<DocLink> = ArrayList(),
    val order: MutableMap<String, MutableList<Int>> = LinkedHashMap(),
)

object Mdl0Docs {
    val SECTIONS = listOf("Defs", "Bones", "Vertices", "Normals", "Colors", "UVs", "FurVec", "FurPos", "Materials", "Shaders", "Objects", "Textures", "Palettes", "UserData")
    val ARRAYS = listOf("Vertices", "Normals", "Colors", "UVs")
    const val LAYER = 0x34

    fun al(v: Int, a: Int) = (v + a - 1) and (a - 1).inv()
    private class DictEntry(val name: String, val off: Int)
    private fun readDict(d: ByteArray, o: Int): List<DictEntry> {
        val n = d.s32(o + 4)
        return (1..n).map { i -> val e = o + 8 + 16 * i; DictEntry(d.cstr(o + d.s32(e + 8)), o + d.s32(e + 12)) }
    }
    /** length of a Defs byte-code stream (up to and with the end op 1) */
    private fun defLength(d: ByteArray, p0: Int): Int {
        var p = p0
        while (true) {
            when (val op = d.u8(p)) {
                1 -> return p + 1 - p0
                2, 5, 6 -> p += 5
                3 -> p += 4 + 6 * d.u8(p + 3)
                4 -> p += 8
                else -> throw IllegalArgumentException("Defs: op $op di ${Integer.toHexString(p)}")
            }
        }
    }

    // -------------------------------------------------------------------------------------------- NW4R dictionary
    private fun bitOf(name: ByteArray, b: Int): Int { val ci = b shr 3; return if (ci < name.size) ((name[ci].toInt() and 0xFF) shr (b and 7)) and 1 else 0 }

    /** the NW4R patricia tree of a dictionary: [bit, left, right] per entry, entry 0 the root */
    fun dictTree(names: List<ByteArray>): List<IntArray> {
        val ent = ArrayList<IntArray>(); ent.add(intArrayOf(0xFFFF, 0, 0))
        val keys = ArrayList<ByteArray>(); keys.add(ByteArray(0))
        names.forEachIndexed { idx, nm ->
            val i = idx + 1
            var prev = 0; var cur = ent[0][1]
            while (ent[prev][0] > ent[cur][0]) { prev = cur; cur = if (bitOf(nm, ent[cur][0]) != 0) ent[cur][2] else ent[cur][1] }
            val other = keys[cur]; val L = maxOf(nm.size, other.size)
            var diff = -1
            for (b in L * 8 - 1 downTo 0) if (bitOf(nm, b) != bitOf(other, b)) { diff = b; break }
            if (diff < 0) throw IllegalArgumentException("duplicate dictionary name")
            prev = 0; cur = ent[0][1]
            var right = false
            while (ent[prev][0] > ent[cur][0] && ent[cur][0] > diff) { prev = cur; right = bitOf(nm, ent[cur][0]) != 0; cur = if (right) ent[cur][2] else ent[cur][1] }
            val nw = intArrayOf(diff, 0, 0)
            if (bitOf(nm, diff) != 0) { nw[1] = cur; nw[2] = i } else { nw[1] = i; nw[2] = cur }
            ent.add(nw); keys.add(nm)
            if (prev == 0) ent[0][1] = i else if (right) ent[prev][2] = i else ent[prev][1] = i
        }
        return ent
    }

    fun dictBytes(at: Int, nameAbs: List<Int>, dataAbs: List<Int>, names: List<String>): ByteArray {
        val tree = dictTree(names.map { latin1(it) }); val n = names.size
        val out = ByteArray(8 + 16 * (n + 1))
        out.put32(0, out.size); out.put32(4, n)
        tree.forEachIndexed { i, (bit, l, r) ->
            val o = 8 + 16 * i
            out.put16(o, bit); out.put16(o + 4, l); out.put16(o + 6, r)
            if (i > 0) { out.put32(o + 8, nameAbs[i - 1] - at); out.put32(o + 12, dataAbs[i - 1] - at) }
        }
        return out
    }

    // -------------------------------------------------------------------------------------------- read
    fun readModel(d: ByteArray): Mdl0Doc {
        if (!Rmd.isRmd(d)) throw IllegalArgumentException("bukan RMD (DMR)")
        val bres = d.s32(0x154); val bresSize = d.s32(0x15C)
        if (bres.toLong() + bresSize != d.size.toLong()) throw IllegalArgumentException("BRRES bukan blok terakhir RMD ini (model sudah diubah alat lain?)")
        if (bres and 31 != 0) throw IllegalArgumentException("BRRES tidak sejajar 32 byte")
        val texCount = d.s32(0x0C); val texTable = d.s32(0x148)
        val texPaths = (0 until texCount).mapTo(ArrayList()) { d.cstr(d.s32(texTable + 8 * it + 4)) }
        val B = bres
        if (!d.cstr(B).startsWith("bres")) throw IllegalArgumentException("BRRES tidak ditemukan")
        val root = B + d.be16(B + 12)
        val folders = readDict(d, root + 8)
        if (folders.size != 1 || folders[0].name != "3DModels(NW4R)") throw IllegalArgumentException("BRRES: folder tak dikenal")
        val models = readDict(d, folders[0].off)
        if (models.size != 1) throw IllegalArgumentException("BRRES: lebih dari satu model")
        val m = models[0].off
        if (!d.cstr(m).startsWith("MDL0") || d.s32(m + 8) != 11) throw IllegalArgumentException("bukan MDL0 v11")
        val doc = Mdl0Doc(d.copyOfRange(0, bres), texPaths, texTable, d.copyOfRange(B, B + 16), folders[0].name, models[0].name,
            d.cstr(m + d.s32(m + 0x48)), d.copyOfRange(m, m + 0x4C), d.copyOfRange(m + 0x4C, m + 0x8C))
        val info = m + 0x4C; val tab = info + d.s32(info + 0x24)
        for (i in 0 until d.s32(tab)) doc.mtx.add(d.s32(tab + 4 + 4 * i))
        val secs = HashMap<String, List<DictEntry>>()
        SECTIONS.forEachIndexed { i, nm -> val r = d.s32(m + 16 + 4 * i); if (r > 0) secs[nm] = readDict(d, m + r) }
        for (nm in listOf("FurVec", "FurPos", "UserData")) if (secs[nm]?.isNotEmpty() == true) throw IllegalArgumentException("MDL0 $nm belum didukung")
        val posOf = HashMap<Int, Pair<String, Int>>()
        for (e in secs["Defs"] ?: emptyList()) { doc.defs.add(DocDef(e.name, d.copyOfRange(e.off, e.off + defLength(d, e.off)))); posOf[e.off] = "Defs" to doc.defs.size - 1 }
        val boneAt = HashMap<Int, Int>()
        (secs["Bones"] ?: emptyList()).forEachIndexed { i, e -> boneAt[e.off] = i }
        fun rel(o: Int, f: Int): Int { val r = d.s32(o + f); return if (r != 0) o + r else 0 }
        (secs["Bones"] ?: emptyList()).forEachIndexed { i, e ->
            val off = e.off; val size = d.s32(off)
            if (rel(off, 0x6C) != 0) throw IllegalArgumentException("bone ${e.name}: user data belum didukung")
            fun link(f: Int): Int { val t = rel(off, f); if (t == 0) return -1; return boneAt[t] ?: throw IllegalArgumentException("bone ${e.name}: tautan rusak") }
            doc.bones.add(DocBone(e.name, d.copyOfRange(off, off + size), link(0x5C), link(0x60), link(0x64), link(0x68)))
            posOf[off] = "Bones" to i
        }
        for (k in ARRAYS) (secs[k] ?: emptyList()).forEachIndexed { i, e ->
            val size = d.s32(e.off); val dataOff = d.s32(e.off + 8)
            doc.arrays.getValue(k).add(DocArray(e.name, d.copyOfRange(e.off, e.off + dataOff), d.copyOfRange(e.off + dataOff, e.off + size)))
            posOf[e.off] = k to i
        }
        val shaderAt = HashMap<Int, Int>()
        for (e in secs["Shaders"] ?: emptyList()) {
            if (!shaderAt.containsKey(e.off)) {
                shaderAt[e.off] = doc.shaders.size; doc.shaders.add(DocShader(d.copyOfRange(e.off, e.off + d.s32(e.off)))); posOf[e.off] = "Shaders" to doc.shaders.size - 1
            }
            doc.shaderNames.add(DocShaderName(e.name, shaderAt.getValue(e.off)))
        }
        val layerAt = HashMap<Int, IntArray>()
        (secs["Materials"] ?: emptyList()).forEachIndexed { i, e ->
            val off = e.off; val size = d.s32(off); val nl = d.s32(off + 0x2C); val lo = d.s32(off + 0x30); val dl = d.s32(off + 0x3C)
            for (f in intArrayOf(0x34, 0x38)) if (d.s32(off + f) != 0) throw IllegalArgumentException("material ${e.name}: fur / user data belum didukung")
            val sh = rel(off, 0x28)
            if (sh != 0 && !shaderAt.containsKey(sh)) throw IllegalArgumentException("material ${e.name}: shader tidak ditemukan")
            val end = if (nl != 0) lo + LAYER * nl else 0x418
            if (dl < end || dl + 0x180 != size) throw IllegalArgumentException("material ${e.name}: tata letak tak dikenal")
            for (p in off + end until off + dl) if (d[p].toInt() != 0) throw IllegalArgumentException("material ${e.name}: data di antara layer dan display list")
            val layers = ArrayList<DocLayer>()
            for (k in 0 until nl) {
                val L = off + lo + LAYER * k
                layerAt[L] = intArrayOf(i, k)
                val pn = rel(L, 4)
                layers.add(DocLayer(d.cstr(rel(L, 0)), if (pn != 0) d.cstr(pn) else null))
            }
            doc.materials.add(DocMaterial(e.name, d.copyOfRange(off, off + end), d.copyOfRange(off + dl, off + size), if (sh != 0) shaderAt.getValue(sh) else -1, layers))
            posOf[off] = "Materials" to i
        }
        val matAt = HashMap<Int, Int>().also { mm -> (secs["Materials"] ?: emptyList()).forEachIndexed { i, e -> mm[e.off] = i } }
        (secs["Objects"] ?: emptyList()).forEachIndexed { i, e ->
            val off = e.off; val size = d.s32(off); val ml = rel(off, 0x64)
            if (ml != off + 0x68) throw IllegalArgumentException("objek ${e.name}: tata letak tak dikenal")
            val mtx = (0 until d.s32(ml)).mapTo(ArrayList()) { d.be16(ml + 4 + 2 * it) }
            val sAt = off + 0x18 + d.s32(off + 0x20); val pAt = off + 0x24 + d.s32(off + 0x2C)
            val sBuf = d.s32(off + 0x18); val pBuf = d.s32(off + 0x24)
            if (pAt + pBuf != off + size || sAt + sBuf > pAt) throw IllegalArgumentException("objek ${e.name}: tata letak tak dikenal")
            doc.objects.add(DocObject(e.name, d.copyOfRange(off, off + 0x68), mtx, d.copyOfRange(sAt, sAt + sBuf), d.copyOfRange(pAt, pAt + pBuf)))
            posOf[off] = "Objects" to i
        }
        for ((k, list) in listOf("Textures" to doc.textures, "Palettes" to doc.palettes)) for (e in secs[k] ?: emptyList()) {
            val refs = ArrayList<IntArray>()
            for (j in 0 until d.s32(e.off)) {
                val mo = e.off + d.s32(e.off + 4 + 8 * j); val lo = e.off + d.s32(e.off + 8 + 8 * j); val L = layerAt[lo]
                if (!matAt.containsKey(mo) || L == null || L[0] != matAt[mo]) throw IllegalArgumentException("$k ${e.name}: tautan material rusak")
                refs.add(L)
            }
            list.add(DocLink(e.name, refs))
        }
        for ((_, ki) in posOf.entries.sortedBy { it.key }) doc.order.getOrPut(ki.first) { ArrayList() }.add(ki.second)
        return doc
    }

    // -------------------------------------------------------------------------------------------- write
    private fun countOf(doc: Mdl0Doc, k: String) = when (k) {
        "Defs" -> doc.defs.size; "Bones" -> doc.bones.size; "Materials" -> doc.materials.size; "Shaders" -> doc.shaders.size
        "Objects" -> doc.objects.size; else -> doc.arrays.getValue(k).size
    }
    /** a material's layer table offset (+0x30) */
    fun layerOff(mt: DocMaterial) = mt.raw.s32(0x30)

    private class DE(val name: String, val ref: Int)
    private fun sectionDicts(doc: Mdl0Doc): LinkedHashMap<String, List<DE>> {
        val D = LinkedHashMap<String, List<DE>>()
        fun put(k: String, list: List<DE>) { if (list.isNotEmpty()) D[k] = list }
        put("Defs", doc.defs.mapIndexed { i, x -> DE(x.name, i) })
        put("Bones", doc.bones.mapIndexed { i, x -> DE(x.name, i) })
        for (k in ARRAYS) put(k, doc.arrays.getValue(k).mapIndexed { i, x -> DE(x.name, i) })
        put("Materials", doc.materials.mapIndexed { i, x -> DE(x.name, i) })
        put("Shaders", doc.shaderNames.map { DE(it.name, it.block) })
        put("Objects", doc.objects.mapIndexed { i, x -> DE(x.name, i) })
        put("Textures", doc.textures.mapIndexed { i, x -> DE(x.name, i) })
        put("Palettes", doc.palettes.mapIndexed { i, x -> DE(x.name, i) })
        return D
    }

    private fun ByteArray.zbe32(o: Int): Long = if (o >= 0 && o + 4 <= size) be32(o) else {
        var v = 0L; for (k in 0 until 4) v = (v shl 8) or (if (o + k in indices) (this[o + k].toLong() and 0xFF) else 0L); v
    }
    private fun ByteArray.zcstr(o: Int) = if (o in indices) cstr(o) else ""

    /** spread: extra bytes before every block (a test of the offsets); endAlign: the BRRES end alignment (128) */
    fun writeModel(doc: Mdl0Doc, spread: Int = 0, endAlign: Int = 128): ByteArray {
        val names = HashSet<String>()
        names.add(doc.folder); names.add(doc.name); names.add(doc.mdl0Name)
        val dicts = sectionDicts(doc)
        for (ents in dicts.values) for (e in ents) names.add(e.name)
        for (b in doc.bones) names.add(b.name)
        for (k in ARRAYS) for (a in doc.arrays.getValue(k)) names.add(a.name)
        for (mt in doc.materials) { names.add(mt.name); for (L in mt.layers) { names.add(L.tex); L.pal?.let { names.add(it) } } }
        for (o in doc.objects) names.add(o.name)
        val strings = names.sorted()

        var p = 0
        fun at(n: Int): Int { p += spread; val a = p; p += n; return a }
        val root = 16
        p = 16 + 8 + 2 * 0x28
        p = al(p, 32)
        val mdl0 = at(0x4C); val info = mdl0 + 0x4C; p += 0x40; val mtxAt = at(4 + 4 * doc.mtx.size)
        val dictAt = HashMap<String, Int>()
        for (k in SECTIONS) dicts[k]?.let { dictAt[k] = at(8 + 16 * (it.size + 1)) }
        val texAt = doc.textures.map { at(4 + 8 * it.refs.size) }
        val palAt = doc.palettes.map { at(4 + 8 * it.refs.size) }
        fun order(k: String): List<Int> {
            val o = doc.order[k]; val n = countOf(doc, k)
            return if (o != null && o.size == n) o.toList() else (0 until n).toList()
        }
        val defsAt = IntArray(doc.defs.size)
        for (i in order("Defs")) defsAt[i] = at(doc.defs[i].data.size)
        p = al(p, 4)
        val bonesAt = IntArray(doc.bones.size)
        for (i in order("Bones")) bonesAt[i] = at(doc.bones[i].raw.size)
        val matsAt = IntArray(doc.materials.size); val matDL = IntArray(doc.materials.size)
        for (i in order("Materials")) {
            val mt = doc.materials[i]
            p += spread
            val s = p; val dl = al(s + mt.raw.size, 32)
            matsAt[i] = s; matDL[i] = dl - s; p = dl + mt.dl.size
        }
        val shadersAt = IntArray(doc.shaders.size)
        for (i in order("Shaders")) { p = al(p, 32); shadersAt[i] = at(doc.shaders[i].raw.size) }
        val objsAt = IntArray(doc.objects.size); val objSetup = IntArray(doc.objects.size); val objPrim = IntArray(doc.objects.size)
        for (i in order("Objects")) {
            val o = doc.objects[i]
            p = al(p + spread, 32)
            val s = p; val sAt = al(s + 0x68 + 4 + 2 * o.mtx.size, 32); val pAt = al(sAt + o.setup.size, 32)
            objsAt[i] = s; objSetup[i] = sAt - s; objPrim[i] = pAt - s; p = pAt + o.prim.size
        }
        val arrAt = HashMap<String, IntArray>()
        for (k in ARRAYS) {
            val list = doc.arrays.getValue(k); val a = IntArray(list.size); arrAt[k] = a
            for (i in order(k)) { p = al(p + spread, 32); a[i] = p; p += list[i].head.size + list[i].data.size }
        }
        val strAt = HashMap<String, Int>(); val strStart = p
        for (s in strings) { strAt[s] = p + 4; p += al(4 + s.length + 1, 4) }
        val size = al(p, endAlign)
        val b = ByteArray(size)

        fun S(s: String) = strAt[s] ?: throw IllegalArgumentException("string $s")
        fun rel32(o: Int, f: Int, target: Int) = b.put32(o + f, target - o)
        doc.bresHead.copyInto(b, 0); b.put32(8, size); b.put16(12, root)
        latin1("root").copyInto(b, root); b.put32(root + 4, 8 + 2 * 0x28)
        val d1 = root + 8; val d2 = d1 + 0x28
        dictBytes(d1, listOf(S(doc.folder)), listOf(d2), listOf(doc.folder)).copyInto(b, d1)
        dictBytes(d2, listOf(S(doc.name)), listOf(mdl0), listOf(doc.name)).copyInto(b, d2)
        val M = mdl0
        doc.header.copyInto(b, M)
        b.put32(M + 4, strStart - M)
        b.put32(M + 12, 0 - M)
        for (i in SECTIONS.indices) b.put32(M + 16 + 4 * i, if (dicts[SECTIONS[i]] != null) dictAt.getValue(SECTIONS[i]) - M else 0)
        rel32(M, 0x48, S(doc.mdl0Name))
        doc.info.copyInto(b, info)
        b.put32(info + 4, M - info)
        b.put32(info + 0x24, mtxAt - info)
        b.put32(mtxAt, doc.mtx.size)
        doc.mtx.forEachIndexed { i, v -> b.put32(mtxAt + 4 + 4 * i, v) }
        for (k in SECTIONS) {
            val ents = dicts[k] ?: continue
            val target: (Int) -> Int = when (k) {
                "Defs" -> { i -> defsAt[i] }; "Bones" -> { i -> bonesAt[i] }; "Materials" -> { i -> matsAt[i] }; "Shaders" -> { i -> shadersAt[i] }
                "Objects" -> { i -> objsAt[i] }; "Textures" -> { i -> texAt[i] }; "Palettes" -> { i -> palAt[i] }
                else -> { i -> arrAt.getValue(k)[i] }
            }
            dictBytes(dictAt.getValue(k), ents.map { S(it.name) }, ents.map { target(it.ref) }, ents.map { it.name }).copyInto(b, dictAt.getValue(k))
        }
        fun layerAbs(r: IntArray) = matsAt[r[0]] + layerOff(doc.materials[r[0]]) + LAYER * r[1]
        for ((list, offs) in listOf(doc.textures to texAt, doc.palettes to palAt)) list.forEachIndexed { i, t ->
            val o = offs[i]
            b.put32(o, t.refs.size)
            t.refs.forEachIndexed { j, r -> rel32(o, 4 + 8 * j, matsAt[r[0]]); rel32(o, 8 + 8 * j, layerAbs(r)) }
        }
        doc.defs.forEachIndexed { i, x -> x.data.copyInto(b, defsAt[i]) }
        doc.bones.forEachIndexed { i, bn ->
            val o = bonesAt[i]
            bn.raw.copyInto(b, o)
            rel32(o, 4, M); rel32(o, 8, S(bn.name))
            fun link(f: Int, j: Int) = b.put32(o + f, if (j >= 0) bonesAt[j] - o else 0)
            link(0x5C, bn.parent); link(0x60, bn.child); link(0x64, bn.next); link(0x68, bn.prev)
        }
        doc.materials.forEachIndexed { i, mt ->
            val o = matsAt[i]
            mt.raw.copyInto(b, o); mt.dl.copyInto(b, o + matDL[i])
            b.put32(o, matDL[i] + mt.dl.size)
            rel32(o, 4, M); rel32(o, 8, S(mt.name))
            b.put32(o + 0x28, if (mt.shader >= 0) shadersAt[mt.shader] - o else 0)
            b.put32(o + 0x2C, mt.layers.size)
            b.put32(o + 0x3C, matDL[i])
            val lo = layerOff(mt)
            mt.layers.forEachIndexed { k, L -> val q = o + lo + LAYER * k; rel32(q, 0, S(L.tex)); b.put32(q + 4, if (L.pal != null) S(L.pal!!) - q else 0) }
        }
        doc.shaders.forEachIndexed { i, sh -> sh.raw.copyInto(b, shadersAt[i]); rel32(shadersAt[i], 4, M) }
        doc.objects.forEachIndexed { i, ob ->
            val o = objsAt[i]
            ob.head.copyInto(b, o)
            b.put32(o, objPrim[i] + ob.prim.size)
            rel32(o, 4, M)
            b.put32(o + 0x18, ob.setup.size); b.put32(o + 0x20, objSetup[i] - 0x18)
            b.put32(o + 0x24, ob.prim.size); b.put32(o + 0x2C, objPrim[i] - 0x24)
            rel32(o, 0x38, S(ob.name))
            b.put32(o + 0x64, 0x68)
            b.put32(o + 0x68, ob.mtx.size)
            ob.mtx.forEachIndexed { k, v -> b.put16(o + 0x6C + 2 * k, v) }
            ob.setup.copyInto(b, o + objSetup[i]); ob.prim.copyInto(b, o + objPrim[i])
        }
        for (k in ARRAYS) doc.arrays.getValue(k).forEachIndexed { i, a ->
            val o = arrAt.getValue(k)[i]
            a.head.copyInto(b, o); a.data.copyInto(b, o + a.head.size)
            b.put32(o, a.head.size + a.data.size)
            rel32(o, 4, M); b.put32(o + 8, a.head.size); rel32(o, 0xC, S(a.name))
        }
        for (s in strings) { val c = latin1(s); val o = strAt.getValue(s); b.put32(o - 4, c.size); c.copyInto(b, o) }

        var head = doc.head
        val tableNeed = 8 * doc.texPaths.size + doc.texPaths.sumOf { (it.length + 4) and 3.inv() }
        val samePaths = head.size > 0x160 && head.zbe32(0x0C) == doc.texPaths.size.toLong() &&
            doc.texPaths.withIndex().all { (i, s) -> head.zcstr(head.zbe32(doc.texTable + 8 * i + 4).toInt()) == s }
        if (!samePaths) {
            val start = if (doc.texTable < head.size) doc.texTable else head.size
            val tabAt = start
            head = if (start + tableNeed > head.size) { val nh = ByteArray(al(start + tableNeed, 32)); head.copyInto(nh, 0, 0, minOf(head.size, nh.size)); nh } else head.copyOf()
            head.fill(0, tabAt, head.size)
            var sp = tabAt + 8 * doc.texPaths.size
            doc.texPaths.forEachIndexed { i, s -> head.put32(tabAt + 8 * i, 0); head.put32(tabAt + 8 * i + 4, sp); latin1(s).copyInto(head, sp); sp += (s.length + 4) and 3.inv() }
            head.put32(0x0C, doc.texPaths.size); head.put32(0x148, tabAt)
        }
        val bresAt = al(head.size, 32)
        val out = ByteArray(bresAt + size)
        head.copyInto(out); b.copyInto(out, bresAt)
        out.put32(0x154, bresAt); out.put32(0x15C, size)
        out.put32(0x08, doc.materials.size)
        // how many solid and see-through draws there are: the game makes room for that many when the model fades, and
        // writes all of them (in every one of the disc's models the two counts are exactly these)
        for ((at, list) in listOf(0x28 to "DrawOpa", 0x2C to "DrawXlu")) {
            val dd = doc.defs.firstOrNull { it.name == list }?.data
            var n = 0
            if (dd != null) while (8 * n < dd.size && dd.u8(8 * n) == 4) n++
            out.put32(at, n)
        }
        return out
    }
}
