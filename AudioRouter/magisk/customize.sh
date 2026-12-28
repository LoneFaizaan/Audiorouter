#!/system/bin/sh
# Installer compatible with KernelSU, KernelSU-Next, APatch, and Magisk.
# Intentionally mounts NO /system/priv-app files so:
#  - Uninstalling the module + Soft Reboot never crashes SystemServer/PackageManager
#  - Future APK & module updates install cleanly in-place with the same signing key

rm -rf "$MODPATH/system"
touch "$MODPATH/skip_mount"

set_perm_recursive "$MODPATH" 0 0 0755 0644
[ -f "$MODPATH/service.sh" ] && set_perm "$MODPATH/service.sh" 0 0 0755
[ -f "$MODPATH/uninstall.sh" ] && set_perm "$MODPATH/uninstall.sh" 0 0 0755

ui_print " "
ui_print "*********************************************"
ui_print "  Audio Router v1.3 (Seamless Upgrade Ready) "
ui_print "*********************************************"

APK="$MODPATH/AudioRouter.apk"
LEGACY_SYS_MOUNT=0
if [ -d /system/priv-app/AudioRouter ] || pm path com.example.audiorouter 2>/dev/null | grep -q '^package:/system/'; then
  LEGACY_SYS_MOUNT=1
fi

if [ "$BOOTMODE" = "true" ] && [ -f "$APK" ]; then
  if [ "$LEGACY_SYS_MOUNT" = "1" ]; then
    ui_print "- Detected legacy /system/priv-app mount from v1.1/v1.2."
    ui_print "- Please do ONE full Reboot (not Soft Reboot) this time"
    ui_print "  so KernelSU/Magisk removes the old /system mount cleanly."
    ui_print "- After reboot, v1.3 installs automatically into /data/app."
    ui_print "- From v1.3 onward, APK updates & Soft Reboots work cleanly!"
  else
    SZ=$(wc -c < "$APK" 2>/dev/null)
    if [ -n "$SZ" ]; then
      ui_print "- Installing / updating Audio Router APK..."
      OUT=$(pm install -r -d -S "$SZ" < "$APK" 2>&1)
      case "$OUT" in
        *Success*)
          ui_print "- Audio Router APK updated in-place (settings preserved)."
          ;;
        *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
          ui_print "- Upgrading from legacy ephemeral-key build..."
          pm uninstall com.example.audiorouter >/dev/null 2>&1
          OUT2=$(pm install -S "$SZ" < "$APK" 2>&1)
          ui_print "- Install result: $OUT2"
          ;;
        *)
          ui_print "- Flash install note: $OUT"
          ui_print "- Boot script (service.sh) will finish installing after reboot."
          ;;
      esac
    fi
  fi
else
  ui_print "- Recovery/offline flash: APK will install automatically on first boot."
fi

ui_print " "
ui_print "- Setup checklist:"
ui_print "  1. Grant Root to Audio Router in KernelSU / Magisk Manager."
ui_print "  2. Enable Audio Router in LSPosed -> tick BOTH routed apps in Scope."
ui_print "  3. Direct future APK updates can install straight over v1.3."
ui_print " "
