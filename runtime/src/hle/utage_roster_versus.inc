// utage_roster_versus.inc - part of utage_roster.cpp (inside its unnamed namespace).
// ---- the extra characters' pages in 決戦, 個人戦 only (2026-12-26) ----
// 決戦's select (uCharacterSelectVersus, 0x868 bytes, made at 0x80544C58) is a class of its own, but it stands on the same grid: the
// view at +0xC0, a cursor per side at +0x200 / +0x3F4 and the cell -> number function are those of the other modes. So a side
// has a page as a player has there. What is different:
// - +0x7A8 the rule (0 真剣勝負, 1 波瀾万丈戦, 2 a player alone against a row of them), +0x7AC the form (0 個人戦, 1 団体戦, 2 勝ち抜き戦),
//   +0x7B0 0 = against the CPU, 1 = two players. Pages only with a form of 0 and a rule below 2; everything else is the game's.
// - +0x780 the step: 1 choosing, 2 the page of the options, 3 off to the battle, 5 back. While choosing, each side's word at
//   +0x550 + 0x70 * side says more: 1 on the grid, 2 the panel with 固有奥義 and 衣装, 3 / 4 the panel closes (back / on), 0xB asked
//   "ready", 0xC ready. Against the CPU player 1 goes on for the other side in his own word: 5 random or not, 7 on the grid, 8 the
//   panel, 9 / 0xA it closes.
// - A side's team is a list at +0x4F0 + 0x70 * side (an entry: +0x14 number, +0x15 costume, +0x16 固有奥義, the how manieth of those
//   he has); +0x554 + 0x70 * side has a bit for each number already in it, which the grid refuses with its own sound.
// - The panel is a second picture (+0x858, uIdCharacterSelectVersus): the plate's face and name are charasele_03 (128x64) and
//   charasele_04 (256x32), the names of the 固有奥義 waza2 (128x64, three lines), all by the number.
// - Against the CPU its fighter is no player's to the battle (VersusCpuFighter), and nobody has seen yet how it fights with an extra
//   character's own moves. So the CPU's side chooses among the game's own generals, until that has been seen;
//   BASARA_ROSTER_VERSUS_CPU=1 gives it the pages too (tests).
// - What may be chosen on the panel goes by the general's level, learn levels and costume flag: VersusAsks answers those questions
//   for the character on that side. Only reads, only from the places named there, only while this page is open.
// A co-op session has none of this (the other device may be a 1.0.9). BASARA_ROSTER_VERSUS_PAGE=0: off.
constexpr uint32_t kVsStep = 0x780u, kVsRule = 0x7A8u, kVsForm = 0x7ACu, kVsPlayers = 0x7B0u, kVsPanel = 0x858u;
constexpr uint32_t kVsList = 0x4F0u, kVsState = 0x550u, kVsUsed = 0x554u, kVsSide = 0x70u;  // + 0x70 * side
constexpr uint32_t kVsRow = 0x794u;                                                        // + 4 * side: 0 固有奥義, 1 衣装
constexpr uint32_t kViewNumber = 0x124u;        // + 4 * side, in the grid's view: the number shown
constexpr uint32_t kVsDrawPanel = 0x802AA44Cu;  // (panel, side, number, place in the team, decided)
struct VersusSelect {
    bool on = false;
    bool cpu = false;
    uint32_t seen = 0;           // the select's state at the last frame head
    bool choosing[2] = {};       // on the grid
    int shown[2] = {-1, -1};     // the extra character under the side's cursor, or chosen; -1 one of the game's own
    uint32_t state[2] = {}, row[2] = {};  // as they were at the frame head
    uint32_t served = 0, servedRow = 0, teamReads = 0;  // the questions of this frame (VersusSideOf)
    int asking = -1;
    bool started = false;           // somebody has chosen on this select
    // the panel's panes (VersusPictures): the character and the texture they had when they were last looked after
    int paneFor[2][5] = {{-1, -1, -1, -1, -1}, {-1, -1, -1, -1, -1}};
    uint32_t paneTex[2][5] = {};
    uint32_t noNames[2] = {};       // the game's "？？？" when it stands in for the 固有奥義 names
} g_vs;
bool VersusOpen() { return g_vs.on; }
const char* TitleWho() {  // whose page the grid shows, while there are two
    return g_vs.on && g_vs.cpu ? (g_sel.focus == 0 ? "" : "CPU  ") : g_sel.twoPlayers ? (g_sel.focus == 0 ? "1P  " : "2P  ") : "";
}
std::vector<uint8_t> RecordsToShow(int n, const std::vector<uint8_t>& theirs);  // below, the select's status panel
void ReadPlace(uint32_t object, int base, std::vector<uint8_t>& records, std::vector<uint32_t>& bits, uint32_t flagBase);

bool VersusPageOn(uint32_t logic) {
    static const bool s_on = [] {
        const char* e = std::getenv("BASARA_ROSTER_VERSUS_PAGE");
        return !(e && e[0] == '0');
    }();
    return s_on && Pages() > 1 && !NetplaySession::Active() && Guest32(logic + kVsForm) == 0 && Guest32(logic + kVsRule) < 2u &&
           Guest32(logic + kVsPlayers) < 2u;
}

// May the two sides have these two of one number (-1 = the general himself)? The same character twice: yes, as in the other modes.
// A character and his general: where a pair may be picked in the other modes too, each with his own record and files.
// BASARA_ROSTER_VERSUS_PAIR=0 refuses them here (their cell is then the game's "taken", and the random cell passes them over).
bool VersusMayMeet(int a, int b) {
    static const bool s_pair = [] {
        const char* e = std::getenv("BASARA_ROSTER_VERSUS_PAIR");
        return !(e && e[0] == '0');
    }();
    const auto named = [](int n) { return n < 0 || !g_chars[static_cast<size_t>(n)].nameTag.empty(); };
    return a == b || (s_pair && PairMayMeet(a, b) && g_nameHooks && named(a) && named(b));
}

bool VersusCpuPages() {
    static const bool s_on = EnvOn("BASARA_ROSTER_VERSUS_CPU");
    return s_on;
}

// The side a question of the select's code is about, by the place it comes from; -1: no such place. A translated function writes back
// only the registers the called one reads, so none is taken from there: the return address, the frames on the stack and the
// select's own words say it. Two sides that decide in the same frame are asked for one after the other, side 0 first.
int VersusSideOf(const CpuContext* ctx) {
    const uint32_t logic = g_sel.logic;
    uint32_t lr = static_cast<uint32_t>(ctx->lr), sp = static_cast<uint32_t>(ctx->gpr[1]);
    // two functions that only pass the number on: 0x800F1BC8 (his level) and 0x800F1C84 (has he learned it?)
    if (const uint32_t frame = lr == 0x800F1BFCu ? 0x10u : lr == 0x800F1CD4u ? 0x20u : 0u; frame != 0) {
        if (!Memory::Contains(sp, frame + 0x100u) || Guest32(sp) != sp + frame) return -1;
        lr = Guest32(sp + frame + 4u);
        sp += frame;
    }
    const auto next = [&](uint32_t& served, auto&& fits) {
        int first = -1;
        for (int s = 0; s < 2; ++s) {
            if (!fits(static_cast<uint32_t>(s))) continue;
            if (first < 0) first = s;
            if ((served >> s & 1u) != 0) continue;
            served |= 1u << s;
            return s;
        }
        return first;
    };
    switch (lr) {
        case 0x80196410u:  // decided on the grid: how many 固有奥義 has he?
            g_vs.asking = next(g_vs.served, [&](uint32_t s) { return g_vs.state[s] == 1u && Guest32(logic + kVsState + s * kVsSide) == 2u; });
            return g_vs.asking;
        case 0x80196430u: case 0x801964F0u:  // ... each of them
        case 0x80196488u:                    // ... and his second costume
            return g_vs.asking;
        case 0x801970D4u:  // the panel's row changed to the costumes
            return next(g_vs.servedRow, [&](uint32_t s) { return g_vs.state[s] == 2u && Guest32(logic + kVsRow + 4u * s) != g_vs.row[s]; });
        case 0x80197B00u:  // decided for the CPU
            return 1;
        case 0x802AA228u: case 0x802AA24Cu: case 0x802AA3B4u: {  // the panel is drawn (0x802A9DF4), for one side or the other
            const uint32_t from = Memory::Contains(sp, 0xF8u) ? Guest32(sp + 0xF4u) : 0u;
            return from == 0x802ABBF0u ? 0 : from == 0x802ABF00u ? 1 : -1;
        }
        case 0x800F5F40u:  // off to the battle: the how manieth 固有奥義 -> which one, for each player's side
            g_vs.asking = g_vs.teamReads < 2u ? static_cast<int>(g_vs.teamReads++) : -1;
            return g_vs.asking;
        case 0x800F5F8Cu:
            return g_vs.asking;
        default:
            return -1;
    }
}
// The extra character such a question means when it is asked for the number `id`, else -1.
int VersusAsks(const CpuContext* ctx, uint32_t id) {
    if (!g_vs.on) return -1;
    const int side = VersusSideOf(ctx);
    const int n = side >= 0 ? g_vs.shown[side] : -1;
    return n >= 0 && static_cast<uint32_t>(g_chars[static_cast<size_t>(n)].base) == id ? n : -1;
}
// A read of a general's record from one of those places: the character's own, through the game's copier. False: not ours.
bool VersusRecord(CpuContext* ctx, uint32_t kind, void (*copier)(CpuContext*)) {
    const uint32_t save = static_cast<uint32_t>(ctx->gpr[3]), id = static_cast<uint32_t>(ctx->gpr[4]), other = static_cast<uint32_t>(ctx->gpr[5]);
    if (!g_vs.on || save != Guest32(kSavePtr)) return false;
    const int n = VersusAsks(ctx, id);
    if (n < 0) return false;
    std::vector<uint8_t> theirs;
    std::vector<uint32_t> bits;
    ReadPlace(save, static_cast<int>(id), theirs, bits, save + kFlagWords);
    const std::vector<uint8_t> his = RecordsToShow(n, theirs);
    size_t at = 0;
    for (uint32_t k = 0; k < kind; ++k) at += kRecords[k].size;
    StackBytes room(ctx, kRecords[kind].size);
    for (uint32_t i = 0; i < kRecords[kind].size; ++i) Memory::Write8(room.at + i, his[at + i]);
    ctx->gpr[3] = other;
    ctx->gpr[4] = room.at;
    copier(ctx);
    static int s_seen = 0;
    if (++s_seen <= 12) {
        RT_LOGF(RT_TAG_MOD, "roster: 決戦: %s's own record answers at %08X (level %u)\n", g_chars[static_cast<size_t>(n)].key.c_str(),
                static_cast<uint32_t>(ctx->lr), static_cast<uint32_t>(his[4]) << 24 | static_cast<uint32_t>(his[5]) << 16 |
                    static_cast<uint32_t>(his[6]) << 8 | his[7]);
    }
    return true;
}
// The flags the select asks for by the number: group 3 (his second costume) from those places, group 7 (may be chosen) for the grid
// and the panel's pictures. -1: the game's answer stands.
int VersusFlag(const CpuContext* ctx, uint32_t group, uint32_t bit) {
    if (!g_vs.on || (group != 3u && group != 7u)) return -1;
    if (group == 3u) {
        const int n = VersusAsks(ctx, bit);
        if (n < 0) return -1;
        const Character& c = g_chars[static_cast<size_t>(n)];
        return c.bothCostumes && c.moves.costumes == 2 ? 1 : 0;
    }
    bool open = false;
    for (int s = 0; s < 2; ++s) {
        const int n = g_vs.shown[s];
        const uint32_t cell = Guest32(g_sel.logic + kSlotCell + static_cast<uint32_t>(s) * kSlotStride);
        if (n < 0 && g_sel.page[s] == 0 && cell < kCells && kCellIds[cell] == bit) return -1;  // the general himself is meant too
        open = open || (n >= 0 && static_cast<uint32_t>(g_chars[static_cast<size_t>(n)].base) == bit && g_chars[static_cast<size_t>(n)].unlock != "with_base");
    }
    return open ? 1 : -1;
}

// The panel's plate and the 固有奥義 names of a side whose character is an extra one. His face and name are the pictures his package has
// in the sizes nearest to the game's (cp_face_msg 128x64, the name card 512x64), or proper ones when it brings them
// (roster\<tag>\vs_face, vs_name). For the 固有奥義 names (roster\<tag>\vs_waza, 128x64, three lines like waza2_NNN) there is nothing to
// take instead: without that picture the game's "？？？" stands there, never the general's names.
void VersusPictures(CpuContext* ctx, uint32_t panel) {
    for (uint32_t side = 0; side < 2; ++side) {
        const uint32_t plate = side == 0 ? 0x59u : 0xD3u, row = side == 0 ? 4u : 0x7Eu;
        // the face on the plate and in the team's row, the name in both (0x802AA08C.., 0x802AA984..), the 固有奥義 names
        const uint32_t panes[5] = {plate + 7u, row + 9u, plate + 4u, row + 4u, side == 0 ? 0x124u : 0x165u};
        const int n = g_vs.shown[side];
        const auto words = [](uint32_t sprite, const std::array<uint32_t, 4>& uv) {
            for (uint32_t i = 0; i < 4; ++i) {
                if (Guest32(sprite + 0x40u + 4u * i) != uv[i]) Memory::Write32(sprite + 0x40u + 4u * i, uv[i]);
            }
        };
        const auto drawn = [](uint32_t sprite) {  // the UV words the layout has for the pane (0x802AA410 takes them from there too)
            return std::array<uint32_t, 4>{Guest32(sprite + 0xD0u), Guest32(sprite + 0xD4u), Guest32(sprite + 0xD8u), Guest32(sprite + 0xDCu)};
        };
        constexpr std::array<uint32_t, 4> kCard = {0u, 0u, 512u, 64u};  // the whole name card, which has the pane's shape
        if (n < 0 || g_chars[static_cast<size_t>(n)].portraitArchive == 0) {
            // the game puts its own pictures there itself, but not the UV words of the names
            for (uint32_t k = 0; k < 5; ++k) {
                const uint32_t sprite = Sprite(panel, panes[k]);
                g_vs.paneFor[side][k] = -1;
                if ((k == 2 || k == 3) && sprite != 0 && Guest32(sprite + 0x48u) == kCard[2] && Guest32(sprite + 0x4Cu) == kCard[3]) words(sprite, drawn(sprite));
            }
            g_vs.noNames[side] = 0;
            continue;
        }
        const Character& c = g_chars[static_cast<size_t>(n)];
        const bool learned = Guest32(panel + 0x1E4u + 0xCu * side) < 3u;  // the first line he may choose; 3: none, the game's "？？？"
        for (uint32_t k = 0; k < 5; ++k) {
            const uint32_t sprite = Sprite(panel, panes[k]);
            if (sprite == 0 || (k == 4 && !learned)) continue;
            if (k == 4 && g_vs.noNames[side] != 0 && Guest32(sprite + 0x28u) == g_vs.noNames[side]) {  // one line only, whichever he chooses
                const uint32_t high = Guest32(sprite + 0x4Cu) - Guest32(sprite + 0x44u);
                words(sprite, {0u, 0u, 128u, high != 0 && high <= 32u ? high : 21u});
            }
            if (g_vs.paneFor[side][k] == n && Guest32(sprite + 0x28u) == g_vs.paneTex[side][k]) continue;
            uint32_t proper = FindTexture(ctx, c, k < 2 ? "vs_face" : k < 4 ? "vs_name" : "vs_waza");
            uint32_t tex = proper != 0 ? proper : k < 2 ? c.cpFaceMsg : k < 4 ? c.name : 0u;
            uint32_t none = k == 4 && proper == 0 ? FindTextureNamed(ctx, "id\\texture\\jpn\\waza2\\waza2_que_ID_HQ") : 0u;
            if (none != 0) tex = none;
            if (tex != 0) {
                if (Guest32(sprite + 0x28u) != tex) Call(ctx, kSetPaneTexture, {panel + 0x28u, panes[k], tex});
                if (k == 2 || k == 3) words(sprite, proper != 0 ? drawn(sprite) : kCard);
            }
            if (k == 4) g_vs.noNames[side] = none;
            if (k == 0 || k == 4) {
                static std::unordered_set<std::string> s_logged;
                if (s_logged.size() < 64 && s_logged.insert(c.key + (k == 0 ? "+" : "-") + (proper != 0 ? "1" : "0")).second) {
                    RT_LOGF(RT_TAG_MOD, "roster: 決戦: %s: %s: %s\n", c.key.c_str(), k == 0 ? "the plate" : "the names of his 固有奥義",
                            proper != 0 ? "his own picture" : k == 0 ? "his picture of the talk box (no vs_face)" : "no picture (vs_waza): the game's ？？？");
                }
            }
            ReleaseRef(ctx, proper);  // (the pane has its own reference)
            ReleaseRef(ctx, none);
            g_vs.paneFor[side][k] = n;
            g_vs.paneTex[side][k] = Guest32(sprite + 0x28u);
        }
    }
}

// The panel again for what is under the side's cursor now, as the game does it when the cursor moves.
void DrawVersusPanel(CpuContext* ctx, uint32_t logic, uint32_t side) {
    const uint32_t panel = Guest32(logic + kVsPanel), mediator = Guest32(kMediatorPtr);
    if (panel == 0 || mediator == 0) return;
    const uint32_t id = Call(ctx, 0x800F5044u, {mediator, Guest32(logic + kSlotCell + side * kSlotStride), side}) & 0xFFu;
    Call(ctx, kVsDrawPanel, {panel, side, id, 0u, 0u});
}

void VersusFrame(CpuContext* ctx, uint32_t logic) {
    const uint32_t mediator = Guest32(kMediatorPtr);
    const uint32_t state = Guest32(logic + kSelectState) & 0xFFu;
    if (logic != g_sel.logic || (state == 0 && g_vs.seen != 0)) {  // (a player joins: it is made anew)
        g_vs = {};
        OpenSelect(ctx, logic, 3u);
    }
    g_vs.seen = state;
    const uint32_t view = Guest32(logic + kSelectView), panel = Guest32(logic + kVsPanel);
    if (view == 0 || panel == 0 || mediator == 0 || (state == 0 && !PictureThere(view))) return;
    g_sel.view = view;
    g_selectGate = true;
    const bool cpu = Guest32(logic + kVsPlayers) == 0;
    g_vs.on = true;
    g_vs.cpu = cpu;
    g_vs.served = g_vs.servedRow = g_vs.teamReads = 0;
    g_vs.asking = -1;
    if (!std::exchange(g_sel.opened, true)) {
        g_sel.twoPlayers = !cpu;
        const bool first = LastChoiceOn() && PutCursorOn(ctx, 0, g_lastChoice[0], "決戦 opens on the last choice");
        if (!cpu && LastChoiceOn()) PutCursorOn(ctx, 1, g_lastChoice[1], "決戦 opens on the last choice");
        g_sel.focus = cpu || first ? 0 : 1;
        for (uint32_t s = 0; s < 2; ++s) g_sel.lastCell[s] = Guest32(logic + kSlotCell + s * kSlotStride);
    }
    if (state == 0) {
        const int page = g_sel.page[g_sel.focus];
        if (page == 0) return;
        if (page != g_sel.shownPage || !g_sel.saved) ShowPage(ctx, page);
        ShowTitle(ctx, 3u);
        return;
    }
    const uint32_t one = Guest32(logic + kVsState), two = Guest32(logic + kVsState + kVsSide);
    const bool grid = state == 1u && Guest32(logic + kVsStep) == 1u;
    if (grid) {
        const auto done = [](uint32_t s) { return s == 2u || s == 4u || s == 0xBu || s == 0xCu; };
        const bool choosing[2] = {one == 1u, cpu ? one == 7u : two == 1u};
        const bool decided[2] = {cpu ? one == 2u || one >= 4u : done(one), cpu ? one == 8u || (one >= 0xAu && one <= 0xCu) : done(two)};
        // the CPU's page: only while player 1 is at it or has decided; before, the game looks for its number on the first page
        const bool there = !cpu || (VersusCpuPages() && one >= 7u && one <= 0xCu), was = g_vs.state[0] >= 7u && g_vs.state[0] <= 0xCu;
        if (!there && g_sel.page[1] != 0) {
            g_sel.page[1] = 0;
            Memory::Write32(view + kViewShown + 8u, kNoCell);
        } else if (cpu && there && one == 7u && !was && LastChoiceOn() && g_lastChoice[1] >= 0 &&
                   Guest32(mediator + kPlayerId + 4u) == static_cast<uint32_t>(g_chars[static_cast<size_t>(g_lastChoice[1])].base)) {
            if (PutCursorOn(ctx, 1, g_lastChoice[1], "決戦: the CPU's last one")) DrawVersusPanel(ctx, logic, 1);
        }
        for (uint32_t s = 0; s < 2; ++s) {
            const uint32_t cell = Guest32(logic + kSlotCell + s * kSlotStride);
            if (choosing[s] && g_sel.decided[s] && g_sel.latched[s] >= 0 && ModAt(g_sel.page[s], cell) != g_sel.latched[s]) {
                PutCursorOn(ctx, s, g_sel.latched[s], "決戦: back on the grid");  // the game found another one of his number first
            }
            if (!decided[s]) {
                g_sel.decided[s] = false;
                g_sel.latched[s] = g_sel.latchedBase[s] = -1;
            } else if (!g_sel.decided[s]) {
                g_sel.decided[s] = true;
                g_sel.latched[s] = ModAt(g_sel.page[s], cell);
                g_sel.latchedBase[s] = g_sel.latched[s] >= 0 ? g_chars[static_cast<size_t>(g_sel.latched[s])].base
                                                             : (g_sel.page[s] == 0 && cell < kCells ? kCellIds[cell] : -1);
                RT_LOGF(RT_TAG_MOD, "roster: 決戦: side %u decided on %s (general %d)\n", s + 1u, PickName(g_sel.latched[s]), g_sel.latchedBase[s]);
            }
        }
        for (uint32_t pad = 0; pad < (cpu ? 1u : 2u); ++pad) {
            const uint32_t s = cpu && choosing[1] ? 1u : pad;
            const int key = PageKey(ctx, pad);  // (also while nobody chooses: it keeps the edge)
            if (key == 0 || !choosing[s]) continue;
            if (!there && s == 1u) {  // no pages for the CPU: the sound of a cell that can't be chosen (0x801962E0)
                constexpr uint32_t kSounds = 0x808F4014u, kMenuSound = 0x800D2708u, kMenuBank = 0x800F1618u;
                Call(ctx, kMenuSound, {Guest32(kSounds), Call(ctx, kMenuBank, {mediator}), 0x1Eu, logic, 0u, 0u});
                continue;
            }
            TurnPage(s, (g_sel.page[s] + key + Pages()) % Pages());
            DrawVersusPanel(ctx, logic, s);
        }
        for (uint32_t s = 0; s < 2; ++s) {
            const uint32_t cell = Guest32(logic + kSlotCell + s * kSlotStride);
            if (choosing[s] && ((g_vs.started && !g_vs.choosing[s]) || cell != g_sel.lastCell[s])) g_sel.focus = static_cast<int>(s);
            g_sel.lastCell[s] = cell;
            g_vs.choosing[s] = choosing[s];
            const int n = g_sel.decided[s] ? g_sel.latched[s] : there || s == 0 ? ModAt(g_sel.page[s], cell) : -1;
            g_vs.shown[s] = n;
            if (!choosing[s]) continue;
            // refused by the game's own rule for a number that is in the team already (his team is empty while he chooses the one):
            // a cell without a character, whose number would be "random", and one of the other side's number who may not meet him
            const uint32_t other = s ^ 1u;
            const int base = n >= 0 ? g_chars[static_cast<size_t>(n)].base : (g_sel.page[s] == 0 && cell < kCells ? kCellIds[cell] : -1);
            uint32_t used = 0;
            if (g_sel.page[s] > 0 && n < 0 && cell != kRandomCell) used |= 1u << 30;
            if (g_sel.decided[other] && base >= 0 && base < kBaseCount && base == g_sel.latchedBase[other] &&
                (n >= 0 || g_sel.latched[other] >= 0) && !VersusMayMeet(n, g_sel.latched[other])) {
                used |= 1u << base;
            }
            const uint32_t at = logic + kVsUsed + s * kVsSide;
            if (Guest32(at) != used) Memory::Write32(at, used);
        }
        g_vs.started = g_vs.started || g_vs.choosing[0] || g_vs.choosing[1];
        if (!g_vs.choosing[g_sel.focus] && g_vs.choosing[g_sel.focus ^ 1]) g_sel.focus ^= 1;
    } else {
        for (uint32_t pad = 0; pad < 2; ++pad) PageKey(ctx, pad);  // keep the edge state
        g_vs.choosing[0] = g_vs.choosing[1] = false;
        for (int s = 0; s < 2; ++s) g_vs.shown[s] = g_sel.decided[s] ? g_sel.latched[s] : -1;
    }
    for (uint32_t s = 0; s < 2; ++s) {
        g_vs.state[s] = Guest32(logic + kVsState + s * kVsSide);
        g_vs.row[s] = Guest32(logic + kVsRow + 4u * s);
        // one costume only: the team's entry has to name the slot it is on (決戦 takes it from there)
        const int n = g_sel.latched[s];
        if (g_sel.decided[s] && n >= 0 && !(g_chars[static_cast<size_t>(n)].bothCostumes && g_chars[static_cast<size_t>(n)].moves.costumes == 2)) {
            Memory::Write8(logic + kVsList + s * kVsSide + 0x15u, static_cast<uint8_t>(g_chars[static_cast<size_t>(n)].costume));
        }
    }
    // The random cell must not draw the general an extra character on the other side may not meet. It is drawn twice: while the cursor
    // is on it (the grid's view keeps the number at +0x124 + 4 * side: that one goes into the battle for a player) and at the
    // confirm (0x8019A8EC, which passes over the numbers marked as used; the CPU's). So the first is drawn again, the second passes
    // him over. The bits are ours alone: his team is empty but for "random".
    for (uint32_t s = 0; s < 2; ++s) {
        const uint32_t other = s ^ 1u;
        if (state >= 2u || Guest32(logic + kSlotCell + s * kSlotStride) != kRandomCell) continue;
        const int base = g_sel.decided[other] && g_sel.latched[other] >= 0 && !VersusMayMeet(-1, g_sel.latched[other]) ? g_sel.latchedBase[other] : -1;
        if (g_sel.decided[s]) Memory::Write32(logic + kVsUsed + s * kVsSide, base >= 0 ? 1u << base : 0u);
        if (base >= 0 && Guest32(view + kViewNumber + 4u * s) == static_cast<uint32_t>(base)) {
            Memory::Write32(view + kViewShown + 8u * s, kNoCell);
            static int s_seen = 0;
            if (++s_seen <= 10) RT_LOGF(RT_TAG_MOD, "roster: 決戦: side %u: the random cell drew general %d: again\n", s + 1u, base);
        }
    }
    const int want = g_sel.page[g_sel.focus];
    if (want != g_sel.shownPage || !g_sel.saved) ShowPage(ctx, want);
    if (g_sel.shownPage > 0) {
        for (uint32_t i = 0; i < kNewPanes; ++i) SetVisible(view, kNewPaneFirst + i, false);
    }
    PageFrames(view, 2u);
    ShowPortraits(ctx);
    // The page's title: not on the page of the options, not over the open panel of the left side, which has the place then, and not
    // from the CPU's general on while it has no pages.
    if (grid && !(one >= 2u && one <= 4u) && !(cpu && one >= 7u && one <= 0xCu && !VersusCpuPages())) {
        ShowTitle(ctx, 3u);
    } else {
        SetVisible(view, kTitlePane, false);
        SetVisible(view, kTitleGroupPane, false);
    }
    VersusPictures(ctx, panel);
    SelectVoice(ctx, logic, state);
    if (state < 2u || state == 3u || state == 8u) return;  // (3 and 8: back to the menu, or made anew for a player who joins)
    for (int s = 0; s < 2; ++s) {
        const int n = g_sel.decided[s] ? g_sel.latched[s] : -1;
        g_lastChoice[s] = n;
        if (g_pick[s] == n) continue;
        g_pick[s] = n;
        RT_LOGF(RT_TAG_MOD, "roster: 決戦: side %d confirmed %s (state %u)\n", s + 1, PickName(n), state);
    }
}
