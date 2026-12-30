package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * What will make co-op stutter on this phone, before it starts: only what Android and the app's own recommendations say
 * (CoopRules.trouble), each with its way out where there is one. Shown in a room and on the launcher's co-op window.
 */
final class CoopCheck {
    private CoopCheck() {}

    /** One line of the check: what is wrong and what a tap does about it (null: nothing the app can do). */
    static final class Line {
        final CoopRules.Trouble what;
        final String text, fix;

        Line(CoopRules.Trouble what, String text, String fix) {
            this.what = what;
            this.text = text;
            this.fix = fix;
        }
    }

    /** What the lines are made of, as this phone is now. Cheap enough for every few seconds. */
    static CoopRules.Phone look(Activity activity) {
        final CoopRules.Phone phone = new CoopRules.Phone();
        try {
            final WifiManager wifi = (WifiManager) activity.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            final WifiInfo now = wifi == null ? null : wifi.getConnectionInfo();
            if (now != null && now.getFrequency() > 0 && CoopStatus.connection(activity).startsWith("Wi-Fi")) {
                phone.wifiMhz = now.getFrequency();
                phone.wifiDbm = now.getRssi();
            }
        } catch (RuntimeException ignored) {
            // this phone doesn't say
        }
        try {
            final PowerManager power = activity.getSystemService(PowerManager.class);
            if (power != null) {
                phone.saver = power.isPowerSaveMode();
                phone.heat = power.getCurrentThermalStatus();
            }
        } catch (RuntimeException ignored) {
            // as above
        }
        final AppSettings settings = new AppSettings(activity);
        phone.fps = CoopSettings.battleFps(settings);
        phone.goodFps = new Recommended.Plan(activity, settings).fpsLimit;
        // In the game it is too late for this session: a tap would seem to have helped. The start screen's window says it.
        phone.gxThread = activity instanceof GameActivity || settings.gxThreadAtStart();
        return phone;
    }

    static List<Line> lines(CoopRules.Phone phone, boolean host) {
        final List<Line> lines = new ArrayList<>();
        for (CoopRules.Trouble t : CoopRules.trouble(phone, host)) {
            switch (t) {
                case SAVER: lines.add(new Line(t, Tr.t("Battery saver is on: it slows this phone down."), Tr.t("Turn Off"))); break;
                case HOT: lines.add(new Line(t, Tr.t("This phone is hot and slows itself down. Let it cool, off the charger."), null)); break;
                case GX_THREAD: lines.add(new Line(t, Tr.t("GX Thread is off: battles run slower on this phone."), Tr.t("Turn On"))); break;
                case FPS: lines.add(new Line(t, Tr.t("Battles at {now} FPS are above the recommendation for this phone.")
                        .replace("{now}", String.valueOf(phone.fps)), Tr.t("{n} FPS").replace("{n}", String.valueOf(phone.goodFps)))); break;
                case WEAK_WIFI: lines.add(new Line(t, Tr.t("The Wi-Fi signal is weak here. Move closer to the router."), null)); break;
                default: lines.add(new Line(t, Tr.t("This Wi-Fi is 2.4 GHz and stutters easily. If the router has a 5 GHz one, use that."),
                        Tr.t("Choose Wi-Fi"))); break;
            }
        }
        return lines;
    }

    /** Does what the line's button says; true when a setting of the game was changed. */
    static boolean fix(Activity activity, CoopRules.Trouble what) {
        switch (what) {
            case SAVER: open(activity, Settings.ACTION_BATTERY_SAVER_SETTINGS); return false;
            case WIFI_24: open(activity, Build.VERSION.SDK_INT >= 29 ? Settings.Panel.ACTION_WIFI : Settings.ACTION_WIFI_SETTINGS); return false;
            case GX_THREAD:
            case FPS: {
                final AppSettings settings = new AppSettings(activity);
                if (what == CoopRules.Trouble.GX_THREAD) settings.setGxThread(true);
                else CoopSettings.setBattleFps(activity, settings, new Recommended.Plan(activity, settings).fpsLimit);
                try {
                    AppFiles.writeConfig(activity, settings);
                } catch (Exception e) {
                    android.util.Log.e("Basara", "could not save the settings", e);
                }
                return true;
            }
            default: return false;
        }
    }

    private static void open(Activity activity, String page) {
        try {
            activity.startActivity(new Intent(page));
        } catch (RuntimeException e) {
            activity.startActivity(new Intent(Settings.ACTION_SETTINGS));
        }
    }

    /** The lines in one box, or one green line with what was looked at when nothing is wrong. */
    static View box(Context context, CoopRules.Phone phone, List<Line> lines, java.util.function.Consumer<CoopRules.Trouble> fix) {
        final LinearLayout box = new LinearLayout(context);
        box.setOrientation(LinearLayout.VERTICAL);
        final int side = Ui.dp(context, 12);
        box.setPadding(side, Ui.dp(context, 7), side, Ui.dp(context, 7));
        if (lines.isEmpty()) {
            box.setBackground(Ui.box(context, 0x1F000000 | Ui.SUCCESS & 0xFFFFFF, 0x60000000 | Ui.SUCCESS & 0xFFFFFF, Ui.RADIUS_CARD));
            final StringBuilder good = new StringBuilder();
            if (phone.wifiMhz >= 4900) good.append(phone.wifiMhz >= 5925 ? "Wi-Fi 6 GHz, " : "Wi-Fi 5 GHz, ");
            if (phone.heat >= 0) good.append(Tr.t("not hot")).append(", ");
            good.append(Tr.t("battery saver off"));
            box.addView(Ui.text(context, "✓  " + Tr.t("This phone is ready: ") + good + ".", 12, Ui.TEXT));
            return box;
        }
        box.setBackground(Ui.box(context, 0x1F000000 | Ui.PENDING & 0xFFFFFF, 0x80000000 | Ui.PENDING & 0xFFFFFF, Ui.RADIUS_CARD));
        for (Line line : lines) {
            final LinearLayout row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            if (box.getChildCount() > 0) row.setPadding(0, Ui.dp(context, 5), 0, 0);
            final TextView text = Ui.text(context, line.text, 12, Ui.TEXT);
            text.setPadding(0, 0, line.fix == null ? 0 : Ui.dp(context, 8), 0);
            row.addView(text, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (line.fix != null) row.addView(Ui.chip(context, line.fix, false, true, v -> fix.accept(line.what)));
            box.addView(row);
        }
        return box;
    }
}
