package io.github.dezer04.sb3utage;

import android.app.ActivityManager;
import android.content.Context;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.util.Log;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * First-run settings picked from the phone, so a slow phone does not start at a render resolution
 * its GPU cannot hold and a fast one is not left at 1x. Only settings the player never changed are
 * set, and only once (AppSettings.applyDeviceProfile).
 *
 * <p>Tiers come from tester logs: Mali-G52 MC2 / G57 MP1 hold 60 fps only at 0.5-0.75x, G57 MC2 /
 * G615 MC2 hold 1-1.5x (then the CPU limits), Mali-G720 MC7 at 4x was GPU-bound but has room for 2x.
 * Frameskip goes on unless the fastest core reaches 3 GHz: every phone below that was CPU-bound in
 * crowded battles. GX Thread goes on (GX_THREAD).
 */
final class DeviceProfile {
    private static final String TAG = "Basara";

    /**
     * GX Thread on every phone, and where nothing is stored (AppSettings.gxThread): the game's own CPU work limits battles,
     * and GX Thread takes the graphics work off its thread (tester report, Infinix X6882, 2026-11-22). Recommended.java
     * names it when the player turned it off.
     */
    static final boolean GX_THREAD = true;

    private DeviceProfile() {}

    /** Runs the profiles this install has not had yet; true when the Low-End preset was just applied. */
    static boolean applyOnce(Context context, AppSettings settings) {
        settings.upgradeLowEnd();
        final boolean first = settings.needsDeviceProfile();
        final int maxMhz = maxCpuMhz();
        final boolean cpuBound = maxMhz <= 0 || maxMhz < 3000;
        if (!first && !settings.needsLowEndProfile()) return false;
        final String gpu = gpuName();
        settings.setGpuName(gpu);
        final long ramMb = ramMb(context);
        float scale = scaleFor(gpu);
        if (ramMb > 0 && ramMb < 4608) scale = Math.min(scale, 0.75f);
        final boolean frameskip = cpuBound;
        if (first) {
            settings.applyDeviceProfile(scale, frameskip, GX_THREAD);
            Log.i(TAG, "device profile: gpu '" + gpu + "', cpu max " + maxMhz + " MHz, ram " + ramMb
                    + " MB -> resolution " + scale + "x, frameskip " + frameskip + ", gx thread " + GX_THREAD);
        }
        settings.markLowEndProfile();
        if (!lowEnd(context, gpu, ramMb)) return false;
        // Only what the player never changed: a key never written, or still holding the first
        // profile's own pick (which wrote resolution_scale and frameskip without the player).
        final java.util.Map<String, Object> values = lowEndValues(gpu);
        final java.util.Iterator<java.util.Map.Entry<String, Object>> it = values.entrySet().iterator();
        final AppSettings now = new AppSettings(context);
        while (it.hasNext()) {
            final String key = it.next().getKey();
            if (!now.has(key)) continue;
            if (key.equals("resolution_scale") && Math.abs(now.resolutionScale() - scale) < 0.01f) continue;
            if (key.equals("frameskip") && now.frameskip() == frameskip) continue;
            it.remove();
        }
        if (values.isEmpty()) return false;
        now.applyLowEnd(values, AppSettings.PRESET_LOW);
        Log.i(TAG, "device profile 2: low-end phone, preset " + values.keySet());
        return true;
    }

    /**
     * A kind of phone, for Settings > Recommended for This Phone (Recommended.java, 1.0.9): what 172 player logs
     * (2026-12-02) showed each kind holding in crowded battles. Weak phones were held back by their CPU (an OPPO A54
     * or A16, PowerVR GE8320 with eight 2.3 GHz A53 cores: 18-29 fps), and their players had raised settings above
     * the device profile (Camera Distance 2x, 1.5x 3D Resolution, Dynamic Resolution and the FPS Limit off).
     *
     * <p>A phone belongs to the first class whose GPU scale (classScale), fastest core or RAM it is at or under; the
     * rest is what that class is recommended. Nothing is changed without the player's tap.
     */
    static final class PhoneClass {
        final String name;           // English, through Tr.t where shown
        final float gpuScaleAtMost;  // in the class when classScale(gpu) is at most this...
        final int cpuMhzBelow;       // ...or the fastest core's top clock is below this (an unreadable clock never counts)...
        final int ramMbBelow;        // ...or the RAM Android reports is below this
        final float resolution;      // 3D Resolution at most (and at most scaleFor's pick)
        final int fpsLimit;          // FPS Limit at most (60: none)
        final boolean dynamicResolution;  // true: recommended on (false: no recommendation)
        final int cameraDistance;    // Camera Distance at most (AppSettings.CAMERA_DISTANCES index)
        final boolean widerViewOff;  // true: Wider View (Hor+) recommended off

        PhoneClass(String name, float gpuScaleAtMost, int cpuMhzBelow, int ramMbBelow, float resolution, int fpsLimit,
                   boolean dynamicResolution, int cameraDistance, boolean widerViewOff) {
            this.name = name;
            this.gpuScaleAtMost = gpuScaleAtMost;
            this.cpuMhzBelow = cpuMhzBelow;
            this.ramMbBelow = ramMbBelow;
            this.resolution = resolution;
            this.fpsLimit = fpsLimit;
            this.dynamicResolution = dynamicResolution;
            this.cameraDistance = cameraDistance;
            this.widerViewOff = widerViewOff;
        }

        /** Entry-level and low-end: a setting raised above the recommendation gets a short warning. */
        boolean weak() { return fpsLimit <= 30; }
    }

    /**
     * Entry-level: the A54/A16 kind (PowerVR GE8320, Mali-G52 MC2, Mali-T), a CPU under 2.1 GHz, or under 3.5 GB.
     * Low-end: Adreno 610-620, Mali-G57 MP1, PowerVR B-Series, a CPU under 2.3 GHz (Helio G99, Dimensity 700), under
     * 5 GB, or Android's low-RAM flag. Mid-range: a GPU scaleFor gives 1x, or a CPU under 3 GHz (where the device
     * profile turns frameskip on). High-end: the rest.
     */
    static final PhoneClass[] PHONE_CLASSES = {
        new PhoneClass("Entry-level phone", 0.5f, 2100, 3500, 0.5f, 30, true, 0, true),
        new PhoneClass("Low-end phone", 0.75f, 2300, 5000, 0.75f, 30, true, 1, true),
        new PhoneClass("Mid-range phone", 1f, 3000, 0, 1f, 60, true, 2, false),
        new PhoneClass("High-end phone", Float.MAX_VALUE, 0, 0, 4f, 60, false, 3, false),
    };

    /** scaleFor, with PowerVR's B-Series (BXM, BXE) at 0.75x: its GPU is far stronger than the GE8320's. */
    static float classScale(String gpu) {
        final String g = gpu == null ? "" : gpu.toLowerCase(Locale.ROOT);
        if (g.contains("powervr") && (g.contains("b-series") || g.contains("bxm") || g.contains("bxe"))) return 0.75f;
        return scaleFor(gpu);
    }

    /** The phone's class: the first of PHONE_CLASSES it falls in by GPU, fastest core or RAM. */
    static PhoneClass phoneClass(String gpu, int cpuMhz, long ramMb, boolean lowRamDevice) {
        final float scale = classScale(gpu);
        for (int i = 0; i < PHONE_CLASSES.length - 1; ++i) {
            final PhoneClass c = PHONE_CLASSES[i];
            if (scale <= c.gpuScaleAtMost || (cpuMhz > 0 && cpuMhz < c.cpuMhzBelow)
                    || (ramMb > 0 && ramMb < c.ramMbBelow) || (lowRamDevice && i == 1)) {
                return c;
            }
        }
        return PHONE_CLASSES[PHONE_CLASSES.length - 1];
    }

    /**
     * A phone the Low-End preset is for, low and mid-low: a budget GPU (the first profile's 0.75x or
     * lower: Adreno 505..620, Mali G52 / G57 MP1, PowerVR), a mid-low one (midLowGpu), Android's
     * low-RAM flag, fewer than 6 cores, or a 4 GB phone (under 5 GB reported).
     */
    static boolean lowEnd(Context context, AppSettings settings) {
        return lowEnd(context, settings.gpuName(), ramMb(context));
    }

    static boolean lowEnd(Context context, String gpu, long ramMb) {
        final ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        return scaleFor(gpu) <= 0.75f || midLowGpu(gpu) || (am != null && am.isLowRamDevice())
                || Runtime.getRuntime().availableProcessors() < 6 || (ramMb > 0 && ramMb < 5000);
    }

    /**
     * A GPU that holds 60 fps at 1x in plain battles but drops in the heaviest effects (Basara arts:
     * Helio G99 / Mali-G57 MC2 went to 24 fps): Adreno 630..639, and Mali Valhalla G57/G68/G77/G78
     * with up to 3 cores.
     */
    static boolean midLowGpu(String gpu) {
        final String g = gpu == null ? "" : gpu.toLowerCase(Locale.ROOT);
        Matcher m = Pattern.compile("adreno[^0-9]*(\\d{3})").matcher(g);
        if (m.find()) {
            final int model = Integer.parseInt(m.group(1));
            return model >= 630 && model < 640;
        }
        m = Pattern.compile("mali-g(\\d+)").matcher(g);
        if (m.find()) {
            final int model = Integer.parseInt(m.group(1));
            final Matcher c = Pattern.compile("m[cp](\\d+)").matcher(g);
            final int cores = c.find() ? Integer.parseInt(c.group(1)) : 1;
            return model < 100 && cores <= 3;
        }
        return false;
    }

    /**
     * What the Low-End preset sets: a 480-line surface the screen stretches, render at the same 480
     * lines (0.5x on the weakest GPUs), no extra texture or upscaling work, frameskip and dynamic
     * resolution to hold speed. V-Sync stays as it is: off, frames reach the screen out of step with
     * its refresh and motion stutters even at 60 fps (tested on a Redmi, Adreno 618).
     */
    static java.util.Map<String, Object> lowEndValues(String gpu) { return lowEndValues(gpu, AppSettings.PRESET_LOW); }

    /**
     * The presets (AppSettings.PRESET_*), tuned with Utage on a Poco X6 (Adreno 710): battles are bound
     * by the game's CPU work at about 25 fps whatever the resolution, so the low ones steady the frame
     * pacing (30 FPS Lock) and lighten the GPU for menus, cutscenes and the heaviest effects, and the high
     * ones spend the GPU headroom on sharpness. Frameskip Auto in every one keeps the game at full speed,
     * and GX Thread is on in every one.
     * Extreme Low: 360p display, 0.5x render, fewer effects, 30 FPS Lock, dynamic resolution, default camera.
     * Low: 480p, 0.75x (0.5x on the weakest GPUs), 30 FPS Lock, dynamic resolution, default camera.
     * Default: 720p, 1x (0.75x on the weakest GPUs), FSR Light, sharp textures.
     * Medium: the screen's own resolution, 1.5x, FSR Light, sharp textures.
     * High: the screen's own resolution, 2x, FSR Full, sharpest textures, HD Textures.
     */
    static java.util.Map<String, Object> lowEndValues(String gpu, int level) {
        final java.util.Map<String, Object> v = new java.util.LinkedHashMap<>();
        final boolean weakest = scaleFor(gpu) <= 0.5f;
        final boolean low = level <= AppSettings.PRESET_LOW;
        switch (level) {
            case AppSettings.PRESET_EXTREME_LOW:
                v.put("display_lines", 360);
                v.put("resolution_scale", 0.5f);
                break;
            case AppSettings.PRESET_LOW:
                v.put("display_lines", 480);
                v.put("resolution_scale", weakest ? 0.5f : 0.75f);
                break;
            case AppSettings.PRESET_MEDIUM:
                v.put("display_lines", 0);
                v.put("resolution_scale", 1.5f);
                break;
            case AppSettings.PRESET_HIGH:
                v.put("display_lines", 0);
                v.put("resolution_scale", 2f);
                break;
            default:
                v.put("display_lines", 720);
                v.put("resolution_scale", weakest ? 0.75f : 1f);
                break;
        }
        v.put("texture_filter", low ? 0 : level == AppSettings.PRESET_HIGH ? 2 : 1);
        v.put("fsr_on", !low);
        if (!low) v.put("upscaler", level == AppSettings.PRESET_HIGH ? 1 : 0);
        v.put("frameskip", true);
        v.put("fps_lock_30", low);
        v.put("fps_limit", low ? 30 : 60);
        v.put("dynamic_resolution", low);
        v.put("hd_textures", level == AppSettings.PRESET_HIGH ? 1 : 0);
        // Texture Size for mods and Full Indo + Sin-Nohara Textures: their larger images cost a weak GPU
        // (Mali-G57 MC2: about half the frame rate at 1.5x with them on), so the low presets keep them at
        // the game's own size, the middle ones at 2x, and High as the files are.
        v.put("texture_scale", low ? 1 : level == AppSettings.PRESET_HIGH ? 0 : 2);
        // Fill Screen's Hor+ view wakes the soldiers at the sides: more game-thread work, which the low
        // presets keep for the frame rate.
        v.put("real_widescreen", !low);
        v.put("reduce_effects", level == AppSettings.PRESET_EXTREME_LOW);
        // Fog stays on in every preset: Disable Fog builds every shader again without it, and a player
        // switching presets prewarmed both sets at every start (2223 pipelines instead of about 1100).
        v.put("disable_fog", false);
        // GX Thread in every preset: the game's CPU work is the limit in battle and GX Thread takes the
        // graphics work (5-10 ms a frame) off the game's thread (Infinix X6882: 25-36 fps against 19-29).
        v.put("gx_thread", GX_THREAD);
        if (low) {
            // The camera where the game has it: a farther one brings more soldiers and scenery into every frame, and
            // the players of such phones had it at 2x. The other presets leave it alone.
            v.put("camera_distance", 0);
            // The overlay on with only the FPS counter, so a slow phone's player sees what the preset
            // gives; not held, it can be turned off or changed by hand.
            v.put("show_fps", true);
            v.put("overlay_items", AppSettings.OVERLAY_FPS);
            v.put("frame_graph", false);
        }
        return v;
    }

    /**
     * Adreno 5xx on Android 10 or older: its 2020 Vulkan driver loses the device on the game's first
     * screens, so the game runs Dawn's OpenGL ES backend there. Android 11 and later never match.
     */
    static boolean oldAdreno5(String gpu) {
        if (android.os.Build.VERSION.SDK_INT >= 30 || gpu == null) return false;
        return Pattern.compile("adreno[^0-9]*5\\d\\d").matcher(gpu.toLowerCase(Locale.ROOT)).find();
    }

    /**
     * PowerVR (any Android version): Dawn refuses its proprietary Vulkan driver at the core level and
     * shows a black screen at the compatibility level, so the game starts aurora's own Vulkan backend
     * (tier 0: render passes and fences) first, with Dawn after it.
     */
    /** Adreno 610 (Snapdragon 662/665/680): Turnip draws it broken in tiles (GpuDrivers.applyToGame). */
    static boolean adreno610(String gpu) {
        return gpu != null && gpu.contains("Adreno (TM) 610");
    }

    static boolean powerVr(String gpu) {
        return gpu != null && gpu.toLowerCase(Locale.ROOT).contains("powervr");
    }

    /** Render scale for a GL_RENDERER string; 1x when the GPU is unknown. */
    static float scaleFor(String gpu) {
        final String g = gpu == null ? "" : gpu.toLowerCase(Locale.ROOT);
        Matcher m = Pattern.compile("adreno[^0-9]*(\\d{3})").matcher(g);
        if (m.find()) {
            final int model = Integer.parseInt(m.group(1));
            if (model >= 730) return 2f;          // 8 Gen 2 and newer
            if (model >= 650) return 1.5f;        // 865 / 888 / 7+ Gen 2 class
            if (model >= 630) return 1f;          // 845 / 855 / 778G class
            // Adreno 618/619/620 (720G, 732G, 750G): measured on a 732G, 1x keeps the render worker
            // at ~20 ms a battle frame (35 fps); 0.75x brings it to ~8 ms (57 fps).
            return 0.75f;                         // 505..616: budget Snapdragons
        }
        if (g.contains("immortalis") || g.contains("xclipse")) return 2f;
        m = Pattern.compile("mali-g(\\d+)").matcher(g);
        if (m.find()) {
            final int model = Integer.parseInt(m.group(1));
            final Matcher c = Pattern.compile("m[cp](\\d+)").matcher(g);
            final int cores = c.find() ? Integer.parseInt(c.group(1)) : 1;
            final boolean valhallaOrNewer = model == 57 || model == 68 || model == 77 || model == 78
                    || model >= 310;              // G57, G68, G77, G78, G310, G510, G610, G615, G710...
            if (!valhallaOrNewer) {                                 // G31/G51/G52/G71/G72/G76
                return cores >= 6 ? 1f : cores >= 3 ? 0.75f : 0.5f; // G52 MC2 (G81): 60 fps at 0.5x
            }
            if (model >= 700 && cores >= 6) return 2f;              // G710 MC10, G715, G720 MC7, G925
            if (cores >= 3 || model >= 600) return 1f;              // G57 MC3, G68 MC4, G610/G615
            return model == 57 && cores <= 1 ? 0.75f : 1f;          // G57 MP1 (itel) vs MC2 (G99)
        }
        if (g.contains("mali-t") || g.contains("powervr") || g.contains("ge8")) return 0.5f;
        return 1f;
    }

    /** GL_RENDERER from a throwaway 1x1 pbuffer context; "" when EGL is not available. */
    static String gpuName() {
        EGLDisplay display = EGL14.EGL_NO_DISPLAY;
        EGLContext ctx = EGL14.EGL_NO_CONTEXT;
        EGLSurface surface = EGL14.EGL_NO_SURFACE;
        try {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            final int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) return "";
            final int[] attribs = {EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE};
            final EGLConfig[] configs = new EGLConfig[1];
            final int[] count = new int[1];
            if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) || count[0] == 0) return "";
            ctx = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                    new int[] {EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE}, 0);
            surface = EGL14.eglCreatePbufferSurface(display, configs[0],
                    new int[] {EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE}, 0);
            if (!EGL14.eglMakeCurrent(display, surface, surface, ctx)) return "";
            final String name = GLES20.glGetString(GLES20.GL_RENDERER);
            return name != null ? name : "";
        } catch (RuntimeException e) {
            Log.w(TAG, "GPU name query failed", e);
            return "";
        } finally {
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface);
                if (ctx != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, ctx);
                EGL14.eglTerminate(display);
            }
        }
    }

    /** The fastest core's top clock, from cpufreq; 0 when unreadable. */
    static int maxCpuMhz() {
        int best = 0;
        for (int i = 0; i < 16; ++i) {
            final File f = new File("/sys/devices/system/cpu/cpu" + i + "/cpufreq/cpuinfo_max_freq");
            if (!f.isFile()) continue;
            try {
                final String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.US_ASCII).trim();
                best = Math.max(best, Integer.parseInt(text) / 1000);
            } catch (Exception ignored) {
            }
        }
        return best;
    }

    static long ramMb(Context context) {
        final ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return 0;
        final ActivityManager.MemoryInfo info = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(info);
        return info.totalMem / (1024 * 1024);
    }
}
