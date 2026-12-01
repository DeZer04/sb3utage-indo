package org.libsdl.app;

import java.io.FileDescriptor;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import android.content.Context;
import android.hardware.input.InputManager;
import android.hardware.lights.Light;
import android.hardware.lights.LightsRequest;
import android.hardware.lights.LightsManager;
import android.hardware.lights.LightState;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.system.Os;
import android.util.Log;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;


public class SDLControllerManager
{

    static native void nativeSetupJNI();

    static native void nativeAddJoystick(int device_id, String name, String desc,
                                                int vendor_id, int product_id,
                                                int button_mask,
                                                int naxes, int axis_mask, int nhats, boolean can_rumble, boolean has_rgb_led);
    static native void nativeRemoveJoystick(int device_id);
    static native void nativeAddHaptic(int device_id, String name);
    static native void nativeRemoveHaptic(int device_id);
    static public native boolean onNativePadDown(int device_id, int keycode);
    static public native boolean onNativePadUp(int device_id, int keycode);
    static native void onNativeJoy(int device_id, int axis,
                                          float value);
    static native void onNativeHat(int device_id, int hat_id,
                                          int x, int y);

    protected static SDLJoystickHandler mJoystickHandler;
    protected static SDLHapticHandler mHapticHandler;

    private static final String TAG = "SDLControllerManager";

    static void initialize() {
        if (mJoystickHandler == null) {
            mJoystickHandler = new SDLJoystickHandler();
        }

        if (mHapticHandler == null) {
            if (Build.VERSION.SDK_INT >= 31 /* Android 12.0 (S) */) {
                mHapticHandler = new SDLHapticHandler_API31();
            } else if (Build.VERSION.SDK_INT >= 26 /* Android 8.0 (O) */) {
                mHapticHandler = new SDLHapticHandler_API26();
            } else {
                mHapticHandler = new SDLHapticHandler();
            }
        }
    }

    // Joystick glue code, just a series of stubs that redirect to the SDLJoystickHandler instance
    static public boolean handleJoystickMotionEvent(MotionEvent event) {
        return mJoystickHandler.handleMotionEvent(event);
    }

    /**
     * This method is called by SDL using JNI: at SDL_InitJoysticks, then every 3 s from SDL_UpdateJoysticks
     * on the game thread and from a pad event of a device SDL does not know (UI thread), always with
     * SDL_LockJoysticks held. SB3Utage: after the first call it returns at once (SDLJoystickHandler).
     */
    static void pollInputDevices() {
        sJoysticksUp = true;  // SB3Utage: SDL's joystick list is up, the stand-in gamepad can be added
        mJoystickHandler.pollInputDevices();
    }

    /**
     * This method is called by SDL using JNI.
     */
    static void joystickSetLED(int device_id, int red, int green, int blue) {
        mJoystickHandler.setLED(device_id, red, green, blue);
    }

    /**
     * This method is called by SDL using JNI.
     */
    static void pollHapticDevices() {
        mHapticHandler.pollHapticDevices();
    }

    /**
     * This method is called by SDL using JNI.
     */
    static void hapticRun(int device_id, float intensity, int length) {
        mHapticHandler.run(device_id, intensity, length);
    }

    /**
     * This method is called by SDL using JNI.
     */
    static void hapticRumble(int device_id, float low_frequency_intensity, float high_frequency_intensity, int length) {
        mHapticHandler.rumble(device_id, low_frequency_intensity, high_frequency_intensity, length);
    }

    /**
     * This method is called by SDL using JNI.
     */
    static void hapticStop(int device_id)
    {
        mHapticHandler.stop(device_id);
    }

    // Check if a given device is considered a possible SDL joystick
    static public boolean isDeviceSDLJoystick(int deviceId) {
        InputDevice device = InputDevice.getDevice(deviceId);
        // We cannot use InputDevice.isVirtual before API 16, so let's accept
        // only nonnegative device ids (VIRTUAL_KEYBOARD equals -1)
        if ((device == null) || (deviceId < 0)) {
            return false;
        }
        int sources = device.getSources();

        /* This is called for every button press, so let's not spam the logs */
        /*
        if ((sources & InputDevice.SOURCE_CLASS_JOYSTICK) != 0) {
            Log.v(TAG, "Input device " + device.getName() + " has class joystick.");
        }
        if ((sources & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD) {
            Log.v(TAG, "Input device " + device.getName() + " is a dpad.");
        }
        if ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) {
            Log.v(TAG, "Input device " + device.getName() + " is a gamepad.");
        }
        */

        // SB3Utage: a joystick needs sticks, gamepad buttons, or a keyboard-mode pad's buttons; a D-pad source
        // alone no longer counts. The media-key part of a pad or of earphones ("GamePadPlus V3 Consumer
        // Control", "Glass5+ Consumer Control" in Infinix logs) has menu arrows and a select key, which SDL made
        // a gamepad: it sat in player 1's port, so the real pad worked in Gamepad Buttons but not in the game.
        // Such a part has no sticks. Some pads are one device under that name, sticks and all ("Gamepad
        // Consumer Control", 1949:0402, eight axes, on an OPPO A16): 1.0.7.1 left those out and the game never
        // saw them. Inside the phone it is things like a fingerprint sensor's swipe keys. Their keys still
        // reach the game as keyboard keys.
        final String name = device.getName();
        if (name != null && (name.endsWith("Consumer Control") || name.endsWith("System Control"))
                && (sources & InputDevice.SOURCE_CLASS_JOYSTICK) == 0) {
            return false;
        }
        return ((sources & InputDevice.SOURCE_CLASS_JOYSTICK) != 0 ||
                ((sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) ||
                isKeyboardOnlyPad(device)
        );
    }

    // SB3Utage: pads that Android lists only as a keyboard (cheap Bluetooth pads and PS3 clones in their
    // "Android" or keyboard mode) reached SDL as key presses, so the game never saw them. One is taken as a
    // joystick when it is external, not a typing keyboard, and has the gamepad face buttons (A/B) or the
    // generic BUTTON_1/2. hasKeys asks the system, and this runs for every key press, so the answer is kept
    // per device id (Android gives a reconnected device a new id).
    private static final android.util.SparseBooleanArray sKeyboardPads = new android.util.SparseBooleanArray();

    // SB3Utage: SDL drops a joystick whose name has one of its words for keyboards, mice, touchpads and laptops
    // (SDL_gamepad_blacklist_words) before it reaches the game. Linux splits a pad's HID collections into
    // devices with a suffix (" Keyboard", " Consumer Control"...) and Android merges them back under the first
    // name it saw: "Gamepad Keyboard" (1949:0402, 13 axes, an Infinix X6525) was seen in Gamepad Buttons but
    // never in the game. As upstream SDL does since 3633ffa8 (issue #14294), a device that got here (a pad by
    // its sources, isDeviceSDLJoystick) loses that suffix, and the words left anywhere else in its name go
    // in small letters. The GUID comes from the descriptor, not the name, so gamecontrollerdb.txt still matches.
    private static final String[] HID_COLLECTION_SUFFIXES = {
        " Consumer Control", " System Control", " Keyboard", " Mouse",
    };

    static String sdlName(String name) {
        if (name == null) return null;
        String out = name;
        for (String suffix : HID_COLLECTION_SUFFIXES) {
            if (out.endsWith(suffix) && out.length() > suffix.length()) {
                out = out.substring(0, out.length() - suffix.length());
                break;
            }
        }
        out = out.replace(" Keyboard", " keyboard").replace(" Laptop ", " laptop ").replace(" LED ", " led ");
        if (out.startsWith("Mouse ")) out = "mouse " + out.substring(6);
        return out;
    }

    public static boolean isKeyboardOnlyPad(InputDevice device) {
        final int id = device.getId();
        synchronized (sKeyboardPads) {
            final int at = sKeyboardPads.indexOfKey(id);
            if (at >= 0) return sKeyboardPads.valueAt(at);
        }
        boolean pad = false;
        if (device.isExternal()
                && (device.getSources() & InputDevice.SOURCE_KEYBOARD) == InputDevice.SOURCE_KEYBOARD
                && device.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
            final boolean[] keys = device.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B,
                    KeyEvent.KEYCODE_BUTTON_1, KeyEvent.KEYCODE_BUTTON_2);
            pad = (keys[0] && keys[1]) || (keys[2] && keys[3]);
        }
        synchronized (sKeyboardPads) {
            sKeyboardPads.put(id, pad);
        }
        if (pad) Log.i(TAG, "Input device " + device.getName() + " is a keyboard-mode gamepad: read as a joystick");
        return pad;
    }

    // SB3Utage: the stand-in gamepad. Android can hand over gamepad buttons and sticks from a device SDL
    // never made a joystick: events with no device behind them (a phone's game mode or a key-mapping app
    // passing a pad on) or from one isDeviceSDLJoystick turns down. Gamepad Buttons reads Android's key
    // events itself, so such a pad worked there and did nothing in the game. As NFS MW Android's loose
    // controller and RE4Wii-Android's virtual pad do, GameActivity feeds those events to one joystick of our
    // own, added through SDL's own JNI calls: the game then maps it like any Android pad (SDL's Android
    // layout, L2/R2 as triggers, the Gamepad Buttons map). Everything below runs on the UI thread.
    public static final int LOOSE_ID = 0x7FFFFF00;  // far above Android's device ids
    // SDL turns a press on a pad the game has not opened yet into a keyboard key (Return, Escape, the
    // arrows), and its release, once the game has opened the pad, goes to the pad: the key stayed held.
    // Presses this soon after the stand-in was added are dropped (the game opens it within a few frames).
    private static final long LOOSE_SETTLE_MS = 500;
    private static volatile boolean sJoysticksUp;  // pollInputDevices ran: SDL's joystick list exists
    private static boolean sLooseAdded;
    private static long sLooseAddedAt;
    private static int sLooseFeeder;  // the device that fed the stand-in last

    /** Whether the stand-in can be fed: before SDL's joysticks are up (the splash) its events are dropped. */
    public static boolean looseAvailable() {
        return sJoysticksUp;
    }

    /** The stand-in for an event from `deviceId`, added on the first one; true when this call added it. */
    public static boolean feedLooseGamepad(int deviceId) {
        sLooseFeeder = deviceId;
        if (sLooseAdded) return false;
        sLooseAdded = true;
        sLooseAddedAt = android.os.SystemClock.uptimeMillis();
        // "Gamepad" has none of SDL's words for keyboards and mice. Every button (an all-ones mask is SDL's
        // 36): the face buttons in the low 16 bits make SDL's Android mapping a gamepad, L2/R2 are 15/16, and a
        // generic pad's BUTTON_1..16 (20..35) can still be set in Gamepad Buttons. Six axes: the sticks on 0-3,
        // the triggers on 4/5. The hat becomes the D-pad.
        nativeAddJoystick(LOOSE_ID, "Gamepad", "sb3utage-loose-gamepad", 0, 0, 0xFFFFFFFF, 6, 0x3F, 1, false, false);
        return true;
    }

    public static void loosePadDown(int keycode) {
        if (sLooseAdded && android.os.SystemClock.uptimeMillis() - sLooseAddedAt >= LOOSE_SETTLE_MS) {
            onNativePadDown(LOOSE_ID, keycode);
        }
    }

    public static void loosePadUp(int keycode) {
        if (sLooseAdded) onNativePadUp(LOOSE_ID, keycode);
    }

    /** Sticks in -1..1, triggers in 0..1 (stretched to -1..1, as SDL's own handler does a range). */
    public static void looseAxes(float leftX, float leftY, float rightX, float rightY, float leftTrigger,
                                 float rightTrigger) {
        if (!sLooseAdded) return;
        onNativeJoy(LOOSE_ID, 0, clampAxis(leftX));
        onNativeJoy(LOOSE_ID, 1, clampAxis(leftY));
        onNativeJoy(LOOSE_ID, 2, clampAxis(rightX));
        onNativeJoy(LOOSE_ID, 3, clampAxis(rightY));
        onNativeJoy(LOOSE_ID, 4, clampAxis(leftTrigger * 2f - 1f));
        onNativeJoy(LOOSE_ID, 5, clampAxis(rightTrigger * 2f - 1f));
    }

    /** The hat (the D-pad on most pads), x and y in -1, 0, 1. */
    public static void looseHat(int x, int y) {
        if (sLooseAdded) onNativeHat(LOOSE_ID, 0, Math.max(-1, Math.min(1, x)), Math.max(-1, Math.min(1, y)));
    }

    /** A device was removed: the stand-in goes with it when that device fed it last. */
    public static void looseDeviceRemoved(int deviceId) {
        if (sLooseAdded && deviceId == sLooseFeeder) {
            sLooseAdded = false;
            nativeRemoveJoystick(LOOSE_ID);
        }
    }

    // SDL scales by 32767 into a 16-bit value: past 1 it would wrap round to the other side.
    private static float clampAxis(float value) {
        return Math.max(-1f, Math.min(1f, value));
    }

    // SB3Utage: a device Android changed (a pad's second HID part merged into it, keys remapped) is asked
    // again on its next check, and a removed one leaves the cache.
    static void forgetKeyboardPad(int deviceId) {
        synchronized (sKeyboardPads) {
            sKeyboardPads.delete(deviceId);
        }
    }

}


/* Actual joystick functionality available for API >= 19 devices */
class SDLJoystickHandler {

    static class SDLJoystick {
        int device_id;
        String name;
        String desc;
        ArrayList<InputDevice.MotionRange> axes;
        ArrayList<InputDevice.MotionRange> hats;
        ArrayList<Light> lights;
        // SB3Utage: closed on the device thread when the pad goes while the game thread may be in setLED
        volatile LightsManager.LightsSession lightsSession;
        // SB3Utage: what nativeAddJoystick got, worked out before the joystick is listed (see deviceAdded)
        int vendor_id;
        int product_id;
        int button_mask;
        boolean can_rumble;

        // SB3Utage: what SDL made of the device. Android merges a pad's HID parts into one device and says
        // it changed: a pad first seen as its keyboard part has no sticks in SDL until it is added again.
        boolean sameShape(SDLJoystick other) {
            return java.util.Objects.equals(name, other.name) && axes.size() == other.axes.size()
                    && hats.size() == other.hats.size() && button_mask == other.button_mask;
        }
    }
    static class RangeComparator implements Comparator<InputDevice.MotionRange> {
        @Override
        public int compare(InputDevice.MotionRange arg0, InputDevice.MotionRange arg1) {
            // Some controllers, like the Moga Pro 2, return AXIS_GAS (22) for right trigger and AXIS_BRAKE (23) for left trigger - swap them so they're sorted in the right order for SDL
            int arg0Axis = arg0.getAxis();
            int arg1Axis = arg1.getAxis();
            if (arg0Axis == MotionEvent.AXIS_GAS) {
                arg0Axis = MotionEvent.AXIS_BRAKE;
            } else if (arg0Axis == MotionEvent.AXIS_BRAKE) {
                arg0Axis = MotionEvent.AXIS_GAS;
            }
            if (arg1Axis == MotionEvent.AXIS_GAS) {
                arg1Axis = MotionEvent.AXIS_BRAKE;
            } else if (arg1Axis == MotionEvent.AXIS_BRAKE) {
                arg1Axis = MotionEvent.AXIS_GAS;
            }

            // Make sure the AXIS_Z is sorted between AXIS_RY and AXIS_RZ.
            // This is because the usual pairing are:
            // - AXIS_X + AXIS_Y (left stick).
            // - AXIS_RX, AXIS_RY (sometimes the right stick, sometimes triggers).
            // - AXIS_Z, AXIS_RZ (sometimes the right stick, sometimes triggers).
            // This sorts the axes in the above order, which tends to be correct
            // for Xbox-ish game pads that have the right stick on RX/RY and the
            // triggers on Z/RZ.
            //
            // Gamepads that don't have AXIS_Z/AXIS_RZ but use
            // AXIS_LTRIGGER/AXIS_RTRIGGER are unaffected by this.
            //
            // References:
            // - https://developer.android.com/develop/ui/views/touch-and-input/game-controllers/controller-input
            // - https://www.kernel.org/doc/html/latest/input/gamepad.html
            if (arg0Axis == MotionEvent.AXIS_Z) {
                arg0Axis = MotionEvent.AXIS_RZ - 1;
            } else if (arg0Axis > MotionEvent.AXIS_Z && arg0Axis < MotionEvent.AXIS_RZ) {
                --arg0Axis;
            }
            if (arg1Axis == MotionEvent.AXIS_Z) {
                arg1Axis = MotionEvent.AXIS_RZ - 1;
            } else if (arg1Axis > MotionEvent.AXIS_Z && arg1Axis < MotionEvent.AXIS_RZ) {
                --arg1Axis;
            }

            return arg0Axis - arg1Axis;
        }
    }

    private static final String TAG = "SDLControllerManager";

    // Guarded by this. The monitor is held only for work on the list itself, never across a native call or
    // a system call (see pollInputDevices).
    private final ArrayList<SDLJoystick> mJoysticks;

    SDLJoystickHandler() {

        mJoysticks = new ArrayList<SDLJoystick>();
    }

    // SB3Utage: pads come and go by an InputDeviceListener, as upstream SDL does since PR #15659, instead of
    // SDL's poll every 3 s. The poll ran inside SDL_LockJoysticks (SDL_UpdateJoysticks on the game thread),
    // the lock every pad event on the UI thread takes too (onNativePadDown, onNativeJoy): an OPPO A16 had two
    // ANRs with the UI thread waiting while the game thread was in here. The vendored SDL C sources stay as
    // they are, so SDL still calls pollInputDevices every 3 s. The first call passes the pads present now to
    // SDL before SDL_InitJoysticks returns, so the game finds them at start, and starts the listener; every
    // later call returns at once, with no lock and no system call.
    //
    // The locks: SDL_LockJoysticks (recursive; every native caller of pollInputDevices holds it, and the
    // native side of nativeAddJoystick/nativeRemoveJoystick takes it), this handler's monitor (the list),
    // mStartLock (the first call) and mLogLock (the pad line). No Java lock is held while a native call
    // waits for SDL_LockJoysticks, so a thread inside SDL's lock (the game thread opening a pad and calling
    // setLED, the first call here) never waits on a Java lock whose holder waits for SDL's.
    //
    // The listener runs on a thread of its own, not the UI thread: a pad plugged in while the game thread
    // holds SDL's lock waits there and not in input dispatch, and the system calls of describe() (hasKeys,
    // vibrators, lights) stay off the UI thread. All adds and removes after the first call happen on that
    // one thread, in the order Android reports them.
    private final Object mStartLock = new Object();
    private boolean mStarted;               // guarded by mStartLock
    private boolean mDetecting;             // guarded by mStartLock
    private volatile boolean mListening;
    private Handler mDeviceHandler;         // the listener's thread; written before mListening

    void pollInputDevices() {
        if (mListening) {
            return;
        }
        synchronized (mStartLock) {
            // mDetecting: SDL called back in from a nativeAddJoystick of this very call (its add looks the
            // pad up, and the lookup polls once 3 s have gone by, which a slow first scan can take)
            if (mListening || mDetecting) {
                return;
            }
            mDetecting = true;
            try {
                if (!mStarted) {
                    mStarted = true;
                    if (startListening()) {
                        // Adds only. A pad the listener lists meanwhile is not in this call's getDeviceIds,
                        // and taking it back here would leave SDL with a pad whose sticks Java no longer
                        // forwards.
                        try {
                            detectDevices(false);
                        } finally {
                            mListening = true;
                            mDeviceHandler.post(this::logPads);
                        }
                        return;
                    }
                }
                // No listener (it could not be registered): the old poll, adding and taking back.
                detectDevices(true);
                logPads();
            } catch (RuntimeException e) {
                // Thrown back into SDL's JNI call it would stay pending there and abort the game
                Log.w(TAG, "Gamepad scan failed: " + e, e);
            } finally {
                mDetecting = false;
            }
        }
    }

    /**
     * The listener on its own thread. Android updates its device list before it calls the listener, so a pad
     * that arrives between registering and the first detectDevices is seen by one or both, and deviceAdded
     * passes it to SDL once.
     */
    private boolean startListening() {
        HandlerThread thread = null;
        try {
            final Context context = SDL.getContext().getApplicationContext();
            final InputManager input = (InputManager) context.getSystemService(Context.INPUT_SERVICE);
            thread = new HandlerThread("SDLInputDevices");
            thread.start();
            mDeviceHandler = new Handler(thread.getLooper());
            input.registerInputDeviceListener(new InputManager.InputDeviceListener() {
                @Override
                public void onInputDeviceAdded(int deviceId) {
                    guarded(deviceId, () -> {
                        if (SDLControllerManager.isDeviceSDLJoystick(deviceId)) {
                            deviceAdded(deviceId);
                        }
                    });
                }

                @Override
                public void onInputDeviceChanged(int deviceId) {
                    guarded(deviceId, () -> deviceChanged(deviceId));
                }

                @Override
                public void onInputDeviceRemoved(int deviceId) {
                    guarded(deviceId, () -> deviceRemoved(deviceId));
                }
            }, mDeviceHandler);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "No InputDeviceListener: gamepads are polled every 3 s", e);
            if (thread != null) {
                thread.quit();
            }
            mDeviceHandler = null;
            return false;
        }
    }

    // An exception on the listener's thread would end the game through the crash handler. A pad that goes
    // while it is read (or a system call that fails) only costs that one event: it is logged, and the
    // next event carries on.
    private void guarded(int deviceId, Runnable work) {
        try {
            work.run();
            logPads();
        } catch (RuntimeException e) {
            Log.w(TAG, "Input device " + deviceId + ": " + e, e);
        }
    }

    /**
     * Passes every pad Android lists to SDL that SDL does not have yet; with takeBackGone also takes back
     * the ones Android no longer lists (the old poll; with the listener, deviceRemoved does that).
     */
    private void detectDevices(boolean takeBackGone) {
        int[] deviceIds = InputDevice.getDeviceIds();

        for (int device_id : deviceIds) {
            if (SDLControllerManager.isDeviceSDLJoystick(device_id)) {
                deviceAdded(device_id);
            }
        }

        if (!takeBackGone) {
            return;
        }

        /* Check removed devices */
        ArrayList<SDLJoystick> removed = null;
        synchronized (this) {
            for (int i = mJoysticks.size() - 1; i >= 0; i--) {
                int device_id = mJoysticks.get(i).device_id;
                int k;
                for (k = 0; k < deviceIds.length; k++) {
                    if (device_id == deviceIds[k]) break;
                }
                if (k == deviceIds.length) {
                    if (removed == null) {
                        removed = new ArrayList<SDLJoystick>();
                    }
                    removed.add(mJoysticks.remove(i));
                }
            }
        }
        if (removed != null) {
            for (SDLJoystick joystick : removed) {
                SDLControllerManager.nativeRemoveJoystick(joystick.device_id);
                closeLights(joystick);
            }
        }
    }

    /**
     * Passes the device to SDL unless it has it already; the caller checked isDeviceSDLJoystick. The
     * joystick is described first (system calls, no lock), listed under the monitor, and passed to SDL
     * after the monitor is let go.
     */
    void deviceAdded(int device_id) {
        if (getJoystick(device_id) != null) {
            return;
        }
        InputDevice joystickDevice = InputDevice.getDevice(device_id);
        if (joystickDevice == null) {
            return;
        }
        SDLJoystick joystick = describe(joystickDevice);

        boolean has_rgb_led = false;
        if (Build.VERSION.SDK_INT >= 31 /* Android 12.0 (S) */ && !joystick.lights.isEmpty()) {
            try {
                joystick.lightsSession = joystickDevice.getLightsManager().openSession();
                has_rgb_led = true;
            } catch (Exception e) {
                // The pad went meanwhile, or its lights are taken: it works without them
            }
        }

        boolean listed;
        synchronized (this) {
            // The first poll and the listener's thread can both get here for a pad that came at start.
            listed = getJoystick(device_id) == null;
            if (listed) {
                mJoysticks.add(joystick);
            }
        }
        if (!listed) {
            closeLights(joystick);
            return;
        }
        // Listed before SDL has it, so only the caller that listed it passes it on. A stick event in between
        // finds no SDL joystick for it and is dropped, as one before the add always was.
        SDLControllerManager.nativeAddJoystick(joystick.device_id, joystick.name, joystick.desc,
                joystick.vendor_id, joystick.product_id,
                joystick.button_mask, joystick.axes.size(), getAxisMask(joystick.axes), joystick.hats.size()/2, joystick.can_rumble, has_rgb_led);
    }

    /**
     * The listener's thread only. SDL is told for every device Android removed, listed or not: SDL takes no
     * notice of an id it does not have, and a pad that a first poll passed to SDL just as Android removed it
     * is then not left behind in SDL (the add is done under SDL_LockJoysticks before this one gets it).
     */
    void deviceRemoved(int device_id) {
        SDLJoystick joystick = null;
        synchronized (this) {
            for (int i = 0; i < mJoysticks.size(); i++) {
                if (mJoysticks.get(i).device_id == device_id) {
                    joystick = mJoysticks.remove(i);
                    break;
                }
            }
        }
        SDLControllerManager.forgetKeyboardPad(device_id);
        SDLControllerManager.nativeRemoveJoystick(device_id);
        if (joystick != null) {
            closeLights(joystick);
        }
    }

    /**
     * The listener's thread only. The old poll added a pad on its next round after it became one (a
     * keyboard part that got its stick part merged in, sources that came late), and the 3 s it waited let
     * Android finish merging a pad's HID parts. Here a device that now counts as a pad is added, and a
     * listed pad whose buttons, sticks or name changed is passed to SDL again, so it does not stay in SDL
     * the way its first part looked. A listed pad that no longer counts stays, as with the poll.
     */
    void deviceChanged(int device_id) {
        SDLControllerManager.forgetKeyboardPad(device_id);
        if (!SDLControllerManager.isDeviceSDLJoystick(device_id)) {
            return;
        }
        SDLJoystick listed = getJoystick(device_id);
        if (listed == null) {
            deviceAdded(device_id);
            return;
        }
        InputDevice device = InputDevice.getDevice(device_id);
        if (device == null || describe(device).sameShape(listed)) {
            return;
        }
        Log.i(TAG, "Input device " + device.getName() + " changed its buttons or sticks: passed to SDL again");
        deviceRemoved(device_id);
        deviceAdded(device_id);
    }

    /** The joystick as SDL will get it. Asks the system (hasKeys, vibrators, lights), so no lock is held. */
    private SDLJoystick describe(InputDevice joystickDevice) {
        SDLJoystick joystick = new SDLJoystick();
        joystick.device_id = joystickDevice.getId();
        joystick.name = SDLControllerManager.sdlName(joystickDevice.getName());
        joystick.desc = getJoystickDescriptor(joystickDevice);
        joystick.axes = new ArrayList<InputDevice.MotionRange>();
        joystick.hats = new ArrayList<InputDevice.MotionRange>();
        joystick.lights = new ArrayList<Light>();

        // SB3Utage: sorted as a copy. getMotionRanges is the device's own list, and the device object is
        // shared by every thread that asks InputDevice.getDevice for it.
        List<InputDevice.MotionRange> ranges = new ArrayList<InputDevice.MotionRange>(joystickDevice.getMotionRanges());
        Collections.sort(ranges, new RangeComparator());
        for (InputDevice.MotionRange range : ranges) {
            if ((range.getSource() & InputDevice.SOURCE_CLASS_JOYSTICK) != 0) {
                if (range.getAxis() == MotionEvent.AXIS_HAT_X || range.getAxis() == MotionEvent.AXIS_HAT_Y) {
                    joystick.hats.add(range);
                } else {
                    joystick.axes.add(range);
                }
            }
        }

        if (Build.VERSION.SDK_INT >= 31 /* Android 12.0 (S) */) {
            VibratorManager vibratorManager = joystickDevice.getVibratorManager();
            int[] vibrators = vibratorManager.getVibratorIds();
            if (vibrators.length > 0) {
                joystick.can_rumble = true;
            }
            LightsManager lightsManager = joystickDevice.getLightsManager();
            List<Light> lights = lightsManager.getLights();
            for (Light light : lights) {
                if (light.hasRgbControl()) {
                    joystick.lights.add(light);
                }
            }
        }

        joystick.vendor_id = getVendorId(joystickDevice);
        joystick.product_id = getProductId(joystickDevice);
        joystick.button_mask = getButtonMask(joystickDevice);
        return joystick;
    }

    private static void closeLights(SDLJoystick joystick) {
        if (Build.VERSION.SDK_INT >= 31 /* Android 12.0 (S) */) {
            LightsManager.LightsSession session = joystick.lightsSession;
            joystick.lightsSession = null;
            if (session != null) {
                try {
                    session.close();
                } catch (Exception e) {
                    // Session may already be unregistered when device disconnects
                }
            }
        }
    }

    // SB3Utage: one line in console.log each time the pads Android lists change, what Android sees next to
    // what went to SDL (as RE4Wii-Android's "gamepads:" line), so a pad SDL never got stands out in a
    // player's log:
    //   [android] gamepads: Gamepad Keyboard (1949:0402, sources 0x1000511, 13 axes) -> SDL "Gamepad"; ...
    // "-> SDL" is what Java passed to nativeAddJoystick (isDeviceSDLJoystick said yes) under sdlName. SDL can
    // still drop it (its words for keyboards and mice, a pad one of its HIDAPI drivers takes); the runtime's
    // "joystick added:" line follows for each one it kept. Listed: pads by their sources, keyboard-mode pads,
    // external devices with a D-pad (the media-key part of a pad) and every device passed to SDL.
    //
    // The runtime copies the process's stderr (fd 2) into console.log (main.cpp, the process transcript),
    // the same way its own log lines get there. Java's System.err goes to logcat instead, so the line is
    // written to fd 2 itself, in one write under 4 KB, which a pipe never splits or mixes with another.
    private final Object mLogLock = new Object();
    private String mLoggedPads;             // guarded by mLogLock

    void logPads() {
        try {
            logPadsLocked();
        } catch (RuntimeException e) {
            Log.w(TAG, "No gamepad line: " + e, e);
        }
    }

    private void logPadsLocked() {
        synchronized (mLogLock) {
            StringBuilder text = new StringBuilder();
            for (int id : InputDevice.getDeviceIds()) {
                InputDevice device = InputDevice.getDevice(id);
                if (device == null || id < 0 || device.isVirtual()) {
                    continue;
                }
                int sources = device.getSources();
                SDLJoystick joystick = getJoystick(id);
                boolean padSources = (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                        || (sources & InputDevice.SOURCE_CLASS_JOYSTICK) != 0;
                boolean keyboardPad = !padSources && SDLControllerManager.isKeyboardOnlyPad(device);
                boolean dpad = device.isExternal() && (sources & InputDevice.SOURCE_DPAD) == InputDevice.SOURCE_DPAD;
                if (joystick == null && !padSources && !keyboardPad && !dpad) {
                    continue;
                }
                int axes = 0;
                boolean hat = false;
                for (InputDevice.MotionRange range : device.getMotionRanges()) {
                    if ((range.getSource() & InputDevice.SOURCE_CLASS_JOYSTICK) == 0) {
                        continue;
                    }
                    if (range.getAxis() == MotionEvent.AXIS_HAT_X || range.getAxis() == MotionEvent.AXIS_HAT_Y) {
                        hat = true;
                    } else {
                        axes++;
                    }
                }
                if (text.length() > 0) {
                    text.append("; ");
                }
                text.append(String.format(Locale.ROOT, "%s (%04x:%04x, sources 0x%x, %d axes%s%s) -> %s",
                        device.getName(), device.getVendorId(), device.getProductId(), sources, axes,
                        hat ? " and a hat" : "", keyboardPad ? ", keyboard-mode pad" : "",
                        joystick != null ? "SDL \"" + joystick.name + "\"" : "not to SDL"));
            }
            String pads = text.length() > 0 ? text.toString() : "none";
            if (pads.equals(mLoggedPads)) {
                return;
            }
            mLoggedPads = pads;
            String line = "[android] gamepads: " + pads;
            if (line.length() > 1300) {
                line = line.substring(0, 1300) + "...";
            }
            Log.i(TAG, line);
            try {
                byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
                Os.write(FileDescriptor.err, bytes, 0, bytes.length);
            } catch (Exception e) {
                // No console.log in this process (the transcript is not set up): logcat has it
            }
        }
    }

    synchronized protected SDLJoystick getJoystick(int device_id) {
        for (SDLJoystick joystick : mJoysticks) {
            if (joystick.device_id == device_id) {
                return joystick;
            }
        }
        return null;
    }

    /**
     * Handles given MotionEvent.
     * @param event the event to be handled.
     * @return if given event was processed.
     */
    boolean handleMotionEvent(MotionEvent event) {
        int actionPointerIndex = event.getActionIndex();
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_MOVE) {
            SDLJoystick joystick = getJoystick(event.getDeviceId());
            if (joystick != null) {
                for (int i = 0; i < joystick.axes.size(); i++) {
                    InputDevice.MotionRange range = joystick.axes.get(i);
                    /* Normalize the value to -1...1 */
                    float value = (event.getAxisValue(range.getAxis(), actionPointerIndex) - range.getMin()) / range.getRange() * 2.0f - 1.0f;
                    SDLControllerManager.onNativeJoy(joystick.device_id, i, value);
                }
                for (int i = 0; i < joystick.hats.size() / 2; i++) {
                    int hatX = Math.round(event.getAxisValue(joystick.hats.get(2 * i).getAxis(), actionPointerIndex));
                    int hatY = Math.round(event.getAxisValue(joystick.hats.get(2 * i + 1).getAxis(), actionPointerIndex));
                    SDLControllerManager.onNativeHat(joystick.device_id, i, hatX, hatY);
                }
            }
        }
        return true;
    }

    String getJoystickDescriptor(InputDevice joystickDevice) {
        String desc = joystickDevice.getDescriptor();

        if (desc != null && !desc.isEmpty()) {
            return desc;
        }

        return joystickDevice.getName();
    }

    int getProductId(InputDevice joystickDevice) {
        return joystickDevice.getProductId();
    }

    int getVendorId(InputDevice joystickDevice) {
        return joystickDevice.getVendorId();
    }

    int getAxisMask(List<InputDevice.MotionRange> ranges) {
        // For compatibility, keep computing the axis mask like before,
        // only really distinguishing 2, 4 and 6 axes.
        int axis_mask = 0;
        if (ranges.size() >= 2) {
            // ((1 << SDL_GAMEPAD_AXIS_LEFTX) | (1 << SDL_GAMEPAD_AXIS_LEFTY))
            axis_mask |= 0x0003;
        }
        if (ranges.size() >= 4) {
            // ((1 << SDL_GAMEPAD_AXIS_RIGHTX) | (1 << SDL_GAMEPAD_AXIS_RIGHTY))
            axis_mask |= 0x000c;
        }
        if (ranges.size() >= 6) {
            // ((1 << SDL_GAMEPAD_AXIS_LEFT_TRIGGER) | (1 << SDL_GAMEPAD_AXIS_RIGHT_TRIGGER))
            axis_mask |= 0x0030;
        }
        // Also add an indicator bit for whether the sorting order has changed.
        // This serves to disable outdated gamecontrollerdb.txt mappings.
        boolean have_z = false;
        boolean have_past_z_before_rz = false;
        for (InputDevice.MotionRange range : ranges) {
            int axis = range.getAxis();
            if (axis == MotionEvent.AXIS_Z) {
                have_z = true;
            } else if (axis > MotionEvent.AXIS_Z && axis < MotionEvent.AXIS_RZ) {
                have_past_z_before_rz = true;
            }
        }
        if (have_z && have_past_z_before_rz) {
            // If both these exist, the compare() function changed sorting order.
            // Set a bit to indicate this fact.
            axis_mask |= 0x8000;
        }
        return axis_mask;
    }

    int getButtonMask(InputDevice joystickDevice) {
        int button_mask = 0;
        int[] keys = new int[] {
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_BUTTON_B,
            KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y,
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_BUTTON_MODE,
            KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_THUMBL,
            KeyEvent.KEYCODE_BUTTON_THUMBR,
            KeyEvent.KEYCODE_BUTTON_L1,
            KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_BUTTON_SELECT,
            KeyEvent.KEYCODE_DPAD_CENTER,

            // These don't map into any SDL controller buttons directly
            KeyEvent.KEYCODE_BUTTON_L2,
            KeyEvent.KEYCODE_BUTTON_R2,
            KeyEvent.KEYCODE_BUTTON_C,
            KeyEvent.KEYCODE_BUTTON_Z,
            KeyEvent.KEYCODE_BUTTON_1,
            KeyEvent.KEYCODE_BUTTON_2,
            KeyEvent.KEYCODE_BUTTON_3,
            KeyEvent.KEYCODE_BUTTON_4,
            KeyEvent.KEYCODE_BUTTON_5,
            KeyEvent.KEYCODE_BUTTON_6,
            KeyEvent.KEYCODE_BUTTON_7,
            KeyEvent.KEYCODE_BUTTON_8,
            KeyEvent.KEYCODE_BUTTON_9,
            KeyEvent.KEYCODE_BUTTON_10,
            KeyEvent.KEYCODE_BUTTON_11,
            KeyEvent.KEYCODE_BUTTON_12,
            KeyEvent.KEYCODE_BUTTON_13,
            KeyEvent.KEYCODE_BUTTON_14,
            KeyEvent.KEYCODE_BUTTON_15,
            KeyEvent.KEYCODE_BUTTON_16,
        };
        int[] masks = new int[] {
            (1 << 0),   // A -> A
            (1 << 1),   // B -> B
            (1 << 2),   // X -> X
            (1 << 3),   // Y -> Y
            (1 << 4),   // BACK -> BACK
            (1 << 6),   // MENU -> START
            (1 << 5),   // MODE -> GUIDE
            (1 << 6),   // START -> START
            (1 << 7),   // THUMBL -> LEFTSTICK
            (1 << 8),   // THUMBR -> RIGHTSTICK
            (1 << 9),   // L1 -> LEFTSHOULDER
            (1 << 10),  // R1 -> RIGHTSHOULDER
            (1 << 11),  // DPAD_UP -> DPAD_UP
            (1 << 12),  // DPAD_DOWN -> DPAD_DOWN
            (1 << 13),  // DPAD_LEFT -> DPAD_LEFT
            (1 << 14),  // DPAD_RIGHT -> DPAD_RIGHT
            (1 << 4),   // SELECT -> BACK
            (1 << 0),   // DPAD_CENTER -> A
            (1 << 15),  // L2 -> ??
            (1 << 16),  // R2 -> ??
            (1 << 17),  // C -> ??
            (1 << 18),  // Z -> ??
            (1 << 20),  // 1 -> ??
            (1 << 21),  // 2 -> ??
            (1 << 22),  // 3 -> ??
            (1 << 23),  // 4 -> ??
            (1 << 24),  // 5 -> ??
            (1 << 25),  // 6 -> ??
            (1 << 26),  // 7 -> ??
            (1 << 27),  // 8 -> ??
            (1 << 28),  // 9 -> ??
            (1 << 29),  // 10 -> ??
            (1 << 30),  // 11 -> ??
            (1 << 31),  // 12 -> ??
            // We're out of room...
            0xFFFFFFFF,  // 13 -> ??
            0xFFFFFFFF,  // 14 -> ??
            0xFFFFFFFF,  // 15 -> ??
            0xFFFFFFFF,  // 16 -> ??
        };
        boolean[] has_keys = joystickDevice.hasKeys(keys);
        for (int i = 0; i < keys.length; ++i) {
            if (has_keys[i]) {
                button_mask |= masks[i];
            }
        }
        // SB3Utage: SDL counts the buttons up to the highest one hasKeys reported and drops a press past it,
        // so L2/R2 (15/16) or BUTTON_5..12 did nothing on a pad that under-reports them. Every pad gets at
        // least 20 buttons, and 32 when it has a generic BUTTON_n; bits 16 and up are not in the GUID, so
        // gamecontrollerdb.txt and SDL's own mapping still match it.
        if (button_mask != 0xFFFFFFFF) {
            button_mask |= (1 << 16) | (1 << 17) | (1 << 18) | (1 << 19);
            if ((button_mask & 0xFFF00000) != 0) {
                button_mask |= (1 << 31);
            }
        }
        return button_mask;
    }

    void setLED(int device_id, int red, int green, int blue) {
        if (Build.VERSION.SDK_INT < 31 /* Android 12.0 (S) */) {
            return;
        }
        SDLJoystick joystick = getJoystick(device_id);
        if (joystick == null || joystick.lights.isEmpty()) {
            return;
        }
        // SB3Utage: the session is read once and may be closed by now: the pad is removed on the listener's
        // thread while SDL calls this from the game thread. An exception thrown back into SDL's JNI call
        // would stay pending there and abort the game.
        LightsManager.LightsSession session = joystick.lightsSession;
        if (session == null) {
            return;
        }
        LightsRequest.Builder lightsRequest = new LightsRequest.Builder();
        LightState lightState = new LightState.Builder().setColor(Color.rgb(red, green, blue)).build();
        for (Light light : joystick.lights) {
            if (light.hasRgbControl()) {
                lightsRequest.addLight(light, lightState);
            }
        }
        try {
            session.requestLights(lightsRequest.build());
        } catch (Exception e) {
            // Closed meanwhile: the pad is gone
        }
    }
}

class SDLHapticHandler_API31 extends SDLHapticHandler {
    @Override
    void run(int device_id, float intensity, int length) {
        SDLHaptic haptic = getHaptic(device_id);
        if (haptic != null) {
            vibrate(haptic.vib, intensity, length);
        }
    }

    @Override
    void rumble(int device_id, float low_frequency_intensity, float high_frequency_intensity, int length) {
        InputDevice device = InputDevice.getDevice(device_id);
        if (device == null) {
            return;
        }

        if (Build.VERSION.SDK_INT < 31 /* Android 12.0 (S) */) {
            /* Silence 'lint' warning */
            return;
        }

        VibratorManager manager = device.getVibratorManager();
        int[] vibrators = manager.getVibratorIds();
        if (vibrators.length >= 2) {
            vibrate(manager.getVibrator(vibrators[0]), low_frequency_intensity, length);
            vibrate(manager.getVibrator(vibrators[1]), high_frequency_intensity, length);
        } else if (vibrators.length == 1) {
            float intensity = (low_frequency_intensity * 0.6f) + (high_frequency_intensity * 0.4f);
            vibrate(manager.getVibrator(vibrators[0]), intensity, length);
        }
    }

    private void vibrate(Vibrator vibrator, float intensity, int length) {

        if (Build.VERSION.SDK_INT < 31 /* Android 12.0 (S) */) {
            /* Silence 'lint' warning */
            return;
        }

        if (intensity == 0.0f) {
            vibrator.cancel();
            return;
        }

        int value = Math.round(intensity * 255);
        if (value > 255) {
            value = 255;
        }
        if (value < 1) {
            vibrator.cancel();
            return;
        }
        try {
            vibrator.vibrate(VibrationEffect.createOneShot(length, value));
        }
        catch (Exception e) {
            // Fall back to the generic method, which uses DEFAULT_AMPLITUDE, but works even if
            // something went horribly wrong with the Android 8.0 APIs.
            vibrator.vibrate(length);
        }
    }
}

class SDLHapticHandler_API26 extends SDLHapticHandler {
    @Override
    void run(int device_id, float intensity, int length) {

        if (Build.VERSION.SDK_INT < 26 /* Android 8.0 (O) */) {
            /* Silence 'lint' warning */
            return;
        }

        SDLHaptic haptic = getHaptic(device_id);
        if (haptic != null) {
            if (intensity == 0.0f) {
                stop(device_id);
                return;
            }

            int vibeValue = Math.round(intensity * 255);

            if (vibeValue > 255) {
                vibeValue = 255;
            }
            if (vibeValue < 1) {
                stop(device_id);
                return;
            }
            try {
                haptic.vib.vibrate(VibrationEffect.createOneShot(length, vibeValue));
            }
            catch (Exception e) {
                // Fall back to the generic method, which uses DEFAULT_AMPLITUDE, but works even if
                // something went horribly wrong with the Android 8.0 APIs.
                haptic.vib.vibrate(length);
            }
        }
    }
}

class SDLHapticHandler {

    static class SDLHaptic {
        int device_id;
        String name;
        Vibrator vib;
    }

    private final ArrayList<SDLHaptic> mHaptics;

    SDLHapticHandler() {
        mHaptics = new ArrayList<SDLHaptic>();
    }

    void run(int device_id, float intensity, int length) {
        SDLHaptic haptic = getHaptic(device_id);
        if (haptic != null) {
            haptic.vib.vibrate(length);
        }
    }

    void rumble(int device_id, float low_frequency_intensity, float high_frequency_intensity, int length) {
        // Not supported in older APIs
    }

    void stop(int device_id) {
        SDLHaptic haptic = getHaptic(device_id);
        if (haptic != null) {
            haptic.vib.cancel();
        }
    }

    synchronized void pollHapticDevices() {

        final int deviceId_VIBRATOR_SERVICE = 999999;
        boolean hasVibratorService = false;

        /* Check VIBRATOR_SERVICE */
        Vibrator vib = (Vibrator) SDL.getContext().getSystemService(Context.VIBRATOR_SERVICE);
        if (vib != null) {
            hasVibratorService = vib.hasVibrator();

            if (hasVibratorService) {
                SDLHaptic haptic = getHaptic(deviceId_VIBRATOR_SERVICE);
                if (haptic == null) {
                    haptic = new SDLHaptic();
                    haptic.device_id = deviceId_VIBRATOR_SERVICE;
                    haptic.name = "VIBRATOR_SERVICE";
                    haptic.vib = vib;
                    mHaptics.add(haptic);
                    SDLControllerManager.nativeAddHaptic(haptic.device_id, haptic.name);
                }
            }
        }

        /* Check removed devices */
        ArrayList<Integer> removedDevices = null;
        for (SDLHaptic haptic : mHaptics) {
            int device_id = haptic.device_id;
            if (device_id != deviceId_VIBRATOR_SERVICE || !hasVibratorService) {
                if (removedDevices == null) {
                    removedDevices = new ArrayList<Integer>();
                }
                removedDevices.add(device_id);
            }  // else: don't remove the vibrator if it is still present
        }

        if (removedDevices != null) {
            for (int device_id : removedDevices) {
                SDLControllerManager.nativeRemoveHaptic(device_id);
                for (int i = 0; i < mHaptics.size(); i++) {
                    if (mHaptics.get(i).device_id == device_id) {
                        mHaptics.remove(i);
                        break;
                    }
                }
            }
        }
    }

    synchronized protected SDLHaptic getHaptic(int device_id) {
        for (SDLHaptic haptic : mHaptics) {
            if (haptic.device_id == device_id) {
                return haptic;
            }
        }
        return null;
    }
}

class SDLGenericMotionListener_API14 implements View.OnGenericMotionListener {
    protected static final int SDL_PEN_DEVICE_TYPE_UNKNOWN = 0;
    protected static final int SDL_PEN_DEVICE_TYPE_DIRECT = 1;
    protected static final int SDL_PEN_DEVICE_TYPE_INDIRECT = 2;

    // Generic Motion (mouse hover, joystick...) events go here
    @Override
    public boolean onGenericMotion(View v, MotionEvent event) {
        if (event.getSource() == InputDevice.SOURCE_JOYSTICK)
            return SDLControllerManager.handleJoystickMotionEvent(event);

        float x, y;
        int action = event.getActionMasked();
        int pointerCount = event.getPointerCount();
        boolean consumed = false;

        for (int i = 0; i < pointerCount; i++) {
            int toolType = event.getToolType(i);

            if (toolType == MotionEvent.TOOL_TYPE_MOUSE) {
                switch (action) {
                    case MotionEvent.ACTION_SCROLL:
                        x = event.getAxisValue(MotionEvent.AXIS_HSCROLL, i);
                        y = event.getAxisValue(MotionEvent.AXIS_VSCROLL, i);
                        SDLActivity.onNativeMouse(0, action, x, y, false);
                        consumed = true;
                        break;

                    case MotionEvent.ACTION_HOVER_MOVE:
                        x = getEventX(event, i);
                        y = getEventY(event, i);

                        SDLActivity.onNativeMouse(0, action, x, y, checkRelativeEvent(event));
                        consumed = true;
                        break;

                    default:
                        break;
                }
            } else if (toolType == MotionEvent.TOOL_TYPE_STYLUS || toolType == MotionEvent.TOOL_TYPE_ERASER) {
                switch (action) {
                    case MotionEvent.ACTION_HOVER_ENTER:
                    case MotionEvent.ACTION_HOVER_MOVE:
                    case MotionEvent.ACTION_HOVER_EXIT:
                        x = event.getX(i);
                        y = event.getY(i);
                        float p = event.getPressure(i);
                        if (p > 1.0f) {
                            // may be larger than 1.0f on some devices
                            // see the documentation of getPressure(i)
                            p = 1.0f;
                        }

                        // BUTTON_STYLUS_PRIMARY is 2^5, so shift by 4, and apply SDL_PEN_INPUT_DOWN/SDL_PEN_INPUT_ERASER_TIP
                        int buttons = (event.getButtonState() >> 4) | (1 << (toolType == MotionEvent.TOOL_TYPE_STYLUS ? 0 : 30));
                        if ((event.getButtonState() & MotionEvent.BUTTON_TERTIARY) != 0) {
                            buttons |= 0x08;
                        }

                        SDLActivity.onNativePen(event.getPointerId(i), getPenDeviceType(event.getDevice()), buttons, action, x, y, p);
                        consumed = true;
                        break;
                }
            }
        }

        return consumed;
    }

    boolean supportsRelativeMouse() {
        return false;
    }

    boolean inRelativeMode() {
        return false;
    }

    boolean setRelativeMouseEnabled(boolean enabled) {
        return false;
    }

    void reclaimRelativeMouseModeIfNeeded() {

    }

    boolean checkRelativeEvent(MotionEvent event) {
        return inRelativeMode();
    }

    float getEventX(MotionEvent event, int pointerIndex) {
        return event.getX(pointerIndex);
    }

    float getEventY(MotionEvent event, int pointerIndex) {
        return event.getY(pointerIndex);
    }

    int getPenDeviceType(InputDevice penDevice) {
        return SDL_PEN_DEVICE_TYPE_UNKNOWN;
    }
}

class SDLGenericMotionListener_API24 extends SDLGenericMotionListener_API14 {
    // Generic Motion (mouse hover, joystick...) events go here

    private boolean mRelativeModeEnabled;

    @Override
    boolean supportsRelativeMouse() {
        return true;
    }

    @Override
    boolean inRelativeMode() {
        return mRelativeModeEnabled;
    }

    @Override
    boolean setRelativeMouseEnabled(boolean enabled) {
        mRelativeModeEnabled = enabled;
        return true;
    }

    @Override
    float getEventX(MotionEvent event, int pointerIndex) {
        if (Build.VERSION.SDK_INT < 24 /* Android 7.0 (N) */) {
            /* Silence 'lint' warning */
            return 0;
        }

        if (mRelativeModeEnabled && event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_MOUSE) {
            return event.getAxisValue(MotionEvent.AXIS_RELATIVE_X, pointerIndex);
        } else {
            return event.getX(pointerIndex);
        }
    }

    @Override
    float getEventY(MotionEvent event, int pointerIndex) {
        if (Build.VERSION.SDK_INT < 24 /* Android 7.0 (N) */) {
            /* Silence 'lint' warning */
            return 0;
        }

        if (mRelativeModeEnabled && event.getToolType(pointerIndex) == MotionEvent.TOOL_TYPE_MOUSE) {
            return event.getAxisValue(MotionEvent.AXIS_RELATIVE_Y, pointerIndex);
        } else {
            return event.getY(pointerIndex);
        }
    }
}

class SDLGenericMotionListener_API26 extends SDLGenericMotionListener_API24 {
    // Generic Motion (mouse hover, joystick...) events go here
    private boolean mRelativeModeEnabled;

    @Override
    boolean supportsRelativeMouse() {
        return (!SDLActivity.isDeXMode() || Build.VERSION.SDK_INT >= 27 /* Android 8.1 (O_MR1) */);
    }

    @Override
    boolean inRelativeMode() {
        return mRelativeModeEnabled;
    }

    @Override
    boolean setRelativeMouseEnabled(boolean enabled) {

        if (Build.VERSION.SDK_INT < 26 /* Android 8.0 (O) */) {
            /* Silence 'lint' warning */
            return false;
        }

        if (!SDLActivity.isDeXMode() || Build.VERSION.SDK_INT >= 27 /* Android 8.1 (O_MR1) */) {
            if (enabled) {
                SDLActivity.getContentView().requestPointerCapture();
            } else {
                SDLActivity.getContentView().releasePointerCapture();
            }
            mRelativeModeEnabled = enabled;
            return true;
        } else {
            return false;
        }
    }

    @Override
    void reclaimRelativeMouseModeIfNeeded() {

        if (Build.VERSION.SDK_INT < 26 /* Android 8.0 (O) */) {
            /* Silence 'lint' warning */
            return;
        }

        if (mRelativeModeEnabled && !SDLActivity.isDeXMode()) {
            SDLActivity.getContentView().requestPointerCapture();
        }
    }

    @Override
    boolean checkRelativeEvent(MotionEvent event) {
        if (Build.VERSION.SDK_INT < 26 /* Android 8.0 (O) */) {
            /* Silence 'lint' warning */
            return false;
        }
        return event.getSource() == InputDevice.SOURCE_MOUSE_RELATIVE;
    }

    @Override
    float getEventX(MotionEvent event, int pointerIndex) {
        // Relative mouse in capture mode will only have relative for X/Y
        return event.getX(pointerIndex);
    }

    @Override
    float getEventY(MotionEvent event, int pointerIndex) {
        // Relative mouse in capture mode will only have relative for X/Y
        return event.getY(pointerIndex);
    }
}

class SDLGenericMotionListener_API29 extends SDLGenericMotionListener_API26 {
    @Override
    int getPenDeviceType(InputDevice penDevice)
    {
        if (penDevice == null) {
            return SDL_PEN_DEVICE_TYPE_UNKNOWN;
        }

        return penDevice.isExternal() ? SDL_PEN_DEVICE_TYPE_INDIRECT : SDL_PEN_DEVICE_TYPE_DIRECT;
    }
}
