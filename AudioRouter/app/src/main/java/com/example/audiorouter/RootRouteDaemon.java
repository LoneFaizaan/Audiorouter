package com.example.audiorouter;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.os.IBinder;
import android.os.Looper;
import android.os.Process;
import android.provider.Settings;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.lsposed.hiddenapibypass.HiddenApiBypass;

/**
 * Root-privileged helper daemon executed via KernelSU/Magisk `su` + `/system/bin/app_process`.
 * Because this process runs as UID 0, AudioService permission checks for MODIFY_AUDIO_ROUTING
 * succeed even when /system/priv-app cannot be mounted (e.g. KernelSU LKM without overlayfs
 * or when KernelSU module umounting is enabled).
 */
public final class RootRouteDaemon {
    private static final String P = "android.media.audiopolicy.";
    private static final int AUDIO_SUCCESS = 0;

    private static Context sysContext;
    private static AudioManager audioManager;
    private static final Object POLICY_LOCK = new Object();
    private static Object activePolicy;

    private RootRouteDaemon() {}

    public static void main(String[] args) {
        exemptHiddenApis();
        try {
            if (Looper.myLooper() == null) {
                Looper.prepareMainLooper();
            }
        } catch (Throwable ignored) {}

        initAudioContext();

        Thread cmdThread = new Thread(RootRouteDaemon::commandLoop, "ar-root-daemon");
        cmdThread.setDaemon(false);
        cmdThread.start();

        try {
            Looper.loop();
        } catch (Throwable t) {
            System.err.println("Looper exited: " + t);
        }
    }

    private static void exemptHiddenApis() {
        try {
            HiddenApiBypass.addHiddenApiExemptions("L");
        } catch (Throwable ignored) {}
    }

    private static void initAudioContext() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Object at = null;
            try {
                at = atClass.getMethod("currentActivityThread").invoke(null);
            } catch (Throwable ignored) {}
            if (at == null) {
                at = atClass.getMethod("systemMain").invoke(null);
            }
            if (at != null) {
                sysContext = (Context) atClass.getMethod("getSystemContext").invoke(at);
            }
            if (sysContext != null) {
                audioManager = sysContext.getSystemService(AudioManager.class);
            }
            linkAudioDeathRecipient();
        } catch (Throwable ignored) {}
    }

    private static void linkAudioDeathRecipient() {
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            IBinder audioBinder = (IBinder) smClass.getMethod("getService", String.class)
                    .invoke(null, "audio");
            if (audioBinder != null) {
                audioBinder.linkToDeath(() -> {
                    synchronized (POLICY_LOCK) {
                        activePolicy = null;
                    }
                    System.exit(0);
                }, 0);
            }
        } catch (Throwable ignored) {}
    }

    private static void commandLoop() {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                String cmd = line.trim();
                if (cmd.isEmpty()) continue;

                String response = handleCommand(cmd);
                System.out.println(response);
                System.out.flush();

                if ("EXIT".equals(cmd)) {
                    break;
                }
            }
        } catch (Throwable t) {
            System.out.println("ERR " + sanitizeOneLine(describeError(t)));
            System.out.flush();
        } finally {
            synchronized (POLICY_LOCK) {
                unregisterCurrentPolicyLocked();
            }
            try {
                Looper main = Looper.getMainLooper();
                if (main != null) {
                    main.quitSafely();
                }
            } catch (Throwable ignored) {}
            System.exit(0);
        }
    }

    private static String handleCommand(String cmd) {
        if ("PING".equals(cmd)) {
            return "OK PONG uid=" + Process.myUid()
                    + " ctx=" + (sysContext != null ? "1" : "0")
                    + " am=" + (audioManager != null ? "1" : "0");
        }
        if ("STOP".equals(cmd) || "EXIT".equals(cmd)) {
            synchronized (POLICY_LOCK) {
                unregisterCurrentPolicyLocked();
            }
            return "OK STOPPED";
        }
        if (cmd.startsWith("MULTIFOCUS ")) {
            boolean enabled = "1".equals(cmd.substring("MULTIFOCUS ".length()).trim());
            return handleMultiFocus(enabled);
        }
        if (cmd.startsWith("APPLY")) {
            return handleApply(cmd);
        }
        return "ERR Unknown command";
    }

    private static String handleApply(String cmd) {
        List<RoutingPlanner.DaemonMixTarget> targets = RoutingPlanner.parseDaemonApplyCommand(cmd);
        if (targets.isEmpty()) {
            synchronized (POLICY_LOCK) {
                unregisterCurrentPolicyLocked();
            }
            return "OK EMPTY";
        }

        synchronized (POLICY_LOCK) {
            unregisterCurrentPolicyLocked();
            try {
                int code = registerWithRateFallbackLocked(targets);
                if (code != AUDIO_SUCCESS) {
                    unregisterCurrentPolicyLocked();
                    return "ERR registerAudioPolicy code=" + code;
                }
                int affinityOk = applyUidAffinitiesLocked(targets);
                return "OK APPLIED mixes=" + targets.size() + " affinity=" + affinityOk;
            } catch (Throwable t) {
                unregisterCurrentPolicyLocked();
                return "ERR " + sanitizeOneLine(describeError(t));
            }
        }
    }

    private static int registerWithRateFallbackLocked(List<RoutingPlanner.DaemonMixTarget> targets)
            throws Exception {
        int code = tryRegisterLocked(targets, 48000);
        if (code == AUDIO_SUCCESS) return AUDIO_SUCCESS;
        unregisterCurrentPolicyLocked();
        return tryRegisterLocked(targets, 44100);
    }

    private static int tryRegisterLocked(List<RoutingPlanner.DaemonMixTarget> targets, int preferredRate)
            throws Exception {
        Class<?> ruleC = Class.forName(P + "AudioMixingRule");
        Class<?> ruleBC = Class.forName(P + "AudioMixingRule$Builder");
        Class<?> mixC = Class.forName(P + "AudioMix");
        Class<?> mixBC = Class.forName(P + "AudioMix$Builder");
        Class<?> polC = Class.forName(P + "AudioPolicy");
        Class<?> polBC = Class.forName(P + "AudioPolicy$Builder");

        int ruleUid = ruleC.getField("RULE_MATCH_UID").getInt(null);
        int flagRender = mixC.getField("ROUTE_FLAG_RENDER").getInt(null);
        Method addMixRule = ruleBC.getMethod("addMixRule", int.class, Object.class);
        Method ruleBuild = ruleBC.getMethod("build");
        Method setFormat = mixBC.getMethod("setFormat", AudioFormat.class);
        Method setRouteFlags = mixBC.getMethod("setRouteFlags", int.class);
        Method setDevice = mixBC.getMethod("setDevice", AudioDeviceInfo.class);
        Method mixBuild = mixBC.getMethod("build");
        Method addMix = polBC.getMethod("addMix", mixC);

        Object pb = polBC.getConstructor(Context.class).newInstance(sysContext);
        AudioDeviceInfo[] allOutputs = listOutputDevices();

        for (RoutingPlanner.DaemonMixTarget target : targets) {
            AudioDeviceInfo liveDev = findDevice(allOutputs, target.deviceType, target.deviceAddress);
            if (liveDev == null) {
                throw new IllegalStateException("Output device disconnected (type="
                        + target.deviceType + ", addr=" + target.deviceAddress + ")");
            }

            Object rb = ruleBC.getConstructor().newInstance();
            for (Integer uid : target.uids) {
                addMixRule.invoke(rb, ruleUid, uid);
            }
            Object rule = ruleBuild.invoke(rb);

            int sampleRate = AudioSystemHelper.pickSampleRate(liveDev, preferredRate);
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build();

            Object mb = mixBC.getConstructor(ruleC).newInstance(rule);
            setFormat.invoke(mb, fmt);
            setRouteFlags.invoke(mb, flagRender);
            setDevice.invoke(mb, liveDev);
            Object mix = mixBuild.invoke(mb);
            addMix.invoke(pb, mix);
        }

        Object candidatePolicy = polBC.getMethod("build").invoke(pb);
        int code = registerAudioPolicyCompat(polC, candidatePolicy);
        if (code == AUDIO_SUCCESS) {
            activePolicy = candidatePolicy;
        }
        return code;
    }

    private static int applyUidAffinitiesLocked(List<RoutingPlanner.DaemonMixTarget> targets) {
        if (activePolicy == null) return 0;
        int ok = 0;
        try {
            Method setAffinity = activePolicy.getClass()
                    .getMethod("setUidDeviceAffinity", int.class, List.class);
            AudioDeviceInfo[] allOutputs = listOutputDevices();
            for (RoutingPlanner.DaemonMixTarget target : targets) {
                AudioDeviceInfo liveDev = findDevice(allOutputs, target.deviceType, target.deviceAddress);
                if (liveDev == null) continue;
                for (Integer uid : target.uids) {
                    try {
                        Object res = setAffinity.invoke(
                                activePolicy, uid.intValue(), Collections.singletonList(liveDev));
                        if (Boolean.TRUE.equals(res)) {
                            ok++;
                        }
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
        return ok;
    }

    private static int registerAudioPolicyCompat(Class<?> polC, Object policy) throws Exception {
        if (audioManager != null) {
            Method reg = AudioManager.class.getMethod("registerAudioPolicy", polC);
            return (Integer) reg.invoke(audioManager, policy);
        }
        Method regStatic = AudioManager.class.getDeclaredMethod("registerAudioPolicyStatic", polC);
        regStatic.setAccessible(true);
        return (Integer) regStatic.invoke(null, policy);
    }

    private static void unregisterCurrentPolicyLocked() {
        Object existing = activePolicy;
        activePolicy = null;
        if (existing == null) return;
        try {
            Class<?> polC = Class.forName(P + "AudioPolicy");
            if (audioManager != null) {
                try {
                    AudioManager.class.getMethod("unregisterAudioPolicy", polC)
                            .invoke(audioManager, existing);
                    return;
                } catch (NoSuchMethodException e) {
                    AudioManager.class.getMethod("unregisterAudioPolicyAsync", polC)
                            .invoke(audioManager, existing);
                    return;
                }
            }
            try {
                Method unregStatic = AudioManager.class.getDeclaredMethod(
                        "unregisterAudioPolicyStatic", polC);
                unregStatic.setAccessible(true);
                unregStatic.invoke(null, existing);
            } catch (NoSuchMethodException e) {
                Object cb = existing.getClass().getMethod("cb").invoke(existing);
                Class<?> smClass = Class.forName("android.os.ServiceManager");
                IBinder binder = (IBinder) smClass.getMethod("getService", String.class)
                        .invoke(null, "audio");
                Class<?> stubClass = Class.forName("android.media.IAudioService$Stub");
                Object audioService = stubClass.getMethod("asInterface", IBinder.class)
                        .invoke(null, binder);
                Class<?> cbIface = Class.forName("android.media.audiopolicy.IAudioPolicyCallback");
                audioService.getClass().getMethod("unregisterAudioPolicyAsync", cbIface)
                        .invoke(audioService, cb);
            }
        } catch (Throwable ignored) {}
    }

    private static AudioDeviceInfo[] listOutputDevices() {
        if (audioManager != null) {
            return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
        }
        try {
            Method getStatic = AudioManager.class.getMethod("getDevicesStatic", int.class);
            AudioDeviceInfo[] res = (AudioDeviceInfo[]) getStatic.invoke(
                    null, AudioManager.GET_DEVICES_OUTPUTS);
            return res != null ? res : new AudioDeviceInfo[0];
        } catch (Throwable t) {
            return new AudioDeviceInfo[0];
        }
    }

    private static AudioDeviceInfo findDevice(AudioDeviceInfo[] all, int type, String address) {
        if (all == null) return null;
        AudioDeviceInfo typeOnlyFallback = null;
        String wantAddr = address != null ? address.trim() : "";
        for (AudioDeviceInfo d : all) {
            if (d == null || !d.isSink()) continue;
            if (d.getType() != type) continue;
            String actualAddr = d.getAddress() != null ? d.getAddress().trim() : "";
            if (wantAddr.equals(actualAddr)) {
                return d;
            }
            if (wantAddr.isEmpty() || typeOnlyFallback == null) {
                typeOnlyFallback = d;
            }
        }
        return typeOnlyFallback;
    }

    private static String handleMultiFocus(boolean enabled) {
        try {
            Class<?> smClass = Class.forName("android.os.ServiceManager");
            IBinder binder = (IBinder) smClass.getMethod("getService", String.class)
                    .invoke(null, "audio");
            if (binder == null) {
                return "ERR Audio service unavailable";
            }
            Class<?> stubClass = Class.forName("android.media.IAudioService$Stub");
            Object audioService = stubClass.getMethod("asInterface", IBinder.class)
                    .invoke(null, binder);
            Method setFocus = audioService.getClass()
                    .getMethod("setMultiAudioFocusEnabled", boolean.class);
            setFocus.invoke(audioService, enabled);
            if (sysContext != null) {
                try {
                    Settings.System.putInt(
                            sysContext.getContentResolver(),
                            "multi_audio_focus_enabled",
                            enabled ? 1 : 0);
                } catch (Throwable ignored) {}
            }
            return "OK MULTIFOCUS=" + (enabled ? "1" : "0");
        } catch (Throwable t) {
            return "ERR " + sanitizeOneLine(describeError(t));
        }
    }

    private static String describeError(Throwable t) {
        if (t == null) return "unknown";
        Throwable cur = t;
        if (cur.getCause() != null) cur = cur.getCause();
        String msg = cur.getMessage();
        return cur.getClass().getSimpleName() + (msg != null && !msg.isEmpty() ? ": " + msg : "");
    }

    private static String sanitizeOneLine(String s) {
        return s == null ? "" : s.replace('\n', ' ').replace('\r', ' ').trim();
    }
}
