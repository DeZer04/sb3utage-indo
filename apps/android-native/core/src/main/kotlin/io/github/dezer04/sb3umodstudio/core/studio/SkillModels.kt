// The models that only a skill brings (port of skillmodels.js): Matsu's animals, Keiji's monkey, Motochika's net. They lie
// in the skill archives (plNNN_ab, _b, _bb, _lb and the three secret arts _zab0.._zab2), and most of them once more, byte
// for byte the same, in plNNN.arc (which the game loads first) and in rom/enemy/mNNN.arc. The list opens the skill
// archive's; the copies follow on export like those of a body (Sb3umod.kt), and in the open mod (Studio.follow).
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.HeadRow
import io.github.dezer04.sb3umodstudio.core.Member

object SkillModels {
    const val TITLE = "Model jurus (binatang, benda)"
    private val PACKS = listOf("_zab0", "_zab1", "_zab2", "_ab", "_b", "_bb", "_lb")

    /** what they are, named after a look at each one (the wolf stands among the weapons, where it always was) */
    private val NAMES = mapOf(
        "wp003_07" to "Tombak bor", "wp006_13" to "Monyet", "wp006_14" to "Cawan merah", "wp009_07" to "Jaring", "wp009_08" to "Jaring berduri", "wp014_09" to "Drone kecil",
        "wp017_19" to "Dango hijau", "wp017_20" to "Dango putih", "wp017_21" to "Dango merah muda", "wp017_22" to "Perahu kayu",
        "wp024_07" to "Beruang", "wp024_08" to "Serigala", "wp024_09" to "Elang", "wp024_10" to "Babi hutan", "wp024_11" to "Anak babi hutan", "wp024_12" to "Tikus tanah berhelm", "wp024_13" to "Tikus tanah", "wp024_14" to "Tikus tanah berpita",
        "wp025_07" to "Elang", "wp026_09" to "Pilar es", "wp029_08" to "Boneka mekanik",
    )
    /** the plain name of a model, null: it has none */
    fun nameOf(rmd: String): String? = NAMES[Studio.short(rmd)]

    /** the skill archives of a character, in the order of the list */
    fun paths(pl: String): List<String> = PACKS.map { "nativeWii/rom/player/$pl/$pl$it.arc" }

    /** taken: the names the list offers already. Each model once, only the character's own */
    fun models(pl: String, rows: Map<String, List<HeadRow>>, taken: Set<String>): List<ModelEntry> {
        val seen = HashSet(taken); val out = ArrayList<ModelEntry>()
        for (p in paths(pl)) for (r in rows[p] ?: emptyList())
            if (r.second == ArcTypes.RMD && r.first !in seen && Studio.short(r.first).startsWith("wp${pl.substring(2)}_")) { seen.add(r.first); out.add(ModelEntry(p, r.first)) }
        return out
    }

    /**
     * The motions of a skill model lie beside it: motion\plNNN\wpNNN_KK or wpNNN_KK_<archive>. The piglet has none of its own
     * and the boar's skeleton: it moves with the boar's. Never the character's own motions, which would tear it apart.
     */
    fun motions(arc: Arc, rmd: String): List<Member> {
        val own = Studio.short(rmd)
        fun of(n: String): List<Member> { val re = Regex("^$n(_[a-z]+\\d*)?$"); return arc.members.filter { it.type == ArcTypes.LMT && re.containsMatchIn(it.short) } }
        val found = of(own)
        return if (found.isNotEmpty() || own != "wp024_11") found else of("wp024_10")
    }
}
