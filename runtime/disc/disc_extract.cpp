// disc_extract.cpp - see disc_extract.h. The RVZ layout and its junk generator follow Dolphin's
// docs/WiaAndRvz.md and DiscIO/LaggedFibonacciGenerator. Everything read from the image is untrusted:
// sizes are checked before use and file names can't leave the output folder.
#include "disc_extract.h"

#include <zstd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <deque>
#include <filesystem>
#include <memory>
#include <mutex>
#include <thread>
#include <unordered_map>
#include <utility>
#include <vector>

#if defined(_WIN32)
#include <io.h>
#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#ifndef NOMINMAX
#define NOMINMAX
#endif
#include <windows.h>
#else
#include <fcntl.h>
#include <unistd.h>

#include <cerrno>
#endif
#if defined(__aarch64__)
#include <arm_neon.h>
#if defined(__linux__)
#include <sys/auxv.h>
#endif
#endif

namespace disc {
namespace {

using u8 = uint8_t;
using u16 = uint16_t;
using u32 = uint32_t;
using u64 = uint64_t;

constexpr u64 kBlockTotal = 0x8000;
constexpr u64 kBlockData = 0x7C00;
constexpr u64 kBlockHeader = 0x400;
constexpr u64 kBlocksPerGroup = 64;
constexpr u64 kGroupData = kBlocksPerGroup * kBlockData;

constexpr u32 kWiiMagic = 0x5D1C9EA3;
constexpr u32 kGameCubeMagic = 0xC2339F3D;
constexpr const char* kUnreadable = "Couldn't read all of that file. If it is still copying, wait for it to finish, then try again.";
constexpr const char* kDamaged = "That disc image looks damaged. Make the ISO or RVZ again from your disc.";

// The image offset of this thread's last read: a failure notes it, so a report shows how far into the file
// the damage is (all of it read: a damaged copy; near the end only: a download or copy that didn't finish).
thread_local u64 tl_lastRead = ~u64{0};

struct Failure {
    std::string message;
    unsigned line = 0;  // where in this file it was raised
    u64 at = ~u64{0};   // tl_lastRead then
};

[[noreturn]] void Fail(std::string message, unsigned line = __builtin_LINE()) {
    throw Failure{std::move(message), line, tl_lastRead};
}

// The message with a trace code for reports: " [D535 @0xC1F2A000]", the line and the image offset.
std::string Describe(const Failure& failure) {
    char code[48];
    if (failure.at == ~u64{0}) {
        std::snprintf(code, sizeof(code), " [D%u]", failure.line);
    } else {
        std::snprintf(code, sizeof(code), " [D%u @0x%llX]", failure.line, static_cast<unsigned long long>(failure.at));
    }
    return failure.message + code;
}

u16 Be16(const u8* p) { return static_cast<u16>(p[0] << 8 | p[1]); }
u32 Be32(const u8* p) {
    return static_cast<u32>(p[0]) << 24 | static_cast<u32>(p[1]) << 16 | static_cast<u32>(p[2]) << 8 | p[3];
}
u64 Be64(const u8* p) { return static_cast<u64>(Be32(p)) << 32 | Be32(p + 4); }

void ReadExact(const ReadAt& read, u64 offset, void* out, size_t size) {
    tl_lastRead = offset;
    if (size != 0 && !read(offset, out, size)) Fail(kUnreadable);
}

// GameDisc's ReadStats as they are counted, from any thread.
struct Counters {
    std::atomic<u64> reads{0}, bytes{0}, readNanos{0}, waitNanos{0};
    std::atomic<u64> ioCalls{0}, ioBytes{0}, ioNanos{0}, decodeNanos{0}, junkNanos{0};
    std::atomic<u64> decoded{0}, hits{0}, ahead{0}, aheadUsed{0};

    static u64 Now() {
        return static_cast<u64>(
            std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now().time_since_epoch())
                .count());
    }
    static void Add(std::atomic<u64>& counter, u64 value) { counter.fetch_add(value, std::memory_order_relaxed); }
    ReadStats Snapshot() const {
        ReadStats s;
        const auto get = [](const std::atomic<u64>& c) { return c.load(std::memory_order_relaxed); };
        s.reads = get(reads), s.bytes = get(bytes), s.readNanos = get(readNanos), s.waitNanos = get(waitNanos);
        s.ioCalls = get(ioCalls), s.ioBytes = get(ioBytes), s.ioNanos = get(ioNanos);
        s.decodeNanos = get(decodeNanos), s.junkNanos = get(junkNanos);
        s.decoded = get(decoded), s.hits = get(hits), s.ahead = get(ahead), s.aheadUsed = get(aheadUsed);
        return s;
    }
};

// ReadExact for a piece, counted when `counters` is set (GameDisc's reads; Extract counts nothing).
void ReadPieceBytes(const ReadAt& read, u64 offset, void* out, size_t size, Counters* counters) {
    if (counters == nullptr) return ReadExact(read, offset, out, size);
    const u64 start = Counters::Now();
    ReadExact(read, offset, out, size);
    Counters::Add(counters->ioNanos, Counters::Now() - start);
    Counters::Add(counters->ioCalls, 1);
    Counters::Add(counters->ioBytes, size);
}

// --- AES-128 CBC decryption, for ISOs ----------------------------------------------------------

#if defined(__aarch64__) && defined(__linux__)
// The ARMv8 AES instructions with the equivalent inverse cipher's round keys (as bytes): every
// 64-bit phone has them, and they decrypt a block run about 20 times faster than the tables below,
// which matters when the game reads an ISO in place.
__attribute__((target("aes"))) void DecryptCbcArm(const u8 (*keys)[16], const u8* iv, const u8* in, u8* out, size_t size) {
    uint8x16_t k[11];
    for (int i = 0; i < 11; ++i) k[i] = vld1q_u8(keys[i]);
    uint8x16_t previous = vld1q_u8(iv);
    for (size_t i = 0; i < size; i += 16) {
        const uint8x16_t cipher = vld1q_u8(in + i);
        uint8x16_t s = cipher;
        for (int r = 0; r < 9; ++r) s = vaesimcq_u8(vaesdq_u8(s, k[r]));
        s = veorq_u8(vaesdq_u8(s, k[9]), k[10]);
        vst1q_u8(out + i, veorq_u8(s, previous));
        previous = cipher;
    }
}

bool HasArmAes() {
#ifndef HWCAP_AES
    constexpr unsigned long HWCAP_AES = 1ul << 3;
#endif
    return (getauxval(AT_HWCAP) & HWCAP_AES) != 0;
}
#endif

class Aes128 {
public:
    explicit Aes128(const u8 key[16]) {
        BuildTables();
        u32 w[44];
        for (int i = 0; i < 4; ++i) w[i] = Be32(key + i * 4);
        u32 rcon = 0x01000000;
        for (int i = 4; i < 44; ++i) {
            u32 t = w[i - 1];
            if (i % 4 == 0) {
                t = (t << 8 | t >> 24);
                t = static_cast<u32>(tables().sbox[t >> 24]) << 24 | static_cast<u32>(tables().sbox[t >> 16 & 255]) << 16 |
                    static_cast<u32>(tables().sbox[t >> 8 & 255]) << 8 | tables().sbox[t & 255];
                t ^= rcon;
                rcon = (rcon << 1) ^ ((rcon & 0x80000000) ? 0x1B000000 : 0);
            }
            w[i] = w[i - 4] ^ t;
        }
        // The equivalent inverse cipher: round keys reversed, the middle ones through InvMixColumns.
        for (int round = 0; round <= 10; ++round) {
            for (int c = 0; c < 4; ++c) {
                u32 k = w[(10 - round) * 4 + c];
                if (round != 0 && round != 10) {
                    const Tables& t = tables();
                    k = t.td[t.sbox[k >> 24]] ^ Ror(t.td[t.sbox[k >> 16 & 255]], 8) ^
                        Ror(t.td[t.sbox[k >> 8 & 255]], 16) ^ Ror(t.td[t.sbox[k & 255]], 24);
                }
                keys_[round * 4 + c] = k;
                for (int b = 0; b < 4; ++b) keyBytes_[round][c * 4 + b] = static_cast<u8>(k >> (24 - 8 * b));
            }
        }
    }

    // `size` is a multiple of 16; `iv` is 16 bytes. Works in place.
    void DecryptCbc(const u8* iv, const u8* in, u8* out, size_t size) const {
#if defined(__aarch64__) && defined(__linux__)
        static const bool arm = ArmMatchesTables();
        if (arm) {
            DecryptCbcArm(keyBytes_, iv, in, out, size);
            return;
        }
#endif
        DecryptCbcTables(iv, in, out, size);
    }

private:
#if defined(__aarch64__) && defined(__linux__)
    // The instructions are used only once they decrypt FIPS-197's example like the tables do.
    static bool ArmMatchesTables() {
        if (!HasArmAes()) return false;
        u8 key[16], iv[16] = {}, cipher[64], plain[64], arm[64];
        for (int i = 0; i < 16; ++i) key[i] = static_cast<u8>(i);
        for (int i = 0; i < 64; ++i) cipher[i] = static_cast<u8>(i * 37 + 11);
        const Aes128 aes(key);
        aes.DecryptCbcTables(iv, cipher, plain, sizeof(cipher));
        DecryptCbcArm(aes.keyBytes_, iv, cipher, arm, sizeof(cipher));
        return std::memcmp(plain, arm, sizeof(arm)) == 0;
    }
#endif
    void DecryptCbcTables(const u8* iv, const u8* in, u8* out, size_t size) const {
        u8 previous[16], next[16];
        std::memcpy(previous, iv, 16);
        for (size_t i = 0; i < size; i += 16) {
            std::memcpy(next, in + i, 16);
            DecryptBlock(next, out + i);
            for (int b = 0; b < 16; ++b) out[i + b] ^= previous[b];
            std::memcpy(previous, next, 16);
        }
    }

private:
    struct Tables {
        u8 sbox[256];
        u8 inverse[256];
        u32 td[256];
    };

    static u32 Ror(u32 v, int n) { return v >> n | v << (32 - n); }
    static Tables& tables() {
        static Tables t;
        return t;
    }
    static u8 Mul(u8 a, u8 b) {
        u8 r = 0;
        while (b != 0) {
            if (b & 1) r ^= a;
            a = static_cast<u8>((a << 1) ^ ((a & 0x80) ? 0x1B : 0));
            b >>= 1;
        }
        return r;
    }
    static void BuildTables() {
        static const bool built = [] {
            Tables& t = tables();
            u8 p = 1, q = 1;
            do {
                p = static_cast<u8>(p ^ (p << 1) ^ ((p & 0x80) ? 0x1B : 0));
                q ^= static_cast<u8>(q << 1);
                q ^= static_cast<u8>(q << 2);
                q ^= static_cast<u8>(q << 4);
                if (q & 0x80) q ^= 0x09;
                const auto rotl = [](u8 v, int n) { return static_cast<u8>(v << n | v >> (8 - n)); };
                const u8 s = static_cast<u8>(q ^ rotl(q, 1) ^ rotl(q, 2) ^ rotl(q, 3) ^ rotl(q, 4) ^ 0x63);
                t.sbox[p] = s;
            } while (p != 1);
            t.sbox[0] = 0x63;
            for (int i = 0; i < 256; ++i) t.inverse[t.sbox[i]] = static_cast<u8>(i);
            for (int i = 0; i < 256; ++i) {
                const u8 x = t.inverse[i];
                t.td[i] = static_cast<u32>(Mul(x, 0x0E)) << 24 | static_cast<u32>(Mul(x, 0x09)) << 16 |
                          static_cast<u32>(Mul(x, 0x0D)) << 8 | Mul(x, 0x0B);
            }
            return true;
        }();
        (void)built;
    }

    void DecryptBlock(const u8* in, u8* out) const {
        const Tables& t = tables();
        u32 s0 = Be32(in) ^ keys_[0], s1 = Be32(in + 4) ^ keys_[1], s2 = Be32(in + 8) ^ keys_[2], s3 = Be32(in + 12) ^ keys_[3];
        const auto mix = [&t](u32 a, u32 b, u32 c, u32 d) {
            return t.td[a >> 24] ^ Ror(t.td[b >> 16 & 255], 8) ^ Ror(t.td[c >> 8 & 255], 16) ^ Ror(t.td[d & 255], 24);
        };
        for (int round = 1; round < 10; ++round) {
            const u32* k = keys_ + round * 4;
            const u32 t0 = mix(s0, s3, s2, s1) ^ k[0];
            const u32 t1 = mix(s1, s0, s3, s2) ^ k[1];
            const u32 t2 = mix(s2, s1, s0, s3) ^ k[2];
            const u32 t3 = mix(s3, s2, s1, s0) ^ k[3];
            s0 = t0, s1 = t1, s2 = t2, s3 = t3;
        }
        const auto last = [&t](u32 a, u32 b, u32 c, u32 d, u32 k, u8* o) {
            const u32 v = (static_cast<u32>(t.inverse[a >> 24]) << 24 | static_cast<u32>(t.inverse[b >> 16 & 255]) << 16 |
                           static_cast<u32>(t.inverse[c >> 8 & 255]) << 8 | t.inverse[d & 255]) ^ k;
            o[0] = static_cast<u8>(v >> 24), o[1] = static_cast<u8>(v >> 16), o[2] = static_cast<u8>(v >> 8), o[3] = static_cast<u8>(v);
        };
        const u32* k = keys_ + 40;
        last(s0, s3, s2, s1, k[0], out);
        last(s1, s0, s3, s2, k[1], out + 4);
        last(s2, s1, s0, s3, k[2], out + 8);
        last(s3, s2, s1, s0, k[3], out + 12);
    }

    u32 keys_[44];
    u8 keyBytes_[11][16];
};

// --- the two kinds of image --------------------------------------------------------------------

// The last few decoded pieces of an image (ISO block runs, RVZ chunks) by their index. Extract reads
// in disc order and keeps one; the game reading in place hops between files and keeps more.
class PieceCache {
public:
    explicit PieceCache(size_t count) : pieces_(std::max<size_t>(count, 1)) {}

    // The bytes of piece `key`, or null when it isn't kept.
    const u8* Find(u64 key) {
        for (Piece& piece : pieces_) {
            if (piece.key == key) {
                piece.use = ++clock_;
                return piece.bytes.data();
            }
        }
        return nullptr;
    }
    // The least recently used piece's buffer, emptied for `key`: Keep(key) once it is filled, so a
    // failed fill leaves nothing behind.
    std::vector<u8>& Reuse() {
        Piece* oldest = &pieces_[0];
        for (Piece& piece : pieces_) {
            if (piece.use < oldest->use) oldest = &piece;
        }
        oldest->key = kNone;
        filling_ = oldest;
        return oldest->bytes;
    }
    const u8* Keep(u64 key) {
        filling_->key = key;
        filling_->use = ++clock_;
        return filling_->bytes.data();
    }

private:
    static constexpr u64 kNone = ~u64{0};
    struct Piece {
        u64 key = kNone;
        u64 use = 0;
        std::vector<u8> bytes;
    };
    std::vector<Piece> pieces_;
    Piece* filling_ = nullptr;
    u64 clock_ = 0;
};

// A piece of the selected partition's data: what is decoded at once (an RVZ chunk, an ISO run of blocks).
struct PieceInfo {
    u64 key = 0;           // unique among the image's pieces
    u64 dataStart = 0;     // the partition data offset of its first byte
    u64 dataSize = 0;      // how much partition data it holds from there
    u64 fileOffset = 0;    // where its stored bytes are (ReadStored)
    u64 fileSize = 0;      // how many (0: none, it is all zeros)
    u64 chunk = 0;         // RVZ: the decoded chunk's size
    u64 regionOffset = 0;  // RVZ: the chunk's offset in its region, for the junk
    u32 lists = 0;         // RVZ: hash exception lists before its data
};

struct Scratch;

class Image {
public:
    virtual ~Image() = default;
    // The disc as pressed, outside the partitions' data.
    virtual void ReadRaw(u64 offset, u8* out, size_t size) = 0;
    // Chooses the partition whose header is at `partition`; its data is then at ReadData's offset 0.
    virtual void SelectPartition(u64 partition, const u8* header) = 0;
    // The selected partition's data, decrypted and without the hash blocks. One thread at a time.
    virtual void ReadData(u64 offset, u8* out, size_t size) = 0;
    // Where piece reads, decodes and cache hits are counted (GameDisc's); null counts nothing.
    virtual void Count(Counters* counters) { counters_ = counters; }

    // The same data by pieces, for GameDisc's reads from many threads at once: these keep no state
    // (each thread brings its own Scratch), once a partition is selected.
    // The size of a decoded piece.
    virtual size_t PieceCapacity() const = 0;
    // The piece holding partition data `offset`; false when the data has no pieces (ReadDirect it).
    virtual bool Locate(u64 offset, PieceInfo& piece) const = 0;
    // Stored bytes of pieces: [offset, offset + size) of the image as their PieceInfo name it.
    virtual void ReadStored(u64 offset, u8* out, size_t size) const = 0;
    // `piece` from its stored bytes (null when it has none) into `out`, PieceCapacity bytes.
    virtual void Decode(const PieceInfo& piece, const u8* stored, u8* out, Scratch& scratch) const = 0;
    // Partition data that has no pieces (Locate false).
    virtual void ReadDirect(u64 offset, u8* out, size_t size) const = 0;
    // "RVZ (Zstandard, 128 KiB chunks)", for the log.
    virtual std::string Kind() const = 0;

protected:
    Counters* counters_ = nullptr;
};

constexpr size_t kPartitionHeaderSize = 0x2C0;
u64 PartitionDataOffset(const u8* header) { return static_cast<u64>(Be32(header + 0x2B8)) << 2; }

class IsoImage final : public Image {
public:
    // `cached` block runs of kRunBlocks (256 KiB) each.
    IsoImage(const ReadAt& read, size_t cached) : read_(read), runs_(cached) {}

    void ReadRaw(u64 offset, u8* out, size_t size) override { ReadExact(read_, offset, out, size); }

    void SelectPartition(u64 partition, const u8* header) override {
        // Discs whose partitions keep no hashes (disc header 0x60 not zero) or no encryption (0x61): a Wii NKit
        // image (.nkit.iso, Nanook's NKit) drops both, so its partition data lies plain and in one piece; a
        // development disc may only skip the encryption. Read as Dolphin does (DiscIO/VolumeWii.cpp,
        // m_has_hashes / m_has_encryption). Junk NKit took out needs nothing: files are found through the FST.
        u8 flags[2];
        ReadExact(read_, 0x60, flags, sizeof(flags));
        hashes_ = flags[0] == 0;
        encrypted_ = flags[1] == 0;
        // The ticket's title key, under the Wii's retail common key; the disc's ID check has already
        // ruled out everything that isn't this retail game.
        static constexpr u8 kCommonKey[16] = {0xEB, 0xE4, 0x2A, 0x22, 0x5E, 0x85, 0x93, 0xE4,
                                              0x48, 0xD9, 0xC5, 0x45, 0x73, 0x81, 0xAA, 0xF7};
        u8 iv[16] = {};
        std::memcpy(iv, header + 0x1DC, 8);
        u8 titleKey[16];
        Aes128(kCommonKey).DecryptCbc(iv, header + 0x1BF, titleKey, 16);
        aes_ = std::make_unique<Aes128>(titleKey);
        dataStart_ = partition + PartitionDataOffset(header);
        dataSize_ = static_cast<u64>(Be32(header + 0x2BC)) << 2;
    }

    void ReadData(u64 offset, u8* out, size_t size) override {
        if (!hashes_) {
            ReadExact(read_, dataStart_ + offset, out, size);
            return;
        }
        while (size != 0) {
            PieceInfo piece;
            Locate(offset, piece);
            const u8* run = LoadRun(piece);
            const size_t take = static_cast<size_t>(std::min<u64>(size, piece.dataStart + piece.dataSize - offset));
            std::memcpy(out, run + (offset - piece.dataStart), take);
            offset += take;
            out += take;
            size -= take;
        }
    }

    size_t PieceCapacity() const override { return kRunBlocks * kBlockData; }

    bool Locate(u64 offset, PieceInfo& piece) const override {
        if (!hashes_) return false;
        const u64 index = offset / (kRunBlocks * kBlockData);
        // An image can end with its partition, inside the last run (the Indonesian translation's ISOs
        // do): only the blocks the partition has are read, the rest of the run is zeros.
        const u64 start = index * kRunBlocks * kBlockTotal;
        u64 blocks = kRunBlocks;
        if (dataSize_ != 0 && start + blocks * kBlockTotal > dataSize_) {
            blocks = dataSize_ > start ? (dataSize_ - start) / kBlockTotal : 0;
        }
        piece = {};
        piece.key = index;
        piece.dataStart = index * kRunBlocks * kBlockData;
        piece.dataSize = kRunBlocks * kBlockData;
        piece.fileOffset = dataStart_ + start;
        piece.fileSize = blocks * kBlockTotal;
        return true;
    }

    void ReadStored(u64 offset, u8* out, size_t size) const override { ReadPieceBytes(read_, offset, out, size, counters_); }

    void Decode(const PieceInfo& piece, const u8* stored, u8* out, Scratch&) const override { DecodeRun(piece, stored, out); }

    void ReadDirect(u64 offset, u8* out, size_t size) const override { ReadExact(read_, dataStart_ + offset, out, size); }

    std::string Kind() const override {
        return !hashes_ ? "ISO (no hashes: NKit)" : encrypted_ ? "ISO" : "ISO (not encrypted)";
    }

private:
    // Blocks are decrypted a run at a time: each has its own IV, so a run needn't be a whole group,
    // and a small one keeps a read in place from decrypting far more than it asked for.
    static constexpr u64 kRunBlocks = 8;

    void DecodeRun(const PieceInfo& piece, const u8* stored, u8* out) const {
        const u64 decodeStart = counters_ != nullptr ? Counters::Now() : 0;
        const u64 blocks = piece.fileSize / kBlockTotal;
        for (u64 b = 0; b < blocks; ++b) {
            const u8* block = stored + b * kBlockTotal;
            if (encrypted_) {
                // Each block's data is chained from an IV kept in its still-encrypted hash area.
                aes_->DecryptCbc(block + 0x3D0, block + kBlockHeader, out + b * kBlockData, kBlockData);
            } else {
                std::memcpy(out + b * kBlockData, block + kBlockHeader, kBlockData);
            }
        }
        std::memset(out + blocks * kBlockData, 0, static_cast<size_t>((kRunBlocks - blocks) * kBlockData));
        if (counters_ != nullptr) Counters::Add(counters_->decodeNanos, Counters::Now() - decodeStart);
    }

    const u8* LoadRun(const PieceInfo& piece) {
        if (const u8* run = runs_.Find(piece.key)) return run;
        std::vector<u8>& run = runs_.Reuse();
        run.resize(PieceCapacity());
        stored_.resize(static_cast<size_t>(piece.fileSize));
        ReadExact(read_, piece.fileOffset, stored_.data(), stored_.size());
        DecodeRun(piece, stored_.data(), run.data());
        return runs_.Keep(piece.key);
    }

    const ReadAt& read_;
    std::unique_ptr<Aes128> aes_;
    bool hashes_ = true;     // the partition data is in 0x8000-byte blocks with their hash areas
    bool encrypted_ = true;  // and those blocks' data is encrypted
    u64 dataStart_ = 0;
    u64 dataSize_ = 0;  // the partition's encrypted size, from its header (0: unknown)
    PieceCache runs_;
    std::vector<u8> stored_;
};

// --- WBFS (Wii Backup Manager, USB loaders) ------------------------------------------------------------

// One disc in a WBFS container, read as the ISO it stands for. The container starts with a header ("WBFS",
// its size in hard-disk sectors, the shifts of the hard-disk and WBFS sector sizes, then the disc table);
// the first disc's info follows one hard-disk sector in: a copy of the disc's first 0x100 bytes, then one
// big-endian 16-bit WBFS sector number for every WBFS-sector-sized piece of a dual-layer disc, 0 for a piece
// the backup left out (nothing the game reads: padding and unused space). Dolphin's WbfsBlob.cpp reads it
// the same way. The ISO reader on top decrypts the partition as for an ISO.
class WbfsImage final : public Image {
public:
    WbfsImage(const ReadAt& read, size_t cached)
        : file_(read),
          isoRead_([this](uint64_t offset, void* out, size_t size) { return ReadDisc(offset, static_cast<u8*>(out), size); }),
          iso_(isoRead_, cached) {
        u8 head[13];
        ReadExact(file_, 0, head, sizeof(head));
        const u64 hdSectors = Be32(head + 4);
        const unsigned hdShift = head[8];
        const unsigned wbfsShift = head[9];
        if (hdSectors == 0 || hdShift < 9 || hdShift > 16 || wbfsShift < 15 || wbfsShift > 30) Fail(kDamaged);
        // The container's size, from its header: the first part of a split set (.wbfs with .wbf1, .wbf2 next
        // to it, for FAT32 cards) and a copy cut short are both shorter.
        const u64 fileSize = hdSectors << hdShift;
        u8 last = 0;
        tl_lastRead = fileSize - 1;
        if (!file_(fileSize - 1, &last, 1)) {
            Fail("That WBFS file is incomplete, or the first part of a split one (.wbf1 files next to it). Copy "
                 "it again, or join it into one .wbfs (Wii Backup Manager), then choose it again.");
        }
        if (head[12] == 0) Fail("That WBFS file holds no game.");
        sectorShift_ = wbfsShift;
        constexpr u64 kDualLayerBytes = u64{143432} * 2 * kBlockTotal;
        const u64 count = kDualLayerBytes >> wbfsShift;
        std::vector<u8> raw(static_cast<size_t>(count * 2));
        ReadExact(file_, (u64{1} << hdShift) + 0x100, raw.data(), raw.size());
        table_.resize(static_cast<size_t>(count));
        u64 highest = 0;
        for (size_t i = 0; i < table_.size(); ++i) {
            table_[i] = Be16(raw.data() + i * 2);
            highest = std::max<u64>(highest, table_[i]);
        }
        if (table_.empty() || table_[0] == 0 || ((highest + 1) << wbfsShift) > fileSize) Fail(kDamaged);
    }

    void ReadRaw(u64 offset, u8* out, size_t size) override { iso_.ReadRaw(offset, out, size); }
    void SelectPartition(u64 partition, const u8* header) override { iso_.SelectPartition(partition, header); }
    void ReadData(u64 offset, u8* out, size_t size) override { iso_.ReadData(offset, out, size); }
    void Count(Counters* counters) override { iso_.Count(counters); }
    size_t PieceCapacity() const override { return iso_.PieceCapacity(); }
    bool Locate(u64 offset, PieceInfo& piece) const override { return iso_.Locate(offset, piece); }
    void ReadStored(u64 offset, u8* out, size_t size) const override { iso_.ReadStored(offset, out, size); }
    void Decode(const PieceInfo& piece, const u8* stored, u8* out, Scratch& scratch) const override {
        iso_.Decode(piece, stored, out, scratch);
    }
    void ReadDirect(u64 offset, u8* out, size_t size) const override { iso_.ReadDirect(offset, out, size); }
    std::string Kind() const override { return "WBFS"; }

private:
    // `size` bytes of the disc at `offset`: each WBFS sector from where the table puts it, zeros for one left out.
    bool ReadDisc(u64 offset, u8* out, size_t size) const {
        const u64 sectorSize = u64{1} << sectorShift_;
        while (size != 0) {
            const u64 index = offset >> sectorShift_;
            const u64 inSector = offset & (sectorSize - 1);
            const size_t take = static_cast<size_t>(std::min<u64>(size, sectorSize - inSector));
            const u64 sector = index < table_.size() ? table_[static_cast<size_t>(index)] : 0;
            if (sector == 0) {
                std::memset(out, 0, take);
            } else if (!file_((sector << sectorShift_) + inSector, out, take)) {
                return false;
            }
            offset += take;
            out += take;
            size -= take;
        }
        return true;
    }

    const ReadAt& file_;
    std::vector<u16> table_;
    unsigned sectorShift_ = 21;
    ReadAt isoRead_;  // the disc through table_, which iso_ reads (declared before it)
    IsoImage iso_;
};

// The generator of the disc's padding, which RVZ stores as a seed instead of the data.
class LaggedFibonacci {
public:
    void SetSeed(const u8* seed) {
        position_ = 0;
        for (size_t i = 0; i < kSeedWords; ++i) buffer_[i] = Be32(seed + i * 4);
        for (size_t i = kSeedWords; i < kK; ++i) {
            buffer_[i] = (buffer_[i - 17] << 23) ^ (buffer_[i - 16] >> 9) ^ buffer_[i - 1];
        }
        for (u32& x : buffer_) {
            const u32 v = (x & 0xFF00FFFF) | ((x >> 2) & 0x00FF0000);
            x = (v >> 24) | ((v >> 8) & 0xFF00) | ((v << 8) & 0xFF0000) | (v << 24);
        }
        for (int i = 0; i < 4; ++i) Step();
    }
    void Skip(size_t count) {
        position_ += count;
        while (position_ >= kK * 4) {
            Step();
            position_ -= kK * 4;
        }
    }
    void Generate(u8* out, size_t count) {
        while (count != 0) {
            const size_t take = std::min(count, kK * 4 - position_);
            std::memcpy(out, reinterpret_cast<const u8*>(buffer_) + position_, take);
            position_ += take;
            out += take;
            count -= take;
            if (position_ == kK * 4) {
                Step();
                position_ = 0;
            }
        }
    }
    static constexpr size_t kSeedWords = 17;

private:
    static constexpr size_t kK = 521;
    static constexpr size_t kJ = 32;
    void Step() {
        for (size_t i = 0; i < kJ; ++i) buffer_[i] ^= buffer_[i + kK - kJ];
        for (size_t i = kJ; i < kK; ++i) buffer_[i] ^= buffer_[i - kJ];
    }
    u32 buffer_[kK];
    size_t position_ = 0;
};

// What decoding a piece needs besides the image: one per thread decoding at the same time.
struct Scratch {
    Scratch() : zstd(ZSTD_createDCtx()) {}
    ~Scratch() { ZSTD_freeDCtx(zstd); }
    Scratch(const Scratch&) = delete;
    Scratch& operator=(const Scratch&) = delete;
    ZSTD_DCtx* zstd;
    std::vector<u8> stored, inflated;
    LaggedFibonacci junk;
};

class RvzImage final : public Image {
public:
    // `cacheBytes` of decoded chunks are kept (one at least).
    RvzImage(const ReadAt& read, u64 cacheBytes) : read_(read) {
        u8 head[0x48];
        ReadExact(read_, 0, head, sizeof(head));
        // The file's own size is in its header (wia_file_size). A copy or download that has not finished, or
        // stopped early, is named here, when the file is chosen, instead of by a read past its end halfway
        // through a patch install: a Redmi Note 10S and a Redmi 13C (1.0.7) failed at op016_00.mo, 3.39 GB in,
        // on every try, and once at 1.3 GB while the download was still running.
        const u64 fileSize = Be64(head + 0x2C);
        if (fileSize > sizeof(head)) {
            u8 last = 0;
            tl_lastRead = fileSize - 1;
            if (!read_(fileSize - 1, &last, 1)) {
                char text[256];
                std::snprintf(text, sizeof(text),
                              "That RVZ file is incomplete: it should be %llu bytes (%.2f GB). If it is still "
                              "downloading or copying, wait for it to finish; otherwise download or copy it again.",
                              static_cast<unsigned long long>(fileSize), static_cast<double>(fileSize) / 1e9);
                Fail(text);
            }
        }
        const u32 discSize = Be32(head + 0x0C);
        if (discSize < 0xDC || discSize > 0x10000) Fail(kDamaged);
        u8 disc[0xDC];
        ReadExact(read_, sizeof(head), disc, sizeof(disc));
        if (Be32(disc) != 2) Fail("That disc image isn't a Wii game.");
        compression_ = Be32(disc + 0x04);
        if (compression_ != kCompressionNone && compression_ != kCompressionZstd) {
            Fail("That RVZ uses a compression this app can't read. In Dolphin, convert the game to RVZ with "
                 "Zstandard, or to ISO, then choose it again.");
        }
        chunkSize_ = Be32(disc + 0x0C);
        if (chunkSize_ < kBlockTotal || chunkSize_ % kBlockTotal != 0 || chunkSize_ > (u64{64} << 20)) Fail(kDamaged);
        std::memcpy(header_, disc + 0x10, sizeof(header_));

        const u32 partitionCount = Be32(disc + 0x90);
        const u32 partitionEntrySize = Be32(disc + 0x94);
        const u64 partitionsOffset = Be64(disc + 0x98);
        const u32 rawCount = Be32(disc + 0xB4);
        const u64 rawOffset = Be64(disc + 0xB8);
        const u32 rawSize = Be32(disc + 0xC0);
        const u32 groupCount = Be32(disc + 0xC4);
        const u64 groupsOffset = Be64(disc + 0xC8);
        const u32 groupsSize = Be32(disc + 0xD0);
        if (partitionCount > 64 || partitionEntrySize < 0x30 || partitionEntrySize > 0x1000 || rawCount > (1u << 20) ||
            groupCount > (1u << 26)) {
            Fail(kDamaged);
        }

        partitions_.resize(size_t{partitionCount} * partitionEntrySize);
        ReadExact(read_, partitionsOffset, partitions_.data(), partitions_.size());
        partitionEntrySize_ = partitionEntrySize;
        rawEntries_ = ReadTable(rawOffset, rawSize, size_t{rawCount} * kRawEntrySize);
        groups_ = ReadTable(groupsOffset, groupsSize, size_t{groupCount} * kGroupEntrySize);
        chunks_ = std::make_unique<PieceCache>(static_cast<size_t>(cacheBytes / chunkSize_));
    }

    void ReadRaw(u64 offset, u8* out, size_t size) override {
        // The first 0x80 bytes live in the file's disc struct, not in the raw data.
        if (offset < sizeof(header_)) {
            const size_t take = static_cast<size_t>(std::min<u64>(size, sizeof(header_) - offset));
            std::memcpy(out, header_ + offset, take);
            offset += take;
            out += take;
            size -= take;
        }
        while (size != 0) {
            bool found = false;
            for (size_t i = 0; i * kRawEntrySize < rawEntries_.size() && !found; ++i) {
                const u8* e = rawEntries_.data() + i * kRawEntrySize;
                const u64 end = Be64(e) + Be64(e + 8);
                const u64 start = Be64(e) / kBlockTotal * kBlockTotal;
                if (offset < start || offset >= end) continue;
                found = true;
                const size_t took = ReadRegion(offset - start, out, std::min<u64>(size, end - offset), chunkSize_,
                                               Be32(e + 0x10), Be32(e + 0x14), 0);
                offset += took;
                out += took;
                size -= took;
            }
            if (!found) Fail(kDamaged);
        }
    }

    void SelectPartition(u64 partition, const u8* header) override {
        const u64 dataStart = partition + PartitionDataOffset(header);
        selected_ = nullptr;
        for (size_t i = 0; i * partitionEntrySize_ < partitions_.size(); ++i) {
            const u8* e = partitions_.data() + i * partitionEntrySize_;
            if (u64{Be32(e + 0x10)} * kBlockTotal == dataStart) selected_ = e;
        }
        if (selected_ == nullptr) Fail(kDamaged);
    }

    void ReadData(u64 offset, u8* out, size_t size) override {
        while (size != 0) {
            PieceInfo piece;
            Locate(offset, piece);
            const u8* bytes = LoadGroup(piece);
            const size_t take = static_cast<size_t>(std::min<u64>(size, piece.dataStart + piece.dataSize - offset));
            std::memcpy(out, bytes + (offset - piece.dataStart), take);
            offset += take;
            out += take;
            size -= take;
        }
    }

    size_t PieceCapacity() const override { return static_cast<size_t>(chunkSize_ * kBlockData / kBlockTotal); }

    bool Locate(u64 offset, PieceInfo& piece) const override {
        const u64 chunk = chunkSize_ * kBlockData / kBlockTotal;
        const u32 lists = static_cast<u32>(std::max<u64>(1, chunk / kGroupData));
        const u64 base = Be32(selected_ + 0x10);
        for (int d = 0; d < 2; ++d) {
            const u8* e = selected_ + 0x10 + d * 0x10;
            const u64 start = (Be32(e) - base) * kBlockData;
            const u64 end = start + u64{Be32(e + 4)} * kBlockData;
            if (Be32(e) < base || offset < start || offset >= end) continue;
            const u64 index = (offset - start) / chunk;
            if (index >= Be32(e + 12)) Fail(kDamaged);
            GroupPiece(u64{Be32(e + 8)} + index, chunk, index * chunk, lists, piece);
            piece.dataStart = start + index * chunk;
            piece.dataSize = std::min(chunk, end - piece.dataStart);
            return true;
        }
        Fail(kDamaged);
    }

    void ReadStored(u64 offset, u8* out, size_t size) const override { ReadPieceBytes(read_, offset, out, size, counters_); }

    void Decode(const PieceInfo& piece, const u8* stored, u8* out, Scratch& scratch) const override {
        const u8* e = groups_.data() + piece.key * kGroupEntrySize;
        const bool compressed = (Be32(e + 4) & 0x80000000) != 0 && compression_ == kCompressionZstd;
        const u32 packedSize = Be32(e + 8);
        const size_t storedSize = static_cast<size_t>(piece.fileSize);
        const size_t chunk = static_cast<size_t>(piece.chunk);
        if (storedSize == 0) {  // all zeroes
            std::memset(out, 0, chunk);
            return;
        }
        const u8* plain = stored;
        size_t plainSize = storedSize;
        if (compressed) {
            scratch.inflated.resize(MaxPlain(piece.lists, chunk, packedSize));
            const u64 decodeStart = counters_ != nullptr ? Counters::Now() : 0;
            plainSize = Inflate(scratch.zstd, stored, storedSize, scratch.inflated.data(), scratch.inflated.size());
            if (counters_ != nullptr) Counters::Add(counters_->decodeNanos, Counters::Now() - decodeStart);
            plain = scratch.inflated.data();
        }
        // The hash exceptions come first: only the hash blocks need them, and those aren't kept.
        size_t pos = 0;
        for (u32 i = 0; i < piece.lists; ++i) {
            if (pos + 2 > plainSize) Fail(kDamaged);
            pos += 2 + size_t{Be16(plain + pos)} * 22;
        }
        if (!compressed && piece.lists != 0) pos = (pos + 3) & ~size_t{3};
        if (pos > plainSize) Fail(kDamaged);
        size_t written = 0;
        if (packedSize != 0) {
            if (packedSize > plainSize - pos) Fail(kDamaged);
            written = Unpack(plain + pos, packedSize, chunk, piece.regionOffset, out, scratch.junk);
        } else {
            written = std::min(chunk, plainSize - pos);
            std::memcpy(out, plain + pos, written);
        }
        std::memset(out + written, 0, chunk - written);
    }

    void ReadDirect(u64, u8*, size_t) const override { Fail(kDamaged); }  // Locate never says so

    std::string Kind() const override {
        char text[64];
        std::snprintf(text, sizeof(text), "RVZ (%s, %llu KiB chunks)", compression_ == kCompressionZstd ? "Zstandard" : "stored",
                      static_cast<unsigned long long>(chunkSize_ >> 10));
        return text;
    }

private:
    static constexpr u32 kCompressionNone = 0;
    static constexpr u32 kCompressionZstd = 5;
    static constexpr size_t kRawEntrySize = 0x18;
    static constexpr size_t kGroupEntrySize = 12;
    // A block's 0x400 hash bytes are 52 SHA-1 slots at most, each 2 + 20 bytes when it differs.
    static constexpr size_t kMaxExceptionList = 2 + 22 * 52 * kBlocksPerGroup;

    static size_t MaxPlain(u32 lists, size_t chunk, u32 packedSize) {
        return lists * kMaxExceptionList + std::max<size_t>(chunk, packedSize) + 1;
    }

    static size_t Inflate(ZSTD_DCtx* zstd, const u8* in, size_t inSize, u8* out, size_t capacity) {
        ZSTD_DCtx_reset(zstd, ZSTD_reset_session_only);
        ZSTD_inBuffer input{in, inSize, 0};
        ZSTD_outBuffer output{out, capacity, 0};
        while (true) {
            const size_t left = ZSTD_decompressStream(zstd, &output, &input);
            if (ZSTD_isError(left)) Fail(kDamaged);
            if (left == 0) return output.pos;
            if (input.pos == input.size || output.pos == output.size) Fail(kDamaged);
        }
    }

    std::vector<u8> ReadTable(u64 offset, u32 storedSize, size_t size) {
        std::vector<u8> stored(storedSize);
        ReadExact(read_, offset, stored.data(), stored.size());
        if (compression_ == kCompressionNone) {
            if (stored.size() < size) Fail(kDamaged);
            stored.resize(size);
            return stored;
        }
        std::vector<u8> table(size + 1);
        if (Inflate(scratch_.zstd, stored.data(), stored.size(), table.data(), table.size()) != size) Fail(kDamaged);
        table.resize(size);
        return table;
    }

    // Group `group`, which holds a region's data from `regionOffset` in `chunk`-sized groups.
    void GroupPiece(u64 group, u64 chunk, u64 regionOffset, u32 lists, PieceInfo& piece) const {
        if ((group + 1) * kGroupEntrySize > groups_.size()) Fail(kDamaged);
        const u8* e = groups_.data() + group * kGroupEntrySize;
        piece = {};
        piece.key = group;  // group numbers are unique across the raw and partition regions
        piece.fileOffset = u64{Be32(e)} << 2;
        piece.fileSize = Be32(e + 4) & 0x7FFFFFFF;
        piece.chunk = chunk;
        piece.regionOffset = regionOffset;
        piece.lists = lists;
        if (piece.fileSize > MaxPlain(lists, static_cast<size_t>(chunk), Be32(e + 8)) + (64 << 10)) Fail(kDamaged);
    }

    // Copies from `region` (its data split into `chunk`-sized groups) and returns how much.
    size_t ReadRegion(u64 offset, u8* out, u64 size, u64 chunk, u32 firstGroup, u32 groupCount, u32 lists) {
        const u64 index = offset / chunk;
        if (index >= groupCount) Fail(kDamaged);
        PieceInfo piece;
        GroupPiece(u64{firstGroup} + index, chunk, index * chunk, lists, piece);
        const u8* bytes = LoadGroup(piece);
        const u64 inChunk = offset % chunk;
        const size_t take = static_cast<size_t>(std::min(size, chunk - inChunk));
        std::memcpy(out, bytes + inChunk, take);
        return take;
    }

    // The piece, decoded once into the cache (one thread at a time: ReadRaw and ReadData).
    const u8* LoadGroup(const PieceInfo& piece) {
        if (const u8* bytes = chunks_->Find(piece.key)) return bytes;
        std::vector<u8>& out = chunks_->Reuse();
        out.resize(static_cast<size_t>(piece.chunk));
        scratch_.stored.resize(static_cast<size_t>(piece.fileSize));
        ReadExact(read_, piece.fileOffset, scratch_.stored.data(), scratch_.stored.size());
        Decode(piece, scratch_.stored.data(), out.data(), scratch_);
        return chunks_->Keep(piece.key);
    }

    // RVZ packing: runs of stored bytes and of generated padding, each with a size in front. Returns how
    // much of `out` it wrote.
    size_t Unpack(const u8* in, size_t inSize, u64 chunk, u64 dataOffset, u8* out, LaggedFibonacci& junk) const {
        size_t pos = 0;
        u64 written = 0;
        while (written < chunk && pos + 4 <= inSize) {
            const u32 word = Be32(in + pos);
            pos += 4;
            const size_t take = static_cast<size_t>(std::min<u64>(word & 0x7FFFFFFF, chunk - written));
            if (word & 0x80000000) {
                if (pos + LaggedFibonacci::kSeedWords * 4 > inSize) Fail(kDamaged);
                const u64 junkStart = counters_ != nullptr ? Counters::Now() : 0;
                junk.SetSeed(in + pos);
                pos += LaggedFibonacci::kSeedWords * 4;
                junk.Skip(static_cast<size_t>((dataOffset + written) % kBlockTotal));
                junk.Generate(out + written, take);
                if (counters_ != nullptr) Counters::Add(counters_->junkNanos, Counters::Now() - junkStart);
            } else {
                if (take > inSize - pos) Fail(kDamaged);
                std::memcpy(out + written, in + pos, take);
                pos += take;
            }
            written += take;
        }
        return static_cast<size_t>(written);
    }

    const ReadAt& read_;
    Scratch scratch_;  // ReadRaw's and ReadData's (one thread)
    u32 compression_ = 0;
    u64 chunkSize_ = 0;
    u8 header_[0x80] = {};
    std::vector<u8> partitions_;
    size_t partitionEntrySize_ = 0;
    std::vector<u8> rawEntries_;
    std::vector<u8> groups_;
    const u8* selected_ = nullptr;
    std::unique_ptr<PieceCache> chunks_;
};

// `cacheBytes`: how much decoded data to keep (one piece at least).
std::unique_ptr<Image> OpenImage(const ReadAt& read, u64 cacheBytes = 0) {
    u8 start[0x20];
    ReadExact(read, 0, start, sizeof(start));
    if (std::memcmp(start, "RVZ\x01", 4) == 0) return std::make_unique<RvzImage>(read, cacheBytes);
    if (std::memcmp(start, "WBFS", 4) == 0) return std::make_unique<WbfsImage>(read, static_cast<size_t>(cacheBytes >> 18));
    if (std::memcmp(start, "WIA\x01", 4) == 0) {
        Fail("This app reads ISO, RVZ and WBFS files. In Dolphin, convert the game to ISO or RVZ, then choose it again.");
    }
    if (Be32(start + 0x18) == kWiiMagic) return std::make_unique<IsoImage>(read, static_cast<size_t>(cacheBytes >> 18));
    if (Be32(start + 0x1C) == kGameCubeMagic) Fail("That disc image isn't a Wii game.");
    Fail("That file isn't a Wii disc image. Choose an ISO, RVZ or WBFS of the game.");
}

// The offset of the first game partition's header.
u64 FindGamePartition(Image& image) {
    u8 table[0x20];
    image.ReadRaw(0x40000, table, sizeof(table));
    for (int group = 0; group < 4; ++group) {
        const u32 count = Be32(table + group * 8);
        const u64 entries = u64{Be32(table + group * 8 + 4)} << 2;
        if (count > 64) Fail(kDamaged);
        for (u32 i = 0; i < count; ++i) {
            u8 entry[8];
            image.ReadRaw(entries + i * u64{8}, entry, sizeof(entry));
            if (Be32(entry + 4) == 0) return u64{Be32(entry)} << 2;
        }
    }
    Fail(kDamaged);
}

// --- writing the tree --------------------------------------------------------------------------

// One level of a path from the disc. Only this game's plain names are expected.
bool SafeName(const std::string& name) {
    if (name.empty() || name == "." || name == "..") return false;
    for (const char c : name) {
        const auto b = static_cast<unsigned char>(c);
        if (b < 0x20 || b >= 0x7F || c == '/' || c == '\\' || c == ':') return false;
    }
    return true;
}

std::vector<DiscFile> ReadFileList(const std::vector<u8>& fst) {
    if (fst.size() < 12) Fail(kDamaged);
    const u32 count = Be32(fst.data() + 8);
    if (count == 0 || count > fst.size() / 12) Fail(kDamaged);
    const size_t names = size_t{count} * 12;
    std::vector<DiscFile> files;
    struct Folder {
        std::string path;
        u32 end;
    };
    std::vector<Folder> folders{{"files/", count}};
    for (u32 i = 1; i < count; ++i) {
        while (i >= folders.back().end) {
            if (folders.size() == 1) Fail(kDamaged);
            folders.pop_back();
        }
        const u8* e = fst.data() + size_t{i} * 12;
        const size_t nameOffset = names + (Be32(e) & 0xFFFFFF);
        if (nameOffset >= fst.size()) Fail(kDamaged);
        const auto* first = reinterpret_cast<const char*>(fst.data() + nameOffset);
        const size_t length = strnlen(first, fst.size() - nameOffset);
        const std::string name(first, length);
        if (!SafeName(name)) Fail(kDamaged);
        if (e[0] != 0) {
            const u32 end = Be32(e + 8);
            if (end <= i || end > folders.back().end) Fail(kDamaged);
            folders.push_back({folders.back().path + name + "/", end});
        } else {
            files.push_back({folders.back().path + name, u64{Be32(e + 4)} << 2, Be32(e + 8)});
        }
    }
    return files;
}

u64 DolSize(Image& image, u64 offset) {
    u8 header[0x100];
    image.ReadData(offset, header, sizeof(header));
    u64 size = sizeof(header);
    for (int i = 0; i < 18; ++i) {
        size = std::max<u64>(size, u64{Be32(header + i * 4)} + Be32(header + 0x90 + i * 4));
    }
    return size;
}

class Writer {
public:
    Writer(Image& image, const std::string& outDir, u64 total, const Progress& progress)
        : image_(image), root_(outDir), total_(total), progress_(progress), buffer_(1 << 20) {}

    // False when the player cancelled.
    bool Write(const DiscFile& file) {
        namespace fs = std::filesystem;
        const fs::path target = root_ / fs::path(file.path);
        std::error_code ec;
        fs::create_directories(target.parent_path(), ec);
        if (ec) Fail("Couldn't create the game's folder: " + ec.message());
        std::unique_ptr<FILE, int (*)(FILE*)> out(std::fopen(target.string().c_str(), "wb"), &std::fclose);
        if (!out) Fail("Couldn't write " + file.path + ". Check that this phone has free space.");
        u64 offset = file.offset;
        u64 left = file.size;
        while (left != 0) {
            const size_t take = static_cast<size_t>(std::min<u64>(left, buffer_.size()));
            image_.ReadData(offset, buffer_.data(), take);
            if (std::fwrite(buffer_.data(), 1, take, out.get()) != take) {
                Fail("Couldn't write " + file.path + ". Check that this phone has free space.");
            }
            offset += take;
            left -= take;
            done_ += take;
            if (done_ - reported_ >= (u64{16} << 20) && !Report()) return false;
        }
        if (std::fflush(out.get()) != 0) Fail("Couldn't write " + file.path + ". Check that this phone has free space.");
        return true;
    }

    bool Report() {
        reported_ = done_;
        return !progress_ || progress_(done_, total_);
    }

private:
    Image& image_;
    std::filesystem::path root_;
    u64 total_;
    const Progress& progress_;
    std::vector<u8> buffer_;
    u64 done_ = 0;
    u64 reported_ = 0;
};

}  // namespace

bool ReadHeader(const ReadAt& read, uint8_t header[8], std::string& message) {
    try {
        OpenImage(read)->ReadRaw(0, header, 8);
        return true;
    } catch (const Failure& failure) {
        message = Describe(failure);
        return false;
    }
}

namespace {

// Selects the game partition of `image` and lists its files: sys/ first, then files/ in disc order.
std::vector<DiscFile> OpenGamePartition(Image& image) {
    const u64 partition = FindGamePartition(image);
    u8 partitionHeader[kPartitionHeaderSize];
    image.ReadRaw(partition, partitionHeader, sizeof(partitionHeader));
    image.SelectPartition(partition, partitionHeader);

    u8 boot[0x440];
    image.ReadData(0, boot, sizeof(boot));
    const u64 dol = u64{Be32(boot + 0x420)} << 2;
    const u64 fstOffset = u64{Be32(boot + 0x424)} << 2;
    const u64 fstSize = u64{Be32(boot + 0x428)} << 2;
    if (fstSize == 0 || fstSize > (u64{64} << 20)) Fail(kDamaged);
    std::vector<u8> fst(static_cast<size_t>(fstSize));
    image.ReadData(fstOffset, fst.data(), fst.size());
    u8 apploader[0x20];
    image.ReadData(0x2440, apploader, sizeof(apploader));

    std::vector<DiscFile> files = {
        {"sys/boot.bin", 0, sizeof(boot)},
        {"sys/bi2.bin", 0x440, 0x2000},
        {"sys/apploader.img", 0x2440, u64{0x20} + Be32(apploader + 0x14) + Be32(apploader + 0x18)},
        {"sys/fst.bin", fstOffset, fstSize},
        {"sys/main.dol", dol, DolSize(image, dol)},
    };
    std::vector<DiscFile> game = ReadFileList(fst);
    // In disc order, so groups are read once and the storage isn't seeking back and forth.
    std::sort(game.begin(), game.end(), [](const DiscFile& a, const DiscFile& b) { return a.offset < b.offset; });
    files.insert(files.end(), game.begin(), game.end());
    return files;
}

// --- reading in place, from any thread ----------------------------------------------------------

// GameDisc's reads. Each piece is decoded once into a cache every thread shares, under its own state
// rather than one lock for the whole image, so a read (the music streaming while a battle loads) never
// waits for another thread's piece, only for its own. The stored bytes of neighbouring pieces are read
// in one go (a phone reads the image through FUSE, where many small reads cost far more than a few
// large ones), a large read's batches go to a few worker threads at once (flash storage serves several
// reads in parallel), and when a file is read in order its next pieces are decoded before they are
// asked for (read-ahead), so a stream finds them ready.
class PieceReader {
public:
    struct Settings {
        u64 cacheBytes = u64{32} << 20;
        unsigned threads = 0;           // workers beside the reading threads (0: each read does all its own work)
        bool readAhead = true;          // needs workers
        u64 batchBytes = u64{512} << 10;  // stored bytes read at once
    };

    PieceReader(const Image& image, const std::vector<DiscFile>& files, const Settings& settings, Counters& counters)
        : image_(image),
          counters_(counters),
          capacity_(image.PieceCapacity()),
          readAhead_(settings.readAhead && settings.threads != 0),
          batchBytes_(std::max<u64>(settings.batchBytes, 1)) {
        const u64 count = std::max<u64>(kMinSlots, capacity_ != 0 ? settings.cacheBytes / capacity_ : 0);
        slots_ = std::vector<Slot>(static_cast<size_t>(count));
        index_.reserve(slots_.size() * 2);
        // A quarter of the cache at most is pinned by one read, and as much may be decoded ahead.
        window_ = std::clamp<size_t>(slots_.size() / 4, 4, 32);
        maxAhead_ = std::clamp<size_t>(slots_.size() / 4, 4, 32);
        for (const DiscFile& file : files) {
            if (file.size != 0) files_.emplace_back(file.offset, file.offset + file.size);
        }
        std::sort(files_.begin(), files_.end());
        for (unsigned i = 0; i < settings.threads; ++i) threads_.emplace_back([this] { Work(); });
    }

    ~PieceReader() {
        {
            std::lock_guard lock(mutex_);
            stop_ = true;
        }
        work_.notify_all();
        for (std::thread& thread : threads_) thread.join();
    }

    PieceReader(const PieceReader&) = delete;
    PieceReader& operator=(const PieceReader&) = delete;

    // Throws Failure.
    void Read(u64 offset, u8* out, size_t size) {
        if (size == 0) return;
        PieceInfo piece;
        if (!image_.Locate(offset, piece)) {
            image_.ReadDirect(offset, out, size);
            return;
        }
        const u64 end = offset + size;
        u64 at = offset;
        while (at < end) {
            // A window of pieces at a time, so a huge read (a whole movie for the patch installer) never
            // pins more than part of the cache.
            std::vector<PieceInfo> pieces;
            u64 scan = at;
            while (scan < end && pieces.size() < window_) {
                image_.Locate(scan, piece);
                scan = piece.dataStart + piece.dataSize;
                pieces.push_back(piece);
            }
            std::vector<Slot*> slots(pieces.size(), nullptr);
            std::vector<char> mine(pieces.size(), 0);
            std::vector<std::shared_ptr<Task>> tasks;
            {
                std::lock_guard lock(mutex_);
                std::vector<Job> jobs;
                for (size_t i = 0; i < pieces.size(); ++i) {
                    const size_t before = jobs.size();
                    slots[i] = Acquire(pieces[i], jobs);
                    mine[i] = jobs.size() != before;
                }
                tasks = Batch(jobs, false);
                // The first batch is this thread's own; the others go to the workers.
                for (size_t i = 1; i < tasks.size() && !threads_.empty(); ++i) foreground_.push_back(tasks[i]);
            }
            if (tasks.size() > 1 && !threads_.empty()) work_.notify_all();
            for (const std::shared_ptr<Task>& task : tasks) {
                if (Claim(*task)) Run(*task);
            }
            std::vector<u8> own;  // a piece no slot was free for
            try {
                for (size_t i = 0; i < pieces.size(); ++i) {
                    const PieceInfo& p = pieces[i];
                    const u8* bytes = slots[i] != nullptr ? WaitReady(slots[i], p, mine[i] != 0) : DecodeOwn(p, own);
                    const u64 from = std::max(at, p.dataStart);
                    const u64 to = std::min(end, p.dataStart + p.dataSize);
                    std::memcpy(out + (from - offset), bytes + (from - p.dataStart), static_cast<size_t>(to - from));
                }
            } catch (...) {
                Unpin(slots);
                throw;
            }
            Unpin(slots);
            at = scan;
        }
        if (readAhead_) ReadAhead(offset, end);
    }

    std::string Describe() const {
        char text[128];
        std::snprintf(text, sizeof(text), "%llu MiB cache (%zu pieces), %zu worker thread(s), read-ahead %s, %llu KiB reads",
                      static_cast<unsigned long long>(slots_.size() * capacity_ >> 20), slots_.size(), threads_.size(),
                      readAhead_ ? "on" : "off", static_cast<unsigned long long>(batchBytes_ >> 10));
        return text;
    }

private:
    static constexpr u64 kNone = ~u64{0};
    static constexpr size_t kMinSlots = 16;
    // Stored bytes between two pieces that are read and dropped rather than split into two reads.
    static constexpr u64 kGap = 64 << 10;

    enum class State : u8 { Empty, Loading, Ready, Failed };
    struct Task;
    struct Slot {
        u64 key = kNone;
        u64 use = 0;
        u32 pins = 0;         // reads copying from it or waiting for it
        State state = State::Empty;
        bool ahead = false;   // filled by read-ahead, no read has asked for it yet
        std::shared_ptr<Task> task;                 // Loading: the batch that fills it
        std::shared_ptr<const Failure> failure;     // Failed: why
        std::vector<u8> bytes;
    };
    struct Job {
        Slot* slot;
        PieceInfo piece;
    };
    // Pieces whose stored bytes are read at once, then decoded one by one.
    struct Task {
        std::vector<Job> jobs;
        bool ahead = false;
        std::atomic<bool> claimed{false};  // a thread runs it (or read-ahead dropped it)
    };

    static bool Claim(Task& task) {
        bool expected = false;
        return task.claimed.compare_exchange_strong(expected, true);
    }

    // Under mutex_: the slot for `piece`, pinned; when it wasn't there (or its last fill failed) it is
    // taken for `piece` (Loading) and added to `jobs`. Null when every slot is busy.
    Slot* Acquire(const PieceInfo& piece, std::vector<Job>& jobs) {
        if (const auto it = index_.find(piece.key); it != index_.end()) {
            Slot* slot = it->second;
            ++slot->pins;
            slot->use = ++clock_;
            if (slot->ahead) {
                slot->ahead = false;
                Counters::Add(counters_.aheadUsed, 1);
            }
            if (slot->state == State::Failed) {
                Take(*slot, piece);
                jobs.push_back({slot, piece});
            } else {
                Counters::Add(counters_.hits, 1);
            }
            return slot;
        }
        Slot* slot = Evict();
        if (slot == nullptr) return nullptr;
        Take(*slot, piece);
        slot->pins = 1;
        index_.emplace(piece.key, slot);
        jobs.push_back({slot, piece});
        return slot;
    }

    void Take(Slot& slot, const PieceInfo& piece) {
        slot.key = piece.key;
        slot.state = State::Loading;
        slot.failure.reset();
        slot.task.reset();
        slot.ahead = false;
        slot.use = ++clock_;
    }

    // Under mutex_: an empty slot, or the least recently used one nobody is reading or filling.
    Slot* Evict() {
        Slot* best = nullptr;
        for (Slot& slot : slots_) {
            if (slot.pins != 0 || slot.state == State::Loading) continue;
            if (slot.state == State::Empty) {
                best = &slot;
                break;
            }
            if (best == nullptr || slot.use < best->use) best = &slot;
        }
        if (best != nullptr && best->key != kNone) {
            index_.erase(best->key);
            best->key = kNone;
            best->state = State::Empty;
            best->failure.reset();
            best->ahead = false;
        }
        return best;
    }

    void Unpin(const std::vector<Slot*>& slots) {
        std::lock_guard lock(mutex_);
        for (Slot* slot : slots) {
            if (slot != nullptr) --slot->pins;
        }
    }

    // Under mutex_: `jobs` (in data order) as batches of pieces whose stored bytes lie close together.
    std::vector<std::shared_ptr<Task>> Batch(const std::vector<Job>& jobs, bool ahead) {
        std::vector<std::shared_ptr<Task>> tasks;
        u64 spanStart = 0, spanEnd = 0;
        for (const Job& job : jobs) {
            const PieceInfo& p = job.piece;
            bool join = !tasks.empty();
            if (join && p.fileSize != 0 && spanEnd != 0) {
                join = p.fileOffset >= spanEnd && p.fileOffset - spanEnd <= kGap &&
                       p.fileOffset + p.fileSize - spanStart <= batchBytes_;
            }
            if (!join) {
                tasks.push_back(std::make_shared<Task>());
                tasks.back()->ahead = ahead;
                spanStart = spanEnd = 0;
            }
            tasks.back()->jobs.push_back(job);
            if (p.fileSize != 0) {
                if (spanEnd == 0) spanStart = p.fileOffset;
                spanEnd = p.fileOffset + p.fileSize;
            }
            job.slot->task = tasks.back();
        }
        return tasks;
    }

    std::unique_ptr<Scratch> TakeScratch() {
        {
            std::lock_guard lock(scratchMutex_);
            if (!scratches_.empty()) {
                std::unique_ptr<Scratch> scratch = std::move(scratches_.back());
                scratches_.pop_back();
                return scratch;
            }
        }
        return std::make_unique<Scratch>();
    }
    void GiveScratch(std::unique_ptr<Scratch> scratch) {
        std::lock_guard lock(scratchMutex_);
        scratches_.push_back(std::move(scratch));
    }

    // Reads the task's stored bytes at once and decodes its pieces into their slots. Failures land in
    // the slots that weren't filled; the reads that wanted them see it.
    void Run(Task& task) {
        std::unique_ptr<Scratch> scratch = TakeScratch();
        size_t done = 0;
        std::shared_ptr<const Failure> failure;
        try {
            u64 first = kNone, last = 0;
            for (const Job& job : task.jobs) {
                if (job.piece.fileSize == 0) continue;
                first = std::min(first, job.piece.fileOffset);
                last = std::max(last, job.piece.fileOffset + job.piece.fileSize);
            }
            if (first < last) {
                scratch->stored.resize(static_cast<size_t>(last - first));
                image_.ReadStored(first, scratch->stored.data(), scratch->stored.size());
            }
            for (; done < task.jobs.size(); ++done) {
                const Job& job = task.jobs[done];
                // Its slot is Loading: nobody else touches the bytes until it is Ready.
                job.slot->bytes.resize(capacity_);
                const u8* stored = job.piece.fileSize != 0 ? scratch->stored.data() + (job.piece.fileOffset - first) : nullptr;
                image_.Decode(job.piece, stored, job.slot->bytes.data(), *scratch);
                {
                    std::lock_guard lock(mutex_);
                    job.slot->state = State::Ready;
                    job.slot->task.reset();
                }
                changed_.notify_all();
                Counters::Add(task.ahead ? counters_.ahead : counters_.decoded, 1);
            }
        } catch (const Failure& f) {
            failure = std::make_shared<const Failure>(f);
        } catch (const std::exception& e) {
            failure = std::make_shared<const Failure>(Failure{e.what(), __LINE__, tl_lastRead});
        }
        GiveScratch(std::move(scratch));
        if (failure) {
            {
                std::lock_guard lock(mutex_);
                for (size_t i = done; i < task.jobs.size(); ++i) {
                    Slot* slot = task.jobs[i].slot;
                    slot->state = State::Failed;
                    slot->failure = failure;
                    slot->task.reset();
                }
            }
            changed_.notify_all();
        }
    }

    // The bytes of a pinned slot once Ready: runs its batch here if no thread has started it, else
    // waits for it. A failed fill is this read's failure when it asked for the piece (`mine`); another
    // thread's failed fill (read-ahead past damage, say) is tried again here.
    const u8* WaitReady(Slot* slot, const PieceInfo& piece, bool mine) {
        std::unique_lock lock(mutex_);
        u64 waitStart = 0;
        while (slot->state != State::Ready) {
            if (slot->state == State::Failed) {
                if (mine) throw Failure(*slot->failure);
                mine = true;
                Take(*slot, piece);
                std::vector<Job> jobs{{slot, piece}};
                std::shared_ptr<Task> task = Batch(jobs, false).front();
                task->claimed = true;
                lock.unlock();
                Run(*task);
                lock.lock();
                continue;
            }
            if (const std::shared_ptr<Task> task = slot->task; task != nullptr && Claim(*task)) {
                lock.unlock();
                Run(*task);
                lock.lock();
                continue;
            }
            if (waitStart == 0) waitStart = Counters::Now();
            changed_.wait(lock);
        }
        if (waitStart != 0) Counters::Add(counters_.waitNanos, Counters::Now() - waitStart);
        return slot->bytes.data();
    }

    // A piece decoded into `buffer`, outside the cache (every slot was busy).
    const u8* DecodeOwn(const PieceInfo& piece, std::vector<u8>& buffer) {
        std::unique_ptr<Scratch> scratch = TakeScratch();
        buffer.resize(capacity_);
        scratch->stored.resize(static_cast<size_t>(piece.fileSize));
        if (piece.fileSize != 0) image_.ReadStored(piece.fileOffset, scratch->stored.data(), scratch->stored.size());
        image_.Decode(piece, piece.fileSize != 0 ? scratch->stored.data() : nullptr, buffer.data(), *scratch);
        Counters::Add(counters_.decoded, 1);
        GiveScratch(std::move(scratch));
        return buffer.data();
    }

    // The end of the file holding partition data `offset`, or 0.
    u64 FileEnd(u64 offset) const {
        auto it = std::upper_bound(files_.begin(), files_.end(), std::make_pair(offset, kNone));
        if (it == files_.begin()) return 0;
        --it;
        return offset < it->second ? it->second : 0;
    }

    // After a read of [offset, end): when it continues an earlier read (a stream, a file read in parts) or
    // is large, the file's next pieces are queued for the workers. Never past the file's end.
    void ReadAhead(u64 offset, u64 end) {
        const u64 size = end - offset;
        const u64 fileEnd = FileEnd(offset);
        if (fileEnd <= end) return;
        std::vector<std::shared_ptr<Task>> tasks;
        {
            std::lock_guard lock(mutex_);
            Stream* match = nullptr;
            Stream* oldest = &streams_[0];
            for (Stream& stream : streams_) {
                if (stream.next != kNone && offset + capacity_ >= stream.next && offset <= stream.next + capacity_) {
                    match = &stream;
                    break;
                }
                if (stream.use < oldest->use) oldest = &stream;
            }
            if (match == nullptr) {
                match = oldest;
                match->run = 0;
            } else {
                ++match->run;
            }
            match->next = end;
            match->use = ++clock_;
            if (match->run == 0 && size < 2 * capacity_) return;  // one small read: nothing to go on yet
            // Twice the read, at least four pieces, at most a quarter of the cache.
            const u64 want = std::min<u64>(std::max<u64>(2 * size, 4 * capacity_), maxAhead_ * capacity_);
            const u64 limit = std::min(fileEnd, end + want);
            DropStaleAhead();
            std::vector<Job> jobs;
            try {
                for (u64 scan = end; scan < limit && aheadQueued_ + jobs.size() < maxAhead_;) {
                    PieceInfo piece;
                    image_.Locate(scan, piece);
                    scan = piece.dataStart + piece.dataSize;
                    if (index_.count(piece.key) != 0) continue;  // there, or on its way
                    Slot* slot = Evict();
                    if (slot == nullptr) break;
                    Take(*slot, piece);
                    slot->ahead = true;
                    index_.emplace(piece.key, slot);
                    jobs.push_back({slot, piece});
                }
            } catch (const Failure&) {
                // Damaged past here: the read that gets there reports it.
            }
            tasks = Batch(jobs, true);
            for (const std::shared_ptr<Task>& task : tasks) {
                ahead_.push_back(task);
                aheadQueued_ += task->jobs.size();
            }
        }
        if (!tasks.empty()) work_.notify_all();
    }

    // Under mutex_: read-ahead queued for a pattern that has moved on is dropped, oldest first, when the
    // queue is full (only batches no read waits for).
    void DropStaleAhead() {
        while (aheadQueued_ >= maxAhead_ && !ahead_.empty()) {
            const std::shared_ptr<Task> task = ahead_.front();
            if (task->claimed.load()) {  // a read that needed it runs it already
                ahead_.pop_front();
                aheadQueued_ -= task->jobs.size();
                continue;
            }
            bool waited = false;
            for (const Job& job : task->jobs) waited = waited || job.slot->pins != 0;
            if (waited || !Claim(*task)) break;
            ahead_.pop_front();
            aheadQueued_ -= task->jobs.size();
            for (const Job& job : task->jobs) {
                index_.erase(job.slot->key);
                job.slot->key = kNone;
                job.slot->state = State::Empty;
                job.slot->task.reset();
                job.slot->ahead = false;
            }
        }
    }

    void Work() {
        while (true) {
            std::shared_ptr<Task> task;
            {
                std::unique_lock lock(mutex_);
                work_.wait(lock, [this] { return stop_ || !foreground_.empty() || !ahead_.empty(); });
                if (stop_) return;
                std::deque<std::shared_ptr<Task>>& queue = !foreground_.empty() ? foreground_ : ahead_;
                task = std::move(queue.front());
                queue.pop_front();
                if (task->ahead) aheadQueued_ -= task->jobs.size();
            }
            if (Claim(*task)) Run(*task);
        }
    }

    struct Stream {
        u64 next = kNone;  // where the last read in it ended
        u64 use = 0;
        u32 run = 0;       // reads in a row that continued it
    };

    const Image& image_;
    Counters& counters_;
    const size_t capacity_;
    const bool readAhead_;
    const u64 batchBytes_;
    size_t window_ = 4;
    size_t maxAhead_ = 4;
    std::vector<std::pair<u64, u64>> files_;  // [start, end) of every file, sorted

    std::mutex mutex_;  // everything below, except the bytes of a Loading slot (its task's)
    std::condition_variable changed_;  // a slot became Ready or Failed
    std::condition_variable work_;     // a task was queued, or stop_
    std::vector<Slot> slots_;
    std::unordered_map<u64, Slot*> index_;
    u64 clock_ = 0;
    std::deque<std::shared_ptr<Task>> foreground_, ahead_;
    size_t aheadQueued_ = 0;  // pieces in ahead_
    Stream streams_[8];
    bool stop_ = false;
    std::vector<std::thread> threads_;

    std::mutex scratchMutex_;
    std::vector<std::unique_ptr<Scratch>> scratches_;
};

u64 PhysicalMemory() {
#if defined(_WIN32)
    MEMORYSTATUSEX status{};
    status.dwLength = sizeof(status);
    return GlobalMemoryStatusEx(&status) ? status.ullTotalPhys : 0;
#else
    const long pages = sysconf(_SC_PHYS_PAGES), page = sysconf(_SC_PAGE_SIZE);
    return pages > 0 && page > 0 ? static_cast<u64>(pages) * static_cast<u64>(page) : 0;
#endif
}

long EnvNumber(const char* name, long fallback) {
    const char* text = std::getenv(name);
    if (text == nullptr || *text == '\0') return fallback;
    char* end = nullptr;
    const long value = std::strtol(text, &end, 10);
    return end != text ? value : fallback;
}

// The reader's settings for this device. The cache follows the RAM (a "4 GB" phone reports about
// 3.6-3.8 GiB): 16 MiB under 3 GiB, 32 MiB to 4.5 GiB (as the low-RAM phones had), 64 MiB to 6.5 GiB,
// 128 MiB above. BASARA_DISC_CACHE_MB, BASARA_DISC_THREADS, BASARA_DISC_READAHEAD (0 off) and
// BASARA_DISC_BATCH_KB override them, for tests.
PieceReader::Settings ChooseSettings() {
    PieceReader::Settings settings;
    constexpr u64 kGiB = u64{1} << 30;
    const u64 ram = PhysicalMemory();
    settings.cacheBytes = ram == 0              ? u64{32} << 20
                          : ram < 3 * kGiB      ? u64{16} << 20
                          : ram < kGiB * 9 / 2  ? u64{32} << 20
                          : ram < kGiB * 13 / 2 ? u64{64} << 20
                                                : u64{128} << 20;
    if (const long mb = EnvNumber("BASARA_DISC_CACHE_MB", -1); mb >= 0) settings.cacheBytes = static_cast<u64>(mb) << 20;
    const unsigned cores = std::thread::hardware_concurrency();
    settings.threads = std::clamp<unsigned>(cores / 2, 1, 4);
    if (const long threads = EnvNumber("BASARA_DISC_THREADS", -1); threads >= 0) {
        settings.threads = static_cast<unsigned>(std::min<long>(threads, 16));
    }
    settings.readAhead = EnvNumber("BASARA_DISC_READAHEAD", 1) != 0;
    if (const long kb = EnvNumber("BASARA_DISC_BATCH_KB", -1); kb > 0) settings.batchBytes = static_cast<u64>(kb) << 10;
    return settings;
}

class GameDiscImage final : public GameDisc {
public:
    explicit GameDiscImage(ReadAt read) : read_(std::move(read)) {}

    // Throws Failure.
    void Open() {
        // A few pieces for finding the partition and the file list; the reads after go through reader_.
        image_ = OpenImage(read_, u64{2} << 20);
        files_ = OpenGamePartition(*image_);
        image_->Count(&counters_);
        reader_ = std::make_unique<PieceReader>(*image_, files_, ChooseSettings(), counters_);
    }

    const std::vector<DiscFile>& Files() const override { return files_; }

    bool Read(uint64_t offset, void* out, size_t size, std::string* error) override {
        const u64 start = Counters::Now();
        bool ok = false;
        try {
            reader_->Read(offset, static_cast<u8*>(out), size);
            ok = true;
        } catch (const Failure& failure) {
            if (error != nullptr) *error = Describe(failure);
        } catch (const std::exception& e) {
            if (error != nullptr) *error = e.what();
        }
        Counters::Add(counters_.reads, 1);
        Counters::Add(counters_.bytes, size);
        Counters::Add(counters_.readNanos, Counters::Now() - start);
        return ok;
    }

    ReadStats Stats() const override { return counters_.Snapshot(); }

    std::string Settings() const override { return image_->Kind() + "; " + reader_->Describe(); }

private:
    ReadAt read_;  // before image_, which keeps a reference to it
    std::unique_ptr<Image> image_;
    std::vector<DiscFile> files_;
    Counters counters_;
    std::unique_ptr<PieceReader> reader_;  // last: its workers stop before the image goes
};

}  // namespace

std::unique_ptr<GameDisc> GameDisc::Open(ReadAt read, std::string& message) {
    auto disc = std::make_unique<GameDiscImage>(std::move(read));
    try {
        disc->Open();
        return disc;
    } catch (const Failure& failure) {
        message = Describe(failure);
    } catch (const std::exception& e) {
        message = e.what();
    }
    return nullptr;
}

bool IsOpenedFile(const std::filesystem::path& path) {
#if defined(_WIN32)
    (void)path;
    return false;
#else
    return path.native().rfind("/proc/self/fd/", 0) == 0;
#endif
}

ReadAt OpenFile(const std::filesystem::path& path) {
#if defined(_WIN32)
    struct File {
        FILE* file;
        std::mutex mutex;
        ~File() { std::fclose(file); }
    };
    FILE* file = _wfopen(path.c_str(), L"rb");
    if (file == nullptr) return {};
    auto shared = std::make_shared<File>();
    shared->file = file;
    return [shared](uint64_t offset, void* out, size_t size) {
        std::lock_guard lock(shared->mutex);
        return _fseeki64(shared->file, static_cast<long long>(offset), SEEK_SET) == 0 &&
               std::fread(out, 1, size, shared->file) == size;
    };
#else
    const int fd = IsOpenedFile(path) ? ::fcntl(std::atoi(path.c_str() + 14), F_DUPFD_CLOEXEC, 0)
                                      : ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd < 0) return {};
    const std::shared_ptr<int> shared(new int(fd), [](int* p) {
        ::close(*p);
        delete p;
    });
    return [shared](uint64_t offset, void* out, size_t size) {
        auto* bytes = static_cast<char*>(out);
        while (size != 0) {
            const ssize_t got = ::pread(*shared, bytes, size, static_cast<off_t>(offset));
            if (got < 0 && errno == EINTR) continue;
            if (got <= 0) return false;
            bytes += got;
            offset += static_cast<uint64_t>(got);
            size -= static_cast<size_t>(got);
        }
        return true;
    };
#endif
}

Result Extract(const ReadAt& read, const std::string& outDir, uint64_t freeBytes, const Progress& progress) {
    try {
        const std::unique_ptr<Image> image = OpenImage(read);
        const std::vector<DiscFile> files = OpenGamePartition(*image);

        u64 total = 0;
        for (const DiscFile& file : files) total += file.size;
        if (total > freeBytes) {
            char text[160];
            std::snprintf(text, sizeof(text), "The game needs %.1f GB of free space, and this phone has %.1f GB.",
                          static_cast<double>(total) / (1u << 30), static_cast<double>(freeBytes) / (1u << 30));
            Fail(text);
        }

        Writer writer(*image, outDir, total, progress);
        for (const DiscFile& file : files) {
            if (!writer.Write(file)) return {Result::Status::Cancelled, ""};
        }
        writer.Report();
        return {};
    } catch (const Failure& failure) {
        return {Result::Status::Failed, Describe(failure)};
    } catch (const std::exception& e) {
        return {Result::Status::Failed, e.what()};
    }
}

}  // namespace disc
