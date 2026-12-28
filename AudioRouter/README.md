# Audio Router (Root / Magisk)

Routes **2 apps to 2 different audio output sources at the same time** (for example: **App 1 -> Phone Speaker** and **App 2 -> Bluetooth / USB Headset**), using Android's privileged `AudioPolicy` / `AudioMix` (`ROUTE_FLAG_RENDER` + `RULE_MATCH_UID`) APIs.

## Install
1. Download `AudioRouter-magisk.zip` (and optionally the matching `AudioRouter.apk`).
2. In **Magisk / KernelSU / APatch** -> **Modules** -> **Install from storage**, select `AudioRouter-magisk.zip` and reboot.
   - Flashing the zip installs the app to `/system/priv-app/AudioRouter` with `MODIFY_AUDIO_ROUTING` permission granted automatically.
   - Installing only the standalone APK without flashing the Magisk module first will lack `MODIFY_AUDIO_ROUTING`.

## Use (2 Apps -> 2 Different Outputs)
1. Connect your second audio output (Bluetooth earbuds/speaker or USB/Type-C headset).
2. Open **Audio Router** and tap **Refresh Devices** if you just connected an output.
3. Choose **App 1** and set **Send App 1 audio to** (e.g., `Phone Speaker`).
4. Keep the **App 2** switch ON, choose **App 2**, and set **Send App 2 audio to** a different output (e.g., `Bluetooth — ...`).
5. Optionally enable **Play both apps together** (Multi-Audio Focus) if starting one app pauses the other.
6. Tap **Start Dual Routing**.
   - Check the **Status & Live Playback** card to confirm which output each playing app is using.
   - If an app was already playing before you tapped Start and shows the old device, pause & resume (or restart) that app once.

> **Hardware note:** Phone Speaker, Phone Earpiece, and 3.5mm Wired Headphones usually share one primary DAC on most phones. For simultaneous split playback, pair **Phone Speaker** with **Bluetooth** or **USB / Type-C**.

## Build Locally
```bash
cd AudioRouter
gradle testDebugUnitTest assembleDebug
./build_module.sh app/build/outputs/apk/debug/app-debug.apk
```
