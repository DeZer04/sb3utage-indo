// The studio's state and its edits, without any UI (port of studio.js S + its helpers and history.js): the edited ARCs,
// their notes, the pictures kept for the HD pack, the replaced sounds, undo / redo, the change list. The app's screens call these on one
// worker thread (the JS runs on one thread too) and redraw from the results; the JVM tests drive the same code.
package io.github.dezer04.sb3umodstudio.core.studio

import io.github.dezer04.sb3umodstudio.core.Arc
import io.github.dezer04.sb3umodstudio.core.ArcTypes
import io.github.dezer04.sb3umodstudio.core.Basepatch
import io.github.dezer04.sb3umodstudio.core.Game
import io.github.dezer04.sb3umodstudio.core.HeadRow
import io.github.dezer04.sb3umodstudio.core.Member
import io.github.dezer04.sb3umodstudio.core.SoundList
import io.github.dezer04.sb3umodstudio.core.equalBytes
import io.github.dezer04.sb3umodstudio.core.jsNum
import java.io.InputStream

/** a picture kept for the Dolphin HD pack (S.hd): the edit as the modder made it, maybe larger than the game's */
class HdPic(val path: String, val member: String, val rgba: ByteArray, val w: Int, val h: Int, val origW: Int, val origH: Int,
            val note: String, val inMember: Boolean, val added: Boolean = false)

class ChangeRow(val key: String, val name: String, val type: Int, val note: String, val hd: Boolean = false) {
    val short: String get() = name.substringAfterLast('\\')
}
/** sound: a whole file, named in words; the text says what it is now */
class ChangeFile(val path: String, val file: String, val rows: List<ChangeRow>, val hdOnly: Boolean = false, val sound: String? = null)

/** the translation base (JP + a launcher .patch): its header and a way to read the patch again */
class BasePatch(val fileName: String, val header: Map<String, Any?>, val open: () -> InputStream) {
    val id: String get() = header["id"]?.toString() ?: ""
    val version: String get() = header["version"].let { v -> if (v is Number) jsNum(v.toDouble()) else v?.toString() ?: "undefined" }
    /** "JP + <id> <version>" in the chip, "<name or id> <version>" elsewhere */
    val label: String get() = "${(header["name"] as? String)?.takeIf { it.isNotEmpty() } ?: id} $version"
    val tag: String get() = "$id@$version"

    companion object {
        /** reads the header; throws with the studio's messages when the file is not a patch for S3HJ08 */
        fun open(fileName: String, open: () -> InputStream): BasePatch {
            val h = open().use { Basepatch.readHeader(it) }
            if (h["game"] != "S3HJ08") throw IllegalArgumentException("Patch ini bukan untuk S3HJ08.")
            return BasePatch(fileName, h, open)
        }
    }
}

class Studio(val game: Game) {
    var edits = LinkedHashMap<String, Arc>(); internal set
    var notes = LinkedHashMap<String, LinkedHashMap<String, String>>(); internal set
    var hd = LinkedHashMap<String, HdPic>(); internal set
    var sounds = LinkedHashMap<String, SoundEdit>(); internal set
    val sound = Sounds(this)
    val heads = HashMap<String, List<HeadRow>>()
    var base: BasePatch? = null
        set(v) { field = v; baseCache.clear() }
    private val baseCache = HashMap<String, ByteArray?>()
    val history = History(this)

    fun <T> record(label: String, fn: () -> T): T = history.record(label, fn)

    /** the ARC as the modder has it now (edited copy, else the game's) */
    fun getArc(path: String): Arc = edits[path] ?: Arc.parse(game.read(path) ?: throw IllegalArgumentException("File tidak ada di game: $path"))
    /** the game's own ARC */
    fun origArc(path: String): Arc = Arc.parse(game.read(path) ?: throw IllegalArgumentException("File tidak ada di game: $path"))

    /** ARC entry tables (cached); returns the paths that have one */
    fun heads(paths: List<String>, onProgress: ((Int, Int) -> Unit)? = null): List<String> {
        val need = paths.filter { !heads.containsKey(it) && game.has(it) }
        if (need.isNotEmpty()) heads.putAll(game.heads(need, onProgress))
        return paths.filter { heads.containsKey(it) }
    }

    /** put member data into the edited copy of an ARC (made on first edit); one undo step unless inside one */
    fun setMember(path: String, name: String, type: Int, data: ByteArray, note: String?) {
        record(note?.takeIf { it.isNotEmpty() } ?: "${short(name)}: dikembalikan") {
            val arc = edits.getOrPut(path) { origArc(path) }; val was = arc.snapshot()
            val m = arc.get(name, type) ?: throw IllegalArgumentException("Member tidak ditemukan: $name")
            m.setData(data)
            notes.getOrPut(path) { LinkedHashMap() }[key(name, type)] = note ?: ""
            for (p in follow(path, was, note ?: "")) pruneEdits(p)
            pruneEdits(path)
        }
    }

    /**
     * A change in one file of the mod, carried to its other files that held the very same thing until now (follow of
     * skillmodels.js): without this, an opened package keeps the old model in the copies (the character as an opponent,
     * plNNN.arc). A copy the modder changed on its own stays, and an extra character's files (nativeWii/roster/) stay apart
     * from its base's and from another one's. was: the ARC before the change. Only models, pictures and palettes. Returns
     * the paths it wrote.
     */
    fun follow(path: String, was: Arc, note: String): Set<String> {
        val now = edits[path] ?: return emptySet(); val done = LinkedHashSet<String>()
        val changed = ArrayList<Pair<Member, Member>>(); val added = ArrayList<Member>()
        for (m in now.members) {
            if (m.type != ArcTypes.RMD && m.type != ArcTypes.TEX && m.type != ArcTypes.PLT) continue
            val w = was.get(m.name, m.type)
            if (w == null) added.add(m) else if (w.ref !== m.ref && !equalBytes(w.data, m.data)) changed.add(m to w)
        }
        for ((other, arc) in edits) {
            if (other == path || owner(other) != owner(path)) continue
            var models = false; val n = notes[other] ?: LinkedHashMap()
            for ((m, w) in changed) {
                val x = arc.get(m.name, m.type) ?: continue
                if (!equalBytes(x.data, w.data)) continue
                x.setData(m.data)
                n[key(m.name, m.type)] = note; done.add(other)
                if (m.type == ArcTypes.RMD) models = true
            }
            if (models) for (m in added) {                 // pictures that came with the model
                if (arc.get(m.name, m.type) != null) continue
                val i = now.members.indexOf(m); val at = if (i > 0) arc.find(now.members[i - 1].name, now.members[i - 1].type) else -1
                arc.members.add(if (at >= 0) at + 1 else arc.members.size, m.snapshot())
                n[key(m.name, m.type)] = note
            }
            if (other in done) notes[other] = n
        }
        return done
    }

    /** drop members / files that are back to the original */
    fun pruneEdits(path: String) {
        val arc = edits[path] ?: return
        val orig = origArc(path)
        val n = notes[path]
        var changed = arc.members.size != orig.members.size
        for (m in arc.members) {
            val o = orig.get(m.name, m.type)
            if (o != null && same(m, o)) n?.remove(key(m.name, m.type)) else changed = true
        }
        if (!changed) { edits.remove(path); notes.remove(path) }
    }
    private fun same(m: Member, o: Member): Boolean {
        val a = m.raw; val b = o.raw
        if (a != null && b != null && a.contentEquals(b)) return true
        return m.size == o.size && m.data.contentEquals(o.data)
    }

    /** ARCs to work on before anything goes into the mod; arc = a copy that may be changed freely (studio.js openDraft) */
    class Draft(val path: String, val orig: Arc, val was: Arc, val arc: Arc)
    fun openDraft(paths: List<String>): List<Draft> = paths.map { p ->
        val was = getArc(p)
        Draft(p, origArc(p), was, was.snapshot())
    }
    /** a draft into the mod as one undo step. note(member, isNew) -> the line under "Perubahan" (saveDraft) */
    fun saveDraft(files: List<Draft>, label: String, note: (Member, Boolean) -> String) = record(label) {
        for (f in files) {
            val n = LinkedHashMap(notes[f.path] ?: emptyMap()); val keys = f.arc.members.mapTo(HashSet()) { it.key }
            for (m in f.arc.members) {
                val w = f.was.get(m.name, m.type)
                if (w != null && ((w.raw != null && w.raw === m.raw) || equalBytes(w.data, m.data))) continue
                n[key(m.name, m.type)] = note(m, f.orig.get(m.name, m.type) == null).ifEmpty { "diubah" }
            }
            for (w in f.was.members) if (w.key !in keys) n.remove(key(w.name, w.type))
            edits[f.path] = f.arc; notes[f.path] = n
            pruneEdits(f.path)
        }
    }

    /** the current bytes of a member by its resource path, from any edited ARC first (MT shares resources by path) */
    fun findMember(name: String, type: Int, prefer: String?, char: String?): Pair<String, Member>? {
        for (p in listOfNotNull(prefer) + edits.keys.toList()) {
            val a = edits[p] ?: (if (p == prefer) getArc(p) else null)
            val m = a?.get(name, type)
            if (m != null) return p to m
        }
        if (char != null) {
            val dir = "nativeWii/rom/player/$char/"
            val paths = heads(game.list(dir).filter { !it.second && it.first.endsWith(".arc") }.map { dir + it.first })
            for (p in paths) if (heads.getValue(p).any { it.first == name && it.second == type }) return getArc(p).get(name, type)?.let { p to it }
        }
        return null
    }

    /** revert one member (row) or a whole file (row null) to the original; returns the toast text */
    fun revertChange(path: String, row: ChangeRow?): String {
        if (sounds.containsKey(path)) { sound.revert(path); return "Suara asli dikembalikan." }
        val label = if (row != null) "Kembalikan ${row.short}" else "Kembalikan ${path.substringAfterLast('/')}"
        record(label) {
            if (row == null) {
                edits.remove(path); notes.remove(path)
                hd.keys.filter { it.startsWith("$path|") }.forEach { hd.remove(it) }
                sound.resync()
                return@record
            }
            hd.remove("$path|${row.name}")
            val arc = edits[path] ?: return@record
            val o = origArc(path).get(row.name, row.type); val i = arc.find(row.name, row.type); val was = arc.snapshot()
            if (o != null && i >= 0) arc.members[i].setData(o.data)
            else if (o == null && i >= 0) arc.members.removeAt(i)          // added by the studio: removed
            notes[path]?.remove(row.key)
            for (p in follow(path, was, "dikembalikan")) pruneEdits(p)
            pruneEdits(path)
        }
        return "$label."
    }

    /** member rows of the current edits (history.js changeRows) */
    fun changeRows(): List<ChangeFile> {
        val out = ArrayList<ChangeFile>()
        val hdRows = LinkedHashMap<String, MutableList<ChangeRow>>(); val songs = sounds.keys.any { SoundList.kindOf(it) == "music" }
        for (p in edits.keys.sorted()) {
            val rows = ArrayList<ChangeRow>()
            for ((k, note) in notes[p] ?: emptyMap<String, String>()) {
                val i = k.lastIndexOf(':'); val type = java.lang.Long.parseLong(k.substring(i + 1)).toInt()
                if (songs && SoundList.isTableRow(p, type)) continue             // follows a replaced song, goes with it
                rows.add(ChangeRow(k, k.substring(0, i), type, note.ifEmpty { "diubah" }))
            }
            if (rows.isEmpty() && !notes[p].isNullOrEmpty()) continue
            out.add(ChangeFile(p, p.substringAfterLast('/'), rows)); hdRows[p] = rows
        }
        for (p in sounds.keys.sorted()) out.add(ChangeFile(p, sound.line(p), emptyList(), sound = sounds.getValue(p).note.ifEmpty { "diganti" }))
        // pictures kept only for the HD pack (their member is unchanged)
        val hdOnly = LinkedHashMap<String, MutableList<ChangeRow>>()
        for (h in hd.values) {
            val k = key(h.member, ArcTypes.TEX)
            if (edits.containsKey(h.path) && notes[h.path]?.containsKey(k) == true) continue
            val row = ChangeRow(k, h.member, ArcTypes.TEX, "HD ${h.w}×${h.h}: ${h.note}", hd = true)
            val rows = hdRows[h.path]
            if (rows != null) rows.add(row) else hdOnly.getOrPut(h.path) { ArrayList() }.add(row)
        }
        for ((p, rows) in hdOnly) out.add(ChangeFile(p, p.substringAfterLast('/'), rows, hdOnly = true))
        return out
    }
    /** the badge (files) and the drawer count (rows, at least one per file) */
    fun changeCounts(): Pair<Int, Int> { val f = changeRows(); return f.size to f.sumOf { maxOf(1, it.rows.size) } }
    val hasEdits: Boolean get() = edits.isNotEmpty() || hd.isNotEmpty() || sounds.isNotEmpty()

    /** files of the chosen translation base (path -> bytes; only those the patch changes), cached per path */
    fun baseFiles(paths: Collection<String>, onProgress: ((Int, Int) -> Unit)? = null): Map<String, ByteArray> {
        val b = base ?: return emptyMap()
        val need = paths.filter { !baseCache.containsKey(it) }
        if (need.isNotEmpty()) {
            val m = b.open().use { Basepatch.readTranslationPatch(it, need, game, onProgress) }
            for (p in need) baseCache[p] = m[p]
        }
        val out = LinkedHashMap<String, ByteArray>()
        for (p in paths) baseCache[p]?.let { out[p] = it }
        return out
    }

    companion object {
        fun key(name: String, type: Int) = name + ":" + Integer.toUnsignedString(type)
        fun short(n: String) = n.substringAfterLast('\\')
        private const val ROSTER_DIR = "nativeWii/roster/"
        /** whose file it is: "" the game's own, "<mod>/<character>" an extra character's. A change never goes from one to another */
        fun owner(path: String): String = if (path.startsWith(ROSTER_DIR)) path.split('/').drop(2).take(2).joinToString("/") else ""
    }
}

/** one undoable step: the edits before and after it, the paths whose content changed */
class HistEntry internal constructor(val label: String, internal val before: History.Snap, internal val after: History.Snap, val paths: Set<String>, val time: Long)

/** undo / redo for every change that goes into the mod (history.js): snapshots of the member lists, not the bytes */
class History(private val s: Studio) {
    internal class Snap(val edits: LinkedHashMap<String, Arc>, val notes: LinkedHashMap<String, LinkedHashMap<String, String>>, val hd: LinkedHashMap<String, HdPic>, val sounds: LinkedHashMap<String, SoundEdit>)
    val undo = ArrayList<HistEntry>()
    val redo = ArrayList<HistEntry>()
    private var depth = 0
    var version = 0; private set
    var onChange: (() -> Unit)? = null
    val canUndo get() = undo.isNotEmpty()
    val canRedo get() = redo.isNotEmpty()

    private fun snap() = Snap(LinkedHashMap(s.edits.mapValues { it.value.snapshot() }), LinkedHashMap(s.notes.mapValues { LinkedHashMap(it.value) }), LinkedHashMap(s.hd), LinkedHashMap(s.sounds))
    private fun restore(x: Snap) {
        s.edits = LinkedHashMap(x.edits.mapValues { it.value.snapshot() })
        s.notes = LinkedHashMap(x.notes.mapValues { LinkedHashMap(it.value) })
        s.hd = LinkedHashMap(x.hd); s.sounds = LinkedHashMap(x.sounds)
    }
    /** the paths whose content differs between two snapshots */
    private fun diff(a: Snap, b: Snap): Set<String> {
        val out = LinkedHashSet<String>()
        for (p in a.edits.keys + b.edits.keys) {
            val x = a.edits[p]; val y = b.edits[p]
            if (x == null || y == null || x.members.size != y.members.size ||
                x.members.indices.any { i -> val m = x.members[i]; val n = y.members[i]; m.name != n.name || m.type != n.type || m.ref !== n.ref }) out.add(p)
        }
        for (k in a.hd.keys + b.hd.keys) if (a.hd[k] !== b.hd[k]) out.add(k.substringBefore('|'))
        for (k in a.sounds.keys + b.sounds.keys) if (a.sounds[k] !== b.sounds[k]) out.add(k)
        return out
    }

    /** run fn as one undoable step (nested calls join the outer step) */
    fun <T> record(label: String, fn: () -> T): T {
        if (depth++ > 0) try { return fn() } finally { depth-- }
        val before = snap()
        try { return fn() } finally {
            depth--
            val after = snap(); val paths = diff(before, after)
            if (paths.isNotEmpty()) {
                undo.add(HistEntry(label, before, after, paths, System.currentTimeMillis()))
                if (undo.size > MAX) undo.removeAt(0)
                redo.clear(); version++
                onChange?.invoke()
            }
        }
    }
    fun undo(): HistEntry? {
        val e = undo.removeLastOrNull() ?: return null
        restore(e.before); redo.add(e); version++; onChange?.invoke(); return e
    }
    fun redo(): HistEntry? {
        val e = redo.removeLastOrNull() ?: return null
        restore(e.after); undo.add(e); version++; onChange?.invoke(); return e
    }
    /** jump so that `n` steps are applied; returns the paths that changed */
    fun goto(n: Int): Set<String> {
        val paths = LinkedHashSet<String>()
        while (undo.size > n) { val e = undo.removeAt(undo.size - 1); redo.add(e); paths.addAll(e.paths); restore(e.before) }
        while (undo.size < n && redo.isNotEmpty()) { val e = redo.removeAt(redo.size - 1); undo.add(e); paths.addAll(e.paths); restore(e.after) }
        version++; onChange?.invoke()
        return paths
    }

    /** the Riwayat list, newest first: (steps applied when chosen, label, time, future?, now?) */
    class Item(val n: Int, val label: String, val time: Long?, val future: Boolean, val now: Boolean)
    fun items(): List<Item> {
        val out = ArrayList<Item>()
        redo.reversed().forEachIndexed { i, e -> out.add(Item(undo.size + redo.size - i, e.label, e.time, future = true, now = false)) }
        undo.reversed().forEachIndexed { i, e -> out.add(Item(undo.size - i, e.label, e.time, future = false, now = i == 0)) }
        out.add(Item(0, "Awal (game asli)", null, future = false, now = undo.isEmpty()))
        return out
    }

    companion object { const val MAX = 120 }
}
