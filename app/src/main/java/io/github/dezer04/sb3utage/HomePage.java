package io.github.dezer04.sb3utage;

import android.content.res.ColorStateList;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The launcher's first page under the title card: the game (its file, how it is loaded, the patch in use)
 * and the translation patches, one to choose and install (GamePatch, PatchCatalog): No Patch, Full Patch
 * Indo, Descriptions Only, and any other the online list or the phone has. LauncherActivity keeps Play
 * and the steps before the game.
 */
final class HomePage {
    private final LauncherActivity activity;
    private final AppSettings settings;
    private final Runnable changed;  // the launcher's own refresh (Play hides while a patch installs)
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout gameCard, patchCard;
    private final LinearLayout gameRows;
    private final LinearLayout patchRows;
    private final LinearLayout patchActions;
    private final TextView patchNote;
    /** The Mods tab: installed mods, the ones to install, and the step before the game that merges them. */
    private final ModsPage mods;

    private List<PatchCatalog.Choice> choices = new ArrayList<>();
    /** The row chosen in the list (GamePatch ids; "" for No Patch), or null: the one in use. */
    private String selected;
    /** The online list's text once read (null: none yet or unreachable). */
    private String online;
    /** Written by the list's thread: a failed fetch clears onlineAsked so the next reload asks again. */
    private volatile boolean onlineAsked, onlineDone, onlineFailed;
    /** After a failed fetch: told when the phone is online again (watchNetwork), so the list is asked at once. */
    private ConnectivityManager.NetworkCallback networkWatch;
    private long lastOnlineAsk;
    private boolean busy, listed;
    private String fileName, fileSize;

    HomePage(LauncherActivity activity, AppSettings settings, Runnable changed) {
        this.activity = activity;
        this.settings = settings;
        this.changed = changed;
        gameCard = card();
        gameRows = new LinearLayout(activity);
        gameRows.setOrientation(LinearLayout.VERTICAL);
        gameCard.addView(gameRows, Ui.matchWidth(0));

        patchCard = card();
        patchRows = new LinearLayout(activity);
        patchRows.setOrientation(LinearLayout.VERTICAL);
        patchCard.addView(patchRows, Ui.matchWidth(0));
        patchActions = new LinearLayout(activity);
        patchActions.setOrientation(LinearLayout.VERTICAL);
        patchNote = Ui.text(activity, "", 12.5f, Ui.SECONDARY);
        patchCard.addView(button(R.drawable.ic_folder, Tr.t("Choose a .patch File"), Ui.PLAIN, this::chooseFile), Ui.matchWidth(dp(14)));
        mods = new ModsPage(activity, settings, changed);
    }

    /** The Game tab: the game file and how it is read. */
    View gameView() { return gameCard; }

    /** The Patch tab: the translation patches. */
    View patchView() { return patchCard; }

    /** The Mods tab. */
    View modsView() { return mods.view(); }

    /** A share link: the Library at this mod. */
    void openMod(String id) { mods.openShared(id); }
    /** The Library, at the mod `id` when it isn't "". */
    void openLibrary(String id) { mods.openLibrary(id); }

    /** The patches were read at least once (before that patchName says nothing). */
    boolean listed() { return listed; }

    /** The patch in use, or null: none. */
    String patchName() {
        final PatchCatalog.Choice active = activeChoice();
        return active != null ? active.name : null;
    }

    /** The patch in use has a newer version to install. */
    boolean patchUpdate() {
        final PatchCatalog.Choice active = activeChoice();
        return active != null && active.installable();
    }

    /** The ticked mods; -1 while the installed ones are still being read. */
    int modsOn() {
        if (!Mods.ready()) return -1;
        int on = 0;
        if (AppFiles.hasFileAccess(activity)) for (Mods.Entry e : Mods.load(settings)) if (e.on) ++on;
        return on;
    }

    /** Installed mods with a newer version in the library. */
    int modUpdates() { return mods.updates(); }

    /** The patch in use and the installed mods with a newer version, `most` of them, each with its button; null: none. */
    View updatesCard(int most, Runnable all) {
        final List<View> rows = new ArrayList<>();
        final PatchCatalog.Choice patch = activeChoice();
        if (patch != null && patch.installable() && AppFiles.gameReady(activity)) {
            final boolean download = patch.local == null
                    || patch.online != null && Updater.isNewer(patch.online.version, patch.local.version);
            final PatchCatalog.Online source = download ? PatchCatalog.source(patch) : null;
            rows.add(ModsPage.updateRow(activity, patch.name, patch.installed.version, patch.newest(),
                    source != null ? source.size : 0, () -> {
                        if (!busy()) install(patch, null);
                    }));
        }
        rows.addAll(mods.updateRows());
        if (rows.size() > most + 1) {
            final int more = rows.size() - most;
            rows.subList(most, rows.size()).clear();
            final TextView rest = Ui.text(activity, String.format(Locale.ROOT, Tr.t("and %d more ›"), more), 13, Ui.GOLD2);
            rest.setGravity(Gravity.CENTER_VERTICAL);
            rest.setMinHeight(dp(40));
            rest.setOnClickListener(v -> all.run());
            rows.add(rest);
        }
        return ModsPage.updatesCard(activity, rows);
    }

    /** A patch or a mod is being downloaded or installed: the game must not start. */
    boolean busy() { return busy || mods.busy(); }

    /** Reads the game and the patches again (the phone first, the online list once it answers), then shows them. */
    void reload() {
        final boolean askOnline = !onlineAsked;
        onlineAsked = true;
        if (askOnline) lastOnlineAsk = android.os.SystemClock.elapsedRealtime();
        mods.reload();
        new Thread(() -> {
            Mods.warm();  // Mods.ready: the Play page's chip counts the ticked ones
            final List<PatchCatalog.Choice> local = PatchCatalog.local();
            describeGameFile();
            main.post(() -> show(local));
            if (!askOnline) return;
            try {
                online = PatchCatalog.fetchOnline();
                onlineFailed = false;
                main.post(this::stopWatchingNetwork);
            } catch (IOException e) {
                // Asked again at the next reload (each return to the launcher) and as soon as the phone is online
                // (watchNetwork): offline at the first start used to leave "can't be reached" until the app was
                // killed, and then until the page was rebuilt (switching the language; the user, 2026-11-29).
                android.util.Log.w("Basara", "patch list unreachable", e);
                onlineFailed = true;
                onlineAsked = false;
                main.post(this::watchNetwork);
            }
            onlineDone = true;
            final List<PatchCatalog.Choice> withOnline = PatchCatalog.local();
            main.post(() -> show(withOnline));
        }, "patch-list").start();
    }

    /** The phone has a working connection again (validated): the list that failed is asked again. */
    private void watchNetwork() {
        if (networkWatch != null || activity.isFinishing()) return;
        final ConnectivityManager connectivity = activity.getSystemService(ConnectivityManager.class);
        if (connectivity == null) return;
        networkWatch = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) main.post(HomePage.this::retryOnline);
            }
        };
        try {
            connectivity.registerDefaultNetworkCallback(networkWatch);
        } catch (RuntimeException e) {
            networkWatch = null;
        }
    }

    /** Stops watching (the list came, or the page goes). */
    void stopWatchingNetwork() {
        if (networkWatch == null) return;
        final ConnectivityManager connectivity = activity.getSystemService(ConnectivityManager.class);
        try {
            if (connectivity != null) connectivity.unregisterNetworkCallback(networkWatch);
        } catch (RuntimeException ignored) {
            // not registered any more
        }
        networkWatch = null;
    }

    /** At most one ask every 5 s: registering reports the current network at once, right after the failure. */
    private void retryOnline() {
        if (!onlineFailed || onlineAsked || busy || activity.isFinishing()) return;
        if (android.os.SystemClock.elapsedRealtime() - lastOnlineAsk < 5000) {
            main.postDelayed(this::retryOnline, 5000);
            return;
        }
        reload();
    }

    private void show(List<PatchCatalog.Choice> found) {
        if (activity.isFinishing()) return;
        PatchCatalog.merge(found, online);
        choices = found;
        listed = true;
        showGame();
        showPatches();
        // The mods' rows say what the patch in use does to them, and the online list has mods too.
        mods.online(online, onlineFailed, onlineDone);
        mods.show();
        changed.run();  // the Play page's chips and steps
        if (forRoom) offerForRoom();
    }

    // --- the game ------------------------------------------------------------------------------

    /** Read mode's file name and size (the content resolver, so off the UI thread). */
    private void describeGameFile() {
        final Uri source = AppFiles.gameSource(activity);
        String name = null, size = null;
        if (source != null) {
            if ("file".equals(source.getScheme()) && source.getPath() != null) {
                final File file = new File(source.getPath());
                name = file.getName();
                if (file.isFile()) size = gb(file.length());
            } else {
                try (Cursor c = activity.getContentResolver().query(source,
                        new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE}, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        name = c.getString(0);
                        if (!c.isNull(1)) size = gb(c.getLong(1));
                    }
                } catch (RuntimeException ignored) {
                    // the grant is gone: gameProblem says so
                }
            }
        }
        fileName = name;
        fileSize = size;
    }

    private void showGame() {
        gameRows.removeAllViews();
        final boolean present = AppFiles.hasGameData(activity);
        // The title card names the game; here the disc, the file and the patch, one row each.
        gameRows.addView(infoRow(Tr.t("Disc"), "S3HJ08 · Wii · " + Tr.t("Japan"), null));
        if (!present) {
            gameRows.addView(infoRow(Tr.t("Game File"), Tr.t("Not chosen yet"), null));
            return;
        }
        final Uri source = AppFiles.gameSource(activity);
        if (source != null) {
            gameRows.addView(infoRow(Tr.t("Game File"), (fileName != null ? fileName : source.getLastPathSegment())
                    + (fileSize != null ? "  ·  " + fileSize : ""), Tr.t("Read from File")));
        } else {
            gameRows.addView(infoRow(Tr.t("Game File"), Tr.t("Unpacked in the app"), null));
        }
        final PatchCatalog.Choice active = activeChoice();
        gameRows.addView(infoRow(Tr.t("Patch"), active != null ? label(active.installed)
                : Tr.t("None (original Japanese)"), null));
        if (AppFiles.hasFileAccess(activity)) {
            final int on = Mods.on(settings);
            gameRows.addView(infoRow(Tr.t("Mods"), on == 0 ? Tr.t("None") : String.format(Locale.ROOT,
                    Tr.t("%d on"), on), null));
        }
        // Another copy of the game (a damaged or incomplete ISO/RVZ, a new download): before, only the game's own
        // Settings > Game File could change it.
        gameRows.addView(button(R.drawable.ic_folder, Tr.t("Choose Another Game File"), Ui.PLAIN, activity::pickDisc),
                Ui.matchWidth(dp(10)));
        gameRows.addView(button(R.drawable.ic_check, Tr.t("Check Game Files"), Ui.PLAIN, activity::checkFiles),
                Ui.matchWidth(dp(8)));
    }

    /** A label and its value; `note` (or null) a smaller line under the value. */
    private View infoRow(String label, String value, String note) {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, dp(5), 0, dp(5));
        final TextView name = Ui.text(activity, label, 13, Ui.MUTED);
        row.addView(name, new LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.WRAP_CONTENT));
        final LinearLayout values = new LinearLayout(activity);
        values.setOrientation(LinearLayout.VERTICAL);
        final TextView text = Ui.text(activity, value, 13, Ui.TEXT);
        text.setTypeface(Ui.MEDIUM);
        values.addView(text);
        if (note != null) values.addView(Ui.text(activity, note, 11.5f, Ui.MUTED), Ui.matchWidth(dp(2)));
        row.addView(values, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return row;
    }

    // --- the patches ---------------------------------------------------------------------------

    /** The patch in use, when it is installed. */
    private PatchCatalog.Choice activeChoice() {
        final String id = settings.activePatch();
        for (PatchCatalog.Choice c : choices) if (c.id.equals(id) && c.installed != null) return c;
        return null;
    }

    private String activeId() {
        final PatchCatalog.Choice active = activeChoice();
        return active != null ? active.id : "";
    }

    private PatchCatalog.Choice selectedChoice() {
        final String id = selected != null ? selected : activeId();
        for (PatchCatalog.Choice c : choices) if (c.id.equals(id)) return c;
        return null;
    }

    private void showPatches() {
        patchRows.removeAllViews();
        for (View part : new View[] {patchNote, patchActions}) {
            if (part.getParent() instanceof LinearLayout) ((LinearLayout) part.getParent()).removeView(part);
        }
        showActions();  // for the chosen row, which takes them in
        final String chosen = selected != null ? selected : activeId();
        final boolean noneActive = activeId().isEmpty();
        patchRows.addView(patchRow("", Tr.t("No Patch"), null, Tr.t("The original Japanese game."),
                noneActive ? Tr.t("In use") : null, noneActive ? Ui.SUCCESS : Ui.MUTED, chosen.isEmpty()));
        for (PatchCatalog.Choice c : choices) {
            final String state;
            final int color;
            if (c.installed != null && c.id.equals(activeId())) {
                state = c.installable() ? Tr.t("In use · update ") + c.newest() + Tr.t(" available") : Tr.t("In use");
                color = c.installable() ? Ui.PENDING : Ui.SUCCESS;
            } else if (c.installed != null) {
                state = c.installable() ? Tr.t("Installed · update ") + c.newest() + Tr.t(" available") : Tr.t("Installed");
                color = c.installable() ? Ui.PENDING : Ui.SECONDARY;
            } else if (c.local != null && (c.online == null || !Updater.isNewer(c.online.version, c.local.version))) {
                state = Tr.t("On this phone: ") + c.local.file.getName();
                color = Ui.PENDING;
            } else if (c.online != null) {
                state = Tr.t("Download") + (c.online.size > 0 ? " · " + mb(c.online.size) : "");
                color = Ui.PENDING;
            } else {
                state = onlineFailed ? Tr.t("Not on this phone; the online list can't be reached")
                        : !onlineDone ? Tr.t("Checking the online list…") : Tr.t("Not available yet");
                color = Ui.MUTED;
            }
            final String version = c.installed != null ? c.installed.version : c.newest();
            patchRows.addView(patchRow(c.id, c.name, version, c.description, state, color, c.id.equals(chosen)));
        }
    }

    private View patchRow(String id, String name, String version, String about, String state, int stateColor,
                          boolean chosen) {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (!chosen) row.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL + 2));
        row.addView(radio(chosen), new LinearLayout.LayoutParams(dp(20), dp(20)));
        final LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout titleLine = new LinearLayout(activity);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = Ui.text(activity, name, 14.5f, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        titleLine.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (version != null && !version.isEmpty()) titleLine.addView(Ui.text(activity, "v" + version, 11.5f, Ui.MUTED));
        text.addView(titleLine);
        if (about != null && !about.isEmpty()) text.addView(Ui.text(activity, about, 12, Ui.SECONDARY), Ui.matchWidth(dp(2)));
        if (state != null) {
            final TextView line = Ui.text(activity, state, 11.5f, stateColor);
            line.setTypeface(Ui.MEDIUM);
            text.addView(line, Ui.matchWidth(dp(4)));
        }
        final LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(12);
        row.addView(text, textParams);
        if (!chosen) {
            row.setOnClickListener(v -> {
                if (busy) return;
                selected = id;
                showPatches();
            });
            row.setLayoutParams(Ui.matchWidth(dp(8)));
            return row;
        }
        // The chosen one opens: what can be done with it stands in it. Under the whole list nobody looked for it.
        final LinearLayout open = new LinearLayout(activity);
        open.setOrientation(LinearLayout.VERTICAL);
        open.setBackground(Ui.box(activity, Ui.SELECTED, Ui.ACCENT, Ui.RADIUS_CONTROL + 2));
        open.addView(row, Ui.matchWidth(0));
        final boolean any = patchActions.getChildCount() > 0, note = patchNote.length() > 0;
        for (View part : new View[] {patchNote, patchActions}) {
            if (!(part == patchNote ? note : any)) continue;
            final LinearLayout.LayoutParams at = Ui.matchWidth(0);
            at.setMargins(dp(12), 0, dp(12), part == patchActions || !any ? dp(12) : 0);
            open.addView(part, at);
        }
        open.setLayoutParams(Ui.matchWidth(dp(8)));
        return open;
    }

    /** A radio mark: a ring, filled with a dot when chosen. */
    private View radio(boolean chosen) {
        final FrameLayout mark = new FrameLayout(activity);
        mark.setBackground(Ui.box(activity, Color.TRANSPARENT, chosen ? Ui.ACCENT : Ui.BORDER_STRONG, 10));
        if (chosen) {
            final View dot = new View(activity);
            dot.setBackground(Ui.box(activity, Ui.ACCENT, 0, 5));
            mark.addView(dot, new FrameLayout.LayoutParams(dp(10), dp(10), Gravity.CENTER));
        }
        return mark;
    }

    /** What can be done with the chosen row, and a line about it: patchRow puts both into that row. */
    private void showActions() {
        patchActions.removeAllViews();
        patchNote.setText("");
        final boolean ready = AppFiles.gameReady(activity);
        final PatchCatalog.Choice c = selectedChoice();
        final String chosen = selected != null ? selected : activeId();
        if (chosen.isEmpty()) {
            if (!activeId().isEmpty()) {
                patchActions.addView(button(R.drawable.ic_play, Tr.t("Use the Original Game"), Ui.PRIMARY, () -> use("")));
            }
        } else if (c != null) {
            if (c.installable()) {
                final boolean update = c.installed != null;
                final boolean download = c.local == null || c.online != null && Updater.isNewer(c.online.version, c.local.version);
                // The small update when there is one from the installed version, else the whole patch.
                final PatchCatalog.Online source = PatchCatalog.source(c);
                final String label = (update ? Tr.t("Update") : Tr.t("Install"))
                        + (download && source != null && source.size > 0 ? " (" + mb(source.size) + ")" : "");
                final View install = button(R.drawable.ic_save, label, Ui.PRIMARY, () -> install(c, null));
                if (!ready) install.setAlpha(0.4f);
                patchActions.addView(install);
                if (!ready) patchNote.setText(Tr.t("Choose your game file first: the patch is made from it."));
                else if (c.installed == null) {
                    patchNote.setText(Tr.t("Made from your own game file and kept in SB3Utage/Riivolution; "
                            + "your game file isn't changed."));
                }
            }
            if (c.installed != null && !c.id.equals(activeId())) {
                patchActions.addView(button(R.drawable.ic_play, Tr.t("Use This Patch"),
                        c.installable() ? Ui.PLAIN : Ui.PRIMARY, () -> use(c.id)));
            }
            if (c.installed == null && !c.installable()) {
                // Not "not released": without the online list nobody knows.
                patchNote.setText(onlineFailed ? Tr.t("The patches online can't be reached. Check the internet connection, "
                        + "or choose a .patch file you have.") : !onlineDone ? Tr.t("Checking the online list…")
                        : Tr.t("Not released yet. When you have its .patch file, put it in Download or "
                        + "SB3Utage/Patch, or choose it below."));
                if (onlineFailed) {
                    patchActions.addView(button(0, Tr.t("Try Again"), Ui.PRIMARY, () -> {
                        onlineFailed = onlineDone = false;  // "Checking the online list…" until it answers
                        reload();
                    }));
                }
            }
            if (c.installed != null) {
                patchActions.addView(button(0, Tr.t("Remove ") + c.name, Ui.DANGER, () -> remove(c)));
            }
        }
    }

    private View button(int icon, String label, int style, Runnable run) {
        final LinearLayout button = Ui.button(activity, icon, label, style, v -> {
            if (!busy) run.run();
        });
        button.setLayoutParams(Ui.matchWidth(dp(8)));
        return button;
    }

    // --- actions -------------------------------------------------------------------------------

    /** Plays with patch `id` ("" none) from the next start; a game waiting in the background ends. */
    private void use(String id) {
        activity.endGame();
        CoopFollow.forget(activity);  // the player's own choice from now on
        settings.setActivePatch(id);
        selected = null;
        reload();
        changed.run();
    }

    private void remove(PatchCatalog.Choice c) {
        new Sheet(activity, Tr.t("Remove ") + c.name + "?",
                Tr.t("Its files are deleted from SB3Utage/Riivolution. You can install it again later."))
                .action(Tr.t("Remove"), null, true, true, () -> {
                    activity.endGame();
                    // Thousands of files: a sheet with the count, as installing has, instead of a page that sits
                    // still until it is done.
                    final ProgressBar bar = progressBar();
                    final TextView label = Ui.text(activity, Tr.t("Starting…"), 14, Ui.SECONDARY);
                    final LinearLayout box = new LinearLayout(activity);
                    box.setOrientation(LinearLayout.VERTICAL);
                    box.addView(bar, Ui.matchWidth(dp(4)));
                    box.addView(label, Ui.matchWidth(dp(6)));
                    final Sheet sheet = new Sheet(activity, Tr.t("Removing ") + c.name,
                            Tr.t("Keep the app open until it is done.")).view(box).cancelable(false);
                    sheet.show();
                    busy = true;
                    changed.run();
                    new Thread(() -> {
                        // Whatever happens, the page answers again: a stuck busy left every patch button dead.
                        try {
                            GamePatch.remove(c.id, (done, total) -> main.post(() -> {
                                bar.setIndeterminate(false);
                                bar.setProgress((int) (done * 1000L / Math.max(total, 1)));
                                label.setText(String.format(Locale.ROOT, Tr.t("Deleting… %d of %d files"), done,
                                        total));
                            }));
                        } catch (RuntimeException e) {
                            ErrorLog.write(activity, "Could not remove the patch", c.id, e);
                        }
                        main.post(() -> {
                            sheet.dismiss();
                            busy = false;
                            if (c.id.equals(settings.activePatch())) settings.setActivePatch("");
                            selected = null;
                            reload();
                            changed.run();
                            Toast.makeText(activity, c.name + Tr.t(" is removed."), Toast.LENGTH_SHORT).show();
                        });
                    }, "patch-remove").start();
                })
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    /** A .patch from anywhere on the phone. */
    private void chooseFile() {
        FileBrowser.showFiles(activity, FileBrowser.downloads(), Tr.t("Choose a .patch file"), null,
                file -> file.getName().toLowerCase(Locale.ROOT).endsWith(".patch"),
                Tr.t("No folders or .patch files here."), file -> new Thread(() -> {
                    try {
                        final GamePatch.Info info = GamePatch.read(file);
                        main.post(() -> confirmFile(info));
                    } catch (IOException e) {
                        main.post(() -> LogShare.errorSheet(activity, Tr.t("Can't use this file"), e.getMessage(),
                                file.getPath(), e).show());
                    }
                }, "patch-read").start());
    }

    private void confirmFile(GamePatch.Info info) {
        new Sheet(activity, info.name + (info.version.isEmpty() ? "" : " v" + info.version),
                info.description.isEmpty() ? null : info.description)
                .action(Tr.t("Install"), null, true, false, () -> install(null, info))
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    /**
     * Installs `choice` (from the phone's .patch, downloading it first when the online one is newer) or the
     * chosen file `file`, then uses it. Shows its progress; Cancel keeps what is done for the next try.
     */
    private void install(PatchCatalog.Choice choice, GamePatch.Info file) {
        if (!AppFiles.gameReady(activity)) {
            message(Tr.t("Choose your game file first"), Tr.t("The patch is made from your own game file."));
            return;
        }
        activity.endGame();  // a game in the background reads these files
        final ProgressBar bar = progressBar();
        final TextView label = Ui.text(activity, Tr.t("Starting…"), 14, Ui.SECONDARY);
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(bar, Ui.matchWidth(dp(4)));
        box.addView(label, Ui.matchWidth(dp(6)));
        final AtomicBoolean cancel = new AtomicBoolean();
        final String name = choice != null ? choice.name : file.name;
        final Sheet sheet = new Sheet(activity, Tr.t("Installing ") + name,
                Tr.t("Keep the app open until it is done. Your game file isn't changed."))
                .view(box)
                .cancelable(false);
        sheet.actionStay(Tr.t("Cancel"), true, button -> {
            cancel.set(true);
            button.setText(Tr.t("Stopping…"));
            label.setText(Tr.t("Stopping…"));
        });
        sheet.show();
        busy = true;
        changed.run();
        activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String failure = null;
            Throwable cause = null;
            GamePatch.Info info = file;
            try {
                if (info == null) {
                    boolean download = choice.local == null || choice.online != null
                            && Updater.isNewer(choice.online.version, choice.local.version);
                    if (!download && choice.online != null) {
                        main.post(() -> {
                            bar.setIndeterminate(true);
                            label.setText(Tr.t("Checking the patch file…"));
                        });
                        // The same version as the online list's: downloaded again unless it is that very file.
                        download = !PatchCatalog.matchesOnline(choice);
                    }
                    info = download ? PatchCatalog.download(choice, (done, total) -> main.post(() -> {
                        if (cancel.get()) return;
                        bar.setIndeterminate(total <= 0);
                        if (total > 0) bar.setProgress((int) (done * 1000 / total));
                        label.setText(String.format(Locale.ROOT, Tr.t("Downloading… %d of %d MB"),
                                done >> 20, total >> 20));
                    }), DownloadSheet.line(activity, main, label, cancel::get, choice.id), cancel) : choice.local;
                }
                if (info != null && !cancel.get()) {
                    main.post(() -> {
                        bar.setIndeterminate(true);
                        label.setText(Tr.t("Checking your game file…"));
                    });
                    GamePatch.install(activity, info, (done, total, files, totalFiles) -> main.post(() -> {
                        if (cancel.get()) return;
                        bar.setIndeterminate(false);
                        bar.setProgress((int) (done * 1000 / Math.max(total, 1)));
                        label.setText(String.format(Locale.ROOT, Tr.t("Installing… %d of %d files"), files, totalFiles));
                    }), cancel);
                    if (!cancel.get()) {
                        settings.setActivePatch(info.id);
                        // A download was only the way in: the installed copy is what is played.
                        if (PatchCatalog.isDownload(info.file)) {
                            //noinspection ResultOfMethodCallIgnored
                            info.file.delete();
                        }
                    }
                }
            } catch (IOException e) {
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            } catch (RuntimeException | Error e) {
                // Any Error too (not only OutOfMemoryError): an uncaught one ended this thread before the post
                // below, and busy stayed on, so every button of the patch page did nothing until a restart.
                failure = e.toString();
                cause = e;
            }
            // Which .patch it was, when the player brought it (Download, a picked file): that file may be the fault.
            if (failure != null && info != null && info.file != null && !PatchCatalog.isDownload(info.file)) {
                failure += "\n\n" + String.format(Tr.t("Patch file: %s"), info.file.getPath());
            }
            final String error = failure;
            final Throwable why = cause;
            final GamePatch.Info done = info;
            main.post(() -> {
                busy = false;
                activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                sheet.dismiss();
                selected = null;
                reload();
                changed.run();
                if (why instanceof Download.Broken) {
                    DownloadSheet.broken(activity, (Download.Broken) why, true, choice.id, () -> install(choice, null))
                            .action(Tr.t("Close"), null, false, false, null).show();
                } else if (error != null) {
                    // A damaged ISO or RVZ fails at the same file every time: "Install again" sent a player round
                    // eleven times (an Infinix X6895B, 1.0.7.2); DamagedFile's words say to get the file again.
                    final boolean damaged = DamagedFile.imageDamaged(error);
                    final Sheet failed = LogShare.errorSheet(activity, Tr.t("The patch couldn't be installed"), damaged
                            ? error : error + Tr.t("\n\nWhat was done is kept: Install again carries on from there."),
                            null, why);
                    if (damaged) failed.action(Tr.t("Choose Game File"), null, false, false, activity::pickDisc);
                    failed.show();
                } else if (cancel.get()) {
                    Toast.makeText(activity, Tr.t("Stopped. Install again to carry on."), Toast.LENGTH_LONG).show();
                } else if (done != null && !installedForRoom(done)) {
                    Toast.makeText(activity, done.name + Tr.t(" is installed and in use."), Toast.LENGTH_LONG).show();
                }
            });
        }, "patch-install").start();
    }

    // --- player 1's patch, for co-op (CoopFollow) ------------------------------------------------

    private boolean forRoom;  // player 1's patch is waited for in the list

    /** The co-op window sent the player here: player 1's patch chosen as soon as the list has it. */
    void installForRoom() {
        forRoom = CoopFollow.installing(activity) != null;
    }

    private void offerForRoom() {
        final CoopFollow follow = CoopFollow.installing(activity);
        PatchCatalog.Choice found = null;
        for (PatchCatalog.Choice c : choices) if (follow != null && c.id.equals(follow.id)) found = c;
        if (follow != null && found == null && !onlineDone) return;  // the online list is still to come
        forRoom = false;
        if (follow == null) return;
        if (found == null) {
            CoopFollow.forget(activity);
            message(Tr.t("Player 1's patch isn't in the list"), Tr.t("Player 1 plays with \"{patch}\" version {version}. It can't be "
                    + "installed from here: ask player 1 for their .patch file, or choose the same patch on both phones.")
                    .replace("{patch}", follow.id).replace("{version}", follow.version));
            return;
        }
        selected = follow.id;
        showPatches();
        new Sheet(activity, Tr.t("Player 1's patch"), Tr.t("Player 1 plays with {patch} version {version}. Install it below: the app "
                + "then starts the game and goes back to the room by itself. Player 1 keeps the room open meanwhile.")
                .replace("{patch}", found.name).replace("{version}", follow.version))
                .action(Tr.t("OK"), null, true, false, null)
                .action(Tr.t("Cancel"), null, false, false, () -> CoopFollow.forget(activity))
                .show();
    }

    /** After an installation: back to the room when it was player 1's patch. False: an ordinary one. */
    private boolean installedForRoom(GamePatch.Info done) {
        final CoopFollow follow = CoopFollow.installing(activity);
        if (follow == null || !follow.id.equals(done.id)) {
            CoopFollow.forget(activity);
            return false;
        }
        final GamePatch.Info now = GamePatch.installed(done.id);
        if (now == null || !follow.version.equals(now.version)) {
            // The list only has the newest version. An update of the player's own patch stays; another one was only for the room.
            follow.restore(activity);
            reload();
            changed.run();
            message(Tr.t("The versions still differ"), Tr.t("Player 1 has version {theirs}, this phone now has {ours}. Both players need "
                    + "the same one: ask player 1 to update the patch too.").replace("{theirs}", follow.version)
                    .replace("{ours}", now != null ? now.version : "?"));
            return true;
        }
        follow.state(activity, CoopFollow.JOIN);
        Toast.makeText(activity, Tr.t("Going back to the room…"), Toast.LENGTH_LONG).show();
        activity.playForRoom();
        return true;
    }

    // --- views ---------------------------------------------------------------------------------

    private LinearLayout card() {
        final LinearLayout card = new LinearLayout(activity);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.box(activity, Ui.CARD, Ui.BORDER, Ui.RADIUS_WINDOW));
        card.setPadding(dp(18), dp(16), dp(18), dp(16));
        return card;
    }

    private ProgressBar progressBar() {
        final ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.GRAB));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.FRAME));
        bar.setIndeterminateTintList(ColorStateList.valueOf(Ui.GRAB));
        bar.setMax(1000);
        bar.setIndeterminate(true);
        return bar;
    }

    private void message(String title, String body) {
        new Sheet(activity, title, body).action(Tr.t("OK"), null, true, false, null).show();
    }

    private static String label(GamePatch.Info info) {
        return info.name + (info.version == null || info.version.isEmpty() ? "" : " v" + info.version);
    }

    private static String gb(long bytes) {
        return String.format(Locale.ROOT, "%.2f GB", bytes / (double) (1L << 30));
    }

    private static String mb(long bytes) {
        // Decimal, as the release notes and the website give sizes.
        return String.format(Locale.ROOT, "%d MB", Math.max(1, Math.round(bytes / 1e6)));
    }

    private int dp(int value) { return Ui.dp(activity, value); }
}
