"""guard_test.py CLANG++ [WORKDIR] : the crash guard of aurora/lib/gfx/pipeline_cache.cpp (open_pipeline_build_guard, taken out of the file as
it stands) against made-up last runs: when does a phone's render pass lock switch itself on (pipeline_cache.db-passlock)? The shared map is a
file read and written back here, the driver is four flags. No GPU, no phone. On Windows (llvm-mingw)."""
import os, subprocess, sys, tempfile
here = os.path.dirname(os.path.abspath(__file__))
src = open(os.path.join(here, '../../aurora/lib/gfx/pipeline_cache.cpp'), encoding='utf-8').read().replace('\r\n', '\n')
a = src.index('constexpr size_t PipelineBuildSlots = 32;'); consts = src[a:src.index('constexpr size_t MaxSkippedPipelines', a)]
a = src.index('static void open_pipeline_build_guard() {'); body = src[a:src.index('static void close_pipeline_build_guard()', a)]
body = body.replace('#if defined(__linux__)\n', '').replace('#endif\n', '')
code = r'''
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <set>
#include <string>
#include <vector>
using PipelineRef = uint64_t;
struct { const char* pipelineCachePath = nullptr; } g_config;
static std::string g_said;
struct { template <class... A> void warn(const char* f, A...) { g_said += f; g_said += "\n"; } template <class... A> void info(const char*, A...) {} } Log;
namespace fmt { template <class... A> std::string format(const char* f, A...) { return f; } }
namespace webgpu { bool g_powervrVulkan13 = false, g_powervrVulkan = true, g_floatTevFallback = false, g_fastTev = false, g_fastTexcoords = false; }
static std::filesystem::path fs_path_from_string(const std::string& s) { return s; }
static std::string fs_path_to_string(const std::filesystem::path& p) { return p.string(); }
static bool g_free, g_word, g_background;  // the passes run free; AURORA_VK_PASS_LOCK is set; the background build
static bool aurora_render_passes_free() { return g_free; }
static bool aurora_lock_render_passes() { if (!g_free || g_word) return false; g_free = false; return true; }
static void aurora_stop_background_pipeline_builds() { g_background = false; }
// the shared map: the file's words, written back by Stop()
static std::string g_mapPath;
static std::vector<uint64_t> g_map;
static int Open(const char* p) { g_mapPath = p; return 1; }
static int Truncate(size_t bytes) {
  g_map.assign(bytes / 8, 0);
  if (std::FILE* f = std::fopen(g_mapPath.c_str(), "rb")) { (void)!std::fread(g_map.data(), 8, g_map.size(), f); std::fclose(f); }
  return 0;
}
#define open(p, ...) Open(p)
#define ftruncate(fd, n) Truncate(n)
#define mmap(...) static_cast<void*>(g_map.data())
#define MAP_FAILED nullptr
#define close(fd) (void)(fd)
CONSTS
constexpr size_t MaxSkippedPipelines = 512;
static volatile uint64_t* g_pipelineBuildSlots = nullptr;
static std::set<PipelineRef> g_skippedPipelines;
static std::string g_skipFilePath;
BODY
static std::filesystem::path g_dir;
static bool Has(const char* n) { return std::filesystem::exists(g_dir / (std::string("pipeline_cache.db-") + n)); }
static int Crashes() {
  int n = 0;
  if (std::FILE* f = std::fopen((g_dir / "pipeline_cache.db-crashes").string().c_str(), "r")) { (void)!std::fscanf(f, "%d", &n); std::fclose(f); }
  return n;
}
static void Start(bool crashed, bool freeByRule = true, bool word = false) {
  g_pipelineBuildSlots = nullptr; g_skippedPipelines.clear(); g_said.clear(); g_free = freeByRule; g_word = word; g_background = true;
  _putenv_s("AURORA_LAST_EXIT_CRASHED", crashed ? "1" : "0");
  open_pipeline_build_guard();
}
static void Stop(uint64_t inDriver, size_t words = PipelineBuildWords) {  // the run ends with this pipeline in the driver, 0 none
  g_map[3] = inDriver; g_map[PipelineBuildSlots + 3] = inDriver;
  if (std::FILE* f = std::fopen(g_mapPath.c_str(), "wb")) { std::fwrite(g_map.data(), 8, words, f); std::fclose(f); }
}
static int g_bad = 0;
static void Check(bool ok, const char* what) { std::printf("%s  %s\n", ok ? "ok " : "BAD", what); g_bad += ok ? 0 : 1; }
static void Fresh() { std::filesystem::remove_all(g_dir); std::filesystem::create_directories(g_dir); }
int main(int, char** v) {
  g_dir = v[1];
  static std::string dir = g_dir.string();
  g_config.pipelineCachePath = dir.c_str();
  Fresh(); Start(false);
  Check(g_free && !Has("passlock") && g_map[PassesFreeWord] == 1, "first start: the passes run free, and the map says so");
  Stop(0x77); Start(true);
  Check(!g_free && Has("passlock") && g_map[PassesFreeWord] == 0, "crash with a build in the driver: the lock is on from this start");
  Check(Crashes() == 0 && g_background, "... it doesn't count toward the background stop");
  Check(g_said.find("passlock") != std::string::npos, "... and the log says so");
  Check(g_skippedPipelines.count(0x77) == 1, "... the pipeline stays out of the prewarm, as before");
  Stop(0); Start(false);
  Check(!g_free && Has("passlock"), "later starts: still on");
  Stop(0x78); Start(true);
  Check(!g_free && Crashes() == 1, "a crash with the lock on counts as before");
  Stop(0x79); Start(true); Stop(0x7A); Start(true);
  Check(Crashes() == 3 && !g_background, "... and the third stops the background build");
  Fresh(); Start(false); Stop(0); Start(true);
  Check(g_free && !Has("passlock"), "crash with nothing in the driver: free");
  Fresh(); Start(false); Stop(0x77); Start(false);
  Check(g_free && !Has("passlock"), "swiped away in the middle of a build: free");
  Fresh(); Start(false, false);
  Check(g_map[PassesFreeWord] == 0, "the driver whose passes wait by the rule: the map says not free");
  Stop(0x77); Start(true, false);
  Check(!Has("passlock") && Crashes() == 1, "... its crash counts as before");
  Fresh(); Start(false, false); Stop(0x77, 2 * PipelineBuildSlots); Start(true);
  Check(g_free && !Has("passlock") && Crashes() == 1, "the last run was an older app (a shorter map): free, counted");
  Fresh(); Start(false); Stop(0x77); Start(true, true, true);
  Check(g_free && Has("passlock"), "AURORA_VK_PASS_LOCK=0 wins, the mark is kept");
  Stop(0); Start(false);
  Check(!g_free, "... and counts once the word is gone");
  std::filesystem::remove_all(g_dir);
  std::printf("%s\n", g_bad ? "FAILED" : "ALL OK");
  return g_bad ? 1 : 0;
}
'''.replace('CONSTS', consts).replace('BODY', body)
work = sys.argv[2] if len(sys.argv) > 2 else tempfile.mkdtemp()
cpp, exe = os.path.join(work, 'guard.cpp'), os.path.join(work, 'guard.exe')
open(cpp, 'w', encoding='utf-8').write(code)
r = subprocess.run([sys.argv[1], '-std=c++20', '-O1', '-static', '-w', cpp, '-o', exe])
sys.exit(r.returncode or subprocess.run([exe, os.path.join(work, 'cache')]).returncode)
