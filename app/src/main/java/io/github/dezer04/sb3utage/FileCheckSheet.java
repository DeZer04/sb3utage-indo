package io.github.dezer04.sb3utage;

import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.view.WindowManager;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * "Check Game Files" on the More page and in the message about a damaged file: FileCheck in a sheet with a progress bar,
 * then what it found, in words. Never beside a running game; it waits while the app is left and ends with the page.
 */
final class FileCheckSheet {
    private static final String PREFS = "file_check";

    private final LauncherActivity activity;
    private final Runnable ended;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile FileCheck check;
    private boolean paused, stopped;

    private FileCheckSheet(LauncherActivity activity, Runnable ended) {
        this.activity = activity;
        this.ended = ended;
    }

    /** Starts it; `bar` and `box` are the launcher's own, `ended` runs once the sheet has gone. */
    static FileCheckSheet start(LauncherActivity activity, ProgressBar bar, TextView label, android.view.View box, Runnable ended) {
        final FileCheckSheet run = new FileCheckSheet(activity, ended);
        run.show(bar, label, box);
        return run;
    }

    /** The app is left, or back. */
    synchronized void pause(boolean pause) {
        paused = pause;
        if (check != null) check.pause(pause);
    }

    synchronized void cancel() {
        stopped = true;
        if (check != null) check.cancel();
    }

    private synchronized boolean take(FileCheck made) {
        check = made;
        made.pause(paused);
        return !stopped;
    }

    private void show(ProgressBar bar, TextView label, android.view.View box) {
        bar.setIndeterminate(true);
        label.setText(Tr.t("Looking at the game file…"));
        final Sheet sheet = new Sheet(activity, Tr.t("Check Game Files"), Tr.t("Reads and compares the game, the patch and the "
                + "mods in use. Nothing is changed. This can take a few minutes."))
                .view(box)
                .cancelable(false);
        sheet.actionStay(Tr.t("Cancel"), true, name -> {
            cancel();
            name.setText(Tr.t("Stopping…"));
        });
        sheet.show();
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            FileCheck.Report report = null;
            Throwable cause = null;
            try {
                report = run(app, (done, total) -> main.post(() -> {
                    bar.setIndeterminate(false);
                    bar.setProgress((int) (done * 1000 / Math.max(total, 1)));
                    label.setText(String.format(Locale.ROOT, Tr.t("%.1f of %.1f GB"), done / (double) (1 << 30),
                            total / (double) (1 << 30)));
                }));
            } catch (IOException | RuntimeException | OutOfMemoryError | UnsatisfiedLinkError e) {
                cause = e;
            }
            if (report != null) note(app, report);
            final FileCheck.Report found = report;
            final Throwable why = cause;
            main.post(() -> {
                sheet.dismiss();
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                ended.run();
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (found != null) result(activity, found, AppFiles.gameSource(app) == null).show();
                else if (why != null) LogShare.errorSheet(activity, Tr.t("Check Game Files"), String.valueOf(why.getMessage()), null, why).show();
            });
        }, "file-check").start();
    }

    /** Null when it was cancelled. */
    private FileCheck.Report run(Context app, FileCheck.Progress progress) throws IOException {
        final FileSums sums = FileSums.read(app.getAssets().open("file_sums.bin"));
        final ActivityManager am = app.getSystemService(ActivityManager.class);
        final FileCheck made = new FileCheck(sums, size -> fits(am, size), progress);
        if (!take(made)) return null;
        AppFiles.repairRuntime(app);

        final AppSettings settings = new AppSettings(app);
        final String id = settings.activePatch();
        final GamePatch.Info info = id.isEmpty() ? null : GamePatch.installed(id);
        final FileCheck.PatchAt patch = info == null ? null : new FileCheck.PatchAt(GamePatch.root(id), info.id, info.version,
                info.version.isEmpty() ? info.name : info.name + " " + info.version);
        final List<FileCheck.ModAt> mods = new ArrayList<>();
        for (Mods.Entry e : Mods.load(settings)) {
            // (without a sum of its own there is nothing to compare it with)
            if (e.on && e.mod.sha256.matches("[0-9a-fA-F]{64}")) mods.add(new FileCheck.ModAt(e.mod.name(), e.mod.sha256, e.mod.packageFile()));
        }

        final Uri uri = AppFiles.gameSource(app);
        if (uri == null) {
            final String problem = AppFiles.gameProblem(app);  // what the first page says about it
            return made.run(problem == null ? new FileCheck.Folder(AppFiles.gameDir(app), "unpacked") : null, problem, patch, mods);
        }
        ParcelFileDescriptor file = null;
        long disc = 0;
        try {
            String failure = null;
            try {
                file = app.getContentResolver().openFileDescriptor(uri, "r");
                if (file == null) throw new IOException(Tr.t("Couldn't open that file."));
            } catch (IOException | RuntimeException e) {
                failure = FileCheck.GONE;
            }
            if (failure == null) {
                try {
                    failure = AppFiles.headerProblem(DiscImport.readHeader(file.getFd()));  // another game under the same name
                    if (failure == null) disc = DiscImport.openGame(file.getFd());
                } catch (IOException e) {
                    failure = e.getMessage();
                }
            }
            return made.run(failure == null ? new Disc(file, disc) : null, failure, patch, mods);
        } finally {
            if (disc != 0) DiscImport.closeGame(disc);
            if (file != null) file.close();
        }
    }

    /** A film is held twice for a moment, by the disc reader and here: not when the phone hasn't got that much left. */
    private static boolean fits(ActivityManager am, long size) {
        if (Runtime.getRuntime().maxMemory() < size + (32L << 20)) return false;
        final ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(memory);
        return !memory.lowMemory && memory.availMem - memory.threshold > size * 2;
    }

    /** The game in an image, read in place. */
    private static final class Disc extends FileCheck.Image {
        private final ParcelFileDescriptor file;
        private final long disc;

        Disc(ParcelFileDescriptor file, long disc) {
            this.file = file;
            this.disc = disc;
        }

        @Override
        public byte[] read(String path) throws IOException { return DiscImport.readFile(disc, path); }

        @Override
        public boolean alive() {
            try {
                DiscImport.readHeader(file.getFd());
                return true;
            } catch (IOException e) {
                return false;
            }
        }

        @Override
        public String kind() {
            final byte[] start = new byte[4];
            try {
                if (android.system.Os.pread(file.getFileDescriptor(), start, 0, 4, 0) == 4) {
                    final String magic = new String(start, java.nio.charset.StandardCharsets.ISO_8859_1);
                    if (magic.startsWith("RVZ")) return "RVZ";
                    if (magic.equals("WBFS")) return "WBFS";
                }
            } catch (android.system.ErrnoException | java.io.InterruptedIOException | RuntimeException ignored) {
            }
            return "ISO";
        }
    }

    // --- what it found ---------------------------------------------------------------------------------

    /** The result in words. `unpacked`: the game is in the app, so choosing the game file again puts it right. */
    static Sheet result(LauncherActivity activity, FileCheck.Report r, boolean unpacked) {
        final StringBuilder text = new StringBuilder();
        final boolean gameBad = r.failure != null || !r.bad.isEmpty();
        if (FileCheck.GONE.equals(r.failure)) {
            line(text, Tr.t("The game file can't be opened: it was moved, renamed or deleted. Choose it again."));
        } else if (r.failure != null) {
            final boolean table = r.failure.equals(FileCheck.TABLE);
            // The disc reader's own words (cut short, damaged) are for the log: the player gets them plain, and translated.
            line(text, table && unpacked ? Tr.t("Its files are incomplete. Choose your ISO or RVZ again.")
                    : DamagedFile.explain(table || DamagedFile.fromReader(r.failure) ? DamagedFile.READER_DAMAGED : r.failure));
        } else if (gameBad) {
            line(text, String.format(Tr.t("Game: %1$d of %2$d files are damaged, for example %3$s."), r.bad.size(),
                    r.files, r.bad.get(0)));
            text.append(' ').append(unpacked ? Tr.t("Full storage or a cleaner app can do this. Choose your game file (ISO or RVZ) "
                    + "again, and the app unpacks it anew.") : DamagedFile.imageAdvice());
        } else if (r.game == null) {
            line(text, String.format(Tr.t("Game: readable to the end, but not a version we know (%d files differ). Normal for a game "
                    + "changed by somebody else. If it isn't, copy the game file again."), r.unknown));
        } else {
            line(text, String.format(Tr.t("Game: complete (%s)"), r.game.isEmpty() ? Tr.t("Japanese original") : r.game));
        }
        if (!r.tooBig.isEmpty()) line(text, String.format(Tr.t("%d large films can't be checked on this phone."), r.tooBig.size()));

        final boolean patchBad = r.patch == FileCheck.PatchState.CHANGED;
        if (r.patch == FileCheck.PatchState.COMPLETE) line(text, String.format(Tr.t("Patch: complete (%s)"), r.patchName));
        if (r.patch == FileCheck.PatchState.UNLISTED) {
            line(text, String.format(Tr.t("Patch: %s isn't in our list yet, so it wasn't checked."), r.patchName));
        }
        if (patchBad) {
            line(text, String.format(Tr.t("Patch: %d files are missing or changed."), r.patchBad));
            text.append(' ').append(Tr.t("Install the patch again in Manage Patches."));
        }
        if (r.modsRight > 0) line(text, String.format(Tr.t("Mods: %d complete"), r.modsRight));
        for (String mod : r.modsBad) line(text, String.format(Tr.t("The mod %s is damaged. Install it again."), mod));

        if (!r.damaged()) {
            return new Sheet(activity, r.allGood() ? Tr.t("All files are complete") : Tr.t("Check Game Files"), text.toString())
                    .action(Tr.t("OK"), null, true, false, null);
        }
        final Sheet sheet = LogShare.errorSheet(activity, Tr.t("Check Game Files"), text.toString(), r.logLine(), null);
        if (gameBad) sheet.action(Tr.t("Choose Game File"), null, false, false, activity::pickDisc);
        else if (patchBad) sheet.action(Tr.t("Manage Patches"), null, false, false, activity::managePatches);
        return sheet;
    }

    private static void line(StringBuilder text, String value) {
        if (text.length() > 0) text.append("\n\n");
        text.append(value);
    }

    // --- for the log -------------------------------------------------------------------------------------

    private static void note(Context context, FileCheck.Report report) {
        prefs(context).edit().putString("last", new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
                .format(new java.util.Date()) + ", " + BuildConfig.VERSION_NAME + ", " + report.logLine()).apply();
    }

    /** The last check, for the log the player sends; when it was made says whether it still holds. */
    static String logLine(Context context) {
        final String last = prefs(context).getString("last", null);
        return last == null ? "file check: never" : last;
    }

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }
}
