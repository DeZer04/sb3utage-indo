package io.github.dezer04.sb3utage;

import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * One orientation's touch layout as the settings keep it: "key=x,y,size;..." with the centre as fractions of the screen and
 * the size as a multiple of the default, then "off=key,key" for the controls that are switched off. "" is the default one. An
 * app from before the switches passes over the "off" part. Read without trust: a layout may come with a shared skin. Pure Java
 * (tools/touch/TouchLayoutTest.java).
 */
final class TouchLayout {
    /** The controls, by the names the layout and the editor use. */
    static final List<String> KEYS = List.of("lstick", "rstick", "pad", "A", "B", "X", "Y", "L", "ZL", "R", "ZR",
            "LX", "LB", "minus", "menu", "plus", "zoom", "lock", "rec", "ougi_switch", "kai", "page_back", "page_next");
    /** All four face buttons as one: only read, from layouts of the first versions. */
    static final String FACE = "face";
    /** A control's size, as a multiple of its default: the player picks anything in between. */
    static final float MIN_SCALE = 0.5f, MAX_SCALE = 2f;
    private static final String OFF = "off";

    /** key -> {centre x / width, centre y / height, size}. */
    final Map<String, float[]> places = new LinkedHashMap<>();
    final Set<String> off = new LinkedHashSet<>();

    static TouchLayout parse(String text) {
        final TouchLayout out = new TouchLayout();
        if (text == null) return out;
        for (String entry : text.split(";")) {
            final int eq = entry.indexOf('=');
            if (eq <= 0) continue;
            final String key = entry.substring(0, eq);
            final String[] v = entry.substring(eq + 1).split(",");
            if (key.equals(OFF)) {
                for (String k : v) if (KEYS.contains(k)) out.off.add(k);
            } else if (v.length == 3) {
                try {
                    out.place(key, Float.parseFloat(v[0]), Float.parseFloat(v[1]), Float.parseFloat(v[2]));
                } catch (NumberFormatException ignored) {
                    // a damaged entry keeps its default place
                }
            }
        }
        return out;
    }

    /** Puts a control somewhere on the screen; false, and nothing changes, for a key or numbers that can't be one. */
    boolean place(String key, float x, float y, float size) {
        if (!KEYS.contains(key) && !key.equals(FACE)) return false;
        if (!(x >= 0f && x <= 1f && y >= 0f && y <= 1f) || !(size > 0f && size <= 100f)) return false;  // NaN fails too
        places.put(key, new float[] {x, y, clampScale(size)});
        return true;
    }

    static float clampScale(float s) { return Math.max(MIN_SCALE, Math.min(MAX_SCALE, s)); }

    /** As parse takes it, "" for the default layout. */
    String text() {
        final StringBuilder out = new StringBuilder();
        for (Map.Entry<String, float[]> e : places.entrySet()) {
            final float[] v = e.getValue();
            out.append(out.length() > 0 ? ";" : "").append(e.getKey()).append('=')
                    .append(String.format(Locale.ROOT, "%.4f,%.4f,%.3f", v[0], v[1], v[2]));
        }
        if (!off.isEmpty()) out.append(out.length() > 0 ? ";" : "").append(OFF).append('=').append(String.join(",", off));
        return out.toString();
    }

    /** `text` with a control switched on or off, everything else as it was. */
    static String with(String text, String key, boolean on) {
        final TouchLayout layout = parse(text);
        if (on) layout.off.remove(key);
        else if (KEYS.contains(key)) layout.off.add(key);
        return layout.text();
    }

    static TouchLayout of(Map<String, float[]> places, Collection<String> off) {
        final TouchLayout out = new TouchLayout();
        out.places.putAll(places);
        out.off.addAll(off);
        return out;
    }
}
