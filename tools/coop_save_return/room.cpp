// Proof without the game: two players in a room, the real lobby, start and session files (runtime/src/netplay), when one of them can't
// write the session. Each player is a process with a folder of its own and does what the co-op window does (CoopWindow.poll).
//   room <empty folder> [relay ip:port]      over 127.0.0.1, or through the relay; exit code 1 when anything is wrong
#include <chrono>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <functional>
#include <sstream>
#include <string>
#include <sys/wait.h>
#include <thread>
#include <vector>
#include <unistd.h>
#include "coop_lan.h"
#include "cheats.h"
#include "det_clock.h"
#include "det_hash.h"
#include "frame_input.h"
#include "memory.h"
#include "netplay/game_menus.h"
#include "netplay_compat.h"
#include "netplay_files.h"
#include "netplay_lobby.h"
#include "netplay_replay.h"
#include "netplay_session.h"
#include "netplay_start.h"
#include "runtime_config.h"
#include "nand_path.h"
#include "utage_talk_box.h"
namespace fs = std::filesystem;
using namespace std::chrono_literals;
using Clock = std::chrono::steady_clock;

// ---- what the tested files need of the app and the game ----
fs::path g_root; std::string g_who; const auto g_begin = Clock::now(); FrameInput::Source g_source = nullptr;
double Now() { return std::chrono::duration<double>(Clock::now() - g_begin).count(); }
void TestLog(const char* f, ...) { if (std::getenv("VERBOSE") == nullptr) return; char s[600]; va_list a; va_start(a, f); std::vsnprintf(s, sizeof(s), f, a); va_end(a); std::fprintf(stderr, "    %6.2f %s: %s", Now(), g_who.c_str(), s); }
fs::path RuntimeConfigFile::ApplicationDataDirectory() { return g_root; }
extern "C" int android_setsocknetwork(uint64_t, int) { return 0; }
#include "room_stub.inc"

// ---- one player ----
std::string Field(const std::string& json, const std::string& name) {
    const size_t at = json.find("\"" + name + "\":\""); if (at == std::string::npos) return "";
    const size_t from = at + name.size() + 4; return json.substr(from, json.find('"', from) - from);
}
std::string Slurp(const fs::path& p) { std::ifstream in(p, std::ios::binary); std::stringstream s; s << in.rdbuf(); return s.str(); }
void Say(const std::string& what) { std::ofstream(g_root / "said.txt", std::ios::app) << what << "\n"; if (std::getenv("VERBOSE")) std::fprintf(stderr, "  %6.2f %s %s\n", Now(), g_who.c_str(), what.c_str()); }
void Restart(const std::vector<std::string>& with) {
    std::vector<char*> args{const_cast<char*>("room")}; for (const auto& a : with) args.push_back(const_cast<char*>(a.c_str())); args.push_back(nullptr);
    for (int fd = 3; fd < 256; ++fd) close(fd);  // (the app's process ends; here its number stays)
    execv("/proc/self/exe", args.data());
}
// The start after the restart: into the session, its frames as the game asks for them, until it is over or 3 s are played.
void Window(const std::string& relay, const fs::path& code, int again);
void Session(const std::string& relay, const fs::path& code, bool again) {
    NetplaySession::Config config; int saveFile = 0;
    if (!NetplayStart::TakePendingSession(config, saveFile)) { Say("no session"); return; }
    if (!NetplaySession::Start(config)) { Say("the session doesn't start"); return; }
    const auto begin = Clock::now(); std::thread game([] { for (uint32_t i = 0;; ++i) { FrameInput::Frame f; g_source(i, f); std::this_thread::sleep_for(16ms); } }); game.detach();
    for (;;) {
        std::this_thread::sleep_for(100ms); const auto s = NetplaySession::GetStatus(); const auto after = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now() - begin).count();
        if (s.endedMs != 0) { Say(std::string(s.leftSlot >= 0 ? "left" : "lost") + " after " + std::to_string((after + 500) / 1000) + " s"); break; }
        if (s.frame > 180) { Say("played"); std::this_thread::sleep_for(500ms); return; }
        if (after > 40000) { Say("still waiting after 40 s"); return; }
    }
    if (again) { NetplaySession::SendBye(); Restart({"window", g_root.string(), g_who, relay, code.string()}); }  // back in its own game: once more
}
// The window: a room made or joined, started when both are in; tapped "Try Again" after a failure (`again` times).
void Window(const std::string& relay, const fs::path& code, int again) {
    const bool host = g_who == "host", tries = again != 0; bool started = false;
    const auto open = [&] {
        started = false;
        if (host) { fs::remove(code); relay.empty() ? CoopLan::Host(3) : CoopLan::HostRelay(relay, 3); return; }
        for (int i = 0; i < 200 && !fs::exists(code); ++i) std::this_thread::sleep_for(100ms);
        relay.empty() ? CoopLan::JoinAddress("127.0.0.1") : CoopLan::JoinRelay(relay, Slurp(code));
    };
    open(); std::string last;
    for (const auto begin = Clock::now(); Clock::now() - begin < 60s; std::this_thread::sleep_for(300ms)) {
        const std::string json = CoopLan::StatusJson(), phase = Field(json, "phase"); const auto lobby = NetplayLobby::Get();
        if (phase != last) { last = phase; if (phase == "failed") Say("failed: " + lobby.message); }
        if (host && phase == "hosting" && !fs::exists(code) && (relay.empty() || !lobby.code.empty())) { std::ofstream(code.string() + "~") << lobby.code; fs::rename(code.string() + "~", code); }
        if (host && phase == "hosting" && !started && lobby.members.size() == 2) { started = true; CoopLan::Start(); }
        if (phase == "restarting" && CoopLan::TakeRestart()) { Say("restarts"); std::this_thread::sleep_for(600ms); Restart({"session", g_root.string(), g_who, relay, code.string(), tries ? "again" : ""}); }
        if (phase == "failed") {
            std::this_thread::sleep_for(1500ms); if (Field(CoopLan::StatusJson(), "phase") != "failed") { Say("the failed page doesn't stay"); return; }
            if (again-- == 0) { CoopLan::Stop(); return; }
            unsetenv("BASARA_SESSION_TEST_NOSPACE"); std::error_code ec; fs::remove_all(g_root / "Netplay/session.txt", ec); fs::remove(code, ec);
            CoopLan::Stop(); open(); last.clear();
        }
    }
    Say("the window waits for ever: " + last);
}

int g_wrong = 0;
void Ok(bool good, const std::string& what) { if (!good) ++g_wrong; std::printf("%s %s\n", good ? "ok   " : "WRONG", what.c_str()); std::fflush(stdout); }
int main(int argc, char** argv) {
    if (argc > 5) {
        g_root = argv[2]; g_who = argv[3];
        if (std::string(argv[1]) == "session") Session(argv[4], argv[5], argc > 6 && argv[6][0] != 0); else Window(argv[4], argv[5], 0);
        std::fflush(nullptr); _exit(0);
    }
    const fs::path work = argv[1]; int number = 0;
    // who can't write, why, and what each of the two must say (the guest's or host's own way out)
    enum Why { kNone, kFull, kOther };
    const auto round = [&](const std::string& relay, const std::string& fails, Why why, int again) {
        const fs::path here = work / std::to_string(++number); fs::create_directories(here);
        const auto player = [&](const char* who) {
            const pid_t pid = fork(); if (pid != 0) return pid;
            g_who = who; g_root = here / who; fs::create_directories(g_root / "NAND" / fs::path(NetplayFiles::kSave).parent_path());
            std::ofstream(g_root / "NAND" / NetplayFiles::kSave) << std::string(81920, g_who[0]);
            if (fails == who && why == kFull) setenv("BASARA_SESSION_TEST_NOSPACE", "1", 1);
            if (fails == who && why == kOther) fs::create_directories(g_root / "Netplay/session.txt/in the way");
            Window(relay, here / "code", again); std::fflush(nullptr); _exit(0);
        };
        const pid_t a = player("host"), b = player("guest"); int status; waitpid(a, &status, 0); waitpid(b, &status, 0);
        const std::string h = Slurp(here / "host/said.txt"), g = Slurp(here / "guest/said.txt");
        const std::string name = std::string(relay.empty() ? "same network" : "through the relay") + ", " + (why == kNone ? "both can write" : "the " + fails + (why == kFull ? "'s storage is full" : " can't write")) + (again ? ", tried again" : "");
        const std::string mine = "failed: " + std::string(why == kFull ? "The storage is almost full." : "") + "\n";
        const auto flat = [](std::string s) { for (char& c : s) if (c == '\n') c = '|'; return s; };
        const std::string both = " [host: " + flat(h) + " guest: " + flat(g) + "]";
        const std::string& own = fails == "guest" ? g : h; const std::string& other = fails == "guest" ? h : g;
        if (why == kNone) { Ok(h == "restarts\nplayed\n" && g == h, name + both); return; }
        if (again) Ok(own == mine + "restarts\nplayed\n" && other.size() > 16 && other.substr(other.size() - 16) == "restarts\nplayed\n", name + both);
        else Ok(own == mine, name + ": its own page" + both);
        const bool heard = other.rfind("failed: The host closed the room.\n", 0) == 0;
        if (!again) Ok(heard || other == "restarts\nlost after 12 s\n" || other == "restarts\nlost after 13 s\n" || other.rfind("restarts\nleft after", 0) == 0, name + ": the other one is told" + both);
        Ok(Slurp(here / fails / "NAND" / NetplayFiles::kSave) == std::string(81920, fails[0]), name + ": its own save");
    };
    const std::string relay = argc > 2 ? argv[2] : "";
    round(relay, "host", kNone, 0);
    for (const char* who : {"host", "guest"}) { round(relay, who, kFull, 0); round(relay, who, kOther, 0); round(relay, who, kFull, 1); }
    std::printf("%d wrong\n", g_wrong);
    return g_wrong != 0;
}
