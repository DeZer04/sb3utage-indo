package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * Button Skin, the same window in the game's menu and on the launcher's More page: the skins with a few of their pictures,
 * the one in use, sharing it and taking in somebody else's. What a file brings is only used after the player said so: a skin
 * of the same name is not written over, and a layout replaces the player's own only when asked, with the way back kept
 * (AppSettings.touchLayoutBackup). TouchSkins and TouchSkinFile do the work.
 */
final class TouchSkinSheet {
    private TouchSkinSheet() {}

    /** `changed` runs after each change; `makeOwn` opens the layout editor, null where there is none (the launcher). */
    static void show(Activity activity, Runnable changed, Runnable makeOwn) {
        if (!AppFiles.hasFileAccess(activity)) {
            new Sheet(activity, Tr.t("Button Skin"), Tr.t("Needs \"All files access\" for this app, to read ") + AppFiles.HOME + "/TouchSkins.")
                    .action(Tr.t("OK"), null, true, false, null).show();
            return;
        }
        final LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        // The one in use is first, with its Share; the order stays while the window is open.
        final List<String> names = TouchSkins.names();
        names.add(0, "");
        final String used = new AppSettings(activity).touchSkin();
        if (names.remove(used)) names.add(0, used);
        final Runnable[] draw = new Runnable[1];
        draw[0] = () -> Ui.redraw(list, () -> {
            list.removeAllViews();
            final String now = new AppSettings(activity).touchSkin(), current = names.contains(now) ? now : "";  // a deleted one draws as the default
            for (String name : names) {
                list.addView(row(activity, name, name.equals(current), changed, draw[0]), Ui.matchWidth(list.getChildCount() == 0 ? 0 : dp(activity, 8)));
            }
        });
        draw[0].run();
        final Sheet sheet = new Sheet(activity, Tr.t("Button Skin"), null).view(list);
        if (makeOwn != null) {
            sheet.action(Tr.t("Make or edit your own…"), Tr.t("In the layout editor, tap a control, then Change image: "
                    + "your pictures go into the Custom skin."), false, false, makeOwn);
        }
        sheet.action(Tr.t("Import a Skin"), null, true, false, () -> TouchSkins.pickZip(activity))
                .action(Tr.t("Done"), null, false, false, null)
                .show();
    }

    /** One skin: a few pictures, its name, how much it covers; the one in use opens with Share. */
    private static View row(Activity activity, String name, boolean chosen, Runnable changed, Runnable redraw) {
        final boolean own = name.isEmpty();
        final LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 12), dp(activity, 8));
        final LinearLayout line = new LinearLayout(activity);
        line.setGravity(Gravity.CENTER_VERTICAL);
        line.setMinimumHeight(dp(activity, 44));
        final LinearLayout pictures = new LinearLayout(activity);
        if (own) {
            pictures.addView(builtIn(activity), new LinearLayout.LayoutParams(dp(activity, 126), dp(activity, 42)));
        } else {
            final ImageView[] views = new ImageView[3];
            for (int i = 0; i < views.length; ++i) {
                views[i] = new ImageView(activity);
                views[i].setScaleType(ImageView.ScaleType.FIT_CENTER);
                pictures.addView(views[i], new LinearLayout.LayoutParams(dp(activity, 42), dp(activity, 42)));
            }
            new Thread(() -> {
                final List<Bitmap> small = TouchSkins.preview(name, views.length, dp(activity, 42));
                activity.runOnUiThread(() -> {
                    for (int i = 0; i < small.size(); ++i) views[i].setImageBitmap(small.get(i));
                });
            }, "touch-skin-list").start();
        }
        line.addView(pictures);
        final LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        final TextView title = Ui.text(activity, own ? Tr.t("Default") : name, 14.5f, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(2);
        words.addView(title);
        words.addView(Ui.text(activity, own ? Tr.t("The built-in icons.") : String.format(Locale.ROOT, Tr.t("Pictures for %d of %d controls"),
                TouchSkins.covered(TouchSkins.pictures(TouchSkins.dir(name))), TouchSkins.IDS.length), 12, Ui.SECONDARY));
        if (chosen) words.addView(Ui.text(activity, Tr.t("In use"), 12, Ui.SUCCESS));
        final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        at.leftMargin = dp(activity, 12);
        line.addView(words, at);
        row.addView(line, Ui.matchWidth(0));
        if (chosen) {
            row.setBackground(Ui.box(activity, Ui.SELECTED, Ui.ACCENT, Ui.RADIUS_CONTROL + 2));
            row.addView(Ui.textButton(activity, own ? Tr.t("Share My Layout") : Tr.t("Share This Skin"), Ui.PLAIN, v -> share(activity, name)),
                    Ui.matchWidth(dp(activity, 8)));
        } else {
            row.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL + 2));
            row.setOnClickListener(v -> {
                new AppSettings(activity).setTouchSkin(name);
                changed.run();
                redraw.run();
            });
        }
        return row;
    }

    /** The built-in icons are drawn, not files: three of them as they look on the screen. */
    private static View builtIn(Activity activity) {
        final TouchIcons icons = new TouchIcons();
        icons.setOpacity(1f);
        return new View(activity) {
            @Override
            protected void onDraw(Canvas canvas) {
                final float h = getHeight(), r = h * 0.44f, y = h * 0.54f;
                icons.button(canvas, TouchControlsView.A, TouchGlyphs.BASARA, null, "○", h * 0.5f, y, r, false, false, false);
                icons.button(canvas, TouchControlsView.Y, TouchGlyphs.ATTACK, null, "□", h * 1.5f, y, r, false, false, false);
                icons.button(canvas, TouchControlsView.L, TouchGlyphs.GUARD, null, "L1", h * 2.5f, y, r, false, false, false);
            }
        };
    }

    // --- sharing ------------------------------------------------------------------------------------

    private static final String AUTHOR = "touch_skin_author";

    /** What goes out, and where to; the built-in look only has the layout to give. */
    private static void share(Activity activity, String skin) {
        final boolean own = skin.isEmpty();
        final AppSettings settings = new AppSettings(activity);
        final android.content.SharedPreferences prefs = activity.getSharedPreferences(AUTHOR, Context.MODE_PRIVATE);
        final EditText name = field(activity, own ? Tr.t("My Layout") : skin.equals(TouchSkins.CUSTOM) ? "" : skin, Tr.t("Name of the skin"));
        final EditText author = field(activity, prefs.getString("name", ""), Tr.t("Your name (may stay empty)"));
        final boolean[] layout = {own || !settings.touchLayout().isEmpty() || !settings.touchLayoutPortrait().isEmpty()};
        final Sheet sheet = new Sheet(activity, own ? Tr.t("Share My Layout") : Tr.t("Share This Skin"), own
                ? Tr.t("The built-in icons stay in the app: what goes out is where your controls are, their size and opacity, and which are off.")
                : Tr.t("One .zip with the pictures, the name and the app's version. Whoever gets it opens it in SB3Utage: Button Skin > Import a Skin."))
                .view(name)
                .view(author);
        if (!own) {
            final LinearLayout toggle = new LinearLayout(activity);
            toggle.setGravity(Gravity.CENTER_VERTICAL);
            toggle.setMinimumHeight(dp(activity, 48));
            final Runnable[] draw = new Runnable[1];
            draw[0] = () -> {
                toggle.removeAllViews();
                final LinearLayout words = new LinearLayout(activity);
                words.setOrientation(LinearLayout.VERTICAL);
                words.addView(Ui.text(activity, Tr.t("My layout too"), 14, Ui.TEXT));
                words.addView(Ui.text(activity, Tr.t("Places, sizes, opacity and which controls are off."), 12, Ui.SECONDARY));
                toggle.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                toggle.addView(Ui.toggle(activity, layout[0]));
            };
            toggle.setOnClickListener(v -> {
                layout[0] = !layout[0];
                draw[0].run();
            });
            draw[0].run();
            sheet.view(toggle);
        }
        final java.util.function.Consumer<Boolean> go = toDownload -> {
            final TouchSkinFile.Info info = new TouchSkinFile.Info();
            info.name = TouchSkinFile.clean(name.getText().toString(), TouchSkinFile.MAX_NAME);
            if (info.name.isEmpty()) info.name = own ? Tr.t("My Layout") : skin;
            info.author = TouchSkinFile.clean(author.getText().toString(), TouchSkinFile.MAX_NAME);
            info.app = BuildConfig.VERSION_NAME;
            if (layout[0]) info.layout = settings.touchLayoutNow();
            prefs.edit().putString("name", info.author).apply();
            export(activity, skin, info, toDownload);
        };
        sheet.action(Tr.t("Share"), null, true, false, () -> go.accept(false))
                .action(Tr.t("Save to Download"), null, false, false, () -> go.accept(true))
                .show();
    }

    private static EditText field(Activity activity, String value, String hint) {
        final EditText field = new EditText(activity);
        field.setText(value);
        field.setHint(hint);
        field.setSingleLine(true);
        field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15);
        field.setTextColor(Ui.TEXT);
        field.setHintTextColor(Ui.MUTED);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        field.setFilters(new InputFilter[] {new InputFilter.LengthFilter(TouchSkinFile.MAX_NAME)});
        field.setBackground(Ui.box(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL));
        field.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8));
        field.setMinHeight(dp(activity, 44));
        return field;
    }

    private static void export(Activity activity, String skin, TouchSkinFile.Info info, boolean toDownload) {
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            File made = null;
            String problem = null;
            try {
                final File dir = toDownload ? FileBrowser.downloads() : LogShareProvider.dir(app);
                if (!toDownload) {
                    final File[] old = dir.listFiles((d, n) -> n.endsWith(TouchSkinFile.SUFFIX));  // shared earlier
                    //noinspection ResultOfMethodCallIgnored
                    if (old != null) for (File f : old) f.delete();
                }
                made = TouchSkins.export(skin, info, dir);
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("Basara", "touch skin: could not be shared", e);
                problem = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final File file = made;
            final String why = problem;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (file == null) {
                    new Sheet(activity, Tr.t("The skin couldn't be shared"), why).action(Tr.t("OK"), null, true, false, null).show();
                } else if (toDownload) {
                    Toast.makeText(activity, Tr.t("Saved in Download: ") + file.getName(), Toast.LENGTH_LONG).show();
                } else {
                    final Uri uri = new Uri.Builder().scheme("content").authority(LogShareProvider.authority()).appendPath(file.getName()).build();
                    final Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_SUBJECT, info.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    send.setClipData(ClipData.newRawUri(file.getName(), uri));
                    activity.startActivity(Intent.createChooser(send, Tr.t("Share This Skin")));
                }
            });
        }, "touch-skin-share").start();
    }

    // --- somebody else's ----------------------------------------------------------------------------

    /** A .zip picked here or opened from another app: looked through, then asked about, then in use. */
    static void received(Activity activity, Uri uri, Runnable changed) {
        final Context app = activity.getApplicationContext();
        new Thread(() -> {
            TouchSkins.Received got = null;
            String problem = null;
            try {
                got = TouchSkins.receive(app, uri);
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("Basara", "touch skin: not imported", e);
                problem = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final TouchSkins.Received skin = got;
            final String why = problem;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (skin == null) new Sheet(activity, Tr.t("Skin not imported"), why).action(Tr.t("OK"), null, true, false, null).show();
                else ask(activity, skin, changed);
            });
        }, "touch-skin").start();
    }

    /** What it is and brings; a name that is taken is asked about, never written over by itself. */
    static void ask(Activity activity, TouchSkins.Received skin, Runnable changed) {
        final boolean pictures = skin.covered > 0;
        final Sheet sheet = new Sheet(activity, skin.name, skin.author.isEmpty() ? null : Tr.t("by ") + skin.author);
        final String had = pictures ? TouchSkins.existing(skin.name) : null;
        if (had != null) sheet.warning(String.format(Tr.t("You already have a skin called %s"), had), null);
        sheet.paragraph(pictures ? String.format(Locale.ROOT, Tr.t("Pictures for %d of %d controls; the others keep the default look."),
                skin.covered, TouchSkins.IDS.length) : Tr.t("A layout without pictures: places, sizes, opacity and which controls are off."));
        if (skin.unreadable > 0) {
            sheet.warning(String.format(Locale.ROOT, Tr.t("%d pictures could not be read"), skin.unreadable),
                    Tr.t("Save them again as PNG, WebP or JPG."));
        }
        if (skin.ignored > 0) {
            sheet.note(String.format(Locale.ROOT, Tr.t("%d other files were left out: not pictures, or names "
                    + "that are not in README.txt."), skin.ignored));
        }
        if (!pictures) {
            TouchSkins.drop(skin);
            sheet.action(Tr.t("Use This Layout"), null, true, false, () -> useLayout(activity, skin.layout, changed))
                    .action(Tr.t("Cancel"), null, false, false, null)
                    .show();
            return;
        }
        if (had == null) {
            sheet.action(Tr.t("Use This Skin"), null, true, false, () -> use(activity, skin, skin.name, changed));
        } else {
            final String free = TouchSkins.freeName(skin.name);
            sheet.action(String.format(Tr.t("Keep Both: \"%s\""), free), null, true, false, () -> use(activity, skin, free, changed));
            sheet.action(Tr.t("Replace It"), null, false, true, () -> use(activity, skin, had, changed));
        }
        sheet.action(Tr.t("Cancel"), null, false, false, () -> TouchSkins.drop(skin))
                .onCancel(() -> TouchSkins.drop(skin))
                .show();
    }

    private static void use(Activity activity, TouchSkins.Received skin, String name, Runnable changed) {
        try {
            TouchSkins.keep(skin, name);
        } catch (IOException e) {
            TouchSkins.drop(skin);
            new Sheet(activity, Tr.t("Skin not imported"), e.getMessage()).action(Tr.t("OK"), null, true, false, null).show();
            return;
        }
        new AppSettings(activity).setTouchSkin(name);
        changed.run();
        if (skin.layout == null) {
            Toast.makeText(activity, String.format(Tr.t("The skin %s is in use."), name), Toast.LENGTH_LONG).show();
            return;
        }
        new Sheet(activity, String.format(Tr.t("The skin %s is in use."), name), Tr.t("It also brings its maker's layout: places, sizes, "
                + "opacity and which controls are off. Yours is kept: Controls > Previous Layout brings it back."))
                .action(Tr.t("Use This Layout"), null, true, false, () -> useLayout(activity, skin.layout, changed))
                .action(Tr.t("Keep Mine"), null, false, false, null)
                .show();
    }

    private static void useLayout(Activity activity, TouchSkinFile.Layout layout, Runnable changed) {
        new AppSettings(activity).swapTouchLayout(TouchSkinFile.usable(layout));
        changed.run();
        Toast.makeText(activity, Tr.t("The new layout is in use. Controls > Previous Layout brings yours back."), Toast.LENGTH_LONG).show();
    }

    private static int dp(Activity activity, float value) { return Ui.dp(activity, value); }
}
