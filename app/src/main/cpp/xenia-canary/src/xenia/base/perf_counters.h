/**
 ******************************************************************************
 * Xenia : Xbox 360 Emulator Research Project                                 *
 ******************************************************************************
 * XForge 360: always-on, near-free counters for the in-app performance report.
 ******************************************************************************
 */

#ifndef XENIA_BASE_PERF_COUNTERS_H_
#define XENIA_BASE_PERF_COUNTERS_H_

#include <atomic>
#include <chrono>
#include <cstddef>
#include <cstdint>
#include <cstring>

namespace xe {
namespace perf_counters {

// Monotonic totals since process start. The front end samples them twice and
// reports the difference, so nothing here ever needs resetting.
//
// Keep the order in sync with PerfSampler.java (C_* indices).
enum Counter : uint32_t {
  kFrames = 0,          // Guest swaps (the game's own frames).
  kDraws,               // Guest draw calls that reached the backend.
  kResolves,            // Guest EDRAM resolves (IssueCopy).
  kRenderPasses,        // Host render passes begun.
  kSubmissions,         // Host command buffer submissions.
  kPipelinesCreated,    // Host graphics pipelines compiled.
  kShadersTranslated,   // Guest shaders translated to SPIR-V.
  kTextureLoads,        // Guest textures (re)uploaded.
  kJitFunctions,        // Guest functions compiled by the JIT.
  kWatchFaults,         // Guest writes trapped by GPU memory watches.
  kGpuWaitNs,           // Command thread blocked waiting for the host GPU.
  kCommandStallNs,      // Command thread idle, waiting for the guest.
  kReplayNs,            // Command thread replaying a frame into the driver.
  kSubmitNs,            // Command thread inside the driver's queue submit.
  kRefreshNs,           // Command thread handing a frame to the presenter
                        // (includes the replay and submit of that frame).
  kWaitRegMemNs,        // Command thread in a guest WAIT_REG_MEM (vsync).
  kPendingSubmissions,  // Submissions still on the GPU, summed per frame.
  kFramesOpened,        // Frames opened (divisor for the line above).
  kCount
};

inline std::atomic<uint64_t> g_values[kCount] = {};

inline void Add(Counter counter, uint64_t amount = 1) {
  g_values[counter].fetch_add(amount, std::memory_order_relaxed);
}

inline uint64_t Get(Counter counter) {
  return g_values[counter].load(std::memory_order_relaxed);
}

inline uint64_t NowNs() {
  return uint64_t(std::chrono::duration_cast<std::chrono::nanoseconds>(
                      std::chrono::steady_clock::now().time_since_epoch())
                      .count());
}

// Adds the lifetime of the object to a nanosecond counter.
class ScopedTimer {
 public:
  explicit ScopedTimer(Counter counter)
      : counter_(counter), start_ns_(NowNs()) {}
  ~ScopedTimer() { Add(counter_, NowNs() - start_ns_); }
  ScopedTimer(const ScopedTimer&) = delete;
  ScopedTimer& operator=(const ScopedTimer&) = delete;

 private:
  Counter counter_;
  uint64_t start_ns_;
};

// One line describing the host GPU and driver actually in use. Written once
// while the Vulkan device is created, long before anything reads it.
inline char g_host_gpu_info[768] = {};

inline void AppendHostGpuInfo(const char* text) {
  if (!text) {
    return;
  }
  const size_t capacity = sizeof(g_host_gpu_info) - 1;
  const size_t used = std::strlen(g_host_gpu_info);
  if (used >= capacity) {
    return;
  }
  std::strncpy(g_host_gpu_info + used, text, capacity - used);
  g_host_gpu_info[capacity] = '\0';
}

inline void SetHostGpuInfo(const char* text) {
  g_host_gpu_info[0] = '\0';
  AppendHostGpuInfo(text);
}

inline const char* GetHostGpuInfo() { return g_host_gpu_info; }

}  // namespace perf_counters
}  // namespace xe

#endif  // XENIA_BASE_PERF_COUNTERS_H_
