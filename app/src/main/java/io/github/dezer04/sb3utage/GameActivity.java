package io.github.dezer04.sb3utage;

import android.content.Context;
import android.content.Intent;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.os.Process;
import android.system.Os;
import android.util.Log;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Toast;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLControllerManager;

/**
 * The game: SDL's activity running libmain.so (the translated game, its runtime, SDL and Dawn,
 * linked into one library), with the on-screen remote on top.
 */
public final class GameActivity extends SDLActivity
        implements TouchControlsView.Listener {
    private static final String TAG = "Basara";

    /** Player 1's on-screen remote (runtime/src/android/android_bridge.cpp); shake and tilt stay off. */
    static native void nativeSetTouchState(int buttons, boolean shake, float tilt);
    static native void nativeSetTouchSticks(float leftX, float leftY, float rightX, float rightY);

    /** The Display menu: aspect, render scale (480 lines per 1x), FPS counter (DisplaySettings). */
    static native void nativeApplyDisplaySettings(int aspect, float renderScale, boolean showFps,
            boolean dynamicResolution, int overlayItems, boolean frameGraph, boolean thermalControl,
            int textureFilter);

    /** Settings > Cheats (runtime/src/cheats.cpp); a new onceSeq sets the money once at the next frame. */
    static native void nativeApplyCheats(int money, int amount, int onceSeq, boolean infiniteHp,
            boolean infiniteBasara, boolean unlockAll, boolean infiniteBoost);

    /**
     * Settings > Cheats > Gecko Codes (runtime/src/gecko.cpp): the codes as a Dolphin game INI, run when `on`.
     * Returns each code's state, one "state TAB detail" line per code (GeckoCodes.applyStates).
     */
    static native String nativeSetGeckoCodes(boolean on, String ini);
    /** Settings > Cheats > More Cheats (runtime/src/cheats_extra.cpp), in AppSettings.EXTRA_CHEAT_KEYS order. */
    static native void nativeApplyExtraCheats(int[] values);
    /** The codes' states now: O for a code the game turned off while it ran. */
    static native String nativeGeckoStates();

    /** Settings > Display > Camera Distance (1 = the game's camera). */
    static native void nativeSetCameraDistance(float distance);
    /** Settings > Display > Talk Box with 2 Players. */
    static native void nativeSetHideTalk2p(boolean hidden);
    /** Settings > Controls > Camera > Top-Down Camera: 0 off, 1 low, 2 medium, 3 high (libmain before the sliders). */
    static native void nativeSetTopCamera(int level);
    /** Top-Down Camera's view: degrees above the horizon and metres from the player; 0 is off. */
    static native void nativeSetTopCameraView(int angle, int metres);
    /** Settings > Performance > Game Speed, in percent (100-200). */
    static native void nativeSetGameSpeed(int percent);
    /** Settings > Controls > Rumble (AppSettings.RUMBLE_*). */
    static native void nativeSetRumble(int mode);
    /** The Wii Remote motors the game has on now (bit 0 = the player's). */
    static native int nativeRumbleBits();
    /** Settings > Controls > Two Players (Touch + Gamepad). */
    static native void nativeSetTouchPlusPad(boolean on);
    /** Settings > Controls > Gamepad > Switch 固有奥義 with the D-Pad. */
    static native void nativeSetDpadSwitch(boolean on);
    /** Lock target on or off (R3, the touch LOCK button); returns whether it is now on. */
    static native boolean nativeToggleLockOn();
    static native void nativeSetDisableFog(boolean disabled);
    static native void nativeSetReduceEffects(boolean on);
    /** The system's memory warnings (onTrimMemory): cached textures and idle pipelines go (aurora gfx/memory_guard.cpp). */
    static native void nativeTrimMemory(int level);
    /** Settings > Display > Screen Colours: brightness, contrast, saturation, gamma 0-100 (50 = as drawn), FXAA. */
    static native void nativeSetColorAdjust(int brightness, int contrast, int saturation, int gamma, boolean fxaa);

    /** Settings > Controls > Gamepad Buttons (GamepadButtons): "a=b,b=a,...", "" = the default layout. */
    static native void nativeSetGamepadMap(String map);
    /** A real keyboard's keys, as KeyboardKeys.live writes them. */
    static native void nativeSetKeyboardKeys(String keys);

    /** The in-game settings: upscaler (0 off, 1 FSR Light, 2 FSR Full, 3 SGSR), frameskip (0 off, 1 auto, 2 30 FPS lock). */
    static native void nativeApplyLiveSettings(int upscaler, int frameskip);
    /** Frameskip as Dolphin's (Config.toml render_frameskip): one frame in skip + 1 drawn, from the next frame. */
    static native void nativeSetRenderFrameskip(int skip);
    /** 60 FPS with 2 Players on one device, from the next frame; in a co-op session player 1's choice at its start counts. */
    static native void nativeSetTwoPlayer60(boolean on);
    /** Sustained Performance while playing: the CPU boost lets go (true) or comes back (cpu_boost.cpp). */
    static native void nativeSetSustained(boolean on);
    /** VSync while playing, from the next present. */
    static native void nativeSetVSync(boolean on);

    /** What this phone is called in LAN room lists (netplay). */
    static native void nativeSetDeviceName(String name);

    /** Whether this run is a LAN session, and leaving one (the host keeps the session's save). */
    static native boolean nativeSessionActive();
    static native void nativePrepareToLeave();
    /** Co-op (Wi-Fi), runtime coop_lan.cpp: the lobby the co-op window drives, and the status it shows. */
    static native void nativeCoopHost(int inputDelay);
    static native void nativeCoopBrowse();
    static native void nativeCoopJoin(long roomId);
    static native void nativeCoopJoinAddress(String address);
    /** Co-op over the internet: a room on the relay ("host:port", CoopRelay), and joining one by its code. */
    static native void nativeCoopHostRelay(String relay, int inputDelay, boolean isPublic);
    /** Player 1's internet room: shown in the server's list of public rooms, or only for its code. */
    static native void nativeCoopSetPublic(boolean isPublic);
    /** Player 1: the player in this slot (1 = player 2) out of the room. */
    static native void nativeCoopKick(int slot);
    static native void nativeCoopJoinRelay(String relay, String code);
    static native void nativeCoopStart();
    static native void nativeCoopStop();
    static native String nativeCoopStatus();
    static native boolean nativeCoopTakeRestart();
    /** What this phone plays, as JSON: ready (the game has loaded its files), patch, mods, files; compat, appCode (the relay's). */
    static native String nativeCoopSetup();
    /** The network co-op's sockets use from now on (coopNetwork), 0 = the phone's default. */
    static native void nativeCoopSetNetwork(long handle);
    /** Experimental: PC + Android (runtime NetplayCompat::SetCrossPlay): the next room compares the simulation's version, not the app's. */
    static native void nativeCoopSetCrossPlay(boolean on);
    /** A tap on the game's menus, as fractions of the screen. */
    static native void nativeTap(float x, float y);
    static native void nativePointer(float x, float y, boolean held);
    /** Whether a menu that taps drive is up (the remote is hidden then). */
    static native boolean nativeTapScreen();
    /** Roster characters (mods): which roster touch buttons show (TouchControlsView.ROSTER_SHOW_*), 0 for none. */
    static native int nativeRosterTouch();
    /** What to tell about the extra characters' data, once: bit 0 it was damaged and put right, bit 1 a save was refused. */
    static native int nativeRosterNotice();
    /** Gamepads that came or went since the last call, as PadNews.text reads them (UTF-8), else null. */
    static native byte[] nativePadNews();
    /** {render scale, show FPS, aspect} after the game's own settings window changed them, else null. */
    static native float[] nativeTakeSettings();
    /**
     * The app left the screen (true) or came back (false). Leaving, the game writes a backup Quick Save
     * of the progress so far (deleted again when the app comes back) and pauses; nativeGamePaused says
     * when it has (runtime/src/host_suspend.h).
     */
    static native void nativeSetBackground(boolean background);
    static native boolean nativeGamePaused();
    /** The overlay's battery: many phones deny the power_supply files to apps, so it comes from here. */
    static native void nativeSetBattery(int percent, float tempC);
    /** What the heat guard does now (runtime/src/heat_guard.cpp): 0 nothing, 1 to 3 its stages; 0 in a room. */
    static native int nativeHeatStage();
    static native void nativeSetPower(int plugged, int milliVolt, int current);
    /** The Back menu: pause the game while it is open (true), carry on (false). */
    static native void nativeSetMenuPause(boolean paused);
    /** Save states (experimental): op 1 save, 2 load, slot 1-5; false while another one runs. */
    static native boolean nativeStateRequest(int op, int slot);
    /** "" while one runs, then "saved|slot|size|time", "loaded|slot|scene|time", "fail|slot|why"... once. */
    static native String nativeStateResult();

    /** How long leaving the app waits for the backup save and the pause, before SDL's own pause. */
    private static final long SUSPEND_WAIT_MS = 1500;

    private WifiManager.MulticastLock multicastLock;
    private WifiManager.WifiLock wifiLock;  // held while a co-op session runs (holdWifi)

    private AppSettings settings;
    /**
     * The touch controls, and the "● REC 1:23" badge while the in-app recorder runs (GameRecorder): a tap
     * on it stops the recording, a long press moves it, and the layout editor places it like a control.
     */
    private TouchControlsView touch;
    private final android.os.Handler recTick = new android.os.Handler(android.os.Looper.getMainLooper());
    /** The bars hidden again a moment after they show while the game has the screen (SystemBars.watch). */
    private final android.os.Handler barsHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable rehideBars = () -> {
        if (hasWindowFocus() && !isFinishing()) hideSystemBars();
    };
    private boolean nativeReady;
    private boolean rosterTouch = true;  // nativeRosterTouch is there (polled with the menu check)
    private boolean lockOn;  // lock target is on (onLock)
    private int touchButtons;

    /**
     * Display Resolution: the game draws into a surface of that many lines and the compositor stretches
     * it to the screen for free (ARMSX2's hardware scaler), so the swapchain and every full-screen pass
     * (presentation, snapshot, overlay) cost less GPU time. Nothing when it is at or above the screen.
     */
    /** The Display Resolution in use (0: the screen's own), so a change while playing resizes once. */
    private int appliedLines = -1;

    /**
     * Display Resolution: the surface's own size, below the screen's. Changed while playing, the
     * surface is resized and the renderer makes its swapchain again, as after a rotation.
     */
    private void applyDisplayResolution() {
        if (mSurface == null) return;
        int lines = settings.displayLines();
        final android.util.DisplayMetrics m = new android.util.DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(m);
        final int longSide = Math.max(m.widthPixels, m.heightPixels), shortSide = Math.min(m.widthPixels, m.heightPixels);
        if (shortSide <= 0 || lines >= shortSide * 0.95f) lines = 0;
        // Screen Orientation: a fixed size keeps its shape through a turn, so it follows the screen's.
        final boolean tall = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        if (lines == appliedLines && (lines <= 0 || tall == appliedTall)) return;
        final boolean first = appliedLines < 0;
        appliedLines = lines;
        appliedTall = tall;
        if (lines <= 0) {
            if (!first) mSurface.getHolder().setSizeFromLayout();  // the screen's own size again
            if (!first) Log.i(TAG, "display resolution: the screen's own");
            return;
        }
        final int across = Math.round(longSide * (float) lines / shortSide) & ~1;
        if (tall) mSurface.getHolder().setFixedSize(lines, across);
        else mSurface.getHolder().setFixedSize(across, lines);
        Log.i(TAG, "display resolution: " + (tall ? lines + "x" + across : across + "x" + lines) + " on a "
                + longSide + "x" + shortSide + " screen" + (tall ? " (portrait)" : ""));
    }

    /** The Display Resolution's surface was sized for a portrait screen (applyDisplayResolution). */
    private boolean appliedTall;

    /**
     * Screen Orientation (Settings > Display). Landscape is either way up by the sensor, whether or not
     * auto-rotate is on: SDL would ask for USER_LANDSCAPE, which stays on one side while the player has
     * rotation locked. Portrait is upright (the picture at the top, the controls below); Auto-rotate follows
     * the phone's own setting.
     */
    private void applyOrientation() {
        final AppSettings s = settings;
        final int which = s == null ? AppSettings.ORIENTATION_LANDSCAPE : s.screenOrientation();
        setRequestedOrientation(which == AppSettings.ORIENTATION_PORTRAIT
                ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                : which == AppSettings.ORIENTATION_AUTO ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER
                : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
    }

    /** SDL asks for its hint's orientation (landscape) when the window is made: the setting's instead. */
    @Override
    public void setOrientationBis(int w, int h, boolean resizable, String hint) {
        applyOrientation();
    }

    /** A turn (Auto-rotate, or a new Screen Orientation): the Display Resolution's surface takes the new shape. */
    @Override
    public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        applyDisplayResolution();
        if (pauseMenu != null) {
            pauseMenu.turned(config.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT);
        }
    }

    private static void notePrepareError(StringBuilder errors, String step, Exception e) {
        Log.e(TAG, "could not prepare the game's files (" + step + ")", e);
        errors.append(step).append(": ").append(e).append('\n')
                .append(Log.getStackTraceString(e)).append('\n');
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        CrashReport.installJavaHandler(this);
        CrashReport.testCrashIfAsked();
        Mods.start(this, false);
        settings = new AppSettings(this);
        // Player 1's patch and mods for a co-op session, or the player's own again after it.
        CoopFollow.gameStarts(this, getIntent().getBooleanExtra(LauncherActivity.EXTRA_COOP, false));
        Tr.init(this);  // the in-game menu speaks the launcher's language
        if (quick == null) quick = new QuickState(stateDir());
        quick.recover();  // a Quick Save the last run didn't finish
        // Each step on its own: one failing (a full disk while the runtime files are copied after an
        // update) used to skip Config.toml and the env below, and the game then stopped at once with
        // "No DVD root is configured". The failures go to the run's log folder for tester reports.
        final StringBuilder prepareErrors = new StringBuilder();
        java.io.File runLogs = null;
        try {
            runLogs = AppFiles.newRunLogDir();
        } catch (Exception e) {
            notePrepareError(prepareErrors, "newRunLogDir", e);
        }
        final java.io.File logs = runLogs;
        try {
            AppFiles.touchSkinDir();  // TouchSkins/ and its README.txt, for a player looking in a file manager
        } catch (RuntimeException ignored) {
            // only a help file; the skin setting says what it needs
        }
        try {
            AppFiles.prepareRuntime(this);
        } catch (Exception e) {
            notePrepareError(prepareErrors, "prepareRuntime", e);
        }
        try {
            final String driverOff = GpuDrivers.checkLastStart(this, settings);
            if (driverOff != null) Toast.makeText(this, driverOff, Toast.LENGTH_LONG).show();
            // A lost GPU the launcher has not handled yet: the game was started again from its fatal
            // dialog or from the recent apps while the old process still listed (a Redmi Note 10 Pro
            // started again with Reduce Effects still off after losing the device). This start gets
            // the lower Render Resolution or Reduce Effects, before writeConfig and the renderer read them.
            final String lost = GpuDrivers.checkGpuLost(this, settings);
            if (lost != null) Toast.makeText(this, lost, Toast.LENGTH_LONG).show();
            final String oom = GpuDrivers.checkGpuOom(this, settings);
            if (oom != null) Toast.makeText(this, oom, Toast.LENGTH_LONG).show();
            GpuDrivers.applyToGame(this, settings);
        } catch (Exception e) {
            notePrepareError(prepareErrors, "gpu drivers", e);
        }
        // The mods' layer is made by the launcher before it opens the game; a start that came another way (back from
        // the recent apps after the process was ended) makes a small one here, or starts without mods this once.
        try {
            prepareMods();
        } catch (Exception | Error e) {
            notePrepareError(prepareErrors, "mods", new Exception(e));
        }
        try {
            AppFiles.writeConfig(this, settings);
            CoopSettings.gameStarted(settings);
        } catch (Exception e) {
            notePrepareError(prepareErrors, "writeConfig", e);
        }
        // Saves: back after a new install or Clear data (from SB3Utage/Saves/Auto), and the last
        // session's save copied out, before the game opens its NAND.
        if (SaveData.autoRestore(this)) {
            Toast.makeText(this, Tr.t("Your save was restored from SB3Utage/Saves/Auto."), Toast.LENGTH_LONG).show();
        }
        SaveData.autoBackup(this);
        // PowerVR: some 3D glows flicker orange or blue for a moment in battle there (an OPPO A54); Reduce Effects
        // removes them. Said once, while it is off.
        if (settings.powerVr() && !settings.reduceEffects() && !settings.powerVrFxNoticeShown()) {
            settings.setPowerVrFxNoticeShown();
            Toast.makeText(this, Tr.t("PowerVR GPU: if effects flicker orange or blue for a moment in battle, turn on "
                    + "Reduce Effects in Settings > Performance."), Toast.LENGTH_LONG).show();
        }
        try {
            DevTools.onGameStart(this);  // before the runtime reads env.txt
        } catch (Exception e) {
            notePrepareError(prepareErrors, "DevTools", e);
        }
        if (prepareErrors.length() > 0) {
            // Also in launcher.log: prepare_errors.txt needs the Logs folder, which "All files access" gives.
            ErrorLog.write(this, "Could not prepare the game's files", prepareErrors.toString(), null);
            Toast.makeText(this, Tr.t("Could not prepare the game's files: ") + prepareErrors.toString().split("\n", 2)[0],
                    Toast.LENGTH_LONG).show();
            if (logs != null) {
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(new java.io.File(logs, "prepare_errors.txt"))) {
                    out.write(prepareErrors.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                } catch (Exception ignored) {
                }
            }
        }
        try {
            // Read by runtime/src/platform/host_platform.cpp before anything else starts.
            Os.setenv("WIICOMPILED_RUNTIME_DIR", AppFiles.runtimeDir(this).getAbsolutePath(), true);
            Os.setenv("WIICOMPILED_DATA_DIR", AppFiles.dataDir(this).getAbsolutePath(), true);
            // The launcher's language, for the few texts the game side draws itself (the PC launcher sets the same name).
            Os.setenv("SB3UTAGE_LANG", Tr.resolve(new AppSettings(this).language()) == Tr.INDONESIAN ? "id" : "en", true);
            // The driver's Vulkan pipeline cache outside the runtime folder, which prepareRuntime wipes
            // on every APK update: kept there, each update recompiled ~1300 pipelines in the driver on
            // its first start (about a minute of stutter on an Adreno 710).
            Os.setenv("AURORA_VK_CACHE_DIR", new java.io.File(AppFiles.dataDir(this), "Cache").getAbsolutePath(), true);
            // Read mode: the game file, opened here (the system picker's grant is the app's, not a path
            // the game could open) and kept open while the game runs; the runtime reads it in place.
            final android.net.Uri source = AppFiles.gameSource(this);
            if (source != null) {
                try {
                    gameFile = getContentResolver().openFileDescriptor(source, "r");
                } catch (Exception e) {
                    // The runtime then says the file can't be opened; the reason (a grant taken back...) is here.
                    ErrorLog.write(this, "Could not open the game file", source.toString(), e);
                }
                // Not opened: fd -1, so the game says the file can't be opened rather than that no folder is set.
                Os.setenv("BASARA_DVD_IMAGE", "/proc/self/fd/" + (gameFile != null ? gameFile.getFd() : -1), true);
            }
            // Written by the Vulkan renderer when the GPU stops responding (GpuDrivers.checkGpuLost).
            Os.setenv("AURORA_GPU_LOST_FILE", GpuDrivers.gpuLostFile(this).getAbsolutePath(), true);
            // ...and when it runs out of memory with nothing left to free (GpuDrivers.checkGpuOom).
            Os.setenv("AURORA_GPU_OOM_FILE", GpuDrivers.gpuOomFile(this).getAbsolutePath(), true);
            // ...and when neither Vulkan nor OpenGL ES starts at all (LauncherActivity.onResume says so).
            Os.setenv("AURORA_NO_GPU_FILE", GpuDrivers.noGpuFile(this).getAbsolutePath(), true);
            // Written by the heat guard once this phone has taken its fast cores away while hot (runtime heat_guard.h).
            Os.setenv("BASARA_HEAT_FILE", new java.io.File(getFilesDir(), "heat_guard").getAbsolutePath(), true);
            // Written by the runtime when the game's files can't be read (DamagedFile). One from an earlier run was
            // the launcher's to show before this start.
            //noinspection ResultOfMethodCallIgnored
            DamagedFile.note(this).delete();
            Os.setenv("BASARA_DAMAGED_FILE_NOTE", DamagedFile.note(this).getAbsolutePath(), true);
            // The pipeline crash guard (gfx/pipeline_cache.cpp) tells a crash in the driver's shader
            // compiler from a swipe out of Recents mid-build by this.
            Os.setenv("AURORA_LAST_EXIT_CRASHED", CrashReport.lastGameExitCrashed(this) ? "1" : "0", true);
            // SDL_GameControllerDB's Android mappings (assets/runtime/gamecontrollerdb.txt, copied with the
            // runtime): SDL reads it when it starts its gamepads, so pads it has no built-in entry for (PS3
            // clones, cheap Bluetooth pads) get their buttons and sticks named.
            Os.setenv("SDL_GAMECONTROLLERCONFIG_FILE",
                    new java.io.File(AppFiles.runtimeDir(this), "gamecontrollerdb.txt").getAbsolutePath(), true);
            // SDL's own USB drivers (HIDAPI) off, but the Wii Remote and GameCube adapter ones (wii_remote_input.cpp):
            // a HIDAPI driver that knows a pad's USB ids (Xbox-mode pads, USB-C clip-ons) takes it and SDL then
            // drops the Android device, while without USB permission HIDAPI never opens it either, so the game
            // saw no gamepad (RE4Wii-Android #19/#22, on the same SDL 3.4.4). Android reads those pads itself.
            Os.setenv("SDL_JOYSTICK_HIDAPI", "0", true);
            Os.setenv("SDL_JOYSTICK_HIDAPI_WII", "1", true);
            Os.setenv("SDL_JOYSTICK_HIDAPI_GAMECUBE", "1", true);
            // Disable Fog keys the shaders, so the renderer needs it before the cached ones load
            // (gfx/pipeline_cache.cpp); nativeSetDisableFog only comes once the game runs.
            Os.setenv("AURORA_DISABLE_FOG", settings.disableFog() ? "1" : "0", true);
            // The testers' PGO recorder APK (a version name with "pgogen"): one profile a run into SB3Utage/pgo
            // (pgo_recorder_android.cpp). Set before BASARA_LOG_DIR, which the recorders wait for.
            PgoRecorder.setEnv(this, settings);
            if (logs != null) Os.setenv("BASARA_LOG_DIR", logs.getAbsolutePath(), true);
            // Named in the native crash record (crash/crash_native.txt) with libmain's build id.
            Os.setenv("BASARA_APP_VERSION", BuildConfig.VERSION_NAME, true);
            // Co-op: both phones must run the same build (runtime netplay_compat.cpp), and its sockets use the
            // Wi-Fi when that isn't the phone's default network (coopNetwork).
            Os.setenv("BASARA_APP_VERSION_CODE", String.valueOf(BuildConfig.VERSION_CODE), true);
            Os.setenv("BASARA_NET_HANDLE", String.valueOf(coopNetwork(this)), true);
            // The cross-device check (runtime netplay_replay.h): with env.txt BASARA_REPLAY=1 the game plays the
            // replay this test build carries; its path goes to the game here.
            final java.io.File replay = bundledReplay();
            if (replay != null) Os.setenv("BASARA_REPLAY_BUNDLED", replay.getAbsolutePath(), true);
            // Save states (experimental): the slots' folder, and the patch in use (a state belongs to one).
            Os.setenv("BASARA_STATE_DIR", stateDir().getAbsolutePath(), true);
            Os.setenv("BASARA_STATE_PATCH", statePatch(), true);
            Os.setenv("BASARA_DISC_LANGUAGE", Mods.translatedDisc(this, settings), true);
            // Co-op (Wi-Fi) compares the mods by name between the phones (runtime netplay_compat.cpp).
            Os.setenv("BASARA_MODS", Mods.playedNames(this, settings), true);
            Os.setenv("BASARA_MODS_SET", CoopMods.text(Mods.played(this, settings)), true);
            // HD Textures keeps its own cache folder; without Custom Textures it is the only one indexed.
            // A patch with its own textures (GamePatch.textures) needs the index too, Custom Textures or not.
            final java.io.File patchTextures = GamePatch.textures(settings.activePatch());
            final boolean replacing = settings.customTextures() || patchTextures != null
                    || !Mods.texturePacks(this, settings).isEmpty();
            final java.io.File hdCache = settings.hdTextures() != 0 ? AppFiles.hdCacheDir() : null;
            final java.io.File textures = replacing ? AppFiles.textureDir() : hdCache;
            if (textures != null) Os.setenv("BASARA_TEXTURE_DIR", textures.getAbsolutePath(), true);
            // The patch's textures first, then only the mods ticked in Settings, in their order (TexturePacks).
            if (replacing && textures != null) {
                Os.setenv("BASARA_TEXTURE_PACKS", TexturePacks.gamePacks(this, settings, textures), true);
            }
            // Dumps and Save On-Screen Textures go to Textures/Dump, Custom Textures on or not; Session Folders
            // and Texture Creator Mode (texture_replacement.cpp).
            final java.io.File modFolder = AppFiles.textureDir();
            if (modFolder != null) {
                Os.setenv("AURORA_TEXTURE_DUMP_DIR", new java.io.File(modFolder, "Dump").getAbsolutePath(), true);
            }
            Os.setenv("AURORA_DUMP_SESSION", settings.dumpTextures() && settings.dumpSessions() ? "1" : "0", true);
            Os.setenv("AURORA_TEXTURE_WATCH", settings.customTextures() && settings.textureCreator() ? "1" : "0", true);
            if (hdCache != null) Os.setenv("BASARA_HD_CACHE_DIR", hdCache.getAbsolutePath(), true);
            // Texture Size: replacements over N times their texture are halved as they load (texture_replacement.cpp).
            Os.setenv("AURORA_REPLACEMENT_MAX_SCALE", String.valueOf(settings.textureScale()), true);
            // Sustained Performance: the system holds steady clocks, so the game thread is not pinned to
            // the fastest cores and no ADPF boost is asked for (runtime/src/cpu_boost.cpp). env.txt wins.
            appliedSustained = sustainedMode();
            if (appliedSustained) Os.setenv("BASARA_CPU_BOOST", "0", false);
            if (settings.recordingAudio()) Os.setenv("BASARA_AUDIO_RECORDABLE", "1", false);
            // Performance test builds (a version name with "perf"): the frame log (every 2 s: where each
            // frame's time went, the GX and render threads, the GPU, clocks and temperatures) and the CPU
            // sampler (perf_sampler.cpp, perf-profile.txt) are on, so Send Log carries what a performance
            // analysis needs. env.txt still wins.
            if (BuildConfig.VERSION_NAME.contains("perf")) {
                Os.setenv("BASARA_LOG_FPS", "1", false);
                Os.setenv("BASARA_PERF_SAMPLER", "1", false);
            }
            // The replaced textures kept on the GPU (on a phone, in its RAM): a quarter of the RAM up to 4 GB, 256 MB
            // with 4.5 GB or less (192 MB with HD Textures). Before 1.0.8.1 every phone from 4.6 GB had 4 GB.
            final long ram = DeviceProfile.ramMb(this);
            if (ram > 0) {
                Os.setenv("AURORA_REPLACEMENT_CACHE_MB", String.valueOf(replacementCacheMb(ram, settings.hdTextures() != 0)), false);
            }
            // Upload Memory: Auto leaves the choice to the start-up measurement (vk_webgpu.cpp).
            if (settings.uploadMemory() != 0) {
                Os.setenv("AURORA_VK_CACHED_STAGING", settings.uploadMemory() == 2 ? "1" : "0", false);
            }
            try {
                // For the log's device line: the screen's refresh rate.
                Os.setenv("BASARA_DISPLAY_HZ", String.valueOf(Math.round((android.os.Build.VERSION.SDK_INT >= 30 ? getDisplay()
                        : getWindowManager().getDefaultDisplay()).getRefreshRate())), true);
            } catch (Exception ignored) {
            }
            // For the log's device line: the Android game mode the player or the phone's game booster
            // chose (res/xml/game_mode_config.xml offers Performance and Battery).
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                final android.app.GameManager games = getSystemService(android.app.GameManager.class);
                if (games != null) {
                    final int mode = games.getGameMode();
                    Os.setenv("BASARA_GAME_MODE", mode == 2 ? "performance" : mode == 3 ? "battery"
                            : mode == 4 ? "custom" : mode == 1 ? "standard" : "unsupported", true);
                }
            }
        } catch (Exception e) {
            ErrorLog.write(this, "Could not prepare the game's files", "the game's environment", e);
            Toast.makeText(this, Tr.t("Could not prepare the game's files: ") + e.getMessage(), Toast.LENGTH_LONG).show();
        }
        super.onCreate(savedInstanceState);
        applyOrientation();
        applyDisplayResolution();
        nativeReady = !SDLActivity.mBrokenLibraries;
        if (nativeReady) {
            nativeSetDeviceName(deviceName());
        }
        final android.hardware.input.InputManager inputManager = getSystemService(android.hardware.input.InputManager.class);
        if (inputManager != null) inputManager.registerInputDeviceListener(loosePadListener, null);
        // LAN rooms are found with broadcasts, which many Wi-Fi drivers drop unless an app holds this.
        final WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi != null) {
            multicastLock = wifi.createMulticastLock("basara-lan");
            multicastLock.setReferenceCounted(false);
            multicastLock.acquire();
        }

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // SDL hides the bars again only for its own fullscreen window, which aurora's isn't: a status bar
        // swiped in during play (or left by a phone that ignored hide()) stayed on screen.
        SystemBars.watch(getWindow(), () -> {
            barsHandler.removeCallbacks(rehideBars);
            barsHandler.postDelayed(rehideBars, 2000);
        });
        touch = new TouchControlsView(this);
        touch.setListener(this);
        lookForPads();
        applyControlSettings();
        addContentView(touch, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        coopOverlay = new CoopWindow.Overlay(this);
        coopWish = CoopRules.wish(getIntent().getStringExtra(LauncherActivity.EXTRA_COOP_ROOM));
        getIntent().removeExtra(LauncherActivity.EXTRA_COOP_ROOM);
        if (getIntent().getBooleanExtra(LauncherActivity.EXTRA_COOP, false)) coopHandler.postDelayed(this::openCoop, 4000);
        // The credits over a fresh start (not when Android brings the activity back).
        if (savedInstanceState == null) Credits.showSplash(this, settings.activePatch());
        layoutEditor = new LayoutEditor(this, touch, new LayoutEditor.Host() {
            @Override public AppSettings settings() { return settings; }
            @Override public void onEditorClosed() { resumeFromMenu(); }
            @Override public void onSkinChanged() { touchSkinChanged(); }
        });
    }

    /** The system's file picker came back: a touch skin .zip or a control's picture (TouchSkins). */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // Back Up with "Use System Picker" (no "All files access"): the picker has made an empty .zip, written
        // here. Nothing handled it before, so the player was left with a 0-byte backup. Import's picker stays
        // unhandled: a save must not be replaced while the game runs.
        if (requestCode == SaveData.REQUEST_EXPORT) {
            SaveData.onResult(this, requestCode, resultCode, data, null);
            return;
        }
        if (TouchSkins.onResult(this, requestCode, resultCode, data, this::touchSkinChanged)) return;
        if (ReportSheet.onResult(this, requestCode, resultCode, data)) return;
        TextureImport.onResult(this, requestCode, resultCode, data);
    }

    /** A skin imported or chosen, or a picture changed: the controls draw it and an open menu shows it. */
    private void touchSkinChanged() {
        settings = new AppSettings(this);
        applyControlSettings();  // a shared skin can bring its layout
        touch.setSkin(TouchSkins.dir(settings.touchSkin()), true);  // read again, though its name may be the same
        if (pauseMenu != null) pauseMenu.refresh();
    }

    // --- the in-app recorder ----------------------------------------------------------------------

    /** Record in the menu: starts a recording, or ends the one running. */
    private void toggleRecording() {
        if (GameRecorder.recording()) {
            stopRecording();
            return;
        }
        final String problem = GameRecorder.start(this, settings.recordQuality());
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_LONG).show();
            return;
        }
        recTick.removeCallbacks(tickRecording);
        recTick.post(tickRecording);
    }

    private final Runnable tickRecording = new Runnable() {
        @Override
        public void run() {
            final long ms = GameRecorder.elapsedMs();
            touch.setRecordTime(ms);
            if (ms >= 0) recTick.postDelayed(this, 500);
        }
    };

    /** Ends the recording; the file is finished off the UI thread, then named in a toast. */
    private void stopRecording() {
        if (!GameRecorder.recording()) return;
        recTick.removeCallbacks(tickRecording);
        touch.setRecordTime(-1);
        final Context app = getApplicationContext();
        new Thread(() -> {
            final java.io.File saved = GameRecorder.stop(app);
            runOnUiThread(() -> showSaved(app, saved));
        }, "SB3 recorder stop").start();
    }

    private static void showSaved(Context context, java.io.File saved) {
        Toast.makeText(context, saved != null
                ? Tr.t("Recording saved: ") + saved.getAbsolutePath().replace("/storage/emulated/0/", "")
                : Tr.t("The recording was empty."), Toast.LENGTH_LONG).show();
    }

    /** The touch layout editor, over the paused game (it carries on when the editor closes). */
    private void startLayoutEdit() {
        touch.release();
        menuOpen = true;
        setMenuPause(true);
        layoutEditor.open();
    }

    /** SDL is linked into libmain.so, so that one library is all there is to load. */
    @Override
    protected String[] getLibraries() {
        return new String[] {"main"};
    }

    /** Settings > Textures > Import Mod picks its .zip with the system's picker (TextureImport). */
    // The game's menus take taps and the remote hides while they are up; it comes back a moment
    // after they go, so it doesn't blink while one menu screen hands over to the next.
    private final android.os.Handler menuPoll = new android.os.Handler(android.os.Looper.getMainLooper());
    private long lastTapScreen;
    private long lastBattery = -100000;
    private boolean menuOpen;
    private LayoutEditor layoutEditor;

    private void setMenuPause(boolean paused) {
        if (!nativeReady) return;
        try {
            nativeSetMenuPause(paused);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "menu pause bridge missing from libmain.so", e);
        }
    }

    private void pushBattery() {
        final Intent battery = registerReceiver(null,
                new android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery == null) return;
        final int level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1);
        final int scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100);
        final int temp = battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, -10);
        try {
            nativeSetBattery(level >= 0 && scale > 0 ? level * 100 / scale : -1, temp / 10f);
            final android.os.BatteryManager manager = getSystemService(android.os.BatteryManager.class);
            final int current = manager == null ? Integer.MIN_VALUE
                    : manager.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
            nativeSetPower(battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, -1),
                    battery.getIntExtra(android.os.BatteryManager.EXTRA_VOLTAGE, -1),
                    current == Integer.MIN_VALUE ? 0 : current);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "battery bridge missing from libmain.so", e);
        }
    }

    // Rumble on the phone (Rumble = Controller and Phone): the game turns the Wii Remote motor on and off
    // as often as every frame, so the vibrator gets short pulses while it is on, refreshed before they
    // end, capped at RUMBLE_MAX_MS of one unbroken buzz, and cancelled when the motor stops.
    private static final long RUMBLE_PULSE_MS = 90, RUMBLE_MAX_MS = 1500;
    private final android.os.Handler rumblePoll = new android.os.Handler(android.os.Looper.getMainLooper());
    private android.os.Vibrator vibrator;
    private long rumbleSince, rumbleUntil;
    private final Runnable pollRumble = new Runnable() {
        @Override
        public void run() {
            final long now = android.os.SystemClock.uptimeMillis();
            boolean on = false;
            // Vibration off is the phone's own switch: no buzz from it at all, the game's rumble included (a
            // player turned Vibration off and the phone still shook with Rumble on Controller and Phone).
            if (nativeReady && settings.rumble() == AppSettings.RUMBLE_PHONE) {  // Game Rumble, apart from Buzz on Touch (1.0.8)
                try {
                    on = (nativeRumbleBits() & 1) != 0;
                } catch (UnsatisfiedLinkError e) {
                    return;  // an older libmain.so: no rumble, no more polling
                }
            }
            if (on) {
                if (rumbleSince == 0) rumbleSince = now;
                if (now - rumbleSince < RUMBLE_MAX_MS && now >= rumbleUntil - 20) {
                    if (vibrator == null) vibrator = getSystemService(android.os.Vibrator.class);
                    if (vibrator != null && vibrator.hasVibrator()) {
                        vibrator.vibrate(android.os.VibrationEffect.createOneShot(RUMBLE_PULSE_MS,
                                android.os.VibrationEffect.DEFAULT_AMPLITUDE));
                        rumbleUntil = now + RUMBLE_PULSE_MS;
                    }
                }
            } else {
                stopRumble(now);
            }
            rumblePoll.postDelayed(this, 33);
        }
    };

    private void stopRumble(long now) {
        if (rumbleSince != 0 && vibrator != null && rumbleUntil > now + 30) vibrator.cancel();
        rumbleSince = 0;
        rumbleUntil = 0;
    }

    private final Runnable pollMenu = new Runnable() {
        @Override
        public void run() {
            final long now = android.os.SystemClock.uptimeMillis();
            if (nativeReady) {
                // The game's settings window: keep its choices, the config is rewritten at each start.
                final float[] changed = nativeTakeSettings();
                if (changed != null) {
                    settings.setResolutionScale(changed[0]);
                    settings.setShowFps(changed[1] > 0.5f);
                    if (changed.length > 2) settings.setAspectMode(Math.round(changed[2]));
                    if (changed.length > 3) settings.setSpinningCoins(changed[3] > 0.5f);
                    if (changed.length > 4) settings.setFrameGraph(changed[4] > 0.5f);
                    if (changed.length > 5) settings.setVSync(changed[5] > 0.5f);
                }
            }
            if (nativeReady && now - lastBattery > 10000) {
                lastBattery = now;
                pushBattery();
                holdWifi();
                lookAtHeat();
            }
            if (nativeReady && nativeTapScreen()) {
                lastTapScreen = now;
                touch.setMenuMode(true);
            } else if (now - lastTapScreen > 600) {
                touch.setMenuMode(false);
            }
            if (nativeReady && rosterTouch) {
                try {
                    touch.setRosterFlags(nativeRosterTouch());
                    showRosterNotice(nativeRosterNotice());
                } catch (UnsatisfiedLinkError e) {
                    rosterTouch = false;  // a libmain without roster characters: their buttons never show
                }
            }
            lookAtPads();
            menuPoll.postDelayed(this, 100);
        }
    };

    private boolean padNews = true;  // false: a libmain without nativePadNews

    /** A gamepad came or went: its name and whose it is. While a menu or another sentence is there it waits in the runtime. */
    private void lookAtPads() {
        if (!nativeReady || menuOpen || !hasWindowFocus() || notice.shown()) return;
        if (keyboardToName != null) {
            notice.show(Tr.t("Keyboard: {name}").replace("{name}", keyboardToName), false);
            keyboardToName = null;
            return;
        }
        if (!padNews) return;
        try {
            final byte[] news = nativePadNews();
            final String text = news == null ? "" : PadNews.text(new String(news, java.nio.charset.StandardCharsets.UTF_8));
            if (!text.isEmpty()) notice.show(text, false);
        } catch (UnsatisfiedLinkError e) {
            padNews = false;
        }
    }

    private final HeatNotice heatNotice = new HeatNotice();
    private boolean heatGuard = true;  // false: a libmain without nativeHeatStage

    /** The heat guard has begun to lower the picture: says so (HeatNotice), never over a menu or another sentence. */
    private void lookAtHeat() {
        if (!heatGuard) return;
        try {
            final int stage = nativeSessionActive() ? 0 : nativeHeatStage();
            final float scale = settings.resolutionScale();  // 0: as many lines as the surface has
            final android.util.DisplayMetrics screen = SettingsMenu.screenMetrics(this);
            final float lines = scale > 0 ? 480 * scale : settings.displayLines() > 0 ? settings.displayLines()
                    : Math.min(screen.widthPixels, screen.heightPixels);
            final int lowered = HeatNotice.lowersBoth(stage, settings.fpsLimit(), lines) ? stage : 0;
            if (heatNotice.look(lowered, !menuOpen && hasWindowFocus() && !notice.shown(), android.os.SystemClock.elapsedRealtime())) {
                notice.show(Tr.t("The phone is getting hot: resolution and FPS are lowered for a while."), false);
            }
        } catch (UnsatisfiedLinkError e) {
            heatGuard = false;
        }
    }

    /** What nativeRosterNotice told: said once each time it happens. */
    private void showRosterNotice(int notice) {
        if ((notice & 1) != 0) {
            Toast.makeText(this, Tr.t("The extra characters' data was damaged. A copy was kept, and the last good data is used."),
                    Toast.LENGTH_LONG).show();
        }
        if ((notice & 2) != 0) {
            Toast.makeText(this, Tr.t("The extra characters' data can't be read, so the game can't be saved yet. Close the app "
                    + "and open it again."), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onTap(float x, float y) {
        if (nativeReady) nativeTap(x, y);
    }

    @Override
    public void onPointer(float x, float y, boolean held) {
        if (nativeReady) nativePointer(x, y, held);
    }

    @Override
    public void onRecordTap() {
        stopRecording();
    }

    /** The REC badge was moved while playing: it is kept with the rest of the layout. */
    @Override
    public void onLayoutChanged() {
        if (layoutEditor != null && layoutEditor.isOpen()) return;  // the editor saves its own
        settings.setTouchLayout(touch.landscapeLayout());
        settings.setTouchLayoutPortrait(touch.portraitLayout());
    }

    /** GameSessionService asked for by this activity (on its first resume, while it is on screen). */
    private boolean sessionService;

    /**
     * Co-op: Android's low-latency Wi-Fi mode, which leaves out the radio's power save and puts off background scans.
     * Without it both phones stopped for about 0.28 s some fifteen times in as many minutes (net14, 2026-12-22).
     */
    private void holdWifi() {
        if (wifiLock != null || !nativeReady || !nativeSessionActive()) return;
        final WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wifi == null) return;
        wifiLock = wifi.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "basara-coop");
        wifiLock.setReferenceCounted(false);
        try {
            wifiLock.acquire();
            Log.i(TAG, "co-op: low-latency Wi-Fi " + (wifiLock.isHeld() ? "on" : "refused"));
        } catch (RuntimeException e) {
            Log.w(TAG, "co-op: no low-latency Wi-Fi", e);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!sessionService) {
            sessionService = true;
            GameSessionService.start(this);
        }
        if (nativeReady) {
            nativeSetBackground(false);  // the game carries on where it stopped
            if (menuOpen) setMenuPause(true);  // ...unless its menu is still open
            // Back from the start screen (an update check): read the settings file again, it may
            // have been written from the other process.
            settings = new AppSettings(this);
            applyNativeSettings();
        }
        lookForPads();
        applyControlSettings();
        getWindow().setSustainedPerformanceMode(sustainedMode());
        menuPoll.removeCallbacks(pollMenu);
        menuPoll.post(pollMenu);
        rumblePoll.removeCallbacks(pollRumble);
        rumblePoll.post(pollRumble);
        hideSystemBars();
    }

    /** AURORA_REPLACEMENT_CACHE_MB for a phone with `ramMb` of RAM (aurora texture_replacement.cpp replacement_budget). */
    static long replacementCacheMb(long ramMb, boolean hdTextures) {
        if (ramMb < 4608) return hdTextures ? 192 : 256;
        return Math.min(4096, ramMb / 4);
    }

    /** The system is short of memory: the renderer lets go of what it can rebuild (fix/pvr-memory). */
    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (!nativeReady) return;
        try {
            nativeTrimMemory(level);
        } catch (UnsatisfiedLinkError ignored) {
        }
    }

    @Override
    protected void onPause() {
        // No GameManager.setGameState here: with GAMEPLAY_UNINTERRUPTIBLE (1.0.6-dev4) a Poco X6 held
        // its big cores at lower clocks in battle (CPU 90%+ for the same fps, 51 C instead of 58 C).
        // Leaving the app ends a recording, with its file finished before the game pauses (or the
        // process ends, on Quit).
        if (GameRecorder.recording()) {
            recTick.removeCallbacks(tickRecording);
            touch.setRecordTime(-1);
            showSaved(getApplicationContext(), GameRecorder.stop(this));
        }
        if (nativeReady) {
            // Before SDL's pause stops the game thread: let the game write its backup Quick Save (in
            // case Android ends the app while it is away) and pause itself. Bounded: a save that takes
            // longer is simply not published (the NAND only commits closed files).
            nativeSetBackground(true);
            final long until = android.os.SystemClock.uptimeMillis() + SUSPEND_WAIT_MS;
            while (!nativeGamePaused() && android.os.SystemClock.uptimeMillis() < until) {
                try {
                    Thread.sleep(10);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }
        // The save the game has written so far, copied out of app storage (an uninstall deletes it).
        final android.content.Context app = getApplicationContext();
        new Thread(() -> SaveData.autoBackup(app), "save-copy").start();
        // The PGO recorder APK: the profile so far, in case Android ends the app while it is away.
        if (nativeReady && PgoRecorder.enabled()) new Thread(PgoRecorder::dumpNow, "pgo-dump").start();
        menuPoll.removeCallbacks(pollMenu);
        rumblePoll.removeCallbacks(pollRumble);
        if (vibrator != null) vibrator.cancel();
        rumbleSince = 0;
        rumbleUntil = 0;
        if (touch != null) touch.release();
        notice.hide();
        super.onPause();
    }

    @Override
    protected void onStop() {
        super.onStop();
        MessageJob.gameLeft(this);  // a look for messages that was due during the game
    }

    /** Sustained Performance as the CPU boost has it now (set at start by BASARA_CPU_BOOST). */
    private boolean appliedSustained;
    /** Read mode's game file, open for as long as this process (the game) lives. */
    private static android.os.ParcelFileDescriptor gameFile;

    private boolean sustainedMode() {
        return settings.sustainedPerformance() && AppSettings.sustainedSupported(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            hideSystemBars();
        } else {
            releaseKeys();
            padQuick.reset();
            if (touch != null) touch.release();  // a dialog or the shade took the screen: let go of every button
        }
    }

    @Override
    public void onBackPressed() {
        onMenu();
    }

    /** SDL takes the Back key as keyboard input before onBackPressed: the Back menu gets it first. */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        if (keyboardKey(event)) return true;
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK && selectOfPad(event)) holdForMenu(event);
        return padKey(event) || keyOn(event);
    }

    /** A key that Quick Save and Quick Load leave alone: the menu's, one of our own on L3 and R3, or the game's. */
    private boolean keyOn(android.view.KeyEvent event) {
        if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK && !selectOfPad(event)) {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) {
                onMenu();
            }
            return true;
        }
        final int button = GamepadButtons.standardKey(event.getKeyCode());  // L3 and R3 of a pad with numbered buttons too
        // R3 (the right stick's click): lock target while Lock Target (Experimental) is on, unless
        // the player gave it to a Classic button.
        if (button == android.view.KeyEvent.KEYCODE_BUTTON_THUMBR && settings.lockTarget()
                && !settings.gamepadMapInUse().contains("=rightstick") && !settings.gamepadMapInUse().contains("=joy31")) {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) onLock();
            return true;
        }
        // L3 (the left stick's click; a Classic Controller has none): the camera zoom, unless the
        // player gave it to a Classic button in Gamepad Buttons.
        if (button == android.view.KeyEvent.KEYCODE_BUTTON_THUMBL
                && !settings.gamepadMapInUse().contains("=leftstick") && !settings.gamepadMapInUse().contains("=joy30")) {
            if (event.getAction() == android.view.KeyEvent.ACTION_UP && !event.isCanceled()) onZoom();
            return true;
        }
        // A pad SDL never made a joystick: its buttons and D-pad go to the stand-in gamepad (toLoosePad).
        final int code = event.getKeyCode();
        if ((android.view.KeyEvent.isGamepadButton(code)
                || (code >= android.view.KeyEvent.KEYCODE_DPAD_UP && code <= android.view.KeyEvent.KEYCODE_DPAD_RIGHT))
                && fromLoosePad(event)) {
            if (event.getRepeatCount() == 0 && toLoosePad(event)) {
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                    SDLControllerManager.loosePadDown(code);
                } else if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                    SDLControllerManager.loosePadUp(code);
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private java.util.Map<String, java.util.List<String>> keyboardKeys = KeyboardKeys.parse("");  // applyControlSettings
    private final java.util.Set<Integer> keysDown = new java.util.HashSet<>();  // what the game has of them
    private final java.util.Set<String> keyboardsNamed = new java.util.HashSet<>();
    private String keyboardToName;  // its first key was pressed, and nothing was said yet (lookAtPads)

    /**
     * The key of a real keyboard (USB, a 2.4G receiver, Bluetooth, a tablet's cover): the game's when it plays a button
     * (KeyboardKeys), Esc our menu, and no other does anything: the runtime does things of the PC version's for F7 to F11. A
     * remote's arrows and OK stay the D-pad and START. False: not a keyboard's, or one Android wants (volume, brightness).
     */
    private boolean keyboardKey(android.view.KeyEvent event) {
        final android.view.InputDevice device = event.getDevice();
        final int code = event.getKeyCode();
        final boolean letters = device != null && device.getKeyboardType() == android.view.InputDevice.KEYBOARD_TYPE_ALPHABETIC;
        // First what the game holds: a keyboard that is gone lets go of its keys without a device.
        if (event.getAction() == android.view.KeyEvent.ACTION_UP
                && (letGo(code) || !letters && letGo(KeyboardKeys.remoteKey(code)))) return true;
        if (!nativeReady || menuOpen || device == null || device.isVirtual()
                || !device.supportsSource(android.view.InputDevice.SOURCE_KEYBOARD)
                || SDLControllerManager.isDeviceSDLJoystick(device.getId())) return false;
        if (!letters && !device.isExternal()) return false;  // the phone's own keys
        final boolean down = event.getAction() == android.view.KeyEvent.ACTION_DOWN;
        if (letters && code == android.view.KeyEvent.KEYCODE_ESCAPE) {
            if (!down && !event.isCanceled()) onMenu();
            return true;
        }
        final int key = letters ? code : KeyboardKeys.remoteKey(code);
        if (key == code && !KeyboardKeys.bound(keyboardKeys, key)) return letters && !event.isSystem();
        if (down && event.getRepeatCount() == 0 && keysDown.add(key)) {
            onNativeKeyDown(key);
            if (letters && keyboardsNamed.add(device.getName())) keyboardToName = device.getName();
        }
        return true;
    }

    private boolean letGo(int key) {
        if (!keysDown.remove(key)) return false;
        onNativeKeyUp(key);
        return true;
    }

    /** Another window has the keys now: what is held would never be let go in the game. */
    private void releaseKeys() {
        for (int key : keysDown) onNativeKeyUp(key);
        keysDown.clear();
    }

    private static final long HOLD_FOR_MENU_MS = 1000;
    private int heldBackPad = -1;  // the pad whose Back is down, -1 none
    private final Runnable menuByHold = () -> {
        if (heldBackPad < 0 || menuOpen || !hasWindowFocus()) return;
        dropPadKeys();
        // Let go for the game: the real release goes to the menu's window.
        SDLControllerManager.onNativePadUp(heldBackPad, android.view.KeyEvent.KEYCODE_BACK);
        heldBackPad = -1;
        onMenu();
    };

    /**
     * Such a pad's Back held for a second opens the menu as well: nothing else on it does. The game has no use for a held
     * Select (the taunt is a press: 0x804B267C looks at the new presses alone), unless the player gave Back to another button.
     */
    private void holdForMenu(android.view.KeyEvent event) {
        if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() > 0) return;
        menuPoll.removeCallbacks(menuByHold);
        final boolean down = event.getAction() == android.view.KeyEvent.ACTION_DOWN
                && GamepadButtons.onlySelect(settings.gamepadMapInUse(), "back");
        heldBackPad = down ? event.getDeviceId() : -1;
        if (down) menuPoll.postDelayed(menuByHold, HOLD_FOR_MENU_MS);
    }

    /**
     * The Back key of a gamepad that has no other Select (cheap pads send it for that): the game's, as Select is. The phone's
     * own Back, a remote's (no face button), and a pad's beside its Select open the menu.
     */
    private static boolean selectOfPad(android.view.KeyEvent event) {
        if (!backOfPad(event)) return false;
        final boolean[] has = event.getDevice().hasKeys(android.view.KeyEvent.KEYCODE_BUTTON_SELECT,
                android.view.KeyEvent.KEYCODE_BUTTON_9);
        return !has[0] && !has[1];
    }

    /** Back on a gamepad with face buttons: the button itself, not what Android makes of another one the game left. */
    private static boolean backOfPad(android.view.KeyEvent event) {
        final android.view.InputDevice device = event.getDevice();
        if (device == null || device.isVirtual() || (event.getFlags() & android.view.KeyEvent.FLAG_FALLBACK) != 0
                || !SDLControllerManager.isDeviceSDLJoystick(device.getId())) return false;
        final boolean[] has = device.hasKeys(android.view.KeyEvent.KEYCODE_BUTTON_A, android.view.KeyEvent.KEYCODE_BUTTON_1);
        return has[0] || has[1];
    }

    // --- gamepads: the touch controls out of the way, Quick Save and Quick Load ------------------------

    private final TouchHide touchHide = new TouchHide();
    private boolean controlsShown = true;  // what the touch controls were told last

    private boolean controlsShown() {
        return touchHide.shows(settings.touchControls(), settings.touchHide(), settings.touchPlusPad(),
                nativeReady && nativeSessionActive());
    }

    private void showTouchControls() {
        if (touch == null || controlsShown == controlsShown()) return;
        if (layoutEditor != null && layoutEditor.isOpen()) return;  // its fingers go on; resumeFromMenu looks again
        controlsShown = !controlsShown;
        touch.setControlsVisible(controlsShown);
    }

    /** The gamepads that are there: at the start, and back on the screen. */
    private void lookForPads() {
        final java.util.Map<Integer, Boolean> now = new java.util.HashMap<>();
        for (int id : android.view.InputDevice.getDeviceIds()) {
            if (!SDLControllerManager.isDeviceSDLJoystick(id)) continue;
            final android.view.InputDevice device = android.view.InputDevice.getDevice(id);
            now.put(id, device != null && !device.isVirtual() && SDLControllerManager.isSurePad(device));
        }
        touchHide.sync(now);
        showTouchControls();
    }

    private void padCame(int id) {
        if (!SDLControllerManager.isDeviceSDLJoystick(id)) return;
        final android.view.InputDevice device = android.view.InputDevice.getDevice(id);
        touchHide.added(id, device != null && !device.isVirtual() && SDLControllerManager.isSurePad(device));
        showTouchControls();
    }

    private void padWent(int id) {
        touchHide.removed(id);
        showTouchControls();
        padQuick.removed(id);
        if (id != heldBackPad) return;
        menuPoll.removeCallbacks(menuByHold);  // gone with its Back held: that opens no menu
        heldBackPad = -1;
    }

    /** A gamepad's key: the touch controls go, and Quick Save or Quick Load may keep it (true). */
    private boolean padKey(android.view.KeyEvent event) {
        final int code = event.getKeyCode();
        final boolean back = code == android.view.KeyEvent.KEYCODE_BACK, button = android.view.KeyEvent.isGamepadButton(code);
        if (!button && !(back && backOfPad(event))
                && (code < android.view.KeyEvent.KEYCODE_DPAD_UP || code > android.view.KeyEvent.KEYCODE_DPAD_RIGHT)) return false;
        final int id = event.getDeviceId();
        if (!SDLControllerManager.isDeviceSDLJoystick(id) && !fromLoosePad(event)) return false;
        final boolean down = event.getAction() == android.view.KeyEvent.ACTION_DOWN, again = event.getRepeatCount() > 0;
        if (down && !again && (button || event.getDevice() == null || SDLControllerManager.isUsablePad(event.getDevice()))) {
            touchHide.button(id);
            showTouchControls();
        }
        if (menuOpen || !nativeReady) return false;  // the layout editor is in this window too
        return padQuick.key(id, GamepadButtons.keySource(code), GamepadButtons.keySource(GamepadButtons.standardKey(code)),
                down, again, event.isCanceled(), event);
    }

    private final float[] padAxes = new float[TouchHide.AXES.length];

    /** The sticks, triggers and hat of a gamepad: likewise. The game gets them in any case. */
    private void padMoved(android.view.MotionEvent event) {
        for (int i = 0; i < padAxes.length; ++i) padAxes[i] = event.getAxisValue(TouchHide.AXES[i]);
        final int id = event.getDeviceId();
        if (touchHide.axes(id, padAxes)) showTouchControls();
        if (menuOpen || !nativeReady) return;
        for (String button : PadQuick.AXES) {
            if (padQuick.wants(button)) padQuick.axis(id, button, axisOf(event, button));
        }
    }

    private static float axisOf(android.view.MotionEvent event, String button) {
        switch (button) {
            case "lefttrigger": return Math.max(event.getAxisValue(android.view.MotionEvent.AXIS_LTRIGGER),
                    event.getAxisValue(android.view.MotionEvent.AXIS_BRAKE));
            case "righttrigger": return Math.max(event.getAxisValue(android.view.MotionEvent.AXIS_RTRIGGER),
                    event.getAxisValue(android.view.MotionEvent.AXIS_GAS));
            case "dpup": return -event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y);
            case "dpdown": return event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y);
            case "dpleft": return -event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X);
            default: return event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X);
        }
    }

    /** SELECT let go alone goes to the game this long: it reads the buttons once a frame, in a slow scene every 50 ms. */
    private static final long SELECT_MS = 60;
    private final PadQuick padQuick = new PadQuick(new PadQuick.Host() {
        @Override public void save() { quickSave(); }

        @Override public boolean canLoad() { return quickCanLoad(); }

        @Override public void startHold() {
            notice.show(Tr.t("Keep holding to load the quick save…"), false, GameNotice.SHORT_MS);
            menuPoll.postDelayed(quickHeld, PadQuick.HOLD_MS);
        }

        // The sentence stays its two seconds: whoever only tapped the buttons has to read it.
        @Override public void stopHold() { menuPoll.removeCallbacks(quickHeld); }

        @Override public void load() {
            notice.hide();
            quickLoad();
        }

        @Override public void select(Object press) {
            final android.view.KeyEvent down = (android.view.KeyEvent) press;
            keyOn(down);
            menuPoll.postDelayed(() -> keyOn(android.view.KeyEvent.changeAction(down, android.view.KeyEvent.ACTION_UP)), SELECT_MS);
        }

        @Override public void combined(int device) {
            if (device != heldBackPad) return;
            menuPoll.removeCallbacks(menuByHold);
            heldBackPad = -1;
        }
    });

    private final Runnable quickHeld = padQuick::timeUp;

    private void dropPadKeys() { padQuick.reset(); }

    private void applyPadSettings() {
        padQuick.set(settings.quickSave(), settings.quickLoad(), GamepadButtons.parse(settings.gamepadMapInUse()));
    }

    // A PlayStation pad's touchpad (DualShock 4, DualSense): Android reports its click as a mouse click at the
    // pointer, from the pad's own input device (merged with it on a Poco X6, Android 16) or from a "... Touchpad" one
    // beside it, so it was no gamepad button and could tap the touch controls. The click is that pad's START, as
    // Options is (the player expected it there); the pointer's moves and taps stay out of the game.
    private int touchpadStartPad = -1;  // the pad whose START the touchpad holds down, -1 none

    /** The pad (SDL device id) whose touchpad sent `event`, or -1 when it came from no pad's touchpad. */
    private static int padOfTouchpad(android.view.MotionEvent event) {
        if (!event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)
                && !event.isFromSource(android.view.InputDevice.SOURCE_TOUCHPAD)) return -1;
        final android.view.InputDevice device = event.getDevice();
        if (device == null) return -1;
        final int gamepad = android.view.InputDevice.SOURCE_GAMEPAD;
        if ((device.getSources() & gamepad) == gamepad) return device.getId();
        if (device.getVendorId() != 0x054c) return -1;  // Sony: its pad listed apart from the touchpad
        for (int id : android.view.InputDevice.getDeviceIds()) {
            final android.view.InputDevice pad = android.view.InputDevice.getDevice(id);
            if (pad != null && (pad.getSources() & gamepad) == gamepad && pad.getVendorId() == device.getVendorId()
                    && pad.getProductId() == device.getProductId()) return id;
        }
        return -1;
    }

    /** True when `event` was a pad touchpad's: its click pressed or let go of START, the rest is dropped. */
    private boolean padTouchpad(android.view.MotionEvent event) {
        final int pad = padOfTouchpad(event);
        if (pad < 0) return false;
        final boolean pressed = (event.getButtonState() & android.view.MotionEvent.BUTTON_PRIMARY) != 0
                && event.getActionMasked() != android.view.MotionEvent.ACTION_CANCEL;
        if (pressed && touchpadStartPad < 0) {
            touchpadStartPad = pad;
            touchHide.button(pad);
            showTouchControls();
            SDLControllerManager.onNativePadDown(pad, android.view.KeyEvent.KEYCODE_BUTTON_START);
        } else if (!pressed && touchpadStartPad >= 0) {
            SDLControllerManager.onNativePadUp(touchpadStartPad, android.view.KeyEvent.KEYCODE_BUTTON_START);
            touchpadStartPad = -1;
        }
        return true;
    }

    @Override
    public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if (padTouchpad(event)) return true;
        final boolean taken = super.dispatchTouchEvent(event);
        final int action = event.getActionMasked();
        if (action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_POINTER_DOWN) {
            // After the touch itself, which found no buttons there and presses none.
            touchHide.touched();
            if (touch != null && !controlsShown && controlsShown()) {
                controlsShown = true;
                touch.showAgain();
            }
        }
        return taken;
    }

    /** The sticks, triggers and hat of a pad SDL never made a joystick: to the stand-in gamepad (toLoosePad). */
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent event) {
        if (padTouchpad(event)) return true;
        final boolean moved = event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK)
                && event.getActionMasked() == android.view.MotionEvent.ACTION_MOVE
                && !SDLControllerManager.isPretender(event.getDevice());
        if (moved) padMoved(event);
        if (moved && !SDLControllerManager.isDeviceSDLJoystick(event.getDeviceId())) {
            if (toLoosePad(event)) {
                SDLControllerManager.looseAxes(
                        event.getAxisValue(android.view.MotionEvent.AXIS_X),
                        event.getAxisValue(android.view.MotionEvent.AXIS_Y),
                        event.getAxisValue(android.view.MotionEvent.AXIS_Z),
                        event.getAxisValue(android.view.MotionEvent.AXIS_RZ),
                        Math.max(event.getAxisValue(android.view.MotionEvent.AXIS_LTRIGGER),
                                event.getAxisValue(android.view.MotionEvent.AXIS_BRAKE)),
                        Math.max(event.getAxisValue(android.view.MotionEvent.AXIS_RTRIGGER),
                                event.getAxisValue(android.view.MotionEvent.AXIS_GAS)));
                SDLControllerManager.looseHat(Math.round(event.getAxisValue(android.view.MotionEvent.AXIS_HAT_X)),
                        Math.round(event.getAxisValue(android.view.MotionEvent.AXIS_HAT_Y)));
            }
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    /**
     * Gamepad keys from a device SDL never made a joystick: no device behind them (a phone's game mode or a
     * key-mapping app passing a pad on) or one SDLControllerManager.isDeviceSDLJoystick turns down. Such a
     * pad worked in Gamepad Buttons, which reads these key events itself, and did nothing in the game.
     */
    private static boolean fromLoosePad(android.view.KeyEvent event) {
        final int source = event.getSource();
        return ((source & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD
                || (source & android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK)
                && !SDLControllerManager.isDeviceSDLJoystick(event.getDeviceId())
                && !SDLControllerManager.isPretender(event.getDevice());  // a mouse's receiver is no pad at all
    }

    /**
     * Such input feeds a stand-in gamepad inside SDL (SDLControllerManager.LOOSE_ID), as NFS MW Android's
     * loose controller and RE4Wii-Android's virtual pad take a pad SDL rejected, so SDL's mapping and the
     * Gamepad Buttons map apply to it as to any pad. False (the event is dropped) before SDL is up.
     */
    private boolean toLoosePad(android.view.InputEvent event) {
        if (!SDLControllerManager.looseAvailable()) return false;
        if (SDLControllerManager.feedLooseGamepad(event.getDeviceId())) {
            final android.view.InputDevice device = event.getDevice();
            Log.i(TAG, device == null
                    ? "stand-in gamepad for input with no device (id " + event.getDeviceId() + ", source 0x"
                            + Integer.toHexString(event.getSource()) + ")"
                    : String.format(java.util.Locale.ROOT, "stand-in gamepad for %s (id %d, %04x:%04x, sources 0x%x)",
                            device.getName(), device.getId(), device.getVendorId(), device.getProductId(),
                            device.getSources()));
        }
        return true;
    }

    /** The stand-in gamepad goes when the device that fed it does. */
    private final android.hardware.input.InputManager.InputDeviceListener loosePadListener =
            new android.hardware.input.InputManager.InputDeviceListener() {
                @Override
                public void onInputDeviceAdded(int deviceId) { padCame(deviceId); }

                @Override
                public void onInputDeviceRemoved(int deviceId) {
                    SDLControllerManager.looseDeviceRemoved(deviceId);
                    padWent(deviceId);
                }

                @Override
                public void onInputDeviceChanged(int deviceId) { padCame(deviceId); }
            };

    /**
     * What this process cannot do itself (LauncherActivity.ACTION_*): a new game file, an update check,
     * a save import. The start screen does it and opens the game again; `file` goes with an import.
     */
    void toLauncher(String action, String file) {
        final Intent intent = launcherIntent().putExtra(LauncherActivity.EXTRA_ACTION, action);
        if (file != null) intent.putExtra(LauncherActivity.EXTRA_FILE, file);
        startActivity(intent);
    }

    /** The Mods page, with the Library open at the mod `id` ("" at its list): the game ends there, it reads the mods' files. */
    void toLibrary(String id) {
        startActivity(launcherIntent().putExtra(LauncherActivity.EXTRA_ACTION, LauncherActivity.ACTION_MODS)
                .putExtra(LauncherActivity.EXTRA_MOD, id));
    }

    /** Opened through RecompLauncher (LauncherActivity.EXTRA_RECOMPLAUNCHER), at start or when brought back. */
    private boolean recompLauncher;

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (LauncherActivity.fromRecompLauncher(intent)) recompLauncher = true;
        // The start screen's Co-op (Wi-Fi) with a game already running: its window over that game.
        if (intent.getBooleanExtra(LauncherActivity.EXTRA_COOP, false)) coopWish = CoopRules.wish(intent.getStringExtra(LauncherActivity.EXTRA_COOP_ROOM));
        if (intent.getBooleanExtra(LauncherActivity.EXTRA_COOP, false)) coopHandler.postDelayed(this::openCoop, 800);
    }

    /** To the start screen, with RecompLauncher's mark when the game came from there (no update check then). */
    private Intent launcherIntent() {
        return launcherIntent(LauncherActivity.class);
    }

    private Intent launcherIntent(Class<? extends LauncherActivity> screen) {
        final Intent intent = new Intent(this, screen);
        if (recompLauncher || LauncherActivity.fromRecompLauncher(getIntent())) {
            intent.putExtra(LauncherActivity.EXTRA_RECOMPLAUNCHER, "1");
        }
        return intent;
    }

    /** "Restart": the game starts again in a fresh process, so settings read at start apply. */
    private void confirmRestart(Runnable cancelled) {
        // What Restart will change: the restart-only settings set since the game started.
        final StringBuilder text = new StringBuilder(Tr.t("Restart the game? Progress since your last save is lost."));
        final java.util.Map<String, String> pending = SettingsMenu.pendingRestarts();
        if (!pending.isEmpty()) {
            text.append("\n\n").append(Tr.t("Will change:"));
            for (java.util.Map.Entry<String, String> e : pending.entrySet()) {
                text.append("\n• ").append(e.getKey()).append(": ").append(e.getValue());
            }
        }
        new Sheet(this, Tr.t("Restart"), text.toString())
                .action(Tr.t("Restart"), null, true, true, this::restartGame)
                .action(Tr.t("Cancel"), null, false, false, cancelled)
                .onCancel(cancelled)
                .show();
    }

    /** "Quit": asked first, like Restart, since progress since the last save goes. */
    private void confirmQuit() {
        new Sheet(this, Tr.t("Quit"), Tr.t("Quit the game? Progress since your last save is lost."))
                .action(Tr.t("Quit"), null, true, true, this::quitApp)
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    void restartGame() {
        if (nativeReady && nativeSessionActive()) nativePrepareToLeave();  // the host keeps the session's progress
        restartForSession();
    }

    // --- Save states (experimental) ----------------------------------------------------------------

    /** SB3Utage/States (the app's own folder without "All files access"). */
    private java.io.File stateDir() {
        final java.io.File home = AppFiles.homeSub("States");
        return home != null ? home : new java.io.File(AppFiles.dataDir(this), "States");
    }

    /**
     * The translation patch in use as a state records it: "<id> <version>", or "none"; with mods played,
     * "+m:<first 8 of the layer key>" after it (Mods.stateTag), so a state made with other mods is told apart.
     */
    private String statePatch() {
        final String id = settings.activePatch();
        final String mods = Mods.stateTag(this, settings);
        if (id == null || id.isEmpty()) return "none" + mods;
        final GamePatch.Info info = GamePatch.installed(id);
        return id + " " + (info != null ? info.version : "?") + mods;
    }

    /** Mods' file builds at most this much in the game's own start (the launcher shows progress for more). */
    private static final long MODS_BUILD_HERE_MAX = 48L << 20;

    /** The fallback layer build (prepare block): small ones now, else this start goes without mods. */
    private void prepareMods() throws java.io.IOException {
        if (!AppFiles.hasFileAccess(this) || !Mods.needsBuild(this, settings) || Mods.skippedRecently(this, settings)) return;
        if (Mods.buildSize(this, settings) > MODS_BUILD_HERE_MAX) {
            Toast.makeText(this, Tr.t("Mods are off for this start: start the game from the app's first page to "
                    + "prepare them."), Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Mods.build(this, settings, null, new java.util.concurrent.atomic.AtomicBoolean());
        } catch (java.io.IOException e) {
            Log.w(TAG, "mods' layer not made", e);
            Toast.makeText(this, Tr.t("Mods are off for this start: ") + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static String stateScene(String scene) {
        switch (scene) {
            case "battle": return Tr.t("Battle");
            case "battle-cutscene": return Tr.t("Battle cutscene");
            case "cutscene": return Tr.t("Cutscene");
            default: return Tr.t("Menu");
        }
    }

    /** A filled slot's time, scene (and a note when another patch made it), or null when it is empty. */
    private String stateSlotInfo(int slot) {
        final java.io.File json = quick.file(slot, ".json");
        if (!json.isFile() || !quick.file(slot, ".sbs").isFile()) return null;
        try {
            final byte[] bytes = java.nio.file.Files.readAllBytes(json.toPath());
            final org.json.JSONObject o = new org.json.JSONObject(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
            final java.util.Date when = new java.util.Date(o.optLong("time") * 1000L);
            String text = android.text.format.DateFormat.getMediumDateFormat(this).format(when) + " "
                    + android.text.format.DateFormat.getTimeFormat(this).format(when) + " · " + stateScene(o.optString("scene"));
            if (!o.optString("patch").equals(statePatch())) {
                text += " · " + (o.optString("patch").contains("+m:") || statePatch().contains("+m:")
                        ? Tr.t("other patch or mods") : Tr.t("other patch"));
            }
            return text;
        } catch (Exception e) {
            return Tr.t("Unreadable");
        }
    }

    /** Save state slots, as runtime/src/hle/savestate.cpp's kSlots. */
    private static final int STATE_SLOTS = 5;
    private static final int STATE_NAME_MAX = 40;

    /** A slot's name, given when it was saved or renamed (States/slotN.name), or "". */
    private String stateSlotName(int slot) {
        final java.io.File file = new java.io.File(stateDir(), "slot" + slot + ".name");
        if (!file.isFile()) return "";
        try {
            return new String(java.nio.file.Files.readAllBytes(file.toPath()), java.nio.charset.StandardCharsets.UTF_8).trim();
        } catch (java.io.IOException e) {
            return "";
        }
    }

    private void setStateSlotName(int slot, String name) {
        final java.io.File file = new java.io.File(stateDir(), "slot" + slot + ".name");
        final String clean = name.replace('\n', ' ').trim();
        if (clean.isEmpty()) {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            return;
        }
        try {
            java.nio.file.Files.write(file.toPath(), clean.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException e) {
            Log.w(TAG, "save state name not written", e);
        }
    }

    /** "Slot 2 · Before Sekigahara" or "Slot 2". */
    private String stateSlotTitle(int slot) {
        final String name = stateSlotName(slot);
        return Tr.t("Slot") + " " + slot + (name.isEmpty() ? "" : " · " + name);
    }

    /** A one-line box for a slot's name, prefilled with `name`. */
    private android.widget.EditText stateNameInput(String name) {
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setSingleLine(true);
        input.setText(name);
        input.setSelectAllOnFocus(true);
        input.setHint(Tr.t("Name (optional)"));
        input.setTextColor(android.graphics.Color.WHITE);
        input.setHintTextColor(Ui.SECONDARY);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        input.setFilters(new android.text.InputFilter[] {new android.text.InputFilter.LengthFilter(STATE_NAME_MAX)});
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        return input;
    }

    /** Settings > Save State: save the game at this moment into a slot, or load one back. */
    private void stateRows(SettingsMenu rows) {
        rows.noteRow(Tr.t("(Experimental) A save state keeps the whole game at this moment. It is made or "
                + "loaded at the game's next frame, not during a loading screen or a movie. Your game save is "
                + "backed up before every load (SB3Utage/States/nand_backup); loading an older state and then "
                + "saving in the game replaces newer progress."), Ui.MUTED);
        // One row a slot, Save and Load side by side (all five on one screen), and ✎ for its name.
        rows.heading(Tr.t("Save State") + " / " + Tr.t("Load State") + " " + Tr.t("(Experimental)"));
        for (int i = 1; i <= STATE_SLOTS; ++i) {
            final int slot = i;
            final String info = stateSlotInfo(slot);
            rows.valueRowButtons(stateSlotTitle(slot), info != null ? info : Tr.t("Empty"),
                    new String[] {Tr.t("Save"), Tr.t("Load"), "✎"},
                    new boolean[] {true, info != null, info != null},
                    new Runnable[] {() -> saveStateSlot(slot, info, rows), () -> loadStateSlot(slot, info, rows),
                            () -> renameStateSlot(slot, rows)});
        }
        final String info = stateSlotInfo(QuickState.QUICK);
        if (info == null && !touchHide.any()) return;  // nobody here has a gamepad
        rows.actionRow(Tr.t("Quick Save"), info != null ? info : Tr.t("Empty"), info != null ? Tr.t("Load") : null,
                () -> loadStateSlot(QuickState.QUICK, info, rows));
    }

    /** No name asked (✎ gives one): an empty slot saves at once, a used one asks first. The name stays. */
    private void saveStateSlot(int slot, String info, SettingsMenu rows) {
        if (info == null) {
            startStateOp(1, slot, rows);
            return;
        }
        new Sheet(this, Tr.t("Overwrite slot") + " " + slot + "?", info)
                .action(Tr.t("Save"), null, true, false, () -> startStateOp(1, slot, rows))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    private void loadStateSlot(int slot, String info, SettingsMenu rows) {
        new Sheet(this, slot == QuickState.QUICK ? Tr.t("Load the quick save?") : Tr.t("Load slot") + " " + slot + "?", info)
                .paragraph(Tr.t("The game goes back to that moment. Progress since then is lost unless "
                        + "you save in the game first."))
                .action(Tr.t("Load"), null, true, false, () -> startStateOp(2, slot, rows))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    private void renameStateSlot(int slot, SettingsMenu rows) {
        final android.widget.EditText name = stateNameInput(stateSlotName(slot));
        final Runnable save = () -> {
            setStateSlotName(slot, name.getText().toString());
            rows.changed();
        };
        final Sheet sheet = new Sheet(this, Tr.t("Rename slot") + " " + slot, null)
                .view(name)
                .action(Tr.t("Save"), null, true, false, save)
                .action(Tr.t("Cancel"), null, false, false, null);
        name.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            sheet.dismiss();
            save.run();
            return true;
        });
        sheet.show();
        name.requestFocus();
    }


    /** Asks the game for it, closes the menu (it is done at the game's next frame) and waits for the answer. */
    private void startStateOp(int op, int slot, SettingsMenu rows) {
        if (!nativeReady) return;
        final String problem = requestState(op, slot);
        if (problem != null) {
            Toast.makeText(this, problem, Toast.LENGTH_SHORT).show();
            return;
        }
        if (rows.resumeGame != null) rows.resumeGame.run();
        // A load shows itself (the game is there at once): only a save, and a load that could not run, say so.
        if (op == 1) Toast.makeText(this, Tr.t("Saving state to slot") + " " + slot + "…", Toast.LENGTH_SHORT).show();
        pollState(op, slot, 0);
    }

    /** The slots' files, and Quick Save's among them (one for the process: the game reads and writes them on its own). */
    private static QuickState quick;
    private static boolean stateRunning;  // asked for, and not answered yet

    /** Asks the game to save (1) or load (2) a slot, or QuickState.QUICK. Null: it does, pollState has the answer; else why not. */
    private String requestState(int op, int slot) {
        if (stateRunning) return Tr.t("Another save or load is still running.");
        final boolean viaSlot = slot == QuickState.QUICK;
        if (viaSlot ? !quick.begin(op) : !quick.free(slot)) return op == 1 ? Tr.t("Save state failed:") + " SB3Utage/States" : Tr.t("The state can't be loaded.");
        boolean accepted = false;
        try {
            accepted = nativeStateRequest(op, viaSlot ? QuickState.SLOT : slot);
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "save state bridge missing from libmain.so", e);
        }
        stateRunning = accepted;
        if (accepted) return null;
        if (viaSlot) quick.end(false);
        return Tr.t("Another save or load is still running.");
    }

    /** SELECT + R1. Its answers are short and leave the game in sight. */
    private void quickSave() {
        final String problem = nativeSessionActive() ? Tr.t("Quick save and quick load are off in co-op.") : requestState(1, QuickState.QUICK);
        if (problem == null) pollState(1, QuickState.QUICK, 0);
        else notice.show(problem, false, GameNotice.SHORT_MS);
    }

    private boolean quickCanLoad() {
        final String problem = nativeSessionActive() ? Tr.t("Quick save and quick load are off in co-op.")
                : stateRunning ? Tr.t("Another save or load is still running.")
                : !quick.filled() ? Tr.t("No quick save yet.") : null;
        if (problem != null) notice.show(problem, false, GameNotice.SHORT_MS);
        return problem == null;
    }

    private void quickLoad() {
        final String problem = requestState(2, QuickState.QUICK);
        if (problem == null) pollState(2, QuickState.QUICK, 0);
        else notice.show(problem, false, GameNotice.SHORT_MS);
    }

    /** Why a state was not loaded: too long for a toast. */
    private final GameNotice notice = new GameNotice(this);

    private void pollState(int op, int slot, int tries) {
        menuPoll.postDelayed(() -> {
            String result = "";
            try {
                result = nativeStateResult();
            } catch (UnsatisfiedLinkError ignored) {
            }
            // As long as it takes: the game may stand still (a menu, the app away). "busy" was another request's answer.
            if (result == null || result.isEmpty() || result.startsWith("busy|")) {
                pollState(op, slot, tries + 1);
                return;
            }
            stateRunning = false;
            final String[] part = result.split("\\|", 4);
            final String kind = part[0];
            final String detail = part.length > 2 ? part[2] : "";
            final boolean viaSlot = slot == QuickState.QUICK, kept = !viaSlot || quick.end(kind.equals("saved"));
            String text;
            switch (kind) {
                case "saved":
                    if (viaSlot) {
                        notice.show(kept ? Tr.t("Quick save done.") : Tr.t("Save state failed:") + " SB3Utage/States", false,
                                GameNotice.SHORT_MS);
                        return;
                    }
                    text = Tr.t("State saved to slot") + " " + slot + " (" + detail + ")";
                    break;
                case "loaded": return;
                case "nosave": text = Tr.t("Can't save right now (loading, a movie or the game is saving). Try again in a moment."); break;
                case "noload": text = Tr.t("Can't load here right now. Try again in a battle, a menu or the title screen."); break;
                default:
                    if (op != 1) {
                        notice.show(StateMessage.loadRefused(detail, part.length > 3 ? part[3] : "", this::modName));
                        return;
                    }
                    text = Tr.t("Save state failed:") + " " + detail;
                    break;
            }
            if (viaSlot) notice.show(text, false);
            else Toast.makeText(this, text, Toast.LENGTH_LONG).show();
        }, tries < 200 ? 200 : 1000);
    }

    /** A mod's shown name: the installed one's, else the Mod Library's as last read, else its id. */
    private String modName(String id) {
        final Mods.Installed mod = Mods.named(id);
        return mod != null ? mod.name() : ModLibrary.savedName(this, id);
    }

    /** Settings > System in the game: the game file, updates and the report tools. */
    private void systemRows(SettingsMenu rows) {
        rows.heading(Tr.t("Save Data"));
        rows.saveDataRows();
        rows.heading(Tr.t("Game & Language"));
        rows.languageRow();
        rows.valueRow(Tr.t("Game File"), "S3HJ08", Tr.t("Change"), () ->
                new Sheet(this, Tr.t("Choose another game file?"), Tr.t("The game closes without saving; it "
                        + "starts again from the new file."))
                        .action(Tr.t("Choose"), null, true, false, () -> toLauncher(LauncherActivity.ACTION_DISC, null))
                        .action(Tr.t("Cancel"), null, false, false, null)
                        .show());
        // The installed patches and the original Japanese game: switching needs no new install.
        final java.util.List<GamePatch.Info> patches = GamePatch.installedAll();
        final String[] patchNames = new String[patches.size() + 1];
        patchNames[0] = Tr.t("None (Japanese)");
        int patchIndex = 0;
        for (int i = 0; i < patches.size(); ++i) {
            patchNames[i + 1] = patches.get(i).name;
            if (patches.get(i).id.equals(settings.activePatch())) patchIndex = i + 1;
        }
        rows.restart(null);
        rows.choiceRow(Tr.t("Translation Patch"), patches.isEmpty()
                        ? Tr.t("None installed: install one with Manage Patches.")
                        : Tr.t("Laid over your game file; a change applies after Restart."),
                patchNames, patchIndex, !patches.isEmpty(),
                which -> {
                    CoopFollow.forget(this);  // the player's own choice from now on
                    settings.setActivePatch(which == 0 ? "" : patches.get(which - 1).id);
                });
        rows.actionRow(Tr.t("Manage Patches"), Tr.t("Install, update or remove patches on the app's first page."),
                Tr.t("Open"), () -> new Sheet(this, Tr.t("Go to the patch list?"), Tr.t("The game closes without saving; "
                        + "start it again from the first page."))
                        .action(Tr.t("Open"), null, true, false, () -> toLauncher(LauncherActivity.ACTION_PATCHES, null))
                        .action(Tr.t("Cancel"), null, false, false, null)
                        .show());
        rows.heading(Tr.t("Recording"));
        final String[] qualities = new String[GameRecorder.QUALITIES.length];
        for (int i = 0; i < qualities.length; ++i) {
            qualities[i] = GameRecorder.QUALITIES[i][0] + "p · " + GameRecorder.QUALITIES[i][1] + " FPS";
        }
        rows.choiceRow(Tr.t("Recording Quality"), Tr.t("Record saves the game's picture and sound, without the touch "
                + "buttons. It is at the bottom of this menu; the files go to Movies/SB3Utage. 60 FPS and 1080p make "
                + "bigger files."),
                qualities, settings.recordQuality(), true, which -> settings.setRecordQuality(which));
        rows.recordingAudioRow();
        rows.heading(Tr.t("Updates"));
        rows.toggleRow(Tr.t("Start Game Directly"), Tr.t("The app icon opens the game straight away, without the "
                        + "first page. A new app version or an update of your patch is still found first and offered "
                        + "once. The first page opens from Manage Patches."),
                settings.directStart(), on -> settings.setDirectStart(on));
        rows.valueRow(Tr.t("Check for Updates"), Updater.displayVersion(this), Tr.t("Check"),
                () -> toLauncher(LauncherActivity.ACTION_UPDATE, null));
        rows.toggleRow(Tr.t("Auto Update"), BuildConfig.ONLINE_UPDATES ? Tr.t("Update on launch")
                        : Tr.t("Updates are sent by hand for now."),
                settings.autoUpdate(), BuildConfig.ONLINE_UPDATES, on -> settings.setAutoUpdate(on));
        rows.actionRow(Tr.t("What's New"), Tr.t("What each version brought."), Tr.t("Open"),
                () -> ReleaseNotes.showAll(this));
        rows.heading(Tr.t("Help & Logs"));
        rows.reportRows(true);
        rows.heading(Tr.t("About"));
        rows.actionRow(Tr.t("Support the Project"), "saweria.co/deozz", Tr.t("Open"),
                () -> openUrl(LauncherActivity.SAWERIA_URL));
        rows.valueRow(Tr.t("Credits"), Tr.t("Port & translation: DeZer04"), Tr.t("Open"), () -> Credits.show(this));
        // GPLv3: the license's notice, its text and the notices inside the APK, the source on the project page.
        rows.actionRow(Tr.t("Source Code & License"), LauncherActivity.PROJECT_URL.replace("https://", "") + " · GPLv3",
                Tr.t("Open"), () -> new Sheet(this, Tr.t("Source Code & License"), "GNU GPL v3")
                        .paragraph(Tr.t("SB3Utage is free software: you may share and change it under the terms of "
                                + "the GNU General Public License, version 3. It comes with ABSOLUTELY NO WARRANTY."))
                        .paragraph(Tr.t("The source code of each version is on the project page, at that version's release."))
                        .action(Tr.t("Open the Project Page"), LauncherActivity.PROJECT_URL.replace("https://", ""), true,
                                false, () -> openUrl(LauncherActivity.PROJECT_URL))
                        .action(Tr.t("Read the License"), "GNU GPL v3", false, false,
                                () -> showAssetText("licenses/LICENSE.txt", Tr.t("License")))
                        .action(Tr.t("Third-Party Notices"), null, false, false,
                                () -> showAssetText("licenses/THIRD-PARTY-NOTICES.md", Tr.t("Third-Party Notices")))
                        .action(Tr.t("Close"), null, false, false, null)
                        .show());
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException e) {
            Toast.makeText(this, url, Toast.LENGTH_LONG).show();  // no browser: at least the address
        }
    }

    /** A text file from the APK's assets in a sheet (the license and the notices). */
    private void showAssetText(String path, String title) {
        String text;
        try {
            text = Updater.readAll(getAssets().open(path));
        } catch (java.io.IOException e) {
            text = Tr.t("Not found in this APK: ") + path;
        }
        new Sheet(this, title, null).note(text).action(Tr.t("Close"), null, true, false, null).show();
    }

    /**
     * "Quit Game": closes the whole app, not just the game. The task (launcher included) leaves the
     * recent apps, the launcher's process ends, and onDestroy ends this one.
     */
    private void quitApp() {
        // Co-op: the other phone hears it at once (and the host keeps the co-op progress).
        if (nativeReady && nativeSessionActive()) nativePrepareToLeave();
        final android.app.ActivityManager am = getSystemService(android.app.ActivityManager.class);
        // The launcher can sit in a task of its own: every task of the app goes, or it would come back.
        if (am != null) {
            for (android.app.ActivityManager.AppTask task : am.getAppTasks()) {
                task.finishAndRemoveTask();
            }
        }
        if (am != null && am.getRunningAppProcesses() != null) {
            for (android.app.ActivityManager.RunningAppProcessInfo info : am.getRunningAppProcesses()) {
                if (info.pid != Process.myPid() && info.uid == Process.myUid()
                        && info.processName.equals(getPackageName())) {
                    Process.killProcess(info.pid);
                }
            }
        }
        finishAndRemoveTask();
    }

    // --- Co-op (Wi-Fi) ----------------------------------------------------------------------------

    private CoopWindow.Overlay coopOverlay;
    private final android.os.Handler coopHandler = new android.os.Handler(android.os.Looper.getMainLooper());

    boolean nativeIsReady() {
        return nativeReady;
    }

    /** The bundled replay (assets/replay/coop-replay.sb3rep) copied out for the game, when env.txt asks for it. */
    private java.io.File bundledReplay() {
        if (!"1".equals(DevTools.env("BASARA_REPLAY"))) return null;
        final java.io.File out = new java.io.File(getFilesDir(), "replay/coop-replay.sb3rep");
        try (java.io.InputStream in = getAssets().open("replay/coop-replay.sb3rep")) {
            final long size = in.available();
            if (out.isFile() && out.length() == size && size > 0) return out;
            //noinspection ResultOfMethodCallIgnored
            out.getParentFile().mkdirs();
            try (java.io.OutputStream o = new java.io.FileOutputStream(out)) {
                final byte[] buffer = new byte[1 << 16];
                for (int n; (n = in.read(buffer)) > 0; ) o.write(buffer, 0, n);
            }
            return out;
        } catch (java.io.IOException e) {
            Log.w("Basara", "replay: no bundled replay in this build", e);
            return null;
        }
    }

    /**
     * The Wi-Fi network's handle when the Wi-Fi is not the phone's default network, else 0. On another phone's
     * hotspot that has no internet, Android keeps mobile data as the default, and the game's packets to the
     * hotspot's addresses would leave through mobile data; bound to the Wi-Fi they reach the other phone.
     * The hotspot phone itself has no Wi-Fi network here (its hotspot is not one), and gets 0.
     */
    static long coopNetwork(Context context) {
        try {
            final android.net.ConnectivityManager cm = context.getSystemService(android.net.ConnectivityManager.class);
            if (cm == null) return 0;
            final android.net.Network active = cm.getActiveNetwork();
            for (android.net.Network network : cm.getAllNetworks()) {
                final android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                if (caps != null && caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI)) {
                    return network.equals(active) ? 0 : network.getNetworkHandle();
                }
            }
        } catch (RuntimeException e) {
            Log.w("Basara", "co-op network", e);
        }
        return 0;
    }

    /** The co-op window over the paused game (the menu's Co-op, or the start screen's Co-op (Wi-Fi)). */
    void openCoop() {
        if (!nativeReady || nativeSessionActive() || coopOpening) return;
        coopOpening = true;
        openCoopWhenLoaded(android.os.SystemClock.uptimeMillis());
    }

    private boolean coopOpening;
    private String coopWish = "";  // the room chosen on the start screen (LauncherActivity.EXTRA_COOP_ROOM), for the window once it opens

    /**
     * The window pauses the game, and both phones are compared by the files the game has loaded: opened while the
     * game still starts, a room matched nobody's. So the game runs on until its files are there (at most a minute).
     */
    private void openCoopWhenLoaded(long since) {
        if (isFinishing() || isDestroyed()) return;
        final long waited = android.os.SystemClock.uptimeMillis() - since;
        if (!CoopWindow.gameLoaded() && waited < 60000) {
            if (waited < 400) {
                Toast.makeText(this, Tr.t("Co-op opens once the game has loaded…"), Toast.LENGTH_LONG).show();
                if (menuOpen) resumeFromMenu();
            }
            coopHandler.postDelayed(() -> openCoopWhenLoaded(since), 500);
            return;
        }
        coopOpening = false;
        if (menuOpen && waited >= 400) {  // the player opened the menu meanwhile
            coopWish = "";
            return;
        }
        menuOpen = true;
        setMenuPause(true);
        CoopWindow.show(this, this::resumeFromMenu, coopWish);
        coopWish = "";
    }

    /** "Leave Co-op": the other phone is told, the host keeps the co-op progress, then the game starts again on its own. */
    void leaveSession() {
        nativePrepareToLeave();
        restartForSession();  // with the session file gone, the next start is an ordinary one
    }

    /** The name the user gave the phone, else its model. */
    String deviceName() {
        String name = Settings.Global.getString(getContentResolver(), Settings.Global.DEVICE_NAME);
        if (name == null || name.trim().isEmpty()) {
            name = Build.MODEL;
        }
        return name == null ? "Phone" : name.trim();
    }

    /**
     * Network play: the runtime has written the session (netplay_start.cpp); start the game again in a
     * fresh process. The launcher waits for this one to end, then opens the game, which finds the
     * session and boots into it. Called from the game thread.
     */
    void restartForSession() {
        restart(false);
    }

    /** The game starts again with player 1's patch and mods and opens the co-op window, which goes back to the room (CoopFollow). */
    void restartForRoom() {
        restart(true);
    }

    private void restart(boolean coop) {
        runOnUiThread(() -> {
            final Intent intent = launcherIntent(LauncherLandscape.class)
                    .putExtra(LauncherActivity.EXTRA_RESTART_GAME, true)
                    .putExtra(LauncherActivity.EXTRA_COOP, coop)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(intent);
            finish();
        });
    }

    @Override
    protected void onDestroy() {
        if (multicastLock != null && multicastLock.isHeld()) {
            multicastLock.release();
        }
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        final android.hardware.input.InputManager inputManager = getSystemService(android.hardware.input.InputManager.class);
        if (inputManager != null) inputManager.unregisterInputDeviceListener(loosePadListener);
        GameSessionService.stop(this);
        super.onDestroy();
        if (isFinishing()) {
            GpuDrivers.endedOnPurpose(this);
            CrashReport.endedOnPurpose(this, Process.myPid());
            // The runtime starts once per process; the next start must get a fresh one.
            Process.killProcess(Process.myPid());
        }
    }

    // --- input ---------------------------------------------------------------------------------

    @Override
    public void onTouchInput(int buttons) {
        touchButtons = buttons;
        pushInput();
    }

    @Override
    public void onTouchSticks(float leftX, float leftY, float rightX, float rightY) {
        if (!nativeReady) return;
        try {
            nativeSetTouchSticks(leftX, leftY, rightX, rightY);
        } catch (UnsatisfiedLinkError e) {
            nativeReady = false;
            Log.e(TAG, "touch input bridge missing from libmain.so", e);
        }
    }

    private void pushInput() {
        if (!nativeReady) return;
        try {
            nativeSetTouchState(touchButtons, false, 0f);
        } catch (UnsatisfiedLinkError e) {
            nativeReady = false;
            Log.e(TAG, "touch input bridge missing from libmain.so", e);
        }
    }

    private void applyControlSettings() {
        keyboardKeys = KeyboardKeys.parse(settings.keyboardKeys());
        applyPadSettings();
        controlsShown = controlsShown();
        touch.setControlsVisible(controlsShown);
        touch.setHaptics(settings.haptics());
        touch.setTouchCamera(settings.touchCamera());
        touch.setSymbols(settings.touchSymbols());  // Default draws the Modern look (PR #3)
        touch.setInvertCamera(settings.invertCamera());
        touch.setCameraSensitivity(settings.touchCameraSensitivity());
        touch.setSwapCircleCross(settings.touchSwapCircleCross());
        touch.setNames(settings.touchNames());
        touch.setNamesHint(settings.touchNameHints() < 3 ? () -> {
            settings.addTouchNameHint();
            if (settings.touchNameHints() >= 3) touch.setNamesHint(null);
        } : null);
        touch.setLockShown(settings.lockTarget());
        if (!settings.lockTarget() && lockOn) onLock();  // turned off in the settings while locked
        // Live: a new skin, or pictures changed in its folder meanwhile, are decoded off the UI thread.
        touch.setSkin(TouchSkins.dir(settings.touchSkin()), false);
        // Portrait: the controls go below the picture, whose height follows its shape (4:3 or 16:9).
        touch.setPictureAspect(settings.aspectMode() == 0 ? 4f / 3f : 16f / 9f);
        if (layoutEditor != null && layoutEditor.isOpen()) return;  // the editor holds unsaved changes
        touch.setOpacity(settings.touchOpacity());
        touch.setFixedStick(settings.fixedStick());
        touch.setLayouts(settings.touchLayout(), settings.touchLayoutPortrait());
    }

    /** What the game can change while it runs: picture, upscaler, frame pacing, overlay, cheats. */
    private void applyNativeSettings() {
        if (!nativeReady) return;
        nativeApplyDisplaySettings(settings.aspectMode(), settings.resolutionScale(), settings.showFps(),
                settings.dynamicResolution(), settings.overlayFlags(), settings.frameGraph(),
                settings.thermalControl(), settings.textureFilter());
        nativeApplyCheats(settings.cheatMoney(), settings.cheatMoneyAmount(), settings.cheatMoneySeq(),
                settings.cheatInfiniteHp(), settings.cheatInfiniteBasara(), settings.cheatUnlockAll(),
                settings.cheatInfiniteBoost());
        try {
            nativeSetGeckoCodes(settings.cheatGecko(), settings.geckoIni());
            nativeApplyExtraCheats(settings.extraCheats());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "Gecko or More Cheats bridge missing from libmain.so", e);
        }
        try {
            nativeSetCameraDistance(settings.cameraDistanceFactor());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "camera distance bridge missing from libmain.so", e);
        }
        try {
            nativeSetHideTalk2p(settings.hideTalk2p());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "talk box bridge missing from libmain.so", e);
        }
        final boolean topOn = settings.topCamera() != 0;
        try {
            nativeSetTopCameraView(topOn ? settings.topCameraAngle() : 0, topOn ? settings.topCameraDistance() : 0);
        } catch (UnsatisfiedLinkError e) {
            // A libmain from before the sliders: the level nearest to the chosen view.
            try {
                final int level = !topOn ? 0 : settings.topCameraAngle() < 53 ? 1 : settings.topCameraAngle() < 68 ? 2 : 3;
                nativeSetTopCamera(level);
            } catch (UnsatisfiedLinkError e2) {
                Log.e(TAG, "top-down camera bridge missing from libmain.so", e2);
            }
        }
        try {
            nativeSetGameSpeed(settings.gameSpeed());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "game speed bridge missing from libmain.so", e);
        }
        try {
            nativeSetRumble(settings.rumble());
            nativeSetTouchPlusPad(settings.touchPlusPad());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "rumble or two-player bridge missing from libmain.so", e);
        }
        try {
            nativeSetDpadSwitch(settings.dpadSwitch());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "D-pad switch bridge missing from libmain.so", e);
        }
        try {
            nativeSetDisableFog(settings.disableFog());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "fog bridge missing from libmain.so", e);
        }
        try {
            nativeSetReduceEffects(settings.reduceEffects());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "effects bridge missing from libmain.so", e);
        }
        try {
            nativeSetColorAdjust(settings.colorBrightness(), settings.colorContrast(), settings.colorSaturation(),
                    settings.colorGamma(), settings.fxaa());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "screen colours bridge missing from libmain.so", e);
        }
        try {
            nativeSetGamepadMap(settings.gamepadMapInUse());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "gamepad map bridge missing from libmain.so", e);
        }
        try {
            nativeSetKeyboardKeys(KeyboardKeys.live(settings.keyboardKeys()));
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "keyboard bridge missing from libmain.so", e);
        }
        try {
            nativeApplyLiveSettings(settings.fsr(), settings.frameskipCode());
            nativeSetRenderFrameskip(settings.renderFrameskip());
            if (CoopSettings.TWO_PLAYER_60) nativeSetTwoPlayer60(settings.twoPlayer60());
            // Only a change: the start's own choice (or env.txt's BASARA_CPU_BOOST) stays otherwise.
            if (sustainedMode() != appliedSustained) {
                appliedSustained = sustainedMode();
                nativeSetSustained(appliedSustained);
            }
            nativeSetVSync(settings.vsync());
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "live settings bridge missing from libmain.so", e);
        }
    }

    /** A change in the in-game settings: everything that applies while playing, at once. */
    void applyLiveSettings() {
        settings = new AppSettings(this);
        applyNativeSettings();
        applyOrientation();
        applyDisplayResolution();
        getWindow().setSustainedPerformanceMode(sustainedMode());
        applyControlSettings();
    }

    private void hideSystemBars() {
        SystemBars.hide(getWindow());
    }

    /**
     * SDL's window style is skipped: for aurora's window, which isn't SDL fullscreen, it cleared the
     * theme's FLAG_FULLSCREEN and set FLAG_FORCE_NOT_FULLSCREEN when the game started (Android 11+ then
     * brings the status bar back on its own, Android 10 lost the immersive flags), and F11 or Alt+Enter
     * on a keyboard did the same. This activity keeps the bars hidden itself.
     */
    @Override
    protected boolean sendCommand(int command, Object data) {
        if (command == COMMAND_CHANGE_WINDOW_STYLE) {
            barsHandler.post(this::hideSystemBars);
            return true;
        }
        return super.sendCommand(command, data);
    }

    /** Android 10: the bars came back without a swipe (IMMERSIVE_STICKY keeps the flags on a swipe). */
    @Override
    @SuppressWarnings("deprecation")
    public void onSystemUiVisibilityChange(int visibility) {
        final int hidden = android.view.View.SYSTEM_UI_FLAG_FULLSCREEN | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION;
        if ((visibility & hidden) != hidden) {
            barsHandler.removeCallbacks(rehideBars);
            barsHandler.postDelayed(rehideBars, 2000);
        }
    }

    // --- menu ----------------------------------------------------------------------------------

    /**
     * The in-game menu, from the phone's Back gesture or the gear on the touch controls: the game
     * pauses while it is open.
     */
    @Override
    public void onMenu() {
        if (layoutEditor != null && layoutEditor.isOpen()) {
            layoutEditor.save();  // Back while editing: keep what was arranged
            return;
        }
        padQuick.reset();
        touch.release();
        final boolean inSession = nativeReady && nativeSessionActive();
        // The game stands still while the menu is open (no backup save: it isn't leaving the screen).
        menuOpen = true;
        setMenuPause(true);
        pauseMenu = new PauseMenu(inSession);
        pauseMenu.show();
    }

    /** The menu opened last (it may be closed by now): touchSkinChanged draws its section again. */
    private PauseMenu pauseMenu;

    /**
     * R3 or the touch LOCK button (Settings: Lock Target, experimental): the camera turns toward an
     * enemy general or named officer. Turning the setting off releases a lock that is on.
     */
    @Override
    public void onLock() {
        if (!nativeReady || (!settings.lockTarget() && !lockOn)) return;
        boolean on;
        try {
            on = nativeToggleLockOn();
        } catch (UnsatisfiedLinkError e) {
            Log.e(TAG, "lock bridge missing from libmain.so", e);
            return;
        }
        lockOn = on;
        touch.setLockOn(on);
        Toast.makeText(this, on ? Tr.t("Lock target: on") : Tr.t("Lock target: off"), Toast.LENGTH_SHORT).show();
    }

    /** The touch zoom button: the next Camera Distance, applied at once. */
    @Override
    public void onZoom() {
        if (nativeReady && nativeSessionActive()) {
            // The view is part of what both phones compute: it is the host's from the start of the session.
            Toast.makeText(this, Tr.t("Co-op: the camera distance is player 1's, set before the session starts."),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        final int next = (settings.cameraDistance() + 1) % AppSettings.CAMERA_DISTANCES.length;
        settings.setCameraDistance(next);
        if (nativeReady) {
            try {
                nativeSetCameraDistance(settings.cameraDistanceFactor());
            } catch (UnsatisfiedLinkError e) {
                Log.e(TAG, "camera distance bridge missing from libmain.so", e);
            }
        }
        // No notice: the camera moving says it, and a toast over the battle at each press got in the way.
    }

    /**
     * The in-game menu, as an ImGui window over the dimmed game (the look hikki made for DefJam): a
     * title bar, the sections as a row of tabs, their settings, and the actions in the footer. What the
     * game can change while playing applies at once; settings read only at start carry a "*".
     */
    private final class PauseMenu {
        private final android.app.Dialog dialog;
        private final android.widget.LinearLayout tabs;
        private final android.widget.ScrollView rowsScroll;
        private final SettingsMenu menu;
        private final int[] sections = SettingsMenu.gameSections();
        /** A section row's height and the gap under it: smaller when the window is short (fitTabs). */
        private int tabHeight = dp(42), tabGap = dp(4);
        /**
         * Portrait (Screen Orientation): the window is narrow, so the section list shows its icons only and
         * the footer's actions wrap. A turn while it is open makes the window again (turned).
         */
        private final boolean iconTabs = getResources().getConfiguration().orientation
                == android.content.res.Configuration.ORIENTATION_PORTRAIT;
        private final boolean inSession;
        private android.widget.TextView title;  // null: there is no title bar
        private android.widget.TextView note;
        private android.widget.TextView restartButton;
        private android.graphics.drawable.Drawable restartLook;
        private android.content.res.ColorStateList restartText;

        /** The footer note, or the settings waiting for Restart, with Restart lit in amber. */
        private void showPending() {
            if (note == null || restartButton == null) return;
            final java.util.Map<String, String> pending = SettingsMenu.pendingRestarts();
            if (pending.isEmpty()) {
                note.setText(Tr.t("Saved automatically"));  // the cards that need Restart say so themselves
                note.setTextColor(Ui.MUTED);
                note.setBackground(null);
                note.setPadding(0, 0, 0, 0);
                restartButton.setBackground(restartLook);
                restartButton.setTextColor(restartText);
                return;
            }
            note.setText("⟳ " + (pending.size() == 1 ? Tr.t("1 change waiting for Restart")
                    : pending.size() + Tr.t(" changes waiting for Restart")));
            note.setTextColor(Ui.PENDING);
            note.setBackground(Ui.box(GameActivity.this, Ui.PENDING_BG, 0, Ui.RADIUS_PILL));
            note.setPadding(dp(10), dp(3), dp(10), dp(3));
            restartButton.setBackground(Ui.box(GameActivity.this, Ui.PENDING, 0, Ui.RADIUS_PILL));
            restartButton.setTextColor(0xFF1B1300);
        }

        PauseMenu(boolean inSession) {
            this.inSession = inSession;
            final GameActivity a = GameActivity.this;
            final android.widget.LinearLayout window = new android.widget.LinearLayout(a);
            window.setOrientation(android.widget.LinearLayout.VERTICAL);
            window.setBackground(Ui.box(a, Ui.WINDOW, Ui.BORDER, Ui.RADIUS_WINDOW));
            window.setClipToOutline(true);
            window.setElevation(dp(12));
            // A phone held sideways is short: no title there, so that every section is in sight and more settings are.
            // Upright, where the sections are icons only, the title names the open one (select).
            final android.util.DisplayMetrics screen = getResources().getDisplayMetrics();
            final boolean low = screen.heightPixels < dp(480);
            if (!low) {
                final android.widget.LinearLayout bar = Ui.titleBar(a, Tr.t("Settings"), "SB3Utage");
                title = (android.widget.TextView) bar.getChildAt(1);
                window.addView(bar, Ui.matchWidth(0));
            }

            // The sections down the left (icon and name), their settings as cards on the right.
            final android.widget.LinearLayout body = new android.widget.LinearLayout(a);
            body.setOrientation(android.widget.LinearLayout.HORIZONTAL);
            body.setPadding(dp(12), low ? dp(10) : 0, dp(12), 0);
            window.addView(body, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

            tabs = new android.widget.LinearLayout(a);
            tabs.setOrientation(android.widget.LinearLayout.VERTICAL);
            final android.widget.ScrollView navScroll = new android.widget.ScrollView(a);
            navScroll.setVerticalScrollBarEnabled(false);
            navScroll.setVerticalFadingEdgeEnabled(true);  // a list still too long fades out at its edge
            navScroll.setFadingEdgeLength(dp(20));
            navScroll.addView(tabs);
            navScroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (b - t != ob - ot) v.post(() -> fitTabs(b - t));
            });
            body.addView(navScroll, new android.widget.LinearLayout.LayoutParams(iconTabs ? dp(50) : dp(176),
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT));

            final android.widget.LinearLayout root = new android.widget.LinearLayout(a);
            root.setOrientation(android.widget.LinearLayout.VERTICAL);
            final android.widget.LinearLayout.LayoutParams rootParams = new android.widget.LinearLayout.LayoutParams(
                    0, android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            rootParams.leftMargin = dp(12);
            body.addView(root, rootParams);

            final android.widget.LinearLayout rows = new android.widget.LinearLayout(a);
            rows.setOrientation(android.widget.LinearLayout.VERTICAL);
            rowsScroll = new android.widget.ScrollView(a);
            rowsScroll.setScrollBarStyle(android.view.View.SCROLLBARS_OUTSIDE_OVERLAY);
            rowsScroll.setPadding(0, 0, dp(6), 0);
            rowsScroll.setClipToPadding(false);
            rowsScroll.addView(rows);
            root.addView(rowsScroll, new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

            // The footer: that nothing needs saving, or (once one changed) the settings that wait for
            // Restart in amber; then the actions with Resume last (the bright one).
            final android.widget.LinearLayout footer = new android.widget.LinearLayout(a);
            footer.setGravity(android.view.Gravity.CENTER_VERTICAL);
            footer.setPadding(dp(18), dp(low ? 7 : 10), dp(14), dp(low ? 8 : 12));
            note = Ui.text(a, "", 11, Ui.MUTED);
            note.setMaxLines(2);
            note.setEllipsize(android.text.TextUtils.TruncateAt.END);
            final java.util.List<android.widget.TextView> actions = new java.util.ArrayList<>();
            actions.add(action(GameRecorder.recording() ? Tr.t("Stop Recording") : Tr.t("Record"), false, v -> {
                close();
                toggleRecording();
            }));
            actions.add(action(Tr.t("Layout"), false, v -> {
                close();
                startLayoutEdit();
            }));
            restartButton = action(Tr.t("Restart"), false, v -> confirmRestart(null));
            restartLook = restartButton.getBackground();
            restartText = restartButton.getTextColors();
            if (inSession) {
                // Co-op: Restart would drop the other player without a word; Leave Co-op tells them first.
                actions.add(action(Tr.t("Leave Co-op"), false, v -> new Sheet(GameActivity.this, Tr.t("Leave co-op?"),
                        Tr.t("The other player's session ends too. The progress is kept in player 1's save."))
                        .action(Tr.t("Leave Co-op"), null, true, true, () -> {
                            close();
                            leaveSession();
                        })
                        .action(Tr.t("Cancel"), null, false, false, null)
                        .show()));
            } else {
                actions.add(restartButton);
                actions.add(action(Tr.t("Co-op"), false, v -> {
                    close();
                    openCoop();
                }));
            }
            actions.add(action(Tr.t("Quit"), false, v -> confirmQuit()));
            actions.add(action(Tr.t("Resume"), true, v -> close()));
            if (!iconTabs) {
                footer.addView(note, new android.widget.LinearLayout.LayoutParams(0,
                        android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                for (android.widget.TextView button : actions) footer.addView(button, actionParams());
            } else {
                // Portrait: the note above, then the actions three to a row, Resume last.
                footer.setOrientation(android.widget.LinearLayout.VERTICAL);
                footer.addView(note, Ui.matchWidth(0));
                android.widget.LinearLayout row = null;
                for (int i = 0; i < actions.size(); ++i) {
                    if (i % 3 == 0) {
                        row = new android.widget.LinearLayout(a);
                        footer.addView(row, Ui.matchWidth(dp(8)));
                    }
                    final android.widget.LinearLayout.LayoutParams params =
                            new android.widget.LinearLayout.LayoutParams(0, dp(38), 1f);
                    if (i % 3 != 0) params.leftMargin = dp(8);
                    actions.get(i).setMinWidth(0);
                    row.addView(actions.get(i), params);
                }
            }
            window.addView(Ui.line(a));
            window.addView(footer, Ui.matchWidth(0));

            menu = new SettingsMenu(a, rows, true, GameActivity.this::applyLiveSettings);
            menu.pendingChanged = this::showPending;
            showPending();
            menu.systemRows = GameActivity.this::systemRows;
            menu.stateRows = GameActivity.this::stateRows;
            menu.resumeGame = this::close;  // Settings > Textures: Save On-Screen Textures, Reload Textures
            // A new language: the window is made again around the same tab (the game stays paused).
            menu.languageChanged = () -> tabs.post(this::remake);
            // Button Skin > Make or edit your own: straight into the layout editor.
            menu.layoutEditor = () -> {
                close();
                startLayoutEdit();
            };
            // Mods > Install Mods: the launcher's Mods tab (installing ends the game, as patches do).
            menu.manageMods = () -> new Sheet(GameActivity.this, Tr.t("Go to the mod list?"), Tr.t("The game closes "
                    + "without saving; start it again from the first page."))
                    .action(Tr.t("Open"), null, true, false, () -> toLauncher(LauncherActivity.ACTION_MODS, null))
                    .action(Tr.t("Cancel"), null, false, false, null)
                    .show();

            // The game shows dimmed around the window, as DefJam's panel (most of the screen's height).
            final android.widget.FrameLayout backdrop = new android.widget.FrameLayout(a);
            backdrop.setBackgroundColor(android.graphics.Color.argb(166, 0, 0, 0));
            final int width = Math.min(dp(920), Math.round(screen.widthPixels * 0.9f));  // the section list and the cards side by side
            final int height = Math.round(screen.heightPixels * (low ? 0.95f : 0.92f));
            backdrop.addView(window, new android.widget.FrameLayout.LayoutParams(width, height,
                    android.view.Gravity.CENTER));
            backdrop.setOnClickListener(v -> close());  // a tap beside the window resumes, as DefJam's
            window.setClickable(true);

            dialog = new PadDialog(a, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
            dialog.setContentView(backdrop);
            final android.view.Window w = dialog.getWindow();
            if (w != null) {
                w.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
                w.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT,
                        android.view.WindowManager.LayoutParams.MATCH_PARENT);
            }
            dialog.setOnShowListener(d -> SystemBars.hide(w));
            dialog.setOnCancelListener(d -> resumeFromMenu());
            dialog.setOnDismissListener(d -> hideSystemBars());
            select(SettingsMenu.QUICK);  // 1.0.8: the menu opens on Quick
        }

        void show() { dialog.show(); }

        /** Made again around the same section (the game stays paused): a new language, or a turn. */
        private void remake() {
            if (!dialog.isShowing()) return;
            final int open = menu.section();
            dialog.dismiss();
            final PauseMenu again = new PauseMenu(inSession);
            again.select(open);
            pauseMenu = again;
            again.show();
        }

        /** A turn while open (Screen Orientation chosen here): the window is made for the new shape. */
        void turned(boolean portrait) {
            if (portrait != iconTabs) tabs.post(this::remake);
        }

        /** Its section drawn again with what changed meanwhile (a touch skin imported), while it is open. */
        void refresh() {
            if (dialog.isShowing()) menu.show(menu.section());
        }

        private void close() {
            dialog.dismiss();
            resumeFromMenu();
        }

        /** A footer button: a pill, the primary one (Resume) filled in the accent. */
        private android.widget.TextView action(String label, boolean primary, android.view.View.OnClickListener onClick) {
            final android.widget.TextView button = Ui.chip(GameActivity.this, label, primary, true, onClick);
            button.setPadding(dp(16), 0, dp(16), 0);
            button.setMinWidth(dp(84));
            button.setContentDescription(label);
            return button;
        }

        private android.widget.LinearLayout.LayoutParams actionParams() {
            // At least 84 dp, wider when the label needs it ("Mulai Ulang"): the note beside them shrinks.
            final android.widget.LinearLayout.LayoutParams params = new android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, dp(38));
            params.leftMargin = dp(8);
            return params;
        }

        /** The section list: icon and name, the open one lit in the accent with a bar at its edge. */
        private void select(int section) {
            menu.show(section);
            rowsScroll.scrollTo(0, 0);
            if (title != null) title.setText(iconTabs ? SettingsMenu.name(section) : Tr.t("Settings"));
            tabs.removeAllViews();
            for (int id : sections) {
                final boolean open = id == section, enabled = !SettingsMenu.disabled(id);
                final android.widget.LinearLayout item = new android.widget.LinearLayout(GameActivity.this);
                item.setGravity(iconTabs ? android.view.Gravity.CENTER : android.view.Gravity.CENTER_VERTICAL);
                if (!iconTabs) item.setPadding(dp(12), 0, dp(10), 0);
                item.setBackground(open ? Ui.box(GameActivity.this, Ui.ACCENT_SUBTLE, 0, Ui.RADIUS_CONTROL)
                        : Ui.touchBox(GameActivity.this, 0x00000000, 0, Ui.RADIUS_CONTROL));
                final int tint = open ? Ui.ACCENT_PRESSED : SettingsMenu.risky(id) ? Ui.WARNING : Ui.SECONDARY;
                final int iconRes = SettingsMenu.icon(id);
                if (iconRes != 0) item.addView(Ui.icon(GameActivity.this, iconRes, tint, 18));
                if (iconTabs) item.setContentDescription(SettingsMenu.name(id));
                final android.widget.TextView name = Ui.text(GameActivity.this, SettingsMenu.name(id), 13.5f,
                        open ? Ui.TEXT : Ui.SECONDARY);
                name.setTypeface(open ? android.graphics.Typeface.DEFAULT_BOLD : Ui.MEDIUM);
                name.setSingleLine(true);
                name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                final android.widget.LinearLayout.LayoutParams nameParams = new android.widget.LinearLayout.LayoutParams(
                        0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                nameParams.leftMargin = dp(10);
                if (!iconTabs || iconRes == 0) item.addView(name, nameParams);
                if (!enabled) item.setAlpha(0.4f);
                if (enabled && !open) item.setOnClickListener(v -> select(id));
                final android.widget.LinearLayout.LayoutParams params = new android.widget.LinearLayout.LayoutParams(
                        android.widget.LinearLayout.LayoutParams.MATCH_PARENT, tabHeight);
                params.bottomMargin = tabGap;
                tabs.addView(item, params);
            }
        }

        /**
         * Every section in sight without scrolling: on a phone in landscape the window is short, so the
         * rows shrink (down to 30 dp) to fit `height`, the section list's own.
         */
        private void fitTabs(int height) {
            final int gap = height >= sections.length * dp(46) ? dp(4) : dp(2);
            final int fit = Math.max(dp(28), Math.min(dp(42), height / sections.length - gap));
            if (fit == tabHeight && gap == tabGap) return;
            tabHeight = fit;
            tabGap = gap;
            for (int i = 0; i < tabs.getChildCount(); ++i) {
                final android.view.View item = tabs.getChildAt(i);
                final android.widget.LinearLayout.LayoutParams params =
                        (android.widget.LinearLayout.LayoutParams) item.getLayoutParams();
                params.height = fit;
                params.bottomMargin = gap;
                item.setLayoutParams(params);
            }
        }
    }

    private void resumeFromMenu() {
        menuOpen = false;
        setMenuPause(false);
        showTouchControls();
    }

    private android.view.View line() {
        final android.view.View view = new android.view.View(this);
        view.setBackgroundColor(Ui.BORDER);
        return view;
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }
}
