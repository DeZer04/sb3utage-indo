#include "coop_lan.h"

#include "netplay_lobby.h"
#include "netplay_replay.h"
#include "netplay_session.h"
#include "netplay_start.h"
#include "netplay/net_socket.h"
#include "runtime_log.h"

#include <cstdio>
#include <mutex>
#include <string>

#if defined(__ANDROID__)
#include <jni.h>
#endif

namespace CoopLan {
namespace {

using Phase = NetplayLobby::Phase;

std::mutex g_coopMutex;
std::string g_coopJoinAddress;  // JoinAddress: the address whose room to join once it answers
bool g_coopRestartTaken = false;

std::string CoopJson(const std::string& text) {
    // Names come from other phones: broken letters are left out, and the ones past U+FFFF go out as an escaped pair
    // (NewStringUTF takes neither).
    std::string out = "\"";
    size_t at = 0;
    while (at < text.size()) {
        const size_t begin = at;
        uint32_t c = 0;
        if (!Netplay::NextLetter(text, at, c)) {
            continue;
        }
        switch (c) {
        case '"': out += "\\\""; break;
        case '\\': out += "\\\\"; break;
        case '\n': out += "\\n"; break;
        case '\r': out += "\\r"; break;
        case '\t': out += "\\t"; break;
        default:
            if (c < 0x20) {
                char escaped[8];
                std::snprintf(escaped, sizeof(escaped), "\\u%04x", static_cast<unsigned>(c));
                out += escaped;
            } else if (c >= 0x10000) {
                char escaped[16];
                std::snprintf(escaped, sizeof(escaped), "\\u%04x\\u%04x", static_cast<unsigned>(0xD800 + ((c - 0x10000) >> 10)),
                              static_cast<unsigned>(0xDC00 + ((c - 0x10000) & 0x3FF)));
                out += escaped;
            } else {
                out.append(text, begin, at - begin);
            }
        }
    }
    return out + "\"";
}

std::string CoopDifferenceJson(const NetplayCompat::Difference& d) {
    std::string json = "{\"field\":" + CoopJson(d.field) + ",\"ours\":" + CoopJson(d.ours) + ",\"theirs\":" +
                       CoopJson(d.theirs) + ",\"mods\":" + CoopJson(d.theirMods);
    if (d.hostModsKnown) {
        // The host's mods exactly, for the app to play them too (CoopFollow): BASARA_MODS_SET's lines.
        std::string set;
        for (const NetplayCompat::Mod& mod : d.hostMods) {
            set += mod.id + '\t' + mod.version + '\t';
            for (const uint8_t byte : mod.sha) {
                char two[3];
                std::snprintf(two, sizeof(two), "%02x", byte);
                set += two;
            }
            set += '\n';
        }
        json += ",\"modSet\":" + CoopJson(set.empty() ? "none" : set);
    }
    return json + "}";
}

const char* CoopPhaseName(Phase phase) {
    switch (phase) {
    case Phase::Off: return "off";
    case Phase::Hosting: return "hosting";
    case Phase::Browsing: return "browsing";
    case Phase::Joining: return "joining";
    case Phase::InRoom: return "inroom";
    case Phase::Starting: return "starting";
    case Phase::Restarting: return "restarting";
    case Phase::Failed: return "failed";
    }
    return "off";
}

// The host part of "ip:port".
std::string CoopHostIp(const std::string& address) {
    const size_t colon = address.find(':');
    return colon == std::string::npos ? address : address.substr(0, colon);
}

} // namespace

void Host(int inputDelay) {
    {
        std::lock_guard<std::mutex> lock(g_coopMutex);
        g_coopJoinAddress.clear();
        g_coopRestartTaken = false;
    }
    NetplayLobby::SetInputDelay(inputDelay > 0 ? static_cast<uint32_t>(inputDelay) : 0u);
    RT_LOGF(RT_TAG_RUNTIME, "co-op: hosting (input delay %s)\n", inputDelay > 0 ? std::to_string(inputDelay).c_str() : "auto");
    NetplayLobby::Host(2, 0);
}

void HostRelay(const std::string& relay, int inputDelay, bool isPublic) {
    {
        std::lock_guard<std::mutex> lock(g_coopMutex);
        g_coopJoinAddress.clear();
        g_coopRestartTaken = false;
    }
    NetplayLobby::SetInputDelay(inputDelay > 0 ? static_cast<uint32_t>(inputDelay) : 0u);
    RT_LOGF(RT_TAG_RUNTIME, "co-op: making a %s internet room (relay %s, input delay %s)\n",
            isPublic ? "public" : "private", relay.c_str(), inputDelay > 0 ? std::to_string(inputDelay).c_str() : "auto");
    NetplayLobby::HostRelay(relay, 2, isPublic);
}

void SetPublic(bool isPublic) {
    NetplayLobby::SetRoomPublic(isPublic);
}

void JoinRelay(const std::string& relay, const std::string& code) {
    {
        std::lock_guard<std::mutex> lock(g_coopMutex);
        g_coopJoinAddress.clear();
        g_coopRestartTaken = false;
    }
    RT_LOGF(RT_TAG_RUNTIME, "co-op: joining internet room %s (relay %s)\n", code.c_str(), relay.c_str());
    NetplayLobby::JoinRelay(relay, code);
}

void Browse() {
    {
        std::lock_guard<std::mutex> lock(g_coopMutex);
        g_coopJoinAddress.clear();
        g_coopRestartTaken = false;
    }
    RT_LOGF(RT_TAG_RUNTIME, "co-op: looking for rooms\n");
    NetplayLobby::Browse();
}

void Join(uint64_t roomId) {
    RT_LOGF(RT_TAG_RUNTIME, "co-op: joining room %016llx\n", static_cast<unsigned long long>(roomId));
    NetplayLobby::Join(roomId);
}

void JoinAddress(const std::string& address) {
    std::string text = address;
    while (!text.empty() && (text.back() == ' ' || text.back() == '\n')) text.pop_back();
    while (!text.empty() && text.front() == ' ') text.erase(text.begin());
    Netplay::Address parsed;
    if (!Netplay::ParseAddress(text, Netplay::kDefaultPort, parsed)) {
        RT_LOGF(RT_TAG_RUNTIME, "co-op: '%s' is not an address\n", text.c_str());
        return;
    }
    const NetplayLobby::Snapshot lobby = NetplayLobby::Get();
    if (lobby.phase != Phase::Browsing) {
        NetplayLobby::Browse();
    }
    NetplayLobby::AddKnownDevice(Netplay::IpToString(parsed.ip));  // asked directly from now on
    std::lock_guard<std::mutex> lock(g_coopMutex);
    g_coopJoinAddress = Netplay::IpToString(parsed.ip);
    RT_LOGF(RT_TAG_RUNTIME, "co-op: asking %s for its room\n", g_coopJoinAddress.c_str());
}

void Start() {
    RT_LOGF(RT_TAG_RUNTIME, "co-op: starting\n");
    NetplayLobby::Start();
}

void Kick(int slot) {
    if (slot > 0 && slot < NetplaySession::kMaxSlots) {
        NetplayLobby::Kick(static_cast<uint8_t>(slot));
    }
}

void Stop() {
    {
        std::lock_guard<std::mutex> lock(g_coopMutex);
        g_coopJoinAddress.clear();
    }
    NetplayLobby::Stop();
}

bool TakeRestart() {
    {
        std::lock_guard<std::mutex> lock(g_coopMutex);
        if (g_coopRestartTaken) {
            return false;
        }
    }
    NetplayLobby::Plan plan;
    if (!NetplayLobby::TakePlan(plan)) {
        return false;
    }
    if (const auto written = NetplayStart::WriteSession(plan); written != NetplayStart::Written::kYes) {
        // The other player's window hears the goodbye; a device that is restarting already ends its session after 12 s without
        // an answer (netplay_session.cpp).
        NetplayLobby::Fail(written == NetplayStart::Written::kNoSpace ? "The storage is almost full." : "");
        return false;
    }
    std::lock_guard<std::mutex> lock(g_coopMutex);
    g_coopRestartTaken = true;
    RT_LOGF(RT_TAG_RUNTIME, "co-op: session %llu written; the app restarts the game as player %u\n",
            static_cast<unsigned long long>(plan.sessionId), plan.localSlot + 1);
    return true;
}

std::string SetupJson() {
    const NetplayCompat::Info info = NetplayCompat::Local();
    char files[20], compat[20];
    std::snprintf(files, sizeof(files), "%016llx", static_cast<unsigned long long>(info.files));
    std::snprintf(compat, sizeof(compat), "%016llx", static_cast<unsigned long long>(NetplayCompat::Hash(info)));
    return std::string("{\"ready\":") + (info.files != 0 ? "true" : "false") + ",\"patch\":" + CoopJson(info.patch) +
           ",\"mods\":" + CoopJson(NetplayCompat::ModsText(info)) + ",\"files\":" + CoopJson(files) +
           ",\"compat\":" + CoopJson(compat) + ",\"appCode\":" + std::to_string(NetplayCompat::RelayAppVersion(info)) + "}";
}

std::string StatusJson() {
    std::string json = "{";
    if (NetplaySession::Active()) {
        const NetplaySession::Status s = NetplaySession::GetStatus();
        const int other = s.localSlot == 0 ? 1 : 0;
        char buf[400];
        std::snprintf(buf, sizeof(buf),
                      "\"session\":{\"slot\":%u,\"players\":%u,\"frame\":%u,\"waiting\":%d,\"waitedMs\":%u,"
                      "\"desync\":%u,\"lost\":%d,\"left\":%d,\"away\":%d,\"ping\":%u,\"delay\":%u,\"endedMs\":%u,"
                      "\"relay\":%s,\"relayPing\":%u}",
                      s.localSlot, s.playerCount, s.frame, s.waitingForSlot, s.waitedMs, s.desyncFrame, s.lostSlot,
                      s.leftSlot, s.awaySlot, s.pingMs[s.localSlot == 0 ? other : 0], s.inputDelay, s.endedMs,
                      s.relay ? "true" : "false", s.relayRttMs);
        json += buf;
        if (const NetplayReplay::Status r = NetplayReplay::GetStatus(); r.active) {
            char replay[96];
            std::snprintf(replay, sizeof(replay), ",\"replay\":{\"frame\":%u,\"total\":%u,\"done\":%s}", r.frame, r.total,
                          r.done ? "true" : "false");
            json += replay;
        }
        return json + "}";
    }
    // Joining the asked address once its room answers.
    std::string want;
    {
        std::lock_guard<std::mutex> lock(g_coopMutex);
        want = g_coopJoinAddress;
    }
    NetplayLobby::Snapshot lobby = NetplayLobby::Get();
    if (!want.empty() && lobby.phase == Phase::Browsing) {
        for (const auto& room : lobby.rooms) {
            if (CoopHostIp(room.address) == want) {
                {
                    std::lock_guard<std::mutex> lock(g_coopMutex);
                    g_coopJoinAddress.clear();
                }
                NetplayLobby::Join(room.id);
                lobby = NetplayLobby::Get();
                break;
            }
        }
    }
    json += "\"phase\":" + CoopJson(CoopPhaseName(lobby.phase));
    json += ",\"message\":" + CoopJson(lobby.message);
    json += ",\"room\":" + CoopJson(lobby.roomName);
    json += ",\"slot\":" + std::to_string(lobby.localSlot);
    json += ",\"browsingMs\":" + std::to_string(lobby.browsingMs);
    json += ",\"asking\":" + CoopJson(want);
    json += std::string(",\"relay\":") + (lobby.relay ? "true" : "false");
    json += std::string(",\"public\":") + (lobby.isPublic ? "true" : "false");
    json += ",\"code\":" + CoopJson(lobby.code);
    json += ",\"relayPing\":" + std::to_string(lobby.relayRttMs);
    json += ",\"relayError\":" + CoopJson(lobby.relayError);
    json += ",\"relayDetail\":" + std::to_string(lobby.relayDetail);
    json += ",\"members\":[";
    for (size_t i = 0; i < lobby.members.size(); ++i) {
        const auto& m = lobby.members[i];
        json += std::string(i ? "," : "") + "{\"slot\":" + std::to_string(m.slot) + ",\"name\":" + CoopJson(m.name) +
                ",\"ping\":" + std::to_string(m.rttMs) + "}";
    }
    json += "],\"rooms\":[";
    for (size_t i = 0; i < lobby.rooms.size(); ++i) {
        const auto& r = lobby.rooms[i];
        json += std::string(i ? "," : "") + "{\"id\":\"" + std::to_string(r.id) + "\",\"name\":" + CoopJson(r.name) +
                ",\"host\":" + CoopJson(r.host) + ",\"address\":" + CoopJson(CoopHostIp(r.address)) +
                ",\"players\":" + std::to_string(r.players) + ",\"max\":" + std::to_string(r.maxPlayers) +
                ",\"full\":" + (r.full ? "true" : "false") + ",\"difference\":" + CoopDifferenceJson(r.difference) + "}";
    }
    json += "],\"mismatch\":" + CoopDifferenceJson(lobby.mismatch);
    json += ",\"refusedName\":" + CoopJson(lobby.refusedName);
    json += ",\"refused\":" + CoopDifferenceJson(lobby.refused);
    json += ",\"addresses\":[";
    const std::vector<std::string> own = NetplayLobby::OwnAddresses();
    size_t shown = 0;
    for (const std::string& address : own) {
        if (shown == 4) break;
        json += std::string(shown++ ? "," : "") + CoopJson(address);
    }
    json += "]}";
    return json;
}

} // namespace CoopLan

#if defined(__ANDROID__)
// GameActivity's co-op window (Co-op (Wi-Fi)).
extern "C" {

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopHost(JNIEnv*, jclass, jint delay) {
    CoopLan::Host(static_cast<int>(delay));
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopBrowse(JNIEnv*, jclass) {
    CoopLan::Browse();
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopJoin(JNIEnv*, jclass, jlong roomId) {
    CoopLan::Join(static_cast<uint64_t>(roomId));
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopJoinAddress(JNIEnv* env, jclass,
                                                                                         jstring address) {
    std::string text;
    if (address != nullptr) {
        if (const char* utf8 = env->GetStringUTFChars(address, nullptr)) {
            text = utf8;
            env->ReleaseStringUTFChars(address, utf8);
        }
    }
    CoopLan::JoinAddress(text);
}

static std::string CoopString(JNIEnv* env, jstring text) {
    std::string out;
    if (text != nullptr) {
        if (const char* utf8 = env->GetStringUTFChars(text, nullptr)) {
            out = utf8;
            env->ReleaseStringUTFChars(text, utf8);
        }
    }
    return out;
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopHostRelay(JNIEnv* env, jclass, jstring relay,
                                                                                       jint delay, jboolean isPublic) {
    CoopLan::HostRelay(CoopString(env, relay), static_cast<int>(delay), isPublic == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopSetPublic(JNIEnv*, jclass, jboolean isPublic) {
    CoopLan::SetPublic(isPublic == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopKick(JNIEnv*, jclass, jint slot) {
    CoopLan::Kick(static_cast<int>(slot));
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopJoinRelay(JNIEnv* env, jclass, jstring relay,
                                                                                       jstring code) {
    CoopLan::JoinRelay(CoopString(env, relay), CoopString(env, code));
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopStart(JNIEnv*, jclass) {
    CoopLan::Start();
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopStop(JNIEnv*, jclass) {
    CoopLan::Stop();
}

JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopStatus(JNIEnv* env, jclass) {
    return env->NewStringUTF(CoopLan::StatusJson().c_str());
}

JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopSetup(JNIEnv* env, jclass) {
    return env->NewStringUTF(CoopLan::SetupJson().c_str());
}

JNIEXPORT jboolean JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopTakeRestart(JNIEnv*, jclass) {
    return CoopLan::TakeRestart() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopSetCrossPlay(JNIEnv*, jclass, jboolean on) {
    NetplayCompat::SetCrossPlay(on == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3utage_GameActivity_nativeCoopSetNetwork(JNIEnv*, jclass, jlong handle) {
    static jlong last = -1;
    if (handle != last) {
        last = handle;
        RT_LOGF(RT_TAG_RUNTIME, "co-op: sockets use network %lld (0: the phone's default)\n", static_cast<long long>(handle));
    }
    Netplay::SetPreferredNetwork(static_cast<uint64_t>(handle));
}

} // extern "C"
#endif
