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
void PostNotice(const std::string&, double) {}
const char* Text(const char* english) { return english; }
} // namespace PcMenu

#else

#include "aurora_events.h"
#include "cheats.h"
#include "cheats_extra.h"
#include "coop_lan.h"
#include "gecko.h"
#include "hle_stubs.h"
#include "host_suspend.h"
#include "keybinds.h"
#include "netplay/net_relay.h"
#include "netplay/net_socket.h"
#include "netplay_compat.h"
#include "netplay_lobby.h"
#include "netplay_session.h"
#include "netplay_start.h"
#include "virtual_remote.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "settings_overlay.h"
#include "utage_talk_box.h"

#include <aurora/aurora.h>
#include <aurora/gfx.h>
#include <aurora/imgui.h>
#include <dolphin/pad.h>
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
int UtageRosterTakeNotice();  // hle/utage_roster.cpp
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
#if defined(MKW_PGO_GENERATE) && defined(_WIN32)
// pgo_dump_win.cpp: the PGO recorder of the testers' instrumented build.
std::filesystem::path PgoDumpDirectory();
bool PgoDumpNow(unsigned* dumps);
#endif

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
#ifdef _WIN32
    _putenv_s("SB3UTAGE_LANG_NOW", g_indonesian ? "id" : "en");  // for the texts the game side draws (AppInIndonesian)
#endif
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
        {"Cheats change your save as soon as the game saves. Back up your save first (a save state, or a copy of "
         "the NAND folder). Off in co-op.",
         "Cheat mengubah save begitu game menyimpan. Backup save dulu (save state, atau salin folder NAND). Mati saat "
         "mabar."},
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
        // A refused load (StateRefused; the Android app's StateMessage.java, the same sentences)
        {"This state was made with another app version while %s was fighting, so it can't be loaded.",
         "State ini dibuat dengan versi aplikasi lain saat bertarung dengan %s, jadi tidak bisa dimuat."},
        {"This state was made with a newer app version. Update the app first.",
         "State ini dibuat dengan versi aplikasi yang lebih baru. Perbarui aplikasinya dulu."},
        {"This state needs %s. Install the character and turn it on in the Mods tab, then try again.",
         "State ini memerlukan %s. Pasang dan nyalakan karakternya di tab Mod, lalu coba lagi."},
        {"This state was made with another version of %s, so it can't be loaded.",
         "State ini dibuat dengan versi %s yang lain, jadi tidak bisa dimuat."},
        {"This state was made with another patch or other mods, so it can't be loaded.",
         "State ini dibuat dengan patch atau mod lain, jadi tidak bisa dimuat."},
        {"The state can't be loaded.", "State tidak bisa dimuat."},
        {"an extra character", "karakter tambahan"},
        // The extra characters' data (RosterNotice; the Android app's GameActivity.showRosterNotice)
        {"The extra characters' data was damaged. A copy was kept, and the last good data is used.",
         "Data karakter tambahan rusak. Salinannya disimpan, dan data terakhir yang masih baik dipakai."},
        {"The extra characters' data can't be read, so the game can't be saved yet. Close the game and open it again.",
         "Data karakter tambahan tidak bisa dibaca, jadi permainan belum bisa disimpan. Tutup game lalu buka lagi."},
        {"Open States Folder", "Buka Folder State"},
        // Co-op (DrawCoopTab, DrawCoopSession; netplay_ui.cpp's line at the top)
        {"Co-op", "Mabar"},
        {"Play over the internet: one makes a room, the other types its code or picks it from the list. PC with PC, or PC "
         "with the Android app (experimental).",
         "Main lewat internet: satu orang membuat room, yang lain mengetik kodenya atau memilihnya dari daftar. PC dengan "
         "PC, atau PC dengan aplikasi Android (eksperimental)."},
        {"Make Room", "Buat Room"},
        {"You are player 1. Your save is played, and the progress stays in your save.",
         "Kamu jadi pemain 1. Save-mu yang dimainkan, dan progresnya tersimpan di save-mu."},
        {"Private Room", "Room Privat"},
        {"Only players you send the room code to.", "Hanya pemain yang kamu kirimi kode room."},
        {"Public Room", "Room Publik"},
        {"Shown in the room list, for anyone who looks for a friend to play with. You can remove a player.",
         "Tampil di daftar room, untuk siapa saja yang mencari teman main. Kamu bisa mengeluarkan pemain."},
        {"In the list others see your name, your patch and your mods, nothing else.",
         "Di daftar, orang lain hanya melihat nama, patch, dan mod-mu."},
        {"Shown in the room list", "Tampil di daftar room"},
        {"Players who look for a room see yours. You can send the code too. Waiting for player 2...",
         "Pemain yang mencari room bisa melihat room-mu. Kodenya juga bisa dikirim. Menunggu pemain 2..."},
        {"Remove Player", "Keluarkan"},
        {"Remove %s?", "Keluarkan %s?"},
        {"They leave the room and can't come back to it.", "Pemain ini keluar dari room dan tidak bisa masuk lagi."},
        {"Or join a public room", "Atau masuk room publik"},
        {"Looking for rooms...", "Mencari room..."},
        {"The co-op server doesn't answer. Check the internet connection.",
         "Server mabar tidak menjawab. Cek koneksi internet."},
        {"Nobody has a public room open right now. Open one yourself: Public Room, above.",
         "Belum ada room publik yang terbuka. Buat sendiri: Room Publik, di atas."},
        {"%d more rooms", "%d room lagi"},
        {"%d rooms run another version, or a phone without \"Play with a PC (experimental)\".",
         "%d room memakai versi lain, atau HP yang belum menyalakan \"Main dengan PC (uji coba)\"."},
        {"Ready to play", "Siap main"},
        {"Other game files", "File game berbeda"},
        {"Patch %s", "Patch %s"},
        {"just opened", "baru dibuka"},
        {"open for %d min", "dibuka %d menit lalu"},
        {"Player 1 removed you from the room.", "Kamu dikeluarkan dari room oleh pemain 1."},
        {"The other player sees it, and in a public room everyone who looks at the list. Don't use your real name.",
         "Pemain lain melihat nama ini. Di room publik, semua yang membuka daftar juga melihatnya. Jangan pakai nama asli."},
        {"Join a Room", "Gabung Room"},
        {"Join", "Gabung"},
        {"You are player 2, on player 1's save. Your own save is not changed.",
         "Kamu jadi pemain 2 di save milik pemain 1. Save-mu sendiri tidak berubah."},
        {"Paste", "Tempel"},
        {"The code has 6 letters and digits.", "Kodenya terdiri dari 6 huruf dan angka."},
        {"With an Android phone", "Dengan HP Android"},
        {"On the phone, in the game: menu > Co-op > Advanced, turn on \"Play with a PC (experimental)\". Without it the "
         "phone and the PC refuse each other. Then use Host a Room or Join a Room there.",
         "Di HP, saat game berjalan: menu > Mabar > Lanjutan, nyalakan \"Main dengan PC (uji coba)\". Tanpa itu HP dan "
         "PC saling menolak. Setelah itu pakai Buat Room atau Gabung Room di sana."},
        {"Both devices need the same game file, the same translation patch and the same mods.",
         "Kedua perangkat harus memakai file game, patch terjemahan, dan mod yang sama."},
        {"This PC", "PC ini"},
        {"Translation patch: %s", "Patch terjemahan: %s"},
        {"Mods: %s", "Mod: %s"},
        {"none", "tidak ada"},
        {"Your name in the room", "Namamu di room"},
        {"The game is still loading...", "Game masih dimuat..."},
        {"Making a room on the co-op server...", "Membuat room di server mabar..."},
        {"Room code", "Kode room"},
        {"Copy Code", "Salin Kode"},
        {"Code copied.", "Kode disalin."},
        {"Send this code to player 2. Waiting for player 2...", "Kirim kode ini ke pemain 2. Menunggu pemain 2..."},
        {"Player 2: %s  (%u ms)", "Pemain 2: %s  (%u ms)"},
        {"Player 2: %s", "Pemain 2: %s"},
        {"Press Start: both games start again, together, with your save.",
         "Tekan Mulai: kedua game dimulai ulang bersama-sama dengan save-mu."},
        {"Start", "Mulai"},
        {"Close Room", "Tutup Room"},
        {"Leave", "Keluar"},
        {"Back", "Kembali"},
        {"%s could not join.", "%s tidak bisa gabung."},
        {"Joining room %s...", "Masuk ke room %s..."},
        {"In %s's room. Waiting for player 1 to start...", "Di room %s. Menunggu pemain 1 memulai..."},
        {"Starting co-op...", "Memulai mabar..."},
        {"The game starts again by itself.", "Game akan dimulai ulang sendiri."},
        {"Sending your save to player 2...", "Mengirim save-mu ke pemain 2..."},
        {"Getting player 1's save...", "Mengambil save pemain 1..."},
        {"Can't play co-op", "Tidak bisa mabar"},
        {"The other player has app version %s, this one %s. On the phone, turn on \"Play with a PC (experimental)\" (Co-op > "
         "Advanced).",
         "Versi aplikasi pemain lain %s, yang ini %s. Di HP, nyalakan \"Main dengan PC (uji coba)\" (Mabar > Lanjutan)."},
        {"The other player's version of the game can't play with this one (%s; this one %s). Use the versions that belong "
         "together.",
         "Versi game pemain lain tidak bisa main dengan yang ini (%s; yang ini %s). Pakai versi yang cocok."},
        {"The other player uses another game file (%s; this one %s).",
         "Pemain lain memakai file game yang berbeda (%s; yang ini %s)."},
        {"The other player uses patch %s, this one %s. Use the same patch and version on both.",
         "Pemain lain memakai patch %s, yang ini %s. Pakai patch dan versi yang sama di keduanya."},
        {"The other player's mods: %s. This one's: %s. Use the same mods, in the same order, on both.",
         "Mod pemain lain: %s. Mod di sini: %s. Pakai mod yang sama, dengan urutan yang sama, di keduanya."},
        {"The other player uses another game file. Both need the same Japanese one (S3HJ08).",
         "Pemain lain memakai file game yang berbeda. Keduanya butuh file game Jepang yang sama (S3HJ08)."},
        {"Player 1 plays without mods: turn yours off in the launcher's Mods tab, then join again.",
         "Pemain 1 main tanpa mod: matikan mod-mu di tab Mod launcher, lalu gabung lagi."},
        {"Player 1's mods, the top one first: %s. Turn on exactly these, in this order, in the launcher's Mods tab, then join "
         "again.",
         "Mod pemain 1, dari yang paling atas: %s. Nyalakan persis yang ini, urutannya juga, di tab Mod launcher, lalu "
         "gabung lagi."},
        {"The game files differ between the two (another or changed copy of the game, or of the patch).",
         "File game keduanya berbeda (salinan game atau patch yang lain atau sudah diubah)."},
        {"The two are set up differently.", "Pengaturan keduanya berbeda."},
        {"No room has that code. Check the code with player 1.",
         "Tidak ada room dengan kode itu. Cek lagi kodenya dengan pemain 1."},
        {"That room is full.", "Room itu sudah penuh."},
        {"That room has already started.", "Room itu sudah dimulai."},
        {"Player 1's phone has not turned on \"Play with a PC (experimental)\" (Co-op > Advanced). Turn it on there, make a "
         "new room, and try its code.",
         "HP pemain 1 belum menyalakan \"Main dengan PC (uji coba)\" (Mabar > Lanjutan). Nyalakan di sana, buat room "
         "baru, lalu coba kodenya."},
        {"Player 1 has a version of the game that can't play with this one. Use the versions that belong together.",
         "Versi game pemain 1 tidak bisa main dengan yang ini. Pakai versi yang cocok."},
        {"The patch, the mods or the game file differ from player 1's. Compare them with what is shown here.",
         "Patch, mod, atau file game berbeda dengan pemain 1. Bandingkan dengan yang tampil di sini."},
        {"Too many tries. Wait a minute and try again.", "Terlalu banyak percobaan. Tunggu sebentar, lalu coba lagi."},
        {"The co-op server needs a newer version of the game.", "Server mabar butuh versi game yang lebih baru."},
        {"The co-op server is full. Try again later.", "Server mabar sedang penuh. Coba lagi nanti."},
        {"Can't reach the co-op server. Check the internet connection.",
         "Tidak bisa menghubungi server mabar. Cek koneksi internet."},
        {"The room didn't answer.", "Room tidak menjawab."},
        {"The co-op server refused the request.", "Server mabar menolak permintaan."},
        {"Lost the connection to the room.", "Koneksi ke room terputus."},
        {"Player 1 closed the room.", "Pemain 1 menutup room."},
        {"This PC's disk is almost full. Free up some space, then try again.",
         "Penyimpanan PC ini hampir penuh. Kosongkan sedikit ruang, lalu coba lagi."},
        {"A player didn't answer. Try starting again.", "Ada pemain yang tidak menjawab. Coba mulai lagi."},
        {"The save is too big to send.", "Save terlalu besar untuk dikirim."},
        {"Couldn't open a network socket.", "Tidak bisa membuka koneksi jaringan."},
        {"Could not start co-op on this PC.", "Mabar tidak bisa dimulai di PC ini."},
        {"Room %s: waiting for player 2 (F9)", "Room %s: menunggu pemain 2 (F9)"},
        {"Room %s: %s is in. F9 to start", "Room %s: %s sudah masuk. F9 untuk mulai"},
        {"Room %s: waiting for player 1 (F9)", "Room %s: menunggu pemain 1 (F9)"},
        {"%s joined the room.", "%s masuk ke room."},
        {"You are player %d. Playing with %s.", "Kamu pemain %d. Main bareng %s."},
        {"Ping %u ms, input delay %u frames", "Ping %u ms, jeda input %u frame"},
        {"In step: both games are the same so far (frame %u).", "Sinkron: sejauh ini kedua game sama (frame %u)."},
        {"Out of sync since frame %u: the two games are not the same any more. Leave co-op and send the logs of both "
         "devices.",
         "Tidak sinkron sejak frame %u: kedua game sudah tidak sama. Keluar dari mabar dan kirim log dari kedua "
         "perangkat."},
        {"Cheats, save states, pause and game speed are off in co-op.",
         "Cheat, save state, jeda, dan kecepatan game mati saat mabar."},
        {"Leave Co-op", "Keluar Mabar"},
        {"Leave co-op? The game starts again on its own, and co-op ends for the other player too.",
         "Keluar dari mabar? Game dimulai ulang sendiri, dan mabar juga berakhir untuk pemain lain."},
        {"Back to the Game", "Kembali ke Game"},
        {"Co-op: player %d left. Back to your own game in a moment.",
         "Mabar: pemain %d keluar. Sebentar lagi kembali ke game-mu sendiri."},
        {"Co-op: lost the connection to player %d. Back to your own game in a moment.",
         "Mabar: koneksi ke pemain %d terputus. Sebentar lagi kembali ke game-mu sendiri."},
        {"Co-op: out of sync (frame %u). Leave, and send the logs of both devices.",
         "Mabar: tidak sinkron (frame %u). Keluar, lalu kirim log dari kedua perangkat."},
        {"P%d  -  waiting for player %d...", "P%d  -  menunggu pemain %d..."},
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
        {"Talk Box with 2 Players", "Kotak dialog saat 2 pemain"},
        {"Hides the talk box (face, name and text) in battles with 2 players; the voices still play. Mission announcements "
         "stay. In co-op the host's choice counts on both devices, from the start of the session.",
         "Menyembunyikan kotak dialog (wajah, nama, dan teks) di battle 2 pemain; suaranya tetap terdengar. Pengumuman misi "
         "tetap muncul. Saat mabar, pilihan host berlaku di kedua perangkat, sejak sesi dimulai."},
        {"Show", "Tampil"},
        {"Hide", "Sembunyikan"},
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
        {"PGO Recorder", "Perekam PGO"},
        {"This test build records which parts of the game's code run (a PGO profile), so it runs slower than normal. "
         "Play long sessions; the recording is saved every minute and when the game closes. Zip the pgo folder and send it back.",
         "Build uji ini merekam bagian kode game yang berjalan (profil PGO), jadi lebih lambat dari biasa. "
         "Main lama dalam satu sesi; rekaman disimpan tiap menit dan saat game ditutup. Zip folder pgo lalu kirim balik."},
        {"Open PGO Folder", "Buka Folder PGO"},
        {"Save Recording Now", "Simpan Rekaman Sekarang"},
        {"Recording saved (%u writes this session).", "Rekaman tersimpan (%u kali di sesi ini)."},
        {"The recording could not be saved.", "Rekaman tidak bisa disimpan."},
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
        {"Buttons and keys are changed at the top of this tab or in the launcher's Kontrol tab. A gamepad map set here "
         "takes the place of the button list in F10 > Controller settings.",
         "Tombol gamepad dan keyboard diubah di bagian atas tab ini atau di tab Kontrol pada launcher. Peta gamepad "
         "yang diatur di sini menggantikan daftar tombol di F10 > Controller settings."},
        {"All Secret Arts in Battle", "Semua Jurus Rahasia saat Battle"},
        {"On from the start. The game's own characters carry every Secret Art they have learned into battle, as "
         "the extra characters do. Hold L1 and press R2 for the next one; the touch button and the D-pad option "
         "work too. The battle display shows only the ones already learned. In Tag Mode, the one who is fighting "
         "switches. It works for every character with two or three Secret Arts. Tadakatsu switches once the form "
         "he is in has ended. Off: L1+R2 uses the Secret Art, as in the original game. In co-op, player 1's "
         "choice counts on both phones. Takes effect the next time the game starts.",
         "Menyala dari awal. Karakter bawaan game membawa semua jurus rahasia yang sudah dipelajari ke battle, "
         "seperti karakter tambahan. Tahan L1 lalu tekan R2 untuk yang berikutnya; tombol sentuh dan opsi D-pad "
         "juga bisa dipakai. Tampilan battle hanya menunjukkan yang sudah dipelajari. Di Tag Mode, yang berganti "
         "adalah karakter yang sedang bertarung. Berlaku untuk semua karakter yang punya dua atau tiga jurus "
         "rahasia. Tadakatsu baru berganti setelah wujudnya yang sedang aktif selesai. Mati: L1+R2 mengeluarkan "
         "jurus rahasia, seperti di game aslinya. Saat Mabar, pilihan pemain 1 berlaku di kedua HP. Berlaku saat "
         "game dijalankan berikutnya."},
        {"Switch Secret Arts with the D-Pad", "Ganti Jurus Rahasia dengan D-pad"},
        {"For the new characters, in battle: right or up on the gamepad's D-pad picks the next Secret Art, left "
         "or down the one before. The D-pad does not walk then, so move with the stick. Menus keep the D-pad. "
         "L1+R2 works either way.",
         "Untuk karakter baru, saat bertarung: kanan atau atas di D-pad gamepad memilih jurus rahasia "
         "berikutnya, kiri atau bawah memilih yang sebelumnya. D-pad tidak dipakai untuk berjalan selama itu, "
         "jadi bergeraklah dengan stik. Di menu, D-pad tetap seperti biasa. L1+R2 tetap bisa dipakai."},
        {"Next Ougi (new characters)", "Ougi berikutnya (karakter baru)"},
        {"All Keys", "Semua Tombol"},
        {"Not on the gamepad", "Tidak di gamepad"},
        {"A (bottom)", "A (bawah)"},
        {"Cross (bottom)", "Silang (bawah)"},
        {"B (bottom)", "B (bawah)"},
        {"B (right)", "B (kanan)"},
        {"Circle (right)", "Lingkaran (kanan)"},
        {"A (right)", "A (kanan)"},
        {"X (left)", "X (kiri)"},
        {"Square (left)", "Kotak (kiri)"},
        {"Y (left)", "Y (kiri)"},
        {"Y (top)", "Y (atas)"},
        {"Triangle (top)", "Segitiga (atas)"},
        {"X (top)", "X (atas)"},
        {"LS (press)", "LS (tekan)"},
        {"RS (press)", "RS (tekan)"},
        {"Left stick press", "Tekan stik kiri"},
        {"Right stick press", "Tekan stik kanan"},
        {"D-pad Up", "D-pad Atas"},
        {"D-pad Down", "D-pad Bawah"},
        {"D-pad Left", "D-pad Kiri"},
        {"D-pad Right", "D-pad Kanan"},
        {"No input in 5 seconds: nothing changed.", "Tidak ada input dalam 5 detik: tidak ada yang berubah."},
        {"Gamepad and keyboard, as the game reads them.", "Gamepad dan keyboard, seperti dibaca game."},
        {"No gamepad for this player: the keyboard only.", "Pemain ini tidak punya gamepad: hanya keyboard."},
        {"Players", "Pemain"},
        {"The keyboard always plays player 1. Choose which gamepad plays each player; the choice is kept.",
         "Keyboard selalu untuk pemain 1. Pilih gamepad untuk tiap pemain; pilihan ini disimpan."},
        {"None", "Tidak ada"},
        {"Player %d", "Pemain %d"},
        {"Player 1", "Pemain 1"},
        {"Player 2", "Pemain 2"},
        {"No gamepad connected.", "Tidak ada gamepad yang tersambung."},
        {"Player 1's gamepad: %s layout (button names below).", "Gamepad pemain 1: tata letak %s (nama tombol di bawah)."},
        {"Presets", "Preset"},
        {"Xbox (PC default)", "Xbox (bawaan PC)"},
        {"PlayStation (as on the PS3)", "PlayStation (seperti di PS3)"},
        {"Nintendo style (A/B swapped)", "Gaya Nintendo (A/B ditukar)"},
        {"Keyboard default", "Keyboard bawaan"},
        {"Xbox: guard on LT, boost on LB, as the PC game has always played. PlayStation: guard on L1, boost on L2, as SB3 "
         "on the PS3 and the Android app. Nintendo: A and B where the labels on an Xbox pad say.",
         "Xbox: guard di LT, boost di LB, seperti versi PC selama ini. PlayStation: guard di L1, boost di L2, seperti SB3 "
         "di PS3 dan aplikasi Android. Nintendo: A dan B sesuai tulisan di stik Xbox."},
        {"Name", "Nama"},
        {"Save as Preset", "Simpan sebagai Preset"},
        {"Preset \"%s\" saved.", "Preset \"%s\" tersimpan."},
        {"Preset \"%s\" loaded.", "Preset \"%s\" dimuat."},
        {"Buttons", "Tombol"},
        {"Change, then press the gamepad button or the key within 5 seconds (Esc cancels a key). X clears, R puts back "
         "the default.",
         "Ubah, lalu tekan tombol gamepad atau tombol keyboard dalam 5 detik (Esc membatalkan). X mengosongkan, R "
         "mengembalikan bawaan."},
        {"%s and %s both use %s.", "%s dan %s sama-sama memakai %s."},
        {"Gamepad: the PC layout (Xbox). Changing a button saves your own map.",
         "Gamepad: tata letak PC (Xbox). Mengubah satu tombol menyimpan peta milikmu sendiri."},
        {"Classic", "Classic"},
        {"Press a key...", "Tekan tombol keyboard..."},
        {"Change", "Ubah"},
        {"Press a gamepad button...", "Tekan tombol gamepad..."},
        {"L Stick Up", "Stik Kiri ke Atas"},
        {"L Stick Down", "Stik Kiri ke Bawah"},
        {"L Stick Left", "Stik Kiri ke Kiri"},
        {"L Stick Right", "Stik Kiri ke Kanan"},
        {"R Stick Up", "Stik Kanan ke Atas"},
        {"R Stick Down", "Stik Kanan ke Bawah"},
        {"R Stick Left", "Stik Kanan ke Kiri"},
        {"R Stick Right", "Stik Kanan ke Kanan"},
        {"(stick, below)", "(stik, di bawah)"},
        {"Reset All Gamepad Buttons", "Reset Semua Tombol Gamepad"},
        {"Reset All Keys", "Reset Semua Tombol Keyboard"},
        {"Sticks", "Stik"},
        {"Left stick (move)", "Stik kiri (gerak)"},
        {"Right stick (camera)", "Stik kanan (kamera)"},
        {"Gamepad stick", "Stik gamepad"},
        {"Left stick", "Stik kiri"},
        {"Right stick", "Stik kanan"},
        {"Deadzone", "Deadzone"},
        {"Sensitivity", "Sensitivitas"},
        {"Invert X", "Balik X"},
        {"Invert Y", "Balik Y"},
        {"Invert Y (camera up/down)", "Balik Y (kamera atas/bawah)"},
        {"Test", "Tes"},
        {"Boost / Drive", "Boost / Drive"},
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

// PostNotice's, from other threads (live_preview.cpp's watcher, the game thread): Draw shows them.
std::mutex g_postedMutex;
std::vector<std::pair<std::string, double>> g_posted;

void TakePostedNotices() {
    std::vector<std::pair<std::string, double>> posted;
    {
        std::lock_guard lock(g_postedMutex);
        posted.swap(g_posted);
    }
    for (const auto& [text, seconds] : posted) Notify(text, seconds);
}

// What the game says about the extra characters' data, once each time: bit 0 it was damaged and put right, bit 1 a save was refused.
void RosterNotice() {
    const int notice = UtageRosterTakeNotice();
    if ((notice & 1) != 0) {
        Notify(T("The extra characters' data was damaged. A copy was kept, and the last good data is used."), 8.0);
    }
    if ((notice & 2) != 0) {
        Notify(T("The extra characters' data can't be read, so the game can't be saved yet. Close the game and open it again."), 8.0);
    }
}

// --- State of the menu ---------------------------------------------------------------------------------------------

std::atomic<bool> g_open{false};
std::atomic<bool> g_userPause{false};  // F6 / Pause: held without the menu
std::atomic<bool> g_paused{false};     // the game is held at its frame head now
bool g_pauseInMenu = true;             // [pc] pause_in_menu
bool g_focusMenu = false;              // give the menu the keyboard and gamepad focus once
bool g_releaseWait = false;            // the game's controls stay off until the gamepad buttons are let go
constexpr int kTabs = 5, kTabCoop = 4;
int g_tab = 0;
int g_selectTab = -1;
float g_px = 18.0f;  // the menu's text height in pixels, from the window's size
Clock::time_point g_lastMouse{};
bool g_loaded = false;

bool Available() { return Cheats::Available(); }
std::atomic<bool> g_coopLoading{false};  // Co-op opened before the game has its file table: it must go on to get there
bool PauseWanted() { return g_userPause.load() || (g_open.load() && g_pauseInMenu && !g_coopLoading.load()); }

void CancelCaptureOnClose();

void SetOpen(bool open) {
    if (g_open.exchange(open) == open) return;
    if (!open) CancelCaptureOnClose();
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

// BASARA_MOD_NAMES (the launcher's GameSetup): "id<tab>name" a line. A name may have any letters: not the ANSI page.
std::string ModNames() {
#if defined(_WIN32)
    const wchar_t* names = _wgetenv(L"BASARA_MOD_NAMES");
    if (names == nullptr) return {};
    const auto utf8 = fs::path(names).u8string();
    return std::string(utf8.begin(), utf8.end());
#else
    const char* names = std::getenv("BASARA_MOD_NAMES");
    return names != nullptr ? names : "";
#endif
}

int g_stateOp = 0;  // the running request, for its result: "failed" doesn't say of what

// The shown name of the extra character a refused load speaks of ("<mod id>/<character id>" in `detail`), never the key: the
// mod's name without a "(where from)" at its end.
std::string StateCharacter(const std::string& detail) {
    const auto inKey = [](char c) { return (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-'; };
    for (size_t bar = detail.find('/'); bar != std::string::npos; bar = detail.find('/', bar + 1)) {
        size_t from = bar;
        while (from > 0 && inKey(detail[from - 1])) --from;
        if (from == bar || bar + 1 >= detail.size() || !inKey(detail[bar + 1])) continue;
        const std::string id = detail.substr(from, bar - from);
        for (const std::string& line : SplitLines(ModNames())) {
            const size_t tab = line.find('\t');
            if (tab == std::string::npos || line.compare(0, tab, id) != 0) continue;
            std::string name = line.substr(tab + 1);
            const size_t open = name.rfind(" (");
            if (open != std::string::npos && open > 0 && name.back() == ')') name.resize(open);
            if (!name.empty() && name != id) return name;
        }
        break;
    }
    return T("an extra character");
}

// The sentence for a load the game refused; code: the fourth part of its answer (hle/utage_roster_state.inc, CarryCheck).
std::string StateRefused(const std::string& detail, const std::string& code) {
    if (code == "roster-old" || code == "roster-app") {
        return Format(T("This state was made with another app version while %s was fighting, so it can't be loaded."), StateCharacter(detail).c_str());
    }
    if (code == "roster-newer") return T("This state was made with a newer app version. Update the app first.");
    if (code == "roster-missing") {
        return Format(T("This state needs %s. Install the character and turn it on in the Mods tab, then try again."), StateCharacter(detail).c_str());
    }
    if (code == "roster-version") {
        return Format(T("This state was made with another version of %s, so it can't be loaded."), StateCharacter(detail).c_str());
    }
    // Compared before the characters (hle/savestate.cpp), so also after a mod was updated, switched off or removed.
    if (detail.rfind("the state belongs to patch ", 0) == 0) {
        return T("This state was made with another patch or other mods, so it can't be loaded.");
    }
    return T("The state can't be loaded.");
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
    g_stateOp = op;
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
    std::vector<std::string> part;  // kind, slot, detail, code (hle/savestate.cpp, SaveState_TakeResult)
    size_t pos = 0;
    while (part.size() < 4) {
        const size_t bar = result.find('|', pos);
        part.push_back(result.substr(pos, bar == std::string::npos ? std::string::npos : bar - pos));
        if (bar == std::string::npos) break;
        pos = bar + 1;
    }
    part.resize(4);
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
        } else if (g_stateOp == kOpLoad) {
            Notify(StateRefused(part[2], part[3]), 6.0);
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
bool g_ownOugi = false;  // [video] own_ougi as saved: read at the next start (utage_own_ougi.inc)
bool g_dpadSwitch = false;  // the D-pad picks the extra characters' Secret Art in battle (virtual_remote.cpp)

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

void LoadCoop(const std::string& name);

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

    g_ownOugi = FindConfigValue<bool>(document, "video", "own_ougi").value_or(false);
    g_dpadSwitch = FindConfigValue<bool>(document, "pc", "dpad_switch").value_or(false);
    if (g_dpadSwitch) VirtualRemote::SetDpadSwitch(true);  // off: BASARA_DPAD_SWITCH of a test stays

    LoadCoop(FindConfigValue<std::string>(document, "pc", "player_name").value_or(std::string()));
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
                               "or a copy of the NAND folder). Off in co-op."));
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
        int hidden = UtageTalkBox::Chosen() ? 1 : 0;
        if (Choice(T("Talk Box with 2 Players"),
                   T("Hides the talk box (face, name and text) in battles with 2 players; the voices still play. Mission announcements "
                     "stay. In co-op the host's choice counts on both devices, from the start of the session."),
                   hidden, {T("Show"), T("Hide")})) {
            UtageTalkBox::SetHidden(hidden == 1);
            Setting("video", "hide_talk_2p", hidden == 1 ? "true" : "false");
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
#if defined(MKW_PGO_GENERATE) && defined(_WIN32)
    Heading(T("PGO Recorder"));
    About(T("This test build records which parts of the game's code run (a PGO profile), so it runs slower than normal. "
            "Play long sessions; the recording is saved every minute and when the game closes. Zip the pgo folder and send it back."));
    if (ImGui::Button(T("Open PGO Folder"))) OpenPath(PgoDumpDirectory());
    ImGui::SameLine();
    if (ImGui::Button(T("Save Recording Now"))) {
        unsigned dumps = 0;
        Notify(PgoDumpNow(&dumps) ? Format(T("Recording saved (%u writes this session)."), dumps)
                                  : std::string(T("The recording could not be saved.")));
    }
#endif
}

// --- Controls (controller mapping) -----------------------------------------------------------------------------------
// The Classic Controller the game reads, set from a gamepad and the keyboard. The gamepad's buttons are gamepad_map
// (VirtualRemote::SetGamepadMap, SDL names, as the Android app's Gamepad Buttons writes it, plus lstick= / rstick=), the
// keys Keybinds' [keyboard] table, the sticks [input] left_stick_* / right_stick_*. The launcher's Kontrol tab writes
// the same; custom presets live in <data>\controller_presets.txt ("name<TAB>gamepad_map<TAB>keys"), shared with it.

struct ClassicInput {
    const char* key;   // gamepad_map key
    const char* name;  // as on the Classic Controller
    const char* what;  // what it does in Utage (English, T())
    int keyAction;     // Keybinds::Action
};
// gamepad_map's buttons in VirtualRemote's order (home is left out: the game never gets HOME here).
const ClassicInput kInputs[] = {
    {"a", "A", "BASARA", Keybinds::kA},          {"b", "B", "Jump", Keybinds::kB},
    {"x", "X", "Skill", Keybinds::kX},           {"y", "Y", "Attack", Keybinds::kY},
    {"l", "L", "Guard", Keybinds::kL},           {"r", "R", "Skill 3", Keybinds::kR},
    {"zl", "ZL", "Boost / Drive", Keybinds::kZL}, {"zr", "ZR", "Ougi", Keybinds::kZR},
    {"plus", "+", "START", Keybinds::kPlus},     {"minus", "-", "SELECT", Keybinds::kMinus},
    {"up", "D-pad Up", "", Keybinds::kUp},       {"down", "D-pad Down", "", Keybinds::kDown},
    {"left", "D-pad Left", "", Keybinds::kLeft}, {"right", "D-pad Right", "", Keybinds::kRight},
};
constexpr int kInputCount = static_cast<int>(sizeof(kInputs) / sizeof(kInputs[0]));
// The keyboard's stick keys (keyboard only: a gamepad's sticks are whole sticks).
const std::pair<int, const char*> kStickKeys[] = {
    {Keybinds::kLStickUp, "L Stick Up"},       {Keybinds::kLStickDown, "L Stick Down"},
    {Keybinds::kLStickLeft, "L Stick Left"},   {Keybinds::kLStickRight, "L Stick Right"},
    {Keybinds::kRStickUp, "R Stick Up"},       {Keybinds::kRStickDown, "R Stick Down"},
    {Keybinds::kRStickLeft, "R Stick Left"},   {Keybinds::kRStickRight, "R Stick Right"},
};
// keybinds.cpp's defaults, for one row's Reset.
const char* DefaultKeys(int action) {
    static const char* const kKeys[Keybinds::kActionCount] = {
        "Up", "Down", "Left", "Right", "X,Space", "Z,Left Shift", "V", "C,Left Ctrl", "Q", "E", "1", "3",
        "Return,Escape", "-,Tab", "H", "W", "S", "A", "D", "I", "K", "J", "L",
    };
    return action >= 0 && action < Keybinds::kActionCount ? kKeys[action] : "";
}

// The presets: the PC layout (no map: aurora's PAD, A right), the PS3 one (as SB3 on the PS3 and the Android app's
// default: guard on L1, boost on L2) and the Nintendo one (A/B where the Xbox labels have them).
const char* const kPresetXbox = "a=b,b=a,x=y,y=x,l=lefttrigger,r=righttrigger,zl=leftshoulder,zr=rightshoulder,"
                                "plus=start,minus=back,home=guide,up=dpup,down=dpdown,left=dpleft,right=dpright";
const char* const kPresetPlayStation = "a=b,b=a,x=y,y=x,l=leftshoulder,r=rightshoulder,zl=lefttrigger,zr=righttrigger,"
                                       "plus=start,minus=back,home=guide,up=dpup,down=dpdown,left=dpleft,right=dpright";
const char* const kPresetNintendo = "a=a,b=b,x=x,y=y,l=leftshoulder,r=rightshoulder,zl=lefttrigger,zr=righttrigger,"
                                    "plus=start,minus=back,home=guide,up=dpup,down=dpdown,left=dpleft,right=dpright";

struct PadMap {
    std::array<std::string, kInputCount> source;  // SDL name, "" = not on the gamepad
    std::string home = "guide";
    int stick[2] = {0, 1};                         // 0 left, 1 right, -1 none
};

PadMap ParsePadMap(const std::string& text) {
    PadMap map;
    const std::string use = text.empty() ? kPresetXbox : text;
    for (const std::string& entry : SplitLines([&] {
             std::string lines = use;
             std::replace(lines.begin(), lines.end(), ',', '\n');
             return lines;
         }())) {
        const size_t eq = entry.find('=');
        if (eq == std::string::npos) continue;
        const std::string key = Trim(std::string_view(entry).substr(0, eq));
        const std::string value = Trim(std::string_view(entry).substr(eq + 1));
        if (key == "lstick" || key == "rstick") {
            map.stick[key == "lstick" ? 0 : 1] = value == "leftstick" ? 0 : value == "rightstick" ? 1 : -1;
        } else if (key == "home") {
            map.home = value;
        } else {
            for (int i = 0; i < kInputCount; ++i) {
                if (key == kInputs[i].key) map.source[static_cast<size_t>(i)] = value;
            }
        }
    }
    if (!text.empty()) {  // a map names every button it has; the rest are not on the gamepad
        for (int i = 0; i < kInputCount; ++i) {
            if (use.find(std::string(kInputs[i].key) + "=") == std::string::npos) map.source[static_cast<size_t>(i)].clear();
        }
    }
    return map;
}

std::string FormatPadMap(const PadMap& map) {
    std::string out;
    for (int i = 0; i < kInputCount; ++i) {
        const std::string& source = map.source[static_cast<size_t>(i)];
        if (source.empty()) continue;
        if (!out.empty()) out += ',';
        out += std::string(kInputs[i].key) + "=" + source;
    }
    if (!map.home.empty()) out += (out.empty() ? "" : ",") + std::string("home=") + map.home;
    static const char* const kStickNames[] = {"leftstick", "rightstick"};
    for (int s = 0; s < 2; ++s) {
        if (map.stick[s] == s) continue;
        out += std::string(out.empty() ? "" : ",") + (s == 0 ? "lstick=" : "rstick=") +
               (map.stick[s] < 0 ? "none" : kStickNames[map.stick[s]]);
    }
    return out.empty() ? "none=none" : out;  // "" would be the default layout
}

PadMap g_padMap;
bool g_padMapCustom = false;  // gamepad_map set (else the PC layout through aurora's PAD)
int g_capPad = -1, g_capKey = -1;  // a row waiting for a gamepad button / a key
Clock::time_point g_capUntil{};
std::vector<bool> g_capKeysHeld;  // keys down when the capture began
int g_capKeyEvent = 0;  // a key-down event seen during a key capture (a tap shorter than a frame)
uint64_t g_capPadsHeld = 0;      // gamepad buttons (bits) and triggers (bits 40/41) down when it began
bool g_navWaitRelease = false;   // ImGui's gamepad navigation back once the bound button is let go
int g_controlsPlayer = 0;        // the test view's player
char g_presetName[48] = {};
std::vector<std::pair<std::string, std::string>> g_customPresets;  // name, "map<TAB>keys"
bool g_controlsLoaded = false;

fs::path PresetsPath() { return DataDir() / "controller_presets.txt"; }

void LoadControls() {
    if (g_controlsLoaded) return;
    g_controlsLoaded = true;
    const std::string text = RuntimeConfigFile::GamepadMap();
    g_padMapCustom = !text.empty();
    g_padMap = ParsePadMap(text);
    g_customPresets.clear();
    for (const std::string& line : SplitLines(ReadText(PresetsPath()))) {
        const size_t tab = line.find('\t');
        if (tab == std::string::npos || tab == 0) continue;
        g_customPresets.emplace_back(line.substr(0, tab), Trim(std::string_view(line).substr(tab + 1)));
    }
}

void ApplyPadMap() {
    const std::string text = g_padMapCustom ? FormatPadMap(g_padMap) : std::string();
    VirtualRemote::SetGamepadMap(text.c_str());
    Setting("input", "gamepad_map", RuntimeConfigFile::FormatString(text));
}

void SetKeys(int action, const std::string& names) {
    std::vector<SDL_Scancode> codes;
    std::string list = names;
    std::replace(list.begin(), list.end(), ',', '\n');
    for (const std::string& name : SplitLines(list)) {
        const SDL_Scancode code = SDL_GetScancodeFromName(Trim(name).c_str());
        if (code != SDL_SCANCODE_UNKNOWN) codes.push_back(code);
    }
    for (int slot = 0; slot < Keybinds::kKeysPerAction; ++slot) {
        Keybinds::Bind(action, slot, slot < static_cast<int>(codes.size()) ? static_cast<int>(codes[slot]) : 0);
    }
}

// "classic_a=X,Space;..." for a preset: every action's keys by Keybinds' names.
std::string KeysText() {
    std::string out;
    for (int action = 0; action < Keybinds::kActionCount; ++action) {
        std::string names;
        for (int slot = 0; slot < Keybinds::kKeysPerAction; ++slot) {
            const std::string name = Keybinds::KeyName(action, slot);
            if (name.empty() || name == "None") continue;
            if (!names.empty()) names += ',';
            names += name;
        }
        out += std::to_string(action) + "=" + names + ";";
    }
    return out;
}

void ApplyKeysText(const std::string& text) {
    std::string list = text;
    std::replace(list.begin(), list.end(), ';', '\n');
    for (const std::string& entry : SplitLines(list)) {
        const size_t eq = entry.find('=');
        if (eq == std::string::npos) continue;
        const int action = std::atoi(entry.substr(0, eq).c_str());
        if (action >= 0 && action < Keybinds::kActionCount) SetKeys(action, entry.substr(eq + 1));
    }
}

void SavePresets() {
    std::string out;
    for (const auto& [name, data] : g_customPresets) out += name + "\t" + data + "\n";
    WriteText(PresetsPath(), out);
}

enum class PadStyle { Xbox, PlayStation, Nintendo };

SDL_Gamepad* PlayerPad(int player) {
    const s32 index = PADGetIndexForPort(static_cast<u32>(player));
    return index >= 0 ? PADGetSDLGamepadForIndex(static_cast<u32>(index)) : nullptr;
}

PadStyle StyleOf(SDL_Gamepad* pad) {
    switch (pad != nullptr ? SDL_GetGamepadType(pad) : SDL_GAMEPAD_TYPE_UNKNOWN) {
    case SDL_GAMEPAD_TYPE_PS3:
    case SDL_GAMEPAD_TYPE_PS4:
    case SDL_GAMEPAD_TYPE_PS5: return PadStyle::PlayStation;
    case SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_PRO:
    case SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_LEFT:
    case SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_RIGHT:
    case SDL_GAMEPAD_TYPE_NINTENDO_SWITCH_JOYCON_PAIR: return PadStyle::Nintendo;
    default: return PadStyle::Xbox;
    }
}

// A gamepad input's name as this pad's maker prints it (the SDL name for anything else).
std::string SourceLabel(const std::string& source, PadStyle style) {
    if (source.empty()) return T("Not on the gamepad");
    const bool ps = style == PadStyle::PlayStation, nin = style == PadStyle::Nintendo;
    static const std::unordered_map<std::string, std::array<const char*, 3>> kNames = {
        // Xbox, PlayStation, Nintendo
        {"a", {"A (bottom)", "Cross (bottom)", "B (bottom)"}},
        {"b", {"B (right)", "Circle (right)", "A (right)"}},
        {"x", {"X (left)", "Square (left)", "Y (left)"}},
        {"y", {"Y (top)", "Triangle (top)", "X (top)"}},
        {"leftshoulder", {"LB", "L1", "L"}},
        {"rightshoulder", {"RB", "R1", "R"}},
        {"lefttrigger", {"LT", "L2", "ZL"}},
        {"righttrigger", {"RT", "R2", "ZR"}},
        {"back", {"View / Back", "Share / Create", "-"}},
        {"start", {"Menu / Start", "Options", "+"}},
        {"guide", {"Xbox", "PS", "Home"}},
        {"leftstick", {"LS (press)", "L3", "Left stick press"}},
        {"rightstick", {"RS (press)", "R3", "Right stick press"}},
        {"dpup", {"D-pad Up", "D-pad Up", "D-pad Up"}},
        {"dpdown", {"D-pad Down", "D-pad Down", "D-pad Down"}},
        {"dpleft", {"D-pad Left", "D-pad Left", "D-pad Left"}},
        {"dpright", {"D-pad Right", "D-pad Right", "D-pad Right"}},
        {"misc1", {"Share", "Mic", "Capture"}},
    };
    const auto it = kNames.find(source);
    if (it == kNames.end()) return source;
    return T(it->second[ps ? 1 : nin ? 2 : 0]);
}

const char* StyleName(PadStyle style) {
    return style == PadStyle::PlayStation ? "PlayStation" : style == PadStyle::Nintendo ? "Nintendo" : "Xbox";
}

// Every gamepad's buttons down now (bits by SDL_GamepadButton), its triggers past half way as bits 40 and 41.
uint64_t PadsHeld(std::string* firstNew, uint64_t baseline) {
    int count = 0;
    SDL_JoystickID* ids = SDL_GetGamepads(&count);
    uint64_t held = 0;
    for (int i = 0; ids != nullptr && i < count; ++i) {
        SDL_Gamepad* pad = SDL_GetGamepadFromID(ids[i]);
        if (pad == nullptr) continue;
        for (int b = 0; b < SDL_GAMEPAD_BUTTON_COUNT && b < 40; ++b) {
            if (!SDL_GetGamepadButton(pad, static_cast<SDL_GamepadButton>(b))) continue;
            held |= 1ull << b;
            if (firstNew != nullptr && firstNew->empty() && !(baseline & (1ull << b)) && b != SDL_GAMEPAD_BUTTON_GUIDE) {
                *firstNew = SDL_GetGamepadStringForButton(static_cast<SDL_GamepadButton>(b));
            }
        }
        for (int t = 0; t < 2; ++t) {
            const SDL_GamepadAxis axis = t == 0 ? SDL_GAMEPAD_AXIS_LEFT_TRIGGER : SDL_GAMEPAD_AXIS_RIGHT_TRIGGER;
            if (SDL_GetGamepadAxis(pad, axis) < 20000) continue;
            held |= 1ull << (40 + t);
            if (firstNew != nullptr && firstNew->empty() && !(baseline & (1ull << (40 + t)))) {
                *firstNew = SDL_GetGamepadStringForAxis(axis);
            }
        }
    }
    SDL_free(ids);
    return held;
}

bool Capturing() { return g_capPad >= 0 || g_capKey >= 0; }

void CancelCapture(const char* why) {
    if (!Capturing()) return;
    g_capPad = g_capKey = -1;
    if (why != nullptr) Notify(why);
}

void BeginPadCapture(int row) {
    CancelCapture(nullptr);
    g_capPad = row;
    g_capUntil = Clock::now() + std::chrono::seconds(5);
    g_capPadsHeld = PadsHeld(nullptr, 0);
}

void BeginKeyCapture(int action) {
    CancelCapture(nullptr);
    g_capKey = action;
    g_capKeyEvent = 0;
    g_capUntil = Clock::now() + std::chrono::seconds(5);
    int count = 0;
    const bool* keys = SDL_GetKeyboardState(&count);
    g_capKeysHeld.assign(keys, keys + count);
}

// Once a frame while the menu is open: a capture's press, its timeout, the navigation it held back.
void PollCapture() {
    ImGuiIO& io = ImGui::GetIO();
    if (g_capPad >= 0) {
        std::string pressed;
        PadsHeld(&pressed, g_capPadsHeld);
        if (!pressed.empty()) {
            const int row = g_capPad;
            g_capPad = -1;
            g_padMap.source[static_cast<size_t>(row)] = pressed;
            g_padMapCustom = true;
            ApplyPadMap();
            g_navWaitRelease = true;
        }
    } else if (g_capKey >= 0) {
        int code = g_capKeyEvent;
        g_capKeyEvent = 0;
        if (code == 0) {
            int count = 0;
            const bool* keys = SDL_GetKeyboardState(&count);
            for (int i = 0; i < count && code == 0; ++i) {
                if (keys[i] && !(i < static_cast<int>(g_capKeysHeld.size()) && g_capKeysHeld[static_cast<size_t>(i)])) code = i;
            }
        }
        if (code == SDL_SCANCODE_ESCAPE) {
            CancelCapture(nullptr);
        } else if (code != 0) {
            // The pressed key alone (also when it was this row's second key).
            Keybinds::Bind(g_capKey, 1, 0);
            Keybinds::Bind(g_capKey, 0, 0);
            Keybinds::Bind(g_capKey, 0, code);
            g_capKey = -1;
            Keybinds::SuppressUntilReleased();
        }
    }
    if (Capturing() && Clock::now() > g_capUntil) CancelCapture(T("No input in 5 seconds: nothing changed."));
    if (g_navWaitRelease && !Capturing() && PadsHeld(nullptr, 0) == 0) g_navWaitRelease = false;
    // The press being bound must not move through the menu as well.
    if (Capturing() || g_navWaitRelease) {
        io.ConfigFlags &= ~(ImGuiConfigFlags_NavEnableGamepad | ImGuiConfigFlags_NavEnableKeyboard);
    } else {
        io.ConfigFlags |= ImGuiConfigFlags_NavEnableGamepad;
    }
}

// The live test view: a Classic Controller drawn with what player `player` presses now.
void DrawTestView(int player) {
    VirtualRemote::Preview state;
    VirtualRemote::PreviewState(static_cast<uint32_t>(player), state);
    ImDrawList* list = ImGui::GetWindowDrawList();
    const ImVec2 origin = ImGui::GetCursorScreenPos();
    const float u = g_px * 0.9f;
    const float width = u * 22.0f, height = u * 9.0f;
    list->AddRectFilled(origin, ImVec2(origin.x + width, origin.y + height), IM_COL32(30, 26, 28, 255), u * 0.6f);
    const auto button = [&](float x, float y, const char* label, uint32_t bit, float w = 1.6f) {
        const bool on = (state.cl & bit) != 0;
        const ImVec2 a(origin.x + x * u, origin.y + y * u), b(a.x + w * u, a.y + 1.2f * u);
        list->AddRectFilled(a, b, on ? IM_COL32(230, 90, 70, 255) : IM_COL32(70, 62, 64, 255), u * 0.25f);
        const ImVec2 size = ImGui::CalcTextSize(label);
        list->AddText(ImVec2((a.x + b.x - size.x) * 0.5f, (a.y + b.y - size.y) * 0.5f), IM_COL32(245, 240, 235, 255), label);
    };
    const auto stick = [&](float x, float y, const float* value, const char* label) {
        const ImVec2 c(origin.x + x * u, origin.y + y * u);
        const float r = 1.6f * u;
        list->AddCircleFilled(c, r, IM_COL32(55, 48, 50, 255), 32);
        list->AddCircle(c, r, IM_COL32(120, 110, 110, 255), 32);
        list->AddCircleFilled(ImVec2(c.x + value[0] * r, c.y - value[1] * r), u * 0.4f, IM_COL32(240, 200, 90, 255), 16);
        char text[48];
        std::snprintf(text, sizeof(text), "%s %.2f, %.2f", label, value[0], value[1]);
        list->AddText(ImVec2(c.x - r, c.y + r + u * 0.2f), IM_COL32(170, 165, 165, 255), text);
    };
    // Shoulders and triggers on top, the D-pad and left stick left, - + in the middle, the face buttons right.
    button(1.0f, 0.4f, "ZL", 0x0080);
    button(3.0f, 0.4f, "L", 0x2000);
    button(17.4f, 0.4f, "R", 0x0200);
    button(19.4f, 0.4f, "ZR", 0x0004);
    button(2.2f, 2.4f, "Up", 0x0001);
    button(0.6f, 3.6f, "Lf", 0x0002);
    button(3.8f, 3.6f, "Rt", 0x8000);
    button(2.2f, 4.8f, "Dn", 0x4000);
    button(9.2f, 2.6f, "-", 0x1000, 1.2f);
    button(11.6f, 2.6f, "+", 0x0400, 1.2f);
    button(18.0f, 2.2f, "X", 0x0008);
    button(16.2f, 3.4f, "Y", 0x0020);
    button(19.8f, 3.4f, "A", 0x0010);
    button(18.0f, 4.6f, "B", 0x0040);
    stick(7.4f, 5.6f, state.lStick, "L");
    stick(14.6f, 5.6f, state.rStick, "R");
    ImGui::Dummy(ImVec2(width, height));
    ImGui::TextColored(kMuted, "%s", state.pad ? T("Gamepad and keyboard, as the game reads them.")
                                              : T("No gamepad for this player: the keyboard only."));
}

void DrawControlsMapping() {
    LoadControls();
    PollCapture();
    SDL_Gamepad* pad = PlayerPad(0);
    const PadStyle style = StyleOf(pad);

    Heading(T("Players"));
    About(T("The keyboard always plays player 1. Choose which gamepad plays each player; the choice is kept."));
    {
        const u32 count = PADCount();
        std::vector<std::string> names{T("None")};
        for (u32 i = 0; i < count; ++i) {
            const char* name = PADGetNameForControllerIndex(i);
            names.push_back(std::to_string(i + 1) + ". " + (name != nullptr ? name : "Gamepad"));
        }
        for (int player = 0; player < 2; ++player) {
            int current = PADGetIndexForPort(static_cast<u32>(player)) + 1;
            ImGui::PushID(player);
            const std::string title = Format(T("Player %d"), player + 1);
            if (Choice(title.c_str(), nullptr, current, names)) {
                if (current == 0) {
                    PADClearPort(static_cast<u32>(player));
                } else {
                    PADSetPortForIndex(static_cast<u32>(current - 1), static_cast<u32>(player));
                }
            }
            ImGui::PopID();
        }
        if (count == 0) About(T("No gamepad connected."));
        else About(Format(T("Player 1's gamepad: %s layout (button names below)."), StyleName(style)).c_str());
    }

    Heading(T("Presets"));
    if (ImGui::Button(T("Xbox (PC default)"))) {
        g_padMap = ParsePadMap(kPresetXbox);
        g_padMapCustom = true;
        ApplyPadMap();
    }
    ImGui::SameLine();
    if (ImGui::Button(T("PlayStation (as on the PS3)"))) {
        g_padMap = ParsePadMap(kPresetPlayStation);
        g_padMapCustom = true;
        ApplyPadMap();
    }
    ImGui::SameLine();
    if (ImGui::Button(T("Nintendo style (A/B swapped)"))) {
        g_padMap = ParsePadMap(kPresetNintendo);
        g_padMapCustom = true;
        ApplyPadMap();
    }
    ImGui::SameLine();
    if (ImGui::Button(T("Keyboard default"))) Keybinds::ResetDefaults();
    About(T("Xbox: guard on LT, boost on LB, as the PC game has always played. PlayStation: guard on L1, boost on L2, as "
            "SB3 on the PS3 and the Android app. Nintendo: A and B where the labels on an Xbox pad say."));
    ImGui::SetNextItemWidth(g_px * 12.0f);
    ImGui::InputTextWithHint("##presetName", T("Name"), g_presetName, sizeof(g_presetName));
    ImGui::SameLine();
    ImGui::BeginDisabled(Trim(g_presetName).empty());
    if (ImGui::Button(T("Save as Preset"))) {
        const std::string name = Trim(g_presetName);
        const std::string data = FormatPadMap(g_padMap) + "\t" + KeysText();
        auto it = std::find_if(g_customPresets.begin(), g_customPresets.end(), [&](const auto& p) { return p.first == name; });
        if (it != g_customPresets.end()) it->second = data;
        else g_customPresets.emplace_back(name, data);
        SavePresets();
        Notify(Format(T("Preset \"%s\" saved."), name.c_str()));
        g_presetName[0] = '\0';
    }
    ImGui::EndDisabled();
    for (size_t i = 0; i < g_customPresets.size(); ++i) {
        ImGui::PushID(static_cast<int>(2000 + i));
        ImGui::TextUnformatted(g_customPresets[i].first.c_str());
        ImGui::SameLine(std::max(ImGui::GetCursorPosX(), g_px * 12.0f));
        if (ImGui::SmallButton(T("Load"))) {
            const std::string& data = g_customPresets[i].second;
            const size_t tab = data.find('\t');
            g_padMap = ParsePadMap(data.substr(0, tab));
            g_padMapCustom = true;
            ApplyPadMap();
            if (tab != std::string::npos) ApplyKeysText(data.substr(tab + 1));
            Notify(Format(T("Preset \"%s\" loaded."), g_customPresets[i].first.c_str()));
        }
        ImGui::SameLine();
        if (ImGui::SmallButton(T("Remove"))) {
            g_customPresets.erase(g_customPresets.begin() + static_cast<long>(i));
            SavePresets();
            ImGui::PopID();
            break;
        }
        ImGui::PopID();
    }

    Heading(T("Buttons"));
    About(T("Change, then press the gamepad button or the key within 5 seconds (Esc cancels a key). X clears, R puts "
            "back the default."));
    // The same gamepad input on two buttons.
    for (int i = 0; i < kInputCount; ++i) {
        for (int j = i + 1; j < kInputCount; ++j) {
            const std::string& s = g_padMap.source[static_cast<size_t>(i)];
            if (!s.empty() && s == g_padMap.source[static_cast<size_t>(j)]) {
                ImGui::TextColored(kWarning, "%s", Format(T("%s and %s both use %s."), T(kInputs[i].name), T(kInputs[j].name),
                                                          SourceLabel(s, style).c_str()).c_str());
            }
        }
    }
    if (!g_padMapCustom) About(T("Gamepad: the PC layout (Xbox). Changing a button saves your own map."));
    const PadMap defaults = ParsePadMap(kPresetXbox);
    if (ImGui::BeginTable("##mapping", 3, ImGuiTableFlags_SizingStretchProp | ImGuiTableFlags_RowBg)) {
        ImGui::TableSetupColumn(T("Classic"), ImGuiTableColumnFlags_WidthStretch, 1.0f);
        ImGui::TableSetupColumn(T("Gamepad"), ImGuiTableColumnFlags_WidthStretch, 1.4f);
        ImGui::TableSetupColumn(T("Keyboard"), ImGuiTableColumnFlags_WidthStretch, 1.2f);
        ImGui::TableHeadersRow();
        const auto keyCell = [&](int action) {
            ImGui::PushID(500 + action);
            if (g_capKey == action) {
                ImGui::TextColored(kWarning, "%s", T("Press a key..."));
            } else {
                ImGui::TextUnformatted(Keybinds::KeyLabel(action).c_str());
            }
            ImGui::SameLine();
            if (ImGui::SmallButton(T("Change"))) BeginKeyCapture(action);
            ImGui::SameLine();
            if (ImGui::SmallButton("X")) {
                Keybinds::Bind(action, 0, 0);
                Keybinds::Bind(action, 1, 0);
            }
            ImGui::SameLine();
            if (ImGui::SmallButton("R")) SetKeys(action, DefaultKeys(action));
            ImGui::PopID();
        };
        for (int i = 0; i < kInputCount; ++i) {
            const ClassicInput& input = kInputs[i];
            ImGui::PushID(i);
            ImGui::TableNextRow();
            ImGui::TableSetColumnIndex(0);
            ImGui::TextUnformatted(T(input.name));
            if (input.what[0] != '\0') {
                ImGui::SameLine();
                ImGui::TextColored(kMuted, "%s", T(input.what));
            }
            ImGui::TableSetColumnIndex(1);
            if (g_capPad == i) {
                ImGui::TextColored(kWarning, "%s", T("Press a gamepad button..."));
            } else {
                const std::string& s = g_padMap.source[static_cast<size_t>(i)];
                ImGui::TextColored(s.empty() ? kMuted : ImVec4(1, 1, 1, 1), "%s", SourceLabel(s, style).c_str());
            }
            ImGui::SameLine();
            if (ImGui::SmallButton(T("Change"))) BeginPadCapture(i);
            ImGui::SameLine();
            if (ImGui::SmallButton("X")) {
                g_padMap.source[static_cast<size_t>(i)].clear();
                g_padMapCustom = true;
                ApplyPadMap();
            }
            ImGui::SameLine();
            if (ImGui::SmallButton("R")) {
                g_padMap.source[static_cast<size_t>(i)] = defaults.source[static_cast<size_t>(i)];
                g_padMapCustom = true;
                ApplyPadMap();
            }
            ImGui::TableSetColumnIndex(2);
            keyCell(input.keyAction);
            ImGui::PopID();
        }
        for (const auto& [action, name] : kStickKeys) {
            ImGui::TableNextRow();
            ImGui::TableSetColumnIndex(0);
            ImGui::TextUnformatted(T(name));
            ImGui::TableSetColumnIndex(1);
            ImGui::TextColored(kMuted, "%s", T("(stick, below)"));
            ImGui::TableSetColumnIndex(2);
            keyCell(action);
        }
        ImGui::EndTable();
    }
    if (ImGui::Button(T("Reset All Gamepad Buttons"))) {
        g_padMap = ParsePadMap("");
        g_padMapCustom = false;
        ApplyPadMap();
    }
    ImGui::SameLine();
    if (ImGui::Button(T("Reset All Keys"))) Keybinds::ResetDefaults();

    Heading(T("Sticks"));
    for (int s = 0; s < 2; ++s) {
        ImGui::PushID(3000 + s);
        ImGui::TextColored(kAccent, "%s", s == 0 ? T("Left stick (move)") : T("Right stick (camera)"));
        int source = g_padMap.stick[s] + 1;
        if (Choice(T("Gamepad stick"), nullptr, source, {T("None"), T("Left stick"), T("Right stick")})) {
            if (!g_padMapCustom) {
                g_padMap = ParsePadMap(kPresetXbox);
                g_padMapCustom = true;
            }
            g_padMap.stick[s] = source - 1;
            ApplyPadMap();
        }
        VirtualRemote::StickTuning tuning = VirtualRemote::GetStickTuning(s);
        const char* const prefix = s == 0 ? "left_stick_" : "right_stick_";
        bool changed = false, release = false;
        int dead = tuning.deadzone < 0 ? 24 : tuning.deadzone;
        ImGui::SetNextItemWidth(g_px * 14.0f);
        if (ImGui::SliderInt(T("Deadzone"), &dead, 0, 50, tuning.deadzone < 0 ? "%d%% (PAD)" : "%d%%")) {
            tuning.deadzone = dead;
            changed = true;
        }
        release |= ImGui::IsItemDeactivatedAfterEdit();
        ImGui::SetNextItemWidth(g_px * 14.0f);
        if (ImGui::SliderInt(T("Sensitivity"), &tuning.sensitivity, 25, 300, "%d%%")) changed = true;
        release |= ImGui::IsItemDeactivatedAfterEdit();
        if (ImGui::Checkbox(T("Invert X"), &tuning.invertX)) changed = release = true;
        ImGui::SameLine();
        if (ImGui::Checkbox(s == 1 ? T("Invert Y (camera up/down)") : T("Invert Y"), &tuning.invertY)) changed = release = true;
        ImGui::SameLine();
        if (ImGui::SmallButton(T("Default"))) {
            tuning = VirtualRemote::StickTuning{};
            changed = release = true;
        }
        if (changed) VirtualRemote::SetStickTuning(s, tuning);
        if (release) {
            Setting("input", std::string(prefix) + "deadzone", std::to_string(tuning.deadzone));
            Setting("input", std::string(prefix) + "sensitivity", std::to_string(tuning.sensitivity));
            Setting("input", std::string(prefix) + "invert_x", tuning.invertX ? "true" : "false");
            Setting("input", std::string(prefix) + "invert_y", tuning.invertY ? "true" : "false");
        }
        ImGui::PopID();
    }

    Heading(T("Test"));
    ImGui::RadioButton(T("Player 1"), &g_controlsPlayer, 0);
    ImGui::SameLine();
    ImGui::RadioButton(T("Player 2"), &g_controlsPlayer, 1);
    DrawTestView(g_controlsPlayer);
}

void CancelCaptureOnClose() {
    g_capPad = g_capKey = -1;
    g_navWaitRelease = false;
    ImGui::GetIO().ConfigFlags |= ImGuiConfigFlags_NavEnableGamepad;
}

void KeyRow(const char* what, const char* keys) {
    ImGui::TableNextRow();
    ImGui::TableSetColumnIndex(0);
    ImGui::TextUnformatted(what);
    ImGui::TableSetColumnIndex(1);
    ImGui::TextColored(kMuted, "%s", keys);
}

void DrawControlsTab() {
    DrawControlsMapping();
    Heading("Ougi");
    if (ImGui::Checkbox(T("All Secret Arts in Battle"), &g_ownOugi)) {
        Setting("video", "own_ougi", g_ownOugi ? "true" : "false");
        Setting("video", "own_ougi_chosen", "true");  // the launcher leaves it alone from now on (GameSetup.cs)
    }
    About(T("On from the start. The game's own characters carry every Secret Art they have learned into battle, "
            "as the extra characters do. Hold L1 and press R2 for the next one; the touch button and the D-pad "
            "option work too. The battle display shows only the ones already learned. In Tag Mode, the one who "
            "is fighting switches. It works for every character with two or three Secret Arts. Tadakatsu "
            "switches once the form he is in has ended. Off: L1+R2 uses the Secret Art, as in the original game. "
            "In co-op, player 1's choice counts on both phones. Takes effect the next time the game starts."));
    if (ImGui::Checkbox(T("Switch Secret Arts with the D-Pad"), &g_dpadSwitch)) {
        VirtualRemote::SetDpadSwitch(g_dpadSwitch);
        Setting("pc", "dpad_switch", g_dpadSwitch ? "true" : "false");
    }
    About(T("For the new characters, in battle: right or up on the gamepad's D-pad picks the next Secret Art, "
            "left or down the one before. The D-pad does not walk then, so move with the stick. Menus keep the "
            "D-pad. L1+R2 works either way."));
    Heading(T("All Keys"));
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
        KeyRow(T("Next Ougi (new characters)"), "Q + 3");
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
    About(T("Buttons and keys are changed at the top of this tab or in the launcher's Kontrol tab. A gamepad map set here "
            "takes the place of the button list in F10 > Controller settings."));
}

// --- Co-op ---------------------------------------------------------------------------------------------------------
// A room for two over the internet by its code, through the co-op server the Android app uses (CoopWindow.java), with
// the app's own calls (coop_lan.h). Starting restarts the game into the session (NetplayStart). PC + Android
// (NetplayCompat::SetCrossPlay) is on here from the start: PCs compare the same way with it, and a phone has its own
// switch for it (Co-op > Advanced), which the texts name.

constexpr const char* kCoopRelay = "103.127.97.247:52131";
constexpr size_t kCoopCodeLength = 6;

using CoopPhase = NetplayLobby::Phase;

bool g_coopOpen = false;      // BASARA_PC_COOP: the menu opens on Co-op once the game's startup screen is gone
bool g_coopUsed = false;      // a room was made or joined from this menu (the test path drives the lobby itself)
bool g_coopHosting = false;
bool g_coopRestarting = false;
Clock::time_point g_coopRestartAt{};  // since when both devices are to start again
bool g_coopGuestIn = false;   // the other player was in the room at the last look
char g_coopCode[16] = {};     // the code typed
char g_coopName[24] = {};     // [pc] player_name: the name the other player sees
std::string g_coopError;      // this device's own failure, shown as the lobby's are
NetplayCompat::Info g_coopMine;
Clock::time_point g_coopMineAt{};

std::string CoopRelay() {
    const char* env = std::getenv("BASARA_LOBBY_RELAY");
    return env != nullptr && *env != '\0' ? std::string(env) : std::string(kCoopRelay);
}

// The public rooms on the co-op server (tools/netplay-relay LIST / ROOMS), as the app's CoopRooms.java asks for them: every
// few seconds while the page shows. The server sends the rooms of this version (NetplayCompat::RelayAppVersion) that still
// have a place, the ones with this game file first.
struct PublicRoom {
    std::string code, host, patch, mods;
    bool same = false;  // the same game file
    int ageSeconds = 0;
};
struct PublicRooms {
    enum State { Asking, NoAnswer, Known } state = Asking;
    int total = 0;   // public rooms with a place, for this version
    int others = 0;  // ... for other versions
    std::vector<PublicRoom> rooms;
};
std::mutex g_roomsMutex;
PublicRooms g_rooms;                          // guarded by g_roomsMutex, as the two below
Clock::time_point g_roomsWanted{};            // the page last drew the list: the thread ends some seconds after it
bool g_roomsAsking = false;                   // the thread runs

bool ParseRooms(const uint8_t* data, size_t size, uint64_t nonce, uint64_t compat, PublicRooms& out) {
    size_t at = 0;
    bool good = true;
    const auto number = [&](int bytes) {
        uint64_t v = 0;
        if (size - at < static_cast<size_t>(bytes)) {
            good = false;
            return v;
        }
        for (int i = 0; i < bytes; ++i) v |= static_cast<uint64_t>(data[at++]) << (8 * i);
        return v;
    };
    const auto text = [&](size_t most) {
        const size_t n = static_cast<size_t>(number(1));
        if (!good || size - at < n) {
            good = false;
            return std::string();
        }
        const std::string raw(reinterpret_cast<const char*>(data + at), n);
        at += n;
        return Netplay::CleanText(raw, most);  // from a stranger: whole letters only, no control characters
    };
    if (number(4) != 0x52334253u || number(1) != 1 || number(1) != 12) return false;
    number(2);
    if (number(8) != nonce || !good) return false;
    out = {};
    out.state = PublicRooms::Known;
    out.total = static_cast<int>(number(2));
    out.others = static_cast<int>(number(2));
    const int count = static_cast<int>(number(1));
    for (int i = 0; i < count && good; ++i) {
        PublicRoom room;
        bool code = true;
        for (size_t k = 0; k < kCoopCodeLength; ++k) {
            const char c = static_cast<char>(number(1));
            code = code && std::isalnum(static_cast<unsigned char>(c)) != 0;
            room.code += c;
        }
        room.same = number(8) == compat;
        number(2);  // players and places: a room listed has one free
        room.ageSeconds = static_cast<int>(number(2));
        room.host = text(Netplay::kMaxPlayerName);
        room.patch = text(Netplay::kRelayMaxPatch);
        room.mods = text(Netplay::kRelayMaxMods);
        if (room.host.empty()) room.host = "Player";
        if (good && code) out.rooms.push_back(std::move(room));
    }
    return good;  // else cut on the way
}

void AskForRooms() {
    using namespace std::chrono_literals;
    int misses = 0;
    for (;;) {
        PublicRooms got;
        bool answered = false;
        const NetplayCompat::Info mine = NetplayCompat::Local();
        const uint64_t compat = NetplayCompat::Hash(mine);
        Netplay::Address server;
        Netplay::UdpSocket socket;
        if (Netplay::ResolveAddress(CoopRelay(), Netplay::kRelayPort, server) && socket.Open(0)) {
            // As long as the longest answer: the server never sends more than it was sent.
            std::array<uint8_t, 1200> ask{};
            size_t at = 0;
            const auto put = [&](uint64_t v, int bytes) {
                for (int i = 0; i < bytes; ++i) ask[at++] = static_cast<uint8_t>(v >> (8 * i));
            };
            const uint64_t nonce = static_cast<uint64_t>(Clock::now().time_since_epoch().count());
            put(0x52334253u, 4), put(1, 1), put(11, 1), put(0, 2), put(nonce, 8);
            put(NetplayCompat::RelayAppVersion(mine), 4), put(compat, 8), put(0, 2);
            if (socket.SendTo(server, ask.data(), ask.size())) {
                std::array<uint8_t, 1500> answer{};
                Netplay::Address from;
                const auto until = Clock::now() + 1500ms;
                while (!answered && Clock::now() < until) {
                    const int size = socket.ReceiveFrom(from, answer.data(), answer.size(), 200);
                    if (size < 0) break;
                    answered = size > 0 && from == server && ParseRooms(answer.data(), static_cast<size_t>(size), nonce, compat, got);
                }
            }
        }
        misses = answered ? 0 : misses + 1;
        if (misses >= 3) got.state = PublicRooms::NoAnswer;  // one lost packet is no news
        const auto next = Clock::now() + (answered || misses >= 3 ? 4000ms : 500ms);
        {
            std::lock_guard<std::mutex> lock(g_roomsMutex);
            if (answered || misses >= 3) g_rooms = std::move(got);
        }
        while (Clock::now() < next) std::this_thread::sleep_for(100ms);
        std::lock_guard<std::mutex> lock(g_roomsMutex);
        if (Clock::now() - g_roomsWanted > 5s) {
            g_rooms = {};  // the next visit starts with "Looking for rooms", not with an old list
            g_roomsAsking = false;
            return;
        }
    }
}

// The list as last heard; asking for it goes on while this is called.
PublicRooms RoomsNow() {
    std::lock_guard<std::mutex> lock(g_roomsMutex);
    g_roomsWanted = Clock::now();
    if (!g_roomsAsking) {
        g_roomsAsking = true;
        std::thread(AskForRooms).detach();
    }
    return g_rooms;
}

void LoadCoop(const std::string& name) {
    if (const char* env = std::getenv("BASARA_NET_CROSSPLAY"); env == nullptr || *env == '\0') {
        NetplayCompat::SetCrossPlay(true);
    }
    // Not the computer's own name, which may hold a real one: strangers see it in the room list.
    std::snprintf(g_coopName, sizeof(g_coopName), "%s", name.empty() ? "PC" : name.c_str());
    Netplay::SetDeviceName(g_coopName);
    if (NetplaySession::Active()) return;
    if (const char* env = std::getenv("BASARA_PC_COOP"); env != nullptr && *env == '1') {
        g_coopOpen = true;
        _putenv_s("BASARA_PC_COOP", "");  // this start only: the restarts into and out of a session inherit it
    }
}

// What this PC plays, looked at once a second (the file table is hashed).
const NetplayCompat::Info& CoopMine() {
    if (g_coopMineAt == Clock::time_point{} || Clock::now() - g_coopMineAt > std::chrono::seconds(1)) {
        g_coopMine = NetplayCompat::Local();
        g_coopMineAt = Clock::now();
    }
    return g_coopMine;
}

// "none" in the menu's language, else the value as it is.
std::string CoopValue(const std::string& value) {
    return value.empty() || value == "none" ? std::string(T("none")) : value;
}

std::string CoopMods(const NetplayCompat::Info& info) {
    return info.mods.empty() ? std::string(T("none")) : info.modsList.empty() ? info.mods : info.modsList;
}

std::string CoopReason(const NetplayCompat::Difference& d) {
    const std::string ours = CoopValue(d.ours), theirs = CoopValue(d.theirs);
    const auto text = [&](const char* format) { return Format(T(format), theirs.c_str(), ours.c_str()); };
    if (d.field == "app") {
        return text("The other player has app version %s, this one %s. On the phone, turn on \"Play with a PC "
                    "(experimental)\" (Co-op > Advanced).");
    }
    if (d.field == "sim") {
        return text("The other player's version of the game can't play with this one (%s; this one %s). Use the versions "
                    "that belong together.");
    }
    if (d.field == "game" && d.ours == d.theirs) {
        return T("The other player uses another game file. Both need the same Japanese one (S3HJ08).");
    }
    if (d.field == "game") return text("The other player uses another game file (%s; this one %s).");
    if (d.field == "patch") return text("The other player uses patch %s, this one %s. Use the same patch and version on both.");
    if ((d.field == "mods" || d.field == "patch") && d.hostModsKnown && d.hostMods != CoopMine().modSet) {
        // Refused by player 1's room, which says exactly what it plays: the list to set, in its order. A phone changes to
        // it by itself (CoopFollow); here the launcher makes the files of the mods, and the game can't ask it to.
        std::string mods;
        for (const NetplayCompat::Mod& mod : d.hostMods) mods += (mods.empty() ? "" : ", ") + mod.id + " " + mod.version;
        const std::string how = mods.empty()
            ? T("Player 1 plays without mods: turn yours off in the launcher's Mods tab, then join again.")
            : Format(T("Player 1's mods, the top one first: %s. Turn on exactly these, in this order, in the launcher's Mods tab, "
                       "then join again."), mods.c_str());
        return d.field == "mods" ? how : text("The other player uses patch %s, this one %s. Use the same patch and version on "
                                              "both.") + " " + how;
    }
    if (d.field == "mods") {
        return text("The other player's mods: %s. This one's: %s. Use the same mods, in the same order, on both.");
    }
    if (d.field == "files") {
        return T("The game files differ between the two (another or changed copy of the game, or of the patch).");
    }
    return T("The two are set up differently.");
}

// Why the room can't be used (Phase::Failed), in the menu's language.
std::string CoopFailure(const NetplayLobby::Snapshot& lobby) {
    if (lobby.mismatch.Any()) return CoopReason(lobby.mismatch);
    const std::string& e = lobby.relayError;
    if (e == "mismatch") {
        // relayDetail: what the room's own version is at the relay (NetplayCompat::RelayAppVersion).
        if (lobby.relayDetail == NetplayCompat::RelayAppVersion(CoopMine())) {
            return T("The patch, the mods or the game file differ from player 1's. Compare them with what is shown here.");
        }
        if ((lobby.relayDetail & 0x80000000u) == 0) {
            return T("Player 1's phone has not turned on \"Play with a PC (experimental)\" (Co-op > Advanced). Turn it on "
                     "there, make a new room, and try its code.");
        }
        return T("Player 1 has a version of the game that can't play with this one. Use the versions that belong together.");
    }
    if (e == "no_room") return T("No room has that code. Check the code with player 1.");
    if (e == "full") return T("That room is full.");
    if (e == "rate_limit") return T("Too many tries. Wait a minute and try again.");
    if (e == "removed") return T("Player 1 removed you from the room.");
    if (e == "old_version") return T("The co-op server needs a newer version of the game.");
    if (e == "server_full") return T("The co-op server is full. Try again later.");
    if (e == "unreachable") return T("Can't reach the co-op server. Check the internet connection.");
    if (e == "no_answer") return T("The room didn't answer.");
    if (!e.empty()) return T("The co-op server refused the request.");
    // the lobby's own messages in the app's words; the list of players came without this one: only a removal does that
    if (lobby.message == "You are no longer in the room.") return T("Player 1 removed you from the room.");
    if (lobby.message == "The host closed the room.") return T("Player 1 closed the room.");
    if (lobby.message == "The storage is almost full.") return T("This PC's disk is almost full. Free up some space, then try again.");
    return T(lobby.message.c_str());
}

const NetplayLobby::Member* CoopGuest(const NetplayLobby::Snapshot& lobby) {
    for (const auto& member : lobby.members) {
        if (member.slot != 0) return &member;
    }
    return nullptr;
}

std::string CoopHostName(const NetplayLobby::Snapshot& lobby) {
    for (const auto& member : lobby.members) {
        if (member.slot == 0 && !member.name.empty()) return member.name;
    }
    return lobby.roomName;
}

bool CoopRoomOpen(const NetplayLobby::Snapshot& lobby) {
    return g_coopUsed && lobby.phase != CoopPhase::Off && lobby.phase != CoopPhase::Failed;
}

void CoopLeave() {
    CoopLan::Stop();
    g_coopUsed = g_coopHosting = g_coopGuestIn = false;
    g_coopError.clear();
}

void CoopMake(bool isPublic) {
    g_coopUsed = g_coopHosting = true;
    g_coopGuestIn = false;
    g_coopError.clear();
    const char* delay = std::getenv("BASARA_LOBBY_DELAY");  // tests: the session's input delay in frames
    CoopLan::HostRelay(CoopRelay(), delay != nullptr ? std::atoi(delay) : 0, isPublic);
}

void CoopJoin(const std::string& code) {
    g_coopUsed = true;
    g_coopHosting = g_coopGuestIn = false;
    g_coopError.clear();
    CoopLan::JoinRelay(CoopRelay(), code);
}

// The letters and digits of a pasted text, as the code box takes them.
void CoopSetCode(const char* text) {
    size_t n = 0;
    for (const char* p = text; p != nullptr && *p != '\0' && n < kCoopCodeLength; ++p) {
        if (std::isalnum(static_cast<unsigned char>(*p)) != 0) {
            g_coopCode[n++] = static_cast<char>(std::toupper(static_cast<unsigned char>(*p)));
        }
    }
    g_coopCode[n] = '\0';
}

// Every frame outside a session: player 2 coming in, and the restart once both devices are ready.
void CoopTick() {
    if (g_coopLoading.load() && CoopMine().files != 0) g_coopLoading.store(false);
    if (g_coopOpen && !settings_overlay::StartupScreenVisible()) {
        g_coopOpen = false;
        g_selectTab = kTabCoop;
        SetOpen(true);
    }
    if (!g_coopUsed || g_coopRestarting) return;
    const NetplayLobby::Snapshot lobby = NetplayLobby::Get();
    if (g_coopHosting) {
        const NetplayLobby::Member* guest = CoopGuest(lobby);
        if (guest != nullptr && !g_coopGuestIn) Notify(Format(T("%s joined the room."), guest->name.c_str()), 6.0);
        g_coopGuestIn = guest != nullptr;
    }
    if (lobby.phase != CoopPhase::Restarting) {
        g_coopRestartAt = {};
        return;
    }
    if (g_coopRestartAt == Clock::time_point{}) g_coopRestartAt = Clock::now();
    if (CoopLan::TakeRestart()) {
        g_coopRestarting = true;
        RT_LOGF(RT_TAG_RUNTIME, "pc menu: restarting into the co-op session\n");
        NetplayStart::RestartIntoWrittenSession();
    } else if (Clock::now() - g_coopRestartAt > std::chrono::seconds(10)) {
        // The plan comes a moment after the phase (the lobby tells the others first): asked for until then.
        CoopLeave();
        g_coopError = T("Could not start co-op on this PC.");
    }
}

void CoopWarn(const std::string& text) {
    ImGui::PushStyleColor(ImGuiCol_Text, kWarning);
    ImGui::TextWrapped("%s", text.c_str());
    ImGui::PopStyleColor();
}

void CoopLine(const std::string& text) { ImGui::TextWrapped("%s", text.c_str()); }

// The public rooms, each with a Join button; the code of the one chosen, "" without.
std::string DrawPublicRooms() {
    std::string chosen;
    const PublicRooms rooms = RoomsNow();
    const NetplayCompat::Info& mine = CoopMine();
    const std::string patch = Netplay::RelayText(mine.patch, Netplay::kRelayMaxPatch);
    const std::string mods = Netplay::RelayText(NetplayCompat::ModsText(mine), Netplay::kRelayMaxMods);
    if (rooms.rooms.empty()) {
        About(T(rooms.state == PublicRooms::Asking     ? "Looking for rooms..."
                : rooms.state == PublicRooms::NoAnswer ? "The co-op server doesn't answer. Check the internet connection."
                                                       : "Nobody has a public room open right now. Open one yourself: Public "
                                                         "Room, above."));
    }
    for (const PublicRoom& room : rooms.rooms) {
        ImGui::PushID(room.code.c_str());
        if (ImGui::Button(T("Join"))) chosen = room.code;
        ImGui::SameLine();
        ImGui::AlignTextToFramePadding();
        ImGui::TextUnformatted(room.host.c_str());
        ImGui::SameLine();
        // The patch and the mods are player 1's own check, which says what to change.
        const bool otherPatch = !room.patch.empty() && room.patch != patch, otherMods = !room.mods.empty() && room.mods != mods;
        const bool ready = room.same && !otherPatch && !otherMods;
        ImGui::TextColored(ready ? kGood : kWarning, "%s",
                           ready        ? T("Ready to play")
                           : !room.same ? T("Other game files")
                           : otherPatch ? Format(T("Patch %s"), CoopValue(room.patch).c_str()).c_str()
                                        : Format(T("Mods: %s"), CoopValue(room.mods).c_str()).c_str());
        ImGui::SameLine();
        const int minutes = room.ageSeconds / 60;
        ImGui::TextColored(kMuted, "%s", minutes < 1 ? T("just opened") : Format(T("open for %d min"), minutes).c_str());
        ImGui::PopID();
    }
    if (const int more = rooms.total - static_cast<int>(rooms.rooms.size()); more > 0) About(Format(T("%d more rooms"), more).c_str());
    if (rooms.others > 0) {
        About(Format(T("%d rooms run another version, or a phone without \"Play with a PC (experimental)\"."), rooms.others).c_str());
    }
    return chosen;
}

// No room: make one, type a code or pick a public one.
void DrawCoopStart(const NetplayLobby::Snapshot& lobby) {
    About(T("Play over the internet: one makes a room, the other types its code or picks it from the list. PC with PC, or PC "
            "with the Android app (experimental)."));
    const std::string failure = !g_coopError.empty() ? g_coopError
                                : g_coopUsed && lobby.phase == CoopPhase::Failed ? CoopFailure(lobby)
                                                                                 : std::string();
    if (!failure.empty()) {
        Heading(T("Can't play co-op"));
        CoopWarn(failure);
        if (ImGui::Button(T("Back"))) CoopLeave();
    }
    const bool ready = CoopMine().files != 0;
    if (!ready) g_coopLoading.store(true);
    if (!ready) CoopWarn(T("The game is still loading..."));

    ImGui::BeginDisabled(!ready);
    Heading(T("Make Room"));
    if (ImGui::Button(T("Private Room"), ImVec2(g_px * 12.0f, g_px * 2.2f))) CoopMake(false);
    About(T("Only players you send the room code to."));
    if (ImGui::Button(T("Public Room"), ImVec2(g_px * 12.0f, g_px * 2.2f))) CoopMake(true);
    About(T("Shown in the room list, for anyone who looks for a friend to play with. You can remove a player."));
    About(T("In the list others see your name, your patch and your mods, nothing else."));
    About(T("You are player 1. Your save is played, and the progress stays in your save."));

    Heading(T("Join a Room"));
    ImGui::SetNextItemWidth(g_px * 8.0f);
    const bool enter = ImGui::InputTextWithHint("##coopcode", "K7QX2M", g_coopCode, kCoopCodeLength + 1,
                                                ImGuiInputTextFlags_CharsUppercase | ImGuiInputTextFlags_CharsNoBlank |
                                                    ImGuiInputTextFlags_EnterReturnsTrue);
    ImGui::SameLine();
    if (ImGui::Button(T("Paste"))) {
        char* text = SDL_GetClipboardText();
        CoopSetCode(text);
        SDL_free(text);
    }
    ImGui::SameLine();
    const bool whole = std::strlen(g_coopCode) == kCoopCodeLength;
    ImGui::BeginDisabled(!whole);
    const bool join = ImGui::Button(T("Join"));
    ImGui::EndDisabled();
    if ((join || enter) && whole && ready) CoopJoin(g_coopCode);
    About(T("The code has 6 letters and digits."));
    ImGui::TextUnformatted(T("Or join a public room"));
    if (const std::string code = ready ? DrawPublicRooms() : std::string(); !code.empty()) {
        CoopSetCode(code.c_str());
        CoopJoin(code);
    }
    About(T("You are player 2, on player 1's save. Your own save is not changed."));
    ImGui::EndDisabled();

    Heading(T("With an Android phone"));
    CoopWarn(T("On the phone, in the game: menu > Co-op > Advanced, turn on \"Play with a PC (experimental)\". Without it the "
               "phone and the PC refuse each other. Then use Host a Room or Join a Room there."));
}

void DrawCoopRoom(const NetplayLobby::Snapshot& lobby) {
    if (g_coopRestarting || lobby.phase == CoopPhase::Restarting) {
        Heading(T("Starting co-op..."));
        CoopLine(T("The game starts again by itself."));
        return;
    }
    if (lobby.phase == CoopPhase::Starting) {
        Heading(T("Starting co-op..."));
        CoopLine(g_coopHosting ? T("Sending your save to player 2...") : T("Getting player 1's save..."));
        if (ImGui::Button(T("Cancel"))) CoopLeave();
        return;
    }
    if (g_coopHosting) {
        if (lobby.code.empty()) {
            Heading(T("Make Room"));
            CoopLine(T("Making a room on the co-op server..."));
            if (ImGui::Button(T("Cancel"))) CoopLeave();
            return;
        }
        Heading(T("Room code"));
        {
            // Large, for reading it out: the letters apart, three times the menu's text.
            std::string spaced;
            for (const char c : lobby.code) {
                if (!spaced.empty()) spaced += ' ';
                spaced += c;
            }
            ImFont* font = ImGui::GetFont();
            const float size = g_px * 3.0f;
            const ImVec2 at = ImGui::GetCursorScreenPos();
            const ImVec2 text = font->CalcTextSizeA(size, FLT_MAX, 0.0f, spaced.c_str());
            ImGui::GetWindowDrawList()->AddText(font, size, at, IM_COL32(255, 226, 160, 255), spaced.c_str());
            ImGui::Dummy(ImVec2(text.x, text.y));
        }
        if (ImGui::Button(T("Copy Code"))) {
            SDL_SetClipboardText(lobby.code.c_str());
            Notify(T("Code copied."));
        }
        ImGui::SameLine();
        bool listed = lobby.isPublic;
        if (ImGui::Checkbox(T("Shown in the room list"), &listed)) CoopLan::SetPublic(listed);
        ImGui::Spacing();
        const NetplayLobby::Member* guest = CoopGuest(lobby);
        if (guest != nullptr) {
            ImGui::TextColored(kGood, "%s", guest->rttMs != 0 ? Format(T("Player 2: %s  (%u ms)"), guest->name.c_str(), guest->rttMs).c_str()
                                                             : Format(T("Player 2: %s"), guest->name.c_str()).c_str());
            static std::string s_remove;  // the player asked about
            if (s_remove != guest->name) {
                ImGui::SameLine();
                if (ImGui::Button(T("Remove Player"))) s_remove = guest->name;
            } else {
                CoopWarn(Format(T("Remove %s?"), guest->name.c_str()) + " " + T("They leave the room and can't come back to it."));
                if (ImGui::Button(T("Remove Player"))) {
                    CoopLan::Kick(guest->slot);
                    s_remove.clear();
                }
                ImGui::SameLine();
                if (ImGui::Button(T("Cancel"))) s_remove.clear();
            }
            CoopLine(T("Press Start: both games start again, together, with your save."));
        } else {
            CoopLine(T(lobby.isPublic ? "Players who look for a room see yours. You can send the code too. Waiting for player 2..."
                                      : "Send this code to player 2. Waiting for player 2..."));
        }
        if (guest == nullptr && lobby.refused.Any()) {
            CoopWarn(Format(T("%s could not join."), lobby.refusedName.c_str()) + " " + CoopReason(lobby.refused));
        }
        if (!lobby.message.empty()) CoopWarn(T(lobby.message.c_str()));
        ImGui::BeginDisabled(guest == nullptr);
        if (ImGui::Button(T("Start"), ImVec2(g_px * 9.0f, g_px * 2.2f))) CoopLan::Start();
        ImGui::EndDisabled();
        ImGui::SameLine();
        if (ImGui::Button(T("Close Room"), ImVec2(0.0f, g_px * 2.2f))) CoopLeave();
        return;
    }
    if (lobby.phase == CoopPhase::InRoom) {
        Heading(T("Co-op"));
        ImGui::TextColored(kGood, "%s", Format(T("In %s's room. Waiting for player 1 to start..."), CoopHostName(lobby).c_str()).c_str());
        CoopLine(T("You are player 2, on player 1's save. Your own save is not changed."));
        if (ImGui::Button(T("Leave"))) CoopLeave();
        return;
    }
    Heading(T("Join a Room"));
    CoopLine(Format(T("Joining room %s..."), g_coopCode));
    if (ImGui::Button(T("Cancel"))) CoopLeave();
}

void DrawCoopTab() {
    const NetplayLobby::Snapshot lobby = NetplayLobby::Get();
    if (CoopRoomOpen(lobby)) {
        DrawCoopRoom(lobby);
    } else {
        DrawCoopStart(lobby);
    }
    Heading(T("This PC"));
    const NetplayCompat::Info& mine = CoopMine();
    CoopLine(Format(T("Translation patch: %s"), CoopValue(mine.patch).c_str()));
    CoopLine(Format(T("Mods: %s"), CoopMods(mine).c_str()));
    About(T("Both devices need the same game file, the same translation patch and the same mods."));
    if (!CoopRoomOpen(lobby)) {
        ImGui::TextUnformatted(T("Your name in the room"));
        ImGui::SameLine();
        ImGui::SetNextItemWidth(g_px * 12.0f);
        ImGui::InputText("##coopname", g_coopName, sizeof(g_coopName));
        if (ImGui::IsItemDeactivatedAfterEdit()) {
            const std::string name = Trim(g_coopName);
            Setting("pc", "player_name", RuntimeConfigFile::FormatString(name));
            if (name.empty()) std::snprintf(g_coopName, sizeof(g_coopName), "%s", "PC");
            Netplay::SetDeviceName(g_coopName);
        }
        About(T("The other player sees it, and in a public room everyone who looks at the list. Don't use your real name."));
    }
}

// The menu's place during a session (F9): the connection, and Leave. The game goes on behind it, this player at rest.
void DrawCoopSession() {
    static bool s_confirm = false;
    const NetplaySession::Status status = NetplaySession::GetStatus();
    const ImGuiViewport* viewport = ImGui::GetMainViewport();
    ImGui::SetNextWindowPos(ImVec2(viewport->Pos.x + viewport->Size.x * 0.5f, viewport->Pos.y + viewport->Size.y * 0.5f),
                            ImGuiCond_Always, ImVec2(0.5f, 0.5f));
    ImGui::SetNextWindowSize(ImVec2(std::min(viewport->Size.x * 0.9f, g_px * 32.0f), 0.0f), ImGuiCond_Always);
    if (g_focusMenu) {
        ImGui::SetNextWindowFocus();
        g_focusMenu = false;
        s_confirm = false;
    }
    MenuStyle style;
    bool open = true;
    const std::string title = std::string(T("Co-op")) + "###SB3UtageCoop";
    if (ImGui::Begin(title.c_str(), &open,
                     ImGuiWindowFlags_NoCollapse | ImGuiWindowFlags_NoSavedSettings | ImGuiWindowFlags_NoResize |
                         ImGuiWindowFlags_NoMove)) {
        ScaleWindow();
        ImGui::PushTextWrapPos(0.0f);
        const int other = status.localSlot == 0 ? 1 : 0;
        const std::vector<std::string>& names = NetplayStart::SessionNames();
        const std::string otherName = other < static_cast<int>(names.size()) ? names[other] : Format("P%d", other + 1);
        CoopLine(Format(T("You are player %d. Playing with %s."), status.localSlot + 1, otherName.c_str()));
        CoopLine(Format(T("Ping %u ms, input delay %u frames"), status.pingMs[other], status.inputDelay));
        if (status.desyncFrame != 0) {
            CoopWarn(Format(T("Out of sync since frame %u: the two games are not the same any more. Leave co-op and send "
                              "the logs of both devices."),
                            status.desyncFrame));
        } else {
            ImGui::PushStyleColor(ImGuiCol_Text, kGood);
            CoopLine(Format(T("In step: both games are the same so far (frame %u)."), status.frame));
            ImGui::PopStyleColor();
        }
        ImGui::PushStyleColor(ImGuiCol_Text, kMuted);
        CoopLine(T("Cheats, save states, pause and game speed are off in co-op."));
        ImGui::PopStyleColor();
        ImGui::Spacing();
        if (s_confirm) {
            CoopWarn(T("Leave co-op? The game starts again on its own, and co-op ends for the other player too."));
            if (ImGui::Button(T("Leave Co-op"))) {
                RT_LOGF(RT_TAG_RUNTIME, "pc menu: leaving co-op\n");
                NetplayStart::EndSession();
            }
            ImGui::SameLine();
            if (ImGui::Button(T("Cancel"))) s_confirm = false;
        } else {
            if (ImGui::Button(T("Back to the Game"))) open = false;
            ImGui::SameLine();
            if (ImGui::Button(T("Leave Co-op"))) s_confirm = true;
            ImGui::SameLine();
            if (ImGui::Button(T("Open Logs"))) OpenPath(DataDir() / "Logs");
        }
        if (ImGui::IsWindowFocused(ImGuiFocusedFlags_RootAndChildWindows) &&
            ImGui::IsKeyPressed(ImGuiKey_GamepadFaceRight, false)) {
            open = false;
        }
        ImGui::PopTextWrapPos();
    }
    ImGui::End();
    if (!open) SetOpen(false);
}

// A room is open and the menu is not: one line at the top, so it is not forgotten.
void DrawCoopBadge() {
    if (g_open.load() || !g_coopUsed) return;
    const NetplayLobby::Snapshot lobby = NetplayLobby::Get();
    if (!CoopRoomOpen(lobby)) return;
    std::string line;
    if (!g_coopHosting) {
        line = Format(T("Room %s: waiting for player 1 (F9)"), g_coopCode);
    } else if (const NetplayLobby::Member* guest = CoopGuest(lobby)) {
        line = Format(T("Room %s: %s is in. F9 to start"), lobby.code.c_str(), guest->name.c_str());
    } else if (!lobby.code.empty()) {
        line = Format(T("Room %s: waiting for player 2 (F9)"), lobby.code.c_str());
    } else {
        return;
    }
    const ImGuiViewport* viewport = ImGui::GetMainViewport();
    ImGui::SetNextWindowPos(ImVec2(viewport->Pos.x + viewport->Size.x * 0.5f,
                                   std::max(viewport->Pos.y, settings_overlay::FpsBarBottom()) + g_px * 0.4f),
                            ImGuiCond_Always, ImVec2(0.5f, 0.0f));
    ImGui::SetNextWindowBgAlpha(0.7f);
    MenuStyle style;
    if (ImGui::Begin("##SB3UtageCoopRoom", nullptr,
                     ImGuiWindowFlags_NoDecoration | ImGuiWindowFlags_AlwaysAutoResize | ImGuiWindowFlags_NoSavedSettings |
                         ImGuiWindowFlags_NoFocusOnAppearing | ImGuiWindowFlags_NoNav | ImGuiWindowFlags_NoMove |
                         ImGuiWindowFlags_NoInputs)) {
        ScaleWindow();
        ImGui::TextColored(kAccent, "%s", line.c_str());
    }
    ImGui::End();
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
        if (ImGui::IsWindowFocused(ImGuiFocusedFlags_RootAndChildWindows) && !popup && !Capturing() && !g_navWaitRelease) {
            if (ImGui::IsKeyPressed(ImGuiKey_GamepadL1, false)) g_selectTab = (g_tab + kTabs - 1) % kTabs;
            if (ImGui::IsKeyPressed(ImGuiKey_GamepadR1, false)) g_selectTab = (g_tab + 1) % kTabs;
            if (ImGui::IsKeyPressed(ImGuiKey_GamepadFaceRight, false)) open = false;
        }
        if (ImGui::BeginTabBar("##tabs")) {
            const char* const tabs[kTabs] = {T("Cheats"), T("Save States"), T("Game"), T("Controls"), T("Co-op")};
            for (int i = 0; i < kTabs; ++i) {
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
                    case 3: DrawControlsTab(); break;
                    default: DrawCoopTab(); break;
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
//   vaxis NAME VALUE                     its axis by SDL name (leftx, lefty, rightx, righty, lefttrigger...), -1..1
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
        } else if (line.rfind("vaxis ", 0) == 0 && g_testPad != nullptr) {
            char name[32] = {};
            float value = 0.0f;
            if (std::sscanf(line.c_str(), "vaxis %31s %f", name, &value) == 2) {
                const SDL_GamepadAxis axis = SDL_GetGamepadAxisFromString(name);
                if (axis != SDL_GAMEPAD_AXIS_INVALID) {
                    SDL_SetJoystickVirtualAxis(g_testPad, axis, static_cast<Sint16>(std::clamp(value, -1.0f, 1.0f) * 32767.0f));
                }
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
    if (g_capKey >= 0 && event.type == SDL_EVENT_KEY_DOWN && !event.key.repeat && g_capKeyEvent == 0) {
        g_capKeyEvent = static_cast<int>(event.key.scancode);
    }
    const bool session = NetplaySession::Active();  // co-op: only its own small menu (DrawCoopSession)
    if ((!Available() && !session) || settings_overlay::StartupScreenVisible() || Capturing() || g_navWaitRelease) return;
    const bool typing = ImGui::GetCurrentContext() != nullptr && ImGui::GetIO().WantTextInput;
    if (event.type == SDL_EVENT_KEY_DOWN && !event.key.repeat && !typing) {
        const SDL_Scancode key = event.key.scancode;
        if (session && key != SDL_SCANCODE_F9 && key != SDL_SCANCODE_ESCAPE) return;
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
    const bool session = NetplaySession::Active();
    if (!Available() && !session) {
        if (g_open.load()) SetOpen(false);
        return;
    }
    if (!session) {
        PollStateResult();
        PollGeckoFile();
        CoopTick();
    }
    PollTestDriver();
    TakePostedNotices();
    RosterNotice();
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
        if (session) {
            if (g_open.load()) DrawCoopSession();
        } else {
            DrawCoopBadge();
            if (g_open.load()) DrawMenu();
        }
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
    if (Available() || NetplaySession::Active()) SetOpen(true);
}

const char* Text(const char* english) {
    Load();
    return T(english);
}

void PostNotice(const std::string& text, double seconds) {
    std::lock_guard lock(g_postedMutex);
    if (g_posted.size() < 8) g_posted.emplace_back(text, seconds);
}

} // namespace PcMenu

#endif
