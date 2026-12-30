package io.github.dezer04.sb3utage;

import java.util.HashMap;
import java.util.Map;

/** When a gamepad takes the touch controls away and what brings them back (TouchHide). Run by gamepad_test.sh. */
public final class TouchHideTest {
    private static int all, bad;

    private static void is(boolean want, boolean got, String what) {
        ++all;
        if (want != got) ++bad;
        System.out.println((want == got ? "ok   " : "FAIL ") + what);
    }

    private static final int X = 0, HAT_X = 2, Z = 4, RZ = 7, LTRIGGER = 8;

    /** A pad's axes with some of them moved: index, value, ... */
    private static float[] at(float... moved) {
        final float[] axes = new float[TouchHide.AXES.length];
        for (int i = 0; i < moved.length; i += 2) axes[(int) moved[i]] = moved[i + 1];
        return axes;
    }

    private static Map<Integer, Boolean> pads(Object... idSure) {
        final Map<Integer, Boolean> now = new HashMap<>();
        for (int i = 0; i < idSure.length; i += 2) now.put((Integer) idSure[i], (Boolean) idSure[i + 1]);
        return now;
    }

    public static void main(String[] args) {
        // On and off.
        TouchHide t = new TouchHide();
        is(false, t.hidden(), "nobody there: the controls are there");
        t.added(7, true);
        is(true, t.hidden(), "a pad is switched on: they go at once");
        t.removed(7);
        is(false, t.hidden(), "it is switched off: they are back at once");
        t.removed(7);
        t.removed(99);
        is(false, t.hidden(), "a device that was no pad goes: nothing changes");
        t.added(8, true);
        t.removed(99);
        is(true, t.hidden(), "a keyboard is pulled out beside a pad: they stay away");

        // Touch, then the pad, then touch.
        t = new TouchHide();
        t.added(7, true);
        t.touched();
        is(false, t.hidden(), "a touch brings them back");
        t.added(7, true);
        is(false, t.hidden(), "Android tells of the same pad again (another keyboard layout): they stay");
        t.button(7);
        is(true, t.hidden(), "the next button takes them away");
        t.touched();
        is(true, t.axes(7, at(X, 0.9f)), "a stick pushed counts");
        is(true, t.hidden(), "... and takes them away");

        // Drift.
        t = new TouchHide();
        t.added(7, true);
        t.touched();
        boolean any = false;
        for (int i = 0; i < 500; ++i) any |= t.axes(7, at(X, i % 2 == 0 ? 0.02f : 0.28f, RZ, -0.1f));
        is(false, any || t.hidden(), "500 tiny values of a drifting stick: nothing");
        any = false;
        t.axes(7, at(X, 0.55f));
        t.touched();
        for (int i = 0; i < 500; ++i) any |= t.axes(7, at(X, i % 2 == 0 ? 0.45f : 0.62f));
        is(false, any || t.hidden(), "a worn stick that rests at the edge counts once, then never: no flicker");
        t.axes(7, at(X, 0.1f));
        is(true, t.axes(7, at(X, -1f)), "... until it was let go and is pushed again");

        // Axes that rest at an end.
        t = new TouchHide();
        t.added(7, true);
        t.touched();
        is(false, t.axes(7, at(Z, -1f, RZ, -1f)), "triggers that rest at -1: the first look is no press");
        is(false, t.axes(7, at(Z, -1f, RZ, -1f, X, 0.1f)), "... nor any later one");
        is(true, t.axes(7, at(HAT_X, -1f, Z, -1f)), "the D-pad as a hat has no way in between: its first value counts");
        t.touched();
        t.axes(7, at());
        is(true, t.axes(7, at(LTRIGGER, 1f)), "a trigger pulled");

        // Two pads.
        t = new TouchHide();
        t.added(1, true);
        t.added(2, true);
        t.removed(1);
        is(true, t.hidden(), "two pads, one goes: the other still plays");
        t.removed(2);
        is(false, t.hidden(), "both gone: back");
        t = new TouchHide();
        t.added(1, true);
        t.touched();
        t.added(2, true);
        is(true, t.hidden(), "a second pad comes after a touch: away again");
        t.touched();
        t.removed(2);
        is(false, t.hidden(), "a pad goes after a touch: they stay there");

        // A device that only says it is a gamepad.
        t = new TouchHide();
        t.added(3, false);
        is(false, t.hidden(), "a fingerprint sensor that says gamepad takes nothing away");
        t.added(1, true);
        t.removed(1);
        is(false, t.hidden(), "... and does not keep them away once the pad is gone");
        t.button(3);
        is(true, t.hidden(), "a pad without a list of its buttons does, once it is used");
        t.removed(3);
        is(false, t.hidden(), "... and brings them back when it goes");
        t.added(4, false);
        t.added(4, true);
        is(true, t.hidden(), "a pad whose second part joins it (Android merges them) becomes a sure one");

        // No device behind the keys.
        t = new TouchHide();
        t.button(-1);
        is(true, t.hidden(), "a phone's game mode passes a pad on: away");
        t.sync(pads());
        is(true, t.hidden(), "... also after the app was away");
        t.touched();
        is(false, t.hidden(), "... until a touch");
        t = new TouchHide();
        t.added(5, true);
        t.axes(-1, at(X, 1f));
        t.button(-1);
        t.removed(5);
        is(false, t.hidden(), "the pad behind it goes: back");

        // The app in the background.
        t = new TouchHide();
        t.sync(pads(1, true));
        is(true, t.hidden(), "a pad that is there at the start: away from the start");
        t.touched();
        t.sync(pads(1, true));
        is(false, t.hidden(), "touched, away and back with the same pad: as it was left");
        t.button(1);
        t.sync(pads(1, true));
        is(true, t.hidden(), "played, away and back: as it was left");
        t.sync(pads());
        is(false, t.hidden(), "the pad was switched off meanwhile: back");
        t.sync(pads(2, true, 3, false));
        is(true, t.hidden(), "one was switched on meanwhile: away");
        t.sync(pads(3, false));
        is(false, t.hidden(), "only the sensor is left: back");

        // The settings.
        t = new TouchHide();
        is(true, t.shows(true, true, false, false), "no gamepad: the controls show");
        is(false, t.shows(false, true, false, false), "Touch Controls off: they don't");
        t.button(1);
        is(false, t.shows(true, true, false, false), "a gamepad plays: they don't");
        is(true, t.shows(true, true, true, false), "it plays player 2: touch is player 1, they show");
        is(false, t.shows(true, true, true, true), "... but not in a co-op room: both are the same player there, they don't");
        is(true, t.shows(true, false, true, true), "in a room with Hide with a Gamepad off: they show");
        is(false, t.shows(true, true, false, true), "in a room, the gamepad is no player 2: they don't");
        is(true, t.shows(true, false, false, false), "Hide with a Gamepad off: they show");
        t.touched();
        is(true, t.shows(true, true, true, true), "a touch in the room brings them back");
        is(false, t.shows(false, true, false, false), "a touch does not turn on what the player turned off");
        t.removed(1);
        is(false, t.shows(false, true, false, false), "... nor does the pad's going");

        System.out.println(all - bad + " of " + all + " right");
        if (bad > 0) System.exit(1);
    }
}
