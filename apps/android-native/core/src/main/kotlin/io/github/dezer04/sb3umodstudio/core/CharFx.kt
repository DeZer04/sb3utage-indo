// The effects of a made character (port of charfx.js): another colour for the light, slashes and fire of the moves, sorted by
// what the player does (square combo, skills, unique skill, Basara), because one effect serves several moves. The result is
// the character's own plNNN_def.arc under the general's names. Another general's effects can stand in (`from`): they come
// from the player's own disc (`copy` in the package) and keep the colours of the game. Sparks and dust that every character
// shares (effect collection 0, battle.arc) stay the game's.
package io.github.dezer04.sb3umodstudio.core

/** a colour of the effects; white = the white and grey parts too */
data class FxTone(val on: Boolean = false, val hue: Double = 200.0, val sat: Double = 1.0, val v: Double = 1.0, val white: Boolean = true)
/** all: the colour of everything; groups: one of its own per kind of move (missing = like `all`); from: general N's effects there */
data class FxChoice(val all: FxTone? = null, val groups: Map<String, FxTone> = emptyMap(), val from: Map<String, Int> = emptyMap())

object CharFx {
    /** what the player does, in the page's order; an effect belongs to where the most motions start it */
    val GROUPS = listOf("square", "skill", "ougi", "basara")
    /** the kind of an effect's element that is drawn behind a moving weapon */
    private const val TRAIL = 15
    private fun pl(b: Int) = Roster.BASES[b].pl
    fun effectFile(base: Int) = "rom/player/${pl(base)}/${pl(base)}_def.arc"
    private val SKILL = Regex("^(b|bb|lb|ab)$")
    private fun groupOf(short: String, p: String): String? {
        if (short == p) return "square"
        val s = if (short.startsWith(p + "_")) short.substring(p.length + 1) else ""
        return if (SKILL.matches(s)) "skill" else if (s.startsWith("zab")) "ougi" else if (s == "basara") "basara" else null
    }

    /** group null = started by the game's code or by none of the moves; trail: the band of light behind the weapon (the game's code starts it in every move, it goes with the square combo) */
    class Effect(val slot: Int, val path: String, val group: String?, val uses: Map<String, Int>, val trail: Boolean)
    /** calls: the MEF records of each group in the order of the moves */
    class Effects(val list: List<Effect>, val calls: Map<String, List<Int>>)
    private val kept = java.util.WeakHashMap<Game, HashMap<Int, Effects>>()          // the disc doesn't change
    fun effectsOf(game: Game, base: Int): Effects {
        synchronized(kept) { kept[game]?.get(base)?.let { return it } }
        val e = read(game, base)
        synchronized(kept) { kept.getOrPut(game) { HashMap() }[base] = e }
        return e
    }
    private fun read(game: Game, base: Int): Effects {
        val p = pl(base); fun at(s: String) = "nativeWii/rom/player/$p/$p$s.arc"
        val def = Arc.parse(game.read(at("_def")) ?: throw IllegalArgumentException("File game tidak ditemukan: ${at("_def")}"))
        val eco = Fx.readEco(Fx.ecoOf(def, p)!!.data); val recs = Fx.readMef(Fx.mefOf(def, p)!!.data); val own = Fx.ownColl(p)
        val votes = eco.map { GROUPS.associateWithTo(LinkedHashMap()) { 0 } }; val calls = GROUPS.associateWith { ArrayList<Int>() }
        class Moves3(val short: String, val group: String, val doc: LmtFile)
        val sets = ArrayList<Moves3>()
        fun slots(i: Int, hop: Int = 0): List<Int> { val r = recs.getOrNull(i); return if (r == null || hop > 6) emptyList() else (if (r.coll == own) listOf(r.slot.toInt()) else emptyList()) + r.next.flatMap { slots(it[1].toInt(), hop + 1) } }
        val seen = HashSet<String>()
        for (s in listOf("", "_def", "_zab1", "_zab2")) {
            val arc = if (s == "_def") def else Arc.parse(game.read(at(s)) ?: continue)
            for (x in arc.members) {
                val short = x.short.lowercase(); val g = (if (x.type == ArcTypes.LMT && x.name !in seen) groupOf(short, p) else null) ?: continue
                seen.add(x.name)
                val doc = try { LmtDoc.read(x.data) } catch (e: RuntimeException) { continue }
                for (mo in doc.slots) if (mo != null) for (k in Fx.effectEvents(mo).flatMapTo(LinkedHashSet()) { slots(it.rec) }) votes.getOrNull(k)?.let { it[g] = it.getValue(g) + 1 }
                sets.add(Moves3(short, g, doc))
            }
        }
        for (q in sets.sortedBy { it.short }) for (mo in q.doc.slots) if (mo != null) for (e in Fx.effectEvents(mo)) {
            val r = recs.getOrNull(e.rec) ?: continue; val l = calls.getValue(q.group)
            if (r.coll == own && eco.getOrNull(r.slot.toInt())?.kind == 1L && e.rec !in l) l.add(e.rec)
        }
        val list = eco.mapIndexedNotNull { slot, e ->
            val m = if (e.kind == 1L) def.get(e.path!!, ArcTypes.EFL) else null
            if (m == null) return@mapIndexedNotNull null
            val v = votes[slot]; val best = GROUPS.reduce { a, g -> if (v.getValue(g) > v.getValue(a)) g else a }
            val trail = slot == 0 && v.getValue(best) == 0 && Fx.readEfl(m.data).els.any { it.type == TRAIL }
            Effect(slot, e.path!!, if (v.getValue(best) > 0) best else if (trail) "square" else null, v, trail)
        }
        return Effects(list, calls)
    }

    /** a stored choice -> a whole one, every value within its range */
    fun read(f: FxChoice?): FxChoice {
        fun n(v: Double, lo: Double, hi: Double) = if (v.isFinite()) maxOf(lo, minOf(hi, v)) else 1.0
        fun tone(c: FxTone) = FxTone(c.on, ((if (c.hue.isFinite()) maxOf(-3600.0, minOf(3600.0, c.hue)) else 0.0) % 360 + 360) % 360, n(c.sat, 0.0, 2.0), n(c.v, 0.2, 2.0), c.white)
        if (f == null) return FxChoice()
        return FxChoice(f.all?.let(::tone), GROUPS.filter { f.groups[it] != null }.associateWith { tone(f.groups.getValue(it)) }, GROUPS.filter { f.from[it] in 0 until 30 }.associateWith { f.from.getValue(it) })
    }
    private operator fun IntRange.contains(v: Int?) = v != null && v >= first && v <= last
    /** the colour one group gets, or null = as in the game */
    fun colour(fx: FxChoice?, group: String?): FxTone? {
        val f = read(fx)
        if (group != null && group in f.from) return null
        return ((if (group != null) f.groups[group] else null) ?: f.all)?.takeIf { it.on }
    }
    fun any(fx: FxChoice?): Boolean = fx != null && read(fx).let { f -> f.from.isNotEmpty() || f.all?.on == true || f.groups.values.any { it.on } }
    /** the preview and the package use the same */
    fun paint(data: ByteArray, c: FxTone?): ByteArray = if (c == null) data else FxEdit.recolour(data, FxColour(tint = FxEdit.hsl2rgb(c.hue, 1.0, 0.5), white = c.white, sat = c.sat, light = c.v))
    /** other generals' effects may add this much to the file in memory */
    const val MORE = 512 * 1024
    /** the chosen effects in a character's plNNN_def.arc: other generals' first, then the colours. hasJoint(number): is it in the character's skeleton. -> the names of what changed */
    fun dress(game: Game, base: Int, arc: Arc, fx: FxChoice?, hasJoint: (Long) -> Boolean = { true }): List<String> {
        val f0 = read(fx); val from = LinkedHashMap(f0.from); val p = pl(base); val mine = effectsOf(game, base); val changed = ArrayList<String>(); var added = 0L
        val before = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Member, Boolean>()).also { it.addAll(arc.members) }
        for (g in GROUPS) {
            val other = from[g] ?: continue; val o = effectsOf(game, other); val calls = mine.calls.getValue(g); val theirs = o.calls.getValue(g)
            if (other == base || calls.isEmpty() || theirs.isEmpty()) { from.remove(g); continue }      // nothing to put there: the general's own, in their colour
            val at = "nativeWii/" + effectFile(other); val src = FxEdit.Src(pl(other), Arc.parse(game.read(at)!!)); val dst = FxEdit.Dst(p, listOf(arc)); val memo = HashMap<String, Int>()
            // the first call of the moves gets the other's first, and so on; the numbers of the calls stay, so the motions are not touched
            val put = calls.mapIndexed { i, rec -> rec to FxEdit.importCall(dst, src, theirs[i % theirs.size], memo, hasJoint) }.filter { it.second != 0 }
            val mef = Fx.mefOf(arc, p)!!; val list = Fx.readMef(mef.data).mapTo(ArrayList()) { it.raw }
            for ((rec, n) in put) list[rec] = list[n]
            mef.setData(FxEdit.writeMef(mef.data, list))
            for (m in arc.members) {
                if (m in before || m.disc != null) continue
                val was = src.arc.get(m.name, m.type) ?: if (m.type == ArcTypes.EFL) src.arc.members.firstOrNull { it.type == m.type && it.data.contentEquals(m.data) } else null
                if (was == null || !was.data.contentEquals(m.data)) throw IllegalArgumentException("${m.name}: tidak ada di file aslinya")
                m.disc = DiscRef(at, was.name, hex8(was.type)); added += m.size; changed.add(m.name)
            }
        }
        if (added > MORE) throw IllegalArgumentException("Efek dari karakter lain terlalu besar. Kurangi bagian yang diganti.")
        if (added > 0) {
            val battle = game.read("nativeWii/rom/battle.arc"); val orig = Arc.parse(game.read("nativeWii/" + effectFile(base))!!)
            val bad = if (battle != null) Fx.check(p, arc, Arc.parse(battle).members.mapTo(HashSet()) { it.name }, orig = orig) else emptyList()
            if (bad.isNotEmpty()) throw IllegalArgumentException("Efek dari karakter lain tidak bisa dipakai: ${bad[0]}")
        }
        val f = f0.copy(from = from)
        for (e in mine.list) {
            // another general's blows don't bring their trail: this one stays, in the colour of all effects
            val c = colour(f, if (e.trail && "square" in from) null else e.group) ?: continue; val m = arc.get(e.path, ArcTypes.EFL) ?: continue
            val d = paint(m.data, c)
            if (!d.contentEquals(m.data)) { m.setData(d); changed.add(e.path) }
        }
        return changed
    }
    /** is `now` the effect `was` with other colours and nothing else (size, layers, pictures, times)? */
    fun onlyColours(now: ByteArray, was: ByteArray): Boolean {
        if (now.size != was.size) return false
        val a: EflFile; val b: EflFile
        try { a = Fx.readEfl(now); b = Fx.readEfl(was) } catch (e: RuntimeException) { return false }
        if (a.els.map { it.colours.toList() } != b.els.map { it.colours.toList() }) return false
        val free = BooleanArray(now.size)
        for (e in b.els) for (o in e.colours) for (i in o until minOf(o + 4, free.size)) free[i] = true
        return now.indices.all { now[it] == was[it] || free[it] }
    }
}
