package io.github.dezer04.sb3umodstudio

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import io.github.dezer04.sb3umodstudio.core.Game
import io.github.dezer04.sb3umodstudio.core.JsCollator
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * An extracted game folder picked with ACTION_OPEN_DOCUMENT_TREE (game.js HandleGame): the folder holding nativeWii/,
 * files/nativeWii, DATA/files/nativeWii, or nativeWii itself. Only nativeWii/rom is indexed; the folders of sound/
 * (13,000 files) are listed one by one when something in them is wanted, movie/ never. Read-only; the Uri permission is
 * persisted by the caller ("Buka lagi").
 */
class SafFolderGame(context: Context, private val tree: Uri, override val label: String) : Game() {
    override val kind = "folder"
    private val resolver: ContentResolver = context.contentResolver
    private val docs = HashMap<String, String>()
    private val nat: String
    private val folders = ConcurrentHashMap<String, Map<String, Child>>()       // a folder of sound/ -> what is in it

    private class Child(val name: String, val id: String, val dir: Boolean, val size: Long)

    private fun children(docId: String): List<Child> {
        val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE)
        val out = ArrayList<Child>()
        resolver.query(uri, cols, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val dir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR
                out.add(Child(c.getString(1) ?: "", c.getString(0), dir, if (c.isNull(3)) -1 else c.getLong(3)))
            }
        }
        return out
    }
    private fun child(docId: String, name: String): Child? = children(docId).firstOrNull { it.dir && it.name == name }

    init {
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        nat = child(rootId, "nativeWii")?.id
            ?: child(rootId, "files")?.let { f -> child(f.id, "nativeWii")?.id }
            ?: child(rootId, "DATA")?.let { d -> child(d.id, "files")?.let { f -> child(f.id, "nativeWii")?.id } }
            ?: rootId.takeIf { label == "nativeWii" }
            ?: throw IllegalArgumentException("Folder ini tidak berisi nativeWii/. Pilih folder \"files\" hasil Extract Entire Disc dari Dolphin.")
        val rom = child(nat, "rom") ?: throw IllegalArgumentException("nativeWii/rom tidak ditemukan.")
        fun walk(id: String, pre: String) {
            for (c in children(id).sortedBy { it.name }) {
                if (c.dir) walk(c.id, pre + c.name + "/") else { sizes[pre + c.name] = c.size; docs[pre + c.name] = c.id }
            }
        }
        walk(rom.id, "nativeWii/rom/")
        original = null                // unknown for a folder
    }

    private fun entries(dir: String): Map<String, Child> = folders[dir] ?: synchronized(folders) {
        folders[dir] ?: run {
            val id = if (dir == "nativeWii") nat else entries(dir.substringBeforeLast('/'))[dir.substringAfterLast('/')]?.takeIf { it.dir }?.id
            (if (id == null) emptyMap() else children(id).associateBy { it.name }).also { folders[dir] = it }
        }
    }
    override fun soundFiles(dir: String): List<String> = entries(dir).values.filter { !it.dir }.map { it.name }.sortedWith(JsCollator)

    private fun doc(path: String): String? = docs[path] ?: if (path.startsWith(SOUND_DIR)) entries(path.substringBeforeLast('/'))[path.substringAfterLast('/')]?.takeIf { !it.dir }?.id else null
    private fun uri(path: String): Uri? = doc(path)?.let { DocumentsContract.buildDocumentUriUsingTree(tree, it) }

    override fun readRaw(path: String): ByteArray? = if (path.startsWith(SOUND_DIR)) readRange(path, 0, Int.MAX_VALUE) else uri(path)?.let { u -> resolver.openInputStream(u)?.use { it.readBytes() } }

    override fun readRange(path: String, off: Long, len: Int): ByteArray? {
        val u = uri(path) ?: return null
        resolver.openFileDescriptor(u, "r")?.use { pfd ->
            FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                val size = ch.size()
                if (off >= size) return ByteArray(0)
                val buf = ByteBuffer.allocate(minOf(len.toLong(), size - off).toInt())
                var p = off
                while (buf.hasRemaining()) { val k = ch.read(buf, p); if (k <= 0) break; p += k }
                return if (buf.hasRemaining()) buf.array().copyOf(buf.position()) else buf.array()
            }
        }
        return null
    }
}
