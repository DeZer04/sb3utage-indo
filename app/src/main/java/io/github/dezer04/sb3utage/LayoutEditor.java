package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * The touch layout editor's panel, over the paused game: what is selected, its size (or every
 * control's), the controls' opacity, the selected control's picture in the touch skin, the left
 * stick's mode, Reset, Cancel and Save. The controls themselves are dragged and pinched on
 * TouchControlsView. The panel sits at the top and moves to the bottom when the selected control is
 * under it, and fades while a control is being dragged.
 */
final class LayoutEditor implements TouchControlsView.EditListener {
    interface Host {
        AppSettings settings();
        /** The editor closed (saved or cancelled): the game can carry on. */
        void onEditorClosed();
        /** Reset image changed the skin's pictures: the controls load them again. */
        void onSkinChanged();
    }

    private static final int SIZE_MIN = Math.round(TouchControlsView.MIN_SCALE * 100);
    private static final int SIZE_MAX = Math.round(TouchControlsView.MAX_SCALE * 100);
    // 0%: the controls are invisible but still work (players streaming the screen asked for it).
    private static final int OPACITY_MIN = 0, OPACITY_MAX = 100, STEP = 5;

    private final Activity activity;
    private final TouchControlsView touch;
    private final Host host;
    private final FrameLayout root;
    private final LinearLayout panel, sliders, actions;
    private final TextView hint, offNote;
    private final LinearLayout head;   // title, what is selected, and sideways its switch
    private final LinearLayout power;  // the selected control's switch: in a line of its own when the phone is upright
    private final TextView selection, sizeValue, opacityValue, stickChip, resetChip, imageChip, resetImageChip, skinLabel;
    private final SeekBar size, opacity;
    private boolean open, atBottom, quiet;
    private String savedLayout = "", savedPortraitLayout = "";
    private boolean savedFixed;
    private float savedOpacity = 0.6f;

    LayoutEditor(Activity activity, TouchControlsView touch, Host host) {
        this.activity = activity;
        this.touch = touch;
        this.host = host;
        root = new FrameLayout(activity);  // not clickable: touches off the panel reach the controls
        root.setVisibility(View.GONE);

        panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(14), dp(10), dp(14), dp(10));
        panel.setBackground(Ui.box(activity, Color.argb(242, 14, 16, 20), Ui.BORDER_STRONG, 14));
        panel.setElevation(dp(6));
        panel.setClickable(true);

        // 1: title, what is selected, how it works.
        head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(Ui.icon(activity, R.drawable.ic_move, Ui.TEXT, 16));
        final TextView title = Ui.text(activity, Tr.t("Edit Layout"), 14, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, margins(dp(8), 0));
        selection = Ui.text(activity, "", 12, Ui.TEXT);
        selection.setTypeface(Ui.MEDIUM);
        selection.setPadding(dp(10), dp(3), dp(10), dp(3));
        selection.setBackground(Ui.box(activity, Ui.ACTIVE, Ui.BORDER_STRONG, 10));
        selection.setSingleLine(true);
        selection.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(selection, margins(dp(10), 0));
        hint = Ui.text(activity, Tr.t("Drag to move · Pinch to resize"), 11, Ui.MUTED);
        hint.setGravity(Gravity.END);
        hint.setSingleLine(true);
        hint.setEllipsize(android.text.TextUtils.TruncateAt.END);
        head.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        power = new LinearLayout(activity);
        power.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        power.setMinimumHeight(dp(40));
        power.setOnClickListener(v -> {
            final String key = touch.selected();
            if (key == null) return;
            touch.setOff(key, !touch.isOff(key));
            refresh();
        });
        head.addView(power, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // Moves the panel between the top and the bottom, off whatever it covers.
        final TextView swap = chip("⇅", v -> place(!atBottom));
        swap.setTextSize(15);
        swap.setPadding(dp(10), dp(2), dp(10), dp(2));
        swap.setContentDescription(Tr.t("Move panel"));
        head.addView(swap, margins(dp(10), 0));
        panel.addView(head, Ui.matchWidth(0));
        offNote = Ui.text(activity, "", 12, Ui.PENDING);
        panel.addView(offNote, Ui.matchWidth(dp(2)));

        // 2: size and opacity side by side.
        sliders = new LinearLayout(activity);
        sliders.setGravity(Gravity.CENTER_VERTICAL);
        sliders.setPadding(0, 0, 0, dp(2));
        size = slider(SIZE_MIN, SIZE_MAX);
        sizeValue = value();
        opacity = slider(OPACITY_MIN, OPACITY_MAX);
        opacityValue = value();
        sliders.addView(sliderGroup(Tr.t("Size"), size, sizeValue));
        sliders.addView(sliderGroup(Tr.t("Opacity"), opacity, opacityValue));
        panel.addView(sliders, Ui.matchWidth(dp(8)));
        size.setOnSeekBarChangeListener(new Listener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                final int percent = SIZE_MIN + progress * STEP;
                sizeValue.setText(percent + "%");
                if (!fromUser || quiet) return;
                applySize(percent);
            }
        });
        opacity.setOnSeekBarChangeListener(new Listener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                final int percent = OPACITY_MIN + progress * STEP;
                opacityValue.setText(percent + "%");
                if (fromUser) touch.setOpacity(percent / 100f);
            }
        });

        // 3: stick mode, the resets and the selected control's picture in the touch skin (TouchSkins: one picked with
        // the system's picker goes into the Custom skin, Reset image takes it out again; saved at once, Cancel keeps
        // it), in one row that scrolls sideways on a narrow screen, with Cancel and Save always in view on its
        // right. As two rows of chips they pushed Save off a 1600x720 OPPO A54 (1.0.7-dev18).
        final LinearLayout chips = new LinearLayout(activity);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        stickChip = chip("", v -> {
            touch.setFixedStick(!touch.fixedStick());
            refresh();
        });
        chips.addView(stickChip);
        resetChip = chip(Tr.t("Reset Control"), v -> {
            final String key = touch.selected();
            if (key == null) return;
            touch.resetElement(key);
            refresh();
        });
        chips.addView(resetChip, margins(dp(6), 0));
        chips.addView(chip(Tr.t("Reset All"), v -> {
            touch.resetElement(null);
            touch.beginScaleAll();
            refresh();
        }), margins(dp(6), 0));
        imageChip = chip(Tr.t("Change image"), v -> choosePart(false));
        chips.addView(imageChip, margins(dp(12), 0));
        resetImageChip = chip(Tr.t("Reset image"), v -> choosePart(true));
        chips.addView(resetImageChip, margins(dp(6), 0));
        skinLabel = Ui.text(activity, "", 11, Ui.MUTED);
        skinLabel.setSingleLine(true);
        chips.addView(skinLabel, margins(dp(10), 0));
        final HorizontalScrollView scroller = new HorizontalScrollView(activity);
        scroller.setHorizontalScrollBarEnabled(false);
        scroller.setHorizontalFadingEdgeEnabled(true);  // more chips beside: they fade out at the edge
        scroller.setFadingEdgeLength(dp(28));
        scroller.addView(chips);
        actions = new LinearLayout(activity);
        actions.addView(scroller);
        final LinearLayout decide = new LinearLayout(activity);
        decide.setGravity(Gravity.END);
        decide.addView(Ui.button(activity, 0, Tr.t("Cancel"), Ui.PLAIN, v -> cancel()), margins(dp(10), 0));
        decide.addView(Ui.button(activity, R.drawable.ic_save, Tr.t("Save"), Ui.PRIMARY, v -> save()), margins(dp(8), 0));
        actions.addView(decide);
        panel.addView(actions, Ui.matchWidth(dp(8)));

        root.addView(panel, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
        activity.addContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // The phone turned while the panel is open (Screen Orientation: Auto-rotate).
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (open && r - l != or - ol) v.post(this::arrange);
        });
        touch.setEditListener(this);
    }

    /** Sideways everything stands beside each other in three lines; upright the sliders and the buttons get lines of their own. */
    private void arrange() {
        final android.util.DisplayMetrics screen = activity.getResources().getDisplayMetrics();
        final boolean tall = screen.heightPixels > screen.widthPixels;
        // Big letters (the phone's font size) take the sliders' room: the panel gets wider with them.
        final float letters = Math.max(1f, activity.getResources().getConfiguration().fontScale);
        final int wide = Math.min(Math.round(dp(620) * letters),
                Math.round(screen.widthPixels * (tall ? 0.94f : letters > 1.1f ? 0.84f : 0.72f)));
        panel.getLayoutParams().width = wide;
        ((ViewGroup) power.getParent()).removeView(power);
        if (tall) panel.addView(power, 1, Ui.matchWidth(0));
        else head.addView(power, head.getChildCount() - 1, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        // A long name must not push the switch or the ⇅ out.
        selection.setMaxWidth(Math.max(dp(90), wide - Math.round((tall ? dp(95) : dp(215)) * letters) - dp(110)));
        hint.setText(tall ? "" : Tr.t("Drag to move · Pinch to resize"));
        for (LinearLayout line : new LinearLayout[] {sliders, actions}) {
            line.setOrientation(tall ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            line.setGravity(tall ? Gravity.NO_GRAVITY : Gravity.CENTER_VERTICAL);
            for (int i = 0; i < 2; ++i) {
                final LinearLayout.LayoutParams at = tall ? Ui.matchWidth(i == 0 ? 0 : dp(6))
                        : new LinearLayout.LayoutParams(line == actions && i == 1 ? ViewGroup.LayoutParams.WRAP_CONTENT : 0,
                                ViewGroup.LayoutParams.WRAP_CONTENT, line == actions && i == 1 ? 0f : 1f);
                if (!tall && line == sliders && i == 1) at.leftMargin = dp(16);
                line.getChildAt(i).setLayoutParams(at);
            }
        }
        panel.requestLayout();
    }

    boolean isOpen() { return open; }

    /** Opens over the game, which the host has paused; what is saved now is what Cancel goes back to. */
    void open() {
        final AppSettings settings = host.settings();
        savedLayout = settings.touchLayout();
        savedPortraitLayout = settings.touchLayoutPortrait();
        savedFixed = settings.fixedStick();
        savedOpacity = settings.touchOpacity();
        touch.setOpacity(savedOpacity);
        touch.setFixedStick(savedFixed);
        touch.setEditMode(true);
        touch.beginScaleAll();
        arrange();
        place(false);
        panel.setAlpha(1f);
        root.setVisibility(View.VISIBLE);
        open = true;
        refresh();
    }

    void save() {
        if (!open) return;
        final AppSettings settings = host.settings();
        settings.setTouchLayout(touch.landscapeLayout());
        settings.setTouchLayoutPortrait(touch.portraitLayout());
        settings.setFixedStick(touch.fixedStick());
        settings.setTouchOpacity(touch.opacity());
        close();
    }

    void cancel() {
        if (!open) return;
        touch.setEditMode(false);
        touch.setLayouts(savedLayout, savedPortraitLayout);
        touch.setFixedStick(savedFixed);
        touch.setOpacity(savedOpacity);
        close();
    }

    private void close() {
        open = false;
        touch.setEditMode(false);
        root.setVisibility(View.GONE);
        host.onEditorClosed();
    }

    @Override
    public void onEditSelect(String key) {
        if (key == null) touch.beginScaleAll();  // the size slider scales everything from here
        refresh();
        if (key != null) placeAwayFrom(key);
    }

    @Override
    public void onEditDrag(boolean active) {
        panel.animate().alpha(active ? 0.15f : 1f).setDuration(120).start();
        if (!active && touch.selected() != null) placeAwayFrom(touch.selected());
    }

    @Override
    public void onEditScaled(String key) {
        showSize(Math.round(touch.scaleOf(key) * 100));
    }

    @Override
    public void onEditSkin() {
        refresh();
    }

    /**
     * Change image or Reset image for the selected control. A stick or the D-pad has more than one
     * picture (TouchSkins.parts): which one is asked first, by its name and file name.
     */
    private void choosePart(boolean reset) {
        final String key = touch.selected();
        if (key == null) return;
        if (!AppFiles.hasFileAccess(activity)) {
            Toast.makeText(activity, Tr.t("Needs \"All files access\" for this app, to write ") + AppFiles.HOME
                    + "/TouchSkins.", Toast.LENGTH_LONG).show();
            return;
        }
        final List<String> offered = reset ? shownParts(key) : java.util.Arrays.asList(TouchSkins.parts(key));
        if (offered.isEmpty()) return;
        if (offered.size() == 1) {
            if (reset) TouchSkins.resetPictures(activity, offered.toArray(new String[0]), host::onSkinChanged);
            else TouchSkins.pickImage(activity, offered.get(0));
            return;
        }
        final Sheet sheet = new Sheet(activity, reset ? Tr.t("Reset image") : Tr.t("Change image"),
                TouchControlsView.nameOf(key));
        for (String id : offered) {
            sheet.action(TouchSkins.partName(id), id + ".png", false, false, () -> {
                if (reset) TouchSkins.resetPictures(activity, new String[] {id}, host::onSkinChanged);
                else TouchSkins.pickImage(activity, id);
            });
        }
        if (reset) {
            sheet.action(Tr.t("All of them"), null, false, false,
                    () -> TouchSkins.resetPictures(activity, offered.toArray(new String[0]), host::onSkinChanged));
        }
        sheet.action(Tr.t("Cancel"), null, false, false, null).show();
    }

    /** The skin's pictures the control shows now: a stick's own part, else the one both sticks share. */
    private List<String> shownParts(String key) {
        final List<String> shown = new ArrayList<>();
        for (String id : TouchSkins.parts(key)) {
            final String shared = TouchSkins.shared(id);
            if (touch.hasPicture(id)) shown.add(id);
            else if (shared != null && touch.hasPicture(shared)) shown.add(shared);
        }
        return shown;
    }

    /** Size: the selected control's, or every control's together (relative, from 100%). */
    private void applySize(int percent) {
        final String key = touch.selected();
        if (key != null) touch.setScale(key, percent / 100f);
        else touch.scaleAll(percent / 100f);
    }

    private void refresh() {
        final String key = touch.selected();
        selection.setText(key != null ? TouchControlsView.nameOf(key) : Tr.t("All Controls"));
        // Shown or off, for the selected one; without one the line says how the editor works.
        final boolean tall = power.getParent() != head;
        hint.setVisibility(key == null || tall ? View.VISIBLE : View.GONE);  // empty upright: it keeps the ⇅ at the edge
        power.setVisibility(key == null ? View.GONE : View.VISIBLE);
        final boolean off = key != null && touch.isOff(key);
        power.removeAllViews();
        if (key != null) {
            final TextView state = Ui.text(activity, off ? Tr.t("Off") : Tr.t("Shown"), 13, off ? Ui.DANGER_TEXT : Ui.TEXT);
            state.setTypeface(Ui.MEDIUM);
            power.addView(state, tall ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) : margins(0, 0));
            final View toggle = Ui.toggle(activity, !off);
            ((LinearLayout.LayoutParams) toggle.getLayoutParams()).leftMargin = dp(8);
            power.addView(toggle);
            power.setContentDescription(TouchControlsView.nameOf(key) + ": " + state.getText());
        }
        offNote.setText(off ? TouchControlsView.offNote(key) : "");
        offNote.setVisibility(off ? View.VISIBLE : View.GONE);
        showSize(key != null ? Math.round(touch.scaleOf(key) * 100) : 100);
        quiet = true;
        opacity.setProgress((Math.round(touch.opacity() * 100) - OPACITY_MIN) / STEP);
        quiet = false;
        stickChip.setText(touch.fixedStick() ? Tr.t("Left Stick: Fixed") : Tr.t("Left Stick: Floating"));
        resetChip.setEnabled(key != null);
        resetChip.setAlpha(key != null ? 1f : 0.4f);
        // Pictures: for a selected control, with file access; Reset image where the skin has one.
        final boolean files = AppFiles.hasFileAccess(activity);
        final boolean pictured = key != null && !shownParts(key).isEmpty();
        imageChip.setEnabled(key != null && files);
        imageChip.setAlpha(key != null && files ? 1f : 0.4f);
        resetImageChip.setEnabled(files && pictured);
        resetImageChip.setAlpha(files && pictured ? 1f : 0.4f);
        final String skin = host.settings().touchSkin();
        skinLabel.setText(!files ? Tr.t("Pictures need \"All files access\".")
                : Tr.t("Skin: ") + (skin.isEmpty() ? Tr.t("Default") : skin));
    }

    private void showSize(int percent) {
        quiet = true;
        size.setProgress((Math.max(SIZE_MIN, Math.min(SIZE_MAX, percent)) - SIZE_MIN) / STEP);
        sizeValue.setText(percent + "%");
        quiet = false;
    }

    /** Top, unless the control sits under the panel there: then the bottom (and back). */
    private void placeAwayFrom(String key) {
        if (panel.getHeight() == 0) return;
        final float[] b = touch.bounds(key);
        final int w = root.getWidth(), h = root.getHeight(), pw = panel.getWidth(), ph = panel.getHeight();
        final float left = (w - pw) / 2f, right = left + pw;
        final boolean underTop = b[0] + b[2] > left && b[0] - b[2] < right && b[1] - b[2] < dp(8) + ph;
        final boolean underBottom = b[0] + b[2] > left && b[0] - b[2] < right && b[1] + b[2] > h - dp(8) - ph;
        if (!atBottom && underTop) place(true);
        else if (atBottom && underBottom) place(false);
    }

    private void place(boolean bottom) {
        atBottom = bottom;
        final FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) panel.getLayoutParams();
        params.gravity = (bottom ? Gravity.BOTTOM : Gravity.TOP) | Gravity.CENTER_HORIZONTAL;
        params.topMargin = params.bottomMargin = dp(8);
        panel.setLayoutParams(params);
    }

    private LinearLayout sliderGroup(String label, SeekBar bar, TextView value) {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final TextView name = Ui.caption(activity, label);
        row.addView(name);
        final LinearLayout.LayoutParams minus = new LinearLayout.LayoutParams(dp(40), dp(40));
        minus.leftMargin = dp(8);
        row.addView(stepButton("−", bar, -1), minus);
        row.addView(bar, new LinearLayout.LayoutParams(0, dp(40), 1f));
        row.addView(stepButton("+", bar, 1), new LinearLayout.LayoutParams(dp(40), dp(40)));
        row.addView(value, margins(dp(4), 0));
        return row;
    }

    /** A round − or + beside a slider: one step, for exact sizes without a steady finger. */
    private TextView stepButton(String sign, SeekBar bar, int direction) {
        final TextView b = Ui.text(activity, sign, 16, Ui.TEXT);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(Ui.touchBox(activity, Ui.SURFACE, Ui.BORDER_STRONG, 20));
        b.setOnClickListener(v -> {
            final int next = Math.max(0, Math.min(bar.getMax(), bar.getProgress() + direction));
            if (next == bar.getProgress()) return;
            bar.setProgress(next);
            if (bar == size) applySize(SIZE_MIN + next * STEP);
            else touch.setOpacity((OPACITY_MIN + next * STEP) / 100f);
        });
        return b;
    }

    private SeekBar slider(int min, int max) {
        final SeekBar bar = new SeekBar(activity);
        bar.setMax((max - min) / STEP);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.TEXT));
        bar.setThumbTintList(ColorStateList.valueOf(Color.WHITE));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.BORDER_STRONG));
        return bar;
    }

    private TextView value() {
        final TextView v = Ui.text(activity, "", 12, Ui.TEXT);
        v.setTypeface(Ui.MONO);
        v.setGravity(Gravity.END);
        v.setMinWidth(dp(40));
        return v;
    }

    private TextView chip(String label, View.OnClickListener onClick) {
        final TextView chip = Ui.text(activity, label, 12, Ui.TEXT);
        chip.setTypeface(Ui.MEDIUM);
        chip.setGravity(Gravity.CENTER);
        chip.setSingleLine(true);
        chip.setPadding(dp(10), dp(7), dp(10), dp(7));
        chip.setMinHeight(dp(40));
        chip.setBackground(Ui.touchBox(activity, Ui.SURFACE, Ui.BORDER_STRONG, 8));
        chip.setOnClickListener(onClick);
        return chip;
    }

    private LinearLayout.LayoutParams margins(int left, int top) {
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        params.leftMargin = left;
        params.topMargin = top;
        return params;
    }

    private int dp(float value) { return Ui.dp(activity, value); }

    private abstract static class Listener implements SeekBar.OnSeekBarChangeListener {
        @Override public void onStartTrackingTouch(SeekBar bar) {}
        @Override public void onStopTrackingTouch(SeekBar bar) {}
    }
}
