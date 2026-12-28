package com.example.audiorouter.xposed;

import android.app.AndroidAppHelper;
import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.os.Build;
import com.example.audiorouter.RoutingPlanner;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

/**
 * LSPosed / Xposed audio hook loaded inside user-selected target apps:
 * 1) Disables hardware compressed offload (`AudioManager.isOffloadedPlaybackSupported`,
 *    `AudioManager.getPlaybackOffloadSupport`, `AudioTrack.Builder.setOffloadedPlayback`) so
 *    streaming players decode to mixable PCM rather than escaping to hardware offload DSP.
 * 2) Pins `AudioTrack` and `MediaPlayer` instances to the configured output `AudioDeviceInfo`
 *    and prevents apps from resetting `setPreferredDevice` back to default/null.
 */
public final class XposedAudioHook implements IXposedHookLoadPackage {
    private static final String OWN_PKG = "com.example.audiorouter";
    private static final String PREFS_NAME = "audiorouter_xposed";
    private static final String KEY_CONFIG = "rules_v1";
    private static final String FALLBACK_CONF_PATH = "/data/local/tmp/audiorouter_xposed.conf";
    private static final long CACHE_TTL_MS = 1200L;

    private static final ThreadLocal<Boolean> REENTRANT_GUARD = new ThreadLocal<>();

    private static volatile XSharedPreferences sharedPrefs;
    private static volatile long lastConfigReadMs = 0L;
    private static volatile RoutingPlanner.XposedConfig cachedConfig =
            new RoutingPlanner.XposedConfig(false, RoutingPlanner.EngineMode.HYBRID, 0L, null);
    private static volatile String lastLoggedRuleSummary = "";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) return;
        final String pkg = lpparam.packageName;

        if (OWN_PKG.equals(pkg)) {
            hookSelfStatus(lpparam.classLoader);
            return;
        }
        if ("android".equals(pkg)) {
            return;
        }

        installAudioHooks(pkg);
    }

    private void hookSelfStatus(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    "com.example.audiorouter.xposed.XposedStatus",
                    cl,
                    "isSelfHooked",
                    XC_MethodReplacement.returnConstant(Boolean.TRUE));
        } catch (Throwable t) {
            XposedBridge.log("AudioRouterHook: self hook failed: " + t);
        }
    }

    private void installAudioHooks(final String pkg) {
        // 1. Bypass hardware compressed offload (API 29+ boolean, API 31+ int, Builder flag)
        try {
            XposedHelpers.findAndHookMethod(
                    AudioManager.class,
                    "isOffloadedPlaybackSupported",
                    AudioFormat.class,
                    AudioAttributes.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                            if (rule != null && rule.disableOffload) {
                                param.setResult(Boolean.FALSE);
                            }
                        }
                    });
        } catch (Throwable ignored) {}

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                XposedHelpers.findAndHookMethod(
                        AudioManager.class,
                        "getPlaybackOffloadSupport",
                        AudioFormat.class,
                        AudioAttributes.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                                if (rule != null && rule.disableOffload) {
                                    param.setResult(0); // PLAYBACK_OFFLOAD_NOT_SUPPORTED
                                }
                            }
                        });
            } catch (Throwable ignored) {}
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                XposedHelpers.findAndHookMethod(
                        AudioTrack.Builder.class,
                        "setOffloadedPlayback",
                        boolean.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                                if (rule != null && rule.disableOffload) {
                                    param.args[0] = Boolean.FALSE;
                                }
                            }
                        });
            } catch (Throwable ignored) {}
        }

        // 2. Pin AudioTrack on creation, play(), and prevent app setPreferredDevice overrides
        try {
            XposedBridge.hookAllConstructors(AudioTrack.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof AudioTrack)) return;
                    RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                    if (rule != null) {
                        pinAudioTrack((AudioTrack) param.thisObject, rule, pkg);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("AudioRouterHook: AudioTrack ctor hook error: " + t);
        }

        try {
            XposedBridge.hookAllMethods(AudioTrack.class, "play", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof AudioTrack)) return;
                    RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                    if (rule != null) {
                        pinAudioTrack((AudioTrack) param.thisObject, rule, pkg);
                    }
                }
            });
        } catch (Throwable t) {
            XposedBridge.log("AudioRouterHook: AudioTrack.play hook error: " + t);
        }

        try {
            XposedBridge.hookAllMethods(AudioTrack.class, "setPreferredDevice", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(REENTRANT_GUARD.get())) return;
                    RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                    if (rule == null || param.args == null || param.args.length == 0) return;
                    AudioDeviceInfo target = findTargetDevice(rule);
                    if (target != null) {
                        param.args[0] = target;
                    }
                }
            });
        } catch (Throwable ignored) {}

        // 3. Pin MediaPlayer on creation, prepare/prepareAsync/start, and setPreferredDevice
        try {
            XposedBridge.hookAllConstructors(MediaPlayer.class, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (!(param.thisObject instanceof MediaPlayer)) return;
                    RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                    if (rule != null) {
                        pinMediaPlayer((MediaPlayer) param.thisObject, rule, pkg);
                    }
                }
            });
        } catch (Throwable ignored) {}

        XC_MethodHook mediaPlayerStartHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!(param.thisObject instanceof MediaPlayer)) return;
                RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                if (rule != null) {
                    pinMediaPlayer((MediaPlayer) param.thisObject, rule, pkg);
                }
            }
        };
        try {
            XposedBridge.hookAllMethods(MediaPlayer.class, "prepare", mediaPlayerStartHook);
            XposedBridge.hookAllMethods(MediaPlayer.class, "prepareAsync", mediaPlayerStartHook);
            XposedBridge.hookAllMethods(MediaPlayer.class, "start", mediaPlayerStartHook);
        } catch (Throwable ignored) {}

        try {
            XposedBridge.hookAllMethods(MediaPlayer.class, "setPreferredDevice", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (Boolean.TRUE.equals(REENTRANT_GUARD.get())) return;
                    RoutingPlanner.XposedRouteRule rule = getActiveRule(pkg);
                    if (rule == null || param.args == null || param.args.length == 0) return;
                    AudioDeviceInfo target = findTargetDevice(rule);
                    if (target != null) {
                        param.args[0] = target;
                    }
                }
            });
        } catch (Throwable ignored) {}
    }

    private static RoutingPlanner.XposedRouteRule getActiveRule(String pkg) {
        long now = System.currentTimeMillis();
        RoutingPlanner.XposedConfig cfg = cachedConfig;
        if (now - lastConfigReadMs >= CACHE_TTL_MS) {
            cfg = reloadConfig();
            cachedConfig = cfg;
            lastConfigReadMs = now;
        }
        return cfg.findRule(pkg);
    }

    private static RoutingPlanner.XposedConfig reloadConfig() {
        String raw = "";
        try {
            XSharedPreferences sp = sharedPrefs;
            if (sp == null) {
                sp = new XSharedPreferences(OWN_PKG, PREFS_NAME);
                sp.makeWorldReadable();
                sharedPrefs = sp;
            }
            sp.reload();
            String v = sp.getString(KEY_CONFIG, "");
            if (v != null && !v.isEmpty()) {
                raw = v;
            }
        } catch (Throwable ignored) {}

        if (raw.isEmpty()) {
            raw = readFallbackFile();
        }
        return RoutingPlanner.parseXposedConfig(raw);
    }

    private static String readFallbackFile() {
        File f = new File(FALLBACK_CONF_PATH);
        if (!f.exists() || !f.canRead() || f.length() > 32768) {
            return "";
        }
        try (FileInputStream fis = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int read = 0;
            while (read < buf.length) {
                int n = fis.read(buf, read, buf.length - read);
                if (n <= 0) break;
                read += n;
            }
            return new String(buf, 0, read, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    private static void pinAudioTrack(AudioTrack track, RoutingPlanner.XposedRouteRule rule, String pkg) {
        AudioDeviceInfo target = findTargetDevice(rule);
        if (target == null) return;
        Boolean prev = REENTRANT_GUARD.get();
        REENTRANT_GUARD.set(Boolean.TRUE);
        try {
            boolean ok = track.setPreferredDevice(target);
            logRuleOnce(pkg, rule, target, ok);
        } catch (Throwable t) {
            XposedBridge.log("AudioRouterHook: AudioTrack.setPreferredDevice failed for " + pkg + ": " + t);
        } finally {
            REENTRANT_GUARD.set(prev);
        }
    }

    private static void pinMediaPlayer(MediaPlayer player, RoutingPlanner.XposedRouteRule rule, String pkg) {
        AudioDeviceInfo target = findTargetDevice(rule);
        if (target == null) return;
        Boolean prev = REENTRANT_GUARD.get();
        REENTRANT_GUARD.set(Boolean.TRUE);
        try {
            boolean ok = player.setPreferredDevice(target);
            logRuleOnce(pkg, rule, target, ok);
        } catch (Throwable t) {
            XposedBridge.log("AudioRouterHook: MediaPlayer.setPreferredDevice failed for " + pkg + ": " + t);
        } finally {
            REENTRANT_GUARD.set(prev);
        }
    }

    private static AudioDeviceInfo findTargetDevice(RoutingPlanner.XposedRouteRule rule) {
        AudioDeviceInfo[] outputs = getOutputDevices();
        if (outputs == null) return null;
        AudioDeviceInfo typeFallback = null;
        String wantAddr = rule.deviceAddress != null ? rule.deviceAddress.trim() : "";
        for (AudioDeviceInfo d : outputs) {
            if (d == null || !d.isSink()) continue;
            if (rule.deviceId > 0 && d.getId() == rule.deviceId) {
                return d;
            }
            if (d.getType() == rule.deviceType) {
                String actualAddr = d.getAddress() != null ? d.getAddress().trim() : "";
                if (!wantAddr.isEmpty() && wantAddr.equals(actualAddr)) {
                    return d;
                }
                if (wantAddr.isEmpty() || typeFallback == null) {
                    typeFallback = d;
                }
            }
        }
        return typeFallback;
    }

    private static AudioDeviceInfo[] getOutputDevices() {
        try {
            Context ctx = AndroidAppHelper.currentApplication();
            if (ctx != null) {
                AudioManager am = ctx.getSystemService(AudioManager.class);
                if (am != null) {
                    return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS);
                }
            }
        } catch (Throwable ignored) {}
        try {
            Method m = AudioManager.class.getMethod("getDevicesStatic", int.class);
            return (AudioDeviceInfo[]) m.invoke(null, AudioManager.GET_DEVICES_OUTPUTS);
        } catch (Throwable ignored) {}
        return null;
    }

    private static void logRuleOnce(
            String pkg,
            RoutingPlanner.XposedRouteRule rule,
            AudioDeviceInfo dev,
            boolean ok) {
        String key = pkg + "->" + dev.getId() + ":" + dev.getType() + ":" + ok;
        if (!key.equals(lastLoggedRuleSummary)) {
            lastLoggedRuleSummary = key;
            XposedBridge.log("AudioRouterHook: pinned " + pkg
                    + " -> deviceId=" + dev.getId()
                    + " type=" + dev.getType()
                    + " addr=" + rule.deviceAddress
                    + " offloadDisabled=" + rule.disableOffload
                    + " ok=" + ok);
        }
    }
}
