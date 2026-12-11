// The data parts of the Menu and Cutscene views (menu.js, cutscene.js) without drawing: the layout list, the panes as
// draw commands and picking; the scene list, a scene's actors, camera cuts, lights and captions, and each frame's poses
// (the CPU skinning of CutsceneViewer.pose). Sort orders use JsCollator (String.prototype.localeCompare).
package io.github.dezer04.sb3umodstudio.core

/** String.prototype.localeCompare (ICU root collation) for the ASCII names of the game's files and members */
object JsCollator : Comparator<String> {
    // primary order of ASCII punctuation and symbols in CLDR root (they sort before digits, digits before letters)
    private const val PUNCT = "\t\n\u000B\u000C\r _-,;:!?.'\"()[]{}@*/\\&#%`^+<=>|~$"
    private fun primary(c: Char): Int = when {
        c in '0'..'9' -> 1000 + (c - '0')
        c in 'a'..'z' -> 2000 + (c - 'a')
        c in 'A'..'Z' -> 2000 + (c - 'A')
        else -> PUNCT.indexOf(c).let { if (it >= 0) it else 5000 + c.code }
    }
    override fun compare(a: String, b: String): Int {
        for (i in 0 until minOf(a.length, b.length)) { val d = primary(a[i]) - primary(b[i]); if (d != 0) return d }
        if (a.length != b.length) return a.length - b.length
        for (i in a.indices) if (a[i] != b[i]) return if (a[i].isLowerCase()) -1 else if (b[i].isLowerCase()) 1 else a[i] - b[i]
        return 0
    }
}

object SceneData {
    /** a scheduler property's value at a frame: step for flags / ids / resources, linear for numbers and vectors */
    fun propAt(prop: LdsProp?, f: Double): Any? {
        val ks = prop?.keys
        if (ks.isNullOrEmpty()) return null
        var i = 0
        while (i + 1 < ks.size && ks[i + 1].frame <= f) i++
        val a = ks[i]; val b = ks.getOrNull(i + 1)
        val av = a.value
        val numeric = av is Number || av is List<*>
        if (b == null || a.interp == 0 || !numeric || f <= a.frame) return av
        val t = minOf(1.0, (f - a.frame) / maxOf(1L, b.frame - a.frame).toDouble())
        return if (av is List<*>) av.mapIndexed { k, v -> num(v) + (num((b.value as List<*>).getOrNull(k)) - num(v)) * t } else num(av) + (num(b.value) - num(av)) * t
    }
    private fun num(v: Any?): Double = (v as? Number)?.toDouble() ?: Double.NaN
    /** the Draw flag: shown when missing or bit 24 set */
    fun shown(v: Any?): Boolean = v == null || ((num(v).toLong() ushr 24) and 1L) == 1L

    // -------------------------------------------------------------------------------------------- menu
    class Layout(val arc: String, val name: String, val group: String)

    /** every LSP layout under rom/jpn (and the battle HUD of st001/m001), first ARC per name, by group then name */
    fun listLayouts(game: Game, heads: MutableMap<String, List<HeadRow>> = HashMap(), onProgress: ((Int, Int) -> Unit)? = null): List<Layout> {
        val arcs = ArrayList<String>()
        fun walk(dir: String) { for ((name, isDir) in game.list(dir)) { if (isDir) walk("$dir$name/") else if (name.endsWith(".arc")) arcs.add(dir + name) } }
        walk("nativeWii/rom/jpn/")
        if (game.has("nativeWii/rom/stage/st001/m001.arc")) arcs.add("nativeWii/rom/stage/st001/m001.arc")
        val need = arcs.filter { !heads.containsKey(it) }
        if (need.isNotEmpty()) heads.putAll(game.heads(need, onProgress))
        val out = ArrayList<Layout>(); val seen = HashSet<String>()
        for (p in arcs) for ((name, type) in heads[p] ?: emptyList()) {
            if (type != Lsp.TYPE || name in seen) continue
            seen.add(name)
            out.add(Layout(p, name, name.split('\\').let { it.subList(minOf(2, it.size), maxOf(minOf(2, it.size), it.size - 1)) }.joinToString("/").ifEmpty { "lain" }))
        }
        out.sortWith { a, b -> JsCollator.compare(a.group, b.group).let { if (it != 0) it else JsCollator.compare(a.name, b.name) } }
        return out
    }
    /** the layout shown first: the title screen, else the pause menu, else the first */
    fun defaultLayout(list: List<Layout>): Int = listOf<(Layout) -> Boolean>({ Regex("\\\\title\\\\title$").containsMatchIn(it.name) }, { Regex("/pause\\.arc$").containsMatchIn(it.arc) })
        .map { f -> list.indexOfFirst(f) }.firstOrNull { it >= 0 } ?: 0

    /** a placeholder the game replaces at run time (portraits, names, numbers): texture dummy_* */
    fun isDummy(p: Pane) = Regex("(^|\\\\)dummy[^\\\\]*$", RegexOption.IGNORE_CASE).containsMatchIn(p.texture)

    class PaneDraw(val index: Int, val m: DoubleArray, val fx: Int, val fy: Int, val x0: Int, val y0: Int, val w: Int, val h: Int, val alpha: Double,
                   val kind: Long, val texture: String, val tinted: Boolean, val top: DoubleArray, val bottom: DoubleArray)

    /** the panes as draw() paints them, in order (shown ones, placeholders unless showDummy); quads = the pickable ones */
    fun drawList(lsp: LspLayout, showDummy: Boolean): List<PaneDraw> {
        val cache = HashMap<Int, DoubleArray>(); val panes = lsp.panes; val out = ArrayList<PaneDraw>()
        for (p in panes) {
            if (!Lsp.paneShown(panes, p.index) || (!showDummy && isDummy(p))) continue
            val m = Lsp.paneMatrix(panes, p.index, cache)
            fun sg(v: Int) = if (v > 0) 1 else if (v < 0) -1 else 0
            val fx = sg((p.rect[2] - p.rect[0]).let { if (it == 0) 1 else it }) * sg((p.uv[2] - p.uv[0]).let { if (it == 0) 1 else it })
            val fy = sg((p.rect[3] - p.rect[1]).let { if (it == 0) 1 else it }) * sg((p.uv[3] - p.uv[1]).let { if (it == 0) 1 else it })
            val x0 = minOf(p.rect[0], p.rect[2]); val y0 = minOf(p.rect[1], p.rect[3]); val w = Math.abs(p.rect[2] - p.rect[0]); val h = Math.abs(p.rect[3] - p.rect[1])
            val alpha = p.colors.sumOf { it[3] } / 4.0 / 255
            val white = p.colors.all { it[0] == 255 && it[1] == 255 && it[2] == 255 }
            val top = DoubleArray(4) { k -> (p.colors[0][k] + p.colors[1][k]) / 2.0 }; val bot = DoubleArray(4) { k -> (p.colors[2][k] + p.colors[3][k]) / 2.0 }
            out.add(PaneDraw(p.index, m, fx, fy, x0, y0, w, h, alpha, p.kind, p.texture, !white, top, bot))
        }
        return out
    }
    /** the pane under a point of the layout's screen (854 or 640 x 480 coordinates, ox already removed), -1 = none */
    fun pick(draws: List<PaneDraw>, sx: Double, sy: Double): Int {
        val quads = draws.filter { it.kind != 4L && it.w != 0 && it.h != 0 }
        for (k in quads.indices.reversed()) {
            val q = quads[k]; val a = q.m[0]; val b = q.m[1]; val c = q.m[2]; val d = q.m[3]; val e = q.m[4]; val f = q.m[5]; val det = a * d - b * c
            if (det == 0.0) continue
            val lx = (d * (sx - e) - c * (sy - f)) / det; val ly = (-b * (sx - e) + a * (sy - f)) / det
            if (lx >= q.x0 && lx <= q.x0 + q.w && ly >= q.y0 && ly <= q.y0 + q.h) return q.index
        }
        return -1
    }

    // -------------------------------------------------------------------------------------------- cutscenes
    class SceneEntry(val path: String, val group: String, val name: String)
    val GROUPS = mapOf("evi" to "evi (gambar)", "evm" to "evm (misi)", "evp" to "evp (cerita karakter)", "evr" to "evr", "evs" to "evs (pertemuan)", "evt" to "evt")
    val PART = mapOf(1 to "badan", 2 to "wajah close-up", 3 to "tangan kiri", 4 to "tangan kanan", 5 to "senjata")

    fun listScenes(game: Game): List<SceneEntry> {
        val out = ArrayList<SceneEntry>()
        for ((g, isDir) in game.list("nativeWii/rom/demo/")) {
            if (!isDir) continue
            for ((f, d) in game.list("nativeWii/rom/demo/$g/")) if (!d && f.endsWith(".arc")) out.add(SceneEntry("nativeWii/rom/demo/$g/$f", g, f.replace(".arc", "")))
        }
        return out
    }

    /** where an actor's texture is read: its full path, the ARC, and that ARC's place in the pool (part, scene, body) */
    class TexSource(val full: String, val arc: Arc, val pool: Int)

    class Actor(val obj: LdsObject, val model: RmdModel, val path: String, val rmd: String, val type: Int?, val id: Int?, val textures: LinkedHashMap<String, TexSource>) {
        val poser = Poser(model)
        var free: BooleanArray? = null; var j0 = -1
        var world: List<DoubleArray>? = null; var off: DoubleArray? = null; var bodyOff: DoubleArray? = null
        /** the skinned positions / normals per object (keep their last value where a vertex has no weight) */
        val pos: List<FloatArray> = model.objects.map { it.geometry.pos.copyOf() }
        val nrm: List<FloatArray?> = model.objects.map { it.geometry.nrm?.copyOf() }
    }

    class Scene(val entry: SceneEntry, val arc: Arc, val lds: LdsFile, val camObj: LdsObject?, val cuts: List<CameraCut>, val total: Long, val actors: List<Actor>,
                val keyLight: LdsObject?, val backLight: LdsObject?, val ambientLight: LdsObject?, val caption: LdsObject?) {
        private val lmtCache = HashMap<String, Motion?>()
        fun motionOf(path: String, idx: Int): Motion? = lmtCache.getOrPut("$path#$idx") {
            val m = arc.get(path, ArcTypes.LMT) ?: return@getOrPut null
            val lm = Lmt.listMotions(m.data).firstOrNull { it.index == idx } ?: return@getOrPut null
            Lmt.readMotion(m.data, lm)
        }
    }

    private fun schedulerOf(arc: Arc): Member? = arc.members.filter { it.type == MapData.SDL && !Regex("demo\\\\cmn\\\\").containsMatchIn(it.name) }.sortedWith { a, b -> b.size - a.size }.firstOrNull()

    /** a scene: its scheduler, camera cuts, length, actors (players' models or props) with their texture sources */
    fun open(game: Game, sc: SceneEntry, arcAt: (String) -> Arc? = { p -> game.read(p)?.let { Arc.parse(it) } }, captionLds: LdsFile? = null): Scene {
        val arc = arcAt(sc.path) ?: throw IllegalArgumentException("adegan tidak ada: ${sc.path}")
        val sdlM = schedulerOf(arc) ?: throw IllegalArgumentException("adegan ini tidak punya jadwal (SDL)")
        val lds = Lds.parse(sdlM.data)
        val camObj = lds.objects.firstOrNull { it.props.containsKey("mpCameraList") }
        var cuts: List<CameraCut> = emptyList()
        val camRes = camObj?.props?.get("mpCameraList")?.keys?.firstOrNull()?.value as? LdsResource
        if (camRes != null && camRes.path.isNotEmpty()) arc.get(camRes.path, Mcl.TYPE)?.let { cuts = Mcl.parse(it.data) }
        var total = 1L
        for (o in lds.objects) for (p in o.props.values) for (k in p.keys) total = maxOf(total, k.frame + 1)
        if (camObj != null && cuts.isNotEmpty()) {
            val last = camObj.props["mCut"]?.keys?.lastOrNull()
            val ci = (last?.value as? Number)?.toInt()
            if (last != null && ci != null && ci in cuts.indices) total = maxOf(total, last.frame + cuts[ci].frames)
        }
        val actors = ArrayList<Actor>()
        val arcs = HashMap<String, Arc?>()
        fun getArc(p: String) = if (p == sc.path) arc else arcs.getOrPut(p) { arcAt(p) }
        for (o in lds.objects) {
            val id = (propAt(o.props["Char ID"], 0.0) as? Number)?.toInt(); val type = (propAt(o.props["Char TYPE"], 0.0) as? Number)?.toInt()
            val modelRes = propAt(o.props["mpModel"], 0.0) as? LdsResource
            var path: String? = null; var rmd: String? = null
            if (id != null && type != null && type in 1..4) {
                val pl = "pl" + (id - 1).toString().padStart(3, '0'); val dir = "nativeWii/rom/player/$pl/"
                path = dir + pl + (if (type == 1) "_model.arc" else if (type == 2) "_ev_face.arc" else "_ev_hand.arc")
                rmd = if (type == 1) "model\\game\\$pl\\$pl" else if (type == 2) "model\\game\\$pl\\${pl}_face" else "model\\game\\$pl\\${pl}_hand${if (type == 3) "l" else "r"}"
            } else if (modelRes != null && modelRes.path.isNotEmpty()) { path = sc.path; rmd = modelRes.path }
            if (path == null || rmd == null || !game.has(path)) continue
            val a = getArc(path) ?: continue
            val mem = a.get(rmd, ArcTypes.RMD) ?: continue
            val pool = arrayListOf(a, arc)
            if (id != null) {
                val bp = "nativeWii/rom/player/pl${(id - 1).toString().padStart(3, '0')}/pl${(id - 1).toString().padStart(3, '0')}_model.arc"
                if (game.has(bp) && bp != path) getArc(bp)?.let { pool.add(it) }
            }
            val model = Rmd.parse(mem.data)
            val tex = LinkedHashMap<String, TexSource>()
            for (nm in model.materials.flatMap { m -> m.layers.map { it.tex } }.toCollection(LinkedHashSet())) {
                val full = model.wrapper.texPaths.firstOrNull { it.substringAfterLast('\\') == nm } ?: (rmd.substring(0, rmd.lastIndexOf('\\') + 1) + nm)
                val src = pool.firstOrNull { it.get(full, ArcTypes.TEX) != null } ?: continue
                tex[nm] = TexSource(full, src, pool.indexOf(src))
            }
            actors.add(Actor(o, model, path, rmd, type, id, tex))
        }
        val kl = lds.objects.firstOrNull { it.name == "obj_keyLight" }; val bl = lds.objects.firstOrNull { it.name == "obj_backLight" }; val al = lds.objects.firstOrNull { it.name == "obj_AmbientLight" }
        val capLds = captionLds ?: lds
        return Scene(sc, arc, lds, camObj, cuts, total, actors, kl, bl, al, capLds.objects.firstOrNull { it.props.containsKey("mMsgId") })
    }
    /** the scheduler of a scene ARC (the translation's copy brings its own caption timing) */
    fun schedulerLds(arc: Arc): LdsFile? = schedulerOf(arc)?.let { Lds.parse(it.data) }

    class FrameState(val actors: List<ActorFrame>, val cut: Int?, val camera: CameraAt?, val lighting: Map<String, Any?>?, val caption: Any?)
    class ActorFrame(val visible: Boolean, val motionPath: String?, val motionNo: Int, val motionFrame: Double)

    /** frame(f) of cutscene.js without the viewer: actors posed (state kept as the JS's), camera, lights, caption id */
    fun frame(X: Scene, f: Double): FrameState {
        val out = ArrayList<ActorFrame>()
        for (A in X.actors) {
            val o = A.obj
            val res = propAt(o.props["mpMotionList"], f) as? LdsResource; val no = (propAt(o.props["mMotion.mMotionNo"], f) as? Number)?.toDouble() ?: 0.0
            val mf = (propAt(o.props["mMotion.mFrame"], f) as? Number)?.toDouble() ?: 0.0
            val vis = shown(propAt(o.props["Draw"], f))
            val idx = if (no.isNaN()) 0.0 else no
            val mo = if (res != null && res.path.isNotEmpty() && idx == Math.floor(idx)) X.motionOf(res.path, idx.toInt()) else null
            if (!vis || mo == null) { out.add(ActorFrame(false, res?.path, no.toInt(), mf)); continue }
            var follow: Map<Int, DoubleArray>? = null
            if (A.type != null && A.type >= 2) {
                val body = X.actors.firstOrNull { it.type == 1 && it.id == A.id && it.world != null }
                if (body != null) {
                    val m = HashMap<Int, DoubleArray>()
                    val byName = HashMap<String, Int>().also { mm -> body.model.bones.forEachIndexed { i, b -> mm[b.name] = i } }
                    A.model.bones.forEachIndexed { i, b -> val k = byName[b.name]; if (k != null && b.name != "null" && body.world!!.getOrNull(k) != null) m[i] = body.world!![k] }
                    follow = if (m.isEmpty()) null else m
                    A.bodyOff = body.off
                }
            }
            pose(A, mo, minOf(mo.frames.toDouble() - 1, maxOf(0.0, if (mf.isNaN()) 0.0 else mf)), follow)
            out.add(ActorFrame(true, res?.path, no.toInt(), mf))
        }
        var cutI: Int? = null; var cam: CameraAt? = null
        if (X.camObj != null && X.cuts.isNotEmpty()) {
            val c = (propAt(X.camObj.props["mCut"], f) as? Number)?.toDouble(); val cf = (propAt(X.camObj.props["mFrame"], f) as? Number)?.toDouble()
            val cd = if (c == null || c.isNaN() || c == 0.0) 0.0 else c
            val ci = if (cd == Math.floor(cd)) cd.toInt() else -1
            X.cuts.getOrNull(ci)?.let { cutI = ci; cam = Mcl.cameraAt(it, if (cf == null || cf.isNaN()) 0.0 else cf) }
        }
        var lighting: Map<String, Any?>? = null
        if (X.keyLight != null) {
            fun v3(o: LdsObject?, p: String) = (o?.let { propAt(it.props[p], f) } as? List<*>)?.map { num(it) }
            val d = v3(X.keyLight, "mDir"); val s = v3(X.keyLight, "mColorScale") ?: listOf(1.0, 1.0, 1.0)
            val b = v3(X.backLight, "mDir"); val bs = v3(X.backLight, "mColorScale") ?: listOf(0.6, 0.6, 0.6)
            val as_ = v3(X.ambientLight, "mColorScale") ?: listOf(0.7, 0.7, 0.7)
            if (d != null) lighting = jo("obj" to jo("key" to jo("dir" to d, "color" to listOf(0.62 * s[0], 0.6 * s[1], 0.56 * s[2])),
                "back" to jo("dir" to (b ?: listOf(0.0, 0.3, 1.0)), "color" to listOf(0.32 * bs[0], 0.36 * bs[1], 0.42 * bs[2])), "ambient" to listOf(0.5 * as_[0], 0.5 * as_[1], 0.52 * as_[2])))
        }
        val caption = X.caption?.let { propAt(it.props["mMsgId"], f) }
        return FrameState(out, cutI, cam, lighting, caption)
    }

    /** CutsceneViewer.pose: re-skin an actor for a motion frame (root translation; parts above the joints ride joint 0) */
    fun pose(actor: Actor, motion: Motion, frame: Double, follow: Map<Int, DoubleArray>?) {
        val P = actor.poser; val world = P.pose(motion, frame, false, follow)
        val rt = motion.tracks.firstOrNull { it.joint == 255 && it.usage == 4 }
        val T = if (rt != null) Lmt.sampleKeys(rt.keys, frame, false) else doubleArrayOf(0.0, 0.0, 0.0)
        val root = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, T[0], T[1], T[2], 1.0)
        if (actor.free == null) {
            val recs = P.recs.map { it.node }.toHashSet(); val bones = actor.model.bones; val under = BooleanArray(bones.size)
            for (i in bones.indices) { var k = i; var g = 0; while (k >= 0 && g < 64) { if (k in recs) { under[i] = true; break }; k = bones[k].parent; g++ } }
            actor.free = BooleanArray(bones.size) { !under[it] }
            actor.j0 = P.recs.firstOrNull { it.joint == 0 }?.node ?: -1
        }
        var off = actor.bodyOff
        if (actor.j0 >= 0 && world.getOrNull(actor.j0) != null && follow == null) {
            val w = world[actor.j0]; val b = P.bind[actor.j0]
            off = doubleArrayOf(w[12] - b[12], w[13] - b[13], w[14] - b[14])
        }
        actor.off = off
        val free = actor.free!!
        val skin = world.mapIndexed { i, w ->
            var m = Lmt.mul(w, P.invBind[i])
            if (off != null && free[i]) m = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, off[0], off[1], off[2], 1.0)
            Lmt.mul(root, m)
        }
        actor.world = world
        actor.model.objects.forEachIndexed { oi, o ->
            val g = o.geometry; val out = actor.pos[oi]; val on = actor.nrm[oi]; val nv = g.pos.size / 3
            for (v in 0 until nv) {
                val x = g.pos[v * 3].toDouble(); val y = g.pos[v * 3 + 1].toDouble(); val z = g.pos[v * 3 + 2].toDouble()
                var ax = 0.0; var ay = 0.0; var az = 0.0; var nx = 0.0; var ny = 0.0; var nz = 0.0; var ws = 0.0
                for (k in 0 until 4) {
                    val w = g.skinW[v * 4 + k].toDouble()
                    if (!(w > 0)) continue
                    val M = skin.getOrNull(g.skinI[v * 4 + k]) ?: continue
                    ws += w; ax += w * (M[0] * x + M[4] * y + M[8] * z + M[12]); ay += w * (M[1] * x + M[5] * y + M[9] * z + M[13]); az += w * (M[2] * x + M[6] * y + M[10] * z + M[14])
                    if (g.nrm != null) { val a = g.nrm[v * 3].toDouble(); val b = g.nrm[v * 3 + 1].toDouble(); val c = g.nrm[v * 3 + 2].toDouble()
                        nx += w * (M[0] * a + M[4] * b + M[8] * c); ny += w * (M[1] * a + M[5] * b + M[9] * c); nz += w * (M[2] * a + M[6] * b + M[10] * c) }
                }
                if (ws == 0.0) continue
                out[v * 3] = (ax / ws).toFloat(); out[v * 3 + 1] = (ay / ws).toFloat(); out[v * 3 + 2] = (az / ws).toFloat()
                if (g.nrm != null && on != null) { val l = JsMath.hypot(nx, ny, nz).let { if (it == 0.0 || it.isNaN()) 1.0 else it }; on[v * 3] = (nx / l).toFloat(); on[v * 3 + 1] = (ny / l).toFloat(); on[v * 3 + 2] = (nz / l).toFloat() }
            }
        }
    }
}
