// Scheduler, 2D layout, camera list and caption formats (ports of lds.js, lsp.js, mcl.js, captions.js).
package io.github.dezer04.sb3umodstudio.core

/** reads that give 0 past the end of the data, as the JS helpers do on a typed array (the mod check: they throw) */
private fun ByteArray.z8(o: Int) = if (o in indices) this[o].toInt() and 0xFF else if (Guard.strict) throw Outside(o.toLong(), 1, size.toLong()) else 0
private fun ByteArray.zbe32(o: Int): Long = ((z8(o).toLong() shl 24) or (z8(o + 1).toLong() shl 16) or (z8(o + 2).toLong() shl 8) or z8(o + 3).toLong())
private fun ByteArray.zcstr(o: Int): String = if (o in indices) cstr(o) else if (Guard.strict && o != size) throw Outside(o.toLong(), 0, size.toLong()) else ""

// ------------------------------------------------------------------------------------------------ LDS / SDL
// MT scheduler ("\0LDS", version 0x13): keyframed properties of named objects (lights, fog, sky, filters, effects).
class LdsKey(val frame: Long, val interp: Int, val value: Any?) : JsonValue {
    override fun toJson() = jo("frame" to frame, "interp" to interp, "value" to value)
}
class LdsProp(val type: Int, val keys: List<LdsKey>)
class LdsObject(val name: String, val hash: Long, val kind: Int) { val props = LinkedHashMap<String, LdsProp>() }
class LdsResource(val type: Long, val path: String) : JsonValue { override fun toJson() = jo("type" to type, "path" to path) }
class LdsFile(val objects: List<LdsObject>) {
    /** the value of object.prop at frame 0 (its first key) */
    fun first(objName: String, prop: String): Any? = objects.firstOrNull { it.name == objName }?.props?.get(prop)?.keys?.firstOrNull()?.value
}

object Lds {
    const val TYPE = 0x4c0db839
    private val SIZE = mapOf(3 to 4, 6 to 4, 10 to 4, 12 to 4, 15 to 16, 20 to 16, 21 to 16, 22 to 16, 34 to 8, 0x80 to 4, 0x18 to 4, 2 to 4, 1 to 4)

    fun isLds(d: ByteArray) = d.size > 0x30 && d[0].toInt() == 0 && d[1].toInt() == 0x4C && d[2].toInt() == 0x44 && d[3].toInt() == 0x53

    fun parse(d: ByteArray): LdsFile {
        if (!isLds(d)) throw IllegalArgumentException("not an LDS")
        val n = d.be16(6); val ptr = d.s32(0x14)
        var base = ptr
        for (k in 0 until 16) if (d.z8(ptr + k) == 0x52 && d.z8(ptr + k + 1) == 0x6F && d.z8(ptr + k + 2) == 0x6F && d.z8(ptr + k + 3) == 0x74) { base = ptr + k; break }
        fun name(o: Long) = d.zcstr((base + o).toInt())
        val objects = ArrayList<LdsObject>()
        val byRec = HashMap<Int, Any>()     // record -> LdsObject or a group name (String)
        for (i in 0 until n) {
            val r = 0x18 + 24 * i
            val kind = d.z8(r)
            if (kind == 1 || kind == 2) {
                val o = LdsObject(name(d.zbe32(r + 8)), d.zbe32(r + 12), kind)
                objects.add(o); byRec[i] = o
                continue
            }
            if (kind == 5) { byRec[i] = name(d.zbe32(r + 8)); continue }
            if (kind == 4) continue
            val type = d.z8(r + 1); val cnt = (d.z8(r + 2) shl 8) or d.z8(r + 3); val own = d.zbe32(r + 4).toInt()
            val pn = name(d.zbe32(r + 8)); val ko = d.zbe32(r + 16); val vo = d.zbe32(r + 20)        // unsigned: a broken offset is far behind the end, not before the start
            var ownerRec = byRec[own]
            var prefix = ""
            if (ownerRec is String) { prefix = "$ownerRec."; ownerRec = objects.lastOrNull() }
            val owner = (ownerRec as? LdsObject) ?: objects.lastOrNull() ?: continue
            val sz = SIZE[type] ?: 4
            val keys = ArrayList<LdsKey>()
            for (k in 0 until cnt) {
                if (vo + k.toLong() * sz + sz > d.size) break
                val p = (vo + k * sz).toInt()
                val value: Any? = when {
                    type == 12 -> d.f32(p)
                    type == 10 -> d.s32(p)
                    sz == 16 || sz == 8 -> List(sz / 4) { d.f32(p + 4 * it) }
                    type == 0x80 -> {
                        val v = d.be32(p)
                        if (v != 0L && base + v + 4 < d.size) LdsResource(d.be32((base + v).toInt()), d.cstr((base + v + 4).toInt())) else null
                    }
                    else -> d.be32(p)
                }
                val kv = d.zbe32((ko + 4L * k).toInt())
                keys.add(LdsKey(kv ushr 8, (kv and 0xFF).toInt(), value))
            }
            owner.props[prefix + pn] = LdsProp(type, keys)
        }
        return LdsFile(objects)
    }
}

// ------------------------------------------------------------------------------------------------ LSP
// MT 2D layouts ("\0PSL", type 60dd1b16, version 0x21): the menus and the HUD. Panes of 176 bytes in drawing order,
// then the animations, then per pane two length-prefixed strings (name, texture), first "SysRoot".
class Pane(val index: Int, val pos: FloatArray, val rot: Float, val scale: FloatArray, val visible: Boolean, var parent: Int, val id: Long,
           val kind: Long, val flags: Long, val rect: IntArray, val uv: IntArray, val colors: List<IntArray>) {
    var name = ""; var texture = ""
}
class LspLayout(val version: Long, val panes: List<Pane>, val anims: Int)

object Lsp {
    val PANE_KINDS = listOf("persegi warna", "bentuk warna", "gambar", "gambar (warna sudut)", "grup", "masker")
    const val TYPE = 0x60dd1b16

    fun isLsp(d: ByteArray) = d.size > 0x20 && d[0].toInt() == 0 && d[1].toInt() == 0x50 && d[2].toInt() == 0x53 && d[3].toInt() == 0x4C

    fun parse(d: ByteArray): LspLayout {
        if (!isLsp(d)) throw IllegalArgumentException("bukan layout LSP")
        val n = d.be16(12); val anims = d.be16(14)
        if (0x10 + 176 * n > d.size) throw IllegalArgumentException("LSP terpotong")
        val panes = (0 until n).map { i ->
            val r = 0x10 + 176 * i
            Pane(i, floatArrayOf(d.f32(r), d.f32(r + 4)), d.f32(r + 0x18), floatArrayOf(d.f32(r + 0x20), d.f32(r + 0x24)), d.s32(r + 0x30) != 0,
                d.s32(r + 0x38), d.be32(r + 0x50), d.be32(r + 0x54), d.be32(r + 0x60),
                intArrayOf(d.s32(r + 0x74), d.s32(r + 0x78), d.s32(r + 0x7C), d.s32(r + 0x80)), intArrayOf(d.s32(r + 0x84), d.s32(r + 0x88), d.s32(r + 0x8C), d.s32(r + 0x90)),
                (0 until 4).map { k -> IntArray(4) { c -> d.u8(r + 0x94 + 4 * k + c) } })
        }
        var p = -1
        var o = 0x10 + 176 * n
        while (o + 12 <= d.size) {
            if (d[o].toInt() == 0 && d[o + 1].toInt() == 0 && d[o + 2].toInt() == 0 && d[o + 3].toInt() == 8 && d[o + 4].toInt() == 0x53 && d[o + 5].toInt() == 0x79 &&
                d[o + 6].toInt() == 0x73 && d[o + 7].toInt() == 0x52) { p = o; break }
            o++
        }
        if (p < 0) throw IllegalArgumentException("LSP: nama pane tidak ditemukan")
        fun str(): String {
            val l = d.zbe32(p).toInt()
            val sb = StringBuilder()
            for (k in 0 until l - 1) sb.append(d.z8(p + 4 + k).toChar())
            p += 4 + l
            return sb.toString()
        }
        for (pane in panes) { pane.name = str(); pane.texture = str() }
        for (pane in panes) if (pane.parent >= n || pane.parent == pane.index) pane.parent = -1
        return LspLayout(d.be32(4), panes, anims)
    }

    /** a pane's 2D matrix [a, b, c, d, e, f] (canvas setTransform order) from the root, with its parents' */
    fun paneMatrix(panes: List<Pane>, i: Int, cache: MutableMap<Int, DoubleArray> = HashMap()): DoubleArray {
        cache[i]?.let { return it }
        val p = panes[i]
        val r = (if (p.rot.isNaN() || p.rot == 0f) 0.0 else p.rot.toDouble()) * Math.PI / 180
        val c = StrictMath.cos(r); val s = StrictMath.sin(r)
        val local = doubleArrayOf(c * p.scale[0], s * p.scale[0], -s * p.scale[1], c * p.scale[1], p.pos[0].toDouble(), p.pos[1].toDouble())
        val m = if (p.parent >= 0 && p.parent != i) mul(paneMatrix(panes, p.parent, cache), local) else local
        cache[i] = m
        return m
    }
    fun mul(A: DoubleArray, B: DoubleArray) = doubleArrayOf(A[0] * B[0] + A[2] * B[1], A[1] * B[0] + A[3] * B[1], A[0] * B[2] + A[2] * B[3],
        A[1] * B[2] + A[3] * B[3], A[0] * B[4] + A[2] * B[5] + A[4], A[1] * B[4] + A[3] * B[5] + A[5])
    /** is a pane shown: its own flag and every parent's */
    fun paneShown(panes: List<Pane>, i: Int): Boolean {
        var k = i; var guard = 0
        while (k >= 0 && guard < 64) { if (!panes[k].visible) return false; k = panes[k].parent; guard++ }
        return true
    }
}

// ------------------------------------------------------------------------------------------------ MCL
// MT camera list ("\0MCL", type 39c52040): the cuts of a cutscene camera, baked per frame (eye, target, quaternion,
// vertical field of view in degrees), world space.
class CameraCut(val frames: Int, val aspect: Float, val eye: FloatArray, val target: FloatArray, val quat: FloatArray, val fov: FloatArray)
class CameraAt(val eye: DoubleArray, val target: DoubleArray, val quat: DoubleArray, val fov: Double)

object Mcl {
    const val TYPE = 0x39c52040
    fun isMcl(d: ByteArray) = d.size > 16 && d[0].toInt() == 0 && d[1].toInt() == 0x4D && d[2].toInt() == 0x43 && d[3].toInt() == 0x4C

    fun parse(d: ByteArray): List<CameraCut> {
        if (!isMcl(d)) throw IllegalArgumentException("bukan daftar kamera MCL")
        val cuts = ArrayList<CameraCut>()
        var o = 8
        while (o + 4 <= d.size) {
            val r = d.be32(o)
            if (r == 0L || r + 28 > d.size) break
            val ri = r.toInt()
            val n = d.be32(ri); val aspect = d.f32(ri + 8)
            val pe = d.be32(ri + 12); val pt = d.be32(ri + 16); val pq = d.be32(ri + 20); val pf = d.be32(ri + 24)
            if (n == 0L || n > 100000 || pf + 4 * n > d.size) throw IllegalArgumentException("MCL: potongan kamera rusak")
            val nn = n.toInt()
            fun arr(p: Long, k: Int) = FloatArray(nn * k) { java.lang.Float.intBitsToFloat(d.zbe32((p + 4L * it).toInt()).toInt()) }
            cuts.add(CameraCut(nn, aspect, arr(pe, 3), arr(pt, 3), arr(pq, 4), arr(pf, 1)))
            if (o + 4 >= r) break
            o += 4
        }
        return cuts
    }

    /** a cut's camera at a (fractional) frame, linear between the baked frames */
    fun cameraAt(cut: CameraCut, f: Double): CameraAt {
        val n = cut.frames
        val i = maxOf(0, minOf(n - 1, Math.floor(f).toInt())); val j = minOf(n - 1, i + 1); val t = maxOf(0.0, minOf(1.0, f - i))
        fun lerp(a: FloatArray, k: Int) = DoubleArray(k) { c -> a[i * k + c] * (1 - t) + a[j * k + c] * t }
        return CameraAt(lerp(cut.eye, 3), lerp(cut.target, 3), lerp(cut.quat, 4), lerp(cut.fov, 1)[0])
    }
}

// ------------------------------------------------------------------------------------------------ captions
// The game's caption message set and font (msg\caption\jpn\caption): MSG "\0GSM" strings of glyph indices (0xFFFF
// ends, 0xFFFE new line, 0xD000-0xDFFF "_r" references, >= 0xF000 control codes with arguments), FNT "\0TNF" glyphs
// (page, x, y, width) in the atlas pages <set>_NN_ID_HQ.
class Glyph(val page: Int, val x: Int, val y: Int, val w: Int)
class Font(val height: Int, val glyphs: List<Glyph>)
/** one caption laid out: glyphs per line, the box size before scaling, the scale (control 0xFF90 changes it) */
class CaptionLayout(val lines: List<List<Glyph>>, val width: Int, val lineHeight: Int, val gap: Int, val scale: Double)

object Captions {
    const val CAP = "msg\\caption\\jpn\\caption"
    const val MSG_T = 0x10C460E6
    const val FNT_T = 0x1D609FFB
    val CTRL_ARGS = mapOf(0xFC0D to 1, 0xFC0E to 2, 0xFC0F to 1, 0xFC16 to 1, 0xFC17 to 3, 0xFED2 to 2, 0xFF92 to 1, 0xFFFA to 1, 0xFFFB to 1, 0xFF90 to 1)

    fun parseMsg(d: ByteArray): List<IntArray?> {
        if (!(d.size > 4 && d[1].toInt() == 0x47 && d[2].toInt() == 0x53 && d[3].toInt() == 0x4D)) throw IllegalArgumentException("bukan MSG")
        val total = d.be32(8); val cnt = d.s32(12); val base = 16 + 8 * cnt
        if (Guard.strict && 16 + 8L * cnt > d.size) throw Outside(16 + 8L * cnt, 1, d.size.toLong())
        return (0 until cnt).map { i ->
            val off = d.be32(16 + 8 * i); val len = d.be32(20 + 8 * i)
            if (len == 0L || off + len > total) null else IntArray((len - 1).toInt()) { k -> val q = base + 2 * (off.toInt() + k); (d.z8(q) shl 8) or d.z8(q + 1) }
        }
    }

    fun parseFnt(d: ByteArray): Font {
        if (!(d.size > 4 && d[1].toInt() == 0x54 && d[2].toInt() == 0x4E && d[3].toInt() == 0x46)) throw IllegalArgumentException("bukan FNT")
        val cnt = d.s32(8); val height = d.s32(12)
        if (Guard.strict && 0x20 + 8L * cnt > d.size) throw Outside(0x20 + 8L * cnt, 1, d.size.toLong())
        return Font(height, (0 until cnt).map { i -> val o = 0x20 + 8 * i; Glyph(d.u8(o), d.be16(o + 2), d.be16(o + 4), d.be16(o + 6)) })
    }

    /** the glyph pages' member names of a caption set */
    fun pageName(p: Int) = "${CAP}_${p.toString().padStart(2, '0')}_ID_HQ"

    /** drawCaption's layout (the canvas part is the UI's): null when the string is missing */
    fun layout(strings: List<IntArray?>, font: Font, id: Int, scale0: Double = 1.0): CaptionLayout? {
        val s = strings.getOrNull(id) ?: return null
        var scale = scale0
        val lines = ArrayList<MutableList<Glyph>>().also { it.add(ArrayList()) }
        var i = 0
        while (i < s.size) {
            val v = s[i]
            when {
                v == 0xFFFE -> lines.add(ArrayList())
                v == 0xFF90 && i + 1 < s.size -> { scale *= s[i + 1] / 100.0; i++ }
                v >= 0xF000 -> i += CTRL_ARGS[v] ?: 0
                v in 0xD000..0xDFFF -> {}
                else -> font.glyphs.getOrNull(v)?.let { lines.last().add(it) }
            }
            i++
        }
        val width = maxOf(1, lines.maxOf { l -> l.sumOf { it.w } })
        return CaptionLayout(lines, width, font.height, 2, scale)
    }
}
