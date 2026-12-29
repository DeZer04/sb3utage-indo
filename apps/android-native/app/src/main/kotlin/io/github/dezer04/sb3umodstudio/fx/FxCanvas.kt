// The pieces of an effect's picture (core FxPainter) on a bitmap: the web's canvas calls with Android's (light is added up).
package io.github.dezer04.sb3umodstudio.fx

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import io.github.dezer04.sb3umodstudio.core.FxPiece
import io.github.dezer04.sb3umodstudio.core.FxSprite
import io.github.dezer04.sb3umodstudio.render.Images
import kotlin.math.roundToInt

object FxCanvas {
    private fun bitmap(s: FxSprite): Bitmap = s.held as? Bitmap ?: Images.fromRgba(s.rgba, s.w, s.h).also { s.held = it }

    /** bright: faint ones (dust) are lit up */
    fun paint(pieces: List<FxPiece>, w: Int, h: Int, bright: Boolean = false): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val g = Canvas(out)
        g.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = RadialGradient(w / 2f, h * 0.55f, maxOf(w, h) * 0.7f, 0xFF2A2D38.toInt(), 0xFF101218.toInt(), Shader.TileMode.CLAMP) })
        if (!bright) { draw(g, pieces); return out }
        val top = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); draw(Canvas(top), pieces)
        val px = IntArray(w * h); top.getPixels(px, 0, w, 0, 0, w, h)
        val lum = ArrayList<Double>()
        for (i in px.indices step 4) { val c = px[i]; val v = maxOf(Color.red(c), Color.green(c), Color.blue(c)) * Color.alpha(c) / 255.0; if (v > 1) lum.add(v) }
        lum.sort()
        val k = minOf(8.0, maxOf(1.0, 190 / (lum.getOrNull((lum.size * 0.97).toInt()) ?: 255.0)))
        if (k > 1) {
            val ka = minOf(k, 6.0)
            for (i in px.indices) {
                val c = px[i]; val a = Color.alpha(c); if (a == 0) continue
                val na = minOf(255.0, a * ka); val f = k * a / na; fun up(v: Int) = minOf(255, (v * f).roundToInt())
                px[i] = Color.argb(na.roundToInt(), up(Color.red(c)), up(Color.green(c)), up(Color.blue(c)))
            }
            top.setPixels(px, 0, w, 0, 0, w, h)
        }
        g.drawBitmap(top, 0f, 0f, null); top.recycle()
        return out
    }
    private fun draw(g: Canvas, pieces: List<FxPiece>) {
        val p = Paint(Paint.FILTER_BITMAP_FLAG); val add = PorterDuffXfermode(PorterDuff.Mode.ADD); val r = RectF()
        for (i in pieces) {
            g.save()
            g.translate(i.x.toFloat(), i.y.toFloat())
            if (i.angle != 0.0) g.rotate(Math.toDegrees(i.angle).toFloat())
            r.set((-i.w / 2).toFloat(), (-i.h / 2).toFloat(), (i.w / 2).toFloat(), (i.h / 2).toFloat())
            p.xfermode = if (i.over) null else add
            p.alpha = (i.alpha * 255).roundToInt()
            val s = i.sprite; val c = i.glow
            if (s != null) { p.shader = null; g.drawBitmap(bitmap(s), null, r, p) }
            else if (c != null) {
                val rgb = Color.rgb(c[0].roundToInt(), c[1].roundToInt(), c[2].roundToInt()) and 0xFFFFFF
                p.shader = RadialGradient(0f, 0f, r.right, ((c[3] / 255 * 0.8 * 255).roundToInt() shl 24) or rgb, rgb, Shader.TileMode.CLAMP)
                g.drawRect(r, p)
            }
            g.restore()
        }
    }
}
