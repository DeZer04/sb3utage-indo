// Texture editing helpers (port of paint.js): HSV recolour of a region, region masks from the model (UV islands,
// whole materials, similar colours). PNG in/out is the app's (Android Bitmap).
package io.github.dezer04.sb3umodstudio.core

class RecolourParams(val hue: Double = 0.0, val sat: Double = 1.0, val v: Double = 1.0, val colorize: Boolean = false, val colorHue: Double = 0.0)

object Paint {
    fun rgb2hsv(r: Int, g: Int, b: Int): DoubleArray {
        val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = (mx - mn).toDouble()
        var h = 0.0
        if (d != 0.0) {
            h = if (mx == r) ((g - b) / d) % 6 else if (mx == g) (b - r) / d + 2 else (r - g) / d + 4
            h *= 60; if (h < 0) h += 360
        }
        return doubleArrayOf(h, if (mx != 0) d / mx else 0.0, mx / 255.0)
    }

    fun hsv2rgb(h0: Double, s: Double, v: Double): IntArray {
        val h = ((h0 % 360) + 360) % 360
        val c = v * s; val x = c * (1 - Math.abs(((h / 60) % 2) - 1)); val m = v - c
        val r: Double; val g: Double; val b: Double
        when {
            h < 60 -> { r = c; g = x; b = 0.0 }
            h < 120 -> { r = x; g = c; b = 0.0 }
            h < 180 -> { r = 0.0; g = c; b = x }
            h < 240 -> { r = 0.0; g = x; b = c }
            h < 300 -> { r = x; g = 0.0; b = c }
            else -> { r = c; g = 0.0; b = x }
        }
        return intArrayOf(JsMath.roundI((r + m) * 255), JsMath.roundI((g + m) * 255), JsMath.roundI((b + m) * 255))
    }

    /** recolour `src` (RGBA) into a new array where `mask` (w*h, 0..255 = blend; null = everywhere) is set; alpha kept */
    fun recolour(src: ByteArray, mask: ByteArray?, p: RecolourParams): ByteArray {
        val out = src.copyOf()
        val n = src.size shr 2
        for (i in 0 until n) {
            val mk = if (mask != null) mask[i].toInt() and 0xFF else 255
            if (mk == 0) continue
            val o = i * 4
            val hsv = rgb2hsv(src.u8(o), src.u8(o + 1), src.u8(o + 2))
            val h = if (p.colorize) p.colorHue else hsv[0] + p.hue
            val s = if (p.colorize) minOf(1.0, p.sat / 2) else minOf(1.0, hsv[1] * p.sat)
            val v = minOf(1.0, hsv[2] * p.v)
            val (r, g, b) = hsv2rgb(h, s, v)
            if (mk == 255) { out[o] = r.toByte(); out[o + 1] = g.toByte(); out[o + 2] = b.toByte() }
            else {
                val t = mk / 255.0
                out[o] = toUint8(src.u8(o) + (r - src.u8(o)) * t); out[o + 1] = toUint8(src.u8(o + 1) + (g - src.u8(o + 1)) * t)
                out[o + 2] = toUint8(src.u8(o + 2) + (b - src.u8(o + 2)) * t)
            }
        }
        return out
    }
    /** a store into a JS Uint8Array: truncate, modulo 256 */
    fun toUint8(v: Double): Byte = if (v.isNaN() || v.isInfinite()) 0 else (if (v < 0) Math.ceil(v) else Math.floor(v)).toLong().toByte()

    /** fill triangles (UV, any range: wrapped like GX repeat) into a w*h mask; tris = u,v x3 per triangle */
    fun rasterUV(mask: ByteArray, w: Int, h: Int, tris: FloatArray): ByteArray {
        var t = 0
        while (t + 6 <= tris.size) {
            val x0 = tris[t] * w.toDouble(); val y0 = tris[t + 1] * h.toDouble(); val x1 = tris[t + 2] * w.toDouble(); val y1 = tris[t + 3] * h.toDouble()
            val x2 = tris[t + 4] * w.toDouble(); val y2 = tris[t + 5] * h.toDouble()
            t += 6
            val minX = Math.floor(minOf(x0, x1, x2)); val maxX = Math.ceil(maxOf(x0, x1, x2))
            val minY = Math.floor(minOf(y0, y1, y2)); val maxY = Math.ceil(maxOf(y0, y1, y2))
            if (maxX - minX > 4 * w || maxY - minY > 4 * h) continue
            val area = (x1 - x0) * (y2 - y0) - (x2 - x0) * (y1 - y0)
            if (Math.abs(area) < 1e-9) continue
            var y = minY
            while (y <= maxY) {
                var x = minX
                while (x <= maxX) {
                    val px = x + 0.5; val py = y + 0.5
                    val a = ((x1 - px) * (y2 - py) - (x2 - px) * (y1 - py)) / area
                    val b = ((x2 - px) * (y0 - py) - (x0 - px) * (y2 - py)) / area
                    val c = 1 - a - b
                    if (!(a < -0.02 || b < -0.02 || c < -0.02)) {
                        val wx = (((x % w) + w) % w).toInt(); val wy = (((y % h) + h) % h).toInt()
                        mask[wy * w + wx] = 0xFF.toByte()
                    }
                    x++
                }
                y++
            }
        }
        return mask
    }

    /** grow the set pixels by r (CMPR works on 4x4 blocks and filtering reads neighbours) */
    fun dilate(mask: ByteArray, w: Int, h: Int, r: Int = 2): ByteArray {
        var cur = mask
        for (k in 0 until r) {
            val nx = cur.copyOf()
            for (y in 0 until h) for (x in 0 until w) {
                if (cur[y * w + x].toInt() != 0) continue
                if ((x > 0 && cur[y * w + x - 1].toInt() != 0) || (x + 1 < w && cur[y * w + x + 1].toInt() != 0) ||
                    (y > 0 && cur[(y - 1) * w + x].toInt() != 0) || (y + 1 < h && cur[(y + 1) * w + x].toInt() != 0)) nx[y * w + x] = 0xFF.toByte()
            }
            cur = nx
        }
        return cur
    }

    /** UV islands of an indexed mesh: per triangle an island id (triangles sharing a UV index are connected) */
    fun uvIslands(index: IntArray, uvi: IntArray): IntArray {
        val nt = index.size / 3
        val parent = IntArray(nt) { it }
        fun find(i0: Int): Int { var i = i0; while (parent[i] != i) { parent[i] = parent[parent[i]]; i = parent[i] }; return i }
        val owner = HashMap<Int, Int>()
        for (t in 0 until nt) for (k in 0 until 3) {
            val u = uvi[index[t * 3 + k]]
            val key = if (u >= 0) u else -1 - index[t * 3 + k]
            val o = owner[key]
            if (o == null) owner[key] = t else { val a = find(o); val b = find(t); if (a != b) parent[a] = b }
        }
        return IntArray(nt) { find(it) }
    }

    /** UV triangles (u,v x3) of a geometry, optionally only the triangles whose island id is in `islands` */
    fun uvTris(geo: Geometry, ids: IntArray? = null, islands: Set<Int>? = null): FloatArray {
        val out = ArrayList<Float>()
        val uv = geo.uv ?: FloatArray(0)
        for (t in 0 until geo.index.size / 3) {
            if (islands != null && ids!![t] !in islands) continue
            for (k in 0 until 3) { val v = geo.index[t * 3 + k]; out.add(uv.getOrElse(v * 2) { Float.NaN }); out.add(uv.getOrElse(v * 2 + 1) { Float.NaN }) }
        }
        return out.toFloatArray()
    }

    /** pixels whose colour is close to (r,g,b): hue within tol degrees and similar saturation / brightness */
    fun colourMask(rgba: ByteArray, w: Int, h: Int, rgb: IntArray, tol: Double = 18.0, within: ByteArray? = null): ByteArray {
        val (h0, s0, v0) = rgb2hsv(rgb[0], rgb[1], rgb[2])
        val mask = ByteArray(w * h)
        for (i in 0 until w * h) {
            if (within != null && within[i].toInt() == 0) continue
            val o = i * 4
            val (hh, ss, vv) = rgb2hsv(rgba.u8(o), rgba.u8(o + 1), rgba.u8(o + 2))
            val dh = minOf(Math.abs(hh - h0), 360 - Math.abs(hh - h0))
            val grey = s0 < 0.12
            if (if (grey) ss < 0.18 && Math.abs(vv - v0) < tol / 100 else dh <= tol && Math.abs(ss - s0) < 0.45 && Math.abs(vv - v0) < 0.5) mask[i] = 0xFF.toByte()
        }
        return mask
    }
}
