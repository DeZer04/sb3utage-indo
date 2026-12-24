// Where the samples of a sound live while it is edited (the web keeps them in sound-worker.js): files mapped into memory,
// outside the Java heap. Five minutes of stereo are 77 MB as the editor needs them. A sound that is brought in arrives in
// pieces (SoundIn): it is mixed to the channels of the original, brought to its rate and written away at once.
package io.github.dezer04.sb3umodstudio.core

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicInteger

/** reserve: make the file this long with real space behind it (writing to a mapped file on a full disk ends the app) */
class SampleStore(private val dir: File, private val reserve: (RandomAccessFile, Long) -> Unit = { f, n -> f.setLength(n) }) {
    private val slots = HashMap<String, ByteBuffer>()
    private val no = AtomicInteger()
    init { dir.mkdirs(); dir.listFiles()?.forEach { it.delete() } }

    // the mapping holds the data, so the file's name can go at once; a leftover (Windows) goes at the next start
    private fun <T> temp(use: (RandomAccessFile) -> T): T {
        val f = File(dir, "${System.nanoTime()}-${no.incrementAndGet()}.pcm")
        try { return RandomAccessFile(f, "rw").use(use) } finally { if (!f.delete()) f.deleteOnExit() }
    }

    /** the place `name` for n samples: what was there before is written over (a mapping is only let go some time later) */
    @Synchronized fun shorts(name: String, n: Int): ShortBuffer {
        val want = n * 2; var b = slots[name]
        if (b == null || b.capacity() < want) {
            slots.remove(name)
            b = temp { f -> reserve(f, want.toLong()); f.channel.map(FileChannel.MapMode.READ_WRITE, 0, want.toLong()) }.order(ByteOrder.nativeOrder())
            slots[name] = b
        }
        val d = b!!.duplicate().order(ByteOrder.nativeOrder()); d.position(0); d.limit(want)
        return d.slice().order(ByteOrder.nativeOrder()).asShortBuffer()
    }
    @Synchronized fun drop(vararg names: String) { for (n in names) slots.remove(n) }

    /** samples whose number is not known yet: written to a file, mapped when it is done */
    inner class Sink : Closeable {
        private val file = File(dir, "${System.nanoTime()}-${no.incrementAndGet()}.pcm")
        private val f = RandomAccessFile(file, "rw")
        private val b = ByteBuffer.allocateDirect(1 shl 16).order(ByteOrder.nativeOrder())
        var size = 0; private set
        fun put(x: FloatArray, n: Int) {
            var i = 0
            while (i < n) {
                if (!b.hasRemaining()) flush()
                val k = minOf(n - i, b.remaining() / 4)
                b.asFloatBuffer().put(x, i, k); b.position(b.position() + k * 4); i += k
            }
            size += n
        }
        private fun flush() { b.flip(); while (b.hasRemaining()) f.channel.write(b); b.clear() }
        fun done(): SoundTrack {
            flush()
            val t = if (size == 0) SoundTrack(FloatArray(0)) else SoundTrack(f.channel.map(FileChannel.MapMode.READ_ONLY, 0, size * 4L).order(ByteOrder.nativeOrder()).asFloatBuffer())
            close()
            return t
        }
        override fun close() { f.close(); if (file.exists() && !file.delete()) file.deleteOnExit() }
    }
}

/** a sound that was brought in, as the original has it (rate, channels). both: one track for the two channels */
class SoundSource(val tracks: List<SoundTrack>, val both: Boolean, val rate: Int) {
    val samples: Int get() = tracks[0].size
    private val pair get() = if (both) listOf(tracks[0], tracks[0]) else tracks
    val range: Pcm.Range by lazy { Pcm.soundRange(tracks, rate) }
    val peaks: FloatArray by lazy { Pcm.peaks(tracks, 600) }
    fun level(start: Int, end: Int) = Pcm.loudness(pair, rate, start, end)
    fun render(p: Pcm.Cut, into: (Int, Int) -> ShortBuffer = { _, n -> ShortBuffer.allocate(n) }, step: () -> Unit = {}) = Pcm.render(tracks, rate, p, both, into, step)
}

/** takes the pieces of a decoded sound; most: seconds that are allowed */
class SoundIn(store: SampleStore, private val rate: Int, private val want: Int, private val most: Int = MAX_SECONDS) : Closeable {
    private val sinks = List(want) { store.Sink() }
    private var both = false; private var from = 0; private var first = true
    private var way: List<Pcm.Resampler> = emptyList()
    /** seconds that came in so far */
    var seconds = 0.0; private set

    /** n samples of each channel, -1..1, at `r` a second */
    fun put(ch: List<FloatArray>, n: Int, r: Int) {
        if (n <= 0) return
        if (first) { both = want == 2 && ch.size == 1; first = false }
        if (r != from) { end(); from = r; way = List(if (both) 1 else want) { c -> Pcm.Resampler(r, rate) { x, k -> sinks[c].put(x, k) } } }
        val m = Pcm.mix(ch, n, want)
        way.forEachIndexed { c, w -> w.put(m[c], n) }
        seconds += n.toDouble() / r
        if (seconds > most) throw IllegalArgumentException("File ini lebih dari ${most / 60} menit, terlalu panjang. Potong dulu sampai di bawah ${most / 60} menit.")
    }
    private fun end() { for (w in way) w.end(); way = emptyList() }
    /** null: there was no sound in it */
    fun done(): SoundSource? {
        end()
        val t = sinks.map { it.done() }
        return if (t[0].size == 0) null else SoundSource(if (both) t.take(1) else t, both, rate)
    }
    override fun close() { for (s in sinks) s.close() }

    companion object { const val MAX_SECONDS = 900 }
}
