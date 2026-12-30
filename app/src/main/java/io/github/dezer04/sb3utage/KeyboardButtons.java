package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.view.KeyEvent;

import java.util.List;
import java.util.Map;

/**
 * Settings > Controls > Keyboard Keys: which key of a real keyboard presses each button, as Gamepad Buttons does it for a gamepad.
 * The keys and their defaults are KeyboardKeys'.
 */
final class KeyboardButtons {
    private final Activity activity;
    private final AppSettings settings;
    private final Runnable changed;

    KeyboardButtons(Activity activity, AppSettings settings, Runnable changed) {
        this.activity = activity;
        this.settings = settings;
        this.changed = changed;
    }

    /** One line for the settings card. */
    static String summary(AppSettings settings) {
        return settings.keyboardKeys().isEmpty()
                ? Tr.t("WASD walks, J K L U I O fight, Space jumps, Shift guards, arrows turn the camera.")
                : Tr.t("Set by you.");
    }

    /** The list of buttons; tapping one asks for its key. */
    void show() {
        final Map<String, List<String>> map = KeyboardKeys.parse(settings.keyboardKeys());
        final Sheet sheet = new Sheet(activity, Tr.t("Keyboard Keys"), Tr.t("Tap a button, then press the key you want for it."));
        for (String[] action : KeyboardKeys.ACTIONS) {
            sheet.action(title(action), keys(map.get(action[0])), false, false, () -> ask(action));
        }
        sheet.note(Tr.t("In the game's menus the arrows choose, Enter confirms and Backspace goes back. Esc opens this menu."));
        sheet.action(Tr.t("Reset to Default"), null, false, true, () -> {
            settings.setKeyboardKeys("");
            changed.run();
            show();
        });
        sheet.action(Tr.t("Done"), null, true, false, null);
        sheet.show();
    }

    private static String title(String[] action) {
        final String what = action[0].startsWith("lstick") ? Tr.t("Move") : action[0].startsWith("rstick") ? Tr.t("Camera") : action[2];
        return Tr.t(action[1]) + (what == null ? "" : "  ·  " + what);
    }

    private static String keys(List<String> keys) {
        if (keys.isEmpty()) return Tr.t("Not on the keyboard");
        final StringBuilder out = new StringBuilder();
        for (String key : keys) out.append(out.length() > 0 ? "  /  " : "").append(KeyboardKeys.label(key));
        return out.toString();
    }

    private void ask(String[] action) {
        final Sheet sheet = new Sheet(activity, Tr.t("Press a key"), title(action));
        final boolean[] done = {false};
        sheet.onGamepad((dialog, code, event) -> {
            final String key = KeyboardKeys.name(code);
            if (key == null || event.getDevice() == null || event.getDevice().isVirtual()
                    || org.libsdl.app.SDLControllerManager.isDeviceSDLJoystick(event.getDeviceId())) return false;  // Esc: Cancel
            if (event.getAction() == KeyEvent.ACTION_UP && !done[0] && event.getRepeatCount() == 0 && pressed == code) {
                done[0] = true;
                assign(action[0], key);
                sheet.dismiss();
            } else if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                pressed = code;
            }
            return true;
        }, null);
        pressed = -1;  // the Enter that opened this window is let go in it: only a key that also went down here counts
        sheet.action(Tr.t("Not on the keyboard"), null, false, false, () -> assign(action[0], null));
        sheet.action(Tr.t("Cancel"), null, false, false, null);
        sheet.onDismiss(this::show);
        sheet.show();
    }

    private int pressed = -1;

    private void assign(String action, String key) {
        settings.setKeyboardKeys(KeyboardKeys.bind(settings.keyboardKeys(), action, key));
        changed.run();
    }
}
