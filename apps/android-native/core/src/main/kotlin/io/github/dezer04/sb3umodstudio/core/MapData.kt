// The Peta view's data (ports of the data parts of stage.js and of battlefield.js): TSS prop placements, gimmick
// motions, the players' start, the battlefield's soldiers (enemy groups, battalions) and their models (posed in their
// idle stance, weapons in hand), the mission's lights and fog, and the whole scene a stage + mission loads (load() of
// stage.js without the viewer). three.js math (Quaternion, Matrix4.compose, applyQuaternion) is reproduced exactly.
package io.github.dezer04.sb3umodstudio.core

class TssPlacement(val name: String, val pos: FloatArray, val quat: FloatArray, val scale: FloatArray, val kind: Long)
class MissionStart(val pos: List<FloatArray>, val angY: List<Float>)
class GimmickMotion(val motion: Motion, val lmt: String, val index: Int)
class Spawn(val emId: Long, val num: Int, val pos: List<Double>, val angY: Double, val ofs: List<List<Double>>?, val army: Any?, val weapon: Any?,
            val costume: Any?, val from: String, val ring: Int, val obj: XfsObject)
class EnemyVariant(val key: String, var member: Member? = null, var lod: Member? = null)
class EnemyModels(val byId: LinkedHashMap<Int, MutableList<EnemyVariant>>, val officers: List<Member>, val weapons: LinkedHashMap<String, Member>, val motions: LinkedHashMap<Int, Member>)
/** a model posed on the CPU (posedWorld = the bones' world matrices of that pose; null = left as it was) */
class PosedModel(val model: RmdModel, val posedWorld: List<DoubleArray>?)

object MapData {
    const val TSS = 0x015d1b6b
    const val XFS_MISSION = 0x19db4587
    const val SDL = 0x4c0db839
    const val XFS_GROUPS = 0x3cd26cfd
    const val XFS_BATTALIONS = 0x2be3a5ba
    private val ARMY = listOf("sekutu", "sekutu", "musuh")

    // -------------------------------------------------------------------------------------------- stage.js
    fun parseTss(d: ByteArray): List<TssPlacement> {
        if (!(d.size > 4 && d[1].toInt() == 0x54 && d[2].toInt() == 0x53 && d[3].toInt() == 0x53)) throw IllegalArgumentException("not a TSS")
        val n = d.be16(6); val out = ArrayList<TssPlacement>()
        for (i in 0 until n) {
            val e = 8 + 0x60 * i
            if (e + 0x60 > d.size) break
            out.add(TssPlacement(d.cstr(e + 4, e + 36), floatArrayOf(d.f32(e + 0x24), d.f32(e + 0x28), d.f32(e + 0x2C)),
                floatArrayOf(d.f32(e + 0x34), d.f32(e + 0x38), d.f32(e + 0x3C), d.f32(e + 0x40)), floatArrayOf(d.f32(e + 0x44), d.f32(e + 0x48), d.f32(e + 0x4C)), d.be32(e + 0x5C)))
        }
        return out
    }

    /** the motion of a moving gimmick model (stNNN-e-NAME): stNNN-m-NAME, a common one named like it, or stNNN_MMM */
    fun gimmickMotion(name: String, model: RmdModel, lmts: List<Member>): GimmickMotion? {
        val joints = model.wrapper.records.map { it.joint }.toHashSet()
        if (joints.isEmpty()) return null
        val base = name.replaceFirst(Regex("^.*?-e-"), "").replace(Regex("\\d+$"), "")
        val order = listOf<(Member) -> Boolean>({ l -> l.short == name.replaceFirst("-e-", "-m-") }, { l -> base.isNotEmpty() && l.short == base },
            { l -> Regex("^st\\d{3}_\\d{3}$").matches(l.short) })
        for (test in order) for (l in lmts.filter(test)) {
            val list = Lmt.listMotions(l.data)
            val pick = list.firstOrNull { it.loop != 0xFFFFFFFFL && it.frames > 2 } ?: list.firstOrNull() ?: continue
            val motion = Lmt.readMotion(l.data, pick)
            if (motion.tracks.all { it.joint == 255 || it.joint in joints }) return GimmickMotion(motion, l.name, pick.index)
        }
        return null
    }

    /** the players' start of a mission settings XFS (the first "n vec4 (w = 0) then n angles" run of its data) */
    fun parseMissionStart(d: ByteArray): MissionStart? {
        if (!(d.size > 4 && d[1].toInt() == 0x53 && d[2].toInt() == 0x46 && d[3].toInt() == 0x58)) return null
        var o = d.be32(12)
        while (o + 8 <= d.size) {
            val oi = o.toInt()
            val n = d.be32(oi)
            if (n < 1 || n > 4 || oi + 8 + 20 * n > d.size) { o += 4; continue }
            val pos = ArrayList<FloatArray>()
            for (i in 0 until n.toInt()) {
                val b = oi + 4 + 16 * i; val x = d.f32(b); val y = d.f32(b + 4); val z = d.f32(b + 8)
                if (d.be32(b + 12) != 0L || !(Math.abs(x) < 2e5 && Math.abs(y) < 5e4 && Math.abs(z) < 2e5) || (Math.abs(x) < 100 && Math.abs(z) < 100)) break
                pos.add(floatArrayOf(x, y, z))
            }
            if (pos.size.toLong() != n) { o += 4; continue }
            val q = oi + 4 + 16 * n.toInt()
            if (d.be32(q) != n) { o += 4; continue }
            val angY = pos.indices.map { d.f32(q + 4 + 4 * it) }
            if (angY.all { Math.abs(it) <= 720 }) return MissionStart(pos, angY)
            o += 4
        }
        return null
    }

    // -------------------------------------------------------------------------------------------- battlefield.js
    private fun num(v: Any?): Double = when (v) { is Number -> v.toDouble(); is Boolean -> if (v) 1.0 else 0.0; else -> 0.0 }
    private fun truthy(v: Any?): Boolean = when (v) { null -> false; is Number -> v.toDouble() != 0.0 && !v.toDouble().isNaN(); is Boolean -> v; is String -> v.isNotEmpty(); else -> true }
    private fun vec(v: Any?): List<Double> = (v as? List<*>)?.map { num(it) } ?: emptyList()

    /** where a mission puts its soldiers and officers */
    fun missionSpawns(missionArc: Arc): List<Spawn> {
        val out = ArrayList<Spawn>()
        fun add(o: XfsObject?, pos: List<Double>, angY: Any?, from: String, ring: Int) {
            if (o == null || !o.props.containsKey("mEmId")) return
            val ofs = ((o["mPosOfs"] as? List<*>) ?: emptyList<Any?>()).filterIsInstance<List<*>>().map { vec(it) }
            val n = if (truthy(o["mEmNum"])) num(o["mEmNum"]) else 1.0
            out.add(Spawn(num(o["mEmId"]).toLong(), maxOf(1.0, minOf(n, 40.0)).toInt(), pos, num(angY), if (ofs.any { (it.getOrElse(0) { 0.0 }) != 0.0 || (it.getOrElse(2) { 0.0 }) != 0.0 }) ofs else null,
                o["mArmyType"], o["mWeaponType"], o["mCostumeNo"], from, ring, o))
        }
        fun nz(p: List<Double>) = p.getOrElse(0) { 0.0 } != 0.0 || p.getOrElse(2) { 0.0 } != 0.0
        for (m in missionArc.members) {
            if (m.type == XFS_GROUPS) {
                val root = Xfs.parse(m.data).root ?: continue
                for (g in (root["mppEmGroupData"] as? List<*>) ?: emptyList<Any?>()) {
                    if (g is XfsObject && truthy(g["mPosSet"]) && nz(vec(g["mPos"]))) add(g, vec(g["mPos"]), g["mAngY"], "kelompok", 0)
                }
            } else if (m.type == XFS_BATTALIONS) {
                val root = Xfs.parse(m.data).root ?: continue
                for (b in (root["mppBattalionData"] as? List<*>) ?: emptyList<Any?>()) {
                    if (b !is XfsObject || !truthy(b["mPosSet"]) || !nz(vec(b["mPos"]))) continue
                    var k = 0
                    for (e in Xfs.objects(b["mDataArray"])) if (e.props.containsKey("mEmId")) {
                        val ep = vec(e["mPos"])
                        add(e, if (truthy(e["mPosSet"]) && nz(ep)) ep else vec(b["mPos"]), if (truthy(e["mPosSet"])) e["mAngY"] else b["mAngY"],
                            "pasukan ${jsStr(b["mBattalionNo"])}", ++k)
                    }
                }
            }
        }
        return out
    }
    private fun jsStr(v: Any?): String = when (v) { null -> "undefined"; is Float -> jsNum(v); is Double -> jsNum(v); is List<*> -> v.joinToString(",") { jsStr(it) }; else -> v.toString() }

    /** the soldier models of an enemy ARC: emId -> variants (member, Lod1), the officers, weapons, motions */
    fun enemyModels(enemyArc: Arc): EnemyModels {
        val byId = LinkedHashMap<Int, MutableList<EnemyVariant>>(); val officers = ArrayList<Member>(); val weapons = LinkedHashMap<String, Member>(); val motions = LinkedHashMap<Int, Member>()
        val re = Regex("^em(\\d\\d)(\\d\\d)_(\\d{3})(Lod1)?$", RegexOption.IGNORE_CASE)
        for (m in enemyArc.members) {
            if (m.type == ArcTypes.LMT) { Regex("^em(\\d\\d)$").find(m.short)?.let { motions[it.groupValues[1].toInt()] = m }; continue }
            if (m.type != ArcTypes.RMD) continue
            val s = m.short; val e = re.find(s)
            if (e != null) {
                val id = e.groupValues[1].toInt()
                val list = byId.getOrPut(id) { ArrayList() }
                val key = e.groupValues[1] + e.groupValues[2]
                val v = list.firstOrNull { it.key == key } ?: EnemyVariant(key).also { list.add(it) }
                if (e.groupValues[4].isNotEmpty()) v.lod = m else v.member = m
            } else if (Regex("^pl\\d{3}$").matches(s)) officers.add(m)
            else if (Regex("^we\\d{4}$").matches(s)) weapons[s] = m
        }
        for (list in byId.values) list.sortWith { a, b -> a.key.compareTo(b.key) }
        return EnemyModels(byId, officers, weapons, motions)
    }

    /** world matrices (column-major) of a spawn's soldiers: the group's offsets rotated by its angle, else a formation */
    fun spawnMatrices(sp: Spawn): List<DoubleArray> {
        val half = sp.angY / 2; val s = StrictMath.sin(half)
        val qx = 0 * s; val qy = 1 * s; val qz = 0 * s; val qw = StrictMath.cos(half)
        val out = ArrayList<DoubleArray>()
        for (i in 0 until sp.num) {
            var ox: Double; var oy: Double; var oz: Double
            val o = sp.ofs?.getOrNull(i)
            if (o != null) {
                val vx = o.getOrElse(0) { Double.NaN }; val vy = o.getOrElse(1) { Double.NaN }; val vz = o.getOrElse(2) { Double.NaN }
                val l = 2 * (qy * vz - qz * vy); val c = 2 * (qz * vx - qx * vz); val h = 2 * (qx * vy - qy * vx)
                ox = vx + qw * l + qy * h - qz * c; oy = vy + qw * c + qz * l - qx * h; oz = vz + qw * h + qx * c - qy * l
            } else if (i == 0 && sp.ring == 0) { ox = 0.0; oy = 0.0; oz = 0.0 }
            else { val k = i + sp.ring * 3; val a = k * 2.39996; val r = 140 * Math.sqrt(k.toDouble()); ox = StrictMath.cos(a) * r; oy = 0.0; oz = StrictMath.sin(a) * r }
            out.add(compose(doubleArrayOf(sp.pos.getOrElse(0) { 0.0 } + ox, sp.pos.getOrElse(1) { 0.0 } + oy, sp.pos.getOrElse(2) { 0.0 } + oz), doubleArrayOf(qx, qy, qz, qw), doubleArrayOf(1.0, 1.0, 1.0)))
        }
        return out
    }

    /** three.js Matrix4.compose(position, quaternion, scale) */
    fun compose(t: DoubleArray, q: DoubleArray, sc: DoubleArray): DoubleArray {
        val r = q[0]; val s = q[1]; val a = q[2]; val o = q[3]
        val l = r + r; val c = s + s; val h = a + a; val u = r * l; val d = r * c; val p = r * h; val m = s * c; val f = s * h; val g = a * h
        val v = o * l; val w = o * c; val x = o * h; val y = sc[0]; val M = sc[1]; val S = sc[2]
        return doubleArrayOf((1 - (m + g)) * y, (d + x) * y, (p - w) * y, 0.0, (d - x) * M, (1 - (u + g)) * M, (f + v) * M, 0.0,
            (p + w) * S, (f - v) * S, (1 - (u + m)) * S, 0.0, t[0], t[1], t[2], 1.0)
    }

    /** the model of a spawn: a look variant picked by the spawn's place in the list, the far model on phones */
    fun modelFor(models: EnemyModels, sp: Spawn, i: Int, lowRes: Boolean): Member? {
        val list = models.byId[sp.emId.toInt()]
        if (list == null || list.isEmpty()) return null
        val v = list[i % list.size]
        return (if (lowRes) v.lod else null) ?: v.member ?: v.lod
    }
    fun armyName(t: Any?): String = (t as? Number)?.toInt()?.let { ARMY.getOrNull(it) } ?: ("pasukan " + jsStr(t))

    /** the model in a motion's first frame, skinned on the CPU (soldiers drawn as instances of one static mesh) */
    fun posedModel(model: RmdModel, lmtData: ByteArray?, motionIndex: Int = 0): PosedModel {
        if (lmtData == null || !model.wrapper.records.any { it.joint == 0 && it.parent == 0xFF }) return PosedModel(model, null)
        val list = Lmt.listMotions(lmtData); val m0 = list.firstOrNull { it.index == motionIndex } ?: list.firstOrNull() ?: return PosedModel(model, null)
        val poser = Poser(model); val world = poser.pose(Lmt.readMotion(lmtData, m0), 0.0)
        val skin = world.mapIndexed { i, w -> Lmt.mul(w, poser.invBind[i]) }
        val objects = model.objects.map { o ->
            val g = o.geometry; val nv = g.pos.size / 3; val pos = FloatArray(g.pos.size); val nrm = g.nrm?.let { FloatArray(it.size) }
            for (v in 0 until nv) {
                val x = g.pos[v * 3].toDouble(); val y = g.pos[v * 3 + 1].toDouble(); val z = g.pos[v * 3 + 2].toDouble()
                var ax = 0.0; var ay = 0.0; var az = 0.0; var nx = 0.0; var ny = 0.0; var nz = 0.0; var ws = 0.0
                for (k in 0 until 4) {
                    val w = g.skinW[v * 4 + k].toDouble()
                    if (!(w > 0)) continue
                    val M = skin.getOrNull(g.skinI[v * 4 + k]) ?: continue
                    ws += w
                    ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14])
                    if (nrm != null) { val a = g.nrm[v * 3].toDouble(); val b = g.nrm[v * 3 + 1].toDouble(); val c = g.nrm[v * 3 + 2].toDouble()
                        nx += w * (M[0] * a + M[4] * b + M[8] * c); ny += w * (M[1] * a + M[5] * b + M[9] * c); nz += w * (M[2] * a + M[6] * b + M[10] * c) }
                }
                if (ws == 0.0) { ax = x; ay = y; az = z; ws = 1.0; if (nrm != null) { nx = g.nrm[v * 3].toDouble(); ny = g.nrm[v * 3 + 1].toDouble(); nz = g.nrm[v * 3 + 2].toDouble() } }
                pos[v * 3] = (ax / ws).toFloat(); pos[v * 3 + 1] = (ay / ws).toFloat(); pos[v * 3 + 2] = (az / ws).toFloat()
                if (nrm != null) { val l = JsMath.hypot(nx, ny, nz).let { if (it == 0.0 || it.isNaN()) 1.0 else it }; nrm[v * 3] = (nx / l).toFloat(); nrm[v * 3 + 1] = (ny / l).toFloat(); nrm[v * 3 + 2] = (nz / l).toFloat() }
            }
            RmdObject(o.name, o.off, o.index, o.single, Geometry(pos, nrm ?: g.nrm, g.uv, g.uv1, g.col, g.skinI, g.skinW, g.index, g.uvi), o.tris)
        }
        return PosedModel(copyModel(model, objects = objects), world)
    }

    private fun copyModel(m: RmdModel, materials: List<Material> = m.materials, objects: List<RmdObject> = m.objects, draws: List<Draw> = m.draws,
                          texPaths: List<String> = m.wrapper.texPaths): RmdModel {
        val w = m.wrapper
        val wrapper = if (texPaths === w.texPaths) w else RmdWrapper(w.version, w.texCount, w.joints, w.nodes, w.texTable, texPaths, w.bres, w.bresSize, w.records)
        return RmdModel(wrapper, m.bones, m.mtxToBone, m.blends, materials, objects, draws, m.textures, m.numViewMtx, m.mdl0)
    }

    /** the weapon model of a soldier: weEEWW, else weEE00, else any weEExx */
    fun weaponFor(models: EnemyModels, sp: Spawn): Member? {
        val ee = sp.emId.toString().padStart(2, '0')
        val ww = if (truthy(sp.weapon)) jsStr(sp.weapon) else "0"
        val want = "we$ee${ww.padStart(2, '0')}"
        models.weapons[want]?.let { return it }
        models.weapons["we${ee}00"]?.let { return it }
        for ((k, m) in models.weapons) if (k.startsWith("we$ee")) return m
        return null
    }

    /** a posed body with its weapon(s) in hand as one static model (weapons follow the posed joints they hang on) */
    fun armedModel(body: PosedModel, weapons: List<Weapons.WeaponModel>): PosedModel {
        val W = body.posedWorld
        if (W == null || weapons.isEmpty()) return body
        val bm = body.model
        var plan: List<Weapons.Attach> = Weapons.weaponPlan(bm, weapons).first
        if (plan.isEmpty()) {
            fun hand(re: Regex) = bm.bones.indexOfFirst { re.containsMatchIn(it.name) }
            val right = hand(Regex("^sotai_j10_s06$")); val left = hand(Regex("^sotai_j06_s10$"))
            plan = weapons.map { w -> Weapons.Attach(w, if (w.model.bones.any { Regex("tate", RegexOption.IGNORE_CASE).containsMatchIn(it.name) }) left else right, "") }.filter { it.attach >= 0 }
        }
        if (plan.isEmpty()) return body
        val materials = ArrayList(bm.materials); val objects = ArrayList(bm.objects); val draws = ArrayList(bm.draws); val texPaths = ArrayList(bm.wrapper.texPaths)
        var mBase = maxOf(0, bm.materials.maxOfOrNull { it.index } ?: 0) + 1; var oBase = maxOf(0, bm.objects.maxOfOrNull { it.index } ?: 0) + 1
        val byName = HashMap<String, Int>().also { m -> bm.bones.forEachIndexed { i, b -> m[b.name] = i } }
        for (p in plan) {
            val wm = p.m.model; val inv = wm.bones.map { Lmt.invert(Lmt.from34(it.bind)) }
            for (t in wm.wrapper.texPaths) if (t !in texPaths) texPaths.add(t)
            for (m in wm.materials) materials.add(Material(m.name, m.off, m.index + mBase, m.xlu, m.cull, m.layers, m.gx))
            for (o in wm.objects) {
                val g = o.geometry; val nv = g.pos.size / 3; val pos = FloatArray(g.pos.size); val nrm = g.nrm?.let { FloatArray(it.size) }
                for (v in 0 until nv) {
                    val bi = g.skinI[v * 4]
                    val follow = if (p.attach < 0) wm.bones.getOrNull(bi)?.name?.let { byName[it] } else null
                    val M = if (p.attach >= 0) W[p.attach] else if (follow != null) Lmt.mul(W[follow], inv[bi]) else null
                    val x = g.pos[v * 3].toDouble(); val y = g.pos[v * 3 + 1].toDouble(); val z = g.pos[v * 3 + 2].toDouble()
                    if (M == null) {
                        pos[v * 3] = g.pos[v * 3]; pos[v * 3 + 1] = g.pos[v * 3 + 1]; pos[v * 3 + 2] = g.pos[v * 3 + 2]
                        if (nrm != null) { nrm[v * 3] = g.nrm[v * 3]; nrm[v * 3 + 1] = g.nrm[v * 3 + 1]; nrm[v * 3 + 2] = g.nrm[v * 3 + 2] }
                        continue
                    }
                    pos[v * 3] = (M[0] * x + M[4] * y + M[8] * z + M[12]).toFloat(); pos[v * 3 + 1] = (M[1] * x + M[5] * y + M[9] * z + M[13]).toFloat(); pos[v * 3 + 2] = (M[2] * x + M[6] * y + M[10] * z + M[14]).toFloat()
                    if (nrm != null) {
                        val a = g.nrm[v * 3].toDouble(); val b = g.nrm[v * 3 + 1].toDouble(); val c = g.nrm[v * 3 + 2].toDouble()
                        val nx = M[0] * a + M[4] * b + M[8] * c; val ny = M[1] * a + M[5] * b + M[9] * c; val nz = M[2] * a + M[6] * b + M[10] * c
                        val l = JsMath.hypot(nx, ny, nz).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
                        nrm[v * 3] = (nx / l).toFloat(); nrm[v * 3 + 1] = (ny / l).toFloat(); nrm[v * 3 + 2] = (nz / l).toFloat()
                    }
                }
                objects.add(RmdObject(o.name, o.off, o.index + oBase, o.single, Geometry(pos, nrm ?: g.nrm, g.uv, g.uv1, g.col, g.skinI, g.skinW, g.index, g.uvi), o.tris))
            }
            val wd = if (wm.draws.isNotEmpty()) wm.draws else wm.objects.map { Draw(0, it.index, 0, 0, false) }
            for (d in wd) draws.add(Draw(d.mat + mBase, d.obj + oBase, d.bone, d.prio, d.xlu))
            mBase += maxOf(0, wm.materials.maxOfOrNull { it.index } ?: 0) + 1; oBase += maxOf(0, wm.objects.maxOfOrNull { it.index } ?: 0) + 1
        }
        return PosedModel(copyModel(bm, materials, objects, draws, texPaths), W)
    }
}

// ------------------------------------------------------------------------------------------------ the scene of a stage
class StageInfo(val id: String, val dir: String, val missions: List<String>)
class ArcRef(val path: String, val arc: Arc)
class MemberRef(val path: String, val arc: Arc, val m: Member)
class PropGroup(val name: String, val rmd: MemberRef, val placements: List<TssPlacement>, val mats: List<DoubleArray>, val model: RmdModel,
                val lod: MemberRef?, val lodModel: RmdModel?, val anim: GimmickMotion?)
class SoldierGroup(val mem: Member, val wep: Member?, val mats: MutableList<DoubleArray> = ArrayList(), val spawns: MutableList<Spawn> = ArrayList()) {
    var model: PosedModel? = null; var farMem: Member? = null; var far: PosedModel? = null
}
class Officer(val m: DoubleArray, val sp: Spawn)
class MapLighting(val scene: Map<String, Any?>?, val obj: Map<String, Any?>?, val fog: Map<String, Any?>?)
class TexRef(val full: String, val arcPath: String, val tex: Member, val plt: Member?, val level: TexLevel, val fmt: Int)

class MapScene(val stage: StageInfo, val mission: String, val arcs: MutableList<ArcRef>) {
    val maps = ArrayList<Pair<Member, RmdModel>>()
    val skies = ArrayList<Member>()
    var skyArc: String? = null
    val props = ArrayList<PropGroup>()
    var missing = 0; var moving = 0; var lodded = 0
    val soldiers = ArrayList<SoldierGroup>()
    val officers = ArrayList<Officer>()
    var enemyModels: EnemyModels? = null
    var noModel = 0; var capped = 0
    var lighting: MapLighting? = null
    var start: MissionStart? = null

    fun findMember(name: String, type: Int): MemberRef? { for (a in arcs) a.arc.get(name, type)?.let { return MemberRef(a.path, a.arc, it) }; return null }

    /** a model's textures (texturesOf): name -> where it is read, the level shown (the first not larger than maxTex) */
    fun texturesOf(model: RmdModel, rmdName: String, maxTex: Int): LinkedHashMap<String, TexRef> {
        val map = LinkedHashMap<String, TexRef>()
        for (nm in model.materials.flatMap { m -> m.layers.map { it.tex } }.toCollection(LinkedHashSet())) {
            val full = model.wrapper.texPaths.firstOrNull { it.substringAfterLast('\\') == nm } ?: (rmdName.substring(0, rmdName.lastIndexOf('\\') + 1) + nm)
            val f = findMember(full, ArcTypes.TEX) ?: continue
            try {
                val t = Tex.parse(f.m.data)
                var L = t.levels[0]
                for (lv in t.levels) if (maxOf(L.w, L.h) > maxTex && lv.size != 0) L = lv
                val p = if (Fmt.isPalette(t.fmt)) f.arc.get(full, ArcTypes.PLT) else null
                map[nm] = TexRef(full, f.path, f.m, p, L, t.fmt)
            } catch (e: IllegalArgumentException) { continue }
        }
        return map
    }

    companion object {
        fun stages(game: Game): List<StageInfo> = game.list("nativeWii/rom/stage").filter { it.second && Regex("^st\\d{3}$").matches(it.first) }.map { (name) ->
            val dir = "nativeWii/rom/stage/$name/"
            StageInfo(name, dir, game.list(dir).filter { !it.second && Regex("^m\\d{3}\\.arc$").matches(it.first) }.map { it.first.substring(0, 4) })
        }

        /**
         * load() of stage.js without the viewer: the ARCs (mission, map, other missions), map models, skies, props from
         * TSS (LOD, gimmick motions), soldiers and officers (army textures from rom/enemy/aNN.arc), lights, start.
         * arcAt: the edited copy of an ARC or the disc's. touch: a phone (150 soldiers, far models, 256 px textures).
         */
        fun load(game: Game, stage: StageInfo, mission: String, soldiersOn: Boolean = true, touch: Boolean = true,
                 arcAt: (String) -> Arc? = { p -> game.read(p)?.let { Arc.parse(it) } }, onProgress: (String) -> Unit = {}): MapScene {
            val names = listOfNotNull(if (mission.isNotEmpty()) "$mission.arc" else null, "${stage.id}.arc") + stage.missions.filter { it != mission }.map { "$it.arc" }
            val arcs = ArrayList<ArcRef>()
            for (n in names) arcAt(stage.dir + n)?.let { arcs.add(ArcRef(stage.dir + n, it)) }
            val sc = MapScene(stage, mission, arcs)
            val rmdByShort = LinkedHashMap<String, MemberRef>()
            for (a in arcs) for (m in a.arc.members) if (m.type == ArcTypes.RMD && !rmdByShort.containsKey(m.short)) rmdByShort[m.short] = MemberRef(a.path, a.arc, m)
            val st = arcs.first { it.path.endsWith("${stage.id}.arc") }
            for (m in st.arc.members.filter { it.type == ArcTypes.RMD }) { onProgress("Memuat ${m.short}…"); sc.maps.add(m to Rmd.parse(m.data)) }
            val ma = if (mission.isNotEmpty()) arcs.firstOrNull { it.path.endsWith("$mission.arc") } else null
            if (ma != null) { for (m in ma.arc.members) if (m.type == ArcTypes.RMD && Regex("sky", RegexOption.IGNORE_CASE).containsMatchIn(m.short)) sc.skies.add(m); sc.skyArc = ma.path }
            val placed = LinkedHashMap<String, MutableList<TssPlacement>>()
            if (ma != null) for (m in ma.arc.members.filter { it.type == MapData.TSS }) for (p in MapData.parseTss(m.data)) {
                if (Regex("^(null|ar|em)$", RegexOption.IGNORE_CASE).matches(p.name) || Regex("_LOD[1-9]$", RegexOption.IGNORE_CASE).containsMatchIn(p.name)) continue
                placed.getOrPut(p.name) { ArrayList() }.add(p)
            }
            val lmts = ArrayList<Member>()
            for (a in arcs) for (m in a.arc.members) if (m.type == ArcTypes.LMT && m.name.startsWith("stage\\")) lmts.add(m)
            for ((name, list) in placed) {
                val r = rmdByShort[name]
                if (r == null) { sc.missing += list.size; continue }
                onProgress("Memuat objek $name (${list.size})…")
                val model = Rmd.parse(r.m.data)
                val mats = list.map { p -> MapData.compose(doubleArrayOf(p.pos[0].toDouble(), p.pos[1].toDouble(), p.pos[2].toDouble()),
                    doubleArrayOf(p.quat[0].toDouble(), p.quat[1].toDouble(), p.quat[2].toDouble(), p.quat[3].toDouble()), doubleArrayOf(p.scale[0].toDouble(), p.scale[1].toDouble(), p.scale[2].toDouble())) }
                val lod = rmdByShort[name + "_LOD1"]
                val anim = if (name.contains("-e-")) MapData.gimmickMotion(name, model, lmts) else null
                val lodModel = if (anim == null && lod != null) Rmd.parse(lod.m.data) else null
                if (anim != null) sc.moving += list.size else if (lod != null) sc.lodded += list.size
                sc.props.add(PropGroup(name, r, list, mats, model, if (anim == null) lod else null, lodModel, anim))
            }
            val ep = if (mission.isNotEmpty()) "nativeWii/rom/enemy/$mission.arc" else null
            if (ma != null && soldiersOn && ep != null && game.has(ep)) {
                onProgress("Membaca prajurit…")
                val ea = arcAt(ep)!!
                val spawns = MapData.missionSpawns(ma.arc); val models = MapData.enemyModels(ea)
                sc.enemyModels = models
                arcs.add(ArcRef(ep, ea))
                val armies = LinkedHashSet<String>()
                for (m in ea.members) {
                    if (m.type != ArcTypes.RMD) continue
                    val k = Regex("model\\\\game\\\\army(\\d{3})_", RegexOption.IGNORE_CASE).find(m.name) ?: continue
                    if (k.groupValues[1].toInt() < 100) armies.add(k.groupValues[1].substring(1))
                }
                for (nn in armies) {
                    val ap = "nativeWii/rom/enemy/a$nn.arc"
                    if (!game.has(ap)) continue
                    onProgress("Membaca tekstur pasukan a$nn…")
                    arcAt(ap)?.let { arcs.add(ArcRef(ap, it)) }
                }
                val groups = LinkedHashMap<String, SoldierGroup>()
                var budget = if (touch) 150 else 2000
                spawns.forEachIndexed { i, sp ->
                    val mats = MapData.spawnMatrices(sp)
                    if (sp.emId >= 100) { for (m in mats) sc.officers.add(Officer(m, sp)); return@forEachIndexed }
                    val mem = MapData.modelFor(models, sp, i, touch)
                    if (mem == null) { sc.noModel += sp.num; return@forEachIndexed }
                    val take = minOf(mats.size, budget)
                    sc.capped += mats.size - take; budget -= take
                    if (take == 0) return@forEachIndexed
                    val wep = MapData.weaponFor(models, sp); val key = mem.name + "|" + (wep?.name ?: "")
                    val g = groups.getOrPut(key) { SoldierGroup(mem, wep) }
                    for (m in mats.subList(0, take)) { g.mats.add(m); g.spawns.add(sp) }
                }
                for (g in groups.values) {
                    onProgress("Memuat prajurit ${g.mem.short} (${g.mats.size})…")
                    val lmt = models.motions[g.spawns[0].emId.toInt()]
                    fun build(mem: Member): PosedModel {
                        var model = MapData.posedModel(Rmd.parse(mem.data), lmt?.data)
                        if (g.wep != null) {
                            try { model = MapData.armedModel(model, listOf(Weapons.WeaponModel(g.wep.short, Rmd.parse(g.wep.data), g.wep.name))) }
                            catch (e: RuntimeException) { /* the weapon stays off, as the JS's console.warn */ }
                        }
                        return model
                    }
                    g.model = build(g.mem)
                    g.farMem = if (touch) null else (models.byId[g.spawns[0].emId.toInt()] ?: emptyList<EnemyVariant>()).firstNotNullOfOrNull { if (it.member === g.mem) it.lod else null }
                    g.far = g.farMem?.let { build(it) }
                    sc.soldiers.add(g)
                }
            }
            val sdl = ma?.arc?.members?.firstOrNull { it.type == MapData.SDL && Regex("sdl\\\\mission$").containsMatchIn(it.name) }
            if (sdl != null) {
                try {
                    val L = Lds.parse(sdl.data)
                    fun f(o: String, p: String) = L.first(o, p)
                    val fogObj = L.objects.firstOrNull { Regex("^BasaraFog").containsMatchIn(it.name) && !Regex("_g\\d$").containsMatchIn(it.name) }
                    fun fp(p: String) = fogObj?.props?.get(p)?.keys?.firstOrNull()?.value
                    fun tr(v: Any?) = when (v) { null -> false; is Number -> v.toDouble() != 0.0; else -> true }
                    sc.lighting = MapLighting(
                        if (tr(f("scr_InfiniteLight", "mDir"))) jo("dir" to f("scr_InfiniteLight", "mDir"), "color" to f("scr_InfiniteLight", "mColor"),
                            "ambient" to (f("scr_AmbientLight", "mColor").takeIf { tr(it) } ?: listOf(0.5, 0.5, 0.5))) else null,
                        if (tr(f("obj_keyLight", "mDir"))) jo("key" to jo("dir" to f("obj_keyLight", "mDir"), "color" to f("obj_keyLight", "mColor")),
                            "back" to jo("dir" to (f("obj_backLight", "mDir").takeIf { tr(it) } ?: listOf(0, 0, 1)), "color" to (f("obj_backLight", "mColor").takeIf { tr(it) } ?: listOf(0, 0, 0))),
                            "ambient" to (f("obj_AmbientLight", "mColor").takeIf { tr(it) } ?: listOf(0.5, 0.5, 0.5))) else null,
                        if (fogObj != null && tr(fp("mRevColor"))) jo("color" to fp("mRevColor"), "start" to (fp("mRevStart").takeIf { tr(it) } ?: 0), "end" to (fp("mRevEnd").takeIf { tr(it) } ?: 100000), "name" to fogObj.name) else null)
                } catch (e: RuntimeException) { }
            }
            if (ma != null) for (m in ma.arc.members) if (m.type == MapData.XFS_MISSION && sc.start == null) sc.start = MapData.parseMissionStart(m.data)
            return sc
        }
    }
}
