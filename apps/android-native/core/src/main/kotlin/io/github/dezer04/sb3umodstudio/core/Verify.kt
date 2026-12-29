// The mod data verifier: does a .sb3umod hold anything that would crash the game? (port of verify.js + verify-run.js)
//   VerifyRun.run(bytes, game) -> VerifyResult     game null = the structure alone (needGame, finding BUTUH_GAME)
//   Verify.answerOf(result) -> the plain answer: level, title, one sentence, at most four lines of what and what to do
//   findings: level, code, where, text, also       also = how many more copies hold the same problem
//   verdict: 'crash' = at least one finding of that level, 'risk', or 'ok'. 'ok' means that no known cause was found;
//   it never means that the mod is proven safe.
// Levels:
//   crash  a rule that every original file keeps and whose break makes the game read or write outside its data, hands
//          the GPU a broken command list, or leaves a reader without an end; also a package that can't be applied
//   risk   unusual against the original, or not checkable: must be played before it is approved
//   info   good to know, no doubt attached
package io.github.dezer04.sb3umodstudio.core

import java.math.BigDecimal
import java.math.RoundingMode

class Finding(val level: String, val code: String, val where: String, val text: String, @Volatile var also: Int = 0) : JsonValue {
    override fun toJson() = jo("level" to level, "code" to code, "where" to where, "text" to text, "also" to also)
}
class CheckedCount {
    /** by type; names that are whole numbers come first, as in a JS object */
    fun types(): LinkedHashMap<String, Int> { val (num, rest) = byType.entries.partition { (k, _) -> k.toLongOrNull().let { it != null && it in 0..4294967294L && it.toString() == k } }
        return LinkedHashMap<String, Int>().also { m -> (num.sortedBy { it.key.toLong() } + rest).forEach { (k, n) -> m[k] = n } } }
    var files = 0; var members = 0; val byType = LinkedHashMap<String, Int>(); var textures = 0
    fun json() = jo("files" to files, "members" to members, "byType" to types(), "textures" to textures) }
class VerifyResult(val sha256: String) {
    var id = ""; var name = ""; var version = ""; var author = ""
    var verdict = "crash"; var findings: List<Finding> = emptyList(); val checked = CheckedCount(); var unknown: List<String> = emptyList()
    var complete = true; var needGame = false
    val answer: Answer get() = Verify.answerOf(this)
    fun toJson() = jo("sha256" to sha256, "id" to id, "name" to name, "version" to version, "author" to author, "verdict" to verdict, "findings" to findings,
        "checked" to checked.json(), "unknown" to unknown, "complete" to complete, "needGame" to needGame)
}
class Advice(val what: String, val todo: String)
class Answer(val level: String, val title: String, val text: String, val list: List<Advice>, val more: Int)
class HeavyModel(val model: String, var times: Double, val member: String, val paths: MutableList<String>) {
    /** what Decimate needs to get back to about twice the original */
    val ratio: Double get() = maxOf(0.05, Math.floor(40 / times) / 20)
}

/** Number.toFixed */
fun jsFixed(v: Double, digits: Int): String = BigDecimal(v).setScale(digits, RoundingMode.HALF_UP).toPlainString()

typealias Add = (level: String, code: String, text: String) -> Unit

object Verify {
    /** the resource types of the original disc (the first 8 digits of a member's identity); another one has no loader */
    private val GAME_TYPES = ("241f5deb 619cf7e7 58a15856 6d5ae854 76820d81 10c460e6 2ea515bf 1bcc4966 19db4587 62a68441 7e33a16c " +
        "1d609ffb 5e0ef076 4c0db839 167dbbff 5b9071cf 2d12e086 342366f0 3b5a0da5 340ad7f6 73850d05 60dd1b16 276de8b7 32ebc8d5 " +
        "1b58d96e 39c52040 76042fd2 006f4d08 2be3a5ba 4e397417 51fc779f 3cd26cfd 62ed419a 6450a37a 714ec77c 50d9caaf 42ea212f " +
        "015d1b6b 052cce4e 255926ef 25fa21cb 0b52347d 280c9cb7 6812d2ec 6246e90d 3d2e1661 38f66fc3 1d3a0e3c 1e1e93bb 4323d83a " +
        "34338e9a 468c2f93 30fc745f 7c067b17 02833703 398bd2c5 3cfbe7d5 494ce020 404ba9f4 0315e81f 7dc513ba 6005e229 23dbf8ce " +
        "4cd902bc 314acb2a 4a1d2f4c 75e854b1 0a0e48d4 3934a1ba 140f4d20 0ecd7df4 232e228c 2b40ae8f 1da0352d 5b99f299 0d49baae " +
        "4115dff1 0c103faa 1accc2dd 4ce8577b 603e58d5").split(" ").mapTo(HashSet()) { it.toLong(16).toInt() }
    const val LIMIT_MEMBER = 64L shl 20
    const val LIMIT_ZIP = 512L shl 20
    const val LIMIT_TEXTURE = 1024
    const val LIMIT_PACK_SIDE = 8192
    const val LIMIT_PACK_BYTES = 512L shl 20

    private fun x(v: Long) = Outside.hexX(v)
    private fun num(v: Long) = idNum(v)
    private fun num(v: Int) = idNum(v)
    private fun mb(n: Long) = jsFixed(n / 1048576.0, if (n < 10485760) 2 else 1) + " MB"
    fun typeName(t: Int): String = when (t) { Lsp.TYPE -> "LSP"; Mcl.TYPE -> "MCL"; Captions.MSG_T -> "MSG"; Captions.FNT_T -> "FNT"; else -> ArcTypes.NAMES[t] ?: hex8(t) }

    /** a check of a reader's own: Stuck goes on up, a read outside the data gets the web's words */
    private fun why(e: RuntimeException, size: Int = 0): String {
        if (e is Stuck) throw e
        if (e is IndexOutOfBoundsException) return Guard.outside(e, size).message!!
        return e.message ?: e.javaClass.simpleName
    }
    private fun outside(e: RuntimeException) = e is Outside || e is IndexOutOfBoundsException

    // -------------------------------------------------------------------------------------------- bounded reading
    private class Reader(val d: ByteArray) {
        val n = d.size
        fun need(o: Long, len: Long, what: String = "") { if (!(o >= 0 && len >= 0 && o + len <= n)) throw Outside(o, len, n.toLong(), what) }
        fun u8(o: Long, w: String = ""): Int { need(o, 1, w); return d.u8(o.toInt()) }
        fun u16(o: Long, w: String = ""): Int { need(o, 2, w); return d.be16(o.toInt()) }
        fun s16(o: Long, w: String = ""): Int { need(o, 2, w); return d.s16(o.toInt()) }
        fun u32(o: Long, w: String = ""): Long { need(o, 4, w); return d.be32(o.toInt()) }
        fun s32(o: Long, w: String = ""): Int { need(o, 4, w); return d.s32(o.toInt()) }
        fun f32(o: Long, w: String = ""): Float { need(o, 4, w); return d.f32(o.toInt()) }
        fun str(o: Long, w: String): String {
            need(o, 1, w)
            var e = o.toInt()
            while (e < n && d[e].toInt() != 0) e++
            if (e >= n) throw IllegalArgumentException("$w: teks tanpa akhir")
            return latin1Str(d, o.toInt(), minOf(e, o.toInt() + 256))
        }
        /** floats that must be numbers: the count of the ones that aren't */
        fun bad(o: Long, cnt: Long, w: String = ""): Int { need(o, 4 * cnt, w); var k = 0; for (i in 0 until cnt.toInt()) if (!d.f32(o.toInt() + 4 * i).isFinite()) k++; return k }
    }
    private fun fail(t: String): Nothing = throw IllegalArgumentException(t)

    // -------------------------------------------------------------------------------------------- RMD (models)
    private val SECTIONS = listOf("Defs", "Bones", "Vertices", "Normals", "Colors", "UVs", "FurVec", "FurPos", "Materials", "Shaders", "Objects", "Textures", "Palettes", "UserData")
    private val PRIM = mapOf(0x80 to 4, 0x90 to 3, 0x98 to 3, 0xA0 to 3, 0xA8 to 2, 0xB0 to 2, 0xB8 to 1)       // GX primitives -> fewest vertices
    private val CSIZE = intArrayOf(2, 3, 4, 2, 3, 4)
    private val NSIZE = intArrayOf(1, 1, 2, 2, 4)

    class RmdInfo { var ok = true; val joints = LinkedHashSet<Int>(); val parts = LinkedHashSet<Long>(); val texPaths = ArrayList<String>()
        var tris = 0.0; var verts = 0L; var draws = 0; var nodes = 0L; var weights = 0; var thin = 0 }
    private class Entry(val name: String, val off: Long)
    private class VArr(val count: Int)
    private class Lay(val key: Char, val size: Int, val count: Int, val name: String, val what: String)
    private class Over(val what: String, val count: Int) { var n = 0; var max = 0 }
    private class DrawRow(val xlu: Boolean, val mat: Int, val obj: Int, val bone: Int)

    /** one RMD member. add(level, code, text); returns what the comparison with the original and the ARC need */
    fun checkRmd(d: ByteArray, add: Add): RmdInfo {
        val r = Reader(d); val R = RmdInfo()
        fun <T> part(label: String, fn: () -> T): T? = try { fn() } catch (e: RuntimeException) {
            val t = why(e, d.size)
            R.ok = false; add("crash", if (outside(e)) "RMD_LUAR" else "RMD_RUSAK", "Model rusak ($label): $t."); null
        }
        if (d.size < 0x160 || d[0].toInt() != 0 || d.u8(1) != 0x44 || d.u8(2) != 0x4D || d.u8(3) != 0x52) { R.ok = false; add("crash", "RMD_RUSAK", "Isinya bukan model RMD."); return R }
        fun H(o: Int) = r.u32(o.toLong())
        val ver = H(4)
        if (ver != 0x38L) add("crash", "RMD_VERSI", "Versi model ${x(ver)}, game memakai 0x38.")
        val nMat = H(8); val nTex = H(0x0C); val nPart = H(0x10); val nJoint = H(0x18); val nNode = H(0x1C); val cOpa = H(0x28); val cXlu = H(0x2C)
        R.nodes = nNode

        part("daftar tekstur") {
            val t = H(0x148)
            r.need(t, 8 * nTex, "daftar tekstur")
            for (i in 0 until nTex) R.texPaths.add(r.str(r.u32(t + 8 * i + 4), "nama tekstur $i"))
        }
        part("tulang") {
            val rec = H(0x130); val loc = H(0x134); val inv = H(0x138)
            if (nJoint > 254) add("crash", "RMD_TULANG", "$nJoint tulang; nomor tulang hanya sampai 254.")
            r.need(rec, 0x1C * nJoint, "tabel tulang"); r.need(loc, 0x40 * nJoint, "matriks tulang"); r.need(inv, 0x40 * nJoint, "matriks tulang")
            for (j in 0 until 256) { val k = d.u8(0x30 + j); if (k != 0xFF) { if (k >= nJoint) add("crash", "RMD_TULANG", "Tulang $j memakai data nomor $k, padahal hanya ada $nJoint.") else R.joints.add(j) } }
            var nan = r.bad(loc, 16 * nJoint) + r.bad(inv, 16 * nJoint)
            for (i in 0 until nJoint.toInt()) {
                val o = rec + 0x1C * i; val id = r.u8(o); val parent = r.u8(o + 1); val node = r.u16(o + 4); val pair = r.u8(o + 2)
                nan += r.bad(o + 8, 5)
                if (parent != 0xFF && parent >= nJoint) add("crash", "RMD_TULANG", "Induk tulang $id (nomor $parent) tidak ada.")
                if (pair != 0xFF && pair >= nJoint) add("crash", "RMD_TULANG", "Pasangan tulang $id (nomor $pair) tidak ada.")
                if (node != 0xFFFF && node >= nNode) add("crash", "RMD_TULANG", "Tulang $id memakai node $node, padahal hanya ada $nNode.")
                var k = i; var steps = 0
                while (k != 0xFF && k < nJoint && steps <= nJoint) { k = r.u8(rec + 0x1C * k + 1); steps++ }
                if (steps > nJoint) { add("crash", "RMD_TULANG_PUTAR", "Induk tulang $id berputar tanpa akhir."); break }
            }
            if (nan != 0) add("crash", "RMD_NAN", "$nan angka tulang bukan angka yang sah (NaN atau tak hingga).")
        }

        // ---- the Nintendo model inside
        val M = part("blok BRRES") {
            val bres = H(0x154); val size = H(0x15C)
            r.need(bres, size, "blok BRRES"); r.need(bres, 0x10, "blok BRRES")
            if (bres and 31 != 0L) add("crash", "RMD_SEJAJAR", "Blok model tidak sejajar 32 byte.")
            if (r.u32(bres) != 0x62726573L) fail("tanda \"bres\" tidak ada")
            var i = bres
            while (i + 4 <= d.size) { if (r.u32(i) == 0x4D444C30L) return@part i; i += 4 }
            fail("MDL0 tidak ada")
        } ?: return R
        val S = HashMap<String, List<Entry>>()
        fun dict(o: Long): List<Entry> {
            r.need(o, 8, "daftar isi")
            val n = r.u32(o + 4); val out = ArrayList<Entry>()
            r.need(o + 8, 16 * (n + 1), "daftar isi")
            for (i in 1..n) { val e = o + 8 + 16 * i; val off = o + r.s32(e + 12); r.need(off, 4, "isi daftar"); out.add(Entry(r.str(o + r.s32(e + 8), "nama"), off)) }
            return out
        }
        part("daftar isi") {
            if (r.u32(M + 8) != 11L) fail("MDL0 versi ${r.u32(M + 8)}, game memakai 11")
            SECTIONS.forEachIndexed { i, nm -> val o = r.s32(M + 16 + 4 * i); S[nm] = if (o != 0) dict(M + o) else emptyList() }
            true
        } ?: return R
        val bones = S.getValue("Bones"); val materials = S.getValue("Materials"); val objects = S.getValue("Objects")
        val info = M + 0x4C
        var nMtx = 0L; var mtx = IntArray(0)
        part("tabel matriks") {
            val t = info + r.s32(info + 0x24)
            nMtx = r.u32(t); r.need(t + 4, 4 * nMtx, "tabel matriks")
            mtx = IntArray(nMtx.toInt())
            for (i in mtx.indices) { mtx[i] = r.s32(t + 4 + 4 * i); if (mtx[i] >= bones.size) add("crash", "RMD_MATRIKS", "Matriks $i memakai node ${mtx[i]}, padahal hanya ada ${bones.size}.") }
            true
        } ?: return R
        if (nNode != bones.size.toLong()) add("crash", "RMD_JUMLAH_NODE", "Header menulis $nNode node, modelnya berisi ${bones.size}.")

        part("node") {
            val at = bones.mapTo(HashSet()) { it.off }; val seen = HashSet<Long>()
            var nan = 0
            for (b in bones) {
                val name = b.name; val off = b.off
                r.need(off, 0xD0, "node $name")
                val ix = r.u32(off + 0x0C); val mt = r.u32(off + 0x10)
                if (ix >= bones.size || ix in seen) add("crash", "RMD_NODE", "Nomor node $name ($ix) salah atau ganda.")
                seen.add(ix)
                if (mt >= nMtx) add("crash", "RMD_MATRIKS", "Node $name memakai matriks $mt, padahal hanya ada $nMtx.")
                for (f in intArrayOf(0x5C, 0x60, 0x64, 0x68)) { val k = r.s32(off + f); if (k != 0 && (off + k) !in at) add("crash", "RMD_NODE", "Sambungan node $name menunjuk ke tempat yang bukan node.") }
                nan += r.bad(off + 0x20, 9) + r.bad(off + 0x40, 7) + r.bad(off + 0x70, 24)
                var p = off; var steps = 0
                while (p != 0L && steps <= bones.size) { val k = r.s32(p + 0x5C, "induk node"); p = if (k != 0) p + k else 0; steps++ }
                if (steps > bones.size) { add("crash", "RMD_NODE_PUTAR", "Induk node $name berputar tanpa akhir."); break }
            }
            if (nan != 0) add("crash", "RMD_NAN", "$nan angka node bukan angka yang sah (NaN atau tak hingga).")
        }

        // ---- vertex arrays
        val arrays = HashMap<String, HashMap<Long, VArr>>()
        for ((key, sec) in listOf("pos" to "Vertices", "nrm" to "Normals", "clr" to "Colors", "uv" to "UVs")) {
            val list = HashMap<Long, VArr>(); arrays[key] = list
            for (e in S.getValue(sec)) part("titik ${e.name}") {
                val name = e.name; val off = e.off
                r.need(off, 0x20, "kepala")
                val size = r.u32(off); val at = off + r.s32(off + 8); val index = r.u32(off + 0x10); val comp = r.u32(off + 0x14); val type = r.u32(off + 0x18)
                val t = if (type < 64) type.toInt() else 64
                val stride: Int; var item: Int; val count = r.u16(off + 0x1E)
                if (key == "clr") { stride = r.u8(off + 0x1C); item = CSIZE.getOrElse(t) { 0 } }
                else {
                    stride = r.u8(off + 0x1D)
                    item = NSIZE.getOrElse(t) { 0 } * (when (key) { "pos" -> if (comp != 0L) 3 else 2; "nrm" -> if (comp != 0L) 9 else 3; else -> if (comp != 0L) 2 else 1 })
                    if (r.u8(off + 0x1C) > 31) add("crash", "RMD_TITIK", "Skala $name salah (${r.u8(off + 0x1C)}).")
                }
                if (item == 0) fail("jenis data $type tidak dikenal")
                if (key == "nrm" && comp == 2L) item = stride
                if (stride < item) fail("jarak antar titik $stride byte, isinya $item byte")
                r.need(at, stride.toLong() * count, "${num(count)} titik")
                if (at + stride.toLong() * count > off + size) fail("${num(count)} titik tidak muat di bloknya")
                if (list.containsKey(index)) add("crash", "RMD_TITIK", "Nomor data titik $index dipakai dua kali ($name).")
                list[index] = VArr(count)
                if (key != "clr" && t == 4) {
                    var nan = 0
                    for (i in 0 until count) nan += r.bad(at + i.toLong() * stride, (item / 4).toLong())
                    if (nan != 0) add("risk", "RMD_NAN_TITIK", "$name: ${num(nan)} angka titik bukan angka yang sah (NaN atau tak hingga); bentuknya bisa melar ke mana-mana.")
                }
            }
        }

        // ---- materials
        val texNames = S.getValue("Textures").mapTo(HashSet()) { it.name }; val shaderAt = S.getValue("Shaders").mapTo(HashSet()) { it.off }; val matSeen = HashSet<Long>()
        for (e in materials) part("material ${e.name}") {
            val name = e.name; val off = e.off
            r.need(off, 0x418, "kepala")
            val size = r.u32(off); val ix = r.u32(off + 0x0C); val nl = r.u32(off + 0x2C); val dl = off + r.s32(off + 0x3C); val sh = off + r.s32(off + 0x28)
            r.need(off, size, "isi"); r.need(dl, 0x180, "perintah GPU")
            if (ix >= materials.size || ix in matSeen) add("crash", "RMD_MATERIAL", "Nomor material $name ($ix) salah atau ganda.")
            matSeen.add(ix)
            if (dl and 31 != 0L) add("crash", "RMD_SEJAJAR", "Perintah GPU material $name tidak sejajar 32 byte.")
            if (sh !in shaderAt) add("crash", "RMD_SHADER", "Material $name tidak punya shader.")
            if (nl > 8) fail("$nl lapis tekstur, paling banyak 8")
            for (k in 0 until nl) {
                val L = off + r.s32(off + 0x30) + 0x34 * k
                r.need(L, 0x34, "lapis tekstur")
                val tn = r.str(L + r.s32(L), "nama tekstur"); val map = r.u32(L + 0x10)
                if (map > 7) add("crash", "RMD_MATERIAL", "Material $name memakai slot tekstur $map, paling banyak 7.")
                if (tn !in texNames) add("risk", "RMD_TEKSTUR_LEPAS", "Material $name memakai tekstur $tn yang tidak ada di daftar tekstur modelnya.")
            }
            walkGX(r, dl, dl + 0x180, null, "material $name")
        }
        for (e in S.getValue("Shaders")) part("shader ${e.name}") { r.need(e.off, r.u32(e.off), "isi") }

        // ---- node and draw lists
        val draws = ArrayList<DrawRow>()
        for (e in S.getValue("Defs")) part("daftar ${e.name}") {
            var p = e.off
            while (true) {
                val op = r.u8(p, "daftar ${e.name}")
                if (op == 1) break
                if (op == 2) { val b = r.u16(p + 1); val m = r.u16(p + 3); if (b >= bones.size || m >= nMtx) fail("node $b atau matriks $m tidak ada"); p += 5 }
                else if (op == 3) {
                    val id = r.u16(p + 1); val n = r.u8(p + 3); var sum = 0.0
                    r.need(p + 4, 6L * n, "bobot")
                    if (id >= nMtx) fail("matriks $id tidak ada (hanya $nMtx)")
                    for (k in 0 until n) {
                        val m = r.u16(p + 4 + 6 * k); val w = r.f32(p + 6 + 6 * k)
                        if (m >= nMtx || mtx[m] < 0) fail("campuran tulang memakai matriks $m yang bukan node")
                        if (!w.isFinite()) fail("bobot tulang bukan angka yang sah")
                        sum += w
                    }
                    if (Math.abs(sum - 1) > 0.05) R.weights++
                    p += 4 + 6 * n
                } else if (op == 4) { draws.add(DrawRow(e.name == "DrawXlu", r.u16(p + 1), r.u16(p + 3), r.u16(p + 5))); r.need(p, 8, "gambar"); p += 8 }
                else if (op == 5 || op == 6) { if (r.u16(p + 1) >= nMtx) fail("matriks ${r.u16(p + 1)} tidak ada"); r.need(p, 5, "node"); p += 5 }
                else fail("perintah $op tidak dikenal")
            }
        }
        if (R.weights != 0) add("risk", "RMD_BOBOT", "${R.weights} campuran bobot tulang tidak berjumlah 1; bentuknya bisa rusak saat bergerak.")
        R.draws = draws.size
        val opa = draws.count { !it.xlu }; val xlu = draws.size - opa
        draws.forEachIndexed { k, q -> if (q.mat >= materials.size || q.obj >= objects.size || q.bone >= bones.size) add("crash", "RMD_GAMBAR", "Gambar ke-${k + 1} memakai material ${q.mat}/${materials.size}, objek ${q.obj}/${objects.size}, node ${q.bone}/${bones.size}: salah satunya tidak ada.") }
        // nDraw::ScnMdlAccess allocates (+0x28 + +0x2C) * 8 + 1 bytes and a body fade copies every draw entry into them
        if (cOpa + cXlu < draws.size) add("crash", "RMD_JUMLAH_GAMBAR", "Header menyediakan tempat untuk ${cOpa + cXlu} gambar, modelnya punya ${draws.size}. Game menulis melewati memorinya saat model memudar (mati, menghilang, kamera dekat) dan bisa crash.")
        else if ((cOpa == 0L && opa > 0) || (cXlu == 0L && xlu > 0)) add("risk", "RMD_JUMLAH_GAMBAR", "Header menulis $cOpa gambar padat + $cXlu tembus pandang, modelnya $opa + $xlu. Sebagian bisa tidak tergambar saat model memudar.")
        else if (cOpa != opa.toLong() || cXlu != xlu.toLong()) add("info", "RMD_JUMLAH_GAMBAR", "Header menyediakan tempat untuk ${cOpa + cXlu} gambar, modelnya hanya punya ${draws.size}. Hanya boros memori, tidak berbahaya.")
        if (nMat != materials.size.toLong()) add(if (nMat < materials.size) "crash" else "risk", "RMD_JUMLAH_MATERIAL", "Header menulis $nMat material, modelnya punya ${materials.size}.")

        part("bagian model") {
            val nt = H(0x140); val pt = H(0x13C); val ids = HashSet<Long>()
            r.need(nt, 4 * nNode, "tabel node"); r.need(pt, 0x10 * nPart, "tabel bagian")
            for (k in 0 until nPart) {
                val id = r.u32(pt + 16 * k); val node = r.u32(pt + 16 * k + 4)
                if (id in ids) add("crash", "RMD_BAGIAN", "Bagian $id tercatat dua kali.")
                ids.add(id); R.parts.add(id)
                if (node >= nNode) add("crash", "RMD_BAGIAN", "Bagian $id memakai node $node, padahal hanya ada $nNode.")
            }
            for (i in 0 until nNode) { val v = r.u32(nt + 4 * i); if (v != 0xFFFFFFFFL && (v and 0xFFFF) == 0xFFFFL && (v ushr 16) !in ids) add("crash", "RMD_BAGIAN", "Node $i masuk bagian ${v ushr 16} yang tidak tercatat.") }
        }

        // ---- objects: the GPU lists
        val objSeen = HashSet<Long>()
        for (e in objects) part("objek ${e.name}") {
            val name = e.name; val off = e.off
            r.need(off, 0x68, "kepala")
            val ix = r.u32(off + 0x3C); val single = r.s32(off + 0x08)
            if (ix >= objects.size || ix in objSeen) add("crash", "RMD_OBJEK", "Nomor objek $name ($ix) salah atau ganda.")
            objSeen.add(ix)
            if (single >= nMtx) fail("matriks $single tidak ada (hanya $nMtx)")
            val ml = off + r.s32(off + 0x64); val nm = r.u32(ml, "daftar matriks")
            r.need(ml + 4, 2 * nm, "daftar matriks")
            for (k in 0 until nm) if (r.u16(ml + 4 + 2 * k) >= nMtx) fail("daftar matriks memuat nomor ${r.u16(ml + 4 + 2 * k)}, hanya ada $nMtx")
            val sBuf = r.u32(off + 0x18); val sUse = r.u32(off + 0x1C); val sAt = off + 0x18 + r.s32(off + 0x20)
            val pBuf = r.u32(off + 0x24); val pUse = r.u32(off + 0x28); val pAt = off + 0x24 + r.s32(off + 0x2C)
            r.need(sAt, sBuf, "persiapan GPU"); r.need(pAt, pBuf, "perintah GPU")
            if (sUse > sBuf || pUse > pBuf) fail("perintah GPU lebih panjang dari tempatnya")
            if ((sAt or pAt or sBuf or pBuf or sUse or pUse) and 31 != 0L) fail("perintah GPU tidak sejajar 32 byte")
            val cp = HashMap<Int, Long>()
            walkGX(r, sAt, sAt + sUse, cp, "persiapan")
            val lo = (cp[0x50] ?: 0L).toInt(); val hi = (cp[0x60] ?: 0L).toInt(); val lay = ArrayList<Lay>()
            if (lo != r.s32(off + 0x0C) || hi != r.s32(off + 0x10)) fail("susunan titik di header berbeda dari perintah GPU")
            fun array(map: String, id: Int, what: String): Int = arrays.getValue(map)[id.toLong()]?.count ?: fail("$what nomor $id tidak ada")
            if (lo and 1 != 0) lay.add(Lay('m', 1, 0, "m", ""))
            for (t in 0 until 8) if ((lo ushr (1 + t)) and 1 != 0) lay.add(Lay('t', 1, 0, "t", ""))
            class A(val key: String, val sh: Int, val at: Int, val map: String, val what: String)
            for (a in listOf(A("pos", 9, 0x48, "pos", "posisi"), A("nrm", 11, 0x4A, "nrm", "normal"), A("clr0", 13, 0x4C, "clr", "warna"), A("clr1", 15, 0x4E, "clr", "warna"))) {
                val t = (lo ushr a.sh) and 3
                if (t == 1) fail("titik ditulis langsung (tidak dipakai game)")
                if (t != 0) lay.add(Lay('v', t - 1, array(a.map, r.s16(off + a.at), a.what), a.key, a.what))
            }
            for (t in 0 until 8) {
                val ty = (hi ushr (2 * t)) and 3
                if (ty == 1) fail("UV ditulis langsung (tidak dipakai game)")
                if (ty != 0) lay.add(Lay('v', ty - 1, array("uv", r.s16(off + 0x50 + 2 * t), "UV"), "uv$t", "UV"))
            }
            if (lay.none { it.name == "pos" }) fail("tidak punya posisi titik")
            if (lo and 1 == 0 && single < 0) fail("tidak punya matriks")
            val vsz = lay.sumOf { it.size }; val over = LinkedHashMap<String, Over>(); val slots = BooleanArray(10)
            var p = pAt.toInt(); var verts = 0L; var tris = 0.0; var badSlot = 0; var badLoad = 0; var freeSlot = 0
            val end = (pAt + pUse).toInt()
            while (p < end) {
                val op = d.u8(p++)
                if (op == 0) continue
                if (op == 0x20 || op == 0x28 || op == 0x30 || op == 0x38) {
                    val id = r.u16(p.toLong(), "matriks"); val addr = r.u16(p + 2L, "matriks") and 0xFFF; p += 4
                    if (id >= nMtx) badLoad++
                    if (op == 0x20) { if (addr % 12 != 0 || addr / 12 > 9) badSlot++ else slots[addr / 12] = true }
                    continue
                }
                val kind = op and 0xF8; val fewest = PRIM[kind] ?: fail("perintah GPU ${x(op.toLong())} tidak dikenal")
                val n = r.u16(p.toLong(), "bentuk"); p += 2
                if (p + n.toLong() * vsz > end) fail("bentuk dengan ${num(n)} titik terpotong")
                if (n < fewest) R.thin++
                verts += n; tris += if (kind == 0x90) n / 3.0 else if (kind == 0x80) n / 2.0 else if (kind == 0x98 || kind == 0xA0) maxOf(0, n - 2).toDouble() else 0.0
                for (k in 0 until n) for (L in lay) {
                    val v = if (L.size == 1) d.u8(p) else d.be16(p)
                    p += L.size
                    if (L.key == 'm') { if (v % 3 != 0 || v > 27) badSlot++ else if (!slots[v / 3]) freeSlot++ }
                    else if (L.key != 't' && v >= L.count) { val q = over.getOrPut(L.name) { Over(L.what, L.count) }; q.n++; q.max = maxOf(q.max, v) }
                }
            }
            for (q in over.values) add("crash", "RMD_INDEKS", "Objek $name: ${num(q.n)} titik memakai ${q.what} nomor sampai ${num(q.max)}, padahal hanya ada ${num(q.count)}.")
            if (badLoad != 0) add("crash", "RMD_MATRIKS", "Objek $name: ${num(badLoad)} kali memuat matriks yang tidak ada (hanya $nMtx).")
            if (badSlot != 0) add("crash", "RMD_SLOT", "Objek $name: ${num(badSlot)} titik memakai slot matriks yang tidak ada.")
            if (freeSlot != 0) add("risk", "RMD_SLOT", "Objek $name: ${num(freeSlot)} titik memakai slot matriks yang belum diisi; bentuknya bisa rusak.")
            // more than there are does no harm (a mod played like that works)
            if (r.u32(off + 0x40) != verts) add(if (r.u32(off + 0x40) > verts) "info" else "risk", "RMD_HITUNG", "Objek $name: header menulis ${num(r.u32(off + 0x40))} titik, isinya ${num(verts)}.")
            R.verts += verts; R.tris += tris
        }
        if (R.thin != 0) add("risk", "RMD_BENTUK", "${num(R.thin)} bentuk punya titik terlalu sedikit.")
        return R
    }
    /** the GX commands of a set-up list: register loads and nothing else; cp collects the CP registers */
    private fun walkGX(r: Reader, p0: Long, end: Long, cp: HashMap<Int, Long>?, what: String) {
        var p = p0
        while (p < end) {
            val op = r.u8(p)
            if (op == 0) p++
            else if (op == 0x08) { if (cp != null) cp[r.u8(p + 1)] = r.u32(p + 2); p += 6 }
            else if (op == 0x10) p += 5 + 4 * ((r.u16(p + 1) and 0xF) + 1)
            else if (op == 0x61) p += 5
            else fail("$what: perintah GPU ${x(op.toLong())} tidak dikenal")
            if (p > end) fail("$what: perintah GPU terpotong")
        }
    }
    private fun <T> few(l: List<T>) = l.take(12).joinToString(", ") + (if (l.size > 12) ", …" else "")
    /** what a changed model lost against the original one */
    private fun compareRmd(a: RmdInfo, o: RmdInfo, add: Add) {
        if (!a.ok || !o.ok) return
        val gone = o.joints.filter { it !in a.joints }; val parts = o.parts.filter { it !in a.parts }
        if (gone.isNotEmpty()) add("risk", "RMD_TULANG_HILANG", "${gone.size} tulang model asli tidak ada lagi (${few(gone)}). Gerakan, senjata, atau efek yang menempel di sana bisa membuat game crash.")
        if (parts.isNotEmpty()) add("risk", "RMD_BAGIAN_HILANG", "${parts.size} bagian model asli tidak ada lagi (${parts.take(12).joinToString(", ")}). Game memakainya untuk menyembunyikan atau menampilkan bagian tubuh dan senjata.")
        if (a.verts > 2 * o.verts && a.verts - o.verts > 6000) add("risk", "RMD_BERAT", "Model punya ${num(a.verts)} titik, aslinya ${num(o.verts)}. Game bisa melambat atau kehabisan memori gambar.")
    }

    // -------------------------------------------------------------------------------------------- TEX, PLT
    fun checkTex(d: ByteArray, add: Add): TexInfo? {
        val t = try { Guard.strict { Tex.parse(d) } } catch (e: RuntimeException) { add("crash", "TEX_RUSAK", "Tekstur rusak: ${why(e, d.size)}."); return null }
        if (t.width == 0 || t.height == 0 || t.width > LIMIT_TEXTURE || t.height > LIMIT_TEXTURE) { add("crash", "TEX_UKURAN", "Ukuran ${t.width}x${t.height}; Wii hanya bisa sampai 1024x1024."); return t }
        val most = 32 - Integer.numberOfLeadingZeros(maxOf(t.width, t.height))
        val mips = t.mips.toLong() and 0xFFFFFFFFL
        if (mips < 1 || mips > most) add("crash", "TEX_MIP", "$mips tingkat ukuran, tekstur ${t.width}x${t.height} paling banyak $most.")
        else {
            val last = t.levels.last()
            if (last.off.toLong() + last.size > d.size) add("crash", "TEX_TERPOTONG", "Gambar ${t.width}x${t.height} ${Fmt.NAME[t.fmt]} butuh ${num(last.off + last.size)} byte, datanya hanya ${num(d.size)}.")
            fun pow(n: Int) = n and (n - 1) == 0
            if (mips > 1 && !(pow(t.width) && pow(t.height))) add("risk", "TEX_UKURAN", "Tekstur ${t.width}x${t.height} punya tingkat ukuran, tapi sisinya bukan kelipatan dua (64, 128, 256, …).")
        }
        return t
    }
    fun checkPlt(d: ByteArray, add: Add): PltInfo? = try {
        val p = Guard.strict { Tex.parsePlt(d) }
        if (p.fmt < 0 || p.fmt > 2) add("crash", "PLT_RUSAK", "Jenis palet ${p.fmt.toLong() and 0xFFFFFFFFL} tidak dikenal.")
        if (p.count == 0) add("crash", "PLT_RUSAK", "Palet kosong.")
        p
    } catch (e: RuntimeException) { add("crash", "PLT_RUSAK", "Palet rusak: ${why(e, d.size)}."); null }
    /** the largest palette entry a texture's pixels name (C4 / C8 / C14X2) */
    private fun topIndex(d: ByteArray, t: TexInfo): Int {
        val L = t.levels[0]; val end = minOf(d.size.toLong(), L.off.toLong() + Tex.levelSize(t.fmt, L.w, L.h)).toInt()
        var hi = 0; var i = maxOf(0, L.off)
        if (t.fmt == 8) while (i < end) { val b = d.u8(i++); val a = maxOf(b shr 4, b and 15); if (a > hi) hi = a }
        else if (t.fmt == 9) while (i < end) { val b = d.u8(i++); if (b > hi) hi = b }
        else while (i + 1 < end) { val v = d.be16(i) and 0x3FFF; if (v > hi) hi = v; i += 2 }
        return hi
    }

    // -------------------------------------------------------------------------------------------- LMT (motions)
    class LmtInfo(val slots: BooleanArray, val tracks: Int)
    private class MTrack(val joint: Int, val usage: Int, val type: Int, val weight: Float, val ref: FloatArray, val buf: ByteArray?, val ext: ByteArray?)
    private class MMotion(val frames: Long, val loop: Int, val end: FloatArray, val tracks: List<MTrack>, val groups: List<LongArray>)
    fun checkLmt(d: ByteArray, add: Add): LmtInfo? {
        val r = Reader(d)
        class Note(val level: String, val code: String, val what: String, val extra: String?) { val at = LinkedHashSet<Int>() }
        val per = LinkedHashMap<String, Note>()                              // the same problem in many motions: one line
        fun note(level: String, code: String, what: String, i: Int, extra: String? = null) { per.getOrPut(code + what) { Note(level, code, what, extra) }.at.add(i) }
        if (d.size < 8 || d[0].toInt() != 0 || d.u8(1) != 0x54 || d.u8(2) != 0x4D || d.u8(3) != 0x4C) { add("crash", "LMT_RUSAK", "Isinya bukan daftar gerakan LMT."); return null }
        if (r.u16(4) != 56) add("crash", "LMT_VERSI", "Versi gerakan ${r.u16(4)}, game memakai 56.")
        val n = r.u16(6)
        try { r.need(8, 4L * n, "tabel gerakan") } catch (e: Outside) { add("crash", "LMT_LUAR", "Daftar gerakan rusak: ${why(e)}."); return null }
        // read by the offsets, as the game does: another tool may lay the parts out in another order
        fun floats(o: Long, k: Int) = FloatArray(k) { r.f32(o + 4 * it) }
        fun motion(o: Long): MMotion {
            r.need(o, 0x150, "kepala")
            val t = r.u32(o); val tc = r.u32(o + 4); val tracks = ArrayList<MTrack>(); val groups = ArrayList<LongArray>()
            val frames = r.u32(o + 8); val loop = r.s32(o + 12); val end = floats(o + 16, 8)
            r.need(t, 0x24 * tc, "tabel tulang")
            for (k in 0 until tc) {
                val a = t + 0x24 * k; val size = r.u32(a + 8); val off = r.u32(a + 12); val ext = r.u32(a + 32); val joint = r.u8(a); val type = r.u8(a + 3)
                var buf: ByteArray? = null; var ex: ByteArray? = null
                if (size != 0L) { r.need(off, size, "kunci tulang $joint"); buf = d.copyOfRange(off.toInt(), (off + size).toInt()) }
                if (ext != 0L) { r.need(ext, 32, "batas tulang $joint"); ex = d.copyOfRange(ext.toInt(), ext.toInt() + 32) }
                if (type < 1 || type > 7) fail("jenis kunci $type tidak dikenal (tulang $joint)")
                if (ex == null && (type == 4 || type == 5 || type == 7)) fail("tulang $joint tidak punya data batas")
                if (buf == null && type > 2) fail("tulang $joint tidak punya kunci")
                tracks.add(MTrack(joint, r.u8(a + 2), type, r.f32(a + 4), floats(a + 16, 4), buf, ex))
            }
            for (g in 0 until 4) {
                val go = o + 0x30 + 0x48 * g; val c = r.u32(go + 0x40); val at = r.u32(go + 0x44)
                if (c != 0L) r.need(at, 8 * c, "kejadian grup $g")
                groups.add(LongArray(c.toInt()) { r.u32(at + 8L * it + 4) })
            }
            return MMotion(frames, loop, end, tracks, groups)
        }
        val used = BooleanArray(n); var most = 0; var broken = false
        for (i in 0 until n) {
            val o = r.u32(8 + 4L * i)
            used[i] = o != 0L
            if (o == 0L) continue
            val m = try { motion(o) } catch (e: RuntimeException) { broken = true; note("crash", if (outside(e)) "LMT_LUAR" else "LMT_RUSAK", why(e, d.size), i); continue }
            if (!(m.frames in 1..0xFFFF)) { note("crash", "LMT_FRAME", "panjangnya ${m.frames} frame", i); continue }
            if (m.loop >= m.frames) note("crash", "LMT_FRAME", "titik ulangnya di luar gerakan", i)      // negative = no loop (-1, once -17)
            most = maxOf(most, m.tracks.size)
            if (m.end.any { !it.isFinite() }) note("crash", "LMT_NAN", "posisi akhirnya bukan angka yang sah (NaN)", i)
            val seen = HashSet<Int>()
            for (t in m.tracks) {
                if (!seen.add(t.joint * 256 + t.usage)) note("risk", "LMT_GANDA", "satu tulang punya dua data yang sama", i, "tulang ${t.joint}")
                if (t.usage > 5) note("crash", "LMT_RUSAK", "jenis data tulang ${t.usage} tidak dikenal", i)
                if (!t.weight.isFinite() || t.ref.any { !it.isFinite() }) { note("crash", "LMT_NAN", "angka tulangnya bukan angka yang sah (NaN)", i, "tulang ${t.joint}"); continue }
                if (t.type == 1 || t.type == 2) continue
                val keys = try { LmtDoc.decode(t.type, t.ref, t.buf, t.ext) } catch (e: RuntimeException) {
                    note("crash", "LMT_KUNCI", if (outside(e)) "kunci tulangnya terpotong" else "kunci tulangnya rusak: ${why(e, t.buf!!.size)}", i, "tulang ${t.joint}"); continue
                }
                if (keys.any { k -> k.v.any { !it.isFinite() } }) note("crash", "LMT_NAN", "angka tulangnya bukan angka yang sah (NaN)", i, "tulang ${t.joint}")
                val last = keys.last().frame
                // the game walks the keys by their durations: too short a run walks on behind the track's data
                if (last < m.frames - 1) note("crash", "LMT_PENDEK", "data tulangnya habis sebelum gerakan selesai", i, "tulang ${t.joint}: frame $last dari ${m.frames - 1}")
                else if (last > m.frames - 1) note("risk", "LMT_PANJANG", "data tulangnya lebih panjang dari gerakannya", i, "tulang ${t.joint}: frame $last dari ${m.frames - 1}")
            }
            m.groups.forEachIndexed { q, g ->
                if (g.isEmpty()) return@forEachIndexed
                val sum = g.sum()
                if (sum < m.frames) note("crash", "LMT_KEJADIAN", "daftar kejadiannya (grup $q) habis sebelum gerakan selesai", i, "$sum dari ${m.frames} frame")
                else if (sum > m.frames) note("risk", "LMT_KEJADIAN", "daftar kejadiannya (grup $q) lebih panjang dari gerakannya", i, "$sum dari ${m.frames} frame")
            }
        }
        if (!broken) try { LmtDoc.read(d) } catch (e: RuntimeException) { add("info", "LMT_SUSUNAN", "Urutan isi file gerakan berbeda dari buatan game (dibuat alat lain); isinya sudah diperiksa satu per satu.") }
        for (q in per.values) { val l = q.at.toList(); add(q.level, q.code, "Gerakan ${l.take(8).joinToString(", ")}${if (l.size > 8) " dan ${l.size - 8} lainnya" else ""}: ${q.what}${if (q.extra != null) " (${q.extra})" else ""}.") }
        return LmtInfo(used, most)
    }
    private fun compareLmt(a: LmtInfo?, o: LmtInfo?, add: Add) {
        if (a == null || o == null) return
        // the disc: at most 54 in fights, 171 in cutscenes
        if (a.tracks > maxOf(64, o.tracks)) add("risk", "LMT_TULANG", "Ada gerakan dengan ${a.tracks} data tulang, di file aslinya paling banyak ${o.tracks}.")
        if (a.slots.size < o.slots.size) add("crash", "LMT_SLOT", "Daftar gerakan hanya ${a.slots.size} slot, aslinya ${o.slots.size}. Game membaca di luar tabel saat memakai gerakan yang hilang.")
        val gone = o.slots.indices.filter { o.slots[it] && it < a.slots.size && !a.slots[it] }
        if (gone.isNotEmpty()) add("risk", "LMT_KOSONG", "${gone.size} gerakan yang ada di game asli sekarang kosong (slot ${few(gone)}). Game bisa crash saat memainkannya.")
    }

    // -------------------------------------------------------------------------------------------- parameters, layouts, scenes, text
    class XfsInfo(val schema: XfsSchema, val paths: LinkedHashMap<String, String>, val nan: Int) { var fresh: List<String> = emptyList() }
    private fun checkXfs(d: ByteArray, add: Add): XfsInfo? = try {
        val p = Guard.strict { Xfs.parse(d) }
        var nan = 0
        val paths = LinkedHashMap<String, String>()
        fun deep(q: Any?) {
            when (q) {
                is Float -> if (!q.isFinite()) nan++
                is List<*> -> q.forEach { deep(it) }
                is XfsResource -> if (q.path.isNotEmpty() && q.type.isNotEmpty()) paths[q.path] = q.type
            }
        }
        for (o in Xfs.objects(p.root)) for ((_, v) in o.props) deep(v)
        XfsInfo(p.schema, paths, nan)
    } catch (e: RuntimeException) { add("crash", "XFS_RUSAK", "Data pengaturan rusak: ${why(e, d.size)}."); null }
    private fun schemaKey(s: XfsSchema) = s.classes.joinToString("|") { c -> hex8(c.hash) + ":" + c.props.joinToString(";") { "${it.name},${it.type},${it.size}" } }
    private fun compareXfs(a: XfsInfo?, o: XfsInfo?, add: Add) {
        if (a == null || o == null) return
        if (a.schema.version != o.schema.version) add("crash", "XFS_SKEMA", "Versi data pengaturan ${a.schema.version}, aslinya ${o.schema.version}.")
        else if (schemaKey(a.schema) != schemaKey(o.schema)) add("risk", "XFS_SKEMA", "Susunan kolom data pengaturan berbeda dari aslinya; game bisa salah membacanya.")
        // a few of the game's own files hold one such number
        if (a.nan > o.nan) add("risk", "XFS_NAN", "${a.nan} angka pengaturan bukan angka yang sah (NaN atau tak hingga), di file aslinya ${o.nan}.")
        a.fresh = a.paths.keys.filter { !o.paths.containsKey(it) }
    }
    private fun checkLsp(d: ByteArray, add: Add): LspLayout? = try {
        val l = Guard.strict { Lsp.parse(d) }; val n = l.panes.size
        var nan = 0
        l.panes.forEachIndexed { i, p ->
            nan += p.pos.count { !it.isFinite() } + (if (p.rot.isFinite()) 0 else 1) + p.scale.count { !it.isFinite() }
            var k = p.parent; var s = 0
            while (k >= 0 && s <= n) { k = l.panes[k].parent; s++ }
            if (s > n) add("crash", "LSP_PUTAR", "Induk pane ${p.name.ifEmpty { i.toString() }} berputar tanpa akhir.")
            val raw = d.s32(0x10 + 176 * i + 0x38)
            if (raw >= n) add("crash", "LSP_RUSAK", "Induk pane ${p.name.ifEmpty { i.toString() }} (nomor $raw) tidak ada.")
        }
        if (nan != 0) add("crash", "LSP_NAN", "$nan angka letak menu bukan angka yang sah (NaN).")
        l
    } catch (e: RuntimeException) { add("crash", "LSP_RUSAK", "Tata letak menu rusak: ${why(e, d.size)}."); null }
    private fun compareLsp(a: LspLayout?, o: LspLayout?, add: Add) {
        if (a == null || o == null) return
        if (a.version != o.version) add("crash", "LSP_VERSI", "Versi tata letak ${a.version}, aslinya ${o.version}.")
        if (a.panes.size < o.panes.size) add("risk", "LSP_HILANG", "Tata letak punya ${a.panes.size} pane, aslinya ${o.panes.size}. Kode menu memakai pane menurut nomornya.")
        if (a.anims < o.anims) add("risk", "LSP_HILANG", "Tata letak punya ${a.anims} animasi, aslinya ${o.anims}.")
    }
    private fun checkLds(d: ByteArray, add: Add): Any? = try {
        val s = Guard.strict { Lds.parse(d) }
        var nan = 0
        for (o in s.objects) for (p in o.props.values) for (k in p.keys) for (v in (k.value as? List<*> ?: listOf(k.value))) if (v is Float && !v.isFinite()) nan++
        if (nan != 0) add("crash", "LDS_NAN", "$nan angka jadwal adegan bukan angka yang sah (NaN).")
        s
    } catch (e: RuntimeException) { add("crash", "LDS_RUSAK", "Jadwal adegan rusak: ${why(e, d.size)}."); null }
    private fun checkMcl(d: ByteArray, add: Add): Any? = try {
        val cuts = Guard.strict { Mcl.parse(d) }
        val nan = cuts.sumOf { c -> listOf(c.eye, c.target, c.quat, c.fov).sumOf { a -> a.count { !it.isFinite() } } }
        if (nan != 0) add("crash", "MCL_NAN", "$nan angka kamera bukan angka yang sah (NaN).")
        cuts
    } catch (e: RuntimeException) { add("crash", "MCL_RUSAK", "Daftar kamera rusak: ${why(e, d.size)}."); null }

    class Count(val n: Int)
    private fun checkMsg(d: ByteArray, add: Add): Count? = try {
        val s = Guard.strict { Captions.parseMsg(d) }; val r = Reader(d); val total = r.u32(8); val cnt = s.size; val base = 16L + 8 * cnt
        var out = 0; var open = 0
        for (i in 0 until cnt) {
            val off = r.u32(16 + 8L * i); val len = r.u32(20 + 8L * i)
            if (len == 0L) continue
            if (off + len > total || base + 2 * (off + len) > d.size) { out++; continue }
            if (r.u16(base + 2 * (off + len - 1)) != 0xFFFF) open++
        }
        if (out != 0) add("crash", "MSG_LUAR", "${num(out)} teks menunjuk ke luar data.")
        if (open != 0) add("crash", "MSG_AKHIR", "${num(open)} teks tidak punya tanda akhir; game terus membaca data di belakangnya.")
        Count(cnt)
    } catch (e: RuntimeException) { add("crash", "MSG_RUSAK", "Teks rusak: ${why(e, d.size)}."); null }

    private fun counted(code: String, what: String, d: ByteArray, add: Add, fn: () -> Int): Count? =
        try { Count(Guard.strict(fn)) } catch (e: RuntimeException) { add("crash", code, "$what rusak: ${why(e, d.size)}."); null }
    private fun checkEfl(d: ByteArray, add: Add): Count? = counted("EFEK_RUSAK", "Efek", d, add) {
        val E = Fx.readEfl(d)
        val odd = E.els.count { e -> !listOf(d.f32(e.com + 0x30), d.f32(e.com + 0x34), d.f32(e.com + 0x38), d.f32(e.body + 0x20)).all { it.isFinite() } }
        if (odd != 0) add("crash", "EFEK_ANGKA", "${num(odd)} lapisan efek punya letak atau ukuran yang bukan angka.")
        E.els.size
    }
    private fun fewer(what: String, code: String, a: Any?, o: Any?, add: Add) { if (a is Count && o is Count && a.n < o.n) add("risk", code, "${num(a.n)} $what, aslinya ${num(o.n)}. Game bisa meminta yang sudah tidak ada.") }

    // -------------------------------------------------------------------------------------------- sounds
    /** the lists of streamed sounds (STRQ) in an ARC; what they say about a file is compared in checkTables() */
    class StrqInfo(val rows: List<Dspw.Row>)
    private fun checkStrq(d: ByteArray, add: Add): StrqInfo? = try { StrqInfo(Guard.strict { Dspw.readStrq(d) }) }
        catch (e: RuntimeException) { add("crash", "TABEL_SUARA", "Daftar suara rusak: ${why(e, d.size).removeSuffix(".")}."); null }
    private fun compareStrq(a: StrqInfo?, o: StrqInfo?, add: Add) {
        if (a == null || o == null) return
        val names = a.rows.mapTo(HashSet()) { it.name.lowercase() }; val gone = o.rows.filter { it.name.lowercase() !in names }
        if (gone.isNotEmpty()) add("risk", "SUARA_TABEL", "Daftar suara kehilangan ${gone.size} suara asli (${gone[0].name}).")
    }
    private class Loud(val peak: Double, val clip: Double)
    /** as loudness16() and a count of samples in a row at the end of the scale, a piece at a time */
    private fun loudOf(b: ByteArray): Loud {
        val d = Dspw.read(b); val x = ShortArray(Dspw.FRAME * 1024); var clip = 0; var top = 0
        for (c in d.channels) {
            val dec = d.decoder(c); var left = d.info.samples; var row = 0
            while (left > 0) {
                Guard.tick()
                val k = minOf(left, x.size.toLong()).toInt(); dec.read(x, 0, k)
                for (i in 0 until k) { val v = Math.abs(x[i].toInt()); if (v > top) top = v; if (v > 32700) { row++; if (row > 2) clip++ } else row = 0 }
                left -= k
            }
        }
        return Loud(20 * StrictMath.log10(maxOf(top * (1.0 / 32768), 1e-6)), clip.toDouble() / d.info.samples)
    }
    /** one streamed sound file (.dspw). orig: the game's own, or null. Returns what its head says */
    fun checkSound(data: ByteArray, orig: ByteArray?, add: Add): Dspw.Info? {
        val bad = Dspw.check(data)
        for (f in bad) add(f.level, f.code, "File suara: ${f.text.removeSuffix(".")}.")
        if (bad.any { it.level == "crash" }) return null
        val info = Dspw.info(data)!!; val o = Dspw.info(orig)
        if (o != null && (o.rate != info.rate || o.channels != info.channels)) add("risk", "SUARA_BEDA", "Suaranya ${info.rate} Hz ${info.channels} kanal, aslinya ${o.rate} Hz ${o.channels} kanal.")
        val l = loudOf(data)
        if (l.peak < -60) { if (orig == null || loudOf(orig).peak >= -60) add("info", "SUARA_HENING", "Suara ini hening. Kalau bukan sengaja, pilih filenya lagi di tab Suara.") }
        else if (l.clip > 0.001 && (orig == null || loudOf(orig).clip < l.clip)) add("info", "SUARA_PECAH", "Suara ini pecah di bagian yang keras. Turunkan volumenya di tab Suara, atau pakai rekaman yang lebih pelan.")
        return info
    }

    /** the reader of a member's type, or null when the studio can't read it */
    private fun readerOf(type: Int, d: ByteArray): ((ByteArray, Add) -> Any?)? = when (type) {
        ArcTypes.RMD -> ::checkRmd
        ArcTypes.TEX -> ::checkTex
        ArcTypes.PLT -> ::checkPlt
        ArcTypes.LMT -> ::checkLmt
        Lsp.TYPE -> ::checkLsp
        Mcl.TYPE -> ::checkMcl
        Captions.MSG_T -> ::checkMsg
        Captions.FNT_T -> { x, add -> counted("FNT_RUSAK", "Daftar huruf", x, add) { Captions.parseFnt(x).glyphs.size } }
        ArcTypes.EFL -> ::checkEfl
        ArcTypes.ECO -> { x, add -> counted("DAFTAR_EFEK", "Daftar efek", x, add) { Fx.readEco(x).size } }
        ArcTypes.MEF -> { x, add -> counted("PANGGILAN_EFEK", "Tabel panggilan efek", x, add) { Fx.readMef(x).size } }
        ArcTypes.EAN -> { x, add -> counted("GAMBAR_EFEK", "Tabel gambar efek", x, add) { Fx.readEan(x).size } }
        Dspw.STRQ_TYPE -> ::checkStrq
        else -> if (Xfs.isXfs(d)) ::checkXfs else if (Lds.isLds(d)) ::checkLds else null
    }
    private fun compare(type: Int, a: Any?, o: Any?, add: Add) {
        when (type) {
            ArcTypes.RMD -> compareRmd(a as RmdInfo, o as RmdInfo, add)
            ArcTypes.LMT -> compareLmt(a as LmtInfo?, o as LmtInfo?, add)
            Lsp.TYPE -> compareLsp(a as LspLayout?, o as LspLayout?, add)
            Captions.MSG_T -> fewer("teks", "MSG_HILANG", a, o, add)
            Captions.FNT_T -> fewer("huruf", "FNT_HILANG", a, o, add)
            ArcTypes.ECO -> fewer("efek", "EFEK_HILANG", a, o, add)
            ArcTypes.MEF -> fewer("panggilan efek", "EFEK_HILANG", a, o, add)
            ArcTypes.EAN -> fewer("kelompok gambar", "EFEK_HILANG", a, o, add)
            Dspw.STRQ_TYPE -> compareStrq(a as StrqInfo?, o as StrqInfo?, add)
            else -> if (a is XfsInfo && o is XfsInfo) compareXfs(a, o, add)
        }
    }
    private val quiet: Add = { _, _, _ -> }
    private fun magicOf(d: ByteArray): String = (0 until minOf(4, d.size)).joinToString("") { val c = d.u8(it); if (c > 32 && c < 127) c.toChar().toString() else if (c != 0) "?" else "" }.ifEmpty { "-" }

    class Look(val read: Boolean, val info: Any?)
    /** One member by its data. orig: the original member's data, or null (an added one). */
    fun checkMember(type: Int, data: ByteArray, orig: ByteArray?, add: Add): Look {
        if (data.isEmpty()) { add("crash", "KOSONG", "Isinya kosong (0 byte)."); return Look(true, null) }
        val typed = orig != null && orig.size >= 2 && orig[0].toInt() == 0 && orig.u8(1) > 32
        // the kind of data must stay what the game's loader for this type expects
        if (orig != null && orig.size >= 4 && !equalBytes(data.copyOf(minOf(4, data.size)), orig.copyOf(4)) && typed) {
            add("crash", "JENIS", "Isinya berjenis ${magicOf(data)}, aslinya ${magicOf(orig)}.")
            return Look(true, null)
        }
        val read = readerOf(type, data)
        if (read == null) {
            if (typed && data.size >= 6 && !equalBytes(data.copyOfRange(4, 6), orig!!.copyOfRange(minOf(4, orig.size), minOf(6, orig.size)))) add("crash", "VERSI", "Versi isinya berbeda dari aslinya.")
            val big = if (orig != null) "${num(data.size)} byte, aslinya ${num(orig.size)}" else "${num(data.size)} byte, member baru"
            add("risk", "TAK_DIPERIKSA", "Isinya tidak bisa diperiksa: belum ada pembaca untuk jenis ini ($big).")
            return Look(false, null)
        }
        val info = read(data, add)
        if (orig != null) compare(type, info, read(orig, quiet), add)
        return Look(true, info)
    }

    // -------------------------------------------------------------------------------------------- an ARC as a whole
    private fun short(p: String) = p.removePrefix("nativeWii/").removePrefix("rom/")
    private fun label(name: String, type: Int) = "$name (${typeName(type)})"
    private val ECO_NAME = Regex("^effect\\\\xls\\\\efl_pl\\d{3}$", RegexOption.IGNORE_CASE)
    /**
     * The merged ARC against the original one. info: member key -> checkMember's info of the changed members.
     * folder: the unpacked size of the largest original ARC in the same folder (0 = unknown).
     * shared: names of battle.arc, where effects find what their own ARC lacks (null = unknown, effects not checked).
     * mine: a file of an extra character, as the set of the pictures in his model file: his scene hands and head take them from
     * there, as the game's own hands take the general's. Its battle files don't share the game's heap: together they may take
     * 11,500 KB, a general of the disc takes 3,939 to 4,366 KB, so one file may well be a few hundred KB bigger.
     */
    fun checkArc(arc: Arc, orig: Arc?, info: Map<String, Look>, folder: Long, shared: Set<String>?, mine: Set<String>? = null, add: (String, String, String, String?) -> Unit) {
        val seen = HashSet<String>()
        var total = 0L
        for (m in arc.members) {
            val l = label(m.name, m.type)
            if (m.name.length >= 64) add("crash", "NAMA_PANJANG", "Nama ${m.name.length} huruf, paling banyak 63.", l)
            if (m.name.isEmpty()) add("crash", "NAMA_KOSONG", "Ada member tanpa nama.", null)
            if (m.name.any { it.code < 0x20 || it.code > 0x7e } || '/' in m.name) add("risk", "NAMA_ANEH", "Nama memakai huruf yang tidak dipakai game (garis pemisahnya harus \\).", l)
            if (m.key in seen) add("crash", "GANDA", "Ada dua member dengan nama dan jenis yang sama.", l)
            seen.add(m.key)
            total += m.size
        }
        if (arc.members.size > 0xFFFF) add("crash", "TERLALU_BANYAK", "${arc.members.size} member, paling banyak 65535.", null)
        for (m in orig?.members ?: emptyList()) if (m.key !in seen) add("risk", "DIHAPUS", "Member asli dihapus. Game crash bila masih memintanya.", label(m.name, m.type))
        val first = orig?.members?.sumOf { it.size.toLong() } ?: 0L
        if (orig != null && total > first) {
            val most = if (mine != null) first + (2 shl 20) else maxOf(first, folder); val said = if (mine != null) "paling banyak" else "yang terbesar di folder ini"
            if (if (mine != null) total > most else total > 1.1 * most) add("risk", "BESAR", "Setelah dibuka ${mb(total)}, aslinya ${mb(first)}, $said ${mb(most)}. Memori game bisa habis.", null)
            else if (total > 1.25 * first) add("info", "BESAR", "Setelah dibuka ${mb(total)}, aslinya ${mb(first)} ($said ${mb(most)}).", null)
        }
        // a character's effects: every one in the list there, every call and motion naming one that exists, pictures along
        val lists = if (shared != null) arc.members.filter { it.type == ArcTypes.ECO && ECO_NAME.matches(it.name) } else emptyList()
        if (lists.isNotEmpty() && arc.members.any { info.containsKey(it.key) && (it.type == ArcTypes.EFL || it.type == ArcTypes.ECO || it.type == ArcTypes.MEF || it.type == ArcTypes.LMT) }) for (l in lists) {
            val pl = l.name.takeLast(5).lowercase(); val motions = ArrayList<Fx.Motions>()
            if (Fx.ecoOf(arc, pl) == null || Fx.mefOf(arc, pl) == null) continue
            try {
                val own = Regex("(pl|wp)${pl.substring(2)}(?!\\d)", RegexOption.IGNORE_CASE)
                if (orig != null) for (m in arc.members) if (m.type == ArcTypes.LMT && info.containsKey(m.key) && own.containsMatchIn(m.name)) { val o = orig.get(m.name, m.type); motions.add(Fx.Motions(LmtDoc.read(m.data), o?.let { LmtDoc.read(it.data) })) }
                for (t in Fx.check(pl, arc, shared!!, motions, orig)) add("crash", "EFEK_PUTUS", "Efek: $t.", label(l.name, l.type))
            } catch (e: RuntimeException) { if (e is Stuck) throw e /* a broken member has its own finding */ }
        }
        // textures: what a changed model names, and what a changed texture needs
        fun has(name: String, type: Int) = "$name:${hex8(type)}" in seen
        for (m in arc.members) {
            val c = info[m.key]?.info ?: continue; val l = label(m.name, m.type)
            if (m.type == ArcTypes.RMD && c is RmdInfo) {
                val old = orig?.get(m.name, m.type)?.let { checkRmd(it.data, quiet).texPaths.toHashSet() } ?: emptySet<String>()
                for (p in c.texPaths) {
                    if (has(p, ArcTypes.TEX) || (mine != null && p in mine)) continue
                    if (p in old && orig!!.get(p, ArcTypes.TEX) == null) continue            // the original model also takes it from another ARC
                    add("risk", "TEKSTUR_HILANG", "Tekstur $p dipakai model ini, tapi tidak ada di file yang sama.", l)
                }
            } else if (c is XfsInfo) {
                for (p in c.fresh) if (arc.members.none { it.name == p }) add("risk", "SUMBER_HILANG", "Pengaturan ini sekarang meminta $p, yang tidak ada di file yang sama.", l)
            } else if (m.type == ArcTypes.TEX && c is TexInfo && Fmt.isPalette(c.fmt)) {
                val pl = arc.get(m.name, ArcTypes.PLT)
                if (pl == null) { if (orig == null || orig.get(m.name, m.type) == null || orig.get(m.name, ArcTypes.PLT) != null) add("crash", "PALET_HILANG", "Tekstur ${Fmt.NAME[c.fmt]} tanpa palet (PLT) dengan nama yang sama.", l); continue }
                val n = try { Guard.strict { Tex.parsePlt(pl.data) }.count } catch (e: RuntimeException) { continue }
                val top = if (c.levels.isNotEmpty()) topIndex(m.data, c) else 0
                if (top >= n) add("risk", "PALET_KURANG", "Gambarnya memakai warna nomor $top, paletnya hanya $n warna.", l)
            }
        }
    }

    // -------------------------------------------------------------------------------------------- Dolphin texture packs
    private fun crc32(d: ByteArray, a: Int, b: Int): Long { val c = java.util.zip.CRC32(); c.update(d, a, b - a); return c.value }
    private val PIC = Regex("tex1_(\\d+)x(\\d+)_.*?(?:_mip(\\d+))?\\.(png|dds)$", RegexOption.IGNORE_CASE)
    /** a picture of textures/: its size in memory (0 when broken) */
    fun checkPicture(name: String, d: ByteArray, add: Add): Long {
        val r = Reader(d)
        fun side(w: Long, h: Long): Boolean {
            if (w == 0L || h == 0L) { add("crash", "GAMBAR_UKURAN", "Ukuran gambar ${w}x$h."); return false }
            if (w > 16384 || h > 16384) { add("crash", "GAMBAR_UKURAN", "Gambar ${w}x$h lebih besar dari yang bisa dipakai kartu grafis."); return false }
            if (w > LIMIT_PACK_SIDE || h > LIMIT_PACK_SIDE) add("risk", "GAMBAR_UKURAN", "Gambar ${w}x$h terlalu besar untuk banyak HP.")
            return true
        }
        val m = PIC.find(name)
        if (m == null) add("info", "GAMBAR_NAMA", "Nama gambar bukan nama tekstur Dolphin; gambar ini tidak akan dipakai.")
        try {
            if (name.lowercase().endsWith(".dds")) {
                if (r.u32(0) != 0x44445320L) fail("tanda DDS tidak ada")
                fun le(o: Long): Long { r.need(o, 4, "kepala DDS"); return Integer.reverseBytes(d.s32(o.toInt())).toLong() and 0xFFFFFFFFL }
                if (le(4) != 124L || le(76) != 32L) fail("kepala DDS salah")
                val h = le(12); val w = le(16); val four = le(84); val mips = maxOf(1, le(28))
                if (!side(w, h)) return 0
                if (mips > 15) fail("$mips tingkat ukuran")
                val block = when (four) { 0x31545844L -> 8; 0x33545844L, 0x35545844L, 0x30315844L -> 16; else -> 0 }; val bits = le(88)
                if (block == 0 && bits == 0L) fail("jenis gambar DDS tidak dikenal")
                var a = w; var b = h; var mem = 0L
                for (i in 0 until mips) { mem += if (block != 0) (a + 3) / 4 * ((b + 3) / 4) * block else (a * bits + 7) / 8 * b; a = maxOf(1, a shr 1); b = maxOf(1, b shr 1) }
                val need = 128 + (if (four == 0x30315844L) 20 else 0) + mem
                if (need > d.size) fail("terpotong: butuh ${num(need)} byte, ada ${num(d.size)}")
                return mem
            }
            if (r.u32(0) != 0x89504E47L || r.u32(4) != 0x0D0A1A0AL) fail("bukan PNG")
            var p = 8L; var W = 0L; var H = 0L; var depth = 0; var ct = 0; var lace = 0; var done = false; var first = true
            val idat = java.io.ByteArrayOutputStream()
            while (p < d.size && !done) {
                val n = r.u32(p, "potongan"); val type = latin1Str(d, minOf(d.size.toLong(), p + 4).toInt(), minOf(d.size.toLong(), p + 8).toInt())
                r.need(p, 12 + n, "potongan $type")
                val q = p.toInt()
                if (crc32(d, q + 4, (p + 8 + n).toInt()) != r.u32(p + 8 + n)) fail("isi potongan $type rusak (CRC tidak cocok)")
                if (first && type != "IHDR") fail("tidak diawali IHDR")
                first = false
                if (type == "IHDR") { W = r.u32(p + 8); H = r.u32(p + 12); depth = r.u8(p + 16); ct = r.u8(p + 17); lace = r.u8(p + 20); if (!side(W, H)) return 0 }
                else if (type == "IDAT") idat.write(d, q + 8, n.toInt())
                else if (type == "IEND") done = true
                p += 12 + n
            }
            if (!done) fail("terpotong (akhir gambar tidak ada)")
            val ch = when (ct) { 0, 3 -> 1; 2 -> 3; 4 -> 2; 6 -> 4; else -> 0 }
            if (ch == 0 || depth !in listOf(1, 2, 4, 8, 16)) fail("jenis warna tidak dikenal")
            val raw = inflatedSize(idat.toByteArray())
            if (raw < 0) fail("isi gambar tidak bisa dibuka")
            if (lace == 0 && raw < ((W * ch * depth + 7) / 8 + 1) * H) fail("isi gambar lebih sedikit dari ukurannya")
            if (m != null) {
                val tw = m.groupValues[1].toLong(); val th = m.groupValues[2].toLong(); val k = m.groupValues[3].ifEmpty { "0" }.toLong().coerceAtMost(31).toInt()
                val w0 = maxOf(1, tw shr k); val h0 = maxOf(1, th shr k)
                if (W * h0 != H * w0) add("risk", "GAMBAR_BENTUK", "Gambar ${W}x$H, teksturnya ${m.groupValues[1]}x${m.groupValues[2]}: bentuknya berbeda.")
                else if (W % w0 != 0L) add("info", "GAMBAR_BENTUK", "Gambar ${W}x$H bukan kelipatan bulat tekstur ${m.groupValues[1]}x${m.groupValues[2]}.")
            }
            return W * H * 4
        } catch (e: RuntimeException) { add("risk", "GAMBAR_RUSAK", "Gambar rusak: ${why(e, d.size)}. Tekstur ini tidak akan tampil."); return 0 }
    }
    /** the unpacked size of a zlib stream, or -1 when it can't be opened (nothing is kept: a picture can be large) */
    private fun inflatedSize(z: ByteArray): Long {
        val inf = java.util.zip.Inflater(); val buf = ByteArray(65536); var n = 0L
        try {
            inf.setInput(z)
            while (!inf.finished()) { val k = inf.inflate(buf); if (k == 0 && (inf.needsInput() || inf.needsDictionary())) return -1; n += k }
            return n
        } catch (e: java.util.zip.DataFormatException) { return -1 } finally { inf.end() }
    }

    // -------------------------------------------------------------------------------------------- the package
    /** the package itself is broken: the app refuses it, so nothing reaches the game */
    private val PACKAGE = Regex("^(PAKET|PAKET_JALUR|FORMAT_BARU|MANIFEST|PATCH_RUSAK|HASIL_BEDA|SALINAN_BEDA|DITOLAK|BEDA_ASLI|TIDAK_ADA)$")
    private class Plain(re: String, val what: String, val todo: String, val level: String? = null) { val re = Regex(re) }
    /** what a finding means and what to do about it, without technical words */
    private val PLAIN = listOf(
        Plain("^BEDA_ASLI$", "Mod dibuat dari game yang sudah dipatch.", "Buat ulang dari game asli Jepang.", "crash"),
        Plain("^BEDA_ASLI$", "File game yang kamu buka bukan yang asli.", "Pilih RVZ/ISO asli Jepang, lalu periksa lagi.", "risk"),
        Plain("^BUTUH_GAME$", "Isi mod belum dibandingkan dengan game.", "Pilih file game untuk cek lengkap."),
        Plain("^FORMAT_BARU$", "File mod ini memakai format yang lebih baru dari pemeriksa ini.", "Perbarui Mod Studio, lalu periksa lagi. Filenya sendiri belum tentu salah."),
        Plain("^JALUR_PANJANG$", "Kode mod dan karakternya terlalu panjang. Game bisa macet di loading.", "Pendekkan ID mod dan ID karakternya (berdua paling banyak 21 huruf), lalu ekspor lagi. Levelnya di game mulai dari awal.", "crash"),
        Plain("^JALUR_PANJANG$", "Kode mod dan karakternya terlalu panjang, jadi sebagian filenya tidak pernah dilepas dari memori.", "Kalau mod ini belum dibagikan, pendekkan ID mod dan ID karakternya."),
        Plain(PACKAGE.pattern, "File mod rusak atau tidak lengkap.", "Ekspor ulang dari Mod Studio, lalu kirim lagi."),
        Plain("^RMD_JUMLAH_GAMBAR$", "Model punya bagian tambahan yang tidak muat di memori game.", "Mod ini dibuat dengan Mod Studio lama. Buat ulang aksesorinya di Mod Studio terbaru, lalu ekspor lagi.", "crash"),
        Plain("^RMD_(TULANG|BAGIAN)_HILANG$", "Ada tulang atau bagian model asli yang hilang.", "Coba serangan, ganti senjata, dan cutscene karakter ini."),
        Plain("^(RMD_BERAT|BESAR)$", "Poligon modelnya jauh lebih banyak dari aslinya, jadi memberatkan HP dengan RAM kecil.", "Kurangi dengan Ringankan di Mod Studio (tab Model 3D), atau coba di misi yang ramai."),
        Plain("^(TEKSTUR_HILANG|SUMBER_HILANG|RMD_TEKSTUR_LEPAS)$", "Ada tekstur atau file yang diminta mod, tapi tidak ikut di dalamnya.", "Tambahkan filenya, atau lihat hasilnya di game."),
        Plain("^RMD_", "Model 3D-nya rusak.", "Impor ulang modelnya, atau kembalikan ke model asli.", "crash"),
        Plain("^RMD_", "Model 3D-nya tidak biasa.", "Lihat bentuknya di game saat bergerak."),
        Plain("^(TEX_|PLT_|PALET_)", "Ada tekstur yang rusak atau salah ukuran.", "Impor ulang gambarnya, paling besar 1024x1024."),
        Plain("^GAMBAR_MEMORI$", "Gambar HD-nya terlalu banyak untuk sebagian HP.", "Kecilkan ukuran gambarnya."),
        Plain("^GAMBAR_", "Ada gambar HD yang rusak atau salah ukuran.", "Simpan ulang gambarnya sebagai PNG."),
        Plain("^LMT_KOSONG$", "Ada gerakan asli yang jadi kosong.", "Coba semua serangan karakter ini."),
        Plain("^LMT_", "Ada gerakan yang rusak.", "Impor ulang gerakannya, atau kembalikan ke yang asli.", "crash"),
        Plain("^LMT_", "Ada gerakan yang tidak biasa.", "Coba gerakan yang diubah di game."),
        Plain("^(MSG_|FNT_)", "Ada teks yang rusak atau hilang.", "Kembalikan teksnya ke yang asli, lalu ubah lagi."),
        Plain("^(LSP_|LDS_|MCL_|XFS_)", "Ada pengaturan, menu, atau adegan yang rusak.", "Kembalikan bagian itu ke yang asli, lalu ubah lagi.", "crash"),
        Plain("^(LSP_|LDS_|MCL_|XFS_)", "Ada pengaturan, menu, atau adegan yang tidak biasa.", "Buka bagian itu di game."),
        Plain("^(MACET|BERHENTI)$", "Ada data yang membuat pemeriksaan macet; game kemungkinan ikut macet.", "Kembalikan bagian itu ke yang asli."),
        Plain("^(SUARA_\\w+|TABEL_SUARA)$", "Ada file suara yang rusak.", "Ganti lagi suaranya di tab Suara Mod Studio, lalu ekspor lagi.", "crash"),
        Plain("^SUARA_TABEL$", "Panjang suaranya tidak cocok dengan daftar suara di game.", "Ganti lagi suaranya di tab Suara Mod Studio, lalu ekspor lagi: daftarnya ikut disesuaikan."),
        Plain("^SUARA_BEDA$", "Suara penggantinya memakai format yang berbeda dari aslinya.", "Ganti lagi suaranya di tab Suara Mod Studio, lalu ekspor lagi."),
        Plain("^SUARA_SAMBUNGAN$", "Sambungan ulang lagunya salah: terdengar bunyi \"tek\" setiap lagu berulang.", "Ganti lagi lagunya di tab Suara Mod Studio, lalu ekspor lagi."),
        Plain("^SUARA_", "Ada suara yang tidak biasa.", "Dengarkan suaranya di game."),
        Plain("^TAK_DIPERIKSA$", "Ada isi yang belum bisa dibaca pemeriksa ini.", "Mainkan bagian yang diubah."),
        Plain("^DIHAPUS$", "Mod menghapus file asli game.", "Mainkan bagian yang diubah."),
        Plain(".", "Ada file yang susunannya salah.", "Ekspor ulang dari Mod Studio, lalu kirim lagi.", "crash"),
        Plain(".", "Ada file yang tidak biasa.", "Mainkan bagian yang diubah."),
    )
    /**
     * The 3D models of a package that are far bigger than the original ones, from its mod.json alone, the heaviest first.
     * The mod library's rule (server/modlib/validate.py, heavy()).
     */
    fun heavyModels(manifest: Map<String, Any?>): List<HeavyModel> {
        val out = LinkedHashMap<String, HeavyModel>()
        for (f0 in manifest["files"] as? List<*> ?: emptyList<Any?>()) {
            val f = f0 as? Map<*, *> ?: continue
            if (f["kind"] != "arc") continue
            for (m0 in f["members"] as? List<*> ?: emptyList<Any?>()) {
                val m = m0 as? Map<*, *> ?: continue
                val src = (m["src_size"] as? Number)?.toDouble() ?: continue; val dst = (m["dst_size"] as? Number)?.toDouble() ?: continue
                if (m["type"].toString().lowercase() != "58a15856" || !(src > 0) || !(dst >= 3 * src) || dst - src < 150000) continue
                val model = m["member"].toString().substringAfterLast('\\'); val times = JsMath.round(10 * dst / src) / 10; val was = out[model]
                if (was == null) out[model] = HeavyModel(model, times, m["member"].toString(), arrayListOf(f["path"].toString()))
                else { was.paths.add(f["path"].toString()); was.times = maxOf(was.times, times) }
            }
        }
        return out.values.sortedWith { a, b -> Rmd.jsCmp(b.times - a.times) }
    }
    val TITLE = mapOf("crash" to "Akan crash", "risk" to "Perlu dicek", "ok" to "Aman")
    /** the result in one sentence, and at most four plain lines of what is wrong and what to do */
    fun answerOf(res: VerifyResult): Answer {
        val heavy = res.findings.filter { it.level != "info" }; val hard = heavy.filter { it.level == "crash" }
        val real = hard.filter { !PACKAGE.matches(it.code) }; val codes = heavy.mapTo(HashSet()) { it.code }
        val level = if (real.isNotEmpty()) "crash" else if (heavy.isNotEmpty()) "risk" else "ok"
        val text = if (real.isNotEmpty()) "Ada data rusak yang bisa menghentikan game."
            else if (hard.isNotEmpty()) (if ("FORMAT_BARU" in codes) "File mod ini belum bisa diperiksa di sini." else "File mod ini tidak bisa dipasang.")
            else if (codes.size == 1 && "BUTUH_GAME" in codes) "Filenya utuh, tapi isinya baru bisa dicek penuh dengan file game."
            else if ("BEDA_ASLI" in codes) "File game yang dipakai bukan yang asli, jadi belum semua bisa dicek."
            else if (heavy.isNotEmpty()) "Tidak ada yang pasti membuat crash, tapi coba dulu di game." else "Tidak ditemukan penyebab crash yang dikenal."
        val list = ArrayList<Advice>()
        for (f in hard.ifEmpty { heavy }) {
            if (f.code == "BUTUH_GAME" && codes.size == 1) continue        // the sentence says it already
            val p = PLAIN.first { it.re.containsMatchIn(f.code) && (it.level == null || it.level == f.level) }
            if (list.none { it.what == p.what }) list.add(Advice(p.what, p.todo))
        }
        return Answer(level, TITLE.getValue(level), text, list.take(4), maxOf(0, list.size - 4))
    }
    private val RANK = mapOf("crash" to 0, "risk" to 1, "info" to 2)
    fun verdictOf(findings: List<Finding>) = if (findings.any { it.level == "crash" }) "crash" else if (findings.any { it.level == "risk" }) "risk" else "ok"
    fun sortFindings(list: List<Finding>) = list.sortedBy { RANK.getValue(it.level) }

    /** the zip's own table: total unpacked size, names and CRCs, before anything is unpacked */
    private class ZipTable(val total: Long, val names: List<String>, val crc: Map<String, Long>)
    private fun zipTable(b: ByteArray): ZipTable? {
        fun le16(o: Int) = (if (o < b.size) b.u8(o) else 0) or ((if (o + 1 < b.size) b.u8(o + 1) else 0) shl 8)
        fun le32(o: Int) = (le16(o) or (le16(o + 2) shl 16)).toLong() and 0xFFFFFFFFL
        var e = b.size - 22
        while (e >= 0 && le32(e) != 0x06054B50L) e--
        if (e < 0) return null
        var p = le32(e + 16); var total = 0L; val names = ArrayList<String>(); val crc = LinkedHashMap<String, Long>()
        for (i in 0 until le16(e + 10)) {
            if (p + 46 > b.size || le32(p.toInt()) != 0x02014B50L) break
            val q = p.toInt(); val n = le16(q + 28)
            val name = String(b, q + 46, minOf(n, b.size - q - 46), Charsets.UTF_8)
            names.add(name); crc[name] = le32(q + 16); total += le32(q + 24)
            p += 46L + n + le16(q + 30) + le16(q + 32)
        }
        return ZipTable(total, names, crc)
    }
    private val UNSAFE = Regex("^[/\\\\]|^[a-z]:|\\\\|(^|/)\\.\\.(/|$)", RegexOption.IGNORE_CASE)
    private val BLANK = Regex("^(name|version|author) kosong$")
    private val TYPE_HEX = Regex("^[0-9a-f]{8}$", RegexOption.IGNORE_CASE)
    private fun whole(v: Any?): Long? = (v as? Number)?.toDouble()?.let { if (it == Math.floor(it) && !it.isInfinite()) it.toLong() else null }
    private fun jsStr(v: Any?): String = when (v) { null -> ""; is String -> v; is Double -> jsNum(v); is Boolean -> v.toString(); else -> v.toString() }

    private val SCENE_FILE = Regex("^(.*/pl\\d{3})_ev_(?:face|hand)(_2p)?\\.arc$")
    /** the pictures of an extra character's model file, for his scene hands and head */
    private fun modelPictures(files: Map<String, ByteArray>, path: String): Set<String> {
        val m = SCENE_FILE.find(path) ?: return emptySet(); val d = files["${m.groupValues[1]}_model${m.groupValues[2]}.arc"] ?: return emptySet()
        return try { Arc.parse(d).members.filter { it.type == ArcTypes.TEX }.mapTo(HashSet()) { it.name } } catch (e: RuntimeException) { emptySet() }
    }
    /** the general the character is made from whose folder holds `path` */
    private fun baseOf(man: Map<String, Any?>, path: String): Int {
        val c = (man["characters"] as? List<*>)?.firstOrNull { path.startsWith("${Sb3umod.ROSTER_DIR}${man["id"]}/${(it as? Map<*, *>)?.get("id")}/") } as? Map<*, *>
        return whole(c?.get("base"))?.toInt() ?: -1
    }
    private val PARTNER = Regex("^\\s*default_ally\\s*=\\s*(\\d{1,3})\\s*$"); private val NOTE = Regex("^\\s*#"); private val LINES = Regex("\r?\n")
    /** a moveset file that only names the partner who comes along: default_ally = 0..108 (the game's list of partners) */
    private fun onlyPartner(d: ByteArray): Boolean {
        val l = latin1Str(d).split(LINES).filter { it.isNotBlank() && !NOTE.containsMatchIn(it) }
        return l.size == 1 && PARTNER.find(l[0])?.let { it.groupValues[1].toInt() < 109 } == true
    }
    private val SAID_BELOW = Regex(": (member .* tercantum dua kali|nama member kosong atau terlalu panjang)$")

    /** what a run tells its watcher while it goes on */
    class Watch(val onProgress: (String) -> Unit = {}, val onFinding: (Finding) -> Unit = {}, val onStart: (VerifyResult) -> Unit = {}, val reading: (Boolean) -> Unit = {})

    @Suppress("UNCHECKED_CAST")
    fun verifyPackage(bytes: ByteArray, game: Game?, w: Watch = Watch()): VerifyResult {
        if (game != null && game.original == false) throw IllegalArgumentException("Game yang dibuka \"${game.known ?: "bukan dump asli"}\". Pemeriksaan butuh dump asli Jepang (RVZ/ISO yang belum dipatch).")
        val findings = ArrayList<Finding>(); val byKey = HashMap<String, Finding>(); val unknown = java.util.TreeSet<String>()
        fun put(level: String, code: String, text: String, where: String = "", group: String = where) {
            val k = "$level\n$code\n$text\n$group"; val f = byKey[k]
            if (f != null) { if (f.where != where) f.also++; w.onFinding(f); return }
            val n = Finding(level, code, where, text); byKey[k] = n; findings.add(n); w.onFinding(n)
        }
        val res = VerifyResult(sha256Hex(bytes)); val checked = res.checked
        fun finish(): VerifyResult { res.findings = sortFindings(findings); res.verdict = verdictOf(findings); res.unknown = unknown.toList(); return res }
        fun <T> fromGame(fn: () -> T): T { w.reading(true); try { return fn() } finally { w.reading(false) } }
        w.onStart(res)

        // ---- the zip and mod.json
        w.onProgress("Membuka paket")
        val table = zipTable(bytes)
        if (table == null) { put("crash", "PAKET", "Ini bukan paket .sb3umod (zip rusak atau terpotong)."); return finish() }
        if (table.total > LIMIT_ZIP) { put("crash", "PAKET", "Isi paket ${mb(table.total)} setelah dibuka, paling banyak ${mb(LIMIT_ZIP)}."); return finish() }
        for (n in table.names) if (UNSAFE.containsMatchIn(n)) put("crash", "PAKET_JALUR", "Nama file di dalam paket tidak aman: $n")
        val zf = try { Fflate.unzip(bytes) } catch (e: Exception) { put("crash", "PAKET", "Paket tidak bisa dibuka (zip rusak)."); return finish() }
        for ((n, c) in table.crc) { val f = zf[n] ?: continue; if (crc32(f, 0, f.size) != c) { put("crash", "PAKET", "Isi $n rusak (CRC tidak cocok)."); return finish() } }
        val man0 = try { Json.parse(String(zf["mod.json"] ?: ByteArray(0), Charsets.UTF_8)) } catch (e: RuntimeException) { put("crash", "PAKET", "mod.json tidak ada atau rusak."); return finish() }
        if (man0 !is Map<*, *>) { put("crash", "PAKET", "mod.json kosong."); return finish() }
        val man = man0 as Map<String, Any?>
        res.id = jsStr(man["id"]).take(200); res.name = jsStr(man["name"]).take(200); res.version = jsStr(man["version"]).take(200); res.author = jsStr(man["author"]).take(200)
        w.onStart(res)
        // a format this studio doesn't know: said as it is, and nothing else is judged by rules that may be old
        val format = whole(man["format_version"])
        if (format != null && format > Sb3umod.FORMAT_VERSION) {
            put("crash", "FORMAT_BARU", "Paket ini memakai format $format. Pemeriksa ini mengenal format 1 sampai ${Sb3umod.FORMAT_VERSION}.")
            return finish()
        }
        val errs = (try { Sb3umod.checkManifest(man, zf.keys) } catch (e: RuntimeException) { listOf(why(e)) }).filter { !SAID_BELOW.containsMatchIn(it) }      // said below, member by member
        val blank = errs.filter { BLANK.matches(it) }                         // the data can still be checked
        for (e in errs.take(20)) put(if (e in blank) "risk" else "crash", "MANIFEST", "mod.json: $e.")
        if (errs.size > blank.size) return finish()
        // the game's own room for a file's name; 64 letters end on a byte that is 0 anyway
        val long = Sb3umod.longNames(man).filter { it.letters > Sb3umod.NAME_LETTERS + 1 }
        long.firstOrNull()?.let { put(if (it.letters >= Sb3umod.NAME_BREAKS) "crash" else "risk", "JALUR_PANJANG", "Nama ${long.size} file terlalu panjang untuk game: sampai ${it.letters} huruf, paling banyak ${Sb3umod.NAME_LETTERS}. ID mod dan ID karakter bersama-sama paling banyak ${Sb3umod.IDS_LETTERS} huruf.", short(it.path)) }
        val requires = man["requires"] as? List<Any?> ?: emptyList()
        if (requires.isNotEmpty()) put("info", "BUTUH_MOD", "Butuh mod lain (${requires.joinToString(", ") { jsStr(it) }}). Yang diperiksa hanya mod ini sendiri.")

        // ---- every op against the original disc (without a game: what the package itself shows)
        fun form(o: Map<String, Any?>): String {                              // a diff's own form: decoded onto an empty original of the right size
            val src = whole(o["src_size"])
            if (src == null || src < 0 || src > LIMIT_MEMBER) return "ukuran asalnya salah"
            try { Vcdiff.decode(ByteArray(src.toInt()), zf[o["payload"]]!!, whole(o["dst_size"])!!.toInt()) } catch (e: RuntimeException) { val t = why(e); if ("window checksum" !in t) return t }
            return ""
        }
        class Seen(val list: List<Triple<String, String, String>>, val look: Look)
        val cache = HashMap<String, Seen>()                                   // content -> its findings: copies of a member are checked once
        val arcs = HashMap<String, Arc?>(); val changed = HashMap<String, HashMap<String, Look>>()
        class SoundIn(val info: Dspw.Info?, val orig: Dspw.Info?)
        val soundsIn = LinkedHashMap<String, SoundIn>()
        var failed = false
        class Got(val data: ByteArray?, val disc: Boolean = false)
        val pieces = HashMap<String, Arc?>()                                  // the disc files that `copy` names
        fun op(o: Map<String, Any?>, src: ByteArray?, where: String): Got? {
            val kind = o["op"]; val dst = whole(o["dst_size"])
            if (!(dst != null && dst >= 0) && kind != "remove") { put("crash", "MANIFEST", "Ukuran hasil di mod.json salah.", where); return null }
            if (game == null && kind != "add") {
                res.needGame = true
                if (kind == "remove") return Got(null)
            } else if (kind != "add") {
                if (src == null) { put("crash", "TIDAK_ADA", "Yang diubah mod ini tidak ada di disc asli.", where); return null }
                if (src.size.toLong() != whole(o["src_size"]) || sha1Hex(src) != o["src_sha1"]) {
                    if (game!!.original == true) put("crash", "BEDA_ASLI", "Mod dibuat dari file yang bukan disc asli Jepang; aplikasi akan menolaknya.", where)
                    else put("risk", "BEDA_ASLI", "File di game yang kamu buka berbeda dari yang dipakai pembuat mod. Buka disc asli (RVZ/ISO) untuk memastikan; bagian ini belum diperiksa.", where)
                    return null
                }
            }
            if (kind == "remove") return Got(null)
            (o["copy"] as? Map<String, Any?>)?.let { c ->                          // a piece of the player's disc under another name
                if (game == null) { res.needGame = true; return Got(null) }
                val d = fromGame { Sb3umod.discPiece(game, c, pieces) }
                if (d != null && d.size.toLong() == dst && sha1Hex(d) == o["dst_sha1"]) return Got(d, true)
                if (game.original == true) put("crash", "SALINAN_BEDA", "Mod ini memakai bagian game ${short(c["path"] as String)} › ${c["member"]}, tapi di disc asli tidak ada atau berbeda; aplikasi akan menolaknya.", where)
                else put("risk", "BEDA_ASLI", "File di game yang kamu buka berbeda dari yang dipakai pembuat mod. Buka disc asli (RVZ/ISO) untuk memastikan; bagian ini belum diperiksa.", where)
                return null
            }
            if (dst!! > LIMIT_MEMBER) { put("crash", "UKURAN", "Hasilnya ${mb(dst)}, terlalu besar untuk memori Wii.", where); return null }
            if (game == null && kind == "patch") { val e = form(o); if (e.isNotEmpty()) { put("crash", "PATCH_RUSAK", "Data selisihnya rusak: $e", where); return null }; return Got(null) }
            val pay = zf[o["payload"]]!!
            val data = try { if (kind == "patch") Vcdiff.decode(src!!, pay, dst.toInt()) else pay } catch (e: RuntimeException) { put("crash", "PATCH_RUSAK", "Data selisihnya rusak: ${why(e, pay.size)}", where); return null }
            if (data.size.toLong() != dst || sha1Hex(data) != o["dst_sha1"]) { put("crash", "HASIL_BEDA", "Hasilnya tidak cocok dengan yang tertulis di mod.json (paket rusak).", where); return null }
            return Got(data)
        }
        fun look(type: Int, name: String, data: ByteArray, src: ByteArray?, where: String): Look {
            val key = "${typeName(type)}:$name:${sha1Hex(data)}:${src?.let { sha1Hex(it) } ?: ""}"
            val c = cache.getOrPut(key) {
                val list = ArrayList<Triple<String, String, String>>()
                val r = checkMember(type, data, src) { l, k, t -> list.add(Triple(l, k, t)) }
                if (!r.read) unknown.add(typeName(type))
                Seen(list, r)
            }
            for ((l, k, t) in c.list) put(l, k, t, where, name)
            checked.members++; checked.byType[typeName(type)] = (checked.byType[typeName(type)] ?: 0) + 1
            return c.look
        }
        val files = man["files"] as? List<Map<String, Any?>> ?: emptyList()
        for (f in files) {
            val path = f["path"] as String; val where = short(path)
            val od = if (game != null) fromGame { game.read(f["from"] as? String ?: path) } else null      // an extra character's copy of its general's file is measured against the file it is made from
            checked.files++
            w.onProgress(where)
            val os = whole(f["orig_size"])
            if (game != null && os != null && os >= 0 && (od == null || od.size.toLong() != os)) {
                if (od == null) put("crash", "TIDAK_ADA", "File ini tidak ada di disc asli.", where)
                else if (game.original == true) put("crash", "BEDA_ASLI", "Ukuran file ini di disc asli berbeda; aplikasi akan menolak mod ini.", where)
                else put("risk", "BEDA_ASLI", "File di game yang kamu buka berbeda dari disc asli. Buka disc asli (RVZ/ISO) untuk memastikan; file ini belum diperiksa.", where)
                failed = true; continue
            }
            if (f["kind"] == "arc") {
                if (od == null && game != null) { put("crash", "TIDAK_ADA", "File ini tidak ada di disc asli.", where); failed = true; continue }
                val oa = if (od != null) try { Arc.parse(od) } catch (e: RuntimeException) { put("crash", "ARC_RUSAK", "File aslinya bukan ARC yang bisa dibaca: ${why(e, od.size)}", where); failed = true; continue } else Arc()
                arcs[path] = oa
                val info = HashMap<String, Look>(); val once = HashSet<String>()
                changed[path] = info
                for (o in f["members"] as? List<Map<String, Any?>> ?: emptyList()) {
                    val member = o["member"]; val hex = o["type"] as? String ?: ""; val ok = TYPE_HEX.matches(hex); val type = if (ok) hex.toLong(16).toInt() else 0
                    val at = "$where › ${jsStr(member)} (${typeName(type)})"
                    w.onProgress(at)
                    if (member !is String || !ok) { put("crash", "MANIFEST", "Nama atau jenis member di mod.json salah.", at); failed = true; continue }
                    if (member.length >= 64) { put("crash", "NAMA_PANJANG", "Nama ${member.length} huruf, paling banyak 63.", at); failed = true; continue }
                    val k = member + ":" + hex8(type)
                    if (k in once) put("crash", "GANDA", "Mod mengubah member ini dua kali di file yang sama.", at)
                    once.add(k)
                    val om = oa.get(member, type); val r = op(o, om?.data, at)
                    if (r == null) { failed = true; continue }
                    if (r.data == null) continue
                    if (type !in GAME_TYPES && om == null) put("risk", "JENIS_ASING", "Jenis ini tidak dipakai di game mana pun di disc asli; game mungkin tidak bisa memuatnya.", at)
                    info[k] = look(type, member, r.data, if (r.disc) r.data else om?.data, at)       // a piece of the disc is the game's own work: measured against itself
                }
            } else {
                val r = op(f, if (f["op"] == "add") null else od, where)
                if (r == null) { failed = true; continue }
                if (r.data == null && !(game != null || f["op"] == "remove")) continue
                if (r.data == null) { put("risk", "DIHAPUS", "File asli dihapus. Game crash bila masih memintanya.", where); continue }
                if (path.lowercase().endsWith(".arc")) {
                    // a whole ARC: every member that differs from the original one's
                    val na: Arc; val oa: Arc?
                    try { na = Arc.parse(r.data); oa = od?.let { Arc.parse(it) } } catch (e: RuntimeException) { put("crash", "ARC_RUSAK", "File ARC rusak: ${why(e, r.data.size)}", where); continue }
                    val info = HashMap<String, Look>()
                    arcs[path] = oa; changed[path] = info
                    for (m in na.members) {
                        val at = "$where › ${label(m.name, m.type)}"; val om = oa?.get(m.name, m.type)
                        w.onProgress(at)
                        val data = try { m.data } catch (e: RuntimeException) { put("crash", "ARC_RUSAK", "Isi member tidak bisa dibuka: ${why(e)}", at); continue }
                        if (om != null && equalBytes(om.data, data)) continue
                        info[m.key] = look(m.type, m.name, data, om?.data, at)
                    }
                } else {
                    val ext = Regex("\\.([^./]+)$").find(path)?.groupValues?.get(1)?.lowercase() ?: ""
                    if (ext == "dspw" || Dspw.isDspw(r.data)) {
                        soundsIn[path] = SoundIn(checkSound(r.data, od) { l, c, t -> put(l, c, t, where) }, Dspw.info(od))
                        checked.members++; checked.byType["suara"] = (checked.byType["suara"] ?: 0) + 1
                        continue
                    }
                    // a character's file with its partner and its mixed skills, every line as the character creator writes it; any other moveset has no reader here
                    if (path.endsWith("/moveset.toml") && path.startsWith(Sb3umod.ROSTER_DIR) && (onlyPartner(r.data) || Moves.parse(latin1Str(r.data), baseOf(man, path)) != null)) { checked.members++; checked.byType["toml"] = (checked.byType["toml"] ?: 0) + 1; continue }
                    if (ext == "tex") look(ArcTypes.TEX, where, r.data, od, where)
                    else look(0, where, r.data, od, where)
                    unknown.remove("00000000")
                    if (ext != "tex") unknown.add(".$ext")
                }
            }
        }

        // ---- sounds against the lists that name them: size, length, rate and loop points must be those of the file
        fun said(v: List<Long>) = "${num(v[1])} sampel, ${num(v[0])} byte${if (v[4] != 0L) ", ulang ${num(v[3])}-${num(v[4])}" else ""}"
        /** the changed rows of a merged ARC against the files they name */
        fun checkTables(arc: Arc, oa: Arc?, where: String) {
            for (m in arc.members) {
                if (m.type != Dspw.STRQ_TYPE) continue
                val om = oa?.get(m.name, m.type); if (om != null && equalBytes(om.data, m.data)) continue
                val rows: List<Dspw.Row>; val before: Map<String, List<Long>>
                try { rows = Dspw.readStrq(m.data); before = if (om != null) Dspw.readStrq(om.data).associate { it.name.lowercase() to it.values } else emptyMap() } catch (e: RuntimeException) { continue }       // has its own finding
                for (r in rows) {
                    val p = Dspw.streamPath(r.name)
                    if (before[r.name.lowercase()] == r.values || p in soundsIn) continue                     // a replaced file is looked at below
                    val info = fromGame { Dspw.info(game!!.peek(listOf(p), Dspw.PEEK)[p]) }
                    if (info == null) put("risk", "SUARA_TABEL", "Daftar suara menyebut ${r.name}, yang tidak ada di game.", "$where › ${m.name}")
                    else if (r.values != Dspw.strqValues(info)) put("risk", "SUARA_TABEL", "Daftar suara menulis ${said(r.values)} untuk ${r.name}, filenya ${said(Dspw.strqValues(info))}.", "$where › ${m.name}")
                }
            }
        }
        /** a replaced file against the lists: the two song lists, and for the rest the original file (all lists agree with it) */
        fun checkSoundLists(merged: Map<String, ByteArray>) {
            for ((path, s) in soundsIn) {
                val v = Dspw.strqValues(s.info ?: continue); val where = short(path); val name = Dspw.streamName(path).lowercase()
                if ("/stream/bgm/" !in path) {
                    val o = s.orig?.let { Dspw.strqValues(it) }
                    if (o != null && o != v) put("risk", "SUARA_TABEL", "Panjangnya berbeda dari aslinya (${said(v)}; aslinya ${said(o)}). Daftar suara di file game lain masih memakai panjang asli.", where)
                    continue
                }
                for (p in SoundList.MUSIC_TABLES) {
                    val d = merged[p] ?: fromGame { game!!.read(p) } ?: continue
                    for (m in Arc.parse(d).members) {
                        if (m.type != Dspw.STRQ_TYPE) continue
                        val rows = try { Dspw.readStrq(m.data) } catch (e: RuntimeException) { continue }        // has its own finding
                        for (r in rows) if (r.name.lowercase() == name && r.values != v) put("risk", "SUARA_TABEL", "Lagunya ${said(v)}, tapi daftar lagu di ${short(p)} menulis ${said(r.values)}.", where)
                    }
                }
            }
        }

        // ---- the merged files, as the app builds them
        if (res.needGame) put("risk", "BUTUH_GAME", "Isi yang diubah belum dibandingkan dengan game asli; baru susunan paketnya yang diperiksa.")
        if (game != null && !failed && files.isNotEmpty()) {
            w.onProgress("Menggabungkan dengan file asli")
            var out: Sb3umod.Applied? = null
            try {
                val lower = fromGame { Sb3umod.skinBase(game, man) }                // a skin goes onto the character it changes
                val alone = LinkedHashMap(man); alone["requires"] = lower.map { it.id }; alone["conflicts"] = emptyList<Any?>(); alone["bases"] = emptyMap<String, Any?>()
                out = Sb3umod.applyPackages(game, lower + Sb3umod.Package(alone, zf, res.sha256))
                if (out.refused.isNotEmpty()) { put("crash", "DITOLAK", "Mod ditolak saat dipasang: ${out.refused[0].second}."); out = null }
            } catch (e: RuntimeException) { put("crash", "DITOLAK", "Mod tidak bisa dipasang: ${why(e)}."); out = null }
            if (out != null) checkSoundLists(out.files)
            val largest = HashMap<String, Long>()
            var shared: Set<String>? = null
            for ((path, data) in out?.files ?: emptyMap()) {
                if (!path.lowercase().endsWith(".arc") || !changed.containsKey(path)) continue
                val where = short(path)
                w.onProgress(where)
                val arc = try { Arc.parse(data).also { a -> for (m in a.members) if (m.data.size != m.size) throw IllegalArgumentException(m.name) } } catch (e: RuntimeException) { put("crash", "ARC_RUSAK", "File hasil gabungan rusak: ${why(e, data.size)}", where); continue }
                val dir = path.substringBeforeLast('/'); val oa = arcs[path]
                val grown = oa != null && arc.members.sumOf { it.size.toLong() } > oa.members.sumOf { it.size.toLong() }
                if (grown && !largest.containsKey(dir)) largest[dir] = fromGame {
                    val list = game.list(dir).filter { !it.second && it.first.lowercase().endsWith(".arc") }.map { "$dir/${it.first}" }
                    game.heads(list) { i, n -> w.onProgress("Ukuran file di ${short(dir)}: $i/$n") }.values.maxOfOrNull { rows -> rows.sumOf { it.third.toLong() } } ?: 0L
                }
                if (shared == null && arc.members.any { it.type == ArcTypes.ECO }) shared = fromGame { game.head("nativeWii/rom/battle.arc")?.mapTo(HashSet()) { it.first } }
                checkTables(arc, oa, where)
                checkArc(arc, oa, changed.getValue(path), largest[dir] ?: 0L, shared, if (path.startsWith(Sb3umod.ROSTER_DIR)) modelPictures(out!!.files, path) else null) { l, c, t, m -> put(l, c, t, if (m != null) "$where › $m" else where, m ?: where) }
            }
        }

        // ---- the texture pack and the rest
        var mem = 0L
        for ((n, d) in zf) {
            if (n.endsWith("/") || n == "mod.json" || n.startsWith("payload/")) continue
            if (n.startsWith("textures/")) { w.onProgress(n); mem += checkPicture(n, d) { l, c, t -> put(l, c, t, n) }; checked.textures++ }
            else if (n == "preview.jpg") { if (!(d.size > 1 && d.u8(0) == 0xFF && d.u8(1) == 0xD8)) put("info", "PREVIEW", "preview.jpg bukan gambar JPEG.", n) }
            else put("info", "FILE_LAIN", "File ini tidak dipakai aplikasi.", n)
        }
        if (mem > LIMIT_PACK_BYTES) put("risk", "GAMBAR_MEMORI", "Semua gambar tekstur butuh ${mb(mem)} memori bila terpakai bersamaan; HP bisa kehabisan memori.")
        w.onProgress("Selesai")
        return finish()
    }

    // -------------------------------------------------------------------------------------------- the report
    /** the result as text, for the review notes of the mod portal */
    fun reportText(res: VerifyResult, whenIso: String): String {
        val v = answerOf(res); val L = ArrayList<String>(); val word = mapOf("crash" to "CRASH", "risk" to "RISIKO", "info" to "INFO")
        L.add("${v.title}: ${v.text}")
        for (q in v.list) L.add("- ${q.what} ${q.todo}")
        if (v.more > 0) L.add("- dan ${v.more} hal lain di bawah.")
        L.add("")
        L.add("Mod: ${res.name.ifEmpty { "-" }} (${res.id.ifEmpty { "-" }}) ${res.version}".trim())
        L.add("SHA-256 paket: ${res.sha256}")
        val c = res.checked
        L.add("Diperiksa: ${c.files} file, ${c.members} member${if (c.byType.isNotEmpty()) " (" + c.types().entries.joinToString(", ") { "${it.key} ${it.value}" } + ")" else ""}${if (c.textures > 0) ", ${c.textures} gambar tekstur" else ""}.")
        if (res.unknown.isNotEmpty()) L.add("Tidak bisa dibaca isinya: ${res.unknown.joinToString(", ")}.")
        if (!res.complete) L.add("Pemeriksaan BERHENTI sebelum selesai.")
        L.addAll(details(res).let { if (it.isEmpty()) it else listOf("", "Rincian teknis:") + it })
        L.add("")
        L.add("Verifier Mod Studio, $whenIso UTC")
        return L.joinToString("\n")
    }
    fun details(res: VerifyResult): List<String> {
        val word = mapOf("crash" to "CRASH", "risk" to "RISIKO", "info" to "INFO")
        return res.findings.map { f -> "[${word[f.level]}] ${if (f.where.isNotEmpty()) f.where + ": " else ""}${f.text}${if (f.also > 0) " (juga di ${f.also} salinan lain)" else ""} {${f.code}}" }
    }
}

/**
 * The verifier in its own thread with a time limit (verify-run.js): when it stops moving for `timeout` ms (not counting
 * the time the game's files are being read), the place it was at becomes a crash finding: the game would most likely
 * hang on that data as well.
 */
object VerifyRun {
    fun run(bytes: ByteArray, game: Game?, timeout: Long = 60000, onProgress: (String) -> Unit = {}, check: (Verify.Watch) -> VerifyResult = { Verify.verifyPackage(bytes, game, it) }): VerifyResult {
        val lock = Object(); val seen = LinkedHashSet<Finding>()
        var at = ""; var head: VerifyResult? = null; var reading = 0; var moved = System.nanoTime(); var over = false
        var result: VerifyResult? = null; var error: Throwable? = null
        fun step(fn: () -> Unit) = synchronized(lock) { if (!over) { moved = System.nanoTime(); fn() } }
        val watch = Verify.Watch({ step { at = it }; onProgress(it) }, { f -> step { seen.add(f) } }, { r -> step { head = r } }, { on -> step { reading += if (on) 1 else -1 } })
        // a deep stack: the web's readers recurse over the objects of a parameter file
        val t = Thread(null, {
            try { val r = check(watch); synchronized(lock) { result = r; lock.notifyAll() } }
            catch (e: Throwable) { synchronized(lock) { error = e; lock.notifyAll() } }
        }, "verify", 4L shl 20)
        t.isDaemon = true
        t.start()
        fun partial(code: String, text: String): VerifyResult {
            val f = Finding("crash", code, at, text); val h = head; val r = VerifyResult(h?.sha256 ?: ""); val list = seen.toList() + f
            if (h != null) { r.id = h.id; r.name = h.name; r.version = h.version; r.author = h.author }
            r.findings = Verify.sortFindings(list); r.verdict = Verify.verdictOf(list); r.complete = false
            return r
        }
        val stuck = "Pemeriksaan macet di data ini (lebih dari ${JsMath.roundI(timeout / 1000.0)} detik tanpa kemajuan). Game kemungkinan ikut macet saat memuatnya."
        synchronized(lock) {
            try {
                while (result == null && error == null) {
                    lock.wait(maxOf(50, minOf(500, timeout / 4)))
                    if (result == null && error == null && reading == 0 && System.nanoTime() - moved > timeout * 1_000_000) { over = true; t.interrupt(); return partial("MACET", stuck) }
                }
            } catch (e: InterruptedException) { over = true; t.interrupt(); throw e }
            over = true
            result?.let { return it }
            when (val e = error!!) {
                is Stuck -> return partial("MACET", stuck)
                is OutOfMemoryError, is StackOverflowError -> return partial("BERHENTI", "Pemeriksaan berhenti di data ini (${if (e is OutOfMemoryError) "memori tidak cukup" else "susunannya terlalu dalam"}). Datanya mungkin meminta memori jauh lebih besar dari yang wajar.")
                else -> throw e
            }
        }
    }
}
