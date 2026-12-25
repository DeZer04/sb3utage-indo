#include "netplay/net_relay.h"

#include "runtime_log.h"

#include <algorithm>
#include <cstring>

namespace Netplay {
namespace {

constexpr uint32_t kRelayMagic = 0x52334253u;  // "SB3R"
constexpr uint8_t kRelayVersion = 1;
constexpr size_t kRelayHeader = 8;
constexpr size_t kRelayMinRequest = 96;  // CREATE and JOIN are padded so no answer is bigger than its question
constexpr size_t kRelayMaxName = 24;
constexpr size_t kRelayCodeLength = 6;
constexpr auto kRelayPingEvery = std::chrono::seconds(2);

enum RelayType : uint8_t {
    kCreate = 1,
    kCreated = 2,
    kJoin = 3,
    kJoined = 4,
    kPeer = 5,
    kData = 6,
    kDataFrom = 7,
    kPing = 8,
    kPong = 9,
    kLeave = 10,
    kKick = 13,
    kError = 15,
};

constexpr uint32_t kSlotNet = 0xF0000000u;  // 240.0.0.0
constexpr uint16_t kSlotPort = 1;

struct RelayWriter {
    uint8_t data[1400];
    size_t size = 0;
    bool overflow = false;
    explicit RelayWriter(uint8_t type) {
        U32(kRelayMagic);
        U8(kRelayVersion);
        U8(type);
        U16(0);
    }
    void Raw(const void* p, size_t n) {
        if (size + n > sizeof(data)) {
            overflow = true;
            return;
        }
        std::memcpy(data + size, p, n);
        size += n;
    }
    void U8(uint8_t v) { Raw(&v, 1); }
    void U16(uint16_t v) {
        const uint8_t b[2] = {static_cast<uint8_t>(v), static_cast<uint8_t>(v >> 8)};
        Raw(b, 2);
    }
    void U32(uint32_t v) {
        const uint8_t b[4] = {static_cast<uint8_t>(v), static_cast<uint8_t>(v >> 8), static_cast<uint8_t>(v >> 16),
                              static_cast<uint8_t>(v >> 24)};
        Raw(b, 4);
    }
    void U64(uint64_t v) {
        U32(static_cast<uint32_t>(v));
        U32(static_cast<uint32_t>(v >> 32));
    }
    void Text(const std::string& s, size_t most) {
        const std::string cut = RelayText(s, most);
        U8(static_cast<uint8_t>(cut.size()));
        Raw(cut.data(), cut.size());
    }
    void Str(const std::string& s) { Text(s, kRelayMaxName); }
    void PadTo(size_t n) {
        while (size < n && !overflow) {
            U8(0);
        }
    }
};

struct RelayReader {
    const uint8_t* p;
    size_t n;
    size_t pos = kRelayHeader;
    bool bad = false;
    const uint8_t* Take(size_t k) {
        static const uint8_t zeros[8] = {};
        if (bad || pos + k > n) {
            bad = true;
            return zeros;
        }
        const uint8_t* at = p + pos;
        pos += k;
        return at;
    }
    uint8_t U8() { return *Take(1); }
    uint16_t U16() {
        const uint8_t* b = Take(2);
        return static_cast<uint16_t>(b[0] | (b[1] << 8));
    }
    uint32_t U32() {
        const uint8_t* b = Take(4);
        return static_cast<uint32_t>(b[0]) | (static_cast<uint32_t>(b[1]) << 8) | (static_cast<uint32_t>(b[2]) << 16) |
               (static_cast<uint32_t>(b[3]) << 24);
    }
    uint64_t U64() {
        const uint64_t lo = U32();
        return lo | (static_cast<uint64_t>(U32()) << 32);
    }
    std::string Str() { return Text(kRelayMaxName); }
    std::string Text(size_t most) {
        const uint8_t k = U8();
        if (k > most) {
            bad = true;
            return {};
        }
        const uint8_t* b = Take(k);
        return bad ? std::string() : std::string(reinterpret_cast<const char*>(b), k);
    }
};

} // namespace

std::string RelayText(const std::string& text, size_t most) {
    size_t n = std::min(text.size(), most);
    // Before a UTF-8 continuation byte is inside a letter.
    while (n > 0 && n < text.size() && (static_cast<uint8_t>(text[n]) & 0xC0u) == 0x80u) {
        --n;
    }
    return text.substr(0, n);
}

Address RelaySlotAddress(uint8_t slot) {
    return Address{kSlotNet | (static_cast<uint32_t>(slot) + 1u), kSlotPort};
}

bool RelaySlotOf(const Address& address, uint8_t& slot) {
    if ((address.ip & 0xFFFFFF00u) != kSlotNet || address.port != kSlotPort || (address.ip & 0xFFu) == 0) {
        return false;
    }
    slot = static_cast<uint8_t>((address.ip & 0xFFu) - 1u);
    return true;
}

const char* RelayErrorName(RelayError error) {
    switch (error) {
    case RelayError::None: return "none";
    case RelayError::NoRoom: return "no_room";
    case RelayError::Full: return "full";
    case RelayError::Mismatch: return "mismatch";
    case RelayError::RateLimit: return "rate_limit";
    case RelayError::OldVersion: return "old_version";
    case RelayError::ServerFull: return "server_full";
    case RelayError::BadRequest: return "bad_request";
    case RelayError::Removed: return "removed";
    }
    return "unknown";
}

RelayLink::RelayLink(const Address& server) : m_server(server) {}

void RelayLink::SetMember(uint64_t token, uint8_t slot) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_token = token;
    m_slot = slot;
    m_lastPing = {};  // ping at once: the relay learns this device's address now (after a restart, a new port)
}

uint64_t RelayLink::Token() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_token;
}

uint8_t RelayLink::Slot() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_slot;
}

void RelayLink::SetListed(bool listed) {
    std::lock_guard<std::mutex> lock(m_mutex);
    const uint8_t listing = listed ? 1 : 2;
    if (m_listing != listing) {
        m_listing = listing;
        m_lastPing = {};  // tell the relay at once
    }
}

void RelayLink::SendCreate(UdpSocket& socket, uint64_t nonce, uint32_t appVersion, uint64_t compat, uint8_t maxPlayers,
                           const std::string& name, bool listed, const std::string& patch, const std::string& mods) {
    RelayWriter w(kCreate);
    w.U64(nonce);
    w.U32(appVersion);
    w.U64(compat);
    w.U8(maxPlayers);
    w.Str(name);
    w.U8(listed ? 1 : 0);
    w.Text(patch, kRelayMaxPatch);
    w.Text(mods, kRelayMaxMods);
    w.PadTo(kRelayMinRequest);
    socket.SendRaw(m_server, w.data, w.size);
}

void RelayLink::SendJoin(UdpSocket& socket, uint64_t nonce, const std::string& code, uint32_t appVersion,
                         uint64_t compat, const std::string& name) {
    RelayWriter w(kJoin);
    w.U64(nonce);
    char text[kRelayCodeLength] = {};
    for (size_t i = 0; i < kRelayCodeLength && i < code.size(); ++i) {
        text[i] = code[i];
    }
    w.Raw(text, kRelayCodeLength);
    w.U32(appVersion);
    w.U64(compat);
    w.Str(name);
    // The relay never answers with more than it was asked with: room for the patch and mods of a refusal.
    w.PadTo(kRelayMinRequest + kRelayMaxPatch + kRelayMaxMods);
    socket.SendRaw(m_server, w.data, w.size);
}

void RelayLink::SendKick(UdpSocket& socket, uint8_t slot) {
    const uint64_t token = Token();
    if (token == 0) {
        return;
    }
    RelayWriter w(kKick);
    w.U64(token);
    w.U8(slot);
    for (int i = 0; i < 2; ++i) {
        socket.SendRaw(m_server, w.data, w.size);
    }
}

void RelayLink::SendLeave(UdpSocket& socket) {
    const uint64_t token = Token();
    if (token == 0) {
        return;
    }
    RelayWriter w(kLeave);
    w.U64(token);
    for (int i = 0; i < 2; ++i) {
        socket.SendRaw(m_server, w.data, w.size);
    }
}

bool RelayLink::TakeAnswer(Answer& out) {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_answers.empty()) {
        return false;
    }
    out = std::move(m_answers.front());
    m_answers.erase(m_answers.begin());
    return true;
}

bool RelayLink::TakePeerEvent(PeerEvent& out) {
    std::lock_guard<std::mutex> lock(m_mutex);
    if (m_peers.empty()) {
        return false;
    }
    out = std::move(m_peers.front());
    m_peers.erase(m_peers.begin());
    return true;
}

uint32_t RelayLink::RttMs() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_rttMs;
}

bool RelayLink::Heard() const {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_heard;
}

bool RelayLink::Send(UdpSocket& socket, const Address& to, const void* data, size_t size) {
    uint8_t slot = 0;
    const uint64_t token = Token();
    if (token == 0 || !RelaySlotOf(to, slot) || size > kRelayMaxPayload) {
        return false;  // not a room member (a broadcast, a LAN device), or too big for the relay
    }
    RelayWriter w(kData);
    w.U64(token);
    w.U8(slot);
    w.Raw(data, size);
    return !w.overflow && socket.SendRaw(m_server, w.data, w.size);
}

void RelayLink::PingIfDue(UdpSocket& socket) {
    uint64_t token = 0;
    uint32_t now = 0;
    uint8_t listing = 0;
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        const auto at = Clock::now();
        if (m_token == 0 || at - m_lastPing < kRelayPingEvery) {
            return;
        }
        m_lastPing = at;
        token = m_token;
        listing = m_slot == 0 ? m_listing : 0;
        now = static_cast<uint32_t>(std::chrono::duration_cast<std::chrono::milliseconds>(at - m_origin).count());
    }
    RelayWriter w(kPing);
    w.U64(token);
    w.U32(now == 0 ? 1 : now);
    if (listing != 0) {
        w.U8(listing);
    }
    socket.SendRaw(m_server, w.data, w.size);
}

int RelayLink::Handle(const uint8_t* data, size_t size, Address& from, void* buffer, size_t capacity) {
    RelayReader r{data, size};
    r.pos = 0;
    const uint32_t magic = r.U32();
    const uint8_t version = r.U8();
    const uint8_t type = r.U8();
    r.U16();
    if (r.bad || magic != kRelayMagic || version != kRelayVersion) {
        return 0;
    }
    std::lock_guard<std::mutex> lock(m_mutex);
    m_heard = true;
    switch (type) {
    case kDataFrom: {
        const uint8_t slot = r.U8();
        if (r.bad) {
            return 0;
        }
        const size_t n = size - r.pos;
        if (n == 0 || n > capacity) {
            return 0;
        }
        std::memcpy(buffer, data + r.pos, n);
        from = RelaySlotAddress(slot);
        return static_cast<int>(n);
    }
    case kPong: {
        const uint32_t sent = r.U32();
        const uint32_t now =
            static_cast<uint32_t>(std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - m_origin).count());
        if (!r.bad && sent != 0 && now >= sent) {
            m_rttMs = std::max<uint32_t>(now - sent, 1);
        }
        return 0;
    }
    case kCreated: {
        Answer a;
        a.kind = Answer::Kind::Created;
        a.nonce = r.U64();
        const uint8_t* code = r.Take(kRelayCodeLength);
        a.code.assign(reinterpret_cast<const char*>(code), kRelayCodeLength);
        a.token = r.U64();
        a.slot = r.U8();
        r.U16();  // the keepalive the relay asks for (2 s; PING every 2 s here)
        if (!r.bad) {
            m_answers.push_back(std::move(a));
        }
        return 0;
    }
    case kJoined: {
        Answer a;
        a.kind = Answer::Kind::Joined;
        a.nonce = r.U64();
        a.token = r.U64();
        a.slot = r.U8();
        a.maxPlayers = r.U8();
        const uint8_t count = r.U8();
        for (uint8_t i = 0; i < count && !r.bad; ++i) {
            const uint8_t slot = r.U8();
            a.members.emplace_back(slot, r.Str());
        }
        if (!r.bad) {
            m_answers.push_back(std::move(a));
        }
        return 0;
    }
    case kPeer: {
        PeerEvent e;
        e.slot = r.U8();
        e.joined = r.U8() == 1;
        e.name = r.Str();
        if (!r.bad) {
            m_peers.push_back(std::move(e));
        }
        return 0;
    }
    case kError: {
        Answer a;
        a.kind = Answer::Kind::Error;
        a.nonce = r.U64();
        a.error = static_cast<RelayError>(r.U8());
        a.detail = r.U32();
        if (!r.bad && r.pos < size) {
            // Which patch and mods the room has; an older relay ends before them.
            a.patch = r.Text(kRelayMaxPatch);
            a.mods = r.pos < size ? r.Text(kRelayMaxMods) : std::string();
            if (r.bad) {
                a.patch.clear();
                a.mods.clear();
                r.bad = false;
            }
        }
        if (!r.bad) {
            m_answers.push_back(std::move(a));
        }
        return 0;
    }
    default:
        return 0;
    }
}

int RelayLink::Receive(UdpSocket& socket, Address& from, void* buffer, size_t capacity, int timeoutMs) {
    const auto deadline = Clock::now() + std::chrono::milliseconds(std::max(timeoutMs, 0));
    uint8_t raw[1600];
    for (;;) {
        PingIfDue(socket);
        const auto now = Clock::now();
        const int wait = now >= deadline ? 0
                                         : static_cast<int>(std::chrono::duration_cast<std::chrono::milliseconds>(
                                                                deadline - now)
                                                                .count());
        Address source;
        const int got = socket.ReceiveRaw(source, raw, sizeof(raw), wait);
        if (got < 0) {
            return -1;
        }
        if (got > 0 && source == m_server) {
            const int delivered = Handle(raw, static_cast<size_t>(got), from, buffer, capacity);
            if (delivered > 0) {
                return delivered;
            }
        }
        // Something came that was the relay's own (or a stray LAN packet): look again until the time is up.
        if (got == 0 && Clock::now() >= deadline) {
            return 0;
        }
    }
}

} // namespace Netplay
