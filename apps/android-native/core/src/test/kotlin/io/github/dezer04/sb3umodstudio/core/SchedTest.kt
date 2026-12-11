package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class SchedTest {
    private var cached: Pair<String, Arc>? = null
    private fun arc(p: String): Arc = cached?.takeIf { it.first == p }?.second ?: Arc.parse(Golden.read(p)).also { cached = p to it }

    @Test fun xfs() = Golden.check("xfs") { id ->
        val (p, name, type) = id.split('|')
        val d = arc(p).get(name, type.toLong().toInt())!!.data
        try {
            val r = Xfs.parse(d); val sch = Xfs.schema(d)
            val out = jo("version" to sch.version, "dataAt" to sch.dataAt,
                "classes" to sch.classes.map { c -> listOf(c.hash, c.props.map { listOf(it.name, it.type, it.attr, it.size) }) },
                "tree" to sha256Hex(Json.stringify(r.root)), "objects" to Xfs.objects(r.root).map { listOf(it.cls, it.id) })
            val tree = Json.stringify(r.root)
            if (tree.length < 4000 && Golden.cases("xfs").first { it.id == id }.json.isNotEmpty()) out["treeJson"] = r.root
            out
        } catch (e: IllegalArgumentException) {
            val loose = try { val r = Xfs.parse(d, strict = false); jo("warnings" to r.warnings, "tree" to sha256Hex(Json.stringify(r.root))) }
                catch (e2: IllegalArgumentException) { jo("error" to e2.message) }
            jo("error" to e.message, "loose" to loose)
        }
    }

    private fun ldsJson(L: LdsFile) = L.objects.map { o ->
        listOf(o.name, o.hash, o.kind, o.props.map { (k, p) -> listOf(k, p.type, p.keys.map { listOf(it.frame, it.interp, it.value) }) })
    }

    @Test fun lds() = Golden.check("lds") { id ->
        val (p, name) = id.split('|')
        val d = arc(p).get(name, Lds.TYPE)!!.data
        try {
            val L = Lds.parse(d)
            val out = jo("objects" to sha256Hex(Json.stringify(ldsJson(L))), "names" to L.objects.map { it.name },
                "light" to L.first("scr_InfiniteLight", "mDir"), "fog" to L.first("obj_keyLight", "mColor"))
            if (Golden.cases("lds").first { it.id == id }.json.contains("\"json\":")) out["json"] = ldsJson(L)
            out
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }

    @Test fun mcl() = Golden.check("mcl") { id ->
        val (p, name) = id.split('|')
        val d = arc(p).get(name, Mcl.TYPE)!!.data
        try {
            Mcl.parse(d).map { c ->
                listOf(c.frames, c.aspect, Golden.sha(c.eye), Golden.sha(c.target), Golden.sha(c.quat), Golden.sha(c.fov),
                    listOf(0.0, 0.5, c.frames / 3.0, c.frames - 1.25, c.frames + 2.0).map { f -> val a = Mcl.cameraAt(c, f); listOf(a.eye, a.target, a.quat, a.fov) })
            }
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }

    @Test fun captions() = Golden.check("captions") { id ->
        val p = id.substringBefore('|')
        val a = arc(p)
        val S = Captions.parseMsg(a.get(Captions.CAP, Captions.MSG_T)!!.data)
        val F = a.get(Captions.CAP, Captions.FNT_T)?.let { Captions.parseFnt(it.data) }
        jo("strings" to S.map { s -> s?.let { sha256Hex(Json.stringify(it)) } },
            "font" to F?.let { f -> listOf(f.height, sha256Hex(Json.stringify(f.glyphs.map { jo("page" to it.page, "x" to it.x, "y" to it.y, "w" to it.w) }))) })
    }

    @Test fun lsp() = Golden.check("lsp") { id ->
        val (p, name) = id.split('|')
        val d = arc(p).get(name, Lsp.TYPE)!!.data
        try {
            val L = Lsp.parse(d); val cache = HashMap<Int, DoubleArray>()
            jo("version" to L.version, "anims" to L.anims,
                "panes" to L.panes.map { q -> listOf(q.index, q.pos, q.rot, q.scale, q.visible, q.parent, q.id, q.kind, q.flags, q.rect, q.uv, q.colors, q.name, q.texture) },
                "mats" to Golden.sha(L.panes.indices.flatMap { Lsp.paneMatrix(L.panes, it, cache).toList() }.toDoubleArray()),
                "shown" to L.panes.indices.map { Lsp.paneShown(L.panes, it) })
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }
}
