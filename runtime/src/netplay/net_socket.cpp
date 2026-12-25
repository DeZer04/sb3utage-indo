#include "netplay/net_socket.h"

#include "runtime_log.h"

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <atomic>
#include <chrono>
#include <mutex>
#include <thread>

#ifdef _WIN32
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <winsock2.h>
#include <ws2tcpip.h>
#include <iphlpapi.h>
#else
#include <arpa/inet.h>
#include <cerrno>
#include <fcntl.h>
#include <ifaddrs.h>
#include <net/if.h>
#include <netdb.h>
#include <netinet/in.h>
#include <poll.h>
#include <sys/socket.h>
#include <unistd.h>
#endif
#if defined(__ANDROID__)
#include <android/multinetwork.h>
#endif

namespace Netplay {
namespace {

#ifdef _WIN32
using NativeSocket = SOCKET;
constexpr NativeSocket kInvalid = INVALID_SOCKET;
void CloseNative(NativeSocket s) { closesocket(s); }

bool EnsureWinsock() {
    static const bool ok = [] {
        WSADATA data{};
        return WSAStartup(MAKEWORD(2, 2), &data) == 0;
    }();
    return ok;
}
#else
using NativeSocket = int;
constexpr NativeSocket kInvalid = -1;
void CloseNative(NativeSocket s) { ::close(s); }
bool EnsureWinsock() { return true; }
#endif

NativeSocket Native(intptr_t value) { return static_cast<NativeSocket>(value); }

sockaddr_in ToSockaddr(const Address& address) {
    sockaddr_in out{};
    out.sin_family = AF_INET;
    out.sin_addr.s_addr = htonl(address.ip);
    out.sin_port = htons(address.port);
    return out;
}

std::mutex g_nameMutex;
std::string g_deviceName;

constexpr uint64_t kNetworkUnset = ~0ull;
std::atomic<uint64_t> g_network{kNetworkUnset};

// SetPreferredNetwork's handle, else BASARA_NET_HANDLE (the app sets it before the game starts), else 0.
uint64_t PreferredNetwork() {
    uint64_t handle = g_network.load(std::memory_order_relaxed);
    if (handle == kNetworkUnset) {
        const char* value = std::getenv("BASARA_NET_HANDLE");
        handle = value != nullptr ? std::strtoull(value, nullptr, 10) : 0;
        g_network.store(handle, std::memory_order_relaxed);
    }
    return handle;
}

// Marks the socket's packets as voice does (DSCP 46, expedited forwarding): Wi-Fi sends such packets ahead of
// downloads and videos on the same phone, and a router that reads the mark does so on its side. Only a wish, so a
// refusal is no error. BASARA_NET_DSCP=0 leaves the mark out. (Windows ignores it without a system policy.)
void MarkAsVoice(NativeSocket s) {
    const char* value = std::getenv("BASARA_NET_DSCP");
    const int dscp = value != nullptr && *value != '\0' ? static_cast<int>(std::strtol(value, nullptr, 10)) & 63 : 46;
    if (dscp == 0) {
        return;
    }
    const int tos = dscp << 2;
    const bool ok = setsockopt(s, IPPROTO_IP, IP_TOS, reinterpret_cast<const char*>(&tos), sizeof(tos)) == 0;
    static std::atomic<bool> s_logged{false};
    if (!s_logged.exchange(true)) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: packets marked for Wi-Fi priority (DSCP %d)%s\n", dscp, ok ? "" : ": refused");
    }
}

} // namespace

void SetPreferredNetwork(uint64_t handle) {
    g_network.store(handle, std::memory_order_relaxed);
}

std::string IpToString(uint32_t ip) {
    char text[16];
    std::snprintf(text, sizeof(text), "%u.%u.%u.%u", (ip >> 24) & 0xFF, (ip >> 16) & 0xFF, (ip >> 8) & 0xFF, ip & 0xFF);
    return text;
}

std::string ToString(const Address& address) {
    return IpToString(address.ip) + ":" + std::to_string(address.port);
}

bool ParseAddress(std::string_view text, uint16_t defaultPort, Address& out) {
    uint32_t parts[4] = {};
    size_t index = 0;
    size_t pos = 0;
    for (; index < 4; ++index) {
        if (pos >= text.size() || text[pos] < '0' || text[pos] > '9') {
            return false;
        }
        uint32_t value = 0;
        while (pos < text.size() && text[pos] >= '0' && text[pos] <= '9') {
            value = value * 10 + static_cast<uint32_t>(text[pos++] - '0');
            if (value > 255) {
                return false;
            }
        }
        parts[index] = value;
        if (index < 3) {
            if (pos >= text.size() || text[pos] != '.') {
                return false;
            }
            ++pos;
        }
    }
    uint32_t port = defaultPort;
    if (pos < text.size()) {
        if (text[pos] != ':') {
            return false;
        }
        ++pos;
        port = 0;
        if (pos >= text.size()) {
            return false;
        }
        for (; pos < text.size(); ++pos) {
            if (text[pos] < '0' || text[pos] > '9') {
                return false;
            }
            port = port * 10 + static_cast<uint32_t>(text[pos] - '0');
            if (port > 65535) {
                return false;
            }
        }
    }
    out.ip = (parts[0] << 24) | (parts[1] << 16) | (parts[2] << 8) | parts[3];
    out.port = static_cast<uint16_t>(port);
    return out.ip != 0 && out.port != 0;
}

bool ResolveAddress(const std::string& text, uint16_t defaultPort, Address& out) {
    if (ParseAddress(text, defaultPort, out)) {
        return true;
    }
    if (!EnsureWinsock()) {
        return false;
    }
    std::string host = text;
    uint16_t port = defaultPort;
    if (const size_t colon = text.rfind(':'); colon != std::string::npos) {
        host = text.substr(0, colon);
        port = static_cast<uint16_t>(std::strtoul(text.c_str() + colon + 1, nullptr, 10));
    }
    addrinfo hints{};
    hints.ai_family = AF_INET;
    hints.ai_socktype = SOCK_DGRAM;
    addrinfo* result = nullptr;
    if (getaddrinfo(host.c_str(), nullptr, &hints, &result) != 0 || result == nullptr) {
        return false;
    }
    const auto* in = reinterpret_cast<const sockaddr_in*>(result->ai_addr);
    out.ip = ntohl(in->sin_addr.s_addr);
    out.port = port;
    freeaddrinfo(result);
    return out.Valid();
}

bool IsTailscaleIp(uint32_t ip) {
    return (ip & 0xFFC00000u) == 0x64400000u;  // 100.64.0.0/10
}

UdpSocket::~UdpSocket() {
    Close();
}

bool UdpSocket::Open(uint16_t port) {
    Close();
    if (!EnsureWinsock()) {
        return false;
    }
    const NativeSocket s = ::socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (s == kInvalid) {
        return false;
    }
    const int one = 1;
    setsockopt(s, SOL_SOCKET, SO_BROADCAST, reinterpret_cast<const char*>(&one), sizeof(one));
    MarkAsVoice(s);
#if defined(__ANDROID__)
    // The Wi-Fi the app picked when it isn't the phone's default network (a hotspot without internet).
    if (const uint64_t network = PreferredNetwork(); network != 0) {
        const int bound = android_setsocknetwork(static_cast<net_handle_t>(network), s);
        static std::atomic<int> logged{0};
        if (logged.fetch_add(1, std::memory_order_relaxed) < 4) {
            RT_LOGF(RT_TAG_NET, "udp: socket bound to network %llu (%s)\n", static_cast<unsigned long long>(network),
                    bound == 0 ? "ok" : std::strerror(errno));
        }
    }
#endif
#ifdef _WIN32
    // A datagram to a port nobody listens on would otherwise fail the next recvfrom with
    // WSAECONNRESET; a peer that quit is not an error for us.
    BOOL reportReset = FALSE;
    DWORD bytes = 0;
    WSAIoctl(s, _WSAIOW(IOC_VENDOR, 12), &reportReset, sizeof(reportReset), nullptr, 0, &bytes, nullptr, nullptr);
    u_long nonBlocking = 1;
    ioctlsocket(s, FIONBIO, &nonBlocking);
#else
    fcntl(s, F_SETFL, fcntl(s, F_GETFL, 0) | O_NONBLOCK);
#endif
#ifdef _WIN32
    // Any port: leave the socket unbound and let the first send pick one. An explicit bind makes
    // Windows Firewall ask about letting the game accept connections, which only a host needs.
    if (port == 0) {
        m_socket = static_cast<intptr_t>(s);
        m_port = 0;
        m_bound = false;
        return true;
    }
#endif
    sockaddr_in local{};
    local.sin_family = AF_INET;
    local.sin_addr.s_addr = htonl(INADDR_ANY);
    local.sin_port = htons(port);
    if (::bind(s, reinterpret_cast<const sockaddr*>(&local), sizeof(local)) != 0) {
        CloseNative(s);
        return false;
    }
    sockaddr_in bound{};
    socklen_t length = sizeof(bound);
    getsockname(s, reinterpret_cast<sockaddr*>(&bound), &length);
    m_socket = static_cast<intptr_t>(s);
    m_port = ntohs(bound.sin_port);
    m_bound = true;
    return true;
}

void UdpSocket::Close() {
    m_transport.reset();
    if (m_socket != -1) {
        CloseNative(Native(m_socket));
        m_socket = -1;
        m_port = 0;
        m_bound = false;
    }
}

bool UdpSocket::IsOpen() const {
    return m_socket != -1;
}

bool UdpSocket::SendTo(const Address& to, const void* data, size_t size) {
    if (m_transport) {
        return m_transport->Send(*this, to, data, size);
    }
    return SendRaw(to, data, size);
}

int UdpSocket::ReceiveFrom(Address& from, void* buffer, size_t capacity, int timeoutMs) {
    if (m_transport) {
        return m_transport->Receive(*this, from, buffer, capacity, timeoutMs);
    }
    return ReceiveRaw(from, buffer, capacity, timeoutMs);
}

bool UdpSocket::SendRaw(const Address& to, const void* data, size_t size) {
    if (!IsOpen() || !to.Valid()) {
        return false;
    }
    const sockaddr_in target = ToSockaddr(to);
    const auto sent = ::sendto(Native(m_socket), static_cast<const char*>(data), static_cast<int>(size), 0,
                               reinterpret_cast<const sockaddr*>(&target), sizeof(target));
    if (sent < 0) {
        // Rare and silent otherwise: the first few failures say why.
        static std::atomic<int> logged{0};
        if (logged.fetch_add(1, std::memory_order_relaxed) < 8) {
#ifdef _WIN32
            const int error = WSAGetLastError();
#else
            const int error = errno;
#endif
            RT_LOGF(RT_TAG_NET, "udp: send to %s failed (error %d)\n", ToString(to).c_str(), error);
        }
    }
    if (!m_bound && sent >= 0) {
        // The first send bound the socket to a port of the system's choosing.
        sockaddr_in bound{};
        socklen_t length = sizeof(bound);
        getsockname(Native(m_socket), reinterpret_cast<sockaddr*>(&bound), &length);
        m_port = ntohs(bound.sin_port);
        m_bound = true;
    }
    return sent == static_cast<decltype(sent)>(size);
}

int UdpSocket::ReceiveRaw(Address& from, void* buffer, size_t capacity, int timeoutMs) {
    if (!IsOpen()) {
        return -1;
    }
    if (!m_bound) {
        // Nothing can arrive before the first send gives the socket a port.
        if (timeoutMs > 0) {
            std::this_thread::sleep_for(std::chrono::milliseconds(timeoutMs));
        }
        return 0;
    }
    if (timeoutMs > 0) {
#ifdef _WIN32
        WSAPOLLFD pfd{};
        pfd.fd = Native(m_socket);
        pfd.events = POLLRDNORM;
        if (WSAPoll(&pfd, 1, timeoutMs) <= 0) {
            return 0;
        }
#else
        pollfd pfd{};
        pfd.fd = Native(m_socket);
        pfd.events = POLLIN;
        if (::poll(&pfd, 1, timeoutMs) <= 0) {
            return 0;
        }
#endif
    }
    sockaddr_in source{};
    socklen_t length = sizeof(source);
    const auto received = ::recvfrom(Native(m_socket), static_cast<char*>(buffer), static_cast<int>(capacity), 0,
                                     reinterpret_cast<sockaddr*>(&source), &length);
    if (received < 0) {
#ifdef _WIN32
        const int error = WSAGetLastError();
        return error == WSAEWOULDBLOCK || error == WSAECONNRESET || error == WSAEMSGSIZE ? 0 : -1;
#else
        return errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR ? 0 : -1;
#endif
    }
    from.ip = ntohl(source.sin_addr.s_addr);
    from.port = ntohs(source.sin_port);
    return static_cast<int>(received);
}

std::vector<LocalInterface> LocalInterfaces() {
    std::vector<LocalInterface> result;
#ifdef _WIN32
    if (!EnsureWinsock()) {
        return result;
    }
    ULONG size = 16 * 1024;
    std::vector<unsigned char> storage;
    for (int attempt = 0; attempt < 3; ++attempt) {
        storage.resize(size);
        auto* adapters = reinterpret_cast<IP_ADAPTER_ADDRESSES*>(storage.data());
        const ULONG status = GetAdaptersAddresses(
            AF_INET, GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER, nullptr, adapters,
            &size);
        if (status == ERROR_BUFFER_OVERFLOW) {
            continue;
        }
        if (status != NO_ERROR) {
            return result;
        }
        for (auto* adapter = adapters; adapter != nullptr; adapter = adapter->Next) {
            if (adapter->OperStatus != IfOperStatusUp || adapter->IfType == IF_TYPE_SOFTWARE_LOOPBACK) {
                continue;
            }
            for (auto* unicast = adapter->FirstUnicastAddress; unicast != nullptr; unicast = unicast->Next) {
                const auto* in = reinterpret_cast<const sockaddr_in*>(unicast->Address.lpSockaddr);
                if (in == nullptr || in->sin_family != AF_INET) {
                    continue;
                }
                LocalInterface entry;
                entry.ip = ntohl(in->sin_addr.s_addr);
                const uint8_t prefix = unicast->OnLinkPrefixLength;
                if (prefix > 0 && prefix < 31 && !IsTailscaleIp(entry.ip)) {
                    const uint32_t mask = 0xFFFFFFFFu << (32 - prefix);
                    entry.broadcast = (entry.ip & mask) | ~mask;
                }
                result.push_back(entry);
            }
        }
        break;
    }
#else
    ifaddrs* list = nullptr;
    if (getifaddrs(&list) != 0) {
        return result;
    }
    for (ifaddrs* item = list; item != nullptr; item = item->ifa_next) {
        if (item->ifa_addr == nullptr || item->ifa_addr->sa_family != AF_INET || (item->ifa_flags & IFF_UP) == 0 ||
            (item->ifa_flags & IFF_LOOPBACK) != 0) {
            continue;
        }
        LocalInterface entry;
        entry.ip = ntohl(reinterpret_cast<const sockaddr_in*>(item->ifa_addr)->sin_addr.s_addr);
        if ((item->ifa_flags & IFF_BROADCAST) != 0 && item->ifa_broadaddr != nullptr && !IsTailscaleIp(entry.ip)) {
            entry.broadcast = ntohl(reinterpret_cast<const sockaddr_in*>(item->ifa_broadaddr)->sin_addr.s_addr);
        }
        result.push_back(entry);
    }
    freeifaddrs(list);
#endif
    return result;
}

bool NextLetter(const std::string& text, size_t& at, uint32_t& code) {
    const auto unit = [&text](size_t i, uint32_t& value, size_t& used) {
        const auto byte = [&text](size_t k) { return static_cast<uint32_t>(static_cast<uint8_t>(text[k])); };
        const uint32_t first = byte(i);
        const size_t length = first < 0x80 ? 1 : first >= 0xC2 && first < 0xE0 ? 2 : (first & 0xF0u) == 0xE0 ? 3
                              : first >= 0xF0 && first < 0xF5 ? 4 : 0;
        if (length == 0 || i + length > text.size()) {
            return false;
        }
        value = length == 1 ? first : first & (0x7Fu >> length);
        for (size_t k = 1; k < length; ++k) {
            if ((byte(i + k) & 0xC0u) != 0x80u) {
                return false;
            }
            value = (value << 6) | (byte(i + k) & 0x3Fu);
        }
        used = length;
        return !(length == 3 && value < 0x800) && !(length == 4 && (value < 0x10000 || value > 0x10FFFF));
    };
    size_t used = 0;
    if (!unit(at, code, used)) {
        ++at;
        return false;
    }
    if (code >= 0xD800 && code < 0xE000) {
        uint32_t low = 0;
        size_t lowUsed = 0;
        if (code >= 0xDC00 || at + used >= text.size() || !unit(at + used, low, lowUsed) || low < 0xDC00 || low >= 0xE000) {
            at += used;
            return false;
        }
        code = 0x10000u + ((code - 0xD800u) << 10) + (low - 0xDC00u);
        used += lowUsed;
    }
    at += used;
    return true;
}

std::string CleanText(const std::string& text, size_t most) {
    std::string out;
    size_t at = 0;
    while (at < text.size()) {
        uint32_t c = 0;
        if (!NextLetter(text, at, c) || c < 0x20 || (c >= 0x7F && c < 0xA0) || c == 0x61C || (c >= 0x200B && c <= 0x200F) ||
            (c >= 0x2028 && c <= 0x202E) || (c >= 0x2060 && c <= 0x206F) || c == 0xFEFF || (c >= 0xFFF9 && c <= 0xFFFF) ||
            c >= 0xE0000) {
            continue;
        }
        if (out.empty() && c == ' ') {
            continue;
        }
        char letter[4];
        size_t n = 0;
        if (c < 0x80) {
            letter[n++] = static_cast<char>(c);
        } else if (c < 0x800) {
            letter[n++] = static_cast<char>(0xC0 | (c >> 6));
            letter[n++] = static_cast<char>(0x80 | (c & 0x3F));
        } else if (c < 0x10000) {
            letter[n++] = static_cast<char>(0xE0 | (c >> 12));
            letter[n++] = static_cast<char>(0x80 | ((c >> 6) & 0x3F));
            letter[n++] = static_cast<char>(0x80 | (c & 0x3F));
        } else {
            letter[n++] = static_cast<char>(0xF0 | (c >> 18));
            letter[n++] = static_cast<char>(0x80 | ((c >> 12) & 0x3F));
            letter[n++] = static_cast<char>(0x80 | ((c >> 6) & 0x3F));
            letter[n++] = static_cast<char>(0x80 | (c & 0x3F));
        }
        if (out.size() + n > most) {
            break;
        }
        out.append(letter, n);
    }
    while (!out.empty() && out.back() == ' ') {
        out.pop_back();
    }
    return out;
}

std::string DeviceName() {
    {
        std::lock_guard<std::mutex> lock(g_nameMutex);
        if (!g_deviceName.empty()) {
            return g_deviceName;
        }
    }
#ifdef _WIN32
    char name[MAX_COMPUTERNAME_LENGTH + 1] = {};
    DWORD length = sizeof(name);
    if (GetComputerNameA(name, &length) && length > 0) {
        return std::string(name, length);
    }
#else
    char name[256] = {};
    if (gethostname(name, sizeof(name) - 1) == 0 && name[0] != '\0' && std::strcmp(name, "localhost") != 0) {
        return name;
    }
#endif
    return "Player";
}

void SetDeviceName(std::string name) {
    std::lock_guard<std::mutex> lock(g_nameMutex);
    g_deviceName = CleanText(name, kMaxPlayerName);
}

} // namespace Netplay
