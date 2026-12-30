// Proof of utage_roster_item.inc (an extra character's own item) without the game: the whole of utage_roster.cpp, as it is, on the
// emulated memory of bounds.cpp, against main.dol's own code (interpret.inc).
//   ./item <main.dol> [key] [number] [moveset.toml with [item]] [rounds]    exit code 1 when anything is wrong, one line per failure
// 1. Nobody has an item of his own here, or it is a co-op session (with a 1.0.9 or without): the six natives leave the same memory, dead stack and
//    condition register included, and the same registers as the game's six. (The two devices of a session compare all of that.)
// 2. He owns it or not, wears it or not, alone, beside his general in both orders, two of one number: each sees, buys and wears his own,
//    and nothing of the general's or of the save's stock changes.
// 3. The fighter's status bit: for whom, for every number, slot and choice of players.
// 4. The second set of values of a moveset: only values differ, and a saved state's lists begin as they did.
#define main bounds_main
#include "bounds.cpp"
#undef main
#include "interpret.inc"

// ---- the game's functions: main.dol's code, with the natives that are in the program ----
bool g_new = false;  // the six too; without them it is the 1.0.9
int g_bad = 0; uint64_t g_checks = 0;
bool g_sheet = true, g_worn[2] = {}; uint32_t g_refs = 0;
void Bad(const char* f, ...) { char b[1024]; va_list a; va_start(a, f); std::vsnprintf(b, sizeof b, f, a); va_end(a); if (++g_bad <= 40) std::printf("FAIL: %s\n", b); }
bool Instead(CpuContext& c, uint32_t pc) {
    static const std::map<uint32_t, void (*)(CpuContext*)> s_old = {
        {0x8010D978u, &UtageRosterGetPlayer_HLE}, {0x8010D990u, &UtageRosterSetPlayer_HLE}, {0x8010D9A8u, &UtageRosterGetEquipment_HLE}, {0x8010D9C0u, &UtageRosterSetEquipment_HLE},
        {0x8010DF18u, &UtageRosterGetTenka_HLE}, {0x8010DF30u, &UtageRosterSetTenka_HLE}, {0x8010DFACu, &UtageRosterGetVersus_HLE}, {0x8010DFC4u, &UtageRosterSetVersus_HLE},
        {0x8010A41Cu, &UtageRosterFlagGet_HLE}, {0x8010A564u, &UtageRosterFlagSet_HLE}, {0x8010A6A4u, &UtageRosterFlagClear_HLE}};
    static const std::map<uint32_t, void (*)(CpuContext*)> s_new = {
        {0x800D99E0u, &UtageRosterItemCount_HLE}, {0x800D9A4Cu, &UtageRosterItemLeft_HLE}, {0x800D9CA8u, &UtageRosterItemWear_HLE},
        {0x800D9AF8u, &UtageRosterItemAdd_HLE}, {0x800CA93Cu, &UtageRosterItemPicture_HLE}, {0x8012ED80u, &UtageRosterItemStatus_HLE}};
    if (const auto it = s_old.find(pc); it != s_old.end()) { it->second(&c); return true; }
    if (const auto it = s_new.find(pc); g_new && it != s_new.end()) { it->second(&c); return true; }
    if (pc == 0x80823548u) {  // sprintf: everything it could see goes on the stack, as its own prologue does with the arguments
        for (uint32_t r = 0; r < 32; ++r) Memory::Write32(c.gpr[1] - 0x100u + 4u * r, c.gpr[r]);
        Memory::Write32(c.gpr[1] - 0x80u, c.cr); Memory::Write32(c.gpr[1] - 0x7Cu, c.lr);
        const std::string format = GuestCString(c.gpr[4], 255); char b[256]; const int n = std::snprintf(b, sizeof b, format.c_str(), c.gpr[5]);
        for (int i = 0; i <= n; ++i) Memory::Write8(c.gpr[3] + uint32_t(i), uint8_t(b[i]));
        for (uint32_t r = 3; r < 13; ++r) c.gpr[r] = 0xC0DE0000u + r;
        c.gpr[0] = 0xC0DE0000u; c.gpr[3] = uint32_t(n); c.cr ^= 0x50000005u;
        return true;
    }
    if (pc == kFindLoaded) { const std::string name = GuestCString(c.gpr[5], 255); c.gpr[3] = g_sheet && c.gpr[4] == kDtiTexture && name == "roster\\one\\item" ? (++g_refs, 0x90800000u) : 0u; return true; }
    if (pc == kReleaseLoaded) { if (c.gpr[3] == 0x90800000u) --g_refs; return true; }
    if (pc == 0x800DAC08u) { c.gpr[3] = c.gpr[4] < 2u && c.gpr[5] == 0x99u + uint32_t(g_general) && g_worn[c.gpr[4]] ? 1u : 0u; return true; }
    return false;
}
void Game(CpuContext* c, uint32_t address) { if (!Instead(*c, address)) Interpret(*c, address, c->lr); }
uint32_t g_address[256]; int g_addresses = 0;
template <int I> void Thunk(CpuContext* c) { Game(c, g_address[I]); }
template <int... I> constexpr auto Thunks(std::integer_sequence<int, I...>) { return std::array<void (*)(CpuContext*), sizeof...(I)>{&Thunk<I>...}; }
void (*FunctionAt(uint32_t address))(CpuContext*) {
    static constexpr auto s_all = Thunks(std::make_integer_sequence<int, 256>{});
    for (int i = 0; i < g_addresses; ++i) if (g_address[i] == address) return s_all[size_t(i)];
    if (g_addresses == 256) { std::printf("too many functions\n"); std::exit(3); }
    g_address[g_addresses] = address; return s_all[size_t(g_addresses++)];
}

// ---- one call, twice ----
std::mt19937 g_rng(20261225);
uint32_t Some(uint32_t n) { return uint32_t(g_rng() % n); }
constexpr uint32_t kManager = 0x90700000u, kPage = 0x90710000u, kActor = 0x90720000u, kNames = 0x90730000u, kOwnRecord = 0x3Cu;
uint32_t Item() { return 0x99u + uint32_t(g_general); }
uint32_t StockAt(uint32_t item) { return kSaveAt + 0x28u + 0x44u + 2u * item; }
struct Site { uint32_t lr, reg, offset; };  // a call of the game, and where its row of the table finds the player
struct Call6 { uint32_t fn; Site site; std::array<uint32_t, 6> arg; };
struct State { const Scene* scene; int page; uint32_t slot; std::vector<int> stock; bool owned[2], worn[2][14]; bool item; };
std::vector<uint8_t> g_records[2];  // the records of the two extra characters as they come in
void Build(const State& s) {
    for (const uint32_t a : g_lowWritten) g_low[a - kLow] = g_lowPristine[a - kLow];
    g_lowWritten.clear(); g_written.clear(); g_reads = 0; g_calls = 0;
    Enter(*s.scene); g_number = 3; PutLow(kResourcePtr, 0x90770000u);
    for (Character& c : g_chars) { c.moves.loaded = true; c.moves.hasItem = s.item; c.moves.item = "Riso"; }
    World(*s.scene, 1);
    const uint32_t id = uint32_t(g_general);
    if (s.scene->pick[0] < 0 && s.scene->chars > 0 && !s.scene->pair) { Memory::Write32(kMed + kPlayerId, id); Memory::Write32(kMed + kPlayerId + 4u, 2u); }
    for (uint32_t i = 0; i < 188u; ++i) Memory::Write16(StockAt(i), uint16_t(int16_t(s.stock[i])));
    // everybody's records: the general's in his place, theirs through the roster's own way in
    const uint32_t player = kSaveAt + kRecords[0].offset + id * 0x60u, equipment = kSaveAt + kRecords[1].offset + id * 0x2D0u;
    for (uint32_t d : {0u, uint32_t(kWorkingDelta)}) {
        for (uint32_t i = 0; i < 0x60u; i += 4) Memory::Write32(player + d + i, i == 0x2Cu ? 1u : i);
        for (uint32_t i = 0; i < 0x2D0u; i += 4) Memory::Write32(equipment + d + i, 0u);
        for (uint32_t k = 0; k < 7; ++k) Memory::Write8(equipment + d + 8u + 0x24u * k, 1);
    }
    std::vector<uint8_t> general(RecordBytes()); std::vector<uint32_t> bits(BitCount());
    ReadPlace(kSaveAt, g_general, general, bits, kSaveAt + kFlagWords);
    for (int c = 0; c < s.scene->chars; ++c) {
        std::vector<uint8_t> r = general; const auto put = [&](size_t at, uint32_t v) { for (int i = 0; i < 4; ++i) r[at + size_t(i)] = uint8_t(v >> (24 - 8 * i)); };
        put(OwnAt(0) + 0x2Cu, 1u | (s.owned[c] ? kItemOwned : 0u));
        for (uint32_t k = 0; k < 14; ++k) if (s.worn[c][k]) put(OwnAt(1) + 0x108u + 0xE0u * (k / 7) + 0x1Cu * (k % 7), Item());
        g_records[c] = r;
    }
    g_own = {}; g_stash.clear();
    const auto in = [&](int n) { Stash st; st.n = n; st.base = g_general; st.records = n >= 0 ? g_records[n] : general; st.bits = bits; return st; };
    if (s.scene->pair) {
        g_own.base = g_general; g_own.still = in(-1); g_own.still.records = general;
        for (int p = 0; p < 2; ++p) g_own.of[p] = in(s.scene->pick[p]);
    } else if (s.scene->pick[0] >= 0) {
        Stash st = in(-1); st.n = s.scene->pick[0]; g_stash.push_back(st);  // (the general's, aside)
        WritePlace(kSaveAt, g_general, g_records[st.n], bits, kSaveAt + kFlagWords);
        WritePlace(kSaveAt + kWorkingDelta, g_general, g_records[st.n], bits, kSaveAt + kWorkingDelta + kFlagWords);
    }
    for (int p = 0; p < 2; ++p) { g_briefs[p] = {}; if (s.scene->pick[p] >= 0) { g_briefs[p].n = s.scene->pick[p]; g_briefs[p].set = 0x90740000u + 0x1000u * uint32_t(p); g_briefs[p].carrier = g_general; } }
    g_menuManager = s.page < 0 ? 0u : kManager;
    Memory::Write32(kManager, kTenkaManagerVtable); Memory::Write32(kManager + 0x198u, uint32_t(s.page < 0 ? 0 : s.page));
}
void Go(const Call6& call, uint32_t slot, bool with) {
    g_cpu = {};
    for (uint32_t r = 0; r < 32; ++r) g_cpu.gpr[r] = 0x90400000u + r * 0x8000u;
    g_cpu.gpr[1] = kStack; g_cpu.gpr[2] = 0x808FB000u; g_cpu.gpr[13] = 0x808FA520u; g_cpu.lr = call.site.lr; g_cpu.cr = 0x24824824u;
    Memory::Write32(kStack, kStack + 0x100u);
    if (call.site.reg != 0) Memory::Write32(g_cpu.gpr[call.site.reg] + call.site.offset, slot);
    for (uint32_t i = 0; i < 6; ++i) g_cpu.gpr[3 + i] = call.arg[i];
    g_new = with;
    Game(&g_cpu, call.fn);
}
using Shot = std::map<uint32_t, uint8_t>;
Shot Seen() { Shot s; for (const uint32_t a : g_lowWritten) s[a] = g_low[a - kLow]; for (const auto& [a, v] : g_written) s[a] = v; return s; }
struct HostRecords { std::vector<uint8_t> of[2], still; bool operator==(const HostRecords&) const = default; };
HostRecords Host() { return {{g_own.of[0].records, g_own.of[1].records}, g_own.still.records}; }
std::string Text(const State& s, const Call6& c) {
    char b[256]; std::snprintf(b, sizeof b, "%s, page %d, slot %u, %s, %08X from %08X (%X %X %X %X %X)", s.scene->name, s.page, s.slot, !g_session ? "no session" : g_mayDiffer ? "session" : "session with a 1.0.9", c.fn, c.site.lr, c.arg[1], c.arg[2], c.arg[3], c.arg[4], c.arg[5]);
    return b;
}
void Same(const State& s, const Call6& c) {
    ++g_checks;
    Build(s); Go(c, s.slot, false); const Shot was = Seen(); const CpuContext cpu = g_cpu; const HostRecords host = Host();
    Build(s); Go(c, s.slot, true);
    for (int r = 0; r < 32; ++r) if (cpu.gpr[r] != g_cpu.gpr[r]) Bad("%s: r%d %08X, not %08X", Text(s, c).c_str(), r, g_cpu.gpr[r], cpu.gpr[r]);
    if (cpu.lr != g_cpu.lr || cpu.cr != g_cpu.cr || cpu.xer != g_cpu.xer || cpu.ctr != g_cpu.ctr) Bad("%s: lr %08X/%08X cr %08X/%08X", Text(s, c).c_str(), uint32_t(g_cpu.lr), uint32_t(cpu.lr), g_cpu.cr, cpu.cr);
    if (!(host == Host())) Bad("%s: the pair's records differ", Text(s, c).c_str());
    const Shot now = Seen();
    for (const auto& [a, v] : was) if (Get(a) != v) { Bad("%s: memory %08X is %02X, not %02X", Text(s, c).c_str(), a, Get(a), v); break; }
    Build(s); if (c.site.reg != 0) Memory::Write32(0x90400000u + c.site.reg * 0x8000u + c.site.offset, s.slot);
    Memory::Write32(kStack, kStack + 0x100u);
    for (const auto& [a, v] : now) if (was.count(a) == 0 && Get(a) != v) { Bad("%s: memory %08X written", Text(s, c).c_str(), a); break; }
}
State Any(const Scene& scene) {
    State s{&scene, int(Some(3)) - 1, 0, {}, {}, {}, true};
    s.slot = scene.pair ? Some(2) : 0u; s.stock.resize(188);
    for (int& n : s.stock) n = int(Some(9)) - 1;
    for (int c = 0; c < 2; ++c) { s.owned[c] = Some(2); for (bool& w : s.worn[c]) w = Some(4) == 0; }
    return s;
}
const Site kCount[] = {{0x80170624u}, {0x80170ABCu}, {0x80171D64u}, {0x80178C68u}, {0x802AF73Cu}, {0x802B6FF4u}, {0x804DFFACu}};
const Site kLeft[] = {{0x8017912Cu, 30, 0x40u}, {0x802B7010u, 29, 0x180u}};
const Site kWear[] = {{0x80176E88u, 30, 0x38u}};
const Site kAdd[] = {{0x801705F4u, 31, 0x50u}, {0x80170610u, 31, 0x50u}, {0x8031F2BCu}, {0x804DE7F8u}, {0x804DFF8Cu}};
const Site kIcon[] = {{0x802B08D8u}, {0x802B725Cu}, {0x80306594u}, {0x80322B18u}};
const Site kBit[] = {{0x804B88DCu}, {0x801BFC98u}, {0x801D8C74u}};
template <size_t N> Site Pick(const Site (&all)[N]) { return all[Some(uint32_t(N))]; }
Call6 AnyCall(int which, bool often) {
    const uint32_t item = often || Some(4) == 0 ? Item() : Some(0xC4u), general = Some(3) != 0 ? uint32_t(g_general) : Some(0x22u), stock = 0x90750000u;
    switch (which) {
        case 0: return {0x800D99E0u, Pick(kCount), {stock, std::min(item, 187u), 7, 8, 9, 10}};
        case 1: return {0x800D9A4Cu, Pick(kLeft), {stock, general, Some(2), Some(7), std::min(item, 187u), 10}};
        case 2: return {0x800D9CA8u, Pick(kWear), {stock, general, Some(2), Some(7), Some(6), std::min(item, 187u)}};
        case 3: return {0x800D9AF8u, Pick(kAdd), {stock, item, Some(3), Some(3), 9, 10}};
        case 4: return {0x800CA93Cu, Pick(kIcon), {stock, item, kNames, 8, 9, 10}};
        default: return {0x8012ED80u, Pick(kBit), {kActor, Some(2) ? 0x30u : Some(0x60u), 7, 8, 9, 10}};
    }
}
void Equality(int rounds) {
    for (const Scene& scene : kScenes) for (int which = 0; which < 6; ++which) for (int i = 0; i < rounds; ++i) {
        g_seed = g_rng(); const State s = Any(scene); g_mayDiffer = false; g_session = true; g_worn[0] = Some(2); g_worn[1] = Some(2);
        Same(s, AnyCall(which, false));
        g_mayDiffer = true; Same(s, AnyCall(which, false));
        // no session: whoever has no part in it. The general's page, or no such character, or another item
        g_session = false;
        Call6 c = AnyCall(which, false); State t = s;
        const bool mine = which == 3 ? c.site.lr == 0x801705F4u : which == 1 || which == 2 ? c.arg[1] == uint32_t(g_general) : true;
        const uint32_t item = which == 0 || which == 3 || which == 4 ? c.arg[1] : which == 1 ? c.arg[4] : c.arg[5];
        const int page = t.page < 0 ? -1 : scene.pick[t.page], slot = scene.pair ? scene.pick[t.slot] : scene.pick[0];
        const bool his = which == 5 ? c.arg[1] == 0x30u && c.site.lr == 0x804B88DCu && scene.pick[0] + scene.pick[1] > -2 : item == Item() && mine && (which == 0 || which == 4 ? page >= 0 : slot >= 0);
        if (!his) Same(t, c);
    }
}

// ---- his own ----
uint32_t Answer(const State& s, const Call6& c) { ++g_checks; Build(s); Go(c, s.slot, true); return g_cpu.gpr[3]; }
struct Place { std::vector<uint8_t> records; uint32_t row(size_t at) const { return uint32_t(records[at]) << 24 | uint32_t(records[at + 1]) << 16 | uint32_t(records[at + 2]) << 8 | records[at + 3]; } };
Place Of(int who) {  // 0 / 1 = the player's of a pair, 2 = the place in the save, 3 = its working copy
    Place p; std::vector<uint32_t> bits;
    if (who < 2) { p.records = g_own.of[who].records; return p; }
    ReadPlace(kSaveAt + (who == 3 ? uint32_t(kWorkingDelta) : 0u), g_general, p.records, bits, kSaveAt + kFlagWords);
    for (uint32_t i : {0xDu, 0xEu, 0xFu, 0x31u, 0x32u, 0x33u}) p.records[OwnAt(1) + i] = 0;  // the marks of the last guard (utage_roster_guard.inc)
    return p;
}
int Stock(uint32_t item) { return int16_t(Guest16(StockAt(item))); }
void Own(int rounds) {
    g_mayDiffer = true;
    for (size_t i = 2; i < std::size(kScenes); ++i) for (int round = 0; round < rounds; ++round) {
        const Scene& scene = kScenes[i]; g_seed = g_rng(); State s = Any(scene); s.item = Some(5) != 0;
        s.page = scene.pair ? int(Some(2)) : 0; s.slot = uint32_t(s.page); g_sheet = true; g_refs = 0;
        const int n = scene.pick[s.page]; const uint32_t outfit = Some(2), weapon = Some(7), k = outfit * 7 + weapon;
        const std::string how = std::string(scene.name) + (n < 0 ? ", the general" : s.item ? ", he" : ", he without an item") + (n >= 0 && s.owned[n] ? ", owned" : "");
        const auto want = [&](const char* what, uint32_t is, uint32_t should) { if (is != should) Bad("%s: %s is %X, not %X", how.c_str(), what, is, should); };
        const bool own = n >= 0 && s.item && s.owned[n]; const uint32_t there = n >= 0 ? (own ? 1u : 0u) : uint32_t(std::min(s.stock[Item()], 1));
        want("the count", Answer(s, {0x800D99E0u, Pick(kCount), {0, Item(), 0, 0, 0, 0}}), there);
        const bool worn = n >= 0 && s.worn[n][k]; const int left = std::max(0, int(int32_t(there)) - (worn ? 1 : 0));
        want("what is left", Answer(s, {0x800D9A4Cu, kLeft[Some(2)], {0, uint32_t(g_general), outfit, weapon, Item(), 0}}), uint32_t(left));
        // worn: into his record alone, and only when one is left
        const uint32_t place = 1u + Some(5);
        Build(s); const Place before[4] = {Of(0), Of(1), Of(2), Of(3)}; const int stock = Stock(Item());
        const uint32_t did = Answer(s, {0x800D9CA8u, kWear[0], {0, uint32_t(g_general), outfit, weapon, place, Item()}});
        want("worn", did, left > 0 ? 1u : 0u);
        const size_t at = OwnAt(1) + 0x108u + 0xE0u * outfit + 0x1Cu * weapon + 4u * place; const int home = scene.pair ? s.page : 2;
        want("the place he wears it in", Of(home).row(at), left > 0 ? Item() : 0u);
        for (int p = scene.pair ? 0 : 2; p < 3; ++p) { Place now = Of(p); if (p == home && left > 0) for (int b = 0; b < 4; ++b) now.records[at + size_t(b)] = before[p].records[at + size_t(b)]; if (now.records != before[p].records) { size_t b = 0; while (now.records[b] == before[p].records[b]) ++b; Bad("%s: wearing changed record %d at %zX: %02X, not %02X", how.c_str(), p, b, now.records[b], before[p].records[b]); } }
        want("the stock after wearing", uint32_t(Stock(Item())), uint32_t(stock));
        // the purchase
        Build(s);
        Answer(s, {0x800D9AF8u, kAdd[0], {0, Item(), 1, 1, 0, 0}});
        const size_t row = OwnAt(0) + 0x2Cu;
        for (int p = scene.pair ? 0 : 2; p < 4; ++p) {
            Place now = Of(p); const bool his = n >= 0 && s.item && (p == home || (p == 3 && !scene.pair));
            if (his && (now.row(row) & kItemOwned) == 0) Bad("%s: bought, but not his (%d)", how.c_str(), p);
            if (his) { const uint32_t w = before[p].row(row); if (now.row(row) != (w | kItemOwned)) Bad("%s: the word of the row is %X", how.c_str(), now.row(row)); for (int b = 0; b < 4; ++b) now.records[row + size_t(b)] = before[p].records[row + size_t(b)]; }
            if (now.records != before[p].records) Bad("%s: the purchase changed record %d", how.c_str(), p);
        }
        want("the stock after the purchase", uint32_t(Stock(Item())), n >= 0 ? uint32_t(stock) : uint32_t(std::min(stock + 1, 1)));
        if (n >= 0) want("the count after the purchase", [&] { const Call6 c{0x800D99E0u, kCount[2], {0, Item(), 0, 0, 0, 0}}; Go(c, s.slot, true); return g_cpu.gpr[3]; }(), s.item ? 1u : 0u);
        // the picture
        const uint32_t field = Answer(s, {0x800CA93Cu, Pick(kIcon), {0, Item(), kNames, 0, 0, 0}});
        want("the field of the sheet", field, (Item() - 1u) % 18u); want("references to the sheet", g_refs, 0u);
        char sheet[64]; std::snprintf(sheet, sizeof sheet, "id\\texture\\jpn\\wepball\\wepball_%03d_ID_HQ", int(Item() - 1) / 18);
        const std::string name = GuestCString(kNames, 99), should = n < 0 || !s.item ? sheet : n == 0 ? "roster\\one\\item" : sheet;  // (the second one brings no sheet here)
        if (name != should) Bad("%s: the picture is %s, not %s", how.c_str(), name.c_str(), should.c_str());
        // the row: the shop's copy of the record, and the result page's
        for (const uint32_t from : {0x80171C30u, 0x805319B4u}) {
            const bool shop = from == 0x80171C30u; const uint32_t copy = 0x90760000u;
            const Call6 c{0x8010D978u, shop ? Site{from, 24, 0x50u} : Site{from}, {kSaveAt, uint32_t(g_general), copy, 0, 0, 0}};
            ++g_checks; Build(s); g_cpu = {}; for (uint32_t r = 0; r < 32; ++r) g_cpu.gpr[r] = 0x90400000u + r * 0x8000u;
            g_cpu.gpr[1] = kStack; g_cpu.gpr[2] = 0x808FB000u; g_cpu.gpr[13] = 0x808FA520u; g_cpu.lr = from; Memory::Write32(kStack, kStack + 0x100u);
            if (shop) Memory::Write32(g_cpu.gpr[24] + 0x50u, s.slot); else g_cpu.gpr[31] = s.slot;
            for (uint32_t a = 0; a < 3; ++a) g_cpu.gpr[3 + a] = c.arg[a];
            UtageRosterGetPlayer_HLE(&g_cpu);
            const uint32_t open = Guest32(copy + 0x2Cu) & 3u, was = 1u;
            want(shop ? "the shop's row" : "the result page's row", open, n >= 0 && !s.item ? (shop ? 0u : 1u) : was);
        }
        // found before: the general's flag
        { ++g_checks; Build(s); g_cpu = {}; g_cpu.gpr[1] = kStack; g_cpu.gpr[13] = 0x808FA520u; g_cpu.lr = 0x80531A08u; g_cpu.gpr[31] = s.slot; Memory::Write32(kStack, kStack + 0x100u);
          if (ItemFoundBefore(&g_cpu)) Bad("found before: another flag"); g_cpu.gpr[5] = Item(); if (ItemFoundBefore(&g_cpu) != (n >= 0)) Bad("%s: found before", how.c_str()); }
        // his texts
        if (n >= 0) for (uint32_t index = 0; index < 2100u; ++index) if (ItemText(g_briefs[s.page], index) != (s.item && (index == 150u + Item() || index == 1500u + Item()))) Bad("%s: text %u", how.c_str(), index);
        // coming in: the general's item, which he wore in a 1.0.9, goes; what he bought stays where he wears it, also without [item]
        if (n >= 0) { std::vector<uint8_t> r = g_records[n]; ItemTidy(r, n); for (uint32_t w = 0; w < 14; ++w) { Place p{r}; want("worn after coming in", p.row(OwnAt(1) + 0x108u + 0xE0u * (w / 7) + 0x1Cu * (w % 7)), s.owned[n] && s.worn[n][w] ? Item() : 0u); }
          if (s.owned[n] && r != g_records[n]) Bad("%s: his records changed as they came in", how.c_str()); }
    }
}
void Status() {
    for (const Scene& scene : kScenes) for (uint32_t number = 0; number < 30u; ++number) for (uint32_t slot : {0u, 1u, 2u, 7u, 0xFFFFFFFFu}) for (int worn = 0; worn < 4; ++worn) for (int item = 0; item < 2; ++item) {
        State s = Any(scene); s.item = item != 0; g_mayDiffer = true; g_worn[0] = worn & 1; g_worn[1] = worn & 2; ++g_checks;
        Build(s); Memory::Write32(kActor + kFighterNumber, number); Memory::Write32(kActor + kFighterSlot, slot);
        for (uint32_t w = 0; w < 3; ++w) Memory::Write32(kActor + 0xE80u + 4u * w, 0u);
        Go({0x8012ED80u, kBit[0], {kActor, 0x30u, 0, 0, 0, 0}}, 0, true);
        const bool game = (Guest32(kActor + 0xE84u) & 0x8000u) != 0, his = (Guest32(kActor + kItemWord) & kItemMark) != 0, base = number == uint32_t(g_general);
        const int n = slot < 2u && base ? scene.pick[slot] : -1; const bool extra = base && (scene.pick[0] >= 0 || scene.pick[1] >= 0);
        bool general = true;  // the one it is asked for gets the general's effect
        if (n >= 0) general = false; else if (extra && slot >= 2u) { general = false; for (int p = 0; p < int(scene.players); ++p) if (scene.pair && scene.pick[p] < 0 && g_worn[p]) general = true; }
        if (game != general || his != (n >= 0 && s.item)) Bad("status of number %u in slot %d, %s, worn %d: the game's %d, his own %d", number, int(slot), scene.name, worn, game, his);
        if ((Guest32(kActor + 0xE80u) | (Guest32(kActor + 0xE84u) & ~0x8000u) | (Guest32(kActor + kItemWord) & ~kItemMark)) != 0) Bad("status of number %u: another bit", number);
    }
}
void Values(const char* file) {
    toml::value doc = toml::parse(std::string(file)); Character c = Extra(g_key, g_general, "one"); Moveset plain, worn;
    if (!ParseMoveset(c, doc, plain)) return Bad("%s can't be read", file);
    if (!plain.hasItem) return Bad("%s has no [item]", file);
    const Specs before = SpecsOf(plain);
    if (!ItemValues(doc)) return Bad("%s: no value for the item", file);
    if (!ParseMoveset(c, doc, worn) || !SameShape(plain, worn)) return Bad("%s: another shape with the item", file);
    std::printf("moveset: item %s, %zu states\n", plain.item.c_str(), plain.states.size());
    plain.worn = std::make_shared<const Moveset>(worn); const Specs after = SpecsOf(plain);
    if (after.fx.size() != 2 * before.fx.size() || after.st.size() != 2 * before.st.size() || !std::equal(before.fx.begin(), before.fx.end(), after.fx.begin()) || !std::equal(before.st.begin(), before.st.end(), after.st.begin())) Bad("a saved state's lists changed");
    // which of the two a fighter uses: his mark
    State s = Any(kScenes[2]); Build(s); g_chars[0].moves = plain; RosterObject& o = g_rosterObjects[0]; o = {}; o.actor = kActor; o.character = 0;
    Memory::Write32(kActor + kItemWord, 0x80000000u); if (&Moves(o) != &g_chars[0].moves) Bad("the item's values without the item");
    Memory::Write32(kActor + kItemWord, 0x80000001u); if (&Moves(o) != g_chars[0].moves.worn.get()) Bad("the plain values with the item");
}
int main(int argc, char** argv) {
    if (argc < 2) return 2;
    if (argc > 2) g_key = argv[2];
    if (argc > 3) g_general = std::atoi(argv[3]);
    { std::ifstream in(argv[1], std::ios::binary); std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), {});
      auto w = [&](size_t o) { return uint32_t(d[o]) << 24 | uint32_t(d[o + 1]) << 16 | uint32_t(d[o + 2]) << 8 | d[o + 3]; };
      if (d.size() < 256) return 2;
      for (int i = 0; i < 18; ++i) if (const uint32_t at = w(size_t(0x48 + 4 * i)), n = w(size_t(0x90 + 4 * i)); n) std::copy_n(d.begin() + w(size_t(4 * i)), n, g_low.begin() + (at - kLow)); }
    g_lowPristine = g_low; g_instead = &Instead; g_functionAt = &FunctionAt;
    CpuContextScope scope(&g_cpu); TranslatedFunctionRegistry::Finalize();
    Equality(argc > 5 ? std::atoi(argv[5]) : 100); const uint64_t equal = g_checks;
    Own(argc > 5 ? std::atoi(argv[5]) : 100); Status();
    if (argc > 4 && argv[4][0] != 0) Values(argv[4]);
    std::printf("own item, number %d: %llu calls compared with the game's, %llu other checks%s: %s\n", g_general, static_cast<unsigned long long>(equal), static_cast<unsigned long long>(g_checks - equal),
                argc > 4 && argv[4][0] != 0 ? ", a moveset" : "", g_bad ? "FAILED" : "all as expected");
    return g_bad != 0;
}
