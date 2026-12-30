package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

/**
 * Co-op from the start screen: which room is chosen here, before the game loads, so that the room is there as soon as the
 * game is. `go` gets the wish (CoopRules), which travels to the game's co-op window (GameActivity.openCoop, CoopWindow.begin).
 */
final class CoopStart {
    private CoopStart() {}

    static void show(Activity activity, Consumer<String> go) {
        final Sheet[] sheet = new Sheet[1];
        final Consumer<String> choose = wish -> {
            sheet[0].dismiss();
            go.accept(wish);
        };
        final LinearLayout content = column(activity);
        final Runnable draw = () -> Ui.redraw(content, () -> fill(activity, content, choose));
        draw.run();
        final LinearLayout foot = new LinearLayout(activity);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        final boolean wide = wide(activity);
        button(foot, Tr.t("Cancel"), v -> sheet[0].dismiss());
        foot.addView(new View(activity), new LinearLayout.LayoutParams(0, 1, 1f));
        button(foot, wide ? Tr.t("Co-op Settings") : Tr.t("Settings"), v -> CoopSettings.show(activity, draw, null));
        final TextView help = button(foot, wide || !largeLetters(activity) ? Tr.t("How to Play") : "?", v -> CoopWindow.help(activity));
        if ("?".contentEquals(help.getText())) help.setMinWidth(Ui.dp(activity, 44));
        help.setContentDescription(Tr.t("How to Play"));
        sheet[0] = new Sheet(activity, Tr.t("Co-op") + "  ·  Beta", null).view(content).footer(foot);
        sheet[0].show();
        CoopRelay.refresh(activity, draw);
    }

    private static void fill(Activity activity, LinearLayout content, Consumer<String> go) {
        content.removeAllViews();
        final boolean wide = wide(activity), online = !CoopRelay.address(activity).isEmpty();
        content.addView(Ui.text(activity, Tr.t("Choose now: the game opens first, then your room is ready at once."), 12.5f, Ui.SECONDARY));
        final String again = CoopRules.again(CoopSettings.last(activity), CoopSettings.lastAge(activity));
        if (!again.isEmpty() && (online || !CoopRules.internet(again))) {
            final TextView last = Ui.textButton(activity, CoopSettings.wishName(again), Ui.PRIMARY, v -> go.accept(again));
            content.addView(last, Ui.matchWidth(Ui.dp(activity, 10)));
        }
        content.addView(Ui.caption(activity, Tr.t("Same Wi-Fi")), Ui.matchWidth(Ui.dp(activity, 12)));
        content.addView(cards(activity, wide,
                card(activity, R.drawable.ic_coop_host, Tr.t("Host a Room"), Tr.t("Player 1"), true, () -> go.accept(CoopRules.HOST)),
                card(activity, R.drawable.ic_coop_join, Tr.t("Join a Room"), Tr.t("Player 2"), true, () -> go.accept(CoopRules.BROWSE))),
                Ui.matchWidth(Ui.dp(activity, 6)));
        content.addView(Ui.caption(activity, Tr.t("Internet")), Ui.matchWidth(Ui.dp(activity, 12)));
        content.addView(cards(activity, wide,
                card(activity, R.drawable.ic_coop_host, Tr.t("Private Room"), Tr.t("Player 1, friends with the code"), online, () -> go.accept(CoopRules.PRIVATE)),
                card(activity, R.drawable.ic_coop, Tr.t("Public Room"), Tr.t("Player 1, anyone may join"), online, () -> go.accept(CoopRules.PUBLIC)),
                card(activity, R.drawable.ic_coop_join, Tr.t("Join a Room"), Tr.t("Player 2, by code or list"), online, () -> askCode(activity, go))),
                Ui.matchWidth(Ui.dp(activity, 6)));
        if (online) {
            content.addView(Ui.text(activity, Tr.t("Others see your name \"{name}\", your patch and your mods. Change the name in Co-op Settings.")
                    .replace("{name}", CoopSettings.nick(activity)), 12, Ui.MUTED), Ui.matchWidth(Ui.dp(activity, 6)));
        } else {
            content.addView(Ui.text(activity, CoopRelay.needsUpdate(activity) ? Tr.t("Co-op over the internet needs a newer app version.")
                    : Tr.t("Co-op over the internet isn't available right now. Playing on the same Wi-Fi still works."), 12, Ui.PENDING),
                    Ui.matchWidth(Ui.dp(activity, 6)));
        }
        final CoopRules.Phone phone = CoopCheck.look(activity);
        content.addView(CoopCheck.box(activity, phone, CoopCheck.lines(phone, true), what -> {
            CoopCheck.fix(activity, what);
            Ui.redraw(content, () -> fill(activity, content, go));
        }), Ui.matchWidth(Ui.dp(activity, 12)));
    }

    /** The code is typed while nothing has to be waited for; the public rooms are listed by the game. */
    private static void askCode(Activity activity, Consumer<String> go) {
        final EditText code = new EditText(activity);
        code.setSingleLine(true);
        code.setHint("K7QX2M");
        code.setHintTextColor(Ui.MUTED);
        code.setTextColor(Ui.TEXT);
        code.setTextSize(24);
        code.setLetterSpacing(0.25f);
        code.setGravity(Gravity.CENTER);
        code.setTypeface(Typeface.DEFAULT_BOLD);
        code.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        code.setFilters(new InputFilter[] {new InputFilter.AllCaps(), new InputFilter.LengthFilter(CoopView.CODE_LENGTH)});
        final int pad = Ui.dp(activity, 10);
        code.setPadding(pad, pad, pad, pad);
        code.setBackground(Ui.box(activity, Ui.BG, Ui.BORDER_STRONG, 10));
        final TextView note = Ui.text(activity, Tr.t("Player 1 sees it on their screen after tapping Host a Room."), 12.5f, Ui.SECONDARY);
        new Sheet(activity, Tr.t("Type the room code"), null)
                .view(note)
                .view(code)
                .actionIf(Tr.t("Join"), true, () -> {
                    final String wish = CoopRules.CODE + code.getText().toString().trim();
                    if (CoopRules.wish(wish).isEmpty()) {
                        note.setText(Tr.t("A code has 6 characters and never 0, O, 1, I or L. Check it again."));
                        note.setTextColor(Ui.PENDING);
                        return false;
                    }
                    go.accept(wish);
                    return true;
                })
                .action(Tr.t("Public Rooms"), null, false, false, () -> go.accept(CoopRules.JOIN))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    // --- pieces ----------------------------------------------------------------------------------------

    private static boolean wide(Activity activity) {
        final android.util.DisplayMetrics m = activity.getResources().getDisplayMetrics();
        return m.widthPixels * 0.9f / m.density >= 480;
    }

    private static LinearLayout column(Activity activity) {
        final LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    /** Large letters on an upright phone: three buttons with their whole names don't fit beside each other. */
    static boolean largeLetters(android.content.Context context) { return context.getResources().getConfiguration().fontScale > 1.15f; }

    private static TextView button(LinearLayout foot, String label, View.OnClickListener click) {
        final TextView button = Ui.textButton(foot.getContext(), label, Ui.PLAIN, click);
        final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (foot.getChildCount() > 1) at.leftMargin = Ui.dp(foot.getContext(), 8);
        foot.addView(button, at);
        return button;
    }

    /** Beside each other on a wide screen, else under each other. */
    private static View cards(Activity activity, boolean wide, View... cards) {
        final LinearLayout all = new LinearLayout(activity);
        all.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        all.setBaselineAligned(false);
        for (int i = 0; i < cards.length; ++i) {
            final LinearLayout.LayoutParams at = wide ? new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0 && wide) at.leftMargin = Ui.dp(activity, 8);
            else if (i > 0) at.topMargin = Ui.dp(activity, 6);
            all.addView(cards[i], at);
        }
        return all;
    }

    private static View card(Activity activity, int icon, String title, String role, boolean on, Runnable run) {
        final LinearLayout card = new LinearLayout(activity);
        card.setGravity(Gravity.CENTER_VERTICAL);
        final int pad = Ui.dp(activity, 10);
        card.setPadding(pad, pad, pad, pad);
        card.setMinimumHeight(Ui.dp(activity, 52));
        card.setBackground(Ui.touchBox(activity, Ui.CARD, on ? Ui.GOLD : Ui.BORDER, Ui.RADIUS_CARD));
        card.addView(Ui.icon(activity, icon, on ? Ui.GOLD2 : Ui.MUTED, 22));
        final LinearLayout words = column(activity);
        words.setPadding(pad, 0, 0, 0);
        final TextView name = Ui.text(activity, title, 14.5f, on ? Ui.TEXT : Ui.MUTED);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        words.addView(name);
        words.addView(Ui.text(activity, role, 11.5f, Ui.SECONDARY));
        card.addView(words, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (on) card.setOnClickListener(v -> run.run());
        else card.setAlpha(0.6f);
        return card;
    }
}
