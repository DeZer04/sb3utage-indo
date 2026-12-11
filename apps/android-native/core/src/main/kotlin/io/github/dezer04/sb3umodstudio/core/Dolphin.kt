// Dolphin custom-texture names (port of dolphin.js; VideoCommon TextureInfo, as tools/u_rehash_textures.py):
//   tex1_<w>x<h>[_m]_<xxh64 of level 0>[_<xxh64 of the palette entries used>]_<fmt>.png, custom mips _mipN.png.
// _m comes from how the game samples the texture (a mip min filter in a model material), not from the TEX0 header.
package io.github.dezer04.sb3umodstudio.core

import java.util.WeakHashMap

object Dolphin {
    private const val P1 = -7046029288634856825L      // 0x9E3779B185EBCA87
    private const val P2 = -4417276706812531889L      // 0xC2B2AE3D27D4EB4F
    private const val P3 = 1609587929392839161L       // 0x165667B19E3779F9
    private const val P4 = -8796714831421723037L      // 0x85EBCA77C2B2AE63
    private const val P5 = 2870177450012600261L       // 0x27D4EB2F165667C5

    private fun round(acc: Long, v: Long) = java.lang.Long.rotateLeft(acc + v * P2, 31) * P1
    private fun merge(acc: Long, v: Long) = (acc xor round(0, v)) * P1 + P4
    private fun le64(d: ByteArray, o: Int): Long { var v = 0L; for (k in 7 downTo 0) v = (v shl 8) or (d[o + k].toLong() and 0xFF); return v }
    private fun le32(d: ByteArray, o: Int): Long { var v = 0L; for (k in 3 downTo 0) v = (v shl 8) or (d[o + k].toLong() and 0xFF); return v }

    fun xxh64(data: ByteArray, from: Int = 0, to: Int = data.size, seed: Long = 0): Long {
        val n = to - from
        var i = from
        var h: Long
        if (n >= 32) {
            var v1 = seed + P1 + P2; var v2 = seed + P2; var v3 = seed; var v4 = seed - P1
            val end = to - (n % 32)
            while (i < end) {
                v1 = round(v1, le64(data, i)); v2 = round(v2, le64(data, i + 8)); v3 = round(v3, le64(data, i + 16)); v4 = round(v4, le64(data, i + 24))
                i += 32
            }
            h = java.lang.Long.rotateLeft(v1, 1) + java.lang.Long.rotateLeft(v2, 7) + java.lang.Long.rotateLeft(v3, 12) + java.lang.Long.rotateLeft(v4, 18)
            h = merge(h, v1); h = merge(h, v2); h = merge(h, v3); h = merge(h, v4)
        } else h = seed + P5
        h += n.toLong()
        while (i + 8 <= to) { h = h xor round(0, le64(data, i)); h = java.lang.Long.rotateLeft(h, 27) * P1 + P4; i += 8 }
        if (i + 4 <= to) { h = h xor (le32(data, i) * P1); h = java.lang.Long.rotateLeft(h, 23) * P2 + P3; i += 4 }
        while (i < to) { h = h xor ((data[i].toLong() and 0xFF) * P5); h = java.lang.Long.rotateLeft(h, 11) * P1; i++ }
        h = h xor (h ushr 33); h *= P2; h = h xor (h ushr 29); h *= P3; h = h xor (h ushr 32)
        return h
    }
    private fun hex16(v: Long) = java.lang.Long.toHexString(v).padStart(16, '0')

    /** the Dolphin name (no .png) of a TEX member, with its PLT member (palette formats); mipmapped null = header decides */
    fun name(texData: ByteArray, pltData: ByteArray? = null, mipmapped: Boolean? = null): String {
        val t = Tex.parse(texData); val L = t.levels[0]
        val end = minOf(texData.size, L.off + Tex.levelSize(t.fmt, t.width, t.height))
        val m = t.mips > 1 && (mipmapped ?: true)
        val sb = StringBuilder("tex1_${t.width}x${t.height}${if (m) "_m" else ""}_${hex16(xxh64(texData, L.off, end))}")
        if (Fmt.isPalette(t.fmt) && pltData != null) {
            val pl = Tex.parsePlt(pltData)
            var lo = 1 shl 16; var hi = -1
            when (t.fmt) {
                8 -> for (k in L.off until end) { val b = texData.u8(k); val a = b shr 4; val c = b and 15; lo = minOf(lo, a, c); hi = maxOf(hi, a, c) }
                9 -> for (k in L.off until end) { val b = texData.u8(k); if (b < lo) lo = b; if (b > hi) hi = b }
                else -> { var k = L.off; while (k < end) { val v = ((texData.u8(k) shl 8) or (if (k + 1 < end) texData.u8(k + 1) else 0)) and 0x3FFF; if (v < lo) lo = v; if (v > hi) hi = v; k += 2 } }
            }
            val palEnd = minOf(pltData.size, pl.dataOff + 2 * maxOf(pl.count, hi + 1))
            val a = minOf(palEnd, pl.dataOff + 2 * lo); val b = minOf(palEnd, pl.dataOff + 2 * (hi + 1))
            sb.append('_').append(hex16(if (b > a) xxh64(pltData, a, b) else xxh64(ByteArray(0))))
        }
        return sb.append('_').append(t.fmt).toString()
    }

    val NAME_RE = Regex("^tex1_(\\d+)x(\\d+)(_m)?_([0-9a-f]{16})(?:_([0-9a-f]{16}|\\$))?_(\\d+)(?:_mip\\d+)?\\.png$")

    private val MIP_FILTERS = setOf(2, 3, 4, 5)
    private val usage = WeakHashMap<Arc, Map<String, Boolean>>()

    /** is a texture sampled with mips in the game: from a model material of its ARC, false for 2D layouts, else null */
    fun mipSampling(arc: Arc, member: String, arcPath: String = ""): Boolean? {
        val map = synchronized(usage) { usage[arc] } ?: HashMap<String, Boolean>().also { map ->
            for (m in arc.members) {
                if (m.type != ArcTypes.RMD) continue
                val model = try { Rmd.parse(m.data) } catch (e: Exception) { continue }
                for (mat in model.materials) for (L in mat.layers) {
                    val full = model.wrapper.texPaths.firstOrNull { it.substringAfterLast('\\') == L.tex } ?: L.tex
                    val k = full.substringAfterLast('\\')
                    map[k] = (map[k] ?: false) || L.minFilter in MIP_FILTERS
                }
            }
            synchronized(usage) { usage[arc] = map }
        }
        val k = member.substringAfterLast('\\')
        map[k]?.let { return it }
        if (Regex("^id\\\\texture\\\\", RegexOption.IGNORE_CASE).containsMatchIn(member) || arcPath.contains("/rom/jpn/")) return false
        return null
    }

    class Level(val rgba: ByteArray, val w: Int, val h: Int)
    /** half-size levels of an HD picture for Dolphin's _mipN files: exact halves, alpha-weighted 2x2 box filter */
    fun mipChain(rgba: ByteArray, w: Int, h: Int, levels: Int): List<Level> {
        val out = ArrayList<Level>()
        var img = rgba; var cw = w; var ch = h
        var k = 1
        while (k < levels && (cw > 1 || ch > 1)) {
            val nw = maxOf(1, cw shr 1); val nh = maxOf(1, ch shr 1); val o = ByteArray(nw * nh * 4)
            for (y in 0 until nh) for (x in 0 until nw) {
                var r = 0.0; var g = 0.0; var b = 0.0; var a = 0.0; var n = 0
                for (dy in 0 until 2) for (dx in 0 until 2) {
                    val sx = minOf(cw - 1, 2 * x + dx); val sy = minOf(ch - 1, 2 * y + dy); val p = (sy * cw + sx) * 4; val al = img.u8(p + 3)
                    r += img.u8(p) * al; g += img.u8(p + 1) * al; b += img.u8(p + 2) * al; a += al; n++
                }
                val q = (y * nw + x) * 4
                if (a != 0.0) { o[q] = JsMath.roundI(r / a).toByte(); o[q + 1] = JsMath.roundI(g / a).toByte(); o[q + 2] = JsMath.roundI(b / a).toByte() }
                o[q + 3] = JsMath.roundI(a / n).toByte()
            }
            out.add(Level(o, nw, nh))
            img = o; cw = nw; ch = nh
            k++
        }
        return out
    }
}
