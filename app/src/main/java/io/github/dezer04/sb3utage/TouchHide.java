package io.github.dezer04.sb3utage;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Whether the touch controls are out of the way because a gamepad plays (Settings > Controls > Hide with a Gamepad): from the
 * moment one is there or is used, until the screen is touched or the last one is gone. The layout editor shows them always
 * (TouchControlsView.showsControls). Pure Java (tools/gamepad/TouchHideTest.java); everything on the UI thread.
 */
final class TouchHide {
    /** A stick or trigger counts as used from OUT on, and again only after it was back inside BACK: a drifting one never. */
    static final float OUT = 0.5f, BACK = 0.3f;

    /** android.view.MotionEvent's X, Y, HAT_X, HAT_Y, Z, RX, RY, RZ, LTRIGGER, RTRIGGER, GAS, BRAKE. */
    static final int[] AXES = {0, 1, 15, 16, 11, 12, 13, 14, 17, 18, 22, 23};
    /** The first of AXES are centred whenever nobody touches them; the others can rest at an end (a trigger at -1). */
    private static final int CENTRED = 4;

    private static final class Pad {
        boolean plays;  // surely a gamepad, or it was used
        final boolean[] seen = new boolean[AXES.length], out = new boolean[AXES.length];
    }

    private final Map<Integer, Pad> pads = new HashMap<>();
    private boolean hidden;

    boolean hidden() { return hidden; }

    /**
     * Whether the touch controls show, with the settings: Touch Controls, Hide with a Gamepad, Gamepad Plays Player 2.
     * `online`: in a co-op room, where touch and gamepad are the same player whatever the last one says (virtual_remote.cpp).
     */
    boolean shows(boolean controls, boolean hide, boolean gamepadIsPlayer2, boolean online) {
        return controls && !(hidden && hide && (!gamepadIsPlayer2 || online));
    }

    /** A gamepad is there that is one. */
    boolean any() {
        for (Pad pad : pads.values()) {
            if (pad.plays) return true;
        }
        return false;
    }

    /**
     * A gamepad is there. `sure`: sticks and face buttons (PadRule.sure). A device that only says it is one, like some
     * fingerprint sensors, takes the controls away from nobody before it is used.
     */
    void added(int id, boolean sure) {
        final Pad pad = pads.computeIfAbsent(id, i -> new Pad());
        if (!sure || pad.plays) return;  // known already: Android tells of a device again when its keyboard layout changes
        pad.plays = true;
        hidden = true;
    }

    void removed(int id) {
        if (pads.remove(id) != null) afterRemoval();
    }

    /** The gamepads there are now (id, sure): at the start, and back on the screen, where some came or went unheard. */
    void sync(Map<Integer, Boolean> now) {
        boolean gone = false;
        for (final Iterator<Integer> it = pads.keySet().iterator(); it.hasNext(); ) {
            final int id = it.next();
            if (id < 0 || now.containsKey(id)) continue;
            it.remove();
            gone = true;
        }
        if (gone) afterRemoval();
        for (Map.Entry<Integer, Boolean> pad : now.entrySet()) added(pad.getKey(), pad.getValue());
    }

    private void afterRemoval() { hidden = hidden && any(); }

    /** A gamepad's button. id under 0: no device behind it (a phone's game mode passing a pad on), so nothing tells when it goes. */
    void button(int id) {
        if (id >= 0) pads.computeIfAbsent(id, i -> new Pad()).plays = true;
        hidden = true;
    }

    /** Where a gamepad's axes are (in AXES' order); true when a player has just moved one. */
    boolean axes(int id, float[] values) {
        final Pad pad = pads.computeIfAbsent(id, i -> new Pad());
        boolean used = false;
        for (int i = 0; i < AXES.length; ++i) {
            final float value = Math.abs(values[i]);
            if (pad.out[i] ? value <= BACK : value >= OUT) {
                pad.out[i] = !pad.out[i];
                used |= pad.out[i] && (pad.seen[i] || i < CENTRED);
            }
            pad.seen[i] = true;
        }
        if (used) button(id);
        return used;
    }

    void touched() { hidden = false; }
}
