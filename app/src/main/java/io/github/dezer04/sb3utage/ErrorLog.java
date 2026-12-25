package io.github.dezer04.sb3utage;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.RandomAccessFile;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Logs/launcher.log: each error the app showed the player (a patch that didn't install, a game file it couldn't
 * load, an update that failed...) and each time the mods' files were made and why (Mods.build), newest last, with the stack trace when there is one. Send Log to Telegram and
 * Share Log put it in the zip, so a report no longer rests on a screenshot of the message (a damaged RVZ reached
 * us as a photo of the dialog, 2026-11-28). Past MAX the older half goes.
 */
final class ErrorLog {
    private ErrorLog() {}

    static final String NAME = "launcher.log";
    private static final long MAX = 256L << 10;

    /** Logs/launcher.log, or Android/data/.../files/Logs/launcher.log without "All files access". */
    static File file(Context context) {
        File dir = AppFiles.logsRoot();
        if (dir == null) {
            dir = new File(AppFiles.dataDir(context), "Logs");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return new File(dir, NAME);
    }

    /** Adds one error: when, the app's version, `title`, `message` and the stack trace of `cause` (may be null). */
    static synchronized void write(Context context, String title, String message, Throwable cause) {
        Log.w("Basara", title + ": " + message, cause);
        try {
            final StringBuilder text = new StringBuilder()
                    .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new Date()))
                    .append("  ").append(BuildConfig.VERSION_NAME).append("  ").append(title).append('\n');
            if (message != null && !message.trim().isEmpty()) text.append(message.trim()).append('\n');
            if (cause != null) {
                final StringWriter trace = new StringWriter();
                cause.printStackTrace(new PrintWriter(trace));
                text.append(trace);
            }
            text.append('\n');
            final File file = file(context);
            trim(file);
            try (OutputStream out = new FileOutputStream(file, true)) {
                out.write(text.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
            // The log must never be why an error dialog doesn't show.
        }
    }

    /** Keeps the newer half of a file past MAX, from the start of an entry. */
    private static void trim(File file) throws IOException {
        if (file.length() <= MAX) return;
        final byte[] tail;
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) {
            tail = new byte[(int) (MAX / 2)];
            in.seek(in.length() - tail.length);
            in.readFully(tail);
        }
        int start = 0;
        for (int i = 0; i + 1 < tail.length; ++i) {
            if (tail[i] == '\n' && tail[i + 1] == '\n') {
                start = i + 2;
                break;
            }
        }
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(tail, start, tail.length - start);
        }
    }
}
