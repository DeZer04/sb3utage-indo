// utage_yd_live.inc - part of utage_roster.cpp (inside its unnamed namespace), right behind g_rosterObjects.
// What the later words of the Yukimura-den characters keep in a battle (engine part by the characters' author;
// the first words are in utage_roster_shell.inc). Plain data in one structure: a mission begins with an empty one (YdForget), a save
// state takes it as it is (utage_roster_state.inc, only when something is in it), and a move set without the words never touches it.
struct YdSwirl {  // a struck unit whose way the runtime leads (utage_yd_hits.inc)
    uint32_t victim = 0, kind = 0;  // kind: his class word, so that another unit in his memory is never led
    float angle = 0.0f, last[3] = {}, goal[3] = {};
    int state = -1, waited = 0, left = -1;  // left >= 0: on the way to a point, so many frames until he is there
    uint32_t carried = 0, lost = 0, down = 0, pulled = 0;
    float off[2] = {}, v[3] = {}, to[2] = {}, fall = 0.0f;
    int yank = 0;
    uint32_t turn = 0, wall = 0;  // frames led so far; the last ray for a wall met one
    int land = 0;                 // the last ray for the ground: 0 not asked yet, 1 met it (`ground`, `rise` a frame), 2 none near
    float seen[2] = {}, ground = 0.0f, rise = 0.0f;  // seen: the last place (x, z) with a free way behind it
};
constexpr int kNoRank = -2;  // (-1 is a rank: the lowest, every other one goes through it)
struct YdHurt {  // by victim: the rank of the blow that made him untouchable, and when the next bite counts (YdAll::biteClock)
    uint32_t actor = 0, nextBite = 0;
    int rank = kNoRank;
};
struct YdLive {
    YdSwirl swirl[48];
    float filterTail = 0.0f;  // ScreenFilter::tail
    uint32_t guardPress = 0;  // a locked skill's press that waited when the guard took over (AskCancel)
    int guardLeft = 0;
};
struct YdAll {
    YdLive of[2];
    YdHurt hurt[160];
    uint32_t biteClock = 0, biteFrame = 0;  // once a frame, however many characters ask
    uint32_t softCm = 0;  // an effect with soft edges in centimetres was seen: aurora_gx_soft_edge_cm is on
    bool Any() const {
        return softCm != 0 || std::any_of(std::begin(hurt), std::end(hurt), [](const YdHurt& h) { return h.actor != 0; }) ||
               std::any_of(std::begin(of), std::end(of), [](const YdLive& l) {
                   return l.guardLeft > 0 || l.filterTail > 0.0f ||
                          std::any_of(std::begin(l.swirl), std::end(l.swirl), [](const YdSwirl& e) { return e.victim != 0; });
               });
    }
};
YdAll g_yd;
YdLive& Yd(const RosterObject& ro) { return g_yd.of[&ro == &g_rosterObjects[1] ? 1 : 0]; }
extern "C" void aurora_gx_soft_edge_cm(bool on);  // the renderer: softness steps 52..63 are lengths in centimetres
struct YdCost {  // for the log: what leading people costs, the worst frame of a mission
    uint32_t led = 0, rays = 0, us = 0;
} g_ydNow, g_ydMost;
void YdForget() {
    if (g_ydMost.led != 0u) {
        RT_LOGF(RT_TAG_MOD, "roster: rank_hits: at most %u people led at once, %u rays in a frame, %u us\n", g_ydMost.led, g_ydMost.rays, g_ydMost.us);
    }
    g_ydMost = {};
    if (g_yd.softCm != 0u) aurora_gx_soft_edge_cm(false);
    g_yd = {};
}
bool StageRay(CpuContext* ctx, const float from[3], const float to[3], float at[3]);  // utage_roster_shell.inc
const MoveShell::More* MoreOf(const MoveShell& sh);
bool UnitLive(uint32_t u);
float HeadingAt(uint32_t unit) { return 2.0f * GameAtan2(GuestF32(unit + 0x44u), GuestF32(unit + 0x4Cu)); }  // +0x40: his rotation, upright
bool UnitAlive(uint32_t unit, uint32_t bytes) {  // cUnit: 1 new, 2 alive
    if (unit == 0 || !Memory::Contains(unit, bytes)) return false;
    const uint32_t state = Guest32(unit + 4u) >> 29;
    return state == 1u || state == 2u;
}
