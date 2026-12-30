// Top-down battle camera (Settings > Controls > Camera > Top-Down Camera, Experimental): the view from above, as in
// Diablo, keeping the game camera's heading so the stick still moves the character the way the screen shows.
//
// The battle camera (uPlCamera, a uBasaraCamera) builds its view matrix each frame in uBasaraCamera::update
// (lookAt 0x8066CE4C at 0x80150F5C into camera +0xC0 from eye +0x30, target +0x50, up +0x40), and sCamera's update
// takes it from getView (vt+0x3C, 0x80150FAC) for the viewport: drawing, culling and the HUD's world-to-screen
// (enemy names, markers) all use that one. getView is this function: as the game (paused, sMain +0x60 == 0 with
// +0x64 set, it builds the matrix again from the fields), and then, for a player's battle camera in its follow mode
// (+0x140 == 5) while that player's viewport shows it (two in split screen), the matrix again with the game's own lookAt from
// an eye above the player: the player at the middle, the eye pulled back along the camera's heading and raised to the chosen pitch.
// The camera's fields stay the game's (its logic, collision, LAN and save states see the usual camera); the matrix
// at +0xC0 is rebuilt from them at every update. Cutscene and scripted cameras (other cameras, modes 6/8/9) are left
// alone, and the change in and out eases over 0.3 s. Not in a LAN session (Cheats::Available).
// Roofs, gates and high walls between the eye and the player would hide the player from up there, so the camera cuts
// them away as top-down games do: getProjection (vt+0x40, 0x80151060) is this file's too, and builds the projection
// again (the game's perspective, 0x8066D188) with its near plane moved up to kCutHeight above the point looked at.
// Nothing nearer to the eye than that is drawn or kept by the culling (sCamera multiplies both); the player, the
// ground and the people on it stay. GX fog, given the game's own near and far, thins out with it.
// PC: BASARA_TOPCAM=1..3 (the levels below) or BASARA_TOPCAM=pitch,distance (degrees, battle units);
// BASARA_TOPCAM_CUT=height (battle units above the point looked at, 0 = no cutaway).
#include "hle_stubs.h"
#include "abi_bridge.h"
#include "ppc_runtime.h"
#include "memory.h"
#include "cheats.h"
#include "runtime_log.h"
#include "utage_roster_camera.h"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <iterator>

#ifdef __ANDROID__
#include <jni.h>
#endif

namespace {

constexpr uint32_t kMainPtr = 0x808F3FD8u;           // sMain (getView's r13 - 0x6548)
constexpr uint32_t kGamePtr = 0x808F3498u;           // the game: player 1's battle camera at +0x2DC, player 2's at +0x2E0
constexpr uint32_t kCameraSystemPtr = 0x808F3FB0u;   // sCamera: viewport 0's camera at +0x34, the next one's kViewportSize on
constexpr uint32_t kViewportSize = 0x190u;
constexpr uint32_t kPlCameraVtable = 0x808AC8C8u;    // uPlCamera
constexpr uint32_t kLookAt = 0x8066CE4Cu;            // MtMatrix::lookAt(out, eye, target, up), 16-byte vectors
// The perspective (out, f1 near, f2 far, f3 fovY in radians, f4 aspect): GX's [-w, 0] depth, as C_MTXPerspective. The
// camera passes +0x24, +0x20, +0x2C times the float at kDegToRad, and +0x28.
constexpr uint32_t kPerspective = 0x8066D188u;
constexpr uint32_t kDegToRad = 0x808F52A0u;
constexpr uint32_t kModeFollow = 5u;
constexpr float kBlendSeconds = 0.3f;
constexpr float kPlayerHeight = 100.0f;  // the point looked at: the player's middle, not the feet
constexpr float kCutHeight = 400.0f;     // the cutaway: nothing drawn this far above that point, toward the eye

struct Level {
    float pitch;     // degrees above the horizon
    float distance;  // from the eye to the player, battle units (a character runs about 500 a second)
};
// Off, Low, Medium, High.
constexpr Level kLevels[4] = {{0.0f, 0.0f}, {45.0f, 1400.0f}, {60.0f, 1800.0f}, {75.0f, 2300.0f}};

// The view the player chose (a level, or Custom's sliders): degrees above the horizon and battle units from the
// player, 0 = off. Set from the UI thread; a frame that reads one new and one old value only blends a step.
std::atomic<int> g_pitch{0};
std::atomic<int> g_distance{0};
Level g_envLevel{};
bool g_fromEnv = false;
// One for each player's viewport.
struct View {
    uint32_t camera = 0;
    float blend = 0.0f;    // 0 = the game's camera, 1 = top-down
    float cutNear = 0.0f;  // getView's cutaway for getProjection: the near plane, 0 for none
    std::chrono::steady_clock::time_point last{};
};
View g_views[2];

struct Vec {
    float x, y, z;
};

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

Vec ReadVec(uint32_t addr) { return {ReadF32(addr), ReadF32(addr + 4u), ReadF32(addr + 8u)}; }

void WriteVec(uint32_t addr, const Vec& v, uint32_t w) {
    WriteF32(addr, v.x);
    WriteF32(addr + 4u, v.y);
    WriteF32(addr + 8u, v.z);
    Memory::Write32(addr + 12u, w);
}

Vec Lerp(const Vec& a, const Vec& b, float t) { return {a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t}; }

void ReadEnv() {
    static bool s_read = false;
    if (s_read) return;
    s_read = true;
    const char* env = std::getenv("BASARA_TOPCAM");
    if (env == nullptr || *env == '\0') return;
    float pitch = 0.0f, distance = 0.0f;
    if (std::strchr(env, ',') != nullptr && std::sscanf(env, "%f,%f", &pitch, &distance) == 2 && pitch > 0.0f &&
        pitch < 89.0f && distance > 100.0f) {
        g_envLevel = {pitch, distance};
        g_fromEnv = true;
    } else {
        const int level = std::atoi(env);
        if (level >= 0 && level <= 3) {
            g_envLevel = kLevels[level];
            g_fromEnv = true;
        }
    }
}

Level CurrentLevel() {
    ReadEnv();
    if (g_fromEnv) return g_envLevel;
    const int pitch = g_pitch.load(std::memory_order_relaxed);
    const int distance = g_distance.load(std::memory_order_relaxed);
    if (pitch <= 0 || distance <= 0) return kLevels[0];
    return {static_cast<float>(std::clamp(pitch, 10, 88)), static_cast<float>(std::clamp(distance, 200, 10000))};
}

float CutHeight() {
    static const float s_height = [] {
        const char* env = std::getenv("BASARA_TOPCAM_CUT");
        return env != nullptr && *env != '\0' ? std::max(0.0f, std::strtof(env, nullptr)) : kCutHeight;
    }();
    return s_height;
}

// The near plane of the cutaway at this blend (t, eased): it moves out with the eye, a step behind it.
float CutNear(const Level& level, float t) {
    const float height = CutHeight();
    if (height <= 0.0f) return 0.0f;
    const float sinPitch = std::sin(level.pitch * 0.01745329252f);
    if (!(sinPitch > 0.1f)) return 0.0f;
    return std::max(0.0f, level.distance - height / sinPitch) * t * t;
}

// The player whose battle camera this is while the player's own viewport shows it (0 or 1), or -1: a camera this leaves alone.
int PlayerCameraShown(uint32_t camera) {
    uint32_t game = 0, vtable = 0, cameras = 0;
    if (!Memory::TryRead32(camera, vtable) || vtable != kPlCameraVtable || !Memory::TryRead32(kGamePtr, game) || game == 0 ||
        !Memory::TryRead32(kCameraSystemPtr, cameras) || cameras == 0) {
        return -1;
    }
    for (uint32_t i = 0; i < 2u; ++i) {
        uint32_t own = 0, shown = 0;
        if (Memory::TryRead32(game + 0x2DCu + 4u * i, own) && own == camera &&
            Memory::TryRead32(cameras + 0x34u + kViewportSize * i, shown) && shown == camera) {
            return static_cast<int>(i);
        }
    }
    return -1;
}

// The eye and target from above, from the game camera's fields; false when they make no heading.
bool TopDownView(uint32_t camera, const Level& level, Vec& eye, Vec& target) {
    const Vec gameEye = ReadVec(camera + 0x30u), gameTarget = ReadVec(camera + 0x50u);
    float fx = gameTarget.x - gameEye.x, fz = gameTarget.z - gameEye.z;
    const float length = std::sqrt(fx * fx + fz * fz);
    if (!(length > 1.0f)) return false;
    fx /= length;
    fz /= length;
    Vec player = gameTarget;
    uint32_t unit = 0;
    if (Memory::TryRead32(camera + 0x2E8u, unit) && unit >= 0x80000000u && unit < 0x98000000u) {
        const Vec p = ReadVec(unit + 0x30u);
        if (std::isfinite(p.x) && std::isfinite(p.y) && std::isfinite(p.z)) player = p;
    }
    constexpr float kDeg = 0.01745329252f;
    const float back = level.distance * std::cos(level.pitch * kDeg), up = level.distance * std::sin(level.pitch * kDeg);
    target = {player.x, player.y + kPlayerHeight, player.z};
    eye = {target.x - fx * back, target.y + up, target.z - fz * back};
    return true;
}

}  // namespace

// The view from above is chosen (for cheats_extra.cpp's fast dash, which leaves the game's camera alone then).
bool UtageTopCamOn() { return CurrentLevel().distance > 0.0f; }

// MtCamera::getView (uBasaraCamera vt+0x3C): r3 the Mtx44 out, r4 the camera.
extern "C" void UtageTopCamGetView_HLE(CpuContext* ctx) {
    const uint32_t out = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t camera = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t lr = ctx->lr;
    const uint32_t frame = (sp - 0x60u) & ~0xFu;  // a guest frame: the three vectors at +0x10, +0x20, +0x30
    ctx->gpr[1] = frame;
    Memory::Write32(frame, sp);
    auto lookAt = [&](uint32_t eye, uint32_t target, uint32_t up) {
        ctx->gpr[3] = camera + 0xC0u;
        ctx->gpr[4] = eye;
        ctx->gpr[5] = target;
        ctx->gpr[6] = up;
        InvokeIndirectCpu(kLookAt, ctx);
    };
    uint64_t result = 0;
    const uint32_t main = Memory::Read32(kMainPtr);
    if (Memory::Read32(main + 0x60u) == 0 && Memory::Read8(main + 0x64u) != 0) {
        lookAt(camera + 0x30u, camera + 0x50u, camera + 0x40u);
        result = ctx->gpr[3];
    }

    const Level level = CurrentLevel();
    const auto now = std::chrono::steady_clock::now();
    if (const int player = PlayerCameraShown(camera); player >= 0) {
        View& view = g_views[player];
        const float dt = std::clamp(std::chrono::duration<float>(now - view.last).count(), 0.0f, 0.1f);
        view.last = now;
        uint32_t mode = 0;
        const bool want = level.distance > 0.0f && Cheats::Available() && Memory::TryRead32(camera + 0x140u, mode) &&
                          mode == kModeFollow;
        if (camera != view.camera) {
            view.camera = camera;
            view.blend = view.cutNear = 0.0f;
        }
        view.blend = want ? std::min(1.0f, view.blend + dt / kBlendSeconds) : std::max(0.0f, view.blend - dt / kBlendSeconds);
        Vec eye, target;
        if (view.blend > 0.0f && TopDownView(camera, level, eye, target)) {
            const float t = view.blend * view.blend * (3.0f - 2.0f * view.blend);
            const Vec gameUp = ReadVec(camera + 0x40u);
            Vec up = Lerp(gameUp, {0.0f, 1.0f, 0.0f}, t);
            const float length = std::sqrt(up.x * up.x + up.y * up.y + up.z * up.z);
            if (length > 1e-3f) up = {up.x / length, up.y / length, up.z / length};
            WriteVec(frame + 0x10u, Lerp(ReadVec(camera + 0x30u), eye, t), Memory::Read32(camera + 0x3Cu));
            WriteVec(frame + 0x20u, Lerp(ReadVec(camera + 0x50u), target, t), Memory::Read32(camera + 0x5Cu));
            WriteVec(frame + 0x30u, up, Memory::Read32(camera + 0x4Cu));
            lookAt(frame + 0x10u, frame + 0x20u, frame + 0x30u);
            view.cutNear = CutNear(level, t);
            static bool s_logged[2] = {};
            if (!s_logged[player] && view.blend >= 1.0f) {
                s_logged[player] = true;
                const Vec e = ReadVec(camera + 0x30u), g = ReadVec(camera + 0x50u);
                const float dx = g.x - e.x, dy = g.y - e.y, dz = g.z - e.z;
                RT_LOGF(RT_TAG_VI, "camera: top-down on (pitch %.0f, distance %.0f, cutaway near %.0f; the game's camera "
                        "%.0f from its target, near %.1f, far %.0f)%s\n", level.pitch, level.distance, view.cutNear,
                        std::sqrt(dx * dx + dy * dy + dz * dz), ReadF32(camera + 0x24u), ReadF32(camera + 0x20u),
                        player == 1 ? ", player 2" : "");
            }
        } else {
            view.cutNear = 0.0f;
        }
    } else {
        for (View& view : g_views) {
            view.last = now;
            if (camera == view.camera) view.blend = view.cutNear = 0.0f;  // a cutscene's camera took the screen: back to the game's at once
        }
    }
    const auto fromAbove = [&] { return std::any_of(std::begin(g_views), std::end(g_views), [&](const View& v) { return v.camera == camera && v.blend > 0.0f; }); };

    // A roster character's skill camera (utage_roster.cpp): the view turned around the player, not under the top-down one.
    if (Memory::Read32(camera) == kPlCameraVtable && !fromAbove()) {
        Vec eye = ReadVec(camera + 0x30u), target = ReadVec(camera + 0x50u);
        if (UtageRosterCameraView(camera, Memory::Read32(main + 0x60u) == 0 && Memory::Read8(main + 0x64u) != 0, &eye.x, &target.x)) {
            WriteVec(frame + 0x10u, eye, Memory::Read32(camera + 0x3Cu));
            WriteVec(frame + 0x20u, target, Memory::Read32(camera + 0x5Cu));
            lookAt(frame + 0x10u, frame + 0x20u, camera + 0x40u);
        }
    }

    for (uint32_t i = 0; i < 64u; i += 4u) Memory::Write32(out + i, Memory::Read32(camera + 0xC0u + i));
    ctx->gpr[3] = result;
    ctx->gpr[1] = sp;
    ctx->lr = lr;
}
PPC_NATIVE_OVERRIDE_VOID(80150FAC, UtageTopCamGetView_HLE, (CpuContext* ctx), (ctx));

// MtCamera::getProjection (uBasaraCamera vt+0x40): r3 the Mtx44 out, r4 the camera. As the game, then the cutaway.
extern "C" void UtageTopCamGetProjection_HLE(CpuContext* ctx) {
    const uint32_t out = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t camera = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]);
    const uint32_t lr = ctx->lr;
    const uint32_t frame = (sp - 0x20u) & ~0xFu;
    ctx->gpr[1] = frame;
    Memory::Write32(frame, sp);
    const float nearGame = ReadF32(camera + 0x24u);
    auto perspective = [&](float nearZ) {
        ctx->gpr[3] = camera + 0x100u;
        ctx->fpr[1].d = nearZ;
        ctx->fpr[2].d = ReadF32(camera + 0x20u);
        ctx->fpr[3].d = ReadF32(kDegToRad) * ReadF32(camera + 0x2Cu);
        ctx->fpr[4].d = ReadF32(camera + 0x28u);
        InvokeIndirectCpu(kPerspective, ctx);
    };
    uint64_t result = 0;
    const uint32_t main = Memory::Read32(kMainPtr);
    if (Memory::Read32(main + 0x60u) == 0 && Memory::Read8(main + 0x64u) != 0) {
        perspective(nearGame);
        result = ctx->gpr[3];
    }
    for (const View& view : g_views) {
        if (camera == view.camera && view.cutNear > nearGame && view.cutNear < ReadF32(camera + 0x20u)) {
            perspective(view.cutNear);
            break;
        }
    }

    for (uint32_t i = 0; i < 64u; i += 4u) Memory::Write32(out + i, Memory::Read32(camera + 0x100u + i));
    ctx->gpr[3] = result;
    ctx->gpr[1] = sp;
    ctx->lr = lr;
}
PPC_NATIVE_OVERRIDE_VOID(80151060, UtageTopCamGetProjection_HLE, (CpuContext* ctx), (ctx));

// Off (pitch or distance 0), or the view: degrees above the horizon, battle units from the player.
void UtageSetTopCameraView(int pitch, int distance) {
    if (pitch == g_pitch.load(std::memory_order_relaxed) && distance == g_distance.load(std::memory_order_relaxed)) return;
    g_pitch.store(pitch, std::memory_order_relaxed);
    g_distance.store(distance, std::memory_order_relaxed);
    RT_LOGF(RT_TAG_VI, "camera: top-down %s (pitch %d, distance %d)\n", pitch > 0 && distance > 0 ? "set" : "off", pitch,
            distance);
}

void UtageSetTopCamera(int level) {
    const Level& view = kLevels[std::clamp(level, 0, 3)];
    UtageSetTopCameraView(static_cast<int>(view.pitch), static_cast<int>(view.distance));
}

#ifdef __ANDROID__
// GameActivity.nativeSetTopCamera: 0 off, 1 low, 2 medium, 3 high (1.0.8 test builds; the app falls back to it).
extern "C" JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetTopCamera(JNIEnv*, jclass, jint level) {
    UtageSetTopCamera(level);
}

// GameActivity.nativeSetTopCameraView: Settings > Controls > Camera's angle (degrees) and distance (metres, 100 battle
// units each); 0 for either is off.
extern "C" JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeSetTopCameraView(JNIEnv*, jclass,
                                                                                                    jint pitch,
                                                                                                    jint metres) {
    UtageSetTopCameraView(pitch, metres * 100);
}
#endif
