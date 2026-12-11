package io.github.dezer04.sb3umodstudio.core

import org.junit.Test

class PaintTest {
    private val params = listOf(RecolourParams(hue = 120.0, sat = 1.2, v = 0.9), RecolourParams(colorize = true, colorHue = 200.0, sat = 1.0),
        RecolourParams(hue = -45.0, sat = 0.5, v = 1.3))
    private val models = HashMap<String, Triple<Arc, RmdModel, Rgba>>()

    @Test fun paint() = Golden.check("paint") { id ->
        val parts = id.split('|')
        if (parts[0] == "plt") {
            val q = Arc.parse(Golden.read("nativeWii/rom/battleQuest.arc"))
            val plt = q.get(parts[1], ArcTypes.PLT)!!
            return@check params.map { pr -> Golden.sha(Tex.recolourPalette(plt.data) { im, _, _ -> Paint.recolour(im, null, pr) }) }
        }
        val (p, objName) = parts
        val (_, model, r) = models.getOrPut(p) {
            val a = Arc.parse(Golden.read(p))
            Triple(a, Rmd.parse(a.members.first { it.type == ArcTypes.RMD }.data), Tex.rgba(a.members.first { it.type == ArcTypes.TEX }.data))
        }
        val k = model.objects.filter { it.geometry.uv != null }.indexOfFirst { it.name == objName }
        val g = model.objects.first { it.name == objName }.geometry
        val ids = Paint.uvIslands(g.index, g.uvi); val tris = Paint.uvTris(g)
        val mask = Paint.rasterUV(ByteArray(r.w * r.h), r.w, r.h, tris); val dil = Paint.dilate(mask, r.w, r.h, 2)
        val some = LinkedHashSet<Int>().also { s -> ids.forEach { s.add(it) } }.take(2).toSet()
        val part = Paint.rasterUV(ByteArray(r.w * r.h), r.w, r.h, Paint.uvTris(g, ids, some))
        val out = jo("ids" to Golden.sha(LE.u32(ids)), "tris" to Golden.sha(tris), "mask" to Golden.sha(mask), "dil" to Golden.sha(dil), "part" to Golden.sha(part),
            "islands" to ids.toSet().size)
        if (model.objects.indexOfFirst { it.name == objName } < 3) {
            val c = ((r.h / 2) * r.w + r.w / 2) * 4
            val col = intArrayOf(r.rgba.u8(c), r.rgba.u8(c + 1), r.rgba.u8(c + 2))
            out["colour"] = Golden.sha(Paint.colourMask(r.rgba, r.w, r.h, col, 18.0, dil))
            out["colourAll"] = Golden.sha(Paint.colourMask(r.rgba, r.w, r.h, intArrayOf(128, 128, 128), 30.0))
            val half = ByteArray(dil.size) { if (dil[it].toInt() != 0) 128.toByte() else 0 }
            out["recol"] = params.map { q -> listOf(Golden.sha(Paint.recolour(r.rgba, dil, q)), Golden.sha(Paint.recolour(r.rgba, half, q)), Golden.sha(Paint.recolour(r.rgba, null, q))) }
        }
        check(k >= 0)
        out
    }
}
