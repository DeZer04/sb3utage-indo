// The rest of the app for room.cpp: nothing of it matters to a room or to how a session begins and ends.
namespace AndroidBridge { bool RestartGame() { return true; } }
int UtageRosterRepairSave(const fs::path&) { return 0; }
void UtageRosterMendSave(const fs::path&) {}
uint64_t UtageRosterOwnPrint() { return 0; }
bool UtageRosterOwnOugiChosen() { return false; }
int BasaraFrameskip_PlayerMode() { return 0; }
bool UtageRosterMayReplace(const fs::path&, const fs::path&) { return true; }
namespace DetClock { namespace detail { bool g_enabled = false; } void Enable() noexcept {} void ResetPacing() noexcept {} }
DetHash::Digest DetHash::HashGuestMemory() { return {}; }
FrameInput::Frame FrameInput::SampleLocal() { return {}; }
void FrameInput::SetSource(Source source) { g_source = source; }
uint8_t* Memory::GetPointer(uint32_t) { return nullptr; }
uint8_t* Memory::GetPointer(uint32_t, size_t) { return nullptr; }
bool Memory::Contains(uint32_t, size_t) { return false; }
namespace GameMenus {
SelectPlayers SelectPlayersState() { return SelectPlayers::Hidden; }
bool SelectPlayersSettled() { return false; }
int SelectPlayersCursor() { return 0; }
bool FileSelectWaiting() { return false; }
int FileSelectCursor() { return 0; }
uint16_t CurrentScene() { return 0; }
}
namespace NetplayReplay {
void BeginRecording(const NetplaySession::Config&) {}
void RecordFrame(uint32_t, const FrameInput::Frame&, uint8_t) {}
bool Prepare(NetplaySession::Config&) { return false; }
void FrameSource(uint32_t, FrameInput::Frame&) {}
Status GetStatus() { return {}; }
}
int Cheats::ChosenCameraPercent() { return 100; }
bool UtageTalkBox::Chosen() { return false; }
// The same game on both (netplay_compat.cpp reads it from the game's memory).
namespace NetplayCompat {
Info Local() { Info i; i.app = "test"; i.appCode = 1; i.patch = "none"; i.game = "S3HJ rev 0"; i.files = 1; return i; }
Difference Compare(const Info&, const Info&) { return {}; }
uint64_t Hash(const Info&) { return 1; }
std::string ModsText(const Info&) { return "none"; }
uint32_t RelayAppVersion(const Info&) { return 1; }
void SetCrossPlay(bool) {}
bool CrossPlay() { return false; }
}
