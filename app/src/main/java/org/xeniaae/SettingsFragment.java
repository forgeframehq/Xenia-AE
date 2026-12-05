package org.xeniaae;

import android.app.AlertDialog;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.preference.PreferenceManager;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.SwitchCompat;
import androidx.fragment.app.Fragment;

import java.io.File;

/**
 * The curated Settings tab: Dark Mode, Refresh Game List, Video (Resolution,
 * Custom Driver, Frame Rate, Overlay), Audio, plus the pre-existing Xenia-AE
 * screens (Key Mappers, Virtual Pad Edit, Open File Manager, Advanced
 * Settings, About) folded in under "More".
 */
public class SettingsFragment extends Fragment {

    private static final String[] RESOLUTION_LABELS = {"360p", "480p", "720p", "1080p"};
    // Indices into es_arr_v_video_internal_display_resolution / es_arr_video_internal_display_resolution
    // (640x480, 848x480, 1280x720, 1920x1080 — closest matches Xenia actually offers).
    private static final String[] RESOLUTION_VALUES = {"0", "5", "8", "16"};

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater,
                             @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.fragment_settings, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        // Dark-only app: no theme switch.
        view.findViewById(R.id.row_dark_mode).setVisibility(View.GONE);

        setupClickRow(view, R.id.row_refresh_list, getString(R.string.settings_refresh_game_list), null,
                v -> ((MainActivity) requireActivity()).refreshGameList());

        setupClickRow(view, R.id.row_preset, "Graphics preset", currentPresetLabel(),
                v -> showPresetPicker(view));

        // Resolution, language and region are console-wide settings in the
        // aX360e 1.21 engine, edited on its Xbox Settings screen (with profiles).
        setupClickRow(view, R.id.row_resolution, getString(R.string.xbox_settings),
                getString(R.string.xbox_settings_console_hint),
                v -> startActivity(new Intent(requireContext(), XboxSettings.class)));

        setupClickRow(view, R.id.row_custom_driver, getString(R.string.settings_custom_driver),
                currentDriverLabel(), v -> showDriverPicker(view));
        setupClickRow(view, R.id.row_turnip_mode, "Turnip rendering mode",
                currentTurnipModeLabel(), v -> showTurnipModePicker(view));

        final boolean vsyncOn = readGlobalBool("GPU|vsync", true);
        setupSwitchRow(view, R.id.row_frame_rate, getString(R.string.settings_frame_rate),
                vsyncOn ? getString(R.string.settings_frame_rate_30) : getString(R.string.settings_frame_rate_60),
                !vsyncOn,
                checked -> writeGlobalBool("GPU|vsync", !checked));

        final SharedPrefsHelper prefs = new SharedPrefsHelper(requireContext());
        setupSwitchRow(view, R.id.row_overlay, getString(R.string.settings_overlay),
                getString(R.string.settings_overlay_subtitle),
                readGlobalBool("UI|show_fps_overlay", false),
                checked -> writeGlobalBool("UI|show_fps_overlay", checked));

        setupSwitchRow(view, R.id.row_audio, getString(R.string.settings_audio_driver), null,
                !readGlobalBool("APU|mute", false),
                checked -> writeGlobalBool("APU|mute", !checked));

        setupClickRow(view, R.id.row_key_mappers, getString(R.string.key_mappers), null,
                v -> startActivity(new Intent(requireContext(), KeyMapActivity.class)));

        setupClickRow(view, R.id.row_virtual_pad_edit, getString(R.string.virtual_pad_edit), null,
                v -> startActivity(new Intent(requireContext(), VirtualControlEdit.class)));

        setupClickRow(view, R.id.row_open_file_mgr, getString(R.string.open_file_manager), null,
                v -> MainActivity.open_file_manager(requireActivity()));

        setupClickRow(view, R.id.row_advanced_settings, getString(R.string.settings_advanced),
                getString(R.string.settings_advanced_subtitle),
                v -> startActivity(new Intent(requireContext(), EmulatorSettings.class)));

        setupClickRow(view, R.id.row_about, getString(R.string.about), null,
                v -> startActivity(new Intent(requireContext(), AboutActivity.class)));
    }

    // ---------------------------------------------------------------------
    // Row helpers
    // ---------------------------------------------------------------------

    private interface OnCheckedChanged { void onChanged(boolean checked); }
    private interface OnRowClick { void onClick(View v); }

    private void setupSwitchRow(View root, int includeId, String title, @Nullable String subtitle,
                                 boolean checked, OnCheckedChanged listener) {
        final View row = root.findViewById(includeId);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
        setSubtitleView(row, subtitle);
        final SwitchCompat sw = row.findViewById(R.id.row_switch);
        // Each switch row is inflated from the same settings_row_switch.xml include,
        // so every instance shares the literal id row_switch. Android's automatic
        // view-instance-state save/restore is keyed by id, which can restore a stale
        // checked value onto the wrong row (or clobber a value we just set) across an
        // activity relaunch. We already fully manage checked state from the real
        // source of truth (prefs/config) on every call, so disable that mechanism.
        sw.setSaveEnabled(false);
        sw.setChecked(checked);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> listener.onChanged(isChecked));
        row.setOnClickListener(v -> sw.toggle());
    }

    private void setupClickRow(View root, int includeId, String title, @Nullable String subtitle,
                                OnRowClick listener) {
        final View row = root.findViewById(includeId);
        ((TextView) row.findViewById(R.id.row_title)).setText(title);
        setSubtitleView(row, subtitle);
        row.setOnClickListener(listener::onClick);
    }

    private void setRowSubtitle(View root, int includeId, String subtitle) {
        setSubtitleView(root.findViewById(includeId), subtitle);
    }

    private void setSubtitleView(View row, @Nullable String subtitle) {
        final TextView subtitleView = row.findViewById(R.id.row_subtitle);
        if (subtitle == null) {
            subtitleView.setVisibility(View.GONE);
        } else {
            subtitleView.setText(subtitle);
            subtitleView.setVisibility(View.VISIBLE);
        }
    }

    // ---------------------------------------------------------------------
    // Resolution
    // ---------------------------------------------------------------------

    private String currentResolutionLabel() {
        final String val = readGlobalString("Video|internal_display_resolution");
        for (int i = 0; i < RESOLUTION_VALUES.length; i++) {
            if (RESOLUTION_VALUES[i].equals(val)) return RESOLUTION_LABELS[i];
        }
        return RESOLUTION_LABELS[2]; // 720p default
    }

    private void showResolutionPicker(View root) {
        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.settings_resolution)
                .setItems(RESOLUTION_LABELS, (dialog, which) -> {
                    writeGlobalString("Video|internal_display_resolution", RESOLUTION_VALUES[which]);
                    setRowSubtitle(root, R.id.row_resolution, RESOLUTION_LABELS[which]);
                })
                .show();
    }

    // ---------------------------------------------------------------------
    // Custom driver (from file) — "from net" is a larger, separate feature
    // (community driver repo integration) and is not implemented here.
    // ---------------------------------------------------------------------

    private static final int REQUEST_CUSTOM_DRIVER = 9001;

    private String currentDriverLabel() {
        final String val = readGlobalString("Vulkan|vulkan_lib_path");
        if (val == null || val.isEmpty() || val.equals("default")) return getString(R.string._default);
        final File f = new File(val);
        return f.getName();
    }

    private void showDriverPicker(View root) {
        final File[] files = Application.get_custom_driver_dir().listFiles();
        final int installedCount = files == null ? 0 : files.length;
        final String[] items = new String[installedCount + 3];
        items[0] = getString(R.string._default);
        for (int i = 0; i < installedCount; i++) items[i + 1] = files[i].getName();
        items[installedCount + 1] = getString(R.string.driver_library_path_dialog_add_hint);
        items[installedCount + 2] = "Download Turnip driver (Snapdragon only)";

        new AlertDialog.Builder(requireContext())
                .setTitle(R.string.settings_custom_driver)
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        writeGlobalString("Vulkan|vulkan_lib_path", "default");
                        setRowSubtitle(root, R.id.row_custom_driver, getString(R.string._default));
                    } else if (which == installedCount + 1) {
                        requestSelectCustomDriverFile();
                    } else if (which == installedCount + 2) {
                        downloadTurnipDriver(root);
                    } else {
                        final File f = files[which - 1];
                        writeGlobalString("Vulkan|vulkan_lib_path", f.getAbsolutePath());
                        setRowSubtitle(root, R.id.row_custom_driver, f.getName());
                    }
                })
                .show();
    }

    // ---------------------------------------------------------------------
    // Graphics presets: one choice instead of the long Advanced list.
    // ---------------------------------------------------------------------

    private static final String PREF_PRESET = "graphics_preset";
    private static final String[] PRESET_NAMES = {"Low", "Medium", "Max"};
    private static final String[] PRESET_HINTS = {
            "Low  \u2014  fastest. Native resolution, cheapest effects.",
            "Medium  \u2014  balanced. Native resolution, sharper upscaling.",
            "Max  \u2014  best picture. 2x resolution, 16x filtering, anti-aliasing. Much slower."};

    // {config key, Low, Medium, Max}
    private static final String[][] PRESET_VALUES = {
            {"GPU|draw_resolution_scale_x", "1", "1", "2"},
            {"GPU|draw_resolution_scale_y", "1", "1", "2"},
            {"GPU|anisotropic_override", "0", "-1", "5"},
            // Not "fake" for Low: games that cull with these queries (Red Dead
        // Redemption) then draw every object, twice the work.
        {"GPU|occlusion_query", "fast", "fast", "fast"},
            {"GPU|readback_resolve", "none", "none", "none"},
            {"GPU|async_shader_compilation", "true", "true", "true"},
            {"Display|postprocess_antialiasing", "none", "none", "fxaa_extreme"},
            {"Display|postprocess_scaling_and_sharpening", "bilinear", "fsr", "fsr"},
            // Logging costs speed in every preset.
            {"Logging|log_level", "0", "1", "1"},
            {"Logging|flush_log", "false", "false", "false"},
            {"Vulkan|vulkan_log_debug_messages", "false", "false", "false"},
    };

    private String currentPresetLabel() {
        final int preset = PreferenceManager.getDefaultSharedPreferences(requireContext())
                .getInt(PREF_PRESET, -1);
        return preset >= 0 && preset < PRESET_NAMES.length
                ? PRESET_NAMES[preset] : "Not set \u2014 tap to choose";
    }

    private void showPresetPicker(View root) {
        new AlertDialog.Builder(requireContext())
                .setTitle("Graphics preset")
                .setItems(PRESET_HINTS, (dialog, which) -> {
                    applyPreset(which);
                    setRowSubtitle(root, R.id.row_preset, PRESET_NAMES[which]);
                    android.widget.Toast.makeText(requireContext(),
                            PRESET_NAMES[which] + " applied. It takes effect the next time a game starts.",
                            android.widget.Toast.LENGTH_LONG).show();
                })
                .show();
    }

    private void applyPreset(int preset) {
        try {
            final Emulator.Config config = Emulator.Config.open_config_file(
                    Application.get_global_config_file().getAbsolutePath());
            for (String[] row : PRESET_VALUES) {
                config.save_config_entry(row[0], row[preset + 1]);
            }
            config.close_config_file();
            PreferenceManager.getDefaultSharedPreferences(requireContext())
                    .edit().putInt(PREF_PRESET, preset).apply();
        } catch (Exception e) {
            android.widget.Toast.makeText(requireContext(), "Couldn't save the preset: " + e,
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------------
    // How the Turnip driver renders (passed to it as TU_DEBUG). Only has an
    // effect when a Turnip custom driver is selected.
    // ---------------------------------------------------------------------

    private static final String[] TURNIP_MODE_VALUES = {"", "sysmem", "gmem"};
    private static final String[] TURNIP_MODE_NAMES = {"Automatic", "Direct", "Tiled"};
    private static final String[] TURNIP_MODE_HINTS = {
            "Automatic  \u2014  the driver decides for every pass (default).",
            "Direct  \u2014  draws straight to memory. Can be much faster in games that switch "
                    + "render targets hundreds of times a frame.",
            "Tiled  \u2014  always uses the chip's fast tile memory. Best for a few heavy passes."};

    private String currentTurnipModeLabel() {
        String val = readGlobalString("Vulkan|turnip_debug");
        if (val == null) val = "";
        for (int i = 0; i < TURNIP_MODE_VALUES.length; i++) {
            if (TURNIP_MODE_VALUES[i].equals(val)) return TURNIP_MODE_NAMES[i] + " (Turnip driver only)";
        }
        return val;
    }

    private void showTurnipModePicker(View root) {
        new AlertDialog.Builder(requireContext())
                .setTitle("Turnip rendering mode")
                .setItems(TURNIP_MODE_HINTS, (dialog, which) -> {
                    writeGlobalString("Vulkan|turnip_debug", TURNIP_MODE_VALUES[which]);
                    setRowSubtitle(root, R.id.row_turnip_mode,
                            TURNIP_MODE_NAMES[which] + " (Turnip driver only)");
                    android.widget.Toast.makeText(requireContext(),
                            TURNIP_MODE_NAMES[which] + " set. It takes effect the next time a game starts.",
                            android.widget.Toast.LENGTH_LONG).show();
                })
                .show();
    }

    // Community Turnip builds for Adreno GPUs, published as adrenotools zips.
    private static final String TURNIP_RELEASES =
            "https://api.github.com/repos/whitebelyash/freedreno_turnip-CI/releases?per_page=8";

    private static byte[] httpGet(String url) throws Exception {
        final java.net.HttpURLConnection conn =
                (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "XForge360/1.0");
        conn.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream");
        if (conn.getResponseCode() != 200) {
            throw new java.io.IOException("HTTP " + conn.getResponseCode());
        }
        try (java.io.InputStream in = conn.getInputStream();
             java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            final byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            return out.toByteArray();
        }
    }

    /** Lists recent Turnip releases, lets the user pick one, then downloads and installs it. */
    private void downloadTurnipDriver(View root) {
        final android.app.Activity act = requireActivity();
        android.widget.Toast.makeText(act, "Fetching driver list\u2026",
                android.widget.Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final java.util.ArrayList<String> labels = new java.util.ArrayList<>();
            final java.util.ArrayList<String> urls = new java.util.ArrayList<>();
            final java.util.ArrayList<String> names = new java.util.ArrayList<>();
            String error = null;
            try {
                final org.json.JSONArray releases = new org.json.JSONArray(
                        new String(httpGet(TURNIP_RELEASES), java.nio.charset.StandardCharsets.UTF_8));
                for (int i = 0; i < releases.length(); i++) {
                    final org.json.JSONObject rel = releases.getJSONObject(i);
                    final String relName = rel.optString("name", rel.optString("tag_name", "Turnip"));
                    final org.json.JSONArray assets = rel.optJSONArray("assets");
                    if (assets == null) continue;
                    for (int a = 0; a < assets.length(); a++) {
                        final org.json.JSONObject asset = assets.getJSONObject(a);
                        final String name = asset.optString("name", "");
                        if (!name.toLowerCase().endsWith(".zip")) continue;
                        labels.add(relName + "\n" + name);
                        urls.add(asset.optString("browser_download_url", ""));
                        names.add(name);
                    }
                }
                if (labels.isEmpty()) error = "No driver packages found.";
            } catch (Exception e) {
                error = "Couldn't reach the driver list: " + e.getMessage();
            }
            final String final_error = error;
            final String gpu_model = readFirstLine("/sys/class/kgsl/kgsl-3d0/gpu_model");
            final int recommended = final_error != null ? -1 : pickRecommendedTurnip(labels, gpu_model);
            act.runOnUiThread(() -> {
                if (!isAdded()) return;
                if (final_error != null) {
                    android.widget.Toast.makeText(act, final_error,
                            android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                final Runnable show_all = () -> new AlertDialog.Builder(act)
                        .setTitle("Turnip drivers (newest first)")
                        .setItems(labels.toArray(new String[0]), (d, which) ->
                                fetchAndInstallDriver(root, urls.get(which), names.get(which)))
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
                if (recommended < 0) {
                    show_all.run();
                    return;
                }
                new AlertDialog.Builder(act)
                        .setTitle("Turnip graphics driver")
                        .setMessage("Turnip is an open-source driver for Snapdragon graphics chips. "
                                + "In this emulator it is usually much faster than the built-in one.\n\n"
                                + "Recommended for this device"
                                + (gpu_model != null ? " (" + gpu_model + ")" : "") + ":\n"
                                + labels.get(recommended).replace("\n", " \u2014 ")
                                + "\n\nIf a game shows a black screen with it, come back here and pick Default.")
                        .setPositiveButton("Install", (d, w) -> fetchAndInstallDriver(root,
                                urls.get(recommended), names.get(recommended)))
                        .setNeutralButton("All versions", (d, w) -> show_all.run())
                        .setNegativeButton(android.R.string.cancel, null)
                        .show();
            });
        }).start();
    }

    private static String readFirstLine(String path) {
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(path))) {
            final String line = r.readLine();
            return line == null || line.trim().isEmpty() ? null : line.trim();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Picks one package from "release name\nfile name" labels (newest first):
     * a stable build where there is one, never the experimental "sync"
     * variants, and builds for Adreno 8xx only on an Adreno 8xx.
     * Returns -1 when nothing fits, so the caller can show the whole list.
     */
    static int pickRecommendedTurnip(java.util.List<String> labels, String gpuModel) {
        final boolean gen8 = gpuModel != null
                && gpuModel.toLowerCase(java.util.Locale.US).matches(".*adreno\\D{0,8}8\\d\\d.*");
        int first_ok = -1;
        for (int i = 0; i < labels.size(); i++) {
            final String label = labels.get(i).toLowerCase(java.util.Locale.US);
            if (label.contains("sync")) continue;
            final boolean for_gen8 = label.contains("a8xx") || label.contains("gen8");
            if (for_gen8 != gen8 && for_gen8) continue;
            if (gen8) {
                // The newest build is the one aimed at these chips.
                return i;
            }
            if (label.contains("stable")) return i;
            if (first_ok < 0) first_ok = i;
        }
        return first_ok;
    }

    private void fetchAndInstallDriver(View root, String url, String name) {
        final android.app.Activity act = requireActivity();
        android.widget.Toast.makeText(act, "Downloading " + name + "\u2026",
                android.widget.Toast.LENGTH_LONG).show();
        new Thread(() -> {
            File zip = null;
            String error = null;
            try {
                final File dir = new File(act.getCacheDir(), "drivers");
                dir.mkdirs();
                zip = new File(dir, name);
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(zip)) {
                    out.write(httpGet(url));
                }
            } catch (Exception e) {
                error = "Download failed: " + e.getMessage();
            }
            final File final_zip = zip;
            final String final_error = error;
            act.runOnUiThread(() -> {
                if (final_error != null || final_zip == null) {
                    android.widget.Toast.makeText(act, final_error,
                            android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                Utils.install_custom_driver_from_zip(act, Uri.fromFile(final_zip), path -> {
                    writeGlobalString("Vulkan|vulkan_lib_path", path);
                    if (isAdded() && getView() != null) {
                        setRowSubtitle(root, R.id.row_custom_driver, new File(path).getName());
                    }
                    android.widget.Toast.makeText(act,
                            "Driver installed. It applies the next time a game starts.",
                            android.widget.Toast.LENGTH_LONG).show();
                });
                final_zip.delete();
            });
        }).start();
    }

    private void requestSelectCustomDriverFile() {
        final Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        startActivityForResult(intent, REQUEST_CUSTOM_DRIVER);
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CUSTOM_DRIVER || resultCode != android.app.Activity.RESULT_OK || data == null) return;
        final Uri uri = data.getData();
        if (uri == null) return;
        final String fileName = Utils.getFileNameFromUri(uri);
        if (fileName != null && fileName.endsWith(".zip")) {
            Utils.install_custom_driver_from_zip(requireActivity(), uri, path -> {
                writeGlobalString("Vulkan|vulkan_lib_path", path);
                setRowSubtitle(requireView(), R.id.row_custom_driver, new File(path).getName());
            });
        }
    }

    // ---------------------------------------------------------------------
    // Global (.toml) config access — opened/closed per call, not held open.
    // ---------------------------------------------------------------------

    private String readGlobalString(String key) {
        try {
            final Emulator.Config config = Emulator.Config.open_config_file(
                    Application.get_global_config_file().getAbsolutePath());
            final String val = config.load_config_entry(key);
            config.close_config_file();
            return val;
        } catch (Exception e) {
            return null;
        }
    }

    private void writeGlobalString(String key, String value) {
        try {
            final Emulator.Config config = Emulator.Config.open_config_file(
                    Application.get_global_config_file().getAbsolutePath());
            config.save_config_entry(key, value);
            config.close_config_file();
        } catch (Exception ignored) {
        }
    }

    private boolean readGlobalBool(String key, boolean defaultValue) {
        final String val = readGlobalString(key);
        return val != null ? Boolean.parseBoolean(val) : defaultValue;
    }

    private void writeGlobalBool(String key, boolean value) {
        writeGlobalString(key, Boolean.toString(value));
    }

    /** Small wrapper so a method reference can target a specific SharedPreferences key. */
    private static class SharedPrefsHelper {
        private final android.content.SharedPreferences prefs;
        SharedPrefsHelper(android.content.Context ctx) {
            prefs = PreferenceManager.getDefaultSharedPreferences(ctx);
        }
        boolean getBoolean(String key, boolean def) { return prefs.getBoolean(key, def); }
        void putBoolean_showStatusOverlay(boolean value) {
            prefs.edit().putBoolean("show_status_overlay", value).apply();
        }
    }
}
