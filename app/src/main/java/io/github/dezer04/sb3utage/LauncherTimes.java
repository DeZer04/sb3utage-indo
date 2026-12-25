package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.view.FrameMetrics;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;

/**
 * How smoothly the launcher's pages run, one line for Send Log ("the launcher lags", POCO X6, 2026-12-22: nothing said
 * what held it up): the longest piece of work on the drawing thread while each page was open, the slow frames and what
 * their time went to, and how long reading the packages on the phone took. Kept in a file for the game's own menu, which
 * is another process.
 */
final class LauncherTimes {
    private static final String FILE = "launcher-times.txt";
    private static final String[] PAGES = {"Play", "Patch", "Mods", "More"};
    private static final int LONG_MS = 100, SLOW_MS = 32;

    private LauncherTimes() {}

    private static volatile int page;
    private static final long[] longest = new long[PAGES.length];
    private static final int[] holdUps = new int[PAGES.length];
    private static long started;      // the drawing thread's work under way: since when, on which page
    private static int startedPage;
    private static int frames, slow;
    private static String worst = "";
    private static long worstMs;
    private static volatile String packages = "not read yet";
    private static boolean watching;
    private static Handler frameThread;

    /** Starts watching `activity`'s frames and, once, the drawing thread. */
    static void watch(Activity activity) {
        if (!watching) {
            watching = true;
            // Two short lines a message, whichever part of the launcher sent it.
            Looper.getMainLooper().setMessageLogging(line -> {
                final long now = SystemClock.uptimeMillis();
                if (line.startsWith(">")) {
                    started = now;
                    startedPage = page;
                } else if (started != 0) {
                    final long took = now - started;
                    started = 0;
                    if (took > longest[startedPage]) longest[startedPage] = took;
                    if (took >= LONG_MS) ++holdUps[startedPage];
                }
            });
        }
        if (frameThread == null) {
            final HandlerThread thread = new HandlerThread("launcher-frames", android.os.Process.THREAD_PRIORITY_BACKGROUND);
            thread.start();
            frameThread = new Handler(thread.getLooper());
        }
        activity.getWindow().addOnFrameMetricsAvailableListener((window, m, dropped) -> frame(m), frameThread);
    }

    private static synchronized void frame(FrameMetrics m) {
        if (m.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1) return;  // the window's own start
        final long total = ms(m, FrameMetrics.TOTAL_DURATION);
        ++frames;
        if (total < SLOW_MS) return;
        ++slow;
        if (total <= worstMs) return;
        worstMs = total;
        worst = String.format(Locale.ROOT, ", worst %d ms (waited %d, input %d, layout %d, draw %d, sync %d, render %d, swap %d)", total,
                ms(m, FrameMetrics.UNKNOWN_DELAY_DURATION), ms(m, FrameMetrics.INPUT_HANDLING_DURATION),
                ms(m, FrameMetrics.LAYOUT_MEASURE_DURATION), ms(m, FrameMetrics.DRAW_DURATION), ms(m, FrameMetrics.SYNC_DURATION),
                ms(m, FrameMetrics.COMMAND_ISSUE_DURATION), ms(m, FrameMetrics.SWAP_BUFFERS_DURATION));
    }

    private static long ms(FrameMetrics m, int metric) { return m.getMetric(metric) / 1_000_000; }

    /** The page open from now on (LauncherActivity.TAB_*). */
    static void page(int tab) { page = tab; }

    /** The packages on the phone were read (Mods.offers). */
    static void packages(ModIndex index) {
        packages = String.format(Locale.ROOT, "%d .sb3umod on the phone read in %d ms (%d new, %d in full)", index.found, index.millis,
                index.looked, index.read);
    }

    private static String line() {
        final StringBuilder s = new StringBuilder(packages).append("; longest hold-up");
        for (int i = 0; i < PAGES.length; ++i) {
            s.append(i == 0 ? " " : ", ").append(PAGES[i]).append(' ').append(longest[i]).append(" ms");
            if (holdUps[i] > 0) s.append(" (").append(holdUps[i]).append(" over ").append(LONG_MS).append(')');
        }
        synchronized (LauncherTimes.class) {
            s.append("; ").append(frames).append(" frames, ").append(slow).append(" slow").append(worst);
        }
        return s.toString();
    }

    /** Keeps the line for the game's process (the launcher goes into the background). */
    static void save(Context context) {
        if (!watching) return;
        final File file = new File(context.getCacheDir(), FILE);
        final byte[] text = line().getBytes(StandardCharsets.UTF_8);
        new Thread(() -> {
            try {
                Files.write(file.toPath(), text);
            } catch (IOException | RuntimeException ignored) {
                // the log says less
            }
        }, "launcher-times").start();
    }

    /** The launcher's times now, or as it left them (the game's process). */
    static String logLine(Context context) {
        if (watching) return line();
        try {
            return new String(Files.readAllBytes(new File(context.getCacheDir(), FILE).toPath()), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return "?";
        }
    }
}
