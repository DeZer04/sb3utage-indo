package io.github.dezer04.sb3utage;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * The admins' messages on the launcher's pages: the bell in the header with how many weren't read, a card on the first page for an
 * important one, the inbox, and the switch for the notifications (MessageJob). Asks the server when the screen comes to the front.
 */
final class MessageCenter {
    private static final int REQUEST_NOTIFY = 4101;
    /** The launcher only passes by at a restart, or with Start Game Directly: a bell that rang so short told nobody anything. */
    private static final long SEEN_MS = 5000;
    private static MessageCenter front;

    /** The launcher is on the screen. */
    static boolean open() { return front != null; }

    private final Activity activity;
    private final FrameLayout bell;
    private final LinearLayout card, settings;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable seen;
    private List<MessageList.Message> list = Collections.emptyList();

    MessageCenter(Activity activity) {
        this.activity = activity;
        bell = new FrameLayout(activity);
        card = new LinearLayout(activity);
        settings = new LinearLayout(activity);
        seen = () -> { if (front == this) MessageJob.seenInApp(activity, list); };
        activity.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override public void onActivityResumed(Activity a) { front = MessageCenter.this; look(); }
            @Override public void onActivityPaused(Activity a) {
                if (front == MessageCenter.this) front = null;
                main.removeCallbacks(seen);
            }
            @Override public void onActivityCreated(Activity a, Bundle b) { }
            @Override public void onActivityStarted(Activity a) { }
            @Override public void onActivityStopped(Activity a) { }
            @Override public void onActivitySaveInstanceState(Activity a, Bundle b) { }
            @Override public void onActivityDestroyed(Activity a) { }
        });
    }

    /** What is there now, and then what the server has. */
    private void look() {
        draw();
        new Thread(() -> {
            try {
                if (!AppMessages.fetch(activity.getApplicationContext())) return;
            } catch (RuntimeException e) {
                android.util.Log.w("Basara", "messages", e);
                return;
            }
            activity.runOnUiThread(() -> { if (!activity.isDestroyed()) draw(); });
        }, "messages").start();
    }

    // --- the launcher's pieces -------------------------------------------------------------------------

    /** The bell: how many weren't read, and a tap opens the inbox. Gone while there is no message at all. */
    View bell() { return bell; }

    /** On the first page: an important message until it is read, or once the question about notifications; else gone. */
    View card() { return card; }

    /** On the More page: the inbox and the switch. */
    View settings() { return settings; }

    /** Draws all of them again. */
    void draw() {
        list = AppMessages.list(activity);
        final int unread = AppMessages.unread(activity, list);
        main.removeCallbacks(seen);
        main.postDelayed(seen, SEEN_MS);
        MessageJob.schedule(activity);
        drawBell(unread);
        Ui.redraw(card, this::drawCard);
        Ui.redraw(settings, () -> drawSettings(unread));
    }

    private void drawBell(int unread) {
        bell.removeAllViews();
        bell.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        bell.setMinimumWidth(dp(44));
        bell.setMinimumHeight(dp(44));
        bell.setBackground(Ui.touchBox(activity, 0, 0, Ui.RADIUS_PILL));
        bell.addView(Ui.icon(activity, R.drawable.ic_bell, unread > 0 ? Ui.GOLD2 : Ui.SECONDARY, 23),
                new FrameLayout.LayoutParams(dp(23), dp(23), Gravity.CENTER));
        if (unread > 0) {
            final TextView count = Ui.text(activity, unread > 9 ? "9+" : String.valueOf(unread), 11, 0xFFFFFFFF);
            count.setTypeface(Typeface.DEFAULT_BOLD);
            count.setGravity(Gravity.CENTER);
            count.setIncludeFontPadding(false);
            count.setMinWidth(dp(18));
            count.setMinHeight(dp(18));
            count.setPadding(dp(4), 0, dp(4), 0);
            count.setBackground(Ui.box(activity, 0xFFC4272E, 0, Ui.RADIUS_PILL));
            bell.addView(count, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END));
        }
        bell.setContentDescription(unread == 0 ? Tr.t("Messages") : String.format(Locale.ROOT, Tr.t("Messages, %d new"), unread));
        bell.setOnClickListener(v -> show(null));
    }

    private void drawCard() {
        card.removeAllViews();
        card.setVisibility(View.GONE);
        MessageList.Message m = null;
        for (MessageList.Message x : list) if (m == null && x.important && !AppMessages.isRead(activity, x.id)) m = x;
        if (m == null && !askable()) return;
        card.setVisibility(View.VISIBLE);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.box(activity, Ui.CARD, m != null ? Ui.GOLD : Ui.BORDER, Ui.RADIUS_WINDOW));
        card.setPadding(dp(16), dp(12), dp(16), dp(14));
        final LinearLayout buttons = new LinearLayout(activity);
        buttons.setGravity(Gravity.END);
        if (m != null) {
            final String id = m.id;
            card.addView(Ui.caption(activity, Tr.t("Important")));
            card.addView(title(m.title, 16), Ui.matchWidth(dp(2)));
            final TextView text = Ui.text(activity, m.text.replaceAll("\\s+", " "), 13, Ui.SECONDARY);
            text.setMaxLines(2);
            text.setEllipsize(android.text.TextUtils.TruncateAt.END);
            card.addView(text, Ui.matchWidth(dp(2)));
            buttons.addView(Ui.textButton(activity, Tr.t("Read"), Ui.PRIMARY, v -> show(id)));
        } else {
            card.addView(title(Tr.t("Get a notification for new messages?"), 15));
            card.addView(Ui.text(activity, Tr.t("This phone looks a few times a day, never while you play."), 13, Ui.SECONDARY), Ui.matchWidth(dp(2)));
            buttons.addView(Ui.textButton(activity, Tr.t("Not Now"), Ui.PLAIN, v -> {
                AppMessages.prefs(activity).edit().putBoolean("question", true).apply();
                draw();
            }));
            final LinearLayout.LayoutParams yes = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            yes.leftMargin = dp(8);
            buttons.addView(Ui.textButton(activity, Tr.t("Turn On"), Ui.PRIMARY, v -> notifications(true)), yes);
        }
        card.addView(buttons, Ui.matchWidth(dp(10)));
    }

    /** Android 13 and newer: the notifications need a yes. Asked once, with the first message, when the game is set up. */
    private boolean askable() {
        return Build.VERSION.SDK_INT >= 33 && !list.isEmpty() && new AppSettings(activity).setupDone()
                && !AppMessages.prefs(activity).getBoolean("question", false) && !allowed();
    }

    private boolean allowed() {
        return Build.VERSION.SDK_INT < 33 || activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void drawSettings(int unread) {
        settings.removeAllViews();
        settings.setOrientation(LinearLayout.VERTICAL);
        settings.setBackground(Ui.box(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_WINDOW));
        settings.setPadding(dp(16), dp(14), dp(16), dp(16));
        settings.addView(Ui.caption(activity, Tr.t("Messages")));
        settings.addView(Ui.listRow(activity, Tr.t("Messages from the admins"), unread > 0 ? String.format(Locale.ROOT, Tr.t("%d not read"), unread)
                : list.isEmpty() ? Tr.t("No messages now") : Tr.t("All read"), v -> show(null)), Ui.matchWidth(dp(8)));
        settings.addView(toggle(), Ui.matchWidth(dp(8)));
    }

    private View toggle() {
        final boolean on = MessageJob.wanted(activity);
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(12), dp(8));
        row.setMinimumHeight(dp(52));
        row.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL + 2));
        final LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(title(Tr.t("Notifications"), 14.5f));
        words.addView(Ui.text(activity, Tr.t("New messages are announced on this phone, never while you play."), 12, Ui.SECONDARY), Ui.matchWidth(dp(1)));
        row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final View knob = Ui.toggle(activity, on);
        ((LinearLayout.LayoutParams) knob.getLayoutParams()).leftMargin = dp(12);
        row.addView(knob);
        row.setContentDescription(Tr.t("Notifications") + ": " + (on ? Tr.t("On") : Tr.t("Off")));
        row.setOnClickListener(v -> notifications(!on));
        return row;
    }

    /** The switch, or the card's yes: Android's own question where it has one, its settings where it no longer asks. */
    private void notifications(boolean on) {
        final SharedPreferences prefs = AppMessages.prefs(activity);
        prefs.edit().putBoolean("notify", on).putBoolean("question", true).apply();
        if (on && !MessageJob.wanted(activity)) {
            if (!allowed() && (!prefs.getBoolean("asked_android", false)
                    || activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
                prefs.edit().putBoolean("asked_android", true).apply();
                activity.requestPermissions(new String[] {Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFY);  // the answer: onActivityResumed
            } else {
                try {
                    activity.startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName()));
                } catch (ActivityNotFoundException e) {
                    Toast.makeText(activity, Tr.t("Allow notifications for SB3Utage in the phone's settings."), Toast.LENGTH_LONG).show();
                }
            }
        }
        draw();
    }

    // --- the inbox --------------------------------------------------------------------------------------

    void show(String id) {
        inbox(id).action(Tr.t("Close"), null, false, false, null).onDismiss(this::draw).show();
    }

    /** All messages, the one with `id` open; without one the only new one is, or none. */
    Sheet inbox(String id) {
        list = AppMessages.list(activity);
        final Sheet sheet = new Sheet(activity, Tr.t("Messages"), list.isEmpty() ? Tr.t("No messages now. News from the admins of Basara Server shows here.") : null);
        final List<Runnable> close = new ArrayList<>();
        final boolean one = AppMessages.unread(activity, list) == 1 || list.size() == 1;
        for (MessageList.Message m : list) {
            final boolean fresh = !AppMessages.isRead(activity, m.id);
            sheet.view(message(m, id != null ? m.id.equals(id) : one && (fresh || list.size() == 1), close));
        }
        return sheet;
    }

    /** One message: its title and the beginning; a tap opens the rest, and then it is read. */
    private View message(MessageList.Message m, boolean open, List<Runnable> close) {
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(11), dp(14), dp(12));
        box.setBackground(Ui.touchBox(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        final LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        final View dot = new View(activity);
        dot.setBackground(Ui.box(activity, 0xFFE0444B, 0, Ui.RADIUS_PILL));
        final LinearLayout.LayoutParams dotParams = new LinearLayout.LayoutParams(dp(8), dp(8));
        dotParams.rightMargin = dp(8);
        head.addView(dot, dotParams);
        dot.setVisibility(AppMessages.isRead(activity, m.id) ? View.GONE : View.VISIBLE);
        head.addView(Ui.text(activity, (m.important ? Tr.t("Important") + "  ·  " : "") + when(m.time) + (m.own ? "  ·  " + Tr.t("only for you") : ""), 12, m.important ? Ui.GOLD2 : Ui.MUTED),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(head);
        box.addView(title(m.title, 16), Ui.matchWidth(dp(3)));
        final TextView text = Ui.text(activity, m.text, 14, Ui.TEXT);
        text.setLineSpacing(0, 1.15f);
        box.addView(text, Ui.matchWidth(dp(4)));
        final LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.VERTICAL);
        if (m.url != null) buttons.addView(Ui.button(activity, 0, m.label, Ui.PRIMARY, v -> browse(m.url)), Ui.matchWidth(dp(12)));
        buttons.addView(Ui.button(activity, 0, Tr.t("Answer on Telegram"), Ui.PLAIN, v -> LogShare.openTelegram(activity)), Ui.matchWidth(dp(m.url != null ? 8 : 12)));
        box.addView(buttons);
        final Runnable shut = () -> {
            buttons.setVisibility(View.GONE);
            text.setMaxLines(2);
            text.setEllipsize(android.text.TextUtils.TruncateAt.END);
            text.setTextColor(Ui.SECONDARY);
        };
        final Runnable show = () -> {
            for (Runnable other : close) other.run();
            buttons.setVisibility(View.VISIBLE);
            text.setMaxLines(Integer.MAX_VALUE);
            text.setEllipsize(null);
            text.setTextColor(Ui.TEXT);
            dot.setVisibility(View.GONE);
            AppMessages.read(activity, m.id);
        };
        close.add(shut);
        shut.run();
        if (open) show.run();
        box.setOnClickListener(v -> { if (buttons.getVisibility() == View.VISIBLE) shut.run(); else show.run(); });
        return box;
    }

    private void browse(String url) {
        if (!MessageList.allowed(url)) return;
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(activity, url, Toast.LENGTH_LONG).show();  // no browser
        }
    }

    /** "Today, 19:42", "Yesterday, 08:10" or "24 Dec 2026". */
    private String when(long time) {
        final Locale locale = Tr.resolve(new AppSettings(activity).language()) == Tr.INDONESIAN ? new Locale("id") : Locale.ENGLISH;
        final ZonedDateTime then = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault());
        final long days = ChronoUnit.DAYS.between(then.toLocalDate(), Instant.ofEpochMilli(System.currentTimeMillis()).atZone(ZoneId.systemDefault()).toLocalDate());
        if (days != 0 && days != 1) return then.format(DateTimeFormatter.ofPattern("d MMM yyyy", locale));
        return Tr.t(days == 0 ? "Today" : "Yesterday") + ", " + then.format(DateTimeFormatter.ofPattern("HH:mm", locale));
    }

    private TextView title(String value, float size) {
        final TextView view = Ui.text(activity, value, size, Ui.TEXT);
        view.setTypeface(Ui.MEDIUM);
        return view;
    }

    private int dp(float value) { return Ui.dp(activity, value); }
}
