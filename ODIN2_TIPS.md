# Xenia Grok — Odin 2 / Adreno Tips

Quick starting guidance for AYN Odin 2 (Snapdragon 8 Gen 2 / Adreno 740) and similar devices.

## Drivers
- Stock Qualcomm Vulkan works for some titles.
- Custom **Turnip** drivers (via AdrenoTools or similar) often give better performance and fewer glitches on Adreno 7xx.
- Load them in Settings → Custom Driver.

## Resolution & Performance
- Start at **1× resolution scale**. Raise only after a game is stable.
- Texture cache limits have been raised slightly in the default config for 8 GB devices.
- Audio latency: `apu_max_queued_frames` is set to 6. Raise to 8–12 if you hear crackling.

## Known status (from earlier work)
- NFS Carbon: main menu + full race possible; next-level load can stall.
- Halo 3: boots past early crash; deeper gameplay can show model corruption.
- Tessellation: adaptive triangle patches partially implemented.
- Audio cutouts still possible on some titles.

## What helps most
1. Good Turnip driver.
2. Per-game config once a title boots.
3. Logs / heartbeat output when something hangs (already present in places).

This is still experimental. Report what works or fails on your Odin 2 so further fixes can be targeted.
