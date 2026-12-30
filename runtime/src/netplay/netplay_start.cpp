#include "netplay_start.h"

#include "aurora_events.h"
#include "nand_path.h"
#include "netplay/net_socket.h"
#include "netplay_files.h"
#include "roster_side.h"
#include "runtime_config.h"
#include "runtime_log.h"

#include <algorithm>
#include <cerrno>
#include <chrono>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <utility>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#elif defined(__linux__) && !defined(__ANDROID__)
#include <unistd.h>
#endif

#if defined(__ANDROID__)
namespace AndroidBridge {
bool RestartGame();
}
#endif

int UtageRosterRepairSave(const std::filesystem::path& share);  // hle/utage_roster.cpp
void UtageRosterMendSave(const std::filesystem::path& share);
bool UtageRosterMayReplace(const std::filesystem::path& own, const std::filesystem::path& by);

namespace NetplayStart {
namespace {

std::filesystem::path NetplayDirectory() {
    return RuntimeConfigFile::ApplicationDataDirectory() / "Netplay";
}
std::filesystem::path SessionFile() {
    return NetplayDirectory() / "session.txt";
}
std::filesystem::path SessionNand() {
    return NetplayDirectory() / "SessionNAND";
}

std::vector<std::string> g_names;
bool g_isHost = false;

[[noreturn]] void RestartProcess() {
#if defined(_WIN32)
    wchar_t exe[MAX_PATH] = {};
    GetModuleFileNameW(nullptr, exe, MAX_PATH);
    std::wstring command = L"\"" + std::wstring(exe) + L"\"";
    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};
    if (CreateProcessW(exe, command.data(), nullptr, nullptr, FALSE, 0, nullptr, nullptr, &si, &pi)) {
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
    } else {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: could not start the game again (error %lu)\n", GetLastError());
    }
    TerminateProcess(GetCurrentProcess(), 0);
#elif defined(__ANDROID__)
    AndroidBridge::RestartGame();
#elif defined(__linux__)
    // Desktop Linux: the same program again, in this process's place.
    char exe[4096] = {};
    const ssize_t length = readlink("/proc/self/exe", exe, sizeof(exe) - 1);
    if (length > 0) {
        char* const argv[] = {exe, nullptr};
        execv(exe, argv);
    }
    RT_LOGF(RT_TAG_RUNTIME, "netplay: could not start the game again\n");
#endif
    std::_Exit(0);
}

} // namespace

bool Restart(const NetplayLobby::Plan& plan) {
    if (WriteSession(plan) != Written::kYes) {
        return false;
    }
    RT_LOGF(RT_TAG_RUNTIME, "netplay: restarting into session %llu as player %u of %u\n",
            static_cast<unsigned long long>(plan.sessionId), plan.localSlot + 1, plan.players);
    WindowPlacementPersistence::Flush(true);
    RestartProcess();
}

void RestartIntoWrittenSession() {
    WindowPlacementPersistence::Flush(true);
    RestartProcess();
}

// ---- the host's save comes home ----
// A session runs on a copy of the host's save (SessionNAND). What was played there takes the place of the host's own when the session
// ends, or, when the app was closed in it, at the next start: .host in SessionNAND says that it is still to come. Both files of a save
// (save_h.bin and the extra characters' roster_h.bin) or neither: each is written whole beside the old one, on the disk, before a
// rename (roster_side.h), and .host goes last, so whatever ends the app in between, the next start does it again. What can't be done
// now (the storage is full) leaves both saves as they are. .host also names the folder the save goes to (home=: another game file has
// its own, nand_path.h) and the saves it may replace there (own=, prints): the one the session began from, and the session's.
namespace {

namespace fs = std::filesystem;

constexpr size_t kSaveSize = 81920;  // save_h.bin is always this size: the game creates it whole
constexpr const char* kOnItsWay = ".coop";  // the end of a file's name until it is whole

std::string g_hostNote;  // what .host says (this run's session)
bool g_noRoom = false;  // a write failed because the storage is full (WriteWhole, BringHome; StorageFull reads it)

fs::path HostMarker() {
    return SessionNand() / ".host";
}
fs::path PlayedShare() {
    return (SessionNand() / fs::u8path(NetplayFiles::kSave)).parent_path();
}
// The player's own save folder, also in a run that goes on from the session's copy.
fs::path OwnShare() {
    fs::path& root = RuntimeNandPath::NandRootOverride();
    const fs::path was = std::exchange(root, fs::path());
    const fs::path share = (RuntimeNandPath::ResolveNandRootPath() / fs::u8path(NetplayFiles::kSave)).parent_path();
    root = was;
    return share;
}

bool WholeSave(const std::vector<uint8_t>& save) {
    return save.size() == kSaveSize && std::memcmp(save.data(), "\0SFX", 4) == 0;
}
std::string PrintOf(const std::vector<uint8_t>& save) {
    std::string text;
    for (const uint8_t b : RosterSide::Print(save)) {
        text += "0123456789abcdef"[b >> 4];
        text += "0123456789abcdef"[b & 15];
    }
    return text;
}

// All of it under that name and on the disk, or no such file.
bool WriteWhole(const fs::path& file, const std::vector<uint8_t>& bytes) {
    errno = 0;
    std::ofstream out(file, std::ios::binary | std::ios::trunc);
    out.write(reinterpret_cast<const char*>(bytes.data()), static_cast<std::streamsize>(bytes.size()));
    out.close();
    std::error_code ec;
    if (out && RosterSide::FileOnDisk(file) && fs::file_size(file, ec) == bytes.size() && !ec) {
        return true;
    }
    g_noRoom |= errno == ENOSPC;
    fs::remove(file, ec);
    return false;
}
// The same in the place of the one that is there: the old one or the new one, whenever the app is closed.
bool PutWhole(const fs::path& file, const std::string& text) {
    const fs::path whole = fs::path(file).concat(kOnItsWay);
    std::error_code ec;
    if (!WriteWhole(whole, std::vector<uint8_t>(text.begin(), text.end()))) {
        return false;
    }
    fs::rename(whole, file, ec);
    if (ec) {
        std::error_code gone;
        fs::remove(whole, gone);
        return false;
    }
    RosterSide::FolderOnDisk(file.parent_path());
    return true;
}
// No room for that many bytes more. BASARA_SESSION_TEST_NOSPACE=1: as if (tests).
bool StorageFull(uintmax_t needs) {
    if (const char* e = std::getenv("BASARA_SESSION_TEST_NOSPACE"); e != nullptr && e[0] == '1') {
        return true;
    }
    std::error_code ec;
    const fs::space_info storage = fs::space(RuntimeConfigFile::ApplicationDataDirectory(), ec);
    return g_noRoom || (!ec && storage.available < needs);
}

bool WriteHostMarker(const std::string& text) {
    g_hostNote = text;
    return PutWhole(HostMarker(), text);
}
std::string HostNote() {
    std::ifstream in(HostMarker(), std::ios::binary);
    return in ? std::string((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>()) : g_hostNote;
}
std::string OwnLine(const std::vector<uint8_t>& save) {
    return "own=" + PrintOf(save) + "\n";
}
// Where the session's save belongs. (An app from before 2026-12-25 wrote no folder: the one of the game that is on now.)
fs::path HomeShare(const std::string& note) {
    if (const size_t at = note.find("home="); at != std::string::npos) {
        const fs::path home = fs::u8path(note.substr(at + 5, note.find('\n', at) - at - 5));
        if (std::error_code ec; fs::is_directory(home, ec)) {
            return home;
        }
    }
    return OwnShare();
}

enum class Home {
    kDone,       // the session has nothing (more) for the player's own save
    kLater,      // the player's folder doesn't take it now; the session's copy is good
    kUnreadable, // the session's copy can't be read now
};

Home BroughtHome(const char* how) {
    std::error_code ec;
    fs::remove(HostMarker(), ec);
    RosterSide::FolderOnDisk(SessionNand());
    if (how != nullptr) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: kept the session's save (%s)%s\n", how, ec ? ", but it will be looked at again at the next start" : "");
    }
    return Home::kDone;
}
// It must not take the place of the player's own: the folder stays for a while under another name, which needs no room.
Home PutAside(const char* why) {
    char stamp[32];
    const std::time_t now = std::time(nullptr);
    std::strftime(stamp, sizeof(stamp), "SessionKept-%Y%m%d-%H%M%S", std::localtime(&now));
    std::error_code ec;
    fs::rename(SessionNand(), NetplayDirectory() / stamp, ec);
    RT_LOGF(RT_TAG_RUNTIME, "netplay: FAULT: %s: the player's own save stays; the session's is in %s\n", why, ec ? "SessionNAND until the next one" : stamp);
    if (ec) {
        BroughtHome(nullptr);
    }
    return Home::kDone;
}

bool SameCharacters(const fs::path& own, RosterSide::Entries played) {
    RosterSide::Entries mine;
    if (!RosterSide::Parse(RosterSide::FileBytes(own), mine)) {
        return false;
    }
    mine.erase(RosterSide::kSaveMark);
    played.erase(RosterSide::kSaveMark);
    return mine == played;
}

Home BringHome() {
    std::error_code ec;
    errno = 0;
    std::string note = HostNote();
    const fs::path played = PlayedShare(), own = HomeShare(note);
    const fs::path fresh = own / (std::string(RosterSide::kSaveName) + kOnItsWay);
    const auto notNow = [&](Home home, const char* what) {
        g_noRoom |= errno == ENOSPC;
        RT_LOGF(RT_TAG_RUNTIME, "netplay: FAULT: the session's save can't be kept now: %s%s%s; both saves stay as they are until the next start\n", what,
                ec ? ": " : "", ec ? ec.message().c_str() : "");
        std::error_code gone;
        fs::remove(fresh, gone);
        return home;
    };

    // 1. what was played
    UtageRosterMendSave(played);
    if (!fs::exists(played / RosterSide::kSaveName, ec)) {
        return ec ? notNow(Home::kUnreadable, "it can't be read") : BroughtHome(nullptr);  // nothing was saved in it
    }
    const bool characters = fs::exists(played / RosterSide::kName, ec);  // none: no extra character was ever played
    if (ec) {
        return notNow(Home::kUnreadable, "it can't be read");
    }
    std::vector<uint8_t> save, side;
    for (int i = 0; i < 5; ++i) {  // (leaving, the game still runs and may be saving: both of one save)
        save = RosterSide::FileBytes(played / RosterSide::kSaveName);
        side = RosterSide::FileBytes(played / RosterSide::kName);
        if (RosterSide::FileBytes(played / RosterSide::kSaveName) == save) {
            break;
        }
    }
    if (fs::file_size(played / RosterSide::kSaveName, ec) != save.size() || ec) {
        return notNow(Home::kUnreadable, "it can't be read");
    }
    if (!WholeSave(save)) {
        return PutAside("the session's save is damaged");
    }
    RosterSide::Entries entries;
    if (characters && !RosterSide::Parse(side, entries)) {
        return notNow(Home::kLater, "its extra characters can't be read");
    }

    // 2. what is there
    fs::create_directories(own, ec);
    if (UtageRosterRepairSave(own) == static_cast<int>(RosterSide::Repaired::kCannotMove)) {
        return notNow(Home::kLater, "the player's own roster_h.bin can't be replaced");
    }
    const std::vector<uint8_t> mine = RosterSide::FileBytes(own / RosterSide::kSaveName);
    if (const auto size = fs::file_size(own / RosterSide::kSaveName, ec); !ec && size != mine.size()) {
        return notNow(Home::kLater, "the player's own save can't be read");
    }
    if (WholeSave(mine) && mine != save && note.find("own=") != std::string::npos && note.find(OwnLine(mine)) == std::string::npos) {
        return PutAside("the player's own save is another one than the session began from");  // imported meanwhile
    }
    if (mine == save && (!characters || SameCharacters(own / RosterSide::kName, entries))) {
        return BroughtHome("nothing new in it");
    }

    // 3. in its place. A host who went straight to co-op on a new install has no save folder yet; the game checks for banner.bin, too.
    const fs::path banner = own.parent_path() / "banner.bin", playedBanner = played.parent_path() / "banner.bin";
    if (!fs::exists(banner, ec) && fs::exists(playedBanner, ec)) {
        const fs::path whole = fs::path(banner).concat(kOnItsWay);
        if (!WriteWhole(whole, RosterSide::FileBytes(playedBanner))) {
            return notNow(Home::kLater, "banner.bin can't be written");
        }
        fs::rename(whole, banner, ec);
        if (ec) {
            return notNow(Home::kLater, "banner.bin can't be put in place");
        }
    }
    ec.clear();
    if (!WriteWhole(fresh, save)) {
        return notNow(Home::kLater, "it can't be written");
    }
    if (characters && !(UtageRosterMayReplace(own / RosterSide::kName, played / RosterSide::kName) && RosterSide::WriteNew(own, entries, fresh, ec))) {
        return notNow(Home::kLater, "its extra characters can't be written");
    }
    // From here on it is the player's own; the session's copy may still go on (this run ends in a moment, or could not end this).
    const std::string line = OwnLine(save);
    if (note.find("own=") == std::string::npos || note.find(line) != std::string::npos || WriteHostMarker(note += line)) {
        fs::rename(fresh, own / RosterSide::kSaveName, ec);
    } else {
        ec = std::make_error_code(std::errc::io_error);
    }
    if (ec) {
        const Home later = notNow(Home::kLater, "it can't be put in place");
        UtageRosterRepairSave(own);  // drops the characters' half
        return later;
    }
    if (!characters) {
        RosterSide::FolderOnDisk(own);
    } else if (!RosterSide::PutNew(own, ec)) {
        return notNow(Home::kLater, "its extra characters can't be put in place");
    }
    return BroughtHome(characters ? "ok, with the extra characters' progress" : "ok");
}

// A host that closed the game during a session never went through EndSession, or it could not be kept then: bring the session's save
// home now, before anything reads the NAND. When that can't be done yet, the player goes on from the session's copy (it is their
// newest save, and what they play now is saved in it), so nothing is ever put over newer progress.
void RecoverHostSave() {
    std::error_code ec;
    if (!fs::exists(HostMarker(), ec)) {
        return;
    }
    RT_LOGF(RT_TAG_RUNTIME, "netplay: the last session you hosted left its save behind\n");
    if (BringHome() == Home::kLater && HomeShare(HostNote()) == OwnShare()) {
        RuntimeNandPath::NandRootOverride() = SessionNand();
        RT_LOGF(RT_TAG_RUNTIME, "netplay: this run goes on from the session's copy\n");
    }
}

} // namespace

Written WriteSession(const NetplayLobby::Plan& plan) {
    std::error_code ec;
    g_noRoom = false;
    // Beside the host's files: the console's own (160 KB), and a save on its way twice, in the session and when it comes home.
    uintmax_t needs = 512u << 10;
    // The folder is emptied now: first the save of an earlier session that is still to come home.
    if (fs::exists(HostMarker(), ec)) {
        const Home home = BringHome();
        if (home == Home::kLater) {
            return StorageFull(needs) ? Written::kNoSpace : Written::kFailed;
        }
        if (home == Home::kUnreadable) {
            PutAside("the last session's save can't be read");
        }
    }
    // A fresh NAND: the runtime's standard seeds (written at boot) plus the host's files.
    std::filesystem::remove_all(SessionNand(), ec);
    if (fs::exists(HostMarker(), ec)) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: could not empty the last session's folder\n");
        return Written::kFailed;  // (a guest's session would else be taken for one of their own)
    }
    for (const auto& [path, bytes] : plan.nandFiles) {
        needs += bytes.size();
    }
    std::filesystem::create_directories(SessionNand(), ec);  // (a new install has no file to give; .host goes in here at the start)
    bool good = !StorageFull(needs);
    for (auto it = plan.nandFiles.begin(); good && it != plan.nandFiles.end(); ++it) {
        const auto target = SessionNand() / std::filesystem::u8path(it->first);
        std::filesystem::create_directories(target.parent_path(), ec);
        g_noRoom |= ec == std::errc::no_space_on_device;
        good = WriteWhole(target, it->second);
        if (!good) {
            RT_LOGF(RT_TAG_RUNTIME, "netplay: could not write %s\n", it->first.c_str());
        }
    }
    std::ostringstream session;
    session << "created=" << static_cast<long long>(std::time(nullptr)) << "\n";
    session << "id=" << plan.sessionId << "\n";
    session << "slot=" << static_cast<int>(plan.localSlot) << "\n";
    session << "players=" << static_cast<int>(plan.players) << "\n";
    session << "delay=" << plan.inputDelay << "\n";
    session << "fs=" << plan.frameskip << "\n";
    session << "c60=" << (plan.cutscene60 ? 1 : 0) << "\n";
    session << "cam=" << static_cast<int>(plan.cameraPercent) << "\n";
    session << "talk=" << (plan.hideTalk ? 1 : 0) << "\n";
    session << "own=" << (plan.ownOugi ? 1 : 0) << "\n";
    session << "knows=" << static_cast<int>(plan.knows) << "\n";
    session << "host=" << plan.host << "\n";
    session << "file=" << plan.saveFile << "\n";
    if (!plan.relay.empty()) {
        // Relay mode: the restarted game rejoins the relay's room with this device's token.
        session << "relay=" << plan.relay << "\n";
        session << "token=" << plan.relayToken << "\n";
        session << "rslot=" << static_cast<int>(plan.relaySlot) << "\n";
        session << "code=" << plan.relayCode << "\n";
    }
    for (const auto& name : plan.names) {
        session << "name=" << Netplay::CleanText(name, Netplay::kMaxPlayerName) << "\n";
    }
    if (good && PutWhole(SessionFile(), session.str())) {
        return Written::kYes;
    }
    // Nothing half stays behind: the next try starts from an empty folder, the next start of the app is an ordinary one.
    const Written why = StorageFull(needs) ? Written::kNoSpace : Written::kFailed;
    std::filesystem::remove_all(SessionNand(), ec);
    std::filesystem::remove(SessionFile(), ec);
    RT_LOGF(RT_TAG_RUNTIME, "netplay: the session can't be written%s\n", why == Written::kNoSpace ? ": the storage is full" : "");
    return why;
}

bool TakePendingSession(NetplaySession::Config& config, int& saveFile) {
    // The first look at the save folder of this start: an app closed while it saved has left the extra characters' file beside it.
    const std::filesystem::path own = OwnShare();
    UtageRosterMendSave(own);
    std::ifstream in(SessionFile());
    if (!in) {
        RecoverHostSave();
        return false;
    }
    std::map<std::string, std::string> values;
    std::vector<std::string> names;
    std::string line;
    while (std::getline(in, line)) {
        while (!line.empty() && (line.back() == '\r' || line.back() == '\n')) {
            line.pop_back();
        }
        const size_t eq = line.find('=');
        if (eq == std::string::npos) {
            continue;
        }
        const std::string key = line.substr(0, eq), value = line.substr(eq + 1);
        if (key == "name") {
            names.push_back(value);
        } else {
            values[key] = value;
        }
    }
    in.close();
    std::error_code ec;
    std::filesystem::remove(SessionFile(), ec);  // a session is started once
    const long long created = std::atoll(values["created"].c_str());
    const long long now = static_cast<long long>(std::time(nullptr));
    if (created <= 0 || now - created > 120 || now < created - 5) {
        RT_LOGF(RT_TAG_RUNTIME, "netplay: ignoring a stale session file\n");
        RecoverHostSave();
        return false;
    }
    config = {};
    config.sessionId = std::strtoull(values["id"].c_str(), nullptr, 10);
    config.localSlot = static_cast<uint8_t>(std::atoi(values["slot"].c_str()));
    config.playerCount = static_cast<uint8_t>(std::atoi(values["players"].c_str()));
    config.inputDelay = static_cast<uint32_t>(std::atoi(values["delay"].c_str()));
    config.frameskip = std::atoi(values["fs"].c_str());
    config.cutscene60 = values["c60"] != "0";
    config.cameraPercent = static_cast<uint8_t>(std::clamp(std::atoi(values["cam"].c_str()), 100, NetplaySession::kMaxCameraPercent));
    config.hideTalk = values["talk"] == "1";
    config.ownOugi = values["own"] == "1";
    config.knows = static_cast<uint8_t>(std::atoi(values["knows"].c_str()));
    config.host = values["host"];
    config.relay = values["relay"];
    config.relayToken = std::strtoull(values["token"].c_str(), nullptr, 10);
    config.relaySlot = static_cast<uint8_t>(std::atoi(values["rslot"].c_str()));
    saveFile = std::atoi(values["file"].c_str());
    if (config.sessionId == 0 || config.playerCount < 2 || config.playerCount > NetplaySession::kMaxSlots ||
        config.localSlot >= config.playerCount || config.inputDelay < 1 || config.inputDelay > 30 || (config.localSlot != 0 && config.host.empty() && config.relay.empty()) ||
        (!config.relay.empty() && config.relayToken == 0)) {
        RecoverHostSave();
        return false;
    }
    g_names = names;
    g_isHost = config.localSlot == 0;
    if (g_isHost) {
        if (!WriteHostMarker("1\nhome=" + RuntimeConfigFile::PathToUtf8(own) + "\n" + OwnLine(RosterSide::FileBytes(own / RosterSide::kSaveName)))) {
            RT_LOGF(RT_TAG_RUNTIME, "netplay: FAULT: .host can't be written: the session's save is kept when it is left, not when the app is closed\n");
        }
    }
    RuntimeNandPath::NandRootOverride() = SessionNand();
    return true;
}

const std::vector<std::string>& SessionNames() {
    return g_names;
}

void PrepareToLeave() {
    // The others hear it at once and end the session too, instead of waiting out a timeout.
    NetplaySession::SendBye();
    // The host keeps what was played: the session's save goes back over the player's own. The other
    // players' own saves were never opened (their session ran on the host's copy in SessionNAND).
    if (g_isHost) {
        RuntimeNandPath::NandRootOverride().clear();
        std::error_code ec;
        if (BringHome() != Home::kDone && !std::filesystem::exists(HostMarker(), ec)) {
            WriteHostMarker(g_hostNote);  // it couldn't be written when the session began
        }
    }
    std::error_code ec;
    std::filesystem::remove(SessionFile(), ec);
}

void EndSession() {
    PrepareToLeave();
    WindowPlacementPersistence::Flush(true);
    RestartProcess();
}

} // namespace NetplayStart
