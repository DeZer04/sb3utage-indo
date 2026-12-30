package io.github.dezer04.sb3utage;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Crash reports that don't need the native log. A game that dies while loading libmain.so, or
 * before the runtime opens console.log, leaves nothing behind, so:
 * <ul>
 * <li>the :game process writes crash_java.txt for an uncaught Java exception, and</li>
 * <li>the launcher, the next time it opens, asks Android why :game ended
 * (ApplicationExitInfo) and writes last_crash.txt, plus the tombstone for a native crash
 * (last_crash_tombstone.pb, Android 12+).</li>
 * </ul>
 * Both go to the run's crash folder (/sdcard/SB3Utage/Logs/<start time>/crash).
 */
final class CrashReport {
    private static final String TAG = "Basara";
    private static final String PREFS = "crash_report";
    private static final String KEY_LAST = "last_exit_ms";

    private CrashReport() {}

    /**
     * The crash/ folder of the run: this process's run in :game, else (the launcher, after the game
     * ended) the newest run, which is the one that crashed. Android/data/.../files/Logs without
     * "All files access".
     */
    static File dir(Context context) {
        File run = AppFiles.currentRun;
        if (run == null) run = AppFiles.newestRunDir();
        final File dir = run != null ? new File(run, "crash") : new File(AppFiles.dataDir(context), "Logs");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /** In the :game process, before anything else: Java exceptions go to crash_java.txt. */
    static void installJavaHandler(Context context) {
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                final StringWriter trace = new StringWriter();
                error.printStackTrace(new PrintWriter(trace));
                write(new File(dir(app), "crash_java.txt"), header(app) + "thread: " + thread.getName()
                        + "\n\n" + trace);
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    /**
     * In the launcher: Java exceptions go to Logs/launcher_crash.txt (or Android/data/.../files/Logs),
     * newest first, so a launcher force close can be sent by hand when Share Log itself is what fails.
     */
    static void installLauncherHandler(Context context) {
        final Context app = context.getApplicationContext();
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                File dir = AppFiles.logsRoot();
                if (dir == null) {
                    dir = new File(AppFiles.dataDir(app), "Logs");
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
                final StringWriter trace = new StringWriter();
                error.printStackTrace(new PrintWriter(trace));
                write(new File(dir, "launcher_crash.txt"), header(app) + "thread: " + thread.getName()
                        + "\n\n" + trace);
            } catch (Throwable ignored) {
            }
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }

    /** Testing over adb: setprop debug.basara.test_crash java|native crashes the game at start. */
    static void testCrashIfAsked() {
        final String mode = Updater.debugProperty("debug.basara.test_crash", "");
        if (mode.equals("java")) throw new RuntimeException("test crash (debug.basara.test_crash)");
        if (mode.equals("native")) android.os.Process.sendSignal(android.os.Process.myPid(), 11);
    }

    /**
     * In the launcher: when :game ended abnormally since the last check, writes last_crash.txt and
     * returns a one-line reason for the player; null otherwise.
     */
    /**
     * The game process about to be ended on purpose (Quit, Stop, a restart): killProcess is a SIGKILL,
     * which Android reports as "signaled" like any other kill, so its pid is noted to tell them apart.
     */
    static void endedOnPurpose(Context context, int pid) {
        // The last few: one pid was overwritten when the launcher ended a game and started the next, and that
        // game ended too before the launcher looked; the first then read as "Game closed suddenly" (status 9, a
        // Poco F4 on 1.0.8).
        final List<String> pids = endedPids(context);
        pids.add(String.valueOf(pid));
        while (pids.size() > 8) pids.remove(0);
        try (OutputStream out = new FileOutputStream(new File(context.getFilesDir(), "ended_on_purpose"))) {
            out.write(String.join("\n", pids).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    private static List<String> endedPids(Context context) {
        final List<String> pids = new java.util.ArrayList<>();
        final File file = new File(context.getFilesDir(), "ended_on_purpose");
        try (InputStream in = new java.io.FileInputStream(file)) {
            final byte[] bytes = new byte[256];
            int n = 0;
            for (int got; n < bytes.length && (got = in.read(bytes, n, bytes.length - n)) > 0; ) n += got;
            for (String pid : new String(bytes, 0, n, StandardCharsets.UTF_8).split("\\s+")) {
                if (!pid.isEmpty()) pids.add(pid);
            }
        } catch (IOException ignored) {
        }
        return pids;
    }

    private static boolean wasEndedOnPurpose(Context context, int pid) {
        return endedPids(context).contains(String.valueOf(pid));
    }

    /** The run of the game the last report was about (checkLastGameExit), for lastCrashInGpuDriver. */
    private static volatile File lastExitRun;

    /**
     * Whether the last game run ended in a native crash (API 30+), for the renderer's pipeline crash guard
     * (AURORA_LAST_EXIT_CRASHED): pipelines in the driver at a crash mean its shader compiler crashed, while
     * a swipe out of Recents mid-build leaves them there too. Reads only: the launcher's notice is separate.
     */
    static boolean lastGameExitCrashed(Context context) {
        if (Build.VERSION.SDK_INT < 30) return false;
        try {
            final ActivityManager am = context.getSystemService(ActivityManager.class);
            if (am == null) return false;
            ApplicationExitInfo newest = null;
            for (ApplicationExitInfo exit : am.getHistoricalProcessExitReasons(context.getPackageName(), 0, 10)) {
                final String process = exit.getProcessName();
                if (process == null || !process.endsWith(":game")) continue;
                if (newest == null || exit.getTimestamp() > newest.getTimestamp()) newest = exit;
            }
            return newest != null && newest.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE;
        } catch (Throwable e) {
            return false;
        }
    }

    static String checkLastGameExit(Context context) {
        // Exit reasons are API 30: Android 10 shows no crash notice for the last run.
        if (Build.VERSION.SDK_INT < 30) return null;
        try {
            final ActivityManager am = context.getSystemService(ActivityManager.class);
            if (am == null) return null;
            final List<ApplicationExitInfo> exits =
                    am.getHistoricalProcessExitReasons(context.getPackageName(), 0, 10);
            final SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            final long seen = prefs.getLong(KEY_LAST, 0);
            ApplicationExitInfo newest = null;
            for (ApplicationExitInfo exit : exits) {
                final String process = exit.getProcessName();
                if (process == null || !process.endsWith(":game")) continue;
                if (newest == null || exit.getTimestamp() > newest.getTimestamp()) newest = exit;
            }
            if (newest == null || newest.getTimestamp() <= seen) return null;
            prefs.edit().putLong(KEY_LAST, newest.getTimestamp()).apply();
            if (!abnormal(newest.getReason())) return null;
            if (newest.getReason() == ApplicationExitInfo.REASON_OTHER
                    && closedByPlayer(newest.getDescription())) return null;
            if (newest.getReason() == ApplicationExitInfo.REASON_SIGNALED
                    && wasEndedOnPurpose(context, newest.getPid())) return null;

            // The run of the process that ended, not just the newest: a game started since (the launcher ending
            // one and starting the next) took the report, and its own run read as crashed.
            final File run = AppFiles.runDirOfPid(newest.getPid());
            lastExitRun = run;
            final File dir = run != null ? new File(run, "crash") : dir(context);
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            final StringBuilder text = new StringBuilder(header(context));
            text.append("game ended: ").append(stamp(newest.getTimestamp())).append('\n')
                    .append("reason: ").append(reasonName(newest.getReason()))
                    .append(" (").append(newest.getReason()).append(")\n")
                    .append("status: ").append(newest.getStatus()).append('\n')
                    .append("description: ").append(newest.getDescription()).append('\n')
                    .append("importance: ").append(newest.getImportance()).append('\n')
                    .append("pss: ").append(newest.getPss() / 1024).append(" MB, rss: ")
                    .append(newest.getRss() / 1024).append(" MB\n");
            try (InputStream trace = newest.getTraceInputStream()) {
                if (trace != null) {
                    if (newest.getReason() == ApplicationExitInfo.REASON_CRASH_NATIVE) {
                        final File pb = new File(dir, "last_crash_tombstone.pb");
                        try (OutputStream out = new FileOutputStream(pb)) {
                            AppFiles.copy(trace, out);
                        }
                        text.append("tombstone: ").append(pb.getName()).append('\n');
                    } else {
                        final java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                        AppFiles.copy(trace, bytes);
                        text.append("\ntrace:\n").append(bytes.toString("UTF-8"));
                    }
                }
            }
            final File log = new File(dir, "last_crash.txt");
            write(log, text.toString());
            // Android took back the memory of a game left in the background: the report stays, but it
            // isn't a crash to announce.
            if (newest.getReason() == ApplicationExitInfo.REASON_LOW_MEMORY
                    && newest.getImportance() > ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) return null;
            return reasonName(newest.getReason()) + " → " + log.getAbsolutePath();  // for the log and the report; the player reads explain()
        } catch (Throwable e) {
            Log.w(TAG, "could not read the game's last exit", e);
            return null;
        }
    }

    // The phones' graphics drivers (Mali, Adreno, PowerVR, the Vulkan loader). A crash inside one is usually the shader
    // caches: a Mali-G52 read past the end of a damaged pipeline cache in libGLES_mali.so at every start (1.0.7.2), a
    // PowerVR driver aborted in vulkan.mtk.so building a pipeline.
    private static final String[] GPU_DRIVER_LIBS = {"libGLES_mali", "libmali", "vulkan.", "libvulkan", "libufwriter",
            "libsrv_um", "libllvm-glnext", "libllvm-qcom", "libgsl", "libadreno", "libIMGegl", "libPVR", "libusc"};

    /**
     * Whether the crashed run's log (else the newest run's) puts its crash inside the phone's graphics driver: the runtime's "[runtime] host"
     * lines (the faulting pc and lr, then the host stack) at the end of console.log. The crash notice then offers
     * Clear Shader Cache.
     */
    static boolean lastCrashInGpuDriver() {
        final File run = lastExitRun != null ? lastExitRun : AppFiles.newestRunDir();
        if (run == null) return false;
        final File log = new File(new File(run, "log"), "console.log");
        try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(log, "r")) {
            final long tail = Math.min(in.length(), 64 * 1024);  // the crash is written last
            final byte[] bytes = new byte[(int) tail];
            in.seek(in.length() - tail);
            in.readFully(bytes);
            for (String line : new String(bytes, StandardCharsets.UTF_8).split("\n")) {
                if (!line.startsWith("[runtime] host")) continue;
                for (String lib : GPU_DRIVER_LIBS) {
                    if (line.contains(lib)) return true;
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "could not read the last run's log", e);
        }
        return false;
    }

    /**
     * Swiped out of Recents or cleared with its clean-up button: HyperOS and MIUI end the process as
     * REASON_OTHER with "SwipeUpClean" (or "OneKeyClean"), where AOSP says USER_REQUESTED. Not a crash.
     */
    private static boolean closedByPlayer(String description) {
        if (description == null) return false;
        final String d = description.toLowerCase(java.util.Locale.ROOT);
        return d.contains("swipe") || d.contains("clean") || d.contains("remove task") || d.contains("recent");
    }

    private static boolean abnormal(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_EXIT_SELF:
            case ApplicationExitInfo.REASON_USER_REQUESTED:
            case ApplicationExitInfo.REASON_USER_STOPPED:
            case ApplicationExitInfo.REASON_PACKAGE_UPDATED:
            case ApplicationExitInfo.REASON_PERMISSION_CHANGE:
                return false;
            default:
                return true;
        }
    }

    /** What the player reads for checkLastGameExit's line. */
    static String explain(String exit) {
        return exit.startsWith("ANR ") ? Tr.t("The game froze and was closed.")
                : exit.startsWith("low memory ") ? Tr.t("The phone ran out of memory and closed the game.")
                : Tr.t("The game stopped because of an error. What it noted has been kept.");
    }

    private static String reasonName(int reason) {
        switch (reason) {
            case ApplicationExitInfo.REASON_ANR: return "ANR";
            case ApplicationExitInfo.REASON_CRASH: return "Java crash";
            case ApplicationExitInfo.REASON_CRASH_NATIVE: return "native crash";
            case ApplicationExitInfo.REASON_DEPENDENCY_DIED: return "dependency died";
            case ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE: return "excessive resource usage";
            case ApplicationExitInfo.REASON_INITIALIZATION_FAILURE: return "initialization failure";
            case ApplicationExitInfo.REASON_LOW_MEMORY: return "low memory";
            case ApplicationExitInfo.REASON_SIGNALED: return "signaled";
            case ApplicationExitInfo.REASON_OTHER: return "other";
            default: return "unknown";
        }
    }

    static String header(Context context) {
        String version = "?";
        try {
            final android.content.pm.PackageInfo info =
                    context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            version = info.versionName + " (code " + info.getLongVersionCode() + ")";
        } catch (Exception ignored) {
        }
        final String soc = Build.VERSION.SDK_INT >= 31 ? Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL : Build.HARDWARE;
        return "app: " + context.getPackageName() + " " + version + "\n"
                + "device: " + Build.MANUFACTURER + " " + Build.MODEL + " (" + Build.DEVICE + "), soc " + soc + "\n"
                + "android: " + Build.VERSION.RELEASE + " (sdk " + Build.VERSION.SDK_INT + "), abi "
                + String.join(",", Build.SUPPORTED_ABIS) + "\n"
                + "ram: " + DeviceProfile.ramMb(context) + " MB, max cpu " + DeviceProfile.maxCpuMhz() + " MHz\n"
                + "written: " + stamp(System.currentTimeMillis()) + "\n";
    }

    private static String stamp(long ms) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date(ms));
    }

    private static void write(File file, String text) throws java.io.IOException {
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }
}
