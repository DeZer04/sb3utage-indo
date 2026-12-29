// The player's own game, read on demand (port of game.js): a disc image (the :disc module's reader, in the app) or an
// extracted folder (SAF in the app, java.io.File here). Paths are disc paths below files/: "nativeWii/rom/...".
// Nothing is written; files are cached in memory up to a small budget.
package io.github.dezer04.sb3umodstudio.core

import java.io.File
import java.io.RandomAccessFile

typealias HeadRow = Triple<String, Int, Int>      // member name, type, size

abstract class Game {
    abstract val kind: String                      // "disc", "folder", "test"
    abstract val label: String
    /** every file under nativeWii/rom (size -1 when unknown), in listing order; a disc also knows sound/ */
    val sizes = LinkedHashMap<String, Long>()
    /** disc ID, TMD content hash (discs only) */
    var gameId: String = "S3HJ08"
    var tmd: String? = null
    /** the dump's name when known (KNOWN), and whether it is the original JP disc (null: unknown, as for a folder) */
    var known: String? = null
    var original: Boolean? = null

    protected abstract fun readRaw(path: String): ByteArray?
    /** `len` bytes at `off` (fewer at the end); the default reads the whole file */
    protected open fun readRange(path: String, off: Long, len: Int): ByteArray? =
        readRaw(path)?.let { d -> if (off >= d.size) ByteArray(0) else d.copyOfRange(off.toInt(), minOf(d.size, (off + len).toInt())) }

    private val cache = object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {}
    private var cacheBytes = 0L
    var cacheLimit = 48L shl 20

    private val aliases = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** `path` reads as the disc file `from` (a made character's working copy of its general's file, nativeWii/roster/...); onDisc and sizes don't know it */
    fun alias(path: String, from: String) { aliases[path] = from }
    fun dropAliases(prefix: String) { aliases.keys.removeAll { it.startsWith(prefix) } }
    fun source(path: String): String = aliases[path] ?: path
    /** a file the disc itself has (not a character's working copy) */
    fun onDisc(path: String) = sizes.containsKey(path) || (!aliases.containsKey(path) && read(path) != null)

    fun has(path: String) = sizes.containsKey(path) || aliases.containsKey(path)

    @Synchronized fun read(path0: String): ByteArray? {
        val path = source(path0)
        cache[path]?.let { return it }
        val v = readRaw(path) ?: return null
        if (path.startsWith(SOUND_DIR)) return v              // songs of 10 MB would push every ARC out
        cache.remove(path)?.let { cacheBytes -= it.size }
        cache[path] = v; cacheBytes += v.size
        val it = cache.entries.iterator()
        while (cacheBytes > cacheLimit && cache.size > 1 && it.hasNext()) { val e = it.next(); cacheBytes -= e.value.size; it.remove() }
        return v
    }

    /** an ARC's entry table only: [name, type, size] rows, or null when it is not an ARC */
    open fun head(path0: String): List<HeadRow>? {
        val path = source(path0)
        val h = readRange(path, 0, 8) ?: return null
        if (h.size < 8 || !Arc.isArc(h)) return null
        val cnt = h.be16(6)
        val t = readRange(path, 8, cnt * 80) ?: return null
        return (0 until cnt).filter { it * 80 + 80 <= t.size }.map { i ->
            val o = i * 80
            HeadRow(t.cstr(o, o + 64), t.s32(o + 64), t.s32(o + 72) ushr 3)
        }
    }

    /** ARC entry tables of many files: path -> rows (in the order of `paths`) */
    open fun heads(paths: List<String>, onProgress: ((Int, Int) -> Unit)? = null): LinkedHashMap<String, List<HeadRow>> {
        val out = LinkedHashMap<String, List<HeadRow>>()
        paths.forEachIndexed { i, p ->
            head(p)?.let { out[p] = it }
            if (onProgress != null && (i + 1) % 25 == 0) onProgress(i + 1, paths.size)
        }
        return out
    }

    /** names in a directory: (name, isDir), sorted like localeCompare (JsCollator) */
    fun list(dir: String): List<Pair<String, Boolean>> {
        val pre = dir.trimEnd('/') + "/"
        val seen = LinkedHashMap<String, Boolean>()
        for (p in if (aliases.isEmpty()) sizes.keys else sizes.keys + aliases.keys.sorted()) {
            if (!p.startsWith(pre)) continue
            val rest = p.substring(pre.length); val i = rest.indexOf('/')
            val name = if (i < 0) rest else rest.substring(0, i)
            if (!seen.containsKey(name)) seen[name] = i >= 0
        }
        return seen.entries.map { it.key to it.value }.sortedWith { a, b -> JsCollator.compare(a.first, b.first) }
    }

    /** the names of the files in a folder of sound/ (13,000 files: a folder on the disk is only read when it is wanted) */
    open fun soundFiles(dir: String): List<String> = list(dir).filter { !it.second }.map { it.first }
    /** the first n bytes of many files (files that are missing are left out) */
    open fun peek(paths: List<String>, n: Int): Map<String, ByteArray> {
        val out = HashMap<String, ByteArray>()
        for (p in paths) readRange(p, 0, n)?.let { out[p] = it }
        return out
    }

    open fun close() {}

    /** what the studio calls this game (game chip): the dump's name, else the disc ID, else "folder" */
    val displayName: String get() = known ?: if (kind == "disc") gameId else "folder"

    /** openGame()'s checks (studio.js): throws IllegalArgumentException with the studio's message */
    fun validate() {
        if (kind == "disc" && !gameId.startsWith("S3HJ08")) throw IllegalArgumentException("Ini game $gameId, bukan Sengoku BASARA 3 Utage (S3HJ08).")
        if (!has("nativeWii/rom/player/pl000/pl000_model.arc")) throw IllegalArgumentException("File karakter tidak ditemukan (rom/player). Pastikan ini Sengoku BASARA 3 Utage.")
    }
    /** the warning after opening a non-original dump (null when none is due) */
    val originalWarning: String? get() = if (original == false) "Game ini \"${known ?: "bukan dump asli"}\". Ekspor paket butuh dump asli Jepang (RVZ/ISO asli)." else null

    companion object {
        const val SOUND_DIR = "nativeWii/sound/"
        const val ORIGINAL_TMD = "f426aa79058a402be679306b6cfe7baa880dcc71"
        val KNOWN = mapOf(
            "f426aa79058a402be679306b6cfe7baa880dcc71" to "Dump asli S3HJ08 (Jepang)",
            "9c4c8eada940bfee464a05e106a20fca60287a68" to "ISO Deskripsi Only v1.0",
            "6032f39bec3d7d361b82cd257435e1be1068b42f" to "ISO Full Patch Indo v1.3",
            "092e919e4f70cea17712398c2ebb80e90a2be9be" to "ISO Full Patch Indo v1.3.1",
            "ed9d6bf6e44bd784dca201e29283bdccef14a0a1" to "ISO Full Patch Indo v1.3.2",
            "968e31819dc27d25a7d1f03fddcf4c77960e3769" to "ISO Full Patch Indo v1.4.1",
            "ba67b0ef43a21a4b257c11a74646356744ae1981" to "ISO English Patch v0.1 (beta)",
            "c91ef26e17e12cd124c0c698c98ce91bcb0bf691" to "ISO English Patch v1.0",
            "605c3538ca66518fb7bf96c51fbd7043aad9ae1b" to "ISO English Patch v1.0.1",
        )
    }
}

/** an extracted folder on a file system (tests, the PC): the folder holding nativeWii/, files/, DATA/ or nativeWii itself */
class FolderGame(dir: File, val original0: Boolean? = null) : Game() {
    override val kind = "folder"
    override val label: String = dir.name
    private val nat: File

    init {
        nat = listOf(File(dir, "nativeWii"), File(dir, "files/nativeWii"), File(dir, "DATA/files/nativeWii")).firstOrNull { it.isDirectory }
            ?: dir.takeIf { it.name == "nativeWii" && it.isDirectory }
            ?: throw IllegalArgumentException("Folder ini tidak berisi nativeWii/. Pilih folder \"files\" hasil Extract Entire Disc dari Dolphin.")
        val rom = File(nat, "rom").takeIf { it.isDirectory } ?: throw IllegalArgumentException("nativeWii/rom tidak ditemukan.")
        fun walk(f: File, pre: String) {
            for (e in (f.listFiles() ?: emptyArray()).sortedBy { it.name }) {
                if (e.isDirectory) walk(e, pre + e.name + "/") else sizes[pre + e.name] = e.length()
            }
        }
        walk(rom, "nativeWii/rom/")
        original = original0
    }

    private fun file(path: String) = File(nat, path.removePrefix("nativeWii/"))
    private fun there(path: String) = has(path) || (path.startsWith(SOUND_DIR) && file(path).isFile)
    override fun soundFiles(dir: String): List<String> = (file(dir).listFiles() ?: emptyArray()).filter { it.isFile }.map { it.name }.sortedWith(JsCollator)
    override fun readRaw(path: String): ByteArray? = if (there(path)) file(path).takeIf { it.isFile }?.readBytes() else null
    override fun readRange(path: String, off: Long, len: Int): ByteArray? {
        if (!there(path)) return null
        RandomAccessFile(file(path), "r").use { f ->
            if (off >= f.length()) return ByteArray(0)
            val n = minOf(len.toLong(), f.length() - off).toInt()
            val b = ByteArray(n); f.seek(off); f.readFully(b); return b
        }
    }
}
