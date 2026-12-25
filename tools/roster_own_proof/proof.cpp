// Proof of utage_roster_own.inc on this PC, without the game: the real source against the game's own instructions.
#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <cstdarg>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <initializer_list>
#include <map>
#include <memory>
#include <random>
#include <string>
#include <vector>
#define XXH_INLINE_ALL
#include <xxhash.h>
#include "roster_side.h"
constexpr uint32_t LO = 0x80000000u, SIZE = 0x01800000u;
std::vector<uint8_t> g_mem(SIZE);
struct CpuContext { uint32_t gpr[32] = {}; uint32_t cr = 0, lr = 0, ctr = 0, xer = 0; double fpr[32] = {}; };
namespace Memory {
bool Contains(uint32_t a, uint32_t n) { return a >= LO && a - LO <= SIZE - n; }
void Die(uint32_t a) { std::printf("BAD ADDRESS %08X\n", a); std::exit(3); }
uint8_t Read8(uint32_t a) { if (!Contains(a, 1)) Die(a); return g_mem[a - LO]; }
uint16_t Read16(uint32_t a) { return uint16_t(Read8(a) << 8 | Read8(a + 1)); }
uint32_t Read32(uint32_t a) { if (!Contains(a, 4)) Die(a); const uint8_t* p = &g_mem[a - LO]; return uint32_t(p[0]) << 24 | uint32_t(p[1]) << 16 | uint32_t(p[2]) << 8 | p[3]; }
bool TryRead32(uint32_t a, uint32_t& v) { if (!Contains(a, 4)) return false; v = Read32(a); return true; }
void Write8(uint32_t a, uint8_t v) { if (!Contains(a, 1)) Die(a); g_mem[a - LO] = v; }
void Write16(uint32_t a, uint16_t v) { Write8(a, uint8_t(v >> 8)); Write8(a + 1, uint8_t(v)); }
void Write32(uint32_t a, uint32_t v) { Write16(a, uint16_t(v >> 16)); Write16(a + 2, uint16_t(v)); }
}
CpuContext* g_ctx = nullptr;
CpuContext* TryGetCpuContext() { return g_ctx; }
bool g_print = false; std::vector<std::string> g_log;
void LogF(const char* f, ...) { char b[2048]; va_list a; va_start(a, f); std::vsnprintf(b, sizeof b, f, a); va_end(a); if (g_log.size() < 20000) g_log.push_back(b); if (g_print) std::fputs(b, stdout); }
#define RT_LOGF(tag, ...) LogF(__VA_ARGS__)

// ---- the game's instructions ----
constexpr uint32_t STOP = 0x80001000u;
void Interpret(CpuContext& c, uint32_t pc) {
    uint32_t* r = c.gpr;
    for (int steps = 0; pc != STOP; ++steps) {
        if (steps > 2000000) { std::printf("endless\n"); std::exit(3); }
        const uint32_t w = Memory::Read32(pc), op = w >> 26, d = w >> 21 & 31, a = w >> 16 & 31, b = w >> 11 & 31;
        const uint32_t s = uint32_t(int32_t(int16_t(w))), u = w & 0xFFFF, ea = (a ? r[a] : 0) + s;
        uint32_t next = pc + 4;
        auto cmp = [&](bool lt, bool gt) { const uint32_t f = d >> 2; c.cr = (c.cr & ~(0xFu << (28 - 4 * f))) | (lt ? 8u : gt ? 4u : 2u) << (28 - 4 * f); };
        auto rc = [&](uint32_t v) { c.cr = (c.cr & 0x0FFFFFFFu) | (int32_t(v) < 0 ? 8u : v ? 4u : 2u) << 28; };
        auto carry = [&](bool x) { c.xer = (c.xer & ~0x20000000u) | (x ? 0x20000000u : 0u); };
        switch (op) {
            case 7: r[d] = r[a] * s; break;
            case 10: cmp(r[a] < u, r[a] > u); break;
            case 11: cmp(int32_t(r[a]) < int32_t(s), int32_t(r[a]) > int32_t(s)); break;
            case 12: case 13: { const uint64_t x = uint64_t(r[a]) + s; r[d] = uint32_t(x); carry(x >> 32); if (op == 13) rc(r[d]); break; }
            case 14: r[d] = ea; break;
            case 15: r[d] = (a ? r[a] : 0) + (u << 16); break;
            case 16: {
                bool ok = true;
                if (!(d & 4)) { --c.ctr; ok = (c.ctr != 0) != bool(d & 2); }
                if (!(d & 16)) ok = ok && bool(c.cr >> (31 - a) & 1) == bool(d & 8);
                if (w & 1) c.lr = pc + 4;
                if (ok) next = pc + uint32_t(int32_t(int16_t(w & 0xFFFC)));
                break;
            }
            case 18: if (w & 1) c.lr = pc + 4; next = pc + (uint32_t(int32_t(w << 6) >> 6) & ~3u); break;
            case 19: if ((w >> 1 & 1023) != 16 || d != 20) { std::printf("op 19 at %08X\n", pc); std::exit(3); } next = c.lr; break;
            case 21: { const uint32_t sh = b, mb = w >> 6 & 31, me = w >> 1 & 31, x = sh ? r[d] << sh | r[d] >> (32 - sh) : r[d];
                const uint32_t m = mb <= me ? (0xFFFFFFFFu >> mb) & (0xFFFFFFFFu << (31 - me)) : (0xFFFFFFFFu >> mb) | (0xFFFFFFFFu << (31 - me));
                r[a] = x & m; if (w & 1) rc(r[a]); break; }
            case 24: r[a] = r[d] | u; break;
            case 32: r[d] = Memory::Read32(ea); break;
            case 33: r[d] = Memory::Read32(ea); r[a] = ea; break;
            case 34: r[d] = Memory::Read8(ea); break;
            case 36: Memory::Write32(ea, r[d]); break;
            case 37: Memory::Write32(ea, r[d]); r[a] = ea; break;
            case 38: Memory::Write8(ea, uint8_t(r[d])); break;
            case 40: r[d] = Memory::Read16(ea); break;
            case 44: Memory::Write16(ea, uint16_t(r[d])); break;
            case 46: for (uint32_t i = d; i < 32; ++i) r[i] = Memory::Read32(ea + 4 * (i - d)); break;
            case 47: for (uint32_t i = d; i < 32; ++i) Memory::Write32(ea + 4 * (i - d), r[i]); break;
            case 48: { const uint32_t v = Memory::Read32(ea); std::memcpy(&c.fpr[d], &v, 4); break; }
            case 52: { uint32_t v; std::memcpy(&v, &c.fpr[d], 4); Memory::Write32(ea, v); break; }
            case 31: switch (w >> 1 & 1023) {
                case 0: cmp(int32_t(r[a]) < int32_t(r[b]), int32_t(r[a]) > int32_t(r[b])); break;
                case 32: cmp(r[a] < r[b], r[a] > r[b]); break;
                case 23: r[d] = Memory::Read32((a ? r[a] : 0) + r[b]); break;
                case 24: r[a] = r[b] & 32 ? 0 : r[d] << (r[b] & 31); break;
                case 28: r[a] = r[d] & r[b]; if (w & 1) rc(r[a]); break;
                case 40: r[d] = r[b] - r[a]; if (w & 1) rc(r[d]); break;
                case 60: r[a] = r[d] & ~r[b]; if (w & 1) rc(r[a]); break;
                case 136: { const uint64_t x = uint64_t(~r[a]) + r[b] + (c.xer >> 29 & 1); r[d] = uint32_t(x); carry(x >> 32); break; }
                case 266: r[d] = r[a] + r[b]; if (w & 1) rc(r[d]); break;
                case 444: r[a] = r[d] | r[b]; if (w & 1) rc(r[a]); break;
                case 339: r[d] = (w >> 16 & 31) == 8 ? c.lr : c.ctr; break;
                case 467: ((w >> 16 & 31) == 8 ? c.lr : c.ctr) = r[d]; break;
                default: std::printf("op 31/%u at %08X\n", w >> 1 & 1023, pc); std::exit(3);
            } break;
            default: std::printf("op %u at %08X\n", op, pc); std::exit(3);
        }
        pc = next;
    }
}
void Original(CpuContext* c, uint32_t fn) { const uint32_t lr = c->lr; c->lr = STOP; Interpret(*c, fn); c->lr = lr; }
void InvokeIndirectCpu(uint32_t fn, CpuContext* c) { Original(c, fn); }

// ---- what the tested source needs of utage_roster.cpp ----
namespace fs = std::filesystem;
fs::path SidePath() { return fs::path("guard_share") / "roster_h.bin"; }
std::vector<fs::path> SideCopies(const fs::path& share) { return {share / "roster_h_before_pair.bin"}; }
int KeptAside() { int n = 0; for (const auto& f : fs::directory_iterator("guard_share")) n += f.path().filename().string().find("_damaged_") != std::string::npos; return n; }
struct Character { std::string key; int base; };
int BASE = 16, OTHER = 5;  // the general, and another one
std::vector<Character> g_chars{{"azai", 16}, {"other", 16}, {"hanbei", 5}, {"third", 29}};
int g_pick[2] = {-1, -1}, g_heldPick[2] = {-1, -1};
bool g_oldFault = false; bool OldFault() { return g_oldFault; }
uint32_t g_frameNo = 1;
constexpr int kBaseCount = 30;
constexpr uint32_t kSavePtr = 0x808F34C0u, kMediatorPtr = 0x808F3498u, kMode = 0x1C8u, kPlayerId = 0x238u, kTwoPlayers = 0x1B8u;
constexpr uint32_t kDtiMission = 1, kDtiMissionQuest = 2;
uint32_t g_dti = 0; uint32_t TopArea() { return 0; } uint32_t ObjectDti(uint32_t) { return g_dti; }
bool PairOn() { return true; }
uint8_t Guest8(uint32_t addr); bool TwoPlayers(uint32_t m) { return Guest8(m + kTwoPlayers) != 0; }
float GuestF32(uint32_t a) { uint32_t v = Memory::Read32(a); float f; std::memcpy(&f, &v, 4); return f; }
#include "pieces.inc"
std::string SideKey(int n) { return g_chars[size_t(n)].key; }
std::vector<Stash> g_stash; bool g_sideUnsaved = false; std::array<bool, 30> g_keepNew{};
void KeepNewMarks() {} void SideAgain() {} bool SideWithSave() { return true; } void WriteSide() {}
#include "utage_roster_guard.inc"
std::vector<uint8_t> g_start[4]; std::vector<uint32_t> g_startBits[4];
void RecordsFor(Stash& s, std::vector<uint8_t>& r, std::vector<uint32_t>& b) {
    if (!Unpack(s.n, r, b)) { r = g_start[size_t(s.n)]; b = g_startBits[size_t(s.n)]; }
    size_t at = 0; for (const Record& k : kRecords) { std::copy_n(s.records.begin() + long(at), 4, r.begin() + long(at)); at += k.size; }
}
void PairMenusLoaded() {}
#include "pieces_swap.inc"
#include "utage_roster_own.inc"

// ---- the proof ----
std::mt19937 rng(20261225);
uint32_t R(uint32_t n) { return uint32_t(rng() % n); }
int g_bad = 0;
void Fail(const char* f, ...) { va_list a; va_start(a, f); std::printf("FAIL: "); std::vprintf(f, a); std::printf("\n"); va_end(a); if (++g_bad > 20) std::exit(1); }
constexpr uint32_t SAVE = 0x80A30000u, MED = 0x80A48000u, SP = 0x80A18000u, BUF = 0x80A20000u, SCRATCH = 0x80A00000u;
constexpr uint32_t FROM = 0x80A00000u - 0x80000000u, LEN = 0x4A000u;  // all the proof writes to
std::vector<uint8_t> Snap() { return {g_mem.begin() + FROM, g_mem.begin() + FROM + LEN}; }
void Back(const std::vector<uint8_t>& s) { std::copy(s.begin(), s.end(), g_mem.begin() + FROM); }
constexpr uint32_t PRIM[4][3] = {{0x8010D978, 0x8010D990, 0x80108A20}, {0x8010D9A8, 0x8010D9C0, 0x80108AEC}, {0x8010DF18, 0x8010DF30, 0x80108C94}, {0x8010DFAC, 0x8010DFC4, 0x80108F9C}};
template <int K> void Copier(CpuContext* c) { Original(c, PRIM[K][2]); }
void (*const COPY[4])(CpuContext*) = {Copier<0>, Copier<1>, Copier<2>, Copier<3>};
constexpr uint32_t FLAG[3] = {0x8010A41C, 0x8010A564, 0x8010A6A4};
void Fill() {
    for (uint32_t i = 0; i < 0x14000; ++i) Memory::Write8(SAVE + i, uint8_t(rng()));
    for (uint32_t i = 0; i < 0x1000; ++i) Memory::Write8(BUF + i, uint8_t(rng()));
    Memory::Write32(kSavePtr, SAVE); Memory::Write32(kMediatorPtr, MED);
    Memory::Write8(MED + kTwoPlayers, 1); Memory::Write32(MED + kMode, 4);
}
// everything but the stack below `sp` and the scratch
bool Same(const std::vector<uint8_t>& x, const std::vector<uint8_t>& y, uint32_t& at) {
    for (uint32_t i = 0; i < LEN; i += 4096) {
        if (std::memcmp(&x[i], &y[i], 4096) == 0) continue;
        for (uint32_t k = i; k < i + 4096; ++k) if (x[k] != y[k] && !(k + FROM + LO < SP && k + FROM + LO >= SP - 0x4000)) { at = k + FROM + LO; return false; }
    }
    return true;
}
void Equality() {
    int n = 0;
    for (int round = 0; round < 3; ++round) for (int pair = 0; pair < 2; ++pair) {
        Fill(); g_own = {}; g_pick[0] = 0; g_pick[1] = -1;
        Memory::Write32(MED + kPlayerId, BASE); Memory::Write32(MED + kPlayerId + 4, BASE);
        if (pair) { for (int i = 0; i < 4; ++i) { g_start[i].assign(RecordBytes(), 0); g_startBits[i].assign(BitCount(), 0); } OwnIn(BASE); if (g_own.base != BASE) Fail("no pair"); }
        auto one = [&](const char* what, uint32_t fn, uint32_t a4, uint32_t a5, uint32_t a6, auto native, bool ret) {
            CpuContext a; for (uint32_t& r : a.gpr) r = rng(); a.gpr[1] = SP; a.gpr[3] = SAVE; a.gpr[4] = a4; a.gpr[5] = a5; a.gpr[6] = a6; a.lr = 0x80123454u; a.cr = rng();
            CpuContext b = a; std::vector<uint8_t> before = Snap();
            Original(&a, fn); std::vector<uint8_t> want = Snap(); Back(before); g_ctx = &b; native(&b);
            uint32_t at = 0;
            if (!Same(want, Snap(), at)) Fail("%s %08X r4 %X r5 %X r6 %X: memory differs at %08X", what, fn, a4, a5, a6, at);
            if (ret && a.gpr[3] != b.gpr[3]) Fail("%s %08X r4 %X r5 %X r6 %X: returns %X, not %X", what, fn, a4, a5, a6, b.gpr[3], a.gpr[3]);
            for (int i = 13; i < 32; ++i) if (a.gpr[i] != b.gpr[i]) Fail("%s: r%d", what, i);
            if (b.gpr[1] != SP || b.lr != 0x80123454u) Fail("%s: stack or lr", what);
            ++n;
        };
        for (uint32_t kind = 0; kind < 4; ++kind) for (uint32_t id = 0; id < 30; ++id) {
            if (pair && id == BASE) continue;
            const uint32_t work = SAVE + kRecords[kind].offset + kWorkingDelta + id * kRecords[kind].size;
            for (int set = 0; set < 2; ++set) for (uint32_t other : {work, BUF}) {
                one("record", PRIM[kind][set], id, other, rng(), [&](CpuContext* c) { OwnRecordCall(c, kind, set != 0, COPY[kind]); }, false);
            }
        }
        for (int op = 0; op < 3; ++op) for (uint32_t group = 0; group < 31; ++group) for (uint32_t data : {0u, SCRATCH}) {
            uint32_t per = 0; for (const FlagRange& f : kFlagRanges) if (f.group == group) per = f.per;
            for (int k = 0; k < 24; ++k) {
                uint32_t bit = k < 4 ? R(4096) : R(per ? per * 30 : 256);
                if (pair && data == 0 && per && bit / per == BASE) continue;
                one("flag", FLAG[op], group, bit, data, [&](CpuContext* c) { OwnFlagCall(c, OwnFlag(op)); }, op == 0);
            }
        }
    }
    std::printf("equality: %d calls compared with the game's instructions, %d differ\n", n, g_bad);
}

std::vector<bool> g_copied[4];  // the bytes of a record the game's copier copies (not the class words of the objects in it)
void Masks() {
    for (uint32_t kind = 0; kind < 4; ++kind) {
        g_copied[kind].assign(kRecords[kind].size, true); size_t left = 0;
        for (uint32_t v = 0; v < 2; ++v) {
            for (uint32_t i = 0; i < 0x400; ++i) { Memory::Write8(BUF + i, 0x11); Memory::Write8(BUF + 0x800 + i, uint8_t(0x22 + v)); }
            CpuContext c; c.gpr[1] = SP; c.gpr[3] = BUF; c.gpr[4] = BUF + 0x800; COPY[kind](&c);
            for (uint32_t i = 0; i < kRecords[kind].size; ++i) if (Memory::Read8(BUF + i) == 0x11) g_copied[kind][i] = false;
            for (uint32_t i = kRecords[kind].size; i < 0x400; ++i) if (Memory::Read8(BUF + i) != 0x11) Fail("copier %u writes past the record", kind);
        }
        std::string at; char t[8]; for (uint32_t i = 0; i < kRecords[kind].size; ++i) if (!g_copied[kind][i] && ++left && (i == 0 || g_copied[kind][i - 1])) { std::snprintf(t, 8, " +%X", i); at += t; }
        std::printf("record %u: %zu bytes not copied by the game, at%s\n", kind, left, at.c_str());
    }
}
struct Model { std::vector<uint8_t> records; std::vector<uint32_t> bits; };
struct Seen { size_t rows = 0, inner = 0; std::array<bool, std::size(kRecordRows)> row{}; };
Seen g_seen;
// A request the way the game makes it: the instruction in front of the return address calls the function that is asked.
constexpr uint32_t RECORD_FN[4][2] = {{0x8010D978u, 0x8010D990u}, {0x8010D9A8u, 0x8010D9C0u}, {0x8010DF18u, 0x8010DF30u}, {0x8010DFACu, 0x8010DFC4u}};
constexpr uint32_t FLAG_FN[3] = {0x8010A41Cu, 0x8010A564u, 0x8010A6A4u};
struct Called {
    uint32_t at, was;
    Called(const CpuContext& c, uint32_t fn) : at(c.lr - 4u), was(Guest32(at)) { Memory::Write32(at, 0x48000001u | ((fn - at) & 0x03FFFFFCu)); }
    ~Called() { Memory::Write32(at, was); }
};
void RecordAsked(CpuContext& c, uint32_t kind, bool set) { const Called call(c, RECORD_FN[kind][set]); OwnRecordCall(&c, kind, set, COPY[kind]); }
void FlagAsked(CpuContext& c, int op) { const Called call(c, FLAG_FN[op]); OwnFlagCall(&c, OwnFlag(op)); }
// Puts a request of row `row` for player `slot` into the registers, through `depth` functions the number only goes through.
void Ask(CpuContext& c, const RecordRow& row, uint32_t slot, int depth) {
    for (uint32_t& r : c.gpr) r = rng() | 0x40000000u;
    uint32_t top = SP, reg[32]; for (int i = 0; i < 32; ++i) reg[i] = c.gpr[i];
    if (row.who == kReg) reg[row.reg] = slot;
    if (row.who == kField) {
        const uint32_t obj = SCRATCH + 0x8000u; reg[row.reg] = obj;
        const bool first = R(2) != 0;
        Memory::Write32(obj + uint32_t(row.offset), row.other == row.offset || first ? slot : 0u);
        if (row.other != row.offset) Memory::Write32(obj + uint32_t(row.other), first ? 0u : slot);
    }
    uint32_t place = row.place;
    for (int i = 0; i < 32; ++i) c.gpr[i] = reg[i];
    for (int k = 0; k < depth; ++k) {
        const RecordInner& in = kRecordInner[R(uint32_t(std::size(kRecordInner)))];
        const RecordFrame* f = OwnFind(kRecordFrames, in.function, [](const RecordFrame& x) { return x.function; });
        if (f == nullptr) { Fail("no frame of %08X", in.function); return; }
        // the function's prologue: a new frame, the return address, its registers; then it uses them for itself
        const uint32_t sp = top - f->size; Memory::Write32(sp, top); Memory::Write32(top + 4u, place + 4u);
        for (uint32_t i = f->first; i < 32; ++i) { Memory::Write32(sp + f->at + 4u * (i - f->first), c.gpr[i]); c.gpr[i] = rng(); }
        if (row.reg < f->first && (row.who == kReg || row.who == kField) && row.reg < 14) c.gpr[row.reg] = reg[row.reg];
        top = sp; place = in.place; ++g_seen.inner;
    }
    c.gpr[1] = top; c.lr = place + 4u; c.gpr[3] = SAVE;
    g_seen.row[size_t(&row - kRecordRows)] = true;
}
void Pair(int base, int one, int two, int ops) {
    Fill(); g_own = {}; g_ownFaults = {}; g_side.clear(); g_pick[0] = one; g_pick[1] = two; g_dti = 0;
    g_guardProgress = false; g_guardGood.clear(); g_guardGeneral.clear(); g_guardFaults = 0;  // (records here go up and down)
    Memory::Write32(MED + kPlayerId, uint32_t(base)); Memory::Write32(MED + kPlayerId + 4, uint32_t(base));
    for (int i = 0; i < 4; ++i) { g_start[i].clear(); for (size_t k = 0; k < RecordBytes(); ++k) g_start[i].push_back(uint8_t(rng())); g_startBits[i].clear(); for (size_t k = 0; k < BitCount(); ++k) g_startBits[i].push_back(R(2)); }
    const std::vector<uint8_t> before = g_mem;
    Model m[3]; ReadPlace(SAVE, base, m[2].records, m[2].bits, SAVE + kFlagWords);
    std::vector<uint8_t> work[4]; int holder[4];
    for (int s = 0; s < 2; ++s) {
        if (g_pick[s] < 0) { m[s] = m[2]; continue; }
        m[s] = {g_start[g_pick[s]], g_startBits[g_pick[s]]};
        size_t at = 0; for (const Record& k : kRecords) { std::copy_n(m[2].records.begin() + long(at), 4, m[s].records.begin() + long(at)); at += k.size; }
    }
    for (int s = 0; s < 3; ++s) GuardStamp(m[s].records, GuardKey(s < 2 ? g_pick[s] : -1, base));
    OwnFrame(); RecordsIn();
    if (g_own.base != base) { Fail("no pair %d", base); return; }
    const int general = one < 0 ? 0 : two < 0 ? 1 : 2;
    for (int& h : holder) h = general;
    uint32_t dropped = 0; int asked = 0, wrote = 0;
    for (int i = 0; i < ops; ++i) {
        const RecordRow& row = kRecordRows[i < int(std::size(kRecordRows)) ? size_t(i) : R(uint32_t(std::size(kRecordRows)))];
        uint32_t slot = row.who == kRun ? 0u : row.who == kSlot ? row.reg : R(12) == 0 ? 2u + R(3) - (R(2) ? 3u : 0u) : R(2);
        if (row.who == kReg || row.who == kField) { if (slot > 1u && slot < 0xFFFFFFF0u) slot = R(2) ? 0xFFFFFFFFu : 2u; }
        CpuContext c; const bool volatileReg = (row.who == kReg || row.who == kField) && row.reg < 14;
        Ask(c, row, slot, volatileReg ? 0 : int(R(4))); g_ctx = &c;
        int who = row.who == kBase || row.who == kPick || row.who == kOpen ? general : slot > 1u ? general : int(slot);
        const bool noWrite = row.who == kOpen || ((row.who == kReg || row.who == kField) && slot > 1u);
        const uint32_t sp = c.gpr[1], lr = c.lr, kind = R(4);
        ++asked;
        if (R(3) == 0) {  // a flag
            const FlagRange& f = kFlagRanges[R(uint32_t(std::size(kFlagRanges)))]; size_t at = 0; for (const FlagRange& x : kFlagRanges) { if (&x == &f) break; at += x.per; }
            const uint32_t k = R(f.per); const int op = int(R(3));
            c.gpr[4] = f.group; c.gpr[5] = uint32_t(base) * f.per + k; c.gpr[6] = 0;
            FlagAsked(c, op);
            if (op == 0) { if (c.gpr[3] != (m[who].bits[at + k] ? 1u : 0u)) Fail("flag read by %08X", row.place); }
            else if (noWrite) ++dropped;
            else { m[who].bits[at + k] = op == 1; ++wrote; }
        } else {
            const uint32_t size = kRecords[kind].size, w = SAVE + kRecords[kind].offset + kWorkingDelta + uint32_t(base) * size;
            size_t at = 0; for (uint32_t k = 0; k < kind; ++k) at += kRecords[k].size;
            c.gpr[4] = uint32_t(base);
            const bool working = R(3) != 0;
            const int op = int(R(3));  // 0 read, 1 read + change + write, 2 write without having asked
            const uint32_t other = working ? w : BUF;
            const CpuContext again = c;
            if (op != 2) {
                c.gpr[5] = other; RecordAsked(c, kind, false);
                for (uint32_t k = 4; k < size; ++k) if (g_copied[kind][k] && Memory::Read8(other + k) != m[who].records[at + k]) { Fail("record %u read by %08X (who %d) at +%X", kind, row.place, who, k); break; }
                if (working) holder[kind] = who;
            }
            if (op != 0) {
                if (op == 2 && !working) for (uint32_t k = 4; k < size; ++k) Memory::Write8(BUF + k, uint8_t(rng()));
                if (op == 1) for (int k = 0; k < 6; ++k) Memory::Write8(other + 4 + R(size - 4), uint8_t(rng()));
                std::vector<uint8_t> now; for (uint32_t k = 0; k < size; ++k) now.push_back(Memory::Read8(other + k));
                c = again; c.gpr[5] = other; RecordAsked(c, kind, true);
                if (noWrite || (working && holder[kind] != who)) ++dropped;
                else { std::vector<uint8_t> got = g_own.of[who < 2 ? who : 0].records; for (uint32_t k = 0; k < size; ++k) if (g_copied[kind][k]) m[who].records[at + k] = now[k]; ++wrote;
                       if (who < 2) for (uint32_t k = 4; k < size; ++k) if (g_copied[kind][k] && got[at + k] != now[k]) { Fail("write of %u by %08X lost at +%X", kind, row.place, k); break; } }
            }
        }
        if (c.gpr[1] != sp || c.lr != lr) Fail("stack or lr after %08X", row.place);
        for (int s = 0; s < 2; ++s) { size_t at = 0; for (const Record& k : kRecords) { if (std::memcmp(&g_own.of[s].records[at + 4], &m[s].records[at + 4], k.size - 4)) { Fail("player %d's record changed by %08X (who %d)", s, row.place, who); return; } at += k.size; }
                                      if (g_own.of[s].bits != m[s].bits) { Fail("player %d's flags changed by %08X", s, row.place); return; } }
        if (i % 500 == 499) { const uint32_t d = g_ownFaults.dropped; OwnGuard("the proof"); if (g_ownFaults.dropped != d) { Fail("the general's place moved: %s", g_log.back().c_str()); return; } }
        if (i % 1000 == 999) {  // a save of the game
            CpuContext s; s.gpr[1] = SP; s.gpr[3] = SAVE; s.gpr[4] = SAVE + 0x9594u; g_ctx = &s;
            for (uint32_t k = 0x24; k < 0x24 + 0x9570u; ++k) Memory::Write8(SAVE + kWorkingDelta + k, Memory::Read8(SAVE + k));
            OwnAtSave(SAVE); for (int& h : holder) h = general;
            for (uint32_t k = 0x24; k < 0x9594u; ++k) {  // what is written: the save as it was, but for the general's own place
                const uint32_t x = SAVE + kWorkingDelta + k - LO; bool his = false;
                for (const Record& e : kRecords) his = his || (k >= e.offset + uint32_t(base) * e.size && k < e.offset + uint32_t(base + 1) * e.size);
                if (his || (k >= kFlagWords && k < kFlagWords + 4 * 160)) continue;
                if (g_mem[x] != before[SAVE + k - LO]) { Fail("a save has something else at +%X", k); return; }
            }
            std::vector<uint8_t> rec; std::vector<uint32_t> bits; ReadPlace(SAVE + kWorkingDelta, base, rec, bits, SAVE + kWorkingDelta + kFlagWords);
            if (rec != m[general].records || bits != m[general].bits) Fail("a save has another record for the general");
        }
    }
    if (g_ownFaults.dropped != dropped) Fail("%u writes dropped, %u expected", g_ownFaults.dropped, dropped);
    if (g_guardFaults != 0) Fail("the last guard: %s", g_log.back().c_str());
    if (g_ownFaults.unknown != 0) Fail("%u other faults", g_ownFaults.unknown);
    g_pick[0] = g_pick[1] = -1; OwnFrame();
    if (g_own.base >= 0) Fail("still a pair");
    // the save now: the general's place = what his player did, every other byte as at the start
    std::vector<uint8_t> rec; std::vector<uint32_t> bits; ReadPlace(SAVE, base, rec, bits, SAVE + kFlagWords);
    if (rec != m[general].records || bits != m[general].bits) Fail("the general's place at the end");
    WritePlace(SAVE, base, std::vector<uint8_t>(rec), bits, SAVE + kFlagWords);
    std::vector<uint8_t> now = g_mem; g_mem = before; std::vector<uint8_t> r0; std::vector<uint32_t> b0; ReadPlace(SAVE, base, r0, b0, SAVE + kFlagWords);
    g_mem = now; WritePlace(SAVE, base, r0, b0, SAVE + kFlagWords);
    for (uint32_t k = 0; k < 0x9594u; ++k) if (g_mem[SAVE + k - LO] != before[SAVE + k - LO]) { Fail("the save changed at +%X", k); break; }
    for (int s = 0; s < 2; ++s) {
        const int n = s == 0 ? one : two; if (n < 0) continue;
        std::vector<uint8_t> want = m[s].records; for (uint32_t b : m[s].bits) want.push_back(uint8_t(b));
        if (g_side[SideKey(n)] != want) Fail("side file entry of %s", SideKey(n).c_str());
    }
    std::printf("pair on %d (%d, %d): %d requests, %d writes, %u dropped as they must be\n", base, one, two, asked, wrote, dropped);
}
// The number a co-op session compares: any difference in what a pair keeps outside guest memory changes it, nothing else does.
void Print() {
    Fill(); g_own = {};
    if (OwnPrint() != 0) Fail("a print without a pair");
    for (int i = 0; i < 4; ++i) { g_start[i].resize(RecordBytes()); for (uint8_t& b : g_start[i]) b = uint8_t(rng()); g_startBits[i].assign(BitCount(), 0); }
    g_pick[0] = 0; g_pick[1] = -1; Memory::Write32(MED + kPlayerId, BASE); Memory::Write32(MED + kPlayerId + 4, BASE);
    OwnIn(BASE);
    const uint64_t p = OwnPrint(); size_t n = 0;
    if (p == 0) Fail("no print of a pair");
    auto differs = [&](const char* what, auto change, auto back) { ++n; change(); if (OwnPrint() == p) Fail("%s is not in the print", what); back(); if (OwnPrint() != p) Fail("%s: the print doesn't come back", what); };
    for (Stash* s : {&g_own.of[0], &g_own.of[1], &g_own.still}) {
        for (uint8_t& b : s->records) for (int bit = 0; bit < 8; ++bit) differs("a record", [&] { b ^= uint8_t(1 << bit); }, [&] { b ^= uint8_t(1 << bit); });
        for (uint32_t& b : s->bits) differs("a flag", [&] { b ^= 1u; }, [&] { b ^= 1u; });
        const int was = s->n; differs("a character", [&] { s->n = was == 1 ? -1 : 1; }, [&] { s->n = was; });
    }
    for (int& w : g_own.working) { const int was = w; differs("whose the working copy is", [&] { w = was == 0 ? 1 : 0; }, [&] { w = was; }); }
    differs("the pick", [] { g_pick[1] = 1; }, [] { g_pick[1] = -1; });
    differs("the two the other way round", [] { std::swap(g_own.of[0], g_own.of[1]); }, [] { std::swap(g_own.of[0], g_own.of[1]); });
    // the same characters under other numbers of the list, and all of guest memory changed: the same
    std::swap(g_chars[0], g_chars[1]); g_pick[0] = 1; for (Stash* s : {&g_own.of[0], &g_own.of[1], &g_own.still}) if (s->n == 0) s->n = 1;
    if (OwnPrint() != p) Fail("the place in the list is in the print");
    Fill(); if (OwnPrint() != p) Fail("guest memory is in the print");
    std::swap(g_chars[0], g_chars[1]); g_own = {}; g_pick[0] = g_pick[1] = -1;
    std::printf("co-op print: %zu single differences, each seen\n", n);
}
// The last guard. One general, one extra character on him; what each keeper has before and after.
void LastGuard() {
    const uint32_t PL = kRecords[0].offset + BASE * 0x60;
    const auto entry = [] { return g_side[g_chars[0].key]; };
    const auto word = [](std::vector<uint8_t>& r, size_t at, uint32_t v) { for (int i = 0; i < 4; ++i) r[at + size_t(i)] = uint8_t(v >> (24 - 8 * i)); };
    const auto place = [](uint32_t object) { std::vector<uint8_t> r; std::vector<uint32_t> b; ReadPlace(object, BASE, r, b, object + kFlagWords); GuardClear(r); return r; };
    const auto start = [&](int one, int two, bool both, uint32_t mark) {
        Fill(); g_own = {}; g_ownFaults = {}; g_stash.clear(); g_side.clear(); g_dti = 0; g_oldFault = false;
        g_guardProgress = true; g_guardGood.clear(); g_guardGeneral.clear(); g_guardFaults = 0; g_heldPick[0] = g_heldPick[1] = -1;
        for (int k = 0; k < 2; ++k) Memory::Write32(MED + kPlayerId + 4 * k, BASE);
        Memory::Write8(MED + kTwoPlayers, both ? 1 : 0); g_pick[0] = one; g_pick[1] = two;
        std::vector<uint8_t> r; std::vector<uint32_t> b; ReadPlace(SAVE, BASE, r, b, SAVE + kFlagWords);
        GuardClear(r); word(r, 4, 40); word(r, 8, 180500); WritePlace(SAVE, BASE, r, b, SAVE + kFlagWords);  // the general
        for (uint8_t& x : r) x = uint8_t(rng());
        GuardClear(r); word(r, 4, 5); word(r, 8, 6100);  // the extra character, from an app without marks, or with somebody's
        if (mark == 1) GuardStamp(r, GuardKey(0, BASE)); if (mark == 2) GuardStamp(r, GuardKey(2, OTHER));
        for (uint32_t x : b) r.push_back(uint8_t(x)); g_side[g_chars[0].key] = r;
    };
    // the player in slot `slot` gets this level and experience: the game reads the record, changes it, writes it back
    const auto earn = [&](uint32_t slot, uint32_t level, uint32_t exp) {
        for (const RecordRow& r : kRecordRows) if (r.who == kSlot && r.reg == slot) {
            CpuContext c; Ask(c, r, slot, 0); c.gpr[4] = BASE; c.gpr[5] = BUF; g_ctx = &c; const CpuContext again = c;
            RecordAsked(c, 0, false); Memory::Write32(BUF + 4, level); Memory::Write32(BUF + 8, exp); c = again; RecordAsked(c, 0, true); return; }
        Fail("no row for the slot");
    };
    const auto save = [] { for (uint32_t k = 0x24; k < 0x24 + 0x9570u; ++k) Memory::Write8(SAVE + kWorkingDelta + k, Memory::Read8(SAVE + k)); if (g_own.base >= 0) OwnAtSave(SAVE); else StashAtSave(SAVE); };
    const auto level = [](const std::vector<uint8_t>& r) { return uint32_t(r[6]) << 8 | r[7]; };
    const auto exp = [](const std::vector<uint8_t>& r) { return uint32_t(r[8]) << 24 | uint32_t(r[9]) << 16 | uint32_t(r[10]) << 8 | r[11]; };
    const auto expect = [&](const char* what, bool ok, uint32_t faults) { if (!ok) Fail("last guard, %s", what); if (g_guardFaults != faults) Fail("last guard, %s: %u faults, %u expected", what, g_guardFaults, faults);
        std::printf("last guard, %s: %s", what, faults ? g_log.back().c_str() : "nothing to say\n"); };
    (void)PL;
    for (uint32_t mark : {0u, 1u}) {  // alone: an old record without a mark, and one with his
        start(0, -1, false, mark); const auto general = place(SAVE); RecordsIn(); earn(0, 6, 7000); save();
        bool ok = level(entry()) == 6 && exp(entry()) == 7000 && place(SAVE + kWorkingDelta) == general && level(place(SAVE)) == 6;
        earn(0, 6, 7100); g_pick[0] = -1; SwapOutAll("the end");
        ok = ok && exp(entry()) == 7100 && place(SAVE) == general && place(SAVE + kWorkingDelta) == general;
        expect(mark ? "alone" : "alone, a record from an older app", ok, 0);
        g_pick[0] = 0; RecordsIn(); save(); expect("alone, once more", exp(entry()) == 7100 && place(SAVE + kWorkingDelta) == general, 0); SwapOutAll("the end");
    }
    {   // the pair, both earn
        start(-1, 0, true, 1); auto general = place(SAVE); RecordsIn(); earn(0, 41, 181000); earn(1, 6, 7000); save();
        expect("a pair", g_own.base == BASE && level(entry()) == 6 && level(place(SAVE + kWorkingDelta)) == 41, 0);
        // player 2 leaves: the general plays on alone
        Memory::Write8(MED + kTwoPlayers, 0); OwnFrame(); RecordsIn(); general = place(SAVE); const auto his = entry();
        expect("player 2 leaves", g_own.base < 0 && g_stash.empty() && level(general) == 41 && level(his) == 6, 0);
        earn(0, 42, 190000); save(); expect("the general alone after it", entry() == his && level(place(SAVE + kWorkingDelta)) == 42, 0);
    }
    {   // the same with the fault of 2026-12-25 put back: his records come into the general's place, and the general earns with them
        start(-1, 0, true, 1); RecordsIn(); earn(0, 41, 181000); earn(1, 6, 7000); save(); const auto his = entry();
        g_oldFault = true; Memory::Write8(MED + kTwoPlayers, 0); OwnFrame(); const auto general = place(SAVE); RecordsIn();
        const bool wrong = g_stash.size() == 1 && level(place(SAVE)) == 6;  // (the fault is there)
        earn(0, 9, 30000); save();
        expect("the fault put back, a save", wrong && entry() == his && place(SAVE + kWorkingDelta) == general, 1);
        SwapOutAll("the end"); expect("the fault put back, the end", entry() == his && place(SAVE) == general, 2);
    }
    {   start(0, -1, false, 1); const auto general = place(SAVE); RecordsIn(); const auto his = entry(); earn(0, 5, 6000); save();
        expect("experience falls", entry() == his && place(SAVE + kWorkingDelta) == general, 1); }
    {   start(0, -1, false, 1); const auto general = place(SAVE); RecordsIn(); earn(0, 99, 16417); save(); earn(0, 11, 20667); save();
        expect("a level without its experience, put right by the result page", level(entry()) == 11 && place(SAVE + kWorkingDelta) == general, 0); }
    // Another's mark in his entry: before 2026-12-25 every save of his was refused from then on. Without a copy, with one that has his own
    // (experience 6000), and with one that has another's as well; alone and as one of a pair.
    for (int copy : {0, 1, 2}) for (int two : {0, 1}) {
        fs::remove_all("guard_share"); fs::create_directories("guard_share");
        start(two ? -1 : 0, two ? 0 : -1, two != 0, 2); const auto general = place(SAVE); const auto bad = entry();
        if (copy) { auto older = bad; word(older, 8, 6000); GuardStamp(older, copy == 1 ? GuardKey(0, BASE) : GuardKey(2, OTHER));
                    const auto d = RosterSide::Whole({{g_chars[0].key, older}}); std::ofstream(SideCopies("guard_share")[0], std::ios::binary).write(reinterpret_cast<const char*>(d.data()), long(d.size())); }
        RecordsIn(); save(); const uint32_t from = exp(entry()); const int kept = KeptAside();
        earn(two, 6, 7000); save(); bool ok = kept == 1 && from == (copy == 1 ? 6000u : 6100u) && level(entry()) == 6 && exp(entry()) == 7000 && GuardMarkOf(entry()) == GuardMark(GuardKey(0, BASE));
        if (two) OwnOut("the end"); else SwapOutAll("the end");
        g_guardGood.clear(); RecordsIn(); earn(two, 7, 8000); save(); if (two) OwnOut("the end"); else SwapOutAll("the end");  // and after a new start
        ok = ok && exp(entry()) == 8000 && KeptAside() == 1 && place(SAVE + kWorkingDelta) == general;
        expect(copy == 1 ? "another's record in his entry, a copy has his own" : copy ? "another's record in his entry and in the copy" : "another's record in his entry, no copy", ok, 1);
    }
    for (int two : {0, 1}) {  // the counter-test: the mark as the app before left it in the place
        start(two ? -1 : 0, two ? 0 : -1, two != 0, 1); RecordsIn(); const auto his = entry();
        if (two) GuardStamp(g_own.of[1].records, GuardKey(2, OTHER));
        else { std::vector<uint8_t> r; std::vector<uint32_t> b; ReadPlace(SAVE, BASE, r, b, SAVE + kFlagWords); GuardStamp(r, GuardKey(2, OTHER)); WritePlace(SAVE, BASE, r, b, SAVE + kFlagWords); }
        save(); const bool refused = entry() == his && g_guardFaults == 1; earn(two, 6, 7000); save();
        std::printf("last guard, without the repair (%s): the first save is %s, after he earned something %s\n", two ? "a pair" : "alone", refused ? "refused" : "NOT refused", exp(entry()) == 7000 ? "it goes through" : "it is still refused");
        if (!refused) Fail("the counter-test of the mark"); }
    {   // Unlock All while a pair plays: the general has what was opened, the extra character as well, no fault; anything else is put back
        start(0, -1, true, 1); RecordsIn(); OwnOpened(false); const size_t bit = BitCount() / 2; const uint32_t was = g_own.still.bits[bit], hisWas = g_own.of[0].bits[bit];
        g_own.still.bits[bit] = 0; g_own.of[0].bits[bit] = 0; WritePlace(SAVE, BASE, g_own.still.records, g_own.still.bits, SAVE + kFlagWords);
        auto open = g_own.still.bits; open[bit] = 1; WritePlace(SAVE, BASE, g_own.still.records, open, SAVE + kFlagWords); OwnOpened(true);
        const uint32_t faults = g_ownFaults.dropped + g_ownFaults.unknown; OwnGuard("the proof");
        expect("Unlock All with a pair", g_own.still.bits[bit] == 1 && g_own.of[0].bits[bit] == 1 && g_ownFaults.dropped + g_ownFaults.unknown == faults && faults == 0, 0); (void)was; (void)hisWas; }
    {   start(0, -1, true, 1); const auto general = place(SAVE); RecordsIn(); const auto his = entry(); std::swap(g_own.of[0].records, g_own.of[1].records); save();
        expect("a pair's records changed over", entry() == his && place(SAVE + kWorkingDelta) == general, 1); }
    g_own = {}; g_stash.clear(); g_pick[0] = g_pick[1] = -1; Memory::Write8(MED + kTwoPlayers, 1); g_guardProgress = false;
}
// proof <main.dol> [operations] [key] [number]: exit code 1 when anything is wrong, one line per failure
int main(int argc, char** argv) {
    if (argc < 2) return 2;
    if (argc > 4) { BASE = std::atoi(argv[4]); OTHER = BASE == 5 ? 16 : 5; g_chars = {{argv[3], BASE}, {"other", BASE}, {"another", OTHER}, {"third", BASE == 29 ? 28 : 29}}; }
    std::ifstream in(argv[1], std::ios::binary); std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), {});
    auto w = [&](size_t at) { return uint32_t(d[at]) << 24 | uint32_t(d[at + 1]) << 16 | uint32_t(d[at + 2]) << 8 | d[at + 3]; };
    for (int i = 0; i < 18; ++i) { const uint32_t off = w(size_t(4 * i)), to = w(size_t(0x48 + 4 * i)), n = w(size_t(0x90 + 4 * i)); if (n) std::copy_n(d.begin() + off, n, g_mem.begin() + (to - LO)); }
    Equality(); Masks(); Print();
    const int ops = argc > 2 ? std::atoi(argv[2]) : 20000;
    Pair(BASE, 0, -1, ops); Pair(BASE, -1, 0, ops); Pair(BASE, 0, 1, ops); Pair(OTHER, 2, -1, ops); Pair(g_chars[3].base, -1, 3, ops);
    LastGuard();
    size_t rows = 0; for (bool x : g_seen.row) rows += x;
    std::printf("rows asked from: %zu of %zu, through %zu inner calls\n", rows, std::size(kRecordRows), g_seen.inner);
    // unknown places and a wrong slot must write nothing
    Fill(); g_own = {}; g_ownFaults = {}; g_pick[0] = 0; g_pick[1] = -1; Memory::Write32(MED + kPlayerId, BASE); Memory::Write32(MED + kPlayerId + 4, BASE); RecordsIn();
    auto calm = [&](const char* what, auto f, uint32_t drops) { const OwnRecords o = g_own; const std::vector<uint8_t> m = Snap(); const uint32_t was = g_ownFaults.dropped; f(); uint32_t at = 0;
        if (!Same(m, Snap(), at) || o.of[0].records != g_own.of[0].records || o.of[1].records != g_own.of[1].records || o.of[0].bits != g_own.of[0].bits || o.of[1].bits != g_own.of[1].bits) Fail("%s wrote", what);
        if (g_ownFaults.dropped - was != drops) Fail("%s: %u drops", what, g_ownFaults.dropped - was); };
    calm("an unknown place", [&] { CpuContext c; c.gpr[1] = SP; c.lr = 0x80200004u; c.gpr[3] = SAVE; c.gpr[4] = BASE; c.gpr[5] = BUF; g_ctx = &c; RecordAsked(c, 0, true); c.gpr[4] = 0; c.gpr[5] = BASE * 7 + 3; c.gpr[6] = 0; FlagAsked(c, 1); }, 2);
    calm("another general's slot", [&] { Memory::Write32(MED + kPlayerId + 4, OTHER); for (const RecordRow& r : kRecordRows) if (r.who == kSlot && r.reg == 1) { CpuContext c; Ask(c, r, 1, 0); c.gpr[4] = BASE; c.gpr[5] = BUF; g_ctx = &c; RecordAsked(c, 1, true); break; } Memory::Write32(MED + kPlayerId + 4, BASE); }, 1);
    // an old return address (left over from another call) must be noticed: every row, asked with the call that really stands there
    { size_t old = 0, right = 0; for (const RecordRow& r : kRecordRows) { const uint32_t call = Guest32(r.place); const bool direct = (call & 0xFC000003u) == 0x48000001u;
          const uint32_t to = r.place + uint32_t(int32_t(call << 6) >> 6) - 1u; for (int k = 0; k < 11; ++k) { const uint32_t fn = k < 8 ? RECORD_FN[k / 2][k % 2] : FLAG_FN[k - 8];
          const bool tail = std::find(std::begin(kRecordTails), std::end(kRecordTails), to) != std::end(kRecordTails), want = direct && to != fn && !tail;
          if (OwnOldAddress(r.place, fn) != want) Fail("old address at %08X for %08X", r.place, fn); ++(want ? old : right); } }
      std::printf("return address: %zu old ones noticed, %zu let through\n", old, right); }
    calm("an old address", [&] { for (const RecordRow& r : kRecordRows) if (r.who != kOpen && Guest32(r.place) == (0x48000001u | ((0x8010D978u - r.place) & 0x03FFFFFCu))) { CpuContext c; Ask(c, r, 0, 0); c.gpr[4] = BASE; c.gpr[5] = BUF; g_ctx = &c; OwnRecordCall(&c, 0, true, COPY[0]); break; } }, 1);
    { Memory::Write8(SAVE + kRecords[0].offset + BASE * 0x60 + 9, uint8_t(Memory::Read8(SAVE + kRecords[0].offset + BASE * 0x60 + 9) ^ 0xFF)); const auto want = g_own.still.records; OwnGuard("the proof"); std::vector<uint8_t> r; std::vector<uint32_t> b; ReadPlace(SAVE, BASE, r, b, SAVE + kFlagWords); if (r != want || g_ownFaults.dropped != 5) Fail("the guard"); std::printf("guard: %s", g_log.back().c_str()); }
    std::printf(g_bad ? "%d FAILED\n" : "all as expected\n", g_bad); return g_bad != 0;
}
