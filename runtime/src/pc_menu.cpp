// The PC in-game menu (pc_menu.h): cheats, save states, pause and the game's own settings for the Windows build, which
// has no Android app around it. Drawn with the runtime's ImGui overlay (settings_overlay.cpp calls Draw and
// HandleEvent); the engines are the Android app's: cheats.cpp, cheats_extra.cpp, gecko.cpp, hle/savestate.cpp,
// basara_frameskip.cpp (FPS Limit, Game Speed) and hle/utage_topcam.cpp.
//
// Pause: the menu holds the game at sMain's frame head (FrameHead, the same place save states are made), where every
// other guest thread is parked. Meanwhile the window's events are handled and the menu is drawn over the last picture
// at about 60 presents a second (as netplay_ui's OnSessionStall does), and the held time is skipped as an Android
// pause's is (HostSuspend::AddPausedNanoseconds: the guest's time base and the retrace clock). A save or a load asked
// for while held lets the game reach its frame head once, where savestate.cpp does it, and the hold goes on after.
//
// Settings: Config.toml [cheats] (the keys cheats.cpp reads at start) and [pc] (this menu's); the Gecko codes in
// <data>\GeckoCodes\S3HJ08.ini, a Dolphin game INI as the Android app keeps them (GeckoCodes.java).
#include "pc_menu.h"

#if defined(__ANDROID__)

namespace PcMenu {
void FrameHead(CpuContext*) {}
void HandleEvent(const SDL_Event&) {}
void Draw() {}
bool BlocksGameInput() { return false; }
bool WantsCursor() { return false; }
void Open() {}
} // namespace PcMenu

#else

#include "aurora_events.h"
#include "cheats.h"
#include "cheats_extra.h"
#include "gecko.h"
#include "hle_stubs.h"
#include "host_suspend.h"
#include "keybinds.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "settings_overlay.h"

#include <aurora/aurora.h>
#include <aurora/gfx.h>
#include <aurora/imgui.h>
#include <imgui.h>
#include <imgui_internal.h>
#include <SDL3/SDL_clipboard.h>
#include <SDL3/SDL_dialog.h>
#include <SDL3/SDL_gamepad.h>
#include <SDL3/SDL_joystick.h>
#include <SDL3/SDL_keyboard.h>
#include <SDL3/SDL_misc.h>
#include <SDL3/SDL_mouse.h>
#include <SDL3/SDL_stdinc.h>
#include <SDL3/SDL_video.h>

#include <algorithm>
#include <array>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <mutex>
#include <string>
#include <string_view>
#include <thread>
#include <unordered_map>
#include <vector>

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <shellapi.h>
#endif

extern std::atomic_bool g_auroraFrameActive;  // hle/vi.cpp
extern "C" void AuroraPresentLastDisplayCopy();  // aurora GXFrameBuffer.cpp
namespace aurora::gfx::png {
bool write_rgba8_png(const std::filesystem::path& path, uint32_t width, uint32_t height, const uint8_t* pixels) noexcept;
}  // namespace aurora::gfx::png

// hle/savestate.cpp
bool SaveState_Request(int op, int slot);
std::string SaveState_TakeResult();
bool SaveState_NeedsFrameHead();
std::filesystem::path SaveState_Dir();
// hle/basara_frameskip.cpp
void BasaraFrameskip_SetMode(int mode);
extern "C" void UtageSetGameSpeed(int percent);
// hle/utage_topcam.cpp
void UtageSetTopCameraView(int pitch, int distance);

namespace PcMenu {
namespace {

namespace fs = std::filesystem;
using Clock = std::chrono::steady_clock;

constexpr int kSlots = 5;  // hle/savestate.cpp kSlots
constexpr int kOpSave = 1, kOpLoad = 2;

// --- Language ------------------------------------------------------------------------------------------------------
// English in the source, Indonesian from the table below (the Android app's id.txt wording where it has the text).
// [pc] language: 0 as Windows (or SB3UTAGE_LANG, which the launcher sets), 1 English, 2 Indonesian.

int g_language = 0;
bool g_indonesian = false;

bool WindowsIsIndonesian() {
#if defined(_WIN32)
    if (PRIMARYLANGID(GetUserDefaultUILanguage()) == LANG_INDONESIAN) return true;
    return GetUserGeoID(GEOCLASS_NATION) == 111;  // Indonesia's GEOID
#else
    return false;
#endif
}

void ResolveLanguage() {
    if (g_language == 1) {
        g_indonesian = false;
    } else if (g_language == 2) {
        g_indonesian = true;
    } else if (const char* env = std::getenv("SB3UTAGE_LANG"); env != nullptr && *env != '\0') {
        g_indonesian = std::strcmp(env, "id") == 0;
    } else {
        g_indonesian = WindowsIsIndonesian();
    }
}

const char* T(const char* en) {
    if (!g_indonesian) return en;
    static const std::unordered_map<std::string_view, const char*> kId = {
        {"Menu", "Menu"},
        {"Cheats", "Cheat"},
        {"Save States", "Save State"},
        {"Game", "Game"},
        {"Controls", "Kontrol"},
        {"Game paused", "Game dijeda"},
        {"Game running", "Game berjalan"},
        {"Pausing at the next frame...", "Menjeda di frame berikutnya..."},
        {"Resume Game", "Lanjutkan Game"},
        {"Close (F9)", "Tutup (F9)"},
        {"Quit Game", "Keluar Game"},
        {"Quit the game? Progress since your last save is lost.",
         "Keluar dari game? Progres sejak save terakhir akan hilang."},
        {"Quit", "Keluar"},
        {"Cancel", "Batal"},
        {"Not in LAN play.", "Tidak tersedia saat main LAN."},
        {"Cheats change your save as soon as the game saves. Back up your save first (a save state, or a copy of "
         "the NAND folder). Off in LAN play.",
         "Cheat mengubah save begitu game menyimpan. Backup save dulu (save state, atau salin folder NAND). Mati saat "
         "main LAN."},
        {"%d cheats on", "%d cheat aktif"},
        {"Main", "Utama"},
        {"Infinite HP", "HP Tak Terbatas"},
        {"Your character loses no HP in battle (player 1).",
         "Karaktermu tidak kehilangan HP saat pertempuran (pemain 1)."},
        {"Infinite Basara", "Basara Tak Terbatas"},
        {"Your BASARA gauge fills up as soon as it grows; a BASARA art still empties it.",
         "Gauge BASARA langsung penuh begitu bertambah; jurus BASARA tetap menghabiskannya."},
        {"Infinite Sengoku Boost", "Sengoku Boost Tak Terbatas"},
        {"The ring around your portrait fills up as soon as it grows; a Sengoku Boost still runs its course and "
         "empties it.",
         "Lingkaran di sekitar potret langsung penuh begitu bertambah; Sengoku Boost tetap berjalan sampai habis."},
        {"Unlock All", "Buka Semua"},
        {"Opens every general, extra costume, Japan game destination and the whole gallery. What the game saves "
         "stays open after you turn this off.",
         "Membuka semua jenderal, kostum tambahan, tujuan peta Jepang dan seluruh galeri. Yang sudah disimpan game "
         "tetap terbuka walau cheat dimatikan."},
        {"Money", "Uang"},
        {"Off", "Mati"},
        {"Infinite", "Tak Terbatas"},
        {"Once", "Sekali"},
        {"Money Amount", "Jumlah Uang"},
        {"Set Money Now", "Atur Uang Sekarang"},
        {"Infinite keeps the money at the amount, whatever you buy. Once sets it to the amount one time (Set Money "
         "Now, with your save loaded), then it goes down as you spend it.",
         "Tak Terbatas menahan uang di jumlah itu, apa pun yang dibeli. Sekali mengatur uang ke jumlah itu satu kali "
         "(Atur Uang Sekarang, dengan save sudah dimuat), lalu berkurang saat dipakai."},
        {"Money set.", "Uang sudah diatur."},
        {"More Cheats", "Cheat Tambahan"},
        {"In place of the Gecko codes that change the game's code, which cannot run in this port.",
         "Pengganti kode Gecko yang mengubah kode game, yang tidak bisa jalan di port ini."},
        {"Infinite HP for Player 2", "HP Tak Terbatas untuk Pemain 2"},
        {"Player 2 loses no HP in battle either (two-player mode).",
         "Pemain 2 juga tidak kehilangan HP saat pertempuran (mode dua pemain)."},
        {"Koban MAX", "Koban MAX"},
        {"The koban count jumps to 99,999 as soon as you pick one up.",
         "Jumlah koban langsung jadi 99.999 begitu kamu mengambil satu."},
        {"Combo MAX", "Combo MAX"},
        {"The combo count jumps to 99,999 on a hit.", "Jumlah combo langsung jadi 99.999 saat memukul."},
        {"Kokudaka from Kills", "Kokudaka dari Kalahkan Musuh"},
        {"The kokudaka you earn by defeating enemies, multiplied, or straight to the most (99,999).",
         "Kokudaka dari mengalahkan musuh dikalikan, atau langsung maksimal (99.999)."},
        {"Kill Count MAX (Experimental)", "Jumlah KO MAX (Eksperimental)"},
        {"Your kill count jumps to 9,999 on a kill.", "Jumlah KO langsung jadi 9.999 saat mengalahkan musuh."},
        {"Boost / Drive Never Ends (Experimental)", "Boost / Drive Tidak Habis (Eksperimental)"},
        {"A Sengoku Boost or Sengoku Drive keeps running once it starts.",
         "Sengoku Boost atau Sengoku Drive terus berjalan setelah dimulai."},
        {"Boost / Drive Gauge Kept (Experimental)", "Gauge Boost / Drive Tetap (Eksperimental)"},
        {"Using a Sengoku Boost or Sengoku Drive does not empty its gauge.",
         "Memakai Sengoku Boost atau Sengoku Drive tidak menghabiskan gauge-nya."},
        {"Sengoku Drive Stocks MAX (Experimental)", "Stok Sengoku Drive MAX (Eksperimental)"},
        {"The Sengoku Drive gauge fills all three stocks as soon as it passes one.",
         "Gauge Sengoku Drive langsung mengisi tiga stok begitu melewati satu stok."},
        {"Player (Experimental)", "Pemain (Eksperimental)"},
        {"Attack 9999", "Serangan 9999"},
        {"Your character's attack in battle.", "Serangan karaktermu saat pertempuran."},
        {"Defense 9999", "Pertahanan 9999"},
        {"Your character's defense in battle.", "Pertahanan karaktermu saat pertempuran."},
        {"High Jump", "Lompat Tinggi"},
        {"Jump power 50: much higher jumps.", "Kekuatan lompat 50: lompatan jauh lebih tinggi."},
        {"Big Character", "Karakter Besar"},
        {"Your character drawn about 1.6 times as big.", "Karaktermu digambar sekitar 1,6 kali lebih besar."},
        {"Fast Dash", "Lari Cepat"},
        {"Your character runs faster.", "Karaktermu berlari lebih cepat."},
        {"99 Hatena Boxes", "99 Kotak Hatena"},
        {"99 hatena boxes and samurai statues in battle.", "99 kotak hatena dan patung samurai saat pertempuran."},
        {"Save Data Cheats", "Cheat Data Save"},
        {"Lottery: 999 Draws", "Undian: 999 Kali"},
        {"Keeps 999 BASARA lottery draws left.", "Sisa undian BASARA tetap 999."},
        {"Max All Levels", "Semua Level MAX"},
        {"With your save loaded: every general to level 200 and EXP MAX. The save keeps it.",
         "Dengan save sudah dimuat: semua jenderal ke level 200 dan EXP MAX. Tersimpan di save."},
        {"Max All Weapons", "Semua Senjata MAX"},
        {"With your save loaded: every weapon owned, level MAX, 6 gear slots and resource bonuses MAX. The save "
         "keeps it.",
         "Dengan save sudah dimuat: semua senjata dimiliki, level MAX, 6 slot gear dan bonus sumber daya MAX. "
         "Tersimpan di save."},
        {"Apply", "Terapkan"},
        {"Done: applied to your save in a moment.", "Selesai: diterapkan ke save sebentar lagi."},
        {"Not possible yet: shop items and rebuying, lottery always Daikichi, local resource limits, Basara "
         "difficulty, no hit. Each needs the game's own code changed.",
         "Belum bisa: item toko dan beli ulang, undian selalu Daikichi, batas sumber daya lokal, kesulitan Basara, "
         "tanpa kena serang. Semuanya butuh kode game diubah."},
        {"Gecko Codes (Experimental)", "Kode Gecko (Eksperimental)"},
        {"Gecko Codes", "Kode Gecko"},
        {"Wii cheat codes for S3HJ08, as Dolphin runs them. Only codes that change the game's data work: codes that "
         "change the game's code (04 lines into it, C2 ASM) can't run in this port.",
         "Kode cheat Wii untuk S3HJ08, seperti dijalankan Dolphin. Hanya kode yang mengubah data game yang jalan: "
         "kode yang mengubah kode game (baris 04 ke kode, ASM C2) tidak bisa jalan di port ini."},
        {"No codes yet. Import a Dolphin S3HJ08.ini, a .txt code list or a .gct file, or paste codes.",
         "Belum ada kode. Impor S3HJ08.ini dari Dolphin, daftar kode .txt atau file .gct, atau tempel kode."},
        {"Import File...", "Impor File..."},
        {"Paste Codes", "Tempel Kode"},
        {"Open Folder", "Buka Folder"},
        {"Remove", "Hapus"},
        {"Remove this code?", "Hapus kode ini?"},
        {"Changes the game's data: can run here.", "Mengubah data game: bisa jalan di sini."},
        {"Can't run in this port: ", "Tidak bisa jalan di port ini: "},
        {"Turned off while running: ", "Dimatikan saat berjalan: "},
        {"Invalid: ", "Tidak valid: "},
        {"(no name)", "(tanpa nama)"},
        {"No Gecko codes found there.", "Tidak ada kode Gecko di sana."},
        {"Could not read that file.", "File itu tidak bisa dibaca."},
        {"%d codes added; %d of them can run here.", "%d kode ditambahkan; %d di antaranya bisa jalan di sini."},
        {"The clipboard has no text.", "Clipboard tidak berisi teks."},
        {"(Experimental) A save state keeps the whole game at this moment. It is made or loaded at the game's next "
         "frame, not during a loading screen or a movie. Your game save is backed up before every load "
         "(States\\nand_backup); loading an older state and then saving in the game replaces newer progress.",
         "(Eksperimental) Save state menyimpan seluruh game pada saat ini. Dibuat atau dimuat di frame game "
         "berikutnya, tidak saat loading atau video. Save game dibackup sebelum setiap muat (States\\nand_backup); "
         "memuat state lama lalu menyimpan di game akan menimpa progres yang lebih baru."},
        {"F1-F5: load slot 1-5    Shift+F1-F5: save to slot 1-5",
         "F1-F5: muat slot 1-5    Shift+F1-F5: simpan ke slot 1-5"},
        {"Slot", "Slot"},
        {"Empty", "Kosong"},
        {"Save", "Simpan"},
        {"Load", "Muat"},
        {"Rename", "Ganti Nama"},
        {"Battle", "Pertempuran"},
        {"Battle cutscene", "Cutscene pertempuran"},
        {"Cutscene", "Cutscene"},
        {"other patch", "patch lain"},
        {"Unreadable", "Tidak terbaca"},
        {"Overwrite slot %d?", "Timpa slot %d?"},
        {"Load slot %d?", "Muat slot %d?"},
        {"The game goes back to that moment. Progress since then is lost unless you save in the game first.",
         "Game kembali ke saat itu. Progres sejak saat itu hilang, kecuali kamu menyimpan di game dulu."},
        {"Rename slot %d", "Ganti nama slot %d"},
        {"Name (optional)", "Nama (opsional)"},
        {"Saving state to slot %d...", "Menyimpan state ke slot %d..."},
        {"Loading state from slot %d...", "Memuat state dari slot %d..."},
        {"State saved to slot %s (%s)", "State tersimpan di slot %s (%s)"},
        {"State loaded from slot %s", "State dimuat dari slot %s"},
        {"Slot %d is empty.", "Slot %d kosong."},
        {"Can't save right now (loading, a movie or the game is saving). Try again in a moment.",
         "Belum bisa menyimpan sekarang (loading, video, atau game sedang menyimpan). Coba lagi sebentar lagi."},
        {"Can't load here right now. Try again in a battle, a menu or the title screen.",
         "Belum bisa memuat di sini sekarang. Coba lagi saat pertempuran, di menu, atau di layar judul."},
        {"Another save or load is still running.", "Simpan atau muat state lain masih berjalan."},
        {"Save state failed: %s", "Save state gagal: %s"},
        {"Open States Folder", "Buka Folder State"},
        {"Pause", "Jeda"},
        {"Pause While the Menu Is Open", "Jeda Saat Menu Terbuka"},
        {"The game waits while this menu is open, as at the game's own pause.",
         "Game menunggu selama menu ini terbuka, seperti saat jeda game."},
        {"Paused (F6)", "Dijeda (F6)"},
        {"PAUSED - F6 or Pause to resume", "DIJEDA - F6 atau Pause untuk lanjut"},
        {"Display & Speed", "Tampilan & Kecepatan"},
        {"FPS Limit", "Batas FPS"},
        {"Off (60)", "Mati (60)"},
        {"Fewer frames a second, evenly paced by the game itself; the game keeps its speed.",
         "Frame per detik lebih sedikit, diatur merata oleh game sendiri; kecepatan game tetap."},
        {"Game Speed", "Kecepatan Game"},
        {"Battles and menus faster than normal; cutscenes keep their speed.",
         "Pertempuran dan menu lebih cepat dari normal; cutscene tetap pada kecepatannya."},
        {"Camera Distance", "Jarak Kamera"},
        {"Default", "Bawaan"},
        {"The battle camera farther back (F7 closer, F8 farther).",
         "Kamera pertempuran lebih jauh ke belakang (F7 lebih dekat, F8 lebih jauh)."},
        {"Top-Down Camera (Experimental)", "Kamera Top-Down (Eksperimental)"},
        {"Low", "Rendah"},
        {"Medium", "Sedang"},
        {"High", "Tinggi"},
        {"Custom", "Custom"},
        {"The battle seen from above, as in Diablo; the stick still moves your character the way the screen shows.",
         "Pertempuran dilihat dari atas, seperti Diablo; stik tetap menggerakkan karakter sesuai arah layar."},
        {"Angle", "Sudut"},
        {"Distance (m)", "Jarak (m)"},
        {"Screen Colours", "Warna Layar"},
        {"Brightness, contrast and saturation of the picture, as Shade Boost in AetherSX2. Natural is the game's own "
         "colours; moving a slider below makes it Custom.",
         "Kecerahan, kontras, dan saturasi gambar, seperti Shade Boost di AetherSX2. Natural adalah warna asli game; "
         "menggeser slider di bawah membuatnya Custom."},
        {"Natural", "Natural"},
        {"Bright", "Cerah"},
        {"Vivid", "Vivid"},
        {"Film", "Film"},
        {"Dim", "Redup"},
        {"Brightness", "Kecerahan"},
        {"Contrast", "Kontras"},
        {"Saturation", "Saturasi"},
        {"Gamma", "Gamma"},
        {"Smooth Edges (FXAA)", "Haluskan Tepi (FXAA)"},
        {"Smooths jagged edges, as Dolphin's FXAA. Costs a little GPU.",
         "Menghaluskan tepi bergerigi, seperti FXAA di Dolphin. Sedikit menambah beban GPU."},
        {"Upscaler Is On", "Upscaler Menyala"},
        {"Screen Colours and Smooth Edges work with the upscaler (FSR / SGSR) off.",
         "Warna Layar dan Haluskan Tepi bekerja saat upscaler (FSR / SGSR) mati."},
        {"Turn Off", "Matikan"},
        {"Graphics, resolution, controller buttons and audio: the F10 bar.",
         "Grafis, resolusi, tombol controller dan audio: bilah F10."},
        {"Screenshots & Folders", "Screenshot & Folder"},
        {"Screenshot (F12)", "Screenshot (F12)"},
        {"Screenshot saved: %s", "Screenshot tersimpan: %s"},
        {"Open Screenshots", "Buka Screenshot"},
        {"Open Data Folder", "Buka Folder Data"},
        {"Open Logs", "Buka Log"},
        {"Settings (Config.toml), saves (NAND), save states, logs and screenshots are in %s",
         "Pengaturan (Config.toml), save (NAND), save state, log dan screenshot ada di %s"},
        {"Report a Problem", "Laporkan Masalah"},
        {"Zip the newest folder in Logs and send it with what happened, your CPU, GPU and Windows version.",
         "Zip folder terbaru di Logs lalu kirim bersama apa yang terjadi, CPU, GPU dan versi Windows."},
        {"Telegram", "Telegram"},
        {"GitHub Issues", "GitHub Issues"},
        {"Menu Language", "Bahasa Menu"},
        {"Auto", "Otomatis"},
        {"Keyboard", "Keyboard"},
        {"Gamepad", "Gamepad"},
        {"Move", "Gerak"},
        {"Camera", "Kamera"},
        {"Attack", "Serang"},
        {"Skill", "Jurus"},
        {"Jump", "Lompat"},
        {"Guard", "Guard"},
        {"Skill 3", "Jurus 3"},
        {"D-pad", "D-pad"},
        {"Arrow keys", "Tombol panah"},
        {"This menu", "Menu ini"},
        {"Settings bar (graphics, buttons, audio)", "Bilah pengaturan (grafis, tombol, audio)"},
        {"Fullscreen / window", "Layar penuh / jendela"},
        {"Pause / resume", "Jeda / lanjut"},
        {"Load state 1-5", "Muat state 1-5"},
        {"Save state 1-5", "Simpan state 1-5"},
        {"Battle camera closer / farther", "Kamera pertempuran lebih dekat / jauh"},
        {"Sound off / on", "Suara mati / hidup"},
        {"Guide button, or press both sticks", "Tombol Guide, atau tekan kedua stik"},
        {"In this menu: D-pad or stick to move, A to choose, B to close, LB / RB for the tabs.",
         "Di menu ini: D-pad atau stik untuk bergerak, A untuk memilih, B untuk menutup, LB / RB untuk pindah tab."},
        {"Keys and buttons can be changed in F10 > Controller settings.",
         "Tombol bisa diubah di F10 > Controller settings."},
        {"Menu (F9)", "Menu (F9)"},
    };
    const auto it = kId.find(en);
    return it != kId.end() ? it->second : en;
}

std::string Format(const char* format, ...) __attribute__((format(printf, 1, 2)));
std::string Format(const char* format, ...) {
    char buffer[1024];
    va_list args;
    va_start(args, format);
    std::vsnprintf(buffer, sizeof(buffer), format, args);
    va_end(args);
    return buffer;
}

// --- Files and settings ----------------------------------------------------------------------------------------------

fs::path DataDir() { return RuntimeConfigFile::ApplicationDataDirectory(); }
fs::path GeckoPath() { return DataDir() / "GeckoCodes" / "S3HJ08.ini"; }
fs::path ScreenshotDir() { return DataDir() / "Screenshots"; }

std::string ReadText(const fs::path& path, size_t limit = 1u << 20) {
    std::ifstream in(path, std::ios::binary);
    if (!in) return {};
    std::string text((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    if (text.size() > limit) text.resize(limit);
    if (text.size() >= 3 && static_cast<unsigned char>(text[0]) == 0xEF && static_cast<unsigned char>(text[1]) == 0xBB &&
        static_cast<unsigned char>(text[2]) == 0xBF) {
        text.erase(0, 3);
    }
    return text;
}

bool WriteText(const fs::path& path, const std::string& text) {
    std::error_code ec;
    fs::create_directories(path.parent_path(), ec);
    fs::path temporary = path;
    temporary += ".tmp";
    {
        std::ofstream out(temporary, std::ios::binary | std::ios::trunc);
        if (!out) return false;
        out << text;
        if (!out) return false;
    }
    fs::rename(temporary, path, ec);
    return !ec;
}

std::string PathText(const fs::path& path) {
    const auto text = path.u8string();
    return std::string(text.begin(), text.end());
}

void OpenPath(const fs::path& path) {
    std::error_code ec;
    if (!fs::exists(path, ec)) fs::create_directories(path, ec);
#if defined(_WIN32)
    ShellExecuteW(nullptr, L"open", path.wstring().c_str(), nullptr, nullptr, SW_SHOWNORMAL);
#else
    SDL_OpenURL(("file://" + PathText(path)).c_str());
#endif
}

void Setting(std::string_view section, std::string_view key, const std::string& value) {
    RuntimeConfigFile::WriteSetting(section, key, value);
}

// --- Notices -----------------------------------------------------------------------------------------------------

struct Notice {
    std::string text;
    Clock::time_point until;
};
std::vector<Notice> g_notices;

void Notify(const std::string& text, double seconds = 3.5) {
    RT_LOGF(RT_TAG_RUNTIME, "pc menu: %s\n", text.c_str());
    g_notices.push_back({text, Clock::now() + std::chrono::milliseconds(static_cast<int>(seconds * 1000.0))});
    if (g_notices.size() > 4) g_notices.erase(g_notices.begin());
}

// --- State of the menu ---------------------------------------------------------------------------------------------

std::atomic<bool> g_open{false};
std::atomic<bool> g_userPause{false};  // F6 / Pause: held without the menu
std::atomic<bool> g_paused{false};     // the game is held at its frame head now
bool g_pauseInMenu = true;             // [pc] pause_in_menu
bool g_focusMenu = false;              // give the menu the keyboard and gamepad focus once
bool g_releaseWait = false;            // the game's controls stay off until the gamepad buttons are let go
int g_tab = 0;
int g_selectTab = -1;
float g_px = 18.0f;  // the menu's text height in pixels, from the window's size
Clock::time_point g_lastMouse{};
bool g_loaded = false;

bool Available() { return Cheats::Available(); }
bool PauseWanted() { return g_userPause.load() || (g_open.load() && g_pauseInMenu); }

void SetOpen(bool open) {
    if (g_open.exchange(open) == open) return;
    if (open) {
        g_focusMenu = true;
    } else {
        g_releaseWait = true;
        Keybinds::SuppressUntilReleased();
    }
    RT_LOGF(RT_TAG_RUNTIME, "pc menu: %s\n", open ? "open" : "closed");
}

// --- Cheats ----------------------------------------------------------------------------------------------------------

struct CheatState {
    int money = Cheats::kMoneyOff;
    int amount = static_cast<int>(Cheats::kMaxMoney);
    uint32_t onceSeq = 0;
    bool hp = false, basara = false, boost = false, unlock = false;
    int32_t extra[CheatsExtra::kCount] = {};
};
CheatState g_cheats;

void PushCheats() {
    Cheats::SetFromLauncher(g_cheats.money, static_cast<uint32_t>(std::max(g_cheats.amount, 0)), g_cheats.onceSeq,
                            g_cheats.hp, g_cheats.basara, g_cheats.unlock, g_cheats.boost);
    CheatsExtra::Set(g_cheats.extra, CheatsExtra::kCount);
}

void SaveCheats() {
    Setting("cheats", "money", std::to_string(g_cheats.money));
    Setting("cheats", "money_amount", std::to_string(std::max(g_cheats.amount, 0)));
    Setting("cheats", "money_once_seq", std::to_string(g_cheats.onceSeq));
    Setting("cheats", "infinite_hp", g_cheats.hp ? "true" : "false");
    Setting("cheats", "infinite_basara", g_cheats.basara ? "true" : "false");
    Setting("cheats", "infinite_boost", g_cheats.boost ? "true" : "false");
    Setting("cheats", "unlock_all", g_cheats.unlock ? "true" : "false");
    std::string extra;
    for (int i = 0; i < CheatsExtra::kCount; ++i) {
        if (i != 0) extra += ',';
        extra += std::to_string(g_cheats.extra[i]);
    }
    Setting("pc", "cheats_extra", RuntimeConfigFile::FormatString(extra));
}

void CheatsChanged() {
    PushCheats();
    SaveCheats();
}

struct GeckoCode;
int GeckoCodesOn();

// Cheats on now (the menu's header): the built-in ones, More Cheats and the Gecko codes that run.
int CheatsOn() {
    int n = (g_cheats.money != Cheats::kMoneyOff) + g_cheats.hp + g_cheats.basara + g_cheats.boost + g_cheats.unlock;
    for (int i = 0; i < CheatsExtra::kCount; ++i) {
        if (i != CheatsExtra::kMaxLevelsSeq && i != CheatsExtra::kMaxWeaponsSeq && g_cheats.extra[i] != 0) ++n;
    }
    return n + GeckoCodesOn();
}

// --- Gecko codes (GeckoCodes.java's model: a Dolphin game INI) ---------------------------------------------------------

struct GeckoCode {
    std::string name, creator;
    std::vector<std::string> notes, lines;
    bool enabled = false;
    char state = 'R';  // R can run, A changes the game's code, I invalid, O turned off while running (gecko.cpp)
    std::string detail;
};
std::vector<GeckoCode> g_gecko;
bool g_geckoOn = false;

int GeckoCodesOn() {
    return g_geckoOn ? static_cast<int>(std::count_if(g_gecko.begin(), g_gecko.end(),
                                                      [](const GeckoCode& c) { return c.enabled && c.state == 'R'; }))
                     : 0;
}
int g_geckoRemove = -1;
Clock::time_point g_geckoStatesAt{};

std::string Trim(std::string_view s) {
    std::string out(s);
    // U+3000 (the ideographic space Japanese code pages use) as a space.
    for (size_t at = out.find("\xE3\x80\x80"); at != std::string::npos; at = out.find("\xE3\x80\x80", at)) {
        out.replace(at, 3, " ");
    }
    const size_t first = out.find_first_not_of(" \t\r\n\v\f");
    if (first == std::string::npos) return {};
    const size_t last = out.find_last_not_of(" \t\r\n\v\f");
    return out.substr(first, last - first + 1);
}

std::string Lower(std::string s) {
    std::transform(s.begin(), s.end(), s.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
    return s;
}

std::vector<std::string> SplitLines(const std::string& text) {
    std::vector<std::string> out;
    size_t pos = 0;
    while (pos <= text.size()) {
        size_t end = text.find('\n', pos);
        if (end == std::string::npos) end = text.size();
        out.push_back(text.substr(pos, end - pos));
        pos = end + 1;
    }
    return out;
}

std::vector<GeckoCode> ParseIni(const std::string& text) {
    std::vector<GeckoCode> codes;
    std::vector<std::string> enabled;
    int section = 0;  // 1 [Gecko], 2 [Gecko_Enabled]
    for (const std::string& raw : SplitLines(text)) {
        const std::string line = Trim(raw);
        if (line.empty()) continue;
        if (line[0] == '[') {
            const std::string name = Lower(line);
            section = name == "[gecko]" ? 1 : name == "[gecko_enabled]" ? 2 : 0;
            continue;
        }
        if (section == 2) {
            if (line[0] == '$') enabled.push_back(Trim(std::string_view(line).substr(1)));
            continue;
        }
        if (section != 1) continue;
        if (line[0] == '$') {
            GeckoCode code;
            const std::string rest = line.substr(1);
            const size_t bracket = rest.find('[');
            code.name = Trim(bracket == std::string::npos ? std::string_view(rest) : std::string_view(rest).substr(0, bracket));
            if (bracket != std::string::npos) {
                const size_t close = rest.find(']', bracket);
                code.creator = Trim(close == std::string::npos ? std::string_view(rest).substr(bracket + 1)
                                                                : std::string_view(rest).substr(bracket + 1, close - bracket - 1));
            }
            codes.push_back(std::move(code));
            continue;
        }
        if (codes.empty()) continue;  // before the first name: Dolphin drops these
        if (line[0] == '*') {
            codes.back().notes.push_back(line.substr(1));
        } else {
            codes.back().lines.push_back(line);
        }
    }
    for (GeckoCode& code : codes) code.enabled = std::find(enabled.begin(), enabled.end(), code.name) != enabled.end();
    return codes;
}

std::string ToIni(const std::vector<GeckoCode>& codes) {
    std::string out = "[Gecko]\n";
    for (const GeckoCode& code : codes) {
        out += '$' + code.name;
        if (!code.creator.empty()) out += " [" + code.creator + ']';
        out += '\n';
        for (const std::string& note : code.notes) out += '*' + note + '\n';
        for (const std::string& line : code.lines) out += line + '\n';
    }
    out += "[Gecko_Enabled]\n";
    for (const GeckoCode& code : codes) {
        if (code.enabled) out += '$' + code.name + '\n';
    }
    return out;
}

// Full-width ASCII (U+FF01-U+FF5E) and U+3000, as Japanese code pages write them, to ASCII.
std::string Ascii(const std::string& s) {
    std::string out;
    out.reserve(s.size());
    for (size_t i = 0; i < s.size(); ++i) {
        const auto c0 = static_cast<unsigned char>(s[i]);
        if (c0 == 0xEF && i + 2 < s.size()) {
            const unsigned cp = ((c0 & 0x0Fu) << 12) | ((static_cast<unsigned char>(s[i + 1]) & 0x3Fu) << 6) |
                                (static_cast<unsigned char>(s[i + 2]) & 0x3Fu);
            if (cp >= 0xFF01u && cp <= 0xFF5Eu) {
                out += static_cast<char>(cp - 0xFEE0u);
                i += 2;
                continue;
            }
        }
        if (c0 == 0xE3 && i + 2 < s.size() && static_cast<unsigned char>(s[i + 1]) == 0x80 &&
            static_cast<unsigned char>(s[i + 2]) == 0x80) {
            out += ' ';
            i += 2;
            continue;
        }
        out += s[i];
    }
    return out;
}

// A name as code pages give it: without the marks in front ($ ● ◆ ★ ■ ...); [ ] would cut it in the INI.
std::string CleanName(const std::string& line) {
    static const char* const kMarks[] = {"\xE2\x97\x8F", "\xE2\x97\x8B", "\xE2\x97\x86", "\xE2\x97\x87", "\xE2\x98\x85",
                                         "\xE2\x98\x86", "\xE2\x96\xA0", "\xE2\x96\xA1", "\xE3\x83\xBB"};
    size_t at = 0;
    for (bool more = true; more && at < line.size();) {
        more = false;
        if (std::strchr(" \t$*#>-", line[at]) != nullptr) {
            ++at;
            more = true;
            continue;
        }
        for (const char* mark : kMarks) {
            if (line.compare(at, 3, mark) == 0) {
                at += 3;
                more = true;
                break;
            }
        }
    }
    std::string name = Trim(std::string_view(line).substr(at));
    std::replace(name.begin(), name.end(), '[', '(');
    std::replace(name.begin(), name.end(), ']', ')');
    if (name.size() > 80) {
        size_t cut = 80;
        while (cut > 0 && (static_cast<unsigned char>(name[cut]) & 0xC0u) == 0x80u) --cut;
        name.resize(cut);
    }
    return name;
}

bool IsCodeLine(const std::string& line) {
    if (line.size() != 17 || line[8] != ' ') return false;
    for (size_t i = 0; i < 17; ++i) {
        if (i != 8 && !std::isxdigit(static_cast<unsigned char>(line[i])) && line[i] != 'x' && line[i] != 'X') return false;
    }
    return true;
}

// Pasted text or a .txt file: a Dolphin INI as it is, else a code list as web pages give it (each code's name on the
// line before its lines).
std::vector<GeckoCode> ParseText(const std::string& text, const std::string& fallbackName) {
    if (Lower(text).find("[gecko]") != std::string::npos) return ParseIni(text);
    std::vector<GeckoCode> codes;
    bool current = false;
    std::string name;
    for (const std::string& raw : SplitLines(text)) {
        std::string line;
        for (char c : Trim(Ascii(raw))) {
            if (std::isspace(static_cast<unsigned char>(c))) {
                if (!line.empty() && line.back() != ' ') line += ' ';
            } else {
                line += c;
            }
        }
        if (line.empty()) {
            current = false;
            continue;
        }
        if (IsCodeLine(line)) {
            if (!current) {
                GeckoCode code;
                code.name = !name.empty() ? name
                                          : fallbackName + (codes.empty() ? "" : " " + std::to_string(codes.size() + 1));
                code.enabled = true;
                codes.push_back(std::move(code));
                current = true;
                name.clear();
            }
            std::string upper;
            for (char c : line) upper += c == 'X' || c == 'x' ? 'x' : static_cast<char>(std::toupper(static_cast<unsigned char>(c)));
            codes.back().lines.push_back(upper);
        } else {
            name = CleanName(line);
            current = false;
        }
    }
    return codes;
}

// A .gct (the Wii's code file: 00D0C0DE 00D0C0DE, the lines, F0000000 00000000) as one code.
std::vector<GeckoCode> ParseGct(const std::string& bytes, const std::string& name) {
    std::vector<GeckoCode> codes;
    const auto word = [&](size_t i) {
        return static_cast<uint32_t>(static_cast<unsigned char>(bytes[i])) << 24 |
               static_cast<uint32_t>(static_cast<unsigned char>(bytes[i + 1])) << 16 |
               static_cast<uint32_t>(static_cast<unsigned char>(bytes[i + 2])) << 8 |
               static_cast<uint32_t>(static_cast<unsigned char>(bytes[i + 3]));
    };
    if (bytes.size() < 16 || word(0) != 0x00D0C0DEu || word(4) != 0x00D0C0DEu) return codes;
    GeckoCode code;
    code.name = CleanName(name);
    code.enabled = true;
    for (size_t i = 8; i + 8 <= bytes.size(); i += 8) {
        const uint32_t a = word(i), d = word(i + 4);
        if (a == 0xF0000000u && d == 0) break;
        char line[24];
        std::snprintf(line, sizeof(line), "%08X %08X", a, d);
        code.lines.emplace_back(line);
    }
    if (!code.lines.empty()) codes.push_back(std::move(code));
    return codes;
}

void ApplyStates(const std::string& states) {
    const std::vector<std::string> lines = SplitLines(states);
    // SetCodes ends every line with '\n', so the split has one empty line more than codes.
    if (lines.size() < g_gecko.size()) return;
    for (size_t i = 0; i < g_gecko.size(); ++i) {
        const std::string& line = lines[i];
        if (line.size() < 2 || line[1] != '\t') continue;
        g_gecko[i].state = line[0];
        g_gecko[i].detail = line.substr(2);
    }
}

void GeckoChanged(bool write = true) {
    const std::string ini = ToIni(g_gecko);
    if (write) WriteText(GeckoPath(), ini);
    ApplyStates(Gecko::SetCodes(g_geckoOn, ini));
}

void AddGecko(std::vector<GeckoCode> added) {
    if (added.empty()) {
        Notify(T("No Gecko codes found there."));
        return;
    }
    const size_t first = g_gecko.size();
    for (GeckoCode& code : added) {
        const std::string base = code.name.empty() ? "Code" : code.name;
        std::string name = base;
        for (int n = 2; std::any_of(g_gecko.begin(), g_gecko.end(), [&](const GeckoCode& c) { return c.name == name; }); ++n) {
            name = base + " (" + std::to_string(n) + ")";
        }
        code.name = name;
        g_gecko.push_back(std::move(code));
    }
    GeckoChanged(false);
    // As the app: what came in is on where it can run, off where it cannot.
    int ready = 0;
    for (size_t i = first; i < g_gecko.size(); ++i) {
        g_gecko[i].enabled = g_gecko[i].state == 'R';
        ready += g_gecko[i].enabled;
    }
    if (!g_geckoOn && ready > 0) {
        g_geckoOn = true;
        Setting("pc", "gecko", "true");
    }
    GeckoChanged();
    Notify(Format(T("%d codes added; %d of them can run here."), static_cast<int>(added.size()), ready), 5.0);
}

// The file dialog answers on its own thread.
std::mutex g_dialogMutex;
bool g_dialogDone = false;
std::string g_dialogFile;

void SDLCALL OnGeckoFileChosen(void*, const char* const* files, int) {
    std::lock_guard<std::mutex> lock(g_dialogMutex);
    g_dialogDone = true;
    g_dialogFile = files != nullptr && files[0] != nullptr ? files[0] : "";
}

void ChooseGeckoFile() {
    static const SDL_DialogFileFilter kFilters[] = {
        {"Gecko codes (.ini, .txt, .gct)", "ini;txt;gct"},
        {"All files", "*"},
    };
    SDL_ShowOpenFileDialog(OnGeckoFileChosen, nullptr, SDL_GetKeyboardFocus(), kFilters, 2, nullptr, false);
}

void PollGeckoFile() {
    std::string file;
    {
        std::lock_guard<std::mutex> lock(g_dialogMutex);
        if (!g_dialogDone) return;
        g_dialogDone = false;
        file.swap(g_dialogFile);
    }
    if (file.empty()) return;
    const fs::path path = fs::u8path(file);
    std::error_code ec;
    if (fs::file_size(path, ec) > (1u << 20) || ec) {
        Notify(T("Could not read that file."));
        return;
    }
    const std::string bytes = ReadText(path);
    const std::string stem = PathText(path.stem());
    AddGecko(Lower(PathText(path.extension())) == ".gct" ? ParseGct(bytes, stem) : ParseText(bytes, stem));
}

void PasteGecko() {
    char* text = SDL_GetClipboardText();
    const std::string pasted = text != nullptr ? text : "";
    SDL_free(text);
    if (Trim(pasted).empty()) {
        Notify(T("The clipboard has no text."));
        return;
    }
    AddGecko(ParseText(pasted, "Code"));
}

// --- Save states -----------------------------------------------------------------------------------------------------

struct SlotView {
    bool used = false;
    std::string info;
    std::string name;
    ImTextureID thumb = 0;
    float thumbAspect = 16.0f / 9.0f;
    fs::file_time_type thumbStamp{};
};
std::array<SlotView, kSlots + 1> g_slots;  // 1-based
bool g_slotsDirty = true;
Clock::time_point g_slotsAt{};
std::array<std::atomic<bool>, kSlots + 1> g_thumbReady{};  // a new picture was written for the slot
int g_confirmSave = 0, g_confirmLoad = 0, g_renameSlot = 0;
char g_renameText[48] = {};
bool g_confirmQuit = false;

fs::path SlotFile(int slot, const char* ext) { return SaveState_Dir() / ("slot" + std::to_string(slot) + ext); }

std::string JsonString(const std::string& json, const char* key) {
    const std::string tag = std::string("\"") + key + "\":\"";
    const size_t at = json.find(tag);
    if (at == std::string::npos) return {};
    const size_t start = at + tag.size();
    const size_t end = json.find('"', start);
    return end == std::string::npos ? std::string() : json.substr(start, end - start);
}

long long JsonInt(const std::string& json, const char* key) {
    const std::string tag = std::string("\"") + key + "\":";
    const size_t at = json.find(tag);
    return at == std::string::npos ? 0 : std::atoll(json.c_str() + at + tag.size());
}

const char* SceneName(const std::string& scene) {
    if (scene == "battle") return T("Battle");
    if (scene == "battle-cutscene") return T("Battle cutscene");
    if (scene == "cutscene") return T("Cutscene");
    return T("Menu");
}

// The patch a state belongs to (savestate.cpp PatchIdentity): the launcher names it (BASARA_STATE_PATCH, "<id>
// <version>" or "none", as the Android app does); started without it, the same from Config.toml's overlay roots.
void SetStatePatchIdentity() {
    if (const char* v = std::getenv("BASARA_STATE_PATCH"); v != nullptr && *v != '\0') return;
    const auto& roots = RuntimeConfigFile::Get().overlayRoots;
    std::string identity = "none";
    if (!roots.empty()) {
        const fs::path root = fs::u8path(roots.front());
        const std::string json = ReadText(root / "patch.json", 1u << 16);
        const std::string version = JsonString(json, "version");
        identity = json.empty() ? std::string("unknown") : PathText(root.filename()) + " " + (version.empty() ? "?" : version);
    }
#if defined(_WIN32)
    _putenv_s("BASARA_STATE_PATCH", identity.c_str());
#else
    setenv("BASARA_STATE_PATCH", identity.c_str(), 1);
#endif
    RT_LOGF(RT_TAG_RUNTIME, "pc menu: save states belong to patch \"%s\"\n", identity.c_str());
}

std::string CurrentPatch() {
    const char* v = std::getenv("BASARA_STATE_PATCH");
    return v != nullptr ? v : "unknown";
}

// A 32-bit BMP (aurora's frame capture, or a thumbnail written here) as RGBA rows from the top.
bool ReadBmp(const fs::path& path, std::vector<uint8_t>& rgba, int& width, int& height) {
    const std::string bytes = ReadText(path, 64u << 20);
    if (bytes.size() < 54 || bytes[0] != 'B' || bytes[1] != 'M') return false;
    const auto u32 = [&](size_t i) {
        return static_cast<uint32_t>(static_cast<unsigned char>(bytes[i])) |
               static_cast<uint32_t>(static_cast<unsigned char>(bytes[i + 1])) << 8 |
               static_cast<uint32_t>(static_cast<unsigned char>(bytes[i + 2])) << 16 |
               static_cast<uint32_t>(static_cast<unsigned char>(bytes[i + 3])) << 24;
    };
    const uint32_t offset = u32(10);
    const auto w = static_cast<int32_t>(u32(18)), h = static_cast<int32_t>(u32(22));
    const unsigned bpp = static_cast<unsigned char>(bytes[28]) | static_cast<unsigned char>(bytes[29]) << 8;
    if (bpp != 32 || w <= 0 || h == 0 || w > 8192 || std::abs(h) > 8192) return false;
    width = w;
    height = std::abs(h);
    if (bytes.size() < offset + static_cast<size_t>(width) * height * 4u) return false;
    rgba.resize(static_cast<size_t>(width) * height * 4u);
    for (int y = 0; y < height; ++y) {
        const int row = h > 0 ? height - 1 - y : y;  // bottom-up unless the height is negative
        const auto* src = reinterpret_cast<const unsigned char*>(bytes.data()) + offset + static_cast<size_t>(row) * width * 4u;
        uint8_t* dst = rgba.data() + static_cast<size_t>(y) * width * 4u;
        for (int x = 0; x < width; ++x) {
            dst[x * 4 + 0] = src[x * 4 + 2];
            dst[x * 4 + 1] = src[x * 4 + 1];
            dst[x * 4 + 2] = src[x * 4 + 0];
            dst[x * 4 + 3] = 255;
        }
    }
    return true;
}

bool WriteBmp(const fs::path& path, const std::vector<uint8_t>& rgba, int width, int height) {
    std::string out(54, '\0');
    const auto put32 = [&](size_t i, uint32_t v) {
        for (int b = 0; b < 4; ++b) out[i + b] = static_cast<char>((v >> (8 * b)) & 0xFFu);
    };
    const uint32_t image = static_cast<uint32_t>(width) * height * 4u;
    out[0] = 'B';
    out[1] = 'M';
    put32(2, 54 + image);
    put32(10, 54);
    put32(14, 40);
    put32(18, static_cast<uint32_t>(width));
    put32(22, static_cast<uint32_t>(-height));  // top-down
    out[26] = 1;
    out[28] = 32;
    put32(34, image);
    out.reserve(54 + image);
    for (size_t i = 0; i < rgba.size(); i += 4) {
        out += static_cast<char>(rgba[i + 2]);
        out += static_cast<char>(rgba[i + 1]);
        out += static_cast<char>(rgba[i + 0]);
        out += static_cast<char>(255);
    }
    return WriteText(path, out);
}

// aurora writes the next frame's game picture (without this menu) as a BMP of the game's display copy, narrower
// than the window it is stretched to; the requests here take the window's shape (ImGui's display size).
float g_windowAspect = 16.0f / 9.0f;

void RequestCapture(const fs::path& capture) {
    std::error_code ec;
    fs::create_directories(capture.parent_path(), ec);
    fs::remove(capture, ec);
    static std::string s_path;
    s_path = PathText(capture);
    aurora_request_frame_capture(aurora_current_frame() + 1, s_path.c_str());
}

// The capture once aurora has written it (its frame worker may still be at it), or false after 3 s.
bool WaitForCapture(const fs::path& capture, std::vector<uint8_t>& rgba, int& width, int& height) {
    for (int tries = 0; tries < 60; ++tries) {
        if (ReadBmp(capture, rgba, width, height)) return true;
        std::this_thread::sleep_for(std::chrono::milliseconds(50));
    }
    return false;
}

// A box filter: each output pixel the average of up to 4x4 samples of its area.
std::vector<uint8_t> Resample(const std::vector<uint8_t>& rgba, int width, int height, int tw, int th) {
    std::vector<uint8_t> out(static_cast<size_t>(tw) * th * 4u);
    for (int y = 0; y < th; ++y) {
        const int y0 = y * height / th, y1 = std::max(y0 + 1, (y + 1) * height / th);
        for (int x = 0; x < tw; ++x) {
            const int x0 = x * width / tw, x1 = std::max(x0 + 1, (x + 1) * width / tw);
            uint32_t sum[3] = {};
            uint32_t n = 0;
            for (int sy = y0; sy < y1; sy += std::max(1, (y1 - y0) / 4)) {
                for (int sx = x0; sx < x1; sx += std::max(1, (x1 - x0) / 4)) {
                    const uint8_t* p = rgba.data() + (static_cast<size_t>(sy) * width + sx) * 4u;
                    sum[0] += p[0];
                    sum[1] += p[1];
                    sum[2] += p[2];
                    ++n;
                }
            }
            uint8_t* d = out.data() + (static_cast<size_t>(y) * tw + x) * 4u;
            d[0] = static_cast<uint8_t>(sum[0] / n);
            d[1] = static_cast<uint8_t>(sum[1] / n);
            d[2] = static_cast<uint8_t>(sum[2] / n);
            d[3] = 255;
        }
    }
    return out;
}

// After a save: the capture becomes a 256-wide thumbnail beside the state. Off the game thread.
void MakeThumbnail(int slot) {
    const float aspect = g_windowAspect;
    std::thread([slot, aspect] {
        const fs::path capture = SlotFile(slot, ".capture.bmp");
        std::vector<uint8_t> rgba;
        int width = 0, height = 0;
        const bool read = WaitForCapture(capture, rgba, width, height);
        std::error_code ec;
        fs::remove(capture, ec);
        if (!read) return;
        const int tw = 256, th = std::clamp(static_cast<int>(256.0f / aspect + 0.5f), 32, 256);
        WriteBmp(SlotFile(slot, ".thumb.bmp"), Resample(rgba, width, height, tw, th), tw, th);
        g_thumbReady[slot].store(true);
    }).detach();
}

void RefreshSlots() {
    const std::string patch = CurrentPatch();
    for (int slot = 1; slot <= kSlots; ++slot) {
        SlotView& view = g_slots[slot];
        std::error_code ec;
        const fs::path json = SlotFile(slot, ".json");
        view.used = fs::is_regular_file(json, ec) && fs::is_regular_file(SlotFile(slot, ".sbs"), ec);
        view.name = Trim(ReadText(SlotFile(slot, ".name"), 256));
        view.info.clear();
        if (view.used) {
            const std::string text = ReadText(json, 4096);
            const std::time_t when = static_cast<std::time_t>(JsonInt(text, "time"));
            if (when == 0) {
                view.info = T("Unreadable");
            } else {
                char date[64] = {};
                if (const std::tm* local = std::localtime(&when)) std::strftime(date, sizeof(date), "%d-%m-%Y %H:%M", local);
                view.info = std::string(date) + "  -  " + SceneName(JsonString(text, "scene"));
                if (JsonString(text, "patch") != patch) view.info += std::string("  -  ") + T("other patch");
            }
        }
        // The thumbnail, loaded again when its file changed (aurora keeps every ImGui texture; a few small ones).
        const fs::path thumbPath = SlotFile(slot, ".thumb.bmp");
        const bool fresh = g_thumbReady[slot].exchange(false);
        const auto stamp = fs::last_write_time(thumbPath, ec);
        if (!view.used || ec) {
            view.thumb = 0;
        } else if (view.thumb == 0 || stamp != view.thumbStamp || fresh) {
            std::vector<uint8_t> rgba;
            int w = 0, h = 0;
            if (ReadBmp(thumbPath, rgba, w, h)) {
                view.thumb = aurora_imgui_add_texture(static_cast<uint32_t>(w), static_cast<uint32_t>(h), rgba.data());
                view.thumbAspect = static_cast<float>(w) / static_cast<float>(h);
                view.thumbStamp = stamp;
            }
        }
    }
    g_slotsDirty = false;
    g_slotsAt = Clock::now();
}

void RequestState(int op, int slot) {
    if (!Available() || slot < 1 || slot > kSlots) return;
    std::error_code ec;
    if (op == kOpLoad && !fs::is_regular_file(SlotFile(slot, ".sbs"), ec)) {
        Notify(Format(T("Slot %d is empty."), slot));
        return;
    }
    if (!SaveState_Request(op, slot)) {
        Notify(T("Another save or load is still running."));
        return;
    }
    if (op == kOpSave) {
        RequestCapture(SlotFile(slot, ".capture.bmp"));
        Notify(Format(T("Saving state to slot %d..."), slot), 2.0);
    } else {
        Notify(Format(T("Loading state from slot %d..."), slot), 2.0);
    }
}

void PollStateResult() {
    const std::string result = SaveState_TakeResult();
    if (result.empty()) return;
    std::vector<std::string> part;
    size_t pos = 0;
    while (part.size() < 3) {
        const size_t bar = result.find('|', pos);
        part.push_back(result.substr(pos, bar == std::string::npos ? std::string::npos : bar - pos));
        if (bar == std::string::npos) break;
        pos = bar + 1;
    }
    if (part.size() < 3 && pos < result.size()) part.push_back(result.substr(pos));
    while (part.size() < 3) part.emplace_back();
    const std::string& kind = part[0];
    const int slot = std::atoi(part[1].c_str());
    std::error_code ec;
    if (kind == "saved") {
        Notify(Format(T("State saved to slot %s (%s)"), part[1].c_str(), part[2].c_str()));
        if (slot >= 1 && slot <= kSlots) MakeThumbnail(slot);
    } else {
        if (slot >= 1 && slot <= kSlots) fs::remove(SlotFile(slot, ".capture.bmp"), ec);
        if (kind == "loaded") {
            Notify(Format(T("State loaded from slot %s"), part[1].c_str()));
        } else if (kind == "nosave") {
            Notify(T("Can't save right now (loading, a movie or the game is saving). Try again in a moment."), 5.0);
        } else if (kind == "noload") {
            Notify(T("Can't load here right now. Try again in a battle, a menu or the title screen."), 5.0);
        } else if (kind == "busy") {
            Notify(T("Another save or load is still running."));
        } else {
            Notify(Format(T("Save state failed: %s"), result.substr(std::min(result.size(), part[0].size() + part[1].size() + 2)).c_str()), 6.0);
        }
    }
    g_slotsDirty = true;
}

// --- Game settings -------------------------------------------------------------------------------------------------

constexpr std::array<int, 7> kFpsLimits{60, 50, 45, 40, 30, 20, 15};
constexpr std::array<int, 6> kSpeeds{100, 110, 125, 150, 175, 200};
constexpr std::array<float, 3> kDistances{1.0f, 1.5f, 2.0f};
// hle/utage_topcam.cpp's levels (Off, Low, Medium, High): degrees above the horizon, battle units away.
constexpr std::array<std::array<int, 2>, 4> kTopLevels{{{0, 0}, {45, 1400}, {60, 1800}, {75, 2300}}};
// Screen Colours (aurora_set_color_adjust): brightness, contrast, saturation, gamma 0-100 (50 = the game's own), the
// Android app's presets (AppSettings.COLOR_PRESETS), FXAA. [pc] color_* in Config.toml.
constexpr std::array<std::array<int, 4>, 5> kColorPresets{{
    {50, 50, 50, 50},  // Natural: as the game draws
    {54, 50, 52, 60},  // Bright: the midtones lifted
    {50, 56, 66, 50},  // Vivid
    {48, 58, 42, 46},  // Film
    {40, 46, 46, 44},  // Dim: for a dark room
}};
constexpr int kColorCustom = static_cast<int>(kColorPresets.size());
std::array<int, 4> g_colors{50, 50, 50, 50};
int g_colorPreset = 0;
bool g_fxaa = false;

void ApplyColors() {
    aurora_set_color_adjust(g_colors[0], g_colors[1], g_colors[2], g_colors[3], g_fxaa);
}

void SaveColors() {
    static const char* const kKeys[] = {"color_brightness", "color_contrast", "color_saturation", "color_gamma"};
    for (size_t i = 0; i < g_colors.size(); ++i) Setting("pc", kKeys[i], std::to_string(g_colors[i]));
    Setting("pc", "color_preset", std::to_string(g_colorPreset));
    Setting("pc", "fxaa", g_fxaa ? "true" : "false");
}

int g_fpsLimit = 60;
int g_speed = 100;
int g_topLevel = 0;  // 0-3 the levels, 4 Custom
int g_topPitch = 60, g_topMetres = 18;

void ApplyFpsLimit() {
    // 60 = no limit: the player's [video] frameskip (0 off, 1 auto); a limit is frameskip 2 (30) or 10-59.
    const int base = std::clamp(RuntimeConfigFile::Frameskip(), 0, 1);
    BasaraFrameskip_SetMode(g_fpsLimit >= 60 ? base : g_fpsLimit == 30 ? 2 : g_fpsLimit);
}

void ApplyTopCamera() {
    if (g_topLevel >= 1 && g_topLevel <= 3) {
        UtageSetTopCameraView(kTopLevels[g_topLevel][0], kTopLevels[g_topLevel][1]);
    } else if (g_topLevel == 4) {
        UtageSetTopCameraView(g_topPitch, g_topMetres * 100);
    } else {
        UtageSetTopCameraView(0, 0);
    }
}

// F12: the game's picture (without the overlay) as Screenshots\SB3Utage_<date>_<time>.png, at the window's shape.
void Screenshot() {
    const std::time_t now = std::time(nullptr);
    char name[64] = "SB3Utage.png";
    if (const std::tm* local = std::localtime(&now)) std::strftime(name, sizeof(name), "SB3Utage_%Y-%m-%d_%H-%M-%S.png", local);
    const fs::path capture = ScreenshotDir() / ".capture.bmp";
    RequestCapture(capture);
    const float aspect = g_windowAspect;
    const fs::path target = ScreenshotDir() / name;
    std::thread([capture, target, aspect] {
        std::vector<uint8_t> rgba;
        int width = 0, height = 0;
        const bool read = WaitForCapture(capture, rgba, width, height);
        std::error_code ec;
        fs::remove(capture, ec);
        if (!read) return;
        const int th = std::max(1, static_cast<int>(width / aspect + 0.5f));
        const std::vector<uint8_t> picture = th == height ? rgba : Resample(rgba, width, height, width, th);
        if (!aurora::gfx::png::write_rgba8_png(target, static_cast<uint32_t>(width), static_cast<uint32_t>(th), picture.data())) {
            RT_LOGF(RT_TAG_RUNTIME, "pc menu: screenshot not written: %s\n", PathText(target).c_str());
        }
    }).detach();
    Notify(Format(T("Screenshot saved: %s"), name));
}

// --- Loading ---------------------------------------------------------------------------------------------------------

void Load() {
    if (g_loaded) return;
    g_loaded = true;
    toml::value document;
    {
        std::ifstream in(RuntimeConfigFile::ResolveConfigPath(), std::ios::binary);
        if (in) {
            if (in.peek() == 0xEF) in.ignore(3);
            try {
                document = toml::parse(in, "Config.toml");
            } catch (const std::exception&) {
            }
        }
    }
    using RuntimeConfigFile::FindConfigInt;
    using RuntimeConfigFile::FindConfigValue;
    g_language = std::clamp(FindConfigInt(document, "pc", "language").value_or(0), 0, 2);
    ResolveLanguage();
    g_pauseInMenu = FindConfigValue<bool>(document, "pc", "pause_in_menu").value_or(true);

    // The cheats as cheats.cpp read them at start, and the More Cheats this menu keeps.
    g_cheats.money = RuntimeConfigFile::CheatMoneyMode();
    g_cheats.amount = static_cast<int>(std::min(RuntimeConfigFile::CheatMoneyAmount(), Cheats::kMaxMoney));
    g_cheats.onceSeq = RuntimeConfigFile::CheatMoneyOnceSeq();
    g_cheats.hp = RuntimeConfigFile::CheatInfiniteHp();
    g_cheats.basara = RuntimeConfigFile::CheatInfiniteBasara();
    g_cheats.boost = RuntimeConfigFile::CheatInfiniteBoost();
    g_cheats.unlock = RuntimeConfigFile::CheatUnlockAll();
    if (const auto extra = FindConfigValue<std::string>(document, "pc", "cheats_extra")) {
        const char* p = extra->c_str();
        for (int i = 0; i < CheatsExtra::kCount && *p != '\0'; ++i) {
            char* end = nullptr;
            g_cheats.extra[i] = static_cast<int32_t>(std::strtol(p, &end, 10));
            p = end != nullptr && *end == ',' ? end + 1 : (end != nullptr ? end : p + std::strlen(p));
        }
    }
    PushCheats();

    // Gecko codes: the INI this menu keeps (a BASARA_GECKO_INI test run is left to gecko.cpp when there is none).
    std::error_code ec;
    if (fs::is_regular_file(GeckoPath(), ec)) {
        g_gecko = ParseIni(ReadText(GeckoPath()));
        g_geckoOn = FindConfigValue<bool>(document, "pc", "gecko").value_or(true);
        GeckoChanged(false);
    }

    g_fpsLimit = FindConfigInt(document, "pc", "fps_limit").value_or(60);
    if (std::find(kFpsLimits.begin(), kFpsLimits.end(), g_fpsLimit) == kFpsLimits.end()) g_fpsLimit = 60;
    if (g_fpsLimit != 60) ApplyFpsLimit();
    g_speed = FindConfigInt(document, "pc", "game_speed").value_or(100);
    if (std::find(kSpeeds.begin(), kSpeeds.end(), g_speed) == kSpeeds.end()) g_speed = 100;
    if (g_speed != 100) UtageSetGameSpeed(g_speed);
    g_topLevel = std::clamp(FindConfigInt(document, "pc", "topcam").value_or(0), 0, 4);
    g_topPitch = std::clamp(FindConfigInt(document, "pc", "topcam_angle").value_or(60), 30, 85);
    g_topMetres = std::clamp(FindConfigInt(document, "pc", "topcam_distance").value_or(18), 6, 30);
    if (g_topLevel != 0) ApplyTopCamera();

    {
        static const char* const kKeys[] = {"color_brightness", "color_contrast", "color_saturation", "color_gamma"};
        for (size_t i = 0; i < g_colors.size(); ++i) {
            g_colors[i] = std::clamp(FindConfigInt(document, "pc", kKeys[i]).value_or(50), 0, 100);
        }
        g_colorPreset = std::clamp(FindConfigInt(document, "pc", "color_preset").value_or(0), 0, kColorCustom);
        g_fxaa = FindConfigValue<bool>(document, "pc", "fxaa").value_or(false);
        if (g_fxaa || g_colors != std::array<int, 4>{50, 50, 50, 50}) ApplyColors();
    }

    SetStatePatchIdentity();
    RT_LOGF(RT_TAG_RUNTIME, "pc menu: ready (%s, %d cheats on, %zu Gecko codes%s)\n", g_indonesian ? "Indonesian" : "English",
            CheatsOn(), g_gecko.size(), g_geckoOn ? "" : ", off");
}

// --- Drawing -------------------------------------------------------------------------------------------------------

const ImVec4 kAccent{0.86f, 0.30f, 0.26f, 1.0f};
const ImVec4 kWarning{1.0f, 0.78f, 0.35f, 1.0f};
const ImVec4 kMuted{0.68f, 0.68f, 0.70f, 1.0f};
const ImVec4 kGood{0.45f, 0.85f, 0.50f, 1.0f};

ImFont* MenuFont() {
    for (ImFont* font : ImGui::GetIO().Fonts->Fonts) {
        if (std::strcmp(font->GetDebugName(), "BasaraOverlay") == 0) return font;
    }
    return nullptr;
}

// The menu's font (Roboto when fonts\Roboto-Medium.ttf is there, else ImGui's own) and spacing for g_px.
struct MenuStyle {
    ImFont* font = nullptr;
    MenuStyle() {
        static ImFont* const s_font = MenuFont();
        font = s_font;
        if (font != nullptr) ImGui::PushFont(font);
        const float s = g_px / 16.0f;
        ImGui::PushStyleVar(ImGuiStyleVar_WindowPadding, ImVec2(14.0f * s, 10.0f * s));
        ImGui::PushStyleVar(ImGuiStyleVar_FramePadding, ImVec2(8.0f * s, 4.0f * s));
        ImGui::PushStyleVar(ImGuiStyleVar_ItemSpacing, ImVec2(9.0f * s, 6.0f * s));
        ImGui::PushStyleVar(ImGuiStyleVar_FrameRounding, 4.0f * s);
        ImGui::PushStyleVar(ImGuiStyleVar_WindowRounding, 7.0f * s);
        ImGui::PushStyleVar(ImGuiStyleVar_ScrollbarSize, 14.0f * s);
        ImGui::PushStyleVar(ImGuiStyleVar_GrabMinSize, 12.0f * s);
        ImGui::PushStyleColor(ImGuiCol_WindowBg, ImVec4(0.07f, 0.06f, 0.07f, 0.96f));
        ImGui::PushStyleColor(ImGuiCol_TitleBgActive, ImVec4(0.29f, 0.055f, 0.063f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_TitleBg, ImVec4(0.20f, 0.04f, 0.05f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_Tab, ImVec4(0.22f, 0.10f, 0.10f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_TabHovered, ImVec4(0.60f, 0.18f, 0.16f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_TabSelected, ImVec4(0.48f, 0.12f, 0.12f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_Button, ImVec4(0.36f, 0.11f, 0.11f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_ButtonHovered, ImVec4(0.56f, 0.18f, 0.16f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_ButtonActive, ImVec4(0.70f, 0.24f, 0.20f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_CheckMark, ImVec4(1.0f, 0.55f, 0.45f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_FrameBg, ImVec4(0.18f, 0.15f, 0.16f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_FrameBgHovered, ImVec4(0.30f, 0.20f, 0.20f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_Header, ImVec4(0.36f, 0.11f, 0.11f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_HeaderHovered, ImVec4(0.56f, 0.18f, 0.16f, 1.0f));
        ImGui::PushStyleColor(ImGuiCol_NavCursor, ImVec4(1.0f, 0.75f, 0.30f, 1.0f));
    }
    ~MenuStyle() {
        ImGui::PopStyleColor(15);
        ImGui::PopStyleVar(7);
        if (font != nullptr) ImGui::PopFont();
    }
};

// After each Begin: the text at g_px. A popup or child window already carries its parent's scale.
void ScaleWindow() {
    const ImGuiWindow* window = ImGui::GetCurrentWindow();
    const float parents = window->FontWindowScaleParents > 0.0f ? window->FontWindowScaleParents : 1.0f;
    ImGui::SetWindowFontScale(g_px / (ImGui::GetFont()->FontSize * parents));
}

void Heading(const char* text) {
    ImGui::Spacing();
    ImGui::TextColored(kAccent, "%s", text);
    ImGui::Separator();
}

void About(const char* text) {
    if (text == nullptr || *text == '\0') return;
    ImGui::Indent(g_px * 1.7f);
    ImGui::PushStyleColor(ImGuiCol_Text, kMuted);
    ImGui::TextWrapped("%s", text);
    ImGui::PopStyleColor();
    ImGui::Unindent(g_px * 1.7f);
}

bool Toggle(const char* title, const char* about, bool& value) {
    const bool changed = ImGui::Checkbox(title, &value);
    About(about);
    return changed;
}

bool Choice(const char* title, const char* about, int& index, const std::vector<std::string>& items) {
    bool changed = false;
    ImGui::TextUnformatted(title);
    ImGui::SameLine(std::max(ImGui::GetCursorPosX(), g_px * 15.0f));
    ImGui::SetNextItemWidth(g_px * 11.0f);
    const std::string id = std::string("##") + title;
    if (ImGui::BeginCombo(id.c_str(), index >= 0 && index < static_cast<int>(items.size()) ? items[index].c_str() : "")) {
        for (int i = 0; i < static_cast<int>(items.size()); ++i) {
            if (ImGui::Selectable(items[i].c_str(), i == index)) {
                changed = i != index;
                index = i;
            }
            if (i == index) ImGui::SetItemDefaultFocus();
        }
        ImGui::EndCombo();
    }
    About(about);
    return changed;
}

void ExtraToggle(int which, const char* title, const char* about) {
    bool on = g_cheats.extra[which] != 0;
    ImGui::PushID(which);
    if (Toggle(title, about, on)) {
        g_cheats.extra[which] = on ? 1 : 0;
        CheatsChanged();
    }
    ImGui::PopID();
}

void ExtraAction(int which, const char* title, const char* about) {
    ImGui::PushID(which);
    ImGui::TextUnformatted(title);
    ImGui::SameLine(std::max(ImGui::GetCursorPosX(), g_px * 15.0f));
    if (ImGui::Button(T("Apply"))) {
        ++g_cheats.extra[which];
        CheatsChanged();
        Notify(T("Done: applied to your save in a moment."));
    }
    About(about);
    ImGui::PopID();
}

void DrawCheatsTab() {
    ImGui::PushStyleColor(ImGuiCol_Text, kWarning);
    ImGui::TextWrapped("%s", T("Cheats change your save as soon as the game saves. Back up your save first (a save state, "
                               "or a copy of the NAND folder). Off in LAN play."));
    ImGui::PopStyleColor();

    Heading(T("Main"));
    if (Toggle(T("Infinite HP"), T("Your character loses no HP in battle (player 1)."), g_cheats.hp)) CheatsChanged();
    if (Toggle(T("Infinite Basara"), T("Your BASARA gauge fills up as soon as it grows; a BASARA art still empties it."),
               g_cheats.basara)) {
        CheatsChanged();
    }
    if (Toggle(T("Infinite Sengoku Boost"),
               T("The ring around your portrait fills up as soon as it grows; a Sengoku Boost still runs its course and "
                 "empties it."),
               g_cheats.boost)) {
        CheatsChanged();
    }
    if (Toggle(T("Unlock All"),
               T("Opens every general, extra costume, Japan game destination and the whole gallery. What the game saves "
                 "stays open after you turn this off."),
               g_cheats.unlock)) {
        CheatsChanged();
    }
    if (Choice(T("Money"), nullptr, g_cheats.money, {T("Off"), T("Infinite"), T("Once")})) CheatsChanged();
    if (g_cheats.money != Cheats::kMoneyOff) {
        ImGui::Indent(g_px * 1.7f);
        ImGui::TextUnformatted(T("Money Amount"));
        ImGui::SameLine(std::max(ImGui::GetCursorPosX(), g_px * 13.3f));
        ImGui::SetNextItemWidth(g_px * 11.0f);
        if (ImGui::InputInt("##amount", &g_cheats.amount, 100000, 1000000)) {
            g_cheats.amount = std::clamp(g_cheats.amount, 0, static_cast<int>(Cheats::kMaxMoney));
            CheatsChanged();
        }
        if (g_cheats.money == Cheats::kMoneyOnce) {
            if (ImGui::Button(T("Set Money Now"))) {
                ++g_cheats.onceSeq;
                CheatsChanged();
                Notify(T("Money set."));
            }
        }
        ImGui::Unindent(g_px * 1.7f);
    }
    About(T("Infinite keeps the money at the amount, whatever you buy. Once sets it to the amount one time (Set Money "
            "Now, with your save loaded), then it goes down as you spend it."));

    Heading(T("More Cheats"));
    About(T("In place of the Gecko codes that change the game's code, which cannot run in this port."));
    ExtraToggle(CheatsExtra::kHpPlayer2, T("Infinite HP for Player 2"), T("Player 2 loses no HP in battle either (two-player mode)."));
    ExtraToggle(CheatsExtra::kKobanMax, T("Koban MAX"), T("The koban count jumps to 99,999 as soon as you pick one up."));
    ExtraToggle(CheatsExtra::kComboMax, T("Combo MAX"), T("The combo count jumps to 99,999 on a hit."));
    {
        int kokudaka = std::clamp<int>(g_cheats.extra[CheatsExtra::kKokudaka], 0, 4);
        if (Choice(T("Kokudaka from Kills"),
                   T("The kokudaka you earn by defeating enemies, multiplied, or straight to the most (99,999)."), kokudaka,
                   {T("Off"), "x2", "x5", "x10", "MAX"})) {
            g_cheats.extra[CheatsExtra::kKokudaka] = kokudaka;
            CheatsChanged();
        }
    }
    ExtraToggle(CheatsExtra::kKillsMax, T("Kill Count MAX (Experimental)"), T("Your kill count jumps to 9,999 on a kill."));
    ExtraToggle(CheatsExtra::kBoostNeverEnds, T("Boost / Drive Never Ends (Experimental)"),
                T("A Sengoku Boost or Sengoku Drive keeps running once it starts."));
    ExtraToggle(CheatsExtra::kGaugeKept, T("Boost / Drive Gauge Kept (Experimental)"),
                T("Using a Sengoku Boost or Sengoku Drive does not empty its gauge."));
    ExtraToggle(CheatsExtra::kDriveStocksMax, T("Sengoku Drive Stocks MAX (Experimental)"),
                T("The Sengoku Drive gauge fills all three stocks as soon as it passes one."));

    Heading(T("Player (Experimental)"));
    ExtraToggle(CheatsExtra::kAttackMax, T("Attack 9999"), T("Your character's attack in battle."));
    ExtraToggle(CheatsExtra::kDefenseMax, T("Defense 9999"), T("Your character's defense in battle."));
    ExtraToggle(CheatsExtra::kHighJump, T("High Jump"), T("Jump power 50: much higher jumps."));
    ExtraToggle(CheatsExtra::kBigCharacters, T("Big Character"), T("Your character drawn about 1.6 times as big."));
    ExtraToggle(CheatsExtra::kFastDash, T("Fast Dash"), T("Your character runs faster."));
    ExtraToggle(CheatsExtra::kHatena99, T("99 Hatena Boxes"), T("99 hatena boxes and samurai statues in battle."));

    Heading(T("Save Data Cheats"));
    ExtraToggle(CheatsExtra::kLottery999, T("Lottery: 999 Draws"), T("Keeps 999 BASARA lottery draws left."));
    ExtraAction(CheatsExtra::kMaxLevelsSeq, T("Max All Levels"),
                T("With your save loaded: every general to level 200 and EXP MAX. The save keeps it."));
    ExtraAction(CheatsExtra::kMaxWeaponsSeq, T("Max All Weapons"),
                T("With your save loaded: every weapon owned, level MAX, 6 gear slots and resource bonuses MAX. The save "
                  "keeps it."));
    About(T("Not possible yet: shop items and rebuying, lottery always Daikichi, local resource limits, Basara "
            "difficulty, no hit. Each needs the game's own code changed."));

    Heading(T("Gecko Codes (Experimental)"));
    if (Toggle(T("Gecko Codes"),
               T("Wii cheat codes for S3HJ08, as Dolphin runs them. Only codes that change the game's data work: codes that "
                 "change the game's code (04 lines into it, C2 ASM) can't run in this port."),
               g_geckoOn)) {
        Setting("pc", "gecko", g_geckoOn ? "true" : "false");
        GeckoChanged(false);
    }
    if (Clock::now() - g_geckoStatesAt > std::chrono::seconds(1)) {  // codes turned off while running (O)
        g_geckoStatesAt = Clock::now();
        if (!g_gecko.empty()) ApplyStates(Gecko::States());
    }
    if (g_gecko.empty()) About(T("No codes yet. Import a Dolphin S3HJ08.ini, a .txt code list or a .gct file, or paste codes."));
    ImGui::BeginDisabled(!g_geckoOn);
    for (int i = 0; i < static_cast<int>(g_gecko.size()); ++i) {
        GeckoCode& code = g_gecko[i];
        ImGui::PushID(1000 + i);
        ImGui::BeginDisabled(code.state != 'R' && !code.enabled);
        bool on = code.enabled;
        if (ImGui::Checkbox(code.name.empty() ? T("(no name)") : code.name.c_str(), &on)) {
            code.enabled = on;
            GeckoChanged();
        }
        ImGui::EndDisabled();
        ImGui::SameLine();
        const float removeW = ImGui::CalcTextSize(T("Remove")).x + ImGui::GetStyle().FramePadding.x * 2.0f;
        ImGui::SetCursorPosX(ImGui::GetCursorPosX() + std::max(0.0f, ImGui::GetContentRegionAvail().x - removeW));
        if (ImGui::SmallButton(T("Remove"))) g_geckoRemove = i;
        std::string state;
        switch (code.state) {
        case 'R': state = T("Changes the game's data: can run here."); break;
        case 'A': state = T("Can't run in this port: ") + code.detail; break;
        case 'O': state = T("Turned off while running: ") + code.detail; break;
        default: state = T("Invalid: ") + code.detail; break;
        }
        if (!code.notes.empty()) state = Trim(code.notes.front()) + "\n" + state;
        ImGui::Indent(g_px * 1.7f);
        ImGui::PushStyleColor(ImGuiCol_Text, code.state == 'R' ? kMuted : kWarning);
        ImGui::TextWrapped("%s", state.c_str());
        ImGui::PopStyleColor();
        ImGui::Unindent(g_px * 1.7f);
        ImGui::PopID();
    }
    ImGui::EndDisabled();
    if (ImGui::Button(T("Import File..."))) ChooseGeckoFile();
    ImGui::SameLine();
    if (ImGui::Button(T("Paste Codes"))) PasteGecko();
    ImGui::SameLine();
    if (ImGui::Button(T("Open Folder"))) OpenPath(GeckoPath().parent_path());

    if (g_geckoRemove >= 0 && !ImGui::IsPopupOpen("##geckoRemove")) ImGui::OpenPopup("##geckoRemove");
    if (ImGui::BeginPopupModal("##geckoRemove", nullptr, ImGuiWindowFlags_AlwaysAutoResize | ImGuiWindowFlags_NoTitleBar)) {
        ScaleWindow();
        const bool valid = g_geckoRemove >= 0 && g_geckoRemove < static_cast<int>(g_gecko.size());
        ImGui::TextUnformatted(T("Remove this code?"));
        if (valid) ImGui::TextColored(kAccent, "%s", g_gecko[g_geckoRemove].name.c_str());
        if (ImGui::Button(T("Remove")) && valid) {
            g_gecko.erase(g_gecko.begin() + g_geckoRemove);
            GeckoChanged();
            g_geckoRemove = -1;
            ImGui::CloseCurrentPopup();
        }
        ImGui::SameLine();
        if (ImGui::Button(T("Cancel")) || !valid) {
            g_geckoRemove = -1;
            ImGui::CloseCurrentPopup();
        }
        ImGui::EndPopup();
    }
}

void DrawStatesTab() {
    if (g_slotsDirty || Clock::now() - g_slotsAt > std::chrono::seconds(2) ||
        std::any_of(g_thumbReady.begin(), g_thumbReady.end(), [](const std::atomic<bool>& b) { return b.load(); })) {
        RefreshSlots();
    }
    ImGui::PushStyleColor(ImGuiCol_Text, kMuted);
    ImGui::TextWrapped("%s", T("(Experimental) A save state keeps the whole game at this moment. It is made or loaded at the "
                               "game's next frame, not during a loading screen or a movie. Your game save is backed up "
                               "before every load (States\\nand_backup); loading an older state and then saving in the game "
                               "replaces newer progress."));
    ImGui::PopStyleColor();
    ImGui::TextColored(kAccent, "%s", T("F1-F5: load slot 1-5    Shift+F1-F5: save to slot 1-5"));
    ImGui::Separator();
    const float thumbW = g_px * 8.0f;
    for (int slot = 1; slot <= kSlots; ++slot) {
        const SlotView& view = g_slots[slot];
        ImGui::PushID(slot);
        const ImVec2 start = ImGui::GetCursorScreenPos();
        const float thumbH = thumbW / (view.thumb != 0 ? view.thumbAspect : 16.0f / 9.0f);
        if (view.thumb != 0) {
            ImGui::Image(view.thumb, ImVec2(thumbW, thumbH));
        } else {
            ImGui::Dummy(ImVec2(thumbW, thumbW * 9.0f / 16.0f));
            ImGui::GetWindowDrawList()->AddRect(start, ImVec2(start.x + thumbW, start.y + thumbW * 9.0f / 16.0f),
                                                IM_COL32(110, 90, 90, 160), 4.0f);
        }
        ImGui::SameLine();
        ImGui::BeginGroup();
        const std::string title = std::string(T("Slot")) + " " + std::to_string(slot) + (view.name.empty() ? "" : "  -  " + view.name);
        ImGui::TextColored(view.used ? ImVec4(1, 1, 1, 1) : kMuted, "%s", title.c_str());
        ImGui::TextColored(kMuted, "%s", view.used ? view.info.c_str() : T("Empty"));
        if (ImGui::Button(T("Save"))) {
            if (view.used) {
                g_confirmSave = slot;
            } else {
                RequestState(kOpSave, slot);
            }
        }
        ImGui::SameLine();
        ImGui::BeginDisabled(!view.used);
        if (ImGui::Button(T("Load"))) g_confirmLoad = slot;
        ImGui::SameLine();
        if (ImGui::Button(T("Rename"))) {
            g_renameSlot = slot;
            std::snprintf(g_renameText, sizeof(g_renameText), "%s", view.name.c_str());
        }
        ImGui::EndDisabled();
        ImGui::EndGroup();
        ImGui::PopID();
        ImGui::Separator();
    }
    if (ImGui::Button(T("Open States Folder"))) OpenPath(SaveState_Dir());

    // The questions, as the app asks them.
    const auto popup = [](const char* id, int& slot, const std::string& title, const char* text, const char* action, auto&& run) {
        if (slot != 0 && !ImGui::IsPopupOpen(id)) ImGui::OpenPopup(id);
        if (!ImGui::BeginPopupModal(id, nullptr, ImGuiWindowFlags_AlwaysAutoResize | ImGuiWindowFlags_NoTitleBar)) return;
        ScaleWindow();
        ImGui::TextColored(kAccent, "%s", title.c_str());
        if (text != nullptr) {
            ImGui::PushTextWrapPos(g_px * 26.0f);
            ImGui::TextUnformatted(text);
            ImGui::PopTextWrapPos();
        }
        if (slot >= 1 && slot <= kSlots) ImGui::TextColored(kMuted, "%s", g_slots[slot].info.c_str());
        ImGui::SetItemDefaultFocus();
        if (ImGui::Button(action)) {
            run(slot);
            slot = 0;
            ImGui::CloseCurrentPopup();
        }
        ImGui::SameLine();
        if (ImGui::Button(T("Cancel")) || ImGui::IsKeyPressed(ImGuiKey_Escape)) {
            slot = 0;
            ImGui::CloseCurrentPopup();
        }
        ImGui::EndPopup();
    };
    popup("##overwrite", g_confirmSave, Format(T("Overwrite slot %d?"), g_confirmSave), nullptr, T("Save"),
          [](int slot) { RequestState(kOpSave, slot); });
    popup("##load", g_confirmLoad, Format(T("Load slot %d?"), g_confirmLoad),
          T("The game goes back to that moment. Progress since then is lost unless you save in the game first."), T("Load"),
          [](int slot) {
              RequestState(kOpLoad, slot);
              SetOpen(false);  // the game carries on from the loaded moment
          });

    if (g_renameSlot != 0 && !ImGui::IsPopupOpen("##rename")) ImGui::OpenPopup("##rename");
    if (ImGui::BeginPopupModal("##rename", nullptr, ImGuiWindowFlags_AlwaysAutoResize | ImGuiWindowFlags_NoTitleBar)) {
        ScaleWindow();
        ImGui::TextColored(kAccent, "%s", Format(T("Rename slot %d"), g_renameSlot).c_str());
        if (ImGui::IsWindowAppearing()) ImGui::SetKeyboardFocusHere();
        ImGui::SetNextItemWidth(g_px * 20.0f);
        const bool enter = ImGui::InputTextWithHint("##name", T("Name (optional)"), g_renameText, 41,
                                                    ImGuiInputTextFlags_EnterReturnsTrue);
        if (ImGui::Button(T("Save")) || enter) {
            const std::string name = Trim(g_renameText);
            std::error_code ec;
            if (name.empty()) {
                fs::remove(SlotFile(g_renameSlot, ".name"), ec);
            } else {
                WriteText(SlotFile(g_renameSlot, ".name"), name);
            }
            g_renameSlot = 0;
            g_slotsDirty = true;
            ImGui::CloseCurrentPopup();
        }
        ImGui::SameLine();
        if (ImGui::Button(T("Cancel"))) {
            g_renameSlot = 0;
            ImGui::CloseCurrentPopup();
        }
        ImGui::EndPopup();
    }
}

void DrawGameTab() {
    Heading(T("Pause"));
    if (Toggle(T("Pause While the Menu Is Open"), T("The game waits while this menu is open, as at the game's own pause."),
               g_pauseInMenu)) {
        Setting("pc", "pause_in_menu", g_pauseInMenu ? "true" : "false");
    }

    Heading(T("Display & Speed"));
    {
        std::vector<std::string> items;
        int index = 0;
        for (size_t i = 0; i < kFpsLimits.size(); ++i) {
            items.push_back(kFpsLimits[i] == 60 ? std::string(T("Off (60)")) : std::to_string(kFpsLimits[i]));
            if (kFpsLimits[i] == g_fpsLimit) index = static_cast<int>(i);
        }
        if (Choice(T("FPS Limit"), T("Fewer frames a second, evenly paced by the game itself; the game keeps its speed."), index,
                   items)) {
            g_fpsLimit = kFpsLimits[index];
            ApplyFpsLimit();
            Setting("pc", "fps_limit", std::to_string(g_fpsLimit));
        }
    }
    {
        std::vector<std::string> items;
        int index = 0;
        for (size_t i = 0; i < kSpeeds.size(); ++i) {
            items.push_back(std::to_string(kSpeeds[i]) + "%");
            if (kSpeeds[i] == g_speed) index = static_cast<int>(i);
        }
        if (Choice(T("Game Speed"), T("Battles and menus faster than normal; cutscenes keep their speed."), index, items)) {
            g_speed = kSpeeds[index];
            UtageSetGameSpeed(g_speed);
            Setting("pc", "game_speed", std::to_string(g_speed));
        }
    }
    {
        const float now = Cheats::CameraDistance();
        int index = 0;
        for (size_t i = 0; i < kDistances.size(); ++i) {
            if (kDistances[i] <= now + 0.01f) index = static_cast<int>(i);
        }
        if (Choice(T("Camera Distance"), T("The battle camera farther back (F7 closer, F8 farther)."), index,
                   {T("Default"), "1.5x", "2x"})) {
            Cheats::SetCameraDistance(kDistances[index]);
            char value[16];
            std::snprintf(value, sizeof(value), "%.1f", kDistances[index]);
            Setting("cheats", "camera_distance", value);
        }
    }
    {
        if (Choice(T("Top-Down Camera (Experimental)"),
                   T("The battle seen from above, as in Diablo; the stick still moves your character the way the screen shows."),
                   g_topLevel, {T("Off"), T("Low"), T("Medium"), T("High"), T("Custom")})) {
            ApplyTopCamera();
            Setting("pc", "topcam", std::to_string(g_topLevel));
        }
        if (g_topLevel == 4) {
            ImGui::Indent(g_px * 1.7f);
            ImGui::SetNextItemWidth(g_px * 14.0f);
            bool changed = ImGui::SliderInt(T("Angle"), &g_topPitch, 30, 85, "%d\xC2\xB0");
            ImGui::SetNextItemWidth(g_px * 14.0f);
            changed |= ImGui::SliderInt(T("Distance (m)"), &g_topMetres, 6, 30);
            if (changed) ApplyTopCamera();
            if (ImGui::IsItemDeactivatedAfterEdit() || (changed && !ImGui::IsMouseDown(ImGuiMouseButton_Left))) {
                Setting("pc", "topcam_angle", std::to_string(g_topPitch));
                Setting("pc", "topcam_distance", std::to_string(g_topMetres));
            }
            ImGui::Unindent(g_px * 1.7f);
        }
    }
    About(T("Graphics, resolution, controller buttons and audio: the F10 bar."));

    Heading(T("Screen Colours"));
    const bool plain = aurora_get_fsr() == 0;
    if (!plain) {
        // An upscaler draws the picture itself, without the colour pass (aurora gpu.cpp).
        ImGui::TextColored(kWarning, "%s", T("Upscaler Is On"));
        ImGui::SameLine();
        if (ImGui::SmallButton(T("Turn Off"))) {
            aurora_set_fsr(0);
            RuntimeConfigFile::SetFsr(aurora_get_fsr());
        }
        About(T("Screen Colours and Smooth Edges work with the upscaler (FSR / SGSR) off."));
    }
    ImGui::BeginDisabled(!plain);
    if (Choice(T("Screen Colours"),
               T("Brightness, contrast and saturation of the picture, as Shade Boost in AetherSX2. Natural is the game's own "
                 "colours; moving a slider below makes it Custom."),
               g_colorPreset, {T("Natural"), T("Bright"), T("Vivid"), T("Film"), T("Dim"), T("Custom")})) {
        if (g_colorPreset < kColorCustom) {
            for (size_t i = 0; i < g_colors.size(); ++i) g_colors[i] = kColorPresets[static_cast<size_t>(g_colorPreset)][i];
        }
        ApplyColors();
        SaveColors();
    }
    {
        const char* const names[] = {T("Brightness"), T("Contrast"), T("Saturation"), T("Gamma")};
        bool moved = false, released = false;
        ImGui::Indent(g_px * 1.7f);
        for (size_t i = 0; i < g_colors.size(); ++i) {
            ImGui::SetNextItemWidth(g_px * 14.0f);
            if (ImGui::SliderInt(names[i], &g_colors[i], 0, 100)) {
                g_colors[i] = (g_colors[i] + 2) / 5 * 5;  // steps of 5, as the app's sliders
                moved = true;
            }
            released |= ImGui::IsItemDeactivatedAfterEdit();
        }
        ImGui::Unindent(g_px * 1.7f);
        if (moved) {
            g_colorPreset = kColorCustom;
            ApplyColors();
        }
        if (released) SaveColors();
    }
    if (Toggle(T("Smooth Edges (FXAA)"), T("Smooths jagged edges, as Dolphin's FXAA. Costs a little GPU."), g_fxaa)) {
        ApplyColors();
        SaveColors();
    }
    ImGui::EndDisabled();

    Heading(T("Menu Language"));
    const char* const languages[] = {T("Auto"), "English", "Bahasa Indonesia"};
    for (int i = 0; i < 3; ++i) {
        if (i != 0) ImGui::SameLine();
        if (ImGui::RadioButton(languages[i], g_language == i) && g_language != i) {
            g_language = i;
            ResolveLanguage();
            Setting("pc", "language", std::to_string(i));
        }
    }

    Heading(T("Screenshots & Folders"));
    if (ImGui::Button(T("Screenshot (F12)"))) {
        SetOpen(false);  // the next frame, without this menu
        Screenshot();
    }
    ImGui::SameLine();
    if (ImGui::Button(T("Open Screenshots"))) OpenPath(ScreenshotDir());
    ImGui::SameLine();
    if (ImGui::Button(T("Open Data Folder"))) OpenPath(DataDir());
    ImGui::SameLine();
    if (ImGui::Button(T("Open Logs"))) OpenPath(DataDir() / "Logs");
    {
        const std::string where = Format(T("Settings (Config.toml), saves (NAND), save states, logs and screenshots are in %s"),
                                         PathText(DataDir()).c_str());
        About(where.c_str());
    }

    Heading(T("Report a Problem"));
    About(T("Zip the newest folder in Logs and send it with what happened, your CPU, GPU and Windows version."));
    if (ImGui::Button(T("Open Logs"))) OpenPath(DataDir() / "Logs");
    ImGui::SameLine();
    if (ImGui::Button(T("Telegram"))) SDL_OpenURL("https://t.me/deoexp");
    ImGui::SameLine();
    if (ImGui::Button(T("GitHub Issues"))) SDL_OpenURL("https://github.com/DeZer04/sb3utage-indo/issues");
}

void KeyRow(const char* what, const char* keys) {
    ImGui::TableNextRow();
    ImGui::TableSetColumnIndex(0);
    ImGui::TextUnformatted(what);
    ImGui::TableSetColumnIndex(1);
    ImGui::TextColored(kMuted, "%s", keys);
}

void DrawControlsTab() {
    Heading(T("Keyboard"));
    if (ImGui::BeginTable("##keys", 2, ImGuiTableFlags_SizingStretchProp)) {
        KeyRow(T("Move"), "W A S D");
        KeyRow(T("Camera"), "I J K L");
        KeyRow(T("Attack"), "C / Ctrl");
        KeyRow(T("Skill"), "V");
        KeyRow("BASARA", "X / Space");
        KeyRow(T("Jump"), "Z / Shift");
        KeyRow(T("Guard"), "Q");
        KeyRow(T("Skill 3"), "E");
        KeyRow("Boost / Ougi", "1 / 3");
        KeyRow("START / SELECT", "Enter, Esc / Tab, -");
        KeyRow(T("D-pad"), T("Arrow keys"));
        KeyRow(T("This menu"), "F9");
        KeyRow(T("Load state 1-5"), "F1 - F5");
        KeyRow(T("Save state 1-5"), "Shift + F1 - F5");
        KeyRow(T("Pause / resume"), "F6 / Pause");
        KeyRow(T("Battle camera closer / farther"), "F7 / F8");
        KeyRow(T("Settings bar (graphics, buttons, audio)"), "F10");
        KeyRow(T("Fullscreen / window"), "F11 / Alt+Enter");
        KeyRow("Screenshot", "F12");
        KeyRow(T("Sound off / on"), "\\");
        ImGui::EndTable();
    }
    Heading(T("Gamepad"));
    if (ImGui::BeginTable("##pad", 2, ImGuiTableFlags_SizingStretchProp)) {
        KeyRow(T("This menu"), T("Guide button, or press both sticks"));
        ImGui::EndTable();
    }
    About(T("In this menu: D-pad or stick to move, A to choose, B to close, LB / RB for the tabs."));
    About(T("Keys and buttons can be changed in F10 > Controller settings."));
}

void DrawMenu() {
    const ImGuiViewport* viewport = ImGui::GetMainViewport();
    const ImVec2 size(std::min(viewport->Size.x * 0.94f, g_px * 44.0f), viewport->Size.y * 0.88f);
    ImGui::SetNextWindowPos(ImVec2(viewport->Pos.x + viewport->Size.x * 0.5f, viewport->Pos.y + viewport->Size.y * 0.5f),
                            ImGuiCond_Always, ImVec2(0.5f, 0.5f));
    ImGui::SetNextWindowSize(size, ImGuiCond_Always);
    if (g_focusMenu) {
        ImGui::SetNextWindowFocus();
        g_focusMenu = false;
    }
    MenuStyle style;
    bool open = true;
    const std::string title = std::string(T("Menu")) + "  -  SB3:Utage###SB3UtagePcMenu";
    if (ImGui::Begin(title.c_str(), &open,
                     ImGuiWindowFlags_NoCollapse | ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoResize |
                         ImGuiWindowFlags_NoMove)) {
        ScaleWindow();
        // The state of the game, Resume and Quit.
        if (g_paused.load()) {
            ImGui::TextColored(kGood, "%s", T("Game paused"));
        } else if (PauseWanted()) {
            ImGui::TextColored(kWarning, "%s", T("Pausing at the next frame..."));
        } else {
            ImGui::TextColored(kMuted, "%s", T("Game running"));
        }
        if (const int on = CheatsOn(); on > 0) {
            ImGui::SameLine();
            ImGui::TextColored(kWarning, "   %s", Format(T("%d cheats on"), on).c_str());
        }
        ImGui::SameLine();
        const ImGuiStyle& look = ImGui::GetStyle();
        const float closeW = ImGui::CalcTextSize(T("Resume Game")).x + ImGui::CalcTextSize(T("Quit Game")).x +
                             look.FramePadding.x * 4.0f + look.ItemSpacing.x;
        ImGui::SetCursorPosX(ImGui::GetCursorPosX() + std::max(0.0f, ImGui::GetContentRegionAvail().x - closeW));
        if (ImGui::Button(T("Resume Game"))) open = false;
        ImGui::SameLine();
        if (ImGui::Button(T("Quit Game"))) g_confirmQuit = true;

        // LB / RB change the tab, B closes the menu (a gamepad; ImGui's own navigation does the rest).
        const bool popup = ImGui::IsPopupOpen("", ImGuiPopupFlags_AnyPopupId);
        if (ImGui::IsWindowFocused(ImGuiFocusedFlags_RootAndChildWindows) && !popup) {
            if (ImGui::IsKeyPressed(ImGuiKey_GamepadL1, false)) g_selectTab = (g_tab + 3) % 4;
            if (ImGui::IsKeyPressed(ImGuiKey_GamepadR1, false)) g_selectTab = (g_tab + 1) % 4;
            if (ImGui::IsKeyPressed(ImGuiKey_GamepadFaceRight, false)) open = false;
        }
        if (ImGui::BeginTabBar("##tabs")) {
            const char* const tabs[] = {T("Cheats"), T("Save States"), T("Game"), T("Controls")};
            for (int i = 0; i < 4; ++i) {
                const std::string label = std::string(tabs[i]) + "###tab" + std::to_string(i);
                const ImGuiTabItemFlags flags = g_selectTab == i ? ImGuiTabItemFlags_SetSelected : ImGuiTabItemFlags_None;
                if (!ImGui::BeginTabItem(label.c_str(), nullptr, flags)) continue;
                g_tab = i;
                if (ImGui::BeginChild("##body", ImVec2(0, 0), ImGuiChildFlags_NavFlattened)) {
                    ImGui::PushTextWrapPos(0.0f);
                    switch (i) {
                    case 0: DrawCheatsTab(); break;
                    case 1: DrawStatesTab(); break;
                    case 2: DrawGameTab(); break;
                    default: DrawControlsTab(); break;
                    }
                    ImGui::PopTextWrapPos();
                }
                ImGui::EndChild();
                ImGui::EndTabItem();
            }
            g_selectTab = -1;
            ImGui::EndTabBar();
        }

        if (g_confirmQuit && !ImGui::IsPopupOpen("##quit")) ImGui::OpenPopup("##quit");
        if (ImGui::BeginPopupModal("##quit", nullptr, ImGuiWindowFlags_AlwaysAutoResize | ImGuiWindowFlags_NoTitleBar)) {
            ScaleWindow();
            ImGui::TextUnformatted(T("Quit the game? Progress since your last save is lost."));
            if (ImGui::Button(T("Quit"))) ExitForAuroraWindowClose();
            ImGui::SameLine();
            if (ImGui::Button(T("Cancel"))) {
                g_confirmQuit = false;
                ImGui::CloseCurrentPopup();
            }
            ImGui::EndPopup();
        }
    }
    ImGui::End();
    if (!open) SetOpen(false);
}

constexpr ImGuiWindowFlags kBadgeFlags = ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_AlwaysAutoResize |
                                         ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoFocusOnAppearing |
                                         ImGuiWindowFlags_NoNav | ImGuiWindowFlags_NoMove;

// A small Menu button in the corner while the mouse moves (the pointer hides itself after a few seconds).
void DrawCornerButton() {
    if (g_open.load() || Clock::now() - g_lastMouse > std::chrono::seconds(4)) return;
    const ImGuiViewport* viewport = ImGui::GetMainViewport();
    ImGui::SetNextWindowPos(ImVec2(viewport->Pos.x + viewport->Size.x - g_px * 0.6f, viewport->Pos.y + g_px * 2.4f),
                            ImGuiCond_Always, ImVec2(1.0f, 0.0f));
    ImGui::SetNextWindowBgAlpha(0.55f);
    MenuStyle style;
    if (ImGui::Begin("##SB3UtageMenuButton", nullptr, kBadgeFlags)) {
        ScaleWindow();
        if (ImGui::Button(T("Menu (F9)"))) SetOpen(true);
    }
    ImGui::End();
}

void DrawPausedBadge() {
    if (!g_paused.load() || g_open.load()) return;
    const ImGuiViewport* viewport = ImGui::GetMainViewport();
    ImGui::SetNextWindowPos(ImVec2(viewport->Pos.x + viewport->Size.x * 0.5f, viewport->Pos.y + g_px * 2.4f),
                            ImGuiCond_Always, ImVec2(0.5f, 0.0f));
    ImGui::SetNextWindowBgAlpha(0.7f);
    MenuStyle style;
    if (ImGui::Begin("##SB3UtagePaused", nullptr, kBadgeFlags | ImGuiWindowFlags_NoInputs)) {
        ScaleWindow();
        ImGui::TextColored(kWarning, "%s", T("PAUSED - F6 or Pause to resume"));
    }
    ImGui::End();
}

void DrawNotices() {
    const auto now = Clock::now();
    g_notices.erase(std::remove_if(g_notices.begin(), g_notices.end(), [&](const Notice& n) { return n.until < now; }),
                    g_notices.end());
    if (g_notices.empty()) return;
    // On the foreground list: over the menu, which has the focus and would cover a window of their own.
    const ImGuiViewport* viewport = ImGui::GetMainViewport();
    static ImFont* const s_font = MenuFont();
    ImFont* font = s_font != nullptr ? s_font : ImGui::GetFont();
    const float size = g_px;
    const float pad = g_px * 0.6f, gap = g_px * 0.3f;
    float height = pad;
    float width = 0.0f;
    for (const Notice& notice : g_notices) {
        const ImVec2 text = font->CalcTextSizeA(size, FLT_MAX, 0.0f, notice.text.c_str());
        width = std::max(width, text.x);
        height += text.y + gap;
    }
    height += pad - gap;
    width += pad * 2.0f;
    ImDrawList* list = ImGui::GetForegroundDrawList();
    const ImVec2 min(viewport->Pos.x + (viewport->Size.x - width) * 0.5f, viewport->Pos.y + viewport->Size.y - g_px * 1.5f - height);
    list->AddRectFilled(min, ImVec2(min.x + width, min.y + height), IM_COL32(20, 14, 16, 215), g_px * 0.4f);
    float y = min.y + pad;
    for (const Notice& notice : g_notices) {
        list->AddText(font, size, ImVec2(min.x + pad, y), IM_COL32(245, 240, 235, 255), notice.text.c_str());
        y += font->CalcTextSizeA(size, FLT_MAX, 0.0f, notice.text.c_str()).y + gap;
    }
}

bool AnyPadButtonHeld() {
    int count = 0;
    SDL_JoystickID* ids = SDL_GetGamepads(&count);
    bool held = false;
    for (int i = 0; ids != nullptr && i < count && !held; ++i) {
        SDL_Gamepad* pad = SDL_GetGamepadFromID(ids[i]);
        for (int b = 0; pad != nullptr && b < SDL_GAMEPAD_BUTTON_COUNT && !held; ++b) {
            held = SDL_GetGamepadButton(pad, static_cast<SDL_GamepadButton>(b));
        }
    }
    SDL_free(ids);
    return held;
}

void TogglePause() {
    const bool on = !g_userPause.load();
    g_userPause.store(on);
    RT_LOGF(RT_TAG_RUNTIME, "pc menu: pause %s\n", on ? "on" : "off");
}

// PC test driver (BASARA_PCMENU_REQ=<file>, as savestate.cpp's BASARA_STATE_REQ): each line of the file, read and
// deleted a few times a second, is put through SDL's event queue as the player's own input would come:
//   key F9 | key shift+F1 | key escape   a key pressed and let go
//   click X Y                            the left button at window pixel X, Y (the pointer moves there first)
//   move X Y                             the pointer only
//   wheel DY                             the mouse wheel (negative: down)
//   text WORDS                           typed text (a name box)
//   pad guide                            a gamepad's Guide button (the event alone)
//   vpad attach | vbtn NAME 1|0          an SDL virtual gamepad (seen as a real one by ImGui and the game), its
//                                        buttons by SDL name (a, b, guide, dpdown, leftshoulder...) pressed or let go
//   geckofile PATH                       a Gecko code file, as the Import File dialog hands one over
SDL_Joystick* g_testPad = nullptr;  // the driver's virtual gamepad

SDL_WindowID GameWindowId() {
    int count = 0;
    SDL_Window** windows = SDL_GetWindows(&count);
    const SDL_WindowID id = windows != nullptr && count > 0 ? SDL_GetWindowID(windows[0]) : 0;
    SDL_free(windows);
    return id;
}

void PushKey(SDL_Scancode code, SDL_Keymod mod) {
    SDL_Event e{};
    e.type = SDL_EVENT_KEY_DOWN;
    e.key.windowID = GameWindowId();
    e.key.scancode = code;
    e.key.key = SDL_GetKeyFromScancode(code, mod, false);
    e.key.mod = mod;
    e.key.down = true;
    SDL_PushEvent(&e);
    e.type = SDL_EVENT_KEY_UP;
    e.key.down = false;
    SDL_PushEvent(&e);
}

void PushMouse(float x, float y, bool click) {
    SDL_Event e{};
    e.type = SDL_EVENT_MOUSE_MOTION;
    e.motion.windowID = GameWindowId();
    e.motion.x = x;
    e.motion.y = y;
    SDL_PushEvent(&e);
    if (!click) return;
    SDL_Event b{};
    b.type = SDL_EVENT_MOUSE_BUTTON_DOWN;
    b.button.windowID = e.motion.windowID;
    b.button.button = SDL_BUTTON_LEFT;
    b.button.down = true;
    b.button.clicks = 1;
    b.button.x = x;
    b.button.y = y;
    SDL_PushEvent(&b);
    b.type = SDL_EVENT_MOUSE_BUTTON_UP;
    b.button.down = false;
    SDL_PushEvent(&b);
}

void PollTestDriver() {
    static const char* const s_file = std::getenv("BASARA_PCMENU_REQ");
    static uint32_t s_frame = 0;
    static float s_clickX = -1.0f, s_clickY = -1.0f;
    if (s_file == nullptr || *s_file == '\0' || ++s_frame % 10u != 0) return;
    if (s_clickX >= 0.0f) {
        PushMouse(s_clickX, s_clickY, true);
        s_clickX = -1.0f;
        return;
    }
    const fs::path path = fs::u8path(s_file);
    const std::string text = ReadText(path, 4096);
    if (text.empty()) return;
    std::error_code ec;
    fs::remove(path, ec);
    for (const std::string& raw : SplitLines(text)) {
        const std::string original = Trim(raw);
        const std::string line = Lower(original);
        if (line.empty()) continue;
        RT_LOGF(RT_TAG_RUNTIME, "pc menu test: %s\n", original.c_str());
        float x = 0.0f, y = 0.0f;
        if (line.rfind("text ", 0) == 0) {
            SDL_Event e{};
            e.type = SDL_EVENT_TEXT_INPUT;
            e.text.windowID = GameWindowId();
            static std::string s_text;
            s_text = original.substr(5);
            e.text.text = s_text.c_str();
            SDL_PushEvent(&e);
        } else if (line.rfind("geckofile ", 0) == 0) {
            std::lock_guard<std::mutex> lock(g_dialogMutex);
            g_dialogDone = true;
            g_dialogFile = original.substr(10);
        } else if (std::sscanf(line.c_str(), "wheel %f", &y) == 1) {
            SDL_Event e{};
            e.type = SDL_EVENT_MOUSE_WHEEL;
            e.wheel.windowID = GameWindowId();
            e.wheel.y = y;
            SDL_PushEvent(&e);
        } else if (line.rfind("key ", 0) == 0) {
            std::string name = line.substr(4);
            SDL_Keymod mod = SDL_KMOD_NONE;
            if (name.rfind("shift+", 0) == 0) {
                mod = SDL_KMOD_LSHIFT;
                name = name.substr(6);
            }
            const SDL_Scancode code = SDL_GetScancodeFromName(name.c_str());
            if (code != SDL_SCANCODE_UNKNOWN) PushKey(code, mod);
        } else if (std::sscanf(line.c_str(), "click %f %f", &x, &y) == 2) {
            PushMouse(x, y, false);
            s_clickX = x;
            s_clickY = y;
        } else if (std::sscanf(line.c_str(), "move %f %f", &x, &y) == 2) {
            PushMouse(x, y, false);
        } else if (line == "vpad attach") {
            static SDL_Joystick* s_virtual = nullptr;
            if (s_virtual == nullptr) {
                SDL_VirtualJoystickDesc desc;
                SDL_INIT_INTERFACE(&desc);
                desc.type = SDL_JOYSTICK_TYPE_GAMEPAD;
                desc.naxes = SDL_GAMEPAD_AXIS_COUNT;
                desc.nbuttons = SDL_GAMEPAD_BUTTON_COUNT;
                desc.name = "SB3Utage test pad";
                s_virtual = SDL_OpenJoystick(SDL_AttachVirtualJoystick(&desc));
                g_testPad = s_virtual;
            }
        } else if (line.rfind("vbtn ", 0) == 0 && g_testPad != nullptr) {
            char name[32] = {};
            int down = 0;
            if (std::sscanf(line.c_str(), "vbtn %31s %d", name, &down) == 2) {
                const SDL_GamepadButton button = SDL_GetGamepadButtonFromString(name);
                if (button != SDL_GAMEPAD_BUTTON_INVALID) SDL_SetJoystickVirtualButton(g_testPad, button, down != 0);
            }
        } else if (line == "pad guide") {
            SDL_Event e{};
            e.type = SDL_EVENT_GAMEPAD_BUTTON_DOWN;
            e.gbutton.button = SDL_GAMEPAD_BUTTON_GUIDE;
            e.gbutton.down = true;
            SDL_PushEvent(&e);
        }
    }
}

} // namespace

// --- The runtime's calls ---------------------------------------------------------------------------------------------

void FrameHead(CpuContext*) {
    Load();
    if (!PauseWanted()) return;
    if (!Available()) {  // LAN: the players' games must stay together
        g_userPause.store(false);
        return;
    }
    // A save or load waiting for this frame head goes first (savestate.cpp, right after this).
    if (SaveState_NeedsFrameHead()) return;
    g_paused.store(true);
    RT_LOGF(RT_TAG_RUNTIME, "pc menu: game held at its frame head\n");
    auto last = Clock::now();
    const auto skip = [&last] {
        const auto now = Clock::now();
        HostSuspend::AddPausedNanoseconds(
            static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(now - last).count()));
        last = now;
    };
    while (PauseWanted() && Available() && !SaveState_NeedsFrameHead()) {
        // The window's events (the menu's input, closing the window) and the menu over the last picture.
        UpdateAuroraAndProcessEvents();
        if (g_auroraFrameActive.load(std::memory_order_acquire)) {
            AuroraPresentLastDisplayCopy();  // the picture the game stopped on, not the cleared EFB
            settings_overlay::Draw();
            VI_HLE_PresentFrame(/*presentedXfb=*/false, /*paceToRetrace=*/false);
        }
        skip();
        std::this_thread::sleep_for(std::chrono::milliseconds(14));
        skip();
    }
    g_paused.store(false);
    RT_LOGF(RT_TAG_RUNTIME, "pc menu: game goes on\n");
}

void HandleEvent(const SDL_Event& event) {
    if (event.type == SDL_EVENT_MOUSE_MOTION || event.type == SDL_EVENT_MOUSE_BUTTON_DOWN) g_lastMouse = Clock::now();
    if (!Available() || settings_overlay::StartupScreenVisible()) return;
    const bool typing = ImGui::GetCurrentContext() != nullptr && ImGui::GetIO().WantTextInput;
    if (event.type == SDL_EVENT_KEY_DOWN && !event.key.repeat && !typing) {
        const SDL_Scancode key = event.key.scancode;
        if (key >= SDL_SCANCODE_F1 && key <= SDL_SCANCODE_F5) {
            const int slot = static_cast<int>(key - SDL_SCANCODE_F1) + 1;
            RequestState((event.key.mod & SDL_KMOD_SHIFT) != 0 ? kOpSave : kOpLoad, slot);
        } else if (key == SDL_SCANCODE_F9) {
            SetOpen(!g_open.load());
        } else if (key == SDL_SCANCODE_F6 || key == SDL_SCANCODE_PAUSE) {
            TogglePause();
        } else if (key == SDL_SCANCODE_F12) {
            Screenshot();
        } else if (key == SDL_SCANCODE_ESCAPE && g_open.load() &&
                   !(ImGui::GetCurrentContext() != nullptr && ImGui::IsPopupOpen("", ImGuiPopupFlags_AnyPopupId))) {
            SetOpen(false);
        }
    }
    if (event.type == SDL_EVENT_GAMEPAD_BUTTON_DOWN) {
        const auto button = static_cast<SDL_GamepadButton>(event.gbutton.button);
        if (button == SDL_GAMEPAD_BUTTON_GUIDE) {
            SetOpen(!g_open.load());
        } else if (button == SDL_GAMEPAD_BUTTON_LEFT_STICK || button == SDL_GAMEPAD_BUTTON_RIGHT_STICK) {
            SDL_Gamepad* pad = SDL_GetGamepadFromID(event.gbutton.which);
            const auto other = button == SDL_GAMEPAD_BUTTON_LEFT_STICK ? SDL_GAMEPAD_BUTTON_RIGHT_STICK : SDL_GAMEPAD_BUTTON_LEFT_STICK;
            if (pad != nullptr && SDL_GetGamepadButton(pad, other)) SetOpen(!g_open.load());
        }
    }
}

void Draw() {
    Load();
    if (!Available()) {
        if (g_open.load()) SetOpen(false);
        return;
    }
    PollStateResult();
    PollGeckoFile();
    PollTestDriver();
    ImGuiIO& io = ImGui::GetIO();
    // The arrow keys, Enter and Space move through the menu while it is open (the game's controls are off then).
    if (g_open.load()) {
        io.ConfigFlags |= ImGuiConfigFlags_NavEnableKeyboard;
    } else {
        io.ConfigFlags &= ~ImGuiConfigFlags_NavEnableKeyboard;
    }
    g_px = std::clamp(std::min(io.DisplaySize.x, io.DisplaySize.y) / 42.0f, 15.0f, 30.0f);
    if (io.DisplaySize.x > 0.0f && io.DisplaySize.y > 0.0f) g_windowAspect = io.DisplaySize.x / io.DisplaySize.y;
    if (!settings_overlay::StartupScreenVisible()) {
        DrawPausedBadge();
        DrawCornerButton();
        if (g_open.load()) DrawMenu();
    }
    DrawNotices();
}

bool BlocksGameInput() {
    if (g_open.load()) return true;
    if (g_releaseWait) g_releaseWait = AnyPadButtonHeld();
    return g_releaseWait;
}

bool WantsCursor() {
    return g_open.load();
}

void Open() {
    if (Available()) SetOpen(true);
}

} // namespace PcMenu

#endif
