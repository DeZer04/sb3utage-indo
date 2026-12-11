package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.widget.Toast;

import java.util.Locale;

/**
 * The texture mod tools of the in-game Settings > Textures, for making hero skins on the phone: Save
 * On-Screen Textures, Reload Textures and Texture Creator Mode. They run in aurora's
 * texture_replacement.cpp (through runtime/src/android/android_bridge.cpp); libmain.so is loaded in the
 * game only, so nothing here is called from the launcher.
 */
final class TextureTools {
    private static final String TAG = "Basara";
    /** How long a result is waited for: a busy scene is hundreds of PNGs on a slow phone. */
    private static final long WAIT_MS = 120_000;
    private static final long POLL_MS = 500;
    private static final Handler main = new Handler(Looper.getMainLooper());

    private TextureTools() {}

    private static native String nativeSnapshot();
    private static native int nativeSnapshotResult();
    private static native boolean nativeReload(String packs);
    private static native int nativeReloadResult();
    private static native void nativeSetWatch(boolean on);

    /**
     * Save On-Screen Textures: armed here, then `resume` closes the menu and the game draws on. Every
     * texture of its next frames is written to Textures/Dump/Snapshot_<date-time> with an index.txt; a
     * toast says when it is done.
     */
    static void snapshot(Activity activity, Runnable resume) {
        String folder;
        try {
            folder = nativeSnapshot();
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "texture tools missing from libmain.so", e);
            return;
        }
        if (folder == null) {
            toast(activity, Tr.t("The last snapshot is still being saved. Try again in a moment."));
            return;
        }
        resume.run();
        final String shown = folder.replace("/storage/emulated/0/", "");
        toast(activity, Tr.t("Saving the textures on screen to ") + shown + "…");
        poll(activity, TextureTools::nativeSnapshotResult, n -> toast(activity, String.format(Locale.ROOT,
                Tr.t("Saved %d textures to %s. Its index.txt lists them, most used first."), n, shown)));
    }

    /**
     * Reload Textures: the mods ticked now are read again and the replaced textures dropped, so an edited
     * PNG shows without a restart. It happens at the game's next frame, once `resume` closed the menu.
     */
    static void reload(Activity activity, AppSettings settings, Runnable resume) {
        boolean reloading;
        try {
            reloading = nativeReload(TexturePacks.gamePacks(activity, settings, AppFiles.textureDir()));
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "texture tools missing from libmain.so", e);
            return;
        }
        if (!reloading) {
            toast(activity, Tr.t("Custom Textures was off when the game started: Restart to use the mods."));
            return;
        }
        resume.run();
        poll(activity, TextureTools::nativeReloadResult, n -> toast(activity, String.format(Locale.ROOT,
                Tr.t("Textures reloaded: %d replacements from the ticked mods."), n)));
    }

    /** Texture Creator Mode switched while playing (at the start it comes from AURORA_TEXTURE_WATCH). */
    static void setWatch(boolean on) {
        try {
            nativeSetWatch(on);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "texture tools missing from libmain.so", e);
        }
    }

    /** Asks `result` twice a second until it is 0 or more (then `done` gets it) or WAIT_MS pass. */
    private static void poll(Activity activity, java.util.function.IntSupplier result,
                             java.util.function.IntConsumer done) {
        final long until = SystemClock.uptimeMillis() + WAIT_MS;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (activity.isFinishing()) return;
                final int n = result.getAsInt();
                if (n >= 0) {
                    done.accept(n);
                } else if (SystemClock.uptimeMillis() < until) {
                    main.postDelayed(this, POLL_MS);
                }
            }
        }, POLL_MS);
    }

    private static void toast(Activity activity, String text) {
        Toast.makeText(activity, text, Toast.LENGTH_LONG).show();
    }
}
