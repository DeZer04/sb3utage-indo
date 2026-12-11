package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class LmtTest {
    private val posers = HashMap<String, Poser>()
    private fun poser(pl: String) = posers.getOrPut(pl) {
        val m = Arc.parse(Golden.read("nativeWii/rom/player/$pl/${pl}_model.arc")).members.first { it.type == ArcTypes.RMD }
        Poser(Rmd.parse(m.data))
    }
    private fun flat(ms: List<DoubleArray>) = Golden.sha(ms.flatMap { it.toList() }.toDoubleArray())

    @Test fun motions() = Golden.check("lmt") { id ->
        val parts = id.split('|')
        if (parts[1] == "rest") {
            val p = poser(parts[0])
            return@check jo("bind" to flat(p.bind), "restQ" to flat(p.restQ), "localBind" to flat(p.localBind))
        }
        val (path, name, what) = parts
        val pl = path.split('/')[3]
        val m = Arc.parse(Golden.read(path)).get(name, ArcTypes.LMT)!!
        val list = Lmt.listMotions(m.data)
        val base = name.substringAfterLast('\\')
        if (what == "list") return@check jo("list" to list.map { listOf(it.index, it.off, it.tracks, it.frames, it.loop) },
            "set" to Lmt.motionSetLabel(base), "labels" to list.map { Lmt.motionLabel(base, pl, it) })
        val k = list.indexOfFirst { it.index == what.toInt() }
        val ref = list[k]
        val mo = Lmt.readMotion(m.data, ref)
        val tracks = mo.tracks.map { t ->
            listOf(t.joint, t.jtype, t.usage, t.type, t.weight, t.size, t.off, t.ref, t.ext,
                sha256Hex(Json.stringify(t.keys.map { listOf(it.frame, it.v) })))
        }
        val frames = doubleArrayOf(0.0, 1.5, ref.frames / 2.0, ref.frames + 3.0)
        val poses = frames.map { fr -> flat(poser(pl).pose(mo, fr, root = k % 2 == 1)) }
        jo("index" to mo.index, "frames" to mo.frames, "loop" to mo.loop, "tracks" to tracks, "poses" to poses)
    }
}
