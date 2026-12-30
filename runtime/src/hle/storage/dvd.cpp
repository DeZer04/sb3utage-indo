#include "hle_stubs.h"
#include "isa/big_endian.h"
#include "hle/dvd_contract.h"
#include "utage_roster.h"
#include "hle/runtime_parse_helpers.h"
#include "det_clock.h"
#include "memory.h"

// Defined in hle/gx/gx_objects.cpp. DVD reads are DMA-class writes to guest
// RAM: the game brackets them with DCInvalidateRange (not a flush), so the GX
// layer's caches must be notified explicitly that these bytes changed.
extern "C" void GxNotifyGuestRamDmaWrite(uint32_t addr, uint32_t size);
#include "hle/storage/riivolution.h"
#include "../../../disc/disc_extract.h"
#include "ppc_runtime.h"
#include "recomp_mod_loader.h"
#include "runtime_config.h"
#include "runtime_log.h"
#include "runtime_product.h"
#include "det_clock.h"

#if defined(_WIN32)
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <SDL3/SDL_events.h>
#elif defined(__ANDROID__)
#include <fcntl.h>
#include <sys/mman.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <unistd.h>
#endif
#include <cstdint>
#include <cstdlib>
#include <cstdio>
#include <cstring>
#include <algorithm>
#include <vector>
#include <string>
#include <map>
#include <unordered_set>
#include <filesystem>
#include <iostream>
#include <fstream>
#include <mutex>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <deque>
#include <memory>
#include <thread>
#include <unordered_map>
#include <sstream>
#include <utility>

namespace fs = std::filesystem;

// ============================================================================
// Configuration
// ============================================================================

// The extracted ISO "DATA" folder. We map its "files" subfolder to the DVD
// root "/" and its "sys" subfolder to "/sys/". The root is user-owned input:
// it is never embedded into or copied by the public runtime.
static fs::path g_dvdRoot;
static std::once_flag g_dvdRootOnce;

// Read mode: dvd_root names the ISO or RVZ itself, and the game's files are read from it in place.
// Their host paths are then <image>/files/... and <image>/sys/..., names only (ImageHostPath), kept
// here with where each one's bytes are. Both are set once, before the game reads anything.
struct ImageFile {
    uint64_t offset = 0;
    uint64_t size = 0;
};
static std::unique_ptr<disc::GameDisc> g_discImage;
static std::unordered_map<fs::path::string_type, ImageFile> g_imageFiles;
// Why this thread's last read of the image failed (the reader's message and trace code), for FailDamagedGameFile.
static thread_local std::string tl_imageReadError;
// For the image read line: DVDReadPrio calls (the game thread waits for each) and asynchronous reads issued and
// delivered (DvdAsync below).
static std::atomic<uint64_t> g_dvdSyncReads{0}, g_dvdAsyncIssued{0}, g_dvdAsyncDone{0};

static fs::path ImageHostPath(const fs::path& image, const std::string& discPath) {
    return image / fs::path(discPath).make_preferred();
}

static const ImageFile* FindImageFile(const fs::path& hostPath) {
    if (!g_discImage) {
        return nullptr;
    }
    const auto it = g_imageFiles.find(hostPath.native());
    return it != g_imageFiles.end() ? &it->second : nullptr;
}

static uint32_t CurrentDiscGameCode() {
    return RuntimeHle::CurrentGameCode(0x534D4E45u); // SMNE (NSMBW) fallback
}

// ============================================================================
// DVD Constants & Structures
// ============================================================================

#define DVD_STATE_FATAL_ERROR  -1
#define DVD_STATE_END           0
#define DVD_STATE_BUSY          1
#define DVD_STATE_WAITING       2
#define DVD_STATE_COVER_CLOSED  3
#define DVD_STATE_NO_DISK       4
#define DVD_STATE_COVER_OPEN    5

// Offsets in DVD Command Block (OS standard)
#define DVD_CB_OFFSET_STATE       0x0C
#define DVD_CB_OFFSET_TRANSFERRED 0x20
#define DVD_FILEINFO_OFFSET_ADDR  0x30
#define DVD_FILEINFO_OFFSET_LEN   0x34

struct DVDFileEntry {
    fs::path hostPath;
    std::string dvdPath;  // Virtual Wii path (e.g., "/Race/Course.szs")
    uint32_t size;
    uint32_t discOffsetWords = 0;
    bool isDirectory = false;
    uint32_t zeroTail = 0;  // the last bytes of `size` are zeros past the host file's end
};

struct FstFileEntry {
    uint32_t start;
    uint32_t end;
    uint32_t size;
    std::string dvdPath;
    fs::path hostPath;
};

// Global State
static std::vector<DVDFileEntry> g_fileEntries;
// When the game last read each entry (steady clock, ns; game thread): the live preview swaps a file only once the
// game has left it alone for a moment, never between two reads of one load.
static std::vector<int64_t> g_entryLastReadNs;

// ============================================================================
// Host read cache
// ============================================================================

// The game's reads (course and object archives, and the music it streams while playing) run on the
// one host thread every guest thread shares, so a slow read stalls the frame. Each read used to open
// the file again, which on a busy PC (antivirus and sync filters, a hard disk) took long enough to
// drop frames during play. On Windows the whole disc (about 340 MB) is read into memory once, on a
// background thread at the lowest I/O priority, and reads are then served from it. Android does the
// same on phones with 3 GB of RAM or more (the game itself takes under 1 GB): there the game files
// sit in the app's shared storage, where every open goes through FUSE, and a scene change's reads
// cost 30-110 ms of its load frame on a Pixel 3 XL. Until the cache has a file, Android reads it
// with pread on a descriptor kept open, so a file is opened once rather than on every read.
namespace {

// A cached file: heap bytes on Windows, a read-only file mapping on Android. The mapping lives in
// the page cache, so under memory pressure the kernel drops its pages (a later read faults them
// back from storage) instead of lmkd killing the game, as 0.9 GiB of heap did on a 6 GB Redmi.
struct CachedBytes {
    std::vector<uint8_t> owned;
    void* map = nullptr;
    const uint8_t* data = nullptr;
    size_t size = 0;
    CachedBytes() = default;
    CachedBytes(const CachedBytes&) = delete;
    CachedBytes& operator=(const CachedBytes&) = delete;
    ~CachedBytes() {
#if defined(__ANDROID__)
        if (map != nullptr) ::munmap(map, size);
#endif
    }
};
using FileBytes = std::shared_ptr<const CachedBytes>;
std::mutex g_readCacheMutex;
std::unordered_map<fs::path::string_type, FileBytes> g_readCache;
std::atomic<uint64_t> g_dvdReadNanos{0};
std::atomic<uint32_t> g_dvdReads{0};

FileBytes CachedFile(const fs::path& path) {
    std::lock_guard lock(g_readCacheMutex);
    const auto it = g_readCache.find(path.native());
    return it != g_readCache.end() ? it->second : nullptr;
}

#if defined(__ANDROID__)
// Files the game has read, kept open (with their sizes), so the next read of one skips the open.
struct OpenFile {
    int fd = -1;
    uint64_t size = 0;
    uint64_t lastUse = 0;
};
std::mutex g_openFilesMutex;
std::unordered_map<fs::path::string_type, OpenFile> g_openFiles;
uint64_t g_openFilesClock = 0;
constexpr size_t kMaxOpenFiles = 96;

// ReadExact's contract (whole range or a failure saying why) with pread on a kept descriptor.
bool ReadWithOpenFile(const fs::path& path, uint64_t offset, uint32_t length, std::vector<uint8_t>& destination,
                      DvdReadContract::HostReadFailure& failure) {
    failure = DvdReadContract::HostReadFailure::None;
    OpenFile file;
    {
        std::lock_guard lock(g_openFilesMutex);
        if (auto it = g_openFiles.find(path.native()); it != g_openFiles.end()) {
            it->second.lastUse = ++g_openFilesClock;
            file = it->second;
        } else {
            const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
            struct stat st {};
            if (fd < 0 || ::fstat(fd, &st) != 0) {
                if (fd >= 0) ::close(fd);
                failure = DvdReadContract::HostReadFailure::MissingFile;
                return false;
            }
            if (g_openFiles.size() >= kMaxOpenFiles) {
                auto oldest = g_openFiles.begin();
                for (auto i = g_openFiles.begin(); i != g_openFiles.end(); ++i) {
                    if (i->second.lastUse < oldest->second.lastUse) oldest = i;
                }
                ::close(oldest->second.fd);
                g_openFiles.erase(oldest);
            }
            file = {fd, static_cast<uint64_t>(st.st_size), ++g_openFilesClock};
            g_openFiles.emplace(path.native(), file);
        }
        // The read stays under the lock: the preload thread never closes descriptors, but a later
        // read evicting this one could.
        if (offset >= file.size) {
            failure = DvdReadContract::HostReadFailure::BadOffset;
            return false;
        }
        if (length > file.size - offset) {
            failure = DvdReadContract::HostReadFailure::ShortRead;
            return false;
        }
        destination.resize(length);
        uint64_t done = 0;
        while (done < length) {
            const ssize_t got = ::pread(file.fd, destination.data() + done, length - done,
                                        static_cast<off_t>(offset + done));
            if (got <= 0) {
                failure = DvdReadContract::HostReadFailure::ShortRead;
                return false;
            }
            done += static_cast<uint64_t>(got);
        }
    }
    return true;
}
#endif

// Read mode: what the image's reads cost since the last line, every 30 s at most while the game reads (4 MiB
// or more since): the numbers to look at when loading from an ISO or RVZ feels slow on a phone.
void LogImageReads() {
    static std::atomic<int64_t> s_next{0};
    const int64_t now = std::chrono::duration_cast<std::chrono::milliseconds>(
                            std::chrono::steady_clock::now().time_since_epoch())
                            .count();
    if (now < s_next.load(std::memory_order_relaxed)) return;
    static std::mutex s_mutex;
    std::unique_lock lock(s_mutex, std::try_to_lock);
    if (!lock.owns_lock()) return;
    static disc::ReadStats s_last;
    const disc::ReadStats s = g_discImage->Stats();
    if (s.bytes - s_last.bytes < (4u << 20)) return;
    s_next.store(now + 30000, std::memory_order_relaxed);
    const auto ms = [](uint64_t ns) { return static_cast<double>(ns) / 1e6; };
    const auto mib = [](uint64_t bytes) { return static_cast<double>(bytes) / (1 << 20); };
    const uint64_t decoded = s.decoded - s_last.decoded, hits = s.hits - s_last.hits;
    RT_LOGF(RT_TAG_DVD,
            "image reads: %llu reads %.1f MiB in %.0f ms (%.0f ms waiting); file %llu reads %.1f MiB in %.0f ms, "
            "decode %.0f ms; pieces %llu decoded, %llu found (%.0f%%), %llu read ahead (%llu used); DVDRead %llu, "
            "async %llu issued %llu done\n",
            static_cast<unsigned long long>(s.reads - s_last.reads), mib(s.bytes - s_last.bytes),
            ms(s.readNanos - s_last.readNanos), ms(s.waitNanos - s_last.waitNanos),
            static_cast<unsigned long long>(s.ioCalls - s_last.ioCalls), mib(s.ioBytes - s_last.ioBytes),
            ms(s.ioNanos - s_last.ioNanos), ms(s.decodeNanos - s_last.decodeNanos),
            static_cast<unsigned long long>(decoded), static_cast<unsigned long long>(hits),
            decoded + hits != 0 ? 100.0 * static_cast<double>(hits) / static_cast<double>(decoded + hits) : 0.0,
            static_cast<unsigned long long>(s.ahead - s_last.ahead),
            static_cast<unsigned long long>(s.aheadUsed - s_last.aheadUsed),
            static_cast<unsigned long long>(g_dvdSyncReads.exchange(0, std::memory_order_relaxed)),
            static_cast<unsigned long long>(g_dvdAsyncIssued.exchange(0, std::memory_order_relaxed)),
            static_cast<unsigned long long>(g_dvdAsyncDone.exchange(0, std::memory_order_relaxed)));
    s_last = s;
}

// ReadExact's contract for a file of the disc image (Read mode).
bool ReadImageFile(const ImageFile& file, uint64_t offset, uint32_t length, std::vector<uint8_t>& destination,
                   DvdReadContract::HostReadFailure& failure) {
    failure = DvdReadContract::HostReadFailure::None;
    if (offset >= file.size) {
        failure = DvdReadContract::HostReadFailure::BadOffset;
        return false;
    }
    if (length > file.size - offset) {
        failure = DvdReadContract::HostReadFailure::ShortRead;
        return false;
    }
    destination.resize(length);
    std::string error;
    if (!g_discImage->Read(file.offset + offset, destination.data(), length, &error)) {
        RT_LOGF(RT_TAG_DVD, "ERROR: reading the game file: %s\n", error.c_str());
        tl_imageReadError = error;
        failure = DvdReadContract::HostReadFailure::ShortRead;
        return false;
    }
    LogImageReads();
    return true;
}

bool ReadHostFile(const fs::path& path, uint64_t offset, uint32_t length, std::vector<uint8_t>& destination,
                  DvdReadContract::HostReadFailure& failure) {
    const auto start = std::chrono::steady_clock::now();
    bool ok = false;
    if (const ImageFile* image = FindImageFile(path)) {
        ok = ReadImageFile(*image, offset, length, destination, failure);
    } else if (const FileBytes bytes = CachedFile(path)) {
        failure = DvdReadContract::HostReadFailure::None;
        if (offset >= bytes->size) {
            failure = DvdReadContract::HostReadFailure::BadOffset;
        } else if (length > bytes->size - offset) {
            failure = DvdReadContract::HostReadFailure::ShortRead;
        } else {
            destination.assign(bytes->data + offset, bytes->data + offset + length);
            ok = true;
        }
    } else {
#if defined(__ANDROID__)
        ok = ReadWithOpenFile(path, offset, length, destination, failure);
#else
        ok = DvdReadContract::ReadExact(path, offset, length, destination, failure);
#endif
    }
    g_dvdReadNanos.fetch_add(static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(
                                                       std::chrono::steady_clock::now() - start)
                                                       .count()),
                             std::memory_order_relaxed);
    g_dvdReads.fetch_add(1, std::memory_order_relaxed);
    return ok;
}

// An entry's bytes: its host file, then entry.zeroTail zero bytes past the file's end.
static bool ReadEntryBytes(const DVDFileEntry& entry, uint64_t offset, uint32_t length,
                           std::vector<uint8_t>& destination, DvdReadContract::HostReadFailure& failure) {
    if (!g_entryLastReadNs.empty() && &entry >= g_fileEntries.data() && &entry < g_fileEntries.data() + g_fileEntries.size()) {
        const size_t index = static_cast<size_t>(&entry - g_fileEntries.data());
        if (index < g_entryLastReadNs.size()) {
            g_entryLastReadNs[index] = std::chrono::duration_cast<std::chrono::nanoseconds>(
                                           std::chrono::steady_clock::now().time_since_epoch())
                                           .count();
        }
    }
    if (entry.zeroTail == 0) {
        return ReadHostFile(entry.hostPath, offset, length, destination, failure);
    }
    const uint64_t hostSize = entry.size - entry.zeroTail;
    const uint32_t fromHost =
        offset >= hostSize ? 0u : static_cast<uint32_t>(std::min<uint64_t>(length, hostSize - offset));
    destination.clear();
    if (fromHost != 0 && !ReadHostFile(entry.hostPath, offset, fromHost, destination, failure)) {
        return false;
    }
    destination.resize(length, 0);
    failure = DvdReadContract::HostReadFailure::None;
    return true;
}

// Bytes the preload has read so far, and -1 once it is off; the stall watchdog prints them.
std::atomic<int64_t> g_preloadBytes{0};

// The system's memory still to be had, 0 when it doesn't say.
uint64_t AvailableRam() {
#if defined(_WIN32)
    MEMORYSTATUSEX status{};
    status.dwLength = sizeof(status);
    return ::GlobalMemoryStatusEx(&status) ? status.ullAvailPhys : 0;
#else
    uint64_t kib = 0;
    if (FILE* file = std::fopen("/proc/meminfo", "r")) {
        char line[128];
        unsigned long long value = 0;
        while (kib == 0 && std::fgets(line, sizeof(line), file) != nullptr) {
            if (std::sscanf(line, "MemAvailable: %llu", &value) == 1) kib = value;
        }
        std::fclose(file);
    }
    return kib << 10;
#endif
}

// The preload is a luxury: below this it doesn't start, and it stops where it falls below. A phone with 7.7 GB had 107 MB left when
// the game started (27 Dec 2026), read 1 GiB ahead all the same, and the system closed the game. Phones with 3.8 GB have 600-850 MB
// at that time and keep their preload. BASARA_PRELOAD_KEEP_MB: another limit, 0 = none, as before.
uint64_t PreloadKeepsFree() {
    static const uint64_t bytes = [] {
        const char* v = std::getenv("BASARA_PRELOAD_KEEP_MB");
        return (v != nullptr && v[0] != '\0' ? std::strtoull(v, nullptr, 10) : 512ull) << 20;
    }();
    return bytes;
}

void StartReadCachePreload() {
    if (g_discImage) {
        // Nothing to map: the image is compressed or encrypted. Its decoded pieces are cached instead.
        RT_LOGF(RT_TAG_DVD, "read cache: off (reading the game file in place)\n");
        g_preloadBytes.store(-1, std::memory_order_relaxed);
        return;
    }
#if defined(__ANDROID__)
    const uint64_t ram = static_cast<uint64_t>(sysconf(_SC_PHYS_PAGES)) * static_cast<uint64_t>(sysconf(_SC_PAGE_SIZE));
    // On the heap the preload held ~0.9 GiB for the whole session: on a 4 GB phone (3.8 GiB
    // reported) that left under 0.1 GiB free in battle and lmkd killed the game. Mapped files are
    // page cache the kernel can take back, so 3 GB phones and up keep it now.
    if (ram < (3ull << 30) || std::getenv("BASARA_NO_DVD_PRELOAD") != nullptr) {
        RT_LOGF(RT_TAG_DVD, "read cache: off (%llu MiB of RAM)\n", static_cast<unsigned long long>(ram >> 20));
        g_preloadBytes.store(-1, std::memory_order_relaxed);
        return;
    }
#endif
#if defined(_WIN32) || defined(__ANDROID__)
    if (const uint64_t free = AvailableRam(); free != 0 && free < PreloadKeepsFree()) {
        RT_LOGF(RT_TAG_DVD, "read cache: off (only %llu MiB of memory available, %llu wanted)\n",
                static_cast<unsigned long long>(free >> 20), static_cast<unsigned long long>(PreloadKeepsFree() >> 20));
        g_preloadBytes.store(-1, std::memory_order_relaxed);
        return;
    }
    constexpr uint64_t kCacheLimitBytes = 1ull << 30;  // mods can be larger than the disc; stop at 1 GiB
    std::vector<fs::path> paths;
    for (const DVDFileEntry& entry : g_fileEntries) {
        if (!entry.isDirectory && entry.size > 0) {
            paths.push_back(entry.hostPath);
        }
    }
    std::thread([paths = std::move(paths)] {
#if defined(_WIN32)
        ::SetThreadPriority(::GetCurrentThread(), THREAD_MODE_BACKGROUND_BEGIN);
#else
        setpriority(PRIO_PROCESS, static_cast<id_t>(gettid()), 19);  // the lowest: never ahead of the game
#endif
        const auto start = std::chrono::steady_clock::now();
        uint64_t total = 0, asked = 0, stoppedAt = 0;
        size_t files = 0;
        for (const fs::path& path : paths) {
            if (total - asked >= (32ull << 20)) {
                asked = total;
                if (const uint64_t free = AvailableRam(); free != 0 && free < PreloadKeepsFree()) {
                    stoppedAt = free;
                    break;
                }
            }
            std::error_code ec;
            const uint64_t size = fs::file_size(path, ec);
            if (ec || size == 0 || total + size > kCacheLimitBytes || CachedFile(path)) {
                continue;
            }
            auto bytes = std::make_shared<CachedBytes>();
            bytes->size = static_cast<size_t>(size);
#if defined(__ANDROID__)
            const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
            if (fd < 0) {
                continue;
            }
            void* map = ::mmap(nullptr, bytes->size, PROT_READ, MAP_SHARED, fd, 0);
            ::close(fd);
            if (map == MAP_FAILED) {
                continue;
            }
            ::madvise(map, bytes->size, MADV_WILLNEED);
            // Touch every page here, at the lowest priority, so the game's reads find them resident.
            const long page = sysconf(_SC_PAGE_SIZE) > 0 ? sysconf(_SC_PAGE_SIZE) : 4096;
            volatile uint8_t sink = 0;
            for (size_t at = 0; at < bytes->size; at += static_cast<size_t>(page)) {
                sink = sink + static_cast<const volatile uint8_t*>(map)[at];
            }
            (void)sink;
            bytes->map = map;
            bytes->data = static_cast<const uint8_t*>(map);
#else
            std::ifstream file(path, std::ios::binary);
            bytes->owned.resize(bytes->size);
            if (!file.read(reinterpret_cast<char*>(bytes->owned.data()), static_cast<std::streamsize>(size))) {
                continue;
            }
            bytes->data = bytes->owned.data();
#endif
            {
                std::lock_guard lock(g_readCacheMutex);
                g_readCache.emplace(path.native(), FileBytes(std::move(bytes)));
            }
            total += size;
            ++files;
            g_preloadBytes.store(static_cast<int64_t>(total), std::memory_order_relaxed);
        }
#if defined(_WIN32)
        ::SetThreadPriority(::GetCurrentThread(), THREAD_MODE_BACKGROUND_END);
#endif
        RT_LOG(RT_TAG_DVD) << "read cache: " << files << " file(s), " << (total >> 20) << " MiB in "
                           << std::chrono::duration_cast<std::chrono::milliseconds>(
                                  std::chrono::steady_clock::now() - start)
                                  .count()
                           << " ms"
                           << (stoppedAt != 0 ? ", stopped: " + std::to_string(stoppedAt >> 20) + " MiB of memory available"
                                              : std::string())
                           << std::endl;
    }).detach();
#endif
}

}  // namespace

// Time spent in the game's disc reads since start, and how many (slow-frame breakdowns take deltas).
uint64_t DvdReadNanosTotal() { return g_dvdReadNanos.load(std::memory_order_relaxed); }
uint32_t DvdReadCount() { return g_dvdReads.load(std::memory_order_relaxed); }
int64_t DvdPreloadBytes() { return g_preloadBytes.load(std::memory_order_relaxed); }

static std::map<std::string, int32_t> g_pathToEntry;
// Maps each published file's disc range back to its runtime entry.
struct PublishedExtent {
    uint64_t startBytes = 0;
    uint64_t endBytes = 0;
    int32_t entryIndex = -1;
};
static std::vector<PublishedExtent> g_publishedExtents;
static bool g_dvdInitialized = false;
static std::vector<FstFileEntry> g_fstFiles;
static bool g_fstLoaded = false;
static std::unordered_set<std::string> g_loggedReadErrors;
static constexpr int32_t kDvdFatalError = -3;

extern "C" void DVDInit_8015EA1C();

// This MEM2 region is reserved at startup for the published FST.
extern "C" uint32_t g_dvdFstReservedBase;
extern "C" uint32_t g_dvdFstReservedSize;

// Byte-wise copy into guest RAM plus the DMA notification the GX caches need.
// A fully writable 1 MiB page takes the bytes in one copy: Write8's fast path there is a plain
// store with nothing tracked, and a scene's archives (hundreds of KB each) were a quarter of a
// level's load frame on a Galaxy S26 Ultra byte by byte. Any other page (code, guarded sub-pages)
// keeps Write8 for each byte.
static void CopyToGuestAsDma(uint32_t dest, const uint8_t* data, size_t size) {
    size_t done = 0;
    while (done < size) {
        const uint32_t address = dest + static_cast<uint32_t>(done);
        const uint32_t page = address >> MemoryInline::kPageShift;
        const size_t pageLeft = (size_t{1} << MemoryInline::kPageShift) - (address & MemoryInline::kPageMask);
        const size_t chunk = std::min(size - done, pageLeft);
        if (const uintptr_t bias = MemoryInline::g_fullWritablePageBias[page]; bias != 0) {
            std::memcpy(reinterpret_cast<uint8_t*>((bias - 1u) + address), data + done, chunk);
        } else {
            for (size_t i = 0; i < chunk; ++i) {
                Memory::Write8(address + static_cast<uint32_t>(i), data[done + i]);
            }
        }
        done += chunk;
    }
    GxNotifyGuestRamDmaWrite(dest, static_cast<uint32_t>(size));
}

// Host path strings only ever leave this module as UTF-8 display text.
static std::string HostPathText(const fs::path& path) {
    return RuntimeConfigFile::PathToUtf8(path);
}

static bool IsDvdDataRoot(const fs::path& path) {
    std::error_code ec;
    return fs::is_directory(path, ec) && !ec &&
           fs::is_directory(path / "files", ec) && !ec &&
           fs::is_regular_file(path / "sys" / "fst.bin", ec) && !ec;
}

// Single fatal idiom for this module: crash artifacts under `reason`, the same
// text in the popup, a non-zero exit code, and no second generic report from
// the atexit handler.
[[noreturn]] static void FailDvd(const char* reason, const char* category,
                                 const std::string& details) {
    RuntimeCrash::WriteCrashArtifacts(reason, details);
    SetRuntimeExitCode(EXIT_FAILURE);
    ShowRuntimeFatalPopup(category, details);
    MarkFatalErrorReported();
    std::exit(EXIT_FAILURE);
}

[[noreturn]] static void FailDvdRoot(const char* source, const fs::path& path = {}) {
    RT_LOGF(RT_TAG_DVD, "ERROR: %s", source);
    if (!path.empty()) {
        std::fprintf(stderr, ": %s", HostPathText(path).c_str());
    }
    std::fprintf(stderr,
                 "\n[dvd] Set [paths] dvd_root in Config.toml to your Sengoku Basara 3 Utage, "
                 "extracted with Dolphin's Extract Entire Disc.\n");
    std::string details = source ? source : "The configured DVD root could not be opened.";
    if (!path.empty()) {
        details += "\n\nPath: ";
        details += HostPathText(path);
    }
    details += "\n\nSet [paths] dvd_root in Config.toml to your Sengoku Basara 3 Utage "
               "(S3HJ08), extracted with Dolphin's Extract Entire Disc.";
    FailDvd("dvd_root", "DVD data is unavailable", details);
}

// Read mode's failures: about the player's ISO or RVZ, not a folder to configure.
[[noreturn]] static void FailGameFile(const std::string& reason, const fs::path& path) {
    RT_LOGF(RT_TAG_DVD, "ERROR: %s: %s\n", reason.c_str(), HostPathText(path).c_str());
    FailDvd("dvd_root", "The game file can't be read", reason + "\n\nChoose the game file again in the app.");
}

static const fs::path& GetDvdRoot();

// The game's bytes could not be read: the ISO or RVZ read in place is damaged or cut short there, or a file of
// the unpacked game or of a patch is missing or shorter than listed. The game only retried, and the screen
// froze (an Infinix X6728 read a damaged RVZ 44,042 times, 1.0.7). A note for the launcher, which tells the
// player what to do (BASARA_DAMAGED_FILE_NOTE, DamagedFile.java), then the game ends.
[[noreturn]] static void FailDamagedGameFile(const DVDFileEntry& entry, DvdReadContract::HostReadFailure failure) {
    const bool image = FindImageFile(entry.hostPath) != nullptr;
    const std::string error =
        image && !tl_imageReadError.empty() ? tl_imageReadError : std::string(DvdReadContract::Describe(failure));
    const std::string host = HostPathText(entry.hostPath);
    RT_LOGF(RT_TAG_DVD, "ERROR: damaged game file %s (%s): %s\n", entry.dvdPath.c_str(), host.c_str(), error.c_str());
    if (const char* note = std::getenv("BASARA_DAMAGED_FILE_NOTE"); note != nullptr && note[0] != '\0') {
        if (std::FILE* out = std::fopen(note, "w")) {
            std::fprintf(out, "file: %s\nhost: %s\nsource: %s\nerror: %s\n", entry.dvdPath.c_str(), host.c_str(),
                         image ? "image" : "folder", error.c_str());
            std::error_code ec;
            const uintmax_t size = image ? fs::file_size(GetDvdRoot(), ec) : 0;
            if (image && !ec) {
                std::fprintf(out, "image size: %llu\n", static_cast<unsigned long long>(size));
            }
            std::fclose(out);
        }
    }
    FailDvd("damaged_game_file", "a game file is damaged", entry.dvdPath + ": " + error);
}

// Read mode: opens the image at `path` and lists its files.
static void OpenDiscImage(const fs::path& path) {
    disc::ReadAt read = disc::OpenFile(path);
    if (!read) {
        FailGameFile("Couldn't open the game file. It may have been moved, renamed or deleted.", path);
    }
    std::string message;
    g_discImage = disc::GameDisc::Open(std::move(read), message);
    if (!g_discImage) {
        FailGameFile("Couldn't read the game file: " + message, path);
    }
    for (const disc::DiscFile& file : g_discImage->Files()) {
        g_imageFiles[ImageHostPath(path, file.path).native()] = {file.offset, file.size};
    }
    RT_LOGF(RT_TAG_DVD, "reading the game in place from %s (%zu files)\n", HostPathText(path).c_str(),
            g_discImage->Files().size());
    RT_LOGF(RT_TAG_DVD, "image: %s\n", g_discImage->Settings().c_str());
}

// The disc header's disc number and revision (sys/boot.bin bytes 6 and 7, from the image or the
// unpacked folder) for Riivolution's <id disc= version=> (riivolution.cpp). Low memory
// 0x80000006 is no help: DVDInit below writes 1 there.
bool DvdHeaderDiscAndRevision(uint8_t& discNumber, uint8_t& revision) {
    uint8_t header[8] = {};
    bool read = false;
    GetDvdRoot();  // opens the image in Read mode: Riivolution can ask before anything else did
    if (g_discImage) {
        for (const disc::DiscFile& file : g_discImage->Files()) {
            if (file.path == "sys/boot.bin" && file.size >= sizeof(header)) {
                read = g_discImage->Read(file.offset, header, sizeof(header));
                break;
            }
        }
    } else {
        std::ifstream boot(GetDvdRoot() / "sys" / "boot.bin", std::ios::binary);
        read = static_cast<bool>(boot.read(reinterpret_cast<char*>(header), sizeof(header)));
    }
    if (!read) return false;
    discNumber = header[6];
    revision = header[7];
    return true;
}

static const fs::path& GetDvdRoot() {
    std::call_once(g_dvdRootOnce, []() {
        fs::path path = RuntimeConfigFile::ResolvedDvdRoot();
        if (path.empty()) {
            // Config.toml without [paths] (the app could not write it this start): the app's own
            // unpacked game sits in "game" beside it.
            const fs::path beside = RuntimeConfigFile::ResolveConfigPath().parent_path() / "game";
            if (IsDvdDataRoot(beside)) {
                RT_LOGF(RT_TAG_DVD, "no dvd_root configured; using %s\n", HostPathText(beside).c_str());
                path = beside;
            }
        }
        if (path.empty()) {
            FailDvdRoot("No DVD root is configured");
        }
        std::error_code ec;
        if (disc::IsOpenedFile(path) || fs::is_regular_file(path, ec)) {
            OpenDiscImage(path);
            g_dvdRoot = path;
            return;
        }
        if (!IsDvdDataRoot(path)) {
            FailDvdRoot("Configured DVD root is not an extracted DATA directory", path);
        }
        g_dvdRoot = path;
    });

    return g_dvdRoot;
}

static std::string NormalizePath(const std::string& path);
static fs::path ResolveDvdMappedHostPath(const std::string& dvdPath, const fs::path& fallbackHostPath);

static void InvokeDvdCallback(uint32_t callbackPtr, int32_t result, uint32_t fileInfoPtr) {
    if (callbackPtr == 0) {
        return;
    }
    if (!TranslatedFunctionRegistry::FindByAddressPtr(callbackPtr)) {
        return;
    }
    auto& cpu = GetPersistentCpuContext();
    cpu.gpr[3] = static_cast<uint32_t>(result);
    cpu.gpr[4] = fileInfoPtr;
    InvokeIndirectCpu(callbackPtr, &cpu);
}

// Same shape as InvokeDvdCallback minus the command block: the DVDLow callbacks
// take only a result, so r4 is deliberately left untouched here.
static void InvokeDvdLowCallback(uint32_t callbackPtr, int32_t result) {
    if (callbackPtr == 0) {
        return;
    }
    if (!TranslatedFunctionRegistry::FindByAddressPtr(callbackPtr)) {
        return;
    }
    auto& cpu = GetPersistentCpuContext();
    cpu.gpr[3] = static_cast<uint32_t>(result);
    InvokeIndirectCpu(callbackPtr, &cpu);
}

static void ReportDvdReadError(const std::string& hostPath,
                               int64_t offset,
                               uint32_t length,
                               const char* reason) {
    const std::string key = hostPath + "\n" + std::to_string(offset);
    if (!g_loggedReadErrors.insert(key).second) {
        return;
    }

    RT_LOGF(RT_TAG_DVD,
                 "ERROR: DVD read failed: host=\"%s\" offset=%lld (0x%llx) "
                 "length=%u: %s\n",
                 hostPath.c_str(),
                 static_cast<long long>(offset),
                 static_cast<unsigned long long>(offset),
                 length,
                 reason ? reason : "unknown read error");
}

static int32_t DvdReadFatal(uint32_t fileInfoPtr,
                            const std::string& hostPath,
                            int64_t offset,
                            uint32_t length,
                            const char* reason) {
    ReportDvdReadError(hostPath, offset, length, reason);
    try {
        Memory::Write32(fileInfoPtr + DVD_CB_OFFSET_STATE,
                        static_cast<uint32_t>(DVD_STATE_FATAL_ERROR));
        Memory::Write32(fileInfoPtr + DVD_CB_OFFSET_TRANSFERRED, 0);
    } catch (const Memory::AccessViolation&) {
    }
    return kDvdFatalError;
}

static void LoadFstIndex() {
    if (g_fstLoaded) {
        return;
    }
    g_fstLoaded = true;

    std::vector<uint8_t> data;
    if (const ImageFile* image = FindImageFile(ImageHostPath(GetDvdRoot(), "sys/fst.bin"))) {
        data.resize(static_cast<size_t>(image->size));
        if (data.size() < 12 || !g_discImage->Read(image->offset, data.data(), data.size())) {
            return;
        }
    } else {
        const fs::path fstPath = GetDvdRoot() / "sys" / "fst.bin";
        std::ifstream fstFile(fstPath, std::ios::binary);
        if (!fstFile.is_open()) {
            return;
        }

        fstFile.seekg(0, std::ios::end);
        const std::streamsize size = fstFile.tellg();
        fstFile.seekg(0, std::ios::beg);
        if (size < 12) {
            return;
        }

        data.resize(static_cast<size_t>(size));
        fstFile.read(reinterpret_cast<char*>(data.data()), size);
        if (!fstFile) {
            return;
        }
    }

    const uint32_t entryCount = BigEndian::Read32(&data[8]);
    if (entryCount == 0 || entryCount > 0x10000) {
        return;
    }

    const size_t entriesSize = static_cast<size_t>(entryCount) * 12;
    if (entriesSize >= data.size()) {
        return;
    }

    const size_t stringBase = entriesSize;

    struct DirFrame {
        uint32_t endIndex;
        std::string path;
    };

    std::vector<DirFrame> stack;
    stack.push_back({entryCount, std::string()});

    g_fstFiles.clear();
    g_fstFiles.reserve(entryCount / 2);

    for (uint32_t i = 1; i < entryCount; ++i) {
        while (!stack.empty() && i >= stack.back().endIndex) {
            stack.pop_back();
        }
        if (stack.empty()) {
            break;
        }

        const size_t entryOff = static_cast<size_t>(i) * 12;
        const uint32_t nameWord = BigEndian::Read32(&data[entryOff]);
        const uint8_t type = static_cast<uint8_t>(nameWord >> 24);
        const uint32_t nameOffset = nameWord & 0x00FFFFFFu;
        if (stringBase + nameOffset >= data.size()) {
            break;
        }

        const char* namePtr = reinterpret_cast<const char*>(&data[stringBase + nameOffset]);
        std::string name(namePtr);

        if (type != 0) {
            const uint32_t nextIndex = BigEndian::Read32(&data[entryOff + 8]);
            std::string dirPath = stack.back().path;
            if (!dirPath.empty()) {
                dirPath += "/";
            }
            dirPath += name;
            stack.push_back({nextIndex, dirPath});
            continue;
        }

        const uint32_t fileOffset = BigEndian::Read32(&data[entryOff + 4]);
        const uint32_t fileSize = BigEndian::Read32(&data[entryOff + 8]);

        std::string relPath = stack.back().path;
        if (!relPath.empty()) {
            relPath += "/";
        }
        relPath += name;

        const uint64_t startBytes64 = static_cast<uint64_t>(fileOffset) * 4ull;
        if (startBytes64 > 0xFFFFFFFFu) {
            continue;
        }
        const uint32_t startBytes = static_cast<uint32_t>(startBytes64);
        const uint32_t endBytes = startBytes + fileSize;

        FstFileEntry entry;
        entry.start = startBytes;
        entry.end = endBytes;
        entry.size = fileSize;
        entry.dvdPath = "/" + relPath;
        const fs::path baseHostPath = GetDvdRoot() / "files" / fs::path(relPath);
        entry.hostPath = ResolveDvdMappedHostPath(entry.dvdPath, baseHostPath);
        g_fstFiles.push_back(std::move(entry));
    }

    std::sort(g_fstFiles.begin(), g_fstFiles.end(),
              [](const FstFileEntry& a, const FstFileEntry& b) { return a.start < b.start; });

}

static const PublishedExtent* FindPublishedExtentForByteOffset(uint64_t offset) {
    if (g_publishedExtents.empty()) {
        return nullptr;
    }

    auto it = std::upper_bound(
        g_publishedExtents.begin(), g_publishedExtents.end(), offset,
        [](uint64_t value, const PublishedExtent& extent) { return value < extent.startBytes; });
    if (it == g_publishedExtents.begin()) {
        return nullptr;
    }
    --it;
    if (offset >= it->startBytes && offset < it->endBytes) {
        return &(*it);
    }
    return nullptr;
}

struct AbsReadResult {
    const DVDFileEntry* entry = nullptr;
    uint32_t fileOffset = 0;
    uint32_t readLength = 0;
};

static bool ResolveAbsRead(uint32_t offset, uint32_t length, AbsReadResult& out) {
    // The extent table is available after DVDInit publishes the FST.
    DVDInit_8015EA1C();
    const PublishedExtent* extent = FindPublishedExtentForByteOffset(offset);
    uint64_t effectiveOffset = offset;

    if (!extent) {
        // Accept both byte offsets and the FST's four-byte word offsets.
        const uint64_t scaledOffset = static_cast<uint64_t>(offset) * 4ull;
        extent = FindPublishedExtentForByteOffset(scaledOffset);
        if (extent) {
            effectiveOffset = scaledOffset;
        }
    }

    if (!extent) {
        return false;
    }

    const DVDFileEntry& entry = g_fileEntries[extent->entryIndex];
    const uint32_t fileOffset = static_cast<uint32_t>(effectiveOffset - extent->startBytes);
    uint32_t readLength = length;
    if (readLength == 0 || fileOffset + readLength > entry.size) {
        readLength = entry.size - fileOffset;
    }

    out.entry = &entry;
    out.fileOffset = fileOffset;
    out.readLength = readLength;
    return true;
}

// Helper: Normalize paths (Windows backslash -> forward slash, lowercase for lookup)
static std::string NormalizePath(const std::string& path) {
    return DvdFstContract::NormalizeLookupPath(path);
}

// A Mobiclip movie (MOC5, nativeWii/movie/*.mo) ends with a frame header of size 0. The re-encoded
// story movies of Full Patch Indo v1.3 stop right after their last frame instead, so the game's
// player waited for one more frame forever: a black screen after every subtitled cutscene that was
// left to finish (skipping it worked). Every movie a patch replaces reads 4 zero bytes past its end;
// one that has its marker stops there and never reads them.
static uint32_t g_moviesGivenEndMarker = 0;

static bool IsMobiclipMovie(const std::string& dvdPath, const fs::path& hostPath) {
    if (dvdPath.size() < 3) {
        return false;
    }
    std::string ext = dvdPath.substr(dvdPath.size() - 3);
    RuntimeHle::LowerInPlace(ext);
    if (ext != ".mo") {
        return false;
    }
    std::vector<uint8_t> magic;
    DvdReadContract::HostReadFailure failure;
    return ReadHostFile(hostPath, 0, 4, magic, failure) && magic.size() == 4 &&
           std::memcmp(magic.data(), "MOC5", 4) == 0;
}

static void RegisterFileEntry(std::string dvdPath, const fs::path& hostPath, uint32_t size) {
    dvdPath = DvdFstContract::CanonicalizePath(dvdPath);

    DVDFileEntry fileEntry;
    fileEntry.hostPath = hostPath;
    fileEntry.dvdPath = dvdPath;
    fileEntry.size = size;
    // The disc's own movies too, unpacked or read in place: the size is in the file table in guest memory, which
    // network play compares, so a phone with the unpacked game and one reading its ISO or RVZ must agree.
    if (IsMobiclipMovie(dvdPath, hostPath)) {
        fileEntry.zeroTail = 4;
        fileEntry.size += 4;
        ++g_moviesGivenEndMarker;
    }

    const int32_t entryNum = static_cast<int32_t>(g_fileEntries.size());
    g_fileEntries.push_back(std::move(fileEntry));
    g_pathToEntry[NormalizePath(dvdPath)] = entryNum;
}

// True when a disc path already has an entry (vanilla disc or an earlier
// overlay registration). Uses the same canonicalization as RegisterFileEntry.
static bool DvdEntryExists(const std::string& dvdPath) {
    return g_pathToEntry.find(NormalizePath(DvdFstContract::CanonicalizePath(dvdPath))) !=
           g_pathToEntry.end();
}

// Walk `root` and hand every entry to `visit`. Uses the error_code iterator forms so an
// unreadable entry doesn't abort the rest of the overlay. `announceErrors` keeps the
// disc-index scan noisy and the by-name mapping quiet, matching each caller's old behavior.
template <typename Visit>
static void WalkDirectory(const fs::path& root, bool recursive, bool announceErrors, Visit&& visit) {
    std::error_code ec;

    if (!recursive) {
        for (const auto& entry : fs::directory_iterator(
                 root, fs::directory_options::skip_permission_denied, ec)) {
            if (ec) {
                break;
            }
            visit(entry);
        }
        return;
    }

    fs::recursive_directory_iterator it(root, fs::directory_options::skip_permission_denied, ec);
    if (ec) {
        if (announceErrors) {
            RT_LOG(RT_TAG_DVD) << "WARNING: cannot enumerate " << HostPathText(root) << ": "
                      << ec.message() << std::endl;
        }
        return;
    }

    const fs::recursive_directory_iterator end;
    while (it != end) {
        const fs::directory_entry entry = *it;

        it.increment(ec);
        if (ec) {
            if (announceErrors) {
                RT_LOG(RT_TAG_DVD) << "WARNING: stopped enumerating " << HostPathText(root) << ": "
                          << ec.message() << std::endl;
                return;
            }
            visit(entry);
            return;
        }

        visit(entry);
    }
}

// Helper: Scan directory and build file index.
// addNewFiles=false is Riivolution's create="false": only files already on
// the disc may be replaced, nothing new is added.
static void ScanDirectory(const fs::path& root, const std::string& virtualPrefix,
                          bool recursive = true, bool addNewFiles = true) {
    std::error_code ec;
    if (!fs::exists(root, ec)) {
        return;
    }

#if defined(_WIN32)
    // An extracted game is ~19,600 files, each opened for its size: from a hard disk with the virus
    // scanner looking at every open that took minutes, and the window, whose thread this is, showed
    // "Not Responding" (PC launcher test, 2026-12-02). Its messages are handled every 50 ms meanwhile.
    auto lastPump = std::chrono::steady_clock::now();
    uint32_t sincePump = 0;
#endif
    const auto registerEntry = [&](const fs::directory_entry& entry) {
#if defined(_WIN32)
        if ((++sincePump & 31u) == 0) {
            const auto now = std::chrono::steady_clock::now();
            if (now - lastPump > std::chrono::milliseconds(50)) {
                lastPump = now;
                SDL_PumpEvents();
            }
        }
#endif
        std::error_code entryEc;
        if (!entry.is_regular_file(entryEc) || entryEc) {
            return;
        }

        const std::uintmax_t size = fs::file_size(entry.path(), entryEc);
        if (entryEc) {
            RT_LOG(RT_TAG_DVD) << "WARNING: skipping " << HostPathText(entry.path()) << ": "
                      << entryEc.message() << std::endl;
            return;
        }

        const fs::path relative = fs::relative(entry.path(), root, entryEc);
        if (entryEc) {
            return;
        }

        std::string prefix = virtualPrefix.empty() ? "/" : virtualPrefix;
        if (prefix.back() != '/' && prefix.back() != '\\') {
            prefix += "/";
        }
        std::string dvdPath = prefix + HostPathText(relative);
        if (!addNewFiles && !DvdEntryExists(dvdPath)) {
            return;
        }
        RegisterFileEntry(std::move(dvdPath), entry.path(), static_cast<uint32_t>(size));
    };

    WalkDirectory(root, recursive, /*announceErrors=*/true, registerEntry);
}

// Riivolution <folder> without a disc path: replace disc files that share a
// filename with a file in the external folder (Dolphin's
// FindFilenameNodeInFST behavior, applied across the whole index).
static void ApplyFolderByNameMapping(const RuntimeRiivolution::Mapping& mapping) {
    // Snapshot the current index: matches by filename may only target entries
    // that exist before this mapping, and RegisterFileEntry appends.
    std::map<std::string, std::vector<std::string>> discPathsByName;
    const size_t entryCount = g_fileEntries.size();
    for (size_t i = 0; i < entryCount; ++i) {
        const std::string& dvdPath = g_fileEntries[i].dvdPath;
        const size_t lastSlash = dvdPath.rfind('/');
        std::string name = lastSlash == std::string::npos ? dvdPath : dvdPath.substr(lastSlash + 1);
        RuntimeHle::LowerInPlace(name);
        if (!name.empty()) {
            discPathsByName[name].push_back(dvdPath);
        }
    }

    uint32_t replaced = 0;
    const auto applyEntry = [&](const fs::directory_entry& entry) {
        std::error_code entryEc;
        if (!entry.is_regular_file(entryEc) || entryEc) {
            return;
        }
        std::string name = HostPathText(entry.path().filename());
        RuntimeHle::LowerInPlace(name);
        const auto matches = discPathsByName.find(name);
        if (matches == discPathsByName.end()) {
            return;
        }
        const std::uintmax_t size = fs::file_size(entry.path(), entryEc);
        if (entryEc) {
            return;
        }
        for (const std::string& dvdPath : matches->second) {
            RegisterFileEntry(dvdPath, entry.path(), static_cast<uint32_t>(size));
            ++replaced;
        }
    };

    WalkDirectory(mapping.hostPath, mapping.recursive, /*announceErrors=*/false, applyEntry);

    RT_LOG(RT_TAG_DVD) << HostPathText(mapping.hostPath) << ": replaced " << replaced
              << " disc file(s) by filename" << std::endl;
}

static void ScanOverlayRoot(const RuntimeRiivolution::Overlay& overlay) {
    if (!overlay.patches) {
        // Fallback for mod roots that mirror the disc filesystem directly (not a
        // Riivolution pack, which wouldn't map anything useful this way).
        RT_LOG(RT_TAG_DVD) << HostPathText(overlay.root)
                  << ": no Riivolution XML found, treating the root as a disc-shaped overlay"
                  << std::endl;
        ScanDirectory(overlay.root, "/");
        return;
    }

    for (const auto& mapping : overlay.patches->mappings) {
        switch (mapping.kind) {
        case RuntimeRiivolution::Mapping::Kind::File: {
            if (!mapping.create && !DvdEntryExists(mapping.discPath)) {
                break;
            }
            std::error_code ec;
            const std::uintmax_t size = fs::file_size(mapping.hostPath, ec);
            if (!ec) {
                RegisterFileEntry(mapping.discPath, mapping.hostPath, static_cast<uint32_t>(size));
            }
            break;
        }
        case RuntimeRiivolution::Mapping::Kind::Folder:
            ScanDirectory(mapping.hostPath, mapping.discPath, mapping.recursive, mapping.create);
            break;
        case RuntimeRiivolution::Mapping::Kind::FolderByName:
            ApplyFolderByNameMapping(mapping);
            break;
        }
    }
}

static fs::path ResolveDvdMappedHostPath(const std::string& dvdPath, const fs::path& fallbackHostPath) {
    const std::string normalized = NormalizePath(dvdPath);
    const auto it = g_pathToEntry.find(normalized);
    if (it != g_pathToEntry.end() && it->second >= 0 &&
        it->second < static_cast<int32_t>(g_fileEntries.size())) {
        return g_fileEntries[it->second].hostPath;
    }

    for (const auto& overlay : RuntimeRiivolution::Overlays()) {
        const fs::path candidate = overlay.root / fs::path(normalized.substr(1));
        std::error_code ec;
        if (fs::is_regular_file(candidate, ec)) {
            return candidate;
        }
    }

    return fallbackHostPath;
}

[[noreturn]] static void FailRuntimeFst(const std::string& reason) {
    RT_LOGF(RT_TAG_DVD, "ERROR: cannot publish the runtime FST: %s\n", reason.c_str());
    FailDvd("dvd_fst", "DVD file table is unavailable", reason);
}

static void BuildAndPublishRuntimeFst() {
    // Preserve real disc offsets where a runtime entry replaces a file from the
    // extracted image. Created Riivolution paths have no physical disc extent;
    // they are opened by their shared FST/SDK entry number instead.
    for (const FstFileEntry& fstFile : g_fstFiles) {
        const auto mapped = g_pathToEntry.find(NormalizePath(fstFile.dvdPath));
        if (mapped == g_pathToEntry.end() || mapped->second < 0 ||
            mapped->second >= static_cast<int32_t>(g_fileEntries.size())) {
            continue;
        }
        g_fileEntries[mapped->second].discOffsetWords = fstFile.start / 4u;
    }

    // Give runtime-added files unique synthetic disc ranges so reads can find them.
    uint64_t nextFreeBytes = 0;
    for (const FstFileEntry& fstFile : g_fstFiles) {
        nextFreeBytes = std::max(nextFreeBytes, static_cast<uint64_t>(fstFile.end));
    }
    for (const DVDFileEntry& entry : g_fileEntries) {
        if (entry.discOffsetWords != 0) {
            nextFreeBytes = std::max(
                nextFreeBytes, static_cast<uint64_t>(entry.discOffsetWords) * UINT64_C(4) +
                                   static_cast<uint64_t>(entry.size));
        }
    }
    // Deterministic mode (network play): in path order, not the order the overlay folders were walked
    // in. That order is the host filesystem's (NTFS, ext4, f2fs, FUSE storage), and the offsets land in
    // the FST in guest memory, which network play compares between devices. Outside it the old order
    // stays, so save states made by earlier versions keep finding their files.
    std::vector<DVDFileEntry*> added;
    for (DVDFileEntry& entry : g_fileEntries) {
        if (!entry.isDirectory && entry.discOffsetWords == 0) {
            added.push_back(&entry);
        }
    }
    if (DetClock::Enabled()) {
        std::stable_sort(added.begin(), added.end(),
                         [](const DVDFileEntry* a, const DVDFileEntry* b) { return a->dvdPath < b->dvdPath; });
    }
    for (DVDFileEntry* added_entry : added) {
        DVDFileEntry& entry = *added_entry;
        nextFreeBytes = (nextFreeBytes + 31ull) & ~31ull;
        if (nextFreeBytes / 4ull > 0xFFFFFFFFull) {
            FailRuntimeFst("synthetic disc extents exceed the 32-bit FST word offset range");
        }
        entry.discOffsetWords = static_cast<uint32_t>(nextFreeBytes / 4ull);
        nextFreeBytes += std::max<uint32_t>(entry.size, 4u);
    }

    std::vector<DvdFstContract::RegisteredFile> registrations;
    registrations.reserve(g_fileEntries.size());
    // The contract's entries carry no zeroTail: keep each movie's end-of-stream bytes across the rebuild
    // (their size already counts them, so a read reached past the host file and failed).
    std::map<std::string, uint32_t> zeroTails;
    for (const DVDFileEntry& entry : g_fileEntries) {
        registrations.push_back({entry.hostPath, entry.dvdPath, entry.size, entry.discOffsetWords});
        if (entry.zeroTail != 0) {
            zeroTails[entry.hostPath.string()] = entry.zeroTail;
        }
    }

    DvdFstContract::Image image;
    try {
        image = DvdFstContract::BuildImage(registrations);
    } catch (const std::exception& error) {
        FailRuntimeFst(error.what());
    }

    std::vector<DVDFileEntry> indexedEntries;
    indexedEntries.reserve(image.entries.size());
    for (const DvdFstContract::IndexedEntry& entry : image.entries) {
        indexedEntries.push_back({entry.hostPath, entry.dvdPath, entry.size,
                                  entry.discOffsetWords, entry.isDirectory});
        if (!zeroTails.empty() && !entry.isDirectory) {
            if (const auto tail = zeroTails.find(entry.hostPath.string()); tail != zeroTails.end()) {
                indexedEntries.back().zeroTail = tail->second;
            }
        }
    }
    g_fileEntries = std::move(indexedEntries);
    if (const char* live = std::getenv("BASARA_LIVE_DIR"); live != nullptr && *live != '\0') {
        g_entryLastReadNs.assign(g_fileEntries.size(), 0);  // only a live preview looks at them
    }
    g_pathToEntry = std::move(image.pathToEntry);

    g_publishedExtents.clear();
    g_publishedExtents.reserve(g_fileEntries.size());
    for (size_t i = 0; i < g_fileEntries.size(); ++i) {
        const DVDFileEntry& entry = g_fileEntries[i];
        if (entry.isDirectory || entry.discOffsetWords == 0) {
            continue;
        }
        const uint64_t startBytes = static_cast<uint64_t>(entry.discOffsetWords) * 4ull;
        // Give empty files a one-byte range so their handles still resolve.
        const uint64_t endBytes = startBytes + std::max<uint32_t>(entry.size, 1u);
        g_publishedExtents.push_back({startBytes, endBytes, static_cast<int32_t>(i)});
    }
    std::sort(g_publishedExtents.begin(), g_publishedExtents.end(),
              [](const PublishedExtent& a, const PublishedExtent& b) {
                  return a.startBytes < b.startBytes;
              });

    // Use the FST memory reserved before guest code can allocate over it.
    if (g_dvdFstReservedBase == 0 || image.bytes.size() > g_dvdFstReservedSize ||
        !Memory::Contains(g_dvdFstReservedBase, g_dvdFstReservedSize)) {
        std::ostringstream reason;
        reason << "The " << image.bytes.size() << "-byte runtime FST does not fit the "
               << g_dvdFstReservedSize << "-byte guest reservation at 0x" << std::hex
               << g_dvdFstReservedBase << ".";
        FailRuntimeFst(reason.str());
    }

    const uint32_t fstAddress = g_dvdFstReservedBase;
    for (size_t i = 0; i < image.bytes.size(); ++i) {
        Memory::Write8(fstAddress + static_cast<uint32_t>(i), image.bytes[i]);
    }

    Memory::Write32(0x80000038u, fstAddress);
    Memory::Write32(0x8000003Cu, static_cast<uint32_t>(image.bytes.size()));
    UtageRoster::FileTablePublished();

    RT_LOG(RT_TAG_DVD) << "published " << image.entries.size() << " FST entries ("
              << image.bytes.size() << " bytes) at 0x" << std::hex << fstAddress
              << " inside the boot-time MEM2 reservation" << std::dec << std::endl;

    if (const char* dumpPath = std::getenv("MKW_DUMP_FST")) {
        std::ofstream dump(dumpPath, std::ios::binary);
        dump.write(reinterpret_cast<const char*>(image.bytes.data()),
                   static_cast<std::streamsize>(image.bytes.size()));
        RT_LOG(RT_TAG_DVD) << "dumped published FST to " << dumpPath << std::endl;
    }
}

extern "C" const char* DVDResolveHostPathForTest(const char* dvdPath)
{
    static std::string resolved;
    resolved.clear();

    if (!dvdPath || dvdPath[0] == '\0') {
        return nullptr;
    }

    DVDInit_8015EA1C();
    const std::string normalized = NormalizePath(dvdPath);
    const auto it = g_pathToEntry.find(normalized);
    if (it == g_pathToEntry.end() ||
        it->second < 0 ||
        it->second >= static_cast<int32_t>(g_fileEntries.size()) ||
        g_fileEntries[it->second].isDirectory) {
        return nullptr;
    }

    resolved = HostPathText(g_fileEntries[it->second].hostPath);
    return resolved.c_str();
}

// Mod Studio live preview: milliseconds since the game last read `dvdPath` (INT64_MAX when it never did), -1 when the
// disc has no such file. Game thread.
int64_t DvdMillisSinceRead(const std::string& dvdPath) {
    const auto it = g_pathToEntry.find(NormalizePath(DvdFstContract::CanonicalizePath(dvdPath)));
    if (it == g_pathToEntry.end() || it->second <= 0 || it->second >= static_cast<int32_t>(g_fileEntries.size())) {
        return -1;
    }
    const size_t index = static_cast<size_t>(it->second);
    if (index >= g_entryLastReadNs.size() || g_entryLastReadNs[index] == 0) return INT64_MAX;
    const int64_t now = std::chrono::duration_cast<std::chrono::nanoseconds>(
                            std::chrono::steady_clock::now().time_since_epoch())
                            .count();
    return (now - g_entryLastReadNs[index]) / 1000000;
}

// Mod Studio live preview (live_preview.cpp, the game thread at sMain's frame head, never inside a read): the disc
// file `dvdPath` is read from `hostPath` from now on. Only a file the disc already has, and not a movie (their entries
// carry an end marker). The size may change: the published FST's entry is written again in place, so the game's next
// DVDOpen gets the new length, and a file that grew past the room before the next file's extent moves to a new extent
// after the last one (its old extent still leads to it, for a handle the game may still hold). False with `why`.
bool DvdLiveReplaceFile(const std::string& dvdPath, const fs::path& hostPath, std::string& why) {
    if (!g_dvdInitialized) {
        why = "the disc is not ready yet";
        return false;
    }
    const auto it = g_pathToEntry.find(NormalizePath(DvdFstContract::CanonicalizePath(dvdPath)));
    if (it == g_pathToEntry.end() || it->second <= 0 || it->second >= static_cast<int32_t>(g_fileEntries.size()) ||
        g_fileEntries[it->second].isDirectory) {
        why = "not a file of the disc (new files need a restart)";
        return false;
    }
    const int32_t index = it->second;
    DVDFileEntry& entry = g_fileEntries[index];
    if (entry.zeroTail != 0) {
        why = "a movie";
        return false;
    }
    std::error_code ec;
    const uint64_t size = fs::file_size(hostPath, ec);
    if (ec || size == 0 || size > 0x7FFFFFF0ull) {
        why = ec ? "can't be read: " + ec.message() : "empty or too large";
        return false;
    }
    const uint64_t start = static_cast<uint64_t>(entry.discOffsetWords) * 4ull;
    PublishedExtent* own = nullptr;
    uint64_t room = UINT64_MAX, last = 0;
    for (PublishedExtent& extent : g_publishedExtents) {
        last = std::max(last, extent.endBytes);
        if (extent.entryIndex == index && extent.startBytes == start) own = &extent;
        if (extent.startBytes > start) room = std::min(room, extent.startBytes - start);
    }
    if (own == nullptr || entry.discOffsetWords == 0) {
        why = "has no disc extent";
        return false;
    }
    const bool moves = size > room;
    if (moves) {
        const uint64_t moved = (last + 31ull) & ~31ull;
        if ((moved + size) / 4ull > 0xFFFFFFFFull) {
            why = "no room left in the disc's address space";
            return false;
        }
        entry.discOffsetWords = static_cast<uint32_t>(moved / 4ull);
        g_publishedExtents.push_back({moved, moved + size, index});
        std::sort(g_publishedExtents.begin(), g_publishedExtents.end(),
                  [](const PublishedExtent& a, const PublishedExtent& b) { return a.startBytes < b.startBytes; });
    } else {
        own->endBytes = start + size;
    }
    const fs::path old = entry.hostPath;
    entry.hostPath = hostPath;
    entry.size = static_cast<uint32_t>(size);
    {
        std::lock_guard lock(g_readCacheMutex);
        g_readCache.erase(old.native());
        g_readCache.erase(hostPath.native());
    }
    const uint32_t fstEntry = g_dvdFstReservedBase + static_cast<uint32_t>(index) * 12u;
    if (!Memory::TryWrite32(fstEntry + 4u, entry.discOffsetWords) || !Memory::TryWrite32(fstEntry + 8u, entry.size)) {
        why = "the published FST can't be written";
        return false;
    }
    RT_LOG(RT_TAG_DVD) << "live preview: " << dvdPath << " <- " << HostPathText(hostPath) << " (" << size
                       << " bytes" << (moves ? ", new extent" : "") << ")" << std::endl;
    return true;
}

// ============================================================================
// High-Level DVD API
// ============================================================================

static void InitDvdWaitingQueues()
{
    constexpr uint32_t kQueueBase = 0x80973AF0;  // WaitingQueue[4] (Basara)
    for (uint32_t i = 0; i < 4; ++i) {
        const uint32_t queue = kQueueBase + (i * 8);
        Memory::Write32(queue + 0, queue);
        Memory::Write32(queue + 4, queue);
    }
}

static void CompleteDvdCancelState()
{
    InitDvdWaitingQueues();

    // These are the SDK DVD globals used by DVDCancelAll/__DVDPrepareReset.
    // The actual drive work is HLE'd, so complete pending cancel/reset waits.
    // (MKW also set CancelAllSyncComplete; NSMBW does not link DVDCancelAll, so it has no such flag.)
    Memory::Write32(0x808F37D0, 0); // executing (Basara)
}

// 0x801CAD30 -> DVDInit
extern "C" void DVDInit_8015EA1C()
{
    if (g_dvdInitialized) return;
    RT_LOG(RT_TAG_RUNTIME) << "JT@dvdinit: " << std::hex << Memory::Read32(0x808BA5A8u) << std::dec << std::endl;
    // The scan below builds g_fileEntries incrementally, so a re-entrant call
    // must not start a second scan on top of a half-built index and duplicate
    // every entry.
    static bool initializing = false;
    if (initializing) return;
    initializing = true;

    // 1. Initialize Global Flags (Emulate OS state)
    // These addresses are standard OS globals for DVD context
    Memory::Write32(0x808F377C, 1);  // DVDInitialized (Basara)
    CompleteDvdCancelState();

    // 2. Initialize DVD Context structures (prevent crashes in callbacks)
    // Basara: 4 DVDLow contexts at 0x805A6A20 (stride 0x20). newContext (0x8036D384 path)
    // spins unless +0x0C holds the magic 0xFEEBDAED; +0x08 = inUse.
    for (uint32_t i = 0; i < 4; ++i) {
        Memory::Write32(0x80973DA0u + i * 0x20u + 0x08u, 0);
        Memory::Write32(0x80973DA0u + i * 0x20u + 0x0Cu, 0xFEEBDAEDu);
    }

    // 3. Set Low Memory Globals (The "Magic" Identification)
    // This tells the game "Yes, I am Mario Kart Wii"
    uint32_t diskHeader = 0x80000000;
    Memory::Write32(diskHeader + 0x00, CurrentDiscGameCode());
    Memory::Write16(diskHeader + 0x04, 0x3031);     // '01' (Maker)
    Memory::Write8(diskHeader + 0x06, 0x01);        // Disk #1
    // 4. Scan Files
    const fs::path& rootPath = GetDvdRoot();
    
    if (g_discImage) {
        // The image's files/ and sys/, mapped as the folders are below.
        for (const disc::DiscFile& file : g_discImage->Files()) {
            const bool sys = file.path.rfind("sys/", 0) == 0;
            const std::string dvdPath = sys ? "/" + file.path : file.path.substr(file.path.find('/'));
            RegisterFileEntry(dvdPath, ImageHostPath(rootPath, file.path), static_cast<uint32_t>(file.size));
        }
    } else {
        // Map "<dvd_root>/files" -> "/"
        ScanDirectory(rootPath / "files", "/");

        // Map "<dvd_root>/sys" -> "/sys/" (e.g. main.dol, bi2.bin)
        ScanDirectory(rootPath / "sys", "/sys/");
    }

    const auto& overlays = RuntimeRiivolution::Overlays();
    if (overlays.empty() && RuntimeProduct::IsRetroRewind()) {
        RT_LOG(RT_TAG_DVD) << "WARNING: no Retro Rewind overlay root was found. "
                     "File replacements (menu archives, karts, drivers, courses) will not apply "
                     "and the game will look and play like the unmodded disc. Set "
                     "[paths] retro_rewind_root in Config.toml "
                     "with the RetroRewind6 folder."
                  << std::endl;
    }
    // RegisterFileEntry lets the last registration win, so apply the roots in
    // reverse discovery order: the explicitly configured root outranks the mod
    // manifest.
    const size_t vanillaEntryCount = g_fileEntries.size();
    for (auto overlay = overlays.rbegin(); overlay != overlays.rend(); ++overlay) {
        ScanOverlayRoot(*overlay);
    }
    RT_LOG(RT_TAG_DVD) << "disc index: " << vanillaEntryCount << " disc file(s), "
              << (g_fileEntries.size() - vanillaEntryCount) << " overlay registration(s) from "
              << overlays.size() << " root(s)" << std::endl;
    if (g_moviesGivenEndMarker != 0) {
        RT_LOG(RT_TAG_DVD) << "movies: " << g_moviesGivenEndMarker
                  << " movie(s) read with an end-of-stream marker after them" << std::endl;
    }

    StartReadCachePreload();

    // Load FST mapping so real files keep their physical disc extents.
    LoadFstIndex();
    BuildAndPublishRuntimeFst();

    // Initialize the translated DVD filesystem so it can use the published FST.
    constexpr uint32_t kDvdFsInitAddress = 0x8058FC40;
    if (TranslatedFunctionRegistry::FindByAddressPtr(kDvdFsInitAddress)) {
        InvokeIndirectCpu(kDvdFsInitAddress, &GetPersistentCpuContext());
    }

    g_dvdInitialized = true;
    initializing = false;
}
PPC_NATIVE_OVERRIDE_VOID(80590720, DVDInit_8015EA1C, (), ());

// FST-only DVD functions run translated so mods can override them safely.

// 0x801CAB20 -> DVDReadPrio
// DVDReadPrio's checks (the file info, the range, the destination), shared with the asynchronous read: true and
// the entry, offset and length to read, or false and DvdReadFatal's result in `error`.
static bool ResolveFileRead(uint32_t fileInfoPtr, uint32_t bufferPtr, int32_t length, int32_t offset,
                            const DVDFileEntry*& entryOut, uint32_t& offsetOut, uint32_t& lengthOut, int32_t& error)
{
    uint32_t startWords = 0;
    try {
        startWords = Memory::Read32(fileInfoPtr + DVD_FILEINFO_OFFSET_ADDR);
    } catch (const Memory::AccessViolation&) {
        error = DvdReadFatal(fileInfoPtr, "<invalid DVD file info>", offset,
                            length > 0 ? static_cast<uint32_t>(length) : 0,
                            "DVD file info is outside guest memory");
        return false;
    }

    // Treat startAddr as an FST offset, including offsets inside a file.
    const uint64_t startBytes = static_cast<uint64_t>(startWords) * 4ull;
    const PublishedExtent* extent = FindPublishedExtentForByteOffset(startBytes);
    if (!extent) {
        error = DvdReadFatal(fileInfoPtr, "<unresolved DVD file handle>", offset,
                            length > 0 ? static_cast<uint32_t>(length) : 0,
                            "DVD file info does not reference a published FST extent");
        return false;
    }

    const DVDFileEntry& entry = g_fileEntries[extent->entryIndex];

    if (offset < 0 || length < 0) {
        error = DvdReadFatal(fileInfoPtr, HostPathText(entry.hostPath), offset,
                            length > 0 ? static_cast<uint32_t>(length) : 0,
                            "negative DVD read offset or length");
        return false;
    }

    const uint64_t extentBias = startBytes - extent->startBytes;
    const uint64_t requestedOffset = extentBias + static_cast<uint32_t>(offset);
    uint32_t uLength = (uint32_t)length;

    if (requestedOffset >= entry.size) {
        error = DvdReadFatal(fileInfoPtr, HostPathText(entry.hostPath), offset, uLength,
                            "read offset is outside the indexed DVD file");
        return false;
    }
    const uint32_t uOffset = static_cast<uint32_t>(requestedOffset);

    if (uLength > entry.size - uOffset) {
        uLength = entry.size - uOffset;
    }

    if (uLength != 0 && !Memory::Contains(bufferPtr, uLength)) {
        error = DvdReadFatal(fileInfoPtr, HostPathText(entry.hostPath), offset, uLength,
                            "DVD read destination is outside guest memory");
        return false;
    }
    entryOut = &entry;
    offsetOut = uOffset;
    lengthOut = uLength;
    return true;
}

extern "C" int32_t DVDReadPrio_8015E834(uint32_t fileInfoPtr, uint32_t bufferPtr, int32_t length, int32_t offset, int32_t prio)
{
    (void)prio;

    const DVDFileEntry* found = nullptr;
    uint32_t uOffset = 0, uLength = 0;
    int32_t error = 0;
    if (!ResolveFileRead(fileInfoPtr, bufferPtr, length, offset, found, uOffset, uLength, error)) {
        return error;
    }
    const DVDFileEntry& entry = *found;
    g_dvdSyncReads.fetch_add(1, std::memory_order_relaxed);

    std::vector<uint8_t> tempBuf;
    DvdReadContract::HostReadFailure failure;
    if (!ReadEntryBytes(entry, uOffset, uLength, tempBuf, failure)) {
        ReportDvdReadError(HostPathText(entry.hostPath), offset, uLength, DvdReadContract::Describe(failure));
        FailDamagedGameFile(entry, failure);
    }

    CopyToGuestAsDma(bufferPtr, tempBuf.data(), uLength);

    Memory::Write32(fileInfoPtr + DVD_CB_OFFSET_TRANSFERRED, uLength);
    Memory::Write32(fileInfoPtr + DVD_CB_OFFSET_STATE, DVD_STATE_END);
    CompleteDvdCancelState();

    return static_cast<int32_t>(uLength);
}
PPC_NATIVE_OVERRIDE(80590350, DVDReadPrio_8015E834, int32_t, (uint32_t f, uint32_t b, int32_t l, int32_t o, int32_t p), (f, b, l, o, p));

// ---------------------------------------------------------------------------------------------------
// Asynchronous reads (BASARA_DVD_ASYNC=1; never in deterministic play, whose timeline must not depend on the disk).
// Off by default: a battle's reads (the CRI streams, 55-86 every 30 s) all come through DVDReadPrio, which waits
// in place, and only a few boot reads are asynchronous (the image read line counts both, PC 1.0.9 tests). DVDReadAsyncPrio and DVDReadAbsAsyncPrio check the request on the game thread, mark the command block
// busy and hand the read to one host thread; the alarm pump (os_alarm.cpp ProcessAlarmQueue, reached from the idle
// loop and the interrupt pumps) copies the bytes into guest memory, marks the block done and runs the game's callback
// on a private register copy, in the order the reads were issued, as the drive's interrupt would. Before, the read
// and the callback ran inside the call: CRI's stream reads in a battle held the game thread 45-490 ms on a hard
// disk (PC 1.0.8.1). A save state waits until no read is in flight (savestate.cpp HostBusy).
namespace DvdAsync {
struct Job {
    DVDFileEntry entry;  // a copy: the read thread never touches the index
    uint64_t offset = 0;
    uint32_t length = 0;
    uint32_t bufferPtr = 0;
    uint32_t blockPtr = 0;
    uint32_t callbackPtr = 0;
    std::vector<uint8_t> data;
    DvdReadContract::HostReadFailure failure = DvdReadContract::HostReadFailure::None;
    bool ok = false;
    std::chrono::steady_clock::time_point issued;
    uint64_t readNanos = 0;
    std::atomic<bool> done{false};
};

std::mutex g_mutex;
std::condition_variable g_cv;
std::deque<std::shared_ptr<Job>> g_todo;    // for the read thread
std::deque<std::shared_ptr<Job>> g_issued;  // not yet delivered, in issue order (game thread only)
std::atomic<size_t> g_pending{0};
std::once_flag g_workerOnce;
// For the 30 s log line: reads, bytes, the longest time a read took on the disk and the longest from issue to the
// callback.
uint64_t g_statReads = 0, g_statBytes = 0, g_statMaxReadNanos = 0, g_statMaxLatencyNanos = 0;
std::chrono::steady_clock::time_point g_statSince{};

bool Enabled() {
    static const bool on = [] {
        const char* v = std::getenv("BASARA_DVD_ASYNC");
        const bool enabled = v != nullptr && v[0] == '1';
        RT_LOGF(RT_TAG_DVD, "async reads: %s\n", enabled ? "on (BASARA_DVD_ASYNC=1, a host thread)" : "off");
        return enabled;
    }();
    return on && !DetClock::Enabled();
}

void Worker() {
    for (;;) {
        std::shared_ptr<Job> job;
        {
            std::unique_lock<std::mutex> lock(g_mutex);
            g_cv.wait(lock, [] { return !g_todo.empty(); });
            job = std::move(g_todo.front());
            g_todo.pop_front();
        }
        const auto start = std::chrono::steady_clock::now();
        job->ok = ReadEntryBytes(job->entry, job->offset, job->length, job->data, job->failure);
        job->readNanos = static_cast<uint64_t>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - start).count());
        job->done.store(true, std::memory_order_release);
    }
}

void Submit(std::shared_ptr<Job> job) {
    std::call_once(g_workerOnce, [] {
        std::thread([] {
#if defined(_WIN32)
            using SetThreadDescriptionFn = HRESULT(WINAPI*)(HANDLE, PCWSTR);
            if (const auto set = reinterpret_cast<SetThreadDescriptionFn>(reinterpret_cast<void*>(
                    GetProcAddress(GetModuleHandleW(L"kernel32.dll"), "SetThreadDescription")))) {
                set(GetCurrentThread(), L"DvdRead");
            }
#endif
            Worker();
        }).detach();
    });
    job->issued = std::chrono::steady_clock::now();
    try {
        Memory::Write32(job->blockPtr + DVD_CB_OFFSET_TRANSFERRED, 0);
        Memory::Write32(job->blockPtr + DVD_CB_OFFSET_STATE, DVD_STATE_BUSY);
    } catch (const Memory::AccessViolation&) {
    }
    g_issued.push_back(job);
    g_pending.fetch_add(1, std::memory_order_relaxed);
    g_dvdAsyncIssued.fetch_add(1, std::memory_order_relaxed);
    {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_todo.push_back(std::move(job));
    }
    g_cv.notify_one();
}
}  // namespace DvdAsync

// Reads still to be delivered (a save state waits for none).
size_t DVD_HLE_AsyncPending() { return DvdAsync::g_pending.load(std::memory_order_relaxed); }

// The alarm pump: every finished read, in issue order, into guest memory and to the game's callback.
bool DVD_HLE_ProcessCompletions(CpuContext* cpu) {
    using namespace DvdAsync;
    if (g_issued.empty() || !g_issued.front()->done.load(std::memory_order_acquire)) {
        return false;
    }
    bool any = false;
    while (!g_issued.empty() && g_issued.front()->done.load(std::memory_order_acquire)) {
        std::shared_ptr<Job> job = std::move(g_issued.front());
        g_issued.pop_front();
        g_pending.fetch_sub(1, std::memory_order_relaxed);
        g_dvdAsyncDone.fetch_add(1, std::memory_order_relaxed);
        if (!job->ok) {
            ReportDvdReadError(HostPathText(job->entry.hostPath), static_cast<int64_t>(job->offset), job->length,
                               DvdReadContract::Describe(job->failure));
            FailDamagedGameFile(job->entry, job->failure);
        }
        CopyToGuestAsDma(job->bufferPtr, job->data.data(), job->data.size());
        const int32_t result = static_cast<int32_t>(job->data.size());
        try {
            Memory::Write32(job->blockPtr + DVD_CB_OFFSET_TRANSFERRED, static_cast<uint32_t>(result));
            Memory::Write32(job->blockPtr + DVD_CB_OFFSET_STATE, DVD_STATE_END);
        } catch (const Memory::AccessViolation&) {
        }
        if (job->callbackPtr != 0 && TranslatedFunctionRegistry::FindByAddressPtr(job->callbackPtr)) {
            // As the drive's interrupt: on a copy of the interrupted thread's registers, so the callback's exit
            // state never lands in the code the pump interrupted (nand_async.cpp does the same).
            CpuContext callbackCpu = cpu != nullptr ? *cpu : GetPersistentCpuContext();
            if (callbackCpu.gpr[13] == 0) callbackCpu.gpr[13] = 0x808FA520;  // SDA base
            if (callbackCpu.gpr[2] == 0) callbackCpu.gpr[2] = 0x808FC1C0;    // SDA2 base
            callbackCpu.gpr[3] = static_cast<uint32_t>(result);
            callbackCpu.gpr[4] = job->blockPtr;
            CpuContextScope callbackScope(&callbackCpu);
            InvokeIndirectCpu(job->callbackPtr, &callbackCpu);
        }
        CompleteDvdCancelState();
        const auto now = std::chrono::steady_clock::now();
        ++g_statReads;
        g_statBytes += job->data.size();
        g_statMaxReadNanos = std::max(g_statMaxReadNanos, job->readNanos);
        g_statMaxLatencyNanos = std::max<uint64_t>(
            g_statMaxLatencyNanos,
            static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::nanoseconds>(now - job->issued).count()));
        if (g_statSince == std::chrono::steady_clock::time_point{}) g_statSince = now;
        if (now - g_statSince >= std::chrono::seconds(30)) {
            RT_LOGF(RT_TAG_DVD, "async reads: %llu reads %.1f MiB in %.0f s, longest on disk %.1f ms, longest to the callback %.1f ms\n",
                    static_cast<unsigned long long>(g_statReads), g_statBytes / 1048576.0,
                    std::chrono::duration<double>(now - g_statSince).count(), g_statMaxReadNanos / 1e6,
                    g_statMaxLatencyNanos / 1e6);
            g_statReads = g_statBytes = g_statMaxReadNanos = g_statMaxLatencyNanos = 0;
            g_statSince = now;
        }
        any = true;
    }
    return any;
}

// 0x801CAA30 -> DVDReadAsyncPrio (internal)
// HLE: a synchronous read and the callback at once, or with BASARA_DVD_ASYNC=1 the read on the async thread (above).
extern "C" int32_t DVD__ReadAsyncPrio_HLE_8015e74c(uint32_t fileInfoPtr,
                                                   uint32_t bufferPtr,
                                                   int32_t length,
                                                   int32_t offset,
                                                   uint32_t callbackPtr,
                                                   int32_t prio)
{
    if (DvdAsync::Enabled()) {
        const DVDFileEntry* entry = nullptr;
        uint32_t uOffset = 0, uLength = 0;
        int32_t error = 0;
        if (!ResolveFileRead(fileInfoPtr, bufferPtr, length, offset, entry, uOffset, uLength, error)) {
            InvokeDvdCallback(callbackPtr, error, fileInfoPtr);
            CompleteDvdCancelState();
            return 0;
        }
        auto job = std::make_shared<DvdAsync::Job>();
        job->entry = *entry;
        job->offset = uOffset;
        job->length = uLength;
        job->bufferPtr = bufferPtr;
        job->blockPtr = fileInfoPtr;
        job->callbackPtr = callbackPtr;
        DvdAsync::Submit(std::move(job));
        return 1;
    }
    const int32_t bytesRead = DVDReadPrio_8015E834(fileInfoPtr, bufferPtr, length, offset, prio);

    InvokeDvdCallback(callbackPtr, bytesRead, fileInfoPtr);
    CompleteDvdCancelState();
    return bytesRead >= 0 ? 1 : 0;
}
PPC_NATIVE_OVERRIDE(80590260, DVD__ReadAsyncPrio_HLE_8015e74c, int32_t,
         (uint32_t f, uint32_t b, int32_t l, int32_t o, uint32_t cb, int32_t p),
         (f, b, l, o, cb, p));

// 0x801CECC0 -> DVDReadAbsAsyncPrio (internal)
// HLE: resolve the absolute disc offset to a host file and read it.
extern "C" int32_t DVD__ReadAbsAsyncPrio_HLE_801628cc(uint32_t cmdBlockPtr,
                                                      uint32_t bufferPtr,
                                                      int32_t length,
                                                      int32_t offset,
                                                      uint32_t callbackPtr,
                                                      int32_t prio)
{
    (void)prio;
    int32_t bytesRead = -1;
    {
        AbsReadResult readInfo;
        const uint32_t requestedLength = length > 0 ? static_cast<uint32_t>(length) : 0;
        const uint32_t absoluteOffset = static_cast<uint32_t>(offset);
        if (length < 0) {
            bytesRead = DvdReadFatal(cmdBlockPtr, "<unmapped DVD offset>", absoluteOffset, 0,
                                     "negative absolute DVD read length");
        } else if (!ResolveAbsRead(absoluteOffset, requestedLength, readInfo)) {
            bytesRead = DvdReadFatal(cmdBlockPtr, "<unmapped DVD offset>", absoluteOffset,
                                     requestedLength,
                                     "absolute DVD read offset is not mapped to a host file");
        } else if (requestedLength != 0 && readInfo.readLength != requestedLength) {
            bytesRead = DvdReadFatal(cmdBlockPtr, HostPathText(readInfo.entry->hostPath),
                                     readInfo.fileOffset, requestedLength,
                                     "requested range extends beyond the indexed DVD file");
        } else if (requestedLength != 0 && !Memory::Contains(bufferPtr, requestedLength)) {
            bytesRead = DvdReadFatal(cmdBlockPtr, HostPathText(readInfo.entry->hostPath),
                                     readInfo.fileOffset, requestedLength,
                                     "DVD read destination is outside guest memory");
        } else if (DvdAsync::Enabled()) {
            auto job = std::make_shared<DvdAsync::Job>();
            job->entry = *readInfo.entry;
            job->offset = readInfo.fileOffset;
            job->length = readInfo.readLength;
            job->bufferPtr = bufferPtr;
            job->blockPtr = cmdBlockPtr;
            job->callbackPtr = callbackPtr;
            DvdAsync::Submit(std::move(job));
            return 1;
        } else {
            std::vector<uint8_t> tempBuf;
            DvdReadContract::HostReadFailure failure;
            if (!ReadEntryBytes(*readInfo.entry,
                                            readInfo.fileOffset,
                                            readInfo.readLength,
                                            tempBuf,
                                            failure)) {
                ReportDvdReadError(HostPathText(readInfo.entry->hostPath), readInfo.fileOffset,
                                   readInfo.readLength, DvdReadContract::Describe(failure));
                FailDamagedGameFile(*readInfo.entry, failure);
            } else {
                CopyToGuestAsDma(bufferPtr, tempBuf.data(), tempBuf.size());
                bytesRead = static_cast<int32_t>(tempBuf.size());
            }
        }

        if (bytesRead >= 0) {
            try {
                Memory::Write32(cmdBlockPtr + DVD_CB_OFFSET_STATE, DVD_STATE_END);
                Memory::Write32(cmdBlockPtr + DVD_CB_OFFSET_TRANSFERRED,
                                static_cast<uint32_t>(bytesRead));
            } catch (const Memory::AccessViolation&) {
            }
        }
    }

    InvokeDvdCallback(callbackPtr, bytesRead, cmdBlockPtr);
    CompleteDvdCancelState();
    return bytesRead >= 0 ? 1 : 0;
}
PPC_NATIVE_OVERRIDE(805946B0, DVD__ReadAbsAsyncPrio_HLE_801628cc, int32_t,
         (uint32_t cb, uint32_t b, int32_t l, int32_t o, uint32_t cbfn, int32_t p),
         (cb, b, l, o, cbfn, p));

// ============================================================================
// Low-Level / Core DVD (The "Magic" Handlers)
// ============================================================================

// 0x801D1230 -> DVDLowInit
extern "C" int32_t DVDLowInit_80164848() {
    // Just ensure init is done
    DVDInit_8015EA1C(); 
    return 1;
}
PPC_NATIVE_OVERRIDE(80596700, DVDLowInit_80164848, int32_t, (), ());

extern "C" int32_t DVDLowInquiry_80165A30(uint32_t cmdBlockPtr, uint32_t callback)
{
    // HLE: acknowledge the drive is present. Must mark the command block complete
    // (State = 0) or callers polling this address hang waiting for "Busy" to clear.
    if (cmdBlockPtr) {
        Memory::Write32(cmdBlockPtr + DVD_CB_OFFSET_STATE, DVD_STATE_END);
    }
    CompleteDvdCancelState();

    return 1; // Return 1 to indicate the command was successfully issued.
}
PPC_NATIVE_OVERRIDE(80597940, DVDLowInquiry_80165A30, int32_t, (uint32_t b, uint32_t c), (b, c));

// 0x801D14A0 -> DVDLowReadDiskID
extern "C" int32_t DVDLowReadDiskID_80164AAC(uint32_t diskIdPtr, uint32_t callback) {
    if (diskIdPtr) {
        Memory::Write32(diskIdPtr + 0x00, CurrentDiscGameCode());
        Memory::Write16(diskIdPtr + 0x04, 0x3031);
        Memory::Write8 (diskIdPtr + 0x06, 0x01);
    }
    CompleteDvdCancelState();
    return 1; // Success
}
PPC_NATIVE_OVERRIDE(80596970, DVDLowReadDiskID_80164AAC, int32_t, (uint32_t p, uint32_t c), (p, c));

// 0x801D2F20 -> DVDLowRead (And 0x801D2130 UnencryptedRead)
// The game calls this to read the Disk Header (offset 0) or raw data.
extern "C" int32_t DVDLowRead_80166330(uint32_t buffer, uint32_t length, uint32_t offset, uint32_t callback)
{
    const auto finish = [callback](bool succeeded) {
        const auto completion = DvdReadContract::CompletionFor(succeeded);
        InvokeDvdLowCallback(callback, completion.callbackResult);
        CompleteDvdCancelState();
        return completion.returnValue;
    };

    if (length == 0) {
        return finish(true);
    }

    if (offset == 0 && length >= 0x20) {
        if (!Memory::Contains(buffer, length)) {
            ReportDvdReadError("<synthetic disc header>", offset, length,
                               "DVD read destination is outside guest memory");
            return finish(false);
        }
        Memory::Write32(buffer + 0x00, CurrentDiscGameCode());
        Memory::Write16(buffer + 0x04, 0x3031);     // 01
        GxNotifyGuestRamDmaWrite(buffer, length);
        return finish(true);
    }

    AbsReadResult readInfo;
    if (!ResolveAbsRead(offset, length, readInfo)) {
        ReportDvdReadError("<unmapped DVD offset>", offset, length,
                           "absolute DVD read offset is not mapped to a host file");
        return finish(false);
    }
    if (readInfo.readLength != length) {
        ReportDvdReadError(HostPathText(readInfo.entry->hostPath), readInfo.fileOffset, length,
                           "requested range extends beyond the indexed DVD file");
        return finish(false);
    }
    if (!Memory::Contains(buffer, length)) {
        ReportDvdReadError(HostPathText(readInfo.entry->hostPath), readInfo.fileOffset, length,
                           "DVD read destination is outside guest memory");
        return finish(false);
    }

    std::vector<uint8_t> tempBuf;
    DvdReadContract::HostReadFailure failure;
    if (!ReadEntryBytes(*readInfo.entry,
                                    readInfo.fileOffset,
                                    readInfo.readLength,
                                    tempBuf,
                                    failure)) {
        ReportDvdReadError(HostPathText(readInfo.entry->hostPath), readInfo.fileOffset,
                           readInfo.readLength, DvdReadContract::Describe(failure));
        FailDamagedGameFile(*readInfo.entry, failure);
    }

    CopyToGuestAsDma(buffer, tempBuf.data(), tempBuf.size());
    return finish(true);
}
PPC_NATIVE_OVERRIDE(80598280, DVDLowRead_80166330, int32_t, (uint32_t b, uint32_t l, uint32_t o, uint32_t c), (b, l, o, c));

// UnencryptedRead has the same completion and failure contract as DVDLowRead.
extern "C" int32_t DVDLowUnencryptedRead_80165708(uint32_t b, uint32_t l, uint32_t o, uint32_t c) {
    return DVDLowRead_80166330(b, l, o, c);
}
PPC_NATIVE_OVERRIDE(80597600, DVDLowUnencryptedRead_80165708, int32_t, (uint32_t b, uint32_t l, uint32_t o, uint32_t c), (b, l, o, c));

// ============================================================================
// Other Necessary Stubs
// ============================================================================

extern "C" int32_t DVDCheckDevice_801643FC() { return 1; } // Ready

extern "C" int32_t DVDLowClearCoverInterrupt_80166964(uint32_t cb) { return 1; }
PPC_NATIVE_OVERRIDE(80597490, DVDLowClearCoverInterrupt_80166964, int32_t, (uint32_t cb), (cb));
// Basara: second function with the same DSY hash (called from stateReady with cb=0).
PPC_NATIVE_OVERRIDE(80598A60, DVDLowClearCoverInterrupt_80166964, int32_t, (uint32_t cb), (cb));

