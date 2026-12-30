package org.libsdl.app;

/**
 * Which devices are gamepads (PadRule), with the devices of players' logs (device.txt, "joystick added" lines) and the cases the
 * rule has met before. Run by gamepad_test.sh.
 */
public final class PadRuleTest {
    private static int all, bad;

    private static final int K = PadRule.KEYBOARD, G = PadRule.GAMEPAD, M = PadRule.MOUSE, J = 0x01000010, D = 0x00000201, T = PadRule.TOUCHPAD;

    /** `has`: t alphabetic, s stick, a A and B, n BUTTON_1 and 2, i built in. `asked` counts the questions to the system. */
    private static final class Dev implements PadRule.Device {
        final String name, has;
        final int sources;
        int asked;

        Dev(String name, int sources, String has) { this.name = name; this.sources = sources; this.has = has; }

        @Override public String name() { return name; }
        @Override public int sources() { return sources; }
        @Override public boolean external() { return !has.contains("i"); }
        @Override public boolean alphabetic() { return has.contains("t"); }
        @Override public boolean stick() { return has.contains("s"); }
        @Override public boolean hasAB() { ++asked; return has.contains("a"); }
        @Override public boolean has12() { ++asked; return has.contains("n"); }
    }

    private static void is(Object want, Object got, String what) {
        ++all;
        final boolean good = String.valueOf(want).equals(String.valueOf(got));
        if (!good) ++bad;
        System.out.println((good ? "ok   " : "FAIL ") + what + (good ? "" : ": " + got + ", wanted " + want));
    }

    private static void pad(boolean want, String name, int sources, String has, String what) {
        is(want, PadRule.gamepad(new Dev(name, sources, has)), name + ": " + what);
    }

    private static void touch(String want, String name, int sources, String has, String what) {
        final Dev dev = new Dev(name, sources, has);
        is(want, PadRule.sure(dev) + " " + PadRule.used(dev), "touch controls, " + name + ": " + what);
    }

    public static void main(String[] args) {
        // Galaxy S21 Ultra on a TV, 1.0.9 (27 Dec 2026): the receiver was player 1, the PlayStation pad player 2.
        pad(false, "YICHIP 2.4G Receiver Mouse", J | D | K | M, "n", "a wireless mouse's receiver");
        pad(false, "YICHIP 2.4G Receiver Mouse", J | D | K | M, "tn", "the same, its keyboard one to type on");
        pad(false, "YICHIP 2.4G Receiver", K, "t", "its keyboard part");
        pad(true, "Wireless Controller Touchpad", G | J | K | M, "as", "the DualShock 4 beside it, a mouse itself");
        // POCO F4, POCO X6, a tester's phones.
        pad(true, "Xbox Wireless Controller", G | J | K, "as", "045e:02fd");
        pad(true, "GameSir-Nova Lite", G | J | K, "as", "3537:1041");
        pad(true, "GAMESIR Gamesir-X2 Type-C", G | J | K, "as", "05ac:3b06");
        pad(false, "uinput_nav", K, "i", "the phone's own keys");
        pad(false, "uinput-fpc", K, "i", "a fingerprint sensor");
        pad(true, "uinput-goodix", G | K, "i", "a fingerprint sensor that says gamepad: as before, SDL drops it (no button, no axis)");
        // OPPO A16 and Infinix X6882, X6525 (1.0.7).
        pad(true, "Gamepad Consumer Control", G | J | K, "s", "1949:0402, eight axes, one device under that name");
        pad(true, "Gamepad Keyboard", G | J | K, "ts", "1949:0402, thirteen axes, a keyboard by its merged name");
        pad(false, "Glass5+ Consumer Control", D | K, "", "earphones' media keys");
        pad(false, "GamePadPlus V3 Consumer Control", D | K, "", "a pad's media keys");
        pad(false, "GamePadPlus V3 System Control", G | K, "", "its power keys");
        pad(true, "PG-9023S Keyboard", G | J | K, "ts", "an ipega merged with its keyboard");
        // What the system hides or a pad lacks.
        pad(true, "Wireless Controller Touchpad", G | J | K | M, "s", "a DualShock 4 whose buttons hasKeys hides: its stick tells");
        pad(true, "Pro Controller", G | J | K | T, "a", "a touchpad and no stick, but A and B");
        pad(true, "Twin USB Gamepad", J | K, "sn", "a cheap USB pad: numbered buttons");
        pad(true, "USB Gamepad Mouse", J | K | M, "sn", "the same, merged with a mouse: its stick tells");
        // Keyboard mode.
        pad(true, "PLAYSTATION(R)3 Controller", K, "a", "a clone in keyboard mode");
        pad(true, "Bluetooth Gamepad", K | D, "n", "keyboard mode with numbered buttons");
        pad(false, "Bluetooth Keyboard", K, "t", "a keyboard");
        pad(false, "Keyboard K380", K | D, "tn", "a keyboard that lists numbered buttons");
        pad(false, "Air Mouse Remote", K | M | D, "n", "a TV remote that is a mouse");
        pad(false, "Logitech K400 Plus", K | T, "t", "a keyboard with a touchpad");
        pad(false, "Side keys", K, "in", "numbered buttons inside the phone");
        pad(false, "Combo Receiver", J | K, "tn", "a keyboard's receiver that says joystick");
        // The touch controls go at once for a sure pad, else with the first arrow, Back or stick of one that is played with.
        touch("true true", "Xbox Wireless Controller", G | J | K, "as", "a pad");
        touch("true true", "Twin USB Gamepad", J | K, "sn", "numbered buttons");
        touch("true true", "Odin Controller", G | J, "asi", "the pad of a handheld, built in");
        touch("false true", "Wireless Controller Touchpad", G | J | K | M, "s", "its buttons are hidden: first when used");
        touch("false true", "PLAYSTATION(R)3 Controller", K, "a", "keyboard mode: first when used");
        touch("false false", "uinput-goodix", G | K, "i", "a fingerprint sensor: its arrows are strokes");
        touch("false false", "YICHIP 2.4G Receiver Mouse", J | D | K | M, "n", "a mouse's receiver");
        touch("false false", "Bluetooth Keyboard", K, "t", "a keyboard hides nothing");
        touch("false false", "GamePadPlus V3 Consumer Control", D | K, "", "a pad's media keys");
        // A press must not ask the system where the rest tells.
        final Dev ds4 = new Dev("Wireless Controller Touchpad", G | J | K | M, "as"), xbox = new Dev("Xbox Wireless Controller", G | J | K, "as");
        PadRule.gamepad(ds4);
        PadRule.gamepad(xbox);
        is("0 0", ds4.asked + " " + xbox.asked, "an ordinary pad is known without hasKeys");
        // One axis of a stick.
        is("true true true", PadRule.stickAxis(-1, 1) + " " + PadRule.stickAxis(-127, 128) + " " + PadRule.stickAxis(-0.98f, 1), "a stick's axis");
        is("false false false", PadRule.stickAxis(0, 1) + " " + PadRule.stickAxis(0, 255) + " " + PadRule.stickAxis(-1, 0), "a trigger or a volume axis");
        is("false false", PadRule.stickAxis(0, 0) + " " + PadRule.stickAxis(-0.1f, 1), "nothing, or a lopsided one");
        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
