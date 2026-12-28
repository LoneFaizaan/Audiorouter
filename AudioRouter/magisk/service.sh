#!/system/bin/sh
MODDIR=${0%/*}

# On KernelSU LKM/Next setups without an overlayfs metamodule, /system/priv-app is not mounted.
# Ensure AudioRouter APK is still installed cleanly after boot completes so KernelSU UID-0 su + LSPosed work immediately.
(
  while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 2
  done
  if ! pm path com.example.audiorouter >/dev/null 2>&1; then
    pm install -r "$MODDIR/system/priv-app/AudioRouter/AudioRouter.apk" >/dev/null 2>&1
  fi
) &
