// Frameskip and Game Speed for Utage (MT Framework's sMain, below), the camera distance and Lock
// Target. Config: [video] frameskip = 0 off, 1 auto, 2 30 fps lock, 10-59 that many frames a second at most
// (FPS Limit, 1.0.8: 50, 45, 40, 20, 15). BASARA_FRAMESKIP overrides it.
#include "hle_stubs.h"
#include "abi_bridge.h"
#include "ppc_runtime.h"
#include "memory.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "thermal.h"
#include "cpu_boost.h"
#include "heat_guard.h"
#include "cheats.h"
#include "gecko.h"
#include "host_suspend.h"
#include "keyboard_menu.h"
#include "live_preview.h"
#include "det_clock.h"
#include "netplay_session.h"
#include "utage_talk_box.h"
#include "utage_view_guard.h"

extern "C" void AuroraSetOwnView(int half);  // aurora GXAurora.h

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cmath>
#include <cstdio>
#include <string>
#include <unordered_map>
#include <cstdlib>
#include <cstring>
#include <thread>

namespace {

using Clock = std::chrono::steady_clock;

// Thermal Control: while the phone runs hot, draw every second frame (the 30 FPS Lock; logic and audio
// stay at 60) for at least kThermalHoldSeconds, so the CPU and GPU do about half the drawing work.
constexpr double kThermalHoldSeconds = 60.0;
constexpr uint64_t kThermalCheckFrames = 60;

const char* ModeName(int value) {
    static thread_local char s_name[24];
    if (value >= 10) {
        std::snprintf(s_name, sizeof(s_name), "fps limit %d", value);
        return s_name;
    }
    return value == 0 ? "off" : value == 1 ? "auto" : "30 fps lock";
}

// The frames-a-second limit a mode sets: 30 for the 30 FPS Lock (2), the value itself for an FPS Limit
// (10-59), none (0) for off and auto.
int CapOf(int mode) { return mode == 2 ? 30 : mode >= 10 && mode < 60 ? mode : 0; }

// A mode from the config, the app or BASARA_FRAMESKIP: 0, 1, 2 or a limit of 10-59 (30 is the lock, 2).
int ValidMode(int value) {
    if (value >= 10 && value < 60) return value == 30 ? 2 : value;
    return std::clamp(value, 0, 2);
}

// -1 until first read. The in-game settings can change it while playing (BasaraFrameskip_SetMode),
// unless BASARA_FRAMESKIP fixed it.
std::atomic<int> g_mode{-1};
std::atomic<bool> g_modeFromEnv{false};
// The launcher's choice from before the first read: GameActivity.onCreate sends it before main()
// has applied env.txt, so deciding then would miss BASARA_FRAMESKIP.
std::atomic<int> g_requested{-1};

int Mode() {
    // Deterministic mode (network play): every device runs the host's mode from boot, and nothing the
    // app or the config says changes it (it decides how far the game steps each frame).
    if (DetClock::Enabled()) {
        static const int s_session = [] {
            const int mode = ValidMode(NetplaySession::SessionFrameskip());
            RT_LOGF(RT_TAG_VI, "frameskip: %s (deterministic mode: the session's)\n", ModeName(mode));
            return mode;
        }();
        return s_session;
    }
    int value = g_mode.load(std::memory_order_relaxed);
    if (value >= 0) return value;
    const int requested = g_requested.load(std::memory_order_relaxed);
    value = requested >= 0 ? requested : RuntimeConfigFile::Frameskip();
    if (const char* env = std::getenv("BASARA_FRAMESKIP")) {
        value = std::atoi(env);
        g_modeFromEnv.store(true, std::memory_order_relaxed);
    }
    value = ValidMode(value);
    int expected = -1;
    if (g_mode.compare_exchange_strong(expected, value, std::memory_order_relaxed)) {
        RT_LOGF(RT_TAG_VI, "frameskip: %s\n", ModeName(value));
    }
    return g_mode.load(std::memory_order_relaxed);
}

} // namespace

void BasaraFrameskip_SetMode(int mode) {
    if (DetClock::Enabled()) return;  // the session's mode stays (Mode)
    mode = ValidMode(mode);
    if (g_mode.load(std::memory_order_relaxed) < 0) {
        g_requested.store(mode, std::memory_order_relaxed);  // decided at the game's first read
        return;
    }
    if (g_modeFromEnv.load(std::memory_order_relaxed)) return;
    if (g_mode.exchange(mode, std::memory_order_relaxed) != mode) {
        RT_LOGF(RT_TAG_VI, "frameskip: %s (changed in game)\n", ModeName(mode));
    }
}

// The player's own mode (the lobby hands the host's to every device: netplay_lobby.cpp).
int BasaraFrameskip_PlayerMode() {
    return Mode();
}

// Utage (MT Framework): sMain (pointer at 0x808F3FD8) times each frame itself (0x80716A60). With
// mFrameWait (+0x40) set it waits out a whole 1/mFps and moves the game by exactly one step
// (mDeltaTime +0x68 = 1); without it mDeltaTime is the real time since the last frame in 1/mFps
// steps, capped at mDeltaTimeLimite (+0x70), and the game moves by that much. The game's fps manager
// (requests 0x800EA524/0x800EA604, applied every frame by 0x800EA558/0x800EA638) runs cutscenes at
// 30 fps with the frame wait, and battles at 60 fps without it but capped at 2 steps, so a phone
// drawing 20 fps played both at two-thirds speed.
// Frameskip Auto (1): the frame wait is never set and the cap at 60 fps is 4 steps, so the game
// keeps real-time speed down to 15 fps (at 30 fps the game's own cap, 16 steps, stays). 30 FPS Lock
// (2): the same, and a 60 fps scene draws at most 30 frames a second (mMaxFps), 2 steps each.
// Off (0) is the game's own behaviour.
namespace {
constexpr uint32_t kUtageMainPtr = 0x808F3FD8u;
int g_utageMode = -1;     // the mode last applied: the player's, or 30 FPS Lock while warm
bool g_utageThermalLock = false;
bool g_utageCoreLock = false;  // CpuBoost::LittleCoresHold, asked every frame
int g_utageHeatCap = 0;        // HeatGuard::FpsCap, likewise
// Game Speed in percent (Settings > Performance, UtageSetGameSpeed), and as last applied.
std::atomic<int> g_utageSpeedPercent{100};
bool g_utageSpeedFromEnv = false;
float g_utageSpeedApplied = 1.0f;
Clock::time_point g_utageThermalSince{};
uint32_t g_utageThermalFrames = 0;
bool g_utageFpsSeen = false;
float g_utageFps = 60.0f;  // the game's last fps request
bool g_utageWaitSeen = false;
bool g_utageBootOver = false;  // the wait went from 1 to 0 once
uint8_t g_utageWait = 0;   // and frame wait request
// The movie player set the frame wait itself since the last fps request: a movie, which Cutscene 60 leaves at 30.
bool g_utageMovieWait = false;
// Two player cameras (UtageLockOnUpdate, every frame, from guest memory: the same on every device): a 2-player
// battle, whose split screen the game itself runs at 30 fps.
bool g_utageTwoPlayers = false;
// Render frameskip (below): pictures shown and frames left undrawn since the last speed summary, a new scene
// seen by the fps apply (the skip starts over), and the skip in force.
uint32_t g_renderShown = 0;
uint32_t g_renderLeftOut = 0;
bool g_renderSceneChange = false;
std::atomic<int> g_renderSkipNow{0};
std::atomic<uint32_t> g_utageFramesTotal{0};  // game frames since boot, drawn or not (BasaraGameFramesTotal)
double g_utageGameSeconds = 0.0;
uint32_t g_utageFrames = 0;
Clock::time_point g_utageStatsStart{};
uint64_t g_utageStatsPaused = 0;  // HostSuspend::PausedNanoseconds() at g_utageStatsStart

float ReadF32(uint32_t addr) {
    const uint32_t bits = Memory::Read32(addr);
    float value;
    std::memcpy(&value, &bits, sizeof(value));
    return value;
}

void WriteF32(uint32_t addr, float value) {
    uint32_t bits;
    std::memcpy(&bits, &value, sizeof(bits));
    Memory::Write32(addr, bits);
}

// Cutscene 60 (Config.toml [video] cutscene_60, on unless false; BASARA_CUTSCENE_60=0/1). The game runs its 3D
// cutscenes at 30 fps with the frame wait, one 1/30 s step a frame: on the Wii those close-ups (detailed faces,
// more lights and characters) could not hold 60, so animation, camera cuts and voices are timed in whole 1/30 s
// steps. At a 60 fps target (frameskip off or auto) the wait is dropped and the cutscene draws up to 59.94 frames
// a second in half steps, sMain's own variable time step that battles use: the same speed, twice the pictures.
// A movie keeps its 30 (g_utageMovieWait), and so does a 2-player battle (g_utageTwoPlayers): its 30 is the game's
// own for two views a frame, and at 60 a phone drew both views twice as often as the game asks, at half speed.
// A movie is open in the game's movie system (0x808F34A8; the render frameskip's check, below): the frame wait
// the movie player sets itself (g_utageMovieWait) may never be seen for a real .mo movie, so both count.
bool MovieOpen();

bool CutsceneSmooth(int mode) {
    // In deterministic mode the session's (the host's) choice, the same on every device.
    static const bool s_on = DetClock::Enabled() ? NetplaySession::SessionCutscene60() : RuntimeConfigFile::Cutscene60();
    return s_on && g_utageFps == 30.0f && mode <= 1 && !g_utageTwoPlayers && !g_utageMovieWait && !MovieOpen();
}

// sMain's deferred requests, as its own setters write them (frame wait 0x807168F0, fps 0x8071691C,
// max fps 0x80716944): its next timing pass applies them.
void UtageRequestWait(uint32_t main) {
    Memory::Write8(main + 0x82u, 1);
    const int mode = g_utageMode >= 0 ? g_utageMode : Mode();
    Memory::Write8(main + 0x8Cu, mode != 0 || CutsceneSmooth(mode) ? 0 : g_utageWait);
}

// sMain::setFrameWait (0x8071696C): at once, restarting its frame clock.
void UtageSetWaitNow(uint32_t main, uint8_t wait) {
    Memory::Write8(main + 0x40u, wait);
    Memory::Write32(main + 0x54u, Memory::Read32(main + 0x4Cu));
    Memory::Write32(main + 0x50u, Memory::Read32(main + 0x48u));
    Memory::Write32(main + 0x5Cu, 0);
    Memory::Write32(main + 0x58u, 0);
    WriteF32(main + 0x68u, 1.0f);
    WriteF32(main + 0x78u, 0.0f);
}

// Game Speed: a 60 fps scene asks for 60 x speed. sMain moves the game by real time x its fps each
// frame, so the game runs that much faster while drawing keeps the display's pace (30 with 30
// FPS Lock, through mMaxFps). Cutscenes (30 fps with the frame wait, voices timed to it) keep
// their speed. The step cap grows with it, up to 6 steps a frame.
void UtageApplyFps(uint32_t main, int mode) {
    const bool cutscene = g_utageFps == 30.0f;
    const float speed = cutscene ? 1.0f : g_utageSpeedApplied;
    const float fps = cutscene ? 29.97f : g_utageFps * speed;
    Memory::Write8(main + 0x80u, 1);
    WriteF32(main + 0x84u, fps);
    Memory::Write8(main + 0x81u, 1);
    // mMaxFps: sMain waits out 1/mMaxFps by the clock (0x80716F24), so any limit paces evenly, 45 as well as 30.
    const float cap = static_cast<float>(CapOf(mode));
    WriteF32(main + 0x88u, CutsceneSmooth(mode) ? 59.94f : cap > 0.0f && !cutscene ? std::min(fps, cap) : fps);
    WriteF32(main + 0x70u, cutscene ? 16.0f : std::min((mode != 0 ? 4.0f : 2.0f) * speed, 6.0f));  // mDeltaTimeLimite
    WriteF32(main + 0x6Cu, cutscene ? 10000.0f : 100.0f);                // mDeltaTimeBorder
}

// Game time per real second (1.00x is full speed), logged every 10 s.
void UtageSpeedStats(uint32_t main) {
    const Clock::time_point now = Clock::now();
    if (g_utageStatsStart == Clock::time_point{}) {
        g_utageStatsStart = now;
        g_utageStatsPaused = HostSuspend::PausedNanoseconds();
        return;
    }
    const float fps = ReadF32(main + 0x38u);
    // The last frame's step, in the scene's own time (a sped-up scene asks for fps x speed).
    const float sceneFps = g_utageFps == 30.0f ? fps : fps / g_utageSpeedApplied;
    if (sceneFps > 0.0f) g_utageGameSeconds += ReadF32(main + 0x68u) / sceneFps;
    ++g_utageFrames;
    g_utageFramesTotal.fetch_add(1, std::memory_order_relaxed);
    // Time paused in the background is left out: it is neither game time nor real playing time.
    const double seconds = std::chrono::duration<double>(now - g_utageStatsStart).count()
            - (HostSuspend::PausedNanoseconds() - g_utageStatsPaused) / 1e9;
    if (seconds < 10.0) return;
    RT_LOGF(RT_TAG_VI, "utage speed: %.2fx, %.1f fps, scene %.0f fps%s, frameskip %s%s, game speed %d%%, "
            "render frameskip %d: %u drawn, %u skipped\n",
            g_utageGameSeconds / seconds, g_utageFrames / seconds, fps,
            Memory::Read8(main + 0x40u) != 0 ? " frame wait" : "", ModeName(Mode()),
            g_utageCoreLock ? " (30 fps: little cores)" : g_utageThermalLock ? " (30 fps: warm)"
            : g_utageHeatCap != 0 ? " (heat guard)" : "", static_cast<int>(g_utageSpeedApplied * 100.0f + 0.5f),
            g_renderSkipNow.load(std::memory_order_relaxed), g_renderShown, g_renderLeftOut);
    g_renderShown = 0;
    g_renderLeftOut = 0;
    g_utageGameSeconds = 0.0;
    g_utageFrames = 0;
    g_utageStatsStart = now;
    g_utageStatsPaused = HostSuspend::PausedNanoseconds();
}
} // namespace

// The fps manager's apply (0x800EA558), every frame before sMain's timing pass.
void UtageRefreshViews();  // the camera distance, below
void UtageLockOnUpdate();  // lock target, below
void UtageRenderSkipFrame(int mode);  // render frameskip, below

// GameActivity.nativeSetGameSpeed: Settings > Performance > Game Speed, in percent (100-200).
extern "C" void UtageSetGameSpeed(int percent) {
    if (DetClock::Enabled()) return;  // network play: every device at 100%
    if (!g_utageSpeedFromEnv) g_utageSpeedPercent.store(std::clamp(percent, 100, 200), std::memory_order_relaxed);
}

// Thermal Control: while the phone is warm (Thermal::Warm, ten seconds ahead) the player's mode
// becomes 30 FPS Lock, held kThermalHoldSeconds past the last warm reading so it does not flap.
// The game keeps full speed (2 steps a frame), the CPU and GPU do half the frames.
// Warm: the 30 FPS Lock, or the player's own limit when it is lower (20, 15).
int ThermalMode(int mode) {
    const int cap = CapOf(mode);
    return cap > 0 && cap < 30 ? mode : 2;
}

// The mode with everything that holds it down now; the heat guard's limit (heat_guard.h) never lifts a lower one.
// In a session with others nothing does, also when it held before the session: every device takes the same steps.
int HeldMode(int mode) {
    if (DetClock::Enabled()) return mode;
    if (g_utageThermalLock || g_utageCoreLock) mode = ThermalMode(mode);
    const int own = CapOf(mode);
    return g_utageHeatCap == 0 || (own > 0 && own <= g_utageHeatCap) ? mode : ValidMode(g_utageHeatCap);
}

int UtageThermalMode(int mode) {
    // Deterministic mode: one warm phone switching its mode would step the game differently from the
    // other devices. The session's mode stays.
    if (DetClock::Enabled()) return mode;
    g_utageCoreLock = CpuBoost::LittleCoresHold();  // it ends by itself, wherever the game is then
    g_utageHeatCap = HeatGuard::FpsCap();
    if (++g_utageThermalFrames % kThermalCheckFrames == 0) {
        const Clock::time_point now = Clock::now();
        const bool warm = Thermal::Warm();
        if (warm && !g_utageThermalLock) {
            g_utageThermalLock = true;
            g_utageThermalSince = now;
            RT_LOGF(RT_TAG_VI, "thermal: warm, drawing at 30 fps (headroom %.2f)\n", Thermal::Headroom());
        } else if (warm) {
            g_utageThermalSince = now;
        } else if (g_utageThermalLock &&
                   now - g_utageThermalSince > std::chrono::duration<double>(kThermalHoldSeconds)) {
            g_utageThermalLock = false;
            RT_LOGF(RT_TAG_VI, "thermal: cooled down, back to the player's frame rate (headroom %.2f)\n",
                    Thermal::Headroom());
        }
    }
    return HeldMode(mode);
}

// The mode in use: the player's, or 30 FPS Lock while Thermal Control or the little cores hold it there (dynamic
// resolution's budget, which kept the 60 fps thresholds through a thermal lock).
int BasaraFrameskip_Mode() {
    return HeldMode(Mode());
}

namespace PcMenu {
void FrameHead(CpuContext* ctx);  // pc_menu.cpp: the PC menu holds the game here while it is open
}
void SaveState_FrameHead(CpuContext* ctx);  // savestate.cpp: a queued save or load, else nothing
namespace UtageRoster { void FrameHead(CpuContext* ctx); }  // utage_roster.cpp: extra characters
extern "C" void UtageFpsApply_HLE(CpuContext* ctx) {
    if (ctx->lr == 0x800CC6D4u) PcMenu::FrameHead(ctx);
    if (ctx->lr == 0x800CC6D4u) SaveState_FrameHead(ctx);
    if (ctx->lr == 0x800CC6D4u) LivePreview::FrameHead();  // Mod Studio live preview: file swaps at a quiet disc
    if (ctx->lr == 0x800CC6D4u) UtageRoster::FrameHead(ctx);
    UtageRefreshViews();
    UtageLockOnUpdate();
    Cheats::Apply();  // Settings > Cheats
    if (ctx->lr == 0x800CC6D4u) Gecko::RunFrame();  // Settings > Cheats > Gecko Codes, once a frame
    const uint32_t main = Memory::Read32(kUtageMainPtr);
    if (main == 0) return;
    const uint32_t manager = static_cast<uint32_t>(ctx->gpr[3]);
    const int mode = UtageThermalMode(Mode());
    bool apply = false;
    if (Memory::Read8(manager + 0x38u) == 1) {
        g_utageFps = ReadF32(manager + 0x3Cu);
        g_utageFpsSeen = true;
        g_utageMovieWait = false;  // a new scene: a movie sets its own wait again
        g_renderSceneChange = true;
        Memory::Write8(manager + 0x38u, 0);
        apply = true;
    }
    if (mode != g_utageMode) {  // first frame, or changed in the in-game settings
        g_utageMode = mode;
        RT_LOGF(RT_TAG_VI, "utage speed: frameskip %s\n", ModeName(mode));
        apply = apply || g_utageFpsSeen;
        if (g_utageWaitSeen) UtageRequestWait(main);
    }
    static const bool s_speedEnv = [] {
        const char* env = std::getenv("UTAGE_GAME_SPEED");
        if (env == nullptr || DetClock::Enabled()) return false;
        g_utageSpeedPercent.store(std::clamp(std::atoi(env), 100, 200), std::memory_order_relaxed);
        g_utageSpeedFromEnv = true;
        return true;
    }();
    (void)s_speedEnv;
    const float speed = static_cast<float>(g_utageSpeedPercent.load(std::memory_order_relaxed)) / 100.0f;
    if (speed != g_utageSpeedApplied) {
        g_utageSpeedApplied = speed;
        RT_LOGF(RT_TAG_VI, "utage speed: game speed %d%%\n", static_cast<int>(speed * 100.0f + 0.5f));
        apply = apply || g_utageFpsSeen;
    }
    // Cutscene 60 follows a movie opening or closing mid-scene (CutsceneSmooth reads MovieOpen).
    static bool s_movieOpen = false;
    if (const bool movie = MovieOpen(); movie != s_movieOpen) {
        s_movieOpen = movie;
        apply = apply || g_utageFpsSeen;
    }
    // And a 2-player battle beginning or ending: its cameras can come after the scene's fps request.
    static bool s_twoPlayers = false;
    if (g_utageTwoPlayers != s_twoPlayers) {
        s_twoPlayers = g_utageTwoPlayers;
        RT_LOGF(RT_TAG_VI, "utage speed: 2-player battle %s (scene %.0f fps)\n", s_twoPlayers ? "on" : "off", g_utageFps);
        apply = apply || g_utageFpsSeen;
    }
    if (apply) {
        UtageApplyFps(main, mode);
        // The fps request can come after this frame's wait request: decide the wait again (Cutscene 60).
        if (g_utageWaitSeen) UtageRequestWait(main);
    }
    // A frame wait set some other way (MT's system properties at boot, the movie player's
    // setFrameWait): kept as the game's choice for Off, cleared for the other modes. Either way it marks a
    // movie, which Cutscene 60 leaves at 30 pictures a second.
    if (Memory::Read8(main + 0x40u) != 0 && Memory::Read8(main + 0x82u) == 0 && (mode != 0 || CutsceneSmooth(mode))) {
        const bool smooth = CutsceneSmooth(mode);
        g_utageMovieWait = true;
        if (smooth) UtageApplyFps(main, mode);
        if (mode != 0) {
            g_utageWait = 1;
            g_utageWaitSeen = true;
            UtageSetWaitNow(main, 0);
            RT_LOGF(RT_TAG_VI, "utage speed: frame wait cleared (scene %.0f fps)\n", ReadF32(main + 0x38u));
        }
    }
    // Render frameskip: sMain's update (0x800CC6B8) calls this once a frame, before its draw phase. A scene's
    // setup calls it too (0x80335A68), in the middle of a frame.
    if (ctx->lr == 0x800CC6D4u) UtageRenderSkipFrame(mode);
    UtageSpeedStats(main);
    // UTAGE_SIM_FRAME_MS: a slow phone on a PC, this much longer every frame (testing the above).
    static const int simMs = [] {
        const char* env = std::getenv("UTAGE_SIM_FRAME_MS");
        return env != nullptr ? std::clamp(std::atoi(env), 0, 200) : 0;
    }();
    if (simMs > 0) std::this_thread::sleep_for(std::chrono::milliseconds(simMs));
}

// sMain::requestFrameWait (0x807168F0): the fps manager's frame wait apply and the movie player's
// restore go through it.
extern "C" void UtageMainRequestFrameWait_HLE(CpuContext* ctx) {
    if (static_cast<uint8_t>(ctx->gpr[4]) != g_utageWait || !g_utageWaitSeen) {
        RT_LOGF(RT_TAG_VI, "utage speed: the game asks for frame wait %u\n", static_cast<uint32_t>(ctx->gpr[4] & 0xFF));
    }
    if (g_utageWait == 1 && (ctx->gpr[4] & 0xFFu) == 0 && !g_utageBootOver) {
        g_utageBootOver = true;
        // The logos ran ahead of real time (vi.cpp: they aren't paced); without this the first wait after them would sit
        // out what they had gained, 25 s on a fast device, and the other device of a session waits as long.
        if (DetClock::Enabled()) DetClock::ResetPacing();
    }
    g_utageWait = static_cast<uint8_t>(ctx->gpr[4]);
    g_utageWaitSeen = true;
    UtageRequestWait(static_cast<uint32_t>(ctx->gpr[3]));
}
bool UtageBootOver() { return g_utageBootOver; }
PPC_NATIVE_OVERRIDE_VOID(800EA558, UtageFpsApply_HLE, (CpuContext* ctx), (ctx));
PPC_NATIVE_OVERRIDE_VOID(807168F0, UtageMainRequestFrameWait_HLE, (CpuContext* ctx), (ctx));

// Render frameskip, as Dolphin's frame skip (Config.toml [video] render_frameskip = 0 off .. 4; BASARA_RENDER_SKIP=0..4
// overrides it; the in-game menu through BasaraRenderSkip_Set): the game moves every frame at full speed and only one
// frame in N+1 is drawn and shown. The screen keeps the last picture in between. Separate from the 30 FPS Lock.
// MT's renderer (sRender, pointer at 0x808F3FF0, vtable 0x808E2B90) runs a frame behind the game. sMain's update
// (0x800CC6B8) first moves everything (sUnit::move 0x80744B4C, each unit's vt+0x20, its animation and joints too).
// Then its draw phase, sRender vt+0x20 (0x8071F5A0, called at 0x800CCB78), has each unit draw itself (sUnit::draw
// 0x80744970, unit vt+0x2C) and the scene and 2D managers queue their work in a command list. The list is sorted and
// kept for the frame's buffer (list +0x216D0, count +0x216D8, 4 bytes a buffer; the buffer, 0 or 1, at +0x16AC).
// None of this issues GX. The next frame's begin (0x8071AEEC: frame counter, buffer flip) runs the list through GX
// (0x8071BAC4), and that frame's end (0x8071AFC4, below) copies the EFB to the XFB (0x8071B3A4: GXCopyDisp and
// GXDrawDone; the post-retrace callback 0x8071B79C flips to it).
// So a frame shows the list of the frame before it, and a list always runs one frame after it was made. A frame is
// shown when its phase is 0 and draws when the next one is shown (phase N). The frames between do neither: sRender's
// vt+0x24 (0x8071B038, a blr) stands in for the draw phase, the list slot it would have filled is emptied (the next
// begin runs no GX, and never a stale list), and the end leaves out the copy: aurora sees no GXCopyDisp and vi.cpp
// presents nothing (it presents only a fresh XFB). With frameskip 1 the frames alternate between drawing and showing.
// The end puts the draw phase back every frame, so a frame drawn some other way (0x807F4C44, the system message
// loop) draws as before.
// Movies (the game's movie system 0x808F34A8 with one open) and the HOME button menu never skip. A cutscene at the
// game's own 30 steps a second never skips (that is 30 pictures already); a Cutscene 60 one skips at most every other
// frame, the 30 pictures the game made it for. Menus and battles skip as set. A new scene, a movie opening or closing
// and a new setting start over: the next picture comes as soon as there is a list for it.
namespace {
constexpr uint32_t kRenderPtr = 0x808F3FF0u;
constexpr uint32_t kRenderDrawSlot = 0x808E2BB0u;  // sRender vt+0x20
constexpr uint32_t kRenderDraw = 0x8071F5A0u;
constexpr uint32_t kRenderNoDraw = 0x8071B038u;    // sRender vt+0x24, a blr
constexpr uint32_t kMovieSystemPtr = 0x808F34A8u;  // the movies open: up to 4 at +0x24, their count at +0x34
constexpr uint32_t kHomeButtonPtr = 0x808F40A4u;   // sHomebutton: open while its state (+0x24) is not 0, 3 or 4
constexpr int kRenderSkipMax = 4;

// One frame of the skip: whether it is shown (its end copies the picture) and whether it draws (makes the next
// frame's list). No guest memory here, so a PC test can run it.
struct RenderSkipPhase {
    int phase = 0;
    int skip = -1;
    bool builtLast = true;  // the frame before drew: its list is there to show
    void Step(int want, bool restart, bool& show, bool& build) {
        if (want != skip || restart) {
            skip = want;
            phase = builtLast ? 0 : want;  // show now if there is a list, else draw now and show the next frame
        }
        show = phase == 0 && builtLast;
        build = phase == skip;
        phase = phase == skip ? 0 : phase + 1;
        builtLast = build;
    }
};

std::atomic<int> g_renderSkipLive{-1};       // the in-game menu's choice (BasaraRenderSkip_Set), -1 none yet
std::atomic<bool> g_renderSkipFixed{false};  // BASARA_RENDER_SKIP is set: the menu is ignored
RenderSkipPhase g_renderPhase;
bool g_renderLeaveOut = false;  // this frame's end leaves out the copy
bool g_renderDrawCut = false;   // the draw phase is out of sRender's vtable

int RenderSkipSetting() {
    // Deterministic mode: the render frameskip changes the game's own draw phase (sRender's vtable and
    // list count), so no device skips any.
    if (DetClock::Enabled()) return 0;
    static const int s_start = [] {
        const char* env = std::getenv("BASARA_RENDER_SKIP");
        g_renderSkipFixed.store(env != nullptr && *env >= '0' && *env <= '4', std::memory_order_relaxed);
        const int value = std::clamp(static_cast<int>(RuntimeConfigFile::RenderFrameskip()), 0, kRenderSkipMax);
        RT_LOGF(RT_TAG_VI, "render frameskip: %d at start (draw 1 frame in %d)%s\n", value, value + 1,
                g_renderSkipFixed.load(std::memory_order_relaxed) ? ", from BASARA_RENDER_SKIP" : "");
        return value;
    }();
    const int live = g_renderSkipLive.load(std::memory_order_relaxed);
    return live >= 0 && !g_renderSkipFixed.load(std::memory_order_relaxed) ? live : s_start;
}

bool MovieOpen() {
    uint32_t movies = 0, count = 0;
    return Memory::TryRead32(kMovieSystemPtr, movies) && movies != 0 && Memory::TryRead32(movies + 0x34u, count) &&
           count != 0;
}

bool HomeMenuOpen() {
    uint32_t home = 0, state = 0;
    return Memory::TryRead32(kHomeButtonPtr, home) && home != 0 && Memory::TryRead32(home + 0x24u, state) &&
           state != 0 && state != 3 && state != 4;
}

void PutDrawBack() {
    if (!g_renderDrawCut) return;
    Memory::Write32(kRenderDrawSlot, kRenderDraw);
    g_renderDrawCut = false;
}
}  // namespace

// GameActivity.nativeSetRenderFrameskip (android_bridge.cpp): the in-game menu, from the next frame.
void BasaraRenderSkip_Set(int skip) {
    skip = std::clamp(skip, 0, kRenderSkipMax);
    if (g_renderSkipLive.exchange(skip, std::memory_order_relaxed) != skip) {
        RT_LOGF(RT_TAG_VI, "render frameskip: %d (set by the app%s)\n", skip,
                g_renderSkipFixed.load(std::memory_order_relaxed) ? "; BASARA_RENDER_SKIP keeps its own" : "");
    }
}

// The skip in force: a picture every 1 + this frames (dynamic resolution's budget).
int BasaraRenderSkip_Effective() {
    return g_renderSkipNow.load(std::memory_order_relaxed);
}

// The scene draws 30 pictures a second and is meant to: not a cutscene that Cutscene 60 draws at 60.
bool BasaraFrameskip_ThirtyFpsScene() {
    return g_utageFps == 30.0f && !CutsceneSmooth(BasaraFrameskip_Mode());
}

// Game frames since boot, drawn or not: the overlay shows them as FPS while a render frameskip draws fewer.
uint32_t BasaraGameFramesTotal() {
    return g_utageFramesTotal.load(std::memory_order_relaxed);
}

// Once a frame, from the fps apply in sMain's update, before sRender's begin.
void UtageRenderSkipFrame(int mode) {
    PutDrawBack();  // the end puts it back; this is for a frame that never got there
    g_renderLeaveOut = false;
    const uint32_t render = Memory::Read32(kRenderPtr);
    if (render == 0) return;
    int want = RenderSkipSetting();
    const char* why = "";
    if (want != 0 && (MovieOpen() || HomeMenuOpen())) {
        want = 0;
        why = ": a movie or the HOME menu";
    } else if (want != 0 && g_utageFps == 30.0f) {
        want = CutsceneSmooth(mode) ? 1 : 0;
        why = ": a cutscene";
    }
    const int before = g_renderPhase.skip;
    bool show = true, build = true;
    g_renderPhase.Step(want, g_renderSceneChange, show, build);
    g_renderSceneChange = false;
    if (want != before && (before >= 0 || want != 0)) {
        RT_LOGF(RT_TAG_VI, "render frameskip: drawing 1 frame in %d%s\n", want + 1, why);
    }
    g_renderSkipNow.store(want, std::memory_order_relaxed);
    if (show) {
        ++g_renderShown;
    } else {
        ++g_renderLeftOut;
    }
    g_renderLeaveOut = !show;
    if (!build) {
        // The slot this frame's draw phase would fill (the begin flips +0x16AC first), emptied: the next begin runs
        // nothing instead of the list from two frames ago.
        const uint32_t slot = (Memory::Read32(render + 0x16ACu) ^ 1u) & 1u;
        Memory::Write32(render + 0x216D8u + 4u * slot, 0);
        Memory::Write32(kRenderDrawSlot, kRenderNoDraw);
        g_renderDrawCut = true;
    }
}

// sRender's end of frame (0x8071AFC4) as the game has it, without the copy for a frame that is not shown, and with
// the draw phase put back in sRender's vtable.
extern "C" void UtageRenderEnd_HLE(CpuContext* ctx) {
    const uint32_t render = static_cast<uint32_t>(ctx->gpr[3]);
    const bool leaveOut = g_renderLeaveOut;
    g_renderLeaveOut = false;
    PutDrawBack();
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t lr = ctx->lr;
    ctx->gpr[1] = sp - 0x10u;  // a guest frame: the callees save their link register in it
    Memory::Write32(sp - 0x10u, sp);
    const uint32_t hi = render + 0x20000u;
    if (Memory::Read8(hi + 0x227Bu) != 0) {  // the frame was begun
        // +0x22279: MT's own "no copy this frame", taken from +0x22278 at the begin (never set in this game).
        if (Memory::Read8(hi + 0x2279u) == 0 && !leaveOut) {
            ctx->gpr[3] = Memory::Read32(kRenderPtr);
            InvokeIndirectCpu(0x8071B3A4u, ctx);
        }
        Memory::Write8(hi + 0x227Bu, 0);
    }
    if (const uint32_t shader = Memory::Read32(0x808F4008u)) {  // sShader vt+0x2C
        ctx->gpr[3] = shader;
        InvokeIndirectCpu(Memory::Read32(Memory::Read32(shader) + 0x2Cu), ctx);
    }
    ctx->gpr[3] = render;
    InvokeIndirectCpu(0x80722D1Cu, ctx);  // frees what the GPU is done with (by sRender's frame counter)
    ctx->gpr[1] = sp;
    ctx->lr = lr;
}
PPC_NATIVE_OVERRIDE_VOID(8071AFC4, UtageRenderEnd_HLE, (CpuContext* ctx), (ctx));

// Demo captions (subtitles for the in-battle cutscenes). The 412 voiced demos (rom/demo/evm, evp, evs) each carry
// an IdCaption unit (uIdCaption, DTI 0x0E286DCF; mMsgId at +0x124, -1 = none, keyed on the demo's 30 fps SDL
// timeline) and the caption message set msg\caption\jpn\caption. Its move (0x802A39F8, vt+0x20) shows string mMsgId
// at the bottom centre through uIdBase::setMessage (0x80341380: x 320, y 418) and hides it once the key moves on,
// but only when the language (sId 0x808F3498 +0x20, read by 0x800EA490) is above 1: the PAL SB3's German, French,
// Spanish and Italian subtitles for its English voices. Utage is always Japanese (0), so no caption ever showed and
// every demo on the disc keeps mMsgId -1. This is the same function without that check: a translation patch's
// caption tracks (mMsgId keys + the caption set) show, and the plain disc still shows nothing. Dolphin and a real Wii
// get the same from the patch's Riivolution memory patch (0x802A3A18: 408100C0 -> 60000000).
// BASARA_CAPTIONS=0 keeps the game's check (no captions).
// The caption's line on the 448-line screen (the game: 418). BASARA_CAPTION_Y moves it, for testing bigger text.
static uint32_t CaptionY() {
    static const uint32_t s_y = [] {
        const char* env = std::getenv("BASARA_CAPTION_Y");
        const int y = env != nullptr ? std::atoi(env) : 0;
        return y > 0 && y < 448 ? static_cast<uint32_t>(y) : 0x1A2u;
    }();
    return s_y;
}

extern "C" void UtageCaptionMove_HLE(CpuContext* ctx) {
    static const bool s_gameCheck = [] {
        const char* env = std::getenv("BASARA_CAPTIONS");
        return env != nullptr && *env == '0';
    }();
    const uint32_t self = static_cast<uint32_t>(ctx->gpr[3]);
    if (s_gameCheck) {
        const uint32_t id = Memory::Read32(0x808F3498u);
        if (id == 0 || Memory::Read32(id + 0x20u) <= 1u) return;  // as the game: nothing at all this frame
    }
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t lr = ctx->lr;
    const uint32_t frame = sp - 0x20u;  // a guest frame: setMessage reads its 9th and 10th arguments at +8 and +0xC
    ctx->gpr[1] = frame;
    Memory::Write32(frame, sp);
    auto setMessage = [&](int32_t msg, uint32_t x, uint32_t y, uint32_t a, uint32_t b, uint32_t c, uint32_t d) {
        Memory::Write32(frame + 8u, 0);
        Memory::Write32(frame + 0xCu, 0);
        ctx->gpr[3] = self;
        ctx->gpr[4] = static_cast<uint32_t>(msg);
        ctx->gpr[5] = x;
        ctx->gpr[6] = y;
        ctx->gpr[7] = a;
        ctx->gpr[8] = b;
        ctx->gpr[9] = c;
        ctx->gpr[10] = d;
        InvokeIndirectCpu(0x80341380u, ctx);
    };
    const uint32_t flags = Memory::Read32(self + 0x18u);
    const uint32_t state = (flags >> 8) & 0xFFu;
    if (state == 0) {
        const int32_t msg = static_cast<int32_t>(Memory::Read32(self + 0x124u));  // mMsgId
        if (msg > -1) {
            Memory::Write32(self + 0x128u, static_cast<uint32_t>(msg));  // the one shown
            Memory::Write32(self + 0x18u, (flags & ~0xFF00u) | 0x100u);
            setMessage(msg, 0x140u, CaptionY(), 0x25u, 0x78u, 1u, 4u);
            RT_LOGF(RT_TAG_VI, "caption: %d shown\n", msg);  // one line a cue: which subtitles a log saw
        }
    } else if (state == 1 && Memory::Read32(self + 0x128u) != Memory::Read32(self + 0x124u)) {
        setMessage(-1, 0u, 0u, 0x64u, 0x5Au, 0u, 1u);  // hide; the next frame shows the new key, if any
        Memory::Write32(self + 0x18u, Memory::Read32(self + 0x18u) & 0xFFFF00FFu);
    }
    ctx->gpr[3] = self;
    InvokeIndirectCpu(0x80340CDCu, ctx);  // uIdBase::move
    ctx->gpr[1] = sp;
    ctx->lr = lr;
}
PPC_NATIVE_OVERRIDE_VOID(802A39F8, UtageCaptionMove_HLE, (CpuContext* ctx), (ctx));

// Camera distance (Settings > Display > Camera Distance, Cheats::CameraDistance). MT's view update
// (calls at 0x80601F68 and 0x80602218; the view is r3 - 0x30: fovY +0xAC, aspect +0xB0, near +0xB4,
// far +0xB8) builds its projection with C_MTXPerspective (0x805B4A60), replaced here. The field of
// view is widened as if the eye stood k times farther back, tan(fov'/2) = k * tan(fov/2), and the
// eye stays where the game put it (moving it back went into walls). The game culls with
// this matrix, so the wider view stays filled. Cutscenes (the game asks for 30 fps) keep their framing.
// The view caches its projection (flag 0x80 at +0x70, set once built) and builds it again only when
// its lens changes, so a new distance clears that flag on the views seen here (once per change, from
// the per-frame fps apply above) and the next frame builds them with it. Battle views use the
// frustum form (C_MTXFrustum 0x805B49C0, flag 0x10), the rest the perspective one.
namespace {
uint32_t g_utageViews[8];
int g_utageViewCount = 0;
float g_utageViewK = 1.0f;

// The battle camera (uBasaraCamera) builds its own projection and hands it to the view, so these
// SDK builds only ever see menu views: the distance is applied where the view loads its matrix
// into GX instead (UtageWidenProjection, below). The views are still logged and refreshed.
bool UtageWidensView(uint32_t, float) { return false; }

void UtageRememberView(uint32_t lr, uint32_t matrix) {
    if (lr != 0x80601F6Cu && lr != 0x8060221Cu && lr != 0x80601F50u && lr != 0x80602200u) return;
    const uint32_t view = matrix - 0x30u;
    for (int i = 0; i < g_utageViewCount; ++i) {
        if (g_utageViews[i] == view) return;
    }
    g_utageViews[g_utageViewCount < 8 ? g_utageViewCount++ : 7] = view;
}

void UtageNoteView(uint32_t lr, const char* form, float a, float b, float n, float f, float k) {
    static uint32_t s_seen[24];
    static int s_count = 0;
    uint32_t bits;
    std::memcpy(&bits, &a, sizeof(bits));
    const uint32_t key = (lr & 0xFFFFu) ^ (bits >> 8);
    for (int i = 0; i < s_count; ++i) {
        if (s_seen[i] == key) return;
    }
    if (s_count == 24) return;
    s_seen[s_count++] = key;
    RT_LOGF(RT_TAG_VI, "camera: %s from %08X (%.3f, %.3f, near %.2f, far %.0f), scene %.0f fps, distance %.2f%s\n",
            form, lr, a, b, n, f, g_utageFps, k, UtageWidensView(lr, k) ? " widened" : "");
}
}  // namespace

// Once a frame (UtageFpsApply_HLE): a new camera distance rebuilds the views' projections.
void UtageRefreshViews() {
    const float k = Cheats::CameraDistance();
    if (k == g_utageViewK) return;
    g_utageViewK = k;
    int cleared = 0;
    for (int i = 0; i < g_utageViewCount; ++i) {
        uint32_t flags = 0;
        if (Memory::TryRead32(g_utageViews[i] + 0x70u, flags) && (flags & 0x80u) != 0 &&
            Memory::TryWrite32(g_utageViews[i] + 0x70u, flags & ~0x80u)) {
            ++cleared;
        }
    }
    RT_LOGF(RT_TAG_VI, "camera: distance %.2f, %d of %d views rebuild\n", k, cleared, g_utageViewCount);
}

// tan(x) from + - * / alone, so every device computes the same bits whatever its libm (bionic changes
// between Android versions, and a PC's is another one). This file is built without fast math and
// without contraction (MKW_PPC_SEMANTIC_RUNTIME_SOURCES), so the operations run exactly as written.
// x is brought into [-pi/4, pi/4] by a multiple k of pi/2 (pi/2 in three parts, fdlibm's), then sin
// and cos of the remainder r by their Taylor series to r^19 and r^18 (the next terms are below 1e-19
// there, under double precision); tan is sin/cos, or -cos/sin for an odd k. The perspective's
// arguments are 0..pi/2.
static double PortableTan(double x) {
    if (!(x == x) || x > 1.0e9 || x < -1.0e9) return std::tan(x);  // NaN or absurd: never a camera angle
    constexpr double kTwoOverPi = 6.36619772367581382433e-01;
    constexpr double kPio2_1 = 1.57079632673412561417e+00;
    constexpr double kPio2_2 = 6.07710050630396597660e-11;
    constexpr double kPio2_3 = 2.02226624871116645580e-21;
    const double k = std::floor(x * kTwoOverPi + 0.5);
    double r = x - k * kPio2_1;
    r = r - k * kPio2_2;
    r = r - k * kPio2_3;
    const double r2 = r * r;
    // (-1)^n / (2n+1)! and (-1)^n / (2n)!, n = 0..9.
    static constexpr double kSin[] = {1.0, -1.0 / 6.0, 1.0 / 120.0, -1.0 / 5040.0, 1.0 / 362880.0,
                                      -1.0 / 39916800.0, 1.0 / 6227020800.0, -1.0 / 1307674368000.0,
                                      1.0 / 355687428096000.0, -1.0 / 121645100408832000.0};
    static constexpr double kCos[] = {1.0, -1.0 / 2.0, 1.0 / 24.0, -1.0 / 720.0, 1.0 / 40320.0,
                                      -1.0 / 3628800.0, 1.0 / 479001600.0, -1.0 / 87178291200.0,
                                      1.0 / 20922789888000.0, -1.0 / 6402373705728000.0};
    double s = kSin[9];
    double c = kCos[9];
    for (int n = 8; n >= 0; --n) {
        s = s * r2 + kSin[n];
        c = c * r2 + kCos[n];
    }
    s = s * r;
    const bool odd = (static_cast<int64_t>(k) & 1) != 0;
    return odd ? -c / s : s / c;
}

// atan(x) for x >= 0, portable in the same way (sqrt is exact everywhere): 1/x above 1, two half-angle steps
// (atan x = 2 atan(x / (1 + sqrt(1 + x^2)))) bring it below 0.2, then the series to r^25.
static double PortableAtan(double x) {
    if (!(x > 0.0)) return 0.0;
    const bool over = x > 1.0;
    double r = over ? 1.0 / x : x;
    r = r / (1.0 + std::sqrt(1.0 + r * r));
    r = r / (1.0 + std::sqrt(1.0 + r * r));
    const double r2 = r * r;
    double s = 1.0 / 25.0;
    for (int n = 23; n >= 1; n -= 2) s = 1.0 / n - s * r2;
    const double a = 4.0 * (s * r);
    return over ? 1.57079632679489661923 - a : a;
}

// A field of view (degrees) as if the eye stood k times farther back, 120 at most. The value goes into guest
// memory, which co-op compares between phones.
static float WiderFieldOfView(float fov, float k) {
    constexpr double kDeg = 0.01745329251994329577;
    const double wide = 2.0 * PortableAtan(PortableTan(fov * 0.5 * kDeg) * std::min(k, 2.0f)) / kDeg;
    return std::min(120.0f, static_cast<float>(wide));
}

// C_MTXFrustum(m, t, b, l, r, n, f) as the SDK computes it; a wider battle view scales t, b, l and r.
extern "C" void UtageMTXFrustum_HLE(CpuContext* ctx) {
    const uint32_t m = static_cast<uint32_t>(ctx->gpr[3]);
    float t = static_cast<float>(ctx->fpr[1].d), b = static_cast<float>(ctx->fpr[2].d);
    float l = static_cast<float>(ctx->fpr[3].d), r = static_cast<float>(ctx->fpr[4].d);
    const float n = static_cast<float>(ctx->fpr[5].d), f = static_cast<float>(ctx->fpr[6].d);
    const float k = Cheats::CameraDistance();
    UtageRememberView(ctx->lr, m);
    UtageNoteView(ctx->lr, "frustum", r - l, t - b, n, f, k);
    if (UtageWidensView(ctx->lr, k)) {
        const float s = std::min(k, 2.0f);
        t *= s;
        b *= s;
        l *= s;
        r *= s;
    }
    const float two_n = 2.0f * n;
    const float w = 1.0f / (r - l), h = 1.0f / (t - b), depth = 1.0f / (f - n);
    const float out[16] = {two_n * w, 0.0f, w * (r + l), 0.0f, 0.0f, two_n * h, h * (t + b), 0.0f,
                           0.0f, 0.0f, -n * depth, depth * -(f * n), 0.0f, 0.0f, -1.0f, 0.0f};
    for (int i = 0; i < 16; ++i) {
        uint32_t bits;
        std::memcpy(&bits, &out[i], sizeof(bits));
        Memory::Write32(m + 4u * static_cast<uint32_t>(i), bits);
    }
}
PPC_NATIVE_OVERRIDE_VOID(805B49C0, UtageMTXFrustum_HLE, (CpuContext* ctx), (ctx));

extern "C" void UtageMTXPerspective_HLE(CpuContext* ctx) {
    const uint32_t m = static_cast<uint32_t>(ctx->gpr[3]);
    const float fov = static_cast<float>(ctx->fpr[1].d);
    const float aspect = static_cast<float>(ctx->fpr[2].d);
    const float n = static_cast<float>(ctx->fpr[3].d);
    const float f = static_cast<float>(ctx->fpr[4].d);
    constexpr float kDegToRad = 0.01745329238f;  // the SDK's constant (SDA2 0x808FE2AC)
    float fovY = fov;
    const float k = Cheats::CameraDistance();
    UtageRememberView(ctx->lr, m);
    UtageNoteView(ctx->lr, "perspective", fov, aspect, n, f, k);
    if (UtageWidensView(ctx->lr, k) && fov > 1.0f && fov < 150.0f) {
        const float wide = 2.0f * std::atan(std::tan(fov * 0.5f * kDegToRad) * k) / kDegToRad;
        fovY = std::min(wide, 120.0f);
    }
    // C_MTXPerspective as the SDK computes it (Mtx44, row-major). The tangent is PortableTan, not the
    // host's libm: the matrix lands in guest memory, which network play compares between phones.
    const float cot = 1.0f / static_cast<float>(PortableTan(static_cast<double>(kDegToRad * (0.5f * fovY))));
    const float depth = 1.0f / (f - n);
    const float out[16] = {cot / aspect, 0.0f, 0.0f, 0.0f, 0.0f, cot, 0.0f, 0.0f,
                           0.0f, 0.0f, -n * depth, depth * -(f * n), 0.0f, 0.0f, -1.0f, 0.0f};
    for (int i = 0; i < 16; ++i) {
        uint32_t bits;
        std::memcpy(&bits, &out[i], sizeof(bits));
        Memory::Write32(m + 4u * static_cast<uint32_t>(i), bits);
    }
}
PPC_NATIVE_OVERRIDE_VOID(805B4A60, UtageMTXPerspective_HLE, (CpuContext* ctx), (ctx));

// GXSetProjection (gx_transform.cpp) with a perspective matrix: MT's view loads its projection
// from 0x80602218 (return address 0x80602234), the battle camera's included (aspect 1.905 on PC).
// Widened as if the eye stood k times farther back: x and y scale over k. Cutscenes keep theirs.
// The game still culls with its own frustum, so things at the new edges can appear late.

// Lock target (R3, the touch LOCK button; BASARA_LOCKON=1 forces it on for a PC test): the camera
// turns toward an enemy general or a named enemy officer (never a plain soldier) by moving the right stick as a
// player would, so the game's own camera (its shakes, zooms, collision) does the turning and the
// player's own right stick always wins. From battle memory dumps: sUnit (pointer at 0x808F4020)
// keeps 64 move lines of 0x18 bytes from +0x20, each with its first unit at +0xC, and units chain
// through +0xC. Line 12 holds the generals (uPlNNN: the player and the computer's), line 20 the
// soldiers and captains (uEmNN), line 38 the player camera (uPlCamera: eye +0x30, look-at +0x50,
// player +0x2E8). Every unit's position is at +0x30. Line 10 holds every actor's uActorInfo (its unit at
// +0x1C0): a named officer's carries its name index at +0x1D8 (6, 7, 8.. in order; -1 for a plain
// soldier) and a general's the flag 0x2000 at +0x248, which is what the game's own life gauges read
// (0x802EEF08) to keep a named enemy's gauge up at any distance. Its army (cArmy, +0x280) keeps
// the side it fights on at +0x128: the player's 0, and in a three-way battle (Matsunaga against
// Date and Takeda) the other armies 1 and 2. Units on the player's side are never locked.
namespace {
constexpr uint32_t kUtageUnitPtr = 0x808F4020u;
constexpr int kLineActorInfo = 10, kLineGenerals = 12, kLineEnemies = 20, kLineCamera = 38;
constexpr float kLockRange = 3500.0f;  // battle units: a character runs about 500 a second
std::atomic<bool> g_lockRequested{false};
std::atomic<float> g_lockStickX{0.0f};
std::atomic<float> g_playerStickX{0.0f};  // the player's own right stick, for the flick that switches targets
bool g_lockFresh = true;                  // no target yet since the lock went on: a wider cone
bool g_lockTurning = false;               // turning toward the target (it left the comfortable middle)
float g_lockStickSmooth = 0.0f;
bool g_utageInBattle = false;  // the player camera exists (camera zoom applies only then)
// The player cameras whose field of view the distance widened: one, or both of a co-op battle in the game's order.
struct WidenedCamera {
    uint32_t camera = 0;
    float base = 0.0f;     // its field of view as the game set it
    float written = 0.0f;  // and as written here
};
WidenedCamera g_fovCameras[2];
uint32_t g_lockTarget = 0;
float g_lockSign = -1.0f;  // with the game's default camera (both PC tests); learned below all the same
int g_lockProbe = 0;
bool g_lockSignKnown = false;  // a probe showed which way the stick turns the camera
float g_lockProbeYaw = 0.0f;   // the camera heading when the probe began
float g_lockProbeDir = 0.0f;   // and the stick direction it holds
float g_lockTurnDir = 0.0f;    // the way the camera is turning (kept while the target is behind)

struct LockVec {
    float x, y, z;
};

LockVec UnitPos(uint32_t unit, uint32_t offset = 0x30u) {
    return {ReadF32(unit + offset), ReadF32(unit + offset + 4u), ReadF32(unit + offset + 8u)};
}

// An MT object's class: vtable slot 6 is getDTI, a lis/addi/blr returning its MtDTI, whose +4 is
// the class name. Cached per vtable.
const std::string& UnitClass(uint32_t obj) {
    static std::unordered_map<uint32_t, std::string> s_names;
    static const std::string s_none;
    uint32_t vt = 0;
    if (obj == 0 || !Memory::TryRead32(obj, vt) || vt < 0x80000000u) return s_none;
    if (const auto it = s_names.find(vt); it != s_names.end()) return it->second;
    std::string name;
    uint32_t fn = 0, i0 = 0, i1 = 0, i2 = 0, namePtr = 0;
    if (Memory::TryRead32(vt + 0x18u, fn) && Memory::TryRead32(fn, i0) && Memory::TryRead32(fn + 4u, i1) &&
        Memory::TryRead32(fn + 8u, i2) && (i0 >> 26) == 15u && (i1 >> 26) == 14u && i2 == 0x4E800020u) {
        const uint32_t dti = ((i0 & 0xFFFFu) << 16) +
                             static_cast<uint32_t>(static_cast<int32_t>(static_cast<int16_t>(i1 & 0xFFFFu)));
        if (Memory::TryRead32(dti + 4u, namePtr)) {
            for (uint32_t k = 0; k < 48; k += 4) {
                uint32_t word = 0;
                if (!Memory::TryRead32(namePtr + k, word)) break;
                bool end = false;
                for (int b = 3; b >= 0 && !end; --b) {
                    const char c = static_cast<char>((word >> (8 * b)) & 0xFFu);
                    if (c == 0) end = true; else name.push_back(c);
                }
                if (end) break;
            }
        }
    }
    return s_names.emplace(vt, std::move(name)).first->second;
}

bool ClassIs(uint32_t obj, const char* prefix) {
    return UnitClass(obj).rfind(prefix, 0) == 0;
}

uint32_t LineHead(uint32_t unitSystem, int line) {
    uint32_t head = 0;
    Memory::TryRead32(unitSystem + 0x20u + 0x18u * static_cast<uint32_t>(line) + 0xCu, head);
    return head;
}

template <typename F>
void ForEachUnit(uint32_t unitSystem, int line, F&& visit) {
    uint32_t unit = LineHead(unitSystem, line);
    for (int n = 0; unit != 0 && n < 512; ++n) {
        visit(unit);
        if (!Memory::TryRead32(unit + 0xCu, unit)) break;
    }
}

bool IsGeneral(uint32_t unit, uint32_t player) {
    if (unit == player) return false;
    const std::string& c = UnitClass(unit);
    return c.size() == 6 && c.rfind("uPl", 0) == 0;  // uPlNNN, not uPlCamera or uPlWep
}

// This frame's actors: the named enemies worth a lock (officers with a name, general-class units)
// and the units on the player's side.
struct LockActors {
    uint32_t named[64];
    uint32_t friends[128];
    int namedCount = 0, friendCount = 0;
    bool sideKnown = false;
    uint32_t playerSide = 0;
    bool Named(uint32_t unit) const { return std::find(named, named + namedCount, unit) != named + namedCount; }
    bool Friend(uint32_t unit) const { return std::find(friends, friends + friendCount, unit) != friends + friendCount; }
};

bool ActorSide(uint32_t info, uint32_t& side) {
    uint32_t army = 0;
    return Memory::TryRead32(info + 0x280u, army) && army != 0 && ClassIs(army, "cArmy") &&
           Memory::TryRead32(army + 0x128u, side);
}

LockActors CollectActors(uint32_t unitSystem, uint32_t player) {
    LockActors actors;
    ForEachUnit(unitSystem, kLineActorInfo, [&](uint32_t info) {
        uint32_t unit = 0;
        if (!actors.sideKnown && Memory::TryRead32(info + 0x1C0u, unit) && unit == player && player != 0 &&
            ClassIs(info, "uActorInfo")) {
            actors.sideKnown = ActorSide(info, actors.playerSide);
        }
    });
    ForEachUnit(unitSystem, kLineActorInfo, [&](uint32_t info) {
        uint32_t unit = 0, index = 0, flags = 0, side = 0;
        if (!Memory::TryRead32(info + 0x1C0u, unit) || unit == 0 || unit == player || !ClassIs(info, "uActorInfo")) return;
        if (actors.sideKnown && ActorSide(info, side) && side == actors.playerSide) {
            if (actors.friendCount < 128) actors.friends[actors.friendCount++] = unit;
            return;
        }
        if (actors.namedCount < 64 && Memory::TryRead32(info + 0x1D8u, index) && Memory::TryRead32(info + 0x248u, flags) &&
            (static_cast<int32_t>(index) >= 0 || (flags & 0x2000u) != 0)) {
            actors.named[actors.namedCount++] = unit;
        }
    });
    return actors;
}

void LockOff() {
    g_lockStickX.store(0.0f, std::memory_order_relaxed);
    g_lockTarget = 0;
    g_lockFresh = true;
    g_lockTurning = false;
    g_lockStickSmooth = 0.0f;
    g_lockTurnDir = 0.0f;
}
}  // namespace

// extern "C": android_bridge.cpp declares it inside its JNI extern "C" block.
extern "C" bool UtageLockOnToggle() {
    const bool on = !g_lockRequested.load(std::memory_order_relaxed);
    g_lockRequested.store(on, std::memory_order_relaxed);
    RT_LOGF(RT_TAG_VI, "lock: %s\n", on ? "on" : "off");
    return on;
}

float UtageLockOnStickX() { return g_lockStickX.load(std::memory_order_relaxed); }
void UtageLockOnPlayerStick(float x) { g_playerStickX.store(x, std::memory_order_relaxed); }

// Two players share the picture, player 1 above (each device may show its own half only): the roster's HUD (game thread).
bool UtageSplitScreen() { return g_utageTwoPlayers; }

// Where a keyboard's arrows and Enter are used: a KeyboardMenu::Place. sMain +0x60 / +0x64 as utage_roster.cpp BattlePaused reads
// them. The guest thread, where the pads are read.
int UtageKeyPlace() {
    uint32_t mediator = 0, main = 0, phase = 0, runs = 1, stop = 0;
    if (Memory::TryRead32(0x808F3498u, mediator) && mediator != 0) Memory::TryRead32(mediator + 0x19Cu, phase);
    if (Memory::TryRead32(kUtageMainPtr, main) && main != 0) {
        Memory::TryRead32(main + 0x60u, runs);
        Memory::TryRead32(main + 0x64u, stop);  // its first byte
    }
    return KeyboardMenu::PlaceOf(g_utageInBattle, phase, runs == 0 && (stop >> 24) != 0);
}

// Once a frame (UtageFpsApply_HLE, game thread).
void UtageLockOnUpdate() {
    static const bool s_forced = std::getenv("BASARA_LOCKON") != nullptr;
    if (s_forced) g_lockRequested.store(true, std::memory_order_relaxed);
    {
        uint32_t sys = 0;
        const uint32_t camera = Memory::TryRead32(kUtageUnitPtr, sys) && sys != 0 ? LineHead(sys, kLineCamera) : 0u;
        g_utageInBattle = camera != 0 && UnitClass(camera) == "uPlCamera";
        int views = 0;
        if (camera != 0) ForEachUnit(sys, kLineCamera, [&](uint32_t u) { views += UnitClass(u) == "uPlCamera" ? 1 : 0; });
        g_utageTwoPlayers = views >= 2;
        UtageTalkBox::Update(g_utageTwoPlayers);
        UtageViewGuard::Update(g_utageInBattle ? camera : 0u);
        // Co-op: each device draws its own player's half of the split screen over the whole screen (player 1's is the
        // upper one), about half the drawing. Host only: the game still draws both halves the same on every device.
        // BASARA_OWN_VIEW=0/1 picks the half without a session (a replay), off keeps the split screen.
        static const int s_forced = [] {
            const char* env = std::getenv("BASARA_OWN_VIEW");
            return env == nullptr ? -2 : *env == '0' ? 0 : *env == '1' ? 1 : -1;
        }();
        const int half = s_forced != -2 ? s_forced : NetplaySession::LocalSlot();
        static int s_half = -1;
        if (const int want = g_utageTwoPlayers && half <= 1 ? half : -1; want != s_half) {
            s_half = want;
            AuroraSetOwnView(want);
        }
        // Camera distance: the player camera's own field of view (uCamera mFov, +0x2C, degrees; 40
        // in battle), widened as if the eye stood k times farther back. Its projection (+0x100), the
        // culling and every screen position the game derives from it (enemy names, markers) follow,
        // where widening only the GX projection left the names behind. A value that differs from
        // the one written here is the game's own new one.
        // In a 2-player battle both players' cameras, on one device and in co-op (there on every device alike): its 30 fps
        // are the game's own there. A cutscene also asks for the frame wait, which the battle doesn't.
        const bool two = g_utageTwoPlayers;
        const float k = Cheats::CameraDistance();
        const auto widen = [&](uint32_t unit, WidenedCamera& c) {
            const float current = ReadF32(unit + 0x2Cu);
            if (unit != c.camera) {
                c.camera = unit;
                c.base = current;
            } else if (current != c.written) {
                c.base = current;
            }
            const bool wide = k > 1.0f && (g_utageFps != 30.0f || (two && g_utageWait == 0)) && c.base > 1.0f && c.base < 150.0f;
            const float want = wide ? WiderFieldOfView(c.base, k) : c.base;
            if (want != current) {
                uint32_t bits;
                std::memcpy(&bits, &want, sizeof(bits));
                Memory::TryWrite32(unit + 0x2Cu, bits);
                static float s_logged = 0.0f;
                if (s_logged != want) {
                    s_logged = want;
                    RT_LOGF(RT_TAG_VI, "camera: battle field of view %.1f -> %.1f (distance %.2f%s)\n", c.base, want, k,
                            two ? ", both players" : "");
                }
            }
            c.written = want;
        };
        uint32_t cameras[2] = {g_utageInBattle ? camera : 0u, 0u};
        if (two) {
            int n = 0;
            ForEachUnit(sys, kLineCamera, [&](uint32_t u) {
                if (n < 2 && UnitClass(u) == "uPlCamera") cameras[n++] = u;
            });
        }
        // The second one may become the first while it is wide: what is known of it goes with it, or it would be widened twice. In a
        // session the places count as in 1.0.9, for the other device's sake.
        if (cameras[0] != 0 && cameras[0] == g_fovCameras[1].camera && !NetplaySession::Active()) std::swap(g_fovCameras[0], g_fovCameras[1]);
        for (int i = 0; i < 2; ++i) {
            if (cameras[i] != 0) widen(cameras[i], g_fovCameras[i]);
            else g_fovCameras[i] = {};
        }
    }
    // BASARA_LOCK_DUMP=1: the player cameras on line 38 and their players' positions every 2 s (which camera
    // is whose in a 2-player battle).
    static const bool s_lockDump = std::getenv("BASARA_LOCK_DUMP") != nullptr;
    if (s_lockDump) {
        static int s_dumpFrames = 0;
        uint32_t dumpSys = 0;
        if (++s_dumpFrames >= 120 && Memory::TryRead32(kUtageUnitPtr, dumpSys) && dumpSys != 0) {
            s_dumpFrames = 0;
            int n = 0;
            ForEachUnit(dumpSys, kLineCamera, [&](uint32_t u) {
                if (UnitClass(u) != "uPlCamera") return;
                uint32_t pl = 0;
                Memory::TryRead32(u + 0x2E8u, pl);
                const LockVec p = pl != 0 ? UnitPos(pl) : LockVec{0, 0, 0};
                RT_LOGF(RT_TAG_VI, "lock dump: camera %d %08X player %08X %s at %.0f %.0f %.0f\n", n++, u, pl,
                        pl != 0 ? UnitClass(pl).c_str() : "-", p.x, p.y, p.z);
            });
        }
    }
    // In a 2-player battle line 38 holds one player camera each, player 1's first. Network play: each
    // device locks with its own player's camera (its slot's); the stick the lock moves is sent as that
    // device's input, so the lock stays in step on every device.
    const int slot = std::max(NetplaySession::LocalSlot(), 0);
    if (!g_lockRequested.load(std::memory_order_relaxed)) {
        LockOff();
        return;
    }
    uint32_t sys = 0;
    if (!Memory::TryRead32(kUtageUnitPtr, sys) || sys == 0) return LockOff();
    uint32_t cam = 0;
    int playerCameras = 0;
    ForEachUnit(sys, kLineCamera, [&](uint32_t u) {
        if (UnitClass(u) != "uPlCamera") return;
        if (playerCameras++ == slot) cam = u;
    });
    // Cutscenes run their scene at 30 fps: hands off. A 2-player battle (split screen, co-op) runs at 30 fps too,
    // so with two player cameras 30 fps is still the battle (PC co-op test, 2026-12-19: no lock for either player).
    if (g_utageFps == 30.0f && playerCameras < 2) return LockOff();
    if (cam == 0 || UnitClass(cam) != "uPlCamera") return LockOff();  // not in a battle (or no camera of this player's)
    uint32_t player = 0;
    Memory::TryRead32(cam + 0x2E8u, player);
    const LockVec eye = UnitPos(cam, 0x30u), look = UnitPos(cam, 0x50u);
    const LockVec me = (player != 0 && ClassIs(player, "uPl")) ? UnitPos(player) : look;
    float fx = look.x - eye.x, fz = look.z - eye.z;
    const float flen = std::sqrt(fx * fx + fz * fz);
    if (!(flen > 1.0f)) return LockOff();
    fx /= flen;
    fz /= flen;
    const auto distance = [&](const LockVec& t) {
        const float dx = t.x - me.x, dz = t.z - me.z;
        return std::sqrt(dx * dx + dz * dz);
    };
    // Framed from the player, as Elden Ring frames a lock: the camera should look along
    // player -> target, with the target anywhere in a comfortable middle of the screen.
    const auto angleTo = [&](const LockVec& t) {  // signed, from the view's heading to player -> target
        const float dx = t.x - me.x, dz = t.z - me.z;
        return std::atan2(fx * dz - fz * dx, fx * dx + fz * dz);
    };
    const auto alive = [&](uint32_t unit) {
        const LockVec t = UnitPos(unit);
        return t.x != 0.0f || t.z != 0.0f;
    };
    // A flick of the player's own right stick (from rest to past 0.8) moves the lock to the next
    // enemy on that side.
    static bool s_flickArmed = true;
    int flick = 0;
    const float own = g_playerStickX.load(std::memory_order_relaxed);
    if (std::fabs(own) < 0.3f) {
        s_flickArmed = true;
    } else if (s_flickArmed && std::fabs(own) > 0.8f) {
        s_flickArmed = false;
        flick = own > 0.0f ? 1 : -1;
    }
    const LockActors actors = CollectActors(sys, player);
    // The target stays until it is defeated (unlinked from its line, its slot reused) or far away.
    if (g_lockTarget != 0) {
        bool present = false;
        ForEachUnit(sys, kLineGenerals, [&](uint32_t u) { present = present || (u == g_lockTarget && IsGeneral(u, player) && !actors.Friend(u)); });
        ForEachUnit(sys, kLineEnemies, [&](uint32_t u) { present = present || (u == g_lockTarget && actors.Named(u)); });
        if (!present || !alive(g_lockTarget) || distance(UnitPos(g_lockTarget)) > kLockRange * 1.5f) {
            g_lockTarget = 0;
            g_lockTurning = false;
        }
    }
    // Generals and named officers only (the user: plain soldiers are left alone), a general
    // preferred unless an officer is clearly nearer.
    const auto pick = [&](float cone, float side, float fromAngle) {
        uint32_t best = 0;
        float bestScore = 1e30f;
        const auto consider = [&](uint32_t u, float rank) {
            if (u == g_lockTarget || !alive(u)) return;
            const LockVec t = UnitPos(u);
            const float d = distance(t), a = angleTo(t);
            if (d > kLockRange || std::fabs(a) > cone) return;
            float score = rank + d + 600.0f * std::fabs(a);  // near and near the middle
            if (side != 0.0f) {  // a flick: the next one on that side of the current target
                const float delta = (a - fromAngle) * side;
                if (delta < 0.05f) return;
                score = rank + 1000.0f * delta + 0.2f * d;
            }
            if (score < bestScore) {
                bestScore = score;
                best = u;
            }
        };
        ForEachUnit(sys, kLineGenerals, [&](uint32_t u) { if (IsGeneral(u, player) && !actors.Friend(u)) consider(u, 0.0f); });
        ForEachUnit(sys, kLineEnemies, [&](uint32_t u) { if (actors.Named(u) && ClassIs(u, "uEm")) consider(u, 800.0f); });
        return best;
    };
    if (flick != 0 && g_lockTarget != 0) {
        // The stick turns the view toward angles of sign g_lockSign, so that is "right" here.
        if (const uint32_t next = pick(3.2f, static_cast<float>(flick) * g_lockSign, angleTo(UnitPos(g_lockTarget)))) {
            g_lockTarget = next;
            g_lockTurning = true;
            RT_LOGF(RT_TAG_VI, "lock: switched to %s at %.0f\n", UnitClass(next).c_str(), distance(UnitPos(next)));
        }
    }
    if (g_lockTarget == 0) {
        // A new lock looks a little wider; after a target falls only enemies already in front are
        // taken, so the camera never swings around to one behind.
        g_lockTarget = pick(g_lockFresh ? 1.75f : 1.2f, 0.0f, 0.0f);
        if (g_lockTarget == 0) {
            g_lockStickSmooth = 0.0f;
            g_lockTurning = false;
            g_lockStickX.store(0.0f, std::memory_order_relaxed);
            static int s_waitFrames = 0;
            if (++s_waitFrames >= 300) {
                s_waitFrames = 0;
                float nearest = 1e30f;
                for (int n = 0; n < actors.namedCount; ++n) nearest = std::min(nearest, distance(UnitPos(actors.named[n])));
                RT_LOGF(RT_TAG_VI, "lock: waiting, %d named enemies (nearest %.0f), %d on the player's side %u%s\n",
                        actors.namedCount, actors.namedCount ? nearest : 0.0f, actors.friendCount, actors.playerSide,
                        actors.sideKnown ? "" : " (side unknown)");
            }
            return;  // armed: waits for an enemy in front
        }
        g_lockFresh = false;
        RT_LOGF(RT_TAG_VI, "lock: target %s at %.0f (%d named enemies, %d on the player's side %u%s)\n",
                UnitClass(g_lockTarget).c_str(), distance(UnitPos(g_lockTarget)), actors.namedCount, actors.friendCount,
                actors.playerSide, actors.sideKnown ? "" : ", side unknown");
    }
    const LockVec t = UnitPos(g_lockTarget);
    const float angle = angleTo(t), d = distance(t);
    // Turn only when the target leaves a comfortable middle, and stop once it is well inside it.
    // Up close (sword range) the middle is much wider: a general circling the player swung the
    // camera back and forth.
    const bool close = d < 450.0f;
    const float outer = close ? 0.75f : 0.32f;  // about 43 / 18 degrees
    const float inner = close ? 0.35f : 0.17f;  // about 20 / 10 degrees (7 kept it steering for seconds)
    if (std::fabs(angle) > outer) g_lockTurning = true;
    else if (std::fabs(angle) < inner) g_lockTurning = false;
    float want = 0.0f;
    if (g_lockTurning) {
        const float mag = std::clamp(0.4f + (std::fabs(angle) - inner) * 1.2f, 0.4f, close ? 0.55f : 0.85f);
        // Straight behind, the angle flips between +180 and -180 as the target moves: the turn
        // keeps its way until the target is back past the side (PC test: the stick flipped).
        float dir = angle > 0.0f ? 1.0f : -1.0f;
        if (std::fabs(angle) > 2.4f && g_lockTurnDir != 0.0f) dir = g_lockTurnDir;
        g_lockTurnDir = dir;
        want = dir * mag * g_lockSign;
    } else {
        g_lockTurnDir = 0.0f;
    }
    // Eased: the stick moves a third of the way each frame, and lets go at once.
    g_lockStickSmooth = want == 0.0f ? 0.0f : g_lockStickSmooth + (want - g_lockStickSmooth) * 0.33f;
    const float stick = g_lockStickSmooth;
    // Which way the stick turns this camera is learned, not assumed (the game has an invert
    // option): from the camera's own heading over 16 frames of steering one way. The angle to the
    // target was a poor witness, as the player and the target move too (PC test: a wrong flip).
    if (!g_lockSignKnown) {
        const float yaw = std::atan2(fz, fx);
        const float dir = want > 0.0f ? 1.0f : want < 0.0f ? -1.0f : 0.0f;
        if (dir == 0.0f) {
            g_lockProbe = 0;
        } else if (g_lockProbe == 0 || dir != g_lockProbeDir) {
            g_lockProbe = 1;
            g_lockProbeYaw = yaw;
            g_lockProbeDir = dir;
        } else if (++g_lockProbe == 16) {
            float turned = yaw - g_lockProbeYaw;
            if (turned > 3.14159265f) turned -= 6.2831853f;
            if (turned < -3.14159265f) turned += 6.2831853f;
            g_lockProbe = 0;
            if (std::fabs(turned) > 0.06f) {
                // A positive angle closes as the heading grows, so g_lockSign is the stick
                // direction that grows it.
                const float sign = turned * dir > 0.0f ? 1.0f : -1.0f;
                if (sign != g_lockSign) RT_LOGF(RT_TAG_VI, "lock: the stick turns the other way here\n");
                g_lockSign = sign;
                g_lockSignKnown = true;
            }
        }
    }
    g_lockStickX.store(stick, std::memory_order_relaxed);
    static int s_logFrames = 0;
    if (++s_logFrames >= 120) {
        s_logFrames = 0;
        RT_LOGF(RT_TAG_VI, "lock: %s at %.0f, %.1f degrees off, stick %.2f%s\n", UnitClass(g_lockTarget).c_str(), d,
                angle * 57.2958f, stick, close ? " (close)" : "");
    }
}

void UtageWidenProjection(float* m, uint32_t lr) {
    const float k = Cheats::CameraDistance();
    // Battle only (the player camera exists): menus draw their 3D backgrounds through the same view,
    // and a wider one showed black bands above and below them.
    // Off: the battle camera's own field of view is widened instead (UtageLockOnUpdate), so the
    // names and markers the game places from it follow the picture. Kept for reference.
    if (true || k <= 1.0f || lr != 0x80602234u || g_utageFps == 30.0f || !g_utageInBattle) return;
    const float s = 1.0f / std::min(k, 2.0f);
    m[0] *= s;
    m[1] *= s;
    m[2] *= s;
    m[4] *= s;
    m[5] *= s;
    m[6] *= s;
    static float s_logged = 0.0f;
    if (s_logged != k) {
        s_logged = k;
        RT_LOGF(RT_TAG_VI, "camera: battle view widened, distance %.2f (aspect %.3f)\n", k,
                m[0] != 0.0f ? m[5] / m[0] : 0.0f);
    }
}

// Save states (savestate.cpp): the game state this file mirrors on the host, kept with a state (the fps
// the game asked for, its frame wait, the movie wait), and on a load the per-session caches of guest
// addresses (the camera the distance widened, the lock target, the views to rebuild) start over, so they
// never write through an address from another session. fps: 1 float; flags: 4 bytes.
void UtageSaveStateMirrors(bool restore, float* fps, uint8_t* flags) {
    if (!restore) {
        *fps = g_utageFps;
        flags[0] = g_utageFpsSeen ? 1 : 0;
        flags[1] = g_utageWait;
        flags[2] = g_utageWaitSeen ? 1 : 0;
        flags[3] = g_utageMovieWait ? 1 : 0;
        // The state keeps the battle camera's own field of view, not the one the camera distance widened: a
        // load starts the widening over from what it finds (g_fovCameras empty), and widened it a second time
        // (an OPPO A54 at distance 1.50 came back farther than 2x until the ultimate's camera reset it). The
        // RAM is captured after this; UtageLockOnUpdate, later in this frame head, widens it again.
        for (WidenedCamera& c : g_fovCameras) {
            if (c.camera != 0 && c.written != c.base && ReadF32(c.camera + 0x2Cu) == c.written) {
                uint32_t bits;
                std::memcpy(&bits, &c.base, sizeof(bits));
                if (Memory::TryWrite32(c.camera + 0x2Cu, bits)) c.written = c.base;
            }
        }
        return;
    }
    g_utageFps = *fps;
    g_utageFpsSeen = flags[0] != 0;
    g_utageWait = flags[1];
    g_utageWaitSeen = flags[2] != 0;
    g_utageMovieWait = flags[3] != 0;
    g_utageMode = -1;  // the next frame head applies the fps and the wait to sMain again
    g_renderSceneChange = true;
    g_renderLeaveOut = false;
    for (WidenedCamera& c : g_fovCameras) c = {};
    LockOff();
    g_utageViewCount = 0;
}

