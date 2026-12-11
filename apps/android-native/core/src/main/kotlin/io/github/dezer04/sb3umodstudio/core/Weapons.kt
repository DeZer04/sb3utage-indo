// Texture index of the disc (texindex.js, without the browser cache) and weapon swaps (weapons.js).
package io.github.dezer04.sb3umodstudio.core

/** every TEX member of the disc from the ARC entry tables only: rows [arc, name id, size, has PLT] */
class TexIndexData(val arcs: List<String>, val names: List<String>, val rows: IntArray) { val count get() = rows.size / 4 }

object TexIndex {
    fun indexKey(game: Game): String = if (game.tmd != null) "v1:${game.tmd}" else "v1:${game.kind}:${game.label}:${game.sizes.size}"

    fun build(game: Game, onProgress: ((Int, Int) -> Unit)? = null): TexIndexData {
        val paths = game.sizes.keys.filter { it.endsWith(".arc") && !Regex("^nativeWii/(sound|movie)/").containsMatchIn(it) }.sorted()
        val tables = game.heads(paths, onProgress)
        return fromTables(paths, tables)
    }

    fun fromTables(paths: List<String>, tables: Map<String, List<HeadRow>>): TexIndexData {
        val arcs = ArrayList<String>(); val names = ArrayList<String>(); val nameId = HashMap<String, Int>(); val rows = ArrayList<Int>()
        for (p in paths) {
            val t = tables[p] ?: continue
            val plts = t.filter { it.second == ArcTypes.PLT }.map { it.first }.toHashSet()
            var ai = -1
            for ((n, ty, size) in t) {
                if (ty != ArcTypes.TEX) continue
                if (ai < 0) { ai = arcs.size; arcs.add(p) }
                val ni = nameId.getOrPut(n) { names.add(n); names.size - 1 }
                rows.add(ai); rows.add(ni); rows.add(size); rows.add(if (n in plts) 1 else 0)
            }
        }
        return TexIndexData(arcs, names, rows.toIntArray())
    }

    /** top folder of a disc path for browsing: rom/jpn, rom/stage, ..., rom (files right in rom/) */
    fun folderOf(path: String): String {
        val p = path.split('/')
        if (p.getOrNull(1) == "rom") return if (p.size > 3) "rom/" + p[2] else "rom"
        return p.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: path
    }

    // what a texture is, from its resource path; the first rule that matches wins (patterns on the name with '/')
    val CATEGORIES: List<Triple<String, String, Regex>> = listOf(
        Triple("karakter", "Karakter & senjata", Regex("^model/game/(pl\\d|wp\\d)", RegexOption.IGNORE_CASE)),
        Triple("prajurit", "Prajurit & senjata musuh", Regex("^model/game/(army|we\\d|em\\d)", RegexOption.IGNORE_CASE)),
        Triple("objek", "Objek, item & kuda", Regex("^model/game/", RegexOption.IGNORE_CASE)),
        Triple("lambang", "Lambang & bendera", Regex("/kamon/|^stage/common/flag/", RegexOption.IGNORE_CASE)),
        Triple("stage", "Stage, peta & latar menu", Regex("^stage/", RegexOption.IGNORE_CASE)),
        Triple("efek", "Efek", Regex("^effect/", RegexOption.IGNORE_CASE)),
        Triple("dialog", "Teks cerita & dialog", Regex("^msg/", RegexOption.IGNORE_CASE)),
        Triple("cutscene", "Teks cutscene", Regex("^id/texture/jpn/(evp|evm|evt|evi|cd)(/|\\d)", RegexOption.IGNORE_CASE)),
        Triple("huruf", "Huruf & nama (cp_)", Regex("^id/texture/jpn/cp_", RegexOption.IGNORE_CASE)),
        Triple("menu", "Menu & antarmuka", Regex("^id/", RegexOption.IGNORE_CASE)),
        Triple("lain", "Lainnya", Regex(".")),
    )
    fun categoryOf(name: String): String { val n = name.replace('\\', '/'); return CATEGORIES.first { it.third.containsMatchIn(n) }.first }
    /** a finer group inside the category: the folder the texture lives in */
    fun groupOf(name: String): String {
        val p = name.split('\\')
        if (p[0] == "msg" && p.size > 1) return p[1].replace(Regex("_\\d+$"), "")
        return if (p.size > 1) p[p.size - 2] else p[0]
    }
}

object Weapons {
    private fun short(p: String) = p.substringAfterLast('\\')
    private fun roleOf(n: String) = Regex("_([A-Za-z]{2})$").find(n)?.groupValues?.get(1)?.uppercase() ?: n
    private fun twoP(n: String) = Regex("_2p(_|$)", RegexOption.IGNORE_CASE).containsMatchIn(n)

    class Slot(val set: Int, val costume: Int, val path: String)
    fun weaponSlots(game: Game, pl: String): List<Slot> {
        val out = ArrayList<Slot>()
        for (s in 0..6) for (c in listOf(1, 2)) {
            val p = "nativeWii/rom/player/$pl/${pl}_wep${s.toString().padStart(2, '0')}${if (c == 2) "_2p" else ""}.arc"
            if (game.has(p)) out.add(Slot(s, c, p))
        }
        return out
    }

    class SwapPlan(val arc: Arc?, val mapping: List<Pair<String, String>>, val warnings: List<String>, val errors: List<String>)

    /** put weapon set A's models and textures into slot B (current versions of both ARCs) */
    fun planSwap(pl: String, srcArc: Arc, dstArc: Arc, srcPath: String, dstPath: String, defArc: Arc? = null): SwapPlan {
        val errors = ArrayList<String>(); val warnings = ArrayList<String>(); val mapping = ArrayList<Pair<String, String>>()
        val sR = srcArc.members.filter { it.type == ArcTypes.RMD }; val dR = dstArc.members.filter { it.type == ArcTypes.RMD }
        if (sR.isEmpty() || dR.isEmpty()) errors.add("Tidak ada model senjata di salah satu file.")
        if (sR.size != dR.size) errors.add("Jumlah model berbeda: sumber ${sR.size}, slot tujuan ${dR.size}. Game mencari ${dR.joinToString(", ") { it.short }}.")
        if (errors.isNotEmpty()) return SwapPlan(null, mapping, warnings, errors)
        val out = Arc(dstArc.version, dstArc.members.mapTo(ArrayList()) { it.copy() })
        val dir = sR[0].name.substring(0, sR[0].name.lastIndexOf('\\') + 1)
        fun owned(name: String) = Regex("^wp\\d{3}_", RegexOption.IGNORE_CASE).containsMatchIn(short(name))
        val dTex = dstArc.members.filter { it.type == ArcTypes.TEX && owned(it.name) }
        val sTexNames = LinkedHashSet<String>()
        for (r in sR) for (p in Rmd.parseWrapper(r.data).texPaths) sTexNames.add(p)
        val pathMap = LinkedHashMap<String, String>()
        val dPrefix = short(dR[0].name)
        for (p in sTexNames) {
            val sm = srcArc.get(p, ArcTypes.TEX)
            if (sm == null) { warnings.add("Tekstur ${short(p)} tidak ada di ${srcPath.substringAfterLast('/')}; jalurnya dibiarkan."); continue }
            if (!owned(p)) {
                pathMap[p] = p
                if (out.get(p, ArcTypes.TEX) == null) { out.members.add(Member(p, ArcTypes.TEX, sm.flags, data = sm.data)); mapping.add(short(p) to short(p) + " (ditambah)") }
                continue
            }
            val role = roleOf(short(p))
            val target = dTex.firstOrNull { t -> roleOf(short(t.name)) == role && twoP(t.name) == twoP(p) && t.name !in pathMap.values }
                ?: dTex.firstOrNull { t -> roleOf(short(t.name)) == role && t.name !in pathMap.values }
            val to = target?.name ?: (dir + dPrefix + "_" + role)
            pathMap[p] = to
            val i = out.find(to, ArcTypes.TEX)
            if (i >= 0) out.members[i].setData(sm.data, sm.flags) else out.members.add(Member(to, ArcTypes.TEX, sm.flags, data = sm.data))
            mapping.add(short(p) to short(to) + (if (i >= 0) "" else " (baru)"))
        }
        sR.forEachIndexed { k, s ->
            val d = dR[k]; val sw = Rmd.parseWrapper(s.data); val dw = Rmd.parseWrapper(d.data)
            val paths = sw.texPaths.map { pathMap[it] ?: it }
            out.members[out.find(d.name, ArcTypes.RMD)].setData(Rmd.setTexPaths(s.data, paths), s.flags)
            mapping.add(s.short to d.short)
            if (sw.joints != dw.joints) warnings.add("${s.short} punya ${sw.joints} joint, ${d.short} di slot ini ${dw.joints}: bagian yang digerakkan game bisa berbeda.")
            if (defArc != null) {
                fun has(n: String) = defArc.members.any { it.type == ArcTypes.LMT && short(it.name) == n }
                if (has(s.short) && !has(d.short)) warnings.add("${s.short} punya animasi sendiri (motion ${s.short}); slot ${d.short} tidak, jadi bagian bergeraknya akan diam.")
                if (!has(s.short) && has(d.short)) warnings.add("Slot ${d.short} memainkan animasi ${d.short}; joint ${s.short} mungkin tidak cocok dengannya.")
            }
        }
        val used = pathMap.values.toHashSet()
        for (t in dTex) if (t.name !in used) warnings.add("Tekstur slot ${t.short} tidak dipakai lagi (dibiarkan).")
        return SwapPlan(out, mapping, warnings, errors)
    }

    class WeaponModel(val name: String, val model: RmdModel, val tag: Any? = null)
    class Attach(val m: WeaponModel, val attach: Int, val where: String)
    class Skip(val m: WeaponModel, val why: String)

    /** which weapon models of a set go where on the character (weapon joints wep_j05x, scabbards on body bones, rigs) */
    fun weaponPlan(body: RmdModel, models: List<WeaponModel>): Pair<List<Attach>, List<Skip>> {
        val joints = body.bones.mapIndexed { i, b -> b.name to i }.filter { Regex("^wep_j\\d+$", RegexOption.IGNORE_CASE).matches(it.first) }
            .sortedWith { a, b -> localeCompare(a.first, b.first) }
        val plan = ArrayList<Attach>(); val skipped = ArrayList<Skip>()
        val rigid = ArrayList<WeaponModel>(); val rigs = ArrayList<WeaponModel>()
        for (m in models) {
            val recs = m.model.wrapper.records
            val bodyJoint = HashMap<Int, String?>().also { mm -> body.wrapper.records.forEach { r -> mm[r.joint] = body.bones.getOrNull(r.node)?.name } }
            val named = recs.isNotEmpty() && recs.all { r -> r.joint != 0 && bodyJoint[r.joint] == m.model.bones.getOrNull(r.node)?.name }
            when {
                named -> plan.add(Attach(m, -1, "tulang " + recs.joinToString(", ") { m.model.bones[it.node].name }))
                m.model.wrapper.joints > 12 -> skipped.add(Skip(m, "punya rig sendiri (digerakkan motion senjatanya di game)"))
                m.model.wrapper.joints > 0 -> rigs.add(m)
                else -> rigid.add(m)
            }
        }
        if (rigid.isNotEmpty() && joints.isNotEmpty()) {
            joints.forEachIndexed { k, (n, bi) -> plan.add(Attach(if (rigid.size == 1) rigid[0] else rigid[k % rigid.size], bi, n)) }
        } else for (m in rigid) skipped.add(Skip(m, "tidak ada joint senjata (wep_j05x) di badan"))
        rigs.forEachIndexed { k, m ->
            if (joints.isNotEmpty()) plan.add(Attach(m, joints[k % joints.size].second, joints[k % joints.size].first + " (rig, pose diam)"))
            else skipped.add(Skip(m, "rig sendiri, tidak ada joint senjata di badan"))
        }
        return plan to skipped
    }

    /** String.prototype.localeCompare for the ASCII bone names: case-insensitive first, lower case before upper */
    fun localeCompare(a: String, b: String): Int {
        val c = a.compareTo(b, ignoreCase = true)
        if (c != 0) return c
        for (i in 0 until minOf(a.length, b.length)) if (a[i] != b[i]) return if (a[i].isLowerCase()) -1 else 1
        return a.length - b.length
    }
}
