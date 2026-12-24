// MT TEX members ("\0XET" + a one-texture BRRES with a TEX0) and GX texture formats (port of tex.js): decode every
// format the models use, encode CMPR (principal axis + least squares, 3-colour mode for cut-out alpha) and the plain
// formats, write a TEX member byte-compatible with the game's own layout, PLT palettes and their edits.
package io.github.dezer04.sb3umodstudio.core

object Fmt {
    const val I4 = 0; const val I8 = 1; const val IA4 = 2; const val IA8 = 3; const val RGB565 = 4; const val RGB5A3 = 5
    const val RGBA8 = 6; const val C4 = 8; const val C8 = 9; const val C14X2 = 10; const val CMPR = 14
    val NAME = mapOf(0 to "I4", 1 to "I8", 2 to "IA4", 3 to "IA8", 4 to "RGB565", 5 to "RGB5A3", 6 to "RGBA8", 8 to "C4", 9 to "C8", 10 to "C14X2", 14 to "CMPR")
    fun isPalette(f: Int) = f == 8 || f == 9 || f == 10
}

class TexLevel(val w: Int, val h: Int, val off: Int, val size: Int)
class TexInfo(val fmt: Int, val width: Int, val height: Int, val mips: Int, val levels: List<TexLevel>, val tex0: Int, val flags: Int,
              val name: String, val minLod: Float, val maxLod: Float)
class PltInfo(val fmt: Int, val count: Int, val dataOff: Int, val entries: IntArray, val plt0: Int)
class Rgba(val rgba: ByteArray, val w: Int, val h: Int, val tex: TexInfo? = null, val plt: PltInfo? = null)

object Tex {
    // block width, block height, bits per pixel
    private val BLOCK = mapOf(0 to intArrayOf(8, 8, 4), 1 to intArrayOf(8, 4, 8), 2 to intArrayOf(8, 4, 8), 3 to intArrayOf(4, 4, 16),
        4 to intArrayOf(4, 4, 16), 5 to intArrayOf(4, 4, 16), 6 to intArrayOf(4, 4, 32), 8 to intArrayOf(8, 8, 4), 9 to intArrayOf(8, 4, 8),
        10 to intArrayOf(4, 4, 16), 14 to intArrayOf(8, 8, 4))
    fun block(fmt: Int): IntArray = BLOCK[fmt] ?: throw IllegalArgumentException("GX format $fmt")

    fun levelSize(fmt: Int, w: Int, h: Int): Int {
        val (bw, bh, bpp) = block(fmt)
        return ((w + bw - 1) / bw) * ((h + bh - 1) / bh) * bw * bh * bpp / 8
    }

    fun isTex(d: ByteArray) = d.size > 4 && d[1].toInt() == 0x58 && d[2].toInt() == 0x45 && d[3].toInt() == 0x54

    fun parse(d: ByteArray): TexInfo {
        if (!isTex(d)) throw IllegalArgumentException("not a TEX member")
        var t = -1
        var i = 0x20
        while (i + 4 <= d.size) { if (d[i].toInt() == 0x54 && d[i + 1].toInt() == 0x45 && d[i + 2].toInt() == 0x58 && d[i + 3].toInt() == 0x30) { t = i; break }; i += 4 }
        if (t < 0) throw IllegalArgumentException("TEX0 not found")
        val dataOff = t + d.s32(t + 0x10); val width = d.be16(t + 0x1C); val height = d.be16(t + 0x1E)
        val fmt = d.s32(t + 0x20); val mips = d.s32(t + 0x24)
        if (BLOCK[fmt] == null) throw IllegalArgumentException("GX format $fmt")
        val levels = ArrayList<TexLevel>()
        var off = dataOff; var w = width; var h = height
        for (k in 0 until if (Guard.strict) minOf(mips, 32) else mips) {      // the mod check: a wrong count is a finding, not a long wait
            val size = levelSize(fmt, w, h)
            levels.add(TexLevel(w, h, off, size))
            off += size; w = maxOf(1, w shr 1); h = maxOf(1, h shr 1)
        }
        return TexInfo(fmt, width, height, mips, levels, t, d.s32(t + 0x18), d.cstr(t + d.s32(t + 0x14)), d.f32(t + 0x28), d.f32(t + 0x2C))
    }

    // -------------------------------------------------------------------------------------------- decode
    private fun x5(v: Int) = (v shl 3) or (v shr 2)
    private fun x6(v: Int) = (v shl 2) or (v shr 4)
    private fun x4(v: Int) = v * 17
    private fun x3(v: Int) = (v shl 5) or (v shl 2) or (v shr 1)
    private fun c565(v: Int, out: IntArray) { out[0] = x5(v shr 11); out[1] = x6((v shr 5) and 63); out[2] = x5(v and 31); out[3] = 255 }
    private fun c5a3(v: Int, out: IntArray) {
        if (v and 0x8000 != 0) { out[0] = x5((v shr 10) and 31); out[1] = x5((v shr 5) and 31); out[2] = x5(v and 31); out[3] = 255 }
        else { out[0] = x4((v shr 8) and 15); out[1] = x4((v shr 4) and 15); out[2] = x4(v and 15); out[3] = x3((v shr 12) and 7) }
    }
    private fun blend38(a: Int, b: Int) = (a * 3 + b * 5) shr 3       // Dolphin's CMPR interpolation

    /** one mip level -> RGBA8 (w*h*4); `pal`: palette entries (C4/C8/C14X2) with their GX palette format */
    fun decodeLevel(d: ByteArray, fmt: Int, w: Int, h: Int, off: Int, pal: IntArray? = null, palFmt: Int = 0): ByteArray {
        val out = ByteArray(w * h * 4)
        val (bw, bh, bpp) = block(fmt)
        val bx = (w + bw - 1) / bw; val by = (h + bh - 1) / bh
        var p = off
        fun put(x: Int, y: Int, r: Int, g: Int, b: Int, a: Int) {
            if (x < w && y < h) { val o = (y * w + x) * 4; out[o] = r.toByte(); out[o + 1] = g.toByte(); out[o + 2] = b.toByte(); out[o + 3] = a.toByte() }
        }
        val tmp = IntArray(4)
        val pals = Array(4) { IntArray(4) }
        for (ty in 0 until by) for (tx in 0 until bx) {
            val X = tx * bw; val Y = ty * bh
            if (fmt == 14) {
                for (s in 0 until 4) {
                    val c0 = d.be16(p); val c1 = d.be16(p + 2)
                    c565(c0, pals[0]); c565(c1, pals[1])
                    if (c0 > c1) {
                        for (k in 0 until 3) { pals[2][k] = blend38(pals[1][k], pals[0][k]); pals[3][k] = blend38(pals[0][k], pals[1][k]) }
                        pals[2][3] = 255; pals[3][3] = 255
                    } else {
                        for (k in 0 until 3) { val m = (pals[0][k] + pals[1][k]) shr 1; pals[2][k] = m; pals[3][k] = m }
                        pals[2][3] = 255; pals[3][3] = 0
                    }
                    val sx = X + (s and 1) * 4; val sy = Y + (s shr 1) * 4
                    for (r in 0 until 4) {
                        val bits = d.u8(p + 4 + r)
                        for (c in 0 until 4) { val q = pals[(bits shr (6 - 2 * c)) and 3]; put(sx + c, sy + r, q[0], q[1], q[2], q[3]) }
                    }
                    p += 8
                }
                continue
            }
            if (fmt == 6) {
                for (i in 0 until 16) {
                    put(X + (i and 3), Y + (i shr 2), d.u8(p + 2 * i + 1), d.u8(p + 32 + 2 * i), d.u8(p + 32 + 2 * i + 1), d.u8(p + 2 * i))
                }
                p += 64
                continue
            }
            for (y in 0 until bh) for (x in 0 until bw) {
                val v = when (fmt) {
                    0, 8 -> { val b = d.u8(p + ((y * bw + x) shr 1)); if (x and 1 != 0) b and 15 else b shr 4 }
                    1, 2, 9 -> d.u8(p + y * bw + x)
                    else -> d.be16(p + 2 * (y * bw + x))
                }
                when (fmt) {
                    0 -> put(X + x, Y + y, v * 17, v * 17, v * 17, v * 17)
                    1 -> put(X + x, Y + y, v, v, v, v)
                    2 -> put(X + x, Y + y, (v and 15) * 17, (v and 15) * 17, (v and 15) * 17, (v shr 4) * 17)
                    3 -> put(X + x, Y + y, v and 255, v and 255, v and 255, v shr 8)
                    4 -> { c565(v, tmp); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], 255) }
                    5 -> { c5a3(v, tmp); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], tmp[3]) }
                    else -> {
                        val e = if (pal != null) pal[minOf(v and 0x3fff, pal.size - 1)] else v
                        when (palFmt) {
                            0 -> put(X + x, Y + y, e and 255, e and 255, e and 255, e shr 8)
                            1 -> { c565(e, tmp); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], 255) }
                            else -> { c5a3(e, tmp); put(X + x, Y + y, tmp[0], tmp[1], tmp[2], tmp[3]) }
                        }
                    }
                }
            }
            p += bw * bh * bpp / 8
        }
        return out
    }

    // -------------------------------------------------------------------------------------------- mips
    /** 2x2 box filter (alpha-weighted colour so cut-out edges do not darken) */
    fun downsample(rgba: ByteArray, w: Int, h: Int): ByteArray {
        val nw = maxOf(1, w shr 1); val nh = maxOf(1, h shr 1)
        val out = ByteArray(nw * nh * 4)
        for (y in 0 until nh) for (x in 0 until nw) {
            var r = 0.0; var g = 0.0; var b = 0.0; var a = 0.0; var n = 0.0
            for (dy in 0 until 2) for (dx in 0 until 2) {
                val sx = minOf(w - 1, 2 * x + dx); val sy = minOf(h - 1, 2 * y + dy); val o = (sy * w + sx) * 4
                val al = rgba.u8(o + 3) + 1
                r += rgba.u8(o) * al; g += rgba.u8(o + 1) * al; b += rgba.u8(o + 2) * al; a += rgba.u8(o + 3); n += al
            }
            val o = (y * nw + x) * 4
            out[o] = JsMath.roundI(r / n).toByte(); out[o + 1] = JsMath.roundI(g / n).toByte(); out[o + 2] = JsMath.roundI(b / n).toByte()
            out[o + 3] = JsMath.roundI(a / 4).toByte()
        }
        return out
    }

    // -------------------------------------------------------------------------------------------- CMPR encoder
    private fun q5(v: Double) = minOf(31.0, maxOf(0.0, JsMath.round(v * 31 / 255))).toInt()
    private fun q6(v: Double) = minOf(63.0, maxOf(0.0, JsMath.round(v * 63 / 255))).toInt()
    private fun pack565(r: Double, g: Double, b: Double) = (q5(r) shl 11) or (q6(g) shl 5) or q5(b)

    private fun palette(c0: Int, c1: Int, pal: IntArray) {
        pal[0] = x5(c0 shr 11); pal[1] = x6((c0 shr 5) and 63); pal[2] = x5(c0 and 31)
        pal[3] = x5(c1 shr 11); pal[4] = x6((c1 shr 5) and 63); pal[5] = x5(c1 and 31)
        if (c0 > c1) for (k in 0 until 3) { pal[6 + k] = blend38(pal[3 + k], pal[k]); pal[9 + k] = blend38(pal[k], pal[3 + k]) }
        else for (k in 0 until 3) { val m = (pal[k] + pal[3 + k]) shr 1; pal[6 + k] = m; pal[9 + k] = m }
    }

    private class CmprState { val pal = IntArray(12); val idx = IntArray(16) }

    /** indices + squared error of block px (16 x rgba) for endpoints c0, c1 */
    private fun fit(px: IntArray, c0: Int, c1: Int, trans: Boolean, idx: IntArray, st: CmprState): Double {
        val PAL = st.pal
        palette(c0, c1, PAL)
        val four = c0 > c1
        var err = 0.0
        for (i in 0 until 16) {
            val o = i * 4
            if (trans && px[o + 3] < 128) { idx[i] = 3; continue }
            var best = 0; var be = 1e9
            for (k in 0 until (if (four) 4 else 3)) {
                val dr = px[o] - PAL[3 * k]; val dg = px[o + 1] - PAL[3 * k + 1]; val db = px[o + 2] - PAL[3 * k + 2]
                val e = (dr * dr * 2 + dg * dg * 4 + db * db).toDouble()
                if (e < be) { be = e; best = k }
            }
            idx[i] = best; err += be
        }
        return err
    }

    private val W4 = doubleArrayOf(1.0, 0.0, 5.0 / 8, 3.0 / 8)
    private val W3 = doubleArrayOf(1.0, 0.0, 0.5, 0.0)
    private fun refine(px: IntArray, idx: IntArray, four: Boolean, trans: Boolean): IntArray? {
        val W = if (four) W4 else W3
        var aa = 0.0; var ab = 0.0; var bb = 0.0
        val ax = DoubleArray(3); val bx = DoubleArray(3)
        for (i in 0 until 16) {
            if (trans && px[i * 4 + 3] < 128) continue
            if (!four && idx[i] == 3) continue
            val a = W[idx[i]]; val b = 1 - a
            aa += a * a; ab += a * b; bb += b * b
            for (k in 0 until 3) { ax[k] += a * px[i * 4 + k]; bx[k] += b * px[i * 4 + k] }
        }
        val det = aa * bb - ab * ab
        if (Math.abs(det) < 1e-6) return null
        val e0 = DoubleArray(3); val e1 = DoubleArray(3)
        for (k in 0 until 3) { e0[k] = (ax[k] * bb - bx[k] * ab) / det; e1[k] = (bx[k] * aa - ax[k] * ab) / det }
        return intArrayOf(pack565(e0[0], e0[1], e0[2]), pack565(e1[0], e1[1], e1[2]))
    }

    private fun encodeBlock(px: IntArray, out: ByteArray, o: Int, st: CmprState) {
        var trans = false; var opaque = 0
        for (i in 0 until 16) if (px[i * 4 + 3] < 128) trans = true else opaque++
        var c0 = 0; var c1 = 0
        val idx = st.idx
        val best = IntArray(16)
        if (opaque == 0) {
            best.fill(3)
        } else {
            var mr = 0.0; var mg = 0.0; var mb = 0.0
            for (i in 0 until 16) if (!(trans && px[i * 4 + 3] < 128)) { mr += px[i * 4]; mg += px[i * 4 + 1]; mb += px[i * 4 + 2] }
            mr /= opaque; mg /= opaque; mb /= opaque
            var crr = 0.0; var crg = 0.0; var crb = 0.0; var cgg = 0.0; var cgb = 0.0; var cbb = 0.0
            for (i in 0 until 16) {
                if (trans && px[i * 4 + 3] < 128) continue
                val r = px[i * 4] - mr; val g = px[i * 4 + 1] - mg; val b = px[i * 4 + 2] - mb
                crr += r * r; crg += r * g; crb += r * b; cgg += g * g; cgb += g * b; cbb += b * b
            }
            var vr = 0.9; var vg = 1.0; var vb = 0.7
            for (it in 0 until 6) {
                val nr = crr * vr + crg * vg + crb * vb; val ng = crg * vr + cgg * vg + cgb * vb; val nb = crb * vr + cgb * vg + cbb * vb
                val len = JsMath.hypot(nr, ng, nb)
                if (len < 1e-9) break
                vr = nr / len; vg = ng / len; vb = nb / len
            }
            var lo = 1e9; var hi = -1e9
            for (i in 0 until 16) {
                if (trans && px[i * 4 + 3] < 128) continue
                val t = (px[i * 4] - mr) * vr + (px[i * 4 + 1] - mg) * vg + (px[i * 4 + 2] - mb) * vb
                if (t < lo) lo = t
                if (t > hi) hi = t
            }
            val a = pack565(mr + vr * hi, mg + vg * hi, mb + vb * hi); val b = pack565(mr + vr * lo, mg + vg * lo, mb + vb * lo)
            var bestErr = 1e18
            fun tryPair(p0: Int, q0: Int, wantFour: Boolean) {
                var p = p0; var q = q0
                if (wantFour) { if (p == q) return; if (p < q) { val t = p; p = q; q = t } } else if (p > q) { val t = p; p = q; q = t }
                val e = fit(px, p, q, trans, idx, st)
                if (e < bestErr) { bestErr = e; c0 = p; c1 = q; idx.copyInto(best) }
            }
            val modes = if (trans) booleanArrayOf(false) else booleanArrayOf(true, false)
            for (four in modes) {
                tryPair(a, b, four)
                for (it in 0 until 2) {
                    val r = refine(px, best, four, trans) ?: break
                    tryPair(r[0], r[1], four)
                }
            }
        }
        out[o] = (c0 shr 8).toByte(); out[o + 1] = c0.toByte(); out[o + 2] = (c1 shr 8).toByte(); out[o + 3] = c1.toByte()
        for (r in 0 until 4) out[o + 4 + r] = ((best[r * 4] shl 6) or (best[r * 4 + 1] shl 4) or (best[r * 4 + 2] shl 2) or best[r * 4 + 3]).toByte()
    }

    /** RGBA (w*h*4) -> CMPR level bytes */
    fun encodeCMPR(rgba: ByteArray, w: Int, h: Int): ByteArray {
        val bx = (w + 7) / 8; val by = (h + 7) / 8
        val out = ByteArray(bx * by * 32)
        val px = IntArray(64)
        val st = CmprState()
        var o = 0
        for (ty in 0 until by) for (tx in 0 until bx) for (s in 0 until 4) {
            val sx = tx * 8 + (s and 1) * 4; val sy = ty * 8 + (s shr 1) * 4
            for (i in 0 until 16) {
                val x = minOf(w - 1, sx + (i and 3)); val y = minOf(h - 1, sy + (i shr 2)); val p = (y * w + x) * 4
                px[i * 4] = rgba.u8(p); px[i * 4 + 1] = rgba.u8(p + 1); px[i * 4 + 2] = rgba.u8(p + 2); px[i * 4 + 3] = rgba.u8(p + 3)
            }
            encodeBlock(px, out, o, st); o += 8
        }
        return out
    }

    /** RGBA -> one level of a plain GX format (I4 I8 IA4 IA8 RGB565 RGB5A3 RGBA8 CMPR) */
    fun encodeLevel(rgba: ByteArray, w: Int, h: Int, fmt: Int): ByteArray {
        if (fmt == 14) return encodeCMPR(rgba, w, h)
        val (bw, bh, bpp) = block(fmt)
        val bx = (w + bw - 1) / bw; val by = (h + bh - 1) / bh
        val out = ByteArray(levelSize(fmt, w, h))
        var p = 0
        fun px(x: Int, y: Int) = (minOf(h - 1, y) * w + minOf(w - 1, x)) * 4
        fun luma(o: Int) = JsMath.roundI((rgba.u8(o) * 299 + rgba.u8(o + 1) * 587 + rgba.u8(o + 2) * 114) / 1000.0)
        for (ty in 0 until by) for (tx in 0 until bx) {
            val X = tx * bw; val Y = ty * bh
            if (fmt == 6) {
                for (i in 0 until 16) {
                    val o = px(X + (i and 3), Y + (i shr 2))
                    out[p + 2 * i] = rgba[o + 3]; out[p + 2 * i + 1] = rgba[o]; out[p + 32 + 2 * i] = rgba[o + 1]; out[p + 33 + 2 * i] = rgba[o + 2]
                }
                p += 64; continue
            }
            for (y in 0 until bh) for (x in 0 until bw) {
                val o = px(X + x, Y + y); val i = y * bw + x
                val r = rgba.u8(o); val g = rgba.u8(o + 1); val b = rgba.u8(o + 2); val a = rgba.u8(o + 3)
                when (fmt) {
                    0 -> { val v = luma(o) shr 4; val k = p + (i shr 1); out[k] = (out[k].toInt() or (if (i and 1 != 0) v else v shl 4)).toByte() }
                    1 -> out[p + i] = luma(o).toByte()
                    2 -> out[p + i] = (((a shr 4) shl 4) or (luma(o) shr 4)).toByte()
                    3 -> out.put16(p + 2 * i, (a shl 8) or luma(o))
                    4 -> out.put16(p + 2 * i, (q5(r.toDouble()) shl 11) or (q6(g.toDouble()) shl 5) or q5(b.toDouble()))
                    5 -> out.put16(p + 2 * i, if (a >= 0xE0) 0x8000 or ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
                        else ((a shr 5) shl 12) or ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4))
                    else -> throw IllegalArgumentException("encode ${Fmt.NAME[fmt]} not supported")
                }
            }
            p += bw * bh * bpp / 8
        }
        return out
    }

    /** RGBA level 0 -> every mip level of `fmt`, concatenated; level k is the 2x2 box filter of level k-1 */
    fun encodeMips(rgba: ByteArray, w: Int, h: Int, fmt: Int, mips: Int, onLevel: ((Int, Int) -> Unit)? = null): ByteArray {
        val parts = ArrayList<ByteArray>()
        var img = rgba; var cw = w; var ch = h
        for (i in 0 until mips) {
            if (i > 0) { img = downsample(img, cw, ch); cw = maxOf(1, cw shr 1); ch = maxOf(1, ch shr 1) }
            parts.add(encodeLevel(img, cw, ch, fmt))
            onLevel?.invoke(i, mips)
        }
        return concat(parts)
    }

    // -------------------------------------------------------------------------------------------- writing
    private fun dictBit(name: String): Int {
        val L = name.length; val c = name[L - 1].code
        return (L - 1) * 8 + (31 - Integer.numberOfLeadingZeros(c))
    }

    /** A TEX member in the game's layout (XET header, BRRES root -> Textures(NW4R) -> name -> TEX0, strings, padded to
     *  32 bytes). `data` = all mip levels; `size` 0 = the most common padding, else the original's total size. */
    fun build(name: String, fmt: Int, width: Int, height: Int, mips: Int, data: ByteArray, flags: Int = 0, minLod: Float = 0f, size: Int = 0): ByteArray {
        val folder = "Textures(NW4R)"
        fun strLen(s: String) = (4 + s.length + 1 + 3) and 3.inv()
        val tex0Size = 0x40 + data.size
        val strings = 0xE0 + data.size
        val end = strings + strLen(folder) + strLen(name)
        val total = if (size != 0) size else (end + 0x1c + 31) and 31.inv()
        if (total < end || total % 32 != 0) throw IllegalArgumentException("TEX size $total")
        val d = ByteArray(total)
        d[1] = 0x58; d[2] = 0x45; d[3] = 0x54; d.put32(4, 0x87); d.put32(8, 0x20)
        latin1("bres").copyInto(d, 0x20); d[0x24] = 0xFE.toByte(); d[0x25] = 0xFF.toByte()
        d.put32(0x28, total - 0x20); d.put16(0x2C, 0x10); d.put16(0x2E, 2)
        latin1("root").copyInto(d, 0x30); d.put32(0x34, 0x58)
        fun dict(at: Int, nameAbs: Int, dataAbs: Int, bit: Int) {
            d.put32(at, 0x28); d.put32(at + 4, 1)
            d.put16(at + 8, 0xFFFF); d.put16(at + 12, 1)
            d.put16(at + 24, bit); d.put16(at + 28, 0); d.put16(at + 30, 1)
            d.put32(at + 32, nameAbs - at); d.put32(at + 36, dataAbs - at)
        }
        val folderStr = strings + 4; val nameStr = strings + strLen(folder) + 4
        dict(0x38, folderStr, 0x60, dictBit(folder))
        dict(0x60, nameStr, 0xA0, dictBit(name))
        val t = 0xA0
        latin1("TEX0").copyInto(d, t); d.put32(t + 4, tex0Size); d.put32(t + 8, 3); d.put32(t + 12, 0x20 - t)
        d.put32(t + 0x10, 0x40); d.put32(t + 0x14, nameStr - t); d.put32(t + 0x18, flags)
        d.put16(t + 0x1C, width); d.put16(t + 0x1E, height); d.put32(t + 0x20, fmt); d.put32(t + 0x24, mips)
        d.putf32(t + 0x28, minLod); d.putf32(t + 0x2C, (mips - 1).toFloat())
        data.copyInto(d, 0xE0)
        d.put32(strings, folder.length); latin1(folder).copyInto(d, strings + 4)
        d.put32(nameStr - 4, name.length); latin1(name).copyInto(d, nameStr)
        return d
    }

    private fun floorLog2(v: Int) = 31 - Integer.numberOfLeadingZeros(v)

    /** Re-encode a TEX member from RGBA level 0 (power of two up to 1024): format, name and mip count kept (fewer
     *  when the new size has fewer levels); palette formats become CMPR. */
    fun retexture(orig: ByteArray, rgba: ByteArray, w: Int, h: Int, onLevel: ((Int, Int) -> Unit)? = null): ByteArray {
        val t = parse(orig)
        val fmt = if (Fmt.isPalette(t.fmt)) Fmt.CMPR else t.fmt
        val maxMips = 1 + floorLog2(minOf(w, h))
        val mips = maxOf(1, minOf(t.mips, maxMips))
        val data = encodeMips(rgba, w, h, fmt, mips, onLevel)
        val same = w == t.width && h == t.height && mips == t.mips && fmt == t.fmt
        return build(t.name, fmt, w, h, mips, data, t.flags, t.minLod, if (same) orig.size else 0)
    }

    // -------------------------------------------------------------------------------------------- palettes
    /** PLT member ("\0TLP" + BRRES with a PLT0) -> fmt (0 IA8, 1 RGB565, 2 RGB5A3), count, entries */
    fun parsePlt(d: ByteArray): PltInfo {
        var p = -1
        var i = 0
        while (i + 4 <= d.size) { if (d[i].toInt() == 0x50 && d[i + 1].toInt() == 0x4C && d[i + 2].toInt() == 0x54 && d[i + 3].toInt() == 0x30) { p = i; break }; i += 4 }
        if (p < 0) throw IllegalArgumentException("PLT0 not found")
        val dataOff = p + d.s32(p + 0x10); val fmt = d.s32(p + 0x18); val count = d.be16(p + 0x1C)
        val entries = IntArray(count) { d.be16(dataOff + 2 * it) }
        return PltInfo(fmt, count, dataOff, entries, p)
    }

    /** RGBA of one level of a TEX member (with its PLT member for C4 / C8 / C14X2) */
    fun rgba(texData: ByteArray, pltData: ByteArray? = null, level: Int = 0): Rgba {
        val t = parse(texData); val L = t.levels[minOf(level, t.levels.size - 1)]
        val pl = if (Fmt.isPalette(t.fmt) && pltData != null) parsePlt(pltData) else null
        return Rgba(decodeLevel(texData, t.fmt, L.w, L.h, L.off, pl?.entries, pl?.fmt ?: 0), L.w, L.h, t, pl)
    }

    /** palette entries -> RGBA (n x 4) */
    fun paletteRGBA(entries: IntArray, palFmt: Int): ByteArray {
        val out = ByteArray(entries.size * 4); val tmp = IntArray(4)
        entries.forEachIndexed { i, e ->
            when (palFmt) {
                0 -> { tmp[0] = e and 255; tmp[1] = e and 255; tmp[2] = e and 255; tmp[3] = e shr 8 }
                1 -> c565(e, tmp)
                else -> c5a3(e, tmp)
            }
            for (k in 0 until 4) out[i * 4 + k] = tmp[k].toByte()
        }
        return out
    }

    /** RGBA -> one level of C4 / C8 / C14X2, every pixel the nearest colour of the EXISTING palette */
    fun encodeIndexedLevel(rgba: ByteArray, w: Int, h: Int, fmt: Int, entries: IntArray, palFmt: Int): ByteArray {
        val pal = paletteRGBA(entries, palFmt)
        val n = minOf(entries.size, if (fmt == 8) 16 else if (fmt == 9) 256 else 16384)
        val (bw, bh, bpp) = block(fmt)
        val out = ByteArray(levelSize(fmt, w, h))
        val cache = HashMap<Int, Int>()
        fun nearest(r: Int, g: Int, b: Int, a: Int): Int {
            val k = (r shl 24) or (g shl 16) or (b shl 8) or a
            cache[k]?.let { return it }
            var be = 1e18; var best = 0
            for (i in 0 until n) {
                val dr = r - pal.u8(i * 4); val dg = g - pal.u8(i * 4 + 1); val db = b - pal.u8(i * 4 + 2); val da = a - pal.u8(i * 4 + 3)
                val e = (2 * dr * dr + 4 * dg * dg + db * db + 3 * da * da).toDouble()
                if (e < be) { be = e; best = i; if (e == 0.0) break }
            }
            if (cache.size < 65536) cache[k] = best
            return best
        }
        var p = 0
        for (ty in 0 until (h + bh - 1) / bh) for (tx in 0 until (w + bw - 1) / bw) {
            for (y in 0 until bh) for (x in 0 until bw) {
                val sx = minOf(w - 1, tx * bw + x); val sy = minOf(h - 1, ty * bh + y); val o = (sy * w + sx) * 4; val i = y * bw + x
                val v = nearest(rgba.u8(o), rgba.u8(o + 1), rgba.u8(o + 2), rgba.u8(o + 3))
                when (fmt) {
                    8 -> { val k = p + (i shr 1); out[k] = (out[k].toInt() or (if (i and 1 != 0) v else v shl 4)).toByte() }
                    9 -> out[p + i] = v.toByte()
                    else -> out.put16(p + 2 * i, v)
                }
            }
            p += bw * bh * bpp / 8
        }
        return out
    }

    /** Re-encode keeping the format; a palette texture keeps its palette (pixels re-quantised to it). */
    fun retextureKeep(orig: ByteArray, rgba: ByteArray, w: Int, h: Int, pltData: ByteArray? = null, onLevel: ((Int, Int) -> Unit)? = null): ByteArray {
        val t = parse(orig)
        if (!Fmt.isPalette(t.fmt)) return retexture(orig, rgba, w, h, onLevel)
        if (pltData == null) throw IllegalArgumentException("palette texture without its PLT")
        val pl = parsePlt(pltData)
        val maxMips = 1 + floorLog2(minOf(w, h))
        val mips = maxOf(1, minOf(t.mips, maxMips))
        val parts = ArrayList<ByteArray>()
        var img = rgba; var cw = w; var ch = h
        for (i in 0 until mips) {
            if (i > 0) { img = downsample(img, cw, ch); cw = maxOf(1, cw shr 1); ch = maxOf(1, ch shr 1) }
            parts.add(encodeIndexedLevel(img, cw, ch, t.fmt, pl.entries, pl.fmt))
            onLevel?.invoke(i, mips)
        }
        val same = w == t.width && h == t.height && mips == t.mips
        return build(t.name, t.fmt, w, h, mips, concat(parts), t.flags, t.minLod, if (same) orig.size else 0)
    }

    /** one RGBA colour -> a palette entry of the PLT format (0 IA8, 1 RGB565, 2 RGB5A3) */
    fun paletteEntry(r: Int, g: Int, b: Int, a: Int, palFmt: Int): Int {
        fun q(v: Int, bits: Int) = JsMath.roundI(v * ((1 shl bits) - 1).toDouble() / 255)
        if (palFmt == 0) return ((a and 255) shl 8) or JsMath.roundI(0.299 * r + 0.587 * g + 0.114 * b)
        if (palFmt == 1) return (q(r, 5) shl 11) or (q(g, 6) shl 5) or q(b, 5)
        val cands = ArrayList<Int>()
        cands.add((q(a, 3) shl 12) or (q(r, 4) shl 8) or (q(g, 4) shl 4) or q(b, 4))
        if (a >= 224) cands.add(0, 0x8000 or (q(r, 5) shl 10) or (q(g, 5) shl 5) or q(b, 5))
        var best = cands[0]; var be = Double.POSITIVE_INFINITY
        val t = IntArray(4)
        for (c in cands) {
            c5a3(c, t)
            val e = ((t[0] - r) * (t[0] - r) + (t[1] - g) * (t[1] - g) + (t[2] - b) * (t[2] - b) + (t[3] - a) * (t[3] - a)).toDouble()
            if (e < be) { be = e; best = c }
        }
        return best
    }

    /** a PLT member with other entries (same count and format) */
    fun withPaletteEntries(pltData: ByteArray, entries: IntArray): ByteArray {
        val pl = parsePlt(pltData); val out = pltData.copyOf()
        for (i in 0 until pl.count) out.put16(pl.dataOff + 2 * i, entries[minOf(i, entries.size - 1)] and 0xFFFF)
        return out
    }

    class PaletteImage(val rgba: ByteArray, val count: Int, val fmt: Int)
    fun paletteImage(pltData: ByteArray): PaletteImage { val pl = parsePlt(pltData); return PaletteImage(paletteRGBA(pl.entries, pl.fmt), pl.count, pl.fmt) }

    /** an exact recolour edits the palette's colours, not the pixels; untouched colours keep their entry */
    fun recolourPalette(pltData: ByteArray, recolourFn: (ByteArray, Int, Int) -> ByteArray): ByteArray {
        val img = paletteImage(pltData); val rgba = img.rgba; val count = img.count
        val out = recolourFn(rgba, count, 1)
        val old = parsePlt(pltData).entries
        val entries = IntArray(count)
        for (i in 0 until count) {
            val same = (0 until 4).all { out[i * 4 + it] == rgba[i * 4 + it] }
            entries[i] = if (same) old[i] else paletteEntry(out.u8(i * 4), out.u8(i * 4 + 1), out.u8(i * 4 + 2), out.u8(i * 4 + 3), img.fmt)
        }
        return withPaletteEntries(pltData, entries)
    }

    /** median cut: at most n colours of an RGBA picture -> n x 4 bytes */
    fun medianCut(rgba: ByteArray, n: Int): ByteArray {
        val px = ArrayList<IntArray>()
        val step = maxOf(1, rgba.size / 4 / 65536)
        var i = 0
        while (i < rgba.size) { px.add(intArrayOf(rgba.u8(i), rgba.u8(i + 1), rgba.u8(i + 2), rgba.u8(i + 3))); i += 4 * step }
        val boxes = ArrayList<MutableList<IntArray>>()
        boxes.add(px)
        while (boxes.size < n) {
            var bi = -1; var bc = 0; var br = -1
            boxes.forEachIndexed { k, b ->
                if (b.size < 2) return@forEachIndexed
                for (c in 0 until 4) {
                    var lo = 255; var hi = 0
                    for (p in b) { if (p[c] < lo) lo = p[c]; if (p[c] > hi) hi = p[c] }
                    if (hi - lo > br) { br = hi - lo; bi = k; bc = c }
                }
            }
            if (bi < 0 || br <= 0) break
            val b = boxes[bi]
            b.sortWith { p, q -> p[bc] - q[bc] }
            val mid = b.size shr 1
            boxes.removeAt(bi)
            boxes.add(bi, ArrayList(b.subList(mid, b.size)))
            boxes.add(bi, ArrayList(b.subList(0, mid)))
        }
        val out = ByteArray(n * 4)
        boxes.forEachIndexed { k, b ->
            val s = LongArray(4)
            for (p in b) for (c in 0 until 4) s[c] += p[c].toLong()
            for (c in 0 until 4) out[k * 4 + c] = JsMath.roundI(s[c].toDouble() / maxOf(1, b.size)).toByte()
        }
        for (k in boxes.size until n) System.arraycopy(out, (boxes.size - 1) * 4, out, k * 4, 4)
        return out
    }

    class TexPlt(val tex: ByteArray, val plt: ByteArray)
    /** a palette texture with a new picture, its format kept: a new palette (median cut), every level re-indexed */
    fun retexturePalette(orig: ByteArray, pltData: ByteArray, rgba: ByteArray, w: Int, h: Int, onLevel: ((Int, Int) -> Unit)? = null): TexPlt {
        val t = parse(orig); val pl = parsePlt(pltData)
        if (!Fmt.isPalette(t.fmt)) throw IllegalArgumentException("not a palette texture")
        val n = minOf(pl.count, if (t.fmt == 8) 16 else if (t.fmt == 9) 256 else 16384)
        val cols = medianCut(rgba, n)
        val entries = IntArray(pl.count) { val k = minOf(it, n - 1) * 4; paletteEntry(cols.u8(k), cols.u8(k + 1), cols.u8(k + 2), cols.u8(k + 3), pl.fmt) }
        val plt = withPaletteEntries(pltData, entries)
        return TexPlt(retextureKeep(orig, rgba, w, h, plt, onLevel), plt)
    }
}
