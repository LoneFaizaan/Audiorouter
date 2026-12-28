package com.example.audiorouter;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Wraps Android AudioManager, AudioDeviceInfo, active playback inspection,
 * and optional Multi-Audio Focus reflection calls.
 */
public final class AudioSystemHelper {
    public static final String PERMISSION_MODIFY_AUDIO_ROUTING = "android.permission.MODIFY_AUDIO_ROUTING";
    private static final int PLAYER_STATE_STARTED = 2;

    private AudioSystemHelper() {}

    public static final class OutputDevice {
        public final AudioDeviceInfo rawDevice;
        public final RoutingPlanner.DeviceTarget target;

        public OutputDevice(AudioDeviceInfo rawDevice, RoutingPlanner.DeviceTarget target) {
            this.rawDevice = rawDevice;
            this.target = target;
        }
    }

    public static final class MultiFocusResult {
        public final boolean success;
        public final boolean enabled;
        public final String message;

        public MultiFocusResult(boolean success, boolean enabled, String message) {
            this.success = success;
            this.enabled = enabled;
            this.message = message;
        }
    }

    public static final class PlaybackProbe {
        public final boolean playing;
        public final boolean matchedTarget;
        public final String actualDeviceLabel;

        public PlaybackProbe(boolean playing, boolean matchedTarget, String actualDeviceLabel) {
            this.playing = playing;
            this.matchedTarget = matchedTarget;
            this.actualDeviceLabel = actualDeviceLabel;
        }
    }

    public static boolean hasRoutingPermission(Context ctx) {
        return ctx.checkSelfPermission(PERMISSION_MODIFY_AUDIO_ROUTING)
                == PackageManager.PERMISSION_GRANTED;
    }

    public static List<OutputDevice> getOutputDevices(AudioManager am) {
        if (am == null) return Collections.emptyList();
        AudioDeviceInfo[] raw = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        List<AudioDeviceInfo> filtered = new ArrayList<>();
        for (AudioDeviceInfo d : raw) {
            if (d == null || !d.isSink()) continue;
            if (!RoutingPlanner.isSupportedOutputType(d.getType())) continue;
            filtered.add(d);
        }
        filtered.sort(Comparator
                .comparingInt((AudioDeviceInfo d) -> RoutingPlanner.deviceSortPriority(d.getType()))
                .thenComparingInt(AudioDeviceInfo::getType)
                .thenComparing(d -> d.getProductName() == null ? "" : d.getProductName().toString()));

        List<String> baseLabels = new ArrayList<>(filtered.size());
        for (AudioDeviceInfo d : filtered) {
            baseLabels.add(RoutingPlanner.formatDeviceLabel(d.getType(), d.getProductName()));
        }
        List<String> finalLabels = RoutingPlanner.disambiguateLabels(baseLabels);

        List<OutputDevice> result = new ArrayList<>(filtered.size());
        for (int i = 0; i < filtered.size(); i++) {
            AudioDeviceInfo d = filtered.get(i);
            String label = finalLabels.get(i);
            String addr = d.getAddress();
            RoutingPlanner.DeviceTarget target = new RoutingPlanner.DeviceTarget(
                    d.getId(), d.getType(), addr != null ? addr : "", label);
            result.add(new OutputDevice(d, target));
        }
        return result;
    }

    public static AudioDeviceInfo findLiveDevice(AudioManager am, int preferredId, int fallbackType, String fallbackAddr) {
        if (am == null) return null;
        AudioDeviceInfo[] all = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        AudioDeviceInfo fallback = null;
        for (AudioDeviceInfo d : all) {
            if (d == null || !d.isSink()) continue;
            if (d.getId() == preferredId) return d;
            if (fallbackType > 0 && d.getType() == fallbackType) {
                String addr = d.getAddress() != null ? d.getAddress().trim() : "";
                String exp = fallbackAddr != null ? fallbackAddr.trim() : "";
                if (exp.isEmpty() || exp.equals(addr)) {
                    fallback = d;
                }
            }
        }
        return fallback;
    }

    public static int pickSampleRate(AudioDeviceInfo device, int preferredRate) {
        if (device == null) return preferredRate;
        int[] rates = device.getSampleRates();
        if (rates == null || rates.length == 0) return preferredRate;
        for (int r : rates) {
            if (r == preferredRate) return preferredRate;
        }
        // Try standard PCM rates before picking the first device-supported rate.
        int[] standards = new int[]{48000, 44100, 96000, 32000};
        for (int std : standards) {
            for (int r : rates) {
                if (r == std) return std;
            }
        }
        return rates[0] > 0 ? rates[0] : preferredRate;
    }

    public static String describePlaybackSummary(
            AudioManager am,
            RoutingPlanner.RouteEntry entry1,
            RoutingPlanner.RouteEntry entry2) {
        if (am == null || entry1 == null) return "";
        StringBuilder sb = new StringBuilder();
        appendProbeLine(sb, am, entry1, "App 1");
        if (entry2 != null) {
            if (sb.length() > 0) sb.append('\n');
            appendProbeLine(sb, am, entry2, "App 2");
        }
        return sb.toString();
    }

    private static void appendProbeLine(StringBuilder sb, AudioManager am, RoutingPlanner.RouteEntry entry, String slot) {
        PlaybackProbe p = probeUidPlayback(am, entry.uid, entry.target);
        sb.append(slot).append(" (").append(entry.appLabel).append("): ");
        if (!p.playing) {
            sb.append("idle (ready -> ").append(entry.target.deviceLabel).append(")");
        } else if (p.actualDeviceLabel == null) {
            sb.append("playing now (assigned -> ").append(entry.target.deviceLabel).append(")");
        } else if (p.matchedTarget) {
            sb.append("playing on ").append(p.actualDeviceLabel).append(" [OK]");
        } else {
            sb.append("playing on ").append(p.actualDeviceLabel)
                    .append(" [Expected ").append(entry.target.deviceLabel)
                    .append(" — pause & resume app]");
        }
    }

    public static PlaybackProbe probeUidPlayback(
            AudioManager am, int uid, RoutingPlanner.DeviceTarget expectedTarget) {
        if (am == null || uid < 0) return new PlaybackProbe(false, false, null);
        List<AudioPlaybackConfiguration> configs;
        try {
            configs = am.getActivePlaybackConfigurations();
        } catch (Throwable t) {
            return new PlaybackProbe(false, false, null);
        }
        if (configs == null || configs.isEmpty()) {
            return new PlaybackProbe(false, false, null);
        }

        Method getClientUid = null;
        Method getPlayerState = null;
        try {
            getClientUid = AudioPlaybackConfiguration.class.getMethod("getClientUid");
        } catch (NoSuchMethodException ignored) {}
        try {
            getPlayerState = AudioPlaybackConfiguration.class.getMethod("getPlayerState");
        } catch (NoSuchMethodException ignored) {}

        if (getClientUid == null) {
            return new PlaybackProbe(false, false, null);
        }

        boolean foundAnyForUid = false;
        AudioDeviceInfo activeDevice = null;
        for (AudioPlaybackConfiguration cfg : configs) {
            if (cfg == null) continue;
            try {
                int cfgUid = (Integer) getClientUid.invoke(cfg);
                if (cfgUid != uid) continue;
                if (getPlayerState != null) {
                    int state = (Integer) getPlayerState.invoke(cfg);
                    if (state != PLAYER_STATE_STARTED) continue;
                }
                foundAnyForUid = true;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    AudioDeviceInfo dev = cfg.getAudioDeviceInfo();
                    if (dev != null) {
                        activeDevice = dev;
                        if (expectedTarget != null && matchesDevice(dev, expectedTarget)) {
                            return new PlaybackProbe(
                                    true,
                                    true,
                                    RoutingPlanner.formatDeviceLabel(dev.getType(), dev.getProductName()));
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (!foundAnyForUid) {
            return new PlaybackProbe(false, false, null);
        }
        if (activeDevice != null) {
            return new PlaybackProbe(
                    true,
                    expectedTarget != null && matchesDevice(activeDevice, expectedTarget),
                    RoutingPlanner.formatDeviceLabel(activeDevice.getType(), activeDevice.getProductName()));
        }
        return new PlaybackProbe(true, false, null);
    }

    private static boolean matchesDevice(AudioDeviceInfo actual, RoutingPlanner.DeviceTarget expected) {
        if (actual == null || expected == null) return false;
        if (actual.getId() == expected.deviceId) return true;
        if (actual.getType() != expected.deviceType) return false;
        String addrA = actual.getAddress() != null ? actual.getAddress().trim() : "";
        String addrE = expected.deviceAddress != null ? expected.deviceAddress.trim() : "";
        return addrE.isEmpty() || addrA.isEmpty() || addrA.equals(addrE);
    }

    public static boolean readMultiAudioFocusSetting(Context ctx) {
        try {
            return Settings.System.getInt(ctx.getContentResolver(), "multi_audio_focus_enabled", 0) == 1;
        } catch (Throwable t) {
            return false;
        }
    }

    public static MultiFocusResult setMultiAudioFocusEnabled(Context ctx, boolean enabled) {
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) smClass.getMethod("getService", String.class).invoke(null, "audio");
            if (binder == null) {
                return new MultiFocusResult(false, readMultiAudioFocusSetting(ctx),
                        "Audio service unavailable for Multi-Audio Focus.");
            }
            Class<?> stubClass = Class.forName("android.media.IAudioService$Stub");
            Object audioService = stubClass.getMethod("asInterface", IBinder.class).invoke(null, binder);
            Method setFocus = audioService.getClass().getMethod("setMultiAudioFocusEnabled", boolean.class);
            setFocus.invoke(audioService, enabled);
            return new MultiFocusResult(
                    true,
                    enabled,
                    enabled ? "Multi-Audio Focus enabled (both apps can keep playing together)."
                            : "Multi-Audio Focus turned off (standard Android focus behavior).");
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return new MultiFocusResult(false, readMultiAudioFocusSetting(ctx),
                    "Multi-Audio Focus could not be changed on this ROM (" + cause.getClass().getSimpleName() + "). Your device's Sound Assistant may control simultaneous playback instead.");
        } catch (NoSuchMethodException e) {
            return new MultiFocusResult(false, readMultiAudioFocusSetting(ctx),
                    "Multi-Audio Focus API is not exposed on this Android version; audio routing still works normally.");
        } catch (Throwable t) {
            return new MultiFocusResult(false, readMultiAudioFocusSetting(ctx),
                    "Multi-Audio Focus unavailable (" + t.getClass().getSimpleName() + ").");
        }
    }

    public static MultiFocusResult setMultiAudioFocusWithRootFallback(Context ctx, boolean enabled) {
        MultiFocusResult direct = setMultiAudioFocusEnabled(ctx, enabled);
        if (direct.success) {
            return direct;
        }
        RootShellHelper.RootStatus root = RootShellHelper.probeRoot();
        if (root.granted) {
            String daemonRes = RootShellHelper.daemonSetMultiFocus(ctx, enabled);
            if (daemonRes.startsWith("OK")) {
                return new MultiFocusResult(
                        true,
                        enabled,
                        enabled ? "Multi-Audio Focus enabled via KernelSU/Root (both apps can play together)."
                                : "Multi-Audio Focus turned off via KernelSU/Root.");
            }
            return new MultiFocusResult(
                    false,
                    readMultiAudioFocusSetting(ctx),
                    "Root Multi-Audio Focus failed (" + daemonRes + "). " + direct.message);
        }
        return direct;
    }
}
