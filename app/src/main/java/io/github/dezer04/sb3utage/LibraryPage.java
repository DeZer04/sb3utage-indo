package io.github.dezer04.sb3utage;

import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The Mods tab's Library (ModLibrary, server/modlib/FORMAT.md): the library's mods with their pictures, a search, a
 * "Fits my game" filter (the patch in use) and "Updates" for installed mods with a newer version. A mod's details
 * sheet downloads and installs it through ModsPage (Mods.download: size and SHA-256 checked, then the normal
 * .sb3umod install).
 */
final class LibraryPage {
    private static final int SHOWN_MAX = 100;
    private static final long REFRESH_MS = 5 * 60_000L;

    private final LauncherActivity activity;
    private final AppSettings settings;
    private final ModsPage host;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** One pool for the app: the page is made again when the launcher is (a language change). */
    private static final ExecutorService previews = Executors.newFixedThreadPool(2);
    private final LinearLayout root, sorts, filters, list;
    private final TextView status, base;
    private final EditText search;

    private ModLibrary.Listing listing;
    private boolean loading, fitsOnly, updatesOnly;
    private int sort = ALL;  // which mods show
    private static final int ALL = 0, OFFICIAL = 1, DLC = 2, COMMUNITY = 3, EARLY = 4, POPULAR = 5;
    private String catalog;
    private boolean catalogDone;
    private long loadedAt;
    private Runnable filterLater;
    private String shared;  // a share link's mod, until the list is there to open it

    LibraryPage(LauncherActivity activity, AppSettings settings, ModsPage host) {
        this.activity = activity;
        this.settings = settings;
        this.host = host;
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        // The search box must not take the focus (and the keyboard) when the page shows.
        root.setFocusableInTouchMode(true);
        root.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        status = Ui.text(activity, "", 12, Ui.SECONDARY);
        root.addView(status, Ui.matchWidth(0));
        search = new EditText(activity);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setHint(Tr.t("Search mods, characters, authors"));
        search.setTextColor(Ui.TEXT);
        search.setHintTextColor(Ui.MUTED);
        search.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        search.setBackground(Ui.box(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL));
        search.setPadding(dp(12), dp(8), dp(12), dp(8));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (filterLater != null) main.removeCallbacks(filterLater);
                filterLater = LibraryPage.this::showList;
                main.postDelayed(filterLater, 250);
            }
        });
        search.setOnEditorActionListener((v, action, event) -> {
            hideKeyboard();
            showList();
            return true;
        });
        root.addView(search, Ui.matchWidth(dp(10)));
        sorts = new LinearLayout(activity);
        final android.widget.HorizontalScrollView sortsScroll = new android.widget.HorizontalScrollView(activity);
        sortsScroll.setHorizontalScrollBarEnabled(false);
        sortsScroll.addView(sorts);
        root.addView(sortsScroll, Ui.matchWidth(dp(8)));
        filters = new LinearLayout(activity);
        filters.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(filters, Ui.matchWidth(dp(8)));
        base = Ui.text(activity, "", 11.5f, Ui.MUTED);
        root.addView(base, Ui.matchWidth(dp(6)));
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, Ui.matchWidth(dp(2)));
    }

    View view() { return root; }

    /** Opens this mod's details: now, or when the list is read. */
    void openShared(String id) {
        shared = id;
        if (listing != null && !loading) showShared();
    }

    private void showShared() {
        if (shared == null || listing == null || !Mods.ready() || activity.isFinishing()) return;
        for (ModLibrary.Entry e : listing.mods) {
            if (!e.id.equals(shared)) continue;
            shared = null;
            details(e);
            return;
        }
        for (ModLibrary.Entry e : listing.soon) {
            if (!e.id.equals(shared)) continue;
            shared = null;
            soon(e);
            return;
        }
        if (loading) return;  // a newer list is on its way
        shared = null;
        android.widget.Toast.makeText(activity, listing.mods.isEmpty() && listing.error != null
                ? Tr.t("The mod library can't be reached. Check the internet connection.")
                : Tr.t("That mod isn't in the Library, or it was withdrawn."), android.widget.Toast.LENGTH_LONG).show();
    }

    /** Installed mods with a newer version in the library (0 until it is read). */
    int updates() { return listing == null || !Mods.ready() ? 0 : ModLibrary.updates(listing, installedById()); }

    /** The installed mods by id: read once per drawing, not once per row. */
    private static Map<String, Mods.Installed> installedById() {
        final Map<String, Mods.Installed> out = new HashMap<>();
        for (Mods.Installed m : Mods.installedAll()) out.put(m.id, m);
        return out;
    }

    /** The online list (patches.json) as HomePage has it: it may say where the library is. */
    void catalog(String json, boolean done) {
        // The first answer, or the list after a failed fetch: the library's place may have come with it.
        final boolean changed = done && (!catalogDone || (catalog == null && json != null));
        catalog = json;
        catalogDone = done;
        // Read while offline: read again now that the network is back.
        final boolean failed = listing != null && json != null && (listing.stale || listing.error != null);
        if (changed && (listing == null || listing.source == null || failed
                || !listing.source.equals(ModLibrary.indexUrl(json)))) {
            load();
        }
    }

    /** Reads the library unless a read is under way or a fresh one is there (`force`: always). */
    void refresh(boolean force) {
        if (!force && (loading || (listing != null && System.currentTimeMillis() - loadedAt < REFRESH_MS))) return;
        // Without a library set in the build, its place comes with the online list: wait for it.
        if (!catalogDone && ModLibrary.indexUrl(null) == null && !force) return;
        load();
    }

    private void load() {
        if (loading) return;
        loading = true;
        loadedAt = System.currentTimeMillis();
        host.libraryChanged();  // "Reading…" (drawn only while the Library shows)
        final String json = catalog;
        new Thread(() -> {
            final ModLibrary.Listing got = ModLibrary.load(activity, json);
            ModLibrary.trimPreviews(activity, 300);
            main.post(() -> {
                loading = false;
                if (activity.isFinishing()) return;
                listing = got;
                loadedAt = System.currentTimeMillis();
                host.libraryChanged();
            });
        }, "mod-library").start();
    }

    /** Draws the page (the list as read, the filters and the search as they are). */
    void show() {
        if (activity.isFinishing()) return;
        final String where;
        if (listing == null) {
            where = loading ? Tr.t("Reading the mod library…") : Tr.t("The mod library isn't read yet.");
        } else if (listing.source == null && catalog == null) {
            where = Tr.t("The mod library can't be reached. Check the internet connection.");
        } else if (listing.source == null) {
            where = Tr.t("No mod library is set yet: these are the online list's mods.");
        } else {
            final String host = hostOf(listing.source);
            final String when = listing.fetched > 0
                    ? DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(listing.fetched)) : "";
            if (listing.stale) {
                where = String.format(Tr.t("The mod library (%s) can't be reached: the list from %s shows."), host, when);
            } else if (listing.error != null && listing.mods.isEmpty()) {
                where = String.format(Tr.t("The mod library (%s) can't be read: %s"), host, listing.error);
            } else {
                where = String.format(Tr.t("%d mods from %s · %s"), listing.mods.size(), host, when);
            }
        }
        status.setText(where + (loading && listing != null ? "  ·  " + Tr.t("Refreshing…") : ""));
        status.setTextColor(listing != null && (listing.stale || listing.error != null) ? Ui.PENDING : Ui.SECONDARY);
        final Mods.Plan plan = Mods.plan(settings);
        base.setText(String.format(Tr.t("Your game: %s. \"Fits my game\" shows the mods made for it."), baseName(plan)));
        showFilters();
        showList();
        if (shared != null) main.post(this::showShared);
    }

    private void showFilters() {
        sorts.removeAllViews();
        final String[] names = {Tr.t("All"), Tr.t("Official"), "DLC", Tr.t("Community")};
        for (int i = 0; i < names.length; ++i) {
            final int which = i;
            sorts.addView(chip(names[i], sort == i, () -> sort = which));
            if (i == ALL && listing != null && listing.liked) sorts.addView(chip(Tr.t("Most popular"), sort == POPULAR, () -> sort = POPULAR));
        }
        sorts.addView(chip(Tr.t("Early access"), sort == EARLY, () -> {
            sort = EARLY;
            if (ModLibrary.earlyKey(activity) == null) askEarly();
        }));
        filters.removeAllViews();
        final int updates = updates();
        filters.addView(chip(Tr.t("Fits my game"), fitsOnly, () -> fitsOnly = !fitsOnly));
        filters.addView(chip(updates > 0 ? String.format(Locale.ROOT, Tr.t("Updates (%d)"), updates) : Tr.t("Updates"),
                updatesOnly, () -> updatesOnly = !updatesOnly));
        final View spacer = new View(activity);
        filters.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        final TextView again = Ui.chip(activity, "⟳", false, !loading, v -> refresh(true));
        again.setPadding(0, 0, 0, 0);
        filters.addView(again, new LinearLayout.LayoutParams(dp(40), dp(32)));
    }

    private TextView chip(String label, boolean on, Runnable flip) {
        final TextView chip = Ui.chip(activity, label, on, true, v -> {
            flip.run();
            showFilters();
            showList();
        });
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
        params.rightMargin = dp(6);
        chip.setLayoutParams(params);
        return chip;
    }

    private void showList() {
        list.removeAllViews();
        if (listing == null) return;
        final String baseTag = Mods.plan(settings).baseTag;
        final Map<String, Mods.Installed> installed = installedById();
        final String query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        final List<ModLibrary.Entry> shown = new ArrayList<>();
        for (ModLibrary.Entry e : listing.mods) {
            if (!query.isEmpty()) {
                boolean all = true;
                final String hay = e.haystack();
                for (String word : query.split("\\s+")) if (!hay.contains(word)) all = false;
                if (!all) continue;
            }
            if (sort != ALL && sort != POPULAR && !(sort == EARLY ? e.early : sort == OFFICIAL ? e.official : sort == DLC ? e.dlc
                    : !e.official && !e.dlc)) continue;
            if (fitsOnly && ModLibrary.misfit(e, baseTag) != null) continue;
            if (updatesOnly && !update(e, installed)) continue;
            shown.add(e);
        }
        // The developer's mods and DLC first, each under its heading; in one, updates first, then the newest.
        shown.sort((a, b) -> {
            if (sort == POPULAR && a.points != b.points) return b.points - a.points;
            if (sort != POPULAR && group(a) != group(b)) return group(a) - group(b);
            final int ua = update(a, installed) ? 0 : 1, ub = update(b, installed) ? 0 : 1;
            if (ua != ub) return ua - ub;
            final int byDate = b.updated.compareTo(a.updated);
            return byDate != 0 ? byDate : a.name.compareToIgnoreCase(b.name);
        });
        final List<ModLibrary.Entry> soon = new ArrayList<>(), announced = new ArrayList<>();
        for (ModLibrary.Entry e : listing.soon) {
            boolean all = (sort == ALL || (sort == EARLY && e.early)) && !updatesOnly;
            for (String word : query.split("\\s+")) all &= e.haystack().contains(word);
            if (all) (e.announced ? announced : soon).add(e);
        }
        if (!announced.isEmpty()) heading(Tr.t("Coming soon"));
        for (ModLibrary.Entry e : announced) list.addView(row(e, baseTag, null));
        if (sort == EARLY) {
            final boolean member = ModLibrary.earlyKey(activity) != null;
            if (listing.earlyError != null) {
                list.addView(Ui.text(activity, listing.earlyError, 13, Ui.PENDING), Ui.matchWidth(dp(10)));
            } else if (shown.isEmpty() && !(member && !soon.isEmpty())) {
                list.addView(Ui.text(activity, member ? Tr.t("No early access mods right now.")
                        : Tr.t("Early access mods are for members. Enter your code to see them."), 13, Ui.MUTED), Ui.matchWidth(dp(10)));
            }
            final TextView code = Ui.chip(activity, member ? Tr.t("Change the code") : Tr.t("Enter the code"), false, true, v -> askEarly());
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(32));
            at.topMargin = dp(10);
            list.addView(code, at);
        } else if (!soon.isEmpty()) {
            heading(Tr.t("Early access"));
        }
        for (ModLibrary.Entry e : soon) list.addView(row(e, baseTag, null));
        if (shown.isEmpty() && (sort == EARLY || !soon.isEmpty() || !announced.isEmpty())) return;
        if (shown.isEmpty()) {
            list.addView(Ui.text(activity, listing.mods.isEmpty() ? Tr.t("The library has no mods yet.")
                    : Tr.t("No mod matches."), 13, Ui.MUTED), Ui.matchWidth(dp(10)));
            return;
        }
        final boolean headings = sort == ALL && (group(shown.get(0)) != COMMUNITY || !soon.isEmpty() || !announced.isEmpty());
        for (int i = 0; i < shown.size() && i < SHOWN_MAX; ++i) {
            final int group = group(shown.get(i));
            if (headings && (i == 0 || group != group(shown.get(i - 1)))) {
                heading(group == OFFICIAL ? Tr.t("Official") : group == DLC ? "DLC" : Tr.t("Community"));
            }
            list.addView(row(shown.get(i), baseTag, installed.get(shown.get(i).id)));
        }
        if (shown.size() > SHOWN_MAX) {
            list.addView(Ui.text(activity, String.format(Locale.ROOT, Tr.t("%d of %d shown: search to find the others."),
                    SHOWN_MAX, shown.size()), 11.5f, Ui.MUTED), Ui.matchWidth(dp(6)));
        }
    }

    private void heading(String text) {
        final TextView heading = Ui.text(activity, text, 13, Ui.SECONDARY);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        list.addView(heading, Ui.matchWidth(dp(14)));
    }

    /** When an early access mod opens to everybody, by the server's clock and in the phone's time zone. An announced one without a day, or whose day is over: "Coming soon". */
    private String opens(ModLibrary.Entry e) {
        if (e.announced && (e.opens == 0 || (listing != null && listing.now() > 0 && e.opens <= listing.now()))) return Tr.t("Coming soon");
        return ModLibrary.opensLine(e.opens, listing == null ? 0 : listing.now(),
                DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(e.opens)));
    }

    /** "by <author>", and that the server marks them a Verified Creator. */
    private static String byLine(ModLibrary.Entry e) {
        return Tr.t("by ") + e.author + (e.creatorVerified ? " ✓ " + Tr.t("Verified Creator") : "");
    }

    private static String likes(ModLibrary.Entry e) {
        return e.likes == 1 ? Tr.t("1 like") : String.format(Locale.ROOT, Tr.t("%d likes"), e.likes);
    }

    private static String downloads(ModLibrary.Entry e) {
        return e.downloads == 1 ? Tr.t("1 download") : String.format(Locale.ROOT, Tr.t("%d downloads"), e.downloads);
    }

    private static int group(ModLibrary.Entry e) { return e.dlc ? DLC : e.official ? OFFICIAL : COMMUNITY; }

    /** OFFICIAL, DLC and the price, as small labels; null when it has none. */
    private View badges(ModLibrary.Entry e) {
        if (!e.official && !e.dlc && !e.early && !e.popular && e.heavy <= 0 && e.price <= 0 && e.newCharacters.isEmpty()) return null;
        final LinearLayout line = new LinearLayout(activity);
        if (e.official) badge(line, Tr.t("OFFICIAL"), 0xFFFFFFFF, Ui.ACCENT, 0);
        if (e.dlc) badge(line, "DLC", 0xFF1A1C23, Ui.PENDING, 0);
        if (e.early) badge(line, "EARLY ACCESS", 0xFF1A1C23, Ui.PENDING, 0);
        if (e.popular) badge(line, Tr.t("POPULAR"), Ui.SUCCESS, Ui.HOVER, Ui.BORDER_STRONG);
        if (!e.newCharacters.isEmpty()) badge(line, Tr.t("NEW CHARACTER"), Ui.TEXT, Ui.HOVER, Ui.BORDER_STRONG);
        if (e.price > 0) badge(line, ModLibrary.price(e), Ui.TEXT, Ui.HOVER, Ui.BORDER_STRONG);
        if (e.heavy > 0) badge(line, Tr.t("HEAVY MODEL"), Ui.PENDING, Ui.HOVER, Ui.BORDER_STRONG);
        return line;
    }

    private void badge(LinearLayout line, String label, int color, int fill, int border) {
        final TextView badge = Ui.text(activity, label, 10, color);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setSingleLine(true);
        badge.setPadding(dp(6), dp(1), dp(6), dp(1));
        badge.setBackground(Ui.box(activity, fill, border, 4));
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.rightMargin = dp(5);
        line.addView(badge, params);
    }

    private static boolean update(ModLibrary.Entry e, Map<String, Mods.Installed> installed) {
        final Mods.Installed have = installed.get(e.id);
        return have != null && ModPackage.compareVersions(e.version, have.version()) > 0;
    }

    private View row(ModLibrary.Entry e, String baseTag, Mods.Installed have) {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(12), dp(10));
        row.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL + 2));
        final ImageView picture = new ImageView(activity);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.setBackground(Ui.box(activity, Ui.FRAME, Ui.BORDER, Ui.RADIUS_CONTROL));
        picture.setClipToOutline(true);
        row.addView(picture, new LinearLayout.LayoutParams(dp(96), dp(54)));
        loadPicture(picture, e.preview, dp(192));
        final LinearLayout text = new LinearLayout(activity);
        text.setOrientation(LinearLayout.VERTICAL);
        final LinearLayout titleLine = new LinearLayout(activity);
        titleLine.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = Ui.text(activity, e.name, 14.5f, Ui.TEXT);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setMaxLines(2);
        titleLine.addView(title, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        if (!e.version.isEmpty()) titleLine.addView(Ui.text(activity, "v" + e.version, 11.5f, Ui.MUTED));
        text.addView(titleLine);
        final View badges = badges(e);
        if (badges != null) text.addView(badges, Ui.matchWidth(dp(2)));
        final StringBuilder by = new StringBuilder();
        if (!e.author.isEmpty()) by.append(byLine(e));
        if (e.size > 0) by.append(by.length() > 0 ? " · " : "").append(mb(e.size));
        if (e.likes > 0) by.append(by.length() > 0 ? " · " : "").append(likes(e));
        if (e.downloads > 0) by.append(by.length() > 0 ? " · " : "").append(downloads(e));
        if (by.length() > 0) text.addView(Ui.text(activity, by.toString(), 12, Ui.SECONDARY), Ui.matchWidth(dp(1)));
        final String about = about(e);
        if (!about.isEmpty()) {
            final TextView kinds = Ui.text(activity, about, 11.5f, Ui.MUTED);
            kinds.setSingleLine(true);
            kinds.setEllipsize(android.text.TextUtils.TruncateAt.END);
            text.addView(kinds, Ui.matchWidth(dp(1)));
        }
        if (e.opens > 0 || e.announced) text.addView(Ui.text(activity, opens(e), 11.5f, e.version.isEmpty() ? Ui.PENDING : Ui.MUTED), Ui.matchWidth(dp(3)));
        if (!e.version.isEmpty()) {
            final TextView state = Ui.text(activity, "", 11.5f, Ui.MUTED);
            state.setTypeface(Ui.MEDIUM);
            state(e, baseTag, have, state);
            text.addView(state, Ui.matchWidth(dp(3)));
        }
        final LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        textParams.leftMargin = dp(12);
        row.addView(text, textParams);
        row.setClickable(true);
        row.setOnClickListener(v -> {
            hideKeyboard();
            if (e.version.isEmpty()) soon(e);
            else details(e);
        });
        row.setLayoutParams(Ui.matchWidth(dp(8)));
        return row;
    }

    /** The state line: installed, an update, why it won't play here, or what a download takes. */
    private void state(ModLibrary.Entry e, String baseTag, Mods.Installed have, TextView line) {
        final String misfit = ModLibrary.misfit(e, baseTag);
        if (have != null && ModPackage.compareVersions(e.version, have.version()) <= 0) {
            line.setText(Tr.t("Installed") + (have.version().isEmpty() ? "" : " · v" + have.version()));
            line.setTextColor(Ui.SUCCESS);
        } else if (ModLibrary.tooNew(e)) {
            line.setText(misfit);
            line.setTextColor(Ui.MUTED);
        } else if (have != null) {
            line.setText(String.format(Tr.t("Update available: v%s → v%s"), have.version(), e.version));
            line.setTextColor(Ui.PENDING);
        } else if (misfit != null) {
            line.setText(misfit);
            line.setTextColor(Ui.DANGER_TEXT);
        } else if (e.price > 0 && ModLibrary.code(activity, e.id) == null) {
            line.setText(Tr.t("Paid: needs a purchase code"));
            line.setTextColor(Ui.PENDING);
        } else {
            line.setText(Tr.t("Download") + (e.size > 0 ? " · " + mb(e.size) : ""));
            line.setTextColor(Ui.PENDING);
        }
    }

    private static String about(ModLibrary.Entry e) {
        final List<String> parts = new ArrayList<>(e.characters);
        for (String t : e.tags) if (!t.equals("character")) parts.add(Tr.t(t));
        return String.join(" · ", parts);
    }

    /** The index's kind words (model, motion, …) in the player's language when id.txt has them. */
    private static List<String> kinds(List<String> tags) {
        final List<String> out = new ArrayList<>();
        for (String t : tags) out.add(Tr.t(t));
        return out;
    }

    // --- one mod ----------------------------------------------------------------------------------------

    /** An early access mod for somebody who isn't a member, or an announced one: what it is, and when it opens. */
    private void soon(ModLibrary.Entry e) {
        final Sheet sheet = new Sheet(activity, e.name, e.author.isEmpty() ? null : byLine(e));
        if (e.preview != null) picture(sheet, e.preview);
        final View badges = badges(e);
        if (badges != null) sheet.view(badges);
        if (!e.description.isEmpty()) sheet.paragraph(e.description);
        sheet.note(opens(e));
        if (e.announced) {
            sheet.paragraph(Tr.t("The file is still locked"));
            if (!e.note.isEmpty()) sheet.note(e.note);
        } else sheet.note(Tr.t("Members can install it earlier. From that day on it is free for everybody."));
        if (!e.announced && ModLibrary.earlyKey(activity) == null) sheet.action(Tr.t("Enter the code"), null, false, false, this::askEarly);
        sheet.action(Tr.t("Close"), null, true, false, null).show();
    }

    private void picture(Sheet sheet, String preview) {
        final ImageView image = new ImageView(activity);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setMinimumHeight(dp(120));
        sheet.view(image);
        loadPicture(image, preview, dp(480));
    }

    private void details(ModLibrary.Entry e) {
        final Mods.Installed have = Mods.installed(e.id);
        final String baseTag = Mods.plan(settings).baseTag;
        final Sheet sheet = new Sheet(activity, e.name + " v" + e.version, e.author.isEmpty() ? null : byLine(e));
        if (e.preview != null) picture(sheet, e.preview);
        final View badges = badges(e);
        if (badges != null) sheet.view(badges);
        if (!e.description.isEmpty()) sheet.paragraph(e.description);
        if (e.opens > 0) sheet.note(opens(e));
        final String misfit = ModLibrary.misfit(e, baseTag);
        final boolean tooNew = ModLibrary.tooNew(e);
        if (misfit != null) {
            sheet.warning(misfit, tooNew ? Tr.t("Update SB3Utage to install it.")
                    : Tr.t("It installs, but may not play with the patch in use."));
        }
        if (!e.newCharacters.isEmpty()) sheet.note(String.format(Tr.t("New playable characters: %s. Turn the select screen's page with R1 / L1 to find them."),
                String.join(", ", e.newCharacters)));
        if (e.heavy > 0) heavyWarning(sheet, e.heavy);
        if (!e.characters.isEmpty()) sheet.note(Tr.t("Characters: ") + String.join(", ", e.characters));
        if (!e.tags.isEmpty()) sheet.note(Tr.t("Kind: ") + String.join(", ", kinds(e.tags)));
        if (!e.touches.isEmpty()) {
            final List<String> files = new ArrayList<>();
            for (String t : e.touches) files.add(t.replaceFirst("^rom/", ""));
            sheet.paragraph(Tr.t("Changes:") + "\n• " + String.join("\n• ", files));
        } else if (e.hasTextures) {
            sheet.paragraph(Tr.t("Changes no game file (textures only)."));
        }
        if (!e.requires.isEmpty()) sheet.note(Tr.t("Needs: ") + String.join(", ", e.requires));
        if (!e.conflicts.isEmpty()) sheet.note(Tr.t("Not together with: ") + String.join(", ", e.conflicts));
        if (!e.appMin.isEmpty()) sheet.note(String.format(Tr.t("For SB3Utage %s and newer."), e.appMin));
        if (!e.license.isEmpty()) sheet.note(Tr.t("License: ") + e.license);
        if (e.versions.size() > 1 || (e.versions.size() == 1 && !e.versions.get(0).notes.isEmpty())) {
            final StringBuilder v = new StringBuilder(Tr.t("Versions:"));
            for (ModLibrary.Version ver : e.versions) {
                v.append("\n• v").append(ver.version);
                if (!ver.date.isEmpty()) v.append(" · ").append(ver.date);
                if (!ver.notes.isEmpty()) v.append(" · ").append(ver.notes);
            }
            sheet.note(v.toString());
        }
        sheet.note(e.id + (e.size > 0 ? " · " + mb(e.size) : "") + (e.updated.isEmpty() ? "" : " · " + e.updated)
                + (e.sha256 != null && e.sha256.length() >= 8 ? " · sha256 " + e.sha256.substring(0, 8) : ""));
        if (have != null) sheet.note(Tr.t("Installed: ") + "v" + have.version());
        final boolean newer = have == null || ModPackage.compareVersions(e.version, have.version()) > 0;
        final boolean needsCode = e.price > 0 && ModLibrary.code(activity, e.id) == null;
        if (e.price > 0) {
            sheet.note(Tr.t("Paid mod: the seller gives you a code, and later versions come with the same code. In co-op both phones need the mod."));
        }
        if (newer && !tooNew && needsCode) {
            sheet.action(Tr.t("Enter the code"), null, true, false, () -> askCode(e));
            if (e.buyUrl != null) {
                sheet.action(Tr.t("Buy") + " · " + ModLibrary.price(e), hostOf(e.buyUrl), false, false, () -> open(e.buyUrl));
            }
        } else if (newer && !tooNew) {
            sheet.action(have == null ? Tr.t("Install") : Tr.t("Update"), null, true, false, () -> {
                if (host.busy()) return;
                host.installFromLibrary(e.online());
            });
        }
        final String share = listing == null ? null : ModLibrary.shareUrl(listing.source, e);
        if (share != null) sheet.action(Tr.t("Share"), hostOf(share), false, false, () -> share(e, share));
        // A like needs the site's login: the mod's page there has the button.
        if (share != null && listing.liked && !e.early) {
            sheet.action(Tr.t("Like it on the website"), e.likes > 0 ? likes(e) : hostOf(share), false, false, () -> open(share));
        }
        if (e.donateUrl != null) {
            sheet.action(Tr.t("Donate to the creator"), hostOf(e.donateUrl), false, false, () -> open(e.donateUrl));
        }
        sheet.action(Tr.t("Close"), null, !newer || tooNew, false, null).show();
    }

    /** A mod whose models have far more polygons than the original ones: said before it is installed. */
    static void heavyWarning(Sheet sheet, double times) {
        sheet.warning(Tr.t("Heavy model"), String.format(Tr.t("Its 3D model is %s times as big as the original one. "
                + "On phones with little memory the game may slow down or close."), new java.text.DecimalFormat("0.#").format(times)));
    }

    /** The code of a member (the library's Membership page), kept until it is changed or removed. */
    private void askEarly() {
        final EditText field = codeField();
        final TextView wrong = Ui.text(activity, "", 13, Ui.PENDING);
        wrong.setVisibility(View.GONE);
        final boolean member = ModLibrary.earlyKey(activity) != null;
        final Sheet sheet = new Sheet(activity, Tr.t("Early access"),
                Tr.t("Members install mods before they open to everybody. Your code is on the Membership page of the website."))
                .view(field)
                .view(wrong)
                .actionIf(Tr.t("Use this code"), true, () -> {
                    final String code = field.getText().toString().trim();
                    if (ModLibrary.setEarlyKey(activity, code)) {
                        refresh(true);
                        return true;
                    }
                    wrong.setText(ModLibrary.isMembershipCode(code) ? ModLibrary.membershipCodeHint()
                            : Tr.t("That isn't an early access code."));
                    wrong.setVisibility(View.VISIBLE);
                    return false;
                });
        final String page = listing == null ? null : ModLibrary.resolve(listing.source, "/kreator/early");
        if (page != null) sheet.action(Tr.t("Open the Membership page"), hostOf(page), false, false, () -> open(page));
        if (member) {
            sheet.action(Tr.t("Remove the code"), null, false, false, () -> {
                ModLibrary.setEarlyKey(activity, null);
                refresh(true);
            });
        }
        sheet.action(Tr.t("Cancel"), null, false, false, null).show();
    }

    /** The purchase code of a paid mod; it is checked by the download (ModLibrary.claim). */
    private void askCode(ModLibrary.Entry e) {
        final EditText field = codeField();
        new Sheet(activity, Tr.t("Purchase code"), e.name)
                .view(field)
                .action(Tr.t("Install"), null, true, false, () -> {
                    final String code = field.getText().toString().trim();
                    if (code.isEmpty() || host.busy()) return;
                    ModLibrary.setCode(activity, e.id, code);
                    host.installFromLibrary(e.online());
                })
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    private EditText codeField() {
        final EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setHint("SB3-XXXXX-XXXXX-XXXXX");
        field.setTextColor(Ui.TEXT);
        field.setHintTextColor(Ui.MUTED);
        field.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        field.setGravity(Gravity.CENTER);
        field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.AllCaps(),
                new android.text.InputFilter.LengthFilter(40)});
        return field;
    }

    /** The mod's page, to any app that takes a text. */
    private void share(ModLibrary.Entry e, String url) {
        final android.content.Intent send = new android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                .putExtra(android.content.Intent.EXTRA_SUBJECT, e.name)
                .putExtra(android.content.Intent.EXTRA_TEXT, e.name + (e.author.isEmpty() ? "" : " " + Tr.t("by ") + e.author) + "\n" + url);
        try {
            activity.startActivity(android.content.Intent.createChooser(send, Tr.t("Share")));
        } catch (RuntimeException ex) {
            android.widget.Toast.makeText(activity, url, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private void open(String url) {
        try {
            activity.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)));
        } catch (android.content.ActivityNotFoundException ignored) {
            android.widget.Toast.makeText(activity, url, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    // --- pieces -----------------------------------------------------------------------------------------

    private void loadPicture(ImageView view, String url, int width) {
        view.setTag(url);
        view.setImageDrawable(null);
        if (url == null) return;
        previews.execute(() -> {
            final Bitmap b = ModLibrary.preview(activity, url, width);
            if (b == null) return;
            main.post(() -> {
                if (url.equals(view.getTag())) view.setImageBitmap(b);
            });
        });
    }

    private void hideKeyboard() {
        final InputMethodManager im = activity.getSystemService(InputMethodManager.class);
        if (im != null) im.hideSoftInputFromWindow(search.getWindowToken(), 0);
        search.clearFocus();
    }

    /** The patch in use as the player knows it ("Full Patch Indo 1.4.0"), or the Japanese game. */
    private static String baseName(Mods.Plan plan) {
        if (plan.patchId.isEmpty()) return Tr.t("the Japanese game");
        final GamePatch.Info info = GamePatch.installed(plan.patchId);
        return info != null ? info.name + " " + info.version : plan.baseTag;
    }

    private static String hostOf(String url) {
        try {
            final java.net.URI u = java.net.URI.create(url);
            return u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        } catch (IllegalArgumentException e) {
            return url;
        }
    }

    private static String mb(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", Math.max(0.1, bytes / 1e6));
    }

    private int dp(int value) { return Ui.dp(activity, value); }
}
