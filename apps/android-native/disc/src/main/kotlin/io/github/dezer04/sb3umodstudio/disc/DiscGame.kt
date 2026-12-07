package io.github.dezer04.sb3umodstudio.disc

import android.content.Context
import android.net.Uri
import io.github.dezer04.sb3umodstudio.core.Game
import java.io.IOException

/**
 * The player's disc image (RVZ / ISO / WBFS / NKit) as a studio [Game] (game.js DiscGame): every file below the game
 * partition's files/ ("nativeWii/..."), read in place through the native reader; the dump known by its TMD hash.
 */
class DiscGame(private val image: DiscImage, override val label: String) : Game() {
    override val kind = "disc"

    init {
        image.paths.forEachIndexed { i, p -> if (p.startsWith("files/")) sizes[p.substring(6)] = image.sizes[i] }
        gameId = image.gameId
        tmd = image.tmd
        known = KNOWN[image.tmd]
        original = image.tmd == ORIGINAL_TMD
    }

    val format: String get() = image.format

    override fun readRaw(path: String): ByteArray? = image.read("files/$path")
    override fun readRange(path: String, off: Long, len: Int): ByteArray? = image.read("files/$path", off, len)
    override fun close() = image.close()

    companion object {
        /** opens a picked file (ACTION_OPEN_DOCUMENT Uri); IOException with the reader's message when it can't be read */
        @Throws(IOException::class)
        fun open(context: Context, uri: Uri, label: String): DiscGame {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("File tidak bisa dibuka.")
            return DiscGame(DiscImage.open(pfd), label)
        }
    }
}
