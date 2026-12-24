// A finished file into the phone's Download folder (MediaStore, Android 10 and later: no permission, no question), where
// the browser's file picker finds it: "Kirim ke Library".
package io.github.dezer04.sb3umodstudio

import android.annotation.TargetApi
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore

@TargetApi(29)
object Downloads {
    private const val DIR = "Download/SB3Utage Mod Studio/"

    /** writes the file (over an older one this app put there) and returns where it is: "Download/SB3Utage Mod Studio/x-1.0.sb3umod" */
    fun put(ctx: Context, name: String, bytes: ByteArray): String {
        val cr = ctx.contentResolver; val all = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val old: Uri? = cr.query(all, arrayOf(MediaStore.Downloads._ID), "${MediaStore.Downloads.DISPLAY_NAME} = ? AND ${MediaStore.Downloads.RELATIVE_PATH} = ?", arrayOf(name, DIR), null)
            ?.use { c -> if (c.moveToFirst()) ContentUris.withAppendedId(all, c.getLong(0)) else null }
        val u = old ?: cr.insert(all, ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream"); put(MediaStore.Downloads.RELATIVE_PATH, DIR); put(MediaStore.Downloads.IS_PENDING, 1)
        }) ?: throw java.io.IOException("File tidak bisa disimpan di folder Download.")
        try {
            (cr.openOutputStream(u, "wt") ?: throw java.io.IOException("File tidak bisa disimpan di folder Download.")).use { it.write(bytes) }
            if (old == null) cr.update(u, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) { if (old == null) cr.delete(u, null, null); throw e }
        // Android may have changed the name ("x (1).sb3umod")
        val now = cr.query(u, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: name
        return DIR + now
    }
}
