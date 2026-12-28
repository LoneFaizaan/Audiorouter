#!/system/bin/sh
MODDIR=${0%/*}
APK="$MODDIR/AudioRouter.apk"

(
  TRIES=0
  while [ "$(getprop sys.boot_completed)" != "1" ]; do
    TRIES=$((TRIES + 1))
    [ "$TRIES" -gt 90 ] && exit 0
    sleep 2
  done

  TRIES=0
  while ! pm path android >/dev/null 2>&1; do
    TRIES=$((TRIES + 1))
    [ "$TRIES" -gt 30 ] && exit 0
    sleep 2
  done

  [ -f "$APK" ] || exit 0
  TARGET_VC=$(grep -m1 '^versionCode=' "$MODDIR/module.prop" 2>/dev/null | cut -d= -f2 | tr -dc '0-9')
  CUR_VC=$(dumpsys package com.example.audiorouter 2>/dev/null | grep -m1 'versionCode=' | sed 's/.*versionCode=\([0-9]*\).*/\1/' | tr -dc '0-9')

  # Only install if missing or installed version is older than the module APK.
  # Never downgrade newer manual APK installs.
  if [ -z "$CUR_VC" ] || { [ -n "$TARGET_VC" ] && [ "$CUR_VC" -lt "$TARGET_VC" ]; }; then
    SZ=$(wc -c < "$APK" 2>/dev/null)
    [ -n "$SZ" ] || exit 0
    OUT=$(pm install -r -S "$SZ" < "$APK" 2>&1)
    case "$OUT" in
      *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
        if ! pm path com.example.audiorouter 2>/dev/null | grep -q '^package:/system/'; then
          pm uninstall com.example.audiorouter >/dev/null 2>&1
          pm install -S "$SZ" < "$APK" >/dev/null 2>&1
        fi
        ;;
    esac
  fi
) &
