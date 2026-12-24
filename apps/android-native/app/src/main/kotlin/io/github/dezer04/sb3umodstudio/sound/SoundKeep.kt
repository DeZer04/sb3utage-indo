package io.github.dezer04.sb3umodstudio.sound

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import io.github.dezer04.sb3umodstudio.core.SampleStore
import io.github.dezer04.sb3umodstudio.core.studio.Blob
import java.io.File
import java.io.RandomAccessFile

/** the replaced sounds of this session and of its undo steps, as files (a song has 10 MB, and the heap is small); emptied at the start */
class SoundKeep(private val dir: File) {
    private var no = 0
    init { dir.mkdirs(); dir.listFiles()?.forEach { it.delete() } }
    private class Kept(private val f: File, override val size: Int) : Blob { override fun bytes(): ByteArray = f.readBytes() }
    @Synchronized fun put(b: ByteArray): Blob { val f = File(dir, "${no++}.dspw"); try { f.writeBytes(b) } catch (e: Exception) { f.delete(); throw e }; return Kept(f, b.size) }
}

/** the samples of the sound that is edited: mapped files with real space behind them */
fun sampleStore(dir: File) = SampleStore(dir) { f, n ->
    try { Os.posix_fallocate(f.fd, 0, n) } catch (e: ErrnoException) {
        if (e.errno == OsConstants.ENOSPC) throw e
        val zero = ByteArray(1 shl 16); var left = n
        while (left > 0) { val k = minOf(left, zero.size.toLong()).toInt(); f.write(zero, 0, k); left -= k }
    }
}

/** what a failure means to a player */
fun soundTrouble(e: Throwable): Throwable = when {
    generateSequence(e) { it.cause }.any { it is ErrnoException && it.errno == OsConstants.ENOSPC || "ENOSPC" in (it.message ?: "") } -> IllegalArgumentException("Penyimpanan HP penuh. Kosongkan sekitar 200 MB, lalu coba lagi.")
    e is OutOfMemoryError || "Map failed" in (e.message ?: "") -> IllegalArgumentException("Memori HP tidak cukup untuk suara sepanjang ini. Potong dulu, lalu coba lagi.")
    else -> e
}
