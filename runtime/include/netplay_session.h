#pragma once

#include <cstdint>
#include <string>

// Network play, the lockstep part. Every device runs the game in deterministic mode (det_clock.h)
// from power-on and the devices exchange nothing but controller input: each frame's input for every
// player is latched at that frame's VI retrace (frame_input.h), and a device waits there until the
// other players' input for the frame has arrived. Local input is sent `inputDelay` frames ahead, so
// on a LAN the wait is normally zero.
//
// Star topology: clients talk only to the host (player 1), which relays every player's input to
// everyone, so a phone that reaches the PC over Tailscale but not the other phones still plays.
// Packets carry the unacknowledged input history, so a lost datagram costs nothing but a resend.
// Each frame every device also fingerprints one 1/64th slice of guest memory; the host compares
// the slices and reports the first frame two devices disagree on.
namespace NetplaySession {

struct Config {
    uint64_t sessionId = 0;
    uint8_t localSlot = 0;     // player number - 1; slot 0 hosts
    uint8_t playerCount = 2;   // slots 0 .. playerCount-1 play; the other channels stay unplugged
    uint32_t inputDelay = 3;   // frames between sampling a controller and that input taking effect
    uint16_t port = 0;         // local UDP port; 0 = the default port (any free one for clients)
    std::string host;          // clients: the host's "ip[:port]" or name
    // After a restart from a room: drive player 1 from the title through the file select and the
    // player count (every device does the same, from the game's own state).
    bool autopilot = false;
    int saveFile = 0;
    // What the host chose for every device (the lobby's Plan, session.txt): the game's frameskip mode
    // (basara_frameskip.cpp: 0 off, 1 auto, 2 the 30 FPS Lock, 10-59 a limit) and Cutscene 60. Both
    // change what the game computes, so no device may follow its own settings in a session.
    int frameskip = 0;
    bool cutscene60 = true;
    // The host's Camera Distance in percent, kMaxCameraPercent at most.
    uint8_t cameraPercent = 100;
    bool ownOugi = false;   // the host's: the game's own generals switch their 固有奥義 (utage_own_ougi.inc)
    bool hideTalk = false;  // the host's Talk Box with 2 Players (utage_talk_box.h)
    uint8_t knows = 0;  // what every player's app knows beyond 1.0.9 (NetplayCompat::Knows)
    // Relay mode (net_relay.h): every datagram goes through the relay at `relay` ("host:port") as the room
    // member with `relayToken` (from the lobby, kept over the restart); `host` is not used then.
    std::string relay;
    uint64_t relayToken = 0;
    uint8_t relaySlot = 0;
    // A replay (netplay_replay.h): no network; every frame's input comes from this file.
    std::string replay;
};

// The values every device runs with in deterministic mode: the session's, or these defaults when
// det mode runs without a session (BASARA_DETERMINISTIC=1 tests).
int SessionFrameskip();
bool SessionCutscene60();
// A 2-player battle already fills most of a mid-range phone's 33 ms a frame, and a wider view draws more of it.
inline constexpr int kMaxCameraPercent = 150;
inline constexpr int kMaxSlots = 4;
float SessionCameraDistance();
bool SessionHideTalk();
bool SessionOwnOugi();
bool AllKnow(uint8_t bits);  // in a session whose players' apps all know this (NetplayCompat::Knows)
// This device's player slot in the running session (0 hosts), -1 without one.
int LocalSlot();

// BASARA_NETPLAY="id=<n>;slot=<n>;players=<n>;delay=<n>;port=<n>;host=<ip:port>[;fs=<mode>;c60=0|1;talk=0|1;knows=<bits>]
// [;relay=<ip:port>;token=<n>;rslot=<n>]" (testing), or debug.basara.net on Android. False when no session is
// configured.
bool LoadConfigFromEnvironment(Config& out);

// Turns deterministic mode on and makes the session the source of every frame's input. Must run
// before the guest starts.
bool Start(const Config& config);
bool Active();

struct Status {
    bool active = false;
    uint8_t localSlot = 0;
    uint8_t playerCount = 0;
    uint32_t frame = 0;
    int waitingForSlot = -1;   // slot whose input the game is waiting for, -1 when not waiting
    uint32_t waitedMs = 0;     // how long the current wait has lasted
    uint32_t desyncFrame = 0;  // first frame two devices disagreed on, 0 = none
    int lostSlot = -1;         // a player whose device stopped answering, -1 = none
    int leftSlot = -1;         // a player who left the session on purpose (SendBye), -1 = none
    int awaySlot = -1;         // another player whose app is not on the screen now (SetAway there), -1 = none
    uint32_t pingMs[4] = {};   // round trip to each slot (host <-> client)
    uint32_t inputDelay = 0;   // frames
    uint32_t endedMs = 0;      // how long ago a player was lost or left (0 while everyone plays)
    bool relay = false;        // through the room-code relay
    uint32_t relayRttMs = 0;   // this device <-> the relay
};
Status GetStatus();

// Leaving: tells the other devices (a few datagrams, at once), so they end the session at once instead
// of waiting out the lost-player timeout. The session itself goes on until the game restarts.
void SendBye();

// This device's app left the screen (true) or is back (false). Its game stops meanwhile, so the others wait for it:
// they are told why (Status::awaySlot). Any thread, also without a session.
void SetAway(bool away);

// Called on the game thread every ~50 ms while a frame waits for another player, so the host can
// keep its window alive and show what the game is waiting for.
using StallHandler = void (*)();
void SetStallHandler(StallHandler handler);

} // namespace NetplaySession
