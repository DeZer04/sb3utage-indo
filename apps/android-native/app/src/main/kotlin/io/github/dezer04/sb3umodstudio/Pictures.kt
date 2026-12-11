// Pictures the studio makes on the phone: thumbnails, the mod's preview JPEG (modwizard.js toJpeg: 640 x 360 over the
// stage backdrop, quality lowered until it fits 512 KB) and the UV guide PNG (studio.js uvGuideBtn).
package io.github.dezer04.sb3umodstudio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.dezer04.sb3umodstudio.core.studio.ModPackage
import io.github.dezer04.sb3umodstudio.render.Images
import java.io.ByteArrayOutputStream

object Pictures {
    /** RGBA -> a bitmap at most `max` px on its long side (nearest steps of 2, then filtered) */
    fun thumb(rgba: ByteArray, w: Int, h: Int, max: Int = 96): ImageBitmap {
        val src = Images.fromRgba(rgba, w, h)
        val k = minOf(1.0, max.toDouble() / maxOf(w, h))
        if (k >= 1.0) return src.asImageBitmap()
        val out = Bitmap.createScaledBitmap(src, maxOf(1, (w * k).toInt()), maxOf(1, (h * k).toInt()), true)
        if (out !== src) src.recycle()
        return out.asImageBitmap()
    }
    fun image(rgba: ByteArray, w: Int, h: Int): ImageBitmap = Images.fromRgba(rgba, w, h).asImageBitmap()

    /** the preview picture: cover-fit over the stage's radial backdrop, JPEG <= 512 KB */
    fun previewJpeg(src: Bitmap): ByteArray {
        val W = ModPackage.PREVIEW_W; val H = ModPackage.PREVIEW_H
        val out = Bitmap.createBitmap(W, H, Bitmap.Config.ARGB_8888)
        val g = Canvas(out)
        val bg = Paint().apply { shader = RadialGradient(W / 2f, H * 0.35f, W * 0.6f, Color.parseColor("#3a2a20"), Color.parseColor("#1c1714"), Shader.TileMode.CLAMP) }
        g.drawRect(0f, 0f, W.toFloat(), H.toFloat(), bg)
        val s = maxOf(W.toFloat() / src.width, H.toFloat() / src.height); val w = src.width * s; val h = src.height * s
        g.drawBitmap(src, null, RectF((W - w) / 2, (H - h) / 2, (W + w) / 2, (H + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        try {
            var q = 88
            while (q > 30) {
                val bo = ByteArrayOutputStream(); out.compress(Bitmap.CompressFormat.JPEG, q, bo)
                if (bo.size() <= ModPackage.PREVIEW_MAX) return bo.toByteArray()
                q -= 12
            }
        } finally { out.recycle() }
        throw IllegalArgumentException("Gambar pratinjau terlalu besar.")
    }
    fun decodeBitmap(bytes: ByteArray): Bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw IllegalArgumentException("Gambar tidak bisa dibaca.")

    /** the UV layout as yellow lines on a transparent picture of the texture's size, PNG */
    fun uvGuidePng(lines: FloatArray, w: Int, h: Int): ByteArray {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#ffd34d"); strokeWidth = maxOf(1f, w / 512f); style = Paint.Style.STROKE }
        Canvas(bmp).drawLines(lines, p)
        val bo = ByteArrayOutputStream(); bmp.compress(Bitmap.CompressFormat.PNG, 100, bo); bmp.recycle()
        return bo.toByteArray()
    }
}
