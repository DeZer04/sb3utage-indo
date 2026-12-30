// Screen clips (utage_screen_fx.h). The pictures go into the game's own draw list right before its battle HUD: the draw
// functions (vt+0x2C) of the HUD's units are redirected at runtime, the first redirect going in with the first picture
// ever shown, so a game without such a character runs exactly as before. The HUD's own test (0x8026DCD8) says whether it
// is up, which hides the pictures with it: cut-ins, BASARA arts, demos, the result.

#include "utage_screen_fx.h"

#include "abi_bridge.h"
#include "display_settings.h"
#include "hle_stubs.h"
#include "memory.h"
#include "ppc_runtime.h"
#include "runtime_log.h"

#include <aurora/gfx.h>
#include <imgui.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <fstream>
#include <iterator>
#include <map>
#include <memory>
#include <vector>

namespace UtageScreenFx {
namespace {

struct Texture {
    uint32_t w = 0, h = 0, offset = 0;
    std::vector<uint8_t> mips;  // all levels, one after the other
    void* object = nullptr;     // aurora_gx_picture_texture, made at its first draw
    uint32_t levels = 1;
};
struct File {
    std::vector<uint8_t> data;
    std::vector<Texture> textures;
    std::map<std::string, int> names;
    std::vector<std::array<uint32_t, 2>> clips;  // first frame, frames
    uint32_t frames = 0, pieces = 0, verts = 0;
    size_t frameAt = 0, pieceAt = 0, vertAt = 0;
    size_t warmed = 0;  // textures already drawn once (Warm)
};
std::vector<std::unique_ptr<File>> g_files;
std::map<std::string, int> g_paths;

uint16_t U16(const uint8_t* p) { return static_cast<uint16_t>(p[0] | (p[1] << 8)); }
uint32_t U32(const uint8_t* p) { return p[0] | (p[1] << 8) | (p[2] << 16) | (static_cast<uint32_t>(p[3]) << 24); }

// Smaller copies (box filter; the texels are premultiplied): the art is made for 720 lines, the game may draw 456.
void MakeMips(const File& f, Texture& t) {
    const uint8_t* base = f.data.data() + t.offset;
    t.mips.assign(base, base + static_cast<size_t>(t.w) * t.h * 4);
    uint32_t w = t.w, h = t.h;
    size_t at = 0;
    while (t.levels < 4 && w >= 32 && h >= 32 && (w & 1) == 0 && (h & 1) == 0) {
        const uint32_t nw = w / 2, nh = h / 2;
        const size_t next = t.mips.size();
        t.mips.resize(next + static_cast<size_t>(nw) * nh * 4);
        for (uint32_t y = 0; y < nh; ++y) {
            for (uint32_t x = 0; x < nw; ++x) {
                for (uint32_t c = 0; c < 4; ++c) {
                    const size_t a = at + (static_cast<size_t>(y) * 2 * w + x * 2) * 4 + c;
                    t.mips[next + (static_cast<size_t>(y) * nw + x) * 4 + c] = static_cast<uint8_t>(
                        (t.mips[a] + t.mips[a + 4] + t.mips[a + static_cast<size_t>(w) * 4] + t.mips[a + static_cast<size_t>(w) * 4 + 4] + 2) / 4);
                }
            }
        }
        at = next;
        w = nw;
        h = nh;
        ++t.levels;
    }
}

std::unique_ptr<File> Parse(std::vector<uint8_t> data) {
    auto f = std::make_unique<File>();
    f->data = std::move(data);
    const std::vector<uint8_t>& d = f->data;
    if (d.size() < 20 || std::memcmp(d.data(), "SCF1", 4) != 0) return nullptr;
    const uint32_t textures = U16(&d[4]), clips = U16(&d[6]);
    f->frames = U32(&d[8]);
    f->pieces = U32(&d[12]);
    f->verts = U32(&d[16]);
    const uint64_t end = 20ull + 8ull * textures + 32ull * clips + 8ull * f->frames + 8ull * f->pieces + 12ull * f->verts;
    if (end > d.size() || textures == 0 || textures > 64) return nullptr;
    size_t at = 20;
    for (uint32_t i = 0; i < textures; ++i, at += 8) {
        Texture t;
        t.w = U16(&d[at]);
        t.h = U16(&d[at + 2]);
        t.offset = U32(&d[at + 4]);
        if (t.w == 0 || t.h == 0 || t.w > 2048 || t.h > 2048 || t.offset + 4ull * t.w * t.h > d.size()) return nullptr;
        f->textures.push_back(std::move(t));
    }
    for (uint32_t i = 0; i < clips; ++i, at += 32) {
        const char* name = reinterpret_cast<const char*>(&d[at]);
        const uint32_t first = U32(&d[at + 24]), count = U32(&d[at + 28]);
        if (count == 0 || static_cast<uint64_t>(first) + count > f->frames) return nullptr;
        f->names[std::string(name, strnlen(name, 24))] = static_cast<int>(i);
        f->clips.push_back({first, count});
    }
    f->frameAt = at;
    f->pieceAt = at + 8ull * f->frames;
    f->vertAt = f->pieceAt + 8ull * f->pieces;
    for (uint32_t i = 0; i < f->frames; ++i) {
        const uint8_t* p = &d[f->frameAt + 8ull * i];
        if (static_cast<uint64_t>(U32(p)) + U32(p + 4) > f->pieces) return nullptr;
    }
    for (uint32_t i = 0; i < f->pieces; ++i) {
        const uint8_t* p = &d[f->pieceAt + 8ull * i];
        if (p[0] >= textures || p[1] < 3 || static_cast<uint64_t>(U32(p + 4)) + p[1] > f->verts) return nullptr;
    }
    for (Texture& t : f->textures) MakeMips(*f, t);
    f->data.resize(at + 8ull * f->frames + 8ull * f->pieces + 12ull * f->verts);  // the pixels live in the mips now
    f->data.shrink_to_fit();
    return f;
}

std::vector<Picture> g_pictures;      // this frame's, in order
std::vector<AuroraPictureVertex> g_vertices;
std::vector<AuroraPictureBatch> g_batches;
bool g_doneUnder[3] = {}, g_doneOver[3] = {};  // drawn this frame: upper half, lower half, whole picture
bool g_drawn[3] = {};
uint32_t g_frame = 0;
int g_warm = -1;  // the file whose next texture is drawn, unseen, in this frame

// One picture's pieces into the vertex list. The 1280x720 picture on a screen of another shape: a wider one (Fill) keeps
// every piece's shape, the edge pieces stay at their edge and the centre ones in the middle; a narrower one (4:3) keeps
// the centre pieces' shape, smaller, and squeezes the edge ones sideways, so a blind hides the same part of the screen.
void Build(const Picture& p, float aspect) {
    const File& f = *g_files[static_cast<size_t>(p.file)];
    const auto& clip = f.clips[static_cast<size_t>(p.clip)];
    const uint8_t* fr = &f.data[f.frameAt + 8ull * (clip[0] + static_cast<uint32_t>(std::clamp(p.frame, 0, static_cast<int>(clip[1]) - 1)))];
    const float width = 720.0f * aspect, narrow = std::min(1.0f, width / 1280.0f);
    const float middle = p.half >= 0 ? 180.0f : 360.0f, down = p.half == 1 ? 360.0f : 0.0f;
    const uint32_t first = U32(fr), count = U32(fr + 4);
    for (uint32_t i = first; i < first + count; ++i) {
        const uint8_t* q = &f.data[f.pieceAt + 8ull * i];
        const uint32_t tex = q[0], verts = q[1], slot = q[2], flags = q[3];
        float shift = 0.0f;
        if (slot != 255) {
            const int n = slot < 4 ? p.slots[slot] : -1;
            if (n < 0) continue;
            shift = static_cast<float>(n) / 8.0f;
        }
        const uint32_t darken = (flags >> 2) & 1u, anchor = flags & 3u;
        void* object = f.textures[tex].object;
        if (g_batches.empty() || g_batches.back().texture != object || g_batches.back().darken != darken) {
            g_batches.push_back({object, static_cast<uint32_t>(g_vertices.size()), 0, darken});
        }
        AuroraPictureVertex v[3];
        const uint8_t* s = &f.data[f.vertAt + 12ull * U32(q + 4)];
        for (uint32_t k = 0; k < verts; ++k, s += 12) {
            float x = static_cast<float>(static_cast<int16_t>(U16(s))) / 8.0f, y = static_cast<float>(static_cast<int16_t>(U16(s + 2))) / 8.0f;
            if (anchor == 0) {
                x = width * 0.5f + (x - 640.0f) * narrow;
                y = middle + (y - middle) * narrow;
            } else if (narrow < 1.0f) {
                x *= narrow;
            } else if (anchor == 2) {
                x += width - 1280.0f;
            }
            AuroraPictureVertex n{};
            n.x = x / width * 2.0f - 1.0f;
            n.y = 1.0f - (y + down) / 360.0f;
            n.u = static_cast<float>(U16(s + 4)) / 32768.0f + shift;
            n.v = static_cast<float>(U16(s + 6)) / 32768.0f;
            for (int c = 0; c < 4; ++c) n.rgba[c] = static_cast<uint8_t>(std::lround(static_cast<float>(s[8 + c]) * p.alpha));
            if (k < 2) {
                v[k] = n;
                continue;
            }
            v[2] = n;
            g_vertices.insert(g_vertices.end(), v, v + 3);
            g_batches.back().count += 3;
            v[1] = n;
        }
    }
}

// The game's draw phase only fills a list (cDraw: its packets at +4 .. +8, its 8-byte entries {sort key, packet} at +0x24,
// their count at +0x28); the next frame's begin sorts it (0x806A0200, a stable merge sort by the unsigned key) and plays
// it through GX (0x8071BAC4). So the pictures go in as a packet of the game's own callback type (0x13, as its system
// message 0x807EA5D8 makes one): {type, this, member pointer (3 words), argument}; after it the player sets its GX state
// anew. The function called is a lone blr of the game nothing uses: a list that comes back with a loaded state calls that
// and draws nothing.
constexpr uint32_t kPacketCallback = 0x13u, kPlay = 0x8069A284u, kTag = 0x53434658u /* "SCFX" */, kNewChunk = 0x806A0E84u;
constexpr uint32_t kListCapacity = 0x1000u;
struct Queued {
    uint32_t id = 0;
    std::vector<AuroraPictureVertex> vertices;
    std::vector<AuroraPictureBatch> batches;
};
Queued g_queue[16];
uint32_t g_queueId = 0;
bool g_playHooked = false;

void PlayHook(CpuContext* ctx) {
    if (static_cast<uint32_t>(ctx->gpr[4]) != kTag) return;
    const uint32_t id = static_cast<uint32_t>(ctx->gpr[3]);
    Queued& q = g_queue[id % 16u];
    if (id == 0 || q.id != id) return;
    q.id = 0;
    aurora_gx_draw_pictures(q.vertices.data(), q.batches.data(), static_cast<uint32_t>(q.batches.size()));
}

uint32_t CallGuest(CpuContext* ctx, uint32_t function, uint32_t r3) {
    uint32_t gpr[13];
    std::memcpy(gpr, ctx->gpr, sizeof(gpr));
    const uint32_t cr = ctx->cr, lr = ctx->lr, ctr = ctx->ctr, xer = ctx->xer;
    const uint32_t frame = (ctx->gpr[1] - 0x40u) & ~0xFu;
    Memory::Write32(frame, ctx->gpr[1]);
    ctx->gpr[1] = frame;
    ctx->gpr[3] = r3;
    InvokeIndirectCpu(function, ctx);
    const uint32_t result = static_cast<uint32_t>(ctx->gpr[3]);
    std::memcpy(ctx->gpr, gpr, sizeof(gpr));
    ctx->cr = cr;
    ctx->lr = lr;
    ctx->ctr = ctr;
    ctx->xer = xer;
    return result;
}

uint32_t ListCount(uint32_t draw) { return Memory::Contains(draw + 0x24u, 8u) ? Memory::Read32(draw + 0x28u) : 0u; }
uint32_t EntryAt(uint32_t draw, uint32_t i) { return Memory::Read32(draw + 0x24u) + 8u * i; }

// The pictures of one place (0 / 1 a half, 2 the whole screen) and layer, once a frame, into the list with this key:
// its entry (0: nothing to show).
uint32_t Queue(CpuContext* ctx, uint32_t draw, int place, bool over, uint32_t key) {
    bool* done = over ? g_doneOver : g_doneUnder;
    if (done[place] || !g_playHooked) return 0;
    done[place] = true;
    g_vertices.clear();
    g_batches.clear();
    const auto make = [](Texture& t) {
        if (t.object == nullptr) t.object = aurora_gx_picture_texture(t.mips.data(), static_cast<uint16_t>(t.w), static_cast<uint16_t>(t.h), t.levels);
    };
    if (!over && g_warm >= 0) {  // one see-through triangle with each of the two blends
        File& f = *g_files[static_cast<size_t>(g_warm)];
        g_warm = -1;
        Texture& t = f.textures[f.warmed++];
        make(t);
        for (uint32_t darken = 0; darken < 2; ++darken) {
            g_batches.push_back({t.object, static_cast<uint32_t>(g_vertices.size()), 3, darken});
            for (int i = 0; i < 3; ++i) {
                AuroraPictureVertex v{};
                v.x = i == 1 ? 0.01f : 0.0f;
                v.y = i == 2 ? 0.01f : 0.0f;
                g_vertices.push_back(v);
            }
        }
    }
    const float aspect = Aspect();
    for (const Picture& p : g_pictures) {
        if (p.overHud != over || (p.half < 0 ? 2 : p.half) != place) continue;
        File& f = *g_files[static_cast<size_t>(p.file)];
        for (Texture& t : f.textures) make(t);
        Build(p, aspect);
    }
    if (g_batches.empty()) return 0;
    const uint32_t count = ListCount(draw);
    if (count + 1u >= kListCapacity) return 0;
    const auto room = [draw] {
        const uint32_t at = Memory::Read32(draw + 4u);
        return at != 0 && at + 0x20u <= Memory::Read32(draw + 8u);
    };
    if (!room()) CallGuest(ctx, kNewChunk, draw);
    if (!room()) return 0;
    const uint32_t packet = Memory::Read32(draw + 4u);
    Memory::Write32(draw + 4u, packet + 0x20u);
    if (++g_queueId == 0) ++g_queueId;
    Queued& q = g_queue[g_queueId % 16u];
    q.id = g_queueId;
    q.vertices.swap(g_vertices);
    q.batches.swap(g_batches);
    const uint32_t words[8] = {kPacketCallback, g_queueId, 0u, 0xFFFFFFFFu, kPlay, kTag, 0u, 0u};
    for (uint32_t i = 0; i < 8; ++i) Memory::Write32(packet + 4u * i, words[i]);
    const uint32_t entry = EntryAt(draw, count);
    Memory::Write32(entry, key);
    Memory::Write32(entry + 4u, packet);
    Memory::Write32(draw + 0x28u, count + 1u);
    g_drawn[place] = true;
    return entry;
}

// The battle HUD's units, by their draw functions.
struct HudUnit {
    uint32_t draw;
    const char* name;
    bool hud;  // part of the player's HUD: the pictures go under the first of them, the over_hud ones over the last
};
constexpr HudUnit kUnits[] = {
    {0x802E70F4u, "uIdGameMap", true},      {0x802CA1C8u, "uIdGameCockpit", true}, {0x80324E30u, "uIdVersusCockpit", true},
    {0x802F1344u, "uIdLockOn", false},      {0x802E9D0Cu, "uIdGuide", false},  // (uIdLifeGauge 0x802EDA44: the roster's own hook)
    {0x802F2168u, "uIdMissionPanel", false}, {0x80153658u, "uBasaraEffect2D", false}, {0x807B9680u, "uEffect2D", false},
    {0x807CF390u, "uBasaraColorCorrectFilter", false}, {0x802DD408u, "uIdGameMapElement", false}, {0x802FC5CCu, "uIdPlLabel", false},
};
constexpr int kUnitCount = static_cast<int>(sizeof(kUnits) / sizeof(kUnits[0]));
const RawDispatchRecord* g_original[kUnitCount] = {};
constexpr uint32_t kHudUp = 0x8026DCD8u;  // (HUD unit) -> 0 while the game hides its HUD
uint32_t g_underEntry[3] = {}, g_topKey[3] = {};  // this frame: the pictures' entry under the HUD, the HUD's last key
int g_hudSeen[2] = {}, g_hudLast[2] = {};  // HUD units drawn in this / the last frame, by viewport

bool HudUp(CpuContext* ctx, uint32_t unit) { return CallGuest(ctx, kHudUp, unit) != 0; }

// BASARA_SCREENFX_LOG=1: the order of the HUD units' draws (viewport, view mask) of a few frames after each change of it.
void LogOrder(int unit, uint32_t view, bool up) {
    static const bool s_log = std::getenv("BASARA_SCREENFX_LOG") != nullptr;
    if (!s_log) return;
    static std::string s_line, s_last;
    static uint32_t s_frame = 0;
    static int s_lines = 0;
    if (s_frame != g_frame) {
        if (!s_line.empty() && s_line != s_last && s_lines < 200) {
            ++s_lines;
            RT_LOGF(RT_TAG_MOD, "screen fx: frame %u draws:%s\n", s_frame, s_line.c_str());
            s_last = s_line;
        }
        s_line.clear();
        s_frame = g_frame;
    }
    char b[80];
    std::snprintf(b, sizeof(b), " %s[v%u m%04X%s]", kUnits[unit].name, view >> 24, view & 0xFFFFu, up ? "" : " hidden");
    s_line += b;
}

bool LogKeys() {
    static const bool s_log = std::getenv("BASARA_SCREENFX_LOG") != nullptr;
    return s_log;
}
// The log switch: the layers and keys a unit's entries have, once for each unit and new set.
void LogLayers(int unit, uint32_t draw, uint32_t from) {
    static std::string s_last[kUnitCount];
    static int s_lines = 0;
    std::map<uint32_t, std::array<uint32_t, 3>> layers;  // layer -> entries, lowest, highest
    for (uint32_t i = from, to = ListCount(draw); i < to && i < kListCapacity; ++i) {
        const uint32_t key = Memory::Read32(EntryAt(draw, i));
        auto [it, first] = layers.try_emplace(key >> 27, std::array<uint32_t, 3>{0u, key, key});
        ++it->second[0];
        it->second[1] = std::min(it->second[1], key);
        it->second[2] = std::max(it->second[2], key);
    }
    std::string names, line;
    char b[96];
    for (const auto& [layer, v] : layers) {
        std::snprintf(b, sizeof(b), " %u", layer);
        names += b;
        std::snprintf(b, sizeof(b), " layer %u: %u entries %08X..%08X", layer, v[0], v[1], v[2]);
        line += b;
    }
    if (names == s_last[unit] || s_lines >= 120) return;
    s_last[unit] = names;
    ++s_lines;
    RT_LOGF(RT_TAG_MOD, "screen fx: %s:%s\n", kUnits[unit].name, line.empty() ? " no entries" : line.c_str());
}

template <int K>
void HudDrawHook(CpuContext* ctx) {
    const uint32_t self = static_cast<uint32_t>(ctx->gpr[3]), draw = static_cast<uint32_t>(ctx->gpr[4]);
    const uint32_t view = Memory::Contains(draw + 0xC4u, 4u) ? Memory::Read32(draw + 0xC4u) : 0u;
    const int port = (view >> 24) == 1u ? 1 : 0;
    const bool hud = kUnits[K].hud, up = hud && (!g_pictures.empty() || g_warm >= 0) && HudUp(ctx, self);
    LogOrder(K, view, up || !hud);
    const bool split = up && SplitScreen();
    const int place = split ? port : 2;
    // split screen: when no HUD unit is drawn in the second viewport, one list holds the HUD of both halves
    const int other = split && port == 0 && g_hudLast[1] == 0 ? 1 : -1;
    if (up) {  // before the HUD's own entries, so equal keys keep the pictures under them
        ++g_hudSeen[port];
        for (const int at : {place, other}) {
            if (at < 0) continue;
            if (const uint32_t e = Queue(ctx, draw, at, false, 0xFFFFFFFFu); e != 0) g_underEntry[at] = e;
        }
    }
    const uint32_t from = up || (LogKeys() && !hud) ? ListCount(draw) : 0u;
    {
        PpcNonvolatileGprGuard gprs(ctx, g_original[K]->preserveNonvolatileGprs);
        PpcNonvolatileFprGuard fprs(ctx, g_original[K]->nonvolatileFprWriteMask);
        g_original[K]->entry(ctx);
    }
    if (LogKeys()) LogLayers(K, draw, from);
    if (!up) return;
    // the unit's own keys, in the topmost layer it uses (the top 5 bits: a picture it prepares elsewhere has a lower one)
    uint32_t low = 0xFFFFFFFFu, high = 0;
    const uint32_t to = ListCount(draw);
    for (uint32_t i = from; i < to && i < kListCapacity; ++i) high = std::max(high, Memory::Read32(EntryAt(draw, i)));
    for (uint32_t i = from; i < to && i < kListCapacity; ++i) {
        const uint32_t key = Memory::Read32(EntryAt(draw, i));
        if ((key >> 27) == (high >> 27)) low = std::min(low, key);
    }
    for (const int at : {place, other}) {
        if (at < 0) continue;
        if (g_underEntry[at] != 0 && low < Memory::Read32(g_underEntry[at])) Memory::Write32(g_underEntry[at], low);
        g_topKey[at] = std::max(g_topKey[at], high);
        // over everything of that layer: the map's own marks (uIdGameMapElement) come after the map
        if (g_hudSeen[port] >= g_hudLast[port]) Queue(ctx, draw, at, true, g_topKey[at] | 0x07FFFFFFu);
    }
}
template <int... K>
constexpr std::array<RawDispatchRecord, sizeof...(K)> Records(std::integer_sequence<int, K...>) {
    return {RawDispatchRecord{kUnits[K].draw, &HudDrawHook<K>, kPpcAllNonvolatileFprMask, false}...};
}
const auto g_records = Records(std::make_integer_sequence<int, kUnitCount>{});

void Install() {
    static bool s_done = false;
    if (s_done) return;
    s_done = true;
    static const bool s_log = std::getenv("BASARA_SCREENFX_LOG") != nullptr;
    const auto* table = g_publishedStaticIndirectDispatchTable.load(std::memory_order_acquire);
    int n = 0;
    for (int i = 0; i < kUnitCount; ++i) {
        if (!kUnits[i].hud && !s_log) continue;
        g_original[i] = table != nullptr ? FindStaticIndirectDispatchEntryFast(table, kUnits[i].draw) : nullptr;
        if (g_original[i] == nullptr) continue;
        TranslatedFunctionRegistry::SetRuntimeRedirect(&g_records[static_cast<size_t>(i)]);
        const size_t slot = ((kUnits[i].draw >> 2) * 2654435761u) & (kIndirectDispatchCacheEntries - 1);
        g_indirectRawDispatchMemo[slot] = {};
        g_indirectResolvedDispatchMemo[slot] = {};
        ++n;
    }
    static const RawDispatchRecord s_play{kPlay, &PlayHook, 0u, false};
    if (table != nullptr && FindStaticIndirectDispatchEntryFast(table, kPlay) != nullptr) {
        TranslatedFunctionRegistry::SetRuntimeRedirect(&s_play);
        const size_t slot = ((kPlay >> 2) * 2654435761u) & (kIndirectDispatchCacheEntries - 1);
        g_indirectRawDispatchMemo[slot] = {};
        g_indirectResolvedDispatchMemo[slot] = {};
        g_playHooked = true;
    }
    RT_LOGF(RT_TAG_MOD, "screen fx: %d HUD draw functions hooked%s\n", n, g_playHooked ? "" : ", the callback is MISSING: nothing is shown");
}

}  // namespace

int Open(const std::string& hostPath) {
    if (hostPath.empty()) return -1;
    const auto it = g_paths.find(hostPath);
    if (it != g_paths.end()) return it->second;
    int id = -1;
    std::ifstream in(hostPath, std::ios::binary);
    if (in) {
        std::vector<uint8_t> d((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
        if (auto f = Parse(std::move(d)); f != nullptr) {
            id = static_cast<int>(g_files.size());
            RT_LOGF(RT_TAG_MOD, "screen fx: %zu clips, %zu pictures, %u frames read\n", f->clips.size(), f->textures.size(), f->frames);
            g_files.push_back(std::move(f));
        } else {
            RT_LOGF(RT_TAG_MOD, "screen fx: a damaged file is left out\n");
        }
    }
    g_paths[hostPath] = id;
    return id;
}

int Clip(int file, const std::string& name) {
    if (file < 0 || file >= static_cast<int>(g_files.size())) return -1;
    const auto& names = g_files[static_cast<size_t>(file)]->names;
    const auto it = names.find(name);
    return it != names.end() ? it->second : -1;
}

int Frames(int file, int clip) {
    if (file < 0 || file >= static_cast<int>(g_files.size())) return 0;
    const auto& clips = g_files[static_cast<size_t>(file)]->clips;
    return clip >= 0 && clip < static_cast<int>(clips.size()) ? static_cast<int>(clips[static_cast<size_t>(clip)][1]) : 0;
}

void BeginFrame() {
    ++g_frame;
    g_warm = -1;
    g_pictures.clear();
    for (int i = 0; i < 3; ++i) {
        g_doneUnder[i] = g_doneOver[i] = g_drawn[i] = false;
        g_underEntry[i] = g_topKey[i] = 0;
    }
    for (int i = 0; i < 2; ++i) {
        g_hudLast[i] = g_hudSeen[i];
        g_hudSeen[i] = 0;
    }
}

void Show(const Picture& p) {
    if (Frames(p.file, p.clip) == 0 || p.alpha <= 0.0f) return;
    Install();
    g_pictures.push_back(p);
}

bool Warm(int file) {
    if (file < 0 || file >= static_cast<int>(g_files.size())) return false;
    const File& f = *g_files[static_cast<size_t>(file)];
    if (f.warmed >= f.textures.size()) return false;
    Install();
    g_warm = file;
    return true;
}

bool Drawn(int half) { return g_drawn[half < 0 ? 2 : half & 1]; }

float Aspect() {
    const auto settings = DisplaySettings::Current();
    if (!DisplaySettings::GameWidescreen() || settings.aspect == DisplaySettings::kAspect4x3) return 4.0f / 3.0f;
    if (settings.aspect == DisplaySettings::kAspectFill && ImGui::GetCurrentContext() != nullptr) {
        const ImVec2 d = ImGui::GetIO().DisplaySize;
        if (d.y >= 1.0f && d.x >= d.y) return d.x / d.y;  // also a 16:10 or 4:3 tablet; upright = the 16:9 picture on top
    }
    return 16.0f / 9.0f;
}

bool SplitScreen() {
    constexpr uint32_t kCameraSystemPtr = 0x808F3FB0u;  // sCamera: viewports of 0x190 from +0x30 (+4 the camera, +0x10 on)
    const uint32_t cameras = Memory::Contains(kCameraSystemPtr, 4u) ? Memory::Read32(kCameraSystemPtr) : 0u;
    if (cameras == 0 || !Memory::Contains(cameras, 0x360u)) return false;
    return Memory::Read32(cameras + 0x30u + 0x190u + 4u) != 0 && Memory::Read8(cameras + 0x30u + 0x190u + 0x10u) != 0;
}

}  // namespace UtageScreenFx
