#!/system/bin/sh
# Installer script compatible with Magisk, KernelSU, KernelSU-Next, and APatch.

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm_recursive "$MODPATH/system/priv-app" 0 0 0755 0644
set_perm "$MODPATH/system/priv-app/AudioRouter/AudioRouter.apk" 0 0 0644 "u:object_r:system_file:s0"
set_perm "$MODPATH/system/etc/permissions/privapp-permissions-audiorouter.xml" 0 0 0644 "u:object_r:system_file:s0"
[ -f "$MODPATH/service.sh" ] && set_perm "$MODPATH/service.sh" 0 0 0755

ui_print " "
ui_print "*********************************************"
ui_print "  Audio Router v1.2 (KernelSU + LSPosed)     "
ui_print "*********************************************"
if [ "$KSU" = "true" ] || [ -n "$KSU_VER" ]; then
  ui_print "- Detected KernelSU ($KSU_VER $KSU_VER_CODE)"
  ui_print "- KernelSU Tips:"
  ui_print "  1. Open KernelSU Manager -> Superuser -> Grant root to Audio Router."
  ui_print "  2. If KernelSU has no overlayfs metamodule, Audio Router installs"
  ui_print "     on boot and uses su UID-0 daemon + LSPosed automatically."
else
  ui_print "- Detected Magisk / Superuser"
fi
ui_print "- LSPosed Tips (strongly recommended for dual playback):"
ui_print "  1. Open LSPosed Manager -> Modules -> Enable 'Audio Router'."
ui_print "  2. Select BOTH target apps (and Audio Router) in Scope."
ui_print "  3. Reboot device, then launch Audio Router."
ui_print " "
