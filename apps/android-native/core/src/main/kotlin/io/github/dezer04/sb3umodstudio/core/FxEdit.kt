// Changes to character effects, byte for byte what fx.js writes: colours, layers switched off, element groups, sizes, and
// another effect with its pictures in place of one. Every change of a character goes into plNNN_def.arc and plNNN_id.arc
// alike (studio/Effects.kt). importCall brings another character's call with its effects along (a made character, CharFx.kt);
// new calls for motions (setEffectEvents) belong to the Gerakan panel, not here yet.
package io.github.dezer04.sb3umodstudio.core

/** what happens to a colour. tint: every coloured layer gets this hue, its own light and dark stays; white: white and grey too */
class FxColour(val hue: Double = 0.0, val tint: IntArray? = null, val white: Boolean = false, val sat: Double = 1.0, val light: Double = 1.0, val alpha: Double = 1.0) {
    val neutral get() = tint == null && hue % 360 == 0.0 && sat == 1.0 && light == 1.0 && alpha == 1.0
}

object FxEdit {
    const val ALL = 0xFFFFFFFFL
    private val KIND = mapOf(0 to "Kepingan", 1 to "Garis cahaya", 2 to "Lingkaran di tanah", 4 to "Cahaya", 5 to "Model 3D", 6 to "Jejak senjata", 8 to "Model berputar",
        9 to "Cahaya", 10 to "Lampu", 12 to "Jejak tebasan", 14 to "Model 3D", 15 to "Kepingan", 20 to "Pita", 23 to "Kepingan")
    fun kindName(t: Int) = KIND[t] ?: "Lapisan $t"
    /** what a call's size does to these groups: "none" = only trails drawn along the weapon, which are as long as the weapon */
    fun sizeReach(d: ByteArray, mask: Long = ALL): String {
        val els = Fx.readEfl(d).els.filter { it.mask and mask != 0L }; val trails = els.count { it.type == 6 }
        return if (trails == 0) "all" else if (trails == els.size) "none" else "some"
    }

    /** give the elements in `want` their own copy of a block that others share. part: 0 = common, 1 = body */
    private fun splitBlocks(d: ByteArray, want: Set<Int>, part: Int): ByteArray {
        val E = Fx.readEfl(d)
        fun at(e: EflElement) = if (part == 1) e.body else e.com
        fun len(e: EflElement) = if (part == 1) e.bodySize else e.comSize
        val outside = E.els.filter { it.k !in want }.mapTo(HashSet()) { at(it) }
        val moved = HashMap<Int, Int>(); val add = ArrayList<ByteArray>(); val table = ArrayList<IntArray>()
        val body = 0x20 + E.size.toInt(); var end = body
        for (e in E.els) {
            if (e.k !in want || at(e) !in outside) continue
            table.add(intArrayOf(e.k, moved.getOrPut(at(e)) {
                val blk = ByteArray(len(e) + (-len(e) and 15)); d.copyInto(blk, 0, at(e), at(e) + len(e))
                add.add(blk); val o = end; end += blk.size; o
            }))
        }
        if (table.isEmpty()) return d.copyOf()
        val out = concat(listOf(d.copyOfRange(0, body)) + add)
        out.put32(8, end - 0x20)
        for ((k, o) in table) { val a = 0x20 + 16 * k + 4 * part; out.put32(a, (out.u8(a) shl 24) or (o - 0x20)) }
        return out
    }

    // -------------------------------------------------------------------------------------------- colours
    fun rgb2hsl(r0: Int, g0: Int, b0: Int): DoubleArray {
        val r = r0 / 255.0; val g = g0 / 255.0; val b = b0 / 255.0
        val hi = maxOf(r, g, b); val lo = minOf(r, g, b); val l = (hi + lo) / 2; val c = hi - lo
        if (c == 0.0) return doubleArrayOf(0.0, 0.0, l)
        val s = c / (1 - Math.abs(2 * l - 1))
        val h = if (hi == r) ((g - b) / c + 6) % 6 else if (hi == g) (b - r) / c + 2 else (r - g) / c + 4
        return doubleArrayOf(h * 60, minOf(1.0, s), l)
    }
    fun hsl2rgb(h0: Double, s0: Double, l0: Double): IntArray {
        val h = ((h0 % 360) + 360) % 360; val s = s0.coerceIn(0.0, 1.0); val l = l0.coerceIn(0.0, 1.0)
        val c = (1 - Math.abs(2 * l - 1)) * s; val x = c * (1 - Math.abs(((h / 60) % 2) - 1)); val m = l - c / 2
        val v = when { h < 60 -> doubleArrayOf(c, x, 0.0); h < 120 -> doubleArrayOf(x, c, 0.0); h < 180 -> doubleArrayOf(0.0, c, x)
            h < 240 -> doubleArrayOf(0.0, x, c); h < 300 -> doubleArrayOf(x, 0.0, c); else -> doubleArrayOf(c, 0.0, x) }
        return IntArray(3) { JsMath.roundI((v[it] + m) * 255) }
    }
    /** a layer that subtracts takes its colour OUT of the picture, so it gets the opposite hue of the tint */
    fun mapColour(c: IntArray, op: FxColour, sub: Boolean = false): IntArray {
        val (r, g, b, a) = c
        var (h, s, l) = rgb2hsl(r, g, b)
        val grey = s < 0.06 || l > 0.985 || l < 0.004
        var keep = 0.0                                              // how much of the old colour stays
        if (op.tint != null) {
            val (th, ts, tl) = rgb2hsl(op.tint[0], op.tint[1], op.tint[2]); val chroma = (maxOf(r, g, b) - minOf(r, g, b)) / 255.0
            fun ramp(from: Double, to: Double) = maxOf(0.0, minOf(1.0, (chroma - from) / (to - from)))
            if (!grey || op.white) {
                // what has little colour of its own (dust) takes the tint's strength, or stays when white and grey are left alone
                val own = if (grey) 0.0 else if (op.white) ramp(0.1, 0.4) else 1.0
                if (!op.white) keep = 1 - ramp(0.06, 0.16)
                h = if (sub) th + 180 else th
                if (!sub && ts > 0.05) l *= own + (1 - own) * (0.35 + 0.65 * minOf(tl, 0.6))      // white has no room for a colour: down to it
                s = if (ts < 0.05) 0.0 else (1 - own) * ts + own * maxOf(0.15, s * ts)
            }
        } else if (!grey) h += op.hue
        if (!grey || op.tint != null) s *= op.sat
        l *= op.light
        val o = hsl2rgb(h, s, l)
        return intArrayOf(blend(o[0], r, op, keep), blend(o[1], g, op, keep), blend(o[2], b, op, keep), if (sub) a else JsMath.roundI(a * op.alpha).coerceIn(0, 255))
    }
    private fun blend(v: Int, was: Int, op: FxColour, keep: Double) = JsMath.roundI(v + (minOf(255.0, was * op.light) - v) * keep)

    fun colourAt(d: ByteArray, o: Int) = intArrayOf(d.u8(o), d.u8(o + 1), d.u8(o + 2), d.u8(o + 3))
    private fun put(d: ByteArray, o: Int, c: IntArray) { for (i in c.indices) d[o + i] = c[i].toByte() }
    /** the EFL with mapColour() on every colour word; only: element numbers (null = all) */
    fun recolour(d: ByteArray, op: FxColour, only: Set<Int>? = null): ByteArray {
        if (op.neutral) return d.copyOf()
        val out = if (only != null) splitBlocks(d, only, 1) else d.copyOf(); val seen = HashSet<Int>()
        for (e in Fx.readEfl(out).els) if (only == null || e.k in only) for (o in e.colours) if (seen.add(o)) put(out, o, mapColour(colourAt(out, o), op, e.sub))
        return out
    }
    /** every colour of some elements set outright (both pairs and the colour track) */
    fun setLayerColour(d: ByteArray, only: Set<Int>, rgb: IntArray): ByteArray {
        val out = splitBlocks(d, only, 1); val seen = HashSet<Int>()
        for (e in Fx.readEfl(out).els) if (e.k in only) for (o in e.colours) if (seen.add(o)) put(out, o, rgb)
        return out
    }

    // -------------------------------------------------------------------------------------------- element groups
    /** what a MEF record's mask picks; 0 = never drawn */
    fun setMasks(d: ByteArray, masks: Map<Int, Long>): ByteArray {
        val cur = Fx.readEfl(d); val want = masks.filter { (k, m) -> cur.els[k].mask != m }
        var out = d.copyOf()
        // one split per target value: elements that keep sharing a block must get the same mask
        for (m in want.values.toCollection(LinkedHashSet())) {
            val ks = want.filterValues { it == m }.keys
            out = splitBlocks(out, ks, 0)
            for (e in Fx.readEfl(out).els) if (e.k in ks) out.put32(e.com, m)
        }
        return out
    }
    /** the element groups of an effect that can be drawn: bit numbers */
    fun groupBits(d: ByteArray): List<Int> {
        var m = 0L
        for (e in Fx.readEfl(d).els) if (e.mask != ALL) m = m or e.mask
        return (0 until 32).filter { (m shr it) and 1L != 0L }
    }
    /**
     * An effect made ready to stand in for another: the calls that started the old one must find something in the new one.
     * callMasks: masks of the old effect's calls and elements; pick: 0 = keep the groups (a group the new effect lacks shows
     * its first group), else only this group of the source, for every call.
     */
    fun fitGroups(src: ByteArray, callMasks: List<Long>, pick: Long = 0): ByteArray {
        var used = 0L; var has = 0L
        for (m in callMasks) if (m != ALL) used = used or m
        val els = Fx.readEfl(src).els
        for (e in els) if (e.mask != ALL) has = has or e.mask
        val masks = LinkedHashMap<Int, Long>()
        if (pick != 0L) { for (e in els) masks[e.k] = if (e.mask and pick != 0L) (if (used != 0L) used else e.mask) else 0L; return setMasks(src, masks) }
        val missing = used and has.inv()
        if (missing == 0L || has == 0L) return src.copyOf()
        val first = has and -has
        for (e in els) if (e.mask != ALL && e.mask and first != 0L) masks[e.k] = e.mask or missing
        return setMasks(src, masks)
    }

    // -------------------------------------------------------------------------------------------- calls, files
    /** a record's bytes with another size */
    fun withScale(r: MefCall, scale: Double): ByteArray = r.raw.copyOf().also { it.putf32(80, scale) }
    fun writeMef(head: ByteArray, recs: List<ByteArray>): ByteArray {
        val h = head.copyOfRange(0, 0x10); h.put16(6, recs.size)
        return concat(listOf(h) + recs)
    }
    fun writeEco(head: ByteArray, list: List<EcoSlot>): ByteArray {
        val tab = ByteArray(8 * list.size); val parts = ArrayList<ByteArray>(); var at = 0
        list.forEachIndexed { i, e ->
            tab.put32(8 * i, e.kind); tab.put32(8 * i + 4, if (e.kind != 0L) at.toLong() else ALL)
            if (e.kind != 0L) { val n = latin1(e.path!!) + 0; parts.add(n); at += n.size }
        }
        val h = head.copyOfRange(0, 0x14); h.put16(6, list.size); h.put32(0x10, 0x14 + tab.size)
        return concat(listOf(h, tab) + parts)
    }

    // ------------------------------------------------------------------------------------------------ another character's calls
    /** the character that gets effects: the ARCs that are changed alike */
    class Dst(val pl: String, val arcs: List<Arc>)
    class Src(val pl: String, val arc: Arc)
    /**
     * Bring one effect call (MEF record) of another character here. Returns the number of the record to use, or 0 when the
     * call can't come along (a full-screen E2D picture, a call of the game's code).
     */
    fun importCall(dst: Dst, src: Src, recIdx: Int, memo: HashMap<String, Int> = HashMap(), hasJoint: (Long) -> Boolean = { true }): Int {
        val key = src.pl + ":" + recIdx
        memo[key]?.let { return it }
        val rec = Fx.readMef(Fx.mefOf(src.arc, src.pl)!!.data).getOrNull(recIdx) ?: return 0
        memo[key] = 0                                               // a chain that comes back to itself stops here
        val raw = rec.raw.copyOf()
        if (rec.coll == Fx.ownColl(src.pl)) {
            val ent = Fx.readEco(Fx.ecoOf(src.arc, src.pl)!!.data).getOrNull(rec.slot.toInt())
            if (ent == null || ent.kind != 1L) return 0
            raw.put32(0, Fx.ownColl(dst.pl)); raw.put32(4, importEffect(dst, src, ent.path!!))
        } else if (rec.coll != 0L) return 0
        if (rec.joint != ALL && !hasJoint(rec.joint)) raw.put32(36, if (rec.joint > 21) 8L else ALL)
        for (w in intArrayOf(22, 24, 26)) {
            val t = raw.be32(4 * w); val x = raw.be32(4 * w + 4)
            if (t == ALL || x == ALL) continue
            val n = importCall(dst, src, x.toInt(), memo, hasJoint)
            if (n != 0) raw.put32(4 * w + 4, n) else { raw.put32(4 * w, ALL); raw.put32(4 * w + 4, ALL) }
        }
        return addRecord(dst, raw).also { memo[key] = it }
    }
    /** append a MEF record (or find the same one, never number 0: 0 means "no effect" in a motion) */
    private fun addRecord(dst: Dst, raw: ByteArray): Int {
        val have = Fx.readMef(Fx.mefOf(dst.arcs[0], dst.pl)!!.data)
        for (i in 1 until have.size) if (have[i].raw.contentEquals(raw)) return i
        for (a in dst.arcs) { val m = Fx.mefOf(a, dst.pl)!!; m.setData(writeMef(m.data, Fx.readMef(m.data).map { it.raw } + raw)) }
        return have.size
    }
    /** another character's effect file under this character's name, in its list; returns the slot */
    private fun importEffect(dst: Dst, src: Src, path: String): Int {
        val leaf = path.substringAfterLast('\\').removePrefix("pl").replace("_", "")           // pl016_003 -> 016003
        val name = "effect\\efl\\pl\\${dst.pl}\\${dst.pl}_x$leaf"
        val list = Fx.readEco(Fx.ecoOf(dst.arcs[0], dst.pl)!!.data)
        var slot = list.indexOfFirst { it.kind == 1L && it.path == name }
        if (slot >= 0) return slot
        val sm = src.arc.get(path, ArcTypes.EFL) ?: throw IllegalArgumentException("efek sumber tidak ada: $path")
        slot = list.size
        if (slot >= Fx.ECO_MAX) { slot = list.indexOfLast { it.kind == 0L }; if (slot < 0) throw IllegalArgumentException("daftar efek karakter ini penuh (64)") }
        val need = assetsFor(sm.data, src.arc)
        for (a in dst.arcs) {
            insert(a, need)
            insert(a, listOf(Member(name, ArcTypes.EFL, sm.flags, data = sm.data)))
            val em = Fx.ecoOf(a, dst.pl)!!; val l = Fx.readEco(em.data).toMutableList()
            if (slot < l.size) l[slot] = EcoSlot(1, name) else l.add(EcoSlot(1, name))
            em.setData(writeEco(em.data, l))
        }
        return slot
    }

    private val ASSETS = setOf(ArcTypes.TEX, ArcTypes.PLT, ArcTypes.EAN, ArcTypes.RMD)
    private val LISTS = setOf(ArcTypes.ECO, ArcTypes.MEF)
    private val EFFECTS = setOf(ArcTypes.EFL, ArcTypes.E2D)
    /** the textures a model names; empty when it can't be read */
    fun texturesOf(d: ByteArray): List<String> = try { Rmd.parseWrapper(d).texPaths } catch (e: Exception) { emptyList() }
    /** members an effect needs from its own ARC: textures with palettes, atlas tables, models and their textures */
    fun assetsFor(efl: ByteArray, arc: Arc): List<Member> {
        val out = ArrayList<Member>(); val seen = HashSet<String>()
        fun add(name: String) {
            for (m in arc.members) {
                if (m.name != name || m.type !in ASSETS || !seen.add(m.key)) continue
                if (m.type == ArcTypes.RMD) for (t in texturesOf(m.data)) add(t)
                out.add(m)
            }
        }
        for (e in Fx.readEfl(efl).els) for (a in e.assets) add(a)
        return out
    }
    /** put new members where the game expects them: assets before the first effect, effects before the list (ECO) */
    fun insert(arc: Arc, list: List<Member>) {
        for (m in list) {
            val old = arc.get(m.name, m.type)
            if (old != null) { if (!equalBytes(old.data, m.data)) throw IllegalArgumentException("\"${m.name}\" sudah ada dengan isi lain"); continue }
            val effect = m.type in EFFECTS
            val at = arc.members.indexOfFirst { if (effect) it.type in LISTS else it.type in EFFECTS || it.type in LISTS }
            arc.members.add(if (at < 0) arc.members.size else at, m.copy())
        }
    }
    /**
     * Drop what nothing uses any more: records and slots past the game's own when no edited motion names them, then effect
     * files the list no longer has, then their assets. arcs: (now, original) of def and id; motions: edited ones of the character.
     */
    fun dropUnused(pl: String, arcs: List<Pair<Arc, Arc>>, motions: List<LmtFile>) {
        val m0 = Fx.readMef(Fx.mefOf(arcs[0].second, pl)!!.data).size
        val used = motions.any { d -> d.slots.any { m -> m != null && Fx.effectEvents(m).any { it.rec >= m0 } } }
        for ((arc, orig) in arcs) {
            if (!used) {
                val m = Fx.mefOf(arc, pl)!!; val o = Fx.mefOf(orig, pl)!!; val list = Fx.readMef(m.data)
                if (list.size > m0) {
                    val was = Fx.readMef(o.data); val cut = list.take(m0)
                    m.setData(if (cut.withIndex().all { (i, r) -> equalBytes(r.raw, was[i].raw) }) o.data else writeMef(m.data, cut.map { it.raw }))
                }
                val e = Fx.ecoOf(arc, pl)!!; val eo = Fx.ecoOf(orig, pl)!!
                if (!equalBytes(e.data, eo.data)) e.setData(eo.data)
            }
            val listed = Fx.readEco(Fx.ecoOf(arc, pl)!!.data).filter { it.kind == 1L }.mapTo(HashSet()) { it.path }
            arc.members.removeAll { orig.get(it.name, it.type) == null && it.type == ArcTypes.EFL && it.name !in listed }
            val need = HashSet<String>()
            for (m in arc.members) if (m.type == ArcTypes.EFL) for (e in Fx.readEfl(m.data).els) need.addAll(e.assets)
            val models = arc.members.filter { it.type == ArcTypes.RMD && it.name in need }.map { latin1Str(it.data) }
            arc.members.removeAll { m -> orig.get(m.name, m.type) == null && m.type in ASSETS && m.name.startsWith("effect\\") && m.name !in need && models.none { m.name in it } }
        }
    }
}
