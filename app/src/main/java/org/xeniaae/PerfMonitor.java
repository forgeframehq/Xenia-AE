// SPDX-License-Identifier: WTFPL
package org.xeniaae;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;
import android.preference.PreferenceManager;
import android.provider.MediaStore;
import android.util.DisplayMetrics;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * The in-game performance HUD, the shareable performance report and the
 * "big cores only" switch. All measuring happens on one background thread
 * that only exists while the HUD or a report is active.
 */
final class PerfMonitor {
    static final String PREF_HUD = "perf_hud";
    static final String PREF_BIG_CORES = "big_cores_only";

    static final int REPORT_SECONDS = 10;
    private static final int SETTLE_MS = 1500;
    private static final int LOG_TAIL_BYTES = 48 * 1024;

    private final Activity activity;
    private final TextView hud;
    private final String gameTitle;
    private final String titleId;
    private final String configPath;
    private final SharedPreferences prefs;

    private final Object lock = new Object();
    private boolean workerRunning;          // guarded by lock
    private volatile boolean hudWanted;
    private volatile boolean reportWanted;
    private volatile boolean stopped;
    private PerfSampler sampler;            // owned by the worker thread
    private PerfSampler layout;             // CPU layout only, UI thread

    PerfMonitor(Activity activity, TextView hud, String gameTitle, String titleId, String configPath) {
        this.activity = activity;
        this.hud = hud;
        this.gameTitle = gameTitle;
        this.titleId = titleId;
        this.configPath = configPath;
        this.prefs = PreferenceManager.getDefaultSharedPreferences(activity);
        this.hudWanted = prefs.getBoolean(PREF_HUD, false);
        if (hudWanted) ensureWorker();
    }

    // ------------------------------------------------------------------
    // Switches
    // ------------------------------------------------------------------

    boolean isHudOn() {
        return hudWanted;
    }

    boolean isRecording() {
        return reportWanted;
    }

    void setHud(boolean on) {
        hudWanted = on;
        prefs.edit().putBoolean(PREF_HUD, on).apply();
        if (on) {
            ensureWorker();
        } else if (!reportWanted && hud != null) {
            hud.setVisibility(View.GONE);
        }
    }

    /** Measures the running game for REPORT_SECONDS, then offers the file. */
    void startReport() {
        if (reportWanted) return;
        reportWanted = true;
        if (hud != null) {
            hud.setText("Recording performance for " + REPORT_SECONDS + " seconds - keep playing...");
            hud.setVisibility(View.VISIBLE);
        }
        ensureWorker();
    }

    void stop() {
        stopped = true;
    }

    boolean isBigCoresOn() {
        return prefs.getBoolean(PREF_BIG_CORES, false);
    }

    private PerfSampler layout() {
        if (layout == null) layout = new PerfSampler();
        return layout;
    }

    /**
     * Applies the saved core choice to every thread of this process. Cheap,
     * and safe to repeat: Android can reset it when the app leaves the screen.
     * Returns the cores now in use as text, or null if nothing was changed.
     */
    String applyCorePreference(boolean alsoRestoreWhenOff) {
        try {
            if (Emulator.get == null) return null;
            PerfSampler cpu = layout();
            long big = cpu.bigCoresMask();
            if (isBigCoresOn()) {
                if (big == 0) return null;
                Emulator.get.set_cpu_affinity(big);
                return PerfSampler.coreList(big);
            }
            if (alsoRestoreWhenOff) {
                Emulator.get.set_cpu_affinity(cpu.allCoresMask());
                return PerfSampler.coreList(cpu.allCoresMask());
            }
        } catch (Throwable t) {
            android.util.Log.w("XForge", "core preference: " + t);
        }
        return null;
    }

    /** Flips the switch; returns the message to show. */
    String toggleBigCores() {
        boolean on = !isBigCoresOn();
        long big = layout().bigCoresMask();
        if (on && big == 0) {
            return "This device reports no slower cores, so there is nothing to switch.";
        }
        prefs.edit().putBoolean(PREF_BIG_CORES, on).apply();
        String cores = applyCorePreference(true);
        if (on) return "Big cores only: on (cores " + (cores != null ? cores : "?") + ")";
        return "Big cores only: off (all cores)";
    }

    // ------------------------------------------------------------------
    // Worker
    // ------------------------------------------------------------------

    private void ensureWorker() {
        synchronized (lock) {
            if (workerRunning) return;
            workerRunning = true;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    loop();
                } catch (Throwable e) {
                    android.util.Log.w("XForge", "perf worker: " + e);
                    synchronized (lock) {
                        workerRunning = false;
                    }
                    reportWanted = false;
                }
            }
        }, "XF Perf");
        t.setDaemon(true);
        t.start();
    }

    private void loop() {
        if (sampler == null) sampler = new PerfSampler();
        PerfSampler.Snapshot previous = null;
        List<PerfSampler.Snapshot> shots = null;
        PerfSampler.BlockProfile blocked = null;
        final String version = appVersion();
        while (true) {
            synchronized (lock) {
                if (stopped || !(hudWanted || reportWanted)) {
                    workerRunning = false;
                    break;
                }
            }
            if (reportWanted && shots == null) {
                // The side menu has only just closed: let the game get going again.
                pause(SETTLE_MS);
                shots = new ArrayList<>();
                blocked = new PerfSampler.BlockProfile();
                previous = null;
            }
            PerfSampler.Snapshot now = sampler.take(readCounters());
            if (shots != null) shots.add(now);
            if (previous != null) {
                PerfSampler.Summary s = PerfSampler.summarize(previous, now);
                String header = "XForge " + version;
                if (shots != null) {
                    header += "  REC " + Math.max(0, REPORT_SECONDS + 1 - shots.size()) + "s";
                }
                show(sampler.hudText(s, now, header, shots != null ? 5 : 7));
            }
            previous = now;
            if (shots != null && shots.size() > REPORT_SECONDS) {
                finishReport(shots, blocked);
                shots = null;
                blocked = null;
                reportWanted = false;
            }
            if (shots != null && blocked != null) {
                // While recording, also sample what the graphics thread sleeps in.
                if (now.counters != null && now.counters.length > PerfSampler.X_GLOBAL_LOCK_ADDRESS) {
                    blocked.globalLockAddress = now.counters[PerfSampler.X_GLOBAL_LOCK_ADDRESS];
                }
                int tid = 0;
                for (PerfSampler.ThreadStat t : now.threads.values()) {
                    if (PerfSampler.isCommandThread(t.name)) {
                        tid = t.tid;
                        break;
                    }
                }
                final long until = System.nanoTime() + 1_000_000_000L;
                while (System.nanoTime() < until && !stopped) {
                    if (tid > 0) sampler.sampleBlocked(tid, blocked);
                    pause(10);
                }
            } else {
                pause(1000);
            }
        }
        if (!stopped) {
            activity.runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    if (!hudWanted && !reportWanted && hud != null) hud.setVisibility(View.GONE);
                }
            });
        }
    }

    private static void pause(int ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private void show(final String text) {
        if (hud == null) return;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                if (!hudWanted && !reportWanted) return;
                hud.setText(text);
                hud.setVisibility(View.VISIBLE);
            }
        });
    }

    private static long[] readCounters() {
        try {
            return Emulator.get != null ? Emulator.get.perf_counters() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String gpuInfo() {
        try {
            String s = Emulator.get != null ? Emulator.get.perf_gpu_info() : null;
            return s == null || s.isEmpty() ? "unknown (game not started?)" : s;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private String appVersion() {
        try {
            PackageInfo info = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0);
            return info.versionName;
        } catch (Throwable t) {
            return "?";
        }
    }

    // ------------------------------------------------------------------
    // Report
    // ------------------------------------------------------------------

    private void finishReport(List<PerfSampler.Snapshot> shots, PerfSampler.BlockProfile blocked) {
        String text;
        String headline;
        try {
            PerfSampler.Summary total = PerfSampler.aggregate(shots);
            headline = total == null ? "Not enough samples."
                    : PerfSampler.num(total.fps, "%.1f fps") + "\n" + PerfSampler.verdict(total);
            text = buildReport(shots, blocked);
        } catch (Throwable t) {
            headline = "The report could not be built.";
            text = "Report failed: " + t + "\n";
        }
        final String name = "xforge-report-"
                + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
        Uri uri = null;
        String where = null;
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                uri = saveToDownloads(name, text);
                where = "Downloads/XForge360/" + name;
            } else {
                File dir = activity.getExternalFilesDir(null);
                if (dir != null) {
                    File out = new File(dir, name);
                    try (FileOutputStream os = new FileOutputStream(out)) {
                        os.write(text.getBytes(StandardCharsets.UTF_8));
                    }
                    where = out.getAbsolutePath();
                }
            }
        } catch (Throwable t) {
            android.util.Log.w("XForge", "saving report: " + t);
        }
        final String fText = text;
        final String fHeadline = headline;
        final Uri fUri = uri;
        final String fWhere = where;
        activity.runOnUiThread(new Runnable() {
            @Override
            public void run() {
                showReportDialog(fHeadline, fWhere, fUri, fText);
            }
        });
    }

    private Uri saveToDownloads(String name, String text) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        values.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/XForge360");
        ContentResolver resolver = activity.getContentResolver();
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("could not create the file in Downloads");
        try (OutputStream out = resolver.openOutputStream(uri)) {
            if (out == null) throw new IOException("could not open the file in Downloads");
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return uri;
    }

    private void showReportDialog(String headline, String where, final Uri uri, final String text) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        if (!hudWanted && hud != null) hud.setVisibility(View.GONE);
        AlertDialog.Builder b = new AlertDialog.Builder(activity, android.R.style.Theme_Material_Dialog_Alert);
        b.setTitle("Performance report");
        b.setMessage(headline + "\n\n" + (where != null
                ? "Saved to " + where
                : "The file could not be saved - use Copy text instead."));
        if (uri != null) {
            b.setPositiveButton("Share", new DialogInterface.OnClickListener() {
                @Override
                public void onClick(DialogInterface dialog, int which) {
                    share(uri);
                }
            });
        }
        b.setNeutralButton("Copy text", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                copy(text);
            }
        });
        b.setNegativeButton("Close", null);
        try {
            b.show();
        } catch (Throwable t) {
            android.util.Log.w("XForge", "report dialog: " + t);
        }
    }

    private void share(Uri uri) {
        try {
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, "XForge 360 performance report");
            send.setClipData(ClipData.newRawUri("XForge 360 performance report", uri));
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(Intent.createChooser(send, "Send the report"));
        } catch (Throwable t) {
            Toast.makeText(activity, "Couldn't open the share sheet: " + t.getMessage(),
                    Toast.LENGTH_LONG).show();
        }
    }

    private void copy(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("XForge 360 performance report", text));
                Toast.makeText(activity, "Report copied - paste it into the chat.",
                        Toast.LENGTH_LONG).show();
            }
        } catch (Throwable t) {
            Toast.makeText(activity, "Couldn't copy: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private String buildReport(List<PerfSampler.Snapshot> shots, PerfSampler.BlockProfile blocked) {
        StringBuilder sb = new StringBuilder(64 * 1024);
        sb.append("XForge 360 performance report\n");
        sb.append("Generated: ")
                .append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(new Date()))
                .append('\n');
        sb.append("App: ").append(appVersion()).append("  ").append(activity.getPackageName()).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" (").append(Build.DEVICE).append(", ").append(Build.HARDWARE).append(")");
        if (Build.VERSION.SDK_INT >= 31) {
            sb.append("  SoC: ").append(Build.SOC_MANUFACTURER).append(' ').append(Build.SOC_MODEL);
        }
        sb.append('\n');
        sb.append("Android: ").append(Build.VERSION.RELEASE).append(" (API ")
                .append(Build.VERSION.SDK_INT).append(")\n");
        try {
            DisplayMetrics dm = activity.getResources().getDisplayMetrics();
            float hz = activity.getWindowManager().getDefaultDisplay().getRefreshRate();
            sb.append("Display: ").append(dm.widthPixels).append('x').append(dm.heightPixels)
                    .append(String.format(Locale.US, " @ %.0f Hz", hz)).append('\n');
        } catch (Throwable ignored) {
        }
        sb.append("Game: ").append(gameTitle != null ? gameTitle : "?")
                .append(" [").append(titleId != null ? titleId : "?").append("]\n");
        sb.append("GPU in use: ").append(gpuInfo()).append('\n');
        String driver = unquote(configValue(configPath, "vulkan_lib_path"));
        sb.append("Driver setting: ").append(driver == null || driver.isEmpty()
                || driver.equals("default") ? "built-in (no custom driver)" : driver);
        String mode = unquote(configValue(configPath, "turnip_debug"));
        if (mode != null && !mode.isEmpty()) sb.append("  TU_DEBUG=").append(mode);
        sb.append('\n');
        appendShaderCache(sb);
        sb.append("Big cores only: ").append(isBigCoresOn() ? "on" : "off").append('\n');
        appendPower(sb);
        appendMemory(sb);
        sb.append('\n');

        sb.append(sampler.reportText(shots));
        if (blocked != null) {
            sb.append(PerfSampler.describeBlocked(PerfSampler.COMMAND_THREAD, blocked));
        }

        appendThermalZones(sb);
        appendConfig(sb, configPath);
        appendLogTail(sb, new File(Application.get_app_data_dir(), "xe.log"));
        return sb.toString();
    }

    private void appendPower(StringBuilder sb) {
        try {
            PowerManager pm = (PowerManager) activity.getSystemService(Context.POWER_SERVICE);
            sb.append("Thermal: ");
            if (pm != null && Build.VERSION.SDK_INT >= 29) {
                // 0 none, 1 light, 2 moderate, 3 severe, 4 critical, 5 emergency, 6 shutdown
                sb.append("status ").append(pm.getCurrentThermalStatus());
            } else {
                sb.append("status ?");
            }
            if (pm != null && Build.VERSION.SDK_INT >= 30) {
                sb.append(String.format(Locale.US, ", headroom %.2f (1.00 = throttling)",
                        pm.getThermalHeadroom(0)));
            }
            if (pm != null) sb.append(", battery saver ").append(pm.isPowerSaveMode() ? "on" : "off");
            Intent battery = activity.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (battery != null) {
                int temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
                int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
                int plugged = battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                sb.append(String.format(Locale.US, ", battery %.1f C %d%%%s", temp / 10.0,
                        scale > 0 ? level * 100 / scale : level, plugged != 0 ? " charging" : ""));
            }
            sb.append('\n');
        } catch (Throwable t) {
            sb.append("(power info unavailable)\n");
        }
    }

    private void appendMemory(StringBuilder sb) {
        try {
            ActivityManager am = (ActivityManager) activity.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            if (am != null) am.getMemoryInfo(mi);
            sb.append(String.format(Locale.US, "Memory: %.1f GB free of %.1f GB%s",
                    mi.availMem / 1073741824.0, mi.totalMem / 1073741824.0,
                    mi.lowMemory ? " (LOW)" : ""));
            String status = sampler.readSmall("/proc/self/status");
            if (status != null) {
                for (String line : status.split("\n")) {
                    if (line.startsWith("VmRSS:") || line.startsWith("VmSwap:")) {
                        sb.append(", ").append(line.replaceAll("\\s+", " ").trim());
                    }
                }
            }
            sb.append('\n');
        } catch (Throwable t) {
            sb.append("(memory info unavailable)\n");
        }
    }

    private void appendThermalZones(StringBuilder sb) {
        sb.append("== Temperatures ==\n");
        int found = 0;
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < 128; i++) {
            String base = "/sys/class/thermal/thermal_zone" + i + "/";
            String type = sampler.readLine(base + "type");
            if (type == null) continue;
            long raw = sampler.readLong(base + "temp", Long.MIN_VALUE);
            if (raw == Long.MIN_VALUE) continue;
            double c = Math.abs(raw) > 1000 ? raw / 1000.0 : raw;
            if (c < 1 || c > 150) continue;
            line.append(String.format(Locale.US, "%s %.0f", type, c));
            found++;
            if (found % 6 == 0) {
                sb.append(line).append('\n');
                line.setLength(0);
            } else {
                line.append("  |  ");
            }
        }
        if (line.length() > 0) sb.append(line).append('\n');
        if (found == 0) sb.append("(not readable on this device)\n");
        sb.append('\n');
    }

    /** Strips one pair of TOML quotes, single or double. */
    private static String unquote(String value) {
        if (value == null) return null;
        value = value.trim();
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' || first == '\'') && first == last) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }

    /** The raw text after "key =" in the settings file, or null. */
    private static String configValue(String path, String key) {
        if (path == null) return null;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(path), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                int eq = line.indexOf('=');
                if (eq < 0 || !line.substring(0, eq).trim().equals(key)) continue;
                String value = line.substring(eq + 1);
                int comment = value.indexOf("\t#");
                if (comment >= 0) value = value.substring(0, comment);
                return value.trim();
            }
        } catch (IOException ignored) {
        }
        return null;
    }

    private static void appendShaderCache(StringBuilder sb) {
        try {
            long[] totals = new long[2];   // bytes, files
            StringBuilder names = new StringBuilder();
            walkCache(new File(Application.get_app_data_dir(), "cache"), totals, names, 0);
            sb.append(String.format(Locale.US, "Shader cache on disk: %d files, %.1f MB",
                    totals[1], totals[0] / 1048576.0));
            if (names.length() > 0) sb.append(" (").append(names).append(')');
            sb.append('\n');
        } catch (Throwable t) {
            sb.append("Shader cache on disk: unknown\n");
        }
    }

    private static void walkCache(File dir, long[] totals, StringBuilder names, int depth) {
        File[] files = dir.listFiles();
        if (files == null || depth > 6) return;
        for (File f : files) {
            if (f.isDirectory()) {
                walkCache(f, totals, names, depth + 1);
                continue;
            }
            totals[0] += f.length();
            totals[1]++;
            if (totals[1] <= 12) {
                if (names.length() > 0) names.append(", ");
                names.append(f.getName()).append(' ').append(f.length() / 1024).append('K');
            }
        }
    }

    private static void appendConfig(StringBuilder sb, String path) {
        sb.append("== Settings (").append(path).append(") ==\n");
        if (path == null) {
            sb.append("(unknown)\n\n");
            return;
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(path), StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                // Every setting carries a long help text after a tab; drop it.
                int comment = line.indexOf("\t#");
                if (comment >= 0) line = line.substring(0, comment);
                line = line.replaceAll("\\s+$", "");
                if (line.isEmpty()) continue;
                sb.append(line).append('\n');
            }
        } catch (IOException e) {
            sb.append("(unreadable: ").append(e.getMessage()).append(")\n");
        }
        sb.append('\n');
    }

    private static void appendLogTail(StringBuilder sb, File log) {
        sb.append("== Emulator log, last part (").append(log.getName()).append(") ==\n");
        try (RandomAccessFile f = new RandomAccessFile(log, "r")) {
            long length = f.length();
            long start = Math.max(0, length - LOG_TAIL_BYTES);
            f.seek(start);
            byte[] data = new byte[(int) (length - start)];
            f.readFully(data);
            String text = new String(data, StandardCharsets.UTF_8);
            if (start > 0) {
                int nl = text.indexOf('\n');
                if (nl >= 0) text = text.substring(nl + 1);
            }
            // Real log lines start with a level letter and '>'. The settings and
            // title tables the engine also prints there are already in this report.
            int kept = 0;
            for (String line : text.split("\n")) {
                if (line.length() > 2 && line.charAt(1) == '>') {
                    sb.append(line).append('\n');
                    kept++;
                }
            }
            if (kept == 0) sb.append("(nothing logged at the current log level)\n");
        } catch (Throwable t) {
            sb.append("(no log: ").append(t.getMessage()).append(")\n");
        }
    }
}
