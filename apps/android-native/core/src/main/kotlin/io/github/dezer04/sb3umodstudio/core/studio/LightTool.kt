// "Ringankan" without its UI (port of the light tool of m3dtools.js): fewer triangles for the open model or one part of
// it, seen while the slider moves, with the size before and after; what is applied goes into the mod as one undo step.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Geometry
import io.github.dezer04.sb3umodstudio.core.Lighten
import io.github.dezer04.sb3umodstudio.core.ObjMesh
import io.github.dezer04.sb3umodstudio.core.idNum

/** a part in the "Bagian" list; name "*" = all of them */
class LightPart(val name: String, val label: String)

/**
 * what the panel shows after a step. bytes1 is null until the size was measured (measure()); state: "" while not known,
 * kind 'w' still heavy, 'k' fine, ' ' nothing to compare with.
 */
class LightView(val tris0: Int, val tris1: Int, val kb0: String, val kb1: String?, val sizePart: Float, val title: String, val text: String, val kind: Char, val canApply: Boolean)

class LightTool(private val s: Studio, val path: String, val rmd: String) {
    companion object {
        const val ALL = "*"
        const val NOT_ENOUGH = "Bagian ini saja belum cukup. Pilih \"Semua bagian\", atau buang bagian yang disembunyikan."
        fun kb(n: Long): String = idNum((n + 1023) / 1024)
        fun kb(n: Int): String = kb(n.toLong())
    }

    private val li = Lighten(Model3d.bytesNow(s, path, rmd))
    private val was = li.rmd.size
    private val orig = Model3d.original(s, path, rmd)
    /** the first size that counts as heavy; 0 = a model the game does not have */
    private val limit = if (orig.first > 0) Lighten.heavyFrom(orig.first) else 0L
    private val shapes: Map<String, Geometry> = LinkedHashMap<String, Geometry>().also { m -> li.meshes.forEach { m[it.name] = ObjMesh.geometryOf(li.E, it) } }

    val parts: List<LightPart> = listOf(LightPart(ALL, "Semua bagian")) +
        li.meshes.mapIndexed { k, m -> LightPart(m.name, "${m.name} (${idNum(li.triangles(k))} segitiga${if (li.drawn[k]) "" else ", disembunyikan"})") }
    /** triangles of parts that are not drawn; the tick for them shows only when there are some, next to drawn ones */
    val hiddenTris: Int = li.meshes.indices.sumOf { if (li.drawn[it]) 0 else li.triangles(it) }
    val canDrop: Boolean = hiddenTris > 0 && li.drawn.any { it }
    /** "Cari yang pas" is for a heavy model */
    val canFit: Boolean = limit > 0 && was >= limit

    var part = ALL; private set
    var keep = 100; private set
    var drop = false; private set
    private var plan: Map<Int, IntArray> = emptyMap()
    private var bytes: ByteArray? = null
    init { set(ALL, 100, false) }

    private fun chosen() = li.meshes.indices.filter { if (part == ALL) li.drawn[it] else li.meshes[it].name == part }
    private fun dropped() = if (drop && canDrop) li.meshes.indices.filter { !li.drawn[it] } else emptyList()

    /** the fields changed: a new plan (the size is measured apart, it takes longer) */
    fun set(part: String, keep: Int, drop: Boolean) {
        this.part = if (part == ALL || li.meshes.any { it.name == part }) part else ALL
        this.keep = keep.coerceIn(5, 100); this.drop = drop
        plan = li.plan(chosen(), this.keep / 100.0)
        bytes = null
    }
    /** the parts' shapes for the 3D view: with the plan, or as the model is now */
    fun shapes(withPlan: Boolean = true): Map<String, Geometry> {
        if (!withPlan) return shapes
        val out = LinkedHashMap<String, Geometry>()
        li.meshes.forEachIndexed { k, m ->
            val g = shapes.getValue(m.name); val ix = plan[k]
            out[m.name] = if (ix == null || ix === m.index) g else Geometry(g.pos, g.nrm, g.uv, g.uv1, g.col, g.skinI, g.skinW, ix, g.uvi)
        }
        return out
    }
    /** the size is the real one: the model is written as it would go into the mod */
    fun measure() { if (bytes == null) bytes = li.bytes(plan, dropped()) }
    /** what is known for these exact fields already */
    val measured: Boolean get() = bytes != null

    private fun trisNow(): Int { val d = dropped(); var n = 0; li.meshes.forEachIndexed { k, m -> if (k !in d) n += (plan[k] ?: m.index).size / 3 }; return n }
    fun view(): LightView {
        val all = li.triangles(); val now = trisNow(); val n = bytes?.size
        var title = ""; var text = ""; var kind = ' '
        if (n != null) {
            if (limit == 0L) text = "Model ini tidak ada di game asli, jadi tidak ada ukuran pembandingnya."
            else if (n >= limit) { kind = 'w'; title = "Masih berat."; text = "Kurangi ${kb(n - limit + 1)} KB lagi supaya tanda \"Model berat\" hilang." }
            else if (was >= limit) {
                kind = 'k'; title = "Tanda \"Model berat\" hilang."
                if (Lighten.cornersMany(li.corners, orig.second)) text = "Titiknya masih lebih dari 2 kali aslinya. Makin sedikit, makin ringan di HP."
            } else { kind = 'k'; text = "Model ini tidak termasuk berat." }
        }
        return LightView(all, now, kb(was), n?.let { kb(it) }, if (n != null) n.toFloat() / was else 1f, title, text, kind, n != null && !(n >= was && now == all))
    }

    /** the most triangles with which the sign "Model berat" is gone; false = this part alone is not enough */
    fun fit(progress: (String) -> Unit = {}): Boolean {
        // a little below the limit, so a small edit afterwards does not bring the sign back
        val r = li.fitBelow(chosen(), Math.floor(limit * 0.98), dropped(), 0.05) { progress("Mencari ukuran yang pas… $it") } ?: return false
        set(part, Math.floor(100 * r.keep).toInt(), drop)
        return true
    }

    /** into the mod; returns the note ("diringankan (5.120 → 2.560 segitiga)") */
    fun apply(): String {
        measure()
        val b = bytes!!; val t0 = li.triangles(); val t1 = trisNow()
        val note = if (t1 == t0) "dirapikan (${kb(was)} → ${kb(b.size)} KB)" else "diringankan (${idNum(t0)} → ${idNum(t1)} segitiga)"
        Model3d.putModel(s, path, rmd, "Ringankan ${Studio.short(rmd)}", note, b)
        return note
    }
}
