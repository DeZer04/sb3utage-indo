// The app's disc reader for the PC test (disc_check.sh): libbasara_disc's own sources as they are, with what Windows lacks
// (pread64) and a way to open a file by its path. Test only, not in the app.
#include <io.h>
#include <fcntl.h>
#include <windows.h>
#include <sys/types.h>

#include <cerrno>
#include <cstdlib>
#include <string>

// Damage without a copy of 4 GB: DISC_FLIP=<offset> turns one bit of that byte, DISC_CUT=<size> ends the file there.
static long long Asked(const char* name) {
    const char* value = std::getenv(name);
    return value != nullptr ? std::strtoll(value, nullptr, 0) : -1;
}

static ssize_t pread64(int fd, void* out, size_t size, off64_t offset) {
    static const long long flip = Asked("DISC_FLIP"), cut = Asked("DISC_CUT");
    if (cut >= 0 && offset >= cut) return 0;
    if (cut >= 0 && static_cast<long long>(size) > cut - offset) size = static_cast<size_t>(cut - offset);
    OVERLAPPED at{};
    at.Offset = static_cast<DWORD>(offset);
    at.OffsetHigh = static_cast<DWORD>(static_cast<unsigned long long>(offset) >> 32);
    DWORD got = 0;
    const DWORD want = size > (1u << 30) ? (1u << 30) : static_cast<DWORD>(size);
    if (!ReadFile(reinterpret_cast<HANDLE>(_get_osfhandle(fd)), out, want, &got, &at)) return GetLastError() == ERROR_HANDLE_EOF ? 0 : -1;
    if (flip >= offset && flip < offset + static_cast<long long>(got)) static_cast<unsigned char*>(out)[flip - offset] ^= 0x10;
    return static_cast<ssize_t>(got);
}

#include "../../../runtime/disc/disc_import_jni.cpp"

extern "C" JNIEXPORT jint JNICALL Java_io_github_dezer04_sb3utage_DiscCheck_open(JNIEnv* env, jclass, jstring path) {
    const jchar* chars = env->GetStringChars(path, nullptr);
    const std::wstring name(reinterpret_cast<const wchar_t*>(chars), env->GetStringLength(path));
    env->ReleaseStringChars(path, chars);
    return _wopen(name.c_str(), _O_RDONLY | _O_BINARY);
}
