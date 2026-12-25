#pragma once

#include <cstddef>
#include <cstdint>
#include <memory>
#include <string>
#include <string_view>
#include <vector>

// A small UDP layer for network play, on Winsock and BSD sockets alike. IPv4 only: LAN and
// Tailscale's 100.64.0.0/10 addresses are all the game needs.
namespace Netplay {

// The well-known port rooms are discovered and played on.
inline constexpr uint16_t kDefaultPort = 52130;

struct Address {
    uint32_t ip = 0;    // host byte order
    uint16_t port = 0;  // host byte order

    bool Valid() const { return ip != 0 && port != 0; }
    bool operator==(const Address& other) const { return ip == other.ip && port == other.port; }
    bool operator!=(const Address& other) const { return !(*this == other); }
};

std::string ToString(const Address& address);
std::string IpToString(uint32_t ip);
// "a.b.c.d" or "a.b.c.d:port" (numeric only); `defaultPort` when no port is given.
bool ParseAddress(std::string_view text, uint16_t defaultPort, Address& out);
// Numeric address, or a host name through the system resolver (Tailscale MagicDNS names work while
// Tailscale is up). Blocks; call from the network thread.
bool ResolveAddress(const std::string& text, uint16_t defaultPort, Address& out);
// 100.64.0.0/10, where Tailscale numbers its devices.
bool IsTailscaleIp(uint32_t ip);

class UdpSocket;

// What a socket can be put behind (net_relay.h: the room-code relay): it sees every datagram the lobby or the
// session sends and receives, and uses the plain path (SendRaw, ReceiveRaw) for its own.
class SocketTransport {
public:
    virtual ~SocketTransport() = default;
    virtual bool Send(UdpSocket& socket, const Address& to, const void* data, size_t size) = 0;
    // One datagram for the caller within timeoutMs, as ReceiveFrom; the transport's own messages stay here.
    virtual int Receive(UdpSocket& socket, Address& from, void* buffer, size_t capacity, int timeoutMs) = 0;
};

class UdpSocket {
public:
    UdpSocket() = default;
    ~UdpSocket();
    UdpSocket(const UdpSocket&) = delete;
    UdpSocket& operator=(const UdpSocket&) = delete;

    // Binds 0.0.0.0:port (0 = any free port), broadcast allowed. False if the port is taken.
    bool Open(uint16_t port);
    void Close();
    bool IsOpen() const;
    uint16_t LocalPort() const { return m_port; }

    bool SendTo(const Address& to, const void* data, size_t size);
    // One datagram, waiting up to timeoutMs (0 = just poll). Returns its size, 0 when nothing came,
    // -1 on a socket error.
    int ReceiveFrom(Address& from, void* buffer, size_t capacity, int timeoutMs);

    // With a transport, SendTo and ReceiveFrom go through it (until Close). The plain datagram path is
    // SendRaw / ReceiveRaw either way.
    void SetTransport(std::shared_ptr<SocketTransport> transport) { m_transport = std::move(transport); }
    SocketTransport* Transport() const { return m_transport.get(); }
    bool SendRaw(const Address& to, const void* data, size_t size);
    int ReceiveRaw(Address& from, void* buffer, size_t capacity, int timeoutMs);

private:
    intptr_t m_socket = -1;
    uint16_t m_port = 0;
    bool m_bound = false;
    std::shared_ptr<SocketTransport> m_transport;
};

// Android: sockets opened from now on are bound to this network (android.net.Network's handle), 0 = the
// system's default. A phone on another phone's hotspot that has no internet keeps mobile data as its default
// network, and an unbound socket's packets to the hotspot's addresses would leave through mobile data. Read
// from BASARA_NET_HANDLE at the first socket when never set. Elsewhere it does nothing.
void SetPreferredNetwork(uint64_t handle);

struct LocalInterface {
    uint32_t ip = 0;         // host byte order
    uint32_t broadcast = 0;  // subnet-directed broadcast, 0 when the interface has none
};
// The active IPv4 interfaces (loopback excluded).
std::vector<LocalInterface> LocalInterfaces();

// This device's name for room lists (computer name, or the phone's model on Android when the app
// passed it in).
std::string DeviceName();
void SetDeviceName(std::string name);

// The letter at text[at], stepping `at` past it. False for a byte that starts none (`at` moves by one). A pair of
// 3-byte surrogates is one letter: Java hands emoji over that way.
bool NextLetter(const std::string& text, size_t& at, uint32_t& code);
// A name or a line another device sent, safe to show and to write into a line of a file: whole letters only, at most
// `most` bytes, without control characters, line breaks and the invisible ones that turn or hide text.
std::string CleanText(const std::string& text, size_t most);
// The longest player name kept from another device, in bytes.
inline constexpr size_t kMaxPlayerName = 48;

} // namespace Netplay
