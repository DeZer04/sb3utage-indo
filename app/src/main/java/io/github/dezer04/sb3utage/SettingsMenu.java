package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.graphics.Color;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * The settings, one section at a time, drawn into a column the caller owns: the launcher's page (under
 * its category tabs) or the in-game menu. Each change is saved to the app's preferences and written to
 * Config.toml at once, then `onChanged` runs (the launcher redraws its summary, the game applies what
 * it can while playing).
 *
 * In the game, settings that are only read when the game starts carry a red "restart" warning: they
 * are saved, and apply the next time the game starts.
 */
final class SettingsMenu {
    private static final String TAG = "Basara";

    static final int DISPLAY = 0, GRAPHICS = 1, PERFORMANCE = 2, CONTROLS = 3, SAVE_DATA = 4, CHEATS = 5,
            TEXTURES = 6, SYSTEM = 7, STATES = 8, QUICK = 9;
    /** Not a tab: Graphics' GPU driver rows alone, in the start screen's window (driverSheet). */
    private static final int DRIVERS = 10;
    private static final String[] NAMES = {"Display", "Graphics", "Performance", "Controls", "Save Data",
        "Cheats", "Mods", "Saves & System", "Save State", "Quick"};
    private static final int[] ICONS = {R.drawable.ic_display, R.drawable.ic_graphics, R.drawable.ic_performance,
        R.drawable.ic_controls, R.drawable.ic_save, R.drawable.ic_cheats, R.drawable.ic_textures,
        R.drawable.ic_system, R.drawable.ic_save, R.drawable.ic_quick};

    static String name(int section) { return Tr.t(NAMES[section]); }
    static int icon(int section) { return ICONS[section]; }
    /** Sections a player should know are risky (warning colour on their tab). */
    static boolean risky(int section) { return section == CHEATS || section == STATES; }
    /** A tab shown greyed out that cannot be opened (none since 1.0.8: Cheats is left out instead). */
    static boolean disabled(int section) { return section == CHEATS && !BuildConfig.CHEATS; }

    /**
     * The game's menu (1.0.8 layout, research_1208/settings): Quick first, the menu opens on it; Save Data sits
     * in Saves & System; Cheats only in a build with them. The tabs shrink to fit (GameActivity.fitTabs).
     */
    static int[] gameSections() {
        return BuildConfig.CHEATS
                ? new int[] {QUICK, DISPLAY, GRAPHICS, PERFORMANCE, CONTROLS, STATES, CHEATS, TEXTURES, SYSTEM}
                : new int[] {QUICK, DISPLAY, GRAPHICS, PERFORMANCE, CONTROLS, STATES, TEXTURES, SYSTEM};
    }

    /** The game's own rows for System (game file, updates). */
    interface SystemRows { void fill(SettingsMenu menu); }

    private final Activity activity;
    private final LinearLayout rows;
    private final boolean inGame;
    private final Runnable onChanged;
    private AppSettings settings;
    private int section = DISPLAY;
    SystemRows systemRows;
    /** The game's Save State rows (experimental save states, GameActivity.stateRows). */
    SystemRows stateRows;
    /** The owner draws its own frame (tabs, title, buttons) again in the new language. */
    Runnable languageChanged;
    /** Closes the menu and opens the touch layout editor (the game's menu), or null. */
    Runnable layoutEditor;
    /** In the game: closes the menu and the game goes on (Save On-Screen Textures needs its next frames). */
    Runnable resumeGame;
    /** In the game: asks, then closes it for the launcher's Mods tab (installing and removing mods), or null. */
    Runnable manageMods;

    SettingsMenu(Activity activity, LinearLayout rows, boolean inGame, Runnable onChanged) {
        this.activity = activity;
        this.rows = rows;
        this.inGame = inGame;
        this.onChanged = onChanged;
        this.settings = new AppSettings(activity);
    }

    int section() { return section; }

    private void save() {
        try {
            AppFiles.writeConfig(activity, settings);
        } catch (Exception e) {
            Log.e(TAG, "could not save the settings", e);
        }
    }

    /** After a change: save, tell the owner, and draw the section again with the new values. */
    void changed() {
        save();
        if (onChanged != null) onChanged.run();
        if (section == DRIVERS) Ui.redraw(rows, () -> show(DRIVERS));  // its window has nobody else to keep the focus
        else show(section);
    }

    /** Draws `index` again in place (the views swap before the next frame, so nothing jumps). */
    void show(int index) {
        if (index == TEXTURES && section != index && !hdBusy) hdCacheBytes = -1;  // count again on entry
        section = index;
        settings = new AppSettings(activity);  // the other process may have written it
        rows.removeAllViews();
        switch (index) {
            case QUICK: showQuick(); break;
            case DRIVERS: showGpuDrivers(); break;
            case DISPLAY: showDisplay(); break;
            case GRAPHICS: showGraphics(); break;
            case PERFORMANCE: showPerformance(); break;
            case CONTROLS: showControls(); break;
            case SAVE_DATA: showSaveData(); break;
            case CHEATS: showCheats(); break;
            case TEXTURES: showTextures(); break;
            case STATES:
                if (stateRows != null) stateRows.fill(this);
                break;
            default:
                if (systemRows != null) systemRows.fill(this);
                break;
        }
        if (pendingChanged != null) pendingChanged.run();
    }

    /** Runs after each draw: the in-game footer shows the restart-only settings that wait (pendingRestarts). */
    Runnable pendingChanged;

    /**
     * A setting read once when the game starts: the card already says so in red. It is saved now and
     * applies after Restart (beside Resume) or the next time the app opens.
     */
    private void confirmRestart(String name, String now, String before, Runnable revert) {
        changed();
    }

    // --- sections --------------------------------------------------------------------------------

    /**
     * Quick (1.0.8): what players change most, each built by the same method as in its own tab, so both stay
     * the same: the preset, the 3D resolution, the FPS Limit, Reduce Effects, the camera, the touch layout and
     * the FPS display, Send Log to Telegram. 1.0.9: Recommended for This Phone first.
     */
    private void showQuick() {
        Recommended.row(activity, this, settings);
        presetRow();
        resolutionRow();
        fpsLimitRow();
        reduceEffectsRow();
        cameraDistanceRow();
        touchLayoutRow();
        overlayToggleRow();
        actionRow(Tr.t("Co-op Settings"), Tr.t("What counts when two phones play together, in one place."), Tr.t("Open"),
                () -> CoopSettings.show(activity, this::changed, activity instanceof GameActivity ? ((GameActivity) activity)::restartForRoom : null));
        sendLogRow();  // also in Saves & System, five screens down: players asked where it is
    }

    private void showDisplay() {
        group(Tr.t("Screen Shape"));
        choiceRow(Tr.t("Screen Orientation"), Tr.t("Portrait: the picture at the top, the touch controls below it. "
                + "Play without turning the phone, or stream it upright. Auto-rotate follows the phone's own "
                + "setting. Each orientation keeps its own touch layout."),
                new String[] {Tr.t("Landscape"), Tr.t("Portrait"), Tr.t("Auto-rotate")}, settings.screenOrientation(),
                true, which -> settings.setScreenOrientation(which));
        choiceRow(Tr.t("Aspect Ratio"), Tr.t("The shape of the picture."),
                new String[] {Tr.t("Original 4:3"), "16:9", Tr.t("Fill Screen")}, settings.aspectMode(), true,
                which -> settings.setAspectMode(which));
        final boolean fill = settings.aspectMode() == AppSettings.ASPECT_FILL;
        restart(null);
        toggleRow(Tr.t("Wider View (Hor+)"), fill
                        ? Tr.t("Fill Screen shows more of the battlefield at the sides instead of stretching the 3D picture, "
                                + "as Dolphin's widescreen does. From the next start of the game.")
                        : Tr.t("Choose Fill Screen to use it."),
                settings.realWidescreen(), fill,
                on -> raise(Recommended.KEY_WIDER, () -> settings.setRealWidescreen(on)));
        restart(null);
        toggleRow(Tr.t("Unstretched HUD (Experimental)"), fill
                        ? Tr.t("Fill Screen keeps the HUD, text, menus and movies in their own shape instead of "
                                + "stretching them. Bars, fades and screen effects still reach the edges. Off: "
                                + "everything 2D stretches to the screen, as in Dolphin. From the next start of the "
                                + "game.")
                        : Tr.t("Choose Fill Screen to use it."),
                settings.proportionalHud(), fill, on -> settings.setProportionalHud(on));
        choiceRow(Tr.t("Talk Box with 2 Players"), Tr.t("Hides the talk box (face, name and text) in battles with 2 "
                + "players. The voices still play. Mission announcements stay. In co-op player 1's choice counts on "
                + "both phones, from the start of the session."),
                new String[] {Tr.t("Show"), Tr.t("Hide")}, settings.hideTalk2p() ? 1 : 0, true,
                which -> settings.setHideTalk2p(which == 1));
        group(Tr.t("Screen Colours"));
        screenColourRows();
    }

    /** Language: in Saves & System since 1.0.8 (GameActivity.systemRows). */
    void languageRow() {
        choiceRow(Tr.t("Language"), Tr.t("The menus' language. Auto follows the phone's region: Indonesian "
                        + "in Indonesia, English elsewhere."),
                new String[] {Tr.t("Auto"), "English", "Bahasa Indonesia"}, settings.language(), true, which -> {
                    settings.setLanguage(which);
                    Tr.init(activity);
                    START_VALUES.clear();  // keyed by the translated names
                    PENDING.clear();
                    changed();  // drawn again in the new language
                    if (languageChanged != null) languageChanged.run();  // the tabs, title and buttons too
                });
    }

    /** Top-Down Camera: off, a level, or Custom; Angle and Distance set the view (a slider makes it Custom). */
    private void topCameraRows() {
        final int top = settings.topCamera();
        choiceRow(Tr.t("Top-Down Camera (Experimental)"), Tr.t("Battles seen from above, as in Diablo. Your character "
                + "stays in the middle and the view turns with the game's camera. Low, Medium and High set how steep "
                + "and far; Angle and Distance below set your own. Cutscenes keep their own camera. Roofs, gates and "
                + "walls between the camera and your character are cut away."),
                new String[] {Tr.t("Off"), Tr.t("Low"), Tr.t("Medium"), Tr.t("High"), Tr.t("Custom")}, top, true,
                which -> {
                    if (which < AppSettings.TOP_CAMERA_CUSTOM) settings.setTopCamera(which);
                    else settings.setTopCameraView(settings.topCameraAngle(), settings.topCameraDistance());
                });
        final int minAngle = AppSettings.TOP_CAMERA_MIN_ANGLE, angleStep = AppSettings.TOP_CAMERA_ANGLE_STEP;
        final String[] angles = new String[(AppSettings.TOP_CAMERA_MAX_ANGLE - minAngle) / angleStep + 1];
        for (int i = 0; i < angles.length; ++i) angles[i] = (minAngle + i * angleStep) + "°";
        sliderRow(Tr.t("Angle"), angles, (settings.topCameraAngle() - minAngle) / angleStep, top != 0,
                step -> settings.setTopCameraView(minAngle + step * angleStep, settings.topCameraDistance()));
        final int minDistance = AppSettings.TOP_CAMERA_MIN_DISTANCE;
        final String[] distances = new String[AppSettings.TOP_CAMERA_MAX_DISTANCE - minDistance + 1];
        for (int i = 0; i < distances.length; ++i) distances[i] = (minDistance + i) + " m";
        sliderRow(Tr.t("Distance"), distances, settings.topCameraDistance() - minDistance, top != 0,
                step -> settings.setTopCameraView(settings.topCameraAngle(), minDistance + step));
    }

    private void cameraDistanceRow() {
        final String[] cameraOptions = new String[AppSettings.CAMERA_DISTANCES.length];
        for (int i = 0; i < cameraOptions.length; ++i) cameraOptions[i] = AppSettings.cameraDistanceLabel(i);
        choiceRow(Tr.t("Camera Distance"), Tr.t("Zooms the battle camera out so more of the field is on screen. "
                        + "Cutscenes keep their framing. The zoom button right of + and L3 on a gamepad step through these too.")
                        + " " + Tr.t("In co-op player 1's choice counts on both phones, 1.5x at most, from the start "
                                + "of the session."),
                cameraOptions, settings.cameraDistance(), true,
                which -> raise(Recommended.KEY_CAMERA, () -> settings.setCameraDistance(which)));
    }

    /**
     * Sets one of the settings Recommended for This Phone covers, then (on an entry-level or low-end phone) its short
     * warning when the change just took it above the recommendation (Recommended.warnRaised).
     */
    private void raise(String key, Runnable set) {
        final boolean was = Recommended.aboveNow(activity, settings, key);
        set.run();
        Recommended.warnRaised(activity, settings, key, was, this::changed);
    }

    private void overlayToggleRow() {
        toggleRow(Tr.t("Show FPS & Stats"), Tr.t("A see-through bar at the top of the game with FPS and phone stats."),
                settings.showFps(), on -> {
                    settings.setShowFps(on);
                    // Players read CPU 90%+ as a problem: the numbers are explained the first time.
                    if (on && !settings.overlayHelpShown()) {
                        settings.setOverlayHelpShown();
                        showOverlayHelp();
                    }
                });
    }

    /** The FPS & stats overlay: on or off, its style and items, and what the numbers mean. */
    private void overlayRows() {
        overlayToggleRow();
        choiceRow(Tr.t("Overlay Style"), settings.showFps()
                        ? Tr.t("Bar: one see-through bar at the top centre. Minimal: no bar, the FPS large in the "
                                + "top left with the other items under it.")
                        : Tr.t("Turn Show FPS & Stats on to choose."),
                new String[] {Tr.t("Bar"), Tr.t("Minimal")}, settings.overlayStyle(), settings.showFps(),
                which -> settings.setOverlayStyle(which));
        final String[] items = {Tr.t("FPS"), Tr.t("CPU %"), Tr.t("GPU %"), Tr.t("Battery"), Tr.t("Temperature °C"), Tr.t("Details (ms, draws, RAM)"),
                Tr.t("Frametime Graph")};
        final int mask = settings.overlayItems();
        final boolean[] lit = new boolean[items.length];
        for (int i = 0; i < 6; ++i) lit[i] = (mask & (1 << i)) != 0;
        lit[6] = settings.frameGraph();
        multiRow(Tr.t("Overlay Items"), settings.showFps()
                        ? Tr.t("Tap to show or hide each one. FPS is the game's speed (game/drawn with Frameskip). "
                                + "CPU 80-100% is normal: What the Numbers Mean, below.")
                        : Tr.t("Turn Show FPS & Stats on to choose."),
                items, lit, settings.showFps(), which -> {
                    if (which == 6) settings.setFrameGraph(!settings.frameGraph());
                    else settings.setOverlayItems(settings.overlayItems() ^ (1 << which));
                });
        actionRow(Tr.t("What the Numbers Mean"), Tr.t("CPU near 100% is normal. FPS and MAX tell whether the game "
                + "runs well."), Tr.t("Read"), this::showOverlayHelp);
    }

    /**
     * A closed "Advanced ▸" heading over rows for testers and mod makers (`body`); tapped, it opens until the app
     * closes. `key` tells the tabs' groups apart.
     */
    private void advancedGroup(String key, Runnable body) {
        final boolean open = OPEN_ADVANCED.contains(key);
        final TextView caption = Ui.caption(activity, Tr.t("Advanced") + (open ? "  ▾" : "  ▸"));
        caption.setPadding(dp(4), rows.getChildCount() > 0 ? dp(14) : dp(2), 0, dp(6));
        caption.setClickable(true);
        caption.setOnClickListener(v -> {
            if (!OPEN_ADVANCED.remove(key)) OPEN_ADVANCED.add(key);
            show(section);
        });
        rows.addView(caption);
        if (open) {
            body.run();
        } else {
            note(Tr.t("Tap to show the settings for testers and mod makers."), Ui.MUTED);
        }
    }

    private static final java.util.Set<String> OPEN_ADVANCED = new java.util.HashSet<>();

    /**
     * Screen Colours (AetherSX2's Shade Boost: brightness, contrast, saturation, plus gamma) and FXAA, drawn on the
     * copy of the picture to the screen: right away, nearly free on the GPU. Not with an Upscaler, which draws it.
     */
    private void screenColourRows() {
        final boolean plain = settings.fsr() == 0;
        if (!plain) {
            // Most players have an Upscaler on (FSR Light by default), which draws the picture instead.
            explainedActionRow(Tr.t("Upscaler Is On"), Tr.t("Screen Colours and Smooth Edges work with the Upscaler "
                    + "off (Graphics > Upscaler)."), Tr.t("Turn Off"), () -> settings.setFsr(0));
        }
        final String[] presets = {Tr.t("Natural"), Tr.t("Bright"), Tr.t("Vivid"), Tr.t("Film"), Tr.t("Dim"),
                Tr.t("Custom")};
        choiceRow(Tr.t("Screen Colours"), plain
                        ? Tr.t("Brightness, contrast and saturation of the picture, as Shade Boost in AetherSX2. Natural is "
                                + "the game's own colours; moving a slider below makes it Custom.")
                        : Tr.t("Set Upscaler to Off to use it."),
                presets, Math.min(settings.colorPreset(), AppSettings.COLOR_CUSTOM), plain, which -> {
                    if (which < AppSettings.COLOR_CUSTOM) settings.setColorPreset(which);
                });
        final String[] levels = new String[21];
        for (int i = 0; i < levels.length; ++i) levels[i] = String.valueOf(i * 5);
        final String[] names = {Tr.t("Brightness"), Tr.t("Contrast"), Tr.t("Saturation"), Tr.t("Gamma")};
        final int[] values = {settings.colorBrightness(), settings.colorContrast(), settings.colorSaturation(),
                settings.colorGamma()};
        for (int i = 0; i < names.length; ++i) {
            final int which = i;
            sliderRow(names[i], levels, Math.round(values[i] / 5f), plain, step -> settings.setColorLevel(which, step * 5));
        }
        toggleRow(Tr.t("Smooth Edges (FXAA)"), plain
                        ? Tr.t("Smooths jagged edges, as Dolphin's FXAA. Costs a little GPU: on weaker phones (PowerVR, "
                                + "older Adreno and Mali) it can lower the FPS.")
                        : Tr.t("Set Upscaler to Off to use it."),
                settings.fxaa(), plain, on -> settings.setFxaa(on));
    }

    /** The overlay's numbers, in words: CPU 80-100% is the game waiting for its next frame, not a problem. */
    private void showOverlayHelp() {
        new Sheet(activity, Tr.t("What the Numbers Mean"), Tr.t(OVERLAY_HELP))
                .action(Tr.t("OK"), null, true, false, null)
                .show();
    }

    static final String OVERLAY_HELP = "FPS: frames a second at the game's own speed; 30 or 60, as set, is full speed. With Frameskip on it reads game/drawn, such as 30/15: the game runs at 30 and draws 15 pictures.\n\nMAX: the longest gap between two pictures in that second; under about 40 ms it plays smoothly.\n\nCPU: how busy the game's own thread is, on one core of the phone, not the whole processor. The Wii game waits for its next frame by checking the clock over and over, so 80-100% is normal even when everything runs well. Only when FPS stays under its target does a high CPU mean the phone is the limit.\n\nGPU: how busy the graphics chip is; with ~ it is an estimate from the renderer, as some phones do not let apps read the chip.\n\n°C: temperature. A hot phone slows itself down; a cooler room or a lower resolution helps.";

    /** Render Resolution, shared with the launcher's quick settings. */
    void resolutionRow() {
        final float[] scales = AppSettings.RESOLUTION_SCALES;
        final String[] labels = new String[scales.length];
        final int selected = resolutionIndex(settings);
        for (int i = 0; i < scales.length; ++i) labels[i] = AppSettings.resolutionLabel(scales[i]);
        sliderRow(Tr.t("3D Resolution"), labels, selected, true,
                which -> raise(Recommended.KEY_RESOLUTION, () -> settings.setResolutionScale(scales[which])));
    }

    // Presets no longer hold their settings (1.0.8): every row can be changed, and the preset then shows Custom
    // (shownPreset). These stay for the rows that still name a key.
    private boolean free(String key) {
        return true;
    }

    private String held(String key, String about) {
        return about;
    }

    private void heldToggle(String key, String title, String about, boolean on, Toggle toggle) {
        toggleRow(title, about, on, toggle);
    }

    /** The real screen size (the app's own metrics leave out the system bars). */
    static DisplayMetrics screenMetrics(Activity activity) {
        final DisplayMetrics m = new DisplayMetrics();
        activity.getWindowManager().getDefaultDisplay().getRealMetrics(m);
        return m;
    }

    static int resolutionIndex(AppSettings settings) {
        final float[] scales = AppSettings.RESOLUTION_SCALES;
        for (int i = 0; i < scales.length; ++i) {
            if (scales[i] <= 0f ? settings.resolutionScale() <= 0f
                    : Math.abs(scales[i] - settings.resolutionScale()) < 0.01f) {
                return i;
            }
        }
        return 3;
    }


    static final String[] UPSCALERS = {"Off", "FSR Light", "FSR Full", "SGSR"};

    /** Display Resolution: the size of the picture the game sends to the screen (GameActivity). */
    private void displayResolutionRow() {
        final int[] lines = AppSettings.DISPLAY_LINES;
        final String[] labels = new String[lines.length];
        int selected = 0;
        for (int i = 0; i < lines.length; ++i) {
            labels[i] = lines[i] == 0 ? Tr.t("Screen") : lines[i] + "p";
            if (lines[i] == settings.displayLines()) selected = i;
        }
        final DisplayMetrics m = screenMetrics(activity);
        final int shortSide = Math.min(m.widthPixels, m.heightPixels);
        restart(null);
        choiceRow(Tr.t("Output Resolution"), held("display_lines", Tr.t("The picture the game sends to the screen, which stretches it "
                        + "for free. Lower takes GPU work off every frame, menus too: steadier fps on a slow "
                        + "phone, blurrier picture. This screen: ") + Math.max(m.widthPixels, m.heightPixels)
                        + "×" + shortSide + Tr.t(" (a size at or above it changes nothing).")),
                labels, selected, free("display_lines"), which -> settings.setDisplayLines(lines[which]));
    }

    /** Off / FSR Light / FSR Full / SGSR, shared with the launcher's quick settings. */
    void upscalerRow() {
        final String[] labels = new String[UPSCALERS.length];
        for (int i = 0; i < labels.length; ++i) labels[i] = Tr.t(UPSCALERS[i]);
        choiceRow(Tr.t("Upscaler"), held("fsr_on", Tr.t("Keeps a picture rendered below the screen's resolution sharp when it is "
                        + "stretched. FSR Light sharpens it and costs almost nothing. FSR Full adds FSR1's edge-aware "
                        + "upscale: sharpest, but several ms on a small phone GPU. SGSR: Qualcomm's edge-aware "
                        + "upscale in one pass, lighter than FSR Full.")),
                labels, settings.fsr(), free("fsr_on"), which -> settings.setFsr(which));
    }

    private void showGraphics() {
        group(Tr.t("Quality"));
        presetRow();
        presetRestoreRow();
        resolutionRow();
        displayResolutionRow();
        upscalerRow();
        choiceRow(Tr.t("Texture Detail"), held("texture_filter", Tr.t("Keeps ground, walls and characters sharp, also "
                + "seen at an angle. It shows most at a low 3D Resolution. Sharpest costs a little more on a small "
                + "phone GPU.")),
                new String[] {Tr.t("Original"), Tr.t("Sharp"), Tr.t("Sharpest")}, settings.textureFilter(),
                free("texture_filter"),
                which -> settings.setTextureFilter(which));
        group(Tr.t("Effects"));
        reduceEffectsRow();
        toggleRow(Tr.t("Disable Fog"), Tr.t("Removes the distance haze, so far scenery stays clear. "
                        + "A small saving on slow GPUs."),
                settings.disableFog(), on -> settings.setDisableFog(on));
        group(Tr.t("HD Textures & Size"));
        showHdTextures();
        showTextureScale();
        advancedGroup("graphics", this::graphicsAdvancedRows);
    }

    /** Graphics > Advanced: the renderer, GPU drivers, Graphics Compatibility and Upload Memory. */
    private void graphicsAdvancedRows() {
        restart(null);
        choiceRow(Tr.t("Graphics Compatibility"), Tr.t("Repairs 3D models that some phones break: scrambled textures, "
                + "stretched characters. Auto uses them where needed."),
                new String[] {Tr.t("Auto"), Tr.t("On"), Tr.t("Off")}, settings.gpuCompat(), true,
                which -> settings.setGpuCompat(which));
        restart(null);
        // Only the renderers that run on the GPU driver chosen below (GpuDrivers.rendererRuns): with a
        // driver the player installed, the game works on that driver alone.
        final java.util.List<Integer> renderers = new java.util.ArrayList<>();
        final java.util.List<String> rendererNames = new java.util.ArrayList<>();
        int rendererIndex = 0;
        for (int which : AppSettings.RENDERER_ORDER) {
            if (!GpuDrivers.rendererRuns(activity, settings, which)) continue;
            if (which == GpuDrivers.effectiveRenderer(activity, settings)) rendererIndex = renderers.size();
            renderers.add(which);
            rendererNames.add(Tr.t(AppSettings.rendererName(which)));
        }
        final GpuDrivers.Driver activeDriver = GpuDrivers.find(activity, settings.gpuDriver());
        choiceRow(Tr.t("Renderer"), Tr.t("Auto picks one for this phone (the Vulkan renderer on most). Vulkan: the game talks to the "
                        + "Vulkan driver directly. WebGPU 1.2: the WebGPU (Dawn) renderer. OpenGL ES (Experimental): "
                        + "WebGPU on OpenGL ES, for phones whose Vulkan driver shows a black screen or closes the game.")
                        + (activeDriver == null ? "" : " " + Tr.t("With an installed GPU driver, only the renderers "
                        + "that run on it are listed (never OpenGL ES: the driver is Vulkan only).")),
                rendererNames.toArray(new String[0]), rendererIndex,
                true, index -> {
                    final int which = renderers.get(index);
                    final int before = settings.renderer();
                    settings.setRenderer(which);
                    confirmRestart(Tr.t("Renderer"), AppSettings.rendererName(which), AppSettings.rendererName(before),
                            () -> settings.setRenderer(before));
                }, false);
        showGpuDrivers();
        restart(null);
        choiceRow(Tr.t("Upload Memory (Vulkan)"), Tr.t("Vulkan renderer: the memory the game writes its graphics data into. "
                        + "Auto measures at start which one is faster on this phone. Standard suits most phones, "
                        + "Cached helps some slow ones."),
                new String[] {Tr.t("Auto"), Tr.t("Standard"), Tr.t("Cached")}, settings.uploadMemory(), true,
                which -> settings.setUploadMemory(which));
    }

    /** System's report tools (launcher only): share a run's log, the device info, reset and clear. */
    /** Recording-Friendly Audio, beside Recording Quality (GameActivity.systemRows). */
    void recordingAudioRow() {
        restart(null);
        toggleRow(Tr.t("Recording-Friendly Audio"), Tr.t("For screen recordings: some phones play the game's sound "
                        + "on a fast path that recordings miss, so the video comes out silent. On keeps the sound on "
                        + "the regular path, with a little more delay. Applies when the game starts again."),
                settings.recordingAudio(), on -> settings.setRecordingAudio(on));
    }

    private void sendLogRow() {
        actionRow(Tr.t("Report a Problem"), ReportSheet.about(activity), Tr.t("Open"), () -> ReportSheet.open(activity, null, null));
        actionRow(Tr.t("Send Log to Telegram"), Tr.t("Sends the log of your last game to the developer. The chat with "
                + "deoexp opens with this phone's details, then the log file follows."), Tr.t("Send"),
                () -> LogShare.sendToTelegram(activity, null));
    }

    void reportRows(boolean gameRunning) {
        final boolean files = AppFiles.hasFileAccess(activity);
        actionRow(Tr.t("Share Log"), files
                        ? Tr.t("Sends the log of the times you played that you pick. As one zip with the device info, "
                                + "to Discord, Telegram, WhatsApp or anywhere else; the last crash is picked already.")
                        : Tr.t("Needs \"All files access\" for this app, to read the logs."),
                files ? Tr.t("Share") : null, () -> LogShare.show(activity));
        sendLogRow();
        if (PgoRecorder.enabled()) {
            actionRow(Tr.t("Send PGO Profile"), PgoRecorder.summary(activity) + ". " + Tr.t("What this recorder build "
                            + "noted while you played, for making the next version faster on phones like yours: to "
                            + "the chat with deoexp in Telegram."), Tr.t("Send"),
                    () -> PgoRecorder.send(activity));
        }
        actionRow(Tr.t("Support on Telegram"), Tr.t("Questions, bugs and help: t.me/deoexp"), Tr.t("Open"),
                () -> LogShare.openTelegram(activity));
        actionRow(Tr.t("Device Info"), LogShare.deviceInfo(activity).trim(), Tr.t("Copy"),
                () -> LogShare.copyDeviceInfo(activity));
        actionRow(Tr.t("Reset and Clear"), Tr.t("Puts the settings back, or clears caches and logs. You choose which: "
                + "all settings, the HD texture cache, the shader cache, the testing options, the logs."),
                Tr.t("Choose"), () -> DevTools.showReset(activity, gameRunning, () -> show(SYSTEM)));
    }

    /** Mods: the file mods (.sb3umod, Mods), then the texture mods: packs, dump, the key report and HD Textures. */
    private void showTextures() {
        showFileMods();
        group(Tr.t("Texture Mods"));
        showCustomTextures();
        if (inGame && resumeGame != null && AppFiles.hasFileAccess(activity)) {
            group(Tr.t("Texture Creator"));
            showTextureCreator();
        }
        advancedGroup("textures", this::showTextureTools);
    }

    /**
     * In the game, first: what a skin maker presses most. Pause on the hero, save what is on screen, edit
     * the PNGs into a mod, reload (TextureTools; the steps are in Textures/README.txt).
     */
    private void showTextureCreator() {
        explainedActionRow(Tr.t("Save On-Screen Textures"), Tr.t("Saves every texture of the next frames as a PNG. "
                + "The menu closes for it; they go to Textures/Dump/Snapshot_<date> with an index.txt (most used "
                + "first). Pause on your hero first."),
                Tr.t("Save"), () -> TextureTools.snapshot(activity, resumeGame));
        explainedActionRow(Tr.t("Reload Textures"), settings.customTextures()
                        ? Tr.t("Reads the ticked mods again, ticks changed below too, so an edited PNG shows "
                                + "without a restart.")
                        : Tr.t("Turn Use Texture Mods on to choose."),
                settings.customTextures() ? Tr.t("Reload") : null,
                () -> TextureTools.reload(activity, settings, resumeGame));
    }

    /**
     * The HD cache size, counted (or the cache deleted) off the UI thread: it holds thousands of files on
     * shared storage, and walking them on every redraw made the section stutter. -1: not counted yet.
     */
    private static long hdCacheBytes = -1;
    private static boolean hdBusy;

    private void hdCacheWork(java.io.File dir, boolean clear) {
        if (hdBusy) return;
        hdBusy = true;
        new Thread(() -> {
            if (clear) AppFiles.deleteRecursively(dir);
            final long bytes = clear ? 0 : AppFiles.folderSize(dir);
            activity.runOnUiThread(() -> {
                hdBusy = false;
                hdCacheBytes = bytes;
                if (section == TEXTURES && !activity.isFinishing()) show(section);
            });
        }, "hd-cache-size").start();
    }

    /** Texture Size: large textures of the mods and of the patch (Sin-Nohara) shrunk as they load. */
    private void showTextureScale() {
        final int[] scales = AppSettings.TEXTURE_SCALES;
        int selected = 0;
        for (int i = 0; i < scales.length; ++i) if (scales[i] == settings.textureScale()) selected = i;
        restart(null);
        choiceRow(Tr.t("Texture Size"), Tr.t("Smaller mod textures take less GPU memory (RAM on a phone). They also "
                + "upload faster; reading the files takes as long. Counts for mods and for Full Indo + Sin-Nohara "
                + "Textures. 2x stays sharp, 1x is the game's own size."),
                new String[] {Tr.t("Full"), "2x", "1x"}, selected, true,
                which -> settings.setTextureScale(scales[which]));
    }

    /** HD Textures: upscaled while playing, with their storage and cache. */
    private void showHdTextures() {
        restart(null);
        choiceRow(Tr.t("HD Textures"), held("hd_textures", Tr.t("Makes the game's textures twice as sharp. Each one "
                + "is upscaled in the background the first time it appears (blurry, then sharp) and kept for next "
                + "time. Uses more RAM and storage.")
                        + (weakPhone() ? Tr.t(" This phone has little RAM or renders below 1x: the gain is small.") : "")),
                new String[] {Tr.t("Off"), Tr.t("Live")}, settings.hdTextures(), free("hd_textures"), which -> {
                    final int before = settings.hdTextures();
                    settings.setHdTextures(which);
                    confirmRestart(Tr.t("HD Textures"), which == 1 ? Tr.t("Live") : "off", before == 1 ? Tr.t("Live") : "off",
                            () -> settings.setHdTextures(before));
                }, false);
        final int[] sizes = AppSettings.HD_CACHE_SIZES;
        int size = 1;
        for (int i = 0; i < sizes.length; ++i) if (sizes[i] == settings.hdCacheMb()) size = i;
        restart(null);
        choiceRow(Tr.t("HD Texture Storage"), settings.hdTextures() != 0
                        ? Tr.t("The most storage the sharper textures may take; once full, no new ones are made.")
                        : Tr.t("Turn HD Textures on to choose."),
                new String[] {Tr.t("512 MB"), Tr.t("1 GB"), Tr.t("2 GB")}, size, settings.hdTextures() != 0,
                which -> settings.setHdCacheMb(sizes[which]));
        final java.io.File hdCache = AppFiles.hdCacheDir();
        if (hdCache != null && hdCacheBytes < 0) hdCacheWork(hdCache, false);
        final long used = Math.max(0, hdCacheBytes);
        valueRow(Tr.t("HD Texture Cache"), hdCache == null ? "–"
                        : hdBusy || hdCacheBytes < 0 ? "…"
                        : String.format(java.util.Locale.ROOT, "%.0f MB", used / 1048576.0),
                used > 0 && !hdBusy ? Tr.t("Clear") : null, this::confirmClearHdCache);
    }

    /** What the game loaded per mod (Textures/Loaded.txt), read each time the Textures tab is shown. */
    private java.util.Map<String, TexturePacks.Used> used = new java.util.HashMap<>();

    /** Texture mods from the Textures folder: on or off, what was found, then each mod ticked and put in order. */
    private void showCustomTextures() {
        final String folder = folderName("Textures");
        final boolean files = AppFiles.hasFileAccess(activity);
        restart(null);
        toggleRow(Tr.t("Use Texture Mods"), null, settings.customTextures(), files, on -> settings.setCustomTextures(on));
        if (!files) {
            note(Tr.t("Needs \"All files access\" for this app, to read ") + folder + ".", Ui.WARNING);
            return;
        }
        final java.io.File root = AppFiles.textureDir();
        final java.util.List<TexturePacks.Pack> packs = TexturePacks.load(settings, root);
        final boolean enabled = settings.customTextures();
        // What the game plays, first wins: .sb3umod mods, the ticked texture mods, the patch's own textures.
        final java.util.List<TextureNames.Layer> layers = TexturePacks.layers(activity, settings, root, packs);
        used = TexturePacks.used(root, layers);
        TexturePacks.countMissing(activity, root, packs, layers, () -> {
            if (section == TEXTURES) show(section);
        });
        final java.util.Map<String, Integer> overridden = TexturePacks.overridden(layers);
        TextureNames.Layer patchLayer = null;
        for (TextureNames.Layer l : layers) if (l.kind == TextureNames.PATCH) patchLayer = l;
        showTextureStatus(packs, overridden, enabled, folder);

        group(Tr.t("Texture Mod Folders") + (inGame ? "  " + Tr.t("⟳ Restart") : ""));
        if (packs.isEmpty()) {
            note(Tr.t("No mods yet. Put each mod in its own folder in ") + folder + Tr.t(" (how: README.txt there)."),
                    Ui.SECONDARY);
        } else {
            note(Tr.t("Tap a mod to tick it, i for what was found in it. The higher mod wins when two change the "
                    + "same texture, and every mod wins over the patch's own textures (last row)."), Ui.MUTED);
        }
        for (int i = 0; i < packs.size(); ++i) packRow(packs, i, enabled, overridden);
        if (patchLayer != null) patchTexturesRow(patchLayer, overridden.get(patchLayer.id));
        if (packs.size() > 1) {
            final LinearLayout bulk = new LinearLayout(activity);
            for (int on = 1; on >= 0; --on) {
                final boolean tick = on == 1;
                final TextView chip = Ui.chip(activity, (tick ? Tr.t("Tick all") : Tr.t("Untick all"))
                        .toUpperCase(java.util.Locale.ROOT), false, enabled, v -> {
                    for (TexturePacks.Pack p : packs) p.on = tick;
                    TexturePacks.save(settings, packs);
                    changed();
                });
                final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, dp(28), 1f);
                if (!tick) params.leftMargin = dp(4);
                bulk.addView(chip, params);
            }
            rows.addView(bulk, Ui.matchWidth(dp(4)));
        }
        valueRow(Tr.t("Mods Folder"), folder, Tr.t("Rescan"), () -> TexturePacks.recount());
        explainedActionRow(Tr.t("Import Mod (.zip)"), Tr.t("Installs a texture mod from a .zip file. It gets its own "
                + "folder here and shows above, not ticked."),
                Tr.t("Import"), () -> TextureImport.start(activity, this::changed));
    }

    private boolean readingMods;

    /**
     * File mods (.sb3umod, Mods): ticked and ordered here like the texture mods, merged when the game starts again
     * (ModsPage.prepare); installed and removed on the app's first page.
     */
    private void showFileMods() {
        group(Tr.t("File Mods") + (inGame ? "  " + Tr.t("⟳ Restart") : ""));
        if (!AppFiles.hasFileAccess(activity)) {
            note(Tr.t("Needs \"All files access\" for this app, to read ") + folderName("Mods") + ".", Ui.WARNING);
            return;
        }
        if (!Mods.ready()) {  // the game's process: their lists are read when this page first asks, not while it waits
            note(Tr.t("Reading your mods…"), Ui.SECONDARY);
            if (!readingMods) {
                readingMods = true;
                final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
                new Thread(() -> {
                    Mods.warm();
                    main.post(() -> {
                        readingMods = false;
                        if (section == TEXTURES && !activity.isFinishing()) show(section);
                    });
                }, "mods-list").start();
            }
            return;
        }
        final Mods.Plan plan = Mods.plan(settings);
        final java.util.List<String> onNames = new java.util.ArrayList<>();
        for (Mods.Entry e : plan.entries) if (e.on) onNames.add(e.mod.name());
        if (inGame) trackRestart(Tr.t("File Mods"), onNames.isEmpty() ? Tr.t("None") : String.join(", ", onNames));
        final java.util.Map<String, java.util.List<String>> warnings = Mods.warnings(activity, plan, () -> {
            if (section == TEXTURES && !activity.isFinishing()) show(section);
        });
        if (plan.entries.isEmpty()) {
            note(Tr.t("No mods installed yet: install them on the app's first page, Mods tab."), Ui.SECONDARY);
        } else {
            note(Tr.t("Tap a mod to turn it on or off, i for details. The higher mod wins when two change the same "
                    + "part."), Ui.MUTED);
        }
        for (int i = 0; i < plan.entries.size(); ++i) {
            fileModRow(plan.entries, i, warnings.get(plan.entries.get(i).mod.id));
        }
        if (manageMods != null) {
            explainedActionRow(Tr.t("Install Mods"), Tr.t("Install, update or remove mods (.sb3umod) on the app's "
                    + "first page."), Tr.t("Open"), manageMods);
        }
    }

    /** One file mod: its tick, name, version or what keeps it off, i for details, arrows for the order. */
    private void fileModRow(java.util.List<Mods.Entry> entries, int index, java.util.List<String> warnings) {
        final Mods.Entry entry = entries.get(index);
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(3), 0, dp(3));
        row.addView(Ui.toggle(activity, entry.on));
        final TextView name = Ui.text(activity, entry.mod.name(), 13, Ui.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        final LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        nameParams.leftMargin = dp(8);
        row.addView(name, nameParams);
        final boolean warn = entry.on && warnings != null && !warnings.isEmpty();
        final TextView state = Ui.text(activity, warn ? "⚠ " + warnings.get(0)
                : entry.mod.version().isEmpty() ? "" : "v" + entry.mod.version(), 12, warn ? Ui.WARNING : Ui.SECONDARY);
        state.setSingleLine(true);
        state.setEllipsize(android.text.TextUtils.TruncateAt.END);
        state.setMaxWidth(dp(220));
        row.addView(state);
        final TextView about = Ui.chip(activity, "i", false, true,
                v -> ModsPage.showDetails(activity, entry.mod, warnings, null));
        about.setPadding(0, 0, 0, 0);
        final LinearLayout.LayoutParams aboutParams = new LinearLayout.LayoutParams(dp(40), dp(40));
        aboutParams.leftMargin = dp(8);
        row.addView(about, aboutParams);
        for (int dir = -1; dir <= 1; dir += 2) {
            final int to = index + dir;
            final boolean can = to >= 0 && to < entries.size();
            final TextView arrow = Ui.chip(activity, dir < 0 ? "▲" : "▼", false, can, v -> {
                java.util.Collections.swap(entries, index, to);
                Mods.save(settings, entries);
                changed();
            });
            arrow.setPadding(0, 0, 0, 0);
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(40), dp(40));
            params.leftMargin = dp(2);
            row.addView(arrow, params);
        }
        row.setClickable(true);
        row.setOnClickListener(v -> {
            entry.on = !entry.on;
            Mods.save(settings, entries);
            changed();
        });
        if (!entry.on) {
            name.setAlpha(0.6f);
            state.setAlpha(0.6f);
        }
        rows.addView(row, Ui.matchWidth(0));
    }

    /** A restart-only value drawn outside a card (the file mods): counted in the footer once it changes. */
    private static void trackRestart(String title, String value) {
        final String before = START_VALUES.computeIfAbsent(title, k -> value);
        if (!before.equals(value)) PENDING.put(title, before + " → " + value);
        else PENDING.remove(title);
    }

    /** In the game: a value it reads only when it starts, counted in the footer wherever it was changed. */
    void restartValue(String title, String value) {
        if (inGame) trackRestart(title, value);
    }

    /** A heading and a wrapped line of text, for rows the owner fills (Save State). */
    void heading(String title) { group(title); }
    void noteRow(String text, int color) { note(text, color); }

    /** A wrapped line of text between rows (cards do not show their descriptions in this menu). */
    private void note(String text, int color) {
        final TextView view = Ui.text(activity, text, 12, color);
        view.setPadding(0, dp(2), 0, dp(4));
        rows.addView(view, Ui.matchWidth(0));
    }

    /** One line of what the ticked mods add up to, then each problem found, in the warning colour. */
    private void showTextureStatus(java.util.List<TexturePacks.Pack> packs, java.util.Map<String, Integer> overridden,
                                   boolean enabled, String folder) {
        int on = 0, textures = 0, conflicts = 0, empty = 0, notSeen = 0, unreadable = 0, loaded = 0, failed = 0;
        String failedSample = null;
        long bytes = 0;
        boolean scanned = true;
        for (TexturePacks.Pack p : packs) {
            final TexturePacks.Info i = TexturePacks.info(p.name);
            if (i == null) {
                scanned = false;
                continue;
            }
            if (!p.on) continue;
            ++on;
            textures += i.valid - i.duplicates;
            bytes += i.bytes;
            if (i.valid == 0) ++empty;
            if (i.seen == 0 && i.valid > 0) ++notSeen;
            unreadable += i.unreadable;
            final TexturePacks.Used u = used.get(p.name);
            if (u != null) {
                loaded += u.ok;
                failed += u.failed;
                if (failedSample == null) failedSample = u.failedSample;
            }
            final Integer n = overridden.get(p.name);
            if (n != null) conflicts += n;
        }
        final String summary;
        if (!scanned) summary = Tr.t("Checking the mods…");
        else if (!enabled) summary = Tr.t("Off: the game uses its own textures.");
        else if (on == 0) summary = Tr.t("No mod ticked: the game uses its own textures.");
        else summary = String.format(java.util.Locale.ROOT, Tr.t("%d mods on, %d textures, %s"), on,
                    textures - conflicts, megabytes(bytes));
        note(summary, Ui.SECONDARY);
        if (!scanned) return;
        if (enabled && on > 0) {
            if (loaded > 0) {
                note(String.format(java.util.Locale.ROOT, inGame ? Tr.t("✓ In game now: %d textures replaced so far.")
                        : Tr.t("✓ Last time in game: %d textures replaced."), loaded), Ui.SUCCESS);
            } else {
                note(inGame ? Tr.t("In game now: no texture replaced yet (they load when the game shows them).")
                        : Tr.t("Not used in game yet: start the game, and the mods' textures load as they show."),
                        Ui.MUTED);
            }
        }
        for (String zip : TexturePacks.archives()) {
            note("⚠ " + zip + Tr.t(" is still packed: unpack it into its own folder in ") + folder
                    + Tr.t(", then Rescan."), Ui.WARNING);
        }
        if (!enabled) return;
        if (failed > 0) note(String.format(java.util.Locale.ROOT, Tr.t("⚠ %d textures could not be read by the game, "
                + "for example %s: tap i on its mod."), failed, failedSample), Ui.WARNING);
        if (unreadable > 0) note(String.format(java.util.Locale.ROOT, Tr.t("⚠ %d files are neither PNG nor DDS inside "
                + "(often a JPEG renamed): the game skips them."), unreadable), Ui.WARNING);
        if (empty > 0) note(Tr.t("⚠ A ticked mod has no texture the game can use: tap i on it."), Ui.WARNING);
        if (notSeen > 0) note(Tr.t("⚠ A ticked mod matches none of the textures in Dump: it may be for another "
                + "game or version (this one is S3HJ08)."), Ui.WARNING);
        for (TexturePacks.Pack p : packs) {
            if (!p.on) continue;
            final String base = TexturePacks.baseWarning(TexturePacks.info(p.name),
                    p.name.equals(TexturePacks.LOOSE) ? Tr.t("(Loose files)") : p.name);
            if (base != null) note(base, Ui.WARNING);
        }
        if (conflicts > 0) note(String.format(java.util.Locale.ROOT, Tr.t("%d textures are in more than one ticked "
                + "mod: the higher mod's are used."), conflicts), Ui.MUTED);
        final long ram = DeviceProfile.ramMb(activity);
        if (ram > 0 && bytes / 1048576 > ram / 4) {
            note(Tr.t("⚠ The ticked mods are large for this phone's RAM: loading can stutter, or the system can "
                    + "close the game. Untick some, or use a smaller pack."), Ui.WARNING);
        }
    }

    private static String megabytes(long bytes) {
        return bytes >= 1024L * 1048576
                ? String.format(java.util.Locale.ROOT, "%.1f GB", bytes / 1073741824.0)
                : String.format(java.util.Locale.ROOT, "%.0f MB", Math.ceil(bytes / 1048576.0));
    }

    /** One mod: its tick, name, what was found, i for details, and arrows to move it up or down the order. */
    private void packRow(java.util.List<TexturePacks.Pack> packs, int index, boolean enabled,
                         java.util.Map<String, Integer> overridden) {
        final TexturePacks.Pack pack = packs.get(index);
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(3), 0, dp(3));
        row.addView(Ui.toggle(activity, pack.on && enabled));
        final boolean loose = pack.name.equals(TexturePacks.LOOSE);
        final TextView name = Ui.text(activity, loose ? Tr.t("(Loose files)") : pack.name, 13, Ui.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        final LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        nameParams.leftMargin = dp(8);
        row.addView(name, nameParams);
        final TexturePacks.Info info = TexturePacks.info(pack.name);
        final Integer lost = overridden.get(pack.name);
        final String status;
        int color = Ui.SECONDARY;
        if (info == null) {
            status = "…";
        } else if (info.valid == 0) {
            status = info.unreadable > 0 ? Tr.t("⚠ unreadable files") : Tr.t("⚠ no valid names");
            color = Ui.WARNING;
        } else if (pack.on && enabled && used.containsKey(pack.name) && used.get(pack.name).failed > 0) {
            status = String.format(java.util.Locale.ROOT, Tr.t("⚠ %d failed"), used.get(pack.name).failed);
            color = Ui.WARNING;
        } else if (pack.on && enabled && TexturePacks.baseShort(info) != null) {
            status = TexturePacks.baseShort(info);
            color = Ui.WARNING;
        } else if (pack.on && enabled && used.containsKey(pack.name) && used.get(pack.name).ok > 0) {
            status = String.format(java.util.Locale.ROOT, Tr.t("✓ %d in use"), used.get(pack.name).ok);
            color = Ui.SUCCESS;
        } else if (pack.on && enabled && info.seen == 0) {
            status = Tr.t("⚠ not this game?");
            color = Ui.WARNING;
        } else if (pack.on && enabled && lost != null && lost > 0) {
            status = String.format(java.util.Locale.ROOT, Tr.t("%d files, %d covered"), info.valid, lost);
        } else {
            status = String.format(java.util.Locale.ROOT, Tr.t("%d files"), info.valid);
        }
        final TextView files = Ui.text(activity, status, 12, color);
        files.setSingleLine(true);
        row.addView(files);
        final TextView about = Ui.chip(activity, "i", false, info != null, v -> showPackInfo(pack, lost));
        about.setPadding(0, 0, 0, 0);
        final LinearLayout.LayoutParams aboutParams = new LinearLayout.LayoutParams(dp(40), dp(40));
        aboutParams.leftMargin = dp(8);
        row.addView(about, aboutParams);
        for (int dir = -1; dir <= 1; dir += 2) {
            final int to = index + dir;
            final boolean can = enabled && to >= 0 && to < packs.size();
            final TextView arrow = Ui.chip(activity, dir < 0 ? "▲" : "▼", false, can, v -> {
                java.util.Collections.swap(packs, index, to);
                TexturePacks.save(settings, packs);
                changed();
            });
            arrow.setPadding(0, 0, 0, 0);
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(40), dp(40));
            params.leftMargin = dp(2);
            row.addView(arrow, params);
        }
        if (enabled) {
            row.setClickable(true);
            row.setOnClickListener(v -> {
                pack.on = !pack.on;
                TexturePacks.save(settings, packs);
                changed();
            });
        } else {
            name.setAlpha(0.4f);
            files.setAlpha(0.4f);
        }
        rows.addView(row, Ui.matchWidth(0));
    }

    /**
     * The active patch's own textures: a fixed row under the texture mods (the game plays them after every mod, with
     * the patch, whether Use Texture Mods is on or not), with how many of them a mod above covers.
     */
    private void patchTexturesRow(TextureNames.Layer patch, Integer lost) {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(3), 0, dp(3));
        row.addView(Ui.toggle(activity, true));
        final TextView name = Ui.text(activity, Tr.t("Patch textures: ") + patch.label, 13, Ui.TEXT);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        final LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        nameParams.leftMargin = dp(8);
        row.addView(name, nameParams);
        final TexturePacks.Info info = TexturePacks.info(patch.id);
        final TexturePacks.Used u = used.get(patch.id);
        final String status;
        int color = Ui.SECONDARY;
        if (info == null) {
            status = "…";
        } else if (u != null && u.failed > 0) {
            status = String.format(java.util.Locale.ROOT, Tr.t("⚠ %d failed"), u.failed);
            color = Ui.WARNING;
        } else if (u != null && u.ok > 0) {
            status = String.format(java.util.Locale.ROOT, Tr.t("✓ %d in use"), u.ok);
            color = Ui.SUCCESS;
        } else if (lost != null && lost > 0) {
            status = String.format(java.util.Locale.ROOT, Tr.t("%d files, %d covered"), info.valid, lost);
        } else {
            status = String.format(java.util.Locale.ROOT, Tr.t("%d files"), info.valid);
        }
        final TextView files = Ui.text(activity, status, 12, color);
        files.setSingleLine(true);
        row.addView(files);
        final TextView about = Ui.chip(activity, "i", false, info != null, v -> showPatchTexturesInfo(patch, lost));
        about.setPadding(0, 0, 0, 0);
        final LinearLayout.LayoutParams aboutParams = new LinearLayout.LayoutParams(dp(40), dp(40));
        aboutParams.leftMargin = dp(8);
        row.addView(about, aboutParams);
        // Where the arrows of a mod are: room kept so the columns line up.
        final android.view.View gap = new android.view.View(activity);
        row.addView(gap, new LinearLayout.LayoutParams(dp(64), dp(28)));
        rows.addView(row, Ui.matchWidth(0));
    }

    private void showPatchTexturesInfo(TextureNames.Layer patch, Integer lost) {
        final TexturePacks.Info i = TexturePacks.info(patch.id);
        if (i == null) return;
        final Sheet sheet = new Sheet(activity, Tr.t("Patch textures: ") + patch.label, null);
        sheet.paragraph(String.format(java.util.Locale.ROOT, Tr.t("%d textures that come with the patch in use (%s). "
                + "They show while the patch is on, with Use Texture Mods on or off, after every mod: a mod that "
                + "changes the same texture wins."), i.valid, megabytes(i.bytes)));
        final TexturePacks.Used u = used.get(patch.id);
        if (u != null && u.ok > 0) {
            sheet.paragraph(String.format(java.util.Locale.ROOT, inGame ? Tr.t("%d of them are in use in the game now.")
                    : Tr.t("%d of them were used the last time in game."), u.ok));
        }
        if (u != null && u.failed > 0) {
            sheet.warning(String.format(java.util.Locale.ROOT, Tr.t("%d could not be read by the game"), u.failed),
                    Tr.t("The file is damaged or not a real PNG or DDS. For example:") + " " + u.failedSample);
        }
        if (lost != null && lost > 0) {
            sheet.paragraph(String.format(java.util.Locale.ROOT, Tr.t("%d of them are also in your mods, so the "
                    + "mods' are used."), lost));
        }
        sheet.action(Tr.t("Close"), null, false, false, null).show();
    }

    /** What the scan found in one mod, and what each problem means. */
    private void showPackInfo(TexturePacks.Pack pack, Integer lost) {
        final TexturePacks.Info i = TexturePacks.info(pack.name);
        if (i == null) return;
        final boolean loose = pack.name.equals(TexturePacks.LOOSE);
        final Sheet sheet = new Sheet(activity, loose ? Tr.t("(Loose files)") : pack.name, null);
        sheet.paragraph(String.format(java.util.Locale.ROOT, Tr.t("%d textures the game can use (%s), %d of them .dds."),
                i.valid, megabytes(i.bytes), i.dds));
        final TexturePacks.Used u = used.get(pack.name);
        if (u != null && u.ok > 0) {
            sheet.paragraph(String.format(java.util.Locale.ROOT, inGame ? Tr.t("%d of them are in use in the game now.")
                    : Tr.t("%d of them were used the last time in game."), u.ok));
        } else if (pack.on && settings.customTextures()) {
            sheet.paragraph(Tr.t("None used in game yet: a texture loads when the game shows it."));
        } else {
            sheet.paragraph(Tr.t("Not ticked, so the game does not use it."));
        }
        if (u != null && u.failed > 0) {
            sheet.warning(String.format(java.util.Locale.ROOT, Tr.t("%d could not be read by the game"), u.failed),
                    Tr.t("The file is damaged or not a real PNG or DDS. For example:") + " " + u.failedSample);
        }
        if (i.unreadable > 0) {
            sheet.warning(String.format(java.util.Locale.ROOT, Tr.t("%d files are neither PNG nor DDS inside"),
                    i.unreadable), Tr.t("Often a JPEG renamed to .png or .dds. Save it again as PNG. For example:")
                    + " " + i.unreadableSample);
        }
        if (i.renamed > 0) {
            sheet.note(String.format(java.util.Locale.ROOT, Tr.t("%d .dds files are PNG images inside (renamed): "
                    + "they are read as PNG, which is fine."), i.renamed));
        }
        if (i.seen >= 0) {
            sheet.paragraph(String.format(java.util.Locale.ROOT, Tr.t("%d of them were seen in Dump (textures the game "
                    + "has shown on this phone)."), i.seen));
        }
        if (lost != null && lost > 0) {
            sheet.paragraph(String.format(java.util.Locale.ROOT, Tr.t("%d are also in a mod above this one (or in a "
                    + "file mod), so that mod's are used. Move this mod up to use its own."), lost));
        }
        if (i.duplicates > 0) {
            sheet.paragraph(String.format(java.util.Locale.ROOT, Tr.t("%d textures are in this mod twice (a .png and "
                    + "a .dds, or two folders): only one of each is used."), i.duplicates));
        }
        if (i.bad > 0) {
            sheet.warning(String.format(java.util.Locale.ROOT, Tr.t("%d images with names the game cannot match"),
                    i.bad), Tr.t("Names must look like tex1_64x64_1a2b3c4d5e6f7a8b_5.png (Dolphin style, made by "
                    + "Dump Textures). For example:") + " " + i.badSample);
        }
        final TextureBase.Verdict base = TexturePacks.verdict(i);
        if (base != null && base.madeForOther()) {
            sheet.warning(base.onPatch ? Tr.t("Made for the Japanese game") : Tr.t("Made for the Indo patch"),
                    String.format(java.util.Locale.ROOT, base.onPatch
                            ? Tr.t("%d of its textures are ones the patch in use redrew (their names changed), so they "
                                    + "can't show here; %d match this patch. Ask for a version made for the patch, or "
                                    + "play without the patch.")
                            : Tr.t("%d of its textures are an Indo patch's own versions, so they show only with that "
                                    + "patch on (Manage Patches); %d match the Japanese game."),
                            base.otherBase, base.thisBase));
        }
        if (i.valid > 0 && i.seen == 0) {
            sheet.warning(Tr.t("Not seen in this game"), Tr.t("None of its names are in Dump. Maybe it is made for "
                    + "another game or version (this one is Wii NTSC-J S3HJ08), or Dump only has a few textures yet."));
        }
        if (i.dds > 0) {
            sheet.note(Tr.t("On a GPU without BC textures (most Mali) the .dds files are unpacked while loading: "
                    + "they work, with more loading time."));
        }
        sheet.action(Tr.t("Close"), null, false, false, null).show();
    }

    /** Tools for pack makers and testers: texture dump and the texture key report. */
    private void showTextureTools() {
        final String folder = folderName("Textures");
        restart(null);
        toggleRow(Tr.t("Dump Textures"), settings.customTextures()
                        ? Tr.t("Saves each texture the game uses to ") + folder + Tr.t("/dump, named the way its "
                                + "replacement must be: edit one and put it in ") + folder + Tr.t(". Slows loading and fills "
                                + "storage: turn it off when done.")
                        : Tr.t("Turn Use Texture Mods on to choose."),
                settings.dumpTextures(), settings.customTextures(), on -> settings.setDumpTextures(on));
        final boolean dumping = settings.customTextures() && settings.dumpTextures();
        restart(null);
        toggleRow(Tr.t("Session Folders"), dumping
                        ? Tr.t("Each start of the game dumps into its own folder, ") + folder + Tr.t("/Dump/Session_<date>: "
                                + "it holds only what that session showed (one hero in Free Battle, for example).")
                        : Tr.t("Turn Dump Textures on to choose."),
                settings.dumpSessions(), dumping, on -> settings.setDumpSessions(on));
        toggleRow(Tr.t("Texture Creator Mode"), settings.customTextures()
                        ? Tr.t("While playing, a ticked mod is reloaded a moment after one of its files changes "
                                + "(looked at every 2 s): save a PNG and see it in the game. Turn it off when done.")
                        : Tr.t("Turn Use Texture Mods on to choose."),
                settings.textureCreator(), settings.customTextures(), on -> {
                    settings.setTextureCreator(on);
                    if (inGame) TextureTools.setWatch(on);
                });
        restart(null);
        toggleRow(Tr.t("Report Texture Keys"), Tr.t("Lists the name of every texture the game uses in the log (only "
                        + "the names, no pictures), so testers can check that texture packs match the game."),
                settings.textureKeyReport(), on -> settings.setTextureKeyReport(on));
    }

    private static String driverAbout() {
        return Tr.t("System is the phone's own driver. A driver you install (a Turnip .zip "
                + "made for Dolphin or Yuzu, for Snapdragon / Adreno) can be faster or fix broken graphics. "
                + "Mali drivers (malisx2) run on the Vulkan renderer, which starts by itself for them. "
                + "If it fails or the game closes while starting, it goes back to System by itself.");
    }

    /**
     * Custom Driver on the start screen: Graphics' GPU driver rows in a window of their own, the same as in the game's
     * menu. A phone no driver can be installed on (not arm64) gets their explanation alone.
     */
    static void driverSheet(Activity activity) {
        final Sheet sheet = new Sheet(activity, Tr.t("Custom Driver"), null);
        if (GpuDrivers.supported()) {
            final LinearLayout rows = new LinearLayout(activity);
            rows.setOrientation(LinearLayout.VERTICAL);
            new SettingsMenu(activity, rows, false, null).show(DRIVERS);
            sheet.view(rows);
        } else {
            sheet.paragraph(driverAbout());
        }
        sheet.action(Tr.t("OK"), null, true, false, null).show();
    }

    /** Player-installed Vulkan drivers (GpuDrivers): choose one, install a .zip, remove one. */
    private void showGpuDrivers() {
        if (!GpuDrivers.supported()) return;
        final java.util.List<GpuDrivers.Driver> drivers = GpuDrivers.installed(activity);
        final String[] options = new String[drivers.size() + 1];
        options[0] = Tr.t("System");
        int selected = 0;
        for (int i = 0; i < drivers.size(); ++i) {
            options[i + 1] = drivers.get(i).label();
            if (drivers.get(i).id.equals(settings.gpuDriver())) selected = i + 1;
        }
        final String before = settings.gpuDriver();
        final String beforeName = options[selected];
        restart(null);
        choiceRow(Tr.t("GPU Driver"), driverAbout(),
                options, selected, true, which -> askOtherGpu(which == 0 ? null : drivers.get(which - 1), () -> {
                    settings.setGpuDriver(which == 0 ? "" : drivers.get(which - 1).id);
                    confirmRestart(Tr.t("GPU Driver"), options[which], beforeName,
                            () -> settings.setGpuDriver(before));
                }), false);
        // 1.2 has no launcher settings: installing and removing live here too, used from the next start.
        explainedActionRow(Tr.t("Install GPU Driver"), Tr.t("Choose a driver .zip (it has a meta.json inside), for example "
                        + "from Download."),
                Tr.t("Install"), this::installGpuDriver);
        for (GpuDrivers.Driver driver : drivers) {
            final String about = (driver.description.isEmpty() ? "" : driver.description + " ")
                    + (driver.author.isEmpty() ? "" : Tr.t("By ") + driver.author + ".");
            explainedActionRow(driver.label(), about.trim().isEmpty() ? null : about.trim(), Tr.t("Remove"), () -> {
                if (driver.id.equals(settings.gpuDriver())) settings.setGpuDriver("");
                GpuDrivers.remove(activity, driver);
            });
        }
    }

    /** Drivers chosen although they are made for another GPU: not asked about again until the app is closed. */
    private static final java.util.Set<String> KEPT_DRIVERS = new java.util.HashSet<>();

    /**
     * Before `choose`: a package made for another GPU than this phone's (DriverKind) is asked about. Turnip chosen on a
     * PowerVR closed the game at every start.
     */
    private void askOtherGpu(GpuDrivers.Driver driver, Runnable choose) {
        final String kind = driver == null || KEPT_DRIVERS.contains(driver.id) ? null
                : DriverKind.other(driver.name, driver.library, settings.gpuName());
        if (kind == null) {
            choose.run();
            return;
        }
        new Sheet(activity, driver.label(), null)
                .paragraph(Tr.t("This driver is for {kind} GPUs. Your phone has {gpu}.").replace("{kind}", kind)
                        .replace("{gpu}", settings.gpuName()))
                .action(Tr.t("Cancel"), null, true, false, null)
                .action(Tr.t("Keep It"), null, false, false, () -> {
                    KEPT_DRIVERS.add(driver.id);
                    choose.run();
                })
                .show();
    }

    private void installGpuDriver() {
        if (!AppFiles.hasFileAccess(activity)) {
            askFileAccess(() -> android.widget.Toast.makeText(activity, Tr.t("Allow file access to choose a "
                    + "driver .zip."), android.widget.Toast.LENGTH_LONG).show());
            return;
        }
        FileBrowser.showFiles(activity, FileBrowser.downloads(), Tr.t("Choose a GPU driver"),
                Tr.t("A driver .zip with a meta.json inside (Turnip for Adreno)."),
                f -> f.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".zip"),
                Tr.t("No folders or .zip files here."), file -> {
                    try {
                        final GpuDrivers.Driver driver = GpuDrivers.install(activity, file);
                        android.widget.Toast.makeText(activity, Tr.t("Installed ") + driver.label()
                                + Tr.t(". Choose it under GPU Driver."), android.widget.Toast.LENGTH_LONG).show();
                    } catch (java.io.IOException e) {
                        new Sheet(activity, Tr.t("Not a driver"), e.getMessage())
                                .action(Tr.t("OK"), null, true, false, null).show();
                    }
                    changed();
                });
    }

    private void showPerformance() {
        Recommended.row(activity, this, settings);
        group(Tr.t("FPS & Speed"));
        fpsLimitRow();
        toggleRow(Tr.t("Cutscene 60 FPS"), Tr.t("Draws the game's 3D cutscenes at up to 60 FPS, at the same speed. "
                + "The game itself draws them at 30: on the Wii those close-ups (detailed faces, more lights and "
                + "characters) were too heavy for 60. The voices stay in time. Only while the FPS Limit is off; "
                + "movies stay at 30. From the next start of the game."),
                settings.cutscene60(), settings.fpsLimit() >= 60, on -> settings.setCutscene60(on));
        final String[] speeds = new String[AppSettings.GAME_SPEEDS.length];
        for (int i = 0; i < speeds.length; ++i) {
            speeds[i] = i == 0 ? Tr.t("Normal") : AppSettings.GAME_SPEEDS[i] + "%";
        }
        choiceRow(Tr.t("Game Speed"), Tr.t("Runs battles and menus faster than normal. Cutscenes keep their speed and "
                + "the music plays as usual. The phone has to hold the frame rate: on a slow one, high speeds look "
                + "jumpy."),
                speeds, settings.gameSpeedIndex(), true, which -> settings.setGameSpeedIndex(which));
        group(Tr.t("Stability"));
        toggleRow(Tr.t("Dynamic Resolution"), Tr.t("Lowers the 3D resolution while the GPU holds the game back "
                        + "(never below 240 lines) and raises it again when there is room. 3D Resolution stays the "
                        + "highest it goes."),
                settings.dynamicResolution(),
                on -> raise(Recommended.KEY_DYNAMIC, () -> settings.setDynamicResolution(on)));
        toggleRow(Tr.t("V-Sync"), Tr.t("Frames go out in step with the display: smoother motion."), settings.vsync(),
                on -> settings.setVSync(on));
        final boolean thermal = AppSettings.thermalSupported(activity);
        toggleRow(Tr.t("Heat Control"), thermal
                        ? Tr.t("When the phone warms up, draws at 30 fps (the game itself keeps full speed) for at "
                        + "least a minute, and lowers the resolution if the GPU is the one working hard. Back to "
                        + "normal once it cools down.")
                        : Tr.t("Not available: needs Android 12 or newer with a thermal sensor report."),
                settings.thermalControl(), thermal, on -> settings.setThermalControl(on));
        final boolean sustained = AppSettings.sustainedSupported(activity);
        toggleRow(Tr.t("Sustained Performance"), sustained
                        ? Tr.t("Keeps the CPU and GPU at speeds the phone can hold for hours: a little slower at the "
                        + "start, but no sudden drop once it gets hot in a long session. The game no longer asks for "
                        + "the fastest cores.")
                        : Tr.t("Not available: this phone does not offer it."),
                settings.sustainedPerformance(), sustained, on -> settings.setSustainedPerformance(on));
        group(Tr.t("On-Screen Info"));
        overlayRows();
        advancedGroup("performance", () -> {
            choiceRow(Tr.t("Frameskip (Skip Drawing)"), Tr.t("Draws only one frame in 2, 3, 4 or 5, while the game "
                    + "keeps its full speed. For a phone whose GPU cannot keep up: fewer pictures instead of a "
                    + "slower game, as in Dolphin. Movies are never skipped and cutscenes keep at least 30 pictures "
                    + "a second. Off: every frame is drawn."),
                    new String[] {Tr.t("Off"), "1", "2", "3", "4"}, settings.renderFrameskip(), true,
                    which -> settings.setRenderFrameskip(which));
            restart(null);
            toggleRow(Tr.t("GX Thread (Graphics on Another Core)"), Tr.t("Runs the graphics work on its own CPU core, "
                            + "so busy battles run faster on slower phones."),
                    settings.gxThread(), true, on -> {
                        raise(Recommended.KEY_GX_THREAD, () -> settings.setGxThread(on));
                        confirmRestart(Tr.t("GX Thread"), on ? "on" : "off", on ? "off" : "on",
                                () -> settings.setGxThread(!on));
                    }, false);
        });
    }

    /** FPS Limit (1.0.8) in place of the 30 FPS Lock: the game's own frame pacing (sMain's max fps) at these rates. */
    private void fpsLimitRow() {
        final String[] limits = new String[AppSettings.FPS_LIMITS.length];
        int limitIndex = 0;
        for (int i = 0; i < limits.length; ++i) {
            limits[i] = AppSettings.FPS_LIMITS[i] == 60 ? Tr.t("Off") : String.valueOf(AppSettings.FPS_LIMITS[i]);
            if (AppSettings.FPS_LIMITS[i] == settings.fpsLimit()) limitIndex = i;
        }
        choiceRow(Tr.t("FPS Limit"), Tr.t("At most this many frames a second; the game keeps its speed. Fewer frames "
                + "mean less work and heat, and the game itself spaces them evenly. 50, 45 and 40 are smoother than "
                + "30, but a 60 Hz screen cannot show them perfectly even (40 is even on a 90 or 120 Hz screen). 20 "
                + "and 15 are for the weakest phones. Off: up to 60."),
                limits, limitIndex, true,
                which -> raise(Recommended.KEY_FPS_LIMIT, () -> settings.setFpsLimit(AppSettings.FPS_LIMITS[which])));
    }

    private void reduceEffectsRow() {
        toggleRow(Tr.t("Reduce Effects (Experimental)"), Tr.t("Skips glow and spark effects, such as the flashes of "
                        + "special attacks, so slow GPUs keep up in busy battles. Some effects disappear.")
                        + (settings.powerVr() ? " " + Tr.t("On this PowerVR GPU it also removes effects that flicker "
                                + "orange or blue for a moment.") : ""),
                settings.reduceEffects(), on -> settings.setReduceEffects(on));
    }

    /** Preset settings the shown preset ignores: the overlay, and keys no row sets any more. */
    private static final java.util.Set<String> PRESET_IGNORED = new java.util.HashSet<>(java.util.Arrays.asList(
            "show_fps", "overlay_items", "frame_graph", "fps_lock_30", "frameskip"));

    /**
     * The preset shown: the one applied while every setting it made still has its value, else Custom (a row the
     * player changed since). Presets hold nothing since 1.0.8 (research_1208/settings).
     */
    private int shownPreset() {
        final int level = settings.lowEndLevel();
        if (level == AppSettings.PRESET_CUSTOM) return level;
        final java.util.Map<String, ?> now = settings.all();
        for (java.util.Map.Entry<String, Object> e : DeviceProfile.lowEndValues(settings.gpuName(), level).entrySet()) {
            if (PRESET_IGNORED.contains(e.getKey())) continue;
            // The camera joined the low presets in 1.1.0: one never touched is at its default, though nothing is stored.
            final Object want = e.getValue(),
                    have = e.getKey().equals("camera_distance") ? (Object) settings.cameraDistance() : now.get(e.getKey());
            final boolean same = want instanceof Float && have instanceof Float
                    ? Math.abs((Float) want - (Float) have) < 0.01f
                    : want.equals(have);
            if (!same) return AppSettings.PRESET_CUSTOM;
        }
        return level;
    }

    /** The ★ in the preset list: any PowerVR Lightest, a low-end phone Light, a 1.5x GPU High, else Balanced. */
    private int recommendedPreset() {
        final String gpu = settings.gpuName();
        if (DeviceProfile.powerVr(gpu)) return AppSettings.PRESET_EXTREME_LOW;
        if (DeviceProfile.lowEnd(activity, settings)) return AppSettings.PRESET_LOW;
        if (DeviceProfile.scaleFor(gpu) >= 1.5f) return AppSettings.PRESET_MEDIUM;
        return AppSettings.PRESET_MEDIUM - 1;
    }

    /**
     * Graphics Preset (DeviceProfile.lowEndValues) on any phone; a low or mid-low one has one from its first start
     * (DeviceProfile.applyOnce). Custom puts back the settings from before the presets.
     */
    private void presetRow() {
        final String gpu = settings.gpuName();
        final String[] names = {Tr.t("Custom"), Tr.t("Lightest"), Tr.t("Light"), Tr.t("Balanced"), Tr.t("High"),
            Tr.t("Ultra")};
        final int star = recommendedPreset();
        final String[] options = names.clone();
        options[star] = options[star] + " ★";
        final StringBuilder about = new StringBuilder(Tr.t("Graphics in one tap, every one at full game speed. ★ suits "
                + "this phone. Change any setting afterwards: the preset then shows Custom."));
        final String[] notes = {null, Tr.t("FPS Limit 30, fewer effects, default camera"), Tr.t("FPS Limit 30, "
                + "Dynamic Resolution, default camera"),
            Tr.t("FSR Light"), Tr.t("FSR Light"), Tr.t("FSR Full, HD Textures")};
        for (int level = AppSettings.PRESET_EXTREME_LOW; level <= AppSettings.PRESET_HIGH; ++level) {
            final java.util.Map<String, Object> v = DeviceProfile.lowEndValues(gpu, level);
            final int lines = (Integer) v.get("display_lines");
            about.append("\n• ").append(names[level]).append(": ")
                    .append(lines == 0 ? Tr.t("screen resolution") : lines + "p").append(", ")
                    .append(Tr.t("3D")).append(' ')
                    .append(AppSettings.resolutionLabel((Float) v.get("resolution_scale"))).append(", ")
                    .append(notes[level]);
        }
        about.append("\n").append(Tr.t("Custom: your own settings; the ones from before a preset come back."));
        final int shown = shownPreset();
        choiceRow(Tr.t("Graphics Preset"), about.toString(), options, shown, true, which -> {
                    if (which == shown) return;
                    settings.undoLowEnd();  // a switch between presets keeps the backup from before any
                    if (which > AppSettings.PRESET_CUSTOM) {
                        settings.applyLowEnd(DeviceProfile.lowEndValues(gpu, which), which);
                    }
                    changed();
                });
    }

    /** While a preset's settings were changed by hand (shown as Custom), those from before the preset can come back. */
    private void presetRestoreRow() {
        if (!settings.lowEndApplied() || shownPreset() != AppSettings.PRESET_CUSTOM) return;
        explainedActionRow(Tr.t("Settings Before the Preset"), Tr.t("Puts back the settings you had before choosing a "
                + "preset."), Tr.t("Restore"), () -> settings.undoLowEnd());
    }

    /** Save Data: at the top of Saves & System since 1.0.8 (GameActivity.systemRows). */
    void saveDataRows() { showSaveData(); }

    private void showSaveData() {
        final boolean has = SaveData.hasSave(activity);
        valueRow(Tr.t("Back Up Save"), has
                        ? android.text.format.DateFormat.getMediumDateFormat(activity)
                                        .format(new java.util.Date(SaveData.lastSaved(activity)))
                                + " " + android.text.format.DateFormat.getTimeFormat(activity)
                                        .format(new java.util.Date(SaveData.lastSaved(activity)))
                        : Tr.t("No save yet"),
                Tr.t("Back Up"), has, this::backUp);
        actionRow(Tr.t("Import Save"), Tr.t("Replaces this phone's save with a .zip made by Back Up. A running "
                        + "game is closed without saving."),
                Tr.t("Import"), this::importSave);
        final java.io.File last = SaveData.latestBackup(activity);
        valueRow(Tr.t("Undo Last Import"), last == null ? Tr.t("Nothing to undo")
                        : android.text.format.DateFormat.getMediumDateFormat(activity)
                                        .format(new java.util.Date(last.lastModified()))
                                + " " + android.text.format.DateFormat.getTimeFormat(activity)
                                        .format(new java.util.Date(last.lastModified())),
                Tr.t("Undo"), last != null, this::confirmUndoImport);
        actionRow(Tr.t("Start New Save"), Tr.t("The game starts again from the beginning, as on a new Wii. Your save "
                        + "is backed up first: Undo Last Import brings it back."),
                Tr.t("Start Over"), () -> {
                    if (!SaveData.hasSave(activity)) {
                        android.widget.Toast.makeText(activity, Tr.t("There is no save yet."),
                                android.widget.Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new Sheet(activity, Tr.t("Start a new save?"), Tr.t("Every general, level, weapon and unlock goes back "
                            + "to the start. Your save is backed up first, and Undo Last Import brings it back. A "
                            + "running game is closed without saving."))
                            .action(Tr.t("Start Over"), null, true, false,
                                    () -> ((GameActivity) activity).toLauncher(LauncherActivity.ACTION_NEW_SAVE, null))
                            .action(Tr.t("Cancel"), null, false, false, null)
                            .show();
                });
    }

    /**
     * A save import from the game: the game's process must end before its save is replaced, so the
     * start screen does it (LauncherActivity ACTION_IMPORT_SAVE) and the game opens again afterwards.
     */
    private void importFromGame(java.io.File file) {
        ((GameActivity) activity).toLauncher(LauncherActivity.ACTION_IMPORT_SAVE, file == null ? null : file.getPath());
    }

    private void backUp() {
        if (!AppFiles.hasFileAccess(activity)) {
            askFileAccess(() -> SaveData.startExport(activity));
            return;
        }
        final java.io.File saves = SaveData.savesDir();
        FileBrowser.showFolder(activity, saves != null ? saves : FileBrowser.downloads(),
                Tr.t("Where to save the backup"),
                Tr.t("Tap Save Here to keep it in ") + AppFiles.HOME + Tr.t("/Saves, or open another folder first."),
                folder -> SaveData.exportToFolder(activity, folder, this::changed));
    }

    private void importSave() {
        if (!AppFiles.hasFileAccess(activity)) {
            askFileAccess(() -> SaveData.startImport(activity));
            return;
        }
        FileBrowser.showFiles(activity, SaveData.importStart(), Tr.t("Choose your save backup"),
                Tr.t("The sb3utage-save-….zip made by Back Up, or a data.bin copied from a Wii or Dolphin. "
                        + "The save on this phone is replaced (and kept for Undo Last Import)."),
                SaveData::isSaveFile, Tr.t("No folders, .zip or .bin files here."),
                this::importFromGame);
    }

    private void confirmUndoImport() {
        new Sheet(activity, Tr.t("Undo the last import?"), Tr.t("The save from before that import comes back. A "
                + "running game is closed without saving."))
                .action(Tr.t("Undo"), null, true, false, () -> importFromGame(null))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    /** Without "All files access" the folders cannot be listed: allow it, or use the phone's own picker. */
    private void askFileAccess(Runnable systemPicker) {
        new Sheet(activity, Tr.t("Allow file access"), Tr.t("To list the folders on this phone."))
                .step("1", Tr.t("Open Settings"), AppFiles.fileAccessStep())
                .step("2", Tr.t("Come back"), Tr.t("Then tap the button again."))
                .action(Tr.t("Open Settings"), null, true, false, () -> {
                    if (android.os.Build.VERSION.SDK_INT < 30) {
                        AppFiles.requestLegacyFileAccess(activity);
                        return;
                    }
                    try {
                        activity.startActivity(new android.content.Intent(
                                android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                android.net.Uri.parse("package:" + activity.getPackageName())));
                    } catch (android.content.ActivityNotFoundException e) {
                        systemPicker.run();
                    }
                })
                .action(Tr.t("Use System Picker"), Tr.t("The phone's own file picker, without the permission"), false,
                        false, systemPicker)
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    /** Only opened in a build with cheats (BuildConfig.CHEATS); applied at once in the game. */
    private void showCheats() {
        final TextView warning = Ui.text(activity, Tr.t("Cheats change your save: back it up first (Saves & System). "
                + "Off in co-op."),
                12, Sheet.WARNING_TEXT);
        warning.setPadding(0, dp(2), 0, dp(4));
        rows.addView(warning, Ui.matchWidth(0));

        final int money = settings.cheatMoney();
        final String amount = String.format(java.util.Locale.ROOT, "%,d", settings.cheatMoneyAmount());
        choiceRow(Tr.t("Money"), Tr.t("Infinite keeps the money at the amount below, whatever you buy. Once sets it "
                        + "to that amount one time (Set Now), then it goes down as you spend it."),
                new String[] {Tr.t("Off"), Tr.t("Infinite"), Tr.t("Once")}, money, true,
                which -> settings.setCheatMoney(which));
        valueRow(Tr.t("Money Amount"), amount,
                money != AppSettings.MONEY_OFF ? Tr.t("Change") : null, this::askMoneyAmount);
        if (money == AppSettings.MONEY_ONCE) {
            actionRow(Tr.t("Set Money Now"), inGame
                            ? Tr.t("With your save loaded, tap Set Now: the money becomes ") + amount + "."
                            : Tr.t("Load your save in the game first, then tap Set Now and go back "
                                    + "to the game: the money becomes ") + amount + ".",
                    Tr.t("Set Now"), () -> {
                        settings.bumpCheatMoneySeq();
                        android.widget.Toast.makeText(activity, inGame ? Tr.t("Money set.")
                                        : Tr.t("Money is set when you go back to the game."),
                                android.widget.Toast.LENGTH_SHORT).show();
                    });
        }
        toggleRow(Tr.t("Infinite HP"), Tr.t("Your character loses no HP in battle (player 1)."),
                settings.cheatInfiniteHp(), on -> settings.setCheatInfiniteHp(on));
        toggleRow(Tr.t("Infinite Basara"), Tr.t("Your BASARA gauge fills up as soon as it grows; a BASARA art still "
                        + "empties it."),
                settings.cheatInfiniteBasara(), on -> settings.setCheatInfiniteBasara(on));
        toggleRow(Tr.t("Infinite Sengoku Boost"), Tr.t("The ring around your portrait fills up as soon as it "
                        + "grows; a Sengoku Boost still runs its course and empties it."),
                settings.cheatInfiniteBoost(), on -> settings.setCheatInfiniteBoost(on));
        toggleRow(Tr.t("Unlock All"), Tr.t("Opens every general, extra costume, Japan game destination and the "
                        + "whole gallery. What the game saves stays open after you turn this off."),
                settings.cheatUnlockAll(), on -> settings.setCheatUnlockAll(on));
        moreCheatRows();
        geckoRows();
    }

    private void extraToggle(int which, String title, String about) {
        toggleRow(title, about, settings.extraCheat(which) != 0, on -> settings.setExtraCheat(which, on ? 1 : 0));
    }

    /** More Cheats (runtime cheats_extra.cpp): in place of the community Gecko codes that change the game's code. */
    private void moreCheatRows() {
        group(Tr.t("More Cheats"));
        note(Tr.t("In place of the Gecko codes that change the game's code, which cannot run in this port."), Ui.MUTED);
        extraToggle(AppSettings.XC_HP_P2, Tr.t("Infinite HP for Player 2"),
                Tr.t("Player 2 loses no HP in battle either (two-player mode)."));
        extraToggle(AppSettings.XC_KOBAN, Tr.t("Koban MAX"), Tr.t("The koban count jumps to 99,999 as soon as you pick one up."));
        extraToggle(AppSettings.XC_COMBO, Tr.t("Combo MAX"), Tr.t("The combo count jumps to 99,999 on a hit."));
        choiceRow(Tr.t("Kokudaka from Kills"), Tr.t("Multiplies the kokudaka you earn from enemies. Or straight to "
                + "the most, 99,999."),
                new String[] {Tr.t("Off"), "x2", "x5", "x10", Tr.t("MAX")}, settings.extraCheat(AppSettings.XC_KOKUDAKA),
                true, which -> settings.setExtraCheat(AppSettings.XC_KOKUDAKA, which));
        extraToggle(AppSettings.XC_KILLS, Tr.t("Kill Count MAX (Experimental)"),
                Tr.t("Your kill count jumps to 9,999 on a kill."));
        extraToggle(AppSettings.XC_BOOST_NEVER_ENDS, Tr.t("Boost / Drive Never Ends (Experimental)"),
                Tr.t("A Sengoku Boost or Sengoku Drive keeps running once it starts."));
        extraToggle(AppSettings.XC_GAUGE_KEPT, Tr.t("Boost / Drive Gauge Kept (Experimental)"),
                Tr.t("Using a Sengoku Boost or Sengoku Drive does not empty its gauge."));
        extraToggle(AppSettings.XC_DRIVE_STOCKS, Tr.t("Sengoku Drive Stocks MAX (Experimental)"),
                Tr.t("The Sengoku Drive gauge fills all three stocks as soon as it passes one."));
        group(Tr.t("Player (Experimental)"));
        extraToggle(AppSettings.XC_ATTACK, Tr.t("Attack 9999"), Tr.t("Your character's attack in battle."));
        extraToggle(AppSettings.XC_DEFENSE, Tr.t("Defense 9999"), Tr.t("Your character's defense in battle."));
        extraToggle(AppSettings.XC_HIGH_JUMP, Tr.t("High Jump"), Tr.t("Jump power 50: much higher jumps."));
        extraToggle(AppSettings.XC_BIG, Tr.t("Big Character"), Tr.t("Your character drawn about 1.6 times as big."));
        extraToggle(AppSettings.XC_FAST_DASH, Tr.t("Fast Dash"), Tr.t("Your character runs faster."));
        extraToggle(AppSettings.XC_HATENA, Tr.t("99 Hatena Boxes"), Tr.t("99 hatena boxes and samurai statues in battle."));
        group(Tr.t("Save Data Cheats"));
        extraToggle(AppSettings.XC_LOTTERY, Tr.t("Lottery: 999 Draws"), Tr.t("Keeps 999 BASARA lottery draws left."));
        actionRow(Tr.t("Max All Levels"), Tr.t("With your save loaded: every general to level 200 and EXP MAX. The save "
                        + "keeps it."), Tr.t("Apply"), () -> bumpExtra(AppSettings.XC_MAX_LEVELS));
        actionRow(Tr.t("Max All Weapons"), Tr.t("Every weapon owned, level MAX, 6 gear slots, resource bonuses MAX. "
                + "Load your save first; the save keeps it."), Tr.t("Apply"),
                () -> bumpExtra(AppSettings.XC_MAX_WEAPONS));
        note(Tr.t("Not possible yet: shop items and rebuying, lottery always Daikichi, local resource limits, Basara "
                + "difficulty, no hit. Each needs the game's own code changed."), Ui.MUTED);
    }

    /** Max All Levels / Weapons: only from the game's menu, where the game takes the new number (cheats_extra.cpp). */
    private void bumpExtra(int which) {
        if (!inGame) {
            android.widget.Toast.makeText(activity, Tr.t("Use this in the game, with your save loaded: Back › Settings › "
                    + "Cheats."), android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        settings.setExtraCheat(which, settings.extraCheat(which) + 1);
        android.widget.Toast.makeText(activity, Tr.t("Done: applied to your save in a moment. It stays once the game "
                + "saves."), android.widget.Toast.LENGTH_LONG).show();
    }

    /** Gecko Codes (GeckoCodes, runtime/src/gecko.cpp): the switch, each code with what it can do, Add and Remove. */
    private void geckoRows() {
        group(Tr.t("Gecko Codes (Experimental)"));
        final boolean on = settings.cheatGecko();
        toggleRow(Tr.t("Gecko Codes"), Tr.t("Wii cheat codes for S3HJ08, as Dolphin runs them. Only codes that change "
                        + "the game's data work: codes that change the game's code (04 lines into it, C2 ASM) can't run "
                        + "in this port."),
                on, v -> settings.setCheatGecko(v));
        final java.util.List<GeckoCodes.Code> codes = GeckoCodes.parseIni(settings.geckoIni());
        GeckoCodes.checkAll(codes);
        if (inGame) {
            try {
                GeckoCodes.applyStates(codes, GameActivity.nativeGeckoStates());
            } catch (UnsatisfiedLinkError ignored) {
                // a libmain without Gecko codes: the check here stands
            }
        }
        for (GeckoCodes.Code code : codes) {
            toggleRow(code.name.isEmpty() ? Tr.t("(no name)") : code.name, geckoState(code), code.enabled,
                    on && code.state == 'R', v -> {
                        code.enabled = v;
                        settings.setGeckoIni(GeckoCodes.toIni(codes));
                    });
        }
        explainedActionRow(Tr.t("Add Codes"), Tr.t("Paste a code list. Each code's name on a line, then its lines "
                + "(XXXXXXXX YYYYYYYY). A Dolphin S3HJ08.ini works too."), Tr.t("Paste"), this::pasteGecko);
        final boolean files = AppFiles.hasFileAccess(activity);
        valueRow(Tr.t("Import File"), files ? Tr.t("A Dolphin S3HJ08.ini, a .txt code list or a .gct file.")
                        : Tr.t("Needs \"All files access\" for this app."),
                null, Tr.t("Choose"), files, this::importGecko);
        if (!codes.isEmpty()) {
            actionRow(Tr.t("Remove Codes"), null, Tr.t("Remove"), () -> removeGecko(codes));
        }
    }

    private static String geckoState(GeckoCodes.Code code) {
        String state;
        switch (code.state) {
            case 'R': state = Tr.t("Changes the game's data: can run here."); break;
            case 'A': state = Tr.t("Can't run in this port: ") + code.detail; break;
            case 'O': state = Tr.t("Turned off while running: ") + code.detail; break;
            default: state = Tr.t("Invalid: ") + code.detail; break;
        }
        return code.notes.isEmpty() ? state : code.notes.get(0).trim() + "\n" + state;
    }

    private void pasteGecko() {
        final android.widget.EditText input = new android.widget.EditText(activity);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setSingleLine(false);
        input.setMinLines(4);
        input.setMaxLines(8);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setTypeface(android.graphics.Typeface.MONOSPACE);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(Ui.SECONDARY);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        input.setHint("$Name\n04XXXXXX YYYYYYYY");
        new Sheet(activity, Tr.t("Add Gecko Codes"), Tr.t("Codes for S3HJ08 (Sengoku Basara 3 Utage, Japan). "
                + "Long-press the box to paste."))
                .view(input)
                .action(Tr.t("Add"), null, true, false,
                        () -> addGecko(GeckoCodes.parseText(input.getText().toString(), Tr.t("Code"))))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
        input.requestFocus();
    }

    private void importGecko() {
        FileBrowser.showFiles(activity, FileBrowser.downloads(), Tr.t("Choose a Gecko code file"),
                Tr.t("A Dolphin S3HJ08.ini, a .txt code list or a .gct file."), file -> {
                    final String name = file.getName().toLowerCase(java.util.Locale.ROOT);
                    return name.endsWith(".ini") || name.endsWith(".txt") || name.endsWith(".gct");
                }, Tr.t("No folders, .ini, .txt or .gct files here."), this::importGeckoFile);
    }

    private void importGeckoFile(java.io.File file) {
        final byte[] bytes;
        try {
            if (file.length() > 1 << 20) throw new java.io.IOException("larger than 1 MiB");
            bytes = java.nio.file.Files.readAllBytes(file.toPath());
        } catch (java.io.IOException e) {
            android.widget.Toast.makeText(activity, Tr.t("Could not read that file."), android.widget.Toast.LENGTH_LONG)
                    .show();
            return;
        }
        final String name = file.getName();
        final String base = name.lastIndexOf('.') > 0 ? name.substring(0, name.lastIndexOf('.')) : name;
        addGecko(name.toLowerCase(java.util.Locale.ROOT).endsWith(".gct") ? GeckoCodes.parseGct(bytes, base)
                : GeckoCodes.parseText(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), base));
    }

    private void addGecko(java.util.List<GeckoCodes.Code> added) {
        if (added.isEmpty()) {
            android.widget.Toast.makeText(activity, Tr.t("No Gecko codes found there."),
                    android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        GeckoCodes.checkAll(added);
        int ready = 0;
        for (GeckoCodes.Code code : added) {
            if (code.state == 'R') ++ready;
        }
        final java.util.List<GeckoCodes.Code> codes = GeckoCodes.parseIni(settings.geckoIni());
        GeckoCodes.addAll(codes, added);
        settings.setGeckoIni(GeckoCodes.toIni(codes));
        android.widget.Toast.makeText(activity, String.format(java.util.Locale.ROOT,
                Tr.t("%d codes added; %d of them can run here."), added.size(), ready),
                android.widget.Toast.LENGTH_LONG).show();
        changed();
    }

    private void removeGecko(java.util.List<GeckoCodes.Code> codes) {
        final Sheet sheet = new Sheet(activity, Tr.t("Remove Codes"), Tr.t("Tap a code to remove it."));
        for (GeckoCodes.Code code : codes) {
            sheet.action(code.name.isEmpty() ? Tr.t("(no name)") : code.name,
                    code.lines.size() + Tr.t(" lines"), false, false, () -> {
                        codes.remove(code);
                        settings.setGeckoIni(GeckoCodes.toIni(codes));
                        changed();
                    });
        }
        sheet.action(Tr.t("Remove All"), Tr.t("Every code in the list."), false, true, () -> {
            settings.setGeckoIni("");
            changed();
        });
        sheet.action(Tr.t("Cancel"), null, false, false, null);
        sheet.show();
    }

    private void askMoneyAmount() {
        final android.widget.EditText input = new android.widget.EditText(activity);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(settings.cheatMoneyAmount()));
        input.setSelectAllOnFocus(true);
        input.setTextColor(Color.WHITE);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        input.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(7)});
        final Runnable save = () -> {
            try {
                settings.setCheatMoneyAmount(Integer.parseInt(input.getText().toString().trim()));
            } catch (NumberFormatException ignored) {
                return;  // empty: keep the old amount
            }
            changed();
        };
        final Sheet sheet = new Sheet(activity, Tr.t("Money Amount"), Tr.t("0 to 9,999,999."))
                .view(input)
                .action(Tr.t("Save"), null, true, false, save)
                .action(Tr.t("Cancel"), null, false, false, null);
        // The keyboard can cover the Save button on a landscape phone: its Done key saves too.
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            save.run();
            sheet.dismiss();
            return true;
        });
        sheet.show();
        input.requestFocus();
    }

    private void showControls() {
        group(Tr.t("Touch Controls"));
        toggleRow(Tr.t("Touch Controls"), Tr.t("The on-screen Classic Controller."), settings.touchControls(),
                on -> settings.setTouchControls(on));
        toggleRow(Tr.t("Hide with a Gamepad"), Tr.t("The touch controls go away while a gamepad is in use. Touch the screen to "
                        + "bring them back. Not while Gamepad Plays Player 2 is on."),
                settings.touchHide(), settings.touchControls() && !settings.touchPlusPad(), on -> settings.setTouchHide(on));
        // 0%: invisible but still working (for streaming the screen); the gear stays faint.
        final String[] opacities = {"0%", "20%", "40%", "60%", "80%", "100%"};
        final int opacity = Math.max(0, Math.min(5, Math.round(settings.touchOpacity() * 5f)));
        sliderRow(Tr.t("Opacity"), opacities, opacity,
                settings.touchControls(), which -> settings.setTouchOpacity(which / 5f));
        touchLayoutRow();
        touchSkinRow();
        choiceRow(Tr.t("Button Symbols"), Tr.t("How the touch buttons look. Default shows what each button does; "
                        + "PlayStation 3 shows ○ × △ □ and L1-R2, Xbox shows A B X Y and LB-RT, each in its own colours."),
                new String[] {Tr.t("Default"), "PlayStation 3", "Xbox"}, settings.touchSymbols(), settings.touchControls(),
                which -> settings.setTouchSymbols(which));
        toggleRow(Tr.t("Button Names"), Tr.t("Writes on each touch button what it does. The first battles show it by themselves "
                        + "for a few seconds."),
                settings.touchNames(), settings.touchControls(), on -> settings.setTouchNames(on));
        toggleRow(Tr.t("Swap ○ and ×"), Tr.t("The touch × becomes OK in the menus and BASARA in battle, and ○ "
                        + "becomes Back and Jump, as PlayStation players confirm with ×. Gamepads: Gamepad Buttons."),
                settings.touchSwapCircleCross(), settings.touchControls(), on -> settings.setTouchSwapCircleCross(on));
        toggleRow(Tr.t("Fixed Left Stick"), Tr.t("On: the stick moves only when touched where it is drawn. "
                        + "Off: a thumb anywhere on the empty left side grabs it."),
                settings.fixedStick(), on -> settings.setFixedStick(on));
        group(Tr.t("Camera"));
        cameraDistanceRow();
        topCameraRows();
        toggleRow(Tr.t("Drag to Turn Camera"), Tr.t("Drag on the empty right side of the screen to turn the camera. The right stick is hidden while this is on."),
                settings.touchCamera(), on -> settings.setTouchCamera(on));
        // How short a drag already turns the camera; the game turns it at one speed (TouchControlsView.camAxis).
        final String[] sensitivities = {"60%", "100%", "160%", "250%"};
        sliderRow(Tr.t("Drag Camera Sensitivity"), sensitivities, settings.touchCameraSensitivity(),
                settings.touchCamera(), which -> settings.setTouchCameraSensitivity(which));
        toggleRow(Tr.t("Invert Camera"), Tr.t("On: the scene follows the finger (drag right, the view turns left), and the "
                        + "right touch stick is reversed both ways. Off: the game's own directions."),
                settings.invertCamera(), on -> settings.setInvertCamera(on));
        toggleRow(Tr.t("Lock Target (Experimental)"), Tr.t("Adds a LOCK button beside the right stick (R3 on a "
                + "gamepad). It turns the camera toward an enemy general or named officer, never a plain soldier or "
                + "your own side."),
                settings.lockTarget(), on -> settings.setLockTarget(on));
        group(Tr.t("Gamepad"));
        actionRow(Tr.t("Gamepad Buttons"), GamepadButtons.summary(settings), Tr.t("Change"),
                () -> new GamepadButtons(activity, settings, this::changed).show());
        actionRow(Tr.t("Keyboard Keys"), KeyboardButtons.summary(settings), Tr.t("Change"),
                () -> new KeyboardButtons(activity, settings, this::changed).show());
        toggleRow(Tr.t("Gamepad Plays Player 2"), Tr.t("The touch controls and a keyboard play player 1, a gamepad "
                + "plays player 2, for the game's two-player mode. Its split screen is heavier: an FPS Limit of 30 "
                + "helps. Off: they all play player 1."),
                settings.touchPlusPad(), on -> settings.setTouchPlusPad(on));
        restart(null);
        toggleRow(Tr.t("All Secret Arts in Battle"), Tr.t("On from the start. The game's own characters carry every "
                        + "Secret Art they have learned into battle, as the extra characters do. Hold L1 and press R2 for "
                        + "the next one; the touch button and the D-pad option work too. The battle display shows only "
                        + "the ones already learned. In Tag Mode, the one who is fighting switches. It works for every "
                        + "character with two or three Secret Arts. Tadakatsu switches once the form he is in has ended. "
                        + "Off: L1+R2 uses the "
                        + "Secret Art, as in the original game. In co-op, player 1's choice counts on both phones. Takes "
                        + "effect the next time the game starts."),
                settings.ownOugi(), on -> settings.setOwnOugi(on));
        toggleRow(Tr.t("Switch Secret Arts with the D-Pad"), Tr.t("For the new characters, in battle: right or up on the "
                        + "gamepad's D-pad picks the next Secret Art, left or down the one before. The D-pad does not walk "
                        + "then, so move with the stick. Menus keep the D-pad. L1+R2 works either way."),
                settings.dpadSwitch(), on -> settings.setDpadSwitch(on));
        group(Tr.t("Vibration"));
        toggleRow(Tr.t("Buzz on Touch"), Tr.t("A short buzz when a touch button is pressed."), settings.haptics(),
                on -> settings.setHaptics(on));
        choiceRow(Tr.t("Game Rumble"), Tr.t("The game's own rumble (hits, BASARA arts) on a gamepad that can rumble. "
                        + "Gamepad + Phone also buzzes the phone in short pulses, for playing on touch."),
                new String[] {Tr.t("Off"), Tr.t("Gamepad"), Tr.t("Gamepad + Phone")}, settings.rumble(), true,
                which -> settings.setRumble(which));
    }

    /** Touch Control Layout: Edit opens the layout editor (the game's menu), Reset puts back the default. */
    private void touchLayoutRow() {
        final boolean defaultLayout = settings.touchLayout().isEmpty() && settings.touchLayoutPortrait().isEmpty();
        final LinearLayout control = new LinearLayout(activity);
        final TextView edit = Ui.chip(activity, Tr.t("Edit"), false, layoutEditor != null, v -> {
            if (layoutEditor != null) layoutEditor.run();
        });
        control.addView(edit, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        final TextView reset = Ui.chip(activity, Tr.t("Reset"), false, !defaultLayout, v -> {
            settings.setTouchLayout("");
            settings.setTouchLayoutPortrait("");
            changed();
        });
        final LinearLayout.LayoutParams resetParams = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        resetParams.leftMargin = dp(6);
        control.addView(reset, resetParams);
        card(Tr.t("Touch Control Layout"), defaultLayout
                        ? Tr.t("Move and resize the controls while playing: Edit.")
                        : Tr.t("Arranged by you. Edit changes it, Reset puts back the default."),
                control, false, true);
        final int off = TouchLayout.parse(upright() ? settings.touchLayoutPortrait() : settings.touchLayout()).off.size();
        actionRow(Tr.t("Controls Shown"), off == 0 ? Tr.t("Switch off the touch controls you don't use, one by one.")
                        : off == 1 ? Tr.t("1 touch control is off.") : String.format(java.util.Locale.ROOT, Tr.t("%d touch controls are off."), off),
                settings.touchControls() ? Tr.t("Choose") : null, this::chooseShown);
    }

    private boolean upright() {
        return activity.getResources().getConfiguration().orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT;
    }

    /** Every touch control with a switch, for the way the phone is held now: the layout editor has the same, one at a time. */
    private void chooseShown() {
        final boolean tall = upright();
        final LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> Ui.redraw(list, () -> {
            list.removeAllViews();
            final AppSettings now = new AppSettings(activity);
            final String layout = tall ? now.touchLayoutPortrait() : now.touchLayout();
            final java.util.Set<String> off = TouchLayout.parse(layout).off;
            LinearLayout pair = null;  // sideways two beside each other: less to scroll
            for (String key : TouchLayout.KEYS) {
                if (key.equals("rstick") && now.touchCamera() || key.equals("lock") && !now.lockTarget()) continue;  // not there now
                final boolean on = !off.contains(key), extra = TouchControlsView.extra(key);
                final LinearLayout row = new LinearLayout(activity);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), dp(6), dp(12), dp(6));
                row.setMinimumHeight(dp(48));
                row.setBackground(Ui.touchBox(activity, Ui.CARD, 0, Ui.RADIUS_CARD));
                final LinearLayout words = new LinearLayout(activity);
                words.setOrientation(LinearLayout.VERTICAL);
                words.addView(Ui.text(activity, TouchControlsView.nameOf(key), 14, on ? Ui.TEXT : Ui.MUTED));
                final String about = !on && (key.equals("menu") || key.equals("rec") || key.equals("lstick")) ? TouchControlsView.offNote(key)
                        : extra ? Tr.t("Only with extra characters.") : null;
                if (about != null) words.addView(Ui.text(activity, about, 12, on ? Ui.MUTED : Ui.PENDING));
                row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                final View toggle = Ui.toggle(activity, on);
                ((LinearLayout.LayoutParams) toggle.getLayoutParams()).leftMargin = dp(12);
                row.addView(toggle);
                row.setOnClickListener(v -> {
                    setTouchLayout(tall, TouchLayout.with(layout, key, !on));
                    draw[0].run();
                });
                if (tall) {
                    list.addView(row, Ui.matchWidth(dp(6)));
                    continue;
                }
                final LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
                if (pair == null) {
                    pair = new LinearLayout(activity);
                    list.addView(pair, Ui.matchWidth(dp(6)));
                    pair.addView(row, half);
                } else {
                    half.leftMargin = dp(6);
                    pair.addView(row, half);
                    pair = null;
                }
            }
            if (pair != null) pair.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));
        });
        draw[0].run();
        final Sheet sheet = new Sheet(activity, Tr.t("Controls Shown"), tall ? Tr.t("With the phone upright; sideways it has its own list.")
                : Tr.t("With the phone sideways; upright it has its own list."))
                .view(list)
                .action(Tr.t("Done"), null, true, false, null);
        sheet.actionStay(Tr.t("Show All"), false, button -> {
            final AppSettings now = new AppSettings(activity);
            final TouchLayout all = TouchLayout.parse(tall ? now.touchLayoutPortrait() : now.touchLayout());
            all.off.clear();
            setTouchLayout(tall, all.text());
            draw[0].run();
        });
        sheet.show();
    }

    private void setTouchLayout(boolean tall, String layout) {
        if (tall) settings.setTouchLayoutPortrait(layout);
        else settings.setTouchLayout(layout);
        changed();  // the game's controls follow at once
    }

    /** Button Skin: the built-in icons or a skin folder (TouchSkins); choosing, importing and sharing is TouchSkinSheet's. */
    private void touchSkinRow() {
        final String folder = folderName("TouchSkins");
        final boolean files = AppFiles.hasFileAccess(activity);
        final String current = settings.touchSkin();
        final boolean found = !current.isEmpty() && files && TouchSkins.names().contains(current);
        valueRow(Tr.t("Button Skin"), files
                        ? Tr.t("Choose, import or share pictures for the touch buttons and sticks. They are kept in ") + folder
                                + Tr.t(" (how: README.txt there). Applies at once.")
                        : Tr.t("Needs \"All files access\" for this app, to read ") + folder + ".",
                found ? current : Tr.t("Default"), Tr.t("Open"), files, () -> TouchSkinSheet.show(activity, this::changed, () -> {
                    if (layoutEditor != null) {
                        layoutEditor.run();
                    } else {
                        new Sheet(activity, Tr.t("Make or edit your own…"), Tr.t("While playing: Back > Layout, tap a "
                                + "control, Change image.")).action(Tr.t("OK"), null, true, false, null).show();
                    }
                }));
        final TouchSkinFile.Layout before = settings.touchLayoutBackup();
        if (before != null) {
            actionRow(Tr.t("Previous Layout"), Tr.t("The layout from before you used a shared one. Once more puts that one back."),
                    Tr.t("Bring Back"), () -> {
                        settings.swapTouchLayout(before);
                        changed();
                    });
        }
    }

    /** RAM under 4.5 GB, or a render scale below 1x: HD Textures costs a lot and shows little. */
    private boolean weakPhone() {
        final android.app.ActivityManager am = activity.getSystemService(android.app.ActivityManager.class);
        final android.app.ActivityManager.MemoryInfo info = new android.app.ActivityManager.MemoryInfo();
        if (am != null) am.getMemoryInfo(info);
        final float scale = settings.resolutionScale();
        return (info.totalMem > 0 && info.totalMem < (4500L << 20)) || (scale > 0f && scale < 1f);
    }

    private static String folderName(String sub) {
        return AppFiles.HOME + "/" + sub;
    }

    private void confirmClearHdCache() {
        // In the game it goes through the start screen, which ends the game first: say so, as Reset and Clear does.
        new Sheet(activity, Tr.t("Clear HD Texture Cache?"), inGame
                ? Tr.t("The game closes first (progress since your last save is lost). The sharper textures are made "
                        + "again while you play.")
                : Tr.t("The sharper textures are made again while you play."))
                .action(Tr.t("Clear"), null, true, true, () -> {
                    if (inGame && activity instanceof GameActivity) {
                        // In use while the game runs: the start screen ends it first (ACTION_RESET).
                        ((GameActivity) activity).toLauncher(LauncherActivity.ACTION_RESET, "01000");
                        return;
                    }
                    final java.io.File dir = AppFiles.hdCacheDir();
                    if (dir != null) hdCacheWork(dir, true);
                    changed();
                })
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    // --- rows ------------------------------------------------------------------------------------
    // Dear ImGui rows, as hikki's DefJam menu: the name on the left in capitals, the control on the
    // right (a stepper, a checkbox, a slider or a button). The lines about each setting are not shown
    // in the game: the menu stays short and calm.

    interface Toggle { void set(boolean on); }
    interface Choice { void pick(int which); }

    /** The next row is only read at start: its name gets a "⟳ Restart" tag (restartName). */
    private boolean pendingRestart;

    /** Marks the next row as applying at the next start (`text` is not shown any more). */
    void restart(String text) {
        pendingRestart = true;
    }

    /** A heading over a group of cards in one section. */
    private void group(String title) {
        final TextView caption = Ui.caption(activity, title);
        caption.setPadding(dp(4), rows.getChildCount() > 0 ? dp(14) : dp(2), 0, dp(6));
        rows.addView(caption);
    }

    /**
     * The row's name. A setting read only at start (in the game) carries a "⟳ Restart" tag; once it
     * differs from the value the game started with, the row turns amber and the footer counts it
     * (pendingRestarts) until it is set back or the game restarts.
     */
    private View restartName(String title, String about, boolean restartOnly, LinearLayout row) {
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout line = new LinearLayout(activity);
        line.setGravity(Gravity.CENTER_VERTICAL);
        final TextView name = Ui.text(activity, title, 14, Ui.TEXT);
        name.setTypeface(Ui.MEDIUM);
        line.addView(name, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0f));
        if (restartOnly) {
            final TextView tag = Ui.text(activity, Tr.t("⟳ Restart"), 10, Ui.PENDING);
            tag.setSingleLine(true);
            tag.setBackground(Ui.box(activity, Ui.PENDING_BG, 0, Ui.RADIUS_PILL));
            tag.setPadding(dp(7), dp(1), dp(7), dp(1));
            final LinearLayout.LayoutParams tagParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tagParams.leftMargin = dp(8);
            line.addView(tag, tagParams);
        }
        box.addView(line);
        if (about != null && !about.isEmpty()) {
            // Two lines at most (1.0.8), whole sentences: a longer text gets an ⓘ beside the name that shows all of it.
            box.addView(new Ui.Brief(activity, about, 12, Ui.SECONDARY), Ui.matchWidth(dp(2)));
            if (about.length() > 90 || about.indexOf('\n') >= 0) {
                final TextView info = Ui.chip(activity, "ⓘ", false, true, v ->
                        new Sheet(activity, title, null).paragraph(about)
                                .action(Tr.t("OK"), null, true, false, null).show());
                info.setPadding(0, 0, 0, 0);
                info.setMinWidth(0);
                info.setMinHeight(0);
                final LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(dp(26), dp(22));
                infoParams.leftMargin = dp(6);
                line.addView(info, infoParams);
            }
        }
        if (restartOnly && rowValue != null) {
            final String before = START_VALUES.computeIfAbsent(title, k -> rowValue);
            if (!before.equals(rowValue)) {
                PENDING.put(title, before + " → " + rowValue);
                row.setBackground(Ui.box(activity, Ui.PENDING_BG, Ui.PENDING, Ui.RADIUS_CARD));
            } else {
                PENDING.remove(title);
            }
        }
        return box;
    }

    /** Values of the restart-only rows when this game started (the process lives as long as the game). */
    private static final java.util.Map<String, String> START_VALUES = new java.util.HashMap<>();
    private static final java.util.Map<String, String> PENDING = new java.util.LinkedHashMap<>();

    /** Restart-only settings changed since the game started: name → "before → now". */
    static java.util.Map<String, String> pendingRestarts() {
        return java.util.Collections.unmodifiableMap(PENDING);
    }

    /** The value the next card shows, for the restart tracking (null: not tracked). */
    private String rowValue;

    /** A setting's card: the name and its description, and `control` on the right (or under it, full width, when `underneath`). */
    LinearLayout card(String title, String about, View control, boolean underneath, boolean enabled) {
        // In the game in portrait (Screen Orientation) the window is narrow: a stepper or slider goes under
        // the name, full width, so its value and the name's description are not cut short.
        final android.view.ViewGroup.LayoutParams ownSize = control == null ? null : control.getLayoutParams();
        final boolean stacked = !underneath && control != null && (inGame || section == DRIVERS) && (ownSize == null || ownSize.width <= 0)
                && activity.getResources().getConfiguration().orientation
                        == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        if (stacked) underneath = true;
        final LinearLayout row = new LinearLayout(activity);
        row.setOrientation(underneath ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        row.setGravity(underneath ? Gravity.START : Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setMinimumHeight(dp(56));
        row.setBackground(Ui.box(activity, Ui.CARD, 0, Ui.RADIUS_CARD));
        final View name = restartName(title, about, pendingRestart && inGame, row);
        pendingRestart = false;
        rowValue = null;
        if (underneath) {
            row.addView(name, Ui.matchWidth(0));
            if (control != null) {
                final LinearLayout.LayoutParams params = Ui.matchWidth(dp(8));
                if (stacked) params.height = dp(control instanceof Ui.Slider ? 48 : 36);
                row.addView(control, params);
            }
        } else {
            row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (control != null) {
                final android.view.ViewGroup.LayoutParams own = control.getLayoutParams();
                final boolean fixed = own != null && own.width > 0;  // the switch keeps its size
                final LinearLayout.LayoutParams params = fixed
                        ? new LinearLayout.LayoutParams(own.width, own.height)
                        : new LinearLayout.LayoutParams(0, dp(control instanceof Ui.Slider ? 48 : 36), 1.1f);
                params.leftMargin = dp(16);
                row.addView(control, params);
            }
        }
        if (!enabled) row.setAlpha(0.45f);
        final LinearLayout.LayoutParams cardParams = Ui.matchWidth(0);
        cardParams.bottomMargin = dp(8);
        rows.addView(row, cardParams);
        return row;
    }

    /** The whole row toggles; the checkbox on the right shows it. */
    void toggleRow(String title, String about, boolean on, Toggle toggle) {
        toggleRow(title, about, on, true, toggle);
    }

    /** Disabled: dimmed, unticked, and does nothing when tapped (the phone cannot do it). */
    void toggleRow(String title, String about, boolean on, boolean enabled, Toggle toggle) {
        toggleRow(title, about, on, enabled, toggle, true);
    }

    private void toggleRow(String title, String about, boolean on, boolean enabled, Toggle toggle, boolean redraw) {
        on = on && enabled;
        rowValue = on ? Tr.t("On") : Tr.t("Off");
        final LinearLayout row = card(title, about, Ui.toggle(activity, on), false, enabled);
        if (!enabled) return;
        final boolean was = on;
        row.setBackground(Ui.touchBox(activity, Ui.CARD, 0, Ui.RADIUS_CARD));
        row.setClickable(true);
        row.setOnClickListener(v -> {
            toggle.set(!was);
            if (redraw) changed();
        });
    }

    /** A stepper: the value in a rounded frame between ‹ and › buttons that step through the options. */
    void choiceRow(String title, String about, String[] options, int selected, boolean enabled, Choice choice) {
        choiceRow(title, about, options, selected, enabled, choice, true);
    }

    /** `redraw` false: `choice` saves and redraws by itself (it may ask first). */
    private void choiceRow(String title, String about, String[] options, int selected, boolean enabled,
                           Choice choice, boolean redraw) {
        final LinearLayout control = new LinearLayout(activity);
        control.setGravity(Gravity.CENTER_VERTICAL);
        final TextView value = Ui.text(activity, options[Math.max(0, Math.min(selected, options.length - 1))],
                13, Ui.TEXT);
        value.setTypeface(Ui.MEDIUM);
        value.setGravity(Gravity.CENTER);
        value.setSingleLine(true);
        value.setEllipsize(android.text.TextUtils.TruncateAt.END);
        value.setPadding(dp(6), 0, dp(6), 0);
        value.setBackground(Ui.box(activity, Ui.RAISED, 0, Ui.RADIUS_CONTROL));
        for (int dir = -1; dir <= 1; dir += 2) {
            final int step = dir;
            final TextView arrow = Ui.chip(activity, dir < 0 ? "‹" : "›", false, enabled, v -> {
                final int next = ((selected + step) % options.length + options.length) % options.length;
                if (next == selected) return;
                choice.pick(next);
                if (redraw) changed();
            });
            arrow.setPadding(0, 0, 0, dp(2));
            arrow.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18);
            arrow.setMinWidth(0);
            arrow.setMinHeight(0);
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(36),
                    LinearLayout.LayoutParams.MATCH_PARENT);
            if (dir > 0) {
                params.leftMargin = dp(6);
            } else {
                params.rightMargin = dp(6);
            }
            if (dir > 0) control.addView(value, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
            control.addView(arrow, params);
        }
        rowValue = options[Math.max(0, Math.min(selected, options.length - 1))];
        card(title, about, control, false, enabled);
    }

    /** A slider over the options: drag anywhere on it, saved when the finger lets go. */
    private void sliderRow(String title, String[] options, int selected, boolean enabled, Choice choice) {
        final Ui.Slider slider = new Ui.Slider(activity, options.length - 1, selected);
        slider.setLabel(options[selected]);
        slider.setEnabled(enabled);
        slider.setListener(new Ui.Slider.Listener() {
            @Override
            public void changed(int step) {
                slider.setLabel(options[step]);
            }

            @Override
            public void released(int step) {
                if (step == selected) return;
                choice.pick(step);
                SettingsMenu.this.changed();
            }
        });
        rowValue = options[selected];
        card(title, null, slider, false, enabled);
    }

    /** Buttons under the name that each turn on or off by themselves; the lit ones are on. */
    private void multiRow(String title, String about, String[] options, boolean[] lit, boolean enabled,
                          Choice flip) {
        final Ui.FlowLayout chips = new Ui.FlowLayout(activity, dp(6));
        for (int i = 0; i < options.length; ++i) {
            final int which = i;
            chips.addView(Ui.chip(activity, (lit[i] ? "✓ " : "") + options[i], lit[i], enabled, v -> {
                flip.pick(which);
                changed();
            }));
        }
        final StringBuilder value = new StringBuilder();
        for (int i = 0; i < options.length; ++i) {
            if (lit[i]) value.append(value.length() > 0 ? ", " : "").append(options[i]);
        }
        rowValue = value.length() > 0 ? value.toString() : Tr.t("Off");
        card(title, about, chips, true, enabled);
    }

    /** A button filling the control's place (dimmed when `label` is null: nothing to do now). */
    void actionRow(String title, String about, String label, Runnable action) {
        valueRow(title, about, null, label, label != null, action);
    }

    /** As explainedActionRow, the button dimmed when `enabled` is false (Recommended for This Phone's ✓). */
    void aboutActionRow(String title, String about, String label, boolean enabled, Runnable action) {
        valueRow(title, about, null, label, enabled, action);
    }

    /** As actionRow, with `about` under the title: what a step needs (the GPU driver's .zip). */
    void explainedActionRow(String title, String about, String label, Runnable action) {
        valueRow(title, about, null, label, true, action);
    }

    /** `value` in a frame (the amount, the version, the cache size), then the button beside it. */
    void valueRow(String title, String value, String label, Runnable action) {
        valueRow(title, value, label, label != null, action);
    }

    /** `enabled` false: the button is shown dimmed with its name, and does nothing. */
    void valueRow(String title, String value, String label, boolean enabled, Runnable action) {
        valueRow(title, null, value, label, enabled, action);
    }

    private void valueRow(String title, String about, String value, String label, boolean enabled, Runnable action) {
        final LinearLayout control = new LinearLayout(activity);
        if (value != null) {
            final TextView frame = Ui.text(activity, value, 13, Ui.SECONDARY);
            frame.setGravity(Gravity.CENTER);
            frame.setSingleLine(true);
            frame.setEllipsize(android.text.TextUtils.TruncateAt.END);
            frame.setPadding(dp(8), 0, dp(8), 0);
            frame.setBackground(Ui.box(activity, Ui.RAISED, 0, Ui.RADIUS_CONTROL));
            control.addView(frame, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        }
        final TextView button = Ui.chip(activity, label == null ? "–" : label,
                false, enabled && label != null, v -> {
                    action.run();
                    changed();
                });
        final LinearLayout.LayoutParams params = value == null
                ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.MATCH_PARENT);
        if (value != null) params.leftMargin = dp(6);
        control.addView(button, params);
        card(title, about, control, false, true);
    }

    /** As valueRow, with several buttons beside the value (a save state slot's Save, Load and ✎). */
    void valueRowButtons(String title, String value, String[] labels, boolean[] enabled, Runnable[] actions) {
        final LinearLayout control = new LinearLayout(activity);
        final TextView frame = Ui.text(activity, value, 13, Ui.SECONDARY);
        frame.setGravity(Gravity.CENTER);
        frame.setSingleLine(true);
        frame.setEllipsize(android.text.TextUtils.TruncateAt.END);
        frame.setPadding(dp(8), 0, dp(8), 0);
        frame.setBackground(Ui.box(activity, Ui.RAISED, 0, Ui.RADIUS_CONTROL));
        control.addView(frame, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        for (int i = 0; i < labels.length; ++i) {
            final Runnable action = actions[i];
            final TextView button = Ui.chip(activity, labels[i], false, enabled[i], v -> {
                action.run();
                changed();
            });
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT);
            params.leftMargin = dp(6);
            control.addView(button, params);
        }
        card(title, null, control, false, true);
    }

    private int dp(int value) {
        return Ui.dp(activity, value);
    }
}
