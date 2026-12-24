package io.github.dezer04.sb3umodstudio.core

import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** "Ringankan" and the indexed meshes under it against the web's (golden "light"); the simplifier is the app's own C++ source built for the PC. */
class LightTest {
    @Before fun library() {
        val dll = File(System.getProperty("sb3u.meshdll") ?: "-")
        assumeTrue("no simplifier for the PC (disc/src/test/host/build_mesh_dll.sh)", dll.isFile)
        Simplifier.loader = { System.load(dll.absolutePath) }
    }
    private fun u32(a: IntArray) = Golden.sha(LE.u32(a))

    @Test fun matchesWeb() = Golden.check("light") { id ->
        if (id == "edit") return@check edit()
        val (p, name) = id.split('|')
        val m = Arc.parse(Golden.read(p)).get(name, ArcTypes.RMD)!!
        try {
            val L = Lighten(m.data); val all = L.meshes.indices.toList(); val w = ObjMesh.weld(L.E, L.meshes)
            val out = jo("tris" to L.triangles(), "drawn" to L.drawn, "corners" to Lighten.cornersOf(L.doc), "weld" to listOf(w.n, Golden.sha(w.pos), w.of.map { u32(it) }),
                "meshes" to L.meshes.map { q ->
                    val g = ObjMesh.geometryOf(L.E, q)
                    listOf(q.name, q.nv, u32(q.index), u32(q.mtx), q.attrs, Golden.sha(g.pos), Golden.sha(g.nrm), Golden.sha(g.uv), Golden.sha(g.uv1), Golden.sha(g.col), u32(g.skinI), Golden.sha(g.skinW))
                },
                "set" to L.set(all).let { t -> listOf(Golden.sha(t.pos), Golden.sha(t.attr), Golden.sha(t.lock), u32(t.index), t.weights) })
            val same = L.bytes(L.plan(all, 1.0)); out["same"] = listOf(same.size, L.corners, Golden.sha(same))
            out["plans"] = listOf(all to 0.6, all to 0.25, all to 0.05, listOf(0) to 0.4).map { (ks, keep) ->
                val pl = L.plan(ks, keep); val b = L.bytes(pl, if (all.size > 2) listOf(1) else emptyList())
                listOf(keep, pl.map { (k, ix) -> listOf(k, ix.size / 3, u32(ix)) }, b.size, L.corners, Golden.sha(b))
            }
            val fit = L.fitBelow(all, JsMath.round(same.size * 0.7))
            out["fit"] = fit?.let { listOf(it.keep, it.bytes.size, Golden.sha(it.bytes)) }
            out["heavy"] = Lighten.heavyFrom(m.data.size)
            out
        } catch (e: IllegalArgumentException) { jo("error" to e.message) }
    }
    private fun edit(): Any? {
        val m = Arc.parse(Golden.read("nativeWii/rom/player/pl008/pl008_model_2p.arc")).members.first { it.type == ArcTypes.RMD }
        val doc = Mdl0Docs.readModel(m.data); val E = MeshEdit(doc); var moved = 0
        doc.objects.forEachIndexed { k, _ ->
            val q = E.mesh(k)
            if (!q.multi && k > 2) return@forEachIndexed
            E.model(q)
            val ids = q.mtx.distinct()
            for (v in 0 until q.nv step 7) {
                val P = q.P!!
                E.move(q, v, doubleArrayOf(P[3 * v] + 1.5, P[3 * v + 1].toDouble() * (if (k != 0) 1 else 400), P[3 * v + 2] - 0.25), if (v % 14 != 0) null else doubleArrayOf(0.0, 1.0, 0.0))
                if (q.multi) E.setMatrix(q, v, ids[(v / 7) % ids.size])
                moved++
            }
        }
        E.finish()
        val b = Mdl0Docs.writeModel(doc)
        return jo("moved" to moved, "len" to b.size, "sha" to Golden.sha(b))
    }
}
