package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.app.Application;
import android.content.ClipData;
import android.content.ActivityNotFoundException;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Developer > Share Log: the game runs under Logs/ in a list (start time, length, crashed or not), the
 * ones picked go into one zip with the device info and Config.toml, sent with Android's share sheet
 * (Discord, Telegram, WhatsApp, Drive, e-mail...). The newest run is picked by default, and with it the
 * newest one that crashed (or ran out of memory) in the last day: a tester often starts the game again after
 * a crash, which pushes the crashed run down, while a freeze ends in a run closed by hand that reads as no
 * crash at all. Picking only the crash sent an older run's boot crash with a freeze report (issue #3).
 *
 * <p>Send Log to Telegram (an error's sheet, the crash notice) makes the same zip with those default runs, the
 * error and the launcher's error log (ErrorLog), and hands it to the Telegram app with the phone's details as
 * its caption: the player picks the developer's chat (t.me/deoexp) and sends. Android gives no way to send a
 * file into one chat by itself without a bot, whose token would sit in the APK.
 */
final class LogShare {
    private LogShare() {}

    /**
     * Files bigger than this (memory dumps) are left out of the zip and listed in skipped.txt. 32 MB: with the
     * frame log on (the perf builds, BASARA_LOG_FPS) console.log grows ~8 MB an hour and compresses ~10 times.
     */
    private static final long MAX_FILE = 32L << 20;
    /** The shader list goes in whole up to this size (it compresses well). */
    private static final long SHADER_LIST_MAX = 64L << 20;
    /** Discord's upload limit without Nitro: a bigger zip gets a warning. */
    private static final long DISCORD_LIMIT = 10L << 20;

    static final class Run {
        final File dir;
        final long start, end;
        final boolean crashed;
        /** The exit reason from crash/last_crash.txt ("native crash", "signaled", "low memory"), or null. */
        final String reason;

        Run(File dir, long start, long end, String reason) {
            this.dir = dir;
            this.start = start;
            this.end = end;
            this.reason = reason;
            // CrashReport writes a report only for an exit the crash notice announces ("Game closed suddenly")
            // or a low-memory one. Counting only "crash" and "ANR" left out "signaled", a kill without a
            // tombstone: a Poco F4's sudden close on 1.0.8 sent only the run started after it (2026-12-04).
            this.crashed = reason != null && !"low memory".equals(reason);
        }

        boolean lowMemory() { return "low memory".equals(reason); }
    }

    /** The runs under Logs/, newest first. */
    static List<Run> runs() {
        final List<Run> list = new ArrayList<>();
        final File root = AppFiles.logsRoot();
        final File[] dirs = root == null ? null : root.listFiles(AppFiles::isRunDir);
        if (dirs == null) return list;
        java.util.Arrays.sort(dirs, (a, b) -> b.getName().compareTo(a.getName()));
        final java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT);
        for (File dir : dirs) {
            long start = dir.lastModified();
            try {
                start = format.parse(dir.getName().substring(0, 19)).getTime();
            } catch (Exception ignored) {
            }
            list.add(new Run(dir, start, Math.max(start, newest(dir)), exitReason(new File(dir, "crash"))));
        }
        return list;
    }

    /**
     * The "reason:" line of the run's crash report; "crash" for a report without one; null: no report.
     * Only the .txt reports are read, and only their start: the memory dumps next to them (mem1.bin and
     * 128 MB of mem2, mostly zeros, so one endless "line") ran the launcher out of memory.
     */
    private static String exitReason(File crash) {
        final File[] files = crash.listFiles(File::isFile);
        if (files == null || files.length == 0) return null;
        for (File f : files) {
            if (!f.getName().endsWith(".txt")) continue;
            final byte[] head = new byte[4096];
            int n = 0;
            try (InputStream in = new FileInputStream(f)) {
                for (int got; n < head.length && (got = in.read(head, n, head.length - n)) > 0; ) n += got;
            } catch (IOException ignored) {
                continue;
            }
            for (String line : new String(head, 0, n, StandardCharsets.UTF_8).split("\n")) {
                line = line.trim();
                // The runtime's own report (crash_sigsegv.txt...): its reason is a crash of some kind.
                if (line.startsWith("[runtime] reason: ")) return "crash: " + line.substring(18);
                if (line.startsWith("reason: ")) return line.substring(8).replaceAll(" \\(\\d+\\)$", "");
            }
        }
        return "crash";
    }

    private static long newest(File dir) {
        final File[] files = dir.listFiles();
        long best = 0;
        if (files == null) return best;
        for (File f : files) best = Math.max(best, f.isDirectory() ? newest(f) : f.lastModified());
        return best;
    }

    /** "Today, 10:12", "Yesterday, 10:12" or "2 Nov, 10:12", in the phone's language. */
    static String when(Run run) {
        final java.util.Calendar day = java.util.Calendar.getInstance();
        final java.util.Calendar then = java.util.Calendar.getInstance();
        then.setTimeInMillis(run.start);
        final String time = new java.text.SimpleDateFormat("HH:mm", Locale.getDefault()).format(then.getTime());
        if (sameDay(day, then)) return Tr.t("Today") + ", " + time;
        day.add(java.util.Calendar.DAY_OF_YEAR, -1);
        if (sameDay(day, then)) return Tr.t("Yesterday") + ", " + time;
        return new java.text.SimpleDateFormat("d MMM", Locale.getDefault()).format(then.getTime()) + ", " + time;
    }

    private static boolean sameDay(java.util.Calendar a, java.util.Calendar b) {
        return a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR)
                && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR);
    }

    /** "29 min played · Crashed" */
    static String describe(Run run) {
        final long minutes = Math.max(0, (run.end - run.start) / 60000);
        final String length = minutes < 1 ? Tr.t("Under 1 min played") : minutes + " " + Tr.t("min played");
        // Without a report the run may still have frozen and been closed by hand: Android records that as
        // the player's own close, not a crash.
        final String end = run.crashed ? Tr.t("Crashed")
                : run.lowMemory() ? Tr.t("Closed: phone ran out of memory")
                : Tr.t("No crash recorded");
        return length + " · " + end;
    }

    // --- device info ------------------------------------------------------------------------------

    private static String gpu;

    /** Phone, chip, Android, GPU, RAM and the app's version, one per line. */
    static String deviceInfo(Context context) {
        if (gpu == null) gpu = DeviceProfile.gpuName();
        final android.content.pm.PackageManager pm = context.getPackageManager();
        String vulkan = "?";
        for (android.content.pm.FeatureInfo f : pm.getSystemAvailableFeatures()) {
            if (android.content.pm.PackageManager.FEATURE_VULKAN_HARDWARE_VERSION.equals(f.name)) {
                vulkan = (f.version >> 22) + "." + ((f.version >> 12) & 0x3ff);
            }
        }
        final AppSettings settings = new AppSettings(context);
        return CrashReport.header(context)
                + "gpu: " + (gpu.isEmpty() ? "?" : gpu) + ", vulkan " + vulkan + "\n"
                + "gpu driver: " + (settings.gpuDriver().isEmpty() ? "system" : settings.gpuDriver())
                + ", renderer " + AppSettings.rendererName(settings.renderer()).toLowerCase(java.util.Locale.ROOT) + "\n"
                // What keys the shaders in pipeline_cache.db (tools/u-pipeline-seed.py refuses a
                // Disable Fog list: its rows lost the fog the game asks for).
                + "disable fog: " + (settings.disableFog() ? "on" : "off")
                + ", thermal control: " + (settings.thermalControl() ? "on" : "off")
                + ", game speed: " + settings.gameSpeed() + "%"
                + ", translation patch: " + GamePatch.logName(settings.activePatch())
                + ", graphics compatibility: " + settings.gpuCompat() + "\n"
                + "mods: " + Mods.logLine(context, settings) + "\n"
                + "launcher: " + LauncherTimes.logLine(context) + "\n"
                + controllers();
    }

    /**
     * A fingerprint each of the game file's, the active patch's and the mods' layer's files (names and sizes, what co-op
     * compares between two phones): two logs side by side show which of them differs. Reads the folders: off the UI thread.
     */
    private static String gameFiles(Context context) {
        final AppSettings settings = new AppSettings(context);
        final String active = settings.activePatch();
        String game, patch = "none", mods = "none";
        try (GamePatch.Originals originals = GamePatch.Originals.open(context)) {
            game = fingerprint(originals.read("sys/fst.bin"));
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            game = "? " + e;
        }
        try {
            if (!active.isEmpty()) patch = fingerprint(GamePatch.root(active));
            mods = fingerprint(Mods.overlayRoot(context, settings));
        } catch (RuntimeException e) {
            mods = "? " + e;
        }
        return "game files: " + game + "\npatch files: " + patch + "\nmod layer files: " + mods + "\n";
    }

    /** The same of a disc's file table: every entry but where its file lies (a dump made anew may move them). */
    static String fingerprint(byte[] fst) {
        if (fst == null || fst.length < 12) return "none";
        final java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(fst);
        final int entries = b.getInt(8);
        if (entries <= 0 || entries > fst.length / 12) return "?";
        final java.util.zip.CRC32 sum = new java.util.zip.CRC32();
        int files = 0;
        long total = 0;
        for (int i = 0; i < entries; ++i) {
            final boolean file = fst[i * 12] == 0;
            sum.update(fst, i * 12, 4);
            if (!file) sum.update(fst, i * 12 + 4, 4);
            sum.update(fst, i * 12 + 8, 4);
            if (!file) continue;
            ++files;
            total += b.getInt(i * 12 + 8) & 0xFFFFFFFFL;
        }
        sum.update(fst, entries * 12, fst.length - entries * 12);
        return String.format(Locale.ROOT, "%08x (%d files, %d B)", sum.getValue(), files, total);
    }

    /** "1a2b3c4d (2179 files, 412345678 B)" of the folders in `root`; the notes beside them (installed.json) differ. */
    static String fingerprint(File root) {
        if (root == null || !root.isDirectory()) return "none";
        final java.util.TreeMap<String, Long> files = new java.util.TreeMap<>();
        final File[] folders = root.listFiles(File::isDirectory);
        if (folders != null) for (File f : folders) sizes(f, f.getName(), files);
        final java.util.zip.CRC32 sum = new java.util.zip.CRC32();
        long total = 0;
        for (Map.Entry<String, Long> e : files.entrySet()) {
            sum.update((e.getKey() + '\t' + e.getValue() + '\n').getBytes(StandardCharsets.UTF_8));
            total += e.getValue();
        }
        return String.format(Locale.ROOT, "%08x (%d files, %d B)", sum.getValue(), files.size(), total);
    }

    private static void sizes(File dir, String path, Map<String, Long> out) {
        final File[] children = dir.listFiles();
        if (children == null) return;
        for (File f : children) {
            if (f.isDirectory()) sizes(f, path + '/' + f.getName(), out);
            else out.put(path + '/' + f.getName(), f.length());
        }
    }

    /**
     * The controllers Android sees, for reports of a gamepad that does nothing in the game (a PS3 pad,
     * cheap USB and Bluetooth pads): name, vendor:product, what it says it is, whether it has the gamepad
     * face buttons or only BUTTON_1..16, and its axes. The game's log says what SDL made of each
     * ("joystick added", "controller connected").
     */
    private static String controllers() {
        final StringBuilder out = new StringBuilder();
        for (int id : android.view.InputDevice.getDeviceIds()) {
            final android.view.InputDevice d = android.view.InputDevice.getDevice(id);
            if (d == null || d.isVirtual()) continue;
            final int s = d.getSources();
            final boolean pad = (s & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD;
            final boolean joystick = (s & android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK;
            final boolean dpad = (s & android.view.InputDevice.SOURCE_DPAD) == android.view.InputDevice.SOURCE_DPAD;
            final boolean keyboard = (s & android.view.InputDevice.SOURCE_KEYBOARD) == android.view.InputDevice.SOURCE_KEYBOARD;
            final boolean mouse = (s & android.view.InputDevice.SOURCE_MOUSE) == android.view.InputDevice.SOURCE_MOUSE;
            // The phone's own keys and touch screen are not external; a pad may report only keyboard or dpad.
            if (!pad && !joystick && !(d.isExternal() && (dpad || keyboard || mouse))) continue;
            final boolean[] keys = d.hasKeys(android.view.KeyEvent.KEYCODE_BUTTON_A, android.view.KeyEvent.KEYCODE_BUTTON_1);
            out.append("controller: ").append(d.getName())
                    .append(String.format(Locale.ROOT, " (%04x:%04x)", d.getVendorId(), d.getProductId()))
                    .append(pad ? " gamepad" : "").append(joystick ? " joystick" : "").append(dpad ? " dpad" : "")
                    .append(keyboard ? " keyboard" : "").append(mouse ? " mouse" : "")
                    .append(d.isExternal() ? "" : " built-in")
                    .append(", buttons A/B ").append(keys[0] ? "yes" : "no")
                    .append(", 1-16 ").append(keys[1] ? "yes" : "no")
                    .append(", axes ").append(d.getMotionRanges().size())
                    .append(org.libsdl.app.SDLControllerManager.isDeviceSDLJoystick(id) ? ", a gamepad to the game" : ", no gamepad to the game")
                    .append('\n');
        }
        return out.length() > 0 ? out.toString() : "controller: none connected\n";
    }

    static void copyDeviceInfo(Context context) {
        final ClipboardManager clip = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clip == null) return;
        clip.setPrimaryClip(ClipData.newPlainText("Device info", deviceInfo(context)));
        Toast.makeText(context, Tr.t("Copied."), Toast.LENGTH_SHORT).show();
    }

    // --- the picker -------------------------------------------------------------------------------

    static void show(Activity activity) {
        final List<Run> runs = runs();
        if (runs.isEmpty()) {
            new Sheet(activity, Tr.t("Share Log"), Tr.t("No game runs in Logs yet. Play once, then come back."))
                    .action(Tr.t("OK"), null, true, false, null).show();
            return;
        }
        final boolean[] picked = defaultPicks(runs);
        final LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < runs.size(); ++i) {
                final int index = i;
                final Run run = runs.get(i);
                final LinearLayout row = new LinearLayout(activity);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 10), Ui.dp(activity, 12), Ui.dp(activity, 10));
                row.setBackground(Ui.touchBox(activity, picked[i] ? Ui.ACCENT_SUBTLE : Ui.BG,
                        picked[i] ? Ui.ACCENT : Ui.BORDER, 10));
                final LinearLayout words = new LinearLayout(activity);
                words.setOrientation(LinearLayout.VERTICAL);
                final TextView title = Ui.text(activity, when(run), 15, Ui.TEXT);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                words.addView(title);
                words.addView(Ui.text(activity, describe(run), 13,
                        run.crashed ? Sheet.WARNING_TEXT : run.lowMemory() ? Ui.WARNING : Ui.SECONDARY));
                row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                row.addView(Ui.toggle(activity, picked[i]));
                row.setClickable(true);
                row.setOnClickListener(v -> {
                    picked[index] = !picked[index];
                    draw[0].run();
                });
                list.addView(row, Ui.matchWidth(i == 0 ? 0 : Ui.dp(activity, 6)));
            }
        };
        draw[0].run();
        new Sheet(activity, Tr.t("Share Log"), Tr.t("Each one is a time you played. The newest is picked, "
                + "and the last crash too. For a freeze, pick the time it froze. Then send it to Discord or any app."))
                .view(list)
                .action(Tr.t("Share"), null, true, false, () -> {
                    final List<Run> chosen = new ArrayList<>();
                    for (int i = 0; i < runs.size(); ++i) if (picked[i]) chosen.add(runs.get(i));
                    if (chosen.isEmpty()) {
                        Toast.makeText(activity, Tr.t("Pick at least one run."), Toast.LENGTH_SHORT).show();
                        return;
                    }
                    share(activity, chosen);
                })
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    /** The newest run, and the newest that crashed (or ran out of memory) when that was in the last day. */
    private static boolean[] defaultPicks(List<Run> runs) {
        final boolean[] picked = new boolean[runs.size()];
        if (runs.isEmpty()) return picked;
        picked[0] = true;
        int crash = -1;
        for (int i = 0; i < runs.size() && crash < 0; ++i) if (runs.get(i).crashed) crash = i;
        for (int i = 0; i < runs.size() && crash < 0; ++i) if (runs.get(i).lowMemory()) crash = i;
        if (crash > 0 && System.currentTimeMillis() - runs.get(crash).start < 24L * 60 * 60 * 1000) picked[crash] = true;
        return picked;
    }

    private static void share(Activity activity, List<Run> runs) {
        Toast.makeText(activity, Tr.t("Preparing the log..."), Toast.LENGTH_SHORT).show();
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            try {
                final File zip = makeZip(app, runs, null);
                activity.runOnUiThread(() -> {
                    if (zip.length() > DISCORD_LIMIT) {
                        Toast.makeText(activity, String.format(Locale.ROOT, Tr.t("The log is %.1f MB, over "
                                + "Discord's 10 MB: pick fewer runs for Discord."), zip.length() / 1048576.0),
                                Toast.LENGTH_LONG).show();
                    }
                    final Uri uri = Uri.parse("content://" + LogShareProvider.authority() + "/" + zip.getName());
                    final Intent send = new Intent(Intent.ACTION_SEND)
                            // A zip: only apps that take files (Discord, Telegram, WhatsApp, Drive...).
                            .setType("application/zip")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_SUBJECT, zip.getName())
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    send.setClipData(ClipData.newRawUri(zip.getName(), uri));
                    activity.startActivity(Intent.createChooser(send, Tr.t("Share Log")));
                });
            } catch (IOException e) {
                activity.runOnUiThread(() -> Toast.makeText(activity, Tr.t("Could not make the log: ")
                        + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "log-share").start();
    }

    // --- Telegram -----------------------------------------------------------------------------------

    /** The developer's Telegram: help, and where Send Log to Telegram goes. */
    static final String TELEGRAM_URL = "https://t.me/deoexp";
    /** Telegram and its common forks, tried in this order; with none of them, the share sheet. */
    private static final String[] TELEGRAM_APPS = {"org.telegram.messenger", "org.telegram.messenger.web",
            "org.telegram.messenger.beta", "org.thunderdog.challegram", "tw.nekomimi.nekogram", "nekox.messenger",
            "org.telegram.plus"};

    /** The developer's chat in Telegram (or the browser). */
    static void openTelegram(Activity activity) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM_URL)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, TELEGRAM_URL, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * An error the player sees, noted in the error log first, with Report a Problem and Send Log to Telegram above OK.
     * `detail` (the file's path, a version; may be null) goes only into the log and the report, `cause` (may be null) into
     * the log with its stack trace.
     */
    static Sheet errorSheet(Activity activity, String title, String body, String detail, Throwable cause) {
        return errorSheet(activity, title, body, detail, cause, null);
    }

    /** `kind`: what the report starts with, one of Reports.KINDS, or null. */
    static Sheet errorSheet(Activity activity, String title, String body, String detail, Throwable cause, String kind) {
        final String report = detail == null ? body : body + "\n\n" + detail;
        ErrorLog.write(activity, title, report, cause);
        // The disc reader's "looks damaged" line in plain words (DamagedFile); the log keeps the reader's own.
        return new Sheet(activity, title, DamagedFile.explain(body))
                .action(Tr.t("Report a Problem"), Tr.t("Straight to the developer, with the log."), true, false,
                        () -> ReportSheet.open(activity, title + "\n" + report, kind))
                .action(Tr.t("Send Log to Telegram"), Tr.t("The log and this phone's details, to the developer "
                        + "(t.me/deoexp)"), false, false, () -> sendToTelegram(activity, title + "\n" + report))
                .action(Tr.t("OK"), null, false, false, null);
    }

    /** Send Log to Telegram from the first page: how it goes (toTelegram takes two trips), then it. */
    static void askTelegram(Activity activity) {
        if (!AppFiles.hasFileAccess(activity)) {
            openTelegram(activity);  // no log can be read: the chat, at least
            return;
        }
        final List<Run> all = runs();
        new Sheet(activity, Tr.t("Send Log to Telegram"), all.isEmpty() ? Tr.t("No game runs in Logs yet: this phone's details and the "
                + "app's error log are sent.") : String.format(Tr.t("The last time you played: %s."), when(all.get(0))))
                .step("1", Tr.t("Telegram opens the chat with deoexp"), Tr.t("This phone's details are typed in already. Say what happened, then send."))
                .step("2", Tr.t("Come back to SB3Utage"), Tr.t("Telegram's list of chats opens for the log file."))
                .step("3", Tr.t("Choose deoexp again, then send"), null)
                .action(Tr.t("Continue"), null, true, false, () -> sendToTelegram(activity, null))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    /** The default runs, the launcher's log and `error` (may be null) in a zip, handed to Telegram. */
    static void sendToTelegram(Activity activity, String error) {
        Toast.makeText(activity, Tr.t("Preparing the log..."), Toast.LENGTH_SHORT).show();
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            try {
                final List<Run> all = runs();
                final boolean[] picked = defaultPicks(all);
                final List<Run> chosen = new ArrayList<>();
                for (int i = 0; i < all.size(); ++i) if (picked[i]) chosen.add(all.get(i));
                final File zip = makeZip(app, chosen, error);
                final String caption = caption(app, error);
                activity.runOnUiThread(() -> toTelegram(activity, zip, caption));
            } catch (IOException e) {
                activity.runOnUiThread(() -> Toast.makeText(activity, Tr.t("Could not make the log: ")
                        + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }, "log-telegram").start();
    }

    /** A zip made elsewhere (PgoRecorder's) to deoexp's chat in Telegram, as Send Log to Telegram sends its own. */
    static void sendZip(Activity activity, File zip, String title) {
        toTelegram(activity, zip, caption(activity, title));
    }

    /** The message under the zip: the app, the phone and the error's first lines. */
    private static String caption(Context context, String error) {
        final StringBuilder text = new StringBuilder("SB3Utage log (t.me/deoexp)\n");
        for (String line : CrashReport.header(context).split("\n")) {
            if (line.startsWith("app: ") || line.startsWith("device: ") || line.startsWith("android: ")
                    || line.startsWith("ram: ")) text.append(line).append('\n');
        }
        if (gpu == null) gpu = DeviceProfile.gpuName();
        if (!gpu.isEmpty()) text.append("gpu: ").append(gpu).append('\n');
        if (error != null && !error.trim().isEmpty()) {
            final String e = error.trim();
            text.append('\n').append(e.length() > 600 ? e.substring(0, 600) + "…" : e);
        }
        return text.toString();
    }

    /**
     * Telegram lets no other app put a file into one chat by itself (its direct share needs a secret only
     * Telegram holds, LaunchActivity's directShareHash), and a player who never wrote to deoexp didn't find
     * the chat in its share list. So two steps: the developer's chat opens first with the phone's details
     * typed in (tg://resolve with text, which finds the chat for anyone), and once the player sent that and
     * came back, the zip goes to Telegram's share list, where deoexp is now at the top.
     */
    private static void toTelegram(Activity activity, File zip, String caption) {
        final Uri chat = Uri.parse("tg://resolve?domain=deoexp&text=" + Uri.encode(caption));
        // startActivity reaches an app by its package without a <queries> entry; a missing one throws.
        for (String app : TELEGRAM_APPS) {
            try {
                activity.startActivity(new Intent(Intent.ACTION_VIEW, chat).setPackage(app));
            } catch (ActivityNotFoundException ignored) {
                continue;
            }
            Toast.makeText(activity, Tr.t("Press Send in the chat with deoexp, then come back to SB3Utage for "
                    + "the log file."), Toast.LENGTH_LONG).show();
            shareWhenBack(activity, () -> {
                shareZip(activity, zip, app);
                Toast.makeText(activity, Tr.t("Choose deoexp at the top of the list, then send."),
                        Toast.LENGTH_LONG).show();
            });
            return;
        }
        Toast.makeText(activity, Tr.t("Telegram isn't installed: send the log to t.me/deoexp from another app."),
                Toast.LENGTH_LONG).show();
        shareZip(activity, zip, null);
    }

    /** The zip to Telegram (`app`), or to Android's share sheet when `app` is null. */
    private static void shareZip(Activity activity, File zip, String app) {
        final Uri uri = Uri.parse("content://" + LogShareProvider.authority() + "/" + zip.getName());
        final Intent send = new Intent(Intent.ACTION_SEND)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_TEXT, "SB3Utage log")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newRawUri(zip.getName(), uri));
        if (app != null) {
            try {
                activity.startActivity(new Intent(send).setPackage(app));
                return;
            } catch (ActivityNotFoundException ignored) {
            }
        }
        activity.startActivity(Intent.createChooser(send, Tr.t("Share Log")));
    }

    /** Runs `then` once, the next time `activity` comes back to the screen. */
    private static void shareWhenBack(Activity activity, Runnable then) {
        final Application application = activity.getApplication();
        application.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity resumed) {
                if (resumed != activity) return;
                application.unregisterActivityLifecycleCallbacks(this);
                then.run();
            }
            @Override public void onActivityDestroyed(Activity destroyed) {
                if (destroyed == activity) application.unregisterActivityLifecycleCallbacks(this);
            }
            @Override public void onActivityCreated(Activity a, android.os.Bundle state) {}
            @Override public void onActivityStarted(Activity a) {}
            @Override public void onActivityPaused(Activity a) {}
            @Override public void onActivityStopped(Activity a) {}
            @Override public void onActivitySaveInstanceState(Activity a, android.os.Bundle state) {}
        });
    }

    /**
     * cache/share/basara-log-<time>.zip: each run under its folder name, plus device.txt, Config.toml, the
     * launcher's error log and crash, and error.txt with `error` (may be null).
     */
    private static File makeZip(Context context, List<Run> runs, String error) throws IOException {
        final File dir = LogShareProvider.dir(context);
        final File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
        }
        final String stamp = new java.text.SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ROOT).format(new java.util.Date());
        final File zip = new File(dir, "basara-log-" + stamp + ".zip");
        write(context, runs, error, zip, 0);
        return zip;
    }

    /** Report a Problem: the zip of Send Log to Telegram, at most `limit` bytes and without the game's memory. Off the UI thread. */
    static void reportZip(Context context, String error, File zip, long limit) throws IOException {
        final List<Run> all = runs();
        final boolean[] picked = defaultPicks(all);
        final List<Run> chosen = new ArrayList<>();
        for (int i = 0; i < all.size(); ++i) if (picked[i]) chosen.add(all.get(i));
        write(context, chosen, error, zip, limit);
    }

    /** `limit` 0: as large as it gets. */
    private static void write(Context context, List<Run> runs, String error, File zip, long limit) throws IOException {
        final LogZip out = new LogZip(new ReportScrub(ModLibrary.secrets(context)));
        out.add("device.txt", deviceInfo(context) + DevTools.logLine(context) + "\n"
                + new AppSettings(context).extraCheatsLine() + "\n" + gameFiles(context) + FileCheckSheet.logLine(context) + "\n");
        if (error != null) out.add("error.txt", error);
        final File errors = ErrorLog.file(context);
        out.add(ErrorLog.NAME, errors, LogZip.WHOLE, MAX_FILE);
        out.add("launcher_crash.txt", new File(errors.getParentFile(), "launcher_crash.txt"), LogZip.WHOLE, MAX_FILE);
        out.add("Config.toml", new File(AppFiles.dataDir(context), "Config.toml"), LogZip.WHOLE, MAX_FILE);
        for (int i = 0; i < runs.size(); ++i) {
            addTree(out, runs.get(i).dir, runs.get(i).dir.getName(), i == 0 ? LogZip.NEWEST : LogZip.OLDER, limit > 0);
        }
        // The player's shader list (Cache/pipeline_cache.db and its write-ahead log): merged into the
        // list the next APK bundles (tools/u-pipeline-seed.py), so the stages anyone has played build
        // their shaders on the Preparing shaders screen for everyone instead of mid-battle. It
        // compresses to a small part of its size, so the per-file limit does not apply.
        // pipeline_cache.db-skip: the shaders that were in the GPU driver when the game last stopped
        // (aurora gfx/pipeline_cache.cpp, open_pipeline_build_guard), left out of the prewarm.
        for (String db : new String[] {"pipeline_cache.db", "pipeline_cache.db-wal", "pipeline_cache.db-skip"}) {
            final File f = new File(new File(AppFiles.dataDir(context), "Cache"), db);
            if (f.length() <= SHADER_LIST_MAX) out.add("shaders/" + db, f, LogZip.SHADERS, SHADER_LIST_MAX);
        }
        out.write(zip, limit);
    }

    private static void addTree(LogZip out, File dir, String path, int kind, boolean noMemory) {
        final File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File f : files) {
            final String name = path + "/" + f.getName();
            if (f.isDirectory()) addTree(out, f, name, kind, noMemory);
            else if (noMemory && name.endsWith(".bin")) out.leaveOut(name, f);
            else out.add(name, f, kind, MAX_FILE);
        }
    }
}
