// Byte helpers shared by the format code (port of docs/modstudio/js/bin.js). Game data is big-endian.
package io.github.dezer04.sb3umodstudio.core

import java.security.MessageDigest

fun ByteArray.u8(o: Int): Int = this[o].toInt() and 0xFF
fun ByteArray.be16(o: Int): Int = (u8(o) shl 8) or u8(o + 1)
/** unsigned 32-bit value as a Long (JS `be32` returns an unsigned number) */
fun ByteArray.be32(o: Int): Long = s32(o).toLong() and 0xFFFFFFFFL
/** 32 bits as an Int (offsets, counts; JS `s32` / `be32(..) | 0`) */
fun ByteArray.s32(o: Int): Int = (u8(o) shl 24) or (u8(o + 1) shl 16) or (u8(o + 2) shl 8) or u8(o + 3)
fun ByteArray.s16(o: Int): Int = (be16(o) shl 16) shr 16
fun ByteArray.s8(o: Int): Int = this[o].toInt()
fun ByteArray.f32(o: Int): Float = java.lang.Float.intBitsToFloat(s32(o))

fun ByteArray.put16(o: Int, v: Int) { this[o] = (v ushr 8).toByte(); this[o + 1] = v.toByte() }
fun ByteArray.put32(o: Int, v: Int) {
    this[o] = (v ushr 24).toByte(); this[o + 1] = (v ushr 16).toByte(); this[o + 2] = (v ushr 8).toByte(); this[o + 3] = v.toByte()
}
fun ByteArray.put32(o: Int, v: Long) = put32(o, v.toInt())
fun ByteArray.putf32(o: Int, v: Float) = put32(o, java.lang.Float.floatToRawIntBits(v))
fun ByteArray.putf32(o: Int, v: Double) = putf32(o, v.toFloat())

/** zero-terminated latin-1 string at o */
fun ByteArray.cstr(o: Int, end: Int = size): String {
    if (o > size && Guard.strict) throw Outside(o.toLong(), 0, size.toLong())
    var e = o
    while (e < end && this[e].toInt() != 0) e++
    val sb = StringBuilder(e - o)
    for (i in o until e) sb.append((this[i].toInt() and 0xFF).toChar())
    return sb.toString()
}

fun latin1(s: String): ByteArray = ByteArray(s.length) { (s[it].code and 0xFF).toByte() }
fun latin1Str(b: ByteArray, from: Int = 0, to: Int = b.size): String {
    val sb = StringBuilder(to - from)
    for (i in from until to) sb.append((b[i].toInt() and 0xFF).toChar())
    return sb.toString()
}

private val HEX = "0123456789abcdef".toCharArray()
fun hex(b: ByteArray): String {
    val c = CharArray(b.size * 2)
    for (i in b.indices) { val v = b[i].toInt() and 0xFF; c[2 * i] = HEX[v ushr 4]; c[2 * i + 1] = HEX[v and 15] }
    return String(c)
}
fun hex8(v: Long): String = java.lang.Long.toHexString(v and 0xFFFFFFFFL).padStart(8, '0')
fun hex8(v: Int): String = hex8(v.toLong())

fun concat(parts: List<ByteArray>): ByteArray {
    val out = ByteArray(parts.sumOf { it.size })
    var o = 0
    for (p in parts) { p.copyInto(out, o); o += p.size }
    return out
}

fun equalBytes(a: ByteArray?, b: ByteArray?): Boolean = a === b || (a != null && b != null && a.contentEquals(b))

fun sha1Hex(b: ByteArray): String = hex(MessageDigest.getInstance("SHA-1").digest(b))
fun sha256Hex(b: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(b))
fun sha256Hex(s: String): String = sha256Hex(s.toByteArray(Charsets.UTF_8))

fun ByteArray.sub(from: Int, to: Int): ByteArray = copyOfRange(from, to)

/** Growable byte buffer for writers (bin.js ByteWriter). */
class ByteWriter(n: Int = 1024) {
    var b = ByteArray(maxOf(1, n)); private set
    var n = 0; private set
    private fun need(k: Int) {
        if (n + k <= b.size) return
        var m = b.size * 2
        while (m < n + k) m *= 2
        b = b.copyOf(m)
    }
    fun u8(v: Int) { need(1); b[n++] = v.toByte() }
    fun bytes(a: ByteArray, from: Int = 0, to: Int = a.size) { need(to - from); a.copyInto(b, n, from, to); n += to - from }
    /** RFC 3284 base-128, most significant group first */
    fun varint(v0: Long) {
        var v = v0
        val tmp = ArrayList<Int>()
        tmp.add((v and 0x7f).toInt())
        v /= 128
        while (v > 0) { tmp.add(0x80 or (v and 0x7f).toInt()); v /= 128 }
        for (i in tmp.indices.reversed()) u8(tmp[i])
    }
    fun varint(v: Int) = varint(v.toLong())
    fun result(): ByteArray = b.copyOf(n)
}

/** little-endian bytes of typed arrays (what a JS Float32Array / Float64Array / Uint16Array buffer holds on the PC) */
object LE {
    fun f32(a: FloatArray): ByteArray {
        val out = ByteArray(a.size * 4)
        for (i in a.indices) { val v = java.lang.Float.floatToRawIntBits(a[i]); out[4 * i] = v.toByte(); out[4 * i + 1] = (v ushr 8).toByte(); out[4 * i + 2] = (v ushr 16).toByte(); out[4 * i + 3] = (v ushr 24).toByte() }
        return out
    }
    fun f64(a: DoubleArray): ByteArray {
        val out = ByteArray(a.size * 8)
        for (i in a.indices) { val v = java.lang.Double.doubleToRawLongBits(a[i]); for (k in 0 until 8) out[8 * i + k] = (v ushr (8 * k)).toByte() }
        return out
    }
    fun u16(a: IntArray): ByteArray {
        val out = ByteArray(a.size * 2)
        for (i in a.indices) { out[2 * i] = a[i].toByte(); out[2 * i + 1] = (a[i] ushr 8).toByte() }
        return out
    }
    fun u32(a: IntArray): ByteArray {
        val out = ByteArray(a.size * 4)
        for (i in a.indices) { val v = a[i]; out[4 * i] = v.toByte(); out[4 * i + 1] = (v ushr 8).toByte(); out[4 * i + 2] = (v ushr 16).toByte(); out[4 * i + 3] = (v ushr 24).toByte() }
        return out
    }
}
