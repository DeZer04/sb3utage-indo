package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * Co-op Settings: everything that matters for playing together, in one window, from the co-op window and the game's menu.
 * First what player 1 decides for both phones (the runtime's NetplayLobby plan takes it from this phone's settings when
 * player 1 taps Start), then what is this phone's own; the button delay in frames and playing with a PC are under Advanced.
 * The settings are the ordinary ones, under the same names as in the game's menu; only the smoothness is co-op's own.
 */
final class CoopSettings {
    private static final int AUTO = CoopRules.AUTO, FAST = CoopRules.FAST, STEADY = CoopRules.STEADY;
    private static final int[] DELAYS = {2, 3, 4, 5, 6, 8};
    private static final int NICK_LENGTH = 16;
    /** What the running game read when it started: Cutscene 60, All Ougi and 60 FPS with 2 Players count for a room only after a restart. -1: no game. */
    private static int started = -1;

    /**
     * 60 FPS with 2 Players waits for the engine's part of it (feature/coop-60: [video] two_player_60 and
     * GameActivity.nativeSetTwoPlayer60), and so does 20 FPS there: before it no FPS Limit reaches a battle for two. While
     * this is false neither is offered, Config.toml has no line for it and nothing native is called.
     */
    static final boolean TWO_PLAYER_60 = false;

    private final Activity activity;
    private final Runnable changed;
    private final Runnable restart;  // null: no game to start again
    private final boolean wide;
    private final LinearLayout content;
    private AppSettings settings;
    private boolean advanced;

    private CoopSettings(Activity activity, Runnable changed, Runnable restart) {
        this.activity = activity;
        this.changed = changed;
        this.restart = restart;
        final android.util.DisplayMetrics screen = activity.getResources().getDisplayMetrics();
        wide = screen.widthPixels * 0.9f / screen.density >= 480;
        content = column();
    }

    /** `changed` runs after each change, `restart` starts the game again into the co-op window (null outside the game). */
    static void show(Activity activity, Runnable changed, Runnable restart) {
        final CoopSettings page = new CoopSettings(activity, changed, restart);
        page.draw();
        new Sheet(activity, Tr.t("Co-op Settings"), null).view(page.content).action(Tr.t("Done"), null, true, false, null).show();
    }

    /** The game reads its Config.toml now. */
    static void gameStarted(AppSettings settings) { started = atStart(settings); }

    private static int atStart(AppSettings settings) {
        return (settings.cutscene60() ? 1 : 0) | (settings.ownOugi() ? 2 : 0) | (sixty(settings) ? 4 : 0);
    }

    /** What battles for two run at with these settings and this engine. */
    static int battleFps(AppSettings settings) {
        return !TWO_PLAYER_60 ? CoopRules.BATTLE_FPS : sixty(settings) ? 60 : CoopRules.battleFps(settings.fpsLimit());
    }

    /** Battles for two at 60: chosen, with an engine that can, and no lower FPS Limit. */
    static boolean sixty(AppSettings settings) { return TWO_PLAYER_60 && settings.twoPlayer60() && settings.fpsLimit() >= 60; }

    // --- co-op's own preferences ---------------------------------------------------------------------

    /** MODE_MULTI_PROCESS: the start screen writes them too, and the game is another process. */
    @SuppressWarnings("deprecation")
    static SharedPreferences prefs(Context context) { return context.getSharedPreferences("coop", Context.MODE_PRIVATE | Context.MODE_MULTI_PROCESS); }

    private static int smoothness(Context context) { return CoopRules.smoothness(prefs(context).getInt("delay", AUTO)); }

    /** The button delay to host with (nativeCoopHost, nativeCoopHostRelay). */
    static int frames(Context context, boolean internet) { return CoopRules.frames(smoothness(context), internet); }

    /** The last room, for one tap back into the like of it: a wish (CoopRules), and how long ago it was. */
    static String last(Context context) { return prefs(context).getString("last", ""); }
    static long lastAge(Context context) { return System.currentTimeMillis() - prefs(context).getLong("last_at", 0); }
    static void setLast(Context context, String wish) {
        if (!wish.equals(last(context)) || lastAge(context) > 60_000L) {
            prefs(context).edit().putString("last", wish).putLong("last_at", System.currentTimeMillis()).apply();
        }
    }

    /** What the button to the last room says. */
    static String wishName(String wish) {
        return wish.equals(CoopRules.HOST) ? Tr.t("Host Again: Same Wi-Fi")
                : wish.equals(CoopRules.PRIVATE) ? Tr.t("Host Again: Private Room")
                : wish.equals(CoopRules.PUBLIC) ? Tr.t("Host Again: Public Room")
                : wish.startsWith(CoopRules.CODE) ? Tr.t("Back to Room {code}").replace("{code}", wish.substring(CoopRules.CODE.length()))
                : wish.startsWith(CoopRules.SEEK) ? Tr.t("Join {name} Again").replace("{name}", wish.substring(CoopRules.SEEK.length()))
                : Tr.t("Join with a New Code");
    }

    static boolean crossPlay(Context context) { return prefs(context).getBoolean("crossplay", false); }

    /** This player's name in internet rooms: their choice, else the phone's model (its own name may hold a real one). */
    static String nick(Context context) {
        final String chosen = prefs(context).getString("nick", "").trim();
        final String name = chosen.isEmpty() ? android.os.Build.MODEL : chosen;
        return name == null || name.isEmpty() ? "Player" : name.length() > NICK_LENGTH ? name.substring(0, NICK_LENGTH) : name;
    }

    static void rename(Activity activity, Runnable changed) {
        final EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setText(nick(activity));
        field.setTextColor(Ui.TEXT);
        field.setTextSize(16);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(NICK_LENGTH)});
        final int pad = Ui.dp(activity, 12);
        field.setPadding(pad, pad, pad, pad);
        field.setBackground(Ui.box(activity, Ui.BG, Ui.BORDER_STRONG, 10));
        new Sheet(activity, Tr.t("Your name in the room"), Tr.t("The other player sees it, and in a public room everyone who "
                + "looks at the list. Don't use your real name."))
                .view(field)
                .action(Tr.t("Save"), null, true, false, () -> {
                    prefs(activity).edit().putString("nick", field.getText().toString().trim()).apply();
                    changed.run();
                })
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    // --- the window ------------------------------------------------------------------------------------

    private void draw() { Ui.redraw(content, this::fill); }

    private void fill() {
        settings = new AppSettings(activity);
        content.removeAllViews();
        if (inSession()) {
            content.addView(note(Tr.t("You are playing co-op now: changes count from the next room."), Ui.PENDING), Ui.matchWidth(dp(2)));
        } else if (started >= 0 && started != atStart(settings) && restart != null) {
            final LinearLayout again = row();
            final View words = Ui.text(activity, Tr.t("One change needs the game to start again before you host."), 12.5f, Ui.TEXT);
            words.setPadding(0, 0, dp(10), 0);
            again.addView(words, weight(0));
            final View button = Ui.chip(activity, Tr.t("Restart Now"), true, true, v -> restart.run());
            again.addView(button);
            again.setPadding(dp(12), dp(8), dp(12), dp(8));
            again.setBackground(Ui.box(activity, Ui.PENDING_BG, Ui.PENDING, Ui.RADIUS_CARD));
            content.addView(again, Ui.matchWidth(dp(2)));
        }
        content.addView(Ui.caption(activity, Tr.t("Player 1 decides for both")), Ui.matchWidth(dp(6)));
        content.addView(Ui.text(activity, Tr.t("When you host, both phones play with these. When you join, player 1's count."),
                12.5f, Ui.SECONDARY));
        final List<View> cards = new ArrayList<>();
        content.addView(smoothnessCard(), Ui.matchWidth(dp(8)));
        cards.add(battleCard());
        cards.add(choice(Tr.t("Camera Distance"), settings.cameraDistance() > 2 ? Tr.t("In co-op 1.5x at most; your 2x counts as that.")
                        : Tr.t("Farther shows more of the battle and is heavier."),
                new String[] {AppSettings.cameraDistanceLabel(0), AppSettings.cameraDistanceLabel(1), AppSettings.cameraDistanceLabel(2)},
                Math.min(2, settings.cameraDistance()), which -> settings.setCameraDistance(which)));
        cards.add(choice(Tr.t("Talk Box with 2 Players"), Tr.t("Face, name and text in battle. The voices always play."),
                new String[] {Tr.t("Show"), Tr.t("Hide")}, settings.hideTalk2p() ? 1 : 0, which -> settings.setHideTalk2p(which == 1)));
        cards.add(toggle(Tr.t("Cutscene 60 FPS"), settings.fpsLimit() >= 60 ? Tr.t("Smoother 3D cutscenes, heavier for both phones.")
                : Tr.t("Needs the FPS Limit off (game menu > Performance)."), settings.cutscene60(), settings.fpsLimit() >= 60, on -> settings.setCutscene60(on)));
        cards.add(toggle(Tr.t("All Secret Arts in Battle"), Tr.t("The game's own characters switch between theirs with L1+R2."),
                settings.ownOugi(), true, on -> settings.setOwnOugi(on)));
        for (int i = 0; i < cards.size(); i += wide ? 2 : 1) {
            content.addView(wide ? pair(cards.get(i), i + 1 < cards.size() ? cards.get(i + 1) : new View(activity)) : cards.get(i),
                    Ui.matchWidth(dp(8)));
        }

        content.addView(Ui.caption(activity, Tr.t("This phone only")), Ui.matchWidth(dp(14)));
        final LinearLayout name = card();
        name.setOrientation(LinearLayout.HORIZONTAL);
        name.setGravity(Gravity.CENTER_VERTICAL);
        name.addView(Ui.text(activity, Tr.t("Your name in the room: {name}").replace("{name}", nick(activity)), 14, Ui.TEXT), weight(0));
        name.addView(Ui.chip(activity, Tr.t("Change"), false, true, v -> rename(activity, this::changed)));
        content.addView(name, Ui.matchWidth(dp(6)));
        content.addView(Ui.text(activity, Tr.t("3D Resolution and the controls are each phone's own, in the game's menu."), 12, Ui.MUTED),
                Ui.matchWidth(dp(6)));

        final View folder = Ui.text(activity, Tr.t("Advanced") + (advanced ? "  ▾" : "  ▸"), 13, Ui.SECONDARY);
        folder.setPadding(dp(2), dp(12), dp(12), dp(8));
        folder.setOnClickListener(v -> {
            advanced = !advanced;
            draw();
        });
        content.addView(folder);
        if (!advanced) return;
        final String[] names = new String[DELAYS.length + 1];
        int now = -1;
        names[0] = Tr.t("Auto");
        final int kept = smoothness(activity);
        if (kept == AUTO) now = 0;
        for (int i = 0; i < DELAYS.length; ++i) {
            names[i + 1] = String.valueOf(DELAYS[i]);
            if (kept == DELAYS[i]) now = i + 1;
        }
        content.addView(choice(Tr.t("Button delay when you host"), Tr.t("Smoothness as a number of frames. More hides stutter, but the "
                + "buttons react later. Over the internet it is 6 at least."), names, now,
                which -> setSmoothness(which == 0 ? AUTO : DELAYS[which - 1])), Ui.matchWidth(0));
        content.addView(toggle(Tr.t("Play with a PC (experimental)"), Tr.t("Turn it on on both devices."), crossPlay(activity), true,
                on -> prefs(activity).edit().putBoolean("crossplay", on).apply()), Ui.matchWidth(dp(8)));
    }

    private View smoothnessCard() {
        final int now = smoothness(activity);
        final String about = now == AUTO ? Tr.t("Fits the connection by itself. Right for nearly everyone.")
                : now == FAST ? Tr.t("The buttons react as early as they can, but a weak connection stutters.")
                : now == STEADY ? Tr.t("Hides stutter; the buttons react a little later.")
                : Tr.t("Set to {n} frames under Advanced.").replace("{n}", String.valueOf(now));
        return choice(Tr.t("Smoothness"), about, new String[] {Tr.t("Auto"), Tr.t("Fast Response"), Tr.t("Steadiest")},
                now == AUTO ? 0 : now == FAST ? 1 : now == STEADY ? 2 : -1, which -> setSmoothness(-which));
    }

    private void setSmoothness(int value) { prefs(activity).edit().putInt("delay", value).apply(); }

    /**
     * What a battle for two runs at. The game itself draws it at 30, and today's engine leaves it there whatever the FPS Limit
     * says, a lower one too (basara_frameskip.cpp, UtageApplyFps): nothing to choose, so the card only says it. With the
     * engine of feature/coop-60 there is 60, and 20 for a weak phone; the limit the player had comes back with 30.
     */
    private View battleCard() {
        if (!TWO_PLAYER_60) {
            final LinearLayout card = card();
            card.addView(Ui.text(activity, Tr.t("Battles for Two"), 14, Ui.TEXT));
            card.addView(Ui.text(activity, Tr.t("30 FPS, as the game itself runs them. The FPS Limit doesn't change that."), 12, Ui.SECONDARY));
            return card;
        }
        final int limit = settings.fpsLimit();
        final List<Integer> steps = new ArrayList<>();
        if (TWO_PLAYER_60) steps.add(60);
        steps.add(CoopRules.BATTLE_FPS);
        steps.add(20);
        if (limit < 20) steps.add(limit);
        final String[] names = new String[steps.size()];
        for (int i = 0; i < names.length; ++i) names[i] = Tr.t("{n} FPS").replace("{n}", String.valueOf(steps.get(i)));
        return choice(Tr.t("Battles for Two"), sixty(settings) ? Tr.t("60 needs two strong phones; too slow, it goes back to 30 by itself.")
                        : Tr.t("30 FPS by the game itself. 20 if one of the phones can't keep up."),
                names, steps.indexOf(sixty(settings) ? 60 : CoopRules.battleFps(limit)), which -> setBattleFps(activity, settings, steps.get(which)));
    }

    /** The FPS Limit for battles at `fps`: only a lower one is needed, and going back to 30 brings the player's own back. */
    static void setBattleFps(Context context, AppSettings settings, int fps) {
        final int now = settings.fpsLimit();
        settings.setTwoPlayer60(fps >= 60);
        if (fps >= 60) {
            settings.setFpsLimit(60);
            return;
        }
        if (fps >= CoopRules.BATTLE_FPS) {
            if (now < CoopRules.BATTLE_FPS) settings.setFpsLimit(Math.max(CoopRules.BATTLE_FPS, prefs(context).getInt("fps_before", 0)));
            return;
        }
        if (now >= CoopRules.BATTLE_FPS) prefs(context).edit().putInt("fps_before", now).apply();
        settings.setFpsLimit(fps);
    }

    /** In a running session: nothing here counts before the next one. */
    private static boolean inSession() {
        if (started < 0) return false;
        try {
            return GameActivity.nativeSessionActive();
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }

    private void changed() {
        if (changed != null) changed.run();
        draw();
    }

    /** A setting was changed: into Config.toml, as the game's menu does it, then the game applies what it can at once. */
    private void set(Runnable change) {
        change.run();
        try {
            AppFiles.writeConfig(activity, settings);
        } catch (Exception e) {
            android.util.Log.e("Basara", "could not save the settings", e);
        }
        changed();
    }

    // --- pieces ----------------------------------------------------------------------------------------

    private View choice(String title, String about, String[] names, int now, IntConsumer pick) {
        final LinearLayout card = card();
        card.addView(Ui.text(activity, title, 14, Ui.TEXT));
        card.addView(Ui.text(activity, about, 12, Ui.SECONDARY));
        final LinearLayout chips = row();
        for (int i = 0; i < names.length; ++i) {
            final int which = i;
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            at.rightMargin = dp(5);
            chips.addView(Ui.chip(activity, names[i], i == now, true, v -> set(() -> pick.accept(which))), at);
        }
        // Narrow phones: the row can be pushed sideways.
        final HorizontalScrollView strip = new HorizontalScrollView(activity);
        strip.setHorizontalScrollBarEnabled(false);
        strip.addView(chips);
        card.addView(strip, Ui.matchWidth(dp(6)));
        return card;
    }

    private View toggle(String title, String about, boolean on, boolean enabled, Consumer<Boolean> pick) {
        final LinearLayout card = card();
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout words = column();
        words.addView(Ui.text(activity, title, 14, Ui.TEXT));
        words.addView(Ui.text(activity, about, 12, Ui.SECONDARY));
        card.addView(words, weight(0));
        words.setPadding(0, 0, dp(10), 0);
        card.addView(Ui.toggle(activity, on));
        if (!enabled) {
            card.setAlpha(0.55f);
            return card;
        }
        card.setBackground(Ui.touchBox(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        card.setOnClickListener(v -> set(() -> pick.accept(!on)));
        return card;
    }

    private View note(String text, int color) {
        final android.widget.TextView view = Ui.text(activity, text, 12.5f, Ui.TEXT);
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        view.setBackground(Ui.box(activity, (color & 0xFFFFFF) | 0x1F000000, (color & 0xFFFFFF) | 0x80000000, Ui.RADIUS_CARD));
        return view;
    }

    private LinearLayout card() {
        final LinearLayout card = column();
        card.setPadding(dp(14), dp(10), dp(12), dp(10));
        card.setBackground(Ui.box(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        return card;
    }

    private LinearLayout pair(View left, View right) {
        final LinearLayout row = new LinearLayout(activity);
        row.setBaselineAligned(false);
        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        at.leftMargin = dp(8);
        row.addView(right, at);
        return row;
    }

    private LinearLayout column() {
        final LinearLayout column = new LinearLayout(activity);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private LinearLayout row() {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private static LinearLayout.LayoutParams weight(int left) {
        final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        at.leftMargin = left;
        return at;
    }

    private int dp(float value) { return Ui.dp(activity, value); }
}
