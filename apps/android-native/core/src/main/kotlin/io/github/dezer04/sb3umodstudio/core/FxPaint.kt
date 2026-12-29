// A still picture of an effect (EFL): every layer's atlas cell in its own colours, at its place, seen from the front (port of
// fxpaint.js). An approximation for choosing and recolouring (no movement, no 3D models), not the game's own drawing. This
// side works out what is drawn where; the app puts the pieces on a bitmap (fx/FxCanvas.kt).
package io.github.dezer04.sb3umodstudio.core

/** an atlas cell with a colour multiplied in, RGBA; w, h: of these pixels, cellW, cellH: of the cell. held: the app's bitmap of it */
class FxSprite(val rgba: ByteArray, val w: Int, val h: Int, val cellW: Int, val cellH: Int) { @Volatile var held: Any? = null }
/** one piece: a sprite, or a round glow (r, g, b, a) when it is null. x, y: the middle in the picture, angle: radians, over: covers instead of adding light */
class FxPiece(val sprite: FxSprite?, val glow: DoubleArray?, val x: Double, val y: Double, val w: Double, val h: Double, val angle: Double, val alpha: Double, val over: Boolean)
/** the layers people think in: elements of the same kind, picture and colours together */
class FxLayer(val type: Int, val tex: String?, val model: String?, val rgba: IntArray, val sub: Boolean, val off: Boolean) { val els = LinkedHashSet<Int>() }

/** arcs: the ARCs to look in, first the character's own, then the shared one. One thread at a time. */
class FxPainter(var arcs: List<Arc> = emptyList()) {
    private class Pic(val of: ByteArray, val rgba: ByteArray?, val w: Int, val h: Int)
    // both keep what was used last: a phone has no room for every texture of a character at once
    private val tex = LinkedHashMap<String, Pic>(16, 0.75f, true); private var texBytes = 0L
    private val sprites = LinkedHashMap<String, FxSprite>(64, 0.75f, true); private var spriteBytes = 0L
    private val atlas = HashMap<String, Pair<ByteArray, List<List<IntArray>>>>()

    private fun find(name: String, type: Int): Pair<Member, Arc>? { for (a in arcs) a.get(name, type)?.let { return it to a }; return null }
    private fun texture(name: String?): Pic? {
        val (m, a) = name?.let { find(it, ArcTypes.TEX) } ?: return null
        val data = m.data
        tex[name]?.let { if (it.of === data) return it }
        val t = try { Tex.rgba(data, a.get(name, ArcTypes.PLT)?.data).let { Pic(data, it.rgba, it.w, it.h) } } catch (e: Exception) { Pic(data, null, 0, 0) }
        tex.put(name, t)?.let { texBytes -= it.rgba?.size ?: 0 }; texBytes += t.rgba?.size ?: 0
        val i = tex.entries.iterator()
        while (texBytes > TEX_ROOM && tex.size > 1) { val e = i.next(); texBytes -= e.value.rgba?.size ?: 0; i.remove() }
        val j = sprites.entries.iterator()
        while (j.hasNext()) { val e = j.next(); if (e.key.startsWith("$name|")) { spriteBytes -= e.value.rgba.size; j.remove() } }
        return t
    }
    private fun cell(name: String?, c: IntArray?): IntArray? {
        val (m, _) = name?.let { find(it, ArcTypes.EAN) } ?: return null
        if (c == null) return null
        val d = m.data
        val t = atlas[name]?.takeIf { it.first === d } ?: (d to try { Fx.readAtlas(d) } catch (e: Exception) { emptyList() }).also { atlas[name] = it }
        val g = t.second.getOrNull(c[0]) ?: return null
        return g.getOrNull(minOf(g.size - 1, c[1] + (c[2] shr 1)))
    }
    private fun sprite(e: EflElement, col: DoubleArray): FxSprite? {
        val t = texture(e.tex); val px = t?.rgba ?: return null
        val (x, y, w, h) = cell(e.ean, e.cell) ?: intArrayOf(0, 0, t.w, t.h)
        if (w == 0 || h == 0 || x + w > t.w || y + h > t.h) return null
        val key = "${e.tex}|$x,$y,$w,$h|${col.joinToString(",") { (it.toInt() shr 2).toString() }}|${e.sub}"
        sprites[key]?.let { return it }
        val step = maxOf(1, (maxOf(w, h) + 95) / 96); val W = maxOf(1, w / step); val H = maxOf(1, h / step)
        val o = ByteArray(W * H * 4)
        for (j in 0 until H) for (i in 0 until W) {
            val s = ((y + j * step) * t.w + x + i * step) * 4; val q = (j * W + i) * 4
            if (e.sub) o[q + 3] = clamp(maxOf(px.u8(s) * col[0], px.u8(s + 1) * col[1], px.u8(s + 2) * col[2]) / 255)      // shown as black by the amount it takes away
            else for (k in 0..3) o[q + k] = clamp(px.u8(s + k) * col[k] / 255)
        }
        val out = FxSprite(o, W, H, w, h)
        sprites[key] = out; spriteBytes += o.size
        val i = sprites.entries.iterator()
        while (spriteBytes > SPRITE_ROOM) { spriteBytes -= i.next().value.rgba.size; i.remove() }
        return out
    }
    /** a value put into ImageData: the nearest, a half to the even one */
    private fun clamp(v: Double) = Math.rint(v).toInt().coerceIn(0, 255).toByte()

    private class Item(val e: EflElement, val col: DoubleArray, var x: Double, var y: Double) { var a = 0.0; var w = Double.NaN; var h = Double.NaN; var sp: FxSprite? = null; var glow = false; var weak = 1.0 }
    /** what a picture of W x H shows, in drawing order. mask: only the element groups of one call */
    fun pieces(d: ByteArray, W: Int, H: Int, mask: Long = FxEdit.ALL): List<FxPiece> {
        val E = try { Fx.readEfl(d) } catch (e: IllegalArgumentException) { return emptyList() }
        val items = ArrayList<Item>()
        for (e in E.els) {
            if (e.mask and mask == 0L) continue
            val b = e.body; val it = Item(e, average(d, e), e.pos(0).toDouble(), e.pos(1).toDouble())
            val size = Math.abs(e.size.toDouble()).let { v -> if (v == 0.0 || v.isNaN()) 1.0 else v }
            if (e.textured) {
                it.sp = sprite(e, it.col)
                val s = minOf(40.0, size) + Math.abs(d.f32(b + 0x24).toDouble()) / 2
                it.sp?.let { sp -> it.w = sp.cellW * s; it.h = sp.cellH * s }
                if (e.type == 1 && d.u8(b + 0x130) == 4 && e.bodySize >= 0x1B4) {
                    val len = Math.abs(d.f32(b + 0x1A8).toDouble()); val wide = Math.abs(d.f32(b + 0x140).toDouble())
                    it.a = -d.f32(b + 0x180).toDouble(); it.h = if (len == 0.0 || len.isNaN()) 60.0 else len; it.w = minOf(it.h, if (wide == 0.0 || wide.isNaN()) it.h / 8 else wide)
                    it.x += StrictMath.sin(it.a) * it.h / 2; it.y += StrictMath.cos(it.a) * it.h / 2
                }
                if (e.type == 2) it.h *= 0.4
            } else {
                val r = if (e.type == 10) minOf(400.0, d.f32(b + 0x50).toDouble()) * 0.4 else 70 * minOf(6.0, size)
                it.glow = true; it.w = r * 2; it.h = it.w; if (e.type != 5 && e.type != 8 && e.type != 14) it.weak = 0.35
            }
            if (!(it.x.isFinite() && it.y.isFinite() && it.w.isFinite() && it.h.isFinite() && it.a.isFinite()) || it.w == 0.0 || it.h == 0.0) continue
            items.add(it)
        }
        if (items.isEmpty()) return emptyList()
        // the picture's frame: where most of the layers are (a few giants would shrink the rest to dots)
        fun extent(get: (Item) -> Double, half: (Item) -> Double): Pair<Double, Double> {
            val lo = items.map { get(it) - half(it) / 2 }.sorted(); val hi = items.map { get(it) + half(it) / 2 }.sorted()
            return lo[(lo.size * 0.12).toInt()] to hi[minOf(hi.size - 1, (hi.size * 0.88).toInt())]
        }
        val (x0, x1) = extent({ it.x }, { minOf(it.w, 500.0) }); val (y0, y1) = extent({ it.y }, { minOf(it.h, 500.0) })
        val z = minOf(W / maxOf(30.0, x1 - x0), H / maxOf(30.0, y1 - y0)) * 0.86; val cx = (x0 + x1) / 2; val cy = (y0 + y1) / 2
        fun rank(i: Item) = if (i.e.sub) 0 else if (i.e.blend == 1) 1 else 2
        items.sortWith { p, q -> if (rank(p) != rank(q)) rank(p) - rank(q) else (q.w * q.h).compareTo(p.w * p.h) }
        val many = maxOf(0.12, minOf(1.0, 14.0 / items.size))
        return items.mapNotNull { i ->
            if (i.sp == null && !i.glow) null
            else FxPiece(i.sp, if (i.sp == null) i.col else null, W / 2.0 + (i.x - cx) * z, H / 2.0 - (i.y - cy) * z, maxOf(2.0, i.w * z), maxOf(2.0, i.h * z), i.a, many * i.weak, i.e.sub || i.e.blend == 1)
        }
    }

    companion object {
        private const val TEX_ROOM = 24L shl 20
        private const val SPRITE_ROOM = 16L shl 20
        private fun average(d: ByteArray, e: EflElement): DoubleArray { val o = e.colours; return DoubleArray(4) { (d.u8(o[0] + it) + d.u8(o[1] + it)) / 2.0 } }

        fun layersOf(d: ByteArray): List<FxLayer> {
            val by = LinkedHashMap<String, FxLayer>()
            for (e in Fx.readEfl(d).els) {
                val c = FxEdit.colourAt(d, e.colours[0])
                val key = listOf(e.type, e.tex ?: e.model, e.cell?.let { "${it[0]}.${it[1]}" } ?: "", c.joinToString(","), e.sub, e.mask != 0L).joinToString("|")
                by.getOrPut(key) { FxLayer(e.type, e.tex, e.model, c, e.sub, e.mask == 0L) }.els.add(e.k)
            }
            return by.values.sortedByDescending { it.els.size }
        }
        /** the colours that stand for an effect: the strongest few of its layers */
        fun mainColours(d: ByteArray, n: Int = 4): List<IntArray> {
            val w = LinkedHashMap<List<Int>, Double>()
            for (e in Fx.readEfl(d).els) {
                if (e.mask == 0L || e.sub) continue
                val c = average(d, e); val hi = maxOf(c[0], c[1], c[2]); val lo = minOf(c[0], c[1], c[2])
                val k = List(3) { minOf(255, JsMath.roundI(c[it] / 32) * 32) }
                w[k] = (w[k] ?: 0.0) + ((hi - lo) / 255 * 3 + hi / 510)
            }
            return w.entries.sortedByDescending { it.value }.take(n).map { it.key.toIntArray() }
        }
    }
}
