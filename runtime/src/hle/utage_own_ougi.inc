// utage_own_ougi.inc - part of utage_roster.cpp (inside its unnamed namespace).
//
// The game's own generals carry every learned 固有奥義 into the battle and switch between them, as the extra characters
// do (OugiCycle): guard held + 固有奥義, the touch button "Ganti 固有奥義", or the D-pad with that option. With the
// player's option off (Config.toml own_ougi, BASARA_OWN_OUGI=0) nothing here is installed and the game is what it was.
//
// The game's class gets one number, +0x133C (0..2), from the prep's choice, and loads that number's pack in its init:
// archive rom\player\plNNN\plNNN_zab<k> (named by 0x800FD3C8), the body's motion list into +0xFAC, its camera list into
// +0xFC8, the sound bank into the slot 4 + k, on some a weapon's motion list into the weapon's +0x82C (0x80553540).
// uPl014 (Honda) as a mission's enemy changes the number in the battle (0x803F6F38): the same places are written again there. This
// does the same for the players' generals, with the packs loaded once after the init, so a switch loads nothing.
// What a class's init does besides by that number is in OwnClassStart: of the thirty, Keiji (6), Honda (14), 17, 19, Kojuro (23)
// and 29 do something. The runs in 決戦 before 1.0.9 missed Kojuro's: his first one, taken by a switch, ended in its first frame
// until 2026-12-27. So a run has to begin with another one equipped, and to look at the skill itself, not only at the switch.
// A sound of another one's bank that a class asks for at the start of a move is
// its order to end a loop of its own (request entry +8: 1 plays, 2 stops): it must go through.

constexpr uint32_t kPadWordsFn = 0x804AAB30u;                 // slot 126 of uPlayer, no class has its own
constexpr uint32_t kIsPlayer = 0x8013AAD4u;                   // (actor): a player's fighter, his slot is +0x1144
constexpr uint32_t kRowTable = 0x804A6514u;                   // (id) -> the class's command rows, 0x4C bytes each
constexpr uint32_t kPackName = 0x800FD3C8u, kPackNamer = 0x808F34B0u;  // (namer, buffer, id, pack, costume)
constexpr uint32_t kActorLevel = 0x1338u, kActorCostume = 0x148Cu, kActorSlot = 0x1144u;
constexpr uint32_t kLayerCount = 0x807DCA1Cu, kShellsPtr = 0x808F34C8u;  // (unit, motion layers); sShell
constexpr uint32_t kWeaponZabList = 0x82Cu;                   // uPlWep's motion list of pack 5
constexpr int kOwnChoice = 1000;                              // OugiChoice::who of the game's general 0
constexpr uint32_t kOwnInit[kBaseCount] = {
    0x80354788u, 0x8035AD9Cu, 0x80360528u, 0x80368AF8u, 0x80374270u, 0x8038C2A8u, 0x80394D08u, 0x8039CA1Cu,
    0x803AD118u, 0x803B624Cu, 0x803BE49Cu, 0x803CE3B4u, 0x803D2898u, 0x803E0358u, 0x803ED098u, 0x803FF108u,
    0x80412B8Cu, 0x80419C80u, 0x8042ACBCu, 0x80430D58u, 0x8043ABB0u, 0x8043FA28u, 0x804478C0u, 0x804592E8u,
    0x8045F050u, 0x8046E17Cu, 0x80473E08u, 0x80479F30u, 0x8048444Cu, 0x8048D6C0u};
// One skill only: Kenshin, Kasuga, Matsu, Toshiie, Ujimasa, Shingen. For these the HUD names it, and nothing else is done.
constexpr uint32_t kOwnOugiSingle = 1u << 20 | 1u << 21 | 1u << 24 | 1u << 25 | 1u << 26 | 1u << 27;
constexpr int kHonda = 14;  // he changes his form with a skill, and the form goes on after it; a 1.0.9 doesn't switch his

struct OwnOugi {
    uint32_t actor = 0, vtable = 0;
    uint32_t face = 0;                 // his HUD face (cp_face_NNN, in his own archive)
    int id = -1, zab = -1, next = -1;  // the general, the current 固有奥義, the one chosen while the old one still plays
    uint8_t learned = 0;
    bool held = false, muted = false, seen = false;  // as RosterObject's; seen: he has stood in the battle
    uint32_t rows[3] = {}, arc[3] = {}, list[3] = {}, cam[3] = {};  // list and arc: one reference each of ours
    struct Weapon {
        uint32_t actor = 0;
        uint32_t list[3] = {};
        char name[48] = {};
    } wep[12];
    uint32_t weps = 0;
};
OwnOugi g_ownOugi[2];
bool g_ownOugiOn = false;
int g_ownIniting = -1;  // the player whose class init runs: the weapons' lists it loads are noted
const RawDispatchRecord* g_ownInitOriginal[kBaseCount] = {};
const RawDispatchRecord* g_ownWeaponOriginal = nullptr;
const RawDispatchRecord* g_ownPadOriginal = nullptr;

bool OwnOugiAllowed(int id) {
    return id >= 0 && id < kBaseCount && ((kOwnOugiSingle >> id) & 1u) == 0 && (id != kHonda || NetplayCompat::CourseMayDiffer());
}
std::string OwnName(const OwnOugi& o) {
    char name[8];
    std::snprintf(name, sizeof(name), "pl%03d", o.id);
    return name;
}
OwnOugi* OwnOf(uint32_t actor) {
    for (OwnOugi& o : g_ownOugi) {
        if (actor != 0 && o.actor == actor && Guest32(actor) == o.vtable) return &o;
    }
    return nullptr;
}
int OwnShown(const OwnOugi& o) { return o.next >= 0 ? o.next : o.zab; }

// A place of the game's that owns one reference: the new one gets its own, the old one's goes.
void OwnPut(CpuContext* ctx, uint32_t place, uint32_t resource) {
    const uint32_t was = Guest32(place);
    if (was == resource) return;
    if (resource != 0) Call(ctx, kAddRef, {resource});
    Memory::Write32(place, resource);
    if (was != 0) Call(ctx, kRelease, {was});
}
bool OwnPlaying(const OwnOugi& o) {  // OugiPlaying, with the game's own rows
    const uint32_t state = Guest8(o.actor + kStateByte);
    if (o.id == kHonda) {  // the time left of each of his forms
        for (uint32_t at : {0x14F0u, 0x14F4u, 0x14F8u, 0x14FCu}) {
            if (GuestF32(o.actor + at) > 0.0f) return true;
        }
    }
    if (state < 150u || o.zab < 0) return false;
    const uint32_t list = Guest32(o.actor + kZabList);
    if ((list != 0 && Guest32(o.actor + 0x2F4u + 16u) == list) || Guest32(o.actor + 0x1490u) == 5u) return true;
    for (uint32_t e = o.rows[o.zab] + 0x10u, i = 0; i < 14u && Guest8(e) != 0xFFu; ++i, e += 4u) {
        if (150u + Guest8(e) == state) return true;
    }
    return false;
}
void OwnUse(CpuContext* ctx, OwnOugi& o, int z) {
    const uint32_t self = o.actor;
    o.zab = z;
    o.next = -1;
    Memory::Write32(self + kZabWazaNo, static_cast<uint32_t>(z));
    Memory::Write32(self + kTree + 4u + 4u * 5u, o.rows[z]);
    OwnPut(ctx, self + kZabList, o.list[z]);
    Memory::Write32(self + kZabCamera, o.cam[z]);
    for (uint32_t i = 0; i < o.weps; ++i) {
        const uint32_t w = o.wep[i].actor;
        bool his = false;  // still one of his weapons
        for (uint32_t k = 0; k < 12u && !his; ++k) his = w != 0 && Guest32(self + 0x880u + 4u * k) == w;
        if (his && Guest32(Guest32(w) + 0x88u) == kPlWepLoadMotions) OwnPut(ctx, w + kWeaponZabList, o.wep[i].list[z]);
    }
    if (o.id == kHonda && o.list[z] != 0) {  // 0x803F7148: the skills play from bank 5, his and his weapons'
        CallVt(ctx, self, kVtSetBank, {self, o.list[z], 5u});
        for (uint32_t at : {0x884u, 0x888u}) {
            const uint32_t weapon = Guest32(self + at);
            if (weapon != 0 && (at == 0x884u || z == 0)) CallVt(ctx, weapon, 0x8Cu, {weapon, 5u, 5u});
        }
    }
    RT_LOGF(RT_TAG_MOD, "own skills: %s %s 固有奥義 %d taken in state %u (motion list %08X, camera %08X)\n", OwnName(o).c_str(),
            Stamp().c_str(), z, Guest8(self + kStateByte), o.list[z], o.cam[z]);
}
void OwnOrder(const OwnOugi& o, uint8_t (&order)[3]) {
    int levels[3];
    for (int k = 0; k < 3; ++k) levels[k] = static_cast<int>(Guest32(o.rows[k] + 4u));
    PageOrder(levels, order);
}
void OwnStep(CpuContext* ctx, OwnOugi& o, int dir) {
    const int shown = OwnShown(o);
    uint8_t order[3];
    OwnOrder(o, order);
    for (int k = 1; k <= 2; ++k) {
        const int z = PageStep(order, shown, dir * k);
        if (((o.learned >> z) & 1u) == 0 || o.list[z] == 0) continue;
        OugiChosen(static_cast<uint32_t>(&o - g_ownOugi), kOwnChoice + o.id, z);
        if (!OwnPlaying(o)) {
            OwnUse(ctx, o, z);
            return;
        }
        o.next = z != o.zab ? z : -1;
        RT_LOGF(RT_TAG_MOD, "own skills: %s %s 固有奥義 %d chosen in state %u: taken when the running one is over\n",
                OwnName(o).c_str(), Stamp().c_str(), z, Guest8(o.actor + kStateByte));
        return;
    }
}

void OwnRelease(CpuContext* ctx, OwnOugi& o) {
    for (int k = 0; k < 3; ++k) {
        for (uint32_t r : {o.list[k], o.arc[k]}) {
            if (r != 0) Call(ctx, kRelease, {r});
        }
        for (uint32_t i = 0; i < o.weps; ++i) {
            if (o.wep[i].list[k] != 0) Call(ctx, kRelease, {o.wep[i].list[k]});
        }
    }
    if (o.actor != 0) RT_LOGF(RT_TAG_MOD, "own skills: %s left: his packs let go\n", OwnName(o).c_str());
    o = {};
}

// The names and the numbers for the HUD beside his gauge (DrawZabHud), built once per general from the game's own files: his
// name texture (rom\jpn\tenka\waza_name_plNNN, rows of 24 lines, the first three = his 固有奥義), so a translation patch
// shows its own names. Laid out as a character's zab_hud.rgba: names 492x56, the slots' glyphs 64x64 at y 336.
constexpr uint32_t kDtiPalette = 0x809BE9D8u;
constexpr int kOwnArtFirst = 1000;  // ZabHudState::character of the game's general 0
// 壱 弐 参, 48x48, 4 bits of coverage each (Noto Sans SC Bold, SIL Open Font License), base64
constexpr char kOwnGlyphs[] =
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAqqpgAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAA//+QAAAAAAAAAAAAAAAAAAAAAAAAAAAA//+QAAAAAAAAAAAAAAAAAADd3d3d3d3d///93d3d3d3dcAAAAAAAAAD///////////"
    "//////////gAAAAAAAAAD/////////////////////gAAAAAAAAAD/////////////////////gAAAAAAAAAAAAAAAAAAA//+QAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAA//+QAAAAAAAAAAAAAAAAAAAABHd3d3d3///3d3d3d3UAAAAAAAAAAAAACv////////////////sAAAAAAAAAAAAACv////////"
    "////////sAAAAAAAAAAAAACv////////////////sAAAAAAAAAAAAABFVVVVVVVVVVVVVVVVQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAH/////////////////////cAAAAAAAAAH/////////////////////cAAAAAAAAAH/////////////////////cAAAAAAAAAH//93d3d3d3d"
    "3d3d3d3f//cAAAAAAAAAH//zAzMxAAAAAAAAAAAP//cAAAAAAAAAH//zD//3AAAAAAF4AAAP//cAAAAAAAAAH//zD//3AAAAFa//oAAP//cAAAAA"
    "AAAAGIiCD//3AAJr/////BAIiIQAAAAAAAAAAAAAD//7eu///////FAAAAAAAAAAAAAAAAAAD//////////YMAAAAAAAAAAAAAAAAAAAD///////"
    "2mIAAAAAAAAAAAAAAAAAAAAAD////sliAAAAAAEAAAAAAAAAAAAAAAAAD//8IAAAAAAAAA2TAAAAAAAAAAAAAAAAD//3AAAAAAAAAB//5QAAAAAA"
    "AAAAAAAAD//3AAAAAAAAAE//9QAAAAAAAAAAAAAADv/8MQAAAAAAE9//8gAAAAAAAAAAAAAAC///////////////0AAAAAAAAAAAAAAABv//////"
    "////////cAAAAAAAAAAAAAAAAK/////////////7AAAAAAAAAAAAAAAAAASc7////////9tQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAABERDAAAAAAAAAAAAAAAAAAAAAAAAAAAAD//9AAmyAAAAAAAA"
    "AAAAAA/////////QDv/9As/+QAAAAAAAAAAAAA/////////QDv/9CP//9QAAAAAAAAAAAA/////////QDv/9AI///2AAAAAAAAAAAA/////////Q"
    "Df/9AAf///UAAAAAAAAAAAAAAAAAAAAADf/9AAB///cAAAAAAAAAAAAAAAAAAAAADf/+AAAI/2AAAAAAAAAAAAAAAAAAAAAADP/+AAAAtAAAAAAA"
    "AAAAAAAAAAAAAAAADP//AAAAAAAAAAAAAAAAf/////////////////////9gAAAAAAAAf/////////////////////9gAAAAAAAAf///////////"
    "//////////9gAAAAAAAAf/////////////////////9gAAAAAAAAJERERERERERESv//pEREREQgAAAAAAAAAAAAAAAAAAAABf//gAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAA///oAAAAAAAAAAAAAAAAAAAAAAAAAAAAf//wAAAAAAAAAAAAAAAAD/////////wAO//4AAAAAAAAAAAAAAAAD/////////w"
    "AM//8QAAAAAAAAAAAAAAAD/////////wAK//9AAAAAAAAAAAAAAAAD/////////wAH//9wAAAAAAAAAAAAAAAAIiIiIiIiIgAE//+gAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAB///QAAAQAAAAAAAAAAAAAAAAAAAAAAAAz//yAADTAAAAAAAAAAAAAAAAAAAAAAAAj//2AAH/gQAAAAAAAAAAAAAAAAAAAA"
    "EAT//8AAL//gAAAAAAAAAAAAAAAAJXrfUADv//MAP//gAAAAAAAAAAAAJXrP////YACP//oAb//AAAAAAAAAFXrO////////cAAv//9gr/+QAAAA"
    "AAAAH///////////gAAK///9//9gAAAAAAAADP///////adBAAAC7/////8QAAAAAAAACP///9p0EAAAAAAAb/////oAAAAAAAAABOyWMQAAAAAA"
    "AAAAB////+IAAAAAAAAAAAAAAAAAAAAAAAAAADrv2SAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAIQAAAAAAAAAAAAAAAAAAAAAAAAAAAAAG/+zAAAEAAAAAAAAAAAAAAAAAAAAAAAD3///MAPPsgAAAAAAAAAA"
    "AAAAAAAAAAB////kAI///lAAAAAAAAAAAAAAAAAAACv///sQACz///kAAAAAAAAAAAAAAAAAGP///mAAAACP///CAAAAAAAAAAAAAAA47///+pmq"
    "q7vP///+QAAAAAAAAAAAAAB/////////////////9QAAAAAAAAAAAAAv/////////////////2AAAAAAAAAAAAAP////////7dy7qp///nAAAAAA"
    "AAAAAAAJqGVEv//2AAAAAACfoQAAAAAAAAAAAAAAAAAB7//hAAAAAAADAAAAAAAAAAAADu7u7u7v///+7u7u7u7u7u6gAAAAAAAAD///////////"
    "//////////+wAAAAAAAAD/////////////////////+wAAAAAAAAD/////////////////////+wAAAAAAAAAAAAAK///iAAAAP//+MAAAAAAAAA"
    "AAAAAAAAG///9QADqRBv//5QAAAAAAAAAAAAAAACz///gDfP/+gY///3AAAAAAAAAAAAAABe///+nf////sgr///sgAAAAAAAAAAADv/////////"
    "+jAACv///4EAAAAAAAAAOv////7////HEAdgAI////6BAAAAAAAAX////kCP63IAF9/9YAb////BAAAAAAAABf//oQAEAAFa7///0wAs//0QAAAA"
    "AAAAAG/VAAABSL/////nAAAAbuIAAAAAAAAAAAQAAYvv/////+gQBcYQATAAAAAAAAAAAAAAAJ//////tQABn//nEAAAAAAAAAAAAAAAAAz//+ph"
    "AAKO///7EAAAAAAAAAAAAAAAAAPqYwAAFr////+AAAAAAAAAAAAAAAAAAAAAACWM/////8MAAAAAAAAAAAAAAAAAATRpvf//////1gAAAAAAAAAA"
    "AAAAAAAJ//////////+kAAAAAAAAAAAAAAAAAAAC7///////6mEAAAAAAAAAAAAAAAAAAAAAj////+tzAAAAAAAAAAAAAAAAAAAAAAAAL+uXQQAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"
    "AAAAAAAAAAAAAAAA";
std::vector<uint8_t> g_ownArt[kBaseCount];  // 512x512 RGBA
std::atomic<uint32_t> g_ownArtReady{0};  // a bit per general: the picture is complete
uint32_t g_ownArtTried = 0;

// The data of a resource's BRRES member ("TEX0", "PLT0"): 0 when it isn't there.
uint32_t OwnMember(uint32_t resource, uint32_t magic) {
    const uint32_t buf = resource != 0 && Memory::Contains(resource + 0x60u, 4u) ? Guest32(resource + 0x60u) : 0u;
    for (uint32_t off = 0; buf != 0 && off < 0x400u && Memory::Contains(buf + off, 0x24u); off += 4u) {
        if (Guest32(buf + off) == magic) return buf + off;
    }
    return 0;
}
// A texel of a palette: IA8, RGB565 or RGB5A3.
std::array<uint8_t, 4> OwnColour(uint32_t v, uint32_t format) {
    const auto c = [](uint32_t x, uint32_t top) { return static_cast<uint8_t>((x & top) * 255u / top); };
    if (format == 0u) return {c(v, 255u), c(v, 255u), c(v, 255u), c(v >> 8, 255u)};
    if (format == 1u) return {c(v >> 11, 31u), c(v >> 5, 63u), c(v, 31u), 255u};
    if ((v & 0x8000u) != 0) return {c(v >> 10, 31u), c(v >> 5, 31u), c(v, 31u), 255u};
    return {c(v >> 8, 15u), c(v >> 4, 15u), c(v, 15u), c(v >> 12, 7u)};
}
void OwnMakeArt(CpuContext* ctx, int id) {
    if (((g_ownArtTried >> id) & 1u) != 0) return;
    g_ownArtTried |= 1u << id;
    const uint32_t resource = Guest32(kResourcePtr);
    char arcName[64], name[64];
    std::snprintf(arcName, sizeof(arcName), "rom\\jpn\\tenka\\waza_name_pl%03d", id);
    std::snprintf(name, sizeof(name), "id\\texture\\jpn\\waza\\waza_%03d_ID_HQ", id);
    const uint32_t arc = CallWithString(ctx, kGetResource, arcName, {resource, kDtiArchive}, {1u});
    if (arc == 0) {
        RT_LOGF(RT_TAG_MOD, "own skills: %s is not there: no names in the HUD\n", arcName);
        return;
    }
    const uint32_t texture = CallWithString(ctx, kFindResource, name, {resource, kDtiTexture}, {});
    const uint32_t palette = CallWithString(ctx, kFindResource, name, {resource, kDtiPalette}, {});
    const uint32_t tex = OwnMember(texture, 0x54455830u), pal = OwnMember(palette, 0x504C5430u);
    const uint32_t w = tex != 0 ? Guest16(tex + 0x1Cu) : 0u, h = tex != 0 ? Guest16(tex + 0x1Eu) : 0u;
    const uint32_t format = tex != 0 ? Guest32(tex + 0x20u) : 0u, colours = pal != 0 ? Guest16(pal + 0x1Cu) : 0u;
    const uint32_t data = tex != 0 ? tex + Guest32(tex + 0x10u) : 0u, entries = pal != 0 ? pal + Guest32(pal + 0x10u) : 0u;
    constexpr uint32_t kW = 512u, kH = 512u, kRow = 24u, kNameW = 492u, kNameH = 56u;
    // C4 (8) or C8 (9), as the game's own names: anything else a mod brings is left alone
    const bool ok = (format == 8u || format == 9u) && w >= 64u && w <= 1024u && h >= 3u * kRow && colours != 0 && colours <= 256u &&
                    Memory::Contains(data, w * h / (format == 8u ? 2u : 1u)) && Memory::Contains(entries, colours * 2u);
    std::vector<uint8_t>& art = g_ownArt[id];
    if (ok) {
        const uint32_t palFormat = Guest32(pal + 0x18u);
        std::vector<std::array<float, 4>> src(static_cast<size_t>(w) * 3u * kRow);  // premultiplied
        for (uint32_t y = 0; y < 3u * kRow; ++y) {
            for (uint32_t x = 0; x < w; ++x) {
                const uint32_t blockH = format == 8u ? 8u : 4u, across = (w + 7u) / 8u;
                const uint32_t at = data + ((y / blockH) * across + x / 8u) * 32u +
                                    (format == 8u ? (y % 8u) * 4u + (x % 8u) / 2u : (y % 4u) * 8u + x % 8u);
                uint32_t index = Guest8(at);
                if (format == 8u) index = (x & 1u) == 0 ? index >> 4 : index & 15u;
                const std::array<uint8_t, 4> c = index < colours ? OwnColour(Guest16(entries + 2u * index), palFormat) : std::array<uint8_t, 4>{};
                const float a = static_cast<float>(c[3]) / 255.0f;
                src[static_cast<size_t>(y) * w + x] = {c[0] * a, c[1] * a, c[2] * a, static_cast<float>(c[3])};
            }
        }
        art.assign(static_cast<size_t>(kW) * kH * 4u, 0);
        for (uint32_t k = 0; k < 3u; ++k) {
            uint32_t used = 1;  // his longest name decides nothing: each row is narrowed only when it is wider than its place
            for (uint32_t y = 0; y < kRow; ++y) {
                for (uint32_t x = used; x < w; ++x) {
                    if (src[static_cast<size_t>(k * kRow + y) * w + x][3] > 40.0f) used = x + 1u;
                }
            }
            const float sy = static_cast<float>(kRow) / kNameH, sx = std::max(sy, static_cast<float>(used + 2u) / kNameW);
            for (uint32_t y = 0; y < kNameH; ++y) {
                for (uint32_t x = 0; x < kNameW; ++x) {
                    const float fx = (static_cast<float>(x) + 0.5f) * sx - 0.5f, fy = (static_cast<float>(y) + 0.5f) * sy - 0.5f;
                    const int x0 = static_cast<int>(std::floor(fx)), y0 = static_cast<int>(std::floor(fy));
                    std::array<float, 4> sum = {};
                    for (int j = 0; j < 4; ++j) {
                        const int px = x0 + (j & 1), py = y0 + (j >> 1);
                        if (px < 0 || py < 0 || px >= static_cast<int>(w) || py >= static_cast<int>(kRow)) continue;
                        const float part = ((j & 1) != 0 ? fx - x0 : 1.0f - (fx - x0)) * ((j >> 1) != 0 ? fy - y0 : 1.0f - (fy - y0));
                        const std::array<float, 4>& c = src[static_cast<size_t>(k * kRow + static_cast<uint32_t>(py)) * w + static_cast<uint32_t>(px)];
                        for (int i = 0; i < 4; ++i) sum[i] += part * c[i];
                    }
                    uint8_t out[4] = {};
                    const float a = sum[3] / 255.0f;
                    for (int i = 0; i < 3 && a > 0.0f; ++i) out[i] = static_cast<uint8_t>(std::clamp(sum[i] / a + 0.5f, 0.0f, 255.0f));
                    out[3] = static_cast<uint8_t>(std::clamp(sum[3] + 0.5f, 0.0f, 255.0f));
                    for (uint32_t row : {kNameH * k, kNameH * (k + 3u)}) {  // the kanji rows and the romaji rows: the same names
                        std::memcpy(&art[(static_cast<size_t>(row + y) * kW + x) * 4u], out, 4);
                    }
                }
            }
        }
        std::vector<uint8_t> bits;
        uint32_t word = 0, have = 0;
        for (const char* p = kOwnGlyphs; *p != 0 && *p != '='; ++p) {
            const char ch = *p;
            const uint32_t v = ch >= 'a' ? ch - 'a' + 26u : ch >= 'A' ? ch - 'A' : ch >= '0' ? ch - '0' + 52u : ch == '+' ? 62u : 63u;
            word = word << 6 | v;
            if ((have += 6u) >= 8u) bits.push_back(static_cast<uint8_t>(word >> (have -= 8u)));
        }
        for (uint32_t k = 0; k < 3u; ++k) {
            for (uint32_t y = 0; y < 48u; ++y) {
                for (uint32_t x = 0; x < 48u; ++x) {
                    const size_t at = (k * 48u + y) * 24u + x / 2u;
                    const uint32_t v = at < bits.size() ? ((x & 1u) == 0 ? bits[at] >> 4 : bits[at] & 15u) : 0u;
                    uint8_t* out = &art[(static_cast<size_t>(336u + 8u + y) * kW + 64u * k + 8u + x) * 4u];
                    out[0] = out[1] = out[2] = 255;
                    out[3] = static_cast<uint8_t>(v * 17u);
                }
            }
        }
        g_ownArtReady.fetch_or(1u << id, std::memory_order_release);
    }
    RT_LOGF(RT_TAG_MOD, "own skills: pl%03d names %s (%ux%u format %u, %u colours)\n", id, ok ? "made" : "not made: other picture", w, h, format, colours);
    // The references of the two searches (0x800D0D88). Kept, his names stayed in the memory under this name for good, and the pause
    // page of an extra character with his number, who brings a picture of the same name, showed them as his (seen 29 Dec 2026: Azai with
    // the moves of the general before him). A 1.0.9 beside us keeps them.
    for (const uint32_t r : {palette, texture}) {
        if (r != 0 && NetplayCompat::CourseMayDiffer()) Call(ctx, kRelease, {r});
    }
    Call(ctx, kRelease, {arc});
}

// What a class's init does beside the pack when its number is one certain skill's, done here when that skill is learned but
// not the equipped one. Nothing else reads these places, so they stay for the whole battle.
void OwnClassStart(CpuContext* ctx, const OwnOugi& o, uint32_t equipped) {
    const uint32_t self = o.actor;
    const auto added = [&](uint32_t k) { return ((o.learned >> k) & 1u) != 0 && k != equipped; };
    if ((o.id == 17 || o.id == 19 || o.id == 29) && added(2) && o.list[2] != 0) {  // 0x80419FD8, 0x80430FA8, 0x8048DA74
        CallVt(ctx, self, kVtSetBank, {self, o.list[2], 5u});  // the third skill's motions as the body's bank 5 too
        const uint32_t weapon = o.id == 17 ? Guest32(self + 0x88Cu) : o.id == 29 ? Guest32(self + 0x880u) : 0u;
        if (o.id == 29) {
            Call(ctx, kLayerCount, {self, 2u});
            if (weapon != 0) Call(ctx, kLayerCount, {weapon, 2u});
        }
        for (uint32_t i = 0; weapon != 0 && i < o.weps; ++i) {  // the weapon's own from its list of that skill
            if (o.wep[i].actor != weapon || o.wep[i].list[2] == 0) continue;
            const uint32_t was = Guest32(weapon + kWeaponZabList);
            Memory::Write32(weapon + kWeaponZabList, o.wep[i].list[2]);
            CallVt(ctx, weapon, 0x8Cu, {weapon, 5u, 5u});
            Memory::Write32(weapon + kWeaponZabList, was);
            break;
        }
    }
    // Kojuro 0x804595F4: the first skill plays from the body's bank 5 (his own item puts it there too, 0x804596F0). A 1.0.9 leaves it empty
    if (o.id == 23 && added(0) && o.list[0] != 0 && Guest32(self + 0x2F4u + 4u * 5u) == 0 && NetplayCompat::CourseMayDiffer()) {
        CallVt(ctx, self, kVtSetBank, {self, o.list[0], 5u});
    }
    if (o.id == kHonda && added(0) && Guest32(self + 0x888u) == 0) {  // 0x803ED310: the first skill's own weapon
        const StackBytes out(ctx, 0x20u);
        for (uint32_t i = 0; i < 3u; ++i) Memory::Write32(out.at + 4u * i, 0xFFFFFFFFu);
        const uint32_t name = Call(ctx, 0x803ECE08u, {2u, Guest32(self + 0x1340u), out.at, out.at + 4u, out.at + 8u});
        CallStack(ctx, 0x80115D4Cu, {self, name, 0x809247E0u, 2u, 1u, Guest32(out.at), 0u, 0u}, {1u});
        if (const uint32_t weapon = Guest32(self + 0x888u); weapon != 0) {
            CallVt(ctx, weapon, 0x88u, {weapon, 0x8084C93Bu, 0u});  // motion\pl014\wp014_08, the first skill's
            CallVt(ctx, weapon, 0x8Cu, {weapon, 5u, 5u});
            Memory::Write32(weapon + 4u, Guest32(weapon + 4u) & ~0x00020000u);
            if (const uint32_t player = Call(ctx, 0x8015C478u, {self}); player != 0) Call(ctx, 0x80098A30u, {player, weapon, 3u});
        }
    }
    if (o.id == 6 && added(0) && Guest32(self + 0x888u) == 0) {  // Keiji 0x80394E80: the first skill's own weapon
        const StackBytes name(ctx, 0x40u);
        const char* const text = "model\\game\\pl006\\wp006_14";
        for (uint32_t i = 0; i <= std::strlen(text); ++i) Memory::Write8(name.at + i, static_cast<uint8_t>(text[i]));
        CallStack(ctx, 0x80115D4Cu, {self, name.at, 0x809247C0u, 2u, 1u, 0x34u, 0u, 0u}, {1u});
    }
    if (o.id == 6 && added(2) && Guest32(self + 0x1500u) == 0) {  // 0x80394EC0: the third one's things to throw
        const uint32_t shells = Guest32(kShellsPtr);
        if (shells != 0) Memory::Write32(self + 0x1500u, Call(ctx, 0x801105F8u, {shells, 0x80922128u, self, 5u, ((Guest32(self + 4u) >> 22) & 0x7Fu) + 1u}));
    }
}

// After the class's init of a player's fighter: the packs of the other learned skills, as the init loads the equipped one's.
void OwnLoad(CpuContext* ctx, OwnOugi& o, uint32_t self, int id) {
    const uint32_t resource = Guest32(kResourcePtr), table = Call(ctx, kRowTable, {static_cast<uint32_t>(id)});
    if (resource == 0 || table == 0) {
        o = {};
        return;
    }
    o.actor = self;
    o.vtable = Guest32(self);
    o.id = id;
    static const char* const s_level = std::getenv("BASARA_OWN_OUGI_LEVEL");  // PC tests: this level for the fight
    if (s_level != nullptr && *s_level != 0) Memory::Write32(self + kActorLevel, static_cast<uint32_t>(std::atoi(s_level)));
    const int level = static_cast<int>(Guest32(self + kActorLevel));
    const uint32_t equipped = Guest32(self + kZabWazaNo);
    for (int k = 0; k < 3; ++k) {
        o.rows[k] = table + 0x4Cu * static_cast<uint32_t>(5 + k);
        if (k > 0 && ((kOwnOugiSingle >> id) & 1u) != 0) continue;  // his other two rows are empty or the first one again
        if (level >= static_cast<int>(Guest32(o.rows[k] + 4u))) o.learned |= static_cast<uint8_t>(1u << k);
    }
    if (equipped <= 2u) o.learned |= static_cast<uint8_t>(1u << equipped);
    RT_LOGF(RT_TAG_MOD, "own skills: %s %s player %u, level %d, equipped %d, learned %u, rows %08X (levels %u %u %u), tree button 5 %08X, "
            "%u weapon lists\n", OwnName(o).c_str(), Stamp().c_str(), Guest32(self + kActorSlot) + 1u, level, static_cast<int>(equipped),
            o.learned, o.rows[0], Guest32(o.rows[0] + 4u), Guest32(o.rows[1] + 4u), Guest32(o.rows[2] + 4u),
            Guest32(self + kTree + 4u + 4u * 5u), o.weps);
    // none: nothing to show. One: nothing to switch, only the HUD names it (a 1.0.9 beside us leaves him alone)
    if (o.learned == 0 || ((o.learned & (o.learned - 1u)) == 0 && !NetplayCompat::CourseMayDiffer())) {
        o = {};
        return;
    }
    OwnMakeArt(ctx, id);
    {
        char face[64];
        std::snprintf(face, sizeof(face), "id\\texture\\jpn\\cp_face\\cp_face_%03d_ID_HQ", id);
        o.face = CallWithString(ctx, kFindResource, face, {resource, kDtiTexture}, {});
    }
    if (!OwnOugiAllowed(id)) {
        o.zab = 0;  // the frame asks for a number; the HUD takes his own word
        return;
    }
    LogHeaps("before the own skills' packs");
    const uint32_t namer = Guest32(kPackNamer), costume = Guest32(self + kActorCostume);
    for (int k = 0; k < 3; ++k) {
        if (((o.learned >> k) & 1u) == 0) continue;
        char list[64], name[80] = {};
        std::snprintf(list, sizeof(list), "motion\\pl%03d\\pl%03d_zab%02d", id, id, k);
        if (static_cast<uint32_t>(k) == equipped) {
            o.list[k] = Guest32(self + kZabList);
            o.cam[k] = Guest32(self + kZabCamera);
            if (o.list[k] != 0) Call(ctx, kAddRef, {o.list[k]});
        } else {
            {
                const StackBytes buffer(ctx, 0x80u);
                Call(ctx, kPackName, {namer, buffer.at, static_cast<uint32_t>(id), 4u + static_cast<uint32_t>(k), costume});
                for (uint32_t i = 0; i + 1u < sizeof(name); ++i) {
                    name[i] = static_cast<char>(Guest8(buffer.at + i));
                    if (name[i] == 0) break;
                }
            }
            o.arc[k] = CallWithString(ctx, kGetResource, name, {resource, kDtiArchive}, {1u});
            if (o.arc[k] == 0) {
                RT_LOGF(RT_TAG_MOD, "own skills: %s: pack %s is not there\n", OwnName(o).c_str(), name);
                o.learned &= static_cast<uint8_t>(~(1u << k));
                continue;
            }
            o.list[k] = CallWithString(ctx, kGetResource, list, {resource, kDtiMotionList}, {0x80u});
            o.cam[k] = CallWithString(ctx, kFindResource, list, {resource, kDtiCameraList}, {});
            const uint32_t slot = 4u + static_cast<uint32_t>(k);
            if (Guest32(self + kSeBankSlots + 4u * slot) == 0) {
                char se[80];
                std::snprintf(se, sizeof(se), "sound\\se\\pl\\pl%03d\\se_pl%03d_zab%02d", id, id, k);
                const uint32_t bank = CallWithString(ctx, kGetResource, se, {resource, kDtiSoundBank}, {1u});
                if (bank != 0) {
                    Call(ctx, kSetSeBank, {self, bank, slot});
                    MotionSeBank(ctx, self, slot, bank);
                    Call(ctx, kRelease, {bank});
                }
            }
            Memory::Write8(self + 0xF58u + static_cast<uint32_t>(k), 1);  // "this pack is in", as the init sets for the equipped
        }
        std::string weapons;
        for (uint32_t i = 0; i < o.weps; ++i) {
            char sub[64], text[16];
            std::snprintf(sub, sizeof(sub), "%s_zab%02d", o.wep[i].name, k);
            if (static_cast<uint32_t>(k) == equipped) {
                o.wep[i].list[k] = Guest32(o.wep[i].actor + kWeaponZabList);
                if (o.wep[i].list[k] != 0) Call(ctx, kAddRef, {o.wep[i].list[k]});
            } else {
                o.wep[i].list[k] = CallWithString(ctx, kGetResource, sub, {resource, kDtiMotionList}, {0x80u});
            }
            std::snprintf(text, sizeof(text), " %08X", o.wep[i].list[k]);
            weapons += text;
        }
        RT_LOGF(RT_TAG_MOD, "own skills: %s 固有奥義 %d: archive %s %08X, motion list %08X, camera %08X, SE bank %08X, weapon lists%s\n",
                OwnName(o).c_str(), k, name, o.arc[k], o.list[k], o.cam[k],
                Guest32(self + kSeBankSlots + 16u + 4u * static_cast<uint32_t>(k)), weapons.empty() ? " none" : weapons.c_str());
    }
    OwnClassStart(ctx, o, equipped);
    o.zab = equipped <= 2u ? static_cast<int>(equipped) : -1;
    if (o.zab < 0) {  // none equipped: the first learned one, as for the extra characters
        uint8_t order[3] = {0, 1, 2};
        if (NetplayCompat::CourseMayDiffer()) OwnOrder(o, order);
        for (int i = 0; i < 3 && o.zab < 0; ++i) {
            const int k = order[i];
            if (((o.learned >> k) & 1u) != 0 && o.list[k] != 0) OwnUse(ctx, o, k);
        }
    }
    LogHeaps("after the own skills' packs");
}

template <int Id>
void OwnInitHook(CpuContext* ctx) {
    const uint32_t self = static_cast<uint32_t>(ctx->gpr[3]);
    const uint32_t slot = Guest32(self + kActorSlot);
    // an extra character on this base has his own switching; the other fighters of a class are the game's
    const bool player = (OwnOugiAllowed(Id) || NetplayCompat::CourseMayDiffer()) && slot < 2u && FindRosterObject(self) == nullptr &&
                        (Call(ctx, kIsPlayer, {self}) & 0xFFu) != 0;
    if (player) {
        OwnRelease(ctx, g_ownOugi[slot]);
        if (OwnOugiAllowed(Id)) g_ownIniting = static_cast<int>(slot);
    }
    ctx->gpr[3] = self;
    {
        const OugiInitChoice choice(player && OwnOugiAllowed(Id) ? slot : 2u, kOwnChoice + Id);
        CallRecord(g_ownInitOriginal[Id], ctx);
    }
    g_ownIniting = -1;
    if (!player) return;
    const uint32_t r3 = static_cast<uint32_t>(ctx->gpr[3]);
    OwnLoad(ctx, g_ownOugi[slot], self, Id);
    ctx->gpr[3] = r3;
}
template <int... B>
constexpr std::array<RawDispatchRecord, sizeof...(B)> MakeOwnInitRecords(std::integer_sequence<int, B...>) {
    return {RawDispatchRecord{kOwnInit[B], &OwnInitHook<B>, kPpcAllNonvolatileFprMask, false}...};
}
const std::array<RawDispatchRecord, kBaseCount> kOwnInitRecords = MakeOwnInitRecords(std::make_integer_sequence<int, kBaseCount>{});

// uPlWep's loader (weapon, list name, number): the name and the weapon noted while a player's class init runs.
void OwnWeaponHook(CpuContext* ctx) {
    if (g_ownIniting >= 0) {
        OwnOugi& o = g_ownOugi[g_ownIniting];
        const uint32_t weapon = static_cast<uint32_t>(ctx->gpr[3]), name = static_cast<uint32_t>(ctx->gpr[4]);
        if (o.weps < std::size(o.wep)) {
            OwnOugi::Weapon& w = o.wep[o.weps++];
            w = {};
            w.actor = weapon;
            for (uint32_t i = 0; i + 1u < sizeof(w.name); ++i) {
                w.name[i] = static_cast<char>(Guest8(name + i));
                if (w.name[i] == 0) break;
            }
        }
    }
    CallRecord(g_ownWeaponOriginal, ctx);
}
const RawDispatchRecord kOwnWeaponRecord{kPlWepLoadMotions, &OwnWeaponHook, kPpcAllNonvolatileFprMask, false};

// Guard held + a fresh 固有奥義 press (OugiInput): read at each frame head and again when his button words are made.
void OwnInput(CpuContext* ctx, OwnOugi& o) {
    const uint32_t pad = Guest32(kPadPtr), player = PadOf(o.actor, static_cast<uint32_t>(&o - g_ownOugi));
    if (pad == 0 || o.zab < 0 || !OwnOugiAllowed(o.id) || (o.learned & (o.learned - 1u)) == 0) return;
    if (WaitsOffField(o.actor)) {  // as OugiInput
        o.muted = false;
        o.held = true;
        return;
    }
    const auto held = [&](uint32_t action) { return (Call(ctx, kPadHeld, {pad, player, action}) & 0xFFu) != 0; };
    const bool ougi = held(kPadOugi);
    if (!ougi) {
        o.muted = false;
    } else if (!o.held && held(kPadGuard)) {
        o.muted = true;
        if (TakesSwitch()) OwnStep(ctx, o, 1);
    }
    o.held = ougi;
}
void OwnPadWords(CpuContext* ctx) {
    const uint32_t self = static_cast<uint32_t>(ctx->gpr[3]);
    if (OwnOugi* o = OwnOf(self)) {
        OwnInput(ctx, *o);
        if (o->muted) Memory::Write32(self + kNewPress, Guest32(self + kNewPress) & ~0x200u);
        if (o->next >= 0 && !OwnPlaying(*o)) OwnUse(ctx, *o, o->next);
        ctx->gpr[3] = self;
    }
    CallRecord(g_ownPadOriginal, ctx);
}
const RawDispatchRecord kOwnPadRecord{kPadWordsFn, &OwnPadWords, kPpcAllNonvolatileFprMask, false};

// This player's fighter stands in a battle and has something to switch.
bool OwnInBattle(const OwnOugi& o) {
    const uint32_t mediator = Guest32(kMediatorPtr);
    const uint32_t info = mediator != 0 ? Guest32(mediator + 0x230u + 4u * static_cast<uint32_t>(&o - g_ownOugi)) : 0u;
    return o.actor != 0 && o.zab >= 0 && info != 0 && Guest32(info + 0x1C0u) == o.actor && Guest32(o.actor) == o.vtable;
}
bool g_ownArrowHeld[2][2] = {};
// PC tests: BASARA_OWN_OUGI_TRACE=1 logs his state, body motion and pack as they change
void OwnTrace(const OwnOugi& o) {
    static const bool s_on = EnvOn("BASARA_OWN_OUGI_TRACE");
    if (!s_on) return;
    static uint32_t s_last[2][3] = {};
    const uint32_t self = o.actor, state = Guest8(self + kStateByte), bank4 = Guest32(self + 0x2F4u + 16u);
    const uint32_t motion = Guest16(self + kMotionLayer);
    uint32_t(&last)[3] = s_last[&o - g_ownOugi];
    if (last[0] == state && last[1] == bank4 && last[2] == motion) return;
    last[0] = state;
    last[1] = bank4;
    last[2] = motion;
    int pack = -1;
    for (int k = 0; k < 3; ++k) {
        if (o.list[k] != 0 && o.list[k] == bank4) pack = k;
    }
    RT_LOGF(RT_TAG_MOD, "own skills: %s %s state %u motion %04X bank 4 %08X (own skill %d), number %d\n", OwnName(o).c_str(),
            Stamp().c_str(), state, motion, bank4, pack, static_cast<int>(Guest32(self + kZabWazaNo)));
}
void OwnOugiFrame(CpuContext* ctx) {
    for (uint32_t slot = 0; slot < 2u; ++slot) {
        OwnOugi& o = g_ownOugi[slot];
        if (o.actor == 0) continue;  // none with the option off, but for a state saved with it on
        if (g_ownOugiOn && ((g_ownArtTried >> o.id) & 1u) == 0) OwnMakeArt(ctx, o.id);  // a state of another run
        if (!OwnInBattle(o)) {
            if (o.seen) OwnRelease(ctx, o);  // he stood in the battle and is gone
            continue;
        }
        o.seen = true;
        if (!g_ownOugiOn) continue;  // he keeps the skill he had in the state; only his packs are let go at the end
        OwnTrace(o);
        if (!OwnOugiAllowed(o.id)) continue;
        OwnInput(ctx, o);
        constexpr uint32_t kArrows[2] = {0x8001u, 0x4002u};  // right / up the next one, left / down the one before
        const uint32_t arrows = KPAD_HLE_RosterArrows(PadOf(o.actor, slot));
        const bool resting = WaitsOffField(o.actor);
        for (int i = 0; i < 2; ++i) {
            const bool held = resting || (arrows & kArrows[i]) != 0;
            if (held && !resting && !g_ownArrowHeld[slot][i] && TakesSwitch()) OwnStep(ctx, o, i == 0 ? 1 : -1);
            g_ownArrowHeld[slot][i] = held;
        }
    }
}

// The player's choice, for a session he hosts too; in a session the host's counts on every device.
bool OwnOugiChosen() {
    static const char* const s_env = std::getenv("BASARA_OWN_OUGI");  // PC tests
    return s_env != nullptr && *s_env != 0 ? *s_env != '0' : RuntimeConfigFile::OwnOugi();
}

// A save state in a battle: the packs' references are in the memory, what they are for is here, and with it what the
// players chose in it (OugiChosen), the extra characters' too.
constexpr uint32_t kOwnStateMark = 0x4F574E31u;  // "OWN1"
struct OwnState {
    uint32_t mark = kOwnStateMark, size = 0;
    OugiChoice choice;
    OwnOugi own[2];
};
void OwnStateWrite(std::vector<uint8_t>& out) {
    static_assert(std::is_trivially_copyable_v<OwnState>);
    if (g_ownOugi[0].actor == 0 && g_ownOugi[1].actor == 0 && g_ougiChoice.area == 0) return;
    OwnState state;
    state.size = static_cast<uint32_t>(sizeof(state));
    state.choice = g_ougiChoice;
    std::copy(std::begin(g_ownOugi), std::end(g_ownOugi), state.own);
    out.resize(sizeof(state));
    std::memcpy(out.data(), &state, sizeof(state));
}
void OwnStateLoaded(const uint8_t* p, size_t n) {
    for (OwnOugi& o : g_ownOugi) o = {};
    g_ougiChoice = {};
    OwnState state;
    if (p == nullptr || n != sizeof(state)) return;
    std::memcpy(&state, p, sizeof(state));
    if (state.mark != kOwnStateMark || state.size != sizeof(state)) return;
    g_ougiChoice = state.choice;
    std::copy(std::begin(state.own), std::end(state.own), g_ownOugi);
    for (OwnOugi& o : g_ownOugi) {
        if (o.actor == 0) continue;
        const bool fits = o.id >= 0 && o.id < kBaseCount && Memory::Contains(o.actor, 0x1490u) && Guest32(o.actor) == o.vtable;
        RT_LOGF(RT_TAG_MOD, "own skills: %s from the state: 固有奥義 %d, learned %u%s\n", fits ? OwnName(o).c_str() : "?", o.zab, o.learned,
                fits ? "" : " (his fighter is not there)");
        if (!fits) o = {};
    }
}

void InstallOwnOugi() {
    if (!(NetplaySession::Active() ? NetplaySession::SessionOwnOugi() : OwnOugiChosen() && !DetClock::Enabled())) return;
    const auto* table = g_publishedStaticIndirectDispatchTable.load(std::memory_order_acquire);
    if (table == nullptr) return;
    g_ownWeaponOriginal = FindStaticIndirectDispatchEntryFast(table, kPlWepLoadMotions);
    g_ownPadOriginal = FindStaticIndirectDispatchEntryFast(table, kPadWordsFn);
    if (g_ownWeaponOriginal == nullptr || g_ownPadOriginal == nullptr) return;
    int n = 0;
    for (int id = 0; id < kBaseCount; ++id) {
        g_ownInitOriginal[id] = FindStaticIndirectDispatchEntryFast(table, kOwnInit[id]);
        if (g_ownInitOriginal[id] == nullptr) continue;
        Redirect(&kOwnInitRecords[static_cast<size_t>(id)]);
        ++n;
    }
    if (n == 0) return;
    Redirect(&kOwnWeaponRecord);
    Redirect(&kOwnPadRecord);
    g_ownOugiOn = true;
    RT_LOGF(RT_TAG_MOD, "own skills: on for %d of the game's own generals\n", n);
}
