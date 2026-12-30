package org.libsdl.app;

/**
 * SB3Utage: which input devices the game takes for a gamepad, from what Android says of them (SDLControllerManager asks). Pure
 * Java, so that the devices of players' logs can be tested (tools/gamepad/PadRuleTest.java).
 */
public final class PadRule {
    // android.view.InputDevice's sources
    static final int KEYBOARD = 0x00000101, GAMEPAD = 0x00000401, MOUSE = 0x00002002, TRACKBALL = 0x00010004,
            MOUSE_RELATIVE = 0x00020004, TOUCHPAD = 0x00100008, CLASS_JOYSTICK = 0x00000010;

    /** A device. The two about keys ask the system: only looked at where the rest leaves it open. */
    interface Device {
        String name();
        int sources();
        boolean external();
        /** A keyboard to type on. */
        boolean alphabetic();
        /** X and Y of a joystick, each reaching as far to one side as to the other (stickAxis). */
        boolean stick();
        boolean hasAB();
        /** The generic BUTTON_1 and BUTTON_2. */
        boolean has12();
    }

    private PadRule() {}

    private static boolean is(int sources, int source) { return (sources & source) == source; }

    /** One axis of a stick: -1 to 1. A trigger, or a receiver's volume axis, goes one way only. */
    static boolean stickAxis(float min, float max) {
        return min < 0 && max > 0 && Math.abs(min + max) <= 0.1f * (max - min);
    }

    /**
     * A mouse, a touchpad or a keyboard to type on that also says "joystick": the receiver of a wireless mouse ("YICHIP 2.4G
     * Receiver Mouse", 3151:3020, one joystick axis and BUTTON_1 to 16) took player 1 on a Galaxy S21 Ultra, and the
     * player's PlayStation pad beside it did nothing. A pad can be a mouse too (the touchpad of a DualShock 4) or a keyboard
     * by its merged name ("Gamepad Keyboard", 1949:0402): those have A and B, or a stick where hasKeys hides the buttons.
     */
    static boolean pretender(Device d) {
        final int s = d.sources();
        final boolean other = is(s, MOUSE) || is(s, MOUSE_RELATIVE) || is(s, TRACKBALL) || is(s, TOUCHPAD)
                || is(s, KEYBOARD) && d.alphabetic();
        return other && !d.stick() && !d.hasAB();
    }

    /**
     * A pad that Android lists only as a keyboard (cheap Bluetooth pads and PS3 clones in their "Android" or keyboard mode):
     * external, not to type on, with the face buttons or the generic ones.
     */
    static boolean keyboardPad(Device d) {
        return d.external() && is(d.sources(), KEYBOARD) && !d.alphabetic() && (d.hasAB() || d.has12());
    }

    /**
     * Sticks, gamepad buttons, or a keyboard-mode pad's buttons. A D-pad alone doesn't count: the media-key part of a pad or
     * of earphones ("GamePadPlus V3 Consumer Control", "Glass5+ Consumer Control" in Infinix logs) has menu arrows and a
     * select key, which SDL made a gamepad in player 1's port. Such a part has no sticks. Some pads are one device under that
     * name, sticks and all ("Gamepad Consumer Control", 1949:0402, eight axes, on an OPPO A16): 1.0.7.1 left those out and the
     * game never saw them. Inside the phone it is things like a fingerprint sensor's swipe keys.
     */
    static boolean gamepad(Device d) {
        final int s = d.sources();
        final String name = d.name();
        if (name != null && (name.endsWith("Consumer Control") || name.endsWith("System Control")) && (s & CLASS_JOYSTICK) == 0) {
            return false;
        }
        if (pretender(d)) return false;
        return (s & CLASS_JOYSTICK) != 0 || is(s, GAMEPAD) || keyboardPad(d);
    }

    /**
     * Surely one to play with: sticks and face buttons. The touch controls go as soon as such a pad is there; one that hides
     * its buttons from hasKeys, or a phone's own sensor that says "gamepad" (uinput-goodix), has to be used first (used).
     */
    static boolean sure(Device d) { return gamepad(d) && d.stick() && (d.hasAB() || d.has12()); }

    /** Whether arrows, Back or a stick of this gamepad are a player's: such a sensor sends arrows when it is stroked. */
    static boolean used(Device d) { return gamepad(d) && (d.stick() || d.hasAB() || d.has12()); }
}
