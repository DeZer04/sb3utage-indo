// The Karakter section without its UI (studio.js): the 30 characters and their model groups, opening a model with its
// textures resolved like the game does, the weapons in hand, the motions, the parts (draws) the 3D view shows.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Draw
import io.github.dezer04.sb3umodstudio.core.Lmt
import io.github.dezer04.sb3umodstudio.core.Material
import io.github.dezer04.sb3umodstudio.core.Motion
import io.github.dezer04.sb3umodstudio.core.MotionRef
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.Rmd
import io.github.dezer04.sb3umodstudio.core.RmdModel
import io.github.dezer04.sb3umodstudio.core.RmdObject
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.TexInfo
import io.github.dezer04.sb3umodstudio.core.Weapons
import io.github.dezer04.sb3umodstudio.core.gl.RoleLayer
import io.github.dezer04.sb3umodstudio.core.gl.ShaderGen

class CharEntry(val pl: String, val name: String) { val id: String get() = pl.substring(2) }
class ModelEntry(val path: String, val rmd: String) {
    val label: String get() = rmd.substringAfterLast('\\')
    /** "Beruang": what a skill's model is; null for the others */
    val plain: String? get() = SkillModels.nameOf(rmd)
    /** the ARC's name without the character prefix: "model", "wep01_2p" ... */
    fun file(pl: String) = path.substringAfterLast('/').replace(pl, "").replace(".arc", "").removePrefix("_")
}
class ModelGroup(val title: String, val models: List<ModelEntry>)

/** a texture a model names: its short name, the resource path, the ARC that holds it now (null: not found) */
class TexRef(val name: String, val full: String, val path: String?) { var info: TexInfo? = null }

/** one part of the 3D view: a draw of the model (viewer.js buildMeshes order) */
class ViewDraw(val index: Int, val draw: Draw, val obj: RmdObject, val mat: Material, val layers: List<RoleLayer>) {
    val baseTex: String? get() = (layers.firstOrNull { it.role == "base" } ?: layers.firstOrNull())?.tex
    fun uses(tex: String) = layers.any { it.tex == tex }
}

class OpenedModel(val path: String, val rmd: String, val model: RmdModel, val refs: List<TexRef>, val texMap: Map<String, Rgba>) {
    val draws: List<ViewDraw> = viewDraws(model)
    fun drawsUsing(tex: String) = draws.filter { it.uses(tex) }
    val label: String get() = rmd.substringAfterLast('\\')
}

/** the meshes viewer.js builds for a model, in its order (the GL renderer uses the same list) */
fun viewDraws(m: RmdModel): List<ViewDraw> {
    val draws = if (m.draws.isNotEmpty()) m.draws else m.objects.mapIndexed { i, _ -> Draw(0, i, 0, 0, false) }
    val out = ArrayList<ViewDraw>()
    for (dr in draws) {
        val o = m.objects.firstOrNull { it.index == dr.obj } ?: continue
        val mat = m.materials.firstOrNull { it.index == dr.mat } ?: continue
        out.add(ViewDraw(out.size, dr, o, mat, mat.layers.map { RoleLayer(it, ShaderGen.role(it.tex)) }))
    }
    return out
}

class WeaponChoice(val value: String, val label: String)
class WeaponsInHand(val plan: List<Weapons.Attach>, val skipped: List<Weapons.Skip>, val textures: Map<String, Map<String, Rgba>>) {
    /** "wp000_00 → wep_j050, wep_j051 · ..." (the line under the 3D view) */
    val info: String get() {
        val by = LinkedHashMap<String, MutableList<String>>()
        for (p in plan) by.getOrPut(p.m.name) { ArrayList() }.add(p.where)
        return (by.map { (n, w) -> "$n → ${w.joinToString(", ")}" } + skipped.map { "${it.m.name}: ${it.why}" }).joinToString(" · ")
    }
}

/** one motion file of the Gerakan list (an optgroup) */
class MotionSet(val path: String, val name: String, val data: ByteArray, val label: String, val motions: List<Pair<MotionRef, String>>)

object Chars {
    val NAMES = listOf("Date Masamune", "Sanada Yukimura", "Ishida Mitsunari", "Tokugawa Ieyasu", "Saika Magoichi", "Kuroda Kanbei",
        "Maeda Keiji", "Tsuruhime", "Fuma Kotaro", "Chosokabe Motochika", "Otani Yoshitsugu", "Shimazu Yoshihiro", "Oichi",
        "Mori Motonari", "Honda Tadakatsu", "Oda Nobunaga", "Tachibana Muneshige", "Kobayakawa Hideaki", "Mogami Yoshiaki",
        "Tenkai", "Uesugi Kenshin", "Kasuga", "Sarutobi Sasuke", "Katakura Kojuro", "Matsu", "Maeda Toshiie", "Hojo Ujimasa",
        "Takeda Shingen", "Matsunaga Hisahide", "Otomo Sorin")
    fun name(pl: String) = pl.drop(2).toIntOrNull()?.let { NAMES.getOrNull(it) } ?: pl

    /** the characters the game has (renderChars) */
    fun list(s: Studio): List<CharEntry> = NAMES.mapIndexedNotNull { i, n ->
        val pl = "pl" + i.toString().padStart(3, '0')
        if (s.game.has("nativeWii/rom/player/$pl/${pl}_model.arc")) CharEntry(pl, n) else null
    }
    /** "Cari karakter…": name or number */
    fun matches(c: CharEntry, q: String) = q.isBlank() || c.name.lowercase().contains(q.trim().lowercase()) || c.pl.contains(q.trim().lowercase())

    private val OWN = Regex("^.+/rom/player/(pl\\d{3})/")
    /**
     * The character a player file belongs to (charOf of studio.js). A model's pictures, motions and weapons are its own
     * character's, whatever list was unfolded since: open, weaponChoices, weaponsInHand and motions ask this first.
     */
    fun charOf(path: String): String? = OWN.find(path)?.groupValues?.get(1)

    /** toggleChar: Kostum 1/2, Senjata kostum 1/2, Senjata bawaan, Close-up cutscene, Model jurus (only groups with an RMD) */
    fun groups(s: Studio, pl: String): List<ModelGroup> {
        val dir = "nativeWii/rom/player/$pl/"
        fun f(n: String) = dir + pl + n
        val groups = listOf(
            "Kostum 1" to listOf(f("_model.arc")), "Kostum 2" to listOf(f("_model_2p.arc")),
            "Senjata kostum 1" to (0..6).map { f("_wep0$it.arc") }, "Senjata kostum 2" to (0..6).map { f("_wep0${it}_2p.arc") },
            "Senjata bawaan" to listOf(f("_def.arc")),
            "Close-up cutscene" to listOf(f("_ev_face.arc"), f("_ev_hand.arc"), f("_ev_face_2p.arc"), f("_ev_hand_2p.arc")),
        )
        s.heads(groups.flatMap { it.second } + SkillModels.paths(pl))
        val offered = HashSet<String>()
        val out = groups.map { (title, paths) ->
            ModelGroup(title, paths.flatMap { p -> (s.heads[p] ?: emptyList()).filter { it.second == ArcTypes.RMD }.map { offered.add(it.first); ModelEntry(p, it.first) } })
        }
        return (out + ModelGroup(SkillModels.TITLE, SkillModels.models(pl, s.heads, offered))).filter { it.models.isNotEmpty() }
    }

    /** openModel + modelTextures: the model with every texture its materials name, resolved like the game (this ARC first) */
    fun open(s: Studio, path: String, rmd: String, char: String?, maxView: Int): OpenedModel {
        val m = s.getArc(path).get(rmd, ArcTypes.RMD) ?: throw IllegalArgumentException("Member tidak ditemukan: $rmd")
        val model = Rmd.parse(m.data)
        val (refs, texMap) = textures(s, path, rmd, model, charOf(path) ?: char, maxView)
        return OpenedModel(path, rmd, model, refs, texMap)
    }

    fun textures(s: Studio, path: String, rmdName: String, model: RmdModel, char: String?, maxView: Int): Pair<List<TexRef>, Map<String, Rgba>> {
        val refs = ArrayList<TexRef>()
        val names = LinkedHashSet<String>().apply { addAll(model.textures); model.materials.forEach { mt -> mt.layers.forEach { add(it.tex) } } }
        for (nm in names) {
            val full = model.wrapper.texPaths.firstOrNull { Studio.short(it) == nm } ?: (rmdName.substring(0, rmdName.lastIndexOf('\\') + 1) + nm)
            val found = s.findMember(full, ArcTypes.TEX, path, char)
            refs.add(TexRef(nm, full, found?.first))
        }
        val texMap = LinkedHashMap<String, Rgba>()
        for (r in refs) {
            if (r.path == null) continue
            val t = viewTexture(s, r, maxView) ?: continue
            texMap[r.name] = t; r.info = t.tex
        }
        return refs to texMap
    }

    /** a texture for the 3D view: level 0, or a smaller mip when larger than maxView */
    fun viewTexture(s: Studio, ref: TexRef, maxView: Int): Rgba? {
        val arc = s.getArc(ref.path ?: return null); val m = arc.get(ref.full, ArcTypes.TEX) ?: return null
        val t = Tex.parse(m.data); val p = arc.get(ref.full, ArcTypes.PLT)
        var k = 0
        while (k + 1 < t.levels.size && maxOf(t.levels[k].w, t.levels[k].h) > maxView && t.levels[k + 1].size > 0) k++
        return Tex.rgba(m.data, p?.data, k)
    }

    // -------------------------------------------------------------------------------------------- weapons in hand
    /** loadWeaponChoices: (choices, the one shown first); empty when the model has no weapon joints */
    fun weaponChoices(s: Studio, openChar: String?, path: String, model: RmdModel): Pair<List<WeaponChoice>, String> {
        val char = charOf(path) ?: openChar
        if (char == null || !Regex("_model(_2p)?\\.arc$").containsMatchIn(path) || model.bones.none { Regex("^wep_j\\d+$", RegexOption.IGNORE_CASE).matches(it.name) })
            return emptyList<WeaponChoice>() to ""
        val c2 = path.endsWith("_model_2p.arc"); val dir = "nativeWii/rom/player/$char/"
        fun wep(k: Int) = "$dir${char}_wep0$k${if (c2) "_2p" else ""}.arc"
        s.heads((0..6).map { wep(it) } + path)
        fun hasWeapons(p: String) = (s.heads[p] ?: emptyList()).any { it.second == ArcTypes.RMD && Regex("^wp", RegexOption.IGNORE_CASE).containsMatchIn(Studio.short(it.first)) }
        val out = ArrayList<WeaponChoice>()
        if (hasWeapons(path)) out.add(WeaponChoice(path, "Senjata di file model"))
        for (k in 0..6) { val p = wep(k); if (s.game.has(p) && hasWeapons(p)) out.add(WeaponChoice(p, "Senjata set $k")) }
        if (s.game.has("$dir${char}_def.arc")) out.add(WeaponChoice("$dir${char}_def.arc", "Senjata bawaan (def)"))
        val first = out.firstOrNull { Regex("_wep0\\d").containsMatchIn(it.value) } ?: out.firstOrNull()
        return out to (first?.value ?: "")
    }

    /** showWeapons: the weapon models of an ARC on the body, with their textures */
    fun weaponsInHand(s: Studio, arcPath: String, body: RmdModel, char: String?, maxView: Int): WeaponsInHand {
        val arc = s.getArc(arcPath)
        val models = ArrayList<Weapons.WeaponModel>()
        for (m in arc.members.filter { it.type == ArcTypes.RMD }) {
            if (arcPath.endsWith("_def.arc") && !Regex("^wp\\d{3}_2\\d").containsMatchIn(m.short)) continue    // the default weapons wpNNN_2x
            if (!Regex("^wp", RegexOption.IGNORE_CASE).containsMatchIn(m.short)) continue                     // the body itself
            models.add(Weapons.WeaponModel(m.short, Rmd.parse(m.data), m.name))
        }
        val (plan, skipped) = Weapons.weaponPlan(body, models)
        val tex = LinkedHashMap<String, Map<String, Rgba>>()
        for (p in plan) { val rmd = p.m.tag as String; if (rmd !in tex) tex[rmd] = textures(s, arcPath, rmd, p.m.model, charOf(arcPath) ?: char, maxView).second }
        return WeaponsInHand(plan, skipped, tex)
    }

    // -------------------------------------------------------------------------------------------- motions
    /** loadMotions: the Gerakan groups for a model (empty: "Pose diam" only) */
    fun motions(s: Studio, openChar: String?, path: String, rmd: String, model: RmdModel): List<MotionSet> {
        val char = charOf(path) ?: openChar
        val rooted = model.wrapper.joints >= 10 && model.wrapper.records.any { it.joint == 0 && it.parent == 0xFF }
        val enemy = path.contains("/rom/enemy/")
        val em = if (enemy) Regex("^em(\\d\\d)\\d\\d_").find(Studio.short(rmd)) else null
        if (em != null && rooted) {
            val out = ArrayList<MotionSet>()
            for (m in s.getArc(path).members) {
                if (m.type != ArcTypes.LMT || !(m.short == "em" + em.groupValues[1] || m.short.startsWith("emdamage"))) continue
                val label = if (m.short.startsWith("emdamage")) "Terkena serangan · ${m.short}" else "Prajurit · ${m.short}"
                out.add(MotionSet(path, m.name, m.data, label, Lmt.listMotions(m.data).map { it to Lmt.motionLabel(m.short, m.short, it) }))
            }
            return out
        }
        // a model of a skill: the motions beside it, never the character's
        if (char != null && path in SkillModels.paths(char))
            return SkillModels.motions(s.getArc(path), rmd).map { m -> MotionSet(path, m.name, m.data, m.short, Lmt.listMotions(m.data).map { it to "Gerakan ${it.index}" }) }
        if (char == null || !rooted || enemy) return emptyList()
        val dir = "nativeWii/rom/player/$char/"
        val files = s.heads(listOf("$dir${char}_def.arc", "$dir$char.arc", "$dir${char}_id.arc"))
        val seen = HashSet<String>(); val found = ArrayList<Pair<String, String>>()
        for (p in files) for ((name, type) in s.heads.getValue(p)) {
            val sh = Studio.short(name)
            if (type != ArcTypes.LMT || name in seen || !(sh.startsWith(char) || sh.startsWith("pldamage"))) continue
            seen.add(name); found.add(p to name)
        }
        // the battle set (plNNN, its motion 0 is the standing idle) first, then plNNN_pl (character screens), the rest
        fun rank(n: String) = Studio.short(n).let { if (it == char) 0 else if (it.endsWith("_pl")) 1 else if (it.startsWith("pldamage")) 3 else 2 }
        return found.sortedBy { rank(it.second) }.map { (p, name) ->
            val d = s.getArc(p).get(name, ArcTypes.LMT)!!.data
            MotionSet(p, name, d, Lmt.motionSetLabel(Studio.short(name)), Lmt.listMotions(d).map { it to Lmt.motionLabel(Studio.short(name), char, it) })
        }
    }
    /** the Gerakan list: the battle set by kind of motion, the others under their own name (motionOptions); keys "set:index" */
    fun motionGroups(sets: List<MotionSet>, char: String?): List<Pair<String, List<Pair<String, String>>>> = sets.flatMapIndexed { k, set ->
        val file = Studio.short(set.name); val by = LinkedHashMap<String, MutableList<Pair<String, String>>>()
        for ((ref, label) in set.motions) by.getOrPut((if (char != null) Lmt.motionGroup(file, char, ref.index) else null) ?: set.label) { ArrayList() }.add("$k:${ref.index}" to label)
        by.toList().sortedBy { (g, _) -> Lmt.GROUPS.indexOfFirst { it.first == g } }
    }
    fun readMotion(set: MotionSet, ref: MotionRef): Motion = Lmt.readMotion(set.data, ref)
}
