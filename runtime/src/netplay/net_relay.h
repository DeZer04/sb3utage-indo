#pragma once

#include "netplay/net_socket.h"

#include <chrono>
#include <cstddef>
#include <cstdint>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

// Network play over the internet: the room-code relay (tools/netplay-relay, protocol "SB3R" version 1). Phones
// behind carrier NAT can't reach each other, but both reach the relay: the host makes a room there and gets a
// six-letter code, the other player joins with the code, and from then on the relay forwards the lobby's and
// the session's own datagrams between the two, unchanged.
//
// A RelayLink is a SocketTransport: a socket put behind it sends to a room member's slot address (RelaySlotAddress)
// as DATA through the relay and receives what the relay forwards from that slot's address, so the lobby and the
// session run as on a LAN, with slot addresses for device addresses. The link keeps the member alive with PING
// every 2 s and moves it to a new address by its token (a phone that switched from Wi-Fi to mobile data, or the
// game restarting into the session).
namespace Netplay {

inline constexpr uint16_t kRelayPort = 52131;
// The relay forwards at most this much per datagram.
inline constexpr size_t kRelayMaxPayload = 1200;
// What the relay tells about a room (public list, a refused join): at most this many bytes of each.
inline constexpr size_t kRelayMaxPatch = 40;
inline constexpr size_t kRelayMaxMods = 96;
// `text` as the relay hands it on: cut to `most` bytes, never inside a letter.
std::string RelayText(const std::string& text, size_t most);

// A room member's slot as an address: 240.0.0.<slot + 1>, port 1 (a reserved range no device has).
Address RelaySlotAddress(uint8_t slot);
bool RelaySlotOf(const Address& address, uint8_t& slot);

enum class RelayError : uint8_t {
    None = 0,
    NoRoom = 1,      // no room with that code
    Full = 2,
    Mismatch = 3,    // the room runs another app version or game setup (detail: the room's version code)
    RateLimit = 4,   // too many rooms or joins from this address in a minute
    OldVersion = 5,  // the relay wants a newer app (detail: the lowest version code it takes)
    ServerFull = 6,
    BadRequest = 7,
    Removed = 8,     // the host removed this player from the room
};
const char* RelayErrorName(RelayError error);

class RelayLink final : public SocketTransport {
public:
    explicit RelayLink(const Address& server);
    const Address& Server() const { return m_server; }

    // Membership: from CREATED / JOINED, or from the session file after the restart.
    void SetMember(uint64_t token, uint8_t slot);
    uint64_t Token() const;
    uint8_t Slot() const;

    // Requests; the caller repeats them until an answer comes (TakeAnswer). `nonce` ties the answer to it.
    // `listed`: a public room, shown to players looking for one; patch and mods are what the list and a refused
    // join say about it. A relay without the list ignores all three.
    void SendCreate(UdpSocket& socket, uint64_t nonce, uint32_t appVersion, uint64_t compat, uint8_t maxPlayers,
                    const std::string& name, bool listed, const std::string& patch, const std::string& mods);
    void SendJoin(UdpSocket& socket, uint64_t nonce, const std::string& code, uint32_t appVersion, uint64_t compat,
                  const std::string& name);
    // Leaving the room for good (not for the restart into the session).
    void SendLeave(UdpSocket& socket);
    // Host: this player leaves the relay's room and can't come back to it.
    void SendKick(UdpSocket& socket, uint8_t slot);
    // Host: whether the public list shows the room (told with every PING, so a lost packet doesn't matter).
    void SetListed(bool listed);

    struct Answer {
        enum class Kind { Created, Joined, Error } kind = Kind::Error;
        uint64_t nonce = 0;
        std::string code;                 // Created
        uint64_t token = 0;               // Created, Joined
        uint8_t slot = 0;                 // Created, Joined
        uint8_t maxPlayers = 0;           // Joined
        std::vector<std::pair<uint8_t, std::string>> members;  // Joined: everyone in the room, this device too
        RelayError error = RelayError::None;                    // Error
        uint32_t detail = 0;                                    // Error
        std::string patch, mods;  // Error Mismatch: what the room runs, when the relay says it (RelayText)
    };
    bool TakeAnswer(Answer& out);

    struct PeerEvent {
        uint8_t slot = 0;
        bool joined = false;  // false: left (or timed out at the relay)
        std::string name;
    };
    bool TakePeerEvent(PeerEvent& out);

    uint32_t RttMs() const;  // to the relay (PING / PONG), 0 before the first answer
    bool Heard() const;      // anything came from the relay

    // SocketTransport: datagrams to a slot address go as DATA, other addresses are dropped (broadcasts, LAN).
    bool Send(UdpSocket& socket, const Address& to, const void* data, size_t size) override;
    int Receive(UdpSocket& socket, Address& from, void* buffer, size_t capacity, int timeoutMs) override;

private:
    using Clock = std::chrono::steady_clock;
    void PingIfDue(UdpSocket& socket);
    // A datagram from the relay: DATA_FROM fills from / buffer and returns its size; the rest is kept, 0.
    int Handle(const uint8_t* data, size_t size, Address& from, void* buffer, size_t capacity);

    Address m_server;
    mutable std::mutex m_mutex;
    uint64_t m_token = 0;
    uint8_t m_slot = 0;
    uint8_t m_listing = 0;  // PING's last byte: 0 nothing said, 1 show, 2 hide
    std::vector<Answer> m_answers;
    std::vector<PeerEvent> m_peers;
    uint32_t m_rttMs = 0;
    bool m_heard = false;
    Clock::time_point m_lastPing{};
    const Clock::time_point m_origin = Clock::now();
};

} // namespace Netplay
