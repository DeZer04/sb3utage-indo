// PC check of the copied disc reader (M2): the same translation unit as the JNI wrapper (disc_extract.cpp included),
// built for the host with llvm-mingw (see build_host_test.sh). Opens an image, prints the game ID, revision, TMD
// content hash and the format, then one line per file of the game partition: "path \t size \t sha256" (sha256 only for
// the files whose path starts with one of the given prefixes, "-" otherwise), read in 4 MiB pieces.
//   disc_host_test <image> [prefix ...]  > list.tsv
#include "disc/disc_extract.cpp"

#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

namespace {

// SHA-256 (FIPS 180-4), small and slow enough for a test
struct Sha256 {
    uint32_t h[8] = {0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab, 0x5be0cd19};
    uint8_t buf[64];
    size_t n = 0;
    uint64_t bits = 0;
    static uint32_t R(uint32_t x, int s) { return (x >> s) | (x << (32 - s)); }
    void block(const uint8_t* p) {
        static const uint32_t K[64] = {
            0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4, 0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3,
            0x72be5d74, 0x80deb1fe, 0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f, 0x4a7484aa, 0x5cb0a9dc, 0x76f988da,
            0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7, 0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc, 0x53380d13,
            0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b, 0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070,
            0x19a4c116, 0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3, 0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208,
            0x90befffa, 0xa4506ceb, 0xbef9a3f7, 0xc67178f2};
        uint32_t w[64];
        for (int i = 0; i < 16; ++i) w[i] = uint32_t(p[4 * i]) << 24 | uint32_t(p[4 * i + 1]) << 16 | uint32_t(p[4 * i + 2]) << 8 | p[4 * i + 3];
        for (int i = 16; i < 64; ++i) {
            const uint32_t s0 = R(w[i - 15], 7) ^ R(w[i - 15], 18) ^ (w[i - 15] >> 3), s1 = R(w[i - 2], 17) ^ R(w[i - 2], 19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16] + s0 + w[i - 7] + s1;
        }
        uint32_t a = h[0], b = h[1], c = h[2], d = h[3], e = h[4], f = h[5], g = h[6], hh = h[7];
        for (int i = 0; i < 64; ++i) {
            const uint32_t t1 = hh + (R(e, 6) ^ R(e, 11) ^ R(e, 25)) + ((e & f) ^ (~e & g)) + K[i] + w[i];
            const uint32_t t2 = (R(a, 2) ^ R(a, 13) ^ R(a, 22)) + ((a & b) ^ (a & c) ^ (b & c));
            hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2;
        }
        h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
    }
    void update(const uint8_t* p, size_t len) {
        bits += uint64_t(len) * 8;
        while (len) {
            const size_t k = std::min(len, 64 - n);
            std::memcpy(buf + n, p, k); n += k; p += k; len -= k;
            if (n == 64) { block(buf); n = 0; }
        }
    }
    std::string hex() {
        const uint64_t b = bits;
        const uint8_t one = 0x80, zero = 0;
        update(&one, 1);
        while (n != 56) update(&zero, 1);
        uint8_t len[8];
        for (int i = 0; i < 8; ++i) len[i] = uint8_t(b >> (56 - 8 * i));
        update(len, 8);
        static const char* X = "0123456789abcdef";
        std::string s;
        for (uint32_t v : h) for (int k = 28; k >= 0; k -= 4) s += X[(v >> k) & 15];
        return s;
    }
};

}  // namespace

int main(int argc, char** argv) {
    if (argc < 2) { std::fprintf(stderr, "usage: disc_host_test <image> [prefix ...]\n"); return 2; }
    const disc::ReadAt read = disc::OpenFile(argv[1]);
    if (!read) { std::fprintf(stderr, "cannot open %s\n", argv[1]); return 1; }
    std::vector<std::string> prefixes(argv + 2, argv + argc);
    try {
        auto image = disc::OpenImage(read, uint64_t{32} << 20);
        uint8_t head[8];
        image->ReadRaw(0, head, sizeof(head));
        const uint64_t game = disc::FindGamePartition(*image);
        uint8_t ph[0x2C0];
        image->ReadRaw(game, ph, sizeof(ph));
        uint8_t hash[20];
        image->ReadRaw(game + (uint64_t{disc::Be32(ph + 0x2A8)} << 2) + 0x1F4, hash, sizeof(hash));
        const std::vector<disc::DiscFile> files = disc::OpenGamePartition(*image);
        std::printf("#id\t%.6s\n#rev\t%u\n#tmd\t", reinterpret_cast<const char*>(head), head[7]);
        for (uint8_t b : hash) std::printf("%02x", b);
        uint8_t m[4] = {};
        read(0, m, 4);
        std::printf("\n#format\t%s\n#files\t%zu\n", std::memcmp(m, "RVZ\x01", 4) == 0 ? "rvz" : std::memcmp(m, "WBFS", 4) == 0 ? "wbfs" : "iso", files.size());
        std::vector<uint8_t> buf(4u << 20);
        for (const disc::DiscFile& f : files) {
            bool want = false;
            for (const std::string& p : prefixes) if (f.path.rfind(p, 0) == 0) want = true;
            if (!want) { std::printf("%s\t%llu\t-\n", f.path.c_str(), static_cast<unsigned long long>(f.size)); continue; }
            Sha256 sha;
            for (uint64_t o = 0; o < f.size; o += buf.size()) {
                const size_t n = static_cast<size_t>(std::min<uint64_t>(buf.size(), f.size - o));
                image->ReadData(f.offset + o, buf.data(), n);
                sha.update(buf.data(), n);
            }
            std::printf("%s\t%llu\t%s\n", f.path.c_str(), static_cast<unsigned long long>(f.size), sha.hex().c_str());
            std::fflush(stdout);
        }
    } catch (const disc::Failure& failure) {
        std::fprintf(stderr, "%s\n", disc::Describe(failure).c_str());
        return 1;
    }
    return 0;
}
