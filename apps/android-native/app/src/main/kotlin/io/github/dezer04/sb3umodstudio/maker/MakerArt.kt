// The pictures of the Buat Karakter page that need Android's own drawing: names written with the phone's letters, a
// picture of any size put where the game shows it, the photo of the model cut to its edges (charwiz.js drawText, bigPicture).
package io.github.dezer04.sb3umodstudio.maker

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import io.github.dezer04.sb3umodstudio.core.FaceBox
import io.github.dezer04.sb3umodstudio.core.Rgba
import io.github.dezer04.sb3umodstudio.render.Images
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

object MakerArt {
    /** a name in white with a dark edge, one line or letter under letter */
    fun text(s: String, w: Int, h: Int, vertical: Boolean): Rgba {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); val g = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD); textAlign = Paint.Align.CENTER; strokeJoin = Paint.Join.ROUND; textLocale = java.util.Locale.JAPAN }
        // the middle of the letters' square, as a browser's textBaseline 'middle': from the font, and as they are drawn for Japanese ones
        fun middle(t: String, px: Float): Float {
            if (t.codePoints().anyMatch { it >= 0x2E80 }) return px * 0.38f
            val m = p.fontMetrics; val up = -m.ascent / (m.descent - m.ascent); return px * (2 * up - 1) / 2
        }
        fun put(t: String, x: Float, y: Float, px: Float) {
            p.textSize = px; val at = y + middle(t, px)
            p.style = Paint.Style.STROKE; p.strokeWidth = max(2f, px / 6); p.color = 0xFF14121A.toInt(); g.drawText(t, x, at, p)
            p.style = Paint.Style.FILL; p.color = Color.WHITE; g.drawText(t, x, at, p)
        }
        if (vertical) {
            val letters = letters(s); val step = min(h / max(1, letters.size).toFloat(), w * 0.9f); val px = floor(step * 0.86f)
            letters.forEachIndexed { i, t -> put(t, w / 2f, (h - step * letters.size) / 2 + step * (i + 0.5f), px) }
        } else {
            var px = floor(h * 0.78f); p.textSize = px; val wide = p.measureText(s)
            if (wide > w - 8) px = max(8f, floor(px * (w - 8) / wide))
            put(s, w / 2f, h / 2f + 1, px)
        }
        return try { Rgba(Images.toRgba(b), w, h) } finally { b.recycle() }
    }
    private fun letters(s: String): List<String> { val out = ArrayList<String>(); var i = 0; while (i < s.length) { val n = Character.charCount(s.codePointAt(i)); out.add(s.substring(i, i + n)); i += n }; return out }

    /** the part of the big picture that the game shows, and the line its bottom stands on */
    private const val WIDE = 440; private const val HIGH = 390; private const val FLOOR = 426
    private fun fit(w: Int, h: Int) = min(WIDE.toDouble() / w, HIGH.toDouble() / h)
    /** a picture of any size, whole and not stretched, into the part of the big picture that the game shows */
    fun big(src: Bitmap): Rgba {
        val k = fit(src.width, src.height); val w = max(1, (src.width * k).roundToInt()); val h = max(1, (src.height * k).roundToInt())
        val s = Images.scaled(src, w, h); val from = Images.toRgba(s); if (s !== src) s.recycle()
        val out = ByteArray(512 * 512 * 4); val x = 256 - w / 2; val y = FLOOR - h
        for (j in 0 until h) from.copyInto(out, ((y + j) * 512 + x) * 4, j * w * 4, (j + 1) * w * 4)
        return Rgba(out, 512, 512)
    }
    /** any picture from the player's files */
    fun big(bytes: ByteArray): Rgba = Images.open(bytes, 1000).let { b -> try { big(b) } finally { b.recycle() } }
    fun crest(bytes: ByteArray): Rgba = Images.open(bytes, 512).let { b -> val s = Images.scaled(b, 256, 256); try { Rgba(Images.toRgba(s), 256, 256) } finally { if (s !== b) s.recycle(); b.recycle() } }
    /** a picture inside a .glb; the game takes no more than 1024, so a huge one is not read in full */
    fun inside(bytes: ByteArray): Rgba = Images.open(bytes, 1025).let { b -> try { Rgba(Images.toRgba(b), b.width, b.height) } finally { b.recycle() } }

    /** the photo of the model cut to its edges, as the big picture, and where the head is: the top part of the figure. null: nothing on it */
    fun photo(p: Rgba): Pair<Rgba, FaceBox>? {
        var x0 = p.w; var y0 = p.h; var x1 = -1; var y1 = -1
        for (y in 0 until p.h) for (x in 0 until p.w) if ((p.rgba[(y * p.w + x) * 4 + 3].toInt() and 255) > 24) { x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y) }
        if (x1 < 0) return null
        val w = x1 - x0 + 1; val h = y1 - y0 + 1; val cut = ByteArray(w * h * 4)
        for (y in 0 until h) p.rgba.copyInto(cut, y * w * 4, ((y0 + y) * p.w + x0) * 4, ((y0 + y) * p.w + x0 + w) * 4)
        val b = Images.fromRgba(cut, w, h); val pic = try { big(b) } finally { b.recycle() }
        val k = fit(w, h); val s = max(60, (h * k * 0.24).roundToInt())
        return pic to FaceBox((256 - s / 2.0).roundToInt().toDouble(), (FLOOR - h * k - s * 0.1).roundToInt().toDouble(), s.toDouble())
    }

    // ---------------------------------------------------------------------------------------------- a colour as hue and strength (charwiz.js toHex, fromHex)
    fun rgb(hue: Double, sat: Double): Int {
        val h = hue / 60; val s = min(1.0, sat / 2)
        fun f(n: Int): Int { val k = (n + h) % 6; return (255 * (1 - s * max(0.0, min(min(k, 4 - k), 1.0)))).roundToInt() }
        return (f(5) shl 16) or (f(3) shl 8) or f(1)
    }
    fun hueSat(rgb: Int): Pair<Double, Double> {
        val r = ((rgb shr 16) and 255) / 255.0; val g = ((rgb shr 8) and 255) / 255.0; val b = (rgb and 255) / 255.0; val mx = max(r, max(g, b)); val d = mx - min(r, min(g, b))
        val h = if (d == 0.0) 0.0 else if (mx == r) ((g - b) / d + 6) % 6 else if (mx == g) (b - r) / d + 2 else (r - g) / d + 4
        return (h * 60).roundToInt().toDouble() to (if (mx > 0) (200 * d / mx).roundToInt() / 100.0 else 0.0)
    }
    /** shown in the box "Seperti ini di game" while there is no picture of the face yet */
    fun empty() = Rgba(ByteArray(128 * 128 * 4), 128, 128)
}
