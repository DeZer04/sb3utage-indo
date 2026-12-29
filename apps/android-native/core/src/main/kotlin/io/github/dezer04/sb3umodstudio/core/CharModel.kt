// "Buat Karakter": an own 3D model and an own weapon from Blender (.glb) for a new character (port of charmodel.js, which
// explains what the game does with it):
//  - The model stands on the general's own skeleton: bones, their order and the parts the game shows and hides stay as they
//    are, only what is drawn changes. A bone the general doesn't have is replaced by the nearest one he has.
//  - The game draws head and hands of a fighter as parts of their own, and in scenes from two other files. So the own model is
//    cut by its bones into body, head and two hands, and the same head and hands go into those two files.
//  - The files keep the general's names and hold differences to them.
package io.github.dezer04.sb3umodstudio.core

/** something to tell the maker. level: stop | warn | info; of: "model" or "weapon" when it is about an own file */
class CharNote(val level: String, val code: String, val text: String, val of: String? = null)
/** a .glb as it was read. images: picture number -> its pixels or null (unreadable); unit: to cm; joints: bone name -> place in cm */
class OwnModel(val prims: List<GlbPrim>, val images: Map<Int, Pic?>, val unread: List<String>, val unit: Double, val joints: Map<String, DoubleArray>) { class Pic(val img: Rgba, val name: String) }

object CharModel {
    /** what the disc's own files go up to, and what the format or our own choice allows (LIMITS in charmodel.js says where each number comes from) */
    class Limits(val triangles: Int, val mixes: Int, val side: Int, val pictures: Int, val looks: Int)
    const val FILE = 64 shl 20
    const val MOST = 60000
    const val VERTICES = 65535
    const val INFLUENCES = 3
    val MODEL = Limits(9400, 500, 1024, 1024 shl 10, 11)
    val WEAPON = Limits(2900, 0, 512, 326 shl 10, 7)

    private fun short(n: String) = n.substringAfterLast('\\')
    private fun num(n: Double) = idNum(JsMath.round(n).toLong())
    private fun num(n: Int) = idNum(n)
    private fun list(a: List<String>, n: Int = 5) = a.take(n).joinToString(", ") + if (a.size > n) ", …" else ""
    private val REAL = Regex("_j\\d+$")                       // a bone of the skeleton (not a part's node, not the root)

    // -------------------------------------------------------------------------------------------- reading the file
    /** a .glb's bytes; decode(bytes, mime): the picture reader (throws when it can't) */
    fun read(bytes: ByteArray, decode: (ByteArray, String) -> Rgba): OwnModel {
        if (bytes.size > FILE) throw IllegalArgumentException("File ini terlalu besar. Paling banyak ${FILE shr 20} MB.")
        val g = try { Gltf.readGlb(bytes) } catch (e: RuntimeException) { throw IllegalArgumentException("File ini bukan model .glb. Di Blender pilih File, Export, glTF 2.0 (.glb).") }
        val prims = Gltf.primitives(g).filter { it.index.size >= 3 }; val unit = Gltf.unit(g); val world = Gltf.nodeWorld(g).world
        val joints = LinkedHashMap<String, DoubleArray>(); val images = LinkedHashMap<Int, OwnModel.Pic?>(); val unread = ArrayList<String>()
        val nodes = g.json["nodes"] as? List<*> ?: emptyList<Any?>()
        for (s in g.json["skins"] as? List<*> ?: emptyList<Any?>()) for (n0 in (s as? Map<*, *>)?.get("joints") as? List<*> ?: emptyList<Any?>()) {
            val n = (n0 as Number).toInt(); val m = world[n]
            joints[((nodes[n] as? Map<*, *>)?.get("name") as? String)?.takeIf { it.isNotEmpty() } ?: "joint$n"] = doubleArrayOf(m[12] * unit, m[13] * unit, m[14] * unit)
        }
        for (p in prims) {
            val t = p.material?.texture ?: -1
            if (t < 0 || images.containsKey(t)) continue
            try { val im = Gltf.image(g, t); images[t] = OwnModel.Pic(decode(im.bytes, im.mime), im.name) } catch (e: Exception) { images[t] = null; unread.add(p.material!!.name) }
        }
        return OwnModel(prims, images, unread, unit, joints)
    }
    private fun trisOf(own: OwnModel) = own.prims.sumOf { it.index.size / 3 }
    private fun span(points: Sequence<Pair<FloatArray, Double>>): Double {
        val lo = doubleArrayOf(1e9, 1e9, 1e9); val hi = doubleArrayOf(-1e9, -1e9, -1e9)
        for ((p, u) in points) for (i in p.indices) { val v = p[i] * u; if (v < lo[i % 3]) lo[i % 3] = v; if (v > hi[i % 3]) hi[i % 3] = v }
        return (0 until 3).maxOf { hi[it] - lo[it] }
    }
    /** the bone a part without weights hangs on in Blender, or null */
    private fun hangsOn(p: GlbPrim, names: Set<String>) = (listOf(p.parentJoint) + p.ancestors).firstOrNull { it != null && it in names }

    /** the share (0..1) of the file's points that lie exactly on a point of the game's model: a changed copy, not an own shape */
    fun sharedWith(own: OwnModel, model: RmdModel): Double {
        val grid = HashMap<Long, ArrayList<DoubleArray>>(); fun at(v: Double) = Math.floor(v / 0.5).toLong()
        fun key(x: Long, y: Long, z: Long) = (x and 0x1FFFFF) or ((y and 0x1FFFFF) shl 21) or ((z and 0x1FFFFF) shl 42)
        for (o in model.objects) { val p = o.geometry.pos; for (i in p.indices step 3) { val q = doubleArrayOf(p[i].toDouble(), p[i + 1].toDouble(), p[i + 2].toDouble()); grid.getOrPut(key(at(q[0]), at(q[1]), at(q[2]))) { ArrayList(4) }.add(q) } }
        fun near(x: Double, y: Double, z: Double): Boolean {
            for (a in at(x - 0.02)..at(x + 0.02)) for (b in at(y - 0.02)..at(y + 0.02)) for (c in at(z - 0.02)..at(z + 0.02))
                if (grid[key(a, b, c)]?.any { Math.abs(it[0] - x) < 0.02 && Math.abs(it[1] - y) < 0.02 && Math.abs(it[2] - z) < 0.02 } == true) return true
            return false
        }
        var same = 0; var all = 0
        for (p in own.prims) for (i in p.pos.indices step 3) { all++; if (near(p.pos[i] * own.unit, p.pos[i + 1] * own.unit, p.pos[i + 2] * own.unit)) same++ }
        return if (all > 0) same.toDouble() / all else 0.0
    }

    /** what is wrong or odd with an own model or weapon, in plain words. model: the general's; add: on top of the body, not instead of it */
    fun check(own: OwnModel, model: RmdModel, weapon: Boolean = false, add: Boolean = false): List<CharNote> {
        val out = ArrayList<CharNote>(); val L = if (weapon) WEAPON else MODEL; val tris = trisOf(own); val what = if (weapon) "senjatamu" else "modelmu"
        fun note(level: String, code: String, text: String) { out.add(CharNote(level, code, text)) }
        if (tris == 0) { note("stop", "NO_SHAPE", "File ini tidak berisi bentuk 3D."); return out }
        if (tris > MOST) note("stop", "TOO_MANY", "Bentuk $what terlalu rumit: ${num(tris)} segitiga. Kurangi dulu di Blender (Decimate) sampai di bawah ${num(MOST)}.")
        else if (tris > L.triangles) note("info", "LIGHTER", "Bentuk $what punya ${num(tris)} segitiga. Game paling banyak memakai sekitar ${num(L.triangles)}, jadi bentuknya disederhanakan otomatis.")
        // size
        val size = span(own.prims.asSequence().map { it.pos to own.unit }); val ref = span(model.objects.asSequence().map { it.geometry.pos to 1.0 })
        if (if (add) size > 400 || size < 1 else size > 2.5 * ref || size < 0.4 * ref) note("stop", "SIZE", "Ukuran $what tidak pas: ${num(size)} cm. Yang asli ${num(ref)} cm. Perbaiki ukurannya di Blender." +
            if (!weapon && !add && size < ref) " Kalau ini hanya topi atau jubah, pilih \"Tambahkan ke badan asal\"." else "")
        else if (!add && (size > 1.4 * ref || size < 0.7 * ref)) note("warn", "SIZE_ODD", "Ukuran $what ${num(size)} cm, yang asli ${num(ref)} cm. Lihat dulu apakah sudah pas.")
        if (!weapon) {
            val names = model.bones.mapTo(HashSet()) { it.name }; val unknown = LinkedHashMap<String, Double>(); val loose = ArrayList<String>()
            var weight = 0.0; var foreign = 0.0; var free = 0; var points = 0
            for (p in own.prims) {
                val nv = p.pos.size / 3; points += nv
                val js = p.joints; val ji = p.jointIdx; val jw = p.weights
                if (js == null || ji == null || jw == null) { if (hangsOn(p, names) == null) { free += nv; loose.add(p.name) }; continue }
                var bare = 0
                for (v in 0 until nv) {
                    var s = 0.0
                    for (k in 0 until 4) { val w = jw[4 * v + k].toDouble(); if (!(w > 0.001)) continue; s += w; val n = js[ji[4 * v + k]]; if (n !in names) { foreign += w; unknown[n] = (unknown[n] ?: 0.0) + w } }
                    weight += s; if (s == 0.0) bare++
                }
                free += bare; if (bare > nv * 0.02) loose.add(p.name)
            }
            if (!add && free > points * 0.5) note("stop", "NO_BONES", "Modelmu belum dipasang ke rangka, jadi tidak bisa bergerak. Di Blender, pasang modelmu ke rangka dari file karakter asal, lalu simpan lagi.")
            else if (loose.isNotEmpty()) note("warn", "LOOSE", "Ada bagian yang belum dipasang ke rangka: ${list(loose)}. Bagian itu ikut tulang yang paling dekat.")
            val odd = unknown.entries.sortedByDescending { it.value }.map { it.key }
            if (foreign > weight * 0.5) note("stop", "OTHER_BONES", "Modelmu memakai rangka lain. Di Blender, pakai rangka dari file karakter asal.")
            else if (odd.isNotEmpty()) note("warn", "UNKNOWN_BONES", "Tulang ini tidak ada di game: ${list(odd)}. Bagiannya ikut tulang yang paling dekat.")
            // a bone that was moved in Blender turns the shape around another place in the game
            val moved = model.bones.filter { REAL.containsMatchIn(it.name) && it.name in own.joints }.map { b -> val q = own.joints.getValue(b.name); b.name to JsMath.hypot(q[0] - b.bind[3], q[1] - b.bind[7], q[2] - b.bind[11]) }.filter { it.second > 3 }.sortedByDescending { it.second }
            if (moved.isNotEmpty() && foreign <= weight * 0.5) note("warn", "MOVED_BONES", "Rangkanya berubah dari aslinya: ${list(moved.map { "${it.first} ${num(it.second)} cm" }, 4)}. Di game, bentuknya bisa rusak saat bergerak.")
        }
        // pictures
        val looks = own.prims.mapTo(HashSet()) { p -> val m = p.material; if (m != null && m.texture >= 0) "${m.texture}|${m.alphaMode != "OPAQUE"}|${m.doubleSided}" else "plain|${m == null || m.doubleSided}" }.size
        if (looks > L.looks) note("warn", "MANY_PICTURES", "Ada $looks gambar di $what. Di game paling banyak ${L.looks}, jadi HP lambat bisa tersendat. Gabungkan beberapa gambar di Blender.")
        val plain = own.prims.filter { (it.material?.texture ?: -1) < 0 }.map { it.name }.distinct(); val noUV = own.prims.filter { it.uv == null && (it.material?.texture ?: -1) >= 0 }.map { it.name }.distinct()
        if (own.unread.isNotEmpty()) note("warn", "BAD_PICTURE", "Gambar ini tidak bisa dibaca: ${list(own.unread)}. Pakai PNG atau JPG.")
        if (plain.isNotEmpty()) note("warn", "NO_PICTURE", "Bagian ini tidak punya gambar, jadi warnanya polos: ${list(plain)}.")
        if (noUV.isNotEmpty()) note("warn", "NO_UV", "Gambar belum dipasang di bagian ini: ${list(noUV)}. Di Blender, pilih bagiannya, tekan U, lalu Smart UV Project.")
        return out
    }

    // -------------------------------------------------------------------------------------------- pictures and materials
    private class NewTex(val name: String, val bytes: ByteArray)
    private class Look(val img: OwnModel.Pic?, val game: String?, val dark: Boolean, val alpha: Boolean, val double: Boolean, val image: Int) { var tex: NewTex? = null }
    /** the file's materials as few as the game needs. uvOf: a plain colour's place */
    private class Looks(val looks: List<Look>, val of: Map<GlbPrim, Int>, val uvOf: Map<GlbPrim, FloatArray>, val smaller: Boolean)
    private const val PLAIN = -1
    private val FILE_END = Regex("\\.(png|jpe?g)$", RegexOption.IGNORE_CASE); private val COPY_END = Regex("\\.\\d{3}$")
    private fun mean(a: ByteArray, b: ByteArray): Double { var d = 0L; for (i in a.indices step 4) for (c in 0 until 3) d += Math.abs(a.u8(i + c) - b.u8(i + c)); return d / (a.size / 4.0 * 3) }
    private fun srgb(v: Double) = JsMath.roundI(255 * minOf(1.0, if (v <= 0.0031308) 12.92 * v else 1.055 * Math.pow(maxOf(0.0, v), 1 / 2.4) - 0.055))
    /** base: the general's own pictures: one that comes back unchanged is not packed again */
    private fun looksOf(own: OwnModel, base: Map<String, Rgba>, prefix: String, L: Limits, resize: Resize): Looks {
        val looks = ArrayList<Look>(); val byKey = HashMap<String, Int>(); val of = java.util.IdentityHashMap<GlbPrim, Int>(); val uvOf = java.util.IdentityHashMap<GlbPrim, FloatArray>(); val plain = ArrayList<IntArray>()
        for (p in own.prims) {
            val m = p.material; val img = if (m != null && m.texture >= 0) own.images[m.texture] else null; val alpha = m != null && m.alphaMode != "OPAQUE" && img != null; val double = m == null || m.doubleSided
            val key: String
            if (img != null) {
                key = "${m!!.texture}|$alpha|$double"
                if (key !in byKey) {
                    val name = img.name.replace(FILE_END, "").replace(COPY_END, ""); val b = base[name]
                    val same = b != null && b.w == img.img.w && b.h == img.img.h && mean(b.rgba, img.img.rgba) < 3
                    byKey[key] = looks.size; looks.add(Look(img, if (same) name else null, b != null, alpha, double, m.texture))
                }
            } else {
                val c = (m?.colour ?: listOf(0.8, 0.8, 0.8)).take(3).map(::srgb).toIntArray()
                var k = plain.indexOfFirst { it.contentEquals(c) }
                if (k < 0) { k = minOf(63, plain.size); if (plain.size < 64) plain.add(c) }
                uvOf[p] = floatArrayOf(((k % 8 + 0.5) / 8).toFloat(), ((k / 8 + 0.5) / 8).toFloat())
                key = "plain|$double"
                if (key !in byKey) { byKey[key] = looks.size; looks.add(Look(null, null, false, false, double, PLAIN)) }
            }
            of[p] = byKey.getValue(key)
        }
        // every different picture once, the biggest made smaller until all fit
        class Size(val image: Int, val img: Rgba, val alpha: Boolean, var side: Int) { val cost: Double get() { val f = minOf(1.0, side.toDouble() / maxOf(img.w, img.h)); return img.w * f * img.h * f * 0.5 * 4 / 3 } }
        val pics = HashMap<Int, NewTex>(); val sizes = ArrayList<Size>(); var smaller = false
        for (k in looks) if (k.img != null && k.game == null && sizes.none { it.image == k.image }) sizes.add(Size(k.image, k.img.img, looks.any { it.image == k.image && it.alpha }, minOf(L.side, maxOf(k.img.img.w, k.img.img.h))))
        while (sizes.sumOf { it.cost } > L.pictures) { val s = sizes.reduce { x, y -> if (y.cost > x.cost) y else x }; if (s.side <= 64) break; s.side = s.side shr 1; smaller = true }
        var n = 0
        fun pack(w: Int, h: Int, data: ByteArray, mips: Int): NewTex { val name = "$prefix${n++}_BM"; return NewTex(name, Tex.build(name, 14, w, h, mips, data)) }
        for (s in sizes) { val t = M3dMesh.encodeTexture(s.img, s.side, s.alpha, resize); pics[s.image] = pack(t.w, t.h, t.data, t.mips) }
        if (plain.isNotEmpty()) {
            val rgba = ByteArray(64 * 64 * 4)
            for (y in 0 until 64) for (x in 0 until 64) { val c = plain.getOrElse((y shr 3) * 8 + (x shr 3)) { plain[0] }; val o = (y * 64 + x) * 4; for (q in 0 until 3) rgba[o + q] = c[q].toByte(); rgba[o + 3] = -1 }
            pics[PLAIN] = pack(64, 64, Tex.encodeLevel(rgba, 64, 64, 14), 1)
        }
        for (k in looks) if (k.game == null) k.tex = pics[k.image]
        return Looks(looks, of, uvOf, smaller)
    }
    /** a picture as a member next to the model's others */
    private fun addTexture(arc: Arc, doc: Mdl0Doc, dir: String, tex: NewTex) {
        val path = dir + tex.name
        Mdl0Build.addTexturePath(doc, path)
        if (arc.get(path, ArcTypes.TEX) != null) return
        val at = doc.texPaths.maxOf { arc.find(it, ArcTypes.TEX) }
        arc.members.add(if (at >= 0) at + 1 else arc.members.size, Member(path, ArcTypes.TEX, 2, data = tex.bytes))
    }
    private class Like(val ref: DocObject, val drawn: Boolean)
    /** the general's part whose material and vertex format the own parts follow: the biggest one */
    private class Pattern(doc: Mdl0Doc) {
        val mat: Int; private val like: List<Like>
        init {
            val draws = Mdl0Build.readDraws(doc); val drawn = doc.objects.filter { o -> draws.any { it.obj == Mdl0Build.objIndex(o) } }
            val big = drawn.ifEmpty { doc.objects }.reduce { a, o -> if (o.head.be32(0x44) > a.head.be32(0x44)) o else a }; val d = draws.firstOrNull { it.obj == Mdl0Build.objIndex(big) }
            mat = maxOf(0, doc.materials.indexOfFirst { d != null && Mdl0Build.matIndex(it) == d.mat }); val multi = doc.objects.any { o -> Mdl0Build.vtxLayout(o).any { it.first == "pnmtx" } }
            // noted before the general's parts go: which of them shows how a mesh of this material is written
            like = doc.materials.mapIndexed { i, m -> val ref = doc.objects[Mdl0Build.refObjectFor(doc, draws, i, null, multi)]; Like(ref, draws.any { it.obj == Mdl0Build.objIndex(ref) && it.mat == Mdl0Build.matIndex(m) }) }
        }
        fun like(mi: Int) = like.getOrNull(mi) ?: like[mat]
    }
    /** share: a file whose pictures come from the model's file (as the game's own scene hands do): named, not packed again */
    private fun material(arc: Arc, doc: Mdl0Doc, dir: String, look: Look, pat: Pattern, bright: Boolean, share: Boolean = false): Int {
        val cull = if (look.double) 0 else 2
        if (look.game != null) {
            // the general's own picture, unchanged: the material that shows it, or the picture on a plain one (scene files don't have it)
            val own = doc.materials.indexOfFirst { m -> m.layers.any { it.tex == look.game } }
            if (own >= 0 && !look.alpha) return own
            Mdl0Build.addTexturePath(doc, dir + look.game)
            return Mdl0Build.cloneMaterial(doc, pat.mat, CloneOptions(name = "own_" + look.game.take(40), tex = look.game, noEnv = true, bright2x = true, alphaTest = look.alpha, cull = cull))
        }
        val tex = look.tex!!
        if (share) Mdl0Build.addTexturePath(doc, dir + tex.name) else addTexture(arc, doc, dir, tex)
        return Mdl0Build.cloneMaterial(doc, pat.mat, CloneOptions(name = "own_" + tex.name, tex = tex.name, noEnv = true, bright2x = bright || look.dark, alphaTest = look.alpha, cull = cull))
    }

    // -------------------------------------------------------------------------------------------- the body
    private val ZONES = mapOf("body_j004" to "head", "body_j008" to "right", "body_j012" to "left")
    /** the node a part hangs on by what the game hides together (the names end in the part's number: 000 body, 001 head, 002 right, 003 left hand) */
    fun zoneNodes(model: RmdModel): Map<String, String> {
        val drawn = model.draws.map { it.bone }.distinct().mapNotNull { model.bones.getOrNull(it) }; fun find(re: String): String? { val r = Regex(re); return drawn.firstOrNull { r.containsMatchIn(it.name) }?.name }
        val body = find("^(body|model)_p000") ?: (drawn.firstOrNull() ?: model.bones[0]).name
        return mapOf("body" to body, "head" to (find("^(face|head|model)_p001") ?: body), "right" to (find("^(hand[lr]|model)_p002") ?: body), "left" to (find("^(handl|model)_p003") ?: body))
    }
    /** bone name -> head | right | left | body by the bones above it */
    private fun zoneOfBones(model: RmdModel): Map<String, String> = model.bones.associate { b ->
        var z = "body"; var x: Bone? = b
        while (x != null) { ZONES[x.name]?.let { z = it }; if (z != "body") break; x = if (x.parent >= 0) model.bones[x.parent] else null }
        b.name to z
    }
    private class Pull(val bone: String, val w: Double)
    /** weights as the game has them: few bones, in steps of q, together 1 */
    private fun stepped(inf: List<Pull>, most: Int, q: Double): List<Pull> {
        val l = inf.filter { it.w > 0.001 }.sortedByDescending { it.w }.take(most)
        if (l.isEmpty()) return l
        val s = l.sumOf { it.w }; val steps = l.map { it.bone to JsMath.round(it.w / s / q) }.filter { it.second > 0 }
        if (steps.isEmpty()) return listOf(Pull(l[0].bone, 1.0))
        val rest = JsMath.round(1 / q) - steps.sumOf { it.second }
        return steps.mapIndexed { i, (b, w) -> Pull(b, (if (i == 0) w + rest else w) * q) }
    }
    /** the file's points with their bones by name: weights in steps, few enough blends */
    private fun pointsOf(own: OwnModel, model: RmdModel, most: Int): Map<GlbPrim, List<List<Pull>>> {
        val names = model.bones.mapTo(HashSet()) { it.name }; val real = model.bones.filter { REAL.containsMatchIn(it.name) && !it.name.startsWith("wep_") }
        fun nearest(x: Double, y: Double, z: Double): String { var best = real[0]; var d0 = 1e18; for (b in real) { val a = b.bind[3] - x; val c = b.bind[7] - y; val e = b.bind[11] - z; val d = a * a + c * c + e * e; if (d < d0) { d0 = d; best = b } }; return best.name }
        val pts = own.prims.associateWithTo(java.util.IdentityHashMap()) { p ->
            val js = p.joints; val u = own.unit; val on = if (js != null && p.jointIdx != null) null else hangsOn(p, names)
            List(p.pos.size / 3) { v ->
                val sum = LinkedHashMap<String, Double>(); fun near() = nearest(p.pos[3 * v] * u, p.pos[3 * v + 1] * u, p.pos[3 * v + 2] * u)
                if (js != null && p.jointIdx != null) for (k in 0 until 4) { val w = p.weights!![4 * v + k].toDouble(); if (!(w > 0.001)) continue; var n = js[p.jointIdx[4 * v + k]]; if (n !in names) n = near(); sum[n] = (sum[n] ?: 0.0) + w }
                if (sum.isEmpty()) sum[on ?: near()] = 1.0
                sum.map { Pull(it.key, it.value) }
            }
        }
        for ((n, q) in listOf(INFLUENCES to 0.05, 3 to 0.1, 3 to 0.2, 2 to 0.1, 2 to 0.25, 2 to 0.5)) {
            val blends = HashSet<String>()
            val out = own.prims.associateWithTo(java.util.IdentityHashMap()) { p -> pts.getValue(p).map { stepped(it, n, q) } }
            for (l in out.values) for (x in l) if (x.size > 1) blends.add(x.map { it.bone + jsFixed(it.w, 2) }.sorted().joinToString(","))
            if (blends.size + model.bones.size <= most || q == 0.5) return out
        }
        return pts
    }
    private class Part(val zone: String, val look: Int, val pos: FloatArray, val nrm: FloatArray, val uv: FloatArray, val index: IntArray, val joints: IntArray, val weights: FloatArray)
    private class Floats(n: Int = 4096) { var a = FloatArray(n); var n = 0; fun add(v: Float) { if (n == a.size) a = a.copyOf(2 * n); a[n++] = v }; fun done() = a.copyOf(n) }
    private class Ints(n: Int = 4096) { var a = IntArray(n); var n = 0; fun add(v: Int) { if (n == a.size) a = a.copyOf(2 * n); a[n++] = v }; fun done() = a.copyOf(n) }
    private val ORDER = listOf("body", "head", "right", "left")
    /** triangles by (zone, look) as meshes for addMesh. inf null: a weapon, nothing bends */
    private fun cut(own: OwnModel, looks: Looks, inf: Map<GlbPrim, List<List<Pull>>>?, boneNo: Map<String, Int>, zoneOf: Map<String, String>): List<Part> {
        class Open(val zone: String, val look: Int) { val pos = Floats(); val nrm = Floats(); val uv = Floats(); val index = Ints(); val joints = Ints(); val weights = Floats(); val seen = java.util.IdentityHashMap<GlbPrim, IntArray>() }
        val parts = LinkedHashMap<String, Open>()
        for (p in own.prims) {
            val l = inf?.get(p); val nrm = p.nrm ?: Mdl0Build.computeNormals(p.pos, p.index); val look = looks.of.getValue(p); val at = looks.uvOf[p]; val u = own.unit; val nv = p.pos.size / 3
            val zones = l?.map { x -> DoubleArray(4).also { s -> for (b in x) s[ORDER.indexOf(zoneOf[b.bone] ?: "body")] += b.w } }
            for (t in 0 until p.index.size - 2 step 3) {
                val a = p.index[t]; val b = p.index[t + 1]; val c = p.index[t + 2]
                if (a == b || b == c || a == c) continue
                var zone = 0; var most = -1.0
                if (zones != null) for (z in 0 until 4) { val s = zones[a][z] + zones[b][z] + zones[c][z]; if (s > most + 1e-6) { most = s; zone = z } }
                val q = parts.getOrPut(ORDER[zone] + look) { Open(ORDER[zone], look) }; val from = q.seen.getOrPut(p) { IntArray(nv) { -1 } }
                for (v in intArrayOf(a, b, c)) {
                    if (from[v] < 0) {
                        from[v] = q.pos.n / 3
                        for (k in 0 until 3) { q.pos.add((p.pos[3 * v + k] * u).toFloat()); q.nrm.add(nrm[3 * v + k]) }
                        val uv = at ?: p.uv; val o = if (at != null) 0 else 2 * v; q.uv.add(if (uv != null) uv[o] else 0f); q.uv.add(if (uv != null) uv[o + 1] else 0f)
                        for (k in 0 until 4) { val x = l?.get(v)?.getOrNull(k); q.joints.add(if (x != null) boneNo[x.bone] ?: 0 else 0); q.weights.add(x?.w?.toFloat() ?: if (l == null && k == 0) 1f else 0f) }
                    }
                    q.index.add(from[v])
                }
            }
        }
        return parts.values.map { Part(it.zone, it.look, it.pos.done(), it.nrm.done(), it.uv.done(), it.index.done(), it.joints.done(), it.weights.done()) }
    }
    /** a finished model written the compact way, with at most `goal` triangles in the parts called own_* */
    private fun lighten(bytes: ByteArray, goal: Int): Pair<ByteArray, Int> {
        val L = Lighten(bytes); val ks = L.meshes.indices.filter { L.drawn[it] && L.meshes[it].name.startsWith("own_") }; val n = ks.sumOf { L.triangles(it) }
        return L.bytes(if (n > goal) L.plan(ks, goal.toDouble() / n) else emptyMap()) to n
    }
    /** the general's own colour pictures by their short name */
    fun gamePictures(arc: Arc): Map<String, Rgba> = arc.members.filter { it.type == ArcTypes.TEX && COLOUR_PICTURE.containsMatchIn(it.name) }.associateTo(LinkedHashMap()) { it.short to Tex.rgba(it.data) }
    val COLOUR_PICTURE = Regex("_BM\\d*$", RegexOption.IGNORE_CASE)

    class Options(val add: Boolean = false, val bright: Boolean = false, val tag: String = "own", val resize: Resize = M3dMesh::resizeNearest)
    /** what became of the own model. triangles: drawn in the game; before: in the file; usesGame: one of the general's pictures is still on it */
    class Put internal constructor(val model: RmdModel, val triangles: Int, val before: Int, val smaller: Boolean, internal val looks: Any, val bright: Boolean, val usesGame: Boolean)

    private fun own(o: RmdObject) = o.name.startsWith("own_")
    /** the own model into the general's model file (changed) */
    fun putModel(arc: Arc, rmdName: String, own: OwnModel, o: Options, pictures: Map<String, Rgba> = gamePictures(arc)): Put {
        val member = arc.get(rmdName, ArcTypes.RMD)!!; val model = Rmd.parse(member.data); val doc = Mdl0Docs.readModel(member.data); val dir = rmdName.substringBeforeLast('\\') + "\\"
        val looks = looksOf(own, pictures, "${short(rmdName)}_${o.tag}", MODEL, o.resize); val bones = Mdl0Build.boneTable(doc).associate { it.name to it.i }; val nodes = zoneNodes(model)
        val parts = cut(own, looks, pointsOf(own, model, MODEL.mixes), bones, zoneOfBones(model)); val pat = Pattern(doc)
        for (p in parts) if (p.pos.size / 3 > VERTICES) throw IllegalArgumentException("Satu bagian modelmu punya ${num(p.pos.size / 3)} titik. Paling banyak ${num(VERTICES)}. Kurangi di Blender (Decimate).")
        val kept = if (o.add) model.objects.sumOf { it.tris } else 0
        if (!o.add) while (doc.objects.isNotEmpty()) Mdl0Build.removeObject(doc, 0)
        val mats = HashMap<Int, Int>()
        for (p in parts) {
            val mi = mats.getOrPut(p.look) { material(arc, doc, dir, looks.looks[p.look], pat, o.bright) }; val like = pat.like(mi)
            Mdl0Build.addMesh(doc, MeshInput(p.pos, p.nrm, p.uv, index = p.index, joints = p.joints, weights = p.weights),
                MeshOptions(name = "own_${p.zone}${p.look}", material = mi, cloneOf = pat.mat, maxInfluences = 4, visBone = model.bones.indexOfFirst { it.name == nodes.getValue(p.zone) }, ref = like.ref, refDrawn = like.drawn))
        }
        val (bytes, before) = lighten(Mdl0Docs.writeModel(doc), maxOf(1000, MODEL.triangles - kept))
        member.setData(bytes)
        val now = Rmd.parse(bytes)
        return Put(now, now.objects.filter(::own).sumOf { it.tris }, before, looks.smaller, looks, o.bright, looks.looks.any { it.game != null })
    }

    /**
     * The own head (zone "head") or a hand into a scene file, taken from the finished model, so both fit together. The scene
     * file's skeleton has fewer body bones: a missing one is replaced by the bone above it. Returns the number of parts.
     */
    fun putScene(arc: Arc, rmdName: String, zone: String, put: Put, o: Options): Int {
        val member = arc.get(rmdName, ArcTypes.RMD)!!; val doc = Mdl0Docs.readModel(member.data); val dir = rmdName.substringBeforeLast('\\') + "\\"; val table = Mdl0Build.boneTable(doc); val bones = table.associate { it.name to it.i }
        val model = put.model; val looks = put.looks as Looks; val first = table.first { REAL.containsMatchIn(it.name) }
        fun up(i: Int): Int { var b = model.bones.getOrNull(i); while (b != null) { if (REAL.containsMatchIn(b.name) && b.name in bones) return bones.getValue(b.name); b = if (b.parent >= 0) model.bones[b.parent] else null }; return first.i }
        val mine = model.objects.filter { it.name.startsWith("own_$zone") }; val d0 = Mdl0Build.readDraws(doc).firstOrNull(); val pat = Pattern(doc)
        if (!o.add) {
            if (mine.isEmpty()) {
                while (true) { val d = Mdl0Build.readDraws(doc).firstOrNull() ?: break; Mdl0Build.hideObject(doc, doc.objects.indexOfFirst { Mdl0Build.objIndex(it) == d.obj }) }
                member.setData(Mdl0Docs.writeModel(doc)); return 0
            }
            while (doc.objects.isNotEmpty()) Mdl0Build.removeObject(doc, 0)
        } else if (mine.isEmpty()) return 0
        val mats = HashMap<Int, Int>()
        for (q in mine) {
            val g = q.geometry; val n = Regex("\\d+$").find(q.name)!!.value.toInt(); val joints = IntArray(g.skinI.size) { up(g.skinI[it]) }; val weights = g.skinW.copyOf()
            // two bones that became one: their weights together
            for (v in weights.indices step 4) for (a in 0 until 4) for (b in a + 1 until 4) if (weights[v + b] != 0f && joints[v + a] == joints[v + b]) { weights[v + a] = (weights[v + a].toDouble() + weights[v + b]).toFloat(); weights[v + b] = 0f }
            val mi = mats.getOrPut(n) { material(arc, doc, dir, looks.looks[n], pat, put.bright, true) }; val like = pat.like(mi)
            Mdl0Build.addMesh(doc, MeshInput(g.pos, g.nrm, g.uv, index = g.index, joints = joints, weights = weights), MeshOptions(name = q.name, material = mi, cloneOf = pat.mat, maxInfluences = 4, visBone = d0?.bone, ref = like.ref, refDrawn = like.drawn))
        }
        member.setData(lighten(Mdl0Docs.writeModel(doc), MODEL.triangles).first)
        return mine.size
    }

    // -------------------------------------------------------------------------------------------- the weapon
    /** a move: R (3x3 rows), t, mirrored; off = the farthest any point lies from its place (cm) */
    class Move(val R: Array<DoubleArray>, val t: DoubleArray, val mirror: Boolean, val off: Double)
    private fun sub(x: DoubleArray, y: DoubleArray) = doubleArrayOf(x[0] - y[0], x[1] - y[1], x[2] - y[2])
    private fun len(x: DoubleArray) = JsMath.hypot(x[0], x[1], x[2])
    private fun dot(x: DoubleArray, y: DoubleArray) = x[0] * y[0] + x[1] * y[1] + x[2] * y[2]
    private fun cross(x: DoubleArray, y: DoubleArray) = doubleArrayOf(x[1] * y[2] - x[2] * y[1], x[2] * y[0] - x[0] * y[2], x[0] * y[1] - x[1] * y[0])
    private fun points(o: RmdObject): List<DoubleArray> {
        val g = o.geometry.pos; val m = LinkedHashMap<Triple<Double, Double, Double>, DoubleArray>()
        fun r(v: Float) = JsMath.round(v * 50.0) + 0.0
        for (i in g.indices step 3) m[Triple(r(g[i]), r(g[i + 1]), r(g[i + 2]))] = doubleArrayOf(g[i].toDouble(), g[i + 1].toDouble(), g[i + 2].toDouble())
        return m.values.toList()
    }
    /** the move that brings part `a` of a model onto part `b` of the same shape, or null when the shapes differ. The points may come in another order */
    fun moveBetween(a: RmdObject, b: RmdObject): Move? {
        val P = points(a); val Q = points(b); val n = P.size
        if (n < 4 || Math.abs(n - Q.size) > n * 0.05) return null
        fun middle(l: List<DoubleArray>) = DoubleArray(3) { k -> l.sumOf { it[k] } / l.size }
        val p0 = middle(P); val q0 = middle(Q); val near = 0.3
        val p1 = P.reduce { x, p -> if (len(sub(p, p0)) > len(sub(x, p0))) p else x }; val e = sub(p1, p0); val p2 = P.reduce { x, p -> if (len(cross(e, sub(p, p0))) > len(cross(e, sub(x, p0)))) p else x }; val f = sub(p2, p0)
        if (len(cross(e, f)) < 1) return null
        fun frame(x0: DoubleArray, y0: DoubleArray): Array<DoubleArray> { val l = len(x0); val x = DoubleArray(3) { x0[it] / l }; val z0 = cross(x, y0); val k = len(z0).let { if (it == 0.0) 1.0 else it }; val z = DoubleArray(3) { z0[it] / k }; return arrayOf(x, cross(z, x), z) }
        val F = frame(e, f); val le = len(e); val lf = len(f); val l21 = len(sub(p2, p1)); var best: Move? = null
        for (q1 in Q) {
            val g = sub(q1, q0)
            if (Math.abs(len(g) - le) > near) continue
            for (q2 in Q) {
                val h = sub(q2, q0)
                if (Math.abs(len(h) - lf) > near || Math.abs(len(sub(q2, q1)) - l21) > near) continue
                val G = frame(g, h)
                for (mirror in listOf(false, true)) {
                    val z = if (mirror) -1 else 1; val R = Array(3) { r -> DoubleArray(3) { c -> F[0][c] * G[0][r] + F[1][c] * G[1][r] + z * F[2][c] * G[2][r] } }; val t = DoubleArray(3) { r -> q0[r] - dot(R[r], p0) }
                    var off = 0.0; val was = best
                    for (p in P) {
                        val x = dot(R[0], p) + t[0]; val y = dot(R[1], p) + t[1]; val w = dot(R[2], p) + t[2]; var d = 1e9
                        for (q in Q) { val i = q[0] - x; val j = q[1] - y; val k = q[2] - w; val s = i * i + j * j + k * k; if (s < d) d = s }
                        off = maxOf(off, Math.sqrt(d)); if (off > (was?.off ?: 1.0)) break
                    }
                    // a blade is nearly as wide as thick: a mirrored fit must be clearly better than a turned one
                    if (off < (if (was != null) was.off * (if (mirror && !was.mirror) 0.5 else 1.0) else 1.0)) best = Move(R, t, mirror, off)
                }
            }
        }
        return best
    }
    private fun moved(p: Part, m: Move): Part {
        fun go(a: FloatArray, T: DoubleArray) = FloatArray(a.size) { i -> val r = i % 3; val o = i - r; (m.R[r][0] * a[o] + m.R[r][1] * a[o + 1] + m.R[r][2] * a[o + 2] + T[r]).toFloat() }
        val index = p.index.copyOf()
        if (m.mirror) for (t in index.indices step 3) { val s = index[t + 1]; index[t + 1] = index[t + 2]; index[t + 2] = s }
        return Part(p.zone, p.look, go(p.pos, m.t), go(p.nrm, DoubleArray(3)), p.uv, index, p.joints, p.weights)
    }
    /** places: how many times the weapon was put; left: model names that stay as they are */
    class PutWeapon(val places: Int, val left: List<String>, val triangles: Double, val smaller: Boolean)
    /**
     * The own weapon into one weapon file of the general. The first model is the one in the right hand; the file's other
     * models hold the same shape elsewhere (left hand, worn on the body): the own one goes to exactly those places. sheath:
     * keep what else is worn there (the scabbard).
     */
    fun putWeapon(arc: Arc, own: OwnModel, o: Options, sheath: Boolean): PutWeapon {
        val rmds = arc.members.filter { it.type == ArcTypes.RMD }; val left = ArrayList<String>(); val first = Rmd.parse(rmds[0].data); val lead = first.objects[0]
        val dir = rmds[0].name.substringBeforeLast('\\') + "\\"; val looks = looksOf(own, gamePictures(arc), "${rmds[0].short}_${o.tag}", WEAPON, o.resize); val parts = cut(own, looks, null, emptyMap(), emptyMap())
        val stay = Move(Array(3) { r -> DoubleArray(3) { if (it == r) 1.0 else 0.0 } }, DoubleArray(3), false, 0.0)
        var places = 0; var triangles = 0.0
        for (member in rmds) {
            val model = Rmd.parse(member.data); val spots = model.objects.mapNotNull { q -> (if (member === rmds[0]) (if (q === model.objects[0]) stay else null) else moveBetween(lead, q))?.let { q to it } }
            if (spots.isEmpty()) { left.add(member.short); continue }
            val doc = Mdl0Docs.readModel(member.data); val draws = Mdl0Build.readDraws(doc); val pat = Pattern(doc); val table = Mdl0Build.boneTable(doc); val worn = model.objects.size > first.objects.size
            class Home(val m: Move, val node: Int?, val bone: Int)
            val homes = spots.map { (q, m) -> val d = doc.objects.first { it.name == q.name }; val on = M3dMesh.partBone(table, d); Home(m, draws.firstOrNull { it.obj == Mdl0Build.objIndex(d) }?.bone, table.first { it.name == on }.i) }
            // what isn't the weapon itself stays only as far as it is wanted
            val keep = if (worn && sheath) model.objects.filter { q -> spots.none { it.first === q } }.mapTo(HashSet()) { it.name } else emptySet<String>()
            for (k in doc.objects.indices.reversed()) if (doc.objects[k].name !in keep) Mdl0Build.removeObject(doc, k)
            val mats = HashMap<Int, Int>()
            homes.forEachIndexed { i, h -> for (p in parts) {
                val mi = mats.getOrPut(p.look) { material(arc, doc, dir, looks.looks[p.look], pat, o.bright) }; val like = pat.like(mi); val q = moved(p, h.m)
                Mdl0Build.addMesh(doc, MeshInput(q.pos, q.nrm, q.uv, index = q.index, bone = h.bone), MeshOptions(name = "own_w${i}_${p.look}", material = mi, cloneOf = pat.mat, visBone = h.node, ref = like.ref, refDrawn = like.drawn))
            } }
            val bytes = lighten(Mdl0Docs.writeModel(doc), WEAPON.triangles * homes.size).first
            member.setData(bytes); places += homes.size; triangles = maxOf(triangles, Rmd.parse(bytes).objects.filter(::own).sumOf { it.tris }.toDouble() / homes.size)
        }
        return PutWeapon(places, left, triangles, looks.smaller)
    }
}
/** makes a picture another size: (rgba, w, h, new w, new h) */
typealias Resize = (ByteArray, Int, Int, Int, Int) -> ByteArray
