#!/bin/bash
# 1) Build APK in Android Studio (Build > Build APK) or: ./gradlew assembleRelease
# 2) Run this script, passing the APK path:  ./build_module.sh app/build/outputs/apk/debug/app-debug.apk
set -e
cp "$1" magisk/system/priv-app/AudioRouter/AudioRouter.apk
(cd magisk && zip -r ../AudioRouter-magisk.zip .)
echo "Flash AudioRouter-magisk.zip in Magisk > Modules, then reboot."
