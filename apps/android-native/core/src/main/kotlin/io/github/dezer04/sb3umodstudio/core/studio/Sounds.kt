// The replaced sounds of the mod (Studio.sounds: disc path -> its new file) and the tables that must agree with them
// (port of sounds.js). A sound goes into the package as a whole new file, so none of the game's audio is in it. A song may
// get another length or loop: the two ARCs that list the songs hold its size, length and loop points, and are changed in
// the same undo step. Voice lines and cutscene tracks keep their length, so their tables stay as they are.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Dspw
import io.github.dezer04.sb3umodstudio.core.SoundList
import io.github.dezer04.sb3umodstudio.core.equalBytes

/** bytes kept somewhere: a song has 10 MB and the undo steps hold every version, so the app keeps them in files */
interface Blob { val size: Int; fun bytes(): ByteArray }
class HeapBlob(private val b: ByteArray) : Blob { override val size get() = b.size; override fun bytes() = b }

class SoundEdit(val data: Blob, val note: String, val info: Dspw.Info)

class Sounds(private val s: Studio) {
    /** where new files are kept (the app: in its own folder on the phone) */
    var keep: (ByteArray) -> Blob = { HeapBlob(it) }
    val bytes: Long get() = s.sounds.values.sumOf { it.data.size.toLong() }

    fun line(path: String) = SoundList.line(path, Chars::name)
    private fun original(path: String) = s.game.read(path) ?: throw IllegalArgumentException("Suara ini tidak ada di game: " + path.substringAfterLast('/'))

    /** the two song lists say what the song of `path` is now */
    private fun syncTables(path: String, info: Dspw.Info?) {
        if (info == null || SoundList.kindOf(path) != "music") return
        for (p in SoundList.MUSIC_TABLES) {
            if (!s.game.has(p)) continue
            for (m in s.getArc(p).members.toList()) {
                if (m.type != Dspw.STRQ_TYPE) continue
                val d = Dspw.patchStrq(m.data, Dspw.streamName(path), info)
                if (d != null && d !== m.data) s.setMember(p, m.name, m.type, d, TABLE_NOTE)
            }
        }
    }
    /** put a new file in the place of a sound, as one undo step. false = it is the game's own file again */
    fun put(path: String, data: ByteArray, note: String, label: String = line(path)): Boolean {
        val orig = original(path); val info = Dspw.info(data) ?: throw IllegalArgumentException("Hasilnya bukan file suara game.")
        val own = equalBytes(orig, data); val kept = if (own) null else keep(data)
        s.record(label) {
            if (kept == null) s.sounds.remove(path) else s.sounds[path] = SoundEdit(kept, note, info)
            syncTables(path, info)
        }
        return !own
    }
    /** the game's own sound again */
    fun revert(path: String, label: String = "Kembalikan " + line(path)) {
        s.record(label) {
            s.sounds.remove(path)
            syncTables(path, Dspw.info(s.game.read(path)))
        }
    }
    /** a file from an opened package (inside its undo step) */
    internal fun opened(path: String, data: ByteArray, note: String) {
        val info = Dspw.info(data) ?: throw IllegalArgumentException(path.substringAfterLast('/') + " di paket ini bukan file suara game.")
        if (equalBytes(s.game.read(path), data)) s.sounds.remove(path) else s.sounds[path] = SoundEdit(keep(data), note, info)
    }
    /** after a song list was put back by itself: the replaced songs go into it again */
    fun resync() { for ((p, e) in s.sounds.toList()) syncTables(p, e.info) }

    companion object { const val TABLE_NOTE = "daftar musik: panjang lagu yang diganti" }
}
