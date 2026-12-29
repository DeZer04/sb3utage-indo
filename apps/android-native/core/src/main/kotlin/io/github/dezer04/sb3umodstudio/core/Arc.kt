// MT Framework ARC v7 (Wii, big-endian), member level (port of arc.js; the same rules as tools/sb3umod/mtarc.py).
//   header "\0CRA" u16 version u16 count; entry name[64] u32 type u32 stored size u32 (size << 3 | flags) u32 offset
// Members keep their stored stream until their data is replaced; a rebuilt ARC has no padding.
package io.github.dezer04.sb3umodstudio.core

object ArcTypes {
    const val RMD = 0x58a15856
    const val TEX = 0x241f5deb
    const val PLT = 0x619cf7e7
    const val LMT = 0x76820d81
    const val EFL = 0x6d5ae854
    const val MEF = 0x052cce4e
    const val XFS = 0x006f4d08
    const val ARCS = 0x73850d05
    const val ECO = 0x76042fd2
    const val EAN = 0x4e397417
    const val E2D = 0x276de8b7
    val NAMES = mapOf(RMD to "RMD", TEX to "TEX", PLT to "PLT", LMT to "LMT", EFL to "EFL", MEF to "MEF", XFS to "XFS", ARCS to "ARCS",
        ECO to "ECO", EAN to "EAN", E2D to "E2D")
}

/** a piece of the player's own disc: file, member, type (8 hex digits) */
class DiscRef(val path: String, val member: String, val type: String)

class Member(val name: String, type: Int, var flags: Int, data: ByteArray? = null, raw: ByteArray? = null, size: Int = -1) {
    val type: Int = type
    var raw: ByteArray? = raw; private set
    private var _data: ByteArray? = data
    var size: Int = data?.size ?: size; private set
    /** the same bytes lie on the player's disc: a package names them (`copy`) and doesn't carry them */
    var disc: DiscRef? = null

    val key: String get() = name + ":" + hex8(type)
    val data: ByteArray get() {
        _data?.let { return it }
        val d = inflateMember(raw!!, size, name)
        _data = d
        return d
    }
    fun setData(d: ByteArray, flags: Int? = null) { _data = d; size = d.size; raw = null; if (flags != null) this.flags = flags }
    val short: String get() = name.substringAfterLast('\\')
    /** a copy sharing the stored stream / data (weapons.js and history snapshots) */
    fun copy(): Member = if (raw != null) Member(name, type, flags, raw = raw, size = size) else Member(name, type, flags, data = data)
    /** a copy sharing every field, the inflated data too (history.js cloneArc: Object.assign of the member) */
    fun snapshot(): Member = Member(name, type, flags, data = _data, raw = raw, size = size).also { it.disc = disc }
    /** what the member's content is now, by identity: its stored stream until replaced, then its data (history.js diff) */
    val ref: Any? get() = raw ?: _data
}

fun inflateMember(raw: ByteArray, size: Int, name: String = "?"): ByteArray {
    val zl = raw.size >= 2 && raw.u8(0) == 0x78 && ((raw.u8(0) shl 8) or raw.u8(1)) % 31 == 0
    if (raw.size == size && !zl) return raw
    val d = try { Fflate.unzlib(raw, size) } catch (e: Exception) {
        if (raw.size == size) return raw
        throw IllegalArgumentException("ARC member $name: stream is not zlib")
    }
    if (d.size != size) throw IllegalArgumentException("ARC member $name: ${d.size} bytes inflated, table says $size")
    return d
}

class Arc(var version: Int = 7, val members: MutableList<Member> = ArrayList()) {
    fun find(name: String, type: Int): Int = members.indexOfFirst { it.name == name && it.type == type }
    fun get(name: String, type: Int): Member? { val i = find(name, type); return if (i >= 0) members[i] else null }
    fun byKey(key: String): Member? = members.firstOrNull { it.key == key }

    fun build(level: Int = 6): ByteArray {
        val cnt = members.size
        val streams = members.map { it.raw ?: Fflate.zlib(it.data, level) }
        var total = 8 + cnt * 80
        for (s in streams) total += s.size
        val out = ByteArray(total)
        out[1] = 0x43; out[2] = 0x52; out[3] = 0x41
        out.put16(4, version); out.put16(6, cnt)
        var off = 8 + cnt * 80
        members.forEachIndexed { i, m ->
            val o = 8 + i * 80
            val nm = latin1(m.name)
            if (nm.size >= 64) throw IllegalArgumentException("member name too long: ${m.name}")
            nm.copyInto(out, o)
            out.put32(o + 64, m.type); out.put32(o + 68, streams[i].size)
            out.put32(o + 72, (m.size shl 3) or (m.flags and 7)); out.put32(o + 76, off)
            streams[i].copyInto(out, off); off += streams[i].size
        }
        return out
    }

    /** a copy with its own member list (members shared until their data is replaced) */
    fun copy(): Arc = Arc(version, members.mapTo(ArrayList()) { it.copy() })
    /** the same with the inflated data shared too: what the ARC was before a change (history.js cloneArc) */
    fun snapshot(): Arc = Arc(version, members.mapTo(ArrayList()) { it.snapshot() })

    companion object {
        fun isArc(d: ByteArray) = d.size >= 8 && d[0].toInt() == 0 && d[1].toInt() == 0x43 && d[2].toInt() == 0x52 && d[3].toInt() == 0x41

        fun parse(d: ByteArray): Arc {
            if (!isArc(d)) throw IllegalArgumentException("not an MT ARC")
            val ver = d.be16(4); val cnt = d.be16(6)
            val ms = ArrayList<Member>(cnt)
            for (i in 0 until cnt) {
                val o = 8 + i * 80
                val name = d.cstr(o, o + 64)
                val type = d.s32(o + 64); val cs = d.s32(o + 68); val ds = d.s32(o + 72); val off = d.s32(o + 76)
                if (off.toLong() + cs > d.size) throw IllegalArgumentException("ARC member $name: past the end of the file")
                ms.add(Member(name, type, ds and 7, raw = d.copyOfRange(off, off + cs), size = ds ushr 3))
            }
            return Arc(ver, ms)
        }

        /** the entry table only (header + entries): [name, type, size] rows, as game.heads() gives them */
        fun headRows(d: ByteArray): List<Triple<String, Int, Int>> {
            if (!isArc(d)) return emptyList()
            val cnt = d.be16(6)
            return (0 until cnt).filter { 8 + it * 80 + 80 <= d.size }.map {
                val o = 8 + it * 80
                Triple(d.cstr(o, o + 64), d.s32(o + 64), d.s32(o + 72) ushr 3)
            }
        }
    }
}
