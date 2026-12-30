// Proof of from_start and end_hurt ([[mode]]), up_full and reset_hurt ([speed_level]) without the game: the whole of utage_roster.cpp, as it is, on the
// emulated memory of bounds.cpp, one fighter, frame by frame.
//   ./starts <main.dol> [moveset.toml ..]          (sh bounds.sh <worktree> starts)
// 1. The mode: on from the first frame on the field; off while the art or an end_on action runs and on again after it; off for good after its action
//    again, its time or another mode, until a phase starts it; with end_hurt off after a hit he takes, once, not after a blocked one; a state saved in between goes on the same way, one from before the word as well.
// 2. The level: one charge goes to the top from every level, after the time of that level; a hit he takes puts it to 0, a blocked one doesn't.
// 3. Without the words, and with them in any network room: frame for frame as a character without them. In no case a call into the game or
//    a write to its memory.
#define main bounds_main
#include "bounds.cpp"
#undef main

int g_bad = 0; uint64_t g_checks = 0;
void Check(bool ok, const std::string& what) { ++g_checks; if (!ok && ++g_bad <= 40) { std::printf("FAIL: %s\n", what.c_str()); std::fflush(stdout); } }
toml::value Toml(const std::string& text) { std::istringstream in(text); return toml::parse(in, "test"); }
constexpr uint32_t kFighter = 0x81400000u, kFighterInfo = 0x81410000u, kPlayers = 0x81420000u;
// The state word's two low bytes: the number and what it is a number of (0 an action, 1 a reaction to a hit, 2 struck down).
struct Now { int state = 0, kind = 0; float frame = 0.0f; int phase = 0; };
void Stand(RosterObject& o, const Now& n) {
    for (int i = 0; i < 2; ++i) g_low[kFighter + 0x1Au + i - kLow] = g_lowPristine[kFighter + 0x1Au + i - kLow] = uint8_t(i ? n.kind : n.state);
    const auto put = [](uint32_t at, float v) { PutLow(at, std::bit_cast<uint32_t>(v)); };
    put(kFighter + 0x14u, 1.0f); put(kFighter + kMotionFrame, n.frame);
    if (o.phase != n.phase || n.frame == 0.0f) ++o.phaseFrame;
    o.phase = n.phase;
}
std::unique_ptr<RosterObject> Fighter(const std::string& moves) {
    Character& c = g_chars[0]; Moveset m;
    if (!ParseMoveset(c, Toml(moves), m)) { std::printf("FAIL: the test's move file\n"); std::_Exit(1); }
    c.moves = m;
    auto o = std::make_unique<RosterObject>(); o->actor = kFighter; o->character = 0;
    return o;
}
uint64_t g_touched = 0;
void Quiet(const char* what) {  // (the game's functions count g_calls, every write lands in one of the two lists)
    if (g_calls != 0 || !g_lowWritten.empty() || !g_written.empty()) { ++g_touched; Check(false, std::string(what) + ": it calls or writes the game"); }
    g_calls = 0; g_reads = 0; g_lowWritten.clear(); g_written.clear();
}
bool Mode(RosterObject& o, const Now& n) { Stand(o, n); ModesFrame(&g_cpu, o); Quiet("the mode"); return o.modes[0].on; }
int Level(RosterObject& o, const Now& n) { Stand(o, n); SpeedLevelFrame(&g_cpu, o); Quiet("the level"); return o.speedLevel; }
std::unique_ptr<RosterObject> Again(const RosterObject& o) {  // saved and loaded
    std::vector<uint8_t> d; CarryOut out{d}; CarryObject(out, const_cast<RosterObject&>(o), g_chars[0].moves);
    auto b = std::make_unique<RosterObject>(); b->character = o.character; CarryIn in{d.data(), d.size()}; CarryObject(in, *b, g_chars[0].moves);
    Check(in.ok && in.at == d.size(), "the saved state can't be read");
    return b;
}

const std::string kRage = "[[mode]]\nname = 'rage'\ntime = [600, 1200, 1800]\nend_action = 20\nend_basara = true\nend_on = [35, 40]\n";
const Now kFree{0}, kArt{1}, kSecond{185}, kHit{44, 1}, kDown{51, 1};
void Modes() {
    const std::string mine = kRage + "from_start = true\n";
    auto o = Fighter(mine);
    Check(Mode(*o, {78}), "from_start: not on in his first frame");
    for (int i = 0; i < 1799; ++i) Mode(*o, i % 7 == 0 ? kHit : kFree);  // (the third of its times: no skill row)
    Check(o->modes[0].on, "from_start: a hit ends it"); Check(!Mode(*o, kFree) && !Mode(*o, kFree) && !Mode(*o, kArt) && !Mode(*o, kFree), "from_start: its time is over, it stays off");
    o = Fighter("[[mode]]\nname = 'rage'\ntime = [1000000000]\nend_action = 20\nend_on = [35, 40]\nfrom_start = true\n");
    bool on = true; for (int i = 0; i < 200000; ++i) on = Mode(*o, kFree) && on;
    Check(on, "from_start: a time without an end (55 minutes)");
    Check(!Mode(*o, kArt) && !Mode(*o, kArt) && Mode(*o, kFree), "from_start: it stops with the art and is back after it");
    for (const int kind : {1, 2}) for (int i = 0; i < 5; ++i) { const float age = o->modes[0].age; Check(Mode(*o, {1, kind}) && o->modes[0].age == age + 1.0f, "from_start: a hit with the art's number stops it"); }
    { auto b = Fighter(mine); Check(Mode(*b, {1, 1}), "from_start: it waits for the end of a hit with the art's number"); }
    // the partner of a Tag Mode pair: it begins when he comes onto the field, and stays while he rests; the fallen: not
    PutLow(kPlayersPtr, kPlayers); PutLow(kPlayers + 0x498u, 0u); PutLow(kFighter + 0x14D4u, 0x02000000u); PutLow(kFighter + 0x1144u, 1u);
    { auto b = Fighter(mine); Check(!Mode(*b, kFree) && !Mode(*b, kFree), "from_start: it begins while he waits off the field"); PutLow(kPlayers + 0x498u, 1u);
      Check(Mode(*b, kFree), "from_start: not on when he comes in"); PutLow(kPlayers + 0x498u, 0u); const float left = b->modes[0].left; Check(Mode(*b, kFree) && b->modes[0].left < left, "from_start: off while he rests"); }
    PutLow(kPlayersPtr, 0u); PutLow(kFighter + 0x14D4u, 0u); PutLow(kFighter + 0x1144u, 0u);
    { PutLow(kFighterInfo + 0x204u, 0u); auto b = Fighter(mine); Check(!Mode(*b, kFree), "from_start: it begins on a fallen one"); PutLow(kFighterInfo + 0x204u, 1000u); Check(Mode(*b, kFree), "from_start: not on when he stands again"); }
    { auto b = Fighter(kRage); ModeStart(&g_cpu, *b, 0); Check(!Mode(*b, {1, 1}), "a mode without the word: a hit with the art's number ends it, as in 1.0.9"); } Fighter("[[mode]]\nname = 'rage'\ntime = [1000000000]\nend_action = 20\nend_on = [35, 40]\nfrom_start = true\n");
    ModeEnd(&g_cpu, *o, 0, "end_on action", true);  // as RunMoveState does at the entry of 35
    Check(!Mode(*o, kSecond) && !Mode(*o, kSecond) && Mode(*o, {150}), "from_start: it stops with an end_on action and is back in the next one, an attack too");
    ModeEnd(&g_cpu, *o, 0, "end_on action", true); Mode(*o, kSecond); { auto b = Again(*o); Check(!Mode(*b, kSecond) && Mode(*b, kFree), "from_start: a state saved while it is stopped"); } Check(Mode(*o, kFree), "from_start: back");
    ModeEnd(&g_cpu, *o, 0, "its action again");
    Check(!Mode(*o, kFree) && !Mode(*o, kHit) && !Mode(*o, kArt) && !Mode(*o, kFree), "from_start: his own end lasts");
    { auto b = Again(*o); Check(!Mode(*b, kFree) && !Mode(*b, kFree), "from_start: his own end lasts in a saved state"); }
    ModeStart(&g_cpu, *o, 0); Quiet("ModeStart"); Check(Mode(*o, kFree) && !Mode(*o, kArt) && Mode(*o, kFree), "from_start: used again it is on, and back after the art");
    { auto b = Again(*o); Check(Mode(*b, kFree) && b->modes[0].left == o->modes[0].left, "from_start: on in a saved state"); }
    { auto b = Fighter(kRage); Mode(*b, kFree); auto s = Again(*b); Fighter(mine); Check(Mode(*s, kFree), "from_start: a state from before the word"); }
    // end_hurt: one end for one hit, whatever its number and length; no hit he blocks, shrugs off in the art or takes as an action
    const std::string hurts = kRage + "end_hurt = true\n";
    for (const Now& n : {kHit, kDown, Now{41, 1}, Now{61, 1}, Now{1, 1}, Now{0, 2}}) {
        o = Fighter(hurts); ModeStart(&g_cpu, *o, 0); Check(Mode(*o, kFree), "end_hurt: off without a hit"); const uint64_t lines = g_lines; int ends = 0;
        for (int i = 0; i < 90; ++i) ends += o->modes[0].on && !Mode(*o, n);
        Check(ends == 1 && g_lines - lines == 1u && !Mode(*o, kFree), "end_hurt: state " + std::to_string(n.state) + " of kind " + std::to_string(n.kind) + ": " + std::to_string(ends) + " ends, " + std::to_string(g_lines - lines) + " lines");
        ModeStart(&g_cpu, *o, 0); Check(Mode(*o, kFree), "end_hurt: used again it is on");
    }
    o = Fighter(hurts); ModeStart(&g_cpu, *o, 0); for (const int s : {40, 41, 42, 44, 45, 0, 12, 28, 46, 61, 150, 170, 190}) Check(Mode(*o, {s, 0}), "end_hurt: his own state " + std::to_string(s) + " ends it");
    { auto b = Fighter(hurts); ModeStart(&g_cpu, *b, 0); const uint64_t lines = g_lines; Check(!Mode(*b, kHit) && !Mode(*b, kHit) && g_lines - lines == 1u, "end_hurt: a hit in the frame after its start"); }
    { auto b = Fighter(hurts); ModeStart(&g_cpu, *b, 0); b->modes[0].left = 1.0f; const uint64_t lines = g_lines; Check(!Mode(*b, kHit) && g_lines - lines == 1u && !Mode(*b, kFree), "end_hurt: a hit in the frame in which its time is over"); }
    { auto b = Fighter(hurts + "from_start = true\n"); Check(!Mode(*b, kHit) && Mode(*b, kFree) && !Mode(*b, kHit) && !Mode(*b, kFree) && !Mode(*b, kFree), "end_hurt with from_start: a hit is an end for good, and it doesn't begin in one"); }
    { auto b = Fighter(kRage); ModeStart(&g_cpu, *b, 0); Check(Mode(*b, kHit) && Mode(*b, kDown), "a hit without end_hurt ends it"); }
    // without the words, and in a room
    const std::string all = mine + "end_hurt = true\n";
    for (const bool room : {false, true}) for (const bool differ : {true, false}) {
        if (!room && !differ) continue;
        g_session = room; g_mayDiffer = differ; auto a = Fighter(kRage); const Moveset plain = g_chars[0].moves; auto b = Fighter(room ? all : kRage); const Moveset worded = g_chars[0].moves; std::mt19937 r(7);
        const auto by = [&](const Moveset& m, auto&& what) { g_chars[0].moves = m; return what(); };
        for (int i = 0; i < 20000; ++i) {
            const Now n = r() % 40u == 0 ? kArt : r() % 30u == 0 ? kSecond : r() % 25u == 0 ? Now{1, 1} : r() % 9u == 0 ? kHit : kFree;
            if (r() % 200u == 0) { by(plain, [&] { ModeStart(&g_cpu, *a, 0); return 0; }); by(worded, [&] { ModeStart(&g_cpu, *b, 0); return 0; }); }
            if (r() % 300u == 0) { by(plain, [&] { ModeEnd(&g_cpu, *a, 0, "x"); return 0; }); by(worded, [&] { ModeEnd(&g_cpu, *b, 0, "x"); return 0; }); }
            const bool x = by(plain, [&] { return Mode(*a, n); }), y = by(worded, [&] { return Mode(*b, n); });
            if (x != y || std::max(0.0f, a->modes[0].left) != std::max(0.0f, b->modes[0].left)) { Check(false, "the mode in a room differs from one without the word"); break; }
        }
        { auto d = Fighter(room ? mine : kRage); ModeStart(&g_cpu, *d, 0); Check(Mode(*d, kFree) && !Mode(*d, {1, 1}) && !Mode(*d, kFree), "a hit with the art's number: another end in a room than without the word"); }
        auto c = Fighter(room ? all : kRage); bool any = false; for (int i = 0; i < 100; ++i) any = Mode(*c, i % 20 == 19 ? kArt : kFree) || any;
        Check(!any, room ? "from_start works in a room" : "a mode without from_start begins by itself");
    }
    g_session = false; g_mayDiffer = true;
}

const std::string kLevel = "[speed_level]\nmax = 3\nup = [60, 90, 120]\ndown = [240, 300, 360]\ngain_actions = [51]\nfree_states = [0]\nstep = [[9, 0, 55]]\nbasara = [0, 3]\n";
void Levels() {
    const std::string mine = kLevel + "up_full = [60, 90, 120]\n", hurt = kLevel + "reset_hurt = true\n";
    const Now spin{201};
    for (int from = 0; from < 3; ++from) {
        auto o = Fighter(mine); o->speedLevel = from; int n = 0; while (Level(*o, spin) == from && n < 1000) ++n;
        Check(o->speedLevel == 3 && n + 1 == (from == 0 ? 60 : from == 1 ? 90 : 120), "up_full: from level " + std::to_string(from) + " to " + std::to_string(o->speedLevel) + " after " + std::to_string(n + 1));
        for (int want = 2; want >= 0; --want) { int f = 0; while (o->speedLevel == want + 1 && f < 1000) { Level(*o, kFree); ++f; } Check(o->speedLevel == want && f == 240 + 60 * want, "up_full: the way down from " + std::to_string(want + 1)); }
        o = Fighter(mine); o->speedLevel = from; Level(*o, {159, 0, 0.0f}); for (float f = 1.0f; f < 55.0f; ++f) Level(*o, {159, 0, f}); const int before = o->speedLevel; Level(*o, {159, 0, 55.0f});
        Check(before == from && o->speedLevel == 3, "up_full: the step from " + std::to_string(from));
    }
    { const std::string both = "[speed_level]\nmax = 3\nup = [60, 0, 0]\ndown = [240, 300, 360]\ngain_actions = [51, 9]\nfree_states = [0]\nstep = [[9, 0, 55]]\n";
      for (const bool word : {false, true}) for (int from = 0; from < 3; ++from) { auto o = Fighter(both + (word ? "up_full = [60, 90, 120]\n" : "")); o->speedLevel = from; int n = 0; while (o->speedLevel < 3 && n < 1000) { Level(*o, spin); ++n; }
          Check(n == (word ? 60 + 30 * from : from == 0 ? 62 : 3 - from), std::string("a file for both apps, ") + (word ? "with" : "without") + " the word: " + std::to_string(n) + " frames from level " + std::to_string(from)); }
      auto o = Fighter(both); Level(*o, {159, 0, 0.0f}); for (float f = 1.0f; f < 55.0f; ++f) Level(*o, {159, 0, f});
      Check(o->speedLevel == 0 && Level(*o, {159, 0, 55.0f}) == 2 && Level(*o, {159, 0, 56.0f}) == 3, "a file for both apps, without the word: the step and a gain in one frame are two levels"); }
    for (const Now& n : {kHit, kDown, Now{41, 1}, Now{61, 1}, Now{46, 1}, Now{0, 2}}) { auto o = Fighter(hurt); o->speedLevel = 3; o->levelUp = 5.0f; Check(Level(*o, n) == 0 && o->levelUp == 0.0f, "reset_hurt: state " + std::to_string(n.state)); }
    for (const int s : {41, 44, 61, 46, 28, 0, 150, 201}) { auto o = Fighter(hurt); o->speedLevel = 3; Check(Level(*o, {s, 0}) == 3, "reset_hurt: his own state " + std::to_string(s) + " takes the level"); }
    { auto o = Fighter(kLevel); o->speedLevel = 3; Check(Level(*o, kHit) == 3, "a hit without reset_hurt"); }
    // without the words, and in a room
    for (const bool differ : {true, false}) {
        g_session = true; g_mayDiffer = differ; auto a = Fighter(kLevel), b = std::make_unique<RosterObject>(*a); const Moveset plain = g_chars[0].moves; Fighter(mine + "reset_hurt = true\n"); const Moveset worded = g_chars[0].moves; std::mt19937 r(3); Now n{0}; int left = 0; bool same = true;
        for (int i = 0; i < 60000 && same; ++i) {
            if (left-- <= 0) { const uint32_t k = r() % 10u; n = k < 4u ? spin : k < 7u ? kFree : k < 8u ? Now{159} : k < 9u ? kHit : Now{41}; left = int(r() % 400u); n.frame = 0.0f; } else n.frame += 1.0f;
            g_chars[0].moves = plain; const int x = Level(*a, n); g_chars[0].moves = worded; const int y = Level(*b, n); same = x == y && a->levelUp == b->levelUp && a->levelDown == b->levelDown;
        }
        Check(same, "the level in a room differs from one without the words");
    }
    g_session = false; g_mayDiffer = true;
}
LONG WINAPI Stopped(EXCEPTION_POINTERS* e) {  // a call into the game's side that this test has no answer for, or an index outside its table
    if (e->ExceptionRecord->ExceptionCode == EXCEPTION_ILLEGAL_INSTRUCTION || e->ExceptionRecord->ExceptionCode == EXCEPTION_ACCESS_VIOLATION) {
        std::printf("FAIL: stopped at exe+%llX after %llu checks\n", static_cast<unsigned long long>(e->ContextRecord->Rip - reinterpret_cast<uint64_t>(GetModuleHandleW(nullptr))), static_cast<unsigned long long>(g_checks));
        std::fflush(stdout); std::_Exit(1);
    }
    return EXCEPTION_CONTINUE_SEARCH;
}
int main(int argc, char** argv) {
    if (argc < 2) return 2;
    AddVectoredExceptionHandler(1, &Stopped);
    { std::ifstream in(argv[1], std::ios::binary); std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), {});
      auto w = [&](size_t o) { return uint32_t(d[o]) << 24 | uint32_t(d[o + 1]) << 16 | uint32_t(d[o + 2]) << 8 | d[o + 3]; };
      if (d.size() < 256) return 2;
      for (int i = 0; i < 18; ++i) if (const uint32_t at = w(size_t(0x48 + 4 * i)), n = w(size_t(0x90 + 4 * i)); n) std::copy_n(d.begin() + w(size_t(4 * i)), n, g_low.begin() + (at - kLow)); }
    g_lowPristine = g_low;
    CpuContextScope scope(&g_cpu); TranslatedFunctionRegistry::Finalize();
    PutLow(kFighter + 0x8B0u, kFighterInfo); PutLow(kFighterInfo + 0x204u, 1000u);
    PutLow(kMediatorPtr, 0u); PutLow(kPlayersPtr, 0u); PutLow(0x808F3FD8u, 0u);
    g_chars.clear(); g_chars.resize(1); g_chars[0].key = "test/test"; g_mayDiffer = true; g_session = false;
    uint64_t modes = 0;
    try { Modes(); modes = g_checks; Levels(); }
    catch (const Memory::AccessViolation& e) { std::printf("FAIL: after %llu checks it asks for %s %08X\n", static_cast<unsigned long long>(g_checks), "memory that isn't there,", e.address()); std::fflush(stdout); std::_Exit(1); }
    Check(CarryShape(false) == 0x0100006500000611ull && CarryShape(true) == 0x01002219000009E0ull, "the saved state's shape isn't 1.0.9's: its states would be refused");
    for (int i = 2; i < argc; ++i) {  // a real move file: both ways, and what his item makes of it
        toml::value doc = toml::parse(std::string(argv[i])); Moveset plain, worn; Character x; x.key = "file/" + std::to_string(i);
        const bool ok = ParseMoveset(x, doc, plain), has = ItemValues(doc), w = has && ParseMoveset(x, doc, worn) && SameShape(plain, worn);
        Check(ok && (!plain.hasItem || w), std::string(argv[i]) + ": the item's values change the shape");
        std::printf("%s: %s, item %s, %s\n", argv[i], ok ? "read" : "NOT READ", plain.hasItem ? plain.item.c_str() : "none", w ? "its values fit" : "no values");
    }
    std::printf("%llu checks (%llu of the mode), %d failed\n", static_cast<unsigned long long>(g_checks), static_cast<unsigned long long>(modes), g_bad); std::fflush(stdout);
    std::_Exit(g_bad ? 1 : 0);
}
