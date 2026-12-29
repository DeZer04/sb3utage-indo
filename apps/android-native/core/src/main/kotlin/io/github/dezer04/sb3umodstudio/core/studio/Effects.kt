// The "Efek" panel's side of the studio (effects.js): every effect of a character (slashes, fire, light, dust...) with the
// motions that use it, and what the panel does to them. Everything goes into plNNN_def.arc and plNNN_id.arc alike, as one
// undo step each.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Fx
import io.github.dezer04.sb3umodstudio.core.FxColour
import io.github.dezer04.sb3umodstudio.core.FxEdit
import io.github.dezer04.sb3umodstudio.core.FxLayer
import io.github.dezer04.sb3umodstudio.core.Lmt
import io.github.dezer04.sb3umodstudio.core.LmtDoc
import io.github.dezer04.sb3umodstudio.core.LmtFile
import io.github.dezer04.sb3umodstudio.core.MefCall
import io.github.dezer04.sb3umodstudio.core.Member
import io.github.dezer04.sb3umodstudio.core.equalBytes

/** a motion that starts an effect */
class FxUse(val file: String, val idx: Int, val frame: Int, val mask: Long)
class FxEntry(val slot: Int, val path: String, val name: String, val data: ByteArray, val recs: List<MefCall>, val isNew: Boolean, val changed: Boolean) {
    val uses = ArrayList<FxUse>()
    /** no layer of it is drawn */
    val off: Boolean by lazy { Fx.readEfl(data).els.all { it.mask == 0L } }
}
/** a character's effects as they are now, the ones motions use first */
class FxChar(val pl: String, val def: Arc, val recs: List<MefCall>, val list: List<FxEntry>) {
    val changed get() = list.count { it.changed }
    fun bySlot(slot: Int) = list.firstOrNull { it.slot == slot }
}
/** the colour controls. sat, light, alpha: percent */
data class FxForm(val mode: String = "hue", val hue: Int = 0, val tint: Int = 0x3a7bff, val white: Boolean = false, val sat: Int = 100, val light: Int = 100, val alpha: Int = 100) {
    val op: FxColour get() {
        val s = sat.coerceIn(0, 300) / 100.0; val l = light.coerceIn(10, 300) / 100.0; val a = alpha.coerceIn(0, 300) / 100.0
        return if (mode == "tint") FxColour(tint = rgb(tint), white = white, sat = s, light = l, alpha = a) else FxColour(hue = hue.toDouble(), sat = s, light = l, alpha = a)
    }
    val text: String get() = listOfNotNull(if (mode == "tint") "warna ${hex(tint)}" else if (hue != 0) "warna digeser $hue°" else null,
        if (sat != 100) "jenuh $sat%" else null, if (light != 100) "terang $light%" else null, if (alpha != 100) "pekat $alpha%" else null).joinToString(", ")
    /** the controls at rest again; how the colour is chosen, and which, stays */
    fun reset() = FxForm(mode = mode, tint = tint)
    companion object {
        fun rgb(c: Int) = intArrayOf((c shr 16) and 255, (c shr 8) and 255, c and 255)
        fun hex(c: Int) = "#" + (c and 0xFFFFFF).toString(16).padStart(6, '0')
    }
}

class Effects(private val s: Studio) {
    /** what starts effects in one motion file: [slot of the motion, frame, record] */
    private class Starts(val of: Any?, val rows: List<IntArray>)
    private val starts = HashMap<String, Starts>()

    fun has(pl: String) = s.game.has(paths(pl)[0])
    fun title(path: String, pl: String): String {
        val leaf = Studio.short(path); val m = Regex("^pl\\d+_x(\\d{3})(\\w+)$").find(leaf)
        return if (m != null) "Efek ${m.groupValues[2]} dari ${Chars.name("pl" + m.groupValues[1])}" else "Efek " + leaf.removePrefix(pl + "_")
    }

    /** readChar with its uses, sorted as the list shows them */
    fun read(pl: String): FxChar {
        val p = paths(pl)[0]; val def = s.getArc(p); val orig = if (s.edits.containsKey(p)) s.origArc(p) else null
        val eco = Fx.ecoOf(def, pl); val mef = Fx.mefOf(def, pl)
        if (eco == null || mef == null) throw IllegalArgumentException("daftar efek ${Chars.name(pl)} tidak ada di $pl")
        val recs = Fx.readMef(mef.data); val own = Fx.ownColl(pl)
        val before = orig?.let { Fx.mefOf(it, pl) }?.let { Fx.readMef(it.data) }
        val list = ArrayList<FxEntry>()
        Fx.readEco(eco.data).forEachIndexed { slot, e ->
            val m = if (e.kind == 1L) def.get(e.path!!, ArcTypes.EFL) else null
            if (m != null) {
                val mine = recs.filter { it.coll == own && it.slot == slot.toLong() }; val o = orig?.get(e.path!!, ArcTypes.EFL)
                list.add(FxEntry(slot, e.path!!, title(e.path, pl), m.data, mine, orig != null && o == null,
                    orig != null && (o == null || !equalBytes(o.data, m.data) || mine.any { r -> before != null && r.i < before.size && !equalBytes(before[r.i].raw, r.raw) })))
            }
        }
        readUses(pl, recs, list)
        list.sortWith { a, b ->
            if (a.uses.isEmpty() != b.uses.isEmpty()) (if (a.uses.isEmpty()) 1 else -1)
            else if (a.uses.isNotEmpty()) a.uses[0].idx.compareTo(b.uses[0].idx) else a.slot.compareTo(b.slot)
        }
        return FxChar(pl, def, recs, list)
    }
    /** which motions start which effect (through a record's follow-ups too) */
    private fun readUses(pl: String, recs: List<MefCall>, list: List<FxEntry>) {
        val dir = dirOf(pl); val files = s.heads(listOf("$dir${pl}_def.arc", "$dir$pl.arc", "$dir${pl}_id.arc")); val seen = HashSet<String>(); val own = Fx.ownColl(pl)
        val bySlot = list.associateBy { it.slot.toLong() }
        fun slotsOf(i: Long, hop: Int): List<Pair<Long, Long>> {
            val r = recs.getOrNull(i.toInt())?.takeIf { hop <= 6 } ?: return emptyList()
            return (if (r.coll == own) listOf(r.slot to r.mask) else emptyList()) + r.next.flatMap { slotsOf(it[1], hop + 1) }
        }
        for (p in files) {
            if (s.heads.getValue(p).none { (n, t) -> t == ArcTypes.LMT && n !in seen }) continue
            for ((name, rows) in startsOf(p, pl)) if (seen.add(name)) for ((idx, frame, rec) in rows)
                for ((slot, mask) in slotsOf(rec.toLong(), 0)) bySlot[slot]?.uses?.add(FxUse(Studio.short(name), idx, frame, mask))
        }
    }
    /** the motion files of an ARC with what they start; read once, an edited file again when it has changed */
    private fun startsOf(path: String, pl: String): List<Pair<String, List<IntArray>>> {
        val edited = s.edits[path]
        val names = s.heads.getValue(path).filter { (n, t) -> t == ArcTypes.LMT && Studio.short(n).startsWith(pl) }.map { it.first }
        if (edited == null && names.all { starts["$path|$it"]?.of === GAME }) return names.map { it to starts.getValue("$path|$it").rows }
        val out = ArrayList<Pair<String, List<IntArray>>>()
        for (m in (edited ?: s.getArc(path)).members) {
            if (m.type != ArcTypes.LMT || !m.short.startsWith(pl)) continue
            val k = "$path|${m.name}"; val of = if (edited == null) GAME else m.ref
            val c = starts[k]?.takeIf { it.of === of } ?: Starts(of, try {
                LmtDoc.read(m.data).slots.flatMapIndexed { idx, mo -> if (mo == null) emptyList() else Fx.effectEvents(mo).map { intArrayOf(idx, it.frame, it.rec) } }
            } catch (e: Exception) { emptyList() }).also { starts[k] = it }
            out.add(m.name to c.rows)
        }
        return out
    }
    fun usesText(e: FxEntry, pl: String, max: Int = 3): String {
        if (e.uses.isEmpty()) return if (e.recs.isNotEmpty()) "dipanggil efek lain atau kode game" else "dijalankan kode game (jurus, Basara, dll.)"
        val n = e.uses.distinctBy { it.file to it.idx }.map { if (it.file == pl) Lmt.motionName(it.file, pl, it.idx) else "${Lmt.motionSetLabel(it.file).split(" · ")[0]} #${it.idx}" }
        return n.take(max).joinToString(", ") + if (n.size > max) " +${n.size - max} gerak" else ""
    }

    // -------------------------------------------------------------------------------------------- one effect, for the panel
    /** its size in percent; null: its calls differ, or the game's code sets it */
    fun sizeOf(e: FxEntry): Int? { val k = e.recs.firstOrNull()?.scale ?: return null; return if (e.recs.all { Math.abs(it.scale - k) < 1e-4 }) Math.round(k * 100).toInt() else null }
    fun reach(e: FxEntry) = if (e.recs.isEmpty()) "all" else FxEdit.sizeReach(e.data, e.recs.fold(0L) { m, r -> m or r.mask })
    /** its textures that are the character's own (their colours are changed in Semua Tekstur) */
    fun textures(C: FxChar, e: FxEntry) = Fx.readEfl(e.data).els.mapNotNull { it.tex }.distinct().filter { C.def.get(it, ArcTypes.TEX) != null }

    // -------------------------------------------------------------------------------------------- into the mod
    private fun change(pl: String, label: String, text: String, fn: (List<Studio.Draft>) -> Unit) {
        val files = s.openDraft(paths(pl)); fn(files)
        s.saveDraft(files, label) { m, isNew -> when (m.type) {
            ArcTypes.EFL -> "${title(m.name, pl)}: ${if (isNew) "baru" else text}"; ArcTypes.MEF -> "Pengaturan efek: $text"; ArcTypes.ECO -> "Daftar efek"
            else -> if (isNew) "gambar untuk efek" else text } }
    }
    private fun setEfl(files: List<Studio.Draft>, path: String, data: ByteArray) { for (f in files) f.arc.get(path, ArcTypes.EFL)?.setData(data) }
    private fun put(C: FxChar, e: FxEntry, data: ByteArray, label: String, text: String): String { change(C.pl, label, text) { setEfl(it, e.path, data) }; return label }

    fun recolour(C: FxChar, e: FxEntry, f: FxForm) = put(C, e, FxEdit.recolour(e.data, f.op), "${e.name}: ${f.text}", f.text)
    /** every effect; returns the label and a word about the calls that stay as they are */
    fun recolourAll(C: FxChar, f: FxForm): Pair<String, String?> {
        val label = "Semua efek ${Chars.name(C.pl)}: ${f.text}"
        change(C.pl, label, f.text) { files -> for (e in C.list) setEfl(files, e.path, FxEdit.recolour(e.data, f.op)) }
        val n = C.recs.count { it.coll == 0L }
        return label to if (n > 0) "${C.list.size} efek diubah. Percikan dan debu umum ($n panggilan) dipakai semua karakter, jadi tetap sama." else null
    }
    fun layerColour(C: FxChar, e: FxEntry, l: FxLayer, rgb: Int) =
        put(C, e, FxEdit.setLayerColour(e.data, l.els, FxForm.rgb(rgb)), "${e.name}: warna lapisan ${FxEdit.kindName(l.type)}", "warna lapisan ${FxForm.hex(rgb)}")
    /** the game's own masks of an effect (a switched-off layer gets its own back) */
    private fun gameMasks(C: FxChar, e: FxEntry): (Int) -> Long {
        val a = s.origArc(paths(C.pl)[0]).get(e.path, ArcTypes.EFL)?.let { Fx.readEfl(it.data).els }; val n = Fx.readEfl(e.data).els
        val same = a != null && a.size == n.size && a.indices.all { a[it].type == n[it].type }
        var use = 0L; for (r in e.recs) if (r.mask != FxEdit.ALL) use = use or r.mask
        return { k -> (if (same) a!![k].mask else 0L).takeIf { it != 0L } ?: use.takeIf { it != 0L } ?: 1L }
    }
    fun showLayer(C: FxChar, e: FxEntry, l: FxLayer, on: Boolean): String {
        val back = gameMasks(C, e)
        return put(C, e, FxEdit.setMasks(e.data, l.els.associateWith { if (on) back(it) else 0L }), "${e.name}: lapisan ${FxEdit.kindName(l.type)} ${if (on) "tampil" else "disembunyikan"}", if (on) "lapisan ditampilkan" else "lapisan disembunyikan")
    }
    fun turn(C: FxChar, e: FxEntry, on: Boolean): String {
        val back = if (on) gameMasks(C, e) else { _ -> 0L }
        return put(C, e, FxEdit.setMasks(e.data, Fx.readEfl(e.data).els.associate { it.k to back(it.k) }), "${e.name} ${if (on) "dinyalakan" else "dimatikan"}", if (on) "dinyalakan lagi" else "dimatikan")
    }
    /** percent 10..500; null when it has that size already */
    fun resize(C: FxChar, e: FxEntry, percent: Int): String? {
        if (percent !in 10..500) throw IllegalArgumentException("Isi ukuran 10 sampai 500%.")
        val v = percent / 100.0; val k = v / (e.recs[0].scale.takeIf { it != 0.0 } ?: 1.0)
        if (Math.abs(k - 1) < 1e-3) return null
        val own = Fx.ownColl(C.pl); val label = "${e.name}: ukuran $percent%"
        change(C.pl, label, "ukuran $percent%") { files ->
            for (f in files) { val m = Fx.mefOf(f.arc, C.pl)!!; m.setData(FxEdit.writeMef(m.data, Fx.readMef(m.data).map { if (it.coll == own && it.slot == e.slot.toLong()) FxEdit.withScale(it, it.scale * k) else it.raw })) }
        }
        return label
    }
    /** edited motions of the character (they may name records of their own) */
    private fun editedDocs(pl: String, files: List<Studio.Draft>): List<LmtFile> {
        val arcs = LinkedHashMap(s.edits); for (f in files) arcs[f.path] = f.arc
        return arcs.filterKeys { it.startsWith(dirOf(pl)) }.values.flatMap { a -> a.members.filter { it.type == ArcTypes.LMT } }.mapNotNull { try { LmtDoc.read(it.data) } catch (e: Exception) { null } }
    }
    private fun dropUnused(pl: String, files: List<Studio.Draft>) = FxEdit.dropUnused(pl, files.map { it.arc to it.orig }, editedDocs(pl, files))
    fun restore(C: FxChar, e: FxEntry): String {
        val label = "${e.name} dikembalikan"; val own = Fx.ownColl(C.pl)
        change(C.pl, label, "dikembalikan") { files ->
            for (f in files) {
                val o = f.orig.get(e.path, ArcTypes.EFL); val m = f.arc.get(e.path, ArcTypes.EFL)
                if (o != null && m != null) m.setData(o.data)
                val mm = Fx.mefOf(f.arc, C.pl)!!; val om = Fx.readMef(Fx.mefOf(f.orig, C.pl)!!.data)
                mm.setData(FxEdit.writeMef(mm.data, Fx.readMef(mm.data).map { if (it.coll == own && it.slot == e.slot.toLong() && it.i < om.size) om[it.i].raw else it.raw }))
            }
            dropUnused(C.pl, files)
        }
        return label
    }
    /** the masks of the calls and layers an effect in the place of e must answer to */
    private fun masksOf(e: FxEntry) = e.recs.map { it.mask } + Fx.readEfl(e.data).els.map { it.mask }
    /** another effect, of this character or another one, in the place of e. pick: one group of it only (0 = all); f: the colour controls */
    fun swap(C: FxChar, e: FxEntry, src: FxChar, x: FxEntry, pick: Long, f: FxForm): String {
        val what = x.name + if (src.pl == C.pl) "" else " " + Chars.name(src.pl); val label = "${e.name} diganti: $what"
        val data = FxEdit.recolour(FxEdit.fitGroups(x.data, masksOf(e), pick), f.op)
        val need: List<Member> = if (src.pl == C.pl) emptyList() else FxEdit.assetsFor(x.data, src.def)
        change(C.pl, label, "diganti $what") { files ->
            for (q in files) FxEdit.insert(q.arc, need)
            setEfl(files, e.path, data)
            dropUnused(C.pl, files)
        }
        return label
    }

    companion object {
        const val BATTLE = "nativeWii/rom/battle.arc"
        private val GAME = Any()
        fun dirOf(pl: String) = "nativeWii/rom/player/$pl/"
        fun paths(pl: String) = listOf("${dirOf(pl)}${pl}_def.arc", "${dirOf(pl)}${pl}_id.arc")
        /** the note next to a size field ("" = the size changes everything) */
        fun sizeNote(reach: String) = when (reach) { "all" -> ""; "none" -> "Ini jejak senjata: panjangnya mengikuti senjata, jadi ukurannya tidak bisa diubah."
            else -> "Jejak senjata tetap sepanjang senjatanya. Yang berubah ukurannya hanya bagian lain." }
    }
}
