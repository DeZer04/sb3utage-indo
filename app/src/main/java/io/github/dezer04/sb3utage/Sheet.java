package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * A dialog over the dimmed screen: the title, then text and content rows, which scroll when they are long, then
 * the buttons, always in view. Short buttons sit side by side at the bottom right (the first one added on the
 * right), or under each other when they don't fit; a button with a line under its name gets a full-width row of
 * its own at the end of the content.
 */
final class Sheet {
    private final Activity activity;
    private final Dialog dialog;
    private final LinearLayout body;     // what scrolls: the texts and views ...
    private final LinearLayout actions;  // ... and the full-width buttons under them
    private final LinearLayout foot;     // what stays in view
    private Buttons bar;

    Sheet(Activity activity, String title, String subtitle) {
        this.activity = activity;
        body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        if (subtitle != null) body.addView(text(subtitle, 13, Ui.SECONDARY));

        actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);

        final LinearLayout inner = new LinearLayout(activity);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(18), dp(4), dp(18), dp(14));
        inner.addView(body);
        inner.addView(actions, matchWidth(0));
        final ScrollView scroll = new ScrollView(activity);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setVerticalFadingEdgeEnabled(true);  // more under the edge: it fades out there
        scroll.setFadingEdgeLength(dp(24));
        scroll.addView(inner);
        foot = new LinearLayout(activity);
        foot.setOrientation(LinearLayout.VERTICAL);
        foot.setPadding(dp(18), 0, dp(18), dp(14));
        foot.setVisibility(View.GONE);

        final LinearLayout window = new LinearLayout(activity);
        window.setOrientation(LinearLayout.VERTICAL);
        window.setBackground(Ui.box(activity, Ui.WINDOW, Ui.BORDER, Ui.RADIUS_WINDOW));
        window.setClipToOutline(true);
        final LinearLayout name = Ui.titleBar(activity, title, null);
        final android.util.DisplayMetrics screen = activity.getResources().getDisplayMetrics();
        // A phone held sideways is short: the content gets the room.
        if (screen.heightPixels < dp(480)) name.setPadding(dp(18), dp(10), dp(18), dp(4));
        window.addView(name, matchWidth(0));
        window.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        window.addView(foot, matchWidth(0));

        dialog = new Box(activity);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(window);
        final Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.65f);
            final int width = Math.min(dp(520), Math.round(screen.widthPixels * 0.9f));
            w.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        dialog.setOnShowListener(d -> SystemBars.hide(w));
    }

    /** A step: its mark ("1", "?", "!") dim before a line, and text under it. */
    Sheet step(String mark, String title, String about) {
        final LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(Ui.box(activity, Ui.CARD, 0, Ui.RADIUS_CARD));
        final TextView badge = text(mark, 12, Ui.ACCENT_PRESSED);
        badge.setGravity(android.view.Gravity.CENTER);
        badge.setBackground(Ui.box(activity, Ui.ACCENT_SUBTLE, 0, Ui.RADIUS_PILL));
        final LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(dp(22), dp(22));
        badgeParams.rightMargin = dp(10);
        row.addView(badge, badgeParams);
        final LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        words.addView(text(title, 13, Ui.TEXT));
        if (about != null) words.addView(text(about, 12, Ui.MUTED));
        row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(row, matchWidth(dp(6)));
        return this;
    }

    /** A dim heading between groups. */
    Sheet heading(String title) {
        final TextView view = Ui.caption(activity, title);
        view.setPadding(dp(2), dp(12), 0, dp(2));
        body.addView(view);
        return this;
    }

    /** A warning: red text in a frame. */
    Sheet warning(String title, String about) {
        body.addView(warningBox(activity, title, about), matchWidth(dp(6)));
        return this;
    }

    /** The warning frame, shared with other screens. */
    static LinearLayout warningBox(Activity activity, String title, String about) {
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(activity, 12), Ui.dp(activity, 10), Ui.dp(activity, 12), Ui.dp(activity, 10));
        box.setBackground(Ui.box(activity, 0x1FFF6B6B, 0x66FF6B6B, Ui.RADIUS_CARD));
        box.addView(Ui.text(activity, "! " + title, 13, WARNING_TEXT));
        if (about != null) box.addView(Ui.text(activity, about, 12, Ui.SECONDARY));
        return box;
    }

    static final int WARNING_TEXT = Ui.DANGER_TEXT;

    /** The caller's own row of buttons under the content, kept in view while the content scrolls. */
    Sheet footer(View view) {
        foot().addView(view, matchWidth(0));
        return this;
    }

    /** The part under the content, a separator at its top. */
    private LinearLayout foot() {
        if (foot.getVisibility() != View.VISIBLE) {
            foot.setVisibility(View.VISIBLE);
            foot.addView(Ui.line(activity));
        }
        return foot;
    }

    /** Any view in the body (a progress bar, a list). */
    Sheet view(View view) {
        body.addView(view, matchWidth(dp(6)));
        return this;
    }

    /** A line that opens and closes `view` under it; closed at first. */
    Sheet folded(String title, View view) {
        final TextView head = text(title + "  ▸", 13, Ui.GOLD2);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setMinHeight(dp(44));
        view.setVisibility(View.GONE);
        head.setOnClickListener(v -> {
            final boolean open = view.getVisibility() != View.VISIBLE;
            view.setVisibility(open ? View.VISIBLE : View.GONE);
            head.setText(title + (open ? "  ▾" : "  ▸"));
        });
        body.addView(head, matchWidth(dp(4)));
        body.addView(view, matchWidth(0));
        return this;
    }

    /** A wrapped text paragraph. */
    Sheet paragraph(String value) {
        final TextView view = text(value, 13, Ui.TEXT);
        view.setPadding(0, dp(6), 0, 0);
        body.addView(view);
        return this;
    }

    /** False: Back and taps outside do nothing (work in progress). */
    Sheet cancelable(boolean cancelable) {
        dialog.setCancelable(cancelable);
        dialog.setCanceledOnTouchOutside(cancelable);
        return this;
    }

    /** It has fields to type in: the keyboard takes its room from the sheet, not over it, and comes only once one is touched. */
    Sheet typing() {
        final Window window = dialog.getWindow();
        if (window != null) {
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        return this;
    }

    void dismiss() {
        dialog.dismiss();
    }

    /**
     * A button that keeps the sheet open: `run` gets its label, to change it (e.g. "Stopping…").
     * Returns the button, so it can be disabled.
     */
    View actionStay(String label, boolean danger, java.util.function.Consumer<TextView> run) {
        final TextView button = button(label, false, danger);
        button.setOnClickListener(v -> run.accept(button));
        addToBar(button);
        return button;
    }

    /** A button that closes the sheet once `run` says so: false keeps it open, to correct what was typed. */
    Sheet actionIf(String label, boolean primary, java.util.function.BooleanSupplier run) {
        final TextView button = button(label, primary, false);
        button.setOnClickListener(v -> {
            if (run.getAsBoolean()) dialog.dismiss();
        });
        addToBar(button);
        return this;
    }

    /** Plain dim text, such as the version. */
    Sheet note(String value) {
        final TextView view = text(value, 11, Ui.MUTED);
        view.setPadding(0, dp(8), 0, 0);
        body.addView(view);
        return this;
    }

    /** A button: `primary`, the one thing to do here, in the red plate; `danger` with red text. */
    Sheet action(String label, String about, boolean primary, boolean danger, Runnable run) {
        final View.OnClickListener click = v -> {
            dialog.dismiss();
            if (run != null) run.run();
        };
        if (about == null) {
            final TextView button = button(label, primary, danger);
            button.setOnClickListener(click);
            addToBar(button);
            if (danger && !primary) {
                bar.removeView(button);
                bar.addView(button, 0);
                ++dangers;
            }
            return this;
        }
        // With a line under it: a full-width button of its own, at the end of the content.
        final LinearLayout button = new LinearLayout(activity);
        button.setOrientation(LinearLayout.VERTICAL);
        button.setPadding(dp(16), dp(9), dp(16), dp(10));
        button.setBackground(Ui.plate(activity, primary ? Ui.PRIMARY : Ui.PLAIN, false));
        button.setClickable(true);
        button.setFocusedByDefault(primary && !danger);
        button.setOnClickListener(click);
        final TextView name = text(label, 14, primary ? Ui.ON_PLATE : danger ? WARNING_TEXT : Ui.TEXT);
        name.setTypeface(Ui.MEDIUM);
        button.addView(name);
        button.addView(text(about, 12, primary ? Color.argb(215, 248, 236, 210) : Ui.SECONDARY));
        actions.addView(button, matchWidth(dp(8)));
        return this;
    }

    /** Back (or tapping outside) closes it as if this ran; null closes it and does nothing more. */
    Sheet onCancel(Runnable run) {
        // The in-game Restart button passes null (GameActivity.confirmRestart): Back then crashed
        // the game (tester report, itel A666LN, 2026-11-08).
        dialog.setOnCancelListener(d -> {
            if (run != null) run.run();
        });
        return this;
    }

    /**
     * Gamepad input goes to `keys` first, and stick, trigger and hat moves to `motion`, before the
     * sheet's own buttons see them; each returns true for an event it took.
     */
    Sheet onGamepad(android.content.DialogInterface.OnKeyListener keys,
                    java.util.function.Predicate<android.view.MotionEvent> motion) {
        dialog.setOnKeyListener(keys);
        final Window window = dialog.getWindow();
        if (window != null && motion != null) {
            // A motion event only reaches a focused view, so it is taken at the window instead.
            final Window.Callback inner = window.getCallback();
            window.setCallback((Window.Callback) java.lang.reflect.Proxy.newProxyInstance(
                    Window.Callback.class.getClassLoader(), new Class<?>[] {Window.Callback.class},
                    (proxy, method, args) -> {
                        if (method.getName().equals("dispatchGenericMotionEvent")
                                && motion.test((android.view.MotionEvent) args[0])) {
                            return true;
                        }
                        try {
                            return method.invoke(inner, args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    }));
        }
        return this;
    }

    Sheet onDismiss(Runnable run) {
        dialog.setOnDismissListener(d -> {
            if (run != null) run.run();
        });
        return this;
    }

    /** On an activity that is gone or on its way out it does nothing: the system would refuse the window. */
    void show() {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        dialog.show();
    }

    /**
     * A dialog that may outlive its activity: work that ends after the screen was left still closes its sheet (an install
     * in the Mods page). The system has taken the window down with the activity by then, and Dialog.dismiss throws over
     * the missing window, after it has done all of its own; the listener for the end still runs.
     */
    private static final class Box extends PadDialog {
        Box(Activity activity) {
            super(activity);
        }

        @Override
        public void dismiss() {
            if (Looper.myLooper() != Looper.getMainLooper()) {
                new Handler(Looper.getMainLooper()).post(this::dismiss);
                return;
            }
            try {
                super.dismiss();
            } catch (IllegalArgumentException e) {  // "not attached to window manager"
                android.util.Log.w("Basara", "a sheet closed after its screen", e);
            }
        }
    }

    // --- pieces --------------------------------------------------------------------------------

    private int dangers;  // the bar's first buttons: what deletes, away from the thumb's corner

    /** The short buttons, under a separator; the newest goes on the left, right of those that delete. */
    private void addToBar(View button) {
        if (bar == null) {
            bar = new Buttons(activity, dp(8));
            foot().addView(bar, matchWidth(dp(4)));
        }
        bar.addView(button, dangers);
    }

    private TextView button(String label, boolean primary, boolean danger) {
        final TextView button = Ui.textButton(activity, label, primary ? Ui.PRIMARY : danger ? Ui.DANGER : Ui.PLAIN, null);
        // A gamepad's first press lands on it; never on one that deletes.
        button.setFocusedByDefault(primary && !danger);
        return button;
    }

    /** Side by side from the right; under each other, full width and the last one on top, when they don't fit. */
    private static final class Buttons extends android.view.ViewGroup {
        private final int gap;
        private boolean stacked;

        Buttons(Activity activity, int gap) {
            super(activity);
            this.gap = gap;
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            final int width = MeasureSpec.getSize(widthSpec), free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
            int across = -gap, tallest = 0, high = -gap;
            for (int i = 0; i < getChildCount(); ++i) {
                getChildAt(i).measure(free, free);
                across += getChildAt(i).getMeasuredWidth() + gap;
                tallest = Math.max(tallest, getChildAt(i).getMeasuredHeight());
            }
            stacked = across > width;
            for (int i = 0; stacked && i < getChildCount(); ++i) {
                getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), free);
                high += getChildAt(i).getMeasuredHeight() + gap;
            }
            setMeasuredDimension(width, stacked ? high : tallest);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int right = r - l, top = 0;
            for (int i = getChildCount() - 1; i >= 0; --i) {
                final View button = getChildAt(i);
                final int w = button.getMeasuredWidth(), h = button.getMeasuredHeight();
                if (stacked) {
                    button.layout(0, top, w, top + h);
                    top += h + gap;
                } else {
                    button.layout(right - w, 0, right, h);
                    right -= w + gap;
                }
            }
        }
    }

    private TextView text(String value, int sp, int color) {
        return Ui.text(activity, value, sp, color);
    }

    private static LinearLayout.LayoutParams matchWidth(int topMargin) {
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = topMargin;
        return params;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
