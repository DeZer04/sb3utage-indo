package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class TexTest {
    private val arcs = HashMap<String, Arc>()
    private fun arc(p: String) = arcs.getOrPut(p) { Arc.parse(Golden.read(p)) }
    private fun heavy(p: String): Int = when {
        p.contains("/pl008/") -> 4
        p.endsWith("pl000_model.arc") -> 2
        p.endsWith("battle.arc") -> 6
        p.endsWith("enemy/m001.arc") -> 3
        p.contains("evs015_018_01") -> 3
        p.endsWith("battleQuest.arc") -> 12
        else -> 4
    }
    private val seen = HashMap<String, Int>()

    @Test fun textures() = Golden.check("tex") { id ->
        val (p, name) = id.split('|')
        val a = arc(p)
        val m = a.get(name, ArcTypes.TEX)!!
        val k = seen.getOrDefault(p, 0); seen[p] = k + 1
        val d = m.data; val t = Tex.parse(d); val pd = a.get(name, ArcTypes.PLT)?.data
        val out = jo("fmt" to t.fmt, "width" to t.width, "height" to t.height, "mips" to t.mips,
            "levels" to t.levels.map { listOf(it.w, it.h, it.off, it.size) }, "tex0" to t.tex0, "flags" to t.flags, "name" to t.name,
            "minLod" to t.minLod, "maxLod" to t.maxLod, "rgba" to t.levels.indices.map { Golden.sha(Tex.rgba(d, pd, it).rgba) })
        val last = t.levels[t.mips - 1]
        val data = d.copyOfRange(t.levels[0].off, last.off + last.size)
        val again = Tex.build(t.name, t.fmt, t.width, t.height, t.mips, data, t.flags, t.minLod, d.size)
        out["rebuild"] = Golden.sha(again); out["rebuildSame"] = out["rebuild"] == Golden.sha(d)
        if (k < heavy(p)) {
            val r0 = Tex.rgba(d, pd, 0); val rgba = r0.rgba; val w = r0.w; val h = r0.h
            out["cmpr"] = Golden.sha(Tex.encodeCMPR(rgba, w, h))
            out["enc"] = (0..6).map { Golden.sha(Tex.encodeLevel(rgba, w, h, it)) }
            out["down"] = Golden.sha(Tex.downsample(rgba, w, h))
            if (w >= 8 && h >= 8) {
                out["retex"] = Golden.sha(Tex.retexture(d, rgba, w, h))
                out["retexHalf"] = Golden.sha(Tex.retexture(d, Tex.downsample(rgba, w, h), w shr 1, h shr 1))
            }
            out["mips"] = Golden.sha(Tex.encodeMips(rgba, w, h, 14, 3))
            if (pd != null && Fmt.isPalette(t.fmt)) {
                val pl = Tex.parsePlt(pd); val pi = Tex.paletteImage(pd)
                out["plt"] = jo("fmt" to pl.fmt, "count" to pl.count, "dataOff" to pl.dataOff, "entries" to Golden.sha(LE.u16(pl.entries)))
                out["keep"] = Golden.sha(Tex.retextureKeep(d, rgba, w, h, pd))
                val r = Tex.retexturePalette(d, pd, rgba, w, h)
                out["repal"] = listOf(Golden.sha(r.tex), Golden.sha(r.plt))
                out["median"] = Golden.sha(Tex.medianCut(rgba, 16))
                out["recol"] = Golden.sha(Tex.recolourPalette(pd) { im, n, _ ->
                    val o = im.copyOf()
                    var i = 0
                    while (i < n) { o[i * 4] = im[i * 4 + 1]; o[i * 4 + 1] = im[i * 4 + 2]; o[i * 4 + 2] = im[i * 4]; i += 2 }
                    o
                })
                val entries = IntArray(pl.count) { Tex.paletteEntry(pi.rgba.u8(it * 4), pi.rgba.u8(it * 4 + 1), pi.rgba.u8(it * 4 + 2), 255 - pi.rgba.u8(it * 4 + 3), pl.fmt) }
                out["entries"] = entries.toList()
                out["withEntries"] = Golden.sha(Tex.withPaletteEntries(pd, entries))
                out["entries"] = Golden.sha(LE.u16(entries))
            }
        }
        out
    }
}
