package io.github.dezer04.sb3utage;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Quick Save and Quick Load on a gamepad: SELECT held and R1, SELECT held and L1, or a button of their own (Gamepad Buttons).
 * A load costs the progress since the save, so it wants the buttons held for HOLD_MS; a save is made at once.
 *
 * <p>While a combination is on, the game hears of SELECT only once it is let go alone (Host.select): its taunt comes with the
 * press, and a combination must not taunt. What a combination used never reaches the game, neither press nor release. Buttons
 * by their SDL names (GamepadButtons.keySource). Pure Java (tools/gamepad/PadQuickTest.java); everything on the UI thread.
 */
final class PadQuick {
    /** A setting: the combination, nothing at all, or else the button's name. */
    static final String COMBINATION = "", OFF = "off";
    static final String SELECT = "back", SAVE_WITH = "rightshoulder", LOAD_WITH = "leftshoulder";
    static final long HOLD_MS = 500;
    /** Buttons that can come as an axis, which the game gets anyway: none of them can be the held SELECT. */
    static final List<String> AXES = Arrays.asList("lefttrigger", "righttrigger", "dpup", "dpdown", "dpleft", "dpright");
    /** An axis as a button: down from here, up again from there. */
    private static final float DOWN = 0.6f, UP = 0.4f;

    interface Host {
        void save();
        /** Whether a load can start now; it says why not itself. */
        boolean canLoad();
        /** The load begins once this was held for HOLD_MS: call timeUp() then, unless stopHold() comes before. */
        void startHold();
        /** No load after all: let go too early, the pad is gone, or the buttons went to another window. */
        void stopHold();
        void load();
        /** SELECT was pressed and let go alone: `press`, as key() was given it, is the game's now, and its release. */
        void select(Object press);
        /** SELECT is part of a combination: holding it opens no menu. */
        void combined(int device);
    }

    private static final class Pad {
        Object select;                             // SELECT's press while it is down and kept from the game
        boolean combined;                          // ... and it was used
        final Set<String> kept = new HashSet<>();  // down, and the game was not told
        final Set<String> axes = new HashSet<>();  // down as an axis
    }

    private final Host host;
    private final Map<Integer, Pad> pads = new HashMap<>();
    private String save = OFF, load = OFF;
    private Map<String, String> map = new HashMap<>();
    private int holdPad;
    private String holdButton;  // the button of the load that is being held, null: none
    private boolean holdSelect;

    PadQuick(Host host) { this.host = host; }

    /** The two settings, and the game's own buttons (GamepadButtons.parse: "minus" is SELECT). */
    void set(String save, String load, Map<String, String> map) {
        if (save.equals(this.save) && load.equals(this.load) && map.equals(this.map)) return;
        reset();
        this.save = save;
        this.load = load;
        this.map = new HashMap<>(map);
    }

    /** With this map some button of a gamepad can be SELECT held: Select itself, or the one that plays it. */
    static boolean canCombine(Map<String, String> map) {
        return select(map, SELECT, SELECT) || map.get("minus") != null && !AXES.contains(map.get("minus"));
    }

    private static boolean select(Map<String, String> map, String button, String place) {
        for (Map.Entry<String, String> entry : map.entrySet()) {
            if (entry.getValue() == null || entry.getKey().equals("minus")) continue;
            // It plays something that is held.
            if (entry.getValue().equals(button) || entry.getValue().equals(place)) return false;
        }
        final String own = map.get("minus");
        if (button.equals(own) || place.equals(own)) return !AXES.contains(own);
        return SELECT.equals(place);
    }

    private boolean isSelect(String button, String place) {
        return (COMBINATION.equals(save) || COMBINATION.equals(load)) && select(map, button, place);
    }

    /**
     * A gamepad's button. `button`: its own name; `place`: the one in its place on a pad with numbered buttons, else the same.
     * `event`: the key itself, for Host.select. True: the game doesn't get it.
     */
    boolean key(int device, String button, String place, boolean down, boolean repeat, boolean cancelled, Object event) {
        if (button == null) return false;
        final Pad pad = pads.computeIfAbsent(device, d -> new Pad());
        final boolean select = isSelect(button, place);
        if (!down) {
            endHold(device, button, select);
            if (select && pad.select != null) {
                final Object press = pad.select;
                pad.select = null;
                if (!pad.combined && !cancelled) host.select(press);
                return true;
            }
            return pad.kept.remove(button);
        }
        if (repeat) return pad.kept.contains(button) || select && pad.select != null;
        pad.kept.remove(button);  // a release that never came
        if (wants(button)) {
            pad.kept.add(button);
            if (!pad.axes.contains(button)) start(device, button, button.equals(save), false);  // a trigger comes as both
            return true;
        }
        if (select) {
            pad.select = event;
            pad.combined = false;
            return true;
        }
        if (pad.select == null) return false;
        final boolean saves = SAVE_WITH.equals(place) && COMBINATION.equals(save);
        if (!saves && !(LOAD_WITH.equals(place) && COMBINATION.equals(load))) return false;
        pad.combined = true;
        pad.kept.add(button);
        host.combined(device);
        start(device, button, saves, true);
        return true;
    }

    /** Quick Save or Quick Load has this button for itself: axis() has to hear of it. */
    boolean wants(String button) { return button.equals(save) || button.equals(load); }

    /** One of AXES, 0 to 1. The game may get it all the same: nothing of its own is on that button (GamepadButtons). */
    void axis(int device, String button, float value) {
        if (!wants(button)) return;
        final Pad pad = pads.computeIfAbsent(device, d -> new Pad());
        if (pad.axes.contains(button) ? value > UP : value < DOWN) return;
        if (pad.axes.remove(button)) {
            if (!pad.kept.contains(button)) endHold(device, button, false);
            return;
        }
        pad.axes.add(button);
        if (!pad.kept.contains(button)) start(device, button, button.equals(save), false);
    }

    private void start(int device, String button, boolean saves, boolean withSelect) {
        if (holdButton != null) return;  // a load is being held: a save now would take the place of what it loads
        if (saves) {
            host.save();
        } else if (host.canLoad()) {
            holdPad = device;
            holdButton = button;
            holdSelect = withSelect;
            host.startHold();
        }
    }

    private void endHold(int device, String button, boolean select) {
        if (device == holdPad && (button.equals(holdButton) || holdSelect && select)) stop();
    }

    private void stop() {
        if (holdButton == null) return;
        holdButton = null;
        host.stopHold();
    }

    /** HOLD_MS after startHold(). */
    void timeUp() {
        if (holdButton == null) return;
        holdButton = null;
        host.load();
    }

    /** A pad is gone: its releases never come. */
    void removed(int device) {
        pads.remove(device);
        if (device == holdPad) stop();
    }

    /** The buttons go to another window now (a menu, another app). */
    void reset() {
        pads.clear();
        stop();
    }
}
