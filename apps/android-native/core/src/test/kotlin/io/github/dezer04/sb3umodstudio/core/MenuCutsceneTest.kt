package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class MenuCutsceneTest {
    private val game by lazy { FolderGame(Golden.root!!, true) }
    private val layouts by lazy { SceneData.listLayouts(game) }

    @Test fun menu() = Golden.check("menu") { id ->
        val list = layouts
        if (id == "list") return@check jo("n" to list.size, "order" to sha256Hex(Json.stringify(list.map { listOf(it.arc, it.name, it.group) })),
            "first" to SceneData.defaultLayout(list), "head" to list.take(30).map { listOf(it.arc, it.name, it.group) })
        val (arcPath, name, dummyS) = id.split('|')
        val lsp = Lsp.parse(Arc.parse(Golden.read(arcPath)).get(name, Lsp.TYPE)!!.data)
        val draws = SceneData.drawList(lsp, dummyS == "true")
        val picks = ArrayList<Int>()
        var y = 0
        while (y < 480) { var x = 0; while (x < 854) { picks.add(SceneData.pick(draws, (x - 107).toDouble(), y.toDouble())); x += 61 }; y += 40 }
        jo("draws" to sha256Hex(Json.stringify(draws.map { q -> listOf(q.index, q.m, q.fx, q.fy, q.x0, q.y0, q.w, q.h, q.alpha, q.kind, q.texture, q.tinted, q.top, q.bottom) })),
            "n" to draws.size, "textures" to lsp.panes.map { it.texture }.filter { it.isNotEmpty() }.distinct(), "picks" to picks)
    }

    @Test fun cutscene() = Golden.check("cutscene") { id ->
        val scenes = SceneData.listScenes(game)
        if (id == "list") return@check jo("n" to scenes.size, "order" to sha256Hex(Json.stringify(scenes.map { listOf(it.path, it.group, it.name) })))
        val sc = scenes.first { it.path == id }
        val X = try { SceneData.open(game, sc) } catch (e: IllegalArgumentException) { return@check jo("error" to "no sdl") }
        val frames = ArrayList<Any?>()
        for (f in doubleArrayOf(0.0, 30.5, 90.0, (X.total - 1).toDouble())) {
            val st = SceneData.frame(X, f)
            val af = X.actors.mapIndexed { i, A ->
                val a = st.actors[i]
                if (!a.visible) listOf(false)
                else listOf(true, a.motionPath, a.motionNo, A.off, sha256Hex(Json.stringify(A.pos.map { Golden.sha(it) })), sha256Hex(Json.stringify(A.nrm.map { Golden.sha(it) })))
            }
            val cam = st.camera?.let { listOf(st.cut, it.eye, it.target, it.quat, it.fov) }
            frames.add(listOf(f, af, cam, st.lighting, st.caption))
        }
        jo("total" to X.total, "cuts" to X.cuts.size, "cam" to X.camObj?.name,
            "actors" to X.actors.map { A -> listOf(A.obj.name, A.path, A.rmd, A.type, A.id, A.textures.map { (nm, t) -> listOf(nm, t.full, t.pool) }) },
            "lights" to listOf(X.keyLight?.name, X.backLight?.name, X.ambientLight?.name), "caption" to X.caption?.name, "frames" to frames)
    }

}
