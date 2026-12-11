package io.github.dezer04.sb3utage;

import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The launcher's Mods tab (Mods, docs/sb3umod-spec.md): the installed mods, ticked and ordered (the higher one
 * wins), each with what may keep it from working; the packages found in Download and SB3Utage/Mods and the online
 * list's mods to install; a .sb3umod chosen anywhere. Also the step before the game that merges the ticked mods
 * (prepare). HomePage owns it and hands it the online list.
 */
final class ModsPage {
    private final LauncherActivity activity;
    private final AppSettings settings;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout card, rows, available, actions;
    private final TextView note;
    private boolean busy;
    private String online;
    private boolean onlineFailed, onlineDone;

    /** Packages on the phone not installed (or newer), read off the UI thread: file -> manifest. */
    private Map<File, ModPackage.Manifest> local = new LinkedHashMap<>();

    ModsPage(LauncherActivity activity, AppSettings settings, Runnable changed) {
        this.activity = activity;
        this.settings = settings;
        this.changed = changed;
        card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.box(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_WINDOW));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        note = Ui.text(activity, "", 12, Ui.SECONDARY);
        card.addView(note, Ui.matchWidth(0));
        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        card.addView(rows, Ui.matchWidth(dp(6)));
        available = new LinearLayout(activity);
        available.setOrientation(LinearLayout.VERTICAL);
        card.addView(available, Ui.matchWidth(0));
        actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        card.addView(actions, Ui.matchWidth(dp(10)));
    }

    View view() { return card; }

    /** A mod is being downloaded or installed: the game must not start. */
    boolean busy() { return busy; }

    /** The online list's text (null: none or not yet), from HomePage's reload. */
    void online(String json, boolean failed, boolean done) {
        online = json;
        onlineFailed = failed;
        onlineDone = done;
    }

    /** Reads the packages on the phone (off the UI thread), then draws the page. */
    void reload() {
        if (!AppFiles.hasFileAccess(activity)) {
            show();
            return;
        }
        new Thread(() -> {
            final Map<File, ModPackage.Manifest> found = new LinkedHashMap<>();
            for (File file : Mods.packageFiles()) {
                try {
                    found.put(file, Mods.read(file));
                } catch (IOException ignored) {
                    // not a package, or still downloading
                }
            }
            main.post(() -> {
                local = found;
                show();
            });
        }, "mods-list").start();
    }

    void show() {
        if (activity.isFinishing()) return;
        rows.removeAllViews();
        available.removeAllViews();
        actions.removeAllViews();
        if (!AppFiles.hasFileAccess(activity)) {
            note.setText(Tr.t("Mods need \"All files access\" for this app: they are kept in SB3Utage/Mods."));
            note.setTextColor(Ui.WARNING);
            return;
        }
        note.setTextColor(Ui.SECONDARY);
        note.setText(Tr.t("Characters, weapons and textures made by players. Tick the ones to play and put them in "
                + "order: the higher one wins when two change the same part. They are laid over your game and the "
                + "patch in use when the game starts; your game file isn't changed."));
        final Mods.Plan plan = Mods.plan(settings);
        final Map<String, List<String>> warnings = Mods.warnings(activity, plan);
        if (plan.entries.isEmpty()) {
            rows.addView(Ui.text(activity, Tr.t("No mods installed yet."), 13, Ui.MUTED), Ui.matchWidth(dp(10)));
        }
        for (int i = 0; i < plan.entries.size(); ++i) rows.addView(modRow(plan.entries, i, warnings.get(plan.entries.get(i).mod.id)));
        showAvailable(plan);
        actions.addView(button(R.drawable.ic_folder, Tr.t("Choose a .sb3umod File"), Ui.PLAIN, this::chooseFile));
        final TextView where = Ui.text(activity, Tr.t("Kept in SB3Utage/Mods. A change applies the next time the game "
                + "starts."), 11.5f, Ui.MUTED);
        actions.addView(where, Ui.matchWidth(dp(8)));
    }

    // --- installed mods ---------------------------------------------------------------------------

    private View modRow(List<Mods.Entry> entries, int index, List<String> warnings) {
        final Mods.Entry entry = entries.get(index);
        final ModPackage.Manifest mf = entry.mod.manifest;
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(8), dp(10));
        row.setBackground(Ui.touchBox(activity, entry.on ? Ui.SELECTED : Ui.RAISED, entry.on ? Ui.ACCENT : Ui.BORDER,
                Ui.RADIUS_CONTROL + 2));
        row.addView(Ui.toggle(activity, entry.on));
        final LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout titleLine = new LinearLayout(activity);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = Ui.text(activity, mf.name, 14.5f, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleLine.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (!mf.version.isEmpty()) titleLine.addView(Ui.text(activity, "v" + mf.version, 11.5f, Ui.MUTED));
        text.addView(titleLine);
        if (!mf.author.isEmpty()) text.addView(Ui.text(activity, Tr.t("by ") + mf.author, 12, Ui.SECONDARY), Ui.matchWidth(dp(1)));
        final boolean hasWarnings = warnings != null && !warnings.isEmpty();
        final String state = !entry.on ? Tr.t("Off") : hasWarnings ? String.join(" ", warnings) : Tr.t("On");
        final TextView line = Ui.text(activity, state, 11.5f, !entry.on ? Ui.MUTED : hasWarnings ? Ui.PENDING : Ui.SUCCESS);
        line.setTypeface(Ui.MEDIUM);
        text.addView(line, Ui.matchWidth(dp(3)));
        final LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(12);
        row.addView(text, textParams);
        final LinearLayout side = new LinearLayout(activity);
        side.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout arrows = new LinearLayout(activity);
        for (int dir = -1; dir <= 1; dir += 2) {
            final int to = index + dir;
            final boolean can = to >= 0 && to < entries.size();
            final TextView arrow = Ui.chip(activity, dir < 0 ? "▲" : "▼", false, can, v -> {
                if (busy) return;
                Collections.swap(entries, index, to);
                Mods.save(settings, entries);
                afterChange();
            });
            arrow.setPadding(0, 0, 0, 0);
            final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(dp(32), dp(30));
            params.leftMargin = dp(3);
            arrows.addView(arrow, params);
        }
        side.addView(arrows);
        final TextView about = Ui.chip(activity, "i", false, true, v -> details(entry, warnings));
        about.setPadding(0, 0, 0, 0);
        final LinearLayout.LayoutParams aboutParams = new LinearLayout.LayoutParams(dp(67), dp(30));
        aboutParams.topMargin = dp(4);
        aboutParams.leftMargin = dp(3);
        side.addView(about, aboutParams);
        final LinearLayout.LayoutParams sideParams = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        sideParams.leftMargin = dp(8);
        row.addView(side, sideParams);
        row.setClickable(true);
        row.setOnClickListener(v -> {
            if (busy) return;
            entry.on = !entry.on;
            Mods.save(settings, entries);
            afterChange();
        });
        row.setLayoutParams(Ui.matchWidth(dp(8)));
        return row;
    }

    /** A change to the list: a game waiting in the background ends (it plays the old list), the page redraws. */
    private void afterChange() {
        activity.endGame();
        show();
        changed.run();
    }

    /** One mod: its picture, what it is, what it changes, what may keep it from working; Remove. */
    private void details(Mods.Entry entry, List<String> warnings) {
        showDetails(activity, entry.mod, warnings, () -> {
            busy = true;
            activity.endGame();
            new Thread(() -> {
                Mods.remove(settings, entry.mod.id);
                main.post(() -> {
                    busy = false;
                    reload();
                    changed.run();
                    Toast.makeText(activity, entry.mod.name() + Tr.t(" is removed."), Toast.LENGTH_SHORT).show();
                });
            }, "mod-remove").start();
        });
    }

    /** The details sheet, shared with the game's menu: `remove` runs after the player confirms. */
    static void showDetails(android.app.Activity activity, Mods.Installed mod, List<String> warnings, Runnable remove) {
        final ModPackage.Manifest mf = mod.manifest;
        final Sheet sheet = new Sheet(activity, mf.name + (mf.version.isEmpty() ? "" : " v" + mf.version),
                mf.author.isEmpty() ? null : Tr.t("by ") + mf.author);
        final Bitmap preview = preview(mod.preview(), Ui.dp(activity, 480));
        if (preview != null) {
            final ImageView image = new ImageView(activity);
            image.setImageBitmap(preview);
            image.setAdjustViewBounds(true);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            sheet.view(image);
        }
        if (!mf.description.isEmpty()) sheet.paragraph(mf.description);
        if (warnings != null) for (String w : warnings) sheet.warning(w, null);
        final List<String> files = Mods.describeFiles(mf);
        sheet.paragraph(files.isEmpty() ? Tr.t("Changes no game file (textures only).")
                : Tr.t("Changes:") + "\n• " + String.join("\n• ", files));
        if (mod.textures() != null) sheet.paragraph(Tr.t("Has its own textures, played while the mod is on."));
        if (!mf.requires.isEmpty()) sheet.note(Tr.t("Needs: ") + String.join(", ", mf.requires));
        if (!mf.conflicts.isEmpty()) sheet.note(Tr.t("Not together with: ") + String.join(", ", mf.conflicts));
        if (!mf.appMin.isEmpty()) sheet.note(String.format(Tr.t("For SB3Utage %s and newer."), mf.appMin));
        if (!mf.license.isEmpty()) sheet.note(Tr.t("License: ") + mf.license);
        sheet.note(mf.id + " · " + String.format(Locale.ROOT, "%.1f MB", mod.size / 1e6));
        // In the game's menu (remove null) a mod is not removed: the game reads its textures while it runs.
        if (remove != null) {
            sheet.action(Tr.t("Remove"), null, false, true, () -> new Sheet(activity, Tr.t("Remove ") + mf.name + "?",
                    Tr.t("Its files are deleted from SB3Utage/Mods. You can install it again later."))
                    .action(Tr.t("Remove"), null, true, true, remove)
                    .action(Tr.t("Cancel"), null, false, false, null)
                    .show());
        }
        sheet.action(Tr.t("Close"), null, true, false, null).show();
    }

    private static Bitmap preview(File file, int maxWidth) {
        if (!file.isFile()) return null;
        try {
            final BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), bounds);
            int sample = 1;
            while (bounds.outWidth / (sample * 2) >= maxWidth) sample *= 2;
            final BitmapFactory.Options options = new BitmapFactory.Options();
            options.inSampleSize = sample;
            return BitmapFactory.decodeFile(file.getPath(), options);
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }

    // --- mods to install --------------------------------------------------------------------------

    /** The packages on the phone and the online list's mods that are new or newer than what is installed. */
    private void showAvailable(Mods.Plan plan) {
        final Map<String, Mods.Installed> installed = new LinkedHashMap<>();
        for (Mods.Entry e : plan.entries) installed.put(e.mod.id, e.mod);
        final List<View> found = new ArrayList<>();
        final Map<String, String> offered = new LinkedHashMap<>();  // id -> version offered from the phone
        for (Map.Entry<File, ModPackage.Manifest> e : local.entrySet()) {
            final ModPackage.Manifest mf = e.getValue();
            final Mods.Installed have = installed.get(mf.id);
            if (have != null && ModPackage.compareVersions(mf.version, have.version()) <= 0) continue;
            final String known = offered.get(mf.id);
            if (known != null && ModPackage.compareVersions(mf.version, known) <= 0) continue;
            offered.put(mf.id, mf.version);
            final File file = e.getKey();
            found.add(availableRow(mf.name, mf.version, mf.author, mf.description,
                    (have != null ? Tr.t("Update · ") : "") + Tr.t("On this phone: ") + file.getName(),
                    () -> confirmFile(file, mf)));
        }
        for (PatchCatalog.OnlineMod m : PatchCatalog.mods(online)) {
            final Mods.Installed have = installed.get(m.id);
            if (have != null && ModPackage.compareVersions(m.version, have.version()) <= 0) continue;
            final String known = offered.get(m.id);  // a package on the phone as new or newer: that one is offered
            if (known != null && ModPackage.compareVersions(m.version, known) <= 0) continue;
            final boolean tooNew = !m.appMin.isEmpty() && ModPackage.compareVersions(BuildConfig.VERSION_NAME, m.appMin) < 0;
            final String state = tooNew ? String.format(Tr.t("Needs SB3Utage %s or newer."), m.appMin)
                    : (have != null ? Tr.t("Update · ") : "") + Tr.t("Download") + (m.size > 0 ? " · " + mb(m.size) : "");
            found.add(availableRow(m.name, m.version, m.author, m.description, state, tooNew ? null : () -> download(m)));
        }
        if (found.isEmpty() && !onlineFailed) return;
        final TextView heading = Ui.caption(activity, Tr.t("Available"));
        heading.setPadding(dp(4), dp(10), 0, dp(2));
        available.addView(heading);
        for (View v : found) available.addView(v);
        if (onlineFailed) {
            available.addView(Ui.text(activity, Tr.t("The online list can't be reached: only the mods on this phone show."),
                    11.5f, Ui.MUTED), Ui.matchWidth(dp(6)));
        } else if (!onlineDone) {
            available.addView(Ui.text(activity, Tr.t("Checking the online list…"), 11.5f, Ui.MUTED), Ui.matchWidth(dp(6)));
        }
    }

    private View availableRow(String name, String version, String author, String about, String state, Runnable install) {
        final LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL + 2));
        final LinearLayout titleLine = new LinearLayout(activity);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = Ui.text(activity, name, 14.5f, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleLine.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (version != null && !version.isEmpty()) titleLine.addView(Ui.text(activity, "v" + version, 11.5f, Ui.MUTED));
        row.addView(titleLine);
        if (author != null && !author.isEmpty()) row.addView(Ui.text(activity, Tr.t("by ") + author, 12, Ui.SECONDARY));
        if (about != null && !about.isEmpty()) row.addView(Ui.text(activity, about, 12, Ui.SECONDARY), Ui.matchWidth(dp(2)));
        final TextView line = Ui.text(activity, state, 11.5f, install != null ? Ui.PENDING : Ui.MUTED);
        line.setTypeface(Ui.MEDIUM);
        row.addView(line, Ui.matchWidth(dp(4)));
        if (install != null) {
            row.setClickable(true);
            row.setOnClickListener(v -> {
                if (!busy) install.run();
            });
        }
        row.setLayoutParams(Ui.matchWidth(dp(8)));
        return row;
    }

    /** A .sb3umod from anywhere on the phone. */
    private void chooseFile() {
        FileBrowser.showFiles(activity, FileBrowser.downloads(), Tr.t("Choose a .sb3umod file"), null,
                file -> file.getName().toLowerCase(Locale.ROOT).endsWith(Mods.EXTENSION),
                Tr.t("No folders or .sb3umod files here."), file -> new Thread(() -> {
                    try {
                        final ModPackage.Manifest mf = Mods.read(file);
                        main.post(() -> confirmFile(file, mf));
                    } catch (IOException e) {
                        main.post(() -> LogShare.errorSheet(activity, Tr.t("Can't use this file"), e.getMessage(),
                                file.getPath(), e).show());
                    }
                }, "mod-read").start());
    }

    private void confirmFile(File file, ModPackage.Manifest mf) {
        final Mods.Installed have = Mods.installed(mf.id);
        final StringBuilder about = new StringBuilder();
        if (!mf.author.isEmpty()) about.append(Tr.t("by ")).append(mf.author);
        if (!mf.description.isEmpty()) about.append(about.length() > 0 ? "\n\n" : "").append(mf.description);
        final Sheet sheet = new Sheet(activity, mf.name + (mf.version.isEmpty() ? "" : " v" + mf.version),
                about.length() > 0 ? about.toString() : null);
        if (have != null) {
            final int cmp = ModPackage.compareVersions(mf.version, have.version());
            sheet.note(cmp > 0 ? String.format(Tr.t("Updates the installed v%s."), have.version())
                    : String.format(Tr.t("Replaces the installed v%s."), have.version()));
        }
        if (!mf.appMin.isEmpty() && ModPackage.compareVersions(BuildConfig.VERSION_NAME, mf.appMin) < 0) {
            sheet.warning(String.format(Tr.t("Needs SB3Utage %s or newer."), mf.appMin),
                    Tr.t("It installs, but stays off until the app is updated."));
        }
        sheet.action(Tr.t("Install"), null, true, false, () -> install(file, null))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    private void download(PatchCatalog.OnlineMod m) {
        install(null, m);
    }

    /** Installs `file`, or downloads `online` and installs it, with progress; the mod goes on top, ticked. */
    private void install(File file, PatchCatalog.OnlineMod online) {
        activity.endGame();
        final ProgressBar bar = progressBar(activity);
        final TextView label = Ui.text(activity, Tr.t("Starting…"), 14, Ui.SECONDARY);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(bar, Ui.matchWidth(dp(4)));
        box.addView(label, Ui.matchWidth(dp(6)));
        final AtomicBoolean cancel = new AtomicBoolean();
        final String name = online != null ? online.name : file.getName();
        final Sheet sheet = new Sheet(activity, Tr.t("Installing ") + name, Tr.t("Keep the app open until it is done."))
                .view(box).cancelable(false);
        if (online != null) {
            sheet.actionStay(Tr.t("Cancel"), true, button -> {
                cancel.set(true);
                button.setText(Tr.t("Stopping…"));
                label.setText(Tr.t("Stopping…"));
            });
        }
        sheet.show();
        busy = true;
        changed.run();
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String failure = null;
            Throwable cause = null;
            Mods.Installed done = null;
            try {
                if (online != null) {
                    done = Mods.download(online, (got, total) -> main.post(() -> {
                        if (cancel.get()) return;
                        bar.setIndeterminate(total <= 0);
                        if (total > 0) bar.setProgress((int) (got * 1000 / total));
                        label.setText(String.format(Locale.ROOT, Tr.t("Downloading… %d of %d MB"), got >> 20, total >> 20));
                    }), cancel);
                } else {
                    main.post(() -> label.setText(Tr.t("Checking the mod…")));
                    done = Mods.install(file);
                }
                if (done != null) Mods.addOnTop(settings, done.id);
            } catch (IOException e) {
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            } catch (RuntimeException | Error e) {
                failure = e.toString();
                cause = e;
            }
            final String error = failure;
            final Throwable why = cause;
            final Mods.Installed installed = done;
            main.post(() -> {
                busy = false;
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                sheet.dismiss();
                reload();
                changed.run();
                if (error != null) {
                    LogShare.errorSheet(activity, Tr.t("The mod couldn't be installed"), error,
                            file != null ? file.getPath() : online.url, why).show();
                } else if (installed != null) {
                    Toast.makeText(activity, installed.name() + Tr.t(" is installed and on."), Toast.LENGTH_LONG).show();
                } else if (cancel.get()) {
                    Toast.makeText(activity, Tr.t("Stopped. Install again to carry on."), Toast.LENGTH_LONG).show();
                }
            });
        }, "mod-install").start();
    }

    // --- before the game ----------------------------------------------------------------------------

    /**
     * Merges the ticked mods when their layer isn't made yet (the first start after a change), with progress, then
     * runs `then`. A failure starts the game without mods and says why; Start Without Mods skips it this once.
     */
    static void prepare(LauncherActivity activity, AppSettings settings, Runnable then) {
        final boolean needed;
        try {
            needed = AppFiles.hasFileAccess(activity) && Mods.needsBuild(activity, settings);
        } catch (RuntimeException e) {
            ErrorLog.write(activity, "Could not read the mods", null, e);
            then.run();
            return;
        }
        if (!needed) {
            then.run();
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        final ProgressBar bar = progressBar(activity);
        final TextView label = Ui.text(activity, Tr.t("Checking your game file…"), 14, Ui.SECONDARY);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(bar, Ui.matchWidth(Ui.dp(activity, 4)));
        box.addView(label, Ui.matchWidth(Ui.dp(activity, 6)));
        final AtomicBoolean cancel = new AtomicBoolean();
        final Sheet sheet = new Sheet(activity, Tr.t("Preparing mods"), Tr.t("Done once after the mods or the patch "
                + "change; the next starts are quick.")).view(box).cancelable(false);
        sheet.actionStay(Tr.t("Start Without Mods"), false, button -> {
            cancel.set(true);
            button.setText(Tr.t("Stopping…"));
        });
        sheet.show();
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            ModLayer.Result result = null;
            String failure = null;
            try {
                result = Mods.build(activity, settings, (done, total, path) -> main.post(() -> {
                    if (cancel.get()) return;
                    bar.setIndeterminate(false);
                    bar.setProgress(done * 1000 / Math.max(1, total));
                    label.setText(String.format(Locale.ROOT, Tr.t("Merging… %d of %d files"), done, total));
                }), cancel);
            } catch (IOException e) {
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
                ErrorLog.write(activity, "Could not prepare the mods", failure, e);
            } catch (RuntimeException | OutOfMemoryError e) {
                failure = e.toString();
                ErrorLog.write(activity, "Could not prepare the mods", failure, e);
            }
            if (failure != null || cancel.get()) Mods.skipOnce(settings);
            final String error = failure;
            final ModLayer.Result made = result;
            main.post(() -> {
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                sheet.dismiss();
                if (error != null) {
                    new Sheet(activity, Tr.t("Mods are off for this start"), error)
                            .action(Tr.t("Play"), null, true, false, then)
                            .onCancel(then)
                            .show();
                    return;
                }
                if (made != null && !made.refused.isEmpty()) {
                    Toast.makeText(activity, String.format(Locale.ROOT, Tr.t("%d mods are off: see why in the Mods tab."),
                            made.refused.size()), Toast.LENGTH_LONG).show();
                }
                then.run();
            });
        }, "mods-prepare").start();
    }

    // --- views ------------------------------------------------------------------------------------

    private View button(int icon, String label, int style, Runnable run) {
        final LinearLayout button = Ui.button(activity, icon, label, style, v -> {
            if (!busy) run.run();
        });
        button.setLayoutParams(Ui.matchWidth(dp(8)));
        return button;
    }

    static ProgressBar progressBar(android.app.Activity activity) {
        final ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.GRAB));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.FRAME));
        bar.setIndeterminateTintList(ColorStateList.valueOf(Ui.GRAB));
        bar.setMax(1000);
        bar.setIndeterminate(true);
        return bar;
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", Math.max(0.1, bytes / 1e6));
    }

    private int dp(int value) { return Ui.dp(activity, value); }
}
