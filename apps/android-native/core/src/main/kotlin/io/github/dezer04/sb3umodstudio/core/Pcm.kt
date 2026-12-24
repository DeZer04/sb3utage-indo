// Sound editing on plain samples (port of pcm.js): resampling, channel mixing, loudness, trimming, volume with a limiter,
// the fixed length of voice lines, and the loop of a song. The numbers are the web's to the last bit (fdlibm maths, the
// same roundings to 32-bit floats), but everything works on pieces of a sound: five minutes of stereo are 77 MB of
// samples, more than a small phone's heap should hold twice. The samples live in buffers (an array, or a mapped file).
package io.github.dezer04.sb3umodstudio.core

import java.nio.FloatBuffer
import java.nio.ShortBuffer

/** one channel of a sound, -1..1 (a FloatBuffer) or as the encoder takes it (a ShortBuffer, not scaled) */
class SoundTrack private constructor(private val f: FloatBuffer?, private val s: ShortBuffer?) {
    constructor(f: FloatBuffer) : this(f, null)
    constructor(s: ShortBuffer) : this(null, s)
    constructor(a: FloatArray) : this(FloatBuffer.wrap(a), null)
    val size = f?.limit() ?: s!!.limit()
    fun read(at: Int, out: FloatArray, off: Int, n: Int) {
        if (n <= 0) return
        if (f != null) { val d = f.duplicate(); d.position(at); d.get(out, off, n) }
        else { val d = s!!.duplicate(); d.position(at); val x = ShortArray(n); d.get(x); for (i in 0 until n) out[off + i] = x[i].toFloat() }
    }
}

object Pcm {
    private fun db(x: Double) = 20 * StrictMath.log10(maxOf(x, 1e-6))
    /** -0.26 dB: ADPCM may overshoot a little */
    const val CEILING = 0.97
    /** samples kept after the loop end (the originals never end right on it) */
    const val LOOP_TAIL = 2048
    private const val PIECE = 8192

    // -------------------------------------------------------------------------------------------- resampling
    private const val Z = 24
    private const val RES = 512
    private val T: FloatArray by lazy {
        val beta = 8.6
        fun I0(v: Double): Double { var s = 1.0; var t = 1.0; for (k in 1 until 30) { val q = v / (2 * k); t *= q * q; s += t }; return s }
        FloatArray(Z * RES + 2) { i ->
            val t = i.toDouble() / RES; val q = t / Z; val w = if (t >= Z) 0.0 else I0(beta * Math.sqrt(1 - q * q)) / I0(beta)
            ((if (i != 0) StrictMath.sin(Math.PI * t) / (Math.PI * t) else 1.0) * w).toFloat()
        }
    }
    fun resampled(n: Long, from: Int, to: Int): Int = maxOf(1.0, JsMath.round(n.toDouble() * to / from)).toInt()

    /**
     * Windowed-sinc resampling of one channel (Kaiser window, 24 zero crossings a side) for sound that comes in pieces.
     * The weights only depend on where an output sample falls between two input samples, so they are worked out once per
     * place (320 of them for 44.1 -> 32 kHz). `exact` works them out for every sample, which gives the web's bits.
     */
    class Resampler(private val from: Int, private val to: Int, exact: Boolean = false, private val out: (FloatArray, Int) -> Unit) {
        private val cut = minOf(1.0, to.toDouble() / from) * 0.97
        private val half = Z / cut
        private val g = gcd(from, to); private val places = to / g
        private val taps = 2 * Math.ceil(half).toInt() + 2
        private val first: IntArray?; private val count: IntArray?; private val W: DoubleArray?
        private var x = FloatArray(PIECE * 2); private var base = 0L; private var got = 0L                   // x[0] is the input sample `base`
        private var i = 0L; private val o = FloatArray(PIECE); private var on = 0

        init {
            if (!exact && from != to && places.toLong() * taps <= 1L shl 20) {
                first = IntArray(places); count = IntArray(places); W = DoubleArray(places * taps)
                for (p in 0 until places) {
                    val c = (p.toLong() * g).toDouble() / to; val a = Math.ceil(c - half).toInt(); val b = Math.floor(c + half).toInt()
                    first[p] = a; count[p] = b - a + 1
                    for (k in a..b) W[p * taps + k - a] = weight(Math.abs(k - c))
                }
            } else { first = null; count = null; W = null }
        }
        private fun weight(d: Double): Double { val p = d * cut * RES; val j = p.toInt(); return T[j].toDouble() + (T[j + 1].toDouble() - T[j].toDouble()) * (p - j) }

        fun put(d: FloatArray, n: Int) {
            if (from == to) { out(d, n); got += n; return }
            val have = (got - base).toInt()
            if (have + n > x.size) x = x.copyOf(maxOf(x.size * 2, have + n))
            d.copyInto(x, have, 0, n); got += n
            work(Long.MAX_VALUE, false)
        }
        /** the last samples; returns the length of the result */
        fun end(): Int {
            if (from == to) return got.toInt()
            val n = resampled(got, from, to)
            work(n.toLong(), true)
            if (on > 0) { out(o, on); on = 0 }
            return n
        }
        private fun work(stop: Long, last: Boolean) {
            while (i < stop) {
                val c = (i * from).toDouble() / to
                if (!last && Math.floor(c + half) > got - 1) break
                val lo = maxOf(0.0, Math.ceil(c - half)).toLong(); val hi = minOf((got - 1).toDouble(), Math.floor(c + half)).toLong()
                var s = 0.0
                if (W != null) {
                    val q = i * from / to; val p = ((i * from % to) / g).toInt(); val a = q + first!![p]
                    val k0 = maxOf(a, 0L); val k1 = minOf(a + count!![p] - 1, got - 1)
                    var w = p * taps + (k0 - a).toInt(); var j = (k0 - base).toInt(); val e = (k1 - base).toInt()
                    while (j <= e) { s += x[j] * W[w]; j++; w++ }
                } else {
                    var k = lo
                    while (k <= hi) { s += x[(k - base).toInt()] * weight(Math.abs(k - c)); k++ }
                }
                o[on++] = (s * cut).toFloat()
                if (on == o.size) { out(o, on); on = 0 }
                i++
            }
            // what no later sample needs can go
            val keep = maxOf(0.0, Math.ceil((i * from).toDouble() / to - half) - 1).toLong()
            if (keep - base >= PIECE && keep <= got) { x.copyInto(x, 0, (keep - base).toInt(), (got - base).toInt()); base = keep }
        }
    }
    private fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)

    /** source channels to 1 or 2 channels, n samples of each; a mono source for two channels stays one array twice */
    fun mix(ch: List<FloatArray>, n: Int, want: Int): List<FloatArray> {
        if (ch.size == want) return ch
        if (ch.size == 1) return listOf(ch[0], ch[0])
        var L = ch[0]; var R = ch[1]
        if (ch.size > 2) {                       // surround: the other channels at half volume into both sides (not the bass one)
            val more = ch.filterIndexed { c, _ -> c > 1 && !(c == 3 && ch.size > 5) }
            fun add(x: FloatArray): FloatArray { val o = x.copyOf(n); for (m in more) for (i in 0 until n) o[i] = (o[i] + m[i].toDouble() / 2).toFloat(); return o }
            L = add(L); R = add(R)
        }
        if (want == 2) return listOf(L, R)
        return listOf(FloatArray(n) { i -> ((L[i].toDouble() + R[i]) / 2).toFloat() })
    }

    // -------------------------------------------------------------------------------------------- measuring
    /** in dB. loud = the level of the parts that sound (50 ms blocks, quiet ones left out) */
    class Level(val peak: Double, val loud: Double) : JsonValue { override fun toJson() = jo("peak" to peak, "loud" to loud) }
    fun loudness(ch: List<SoundTrack>, rate: Int, from: Int = 0, to: Int = ch[0].size, scale: Double = 1.0): Level {
        val B = maxOf(1, JsMath.roundI(rate / 20.0)); val E = DoubleArray(maxOf(0, (to - from + B - 1) / B)); val x = FloatArray(B)
        var peak = 0.0; var a = from; var k = 0
        while (a < to) {
            val n = minOf(to, a + B) - a; var e = 0.0
            for (t in ch) { t.read(a, x, 0, n); for (i in 0 until n) { val v = x[i].toDouble(); val w = if (v < 0) -v else v; e += v * v; if (w > peak) peak = w } }
            E[k++] = e / (n * ch.size)
            a += B
        }
        var top = 0.0
        for (e in E) if (e > top) top = e
        var sum = 0.0; var on = 0                                                 // within 30 dB of the loudest block
        for (e in E) if (e > top / 1000) { sum += e; on++ }
        val mean = if (on > 0 && top > 0) sum / on else 0.0
        return Level(db(peak * scale), db(Math.sqrt(mean) * scale))
    }
    fun loudness16(pcm: List<ShortBuffer>, rate: Int): Level = loudness(pcm.map { SoundTrack(it) }, rate, 0, pcm[0].limit(), 1.0 / 32768)

    class Range(val start: Int, val end: Int) : JsonValue { override fun toJson() = jo("start" to start, "end" to end) }
    /** where the sound starts and ends (quiet = 40 dB below its peak), with a little air around it */
    fun soundRange(ch: List<SoundTrack>, rate: Int): Range {
        val n = ch[0].size; val x = FloatArray(PIECE); var peak = 0f
        for (t in ch) { var i = 0; while (i < n) { val k = minOf(PIECE, n - i); t.read(i, x, 0, k); for (j in 0 until k) { val v = Math.abs(x[j]); if (v > peak) peak = v }; i += k } }
        val lim = maxOf(peak.toDouble() / 100, 0.002)
        var a = n; var b = -1
        for (t in ch) {
            var i = 0
            while (i < a) { val k = minOf(PIECE, a - i); t.read(i, x, 0, k); var j = 0; while (j < k && !(Math.abs(x[j]) > lim)) j++; if (j < k) { a = i + j; break }; i += k }
        }
        if (a == n) return Range(0, n)
        for (t in ch) {
            var e = n
            while (e > b + 1) { val s = maxOf(b + 1, e - PIECE); t.read(s, x, 0, e - s); var j = e - s - 1; while (j >= 0 && !(Math.abs(x[j]) > lim)) j--; if (j >= 0) { b = s + j; break }; e = s }
        }
        b = maxOf(a, b)
        return Range(maxOf(0, a - JsMath.roundI(rate * 0.03)), minOf(n, b + 1 + JsMath.roundI(rate * 0.08)))
    }

    /** highest and lowest value per column, for the drawing: [lo, hi, lo, hi, ...] */
    fun peaks(ch: List<SoundTrack>, cols: Int = 600, scale: Float = 1f): FloatArray {
        val n = ch[0].size; val out = FloatArray(cols * 2); var x = FloatArray(0)
        for (c in 0 until cols) {
            val a = (c.toLong() * n / cols).toInt(); val b = maxOf(a + 1, ((c + 1L) * n / cols).toInt()); val k = minOf(b, n) - a
            if (x.size < k) x = FloatArray(k)
            var lo = 1f; var hi = -1f
            for (t in ch) { t.read(a, x, 0, k); for (i in 0 until k) { val v = x[i]; if (v < lo) lo = v; if (v > hi) hi = v } }
            out[c * 2] = if (lo > hi) 0f else lo * scale; out[c * 2 + 1] = if (lo > hi) 0f else hi * scale
        }
        return out
    }
    fun peaks16(pcm: List<ShortBuffer>, cols: Int = 600): FloatArray = peaks(pcm.map { SoundTrack(it) }, cols, 1f / 32768)

    // -------------------------------------------------------------------------------------------- the finished sound
    /**
     *   start, end   the part that is used, in samples of the source (end not included)
     *   gain (dB), limit (unless false: never over the ceiling)
     *   length       samples of the result (silence is added, or the end is cut with a short fade); null = as long as the part
     *   loopFrom     the source sample a song jumps back to at the end of the part; null = no loop
     *   loop         instead: fixed loop points in the result (a file that must keep the original's)
     *   smooth       blend the seam of the loop
     */
    class Cut(val start: Int = 0, val end: Int? = null, val gain: Double = 0.0, val limit: Boolean = true, val length: Int? = null, val loopFrom: Int? = null, val loop: Dspw.Loop? = null, val smooth: Boolean = false)
    class Info(val cut: Int, val padded: Int, val limited: Double, val clipped: Int, val samples: Int, val seconds: Double, val peak: Double, val loud: Double) : JsonValue {
        override fun toJson() = jo("cut" to cut, "padded" to padded, "limited" to limited, "clipped" to clipped, "samples" to samples, "seconds" to seconds, "peak" to peak, "loud" to loud)
    }
    class Result(val pcm: List<ShortBuffer>, val loop: Dspw.Loop?, val info: Info)

    /** one channel before the volume: the part, silence behind it, fades at the cuts, the loop's seam and what follows it */
    private class Part(val x: SoundTrack, val start: Int, val body: Int, val L: Int, val fadeIn: Int, val fadeOut: Int, val loop: Dspw.Loop?, val F: Int, val plain: Int) {
        val at = loop?.let { it.end.toInt() + 1 } ?: Int.MAX_VALUE
        val back = loop?.start?.toInt() ?: 0
        /** what comes right before the loop start: the last moment turns into it, so the jump lands in the same sound */
        val pre = if (F > 0) FloatArray(F).also { base(back - F, F, it) } else null

        fun base(i0: Int, n: Int, o: FloatArray) {
            val k = maxOf(0, minOf(n, body - i0))
            x.read(start + i0, o, 0, k)
            for (i in k until n) o[i] = 0f
            for (i in i0 until minOf(i0 + n, fadeIn)) o[i - i0] = (o[i - i0] * ((i + 1.0) / (fadeIn + 1))).toFloat()
            for (i in maxOf(i0, body - fadeOut) until minOf(i0 + n, body)) o[i - i0] = (o[i - i0] * ((body - i).toDouble() / (fadeOut + 1))).toFloat()
        }
        fun seam(i0: Int, n: Int, o: FloatArray) {
            base(i0, n, o)
            if (pre != null) for (i in maxOf(i0, at - F) until minOf(i0 + n, at)) {
                val k = i - (at - F); val w = (k + 1.0) / F * Math.PI / 2
                o[i - i0] = (o[i - i0] * StrictMath.cos(w) + pre[k] * StrictMath.sin(w)).toFloat()
            } else if (plain > 0) for (i in maxOf(i0, at - plain) until minOf(i0 + n, at)) o[i - i0] = (o[i - i0] * ((at - i).toDouble() / (plain + 1))).toFloat()
        }
        private val t = FloatArray(PIECE)
        /** samples i0 until i0 + n (n <= PIECE) of the result, written from o[off] on */
        fun read(i0: Int, n: Int, o: FloatArray, off: Int) {
            var i = i0; val e = i0 + n
            if (i < at) { val k = minOf(e, at) - i; seam(i, k, t); t.copyInto(o, off, 0, k); i += k }
            // after the loop end the song goes on as it does after the jump: never heard, but nothing is cut off there
            while (i < e) {
                val r = back + (i - at) % (at - back); val k = minOf(e - i, at - r)
                seam(r, k, t); t.copyInto(o, off + i - i0, 0, k); i += k
            }
        }
    }

    /**
     * The volume of every sample when `gain` would go over the ceiling: turned down smoothly a few ms before a peak and
     * back up after it. Both channels move together. Works through the sound once, W samples ahead of what it hands out.
     */
    private class Limiter(rate: Int) {
        val W = maxOf(8, JsMath.roundI(rate * 0.006))
        private val rel = 1 - StrictMath.exp(-1 / (rate * 0.08))
        private val qi = IntArray(W + 2); private val qv = FloatArray(W + 2); private var h = 0; private var t = 0           // the least over the window ahead (a ring)
        private val env = FloatArray(W); private var e = 1.0; private var s = 0.0
        private fun push(i: Int, v: Float) {
            while (t > h && qv[(t - 1) % qv.size] >= v) t--
            qi[t % qi.size] = i; qv[t % qv.size] = v; t++
            while (qi[h % qi.size] < i - W) h++
        }
        /** need: from[i0] is sample i0's own; the W samples before were pushed already, this call pushes i0+W .. */
        fun start(need: FloatArray) { for (i in 0 until W) push(i, need[i]) }
        /** g of the samples i0 until i0+n; need[k] belongs to sample i0+k, and reaches W samples further */
        fun next(i0: Int, n: Int, need: FloatArray, g: FloatArray) {
            for (k in 0 until n) {
                val i = i0 + k
                push(i + W, need[k + W])
                val v = qv[h % qv.size].toDouble()
                e = if (v < e) v else e + (v - e) * rel
                if (e > v) e = v
                val f = e.toFloat(); val slot = i % W; val old = env[slot]
                env[slot] = f
                s += f
                if (i >= W) s -= old
                g[k] = minOf(s / minOf(i + 1, W), need[k].toDouble()).toFloat()
            }
        }
    }

    /**
     * The finished sound from a source. src: its channels; a mono source for two channels is one SoundTrack, and `both` is true.
     * into(channel, samples) gives the place for a channel of the result; `step` is asked now and then (it may throw).
     */
    fun render(src: List<SoundTrack>, rate: Int, p: Cut, both: Boolean = false, into: (Int, Int) -> ShortBuffer = { _, n -> ShortBuffer.allocate(n) }, step: () -> Unit = {}): Result {
        val n0 = src[0].size; val start = maxOf(0, minOf(n0 - 1, p.start)); val end = maxOf(start + 1, minOf(n0, p.end ?: n0))
        val len = end - start; val gain = StrictMath.pow(10.0, p.gain / 20)
        fun ms(t: Int) = JsMath.roundI(rate.toDouble() * t / 1000)
        var loop = p.loop
        if (loop == null && p.loopFrom != null && len > 2) loop = Dspw.Loop(maxOf(0, minOf(len - 2, p.loopFrom - start)).toLong(), len - 1L)
        val L = p.length?.takeIf { it > 0 } ?: if (loop != null) len + LOOP_TAIL else len; val body = minOf(len, L)
        val fixed = p.length != null && p.length > 0; val cut = if (fixed) len - body else 0; val padded = if (fixed) L - body else 0
        val fadeIn = if (start > 0) minOf(ms(4), body shr 2) else 0
        val f = minOf(if (cut > 0) ms(40) else if (end < n0 || padded > 0) ms(8) else 0, body shr 1)
        var F = 0; var plain = 0
        if (loop != null && p.smooth) {
            val at = loop.end.toInt() + 1; val half = (at - loop.start.toInt()) shr 1
            F = minOf(ms(40), loop.start.toInt(), half)
            if (F <= 32) { F = 0; plain = minOf(ms(10), half) }
        }
        val parts = src.map { Part(it, start, body, L, fadeIn, if (loop == null || loop.end > body) f else 0, loop, F, plain) }

        // is anything over the ceiling? then the limiter, first once to know the volume at the jump
        val W = maxOf(8, JsMath.roundI(rate * 0.006)); val buf = parts.map { FloatArray(PIECE + W) }; val need = FloatArray(PIECE + W)
        var over = false
        if (p.limit) {
            var i = 0
            while (i < L && !over) { step(); val k = minOf(PIECE, L - i); for ((c, q) in parts.withIndex()) { q.read(i, k, buf[c], 0); for (j in 0 until k) if (Math.abs(buf[c][j] * gain) > CEILING) { over = true; break } }; i += k }
        }
        /** through the whole sound: use(i0, n, g) with the samples in buf */
        fun run(limit: Boolean, use: (Int, Int, FloatArray?) -> Unit) {
            val ahead = if (limit) W else 0; val g = if (limit) FloatArray(PIECE) else null; val lim = if (limit) Limiter(rate) else null
            var ready = 0                                                      // samples of the window [i, i + PIECE + ahead) that are there
            fun fill(i: Int, want: Int) {
                var from = ready
                while (from < want) {
                    val k = minOf(PIECE, want - from); val real = maxOf(0, minOf(k, L - i - from))
                    if (limit) java.util.Arrays.fill(need, from, from + k, 1f)
                    for ((c, q) in parts.withIndex()) {
                        val b = buf[c]
                        if (real > 0) q.read(i + from, real, b, from)
                        if (limit) for (j in from until from + real) { val v = Math.abs(b[j] * gain); if (v > CEILING) { val r = CEILING / v; if (r < need[j]) need[j] = r.toFloat() } }
                    }
                    from += k
                }
                ready = want
            }
            var i = 0
            if (lim != null) { fill(0, W); lim.start(need) }
            while (i < L) {
                step()
                val n = minOf(PIECE, L - i)
                fill(i, n + ahead)
                lim?.next(i, n, need, g!!)
                use(i, n, g)
                if (ahead > 0) { for (b in buf) b.copyInto(b, 0, n, n + ahead); need.copyInto(need, 0, n, n + ahead) }
                ready = ahead; i += n
            }
        }
        var m = 1.0; var R = 0; var a = 0; var b = 0
        if (over && loop != null) {                                               // meet at the same volume on both sides of the jump
            a = loop.start.toInt(); b = loop.end.toInt() + 1; R = minOf(JsMath.roundI(rate * 0.05), (b - a) shr 1)
            val at = intArrayOf(maxOf(0, a - 1), a, b - 1)
            run(true) { i, n, g -> for (k in at) if (k in i until i + n) m = minOf(m, g!![k - i].toDouble()) }
        }
        var least = 1f; var clipped = 0; val out = parts.indices.map { into(it, L).duplicate().also { o -> o.position(0); o.limit(L) } }; val piece = ShortArray(PIECE)
        run(over) { i, n, g ->
            if (g != null) {
                if (R > 0) for (j in i until i + n) {
                    val k = if (j in b - R until b) b - 1 - j else if (j in a until a + R) j - a else if (j in a - R until a) a - 1 - j else -1
                    if (k >= 0) { val top = m + (1 - m) * (k.toDouble() / R); if (top < g[j - i]) g[j - i] = top.toFloat() }
                }
                for (k in 0 until n) if (g[k] < least) least = g[k]
            }
            for ((c, o) in out.withIndex()) {
                val x = buf[c]
                for (k in 0 until n) {
                    val q = x[k] * gain * (if (g != null) g[k].toDouble() else 1.0) * 32768; val fl = Math.floor(q); val v = if (q - fl >= 0.5) fl + 1 else fl
                    if (v > 32767 || v < -32768) clipped++
                    piece[k] = (if (v > 32767) 32767 else if (v < -32768) -32768 else v.toInt()).toShort()
                }
                o.put(piece, 0, n)
            }
        }
        for (o in out) o.position(0)
        val pcm = if (both) listOf(out[0], out[0]) else out; val lv = loudness16(pcm, rate)
        return Result(pcm, loop, Info(cut, padded, if (over) -db(least.toDouble()) else 0.0, clipped, L, L.toDouble() / rate, lv.peak, lv.loud))
    }
}
