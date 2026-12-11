// The studio's way into the SB3Utage disc reader (io.github.dezer04.sb3umodstudio.disc.DiscNative): open an ISO /
// RVZ / WBFS / NKit image from a file descriptor (a SAF Uri the player picked), list the game partition's files and
// read them in place. disc/disc_extract.cpp is included, not linked, so the raw reads the dump identification needs
// (the TMD content hash, as the web patcher's tmdHash) can use its Image class; the copied file stays untouched.
#include "disc/disc_extract.cpp"

#include <jni.h>
#include <unistd.h>

#include <cerrno>
#include <mutex>
#include <string>

namespace {

disc::ReadAt FileReader(int fd) {
    return [fd](uint64_t offset, void* out, size_t size) {
        auto* bytes = static_cast<char*>(out);
        while (size != 0) {
            const ssize_t got = pread64(fd, bytes, size, static_cast<off64_t>(offset));
            if (got < 0 && errno == EINTR) continue;
            if (got <= 0) return false;
            bytes += got;
            offset += static_cast<uint64_t>(got);
            size -= static_cast<size_t>(got);
        }
        return true;
    };
}

struct StudioDisc {
    disc::ReadAt read;                       // before image, which keeps a reference to it
    std::unique_ptr<disc::Image> image;
    std::vector<disc::DiscFile> files;
    std::string info;                        // "id\nrev\ntmd hex\nformat"
    std::mutex mutex;
};

void ThrowIo(JNIEnv* env, const std::string& message) {
    env->ThrowNew(env->FindClass("java/io/IOException"), message.c_str());
}

const char* FormatOf(const disc::ReadAt& read) {
    uint8_t m[4] = {};
    if (!read(0, m, 4)) return "?";
    if (std::memcmp(m, "RVZ\x01", 4) == 0) return "rvz";
    if (std::memcmp(m, "WBFS", 4) == 0) return "wbfs";
    return "iso";
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL Java_io_github_dezer04_sb3umodstudio_disc_DiscNative_nOpen(JNIEnv* env, jclass, jint fd) {
    auto d = std::make_unique<StudioDisc>();
    d->read = FileReader(fd);
    try {
        d->image = disc::OpenImage(d->read, uint64_t{32} << 20);
        uint8_t head[8];
        d->image->ReadRaw(0, head, sizeof(head));
        // the game partition's TMD content hash (TMD + 0x1F4, 20 bytes): which dump this is
        const uint64_t game = disc::FindGamePartition(*d->image);
        uint8_t ph[0x2C0];
        d->image->ReadRaw(game, ph, sizeof(ph));
        uint8_t hash[20];
        d->image->ReadRaw(game + (uint64_t{disc::Be32(ph + 0x2A8)} << 2) + 0x1F4, hash, sizeof(hash));
        d->files = disc::OpenGamePartition(*d->image);
        static const char* kHex = "0123456789abcdef";
        std::string tmd;
        for (uint8_t b : hash) {
            tmd += kHex[b >> 4];
            tmd += kHex[b & 15];
        }
        d->info = std::string(reinterpret_cast<const char*>(head), 6) + "\n" + std::to_string(head[7]) + "\n" + tmd + "\n" +
                  FormatOf(d->read);
    } catch (const disc::Failure& failure) {
        ThrowIo(env, disc::Describe(failure));
        return 0;
    } catch (const std::exception& e) {
        ThrowIo(env, e.what());
        return 0;
    }
    return reinterpret_cast<jlong>(d.release());
}

JNIEXPORT jstring JNICALL Java_io_github_dezer04_sb3umodstudio_disc_DiscNative_nInfo(JNIEnv* env, jclass, jlong h) {
    return env->NewStringUTF(reinterpret_cast<StudioDisc*>(h)->info.c_str());
}

JNIEXPORT jobjectArray JNICALL Java_io_github_dezer04_sb3umodstudio_disc_DiscNative_nPaths(JNIEnv* env, jclass, jlong h) {
    auto* d = reinterpret_cast<StudioDisc*>(h);
    jobjectArray out = env->NewObjectArray(static_cast<jsize>(d->files.size()), env->FindClass("java/lang/String"), nullptr);
    for (size_t i = 0; i < d->files.size(); ++i) {
        jstring s = env->NewStringUTF(d->files[i].path.c_str());
        env->SetObjectArrayElement(out, static_cast<jsize>(i), s);
        env->DeleteLocalRef(s);
    }
    return out;
}

JNIEXPORT jlongArray JNICALL Java_io_github_dezer04_sb3umodstudio_disc_DiscNative_nSizes(JNIEnv* env, jclass, jlong h) {
    auto* d = reinterpret_cast<StudioDisc*>(h);
    std::vector<jlong> sizes(d->files.size());
    for (size_t i = 0; i < d->files.size(); ++i) sizes[i] = static_cast<jlong>(d->files[i].size);
    jlongArray out = env->NewLongArray(static_cast<jsize>(sizes.size()));
    if (out != nullptr) env->SetLongArrayRegion(out, 0, static_cast<jsize>(sizes.size()), sizes.data());
    return out;
}

// `size` bytes at `offset` of file `index` (clamped to the file)
JNIEXPORT jbyteArray JNICALL Java_io_github_dezer04_sb3umodstudio_disc_DiscNative_nRead(JNIEnv* env, jclass, jlong h, jint index,
                                                                                    jlong offset, jint size) {
    auto* d = reinterpret_cast<StudioDisc*>(h);
    if (index < 0 || static_cast<size_t>(index) >= d->files.size() || offset < 0 || size < 0) {
        ThrowIo(env, "bad read");
        return nullptr;
    }
    const disc::DiscFile& f = d->files[static_cast<size_t>(index)];
    const uint64_t start = std::min<uint64_t>(static_cast<uint64_t>(offset), f.size);
    const size_t n = static_cast<size_t>(std::min<uint64_t>(static_cast<uint64_t>(size), f.size - start));
    std::vector<uint8_t> bytes(n);
    if (n != 0) {
        std::lock_guard lock(d->mutex);
        try {
            d->image->ReadData(f.offset + start, bytes.data(), n);
        } catch (const disc::Failure& failure) {
            ThrowIo(env, f.path + ": " + disc::Describe(failure));
            return nullptr;
        } catch (const std::exception& e) {
            ThrowIo(env, f.path + ": " + e.what());
            return nullptr;
        }
    }
    jbyteArray out = env->NewByteArray(static_cast<jsize>(n));
    if (out != nullptr) env->SetByteArrayRegion(out, 0, static_cast<jsize>(n), reinterpret_cast<const jbyte*>(bytes.data()));
    return out;
}

JNIEXPORT void JNICALL Java_io_github_dezer04_sb3umodstudio_disc_DiscNative_nClose(JNIEnv*, jclass, jlong h) {
    delete reinterpret_cast<StudioDisc*>(h);
}

}  // extern "C"
