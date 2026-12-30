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
 * (prepare). HomePage owns it and hands it the online list. Its second tab is the mod library (LibraryPage).
 */
final class ModsPage {
    private final LauncherActivity activity;
    private final AppSettings settings;
    private final Runnable changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout card, tabs, installedView, newer, rows, available, actions;
    private final TextView note;
    private final LibraryPage library;
    private boolean busy, libraryShown;
    private String online;
    private boolean onlineFailed, onlineDone;

    /** Packages on the phone not installed (or newer), read off the UI thread. */
    private List<ModIndex.Pack> local = new ArrayList<>();
    /** The packages are being read; asked for again meanwhile: once more when that is done, never two at a time. */
    private boolean reading, readAgain;
    /** Something changed while the page wasn't open: it is drawn when it opens. */
    private boolean stale = true;

    ModsPage(LauncherActivity activity, AppSettings settings, Runnable changed) {
        this.activity = activity;
        this.settings = settings;
        this.changed = changed;
        card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.box(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_WINDOW));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        tabs = new LinearLayout(activity);
        card.addView(tabs, Ui.matchWidth(0));
        installedView = new LinearLayout(activity);
        installedView.setOrientation(LinearLayout.VERTICAL);
        card.addView(installedView, Ui.matchWidth(dp(12)));
        newer = new LinearLayout(activity);
        newer.setOrientation(LinearLayout.VERTICAL);
        installedView.addView(newer, Ui.matchWidth(0));
        note = Ui.text(activity, "", 12.5f, Ui.SECONDARY);
        installedView.addView(note, Ui.matchWidth(0));
        rows = new LinearLayout(activity);
        rows.setOrientation(LinearLayout.VERTICAL);
        installedView.addView(rows, Ui.matchWidth(dp(6)));
        available = new LinearLayout(activity);
        available.setOrientation(LinearLayout.VERTICAL);
        installedView.addView(available, Ui.matchWidth(0));
        actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.VERTICAL);
        installedView.addView(actions, Ui.matchWidth(dp(10)));
        library = new LibraryPage(activity, settings, this);
        card.addView(library.view(), Ui.matchWidth(dp(12)));
        library.view().setVisibility(View.GONE);
    }

    /** The page, drawn as things are now. */
    View view() {
        if (stale) draw();
        return card;
    }

    /** A mod is being downloaded or installed: the game must not start. */
    boolean busy() { return busy; }

    /** A share link: the Library, and that mod's details once the list is read. */
    void openShared(String id) {
        library.openShared(id);
        showLibrary(true);
    }

    void openLibrary(String id) {
        if (!id.isEmpty()) library.openShared(id);
        showLibrary(true);
    }

    /** The online list's text (null: none or not yet), from HomePage's reload. */
    void online(String json, boolean failed, boolean done) {
        online = json;
        onlineFailed = failed;
        onlineDone = done;
        library.catalog(json, done);
    }

    /** The library's list came (or changed): the tabs' update count and the page. */
    void libraryChanged() {
        show();
        changed.run();
    }

    /** Installed mods with a newer version in the library. */
    int updates() { return library.newer().size(); }

    /** `updateRow` for each installed mod with a newer version in the library. */
    List<View> updateRows() {
        final List<View> out = new ArrayList<>();
        for (ModLibrary.Entry e : library.newer()) {
            final Mods.Installed have = Mods.installed(e.id);
            if (have == null) continue;
            out.add(updateRow(activity, e.name, have.version(), e.version, e.size, () -> {
                if (busy) return;
                if (e.price > 0 && ModLibrary.code(activity, e.id) == null) openLibrary(e.id);  // its code is asked there
                else installFromLibrary(e.online());
            }));
        }
        return out;
    }

    /** What has a newer version, from which to which, and the button that installs it. */
    static View updateRow(LauncherActivity activity, String name, String have, String now, long size, Runnable install) {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        final LinearLayout words = new LinearLayout(activity);
        words.setOrientation(LinearLayout.VERTICAL);
        final TextView title = Ui.text(activity, name, 14, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(2);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        words.addView(title);
        words.addView(Ui.text(activity, "v" + have + " → v" + now + (size > 0 ? "  ·  " + mb(size) : ""), 12, Ui.PENDING),
                Ui.matchWidth(Ui.dp(activity, 1)));
        row.addView(words, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        at.leftMargin = Ui.dp(activity, 12);
        final TextView button = Ui.textButton(activity, Tr.t("Update"), Ui.PRIMARY, v -> install.run());
        button.setContentDescription(Tr.t("Update") + ": " + name);
        row.addView(button, at);
        return row;
    }

    /** The rows under each other in the frame of what waits for the player; null: there are none. */
    static View updatesCard(LauncherActivity activity, List<View> updates) {
        if (updates.isEmpty()) return null;
        final LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Ui.dp(activity, 14), Ui.dp(activity, 10), Ui.dp(activity, 12), Ui.dp(activity, 10));
        card.setBackground(Ui.box(activity, Ui.CARD, 0x99F5B942, Ui.RADIUS_CARD));
        for (View row : updates) card.addView(row, Ui.matchWidth(card.getChildCount() == 0 ? 0 : Ui.dp(activity, 10)));
        return card;
    }

    /** Installed or Library. */
    private void showLibrary(boolean on) {
        libraryShown = on;
        if (on) library.refresh(false);
        show();
    }

    /** Reads the installed mods and the packages on the phone (off the UI thread), then draws the page. */
    void reload() {
        library.refresh(false);
        if (!AppFiles.hasFileAccess(activity)) {
            show();
            return;
        }
        readAgain = reading;
        if (reading) return;
        reading = true;
        new Thread(() -> {
            Mods.warm();
            main.post(this::show);  // the installed ones first, then what their rows warn of, then the packages
            try {
                Mods.prepareWarnings(activity, settings);
                main.post(this::show);
            } catch (RuntimeException e) {
                android.util.Log.w("Basara", "the mods' warnings can't be worked out", e);
            }
            // The packages may be many and big: behind everything the screen needs.
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND);
            List<ModIndex.Pack> found = new ArrayList<>();
            try {
                found = Mods.offers(activity);
            } catch (RuntimeException e) {
                android.util.Log.w("Basara", "the mod packages can't be read", e);
            }
            final List<ModIndex.Pack> offers = found;
            main.post(() -> {
                reading = false;
                local = offers;
                show();
                if (readAgain) reload();
            });
        }, "mods-list").start();
    }

    /** Draws the page, or, while another one is open, when it opens. */
    void show() {
        if (card.isAttachedToWindow()) draw();
        else stale = true;
    }

    private void draw() {
        if (activity.isFinishing()) return;
        stale = false;
        showTabs();
        if (!Mods.ready()) {  // the first read is under way (reload): the page is drawn when it is done
            note.setText(Tr.t("Reading your mods…"));
            return;
        }
        installedView.setVisibility(libraryShown ? View.GONE : View.VISIBLE);
        library.view().setVisibility(libraryShown ? View.VISIBLE : View.GONE);
        if (libraryShown) {
            library.show();
            return;
        }
        rows.removeAllViews();
        available.removeAllViews();
        actions.removeAllViews();
        newer.removeAllViews();
        final View updates = updatesCard(activity, updateRows());
        if (updates != null) {
            final LinearLayout.LayoutParams at = Ui.matchWidth(0);
            at.bottomMargin = dp(12);
            newer.addView(updates, at);
        }
        if (!AppFiles.hasFileAccess(activity)) {
            note.setText(Tr.t("Mods need \"All files access\" for this app: they are kept in SB3Utage/Mods."));
            note.setTextColor(Ui.WARNING);
            return;
        }
        note.setTextColor(Ui.SECONDARY);
        note.setText(Tr.t("Turn on the mods you want to play. When two change the same part, the higher one wins."));
        final Mods.Plan plan = Mods.plan(settings);
        final Map<String, List<String>> warnings = Mods.warnings(activity, plan, this::show);
        if (plan.entries.isEmpty()) {
            note.setText(Tr.t("No mods installed yet. Characters, weapons and textures are in the Library."));
            rows.addView(button(R.drawable.ic_mods, Tr.t("Open the Library"), Ui.PRIMARY, () -> showLibrary(true)));
        }
        for (int i = 0; i < plan.entries.size(); ++i) rows.addView(modRow(plan.entries, i, warnings.get(plan.entries.get(i).mod.id)));
        for (String left : Mods.refused()) {
            rows.addView(Ui.text(activity, String.format(Tr.t("Not used here: %s"), left), 12, Ui.PENDING), Ui.matchWidth(dp(8)));
        }
        showAvailable(plan);
        actions.addView(button(R.drawable.ic_folder, Tr.t("Choose a .sb3umod File"), Ui.PLAIN, this::chooseFile));
        final TextView where = Ui.text(activity, Tr.t("Mods are kept in SB3Utage/Mods, extra characters inside the app. "
                + "A change applies the next time the game starts."), 11.5f, Ui.MUTED);
        actions.addView(where, Ui.matchWidth(dp(8)));
    }

    /** Installed | Library (with its update count), as the launcher's own tab bar. */
    private void showTabs() {
        tabs.removeAllViews();
        tabs.setBackground(Ui.box(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_PILL));
        tabs.setPadding(dp(3), dp(3), dp(3), dp(3));
        final int updates = updates();
        final String[] labels = {Tr.t("Installed"), Tr.t("Library") + (updates > 0 ? " (" + updates + ")" : "")};
        for (int i = 0; i < labels.length; ++i) {
            final boolean active = (i == 1) == libraryShown;
            final boolean toLibrary = i == 1;
            final TextView item = Ui.text(activity, labels[i], 13, active ? android.graphics.Color.WHITE : Ui.SECONDARY);
            item.setGravity(Gravity.CENTER);
            item.setSingleLine(true);
            item.setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            item.setPadding(dp(12), dp(6), dp(12), dp(6));
            item.setMinHeight(dp(32));
            item.setBackground(active ? Ui.box(activity, 0xFF9E1B22, 0, Ui.RADIUS_PILL) : Ui.touchBox(activity, 0, 0, Ui.RADIUS_PILL));
            item.setOnClickListener(v -> {
                if (!active) showLibrary(toLibrary);
            });
            tabs.addView(item, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
    }

    // --- installed mods ---------------------------------------------------------------------------

    /** A mod: a tap turns it on or off; the ⓘ opens its details; the arrows move it when there are others. */
    private View modRow(List<Mods.Entry> entries, int index, List<String> warnings) {
        final Mods.Entry entry = entries.get(index);
        final ModPackage.Manifest mf = entry.mod.manifest;
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(8), dp(6), dp(8));
        row.setBackground(Ui.touchBox(activity, entry.on ? Ui.SELECTED : Ui.RAISED, entry.on ? Ui.ACCENT : Ui.BORDER,
                Ui.RADIUS_CONTROL + 2));
        row.addView(Ui.toggle(activity, entry.on));
        final LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        final TextView title = Ui.text(activity, mf.name, 14.5f, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        text.addView(title);
        final String about = (mf.version.isEmpty() ? "" : "v" + mf.version)
                + (mf.author.isEmpty() ? "" : (mf.version.isEmpty() ? "" : "  ·  ") + Tr.t("by ") + mf.author);
        if (!about.isEmpty()) text.addView(Ui.text(activity, about, 12, Ui.SECONDARY), Ui.matchWidth(dp(1)));
        final boolean hasWarnings = warnings != null && !warnings.isEmpty();
        final String state = !entry.on ? Tr.t("Off") : hasWarnings ? String.join(" ", warnings) : Tr.t("On");
        final TextView line = Ui.text(activity, state, 12, !entry.on ? Ui.MUTED : hasWarnings ? Ui.PENDING : Ui.SUCCESS);
        line.setTypeface(Ui.MEDIUM);
        text.addView(line, Ui.matchWidth(dp(2)));
        final LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(12);
        row.addView(text, textParams);
        if (entries.size() > 1) {
            final LinearLayout arrows = new LinearLayout(activity);
            arrows.setOrientation(LinearLayout.VERTICAL);
            for (int dir = -1; dir <= 1; dir += 2) {
                final int to = index + dir;
                final TextView arrow = mark(dir < 0 ? "▲" : "▼", dir < 0 ? Tr.t("Move up") : Tr.t("Move down"),
                        to >= 0 && to < entries.size(), v -> {
                            if (busy) return;
                            Collections.swap(entries, index, to);
                            Mods.save(settings, entries);
                            afterChange();
                        });
                arrows.addView(arrow, new LinearLayout.LayoutParams(dp(44), dp(40)));
            }
            row.addView(arrows);
        }
        row.addView(mark("ⓘ", Tr.t("Details"), true, v -> details(entry, warnings)), new LinearLayout.LayoutParams(dp(44),
                LinearLayout.LayoutParams.MATCH_PARENT));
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

    /** A sign to tap at a row's end: as wide as a thumb needs, without a frame of its own. */
    private TextView mark(String sign, String name, boolean enabled, View.OnClickListener onClick) {
        final TextView mark = Ui.text(activity, sign, 17, Ui.TEXT);
        mark.setGravity(Gravity.CENTER);
        mark.setMinHeight(dp(40));
        mark.setBackground(Ui.touchBox(activity, 0, 0, Ui.RADIUS_CONTROL));
        mark.setContentDescription(name);
        if (enabled) mark.setOnClickListener(onClick);
        else mark.setAlpha(0.25f);
        return mark;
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
        if (mod.textures() != null) sheet.paragraph(Tr.t("Has its own textures, played while the mod is on."));
        if (!mf.requires.isEmpty()) sheet.note(Tr.t("Needs: ") + String.join(", ", mf.requires));
        if (!mf.conflicts.isEmpty()) sheet.note(Tr.t("Not together with: ") + String.join(", ", mf.conflicts));
        final List<String> files = Mods.describeFiles(mf);
        sheet.folded(Tr.t("Technical details"), Ui.text(activity, mf.id + " · " + mb(mod.size)
                + (mf.appMin.isEmpty() ? "" : "\n" + String.format(Tr.t("For SB3Utage %s and newer."), mf.appMin))
                + (mf.license.isEmpty() ? "" : "\n" + Tr.t("License: ") + mf.license) + "\n\n"
                + (files.isEmpty() ? Tr.t("Changes no game file (textures only).")
                : Tr.t("Changes:") + "\n• " + String.join("\n• ", files)), 12, Ui.SECONDARY));
        // In the game's menu (remove null) a mod is not removed: the game reads its textures while it runs.
        if (remove != null) {
            sheet.action(Tr.t("Remove"), null, false, true, () -> new Sheet(activity, Tr.t("Remove ") + mf.name + "?",
                    Mods.ours(mod) ? Tr.t("Its files are deleted from this phone. You can download it again from the Mod Library.")
                            : Tr.t("Its files are deleted from SB3Utage/Mods. You can install it again later."))
                    .action(Tr.t("Remove"), null, true, true, remove)
                    .action(Tr.t("Cancel"), null, false, false, null)
                    .show());
        }
        sheet.action(Tr.t("Close"), null, false, false, null).show();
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
        for (ModIndex.Pack p : local) {  // the newest of each mod
            final Mods.Installed have = installed.get(p.id);
            if (have != null && ModPackage.compareVersions(p.version, have.version()) <= 0) continue;
            offered.put(p.id, p.version);
            found.add(availableRow(p.name, p.version, p.author, p.description,
                    (have != null ? Tr.t("Update · ") : "") + Tr.t("On this phone: ") + p.file.getName(),
                    () -> confirmFile(p)));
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
                        final ModIndex.Pack pack = ModIndex.Pack.of(file, Mods.read(file));
                        main.post(() -> confirmFile(pack));
                    } catch (IOException e) {
                        main.post(() -> LogShare.errorSheet(activity, Tr.t("Can't use this file"), e.getMessage(),
                                file.getPath(), e, "character").show());
                    }
                }, "mod-read").start());
    }

    private void confirmFile(ModIndex.Pack mf) {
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
        if (mf.heavy > 0) LibraryPage.heavyWarning(sheet, mf.heavy);
        sheet.action(Tr.t("Install"), null, true, false, () -> install(mf.file, null))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    private void download(PatchCatalog.OnlineMod m) {
        install(null, m);
    }

    /** A library mod: downloaded, its size and SHA-256 checked, installed as any other (Mods.download). */
    void installFromLibrary(PatchCatalog.OnlineMod m) {
        if (!busy) install(null, m);
    }

    /** Installs `file`, or downloads `online` and installs it, with progress; a new mod goes on top, ticked. */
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
            boolean isOn = false;
            try {
                if (online != null) {
                    if (online.claimUrl != null) online.url = ModLibrary.claim(activity, online);
                    if (online.appOnlyIndex != null) {
                        ModLibrary.appLink(activity, online);
                        online.renew = () -> {
                            try {
                                ModLibrary.appLink(activity, online);
                            } catch (IOException e) {
                                if (Download.network(e)) throw e;
                                throw new Download.Final(e.getMessage());  // the membership ended, another version
                            }
                        };
                    }
                    done = Mods.download(online, (got, total) -> main.post(() -> {
                        if (cancel.get()) return;
                        bar.setIndeterminate(total <= 0);
                        if (total > 0) bar.setProgress((int) (got * 1000 / total));
                        label.setText(String.format(Locale.ROOT, Tr.t("Downloading… %d of %d MB"), got >> 20, total >> 20));
                    }), DownloadSheet.line(activity, main, label, cancel::get, online.url), cancel);
                } else {
                    main.post(() -> label.setText(Tr.t("Checking the mod…")));
                    done = Mods.install(file);
                }
                if (done != null) isOn = Mods.addOnTop(settings, done.id);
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
            final boolean on = isOn;
            main.post(() -> {
                busy = false;
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                sheet.dismiss();
                reload();
                changed.run();
                if (why instanceof Download.Broken) {
                    DownloadSheet.broken(activity, (Download.Broken) why, true, online.url, () -> install(null, online))
                            .action(Tr.t("Close"), null, false, false, null).show();
                } else if (error != null) {
                    LogShare.errorSheet(activity, Tr.t("The mod couldn't be installed"), error,
                            file != null ? file.getPath() : online.url, why, "character").show();
                } else if (installed != null) {
                    Toast.makeText(activity, on ? installed.name() + Tr.t(" is installed and on.")
                            : Tr.t("Installed: ") + installed.name() + " v" + installed.version(), Toast.LENGTH_LONG).show();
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
        if (!AppFiles.hasFileAccess(activity)) {
            then.run();
            return;
        }
        final Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {  // the mods' files and the layer's list: not on the UI thread
            boolean needed = false;
            String reason = "";
            try {
                needed = Mods.needsBuild(activity, settings);
                if (needed) reason = whyPrepare(activity, settings);
            } catch (RuntimeException e) {
                ErrorLog.write(activity, "Could not read the mods", null, e);
            }
            final boolean merge = needed;
            final String why = reason;
            main.post(() -> {
                if (activity.isFinishing()) return;  // closed meanwhile
                if (merge) merge(activity, settings, why, then);
                else then.run();
            });
        }, "mods-check").start();
    }

    private static final String PREPARED = "mods_prepared";

    /** What changed since the mods were prepared last, in a sentence or two. */
    private static String whyPrepare(LauncherActivity activity, AppSettings settings) {
        return PrepareReason.words(Mods.whyAnew(activity, settings), id -> {
            final Mods.Installed mod = Mods.named(id);
            return mod != null ? mod.name() : id;
        }, activity.getSharedPreferences(PREPARED, android.content.Context.MODE_PRIVATE).getBoolean("once", false));
    }

    /** prepare(), when there is something to merge; `why`: whyPrepare's words, or "". */
    private static void merge(LauncherActivity activity, AppSettings settings, String why, Runnable then) {
        final Handler main = new Handler(Looper.getMainLooper());
        final ProgressBar bar = progressBar(activity);
        final TextView label = Ui.text(activity, Tr.t("Checking your game file…"), 14, Ui.SECONDARY);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(bar, Ui.matchWidth(Ui.dp(activity, 4)));
        box.addView(label, Ui.matchWidth(Ui.dp(activity, 6)));
        final AtomicBoolean cancel = new AtomicBoolean();
        final boolean session = CoopFollow.mods(activity) != null;  // player 1's, for a co-op session
        final Sheet sheet = new Sheet(activity, session ? Tr.t("Preparing player 1's mods") : Tr.t("Preparing mods"),
                session ? Tr.t("For this co-op session only. Your own list doesn't change.") : why)
                .view(box).cancelable(false);
        sheet.actionStay(session ? Tr.t("Cancel") : Tr.t("Start Without Mods"), false, button -> {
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
            // Player 1's mods couldn't be prepared: back to the player's own, not into the room without any.
            final CoopFollow follow = session && (failure != null || cancel.get()) ? CoopFollow.read(activity) : null;
            if (follow != null) follow.restore(activity);
            else if (failure != null || cancel.get()) Mods.skipOnce(activity, settings);
            final String error = failure;
            final ModLayer.Result made = result;
            main.post(() -> {
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                sheet.dismiss();
                if (follow != null) {
                    final Runnable own = () -> prepare(activity, settings, then);
                    if (error == null) {
                        own.run();
                        return;
                    }
                    new Sheet(activity, Tr.t("Player 1's mods couldn't be prepared"), error + "\n\n"
                            + Tr.t("The game starts with your own mods."))
                            .action(Tr.t("OK"), null, true, false, own)
                            .onCancel(own)
                            .show();
                    return;
                }
                if (error != null) {
                    new Sheet(activity, Tr.t("Mods are off for this start"), error)
                            .action(Tr.t("Play"), null, true, false, then)
                            .onCancel(then)
                            .show();
                    return;
                }
                if (made != null) {
                    activity.getSharedPreferences(PREPARED, android.content.Context.MODE_PRIVATE).edit().putBoolean("once", true).apply();
                }
                if (activity.isFinishing()) return;  // the player left meanwhile: the game doesn't open by itself; what was made is used next time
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
        return String.format(Locale.ROOT, bytes >= 100e6 ? "%.0f MB" : "%.1f MB", Math.max(0.1, bytes / 1e6));
    }

    private int dp(int value) { return Ui.dp(activity, value); }
}
