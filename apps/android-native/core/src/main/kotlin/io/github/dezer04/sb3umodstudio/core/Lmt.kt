// LMT v56 motions (port of lmt.js + motions.js) and posing an RMD skeleton with them.
//   header "\0TML" u16 version u16 count, u32 motion offsets[count] (0 = none)
//   motion: u32 track table, u32 track count, u32 frames, u32 loop frame
//   track (0x24): u8 joint, u8 joint type, u8 usage (0 rotation, 1 position, 2 scale, 4 root position), u8 buffer type,
//                 f32 weight, u32 buffer size, u32 buffer offset, f32 ref[4], u32 extremes offset
//   buffers: 1 vec3 const, 2 quat const, 3 vec3 f32 + u32 frames, 4 vec3 u16 + u16 frames, 5 vec3 u8 + u8 frames,
//            6 quat 4 x 14 bit + 8 bit frames (u64), 7 quat 4 x 7 bit + 4 bit frames (u32)
//   types 4 / 5 / 7: min + range * (c - 8) / span, as the game reads them (LmtDoc.kt)
package io.github.dezer04.sb3umodstudio.core

class MotionRef(val index: Int, val off: Int, val tracks: Int, val frames: Long, val loop: Long)
class Key(val frame: Long, val v: DoubleArray)
class Track(val joint: Int, val jtype: Int, val usage: Int, val type: Int, val weight: Float, val size: Int, val off: Int, val ref: FloatArray, val ext: Int) {
    var keys: List<Key> = emptyList()
}
class Motion(val index: Int, val frames: Long, val loop: Long, val tracks: List<Track>)

object Lmt {
    fun isLmt(d: ByteArray) = d.size > 8 && d[1].toInt() == 0x54 && d[2].toInt() == 0x4D && d[3].toInt() == 0x4C

    fun listMotions(d: ByteArray): List<MotionRef> {
        if (!isLmt(d)) throw IllegalArgumentException("not an LMT")
        val n = d.be16(6)
        val out = ArrayList<MotionRef>()
        for (i in 0 until n) {
            val o = d.s32(8 + 4 * i)
            if (o != 0) out.add(MotionRef(i, o, d.s32(o + 4), d.be32(o + 8), d.be32(o + 12)))
        }
        return out
    }

    private fun ext8(d: ByteArray, at: Int) = DoubleArray(8) { d.f32(at + 4 * it).toDouble() }

    private fun vecKeys(d: ByteArray, t: Track): List<Key> {
        if (t.type == 1) return listOf(Key(0, doubleArrayOf(t.ref[0].toDouble(), t.ref[1].toDouble(), t.ref[2].toDouble())))
        val out = ArrayList<Key>()
        var f = 0L; var p = t.off
        val end = t.off + t.size
        val ext = if (t.ext != 0) ext8(d, t.ext) else null
        while (p < end) {
            when (t.type) {
                3 -> { out.add(Key(f, doubleArrayOf(d.f32(p).toDouble(), d.f32(p + 4).toDouble(), d.f32(p + 8).toDouble()))); f += d.be32(p + 12); p += 16 }
                4 -> { val e = ext!!; out.add(Key(f, DoubleArray(3) { k -> LmtDoc.dequant(4, d.be16(p + 2 * k), e[4 + k], e[k]) })); f += d.be16(p + 6); p += 8 }
                5 -> { val e = ext!!; out.add(Key(f, DoubleArray(3) { k -> LmtDoc.dequant(5, d.u8(p + k), e[4 + k], e[k]) })); f += d.u8(p + 3); p += 4 }
                else -> throw IllegalArgumentException("LMT vector buffer type ${t.type}")
            }
        }
        return out
    }

    private fun quatKeys(d: ByteArray, t: Track): List<Key> {
        if (t.type == 2) return listOf(Key(0, DoubleArray(4) { t.ref[it].toDouble() }))
        val out = ArrayList<Key>()
        var f = 0L; var p = t.off
        val end = t.off + t.size
        when (t.type) {
            6 -> while (p < end) {
                val big = (d.be32(p) shl 32) or d.be32(p + 4)
                val c = DoubleArray(4) { k -> val v = ((big ushr (42 - 14 * k)) and 0x3FFF).toInt(); (if (v and 0x2000 != 0) v - 0x4000 else v) / 4096.0 }
                out.add(Key(f, c)); f += d.u8(p); p += 8
            }
            7 -> {
                val e = ext8(d, t.ext)
                while (p < end) {
                    val v = d.be32(p)
                    out.add(Key(f, DoubleArray(4) { k -> LmtDoc.dequant(7, ((v ushr (21 - 7 * k)) and 0x7F).toInt(), e[4 + k], e[k]) }))
                    f += v ushr 28; p += 4
                }
            }
            else -> throw IllegalArgumentException("LMT rotation buffer type ${t.type}")
        }
        return out
    }

    fun readMotion(d: ByteArray, m: MotionRef): Motion {
        val tracks = ArrayList<Track>()
        val toff = d.s32(m.off)
        for (i in 0 until m.tracks) {
            val o = toff + 0x24 * i
            val t = Track(d.u8(o), d.u8(o + 1), d.u8(o + 2), d.u8(o + 3), d.f32(o + 4), d.s32(o + 8), d.s32(o + 12),
                floatArrayOf(d.f32(o + 16), d.f32(o + 20), d.f32(o + 24), d.f32(o + 28)), d.s32(o + 32))
            try {
                t.keys = if (t.usage == 0 || t.usage == 3) quatKeys(d, t) else vecKeys(d, t)
                tracks.add(t)
            } catch (e: IllegalArgumentException) { /* an unknown buffer type: the joint keeps its rest pose */ }
            catch (e: IndexOutOfBoundsException) { }
        }
        return Motion(m.index, m.frames, m.loop, tracks)
    }

    private fun nlerp(a: DoubleArray, b: DoubleArray, t: Double): DoubleArray {
        val s = if (a[0] * b[0] + a[1] * b[1] + a[2] * b[2] + a[3] * b[3] < 0) -1.0 else 1.0
        val q = DoubleArray(4) { k -> a[k] + t * (s * b[k] - a[k]) }
        val l = JsMath.hypot(*q).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
        return DoubleArray(4) { q[it] / l }
    }

    fun sampleKeys(keys: List<Key>, fr: Double, quat: Boolean): DoubleArray {
        if (keys.size == 1 || fr <= keys[0].frame) return keys[0].v
        for (i in 0 until keys.size - 1) {
            val f0 = keys[i].frame.toDouble(); val v0 = keys[i].v; val f1 = keys[i + 1].frame.toDouble(); val v1 = keys[i + 1].v
            if (fr <= f1) {
                val t = if (f1 > f0) (fr - f0) / (f1 - f0) else 0.0
                return if (quat) nlerp(v0, v1, t) else DoubleArray(v0.size) { k -> v0[k] + t * (v1[k] - v0[k]) }
            }
        }
        return keys[keys.size - 1].v
    }

    // -------------------------------------------------------------------------------------------- posing
    // Column-vector 4x4 matrices as DoubleArray(16), column-major (three.js layout).
    fun mul(a: DoubleArray, b: DoubleArray): DoubleArray {
        val o = DoubleArray(16)
        for (c in 0 until 4) for (r in 0 until 4) {
            var s = 0.0
            for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
            o[c * 4 + r] = s
        }
        return o
    }
    fun compose(t: DoubleArray, q: DoubleArray, s: DoubleArray): DoubleArray {
        val x = q[0]; val y = q[1]; val z = q[2]; val w = q[3]
        val x2 = x + x; val y2 = y + y; val z2 = z + z; val xx = x * x2; val xy = x * y2; val xz = x * z2; val yy = y * y2; val yz = y * z2; val zz = z * z2
        val wx = w * x2; val wy = w * y2; val wz = w * z2
        val o = DoubleArray(16)
        o[0] = (1 - (yy + zz)) * s[0]; o[1] = (xy + wz) * s[0]; o[2] = (xz - wy) * s[0]
        o[4] = (xy - wz) * s[1]; o[5] = (1 - (xx + zz)) * s[1]; o[6] = (yz + wx) * s[1]
        o[8] = (xz + wy) * s[2]; o[9] = (yz - wx) * s[2]; o[10] = (1 - (xx + yy)) * s[2]
        o[12] = t[0]; o[13] = t[1]; o[14] = t[2]; o[15] = 1.0
        return o
    }
    /** MDL0 3x4 (row-major, column vectors) -> column-major 4x4 */
    fun from34(m: FloatArray) = doubleArrayOf(m[0].toDouble(), m[4].toDouble(), m[8].toDouble(), 0.0, m[1].toDouble(), m[5].toDouble(), m[9].toDouble(), 0.0,
        m[2].toDouble(), m[6].toDouble(), m[10].toDouble(), 0.0, m[3].toDouble(), m[7].toDouble(), m[11].toDouble(), 1.0)
    fun fromRowVec(l: FloatArray) = DoubleArray(16) { l[it].toDouble() }

    fun invert(m: DoubleArray): DoubleArray {
        val a00 = m[0]; val a01 = m[1]; val a02 = m[2]; val a03 = m[3]; val a10 = m[4]; val a11 = m[5]; val a12 = m[6]; val a13 = m[7]
        val a20 = m[8]; val a21 = m[9]; val a22 = m[10]; val a23 = m[11]; val a30 = m[12]; val a31 = m[13]; val a32 = m[14]; val a33 = m[15]
        val b00 = a00 * a11 - a01 * a10; val b01 = a00 * a12 - a02 * a10; val b02 = a00 * a13 - a03 * a10; val b03 = a01 * a12 - a02 * a11
        val b04 = a01 * a13 - a03 * a11; val b05 = a02 * a13 - a03 * a12; val b06 = a20 * a31 - a21 * a30; val b07 = a20 * a32 - a22 * a30
        val b08 = a20 * a33 - a23 * a30; val b09 = a21 * a32 - a22 * a31; val b10 = a21 * a33 - a23 * a31; val b11 = a22 * a33 - a23 * a32
        var det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06
        if (det == 0.0 || det.isNaN()) return doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0)
        det = 1 / det
        return doubleArrayOf(
            (a11 * b11 - a12 * b10 + a13 * b09) * det, (a02 * b10 - a01 * b11 - a03 * b09) * det, (a31 * b05 - a32 * b04 + a33 * b03) * det, (a22 * b04 - a21 * b05 - a23 * b03) * det,
            (a12 * b08 - a10 * b11 - a13 * b07) * det, (a00 * b11 - a02 * b08 + a03 * b07) * det, (a32 * b02 - a30 * b05 - a33 * b01) * det, (a20 * b05 - a22 * b02 + a23 * b01) * det,
            (a10 * b10 - a11 * b08 + a13 * b06) * det, (a01 * b08 - a00 * b10 - a03 * b06) * det, (a30 * b04 - a31 * b02 + a33 * b00) * det, (a21 * b02 - a20 * b04 - a23 * b00) * det,
            (a11 * b07 - a10 * b09 - a12 * b06) * det, (a00 * b09 - a01 * b07 + a02 * b06) * det, (a31 * b01 - a30 * b03 - a32 * b00) * det, (a20 * b03 - a21 * b01 + a22 * b00) * det)
    }

    /** rotation part of a column-major matrix (unit scale assumed) */
    fun quatOf(m: DoubleArray): DoubleArray {
        val m00 = m[0]; val m11 = m[5]; val m22 = m[10]; val tr = m00 + m11 + m22
        val x: Double; val y: Double; val z: Double; val w: Double
        if (tr > 0) { val s = 0.5 / Math.sqrt(tr + 1); w = 0.25 / s; x = (m[6] - m[9]) * s; y = (m[8] - m[2]) * s; z = (m[1] - m[4]) * s }
        else if (m00 > m11 && m00 > m22) { val s = 2 * Math.sqrt(1 + m00 - m11 - m22); w = (m[6] - m[9]) / s; x = 0.25 * s; y = (m[4] + m[1]) / s; z = (m[8] + m[2]) / s }
        else if (m11 > m22) { val s = 2 * Math.sqrt(1 + m11 - m00 - m22); w = (m[8] - m[2]) / s; x = (m[4] + m[1]) / s; y = 0.25 * s; z = (m[9] + m[6]) / s }
        else { val s = 2 * Math.sqrt(1 + m22 - m00 - m11); w = (m[1] - m[4]) / s; x = (m[8] + m[2]) / s; y = (m[9] + m[6]) / s; z = 0.25 * s }
        return doubleArrayOf(x, y, z, w)
    }

    // -------------------------------------------------------------------------------------------- names (motions.js)
    private val SETS = listOf(
        Regex("^pl\\d{3}$") to "Pertempuran", Regex("_uma$") to "Berkuda", Regex("_pl$") to "Layar karakter", Regex("_basara$") to "Serangan Basara",
        Regex("_enemy$") to "Sebagai musuh", Regex("_friend$") to "Sebagai sekutu", Regex("_id$") to "Adegan khusus", Regex("^pldamage") to "Terkena serangan",
        Regex("_b$") to "Jurus (b)", Regex("_bb$") to "Jurus (bb)", Regex("_lb$") to "Jurus (lb)", Regex("_ab$") to "Jurus (ab)",
    )
    // In the battle set the slot numbers mean the same thing for all 30 characters, so the common ones get a name.
    private val KNOWN = mapOf(0 to "Siaga", 5 to "Lari", 6 to "Lari cepat", 7 to "Berhenti lari", 10 to "Lompat", 11 to "Di udara", 12 to "Mendarat",
        13 to "Di udara (jatuh)", 15 to "Tangkis", 16 to "Tangkis: kena serangan", 17 to "Tangkis: terdorong", 18 to "Tangkis: selesai",
        19 to "Langkah maju", 20 to "Langkah mundur", 21 to "Langkah ke kanan", 22 to "Langkah ke kiri",
        30 to "Kena pukul 1", 31 to "Kena pukul 2", 32 to "Jatuh telentang", 33 to "Terbaring telentang", 34 to "Bangun dari telentang",
        35 to "Roboh tengkurap", 36 to "Terbaring tengkurap", 37 to "Bangun dari tengkurap", 38 to "Berlutut", 39 to "Bangun dari berlutut",
        40 to "Salto pulih di udara", 50 to "Kalah", 51 to "Ejekan", 80 to "Adu senjata", 81 to "Adu senjata 2", 82 to "Adu senjata: selesai",
        100 to "Kombo 1", 101 to "Kombo 2", 102 to "Kombo 3", 103 to "Kombo 4", 104 to "Kombo 5", 105 to "Kombo 6", 106 to "Kombo 7", 107 to "Kombo 8",
        130 to "Serangan udara 1", 131 to "Serangan udara 2", 132 to "Serangan udara 3",
        140 to "Serangan turun: mulai", 141 to "Serangan turun: jatuh", 142 to "Serangan turun: mendarat")
    val GROUPS: List<Pair<String, (Int) -> Boolean>> = listOf(
        "Gerak dasar" to { i -> i < 15 || i == 51 }, "Bertahan dan menghindar" to { i -> i < 30 }, "Terkena serangan" to { i -> i <= 50 },
        "Serangan" to { i -> i in 100..199 }, "Lainnya" to { _ -> true })

    /** "Siaga", "Serangan #110" or "Gerak #64" */
    fun motionName(file: String, pl: String, index: Int): String =
        if (file != pl) "Gerak #$index" else KNOWN[index] ?: if (index in 100..199) "Serangan #$index" else "Gerak #$index"
    /** the name with the slot number when it has a name of its own: "Lari (#5)" */
    fun motionTitle(file: String, pl: String, index: Int): String = motionName(file, pl, index).let { if ('#' in it) it else "$it (#$index)" }
    /** the heading a motion stands under in lists (the battle set only) */
    fun motionGroup(file: String, pl: String, index: Int): String? = if (file == pl) GROUPS.first { it.second(index) }.first else null

    fun motionSetLabel(file: String): String = SETS.firstOrNull { it.first.containsMatchIn(file) }?.let { "${it.second} · $file" } ?: file

    /** "Siaga (#0) · 80 f · berulang" or "Gerak #12 · 31 f" */
    fun motionLabel(file: String, pl: String, m: MotionRef): String {
        val loop = if (m.loop == 0L) " · berulang" else if (m.loop != 0xFFFFFFFFL && m.loop < m.frames) " · berulang dari ${m.loop}" else ""
        return "${motionTitle(file, pl, m.index)} · ${m.frames} f$loop"
    }
}

/**
 * A poser for one parsed RMD: world matrices (column-major 4x4, model space) of every MDL0 bone, at rest or in a motion
 * frame. Bones driven by a DMR joint record follow the record hierarchy; the others keep their bind offset from the
 * MDL0 parent.
 */
class Poser(val model: RmdModel) {
    val bind: List<DoubleArray> = model.bones.map { Lmt.from34(it.bind) }
    val invBind: List<DoubleArray> = bind.map { Lmt.invert(it) }
    val localBind: List<DoubleArray> = model.bones.mapIndexed { i, b -> if (b.parent >= 0) Lmt.mul(invBind[b.parent], bind[i]) else bind[i] }
    val recs = model.wrapper.records
    val recOfBone = IntArray(model.bones.size) { -1 }.also { a -> recs.forEachIndexed { i, r -> if (r.node < model.bones.size) a[r.node] = i } }
    val byJoint = HashMap<Int, Int>().also { m -> recs.forEachIndexed { i, r -> m[r.joint] = i } }
    val restLocal: List<DoubleArray> = recs.map { Lmt.fromRowVec(it.local) }
    val restQ: List<DoubleArray> = restLocal.map { Lmt.quatOf(it) }

    private class Tr { var q: DoubleArray? = null; var t: DoubleArray? = null; var s: DoubleArray? = null }

    /** world matrices of the bones; `motion` null = the rest pose (MDL0 bind); `follow`: bones riding on another model */
    fun pose(motion: Motion?, frame: Double, root: Boolean = false, follow: Map<Int, DoubleArray>? = null): List<DoubleArray> {
        val bones = model.bones; val n = bones.size
        if (motion == null) return bind
        val tr = HashMap<Int, Tr>()
        for (t in motion.tracks) {
            if (t.usage == 4 && !root) continue
            val ri = byJoint[t.joint] ?: continue
            val e = tr.getOrPut(ri) { Tr() }
            when (t.usage) {
                // unit length: a key of the 7-bit type decodes slightly off it, and the game plays it normalised
                0 -> e.q = Lmt.sampleKeys(t.keys, frame, true).let { q ->
                    val l = JsMath.hypot(q[0], q[1], q[2], q[3]).let { if (it == 0.0 || it.isNaN()) 1.0 else it }
                    doubleArrayOf(q[0] / l, q[1] / l, q[2] / l, q[3] / l)
                }
                1, 4 -> e.t = Lmt.sampleKeys(t.keys, frame, false)
                2 -> e.s = Lmt.sampleKeys(t.keys, frame, false)
            }
        }
        val recWorld = arrayOfNulls<DoubleArray>(recs.size)
        val world = arrayOfNulls<DoubleArray>(n)
        lateinit var recW: (Int) -> DoubleArray
        fun boneWorld(i: Int): DoubleArray {
            world[i]?.let { return it }
            if (follow != null && follow.containsKey(i)) return follow[i]!!.also { world[i] = it }
            val ri = recOfBone[i]
            val w = if (ri >= 0) recW(ri) else if (bones[i].parent >= 0) Lmt.mul(boneWorld(bones[i].parent), localBind[i]) else bind[i]
            world[i] = w
            return w
        }
        recW = fun(ri: Int): DoubleArray {
            recWorld[ri]?.let { return it }
            if (follow != null && follow.containsKey(recs[ri].node)) return follow[recs[ri].node]!!.also { recWorld[ri] = it }
            val r = recs[ri]; val e = tr[ri]; val rl = restLocal[ri]
            val local = if (e != null && (e.q != null || e.t != null || e.s != null))
                Lmt.compose(e.t ?: doubleArrayOf(rl[12], rl[13], rl[14]), e.q ?: restQ[ri], e.s ?: doubleArrayOf(1.0, 1.0, 1.0)) else rl
            val parent: DoubleArray? = if (r.parent != 0xFF && r.parent < recs.size) recW(r.parent) else {
                val b = if (r.node < n) bones[r.node].parent else -1
                if (b >= 0) boneWorld(b) else null
            }
            val w = if (parent != null) Lmt.mul(parent, local) else local
            recWorld[ri] = w
            return w
        }
        for (i in 0 until n) boneWorld(i)
        return world.map { it!! }
    }
}
