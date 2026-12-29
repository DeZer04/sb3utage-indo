package io.github.dezer04.sb3umodstudio.render

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.SystemClock
import io.github.dezer04.sb3umodstudio.core.Geometry
import io.github.dezer04.sb3umodstudio.core.Lmt
import io.github.dezer04.sb3umodstudio.core.Motion
import io.github.dezer04.sb3umodstudio.core.Poser
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.core.RmdModel
import io.github.dezer04.sb3umodstudio.core.gl.Box3
import io.github.dezer04.sb3umodstudio.core.gl.Hit
import io.github.dezer04.sb3umodstudio.core.gl.PickMesh
import io.github.dezer04.sb3umodstudio.core.gl.Picking
import io.github.dezer04.sb3umodstudio.core.gl.ShaderGen
import io.github.dezer04.sb3umodstudio.core.gl.ViewerCamera
import io.github.dezer04.sb3umodstudio.core.gl.ViewerMaterial
import io.github.dezer04.sb3umodstudio.core.gl.Wires
import io.github.dezer04.sb3umodstudio.core.studio.Model3d
import io.github.dezer04.sb3umodstudio.core.studio.ViewDraw
import io.github.dezer04.sb3umodstudio.core.studio.viewDraws
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * The character viewer (viewer.js Viewer) on GLES 3.0: an RMD's draws as skinned meshes on one skeleton (bone matrices
 * in a float texture), the game's TEV materials (ShaderGen), a motion played at 60 frames a second, the orbit camera,
 * a floor shadow, bone lines, debug modes, highlight and picking. Everything GL runs on the GLSurfaceView thread; the
 * setters queue their work there.
 */
class ModelRenderer(private val view: GLSurfaceView) : GLSurfaceView.Renderer {
    val camera = ViewerCamera()
    @Volatile var playing = false
    @Volatile var speed = 1.0
    @Volatile var debugMode = 0
    @Volatile var showBones = false
    /** called on the GL thread after each frame advance of a playing motion */
    var onFrame: ((Double) -> Unit)? = null
    /**
     * called on the GL thread when something could not be drawn (a shader the GPU's driver refuses, GL work that
     * threw): the view keeps going without that part instead of taking the app down; the studio shows the message
     */
    var onError: ((String) -> Unit)? = null
    private var lastError = ""
    private fun report(what: String, e: Throwable) {
        android.util.Log.e(Gl.TAG, what, e)
        val msg = "$what: ${e.message ?: e.javaClass.simpleName}"
        if (msg != lastError) { lastError = msg; onError?.invoke(msg) }
    }

    private class DrawMesh(val index: Int, val part: ViewDraw, val geometry: Geometry, val material: ViewerMaterial, val program: Gl.Program, val vao: Int, val count: Int,
                           val lines: Boolean, val buffers: IntArray, val textures: List<Pair<Int, Int>>, var highlight: Float = 0f)
    /** a mesh of an import, before it is in the model: on the model's bones, in its file's picture, unlit */
    private class PreviewMesh(val source: Model3d.PreviewMesh, val vao: Int, val position: Int, val buffers: IntArray, val texture: Int)
    private class Attachment(val model: RmdModel, val meshes: MutableList<DrawMesh>, val bind: List<DoubleArray>, val inv: List<DoubleArray>, val follow: IntArray, val attach: Int)

    private var model: RmdModel? = null
    private var poser: Poser? = null
    private var motion: Motion? = null
    var frame = 0.0; private set
    private var world: List<DoubleArray>? = null
    private val meshes = ArrayList<DrawMesh>()
    private val attachments = ArrayList<Attachment>()
    private val programs = HashMap<String, Gl.Program>()
    private val textures = HashMap<String, Pair<Int, Boolean>>()        // name -> GL id, mipmapped
    private val texData = HashMap<String, Rgba>()                       // kept to upload again after a context loss
    private val attachTex = HashMap<String, Rgba>()                     // the attachments' textures, the same
    private val samplers = HashMap<String, Int>()
    private var blank = 0
    private var boneTex = 0
    private var solid: Gl.Program? = null
    private var floorVao = 0; private var floorCount = 0
    private var lineVao = 0; private var lineVbo = 0
    private var shapes: Map<String, Geometry> = emptyMap()              // part name -> shown instead of the model's own (Ringankan)
    private var wireframe = false
    private val preview = ArrayList<PreviewMesh>()
    private var previewSource: List<Model3d.PreviewMesh> = emptyList(); private var previewT: DoubleArray? = null
    private var previewFor: String? = null           // the part the import replaces ("*": all), not drawn meanwhile
    @Volatile private var previewCut = 0f; @Volatile private var previewTwoSided = false
    private var previewProgram: Gl.Program? = null
    private var width = 1; private var height = 1
    private var last = 0L

    // lights of viewer.js (camera space, as three.js passes them to the shader)
    private val keyDir = norm(-0.45f, 0.6f, 0.66f); private val keyColor = floatArrayOf(0.50f, 0.49f, 0.47f)
    private val fillDir = norm(0.7f, 0.1f, 0.3f); private val fillColor = floatArrayOf(0.12f, 0.13f, 0.16f)
    private val ambient = floatArrayOf(0.48f, 0.48f, 0.50f); private val rimColor = floatArrayOf(0.10f, 0.10f, 0.12f)
    private fun norm(x: Float, y: Float, z: Float): FloatArray { val l = Math.sqrt((x * x + y * y + z * z).toDouble()).toFloat(); return floatArrayOf(x / l, y / l, z / l) }

    // Work for the GL thread: kept here (not GLSurfaceView.queueEvent) so that it survives the view being detached
    // (another section open) and runs at the next frame of the next surface; the surface's rebuild runs first.
    private val pending = java.util.concurrent.ConcurrentLinkedQueue<() -> Unit>()
    private fun post(f: () -> Unit) { pending.add(f); view.requestRender() }
    private fun runPending() { while (true) { val f = pending.poll() ?: break; try { f() } catch (e: Throwable) { report("3D", e) } } }

    // ------------------------------------------------------------------------------------------------ public API
    /** show a model with its textures (short name -> RGBA, already capped to the view's size) */
    fun setModel(m: RmdModel, tex: Map<String, Rgba>, fit: Boolean = true) = post {
        clear()
        model = m; poser = Poser(m)
        texData.putAll(tex)
        for ((name, t) in tex) textures[name] = Gl.texture(t.rgba, t.w, t.h) to isPot(t.w, t.h)
        buildMeshes(m, meshes)
        applyPose(poser!!.bind)
        if (fit) fitCamera()
        view.requestRender()
    }
    /** a weapon (or any model) carried by the shown character, as viewer.js addAttachment */
    fun addAttachment(m: RmdModel, tex: Map<String, Rgba>, attach: Int) = post {
        val body = model ?: return@post
        for ((name, t) in tex) if (name !in textures) { texData[name] = t; textures[name] = Gl.texture(t.rgba, t.w, t.h) to isPot(t.w, t.h) }
        val bind = m.bones.map { Lmt.from34(it.bind) }; val inv = bind.map { Lmt.invert(it) }
        val byName = HashMap<String, Int>().also { mm -> body.bones.forEachIndexed { i, b -> mm[b.name] = i } }
        val follow = IntArray(m.bones.size) { i -> if (attach < 0 && m.wrapper.records.any { it.node == i } && byName.containsKey(m.bones[i].name)) byName[m.bones[i].name]!! else -1 }
        val list = ArrayList<DrawMesh>(); buildMeshes(m, list)
        attachments.add(Attachment(m, list, bind, inv, follow, attach))
        attachTex.putAll(tex)
        view.requestRender()
    }
    /** nothing shown (another game opened) */
    fun clearModel() = post { clear(); view.requestRender() }
    fun removeAttachments() = post { for (a in attachments) a.meshes.forEach { free(it) }; attachments.clear(); view.requestRender() }

    /** the view as a picture (viewer.js snapshot): a frame drawn now and read back, transparent where nothing is drawn */
    fun snapshot(result: (android.graphics.Bitmap?) -> Unit) = post {
        val bmp = try {
            onDrawFrame(null)
            val buf = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.nativeOrder())
            GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
            GLES30.glReadPixels(0, 0, width, height, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            val px = IntArray(width * height)
            for (y in 0 until height) for (x in 0 until width) {
                val o = ((height - 1 - y) * width + x) * 4          // GL rows start at the bottom
                val r = buf.get(o).toInt() and 255; val g = buf.get(o + 1).toInt() and 255; val b = buf.get(o + 2).toInt() and 255; val a = buf.get(o + 3).toInt() and 255
                // the framebuffer holds premultiplied colour (blending): back to straight ARGB
                px[y * width + x] = if (a == 0) 0 else (a shl 24) or (minOf(255, r * 255 / a) shl 16) or (minOf(255, g * 255 / a) shl 8) or minOf(255, b * 255 / a)
            }
            android.graphics.Bitmap.createBitmap(px, width, height, android.graphics.Bitmap.Config.ARGB_8888)
        } catch (e: Throwable) { android.util.Log.w(Gl.TAG, "snapshot", e); null }
        result(bmp)
    }
    fun setMotion(m: Motion?, at: Double = 0.0) = post { motion = m; frame = 0.0; if (m == null) poser?.let { applyPose(it.bind) } else poseAt(minOf(at, maxOf(0.0, m.frames - 1.0))); view.requestRender() }
    /** other shapes for the model's parts (by name) while a tool is open; empty = the model's own */
    fun setShapes(s: Map<String, Geometry>) = post {
        shapes = s
        for (i in meshes.indices) { val dm = meshes[i]; val g = shapeOf(dm.part); if (g !== dm.geometry) rebuild(i, dm) }
        view.requestRender()
    }
    /** the triangles as lines */
    fun setWireframe(on: Boolean) = post { if (on != wireframe) { wireframe = on; for (i in meshes.indices) rebuild(i, meshes[i]) }; view.requestRender() }

    /** an import shown on the model before it is added (null: none); T = where it goes (Model3d.transform), instead = the part it replaces ("*": all) */
    fun setPreview(list: List<Model3d.PreviewMesh>?, T: DoubleArray?, instead: String? = null) = post {
        freePreview(); previewSource = list ?: emptyList(); previewT = T; previewFor = if (list == null) null else instead
        for (p in previewSource) buildPreview(p)
        view.requestRender()
    }
    fun movePreview(T: DoubleArray) = post {
        previewT = T
        for (p in preview) { val a = moved(p.source.geometry.pos, T); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, p.position); GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, a.size * 4, Gl.floats(a), GLES30.GL_DYNAMIC_DRAW) }
        view.requestRender()
    }
    fun previewLook(alphaTest: Boolean, twoSided: Boolean) { previewCut = if (alphaTest) 0.5f else 0f; previewTwoSided = twoSided; view.requestRender() }
    fun seek(f: Double) = post { poseAt(f); view.requestRender() }
    /** replace a texture's pixels (live recolour preview) */
    fun updateTexture(name: String, t: Rgba) = post {
        texData[name] = t
        textures[name] = Gl.texture(t.rgba, t.w, t.h, textures[name]?.first ?: 0) to isPot(t.w, t.h)       // the meshes keep its number
        view.requestRender()
    }
    /** highlight the draws whose material uses a texture (0.9 s in the studio; the caller clears it) */
    fun highlight(drawIndices: Set<Int>) = post { for (m in meshes) m.highlight = if (m.index in drawIndices) 1f else 0f; view.requestRender() }
    fun fit() = post { fitCamera(); view.requestRender() }
    /** the camera further away from what it looks at (f > 1) or nearer */
    fun back(f: Double) = post { camera.dolly(f); view.requestRender() }

    /** what stands on the stage as one sees it now, h pixels high, without the ground and with nothing around it (charwiz.js mkPhoto) */
    fun photo(h: Int, result: (Rgba?) -> Unit) = post {
        val w = Math.round(h * camera.aspect).toInt().coerceIn(1, 2048); val ids = IntArray(3)
        val out = try {
            GLES30.glGenFramebuffers(1, ids, 0); GLES30.glGenRenderbuffers(2, ids, 1); GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, ids[0])
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, ids[1]); GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_RGBA8, w, h)
            GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_RENDERBUFFER, ids[1])
            GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, ids[2]); GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, w, h)
            GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, ids[2])
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "framebuffer" }
            GLES30.glViewport(0, 0, w, h); GLES30.glClearColor(0f, 0f, 0f, 0f); drawScene(false)
            val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); GLES30.glPixelStorei(GLES30.GL_PACK_ALIGNMENT, 1)
            GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, buf)
            val px = ByteArray(w * h * 4)
            for (y in 0 until h) { buf.position((h - 1 - y) * w * 4); buf.get(px, y * w * 4, w * 4) }          // GL rows start at the bottom
            for (i in px.indices step 4) { val a = px[i + 3].toInt() and 255; if (a in 1..254) for (k in 0..2) px[i + k] = minOf(255, (px[i + k].toInt() and 255) * 255 / a).toByte() }
            Rgba(px, w, h)
        } catch (e: Throwable) { android.util.Log.w(Gl.TAG, "photo", e); null }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0); GLES30.glViewport(0, 0, width, height)
        GLES30.glDeleteFramebuffers(1, ids, 0); GLES30.glDeleteRenderbuffers(2, ids, 1)
        view.requestRender(); result(out)
    }

    /** the draw and texture point under a view point (pixels); null = nothing */
    fun pick(x: Float, y: Float, result: (Hit?) -> Unit) = post {
        val (o, d) = Picking.ray(camera, x / width * 2.0 - 1, 1 - y / height * 2.0)
        val m = model
        val boneMats = world?.let { w -> poser?.let { p -> w.mapIndexed { i, wi -> Lmt.mul(wi, p.invBind[i]) } } }
        val list = if (m == null) emptyList() else meshes.map { dm ->
            val g = dm.geometry
            PickMesh(dm.index, Picking.skinned(g, boneMats), g.index, g.uv, dm.material.state.side)
        }
        result(Picking.pick(o, d, list))
    }

    // ------------------------------------------------------------------------------------------------ GL thread
    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        val keep = attachments.toList()
        programs.clear(); textures.clear(); samplers.clear(); meshes.clear(); attachments.clear(); preview.clear(); previewProgram = null
        blank = Gl.texture(byteArrayOf(-1, -1, -1, -1), 1, 1)
        val t = IntArray(1); GLES30.glGenTextures(1, t, 0); boneTex = t[0]
        try {
            solid = Gl.Program(ShaderGen.ES_SOLID_VERT, ShaderGen.ES_SOLID_FRAG)
            buildFloor(); buildLines()
            model?.let { m -> val p = poser; model = null; setModelAgain(m, p) }
            for (a in keep) {
                for ((name, t) in attachTex) if (name !in textures) textures[name] = Gl.texture(t.rgba, t.w, t.h) to isPot(t.w, t.h)
                val list = ArrayList<DrawMesh>(); buildMeshes(a.model, list)
                attachments.add(Attachment(a.model, list, a.bind, a.inv, a.follow, a.attach))
            }
            for (p in previewSource) buildPreview(p)
        } catch (e: Throwable) { report("3D", e) }
        last = SystemClock.uptimeMillis()
    }
    private fun setModelAgain(m: RmdModel, p: Poser?) {
        model = m; poser = p ?: Poser(m)
        for ((name, t) in texData) textures[name] = Gl.texture(t.rgba, t.w, t.h) to isPot(t.w, t.h)
        buildMeshes(m, meshes); applyPose(world ?: poser!!.bind)
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { width = maxOf(1, w); height = maxOf(1, h); GLES30.glViewport(0, 0, width, height); camera.aspect = width.toDouble() / height }

    override fun onDrawFrame(gl: GL10?) {
        runPending()
        val now = SystemClock.uptimeMillis(); val dt = (now - last) / 1000.0; last = now
        val mo = motion
        if (mo != null && playing) {
            var f = frame + dt * 60 * speed
            if (f >= mo.frames) f = if (mo.loop != 0L && mo.loop < mo.frames) mo.loop.toDouble() else 0.0
            poseAt(f); onFrame?.invoke(f)
        }
        // the stage colour (#1c1714): a SurfaceView sits behind the window, so the page cannot show through it
        GLES30.glClearColor(0x1c / 255f, 0x17 / 255f, 0x14 / 255f, 1f)
        drawScene(true)
        if (playing && motion != null) view.requestRender()
    }
    private fun drawScene(floor: Boolean) {
        GLES30.glDepthMask(true)           // the last mesh may have left it off: the depth of the picture before would stay
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val proj = Gl.mat4(camera.projection()); val viewM = camera.view()
        val nm = ViewerCamera.normalMatrix(viewM).map { it.toFloat() }.toFloatArray()
        val vm = Gl.mat4(viewM)
        if (floor) drawFloor(proj, viewM)
        // opaque first, then transparent, each by render order (three.js sorts the same way, then by depth)
        val all = meshes.map { it to -1 } + attachments.flatMapIndexed { ai, a -> a.meshes.map { it to ai } }
        val sorted = all.sortedWith(compareBy({ it.first.material.state.transparent }, { it.first.renderOrder() }))
        try {
            for ((dm, ai) in sorted) {
                if (ai < 0 && previewFor != null && (previewFor == "*" || previewFor == dm.part.obj.name)) continue
                uploadBones(if (ai < 0) skinMatrices() else attachmentMatrices(attachments[ai]))
                drawMesh(dm, proj, vm, nm)
            }
            drawPreview(proj, vm, nm)
            if (showBones && floor) drawBones(proj, viewM)
        } catch (e: Throwable) { report("3D", e) }
    }
    private fun DrawMesh.renderOrder() = material.renderOrder

    // ------------------------------------------------------------------------------------------------ meshes
    private fun isPot(w: Int, h: Int) = (w and (w - 1)) == 0 && (h and (h - 1)) == 0

    private fun program(frag: String): Gl.Program = programs.getOrPut(frag) { Gl.Program(ShaderGen.esVertex(false, true), ShaderGen.esFragment(frag)) }

    private fun shapeOf(vd: ViewDraw): Geometry = shapes[vd.obj.name] ?: vd.obj.geometry
    private fun buildMeshes(m: RmdModel, out: MutableList<DrawMesh>) { for (vd in viewDraws(m)) buildMesh(vd, if (out === meshes) shapeOf(vd) else vd.obj.geometry, out === meshes && wireframe)?.let { out.add(it) } }
    private fun rebuild(i: Int, old: DrawMesh) { val n = buildMesh(old.part, shapeOf(old.part), wireframe) ?: return; n.highlight = old.highlight; meshes[i] = n; free(old) }

    /** the seven vertex arrays every skinned program reads; returns their buffers, the position's first */
    private fun vertexArrays(g: Geometry, pos: FloatArray, usage: Int = GLES30.GL_STATIC_DRAW): ArrayList<Int> {
        val nv = g.pos.size / 3; val bufs = ArrayList<Int>()
        fun attr(slot: Int, data: FloatArray, n: Int, use: Int = GLES30.GL_STATIC_DRAW) {
            bufs.add(Gl.buffer(GLES30.GL_ARRAY_BUFFER, Gl.floats(data), data.size * 4, use))
            GLES30.glEnableVertexAttribArray(slot); GLES30.glVertexAttribPointer(slot, n, GLES30.GL_FLOAT, false, 0, 0)
        }
        attr(Gl.A_POSITION, pos, 3, usage)
        attr(Gl.A_NORMAL, g.nrm ?: FloatArray(nv * 3), 3)
        attr(Gl.A_UV, g.uv ?: FloatArray(nv * 2), 2)
        attr(Gl.A_UVB, g.uv1 ?: g.uv ?: FloatArray(nv * 2), 2)
        attr(Gl.A_COLOR, g.col ?: FloatArray(nv * 4) { 1f }, 4)
        attr(Gl.A_SKIN_INDEX, FloatArray(g.skinI.size) { g.skinI[it].toFloat() }, 4)
        attr(Gl.A_SKIN_WEIGHT, g.skinW, 4)
        return bufs
    }
    private fun buildMesh(vd: ViewDraw, g: Geometry, lines: Boolean): DrawMesh? {
        val mat = vd.mat
        val vmat = ShaderGen.materialFor(mat, vd.draw) { textures.containsKey(it) }
        // the program first: a driver that refuses this material's shader skips the part (reported), not the app
        val prog = try { program(vmat.fragment) } catch (e: Throwable) { report("Shader ${mat.name}", e); return null }
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); GLES30.glBindVertexArray(vao[0])
        val bufs = vertexArrays(g, g.pos)
        val index = if (lines) Wires.of(g.index) else g.index
        bufs.add(Gl.buffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, Gl.ints(index), index.size * 4))
        GLES30.glBindVertexArray(0)
        // texture units: the TEV's texmaps 0..7, or the simple material's base / mask / env / alpha
        val tex = ArrayList<Pair<Int, Int>>()          // texture id, sampler id per unit
        fun bind(name: String?, wrapS: Int, wrapT: Int): Pair<Int, Int> {
            val t = name?.let { textures[it] }
            return if (t == null) blank to sampler(1000, 1000, false) else t.first to sampler(wrapS, wrapT, t.second)
        }
        if (vmat.tev) for (i in 0 until 8) {
            val L = vmat.layers.firstOrNull { it.map == i }
            tex.add(bind(L?.tex, vmat.wrap(L?.layer?.wrapS ?: 1), vmat.wrap(L?.layer?.wrapT ?: 1)))
        } else {
            fun pick(r: String) = vmat.layers.firstOrNull { it.role == r }
            var base = pick("base"); var mask = pick("mask")
            if (base == null && mask != null) { base = mask; mask = null }
            for (L in listOf(base, mask, pick("env"), pick("alpha"))) tex.add(bind(L?.tex, 1000, 1000))
        }
        return DrawMesh(vd.index, vd, g, vmat, prog, vao[0], index.size, lines, bufs.toIntArray(), tex)
    }

    // ------------------------------------------------------------------------------------------------ an import before it is added
    private fun moved(pos: FloatArray, T: DoubleArray?): FloatArray {
        val e = T ?: return pos
        val o = FloatArray(pos.size)
        for (i in 0 until pos.size - 2 step 3) {
            val x = pos[i]; val y = pos[i + 1]; val z = pos[i + 2]
            o[i] = (e[0] * x + e[4] * y + e[8] * z + e[12]).toFloat(); o[i + 1] = (e[1] * x + e[5] * y + e[9] * z + e[13]).toFloat(); o[i + 2] = (e[2] * x + e[6] * y + e[10] * z + e[14]).toFloat()
        }
        return o
    }
    private fun buildPreview(p: Model3d.PreviewMesh) {
        val g = p.geometry; val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); GLES30.glBindVertexArray(vao[0])
        val bufs = vertexArrays(g, moved(g.pos, previewT), GLES30.GL_DYNAMIC_DRAW)
        bufs.add(Gl.buffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, Gl.ints(g.index), g.index.size * 4))
        GLES30.glBindVertexArray(0)
        val t = p.texture
        preview.add(PreviewMesh(p, vao[0], bufs[0], bufs.toIntArray(), if (t != null) Gl.texture(t.rgba, t.w, t.h) else 0))
    }
    private fun freePreview() {
        for (p in preview) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(p.vao), 0); GLES30.glDeleteBuffers(p.buffers.size, p.buffers, 0)
            if (p.texture != 0) GLES30.glDeleteTextures(1, intArrayOf(p.texture), 0)
        }
        preview.clear()
    }
    private fun drawPreview(proj: FloatArray, vm: FloatArray, nm: FloatArray) {
        if (preview.isEmpty() || model == null) return
        val p = previewProgram ?: Gl.Program(ShaderGen.esVertex(false, true), ShaderGen.ES_PREVIEW_FRAG).also { previewProgram = it }
        uploadBones(skinMatrices())
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p.u("projectionMatrix"), 1, false, proj, 0); GLES30.glUniformMatrix4fv(p.u("modelViewMatrix"), 1, false, vm, 0)
        GLES30.glUniformMatrix3fv(p.u("normalMatrix"), 1, false, nm, 0)
        GLES30.glUniform1f(p.u("alphaCut"), previewCut); GLES30.glUniform1i(p.u("tBase"), 0); GLES30.glUniform1i(p.u("boneTexture"), 8)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE8); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTex); GLES30.glBindSampler(8, 0)
        GLES30.glDisable(GLES30.GL_BLEND); GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glDepthFunc(GLES30.GL_LEQUAL); GLES30.glDepthMask(true)
        if (previewTwoSided) GLES30.glDisable(GLES30.GL_CULL_FACE) else { GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_BACK) }
        for (m in preview) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (m.texture != 0) m.texture else blank); GLES30.glBindSampler(0, 0)
            GLES30.glUniform1f(p.u("hasTex"), if (m.texture != 0) 1f else 0f)
            GLES30.glBindVertexArray(m.vao); GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.source.geometry.index.size, GLES30.GL_UNSIGNED_INT, 0)
        }
        GLES30.glBindVertexArray(0)
    }
    private fun sampler(s: Int, t: Int, mip: Boolean) = samplers.getOrPut("$s/$t/$mip") { Gl.sampler(s, t, mip) }

    private fun free(dm: DrawMesh) {
        GLES30.glDeleteVertexArrays(1, intArrayOf(dm.vao), 0)
        GLES30.glDeleteBuffers(dm.buffers.size, dm.buffers, 0)
    }
    private fun clear() {
        for (m in meshes) free(m); meshes.clear()
        for (a in attachments) a.meshes.forEach { free(it) }; attachments.clear()
        for ((id) in textures.values) GLES30.glDeleteTextures(1, intArrayOf(id), 0)
        textures.clear(); texData.clear(); attachTex.clear()
        model = null; poser = null; motion = null; world = null
        shapes = emptyMap(); wireframe = false
        freePreview(); previewSource = emptyList(); previewT = null; previewFor = null
    }

    private fun drawMesh(dm: DrawMesh, proj: FloatArray, vm: FloatArray, nm: FloatArray) {
        val p = dm.program; val st = dm.material.state
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p.u("projectionMatrix"), 1, false, proj, 0)
        GLES30.glUniformMatrix4fv(p.u("modelViewMatrix"), 1, false, vm, 0)
        GLES30.glUniformMatrix3fv(p.u("normalMatrix"), 1, false, nm, 0)
        GLES30.glUniform3fv(p.u("keyDir"), 1, keyDir, 0); GLES30.glUniform3fv(p.u("keyColor"), 1, keyColor, 0)
        GLES30.glUniform3fv(p.u("fillDir"), 1, fillDir, 0); GLES30.glUniform3fv(p.u("fillColor"), 1, fillColor, 0)
        GLES30.glUniform3fv(p.u("ambient"), 1, ambient, 0); GLES30.glUniform3fv(p.u("rimColor"), 1, rimColor, 0)
        GLES30.glUniform4f(p.u("ambOverride"), 0f, 0f, 0f, 0f); GLES30.glUniform4f(p.u("fogColor"), 0f, 0f, 0f, 0f); GLES30.glUniform2f(p.u("fogRange"), 0f, 1f)
        GLES30.glUniform1f(p.u("highlight"), dm.highlight); GLES30.glUniform1i(p.u("debugMode"), debugMode)
        val names = if (dm.material.tev) (0 until 8).map { "tMap$it" } else listOf("tBase", "tMask", "tEnv", "tAlpha")
        dm.textures.forEachIndexed { unit, (tex, smp) ->
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex); GLES30.glBindSampler(unit, smp)
            GLES30.glUniform1i(p.u(names[unit]), unit)
        }
        if (!dm.material.tev) {
            val h = dm.material.simpleHas!!
            GLES30.glUniform4f(p.u("has"), h[0].toFloat(), h[1].toFloat(), h[2].toFloat(), h[3].toFloat())
            GLES30.glUniform1f(p.u("hasAlpha"), dm.material.simpleHasAlpha.toFloat()); GLES30.glUniform1f(p.u("alphaCut"), dm.material.simpleAlphaCut.toFloat())
        }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE8); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTex); GLES30.glBindSampler(8, 0)
        GLES30.glUniform1i(p.u("boneTexture"), 8)
        // cull: GX front faces were turned counter-clockwise by the RMD reader
        when (st.side) { 2 -> GLES30.glDisable(GLES30.GL_CULL_FACE); 1 -> { GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_FRONT) }
            else -> { GLES30.glEnable(GLES30.GL_CULL_FACE); GLES30.glCullFace(GLES30.GL_BACK) } }
        if (st.blending == 5) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendEquation(st.glBlendEquation); GLES30.glBlendFunc(st.glBlendSrc, st.glBlendDst) }
        else if (st.transparent) { GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendEquation(GLES30.GL_FUNC_ADD)
            GLES30.glBlendFuncSeparate(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA, GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA) }
        else GLES30.glDisable(GLES30.GL_BLEND)
        if (st.depthTest) { GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glDepthFunc(st.glDepthFunc) } else GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(st.depthWrite)
        GLES30.glBindVertexArray(dm.vao)
        GLES30.glDrawElements(if (dm.lines) GLES30.GL_LINES else GLES30.GL_TRIANGLES, dm.count, GLES30.GL_UNSIGNED_INT, 0)
        GLES30.glBindVertexArray(0)
    }

    // ------------------------------------------------------------------------------------------------ pose
    private fun poseAt(f: Double) { val m = motion ?: return; val p = poser ?: return; frame = f; applyPose(p.pose(m, f)) }
    private fun applyPose(w: List<DoubleArray>) { world = w }
    private fun skinMatrices(): List<DoubleArray> { val w = world ?: return emptyList(); val p = poser ?: return emptyList(); return w.mapIndexed { i, wi -> Lmt.mul(wi, p.invBind[i]) } }
    private fun attachmentMatrices(a: Attachment): List<DoubleArray> {
        val W = world ?: return emptyList()
        val base = if (a.attach >= 0) W[a.attach] else Lmt.fromRowVec(FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f })
        return a.model.bones.indices.map { i -> val bw = if (a.follow[i] >= 0) W[a.follow[i]] else Lmt.mul(base, a.bind[i]); Lmt.mul(bw, a.inv[i]) }
    }
    private fun uploadBones(mats: List<DoubleArray>) {
        if (mats.isEmpty()) return
        val buf = ByteBuffer.allocateDirect(mats.size * 64).order(ByteOrder.nativeOrder()).asFloatBuffer()
        for (m in mats) for (k in 0 until 16) buf.put(m[k].toFloat())
        buf.position(0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE8); GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, boneTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA32F, mats.size * 4, 1, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, buf)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
    }

    private fun fitCamera() {
        val m = model ?: return
        val boxes = meshes.map { dm -> Box3().ofPositions(dm.part.obj.geometry.pos) }
        camera.fit(boxes, m.wrapper.joints, if (motion != null) world else null, m.bones.size)
    }

    // ------------------------------------------------------------------------------------------------ helpers
    private fun buildFloor() {
        val n = 48; val v = FloatArray((n + 2) * 3)
        for (i in 0..n) { val a = 2 * Math.PI * i / n; v[(i + 1) * 3] = (90 * Math.cos(a)).toFloat(); v[(i + 1) * 3 + 2] = (-90 * Math.sin(a)).toFloat() }
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); GLES30.glBindVertexArray(vao[0])
        Gl.buffer(GLES30.GL_ARRAY_BUFFER, Gl.floats(v), v.size * 4)
        GLES30.glEnableVertexAttribArray(Gl.A_POSITION); GLES30.glVertexAttribPointer(Gl.A_POSITION, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
        floorVao = vao[0]; floorCount = n + 2
    }
    private fun drawFloor(proj: FloatArray, viewM: DoubleArray) {
        if (!camera.floorVisible || model == null) return
        val s = solid ?: return
        val mvp = Lmt.mul(camera.projection(), Lmt.mul(viewM, doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, camera.floorY, 0.0, 1.0)))
        GLES30.glUseProgram(s.id)
        GLES30.glUniformMatrix4fv(s.u("mvp"), 1, false, Gl.mat4(mvp), 0); GLES30.glUniform4f(s.u("color"), 0f, 0f, 0f, 0.25f)
        GLES30.glEnable(GLES30.GL_BLEND); GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST); GLES30.glDepthMask(false); GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glBindVertexArray(floorVao); GLES30.glDrawArrays(GLES30.GL_TRIANGLE_FAN, 0, floorCount); GLES30.glBindVertexArray(0)
        GLES30.glDepthMask(true)
    }
    private fun buildLines() {
        val vao = IntArray(1); GLES30.glGenVertexArrays(1, vao, 0); GLES30.glBindVertexArray(vao[0])
        val b = IntArray(1); GLES30.glGenBuffers(1, b, 0); GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, b[0])
        GLES30.glEnableVertexAttribArray(Gl.A_POSITION); GLES30.glVertexAttribPointer(Gl.A_POSITION, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glBindVertexArray(0)
        lineVao = vao[0]; lineVbo = b[0]
    }
    private fun drawBones(proj: FloatArray, viewM: DoubleArray) {
        val m = model ?: return; val w = world ?: return; val s = solid ?: return
        val pts = ArrayList<Float>()
        m.bones.forEachIndexed { i, b -> if (b.parent >= 0) { val p = w[b.parent]; val c = w[i]; pts.addAll(listOf(p[12], p[13], p[14], c[12], c[13], c[14]).map { it.toFloat() }) } }
        if (pts.isEmpty()) return
        val arr = pts.toFloatArray()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, lineVbo); GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, arr.size * 4, Gl.floats(arr), GLES30.GL_DYNAMIC_DRAW)
        GLES30.glUseProgram(s.id)
        GLES30.glUniformMatrix4fv(s.u("mvp"), 1, false, Gl.mat4(Lmt.mul(camera.projection(), viewM)), 0)
        GLES30.glUniform4f(s.u("color"), 1f, 0xd3 / 255f, 0x4d / 255f, 1f)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glBindVertexArray(lineVao); GLES30.glDrawArrays(GLES30.GL_LINES, 0, arr.size / 3); GLES30.glBindVertexArray(0)
    }
}
