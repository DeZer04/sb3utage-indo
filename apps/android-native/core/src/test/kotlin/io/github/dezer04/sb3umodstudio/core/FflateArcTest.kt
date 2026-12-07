package io.github.dezer04.sb3umodstudio.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FflateArcTest {
    @Test fun zlibSynthetic() = Golden.check("zlib", needFiles = false, filter = { it.id.startsWith("synth:") }) { id ->
        val (_, kind, n, lv) = id.split(':')
        val z = Fflate.zlib(Golden.synth(kind, n.toInt()), lv.toInt())
        assertArrayEquals(Golden.synth(kind, n.toInt()), Fflate.unzlib(z))
        jo("len" to z.size, "sha" to Golden.sha(z))
    }

    @Test fun zlibMembers() = Golden.check("zlib", filter = { it.id.startsWith("member:") }) { id ->
        val p = id.split(':')
        val arc = Arc.parse(Golden.read(p[1]))
        val m = arc.byKey(p[2] + ":" + p[3])!!
        val z = Fflate.zlib(m.data, p[4].toInt())
        jo("len" to z.size, "sha" to Golden.sha(z))
    }

    @Test fun zipSynthetic() = Golden.check("zlib", needFiles = false, filter = { it.id == "zip:synth" }) { _ ->
        val mtime = 1767225600000L                    // Date.UTC(2026, 0, 1)
        val synth = listOf("zero" to 0, "zero" to 1, "zero" to 100, "random" to 1000, "text" to 70000, "runs" to 200000)
        val entries = synth.map { (k, n) -> Fflate.ZipEntry("d/$k$n.bin", Golden.synth(k, n), if (n % 2 != 0) 1 else 6, mtime) } +
            Fflate.ZipEntry("stored.png", Golden.synth("random", 3000), 0, mtime)
        val tz = -420                                  // the golden was made at UTC+7 (getTimezoneOffset)
        val z = Fflate.zip(entries, java.time.ZoneOffset.ofTotalSeconds(-tz * 60))
        val back = Fflate.unzip(z)
        assertEquals(entries.map { it.name }, back.keys.toList())
        for (e in entries) assertArrayEquals(e.data, back[e.name])
        jo("len" to z.size, "sha" to Golden.sha(z), "tz" to tz)
    }

    @Test fun arcs() = Golden.check("arc") { p ->
        val raw = Golden.read(p)
        val arc = Arc.parse(raw)
        val members = arc.members.map { listOf(it.name, it.type.toLong() and 0xFFFFFFFFL, it.flags, it.size, it.raw!!.size, Golden.sha(it.data)) }
        val same = arc.build()
        for (m in arc.members) m.setData(m.data)
        val again = arc.build()
        jo("version" to arc.version, "members" to members, "rebuild" to Golden.sha(same),
            "rebuildEqual" to (Golden.sha(same) == Golden.sha(raw.copyOf(minOf(raw.size, same.size)))),
            "redeflate" to Golden.sha(again), "redeflateLen" to again.size)
    }
}
