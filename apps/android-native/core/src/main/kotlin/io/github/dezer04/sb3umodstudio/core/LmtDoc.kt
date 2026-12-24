// LMT v56 as a document (port of the parts of lmtdoc.js the app needs so far): every motion with its tracks, buffers and
// events, written back byte for byte; the key codes as the game reads them; the repair of motions that Mod Studio up to
// 1.0.3-beta wrote (codes below 8: the joint spins in the game).
//   Types 4, 5, 7 scale by the extremes (f32 range[4], f32 min[4]) with codes biased by 8 (main.dol 0x806CCFC8 /
//   0x806CD844 / 0x806CFA70): value = min + range * (c - 8) / span, span 65520 / 240 / 112. Type 7 converts c - 8
//   UNSIGNED: a code below 8 is read as ~4.3e9.
package io.github.dezer04.sb3umodstudio.core

class LmtTrack(val joint: Int, val jtype: Int, val usage: Int, val type: Int, val weight: Float, val ref: FloatArray, val buf: ByteArray?, val ext: ByteArray?) {
    /** a few files point a track at an earlier motion's identical buffer while their own copy stays in place */
    var aliasBuf: LmtTrack? = null
    var aliasExt: LmtTrack? = null
}
class LmtGroup(val remap: IntArray, val events: List<LongArray>)
class LmtMotion(var frames: Long, var loop: Long, val end: FloatArray, val groups: List<LmtGroup>, var tracks: MutableList<LmtTrack>)
class LmtFile(val magic: ByteArray, val version: Int, val slots: MutableList<LmtMotion?>)

object LmtDoc {
    private const val HDR = 0x150
    private const val TRACK = 0x24
    const val QBIAS = 8
    private fun span(type: Int) = when (type) { 4 -> 65520; 5 -> 240; 7 -> 112; else -> 0 }
    private fun top(type: Int) = when (type) { 4 -> 0xFFFF; 5 -> 0xFF; else -> 0x7F }
    private fun quantised(type: Int) = type == 4 || type == 5 || type == 7
    private val MAX_GAP = mapOf(3 to 0xFFFFFFFFL, 4 to 0xFFFFL, 5 to 0xFFL, 6 to 0xFFL, 7 to 0xFL)

    /** the game's value of code c (type 7's unsigned conversion included) */
    fun dequant(type: Int, c: Int, min: Double, range: Double): Double {
        val q = c - QBIAS
        return min + range * (if (type == 7) (q.toLong() and 0xFFFFFFFFL).toDouble() else q.toDouble()) / span(type)
    }

    fun read(d: ByteArray): LmtFile {
        if (!(d.u8(1) == 0x54 && d.u8(2) == 0x4D && d.u8(3) == 0x4C)) throw IllegalArgumentException("not an LMT")
        val n = d.be16(6)
        val slots = arrayOfNulls<LmtMotion>(n).toMutableList()
        val doc = LmtFile(d.copyOfRange(0, 4), d.be16(4), slots)
        class At(val t: LmtTrack, val ext: Boolean)
        val byOff = HashMap<Int, At>()               // buffer / extremes offset -> its track (for aliases)
        val order = ArrayList<IntArray>()
        for (i in 0 until n) { val o = d.s32(8 + 4 * i); if (o != 0) order.add(intArrayOf(i, o)) }
        val endsAt = HashMap<Int, Int>()
        for ((i, o) in order) {
            val end = FloatArray(8) { d.f32(o + 16 + 4 * it) }
            val groups = ArrayList<LmtGroup>(); val evAt = ArrayList<Int>()
            for (g in 0 until 4) {
                val go = o + 0x30 + g * 0x48
                val remap = IntArray(32) { d.be16(go + 2 * it) }
                val ec = d.s32(go + 0x40); val eo = d.s32(go + 0x44)
                if (ec < 0 || eo + 8L * ec > d.size) throw IllegalArgumentException("LMT motion $i: events outside the file")
                groups.add(LmtGroup(remap, List(ec) { longArrayOf(d.be32(eo + 8 * it), d.be32(eo + 8 * it + 4)) })); evAt.add(eo)
            }
            val toff = d.s32(o); val tc = d.s32(o + 4)
            var pos = toff + tc * TRACK
            val tracks = ArrayList<LmtTrack>()
            for (t in 0 until tc) {
                val a = toff + t * TRACK
                val size = d.s32(a + 8); val off = d.s32(a + 12); val ext = d.s32(a + 32)
                var buf: ByteArray? = null; var ex: ByteArray? = null; var aliasB: LmtTrack? = null; var aliasE: LmtTrack? = null
                var bufAt = -1; var extAt = -1
                if (size != 0) {
                    if (off != pos) {                // points at an earlier identical copy; its own copy is still at pos
                        aliasB = byOff[off]?.takeIf { !it.ext }?.t ?: throw IllegalArgumentException("LMT motion $i track $t: buffer at ${Integer.toHexString(off)} not understood")
                    } else bufAt = pos
                    buf = d.copyOfRange(pos, pos + size); pos += size
                } else if (off != 0) throw IllegalArgumentException("LMT motion $i track $t: offset without size")
                if (ext != 0) {
                    if (ext != pos) aliasE = byOff[ext]?.takeIf { it.ext }?.t ?: throw IllegalArgumentException("LMT motion $i track $t: extremes at ${Integer.toHexString(ext)} not understood")
                    else extAt = pos
                    ex = d.copyOfRange(pos, pos + 32); pos += 32
                }
                val tr = LmtTrack(d.u8(a), d.u8(a + 1), d.u8(a + 2), d.u8(a + 3), d.f32(a + 4), FloatArray(4) { d.f32(a + 16 + 4 * it) }, buf, ex)
                tr.aliasBuf = aliasB; tr.aliasExt = aliasE
                if (bufAt >= 0) byOff[bufAt] = At(tr, false)
                if (extAt >= 0) byOff[extAt] = At(tr, true)
                tracks.add(tr)
            }
            groups.forEachIndexed { g, gr ->
                if (gr.events.isNotEmpty() && evAt[g] != pos) throw IllegalArgumentException("LMT motion $i: events at ${Integer.toHexString(evAt[g])}, expected ${Integer.toHexString(pos)}")
                pos += gr.events.size * 8
            }
            endsAt[i] = pos
            slots[i] = LmtMotion(d.be32(o + 8), d.be32(o + 12), end, groups, tracks)
        }
        // the regions must follow each other: header, motion headers, then each motion's data
        var pos = if (order.isNotEmpty()) (8 + 4 * n + 15) and 15.inv() else 8 + 4 * n
        for ((i, o) in order) { if (o != pos) throw IllegalArgumentException("LMT motion $i: header not in order"); pos += HDR }
        for ((i, o) in order) { if (d.s32(o) != pos) throw IllegalArgumentException("LMT motion $i: track table not in order"); pos = endsAt.getValue(i) }
        if (pos != d.size) throw IllegalArgumentException("LMT: ${d.size - pos} bytes after the last motion")
        return doc
    }

    /** the document as bytes, in the game's layout */
    fun write(doc: LmtFile): ByteArray {
        val n = doc.slots.size; val used = doc.slots.withIndex().filter { it.value != null }.map { it.index to it.value!! }
        var size = if (used.isNotEmpty()) (8 + 4 * n + 15) and 15.inv() else 8 + 4 * n
        val hdrAt = size
        size += used.size * HDR
        for ((_, m) in used) {
            size += m.tracks.size * TRACK
            for (t in m.tracks) size += (t.buf?.size ?: 0) + (if (t.ext != null) 32 else 0)
            for (g in m.groups) size += g.events.size * 8
        }
        val out = ByteArray(size)
        doc.magic.copyInto(out)
        out.put16(4, if (doc.version == 0) 56 else doc.version); out.put16(6, n)
        val bufAt = java.util.IdentityHashMap<LmtTrack, Int>(); val extAt = java.util.IdentityHashMap<LmtTrack, Int>()
        var pos = hdrAt + used.size * HDR
        used.forEachIndexed { k, (i, m) ->
            val o = hdrAt + k * HDR
            out.put32(8 + 4 * i, o)
            out.put32(o, pos); out.put32(o + 4, m.tracks.size); out.put32(o + 8, m.frames); out.put32(o + 12, m.loop)
            for (j in 0 until 8) out.putf32(o + 16 + 4 * j, m.end[j])
            val toff = pos
            pos += m.tracks.size * TRACK
            m.tracks.forEachIndexed { j, t ->
                val a = toff + j * TRACK
                out[a] = t.joint.toByte(); out[a + 1] = t.jtype.toByte(); out[a + 2] = t.usage.toByte(); out[a + 3] = t.type.toByte()
                out.putf32(a + 4, t.weight)
                for (c in 0 until 4) out.putf32(a + 16 + 4 * c, t.ref[c])
                if (t.buf != null && t.buf.isNotEmpty()) {
                    t.buf.copyInto(out, pos); bufAt[t] = pos
                    out.put32(a + 8, t.buf.size); out.put32(a + 12, t.aliasBuf?.let { bufAt[it] } ?: pos)
                    pos += t.buf.size
                }
                if (t.ext != null) {
                    t.ext.copyInto(out, pos); extAt[t] = pos
                    out.put32(a + 32, t.aliasExt?.let { extAt[it] } ?: pos)
                    pos += 32
                }
            }
            m.groups.forEachIndexed { j, g ->
                val go = o + 0x30 + j * 0x48
                for (c in 0 until 32) out.put16(go + 2 * c, g.remap[c])
                out.put32(go + 0x40, g.events.size); out.put32(go + 0x44, if (g.events.isNotEmpty()) pos else 0)
                for ((b, r) in g.events) { out.put32(pos, b); out.put32(pos + 4, r); pos += 8 }
            }
        }
        return out
    }

    // -------------------------------------------------------------------------------------------- key buffers
    private fun extOf(e: ByteArray) = DoubleArray(8) { e.f32(4 * it).toDouble() }

    private fun codes(t: LmtTrack): List<IntArray> {
        val d = t.buf ?: return emptyList(); val out = ArrayList<IntArray>()
        if (!quantised(t.type)) return out
        var p = 0
        while (p < d.size) when (t.type) {
            4 -> { out.add(intArrayOf(d.be16(p), d.be16(p + 2), d.be16(p + 4))); p += 8 }
            5 -> { out.add(intArrayOf(d.u8(p), d.u8(p + 1), d.u8(p + 2))); p += 4 }
            else -> { val x = d.s32(p); out.add(intArrayOf((x ushr 21) and 0x7F, (x ushr 14) and 0x7F, (x ushr 7) and 0x7F, x and 0x7F)); p += 4 }
        }
        return out
    }

    /** a track's keys as the game reads them; legacy: types 4 / 5 / 7 the way Mod Studio up to 1.0.3-beta wrote them */
    fun decode(type: Int, ref: FloatArray, buf: ByteArray?, ext0: ByteArray?, legacy: Boolean = false): List<Key> {
        if (type == 1) return listOf(Key(0, DoubleArray(3) { ref[it].toDouble() }))
        if (type == 2) return listOf(Key(0, DoubleArray(4) { ref[it].toDouble() }))
        val d = buf ?: return emptyList(); val out = ArrayList<Key>()
        val ext = ext0?.let { extOf(it) }
        fun v(c: Int, k: Int) = if (legacy) ext!![4 + k] + ext[k] * c / top(type) else dequant(type, c, ext!![4 + k], ext[k])
        var f = 0L; var p = 0
        while (p < d.size) when (type) {
            3 -> { out.add(Key(f, DoubleArray(3) { d.f32(p + 4 * it).toDouble() })); f += d.be32(p + 12); p += 16 }
            4 -> { out.add(Key(f, DoubleArray(3) { v(d.be16(p + 2 * it), it) })); f += d.be16(p + 6); p += 8 }
            5 -> { out.add(Key(f, DoubleArray(3) { v(d.u8(p + it), it) })); f += d.u8(p + 3); p += 4 }
            6 -> {
                val hi = d.s32(p); val lo = d.s32(p + 4)
                val c = intArrayOf((hi ushr 10) and 0x3FFF, ((hi and 0x3FF) shl 4) or (lo ushr 28), (lo ushr 14) and 0x3FFF, lo and 0x3FFF)
                out.add(Key(f, DoubleArray(4) { (if (c[it] and 0x2000 != 0) c[it] - 0x4000 else c[it]) / 4096.0 })); f += hi ushr 24; p += 8
            }
            7 -> { val x = d.s32(p); out.add(Key(f, DoubleArray(4) { v((x ushr (21 - 7 * it)) and 0x7F, it) })); f += x ushr 28; p += 4 }
            else -> throw IllegalArgumentException("LMT buffer type $type")
        }
        return out
    }

    /** keys -> (buffer, extremes) of type 4 / 5 / 7, the exact inverse of decode (lmtdoc.js quantizeKeys) */
    fun quantize(type: Int, keys: List<Key>): Pair<ByteArray, ByteArray> {
        require(quantised(type)) { "LMT buffer type $type" }
        val n = keys[0].v.size; val lo = DoubleArray(4); val hi = DoubleArray(4)
        for (k in 0 until n) { lo[k] = keys.minOf { it.v[k] }; hi[k] = keys.maxOf { it.v[k] } }
        val ext = ByteArray(32)
        for (k in 0 until 4) { ext.putf32(4 * k, hi[k] - lo[k]); ext.putf32(16 + 4 * k, lo[k]) }
        // the stored (f32) extremes are what the game decodes with
        val e = extOf(ext); val span = span(type)
        fun q(v: Double, k: Int) = QBIAS + (if (e[k] > 0) maxOf(0, minOf(span, JsMath.roundI((v - e[4 + k]) / e[k] * span))) else 0)
        val size = if (type == 4) 8 else 4
        val buf = ByteArray(size * keys.size)
        keys.forEachIndexed { i, key ->
            val p = i * size; val v = key.v; val d = if (i + 1 < keys.size) keys[i + 1].frame - key.frame else 0
            if (!(d >= 0 && d <= MAX_GAP.getValue(type))) throw IllegalArgumentException("LMT type $type: $d frames between keys")
            when (type) {
                4 -> { for (k in 0 until 3) buf.put16(p + 2 * k, q(v[k], k)); buf.put16(p + 6, d.toInt()) }
                5 -> { for (k in 0 until 3) buf[p + k] = q(v[k], k).toByte(); buf[p + 3] = d.toByte() }
                else -> buf.put32(p, (d.toInt() shl 28) or (q(v[0], 0) shl 21) or (q(v[1], 1) shl 14) or (q(v[2], 2) shl 7) or q(v[3], 3))
            }
        }
        return buf to ext
    }

    // -------------------------------------------------------------------------------------------- old motions
    /** a track written by Mod Studio up to 1.0.3-beta: it has a code below 8, which the game's own files never do */
    fun legacyCoded(t: LmtTrack) = quantised(t.type) && t.buf != null && codes(t).any { c -> c.any { it < QBIAS } }

    class Repaired(val bytes: ByteArray?, val tracks: Int, val motions: Int)
    /** every such track with the values the old encoder meant, written as the game reads them; the rest keeps its bytes */
    fun repair(d: ByteArray): Repaired {
        val doc = read(d)
        var tracks = 0; var motions = 0
        for (m in doc.slots) {
            if (m == null) continue
            var n = 0
            m.tracks = m.tracks.mapTo(ArrayList()) { t ->
                if (!legacyCoded(t)) t else {
                    n++
                    val (buf, ext) = quantize(t.type, decode(t.type, t.ref, t.buf, t.ext, legacy = true))
                    LmtTrack(t.joint, t.jtype, t.usage, t.type, t.weight, t.ref.copyOf(), buf, ext)
                }
            }
            if (n > 0) { tracks += n; motions++ }
        }
        if (tracks == 0) return Repaired(null, 0, 0)
        val bytes = write(doc)
        read(bytes)
        return Repaired(bytes, tracks, motions)
    }

    class RepairedMember(val member: Member, val tracks: Int, val motions: Int)
    /** repair() on every motion file of an ARC, in place */
    fun repairArc(arc: Arc): List<RepairedMember> {
        val out = ArrayList<RepairedMember>()
        for (m in arc.members) {
            if (m.type != ArcTypes.LMT) continue
            val r = try { repair(m.data) } catch (e: RuntimeException) { continue }      // not an LMT this code reads: left alone
            if (r.bytes != null) { m.setData(r.bytes); out.add(RepairedMember(m, r.tracks, r.motions)) }
        }
        return out
    }
}
