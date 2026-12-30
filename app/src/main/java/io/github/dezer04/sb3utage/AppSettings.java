package io.github.dezer04.sb3utage;

import android.content.Context;
import android.content.SharedPreferences;

/** Player settings, kept in one SharedPreferences file shared by the launcher and the game. */
final class AppSettings {
    static final int ASPECT_FILL = 2;

    /** GPU driver workarounds: picked from the phone's GPU, or forced (AuroraGpuCompat). */
    static final int GPU_COMPAT_AUTO = 0;

    /** Render scales offered in the menu; 1x renders 480 lines, whatever the aspect; 0 the screen's own. */
    static final float[] RESOLUTION_SCALES = {0f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f};

    private static final String FILE = "settings";
    private final SharedPreferences prefs;

    AppSettings(Context context) {
        // Both processes (launcher and :game) read it. Writes use commit(): the game process is
        // ended right after its menu closes, which would drop a pending apply().
        // MODE_MULTI_PROCESS: each new AppSettings rereads the file when the other process changed it
        // (the :game process otherwise keeps its first copy, and Continue missed launcher changes).
        //noinspection deprecation
        prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE | Context.MODE_MULTI_PROCESS);
        // Once: the FPS / performance overlay costs frame time on slow phones, so installs that had
        // it on start with it off again (it can still be turned back on in Display settings).
        if (!prefs.getBoolean("show_fps_reset_1", false)) {
            prefs.edit().putBoolean("show_fps", false).putBoolean("show_fps_reset_1", true).commit();
        }
    }

    /** DeviceProfile has not run yet on this install. */
    boolean needsDeviceProfile() { return !prefs.getBoolean("device_profile_1", false); }

    // --- cheats (runtime/src/cheats.cpp, [cheats] in Config.toml) ---------------------------------
    static final int MONEY_OFF = 0, MONEY_ONCE = 2;
    static final int MAX_MONEY = 9_999_999;

    int cheatMoney() { return !BuildConfig.CHEATS ? MONEY_OFF : Math.max(0, Math.min(2, prefs.getInt("cheat_money", MONEY_OFF))); }
    void setCheatMoney(int mode) { prefs.edit().putInt("cheat_money", mode).commit(); }
    int cheatMoneyAmount() { return Math.max(0, Math.min(MAX_MONEY, prefs.getInt("cheat_money_amount", MAX_MONEY))); }
    void setCheatMoneyAmount(int amount) {
        prefs.edit().putInt("cheat_money_amount", Math.max(0, Math.min(MAX_MONEY, amount))).commit();
    }
    /** Bumped by "Set Now": the game sets the money once when it sees a new number. */
    int cheatMoneySeq() { return prefs.getInt("cheat_money_seq", 0); }
    void bumpCheatMoneySeq() { prefs.edit().putInt("cheat_money_seq", cheatMoneySeq() + 1).commit(); }
    boolean cheatInfiniteHp() { return BuildConfig.CHEATS && prefs.getBoolean("cheat_infinite_hp", false); }
    void setCheatInfiniteHp(boolean on) { prefs.edit().putBoolean("cheat_infinite_hp", on).commit(); }
    boolean cheatInfiniteBasara() { return BuildConfig.CHEATS && prefs.getBoolean("cheat_infinite_basara", false); }
    void setCheatInfiniteBasara(boolean on) { prefs.edit().putBoolean("cheat_infinite_basara", on).commit(); }
    boolean cheatInfiniteBoost() { return BuildConfig.CHEATS && prefs.getBoolean("cheat_infinite_boost", false); }
    void setCheatInfiniteBoost(boolean on) { prefs.edit().putBoolean("cheat_infinite_boost", on).commit(); }
    boolean cheatUnlockAll() { return BuildConfig.CHEATS && prefs.getBoolean("cheat_unlock_all", false); }
    void setCheatUnlockAll(boolean on) { prefs.edit().putBoolean("cheat_unlock_all", on).commit(); }
    /**
     * More Cheats (runtime cheats_extra.h, same order): built-in cheats in place of the community Gecko codes that
     * change the game's code. The two *_seq keys are bumped by a button: the game applies them once.
     */
    static final String[] EXTRA_CHEAT_KEYS = {"cheat_hp_p2", "cheat_koban_max", "cheat_combo_max", "cheat_kokudaka",
        "cheat_kills_max", "cheat_boost_never_ends", "cheat_gauge_kept", "cheat_drive_stocks", "cheat_attack_max",
        "cheat_defense_max", "cheat_high_jump", "cheat_big_chars", "cheat_fast_dash", "cheat_hatena99",
        "cheat_lottery999", "cheat_max_levels_seq", "cheat_max_weapons_seq"};
    static final int XC_HP_P2 = 0, XC_KOBAN = 1, XC_COMBO = 2, XC_KOKUDAKA = 3, XC_KILLS = 4, XC_BOOST_NEVER_ENDS = 5,
            XC_GAUGE_KEPT = 6, XC_DRIVE_STOCKS = 7, XC_ATTACK = 8, XC_DEFENSE = 9, XC_HIGH_JUMP = 10, XC_BIG = 11,
            XC_FAST_DASH = 12, XC_HATENA = 13, XC_LOTTERY = 14, XC_MAX_LEVELS = 15, XC_MAX_WEAPONS = 16;
    /** For the log's device.txt: the extra cheats that are on, by their keys ("kokudaka=4" is MAX; max_levels counts its uses). */
    String extraCheatsLine() {
        final StringBuilder on = new StringBuilder();
        for (int i = 0; i < EXTRA_CHEAT_KEYS.length; ++i) {
            if (extraCheat(i) != 0) on.append(on.length() > 0 ? ", " : "").append(EXTRA_CHEAT_KEYS[i].replaceFirst("^cheat_", "")).append('=').append(extraCheat(i));
        }
        return "extra cheats: " + (on.length() == 0 ? "none" : on);
    }
    int extraCheat(int i) { return BuildConfig.CHEATS ? prefs.getInt(EXTRA_CHEAT_KEYS[i], 0) : 0; }
    void setExtraCheat(int i, int value) { prefs.edit().putInt(EXTRA_CHEAT_KEYS[i], value).commit(); }
    int[] extraCheats() {
        final int[] values = new int[EXTRA_CHEAT_KEYS.length];
        for (int i = 0; i < values.length; ++i) values[i] = extraCheat(i);
        return values;
    }

    /** Gecko Codes (runtime/src/gecko.cpp): the master switch, and the codes as a Dolphin game INI (GeckoCodes). */
    boolean cheatGecko() { return BuildConfig.CHEATS && prefs.getBoolean("cheat_gecko", false); }
    void setCheatGecko(boolean on) { prefs.edit().putBoolean("cheat_gecko", on).commit(); }
    String geckoIni() { return prefs.getString("gecko_ini", ""); }
    void setGeckoIni(String ini) { prefs.edit().putString("gecko_ini", ini).commit(); }

    /** The device profile's picks, for the settings the player never set; runs once. */
    void applyDeviceProfile(float scale, boolean frameskip, boolean gxThread) {
        final SharedPreferences.Editor e = prefs.edit().putBoolean("device_profile_1", true);
        if (!prefs.contains("resolution_scale")) e.putFloat("resolution_scale", scale);
        if (!prefs.contains("frameskip")) e.putBoolean("frameskip", frameskip);
        if (!prefs.contains("gx_thread")) e.putBoolean("gx_thread", gxThread);
        e.commit();
    }

    /** The second device profile (Low-End preset on a weak phone) has not run yet on this install. */
    boolean needsLowEndProfile() { return !prefs.getBoolean("device_profile_2", false); }
    void markLowEndProfile() { prefs.edit().putBoolean("device_profile_2", true).commit(); }
    boolean has(String key) { return prefs.contains(key); }

    /** GL_RENDERER seen by the launcher's device profile, for the Low-End preset in either process. */
    String gpuName() { return prefs.getString("gpu_name", ""); }
    void setGpuName(String name) { prefs.edit().putString("gpu_name", name == null ? "" : name).commit(); }

    // --- Presets (Display > Preset; DeviceProfile.lowEndValues) ---------------------------------------
    /** Custom: the player's own settings; the others set the LOW_END_KEYS in one tap. */
    static final int PRESET_CUSTOM = 0, PRESET_EXTREME_LOW = 1, PRESET_LOW = 2, PRESET_MEDIUM = 4, PRESET_HIGH = 5;
    /** Every setting a preset may change; what they were before is kept for Undo. */
    static final String[] LOW_END_KEYS = {"display_lines", "resolution_scale", "texture_filter", "fsr_on",
        "upscaler", "frameskip", "dynamic_resolution", "hd_textures", "show_fps", "overlay_items", "frame_graph",
        "fps_lock_30", "fps_limit", "reduce_effects", "disable_fog", "gx_thread", "texture_scale", "real_widescreen",
        "camera_distance"};
    /** Preset keys the player may still change while it is on. */
    private static final java.util.Set<String> LOW_END_FREE = new java.util.HashSet<>(java.util.Arrays.asList(
            "resolution_scale", "fsr_on", "upscaler", "show_fps", "overlay_items", "frame_graph", "fps_lock_30", "fps_limit",
            "texture_scale", "real_widescreen", "camera_distance"));

    boolean lowEndApplied() { return prefs.contains("low_end_backup"); }
    /** Every preference as stored, for comparing with a preset (SettingsMenu.shownPreset). */
    java.util.Map<String, ?> all() { return prefs.getAll(); }

    /**
     * The preset in use (PRESET_*). Up to 0.5.3 the level was low_end_level: 1 Low-End, now Low, and
     * 2 Ultra Low, now Extreme Low.
     */
    int lowEndLevel() {
        if (!lowEndApplied()) return PRESET_CUSTOM;
        final int level = prefs.contains("preset_level") ? prefs.getInt("preset_level", PRESET_LOW)
                : prefs.getInt("low_end_level", 1) == 2 ? PRESET_EXTREME_LOW : PRESET_LOW;
        return Math.max(PRESET_EXTREME_LOW, Math.min(PRESET_HIGH, level));
    }

    /**
     * A setting the Low-End preset holds while it is on: it still has the preset's value, so it cannot be
     * changed by hand (a key the preset left alone, like V-Sync the player had set, stays free). Render
     * Resolution, the Upscaler and the performance overlay are never held (LOW_END_FREE).
     */
    boolean lowEndHolds(String key) {
        if (!lowEndApplied() || LOW_END_FREE.contains(key)) return false;
        final Object want = DeviceProfile.lowEndValues(gpuName(), lowEndLevel()).get(key);
        return want != null && want.equals(prefs.getAll().get(key));
    }

    /** Saves what the LOW_END_KEYS hold now (a missing key stays missing on Undo), then writes `values`. */
    void applyLowEnd(java.util.Map<String, Object> values) { applyLowEnd(values, PRESET_LOW); }

    void applyLowEnd(java.util.Map<String, Object> values, int level) {
        final java.util.Map<String, ?> all = prefs.getAll();
        final StringBuilder backup = new StringBuilder();
        for (String key : LOW_END_KEYS) {
            final Object v = all.get(key);
            final String type = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Float ? "f" : "-";
            backup.append(key).append('=').append(type).append(':').append(v == null ? "" : v).append('\n');
        }
        final SharedPreferences.Editor e = prefs.edit().putString("low_end_backup", backup.toString())
                .putInt("preset_level", level).remove("low_end_level");
        for (java.util.Map.Entry<String, Object> entry : values.entrySet()) {
            final Object v = entry.getValue();
            if (v instanceof Boolean) e.putBoolean(entry.getKey(), (Boolean) v);
            else if (v instanceof Integer) e.putInt(entry.getKey(), (Integer) v);
            else if (v instanceof Float) e.putFloat(entry.getKey(), (Float) v);
        }
        e.commit();
    }

    /**
     * A Low-End preset applied by an older build (its backup has no overlay_items) gets the overlay keys the
     * preset now sets, once; their old values join the backup so Undo still puts them back.
     */
    void upgradeLowEnd() {
        final String backup = prefs.getString("low_end_backup", null);
        if (backup == null || backup.contains("overlay_items=")) return;
        final java.util.Map<String, ?> all = prefs.getAll();
        final StringBuilder more = new StringBuilder(backup);
        if (more.length() > 0 && more.charAt(more.length() - 1) != '\n') more.append('\n');
        for (String key : new String[] {"overlay_items", "frame_graph"}) {
            final Object v = all.get(key);
            final String type = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : "-";
            more.append(key).append('=').append(type).append(':').append(v == null ? "" : v).append('\n');
        }
        prefs.edit().putString("low_end_backup", more.toString())
                .putBoolean("show_fps", true).putInt("overlay_items", OVERLAY_FPS).putBoolean("frame_graph", false)
                .commit();
    }

    /** Puts back the settings from before the Low-End preset. */
    void undoLowEnd() {
        final String backup = prefs.getString("low_end_backup", null);
        if (backup == null) return;
        final SharedPreferences.Editor e = prefs.edit().remove("low_end_backup").remove("low_end_level")
                .remove("preset_level");
        for (String line : backup.split("\n")) {
            final int eq = line.indexOf('='), colon = line.indexOf(':', eq + 1);
            if (eq <= 0 || colon < 0) continue;
            final String key = line.substring(0, eq), type = line.substring(eq + 1, colon), value = line.substring(colon + 1);
            try {
                switch (type) {
                    case "b": e.putBoolean(key, Boolean.parseBoolean(value)); break;
                    case "i": e.putInt(key, Integer.parseInt(value)); break;
                    case "f": e.putFloat(key, Float.parseFloat(value)); break;
                    default: e.remove(key); break;
                }
            } catch (NumberFormatException ignored) {
                e.remove(key);
            }
        }
        e.commit();
    }

    /**
     * Display Resolution: the short side of the surface the game draws into (0: the screen's own). The
     * compositor stretches it to the screen for free, so every full-screen pass gets cheaper.
     */
    static final int[] DISPLAY_LINES = {0, 960, 720, 480, 360};
    int displayLines() { return Math.max(0, prefs.getInt("display_lines", 0)); }
    void setDisplayLines(int lines) { prefs.edit().putInt("display_lines", lines).commit(); }

    /**
     * Settings > Display > Camera Distance and the touch zoom button: how far back the battle camera
     * seems to stand. Utage widens its view (basara_frameskip.cpp, UtageMTXPerspective_HLE); cutscenes
     * keep their framing.
     */
    static final float[] CAMERA_DISTANCES = {1f, 1.25f, 1.5f, 2f};
    int cameraDistance() {
        return Math.max(0, Math.min(CAMERA_DISTANCES.length - 1, prefs.getInt("camera_distance", 0)));
    }
    void setCameraDistance(int which) { prefs.edit().putInt("camera_distance", which).commit(); }
    /** "Default", "1.25x", "1.5x", "2x". */
    static String cameraDistanceLabel(int which) {
        if (which <= 0) return Tr.t("Default");
        final float v = CAMERA_DISTANCES[Math.min(which, CAMERA_DISTANCES.length - 1)];
        return (v == Math.round(v) ? String.valueOf(Math.round(v)) : String.valueOf(v)) + "x";
    }
    boolean disableFog() { return prefs.getBoolean("disable_fog", false); }
    void setDisableFog(boolean on) { prefs.edit().putBoolean("disable_fog", on).commit(); }
    boolean reduceEffects() { return prefs.getBoolean("reduce_effects", false); }
    /** The overlay's numbers were explained once, when the overlay was first turned on. */
    boolean overlayHelpShown() { return prefs.getBoolean("overlay_help_shown", false); }
    void setOverlayHelpShown() { prefs.edit().putBoolean("overlay_help_shown", true).commit(); }
    /** A PowerVR GPU (GL_RENDERER from the device profile): some 3D glows flicker there, Reduce Effects removes them. */
    boolean powerVr() { return gpuName().toLowerCase(java.util.Locale.ROOT).contains("powervr"); }
    boolean powerVrFxNoticeShown() { return prefs.getBoolean("powervr_fx_notice", false); }
    void setPowerVrFxNoticeShown() { prefs.edit().putBoolean("powervr_fx_notice", true).commit(); }
    void setReduceEffects(boolean on) { prefs.edit().putBoolean("reduce_effects", on).commit(); }
    /** Lock Target (Experimental): the LOCK button and R3. Off until the player turns it on. */
    /**
     * Fill Screen widens the game's own 3D view to the screen (Hor+) instead of stretching its 16:9
     * picture, as Dolphin's widescreen does; only the renderer's projection widens, so the game's
     * culling and the soldiers it wakes stay as in 16:9, but the GPU draws more at the sides, so a
     * Low-End preset turns it off; without a preset it is on.
     */
    boolean realWidescreen() { return prefs.getBoolean("real_widescreen", !lowEndApplied()); }
    void setRealWidescreen(boolean on) { prefs.edit().putBoolean("real_widescreen", on).commit(); }
    /**
     * Fill Screen keeps the HUD, text, menus and movies in their 16:9 shape instead of stretching them to
     * the screen; 2D across the game's width still reaches the edges. A new key (not dev14/15's fill_2d):
     * that version flickered and was turned off. Experimental and off by default (1.0.7): some screens are
     * built from pieces it cannot all place as the game does (strips at the sides, layers short of the edges).
     */
    boolean proportionalHud() { return prefs.getBoolean("proportional_hud", false); }
    void setProportionalHud(boolean on) { prefs.edit().putBoolean("proportional_hud", on).commit(); }
    boolean lockTarget() { return prefs.getBoolean("lock_target", false); }
    void setLockTarget(boolean on) { prefs.edit().putBoolean("lock_target", on).commit(); }
    float cameraDistanceFactor() { return CAMERA_DISTANCES[cameraDistance()]; }
    /**
     * Settings > Controls > Camera > Top-Down Camera (Experimental, runtime hle/utage_topcam.cpp): the battle camera
     * from above, 0 off, 1 low, 2 medium, 3 high (TOP_CAMERA_LEVELS), TOP_CAMERA_CUSTOM after a slider. The view is
     * topCameraAngle (degrees above the horizon) and topCameraDistance (metres from the player, 1 m = 100 battle units).
     */
    static final int[][] TOP_CAMERA_LEVELS = {{0, 0}, {45, 14}, {60, 18}, {75, 23}};
    static final int TOP_CAMERA_CUSTOM = TOP_CAMERA_LEVELS.length;
    static final int TOP_CAMERA_MIN_ANGLE = 30, TOP_CAMERA_MAX_ANGLE = 85, TOP_CAMERA_ANGLE_STEP = 5;
    static final int TOP_CAMERA_MIN_DISTANCE = 6, TOP_CAMERA_MAX_DISTANCE = 30;
    int topCamera() { return Math.max(0, Math.min(TOP_CAMERA_CUSTOM, prefs.getInt("top_camera", 0))); }
    int topCameraAngle() {
        return Math.max(TOP_CAMERA_MIN_ANGLE, Math.min(TOP_CAMERA_MAX_ANGLE, prefs.getInt("top_camera_angle", 60)));
    }
    int topCameraDistance() {
        return Math.max(TOP_CAMERA_MIN_DISTANCE, Math.min(TOP_CAMERA_MAX_DISTANCE, prefs.getInt("top_camera_distance", 18)));
    }
    /** Off, or a level with its angle and distance. */
    void setTopCamera(int which) {
        final android.content.SharedPreferences.Editor edit = prefs.edit().putInt("top_camera", which);
        if (which > 0 && which < TOP_CAMERA_LEVELS.length) {
            edit.putInt("top_camera_angle", TOP_CAMERA_LEVELS[which][0])
                    .putInt("top_camera_distance", TOP_CAMERA_LEVELS[which][1]);
        }
        edit.commit();
    }
    /** A slider moved: the view becomes Custom, and on if it was off. */
    void setTopCameraView(int angle, int distance) {
        prefs.edit().putInt("top_camera", TOP_CAMERA_CUSTOM).putInt("top_camera_angle", angle)
                .putInt("top_camera_distance", distance).commit();
    }
    int aspectMode() { return prefs.getInt("aspect_mode", ASPECT_FILL); }
    void setAspectMode(int mode) { prefs.edit().putInt("aspect_mode", mode).commit(); }

    float resolutionScale() { return prefs.getFloat("resolution_scale", 1f); }
    void setResolutionScale(float scale) { prefs.edit().putFloat("resolution_scale", scale).commit(); }

    int gpuCompat() { return prefs.getInt("gpu_compat", GPU_COMPAT_AUTO); }
    void setGpuCompat(int mode) { prefs.edit().putInt("gpu_compat", mode).commit(); }

    /** Frameskip Auto: skip drawing a frame while the game runs behind (off by default). */
    boolean frameskip() { return prefs.getBoolean("frameskip", false); }
    void setFrameskip(boolean on) { prefs.edit().putBoolean("frameskip", on).commit(); }
    /**
     * FPS Limit (Settings > Performance, 1.0.8): at most this many frames a second, paced by the game itself,
     * game logic and audio still at full speed; 60 is none. It replaced the 30 FPS Lock (fps_lock_30), which
     * reads as 30 until a limit is chosen; the presets still write both.
     */
    static final int[] FPS_LIMITS = {60, 50, 45, 40, 30, 20, 15};
    int fpsLimit() {
        if (!prefs.contains("fps_limit")) return prefs.getBoolean("fps_lock_30", false) ? 30 : 60;
        final int fps = prefs.getInt("fps_limit", 60);
        for (int limit : FPS_LIMITS) if (limit == fps) return fps;
        return 60;
    }
    void setFpsLimit(int fps) {
        prefs.edit().putInt("fps_limit", fps).putBoolean("fps_lock_30", fps <= 30).commit();
    }
    /** Under a limit of 30 or less (the old 30 FPS Lock and below). */
    boolean fpsLock30() { return fpsLimit() <= 30; }
    /** Config.toml [video] frameskip and the live setting: 0 none, 2 the 30 FPS Lock, else the limit. */
    int frameskipCode() {
        final int fps = fpsLimit();
        return fps >= 60 ? 0 : fps == 30 ? 2 : fps;
    }
    /** Cutscene 60 FPS: the game's 3D cutscenes drawn at up to 60 fps instead of its own 30 (on by default). */
    boolean cutscene60() { return prefs.getBoolean("cutscene_60", true); }
    /**
     * Frameskip as Dolphin's: the game moves every frame and draws one in N + 1 (0 off, 1-4). Replaced
     * Frameskip Off/Auto (the pref "frameskip", which only presets still write and nothing reads).
     */
    int renderFrameskip() { return Math.max(0, Math.min(4, prefs.getInt("render_frameskip", 0))); }
    void setRenderFrameskip(int skip) { prefs.edit().putInt("render_frameskip", skip).commit(); }
    void setCutscene60(boolean on) { prefs.edit().putBoolean("cutscene_60", on).commit(); }
    /** 60 FPS with 2 Players (CoopSettings.TWO_PLAYER_60): 2-player battles drawn at up to 60 fps, off by default. */
    boolean twoPlayer60() { return prefs.getBoolean("two_player_60", false); }
    void setTwoPlayer60(boolean on) { prefs.edit().putBoolean("two_player_60", on).commit(); }
    /** Talk Box with 2 Players: the battle HUD's talk box left out of 2-player battles (the default). */
    boolean hideTalk2p() { return prefs.getBoolean("hide_talk_2p", true); }
    void setHideTalk2p(boolean hide) { prefs.edit().putBoolean("hide_talk_2p", hide).commit(); }
    /** Game Speed (Settings > Performance): battles and menus at this many percent of normal. */
    static final int[] GAME_SPEEDS = {100, 110, 125, 150, 175, 200};
    int gameSpeedIndex() {
        return Math.max(0, Math.min(GAME_SPEEDS.length - 1, prefs.getInt("game_speed", 0)));
    }
    int gameSpeed() { return GAME_SPEEDS[gameSpeedIndex()]; }
    void setGameSpeedIndex(int which) { prefs.edit().putInt("game_speed", which).commit(); }
    /**
     * Upscaling when the game renders below the screen's resolution (on by default): 0 FSR Light
     * (sharpen the stretched picture), 1 FSR Full (FSR1's edge-aware upscale, heavier on the GPU),
     * 2 SGSR (Qualcomm's single-pass edge-aware upscale).
     */
    boolean fsrOn() { return prefs.getBoolean("fsr_on", true); }
    void setFsrOn(boolean on) { prefs.edit().putBoolean("fsr_on", on).commit(); }
    int upscaler() {
        return Math.max(0, Math.min(2, prefs.getInt("upscaler", prefs.getBoolean("fsr_full", false) ? 1 : 0)));
    }
    void setUpscaler(int mode) { prefs.edit().putInt("upscaler", Math.max(0, Math.min(2, mode))).commit(); }
    /** The config value: 0 off, 1 FSR light, 2 FSR full, 3 SGSR. */
    int fsr() { return fsrOn() ? (upscaler() + 1) : 0; }
    /** 0 off, 1 FSR Light, 2 FSR Full, 3 SGSR (Upscaling on/off plus the upscaler). */
    void setFsr(int mode) {
        setFsrOn(mode > 0);
        if (mode > 0) setUpscaler(mode - 1);
    }

    /**
     * Texture Detail for the 3D world: 0 original (as the game asks), 1 sharp (default: the Wii's
     * mip level even below its resolution + 4x anisotropic), 2 sharpest (16x anisotropic).
     */
    int textureFilter() { return Math.max(0, Math.min(2, prefs.getInt("texture_filter", 0))); }
    void setTextureFilter(int mode) { prefs.edit().putInt("texture_filter", mode).commit(); }

    /** Auto Update: opening the app installs the latest GitHub release (off by default). */
    boolean autoUpdate() { return prefs.getBoolean("auto_update", false); }
    /** The newest version offered at start without Auto Update: each one is offered once. */
    String offeredUpdate() { return prefs.getString("offered_update", ""); }
    void setOfferedUpdate(String version) { prefs.edit().putString("offered_update", version).apply(); }
    void setAutoUpdate(boolean on) { prefs.edit().putBoolean("auto_update", on).commit(); }
    /** Start Game Directly: the app icon opens the game, past the first page (LauncherActivity), off by default. */
    /** The first page's steps are done: a patch is in use, or the game was started without one. */
    boolean setupDone() { return prefs.getBoolean("setup_done", false); }
    void setSetupDone() { if (!setupDone()) prefs.edit().putBoolean("setup_done", true).apply(); }

    boolean directStart() { return prefs.getBoolean("direct_start", false); }
    void setDirectStart(boolean on) { prefs.edit().putBoolean("direct_start", on).commit(); }
    /** The patch update ("id version") a direct start last offered: each one is offered once, as offeredUpdate. */
    String offeredPatchUpdate() { return prefs.getString("offered_patch_update", ""); }
    void setOfferedPatchUpdate(String which) { prefs.edit().putString("offered_patch_update", which).apply(); }

    boolean showFps() { return prefs.getBoolean("show_fps", false); }
    void setShowFps(boolean show) { prefs.edit().putBoolean("show_fps", show).commit(); }
    boolean spinningCoins() { return prefs.getBoolean("spinning_coins", true); }
    void setSpinningCoins(boolean on) { prefs.edit().putBoolean("spinning_coins", on).commit(); }

    /** What the performance overlay shows: OVERLAY_* bits (the runtime's kOverlay* in settings_overlay.h). */
    static final int OVERLAY_FPS = 1, OVERLAY_DEFAULT = 31;
    /** Not an item: the Minimal overlay style, sent to the runtime in the same bits (kOverlayMinimal). */
    static final int OVERLAY_MINIMAL = 64;
    int overlayItems() { return prefs.getInt("overlay_items", OVERLAY_DEFAULT); }
    void setOverlayItems(int items) { prefs.edit().putInt("overlay_items", items).commit(); }
    /** Settings > Display > Overlay Style: 0 = Bar (top centre), 1 = Minimal (top left, no bar). */
    int overlayStyle() { return prefs.getInt("overlay_style", 0) == 1 ? 1 : 0; }
    void setOverlayStyle(int style) { prefs.edit().putInt("overlay_style", style).commit(); }
    /** The overlay items plus the style bit, as the runtime reads them. */
    int overlayFlags() { return (overlayItems() & ~OVERLAY_MINIMAL) | (overlayStyle() == 1 ? OVERLAY_MINIMAL : 0); }

    boolean frameGraph() { return prefs.getBoolean("frame_graph", false); }
    void setFrameGraph(boolean on) { prefs.edit().putBoolean("frame_graph", on).commit(); }

    /**
     * V-Sync: frames go out in step with the display and the game's clock follows its vsync. Off, the
     * game keeps its own 59.94 Hz clock (vi.cpp) and a late frame does not wait for the next refresh.
     */
    boolean vsync() { return prefs.getBoolean("vsync", true); }
    void setVSync(boolean on) { prefs.edit().putBoolean("vsync", on).commit(); }

    boolean touchControls() { return prefs.getBoolean("touch_controls", true); }
    void setTouchControls(boolean on) { prefs.edit().putBoolean("touch_controls", on).commit(); }

    /** Hide with a Gamepad (TouchHide): the touch controls go while a gamepad is in use. */
    boolean touchHide() { return prefs.getBoolean("touch_hide_with_pad", true); }
    void setTouchHide(boolean on) { prefs.edit().putBoolean("touch_hide_with_pad", on).commit(); }

    float touchOpacity() { return prefs.getFloat("touch_opacity", 0.6f); }
    void setTouchOpacity(float opacity) { prefs.edit().putFloat("touch_opacity", opacity).commit(); }


    boolean haptics() { return prefs.getBoolean("haptics", true); }
    /** Rumble: the game's own vibration. 0 off, 1 on a gamepad (default), 2 on a gamepad and the phone. */
    static final int RUMBLE_CONTROLLER = 1, RUMBLE_PHONE = 2;
    int rumble() { return Math.max(0, Math.min(2, prefs.getInt("rumble", RUMBLE_CONTROLLER))); }
    /** Two Players (Touch + Gamepad): touch plays player 1, the first gamepad player 2. */
    boolean touchPlusPad() { return prefs.getBoolean("touch_plus_pad", false); }
    /**
     * The translation patch played over the game (GamePatch: "full", "desc", "manual" for a package copied
     * by hand), "" for the original Japanese game. Each installed patch keeps its folder, so this switches
     * between them (and back to Japanese) without installing again. Read at start.
     */
    String activePatch() {
        // 1.0.0 test builds had an on/off switch for a package copied by hand.
        return prefs.getString("active_patch", prefs.getBoolean("translation_patch", true) ? GamePatch.MANUAL : "");
    }
    void setActivePatch(String id) { prefs.edit().putString("active_patch", id).commit(); }
    void setTouchPlusPad(boolean on) { prefs.edit().putBoolean("touch_plus_pad", on).commit(); }
    /** The game's own generals carry every learned 固有奥義 into the battle and switch them (from the next start). On since 1.1.0
     *  for whoever never touched it: only the switch itself writes the key, so an off of the player's stays off. */
    boolean ownOugi() { return prefs.getBoolean("own_ougi", true); }
    boolean ownOugiChosen() { return prefs.contains("own_ougi"); }
    void setOwnOugi(boolean on) { prefs.edit().putBoolean("own_ougi", on).commit(); }
    /** A gamepad's D-pad switches a new character's 固有奥義 in battle instead of walking (virtual_remote.cpp). */
    boolean dpadSwitch() { return prefs.getBoolean("dpad_switch", false); }
    void setDpadSwitch(boolean on) { prefs.edit().putBoolean("dpad_switch", on).commit(); }
    void setRumble(int mode) { prefs.edit().putInt("rumble", mode).commit(); }
    void setHaptics(boolean on) { prefs.edit().putBoolean("haptics", on).commit(); }
    boolean touchCamera() { return prefs.getBoolean("touch_camera", false); }
    void setTouchCamera(boolean on) { prefs.edit().putBoolean("touch_camera", on).commit(); }
    /** Touch camera sensitivity, 0 low .. 3 very high (TouchControlsView.setCameraSensitivity). */
    /**
     * Settings > Display > Screen Colours: brightness, contrast, saturation and gamma 0-100 (50 = as the game
     * draws, as AetherSX2's Shade Boost), FXAA, and the preset last picked (COLOR_PRESETS; CUSTOM after a slider).
     */
    static final int[][] COLOR_PRESETS = {
            {50, 50, 50, 50},  // Natural: as the game draws
            {54, 50, 52, 60},  // Bright: the midtones lifted
            {50, 56, 66, 50},  // Vivid
            {48, 58, 42, 46},  // Film
            {40, 46, 46, 44},  // Dim: for a dark room
    };
    static final int COLOR_CUSTOM = COLOR_PRESETS.length;
    int colorBrightness() { return prefs.getInt("color_brightness", 50); }
    int colorContrast() { return prefs.getInt("color_contrast", 50); }
    int colorSaturation() { return prefs.getInt("color_saturation", 50); }
    int colorGamma() { return prefs.getInt("color_gamma", 50); }
    int colorPreset() { return prefs.getInt("color_preset", 0); }
    boolean fxaa() { return prefs.getBoolean("fxaa", false); }
    void setColorPreset(int preset) {
        final android.content.SharedPreferences.Editor edit = prefs.edit().putInt("color_preset", preset);
        if (preset >= 0 && preset < COLOR_PRESETS.length) {
            final int[] v = COLOR_PRESETS[preset];
            edit.putInt("color_brightness", v[0]).putInt("color_contrast", v[1]).putInt("color_saturation", v[2])
                    .putInt("color_gamma", v[3]);
        }
        edit.commit();
    }
    /** One slider moved: `which` 0 brightness, 1 contrast, 2 saturation, 3 gamma; the preset becomes Custom. */
    void setColorLevel(int which, int value) {
        final String[] keys = {"color_brightness", "color_contrast", "color_saturation", "color_gamma"};
        prefs.edit().putInt(keys[which], Math.max(0, Math.min(100, value))).putInt("color_preset", COLOR_CUSTOM).commit();
    }
    void setFxaa(boolean on) { prefs.edit().putBoolean("fxaa", on).commit(); }

    int touchCameraSensitivity() { return prefs.getInt("touch_camera_sensitivity", 1); }
    void setTouchCameraSensitivity(int level) { prefs.edit().putInt("touch_camera_sensitivity", level).commit(); }
    /** The touch ○ and × trade what they do (TouchControlsView.setSwapCircleCross). */
    boolean touchSwapCircleCross() { return prefs.getBoolean("touch_swap_circle_cross", false); }
    /** Button Symbols (TouchControlsView.setSymbols): 0 Default, 1 PlayStation 3, 2 Xbox. */
    int touchSymbols() { return Math.max(0, Math.min(2, prefs.getInt("touch_symbols", 0))); }
    void setTouchSymbols(int symbols) { prefs.edit().putInt("touch_symbols", symbols).commit(); }
    /** Button Names (TouchControlsView.setNames): what each touch button does, written on it. */
    boolean touchNames() { return prefs.getBoolean("touch_names", false); }
    void setTouchNames(boolean on) { prefs.edit().putBoolean("touch_names", on).commit(); }
    /** How many battles have shown the names by themselves (GameActivity.applyControlSettings). */
    int touchNameHints() { return prefs.getInt("touch_name_hints", 0); }
    void addTouchNameHint() { prefs.edit().putInt("touch_name_hints", touchNameHints() + 1).commit(); }
    void setTouchSwapCircleCross(boolean on) { prefs.edit().putBoolean("touch_swap_circle_cross", on).commit(); }
    /** Settings > Controls > Gamepad Buttons (GamepadButtons): "a=b,b=a,...", "" = the default layout. */
    String gamepadMap() { return prefs.getString("gamepad_map", ""); }
    /** What the game gets: the player's map, else GamepadButtons.DEFAULT (the runtime's own default
     * layout puts L/R on the triggers; Basara 3 wants them on the bumpers). */
    String gamepadMapInUse() { final String map = gamepadMap(); return map.isEmpty() ? GamepadButtons.DEFAULT : map; }
    /** A gamepad's Quick Save and Quick Load (PadQuick): "" SELECT held and R1 or L1, "off", or a button's SDL name. */
    String quickSave() { return prefs.getString("pad_quick_save", PadQuick.COMBINATION); }
    void setQuickSave(String button) { prefs.edit().putString("pad_quick_save", button).commit(); }
    String quickLoad() { return prefs.getString("pad_quick_load", PadQuick.COMBINATION); }
    void setQuickLoad(String button) { prefs.edit().putString("pad_quick_load", button).commit(); }
    /** A real keyboard's keys (KeyboardKeys), "" the default. */
    String keyboardKeys() { return prefs.getString("keyboard_keys", ""); }
    void setKeyboardKeys(String keys) { prefs.edit().putString("keyboard_keys", keys).commit(); }
    void setGamepadMap(String map) { prefs.edit().putString("gamepad_map", map).commit(); }
    /** Off: a drag to the right turns the view to the right. On (default): the scene follows the finger. */
    boolean invertCamera() { return prefs.getBoolean("invert_camera", true); }
    void setInvertCamera(boolean on) { prefs.edit().putBoolean("invert_camera", on).commit(); }

    /** The touch controls as the player arranged them in the layout editor ("" is the default). */
    boolean fixedStick() { return prefs.getBoolean("touch_fixed_stick", false); }
    void setFixedStick(boolean on) { prefs.edit().putBoolean("touch_fixed_stick", on).commit(); }

    String touchLayout() { return prefs.getString("touch_layout", ""); }
    /** The layout in portrait, arranged on its own (TouchControlsView.setLayouts; "" is the default). */
    String touchLayoutPortrait() { return prefs.getString("touch_layout_portrait", ""); }

    /**
     * Settings > Display > Screen Orientation: landscape either way up (the default), portrait upright with
     * the picture at the top and the touch controls below it (to play without turning the phone, or to
     * stream it upright), or the phone's own auto-rotate.
     */
    static final int ORIENTATION_LANDSCAPE = 0, ORIENTATION_PORTRAIT = 1, ORIENTATION_AUTO = 2;
    int screenOrientation() { return prefs.getInt("screen_orientation", ORIENTATION_LANDSCAPE); }
    void setScreenOrientation(int which) { prefs.edit().putInt("screen_orientation", which).commit(); }

    /** Settings > Controls > Button Skin: a folder in SB3Utage/TouchSkins (TouchSkins), "" for the built-in look. */
    String touchSkin() { return prefs.getString("touch_skin", ""); }
    void setTouchSkin(String name) { prefs.edit().putString("touch_skin", name == null ? "" : name).commit(); }

    /** The installed GPU driver (GpuDrivers id) the game loads; "" = the phone's own. */
    String gpuDriver() { return prefs.getString("gpu_driver", ""); }

    /** 0 = Auto (Dawn; the Vulkan backend only for a driver Dawn cannot use), 1 = Vulkan backend first. */
    /**
     * Renderer: 0 Auto, 1 Vulkan (aurora's own), 2 OpenGL ES (Dawn on OpenGL ES), 3 Dawn. 4 was WebGPU 1.0
     * (never in this app; gone in 1.0.0): it reads as Auto.
     */
    int renderer() {
        final int which = prefs.getInt("renderer", 0);
        return which == 4 ? 0 : which;
    }
    /** The Renderer choice in menu order: Auto, Vulkan, WebGPU 1.2 (Dawn), OpenGL ES. */
    static final int[] RENDERER_ORDER = {0, 1, 3, 2};
    static String rendererName(int which) {
        switch (which) {
            case 1: return "Vulkan";
            case 2: return "OpenGL ES (Experimental)";
            case 3: return "WebGPU 1.2";
            default: return "Auto";
        }
    }
    void setRenderer(int which) { prefs.edit().putInt("renderer", which).commit(); }
    void setGpuDriver(String id) { prefs.edit().putString("gpu_driver", id == null ? "" : id).commit(); }
    void setTouchLayout(String layout) { prefs.edit().putString("touch_layout", layout).commit(); }
    void setTouchLayoutPortrait(String layout) { prefs.edit().putString("touch_layout_portrait", layout).commit(); }

    /** The layout as it can be shared with a skin (TouchSkinFile): both ways up, opacity, symbols, the stick. */
    TouchSkinFile.Layout touchLayoutNow() {
        final TouchSkinFile.Layout now = new TouchSkinFile.Layout();
        now.landscape = touchLayout();
        now.portrait = touchLayoutPortrait();
        now.opacity = Math.round(100 * touchOpacity());
        now.symbols = touchSymbols();
        now.fixedStick = fixedStick();
        return now;
    }

    /** The layout from before a shared one was put in use, or null: Controls > Previous Layout. */
    TouchSkinFile.Layout touchLayoutBackup() {
        final TouchSkinFile.Info kept = TouchSkinFile.read(prefs.getString("touch_layout_backup", "").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return kept == null ? null : kept.layout;
    }

    /** Puts `layout` in use and keeps the one there was, which the same call brings back. */
    void swapTouchLayout(TouchSkinFile.Layout layout) {
        final TouchSkinFile.Info kept = new TouchSkinFile.Info();
        kept.layout = touchLayoutNow();
        prefs.edit().putString("touch_layout_backup", TouchSkinFile.write(kept))
                .putString("touch_layout", TouchLayout.parse(layout.landscape).text())
                .putString("touch_layout_portrait", TouchLayout.parse(layout.portrait).text())
                .putFloat("touch_opacity", Math.max(0, Math.min(100, layout.opacity)) / 100f)
                .putInt("touch_symbols", Math.max(0, Math.min(2, layout.symbols)))
                .putBoolean("touch_fixed_stick", layout.fixedStick)
                .commit();
    }

    /**
     * GX Thread: GX work on its own thread; read when the game starts. Nothing stored (a preset undone that found nothing,
     * the settings cleared) is the device profile's own pick: off is only what the player turned off.
     */
    boolean gxThread() { return prefs.getBoolean("gx_thread", DeviceProfile.GX_THREAD); }
    /**
     * What the game starts with: Ultra Low under the 30 FPS Lock always runs GX Thread (Redmi bench: the
     * Lock alone saved 23% of the game thread's work a step, with GX Thread 36%, and steadier frames).
     * The menu's switch keeps the player's own choice. The GL backend still turns it off by itself.
     */
    boolean gxThreadAtStart() { return gxThread() || (lowEndLevel() == PRESET_EXTREME_LOW && fpsLock30()); }
    void setGxThread(boolean on) { prefs.edit().putBoolean("gx_thread", on).commit(); }
    /** Thermal Control (off by default): 30 FPS Lock and a lower resolution while the phone is warm. */
    boolean thermalControl() { return prefs.getBoolean("thermal_control", false); }
    void setThermalControl(boolean on) { prefs.edit().putBoolean("thermal_control", on).commit(); }
    /** Sustained Performance (off by default): clocks the phone can hold for a long session. */
    boolean sustainedPerformance() { return prefs.getBoolean("sustained_performance", false); }
    void setSustainedPerformance(boolean on) { prefs.edit().putBoolean("sustained_performance", on).commit(); }
    /** Recording-friendly audio (off by default): the sound stays on the path a screen recording captures. */
    boolean recordingAudio() { return prefs.getBoolean("recording_audio", false); }
    void setRecordingAudio(boolean on) { prefs.edit().putBoolean("recording_audio", on).commit(); }
    /** Upload Memory (Vulkan renderer): 0 Auto (measured at start), 1 Standard (write-combined), 2 Cached. */
    int uploadMemory() { return prefs.getInt("upload_memory", 0); }
    void setUploadMemory(int mode) { prefs.edit().putInt("upload_memory", mode).commit(); }

    /** Whether the phone has Android's sustained performance mode (Window.setSustainedPerformanceMode). */
    static boolean sustainedSupported(android.content.Context context) {
        final android.os.PowerManager pm = context.getSystemService(android.os.PowerManager.class);
        return pm != null && pm.isSustainedPerformanceModeSupported();
    }

    /**
     * Thermal Control works on every phone: the native side reads the system's thermal headroom
     * where there is one and the battery temperature otherwise. Not probed here: Android answers
     * NaN to headroom calls less than 10 s apart, and a probe right before the game spent its call.
     */
    static boolean thermalSupported(android.content.Context context) {
        return true;
    }

    /** Replacement textures (Dolphin-style tex1_*.png) from /sdcard/SB3Utage/Textures. */
    boolean customTextures() { return prefs.getBoolean("custom_textures", false); }
    void setCustomTextures(boolean on) { prefs.edit().putBoolean("custom_textures", on).commit(); }
    /** The texture mods in order with their ticks (TexturePacks: "1|name" or "0|name" per line). */
    String texturePacks() { return prefs.getString("texture_packs", ""); }
    void setTexturePacks(String value) { prefs.edit().putString("texture_packs", value).commit(); }
    /**
     * The installed mods (.sb3umod, Mods) in order, top first (the higher one wins), with their ticks: "1|id" or
     * "0|id" per line. Read at start, when the mods' layer is built.
     */
    String mods() { return prefs.getString("mods", ""); }
    void setMods(String value) { prefs.edit().putString("mods", value).commit(); }
    /** Whether the project's own characters were moved out of SB3Utage/Mods (Mods.moveOwn). */
    boolean ownModsMoved() { return prefs.getBoolean("own_mods_moved", false); }
    void setOwnModsMoved() { prefs.edit().putBoolean("own_mods_moved", true).commit(); }
    /** The order the ticked mods are merged in, and which list it is for (Mods.mergeOrder). */
    String modsOrder() { return prefs.getString("mods_order", ""); }
    void setModsOrder(String value) { prefs.edit().putString("mods_order", value).commit(); }
    /** With custom textures: every texture the game uses goes to Textures/Dump, named for its replacement. */
    boolean dumpTextures() { return prefs.getBoolean("dump_textures", false); }
    void setDumpTextures(boolean on) { prefs.edit().putBoolean("dump_textures", on).commit(); }
    /** Session Folders: each start of the game dumps into Textures/Dump/Session_<date-time> (AURORA_DUMP_SESSION). */
    boolean dumpSessions() { return prefs.getBoolean("dump_sessions", false); }
    void setDumpSessions(boolean on) { prefs.edit().putBoolean("dump_sessions", on).commit(); }
    /** Texture Creator Mode: the game reloads the ticked mods a moment after one of their files changes. */
    boolean textureCreator() { return prefs.getBoolean("texture_creator", false); }
    void setTextureCreator(boolean on) { prefs.edit().putBoolean("texture_creator", on).commit(); }

    /** HD Textures: 0 off, 1 live (upscaled 2x while playing, kept in HD-Cache). */
    int hdTextures() { return Math.max(0, Math.min(1, prefs.getInt("hd_textures", 0))); }
    void setHdTextures(int mode) { prefs.edit().putInt("hd_textures", mode).commit(); }
    /** Disk budget of the HD texture cache, in MB. */
    static final int[] HD_CACHE_SIZES = {512, 1024, 2048};
    int hdCacheMb() { return prefs.getInt("hd_cache_mb", 1024); }
    void setHdCacheMb(int mb) { prefs.edit().putInt("hd_cache_mb", mb).commit(); }
    /** Texture Size: replacement textures are shrunk as they load to at most this many times the game's (0: full). */
    static final int[] TEXTURE_SCALES = {0, 2, 1};
    int textureScale() { return prefs.getInt("texture_scale", 0); }
    void setTextureScale(int scale) { prefs.edit().putInt("texture_scale", scale).commit(); }
    /** Report Texture Keys: the log lists the name of each texture the game uses (no images). */
    boolean textureKeyReport() { return prefs.getBoolean("texture_key_report", false); }
    void setTextureKeyReport(boolean on) { prefs.edit().putBoolean("texture_key_report", on).commit(); }

    /** The in-app recorder's GameRecorder.QUALITIES entry (720p 30 FPS at first: half the work of 60). */
    int recordQuality() { return prefs.getInt("record_quality", 0); }
    void setRecordQuality(int quality) { prefs.edit().putInt("record_quality", quality).commit(); }

    /** The launcher's language: Tr.AUTO (from the phone's region), Tr.ENGLISH or Tr.INDONESIAN (at first). */
    int language() { return prefs.getInt("language", Tr.INDONESIAN); }
    void setLanguage(int language) { prefs.edit().putInt("language", language).commit(); }

    /** The build whose release notes the player has seen ("" before the first). */
    String notesSeen() { return prefs.getString("notes_seen", ""); }
    void setNotesSeen(String build) { prefs.edit().putString("notes_seen", build).commit(); }

    /** What Recommended for This Phone's Use Recommended changed, "key=value" a line, for its Undo ("" none). */
    String recommendBackup() { return prefs.getString("recommend_backup", ""); }
    void setRecommendBackup(String backup) { prefs.edit().putString("recommend_backup", backup).commit(); }

    /** Lowers the render resolution while the GPU holds the game back (the chosen one is the ceiling). */
    boolean dynamicResolution() { return prefs.getBoolean("dynamic_resolution", false); }
    void setDynamicResolution(boolean on) { prefs.edit().putBoolean("dynamic_resolution", on).commit(); }

    /** "2× (960p)": the scale and the number of lines it renders, as the menu shows it. */
    static String resolutionLabel(float scale) {
        if (scale <= 0f) return Tr.t("Match screen");
        final String factor = scale == Math.rint(scale)
                ? String.valueOf((int) scale) : String.valueOf(scale);
        return factor + "× (" + Math.round(480 * scale) + "p)";
    }
}
