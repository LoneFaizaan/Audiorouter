package com.example.audiorouter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure Java planning, validation, and device-formatting helpers for AudioRouter.
 * Kept free of Android framework dependencies so core routing rules can be unit tested on the JVM.
 */
public final class RoutingPlanner {
    // Matches android.media.AudioDeviceInfo.TYPE_* constants (API 29-34).
    public static final int TYPE_BUILTIN_EARPIECE = 1;
    public static final int TYPE_BUILTIN_SPEAKER = 2;
    public static final int TYPE_WIRED_HEADSET = 3;
    public static final int TYPE_WIRED_HEADPHONES = 4;
    public static final int TYPE_LINE_ANALOG = 5;
    public static final int TYPE_LINE_DIGITAL = 6;
    public static final int TYPE_BLUETOOTH_A2DP = 8;
    public static final int TYPE_HDMI = 9;
    public static final int TYPE_USB_DEVICE = 11;
    public static final int TYPE_USB_ACCESSORY = 12;
    public static final int TYPE_DOCK = 13;
    public static final int TYPE_AUX_LINE = 19;
    public static final int TYPE_USB_HEADSET = 22;
    public static final int TYPE_HEARING_AID = 23;
    public static final int TYPE_BLE_HEADSET = 26;
    public static final int TYPE_BLE_SPEAKER = 27;
    public static final int TYPE_BLE_BROADCAST = 30;

    // AOSP AudioPolicyMix hard limit on criteria per mix.
    public static final int MAX_MIX_CRITERIA = 20;

    private RoutingPlanner() {}

    public static final class DeviceTarget {
        public final int deviceId;
        public final int deviceType;
        public final String deviceAddress;
        public final String deviceLabel;

        public DeviceTarget(int deviceId, int deviceType, String deviceAddress, String deviceLabel) {
            this.deviceId = deviceId;
            this.deviceType = deviceType;
            this.deviceAddress = deviceAddress != null ? deviceAddress : "";
            this.deviceLabel = deviceLabel != null ? deviceLabel : ("Output #" + deviceId);
        }
    }

    public static final class RouteEntry {
        public final String packageName;
        public final String appLabel;
        public final int uid;
        public final DeviceTarget target;

        public RouteEntry(String packageName, String appLabel, int uid, DeviceTarget target) {
            this.packageName = packageName != null ? packageName : "";
            this.appLabel = (appLabel != null && !appLabel.isEmpty()) ? appLabel : this.packageName;
            this.uid = uid;
            this.target = target;
        }
    }

    public static final class DeviceMixGroup {
        public final DeviceTarget target;
        public final List<RouteEntry> entries;

        public DeviceMixGroup(DeviceTarget target, List<RouteEntry> entries) {
            this.target = target;
            this.entries = entries;
        }
    }

    public static final class ValidationResult {
        public final boolean valid;
        public final boolean warning;
        public final String message;

        private ValidationResult(boolean valid, boolean warning, String message) {
            this.valid = valid;
            this.warning = warning;
            this.message = message;
        }

        public static ValidationResult ok() {
            return new ValidationResult(true, false, "");
        }

        public static ValidationResult warn(String message) {
            return new ValidationResult(true, true, message);
        }

        public static ValidationResult error(String message) {
            return new ValidationResult(false, false, message);
        }
    }

    public static boolean isSupportedOutputType(int type) {
        switch (type) {
            case TYPE_BUILTIN_SPEAKER:
            case TYPE_BUILTIN_EARPIECE:
            case TYPE_WIRED_HEADPHONES:
            case TYPE_WIRED_HEADSET:
            case TYPE_BLUETOOTH_A2DP:
            case TYPE_BLE_HEADSET:
            case TYPE_BLE_SPEAKER:
            case TYPE_BLE_BROADCAST:
            case TYPE_USB_HEADSET:
            case TYPE_USB_DEVICE:
            case TYPE_USB_ACCESSORY:
            case TYPE_LINE_ANALOG:
            case TYPE_LINE_DIGITAL:
            case TYPE_AUX_LINE:
            case TYPE_HDMI:
            case TYPE_HEARING_AID:
            case TYPE_DOCK:
                return true;
            default:
                return false;
        }
    }

    public static boolean isPrimaryAnalogType(int type) {
        return type == TYPE_BUILTIN_SPEAKER
                || type == TYPE_BUILTIN_EARPIECE
                || type == TYPE_WIRED_HEADPHONES
                || type == TYPE_WIRED_HEADSET;
    }

    public static int deviceSortPriority(int type) {
        switch (type) {
            case TYPE_BUILTIN_SPEAKER:
                return 1;
            case TYPE_BLUETOOTH_A2DP:
                return 2;
            case TYPE_BLE_HEADSET:
            case TYPE_BLE_SPEAKER:
            case TYPE_BLE_BROADCAST:
                return 3;
            case TYPE_USB_HEADSET:
            case TYPE_USB_DEVICE:
            case TYPE_USB_ACCESSORY:
                return 4;
            case TYPE_WIRED_HEADPHONES:
            case TYPE_WIRED_HEADSET:
                return 5;
            case TYPE_BUILTIN_EARPIECE:
                return 6;
            case TYPE_HDMI:
                return 7;
            case TYPE_LINE_ANALOG:
            case TYPE_LINE_DIGITAL:
            case TYPE_AUX_LINE:
            case TYPE_DOCK:
            case TYPE_HEARING_AID:
                return 8;
            default:
                return 99;
        }
    }

    public static String formatDeviceLabel(int type, CharSequence rawProductName) {
        String name = rawProductName == null ? "" : rawProductName.toString().trim();
        switch (type) {
            case TYPE_BUILTIN_SPEAKER:
                return "Phone Speaker";
            case TYPE_BUILTIN_EARPIECE:
                return "Phone Earpiece";
            case TYPE_WIRED_HEADPHONES:
                return "Wired Headphones (3.5mm)";
            case TYPE_WIRED_HEADSET:
                return "Wired Headset (3.5mm + Mic)";
            case TYPE_BLUETOOTH_A2DP:
                return name.isEmpty() ? "Bluetooth Audio" : "Bluetooth — " + name;
            case TYPE_BLE_HEADSET:
                return name.isEmpty() ? "Bluetooth LE Headset" : "BT LE — " + name;
            case TYPE_BLE_SPEAKER:
                return name.isEmpty() ? "Bluetooth LE Speaker" : "BT LE — " + name;
            case TYPE_BLE_BROADCAST:
                return name.isEmpty() ? "Bluetooth Broadcast" : "BT Broadcast — " + name;
            case TYPE_USB_HEADSET:
                return cleanUsbLabel("USB / Type-C Headset", name);
            case TYPE_USB_DEVICE:
                return cleanUsbLabel("USB Audio / DAC", name);
            case TYPE_USB_ACCESSORY:
                return cleanUsbLabel("USB Accessory Audio", name);
            case TYPE_LINE_ANALOG:
            case TYPE_LINE_DIGITAL:
            case TYPE_AUX_LINE:
                return name.isEmpty() ? "Line Out / AUX" : "Line Out — " + name;
            case TYPE_HDMI:
                return name.isEmpty() ? "HDMI Audio" : "HDMI — " + name;
            case TYPE_HEARING_AID:
                return name.isEmpty() ? "Hearing Aid" : "Hearing Aid — " + name;
            case TYPE_DOCK:
                return name.isEmpty() ? "Dock Audio" : "Dock — " + name;
            default:
                return name.isEmpty() ? ("Audio Output (type " + type + ")") : (name + " (type " + type + ")");
        }
    }

    private static String cleanUsbLabel(String prefix, String name) {
        if (name.isEmpty()) return prefix;
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.equals("usb") || lower.equals("usb audio") || lower.equals("usb-c")) {
            return prefix;
        }
        return prefix + " — " + name;
    }

    public static List<String> disambiguateLabels(List<String> rawLabels) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String s : rawLabels) {
            counts.put(s, counts.getOrDefault(s, 0) + 1);
        }
        Map<String, Integer> seen = new LinkedHashMap<>();
        List<String> out = new ArrayList<>(rawLabels.size());
        for (String s : rawLabels) {
            if (counts.get(s) > 1) {
                int idx = seen.getOrDefault(s, 0) + 1;
                seen.put(s, idx);
                out.add(s + " (#" + idx + ")");
            } else {
                out.add(s);
            }
        }
        return out;
    }

    public static boolean sameDevice(DeviceTarget a, DeviceTarget b) {
        if (a == null || b == null) return false;
        if (a.deviceId == b.deviceId && a.deviceId != -1) return true;
        if (a.deviceType != b.deviceType) return false;
        String addrA = a.deviceAddress == null ? "" : a.deviceAddress.trim();
        String addrB = b.deviceAddress == null ? "" : b.deviceAddress.trim();
        return addrA.equals(addrB);
    }

    public static String mixKey(DeviceTarget t) {
        String addr = t.deviceAddress == null ? "" : t.deviceAddress.trim();
        return t.deviceType + "|" + addr;
    }

    public static ValidationResult validateDualSelection(RouteEntry first, RouteEntry secondOrNull) {
        if (first == null || first.packageName.isEmpty() || first.uid < 0) {
            return ValidationResult.error("Select App 1 first.");
        }
        if (first.target == null || first.target.deviceId < 0) {
            return ValidationResult.error("Select an output source for App 1.");
        }
        if (secondOrNull == null) {
            return ValidationResult.ok();
        }
        if (secondOrNull.packageName.isEmpty() || secondOrNull.uid < 0) {
            return ValidationResult.error("Select App 2 (or turn off Route 2).");
        }
        if (secondOrNull.target == null || secondOrNull.target.deviceId < 0) {
            return ValidationResult.error("Select an output source for App 2.");
        }
        if (first.packageName.equals(secondOrNull.packageName)) {
            return ValidationResult.error("App 1 and App 2 cannot be the same app. Pick two different apps.");
        }
        if (first.uid == secondOrNull.uid) {
            return ValidationResult.error("'" + first.appLabel + "' and '" + secondOrNull.appLabel
                    + "' share Android UID " + first.uid + " and cannot be routed to different outputs.");
        }
        if (sameDevice(first.target, secondOrNull.target)) {
            return ValidationResult.error("App 1 and App 2 have the same output source ("
                    + first.target.deviceLabel + "). Choose two different sources.");
        }
        if (isPrimaryAnalogType(first.target.deviceType)
                && isPrimaryAnalogType(secondOrNull.target.deviceType)) {
            return ValidationResult.warn("Warning: " + first.target.deviceLabel + " and "
                    + secondOrNull.target.deviceLabel + " usually share one phone audio chip and may force both apps to one path. For split playback, pair Phone Speaker with Bluetooth or USB/Type-C.");
        }
        return ValidationResult.ok();
    }

    /**
     * Groups route entries by unique target (deviceType, deviceAddress) and deduplicates UIDs.
     * Prevents AOSP AudioPolicyMix from rejecting duplicate mixes targeting the same device.
     */
    public static List<DeviceMixGroup> groupByDevice(List<RouteEntry> entries) {
        Map<String, DeviceTarget> targets = new LinkedHashMap<>();
        Map<String, List<RouteEntry>> grouped = new LinkedHashMap<>();
        for (RouteEntry entry : entries) {
            if (entry == null || entry.target == null || entry.uid < 0) continue;
            String key = mixKey(entry.target);
            if (!targets.containsKey(key)) {
                targets.put(key, entry.target);
                grouped.put(key, new ArrayList<>());
            }
            List<RouteEntry> list = grouped.get(key);
            boolean duplicateUid = false;
            for (RouteEntry existing : list) {
                if (existing.uid == entry.uid) {
                    duplicateUid = true;
                    break;
                }
            }
            if (!duplicateUid && list.size() < MAX_MIX_CRITERIA) {
                list.add(entry);
            }
        }
        List<DeviceMixGroup> result = new ArrayList<>(targets.size());
        for (Map.Entry<String, List<RouteEntry>> e : grouped.entrySet()) {
            if (!e.getValue().isEmpty()) {
                result.add(new DeviceMixGroup(targets.get(e.getKey()), e.getValue()));
            }
        }
        return result;
    }
}
