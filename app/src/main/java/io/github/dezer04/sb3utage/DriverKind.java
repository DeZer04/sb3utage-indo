package io.github.dezer04.sb3utage;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Which GPUs a player's driver package is made for, by the name in its meta.json and its library. Pure Java
 * (tools/driver/DriverKindTest.java).
 */
final class DriverKind {
    static final String ADRENO = "Adreno", MALI = "Mali";

    // Mesa's Turnip (libvulkan_freedreno.so, vulkan.turnip.so) and Qualcomm's own (vulkan.adreno.so, vulkan.ad07xx.so).
    private static final Pattern FOR_ADRENO = Pattern.compile("turnip|freedreno|adreno|qualcomm|vulkan\\.ad\\d");
    private static final Pattern FOR_MALI = Pattern.compile("(^|[^a-z])mali");  // malisx2, vulkan.mali.so; not "normalized"

    private DriverKind() {}

    /** ADRENO, MALI, or null when neither the name nor the library tells (or they tell both). */
    static String of(String name, String library) {
        final String text = (name + "\n" + library).toLowerCase(Locale.ROOT);
        final boolean adreno = FOR_ADRENO.matcher(text).find(), mali = FOR_MALI.matcher(text).find();
        return adreno == mali ? null : adreno ? ADRENO : MALI;
    }

    /** What a package is made for when this phone's GPU (GL_RENDERER) is known to be another; else null. */
    static String other(String name, String library, String gpu) {
        final String kind = of(name, library), here = gpu == null ? "" : gpu.toLowerCase(Locale.ROOT);
        if (kind == null || here.trim().isEmpty()) return null;
        return here.contains(kind.toLowerCase(Locale.ROOT)) || kind.equals(MALI) && here.contains("immortalis") ? null : kind;
    }
}
