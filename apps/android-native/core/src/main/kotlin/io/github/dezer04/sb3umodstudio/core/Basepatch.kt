// The translation's files for the base (port of basepatch.js): reads a launcher .patch (SB3UPAT1,
// tools/u_make_patch.py) and rebuilds only the files a feature needs, from the player's own original game, skipping
// every other payload without reading it into memory.
//   "SB3UPAT1", u32 header length + JSON header, then per file: u16 out path ("S3HJ08/nativeWii/..." or
//   "Textures/..."), u16 disc path ("files/nativeWii/..."), u8 kind (0 VCDIFF against the original, 1 whole), u32 src
//   size, 20 src sha1, u32 dst size, 20 dst sha1, u32 payload size + zlib payload
package io.github.dezer04.sb3umodstudio.core

import java.io.BufferedInputStream
import java.io.EOFException
import java.io.InputStream

object Basepatch {
    private class Reader(input: InputStream) {
        private val s = BufferedInputStream(input, 1 shl 20)
        fun bytes(n: Int): ByteArray {
            val b = ByteArray(n); var o = 0
            while (o < n) { val k = s.read(b, o, n - o); if (k < 0) throw IllegalArgumentException("File .patch terpotong."); o += k }
            return b
        }
        fun skip(n0: Long) {
            var n = n0
            while (n > 0) {
                val k = s.skip(n)
                if (k <= 0) { if (s.read() < 0) throw IllegalArgumentException("File .patch terpotong."); n-- } else n -= k
            }
        }
        fun u8() = bytes(1)[0].toInt() and 0xFF
        fun u16() = bytes(2).be16(0)
        fun u32() = bytes(4).be32(0)
        fun text(n: Int) = String(bytes(n), Charsets.UTF_8)
        fun close() = s.close()
    }

    /** the patch's header: format, game, id, name, version, files, ... */
    @Suppress("UNCHECKED_CAST")
    fun readHeader(input: InputStream): Map<String, Any?> {
        val r = Reader(input)
        try {
            if (r.text(8) != "SB3UPAT1") throw IllegalArgumentException("Ini bukan file .patch SB3Utage.")
            return Json.parse(r.text(r.u32().toInt())) as Map<String, Any?>
        } finally { r.close() }
    }

    /** disc path "nativeWii/..." -> bytes, for the `needed` paths the patch changes */
    @Suppress("UNCHECKED_CAST")
    fun readTranslationPatch(input: InputStream, needed: Collection<String>, game: Game, onProgress: ((Int, Int) -> Unit)? = null): LinkedHashMap<String, ByteArray> {
        val r = Reader(input)
        try {
            if (r.text(8) != "SB3UPAT1") throw IllegalArgumentException("Ini bukan file .patch SB3Utage.")
            val header = Json.parse(r.text(r.u32().toInt())) as Map<String, Any?>
            if (header["game"] != "S3HJ08") throw IllegalArgumentException("Patch ini bukan untuk S3HJ08.")
            val format = (header["format"] as? Number)?.toDouble() ?: Double.NaN
            if (!(format >= 1 && format <= 2)) throw IllegalArgumentException("Pakai patch lengkap (bukan patch update kecil).")
            val want = needed.map { "S3HJ08/$it" }.toHashSet()
            val out = LinkedHashMap<String, ByteArray>()
            val files = (header["files"] as Number).toInt()
            var i = 0
            while (i < files && out.size < want.size) {
                val o = r.text(r.u16()); val disc = r.text(r.u16())
                val kind = r.u8(); val srcSize = r.u32(); val srcSha = hex(r.bytes(20))
                val dstSize = r.u32(); val dstSha = hex(r.bytes(20)); val n = r.u32()
                if (o !in want) { r.skip(n); if (onProgress != null && i % 200 == 0) onProgress(i, files); i++; continue }
                val payload = Fflate.unzlib(r.bytes(n.toInt()))
                var res = payload
                if (kind == 0) {
                    val src = game.read(disc.removePrefix("files/"))
                    if (src == null || src.size.toLong() != srcSize || sha1Hex(src) != srcSha) throw IllegalArgumentException("File game berbeda dari disc asli: $disc")
                    res = Vcdiff.decode(src, payload, dstSize.toInt())
                }
                if (res.size.toLong() != dstSize || sha1Hex(res) != dstSha) throw IllegalArgumentException("Hasil patch tidak cocok: $o")
                out[o.substring("S3HJ08/".length)] = res
                i++
            }
            return out
        } catch (e: EOFException) { throw IllegalArgumentException("File .patch terpotong.") }
        finally { r.close() }
    }
}
