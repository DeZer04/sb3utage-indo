// ---- an extra character's own item (専用装具) ----
// A general's own item has the number 0x99 + his: an open row in the shop (his record, +0x2C bit 0), one piece in the save's stock,
// a place in what he wears, and in battle a status bit of his (0x30), which the shared player code reads together with his number.
// An extra character has his general's number, so all of that would be the general's item in his hands. With [item] in his
// moveset.toml he has one of his own in its place, for him alone:
//   name, effect   texts 150 + item and 1500 + item of his own id_brief (ItemText)
//   picture        roster\<tag>\item in the archive of that text set, a sheet as the game's: his field is the general's
//   owned          bit 16 of the word +0x2C of his record, which the game copies whole and never looks at; the stock stays the general's
//   worn           the same number in his own record; who has it there without owning it wore the general's: emptied (ItemTidy).
//                  Bought, but a package without [item] is installed: it stays there without any effect, until the item is back
//   effect         the "<key>_item" values of his moveset (Moves), told by a status bit nobody else reads
// Without [item] the row stays closed in his shop. The general's own item, his records and the save's stock are never touched.
// Not in a co-op session, with any app: buying, wearing and saving it there has not been run between two devices (kKnowsCourse110
// doesn't stand for it; turned on later, it takes a bit of its own). There 0x99 + number is the
// general's item for everybody, and the natives below are the game's own functions to the last byte of the stack, which the two
// devices compare too (tools/roster_own_proof/item.cpp).
constexpr uint32_t kItemFirst = 0x99u, kItemStock = 0x9598u + 0x44u;  // (sSave: an s16 per item)
constexpr uint32_t kItemRow = 0x2Cu, kItemOwned = 0x00010000u;        // PlayerData
constexpr uint32_t kFighterNumber = 0x1488u, kFighterSlot = 0x1144u;  // uPlayer
constexpr uint32_t kItemStatus = 0x30u;

bool OwnItemsOn() {
    static const bool s_off = [] {
        const char* v = std::getenv("BASARA_ROSTER_ITEM");
        return v != nullptr && std::strcmp(v, "0") == 0;
    }();
    return !s_off && !NetplaySession::Active();
}
bool HasItem(int n) { return n >= 0 && g_chars[static_cast<size_t>(n)].moves.hasItem; }
uint32_t ItemOf(int n) { return kItemFirst + static_cast<uint32_t>(g_chars[static_cast<size_t>(n)].base); }
const char* ItemName(int n) { return g_chars[static_cast<size_t>(n)].moves.item.c_str(); }

// "<key>_item" in the place of "<key>", everywhere in the file; false: there is none.
bool ItemValues(toml::value& v) {
    bool any = false;
    if (v.is_array()) {
        for (toml::value& x : v.as_array()) any = ItemValues(x) || any;
        return any;
    }
    if (!v.is_table()) return false;
    constexpr std::string_view kEnd = "_item";
    std::vector<std::pair<std::string, toml::value>> given;
    for (auto& [key, x] : v.as_table()) {
        any = ItemValues(x) || any;
        if (key.size() > kEnd.size() && std::string_view(key).substr(key.size() - kEnd.size()) == kEnd) given.emplace_back(key.substr(0, key.size() - kEnd.size()), x);
    }
    for (auto& [key, x] : given) v.as_table()[key] = std::move(x);
    return any || !given.empty();
}
// The fighter's state on the host side points into the one or the other and counts states and phases: only values may differ.
bool SameShape(const Moveset& a, const Moveset& b) {
    const Specs x = SpecsOf(a), y = SpecsOf(b);
    return a.rows.size() == b.rows.size() && a.routes == b.routes && a.extraWeapons == b.extraWeapons && x.fx.size() == y.fx.size() &&
           x.sh.size() == y.sh.size() && x.fl.size() == y.fl.size() &&
           std::equal(a.states.begin(), a.states.end(), b.states.begin(), b.states.end(),
                      [](const auto& p, const auto& q) { return p.first == q.first && p.second.phases.size() == q.second.phases.size(); });
}

bool ItemText(const OwnBrief& brief, uint32_t index) {
    return HasItem(brief.n) && (index == 150u + ItemOf(brief.n) || index == 1500u + ItemOf(brief.n)) && OwnItemsOn();
}

// Whose record a request for general `id` at this place means: an extra character, -1 = the general himself.
int ItemAsker(const CpuContext* ctx, uint32_t id) {
    if (g_own.base >= 0 && id == static_cast<uint32_t>(g_own.base)) {
        uint32_t place = 0;
        const int who = OwnWho(ctx, id, false, place, true);
        return who == 0 || who == 1 ? g_own.of[who].n : -1;
    }
    for (const Stash& s : g_stash) {
        if (static_cast<uint32_t>(s.base) == id) return s.n;
    }
    return -1;
}
// The extra character whose page is open, when `item` is his; -1 = the game's own.
int ItemPage(uint32_t item) {
    if (item < kItemFirst || item >= kItemFirst + static_cast<uint32_t>(kBaseCount)) return -1;
    const int n = PagePlays();
    return n >= 0 && item == ItemOf(n) && OwnItemsOn() ? n : -1;
}
uint32_t ItemPlace(int n) {  // his PlayerData where it stands in the game's memory (no pair)
    return Guest32(kSavePtr) + kRecords[0].offset + static_cast<uint32_t>(g_chars[static_cast<size_t>(n)].base) * kRecords[0].size;
}
bool ItemIsOwned(int n) {
    if (!HasItem(n)) return false;
    if (g_own.base >= 0) {
        for (const Stash& s : g_own.of) {
            if (s.n == n) return (OwnWord(s, 0, kItemRow) & kItemOwned) != 0;
        }
    }
    const bool in = std::any_of(g_stash.begin(), g_stash.end(), [&](const Stash& s) { return s.n == n; });
    return in && Guest32(kSavePtr) != 0 && (Guest32(ItemPlace(n) + kItemRow) & kItemOwned) != 0;
}
// Bought: into his record, and into the working copy while it holds his.
void ItemBought(int n) {
    const auto mark = [](uint32_t place) { Memory::Write32(place + kItemRow, Guest32(place + kItemRow) | kItemOwned); };
    if (g_own.base >= 0) {
        for (int who = 0; who < 2; ++who) {
            Stash& s = g_own.of[who];
            if (s.n != n || s.records.size() < kRecords[0].size) continue;
            s.records[OwnAt(0) + kItemRow + 1u] |= static_cast<uint8_t>(kItemOwned >> 16);
            if (g_own.working[0] == who) mark(ItemPlace(n) + kWorkingDelta);
        }
    } else {
        mark(ItemPlace(n));
        mark(ItemPlace(n) + kWorkingDelta);
    }
    RT_LOGF(RT_TAG_MOD, "roster: %s bought an item of his own: %s\n", g_chars[static_cast<size_t>(n)].key.c_str(), ItemName(n));
}

// His records as they come in. BASARA_ROSTER_TEST_ITEM (tests): 1 = the row open and the item his, 2 = worn with every weapon too,
// 3 = only the row open, for a purchase.
void ItemTidy(std::vector<uint8_t>& records, int n) {
    if (!OwnItemsOn() || records.size() < RecordBytes()) return;
    const auto word = [&](size_t at) { return uint32_t(records[at]) << 24 | uint32_t(records[at + 1]) << 16 | uint32_t(records[at + 2]) << 8 | records[at + 3]; };
    const auto put = [&](size_t at, uint32_t v) { for (int i = 0; i < 4; ++i) records[at + static_cast<size_t>(i)] = static_cast<uint8_t>(v >> (24 - 8 * i)); };
    const auto worn = [](uint32_t outfit, uint32_t weapon, uint32_t place) { return OwnAt(1) + 0x108u + 0xE0u * outfit + 0x1Cu * weapon + 4u * place; };
    const uint32_t item = ItemOf(n);
    const size_t row = OwnAt(0) + kItemRow;
    static const int s_test = [] { const char* v = std::getenv("BASARA_ROSTER_TEST_ITEM"); return v != nullptr ? std::atoi(v) : 0; }();
    if (s_test > 0 && HasItem(n)) put(row, word(row) | (s_test == 3 ? 3u : 1u | kItemOwned));
    const bool his = (word(row) & kItemOwned) != 0;  // also when the package installed now doesn't have it
    int emptied = 0, wears = 0;
    for (uint32_t outfit = 0; outfit < 2u; ++outfit) {
        for (uint32_t weapon = 0; weapon < 7u; ++weapon) {
            int here = 0;
            for (uint32_t place = 0; place < 6u; ++place) {
                const size_t at = worn(outfit, weapon, place);
                if (word(at) != item) continue;
                if (!his) put(at, 0u);
                ++(his ? here : emptied);
            }
            if (s_test == 2 && his && here == 0) put(worn(outfit, weapon, 0u), item), here = 1;
            wears += here;
        }
    }
    const char* key = g_chars[static_cast<size_t>(n)].key.c_str();
    if (emptied > 0) RT_LOGF(RT_TAG_MOD, "roster: %s wore the general's own item (%u) in %d places: emptied, it isn't his\n", key, item, emptied);
    if (HasItem(n)) RT_LOGF(RT_TAG_MOD, "roster: %s: own item %s %s, worn with %d of 14 weapons\n", key, ItemName(n), his ? "owned" : "not owned", wears);
}

// ---- the game's functions ----
// Written as the game's instructions run: the same frame, the same registers left behind, the same calls from the same addresses.
void ItemCr(CpuContext* ctx, bool less, bool more) {  // cr0 of a compare
    ctx->cr = (ctx->cr & 0x0FFFFFFFu) | (less ? 8u : more ? 4u : 2u) << 28 | (ctx->xer >> 31) << 28;
}
void ItemCompare(CpuContext* ctx, uint32_t a, uint32_t b) { ItemCr(ctx, a < b, a > b); }
void ItemCompareSigned(CpuContext* ctx, int32_t a, int32_t b) { ItemCr(ctx, a < b, a > b); }
void ItemCall(CpuContext* ctx, uint32_t from, uint32_t fn) {
    ctx->lr = from + 4u;
    InvokeIndirectCpu(fn, ctx);
}
void ItemEnter(CpuContext* ctx, uint32_t size) {
    const uint32_t sp = ctx->gpr[1];
    Memory::Write32(sp - size, sp);
    ctx->gpr[1] = sp - size;
    ctx->gpr[0] = static_cast<uint32_t>(ctx->lr);
}
void ItemLeave(CpuContext* ctx, uint32_t size) {
    ctx->gpr[0] = Guest32(ctx->gpr[1] + size + 4u);
    ctx->lr = ctx->gpr[0];
    ctx->gpr[1] += size;
}
void ItemKeep(CpuContext* ctx, int first, uint32_t at) {  // stmw
    for (int r = first; r < 32; ++r) Memory::Write32(ctx->gpr[1] + at + 4u * static_cast<uint32_t>(r - first), ctx->gpr[r]);
}
void ItemBack(CpuContext* ctx, int first, uint32_t at) {  // lmw
    for (int r = first; r < 32; ++r) ctx->gpr[r] = Guest32(ctx->gpr[1] + at + 4u * static_cast<uint32_t>(r - first));
}
// The stock of item r30, one piece at most of what is worn (0x43..0xB6): the same in all four. His own item: whether he owns it.
int32_t ItemStock(CpuContext* ctx, uint32_t from, uint32_t item, int his) {
    ctx->gpr[31] = Guest32(kSavePtr) + kItemStock - 0x44u;
    ctx->gpr[3] = Guest32(kSavePtr);
    ctx->gpr[4] = ctx->gpr[31];
    ItemCall(ctx, from, 0x8010D948u);
    ctx->gpr[0] = item - 0x43u;
    ctx->gpr[3] = ctx->gpr[31] + 2u * item;
    ItemCompare(ctx, ctx->gpr[0], 0x73u);
    int32_t stock = static_cast<int16_t>(Guest16(ctx->gpr[3] + 0x44u));
    if (his >= 0) stock = ItemIsOwned(his) ? 1 : 0;
    if (ctx->gpr[0] <= 0x73u) {
        ItemCompareSigned(ctx, stock, 1);
        if (stock > 1) stock = 1;
    }
    return stock;
}

// 0x800D99E0(stock, item): how many there are.
void ItemCount(CpuContext* ctx) {
    const uint32_t item = ctx->gpr[4];
    const int his = ItemPage(item);
    ItemEnter(ctx, 0x10u);
    Memory::Write32(ctx->gpr[1] + 0x14u, ctx->gpr[0]);
    Memory::Write32(ctx->gpr[1] + 0xCu, ctx->gpr[31]);
    Memory::Write32(ctx->gpr[1] + 8u, ctx->gpr[30]);
    ctx->gpr[30] = item;
    ctx->gpr[3] = static_cast<uint32_t>(ItemStock(ctx, 0x800D9A0Cu, item, his));
    ctx->gpr[31] = Guest32(ctx->gpr[1] + 0xCu);
    ctx->gpr[30] = Guest32(ctx->gpr[1] + 8u);
    ItemLeave(ctx, 0x10u);
}

// Whose item it is in the two below, which know the general and with it the record: r4 the general, `item` what is asked for.
int ItemHis(const CpuContext* ctx, uint32_t general, uint32_t item) {
    if (general >= static_cast<uint32_t>(kBaseCount) || item != kItemFirst + general || !OwnItemsOn()) return -1;
    return ItemAsker(ctx, general);
}
// 0x800D9A4C(stock, general, outfit, weapon, item): how many of it are left to wear with this weapon.
void ItemLeft(CpuContext* ctx) {
    const uint32_t general = ctx->gpr[4], item = ctx->gpr[7];
    const int his = ItemHis(ctx, general, item);
    ItemEnter(ctx, 0x20u);
    ItemCompare(ctx, general, 0x1Eu);
    Memory::Write32(ctx->gpr[1] + 0x24u, ctx->gpr[0]);
    ItemKeep(ctx, 26, 8u);
    for (int r = 0; r < 5; ++r) ctx->gpr[26 + r] = ctx->gpr[3 + r];
    if (general >= 0x1Eu) {
        ctx->gpr[3] = 0;
    } else {
        ctx->gpr[31] = static_cast<uint32_t>(ItemStock(ctx, 0x800D9A94u, item, his));
        for (int r = 0; r < 5; ++r) ctx->gpr[3 + r] = ctx->gpr[26 + r];
        ItemCall(ctx, 0x800D9AD0u, 0x800D9E4Cu);
        ctx->gpr[0] = ctx->gpr[31] - ctx->gpr[3];
        const int32_t left = static_cast<int16_t>(ctx->gpr[0]);
        ItemCompareSigned(ctx, left, 0);
        ctx->gpr[3] = left < 0 ? 0u : static_cast<uint32_t>(left);
    }
    ItemBack(ctx, 26, 8u);
    ItemLeave(ctx, 0x20u);
}
// 0x800D9CA8(stock, general, outfit, weapon, place, item): puts it there, when one is left.
void ItemWear(CpuContext* ctx) {
    const uint32_t general = ctx->gpr[4], item = ctx->gpr[8];
    const int his = ItemHis(ctx, general, item);
    ItemEnter(ctx, 0x30u);
    ItemCompare(ctx, general, 0x1Du);
    Memory::Write32(ctx->gpr[1] + 0x34u, ctx->gpr[0]);
    ItemKeep(ctx, 25, 0x14u);
    for (int r = 0; r < 6; ++r) ctx->gpr[25 + r] = ctx->gpr[3 + r];
    if (general > 0x1Du) {
        ctx->gpr[3] = 0;
    } else {
        ctx->gpr[31] = static_cast<uint32_t>(ItemStock(ctx, 0x800D9CF4u, item, his));
        for (int r = 0; r < 4; ++r) ctx->gpr[3 + r] = ctx->gpr[25 + r];
        ctx->gpr[7] = item;
        ItemCall(ctx, 0x800D9D30u, 0x800D9E4Cu);
        int32_t left = static_cast<int16_t>(ctx->gpr[31] - ctx->gpr[3]);
        ItemCompareSigned(ctx, left, 0);
        if (left < 0) left = 0;
        ctx->gpr[0] = static_cast<uint32_t>(left);
        ItemCompareSigned(ctx, left, 0);
        if (left == 0) {
            ctx->gpr[3] = 0;
        } else {
            ctx->gpr[3] = Guest32(kSavePtr);
            ctx->gpr[4] = general;
            ItemCall(ctx, 0x800D9D5Cu, 0x8010D8D8u);
            ctx->gpr[31] = ctx->gpr[3];
            ctx->gpr[3] = Guest32(kSavePtr);
            ctx->gpr[4] = general;
            ctx->gpr[5] = ctx->gpr[31];
            ItemCall(ctx, 0x800D9D70u, 0x8010D9A8u);
            ctx->gpr[4] = general;
            ctx->gpr[5] = ctx->gpr[31];
            ctx->gpr[0] = ctx->gpr[29] << 2;
            ctx->gpr[6] = ctx->gpr[31] + ctx->gpr[27] * 0xE0u;
            ctx->gpr[3] = ctx->gpr[6] + ctx->gpr[28] * 0x1Cu + ctx->gpr[0];
            Memory::Write32(ctx->gpr[3] + 0x108u, item);
            ctx->gpr[3] = Guest32(kSavePtr);
            ItemCall(ctx, 0x800D9D9Cu, 0x8010D9C0u);
            ctx->gpr[3] = 1;
        }
    }
    ItemBack(ctx, 25, 0x14u);
    ItemLeave(ctx, 0x30u);
}
// 0x800D9AF8(stock, item, count, found): `count` more of it, 6 at most (one of 0x43 and up), and with `found` the marks for seen
// and new. The shop's own-item row (0x801705F0, its unit r31: +0x50 the player) sells him his own.
void ItemAdd(CpuContext* ctx) {
    const uint32_t item = ctx->gpr[4];
    if (static_cast<uint32_t>(ctx->lr) == 0x801705F4u && OwnItemsOn()) {
        const int n = SlotPlays(Guest32(ctx->gpr[31] + 0x50u));
        if (n >= 0 && item == ItemOf(n)) {
            if (HasItem(n)) ItemBought(n);
            ctx->gpr[3] = 1;
            return;
        }
    }
    ItemEnter(ctx, 0x20u);
    ItemCompare(ctx, item, 0xBDu);
    Memory::Write32(ctx->gpr[1] + 0x24u, ctx->gpr[0]);
    Memory::Write32(ctx->gpr[1] + 0x1Cu, ctx->gpr[31]);
    ctx->gpr[31] = item;
    Memory::Write32(ctx->gpr[1] + 0x18u, ctx->gpr[30]);
    Memory::Write32(ctx->gpr[1] + 0x14u, ctx->gpr[29]);
    ctx->gpr[29] = ctx->gpr[5];
    if (item >= 0xBDu) {
        ctx->gpr[3] = 0;
    } else {
        const auto flag = [&](uint32_t from, uint32_t fn, uint32_t group) {
            ctx->gpr[3] = Guest32(kSavePtr);
            ctx->gpr[5] = item;
            ctx->gpr[4] = group;
            ctx->gpr[6] = 0;
            ItemCall(ctx, from, fn);
        };
        ItemCompare(ctx, ctx->gpr[6], 1u);
        if (ctx->gpr[6] == 1u) {
            flag(0x800D9B40u, 0x8010A41Cu, 0x13u);
            ItemCompareSigned(ctx, static_cast<int32_t>(ctx->gpr[3]), 0);
            if (ctx->gpr[3] == 0) {
                flag(0x800D9B5Cu, 0x8010A564u, 0x12u);
                flag(0x800D9B70u, 0x8010A564u, 0x13u);
            }
        }
        ctx->gpr[30] = Guest32(kSavePtr) + kItemStock - 0x44u;
        ctx->gpr[3] = Guest32(kSavePtr);
        ctx->gpr[4] = ctx->gpr[30];
        ItemCall(ctx, 0x800D9B88u, 0x8010D948u);
        ctx->gpr[31] = ctx->gpr[30] + 2u * item;
        const uint32_t at = ctx->gpr[31] + 0x44u;
        const int32_t most = item < 0x43u ? 6 : 1;
        Memory::Write16(at, static_cast<uint16_t>(Guest16(at) + ctx->gpr[29]));
        ctx->gpr[0] = static_cast<uint32_t>(static_cast<int32_t>(static_cast<int16_t>(Guest16(at))));
        ItemCompareSigned(ctx, static_cast<int32_t>(ctx->gpr[0]), most);
        if (static_cast<int32_t>(ctx->gpr[0]) > most) Memory::Write16(at, static_cast<uint16_t>(most));
        ctx->gpr[3] = Guest32(kSavePtr);
        ctx->gpr[4] = ctx->gpr[30];
        ItemCall(ctx, 0x800D9BC8u, 0x8010D958u);
        ctx->gpr[3] = static_cast<uint32_t>(static_cast<int32_t>(static_cast<int16_t>(Guest16(at))));
    }
    ctx->gpr[0] = Guest32(ctx->gpr[1] + 0x24u);
    ctx->gpr[31] = Guest32(ctx->gpr[1] + 0x1Cu);
    ctx->gpr[30] = Guest32(ctx->gpr[1] + 0x18u);
    ctx->gpr[29] = Guest32(ctx->gpr[1] + 0x14u);
    ItemLeave(ctx, 0x20u);
}

// His sheet is there as long as the archive of his texts is, which holds it. (Nothing is remembered: two devices ask alike.)
bool ItemPictureThere(CpuContext* ctx, int n, const std::string& name) {
    const uint32_t resource = Guest32(kResourcePtr);
    const uint32_t sheet = resource == 0 ? 0u : CallWithString(ctx, kFindLoaded, name, {resource, kDtiTexture}, {});
    if (sheet != 0) {
        Call(ctx, kReleaseLoaded, {sheet});  // the reference of the search
        return true;
    }
    static std::unordered_set<int> s_told;
    if (s_told.insert(n).second) RT_LOGF(RT_TAG_MOD, "roster: %s: no picture for his own item %s (%s)\n", g_chars[static_cast<size_t>(n)].key.c_str(), ItemName(n), name.c_str());
    return false;
}
// 0x800CA93C(icons, item, name): the name of the sheet with the item's picture; returns its field.
void ItemPicture(CpuContext* ctx) {
    const int n = ItemPage(ctx->gpr[4]);
    const std::string name = HasItem(n) ? "roster\\" + g_chars[static_cast<size_t>(n)].tag + "\\item" : std::string();
    if (!name.empty() && ItemPictureThere(ctx, n, name)) {
        for (size_t i = 0; i <= name.size(); ++i) Memory::Write8(ctx->gpr[5] + static_cast<uint32_t>(i), static_cast<uint8_t>(name.c_str()[i]));
        ctx->gpr[3] = (ctx->gpr[4] - 1u) % 18u;
        return;
    }
    ItemEnter(ctx, 0x10u);
    Memory::Write32(ctx->gpr[1] + 0x14u, ctx->gpr[0]);
    ItemCompare(ctx, ctx->gpr[4] - 1u, 0xBBu);
    Memory::Write32(ctx->gpr[1] + 0xCu, ctx->gpr[31]);
    Memory::Write32(ctx->gpr[1] + 8u, ctx->gpr[30]);
    if (ctx->gpr[4] - 1u > 0xBBu) ctx->gpr[4] = 1;
    ctx->gpr[31] = 0x38E40000u;
    ctx->gpr[30] = ctx->gpr[4] - 1u;
    ctx->gpr[3] = ctx->gpr[5];
    ctx->gpr[6] = 0x8083C488u;
    ctx->gpr[0] = static_cast<uint32_t>(uint64_t{0x38E38E39u} * ctx->gpr[30] >> 32);
    ctx->gpr[4] = 0x8083C665u;
    ctx->gpr[5] = ctx->gpr[0] >> 2;
    ctx->cr &= ~0x02000000u;
    ItemCall(ctx, 0x800CA988u, 0x80823548u);
    ctx->gpr[3] = ctx->gpr[30] - static_cast<uint32_t>(uint64_t{0x38E38E39u} * ctx->gpr[30] >> 32 >> 2) * 18u;
    ctx->gpr[31] = Guest32(ctx->gpr[1] + 0xCu);
    ctx->gpr[30] = Guest32(ctx->gpr[1] + 8u);
    ItemLeave(ctx, 0x10u);
}

// 0x8012ED80(fighter, bit): sets one of his status bits. At a fighter's start 0x804B88D8 does it for the general's own item, worn by
// the player (0x800DAC08 by the number; for a fighter no player plays, by either of them): an extra character gets the mark of his
// own instead, and a 宗茂 whom the other player or nobody plays gets it from him who plays the general himself, not from an Azai.
enum class ItemGiven { kGame, kHis, kNone };
ItemGiven ItemWorn(CpuContext* ctx, uint32_t actor) {
    const uint32_t general = Guest32(actor + kFighterNumber), slot = Guest32(actor + kFighterSlot);
    const auto plays = [&](uint32_t s) { const int n = SlotPlays(s); return n >= 0 && static_cast<uint32_t>(g_chars[static_cast<size_t>(n)].base) == general ? n : -1; };
    if (slot < 2u) return plays(slot) < 0 ? ItemGiven::kGame : HasItem(plays(slot)) ? ItemGiven::kHis : ItemGiven::kNone;
    if (plays(0u) < 0 && plays(1u) < 0) return ItemGiven::kGame;
    const uint32_t mediator = Guest32(kMediatorPtr);
    for (uint32_t s = 0; s < (Call(ctx, 0x800ECE00u, {mediator}) != 0 ? 2u : 1u); ++s) {
        if (plays(s) < 0 && Guest32(mediator + kPlayerId + 4u * s) == general && Call(ctx, 0x800DAC08u, {Guest32(0x808F3460u), s, kItemFirst + general}) != 0) return ItemGiven::kGame;
    }
    return ItemGiven::kNone;
}
void ItemStatus(CpuContext* ctx) {
    const uint32_t actor = ctx->gpr[3], bit = ctx->gpr[4];
    if (bit == kItemStatus && static_cast<uint32_t>(ctx->lr) == 0x804B88DCu && OwnItemsOn()) {
        const ItemGiven given = ItemWorn(ctx, actor);
        if (given == ItemGiven::kHis) {
            const int n = SlotPlays(Guest32(actor + kFighterSlot));
            Memory::Write32(actor + kItemWord, Guest32(actor + kItemWord) | kItemMark);
            RT_LOGF(RT_TAG_MOD, "roster: player %u, %s, wears his own item %s%s\n", Guest32(actor + kFighterSlot) + 1u, g_chars[static_cast<size_t>(n)].key.c_str(),
                    ItemName(n), g_chars[static_cast<size_t>(n)].moves.worn == nullptr ? " (without any effect)" : "");
        }
        if (given != ItemGiven::kGame) return;
    }
    const uint32_t at = actor + 0xE80u + 4u * (bit >> 5);
    ctx->gpr[5] = actor + (bit >> 3 & 0x1FFFFFFCu);
    ctx->gpr[4] = Guest32(at);
    ctx->gpr[3] = 0x80000000u;
    ctx->gpr[0] = ctx->gpr[4] | 0x80000000u >> (bit & 31u);
    Memory::Write32(at, ctx->gpr[0]);
}

// The row of the own item, in the copy of the record that two places read: the shop's list (0x80171C2C, bit 0 open, bit 1 new) and
// the result page, which opens it (0x805319B0). For a character without an item it is closed there, and open here: nothing to do.
void ItemRow(int n, uint32_t from, uint32_t record) {
    if (n < 0 || HasItem(n) || !OwnItemsOn() || !Memory::Contains(record, kRecords[0].size)) return;
    const uint32_t row = Guest32(record + kItemRow);
    Memory::Write32(record + kItemRow, from == 0x80171C30u ? row & ~3u : row | 1u);
}
// The result page opens it also for a general whose item was found before (flag 0x13 of the item, asked at 0x80531A04 for player r31):
// that was the general's.
bool ItemFoundBefore(const CpuContext* ctx) {
    if (static_cast<uint32_t>(ctx->lr) != 0x80531A08u || !OwnItemsOn()) return false;
    const int n = SlotPlays(ctx->gpr[31]);
    return n >= 0 && ctx->gpr[5] == ItemOf(n);
}
