package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Context;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The testers' PGO recorder APK (1.0.9-pgogen, a version name with "pgogen"; its libmain is an MKW_PGO=generate
 * build): the game writes one profile a run into SB3Utage/pgo (runtime/src/pgo_recorder_android.cpp, every 60 s and
 * when the app leaves the screen), and Send PGO Profile (Settings > Saves & System) zips them for the developer.
 * tools/b-pgo-android.ps1 checks and merges what comes back; tools/pgo/BACA-DULU-PGO-ANDROID.txt is the testers' note.
 */
final class PgoRecorder {
    private static final String TAG = "Basara";

    private PgoRecorder() {}

    /** This APK records a PGO profile (its libmain is instrumented). */
    static boolean enabled() { return BuildConfig.VERSION_NAME.contains("pgogen"); }

    /** SB3Utage/pgo with file access (a file manager reaches it), else the app's own data folder's pgo. */
    static File dir(Context context) {
        File dir = AppFiles.homeSub("pgo");
        if (dir == null) {
            dir = new File(AppFiles.dataDir(context), "pgo");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    private static final String[] CLASS_IDS = {"entry", "low", "mid", "high"};

    /** Before the game's library loads (GameActivity): where the recorder writes and what it notes about the phone. */
    static void setEnv(Context context, AppSettings settings) throws ErrnoException {
        if (!enabled()) return;
        Os.setenv("BASARA_PGO_DIR", dir(context).getAbsolutePath(), true);
        final String gpu = settings.gpuName();
        final int mhz = DeviceProfile.maxCpuMhz();
        final long ram = DeviceProfile.ramMb(context);
        final android.app.ActivityManager am =
                (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        final DeviceProfile.PhoneClass phoneClass = DeviceProfile.phoneClass(gpu, mhz, ram, am != null && am.isLowRamDevice());
        final int index = Arrays.asList(DeviceProfile.PHONE_CLASSES).indexOf(phoneClass);
        Os.setenv("BASARA_PGO_CLASS", index >= 0 && index < CLASS_IDS.length ? CLASS_IDS[index] : "?", true);
        Os.setenv("BASARA_PGO_GPU", gpu, true);
        Os.setenv("BASARA_PGO_CPU_MHZ", String.valueOf(mhz), true);
        Os.setenv("BASARA_PGO_RAM_MB", String.valueOf(ram), true);
    }

    private static native boolean nativeDumpNow();

    /** A write of the running game's profile at once (off the UI thread: it takes up to a second); false: none. */
    static boolean dumpNow() {
        if (!enabled()) return false;
        try {
            return nativeDumpNow();
        } catch (UnsatisfiedLinkError e) {
            return false;  // the game's library is not loaded (the launcher), or not an instrumented one
        }
    }

    /** The recorded runs: each .profraw with its .json, oldest first. */
    static List<File> files(Context context) {
        final List<File> out = new ArrayList<>();
        final File[] all = dir(context).listFiles(f -> f.isFile()
                && (f.getName().endsWith(".profraw") || f.getName().endsWith(".json")));
        if (all == null) return out;
        Arrays.sort(all);
        out.addAll(Arrays.asList(all));
        return out;
    }

    /** "3 runs, 64 MB": what Send PGO Profile would send. */
    static String summary(Context context) {
        int runs = 0;
        long bytes = 0;
        for (File f : files(context)) {
            if (f.getName().endsWith(".profraw")) {
                ++runs;
                bytes += f.length();
            }
        }
        return String.format(Locale.ROOT, Tr.t("%d recorded runs, %d MB"), runs, bytes >> 20);
    }

    /**
     * Send PGO Profile: the game's profile written now (when it runs), then every run's .profraw and .json and the
     * phone's details in one zip (compressed: a profile is mostly zeros, ~20-30 MB raw), to Telegram's chat with
     * deoexp as Send Log to Telegram does it.
     */
    static void send(Activity activity) {
        Toast.makeText(activity, Tr.t("Preparing the PGO profile..."), Toast.LENGTH_SHORT).show();
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            try {
                dumpNow();
                final File zip = makeZip(app);
                if (zip == null) {
                    activity.runOnUiThread(() -> Toast.makeText(activity, Tr.t("No PGO profile yet: play first, at "
                            + "least a few minutes."), Toast.LENGTH_LONG).show());
                    return;
                }
                final String title = "PGO profile " + BuildConfig.VERSION_NAME + ": " + summary(app) + ", zip "
                        + (zip.length() >> 20) + " MB";
                activity.runOnUiThread(() -> LogShare.sendZip(activity, zip, title));
            } catch (IOException e) {
                Log.w(TAG, "PGO profile zip", e);
                activity.runOnUiThread(() -> Toast.makeText(activity, Tr.t("Could not make the log: ")
                        + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "pgo-share").start();
    }

    private static File makeZip(Context context) throws IOException {
        final List<File> files = files(context);
        boolean any = false;
        for (File f : files) any |= f.getName().endsWith(".profraw");
        if (!any) return null;
        final File dir = LogShareProvider.dir(context);
        final File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        final String stamp = new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ROOT).format(new java.util.Date());
        final String model = android.os.Build.MODEL == null ? "phone"
                : android.os.Build.MODEL.replaceAll("[^0-9A-Za-z._-]", "_");
        final File zip = new File(dir, "sb3utage-pgo-" + model + "-" + stamp + ".zip");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(zip))) {
            out.setLevel(Deflater.BEST_SPEED);  // a profile's zeros pack well even at the fastest level
            put(out, "device.txt", LogShare.deviceInfo(context).getBytes(StandardCharsets.UTF_8));
            final byte[] buffer = new byte[256 << 10];
            for (File f : files) {
                out.putNextEntry(new ZipEntry("pgo/" + f.getName()));
                try (InputStream in = new FileInputStream(f)) {
                    for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                }
                out.closeEntry();
            }
        }
        return zip;
    }

    private static void put(ZipOutputStream out, String name, byte[] data) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        out.write(data);
        out.closeEntry();
    }
}
