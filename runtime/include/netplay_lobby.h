#pragma once

#include "netplay_compat.h"

#include <cstdint>
#include <map>
#include <string>
#include <vector>

// Network play, the lobby: rooms before a session starts. A host opens a room on UDP port 52130;
// other devices find it by broadcasting on every local network and by asking Tailscale devices
// directly, since Tailscale carries no broadcasts: the PC's `tailscale status` peers and the known
// devices (KnownDevices). Hosts also announce their room to those devices, and phones listen on
// the room port while looking, so a phone finds a room without knowing its host. Every room answer
// and search passes on the Tailscale devices the sender knows, so all devices on a tailnet that
// run the game learn each other through any one they meet. Starting the room hands every member
// the host's save, waits until all of them have stored it, and tells everyone to restart into the
// session together (netplay_start.h).
namespace NetplayLobby {

enum class Phase {
    Off,
    Hosting,     // a room is open
    Browsing,    // looking for rooms
    Joining,     // asked a host to join
    InRoom,      // a member of someone's room
    Starting,    // host: handing out the save and waiting for everyone; member: receiving it
    Restarting,  // everyone is ready: restart now
    Failed,
};

struct Member {
    uint8_t slot = 0;
    std::string name;
    uint32_t rttMs = 0;  // host: the round trip to it (0 for the host itself)
};

struct Room {
    uint64_t id = 0;
    std::string name;
    std::string host;
    uint8_t maxPlayers = 0;
    uint8_t players = 0;
    std::string address;  // ip:port
    bool tailscale = false;
    bool full = false;
    // What the host runs that this device does not (NetplayCompat): such a room can't be joined.
    NetplayCompat::Difference difference;
};

struct Snapshot {
    Phase phase = Phase::Off;
    std::string message;  // what went wrong, or what is happening
    std::string roomName;
    uint8_t maxPlayers = 0;
    uint8_t localSlot = 0;
    std::vector<Member> members;  // slot order
    std::vector<Room> rooms;      // while browsing, newest first
    // A member refused for running something else: ours is this device's value, theirs the host's.
    NetplayCompat::Difference mismatch;
    // Host: the last device refused that way (ours the host's value, theirs the device's).
    std::string refusedName;
    NetplayCompat::Difference refused;
    uint32_t browsingMs = 0;  // how long this device has been looking for rooms
    // Relay mode (HostRelay / JoinRelay): the room is on the relay server.
    bool relay = false;
    bool isPublic = false;     // host: the relay shows the room to players looking for one
    std::string code;          // the room's code (host: once the relay made the room; member: as typed)
    uint32_t relayRttMs = 0;   // this device <-> the relay
    // Why the relay said no, for a clear message: "no_room", "full", "mismatch" (relayDetail: the room's
    // version code), "rate_limit", "old_version" (relayDetail: the lowest the relay takes), "server_full",
    // "bad_request", "removed" (the host removed this player), or "unreachable" (no answer at all). Empty otherwise.
    std::string relayError;
    uint32_t relayDetail = 0;
};
Snapshot Get();

// Opens a room for `maxPlayers` (2-4). `saveFile` is the save slot (0-2) the host picked.
void Host(uint8_t maxPlayers, int saveFile);
void Browse();
void Join(uint64_t roomId);
// Relay mode (net_relay.h): a room on the relay server at `server` ("host:port", the relay's port when none),
// found by its code instead of on the local network. HostRelay makes the room and gets the code (Snapshot::code);
// JoinRelay joins the room with that code. From there the room runs as on a LAN, through the relay.
// isPublic: the relay also lists the room for players looking for one, until it is full or the game starts.
void HostRelay(const std::string& server, uint8_t maxPlayers, bool isPublic = false);
// Host of a relay room: public or private from now on.
void SetRoomPublic(bool isPublic);
void JoinRelay(const std::string& server, const std::string& code);
// Host: start the session with everyone in the room.
void Start();
// Host: this player leaves the room (through the relay they can't come back to it).
void Kick(uint8_t slot);
// Leave the room, close it, or stop looking.
void Stop();
// This device can't restart into the session (TakePlan): the room is over, `message` says why.
void Fail(const std::string& message);
// Host: the input delay the next Start gives the session (1-30 frames); 0 picks it from the round
// trips measured in the room, as before (a developer's test entry sets it).
void SetInputDelay(uint32_t frames);

// What a restart into the session needs; filled once the phase reaches Restarting.
struct Plan {
    uint64_t sessionId = 0;
    uint8_t localSlot = 0;
    uint8_t players = 0;
    uint32_t inputDelay = 3;
    std::string host;  // clients: the host's ip:port as this device reached it
    int saveFile = 0;
    // The host's settings that change what the game computes, the same on every device
    // (NetplaySession::Config).
    int frameskip = 0;
    bool cutscene60 = true;
    uint8_t cameraPercent = 100;
    bool hideTalk = false;
    bool ownOugi = false;  // the host's Switch Skills with the Original Generals (utage_own_ougi.inc)
    uint8_t knows = 0;  // what every player's app knows beyond 1.0.9 (NetplayCompat::Knows)
    std::vector<std::string> names;
    std::map<std::string, std::vector<uint8_t>> nandFiles;  // NAND path -> bytes
    // Relay mode: the relay and this device's membership there, kept over the restart (session.txt).
    std::string relay;
    uint64_t relayToken = 0;
    uint8_t relaySlot = 0;
    std::string relayCode;
};
bool TakePlan(Plan& out);

// Devices asked for rooms directly: Netplay/hosts.txt, one Tailscale name (MagicDNS) or address
// per line. Filled by playing together, by other devices passing on the ones they know, and by hand.
std::vector<std::string> KnownDevices();
// False when it is already known or isn't a name or address.
bool AddKnownDevice(const std::string& nameOrAddress);
void RemoveKnownDevice(const std::string& nameOrAddress);
// This device's addresses, Tailscale first: what another player types in to find it.
std::vector<std::string> OwnAddresses();

} // namespace NetplayLobby
