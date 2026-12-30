// Every function of the extra characters that takes a number from the game (a general, place, slot, scene, message, weapon, army),
// with every number: 0..255, 0xFFFF, 0xFFFFFFFF; from every place of the game the source knows; with no extra character, with one
// installed, picked, beside his general, and two of one number. The whole of utage_roster.cpp, as it is, with checked arrays.
//   python gen.py <worktree>; sh bounds.sh <worktree>; ./bounds <main.dol> [key] [number]
// One line per failure (function, number, situation, place in the source); exit code 1 when there is one.
#include "abi_bridge.h"
#include "runtime_log.h"
#include <chrono>
#include <cstdarg>
#include <functional>
#include <map>
#include <random>
#include <set>
#define WIN32_LEAN_AND_MEAN
#include <windows.h>
#undef REGISTER_NATIVE_FUNCTION
#define REGISTER_NATIVE_FUNCTION(address, fn)
void LogLine(const char* f, ...);
#undef RT_LOGF
#define RT_LOGF(tag, ...) LogLine(__VA_ARGS__)
#include "utage_roster.cpp"
#include "places.inc"

// ---- the console's memory: main.dol where it lies, everything else made up from the number that is tried ----
constexpr uint32_t kLow = 0x80000000u, kLowEnd = 0x81800000u, kHigh = 0x90000000u, kHighEnd = 0x94000000u;
std::vector<uint8_t> g_low(kLowEnd - kLow), g_lowPristine;
std::unordered_map<uint32_t, uint8_t> g_written;
std::vector<uint32_t> g_lowWritten;
uint32_t g_number = 0, g_seed = 0;
uint64_t g_reads = 0;
struct TooLong {};
uint32_t Mix(uint32_t x) { x ^= x >> 16; x *= 0x7FEB352Du; x ^= x >> 15; x *= 0x846CA68Bu; return x ^ x >> 16; }
uint32_t MadeUp(uint32_t word) {  // what a word the game would have filled holds: the number, a pointer, nothing or something small
    const uint32_t h = Mix(word * 31u + g_seed);
    switch (h & 7u) {
        case 0: case 1: case 2: return g_number;
        case 3: case 4: case 5: return kHigh + (Mix(h) & 0x03FFFFE0u);
        case 6: return 0;
        default: return h >> 8 & 31u;
    }
}
bool There(uint32_t a, size_t n) { return (a >= kLow && a < kLowEnd && kLowEnd - a >= n) || (a >= kHigh && a < kHighEnd && kHighEnd - a >= n); }
uint8_t* Low(uint32_t a) { return &g_low[a - kLow]; }
uint8_t Get(uint32_t a) {
    if (++g_reads > 3000000u) throw TooLong{};
    if (a < kLowEnd) return *Low(a);
    if (const auto w = g_written.find(a); w != g_written.end()) return w->second;
    return static_cast<uint8_t>(MadeUp(a & ~3u) >> (24 - 8 * (a & 3u)));
}
void Set(uint32_t a, uint8_t v) {
    if (a < kLowEnd) { g_lowWritten.push_back(a); *Low(a) = v; } else g_written[a] = v;
}
Memory::AccessViolation::AccessViolation(uint32_t address, size_t length, std::string_view reason) : std::runtime_error("outside the memory"), address_(address), length_(length), reason_(reason) {}
void Miss(uint32_t a, size_t n) { throw Memory::AccessViolation(a, n, "outside"); }
namespace MemoryInline {
PageEntry g_pageTable[kPageCount];
uintptr_t g_fullPageBias[kPageCount], g_fullReadablePageBias[kPageCount], g_fullWritablePageBias[kPageCount];
const SparseWritablePageTable* g_sparseWritablePageTables[kPageCount];
uint8_t g_deferredReadCoveredPages[kPageCount];
uint8_t Read8Slow(uint32_t a) { if (!There(a, 1)) Miss(a, 1); return Get(a); }
uint16_t Read16Slow(uint32_t a) { if (!There(a, 2)) Miss(a, 2); return static_cast<uint16_t>(Get(a) << 8 | Get(a + 1)); }
uint32_t Read32Slow(uint32_t a) { if (!There(a, 4)) Miss(a, 4); return uint32_t(Get(a)) << 24 | uint32_t(Get(a + 1)) << 16 | uint32_t(Get(a + 2)) << 8 | Get(a + 3); }
uint64_t Read64Slow(uint32_t a) { return uint64_t(Read32Slow(a)) << 32 | Read32Slow(a + 4); }
void Write8Slow(uint32_t a, uint8_t v) { if (!There(a, 1)) Miss(a, 1); Set(a, v); }
void Write16Slow(uint32_t a, uint16_t v) { if (!There(a, 2)) Miss(a, 2); Set(a, uint8_t(v >> 8)); Set(a + 1, uint8_t(v)); }
void Write32Slow(uint32_t a, uint32_t v) { if (!There(a, 4)) Miss(a, 4); for (int i = 0; i < 4; ++i) Set(a + i, uint8_t(v >> (24 - 8 * i))); }
void Write64Slow(uint32_t a, uint64_t v) { Write32Slow(a, uint32_t(v >> 32)); Write32Slow(a + 4, uint32_t(v)); }
}  // namespace MemoryInline
bool Memory::Contains(uint32_t a, size_t n) { return There(a, n); }
uint8_t* Memory::GetPointer(uint32_t a) { static uint8_t s_room[256]; if (!There(a, 1)) Miss(a, 1); if (a < kLowEnd) return Low(a); for (uint32_t i = 0; i < 255; ++i) s_room[i] = There(a + i, 1) ? Get(a + i) : 0; s_room[255] = 0; return s_room; }

// ---- the game's functions: each answers with something made up, too ----
uint32_t g_calls = 0;
void GameFunction(CpuContext* c) {
    if (++g_calls > 20000u) throw TooLong{};
    g_reads += 20;
    c->gpr[3] = MadeUp(0x90000000u + 4u * g_calls);
}
void (*(*g_functionAt)(uint32_t))(CpuContext*) = nullptr;  // item.cpp: the function that stands for an address of the game
const RawDispatchRecord* TranslatedFunctionRegistry::FindRawByAddressPtrSlow(uint32_t address) {
    static std::map<uint32_t, RawDispatchRecord> s_all;
    const auto [it, fresh] = s_all.try_emplace(address);
    if (fresh) it->second = {address, g_functionAt != nullptr ? g_functionAt(address) : &GameFunction, 0, true};
    return &it->second;
}
const TranslatedFunctionInfo* TranslatedFunctionRegistry::FindByAddressPtrSlow(uint32_t) { return nullptr; }
void TranslatedFunctionRegistry::Finalize() { lookupPublished_.store(true); }  // every address answers from here on
void Copier(CpuContext* c, uint32_t address) { (g_functionAt != nullptr ? g_functionAt(address) : &GameFunction)(c); }
extern "C" { void func_800D0ED8(CpuContext* c) { GameFunction(c); } void func_80728A00(CpuContext* c) { GameFunction(c); }
void func_80108A20(CpuContext* c) { Copier(c, 0x80108A20u); } void func_80108AEC(CpuContext* c) { Copier(c, 0x80108AECu); }
void func_80108C94(CpuContext* c) { Copier(c, 0x80108C94u); } void func_80108F9C(CpuContext* c) { Copier(c, 0x80108F9Cu); } }
CpuContext g_cpu;
CpuContext& GetPersistentCpuContext() { return g_cpu; }

// ---- a call that may fail ----
int g_failures = 0, g_long = 0; uint64_t g_done = 0, g_outside = 0, g_lines = 0;
std::map<std::string, int> g_seen;
std::string g_doing;
CONTEXT g_back; volatile bool g_cameBack;  // where a call that failed goes on
DWORD g_code; uint64_t g_at, g_where;
LONG WINAPI Caught(EXCEPTION_POINTERS* e) {
    const DWORD code = e->ExceptionRecord->ExceptionCode;
    if (code != EXCEPTION_ILLEGAL_INSTRUCTION && code != EXCEPTION_ACCESS_VIOLATION && code != EXCEPTION_INT_DIVIDE_BY_ZERO && code != EXCEPTION_STACK_OVERFLOW) return EXCEPTION_CONTINUE_SEARCH;
    static uint64_t s_call = ~0ull; static int s_again = 0;
    if (s_call != g_done) { s_call = g_done; s_again = 0; }
    if (++s_again > 4) {  // the way back itself fails: say where and stop
        std::printf("FAIL: no way back (exception %08lX at exe+%llX, address %llX) | %s\n", code, static_cast<unsigned long long>(e->ContextRecord->Rip - reinterpret_cast<uint64_t>(GetModuleHandleW(nullptr))),
                    static_cast<unsigned long long>(e->ExceptionRecord->ExceptionInformation[1]), g_doing.c_str());
        std::fflush(stdout); std::_Exit(1);
    }
    g_code = code; g_at = e->ContextRecord->Rip;
    g_where = code == EXCEPTION_ACCESS_VIOLATION ? e->ExceptionRecord->ExceptionInformation[1] : 0;
    g_cameBack = true;
    *e->ContextRecord = g_back;
    return EXCEPTION_CONTINUE_EXECUTION;
}
void Fail(const std::string& what) {
    ++g_failures;
    if (++g_seen[what] == 1) std::printf("FAIL: %s | first: %s\n", what.c_str(), g_doing.c_str());
    std::fflush(stdout);
}
template <typename F>
void Try(const char* name, const std::string& how, F&& call) {
    g_doing = std::string(name) + ", number " + std::to_string(static_cast<int32_t>(g_number)) + ", " + how;
    g_reads = 0; g_calls = 0; ++g_done;
    g_cameBack = false;
    RtlCaptureContext(&g_back);
    if (!g_cameBack) {
        try { call(); }
        catch (const Memory::AccessViolation&) { ++g_outside; }  // a made-up pointer: the game's own code would stop at it as well
        catch (const TooLong&) { if (++g_long <= 5) std::printf("note: stopped as too long: %s (%llu reads, %u calls)\n", g_doing.c_str(), static_cast<unsigned long long>(g_reads), g_calls); }
        catch (const std::exception& e) { Fail(std::string(name) + ": exception " + e.what()); }
    } else {
        char at[96];
        std::snprintf(at, sizeof(at), " at exe+%llX (%s)", static_cast<unsigned long long>(g_at - reinterpret_cast<uint64_t>(GetModuleHandleW(nullptr))),
                      g_code == EXCEPTION_ILLEGAL_INSTRUCTION ? "index outside its table" : g_code == EXCEPTION_ACCESS_VIOLATION ? "host memory that isn't there" : "stack or division");
        Fail(std::string(name) + at);
    }
    for (const uint32_t a : g_lowWritten) g_low[a - kLow] = g_lowPristine[a - kLow];
    g_lowWritten.clear(); g_written.clear();
}
void LogLine(const char* f, ...) { char b[4096]; va_list a; va_start(a, f); std::vsnprintf(b, sizeof b, f, a); va_end(a); ++g_lines; }

// ---- the situations ----
std::vector<std::filesystem::path> SaveStateFoldersKept() { return {}; }  // savestate.cpp
std::string g_key = "azai/azai"; int g_general = 16;
constexpr uint32_t kMed = 0x90100000u, kSaveAt = 0x90200000u, kStack = 0x93000000u, kText = 0x93100000u;
Character Extra(const std::string& key, int general, const char* tag) {
    Character c;
    char n[8]; std::snprintf(n, sizeof n, "%03d", general);
    c.key = key; c.base = general; c.tag = tag; c.nameTag = std::string("r9") + tag; c.dir = "/nativeWii/roster/" + key;
    c.plToken = std::string("pl") + n; c.wpToken = std::string("wp") + n; c.wpTag = "w9" + c.nameTag.substr(1);
    const std::string pl = c.plToken;
    for (const char* end : {"", "_def", "_model", "_wep00"}) {
        const std::string name = "rom\\player\\" + pl + "\\" + pl + end; std::string own = name; ReplaceAll(own, pl, c.nameTag);
        c.ownArchives[name] = "roster\\" + key + "\\" + own; c.ownNames.insert(own);
    }
    for (const char* name : {"actorparam\\%s\\%s", "motion\\%s\\%s", "sound\\se\\pl\\%s\\se_%s"}) { char b[96]; std::snprintf(b, sizeof b, name, c.nameTag.c_str(), c.nameTag.c_str()); c.ownNames.insert(b); }
    c.menuArchives["rom\\jpn\\tenka\\tenka_" + pl] = "roster\\" + key + "\\tenka"; c.menuNames.insert("id\\texture\\jpn\\name\\name_" + std::string(n) + "_id_hq");
    c.weaponAttack = {10, 20, 30, 40, 50, 60, 70}; c.element = 4; c.page = 1; c.rank = 0; c.collection = 100; c.hasStats = true; c.statHp = 5;
    c.demos[0] = {"roster\\demo", 3, 4};
    return c;
}
struct Scene { const char* name; int chars; int pick[2]; uint32_t players; bool pair; };
const Scene kScenes[] = {{"no extra character", 0, {-1, -1}, 1, false}, {"installed, not picked", 1, {-1, -1}, 1, false}, {"alone", 1, {0, -1}, 1, false},
                         {"player 1, his general player 2", 1, {0, -1}, 2, true}, {"player 2, his general player 1", 1, {-1, 0}, 2, true}, {"two of one number", 2, {0, 1}, 2, true}};
void PutLow(uint32_t a, uint32_t v) { for (int i = 0; i < 4; ++i) g_low[a - kLow + i] = g_lowPristine[a - kLow + i] = uint8_t(v >> (24 - 8 * i)); }
void Enter(const Scene& s) {
    g_chars.clear(); g_side.clear(); g_stash.clear(); g_own = {}; g_sideLoaded = true; g_nameContexts.clear(); g_guardGood.clear(); g_guardGeneral.clear();
    if (s.chars > 0) g_chars.push_back(Extra(g_key, g_general, "one"));
    if (s.chars > 1) g_chars.push_back(Extra("second/second", g_general, "two"));
    for (int p = 0; p < 2; ++p) { g_pick[p] = s.pick[p]; g_heldPick[p] = -1; g_ownUi[p] = {}; if (s.pick[p] >= 0) { OwnUi& o = g_ownUi[p]; o.n = s.pick[p]; o.army = o.kamon = o.param = o.cpName = o.cpFaceMsg = o.cpFace = o.name128 = o.cpNameArmy = o.cpFaceArmy = o.evp = o.wep = 0x90300000u; } }
    g_ownUiOn = g_statusOn = g_ownNamesActive = s.pick[0] >= 0 || s.pick[1] >= 0;
    g_nameHooks = s.chars > 0; g_inStatus = false; g_rosterObjects[0] = {}; g_rosterObjects[1] = {};
    PutLow(kMediatorPtr, kMed); PutLow(kSavePtr, kSaveAt); PutLow(0x808F34B8u, 0x90280000u); PutLow(0x808F34A0u, 0x90290000u);
}
bool g_mayDiffer = true, g_session = false;  // no session; a session of 1.1.0s: both true; one with a 1.0.9: false, true
bool NetplayCompat::CourseMayDiffer() { return g_mayDiffer; }
bool NetplaySession::Active() { return g_session; }
// World with every kind of session and of character: with an own item and without
void World(const Scene& s, uint32_t mode);
void AnyWorld(const Scene& s, uint32_t mode) {
    g_mayDiffer = g_seed % 5u != 0; g_session = g_seed % 5u < 2u;
    for (auto& c : g_chars) c.moves.hasItem = g_seed % 3u != 0;
    World(s, mode);
}
void World(const Scene& s, uint32_t mode) {  // the words the source asks for first are as the game has them
    if (s.chars == 0 && (g_seed & 1u)) return;  // also with a mediator that says anything
    const uint32_t id = static_cast<uint32_t>(g_general);
    Memory::Write32(kMed + kPlayerId, s.pick[0] >= 0 || s.pair ? id : g_number); Memory::Write32(kMed + kPlayerId + 4u, s.pair ? id : g_number);
    Memory::Write32(kMed + kMode, mode); Memory::Write32(kMed + 0x1B8u, s.players == 2 ? 0x01000000u : 0u);
}
void Registers(uint32_t kind, uint32_t place) {  // kind: which register(s) hold the number; the others point somewhere
    g_cpu = {};
    for (uint32_t r = 0; r < 32; ++r) g_cpu.gpr[r] = kind == 32 || kind == r ? g_number : 0x90400000u + r * 0x8000u;
    if (kind == 33) for (uint32_t r = 4; r < 32; ++r) g_cpu.gpr[r] = MadeUp(0x90500000u + 4u * r);
    g_cpu.gpr[1] = kStack; g_cpu.gpr[2] = 0x808FB000u; g_cpu.gpr[13] = 0x808FA520u; g_cpu.lr = place;
    Memory::Write32(kStack, kStack + 0x100u); Memory::Write32(kStack + 0x104u, place);
}
void Text(const std::string& s) { for (size_t i = 0; i <= s.size(); ++i) Memory::Write8(kText + uint32_t(i), i < s.size() ? uint8_t(s[i]) : 0); g_cpu.gpr[5] = kText; }

// Every archive of the disc (arcnames.py --list), with the characters as the applier wrote them (roster.toml): whose are the names inside?
//   ./bounds <main.dol> --archives <list> <roster.toml>
int Archives(const char* listFile, const char* tomlFile) {
    std::vector<std::string> all;
    { std::ifstream in(listFile); for (std::string l; std::getline(in, l);) { while (!l.empty() && l.back() == '\r') l.pop_back(); if (!l.empty()) all.push_back(l); } }
    _putenv("BASARA_ROSTER_PAIR=1");
    const auto rosters = toml::parse(std::string(tomlFile));
    int wrong = 0; uint64_t asked = 0;
    const auto Wrong = [&](const std::string& what) { if (++wrong <= 40) std::printf("FAIL: %s\n", what.c_str()); };
    std::vector<Character> chars;
    for (const auto& item : toml::find<std::vector<toml::value>>(rosters, "character")) {
        Character c = Extra(toml::find<std::string>(item, "key"), static_cast<int>(toml::find<int64_t>(item, "base")), "one");
        if (item.contains("name_tag")) c.nameTag = toml::find<std::string>(item, "name_tag");
        c.dir = toml::find<std::string>(item, "dir"); c.files = toml::find<std::vector<std::string>>(item, "files"); c.ownNames.clear();
        for (const char* name : {"model\\game\\%s\\%s_body00_bm", "effect\\efl\\pl\\%s\\%s_000", "sound\\se\\pl\\%s\\se_%s"}) { char b[96]; std::snprintf(b, sizeof b, name, c.nameTag.c_str(), c.nameTag.c_str()); c.ownNames.insert(b); }
        chars.push_back(c);
    }
    g_fst.index.clear(); uint32_t entry = 1;
    for (const std::string& a : all) g_fst.index[Normal("nativeWii/rom/" + a)] = entry++;
    for (const Character& c : chars) for (const std::string& f : c.files) g_fst.index[Normal(c.dir + "/" + f)] = entry++;
    Enter(kScenes[0]); g_swapped = Wanted();
    if (!g_swapped.empty()) Wrong("files laid over without an extra character");
    for (const std::string& a : all) { ++asked; if (ContentOf("rom\\" + a.substr(0, a.size() - 4)) != kPlaysBase) Wrong("without an extra character: " + a); }
    for (size_t k = 0; k < chars.size(); ++k) for (int how = 0; how < 4; ++how) {  // player 1, player 2, each also with his general as the other
        const int slot = how & 1; const bool pair = how >= 2; const Character& c = chars[k]; g_general = c.base; g_number = uint32_t(c.base);
        const Scene s{"", 1, {slot == 0 ? 0 : -1, slot == 1 ? 0 : -1}, pair ? 2u : 1u, pair};
        g_written.clear(); g_reads = 0; Enter(s); g_seed = 0; World(s, 0);
        g_chars[0] = c; g_own.base = pair ? c.base : -1; g_borrowed.clear(); g_demoOwner = -1; g_swapped = Wanted();
        if ((PairBase() == c.base) != pair) Wrong("the pair isn't set up");
        std::vector<std::string> his;
        const std::set<std::string> list(c.files.begin(), c.files.end());
        char names[3][64]; const int b = c.base;
        std::snprintf(names[0], 64, "model\\game\\pl%03d\\pl%03d_body00_BM", b, b); std::snprintf(names[1], 64, "effect\\efl\\pl\\pl%03d\\pl%03d_000", b, b); std::snprintf(names[2], 64, "sound\\se\\pl\\pl%03d\\se_pl%03d", b, b);
        const uint32_t at[3] = {0x806CBBFCu, 0x800836E8u, 0x806D573Cu};
        const std::string where = c.key + (slot ? " player 2" : " player 1") + (pair ? ", his general the other" : "") + ": ";
        for (const std::string& a : all) {
            const int whose = ContentOf("rom\\" + a.substr(0, a.size() - 4)); const bool brings = list.count("rom/" + a) != 0 && a.compare(0, 5, "demo/") != 0, enemy = a.compare(0, 6, "enemy/") == 0; ++asked; g_reads = 0; g_calls = 0;
            if (whose == 0) his.push_back(a);
            if (whose != 0 && whose != kPlaysBase) Wrong(where + "nobody's: " + a);
            if (whose == 0 && !brings) Wrong(where + "given to him, but he doesn't bring it: " + a);
            if (whose != 0 && brings && !pair) Wrong(where + "he brings it, but it is the general's: " + a);
            if (whose == 0 && (enemy || a.compare(0, 6, "stage/") == 0)) Wrong(where + "a mission's archive: " + a);
            ArchiveLoad load; load.thread = Guest32(0x800000E4u); load.content = whose; load.mission = enemy; g_archiveLoads.assign(1, load); g_missionLoads.clear();
            for (int i = 0; i < 3; ++i) {
                g_cpu = {}; g_cpu.gpr[1] = kStack; g_cpu.lr = at[i]; ++asked; std::string own; FileNote note(&g_cpu, names[i], at[i], 0);
                const int n = OutsideCharacter(&g_cpu, names[i], at[i], 0, own, note);
                if (n != (whose == 0 ? 0 : -1)) Wrong(where + a + ": " + names[i] + (n == 0 ? " given to him" : " kept from him"));
            }
            if (enemy && g_missionLoads != std::vector<int>{b}) Wrong(where + a + ": the general isn't noted");
            g_archiveLoads.clear();
        }
        // his own win scene is his only while it is loaded (DemoRequest sets the owner), and then every scene file is
        g_demoRecord = 0x90600000u; g_demoArchive = Guest32(g_demoRecord + 4u); g_demoOwner = 0;
        for (const std::string& a : all) if (a.compare(0, 5, "demo/") == 0) { ++asked; g_reads = 0; if (ContentOf("rom\\" + a.substr(0, a.size() - 4)) != 0) Wrong(where + "his win scene is loaded, but not his: " + a); }
        g_demoOwner = -1;
        if (ContentOf(AsArchive(c.dir.substr(11)) + "\\rom\\player\\" + c.nameTag) != 0) Wrong(where + "his own files aren't his");
        std::printf("%s%zu archives of the disc are his:", where.c_str(), his.size());
        for (size_t i = 0; i < his.size(); ++i) if (i < 5 || i + 1 == his.size()) std::printf("%s %s", i + 1 == his.size() && i > 5 ? " ..." : "", his[i].c_str());
        std::printf("\n");
    }
    std::printf("%zu archives, %zu characters, %llu questions, %d wrong\n", all.size(), chars.size(), static_cast<unsigned long long>(asked), wrong);
    return wrong != 0;
}

int main(int argc, char** argv) {
    if (argc < 2) return 2;
    if (argc > 2) g_key = argv[2];
    if (argc > 3) g_general = std::atoi(argv[3]);
    { std::ifstream in(argv[1], std::ios::binary); std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), {});
      auto w = [&](size_t o) { return uint32_t(d[o]) << 24 | uint32_t(d[o + 1]) << 16 | uint32_t(d[o + 2]) << 8 | d[o + 3]; };
      if (d.size() < 256) return 2;
      for (int i = 0; i < 18; ++i) if (const uint32_t at = w(0x48 + 4 * i), n = w(0x90 + 4 * i); n) std::copy_n(d.begin() + w(4 * i), n, g_low.begin() + (at - kLow)); }
    g_lowPristine = g_low;
    _putenv("BASARA_ROSTER_FILELOG=1"); _putenv("BASARA_ROSTER_TALKLOG=1");  // the logs are read by the same rules
    if (g_key == "--archives") return argc > 4 ? Archives(argv[3], argv[4]) : 2;
    AddVectoredExceptionHandler(1, Caught);
    CpuContextScope scope(&g_cpu);
    TranslatedFunctionRegistry::Finalize();
    static const RawDispatchRecord s_original{kNewInstance[16], &GameFunction, 0, true};
    for (auto& original : g_newInstanceOriginal) original = &s_original;
    std::vector<uint32_t> numbers; for (uint32_t i = 0; i < 256; ++i) numbers.push_back(i); numbers.push_back(0xFFFFu); numbers.push_back(0xFFFFFFFFu);
    using Fn = void (*)(CpuContext*);
#define F(name) {#name, &name}
    const std::vector<std::pair<const char*, Fn>> natives = {F(UtageRosterBeforeSave_HLE), F(UtageRosterCellToId_HLE), F(UtageRosterDefaultAlly_HLE), F(UtageRosterDramaRequest_HLE), F(UtageRosterEffectBudget_HLE),
        F(UtageRosterFlagClear_HLE), F(UtageRosterFlagGet_HLE), F(UtageRosterFlagSet_HLE), F(UtageRosterGetEquipment_HLE), F(UtageRosterGetPlayer_HLE), F(UtageRosterGetResource_HLE), F(UtageRosterGetTenka_HLE),
        F(UtageRosterGetVersus_HLE), F(UtageRosterItemAdd_HLE), F(UtageRosterItemCount_HLE), F(UtageRosterItemLeft_HLE), F(UtageRosterItemPicture_HLE), F(UtageRosterItemStatus_HLE), F(UtageRosterItemWear_HLE),
        F(UtageRosterMessageSet_HLE), F(UtageRosterPl016PreviewWeapon_HLE), F(UtageRosterPlaySe_HLE), F(UtageRosterResourceKey_HLE), F(UtageRosterSelectable_HLE), F(UtageRosterSetEquipment_HLE),
        F(UtageRosterSetPlayer_HLE), F(UtageRosterSetTenka_HLE), F(UtageRosterSetVersus_HLE), F(UtageRosterSkillTable_HLE), F(UtageRosterTalkFirstPage_HLE), F(GetResourceVirtualHook), {"NewInstanceHook", &NewInstanceHook<16>}};
#undef F
    // the names the game makes from a number; %1 = as three digits, and what the source does with them
    const char* const names[] = {"rom\\demo\\evp\\evp%03d_00", "rom\\demo\\evp\\evp%03d_10", "rom\\demo\\evs\\evs017_%03d_00", "rom\\demo\\evs\\evs%03d_016_00", "rom\\demo\\evm\\evm%03d_01", "rom\\player\\pl%03d\\pl%03d",
        "rom\\player\\pl%03d\\pl%03d_model", "rom\\player\\pl%03d\\pl%03d_wep00", "actorParam\\pl%03d\\pl%03d", "id\\texture\\jpn\\cp_face\\cp_face_%03d_ID_HQ", "id\\texture\\jpn\\cp_face_msg\\cp_face_msg_%03d_ID_HQ",
        "id\\texture\\jpn\\cp_name_pl\\cp_name_pl_%03d_ID_HQ", "id\\texture\\jpn\\cp_name_army\\cp_name_army_%03d_a_ID_HQ", "id\\texture\\jpn\\cp_face_army\\cp_face_army_%03d_ID_HQ", "id\\texture\\jpn\\name\\name_%03d_ID_HQ",
        "id\\texture\\jpn\\kamon\\kamon_%03d_ID_HQ", "id\\texture\\jpn\\army\\army_%03d_ID_HQ", "id\\texture\\jpn\\wep\\wep_%03d_ID_HQ", "id\\texture\\jpn\\evp\\evp%03d_000_ID_HQ", "rom\\jpn\\msg\\m%03d_pl%03d", "rom\\ind\\id\\msg_m017_pl%03d",
        "rom\\jpn\\tenka\\tenka_pl%03d", "sound\\se\\pl\\pl%03d\\se_pl%03d", "motion\\pl%03d\\pl%03d", "%d", "pl%d", "rom\\demo\\evp\\evp%d", ""};
    const auto started = std::chrono::steady_clock::now();
    CreateThread(nullptr, 0, [](void*) -> DWORD {  // a call that never comes back: 20 s in one call
        for (uint64_t last = ~0ull;;) {
            Sleep(20000);
            if (g_done == last) { std::printf("FAIL: never comes back | %s (%llu reads, %u calls)\n", g_doing.c_str(), static_cast<unsigned long long>(g_reads), g_calls); std::fflush(stdout); std::_Exit(1); }
            last = g_done;
        }
    }, nullptr, 0, nullptr);
    uint64_t wrong = 0;
    for (const Scene& s : kScenes) {
        Enter(s);
        const uint64_t before = g_done;
        uint64_t own = 0;
        for (const uint32_t v : numbers) {
            g_number = v; g_seed = v * 7u + 1u;
            const int i = static_cast<int>(v);
            const std::string in = s.name;
            const auto one = [&](const char* name, auto&& call) { for (uint32_t mode = 0; mode < 5; ++mode) { ++g_seed; Try(name, in + ", mode " + std::to_string(mode), [&] { AnyWorld(s, mode); Registers(33, 0x800D0F00u); call(); }); } };
            // the ones that take a number
            one("VanillaAlive", [&] { if (VanillaAlive(i) && (i < 0 || i >= kBaseCount)) Fail("VanillaAlive says yes to a number that is no general"); });
            one("MissionHas", [&] { if (MissionHas(i) && (i < 0 || i >= kBaseCount)) Fail("MissionHas says yes to a number that is no general"); });
            one("IsVanillaActor", [&] { IsVanillaActor(i, 0x90400000u); });
            one("DiscArmy", [&] { DiscArmy(i); });
            one("HisVoice", [&] { for (int s = -1; s < 256; ++s) HisVoice(i, s); });
            one("SlotPlays", [&] { const int n = SlotPlays(v); if (v > 1u && n != kPlaysBase) Fail("SlotPlays: a slot that is no player's"); });
            one("PlayedAs", [&] { const int n = PlayedAs(i, kMed); if (n >= 0 && g_chars[static_cast<size_t>(n)].base != i) Fail("PlayedAs: another's number"); });
            one("PlacedAs", [&] { PlacedAs(&g_cpu, v); });
            one("PairAsks", [&] { uint32_t place = 0; PairAsks(&g_cpu, v, &place); });
            one("AloneAsks", [&] { AloneAsks(&g_cpu, v); });
            one("HeaderStatusParam", [&] { HeaderStatusParam(&g_cpu, 0x90400000u, i); });
            one("SelectWeaponParam", [&] { SelectWeaponParam(&g_cpu, 0x90400000u, i); });
            one("SelectStatusParam", [&] { SelectStatusParam(&g_cpu, 0x90400000u, v, i); });
            one("SkillTableFor", [&] { SkillTableFor(&g_cpu, v); });
            one("LogMissionGenerals", [&] { LogMissionGenerals(); });
            one("MissionGenerals", [&] { for (const int id : MissionGenerals(kMed)) if (id < 0 || id >= kBaseCount) Fail("MissionGenerals gives a number that is no general"); });
            one("CharacterOfRun", [&] { CharacterOfRun(kSaveAt, v); });
            one("NoteLastPick", [&] { NoteLastPick(kSaveAt + kGameData); });
            one("NotesAtSave", [&] { NotesAtSave(kSaveAt); });
            one("BriefingEntry", [&] { BriefingEntry(&g_cpu); });
            one("RequestActor", [&] { RequestActor(&g_cpu); });
            one("OwnArmyIcon", [&] {  // the map of the armies is open
                g_menuManager = 0x90700000u; Memory::Write32(g_menuManager, kTenkaManagerVtable); Memory::Write32(g_menuManager + 0x294u, 0x90710000u);
                Memory::Write32(0x90710000u, kArmyIconVtable); OwnArmyIcon(&g_cpu); g_menuManager = 0; OwnArmyIcon(&g_cpu);
            });
            for (int pages : {0, 1, 3, 8, i}) one("CarrierTalk", [&] { CarrierTalk(&g_cpu, 0x90600000u, 0x90610000u, v, pages, v); });
            one("LogTalk", [&] { LogTalk(&g_cpu, 0x90600000u, 0x90610000u, v, 3, v); });
            // the game's calls that come to us, the number in each register and in all, then registers full of made-up words
            for (const auto& [name, fn] : natives) for (uint32_t kind = 3; kind < 34; ++kind) { ++g_seed; Try(name, in + ", register " + std::to_string(kind), [&] { AnyWorld(s, kind % 5u); Registers(kind, 0x800D0F00u + 4u * kind); fn(&g_cpu); }); }
            // from every place the source knows, a few for each number
            for (size_t k = v % 97u; k < std::size(kPlaces); k += 97u) for (const auto& [name, fn] : natives) { ++g_seed; Try(name, in, [&] { AnyWorld(s, k % 5u); Registers(33, kPlaces[k]); fn(&g_cpu); }); }
            // the names made from the number: from every place, what is given is the name asked for unless it is his number (or army)
            for (const char* pattern : names) {
                char asked[128]; std::snprintf(asked, sizeof asked, pattern, i, i);
                const bool his = i == g_general || i == DiscArmy(g_general) || std::strstr(pattern, "_016_") != nullptr;
                const bool plain = std::strncmp(pattern, "rom\\demo", 8) == 0;
                for (size_t k = v % (plain ? 29u : 97u); k < std::size(kPlaces); k += plain ? 29u : 97u) {
                    ++g_seed;
                    static std::string s_given;
                    s_given = asked;
                    const auto record = [](CpuContext* c) { s_given = GuestCString(static_cast<uint32_t>(c->gpr[5]), 255); GameFunction(c); };
                    for (const bool preload : {false, true}) ++g_seed, Try("ResourceRequest", in + ", " + asked, [&] {
                        World(s, k % 5u); Registers(33, plain && k % 3u ? kDemoLoad : kPlaces[k]); Text(asked);
                        if (plain && k % 3u) g_cpu.gpr[4] = kDtiArchive;
                        const int who = (g_seed >> 1) % 3u == 0 ? -1 : s.pick[(g_seed >> 1) % 3u - 1u];  // inside a fighter's own function, or not
                        g_nameContexts.clear();
                        if (who >= 0) g_nameContexts.push_back({&g_cpu, who});
                        ResourceRequest(&g_cpu, record, preload);
                        if (who >= 0 && !plain && s_given != asked) {
                            const Character& c = g_chars[static_cast<size_t>(who)];
                            const std::string low = Lower(s_given);
                            if (low.find(c.nameTag) == std::string::npos && low.find(c.key) == std::string::npos) Fail(std::string("inside one's function another's file is given: ") + pattern);
                        }
                        if (his && s_given != asked) ++own;
                        if (!his && s_given != asked) { ++wrong; Fail(std::string("another file is given for a number that isn't his: ") + pattern); }
                    });
                    g_inStatus = false; g_nameContexts.clear(); ForgetDemoOwner(); g_demoSwap = {-1, -1};
                }
                Try("NoteMissionLoad", asked, [&] { World(s, 0); NoteMissionLoad(asked); });
                Try("TalkFileBase", asked, [&] { const int b = TalkFileBase(asked); if (b >= kBaseCount) Fail("TalkFileBase gives a number that is no general"); });
                Try("ContentOf", asked, [&] { World(s, 0); ContentOf(asked); });
            }
            g_missionLoads.clear();
        }
        std::printf("%s: %llu calls, his own file given %llu times\n", s.name, static_cast<unsigned long long>(g_done - before), static_cast<unsigned long long>(own)); std::fflush(stdout);
        g_doing = s.name;
        if (own == 0 && (s.pick[0] >= 0 || s.pick[1] >= 0)) Fail("his own file is never given: the test doesn't reach the rule");
        if (own != 0 && s.pick[0] < 0 && s.pick[1] < 0) Fail("a file of a character nobody plays is given");
    }
    std::printf("%llu calls in %.0f s, %llu log lines, %llu stopped at a made-up address, %d too long; %zu kinds of failure, %d in all\n", static_cast<unsigned long long>(g_done),
                std::chrono::duration<double>(std::chrono::steady_clock::now() - started).count(), static_cast<unsigned long long>(g_lines), static_cast<unsigned long long>(g_outside), g_long, g_seen.size(), g_failures);
    std::fflush(stdout);
    std::_Exit(g_failures ? 1 : 0);
}
