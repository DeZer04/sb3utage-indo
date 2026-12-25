package io.github.dezer04.sb3utage;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;

/**
 * The launcher's drawn pieces, the same as the sibling app Basara 4 Sumeragi's (its Shapes, by DeZer04): the cut-corner
 * plate of the buttons and the red lace under the header. Drawn for these projects; nothing is taken from the game.
 */
final class Shapes {
    private Shapes() {}

    /** A cut-corner plate: `cut` px off each corner, a top-to-bottom gradient, optional inner lines and an outer ring. */
    static final class Plate extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), line = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] colors;
        private final float[] stops;
        private final float cut;
        private final int line1, line2, ring;
        private final float lineWidth, ringWidth;
        private final Path path = new Path();
        private int alpha = 255;

        /**
         * @param colors the gradient, top to bottom (one colour: flat)
         * @param stops  where each colour sits (null: even)
         * @param cut    the corner cut in px
         * @param line1  an inner line on the edge (0: none), `lineWidth` wide
         * @param line2  a second inner line 4 lines further in (0: none)
         * @param ring   an outer ring drawn inside the bounds (0: none; the focus ring), `ringWidth` wide
         */
        Plate(int[] colors, float[] stops, float cut, int line1, int line2, float lineWidth, int ring, float ringWidth) {
            this.colors = colors.length == 1 ? new int[] {colors[0], colors[0]} : colors;
            this.stops = stops;
            this.cut = cut;
            this.line1 = line1;
            this.line2 = line2;
            this.lineWidth = lineWidth;
            this.ring = ring;
            this.ringWidth = ringWidth;
            line.setStyle(Paint.Style.STROKE);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            fill.setShader(new LinearGradient(0, b.top, 0, b.bottom, colors, stops, Shader.TileMode.CLAMP));
        }

        private static void octagon(Path p, RectF r, float cut) {
            final float c = Math.max(0f, Math.min(cut, Math.min(r.width(), r.height()) / 2f));
            p.reset();
            p.moveTo(r.left + c, r.top);
            p.lineTo(r.right - c, r.top);
            p.lineTo(r.right, r.top + c);
            p.lineTo(r.right, r.bottom - c);
            p.lineTo(r.right - c, r.bottom);
            p.lineTo(r.left + c, r.bottom);
            p.lineTo(r.left, r.bottom - c);
            p.lineTo(r.left, r.top + c);
            p.close();
        }

        @Override
        public void draw(Canvas canvas) {
            final Rect b = getBounds();
            final RectF r = new RectF(b);
            if (ring != 0) {
                // The focus ring at the edge, the plate inside it.
                line.setColor(ring);
                line.setAlpha(Color.alpha(ring) * alpha / 255);
                line.setStrokeWidth(ringWidth);
                final RectF o = new RectF(r);
                o.inset(ringWidth / 2f, ringWidth / 2f);
                octagon(path, o, cut);
                canvas.drawPath(path, line);
                r.inset(ringWidth * 1.5f, ringWidth * 1.5f);
            }
            fill.setAlpha(alpha);
            octagon(path, r, cut - (ring != 0 ? ringWidth : 0));
            canvas.drawPath(path, fill);
            if (line1 != 0) {
                line.setColor(line1);
                line.setAlpha(Color.alpha(line1) * alpha / 255);
                line.setStrokeWidth(lineWidth);
                final RectF i = new RectF(r);
                i.inset(lineWidth / 2f, lineWidth / 2f);
                octagon(path, i, cut - lineWidth / 2f);
                canvas.drawPath(path, line);
            }
            if (line2 != 0) {
                line.setColor(line2);
                line.setAlpha(Color.alpha(line2) * alpha / 255);
                line.setStrokeWidth(lineWidth);
                final RectF i = new RectF(r);
                final float in = lineWidth * 4.5f;
                i.inset(in, in);
                octagon(path, i, Math.max(0f, cut - in));
                canvas.drawPath(path, line);
            }
        }

        @Override
        public void getOutline(Outline outline) {
            final Path p = new Path();
            octagon(p, new RectF(getBounds()), cut);
            if (android.os.Build.VERSION.SDK_INT >= 30) outline.setPath(p);
        }

        @Override
        public void setAlpha(int a) {
            alpha = a;
            invalidateSelf();
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            fill.setColorFilter(cf);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** The lace along an edge: a red band (top to bottom gradient), dark seams every 12 dp and a gold dot in each. */
    static final class Lace extends Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int top, bottom, dot;
        private final float col, dotR;

        Lace(Context c, int top, int bottom, int dot) {
            this.top = top;
            this.bottom = bottom;
            this.dot = dot;
            col = Ui.dp(c, 12);
            dotR = Math.max(1f, Ui.dp(c, 1.1f));
        }

        @Override
        protected void onBoundsChange(Rect b) {
            p.setShader(null);
        }

        @Override
        public void draw(Canvas canvas) {
            final Rect b = getBounds();
            final Paint band = new Paint();
            band.setShader(new LinearGradient(0, b.top, 0, b.bottom, top, bottom, Shader.TileMode.CLAMP));
            canvas.drawRect(b, band);
            p.setColor(0x8C000000);
            for (float x = b.left; x < b.right; x += col) canvas.drawRect(x, b.top, x + 1, b.bottom, p);
            p.setColor(dot);
            for (float x = b.left + col / 2f; x < b.right; x += col) canvas.drawCircle(x, b.top + b.height() * 0.7f, dotR, p);
        }

        @Override
        public void setAlpha(int a) {
            p.setAlpha(a);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            p.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }
}
