# Xenia Grok

An experimental **Xbox 360 emulator for Android**, focused on high-end Snapdragon / Adreno devices (especially AYN Odin 2 and similar).

It runs a Xenia Canary-based core with an ARM64 JIT and a simple, controller-friendly Android UI.

> ⚠️ **Early and experimental.** Some games boot and play, others glitch or crash. This is a hobby project under active improvement — expect rough edges.

**Xenia Grok** is an improved build of the original Xenia-AE project. Changes include better defaults and guidance for Adreno GPUs, clearer documentation, and ongoing work toward higher compatibility.

---

## Minimum requirements

| Requirement | Minimum |
|---|---|
| **Android version** | 9.0 (Pie) or newer (10+ recommended) |
| **CPU** | 64-bit ARM (arm64-v8a). 32-bit devices are **not** supported. |
| **Graphics** | Vulkan 1.1 capable GPU. **Adreno 7xx / 8xx strongly preferred.** |
| **RAM** | 6 GB (8 GB+ recommended) |

**For a playable experience** on an AYN Odin 2 (Snapdragon 8 Gen 2 / Adreno 740) or similar:

- Use a recent custom Turnip / AdrenoTools Vulkan driver when possible (Settings → Custom Driver).
- Many games still need per-game tuning.
- Lower-end devices may boot titles but run slowly.

Tested primarily on AYN Odin 2 (Snapdragon 8 Gen 2 / Adreno 740).

---

## Install

1. Go to the [**Releases**](../../releases) page.
2. Download the latest `.apk` (named with the **Xenia Grok** branding).
3. On your device, open the file and allow installation from unknown sources if prompted.

You supply your own game files — none are included.

---

## How to use

1. Open **Xenia Grok**.
2. On the **Games** tab, tap the **+** button to add a game file (`.iso`, `.xex`, or a game folder), or point it at a folder of games.
3. Tap a game's box art to launch it. Long-press a game for more options (details, per-game settings, box art, create a home-screen shortcut).
4. While in a game, press **Back** for the pause menu (Resume / Settings / Exit).

Settings are split into a simple **Settings** tab for common options and an **Advanced Settings** screen exposing the full emulator configuration.

### Tips for better results on Odin 2 / Adreno

- Prefer custom Turnip drivers over the stock Qualcomm driver for many titles.
- Start with resolution scale at 1× and raise it only after a game is stable.
- Check the CHANGELOG for known-good games and remaining issues (NFS Carbon, Halo 3, etc.).
- Audio issues are often improved by adjusting APU queue size or XMA thread settings in Advanced Settings.

---

## Build from source (for developers)

Requires Android Studio (or the Android SDK + NDK) and a machine set up for Android native builds.

```bash
git clone https://github.com/forgeframehq/Xenia-AE.git
cd Xenia-AE
./gradlew assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`. The first build is slow because it compiles the entire native emulator core.

---

## Credits

Built on the work of others:

- [**Xenia**](https://xenia.jp/) and **Xenia Canary** — the Xbox 360 emulator core.
- [**aX360e**](https://github.com/aenu1/ax360e) by **aenu1** — the original Android port and ARM64 JIT this project grew from.
- Ideas and techniques drawn from later Android ports such as XenDroid / Xendroid+ (per-game settings, Turnip driver handling, performance measurements on Snapdragon devices).

Xenia Grok keeps its own Android front-end and applies fixes on top of the core.

## License

Xenia Grok's own code is released under the [MIT License](LICENSE). The bundled Xenia / Xenia Canary sources retain their original licenses — see the license headers in the relevant source directories.
