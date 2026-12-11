// disc_read_bench.cpp - desktop timing and checks of GameDisc (runtime/disc), the reader the game uses in Read
// mode (dvd.cpp), on a real ISO, RVZ or WBFS. Windows (llvm-mingw); build with tools/b-disc-bench.sh.
//
//   disc_read_bench list IMAGE                     every file: offset, size, path
//   disc_read_bench sha1 IMAGE OUT [THREADS]       SHA-1 of every file through GameDisc, THREADS readers at once
//   disc_read_bench sha1dir DIR OUT                the same for a folder Dolphin extracted (DIR/sys, DIR/files)
//   disc_read_bench bench IMAGE [options]          a battle load with a stream read beside it
//
// bench options:
//   --io buffered|unbuffered   unbuffered (FILE_FLAG_NO_BUFFERING): every read comes from the drive, as on a
//                              phone whose page cache doesn't hold the image ("cold")
//   --latency US --mbps N      add US microseconds and size/N MB/s to every image read (a phone's storage
//                              behind FUSE, roughly); spins, so it costs a core like a blocking read wouldn't
//   --runs N                   runs, each with a new GameDisc (default 2: the second finds the OS cache warm)
//   --reuse                    one GameDisc for every run, as in the game (later runs find its cache)
//   --piece KIB                the scene's files are read in pieces of this size (0: each file in one read)
//   --stream SUBSTR            the file streamed beside the load (default: a BGM .dspw), 32 KiB at a time
//   --stream-ms MS             every MS milliseconds (default 2)
//   --movie SUBSTR             also play this file alone: 64 KiB reads with 2 ms of "decoding" between them
//   --work US                  "parsing" between two scene files (default 300 us)
#include "disc_extract.h"  // runtime/disc, or the one b-disc-bench.sh is given

#define WIN32_LEAN_AND_MEAN
#include <windows.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace {

using Clock = std::chrono::steady_clock;
double Ms(Clock::duration d) { return std::chrono::duration<double, std::milli>(d).count(); }

void Spin(double micros) {
    if (micros <= 0) return;
    const auto until = Clock::now() + std::chrono::nanoseconds(static_cast<long long>(micros * 1000));
    while (Clock::now() < until) {
        YieldProcessor();
    }
}

// --- the image file ---------------------------------------------------------------------------

struct IoModel {
    bool unbuffered = false;
    double latencyUs = 0;
    double mbps = 0;
};

disc::ReadAt OpenImage(const std::string& path, const IoModel& model) {
    const std::wstring wide = std::filesystem::path(path).wstring();
    // Overlapped, so reads from several threads run at once as pread does on a phone (a synchronous handle
    // serializes them).
    const DWORD flags = FILE_ATTRIBUTE_NORMAL | FILE_FLAG_OVERLAPPED | (model.unbuffered ? FILE_FLAG_NO_BUFFERING : 0);
    HANDLE file = CreateFileW(wide.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, flags, nullptr);
    if (file == INVALID_HANDLE_VALUE) return {};
    auto shared = std::shared_ptr<void>(file, [](void* h) { CloseHandle(h); });
    return [shared, model](uint64_t offset, void* out, size_t size) {
        Spin(model.latencyUs + (model.mbps > 0 ? static_cast<double>(size) / model.mbps : 0.0));
        // Positional reads, each waited for on this thread's own event.
        thread_local HANDLE event = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        const auto readAt = [&](uint64_t at, void* into, size_t want, size_t& got) {
            got = 0;
            while (got < want) {
                OVERLAPPED ov{};
                ov.Offset = static_cast<DWORD>(at + got);
                ov.OffsetHigh = static_cast<DWORD>((at + got) >> 32);
                ov.hEvent = event;
                DWORD n = 0;
                const DWORD ask = static_cast<DWORD>(std::min<size_t>(want - got, 1u << 30));
                if (!ReadFile(shared.get(), static_cast<char*>(into) + got, ask, nullptr, &ov) &&
                    GetLastError() != ERROR_IO_PENDING) {
                    return;
                }
                if (!GetOverlappedResult(shared.get(), &ov, &n, TRUE) || n == 0) return;
                got += n;
            }
        };
        size_t got = 0;
        if (!model.unbuffered) {
            readAt(offset, out, size, got);
            return got == size;
        }
        // Unbuffered: sector-aligned offsets, sizes and buffer.
        constexpr uint64_t kAlign = 4096;
        const uint64_t start = offset & ~(kAlign - 1);
        const uint64_t end = (offset + size + kAlign - 1) & ~(kAlign - 1);
        thread_local void* bounce = nullptr;
        thread_local size_t bounceSize = 0;
        if (bounceSize < end - start) {
            if (bounce != nullptr) VirtualFree(bounce, 0, MEM_RELEASE);
            bounceSize = static_cast<size_t>(std::max<uint64_t>(end - start, 4u << 20));
            bounce = VirtualAlloc(nullptr, bounceSize, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
        }
        readAt(start, bounce, static_cast<size_t>(end - start), got);
        if (got < offset + size - start) return false;
        std::memcpy(out, static_cast<char*>(bounce) + (offset - start), size);
        return true;
    };
}

std::unique_ptr<disc::GameDisc> OpenDisc(const std::string& path, const IoModel& model) {
    disc::ReadAt read = OpenImage(path, model);
    if (!read) {
        std::fprintf(stderr, "can't open %s\n", path.c_str());
        std::exit(2);
    }
    std::string message;
    auto disc = disc::GameDisc::Open(read, message);
    if (!disc) {
        std::fprintf(stderr, "GameDisc::Open: %s\n", message.c_str());
        std::exit(2);
    }
    return disc;
}

// --- SHA-1 ------------------------------------------------------------------------------------

class Sha1 {
public:
    void Update(const uint8_t* data, size_t size) {
        total_ += size;
        while (size != 0) {
            const size_t take = std::min(size, 64 - fill_);
            std::memcpy(block_ + fill_, data, take);
            fill_ += take, data += take, size -= take;
            if (fill_ == 64) {
                Block(block_);
                fill_ = 0;
            }
        }
    }
    std::string Hex() {
        const uint64_t bits = total_ * 8;
        const uint8_t one = 0x80, zero = 0;
        Update(&one, 1);
        while (fill_ != 56) Update(&zero, 1);
        uint8_t length[8];
        for (int i = 0; i < 8; ++i) length[i] = static_cast<uint8_t>(bits >> (56 - 8 * i));
        Update(length, 8);
        char text[41];
        for (int i = 0; i < 5; ++i) std::snprintf(text + i * 8, 9, "%08x", h_[i]);
        return text;
    }

private:
    static uint32_t Rol(uint32_t v, int n) { return v << n | v >> (32 - n); }
    void Block(const uint8_t* p) {
        uint32_t w[80];
        for (int i = 0; i < 16; ++i) w[i] = uint32_t{p[i * 4]} << 24 | uint32_t{p[i * 4 + 1]} << 16 | uint32_t{p[i * 4 + 2]} << 8 | p[i * 4 + 3];
        for (int i = 16; i < 80; ++i) w[i] = Rol(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1);
        uint32_t a = h_[0], b = h_[1], c = h_[2], d = h_[3], e = h_[4];
        for (int i = 0; i < 80; ++i) {
            uint32_t f, k;
            if (i < 20) f = (b & c) | (~b & d), k = 0x5A827999;
            else if (i < 40) f = b ^ c ^ d, k = 0x6ED9EBA1;
            else if (i < 60) f = (b & c) | (b & d) | (c & d), k = 0x8F1BBCDC;
            else f = b ^ c ^ d, k = 0xCA62C1D6;
            const uint32_t t = Rol(a, 5) + f + e + k + w[i];
            e = d, d = c, c = Rol(b, 30), b = a, a = t;
        }
        h_[0] += a, h_[1] += b, h_[2] += c, h_[3] += d, h_[4] += e;
    }
    uint32_t h_[5] = {0x67452301, 0xEFCDAB89, 0x98BADCFE, 0x10325476, 0xC3D2E1F0};
    uint8_t block_[64];
    size_t fill_ = 0;
    uint64_t total_ = 0;
};

void WriteSorted(std::map<std::string, std::string>& lines, const char* out) {
    std::FILE* file = std::fopen(out, "wb");
    for (const auto& [path, line] : lines) std::fprintf(file, "%s\n", line.c_str());
    std::fclose(file);
}

int Sha1Image(const std::string& image, const char* out, int threads) {
    auto disc = OpenDisc(image, {});
    const auto& files = disc->Files();
    std::atomic<size_t> next{0};
    std::atomic<int> failed{0};
    std::mutex mutex;
    std::map<std::string, std::string> lines;
    const auto start = Clock::now();
    std::vector<std::thread> workers;
    for (int t = 0; t < threads; ++t) {
        workers.emplace_back([&, t] {
            std::vector<uint8_t> buffer;
            // Each thread reads in its own piece size, so pieces are split at many different places.
            const size_t sizes[] = {4 << 20, 1 << 20, 96 << 10, 333333, 32 << 10, 2 << 20, 7777, 512 << 10};
            const size_t step = sizes[t % 8];
            buffer.resize(step);
            for (size_t i; (i = next.fetch_add(1)) < files.size();) {
                const disc::DiscFile& f = files[i];
                Sha1 sha;
                std::string error;
                for (uint64_t done = 0; done < f.size;) {
                    const size_t take = static_cast<size_t>(std::min<uint64_t>(step, f.size - done));
                    if (!disc->Read(f.offset + done, buffer.data(), take, &error)) {
                        std::printf("FAIL %s: %s\n", f.path.c_str(), error.c_str());
                        ++failed;
                        break;
                    }
                    sha.Update(buffer.data(), take);
                    done += take;
                }
                char size[24];
                std::snprintf(size, sizeof(size), "%llu", static_cast<unsigned long long>(f.size));
                std::lock_guard lock(mutex);
                lines[f.path] = sha.Hex() + "  " + size + "  " + f.path;
            }
        });
    }
    for (auto& w : workers) w.join();
    WriteSorted(lines, out);
    const disc::ReadStats s = disc->Stats();
    std::printf("%zu files, %d failed, %.1f s with %d thread(s); %llu pieces decoded, %llu hits, %llu ahead (%llu used)\n",
                files.size(), failed.load(), Ms(Clock::now() - start) / 1000, threads,
                static_cast<unsigned long long>(s.decoded), static_cast<unsigned long long>(s.hits),
                static_cast<unsigned long long>(s.ahead), static_cast<unsigned long long>(s.aheadUsed));
    return failed != 0;
}

int Sha1Dir(const std::string& dir, const char* out) {
    namespace fs = std::filesystem;
    std::map<std::string, std::string> lines;
    std::vector<uint8_t> buffer(4 << 20);
    for (const char* top : {"sys", "files"}) {
        for (const auto& entry : fs::recursive_directory_iterator(fs::path(dir) / top)) {
            if (!entry.is_regular_file()) continue;
            const std::string rel = fs::relative(entry.path(), dir).generic_string();
            std::ifstream in(entry.path(), std::ios::binary);
            Sha1 sha;
            uint64_t size = 0;
            while (in) {
                in.read(reinterpret_cast<char*>(buffer.data()), static_cast<std::streamsize>(buffer.size()));
                const size_t got = static_cast<size_t>(in.gcount());
                sha.Update(buffer.data(), got);
                size += got;
            }
            lines[rel] = sha.Hex() + "  " + std::to_string(size) + "  " + rel;
        }
    }
    WriteSorted(lines, out);
    std::printf("%zu files\n", lines.size());
    return 0;
}

// --- the timed workload -----------------------------------------------------------------------

// A battle load, as far as the disc shows it (about 20 MiB): the battle archive, stage 5, two generals
// (Date and Sanada: body, model, first weapon, faces), five enemy soldier sets, two effect sets and the
// stage's messages, in that order. Each entry is a path prefix.
const char* const kScene[] = {
    "files/nativeWii/rom/battle.arc",
    "files/nativeWii/rom/stage/st005/st005.arc",
    "files/nativeWii/rom/stage/st005/m005.arc",
    "files/nativeWii/rom/player/pl000/pl000.arc",
    "files/nativeWii/rom/player/pl000/pl000_def.arc",
    "files/nativeWii/rom/player/pl000/pl000_model.arc",
    "files/nativeWii/rom/player/pl000/pl000_wep00.arc",
    "files/nativeWii/rom/player/pl000/pl000_epl.arc",
    "files/nativeWii/rom/player/pl000/pl000_ev_face.arc",
    "files/nativeWii/rom/player/pl000/pl000_ev_hand.arc",
    "files/nativeWii/rom/player/pl000/pl000_b.arc",
    "files/nativeWii/rom/player/pl000/pl000_bb.arc",
    "files/nativeWii/rom/player/pl000/pl000_ab.arc",
    "files/nativeWii/rom/player/pl000/pl000_lb.arc",
    "files/nativeWii/rom/player/pl003/pl003.arc",
    "files/nativeWii/rom/player/pl003/pl003_def.arc",
    "files/nativeWii/rom/player/pl003/pl003_model.arc",
    "files/nativeWii/rom/player/pl003/pl003_wep00.arc",
    "files/nativeWii/rom/player/pl003/pl003_epl.arc",
    "files/nativeWii/rom/player/pl003/pl003_ev_face.arc",
    "files/nativeWii/rom/player/pl003/pl003_ev_hand.arc",
    "files/nativeWii/rom/player/pl003/pl003_b.arc",
    "files/nativeWii/rom/player/pl003/pl003_bb.arc",
    "files/nativeWii/rom/player/pl003/pl003_ab.arc",
    "files/nativeWii/rom/player/pl003/pl003_lb.arc",
    "files/nativeWii/rom/enemy/a00.arc",
    "files/nativeWii/rom/enemy/a01.arc",
    "files/nativeWii/rom/enemy/a02.arc",
    "files/nativeWii/rom/enemy/a05.arc",
    "files/nativeWii/rom/enemy/a10.arc",
    "files/nativeWii/rom/effect/efc_ar005.arc",
    "files/nativeWii/rom/effect/efc_ar000.arc",
    "files/nativeWii/rom/jpn/msg/m005_",
};

std::vector<const disc::DiscFile*> Match(const disc::GameDisc& disc, const std::string& prefix) {
    std::vector<const disc::DiscFile*> out;
    for (const disc::DiscFile& f : disc.Files()) {
        if (f.path.rfind(prefix, 0) == 0) out.push_back(&f);
    }
    return out;
}

const disc::DiscFile* Find(const disc::GameDisc& disc, const std::string& substring) {
    for (const disc::DiscFile& f : disc.Files()) {
        if (f.path.find(substring) != std::string::npos) return &f;
    }
    return nullptr;
}

struct Options {
    IoModel io;
    int runs = 2;
    bool reuse = false;
    size_t pieceKiB = 0;
    std::string stream = "sound/stream/bgm/data/bgm_bs000";
    std::string movie;
    double workUs = 300;
    int streamMs = 2;
};

struct Latencies {
    std::vector<double> ms;
    double Percentile(double p) {
        if (ms.empty()) return 0;
        std::sort(ms.begin(), ms.end());
        return ms[std::min(ms.size() - 1, static_cast<size_t>(p * static_cast<double>(ms.size())))];
    }
    double Max() { return ms.empty() ? 0 : *std::max_element(ms.begin(), ms.end()); }
    double Sum() {
        double s = 0;
        for (double v : ms) s += v;
        return s;
    }
};

disc::ReadStats Since(const disc::ReadStats& before, disc::ReadStats s) {
    s.reads -= before.reads, s.bytes -= before.bytes, s.readNanos -= before.readNanos;
    s.waitNanos -= before.waitNanos, s.ioCalls -= before.ioCalls, s.ioBytes -= before.ioBytes;
    s.ioNanos -= before.ioNanos, s.decodeNanos -= before.decodeNanos, s.junkNanos -= before.junkNanos;
    s.decoded -= before.decoded, s.hits -= before.hits, s.ahead -= before.ahead, s.aheadUsed -= before.aheadUsed;
    return s;
}

void PrintStats(const char* label, const disc::ReadStats& s) {
    const double hitRate = s.decoded + s.hits ? 100.0 * static_cast<double>(s.hits) / static_cast<double>(s.decoded + s.hits) : 0;
    std::printf("  %s: %llu reads %.1f MiB in %.1f ms (wait %.1f ms) | io %llu calls %.1f MiB %.1f ms | decode %.1f ms | "
                "junk %.2f ms | pieces %llu decoded, %llu hits (%.0f%%), ahead %llu (used %llu)\n",
                label, static_cast<unsigned long long>(s.reads), static_cast<double>(s.bytes) / (1 << 20), s.readNanos / 1e6,
                s.waitNanos / 1e6, static_cast<unsigned long long>(s.ioCalls), static_cast<double>(s.ioBytes) / (1 << 20),
                s.ioNanos / 1e6, s.decodeNanos / 1e6, s.junkNanos / 1e6, static_cast<unsigned long long>(s.decoded),
                static_cast<unsigned long long>(s.hits), hitRate, static_cast<unsigned long long>(s.ahead),
                static_cast<unsigned long long>(s.aheadUsed));
}

int Bench(const std::string& image, const Options& options) {
    std::unique_ptr<disc::GameDisc> kept;
    for (int run = 1; run <= options.runs; ++run) {
        std::unique_ptr<disc::GameDisc> fresh;
        if (!options.reuse || !kept) (options.reuse ? kept : fresh) = OpenDisc(image, options.io);
        disc::GameDisc* disc = options.reuse ? kept.get() : fresh.get();
        std::vector<const disc::DiscFile*> scene;
        for (const char* prefix : kScene) {
            const auto found = Match(*disc, prefix);
            scene.insert(scene.end(), found.begin(), found.end());
        }
        uint64_t sceneBytes = 0;
        for (const auto* f : scene) sceneBytes += f->size;
        const disc::DiscFile* stream = Find(*disc, options.stream);
        const disc::ReadStats runStart = disc->Stats();

        // The stream: 32 KiB every streamMs from the start of the load to its end, its read times kept.
        std::atomic<bool> loading{true};
        Latencies streamLat;
        std::thread streamer([&] {
            if (stream == nullptr) return;
            std::vector<uint8_t> buffer(32 << 10);
            uint64_t at = 0;
            auto next = Clock::now();
            while (loading.load()) {
                const size_t take = static_cast<size_t>(std::min<uint64_t>(buffer.size(), stream->size - at));
                const auto t0 = Clock::now();
                disc->Read(stream->offset + at, buffer.data(), take);
                streamLat.ms.push_back(Ms(Clock::now() - t0));
                at = (at + take) % stream->size;
                next += std::chrono::milliseconds(options.streamMs);
                std::this_thread::sleep_until(next);
            }
        });

        // The load: every scene file, read whole (or in pieces), with a little parsing between files.
        Latencies sceneLat;
        std::vector<uint8_t> buffer;
        const auto t0 = Clock::now();
        for (const auto* f : scene) {
            const size_t step = options.pieceKiB ? options.pieceKiB << 10 : static_cast<size_t>(std::max<uint64_t>(f->size, 1));
            buffer.resize(step);
            for (uint64_t done = 0; done < f->size;) {
                const size_t take = static_cast<size_t>(std::min<uint64_t>(step, f->size - done));
                const auto r0 = Clock::now();
                std::string error;
                if (!disc->Read(f->offset + done, buffer.data(), take, &error)) {
                    std::printf("FAIL %s: %s\n", f->path.c_str(), error.c_str());
                    return 1;
                }
                sceneLat.ms.push_back(Ms(Clock::now() - r0));
                done += take;
            }
            Spin(options.workUs);
        }
        const double loadMs = Ms(Clock::now() - t0);
        loading = false;
        streamer.join();
        const disc::ReadStats afterLoad = Since(runStart, disc->Stats());

        std::printf("run %d: scene %zu files %.1f MiB loaded in %.1f ms (reads %.1f ms, longest %.2f ms); stream %zu reads "
                    "p50 %.3f p99 %.3f max %.3f ms\n",
                    run, scene.size(), static_cast<double>(sceneBytes) / (1 << 20), loadMs, sceneLat.Sum(), sceneLat.Max(),
                    streamLat.ms.size(), streamLat.Percentile(0.5), streamLat.Percentile(0.99), streamLat.Max());
        PrintStats("load+stream", afterLoad);

        if (!options.movie.empty()) {
            const disc::DiscFile* movie = Find(*disc, options.movie);
            if (movie != nullptr) {
                const disc::ReadStats before = disc->Stats();
                Latencies movieLat;
                std::vector<uint8_t> chunk(64 << 10);
                const uint64_t limit = std::min<uint64_t>(movie->size, 24u << 20);
                const auto m0 = Clock::now();
                for (uint64_t at = 0; at < limit; at += chunk.size()) {
                    const size_t take = static_cast<size_t>(std::min<uint64_t>(chunk.size(), limit - at));
                    const auto r0 = Clock::now();
                    disc->Read(movie->offset + at, chunk.data(), take);
                    movieLat.ms.push_back(Ms(Clock::now() - r0));
                    Spin(2000);  // the movie decoder's work on those bytes
                }
                const double total = Ms(Clock::now() - m0);
                const disc::ReadStats s = Since(before, disc->Stats());
                std::printf("  movie %s: %.1f MiB in %.1f ms, reads %.1f ms in all (p50 %.3f p99 %.3f max %.3f ms)\n",
                            movie->path.c_str(), static_cast<double>(limit) / (1 << 20), total, movieLat.Sum(),
                            movieLat.Percentile(0.5), movieLat.Percentile(0.99), movieLat.Max());
                PrintStats("movie", s);
            }
        }
    }
    return 0;
}

}  // namespace

int main(int argc, char** argv) {
    if (argc < 3) {
        std::fprintf(stderr, "usage: see the top of disc_read_bench.cpp\n");
        return 2;
    }
    const std::string command = argv[1];
    if (command == "list") {
        auto disc = OpenDisc(argv[2], {});
        for (const disc::DiscFile& f : disc->Files()) {
            std::printf("%010llx %10llu %s\n", static_cast<unsigned long long>(f.offset),
                        static_cast<unsigned long long>(f.size), f.path.c_str());
        }
        return 0;
    }
    if (command == "sha1" && argc >= 4) return Sha1Image(argv[2], argv[3], argc > 4 ? std::atoi(argv[4]) : 1);
    if (command == "sha1dir" && argc >= 4) return Sha1Dir(argv[2], argv[3]);
    if (command == "bench") {
        Options options;
        for (int i = 3; i < argc; ++i) {
            const std::string a = argv[i];
            const auto value = [&] { return i + 1 < argc ? std::string(argv[++i]) : std::string(); };
            if (a == "--io") options.io.unbuffered = value() == "unbuffered";
            else if (a == "--latency") options.io.latencyUs = std::stod(value());
            else if (a == "--mbps") options.io.mbps = std::stod(value());
            else if (a == "--runs") options.runs = std::stoi(value());
            else if (a == "--reuse") options.reuse = true;
            else if (a == "--piece") options.pieceKiB = std::stoul(value());
            else if (a == "--stream") options.stream = value();
            else if (a == "--movie") options.movie = value();
            else if (a == "--work") options.workUs = std::stod(value());
            else if (a == "--stream-ms") options.streamMs = std::stoi(value());
        }
        return Bench(argv[2], options);
    }
    std::fprintf(stderr, "unknown command\n");
    return 2;
}
