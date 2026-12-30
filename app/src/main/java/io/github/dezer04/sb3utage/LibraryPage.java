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
    private static final long REFRESH_MS = 5 * 60_000L;

    private final LauncherActivity activity;
    private final AppSettings settings;
    private final ModsPage host;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** One pool for the app: the page is made again when the launcher is (a language change). */
    private static final ExecutorService previews = Executors.newFixedThreadPool(2);
    private final LinearLayout root, tools, sorts, problem, list;
    private final TextView again, status, base;
    private final EditText search;

    private ModLibrary.Listing listing;
    private boolean loading, fitsOnly, updatesOnly;
    private int sort = ALL;  // which mods show
    private static final int ALL = 0, OFFICIAL = 1, DLC = 2, COMMUNITY = 3, EARLY = 4, POPULAR = 5;
    private int order = NEWEST;  // in each section
    private static final int NEWEST = 0, LIKED = 1, NAME = 2;
    private int page;               // of the long section, from 0 ...
    private String pagedFor = "";   // ... for this search, filter and order: another one begins at the first page
    private View section, firstRow;  // where that section begins on the page drawn, and its first mod
    private volatile int drawn;     // the list drawn last: a picture still waiting for an older one isn't loaded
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
        problem = new LinearLayout(activity);  // why there is no list, or an old one
        problem.setOrientation(LinearLayout.VERTICAL);
        root.addView(problem, Ui.matchWidth(0));
        tools = new LinearLayout(activity);
        tools.setOrientation(LinearLayout.VERTICAL);
        root.addView(tools, Ui.matchWidth(0));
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
        search.setMinHeight(dp(44));
        final LinearLayout find = new LinearLayout(activity);
        find.addView(search, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        again = Ui.chip(activity, "⟳", false, true, v -> refresh(true));
        again.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        again.setPadding(0, 0, 0, 0);
        again.setContentDescription(Tr.t("Refresh the list"));
        final TextView sorted = Ui.chip(activity, "⇅", false, true, v -> askOrder());
        sorted.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        sorted.setPadding(0, 0, 0, 0);
        sorted.setContentDescription(Tr.t("Sort the mods"));
        final LinearLayout.LayoutParams sortedAt = new LinearLayout.LayoutParams(dp(44), dp(44));
        sortedAt.leftMargin = dp(8);
        find.addView(sorted, sortedAt);
        final LinearLayout.LayoutParams againAt = new LinearLayout.LayoutParams(dp(44), dp(44));
        againAt.leftMargin = dp(8);
        find.addView(again, againAt);
        tools.addView(find, Ui.matchWidth(0));
        sorts = new LinearLayout(activity);
        final android.widget.HorizontalScrollView sortsScroll = new android.widget.HorizontalScrollView(activity);
        sortsScroll.setHorizontalScrollBarEnabled(false);
        sortsScroll.addView(sorts);
        tools.addView(sortsScroll, Ui.matchWidth(dp(8)));
        base = Ui.text(activity, "", 11.5f, Ui.MUTED);
        tools.addView(base, Ui.matchWidth(dp(6)));
        list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        root.addView(list, Ui.matchWidth(dp(2)));
        status = Ui.text(activity, "", 11.5f, Ui.MUTED);
        root.addView(status, Ui.matchWidth(dp(12)));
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

    /** Installed mods with a newer version in the library (none until it is read). */
    List<ModLibrary.Entry> newer() {
        return listing == null || !Mods.ready() ? new ArrayList<>() : ModLibrary.newer(listing, installedById());
    }

    private int updates() { return newer().size(); }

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
        showProblem();
        final boolean some = listing != null && !(listing.mods.isEmpty() && listing.soon.isEmpty());
        tools.setVisibility(some ? View.VISIBLE : View.GONE);
        list.setVisibility(some ? View.VISIBLE : View.GONE);
        // Where the list is from and how old it is: under it, few need it.
        status.setVisibility(some && listing.source != null && !listing.stale ? View.VISIBLE : View.GONE);
        if (some) status.setText(String.format(Tr.t("%d mods from %s · %s"), listing.mods.size(), hostOf(listing.source), fetched())
                + (loading ? "  ·  " + Tr.t("Refreshing…") : ""));
        again.setAlpha(loading ? 0.4f : 1f);  // it stays enabled, or a gamepad's focus would fall off it: load() reads once at a time
        base.setText(String.format(Tr.t("Your game: %s. \"Fits my game\" shows the mods made for it."), baseName(Mods.plan(settings))));
        base.setVisibility(fitsOnly ? View.VISIBLE : View.GONE);
        showFilters();
        showList();
        if (shared != null) main.post(this::showShared);
    }

    private String fetched() {
        return listing.fetched > 0
                ? DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(listing.fetched)) : "";
    }

    /** Above the list: that it is being read, that an old one shows, or why there is none and Try Again. */
    private void showProblem() {
        problem.removeAllViews();
        if (listing == null) {
            problem.addView(Ui.text(activity, loading ? Tr.t("Reading the mod library…") : Tr.t("The mod library isn't read yet."),
                    13, Ui.SECONDARY));
        } else if (listing.source == null && catalog != null) {
            problem.addView(Ui.text(activity, Tr.t("No mod library is set yet: these are the online list's mods."), 12, Ui.SECONDARY));
        } else if (listing.stale) {
            problem.addView(Ui.text(activity, String.format(Tr.t("The mod library (%s) can't be reached: the list from %s shows."),
                    hostOf(listing.source), fetched()), 12.5f, Ui.PENDING));
        } else if (listing.mods.isEmpty() && listing.soon.isEmpty() && (listing.error != null || listing.source == null)) {
            problem.addView(Ui.text(activity, loading ? Tr.t("Reading the mod library…")
                    : Tr.t("The mod library can't be reached. Check the internet connection."), 14, Ui.TEXT));
            // The reason in the system's words: for a report.
            if (listing.error != null) problem.addView(Ui.text(activity, listing.error, 11.5f, Ui.MUTED), Ui.matchWidth(dp(4)));
            final TextView retry = Ui.textButton(activity, Tr.t("Try Again"), Ui.PRIMARY, v -> refresh(true));
            retry.setEnabled(!loading);
            retry.setAlpha(loading ? 0.45f : 1f);
            problem.addView(retry, Ui.matchWidth(dp(12)));
        } else if (listing.mods.isEmpty() && listing.soon.isEmpty()) {
            problem.addView(Ui.text(activity, Tr.t("The library has no mods yet."), 13, Ui.MUTED));
        }
        problem.setVisibility(problem.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        problem.setPadding(0, 0, 0, tools.getVisibility() == View.VISIBLE ? dp(10) : 0);
    }

    /** One row to push sideways: which mods, the ones with an update, the ones that fit; kinds the library doesn't have are left out. */
    private void showFilters() { Ui.redraw(sorts, this::fillFilters); }

    private void fillFilters() {
        sorts.removeAllViews();
        sorts.addView(chip(Tr.t("All"), sort == ALL, () -> sort = ALL));
        final int updates = updates();
        if (updates > 0 || updatesOnly) {
            sorts.addView(chip(String.format(Locale.ROOT, Tr.t("Updates (%d)"), updates), updatesOnly, () -> updatesOnly = !updatesOnly));
        }
        final String[] names = {Tr.t("Official"), "DLC", Tr.t("Community")};
        final boolean[] has = new boolean[COMMUNITY + 1];
        if (listing != null) for (ModLibrary.Entry e : listing.mods) has[group(e)] = true;
        for (int which = OFFICIAL; which <= COMMUNITY; ++which) {
            final int kind = which;
            if (has[kind] || sort == kind) sorts.addView(chip(names[kind - 1], sort == kind, () -> sort = kind));
        }
        if (listing != null && listing.liked) sorts.addView(chip(Tr.t("Most popular"), sort == POPULAR, () -> sort = POPULAR));
        sorts.addView(chip(Tr.t("Early access"), sort == EARLY, () -> {
            sort = EARLY;
            if (ModLibrary.earlyKey(activity) == null) askEarly();
        }));
        sorts.addView(chip(Tr.t("Fits my game"), fitsOnly, () -> fitsOnly = !fitsOnly));
    }

    private TextView chip(String label, boolean on, Runnable flip) {
        final TextView chip = Ui.chip(activity, label, on, true, v -> {
            flip.run();
            base.setVisibility(fitsOnly ? View.VISIBLE : View.GONE);
            showFilters();
            showList();
        });
        // As high as its letters need: a fixed height cut them off with the phone's big ones.
        chip.setMinHeight(dp(40));
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.rightMargin = dp(6);
        chip.setLayoutParams(params);
        return chip;
    }

    /** The order in each section; the sections themselves stay where they are. */
    private void askOrder() {
        hideKeyboard();
        final Sheet sheet = new Sheet(activity, Tr.t("Sort the mods"), null);
        final String[] names = {Tr.t("Newest first"), Tr.t("Most popular first"), Tr.t("By name")};
        for (int i = 0; i < names.length; ++i) {
            final int which = i;
            if (i == LIKED && (listing == null || !listing.liked)) continue;  // the server didn't say
            sheet.view(Ui.listRow(activity, (order == i ? "✓  " : "") + names[i], null, v -> {
                order = which;
                sheet.dismiss();
                showList();
            }));
        }
        sheet.action(Tr.t("Cancel"), null, false, false, null).show();
    }

    private void showList() { Ui.redraw(list, this::fillList); }

    /** Another page of the long section: its beginning comes to the top, for a gamepad with the focus on its first mod. */
    private void turnTo(int to) {
        page = to;
        showList();
        final View at = section, first = firstRow;
        if (at == null) return;
        list.post(() -> {  // laid out by now
            android.view.ViewParent up = at.getParent();
            while (up != null && !(up instanceof android.widget.ScrollView)) up = up.getParent();
            if (up == null) return;
            final android.graphics.Rect r = new android.graphics.Rect();
            at.getDrawingRect(r);
            final android.widget.ScrollView scroll = (android.widget.ScrollView) up;
            scroll.offsetDescendantRectToMyCoords(at, r);
            if (first != null && !list.isInTouchMode()) first.requestFocus();
            scroll.scrollTo(0, Math.max(0, r.top - dp(10)));
        });
    }

    private void fillList() {
        list.removeAllViews();
        ++drawn;
        section = firstRow = null;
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
        // What has an update, then the developer's mods and DLC, each under its heading; in one, as `order` says.
        shown.sort((a, b) -> {
            final int ua = update(a, installed) ? 0 : 1, ub = update(b, installed) ? 0 : 1;
            if (sort != POPULAR && ua != ub) return ua - ub;
            if (sort == POPULAR && a.points != b.points) return b.points - a.points;
            if (sort != POPULAR && group(a) != group(b)) return group(a) - group(b);
            if (sort != POPULAR && order == LIKED && a.points != b.points) return b.points - a.points;
            if (sort != POPULAR && order == NAME && a.name.compareToIgnoreCase(b.name) != 0) return a.name.compareToIgnoreCase(b.name);
            final int byDate = b.updated.compareTo(a.updated);
            return byDate != 0 ? byDate : a.name.compareToIgnoreCase(b.name);
        });
        final List<ModLibrary.Entry> soon = new ArrayList<>(), announced = new ArrayList<>();
        for (ModLibrary.Entry e : listing.soon) {
            boolean all = (sort == ALL || (sort == EARLY && e.early)) && !updatesOnly;
            for (String word : query.split("\\s+")) all &= e.haystack().contains(word);
            if (all) (e.announced ? announced : soon).add(e);
        }
        if (sort == EARLY) {
            final boolean member = ModLibrary.earlyKey(activity) != null;
            if (listing.earlyError != null) {
                list.addView(Ui.text(activity, listing.earlyError, 13, Ui.PENDING), Ui.matchWidth(dp(10)));
            } else if (shown.isEmpty() && !(member && !soon.isEmpty())) {
                list.addView(Ui.text(activity, member ? Tr.t("No early access mods right now.")
                        : Tr.t("Early access mods are for members. Enter your code to see them."), 13, Ui.SECONDARY), Ui.matchWidth(dp(10)));
            }
            final TextView code = Ui.textButton(activity, member ? Tr.t("Change the code") : Tr.t("Enter the code"),
                    member ? Ui.PLAIN : Ui.PRIMARY, v -> askEarly());
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            at.topMargin = dp(10);
            list.addView(code, at);
        }
        // The long section goes in pages; what has an update and the project's own mods stay above it, on the first page.
        final List<ModLibrary.Entry> top = new ArrayList<>(), rest = new ArrayList<>();
        for (ModLibrary.Entry e : shown) {
            (sort != POPULAR && !updatesOnly && (update(e, installed) || sort == ALL && group(e) != COMMUNITY) ? top : rest).add(e);
        }
        final String asked = query + '|' + sort + '|' + order + '|' + fitsOnly + '|' + updatesOnly;
        if (!asked.equals(pagedFor)) page = 0;
        pagedFor = asked;
        page = Pages.within(page, rest.size());
        final int pages = Pages.count(rest.size()), from = Pages.first(page), end = Pages.end(page, rest.size());
        final String range = pages < 2 ? "" : String.format(Locale.ROOT, Tr.t("%1$d-%2$d of %3$d mods"), from + 1, end, rest.size());
        final List<ModLibrary.Entry> here = new ArrayList<>(page == 0 ? top : new ArrayList<>());
        here.addAll(rest.subList(from, end));
        // What can be installed now comes first; then early access and what is only announced, before the many of the community.
        final boolean waiting = !soon.isEmpty() || !announced.isEmpty();
        final boolean headings = sort == ALL && (waiting || (!shown.isEmpty()
                && (group(shown.get(0)) != COMMUNITY || update(shown.get(0), installed))));
        boolean told = !waiting || page > 0;
        int before = -1;
        if (page > 0) {
            section = heading((sort == ALL || sort == COMMUNITY ? Tr.t("Community") + "  ·  " : "") + range);
            before = group(here.get(0));
        }
        for (int i = 0; i < here.size(); ++i) {
            final ModLibrary.Entry e = here.get(i);
            final boolean begins = i == (page == 0 ? top.size() : 0);
            final int group = sort != POPULAR && update(e, installed) ? ALL : group(e);
            if (!told && group == COMMUNITY) {
                told = true;
                waiting(soon, announced, baseTag);
            }
            if (page == 0 && headings && group != before) {
                final View heading = heading(group == ALL ? Tr.t("Update available") : group == OFFICIAL ? Tr.t("Official") : group == DLC ? "DLC"
                        : Tr.t("Community") + (range.isEmpty() ? "" : "  ·  " + range));
                if (begins) section = heading;
            }
            before = group;
            final View row = row(e, baseTag, installed.get(e.id));
            list.addView(row);
            if (begins) firstRow = row;
            if (begins && section == null) section = row;
        }
        if (pages > 1) pager(pages, range);
        if (!told) waiting(soon, announced, baseTag);
        if (shown.isEmpty() && !waiting && sort != EARLY) {
            list.addView(Ui.text(activity, Tr.t("No mod matches."), 13, Ui.MUTED), Ui.matchWidth(dp(10)));
        }
    }

    /** Under the long section: where this page is, the pages by number, and one back and one on, each large enough for a thumb. */
    private void pager(int pages, String range) {
        final TextView where = Ui.text(activity, range, 12.5f, Ui.SECONDARY);
        where.setGravity(Gravity.CENTER);
        list.addView(where, Ui.matchWidth(dp(14)));
        final LinearLayout numbers = new LinearLayout(activity);
        numbers.setGravity(Gravity.CENTER);
        for (int p : Pages.choice(page, pages)) {
            final TextView number = p < 0 ? Ui.text(activity, "…", 15, Ui.MUTED)
                    : Ui.chip(activity, String.valueOf(p + 1), p == page, true, v -> turnTo(p));
            number.setGravity(Gravity.CENTER);
            number.setPadding(0, 0, 0, 0);
            number.setMinHeight(dp(46));
            if (p >= 0) number.setContentDescription(String.format(Locale.ROOT, Tr.t("Page %d of %d"), p + 1, pages));
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(p < 0 ? dp(24) : dp(50), LinearLayout.LayoutParams.WRAP_CONTENT);
            at.leftMargin = at.rightMargin = dp(3);
            numbers.addView(number, at);
        }
        list.addView(numbers, Ui.matchWidth(dp(8)));
        final LinearLayout steps = new LinearLayout(activity);
        steps.setBaselineAligned(false);
        for (int step = -1; step <= 1; step += 2) {
            final int to = page + step;
            final TextView button = Ui.textButton(activity, step < 0 ? "‹  " + Tr.t("Previous") : Tr.t("Next") + "  ›", Ui.PLAIN, v -> turnTo(to));
            final boolean there = to >= 0 && to < pages;
            button.setSingleLine(true);
            button.setPadding(dp(4), button.getPaddingTop(), dp(4), button.getPaddingBottom());  // the longest word with large letters
            button.setEnabled(there);
            button.setFocusable(there);
            button.setAlpha(there ? 1f : 0.4f);
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (step > 0) at.leftMargin = dp(8);
            steps.addView(button, at);
        }
        list.addView(steps, Ui.matchWidth(dp(8)));
    }

    /** What can't be installed yet: early access mods as rows, the announced ones as a strip of small cards. */
    private void waiting(List<ModLibrary.Entry> soon, List<ModLibrary.Entry> announced, String baseTag) {
        if (!soon.isEmpty() && sort != EARLY) heading(Tr.t("Early access"));
        for (ModLibrary.Entry e : soon) list.addView(row(e, baseTag, null));
        if (announced.isEmpty()) return;
        heading(Tr.t("Coming soon"));
        final LinearLayout strip = new LinearLayout(activity);
        for (ModLibrary.Entry e : announced) {
            final LinearLayout card = new LinearLayout(activity);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(8), dp(8), dp(8), dp(8));
            card.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL + 2));
            card.addView(pictureOf(e), new LinearLayout.LayoutParams(dp(144), dp(81)));
            final TextView name = Ui.text(activity, e.name, 13, Ui.TEXT);
            name.setTypeface(Ui.MEDIUM);
            name.setMaxLines(2);
            name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            final LinearLayout.LayoutParams nameAt = new LinearLayout.LayoutParams(dp(144), LinearLayout.LayoutParams.WRAP_CONTENT);
            nameAt.topMargin = dp(6);
            card.addView(name, nameAt);
            card.setOnClickListener(v -> {
                hideKeyboard();
                soon(e);
            });
            final LinearLayout.LayoutParams at = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.MATCH_PARENT);
            at.rightMargin = dp(8);
            strip.addView(card, at);
        }
        final android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(strip);
        list.addView(scroll, Ui.matchWidth(dp(8)));
    }

    private View heading(String text) {
        final TextView heading = Ui.text(activity, text, 13, Ui.SECONDARY);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        list.addView(heading, Ui.matchWidth(dp(14)));
        return heading;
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
        final Ui.FlowLayout line = new Ui.FlowLayout(activity, dp(5));
        if (e.official) badge(line, Tr.t("OFFICIAL"), 0xFFFFFFFF, Ui.ACCENT, 0);
        if (e.dlc) badge(line, "DLC", 0xFF1A1C23, Ui.PENDING, 0);
        if (e.early) badge(line, "EARLY ACCESS", 0xFF1A1C23, Ui.PENDING, 0);
        if (e.popular) badge(line, Tr.t("POPULAR"), Ui.SUCCESS, Ui.HOVER, Ui.BORDER_STRONG);
        if (!e.newCharacters.isEmpty()) badge(line, Tr.t("NEW CHARACTER"), Ui.TEXT, Ui.HOVER, Ui.BORDER_STRONG);
        if (e.price > 0) badge(line, ModLibrary.price(e), Ui.TEXT, Ui.HOVER, Ui.BORDER_STRONG);
        if (e.heavy > 0) badge(line, Tr.t("HEAVY MODEL"), Ui.PENDING, Ui.HOVER, Ui.BORDER_STRONG);
        return line;
    }

    private void badge(Ui.FlowLayout line, String label, int color, int fill, int border) {
        final TextView badge = Ui.text(activity, label, 10, color);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setSingleLine(true);
        badge.setPadding(dp(6), dp(1), dp(6), dp(1));
        badge.setBackground(Ui.box(activity, fill, border, 4));
        line.addView(badge);
    }

    private static boolean update(ModLibrary.Entry e, Map<String, Mods.Installed> installed) {
        final Mods.Installed have = installed.get(e.id);
        return have != null && ModPackage.compareVersions(e.version, have.version()) > 0;
    }

    private ImageView pictureOf(ModLibrary.Entry e) {
        final ImageView picture = new ImageView(activity);
        picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
        picture.setBackground(Ui.box(activity, Ui.FRAME, Ui.BORDER, Ui.RADIUS_CONTROL));
        picture.setClipToOutline(true);
        loadPicture(picture, e.preview, dp(192), drawn);
        return picture;
    }

    private View row(ModLibrary.Entry e, String baseTag, Mods.Installed have) {
        final LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(10), dp(12), dp(10));
        row.setBackground(Ui.touchBox(activity, Ui.RAISED, Ui.BORDER, Ui.RADIUS_CONTROL + 2));
        row.addView(pictureOf(e), new LinearLayout.LayoutParams(dp(96), dp(54)));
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
        if (!e.author.isEmpty()) by.append(Tr.t("by ")).append(e.author).append(e.creatorVerified ? " ✓" : "");  // the details say what the ✓ is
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
            final String newest = ModLibrary.newestLine(e);
            if (newest != null) text.addView(Ui.text(activity, newest, 11.5f, Ui.MUTED), Ui.matchWidth(dp(1)));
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
        description(sheet, e, new ArrayList<>());
        sheet.note(opens(e));
        if (e.announced) {
            sheet.paragraph(Tr.t("The file is still locked"));
            if (!e.note.isEmpty()) sheet.note(e.note);
        } else sheet.note(Tr.t("Members can install it earlier. From that day on it is free for everybody."));
        if (!e.announced && ModLibrary.earlyKey(activity) == null) sheet.action(Tr.t("Enter the code"), null, false, false, this::askEarly);
        sheet.action(Tr.t("Close"), null, false, false, null).show();
    }

    private void picture(Sheet sheet, String preview) {
        final ImageView image = new ImageView(activity);
        image.setAdjustViewBounds(true);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setMinimumHeight(dp(120));
        // On a phone held sideways the picture alone filled the screen.
        image.setMaxHeight(Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.42f));
        sheet.view(image);
        loadPicture(image, preview, dp(480));
    }

    /**
     * What it is, then what to know before playing it, in a frame of its own: players missed "can't be chosen in 決戦" among
     * the rest. The project's own characters have that in the lines after the first one; `more`: what else belongs there.
     */
    private void description(Sheet sheet, ModLibrary.Entry e, List<String> more) {
        final String[] lines = e.description.trim().split("\n+");
        final boolean own = e.official && !e.newCharacters.isEmpty() || e.announced && lines.length <= 4;
        if (!e.description.trim().isEmpty()) sheet.paragraph(own ? lines[0].trim() : e.description.trim());
        final List<String> know = new ArrayList<>();
        for (int i = 1; own && i < lines.length; ++i) if (!lines[i].trim().isEmpty()) know.add(lines[i].trim());
        know.addAll(more);
        if (know.isEmpty()) return;
        final LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.setBackground(Ui.box(activity, Ui.PENDING_BG, 0x66F5B942, Ui.RADIUS_CARD));
        final TextView head = Ui.text(activity, Tr.t("Good to know"), 13, Ui.PENDING);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(head);
        for (String line : know) box.addView(Ui.text(activity, "•  " + line, 13, Ui.TEXT), Ui.matchWidth(dp(3)));
        sheet.view(box);
    }

    private void details(ModLibrary.Entry e) {
        final Mods.Installed have = Mods.installed(e.id);
        final String baseTag = Mods.plan(settings).baseTag;
        final Sheet sheet = new Sheet(activity, e.name + " v" + e.version, e.author.isEmpty() ? null : byLine(e));
        if (e.preview != null) picture(sheet, e.preview);
        final View badges = badges(e);
        if (badges != null) sheet.view(badges);
        final boolean newer = have == null || ModPackage.compareVersions(e.version, have.version()) > 0;
        if (have != null) {
            String news = "";
            for (ModLibrary.Version v : e.versions) if (newer && v.version.equals(e.version)) news = v.notes;
            sheet.view(Ui.text(activity, newer ? String.format(Tr.t("Update available: v%s → v%s"), have.version(), e.version)
                    + (news.isEmpty() ? "" : ". " + news) : Tr.t("Installed") + " · v" + have.version(), 13, newer ? Ui.PENDING : Ui.SUCCESS));
        }
        final String misfit = ModLibrary.misfit(e, baseTag);
        final boolean tooNew = ModLibrary.tooNew(e);
        if (misfit != null) {
            sheet.warning(misfit, tooNew ? Tr.t("Update SB3Utage to install it.")
                    : Tr.t("It installs, but may not play with the patch in use."));
        }
        final String newest = ModLibrary.newestLine(e);
        if (newest != null) sheet.note(newest);
        final List<String> know = new ArrayList<>();
        if (!e.newCharacters.isEmpty()) know.add(Tr.t("On the character select, turn the page with R1 / L1 to find them."));
        if (!e.requires.isEmpty()) know.add(Tr.t("Needs: ") + String.join(", ", e.requires));
        if (!e.conflicts.isEmpty()) know.add(Tr.t("Not together with: ") + String.join(", ", e.conflicts));
        description(sheet, e, know);
        if (e.opens > 0) sheet.note(opens(e));
        if (e.heavy > 0) heavyWarning(sheet, e.heavy);
        if (e.price > 0) {
            sheet.note(Tr.t("Paid mod: the seller gives you a code, and later versions come with the same code. In co-op both phones need the mod."));
        }
        links(sheet, e);
        sheet.folded(Tr.t("Technical details"), technical(e));

        final boolean needsCode = e.price > 0 && ModLibrary.code(activity, e.id) == null;
        if (newer && !tooNew && needsCode) {
            sheet.action(Tr.t("Enter the code"), null, true, false, () -> askCode(e));
            if (e.buyUrl != null) {
                sheet.action(Tr.t("Buy") + " · " + ModLibrary.price(e), hostOf(e.buyUrl), false, false, () -> open(e.buyUrl));
            }
        } else if (newer && !tooNew) {
            sheet.action((have == null ? Tr.t("Install") : Tr.t("Update")) + (e.size > 0 ? " · " + mb(e.size) : ""), null, true, false, () -> {
                if (host.busy()) return;
                host.installFromLibrary(e.online());
            });
        }
        sheet.action(Tr.t("Close"), null, false, false, null).show();
    }

    /** Share, comments, like, donate: beside each other, the sheet stays open. */
    private void links(Sheet sheet, ModLibrary.Entry e) {
        final Ui.FlowLayout row = new Ui.FlowLayout(activity, dp(8));
        final String share = listing == null ? null : ModLibrary.shareUrl(listing.source, e);
        if (share != null) row.addView(link(Tr.t("Share"), () -> share(e, share)));
        // Comments and likes need the site's login: the mod's page there has them. (`liked`: the library's site is one that has.)
        if (share != null && listing.liked && !e.early) {
            row.addView(link(Tr.t("Comments"), () -> open(ModLibrary.siteUrl(listing.source, e, ModLinks.COMMENTS))));
            row.addView(link(Tr.t("Like it on the website") + (e.likes > 0 ? " (" + e.likes + ")" : ""),
                    () -> open(ModLibrary.siteUrl(listing.source, e, ""))));
        }
        if (e.donateUrl != null) row.addView(link(Tr.t("Donate to the creator"), () -> open(e.donateUrl)));
        if (row.getChildCount() > 0) sheet.view(row);
    }

    private TextView link(String label, Runnable run) {
        final TextView link = Ui.chip(activity, label, false, true, v -> run.run());
        link.setMinHeight(dp(40));
        return link;
    }

    /** What a mod's maker or a report needs: kinds, files, versions, the package. */
    private View technical(ModLibrary.Entry e) {
        final StringBuilder s = new StringBuilder();
        if (!e.characters.isEmpty()) s.append(Tr.t("Characters: ")).append(String.join(", ", e.characters)).append("\n");
        if (!e.tags.isEmpty()) s.append(Tr.t("Kind: ")).append(String.join(", ", kinds(e.tags))).append("\n");
        if (!e.appMin.isEmpty()) s.append(String.format(Tr.t("For SB3Utage %s and newer."), e.appMin)).append("\n");
        if (!e.license.isEmpty()) s.append(Tr.t("License: ")).append(e.license).append("\n");
        s.append(e.id).append(e.size > 0 ? " · " + mb(e.size) : "").append(e.updated.isEmpty() ? "" : " · " + e.updated)
                .append(e.sha256 != null && e.sha256.length() >= 8 ? " · sha256 " + e.sha256.substring(0, 8) : "");
        if (e.versions.size() > 1 || (e.versions.size() == 1 && !e.versions.get(0).notes.isEmpty())) {
            s.append("\n\n").append(Tr.t("Versions:"));
            for (ModLibrary.Version ver : e.versions) {
                s.append("\n• v").append(ver.version);
                if (!ver.date.isEmpty()) s.append(" · ").append(ver.date);
                if (!ver.notes.isEmpty()) s.append(" · ").append(ver.notes);
            }
        }
        if (!e.touches.isEmpty()) {
            s.append("\n\n").append(Tr.t("Changes:"));
            for (String t : e.touches) s.append("\n• ").append(t.replaceFirst("^rom/", ""));
        } else if (e.hasTextures) {
            s.append("\n\n").append(Tr.t("Changes no game file (textures only)."));
        }
        return Ui.text(activity, s.toString(), 12, Ui.SECONDARY);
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

    private void loadPicture(ImageView view, String url, int width) { loadPicture(view, url, width, -1); }

    /** `of`: the drawing of the list it belongs to (`drawn`), or -1: a picture of a window. */
    private void loadPicture(ImageView view, String url, int width, int of) {
        view.setTag(url);
        view.setImageDrawable(null);
        if (url == null) return;
        previews.execute(() -> {
            if (of >= 0 && of != drawn) return;  // another page shows by now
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
