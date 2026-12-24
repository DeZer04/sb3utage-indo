package io.github.dezer04.sb3umodstudio.sound

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.dezer04.sb3umodstudio.core.SoundIn
import io.github.dezer04.sb3umodstudio.core.SoundSource

/**
 * The microphone, one channel of 16 bit samples, brought to the rate of the original while it records. Made and stopped on
 * the main thread; `done` comes there too: the sound, or what went wrong. The app has the permission when this is made.
 */
class SoundRecorder(ctx: Context, private val into: SoundIn, private val most: Double, private val done: (SoundSource?, String?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    @Volatile private var over = false
    @Volatile private var drop = false
    @Volatile var seconds = 0.0; private set
    // music of another app would be in the recording; a phone call ends it
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE).setAudioAttributes(SoundPlayer.ATTRIBUTES)
        .setOnAudioFocusChangeListener({ c -> if (c == AudioManager.AUDIOFOCUS_LOSS || c == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) stop(true) }, main).build()

    @SuppressLint("MissingPermission")
    private fun open(): Pair<AudioRecord, Int>? {
        for (rate in intArrayOf(48000, 44100, 16000)) {
            val size = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT); if (size <= 0) continue
            try {
                val r = AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(size, rate))
                if (r.state == AudioRecord.STATE_INITIALIZED) return r to rate
                r.release()
            } catch (e: Exception) { Log.w("SB3UMS", "record $rate", e) }
        }
        return null
    }

    fun start() = Thread({ run() }, "suara-rekam").apply { isDaemon = true }.start()
    private fun run() {
        var src: SoundSource? = null; var bad: String? = null
        val (rec, rate) = open() ?: (null to 0)
        if (rec == null) bad = NONE
        else {
            val help = ArrayList<android.media.audiofx.AudioEffect>()
            try {
                try {
                    if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId)?.let { it.enabled = true; help.add(it) }
                    if (AutomaticGainControl.isAvailable()) AutomaticGainControl.create(rec.audioSessionId)?.let { it.enabled = true; help.add(it) }
                } catch (e: Exception) { Log.w("SB3UMS", "effects", e) }
                audio.requestAudioFocus(focus)
                rec.startRecording()
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) bad = BUSY
                else {
                    val b = ShortArray(rate / 20); val x = FloatArray(b.size); var peak = 0; var n = 0L
                    while (!over) {
                        val k = rec.read(b, 0, b.size)
                        if (k < 0) { bad = BUSY; break }
                        for (i in 0 until k) { val v = b[i].toInt(); x[i] = v / 32768f; if (v > peak) peak = v else if (-v > peak) peak = -v }
                        into.put(listOf(x), k, rate)
                        n += k; seconds = n.toDouble() / rate
                        if (seconds >= most) over = true
                    }
                    rec.stop()
                    if (bad == null && !drop) { if (n > 0 && peak == 0) bad = SILENT else src = into.done() ?: null.also { bad = EMPTY } }
                }
            } catch (e: Exception) { Log.w("SB3UMS", "record", e); bad = if (e is IllegalStateException) BUSY else e.message ?: EMPTY }
            finally { for (e in help) e.release(); rec.release(); audio.abandonAudioFocusRequest(focus) }
        }
        try { if (src == null) into.close() } catch (e: Exception) { Log.w("SB3UMS", "close", e) }
        val gone = drop
        main.post { done(if (gone) null else src, if (gone) null else bad) }
    }
    /** drop: the recording isn't wanted (the panel was left) */
    fun stop(drop: Boolean = false) { if (drop) this.drop = true; over = true }

    companion object {
        const val NONE = "Mikrofon tidak bisa dipakai di HP ini. Rekam dengan aplikasi lain, lalu pilih filenya."
        const val BUSY = "Mikrofon sedang dipakai aplikasi lain. Tutup aplikasi itu, lalu coba lagi."
        const val EMPTY = "Rekamannya kosong. Coba lagi."
        const val SILENT = "Tidak ada suara yang masuk. Cek apakah akses mikrofon sedang dimatikan di panel cepat HP, lalu coba lagi."
    }
}
