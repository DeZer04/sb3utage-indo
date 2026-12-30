// audio_backend.cpp itself with a pretended AAudio and SDL, in real time: an output that is lost (headphones, Bluetooth), that
// takes its time to close and open, that refuses for a while, that falls silent without a word, and an app that leaves the
// screen or ends in the middle of it. What is looked at: how long the game thread is held up, and whether the sound comes back.
#include "audio_backend.h"
#include "det_clock.h"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <string>
#include <thread>

#include <SDL3/SDL.h>

namespace {
using Clock = std::chrono::steady_clock;
const Clock::time_point g_start = Clock::now();
void Sleep(int ms) { std::this_thread::sleep_for(std::chrono::milliseconds(ms)); }
std::atomic<int> g_openMs{0}, g_closeMs{0}, g_startMs{0}, g_openFails{0}, g_streams{0}, g_opened{0};
std::atomic<uint64_t> g_heard{0};  // frames pulled that were not silence
SDL_EventFilter g_watch = nullptr;
void* g_watchData = nullptr;
bool g_bad = false;
void Check(bool ok, const char* what) {
    std::printf("%s %s\n", ok ? "right" : "WRONG", what);
    g_bad |= !ok;
}
} // namespace

struct AAudioStreamBuilderStruct {
    AAudioStream_dataCallback data = nullptr;
    AAudioStream_errorCallback error = nullptr;
    void* user = nullptr;
    int rate = 48000;
    aaudio_performance_mode_t mode = AAUDIO_PERFORMANCE_MODE_NONE;
};
struct AAudioStreamStruct : AAudioStreamBuilderStruct {
    std::atomic<bool> run{false}, quiet{false};
    std::thread thread;
    void Play() {
        std::vector<int16_t> out(480);
        while (run.load()) {
            if (!quiet.load()) {
                data(this, user, out.data(), 240);
                if (std::any_of(out.begin(), out.end(), [](int16_t s) { return s != 0; })) g_heard += 240;
            }
            Sleep(5);
        }
    }
    void Stop() {
        run = false;
        if (thread.joinable()) thread.join();
    }
};
static std::atomic<AAudioStream*> g_now{nullptr};

extern "C" {
aaudio_result_t AAudio_createStreamBuilder(AAudioStreamBuilder** b) { *b = new AAudioStreamBuilderStruct; return AAUDIO_OK; }
void AAudioStreamBuilder_setDirection(AAudioStreamBuilder*, aaudio_direction_t) {}
void AAudioStreamBuilder_setPerformanceMode(AAudioStreamBuilder* b, aaudio_performance_mode_t m) { b->mode = m; }
void AAudioStreamBuilder_setSharingMode(AAudioStreamBuilder*, aaudio_sharing_mode_t) {}
void AAudioStreamBuilder_setFormat(AAudioStreamBuilder*, aaudio_format_t) {}
void AAudioStreamBuilder_setSampleRate(AAudioStreamBuilder* b, int32_t r) { b->rate = r; }
void AAudioStreamBuilder_setChannelCount(AAudioStreamBuilder*, int32_t) {}
void AAudioStreamBuilder_setUsage(AAudioStreamBuilder*, aaudio_usage_t) {}
void AAudioStreamBuilder_setBufferCapacityInFrames(AAudioStreamBuilder*, int32_t) {}
void AAudioStreamBuilder_setDataCallback(AAudioStreamBuilder* b, AAudioStream_dataCallback c, void* u) { b->data = c; b->user = u; }
void AAudioStreamBuilder_setErrorCallback(AAudioStreamBuilder* b, AAudioStream_errorCallback c, void*) { b->error = c; }
aaudio_result_t AAudioStreamBuilder_delete(AAudioStreamBuilder* b) { delete b; return AAUDIO_OK; }
aaudio_result_t AAudioStreamBuilder_openStream(AAudioStreamBuilder* b, AAudioStream** s) {
    Sleep(g_openMs);
    if (g_openFails > 0) {
        --g_openFails;
        return AAUDIO_ERROR_UNAVAILABLE;
    }
    auto* stream = new AAudioStreamStruct;
    static_cast<AAudioStreamBuilderStruct&>(*stream) = *b;
    ++g_streams;
    ++g_opened;
    *s = stream;
    return AAUDIO_OK;
}
aaudio_result_t AAudioStream_requestStart(AAudioStream* s) {
    Sleep(g_startMs);
    if (!s->run.exchange(true)) s->thread = std::thread([s] { s->Play(); });
    g_now = s;
    return AAUDIO_OK;
}
aaudio_result_t AAudioStream_requestPause(AAudioStream* s) { s->Stop(); return AAUDIO_OK; }
aaudio_result_t AAudioStream_requestStop(AAudioStream* s) { s->Stop(); return AAUDIO_OK; }
aaudio_result_t AAudioStream_close(AAudioStream* s) {
    Sleep(g_closeMs);
    s->Stop();
    if (g_now == s) g_now = nullptr;
    --g_streams;
    delete s;
    return AAUDIO_OK;
}
int32_t AAudioStream_getChannelCount(AAudioStream*) { return 2; }
aaudio_format_t AAudioStream_getFormat(AAudioStream*) { return AAUDIO_FORMAT_PCM_I16; }
int32_t AAudioStream_getSampleRate(AAudioStream* s) { return s->rate; }
aaudio_performance_mode_t AAudioStream_getPerformanceMode(AAudioStream* s) { return s->mode; }
aaudio_sharing_mode_t AAudioStream_getSharingMode(AAudioStream*) { return AAUDIO_SHARING_MODE_SHARED; }
int32_t AAudioStream_getFramesPerBurst(AAudioStream*) { return 192; }
int32_t AAudioStream_getBufferSizeInFrames(AAudioStream*) { return 384; }
int32_t AAudioStream_getBufferCapacityInFrames(AAudioStream*) { return 4096; }
aaudio_result_t AAudioStream_setBufferSizeInFrames(AAudioStream*, int32_t n) { return n; }
int32_t AAudioStream_getXRunCount(AAudioStream*) { return 0; }
int64_t AAudioStream_getFramesWritten(AAudioStream*) { return 0; }
aaudio_result_t AAudioStream_getTimestamp(AAudioStream*, clockid_t, int64_t*, int64_t*) { return AAUDIO_ERROR_INVALID_STATE; }
const char* AAudio_convertResultToText(aaudio_result_t) { return "pretended"; }

Uint64 SDL_GetTicksNS() { return static_cast<Uint64>(std::chrono::nanoseconds(Clock::now() - g_start).count()) + 20'000'000'000ull; }
Uint64 SDL_GetTicks() { return SDL_GetTicksNS() / 1000000; }
void SDL_Delay(Uint32 ms) { Sleep(static_cast<int>(ms)); }
bool SDL_AddEventWatch(SDL_EventFilter f, void* u) { g_watch = f; g_watchData = u; return true; }
bool SDL_InitSubSystem(SDL_InitFlags) { return true; }
void SDL_QuitSubSystem(SDL_InitFlags) {}
const char* SDL_GetError() { return ""; }
SDL_AudioStream* SDL_OpenAudioDeviceStream(SDL_AudioDeviceID, const SDL_AudioSpec*, SDL_AudioStreamCallback, void*) { return nullptr; }
bool SDL_ResumeAudioStreamDevice(SDL_AudioStream*) { return true; }
bool SDL_SetAudioStreamGain(SDL_AudioStream*, float) { return true; }
void SDL_DestroyAudioStream(SDL_AudioStream*) {}
int SDL_GetAudioStreamQueued(SDL_AudioStream*) { return 0; }
bool SDL_PutAudioStreamData(SDL_AudioStream*, const void*, int) { return true; }
void aurora_recorder_audio(const int16_t*, uint32_t, uint32_t) {}
}
namespace DetClock::detail { bool g_enabled = false; }
void TestLog(const char* format, ...) {
    va_list args;
    va_start(args, format);
    std::vprintf(format, args);
    va_end(args);
}

namespace {
AudioBackend& B() { return AudioBackend::Instance(); }
// The game thread: 3 ms of a tone every 3 ms, for `ms`. The longest push in ms.
double Game(int ms) {
    static double s_phase = 0.0;
    double longest = 0.0;
    const auto start = Clock::now();
    auto next = start;
    std::vector<int16_t> block(192);
    while (Clock::now() - start < std::chrono::milliseconds(ms)) {
        for (int i = 0; i < 96; ++i) {
            block[i * 2] = block[i * 2 + 1] = static_cast<int16_t>(9000.0 * std::sin(s_phase));
            s_phase += 0.08;
        }
        const auto before = Clock::now();
        B().PushSamplesLE16(block.data(), block.size());
        longest = std::max(longest, std::chrono::duration<double, std::milli>(Clock::now() - before).count());
        next += std::chrono::milliseconds(3);
        std::this_thread::sleep_until(next);
    }
    return longest;
}
void Lose() {
    AAudioStream* s = g_now;
    if (s == nullptr) {
        std::printf("WRONG no output to lose\n");
        std::exit(1);
    }
    s->quiet = true;
    s->error(s, s->user, AAUDIO_ERROR_DISCONNECTED);
}
bool Heard(int ms) {
    const uint64_t before = g_heard;
    Game(ms);
    return g_heard - before > static_cast<uint64_t>(ms) * 48 / 2;
}
void Screen(bool there) {
    SDL_Event event{};
    event.type = there ? SDL_EVENT_WILL_ENTER_FOREGROUND : SDL_EVENT_DID_ENTER_BACKGROUND;
    g_watch(g_watchData, &event);
}
void Slow(int openMs, int closeMs, int startMs) { g_openMs = openMs; g_closeMs = closeMs; g_startMs = startMs; }
} // namespace

int main(int argc, char** argv) {
    std::setvbuf(stdout, nullptr, _IOLBF, 0);
    const bool old = argc > 1 && std::strcmp(argv[1], "old") == 0;
    B().Init(32000, 2);
    Check(Heard(600), "the sound plays");
    Slow(300, 100, 80);
    Lose();
    const double held = Game(1200);
    std::printf("the game thread waited %.1f ms at most\n", held);
    if (old) {
        Check(held > 300.0, "the old way: held up for the whole reconnecting");
        B().Shutdown();
        std::printf(g_bad ? "audio reconnect: WRONG\n" : "audio reconnect, the old way: as expected\n");
        return g_bad;
    }
    Check(held < 20.0, "closing 100 ms, opening 300, starting 80: the game thread isn't held up");
    Check(Heard(600) && g_streams == 1, "the sound is back, one stream open");

    Slow(20, 5, 5);
    g_openFails = 12;  // two whole tries: six opens each
    Lose();
    const double refused = Game(3600);  // tried at once, half a second and a second after
    std::printf("the game thread waited %.1f ms at most\n", refused);
    Check(refused < 20.0 && g_openFails == 0, "refused for a while: tried again, further apart");
    Check(B().TakeStats().minQueuedMs < 1100.0f, "what waits stays under a second");
    Check(Heard(600), "the sound is back");

    if (g_now == nullptr) return 1;
    g_now.load()->quiet = true;  // silent, no error
    Game(2600);
    Check(Heard(600) && g_streams == 1, "an output that falls silent without a word: reopened");

    Slow(200, 50, 20);
    Lose();
    Game(60);
    Screen(false);  // in the middle of it
    Sleep(600);
    const uint64_t before = g_heard;
    Sleep(200);
    Check(g_heard == before, "in the background: silent");
    Screen(true);
    Game(1200);
    Check(Heard(600) && g_streams == 1, "back on the screen: the sound too");
    Screen(false);
    Sleep(50);
    Screen(true);
    Check(Heard(600), "a short time away without a loss: as before");

    Lose();
    Game(60);
    const auto asked = Clock::now();
    B().Init(48000, 2);  // another rate in the middle of it
    std::printf("opened anew at 48000 Hz after %.0f ms\n", std::chrono::duration<double, std::milli>(Clock::now() - asked).count());
    Check(g_streams == 1, "opened anew in the middle of it: one stream");
    Lose();
    Game(60);
    B().Shutdown();
    Check(g_streams == 0, "ended in the middle of it: none left open");
    Sleep(400);
    Check(g_streams == 0, "and none comes later");
    std::printf(g_bad ? "audio reconnect: WRONG\n" : "audio reconnect: all as expected\n");
    return g_bad;
}
