// The fast dash cheat (the real cheats_extra.cpp) with a player and a battle camera that follow the game's own rules as
// read from its code: the player's previous place is kept when his update begins (0x8015BCE8), walls put him back
// afterwards, and the camera's follow handler (0x804CCCA4) moves eye and target by 0x804CFA6C / 0x8006B8D4 with the
// speeds of 0x804CA9C0. It shows what the cheat does to that camera, not what the game's picture looks like.
#include "cheats.h"
#include "cheats_extra.h"
#include "memory.h"

#include <algorithm>
#include <bit>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <vector>

static bool g_lan = false, g_top = false, g_bad = false;
static int g_camera = 0;  // lines "the camera goes with him"
void TestLog(const char* format, ...) {
    char line[300];
    va_list args;
    va_start(args, format);
    vsnprintf(line, sizeof(line), format, args);
    va_end(args);
    if (std::strstr(line, "the camera goes with him") != nullptr) ++g_camera;
}
bool Cheats::Available() { return !g_lan; }
int UtageRosterMaxProgress(bool, bool) { return 0; }
bool UtageRosterRefusesProgress(const char*) { return false; }
extern "C" int SaveState_LoadsDone() { return 0; }
bool UtageTopCamOn() { return g_top; }

namespace {
constexpr uint32_t kGame = 0x80900000u, kSlot = 0x80910000u, kPlayer = 0x80920000u, kCamera = 0x80940000u, kEnemy = 0x80950000u;
void W(uint32_t a, uint32_t v) { Memory::TryWrite32(a, v); }
uint32_t R(uint32_t a) { uint32_t v = 0; Memory::TryRead32(a, v); return v; }
void F(uint32_t a, float v) { W(a, std::bit_cast<uint32_t>(v)); }
float F(uint32_t a) { return std::bit_cast<float>(R(a)); }

void Smooth(uint32_t at, float wantX, float wantZ, float step) {
    const float ratio = std::max(1.0f, step / 11.5f), most = 14.0f * ratio, share = std::max(10.0f / ratio, 2.0f);
    const float dx = wantX - F(at), dz = wantZ - F(at + 8u), way = std::sqrt(dx * dx + dz * dz);
    if (way <= 0.01f) return;
    const float go = std::min(way / share, most) / way;
    F(at, F(at) + dx * go);
    F(at + 8u, F(at + 8u) + dz * go);
}

struct Case {
    const char* name;
    bool cheat = true, lan = false, top = false, other = false, lock = false, paused = false, still = false;
    uint32_t mode = 5, held = 0, action = 0x15;
    float step = 15.0f;
    int turnAt = 1000;       // the frame he turns round
    float wall = 1e9f;       // nothing beyond this x
    float angle = 0.0f;      // of his way to x, degrees
};
struct Result {
    float trail = 0.0f, most = 0.0f;    // from the target to him: at the end, at the most
    float shake = 0.0f;                 // the eye's change of speed from frame to frame, at the most in the last second
    float way = 0.0f, eyeX = 0.0f, eyeZ = 0.0f;
    std::vector<uint32_t> eye;
};

Result Run(const Case& c, int frames = 240) {
    std::fill(std::begin(Memory::ram), std::end(Memory::ram), uint8_t{0});
    static uint32_t s_place = 0;
    const uint32_t player = kPlayer + (s_place++ % 2u) * 0x4000u;  // another object each run: the cheat keeps the last one's
    W(0x808F3498u, kGame); W(kGame + 0x230u, kSlot); W(kSlot + 0x1C0u, player); W(kGame + 0x2DCu, kCamera);
    W(kCamera, 0x808AC8C8u); W(kCamera + 0x140u, c.mode); W(kCamera + 0x2E8u, c.other ? kEnemy : player);
    W(kCamera + 0x4BCu, c.held);
    if (c.lock) { W(kCamera + 0x4B4u, 0x01000000u); W(kCamera + 0x4B0u, kEnemy); }
    W(player + 0x18u, c.action << 8);
    F(kCamera + 0x30u, -600.0f); F(kCamera + 0x34u, 250.0f); F(kCamera + 0x54u, 120.0f);
    int32_t on[CheatsExtra::kCount] = {};
    on[CheatsExtra::kFastDash] = c.cheat ? 1 : 0;
    CheatsExtra::Set(on, CheatsExtra::kCount);
    g_lan = c.lan;
    g_top = c.top;
    Result r;
    float lastEye = F(kCamera + 0x38u), lastX = F(kCamera + 0x30u), lastVx = 0.0f, lastVz = 0.0f;
    for (int i = 0; i < frames; ++i) {
        CheatsExtra::Apply();
        const bool moves = !(c.paused && i >= 120);
        if (moves) {
            const float px = F(player + 0x30u), pz = F(player + 0x38u);
            F(player + 0x7A0u, px);
            F(player + 0x7A8u, pz);
            const float way = i < c.turnAt ? c.step : -c.step, a = c.angle * 0.01745329252f;
            F(player + 0x30u, std::min(px + way * std::cos(a), c.wall));
            F(player + 0x38u, pz + way * std::sin(a));
            const float dx = F(player + 0x30u) - px, dz = F(player + 0x38u) - pz, step = std::sqrt(dx * dx + dz * dz);
            if (!c.still) {
                Smooth(kCamera + 0x50u, F(player + 0x30u), F(player + 0x38u), step);
                Smooth(kCamera + 0x30u, F(player + 0x30u) - 600.0f, F(player + 0x38u), step);
            }
        }
        const float x = F(kCamera + 0x30u), z = F(kCamera + 0x38u), vx = x - lastX, vz = z - lastEye;
        if (i >= frames - 60) r.shake = std::max({r.shake, std::abs(vx - lastVx), std::abs(vz - lastVz)});
        lastX = x; lastEye = z; lastVx = vx; lastVz = vz;
        r.eye.push_back(R(kCamera + 0x30u));
        r.eye.push_back(R(kCamera + 0x50u));
        r.trail = std::hypot(F(player + 0x30u) - F(kCamera + 0x50u), F(player + 0x38u) - F(kCamera + 0x58u));
        r.most = std::max(r.most, r.trail);
    }
    r.way = std::hypot(F(player + 0x30u), F(player + 0x38u));
    r.eyeX = F(kCamera + 0x30u);
    r.eyeZ = F(kCamera + 0x38u);
    printf("%-34s target to him %6.0f (at the most %6.0f), he went %6.0f, eye shakes %5.1f\n", c.name, r.trail, r.most, r.way, r.shake);
    return r;
}
void Want(bool ok, const char* what) {
    if (!ok) { printf("WRONG: %s\n", what); g_bad = true; }
}
}  // namespace

int main() {
    const Result game = Run({.name = "without the cheat", .cheat = false});
    const Result dash = Run({.name = "fast dash"});
    Want(dash.way > game.way * 1.95f && dash.way < game.way * 2.01f, "he runs twice as fast");
    Want(dash.trail < game.trail * 1.05f && dash.most < game.most * 1.05f, "the camera stays as near as without the cheat");
    Want(g_camera == 1, "the log says once that the camera goes with him");
    const Result turnGame = Run({.name = "turns round, without the cheat", .cheat = false, .turnAt = 150});
    const Result turn = Run({.name = "turns round", .turnAt = 150});
    Want(turn.most < turnGame.most + 20.0f, "a turn leaves him in the picture");
    for (const float angle : {0.0f, 20.0f, 45.0f, 70.0f}) {
        const Result wallGame = Run({.name = "along a wall, without the cheat", .cheat = false, .wall = 900.0f, .angle = angle});
        const Result wall = Run({.name = "along a wall", .wall = 900.0f, .angle = angle});
        Want(wall.shake < wallGame.shake + 1.0f, "no shaking along a wall");
        Want(wall.most < wallGame.most + 20.0f, "the camera stays near along a wall");
    }
    const Result paused = Run({.name = "paused after two seconds", .paused = true});
    Want(std::abs(paused.way - (dash.way + 30.0f) / 2.0f) < 40.0f, "he stands still in a pause");
    // Nothing of the cheat may reach the camera's two points in these.
    const Result stands = Run({.name = "a camera that stands still", .cheat = false, .still = true});
    const Case left[] = {{.name = "LAN session", .lan = true, .still = true}, {.name = "top-down view", .top = true, .still = true},
                         {.name = "a cutscene's camera (mode 6)", .still = true, .mode = 6}, {.name = "follows somebody else", .other = true, .still = true},
                         {.name = "an enemy is locked", .lock = true, .still = true}, {.name = "the game holds the eye", .still = true, .held = 0x00100000u},
                         {.name = "the game holds the target", .still = true, .held = 0x08000000u}, {.name = "he does not dash", .still = true, .action = 0x14}};
    for (const Case& c : left) Want(Run(c).eye == stands.eye, c.name);
    const Result off = Run({.name = "cheat off", .cheat = false});
    Want(off.eye == game.eye && off.way == game.way, "with the cheat off everything is the same to the bit");
    printf(g_bad ? "fast dash: WRONG\n" : "fast dash: all as expected\n");
    return g_bad;
}
