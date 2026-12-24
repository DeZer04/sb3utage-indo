package io.github.dezer04.sb3umodstudio.sound

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import android.util.Log
import io.github.dezer04.sb3umodstudio.core.SoundIn
import io.github.dezer04.sb3umodstudio.core.WavIn
import io.github.dezer04.sb3umodstudio.core.studio.SoundPanel
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

/**
 * Reads the audio files a player picks: WAV by our own reader (the same samples on every phone), MP3, OGG, M4A, FLAC and
 * whatever else the phone knows through MediaExtractor and MediaCodec. The samples go to `into` as they come.
 */
object SoundFiles {
    const val MOST_BYTES = 200_000_000L
    const val TOO_BIG = "File ini terlalu besar. Potong dulu, atau simpan sebagai MP3."
    const val UNREADABLE = "File ini tidak bisa dibaca sebagai suara. Coba simpan sebagai MP3 atau WAV."

    /** step is asked all the time and stops it by throwing; temp: a place for files that a cloud app only hands out as a stream */
    fun read(ctx: Context, uri: Uri, temp: File, into: SoundIn, step: () -> Unit) {
        val pfd = try { ctx.contentResolver.openFileDescriptor(uri, "r") } catch (e: Exception) { Log.w("SB3UMS", "open", e); null } ?: throw IOException("File ini tidak bisa dibuka.")
        pfd.use { p ->
            val seeks = try { Os.lseek(p.fileDescriptor, 0, OsConstants.SEEK_CUR); true } catch (e: Exception) { false }
            if (seeks) { if (p.statSize > MOST_BYTES) throw IllegalArgumentException(TOO_BIG); read(p, into, step); return }
            val f = File(temp, "unduhan-${System.nanoTime()}.tmp")
            try {
                f.outputStream().use { o -> FileInputStream(p.fileDescriptor).use { i ->
                    val b = ByteArray(1 shl 16); var n = 0L
                    while (true) { step(); val k = i.read(b); if (k < 0) break; o.write(b, 0, k); n += k; if (n > MOST_BYTES) throw IllegalArgumentException(TOO_BIG) }
                } }
                ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY).use { read(it, into, step) }
            } finally { f.delete() }
        }
    }
    private fun read(p: ParcelFileDescriptor, into: SoundIn, step: () -> Unit) {
        // the stream doesn't own the descriptor: it must stay open for the extractor
        val s = FileInputStream(p.fileDescriptor)
        s.channel.position(0)
        if (WavIn.read(s.buffered(1 shl 16)) { ch, n, rate -> step(); into.put(ch, n, rate) }) return
        s.channel.position(0)
        try { decode(p, into, step) }
        catch (e: IllegalArgumentException) { throw if (e.stackTrace.any { it.className.startsWith("android.media") }) IllegalArgumentException(UNREADABLE) else e }
        catch (e: CancellationException) { throw e }                  // a kind of IllegalStateException
        catch (e: IllegalStateException) { Log.w("SB3UMS", "decode", e); throw IllegalArgumentException(UNREADABLE) }
        catch (e: IOException) { Log.w("SB3UMS", "decode", e); throw if (full(e)) e else IllegalArgumentException(UNREADABLE) }
    }
    private fun full(e: Throwable): Boolean = generateSequence(e) { it.cause }.any { "ENOSPC" in (it.message ?: "") }

    private fun decode(p: ParcelFileDescriptor, into: SoundIn, step: () -> Unit) {
        val x = MediaExtractor()
        try {
            x.setDataSource(p.fileDescriptor)
            val t = (0 until x.trackCount).firstOrNull { x.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true } ?: throw IllegalArgumentException(UNREADABLE)
            val f = x.getTrackFormat(t); x.selectTrack(t)
            val secs = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1e6 else 0.0
            if (secs > SoundIn.MAX_SECONDS) throw IllegalArgumentException("File ini ${SoundPanel.time(secs)}, terlalu panjang. Potong dulu sampai di bawah ${SoundIn.MAX_SECONDS / 60} menit.")
            val codec = MediaCodec.createDecoderByType(f.getString(MediaFormat.KEY_MIME)!!)
            try { codec.configure(f, null, null, 0); codec.start(); drain(x, codec, into, step) } finally { codec.release() }
        } finally { x.release() }
    }
    private fun drain(x: MediaExtractor, codec: MediaCodec, into: SoundIn, step: () -> Unit) {
        val info = MediaCodec.BufferInfo(); var fed = false; var form = codec.outputFormat; var idle = 0; val put = Pieces(into)
        while (true) {
            step()
            if (!fed) {
                val i = codec.dequeueInputBuffer(if (idle > 0) 5000 else 0)
                if (i >= 0) {
                    val n = x.readSampleData(codec.getInputBuffer(i)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); fed = true }
                    else { codec.queueInputBuffer(i, 0, n, x.sampleTime, 0); x.advance() }
                    idle = 0
                }
            }
            val o = codec.dequeueOutputBuffer(info, if (fed) 10000 else 0)
            if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { form = codec.outputFormat; continue }
            if (o >= 0) {
                idle = 0
                if (info.size > 0) codec.getOutputBuffer(o)!!.let { b -> b.position(info.offset); b.limit(info.offset + info.size); put.put(b.slice().order(ByteOrder.nativeOrder()), form) }
                codec.releaseOutputBuffer(o, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (++idle > 2000) throw IllegalStateException("the decoder hangs")
        }
    }
    /** what a codec hands out (interleaved, 16 bit as a rule) as one array for each channel */
    private class Pieces(private val into: SoundIn) {
        private var x: List<FloatArray> = emptyList()
        fun put(b: ByteBuffer, f: MediaFormat) {
            val ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT); val rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val enc = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) f.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
            val bytes = when (enc) { AudioFormat.ENCODING_PCM_FLOAT, PCM_32 -> 4; PCM_24 -> 3; AudioFormat.ENCODING_PCM_8BIT -> 1; else -> 2 }
            val n = b.remaining() / (bytes * ch)
            if (x.size != ch || x[0].size < n) x = List(ch) { FloatArray(n) }
            for (c in 0 until ch) {
                val o = x[c]; var at = c * bytes; val go = ch * bytes
                when (enc) {
                    AudioFormat.ENCODING_PCM_FLOAT -> for (i in 0 until n) { o[i] = b.getFloat(at); at += go }
                    PCM_32 -> for (i in 0 until n) { o[i] = b.getInt(at) / 2147483648f; at += go }
                    PCM_24 -> for (i in 0 until n) { o[i] = ((b.get(at).toInt() and 255) or (b.get(at + 1).toInt() and 255 shl 8) or (b.get(at + 2).toInt() shl 16)) / 8388608f; at += go }
                    AudioFormat.ENCODING_PCM_8BIT -> for (i in 0 until n) { o[i] = ((b.get(at).toInt() and 255) - 128) / 128f; at += go }
                    else -> for (i in 0 until n) { o[i] = b.getShort(at) / 32768f; at += go }
                }
            }
            into.put(x, n, rate)
        }
    }
    private const val PCM_24 = 21            // AudioFormat.ENCODING_PCM_24BIT_PACKED and _32BIT, named since Android 12
    private const val PCM_32 = 22
}
