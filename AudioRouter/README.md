# Audio Router (KernelSU + Magisk + LSPosed)

Routes **2 apps to 2 different audio output sources at the same time** (for example: **App 1 -> Phone Speaker** and **App 2 -> Bluetooth / USB Headset**), combining:
1. **KernelSU / Magisk `su` UID-0 Daemon (`RootRouteDaemon`)**: registers Android `AudioPolicy` / `AudioMix` (`ROUTE_FLAG_RENDER` + `RULE_MATCH_UID` + `setUidDeviceAffinity`) and toggles Multi-Audio Focus directly as UID 0 — **no `/system/priv-app` mount required**.
2. **Built-in LSPosed Module (`XposedAudioHook`)**: hooks `AudioTrack` & `MediaPlayer` (`setPreferredDevice`) and disables hardware compressed DSP offload (`isOffloadedPlaybackSupported` / `getPlaybackOffloadSupport` / `setOffloadedPlayback`) inside scoped apps so streaming players like Spotify & YouTube cannot bypass dual-output mixes onto a single output.

## Install & Upgrade (v1.3+)
- **Zero `/system` overlay**: Starting in `v1.3`, the module no longer mounts `/system/priv-app`, so **uninstalling the module + Soft Reboot works cleanly**, and **future APK updates install right over the existing app** using the same permanent signing key.
- **Migrating once from legacy `v1.1` / `v1.2`**:
  - **Option A (Module zip):** Flash `AudioRouter-v1.3-magisk.zip` directly in KernelSU / Magisk and do **one full Reboot** (not Soft Reboot) so the kernel drops the legacy v1.2 `/system/priv-app` mount; `service.sh` auto-upgrades you to `v1.3` on boot.
  - **Option B (APK only):** If replacing `v1.1` / `v1.2` manually with the APK, remove the old module + reboot once and uninstall the legacy ephemeral-key APK. From `v1.3` onward, any `v1.x.apk` or `.zip` installs straight over the old version without uninstalling anything.

## Setup (KernelSU + LSPosed)
1. Flash `AudioRouter-v1.3-magisk.zip` in **KernelSU / KernelSU-Next / APatch / Magisk** -> **Modules** (or install `AudioRouter-v1.3.apk` directly).
2. Open **KernelSU / Magisk Manager** -> **Superuser** -> **Grant root access** to **Audio Router**.
3. Open **LSPosed Manager** -> **Modules** -> Enable **Audio Router** -> tick **BOTH target apps** you want to route separately in **Scope** (and optionally Audio Router itself), then reboot.

## Use (2 Apps -> 2 Different Outputs)
1. Connect your second audio output (Bluetooth earbuds/speaker or USB/Type-C headset).
2. Open **Audio Router** — check that **Root: OK (su)** and **LSPosed: Active** show green at the top.
3. Choose **App 1** + output (e.g., `Phone Speaker`) and **App 2** + a different output (e.g., `Bluetooth — ...`).
4. Pick a **Routing Engine**:
   - **Hybrid (Root AudioPolicy + LSPosed)** *(default)* — recommended for most apps & ROMs.
   - **LSPosed Hook Only (Track Pin + No Offload)** — try this if your phone's OEM Audio HAL merges `AudioMix` streams onto one device.
   - **Root AudioPolicy Only** — pure UID `AudioMix` without Xposed hooks (useful for browsers/native AAudio games).
5. Enable **Play both apps together** (Multi-Audio Focus) if starting one app pauses the other, then tap **Start Dual Routing**.
6. If an app was already playing before routing started, pause & press Play once so its player picks up the pinned output.

> **Hardware note:** Phone Speaker, Phone Earpiece, and 3.5mm Wired Headphones share one analog DAC on most phones. For simultaneous split playback, pair **Phone Speaker** with **Bluetooth** or **USB / Type-C**.

## Build Locally
```bash
cd AudioRouter
gradle testDebugUnitTest assembleDebug lintDebug
./build_module.sh app/build/outputs/apk/debug/app-debug.apk
```
