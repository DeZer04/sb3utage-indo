// "Semua Tekstur" without its UI (alltex.js): every texture of the disc from the ARC tables (cached per disc), the
// filters, a texture's detail, and its edits: PNG in (HD or the game's size), recolour (whole / similar colour),
// revert. An edit of the same size goes into the ARC member; every edit is also kept for the HD pack.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Dolphin
import io.github.dezer04.sb3umodstudio.core.Fmt
import io.github.dezer04.sb3umodstudio.core.Paint
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.TexIndex
import io.github.dezer04.sb3umodstudio.core.TexIndexData
import io.github.dezer04.sb3umodstudio.core.TexInfo
import io.github.dezer04.sb3umodstudio.core.sha1Hex
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.text.NumberFormat
import java.util.Locale

/** the index cache file (IndexedDB texindex in the web): one file per disc, named by its key */
object TexIndexCache {
    private const val MAGIC = 0x53423349           // "SB3I"
    fun file(dir: File, key: String): File = File(dir, "texindex-" + sha1Hex(key.toByteArray()).take(16) + ".bin")
    fun read(f: File, key: String): TexIndexData? = try {
        DataInputStream(f.inputStream().buffered(1 shl 16)).use { d ->
            if (d.readInt() != MAGIC || d.readUTF() != key) return null
            val arcs = List(d.readInt()) { d.readUTF() }; val names = List(d.readInt()) { d.readUTF() }
            val rows = IntArray(d.readInt()) { d.readInt() }
            TexIndexData(arcs, names, rows)
        }
    } catch (e: Exception) { null }
    fun write(f: File, key: String, ix: TexIndexData) {
        val tmp = File(f.path + ".tmp")
        DataOutputStream(tmp.outputStream().buffered(1 shl 16)).use { d ->
            d.writeInt(MAGIC); d.writeUTF(key)
            d.writeInt(ix.arcs.size); ix.arcs.forEach { d.writeUTF(it) }
            d.writeInt(ix.names.size); ix.names.forEach { d.writeUTF(it) }
            d.writeInt(ix.rows.size); ix.rows.forEach { d.writeInt(it) }
        }
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }
}

/** the filters of the bar */
data class TexFilter(val q: String = "", val cat: Int = -1, val group: String = "", val folder: String = "", val size: String = "", val unique: Boolean = true)

class TexDetail(val i: Int, val arc: String, val name: String, val tex: TexInfo, val plt: ByteArray?, val origData: ByteArray, val base: Rgba, var img: Rgba,
                val dolphin: String, val hd: HdPic?, val copies: List<String>) {
    val short: String get() = name.substringAfterLast('\\')
    /** "256×256 · CMPR + palet · 9 mip" */
    val info: String get() = "${tex.width}×${tex.height} · ${Fmt.NAME[tex.fmt]}${if (plt != null) " + palet" else ""} · ${tex.mips} mip"
    val edited: String? get() = hd?.let { "Diubah: ${it.w}×${it.h}" + if (it.w != tex.width || it.h != tex.height) " (HD: hanya paket tekstur HD)" else "" }
    var pick: IntArray? = null
}

class AllTex(val s: Studio) {
    var index: TexIndexData? = null; private set
    var cached = false; private set
    private var cat = ByteArray(0)
    val catCount = LinkedHashMap<Int, Int>()
    val folders = ArrayList<Pair<String, Int>>()
    private val arcCache = object : LinkedHashMap<String, Arc>(8, 0.75f, true) { override fun removeEldestEntry(e: MutableMap.MutableEntry<String, Arc>) = size > 6 }

    /** open(): the index from the cache file or the ARC tables */
    fun open(cacheDir: File?, onProgress: ((Int, Int) -> Unit)?) {
        if (index != null) return
        val key = TexIndex.indexKey(s.game)
        val f = cacheDir?.let { TexIndexCache.file(it, key) }
        var ix = f?.takeIf { it.isFile }?.let { TexIndexCache.read(it, key) }
        cached = ix != null
        if (ix == null) { ix = TexIndex.build(s.game, onProgress); if (f != null) try { TexIndexCache.write(f, key, ix) } catch (e: Exception) { /* no cache */ } }
        cat = ByteArray(ix.count); catCount.clear()
        val cats = TexIndex.CATEGORIES.map { it.first }
        for (i in 0 until ix.count) {
            val c = cats.indexOf(TexIndex.categoryOf(ix.names[ix.rows[i * 4 + 1]]))
            cat[i] = c.toByte(); catCount[c] = (catCount[c] ?: 0) + 1
        }
        val fm = LinkedHashMap<String, Int>()
        for (i in 0 until ix.count) { val fo = TexIndex.folderOf(ix.arcs[ix.rows[i * 4]]); fm[fo] = (fm[fo] ?: 0) + 1 }
        folders.clear(); folders.addAll(fm.entries.map { it.key to it.value }.sortedByDescending { it.second })
        index = ix
    }
    /** "12.345 tekstur di 2.345 ARC (indeks tersimpan)" */
    val countText: String get() = index?.let { "${num(it.count)} tekstur di ${num(it.arcs.size)} ARC" + if (cached) " (indeks tersimpan)" else "" } ?: ""

    fun arcOf(i: Int) = index!!.arcs[index!!.rows[i * 4]]
    fun nameOf(i: Int) = index!!.names[index!!.rows[i * 4 + 1]]
    fun isEdited(i: Int) = s.hd.containsKey(arcOf(i) + "|" + nameOf(i))

    class Result(val rows: IntArray, val groups: List<Pair<String, Int>>)
    /** filter(): the matching rows and, for a category, its groups */
    fun filter(f: TexFilter): Result {
        val ix = index ?: return Result(IntArray(0), emptyList())
        val q = f.q.trim().lowercase(); val out = ArrayList<Int>(); val groups = LinkedHashMap<String, Int>(); val seen = HashSet<String>()
        for (i in 0 until ix.count) {
            if (f.cat >= 0 && cat[i].toInt() != f.cat) continue
            val arc = ix.arcs[ix.rows[i * 4]]; val name = ix.names[ix.rows[i * 4 + 1]]; val sz = ix.rows[i * 4 + 2]
            if (f.cat >= 0) { val g = TexIndex.groupOf(name); groups[g] = (groups[g] ?: 0) + 1; if (f.group.isNotEmpty() && g != f.group) continue }
            if (f.folder.isNotEmpty() && TexIndex.folderOf(arc) != f.folder) continue
            when (f.size) {
                "s" -> if (sz > 8192) continue
                "m" -> if (sz <= 8192 || sz > 131072) continue
                "l" -> if (sz <= 131072) continue
                "e" -> if (!s.hd.containsKey("$arc|$name")) continue
            }
            if (q.isNotEmpty() && !name.lowercase().contains(q) && !arc.lowercase().contains(q)) continue
            if (f.unique) { if (name in seen) continue; seen.add(name) }
            out.add(i)
        }
        return Result(out.toIntArray(), groups.entries.map { it.key to it.value }.sortedByDescending { it.second }.take(400))
    }

    private fun arc(path: String): Arc = s.edits[path] ?: arcCache.getOrPut(path) { s.origArc(path) }
    fun forget(paths: Collection<String>) = paths.forEach { arcCache.remove(it) }

    /** a thumbnail: the HD picture when edited, else the smallest level at least `size` px */
    fun thumb(i: Int, size: Int = 96): Rgba? = try {
        val a = arcOf(i); val n = nameOf(i)
        s.hd["$a|$n"]?.let { Rgba(it.rgba, it.w, it.h) } ?: run {
            val ar = arc(a); val m = ar.get(n, ArcTypes.TEX)!!; val p = ar.get(n, ArcTypes.PLT)
            val t = Tex.parse(m.data)
            var lv = 0
            for (k in t.levels.indices) if (maxOf(t.levels[k].w, t.levels[k].h) >= size) lv = k
            Tex.rgba(m.data, p?.data, lv)
        }
    } catch (e: Exception) { null }
    fun sizeLabel(i: Int): String = try { val m = arc(arcOf(i)).get(nameOf(i), ArcTypes.TEX)!!; val t = Tex.parse(m.data); "${t.width}×${t.height} ${Fmt.NAME[t.fmt]}" } catch (e: Exception) { "" }

    /** select(i): the detail of a texture (the game's picture, the current one, the Dolphin name, the copies) */
    fun select(i: Int): TexDetail {
        val ix = index!!; val a = arcOf(i); val name = nameOf(i)
        val cur = arc(a); val m = cur.get(name, ArcTypes.TEX)!!; val p = cur.get(name, ArcTypes.PLT)
        val orig = s.origArc(a); val om = orig.get(name, ArcTypes.TEX)!!; val op = orig.get(name, ArcTypes.PLT)
        val base = Tex.rgba(om.data, op?.data)
        val hd = s.hd["$a|$name"]
        val img = if (hd != null) Rgba(hd.rgba, hd.w, hd.h) else Tex.rgba(m.data, p?.data)
        val copies = ArrayList<String>()
        for (k in 0 until ix.count) if (ix.names[ix.rows[k * 4 + 1]] == name && ix.arcs[ix.rows[k * 4]] != a) copies.add(ix.arcs[ix.rows[k * 4]])
        return TexDetail(i, a, name, base.tex!!, op?.data, om.data, base, img, Dolphin.name(om.data, op?.data), hd, copies)
    }
    /** Periksa isi: which copies hold the same texture data (SHA-1) */
    fun checkCopies(d: TexDetail): String {
        val want = sha1Hex(d.origData); val same = ArrayList<String>()
        for (p in d.copies) { val m = s.origArc(p).get(d.name, ArcTypes.TEX); if (m != null && sha1Hex(m.data) == want) same.add(p) }
        return "Salinan identik (ikut diubah saat ekspor \"ganti di file game\"): ${if (same.isNotEmpty()) same.joinToString(", ") else "tidak ada"}." +
            if (d.copies.size - same.size > 0) " ${d.copies.size - same.size} ARC lain punya tekstur bernama sama tapi isinya beda." else ""
    }
    fun copiesText(d: TexDetail): String = if (d.copies.isNotEmpty()) "Nama yang sama di ${d.copies.size} ARC lain: " + d.copies.take(12).joinToString(", ") + (if (d.copies.size > 12) " …" else "")
        else "Tidak ada ARC lain dengan nama ini."

    /** the recolour preview: the whole picture, or only colours near the tapped one */
    fun preview(d: TexDetail, r: Recolour, tol: Int): Rgba {
        val mask = d.pick?.let { Paint.colourMask(d.img.rgba, d.img.w, d.img.h, it, tol.toDouble()) }
        return Rgba(Paint.recolour(d.img.rgba, mask, r.params), d.img.w, d.img.h)
    }
    /** Terapkan: the whole of a palette texture recolours its palette (exact); a picked colour: the pixels */
    fun applyRecolour(d: TexDetail, r: Recolour, tol: Int): String {
        val work = preview(d, r, tol)
        return if (d.plt != null && d.pick == null) {
            val curPlt = arc(d.arc).get(d.name, ArcTypes.PLT)
            commit(d, work, r.note + " (palet)", Tex.recolourPalette(curPlt?.data ?: d.plt) { im, _, _ -> Paint.recolour(im, null, r.params) })
        } else commit(d, work, r.note)
    }

    /** commit(): the picture into the member when it has the game's size, else kept for the HD pack only; returns the label */
    fun commit(d: TexDetail, img: Rgba, note: String, palette: ByteArray? = null): String {
        val t = d.tex; val key = "${d.arc}|${d.name}"; val same = img.w == t.width && img.h == t.height
        val label = "${d.short}: $note"
        s.record(label) {
            s.hd[key] = HdPic(d.arc, d.name, img.rgba, img.w, img.h, t.width, t.height, note, same)
            if (same && d.plt != null && palette != null) {
                s.setMember(d.arc, d.name, ArcTypes.PLT, palette, "${d.short} (palet): $note")
            } else if (same && d.plt != null) {
                val r = Tex.retexturePalette(d.origData, d.plt, img.rgba, img.w, img.h)
                s.setMember(d.arc, d.name, ArcTypes.TEX, r.tex, "${d.short}: $note")
                s.setMember(d.arc, d.name, ArcTypes.PLT, r.plt, "${d.short} (palet): $note")
            } else if (same) {
                s.setMember(d.arc, d.name, ArcTypes.TEX, Tex.retextureKeep(d.origData, img.rgba, img.w, img.h, d.plt), "${d.short}: $note")
            } else if (s.edits.containsKey(d.arc)) {
                // HD only: the member stays the original (mode a leaves it out)
                val o = s.origArc(d.arc).get(d.name, ArcTypes.TEX)!!
                s.setMember(d.arc, d.name, ArcTypes.TEX, o.data, ""); s.pruneEdits(d.arc)
            }
        }
        arcCache.remove(d.arc)
        return label + if (same) "" else " (HD)"
    }
    fun revert(d: TexDetail) {
        s.record("${d.short}: dikembalikan") {
            s.hd.remove("${d.arc}|${d.name}")
            if (s.edits.containsKey(d.arc)) { s.setMember(d.arc, d.name, ArcTypes.TEX, d.origData, ""); s.pruneEdits(d.arc) }
        }
        arcCache.remove(d.arc)
    }

    /** focus(): the row of a texture by its short or full name, preferring the copy in an ARC like `arcHint` */
    fun find(texName: String, arcHint: String?): Pair<TexFilter, Int?> {
        val f = TexFilter(q = texName)
        val rows = filter(f).rows; val want = texName.lowercase()
        val hits = rows.filter { nameOf(it).lowercase().substringAfterLast('\\') == want }
        fun norm(p: String?) = (p ?: "").replace('\\', '/').lowercase()
        val k = hits.firstOrNull { arcHint != null && norm(arcOf(it)).endsWith(norm(arcHint).replace(Regex("^.*?rom/"), "rom/")) } ?: hits.firstOrNull() ?: rows.firstOrNull()
        return f to k
    }

    companion object {
        private val ID = NumberFormat.getIntegerInstance(Locale("id", "ID"))
        fun num(n: Int): String = synchronized(ID) { ID.format(n) }
        val SIZES = listOf("" to "Semua ukuran", "s" to "Kecil (≤ 8 KB)", "m" to "Sedang", "l" to "Besar (> 128 KB)", "e" to "Yang sudah diubah")
    }
}
