// The game's streamed sounds (port of dspw.js): DSPW (voice lines, music, cutscene tracks; Nintendo DSP-ADPCM, 4 bits a
// sample) and STRQ, the tables in the ARCs that name them. Reads, decodes and encodes; every header field is written by
// the rule that all files of the original disc keep. Samples live in buffers (an array, or a mapped file on a phone):
// nothing here needs a whole song on the Java heap except the file itself, which has 4 bits a sample.
//
// DSPW, big endian: 00 "DSPW" · 04 1 · 08 file size · 0C 20h · 10/14 loop start / last looped sample (0/0 = no loop) ·
//   18 channels · 1C samples; then per channel a block of ceil16(60h + data): the standard DSP header (samples, nibbles,
//   rate, loop flag, nibble addresses, 8 predictor pairs, first frame byte, the decoder's state at the loop start) and
//   the frames: 8 bytes = 1 header byte (predictor << 4 | shift) + 14 samples of 4 bits.
// STRQ (rSoundStreamRequest, bytes "QRTS"): 08 number of streams · 0C number of requests · 20 offset of the streams
//   (40 bytes each): name offset, file size, samples, channels, loop start, loop end, the two loop byte offsets, rate, 0.
package io.github.dezer04.sb3umodstudio.core

import java.nio.ShortBuffer

object Dspw {
    const val STRQ_TYPE = 0x167dbbff
    const val FRAME = 14
    /** the first bytes of a file that info() needs */
    const val PEEK = 0x80
    private const val HEAD = 0x20
    private const val CH_HEAD = 0x60

    /** both ends are played: the sound jumps from `end` to `start` */
    data class Loop(val start: Long, val end: Long) : JsonValue { override fun toJson() = jo("start" to start, "end" to end) }
    class Info(val size: Long, val samples: Long, val rate: Long, val channels: Long, val loop: Loop?) : JsonValue {
        val seconds: Double get() = if (rate != 0L) samples.toDouble() / rate else 0.0
        override fun toJson() = jo("size" to size, "samples" to samples, "rate" to rate, "channels" to channels, "loop" to loop, "seconds" to seconds)
    }
    class Channel(val at: Int, val samples: Long, val nibbles: Long, val rate: Long, val loop: Int, val fmt: Int, val ls: Long, val le: Long, val ca: Long, val coef: IntArray,
                  val gain: Int, val ps: Int, val y1: Int, val y2: Int, val lps: Int, val ly1: Int, val ly2: Int)
    class File(val bytes: ByteArray, val info: Info, val channels: List<Channel>) {
        fun frame(c: Channel, f: Long): Int = bytes.u8((c.at + CH_HEAD + f * 8).toInt())
        fun decoder(c: Channel) = Decoder(bytes, c.at + CH_HEAD, c.coef, c.y1, c.y2)
    }

    private fun ceil16(n: Long) = (n + 15) and 15L.inv()
    /** nibble address of a sample (each frame of 16 nibbles starts with 2 of header) */
    fun nibble(s: Long): Long = s / FRAME * 16 + 2 + s % FRAME
    fun nibbleCount(n: Long): Long = n / FRAME * 16 + (if (n % FRAME != 0L) n % FRAME + 2 else 0)
    private fun dataSize(n: Long) = (nibbleCount(n) + 1) / 2
    private fun blockSize(n: Long) = ceil16(CH_HEAD + dataSize(n))
    fun size(samples: Long, channels: Long): Long = HEAD + channels * blockSize(samples)

    fun isDspw(b: ByteArray?): Boolean = b != null && b.size >= HEAD + CH_HEAD && b.s32(0) == 0x44535057

    /** what the first 80h bytes say, or null */
    fun info(b: ByteArray?): Info? {
        if (b == null || !isDspw(b)) return null
        return Info(b.be32(8), b.be32(0x1C), b.be32(HEAD + 8), b.be32(0x18), if (b.be16(HEAD + 12) != 0) Loop(b.be32(0x10), b.be32(0x14)) else null)
    }

    /** throws when the file can't be read at all */
    fun read(b: ByteArray): File {
        val info = info(b) ?: throw IllegalArgumentException("Bukan file suara game (DSPW).")
        if (info.channels < 1 || info.channels > 2) throw IllegalArgumentException("Jumlah kanal ${info.channels} tidak dikenal game.")
        if (info.samples == 0L || info.samples > 0x7fffff00L || b.size < size(info.samples, info.channels)) throw IllegalArgumentException("File suara terpotong: isinya lebih pendek dari yang tertulis di awal file.")
        val block = blockSize(info.samples)
        return File(b, info, (0 until info.channels.toInt()).map { c ->
            val o = (HEAD + c * block).toInt()
            Channel(o, b.be32(o), b.be32(o + 4), b.be32(o + 8), b.be16(o + 12), b.be16(o + 14), b.be32(o + 16), b.be32(o + 20), b.be32(o + 24), IntArray(16) { b.s16(o + 0x1C + it * 2) },
                b.be16(o + 60), b.be16(o + 62), b.s16(o + 64), b.s16(o + 66), b.be16(o + 68), b.s16(o + 70), b.s16(o + 72))
        })
    }

    /** the samples of a channel in order, a piece at a time */
    class Decoder(private val d: ByteArray, private val at: Int, private val coef: IntArray, y1: Int = 0, y2: Int = 0) {
        /** the last two samples */
        var y1 = y1; private set
        var y2 = y2; private set
        private var n = 0L
        fun read(out: ShortArray?, off: Int, count: Int) {
            var k = off; var left = count; var p1 = y1; var p2 = y2
            while (left > 0) {
                val f = at + (n / FRAME * 8).toInt(); var i = (n % FRAME).toInt(); val take = minOf(left, FRAME - i); val end = i + take
                val h = d[f].toInt(); val pair = (h shr 4 and 7) * 2; val s = 1 shl (h and 15); val a = coef[pair]; val b = coef[pair + 1]
                while (i < end) {
                    val v = d[f + 1 + (i shr 1)].toInt()
                    val q = if (i and 1 != 0) (v shl 28) shr 28 else (v shl 24) shr 28
                    val y = clamp16((q * s * 2048 + 1024 + a * p1 + b * p2) shr 11)
                    p2 = p1; p1 = y
                    if (out != null) out[k++] = y.toShort()
                    i++
                }
                n += take; left -= take
            }
            y1 = p1; y2 = p2
        }
        fun skip(count: Long) { var left = count; while (left > 0) { val k = minOf(left, 1L shl 20).toInt(); read(null, 0, k); left -= k } }
    }
    private fun clamp16(v: Int) = if (v > 32767) 32767 else if (v < -32768) -32768 else v

    class Sound(val info: Info, val pcm: List<ShortBuffer>)
    /** a whole file; `into(channel, samples)` gives the place for a channel, `step` is asked now and then (it may throw) */
    fun decode(b: ByteArray, into: (Int, Int) -> ShortBuffer = { _, n -> ShortBuffer.allocate(n) }, step: () -> Unit = {}): Sound {
        val d = read(b); val n = d.info.samples.toInt(); val block = ShortArray(FRAME * 1024)
        return Sound(d.info, d.channels.mapIndexed { c, ch ->
            val out = into(c, n).duplicate(); val dec = d.decoder(ch); var i = 0
            out.position(0); out.limit(n)
            while (i < n) { step(); val k = minOf(block.size, n - i); dec.read(block, 0, k); out.put(block, 0, k); i += k }
            out.position(0); out
        })
    }

    /** absolute bulk read (ShortBuffer has one of its own only from API 35 on) */
    private fun ShortBuffer.read(at: Int, out: ShortArray, n: Int) { val d = duplicate(); d.position(at); d.get(out, 0, n) }

    /**
     * Eight predictor pairs for a sound: the best pair of many frames (least squares), grouped into eight by splitting and
     * averaging. The pairs go into the header; each frame picks the one that fits it best.
     */
    fun predictors(pcm: ShortBuffer): IntArray {
        val size = pcm.limit(); val frames = size / FRAME; val step = maxOf(1, frames / 24000)
        val V = DoubleArray(5 * (frames / step + 1)); var count = 0
        val x = ShortArray(FRAME + 2)
        var f = 1
        while (f < frames) {
            pcm.read(f * FRAME - 2, x, FRAME + 2)
            var r00 = 0L; var r01 = 0L; var r11 = 0L; var p0 = 0L; var p1 = 0L; var e = 0L
            for (i in 2 until FRAME + 2) {
                val v = x[i].toLong(); val a = x[i - 1].toLong(); val b = x[i - 2].toLong()
                r00 += a * a; r01 += a * b; r11 += b * b; p0 += v * a; p1 += v * b; e += v * v
            }
            if (e >= FRAME * 100) {                                                              // near silence says nothing
                val o = 5 * count++; val q = e.toDouble()
                V[o] = r00 / q; V[o + 1] = r01 / q; V[o + 2] = r11 / q; V[o + 3] = p0 / q; V[o + 4] = p1 / q
            }
            f += step
        }
        val out = IntArray(16)
        if (count == 0) return out
        fun solve(s: DoubleArray, o: Int, w: Double): DoubleArray {
            val g = 1e-4 * (s[o] + s[o + 2]) + 1e-9 * w; val A = s[o] + g; val C = s[o + 2] + g; val det = A * C - s[o + 1] * s[o + 1]
            return if (det > 0) doubleArrayOf((s[o + 3] * C - s[o + 4] * s[o + 1]) / det, (s[o + 4] * A - s[o + 3] * s[o + 1]) / det) else doubleArrayOf(0.0, 0.0)
        }
        val sum = DoubleArray(5)
        for (k in 0 until count) for (i in 0 until 5) sum[i] += V[5 * k + i]
        var C = listOf(solve(sum, 0, count.toDouble()))
        while (C.size < 8) {
            C = C.flatMap { (a, b) -> listOf(doubleArrayOf(a * 1.02 + 0.01, b * 1.02 - 0.01), doubleArrayOf(a * 0.98 - 0.01, b * 0.98 + 0.01)) }
            for (round in 0 until 12) {
                val n = C.size; val S = DoubleArray(6 * n); val ca = DoubleArray(n) { C[it][0] }; val cb = DoubleArray(n) { C[it][1] }
                for (k in 0 until count) {
                    val o = 5 * k; val s0 = V[o]; val s1 = V[o + 1]; val s2 = V[o + 2]; val s3 = V[o + 3]; val s4 = V[o + 4]
                    var best = 0; var m = Double.POSITIVE_INFINITY
                    for (i in 0 until n) {
                        val a = ca[i]; val b = cb[i]; val e = a * a * s0 + 2 * a * b * s1 + b * b * s2 - 2 * (a * s3 + b * s4)
                        if (e < m) { m = e; best = i }
                    }
                    val t = 6 * best
                    S[t] += s0; S[t + 1] += s1; S[t + 2] += s2; S[t + 3] += s3; S[t + 4] += s4; S[t + 5]++
                }
                C = List(n) { i -> if (S[6 * i + 5] != 0.0) solve(S, 6 * i, S[6 * i + 5]) else C[i] }
            }
        }
        for (i in 0 until 8) for (k in 0 until 2) out[2 * i + k] = maxOf(-16383.0, minOf(16383.0, JsMath.round(C[i][k] * 2048))).toInt()
        return out
    }

    class Encoded(val coef: IntArray, val data: ByteArray)
    /** frames between two calls of `step` (which gets the share done, 0..1, and may throw to stop) */
    private const val STEP = 2048
    fun encodeChannel(pcm: ShortBuffer, coef: IntArray = predictors(pcm), step: (Double) -> Unit = {}): Encoded {
        val size = pcm.limit(); val frames = ((size.toLong() + FRAME - 1) / FRAME).toInt(); val data = ByteArray(frames * 8)
        val piece = ShortArray(STEP * FRAME); val x = IntArray(FRAME); val x2048 = IntArray(FRAME)
        var q = IntArray(FRAME); var best = IntArray(FRAME)
        var y1 = 0; var y2 = 0
        for (f in 0 until frames) {
            val r0 = f % STEP
            if (r0 == 0) { if (f != 0) step(f.toDouble() / frames); val at = f * FRAME; pcm.read(at, piece, minOf(piece.size, size - at)) }
            val n = minOf(FRAME, size - f * FRAME)
            for (i in 0 until n) { val v = piece[r0 * FRAME + i].toInt(); x[i] = v; x2048[i] = v * 2048 }
            var m = Long.MAX_VALUE; var bk = 0; var bs = 0; var b1 = 0; var b2 = 0
            for (k in 0 until 8) {
                val a = coef[k * 2]; val b = coef[k * 2 + 1]
                // the smallest shift that can hold this frame's error with this pair, and its neighbours
                var top = 0; var p = y1; var r = y2
                for (i in 0 until n) { val v = x[i]; val e = v - ((a * p + b * r) shr 11); val d = if (e < 0) -e else e; if (d > top) top = d; r = p; p = v }
                var s0 = 0
                while (s0 < 12 && 2 * top > 15 shl s0) s0++
                var s = if (s0 > 0) s0 - 1 else 0; val last = if (s0 < 12) s0 + 1 else 12
                while (s <= last) {
                    val sh = 11 + s; val half = 1 shl (sh - 1)
                    var e = 0L; var i = 0
                    p = y1; r = y2
                    while (i < n) {
                        val w = a * p + b * r
                        var v = (x2048[i] - w + half) shr sh                    // round half up, as Math.round
                        v = if (v > 7) 7 else if (v < -8) -8 else v
                        var y = ((v shl sh) + 1024 + w) shr 11
                        y = if (y > 32767) 32767 else if (y < -32768) -32768 else y
                        val d = (x[i] - y).toLong()
                        e += d * d
                        q[i] = v; r = p; p = y; i++
                        if (e >= m) break
                    }
                    if (e < m) {
                        while (i < FRAME) { val w = a * p + b * r; q[i++] = 0; r = p; p = clamp16((1024 + w) shr 11) }
                        m = e; bk = k; bs = s; b1 = p; b2 = r
                        val t = best; best = q; q = t
                    }
                    s++
                }
            }
            val o = f * 8
            data[o] = (bk shl 4 or bs).toByte()
            for (i in 0 until 7) data[o + 1 + i] = ((best[i * 2] and 15) shl 4 or (best[i * 2 + 1] and 15)).toByte()
            y1 = b1; y2 = b2
        }
        return Encoded(coef, data)
    }

    /** a whole file from encoded channels. loop.end = the last sample that is played */
    fun write(samples: Long, rate: Long, loop: Loop?, channels: List<Encoded>): ByteArray {
        if (loop != null && !(loop.start >= 0 && loop.end > loop.start && loop.end < samples)) throw IllegalArgumentException("Titik ulang di luar suara.")
        val block = blockSize(samples); val size = size(samples, channels.size.toLong()); val b = ByteArray(Math.toIntExact(size))
        b.put32(0, 0x44535057); b.put32(4, 1); b.put32(8, size); b.put32(12, HEAD)
        if (loop != null) { b.put32(0x10, loop.start); b.put32(0x14, loop.end) }
        b.put32(0x18, channels.size); b.put32(0x1C, samples)
        channels.forEachIndexed { c, e ->
            val o = (HEAD + c * block).toInt()
            b.put32(o, samples); b.put32(o + 4, nibbleCount(samples)); b.put32(o + 8, rate)
            b.put16(o + 12, if (loop != null) 1 else 0)
            b.put32(o + 16, if (loop != null) nibble(loop.start) else 2L); b.put32(o + 20, nibble(loop?.end ?: (samples - 1))); b.put32(o + 24, 2)
            for (i in 0 until 16) b.put16(o + 0x1C + i * 2, e.coef[i] and 0xFFFF)
            b.put16(o + 62, e.data[0].toInt() and 0xFF)
            if (loop != null) {                                  // the decoder's state when it jumps back: that frame's header, the two samples before
                val before = Decoder(e.data, 0, e.coef); before.skip(loop.start)
                b.put16(o + 68, e.data[(loop.start / FRAME * 8).toInt()].toInt() and 0xFF)
                b.put16(o + 70, (if (loop.start > 0) before.y1 else 0) and 0xFFFF)
                b.put16(o + 72, (if (loop.start > 1) before.y2 else 0) and 0xFFFF)
            }
            e.data.copyInto(b, o + CH_HEAD, 0, dataSize(samples).toInt())
        }
        return b
    }

    private fun sameSamples(a: ShortBuffer, b: ShortBuffer): Boolean {
        if (a === b) return true
        val x = ShortArray(1 shl 14); val y = ShortArray(1 shl 14); val n = a.limit(); var i = 0
        while (i < n) { val k = minOf(x.size, n - i); a.read(i, x, k); b.read(i, y, k); for (j in 0 until k) if (x[j] != y[j]) return false; i += k }
        return true
    }
    /**
     * Encode sound, one buffer of the same length per channel. A second channel is worked on by a thread of its own; `step`
     * is only called on the caller's thread, with the share done, and stops the work when it throws.
     */
    fun encode(pcm: List<ShortBuffer>, rate: Long, loop: Loop? = null, step: (Double) -> Unit = {}): ByteArray {
        val samples = pcm[0].limit()
        if (samples == 0) throw IllegalArgumentException("Suara kosong.")
        val one = pcm.size == 1 || sameSamples(pcm[0], pcm[1])                                   // mono in both channels
        if (one) { val e = encodeChannel(pcm[0], step = step); return write(samples.toLong(), rate, loop, pcm.map { e }) }
        val done = DoubleArray(pcm.size); val out = arrayOfNulls<Encoded>(pcm.size); var error: Throwable? = null; var stop = false; val lock = Object(); var left = pcm.size
        val threads = pcm.mapIndexed { c, x ->
            Thread({
                try { val e = encodeChannel(x) { v -> synchronized(lock) { if (stop) throw java.util.concurrent.CancellationException(); done[c] = v; lock.notifyAll() } }; synchronized(lock) { out[c] = e; done[c] = 1.0 } }
                catch (e: Throwable) { synchronized(lock) { if (error == null) error = e; stop = true } }
                finally { synchronized(lock) { left--; lock.notifyAll() } }
            }, "suara-$c").also { it.isDaemon = true; it.start() }
        }
        try {
            while (true) {
                val v = synchronized(lock) { if (left > 0) lock.wait(100); if (left == 0) -1.0 else done.sum() / done.size }
                if (v < 0) break
                step(v)
            }
        } catch (e: Throwable) { synchronized(lock) { stop = true }; for (t in threads) t.join(); throw e }
        error?.let { throw it }
        return write(samples.toLong(), rate, loop, out.map { it!! })
    }

    /** listen to a file as the game will: how far (dB) is it from what went in? */
    fun snr(file: ByteArray, pcm: List<ShortBuffer>): Double {
        val d = read(file); val x = ShortArray(FRAME * 1024); val y = ShortArray(FRAME * 1024); var s = 0L; var e = 0L
        for ((c, ch) in d.channels.withIndex()) {
            val dec = d.decoder(ch); val n = pcm[c].limit(); var i = 0
            while (i < n) { val k = minOf(x.size, n - i); pcm[c].read(i, x, k); dec.read(y, 0, k); for (j in 0 until k) { val v = x[j].toLong(); val q = v - y[j]; s += v * v; e += q * q }; i += k }
        }
        return if (s != 0L) 10 * StrictMath.log10(s.toDouble() / maxOf(e, 1L)) else 99.0
    }

    class Fault(val level: String, val code: String, val text: String)
    /**
     * Does the file keep the rules of the originals? `crash` = the game would read outside the file or decode with a wrong
     * state.
     */
    fun check(b: ByteArray): List<Fault> {
        val out = ArrayList<Fault>()
        fun bad(code: String, text: String, level: String = "crash") { out.add(Fault(level, code, text)) }
        val d = try { read(b) } catch (e: IllegalArgumentException) { bad("SUARA_RUSAK", e.message!!); return out }
        val info = d.info; val samples = info.samples; val loop = info.loop
        if (info.size != b.size.toLong() || b.size.toLong() != size(samples, info.channels)) bad("SUARA_UKURAN", "ukuran file ${b.size} B tidak cocok dengan isinya (seharusnya ${size(samples, info.channels)} B)")
        if (b.s32(4) != 1 || b.s32(12) != HEAD) bad("SUARA_KEPALA", "awal file tidak seperti buatan game")
        if (loop == null && (b.s32(0x10) != 0 || b.s32(0x14) != 0)) bad("SUARA_ULANG", "awal file menyebut titik ulang, tapi suaranya tidak ditandai berulang")
        for ((i, c) in d.channels.withIndex()) {
            val w = if (info.channels > 1) "kanal ${i + 1}: " else ""
            if (c.samples != samples || c.nibbles != nibbleCount(samples)) bad("SUARA_PANJANG", w + "panjang di awal kanal tidak cocok")
            if (c.rate != info.rate || c.rate < 4000 || c.rate > 48000) bad("SUARA_RATE", w + "kecepatan sampel ${c.rate} Hz tidak bisa dipakai")
            if (c.ca != 2L || c.gain != 0 || c.fmt != 0 || c.y1 != 0 || c.y2 != 0 || c.ps != d.frame(c, 0)) bad("SUARA_KEPALA", w + "keterangan ADPCM tidak seperti buatan game", "risk")
            if ((c.loop != 0) != (loop != null)) bad("SUARA_ULANG", w + "tanda ulang berbeda antar kanal")
            else if (loop != null) {
                if (!(loop.end > loop.start && loop.end < samples)) { if (i == 0) bad("SUARA_ULANG", "titik ulang di luar suara"); continue }
                val pre = d.decoder(c); pre.skip(loop.start)
                if (c.ls != nibble(loop.start) || c.le != nibble(loop.end)) bad("SUARA_ULANG", w + "alamat titik ulang salah")
                else if (c.lps != d.frame(c, loop.start / FRAME) || c.ly1 != (if (loop.start > 0) pre.y1 else 0) || c.ly2 != (if (loop.start > 1) pre.y2 else 0))
                    bad("SUARA_SAMBUNGAN", w + "keterangan sambungan ulang salah: terdengar bunyi \"tek\" saat lagu berulang", "risk")
            } else if (c.le != nibble(samples - 1)) bad("SUARA_PANJANG", w + "alamat akhir suara salah")
        }
        return out
    }

    // ------------------------------------------------------------------------------------------------ STRQ
    private const val ROW = 40
    private fun loopByte(s: Long) = s / FRAME * 8 + (if (s % FRAME >= 2) 8 else 0)
    /** the numbers a table holds about a file: size, samples, channels, loop start, loop end, its bytes A and B, rate */
    fun strqValues(info: Info): List<Long> { val l = info.loop
        return listOf(info.size, info.samples, info.channels, l?.start ?: 0L, l?.end ?: 0L, if (l != null) loopByte(l.start) else 0L, if (l != null) loopByte(l.end) else 0L, info.rate) }
    fun isStrq(b: ByteArray?): Boolean = b != null && b.size >= 0x3C && b.s32(0) == 0x51525453 && b.s32(4) == 0x1A
    /** a stream of a table: name = 'sound\stream\...' without extension */
    class Row(val at: Int, val name: String, val values: List<Long>)
    fun readStrq(b: ByteArray): List<Row> {
        if (!isStrq(b)) throw IllegalArgumentException("Tabel suara tidak dikenal.")
        val n = b.be32(8); val at = b.be32(0x20)
        if (at + n * ROW > b.size) throw IllegalArgumentException("Tabel suara terpotong.")
        return (0 until n.toInt()).map { i ->
            val o = at.toInt() + i * ROW; val no = b.be32(o)
            if (no >= b.size) throw IllegalArgumentException("Tabel suara: nama di luar file.")
            Row(o, b.cstr(no.toInt()), List(8) { k -> b.be32(o + 4 + k * 4) })
        }
    }
    private val NAT = Regex("^nativeWii/", RegexOption.IGNORE_CASE)
    private val EXT = Regex("\\.dspw$", RegexOption.IGNORE_CASE)
    /** disc path <-> the name a table uses */
    fun streamName(path: String): String = path.replace(NAT, "").replace(EXT, "").replace('/', '\\')
    fun streamPath(name: String): String = "nativeWii/" + name.replace('\\', '/') + ".dspw"
    /** the table with a stream's numbers set to those of `info`; null when it does not name the stream, the same array when nothing changes */
    fun patchStrq(b: ByteArray, name: String, info: Info): ByteArray? {
        val rows = readStrq(b).filter { it.name.lowercase() == name.lowercase() }; val v = strqValues(info)
        if (rows.isEmpty()) return null
        if (rows.all { it.values == v }) return b
        val out = b.copyOf()
        for (r in rows) v.forEachIndexed { i, x -> out.put32(r.at + 4 + i * 4, x) }
        return out
    }
}
