#pragma once

#include <cstddef>
#include <cstdint>
#include <vector>

// Time stretching for the host output (WSOLA, stereo int16): the device pulls audio at its own rate,
// the game pushes it at the rate it runs. When the game runs slower than real time the output tempo
// follows it down instead of running dry between blocks (the crackle on slow phones); when it catches
// up in a burst the tempo rises instead of dropping blocks. At full speed the tempo is exactly 1 and
// the samples pass through untouched. Not thread-safe: the caller locks.
class AudioStretcher {
public:
    void Reset(uint32_t sampleRate);
    // Co-op: the game's sound comes at the session's speed (the slower phone's), a few percent under real time for
    // minutes, with waits for the other phone in between. A deeper cushion then, and the tempo follows small differences.
    void SetLockstep(bool on) { m_lockstep = on; }
    void Push(const int16_t* frames, size_t frameCount);
    // Writes exactly frameCount stereo frames (silence while there is too little input).
    void Pull(int16_t* out, size_t frameCount);

    struct Stats {
        uint32_t gaps = 0;   // segments played as silence because input ran out
        uint32_t skips = 0;  // jumps forward over a backlog too long to catch up on
        float minBacklogMs = -1.0f;
        float minTempo = 0.0f;
        float maxTempo = 0.0f;
        float playedMs = 0.0f;
    };
    Stats TakeStats();
    // What a push waits before it is heard from the stretcher: the backlog past the analysis position
    // plus the output made but not yet pulled, in ms at the game's rate.
    float BufferedMs() const;

private:
    bool MakeSegment();
    void SilentSegment();
    void Compact();
    float Mono(int64_t frame) const;
    int64_t FindSplice(int64_t lo, int64_t hi) const;

    uint32_t m_rate = 0;
    int64_t m_hop = 0;      // output frames per segment
    int64_t m_overlap = 0;  // crossfade frames
    int64_t m_search = 0;   // splice search radius, frames
    int64_t m_need = 0;     // input past the analysis position needed for one segment
    int64_t m_target = 0;   // backlog (beyond m_need) held at tempo 1
    int64_t m_maxBacklog = 0;

    std::vector<int16_t> m_in;  // interleaved stereo, frame 0 = oldest kept
    double m_nominal = 0.0;     // analysis position
    int64_t m_cont = 0;         // natural continuation of the last segment
    bool m_playing = false;
    bool m_lockstep = false;
    float m_tempo = 1.0f;
    float m_inputRate = 1.0f;  // input frames per output frame, over the last two seconds
    std::vector<int64_t> m_rateHops;  // input frames of each of the last segments (two seconds' worth)
    size_t m_rateAt = 0;
    int64_t m_rateSum = 0;
    float m_avgBacklog = 0.0f;   // input frames past the analysis position, averaged over the bursts
    int64_t m_pushedFrames = 0;  // since the last segment
    bool m_draining = false;     // a backlog left over from a load being played off at tempo > 1
    float m_burstPeak = 0.0f;    // largest input between two segments lately, frames
    float m_burstFast = 0.0f;    // the same, held about a second (a phone whose lumps are hitches)
    float m_lumpRate = 0.0f;     // lumps over two segments, with a 4 s memory
    float m_pullPeak = 0.0f;     // largest output request lately (device burst), frames

    std::vector<int16_t> m_out;
    size_t m_outPos = 0;

    Stats m_stats;
    bool m_statsFresh = true;
};

// Sample rate conversion for the host output (stereo int16, windowed sinc, 32 taps): the game mixes at
// 32 kHz, and only the device's own rate (48 kHz on the phones so far) gets AAudio's low-latency path.
// Adds half the filter (16 input frames, 0.5 ms). Not thread-safe: the caller locks.
class AudioRateConverter {
public:
    void Reset(uint32_t inRate, uint32_t outRate);
    // Input frames Push must add before Convert can write frameCount output frames.
    size_t InputNeeded(size_t frameCount) const;
    void Push(const int16_t* frames, size_t frameCount);
    // Writes frameCount frames; silence for any it has no input for.
    void Convert(int16_t* out, size_t frameCount);

private:
    static constexpr int kHalfTaps = 16;
    static constexpr int kPhases = 128;
    std::vector<float> m_table;  // kPhases + 1 rows of 2 * kHalfTaps taps, each row summing to 1
    std::vector<float> m_in;     // interleaved stereo, frame 0 = oldest kept
    double m_pos = 0.0;          // input position of the next output frame
    double m_step = 1.0;         // input frames per output frame
};
