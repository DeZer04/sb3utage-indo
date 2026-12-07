package io.github.dezer04.sb3umodstudio.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.dezer04.sb3umodstudio.core.Rgba

/**
 * Pictures the way a browser handles them in the web studio (paint.js fileToRgba, a canvas): decoded by the platform
 * (any PNG / JPEG / WebP), premultiplied while scaled with filtering, read back as straight RGBA.
 * The core's nearest-neighbour resize (M3dMesh.resizeNearest) stays for the golden tests' JS-in-Node parity.
 */
object Images {
    fun decode(bytes: ByteArray): Rgba {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 })
            ?: throw IllegalArgumentException("Gambar tidak bisa dibaca.")
        return try { Rgba(toRgba(bmp), bmp.width, bmp.height) } finally { bmp.recycle() }
    }

    /** filtered scaling (Bitmap.createScaledBitmap with filter = true), the browser canvas's drawImage */
    fun resizeFiltered(rgba: ByteArray, sw: Int, sh: Int, w: Int, h: Int): ByteArray {
        val src = fromRgba(rgba, sw, sh)
        val dst = Bitmap.createScaledBitmap(src, w, h, true)
        return try { toRgba(dst) } finally { if (dst !== src) dst.recycle(); src.recycle() }
    }

    fun fromRgba(rgba: ByteArray, w: Int, h: Int): Bitmap {
        val px = IntArray(w * h) { i -> val o = i * 4
            ((rgba[o + 3].toInt() and 0xFF) shl 24) or ((rgba[o].toInt() and 0xFF) shl 16) or ((rgba[o + 1].toInt() and 0xFF) shl 8) or (rgba[o + 2].toInt() and 0xFF) }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    fun toRgba(bmp: Bitmap): ByteArray {
        val w = bmp.width; val h = bmp.height; val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = ByteArray(w * h * 4)
        for (i in px.indices) { val c = px[i]; out[i * 4] = (c shr 16).toByte(); out[i * 4 + 1] = (c shr 8).toByte(); out[i * 4 + 2] = c.toByte(); out[i * 4 + 3] = (c ushr 24).toByte() }
        return out
    }
}
