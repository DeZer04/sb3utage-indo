// The "Model 3D" panel without its UI (port of model3d.js): what the open model weighs, its parts (hide / show / remove /
// replace), the .glb export, and a .glb import as a new accessory (rigid on a joint, moved / turned / scaled, or skinned
// by the file's joint names) or as the new mesh of a part. Every change is one undo step and goes into the mod like the
// texture edits (Mdl0Doc reads and writes the model, Mdl0Build edits it, Gltf reads / writes glTF).
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.DrawEntry
import io.github.dezer04.sb3umodstudio.core.Geometry
import io.github.dezer04.sb3umodstudio.core.GlbPrim
import io.github.dezer04.sb3umodstudio.core.Gltf
import io.github.dezer04.sb3umodstudio.core.ImportParams
import io.github.dezer04.sb3umodstudio.core.JsMath
import io.github.dezer04.sb3umodstudio.core.Lighten
import io.github.dezer04.sb3umodstudio.core.Lmt
import io.github.dezer04.sb3umodstudio.core.M3dMesh
import io.github.dezer04.sb3umodstudio.core.Mdl0Build
import io.github.dezer04.sb3umodstudio.core.Mdl0Doc
import io.github.dezer04.sb3umodstudio.core.Mdl0Docs
import io.github.dezer04.sb3umodstudio.core.MeshReport
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.Rmd
import io.github.dezer04.sb3umodstudio.core.RmdModel
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.idNum
import io.github.dezer04.sb3umodstudio.core.jsFixed

/** one bar of the panel: "Segitiga 5.120", how full (0..1), over the line where it gets heavy */
class Meter(val label: String, val value: String, val part: Float?, val warn: Boolean = false)
class ModelPart(val name: String, val tris: Int, val materials: List<String>, val hidden: Boolean)

/** a .glb read for the import: its meshes, the unit in cm, the pictures of its materials by texture number */
class ImportFile(val file: String, val prims: List<GlbPrim>, val unit: Double, val images: Map<Int, Rgba>) {
    val skinned: Boolean get() = prims.any { it.joints != null }
    /** the texture of the first mesh that has one */
    val texture: Rgba? get() = prims.firstNotNullOfOrNull { p -> p.material?.let { images[it.texture] } }
}

/** the import's fields; px..pz cm, rx..rz degrees, scale % */
data class ImportForm(
    val replace: Boolean = false, val target: String = "", val skin: Boolean = false, val joint: Int = 0, val maxInf: Int = 4, val unit: Double = 100.0,
    val px: Double = 0.0, val py: Double = 0.0, val pz: Double = 0.0, val rx: Double = 0.0, val ry: Double = 0.0, val rz: Double = 0.0, val scale: Double = 100.0,
    val material: String = "", val tex: String = "glb", val texSize: Int = 256, val noEnv: Boolean = true, val alphaTest: Boolean = false, val doubleSided: Boolean = false,
)
class ImportWarning(val text: String, val kind: Char)            // 'e' stops the import, 'w' warning, 'i' note
class ImportCheck(val info: String, val warnings: List<ImportWarning>, val tris: Int, val verts: Int) { val ok: Boolean get() = warnings.none { it.kind == 'e' } }
class ImportDone(val report: MeshReport, val note: String, val line: String)

object Model3d {
    private const val LIMIT_VERTS = 65535
    private fun short(n: String) = n.substringAfterLast('\\')

    // -------------------------------------------------------------------------------------------- the open model
    /** (size, corners) of the game's own model; size 0 = a model the mod added */
    fun original(s: Studio, path: String, rmd: String): Pair<Int, Long> {
        val m = (if (s.game.has(path)) s.game.read(path) else null)?.let { Arc.parse(it).get(rmd, ArcTypes.RMD) } ?: return 0 to 0L
        return m.size to Lighten.cornersOf(Mdl0Docs.readModel(m.data))
    }
    fun bytesNow(s: Studio, path: String, rmd: String): ByteArray =
        s.getArc(path).get(rmd, ArcTypes.RMD)?.data ?: throw IllegalArgumentException("Member tidak ditemukan: $rmd")

    private fun addNote(s: Studio, path: String, rmd: String, note: String, once: Boolean) {
        val n = s.notes.getOrPut(path) { LinkedHashMap() }; val key = Studio.key(rmd, ArcTypes.RMD); val old = n[key]
        if (once && !old.isNullOrEmpty() && note in old.split("; ")) return
        n[key] = if (!old.isNullOrEmpty()) "$old; $note" else note
    }

    /**
     * new bytes of the open model into the mod, one undo step. Other files of the mod that hold the very same model (the
     * second costume's file, a stage's copy) get it too, but never an extra character's for its base's or the other way
     * round (Studio.owner). The game's own copies follow when the mod is exported.
     */
    fun putModel(s: Studio, path: String, rmd: String, label: String, note: String, bytes: ByteArray) = s.record(label) {
        val was = bytesNow(s, path, rmd); val paths = arrayListOf(path)
        for ((p, a) in s.edits) if (p != path && Studio.owner(p) == Studio.owner(path)) { val m = a.get(rmd, ArcTypes.RMD); if (m != null && m.data.contentEquals(was)) paths.add(p) }
        for (p in paths) {
            s.edits.getOrPut(p) { s.origArc(p) }.get(rmd, ArcTypes.RMD)!!.setData(bytes)
            addNote(s, p, rmd, note, once = true)
        }
    }

    /**
     * run fn(doc, arc) on the open model as one undo step; the RMD (and members fn adds) go into the edited ARC. fn works on
     * a copy: when it fails, the mod is as it was.
     */
    fun <T> editModel(s: Studio, path: String, rmd: String, label: String, note: String, fn: (Mdl0Doc, Arc) -> T): T = s.record(label) {
        val now = s.getArc(path); val arc = now.snapshot()
        val m = arc.get(rmd, ArcTypes.RMD) ?: throw IllegalArgumentException("Member tidak ditemukan: $rmd")
        val doc = Mdl0Docs.readModel(m.data)
        val r = fn(doc, arc)
        m.setData(Mdl0Docs.writeModel(doc))
        s.edits[path] = arc
        addNote(s, path, rmd, note, once = false)
        s.follow(path, now, note)
        r
    }

    // -------------------------------------------------------------------------------------------- size
    /** what the model costs; extra = an import that is not in it yet */
    fun budget(s: Studio, om: OpenedModel, extra: ImportCheck? = null): List<Meter> {
        val tris = om.model.objects.sumOf { it.tris }; val verts = om.model.objects.sumOf { it.geometry.pos.size / 3 }
        val size = s.edits[om.path]?.get(om.rmd, ArcTypes.RMD)?.size
        fun meter(label: String, v: Int, max: Int, unit: String, warnAt: Int) = Meter(label, idNum(v) + unit, minOf(100, JsMath.roundI(v.toDouble() / max * 100)) / 100f, v > warnAt)
        return listOf(meter("Segitiga", tris + (extra?.tris ?: 0), 20000, if (extra != null) " (+${extra.tris})" else "", 14000),
            meter("Titik (unik)", verts + (extra?.verts ?: 0), 30000, "", 22000),
            Meter("Matriks per batch", "≤ 10", 1f),
            if (size != null) meter("Ukuran model (KB)", JsMath.roundI(size / 1024.0), 1024, " KB", 700) else Meter("Ukuran model", "asli", null))
    }
    /** "x,y" times the original's size when the studio and the mod library call the model heavy, else null */
    fun heavy(s: Studio, path: String, rmd: String): String? {
        val size = s.edits[path]?.get(rmd, ArcTypes.RMD)?.size ?: return null
        val orig = original(s, path, rmd).first
        return if (orig == 0 || size < Lighten.heavyFrom(orig)) null else jsFixed(size.toDouble() / orig, 1).replace('.', ',')
    }

    // -------------------------------------------------------------------------------------------- export .glb
    fun exportGlb(s: Studio, om: OpenedModel): ByteArray {
        val tex = LinkedHashMap<String, Gltf.ExportTex>()
        for (r in om.refs) {
            val a = s.getArc(r.path ?: continue); val t = a.get(r.full, ArcTypes.TEX) ?: continue
            val img = Tex.rgba(t.data, a.get(r.full, ArcTypes.PLT)?.data, 0)
            tex[r.name] = Gltf.ExportTex(img.rgba, img.w, img.h)
        }
        return Gltf.exportGlb(om.model, name = short(om.rmd), textures = tex)
    }

    // -------------------------------------------------------------------------------------------- parts
    fun parts(m: RmdModel): List<ModelPart> = m.objects.map { o ->
        val ds = m.draws.filter { it.obj == o.index }
        ModelPart(o.name, o.tris, ds.map { d -> m.materials.firstOrNull { it.index == d.mat }?.name ?: "?" }, ds.isEmpty())
    }
    private fun docObject(doc: Mdl0Doc, name: String): Int {
        val k = doc.objects.indexOfFirst { it.name == name }
        if (k < 0) throw IllegalArgumentException("bagian tidak ditemukan: $name")
        return k
    }
    /** each returns the note for the toast */
    fun hidePart(s: Studio, path: String, rmd: String, name: String): String {
        val note = "$name disembunyikan"
        editModel(s, path, rmd, "Sembunyikan $name", note) { doc, _ -> Mdl0Build.hideObject(doc, docObject(doc, name)) }
        return note
    }
    fun removePart(s: Studio, path: String, rmd: String, name: String): String {
        val note = "$name dihapus"
        editModel(s, path, rmd, "Hapus $name", note) { doc, _ -> Mdl0Build.removeObject(doc, docObject(doc, name)) }
        return note
    }
    /** a hidden part gets the draw entries it has in the game's original model back */
    fun showPart(s: Studio, path: String, rmd: String, name: String): String {
        val orig = (if (s.game.has(path)) s.game.read(path) else null)?.let { Arc.parse(it).get(rmd, ArcTypes.RMD) }?.let { Rmd.parse(it.data) }
        val oo = orig?.objects?.firstOrNull { it.name == name }
        val od = if (oo != null) orig.draws.filter { it.obj == oo.index } else emptyList()
        if (od.isEmpty()) throw IllegalArgumentException("Bagian ini tidak ada di model asli: tidak ada yang bisa ditampilkan.")
        val note = "$name ditampilkan lagi"
        editModel(s, path, rmd, "Tampilkan $name", note) { doc, _ ->
            val draws = Mdl0Build.readDraws(doc); val k = docObject(doc, name)
            for (d in od) {
                val mname = orig!!.materials.first { it.index == d.mat }.name; val mi = doc.materials.indexOfFirst { it.name == mname }
                if (mi < 0) throw IllegalArgumentException("material $mname tidak ada lagi")
                draws.add(DrawEntry(if (d.xlu) "DrawXlu" else "DrawOpa", Mdl0Build.matIndex(doc.materials[mi]), Mdl0Build.objIndex(doc.objects[k]), d.bone, d.prio))
            }
            Mdl0Build.writeDraws(doc, draws)
        }
        return note
    }

    // -------------------------------------------------------------------------------------------- import
    /** a .glb / .gltf; decode turns a picture's bytes into RGBA (throws: the mesh comes without that picture) */
    fun readImport(file: String, bytes: ByteArray, decode: (ByteArray) -> Rgba): ImportFile {
        val g = Gltf.readGlb(bytes); val prims = Gltf.primitives(g)
        if (prims.isEmpty()) throw IllegalArgumentException("Tidak ada mesh segitiga di file ini.")
        val images = LinkedHashMap<Int, Rgba>()
        for (p in prims) { val t = p.material?.texture ?: -1; if (t >= 0 && t !in images) try { images[t] = decode(Gltf.image(g, t).bytes) } catch (_: Exception) { /* unreadable image: no texture */ } }
        return ImportFile(file, prims, Gltf.unit(g), images)
    }
    fun single(m: RmdModel) = m.objects.none { it.single < 0 }
    /** the materials an import can copy: those the model draws with */
    fun materials(m: RmdModel): List<String> { val drawn = m.draws.map { it.mat }.toHashSet(); return m.materials.filter { it.index in drawn }.map { it.name } }

    /**
     * Whether a file holds a whole body for this model and not an accessory: as tall as the model (a body without its head
     * reaches about 0.9), and skinned to half of the joints the model's own meshes move with; least = how tall it must be,
     * 0.7 for "could be one" (wholeBody of m3dmesh.js).
     */
    fun wholeBody(m: RmdModel, imp: ImportFile, least: Double = 0.95): Boolean {
        if (m.objects.size < 2 || !imp.skinned || single(m)) return false
        fun span(list: List<FloatArray>, u: Double): Double { var lo = 1e9; var hi = -1e9; for (p in list) for (i in 1 until p.size step 3) { val y = p[i] * u; if (y < lo) lo = y; if (y > hi) hi = y }; return hi - lo }
        if (span(imp.prims.map { it.pos }, imp.unit) < least * span(m.objects.map { it.geometry.pos }, 1.0)) return false
        val own = HashSet<String>(); val used = HashSet<String>()
        for (o in m.objects) { val g = o.geometry; for (i in g.skinI.indices) if (g.skinW[i] > 0) own.add(m.bones[g.skinI[i]].name) }
        for (p in imp.prims) { val j = p.joints ?: continue; val ix = p.jointIdx ?: continue; val w = p.weights ?: continue; for (i in ix.indices) if (w[i] > 0) j.getOrNull(ix[i])?.let { used.add(it) } }
        return own.isNotEmpty() && used.count { it in own } >= 0.5 * own.size
    }

    /** the fields a fresh file starts with, for the open model; a whole body takes the place of every part, not of none */
    fun startForm(m: RmdModel, imp: ImportFile, replace: String? = null): ImportForm {
        val skin = imp.skinned && m.wrapper.joints > 1 && !single(m)
        val to = replace ?: if (wholeBody(m, imp)) "*" else null
        val f = ImportForm(replace = to != null, target = to ?: m.objects.firstOrNull()?.name ?: "", skin = skin, unit = imp.unit, material = materials(m).firstOrNull() ?: "")
        return forTarget(m, f.copy(joint = guessJoint(m, imp, f.unit)))
    }
    /** replacing: the part's own material by default, and the bone it is drawn with (weapons: the bone the blade sits on) */
    fun forTarget(m: RmdModel, f: ImportForm): ImportForm {
        if (!f.replace) return f
        val o = m.objects.firstOrNull { it.name == if (f.target == "*") m.objects[0].name else f.target } ?: return f
        val mat = m.draws.firstOrNull { it.obj == o.index }?.let { d -> m.materials.firstOrNull { it.index == d.mat } }
        val g = o.geometry
        return f.copy(material = if (mat != null) mat.name else f.material,
            joint = if (g.skinW.isNotEmpty() && g.skinW[0] == 1f) (if (g.skinI.isNotEmpty()) g.skinI[0] else 0) else f.joint)
    }
    /** the joint for a rigid import: the bone it was parented to in Blender, else the bone nearest its centre */
    fun guessJoint(m: RmdModel, imp: ImportFile, unit: Double): Int {
        for (p in imp.prims) for (a in listOf(p.parentJoint) + p.ancestors) { val k = if (a.isNullOrEmpty()) -1 else m.bones.indexOfFirst { it.name == a }; if (k >= 0) return k }
        val c = centre(imp, unit)
        return nearest(m, c[0], c[1], c[2])
    }
    private fun nearest(m: RmdModel, x: Double, y: Double, z: Double): Int {
        var best = 0; var bd = 1e18
        m.bones.forEachIndexed { i, b -> val dx = b.bind[3] - x; val dy = b.bind[7] - y; val dz = b.bind[11] - z; val d = dx * dx + dy * dy + dz * dz; if (d < bd) { bd = d; best = i } }
        return best
    }
    /** x, y, z of the import's centre and its longest side, cm */
    fun centre(imp: ImportFile, unit: Double): DoubleArray {
        val lo = doubleArrayOf(1e9, 1e9, 1e9); val hi = doubleArrayOf(-1e9, -1e9, -1e9)
        for (p in imp.prims) for (i in p.pos.indices) { val v = p.pos[i] * unit; if (v < lo[i % 3]) lo[i % 3] = v; if (v > hi[i % 3]) hi[i % 3] = v }
        return doubleArrayOf((lo[0] + hi[0]) / 2, (lo[1] + hi[1]) / 2, (lo[2] + hi[2]) / 2, maxOf(hi[0] - lo[0], hi[1] - lo[1], hi[2] - lo[2]))
    }

    /** what the file holds and what can go wrong with it: scale, influences, unknown joints, UVs, size */
    fun analyse(m: RmdModel, imp: ImportFile, f: ImportForm): ImportCheck {
        val out = ArrayList<ImportWarning>(); val size = centre(imp, f.unit)[3]
        var verts = 0; var tris = 0; var noUV = 0; var noN = 0; var over = 0
        val unknown = LinkedHashSet<String>(); val names = m.bones.map { it.name }.toHashSet()
        for (p in imp.prims) {
            verts += p.pos.size / 3; tris += p.index.size / 3
            if (p.uv == null) noUV++
            if (p.nrm == null) noN++
            val w = p.weights
            if (p.joints != null && f.skin) {
                for (j in p.joints) if (j !in names) unknown.add(j)
                if (w != null) for (i in w.indices step 4) { var k = 0; for (q in 0 until 4) if (w[i + q] > 0.001) k++; if (k > f.maxInf) over++ }
            }
        }
        fun add(kind: Char, t: String) = out.add(ImportWarning(t, kind))
        if (size > 400) add('e', "Ukurannya ${JsMath.roundI(size)} cm: terlalu besar untuk aksesori. Di Blender 1 unit = 1 meter = 100 cm game; mungkin skalanya salah (coba ubah \"Satuan file\").")
        else if (size < 1) add('e', "Ukurannya hanya ${jsFixed(size, 2)} cm: terlalu kecil. Mungkin file memakai satuan cm: pilih \"Satuan file\" = 1.")
        if (unknown.isNotEmpty()) add('w', "Tulang tidak dikenal model ini: ${unknown.take(6).joinToString(", ")}${if (unknown.size > 6) "…" else ""}. Titiknya dipasang ke tulang terdekat yang dikenal. Pakai nama tulang dari .glb hasil ekspor studio.")
        if (!f.replace && wholeBody(m, imp, 0.7)) add('w', "File ini berisi badan utuh. Sebagai aksesori, badan itu menumpuk di atas karakter aslinya. Pilih \"Ganti bagian…\", lalu \"Semua bagian\".")
        if (f.replace && f.target == "*" && wholeBody(m, imp)) add('i', "File ini berisi badan utuh, jadi semua bagian karakter diganti dengannya. Mau menumpuknya sebagai aksesori? Pilih \"Aksesori baru\".")
        if (over > 0) add('w', "${idNum(over)} titik punya lebih dari ${f.maxInf} pengaruh tulang: yang terkecil dibuang, sisanya dinormalkan.")
        if (noUV > 0) add('w', "$noUV mesh tanpa UV: teksturnya akan tampil satu warna. Buat UV di Blender (U › Smart UV Project).")
        if (noN > 0) add('i', "Normal tidak ada: dihitung otomatis.")
        if (verts > LIMIT_VERTS) add('e', "${idNum(verts)} titik: lebih dari ${idNum(LIMIT_VERTS)} per objek tidak bisa. Kurangi (Decimate di Blender).")
        else if (tris > 6000) add('w', "${idNum(tris)} segitiga: berat untuk Wii (seluruh karakter ±6.000–10.000). Setelah masuk, kurangi dengan Ringankan.")
        if (f.skin && single(m)) add('w', "Model ini (senjata) hanya punya satu matriks: semua titik ikut satu tulang.")
        val child = imp.prims.firstNotNullOfOrNull { p -> (p.parentJoint ?: p.ancestors.firstOrNull())?.takeIf { it.isNotEmpty() } }
        val info = "${imp.file} · ${imp.prims.size} mesh · ${idNum(verts)} titik · ${idNum(tris)} segitiga · ±${JsMath.roundI(size)} cm" +
            (if (imp.skinned) " · punya skin" else "") + (if (child != null) " · anak dari $child" else "")
        return ImportCheck(info, out, tris, verts)
    }

    /**
     * T (model space, column-major): the import turned and scaled about its own centre, then moved. The same products in the
     * same order as three.js's matrices in the web studio, so the vertices come out the same.
     */
    fun transform(imp: ImportFile, f: ImportForm): DoubleArray {
        val o = centre(imp, f.unit); val r = Math.PI / 180; val s = maxOf(1.0, if (f.scale == 0.0) 100.0 else f.scale) / 100
        fun move(x: Double, y: Double, z: Double) = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, x, y, z, 1.0)
        val a = StrictMath.cos(f.rx * r); val b = StrictMath.sin(f.rx * r); val c = StrictMath.cos(f.ry * r); val d = StrictMath.sin(f.ry * r); val e = StrictMath.cos(f.rz * r); val g = StrictMath.sin(f.rz * r)
        val ae = a * e; val af = a * g; val be = b * e; val bf = b * g
        val rot = doubleArrayOf(c * e, af + be * d, bf - ae * d, 0.0, -c * g, ae - bf * d, be + af * d, 0.0, d, -b * c, a * c, 0.0, 0.0, 0.0, 0.0, 1.0)
        val sc = doubleArrayOf(s, 0.0, 0.0, 0.0, 0.0, s, 0.0, 0.0, 0.0, 0.0, s, 0.0, 0.0, 0.0, 0.0, 1.0)
        return Lmt.mul(Lmt.mul(Lmt.mul(move(o[0] + f.px, o[1] + f.py, o[2] + f.pz), rot), sc), move(-o[0], -o[1], -o[2]))
    }

    /** one mesh of the import as the 3D view shows it: on the model's own bones, at its size, not moved yet (transform()) */
    class PreviewMesh(val geometry: Geometry, val texture: Rgba?)
    fun preview(m: RmdModel, imp: ImportFile, f: ImportForm): List<PreviewMesh> {
        val names = HashMap<String, Int>(); m.bones.forEachIndexed { i, b -> names[b.name] = i }
        return imp.prims.map { p ->
            val nv = p.pos.size / 3; val pos = FloatArray(nv * 3) { (p.pos[it] * f.unit).toFloat() }
            val si = IntArray(nv * 4); val sw = FloatArray(nv * 4)
            for (v in 0 until nv) {
                if (f.skin && p.joints != null) for (k in 0 until 4) {
                    si[4 * v + k] = p.joints.getOrNull(p.jointIdx!![4 * v + k])?.let { names[it] } ?: nearest(m, pos[3 * v].toDouble(), pos[3 * v + 1].toDouble(), pos[3 * v + 2].toDouble())
                    sw[4 * v + k] = p.weights!![4 * v + k]
                } else { si[4 * v] = f.joint; sw[4 * v] = 1f }
            }
            PreviewMesh(Geometry(pos, null, p.uv, null, null, si, sw, p.index, IntArray(0)), p.material?.let { imp.images[it.texture] })
        }
    }

    /**
     * the import into the mod, one undo step. png = the picture chosen for texture "PNG lain"; resize = how a picture is
     * brought to the texture's size (the app passes a smooth one, the web's browser does the same).
     */
    fun applyImport(s: Studio, om: OpenedModel, imp: ImportFile, f: ImportForm, png: Rgba? = null,
                    resize: (ByteArray, Int, Int, Int, Int) -> ByteArray = M3dMesh::resizeNearest, progress: (String) -> Unit = {}): ImportDone {
        val m = om.model; val all = f.target == "*"
        val mesh = M3dMesh.mergeImport(imp.prims, f.unit, transform(imp, f), f.skin)
        val label = if (f.replace) "Ganti ${if (all) "semua bagian" else f.target} dengan ${imp.file}" else "Aksesori ${imp.file}"
        val note = if (f.replace) "${if (all) "semua bagian" else f.target} diganti mesh ${imp.file}" else "aksesori ${imp.file}"
        val img = when (f.tex) { "glb" -> imp.texture; "png" -> png; else -> null }
        val tex = if (img != null) { progress("Menyandikan tekstur (CMPR + mip)…"); M3dMesh.encodeTexture(img, f.texSize, f.alphaTest, resize) } else null
        val name = (if (f.replace && !all) f.target + "_m3d" else "m3d_" + imp.file.replace(Regex("\\.(glb|gltf)$", RegexOption.IGNORE_CASE), "")).replace(Regex("[^\\w-]"), "_").take(40)
        val r = s.record(label) {
            val r = editModel(s, om.path, om.rmd, label, note) { doc, arc ->
                M3dMesh.applyImport(doc, arc, om.rmd, ImportParams(mesh, f.skin, m.bones[f.joint].name, f.material, tex, f.noEnv, f.alphaTest, f.doubleSided, f.maxInf, if (f.replace) f.target else null, name))
            }
            val path = r.texPath
            if (path != null && tex != null) {
                s.notes.getOrPut(om.path) { LinkedHashMap() }[Studio.key(path, ArcTypes.TEX)] = "tekstur baru ${r.texName} ${tex.w}×${tex.h}"
                s.hd["${om.path}|$path"] = HdPic(om.path, path, tex.rgba, tex.w, tex.h, tex.w, tex.h, "tekstur baru (3D)", inMember = true, added = true)
            }
            r
        }
        val q = r.report
        return ImportDone(q, note, "${q.name}: ${q.tris} segitiga, ${q.batches} batch (maks ${q.slotsMax} matriks), ${q.envelopesNew} envelope baru" +
            if (q.warnings.isNotEmpty()) " · " + q.warnings.joinToString(" ") else "")
    }
}
