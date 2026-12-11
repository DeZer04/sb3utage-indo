package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class RmdTest {
    private val arcs = HashMap<String, Arc>()

    @Test fun models() = Golden.check("rmd") { id ->
        val (p, name) = id.split('|')
        val m = arcs.getOrPut(p) { Arc.parse(Golden.read(p)) }.get(name, ArcTypes.RMD)!!
        try {
            val r = Rmd.parse(m.data); val w = r.wrapper
            val sample = { map: Int, coord: Int -> doubleArrayOf(((map * 37 + coord * 11) % 100) / 100.0, 0.5, 0.25, 0.75) }
            jo(
                "wrapper" to listOf(w.version, w.texCount, w.joints, w.nodes, w.texTable, w.texPaths, w.bres, w.bresSize,
                    w.records.map { listOf(it.joint, it.parent, it.sym, it.index, it.node, it.mtx, it.offset, Golden.sha(it.local)) }),
                "bones" to r.bones.map { listOf(it.name, it.off, it.index, it.mtx, it.flags, it.scale, it.rot, it.trans, Golden.sha(it.bind), it.parent) },
                "mtxToBone" to Golden.sha(LE.u32(r.mtxToBone)),
                "blends" to r.blends.map { (k, ws) -> listOf(k, ws.map { listOf(it.first, it.second) }) },
                "materials" to r.materials.map { x ->
                    listOf(x.name, x.index, x.xlu, x.cull, x.layers, x.gx, x.gx?.let { sha256Hex(Gx.tevFragment(it)) },
                        x.gx?.let { g -> try { Gx.evalTev(g, sample).toList() } catch (e: Exception) { "error" } })
                },
                "objects" to r.objects.map { o ->
                    val g = o.geometry
                    listOf(o.name, o.index, o.single, o.tris, Golden.sha(g.pos), Golden.sha(g.nrm), Golden.sha(g.uv), Golden.sha(g.uv1), Golden.sha(g.col),
                        Golden.sha(LE.u16(g.skinI)), Golden.sha(g.skinW), Golden.sha(LE.u32(g.index)), Golden.sha(LE.u32(g.uvi)))
                },
                "draws" to r.draws.map { listOf(it.mat, it.obj, it.bone, it.prio, it.xlu) },
                "textures" to r.textures, "numViewMtx" to r.numViewMtx,
                "setTexSame" to (Golden.sha(Rmd.setTexPaths(m.data, w.texPaths)) == Golden.sha(m.data)),
                "setTexMoved" to Golden.sha(Rmd.setTexPaths(m.data, w.texPaths.map { it + "_x" })),
            )
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }
}
