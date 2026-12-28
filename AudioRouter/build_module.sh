#!/bin/bash
# 1) Build APK: gradle assembleDebug (or assembleRelease)
# 2) Run this script: ./build_module.sh app/build/outputs/apk/debug/app-debug.apk
set -e
mkdir -p magisk/system/priv-app/AudioRouter
cp "$1" magisk/system/priv-app/AudioRouter/AudioRouter.apk
chmod 755 magisk/META-INF/com/google/android/update-binary
chmod 755 magisk/customize.sh magisk/service.sh
rm -f AudioRouter-magisk.zip
(cd magisk && zip -r ../AudioRouter-magisk.zip .)
echo "Flash AudioRouter-magisk.zip in KernelSU or Magisk > Modules, then reboot."
