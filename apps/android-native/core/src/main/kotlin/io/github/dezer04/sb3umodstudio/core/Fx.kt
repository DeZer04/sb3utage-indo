// Character effects, read (port of the readers and checkFx of fx.js; the changes are in FxEdit.kt, the pictures in FxPaint.kt):
//   motion event (LMT group 1, a bit that switches on with remap[bit] != 0)
//     -> MEF record remap[bit]   effect\mef\plNNN: which effect, which element groups, joint, offset, angle, size
//       -> ECO slot              effect\xls\efl_PLNNN: slot number -> path of the effect (kind 1 = EFL, 2 = E2D)
//         -> EFL                 effect\efl\pl\plNNN\plNNN_xxx: the elements (sprites, streaks, models, lights)
package io.github.dezer04.sb3umodstudio.core

/** one layer of an effect; com and body are offsets in the file d */
class EflElement(val d: ByteArray, val k: Int, val type: Int, val com: Int, val comSize: Int, val body: Int, val bodySize: Int, val mask: Long, val assets: List<String>) {
    val tex get() = assets.firstOrNull { it.startsWith("effect\\tex\\") }
    val ean get() = assets.firstOrNull { it.startsWith("effect\\ean\\") }
    val model get() = assets.firstOrNull { !it.startsWith("effect\\tex\\") && !it.startsWith("effect\\ean\\") }
    val blend get() = d.u8(body + 0x12) shr 4
    /** subtracts its colour from the picture */
    val sub get() = blend == 9 || blend == 13
    val size get() = d.f32(body + 0x20)
    fun pos(i: Int) = d.f32(com + 0x30 + 4 * i)
    val textured get() = type in TEXTURED
    /** its pictures in the atlas table: group, first, how many (only layers with a texture) */
    val cell: IntArray? get() = if (textured) intArrayOf(d.u8(body + 0x52), d.be16(body + 0x54), d.be16(body + 0x56)) else null
    /** offsets in the file of its RGBA words: its pair, the second pair, the keys of its colour track */
    val colours: IntArray by lazy(LazyThreadSafetyMode.NONE) {
        val b = body; val out = ArrayList<Int>()
        if (type == 9) { out.add(b + 0x50); out.add(b + 0x54) } else { out.add(b + 0x48); out.add(b + 0x4C) }
        SECOND[type]?.let { two -> if (two + 8 <= bodySize) { out.add(b + two); out.add(b + two + 4) } }
        val t = if (type == 10) d.be16(b + 0x46) else if (type in TRACK) d.be16(b + 0x42) else 0
        if (t >= 0x50 && t + 4 <= bodySize) {
            val n = d.u8(b + t); var ok = n > 0 && t + 4 + 12 * n <= bodySize; var last = 0L
            for (i in 0 until n) { if (!ok) break; val f = d.be32(b + t + 4 + 12 * i); ok = f >= last && f < 100000; last = f }
            if (ok) for (i in 0 until n) { out.add(b + t + 8 + 12 * i); out.add(b + t + 12 + 12 * i) }
        }
        out.toIntArray()
    }
    private companion object {
        val TEXTURED = setOf(0, 1, 2, 6, 12, 15, 20, 23)
        val TRACK = setOf(0, 1, 2, 5, 6, 8, 20, 23)
        // where a layer with two colours (inner and outer, or both ends) keeps the second pair; the other types have angles there
        val SECOND = mapOf(1 to 0x138, 4 to 0x58, 6 to 0x138, 12 to 0x138, 14 to 0x58, 15 to 0x140)
    }
}
class EflFile(val size: Long, val els: List<EflElement>)
class EcoSlot(val kind: Long, val path: String?)
class MefCall(val i: Int, val raw: ByteArray, val coll: Long, val slot: Long, val joint: Long, val mask: Long, val next: List<LongArray>) {
    val scale: Double get() = raw.f32(80).toDouble()
}
class EffectEvent(val frame: Int, val bit: Int, val rec: Int, val len: Int)

object Fx {
    const val FIRST_BIT = 24                     // group 1: bits 24-31 start effects when their remap is not 0
    const val ECO_MAX = 64                       // the game shows none of a character's effects when its list is longer
    const val MEF_REC = 0x70
    private val ASSET = Regex("(?:effect|model|ui|stage)\\\\[\\x20-\\x7e]{3,90}")

    private fun magic(d: ByteArray, len: Int, a: Int, b: Int, c: Int) = d.size >= len && d[0].toInt() == 0 && d.u8(1) == a && d.u8(2) == b && d.u8(3) == c
    fun readEfl(d: ByteArray): EflFile {
        if (!magic(d, 0x20, 0x4C, 0x46, 0x45)) throw IllegalArgumentException("bukan file efek (EFL)")
        val size = d.be32(8); val count = d.be32(12)
        if (0x20 + size > d.size) throw IllegalArgumentException("EFL terpotong")
        if (16 * count > size) throw IllegalArgumentException("EFL: tabel elemen melewati akhir file")
        val offs = java.util.TreeSet<Long>(); offs.add(size)
        val rows = ArrayList<LongArray>()
        for (k in 0 until count.toInt()) {
            val r = LongArray(4) { d.be32(0x20 + 16 * k + 4 * it) }
            for (w in r) { if ((w and 0xFFFFFF) > size) throw IllegalArgumentException("EFL elemen $k: menunjuk ke luar file"); offs.add(w and 0xFFFFFF) }
            rows.add(r)
        }
        val els = rows.mapIndexed { k, r ->
            val co = r[0] and 0xFFFFFF; val bo = r[1] and 0xFFFFFF; val type = (r[1] ushr 24).toInt()
            val comSize = ((offs.higher(co) ?: size) - co).toInt(); val bodySize = ((offs.higher(bo) ?: size) - bo).toInt()
            if (comSize < 0x50 || bodySize < 0x50) throw IllegalArgumentException("EFL elemen $k: data terlalu pendek")
            val b = 0x20 + bo.toInt()
            EflElement(d, k, type, 0x20 + co.toInt(), comSize, b, bodySize, d.be32(0x20 + co.toInt()), ASSET.findAll(latin1Str(d, b, b + bodySize)).map { it.value }.toList())
        }
        return EflFile(size, els)
    }
    /** slots by number (kind 0 = empty) */
    fun readEco(d: ByteArray): List<EcoSlot> {
        if (!magic(d, 0x14, 0x4F, 0x43, 0x45)) throw IllegalArgumentException("bukan daftar efek (ECO)")
        val n = d.be16(6); val sb = d.be32(0x10)
        if (0x14 + 8 * n > d.size || sb > d.size) throw IllegalArgumentException("ECO terpotong")
        return List(n) { i ->
            val kind = d.be32(0x14 + 8 * i); val o = d.be32(0x18 + 8 * i)
            if (kind != 0L && sb + o >= d.size) throw IllegalArgumentException("ECO slot $i: nama di luar file")
            if (kind != 0L) EcoSlot(kind, d.cstr((sb + o).toInt())) else EcoSlot(0, null)
        }
    }
    fun readMef(d: ByteArray): List<MefCall> {
        if (!magic(d, 0x10, 0x46, 0x45, 0x4D)) throw IllegalArgumentException("bukan tabel panggilan efek (MEF)")
        val n = d.be16(6)
        if (0x10 + MEF_REC * n > d.size) throw IllegalArgumentException("MEF terpotong")
        return List(n) { i ->
            val raw = d.copyOfRange(0x10 + MEF_REC * i, 0x10 + MEF_REC * (i + 1))
            MefCall(i, raw, raw.be32(0), raw.be32(4), raw.be32(36), raw.be32(40),
                listOf(22, 24, 26).map { w -> longArrayOf(raw.be32(4 * w), raw.be32(4 * w + 4)) }.filter { it[0] != 0xFFFFFFFFL && it[1] != 0xFFFFFFFFL })
        }
    }
    /** atlas tables: how many pictures each group has */
    fun readEan(d: ByteArray): List<Int> {
        if (!magic(d, 0x10, 0x4E, 0x41, 0x45)) throw IllegalArgumentException("bukan tabel gambar (EAN)")
        val n = d.be32(12); val out = ArrayList<Int>()
        var g = 0L
        while (g < n) {
            val o = (0x10 + 0x20 * g).toInt(); val at = 0x10 + d.be32(o); val c = d.be16(o + 4)
            var i = 0
            while (i < c && at + 8L * i + 8 <= d.size) i++
            out.add(i); g++
            if (g and 0xFFFF == 0xFFFFL) Guard.tick()
        }
        return out
    }

    /** atlas tables: the pictures of each group as [x, y, w, h] */
    fun readAtlas(d: ByteArray): List<List<IntArray>> = readEan(d).mapIndexed { g, n ->
        val at = 0x10 + d.s32(0x10 + 0x20 * g)
        List(n) { i -> IntArray(4) { d.be16(at + 8 * i + 2 * it) } }
    }

    fun ownColl(pl: String): Long = 10L + pl.substring(2).toInt()
    fun ecoOf(arc: Arc, pl: String): Member? = arc.members.firstOrNull { it.type == ArcTypes.ECO && it.name.lowercase() == "effect\\xls\\efl_$pl" }
    fun mefOf(arc: Arc, pl: String): Member? = arc.members.firstOrNull { it.type == ArcTypes.MEF && it.name.lowercase() == "effect\\mef\\$pl" }

    // -------------------------------------------------------------------------------------------- motion events
    /** per-frame bits of an event group */
    fun eventFrames(g: LmtGroup, frames: Int): LongArray {
        val out = LongArray(frames); var f = 0
        for ((b, r) in g.events) { var k = 0L; while (k < r && f < frames) { out[f++] = b; k++ } }
        val last = if (f > 0) out[f - 1] else 0L
        while (f < frames) out[f++] = last
        return out
    }
    /** effect events of one motion */
    fun effectEvents(m: LmtMotion): List<EffectEvent> {
        val g = m.groups[1]; val per = eventFrames(g, m.frames.toInt()); val out = ArrayList<EffectEvent>()
        var prev = 0L
        for (f in per.indices) {
            val up = per[f] and prev.inv()
            for (bit in FIRST_BIT until 32) if ((up shr bit) and 1L != 0L && g.remap[bit] != 0) {
                var len = 1
                while (f + len < per.size && (per[f + len] shr bit) and 1L != 0L) len++
                out.add(EffectEvent(f, bit, g.remap[bit], len))
            }
            prev = per[f]
        }
        return out
    }

    class Motions(val doc: LmtFile, val before: LmtFile?)
    /** what would break the game in this character's effects; shared: names in battle.arc */
    fun check(pl: String, arc: Arc, shared: Set<String>, motions: List<Motions> = emptyList(), orig: Arc? = null): List<String> {
        val bad = LinkedHashSet<String>()
        val eco = ecoOf(arc, pl); val mef = mefOf(arc, pl); val names = arc.members.mapTo(HashSet()) { it.name }
        if (eco == null || mef == null) return emptyList()
        val list = readEco(eco.data); val recs = readMef(mef.data)
        if (list.size > ECO_MAX) bad.add("daftar efek ${list.size} slot, paling banyak $ECO_MAX")
        list.forEachIndexed { i, e -> if (e.kind == 1L && arc.get(e.path!!, ArcTypes.EFL) == null) bad.add("slot $i: efek ${e.path.substringAfterLast('\\')} tidak ada di file") }
        val old = orig?.let { mefOf(it, pl) }?.let { readMef(it.data) } ?: emptyList()        // the game itself has one such call (pl008)
        for (r in recs) {
            if (orig != null && r.coll == ownColl(pl) && !(r.slot < list.size && list[r.slot.toInt()].kind != 0L) && !(r.i < old.size && equalBytes(old[r.i].raw, r.raw))) bad.add("panggilan ${r.i}: slot ${r.slot} kosong")
            for ((_, x) in r.next) if (x >= recs.size && x < 0x10000) bad.add("panggilan ${r.i}: lanjutannya ($x) tidak ada")
        }
        for (m in arc.members) {
            if (m.type != ArcTypes.EFL) continue
            val o = orig?.get(m.name, ArcTypes.EFL)
            if (o != null && equalBytes(o.data, m.data)) continue
            for (e in readEfl(m.data).els) for (a in e.assets) if (a !in names && a !in shared) bad.add("${m.short}: ${a.substringAfterLast('\\')} tidak ikut")
        }
        for (mo in motions) mo.doc.slots.forEachIndexed { i, m ->
            if (m != null) {
                val was = mo.before?.slots?.getOrNull(i)?.let { b -> effectEvents(b).mapTo(HashSet()) { it.rec } } ?: emptySet<Int>()
                for (e in effectEvents(m)) if (e.rec >= recs.size && e.rec !in was) bad.add("gerak #$i: panggilan efek ${e.rec} tidak ada")
            }
        }
        return bad.toList()
    }
}
