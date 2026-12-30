package io.github.dezer04.sb3utage;

import android.app.Dialog;
import android.content.Context;
import android.view.KeyEvent;

/**
 * A window that a gamepad with numbered buttons can use as well (GamepadButtons.menuKey): Android turns A and B into press and
 * back by itself, a cheap USB pad's BUTTON_3 and BUTTON_2 into nothing.
 */
class PadDialog extends Dialog {
    PadDialog(Context context) { super(context); }

    PadDialog(Context context, int theme) { super(context, theme); }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (super.dispatchKeyEvent(event)) return true;  // first to whoever wants the key itself (Gamepad Buttons)
        final KeyEvent key = GamepadButtons.menuKey(event);
        return key != null && super.dispatchKeyEvent(key);
    }
}
