#pragma once

#include "frame_input.h"

#include <cstdint>

namespace NetplaySession {
struct Config;
}

// The cross-device check without a network: a co-op session's every frame of input for every player, with the
// save it started from, played again in deterministic mode on any device (PC or phone). Two devices that run
// the same build of the game must end with the same guest memory; the replay writes a hash of every 1 MiB of
// MEM1 and MEM2 every 60 frames to replay-hashes.txt in the run's log folder (Send Log takes it along), and
// tools/replay_compare.py names the first frame and the memory that differ.
//
// Recording: BASARA_NETPLAY_RECORD=<file> on a device in a session (netplay_session.cpp calls BeginRecording
// and RecordFrame). Playing: BASARA_REPLAY=<file>, or BASARA_REPLAY=1 for the file the Android app bundles
// (the app passes its path in BASARA_REPLAY_BUNDLED); the game then boots straight into the replay.
namespace NetplayReplay {

void BeginRecording(const NetplaySession::Config& config);
void RecordFrame(uint32_t retrace, const FrameInput::Frame& frame, uint8_t players);

// A replay is asked for: fills `config` from the file (players, the host's settings) and points the NAND at a
// fresh copy of the save it carries. False without one (or when the file can't be read).
bool Prepare(NetplaySession::Config& config);
// The replay's FrameInput source (NetplaySession::Start installs it).
void FrameSource(uint32_t retrace, FrameInput::Frame& frame);

struct Status {
    bool active = false;
    uint32_t frame = 0;  // the frame being played
    uint32_t total = 0;  // the last frame the file has
    bool done = false;   // past the end: the hashes are complete
};
Status GetStatus();

} // namespace NetplayReplay
