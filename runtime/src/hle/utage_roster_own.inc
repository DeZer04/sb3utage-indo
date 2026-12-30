// ---- own records: each player's level, equipment and progress when both slots carry one number (BASARA_ROSTER_PAIR) ----
// The save has one place per general. While a general and an extra character of his number play together (or two extra ones),
// each player gets a place of his own here, outside the game's memory, and the general's place in the save stands still. The
// game reads and writes a general's record only through the eight functions of kRecords and his flag bits through three; all
// eleven are native below. Which player a request means is not in the number: utage_roster_records.inc names the slot for
// every place that asks (tools/roster_records.py finds them and stops when one has no row). At a save, at the select screen
// and on the way back to the title the places go home: the general's to the save, an extra character's to the side file.
// What the table doesn't know, or what contradicts it, is never written into anybody's record: it is dropped, counted and
// named in the log. Without such a pair g_own.base is -1 and the eleven do exactly what the game's do.
#include "utage_roster_records.inc"

enum : int { kOwnGeneral = 2, kOwnNobody = 3 };  // whose, beside the player slots 0 and 1: the general's in the save; nobody's
struct OwnRecords {
    int base = -1;      // the number both players have; -1 = no pair, nothing below is in use
    Stash of[2];        // a player's own: n = the extra character, -1 = the general himself
    Stash still;        // the general's place in the save as it was when the pair came in
    int working[4] = {kOwnGeneral, kOwnGeneral, kOwnGeneral, kOwnGeneral};  // whose record the working copy holds, per kind
};
OwnRecords g_own;
int g_ownAsk = -1;  // a player slot while the roster's own code calls a function of the game that asks for records ...
const CpuContext* g_ownAskBy = nullptr;  // ... on this thread
struct OwnFaults {
    uint32_t dropped = 0, unknown = 0;
    std::vector<uint32_t> places;
} g_ownFaults;
std::array<uint8_t, std::size(kRecordRows)> g_ownRowSeen{};  // a bit for each it was found to be

const char* OwnName(int who) {
    if (who == kOwnGeneral) return "the general in the save";
    if (who < 0 || who > 1) return "nobody";
    static char s_text[2][64];
    std::snprintf(s_text[who], sizeof(s_text[who]), "player %d (%s)", who + 1,
                  g_own.of[who].n >= 0 ? g_chars[static_cast<size_t>(g_own.of[who].n)].key.c_str() : "the general");
    return s_text[who];
}

// The general himself: the player who plays him, else his place in the save.
int OwnOfGeneral() {
    for (int s = 0; s < 2; ++s) {
        if (g_own.of[s].n < 0) return s;
    }
    return kOwnGeneral;
}

void OwnFault(uint32_t place, bool dropped, const char* what) {
    ++(dropped ? g_ownFaults.dropped : g_ownFaults.unknown);
    std::vector<uint32_t>& p = g_ownFaults.places;
    if (p.size() >= 32 || std::find(p.begin(), p.end(), place) != p.end()) return;
    p.push_back(place);
    RT_LOGF(RT_TAG_MOD, "roster: own records: FAULT at %08X: %s%s\n", place, what, dropped ? "; the write is dropped" : "");
}
void OwnFaultSummary(const char* when) {
    if (g_ownFaults.dropped == 0 && g_ownFaults.unknown == 0) return;
    std::string places;
    char one[12];
    for (const uint32_t p : g_ownFaults.places) {
        std::snprintf(one, sizeof(one), " %08X", p);
        places += one;
    }
    RT_LOGF(RT_TAG_MOD, "roster: own records (%s): %u writes dropped, %u other faults so far, places%s\n", when, g_ownFaults.dropped,
            g_ownFaults.unknown, places.c_str());
}

template <class T, size_t N, class Key>
const T* OwnFind(const T (&table)[N], uint32_t key, Key of) {
    const T* it = std::lower_bound(std::begin(table), std::end(table), key, [&](const T& t, uint32_t k) { return of(t) < k; });
    return it != std::end(table) && of(*it) == key ? it : nullptr;
}

// The translated code leaves out the return address for a function that never reads it (CalleeIgnoresLinkRegister), and none of the
// record functions does. A full translate knows the native ones and keeps it; the shards alone don't, and then an old address
// would name a wrong place. The call at the place tells: it has to lead to the function that was asked.
bool OwnOldAddress(uint32_t place, uint32_t asked) {
    if (asked == 0 || !Memory::Contains(place, 4u)) return false;
    const uint32_t call = Guest32(place);
    if ((call & 0xFC000003u) != 0x48000001u) return false;  // through a pointer: can't be told
    const uint32_t target = place + ((call & 0x03FFFFFCu) ^ 0x02000000u) - 0x02000000u;
    return target != asked && std::find(std::begin(kRecordTails), std::end(kRecordTails), target) == std::end(kRecordTails);
}

// The row of the place a request comes from. Inside a function the number only goes through it is the row of that function's
// caller, whose registers are read back from the stack frames in between (kRecordFrames says where each function keeps them).
// A translated function holds the guest's registers in its own variables and writes back, before a call, only those the called
// one can read. So a register that no function in between keeps may be anybody's leftover here (2026-12-26: 34 rows named such
// a one; the interpreter of the offline proofs has them all). For those kRecordCures says where the player is instead: on the
// stack of the place (kFrame), or in the argument the function in between was given and keeps in a register of its own (kArg,
// RecordInner::arg). tools/roster_registers.py checks every row against the translated code. What a fighter wears counts in
// the battle, so a co-op session goes on as before until the next kSimVersion. BASARA_ROSTER_CURES=0: off.
struct OwnAsk {
    uint32_t reg[32] = {};
    uint32_t sp = 0;            // at the place
    uint32_t arg = 0xFFFFFFFFu;  // the player the function in between was asked for
};
const RecordRow* OwnRow(const CpuContext* ctx, uint32_t& place, OwnAsk& ask) {
    uint32_t(&reg)[32] = ask.reg;
    uint32_t& sp = ask.sp;
    sp = static_cast<uint32_t>(ctx->gpr[1]);
    for (int i = 0; i < 32; ++i) reg[i] = static_cast<uint32_t>(ctx->gpr[i]);
    place = static_cast<uint32_t>(ctx->lr) - 4u;
    for (int depth = 0; depth < 8; ++depth) {
        const RecordRow* row = OwnFind(kRecordRows, place, [](const RecordRow& r) { return r.place; });
        if (row != nullptr) return row;
        const RecordInner* inner = OwnFind(kRecordInner, place, [](const RecordInner& i) { return i.place; });
        const RecordFrame* frame = inner == nullptr ? nullptr : OwnFind(kRecordFrames, inner->function, [](const RecordFrame& f) { return f.function; });
        if (frame == nullptr || !Memory::Contains(sp, frame->size + 8u) || Guest32(sp) != sp + frame->size) return nullptr;
        if (inner->arg != 0) ask.arg = reg[inner->arg];
        for (uint32_t i = frame->first; i < 32u; ++i) reg[i] = Guest32(sp + frame->at + 4u * (i - frame->first));
        place = Guest32(sp + frame->size + 4u) - 4u;
        sp += frame->size;
    }
    return nullptr;
}
const RecordCure* OwnCure(const RecordRow& row) {
    static const bool s_off = [] {
        const char* v = std::getenv("BASARA_ROSTER_CURES");
        return v != nullptr && std::strcmp(v, "0") == 0;
    }();
    return s_off || !NetplayCompat::CourseMayDiffer() ? nullptr : OwnFind(kRecordCures, row.place, [](const RecordCure& c) { return c.place; });
}
// BASARA_ROSTER_FILELOG=1 (tests): how often the register was somebody else's than the player it is, by place.
bool OwnSlotOf(const RecordRow& row, const OwnAsk& ask, uint32_t& slot, bool cured);
void OwnCureLog(const RecordRow& row, const OwnAsk& ask, uint32_t slot) {
    static std::map<uint32_t, std::array<uint32_t, 2>> s_seen;  // place -> asked, wrong
    uint32_t old = 0;
    OwnSlotOf(row, ask, old, false);
    auto& [asked, wrong] = s_seen[row.place];
    ++asked;
    if (std::min(old, 2u) == std::min(slot, 2u)) return;
    if (++wrong <= 3 || (wrong & (wrong - 1)) == 0) {
        RT_LOGF(RT_TAG_MOD, "roster: record row %08X: its register said %s, it is %s (%u of %u times wrong)\n", row.place,
                old == 0 ? "player 1" : old == 1 ? "player 2" : "nobody", slot == 0 ? "player 1" : slot == 1 ? "player 2" : "nobody", wrong, asked);
    }
}
// The player slot such a row names (above 1: a fighter no player plays); false: the row names none.
bool OwnSlotOf(const RecordRow& row, const OwnAsk& ask, uint32_t& slot, bool cured = true) {
    if (const RecordCure* cure = cured ? OwnCure(row) : nullptr; cure != nullptr) {
        slot = cure->who == kArg ? ask.arg : 0xFFFFFFFFu;
        if (cure->who == kFrame) {
            const uint32_t frame = ask.sp + static_cast<uint32_t>(cure->frame);
            const uint32_t at = Memory::Contains(frame, 4u) ? Guest32(frame) + static_cast<uint32_t>(cure->field) : 0u;
            if (Memory::Contains(at, 4u)) slot = Guest32(at);
        }
        static const bool s_told = EnvOn("BASARA_ROSTER_FILELOG");
        if (s_told) OwnCureLog(row, ask, slot);
    } else if (row.who == kSlot) {
        slot = row.reg;
    } else if (row.who == kReg) {
        slot = ask.reg[row.reg];
    } else if (row.who == kField) {
        const uint32_t at = ask.reg[row.reg];
        slot = 0xFFFFFFFFu;
        if (Memory::Contains(at + static_cast<uint32_t>(row.offset), 4u)) {
            slot = Guest32(at + static_cast<uint32_t>(row.offset));
            if (row.other != row.offset) slot |= Guest32(at + static_cast<uint32_t>(row.other));
        }
    } else {
        return false;
    }
    // the header of the equipment page (0x802A285C, r4 = whose page) says 2 for the partner of Tag Mode
    if (slot == 2u && g_tag && row.place >= 0x802A2A34u && row.place <= 0x802A2AE8u) slot = 1u;
    return true;
}

// Who asks. `quiet`: a question of the roster's own code, no fault when there is no answer.
// Returns a player slot, kOwnGeneral or kOwnNobody.
// `asked`: the function of the game that was called, for the check above; 0 = none.
int OwnWho(const CpuContext* ctx, uint32_t id, bool write, uint32_t& place, bool quiet = false, uint32_t asked = 0) {
    place = static_cast<uint32_t>(ctx->lr) - 4u;
    if (g_ownAsk >= 0 && ctx == g_ownAskBy) return g_ownAsk;
    const uint32_t first = place;
    if (OwnOldAddress(place, asked)) {
        OwnFault(place, write, "an old return address: this program needs a full translate");
        return write ? kOwnNobody : OwnOfGeneral();
    }
    OwnAsk ask;
    const RecordRow* row = OwnRow(ctx, place, ask);
    if (row == nullptr) {
        if (quiet) return kOwnNobody;
        char text[96];
        std::snprintf(text, sizeof(text), "no row for this place (asked at %08X)", first);
        OwnFault(place, write, text);
        return write ? kOwnNobody : OwnOfGeneral();
    }
    int who = kOwnNobody;
    uint32_t slot = 0;
    switch (row->who) {
        case kRun: break;  // a run's record is player 1's, in the game too
        case kBase: case kPick: who = OwnOfGeneral(); break;
        case kOpen: who = write ? kOwnNobody : kOwnGeneral; break;
        default: OwnSlotOf(*row, ask, slot); break;
    }
    if (row->who == kRun || row->who == kSlot || row->who == kReg || row->who == kField) {
        const uint32_t mediator = Guest32(kMediatorPtr);
        if (slot > 1u) {
            who = write ? kOwnNobody : kOwnGeneral;  // a fighter no player plays: the general's numbers, and never a write
            if (write && !quiet) OwnFault(place, true, "a write for somebody no player plays");
        } else if (mediator == 0 || Guest32(mediator + kPlayerId + 4u * slot) != id) {
            who = write ? kOwnNobody : kOwnGeneral;  // the table's slot plays another general: the row is wrong here
            char text[112];
            std::snprintf(text, sizeof(text), "asks for general %u as player %u, who plays %u", id, slot + 1u,
                          mediator != 0 ? Guest32(mediator + kPlayerId + 4u * slot) : 0u);
            if (!quiet) OwnFault(place, write, text);
        } else {
            who = static_cast<int>(slot);
        }
    }
    // The general as he is now: with the player who plays him, only between two extra characters in the save.
    if (who == kOwnGeneral) who = OwnOfGeneral();
    if (quiet) return who;
    if (row->who == kOpen && write) OwnFault(place, true, "a write from a place whose player isn't known");
    uint8_t& seen = g_ownRowSeen[static_cast<size_t>(row - kRecordRows)];
    if (const uint8_t bit = static_cast<uint8_t>(1u << who); (seen & bit) == 0) {
        seen |= bit;
        RT_LOGF(RT_TAG_MOD, "roster: record row %08X: %s, %s\n", place, OwnName(who), write ? "written" : "read");
    }
    return who;
}

size_t OwnAt(uint32_t kind) {  // where a kind's record begins in Stash::records
    size_t at = 0;
    for (uint32_t k = 0; k < kind; ++k) at += kRecords[k].size;
    return at;
}
uint32_t OwnWord(const Stash& s, uint32_t kind, uint32_t at) {
    const size_t p = OwnAt(kind) + at;
    if (p + 4 > s.records.size()) return 0;
    return uint32_t(s.records[p]) << 24 | uint32_t(s.records[p + 1]) << 16 | uint32_t(s.records[p + 2]) << 8 | s.records[p + 3];
}

// The general's place changed by one who may (all generals in a row, a new game): that is how it stands from now on.
void OwnStillAgain(const char* why, uint32_t place) {
    const uint32_t save = Guest32(kSavePtr);
    ReadPlace(save, g_own.base, g_own.still.records, g_own.still.bits, save + kFlagWords);
    static int s_seen = 0;
    if (++s_seen <= 20) RT_LOGF(RT_TAG_MOD, "roster: own records: the general's place in the save is written by %08X (%s)\n", place, why);
}

// A 固有奥義 just learned on the result pages is worn at once by one who wore none (0x804DDE20). For two players with one number the
// game enters it for both, in the record (kRecordRows: here it is his alone) and in what each wears now (sMediator +0x250 + 4 *
// slot, 0x800ECCEC): the other one of a pair gets his back.
struct OtherWears {
    int slot = -1;
    uint32_t move = 0;
} g_otherWears;
void OwnLearnedAtOnce(uint32_t place, int who) {
    const uint32_t mediator = Guest32(kMediatorPtr);
    if (place != 0x80000000u + 0x4DE564u || who < 0 || who > 1 || mediator == 0) return;  // the first of the two calls
    g_otherWears = {who ^ 1, Guest32(mediator + 0x250u + 4u * static_cast<uint32_t>(who ^ 1))};
}
void OwnWearsFrame() {
    const uint32_t mediator = Guest32(kMediatorPtr);
    if (g_otherWears.slot < 0 || mediator == 0) return;
    const uint32_t at = mediator + 0x250u + 4u * static_cast<uint32_t>(g_otherWears.slot);
    RT_LOGF(RT_TAG_MOD, "roster: own records: player %d learned a 固有奥義 and wears it; player %d keeps his own (%d, not %d)\n", (g_otherWears.slot ^ 1) + 1,
            g_otherWears.slot + 1, static_cast<int>(g_otherWears.move), static_cast<int>(Guest32(at)));
    Memory::Write32(at, g_otherWears.move);
    g_otherWears.slot = -1;
}

// The eight record functions: get(save r3, number r4, where to r5) and set(save, number, from where) work out the place of the
// record and go on in the copier of its kind (to r3, from r4), which leaves out the class word at +0.
void OwnRecordCall(CpuContext* ctx, uint32_t kind, bool set, void (*copier)(CpuContext*)) {
    if (!set && VersusRecord(ctx, kind, copier)) return;  // 決戦's select asks about an extra character
    const uint32_t save = static_cast<uint32_t>(ctx->gpr[3]), id = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t other = static_cast<uint32_t>(ctx->gpr[5]), size = kRecords[kind].size;
    const uint32_t record = save + kRecords[kind].offset + id * size;
    int who = kOwnGeneral;
    uint32_t place = 0;
    const bool alone = kind == 1u && !set && TagDoor(ctx, save, id);
    struct NoTag {  // refused at the door: what the game reads of the outfit now says no Tag Mode
        const uint32_t at;
        ~NoTag() {
            if (at != 0) Memory::Write32(at, 0u);
        }
    } noTag{alone ? other + 0x1D4u : 0u};
    struct NoNumber {  // a row of the companions with the partner's number, but another person: what the game reads now is nobody's number
        const uint32_t at;
        ~NoNumber() {
            if (at != 0) Memory::Write32(at, 0xFFFFFFFEu);
        }
    } noNumber{kind == 1u && !set && AnotherRow(ctx, save, id) ? other + 0x1D8u : 0u};
    const bool pair = g_own.base >= 0 && id == static_cast<uint32_t>(g_own.base) && save == Guest32(kSavePtr);
    const bool working = pair && other == record + kWorkingDelta;
    static constexpr uint32_t kFunction[4][2] = {{0x8010D978u, 0x8010D990u}, {0x8010D9A8u, 0x8010D9C0u},
                                                 {0x8010DF18u, 0x8010DF30u}, {0x8010DFACu, 0x8010DFC4u}};
    if (pair) {
        who = OwnWho(ctx, id, set, place, false, kFunction[kind][set ? 1 : 0]);
        if (set && who != kOwnNobody && working && g_own.working[kind] != who) {
            OwnFault(place, true, "the working copy holds another's record");
            who = kOwnNobody;
        }
        if (who == kOwnNobody) return;
        if (set) OwnLearnedAtOnce(place, who);
    }
    if (who == kOwnGeneral) {
        uint32_t slot = 2u;  // an extra character's records in the general's place: who earns something there
        if (set && !pair && !g_stash.empty() && save == Guest32(kSavePtr) && !OwnOldAddress(static_cast<uint32_t>(ctx->lr) - 4u, kFunction[kind][1])) {
            OwnAsk ask;
            const RecordRow* row = OwnRow(ctx, place, ask);
            if (row == nullptr || !OwnSlotOf(*row, ask, slot)) slot = 2u;
        }
        ctx->gpr[3] = set ? record : other;
        ctx->gpr[4] = set ? other : record;
        copier(ctx);
        if (slot < 2u) GuardEarned(save, id, slot);
        if (pair && set) OwnStillAgain("a known place", place);
        if (working) g_own.working[kind] = who;
        return;
    }
    // through the game's own copier, so exactly what it copies is copied
    std::vector<uint8_t>& mine = g_own.of[who].records;
    const size_t at = OwnAt(kind);
    StackBytes room(ctx, size);
    for (uint32_t i = 0; i < size; ++i) Memory::Write8(room.at + i, mine[at + i]);
    ctx->gpr[3] = set ? room.at : other;
    ctx->gpr[4] = set ? other : room.at;
    copier(ctx);
    if (set) {
        for (uint32_t i = 0; i < size; ++i) mine[at + i] = Guest8(room.at + i);
    }
    if (working) g_own.working[kind] = who;
}

// The functions that work out health, attack and the like (0x8010AC80, 0x8010AEE0, 0x8010B18C, 0x8010B430) read the working copy
// of the player record as the last one left it, right after they asked for the general's parameters: whoever they are asked for
// has to be in it by then. Called at that request.
constexpr uint32_t kStatParamLr[] = {0x8010ACF8u, 0x8010AF48u, 0x8010B1F4u, 0x8010B498u};
void OwnStatParam(const CpuContext* ctx) {
    if (g_own.base < 0 || std::find(std::begin(kStatParamLr), std::end(kStatParamLr), static_cast<uint32_t>(ctx->lr)) == std::end(kStatParamLr)) return;
    const uint32_t save = Guest32(kSavePtr), id = static_cast<uint32_t>(g_own.base);
    const uint32_t record = save + kRecords[0].offset + kWorkingDelta + id * kRecords[0].size;
    // the first keeps the address of the working record, the others the number
    if (static_cast<uint32_t>(ctx->lr) == kStatParamLr[0] ? static_cast<uint32_t>(ctx->gpr[31]) != record : static_cast<uint32_t>(ctx->gpr[29]) != id) return;
    uint32_t place = 0;
    const int who = OwnWho(ctx, id, false, place);
    if (g_own.working[0] == who) return;
    const std::vector<uint8_t>& from = who == kOwnGeneral ? g_own.still.records : g_own.of[who].records;
    for (uint32_t i = 4; i < kRecords[0].size; ++i) Memory::Write8(record + i, from[i]);
    g_own.working[0] = who;
}

// The three flag functions (save r3, group r4, bit r5, r6 = the game data meant, 0 = the save's), as 0x8010A41C, 0x8010A564 and
// 0x8010A6A4: 0x8010E404 brings the working copy of the save's game data up to date, a change goes back with 0x8010D958.
enum class OwnFlag { kGet, kSet, kClear };
void OwnFlagCall(CpuContext* ctx, OwnFlag op) {
    constexpr uint32_t kFirstWord = 0x8083E260u, kWords = 0x8083E2D4u, kGroups = 0x1Du;
    const uint32_t save = static_cast<uint32_t>(ctx->gpr[3]), group = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t bit = static_cast<uint32_t>(ctx->gpr[5]), data = static_cast<uint32_t>(ctx->gpr[6]);
    if (group >= kGroups) {
        if (op == OwnFlag::kGet) ctx->gpr[3] = 0;
        return;
    }
    if (op == OwnFlag::kGet && data == 0 && save == Guest32(kSavePtr)) {  // 決戦's select asks about an extra character
        if (const int answer = VersusFlag(ctx, group, bit); answer >= 0) {
            ctx->gpr[3] = static_cast<uint32_t>(answer);
            return;
        }
        if (const int answer = SelectFlag(ctx, group, bit); answer >= 0) {  // the common select draws an extra character
            ctx->gpr[3] = static_cast<uint32_t>(answer);
            return;
        }
    }
    bool generals = false;  // a change of the general's own bit in the save, between two extra characters
    if (g_own.base >= 0 && data == 0 && save == Guest32(kSavePtr)) {
        size_t at = 0;
        for (const FlagRange& f : kFlagRanges) {
            if (f.group != group) {
                at += f.per;
                continue;
            }
            if (bit / f.per != static_cast<uint32_t>(g_own.base)) break;
            uint32_t place = 0;
            const int who = OwnWho(ctx, static_cast<uint32_t>(g_own.base), op != OwnFlag::kGet, place, false,
                                    op == OwnFlag::kGet ? 0x8010A41Cu : op == OwnFlag::kSet ? 0x8010A564u : 0x8010A6A4u);
            if (who == kOwnNobody) return;
            if (who == kOwnGeneral) {  // as the game does, below
                generals = op != OwnFlag::kGet;
                break;
            }
            uint32_t& mine = g_own.of[who].bits[at + bit % f.per];
            if (op == OwnFlag::kGet) {
                Call(ctx, 0x8010E404u, {save, 0u});
                ctx->gpr[3] = mine != 0 ? 1u : 0u;
            } else {
                mine = op == OwnFlag::kSet ? 1u : 0u;
            }
            return;
        }
    }
    const uint32_t word = bit >> 5, mask = 1u << (bit & 31u);
    const uint32_t from = op == OwnFlag::kGet || word < Guest32(kWords + 4u * group) ? (data != 0 ? data : Call(ctx, 0x8010E404u, {save, 0u})) : 0u;
    if (word >= Guest32(kWords + 4u * group)) {
        if (op == OwnFlag::kGet) ctx->gpr[3] = 0;
        return;
    }
    const uint32_t at = from + 0x1C0u + 4u * (Guest32(kFirstWord + 4u * group) + word), was = Guest32(at);
    if (op == OwnFlag::kGet) {
        ctx->gpr[3] = (was & mask) != 0 ? 1u : 0u;
        return;
    }
    Memory::Write32(at, op == OwnFlag::kSet ? was | mask : was & ~mask);
    if (data == 0) Call(ctx, 0x8010D958u, {save, from});
    if (generals) OwnStillAgain("a known place", static_cast<uint32_t>(ctx->lr) - 4u);
}

void OwnGuard(const char* when);
// Unlock All (cheats.cpp) opens a bit of every general in the save: wanted, so it stays with the general, and the extra characters get
// what was opened as well (alone they have it from the place). Asked before it writes and after.
void OwnOpened(bool after) {
    if (g_own.base < 0) return;
    if (!after) return OwnGuard("before Unlock All");
    const std::vector<uint32_t> was = g_own.still.bits;
    std::vector<uint8_t> records;
    std::vector<uint32_t> bits;
    ReadPlace(Guest32(kSavePtr), g_own.base, records, bits, Guest32(kSavePtr) + kFlagWords);
    if (bits == was) return;
    OwnStillAgain("Unlock All", 0);
    for (Stash& s : g_own.of) {
        for (size_t i = 0; s.n >= 0 && i < s.bits.size(); ++i) {
            if (bits[i] != 0 && was[i] == 0) s.bits[i] = 1u;
        }
    }
}

// The guard: nothing but the known places may have changed the general's place in the save while the pair plays. If something
// did, it is put back as it was.
void OwnGuard(const char* when) {
    const uint32_t save = Guest32(kSavePtr);
    if (g_own.base < 0 || save == 0) return;
    std::vector<uint8_t> records;
    std::vector<uint32_t> bits;
    ReadPlace(save, g_own.base, records, bits, save + kFlagWords);
    if (records == g_own.still.records && bits == g_own.still.bits) return;
    std::string where;
    char one[24];
    for (size_t i = 0, n = 0; i < records.size() && n < 12; ++i) {
        if (records[i] == g_own.still.records[i]) continue;
        std::snprintf(one, sizeof(one), " +%zX:%02X>%02X", i, g_own.still.records[i], records[i]);
        where += one;
        ++n;
    }
    for (size_t i = 0, n = 0; i < bits.size() && n < 12; ++i) {
        if (bits[i] == g_own.still.bits[i]) continue;
        std::snprintf(one, sizeof(one), " bit%zu:%u>%u", i, g_own.still.bits[i], bits[i]);
        where += one;
        ++n;
    }
    WritePlace(save, g_own.base, g_own.still.records, g_own.still.bits, save + kFlagWords);
    char text[320];
    std::snprintf(text, sizeof(text), "the general's place in the save was changed past the table (%s):%s; put back", when, where.c_str());
    OwnFault(0, true, text);
}

std::string OwnLine(const Stash& s) {
    std::string weapons;
    char one[40];
    for (uint32_t k = 0; k < 7; ++k) {
        const size_t w = OwnAt(1) + 0x24u * k;
        if (s.records[w + 8] == 0) continue;
        std::snprintf(one, sizeof(one), " %u:Lv%u", k, s.records[w + 0xB]);
        weapons += one;
    }
    char text[256];
    std::snprintf(text, sizeof(text), "level %u, exp %u, weapon worn %u / %u, owned%s", OwnWord(s, 0, 4), OwnWord(s, 0, 8),
                  OwnWord(s, 1, 0x1DCu), OwnWord(s, 1, 0x2BCu), weapons.c_str());
    return text;
}

// The pair comes in: a place each. The extra characters must be out of the general's place (SwapOutAll). `again`: the two are in
// play already, what is loaded is theirs.
void OwnIn(int base, bool again = false) {
    const uint32_t save = Guest32(kSavePtr);
    if (save == 0 || !g_stash.empty()) return;
    g_own = {};
    g_own.still.base = base;
    ReadPlace(save, base, g_own.still.records, g_own.still.bits, save + kFlagWords);
    GuardGeneral(g_own.still.records, g_own.still.bits, base, "a pair comes in");
    WritePlace(save, base, g_own.still.records, g_own.still.bits, save + kFlagWords);  // (his mark)
    for (int slot = 0; slot < 2; ++slot) {
        Stash& s = g_own.of[slot];
        s = g_own.still;
        s.n = g_pick[slot];
        if (s.n < 0) continue;
        std::vector<uint8_t> records;
        std::vector<uint32_t> bits;
        GuardEntry(s.n, "a pair comes in");
        RecordsFor(s, records, bits);
        GuardTaken(records, s.n, base, &s, "a pair comes in");
        s.records = std::move(records);
        s.bits = std::move(bits);
    }
    g_own.base = base;
    WritePlace(save + kWorkingDelta, base, g_own.still.records, g_own.still.bits, save + kWorkingDelta + kFlagWords);
    std::fill(std::begin(g_own.working), std::end(g_own.working), OwnOfGeneral());
    for (int slot = 0; slot < 2; ++slot) {
        RT_LOGF(RT_TAG_MOD, "roster: own records in: %s, general %d: %s\n", OwnName(slot), base, OwnLine(g_own.of[slot]).c_str());
    }
    if (!again) PairMenusLoaded();
}

// Home: an extra character's into the side file's entry; returned are the general's for his place. Only when the last guard has
// nothing against any of them; else nothing is packed and the general's last good ones come back.
GuardPlace OwnHome(const char* why) {
    const int general = OwnOfGeneral();
    const Stash& s = general == kOwnGeneral ? g_own.still : g_own.of[general];
    std::string fault = GuardCheck(s.records, -1, g_own.base, nullptr);
    for (const Stash& p : g_own.of) {
        if (p.n >= 0 && fault.empty()) fault = GuardCheck(p.records, p.n, g_own.base, &p);
    }
    if (!fault.empty()) {
        GuardFault(why, fault);
        const auto good = g_guardGeneral.find(g_own.base);
        return good != g_guardGeneral.end() ? good->second : GuardPlace{g_own.still.records, g_own.still.bits};
    }
    for (const Stash& p : g_own.of) {
        if (p.n < 0) continue;
        Pack(p, p.records, p.bits);
        GuardWritten(p.records, p.n, g_own.base, &p);
    }
    GuardWritten(s.records, -1, g_own.base, nullptr);
    g_guardGeneral[g_own.base] = {s.records, s.bits};
    return {s.records, s.bits};
}
void OwnGeneralInto(uint32_t object, const GuardPlace& his) { WritePlace(object, g_own.base, his.records, his.bits, object + kFlagWords); }
// A save of the game: what is written is the working copy, just made from the save's records.
void OwnAtSave(uint32_t save) {
    OwnGuard("a save");
    OwnGeneralInto(save + kWorkingDelta, OwnHome("a save"));
    std::fill(std::begin(g_own.working), std::end(g_own.working), OwnOfGeneral());
    for (int slot = 0; slot < 2; ++slot) {
        RT_LOGF(RT_TAG_MOD, "roster: a save with own records: %s, general %d: %s\n", OwnName(slot), g_own.base, OwnLine(g_own.of[slot]).c_str());
    }
    OwnFaultSummary("a save");
}
void OwnOut(const char* why) {
    if (g_own.base < 0) return;
    const uint32_t save = Guest32(kSavePtr);
    if (save != 0) {
        OwnGuard(why);
        const GuardPlace his = OwnHome(why);
        OwnGeneralInto(save, his);
        OwnGeneralInto(save + kWorkingDelta, his);
    }
    for (int slot = 0; slot < 2; ++slot) {
        RT_LOGF(RT_TAG_MOD, "roster: own records home (%s): %s, general %d: %s\n", why, OwnName(slot), g_own.base, OwnLine(g_own.of[slot]).c_str());
    }
    OwnFaultSummary(why);
    g_own = {};
    KeepNewMarks();
    g_keepNew.fill(false);
    g_sideUnsaved = true;
    if (!SideWithSave()) WriteSide();
    SideAgain();
}

// Records for the picks: a place each for a pair, else each extra character into his base's place (one per base).
void RecordsIn(bool again = false) {
    SideAgain();
    const int pair = PairBase();
    if (pair >= 0) {
        OwnIn(pair, again);
        return;
    }
    bool baseUsed[kBaseCount] = {};
    for (int slot = 0; slot < 2; ++slot) {
        const int n = g_pick[slot];
        if (n < 0 || baseUsed[g_chars[n].base]) continue;
        // the place is player 1's own while he plays the general himself: never another's records into it
        if (!OldFault() && slot == 1 && g_pick[0] < 0 && Guest32(kMediatorPtr) != 0 &&
            Guest32(Guest32(kMediatorPtr) + kPlayerId) == static_cast<uint32_t>(g_chars[n].base)) {
            static int s_seen = 0;
            if (++s_seen <= 5) {
                RT_LOGF(RT_TAG_MOD, "roster: own records: %s stays out: player 1 plays general %d himself\n", g_chars[n].key.c_str(), g_chars[n].base);
            }
            continue;
        }
        baseUsed[g_chars[n].base] = true;
        SwapIn(n);
    }
}
void RecordsOut(const char* why) {
    OwnOut(why);
    SwapOutAll(why);
}

// All a pair keeps in this program's own memory as one number, 0 without a pair. A co-op session compares the devices' guest
// memory, where the two's records are not: netplay_session.cpp puts this into every frame's comparison. Characters by their
// names: a number in the list may differ from device to device, what it stands for may not.
uint64_t OwnPrint() {
    if (g_own.base < 0) return 0;
    XXH3_state_t* state = XXH3_createState();
    XXH3_64bits_reset(state);
    const auto add = [&](const void* data, size_t size) {
        const uint64_t length = size;
        XXH3_64bits_update(state, &length, sizeof(length));
        if (size != 0) XXH3_64bits_update(state, data, size);
    };
    const auto name = [&](int n) {
        const std::string key = n >= 0 ? g_chars[static_cast<size_t>(n)].key : std::string("-");
        add(key.data(), key.size());
    };
    add(&g_own.base, sizeof(g_own.base));
    for (const int n : {g_pick[0], g_pick[1]}) name(n);
    for (const Stash* s : {&g_own.of[0], &g_own.of[1], &g_own.still}) {
        name(s->n);
        add(s->records.data(), s->records.size());
        add(s->bits.data(), s->bits.size() * sizeof(uint32_t));
        const uint8_t shown = s->levelShown ? 1 : 0;
        add(&shown, 1);
        add(s->realLevelExp, sizeof(s->realLevelExp));
    }
    add(g_own.working, sizeof(g_own.working));
    const uint64_t print = XXH3_64bits_digest(state);
    XXH3_freeState(state);
    return print != 0 ? print : 1u;
}

// BASARA_ROSTER_TEST_DIFFER=<frames> (co-op tests, on one of the devices): that long after a pair came in, one bit of player
// 2's own record changes here only. Both devices have to say that they are out of sync.
void OwnTestDiffer() {
    static const uint32_t s_after = [] {
        const char* v = std::getenv("BASARA_ROSTER_TEST_DIFFER");
        return v != nullptr ? static_cast<uint32_t>(std::strtoul(v, nullptr, 10)) : 0u;
    }();
    static uint32_t s_frames = 0;
    if (s_after == 0 || g_own.of[1].records.empty() || ++s_frames != s_after) return;
    g_own.of[1].records[8 + 3] ^= 1u;  // the lowest bit of his experience
    RT_LOGF(RT_TAG_MOD, "roster: own records: TEST: one bit of player 2's record changed on this device\n");
}

// A loaded state: its records are the last good ones from here on. One made by an app without the marks gets them now; a mark that
// is there stays, so a state made after a fault stays one.
void GuardAfterState() {
    g_guardGood.clear();
    g_guardGeneral.clear();
    const uint32_t save = Guest32(kSavePtr);
    const auto take = [](std::vector<uint8_t>& records, int n, int base, const Stash* s) {
        if (records.size() != RecordBytes()) return;
        if (!GuardMarked(GuardMarkOf(records))) GuardStamp(records, GuardKey(n, base));
        g_guardGood[GuardKey(n, base)] = GuardProgress(records, s);
    };
    for (Stash& s : g_stash) {
        std::vector<uint8_t> records;
        std::vector<uint32_t> bits;
        ReadPlace(save, s.base, records, bits, save + kFlagWords);
        take(records, s.n, s.base, &s);
        WritePlace(save, s.base, records, bits, save + kFlagWords);
        take(s.records, -1, s.base, nullptr);
        g_guardGeneral[s.base] = {s.records, s.bits};
    }
    if (g_own.base < 0) return;
    take(g_own.still.records, -1, g_own.base, nullptr);
    WritePlace(save, g_own.base, g_own.still.records, g_own.still.bits, save + kFlagWords);
    for (Stash& s : g_own.of) take(s.records, s.n, g_own.base, &s);
    const int general = OwnOfGeneral();
    const Stash& his = general == kOwnGeneral ? g_own.still : g_own.of[general];
    g_guardGeneral[g_own.base] = {his.records, his.bits};
}

// Each frame head: whether the records still fit the picks (player 2 joined or left at the preparation menu). In a battle they
// stay whatever the picks say: both fighters go on till its end.
void OwnFrame() {
    const int pair = PairBase();
    if (g_own.base >= 0) {
        if (g_frameNo % 60u == 0) OwnGuard("in play");
        OwnWearsFrame();
        OwnTestDiffer();
        if (pair == g_own.base && g_own.of[0].n == g_pick[0] && g_own.of[1].n == g_pick[1]) return;
        const uint32_t dti = ObjectDti(TopArea());
        if (dti == kDtiMission || dti == kDtiMissionQuest) {
            static uint32_t s_seen = 0;
            if (s_seen++ < 5) RT_LOGF(RT_TAG_MOD, "roster: own records: the picks changed inside a battle (pair %d); the records stay\n", pair);
            return;
        }
        OwnOut("no pair any more");
    } else if (pair >= 0 && !g_stash.empty()) {
        SwapOutAll("a pair");
    }
}

// The character a request for the number `id` means while a pair plays: his number in g_chars, kPlaysBase = the general himself,
// -1 = not told (or no pair).
int PairAsks(const CpuContext* ctx, uint32_t id, uint32_t* where = nullptr) {
    if (ctx == nullptr || g_own.base < 0 || id != static_cast<uint32_t>(g_own.base)) return -1;
    uint32_t local = 0;
    uint32_t& place = where != nullptr ? *where : local;
    const int who = OwnWho(ctx, id, false, place, true);
    if (who == 0 || who == 1) return g_own.of[who].n >= 0 ? g_own.of[who].n : kPlaysBase;
    return -1;
}

// The same without a pair, for the number of a picked character: the fighter a request is for may be a general no player plays
// (the enemy 宗茂 against an extra character with his number).
int AloneAsks(const CpuContext* ctx, uint32_t id, uint32_t* where = nullptr) {
    const bool his = ctx != nullptr && g_own.base < 0 &&
                     std::any_of(std::begin(g_pick), std::end(g_pick), [&](int n) { return n >= 0 && static_cast<uint32_t>(g_chars[static_cast<size_t>(n)].base) == id; });
    OwnAsk ask;
    uint32_t local = 0, slot = 0;
    uint32_t& place = where != nullptr ? *where : local;
    const RecordRow* row = his ? OwnRow(ctx, place, ask) : nullptr;
    if (row == nullptr || !OwnSlotOf(*row, ask, slot)) return -1;
    return slot > 1u ? kPlaysBase : g_pick[slot] >= 0 ? g_pick[slot] : -1;
}

// What each of the two took into the battle, as his actor has it: health, attack and defence come from his own parameters at his
// own level. Once per battle, some frames after both stand in it.
void OwnBattleLog() {
    static uint32_t s_actor[2] = {}, s_wait = 0;
    if (g_own.base < 0) {
        s_actor[0] = s_actor[1] = 0;
        return;
    }
    const uint32_t mediator = Guest32(kMediatorPtr);
    uint32_t actor[2] = {};
    for (uint32_t k = 0; k < 2 && mediator != 0; ++k) {
        const uint32_t info = Guest32(mediator + 0x230u + 4u * k);
        actor[k] = info != 0 && Memory::Contains(info, 0x20Cu) ? Guest32(info + 0x1C0u) : 0u;
        if (actor[k] != 0 && !Memory::Contains(actor[k], 0x1490u)) actor[k] = 0;
    }
    if (actor[0] == 0 || actor[1] == 0) s_actor[0] = s_actor[1] = 0;  // the next battle may have them at the same addresses
    if (actor[0] == 0 || actor[1] == 0 || (actor[0] == s_actor[0] && actor[1] == s_actor[1])) {
        s_wait = 0;
        return;
    }
    if (++s_wait < 30) return;
    s_wait = 0;
    for (uint32_t k = 0; k < 2; ++k) {
        s_actor[k] = actor[k];
        const uint32_t info = Guest32(mediator + 0x230u + 4u * k), a = actor[k];
        RT_LOGF(RT_TAG_MOD, "roster: own records in battle: %s, slot %d: level %u, health %u of %u, attack %.0f, defence %.0f, third %.0f, weapon type %u; his record: %s\n",
                OwnName(static_cast<int>(k)), static_cast<int>(Guest32(a + 0x1144u)), OwnWord(g_own.of[k], 0, 4), Guest32(info + 0x204u),
                Guest32(info + 0x208u), GuestF32(a + 0x1348u), GuestF32(a + 0x134Cu), GuestF32(a + 0x1344u),
                Guest32(mediator + 0x240u + 4u * k), OwnLine(g_own.of[k]).c_str());
    }
}
