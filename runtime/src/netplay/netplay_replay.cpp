#include "netplay_replay.h"

#include "hle/audio/ax_dsp.h"
#include "memory.h"
#include "nand_path.h"
#include "netplay_compat.h"
#include "netplay_files.h"
#include "netplay_session.h"
#include "runtime_config.h"
#include "runtime_log.h"

#include <xxhash.h>

#include <algorithm>
#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

std::filesystem::path RuntimeRunLogDirectory();  // main.cpp
uint64_t UtageRosterOwnPrint();                  // hle/utage_roster.cpp

namespace NetplayReplay {
namespace {

constexpr char kMagic[8] = {'S', 'B', '3', 'U', 'R', 'E', 'P', '1'};
constexpr uint8_t kConnected = 0x01;
constexpr uint8_t kSame = 0x80;  // the same as this channel's previous frame
constexpr int kKnowsShift = 4;    // the flags' high four bits: Config::knows, 0 in older files (as 1.0.9)
constexpr uint32_t kHashEvery = 60;
constexpr uint32_t kMem1Bytes = 24u << 20;
constexpr uint32_t kMem2Bytes = 64u << 20;
constexpr uint32_t kChunk = 1u << 20;

// The save files a session starts from (the lobby sends the same ones).
constexpr const auto& kNandFiles = NetplayFiles::kStart;

struct Out {
    std::vector<uint8_t> b;
    void U8(uint8_t v) { b.push_back(v); }
    void Raw(const void* p, size_t n) {
        const auto* c = static_cast<const uint8_t*>(p);
        b.insert(b.end(), c, c + n);
    }
    void U16(uint16_t v) { U8(static_cast<uint8_t>(v)); U8(static_cast<uint8_t>(v >> 8)); }
    void U32(uint32_t v) { for (int i = 0; i < 4; ++i) U8(static_cast<uint8_t>(v >> (8 * i))); }
    void F32(float f) { uint32_t v; std::memcpy(&v, &f, 4); U32(v); }
    void I16(int16_t v) { U16(static_cast<uint16_t>(v)); }
};

struct In {
    const uint8_t* p = nullptr;
    size_t n = 0;
    size_t pos = 0;
    bool bad = false;
    uint8_t U8() { if (pos + 1 > n) { bad = true; return 0; } return p[pos++]; }
    uint16_t U16() { const uint16_t a = U8(); return static_cast<uint16_t>(a | (U8() << 8)); }
    uint32_t U32() { uint32_t v = 0; for (int i = 0; i < 4; ++i) v |= static_cast<uint32_t>(U8()) << (8 * i); return v; }
    float F32() { const uint32_t v = U32(); float f; std::memcpy(&f, &v, 4); return f; }
    int16_t I16() { return static_cast<int16_t>(U16()); }
};

void WriteRemote(Out& o, const FrameInput::Remote& r) {
    o.U8(static_cast<uint8_t>((r.connected ? kConnected : 0) | (static_cast<uint8_t>(r.kind) << 1)));
    if (!r.connected) {
        return;
    }
    const auto& s = r.sample;
    o.U32(s.hold);
    for (float v : s.acc) o.F32(v);
    o.U8(s.hasNunchuk ? 1 : 0);
    for (float v : s.stick) o.F32(v);
    for (float v : s.nunchukAcc) o.F32(v);
    o.U8(s.hasClassic ? 1 : 0);
    o.U32(s.clHold);
    for (float v : s.clLStick) o.F32(v);
    for (float v : s.clRStick) o.F32(v);
    for (int16_t v : s.clLStickRaw) o.I16(v);
    for (int16_t v : s.clRStickRaw) o.I16(v);
    o.U8(s.clTriggerL);
    o.U8(s.clTriggerR);
}

bool ReadRemote(In& in, uint8_t flags, FrameInput::Remote& r) {
    r = {};
    r.connected = (flags & kConnected) != 0;
    r.kind = static_cast<WiiRemoteInput::Kind>((flags >> 1) & 0x3Fu);
    if (!r.connected) {
        return !in.bad;
    }
    auto& s = r.sample;
    s.hold = in.U32();
    for (float& v : s.acc) v = in.F32();
    s.hasNunchuk = in.U8() != 0;
    for (float& v : s.stick) v = in.F32();
    for (float& v : s.nunchukAcc) v = in.F32();
    s.hasClassic = in.U8() != 0;
    s.clHold = in.U32();
    for (float& v : s.clLStick) v = in.F32();
    for (float& v : s.clRStick) v = in.F32();
    for (int16_t& v : s.clLStickRaw) v = in.I16();
    for (int16_t& v : s.clRStickRaw) v = in.I16();
    s.clTriggerL = in.U8();
    s.clTriggerR = in.U8();
    return !in.bad;
}

bool SameRemote(const FrameInput::Remote& a, const FrameInput::Remote& b) {
    Out x, y;
    WriteRemote(x, a);
    WriteRemote(y, b);
    return x.b == y.b;
}

// ---- recording ----
std::mutex g_recordMutex;
std::FILE* g_record = nullptr;
FrameInput::Frame g_recordPrevious{};
bool g_recordHavePrevious = false;

// ---- playing ----
struct Entry {
    uint32_t retrace = 0;
    FrameInput::Frame frame{};
};
std::vector<Entry> g_entries;
size_t g_next = 0;
uint8_t g_players = 2;
std::atomic<uint32_t> g_frame{0};
std::atomic<uint32_t> g_total{0};
std::atomic<bool> g_active{false};
std::atomic<bool> g_done{false};
std::FILE* g_hashes = nullptr;
std::string g_recordedWith;  // what the recording device ran, from the file

FrameInput::Remote Neutral() {
    FrameInput::Remote r;
    r.connected = true;
    r.kind = WiiRemoteInput::Kind::RemoteWithClassic;
    r.sample.acc[1] = -1.0f;
    r.sample.hasClassic = true;
    return r;
}

const char* HostArch() {
#if defined(__aarch64__) || defined(_M_ARM64)
    return "arm64";
#elif defined(__x86_64__) || defined(_M_X64)
    return "x86_64";
#else
    return "other";
#endif
}

// Every 1 MiB of MEM1 and MEM2 (the 64 MiB the game uses), in order: 24 + 64 hashes and their XXH3 on top. While an extra
// character and the general he is built on play together there is one more: their own records, which are not in it.
void WriteHashes(uint32_t retrace) {
    if (g_hashes == nullptr || !Memory::Contains(0x80000000u, kMem1Bytes)) {
        return;
    }
    AxDspHle::JoinMixWorker();
    uint64_t chunks[(kMem1Bytes + kMem2Bytes) / kChunk + 1] = {};
    size_t count = 0;
    const auto add = [&](uint32_t base, uint32_t bytes) {
        for (uint32_t off = 0; off < bytes; off += kChunk) {
            chunks[count++] =
                Memory::Contains(base + off, kChunk) ? XXH3_64bits(Memory::GetPointer(base + off, kChunk), kChunk) : 0;
        }
    };
    add(0x80000000u, kMem1Bytes);
    add(0x90000000u, kMem2Bytes);
    if (const uint64_t own = UtageRosterOwnPrint(); own != 0) {
        chunks[count++] = own;
    }
    std::fprintf(g_hashes, "%u %016llx", retrace,
                 static_cast<unsigned long long>(XXH3_64bits(chunks, sizeof(uint64_t) * count)));
    for (size_t i = 0; i < count; ++i) {
        std::fprintf(g_hashes, " %016llx", static_cast<unsigned long long>(chunks[i]));
    }
    std::fputc('\n', g_hashes);
    std::fflush(g_hashes);
}

} // namespace

void BeginRecording(const NetplaySession::Config& config) {
    const char* path = std::getenv("BASARA_NETPLAY_RECORD");
    if (path == nullptr || path[0] == '\0') {
        return;
    }
    std::lock_guard<std::mutex> lock(g_recordMutex);
    g_record = std::fopen(path, "wb");
    if (g_record == nullptr) {
        RT_LOGF(RT_TAG_RUNTIME, "replay: cannot write %s\n", path);
        return;
    }
    Out o;
    o.Raw(kMagic, sizeof(kMagic));
    o.U8(config.playerCount);
    o.U8(static_cast<uint8_t>(config.frameskip));
    o.U8((config.cutscene60 ? 1 : 0) | (config.hideTalk ? 2 : 0) | (config.ownOugi ? 4 : 0) | ((config.knows & 0x0F) << kKnowsShift));  // older files: 0 or 1
    o.U8(config.cameraPercent);  // 0 in older files: 100
    // What this device runs (for the replay's log; the replay itself doesn't check it).
    const std::string with = std::string(std::getenv("BASARA_APP_VERSION") ? std::getenv("BASARA_APP_VERSION") : "?") +
                             " " + HostArch() + ", patch " +
                             (std::getenv("BASARA_STATE_PATCH") ? std::getenv("BASARA_STATE_PATCH") : "none");
    o.U16(static_cast<uint16_t>(with.size()));
    o.Raw(with.data(), with.size());
    // The save the session started from: this device's NAND now (the session's copy for a room's session).
    const auto root = RuntimeNandPath::ResolveNandRootPath();
    std::vector<std::pair<std::string, std::vector<uint8_t>>> files;
    for (const char* name : kNandFiles) {
        std::ifstream in(root / std::filesystem::u8path(name), std::ios::binary);
        if (in) {
            files.emplace_back(name, std::vector<uint8_t>((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>()));
        }
    }
    o.U32(static_cast<uint32_t>(files.size()));
    for (const auto& [name, bytes] : files) {
        o.U16(static_cast<uint16_t>(name.size()));
        o.Raw(name.data(), name.size());
        o.U32(static_cast<uint32_t>(bytes.size()));
        o.Raw(bytes.data(), bytes.size());
    }
    std::fwrite(o.b.data(), 1, o.b.size(), g_record);
    std::fflush(g_record);
    g_recordHavePrevious = false;
    RT_LOGF(RT_TAG_RUNTIME, "replay: recording this session's input to %s (%zu save files)\n", path, files.size());
}

void RecordFrame(uint32_t retrace, const FrameInput::Frame& frame, uint8_t players) {
    std::lock_guard<std::mutex> lock(g_recordMutex);
    if (g_record == nullptr) {
        return;
    }
    Out o;
    o.U32(retrace);
    for (uint8_t chan = 0; chan < players && chan < frame.size(); ++chan) {
        if (g_recordHavePrevious && SameRemote(frame[chan], g_recordPrevious[chan])) {
            o.U8(kSame);
        } else {
            WriteRemote(o, frame[chan]);
        }
    }
    g_recordPrevious = frame;
    g_recordHavePrevious = true;
    std::fwrite(o.b.data(), 1, o.b.size(), g_record);
    if (retrace % 600 == 0) {
        std::fflush(g_record);
    }
}

bool Prepare(NetplaySession::Config& config) {
    const char* value = std::getenv("BASARA_REPLAY");
    if (value == nullptr || value[0] == '\0' || std::strcmp(value, "0") == 0) {
        return false;
    }
    std::string path = value;
    if (path == "1") {  // the Android app's bundled replay
        const char* bundled = std::getenv("BASARA_REPLAY_BUNDLED");
        path = bundled != nullptr ? bundled : "";
    }
    std::ifstream in(std::filesystem::u8path(path), std::ios::binary);
    std::vector<uint8_t> data((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    In r{data.data(), data.size()};
    if (data.size() < 16 || std::memcmp(data.data(), kMagic, sizeof(kMagic)) != 0) {
        RT_LOGF(RT_TAG_RUNTIME, "replay: '%s' is not a replay file\n", path.c_str());
        return false;
    }
    r.pos = sizeof(kMagic);
    g_players = r.U8();
    const int frameskip = static_cast<int8_t>(r.U8());
    const uint8_t flags = r.U8();
    const bool c60 = (flags & 1) != 0, hideTalk = (flags & 2) != 0, ownOugi = (flags & 4) != 0;
    uint8_t knows = flags >> kKnowsShift;
    // BASARA_REPLAY_KNOWS=<bits> (tests), a decimal number: as if every app of the recording had known these, NetplayCompat::Knows.
    // The game's memory may then differ from the recording's. A recording of rc7 to rc11 says 2 or 6: it plays the course of 1.0.9
    // now, and that of 1.1.0 with 8 for 2, 12 for 6.
    if (const char* set = std::getenv("BASARA_REPLAY_KNOWS"); set != nullptr && *set != '\0') {
        knows = static_cast<uint8_t>(std::strtoul(set, nullptr, 10) & 0x0F);
        RT_LOGF(RT_TAG_RUNTIME, "replay: every app knows %02x (BASARA_REPLAY_KNOWS)\n", knows);
    }
    const uint8_t camera = static_cast<uint8_t>(std::clamp<int>(r.U8(), 100, NetplaySession::kMaxCameraPercent));
    const uint16_t withLength = r.U16();
    if (r.pos + withLength <= data.size()) {
        g_recordedWith.assign(reinterpret_cast<const char*>(data.data() + r.pos), withLength);
    }
    r.pos += withLength;
    // A fresh NAND with the recording's save, as a session's (netplay_start.cpp).
    std::error_code ec;
    const auto nand = RuntimeConfigFile::ApplicationDataDirectory() / "Netplay" / "ReplayNAND";
    std::filesystem::remove_all(nand, ec);
    std::filesystem::create_directories(nand, ec);
    const uint32_t fileCount = r.U32();
    for (uint32_t i = 0; i < fileCount && !r.bad; ++i) {
        const uint16_t nameLength = r.U16();
        if (r.pos + nameLength > data.size()) {
            r.bad = true;
            break;
        }
        const std::string name(reinterpret_cast<const char*>(data.data() + r.pos), nameLength);
        r.pos += nameLength;
        const uint32_t size = r.U32();
        if (r.pos + size > data.size() || name.find("..") != std::string::npos) {
            r.bad = true;
            break;
        }
        const auto target = nand / std::filesystem::u8path(name);
        std::filesystem::create_directories(target.parent_path(), ec);
        std::ofstream(target, std::ios::binary | std::ios::trunc)
            .write(reinterpret_cast<const char*>(data.data() + r.pos), static_cast<std::streamsize>(size));
        r.pos += size;
    }
    // The frames.
    g_entries.clear();
    FrameInput::Frame previous{};
    while (!r.bad && r.pos + 4 <= data.size()) {
        Entry e;
        e.retrace = r.U32();
        for (uint8_t chan = 0; chan < g_players && chan < e.frame.size(); ++chan) {
            const uint8_t flags = r.U8();
            if (flags == kSame) {
                e.frame[chan] = previous[chan];
            } else if (!ReadRemote(r, flags, e.frame[chan])) {
                break;
            }
        }
        if (r.bad) {
            break;
        }
        previous = e.frame;
        g_entries.push_back(e);
    }
    if (r.bad && g_entries.empty()) {
        RT_LOGF(RT_TAG_RUNTIME, "replay: '%s' is damaged\n", path.c_str());
        return false;
    }
    RuntimeNandPath::NandRootOverride() = nand;
    g_next = 0;
    g_total = g_entries.empty() ? 0 : g_entries.back().retrace;
    g_active = true;
    g_done = false;
    config = {};
    config.sessionId = 1;
    config.localSlot = 0;
    config.playerCount = g_players;
    config.inputDelay = 1;
    config.frameskip = frameskip;
    config.cutscene60 = c60;
    config.cameraPercent = camera;
    config.hideTalk = hideTalk;
    config.ownOugi = ownOugi;
    config.knows = knows;
    config.replay = path;
    const auto log = RuntimeRunLogDirectory() / "replay-hashes.txt";
    g_hashes = std::fopen(RuntimeConfigFile::PathToUtf8(log).c_str(), "w");
    if (g_hashes != nullptr) {
        std::fprintf(g_hashes, "# replay %s, %zu frames up to %u, recorded with %s\n",
                     RuntimeConfigFile::PathToUtf8(std::filesystem::u8path(path).filename()).c_str(), g_entries.size(),
                     g_total.load(), g_recordedWith.c_str());
        std::fprintf(g_hashes, "# played with %s %s, %s, built %s %s%s\n",
                     std::getenv("BASARA_APP_VERSION") ? std::getenv("BASARA_APP_VERSION") : "?",
                     std::getenv("BASARA_APP_VERSION_CODE") ? std::getenv("BASARA_APP_VERSION_CODE") : "", HostArch(),
                     __DATE__, __TIME__,
#if defined(__clang__)
                     ", clang " __clang_version__
#else
                     ""
#endif
        );
        std::fprintf(g_hashes, "# frame all mem1[0..23] mem2[0..63] (XXH3 of each 1 MiB, every %u frames)\n", kHashEvery);
        std::fflush(g_hashes);
    }
    RT_LOGF(RT_TAG_RUNTIME, "replay: %s, %zu frames up to %u, %u players, frameskip %d, cutscene 60 %s, recorded with %s; "
            "hashes to %s\n", path.c_str(), g_entries.size(), g_total.load(), g_players, frameskip, c60 ? "on" : "off",
            g_recordedWith.c_str(), RuntimeConfigFile::PathToUtf8(log).c_str());
    return true;
}

void FrameSource(uint32_t retrace, FrameInput::Frame& frame) {
    g_frame = retrace;
    if (retrace % kHashEvery == 0 && !g_done) {
        WriteHashes(retrace);
    }
    if (retrace == 600 && g_hashes != nullptr) {
        // What this device runs, now that the game published its file table.
        const NetplayCompat::Info c = NetplayCompat::Local();
        std::fprintf(g_hashes, "# game %s, files %016llx, patch %s, mods %s\n", c.game.c_str(),
                     static_cast<unsigned long long>(c.files), c.patch.c_str(), c.mods.empty() ? "none" : c.mods.c_str());
        std::fflush(g_hashes);
    }
    while (g_next < g_entries.size() && g_entries[g_next].retrace < retrace) {
        ++g_next;
    }
    if (g_next < g_entries.size() && g_entries[g_next].retrace == retrace) {
        frame = g_entries[g_next].frame;
        ++g_next;
    } else {
        frame = {};
        for (uint8_t chan = 0; chan < g_players && chan < frame.size(); ++chan) {
            frame[chan] = Neutral();
        }
    }
    if (!g_done && retrace >= g_total) {
        g_done = true;
        RT_LOGF(RT_TAG_RUNTIME, "replay: finished at frame %u; the hashes are in replay-hashes.txt\n", retrace);
        if (g_hashes != nullptr) {
            std::fprintf(g_hashes, "# finished at frame %u\n", retrace);
            std::fflush(g_hashes);
        }
    }
}

Status GetStatus() {
    Status s;
    s.active = g_active;
    s.frame = g_frame;
    s.total = g_total;
    s.done = g_done;
    return s;
}

} // namespace NetplayReplay
