// The Peta view's scene as the GPU gets it (the addModel / addModelLod / addAnimated / addOfficers / addStartMarkers
// side of mapviewer.js and the texture choice of stage.js), built from a loaded MapScene off the GL thread: one part
// per draw with its material, placements, bounding sphere and textures; near / far pairs; moving gimmicks re-skinned
// on the CPU; rays for picking and for the start camera. The renderer (:render MapRenderer) only uploads and draws.
package io.github.dezer04.sb3umodstudio.core.gl

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Draw
import io.github.dezer04.sb3umodstudio.core.Geometry
import io.github.dezer04.sb3umodstudio.core.Lmt
import io.github.dezer04.sb3umodstudio.core.MapData
import io.github.dezer04.sb3umodstudio.core.MapScene
import io.github.dezer04.sb3umodstudio.core.Material
import io.github.dezer04.sb3umodstudio.core.Member
import io.github.dezer04.sb3umodstudio.core.Motion
import io.github.dezer04.sb3umodstudio.core.Poser
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.Rmd
import io.github.dezer04.sb3umodstudio.core.RmdModel
import io.github.dezer04.sb3umodstudio.core.RmdObject
import io.github.dezer04.sb3umodstudio.core.Tex
import io.github.dezer04.sb3umodstudio.core.TexRef
import io.github.dezer04.sb3umodstudio.core.jsNum

/** what a picked surface tells (info of stage.js): its RMD, ARC, how many are placed, a line per placement, models to open */
class PartInfo(val rmd: String, val arc: String, val count: Int = 0, val detail: String? = null, val far: Boolean = false,
               val detailFor: ((Int) -> String)? = null, val opens: List<OpenModel> = emptyList())
/** "Buka di Karakter": a model the Karakter view can open (label, ARC path, RMD name) */
class OpenModel(val label: String, val arc: String, val rmd: String)

/**
 * One draw of a placed model (a mesh of addModel): geometry, material (null = a plain colour, the officers' and the
 * start markers' MeshBasicMaterial), texture keys (layer texture name -> ARC path of the decoded texture),
 * placements (null = once, at the origin), bounding sphere, render order. The flags are the mesh's userData.
 */
class MapPart(val kind: String, val info: PartInfo, val geo: Geometry, val obj: RmdObject?, val mat: Material?, val material: ViewerMaterial?,
              val tex: Map<String, String>, val placements: List<DoubleArray>?, val center: DoubleArray, val radius: Double,
              val renderOrder: Int, val color: FloatArray? = null) {
    var hidden = false
    var lodEmpty = false
    /** after a near / far split: the placements drawn (indices into `placements`); null = all */
    var instIndex: List<Int>? = null
    var visible = true
    var skyIndex = -1
    /** the moving gimmick it belongs to (MapBuild.anims), -1 = still */
    var anim = -1
    /** the geometry's own sphere (before placements) for the per-placement picking test */
    val localCenter: DoubleArray; val localRadius: Double
    init { val (c, r) = MapBuild.sphere(geo.pos); localCenter = c; localRadius = r }
    val drawn: Int get() = instIndex?.size ?: placements?.size ?: 1
}

/** a near / far pair (addModelLod): the parts of each model, the placements, their centres, the split last applied */
class MapLod(val near: List<Int>, val far: List<Int>, val mats: List<DoubleArray>, val centres: List<DoubleArray>) {
    var sig: String? = null
}

/** a moving gimmick (addAnimated): re-skinned on the CPU every frame, positions only (the normals stay the bind pose's) */
class MapAnim(val model: RmdModel, val motion: Motion, val parts: List<Int>, partsOf: List<MapPart>) {
    val poser = Poser(model)
    val clock = GimmickClock(motion.frames, motion.loop)
    /** each part's own position array (starts as the model's bind pose) */
    val positions: List<FloatArray> = parts.map { partsOf[it].geo.pos.copyOf() }

    /** animate(): advance and re-skin; false = nothing to do (none of its parts is shown) */
    fun step(dt: Double, all: List<MapPart>): Boolean {
        if (parts.none { all[it].visible }) return false
        val f = clock.advance(dt)
        val world = poser.pose(motion, f)
        val skin = world.mapIndexed { i, w -> Lmt.mul(w, poser.invBind[i]) }
        parts.forEachIndexed { k, pi ->
            val g = all[pi].geo; val out = positions[k]; val nv = g.pos.size / 3
            for (v in 0 until nv) {
                val x = g.pos[v * 3].toDouble(); val y = g.pos[v * 3 + 1].toDouble(); val z = g.pos[v * 3 + 2].toDouble()
                var ax = 0.0; var ay = 0.0; var az = 0.0; var ws = 0.0
                for (j in 0 until 4) {
                    val w = g.skinW[v * 4 + j].toDouble()
                    if (!(w > 0)) continue
                    val M = skin.getOrNull(g.skinI[v * 4 + j]) ?: continue
                    ws += w; ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14])
                }
                if (ws != 0.0) { out[v * 3] = (ax / ws).toFloat(); out[v * 3 + 1] = (ay / ws).toFloat(); out[v * 3 + 2] = (az / ws).toFloat() }
            }
        }
        return true
    }
}

class MapHit(val part: Int, val instance: Int, val point: DoubleArray, val distance: Double, val face: Int, val u: Double, val v: Double) {
    /** the placement under the hit (u.instIndex[hit.instance] after a near / far split) */
    fun placement(p: MapPart) = p.instIndex?.getOrNull(instance) ?: instance
}

/** a summary line of stage.js (M.sum): props / soldiers with their placements, for the list and "fly there" */
class SumEntry(val name: String, val rmd: String, val arc: String, val count: Int, val mats: List<DoubleArray>, val moving: Boolean = false,
               val lod: Boolean = false, val emId: Long = -1)

class MapBuild(val maxTex: Int) {
    val parts = ArrayList<MapPart>()
    val lods = ArrayList<MapLod>()
    val anims = ArrayList<MapAnim>()
    /** decoded textures by ARC path (byTexPath) */
    val textures = LinkedHashMap<String, Rgba>()
    /** texture name -> the ARC it was read from (M.texArc: the "Edit" button opens that copy) */
    val texArc = LinkedHashMap<String, String>()
    var tris = 0; var models = 0; var propCount = 0; var soldierCount = 0; var officerCount = 0
    val sumMaps = ArrayList<SumEntry>(); val sumProps = ArrayList<SumEntry>(); val sumSoldiers = ArrayList<SumEntry>()
    var sumOfficers: SumEntry? = null; var officerModels: List<Member> = emptyList()
    /** the mission's sky models (several weathers), loaded when shown */
    val skies = ArrayList<Pair<Member, String>>()
    private val skyLoaded = HashSet<Int>()

    /** stage.js texturesOf: a model's textures decoded once per ARC path, at the level shown */
    fun texturesOf(sc: MapScene, model: RmdModel, rmdName: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        val refs = sc.texturesOf(model, rmdName, maxTex)
        for (nm in model.materials.flatMap { m -> m.layers.map { it.tex } }.toCollection(LinkedHashSet())) {
            val full = model.wrapper.texPaths.firstOrNull { it.substringAfterLast('\\') == nm } ?: (rmdName.substring(0, rmdName.lastIndexOf('\\') + 1) + nm)
            if (!textures.containsKey(full)) {
                val r = refs[nm] ?: continue
                texArc[nm] = r.arcPath
                textures[full] = decode(r) ?: continue
            }
            map[nm] = full
        }
        return map
    }
    private fun decode(r: TexRef): Rgba? = try {
        val pl = r.plt?.let { Tex.parsePlt(it.data) }
        Rgba(Tex.decodeLevel(r.tex.data, r.fmt, r.level.w, r.level.h, r.level.off, pl?.entries, pl?.fmt ?: 0), r.level.w, r.level.h)
    } catch (e: RuntimeException) { null }

    /** addModel: one part per draw; soldiers get the people's lights, the sky the studio's neutral light */
    fun addModel(model: RmdModel, tex: Map<String, String>, placements: List<DoubleArray>?, kind: String, info: PartInfo): IntRange {
        val first = parts.size
        val draws = if (model.draws.isNotEmpty()) model.draws else model.objects.mapIndexed { i, _ -> Draw(0, i, 0, 0, false) }
        val matCache = HashMap<Int, ViewerMaterial>()
        for (dr in draws) {
            val o = model.objects.firstOrNull { it.index == dr.obj } ?: continue
            val mat = model.materials.firstOrNull { it.index == dr.mat } ?: continue
            var vm = matCache.getOrPut(mat.index) { ShaderGen.materialFor(mat, dr) { tex.containsKey(it) } }
            if (kind == "sky") { val s = vm.state
                vm = ViewerMaterial(vm.tev, vm.fragment, MaterialState(s.side, s.transparent, s.blending, s.blendSrc, s.blendDst, s.blendEquation, s.depthTest, false, s.depthFunc),
                    vm.renderOrder, vm.layers, vm.simpleHas, vm.simpleHasAlpha, vm.simpleAlphaCut) }
            val g = o.geometry
            val (c, r) = if (placements.isNullOrEmpty()) sphere(g.pos) else instancedSphere(g.pos, placements)
            val order = if (kind == "sky") -10 else if (dr.xlu || vm.state.transparent) 1000 else 0
            parts.add(MapPart(kind, info, g, o, mat, vm, tex, if (placements.isNullOrEmpty()) null else placements, c, r, order))
        }
        return first until parts.size
    }

    fun addModelLod(near: RmdModel, far: RmdModel, texNear: Map<String, String>, texFar: Map<String, String>, placements: List<DoubleArray>, kind: String, info: PartInfo) {
        val a = addModel(near, texNear, placements, kind, info)
        val b = addModel(far, texFar, placements, kind, PartInfo(info.rmd, info.arc, info.count, info.detail, true, info.detailFor, info.opens))
        lods.add(MapLod(a.toList(), b.toList(), placements, placements.map { doubleArrayOf(it[12], it[13], it[14]) }))
    }

    fun addAnimated(model: RmdModel, tex: Map<String, String>, placements: List<DoubleArray>, kind: String, info: PartInfo, motion: Motion) {
        val r = addModel(model, tex, placements, kind, info)
        val idx = anims.size
        for (i in r) parts[i].anim = idx
        anims.add(MapAnim(model, motion, r.toList(), parts))
    }

    /** officers without a known model: gold capsules at their places (picked like the soldiers) */
    fun addOfficers(mats: List<DoubleArray>, info: PartInfo) {
        val geo = Shapes.capsule(45.0, 110.0, 4, 10, 100.0)
        val (c, r) = instancedSphere(geo.pos, mats)
        parts.add(MapPart("soldier", info, geo, null, null, null, emptyMap(), mats, c, r, 0, Three.hex(0xd9a74b)))
    }

    /** where the players start: a red (player 1) and a blue cone over each place */
    fun addStartMarkers(start: io.github.dezer04.sb3umodstudio.core.MissionStart) {
        val geo = Shapes.downCone(28.0, 110.0, 12)
        start.pos.forEachIndexed { i, p ->
            val m = MapData.compose(doubleArrayOf(p[0].toDouble(), p[1] + 210.0, p[2].toDouble()), doubleArrayOf(0.0, 0.0, 0.0, 1.0), doubleArrayOf(1.0, 1.0, 1.0))
            val info = PartInfo("Start pemain ${i + 1}", "mPlInitPos / mPlAngY ${jsNum(start.angY[i].toDouble())}°")
            parts.add(MapPart("marker", info, geo, null, null, null, emptyMap(), listOf(m), doubleArrayOf(m[12], m[13], m[14]), 200.0, 0, Three.hex(if (i > 0) 0x3a7bd5 else 0xd5413a)))
        }
    }

    /** showSky(i): the i-th sky model, its textures at full size from the mission ARC; the others hidden */
    fun showSky(i: Int?, arcAt: (String) -> Arc?) {
        for (p in parts) if (p.kind == "sky") p.hidden = p.skyIndex != (i ?: -2)
        if (i == null || i !in skies.indices || i in skyLoaded) return
        val (m, path) = skies[i]
        val model = Rmd.parse(m.data); val a = arcAt(path) ?: return
        val tex = LinkedHashMap<String, String>()
        for (nm in model.materials.flatMap { x -> x.layers.map { it.tex } }.toCollection(LinkedHashSet())) {
            val full = model.wrapper.texPaths.firstOrNull { it.substringAfterLast('\\') == nm } ?: continue
            val tm = a.get(full, ArcTypes.TEX) ?: continue
            if (!textures.containsKey(full)) {
                val t = Tex.parse(tm.data); val L = t.levels[0]
                textures[full] = Rgba(Tex.decodeLevel(tm.data, t.fmt, L.w, L.h, L.off), L.w, L.h)
            }
            tex[nm] = full
        }
        for (k in addModel(model, tex, null, "sky", PartInfo(m.name, path))) parts[k].skyIndex = i
        skyLoaded.add(i)
    }

    companion object {
        /** BufferGeometry.computeBoundingSphere: the box centre, the largest distance to it */
        fun sphere(pos: FloatArray): Pair<DoubleArray, Double> {
            val c = Box3().ofPositions(pos).center()
            var m = 0.0; var i = 0
            while (i + 2 < pos.size) { val dx = pos[i] - c[0]; val dy = pos[i + 1] - c[1]; val dz = pos[i + 2] - c[2]; m = maxOf(m, dx * dx + dy * dy + dz * dz); i += 3 }
            return c to Math.sqrt(m)
        }
        /** InstancedMesh.computeBoundingSphere: every placement's sphere (Sphere.applyMatrix4), joined (Sphere.union) */
        fun instancedSphere(pos: FloatArray, mats: List<DoubleArray>): Pair<DoubleArray, Double> {
            val (c0, r0) = sphere(pos)
            var c: DoubleArray? = null; var r = -1.0
            for (m in mats) {
                val sc = transform(m, c0); val sr = r0 * maxScale(m)
                if (c == null || r < 0) { c = sc; r = sr; continue }
                if (c[0] == sc[0] && c[1] == sc[1] && c[2] == sc[2]) { r = maxOf(r, sr); continue }
                // subVectors(...).setLength(radius) = normalize (times 1 / length) then times the radius
                val d = doubleArrayOf(sc[0] - c[0], sc[1] - c[1], sc[2] - c[2]); val l = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
                val il = 1 / (if (l == 0.0) 1.0 else l); val v = DoubleArray(3) { d[it] * il * sr }
                for (sgn in 0..1) {
                    val p = DoubleArray(3) { if (sgn == 0) sc[it] + v[it] else sc[it] - v[it] }
                    val dx = p[0] - c[0]; val dy = p[1] - c[1]; val dz = p[2] - c[2]; val ls = dx * dx + dy * dy + dz * dz
                    if (ls > r * r) { val len = Math.sqrt(ls); val delta = (len - r) * 0.5; val k = delta / len; c[0] += dx * k; c[1] += dy * k; c[2] += dz * k; r += delta }
                }
            }
            return (c ?: c0) to maxOf(r, 0.0)
        }
        fun transform(m: DoubleArray, p: DoubleArray): DoubleArray {
            val x = p[0]; val y = p[1]; val z = p[2]; val w = 1 / (m[3] * x + m[7] * y + m[11] * z + m[15])
            return doubleArrayOf((m[0] * x + m[4] * y + m[8] * z + m[12]) * w, (m[1] * x + m[5] * y + m[9] * z + m[13]) * w, (m[2] * x + m[6] * y + m[10] * z + m[14]) * w)
        }
        fun maxScale(m: DoubleArray) = Math.sqrt(maxOf(m[0] * m[0] + m[1] * m[1] + m[2] * m[2], m[4] * m[4] + m[5] * m[5] + m[6] * m[6], m[8] * m[8] + m[9] * m[9] + m[10] * m[10]))

        /**
         * load() of stage.js after the data: the map models, the first sky, the props (moving, near / far, plain), the
         * soldiers (far models on desktops only) and officers, the start markers. `touch` = a phone (256 px textures).
         */
        fun build(sc: MapScene, touch: Boolean = true, arcAt: (String) -> Arc? = { p -> sc.arcs.firstOrNull { it.path == p }?.arc }, onProgress: (String) -> Unit = {}): MapBuild {
            val b = MapBuild(if (touch) 256 else 512)
            val st = sc.arcs.first { it.path.endsWith("${sc.stage.id}.arc") }
            for ((m, model) in sc.maps) {
                onProgress("Memuat ${m.short}…")
                b.addModel(model, b.texturesOf(sc, model, m.name), null, "map", PartInfo(m.name, st.path))
                b.tris += model.objects.sumOf { it.tris }; b.models++
                b.sumMaps.add(SumEntry(m.short, m.name, st.path, 0, emptyList()))
            }
            sc.skyArc?.let { path -> for (m in sc.skies) b.skies.add(m to path) }
            if (b.skies.isNotEmpty()) b.showSky(0, arcAt)
            for (g in sc.props) {
                onProgress("Memuat objek ${g.name} (${g.placements.size})…")
                val info = PartInfo(g.rmd.m.name, g.rmd.path, g.placements.size)
                val anim = g.anim
                if (anim != null) {
                    b.addAnimated(g.model, b.texturesOf(sc, g.model, g.rmd.m.name), g.mats, "prop",
                        PartInfo(info.rmd, info.arc, info.count, "Bergerak: ${anim.lmt.substringAfterLast('\\')} #${anim.index} (${anim.motion.frames} f)"), anim.motion)
                } else if (g.lod != null && g.lodModel != null) {
                    b.addModelLod(g.model, g.lodModel, b.texturesOf(sc, g.model, g.rmd.m.name), b.texturesOf(sc, g.lodModel, g.lod.m.name), g.mats, "prop", info)
                } else b.addModel(g.model, b.texturesOf(sc, g.model, g.rmd.m.name), g.mats, "prop", info)
                b.propCount += g.placements.size; b.models++
                b.sumProps.add(SumEntry(g.name, g.rmd.m.name, g.rmd.path, g.placements.size, g.mats, anim != null, g.lod != null && anim == null))
            }
            val ep = if (sc.mission.isNotEmpty()) "nativeWii/rom/enemy/${sc.mission}.arc" else null
            for (g in sc.soldiers) {
                val model = g.model ?: continue
                fun detail(k: Int): String { val sp = g.spawns.getOrNull(k) ?: g.spawns[0]
                    return "mEmId ${sp.emId} · ${MapData.armyName(sp.army)} · ${sp.from} · ${sp.num} prajurit" }
                val sInfo = PartInfo(g.mem.name, ep ?: "", g.mats.size, detailFor = ::detail, opens = listOf(OpenModel("Buka di Karakter (edit tekstur)", ep ?: "", g.mem.name)))
                val far = g.far; val farMem = g.farMem
                if (far != null && farMem != null) b.addModelLod(model.model, far.model, b.texturesOf(sc, model.model, g.mem.name), b.texturesOf(sc, far.model, farMem.name), g.mats, "soldier", sInfo)
                else b.addModel(model.model, b.texturesOf(sc, model.model, g.mem.name), g.mats, "soldier", sInfo)
                b.soldierCount += g.mats.size
                b.sumSoldiers.add(SumEntry(g.mem.short, g.mem.name, ep ?: "", g.mats.size, g.mats, emId = g.spawns[0].emId))
            }
            if (sc.officers.isNotEmpty()) {
                val offs = sc.officers; val om = sc.enemyModels?.officers ?: emptyList()
                fun detail(k: Int): String { val sp = (offs.getOrNull(k) ?: offs[0]).sp
                    return "mEmId ${sp.emId} · ${MapData.armyName(sp.army)} · ${sp.from}. Model perwira di ARC misi ini: ${om.joinToString(", ") { it.short }.ifEmpty { "-" }}." }
                b.addOfficers(offs.map { it.m }, PartInfo("Perwira", ep ?: "", offs.size, detailFor = ::detail, opens = om.map { OpenModel("Buka ${it.short}", ep ?: "", it.name) }))
                b.officerCount = offs.size
                b.sumOfficers = SumEntry("Perwira", "Perwira", ep ?: "", offs.size, offs.map { it.m }); b.officerModels = om
            }
            sc.start?.let { b.addStartMarkers(it) }
            return b
        }

        /** an edited texture for the map (S.addTextureListener): halved (every other pixel) until it fits `max` */
        fun fitTexture(rgba: ByteArray, w: Int, h: Int, max: Int): Rgba {
            var img = rgba; var cw = w; var ch = h
            while (maxOf(cw, ch) > max) {
                val nw = cw shr 1; val nh = ch shr 1; val o2 = ByteArray(nw * nh * 4)
                for (y in 0 until nh) for (x in 0 until nw) for (k in 0 until 4) o2[(y * nw + x) * 4 + k] = img[(2 * y * cw + 2 * x) * 4 + k]
                img = o2; cw = nw; ch = nh
            }
            return Rgba(img, cw, ch)
        }
    }
}

/** rays against the parts (Raycaster.intersectObjects on the meshes): picking, and the start camera stopped by walls */
object MapRay {
    /** a world ray (origin, unit direction) through a view point in normalized device coordinates */
    fun ray(cam: MapCamera, ndcX: Double, ndcY: Double): Pair<DoubleArray, DoubleArray> {
        val inv = Lmt.invert(Lmt.mul(cam.projection(), cam.view()))
        val x = inv[0] * ndcX + inv[4] * ndcY + inv[8] * 0.5 + inv[12]; val y = inv[1] * ndcX + inv[5] * ndcY + inv[9] * 0.5 + inv[13]
        val z = inv[2] * ndcX + inv[6] * ndcY + inv[10] * 0.5 + inv[14]; val w = inv[3] * ndcX + inv[7] * ndcY + inv[11] * 0.5 + inv[15]
        val o = cam.position.copyOf(); val d = doubleArrayOf(x / w - o[0], y / w - o[1], z / w - o[2])
        val l = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        return o to doubleArrayOf(d[0] / l, d[1] / l, d[2] / l)
    }

    /**
     * the nearest hit within `far` on the parts `use` accepts. A placed part is tested in each drawn placement's own
     * space (as three.js does), positions from `positionsOf` (a moving gimmick's current pose).
     */
    fun cast(origin: DoubleArray, dir: DoubleArray, parts: List<MapPart>, far: Double = Double.POSITIVE_INFINITY,
             positionsOf: (Int) -> FloatArray? = { null }, use: (MapPart) -> Boolean): MapHit? {
        var best: MapHit? = null
        parts.forEachIndexed { pi, p ->
            if (!use(p)) return@forEachIndexed
            if (!sphereHit(origin, dir, p.center, p.radius, best?.distance ?: far)) return@forEachIndexed
            val pos = positionsOf(pi) ?: p.geo.pos
            val side = p.material?.state?.side ?: 0
            val mesh = listOf(PickMesh(pi, pos, p.geo.index, p.geo.uv, side))
            val list = p.placements
            if (list == null) {
                val h = Picking.pick(origin, dir, mesh) ?: return@forEachIndexed
                if (h.distance <= far && (best == null || h.distance < best!!.distance)) best = MapHit(pi, 0, at(origin, dir, h.distance), h.distance, h.face, h.u, h.v)
                return@forEachIndexed
            }
            for (k in 0 until p.drawn) {
                val m = list[p.instIndex?.get(k) ?: k]
                if (!sphereHit(origin, dir, MapBuild.transform(m, p.localCenter), p.localRadius * MapBuild.maxScale(m), best?.distance ?: far)) continue
                val inv = Lmt.invert(m)
                val lo = MapBuild.transform(inv, origin)
                val ld = doubleArrayOf(inv[0] * dir[0] + inv[4] * dir[1] + inv[8] * dir[2], inv[1] * dir[0] + inv[5] * dir[1] + inv[9] * dir[2], inv[2] * dir[0] + inv[6] * dir[1] + inv[10] * dir[2])
                val h = Picking.pick(lo, ld, mesh) ?: continue
                // the local ray's parameter is the world distance (the direction was carried over unnormalized)
                if (h.distance <= far && (best == null || h.distance < best!!.distance)) best = MapHit(pi, k, at(origin, dir, h.distance), h.distance, h.face, h.u, h.v)
            }
        }
        return best
    }
    private fun at(o: DoubleArray, d: DoubleArray, t: Double) = doubleArrayOf(o[0] + d[0] * t, o[1] + d[1] * t, o[2] + d[2] * t)
    private fun sphereHit(o: DoubleArray, d: DoubleArray, c: DoubleArray, r: Double, far: Double): Boolean {
        val lx = c[0] - o[0]; val ly = c[1] - o[1]; val lz = c[2] - o[2]
        val tca = lx * d[0] + ly * d[1] + lz * d[2]; val d2 = lx * lx + ly * ly + lz * lz - tca * tca
        if (d2 > r * r) return false
        val thc = Math.sqrt(r * r - d2); val t0 = tca - thc; val t1 = tca + thc
        return t1 >= 0 && t0 <= far
    }

    /** nudge(): from the player's head towards `want`, stopped in front of the map and props that are shown */
    fun nudge(parts: List<MapPart>, from: DoubleArray, want: DoubleArray): DoubleArray {
        val d = DoubleArray(3) { want[it] - from[it] }; val len = Math.sqrt(d[0] * d[0] + d[1] * d[1] + d[2] * d[2])
        if (len < 1) return want
        for (k in 0..2) d[k] /= len
        val hit = cast(from, d, parts, len) { (it.kind == "map" || it.kind == "prop") && !it.hidden } ?: return want
        val t = maxOf(80.0, hit.distance - 60)
        return DoubleArray(3) { from[it] + d[it] * t }
    }
}

/** the plain shapes of the Peta view (three.js CapsuleGeometry / ConeGeometry in spirit): positions and triangles */
object Shapes {
    private fun geo(pos: FloatArray, index: IntArray) = Geometry(pos, null, null, null, null, IntArray(pos.size / 3 * 4), FloatArray(pos.size / 3 * 4), index, IntArray(0))

    /** a capsule along y (radius, straight length), lifted by `lift`; counter-clockwise outside faces */
    fun capsule(radius: Double, length: Double, capSegments: Int, radial: Int, lift: Double): Geometry {
        val rings = ArrayList<Pair<Double, Double>>()      // (y, ring radius) from the bottom pole to the top pole
        for (i in 0..capSegments) { val a = -Math.PI / 2 + Math.PI / 2 * i / capSegments; rings.add(-length / 2 + radius * Math.sin(a) to radius * Math.cos(a)) }
        for (i in 0..capSegments) { val a = Math.PI / 2 * i / capSegments; rings.add(length / 2 + radius * Math.sin(a) to radius * Math.cos(a)) }
        val pos = ArrayList<Float>(); val idx = ArrayList<Int>()
        for ((y, r) in rings) for (j in 0..radial) { val a = 2 * Math.PI * j / radial; pos.add((r * Math.sin(a)).toFloat()); pos.add((y + lift).toFloat()); pos.add((r * Math.cos(a)).toFloat()) }
        for (i in 0 until rings.size - 1) for (j in 0 until radial) {
            val a = i * (radial + 1) + j; val b = a + radial + 1
            idx.addAll(listOf(a, a + 1, b, b, a + 1, b + 1))
        }
        return geo(pos.toFloatArray(), idx.toIntArray())
    }

    /** a cone pointing down: apex at y 0, base (radius) at y height; counter-clockwise outside faces */
    fun downCone(radius: Double, height: Double, radial: Int): Geometry {
        val pos = ArrayList<Float>(); val idx = ArrayList<Int>()
        pos.addAll(listOf(0f, 0f, 0f, 0f, height.toFloat(), 0f))       // 0 apex, 1 base centre
        for (j in 0..radial) { val a = 2 * Math.PI * j / radial; pos.add((radius * Math.sin(a)).toFloat()); pos.add(height.toFloat()); pos.add((radius * Math.cos(a)).toFloat()) }
        for (j in 0 until radial) { val a = 2 + j; idx.addAll(listOf(0, a + 1, a)); idx.addAll(listOf(1, a, a + 1)) }
        return geo(pos.toFloatArray(), idx.toIntArray())
    }
}
