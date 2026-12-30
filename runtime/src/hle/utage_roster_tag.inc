// ---- Tag Mode: an extra character's own general as his partner, or an extra character as anybody's ----
// One person, two fighters. The game gives the partner the second player slot (his number at sMediator +0x23C, uActorInfo +0x24C bit 4),
// but it is no two-player game (0x800ECDE8 says 0), and until 1.1.0 ours took the second slot only for a person or 決戦's CPU: a partner
// with the leader's number would have fought with the leader's records and files, and an extra character could not be one. Such a
// partner is the third way to be a pair (PairBase) or a second pick; everything after that is what two players have.
// What a leader's outfit keeps is what the game writes: Tag Mode and the partner's number. Which extra character it means stands in the
// side file ("tag#" + the leader); without his package it is the general of that number. In the menus the pair follows that setting
// (TagFrame), and the departure checks it once more before the game reads anything of the partner (TagDoor). Whoever can't come in
// doesn't: Tag Mode goes off, he comes as a plain companion, and the log says why.
constexpr uint32_t kOutfits = 0x808F3460u, kOutfitTag = 0x1D4u, kOutfitPartner = 0x1D8u;  // of an equipment record, outfit 0
constexpr uint32_t kAllyOwned = 0x80109F8Cu;  // (save, companion, 0 = the save's data)
bool TagRulesOn() {  // BASARA_ROSTER_TAG=0: as until 1.1.0's candidates (needs the pair rules too, BASARA_ROSTER_PAIR)
    static const bool s_on = [] {
        const char* e = std::getenv("BASARA_ROSTER_TAG");
        return e == nullptr || std::strcmp(e, "0") != 0;
    }();
    return s_on && PairOn();
}

// The small faces of the menus in Tag Mode, by the place that asks: 0 = the leader's, 1 = his partner's, -1 = no such place. The map's
// and the equipment pages' header (0x802A1D.., 0x802A285C: r4 = whose page) ask through 0x80158ECC, the result pages (0x804D93..) directly.
// Which page is open can't tell it: the header of the next page is asked for while the last one still stands.
int TagPartnerShown();
int TagFaceSlot(const CpuContext* ctx) {
    if (!g_tag && TagPartnerShown() < 0) return -1;
    uint32_t at = static_cast<uint32_t>(ctx->lr);
    if (at == 0x80158F64u || at == 0x80158F38u) at = Guest32(Guest32(static_cast<uint32_t>(ctx->gpr[1])) + 4u);
    switch (at) {
        case 0x802A1DFCu: case 0x802A28A8u: case 0x802A2A5Cu: case 0x804D94FCu: case 0x804D9554u: return 0;
        case 0x802A1EA0u: case 0x802A2974u: case 0x802A2A38u: case 0x804D95B8u: case 0x804D9610u: return 1;
        case 0x8029F9ECu: {  // 0x8029F948 (header, slot) exchanges the corner's face alone: when another companion was chosen
            OwnAsk ask;
            uint32_t place = 0, slot = 0;
            const RecordRow* row = OwnRow(ctx, place, ask);
            return row != nullptr && OwnSlotOf(*row, ask, slot) && slot < 2u ? static_cast<int>(slot) : -1;
        }
        default: return -1;
    }
}
void CallRecord(const RawDispatchRecord* record, CpuContext* ctx);  // (below)
void Redirect(const RawDispatchRecord* record);
bool g_tagRefused = false;  // this leader's partner could not come in: not tried again until something about it changes
uint32_t g_tagNumber = 0;   // the partner's number while g_tag

// A question or an order of ours about player 1's record while each of a pair has a place of his own (OwnWho).
struct AskAsLeader {
    const int was = g_ownAsk;
    const CpuContext* const by = g_ownAskBy;
    explicit AskAsLeader(const CpuContext* ctx) {
        g_ownAsk = 0;
        g_ownAskBy = ctx;
    }
    ~AskAsLeader() {
        g_ownAsk = was;
        g_ownAskBy = by;
    }
};

std::string TagNote(int lead, uint32_t id) { return "tag#" + (lead >= 0 ? SideKey(lead) : "general" + std::to_string(id)); }
// Which extra character the leader's partner `number` is; -1 = the general of that number.
int TagPartnerOf(int lead, uint32_t id, uint32_t number) {
    // BASARA_ROSTER_TAG_PARTNER=<n> (tests): extra character n, when the partner has the number of his general
    static const int s_test = [] {
        const char* e = std::getenv("BASARA_ROSTER_TAG_PARTNER");
        return e != nullptr && *e != 0 ? std::atoi(e) : -1;
    }();
    int n = s_test >= 0 && s_test < static_cast<int>(g_chars.size()) ? s_test : -1;
    if (n < 0) {
        const auto note = g_side.find(TagNote(lead, id));
        if (note != g_side.end()) n = CharacterOfKey(std::string(note->second.begin(), note->second.end()));
    }
    return n >= 0 && n != lead && static_cast<uint32_t>(g_chars[static_cast<size_t>(n)].base) == number ? n : -1;
}

// What the leader's own outfit says of a partner (Tag Mode, the companion's number); false: his record isn't in play.
bool LeadersPartner(uint32_t id, uint32_t& tag, uint32_t& number) {
    const uint32_t save = Guest32(kSavePtr);
    const int lead = g_pick[0];
    if (save == 0 || id >= static_cast<uint32_t>(kBaseCount)) return false;
    if (g_own.base == static_cast<int>(id)) {
        if (g_own.of[0].n != lead) return false;
        tag = OwnWord(g_own.of[0], 1, kOutfitTag);
        number = OwnWord(g_own.of[0], 1, kOutfitPartner);
        return true;
    }
    const auto here = std::find_if(g_stash.begin(), g_stash.end(), [&](const Stash& s) { return s.base == static_cast<int>(id); });
    if ((here != g_stash.end() ? here->n : -1) != lead) return false;
    const uint32_t record = save + kRecords[1].offset + id * kRecords[1].size;
    tag = Guest32(record + kOutfitTag);
    number = Guest32(record + kOutfitPartner);
    return true;
}
// The partner who needs our second slot; false: none, or one whom the game brings by itself as until now.
bool TagWanted(uint32_t mediator, uint32_t& number, int& partner) {
    const uint32_t id = Guest32(mediator + kPlayerId), mode = Guest32(mediator + kMode);
    // Story has the same preparation, battles and result pages. Without this the general came for his extra character there, and with
    // 宗茂 leading Azai twice 宗茂 himself: both earned into his one record (seen on 28 Dec 2026). Its select page is none of ours, and
    // mode 0 is also what stands there before any mode is chosen: so a partner comes in at the preparation, and stays until the title.
    const bool story = mode == 0u && ObjectDti(TopArea()) != kDtiTitle &&
                       (g_tag || (g_menuManager != 0 && Guest32(g_menuManager) == kTenkaManagerVtable));
    uint32_t tag = 0;
    partner = -1;
    if (TwoPlayers(mediator) || !NetplayCompat::CourseMayDiffer() || (!story && mode != 1u && mode != 2u && mode != 4u) || !LeadersPartner(id, tag, number) ||
        tag != 1u || number >= static_cast<uint32_t>(kBaseCount)) {
        return false;
    }
    partner = TagPartnerOf(g_pick[0], id, number);
    return partner >= 0 || (number == id && g_pick[0] >= 0);
}

void TagOut(const char* why) {
    g_tagRefused = false;
    if (!g_tag) return;
    RecordsOut(why);
    RT_LOGF(RT_TAG_MOD, "roster: Tag Mode: %s and his partner %s (general %u) are home (%s)\n", PickName(g_pick[0]), PickName(g_pick[1]), g_tagNumber, why);
    g_pick[1] = g_heldPick[1] = -1;
    g_tag = false;
}

// Which extra character the partner is whose small face the menus show: by the leader's setting, which the pair follows only at the
// next frame head (right after a choice on the page of the companions); in a battle and on its result pages the pair stays. -1: none.
int TagPartnerShown() {
    const uint32_t mediator = Guest32(kMediatorPtr);
    const bool preparing = g_menuManager != 0 && Guest32(g_menuManager) == kTenkaManagerVtable;
    uint32_t number = 0;
    int partner = -1;
    if (TagRulesOn() && mediator != 0 && preparing) return TagWanted(mediator, number, partner) ? partner : -1;
    return g_tag ? g_pick[1] : -1;
}

// The two come in; false: they didn't, and all is as before.
bool TagIn(uint32_t mediator, uint32_t number, int partner) {
    const int lead = g_pick[0];
    const uint32_t id = Guest32(mediator + kPlayerId), was = Guest32(mediator + kPlayerId + 4u);
    const auto name = [](int n) { return n >= 0 ? PickName(n) : "the general himself"; };
    bool ok = number != id || PairMayMeet(lead, partner);
    if (ok) {
        RecordsOut("a partner comes in Tag Mode");
        g_pick[1] = partner;
        g_heldPick[1] = -1;
        g_tag = true;
        g_tagNumber = number;
        Memory::Write32(mediator + kPlayerId + 4u, number);  // as the game does it for his equipment page (0x80174BB8) and at the departure
        RecordsIn();
        const auto in = [](int n) { return n < 0 || std::any_of(g_stash.begin(), g_stash.end(), [n](const Stash& s) { return s.n == n; }); };
        ok = number == id ? g_own.base == static_cast<int>(id) && g_own.of[0].n == lead && g_own.of[1].n == partner
                          : g_own.base < 0 && in(lead) && in(partner);
        if (!ok) {
            RecordsOut("the partner's records did not come in");
            g_pick[1] = -1;
            g_tag = false;
            Memory::Write32(mediator + kPlayerId + 4u, was);
            RecordsIn();
        }
    }
    g_ownNamesActive = OwnNamesWanted();
    g_tagRefused = !ok;
    RT_LOGF(RT_TAG_MOD, "roster: Tag Mode: %s%s (general %u) leads, %s (general %u) is his partner\n", ok ? "" : "FAULT, refused: ", name(lead), id, name(partner), number);
    return ok;
}

// Two extra characters need the third heap (FarHeapWanted). Where it can't be had (its memory is in use, or a new heap looks different),
// a small mission still holds them and a big one ended the game: m029 with four generals, 28 Dec 2026. There the preparation page doesn't
// start the battle and says why. The page is uTenkaManager in phase 0xFF
// (+0x18, bits 16 to 23), entry 1 of +0x1B4 = "start the battle"; while +0x28 is 1 it takes no button (0x80521658), and 0 is
// what the game itself leaves there once the page is open.
struct TagNotice {
    bool on = false;
    char text[400] = {};
};
TagNotice g_tagNotice;  // game thread -> DrawTagNotice
uint32_t g_tagNoticeUntil = 0;
constexpr size_t kTagGenerals = 3;  // so many generals of the mission's own are too many without the third heap
bool FarHeapWanted();
std::vector<int> MissionGenerals(uint32_t mediator);
bool ActionHeld(CpuContext* ctx, uint32_t player, uint32_t action);
bool AppInIndonesian() {  // the app's own language: from the PC menu, else as GameActivity.java and the PC launcher set it
    const char* e = std::getenv("SB3UTAGE_LANG_NOW");
    if (e == nullptr) e = std::getenv("SB3UTAGE_LANG");
    return e != nullptr && std::strcmp(e, "id") == 0;
}
void TagRoomFrame(CpuContext* ctx, const Units& units, uint32_t mediator) {
    if (g_tagNotice.on && g_frameNo > g_tagNoticeUntil) g_tagNotice.on = false;
    const uint32_t page = units.menu;
    const bool open = page != 0 && Guest32(page) == kTenkaManagerVtable && (Guest32(page + 0x18u) >> 16 & 0xFFu) == 0xFFu;
    if (!open) g_tagNotice.on = false;
    if (!open || !g_tag || g_pick[0] < 0 || g_pick[1] < 0 || FarHeapWanted() || MissionGenerals(mediator).size() < kTagGenerals) return;
    const bool held = Guest32(page + 0x1B4u) == 1u && ActionHeld(ctx, 0, 0);
    if ((Guest8(page + 0x28u) == 1u) != held) Memory::Write8(page + 0x28u, held ? 1u : 0u);
    if (!held) return;
    if (!g_tagNotice.on) {
        const Character &a = g_chars[static_cast<size_t>(g_pick[0])], &b = g_chars[static_cast<size_t>(g_pick[1])];
        TagNotice t;
        std::snprintf(t.text, sizeof(t.text), AppInIndonesian() ?
                      "Memori mission ini tidak cukup untuk %s dan %s sekaligus. Pilih rekan lain, atau mainkan mission lain." :
                      "This mission doesn't have enough memory for %s and %s together. Pick another partner, or play another mission.",
                      a.nameEn.empty() ? PickName(g_pick[0]) : a.nameEn.c_str(), b.nameEn.empty() ? PickName(g_pick[1]) : b.nameEn.c_str());
        t.on = true;
        g_tagNotice = t;
        RT_LOGF(RT_TAG_MOD, "roster: Tag Mode: %s and %s together don't fit into this mission (%zu generals, no third heap): the battle isn't started\n",
                PickName(g_pick[0]), PickName(g_pick[1]), MissionGenerals(mediator).size());
    }
    g_tagNoticeUntil = g_frameNo + 480u;
}

// The page of the companions loads the select art of everybody it shows (1.1 MB each, CompanionArt), and nothing let it go before the next
// select screen: it went into the battle. A moment after the page has closed only the two who play keep theirs.
void CompanionsClosed(CpuContext* ctx);

// Each frame head, before the records. In the menus the pair follows the leader's own setting: his partner's equipment page (+ on the
// equipment page) reads and writes the partner's record long before a battle. In a battle and on its result pages it stays.
void TagFrame(CpuContext* ctx, const Units& units) {
    if (!TagRulesOn()) return;
    const uint32_t mediator = Guest32(kMediatorPtr), dti = ObjectDti(TopArea());
    if (units.select != 0) return TagOut("character select");
    if (units.backToTitle || mediator == 0) return TagOut("back to the title menus");
    if (dti == kDtiMission || dti == kDtiMissionQuest || (units.menu != 0 && Guest32(units.menu) == kResultManagerVtable)) return;
    if (g_tag && TwoPlayers(mediator)) return TagOut("a second player");
    uint32_t number = 0;
    int partner = -1;
    const bool want = TagWanted(mediator, number, partner);
    if (g_tag && (!want || partner != g_pick[1] || number != g_tagNumber)) return TagOut("the leader has another partner");
    if (g_tag && Guest32(mediator + kPlayerId + 4u) != number) Memory::Write32(mediator + kPlayerId + 4u, number);  // every rule asks for it
    TagRoomFrame(ctx, units, mediator);
    CompanionsClosed(ctx);
    if (g_tag || !want) return;
    if (!g_tagRefused && TagIn(mediator, number, partner)) return;
    // The partner's page would show and change the leader's record: Tag Mode is switched off for this leader, by the game's own function.
    AskAsLeader as(ctx);
    Call(ctx, 0x800DB120u, {Guest32(kOutfits), Guest32(mediator + kPlayerId), 0u, 0u});
    g_tagRefused = false;
    RT_LOGF(RT_TAG_MOD, "roster: Tag Mode is switched off for this leader\n");
}

// Called at every request for an equipment record; does something only at the two places where the game turns to the partner of that
// moment: the equipment page loads his files (0x80175B10 -> 0x800DB380; right after a choice, perhaps in the same frame), and the
// leader's departure asks "Tag Mode?" (0x80522608 -> 0x800DB1A8). By then the pair is in; if not, it comes now. True: it can't, and
// the leader's outfit has to say "no".
bool TagDoor(CpuContext* ctx, uint32_t save, uint32_t id) {
    const uint32_t from = static_cast<uint32_t>(ctx->lr);
    if ((from != 0x800DB1F4u && from != 0x800DB3CCu) || !TagRulesOn()) return false;
    const uint32_t sp = static_cast<uint32_t>(ctx->gpr[1]), mediator = Guest32(kMediatorPtr), asker = Guest32(Guest32(sp) + 4u);
    const bool departure = from == 0x800DB1F4u && asker == 0x8052260Cu, page = from == 0x800DB3CCu && asker == 0x80175B14u;
    if ((!departure && !page) || mediator == 0 || save != Guest32(kSavePtr) || TwoPlayers(mediator) || Guest32(mediator + kPlayerId) != id) {
        return false;
    }
    uint32_t number = 0;
    int partner = -1;
    const bool want = TagWanted(mediator, number, partner);
    if (want == g_tag && (!want || (partner == g_pick[1] && number == g_tagNumber))) return false;
    decltype(ctx->gpr) gpr;
    std::memcpy(&gpr, &ctx->gpr, sizeof(gpr));
    const auto lr = ctx->lr;
    TagOut(departure ? "a new departure" : "another partner is chosen");
    if (g_stash.empty() && g_own.base < 0) RecordsIn();
    const bool refused = want && !TagIn(mediator, number, partner);
    ApplySwaps();
    std::memcpy(&ctx->gpr, &gpr, sizeof(gpr));
    ctx->lr = lr;
    return refused && departure;
}

// The companion page (uBrfEquipAssistman 0x801733A4, state 0 = 0x8017346C) lists who was won and leaves out the player's own number
// (0x80173534). For an extra character that is his general, another person: he is put in behind the last entry, and the page's own sort
// (0x80173090) brings him to his place. The page: +0x18 state and step, +0x20 .., +0x24 / +0x28 cursor and first row, +0x2C entries,
// +0x30 the row of the companion he has (entries + 2: none), +0x3C player, +0x40 number, +0x218 companions, +0x3D8 their kinds.
constexpr uint32_t kAssistPage = 0x801733A4u, kAssistSort = 0x80173090u, kAssistListName = 0x808401B8u, kDtiAssistList = 0x80901120u;
const RawDispatchRecord* g_assistOriginal = nullptr;
bool AddOwnGeneral(CpuContext* ctx, uint32_t page) {
    const uint32_t save = Guest32(kSavePtr), mediator = Guest32(kMediatorPtr), resource = Guest32(kResourcePtr);
    const int lead = g_pick[0];
    const uint32_t id = Guest32(page + 0x40u), count = Guest32(page + 0x2Cu);
    if (save == 0 || mediator == 0 || resource == 0 || lead < 0 || TwoPlayers(mediator) || !NetplayCompat::CourseMayDiffer() ||
        Guest32(page + 0x3Cu) != 0 || id != static_cast<uint32_t>(g_chars[static_cast<size_t>(lead)].base) || count == 0 ||
        count >= static_cast<uint32_t>(kAllyCount) || Call(ctx, kAllyOwned, {save, id, 0u}) == 0) {
        return false;
    }
    for (uint32_t i = 0; i < count; ++i) {
        if (Guest32(page + 0x218u + 4u * i) == id) return true;
    }
    const uint32_t list = Call(ctx, kGetResource, {resource, kDtiAssistList, kAssistListName, 1u});
    if (list == 0) return false;
    const uint32_t kind = Guest8(list + 0x6Cu + 0x14u * id + 0x11u);
    Call(ctx, kReleaseLoaded, {list});
    Memory::Write32(page + 0x218u + 4u * count, id);
    Memory::Write32(page + 0x3D8u + 4u * count, kind);
    Memory::Write32(page + 0x218u + 4u * (count + 1u), 0xFFFFFFFFu);
    Memory::Write32(page + 0x2Cu, count + 1u);
    AskAsLeader as(ctx);
    const uint32_t his = Call(ctx, 0x800DB380u, {Guest32(kOutfits), id, 0u});
    Memory::Write32(page + 0x24u, 0u);
    Memory::Write32(page + 0x28u, 0u);
    Call(ctx, kAssistSort, {page, his});
    uint32_t row = count + 3u;  // (none)
    for (uint32_t i = 0; i <= count && row > count; ++i) {
        if (Guest32(page + 0x218u + 4u * Guest32(page + 0x58u + 4u * i)) == his) row = i;
    }
    Memory::Write32(page + 0x30u, row);
    static int s_seen = 0;
    if (++s_seen <= 8) {
        RT_LOGF(RT_TAG_MOD, "roster: %s: his general %u is in the list of companions (%u of them, kind %u; he has %d, row %u)\n", PickName(lead), id,
                count + 1u, kind, static_cast<int>(his), row);
    }
    return true;
}
// The page's picture (0x8088EE1C) counts the companions itself for the bar beside the list, again without the player's number
// (0x802B7BB8: +0x2A4, the number at +0x184).
void AssistCount(uint32_t page) {
    const uint32_t system = Guest32(kUnitSystemPtr), id = Guest32(page + 0x40u), count = Guest32(page + 0x2Cu);
    for (uint32_t line = 0; system != 0 && line < 64; ++line) {
        uint32_t unit = Guest32(system + 0x20u + 0x18u * line + 0xCu);
        for (int n = 0; unit != 0 && n < 512; ++n, unit = Guest32(unit + 0xCu)) {
            if (Guest32(unit) != 0x8088EE1Cu || Guest32(unit + 0x184u) != id || Guest32(unit + 0x2A4u) + 1u != count) continue;
            Memory::Write32(unit + 0x2A4u, count);
            return;
        }
    }
}
uint32_t g_assistAdded = 0;  // the page our entry is in

// More pages of that list: the extra characters, as Tag Mode partners for anybody, by the game they come from as on the select screen. They
// can't stand among the game's companions: its sort takes 109 entries and the arrays hold 112, and a finished save has all 109. L1 / R1
// turn the page; the page's own arrays then hold ours, each entry with the number of the general he is built on, and go back as they
// were. A choice here is what the game writes for a Tag Mode partner of that number, and the side file says who is meant (TagPartnerOf).
// They come only as partners: as a plain companion the game would bring the general. So the pages are there once Tag Mode itself is
// (flag 4, 5).
struct AssistExtras {
    uint32_t page = 0;               // the companion page it belongs to
    int at = 0;                      // 0 = the game's own list
    bool on = false;                 // at != 0
    std::vector<int> who;            // by entry
    std::vector<uint8_t> list;       // the game's list meanwhile: +0x24 .. +0x33 and +0x58 .. +0x597
    uint32_t seen = 0;               // the frame the page ran last
    int clear = 0;                   // frames in which the line below the list has to be taken away again
} g_extras;
struct AssistTitle {  // the page's title beside the list (game thread -> DrawAssistTitle)
    bool on = false;
    int at = 0, pages = 0;
    char text[64] = {};
    uint32_t frame = 0;
} g_assistTitle;
constexpr uint32_t kAssistKeep[2][2] = {{0x24u, 0x34u}, {0x58u, 0x598u}};
constexpr uint32_t kAssistRows = 0x80172B64u, kPageKey = 0x8017F7C0u, kSetTag = 0x800DB120u;  // (page, 0); (page, player, key, 0); (-, number, player, on)

// Who can help this leader, page by page of the select screen: every extra character but himself, and nobody with the number of another
// extra character who leads (until two of one number may meet, PairMayMeet).
struct HelperPage {
    const std::string* title;
    std::vector<int> who;
};
std::vector<HelperPage> TagHelpers(int lead) {
    std::vector<HelperPage> pages;
    for (size_t p = 1; p < g_pages.size(); ++p) {
        HelperPage h{&g_groups[static_cast<size_t>(g_pages[p].group)].title, {}};
        for (const int n : g_pages[p].chars) {
            const Character& c = g_chars[static_cast<size_t>(n)];
            if (n == lead || c.nameTag.empty() || c.base < 0 || c.base >= kBaseCount || h.who.size() >= 100u) continue;
            if (lead >= 0 && g_chars[static_cast<size_t>(lead)].base == c.base && !PairMayMeet(lead, n)) continue;
            h.who.push_back(n);
        }
        if (!h.who.empty()) pages.push_back(std::move(h));
    }
    return pages;
}
// The extra character a row of the companions stands for, -1 = the general of that number: on the second page all three rows, else
// only the row of the partner the leader has (rows 0..2 are the list).
int AssistShows(int id, uint32_t row) {
    if (!TagRulesOn()) return -1;
    if (row < 3u) {
        const uint32_t page = g_extras.page, count = Guest32(page + 0x2Cu);
        if (!g_extras.on || count == 0) return -1;
        const uint32_t entry = Guest32(page + 0x58u + 4u * ((Guest32(page + 0x28u) + row) % count));  // two may have the same number
        const int n = entry < g_extras.who.size() ? g_extras.who[entry] : -1;
        return n >= 0 && g_chars[static_cast<size_t>(n)].base == id ? n : -1;
    }
    const uint32_t mediator = Guest32(kMediatorPtr), lead = mediator != 0 ? Guest32(mediator + kPlayerId) : ~0u;
    uint32_t tag = 0, number = 0;
    if (mediator == 0 || TwoPlayers(mediator) || !LeadersPartner(lead, tag, number) || tag != 1u || number != static_cast<uint32_t>(id)) return -1;
    return TagPartnerOf(g_pick[0], lead, number);
}
// The requests of the page of the companions and of the small face are looked at when one of the game's own generals leads, too: until
// 28 Dec 2026 only while an extra character was picked, and the page "Basara 4" showed such a leader the names and faces of their generals.
bool CompanionsOpen() {
    return TagRulesOn() && g_menuManager != 0 && Guest32(g_menuManager) == kTenkaManagerVtable && (g_extras.on || TagPartnerShown() >= 0);
}
void CompanionsClosed(CpuContext* ctx) {
    if (g_extras.page == 0 || g_frameNo - g_extras.seen < 90u) return;
    g_extras = {};
    const int partner = TagPartnerShown();
    int gone = 0;
    for (size_t n = 0; n < g_chars.size(); ++n) {
        const int i = static_cast<int>(n);
        if (g_chars[n].portraitArchive == 0 || i == g_pick[0] || i == g_pick[1] || i == partner) continue;
        ReleasePortrait(ctx, g_chars[n]);
        ++gone;
    }
    if (gone != 0) RT_LOGF(RT_TAG_MOD, "roster: the page of the companions is closed: %d characters' art let go\n", gone);
}
// The rows mark the partner by his number (0x802BFC4C the TAG sign, 0x802BFEA0 the green row): his general has the same, and an extra
// character has his general's. True: the row that asks shows the other one of the two. The same for a choice in the game's own list
// (0x801737FC): the partner's number there means "chosen again" and takes him off, but his general is somebody else.
bool AnotherRow(const CpuContext* ctx, uint32_t save, uint32_t id) {
    if (static_cast<uint32_t>(ctx->lr) != 0x800DB3CCu || g_chars.empty() || !TagRulesOn() || save != Guest32(kSavePtr)) return false;
    const uint32_t asker = Guest32(Guest32(static_cast<uint32_t>(ctx->gpr[1])) + 4u), mediator = Guest32(kMediatorPtr);
    if ((asker != 0x802BFC4Cu && asker != 0x802BFEA0u && asker != 0x80173800u) || mediator == 0 || TwoPlayers(mediator) || Guest32(mediator + kPlayerId) != id) {
        return false;
    }
    uint32_t tag = 0, number = 0;
    if (asker == 0x80173800u) return !g_extras.on && LeadersPartner(id, tag, number) && tag == 1u && TagPartnerOf(g_pick[0], id, number) >= 0;
    // (the row: r28 at the TAG sign; at the green one four times the row in r27, r22 isn't written back by the translated code)
    const uint32_t view = static_cast<uint32_t>(ctx->gpr[asker == 0x802BFC4Cu ? 27 : 28]);
    const uint32_t row = asker == 0x802BFC4Cu ? static_cast<uint32_t>(ctx->gpr[28]) : static_cast<uint32_t>(ctx->gpr[27]) / 4u;
    if (row >= 3u || !Memory::Contains(view, 0x620u) || !LeadersPartner(id, tag, number) || Guest32(view + 0x610u + 4u * row) != number) return false;
    if (number == 0xFFFFFFFFu && g_extras.on) return true;  // an empty row of our pages, and the leader has nobody: not his either
    return AssistShows(static_cast<int>(number), row) != (tag == 1u ? TagPartnerOf(g_pick[0], id, number) : -1);
}
void NoteTagPartner(uint32_t id, int partner) {  // -1: one of the game's own, or nobody
    const std::string name = TagNote(g_pick[0], id);
    const auto old = g_side.find(name);
    const std::string key = partner >= 0 ? SideKey(partner) : std::string();
    if (old == g_side.end() ? key.empty() : std::equal(old->second.begin(), old->second.end(), key.begin(), key.end())) return;
    if (key.empty()) g_side.erase(old);
    else g_side[name] = std::vector<uint8_t>(key.begin(), key.end());
    g_sideUnsaved = true;
    RT_LOGF(RT_TAG_MOD, "roster: Tag Mode: the partner of %s is %s\n", name.c_str() + 4, partner >= 0 ? PickName(partner) : "one of the game's own");
}
// The line below the list is the text 600 + number of the general: nothing for an extra character (as 0x80173A64 clears it).
void NoAssistText(CpuContext* ctx) { Call(ctx, 0x800F250Cu, {Guest32(kMediatorPtr), 1u, 0xFFFFFFFFu, 0xFFFFFFFFu}); }
void TurnAssistPage(CpuContext* ctx, uint32_t page, int key) {
    const uint32_t id = Guest32(page + 0x40u);
    const std::vector<HelperPage> pages = TagHelpers(g_pick[0]);
    const int total = static_cast<int>(pages.size()) + 1, was = g_extras.at;
    g_extras.at = ((was + key) % total + total) % total;
    g_extras.on = g_extras.at != 0;
    if (g_extras.at == was) return;
    if (was == 0) {
        g_extras.list.clear();
        for (const auto& [from, to] : kAssistKeep) {
            for (uint32_t at = from; at < to; ++at) g_extras.list.push_back(Guest8(page + at));
        }
    }
    if (g_extras.at == 0) {
        size_t k = 0;
        for (const auto& [from, to] : kAssistKeep) {
            for (uint32_t at = from; at < to; ++at) Memory::Write8(page + at, g_extras.list[k++]);
        }
        g_extras.who.clear();
        // sorted anew, the key Y may have chosen another order on our pages: the cursor and the mark stay with the same people
        const uint32_t count = Guest32(page + 0x2Cu), row = Guest32(page + 0x30u);
        const auto number = [page](uint32_t place) { return Guest32(page + 0x218u + 4u * Guest32(page + 0x58u + 4u * place)); };
        if (count != 0 && count <= static_cast<uint32_t>(kAllyCount)) {
            const uint32_t his = row < count ? number(row) : 0xFFFFFFFFu;
            Call(ctx, kAssistSort, {page, number((Guest32(page + 0x24u) + Guest32(page + 0x28u)) % count)});
            for (uint32_t i = 0; i < count && row < count; ++i) {
                if (number(i) == his) Memory::Write32(page + 0x30u, i);
            }
        }
    } else {
        g_extras.who = pages[static_cast<size_t>(g_extras.at) - 1u].who;
        const uint32_t count = static_cast<uint32_t>(g_extras.who.size());
        uint32_t tag = 0, number = 0;
        const int now = LeadersPartner(id, tag, number) && tag == 1u && number < static_cast<uint32_t>(kBaseCount) ? TagPartnerOf(g_pick[0], id, number) : -1;
        uint32_t row = count + 2u;  // (none)
        for (uint32_t i = 0; i < count; ++i) {
            Memory::Write32(page + 0x218u + 4u * i, static_cast<uint32_t>(g_chars[static_cast<size_t>(g_extras.who[i])].base));
            Memory::Write32(page + 0x3D8u + 4u * i, 0u);
        }
        Memory::Write32(page + 0x218u + 4u * count, 0xFFFFFFFFu);
        Memory::Write32(page + 0x2Cu, count);
        Memory::Write32(page + 0x24u, 0u);
        // the page's own sort fills the order +0x58: the list goes round, and the row "none" (+0x30, X takes him off) is the entry -1
        Call(ctx, kAssistSort, {page, 0xFFFFFFFFu});
        for (uint32_t i = 0; i < count; ++i) {
            if (const uint32_t entry = Guest32(page + 0x58u + 4u * i); entry < count && g_extras.who[entry] == now) row = i;
        }
        Memory::Write32(page + 0x30u, row);
    }
    for (uint32_t row = Guest32(page + 0x2Cu); row < 3u; ++row) {
        Call(ctx, 0x800F2198u, {Guest32(kMediatorPtr), 0x12u, row, 0xFFFFFFFFu, 0xFFFFFFFFu, 0xFFFFFFFFu});  // an empty row
    }
    Call(ctx, kAssistRows, {page, 0u});
    if (g_extras.on) NoAssistText(ctx);
    RT_LOGF(RT_TAG_MOD, "roster: the companions: page %d of %d, %s (%u entries)\n", g_extras.at + 1, total,
            g_extras.on ? pages[static_cast<size_t>(g_extras.at) - 1u].title->c_str() : "the game's own", Guest32(page + 0x2Cu));
}
// Before the page's own step; true: the step is done.
bool AssistExtrasStep(CpuContext* ctx, uint32_t page) {
    const uint32_t save = Guest32(kSavePtr), id = Guest32(page + 0x40u), slot = Guest32(page + 0x3Cu);
    // (also in the four frames after a key, +0x1A counts them: the page takes A in them, and on our pages it would be the general)
    if (save == 0 || slot != 0 || TwoPlayers(Guest32(kMediatorPtr)) || !NetplayCompat::CourseMayDiffer() || Guest32(page + 0x608u) != 0 ||
        (Guest32(page + 0x18u) & 0xFFu) != 1u || Guest8(page + 0x4Cu) != 0) {
        return false;
    }
    if (g_extras.on && Call(ctx, kPageKey, {page, slot, 0u, 0u}) != 0) {  // chosen
        const uint32_t row = Guest32(page + 0x24u) + Guest32(page + 0x28u), count = Guest32(page + 0x2Cu);
        const uint32_t entry = count != 0 ? Guest32(page + 0x58u + 4u * (row % count)) : 0u;
        if (entry >= g_extras.who.size()) return true;
        {
            AskAsLeader as(ctx);
            Call(ctx, kSetTag, {Guest32(kOutfits), id, slot, 1u});
        }
        NoteTagPartner(id, g_extras.who[entry]);
        Memory::Write32(page + 0x18u, (Guest32(page + 0x18u) & ~0xFFFFu) | 2u);
        return true;
    }
    if (Call(ctx, 0x8010A41Cu, {save, 4u, 5u, 0u}) != 1u) return false;  // no Tag Mode yet
    if (const int key = PageKey(ctx, 0); key != 0) {
        TurnAssistPage(ctx, page, key);
        return true;
    }
    const std::vector<HelperPage> pages = TagHelpers(g_pick[0]);
    AssistTitle t;
    t.on = !pages.empty();
    t.at = g_extras.at + 1;
    t.pages = static_cast<int>(pages.size()) + 1;
    std::snprintf(t.text, sizeof(t.text), "%s", g_extras.on && g_extras.at <= static_cast<int>(pages.size()) ? pages[static_cast<size_t>(g_extras.at) - 1u].title->c_str()
                                                                                                       : g_baseTitle.c_str());
    t.frame = g_frameNo;
    g_assistTitle = t;
    return false;
}
void AssistPageHook(CpuContext* ctx) {
    const uint32_t page = static_cast<uint32_t>(ctx->gpr[3]);
    const bool making = (Guest32(page + 0x18u) & 0xFFFFu) == 0;
    if (making || g_extras.page != page) {
        g_extras = {};
        g_extras.page = page;
    }
    g_extras.seen = g_frameNo;
    if (!making && AssistExtrasStep(ctx, page)) return;
    CallRecord(g_assistOriginal, ctx);
    // the page writes the line after every key that moves the cursor or sorts the list (its step is 4 then, 0x801737A4); after a choice
    // or a taking off it raises +0x4C, and the equipment page enters the companion and writes the line (0x8017247C) before this page
    // runs again
    if (g_extras.on && ((Guest32(page + 0x18u) >> 8 & 0xFFu) == 4u || g_extras.clear > 0)) NoAssistText(ctx);
    g_extras.clear = Guest8(page + 0x4Cu) != 0 ? 2 : std::max(0, g_extras.clear - 1);
    // the game's own list: one of its generals, or nobody. +0x4C is raised by every way that enters something, also by the question
    // "Tag Mode?" (state 4, which goes back to the list by itself), and not when that is cancelled
    if (const uint32_t state = Guest32(page + 0x18u) & 0xFFu; !g_extras.on && !making && (state == 2u || state == 3u || Guest8(page + 0x4Cu) != 0)) {
        NoteTagPartner(Guest32(page + 0x40u), -1);
    }
    if (g_extras.on && !making && (Guest32(page + 0x18u) & 0xFFu) == 3u) NoteTagPartner(Guest32(page + 0x40u), -1);  // X: he is taken off
    if (making) g_assistAdded = 0;
    if (making && (Guest32(page + 0x18u) & 0xFFFFu) == 0x100u && AddOwnGeneral(ctx, page)) g_assistAdded = page;
    if (g_assistAdded == page) AssistCount(page);
}
const RawDispatchRecord kAssistPageRecord{kAssistPage, &AssistPageHook, kPpcAllNonvolatileFprMask, false};
void InstallTag() {
    if (!TagRulesOn()) return;
    const auto* table = g_publishedStaticIndirectDispatchTable.load(std::memory_order_acquire);
    g_assistOriginal = table != nullptr ? FindStaticIndirectDispatchEntryFast(table, kAssistPage) : nullptr;
    if (g_assistOriginal != nullptr) Redirect(&kAssistPageRecord);
    else RT_LOGF(RT_TAG_MOD, "roster: Tag Mode: the companion page %08X has no translated entry: an extra character's general stays out of the list\n", kAssistPage);
}
