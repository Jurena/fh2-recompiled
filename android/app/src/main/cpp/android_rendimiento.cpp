// Keeps the game off the phone's little cores.
//
// On the Switch the game gets three whole cores at a fixed clock. A phone mixes big and little cores, and the
// scheduler judges a thread by its recent load: the ring thread and the game thread wait for each other every
// frame, look half idle, and end up on a little core at a low clock. That is a lost frame each time.
//
// At startup, before the game creates its threads (they inherit the mask), every thread of the process is
// limited to the fast cores (CoreSpeeds below). SoCs without a slow cluster (Snapdragon 8 Elite: 4.32 and 3.53 GHz)
// keep every core.
#include <android/api-level.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <jni.h>
#include <pthread.h>
#include <sched.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <filesystem>
#include <fstream>
#include <map>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#include <rex/cvar.h>
#include <rex/audio/xma/decoder.h>
#include <rex/logging.h>

REXCVAR_DEFINE_BOOL(fh2_android_nucleos_grandes, true, "FH2",
                    "Android: el juego solo usa los nucleos rapidos (capacidad de al menos el 60 % de la del mas "
                    "rapido o, sin capacidad, reloj maximo de al menos el 70 %); false = los que decida el sistema")
    .lifecycle(rex::cvar::Lifecycle::kInitOnly);

namespace {

long RelojMaximoKhz(int cpu) {
  std::ifstream f("/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpufreq/cpuinfo_max_freq");
  long khz = 0;
  return (f >> khz) ? khz : 0;
}

long Capacidad(int cpu) {
  std::ifstream f("/sys/devices/system/cpu/cpu" + std::to_string(cpu) + "/cpu_capacity");
  long capacidad = 0;
  return (f >> capacidad) ? capacidad : 0;
}

}  // namespace

// How fast each core is, and which ones count as fast. The kernel's cpu_capacity (0-1024, what the scheduler itself
// uses) when every core has one, since the top clock misses the core type: on the Moto G9 Play (Snapdragon 662) the
// Cortex-A53s reach 1.8 GHz against 2.0 for the A73s, 90 %, but their capacity is 572 against 1024, 56 %. A core is
// fast at 60 % of the fastest one's capacity, or, without capacities, at 70 % of its top clock as before. The
// startup log line gives the values ("juego en los nucleos ... (capacidad)"). The speed is the capacity, or the clock, with the clock breaking
// ties between equal capacities.
struct CoreSpeeds {
  std::vector<long long> speed;  // comparable between cores; 0 = unknown
  std::vector<bool> fast;
  int fastest = -1;
  bool by_capacity = false;
  std::string describe;  // "572x4 1024x4" or "1804x4 2016x4 MHz", for the log
};

CoreSpeeds ReadCoreSpeeds() {
  CoreSpeeds c;
  const int total = int(sysconf(_SC_NPROCESSORS_CONF));
  if (total <= 0 || total > CPU_SETSIZE) return c;
  std::vector<long> capacity(static_cast<size_t>(total)), khz(static_cast<size_t>(total));
  bool every_capacity = true;
  for (int cpu = 0; cpu < total; ++cpu) {
    capacity[size_t(cpu)] = Capacidad(cpu);
    khz[size_t(cpu)] = RelojMaximoKhz(cpu);
    every_capacity = every_capacity && capacity[size_t(cpu)] > 0;
  }
  c.by_capacity = every_capacity;
  c.speed.resize(size_t(total));
  c.fast.resize(size_t(total));
  long long top = 0;
  for (int cpu = 0; cpu < total; ++cpu) {
    c.speed[size_t(cpu)] =
        every_capacity ? (long long)capacity[size_t(cpu)] * 10000000LL + khz[size_t(cpu)] : khz[size_t(cpu)];
    if (c.speed[size_t(cpu)] > top) {
      top = c.speed[size_t(cpu)];
      c.fastest = cpu;
    }
  }
  if (c.fastest < 0) return c;
  const long top_capacity = capacity[size_t(c.fastest)], top_khz = khz[size_t(c.fastest)];
  for (int cpu = 0; cpu < total; ++cpu) {
    c.fast[size_t(cpu)] = every_capacity ? capacity[size_t(cpu)] * 10 >= top_capacity * 6
                                         : khz[size_t(cpu)] * 10 >= top_khz * 7;
  }
  // Runs of equal values, "572x4 1024x4".
  for (int cpu = 0; cpu < total;) {
    const long v = every_capacity ? capacity[size_t(cpu)] : khz[size_t(cpu)] / 1000;
    int n = 0;
    while (cpu < total && (every_capacity ? capacity[size_t(cpu)] : khz[size_t(cpu)] / 1000) == v) {
      ++cpu;
      ++n;
    }
    c.describe += (c.describe.empty() ? "" : " ") + std::to_string(v) + "x" + std::to_string(n);
  }
  c.describe += every_capacity ? " (capacidad)" : " MHz";
  return c;
}

// The fewest cores the game's own threads (the three busiest XThreads, XMA, audio, the vertex copy thread) may be
// confined to. With the capacities, phones with two big cores and six small ones (Snapdragon 765G, Helio G99) got
// "juego en los nucleos 6,7" and the 'auto' rules "GPU anillo=7;*=6": every thread but the ring on one core, CPU
// 12-16 % busy and the ring idle ~50 ms per frame waiting for the game (usuario-24/25 logs of v0.4.2; 0.9 ms on
// v0.4.0). With fewer fast cores than this the game keeps the small ones too.
constexpr int kMinGameCores = 3;

// The cores for every thread but the reserved ones (the ring's, jogo-rapido's): the other fast cores, or every
// other core when those are fewer than kMinGameCores. Empty when nothing is left.
std::vector<int> OtherCores(const CoreSpeeds& nucleos, int reserved_a, int reserved_b) {
  std::vector<int> fast, every;
  for (int cpu = 0; cpu < int(nucleos.fast.size()); ++cpu) {
    if (cpu == reserved_a || cpu == reserved_b) continue;
    every.push_back(cpu);
    if (nucleos.fast[size_t(cpu)]) fast.push_back(cpu);
  }
  return int(fast.size()) >= kMinGameCores ? fast : every;
}

// "3+5+6", the rules' syntax.
std::string JoinCores(const std::vector<int>& cores) {
  std::string text;
  for (const int cpu : cores) text += (text.empty() ? "" : "+") + std::to_string(cpu);
  return text;
}

// The native ring thread's tid (app/src/nativo/nfsmw_nativo_sistema.cpp); 0 before it starts.
extern std::atomic<int> g_fh2_nativo_anillo_tid;

// Whether a thread named like the native ring ("GPU anillo...") is the ring itself. The threads the ring creates
// inherit its name (Linux copies the creator's comm): on the Moto G9 Play with Turnip three threads were called
// "GPU anillo nati" and all of them were pinned to the ring's core, where the ring was busy 98 % of the time but
// ran only ~65 %. Those are told apart by the tid the ring publishes when it starts.
bool IsNativeRingTid(pid_t tid) {
  const int ring = g_fh2_nativo_anillo_tid.load(std::memory_order_acquire);
  return ring <= 0 || tid == pid_t(ring);
}

bool NamedLikeNativeRing(const std::string& name) { return name.rfind("GPU anillo", 0) == 0; }

#ifndef FH2_BUILD_MARCH
#define FH2_BUILD_MARCH "unknown"
#endif
#ifndef FH2_BUILD_LTO
#define FH2_BUILD_LTO "unknown"
#endif

extern "C" void fh2_android_nucleos_grandes_aplicar() {
  REXLOG_INFO("[android] build flags: march={} lto={} minSdk={} api={}", FH2_BUILD_MARCH, FH2_BUILD_LTO,
              __ANDROID_MIN_SDK_VERSION__, android_get_device_api_level());
  if (!REXCVAR_GET(fh2_android_nucleos_grandes)) {
    return;
  }
  const int total = int(sysconf(_SC_NPROCESSORS_CONF));
  if (total <= 1 || total > CPU_SETSIZE) {
    return;
  }
  const CoreSpeeds nucleos = ReadCoreSpeeds();
  if (nucleos.fastest < 0) {
    REXLOG_INFO("[android] no se pueden leer los relojes de los nucleos: afinidad sin cambios");
    return;
  }
  cpu_set_t mascara;
  CPU_ZERO(&mascara);
  int elegidos = 0;
  std::string lista;
  for (int cpu = 0; cpu < total; ++cpu) {
    if (nucleos.fast[size_t(cpu)]) {
      CPU_SET(cpu, &mascara);
      ++elegidos;
      lista += (lista.empty() ? "" : ",") + std::to_string(cpu);
    }
  }
  if (elegidos == total) {
    REXLOG_INFO("[android] {} nucleos sin grupo lento ({}): afinidad sin cambios", total, nucleos.describe);
    return;
  }
  // The ring takes one of them ('auto' rules), so the game needs kMinGameCores more.
  if (elegidos < kMinGameCores + 1) {
    REXLOG_INFO("[android] solo {} nucleos rapidos de {} ({}): el juego usa todos", elegidos, total,
                nucleos.describe);
    return;
  }
  // Every thread that already exists (the SDL thread, the UI thread, the logger); the ones created later
  // inherit the mask of their creator.
  int hilos = 0;
  std::error_code ec;
  for (const auto& tarea : std::filesystem::directory_iterator("/proc/self/task", ec)) {
    const pid_t tid = pid_t(std::strtol(tarea.path().filename().c_str(), nullptr, 10));
    if (tid > 0 && sched_setaffinity(tid, sizeof(mascara), &mascara) == 0) {
      ++hilos;
    }
  }
  REXLOG_INFO("[android] juego en los nucleos {} de {} ({}); {} hilos movidos", lista, total, nucleos.describe,
              hilos);
}

// On-screen FPS counter (GameActivity.showFpsCounter): the GPU plugin publishes the game's FPS and frame time
// over the last half second (vulkan/command_processor.cpp, IssueSwap). Looked up once the plugin is loaded;
// -1 before that.
namespace {

std::atomic<float>* PluginCounter(const char* name, std::atomic<float>*& cache) {
  if (!cache) {
    void* plugin = dlopen("librexgpu-xenos.so", RTLD_NOW | RTLD_NOLOAD);
    if (!plugin) {
      return nullptr;
    }
    cache = static_cast<std::atomic<float>*>(dlsym(plugin, name));
  }
  return cache;
}

}  // namespace

// The native renderer (nfsmw_renderizador = nativo) does not load the GPU plugin: it counts its own Swaps
// (app/src/nativo/nfsmw_nativo_destinos.cpp).
extern std::atomic<float> g_fh2_nativo_fps;
extern std::atomic<float> g_fh2_nativo_ms;

extern "C" JNIEXPORT jfloat JNICALL Java_com_forzahorizon2_android_GameActivity_nativeFps(JNIEnv*, jclass) {
  if (const float nativo = g_fh2_nativo_fps.load(std::memory_order_relaxed); nativo >= 0.0f) {
    return nativo;
  }
  static std::atomic<float>* fps = nullptr;
  auto* value = PluginCounter("rex_fps_guest", fps);
  return value ? value->load(std::memory_order_relaxed) : -1.0f;
}

extern "C" JNIEXPORT jfloat JNICALL Java_com_forzahorizon2_android_GameActivity_nativeFrameMs(JNIEnv*, jclass) {
  if (const float nativo = g_fh2_nativo_ms.load(std::memory_order_relaxed); nativo >= 0.0f) {
    return nativo;
  }
  static std::atomic<float>* ms = nullptr;
  auto* value = PluginCounter("rex_frame_ms_guest", ms);
  return value ? value->load(std::memory_order_relaxed) : -1.0f;
}

// Images presented to the screen since the start (sdk/src/ui/presenter.cpp): with present_frame_gen twice the
// game's frames. GameActivity turns it into a rate over its own interval.
namespace rex::ui {
extern std::atomic<uint64_t> g_presented_frames;
extern std::atomic<float> g_frame_gen_hold_ms;
extern std::atomic<float> g_frame_gen_gpu_ms;
void SetFrameGenLive(bool enabled, int32_t multiplier);
}  // namespace rex::ui

extern "C" JNIEXPORT jlong JNICALL Java_com_forzahorizon2_android_GameActivity_nativePresentedFrames(JNIEnv*,
                                                                                                    jclass) {
  return jlong(rex::ui::g_presented_frames.load(std::memory_order_relaxed));
}

extern "C" JNIEXPORT jfloat JNICALL Java_com_forzahorizon2_android_GameActivity_nativeFrameGenHoldMs(
    JNIEnv*, jclass) {
  return jfloat(rex::ui::g_frame_gen_hold_ms.load(std::memory_order_relaxed));
}

extern "C" JNIEXPORT jfloat JNICALL Java_com_forzahorizon2_android_GameActivity_nativeFrameGenGpuMs(
    JNIEnv*, jclass) {
  return jfloat(rex::ui::g_frame_gen_gpu_ms.load(std::memory_order_relaxed));
}

extern "C" JNIEXPORT void JNICALL Java_com_forzahorizon2_android_GameActivity_nativeSetFrameGen(
    JNIEnv*, jclass, jboolean enabled, jint multiplier) {
  rex::ui::SetFrameGenLive(enabled == JNI_TRUE, int32_t(multiplier));
}

// GPU nanoseconds of the native renderer's measured submissions, accumulated (fh2_nativo_medir_gpu_uso or
// fh2_nativo_medir_gpu); -1 without timestamps. UsageMonitor turns it into "GPU %" where no kernel file is readable.
extern std::atomic<int64_t> g_fh2_nativo_gpu_ns;

extern "C" JNIEXPORT jlong JNICALL Java_com_forzahorizon2_android_UsageMonitor_nativeGpuNs(JNIEnv*, jclass) {
  return g_fh2_nativo_gpu_ns.load(std::memory_order_relaxed);
}

// Per-thread core pinning by name (adapted from NFSMW-Recompiled-Mobile, android/app/src/main/cpp/afinidad.cpp,
// where pinning the command processor and the game's main thread to the prime cores gave +17 %).
//
//   --fh2_android_afinidade="GPU Commands=7;*=3-6"
//
// Rules "name prefix=cores", first match wins, "*" for the rest; cores as "7", "3-6" or "3+5+6". A thread
// ("fh2 afinidade") walks /proc/self/task every 2 s and sets each thread's mask, so threads created later, and masks
// Android resets after a pause, are covered too. 'off' leaves everything to fh2_android_nucleos_grandes.
// 'jogo-rapido' is the dynamic mode below (busiest game thread alone on the fastest core).
REXCVAR_DEFINE_STRING(fh2_android_afinidade, "auto", "FH2",
                      "Android: pin threads to cores by name, 'GPU Commands=7;*=3-6'; 'auto' = the command "
                      "processor alone on the fastest core, the rest on the other fast cores; 'jogo-rapido' = "
                      "the busiest game thread alone on the fastest core, the ring on its own big core; 'off' = "
                      "no pinning")
    .lifecycle(rex::cvar::Lifecycle::kInitOnly);

namespace {

struct ThreadSnapshot {
  pid_t tid = 0;
  std::string comm;
  unsigned long long ticks = 0;
};

// Lightweight /proc/self/task/<tid>/stat parser using open/read + strtoull (no iostream/stoull allocations).
// Reads both the thread comm name (inside parentheses) and utime + stime (fields 14 and 15).
bool ReadThreadStat(pid_t tid, std::string& comm_out, unsigned long long& ticks_out) {
  char path[64];
  std::snprintf(path, sizeof(path), "/proc/self/task/%d/stat", int(tid));
  const int fd = open(path, O_RDONLY);
  if (fd < 0) return false;
  char buf[512];
  const ssize_t n = read(fd, buf, sizeof(buf) - 1);
  close(fd);
  if (n <= 0) return false;
  buf[n] = '\0';

  const char* open_paren = std::strchr(buf, '(');
  const char* close_paren = std::strrchr(buf, ')');
  if (!open_paren || !close_paren || close_paren <= open_paren) return false;

  comm_out.assign(open_paren + 1, size_t(close_paren - open_paren - 1));

  // Field 3 (state) starts right after ") ". Skip fields 3..13 to land on field 14 (utime) and field 15 (stime).
  const char* p = close_paren + 1;
  while (*p == ' ') ++p;
  for (int field = 3; field < 14; ++field) {
    while (*p && *p != ' ') ++p;
    while (*p == ' ') ++p;
    if (!*p) return false;
  }
  char* end = nullptr;
  const unsigned long long utime = std::strtoull(p, &end, 10);
  if (end == p) return false;
  p = end;
  while (*p == ' ') ++p;
  const unsigned long long stime = std::strtoull(p, &end, 10);
  if (end == p) return false;
  ticks_out = utime + stime;
  return true;
}

void WalkProcTasks(std::vector<ThreadSnapshot>& out) {
  out.clear();
  std::error_code ec;
  for (const auto& entry : std::filesystem::directory_iterator("/proc/self/task", ec)) {
    const pid_t tid = pid_t(std::strtol(entry.path().filename().c_str(), nullptr, 10));
    if (tid <= 0) continue;
    ThreadSnapshot snap;
    snap.tid = tid;
    if (!ReadThreadStat(tid, snap.comm, snap.ticks)) continue;
    out.push_back(std::move(snap));
  }
}

unsigned long long FindPrevTicks(const std::vector<ThreadSnapshot>& prev, pid_t tid) {
  for (const auto& s : prev) {
    if (s.tid == tid) return s.ticks;
  }
  return 0;
}

bool HasPrevTid(const std::vector<ThreadSnapshot>& prev, pid_t tid) {
  for (const auto& s : prev) {
    if (s.tid == tid) return true;
  }
  return false;
}

struct AffinityRule {
  std::string prefix;  // "" = any thread ("*")
  cpu_set_t cores;
};

bool ParseCores(const std::string& text, cpu_set_t& cores) {
  CPU_ZERO(&cores);
  size_t start = 0;
  bool any = false;
  while (start < text.size()) {
    size_t end = text.find('+', start);
    const std::string part = text.substr(start, end == std::string::npos ? std::string::npos : end - start);
    const size_t dash = part.find('-');
    const int from = std::atoi(part.c_str());
    const int to = dash == std::string::npos ? from : std::atoi(part.c_str() + dash + 1);
    for (int cpu = from; cpu <= to && cpu < CPU_SETSIZE; ++cpu) {
      if (cpu >= 0) {
        CPU_SET(cpu, &cores);
        any = true;
      }
    }
    if (end == std::string::npos) break;
    start = end + 1;
  }
  return any;
}

std::vector<AffinityRule> ParseRules(const std::string& text) {
  std::vector<AffinityRule> rules;
  size_t start = 0;
  while (start < text.size()) {
    size_t end = text.find(';', start);
    const std::string rule = text.substr(start, end == std::string::npos ? std::string::npos : end - start);
    const size_t eq = rule.rfind('=');
    if (eq != std::string::npos) {
      AffinityRule r;
      r.prefix = rule.substr(0, eq);
      if (r.prefix == "*") r.prefix.clear();
      if (ParseCores(rule.substr(eq + 1), r.cores)) rules.push_back(r);
    }
    if (end == std::string::npos) break;
    start = end + 1;
  }
  return rules;
}

}  // namespace

// 'auto': the command processor (the bottleneck) of either renderer alone on the fastest core, every other thread
// on the remaining fast cores (CoreSpeeds). Measured on the S23 Ultra (Snapdragon 8 Gen 2, one
// 3.36 GHz X3 at cpu7 and four 2.8 GHz cores): event menu 18.5 -> 21.5 fps (+16 %). Nothing when all the cores run
// at the same top clock.
std::string AutoAffinityRules() {
  const CoreSpeeds nucleos = ReadCoreSpeeds();
  const int total = int(nucleos.speed.size());
  const int fastest = nucleos.fastest;
  bool any_slower = false;
  for (int cpu = 0; cpu < total && fastest >= 0; ++cpu) {
    if (nucleos.speed[size_t(cpu)] < nucleos.speed[size_t(fastest)]) any_slower = true;
  }
  if (fastest < 0 || !any_slower) return "";
  const std::string others = JoinCores(OtherCores(nucleos, fastest, -1));
  if (others.empty()) return "";
  // The command processor is "GPU Commands" with the emulated GPU and "GPU anillo nativo" (the ring thread,
  // app/src/nativo/nfsmw_nativo_sistema.cpp) with the native renderer. Before the second rule the native mode left
  // the fastest core idle and put its ring thread with the game's threads on the other four.
  const std::string rapido = std::to_string(fastest);
  return "GPU Commands=" + rapido + ";GPU anillo=" + rapido + ";*=" + others;
}

// ADPF: Android's performance hints (APerformanceHint, NDK, API 33+). The system is told the frame time we aim for
// and how long each frame's work really took, for the threads that make it: the native ring thread and the game's
// busiest threads. On the S23 Ultra the native renderer's work comes in bursts (threads at 30-50 %, GPU 59 % busy),
// so the governors kept the big cores at 0.9-2.2 GHz of 3.36 and the GPU at 220 of 719 MHz; with the hints the
// system raises the clocks for a frame whose work misses its target. Looked up with dlsym: the app runs from API 26.
//
// The work reported is the CPU time the session's busiest thread used since the previous Swap, not the time between
// Swaps: with the FPS limit on, that period includes the wait for the vblank, so it never fell below the target and
// the system never saw that the clocks were too low. S23 Ultra logs of 2026-10-14: with the 30 FPS limit the ring
// took 20-29 us per draw against 11-15 us without it (the clock dropped), and the Swaps snapped to the 33/50/66 ms
// vblank grid. No GPU time is reported: what the renderer measures (submit to fence) is latency with overlapping
// submits (80-100 ms per 30 ms frame), not the GPU's busy time.
//
// The target is 85 % of the FPS limit's frame time (video_mode_refresh_rate is twice the limit,
// GameOptions.vblankRate), so a frame's work fits before its vblank; with the limit off (240 Hz) it aims at 60 FPS.
//
//   --fh2_android_adpf=false   turns it off
REXCVAR_DEFINE_BOOL(fh2_android_adpf, true, "FH2",
                    "Android: performance hints (ADPF) for the ring and the game's busiest threads, target from the "
                    "FPS limit")
    .lifecycle(rex::cvar::Lifecycle::kInitOnly);

namespace {

struct AdpfThread {
  pid_t tid = 0;
  int64_t prev_ns = -1;
  bool dead = false;
};

struct AdpfSelectionState {
  pid_t pending_challenger = -1;
  int pending_streak = 0;
};

struct Adpf {
  using GetManager = void* (*)();
  using CreateSession = void* (*)(void*, const int32_t*, size_t, int64_t);
  using ReportActual = int (*)(void*, int64_t);
  using SetThreads = int (*)(void*, const pid_t*, size_t);
  using SetPreferPowerEfficiency = int (*)(void*, bool);
  GetManager get_manager = nullptr;
  CreateSession create_session = nullptr;
  ReportActual report_actual = nullptr;
  SetThreads set_threads = nullptr;
  SetPreferPowerEfficiency prefer_efficiency = nullptr;
  void* session = nullptr;
  int64_t target_ns = 0;
  int64_t budget_ns = 0;
  std::vector<AdpfThread> threads;  // flat sorted vector, updated only by monitor loop
  std::mutex mutex;
  bool tried = false;
  // Periodic telemetry (zero allocations on Swap hot path).
  uint32_t reports = 0;
  uint32_t slip_boosts = 0;
  uint32_t slip_5_20 = 0;
  uint32_t slip_gt_20 = 0;
  uint32_t cpu_failures = 0;
  int64_t sum_reported_ns = 0;
  int64_t max_reported_ns = 0;
};

Adpf& AdpfState() {
  static Adpf adpf;
  return adpf;
}

// 85 % of the FPS limit's frame time, at most 60 FPS (the limit off is a 240 Hz vblank).
int64_t AdpfTargetNs() {
  double refresh_hz = std::atof(rex::cvar::GetFlagByName("video_mode_refresh_rate").c_str());
  if (!(refresh_hz > 0.0)) refresh_hz = 60.0;
  return int64_t(0.85e9 / std::min(60.0, refresh_hz / 2.0));
}

// A thread's CPU time; any thread of this process (the kernel's MAKE_THREAD_CPUCLOCK with CPUCLOCK_SCHED).
int64_t ThreadCpuNs(pid_t tid) {
  const clockid_t clock = clockid_t((~unsigned(tid) << 3) | 6);
  timespec ts{};
  if (clock_gettime(clock, &ts) != 0) return -1;
  return int64_t(ts.tv_sec) * 1000000000 + ts.tv_nsec;
}

std::string FormatTidList(const std::vector<pid_t>& tids) {
  std::string out;
  for (pid_t tid : tids) {
    if (!out.empty()) out += ',';
    out += std::to_string(tid);
  }
  return out;
}

std::string FormatCpuMask(const cpu_set_t& mask) {
  std::string out;
  for (int cpu = 0; cpu < CPU_SETSIZE; ++cpu) {
    if (!CPU_ISSET(cpu, &mask)) continue;
    if (!out.empty()) out += ',';
    out += std::to_string(cpu);
  }
  return out.empty() ? "none" : out;
}

void UpdateAdpfFromSnapshot(const std::vector<ThreadSnapshot>& prev,
                            const std::vector<ThreadSnapshot>& now,
                            AdpfSelectionState& sel,
                            int64_t& ipc_us_out) {
  ipc_us_out = 0;
  Adpf& a = AdpfState();
  {
    std::lock_guard<std::mutex> lock(a.mutex);
    if (!a.get_manager) return;
  }

  std::vector<std::pair<unsigned long long, pid_t>> game;
  std::vector<pid_t> ring_tids;
  std::map<pid_t, unsigned long long> alive_xthreads;
  for (const auto& info : now) {
    const unsigned long long used =
        HasPrevTid(prev, info.tid) ? (info.ticks - FindPrevTicks(prev, info.tid)) : 0;
    if ((NamedLikeNativeRing(info.comm) && IsNativeRingTid(info.tid)) ||
        info.comm.rfind("GPU Commands", 0) == 0) {
      ring_tids.push_back(info.tid);
    } else if (info.comm.rfind("XThread", 0) == 0) {
      alive_xthreads[info.tid] = used;
      if (used > 0) game.emplace_back(used, info.tid);
    }
  }
  std::sort(ring_tids.begin(), ring_tids.end());
  ring_tids.erase(std::unique(ring_tids.begin(), ring_tids.end()), ring_tids.end());
  std::sort(game.rbegin(), game.rend());

  std::lock_guard<std::mutex> lock(a.mutex);
  const bool is_initial = (a.session == nullptr);
  const char* reason = "lista alterada";
  std::vector<pid_t> chosen = ring_tids;
  bool ring_changed = false;
  bool game_dropped = false;
  bool game_filled = false;
  bool game_swapped_clear = false;
  bool game_swapped_streak = false;

  if (is_initial) {
    for (size_t i = 0; i < game.size() && i < 3; ++i) chosen.push_back(game[i].second);
    sel.pending_challenger = -1;
    sel.pending_streak = 0;
    reason = "inicial";
  } else {
    // Check if ring threads changed relative to the previous set.
    for (pid_t rt : ring_tids) {
      const bool had = std::find_if(a.threads.begin(), a.threads.end(),
                                    [rt](const AdpfThread& t) { return t.tid == rt; }) != a.threads.end();
      if (!had) ring_changed = true;
    }

    // Keep surviving live, non-dead XThread slots.
    constexpr size_t kMaxGameSlots = 3;
    std::vector<std::pair<unsigned long long, pid_t>> kept;
    kept.reserve(kMaxGameSlots);
    for (const AdpfThread& t : a.threads) {
      if (std::binary_search(ring_tids.begin(), ring_tids.end(), t.tid)) continue;
      auto it = alive_xthreads.find(t.tid);
      if (t.dead || it == alive_xthreads.end()) {
        game_dropped = true;
        continue;
      }
      if (kept.size() < kMaxGameSlots) {
        kept.emplace_back(it->second, t.tid);
      }
    }

    // Gather challengers not already in kept.
    std::vector<std::pair<unsigned long long, pid_t>> challengers;
    challengers.reserve(game.size());
    for (const auto& g : game) {
      const bool already_kept = std::find_if(kept.begin(), kept.end(),
                                             [&g](const auto& k) { return k.second == g.second; }) != kept.end();
      if (!already_kept) challengers.push_back(g);
    }

    // Fill any empty slots immediately.
    size_t ch_idx = 0;
    while (kept.size() < kMaxGameSlots && ch_idx < challengers.size()) {
      kept.push_back(challengers[ch_idx++]);
      game_filled = true;
    }

    // Hysteresis for replacing the weakest kept XThread:
    // swap immediately on >20% win (or replacing an idle 0-tick thread),
    // otherwise require leading for 2 consecutive monitor cycles.
    bool saw_close_lead = false;
    while (kept.size() == kMaxGameSlots && ch_idx < challengers.size()) {
      auto weakest_it = std::min_element(kept.begin(), kept.end(),
                                         [](const auto& lhs, const auto& rhs) { return lhs.first < rhs.first; });
      const auto& challenger = challengers[ch_idx];
      if (challenger.first <= weakest_it->first) break;
      const bool clear_win = (weakest_it->first == 0) ||
                             ((challenger.first - weakest_it->first) * 5 > weakest_it->first);
      if (clear_win) {
        *weakest_it = challenger;
        game_swapped_clear = true;
        ++ch_idx;
        sel.pending_challenger = -1;
        sel.pending_streak = 0;
      } else {
        saw_close_lead = true;
        if (sel.pending_challenger == challenger.second) {
          if (++sel.pending_streak >= 2) {
            *weakest_it = challenger;
            game_swapped_streak = true;
            sel.pending_challenger = -1;
            sel.pending_streak = 0;
          }
        } else {
          sel.pending_challenger = challenger.second;
          sel.pending_streak = 1;
        }
        break;
      }
    }
    if (!saw_close_lead && !game_swapped_streak) {
      sel.pending_challenger = -1;
      sel.pending_streak = 0;
    }

    for (const auto& k : kept) chosen.push_back(k.second);
    if (ring_changed) {
      reason = "anel/ring";
    } else if (game_swapped_clear) {
      reason = "XThread +20%";
    } else if (game_swapped_streak) {
      reason = "XThread 2 ciclos";
    } else if (game_filled) {
      reason = "XThread vaga";
    } else if (game_dropped) {
      reason = "XThread encerrado";
    }
  }

  std::sort(chosen.begin(), chosen.end());
  if (chosen.empty()) return;

  bool same = (chosen.size() == a.threads.size());
  for (size_t i = 0; same && i < chosen.size(); ++i) {
    if (chosen[i] != a.threads[i].tid) same = false;
  }
  if (same) return;

  if (!a.session) {
    a.target_ns = AdpfTargetNs();
    a.budget_ns = int64_t(double(a.target_ns) / 0.85);
    const auto ipc_t0 = std::chrono::steady_clock::now();
    a.session = a.create_session(a.get_manager(), chosen.data(), chosen.size(), a.target_ns);
    if (a.session && a.prefer_efficiency) a.prefer_efficiency(a.session, false);
    ipc_us_out = std::chrono::duration_cast<std::chrono::microseconds>(
                     std::chrono::steady_clock::now() - ipc_t0).count();
    REXLOG_INFO(
        "[adpf] sessao {} com {} threads [{}] (alvo {:.1f} ms, orcamento {:.1f} ms, ipc {} us; trabalho = CPU da "
        "thread mais ocupada)",
        a.session ? "criada" : "NAO criada", chosen.size(), FormatTidList(chosen), double(a.target_ns) / 1e6,
        double(a.budget_ns) / 1e6, ipc_us_out);
  } else {
    if (a.set_threads) {
      const auto ipc_t0 = std::chrono::steady_clock::now();
      a.set_threads(a.session, chosen.data(), chosen.size());
      ipc_us_out = std::chrono::duration_cast<std::chrono::microseconds>(
                       std::chrono::steady_clock::now() - ipc_t0).count();
    }
    REXLOG_INFO("[adpf] threads atualizadas ({}): {} [{}] (ipc {} us)",
                reason, chosen.size(), FormatTidList(chosen), ipc_us_out);
  }

  // Build new flat vector preserving prev_ns and dead for surviving TIDs.
  std::vector<AdpfThread> next;
  next.reserve(chosen.size());
  for (pid_t tid : chosen) {
    int64_t prev_ns = -1;
    bool dead = false;
    for (const auto& old : a.threads) {
      if (old.tid == tid) {
        prev_ns = old.prev_ns;
        dead = old.dead;
        break;
      }
    }
    next.push_back(AdpfThread{tid, prev_ns, dead});
  }
  a.threads.swap(next);
}

// 'jogo-rapido' helpers
bool IsGameThread(const std::string& name) {
  // Kernel thread names (comm) are truncated to 15 chars: "Main XThread" stays readable, "XThreadABCD
  // (12345678)" becomes "XThreadABCD (12". Both are the game's threads (sdk/src/system/kernel_state.cpp and
  // xthread.cpp); the ring ("GPU anillo nat", "GPU Commands", "GPU VSync nativ") never matches these prefixes.
  return name.rfind("XThread", 0) == 0 || name.rfind("Main XThread", 0) == 0;
}

// The threads that keep the sound going: AAudio's callback thread ("AudioTrack", or "AAudio_N" on the MMAP path),
// SDL's playback thread ("SDLAudioP1"), the Audio Worker that runs the game's audio callback, the XMA Decoder and
// the SDL pump ("Audio bomba"). Each is light, but it has to run within its 5.3 ms block.
bool IsAudioThread(const std::string& name) {
  return name.rfind("Audio", 0) == 0 || name.rfind("AAudio", 0) == 0 || name.rfind("SDLAudio", 0) == 0 ||
         name.rfind("XMA Decoder", 0) == 0;
}

bool IsRingThread(pid_t tid, const std::string& name) {
  return name.rfind("GPU Commands", 0) == 0 || (NamedLikeNativeRing(name) && IsNativeRingTid(tid)) ||
         name.rfind("GPU VSync", 0) == 0;
}

void SetMask(pid_t tid, const cpu_set_t& mask) {
  cpu_set_t current;
  if (sched_getaffinity(tid, sizeof(current), &current) == 0 && !CPU_EQUAL(&current, &mask)) {
    sched_setaffinity(tid, sizeof(mask), &mask);
  }
}

enum class AffinityMode { kNone, kRules, kJogoRapido };

struct MonitorConfig {
  std::mutex mutex;
  bool started = false;
  bool adpf_enabled = false;
  AffinityMode mode = AffinityMode::kNone;
  const char* mode_name = "adpf-only";
  std::vector<AffinityRule> rules;
  // jogo-rapido config
  int fastest = -1;
  cpu_set_t mask_fastest{};
  cpu_set_t mask_ring{};
  cpu_set_t mask_rest{};
  cpu_set_t mask_audio{};
};

MonitorConfig& GetMonitorConfig() {
  static MonitorConfig cfg;
  return cfg;
}

void ConsolidatedMonitorLoop() {
  pthread_setname_np(pthread_self(), "fh2 monitor");

  std::vector<ThreadSnapshot> before;
  std::vector<ThreadSnapshot> now;
  WalkProcTasks(before);

  // State for rules mode
  std::map<int, std::string> applied;  // tid -> rule prefix last applied
  std::map<int, uint32_t> resets;      // tid -> count of OS resets since last log
  std::map<int, uint32_t> star_resets_by_tid;
  uint32_t star_resets = 0;
  std::string star_last_from;
  std::string star_last_to;

  // State for ADPF hysteresis
  AdpfSelectionState adpf_sel;

  // State for jogo-rapido mode
  std::map<pid_t, std::string> audio_avisados;
  pid_t elegido = -1;
  std::string elegido_nombre;
  int racha = 0;

  // Diagnostics
  bool ring_seen = false;
  bool ring_warned = false;
  uint32_t cycles = 0;
  uint32_t perf_cycles = 0;
  int64_t perf_sum_us = 0;
  int64_t perf_max_us = 0;
  int64_t ipc_max_us = 0;

  while (true) {
    std::this_thread::sleep_for(std::chrono::seconds(2));
    const auto t0 = std::chrono::steady_clock::now();

    AffinityMode mode = AffinityMode::kNone;
    bool adpf_enabled = false;
    std::vector<AffinityRule> rules_copy;
    int fastest = -1;
    cpu_set_t mask_fastest{}, mask_ring{}, mask_rest{}, mask_audio{};
    {
      MonitorConfig& cfg = GetMonitorConfig();
      std::lock_guard<std::mutex> lock(cfg.mutex);
      mode = cfg.mode;
      adpf_enabled = cfg.adpf_enabled;
      if (mode == AffinityMode::kRules) {
        rules_copy = cfg.rules;
      } else if (mode == AffinityMode::kJogoRapido) {
        fastest = cfg.fastest;
        mask_fastest = cfg.mask_fastest;
        mask_ring = cfg.mask_ring;
        mask_rest = cfg.mask_rest;
        mask_audio = cfg.mask_audio;
      }
    }

    WalkProcTasks(now);
    ++cycles;

    if (!ring_seen) {
      for (const auto& s : now) {
        if (NamedLikeNativeRing(s.comm) || s.comm.rfind("GPU Commands", 0) == 0) {
          ring_seen = true;
          break;
        }
      }
      if (!ring_seen && !ring_warned && cycles >= 5) {
        ring_warned = true;
        REXLOG_WARN("[monitor] nenhuma thread 'GPU anillo' ou 'GPU Commands' encontrada apos {} s", cycles * 2);
      }
    }

    int64_t adpf_ipc_us = 0;
    if (adpf_enabled) {
      UpdateAdpfFromSnapshot(before, now, adpf_sel, adpf_ipc_us);
    }

    if (mode == AffinityMode::kRules) {
      for (const auto& s : now) {
        for (const auto& rule : rules_copy) {
          if (s.comm.compare(0, rule.prefix.size(), rule.prefix) != 0) continue;
          // A driver thread with the ring's inherited name goes on to the next rule ("*").
          if (!rule.prefix.empty() && NamedLikeNativeRing(rule.prefix) && !IsNativeRingTid(s.tid)) continue;
          cpu_set_t current;
          if (sched_getaffinity(s.tid, sizeof(current), &current) == 0 && !CPU_EQUAL(&current, &rule.cores)) {
            sched_setaffinity(s.tid, sizeof(rule.cores), &rule.cores);
            if (applied[s.tid] != rule.prefix) {
              if (!rule.prefix.empty()) {
                REXLOG_INFO("[afinidade] '{}' (tid {}) -> regra '{}'", s.comm, s.tid, rule.prefix);
              }
              applied[s.tid] = rule.prefix;
              resets[s.tid] = 0;
            } else if (!rule.prefix.empty()) {
              const uint32_t count = ++resets[s.tid];
              if (count == 1u) {
                REXLOG_INFO("[afinidade] '{}' (tid {}) -> regra '{}' (1a reaplicacao: SO mudou mascara [{}] -> [{}])",
                            s.comm, s.tid, rule.prefix, FormatCpuMask(current), FormatCpuMask(rule.cores));
              } else if ((count % 30u) == 0u) {
                REXLOG_INFO("[afinidade] '{}' (tid {}) -> regra '{}' (reaplicada {} veces tras cambio del SO)",
                            s.comm, s.tid, rule.prefix, count);
              }
            } else {
              ++star_resets;
              ++star_resets_by_tid[s.tid];
              star_last_from = FormatCpuMask(current);
              star_last_to = FormatCpuMask(rule.cores);
            }
          }
          break;
        }
      }
      if ((cycles % 30u) == 0u && star_resets > 0) {
        REXLOG_INFO("[afinidade] regra '*': {} reaplicacoes em {} threads nos ultimos 60 s (ultima mascara SO: [{}] -> [{}])",
                    star_resets, star_resets_by_tid.size(), star_last_from, star_last_to);
        star_resets = 0;
        star_resets_by_tid.clear();
        star_last_from.clear();
        star_last_to.clear();
      }
    } else if (mode == AffinityMode::kJogoRapido) {
      pid_t ocupado = -1;
      std::string ocupado_nombre;
      unsigned long long ocupado_uso = 0;
      unsigned long long elegido_uso = 0;
      bool elegido_vive = false;
      for (const auto& s : now) {
        if (!IsGameThread(s.comm)) continue;
        const unsigned long long uso = HasPrevTid(before, s.tid) ? (s.ticks - FindPrevTicks(before, s.tid)) : 0;
        if (s.tid == elegido) {
          elegido_vive = true;
          elegido_uso = uso;
        }
        if (uso > ocupado_uso) {
          ocupado_uso = uso;
          ocupado = s.tid;
          ocupado_nombre = s.comm;
        }
      }
      if (ocupado >= 0 && ocupado_uso > 0) {
        if (elegido < 0 || !elegido_vive) {
          elegido = ocupado;
          elegido_nombre = ocupado_nombre;
          racha = 0;
          REXLOG_INFO("[afinidade] juego-rapido: '{}' (tid {}) al nucleo mas rapido ({}; +{} ticks)",
                      elegido_nombre, elegido, fastest, ocupado_uso);
        } else if (ocupado != elegido) {
          // Hysteresis: move right away on a clear win (+20 %), otherwise only after two windows behind.
          if (ocupado_uso >= elegido_uso + elegido_uso / 5) {
            elegido = ocupado;
            elegido_nombre = ocupado_nombre;
            racha = 0;
            REXLOG_INFO("[afinidade] juego-rapido: '{}' (tid {}) al nucleo mas rapido ({}; +{} ticks contra {})",
                        elegido_nombre, elegido, fastest, ocupado_uso, elegido_uso);
          } else if (++racha >= 2) {
            elegido = ocupado;
            elegido_nombre = ocupado_nombre;
            racha = 0;
            REXLOG_INFO("[afinidade] juego-rapido: '{}' (tid {}) al nucleo mas rapido ({}; dos ventanas sin liderar)",
                        elegido_nombre, elegido, fastest);
          }
        } else {
          racha = 0;
        }
      }
      // Reapply every window: covers threads created later and masks Android resets after a pause.
      for (const auto& s : now) {
        if (s.tid == elegido) {
          SetMask(s.tid, mask_fastest);
          continue;
        }
        if (IsAudioThread(s.comm) || uint32_t(s.tid) == rex::audio::HiloDelUltimoKickXma()) {
          if (audio_avisados.emplace(s.tid, s.comm).second) {
            REXLOG_INFO("[afinidade] juego-rapido: '{}' (tid {}) es de audio: nucleos del anillo y del resto",
                        s.comm, s.tid);
          }
          SetMask(s.tid, mask_audio);
          continue;
        }
        SetMask(s.tid, IsRingThread(s.tid, s.comm) ? mask_ring : mask_rest);
      }
    }

    before.swap(now);

    const int64_t elapsed_us =
        std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - t0).count();
    const int64_t local_us = std::max<int64_t>(0, elapsed_us - adpf_ipc_us);
    perf_sum_us += local_us;
    if (local_us > perf_max_us) perf_max_us = local_us;
    if (adpf_ipc_us > ipc_max_us) ipc_max_us = adpf_ipc_us;
    ++perf_cycles;
    if (local_us > 5000) {
      REXLOG_WARN("[monitor] ciclo lento: {} us ({} threads, adpf ipc {} us)", local_us, before.size(), adpf_ipc_us);
    } else if (perf_cycles >= 30) {
      if (ipc_max_us > 0) {
        REXLOG_INFO("[monitor] 30 ciclos: avg {} us, max {} us, ipc max {} us ({} threads)",
                    perf_sum_us / perf_cycles, perf_max_us, ipc_max_us, before.size());
      } else {
        REXLOG_INFO("[monitor] 30 ciclos: avg {} us, max {} us ({} threads)", perf_sum_us / perf_cycles, perf_max_us,
                    before.size());
      }
      perf_cycles = 0;
      perf_sum_us = 0;
      perf_max_us = 0;
      ipc_max_us = 0;
    }
  }
}

void EnsureMonitorStarted(const char* reason) {
  MonitorConfig& cfg = GetMonitorConfig();
  std::lock_guard<std::mutex> lock(cfg.mutex);
  if (cfg.started) {
    REXLOG_INFO("[monitor] ativado {} (modo atual: {})", reason, cfg.mode_name);
    return;
  }
  cfg.started = true;
  REXLOG_INFO("[monitor] iniciado em modo {} (origem: {})", cfg.mode_name, reason);
  std::thread(ConsolidatedMonitorLoop).detach();
}

}  // namespace

extern "C" void fh2_android_afinidade_iniciar() {
  std::string text = REXCVAR_GET(fh2_android_afinidade);
  if (text == "jogo-rapido" || text == "jogo_rapido") {
    const int total = int(sysconf(_SC_NPROCESSORS_CONF));
    if (total <= 1 || total > CPU_SETSIZE) return;
    const CoreSpeeds nucleos = ReadCoreSpeeds();
    const int fastest = nucleos.fastest;
    int ring = -1;
    cpu_set_t mask_fastest, mask_ring, mask_rest, mask_audio;
    CPU_ZERO(&mask_fastest);
    CPU_ZERO(&mask_ring);
    CPU_ZERO(&mask_rest);
    bool any_slower = false;
    for (int cpu = 0; cpu < total && fastest >= 0; ++cpu) {
      if (nucleos.speed[size_t(cpu)] < nucleos.speed[size_t(fastest)]) any_slower = true;
      if (cpu != fastest && nucleos.fast[size_t(cpu)]) {
        if (cpu > ring) ring = cpu;
      }
    }
    if (fastest < 0 || !any_slower || ring < 0) {
      REXLOG_INFO("[afinidade] juego-rapido sin grupo lento: afinidad sin cambios");
      return;
    }
    CPU_SET(fastest, &mask_fastest);
    CPU_SET(ring, &mask_ring);
    const std::vector<int> rest = OtherCores(nucleos, fastest, ring);
    for (const int cpu : rest) CPU_SET(cpu, &mask_rest);
    std::string resto = JoinCores(rest);
    if (resto.empty()) {
      mask_rest = mask_ring;
      resto = std::to_string(ring);
    }
    CPU_OR(&mask_audio, &mask_ring, &mask_rest);
    REXLOG_INFO("[afinidade] juego-rapido: hilo del juego en {}, anillo en {}, resto en {}", fastest, ring,
                resto.c_str());
    {
      MonitorConfig& cfg = GetMonitorConfig();
      std::lock_guard<std::mutex> lock(cfg.mutex);
      cfg.mode = AffinityMode::kJogoRapido;
      cfg.mode_name = "jogo-rapido";
      cfg.fastest = fastest;
      cfg.mask_fastest = mask_fastest;
      cfg.mask_ring = mask_ring;
      cfg.mask_rest = mask_rest;
      cfg.mask_audio = mask_audio;
    }
    EnsureMonitorStarted("afinidade");
    return;
  }

  const bool is_auto = (text == "auto");
  if (is_auto) text = AutoAffinityRules();
  if (text.empty() || text == "off") return;
  auto rules = ParseRules(text);
  if (rules.empty()) {
    REXLOG_WARN("[afinidade] regras inválidas: '{}'", text);
    return;
  }
  REXLOG_INFO("[afinidade] {} regras: {}", rules.size(), text);
  {
    MonitorConfig& cfg = GetMonitorConfig();
    std::lock_guard<std::mutex> lock(cfg.mutex);
    cfg.mode = AffinityMode::kRules;
    cfg.mode_name = is_auto ? "auto" : "custom";
    cfg.rules = std::move(rules);
  }
  EnsureMonitorStarted("afinidade");
}

// Called by the native renderer at each Swap (app/src/nativo/nfsmw_nativo_destinos.cpp): the time since the previous
// Swap. The work reported is the CPU time of the session's busiest thread since the previous Swap.
extern "C" void fh2_android_fotograma(int64_t periodo_ns) {
  Adpf& a = AdpfState();
  if (!a.tried) {
    a.tried = true;
    if (!REXCVAR_GET(fh2_android_adpf)) {
      REXLOG_INFO("[adpf] desligado");
      return;
    }
    void* lib = dlopen("libandroid.so", RTLD_NOW);
    if (!lib) return;
    a.get_manager = reinterpret_cast<Adpf::GetManager>(dlsym(lib, "APerformanceHint_getManager"));
    a.create_session = reinterpret_cast<Adpf::CreateSession>(dlsym(lib, "APerformanceHint_createSession"));
    a.report_actual = reinterpret_cast<Adpf::ReportActual>(dlsym(lib, "APerformanceHint_reportActualWorkDuration"));
    a.set_threads = reinterpret_cast<Adpf::SetThreads>(dlsym(lib, "APerformanceHint_setThreads"));
    a.prefer_efficiency =
        reinterpret_cast<Adpf::SetPreferPowerEfficiency>(dlsym(lib, "APerformanceHint_setPreferPowerEfficiency"));
    if (!a.get_manager || !a.create_session || !a.report_actual || !a.get_manager()) {
      REXLOG_INFO("[adpf] dicas de desempenho indisponiveis neste Android");
      a.get_manager = nullptr;
      return;
    }
    {
      MonitorConfig& cfg = GetMonitorConfig();
      std::lock_guard<std::mutex> lock(cfg.mutex);
      cfg.adpf_enabled = true;
    }
    EnsureMonitorStarted("adpf");
  }
  if (!a.get_manager || periodo_ns <= 0) return;
  std::lock_guard<std::mutex> lock(a.mutex);
  if (!a.session) return;
  int64_t trabalho = 0;
  for (AdpfThread& t : a.threads) {
    if (t.dead) continue;
    const int64_t agora = ThreadCpuNs(t.tid);
    if (agora < 0) {
      t.dead = true;
      ++a.cpu_failures;
      continue;
    }
    if (t.prev_ns >= 0) trabalho = std::max(trabalho, agora - t.prev_ns);
    t.prev_ns = agora;
  }
  if (trabalho <= 0) return;  // the first Swap after the session's threads changed
  // Report actual work duration: use the busiest session thread's CPU time when the frame
  // met its deadline, and ramp above target when the frame actually slipped past its frame
  // budget (e.g. GPU-bound at 35-45 ms while CPU is 15 ms). Without the slip boost, ADPF
  // sees 15 ms < 28.3 ms target and drops clocks during heavy races.
  const int64_t budget_ns = a.budget_ns;
  int64_t reported_ns = trabalho;
  if (budget_ns > 0 && periodo_ns > budget_ns + budget_ns / 20) {
    const int64_t slip_ns = std::min(periodo_ns - budget_ns, budget_ns);
    const int64_t boosted = a.target_ns + slip_ns;
    if (boosted > trabalho) {
      reported_ns = boosted;
      ++a.slip_boosts;
      if (periodo_ns <= budget_ns + budget_ns / 5) {
        ++a.slip_5_20;
      } else {
        ++a.slip_gt_20;
      }
    }
  }
  reported_ns = std::min(reported_ns, budget_ns * 2);
  a.report_actual(a.session, reported_ns);
  a.sum_reported_ns += reported_ns;
  if (reported_ns > a.max_reported_ns) a.max_reported_ns = reported_ns;
  if (++a.reports == 300) {
    const double avg_ms = double(a.sum_reported_ns) / (300.0 * 1e6);
    const double max_ms = double(a.max_reported_ns) / 1e6;
    if (a.cpu_failures > 0) {
      REXLOG_WARN(
          "[adpf] 300 quadros: avg {:.1f} ms, max {:.1f} ms, slip_boost={} (5-20%={}, >20%={}), cpu_falhas={} (ultimo: "
          "cpu {:.1f} ms / periodo {:.1f} ms, alvo {:.1f} ms)",
          avg_ms, max_ms, a.slip_boosts, a.slip_5_20, a.slip_gt_20, a.cpu_failures, double(trabalho) / 1e6,
          double(periodo_ns) / 1e6, double(a.target_ns) / 1e6);
    } else {
      REXLOG_INFO(
          "[adpf] 300 quadros: avg {:.1f} ms, max {:.1f} ms, slip_boost={} (5-20%={}, >20%={}) (ultimo: cpu {:.1f} ms / "
          "periodo {:.1f} ms, alvo {:.1f} ms)",
          avg_ms, max_ms, a.slip_boosts, a.slip_5_20, a.slip_gt_20, double(trabalho) / 1e6, double(periodo_ns) / 1e6,
          double(a.target_ns) / 1e6);
    }
    a.reports = 0;
    a.slip_boosts = 0;
    a.slip_5_20 = 0;
    a.slip_gt_20 = 0;
    a.cpu_failures = 0;
    a.sum_reported_ns = 0;
    a.max_reported_ns = 0;
  }
}
