package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.util.DisplayMetrics;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Settings > Recommended for This Phone (1.0.9): what this kind of phone (DeviceProfile.PHONE_CLASSES) is recommended
 * for the settings that cost most in battle, which of them are above it now, and Use Recommended in one tap (Undo
 * puts back what was there). On an entry-level or low-end phone, raising one of them above it shows a short warning
 * with what it costs. Nothing changes without the player's tap: existing settings stay as they are.
 *
 * <p>Why: in 172 player logs (2026-12-02) the weakest phones' players had raised settings above the device profile
 * (Camera Distance 2x, 1.5x 3D Resolution, Dynamic Resolution and the FPS Limit off), and an OPPO A54's battles ran
 * at 18-29 fps. GX Thread is recommended on every phone: an OPPO A16 ran 1.0.9 with it off, and nothing said so.
 */
final class Recommended {
    private Recommended() {}

    static final String KEY_RESOLUTION = "resolution_scale", KEY_FPS_LIMIT = "fps_limit",
            KEY_DYNAMIC = "dynamic_resolution", KEY_CAMERA = "camera_distance", KEY_WIDER = "real_widescreen",
            KEY_GX_THREAD = "gx_thread";

    private static int cachedCpuMhz = -1;
    private static long cachedRamMb;
    private static boolean cachedLowRam;

    /** This phone's class and its recommended values. */
    static final class Plan {
        final DeviceProfile.PhoneClass phoneClass;
        final String gpu;
        final int cpuMhz;
        final long ramMb;
        final float resolution;
        final int fpsLimit;
        final boolean dynamicResolution;  // recommended on
        final int cameraDistance;
        final boolean widerViewOff;       // recommended off
        final float screenScale;          // what "Match screen" renders at (the screen's short side / 480)

        Plan(Activity activity, AppSettings settings) {
            gpu = settings.gpuName();
            if (cachedCpuMhz < 0) {
                // Read once a process: the menu works one out at every draw and change.
                final ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
                cachedLowRam = am != null && am.isLowRamDevice();
                cachedRamMb = DeviceProfile.ramMb(activity);
                cachedCpuMhz = DeviceProfile.maxCpuMhz();
            }
            cpuMhz = cachedCpuMhz;
            ramMb = cachedRamMb;
            phoneClass = DeviceProfile.phoneClass(gpu, cpuMhz, ramMb, cachedLowRam);
            // At most what the class is recommended, what the GPU was found to hold (the device profile's pick), and
            // 0.75x on a 4 GB phone, as the first-run profile does.
            float scale = Math.min(phoneClass.resolution, DeviceProfile.scaleFor(gpu));
            if (ramMb > 0 && ramMb < 4608) scale = Math.min(scale, 0.75f);
            resolution = scale;
            fpsLimit = phoneClass.fpsLimit;
            dynamicResolution = phoneClass.dynamicResolution;
            cameraDistance = phoneClass.cameraDistance;
            widerViewOff = phoneClass.widerViewOff;
            final DisplayMetrics m = SettingsMenu.screenMetrics(activity);
            screenScale = Math.min(m.widthPixels, m.heightPixels) / 480f;
        }

        /** "Low-end phone (Mali-G57 MC2, 2.2 GHz, 4 GB RAM)". */
        String describe() {
            final StringBuilder s = new StringBuilder(Tr.t(phoneClass.name)).append(" (");
            s.append(gpu.isEmpty() ? "GPU ?" : gpu);
            if (cpuMhz > 0) s.append(", ").append(String.format(Locale.ROOT, "%.1f GHz", cpuMhz / 1000f));
            if (ramMb > 0) s.append(", ").append(Math.round(ramMb / 1024f)).append(" GB RAM");
            return s.append(')').toString();
        }
    }

    /** One setting above its recommendation now. */
    static final class Item {
        final String key;
        final String title;
        final String now;
        final String recommended;

        Item(String key, String title, String now, String recommended) {
            this.key = key;
            this.title = title;
            this.now = now;
            this.recommended = recommended;
        }
    }

    private static String onOff(boolean on) { return on ? Tr.t("On") : Tr.t("Off"); }

    private static String fpsLabel(int fps) { return fps >= 60 ? Tr.t("Off") : String.valueOf(fps); }

    private static float effectiveScale(Plan plan, float scale) { return scale <= 0f ? plan.screenScale : scale; }

    /** `key` is above the recommendation with the settings as they are. */
    static boolean above(Plan plan, AppSettings settings, String key) {
        switch (key) {
            case KEY_RESOLUTION:
                return effectiveScale(plan, settings.resolutionScale()) > plan.resolution + 0.01f;
            case KEY_FPS_LIMIT:
                return settings.fpsLimit() > plan.fpsLimit;
            case KEY_DYNAMIC:
                return plan.dynamicResolution && !settings.dynamicResolution();
            case KEY_CAMERA:
                return settings.cameraDistance() > plan.cameraDistance;
            case KEY_WIDER:
                // Only Fill Screen widens the view.
                return plan.widerViewOff && settings.aspectMode() == AppSettings.ASPECT_FILL && settings.realWidescreen();
            case KEY_GX_THREAD:
                return DeviceProfile.GX_THREAD && !settings.gxThread();
            default:
                return false;
        }
    }

    private static final String[] KEYS = {KEY_GX_THREAD, KEY_RESOLUTION, KEY_FPS_LIMIT, KEY_DYNAMIC, KEY_CAMERA,
            KEY_WIDER};

    static String title(String key) {
        switch (key) {
            case KEY_RESOLUTION: return Tr.t("3D Resolution");
            case KEY_FPS_LIMIT: return Tr.t("FPS Limit");
            case KEY_DYNAMIC: return Tr.t("Dynamic Resolution");
            case KEY_CAMERA: return Tr.t("Camera Distance");
            case KEY_GX_THREAD: return Tr.t("GX Thread (Graphics on Another Core)");  // as its row in Performance
            default: return Tr.t("Wider View (Hor+)");
        }
    }

    static String nowLabel(AppSettings settings, String key) {
        switch (key) {
            case KEY_RESOLUTION: return AppSettings.resolutionLabel(settings.resolutionScale());
            case KEY_FPS_LIMIT: return fpsLabel(settings.fpsLimit());
            case KEY_DYNAMIC: return onOff(settings.dynamicResolution());
            case KEY_CAMERA: return AppSettings.cameraDistanceLabel(settings.cameraDistance());
            case KEY_GX_THREAD: return onOff(settings.gxThread());
            default: return onOff(settings.realWidescreen());
        }
    }

    static String recommendedLabel(Plan plan, String key) {
        switch (key) {
            case KEY_RESOLUTION: return AppSettings.resolutionLabel(plan.resolution);
            case KEY_FPS_LIMIT: return fpsLabel(plan.fpsLimit);
            case KEY_DYNAMIC: return onOff(true);
            case KEY_CAMERA: return AppSettings.cameraDistanceLabel(plan.cameraDistance);
            case KEY_GX_THREAD: return onOff(DeviceProfile.GX_THREAD);
            default: return onOff(false);
        }
    }

    static List<Item> aboveItems(Plan plan, AppSettings settings) {
        final List<Item> items = new ArrayList<>();
        for (String key : KEYS) {
            if (above(plan, settings, key)) {
                items.add(new Item(key, title(key), nowLabel(settings, key), recommendedLabel(plan, key)));
            }
        }
        return items;
    }

    /** "3D Resolution 0.75× (360p), FPS Limit 30, ...": every value the class has a recommendation for. */
    static String recommendedList(Plan plan) {
        final StringBuilder s = new StringBuilder();
        for (String key : KEYS) {
            if (key.equals(KEY_DYNAMIC) && !plan.dynamicResolution) continue;
            if (key.equals(KEY_WIDER) && !plan.widerViewOff) continue;
            if (key.equals(KEY_CAMERA) && plan.cameraDistance >= AppSettings.CAMERA_DISTANCES.length - 1) continue;
            if (key.equals(KEY_FPS_LIMIT) && plan.fpsLimit >= 60) continue;
            if (s.length() > 0) s.append(", ");
            s.append(title(key)).append(' ').append(recommendedLabel(plan, key));
        }
        return s.toString();
    }

    /** Sets `key` to its recommendation. */
    private static void setRecommended(Plan plan, AppSettings settings, String key) {
        switch (key) {
            case KEY_RESOLUTION: settings.setResolutionScale(plan.resolution); break;
            case KEY_FPS_LIMIT: settings.setFpsLimit(plan.fpsLimit); break;
            case KEY_DYNAMIC: settings.setDynamicResolution(true); break;
            case KEY_CAMERA: settings.setCameraDistance(plan.cameraDistance); break;
            case KEY_GX_THREAD: settings.setGxThread(DeviceProfile.GX_THREAD); break;
            default: settings.setRealWidescreen(false); break;
        }
    }

    /** Use Recommended: what is above it goes down to it; the values from before are kept for Undo. */
    static List<Item> apply(Plan plan, AppSettings settings) {
        final List<Item> items = aboveItems(plan, settings);
        if (items.isEmpty()) return items;
        final StringBuilder backup = new StringBuilder();
        for (Item item : items) {
            backup.append(item.key).append('=');
            switch (item.key) {
                case KEY_RESOLUTION: backup.append(settings.resolutionScale()); break;
                case KEY_FPS_LIMIT: backup.append(settings.fpsLimit()); break;
                case KEY_DYNAMIC: backup.append(settings.dynamicResolution()); break;
                case KEY_CAMERA: backup.append(settings.cameraDistance()); break;
                case KEY_GX_THREAD: backup.append(settings.gxThread()); break;
                default: backup.append(settings.realWidescreen()); break;
            }
            backup.append('\n');
            setRecommended(plan, settings, item.key);
        }
        settings.setRecommendBackup(backup.toString());
        return items;
    }

    static boolean canUndo(AppSettings settings) { return !settings.recommendBackup().isEmpty(); }

    /** Undo: the values from before Use Recommended come back. */
    static void undo(AppSettings settings) {
        for (String line : settings.recommendBackup().split("\n")) {
            final int eq = line.indexOf('=');
            if (eq <= 0) continue;
            final String key = line.substring(0, eq), value = line.substring(eq + 1);
            try {
                switch (key) {
                    case KEY_RESOLUTION: settings.setResolutionScale(Float.parseFloat(value)); break;
                    case KEY_FPS_LIMIT: settings.setFpsLimit(Integer.parseInt(value)); break;
                    case KEY_DYNAMIC: settings.setDynamicResolution(Boolean.parseBoolean(value)); break;
                    case KEY_CAMERA: settings.setCameraDistance(Integer.parseInt(value)); break;
                    case KEY_WIDER: settings.setRealWidescreen(Boolean.parseBoolean(value)); break;
                    case KEY_GX_THREAD: settings.setGxThread(Boolean.parseBoolean(value)); break;
                    default: break;
                }
            } catch (NumberFormatException ignored) {
                // a hand-edited line: left as it is
            }
        }
        settings.setRecommendBackup("");
    }

    /** The card at the top of Quick and Performance. */
    static void row(Activity activity, SettingsMenu menu, AppSettings settings) {
        final Plan plan = new Plan(activity, settings);
        final List<Item> items = aboveItems(plan, settings);
        // Used from the next start of the game: the menu's foot counts it, though its own row is on another tab.
        menu.restartValue(title(KEY_GX_THREAD), nowLabel(settings, KEY_GX_THREAD));
        final StringBuilder about = new StringBuilder();
        if (!items.isEmpty()) {
            // The names fit the card; the values are behind its ⓘ.
            about.append(Tr.t("Not as recommended now:")).append(' ');
            for (int i = 0; i < items.size(); ++i) about.append(i > 0 ? ", " : "").append(items.get(i).title);
            about.append('.');
            for (Item item : items) {
                about.append("\n• ").append(item.title).append(": ").append(item.now).append(" → ").append(item.recommended);
            }
        } else {
            about.append(Tr.t("Your settings are at or below it."));
        }
        about.append("\n\n").append(Tr.t("This phone:")).append(' ').append(plan.describe()).append(".\n")
                .append(Tr.t("Recommended:")).append(' ').append(recommendedList(plan)).append(".\n\n")
                .append(plan.phoneClass.weak()
                        ? Tr.t("Crowded battles on this kind of phone are held back by its CPU and GPU: settings above "
                                + "these cost frames there and warm the phone up.")
                        : Tr.t("Settings above these cost frames in the most crowded battles."))
                .append(' ').append(Tr.t("Use Recommended leaves lighter settings as they are; Undo puts back what "
                        + "you had."));
        final String label;
        final Runnable action;
        if (!items.isEmpty()) {
            label = Tr.t("Use Recommended");
            action = () -> {
                final List<Item> changed = apply(plan, settings);
                boolean wider = false, gxThread = false;
                for (Item item : changed) {
                    wider |= item.key.equals(KEY_WIDER);
                    gxThread |= item.key.equals(KEY_GX_THREAD);
                }
                Toast.makeText(activity, Tr.t("Recommended settings in use. Undo puts back what you had.")
                        + (wider ? " " + Tr.t("Wider View changes from the next start of the game.") : "")
                        + (gxThread ? " " + Tr.t("GX Thread changes from the next start of the game.") : ""),
                        Toast.LENGTH_LONG).show();
            };
        } else if (canUndo(settings)) {
            label = Tr.t("Undo");
            action = () -> {
                undo(settings);
                Toast.makeText(activity, Tr.t("Your earlier settings are back."), Toast.LENGTH_SHORT).show();
            };
        } else {
            label = "✓";
            action = null;
        }
        menu.aboutActionRow(Tr.t("Recommended for This Phone"), about.toString(), label, action != null,
                action != null ? action : () -> { });
    }

    /** Warned once a session per setting: a second raise of the same one is the player's choice. */
    private static final Set<String> WARNED = new HashSet<>();

    /** Whether `key` is above the recommendation now: taken before a change, for warnRaised. */
    static boolean aboveNow(Activity activity, AppSettings settings, String key) {
        return above(new Plan(activity, settings), settings, key);
    }

    /**
     * After the player changed `key`: on an entry-level or low-end phone, a short warning when it just went above
     * the recommendation, with what it costs; Back to Recommended sets it back (then `redraw`).
     */
    static void warnRaised(Activity activity, AppSettings settings, String key, boolean wasAbove, Runnable redraw) {
        final Plan plan = new Plan(activity, settings);
        if (!plan.phoneClass.weak() || wasAbove || !above(plan, settings, key) || !WARNED.add(key)) return;
        final String cost;
        switch (key) {
            case KEY_RESOLUTION:
                cost = Tr.t("A higher 3D Resolution makes the GPU draw more pixels every frame (twice the resolution is "
                        + "four times the pixels): fewer frames in busy battles and a warmer phone.");
                break;
            case KEY_FPS_LIMIT:
                cost = Tr.t("Without the limit the game tries to draw up to 60 frames a second. In crowded battles this "
                        + "phone falls well short of that, so the frame rate jumps up and down, which feels rougher than "
                        + "a steady 30, and the extra work heats the phone.");
                break;
            case KEY_DYNAMIC:
                cost = Tr.t("Without Dynamic Resolution the 3D resolution stays the same in the heaviest moments "
                        + "(special attacks, crowds), so the frame rate drops there instead.");
                break;
            case KEY_CAMERA:
                cost = Tr.t("A farther camera shows more of the field, so the game draws more soldiers and scenery at "
                        + "once: more work for the CPU and GPU in every crowded battle.");
                break;
            case KEY_GX_THREAD:
                cost = Tr.t("Without GX Thread the graphics work runs on the same CPU core as the game itself, so "
                        + "crowded battles can have fewer frames.");
                break;
            default:
                cost = Tr.t("Wider View shows more of the battlefield at the sides, and the game then also wakes and "
                        + "moves the soldiers there: more work for the CPU in every battle.");
                break;
        }
        new Sheet(activity, Tr.t("Heavy for This Phone"), Tr.t(plan.phoneClass.name))
                .paragraph(cost + "\n\n" + Tr.t("Recommended here:") + " " + title(key) + " "
                        + recommendedLabel(plan, key) + ".")
                .action(Tr.t("Back to Recommended"), null, true, false, () -> {
                    setRecommended(plan, new AppSettings(activity), key);
                    redraw.run();
                })
                .action(Tr.t("Keep It"), null, false, false, null)
                .show();
    }
}
