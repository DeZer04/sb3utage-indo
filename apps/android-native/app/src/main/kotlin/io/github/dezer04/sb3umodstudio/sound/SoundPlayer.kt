package io.github.dezer04.sb3umodstudio.sound

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import io.github.dezer04.sb3umodstudio.core.Dspw
import java.nio.ShortBuffer

/**
 * Plays one sound at a time (called on the main thread; `onEnd` comes there too, when a sound ended by itself). A thread
 * feeds the samples to an AudioTrack, so a loop goes round exactly on its sample. Another app that takes the sound output
 * and headphones that are pulled out both stop it.
 */
class SoundPlayer(private val ctx: Context, private val onEnd: () -> Unit) {
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val main = Handler(Looper.getMainLooper())
    private var run: Run? = null

    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(ATTRIBUTES)
        .setOnAudioFocusChangeListener({ c -> if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) ended() }, main).build()
    private val noisy = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { if (i.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) ended() } }
    private var listening = false

    /** from: the sample to start at; count: samples to play (0 = to the end); loop: keep going round between its two ends */
    fun play(pcm: List<ShortBuffer>, rate: Int, loop: Dspw.Loop?, from: Int = 0, count: Long = 0) {
        stop()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) throw IllegalArgumentException("HP sedang dipakai untuk telepon atau suara lain.")
        val r = try { Run(pcm, rate, loop, from, count) } catch (e: Exception) { audio.abandonAudioFocusRequest(focus); throw IllegalArgumentException("Pemutar suara HP tidak bisa dibuka.") }
        run = r
        ContextCompat.registerReceiver(ctx, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED); listening = true
        r.start()
    }
    fun stop() {
        run?.halt(); run = null
        audio.abandonAudioFocusRequest(focus)
        if (listening) { listening = false; ctx.unregisterReceiver(noisy) }
    }
    private fun ended() { if (run != null) { stop(); onEnd() } }
    /** the sample that plays now, -1 when it is quiet */
    fun place(): Int = run?.place() ?: -1

    private inner class Run(private val pcm: List<ShortBuffer>, rate: Int, private val loop: Dspw.Loop?, private val from: Int, private val count: Long) : Thread("suara-putar") {
        private val n = pcm[0].limit(); private val ch = pcm.size
        private val room = maxOf(AudioTrack.getMinBufferSize(rate, MASK[ch], AudioFormat.ENCODING_PCM_16BIT), rate * ch * 2 / 5) / (ch * 2) * (ch * 2)
        private val track = AudioTrack.Builder().setAudioAttributes(ATTRIBUTES)
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(MASK[ch]).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(room).build()
        @Volatile private var over = false
        init { isDaemon = true; if (track.state != AudioTrack.STATE_INITIALIZED) { track.release(); throw IllegalStateException("AudioTrack") } }

        fun halt() { over = true; try { track.pause(); track.flush() } catch (e: IllegalStateException) { Log.w("SB3UMS", "stop", e) } }
        fun place(): Int {
            if (over) return -1
            val t = from + (try { track.playbackHeadPosition.toLong() and 0xffffffffL } catch (e: IllegalStateException) { return -1 })
            if (loop != null && t > loop.end) return (loop.start + (t - loop.start) % (loop.end + 1 - loop.start)).toInt()
            return minOf(t, n.toLong()).toInt()
        }
        override fun run() {
            val piece = 1024; val one = ShortArray(piece); val out = ShortArray(piece * ch); val end = if (loop != null) minOf(n, loop.end.toInt() + 1) else n
            try {
                track.play()
                var at = from; var left = if (count > 0) count else Long.MAX_VALUE; var sent = 0L
                fun write(k: Int): Boolean { val w = track.write(out, 0, k * ch); if (w < 0) throw IllegalStateException("write $w"); return w == k * ch }
                while (!over && left > 0) {
                    if (at >= end) { if (loop == null || loop.start >= end) break; at = loop.start.toInt() }
                    val k = minOf(piece.toLong(), (end - at).toLong(), left).toInt()
                    for (c in 0 until ch) { val d = pcm[c].duplicate(); d.position(at); d.get(one, 0, k); for (i in 0 until k) out[i * ch + c] = one[i] }
                    if (!write(k)) break
                    at += k; left -= k; sent += k
                }
                // silence behind it: a short sound only starts when the buffer is full, and the last bit must get out
                java.util.Arrays.fill(out, 0)
                var rest = room / (ch * 2) + piece
                while (!over && rest > 0) { if (!write(piece)) break; rest -= piece }
                while (!over && (track.playbackHeadPosition.toLong() and 0xffffffffL) < sent) sleep(15)
            } catch (e: Exception) { if (!over) Log.w("SB3UMS", "play", e) }
            try { track.release() } catch (e: Exception) { Log.w("SB3UMS", "release", e) }
            main.post { if (run === this) ended() }
        }
    }

    companion object {
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
        private val MASK = intArrayOf(0, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.CHANNEL_OUT_STEREO)
    }
}
