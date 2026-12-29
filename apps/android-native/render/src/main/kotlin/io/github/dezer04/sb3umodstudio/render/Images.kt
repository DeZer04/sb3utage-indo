package io.github.dezer04.sb3umodstudio.render

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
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

    /** a picture from the player's files as a bitmap: read in steps of 2 until its long side is below 2 x `about` (a photo of 50 megapixels
     *  does not fit into the app), turned as the camera noted in it */
    fun open(bytes: ByteArray, about: Int): Bitmap {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val long = maxOf(o.outWidth, o.outHeight); val jpeg = o.outMimeType == "image/jpeg"
        o.inJustDecodeBounds = false; o.inPreferredConfig = Bitmap.Config.ARGB_8888; o.inSampleSize = 1
        while (long / o.inSampleSize >= about * 2) o.inSampleSize *= 2
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o) ?: throw IllegalArgumentException("Gambar tidak bisa dibaca.")
        val how = if (!jpeg) 1 else try { ExifInterface(bytes.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } catch (e: Exception) { 1 }
        val m = Matrix()
        when (how) { 2 -> m.setScale(-1f, 1f); 3 -> m.setRotate(180f); 4 -> m.setScale(1f, -1f); 5 -> { m.setRotate(90f); m.postScale(-1f, 1f) }
            6 -> m.setRotate(90f); 7 -> { m.setRotate(-90f); m.postScale(-1f, 1f) }; 8 -> m.setRotate(-90f); else -> return b }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { if (it !== b) b.recycle() }
    }
    /** much smaller without flicker: halves first, the rest filtered (imageSmoothingQuality 'high') */
    fun scaled(src: Bitmap, w: Int, h: Int): Bitmap {
        var b = src
        while (b.width >= w * 2 && b.height >= h * 2) { val n = Bitmap.createScaledBitmap(b, maxOf(1, b.width / 2), maxOf(1, b.height / 2), true); if (b !== src) b.recycle(); b = n }
        val out = Bitmap.createScaledBitmap(b, w, h, true)
        if (b !== src && b !== out) b.recycle()
        return out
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
