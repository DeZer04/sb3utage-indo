package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Who made what, where players see it: the Credits sheet (the game's menu > System, the start screen), a
 * splash over the first seconds of each game start and a small "SB3Utage · DeZer04" while the game is on its
 * title and menus. With Full Indo + Sin-Nohara Textures, Sin-Nohara's name is on most menu textures, which
 * read as if the port were theirs (the user, 2026-11-28); these say whose the port and the translation are,
 * whatever the patch.
 */
final class Credits {
    private Credits() {}

    static final String AUTHOR = "DeZer04";

    /** The patch's textures in a few words: null for a patch without textures of its own. */
    static String textures(String patch) {
        if (GamePatch.FULL.equals(patch)) return AUTHOR;
        if (GamePatch.FULL_SN.equals(patch)) return Tr.t("Sin-Nohara, completed by DeZer04");
        return null;
    }

    // --- the sheet ----------------------------------------------------------------------------------

    static void show(Activity activity) {
        final LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        role(list, Tr.t("Android port"), AUTHOR,
                Tr.t("The recompiled game, its renderer, sound and controls, and this app."), true);
        role(list, Tr.t("Indonesian translation"), AUTHOR,
                Tr.t("The text, menus and subtitles, and the textures of Full Patch Indo."), false);
        role(list, Tr.t("Full Indo + Sin-Nohara Textures"), "Sin-Nohara · " + AUTHOR,
                Tr.t("Most menu and title textures by Sin-Nohara, the rest by DeZer04."), false);
        role(list, Tr.t("Menu and touch button design"), "hikki@datfooldive", null, false);
        role(list, Tr.t("Based on"), "xu@shiinobu", Tr.t("The Sengoku Basara 2 Heroes port."), false);
        new Sheet(activity, Tr.t("Credits"), Tr.t("SB3Utage: Sengoku BASARA 3 Utage for Android"))
                .view(list)
                .paragraph(Tr.t("Based on NSMB-Wii-Multiplayer-Recompilation (WitherBlitz) and WiiCompiled (GPLv3). Renderer techniques studied from Dolphin (GPLv2+)."))
                .note(Tr.t("Touch control icons from game-icons.net by Lorc, Delapouite and contributors "
                        + "(CC BY 3.0).") + "\n" + Tr.t("Thanks to the testers, and to everyone who supports "
                        + "the project on Saweria."))
                .action(Tr.t("Support the project on Saweria"), "saweria.co/deozz", true, false,
                        () -> open(activity, LauncherActivity.SAWERIA_URL))
                .action(Tr.t("Support on Telegram"), "t.me/deoexp", false, false, () -> LogShare.openTelegram(activity))
                .action(Tr.t("Close"), null, false, false, null)
                .show();
    }

    private static void role(LinearLayout list, String role, String name, String about, boolean first) {
        final Activity a = (Activity) list.getContext();
        final LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.VERTICAL);
        row.addView(Ui.text(a, role, 12, Ui.MUTED));
        final TextView who = Ui.text(a, name, 16, Ui.TEXT);
        who.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(who);
        if (about != null) row.addView(Ui.text(a, about, 12, Ui.SECONDARY));
        list.addView(row, Ui.matchWidth(first ? 0 : Ui.dp(a, 12)));
    }

    private static void open(Activity activity, String url) {
        try {
            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (ActivityNotFoundException ignored) {
            // no browser
        }
    }

    // --- over the game ------------------------------------------------------------------------------

    /** How long the splash stays at a game start, then fades. A tap ends it sooner. */
    private static final long SPLASH_MS = 3500, FADE_MS = 400;

    /**
     * Over the first seconds of a game start (the game starts under it, nothing waits): the app, its author
     * and the patch's textures. Added on top of `activity`'s views.
     */
    static void showSplash(Activity activity, String patch) {
        final FrameLayout splash = new FrameLayout(activity);
        splash.setBackgroundColor(0xF20C0D11);
        splash.setClickable(true);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        final TextView title = centered(activity, "SB3Utage", 30, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        box.addView(centered(activity, "Sengoku BASARA 3 Utage · Android", 13, Ui.MUTED));
        final View mark = new View(activity);
        mark.setBackground(Ui.box(activity, Ui.ACCENT, 0, Ui.RADIUS_PILL));
        final LinearLayout.LayoutParams markParams = new LinearLayout.LayoutParams(Ui.dp(activity, 36), Ui.dp(activity, 4));
        markParams.topMargin = Ui.dp(activity, 14);
        box.addView(mark, markParams);
        line(box, Tr.t("Android port & Indonesian translation"), AUTHOR, 16);
        final String textures = textures(patch);
        if (textures != null) line(box, Tr.t("Textures"), textures, 10);
        final TextView links = centered(activity, "t.me/deoexp  ·  saweria.co/deozz", 12, Ui.MUTED);
        final LinearLayout.LayoutParams linkParams = Ui.matchWidth(Ui.dp(activity, 18));
        box.addView(links, linkParams);
        splash.addView(box, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        activity.addContentView(splash, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        final Runnable fade = () -> {
            if (splash.getParent() == null || splash.getTag() != null) return;
            splash.setTag("fading");
            splash.animate().alpha(0f).setDuration(FADE_MS).withEndAction(() -> {
                final ViewGroup parent = (ViewGroup) splash.getParent();
                if (parent != null) parent.removeView(splash);
            });
        };
        splash.setOnClickListener(v -> fade.run());
        splash.postDelayed(fade, SPLASH_MS);
    }

    private static void line(LinearLayout box, String role, String name, int topDp) {
        final Activity a = (Activity) box.getContext();
        box.addView(centered(a, role, 12, Ui.SECONDARY), Ui.matchWidth(Ui.dp(a, topDp)));
        final TextView who = centered(a, name, 20, Ui.TEXT);
        who.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(who);
    }

    private static TextView centered(Activity activity, String text, float sp, int color) {
        final TextView view = Ui.text(activity, text, sp, color);
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        return view;
    }

    /**
     * "SB3Utage · DeZer04", small at the top middle of the screen, shown while the game is on its title and
     * menus (setVisible from GameActivity's menu poll). Below the performance overlay when that is on.
     */
    static TextView addMark(Activity activity, boolean belowOverlay) {
        final TextView mark = Ui.text(activity, "SB3Utage · " + AUTHOR, 11, 0xB3FFFFFF);
        mark.setShadowLayer(Ui.dp(activity, 2), 0, Ui.dp(activity, 1), 0xCC000000);
        mark.setClickable(false);
        mark.setFocusable(false);
        mark.setVisibility(View.GONE);
        final FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        params.topMargin = Ui.dp(activity, belowOverlay ? 30 : 6);
        activity.addContentView(mark, params);
        return mark;
    }
}
