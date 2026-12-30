package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.widget.TextView;

import java.util.Locale;
import java.util.function.BooleanSupplier;

/** What a download that broke off says: a line while it goes on by itself, a window with the way on when it couldn't. */
final class DownloadSheet {
    private DownloadSheet() {}

    /** Download.Again for a progress window: its line says so until bytes come again; the log gets what happened. */
    static Download.Again line(Context context, Handler main, TextView label, BooleanSupplier cancelled, String url) {
        return (done, tries, why) -> {
            ErrorLog.write(context, "download broke off, going on by itself", String.format(Locale.ROOT, "after %d bytes, try %d of %d: %s\n%s",
                    done, tries, Download.RETRIES, why, url), null);
            main.post(() -> {
                if (!cancelled.getAsBoolean()) label.setText(Tr.t("Connection lost, going on…"));
            });
        };
    }

    /**
     * After Download.Broken, in place of the error window: nothing is wrong with the app, so no log to send. `kept`: the bytes are
     * still there. `retry` starts the same download again; the caller adds what else there is to do.
     */
    static Sheet broken(Activity activity, Download.Broken broken, boolean kept, String url, Runnable retry) {
        ErrorLog.write(activity, "download given up", url, broken);  // with the cause: the raw exception
        final String title = broken.begun ? Tr.t("The connection was lost") : Tr.t("The server can't be reached");
        final String about = !broken.begun ? Tr.t("Check the internet connection, then try again.")
                : kept ? Tr.t("What is downloaded is kept. Tap Continue Download to go on from there.") : Tr.t("Check the internet connection, then try again.");
        return new Sheet(activity, title, about)
                .action(broken.begun && kept ? Tr.t("Continue Download") : Tr.t("Try Again"), null, true, false, retry);
    }
}
