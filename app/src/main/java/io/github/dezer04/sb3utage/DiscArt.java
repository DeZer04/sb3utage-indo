package io.github.dezer04.sb3utage;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Outline;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * The game's disc on the launcher's hero card, turning slowly. The picture is Capcom's, so the APK doesn't
 * carry it: as Dolphin does, it is downloaded once from GameTDB after the player has a game file and kept in
 * the app's files (art/S3HJ08_disc.png); until then, or offline, a plain drawn disc stands in.
 */
final class DiscArt {
    private DiscArt() {}

    private static final String URL_DISC = "https://art.gametdb.com/wii/disc/JA/S3HJ08.png";
    private static final int MAX_BYTES = 1 << 20;
    /** One full turn. */
    private static final long TURN_MS = 12000;

    private static File file(Context context) {
        return new File(new File(context.getFilesDir(), "art"), "S3HJ08_disc.png");
    }

    /** A round view `sizePx` wide: the disc when there is one, else the drawn stand-in; turning. */
    static ImageView view(Context context, int sizePx, boolean haveGame) {
        final ImageView disc = new ImageView(context);
        disc.setScaleType(ImageView.ScaleType.CENTER_CROP);
        disc.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        disc.setClipToOutline(true);
        disc.setElevation(Ui.dp(context, 6));
        disc.setContentDescription("Sengoku BASARA 3 Utage");
        final Bitmap cached = decode(file(context));
        if (cached != null) disc.setImageBitmap(cached);
        else disc.setImageDrawable(standIn(context, sizePx));
        final ObjectAnimator turn = ObjectAnimator.ofFloat(disc, View.ROTATION, 0f, 360f);
        turn.setDuration(TURN_MS);
        turn.setRepeatCount(ValueAnimator.INFINITE);
        turn.setInterpolator(new LinearInterpolator());
        disc.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { turn.start(); }
            @Override public void onViewDetachedFromWindow(View v) { turn.cancel(); }
        });
        if (cached == null && haveGame) fetch(context.getApplicationContext(), disc);
        return disc;
    }

    /** A dark disc with a ring and its hole, for before the picture (or without one). */
    private static Drawable standIn(Context context, int sizePx) {
        final GradientDrawable outer = new GradientDrawable();
        outer.setShape(GradientDrawable.OVAL);
        outer.setColor(Ui.RAISED);
        outer.setStroke(Ui.dp(context, 2), Ui.BORDER_STRONG);
        final GradientDrawable ring = new GradientDrawable();
        ring.setShape(GradientDrawable.OVAL);
        ring.setColor(0);
        ring.setStroke(Ui.dp(context, 1), Ui.ACCENT_SUBTLE);
        final GradientDrawable hole = new GradientDrawable();
        hole.setShape(GradientDrawable.OVAL);
        hole.setColor(Ui.BG);
        hole.setStroke(Ui.dp(context, 3), Ui.HOVER);
        final LayerDrawable layers = new LayerDrawable(new Drawable[] {outer, ring, hole});
        final int ringInset = sizePx / 5, holeInset = sizePx * 3 / 8;
        layers.setLayerInset(1, ringInset, ringInset, ringInset, ringInset);
        layers.setLayerInset(2, holeInset, holeInset, holeInset, holeInset);
        return layers;
    }

    private static Bitmap decode(File file) {
        if (!file.isFile() || file.length() == 0 || file.length() > MAX_BYTES) return null;
        return BitmapFactory.decodeFile(file.getPath());
    }

    /** Downloads the picture once (a PNG under 1 MB), keeps it, and shows it in `disc` when it comes. */
    private static void fetch(Context app, ImageView disc) {
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                final HttpURLConnection http = (HttpURLConnection) new URL(URL_DISC).openConnection();
                http.setConnectTimeout(8000);
                http.setReadTimeout(8000);
                http.setRequestProperty("User-Agent", "SB3Utage/" + BuildConfig.VERSION_NAME);
                if (http.getResponseCode() != 200) {
                    http.disconnect();  // outside the finally below: let the socket go here too
                    return;
                }
                final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                try (InputStream in = http.getInputStream()) {
                    final byte[] buffer = new byte[16 << 10];
                    for (int n; (n = in.read(buffer)) > 0; ) {
                        bytes.write(buffer, 0, n);
                        if (bytes.size() > MAX_BYTES) return;
                    }
                } finally {
                    http.disconnect();
                }
                final byte[] png = bytes.toByteArray();
                if (png.length < 8 || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') return;
                final Bitmap bitmap = BitmapFactory.decodeByteArray(png, 0, png.length);
                if (bitmap == null) return;
                final File file = file(app);
                //noinspection ResultOfMethodCallIgnored
                file.getParentFile().mkdirs();
                final File part = new File(file.getPath() + ".part");
                try (OutputStream out = new FileOutputStream(part)) {
                    out.write(png);
                }
                if (!part.renameTo(file)) return;
                main.post(() -> disc.setImageBitmap(bitmap));
            } catch (IOException | RuntimeException ignored) {
                // offline or GameTDB away: the stand-in stays, and the next start tries again
            }
        }, "disc-art").start();
    }
}
