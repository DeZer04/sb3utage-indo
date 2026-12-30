package io.github.dezer04.sb3utage;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.LightingColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.SparseIntArray;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;

import java.io.File;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The on-screen Classic Controller, laid out like the Classic Controller Pro: left stick and face
 * buttons on the outside under the thumbs, D-pad and right stick further in, the four shoulder
 * buttons along the top corners, -, the menu gear, Home and + at the bottom centre.
 *
 * <p>Every finger is tracked on its own and stays live wherever it slides:
 * <ul>
 * <li>Over the buttons, whatever is under the finger is pressed, so a thumb can roll from one face
 * button onto the next. Neighbouring face buttons overlap a little: a thumb on the seam holds both.
 * A finger that lands on empty space presses a button as soon as it slides onto one.</li>
 * <li>On the D-pad the direction follows the finger through all eight directions, and a finger that
 * slides onto it takes it over.</li>
 * <li>A stick belongs to the finger that pressed it, until that finger lifts, wherever it goes.</li>
 * </ul>
 *
 * <p>Layout editing (setEditMode): every control, each face button on its own, can be dragged, and
 * resized by pinching or from the editor panel (LayoutEditor) between MIN_SCALE and MAX_SCALE. The
 * REC badge of the in-app recorder is one of them too; while recording, a long press on it moves it.
 *
 * <p>A touch skin (setSkin, TouchSkins) draws the player's pictures in place of the vector icons, each
 * fitted into its control's bounds, so the layout and the hit areas stay as they are.
 */
final class TouchControlsView extends View {
    /** Bits as the native side expects them (VirtualRemote::TouchButton). */
    static final int LEFT = 0x0001, RIGHT = 0x0002, UP = 0x0004, DOWN = 0x0008;
    static final int B = 0x0010, A = 0x0020, X = 0x0040, PLUS = 0x0080, MINUS = 0x0100;
    static final int Y = 0x0200, L = 0x0400, R = 0x0800, ZL = 0x1000, ZR = 0x2000, HOME = 0x4000;
    private static final int NATIVE_MASK = 0x7FFF;
    /** The settings gear: never sent to the game, opens the in-game menu when lifted on it. */
    static final int MENU = 0x8000;
    /** Camera zoom: never sent to the game either; steps Camera Distance when lifted on it. */
    static final int ZOOM = 0x10000;
    /** Lock target: never sent to the game; toggles the lock when lifted on it, lit while it is on. */
    static final int LOCK = 0x20000;
    /** The REC badge while recording: never sent to the game; a tap stops the recording. */
    static final int REC = 0x40000;
    // Utage: one button for the guard + skill technique (L+X in the move list), so a thumb can do it.
    static final int GUARD_SKILL = 0x0400 | 0x0040;
    // Switch character: L1 then x (Classic L + B). Its own bit, sent as L + B by outBits, so swapping circle and
    // cross for the touch controls leaves the game's own cross on it.
    static final int SWITCH_CHAR = 0x80000;
    // Roster characters (mods): their own bits, sent by outBits, shown only while the game says they apply
    // (setRosterFlags, GameActivity.nativeRosterTouch). Ganti 固有奥義: guard (L) held, then 固有奥義 (ZR), the
    // switch to the next learned 固有奥義 without firing it. 固有技・改: guard (L) held, then 通常技 (Y). Page back /
    // next on the character select: ZL / ZR, the select's page keys.
    static final int OUGI_SWITCH = RosterButtons.OUGI_SWITCH, KAI = RosterButtons.KAI, PAGE_BACK = RosterButtons.PAGE_BACK,
            PAGE_NEXT = RosterButtons.PAGE_NEXT;
    /** nativeRosterTouch's bits: the select's extra pages, the 固有奥義 switch, 固有技・改. */
    static final int ROSTER_SHOW_PAGES = 1, ROSTER_SHOW_OUGI_SWITCH = 2, ROSTER_SHOW_KAI = 4;

    private static final int MODE_BUTTONS = 1;  // the finger presses whatever button it is over
    private static final int MODE_PAD = 2;      // the finger steers the D-pad until lifted
    private static final int MODE_STICK_L = 3;  // the finger holds the left stick until lifted
    private static final int MODE_STICK_R = 4;  // the same for the right stick
    private static final int MODE_CAMERA = 5;   // a drag on the empty right side turns the camera
    private static final int MODE_FREE = 6;     // the finger presses nothing until lifted (showAgain)

    /** Camera drag: finger speed (screen heights a second) that gives a full right-stick tilt. */
    private static final float CAMERA_FULL_SPEED = 0.35f;
    /** Share of CAMERA_FULL_SPEED under which a drag is a resting finger, not a turn. */
    private static final float CAMERA_DEADZONE = 0.12f;
    /** The stick falls back to centre this long after the finger stops moving. */
    private static final long CAMERA_IDLE_MS = 60;

    private static final float STICK_DEAD_ZONE = 0.08f;
    /** Full tilt this far from the centre, as a fraction of the drawn radius: a short thumb move. */
    private static final float STICK_FULL_TILT = 0.7f;
    /** A control's size, as a multiple of its default: the player picks anything in between. */
    static final float MIN_SCALE = TouchLayout.MIN_SCALE, MAX_SCALE = TouchLayout.MAX_SCALE;

    interface Listener {
        void onTouchInput(int buttons);
        /** The sticks, -1..1 with +y up. */
        void onTouchSticks(float leftX, float leftY, float rightX, float rightY);
        void onMenu();
        /** The zoom button was tapped: the next Camera Distance. */
        void onZoom();
        /** The lock button was tapped: lock target on or off. */
        void onLock();
        /** A tap on the game while its menus are up (menu mode), as fractions of the view. */
        void onTap(float x, float y);
        /** A finger held on the game's menus (menu mode), as fractions of the view; held is false
         *  when it is lifted. The game's sliders follow it. */
        void onPointer(float x, float y, boolean held);
        /** The REC badge was tapped: stop the recording. */
        void onRecordTap();
        /** A control was moved while playing (the REC badge, after a long press): save layout(). */
        void onLayoutChanged();
    }

    /** What the layout editor's panel follows. */
    interface EditListener {
        /** The selected control changed (null: none). */
        void onEditSelect(String key);
        /** A drag or pinch started (true) or ended (false). */
        void onEditDrag(boolean active);
        /** The selected control's size changed by a pinch. */
        void onEditScaled(String key);
        /** The touch skin's pictures changed (hasPicture). */
        void onEditSkin();
    }

    private static final class Button {
        final int bit;
        final String key;      // the editor's name for it
        final String skinId;   // its picture in a touch skin (TouchSkins.IDS)
        final Path glyph;
        final String caption;  // inside the button, null for none
        final String letter;   // badge, null for none
        final boolean hot, small;
        final float reach;     // hit area as a multiple of the drawn size
        float x, y, r, halfWidth;  // halfWidth > r: a pill (Classic shoulders)
        Button(int bit, String key, Path glyph, String caption, String letter, boolean hot, boolean small, float reach) {
            this.bit = bit;
            this.key = key;
            this.skinId = TouchSkins.parts(key)[0];
            this.glyph = glyph;
            this.caption = caption;
            this.letter = letter;
            this.hot = hot;
            this.small = small;
            this.reach = reach;
        }
        boolean hit(float px, float py) {
            final float radius = r * reach;
            final float dx = Math.max(Math.abs(px - x) - Math.max(0f, halfWidth - r), 0f), dy = py - y;
            return dx * dx + dy * dy <= radius * radius;
        }
    }

    private static final class Stick {
        float x, y, r;
        float homeX, homeY;     // where it is drawn at rest; a floating grab moves x, y meanwhile
        float valueX, valueY;   // -1..1, screen y down
        int finger = -1;
    }

    private final Button[] buttons;
    private int gearFinger = -1;  // the finger on the gear, or -1
    private int zoomFinger = -1;  // the finger on the zoom button, or -1
    private int lockFinger = -1;  // the finger on the lock button, or -1
    private boolean lockOn;       // lock target is on: the button shows lit
    private boolean lockShown;    // Lock Target (Experimental) is on in the settings: the button is there
    private final Stick leftStick = new Stick(), rightStick = new Stick();
    private float padX, padY, padR;
    private final SparseIntArray pointerModes = new SparseIntArray();  // pointer id -> MODE_*
    private final SparseIntArray pointerBits = new SparseIntArray();   // pointer id -> bits it holds
    private int held;
    private Listener listener;
    private float opacity = 0.6f;
    private boolean controlsVisible = true;
    private final android.util.SparseBooleanArray freeTaps = new android.util.SparseBooleanArray();
    private boolean menuMode;  // the game's menus are up: no controller, taps go to the game
    private boolean haptics = true;
    private final android.util.SparseArray<float[]> tapStarts = new android.util.SparseArray<>();
    private int dragId = -1;  // the finger the game's menus follow (onPointer), or -1
    private final android.util.SparseLongArray tapTimes = new android.util.SparseLongArray();

    // The player's layout (TouchLayout): element key -> {centre x / width, centre y / height, size multiplier}, and the
    // controls that are switched off: neither drawn nor touched while playing, ghosts in the layout editor.
    // "face" (all four face buttons together) is only read from older layouts.
    static final String[] ELEMENTS = TouchLayout.KEYS.toArray(new String[0]);  // no "home": see onDraw
    private final java.util.Set<String> off = new java.util.LinkedHashSet<>();
    private final java.util.HashMap<String, float[]> custom = new java.util.HashMap<>();
    /**
     * Portrait (Screen Orientation): the controls are laid out below the picture, and arranged in the editor on
     * their own. `custom` holds the layout for the screen's shape now; the other one waits here for a turn.
     */
    private boolean portrait;
    private String otherLayout = "";
    /** The picture's shape (4:3 or 16:9; Fill is 16:9 in portrait), which sets how far down the controls start. */
    private float pictureAspect = 16f / 9f;
    private boolean editing;
    private String selected;
    private EditListener editListener;
    private int editFinger = -1, pinchFinger = -1;
    private float grabDx, grabDy, pinchStartDistance, pinchStartScale;
    private float guideX = Float.NaN, guideY = Float.NaN;  // alignment lines shown while dragging
    private final java.util.HashMap<String, Float> scaleSnapshot = new java.util.HashMap<>();
    private float faceX, faceY, faceSpread;  // the face buttons' centre and half extent

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DashPathEffect dash;
    private final TouchIcons icons = new TouchIcons();
    private final RectF rect = new RectF();

    // The REC badge while the in-app recorder runs (GameActivity gives the time, setRecordTime).
    /** The REC badge's own alpha, at any controls' opacity: it stays as readable as before it was a control. */
    private static final float REC_ALPHA = 0.7f;
    private long recordMs = -1;      // the recording's length, -1 while none runs
    private String recTime = "0:00";
    private int recFinger = -1;      // the finger on the badge, or -1
    private boolean recDragging;     // that finger was held still for a long press: the badge follows it
    private float recDownX, recDownY, recGrabDx, recGrabDy;
    private final int touchSlop;
    private final Runnable recLongPress = () -> {
        if (recFinger < 0) return;
        recDragging = true;
        if (haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        invalidate();
    };

    // The touch skin (TouchSkins): the player's pictures, decoded off the UI thread, never in onDraw.
    private static final ExecutorService SKIN_LOADER = Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "touch-skin-load");
        thread.setDaemon(true);
        return thread;
    });
    /** A held picture without a _pressed one is darkened, as a key pressed in. */
    private static final ColorFilter HELD = new LightingColorFilter(0xFFC4C4C4, 0);
    /** A stick's own knob picture: its half size and travel as fractions of the stick's radius. */
    private static final float KNOB_HALF = 0.4f, KNOB_TRAVEL = 0.6f;
    private static final int[] PAD_BITS = {UP, DOWN, LEFT, RIGHT};
    private static final String[] PAD_IDS = {"dpad_up", "dpad_down", "dpad_left", "dpad_right"};
    private static final float[][] PAD_DIRS = {{0f, -1f}, {0f, 1f}, {-1f, 0f}, {1f, 0f}};
    private TouchSkins.Skin skin = TouchSkins.Skin.EMPTY;
    private File skinDir;            // the skin in use, null for the built-in icons
    private boolean skinPending;     // asked for before the first layout: loaded once the sizes are known
    private int skinGeneration;      // the newest load: an older one's pictures are thrown away
    private Map<String, Integer> requestedSizes = java.util.Collections.emptyMap();  // what it decoded for
    private float drawOpacity = 0.6f;  // the pictures' alpha, as the icons' opacity
    private static final float MENU_MIN_OPACITY = 0.25f;
    private final Paint picture = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF pictureRect = new RectF();

    TouchControlsView(Context context) {
        super(context);
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        text.setTextAlign(Paint.Align.CENTER);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        final float density = getResources().getDisplayMetrics().density;
        dash = new DashPathEffect(new float[] {6f * density, 5f * density}, 0f);
        setFocusable(false);
        buttons = new Button[] {
            // Sengoku Basara 3 Utage's Classic Controller layout, as Sengoku Basara 3 on the Wii (the
            // PS3 layout button for button; the game's own クラシックコントローラ設定 screen agrees): Y normal attack,
            // X 固有技 1 (stick + X: 2), R = Y + X (固有技 3),
            // L + X 固有技 4, A BASARA art, B jump, L guard (+ stick: step), ZL 戦刻ブースト /
            // 戦極ドライブ (then A: ultimate BASARA art), ZR 固有奥義, − taunt / ally assist.
            // Sources: izuito.net Basara 3 Wii guide, GameFAQs Samurai Heroes FAQs.
            // The badges name them as on the PS3, as the players' guides do: Y □, X △, A ○, B ×,
            // L/ZL/R/ZR L1/L2/R1/R2, − SELECT, + START. The keys stay the Classic ones.
            new Button(A, "A", TouchGlyphs.BASARA, "BASARA", "○", true, false, 1.22f),
            new Button(B, "B", TouchGlyphs.JUMP, "JUMP", "×", false, false, 1.22f),
            new Button(X, "X", TouchGlyphs.SKILL, "SKILL", "△", false, false, 1.22f),
            new Button(Y, "Y", TouchGlyphs.ATTACK, "ATTACK", "□", false, false, 1.22f),
            new Button(L, "L", TouchGlyphs.GUARD, "GUARD", "L1", false, false, 1.25f),
            new Button(ZL, "ZL", TouchGlyphs.BOOST, "BOOST", "L2", false, false, 1.25f),
            new Button(R, "R", TouchGlyphs.STRONG, "SKILL 3", "R1", false, false, 1.25f),
            new Button(ZR, "ZR", TouchGlyphs.OUGI, "OUGI", "R2", true, false, 1.25f),
            new Button(GUARD_SKILL, "LX", TouchGlyphs.SKILL4, "SKILL 4", null, false, false, 1.15f),
            new Button(SWITCH_CHAR, "LB", TouchGlyphs.SWITCH, "SWITCH", null, false, false, 1.15f),
            new Button(MINUS, "minus", TouchGlyphs.MINUS, null, "SELECT", false, true, 1.25f),
            new Button(MENU, "menu", TouchGlyphs.MENU, null, null, false, true, 1.3f),
            new Button(HOME, "home", TouchGlyphs.HOME, null, null, false, true, 1.25f),
            new Button(PLUS, "plus", TouchGlyphs.PLUS, null, "START", false, true, 1.25f),
            new Button(ZOOM, "zoom", TouchGlyphs.ZOOM, null, null, false, true, 1.3f),
            new Button(LOCK, "lock", TouchGlyphs.LOCK, null, null, false, true, 1.3f),
            new Button(REC, "rec", null, null, null, false, true, 1.5f),  // drawn by drawRec
            // Roster characters (icons; shown by rosterShown).
            new Button(OUGI_SWITCH, "ougi_switch", TouchGlyphs.CYCLE, null, null, false, false, 1.15f),
            new Button(KAI, "kai", TouchGlyphs.STAR, null, null, false, false, 1.15f),
            new Button(PAGE_BACK, "page_back", TouchGlyphs.PAGE_BACK, null, null, false, false, 1.2f),
            new Button(PAGE_NEXT, "page_next", TouchGlyphs.PAGE_NEXT, null, null, false, false, 1.2f),
        };
    }

    // --- the buttons' names -------------------------------------------------------------------------

    private static final long NAMES_MS = 9000;
    private boolean names;          // Settings > Controls > Button Names: always
    private long namesUntil;        // shown by themselves until then (uptime)
    private Runnable namesHint;     // the first battles show them: run each time they do, null: no more
    private boolean namesHinted;    // done since the controls came up
    private final Map<String, String> nameTexts = new java.util.HashMap<>();

    void setNames(boolean on) {
        names = on;
        nameTexts.clear();  // the language may have changed with the settings
        invalidate();
    }

    /** The names show for a few seconds when the player first moves the stick after the controls came up; `shown` counts it. */
    void setNamesHint(Runnable shown) { namesHint = shown; }

    private void hintNames() {
        if (namesHinted || namesHint == null || editing || opacity < 0.1f) return;
        namesHinted = true;
        namesUntil = android.os.SystemClock.uptimeMillis() + NAMES_MS;
        namesHint.run();
        postInvalidateDelayed(NAMES_MS + 20);
    }

    /** What a button does in battle, short enough to stand on it; null: nothing to say. */
    private String shortName(int bit) {
        switch (bit) {
            case A: return "BASARA";
            case B: return Tr.t("Jump");
            case X: return Tr.t("Skill 1");
            case Y: return Tr.t("Attack");
            case L: return Tr.t("Guard");
            case ZL: return Tr.t("Boost / Drive");
            case R: return Tr.t("Skill 3");
            case ZR: return "Ougi";
            case GUARD_SKILL: return Tr.t("Skill 4");
            case SWITCH_CHAR: return Tr.t("Switch");
            case MINUS: return Tr.t("Taunt");
            case MENU: return Tr.t("Settings");
            case PLUS: return Tr.t("Pause");
            case ZOOM: return Tr.t("Zoom");
            case LOCK: return Tr.t("Lock");
            case OUGI_SWITCH: return Tr.t("Next Ougi");
            case KAI: return Tr.t("Skill Kai");  // 固有技・改: few players read the characters
            default: return null;
        }
    }

    /** The name on the button's lower edge: a dark pill, readable over any picture. */
    private void drawName(Canvas canvas, Button b) {
        if (!shown(b.key)) return;
        // Swapped ○ and ×: what the place does now.
        final int bit = swapCircleCross && (b.bit == A || b.bit == B) ? (b.bit == A ? B : A) : b.bit;
        String name = nameTexts.get(b.key + bit);
        if (name == null) {
            name = shortName(bit);
            nameTexts.put(b.key + bit, name == null ? "" : name);
        }
        if (name == null || name.isEmpty()) return;
        final float unit = Math.min(getWidth(), getHeight());
        text.setTextSize(0.027f * unit);
        text.setLetterSpacing(0f);
        final float halfW = text.measureText(name) / 2f + 0.012f * unit, halfH = 0.019f * unit;
        final float x = Math.max(halfW, Math.min(getWidth() - halfW, b.x)), y = Math.min(getHeight() - halfH, b.y + 0.86f * b.r);
        rect.set(x - halfW, y - halfH, x + halfW, y + halfH);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(0xD9050810);
        canvas.drawRoundRect(rect, halfH, halfH, fill);
        text.setColor(Color.WHITE);
        canvas.drawText(name, x, y - (text.descent() + text.ascent()) / 2f, text);
    }

    // --- roster characters (mods) ------------------------------------------------------------------

    private int rosterFlags;  // nativeRosterTouch's ROSTER_SHOW_* bits now

    /**
     * Which roster buttons the game wants now (GameActivity polls it every 100 ms): the page buttons on a character
     * select with extra pages, the combos while player 1 plays a roster character that has them. A finger on one
     * that goes away lets go of it.
     */
    void setRosterFlags(int flags) {
        if (flags == rosterFlags) return;
        rosterFlags = flags;
        boolean dropped = false;
        for (int i = 0; i < pointerBits.size(); ++i) {
            final int bits = pointerBits.valueAt(i);
            int kept = bits;
            for (Button b : buttons) {
                if ((kept & b.bit) != 0 && isRoster(b.bit) && !rosterShown(b.bit)) kept &= ~b.bit;
            }
            if (kept != bits) {
                pointerBits.setValueAt(i, kept);
                dropped = true;
            }
        }
        if (dropped) {
            int combined = 0;
            for (int i = 0; i < pointerBits.size(); ++i) combined |= pointerBits.valueAt(i);
            update(combined);
        }
        invalidate();
    }

    private static boolean isRoster(int bit) { return (bit & RosterButtons.ALL) != 0; }
    /** A control that only extra characters use. */
    static boolean extra(String key) { return isRoster(bitOf(key)); }

    /** A roster button shows (and answers) now: always in the layout editor, else as the game says. */
    private boolean rosterShown(int bit) {
        if (editing) return true;
        switch (bit) {
            case OUGI_SWITCH: return (rosterFlags & ROSTER_SHOW_OUGI_SWITCH) != 0;
            case KAI: return (rosterFlags & ROSTER_SHOW_KAI) != 0;
            case PAGE_BACK:
            case PAGE_NEXT: return (rosterFlags & ROSTER_SHOW_PAGES) != 0;
            default: return true;
        }
    }

    private final RosterButtons roster = new RosterButtons();  // their timing (taps play out in full)
    private final Runnable rosterTick = () -> {
        if (listener != null) listener.onTouchInput(outBits(held));
    };

    /** The roster buttons pressed now: each starts its sequence, and the game hears each step of it. */
    private void pressRoster(int pressed) {
        for (long delay : roster.press(pressed, android.os.SystemClock.uptimeMillis())) postDelayed(rosterTick, delay);
    }

    void setListener(Listener listener) { this.listener = listener; }

    /** Lock target on or off, for the lit button. */
    void setLockOn(boolean on) { lockOn = on; invalidate(); }
    void setLockShown(boolean shown) { lockShown = shown; invalidate(); }

    void setEditListener(EditListener editListener) { this.editListener = editListener; }

    void setOpacity(float opacity) { this.opacity = opacity; icons.setOpacity(opacity); invalidate(); }

    float opacity() { return opacity; }

    void setHaptics(boolean haptics) { this.haptics = haptics; }

    /** Fixed: the left stick only answers on itself; floating: anywhere on the empty left side. */
    private boolean fixedStick;
    void setFixedStick(boolean fixed) {
        fixedStick = fixed;
        invalidate();
    }

    boolean fixedStick() { return fixedStick; }

    /** Button faces: Modern (pictures) or Classic (letters, pill shoulders, cross D-pad). */
    static final int STYLE_MODERN = 0, STYLE_CLASSIC = 1;
    private int style = STYLE_MODERN;
    void setStyle(int style) {
        if (this.style == style) return;
        this.style = style;
        layoutControls(getWidth(), getHeight());
    }

    void setColor(int color) { icons.setColor(color); invalidate(); }

    /** Button Symbols: Default (what each button does, the pictures), PlayStation 3 (o x triangle square, L1..R2)
     *  or Xbox (A B X Y by place, LB..RT); the last two draw the Classic look with their own letters and colours. */
    static final int SYMBOLS_DEFAULT = 0, SYMBOLS_PS3 = 1, SYMBOLS_XBOX = 2;
    private int symbols = SYMBOLS_DEFAULT;
    void setSymbols(int symbols) {
        this.symbols = symbols;
        icons.setFaceScheme(symbols);
        setStyle(symbols == SYMBOLS_DEFAULT ? STYLE_MODERN : STYLE_CLASSIC);
        invalidate();
    }

    /** A button's letter in the chosen symbols (its place's: a swap leaves letters where they are). */
    private String letterOf(Button b) {
        if (symbols != SYMBOLS_XBOX) return b.letter;
        switch (b.bit) {
            case A: return "B";
            case B: return "A";
            case X: return "Y";
            case Y: return "X";
            case L: return "LB";
            case ZL: return "LT";
            case R: return "RB";
            case ZR: return "RT";
            case MINUS: return "BACK";
            default: return b.letter;
        }
    }

    /** The in-app recorder's time (GameActivity, twice a second), -1 while it is not recording: the REC badge. */
    void setRecordTime(long ms) {
        if (ms < 0 && recFinger >= 0) endRec();  // stopped from the menu with a finger on the badge
        if ((ms < 0) == (recordMs < 0) && ms / 1000 == recordMs / 1000) return;
        recordMs = ms;
        final long shown = Math.max(0, ms);
        recTime = String.format(java.util.Locale.ROOT, "%d:%02d", shown / 60000, shown / 1000 % 60);
        invalidate();
    }

    /**
     * The touch skin to draw (null: the built-in icons). Its pictures are decoded off the UI thread for
     * the controls' sizes now and swapped in when ready, and the old ones let go. This runs on every
     * settings change: a folder whose pictures did not change is not decoded again, unless `force`.
     */
    void setSkin(File dir, boolean force) {
        skinDir = dir;
        if (getWidth() == 0 || getHeight() == 0) {
            skinPending = true;  // the sizes come from the first layout
            return;
        }
        loadSkin(force);
    }

    /** The skin in use has a picture for `id` (TouchSkins.IDS), held or not. */
    boolean hasPicture(String id) { return skin.has(id); }

    private void loadSkin(boolean force) {
        skinPending = false;
        final int generation = ++skinGeneration;
        final File dir = skinDir;
        final Map<String, Integer> sizes = pictureSizes();
        requestedSizes = sizes;
        final TouchSkins.Skin current = skin;
        SKIN_LOADER.execute(() -> {
            final TouchSkins.Skin next;
            if (dir == null) {
                if (current == TouchSkins.Skin.EMPTY) return;
                next = TouchSkins.Skin.EMPTY;
            } else {
                final String signature = TouchSkins.signature(dir);
                if (!force && signature.equals(current.signature) && current.fits(sizes)) return;  // as it is
                next = TouchSkins.load(dir, signature, sizes);
            }
            post(() -> {
                if (generation != skinGeneration) {  // a newer load is on its way
                    next.recycle();
                    return;
                }
                final TouchSkins.Skin old = skin;
                skin = next;
                invalidate();
                // Not drawn any more: the next frame draws from `next` (the last one keeps its own reference).
                if (old != next) old.recycle();
                if (editing && editListener != null) editListener.onEditSkin();
            });
        });
    }

    /** Each picture's size on screen now (px across), to decode it at about that size. */
    private Map<String, Integer> pictureSizes() {
        final Map<String, Integer> sizes = new java.util.HashMap<>();
        for (Button b : buttons) sizes.put(b.skinId, Math.round(2f * Math.max(b.r, b.halfWidth)));
        sizes.put("lstick_base", Math.round(2f * leftStick.r));
        sizes.put("rstick_base", Math.round(2f * rightStick.r));
        sizes.put("stick_base", Math.round(2f * Math.max(leftStick.r, rightStick.r)));
        sizes.put("lstick_knob", Math.round(2f * KNOB_HALF * leftStick.r));
        sizes.put("rstick_knob", Math.round(2f * KNOB_HALF * rightStick.r));
        sizes.put("stick_knob", Math.round(2f * KNOB_HALF * Math.max(leftStick.r, rightStick.r)));
        sizes.put("dpad", Math.round(2f * padR));
        for (String arm : PAD_IDS) sizes.put(arm, Math.round(2f * padR / 3f));
        return sizes;
    }

    /**
     * After a layout change: the first load once the sizes are known, or (while playing, not on every step
     * of an editor drag) pictures far from their control's new size decoded again.
     */
    private void checkSkinSizes() {
        if (skinPending) {
            loadSkin(false);
            return;
        }
        if (editing || skinDir == null || skin.sides.isEmpty()) return;
        final Map<String, Integer> now = pictureSizes();
        for (String id : skin.sides.keySet()) {
            final Integer want = now.get(id), asked = requestedSizes.get(id);
            if (want != null && asked != null && !TouchSkins.near(TouchSkins.side(want), TouchSkins.side(asked))) {
                loadSkin(false);
                return;
            }
        }
    }

    private boolean touchCamera = false;
    private boolean invertCamera = true;
    void setInvertCamera(boolean on) { invertCamera = on; }
    /** Touch camera sensitivity 0..3: how short a drag already turns the camera (the game turns it at one speed). */
    private static final float[] CAMERA_GAINS = {0.6f, 1f, 1.6f, 2.5f};
    private float cameraGain = 1f;
    void setCameraSensitivity(int level) { cameraGain = CAMERA_GAINS[Math.max(0, Math.min(3, level))]; }

    /**
     * Swap ○ and ×: the buttons keep their places and badges (○ right, × bottom), and trade what they
     * do, so × is OK (A) in the menus and BASARA in battle, as PlayStation players confirm with ×.
     */
    private boolean swapCircleCross = false;
    void setSwapCircleCross(boolean on) {
        if (swapCircleCross == on) return;
        swapCircleCross = on;
        release();
        invalidate();
    }

    /** The game's buttons for the held ones: A and B trade places while ○ and × are swapped. */
    private int gameBits(int bits) {
        if (!swapCircleCross) return bits;
        return (bits & ~(A | B)) | ((bits & A) != 0 ? B : 0) | ((bits & B) != 0 ? A : 0);
    }
    /** Touch camera on: a drag on the empty right side turns the camera, and the right stick is hidden. */
    void setTouchCamera(boolean on) {
        touchCamera = on;
        if (!on && cameraId >= 0) endCamera();
        if (on && rightStick.finger >= 0) {
            releaseStick(rightStick);
            sendSticks();
        }
        invalidate();
    }

    private boolean rightStickShown() { return !touchCamera; }

    void setControlsVisible(boolean visible) {
        controlsVisible = visible;
        release();
        invalidate();
    }

    /**
     * Shown again by a touch, after a gamepad had hidden them: the fingers that are down now go on as on an empty screen (a
     * tap is the game's), so that none presses what has just appeared under it.
     */
    void showAgain() {
        controlsVisible = true;
        for (int i = 0; i < pointerModes.size(); ++i) pointerModes.setValueAt(i, MODE_FREE);
        invalidate();
    }

    /**
     * Menu mode, while the game's own menus are up: the controller is hidden, and a tap on the game
     * is passed on as one.
     */
    void setMenuMode(boolean on) {
        if (menuMode == on) return;
        menuMode = on;
        namesHinted = false;
        release();
        invalidate();
    }

    private boolean showsControls() { return editing || (controlsVisible && !menuMode); }

    /** Restores a layout saved from the editor ("" or garbage: the default one). */
    void setLayout(String layout) {
        final TouchLayout read = TouchLayout.parse(layout);
        custom.clear();
        custom.putAll(read.places);
        off.clear();
        off.addAll(read.off);
        layoutControls(getWidth(), getHeight());
    }

    /** The control is there to be seen and touched; the editor shows all of them, to switch them on again. */
    private boolean shown(String key) { return editing || !off.contains(key); }

    boolean isOff(String key) { return off.contains(key); }

    /** Switches one control on or off (the layout editor). */
    void setOff(String key, boolean isOff) {
        if (isOff) off.add(key);
        else off.remove(key);
        layoutControls(getWidth(), getHeight());
    }

    /** Both orientations' layouts as saved: the one for the screen's shape now is shown, the other kept. */
    void setLayouts(String landscape, String portraitLayout) {
        final String other = portrait ? landscape : portraitLayout;
        otherLayout = other == null ? "" : other;
        setLayout(portrait ? portraitLayout : landscape);
    }

    String landscapeLayout() { return portrait ? otherLayout : layout(); }

    String portraitLayout() { return portrait ? layout() : otherLayout; }

    void setPictureAspect(float aspect) {
        if (aspect == pictureAspect) return;
        pictureAspect = aspect;
        layoutControls(getWidth(), getHeight());
    }

    /** The layout as setLayout takes it ("" for the default one). */
    String layout() { return TouchLayout.of(custom, off).text(); }

    private static float clampScale(float s) { return TouchLayout.clampScale(s); }

    /** The layout editor: drag a control to move it, pinch it (or use the panel) to resize it. */
    void setEditMode(boolean on) {
        editing = on;
        selected = null;
        editFinger = pinchFinger = -1;
        guideX = guideY = Float.NaN;
        removeCallbacks(recLongPress);
        recFinger = -1;
        recDragging = false;
        if (on) bakeFace();
        else checkSkinSizes();  // sizes changed in the editor: pictures decoded for them
        release();
        invalidate();
    }

    boolean editing() { return editing; }

    /**
     * An older layout moved the face buttons as one ("face"); the editor moves each on its own, so
     * the group's place and size are written out per button first.
     */
    private void bakeFace() {
        final float[] face = custom.get("face");
        if (face == null || getWidth() == 0) return;
        for (String key : new String[] {"A", "B", "X", "Y"}) {
            if (custom.containsKey(key)) continue;
            final Button b = button(bitOf(key));
            custom.put(key, new float[] {b.x / getWidth(), b.y / getHeight(), face[2]});
        }
        custom.remove("face");
        layoutControls(getWidth(), getHeight());
    }

    /** Lets go of everything, e.g. when the app loses focus or a menu opens. */
    void release() {
        pointerModes.clear();
        pointerBits.clear();
        cameraId = -1;
        removeCallbacks(cameraIdle);
        releaseStick(leftStick);
        releaseStick(rightStick);
        sendSticks();
        final boolean rosterPlaying = roster.stop(android.os.SystemClock.uptimeMillis());
        removeCallbacks(rosterTick);
        update(0);
        // A roster tap was still playing out with no finger down: update(0) changed nothing, so the game is told.
        if (rosterPlaying && listener != null) listener.onTouchInput(outBits(held));
    }

    private void releaseStick(Stick stick) {
        stick.finger = -1;
        stick.valueX = stick.valueY = 0f;
        stick.x = stick.homeX;
        stick.y = stick.homeY;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        final boolean tall = h > w;
        if (w > 0 && tall != portrait) {
            // A turn: the other orientation's layout comes in, and this one waits for the turn back.
            final String shown = layout();
            portrait = tall;
            final String next = otherLayout;
            otherLayout = shown;
            setLayout(next);  // lays the controls out
            return;
        }
        layoutControls(w, h);
    }

    @Override
    public WindowInsets onApplyWindowInsets(WindowInsets insets) {
        layoutControls(getWidth(), getHeight());
        return super.onApplyWindowInsets(insets);
    }

    private void layoutControls(int w, int h) {
        if (w == 0 || h == 0) return;
        // Keep the thumbs' controls clear of a camera cutout on either short edge.
        float left = 0, right = 0;
        final WindowInsets insets = getRootWindowInsets();
        if (insets != null && insets.getDisplayCutout() != null) {
            left = insets.getDisplayCutout().getSafeInsetLeft();
            right = insets.getDisplayCutout().getSafeInsetRight();
        }
        // Portrait: the picture is at the top (aurora's calculate_present_viewport_for_aspect: 5% down, or
        // centred when that is less) and the controls fill the area below it in three rows, the d-pad under
        // the left stick and the right stick under the face buttons. Landscape: the area is the whole screen.
        final boolean tall = h > w;
        final float pictureHeight = w / pictureAspect;
        final float areaTop = tall ? Math.min((h - pictureHeight) / 2f, Math.round(h * 0.05f)) + pictureHeight : 0f;
        final float area = h - areaTop;
        final float u = tall ? Math.min(w, area / 1.1f) : h;  // everything scales with the short side
        final float leftEdge = left + 0.03f * u, rightEdge = w - right - 0.03f * u;
        final float midY = tall ? areaTop + 0.36f * area : 0.50f * u;
        final float lowY = tall ? areaTop + 0.70f * area : 0.80f * u;

        leftStick.r = 0.16f * u;
        leftStick.x = leftEdge + 0.04f * u + leftStick.r;
        leftStick.y = midY;
        padR = 0.13f * u;
        padX = tall ? leftStick.x : leftStick.x + 0.34f * u;
        padY = lowY;

        // The diamond, as on the controller: A right, B bottom, X top, Y left.
        final float fx = rightEdge - 0.19f * u, fy = midY, face = 0.115f * u, faceR = 0.07f * u;
        place(A, fx + face, fy, faceR);
        place(B, fx, fy + face, faceR);
        place(X, fx, fy - face, faceR);
        place(Y, fx - face, fy, faceR);
        // Guard + skill, up and left of the diamond between Y and X.
        place(GUARD_SKILL, fx - 1.17f * face, fy - 1.17f * face, 0.052f * u);
        // Switch character, down and left of the diamond between Y and B.
        place(SWITCH_CHAR, fx - 1.17f * face, fy + 1.17f * face, 0.052f * u);
        rightStick.r = 0.115f * u;
        rightStick.x = tall ? fx : fx - 0.34f * u;
        rightStick.y = lowY;
        // Lock target, up and left of the right stick (R3 on a gamepad).
        place(LOCK, rightStick.x - 0.16f * u, rightStick.y - 0.15f * u, 0.042f * u);
        // Roster characters: 固有技・改 and Ganti 固有奥義 left of the diamond, beyond □ (above and below its middle);
        // the select's page back / next at the top centre, between the shoulders.
        place(KAI, fx - 2.3f * face, fy - 0.6f * face, 0.052f * u);
        place(OUGI_SWITCH, fx - 2.3f * face, fy + 0.6f * face, 0.052f * u);
        final float pageGap = (tall ? 0.085f : 0.11f) * u;
        place(PAGE_BACK, w / 2f - pageGap, areaTop + 0.13f * u, 0.055f * u);
        place(PAGE_NEXT, w / 2f + pageGap, areaTop + 0.13f * u, 0.055f * u);

        if (style == STYLE_CLASSIC) {
            // Pills along the top corners.
            final float pillY = areaTop + 0.085f * u, pillWidth = 0.085f * u, pillR = pillWidth / TouchIcons.PILL_RATIO,
                    gap = 0.02f * u;
            placePill(L, leftEdge + pillWidth, pillY, pillR, pillWidth);
            placePill(ZL, leftEdge + 3 * pillWidth + gap, pillY, pillR, pillWidth);
            placePill(R, rightEdge - pillWidth, pillY, pillR, pillWidth);
            placePill(ZR, rightEdge - 3 * pillWidth - gap, pillY, pillR, pillWidth);
        } else {
            // Round, along the top corners, low enough for their letter badge to show.
            final float shoulderR = 0.062f * u, shoulderY = areaTop + 0.13f * u, shoulderGap = 0.04f * u;
            place(L, leftEdge + 0.01f * u + shoulderR, shoulderY, shoulderR);
            place(ZL, leftEdge + 0.01f * u + 3 * shoulderR + shoulderGap, shoulderY, shoulderR);
            place(R, rightEdge - 0.01f * u - shoulderR, shoulderY, shoulderR);
            place(ZR, rightEdge - 0.01f * u - 3 * shoulderR - shoulderGap, shoulderY, shoulderR);
        }

        // -, the gear and + in one row at the bottom centre, the gear in the middle. HOME is not drawn
        // (Utage's Wii HOME Menu cannot run here); it sits under the gear, hidden and never hit.
        final float centreY = tall ? areaTop + 0.92f * area : 0.925f * u, centreR = 0.042f * u,
                centreGap = 0.125f * u;
        place(MINUS, w / 2f - centreGap, centreY, centreR);
        place(MENU, w / 2f, centreY, centreR);
        place(HOME, w / 2f, centreY, centreR);
        place(PLUS, w / 2f + centreGap, centreY, centreR);
        // Camera zoom, one step right of +.
        place(ZOOM, w / 2f + 2f * centreGap, centreY, centreR);
        // The REC badge, small in the top right corner (where it sat before it could be moved).
        final float recR = 0.025f * u, recHalf = 3.4f * recR;
        placePill(REC, w - right - 0.015f * u - recHalf, 0.015f * u + recR, recR, recHalf);

        final float[] group = custom.get("face");
        if (group != null) transformFace(group[0] * w, group[1] * h, group[2], fx, fy);
        for (java.util.Map.Entry<String, float[]> e : custom.entrySet()) {
            if (e.getKey().equals("face")) continue;
            final float[] v = e.getValue();
            transform(e.getKey(), v[0] * w, v[1] * h, v[2]);
        }
        for (Stick stick : new Stick[] {leftStick, rightStick}) {
            stick.homeX = stick.x;
            stick.homeY = stick.y;
        }
        measureFace();
        excludeSystemGestures();
        checkSkinSizes();
        invalidate();
    }

    /** faceX, faceY, faceSpread: the centre and half extent of the four face buttons, wherever they are. */
    private void measureFace() {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        for (int bit : new int[] {A, B, X, Y}) {
            final Button b = button(bit);
            minX = Math.min(minX, b.x - b.r);
            maxX = Math.max(maxX, b.x + b.r);
            minY = Math.min(minY, b.y - b.r);
            maxY = Math.max(maxY, b.y + b.r);
        }
        faceX = (minX + maxX) / 2f;
        faceY = (minY + maxY) / 2f;
        faceSpread = Math.max(maxX - minX, maxY - minY) / 2f;
    }

    /**
     * A thumb on a stick near the screen's edge otherwise starts the system's back gesture, which
     * cancels every touch: the stick dropped out mid-move. Android honours 200 dp per edge.
     */
    private void excludeSystemGestures() {
        final float limit = 200f * getResources().getDisplayMetrics().density;
        final java.util.List<android.graphics.Rect> rects = new java.util.ArrayList<>();
        final float lh = Math.min(limit, leftStick.r * 3f) / 2f;
        if (shown("lstick")) rects.add(new android.graphics.Rect(0, Math.round(leftStick.homeY - lh),
            Math.round(leftStick.homeX + leftStick.r * 1.4f), Math.round(leftStick.homeY + lh)));
        final float rh = Math.min(limit, faceSpread * 2.4f) / 2f;
        if (shown("A") || shown("B") || shown("X") || shown("Y")) rects.add(new android.graphics.Rect(Math.round(faceX - faceSpread * 1.6f), Math.round(faceY - rh),
            getWidth(), Math.round(faceY + rh)));
        setSystemGestureExclusionRects(rects);
    }

    private Button button(int bit) {
        for (Button b : buttons) {
            if (b.bit == bit) return b;
        }
        throw new IllegalArgumentException("no button " + bit);
    }

    private static int bitOf(String key) {
        switch (key) {
            case "A": return A;
            case "B": return B;
            case "X": return X;
            case "Y": return Y;
            case "L": return L;
            case "ZL": return ZL;
            case "R": return R;
            case "ZR": return ZR;
            case "LX": return GUARD_SKILL;
            case "LB": return SWITCH_CHAR;
            case "minus": return MINUS;
            case "home": return HOME;
            case "plus": return PLUS;
            case "menu": return MENU;
            case "zoom": return ZOOM;
            case "lock": return LOCK;
            case "rec": return REC;
            case "ougi_switch": return OUGI_SWITCH;
            case "kai": return KAI;
            case "page_back": return PAGE_BACK;
            case "page_next": return PAGE_NEXT;
            default: return 0;
        }
    }

    /** {centre x, centre y, radius} of an element as laid out now. */
    float[] bounds(String key) {
        switch (key) {
            case "lstick": return new float[] {leftStick.homeX, leftStick.homeY, leftStick.r};
            case "rstick": return new float[] {rightStick.homeX, rightStick.homeY, rightStick.r};
            case "pad": return new float[] {padX, padY, padR};
            default: {
                final Button b = button(bitOf(key));
                return new float[] {b.x, b.y, Math.max(b.r, b.halfWidth)};
            }
        }
    }

    /** What to know when this control is switched off, for the editor and the list in the settings. */
    static String offNote(String key) {
        switch (key) {
            case "menu": return Tr.t("The menu still opens with the phone's Back, or with a finger held for a second where the gear was.");
            case "rec": return Tr.t("Stop a recording from the menu then.");
            case "lstick": return Tr.t("A thumb on the empty left side moves nothing then either.");
            default: return Tr.t("Its place counts as empty screen. Switch it on again here, or in Controls > Controls Shown.");
        }
    }

    /** The name the editor shows for an element. */
    static String nameOf(String key) {
        switch (key) {
            case "lstick": return Tr.t("Left Stick");
            case "rstick": return Tr.t("Right Stick");
            case "pad": return Tr.t("D-Pad");
            case "A": return "○ · BASARA";
            case "B": return "× · " + Tr.t("Jump");
            case "X": return "△ · " + Tr.t("Skill 1") + " (" + Tr.t("stick + △: Skill 2") + ")";
            case "Y": return "□ · " + Tr.t("Attack");
            case "L": return "L1 · " + Tr.t("Guard");
            case "ZL": return "L2 · " + Tr.t("Boost / Drive");
            case "R": return "R1 · " + Tr.t("Skill 3") + " (□ + △)";
            case "ZR": return "R2 · Ougi";
            case "LX": return "L1+△ · " + Tr.t("Skill 4");
            case "LB": return "L1+× · " + Tr.t("Switch character");
            case "minus": return "SELECT · " + Tr.t("Taunt") + " / Assist";
            case "plus": return "START";
            case "home": return "HOME";
            case "zoom": return Tr.t("Camera zoom");
            case "lock": return Tr.t("Lock target");
            case "rec": return Tr.t("Recording badge");
            case "ougi_switch": return "L1+R2 · " + Tr.t("Next Ougi");
            case "kai": return "L1+□ · " + Tr.t("Skill Kai");
            case "page_back": return "L2 · " + Tr.t("Previous page");
            case "page_next": return "R2 · " + Tr.t("Next page");
            default: return Tr.t("Menu");
        }
    }

    /** Moves an element's centre to (x, y) and multiplies its size by scale (from the default). */
    private void transform(String key, float x, float y, float scale) {
        switch (key) {
            case "lstick": leftStick.x = x; leftStick.y = y; leftStick.r *= scale; break;
            case "rstick": rightStick.x = x; rightStick.y = y; rightStick.r *= scale; break;
            case "pad": padX = x; padY = y; padR *= scale; break;
            default: {
                final int bit = bitOf(key);
                if (bit == 0) return;
                final Button b = button(bit);
                b.x = x;
                b.y = y;
                b.r *= scale;
                b.halfWidth *= scale;
            }
        }
    }

    /** An older layout's face group: the diamond moved to (x, y) and scaled about its centre. */
    private void transformFace(float x, float y, float scale, float cx, float cy) {
        for (int bit : new int[] {A, B, X, Y}) {
            final Button b = button(bit);
            b.x = x + (b.x - cx) * scale;
            b.y = y + (b.y - cy) * scale;
            b.r *= scale;
            b.halfWidth *= scale;
        }
    }

    private String elementAt(float x, float y) {
        String best = null;
        float bestDistance = Float.MAX_VALUE;
        for (String key : ELEMENTS) {
            if (key.equals("rstick") && !rightStickShown()) continue;
            if (key.equals("lock") && !lockShown) continue;
            final float[] b = bounds(key);
            final float reach = Math.max(b[2] * 1.15f, 0.06f * getHeight());  // small ones stay easy to grab
            final float d = (float) Math.hypot(x - b[0], y - b[1]);
            if (d <= reach && d / reach < bestDistance) {
                best = key;
                bestDistance = d / reach;
            }
        }
        return best;
    }

    String selected() { return selected; }

    float scaleOf(String key) {
        final float[] v = custom.get(key);
        return v != null ? v[2] : 1f;
    }

    /** Sets one element's size (a multiple of its default), keeping its centre. */
    void setScale(String key, float scale) {
        final float[] b = bounds(key);
        custom.put(key, new float[] {b[0] / getWidth(), b[1] / getHeight(), clampScale(scale)});
        layoutControls(getWidth(), getHeight());
    }

    /** Remembers every size, so scaleAll can scale them together from there. */
    void beginScaleAll() {
        scaleSnapshot.clear();
        for (String key : ELEMENTS) scaleSnapshot.put(key, scaleOf(key));
    }

    /** Every element at its size from beginScaleAll times `factor`, each kept within the limits. */
    void scaleAll(float factor) {
        if (scaleSnapshot.isEmpty()) beginScaleAll();
        for (String key : ELEMENTS) {
            final float[] b = bounds(key);
            custom.put(key, new float[] {b[0] / getWidth(), b[1] / getHeight(), clampScale(scaleSnapshot.get(key) * factor)});
        }
        layoutControls(getWidth(), getHeight());
    }

    /** Back to the default place and size, and switched on: one element, or all of them (null). */
    void resetElement(String key) {
        if (key == null) {
            custom.clear();
            off.clear();
        } else {
            custom.remove(key);
            off.remove(key);
        }
        layoutControls(getWidth(), getHeight());
    }

    private void select(String key) {
        if (key == null ? selected == null : key.equals(selected)) return;
        selected = key;
        invalidate();
        if (editListener != null) editListener.onEditSelect(key);
    }

    private void editTouch(MotionEvent e) {
        final int action = e.getActionMasked();
        final float snap = 0.018f * getHeight();
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            final int i = e.getActionIndex();
            final float x = e.getX(i), y = e.getY(i);
            if (editFinger >= 0) {
                // A second finger on a held control: pinch to resize it.
                if (pinchFinger < 0 && selected != null) {
                    final int j = e.findPointerIndex(editFinger);
                    if (j >= 0) {
                        pinchFinger = e.getPointerId(i);
                        pinchStartDistance = Math.max(1f, (float) Math.hypot(x - e.getX(j), y - e.getY(j)));
                        pinchStartScale = scaleOf(selected);
                    }
                }
                return;
            }
            final String hit = elementAt(x, y);
            select(hit);
            if (hit != null) {
                final float[] b = bounds(hit);
                editFinger = e.getPointerId(i);
                grabDx = b[0] - x;
                grabDy = b[1] - y;
                if (editListener != null) editListener.onEditDrag(true);
                if (haptics) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            }
        } else if (action == MotionEvent.ACTION_MOVE && editFinger >= 0 && selected != null) {
            final int i = e.findPointerIndex(editFinger);
            if (i < 0) return;
            if (pinchFinger >= 0) {
                final int j = e.findPointerIndex(pinchFinger);
                if (j < 0) return;
                final float distance = (float) Math.hypot(e.getX(i) - e.getX(j), e.getY(i) - e.getY(j));
                setScale(selected, pinchStartScale * distance / pinchStartDistance);
                if (editListener != null) editListener.onEditScaled(selected);
                return;
            }
            float x = Math.max(0f, Math.min(getWidth(), e.getX(i) + grabDx));
            float y = Math.max(0f, Math.min(getHeight(), e.getY(i) + grabDy));
            // Snap to the screen's centre lines and to the other controls' centres.
            guideX = guideY = Float.NaN;
            float bestX = snap, bestY = snap;
            if (Math.abs(x - getWidth() / 2f) < bestX) { bestX = Math.abs(x - getWidth() / 2f); guideX = getWidth() / 2f; }
            if (Math.abs(y - getHeight() / 2f) < bestY) { bestY = Math.abs(y - getHeight() / 2f); guideY = getHeight() / 2f; }
            for (String key : ELEMENTS) {
                if (key.equals(selected)) continue;
                final float[] o = bounds(key);
                if (Math.abs(x - o[0]) < bestX) { bestX = Math.abs(x - o[0]); guideX = o[0]; }
                if (Math.abs(y - o[1]) < bestY) { bestY = Math.abs(y - o[1]); guideY = o[1]; }
            }
            if (!Float.isNaN(guideX)) x = guideX;
            if (!Float.isNaN(guideY)) y = guideY;
            custom.put(selected, new float[] {x / getWidth(), y / getHeight(), scaleOf(selected)});
            layoutControls(getWidth(), getHeight());
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP
                || action == MotionEvent.ACTION_CANCEL) {
            final int id = e.getPointerId(e.getActionIndex());
            if (action == MotionEvent.ACTION_CANCEL || id == editFinger || id == pinchFinger) {
                final boolean wasActive = editFinger >= 0;
                editFinger = pinchFinger = -1;
                guideX = guideY = Float.NaN;
                invalidate();
                if (wasActive && editListener != null) editListener.onEditDrag(false);
            }
        }
    }

    private void place(int bit, float x, float y, float r) {
        final Button b = button(bit);
        b.x = x;
        b.y = y;
        b.r = r;
        b.halfWidth = r;
    }

    private void placePill(int bit, float x, float y, float r, float halfWidth) {
        place(bit, x, y, r);
        button(bit).halfWidth = halfWidth;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (editing) {
            editTouch(e);
            return true;
        }
        final int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_CANCEL) {
            endDrag(e.getX(), e.getY());
            gearFinger = -1;
            zoomFinger = -1;
            lockFinger = -1;
            hiddenGearFinger = -1;
            removeCallbacks(hiddenGear);
            if (recFinger >= 0) endRec();
            release();
            return true;
        }
        watchHiddenGear(e, action);
        // The gear works in every mode (game menus, controls hidden); its finger does nothing else.
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && gearFinger < 0
                && shown("menu") && button(MENU).hit(e.getX(e.getActionIndex()), e.getY(e.getActionIndex()))) {
            gearFinger = e.getPointerId(e.getActionIndex());
            if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            invalidate();
            return true;
        }
        if (gearFinger >= 0 && e.getPointerId(e.getActionIndex()) == gearFinger
                && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)) {
            final int i = e.getActionIndex();
            gearFinger = -1;
            invalidate();
            if (button(MENU).hit(e.getX(i), e.getY(i)) && listener != null) listener.onMenu();
            return true;
        }
        // The REC badge while recording, in every mode. A tap stops the recording; held still for a long
        // press, the badge follows the finger and stays where it is let go (saved with the layout), and
        // that lift is no tap. Its finger does nothing else.
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && recFinger < 0
                && recordMs >= 0 && shown("rec") && button(REC).hit(e.getX(e.getActionIndex()), e.getY(e.getActionIndex()))) {
            final int i = e.getActionIndex();
            final Button b = button(REC);
            recFinger = e.getPointerId(i);
            recDragging = false;
            recDownX = e.getX(i);
            recDownY = e.getY(i);
            recGrabDx = b.x - recDownX;
            recGrabDy = b.y - recDownY;
            postDelayed(recLongPress, ViewConfiguration.getLongPressTimeout());
            invalidate();
            return true;
        }
        if (recFinger >= 0) {
            if (action == MotionEvent.ACTION_MOVE) {
                final int i = e.findPointerIndex(recFinger);
                if (i >= 0) moveRec(e.getX(i), e.getY(i));  // the other fingers carry on below
            } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                    && e.getPointerId(e.getActionIndex()) == recFinger) {
                final int i = e.getActionIndex();
                final boolean tap = !recDragging && button(REC).hit(e.getX(i), e.getY(i));
                endRec();
                if (tap && listener != null) listener.onRecordTap();
                return true;
            }
        }
        // The zoom button, while the controls show: its finger does nothing else either.
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && zoomFinger < 0
                && showsControls() && shown("zoom") && button(ZOOM).hit(e.getX(e.getActionIndex()), e.getY(e.getActionIndex()))) {
            zoomFinger = e.getPointerId(e.getActionIndex());
            if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            invalidate();
            return true;
        }
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && lockFinger < 0
                && showsControls() && lockShown && shown("lock") && button(LOCK).hit(e.getX(e.getActionIndex()), e.getY(e.getActionIndex()))) {
            lockFinger = e.getPointerId(e.getActionIndex());
            if (haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            invalidate();
            return true;
        }
        if (lockFinger >= 0 && e.getPointerId(e.getActionIndex()) == lockFinger
                && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)) {
            final int i = e.getActionIndex();
            lockFinger = -1;
            invalidate();
            if (button(LOCK).hit(e.getX(i), e.getY(i)) && listener != null) listener.onLock();
            return true;
        }
        if (zoomFinger >= 0 && e.getPointerId(e.getActionIndex()) == zoomFinger
                && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)) {
            final int i = e.getActionIndex();
            zoomFinger = -1;
            invalidate();
            if (button(ZOOM).hit(e.getX(i), e.getY(i)) && listener != null) listener.onZoom();
            return true;
        }
        if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) {
            final int i = e.getActionIndex();
            tapStarts.put(e.getPointerId(i), new float[] {e.getX(i), e.getY(i)});
            tapTimes.put(e.getPointerId(i), e.getEventTime());
            press(e.getPointerId(i), e.getX(i), e.getY(i));
            if (menuMode && dragId < 0) {
                dragId = e.getPointerId(i);
                sendPointer(e.getX(i), e.getY(i), true);
            }
        } else if (action == MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < e.getPointerCount(); ++i) {
                slide(e.getPointerId(i), e.getX(i), e.getY(i));
                if (e.getPointerId(i) == dragId) sendPointer(e.getX(i), e.getY(i), true);
            }
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP) {
            final int i = e.getActionIndex();
            final int id = e.getPointerId(i);
            if (id == dragId) endDrag(e.getX(i), e.getY(i));
            final float[] start = tapStarts.get(id);
            // Taps go to the game on its menus, and anywhere off the controller otherwise.
            final boolean tappable = menuMode || freeTaps.get(id, false);
            if (tappable && start != null && listener != null
                    && Math.hypot(e.getX(i) - start[0], e.getY(i) - start[1]) < 0.06f * getHeight()
                    && e.getEventTime() - tapTimes.get(id) < 800 && getWidth() > 0 && getHeight() > 0) {
                listener.onTap(e.getX(i) / getWidth(), e.getY(i) / getHeight());
            }
            tapStarts.remove(id);
            tapTimes.delete(id);
            freeTaps.delete(id);
            final int mode = pointerModes.get(id, 0);
            if (mode == MODE_CAMERA) {
                endCamera();
            } else if (mode == MODE_STICK_L || mode == MODE_STICK_R) {
                releaseStick(mode == MODE_STICK_L ? leftStick : rightStick);
                sendSticks();
                invalidate();
            }
            pointerModes.delete(id);
            pointerBits.delete(id);
        }
        int combined = 0;
        for (int i = 0; i < pointerBits.size(); ++i) {
            combined |= pointerBits.valueAt(i);
        }
        update(combined);
        return true;
    }

    /** How long a finger rests on the switched-off gear's place to open the menu. */
    private static final long HIDDEN_GEAR_MS = 1000;
    private int hiddenGearFinger = -1;
    private float hiddenGearX, hiddenGearY;
    private final Runnable hiddenGear = () -> {
        hiddenGearFinger = -1;
        if (haptics) performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        if (listener != null) listener.onMenu();
    };

    /**
     * The gear can be switched off, and never locks the player out: Android's Back opens the menu (GameActivity), and so
     * does a finger that rests where the gear was. That finger does whatever it does on empty screen meanwhile.
     */
    private void watchHiddenGear(MotionEvent e, int action) {
        if (shown("menu")) return;
        if ((action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN) && hiddenGearFinger < 0) {
            final int i = e.getActionIndex();
            if (!button(MENU).hit(e.getX(i), e.getY(i))) return;
            hiddenGearFinger = e.getPointerId(i);
            hiddenGearX = e.getX(i);
            hiddenGearY = e.getY(i);
            postDelayed(hiddenGear, HIDDEN_GEAR_MS);
        } else if (hiddenGearFinger >= 0) {
            final int i = e.findPointerIndex(hiddenGearFinger);
            final boolean lifted = (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP)
                    && e.getPointerId(e.getActionIndex()) == hiddenGearFinger;
            if (i < 0 || lifted || Math.hypot(e.getX(i) - hiddenGearX, e.getY(i) - hiddenGearY) > touchSlop) {
                hiddenGearFinger = -1;
                removeCallbacks(hiddenGear);
            }
        }
    }

    private void sendPointer(float x, float y, boolean held) {
        if (listener != null && getWidth() > 0 && getHeight() > 0) {
            listener.onPointer(x / getWidth(), y / getHeight(), held);
        }
    }

    private void endDrag(float x, float y) {
        if (dragId >= 0) {
            dragId = -1;
            sendPointer(x, y, false);
        }
    }

    /** The finger on the REC badge moved: before the long press, too far cancels it; after, the badge follows. */
    private void moveRec(float x, float y) {
        if (!recDragging) {
            if (Math.hypot(x - recDownX, y - recDownY) > touchSlop) removeCallbacks(recLongPress);
            return;
        }
        final Button b = button(REC);
        final float cx = Math.max(b.halfWidth, Math.min(getWidth() - b.halfWidth, x + recGrabDx));
        final float cy = Math.max(b.r, Math.min(getHeight() - b.r, y + recGrabDy));
        custom.put("rec", new float[] {cx / getWidth(), cy / getHeight(), scaleOf("rec")});
        layoutControls(getWidth(), getHeight());
    }

    /** The finger on the REC badge lifted (or the recording ended under it): a moved badge is saved. */
    private void endRec() {
        removeCallbacks(recLongPress);
        final boolean moved = recDragging;
        recFinger = -1;
        recDragging = false;
        invalidate();
        if (moved && listener != null) listener.onLayoutChanged();
    }

    private void press(int id, float x, float y) {
        if (onStick(leftStick, x, y)) {
            pointerModes.put(id, MODE_STICK_L);
            leftStick.finger = id;
            steer(leftStick, x, y);
        } else if (rightStickShown() && onStick(rightStick, x, y)) {
            pointerModes.put(id, MODE_STICK_R);
            rightStick.finger = id;
            steer(rightStick, x, y);
        } else if (onPad(x, y)) {
            pointerModes.put(id, MODE_PAD);
            pointerBits.put(id, padDirection(x, y));
        } else if (buttonsAt(x, y) == 0 && inLeftStickZone(x, y)) {
            // Floating left stick: a thumb that misses the drawn stick still moves, centred where it
            // landed, so a sloppy grab neither does nothing nor jumps straight to the rim.
            pointerModes.put(id, MODE_STICK_L);
            leftStick.finger = id;
            leftStick.x = x;
            leftStick.y = y;
            steer(leftStick, x, y);
        } else if (buttonsAt(x, y) == 0 && inCameraZone(x, y)) {
            // Drag to look: the right stick follows the finger's speed, in the finger's direction
            // (right turns right, up looks up). A tap that does not move still reaches the game.
            pointerModes.put(id, MODE_CAMERA);
            cameraId = id;
            cameraLastX = x;
            cameraLastY = y;
            cameraLastTime = android.os.SystemClock.uptimeMillis();
            freeTaps.put(id, true);
        } else {
            pointerModes.put(id, MODE_BUTTONS);
            pointerBits.put(id, buttonsAt(x, y));
            if (buttonsAt(x, y) == 0) freeTaps.put(id, true);
        }
    }

    /** The empty left side under the shoulder buttons, where a thumb grabs the left stick. */
    private boolean inLeftStickZone(float x, float y) {
        return !fixedStick && shown("lstick") && showsControls() && leftStick.finger < 0 && x < getWidth() * 0.4f && y > getHeight() * 0.22f;
    }

    /** The empty right side, where a drag turns the camera (the right stick when not held). */
    private boolean inCameraZone(float x, float y) {
        return touchCamera && showsControls() && cameraId < 0 && rightStick.finger < 0
            && x >= getWidth() * 0.4f && y > getHeight() * 0.22f;
    }

    private int cameraId = -1;
    private float cameraLastX, cameraLastY;
    private long cameraLastTime;
    private final Runnable cameraIdle = () -> {
        if (rightStick.finger < 0 && (rightStick.valueX != 0f || rightStick.valueY != 0f)) {
            rightStick.valueX = rightStick.valueY = 0f;
            sendSticks();
        }
    };

    private void dragCamera(float x, float y) {
        final long now = android.os.SystemClock.uptimeMillis();
        final long dt = now - cameraLastTime;
        final float h = getHeight();
        if (dt <= 0 || h <= 0 || rightStick.finger >= 0) return;
        final float scale = 1000f * cameraGain / (dt * h * CAMERA_FULL_SPEED);
        final float dx = invertCamera ? cameraLastX - x : x - cameraLastX;
        final float vx = camAxis(dx * scale);
        final float vy = camAxis((y - cameraLastY) * scale);
        cameraLastX = x;
        cameraLastY = y;
        cameraLastTime = now;
        rightStick.valueX = vx;
        rightStick.valueY = vy;
        sendSticks();
        removeCallbacks(cameraIdle);
        postDelayed(cameraIdle, CAMERA_IDLE_MS);
    }

    private void endCamera() {
        cameraId = -1;
        removeCallbacks(cameraIdle);
        cameraIdle.run();
    }

    /**
     * The game's camera is not analog: a right stick below about 0.65 does not turn it, and 0.7 to 1
     * all turn it at one speed (above 1 the value wraps and turns it the wrong way). So any real drag
     * gives a full tilt.
     */
    private static float camAxis(float v) {
        if (Math.abs(v) < CAMERA_DEADZONE) return 0f;
        return v < 0f ? -1f : 1f;
    }

    private void slide(int id, float x, float y) {
        final int mode = pointerModes.get(id, 0);
        if (mode == MODE_CAMERA) {
            dragCamera(x, y);
        } else if (mode == MODE_STICK_L) {
            steer(leftStick, x, y);
        } else if (mode == MODE_STICK_R) {
            steer(rightStick, x, y);
        } else if (mode == MODE_PAD) {
            pointerBits.put(id, padDirection(x, y));
        } else if (mode == MODE_BUTTONS) {
            if (onPad(x, y)) {
                pointerModes.put(id, MODE_PAD);
                pointerBits.put(id, padDirection(x, y));
            } else {
                // A thumb drifting off a held button keeps holding it until lifted; sliding onto
                // other buttons still switches to them.
                final int bits = buttonsAt(x, y);
                if (bits != 0) pointerBits.put(id, bits);
            }
        }
    }

    private boolean onStick(Stick stick, float x, float y) {
        if (!showsControls() || stick.finger >= 0 || !shown(stick == leftStick ? "lstick" : "rstick")) return false;
        final float dx = x - stick.x, dy = y - stick.y, reach = stick.r * 1.35f;
        return dx * dx + dy * dy <= reach * reach;
    }

    /**
     * Full tilt at STICK_FULL_TILT of the radius; the knob follows the finger out to the rim. The
     * middle is a small dead zone, and the tilt starts from 0 at its edge instead of jumping.
     */
    private void steer(Stick stick, float x, float y) {
        final float reach = stick.r * STICK_FULL_TILT;
        float nx = (x - stick.x) / reach, ny = (y - stick.y) / reach;
        final float length = (float) Math.hypot(nx, ny);
        if (length < STICK_DEAD_ZONE) {
            nx = ny = 0f;
        } else {
            final float tilt = Math.min(1f, (length - STICK_DEAD_ZONE) / (1f - STICK_DEAD_ZONE));
            nx = nx / length * tilt;
            ny = ny / length * tilt;
        }
        if (nx == stick.valueX && ny == stick.valueY) return;
        stick.valueX = nx;
        stick.valueY = ny;
        sendSticks();
        invalidate();
        if (stick == leftStick && nx != 0f) hintNames();
    }

    private void sendSticks() {
        if (listener != null) {
            // Invert Camera reverses the right stick on both axes while it is held (a camera drag
            // already applies it to the values it sets).
            final float flip = invertCamera && rightStick.finger >= 0 ? -1f : 1f;
            listener.onTouchSticks(leftStick.valueX, -leftStick.valueY, flip * rightStick.valueX,
                    -flip * rightStick.valueY);
        }
    }

    private boolean onPad(float x, float y) {
        if (!showsControls() || !shown("pad")) return false;
        final float dx = x - padX, dy = y - padY, reach = padR * 1.2f;
        return dx * dx + dy * dy <= reach * reach;
    }

    /** Every button under the point (neighbours overlap on their seam). */
    private int buttonsAt(float x, float y) {
        if (!showsControls()) return 0;
        int bits = 0;
        for (Button b : buttons) {
            if (b.bit != MENU && b.bit != HOME && b.bit != ZOOM && b.bit != LOCK && b.bit != REC && shown(b.key)
                    && b.hit(x, y) && (!isRoster(b.bit) || rosterShown(b.bit))) {
                bits |= b.bit;
            }
        }
        return bits;
    }

    /** Eight-way: a direction counts within 67.5 degrees of its axis, so diagonals press two. */
    private int padDirection(float x, float y) {
        final float dx = x - padX, dy = y - padY;
        if (dx * dx + dy * dy < (0.22f * padR) * (0.22f * padR)) return 0;
        int bits = 0;
        final float slope = 0.4142136f;  // tan(22.5 degrees)
        if (Math.abs(dx) >= slope * Math.abs(dy)) bits |= dx < 0 ? LEFT : RIGHT;
        if (Math.abs(dy) >= slope * Math.abs(dx)) bits |= dy < 0 ? UP : DOWN;
        return bits;
    }

    // Skill 4 (the L + X button): the game reads it as X pressed while guard (L) is already held, so
    // pressed in the same frame it often came out as a guard alone. X follows L a few frames later.
    private static final long SKILL4_X_DELAY_MS = 50;
    private long skill4XAt;
    private final Runnable skill4X = () -> {
        if (listener != null) listener.onTouchInput(outBits(held));
    };
    // Switch character the same way: L1 held, then x a few frames later.
    private long switchBAt;

    /** What the game gets for the buttons held: Skill 4's X and Switch character's x wait for L. */
    private int outBits(int bits) {
        final long now = android.os.SystemClock.uptimeMillis();
        int out = gameBits(now < skill4XAt ? bits & ~X : bits);
        if ((bits & SWITCH_CHAR) != 0) out |= L | (now < switchBAt ? 0 : B);
        out |= roster.out(bits, now);
        return out & NATIVE_MASK;
    }

    private void update(int bits) {
        if (bits == held) return;
        final int pressed = bits & ~held;
        held = bits;
        if (pressed != 0 && haptics) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        }
        if ((pressed & GUARD_SKILL) == GUARD_SKILL) {
            skill4XAt = android.os.SystemClock.uptimeMillis() + SKILL4_X_DELAY_MS;
            removeCallbacks(skill4X);
            postDelayed(skill4X, SKILL4_X_DELAY_MS);
        }
        if ((pressed & SWITCH_CHAR) != 0) {
            switchBAt = android.os.SystemClock.uptimeMillis() + SKILL4_X_DELAY_MS;
            removeCallbacks(skill4X);
            postDelayed(skill4X, SKILL4_X_DELAY_MS);
        }
        if ((pressed & RosterButtons.ALL) != 0) pressRoster(pressed & RosterButtons.ALL);
        if (listener != null) {
            listener.onTouchInput(outBits(bits));
        }
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (!showsControls()) {
            // Only the gear, kept readable: the way back to the menu (and the REC badge while recording).
            drawOpacity = Math.max(opacity, 0.47f);
            icons.setOpacity(drawOpacity);
            if (shown("menu")) drawButton(canvas, button(MENU));
            if (recordMs >= 0 && shown("rec")) drawRec(canvas);
            return;
        }
        if (editing) drawEditBackdrop(canvas);
        // 0% hides the controls but they still work; the editor shows them faintly so they can be placed.
        drawOpacity = editing ? Math.max(opacity, 0.35f) : opacity;
        icons.setOpacity(drawOpacity);
        final float clear = drawOpacity;
        if (dim("lstick", clear)) drawStick(canvas, leftStick, "lstick_base", "lstick_knob");
        if (rightStickShown() && dim("rstick", clear)) drawStick(canvas, rightStick, "rstick_base", "rstick_knob");
        if (dim("pad", clear)) drawPad(canvas);
        // No HOME: Utage's Wii HOME Menu is a module this port cannot run (the runtime drops HOME too).
        for (Button b : buttons) {
            if (b.bit == HOME || b.bit == REC || (b.bit == LOCK && !lockShown)) continue;
            if (isRoster(b.bit) && !rosterShown(b.bit)) continue;
            if (!dim(b.key, clear)) continue;
            if (b.bit == MENU && !off.contains("menu") && drawOpacity < MENU_MIN_OPACITY) {
                // Under 25% the gear stays at 25%: the way to the menu (the phone's Back works as well).
                final float was = drawOpacity;
                drawOpacity = MENU_MIN_OPACITY;
                icons.setOpacity(MENU_MIN_OPACITY);
                drawButton(canvas, b);
                drawOpacity = was;
                icons.setOpacity(was);
                continue;
            }
            drawButton(canvas, b);
        }
        if (!editing && opacity >= 0.1f && (names || android.os.SystemClock.uptimeMillis() < namesUntil)) {
            for (Button b : buttons) {  // after all of them: a neighbour never covers a name
                if (b.bit == HOME || b.bit == REC || (b.bit == LOCK && !lockShown) || (isRoster(b.bit) && !rosterShown(b.bit))) continue;
                drawName(canvas, b);
            }
        }
        // The REC badge in the editor too, so it can be placed before a recording.
        if (editing || recordMs >= 0 && shown("rec")) drawRec(canvas);
        if (editing) drawEditMarks(canvas);
    }

    /** Sets how clear the control `key` is drawn; a switched-off one is a ghost. False: not at all. */
    private boolean dim(String key, float clear) {
        if (!shown(key)) return false;
        drawOpacity = off.contains(key) ? 0.4f * clear : clear;
        icons.setOpacity(drawOpacity);
        return true;
    }

    /**
     * The skin's picture for `id`, fitted into the halfW x halfH box around (cx, cy) keeping its shape:
     * its _pressed picture while held, else the icons' held look (a little smaller, clear) darkened. False
     * when the skin has no picture for this state: the vector icon is drawn instead.
     */
    private boolean drawPicture(Canvas canvas, String id, float cx, float cy, float halfW, float halfH, boolean down) {
        final Bitmap pressed = down ? skin.pressed(id) : null;
        final Bitmap bitmap = pressed != null ? pressed : skin.get(id);
        if (bitmap == null) return false;
        final boolean pressIn = down && pressed == null;
        final float k = Math.min(2f * halfW / bitmap.getWidth(), 2f * halfH / bitmap.getHeight()) * (pressIn ? 0.94f : 1f);
        final float w = bitmap.getWidth() * k / 2f, h = bitmap.getHeight() * k / 2f;
        pictureRect.set(cx - w, cy - h, cx + w, cy + h);
        picture.setAlpha(Math.round(255 * Math.min(1f, down && drawOpacity > 0f ? Math.max(drawOpacity, 0.95f) : drawOpacity)));
        picture.setColorFilter(pressIn ? HELD : null);
        canvas.drawBitmap(bitmap, null, pictureRect, picture);
        return true;
    }

    /** The skin has a picture for `id` in this state. */
    private boolean shows(String id, boolean down) {
        return skin.get(id) != null || (down && skin.pressed(id) != null);
    }

    /** A stick: the skin's base and knob where it has them (this stick's own first), the vector parts elsewhere. */
    private void drawStick(Canvas canvas, Stick stick, String ownBase, String ownKnob) {
        final boolean active = stick.finger >= 0;
        final String base = skin.has(ownBase) ? ownBase : "stick_base";
        final String knob = skin.has(ownKnob) ? ownKnob : "stick_knob";
        final boolean pictureBase = shows(base, active), pictureKnob = shows(knob, active);
        if (pictureBase) drawPicture(canvas, base, stick.x, stick.y, stick.r, stick.r, active);
        if (!pictureBase || !pictureKnob) {
            icons.stick(canvas, stick.x, stick.y, stick.r, stick.valueX, stick.valueY, active, !pictureBase, !pictureKnob);
        }
        if (pictureKnob) {
            final float travel = KNOB_TRAVEL * stick.r, half = KNOB_HALF * stick.r;
            drawPicture(canvas, knob, stick.x + stick.valueX * travel, stick.y + stick.valueY * travel, half, half, active);
        }
    }

    /**
     * The D-pad: the skin's whole picture (dpad) in place of the vector one, then each arrow's own picture
     * in its cell of a 3x3 grid over the pad's square. A held arrow without one is lit as the icons light it.
     */
    private void drawPad(Canvas canvas) {
        final int padHeld = held & (LEFT | RIGHT | UP | DOWN);
        int own = 0;  // the arrows with pictures: the vector pad leaves them out
        for (int i = 0; i < 4; ++i) if (shows(PAD_IDS[i], (padHeld & PAD_BITS[i]) != 0)) own |= PAD_BITS[i];
        final boolean heldPicture = padHeld != 0 && skin.pressed("dpad") != null;
        final boolean whole = shows("dpad", heldPicture);
        if (whole) drawPicture(canvas, "dpad", padX, padY, padR, padR, heldPicture);
        else if (style == STYLE_CLASSIC) icons.classicPad(canvas, padX, padY, padR, padHeld);
        else icons.pad(canvas, padX, padY, padR, padHeld, own);
        if (own == 0 && !whole) return;
        final float cell = padR / 3f;  // half a cell
        for (int i = 0; i < 4; ++i) {
            final boolean lit = (padHeld & PAD_BITS[i]) != 0;
            final float cx = padX + PAD_DIRS[i][0] * 2f * cell, cy = padY + PAD_DIRS[i][1] * 2f * cell;
            if ((own & PAD_BITS[i]) != 0) {
                drawPicture(canvas, PAD_IDS[i], cx, cy, cell, cell, lit);
            } else if (whole && lit && !heldPicture) {
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(Color.WHITE);
                fill.setAlpha(Math.round(255 * 0.28f * Math.max(drawOpacity, 0.95f)));
                canvas.drawCircle(cx, cy, 0.9f * cell, fill);
            }
        }
    }

    /**
     * The REC badge: a faint red pill with "● REC m:ss", or the skin's record picture with the time over
     * its right part. Outlined while a long press moves it.
     */
    private void drawRec(Canvas canvas) {
        final Button b = button(REC);
        final boolean down = recFinger >= 0;
        final float alpha = down ? 0.95f : REC_ALPHA;
        final float opacityNow = drawOpacity;
        drawOpacity = REC_ALPHA;
        final boolean own = drawPicture(canvas, "record", b.x, b.y, b.halfWidth, b.r, down);
        drawOpacity = opacityNow;
        final float k = down && !own ? 0.94f : 1f;  // the icons' held look
        final float hw = b.halfWidth * k, hh = b.r * k;
        if (own) {
            // Over the picture's right part (TouchSkins/README.txt: keep it plain), shadowed to stay readable.
            text.setTextSize(hh);
            final float width = text.measureText(recTime);
            if (width > 0.5f * hw) text.setTextSize(hh * 0.5f * hw / width);
            text.setColor(Color.WHITE);
            text.setAlpha(Math.round(255 * alpha));
            text.setShadowLayer(0.25f * hh, 0f, 0.08f * hh, Color.BLACK);
            canvas.drawText(recTime, b.x + 0.4f * hw, b.y - (text.descent() + text.ascent()) / 2f, text);
            text.clearShadowLayer();
        } else {
            rect.set(b.x - hw, b.y - hh, b.x + hw, b.y + hh);
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(0xFFB71C1C);
            fill.setAlpha(Math.round(255 * 0.5f * alpha));
            canvas.drawRoundRect(rect, hh, hh, fill);
            final String label = "● REC " + recTime;
            text.setTextSize(hh);
            final float width = text.measureText(label);
            if (width > 1.7f * hw) text.setTextSize(hh * 1.7f * hw / width);
            text.setColor(Color.WHITE);
            text.setAlpha(Math.round(255 * alpha));
            canvas.drawText(label, b.x, b.y - (text.descent() + text.ascent()) / 2f, text);
        }
        if (recDragging) {
            final float gap = 3f * getResources().getDisplayMetrics().density;
            stroke.setPathEffect(null);
            stroke.setStrokeWidth(gap * 0.7f);
            stroke.setColor(Color.WHITE);
            rect.set(b.x - hw - gap, b.y - hh - gap, b.x + hw + gap, b.y + hh + gap);
            canvas.drawRoundRect(rect, hh + gap, hh + gap, stroke);
        }
    }

    private void drawButton(Canvas canvas, Button b) {
        final boolean down = (held & b.bit) == b.bit || (b.bit == MENU && gearFinger >= 0)
                || (b.bit == ZOOM && zoomFinger >= 0) || (b.bit == LOCK && (lockFinger >= 0 || lockOn));
        if (drawPicture(canvas, b.skinId, b.x, b.y, Math.max(b.r, b.halfWidth), b.r, down)) return;
        // Swapped ○ and ×: each shows what it does now (its badge stays with its place).
        final Button look = swapCircleCross && (b.bit == A || b.bit == B) ? button(b.bit == A ? B : A) : b;
        if (style != STYLE_CLASSIC) {
            icons.button(canvas, look.bit, look.glyph, look.caption, b.letter, b.x, b.y, b.r, down, look.hot, b.small);
        } else if (b.halfWidth > b.r * 1.01f) {
            // PlayStation 3 and Xbox symbols: the symbol alone, no word under it.
            icons.classicPill(canvas, b.bit, letterOf(b), null, b.x, b.y, b.halfWidth, b.r, down, b.hot);
        } else if (b.small || b.bit == GUARD_SKILL || b.bit == SWITCH_CHAR || isRoster(b.bit)) {
            // System and macro buttons show their icon (SELECT, START, Skill 4, Switch character, the roster's), not a
            // word.
            icons.classicSystem(canvas, b.bit, letterOf(b), b.glyph, b.x, b.y, b.r, down);
        } else {
            final int seal = b.bit == A ? 1 : b.bit == B ? 2 : b.bit == X ? 3 : b.bit == Y ? 4 : 0;
            icons.classic(canvas, b.bit, letterOf(b), null, b.x, b.y, b.r, down, b.hot, seal);
        }
    }

    /** The paused game, dimmed, with a faint grid and the centre lines to line controls up against. */
    private void drawEditBackdrop(Canvas canvas) {
        final float w = getWidth(), h = getHeight();
        canvas.drawColor(Color.argb(150, 0, 0, 0));
        stroke.setPathEffect(null);
        stroke.setStrokeWidth(1f);
        stroke.setColor(Color.argb(18, 255, 255, 255));
        for (int i = 1; i < 10; ++i) {
            canvas.drawLine(w * i / 10f, 0, w * i / 10f, h, stroke);
            canvas.drawLine(0, h * i / 10f, w, h * i / 10f, stroke);
        }
        stroke.setColor(Color.argb(45, 255, 255, 255));
        canvas.drawLine(w / 2f, 0, w / 2f, h, stroke);
        canvas.drawLine(0, h / 2f, w, h / 2f, stroke);
    }

    /** Every control's grab area, the selected one outlined and named, and the snap guides. */
    private void drawEditMarks(Canvas canvas) {
        final float h = getHeight(), density = getResources().getDisplayMetrics().density;
        stroke.setPathEffect(dash);
        stroke.setStrokeWidth(1.2f * density);
        stroke.setColor(Color.argb(90, 255, 255, 255));
        for (String key : ELEMENTS) {
            if (key.equals(selected) || (key.equals("rstick") && !rightStickShown()) || (key.equals("lock") && !lockShown)) continue;
            final float[] b = bounds(key);
            canvas.drawCircle(b[0], b[1], b[2] * 1.12f, stroke);
        }
        // Switched off: a red stroke through the ghost.
        stroke.setPathEffect(null);
        stroke.setStrokeWidth(3f * density);
        stroke.setColor(0xFFE5484D);
        for (String key : off) {
            if (bitOf(key) == 0 && !key.equals("lstick") && !key.equals("rstick") && !key.equals("pad")
                    || (key.equals("rstick") && !rightStickShown()) || (key.equals("lock") && !lockShown)) continue;
            final float[] b = bounds(key);
            final float d = 0.71f * Math.min(b[2], button(L).r * 1.6f);
            canvas.drawLine(b[0] - d, b[1] + d, b[0] + d, b[1] - d, stroke);
        }
        stroke.setPathEffect(null);
        stroke.setColor(Color.argb(200, 255, 214, 102));
        stroke.setStrokeWidth(1.5f * density);
        if (!Float.isNaN(guideX)) canvas.drawLine(guideX, 0, guideX, h, stroke);
        if (!Float.isNaN(guideY)) canvas.drawLine(0, guideY, getWidth(), guideY, stroke);
        if (selected == null) return;
        final float[] b = bounds(selected);
        stroke.setColor(Color.WHITE);
        stroke.setStrokeWidth(2.5f * density);
        canvas.drawCircle(b[0], b[1], b[2] * 1.12f, stroke);
        // Its name and size in a tag above it (below it when it sits at the top).
        final String tag = nameOf(selected) + "  " + (off.contains(selected) ? Tr.t("Off") : Math.round(scaleOf(selected) * 100) + "%");
        text.setTextSize(12f * density);
        final float tw = text.measureText(tag) + 16f * density, th = 22f * density;
        float ty = b[1] - b[2] * 1.12f - 8f * density - th;
        if (ty < 4f * density) ty = b[1] + b[2] * 1.12f + 8f * density;
        final float tx = Math.max(4f * density, Math.min(getWidth() - tw - 4f * density, b[0] - tw / 2f));
        rect.set(tx, ty, tx + tw, ty + th);
        fill.setStyle(Paint.Style.FILL);
        fill.setColor(Color.argb(230, 14, 16, 20));
        canvas.drawRoundRect(rect, th / 2f, th / 2f, fill);
        text.setColor(Color.WHITE);
        canvas.drawText(tag, rect.centerX(), rect.centerY() - (text.descent() + text.ascent()) / 2f, text);
    }
}
