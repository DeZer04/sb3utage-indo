package io.github.dezer04.sb3umodstudio.disc

import android.os.ParcelFileDescriptor
import java.io.Closeable
import java.io.IOException

/** The native disc reader (sb3ums_disc_jni.cpp). */
internal object DiscNative {
    init { System.loadLibrary("sb3ums_disc") }
    @JvmStatic external fun nOpen(fd: Int): Long
    @JvmStatic external fun nInfo(h: Long): String
    @JvmStatic external fun nPaths(h: Long): Array<String>
    @JvmStatic external fun nSizes(h: Long): LongArray
    @JvmStatic external fun nRead(h: Long, index: Int, offset: Long, size: Int): ByteArray
    @JvmStatic external fun nClose(h: Long)
}

/**
 * A Wii disc image (ISO, RVZ, WBFS, NKit) opened from a file descriptor, read in place: the game partition's files
 * by path ("sys/boot.bin", "files/nativeWii/..."). Reads are serialised in the native reader (32 MiB piece cache).
 */
class DiscImage private constructor(private val pfd: ParcelFileDescriptor, private var h: Long) : Closeable {
    val gameId: String
    val revision: Int
    /** the game partition's TMD content hash (hex), as the web patcher's tmdHash: identifies the dump */
    val tmd: String
    /** "iso", "rvz" or "wbfs" */
    val format: String
    val paths: Array<String> = DiscNative.nPaths(h)
    val sizes: LongArray = DiscNative.nSizes(h)
    private val index = HashMap<String, Int>(paths.size * 2).also { m -> paths.forEachIndexed { i, p -> m[p] = i } }

    init {
        val i = DiscNative.nInfo(h).split('\n')
        gameId = i[0]; revision = i[1].toIntOrNull() ?: 0; tmd = i[2]; format = i[3]
    }

    fun has(path: String) = path in index
    fun size(path: String): Long = index[path]?.let { sizes[it] } ?: -1

    /** `size` bytes at `offset` of a file (fewer at its end; all of it for -1); null when the disc has no such file */
    @Synchronized fun read(path: String, offset: Long = 0, size: Int = -1): ByteArray? {
        check(h != 0L) { "disc closed" }
        val i = index[path] ?: return null
        val n = if (size < 0) minOf(Int.MAX_VALUE.toLong() - 16, sizes[i] - offset).toInt() else size
        return DiscNative.nRead(h, i, offset, n)
    }

    @Synchronized override fun close() {
        if (h != 0L) { DiscNative.nClose(h); h = 0 }
        pfd.close()
    }

    companion object {
        /** takes ownership of `pfd`; throws IOException with the reader's message when it can't be read */
        @Throws(IOException::class)
        fun open(pfd: ParcelFileDescriptor): DiscImage {
            val h = try { DiscNative.nOpen(pfd.fd) } catch (e: IOException) { pfd.close(); throw e }
            return DiscImage(pfd, h)
        }
    }
}
