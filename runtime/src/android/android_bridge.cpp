// android_bridge.cpp - JNI entry points the Android app (io.github.dezer04.sb3utage) calls into libmain.so.
#if defined(__ANDROID__)

#include <aurora/aurora.h>
#include <aurora/gfx.h>
#include <dolphin/pad.h>

#include "cheats.h"
#include "utage_talk_box.h"
#include "cpu_boost.h"
#include "display_settings.h"
#include "hle_stubs.h"
#include "host_suspend.h"
#include "graphics_info.h"
#include "keybinds.h"
#include "runtime_config.h"
#include "settings_overlay.h"
#include "system_stats.h"
#include "thermal.h"
#include "virtual_remote.h"

#include "netplay/net_socket.h"
#include "netplay_session.h"
#include "netplay_start.h"
#include "netplay_ui.h"

#include <SDL3/SDL_system.h>
#include <jni.h>

#include <chrono>
#include <cstdint>
#include <string>
#include <thread>

namespace AndroidBridge {

// Network play: ask the activity to start the game again in a fresh process (GameActivity
// .restartForSession), then park this thread until Android ends the process.
bool RestartGame() {
    auto* env = static_cast<JNIEnv*>(SDL_GetAndroidJNIEnv());
    auto activity = static_cast<jobject>(SDL_GetAndroidActivity());
    if (env == nullptr || activity == nullptr) {
        return false;
    }
    jclass type = env->GetObjectClass(activity);
    jmethodID restart = type != nullptr ? env->GetMethodID(type, "restartForSession", "()V") : nullptr;
    if (restart == nullptr) {
        env->ExceptionClear();
        return false;
    }
    env->CallVoidMethod(activity, restart);
    env->DeleteLocalRef(activity);
    for (;;) {
        std::this_thread::sleep_for(std::chrono::seconds(1));
    }
}

} // namespace AndroidBridge

extern "C" {

// GameActivity.nativeSetTouchState: the on-screen remote (VirtualRemote::TouchButton bits) and the
// phone's motion (shake, tilt -1..1) for player 1. Called from the UI thread on every change.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetTouchState(
    JNIEnv*, jclass, jint buttons, jboolean shake, jfloat tilt)
{
    VirtualRemote::SetTouchState(static_cast<uint32_t>(buttons), shake == JNI_TRUE, tilt);
}

// GameActivity.nativeSetTouchSticks: the on-screen sticks, -1..1 with +y up.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetTouchSticks(
    JNIEnv*, jclass, jfloat leftX, jfloat leftY, jfloat rightX, jfloat rightY)
{
    VirtualRemote::SetTouchSticks(leftX, leftY, rightX, rightY);
}

// GameActivity.nativeApplyDisplaySettings: the Display menu. The aspect (0 original 4:3, 1 16:9,
// 2 fill the screen) and the render scale (480 lines per 1x) apply at the next frame; 4:3 versus a
// widescreen mode only at the next start, since the game reads it at boot.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeApplyDisplaySettings(
    JNIEnv*, jclass, jint aspect, jfloat renderScale, jboolean showFps, jboolean dynamicResolution,
    jint overlayItems, jboolean frameGraph, jboolean thermalControl, jint textureFilter)
{
    aurora_set_texture_filter(static_cast<int>(textureFilter));
    Thermal::SetEnabled(thermalControl == JNI_TRUE);
    settings_overlay::SetOverlayItems(static_cast<uint32_t>(overlayItems));
    settings_overlay::SetFrameGraph(frameGraph == JNI_TRUE);
    // Through the settings overlay, so the game's own settings window shows the same choice. A scale
    // of 0 is "match the screen".
    settings_overlay::SetAspect(aspect < 0 || aspect > 2 ? DisplaySettings::kAspectFill : static_cast<int32_t>(aspect));
    settings_overlay::SetRenderScale(renderScale >= 0.0f ? renderScale : 1.0f);
    settings_overlay::SetShowFps(showFps == JNI_TRUE);
    DisplaySettings::SetDynamicResolution(dynamicResolution == JNI_TRUE);
}

// GameActivity.nativeApplyLiveSettings: settings the in-game menu changes while playing. Upscaler
// 0 off, 1 FSR Light, 2 FSR Full, 3 SGSR; frameskip 0 off, 1 auto, 2 30 FPS lock, 10-59 an FPS Limit.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeApplyLiveSettings(
    JNIEnv*, jclass, jint upscaler, jint frameskip)
{
    if (upscaler >= 0 && upscaler <= 3 && aurora_get_fsr() != upscaler) {
        aurora_set_fsr(static_cast<int>(upscaler));
        RuntimeConfigFile::SetFsr(aurora_get_fsr());
    }
    BasaraFrameskip_SetMode(static_cast<int>(frameskip));
}

// GameActivity.nativeSetRenderFrameskip: the render frameskip while playing (draw 1 frame in N+1, the game keeps
// full speed), 0 off .. 4, from the next frame. At start it comes from Config.toml [video] render_frameskip.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetRenderFrameskip(JNIEnv*, jclass, jint skip)
{
    BasaraRenderSkip_Set(static_cast<int>(skip));
}

// GameActivity.nativeSetSustained: Settings > Performance > Sustained Performance while playing. On
// the CPU boost lets go (cpu_boost.cpp); the window's own mode is set by the activity.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetSustained(JNIEnv*, jclass, jboolean on)
{
    CpuBoost::SetEnabled(on != JNI_TRUE);
}

// GameActivity.nativeSetVSync: Settings > Performance > VSync while playing (the next present).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetVSync(JNIEnv*, jclass, jboolean on)
{
    if (settings_overlay::VSync() != (on == JNI_TRUE)) settings_overlay::SetVSync(on == JNI_TRUE);
}

// GameActivity.nativeApplyCheats: Settings > Cheats (cheats.h). A Once request applies at the next frame.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeApplyCheats(
    JNIEnv*, jclass, jint money, jint amount, jint onceSeq, jboolean infiniteHp, jboolean infiniteBasara,
    jboolean unlockAll, jboolean infiniteBoost)
{
    Cheats::SetFromLauncher(static_cast<int32_t>(money), static_cast<uint32_t>(amount < 0 ? 0 : amount),
                            static_cast<uint32_t>(onceSeq), infiniteHp == JNI_TRUE, infiniteBasara == JNI_TRUE,
                            unlockAll == JNI_TRUE, infiniteBoost == JNI_TRUE);
}

bool UtageLockOnToggle();  // hle/basara_frameskip.cpp
void UtageSetGameSpeed(int percent);  // hle/basara_frameskip.cpp
uint32_t WPAD_HLE_MotorBits();         // hle/input/wpad.cpp
void WPAD_HLE_StopMotors();
void WPAD_HLE_SetRumbleMode(int mode);

// GameActivity.nativeSetTouchPlusPad: Settings > Controls > Two Players (Touch + Gamepad).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetTouchPlusPad(JNIEnv*, jclass, jboolean on)
{
    VirtualRemote::SetTouchPlusPad(on == JNI_TRUE);
}

// GameActivity.nativeSetKeyboardKeys: Settings > Controls > Keyboard Keys (keybinds.h SetAll).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetKeyboardKeys(JNIEnv* env, jclass, jstring keys)
{
    const char* text = keys != nullptr ? env->GetStringUTFChars(keys, nullptr) : nullptr;
    if (text == nullptr) return;
    Keybinds::SetAll(text);
    env->ReleaseStringUTFChars(keys, text);
}

// GameActivity.nativePadNews: gamepads that came, went or changed players since the last call, a line each: '+' or '-', the player
// (0: plays nobody), '|', the name; null for none. As bytes: a pad's name can hold what JNI's own strings can't.
JNIEXPORT jbyteArray JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativePadNews(JNIEnv* env, jclass)
{
    std::string text;
    char name[128];
    s32 port = -1;
    BOOL gone = FALSE;
    while (PADTakeControllerNews(name, sizeof(name), &port, &gone)) {
        int player = 0;
        if (NetplaySession::Active()) {
            player = port == 0 ? NetplaySession::LocalSlot() + 1 : 0;  // this phone's player; the others are not here
        } else {
            for (uint32_t chan = 0; chan < 2 && port >= 0; ++chan) {
                if (VirtualRemote::PadPortFor(chan) == port) player = static_cast<int>(chan) + 1;
            }
        }
        for (char& c : name) {
            if (c == '\n') c = ' ';
        }
        text += text.empty() ? "" : "\n";
        text += gone ? '-' : '+';
        text += static_cast<char>('0' + player);
        text += '|';
        text += name;
    }
    if (text.empty()) return nullptr;
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(text.size()));
    if (bytes != nullptr) {
        env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(text.size()), reinterpret_cast<const jbyte*>(text.data()));
    }
    return bytes;
}

// GameActivity.nativeSetDpadSwitch: Settings > Controls > Gamepad > Switch 固有奥義 with the D-Pad.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetDpadSwitch(JNIEnv*, jclass, jboolean on)
{
    VirtualRemote::SetDpadSwitch(on == JNI_TRUE);
}

// GameActivity.nativeSetRumble: Settings > Controls > Rumble (0 off, 1 gamepad, 2 gamepad and phone).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetRumble(JNIEnv*, jclass, jint mode)
{
    WPAD_HLE_SetRumbleMode(static_cast<int>(mode));
}

// GameActivity.nativeRumbleBits: the Wii Remote motors on now (bit 0 = channel 0), for the phone's vibrator.
JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeRumbleBits(JNIEnv*, jclass)
{
    return static_cast<jint>(WPAD_HLE_MotorBits());
}

// GameActivity.nativeSetGameSpeed: Settings > Performance > Game Speed (100-200%).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetGameSpeed(JNIEnv*, jclass, jint percent)
{
    UtageSetGameSpeed(static_cast<int>(percent));
}

// GameActivity.nativeToggleLockOn: R3 and the touch LOCK button. Returns whether it is now on.
JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeToggleLockOn(JNIEnv*, jclass)
{
    return UtageLockOnToggle() ? JNI_TRUE : JNI_FALSE;
}

// GameActivity.nativeSetCameraDistance: Settings > Display > Camera Distance (cheats.cpp).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetCameraDistance(JNIEnv*, jclass, jfloat distance)
{
    Cheats::SetCameraDistance(static_cast<float>(distance));
}

// GameActivity.nativeSetHideTalk2p: Settings > Display > Talk Box with 2 Players (utage_talk_box.cpp).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetHideTalk2p(JNIEnv*, jclass, jboolean hidden)
{
    UtageTalkBox::SetHidden(hidden != JNI_FALSE);
}

// GameActivity.nativeSetDisableFog: Settings > Performance > Disable Fog (aurora gx.cpp).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetDisableFog(JNIEnv*, jclass, jboolean disabled)
{
    aurora_set_disable_fog(disabled == JNI_TRUE);
}

// GameActivity.nativeSetReduceEffects: Settings > Performance > Reduce Effects (aurora command_processor.cpp).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetReduceEffects(JNIEnv*, jclass, jboolean on)
{
    aurora_set_reduce_effects(on == JNI_TRUE);
}

// GameActivity.onTrimMemory: the system's memory warnings. Aurora lets go of cached textures and idle pipelines at
// the next frame when memory runs low (gfx/memory_guard.cpp; PowerVR GE8320 phones with 3.8 GB ran out of GPU
// memory, 1.0.6.x-1.0.8).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeTrimMemory(JNIEnv*, jclass, jint level)
{
    aurora_on_trim_memory(level);
}

// GameActivity.nativeSetColorAdjust: Settings > Display > Screen Colours (aurora gpu.cpp).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetColorAdjust(JNIEnv*, jclass, jint brightness,
                                                                                        jint contrast, jint saturation,
                                                                                        jint gamma, jboolean fxaa)
{
    aurora_set_color_adjust(brightness, contrast, saturation, gamma, fxaa == JNI_TRUE);
}

// GameActivity.nativeSetGamepadMap: Settings > Controls > Gamepad Buttons (virtual_remote.h).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetGamepadMap(JNIEnv* env, jclass, jstring map)
{
    const char* text = map != nullptr ? env->GetStringUTFChars(map, nullptr) : nullptr;
    VirtualRemote::SetGamepadMap(text != nullptr ? text : "");
    if (text != nullptr) {
        env->ReleaseStringUTFChars(map, text);
    }
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetBattery(JNIEnv*, jclass, jint percent,
                                                                            jfloat tempC)
{
    SetHostBattery(percent, tempC);
}

// GameActivity.pushBattery: the charger, the voltage and the current now, for the log's thermal line.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetPower(JNIEnv*, jclass, jint plugged,
                                                                          jint milliVolt, jint current)
{
    SetHostPower(plugged, milliVolt, current);
}

// GameActivity.nativeSetDeviceName: what this phone is called in room lists.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetDeviceName(JNIEnv* env, jclass, jstring name)
{
    if (name == nullptr) {
        return;
    }
    const char* utf8 = env->GetStringUTFChars(name, nullptr);
    if (utf8 != nullptr) {
        Netplay::SetDeviceName(utf8);
        env->ReleaseStringUTFChars(name, utf8);
    }
}

// GameActivity.nativeSessionActive: whether this run is a LAN session (the menu offers to leave it).
JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSessionActive(JNIEnv*, jclass)
{
    return NetplaySession::Active() ? JNI_TRUE : JNI_FALSE;
}

// GameActivity.nativePrepareToLeave: the menu's "Leave LAN game", before the app restarts the game.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativePrepareToLeave(JNIEnv*, jclass)
{
    NetplayStart::PrepareToLeave();
}

// GameActivity.nativeLanTest: the developer's LAN test in a test build (NetplayUi::SetLanTest): mode
// "host", "join" or "" to stop, the host's address for a join ("" searches the Wi-Fi), the input delay
// in frames (0 automatic).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeLanTest(JNIEnv* env, jclass, jstring mode,
                                                                                    jstring peer, jint delay)
{
    const auto text = [env](jstring value) {
        std::string out;
        if (value != nullptr) {
            if (const char* utf8 = env->GetStringUTFChars(value, nullptr)) {
                out = utf8;
                env->ReleaseStringUTFChars(value, utf8);
            }
        }
        return out;
    };
    NetplayUi::SetLanTest(text(mode), text(peer), static_cast<int>(delay));
}

// GameActivity.nativeLanTestStatus: one line on how that test is going.
JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeLanTestStatus(JNIEnv* env, jclass)
{
    return env->NewStringUTF(NetplayUi::LanTestStatus().c_str());
}

// GameActivity.nativeTap: a tap on the game's menus, as fractions of the screen (netplay_ui.h).
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativePointer(JNIEnv*, jclass, jfloat x, jfloat y,
                                                                      jboolean held)
{
    NetplayUi::Pointer(x, y, held != JNI_FALSE);
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeTap(JNIEnv*, jclass, jfloat x, jfloat y)
{
    NetplayUi::Tap(x, y);
}

// GameActivity.nativeTakeSettings: {render scale, show FPS 1/0, aspect, spinning coins 1/0, frame graph 1/0,
// V-Sync 1/0} when the game's settings
// window changed them since the last call, else null; the app saves them for the next start.
JNIEXPORT jfloatArray JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeTakeSettings(JNIEnv* env, jclass)
{
    float scale = 1.0f;
    bool showFps = false;
    int aspect = DisplaySettings::kAspectFill;
    bool spinningCoins = true;
    bool frameGraph = false;
    bool vsync = false;
    if (!NetplayUi::TakeSettingsChange(scale, showFps, aspect, spinningCoins, frameGraph, vsync)) {
        return nullptr;
    }
    jfloatArray result = env->NewFloatArray(6);
    const jfloat values[6] = {scale, showFps ? 1.0f : 0.0f, static_cast<jfloat>(aspect), spinningCoins ? 1.0f : 0.0f,
                              frameGraph ? 1.0f : 0.0f, vsync ? 1.0f : 0.0f};
    env->SetFloatArrayRegion(result, 0, 6, values);
    return result;
}

// GameActivity.nativeTapScreen: whether a menu that taps drive is up (the app hides its remote).
JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeTapScreen(JNIEnv*, jclass)
{
    return NetplayUi::TapScreenUp() ? JNI_TRUE : JNI_FALSE;
}

// GameActivity.nativeSetBackground: the app left the screen (true) or came back (false). Leaving, the
// game writes a backup Quick Save and pauses (host_suspend.h); nativeGamePaused says when it has.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetBackground(JNIEnv*, jclass, jboolean background)
{
    NetplaySession::SetAway(background != JNI_FALSE);  // in co-op the other player reads why the game waits
    if (background) {
        HostSuspend::RequestPause(true);
        WPAD_HLE_StopMotors();  // a motor left on would buzz until the game came back
        // The shaders built so far go to disk now, off this (UI) thread: the paused game thread
        // never sees SDL's background event, which aurora saves them on, and a swipe out of
        // Recents then ends the process without one.
        std::thread([] { aurora_save_pipeline_caches(); }).detach();
    } else {
        HostSuspend::RequestResume();
    }
}

// GameActivity.nativeSetMenuPause: the Back menu is open (true) or closed (false). A pause without the
// backup save, since the app stays on screen.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetMenuPause(JNIEnv*, jclass, jboolean paused)
{
    if (paused) {
        HostSuspend::RequestPause(false);
        WPAD_HLE_StopMotors();
    } else {
        HostSuspend::RequestResume();
    }
}

// GameActivity.nativeLittleCores: the hot phone took its fast cores away and the game eases off (cpu_boost.h). For a hint
// to the player, once its words are agreed; nothing in the app asks yet.
JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeLittleCores(JNIEnv*, jclass)
{
    return CpuBoost::LittleCoresHold() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeGamePaused(JNIEnv*, jclass)
{
    return HostSuspend::Paused() ? JNI_TRUE : JNI_FALSE;
}

// TextureTools.nativeSnapshot: Settings > Textures > Save On-Screen Textures. The folder the next frames'
// textures go to (aurora gfx.h), or null when there is none or the last snapshot is still busy.
JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeSnapshot(JNIEnv* env, jclass)
{
    char folder[1024];
    return aurora_texture_snapshot(folder, sizeof(folder)) ? env->NewStringUTF(folder) : nullptr;
}

// TextureTools.nativeSnapshotResult: -1 while the snapshot is taken or written, else the textures it wrote.
JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeSnapshotResult(JNIEnv*, jclass)
{
    return static_cast<jint>(aurora_texture_snapshot_result());
}

// TextureTools.nativeReload: Settings > Textures > Reload Textures, with the packs ticked now (one folder a
// line, as BASARA_TEXTURE_PACKS). False when texture replacement is off in this run.
JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeReload(JNIEnv* env, jclass, jstring packs)
{
    const char* text = packs != nullptr ? env->GetStringUTFChars(packs, nullptr) : nullptr;
    const bool reloading = aurora_reload_textures(text);
    if (text != nullptr) {
        env->ReleaseStringUTFChars(packs, text);
    }
    return reloading ? JNI_TRUE : JNI_FALSE;
}

// TextureTools.nativeReloadResult: -1 until the game has reloaded, else the replacements it indexed.
JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeReloadResult(JNIEnv*, jclass)
{
    return static_cast<jint>(aurora_texture_reload_result());
}

// TextureTools.nativeSetWatch: Settings > Textures > Texture Creator Mode while playing.
JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_TextureTools_nativeSetWatch(JNIEnv*, jclass, jboolean on)
{
    aurora_set_texture_watch(on == JNI_TRUE);
}

} // extern "C"

#endif // __ANDROID__
