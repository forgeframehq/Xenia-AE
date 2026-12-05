// SPDX-License-Identifier: WTFPL
package org.xeniaae;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Measures what this process is doing: per-thread CPU time and core placement
 * from /proc, CPU and GPU clocks from /sys, and the engine's own counters.
 *
 * Plain Java on purpose (no Android classes), so the parsing and the report
 * text can be tested off-device. Not thread-safe: use from one thread.
 */
final class PerfSampler {

    // ---- engine counter indices: keep in sync with xenia/base/perf_counters.h ----
    static final int C_FRAMES = 0;
    static final int C_DRAWS = 1;
    static final int C_RESOLVES = 2;
    static final int C_RENDER_PASSES = 3;
    static final int C_SUBMISSIONS = 4;
    static final int C_PIPELINES = 5;
    static final int C_SHADERS = 6;
    static final int C_TEXTURE_LOADS = 7;
    static final int C_JIT_FUNCTIONS = 8;
    static final int C_WATCH_FAULTS = 9;
    static final int C_GPU_WAIT_NS = 10;
    static final int C_COMMAND_STALL_NS = 11;
    static final int C_REPLAY_NS = 12;
    static final int C_SUBMIT_NS = 13;
    static final int C_COUNT = 14;

    static final String COMMAND_THREAD = "GPU Commands";

    static final class ThreadStat {
        int tid;
        String name = "?";
        char state = '?';
        long cpuNs;          // time spent running
        long waitNs = -1;    // time runnable but waiting for a core; -1 = unknown
        int lastCpu = -1;
        int nice;
    }

    static final class Snapshot {
        long timeNs;
        final Map<Integer, ThreadStat> threads = new HashMap<>();
        long processCpuNs = -1;      // whole process, includes threads that already exited
        long[] counters;             // engine counters, null before the engine is up
        int[] cpuCurKhz;             // per CPU, -1 = unreadable
        int[] cpuCapKhz;             // per CPU scaling_max_freq (drops when throttled), -1 = unreadable
        long gpuBusy = -1;           // kgsl gpubusy pair, -1 = unreadable
        long gpuTotal = -1;
        int gpuBusyPercent = -1;     // kgsl gpu_busy_percentage, -1 = unreadable
        long gpuHz = -1;             // current GPU clock, -1 = unreadable
    }

    /** One thread over an interval. */
    static final class Row {
        int tid;
        String name;
        char state;
        int nice;
        double cpuPct;       // share of one core, 0..100
        double waitPct;      // share of the interval spent waiting for a core; -1 = unknown
        double peakPct;      // highest one-second cpuPct seen (reports only)
        long coresMask;      // every core it was seen on
        int lastCpu;
    }

    /** Totals over an interval. */
    static final class Summary {
        double seconds;
        double fps = -1;
        double drawsPerFrame = -1;
        double passesPerFrame = -1;
        double resolvesPerFrame = -1;
        double submitsPerFrame = -1;
        double pipelinesPerSec = -1;
        double shadersPerSec = -1;
        double textureLoadsPerSec = -1;
        double jitPerSec = -1;
        double watchFaultsPerSec = -1;
        double gpuWaitPct = -1;      // command thread blocked on the GPU
        double stallPct = -1;        // command thread waiting for the game
        double replayPct = -1;       // command thread replaying into the driver
        double submitPct = -1;       // command thread inside queue submit
        double commandWorkPct = -1;  // what is left: translating the game's draws
        double processCpuPct = -1;   // all threads, 100 = one core
        double threadsCpuPct;        // sum over the threads still alive
        double gpuBusyPct = -1;
        long gpuHz = -1;
        List<Row> rows = new ArrayList<>();
    }

    // ---- static CPU layout, read once ----
    final int cpuCount;
    final int[] cpuMaxKhz;       // cpuinfo_max_freq, -1 = unreadable
    final String[] cpuGovernor;
    long gpuMaxHz = -1;
    String gpuModel;

    private final byte[] buf = new byte[4096];
    // Files this app is not allowed to read: asked once, then left alone.
    private final HashSet<String> unreadable = new HashSet<>();

    PerfSampler() {
        int n = 0;
        while (n < 64 && new File("/sys/devices/system/cpu/cpu" + n).isDirectory()) n++;
        if (n == 0) n = Math.max(1, Runtime.getRuntime().availableProcessors());
        cpuCount = n;
        cpuMaxKhz = new int[n];
        cpuGovernor = new String[n];
        for (int i = 0; i < n; i++) {
            String base = "/sys/devices/system/cpu/cpu" + i + "/cpufreq/";
            cpuMaxKhz[i] = (int) readLong(base + "cpuinfo_max_freq", -1);
            cpuGovernor[i] = readLine(base + "scaling_governor");
        }
        gpuMaxHz = readLong("/sys/class/kgsl/kgsl-3d0/max_gpuclk", -1);
        if (gpuMaxHz <= 0) gpuMaxHz = readLong("/sys/class/kgsl/kgsl-3d0/devfreq/max_freq", -1);
        gpuModel = readLine("/sys/class/kgsl/kgsl-3d0/gpu_model");
    }

    // ------------------------------------------------------------------
    // Reading
    // ------------------------------------------------------------------

    /** Whole (small) file as text, or null if it cannot be read. */
    String readSmall(String path) {
        try (FileInputStream in = new FileInputStream(path)) {
            int total = 0;
            while (total < buf.length) {
                int n = in.read(buf, total, buf.length - total);
                if (n <= 0) break;
                total += n;
            }
            return new String(buf, 0, total, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    String readLine(String path) {
        String s = readSmall(path);
        if (s == null) return null;
        int nl = s.indexOf('\n');
        if (nl >= 0) s = s.substring(0, nl);
        s = s.trim();
        return s.isEmpty() ? null : s;
    }

    long readLong(String path, long fallback) {
        String s = readLine(path);
        if (s == null) return fallback;
        return parseLong(firstToken(s), fallback);
    }

    /** readLine for fixed system files that are polled every second. */
    String pollLine(String path) {
        if (unreadable.contains(path)) return null;
        String s = readLine(path);
        if (s == null) unreadable.add(path);
        return s;
    }

    long pollLong(String path, long fallback) {
        String s = pollLine(path);
        if (s == null) return fallback;
        return parseLong(firstToken(s), fallback);
    }

    static String firstToken(String s) {
        s = s.trim();
        int sp = s.indexOf(' ');
        return sp < 0 ? s : s.substring(0, sp);
    }

    static long parseLong(String s, long fallback) {
        if (s == null) return fallback;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    /**
     * Parses one /proc/.../stat line. The name sits in brackets and may itself
     * contain spaces or brackets, so everything is located from the LAST ')'.
     */
    static ThreadStat parseStat(int tid, String stat) {
        if (stat == null) return null;
        int open = stat.indexOf('(');
        int close = stat.lastIndexOf(')');
        if (open < 0 || close < open) return null;
        String[] f = stat.substring(close + 1).trim().split(" +");
        // f[0] is field 3 (state); utime = field 14, stime = 15, nice = 19, processor = 39.
        if (f.length < 13) return null;
        ThreadStat t = new ThreadStat();
        t.tid = tid;
        t.name = stat.substring(open + 1, close);
        t.state = f[0].isEmpty() ? '?' : f[0].charAt(0);
        long ticks = parseLong(f[11], 0) + parseLong(f[12], 0);
        t.cpuNs = ticks * 10_000_000L;   // USER_HZ is 100 on Linux and Android
        t.nice = f.length > 16 ? (int) parseLong(f[16], 0) : 0;
        t.lastCpu = f.length > 36 ? (int) parseLong(f[36], -1) : -1;
        return t;
    }

    /** "run_ns wait_ns slices" - nanosecond precision where the kernel has it. */
    static boolean applySchedstat(ThreadStat t, String schedstat) {
        if (t == null || schedstat == null) return false;
        String[] f = schedstat.trim().split(" +");
        if (f.length < 2) return false;
        long run = parseLong(f[0], -1);
        long wait = parseLong(f[1], -1);
        if (run < 0) return false;
        t.cpuNs = run;
        t.waitNs = wait;
        return true;
    }

    Snapshot take(long[] counters) {
        Snapshot s = new Snapshot();
        s.timeNs = System.nanoTime();
        s.counters = counters;

        String[] tids = new File("/proc/self/task").list();
        if (tids != null) {
            for (String name : tids) {
                int tid = (int) parseLong(name, -1);
                if (tid <= 0) continue;
                String base = "/proc/self/task/" + name + "/";
                ThreadStat t = parseStat(tid, readSmall(base + "stat"));
                if (t == null) continue;   // exited between list() and read
                applySchedstat(t, readSmall(base + "schedstat"));
                s.threads.put(tid, t);
            }
        }
        ThreadStat whole = parseStat(0, readSmall("/proc/self/stat"));
        if (whole != null) s.processCpuNs = whole.cpuNs;

        s.cpuCurKhz = new int[cpuCount];
        s.cpuCapKhz = new int[cpuCount];
        for (int i = 0; i < cpuCount; i++) {
            String base = "/sys/devices/system/cpu/cpu" + i + "/cpufreq/";
            s.cpuCurKhz[i] = (int) pollLong(base + "scaling_cur_freq", -1);
            s.cpuCapKhz[i] = (int) pollLong(base + "scaling_max_freq", -1);
        }

        String busy = pollLine("/sys/class/kgsl/kgsl-3d0/gpubusy");
        if (busy != null) {
            String[] f = busy.trim().split(" +");
            if (f.length >= 2) {
                s.gpuBusy = parseLong(f[0], -1);
                s.gpuTotal = parseLong(f[1], -1);
            }
        }
        String pct = pollLine("/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage");
        if (pct != null) s.gpuBusyPercent = (int) parseLong(firstToken(pct.replace("%", " ")), -1);
        s.gpuHz = pollLong("/sys/class/kgsl/kgsl-3d0/gpuclk", -1);
        if (s.gpuHz <= 0) s.gpuHz = pollLong("/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq", -1);
        return s;
    }

    // ------------------------------------------------------------------
    // Arithmetic
    // ------------------------------------------------------------------

    static long counter(Snapshot s, int index) {
        return s.counters != null && index < s.counters.length ? s.counters[index] : -1;
    }

    /** b - a for an engine counter, or -1 when either side is missing. */
    static long delta(Snapshot a, Snapshot b, int index) {
        long x = counter(a, index);
        long y = counter(b, index);
        return x < 0 || y < 0 ? -1 : Math.max(0, y - x);
    }

    static Summary summarize(Snapshot a, Snapshot b) {
        Summary out = new Summary();
        long dt = Math.max(1, b.timeNs - a.timeNs);
        out.seconds = dt / 1e9;

        for (ThreadStat end : b.threads.values()) {
            ThreadStat start = a.threads.get(end.tid);
            // A thread that is new in b did all of its running inside the interval.
            long run = end.cpuNs - (start != null ? start.cpuNs : 0);
            if (run < 0) run = 0;
            Row r = new Row();
            r.tid = end.tid;
            r.name = end.name;
            r.state = end.state;
            r.nice = end.nice;
            r.cpuPct = 100.0 * run / dt;
            r.peakPct = r.cpuPct;
            if (end.waitNs >= 0) {
                long startWait = start != null ? start.waitNs : 0;
                r.waitPct = startWait < 0 ? -1 : 100.0 * Math.max(0, end.waitNs - startWait) / dt;
            } else {
                r.waitPct = -1;
            }
            r.lastCpu = end.lastCpu;
            if (end.lastCpu >= 0 && end.lastCpu < 64) r.coresMask = 1L << end.lastCpu;
            out.threadsCpuPct += r.cpuPct;
            out.rows.add(r);
        }
        sortRows(out.rows);

        if (a.processCpuNs >= 0 && b.processCpuNs >= 0) {
            out.processCpuPct = 100.0 * Math.max(0, b.processCpuNs - a.processCpuNs) / dt;
        }

        long frames = delta(a, b, C_FRAMES);
        if (frames >= 0) {
            out.fps = frames / out.seconds;
            double perFrame = frames > 0 ? 1.0 / frames : 0;
            out.drawsPerFrame = frames > 0 ? delta(a, b, C_DRAWS) * perFrame : -1;
            out.passesPerFrame = frames > 0 ? delta(a, b, C_RENDER_PASSES) * perFrame : -1;
            out.resolvesPerFrame = frames > 0 ? delta(a, b, C_RESOLVES) * perFrame : -1;
            out.submitsPerFrame = frames > 0 ? delta(a, b, C_SUBMISSIONS) * perFrame : -1;
            out.pipelinesPerSec = delta(a, b, C_PIPELINES) / out.seconds;
            out.shadersPerSec = delta(a, b, C_SHADERS) / out.seconds;
            out.textureLoadsPerSec = delta(a, b, C_TEXTURE_LOADS) / out.seconds;
            out.jitPerSec = delta(a, b, C_JIT_FUNCTIONS) / out.seconds;
            out.watchFaultsPerSec = delta(a, b, C_WATCH_FAULTS) / out.seconds;
            out.gpuWaitPct = clampPct(100.0 * delta(a, b, C_GPU_WAIT_NS) / dt);
            out.stallPct = clampPct(100.0 * delta(a, b, C_COMMAND_STALL_NS) / dt);
            out.replayPct = clampPct(100.0 * delta(a, b, C_REPLAY_NS) / dt);
            out.submitPct = clampPct(100.0 * delta(a, b, C_SUBMIT_NS) / dt);
            out.commandWorkPct = clampPct(100.0 - out.gpuWaitPct - out.stallPct
                    - out.replayPct - out.submitPct);
        }

        if (a.gpuBusy >= 0 && b.gpuBusy >= 0 && b.gpuTotal > 0) {
            // kgsl reports the busy and total time of its last governor window.
            out.gpuBusyPct = clampPct(100.0 * b.gpuBusy / b.gpuTotal);
        } else if (b.gpuBusyPercent >= 0) {
            out.gpuBusyPct = b.gpuBusyPercent;
        }
        out.gpuHz = b.gpuHz;
        return out;
    }

    static double clampPct(double v) {
        return v < 0 ? 0 : (v > 100 ? 100 : v);
    }

    static void sortRows(List<Row> rows) {
        Collections.sort(rows, new Comparator<Row>() {
            @Override
            public int compare(Row x, Row y) {
                return Double.compare(y.cpuPct, x.cpuPct);
            }
        });
    }

    /**
     * Folds one-second summaries into a single one covering first..last:
     * averages from the end points, plus each thread's one-second peak and
     * every core it was seen on.
     */
    static Summary aggregate(List<Snapshot> shots) {
        if (shots.size() < 2) return null;
        Summary total = summarize(shots.get(0), shots.get(shots.size() - 1));
        Map<Integer, Row> byTid = new HashMap<>();
        for (Row r : total.rows) {
            r.peakPct = 0;
            r.coresMask = 0;
            byTid.put(r.tid, r);
        }
        double gpuBusySum = 0;
        int gpuBusyCount = 0;
        for (int i = 1; i < shots.size(); i++) {
            Summary step = summarize(shots.get(i - 1), shots.get(i));
            for (Row r : step.rows) {
                Row t = byTid.get(r.tid);
                if (t == null) continue;
                // Only count where it was running, not where it last slept.
                if (r.cpuPct >= 1.0) t.coresMask |= r.coresMask;
                if (r.cpuPct > t.peakPct) t.peakPct = r.cpuPct;
            }
            if (step.gpuBusyPct >= 0) {
                gpuBusySum += step.gpuBusyPct;
                gpuBusyCount++;
            }
        }
        if (gpuBusyCount > 0) total.gpuBusyPct = gpuBusySum / gpuBusyCount;
        return total;
    }

    // ------------------------------------------------------------------
    // CPU layout
    // ------------------------------------------------------------------

    /** Cores faster than the slowest kind; 0 when the layout is unknown or uniform. */
    long bigCoresMask() {
        int min = Integer.MAX_VALUE;
        int max = -1;
        for (int i = 0; i < cpuCount; i++) {
            if (cpuMaxKhz[i] <= 0) return 0;
            min = Math.min(min, cpuMaxKhz[i]);
            max = Math.max(max, cpuMaxKhz[i]);
        }
        if (max <= min) return 0;
        long mask = 0;
        for (int i = 0; i < cpuCount && i < 64; i++) {
            if (cpuMaxKhz[i] > min) mask |= 1L << i;
        }
        return mask;
    }

    long allCoresMask() {
        return cpuCount >= 64 ? -1L : (1L << cpuCount) - 1;
    }

    /** "0-2 @1.8/2.0  3-6 @2.8/2.8  7 @3.2/3.2 GHz" (current / maximum per kind of core). */
    String describeCpus(Snapshot s) {
        TreeMap<Integer, long[]> kinds = new TreeMap<>();   // max kHz -> {mask, cur sum, cur count, cap min}
        for (int i = 0; i < cpuCount; i++) {
            long[] k = kinds.get(cpuMaxKhz[i]);
            if (k == null) {
                k = new long[]{0, 0, 0, Long.MAX_VALUE};
                kinds.put(cpuMaxKhz[i], k);
            }
            if (i < 64) k[0] |= 1L << i;
            int cur = s != null && s.cpuCurKhz != null && i < s.cpuCurKhz.length ? s.cpuCurKhz[i] : -1;
            if (cur > 0) {
                k[1] += cur;
                k[2]++;
            }
            int cap = s != null && s.cpuCapKhz != null && i < s.cpuCapKhz.length ? s.cpuCapKhz[i] : -1;
            if (cap > 0) k[3] = Math.min(k[3], cap);
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<Integer, long[]> e : kinds.entrySet()) {
            long[] k = e.getValue();
            if (sb.length() > 0) sb.append("  ");
            sb.append(coreList(k[0])).append(" @");
            sb.append(k[2] > 0 ? ghz(k[1] / k[2]) : "?");
            sb.append('/').append(e.getKey() > 0 ? ghz(e.getKey()) : "?");
            if (e.getKey() > 0 && k[3] != Long.MAX_VALUE && k[3] < e.getKey() * 0.97) {
                sb.append(" (capped ").append(ghz(k[3])).append(')');
            }
        }
        sb.append(" GHz");
        return sb.toString();
    }

    static String ghz(long khz) {
        return String.format(Locale.US, "%.1f", khz / 1e6);
    }

    /** Bit mask to "0-2 5 7". */
    static String coreList(long mask) {
        if (mask == 0) return "-";
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < 64) {
            if ((mask >>> i & 1) == 0) {
                i++;
                continue;
            }
            int j = i;
            while (j + 1 < 64 && (mask >>> (j + 1) & 1) != 0) j++;
            if (sb.length() > 0) sb.append(' ');
            sb.append(i);
            if (j > i) sb.append(j == i + 1 ? " " : "-").append(j);
            i = j + 1;
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------
    // Text
    // ------------------------------------------------------------------

    /**
     * One plain sentence about what is holding the frame rate back, from the
     * command thread's own time split and the busiest game thread.
     */
    static String verdict(Summary s) {
        if (s.fps < 0) return "The game has not started drawing yet.";
        if (s.fps < 0.5) return "No frames in this window (loading, paused or stuck).";
        Row busiest = null;
        for (Row r : s.rows) {
            if (COMMAND_THREAD.equals(r.name)) continue;
            if (busiest == null || r.cpuPct > busiest.cpuPct) busiest = r;
        }
        double commandBusy = s.replayPct + s.submitPct + s.commandWorkPct;
        if (s.gpuWaitPct >= 25) {
            return String.format(Locale.US,
                    "GPU-bound: the graphics thread spent %.0f%% of the time waiting for the "
                            + "graphics chip or its driver.", s.gpuWaitPct);
        }
        if (commandBusy >= 80) {
            return String.format(Locale.US,
                    "CPU-bound on the graphics command thread: %.0f%% busy on one core "
                            + "(%.0f%% translating draws, %.0f%% in the driver).",
                    commandBusy, s.commandWorkPct, s.replayPct + s.submitPct);
        }
        if (busiest != null && busiest.cpuPct >= 85) {
            return String.format(Locale.US,
                    "CPU-bound on game code: thread \"%s\" is using %.0f%% of a core; the "
                            + "graphics thread is idle %.0f%% of the time waiting for it.",
                    busiest.name, busiest.cpuPct, s.stallPct);
        }
        if (busiest != null && busiest.waitPct >= 20) {
            return String.format(Locale.US,
                    "Threads are queueing for cores: \"%s\" waited %.0f%% of the time to get one.",
                    busiest.name, busiest.waitPct);
        }
        return String.format(Locale.US,
                "No single limit: graphics thread %.0f%% busy, busiest game thread %.0f%%. "
                        + "The game may simply be at its own frame cap.",
                commandBusy, busiest != null ? busiest.cpuPct : 0);
    }

    static String num(double v, String format) {
        return v < 0 ? "?" : String.format(Locale.US, format, v);
    }

    String gpuLine(Summary s) {
        StringBuilder sb = new StringBuilder();
        sb.append("GPU busy ").append(num(s.gpuBusyPct, "%.0f%%"));
        if (s.gpuHz > 0) {
            sb.append(" @").append(String.format(Locale.US, "%.0f", s.gpuHz / 1e6));
            if (gpuMaxHz > 0) sb.append('/').append(String.format(Locale.US, "%.0f", gpuMaxHz / 1e6));
            sb.append(" MHz");
        }
        return sb.toString();
    }

    /** Compact on-screen text: sized to be legible in a photo of the screen. */
    String hudText(Summary s, Snapshot now, String header, int maxThreads) {
        StringBuilder sb = new StringBuilder();
        sb.append(header).append("  ").append(num(s.fps, "%.1f fps")).append('\n');
        sb.append("draws ").append(num(s.drawsPerFrame, "%.0f"))
                .append("  passes ").append(num(s.passesPerFrame, "%.0f"))
                .append("  resolves ").append(num(s.resolvesPerFrame, "%.0f"))
                .append(" per frame\n");
        sb.append("gfx thread: work ").append(num(s.commandWorkPct, "%.0f%%"))
                .append("  driver ").append(num(s.replayPct < 0 ? -1 : s.replayPct + s.submitPct, "%.0f%%"))
                .append("  GPU wait ").append(num(s.gpuWaitPct, "%.0f%%"))
                .append("  idle ").append(num(s.stallPct, "%.0f%%")).append('\n');
        sb.append(gpuLine(s)).append("  new shaders ").append(num(s.pipelinesPerSec, "%.0f/s")).append('\n');
        sb.append(String.format(Locale.US, "%-16s %5s %5s  %s\n", "THREAD", "CPU%", "WAIT%", "CORE"));
        int shown = 0;
        for (Row r : s.rows) {
            if (shown >= maxThreads || r.cpuPct < 1.0) break;
            sb.append(String.format(Locale.US, "%-16s %5.0f %5s  %s\n", clip(r.name, 16), r.cpuPct,
                    num(r.waitPct, "%.0f"), r.lastCpu >= 0 ? String.valueOf(r.lastCpu) : "?"));
            shown++;
        }
        sb.append("all threads ").append(num(s.processCpuPct, "%.0f%%")).append("  cores ")
                .append(describeCpus(now));
        return sb.toString();
    }

    static String clip(String s, int max) {
        if (s == null) return "?";
        return s.length() <= max ? s : s.substring(0, max);
    }

    /** The measured part of the saved report. */
    String reportText(List<Snapshot> shots) {
        StringBuilder sb = new StringBuilder();
        Summary total = aggregate(shots);
        if (total == null) return "Not enough samples.\n";
        Snapshot last = shots.get(shots.size() - 1);

        sb.append("== Summary (").append(num(total.seconds, "%.1f")).append(" s) ==\n");
        sb.append("Likely limit: ").append(verdict(total)).append('\n');
        sb.append("Frame rate: ").append(num(total.fps, "%.1f")).append(" fps\n");
        sb.append("Per frame: ").append(num(total.drawsPerFrame, "%.0f")).append(" draws, ")
                .append(num(total.passesPerFrame, "%.0f")).append(" render passes, ")
                .append(num(total.resolvesPerFrame, "%.0f")).append(" resolves, ")
                .append(num(total.submitsPerFrame, "%.1f")).append(" submissions\n");
        sb.append("Graphics command thread time: ")
                .append(num(total.commandWorkPct, "%.0f%%")).append(" translating draws, ")
                .append(num(total.replayPct, "%.0f%%")).append(" replaying into the driver, ")
                .append(num(total.submitPct, "%.0f%%")).append(" in queue submit, ")
                .append(num(total.gpuWaitPct, "%.0f%%")).append(" waiting for the GPU, ")
                .append(num(total.stallPct, "%.0f%%")).append(" idle (waiting for the game)\n");
        sb.append("Per second: ").append(num(total.pipelinesPerSec, "%.1f")).append(" pipelines compiled, ")
                .append(num(total.shadersPerSec, "%.1f")).append(" shaders translated, ")
                .append(num(total.textureLoadsPerSec, "%.0f")).append(" texture uploads, ")
                .append(num(total.jitPerSec, "%.0f")).append(" functions JIT-compiled, ")
                .append(num(total.watchFaultsPerSec, "%.0f")).append(" memory-watch faults\n");
        sb.append(gpuLine(total));
        if (gpuModel != null) sb.append("  (").append(gpuModel).append(')');
        sb.append('\n');
        sb.append("Process CPU: ").append(num(total.processCpuPct, "%.0f%%"))
                .append(" of one core in total (").append(num(total.threadsCpuPct, "%.0f%%"))
                .append(" from threads still alive; the rest ran in short-lived threads)\n");
        sb.append("Cores: ").append(describeCpus(last)).append('\n');
        sb.append("Big cores: ").append(coreList(bigCoresMask())).append("   governors: ");
        String previous = null;
        for (int i = 0; i < cpuCount; i++) {
            String g = cpuGovernor[i] == null ? "?" : cpuGovernor[i];
            if (!g.equals(previous)) sb.append(i).append('=').append(g).append(' ');
            previous = g;
        }
        sb.append("\n\n");

        sb.append("== Threads (average over the window; 100 = one full core) ==\n");
        sb.append(String.format(Locale.US, "%-16s %6s %6s %6s %4s %2s  %-10s %s\n",
                "NAME", "CPU%", "PEAK%", "WAIT%", "NICE", "ST", "CORES", "TID"));
        int listed = 0;
        for (Row r : total.rows) {
            if (r.cpuPct < 0.3 && listed >= 12) break;
            sb.append(String.format(Locale.US, "%-16s %6.1f %6.1f %6s %4d %2s  %-10s %d\n",
                    clip(r.name, 16), r.cpuPct, r.peakPct, num(r.waitPct, "%.1f"), r.nice,
                    String.valueOf(r.state), coreList(r.coresMask), r.tid));
            listed++;
        }
        sb.append("(").append(total.rows.size()).append(" threads in all)\n\n");

        sb.append("== Second by second ==\n");
        sb.append(String.format(Locale.US, "%3s %6s %6s %6s %5s %5s %5s %5s %5s %6s %5s  %s\n",
                "#", "FPS", "DRAWS", "PASSES", "WORK%", "DRV%", "GPUW%", "IDLE%", "GPU%", "GPUMHZ",
                "SHD/S", "TOP THREADS (CPU% @core)"));
        for (int i = 1; i < shots.size(); i++) {
            Summary step = summarize(shots.get(i - 1), shots.get(i));
            StringBuilder top = new StringBuilder();
            int shown = 0;
            for (Row r : step.rows) {
                if (shown >= 4 || r.cpuPct < 5) break;
                if (top.length() > 0) top.append(", ");
                top.append(clip(r.name, 16)).append(' ')
                        .append(String.format(Locale.US, "%.0f", r.cpuPct)).append('@')
                        .append(r.lastCpu >= 0 ? String.valueOf(r.lastCpu) : "?");
                shown++;
            }
            sb.append(String.format(Locale.US, "%3d %6s %6s %6s %5s %5s %5s %5s %5s %6s %5s  %s\n",
                    i, num(step.fps, "%.1f"), num(step.drawsPerFrame, "%.0f"),
                    num(step.passesPerFrame, "%.0f"), num(step.commandWorkPct, "%.0f"),
                    num(step.replayPct < 0 ? -1 : step.replayPct + step.submitPct, "%.0f"),
                    num(step.gpuWaitPct, "%.0f"), num(step.stallPct, "%.0f"),
                    num(step.gpuBusyPct, "%.0f"),
                    step.gpuHz > 0 ? String.format(Locale.US, "%.0f", step.gpuHz / 1e6) : "?",
                    num(step.pipelinesPerSec, "%.0f"), top));
        }
        sb.append('\n');
        return sb.toString();
    }
}
