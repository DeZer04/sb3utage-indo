// Reads WAV files (whole numbers of 8 to 32 bits, 32 and 64 bit floats) piece by piece, the same on every phone: what the
// phone's own decoders make of 24 bit and float files differs between Android versions. Everything else in a RIFF file
// (ADPCM and the like) is left to them.
package io.github.dezer04.sb3umodstudio.core

import java.io.InputStream

object WavIn {
    private const val FRAMES = 4096

    /** gives feed(channels, samples of each, rate) the sound; false = this isn't a WAV file that is read here */
    fun read(input: InputStream, feed: (List<FloatArray>, Int, Int) -> Unit): Boolean {
        val h = ByteArray(12)
        if (full(input, h, 12) < 12 || tag(h, 0) != "RIFF" || tag(h, 8) != "WAVE") return false
        var kind = 0; var ch = 0; var rate = 0; var bits = 0; var block = 0
        val c = ByteArray(8)
        while (full(input, c, 8) == 8) {
            val size = le32(c, 4).toLong() and 0xffffffffL
            if (tag(c, 0) == "fmt ") {
                if (size < 16 || size > 4096) return false
                val f = ByteArray(size.toInt() + (size and 1).toInt()); if (full(input, f, f.size) < size) return false
                kind = le16(f, 0); ch = le16(f, 2); rate = le32(f, 4); block = le16(f, 12); bits = le16(f, 14)
                if (kind == 0xFFFE && size >= 26) kind = le16(f, 24)
            } else if (tag(c, 0) == "data") {
                val bytes = bits / 8
                if (!((kind == 1 && bits in intArrayOf(8, 16, 24, 32)) || (kind == 3 && bits in intArrayOf(32, 64))) || ch !in 1..16 || rate !in 1000..768000 || block != ch * bytes) return false
                // 0 or the highest number: a recorder that never came back to fill it in, the sound goes to the end
                var left = if (size == 0L || size >= 0xfffff000L) Long.MAX_VALUE else size
                val b = ByteArray(FRAMES * block); val x = List(ch) { FloatArray(FRAMES) }
                while (left >= block) {
                    val got = full(input, b, minOf(b.size.toLong(), left - left % block).toInt()); val n = got / block
                    if (n == 0) break
                    for (k in 0 until ch) { val o = x[k]; var at = k * bytes; for (i in 0 until n) { o[i] = sample(b, at, kind, bits); at += block } }
                    feed(x, n, rate); left -= got
                    if (got < b.size) break
                }
                return true
            } else { var left = size + (size and 1); while (left > 0) { val k = input.skip(left); if (k > 0) left -= k else if (input.read() < 0) return false else left-- } }
        }
        return false
    }
    private fun sample(b: ByteArray, p: Int, kind: Int, bits: Int): Float = when {
        kind == 3 && bits == 32 -> clean(Float.fromBits(le32(b, p)))
        kind == 3 -> clean(Double.fromBits((le32(b, p).toLong() and 0xffffffffL) or (le32(b, p + 4).toLong() shl 32)).toFloat())
        bits == 8 -> ((b[p].toInt() and 255) - 128) / 128f
        bits == 16 -> le16(b, p).toShort() / 32768f
        bits == 24 -> (le32s(b, p)) / 8388608f
        else -> le32(b, p) / 2147483648f
    }
    private fun clean(v: Float) = if (v.isNaN() || v.isInfinite()) 0f else v
    private fun le16(b: ByteArray, p: Int) = (b[p].toInt() and 255) or (b[p + 1].toInt() and 255 shl 8)
    private fun le32(b: ByteArray, p: Int) = le16(b, p) or (le16(b, p + 2) shl 16)
    private fun le32s(b: ByteArray, p: Int) = (b[p].toInt() and 255) or (b[p + 1].toInt() and 255 shl 8) or (b[p + 2].toInt() shl 16)
    private fun tag(b: ByteArray, p: Int) = String(b, p, 4, Charsets.ISO_8859_1)
    private fun full(i: InputStream, b: ByteArray, n: Int): Int { var k = 0; while (k < n) { val r = i.read(b, k, n - k); if (r <= 0) break; k += r }; return k }
}
