package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * A sentence over the running game, where a toast stands: since Android 12 a toast shows two lines and cuts the rest. It goes
 * after SHOWN_MS, with a tap, or when the game is left. It never takes the focus: pads and keys stay with the game.
 */
final class GameNotice {
    private static final long SHOWN_MS = 6000;
    /** For a few words that the player waits for. */
    static final long SHORT_MS = 2000;

    private final Activity activity;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private TextView view;

    GameNotice(Activity activity) { this.activity = activity; }

    /** Shows `text`, in place of the one before. */
    void show(String text) { show(text, true); }

    /** `taps` false: for the middle of a battle. A tap goes through to the touch controls under it, and only time takes it away. */
    void show(String text, boolean taps) { show(text, taps, SHOWN_MS); }

    void show(String text, boolean taps, long ms) {
        hide();
        if (activity.isFinishing()) return;
        view = Ui.text(activity, text, 14, Ui.TEXT);
        view.setBackground(Ui.box(activity, Ui.WINDOW, Ui.BORDER, Ui.RADIUS_CARD));
        view.setPadding(dp(16), dp(10), dp(16), dp(10));
        view.setMaxWidth(dp(480));
        if (taps) view.setOnClickListener(v -> hide());
        view.setFocusable(false);  // after the listener: a clickable view is focusable by itself
        final FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        params.setMargins(dp(16), 0, dp(16), dp(48));
        activity.addContentView(view, params);
        handler.postDelayed(this::hide, ms);
    }

    boolean shown() { return view != null; }

    void hide() {
        handler.removeCallbacksAndMessages(null);
        if (view != null && view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        view = null;
    }

    private int dp(float value) { return Ui.dp(activity, value); }
}
