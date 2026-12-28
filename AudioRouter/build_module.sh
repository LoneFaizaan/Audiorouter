#!/bin/bash
# 1) Build APK: gradle assembleDebug (or assembleRelease)
# 2) Run this script: ./build_module.sh app/build/outputs/apk/debug/app-debug.apk
set -e
rm -rf magisk/system
cp "$1" magisk/AudioRouter.apk
chmod 755 magisk/META-INF/com/google/android/update-binary
chmod 755 magisk/customize.sh magisk/service.sh magisk/uninstall.sh
rm -f AudioRouter-magisk.zip
(cd magisk && zip -r ../AudioRouter-magisk.zip .)
echo "Built AudioRouter-magisk.zip (flash in KernelSU or Magisk, or install APK directly)."
