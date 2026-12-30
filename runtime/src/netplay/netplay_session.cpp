#include "netplay/game_menus.h"
#include "netplay_session.h"

#include "det_clock.h"
#include "det_hash.h"
#include "frame_input.h"
#include "hle/audio/ax_dsp.h"
#include "memory.h"
#include "netplay/net_relay.h"
#include "netplay/net_socket.h"
#include "netplay_replay.h"
#include "runtime_config.h"
#include "runtime_log.h"

#include <xxhash.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <functional>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#if defined(__ANDROID__)
#include <sys/system_properties.h>
#endif

uint64_t UtageRosterOwnPrint();  // hle/utage_roster.cpp

namespace NetplaySession {
namespace {

using Clock = std::chrono::steady_clock;
using WiiRemoteInput::Kind;
using WiiRemoteInput::KpadSample;

constexpr uint32_t kMagic = 0x4E50574Eu;  // "NWPN"
constexpr uint8_t kVersion = 1;
constexpr uint32_t kNone = 0xFFFFFFFFu;
constexpr uint32_t kRing = 512;          // frames of input kept per slot
constexpr uint32_t kMaxFramesPerBlock = 48;
constexpr uint32_t kHashSlices = 64;     // one slice of guest memory fingerprinted per frame
constexpr size_t kMaxPacket = 1400;
constexpr uint16_t kWpadHome = 0x8000;
constexpr uint16_t kClHome = 0x0800;               // WPAD_CL_BUTTON_HOME
constexpr uint32_t kLastFullCheckFrame = 1800;     // the last whole-memory check (FullCheckFrame)
// The input delay follows the ping during play (AdaptDelayLocked).
constexpr uint32_t kMaxInputDelay = 12;            // frames: 200 ms
// Over the internet never below this: at a calm 65 ms ping the rule went down to 4 (net14, 2026-12-22), and then
// every small peak and every heavy frame of one phone held up the other.
constexpr uint32_t kLeastRelayDelay = 6;
constexpr uint32_t kDelayMarginMs = 20;            // a sender busy with its frame, and the receiver's thread
constexpr auto kPingWindow = std::chrono::seconds(1);
constexpr int kCalmWindows = 10;                   // this many calm seconds before the delay goes down a frame
// The biggest datagram a session sends: kMaxPacket, or what the relay forwards in relay mode.
size_t g_packetLimit = kMaxPacket;

enum PacketType : uint8_t {
    kHello = 1,   // client -> host until the host answers
    kInput = 2,   // input history, acknowledgements, a memory fingerprint, RTT timestamps
    kDesync = 3,  // host -> clients: the first frame whose fingerprints differ
    kBye = 4,
};

enum RecordFlags : uint8_t {
    kConnected = 0x01,
    kKindShift = 1,  // 2 bits: 0 remote, 1 + Nunchuk, 2 + Classic
    kRepeat = 0x80,  // same as the previous frame's record in this block
};

struct InputRecord {
    bool connected = false;
    uint8_t kind = 0;
    KpadSample sample{};
};

bool SameRecord(const InputRecord& a, const InputRecord& b) {
    if (a.connected != b.connected || a.kind != b.kind) {
        return false;
    }
    if (!a.connected) {
        return true;
    }
    return std::memcmp(&a.sample, &b.sample, sizeof(KpadSample)) == 0;
}

// A neutral, connected remote with a Classic Controller: what every player holds before their first
// input arrives. Utage plays only with an extension (a plain remote stops it at its controller
// screen), and the app's own controllers are all a Classic Controller (virtual_remote.cpp).
InputRecord Neutral() {
    InputRecord record;
    record.connected = true;
    record.kind = 2;
    record.sample.acc[1] = -1.0f;
    record.sample.hasClassic = true;
    return record;
}

uint8_t KindCode(Kind kind) {
    return kind == Kind::RemoteWithNunchuk ? 1 : kind == Kind::RemoteWithClassic ? 2 : 0;
}

Kind KindFromCode(uint8_t code) {
    return code == 1 ? Kind::RemoteWithNunchuk : code == 2 ? Kind::RemoteWithClassic : Kind::Remote;
}

// ---- wire helpers (little-endian on every supported host) ----
struct Writer {
    uint8_t data[kMaxPacket];
    size_t size = 0;
    bool overflow = false;
    void Raw(const void* p, size_t n) {
        if (size + n > std::min(sizeof(data), g_packetLimit)) {
            overflow = true;
            return;
        }
        std::memcpy(data + size, p, n);
        size += n;
    }
    void U8(uint8_t v) { Raw(&v, 1); }
    void U16(uint16_t v) { Raw(&v, 2); }
    void U32(uint32_t v) { Raw(&v, 4); }
    void U64(uint64_t v) { Raw(&v, 8); }
    void F32(float v) { Raw(&v, 4); }
    void I16(int16_t v) { Raw(&v, 2); }
};

struct Reader {
    const uint8_t* data;
    size_t size;
    size_t pos = 0;
    bool bad = false;
    void Raw(void* p, size_t n) {
        if (pos + n > size) {
            bad = true;
            std::memset(p, 0, n);
            return;
        }
        std::memcpy(p, data + pos, n);
        pos += n;
    }
    uint8_t U8() { uint8_t v; Raw(&v, 1); return v; }
    uint16_t U16() { uint16_t v; Raw(&v, 2); return v; }
    uint32_t U32() { uint32_t v; Raw(&v, 4); return v; }
    uint64_t U64() { uint64_t v; Raw(&v, 8); return v; }
    float F32() { float v; Raw(&v, 4); return v; }
    int16_t I16() { int16_t v; Raw(&v, 2); return v; }
};

void WriteRecord(Writer& w, const InputRecord& record, const InputRecord* previous) {
    if (previous != nullptr && SameRecord(record, *previous)) {
        w.U8(kRepeat);
        return;
    }
    w.U8(static_cast<uint8_t>((record.connected ? kConnected : 0) | (record.kind << kKindShift)));
    if (!record.connected) {
        return;
    }
    const KpadSample& s = record.sample;
    w.U16(static_cast<uint16_t>(s.hold & 0xFFFFu));
    for (float v : s.acc) w.F32(v);
    if (record.kind == 1) {
        for (float v : s.stick) w.F32(v);
        for (float v : s.nunchukAcc) w.F32(v);
    } else if (record.kind == 2) {
        w.U16(static_cast<uint16_t>(s.clHold & 0xFFFFu));
        for (float v : s.clLStick) w.F32(v);
        for (float v : s.clRStick) w.F32(v);
        for (int16_t v : s.clLStickRaw) w.I16(v);
        for (int16_t v : s.clRStickRaw) w.I16(v);
        w.U8(s.clTriggerL);
        w.U8(s.clTriggerR);
    }
}

bool ReadRecord(Reader& r, InputRecord& record, const InputRecord* previous) {
    const uint8_t flags = r.U8();
    if ((flags & kRepeat) != 0) {
        if (previous == nullptr) {
            return false;
        }
        record = *previous;
        return !r.bad;
    }
    record = {};
    record.connected = (flags & kConnected) != 0;
    record.kind = static_cast<uint8_t>((flags >> kKindShift) & 3);
    if (!record.connected) {
        return !r.bad;
    }
    KpadSample& s = record.sample;
    s.hold = r.U16();
    for (float& v : s.acc) v = r.F32();
    if (record.kind == 1) {
        s.hasNunchuk = true;
        for (float& v : s.stick) v = r.F32();
        for (float& v : s.nunchukAcc) v = r.F32();
    } else if (record.kind == 2) {
        s.hasClassic = true;
        s.clHold = r.U16();
        for (float& v : s.clLStick) v = r.F32();
        for (float& v : s.clRStick) v = r.F32();
        for (int16_t& v : s.clLStickRaw) v = r.I16();
        for (int16_t& v : s.clRStickRaw) v = r.I16();
        s.clTriggerL = r.U8();
        s.clTriggerR = r.U8();
    }
    return !r.bad;
}

// The record as the other devices decode it: what the wire leaves out (a Classic sample's Nunchuk
// fields, bits above 16) goes here too, so this device's guest reads exactly their input.
InputRecord Normalized(const InputRecord& record) {
    Writer w;
    WriteRecord(w, record, nullptr);
    Reader r{w.data, w.size};
    InputRecord out;
    if (w.overflow || !ReadRecord(r, out, nullptr)) {
        return record;
    }
    return out;
}

// ---- session state ----
struct SlotState {
    SlotState() { frames.fill(kNone); }
    std::array<InputRecord, kRing> records{};
    std::array<uint32_t, kRing> frames{};
    // Every frame up to and including this one is known (kNone: none yet).
    uint32_t contiguous = kNone;

    bool Has(uint32_t frame) const { return frames[frame % kRing] == frame; }
    void Put(uint32_t frame, const InputRecord& record) {
        records[frame % kRing] = record;
        frames[frame % kRing] = frame;
        while (Has(contiguous + 1)) {
            ++contiguous;
        }
    }
};

struct RemoteState {
    Netplay::Address address{};
    bool heard = false;
    Clock::time_point lastHeard{};
    // What this remote has of each slot (from its acknowledgements).
    std::array<uint32_t, kMaxSlots> acked{kNone, kNone, kNone, kNone};
    uint32_t theirTimeMs = 0;            // their send time, echoed back for RTT
    Clock::time_point theirTimeAt{};
    uint32_t rttMs = 0;
    Clock::time_point lastSent{};
    // The round trips of the running second: the three longest. The third counts, so two stray packets do not.
    std::array<uint32_t, 3> rttTop{};
    uint32_t rttPeak = 0;                // of the last full second, 0 before the first
    Clock::time_point rttWindow{};
    // For the log, since its last line.
    uint32_t rttMin = 0, rttMax = 0, rttCount = 0;
    uint64_t rttSum = 0;
};

// What the log says of the link every ten seconds.
struct LinkStats {
    Clock::time_point since{};
    uint32_t waits = 0;
    double waitedMs = 0, longestMs = 0;
};

struct Session {
    Session() { hashFrames.fill(kNone); }
    Config config;
    Netplay::UdpSocket socket;
    std::shared_ptr<Netplay::RelayLink> relay;  // relay mode
    Netplay::Address hostAddress{};
    std::mutex mutex;
    std::condition_variable inputArrived;
    std::array<SlotState, kMaxSlots> slots{};
    // Indexed by slot: the host keeps one per client; a client keeps slot 0 = the host.
    std::array<RemoteState, kMaxSlots> remotes{};
    std::array<uint64_t, kRing> hashes{};
    std::array<uint32_t, kRing> hashFrames{};
    std::array<uint64_t, kRing> ownRecords{};  // the part of `hashes` that isn't guest memory: UtageRosterOwnPrint
    uint32_t latestHashFrame = kNone;
    uint32_t desyncFrame = 0;
    uint32_t frame = 0;
    uint32_t delay = 0;             // this device's input delay now: config.inputDelay at first, never below it
    uint32_t delayNeeded = 0;       // by the ping of the second before
    int calmWindows = 0;
    Clock::time_point delayChecked{};
    LinkStats link{};
    int waitingFor = -1;
    Clock::time_point waitStart{};
    int lostSlot = -1;
    int leftSlot = -1;              // a player said goodbye (kBye)
    uint8_t awaySlots = 0;          // bit per slot: the other players whose app is not on the screen now
    std::array<Clock::time_point, kMaxSlots> awaySince{};
    bool awaySent = false;          // what the others were last told of this device (g_away)
    Clock::time_point endedAt{};    // when the first player was lost or left
    std::atomic<bool> stop{false};
    std::thread thread;
    Clock::time_point start = Clock::now();

    bool IsHost() const { return config.localSlot == 0; }
    uint32_t NowMs() const {
        return static_cast<uint32_t>(
            std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - start).count());
    }
};

Session* g_session = nullptr;
std::atomic<bool> g_active{false};
std::atomic<bool> g_away{false};  // SetAway
StallHandler g_stallHandler = nullptr;

// Every packet's header says who is away, so a lost one or a late start needs no care: a client says it of itself, the
// host of everyone it knows (clients hear only the host).
uint8_t AwaySlots(const Session& s) {
    const uint8_t own = g_away.load(std::memory_order_relaxed) ? static_cast<uint8_t>(1u << s.config.localSlot) : uint8_t{0};
    return static_cast<uint8_t>(own | (s.IsHost() ? s.awaySlots : 0u));
}

void NoteAwayLocked(Session& s, int fromSlot, uint8_t said) {
    const auto others = static_cast<uint8_t>(((1u << s.config.playerCount) - 1u) & ~(1u << s.config.localSlot));
    const auto known = static_cast<uint8_t>(s.IsHost() ? (1u << fromSlot) & others : others);  // whom this packet speaks for
    const auto now = static_cast<uint8_t>((s.awaySlots & ~known) | (said & known));
    if (now == s.awaySlots) {
        return;
    }
    for (int slot = 0; slot < s.config.playerCount; ++slot) {
        const uint8_t bit = static_cast<uint8_t>(1u << slot);
        if (((now ^ s.awaySlots) & bit) == 0) {
            continue;
        }
        if ((now & bit) != 0) {
            s.awaySince[slot] = Clock::now();
            RT_LOGF(RT_TAG_RUNTIME, "netplay: player %d left the app (the game waits)\n", slot + 1);
        } else {
            RT_LOGF(RT_TAG_RUNTIME, "netplay: player %d is back in the app after %.1f s\n", slot + 1,
                    std::chrono::duration<double>(Clock::now() - s.awaySince[slot]).count());
        }
    }
    s.awaySlots = now;
}

void NoteRoundTrip(RemoteState& remote, uint32_t ms) {
    const auto now = Clock::now();
    if (now - remote.rttWindow >= kPingWindow) {
        // The third longest, or the longest of a second with fewer packets than that.
        remote.rttPeak = remote.rttTop[2] != 0 ? remote.rttTop[2] : remote.rttTop[0];
        remote.rttTop = {};
        remote.rttWindow = now;
    }
    if (ms > remote.rttTop[2]) {
        remote.rttTop[2] = ms;
        std::sort(remote.rttTop.begin(), remote.rttTop.end(), std::greater<>());
    }
    remote.rttMin = remote.rttCount == 0 ? ms : std::min(remote.rttMin, ms);
    remote.rttMax = std::max(remote.rttMax, ms);
    remote.rttSum += ms;
    ++remote.rttCount;
}

void WriteHeader(Writer& w, const Session& s, PacketType type) {
    w.U32(kMagic);
    w.U8(kVersion);
    w.U8(type);
    w.U8(s.config.localSlot);
    w.U8(AwaySlots(s));
    w.U64(s.config.sessionId);
}

// Builds and sends one input packet to `remoteSlot` (the host when this device is a client).
void SendInputLocked(Session& s, int remoteSlot) {
    RemoteState& remote = s.remotes[remoteSlot];
    if (!remote.address.Valid()) {
        return;
    }
    Writer w;
    WriteHeader(w, s, kInput);
    for (int slot = 0; slot < kMaxSlots; ++slot) {
        w.U32(s.slots[slot].contiguous);
    }
    // Which slots this packet carries: a client sends its own; the host relays everyone's but the
    // receiver's own.
    std::vector<int> carried;
    if (s.IsHost()) {
        for (int slot = 0; slot < s.config.playerCount; ++slot) {
            if (slot != remoteSlot) {
                carried.push_back(slot);
            }
        }
    } else {
        carried.push_back(s.config.localSlot);
    }
    const size_t countPos = w.size;
    w.U8(0);
    uint8_t blocks = 0;
    for (int slot : carried) {
        const SlotState& state = s.slots[slot];
        if (state.contiguous == kNone) {
            continue;
        }
        const uint32_t acked = remote.acked[slot];
        uint32_t first = acked == kNone ? 0 : acked + 1;
        // Frames below the input delay are implicit; nobody sends them.
        first = std::max(first, s.config.inputDelay);
        if (first > state.contiguous) {
            continue;
        }
        const uint32_t last = std::min(state.contiguous, first + kMaxFramesPerBlock - 1);
        const size_t blockStart = w.size;
        w.U8(static_cast<uint8_t>(slot));
        w.U32(first);
        w.U8(static_cast<uint8_t>(last - first + 1));
        const InputRecord* previous = nullptr;
        for (uint32_t f = first; f <= last; ++f) {
            const InputRecord& record = state.records[f % kRing];
            WriteRecord(w, record, previous);
            previous = &record;
        }
        if (w.overflow) {
            w.overflow = false;
            w.size = blockStart;
            break;
        }
        ++blocks;
    }
    w.data[countPos] = blocks;
    // The newest memory fingerprint, and the RTT timestamps.
    w.U32(s.latestHashFrame);
    w.U64(s.latestHashFrame == kNone ? 0 : s.hashes[s.latestHashFrame % kRing]);
    w.U32(s.NowMs());
    w.U32(remote.theirTimeMs);
    w.U32(remote.theirTimeMs == 0
              ? 0
              : static_cast<uint32_t>(
                    std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - remote.theirTimeAt).count()));
    w.U32(s.desyncFrame);
    if (!w.overflow) {
        s.socket.SendTo(remote.address, w.data, w.size);
        remote.lastSent = Clock::now();
    }
}

void SendAllLocked(Session& s) {
    if (s.IsHost()) {
        for (int slot = 1; slot < s.config.playerCount; ++slot) {
            SendInputLocked(s, slot);
        }
    } else {
        SendInputLocked(s, 0);
    }
}

// For the log of a desync: a pair's own records are compared too, but only the devices' logs side by side say whether it is
// they that differ.
std::string OwnRecordsNote(const Session& s, uint32_t frame) {
    if (s.hashFrames[frame % kRing] != frame || s.ownRecords[frame % kRing] == 0) {
        return {};
    }
    char text[96];
    std::snprintf(text, sizeof(text), " [the two characters' own records on this device: %016llx]",
                  static_cast<unsigned long long>(s.ownRecords[frame % kRing]));
    return text;
}

void NoteHash(Session& s, uint32_t frame, uint64_t hash, int fromSlot) {
    if (frame == kNone || s.hashFrames[frame % kRing] != frame) {
        return;  // not computed here yet (or too old to compare)
    }
    if (s.hashes[frame % kRing] != hash && (s.desyncFrame == 0 || frame < s.desyncFrame)) {
        s.desyncFrame = frame == 0 ? 1 : frame;
        RT_LOGF(RT_TAG_RUNTIME, "netplay: DESYNC - player %d's memory differs from ours at frame %u%s%s\n", fromSlot + 1,
                frame, frame <= kLastFullCheckFrame ? " (early: the devices started from a different game file, patch, "
                                                      "mods, save or app version)" : "", OwnRecordsNote(s, frame).c_str());
    }
}

void HandlePacket(Session& s, const Netplay::Address& from, const uint8_t* data, size_t size) {
    Reader r{data, size};
    if (r.U32() != kMagic || r.U8() != kVersion) {
        return;
    }
    const uint8_t type = r.U8();
    const uint8_t fromSlot = r.U8();
    const uint8_t away = r.U8();
    const uint64_t sessionId = r.U64();
    if (r.bad || sessionId != s.config.sessionId || fromSlot >= s.config.playerCount ||
        fromSlot == s.config.localSlot) {
        return;
    }
    // A host hears every client; a client listens to the host alone.
    const int remoteSlot = s.IsHost() ? fromSlot : 0;
    if (!s.IsHost() && fromSlot != 0) {
        return;
    }
    RemoteState& remote = s.remotes[remoteSlot];
    if (!remote.heard || remote.address != from) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: player %u is at %s\n", fromSlot + 1, Netplay::ToString(from).c_str());
    }
    remote.address = from;
    remote.heard = true;
    remote.lastHeard = Clock::now();
    NoteAwayLocked(s, fromSlot, away);

    if (type == kHello) {
        if (s.IsHost()) {
            SendInputLocked(s, remoteSlot);  // answers the hello
        }
        return;
    }
    if (type == kBye) {
        if (s.leftSlot < 0) {
            // A client hears everyone through the host: the host leaving ends it for all.
            s.leftSlot = fromSlot;
            if (s.endedAt == Clock::time_point{}) {
                s.endedAt = Clock::now();
            }
            RT_LOGF(RT_TAG_RUNTIME, "netplay: player %u left\n", fromSlot + 1);
            s.inputArrived.notify_all();
        }
        return;
    }
    if (type != kInput) {
        return;
    }
    for (int slot = 0; slot < kMaxSlots; ++slot) {
        remote.acked[slot] = r.U32();
    }
    const uint8_t blocks = r.U8();
    bool newInput = false;
    for (uint8_t b = 0; b < blocks && !r.bad; ++b) {
        const uint8_t slot = r.U8();
        const uint32_t first = r.U32();
        const uint8_t count = r.U8();
        // A client may only speak for itself; the host speaks for everyone but the receiver.
        const bool allowed = slot < s.config.playerCount && slot != s.config.localSlot &&
                             (s.IsHost() ? slot == fromSlot : true);
        InputRecord previous{};
        bool havePrevious = false;
        for (uint8_t i = 0; i < count; ++i) {
            InputRecord record;
            if (!ReadRecord(r, record, havePrevious ? &previous : nullptr)) {
                return;
            }
            previous = record;
            havePrevious = true;
            const uint32_t frame = first + i;
            if (allowed && !s.slots[slot].Has(frame) && frame + kRing > s.frame + kRing / 2 &&
                frame >= s.config.inputDelay) {
                s.slots[slot].Put(frame, record);
                newInput = true;
            }
        }
    }
    const uint32_t hashFrame = r.U32();
    const uint64_t hash = r.U64();
    const uint32_t theirTime = r.U32();
    const uint32_t echo = r.U32();
    const uint32_t echoDelay = r.U32();
    const uint32_t reportedDesync = r.U32();
    if (r.bad) {
        return;
    }
    NoteHash(s, hashFrame, hash, fromSlot);
    if (!s.IsHost() && reportedDesync != 0 && s.desyncFrame == 0) {
        s.desyncFrame = reportedDesync;
        RT_LOGF(RT_TAG_RUNTIME, "netplay: DESYNC reported by the host at frame %u%s\n", reportedDesync,
                OwnRecordsNote(s, reportedDesync).c_str());
    }
    remote.theirTimeMs = theirTime;
    remote.theirTimeAt = Clock::now();
    if (echo != 0) {
        const uint32_t now = s.NowMs();
        if (now >= echo + echoDelay) {
            remote.rttMs = now - echo - echoDelay;
            NoteRoundTrip(remote, remote.rttMs);
        }
    }
    if (newInput) {
        s.inputArrived.notify_all();
        // Relay at once rather than at the next resend tick. With two players there is nobody to relay to (the
        // only other device sent this input itself), and the next frame's packet carries the acknowledgement.
        if (s.IsHost() && s.config.playerCount > 2) {
            SendAllLocked(s);
        }
    }
}

void NetworkThread(Session* s) {
    std::vector<uint8_t> buffer(2048);
    Clock::time_point lastResend{};
    Clock::time_point lastHello{};
    while (!s->stop.load(std::memory_order_relaxed)) {
        Netplay::Address from;
        const int received = s->socket.ReceiveFrom(from, buffer.data(), buffer.size(), 2);
        std::lock_guard<std::mutex> lock(s->mutex);
        if (received > 0) {
            HandlePacket(*s, from, buffer.data(), static_cast<size_t>(received));
        }
        // Relay mode: a player the relay saw leave (or time out) is gone at once, as a goodbye would say.
        Netplay::RelayLink::PeerEvent event;
        while (s->relay && s->relay->TakePeerEvent(event)) {
            if (event.joined) {
                continue;
            }
            int slot = -1;
            for (int i = 0; i < s->config.playerCount; ++i) {
                if (i != s->config.localSlot && s->remotes[i].address == Netplay::RelaySlotAddress(event.slot)) {
                    slot = i;
                }
            }
            if (!s->IsHost() && event.slot == 0) {
                slot = 0;
            }
            RT_LOGF(RT_TAG_RUNTIME, "netplay: the relay says player %u left\n", event.slot + 1);
            if (slot >= 0 && s->leftSlot < 0) {
                s->leftSlot = slot;
                if (s->endedAt == Clock::time_point{}) {
                    s->endedAt = Clock::now();
                }
                s->inputArrived.notify_all();
            }
        }
        const auto now = Clock::now();
        // The app left the screen or came back: the others hear it at once, and again with every packet from here on
        // (this thread goes on while the game's is stopped).
        if (const bool away = g_away.load(std::memory_order_relaxed); away != s->awaySent) {
            s->awaySent = away;
            RT_LOGF(RT_TAG_RUNTIME, "netplay: this app %s the screen (telling the other players)\n",
                    away ? "left" : "is back on");
            SendAllLocked(*s);
        }
        if (!s->IsHost() && !s->remotes[0].heard && now - lastHello > std::chrono::milliseconds(100)) {
            Writer w;
            WriteHeader(w, *s, kHello);
            s->socket.SendTo(s->hostAddress, w.data, w.size);
            s->remotes[0].address = s->hostAddress;
            lastHello = now;
        }
        // Resend what is still unacknowledged (lost datagrams), and keep quiet links alive.
        if (now - lastResend > std::chrono::milliseconds(20)) {
            lastResend = now;
            for (int slot = 0; slot < s->config.playerCount; ++slot) {
                RemoteState& remote = s->remotes[slot];
                if (slot == s->config.localSlot || !remote.heard || (!s->IsHost() && slot != 0)) {
                    continue;
                }
                // What this remote should have: a client's own input, or (from the host) everyone's
                // but its own.
                bool unacked = false;
                for (int other = 0; other < s->config.playerCount; ++other) {
                    const bool carried = s->IsHost() ? other != slot : other == s->config.localSlot;
                    const uint32_t have = s->slots[other].contiguous;
                    if (carried && have != kNone && have >= s->config.inputDelay && remote.acked[other] != have) {
                        unacked = true;
                    }
                }
                // Every frame's own packet carries all unacknowledged input, so a resend waits until the last
                // packet is 30 ms old: it matters while the game waits for a player (no frames) or after a
                // loss, and the link needs half the packets (the relay's traffic, phones' radios).
                if ((unacked && now - remote.lastSent > std::chrono::milliseconds(30)) ||
                    now - remote.lastSent > std::chrono::milliseconds(250)) {
                    SendInputLocked(*s, slot);
                }
            }
        }
    }
}

// XXH3 of slice `frame % kHashSlices` of MEM1 + the 64 MiB of MEM2 the game uses.
uint64_t HashSlice(uint32_t frame) {
    constexpr uint64_t kMem1 = 24ull << 20;
    constexpr uint64_t kTotal = kMem1 + (64ull << 20);
    constexpr uint64_t kSlice = kTotal / kHashSlices;
    const uint64_t begin = (frame % kHashSlices) * kSlice;
    const uint64_t end = begin + kSlice;
    XXH3_state_t* state = XXH3_createState();
    XXH3_64bits_reset(state);
    const auto add = [&](uint32_t base, uint64_t from, uint64_t to) {
        if (from < to && Memory::Contains(base + static_cast<uint32_t>(from), static_cast<size_t>(to - from))) {
            XXH3_64bits_update(state, Memory::GetPointer(base + static_cast<uint32_t>(from), static_cast<size_t>(to - from)),
                               static_cast<size_t>(to - from));
        }
    };
    add(0x80000000u, std::min(begin, kMem1), std::min(end, kMem1));
    add(0x90000000u, std::max(begin, kMem1) - kMem1, std::max(end, kMem1) - kMem1);
    const uint64_t hash = XXH3_64bits_digest(state);
    XXH3_freeState(state);
    return hash;
}

// The whole of guest memory instead of a slice at a few early frames (1, 10 and 30 s after boot):
// devices that started from a different game file, patch, mods or save differ from their first
// loads on, and a full check names that within seconds, as a setup problem rather than a desync.
bool FullCheckFrame(uint32_t frame) {
    return frame == 60 || frame == 600 || frame == kLastFullCheckFrame;
}

uint64_t FullHash(uint32_t frame) {
    const DetHash::Digest digest = DetHash::HashGuestMemory();
    const uint64_t hash = digest.mem1 ^ (digest.mem2 * 0x9E3779B97F4A7C15ull);
    RT_LOGF(RT_TAG_RUNTIME, "netplay: full memory check at frame %u: %016llx %016llx\n", frame,
            static_cast<unsigned long long>(digest.mem1), static_cast<unsigned long long>(digest.mem2));
    return hash;
}

// After a restart every device boots to the title. Until the host's player count is picked, player
// 1's input comes from here instead of the host's remote, on every device alike (it reads nothing
// but the game's own state, which is the same everywhere): the title, the host's file, the number of
// players. The other remotes stay at rest until then; afterwards everyone plays.
struct Autopilot {
    bool active = false;
    int saveFile = 0;
    uint32_t pulse = 0;           // the buttons this press holds
    bool confirmedCount = false;  // 2 went in on the right number of players
    uint32_t doneAt = 0;
};
Autopilot g_autopilot;

constexpr uint32_t kWpadScreenLeft = 0x0008, kWpadScreenRight = 0x0004, kWpadScreenDown = 0x0001, kWpadTwo = 0x0100;

// Player 1's buttons this frame, or false once the autopilot is done. It presses like a person: a
// press every 20 frames, held for 4, chosen from what is on screen when the press starts, and
// keeps pressing until the screen has moved on (a press during a menu animation is ignored).
bool AutopilotButtons(uint32_t frame, uint8_t players, uint32_t& buttons) {
    Autopilot& a = g_autopilot;
    if (!a.active) {
        return false;
    }
    buttons = 0;
    const GameMenus::SelectPlayers selectPlayers = GameMenus::SelectPlayersState();
    if (a.doneAt == 0 && a.confirmedCount &&
        (selectPlayers == GameMenus::SelectPlayers::Leaving || selectPlayers == GameMenus::SelectPlayers::Hidden)) {
        a.doneAt = frame + 30;  // the number went in: hand over once the screen is gone
    }
    if (a.doneAt != 0) {
        if (frame >= a.doneAt) {
            a.active = false;
            RT_LOGF(RT_TAG_RUNTIME, "netplay: player count picked; everyone has their remote now\n");
            return false;
        }
        return true;
    }
    if (frame % 20 == 0) {
        a.pulse = 0;
        if (selectPlayers == GameMenus::SelectPlayers::Choosing) {
            if (GameMenus::SelectPlayersSettled()) {
                const int cursor = GameMenus::SelectPlayersCursor();
                const int target = players - 1;
                if (cursor == target) {
                    a.pulse = kWpadTwo;
                    a.confirmedCount = true;
                } else if (cursor == 0) {
                    a.pulse = kWpadScreenDown;
                } else {
                    a.pulse = cursor < target ? kWpadScreenRight : kWpadScreenLeft;
                }
            }
        } else if (selectPlayers == GameMenus::SelectPlayers::Hidden) {
            if (GameMenus::FileSelectWaiting()) {
                const int cursor = GameMenus::FileSelectCursor();
                a.pulse = cursor == a.saveFile ? kWpadTwo : cursor < a.saveFile ? kWpadScreenRight : kWpadScreenLeft;
            } else if (GameMenus::CurrentScene() != 0x00A) {
                a.pulse = kWpadTwo;  // the title ("Press 2") and everything before it
            }
        }
    }
    buttons = frame % 20 < 4 ? a.pulse : 0;
    return true;
}

// BASARA_DESYNC_DUMP=1 (Android: debug.basara.desyncdump): after a DESYNC, MEM1 at two frames every device
// derives from the desync's frame alone (the next multiple of 32 at least 33 frames on, and 240 frames
// after that), as Logs/desync_<session>_<frame>_mem1.bin, so the devices' images can be diffed.
void DesyncDumpLocked(const Session& s, uint32_t retrace) {
    static const bool on = [] {
        const char* value = std::getenv("BASARA_DESYNC_DUMP");
#if defined(__ANDROID__)
        char prop[PROP_VALUE_MAX] = {};
        if (value == nullptr && __system_property_get("debug.basara.desyncdump", prop) > 0) {
            return prop[0] == '1';
        }
#endif
        return value != nullptr && value[0] == '1';
    }();
    if (!on || s.desyncFrame == 0) {
        return;
    }
    const uint32_t first = ((s.desyncFrame + 32u) / 32u + 1u) * 32u;
    if (retrace != first && retrace != first + 240u) {
        return;
    }
    constexpr size_t kMem1Bytes = 24u << 20;
    if (!Memory::Contains(0x80000000u, kMem1Bytes)) {
        return;
    }
    std::error_code ec;
    const std::filesystem::path dir = RuntimeConfigFile::ApplicationDataDirectory() / "Logs";
    std::filesystem::create_directories(dir, ec);
    const std::filesystem::path path =
        dir / ("desync_" + std::to_string(s.config.sessionId) + "_" + std::to_string(retrace) + "_mem1.bin");
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(Memory::GetPointer(0x80000000u, kMem1Bytes)),
              static_cast<std::streamsize>(kMem1Bytes));
    RT_LOGF(RT_TAG_RUNTIME, "netplay: MEM1 image at frame %u (desync at %u): %s\n", retrace, s.desyncFrame,
            RuntimeConfigFile::PathToUtf8(path).c_str());
}

// This device's input delay follows the ping. The lobby measures it once, with the phones idle; in play it is
// longer and changes, and as soon as a round trip needs more than both players' delays the game slows down for
// everyone (12 frames there and back: 200 ms). A device may change its own delay whenever it likes: the delay only
// says for which frame it sends its input, and every device plays a frame with the input that was sent for it.
void AdaptDelayLocked(Session& s) {
    const auto now = Clock::now();
    if (now - s.delayChecked < kPingWindow) {
        return;
    }
    s.delayChecked = now;
    uint32_t ping = 0;
    for (const RemoteState& remote : s.remotes) {
        ping = std::max(ping, remote.rttPeak);
    }
    if (ping == 0) {
        return;
    }
    // A client's input reaches a third player through the host: two halves.
    const uint32_t oneWay = !s.IsHost() && s.config.playerCount > 2 ? ping : ping / 2;
    const uint32_t least = std::max(s.config.inputDelay, s.relay ? kLeastRelayDelay : 0u);
    const uint32_t needed = std::clamp((oneWay + kDelayMarginMs + 16) / 17, least, std::max(kMaxInputDelay, least));
    // Up only for a ping that lasts: a single bad second is over before a longer delay helps.
    const uint32_t lasting = std::min(needed, s.delayNeeded);
    s.delayNeeded = needed;
    const uint32_t before = s.delay;
    if (lasting > s.delay) {
        s.delay = lasting;
        s.calmWindows = 0;
    } else if (needed >= s.delay) {
        s.calmWindows = 0;
    } else if (++s.calmWindows >= kCalmWindows) {
        --s.delay;
        s.calmWindows = 0;
    }
    if (s.delay != before) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: input delay %u -> %u frames (ping %u ms)\n", before, s.delay, ping);
    }
}

// Every ten seconds: the ping, the input delay and what waiting for the other players cost.
void LogLinkLocked(Session& s) {
    const auto now = Clock::now();
    if (s.link.since == Clock::time_point{}) {
        s.link.since = now;
        return;
    }
    const double span = std::chrono::duration<double>(now - s.link.since).count();
    if (span < 10.0) {
        return;
    }
    for (int slot = 0; slot < s.config.playerCount; ++slot) {
        RemoteState& remote = s.remotes[slot];
        if (remote.rttCount == 0) {
            continue;
        }
        RT_LOGF(RT_TAG_RUNTIME, "netplay: %.0f s, player %d: ping %u/%u/%u ms (least/average/most), input delay %u frames\n",
                span, slot + 1, remote.rttMin, static_cast<uint32_t>(remote.rttSum / remote.rttCount), remote.rttMax, s.delay);
        remote.rttMin = remote.rttMax = remote.rttCount = 0;
        remote.rttSum = 0;
    }
    if (s.link.waits != 0) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: %.0f s: waited for input %u times, %.0f ms in all, the longest %.0f ms\n", span,
                s.link.waits, s.link.waitedMs, s.link.longestMs);
    }
    s.link = {};
    s.link.since = now;
}

// The FrameInput source: sample this device's controller for frame retrace + delay, then wait for
// every player's input for this frame.
void FrameSource(uint32_t retrace, FrameInput::Frame& frame) {
    Session& s = *g_session;

    // This frame's memory, as every device sees it at this same point.
    AxDspHle::JoinMixWorker();
    // And what a pair (an extra character and the general he is built on) keeps outside it: all of it every frame, 0 without
    // one, which leaves the number as it was.
    const uint64_t ownRecords = UtageRosterOwnPrint();
    const uint64_t hash = (FullCheckFrame(retrace) ? FullHash(retrace) : HashSlice(retrace)) ^ ownRecords * 0x9E3779B97F4A7C15ull;

    const FrameInput::Frame local = FrameInput::SampleLocal();
    InputRecord mine;
    mine.connected = local[0].connected;
    mine.kind = KindCode(local[0].kind);
    mine.sample = local[0].sample;
    // The HOME Menu would pause one device only: the remote's HOME and the Classic Controller's.
    mine.sample.hold &= ~static_cast<uint32_t>(kWpadHome);
    mine.sample.clHold &= ~static_cast<uint32_t>(kClHome);
    if (!mine.connected) {
        mine = Neutral();  // a player always has a remote in the session
    }
    mine = Normalized(mine);

    std::unique_lock<std::mutex> lock(s.mutex);
    DesyncDumpLocked(s, retrace);
    s.frame = retrace;
    s.hashes[retrace % kRing] = hash;
    s.hashFrames[retrace % kRing] = retrace;
    s.ownRecords[retrace % kRing] = ownRecords;
    s.latestHashFrame = retrace;
    SlotState& own = s.slots[s.config.localSlot];
    if (own.contiguous == kNone) {
        own.contiguous = s.config.inputDelay - 1;  // frames below the delay are implicit
    }
    AdaptDelayLocked(s);
    LogLinkLocked(s);
    // After the delay went up this input holds for the frames in between as well; after it went down the frames
    // up to here have theirs already.
    for (uint32_t frame = own.contiguous + 1; frame <= retrace + s.delay; ++frame) {
        own.Put(frame, mine);
    }
    SendAllLocked(s);

    // Wait for every slot's input for this frame.
    bool waited = false;
    for (;;) {
        int missing = -1;
        for (int slot = 0; slot < s.config.playerCount; ++slot) {
            if (retrace >= s.config.inputDelay && !s.slots[slot].Has(retrace)) {
                missing = slot;
                break;
            }
        }
        if (missing < 0) {
            break;
        }
        if (!waited) {
            waited = true;
            s.waitStart = Clock::now();
        }
        s.waitingFor = missing;
        s.inputArrived.wait_for(lock, std::chrono::milliseconds(50));
        const auto waitedFor = Clock::now() - s.waitStart;
        // A device silent this long is gone (closed, crashed, out of range). Clients hear everyone
        // through the host, so for them it is the host that went quiet.
        const int path = s.IsHost() ? missing : 0;
        if (s.lostSlot < 0 && waitedFor > std::chrono::seconds(12) &&
            Clock::now() - s.remotes[path].lastHeard > std::chrono::seconds(12)) {
            s.lostSlot = missing;
            if (s.endedAt == Clock::time_point{}) {
                s.endedAt = Clock::now();
            }
            RT_LOGF(RT_TAG_RUNTIME, "netplay: lost player %d\n", missing + 1);
        }
        if (waitedFor > std::chrono::milliseconds(1000) && g_stallHandler != nullptr) {
            lock.unlock();
            g_stallHandler();
            lock.lock();
        }
        static Clock::time_point lastReport{};
        if (waitedFor > std::chrono::seconds(2) && Clock::now() - lastReport > std::chrono::seconds(2)) {
            lastReport = Clock::now();
            RT_LOGF(RT_TAG_RUNTIME, "netplay: frame %u waiting for player %d (%lld ms)%s\n", retrace, missing + 1,
                    static_cast<long long>(std::chrono::duration_cast<std::chrono::milliseconds>(waitedFor).count()),
                    (s.awaySlots >> missing & 1u) != 0 ? ", who left the app" : "");
        }
    }
    s.waitingFor = -1;
    if (waited) {
        const double ms = std::chrono::duration<double, std::milli>(Clock::now() - s.waitStart).count();
        ++s.link.waits;
        s.link.waitedMs += ms;
        s.link.longestMs = std::max(s.link.longestMs, ms);
    }

    for (uint32_t chan = 0; chan < frame.size(); ++chan) {
        FrameInput::Remote& remote = frame[chan];
        remote = {};
        if (chan >= s.config.playerCount) {
            continue;
        }
        const InputRecord record =
            retrace < s.config.inputDelay ? Neutral() : s.slots[chan].records[retrace % kRing];
        remote.connected = record.connected;
        remote.kind = KindFromCode(record.kind);
        remote.sample = record.sample;
        remote.sample.hasNunchuk = record.connected && record.kind == 1;
        remote.sample.hasClassic = record.connected && record.kind == 2;
    }
    NetplayReplay::RecordFrame(retrace, frame, s.config.playerCount);  // BASARA_NETPLAY_RECORD
    uint32_t autopilot = 0;
    if (AutopilotButtons(retrace, s.config.playerCount, autopilot)) {
        for (uint32_t chan = 0; chan < s.config.playerCount && chan < frame.size(); ++chan) {
            FrameInput::Remote& remote = frame[chan];
            remote.connected = true;
            remote.kind = WiiRemoteInput::Kind::Remote;
            remote.sample = Neutral().sample;
            if (chan == 0) {
                remote.sample.hold = autopilot;
            }
        }
    }
    lock.unlock();
    if (waited) {
        // Don't race to catch up after a wait: that only puts this device ahead again.
        DetClock::ResetPacing();
    }
}

std::string Field(const std::string& text, const char* key) {
    const std::string needle = std::string(key) + "=";
    size_t pos = 0;
    while ((pos = text.find(needle, pos)) != std::string::npos) {
        if (pos == 0 || text[pos - 1] == ';') {
            const size_t start = pos + needle.size();
            const size_t end = text.find(';', start);
            return text.substr(start, end == std::string::npos ? std::string::npos : end - start);
        }
        pos += needle.size();
    }
    return {};
}

} // namespace

bool LoadConfigFromEnvironment(Config& out) {
    // BASARA_REPLAY: a recorded session played again (netplay_replay.h), before any network session.
    if (NetplayReplay::Prepare(out)) {
        return true;
    }
    std::string text;
    if (const char* env = std::getenv("BASARA_NETPLAY"); env != nullptr) {
        text = env;
    }
#if defined(__ANDROID__)
    if (text.empty()) {
        char value[PROP_VALUE_MAX] = {};
        if (__system_property_get("debug.basara.net", value) > 0) {
            text = value;
        }
    }
#endif
    if (text.empty()) {
        return false;
    }
    Config config;
    config.sessionId = std::strtoull(Field(text, "id").c_str(), nullptr, 10);
    config.localSlot = static_cast<uint8_t>(std::strtoul(Field(text, "slot").c_str(), nullptr, 10));
    if (const std::string players = Field(text, "players"); !players.empty()) {
        config.playerCount = static_cast<uint8_t>(std::strtoul(players.c_str(), nullptr, 10));
    }
    if (const std::string delay = Field(text, "delay"); !delay.empty()) {
        config.inputDelay = static_cast<uint32_t>(std::strtoul(delay.c_str(), nullptr, 10));
    }
    config.port = static_cast<uint16_t>(std::strtoul(Field(text, "port").c_str(), nullptr, 10));
    config.host = Field(text, "host");
    config.autopilot = Field(text, "autopilot") == "1";
    config.saveFile = static_cast<int>(std::strtol(Field(text, "file").c_str(), nullptr, 10));
    config.frameskip = static_cast<int>(std::strtol(Field(text, "fs").c_str(), nullptr, 10));
    config.cutscene60 = Field(text, "c60") != "0";
    config.cameraPercent = static_cast<uint8_t>(
        std::clamp(static_cast<int>(std::strtol(Field(text, "cam").c_str(), nullptr, 10)), 100, kMaxCameraPercent));
    config.hideTalk = Field(text, "talk") == "1";
    config.ownOugi = Field(text, "own") == "1";
    config.knows = static_cast<uint8_t>(std::strtoul(Field(text, "knows").c_str(), nullptr, 10));
    config.relay = Field(text, "relay");
    config.relayToken = std::strtoull(Field(text, "token").c_str(), nullptr, 10);
    config.relaySlot = static_cast<uint8_t>(std::strtoul(Field(text, "rslot").c_str(), nullptr, 10));
    if (config.sessionId == 0 || config.playerCount < 2 || config.playerCount > kMaxSlots ||
        config.localSlot >= config.playerCount || config.inputDelay < 1 || config.inputDelay > 30 ||
        (config.localSlot != 0 && config.host.empty() && config.relay.empty()) ||
        (!config.relay.empty() && config.relayToken == 0)) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: ignoring malformed session settings '%s'\n", text.c_str());
        return false;
    }
    out = config;
    return true;
}

bool Start(const Config& config) {
    if (g_session != nullptr) {
        return true;
    }
    auto* s = new Session();
    s->config = config;
    s->delay = config.inputDelay;
    if (!config.replay.empty()) {
        // A replay: deterministic mode and the session's rules for every device, the input from the file.
        g_session = s;
        g_autopilot.active = false;
        DetClock::Enable();
        FrameInput::SetSource(&NetplayReplay::FrameSource);
        g_active.store(true, std::memory_order_release);
        RT_LOGF(RT_TAG_RUNTIME, "netplay: replaying %s (%u players, frameskip mode %d, cutscene 60 %s)\n",
                config.replay.c_str(), config.playerCount, config.frameskip, config.cutscene60 ? "on" : "off");
        return true;
    }
    NetplayReplay::BeginRecording(config);  // BASARA_NETPLAY_RECORD
    if (!config.relay.empty()) {
        // Relay mode: the room member the lobby was, through the relay; the host is slot 0's address there.
        Netplay::Address server;
        if (!Netplay::ResolveAddress(config.relay, Netplay::kRelayPort, server)) {
            RT_LOGF(RT_TAG_RUNTIME, "netplay: cannot resolve the relay '%s'\n", config.relay.c_str());
            delete s;
            return false;
        }
        Netplay::SetPreferredNetwork(0);  // the phone's default network (Wi-Fi or mobile data, as it changes)
        if (!s->socket.Open(0)) {
            RT_LOGF(RT_TAG_RUNTIME, "netplay: cannot open a UDP socket\n");
            delete s;
            return false;
        }
        s->relay = std::make_shared<Netplay::RelayLink>(server);
        s->relay->SetMember(config.relayToken, config.relaySlot);
        s->relay->SetListed(false);  // the game is on: no longer in the relay's list of public rooms
        s->socket.SetTransport(s->relay);
        g_packetLimit = Netplay::kRelayMaxPayload;
        s->hostAddress = Netplay::RelaySlotAddress(0);
    } else if (!s->IsHost() && !Netplay::ResolveAddress(config.host, Netplay::kDefaultPort, s->hostAddress)) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: cannot resolve the host '%s'\n", config.host.c_str());
        delete s;
        return false;
    }
    const uint16_t port = config.port != 0 ? config.port : s->IsHost() ? Netplay::kDefaultPort : 0;
    // Right after a restart the old process may still hold the port for a moment.
    bool opened = s->relay != nullptr || s->socket.Open(port);
    for (int attempt = 0; !opened && port != 0 && attempt < 30; ++attempt) {
        std::this_thread::sleep_for(std::chrono::milliseconds(100));
        opened = s->socket.Open(port);
    }
    if (!opened && !(port != 0 && !s->IsHost() && s->socket.Open(0))) {  // (relay mode opened its own above)
        RT_LOGF(RT_TAG_RUNTIME, "netplay: cannot open UDP port %u\n", port);
        delete s;
        return false;
    }
    // Frames below the input delay are implicit neutral input for everyone.
    for (int slot = 0; slot < config.playerCount; ++slot) {
        s->slots[slot].contiguous = config.inputDelay - 1;
    }
    g_session = s;
    // Utage: no autopilot. It reads NSMBW's menus (game_menus.cpp is stubbed for Utage), so it never
    // finished and held every player's remote at rest. The players go through the title themselves;
    // their input is the same on every device, so that stays in step.
    g_autopilot.active = false;
    g_autopilot.saveFile = config.saveFile;
    DetClock::Enable();
    FrameInput::SetSource(&FrameSource);
    s->thread = std::thread(NetworkThread, s);
    g_active.store(true, std::memory_order_release);
    RT_LOGF(RT_TAG_RUNTIME,
            "netplay: session %llu, player %u of %u, input delay %u frames, UDP port %u%s%s%s%s\n",
            static_cast<unsigned long long>(config.sessionId), config.localSlot + 1, config.playerCount,
            config.inputDelay, s->socket.LocalPort(), s->IsHost() ? "" : ", host ",
            s->IsHost() ? "" : Netplay::ToString(s->hostAddress).c_str(), s->relay ? ", through the relay " : "",
            s->relay ? config.relay.c_str() : "");
    RT_LOGF(RT_TAG_RUNTIME,
            "netplay: the host's settings for every device: frameskip mode %d, cutscene 60 %s, camera distance %d%%, talk box %s, own generals' skills %s; every app knows %02x\n",
            config.frameskip, config.cutscene60 ? "on" : "off", config.cameraPercent, config.hideTalk ? "hidden" : "shown",
            config.ownOugi ? "switched" : "as chosen", config.knows);
    return true;
}

bool Active() {
    return g_active.load(std::memory_order_acquire);
}

int SessionFrameskip() {
    return Active() ? g_session->config.frameskip : 0;
}

bool SessionCutscene60() {
    return Active() ? g_session->config.cutscene60 : true;
}

bool SessionHideTalk() {
    return Active() && g_session->config.hideTalk;
}

bool SessionOwnOugi() {
    return Active() && g_session->config.ownOugi;
}

bool AllKnow(uint8_t bits) {
    return Active() && (g_session->config.knows & bits) == bits;
}

float SessionCameraDistance() {
    return Active() ? static_cast<float>(g_session->config.cameraPercent) / 100.0f : 1.0f;
}

int LocalSlot() {
    return Active() ? static_cast<int>(g_session->config.localSlot) : -1;
}

void SetStallHandler(StallHandler handler) {
    g_stallHandler = handler;
}

Status GetStatus() {
    Status status;
    if (!Active()) {
        return status;
    }
    Session& s = *g_session;
    std::lock_guard<std::mutex> lock(s.mutex);
    status.active = true;
    status.localSlot = s.config.localSlot;
    status.playerCount = s.config.playerCount;
    status.frame = s.frame;
    status.waitingForSlot = s.waitingFor;
    if (s.waitingFor >= 0) {
        status.waitedMs = static_cast<uint32_t>(
            std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - s.waitStart).count());
    }
    status.desyncFrame = s.desyncFrame;
    status.lostSlot = s.lostSlot;
    status.leftSlot = s.leftSlot;
    // The one the game waits for, when that one is away.
    for (int slot = 0; slot < s.config.playerCount; ++slot) {
        if ((s.awaySlots >> slot & 1u) != 0 && (status.awaySlot < 0 || slot == s.waitingFor)) {
            status.awaySlot = slot;
        }
    }
    for (int slot = 0; slot < kMaxSlots; ++slot) {
        status.pingMs[slot] = s.remotes[slot].rttMs;
    }
    status.inputDelay = s.delay;
    status.relay = s.relay != nullptr;
    status.relayRttMs = s.relay ? s.relay->RttMs() : 0;
    if (s.endedAt != Clock::time_point{}) {
        status.endedMs = static_cast<uint32_t>(
            std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - s.endedAt).count());
        status.endedMs = std::max<uint32_t>(status.endedMs, 1);
    }
    return status;
}

void SetAway(bool away) {
    g_away.store(away, std::memory_order_relaxed);  // the network thread sees it within 2 ms and tells the others
}

void SendBye() {
    if (!Active()) {
        return;
    }
    Session& s = *g_session;
    std::lock_guard<std::mutex> lock(s.mutex);
    Writer w;
    WriteHeader(w, s, kBye);
    for (int round = 0; round < 3; ++round) {
        if (s.IsHost()) {
            for (int slot = 1; slot < s.config.playerCount; ++slot) {
                if (s.remotes[slot].address.Valid()) {
                    s.socket.SendTo(s.remotes[slot].address, w.data, w.size);
                }
            }
        } else if (s.hostAddress.Valid()) {
            s.socket.SendTo(s.hostAddress, w.data, w.size);
        }
    }
    if (s.relay) {
        s.relay->SendLeave(s.socket);  // and the relay's room (the host leaving ends it)
    }
    RT_LOGF(RT_TAG_RUNTIME, "netplay: leaving the session (told the other players)\n");
}

} // namespace NetplaySession
