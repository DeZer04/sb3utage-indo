package io.github.dezer04.sb3utage;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.res.Configuration;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The app's entry. On a tap of the icon it checks what must come first (file access, a required update,
 * What's New, the game file on the first start), then shows the first page: the game
 * (its file, how it is loaded, the patch in use) and the translation patches to choose and install
 * (HomePage), with Play. The game holds every other setting in its own menu. The player's ISO or RVZ is
 * chosen once, on the first start.
 *
 * The game asks for this screen again for what its own process cannot do: a new game file
 * (ACTION_DISC), an update check (ACTION_UPDATE), the patch list (ACTION_PATCHES), or a restart
 * (EXTRA_RESTART_GAME).
 */
public class LauncherActivity extends Activity {
    private static final int REQUEST_DISC = 1;
    /** Set by GameActivity.restartForSession: open the game again once its old process is gone. */
    static final String EXTRA_RESTART_GAME = "restartGame";
    /** Set by the game's menu: what to do here before going back to it (ACTION_*). */
    static final String EXTRA_ACTION = "action";
    /** Choose another game file: the running game is ended first. */
    static final String ACTION_DISC = "disc";
    /** Check for updates by hand; the game waits in the background. */
    static final String ACTION_UPDATE = "update";
    /** Replace the save with EXTRA_FILE (a backup), or undo the last import when there is none. */
    static final String ACTION_IMPORT_SAVE = "importSave";
    /** Settings > Save Data > Start New Save: the save is backed up and removed (SaveData.startOver). */
    static final String ACTION_NEW_SAVE = "newSave";
    /** Settings > Reset and Clear from inside the game: EXTRA_FILE holds the picks (DevTools.pack). */
    static final String ACTION_RESET = "reset";
    /** The first page's patch list: the running game is ended first. */
    static final String ACTION_PATCHES = "patches";
    /** The first page's mod list (the game's Mods tab): the running game is ended first. */
    static final String ACTION_MODS = "mods";
    /** A mod's share link (ModLinkActivity): the Library opens at EXTRA_MOD, its id. No game runs then. */
    static final String ACTION_MOD = "mod";
    static final String EXTRA_MOD = "modId";
    /** A shared touch skin opened from another app (SkinFileActivity): its file is the intent's data. */
    static final String ACTION_SKIN = "skin";
    static final String EXTRA_FILE = "file";
    /** The start screen's Co-op (Wi-Fi): the game opens its co-op window once it runs (GameActivity.openCoop). */
    static final String EXTRA_COOP = "coop";
    /** With EXTRA_COOP: the room chosen here, a wish (CoopRules), "" to choose in the game. */
    static final String EXTRA_COOP_ROOM = "coopRoom";
    /**
     * "1" when RecompLauncher opened the app (its Play, docs/ANDROID.md there): it installs and updates the APK
     * itself, so no update check runs, at start or by hand. The game passes it back on each trip here.
     */
    static final String EXTRA_RECOMPLAUNCHER = "RECOMPLAUNCHER";

    static boolean fromRecompLauncher(Intent intent) {
        return intent != null && "1".equals(intent.getStringExtra(EXTRA_RECOMPLAUNCHER));
    }

    /** The app's name wherever it is shown; never translated. */
    static final String APP = "SB3Utage";
    /** The project: its releases (the APKs) and, at each release's tag, their source (GPLv3). */
    static final String PROJECT_URL = "https://github.com/DeZer04/sb3utage-indo";
    static final String SAWERIA_URL = "https://saweria.co/deozz";
    /** Saweria's own orange, so the support button stands apart from the red Play button. */
    static final int SAWERIA_COLOR = 0xFFF2A31A;

    /** The support button: Saweria's orange with dark text, under Play and in the game's Credits. */
    static LinearLayout saweriaButton(Activity activity) {
        final LinearLayout button = Ui.button(activity, 0, "☕  " + Tr.t("Support the project on Saweria"), Ui.PLAIN,
                v -> {
                    try {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SAWERIA_URL)));
                    } catch (ActivityNotFoundException e) {
                        // No browser: the address, so the tap does not just do nothing (as LogShare.openTelegram).
                        Toast.makeText(activity, SAWERIA_URL, Toast.LENGTH_LONG).show();
                    }
                });
        button.setBackground(Ui.touchBox(activity, SAWERIA_COLOR, 0, Ui.RADIUS_CONTROL + 2));
        ((TextView) button.getChildAt(0)).setTextColor(0xFF1F1405);
        return button;
    }
    /** How long the start waits for the update check before opening the game anyway (no network). */
    private static final int UPDATE_WAIT_MS = 5000;

    private AppSettings settings;
    private boolean updating;
    /** An update waiting for the player to allow installs from this app. */
    private Updater.Release waitingUpdate;
    private static final String STATE_WAITING_UPDATE = "waiting_update";
    /** Gone to allow "All files access" for the file browser: open it on the way back. */
    private boolean waitingFileAccess;
    private static final String STATE_WAITING_FILE_ACCESS = "waiting_file_access";
    /** Gone to allow "All files access" before playing (the log goes to /sdcard): carry on on the way back. */
    private boolean waitingPlayAccess;
    private static final String STATE_WAITING_PLAY_ACCESS = "waiting_play_access";
    /** Opened by RecompLauncher (EXTRA_RECOMPLAUNCHER): no update check. */
    private boolean byRecompLauncher;
    private static final String STATE_RECOMPLAUNCHER = "recomplauncher";
    /** The required "All files access" sheet is on screen. */
    private Sheet accessSheet;

    // The steps before the game (next()).
    private boolean checked;     // the update check is done (or skipped)
    private boolean notesDone;   // What's New was shown, or had nothing new
    private boolean warned;      // the disc and GPU notices were given for this start
    private boolean dataChecked; // the app's data folder was found writable (AppFiles.dataDirUsable)
    private boolean launched;    // the game was opened: this screen is on its way out
    private boolean importing;   // a game file is being unpacked
    private FileCheckSheet fileCheck;  // Check Game Files, while it runs
    private boolean playChosen;  // Play was tapped on the first page
    private boolean directStart;  // the app icon with Start Game Directly on: Play is not waited for
    // Start Game Directly's patch update check: asked (beside the app's), answered (or the wait ran out), next() is
    // waiting for it, its offer was made; the answer: the patch in use with an update, or null.
    private boolean patchAsked, patchAnswered, patchAwaited, patchOffered;
    private PatchCatalog.Choice patchUpdate;
    private HomePage home;
    private MessageCenter messages;  // the admins' messages: the bell, their card on the Play page, their part of the More page
    private LinearLayout header, setup, updates, chips, driver, support;  // the Play page's pieces (playPage places them)
    private LinearLayout skipPatch;        // the patch step's other way: play without one
    private LinearLayout nav, more;        // the bar of the four places; the More page
    private android.widget.FrameLayout body;
    private static final int TAB_PLAY = 0, TAB_PATCH = 1, TAB_MODS = 2, TAB_MORE = 3, TAB_COUNT = 4;
    private int tab = -1;                  // -1: not chosen yet (Play)
    private boolean hadGame;               // at the last refresh: a game that just loaded goes back to Play
    private boolean patchStep;             // the game is there, no patch yet, never played: the patch is offered first
    private android.widget.FrameLayout root;
    private boolean landscapeLayout;
    /** What follows the update check: the next step at start, or back to the game. */
    private Runnable afterCheck;

    private int endedGame;  // the pid endGame just ended
    private TextView status;
    private LinearLayout primary;
    private LinearLayout coop;          // Co-op (Wi-Fi), under Play
    private boolean coopChosen;         // the game starts with its co-op window open ...
    private String coopRoom = "";       // ... and this room (CoopStart)
    private TextView primaryLabel;
    private android.widget.ImageView primaryIcon;
    private final Handler main = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Either way up as the phone is held (the manifest's fullUser; arrange lays the page out for
        // it); landscape when the game only passes through here (update check, save import), so the
        // screen does not turn. A restart comes through LauncherLandscape.
        final Intent start = getIntent();
        if (start != null && (ACTION_UPDATE.equals(start.getStringExtra(EXTRA_ACTION))
                || ACTION_IMPORT_SAVE.equals(start.getStringExtra(EXTRA_ACTION))
                || ACTION_NEW_SAVE.equals(start.getStringExtra(EXTRA_ACTION))
                || ACTION_RESET.equals(start.getStringExtra(EXTRA_ACTION)))) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        }
        CrashReport.installLauncherHandler(this);
        Mods.start(this, true);
        settings = new AppSettings(this);
        Tr.init(this);
        if (DeviceProfile.applyOnce(this, settings)) {
            Toast.makeText(this, Tr.t("This phone now uses the Low-End preset: steadier, a bit blurrier. "
                    + "Undo it in the game's menu: Performance > Preset."), Toast.LENGTH_LONG).show();
        }
        LauncherTimes.watch(this);
        setContentView(page());

        if (savedInstanceState != null) {
            // Android 11 ends this process when "Allow from this source" changes.
            waitingUpdate = Updater.Release.from(savedInstanceState.getBundle(STATE_WAITING_UPDATE));
            waitingFileAccess = savedInstanceState.getBoolean(STATE_WAITING_FILE_ACCESS, false);
            waitingPlayAccess = savedInstanceState.getBoolean(STATE_WAITING_PLAY_ACCESS, false);
            byRecompLauncher = savedInstanceState.getBoolean(STATE_RECOMPLAUNCHER, false);
        }
        if (!handleIntent(getIntent())) {
            // An ordinary start (the app icon), not one the game asked for: with Start Game Directly no wait for Play.
            directStart = savedInstanceState == null && settings.directStart();
            if (directStart && AppFiles.hasFileAccess(this)) askPatchUpdate();
            main.post(this::next);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    /** What the game asked for (restart, new game file, update check). False: an ordinary start. */
    private boolean handleIntent(Intent intent) {
        if (intent == null) return false;
        if (fromRecompLauncher(intent)) byRecompLauncher = true;
        if (intent.getBooleanExtra(EXTRA_RESTART_GAME, false)) {
            intent.removeExtra(EXTRA_RESTART_GAME);
            checked = notesDone = warned = true;
            launched = true;
            coopChosen = intent.getBooleanExtra(EXTRA_COOP, false);  // back to the room, with player 1's patch and mods
            intent.removeExtra(EXTRA_COOP);
            showState(Tr.t("Restarting the game…"));
            // The old game process ends as its activity finishes: open the new one once it is gone. A change of
            // mods made in its menu is merged first (ModsPage.prepare: progress, or nothing when it is ready).
            main.postDelayed(() -> {
                CoopFollow.beforeStart(this, coopChosen);
                ModsPage.prepare(this, new AppSettings(this), this::openGame);
            }, 700);
            return true;
        }
        final String action = intent.getStringExtra(EXTRA_ACTION);
        if (action == null) return false;
        intent.removeExtra(EXTRA_ACTION);
        if ((ACTION_MOD.equals(action) || ACTION_SKIN.equals(action)) && !AppFiles.hasFileAccess(this)) return false;  // not set up yet: the first steps come first
        checked = notesDone = true;
        launched = false;
        if (ACTION_PATCHES.equals(action) || ACTION_MODS.equals(action)) {
            endGame();  // it reads the patch's files
            playChosen = false;
            refresh();
            home.reload();
            if (nav != null) showTab(ACTION_MODS.equals(action) ? TAB_MODS : TAB_PATCH);
            if (ACTION_PATCHES.equals(action)) home.installForRoom();
            final String mod = intent.getStringExtra(EXTRA_MOD);  // a room needs it: the Library at that mod
            if (ACTION_MODS.equals(action) && mod != null) home.openLibrary(mod);
        } else if (ACTION_MOD.equals(action)) {
            playChosen = false;
            refresh();
            home.reload();
            showTab(TAB_MODS);
            home.openMod(intent.getStringExtra(EXTRA_MOD));
        } else if (ACTION_SKIN.equals(action)) {
            playChosen = false;
            refresh();
            home.reload();
            showTab(TAB_MORE);
            if (intent.getData() != null) TouchSkinSheet.received(this, intent.getData(), () -> { });
        } else if (ACTION_DISC.equals(action)) {
            warned = false;
            endGame();
            refresh();
            pickDisc();
        } else if (ACTION_IMPORT_SAVE.equals(action)) {
            // The game's process ends first, so it cannot write over the save being put in.
            warned = true;
            final String path = intent.getStringExtra(EXTRA_FILE);
            final Runnable done = () -> {
                launched = false;
                refresh();  // Play, under the outcome
            };
            launched = true;  // no button while it works
            refresh();
            if (path != null) SaveData.importFile(this, new File(path), this::endGame, done);
            else SaveData.undoLastImport(this, this::endGame, done);
        } else if (ACTION_NEW_SAVE.equals(action)) {
            // As an import: the game's process ends first, so it cannot write the save back.
            warned = true;
            final Runnable done = () -> {
                launched = false;
                refresh();  // Play, under the outcome
            };
            launched = true;  // no button while it works
            refresh();
            SaveData.startOver(this, this::endGame, done);
        } else if (ACTION_RESET.equals(action)) {
            // The game's process ends first: it holds these files open.
            warned = true;
            endGame();
            launched = true;  // no button while it works
            refresh();
            DevTools.runPacked(this, intent.getStringExtra(EXTRA_FILE), () -> {
                launched = false;
                refresh();  // Play
            });
        } else if (ACTION_UPDATE.equals(action)) {
            warned = true;
            refresh();
            afterCheck = this::launch;
            checkForUpdates(false);
        }
        return true;
    }

    /**
     * The next thing before the game: each step that has to wait (a sheet, the network, the file
     * browser) calls this again when it is done. Opens the game once nothing is left.
     */
    private void next() {
        if (launched || isFinishing()) return;
        refresh();
        if (requiredUpdate != null) {
            requireUpdate(requiredUpdate);
            return;
        }
        if (!AppFiles.hasFileAccess(this)) {
            if (accessSheet == null && !waitingPlayAccess) requireAccess();
            return;
        }
        if (!checked) {
            if (!updating) {
                afterCheck = () -> {
                    checked = true;
                    next();
                };
                checkForUpdates(true);
                // No answer in time (no network): play now, the next start checks again.
                main.postDelayed(() -> {
                    if (!checked && updating) finishCheck();
                }, UPDATE_WAIT_MS);
            }
            return;
        }
        if (!notesDone) {
            notesDone = true;
            if (ReleaseNotes.showIfNew(this, settings, this::next)) return;
        }
        if (importing || fileCheck != null) return;
        if (!dataChecked) {
            if (!AppFiles.dataDirUsable(this)) {
                warnDataFolderMissing();
                return;
            }
            dataChecked = true;
        }
        if (!AppFiles.gameReady(this)) {
            // The first start: the game file, once.
            pickDisc();
            return;
        }
        // Start Game Directly: Play is taken as tapped once the patch in use has been compared with the online list.
        if (!playChosen && directStart) {
            askPatchUpdate();
            if (!patchAnswered) {
                patchAwaited = true;
                showState(Tr.t("Checking for patch updates…"));
                return;
            }
            if (!patchOffered) {
                patchOffered = true;
                if (offerPatchUpdate()) return;
            }
            playChosen = true;
        }
        // The first page (the game and its patches) until the player taps Play.
        if (!playChosen) {
            refresh();
            home.reload();  // a game file just chosen
            return;
        }
        if (!warned) {
            warned = true;
            final Runnable play = () -> {
                if (!warnGameMode(this::launch)) launch();
            };
            if (!warnOldGpu(play)) play.run();
            return;
        }
        launch();
    }

    /** Into the game; this screen goes. */
    private void launch() {
        if (launched) return;
        launched = true;
        showState(Tr.t("Starting…"));
        // A game waiting in the background comes back as it is; a new one gets the ticked mods merged first.
        if (gameProcess() != 0) {
            openGame();
        } else {
            CoopFollow.beforeStart(this, coopChosen);
            ModsPage.prepare(this, new AppSettings(this), this::openGame);
        }
    }

    /** Player 1's patch is installed: the game with its co-op window, which goes back to their room (CoopFollow). */
    void playForRoom() {
        coopChosen = true;
        coopRoom = "";
        play();
    }

    private void openGame() {
        if (fileCheck != null) fileCheck.cancel();  // never beside the game
        // A game waiting in the background comes back; otherwise a new one starts.
        final Intent game = new Intent(this, GameActivity.class).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        if (byRecompLauncher) game.putExtra(EXTRA_RECOMPLAUNCHER, "1");  // the game hands it back on its trips here
        if (coopChosen) game.putExtra(EXTRA_COOP, true);  // Co-op (Wi-Fi): its window opens in the game
        if (coopChosen && !coopRoom.isEmpty()) game.putExtra(EXTRA_COOP_ROOM, coopRoom);
        coopChosen = false;
        coopRoom = "";
        startActivity(game);
        finish();
        overridePendingTransition(0, 0);
    }

    // --- the page: four places (Play, Patch, Mods, More) behind a bar at the foot, or a rail on the left ----------

    private View page() {
        // The header of the Play page: the game's disc, turning (DiscArt: from GameTDB once there is a game file, never
        // in the APK), whose the port is (a tap opens the Credits) and the launcher's language (the game's menu has it
        // too: Display > Language).
        header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(DiscArt.view(this, dp(52), AppFiles.hasGameData(this)), new LinearLayout.LayoutParams(dp(52), dp(52)));
        final LinearLayout names = new LinearLayout(this);
        names.setOrientation(LinearLayout.VERTICAL);
        final TextView title = Ui.display(this, "SB3Utage", 24, Ui.GOLD2);
        title.setIncludeFontPadding(false);
        // One line, smaller where the bell and a large font leave it little room.
        title.setMaxLines(1);
        title.setAutoSizeTextTypeUniformWithConfiguration(13, 24, 1, android.util.TypedValue.COMPLEX_UNIT_SP);
        names.addView(title, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Math.round(title.getPaint().getFontSpacing())));
        final TextView author = Ui.text(this, Tr.t("Android port & Indonesian translation by DeZer04"), 11.5f, Ui.SECONDARY);
        names.addView(author, matchWidth(dp(1)));
        names.addView(Ui.text(this, "v" + versionText(), 11, FAINT));
        names.setOnClickListener(v -> Credits.show(this));
        final LinearLayout.LayoutParams namesParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        namesParams.leftMargin = dp(12);
        namesParams.rightMargin = dp(10);
        header.addView(names, namesParams);
        if (messages == null) messages = new MessageCenter(this);
        messages.draw();
        detach(messages.bell());
        final LinearLayout.LayoutParams bellParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        bellParams.rightMargin = dp(4);
        header.addView(messages.bell(), bellParams);
        final int shown = Tr.resolve(settings.language());
        header.addView(segments(new String[] {"ID", "EN"}, shown == Tr.INDONESIAN ? 0 : 1,
                which -> changeLanguage(which == 0 ? Tr.INDONESIAN : Tr.ENGLISH)), new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // What to do now comes before the buttons that do it.
        status = text("", 13);
        status.setGravity(Gravity.START);
        setup = new LinearLayout(this);
        setup.setOrientation(LinearLayout.VERTICAL);
        setup.setBackground(Ui.box(this, Ui.CARD, Ui.BORDER, Ui.RADIUS_WINDOW));
        setup.setPadding(dp(16), dp(14), dp(16), dp(12));
        primary = Ui.button(this, R.drawable.ic_folder, Tr.t("Choose Game File"), Ui.PRIMARY, v -> onPrimary());
        primary.setBackground(Ui.plate(this, Ui.PRIMARY, true));
        primary.setMinimumHeight(dp(62));
        primary.setFocusedByDefault(true);  // a gamepad's first press lands on it
        primaryLabel = findLabel(primary);
        primaryLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19);
        primaryLabel.setTypeface(Typeface.DEFAULT_BOLD);
        primaryIcon = (android.widget.ImageView) primary.getChildAt(0);
        skipPatch = Ui.button(this, R.drawable.ic_play, Tr.t("Play in Japanese"), Ui.PLAIN, v -> play());
        // Co-op, under Play: the game starts as with Play and opens its co-op window (the lobby runs in the game,
        // which holds the save and the game files the two phones must share).
        coop = Ui.button(this, R.drawable.ic_coop, Tr.t("Co-op (Beta)"), Ui.PLAIN, v -> {
            if (!AppFiles.gameReady(this)) return;
            CoopStart.show(this, room -> {
                coopChosen = true;
                coopRoom = room;
                play();
            });
        });
        updates = new LinearLayout(this);
        updates.setOrientation(LinearLayout.VERTICAL);
        chips = new LinearLayout(this);
        driver = Ui.button(this, R.drawable.ic_graphics, Tr.t("Custom Driver"), Ui.PLAIN, v -> SettingsMenu.driverSheet(this));
        support = saweriaButton(this);  // on the first screen (the user, 2026-11-28)
        primary.setVisibility(View.GONE);
        skipPatch.setVisibility(View.GONE);
        coop.setVisibility(View.GONE);
        setup.setVisibility(View.GONE);

        home = new HomePage(this, settings, this::refresh);
        more = new LinearLayout(this);
        more.setOrientation(LinearLayout.VERTICAL);
        more.addView(helpCard(), matchWidth(0));
        detach(messages.settings());
        more.addView(messages.settings(), matchWidth(dp(12)));
        more.addView(home.gameView(), matchWidth(dp(12)));
        final LinearLayout buttons = moreCard(Tr.t("Touch Controls"));
        buttons.addView(Ui.listRow(this, Tr.t("Button Skin"), Tr.t("Choose, import or share pictures for the touch buttons."),
                v -> TouchSkinSheet.show(this, () -> { }, null)), matchWidth(dp(8)));
        more.addView(buttons, matchWidth(dp(12)));
        more.addView(aboutPage(), matchWidth(dp(12)));
        nav = new LinearLayout(this);
        body = new android.widget.FrameLayout(this);
        hadGame = AppFiles.hasGameData(this);
        if (tab < 0) tab = TAB_PLAY;

        root = new android.widget.FrameLayout(this);
        // A dark backdrop with a crimson glow from the top.
        root.setBackground(new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[] {0xFF2B0D11, Ui.BG, Ui.BG}));
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            final android.graphics.Insets bars = SystemBars.bars(insets, true);
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return SystemBars.consumed(insets);
        });
        arrange(getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);
        return root;
    }

    private static void detach(View v) {
        if (v.getParent() instanceof android.view.ViewGroup) ((android.view.ViewGroup) v.getParent()).removeView(v);
    }

    /**
     * Portrait: the open page over the bar. Landscape: the bar is a rail on the left, the page beside it. The same views
     * move between the two when the phone turns (the manifest keeps the activity), so a download or install shown on a
     * page carries on.
     */
    private void arrange(boolean landscape) {
        landscapeLayout = landscape;
        detach(nav);
        detach(body);
        root.removeAllViews();
        final LinearLayout frame = new LinearLayout(this);
        frame.setOrientation(landscape ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        nav.setOrientation(landscape ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        nav.setGravity(landscape ? Gravity.CENTER_VERTICAL : Gravity.NO_GRAVITY);
        nav.setPadding(dp(6), dp(5), dp(6), dp(5));
        nav.setBackgroundColor(0xF0141012);
        final LinearLayout.LayoutParams bodyParams = landscape
                ? new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                : new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        if (landscape) {
            frame.addView(nav, new LinearLayout.LayoutParams(dp(88), LinearLayout.LayoutParams.MATCH_PARENT));
            frame.addView(body, bodyParams);
        } else {
            frame.addView(body, bodyParams);
            final View lace = new View(this);
            lace.setBackground(new Shapes.Lace(this, 0xFF6B141A, 0xFF3D0D11, Ui.GOLD));
            frame.addView(lace, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(5)));
            frame.addView(nav, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        root.addView(frame, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        showTab(tab);
    }

    /** `views` under each other in a scroller of their own, `maxDp` wide at most and in the middle. */
    private View scrolled(int maxDp, View... views) {
        final android.widget.ScrollView scroll = scrolling();
        final LinearLayout column = new LinearLayout(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                final int side = Math.max(dp(16), (MeasureSpec.getSize(widthSpec) - dp(maxDp)) / 2);
                if (getPaddingLeft() != side) setPadding(side, dp(16), side, dp(20));
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        column.setOrientation(LinearLayout.VERTICAL);
        for (View v : views) {
            detach(v);
            column.addView(v, matchWidth(column.getChildCount() == 0 ? 0 : dp(12)));
        }
        scroll.addView(column, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    /** The Play page: one column, or in landscape what to do on the left and what is set up on the right. */
    private View playPage() {
        if (!landscapeLayout) return scrolled(520, header, status, messages.card(), setup, primary, skipPatch, coop, updates, chips, driver, support);
        final LinearLayout row = new LinearLayout(this);
        row.addView(scrolled(460, header, status, messages.card(), primary, skipPatch, coop),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        row.addView(scrolled(460, setup, updates, chips, driver, support),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        return row;
    }

    /** The steps before the first game, the one to do now marked; gone once the game is set up. */
    private void drawSetup(boolean ready, boolean patchStep) {
        setup.setVisibility(ready && !patchStep ? View.GONE : View.VISIBLE);
        setup.removeAllViews();
        if (ready && !patchStep) return;
        setup.addView(Ui.display(this, Tr.t("Set up the game"), 20, Ui.GOLD2));
        setup.addView(Ui.text(this, Tr.t("Only once. After this, just tap Play."), 12.5f, Ui.SECONDARY), matchWidth(dp(2)));
        final String[][] steps = {
                {Tr.t("Choose your game file"), Tr.t("Your own ISO, RVZ or WBFS of the Japanese game (S3HJ08).")},
                {Tr.t("Install a translation patch"), Tr.t("Skip it to play in Japanese.")},
                {Tr.t("Play"), ""}};
        final int now = ready ? 1 : 0;
        for (int i = 0; i < steps.length; ++i) {
            final LinearLayout row = new LinearLayout(this);
            row.setPadding(0, dp(12), 0, 0);
            final TextView number = Ui.text(this, i < now ? "✓" : String.valueOf(i + 1), 13,
                    i == now ? Ui.ON_PLATE : i < now ? Ui.SUCCESS : Ui.MUTED);
            number.setTypeface(Typeface.DEFAULT_BOLD);
            number.setGravity(Gravity.CENTER);
            number.setBackground(Ui.box(this, i == now ? 0xFF9E1B22 : 0, i == now ? Ui.GOLD2 : Ui.BORDER_STRONG, Ui.RADIUS_PILL));
            row.addView(number, new LinearLayout.LayoutParams(dp(28), dp(28)));
            final LinearLayout words = new LinearLayout(this);
            words.setOrientation(LinearLayout.VERTICAL);
            final TextView what = Ui.text(this, steps[i][0], 14.5f, i == now ? Ui.TEXT : Ui.SECONDARY);
            what.setTypeface(Typeface.DEFAULT_BOLD);
            words.addView(what);
            if (!steps[i][1].isEmpty()) words.addView(Ui.text(this, steps[i][1], 12.5f, i == now ? Ui.SECONDARY : Ui.MUTED));
            final LinearLayout.LayoutParams wordsParams = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            wordsParams.leftMargin = dp(12);
            wordsParams.topMargin = dp(3);
            row.addView(words, wordsParams);
            setup.addView(row, matchWidth(0));
        }
    }

    /** Game, Patch and Mods at a glance; a tap opens the place. */
    private void drawChips(boolean present, String problem) {
        chips.removeAllViews();
        final boolean ok = present && problem == null;
        chip(Tr.t("Game"), ok ? Tr.t("Ready") : present ? Tr.t("Needs a look") : Tr.t("Not chosen yet"), ok ? 1 : 0,
                () -> { if (present) showTab(TAB_MORE); else onPrimary(); });
        final String patch = home.patchName();
        chip(Tr.t("Patch"), home.patchUpdate() ? Tr.t("Update available") : patch != null ? patch : Tr.t("None"),
                home.patchUpdate() ? 0 : patch != null ? 1 : -1, () -> showTab(TAB_PATCH));
        final int on = home.modsOn();
        chip(Tr.t("Mods"), home.modUpdates() > 0 ? Tr.t("Update available") : on < 0 ? "…" : on == 0 ? Tr.t("None")
                : String.format(java.util.Locale.ROOT, Tr.t("%d on"), on), home.modUpdates() > 0 ? 0 : on > 0 ? 1 : -1,
                () -> showTab(TAB_MODS));
    }

    /** One chip: its name with a mark (1 a green check, 0 an amber exclamation mark, -1 none) over its value. */
    private void chip(String name, String value, int state, Runnable open) {
        final LinearLayout chip = new LinearLayout(this);
        chip.setOrientation(LinearLayout.VERTICAL);
        chip.setPadding(dp(11), dp(9), dp(9), dp(10));
        chip.setMinimumHeight(dp(56));
        chip.setBackground(Ui.touchBox(this, Ui.CARD, Ui.BORDER, Ui.RADIUS_CARD));
        final TextView head = Ui.text(this, (state == 1 ? "✓ " : state == 0 ? "! " : "") + name, 12,
                state == 1 ? Ui.SUCCESS : state == 0 ? Ui.PENDING : Ui.MUTED);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        chip.addView(head);
        final TextView text = Ui.text(this, value, 13, Ui.TEXT);
        text.setTypeface(Ui.MEDIUM);
        text.setMaxLines(2);
        text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        chip.addView(text, matchWidth(dp(2)));
        chip.setContentDescription(name + ": " + value);
        chip.setOnClickListener(v -> open.run());
        final boolean first = chips.getChildCount() == 0;
        final LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        if (!first) params.leftMargin = dp(8);
        chips.addView(chip, params);
    }

    // --- the bar and its pages ----------------------------------------------------------------------------

    /** A row of `labels` on one rounded bar, `active` in the accent; a tap on another runs `pick`. */
    private LinearLayout segments(String[] labels, int active, java.util.function.IntConsumer pick) {
        final LinearLayout bar = new LinearLayout(this);
        bar.setBackground(Ui.box(this, Ui.RAISED, Ui.BORDER, Ui.RADIUS_PILL));
        bar.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < labels.length; ++i) {
            final int index = i;
            final TextView item = Ui.text(this, labels[i], 13, i == active ? Color.WHITE : Ui.SECONDARY);
            item.setGravity(Gravity.CENTER);
            item.setSingleLine(true);
            item.setTypeface(i == active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            item.setPadding(dp(12), dp(6), dp(12), dp(6));
            item.setMinHeight(dp(32));
            item.setMinWidth(dp(48));  // each as wide as its own text needs: a shared width cut "EN" short
            if (i == active) item.setBackground(Ui.box(this, 0xFF9E1B22, 0, Ui.RADIUS_PILL));
            else item.setBackground(Ui.touchBox(this, 0, 0, Ui.RADIUS_PILL));
            item.setOnClickListener(v -> {
                if (index != active) pick.accept(index);
            });
            bar.addView(item, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        return bar;
    }

    private void drawNav() {
        nav.removeAllViews();
        final String[] names = {Tr.t("Play"), Tr.t("Patch"), Tr.t("Mods"), Tr.t("More")};
        final int[] icons = {R.drawable.ic_play, R.drawable.ic_patch, R.drawable.ic_mods, R.drawable.ic_more};
        for (int i = 0; i < names.length; ++i) {
            final int which = i;
            final boolean open = i == tab;
            final LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setMinimumHeight(dp(52));
            item.setBackground(Ui.touchBox(this, open ? 0x479E1B22 : 0, 0, Ui.RADIUS_CONTROL));
            item.addView(Ui.icon(this, icons[i], open ? Ui.GOLD2 : Ui.SECONDARY, 21));
            final TextView name = Ui.text(this, names[i], 12, open ? Ui.GOLD2 : Ui.SECONDARY);
            name.setSingleLine(true);
            name.setTypeface(open ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            final LinearLayout.LayoutParams nameParams = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            nameParams.topMargin = dp(2);
            item.addView(name, nameParams);
            item.setSelected(open);
            item.setOnClickListener(v -> {
                if (which == tab) return;
                final boolean focused = v.isFocused();  // a gamepad: the bar is drawn anew, keep its place on it
                showTab(which);
                if (focused) nav.getChildAt(which).requestFocus();
            });
            final LinearLayout.LayoutParams params = landscapeLayout ? matchWidth(i == 0 ? 0 : dp(8))
                    : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            nav.addView(item, params);
        }
    }

    /** Opens `which` (TAB_PLAY, TAB_PATCH, TAB_MODS, TAB_MORE): the bar marks it and its page fills the rest. */
    private void showTab(int which) {
        tab = which;
        LauncherTimes.page(which);
        drawNav();
        body.removeAllViews();
        final View page = which == TAB_PLAY ? playPage() : which == TAB_PATCH
                ? scrolled(640, Ui.display(this, Tr.t("Patch"), 24, Ui.GOLD2), home.patchView()) : which == TAB_MODS
                ? scrolled(640, Ui.display(this, Tr.t("Mods"), 24, Ui.GOLD2), home.modsView())
                : scrolled(640, Ui.display(this, Tr.t("More"), 24, Ui.GOLD2), more);
        body.addView(page, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        refresh();
    }

    /** Back goes to the Play page first. */
    @Override
    public void onBackPressed() {
        if (nav != null && tab != TAB_PLAY) showTab(TAB_PLAY);
        else super.onBackPressed();
    }

    /** A gamepad: L1 and R1 change the page, Start plays. A, B and the D-pad are Android's own (press, back, move). */
    @Override
    public boolean dispatchKeyEvent(android.view.KeyEvent event) {
        final int raw = event.getKeyCode();  // Page Up and Page Down of a keyboard change the page as well
        final int code = raw == android.view.KeyEvent.KEYCODE_PAGE_UP ? android.view.KeyEvent.KEYCODE_BUTTON_L1
                : raw == android.view.KeyEvent.KEYCODE_PAGE_DOWN ? android.view.KeyEvent.KEYCODE_BUTTON_R1
                : GamepadButtons.standardKey(raw);
        final boolean step = code == android.view.KeyEvent.KEYCODE_BUTTON_L1 || code == android.view.KeyEvent.KEYCODE_BUTTON_R1;
        if (nav == null || !step && code != android.view.KeyEvent.KEYCODE_BUTTON_START) {
            if (super.dispatchKeyEvent(event)) return true;
            final android.view.KeyEvent key = GamepadButtons.menuKey(event);
            return key != null && super.dispatchKeyEvent(key);
        }
        if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
            if (step) {
                showTab((tab + (code == android.view.KeyEvent.KEYCODE_BUTTON_R1 ? 1 : TAB_COUNT - 1)) % TAB_COUNT);
                nav.getChildAt(tab).requestFocusFromTouch();
            } else {
                showTab(TAB_PLAY);
                if (primary.getVisibility() == View.VISIBLE) onPrimary();
            }
        }
        return true;
    }

    /** The More page: help first (a game that closes at every start never reaches the game's own menu), the game file, the app. */
    private View helpCard() {
        final LinearLayout card = moreCard(Tr.t("Help"));
        final LinearLayout report = Ui.listRow(this, Tr.t("Report a Problem"), ReportSheet.about(this), v -> ReportSheet.open(this, null, null));
        final TextView about = (TextView) ((LinearLayout) report.getChildAt(0)).getChildAt(1);
        // One that waits is told here, and no longer once it is sent: looked at whenever a sheet over the page has closed.
        report.getViewTreeObserver().addOnWindowFocusChangeListener(focus -> { if (focus) about.setText(ReportSheet.about(this)); });
        card.addView(report, matchWidth(dp(8)));
        card.addView(Ui.listRow(this, Tr.t("Send Log to Telegram"), Tr.t("The game closed, froze or shows an error: what it noted "
                + "goes to the developer."), v -> LogShare.askTelegram(this)), matchWidth(dp(8)));
        card.addView(Ui.listRow(this, Tr.t("Share Log"), Tr.t("Pick when you played, then send it with Discord or any other app."),
                v -> {
                    if (AppFiles.hasFileAccess(this)) LogShare.show(this);
                    else requireAccess();
                }), matchWidth(dp(8)));
        card.addView(Ui.listRow(this, Tr.t("Support on Telegram"), "t.me/deoexp", v -> LogShare.openTelegram(this)), matchWidth(dp(8)));
        card.addView(Ui.listRow(this, Tr.t("Reset and Clear"), Tr.t("When the game doesn't start or the picture is broken."),
                v -> DevTools.showReset(this, gameProcess() != 0, this::refresh)), matchWidth(dp(8)));
        return card;
    }

    private LinearLayout moreCard(String title) {
        final LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.box(this, Ui.CARD, Ui.BORDER, Ui.RADIUS_WINDOW));
        card.setPadding(dp(16), dp(14), dp(16), dp(16));
        card.addView(Ui.caption(this, title));
        return card;
    }

    /**
     * About > Testing Options: env.txt in the SB3Utage folder (DevTools: paste the developer's code, one card an
     * option, the plain editor), read when the game starts and off again by itself after DevTools.RUNS starts.
     */
    private LinearLayout testingButton() {
        final int on = AppFiles.hasFileAccess(this) ? DevTools.activeEnvCount() : 0;
        final LinearLayout[] button = new LinearLayout[1];
        button[0] = Ui.listRow(this, Tr.t("Testing Options")
                + (on > 0 ? "  ·  " + String.format(java.util.Locale.ROOT, Tr.t("%d on"), on) : ""),
                Tr.t("env.txt, for a code the developer gave you."), v -> {
            if (!AppFiles.hasFileAccess(this)) {
                new Sheet(this, Tr.t("Testing Options"), Tr.t("Needs \"All files access\" for this app: env.txt "
                        + "is in the SB3Utage folder."))
                        .action(Tr.t("OK"), null, true, false, null).show();
                return;
            }
            DevTools.showOptions(this, () -> {
                // The count on the button follows what was saved or removed.
                final android.view.ViewGroup parent = (android.view.ViewGroup) button[0].getParent();
                if (parent == null) return;
                final int at = parent.indexOfChild(button[0]);
                parent.removeView(button[0]);
                parent.addView(testingButton(), at, matchWidth(dp(8)));
            });
        });
        return button[0];
    }

    /** The app: what each version brought, who made it, the source. */
    private View aboutPage() {
        final LinearLayout page = moreCard(Tr.t("About"));
        page.addView(Ui.listRow(this, Tr.t("What's New"), APP + " " + versionText(), v -> ReleaseNotes.showAll(this)),
                matchWidth(dp(8)));
        page.addView(testingButton(), matchWidth(dp(8)));
        page.addView(Ui.listRow(this, Tr.t("Project Page"), PROJECT_URL.replace("https://", "") + "  ·  GPLv3", v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PROJECT_URL)));
            } catch (ActivityNotFoundException e) {
                Toast.makeText(this, PROJECT_URL, Toast.LENGTH_LONG).show();  // no browser
            }
        }), matchWidth(dp(8)));
        page.addView(credit(Tr.t("Android port & Indonesian translation"), Credits.AUTHOR), matchWidth(dp(16)));
        page.addView(credit(Tr.t("Full Indo + Sin-Nohara Textures"), "Sin-Nohara · " + Credits.AUTHOR), matchWidth(dp(10)));
        page.addView(credit(Tr.t("Menu and touch button design"), "hikki@datfooldive"), matchWidth(dp(10)));
        page.addView(Ui.button(this, 0, Tr.t("Full Credits"), Ui.PLAIN, v -> Credits.show(this)), matchWidth(dp(14)));
        return page;
    }

    /** One part of the credits: what (small) and who (bold). */
    private View credit(String what, String who) {
        final LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.addView(Ui.text(this, what, 12, FAINT));
        final TextView name = Ui.text(this, who, 16, Ui.TEXT);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        row.addView(name);
        return row;
    }

    private android.widget.ScrollView scrolling() {
        final android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        return scroll;
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        final boolean landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (root != null && landscape != landscapeLayout) arrange(landscape);
    }

    /** The page again in `language`; not while a game file loads, an update or a patch runs. */
    @Override
    protected void onDestroy() {
        if (home != null) home.stopWatchingNetwork();
        if (fileCheck != null) fileCheck.cancel();
        super.onDestroy();
    }

    private void changeLanguage(int language) {
        if (importing || fileCheck != null || updating || launched || home.busy() || Tr.resolve(settings.language()) == language) return;
        settings.setLanguage(language);
        Tr.init(this);
        home.stopWatchingNetwork();  // the page is made again, with a HomePage of its own
        setContentView(page());
        refresh();
        home.reload();
    }

    private static TextView findLabel(LinearLayout button) {
        for (int i = button.getChildCount() - 1; i >= 0; --i) {
            if (button.getChildAt(i) instanceof TextView) return (TextView) button.getChildAt(i);
        }
        return null;
    }

    /** The button under the state line: choose the game file, or play once one is there. */
    private void onPrimary() {
        if (importing || fileCheck != null || home.busy()) return;
        if (!AppFiles.gameReady(this)) pickDisc();
        else if (patchStep) showTab(TAB_PATCH);
        else play();
    }

    private void play() {
        if (importing || fileCheck != null || home.busy() || !AppFiles.gameReady(this)) return;
        settings.setSetupDone();
        playChosen = true;
        launched = false;
        next();
    }

    private void showState(String text) {
        if (status != null) status.setText(text);
    }

    private void refresh() {
        if (status == null) return;
        final boolean present = AppFiles.hasGameData(this);
        final String problem = present ? AppFiles.gameProblem(this) : null;
        final boolean ready = present && problem == null;
        if (importing) {
            showState(Tr.t("Loading your game…"));
        } else if (!present) {
            showState("");  // the setup steps say it
        } else if (problem != null) {
            showState(Tr.t("The game can't be played. ") + problem);
        } else if (updating) {
            showState(Tr.t("Checking for updates…"));
        } else {
            showState(Tr.t("Ready to play"));
        }
        if (ready && home.patchName() != null) settings.setSetupDone();
        patchStep = ready && !settings.setupDone() && home.listed() && home.patchName() == null;
        if (patchStep && !importing && !updating) showState("");  // the setup steps say what is next
        status.setVisibility(status.length() == 0 ? View.GONE : View.VISIBLE);
        status.setTextColor(problem != null ? Ui.WARNING : ready && !importing && !updating ? Ui.SUCCESS : MUTED);
        // Hidden while something runs: the game file loads, an update, a patch installs, the game starts.
        final boolean act = !importing && fileCheck == null && !updating && !launched && (home == null || !home.busy());
        primary.setVisibility(act ? View.VISIBLE : View.GONE);
        skipPatch.setVisibility(act && patchStep ? View.VISIBLE : View.GONE);
        coop.setVisibility(act && ready && !patchStep ? View.VISIBLE : View.GONE);
        primaryLabel.setText(!ready ? Tr.t("Choose Game File") : patchStep ? Tr.t("Choose a Patch") : Tr.t("Play"));
        primaryIcon.setImageResource(!ready ? R.drawable.ic_folder : patchStep ? R.drawable.ic_patch : R.drawable.ic_play);
        drawSetup(ready, patchStep);
        drawChips(present, problem);
        // What has a newer version, installed from here: before, only somebody who knew the Library found it.
        updates.removeAllViews();
        final View newer = act && ready && !patchStep ? home.updatesCard(2, () -> showTab(TAB_MODS)) : null;
        if (newer != null) updates.addView(newer, matchWidth(0));
        updates.setVisibility(newer != null ? View.VISIBLE : View.GONE);
        // The game file just loaded, chosen on the More page: back to Play, which has the next step.
        final boolean loaded = present && !hadGame;
        hadGame = present;
        if (loaded && tab == TAB_MORE) showTab(TAB_PLAY);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (waitingUpdate != null) {
            outState.putBundle(STATE_WAITING_UPDATE, waitingUpdate.toBundle());
        }
        outState.putBoolean(STATE_WAITING_FILE_ACCESS, waitingFileAccess);
        outState.putBoolean(STATE_WAITING_PLAY_ACCESS, waitingPlayAccess);
        outState.putBoolean(STATE_RECOMPLAUNCHER, byRecompLauncher);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (fileCheck != null) fileCheck.pause(false);
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (fileCheck != null) fileCheck.pause(true);  // no reading, and no heat, behind another app
        LauncherTimes.save(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // A .patch downloaded meanwhile, or a patch changed in the game's menu.
        if (home != null && !home.busy()) home.reload();
        // Here and not in onCreate: "All files access" may have been granted while away.
        AppFiles.hideFromGallery(this);
        DevTools.checkExpired(this);
        // The game couldn't read its files: which one and what to do, in place of "closed unexpectedly".
        final DamagedFile.Damage damage = DamagedFile.take(this);
        // The game died (maybe before its own log opened): say why and where the report is.
        final String crash = CrashReport.checkLastGameExit(this);
        // The phone's graphics driver runs neither Vulkan nor OpenGL ES: the game closed without a word.
        final boolean noGpu = GpuDrivers.takeNoGpu(this);
        if (damage != null) {
            directStart = false;
            final Sheet sheet = LogShare.errorSheet(this, Tr.t("A game file is damaged"), DamagedFile.body(damage),
                    DamagedFile.detail(damage), null);
            if (damage.source == DamagedFile.Source.PATCH) {
                sheet.action(Tr.t("Manage Patches"), null, false, false, () -> showTab(TAB_PATCH));
            } else if (damage.source == DamagedFile.Source.MODS) {
                sheet.action(Tr.t("Manage Mods"), null, false, false, () -> showTab(TAB_MODS));
            } else {
                sheet.action(Tr.t("Choose Game File"), null, false, false, this::pickDisc);
                sheet.action(Tr.t("Check Game Files"), null, false, false, this::checkFiles);
            }
            sheet.show();
        } else if (noGpu) {
            directStart = false;
            LogShare.errorSheet(this, Tr.t("The game can't start on this phone"),
                    Tr.t("This phone's graphics driver can't run the game. Vulkan and OpenGL ES were both tried and "
                            + "both failed. If there is a system update for this phone, install it and try again."),
                    null, null).show();
        } else if (crash != null) {
            // Start Game Directly waits this once: straight back in, a game that closes at every start never lets
            // the player read this or reach Reset and Clear (About).
            directStart = false;
            final Sheet sheet = LogShare.errorSheet(this, Tr.t("The game closed unexpectedly"), CrashReport.explain(crash), crash, null, "closed");
            if (CrashReport.lastCrashInGpuDriver()) {
                sheet.action(Tr.t("Clear shader cache"), Tr.t("The game closed inside the phone's graphics driver, "
                        + "often because of a damaged shader cache. Clearing it is safe: the first battles stutter a "
                        + "little while it is built again."), false, false, () -> DevTools.clearShaderCacheNow(this));
            }
            sheet.show();
        }
        // A custom GPU driver that failed or crashed the last start is switched back to the system one.
        if (gameProcess() == 0) {
            final String driver = GpuDrivers.checkLastStart(this, new AppSettings(this));
            if (driver != null) Toast.makeText(this, driver, Toast.LENGTH_LONG).show();
            final String lost = GpuDrivers.checkGpuLost(this, new AppSettings(this));
            if (lost != null) Toast.makeText(this, lost, Toast.LENGTH_LONG).show();
            final String oom = GpuDrivers.checkGpuOom(this, new AppSettings(this));
            if (oom != null) Toast.makeText(this, oom, Toast.LENGTH_LONG).show();
        }
        // Back from "Allow from this source": carry on with the update that was waiting for it.
        if (waitingUpdate != null && Updater.canInstall(this)) {
            final Updater.Release release = waitingUpdate;
            waitingUpdate = null;
            startUpdate(release);
        }
        // Back from "All files access".
        if (waitingFileAccess) {
            waitingFileAccess = false;
            if (AppFiles.hasFileAccess(this)) {
                browseDisc();
            }
        }
        if (waitingPlayAccess) {
            waitingPlayAccess = false;
            next();
        }
    }

    // --- the game's process ------------------------------------------------------------------------

    /** The pid of the game's process (":game") while it runs, else 0. */
    private int gameProcess() {
        final ActivityManager am = getSystemService(ActivityManager.class);
        final java.util.List<ActivityManager.RunningAppProcessInfo> all =
                am == null ? null : am.getRunningAppProcesses();
        if (all != null) {
            final String name = getPackageName() + ":game";
            for (ActivityManager.RunningAppProcessInfo info : all) {
                // One just ended still lists for a moment: it is no longer a game to Continue.
                if (!name.equals(info.processName) || info.pid == endedGame) continue;
                if (gameTaskAlive(am)) return info.pid;
                // Swiped from the recent apps: the task is gone, but some systems (MIUI) leave the
                // process behind with no game in it. Its runtime has already started once, so it must
                // not be reused; end it and start fresh.
                CrashReport.endedOnPurpose(this, info.pid);
                android.os.Process.killProcess(info.pid);
                endedGame = info.pid;
                return 0;
            }
        }
        return 0;
    }

    /** The game runs or waits in the background: asked by the activities other apps open (a link, a file). */
    static boolean gameRuns(Activity activity) {
        final ActivityManager am = activity.getSystemService(ActivityManager.class);
        if (am == null || am.getRunningAppProcesses() == null) return false;
        for (ActivityManager.RunningAppProcessInfo info : am.getRunningAppProcesses()) {
            if ((activity.getPackageName() + ":game").equals(info.processName)) return gameTaskAlive(am);
        }
        return false;
    }

    /** A task of this app still holds the game (paused behind this screen, or in a task of its own). */
    static boolean gameTaskAlive(ActivityManager am) {
        final String game = GameActivity.class.getName();
        for (ActivityManager.AppTask task : am.getAppTasks()) {
            try {
                final ActivityManager.RecentTaskInfo info = task.getTaskInfo();
                if (info == null) continue;
                if (info.numActivities > 1
                        || (info.baseActivity != null && game.equals(info.baseActivity.getClassName()))
                        || (info.topActivity != null && game.equals(info.topActivity.getClassName()))) {
                    return true;
                }
            } catch (IllegalArgumentException gone) {
                // The task ended while we looked.
            }
        }
        return false;
    }

    /** Ends a game still running in the background, so the next start is a fresh one. */
    void endGame() {
        final int pid = gameProcess();
        if (pid != 0) {
            GpuDrivers.endedOnPurpose(this);
            CrashReport.endedOnPurpose(this, pid);
            android.os.Process.killProcess(pid);
            endedGame = pid;
        }
    }

    // --- notices before playing --------------------------------------------------------------------

    /**
     * Adreno 5xx on Android 10 (DeviceProfile.oldAdreno5): not supported, said once, with Play Anyway
     * running `play` on OpenGL ES. True when the notice is showing.
     */
    private boolean warnOldGpu(Runnable play) {
        final String gpu = settings.gpuName();
        if (!DeviceProfile.oldAdreno5(gpu)) return false;
        final SharedPreferences prefs = getSharedPreferences("gpu_check", MODE_PRIVATE);
        if (gpu.equals(prefs.getString("warned", null))) return false;
        prefs.edit().putString("warned", gpu).apply();
        new Sheet(this, Tr.t("This GPU isn't supported"),
                gpu + Tr.t(" on Android 10 has a Vulkan driver that stops the game on its first screens. "
                        + "The game tries OpenGL ES instead, which may be slower or still close."))
                .action(Tr.t("Play Anyway"), null, true, false, play)
                .action(Tr.t("Cancel"), null, false, false, this::refresh)
                .onCancel(this::refresh)
                .show();
        return true;
    }

    /**
     * The app's data folder (settings, saves, caches) is gone and Android did not make it again: the
     * game would stop at once at its NAND (AppFiles.dataDirUsable). Said instead of starting it.
     */
    private void warnDataFolderMissing() {
        new Sheet(this, Tr.t("The app's data folder is missing"),
                Tr.t("Android/data/io.github.dezer04.sb3utage, where the settings, saves and caches live, is gone "
                        + "and Android did not make it again. A cleaner app (Phone Master, for example) or a file "
                        + "manager may have deleted it. Restart the phone and try again. If it is still missing, "
                        + "clear this app's storage in Android's settings (Apps > SB3Utage > Storage) or "
                        + "reinstall it; a save backed up in SB3Utage/Saves can be imported afterwards. Keep "
                        + "this app out of cleaner apps."))
                .action(Tr.t("Try Again"), null, true, false, this::next)
                .action(Tr.t("Close"), null, false, false, this::finish)
                .onCancel(this::finish)
                .show();
    }

    /**
     * Android's Performance game mode for this game (Game Turbo, a game booster, the game dashboard):
     * said at every start while it is on, and the mode stays the player's. On a Redmi Note 10 Pro
     * (Snapdragon 732G, 1.0.6-dev8) the game drew about 50 fps in it where 1.0.5 drew 59 in the same
     * scene, with the game thread's CPU in the red: the system held the clocks lower. True when the
     * notice is showing.
     */
    private boolean warnGameMode(Runnable play) {
        if (android.os.Build.VERSION.SDK_INT < 31) return false;
        final android.app.GameManager games = getSystemService(android.app.GameManager.class);
        if (games == null || games.getGameMode() != android.app.GameManager.GAME_MODE_PERFORMANCE) return false;
        new Sheet(this, Tr.t("Performance mode is on"),
                Tr.t("Android's Performance mode (Game Turbo, a game booster) is on for this game. On some "
                        + "phones it makes the game slower instead: the CPU in the game's overlay stays red and "
                        + "the frame rate drops. If that happens, set this game to Standard or Balanced there."))
                .action(Tr.t("Play"), null, true, false, play)
                .onCancel(this::refresh)
                .show();
        return true;
    }

    /**
     * Asks for "All files access" and cannot be dismissed: the log, saves and textures live in
     * /sdcard/SB3Utage. The start carries on once it is given.
     */
    private void requireAccess() {
        if (accessSheet != null) accessSheet.dismiss();
        final Sheet sheet = new Sheet(this, Tr.t("Allow file access first"), Tr.t("To open your game file, and to keep patches, "
                + "mods and save backups in the SB3Utage folder."))
                .step("1", Tr.t("Open Settings"), AppFiles.fileAccessStep())
                .step("2", Tr.t("Come back"), Tr.t("The next step opens by itself."))
                .cancelable(false);
        accessSheet = sheet;
        sheet.action(Tr.t("Open Settings"), null, true, false, () -> {
                    accessSheet = null;
                    waitingPlayAccess = true;
                    if (android.os.Build.VERSION.SDK_INT < 30) {
                        AppFiles.requestLegacyFileAccess(this);
                        return;
                    }
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (ActivityNotFoundException e) {
                        waitingPlayAccess = false;
                        try {
                            startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                        } catch (ActivityNotFoundException ignored) {
                            Toast.makeText(this, Tr.t("Open Settings > Apps > special access > All files access"),
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                });
        sheet.show();
    }

    /** Legacy storage permission (Android 10): carry on once answered. */
    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (waitingPlayAccess) {
            waitingPlayAccess = false;
            next();
        } else if (waitingFileAccess && AppFiles.hasFileAccess(this)) {
            waitingFileAccess = false;
            browseDisc();
        }
    }

    /** A short message in the Sheet look, with one button; `then` runs when it goes (may be null). */
    private void message(String title, String body, Runnable then) {
        final Sheet sheet = new Sheet(this, title, body).action(Tr.t("OK"), null, true, false, null);
        if (then != null) sheet.onDismiss(then);
        sheet.show();
    }

    /** A determinate progress bar in the accent colour. */
    private ProgressBar progressBar() {
        final ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.GRAB));  // ImGui: the grab's blue on a frame
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(Ui.FRAME));
        bar.setIndeterminateTintList(ColorStateList.valueOf(Ui.GRAB));
        bar.setMax(1000);
        return bar;
    }

    /** A progress bar and a line under it, for a Sheet. */
    private LinearLayout progressBox(ProgressBar bar, TextView label) {
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(bar, matchWidth(dp(4)));
        label.setGravity(Gravity.START);
        label.setTextColor(MUTED);
        box.addView(label, matchWidth(dp(6)));
        return box;
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) SystemBars.show(getWindow());
    }

    // --- updates -------------------------------------------------------------------------------

    /** Runs what follows the update check, once. */
    private void finishCheck() {
        final Runnable after = afterCheck;
        afterCheck = null;
        updating = false;
        refresh();
        if (after != null) after.run();
    }

    /** The latest GitHub release: installs it when newer. `automatic`: at app start, quiet unless there is news. */
    private void checkForUpdates(boolean automatic) {
        if (!BuildConfig.ONLINE_UPDATES) {
            if (!automatic) {
                message(Tr.t("Updates are sent by hand for now"),
                        Tr.t("New versions come straight from the developer. Install the new APK over this one; "
                                + "your settings and saves stay."), this::finishCheck);
            } else {
                finishCheck();
            }
            return;
        }
        // Opened by RecompLauncher: it installs every new release itself, so nothing is looked for here.
        if (byRecompLauncher) {
            if (!automatic) {
                message(Tr.t("Updated by RecompLauncher"),
                        Tr.t("RecompLauncher installs each new version of the app itself. Update it there; "
                                + "your settings and saves stay."), this::finishCheck);
            } else {
                finishCheck();
            }
            return;
        }
        if (updating) {
            return;
        }
        updating = true;
        refresh();
        new Thread(() -> {
            Updater.Release found = null;
            String failure = null;
            Throwable cause = null;
            try {
                found = Updater.latest();
                if (found != null) {
                    // For a version only some GPUs must take (basara-required-gpu); the first start stored it.
                    found.gpu = settings.gpuName().isEmpty() ? DeviceProfile.gpuName() : settings.gpuName();
                }
            } catch (Exception e) {
                // Never null: a null message read as "no Android download" below.
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            }
            final Updater.Release release = found;
            final String error = failure;
            final Throwable why = cause;
            main.post(() -> {
                if (isFinishing()) return;
                if (automatic && afterCheck == null && release != null && !release.required(Updater.installedVersion(this))) {
                    return;  // answered after the start went on without it
                }
                updating = false;
                refresh();
                final String installed = Updater.installedVersion(this);
                if (release != null && release.apkUrl != null && Updater.isNewer(release.version, installed)) {
                    if (release.required(installed)) {
                        afterCheck = null;
                        requireUpdate(release);
                    } else if (!automatic || settings.autoUpdate()) {
                        startUpdate(release);
                    } else if (!release.version.equals(settings.offeredUpdate())) {
                        settings.setOfferedUpdate(release.version);
                        withNotes(new Sheet(this, APP + " " + release.version + Tr.t(" is available"),
                                Tr.t("Your saves and settings stay.")), release, installed)
                                .action(Tr.t("Update"), null, true, false, () -> startUpdate(release))
                                .action(Tr.t("Not Now"), null, false, false, this::finishCheck)
                                .onCancel(this::finishCheck)
                                .show();
                    } else {
                        finishCheck();
                    }
                } else if (!automatic) {
                    if (error != null) {
                        LogShare.errorSheet(this, Tr.t("Couldn't check for updates"), error, null, why)
                                .onDismiss(this::finishCheck).show();
                    } else if (release == null || release.apkUrl == null) {
                        message(Tr.t("No Android download"), Tr.t("The latest release has no Android download."),
                                this::finishCheck);
                    } else {
                        new Sheet(this, Tr.t("You're up to date"), APP + " " + installed + Tr.t(" is the latest version."))
                                .action(Tr.t("OK"), null, true, false, null)
                                .onDismiss(this::finishCheck)
                                .show();
                    }
                } else {
                    finishCheck();
                }
            });
        }, "update-check").start();
    }

    /**
     * Start Game Directly: whether the patch in use has an update, as the Patch tab shows it ("update ... available"),
     * offered once a version. No answer within UPDATE_WAIT_MS (no network): the game starts, the next start asks again.
     */
    private void askPatchUpdate() {
        if (patchAsked) return;
        patchAsked = true;
        new Thread(() -> {
            PatchCatalog.Choice update = null;
            try {
                final java.util.List<PatchCatalog.Choice> choices = PatchCatalog.local();
                PatchCatalog.merge(choices, PatchCatalog.fetchOnline());
                final String id = settings.activePatch();
                for (PatchCatalog.Choice c : choices) {
                    if (c.id.equals(id) && c.installed != null && c.installable()) update = c;
                }
            } catch (IOException | RuntimeException e) {
                android.util.Log.w("Basara", "patch update check", e);
            }
            final PatchCatalog.Choice found = update;
            main.post(() -> patchAnswer(found));
        }, "patch-update-check").start();
        main.postDelayed(() -> patchAnswer(null), UPDATE_WAIT_MS);
    }

    /** The check's answer, or the wait running out (null): whichever comes first counts. */
    private void patchAnswer(PatchCatalog.Choice update) {
        if (patchAnswered || isFinishing()) return;
        patchAnswered = true;
        patchUpdate = update;
        if (patchAwaited) {
            patchAwaited = false;
            next();
        }
    }

    /** The update of the patch in use, once a version: true while its sheet decides what comes next. */
    private boolean offerPatchUpdate() {
        final PatchCatalog.Choice update = patchUpdate;
        final String offer = update != null ? update.id + " " + update.newest() : null;
        if (offer == null || offer.equals(settings.offeredPatchUpdate())) return false;
        settings.setOfferedPatchUpdate(offer);
        new Sheet(this, update.name + " " + update.newest() + Tr.t(" is available"),
                Tr.t("An update downloads only the files that changed. Update it now in the Patch tab, or play and "
                        + "update later from Manage Patches in the game's menu."))
                .action(Tr.t("Update"), null, true, false, () -> {
                    directStart = false;  // the first page stays, on the patch list
                    refresh();
                    home.reload();
                    showTab(TAB_PATCH);
                })
                .action(Tr.t("Play"), null, false, false, this::next)
                .onCancel(this::next)
                .show();
        return true;
    }

    /** An update this version must take: the game waits for it, and its sheet can't be put away. */
    private Updater.Release requiredUpdate;

    private void requireUpdate(Updater.Release release) {
        requiredUpdate = release;
        final String installed = Updater.installedVersion(this);
        final boolean forGpu = release.requiredGpu() != null
                && !(release.minVersion != null && Updater.isNewer(release.minVersion, installed));
        final Sheet sheet = forGpu
                ? new Sheet(this, Tr.t("Update required for your GPU"),
                        Tr.t("Your phone: ") + deviceLine(release.gpu) + "\n"
                                + APP + " " + release.version + Tr.t(" fixes a problem on this GPU and is required on it. Your saves and settings stay."))
                : new Sheet(this, Tr.t("Update required"),
                        Tr.t("This version can't be played any more. Install ") + APP + " " + release.version
                                + Tr.t(" to keep playing; your saves and settings stay."));
        withNotes(sheet, release, installed)
                .action(Tr.t("Update"), null, true, false, () -> startUpdate(release))
                .cancelable(false)
                .show();
    }

    /** "ADVAN S50 · PowerVR B-Series BXM-8-256": the phone and its GPU, under an update its GPU must take. */
    private static String deviceLine(String gpu) {
        final String maker = android.os.Build.MANUFACTURER, model = android.os.Build.MODEL;
        final String phone = model.toLowerCase(java.util.Locale.ROOT).startsWith(maker.toLowerCase(java.util.Locale.ROOT))
                ? model : maker + " " + model;
        return phone + (gpu == null || gpu.isEmpty() ? "" : " · " + gpu);
    }

    /**
     * What the update changes, under its sheet's text: each version after the installed one (from
     * the GitHub release texts, newest first), its buttons kept in view under the list.
     */
    private Sheet withNotes(Sheet sheet, Updater.Release release, String installed) {
        final java.util.List<String[]> notes = release.notesSince(installed);
        for (final String[] note : notes) {
            if (notes.size() > 1) sheet.heading(APP + " " + note[0]);
            for (final String line : note[1].split("\n")) {
                if (line.startsWith("# ")) sheet.heading(line.substring(2));
                else sheet.paragraph(line);
            }
        }
        return sheet;
    }

    private void startUpdate(Updater.Release release) {
        final boolean required = release == requiredUpdate;
        if (!Updater.canInstall(this)) {
            final Sheet allow = new Sheet(this, APP + " " + release.version + Tr.t(" is available"),
                    Tr.t("To install updates, let SB3Utage install apps."))
                    .step("1", Tr.t("Open Settings"), Tr.t("Turn on Allow from this source."))
                    .step("2", Tr.t("Come back"), Tr.t("The update carries on by itself."))
                    .action(Tr.t("Open Settings"), null, true, false, () -> {
                        waitingUpdate = release;
                        startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + getPackageName())));
                    });
            if (required) allow.cancelable(false);
            else allow.action(Tr.t("Not Now"), null, false, false, this::finishCheck).onCancel(this::finishCheck);
            allow.show();
            return;
        }
        final ProgressBar bar = progressBar();
        bar.setIndeterminate(true);
        final TextView label = text(Tr.t("Downloading…"), 14);
        final Sheet sheet = withNotes(new Sheet(this, Tr.t("Updating to ") + APP + " " + release.version,
                Tr.t("Your saves and settings stay."))
                .view(progressBox(bar, label)), release, Updater.installedVersion(this))
                .cancelable(false);
        sheet.show();
        new Thread(() -> {
            String failure = null;
            Throwable cause = null;
            try {
                Updater.downloadAndInstall(getApplicationContext(), release, (done, total) -> main.post(() -> {
                    bar.setIndeterminate(total <= 0);
                    if (total > 0) {
                        bar.setProgress((int) (done * 1000 / total));
                        label.setText(String.format(Locale.US, Tr.t("Downloading… %d of %d MB"),
                                done >> 20, total >> 20));
                    }
                }), DownloadSheet.line(getApplicationContext(), main, label, () -> false, release.apkUrl));
            } catch (Exception e) {
                failure = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            }
            final String error = failure;
            final Throwable why = cause;
            main.post(() -> {
                if (error != null) {
                    sheet.dismiss();
                    final Runnable otherwise = requiredUpdate != null ? () -> requireUpdate(requiredUpdate) : this::finishCheck;
                    if (why instanceof Download.Broken) {
                        final boolean[] retried = new boolean[1];
                        DownloadSheet.broken(this, (Download.Broken) why, false, release.apkUrl, () -> {
                            retried[0] = true;
                            startUpdate(release);
                        }).action(Tr.t("Close"), null, false, false, null).onDismiss(() -> {
                            if (!retried[0]) otherwise.run();
                        }).show();
                        return;
                    }
                    LogShare.errorSheet(this, Tr.t("The update failed"), error, release.version, why).onDismiss(otherwise).show();
                    return;
                }
                // The sheet stays up while Android installs: on success it ends this app; if the
                // install fails or the player cancels, UpdateReceiver closes it (installEnded).
                bar.setIndeterminate(false);
                bar.setProgress(1000);
                label.setText(Tr.t("Installing… SB3Utage closes when the update is in."));
                showState(Tr.t("Installing ") + APP + " " + release.version + "…");
                installing = sheet;
                afterInstall = requiredUpdate != null ? () -> requireUpdate(requiredUpdate) : this::finishCheck;
            });
        }, "update-download").start();
    }

    /** The update sheet while Android installs, so a failed or cancelled install can close it. */
    private static Sheet installing;
    /** What follows a failed or cancelled install: the required update's sheet again, or the game. */
    private static Runnable afterInstall;

    /** UpdateReceiver: the install failed or was cancelled. Main thread. */
    static void installEnded() {
        if (installing != null) {
            try {
                installing.dismiss();
            } catch (RuntimeException ignored) {
                // the screen went away meanwhile
            }
            installing = null;
        }
        final Runnable after = afterInstall;
        afterInstall = null;
        if (after != null) {
            try {
                after.run();
            } catch (RuntimeException ignored) {
                // the screen went away meanwhile
            }
        }
    }

    private String versionText() {
        try {
            final PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }

    // --- the game file -------------------------------------------------------------------------

    /**
     * The app's own file browser (FileBrowser), opening on Download. It needs "All files access";
     * without it the player can allow it, or use the system's picker instead.
     */
    /** "Couldn't load the game"; for a damaged ISO or RVZ, with Choose Game File to pick another copy at once. */
    private void showLoadFailure(String failure, Uri disc, Throwable why) {
        final Sheet sheet = LogShare.errorSheet(this, Tr.t("Couldn't load the game"), failure
                + Tr.t("\n\nNothing was changed."), String.valueOf(disc), why);
        if (DamagedFile.imageDamaged(failure)) sheet.action(Tr.t("Choose Game File"), null, false, false, this::pickDisc);
        sheet.show();
    }

    void pickDisc() {
        refresh();
        if (AppFiles.hasFileAccess(this)) {
            browseDisc();
            return;
        }
        new Sheet(this, Tr.t("Allow file access"), Tr.t("To list the folders on this phone and find your ISO or RVZ."))
                .step("1", Tr.t("Open Settings"), AppFiles.fileAccessStep())
                .step("2", Tr.t("Come back"), Tr.t("The file browser opens by itself."))
                .action(Tr.t("Open Settings"), null, true, false, () -> {
                    waitingFileAccess = true;
                    if (android.os.Build.VERSION.SDK_INT < 30) {
                        AppFiles.requestLegacyFileAccess(this);
                        return;
                    }
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (ActivityNotFoundException e) {
                        waitingFileAccess = false;
                        pickWithSystem();
                    }
                })
                .action(Tr.t("Use System Picker"), Tr.t("The phone's own file picker, without the permission"), false, false,
                        this::pickWithSystem)
                .action(Tr.t("Cancel"), null, false, false, null)
                .show();
    }

    private void browseDisc() {
        // Download, where a downloaded dump lands.
        FileBrowser.show(this, FileBrowser.downloads(), file -> chooseHow(Uri.fromFile(file)));
    }

    /**
     * Any file: the system has no type for .rvz, so the file itself is what gets checked. Opens on
     * the phone's Download folder rather than the picker's Recent view, where dumps usually are.
     */
    private void pickWithSystem() {
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, android.provider.DocumentsContract
                .buildDocumentUri("com.android.externalstorage.documents", "primary:Download"));
        intent.putExtra("android.content.extra.SHOW_ADVANCED", true);  // list the phone's own storage
        try {
            startActivityForResult(intent, REQUEST_DISC);
        } catch (ActivityNotFoundException e) {
            // A phone without the system's picker (DocumentsUI taken out): say so instead of closing.
            Toast.makeText(this, Tr.t("This phone has no file picker."), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (TouchSkins.onResult(this, requestCode, resultCode, data, () -> { })) return;
        if (TextureImport.onResult(this, requestCode, resultCode, data)) return;
        if (ReportSheet.onResult(this, requestCode, resultCode, data)) return;
        if (requestCode == REQUEST_DISC && resultCode == RESULT_OK && data != null && data.getData() != null) {
            chooseHow(data.getData());
        }
    }

    /**
     * Extract (the game unpacked once, about 4 GB: the fastest loading) or Read (straight from the ISO
     * or RVZ, which stays where it is: no space needed, for phones without 4 GB to spare).
     */
    private void chooseHow(Uri disc) {
        final boolean unpacked = AppFiles.isGameRoot(AppFiles.gameDir(this));
        new Sheet(this, Tr.t("How to load the game"), Tr.t("Both play the same game, and your saves stay."))
                .action(Tr.t("Extract"), Tr.t("Unpacks the game once, about 4 GB. The fastest loading."), true, false,
                        () -> loadGame(disc))
                .action(Tr.t("Read from File"), unpacked
                                ? Tr.t("Plays straight from the ISO or RVZ, which must stay where it is. Needs no space; "
                                        + "the unpacked copy (4 GB) is deleted.")
                                : Tr.t("Plays straight from the ISO or RVZ, which must stay where it is. Needs no space."),
                        false, false, () -> readInPlace(disc))
                .action(Tr.t("Cancel"), null, false, false, this::refresh)
                .onCancel(this::refresh)
                .show();
    }

    /** Read mode: the file is checked and kept (its grant too), and the unpacked copy goes. */
    private void readInPlace(Uri disc) {
        endGame();  // a game still running from the old file must not carry on with the new one
        final ProgressBar bar = progressBar();
        bar.setIndeterminate(true);
        final Sheet dialog = new Sheet(this, Tr.t("Loading your game"), Tr.t("Looking at the game file…"))
                .view(progressBox(bar, text("", 14)))
                .cancelable(false);
        dialog.show();
        importing = true;
        refresh();
        new Thread(() -> {
            String result;
            Throwable cause = null;
            try {
                result = useInPlace(disc);
            } catch (Exception e) {
                result = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            }
            final String failure = result;
            final Throwable why = cause;
            main.post(() -> {
                importing = false;
                dialog.dismiss();
                refresh();
                if (failure != null) {
                    showLoadFailure(failure, disc, why);
                } else {
                    warned = false;
                    launched = false;
                    next();
                }
            });
        }, "game-read").start();
    }

    /** Null, or what went wrong. */
    private String useInPlace(Uri disc) throws IOException {
        try (ParcelFileDescriptor file = getContentResolver().openFileDescriptor(disc, "r")) {
            if (file == null) throw new IOException(Tr.t("Couldn't open that file."));
            final String problem = AppFiles.headerProblem(DiscImport.readHeader(file.getFd()));
            if (problem != null) return problem;
        }
        if ("content".equals(disc.getScheme())) {
            try {
                // The system picker's grant, kept across restarts: the game opens the file every start.
                getContentResolver().takePersistableUriPermission(disc, Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } catch (SecurityException e) {
                return Tr.t("This file's location can't be kept for later. Move it to the phone's storage "
                        + "(Download), or choose Extract.");
            }
        }
        final Uri old = AppFiles.gameSource(this);
        if (old != null && !old.equals(disc)) AppFiles.clearGameSource(this);
        AppFiles.setGameSource(this, disc);
        AppFiles.deleteRecursively(AppFiles.gameDir(this));
        return null;
    }

    private void loadGame(Uri disc) {
        endGame();  // a game still running from the old file must not carry on with the new one
        final ProgressBar bar = progressBar();
        bar.setIndeterminate(true);
        final TextView label = text(Tr.t("Looking at the game file…"), 14);
        final AtomicBoolean cancel = new AtomicBoolean();
        final Sheet dialog = new Sheet(this, Tr.t("Loading your game"),
                Tr.t("Unpacked once, about 4 GB. Keep the app open until it is done."))
                .view(progressBox(bar, label))
                .cancelable(false);
        dialog.actionStay(Tr.t("Cancel"), true, name -> {
            cancel.set(true);
            name.setText(Tr.t("Stopping…"));
            label.setText(Tr.t("Stopping…"));
        });
        dialog.show();
        importing = true;
        refresh();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        new Thread(() -> {
            String result;
            Throwable cause = null;
            try {
                result = unpack(disc, (done, total) -> {
                    main.post(() -> {
                        if (cancel.get()) {
                            return;
                        }
                        bar.setIndeterminate(false);
                        bar.setProgress((int) (done * 1000 / Math.max(total, 1)));
                        label.setText(String.format(Locale.ROOT, Tr.t("%.1f of %.1f GB"),
                                done / (double) (1 << 30), total / (double) (1 << 30)));
                    });
                    return !cancel.get();
                });
            } catch (Exception e) {
                AppFiles.deleteRecursively(stagingDir());
                result = e.getMessage() != null ? e.getMessage() : e.toString();
                cause = e;
            }
            final String failure = result;
            final Throwable why = cause;
            main.post(() -> {
                importing = false;
                dialog.dismiss();
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                refresh();
                if (failure != null && !failure.equals(DiscImport.CANCELLED)) {
                    showLoadFailure(failure, disc, why);
                } else if (failure == null) {
                    // A new game file: its notices again, then the game.
                    warned = false;
                    launched = false;
                    next();
                }
            });
        }, "game-import").start();
    }

    /** Check Game Files: the More page, and the message about a damaged file. Not beside a game, also one that waits. */
    void checkFiles() {
        if (importing || fileCheck != null || home.busy() || !AppFiles.hasGameData(this)) return;
        if (gameProcess() != 0) {
            Toast.makeText(this, Tr.t("The game is running. Leave the game first, then check again."), Toast.LENGTH_LONG).show();
            return;
        }
        final ProgressBar bar = progressBar();
        final TextView label = text("", 14);
        fileCheck = FileCheckSheet.start(this, bar, label, progressBox(bar, label), () -> {
            fileCheck = null;
            refresh();
        });
        refresh();
    }

    void managePatches() { showTab(TAB_PATCH); }

    private File stagingDir() { return new File(AppFiles.dataDir(this), "game.importing"); }

    /** Into the staging folder, checked, then swapped in; saves stay. Null, or what went wrong. */
    private String unpack(Uri disc, DiscImport.Listener listener) throws IOException {
        try (ParcelFileDescriptor file = getContentResolver().openFileDescriptor(disc, "r")) {
            if (file == null) throw new IOException(Tr.t("Couldn't open that file."));
            final String problem = AppFiles.headerProblem(DiscImport.readHeader(file.getFd()));
            if (problem != null) return problem;
            final File staging = stagingDir();
            AppFiles.deleteRecursively(staging);
            if (!staging.mkdirs()) throw new IOException(Tr.t("Couldn't create ") + staging);
            final String failure = DiscImport.extract(file.getFd(), staging.getPath(),
                    AppFiles.dataDir(this).getUsableSpace(), listener);
            final String result = failure != null ? failure : install(staging);
            AppFiles.deleteRecursively(staging);
            return result;
        }
    }

    /** The checked game at `root` becomes the game. Null, or why it can't. */
    private String install(File root) throws IOException {
        final String problem = AppFiles.gameProblem(root);
        if (problem != null) return problem;
        final File game = AppFiles.gameDir(this);
        AppFiles.deleteRecursively(game);
        if (!root.renameTo(game)) throw new IOException(Tr.t("Couldn't move the game into place."));
        AppFiles.clearGameSource(this);  // unpacked: Read mode's file is no longer needed
        return null;
    }

    // --- views ---------------------------------------------------------------------------------

    private TextView text(String value, int sp) {
        final TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(Color.WHITE);
        view.setGravity(Gravity.CENTER_HORIZONTAL);
        return view;
    }

    // The app's colors (Ui), under the names the other screens use.
    static final int ACCENT = Ui.ACCENT;
    static final int SURFACE = Ui.SURFACE;
    static final int BACKGROUND = Ui.BG;
    static final int RAISED = Ui.ACTIVE;
    static final int MUTED = Ui.SECONDARY;
    static final int FAINT = Ui.MUTED;
    static final int GREEN = Ui.SUCCESS;
    static final int AMBER = Ui.WARNING;
    static final Typeface MEDIUM = Ui.MEDIUM;

    private LinearLayout.LayoutParams matchWidth(int topMargin) {
        return Ui.matchWidth(topMargin);
    }

    private int dp(int value) {
        return Ui.dp(this, value);
    }
}
