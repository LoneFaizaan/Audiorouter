package com.example.audiorouter;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.os.IBinder;
import com.example.audiorouter.xposed.XposedPrefsStore;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class RouteService extends Service {
    public static final String ACTION_START = "com.example.audiorouter.action.START";
    public static final String ACTION_STOP = "com.example.audiorouter.action.STOP";
    public static final String ACTION_STATUS = "com.example.audiorouter.action.STATUS";

    public static final String EXTRA_PKG_1 = "pkg1";
    public static final String EXTRA_DEV_1 = "dev1";
    public static final String EXTRA_DEV_TYPE_1 = "devType1";
    public static final String EXTRA_DEV_ADDR_1 = "devAddr1";
    public static final String EXTRA_APP_LABEL_1 = "appLabel1";
    public static final String EXTRA_DEV_LABEL_1 = "devLabel1";

    public static final String EXTRA_PKG_2 = "pkg2";
    public static final String EXTRA_DEV_2 = "dev2";
    public static final String EXTRA_DEV_TYPE_2 = "devType2";
    public static final String EXTRA_DEV_ADDR_2 = "devAddr2";
    public static final String EXTRA_APP_LABEL_2 = "appLabel2";
    public static final String EXTRA_DEV_LABEL_2 = "devLabel2";

    public static final String EXTRA_ENGINE_MODE = "engineMode";
    public static final String EXTRA_DISABLE_OFFLOAD = "disableOffload";

    public static final String EXTRA_ACTIVE = "active";
    public static final String EXTRA_ERROR = "error";
    public static final String EXTRA_MESSAGE = "message";

    private static final String P = "android.media.audiopolicy.";
    private static final String CHANNEL_ID = "route";
    private static final int NOTIF_ID = 1;
    private static final int ERR_NOTIF_ID = 2;
    private static final int AUDIO_SUCCESS = 0;

    private static volatile boolean active = false;
    private static volatile boolean lastError = false;
    private static volatile String lastStatus = "Idle — choose 2 apps and 2 outputs below.";
    private static volatile String lastXposedSerialized = "";
    private static volatile RoutingPlanner.EngineMode activeEngineMode = RoutingPlanner.EngineMode.HYBRID;
    private static volatile RoutingPlanner.RouteEntry activeEntry1 = null;
    private static volatile RoutingPlanner.RouteEntry activeEntry2 = null;

    private final ExecutorService serviceExecutor = Executors.newSingleThreadExecutor();
    private final AtomicInteger opSeq = new AtomicInteger(0);
    private AudioManager am;
    private Object policy;

    public static boolean isRoutingActive() {
        return active;
    }

    public static boolean hasLastError() {
        return lastError;
    }

    public static String getLastStatus() {
        return lastStatus;
    }

    public static String getLastXposedSerialized() {
        return lastXposedSerialized;
    }

    public static RoutingPlanner.EngineMode getActiveEngineMode() {
        return activeEngineMode;
    }

    public static RoutingPlanner.RouteEntry getActiveEntry1() {
        return activeEntry1;
    }

    public static RoutingPlanner.RouteEntry getActiveEntry2() {
        return activeEntry2;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        ensureNotificationChannel();
        startForeground(
                NOTIF_ID,
                buildNotification("Applying audio routes...", null, false),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);

        am = getSystemService(AudioManager.class);
        final int seq = opSeq.incrementAndGet();

        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            final String msg = intent == null ? "Routing stopped (no configuration)." : "Stopped.";
            serviceExecutor.execute(() -> stopAndClear(msg, false, startId));
            return START_NOT_STICKY;
        }

        final Intent intentCopy = new Intent(intent);
        serviceExecutor.execute(() -> {
            if (opSeq.get() != seq) {
                return;
            }
            try {
                applyRoutesFromIntent(intentCopy, seq, startId);
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause() != null ? e.getCause() : e;
                handleException(cause, startId);
            } catch (Throwable t) {
                handleException(t, startId);
            }
        });
        return START_NOT_STICKY;
    }

    private void applyRoutesFromIntent(Intent intent, int seq, int startId) throws Exception {
        if (am == null) {
            failAndStop("AudioManager service unavailable.", startId);
            return;
        }

        unregisterCurrentPolicy();
        RootShellHelper.daemonStop();

        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(ERR_NOTIF_ID);

        String pkg1 = intent.getStringExtra(EXTRA_PKG_1);
        int dev1 = intent.getIntExtra(EXTRA_DEV_1, -1);
        if (pkg1 == null || pkg1.isEmpty()) {
            pkg1 = intent.getStringExtra("pkg");
            if (dev1 == -1) dev1 = intent.getIntExtra("dev", -1);
        }
        int devType1 = intent.getIntExtra(EXTRA_DEV_TYPE_1, -1);
        String devAddr1 = intent.getStringExtra(EXTRA_DEV_ADDR_1);
        String appLabel1 = intent.getStringExtra(EXTRA_APP_LABEL_1);
        String devLabel1 = intent.getStringExtra(EXTRA_DEV_LABEL_1);

        String pkg2 = intent.getStringExtra(EXTRA_PKG_2);
        int dev2 = intent.getIntExtra(EXTRA_DEV_2, -1);
        int devType2 = intent.getIntExtra(EXTRA_DEV_TYPE_2, -1);
        String devAddr2 = intent.getStringExtra(EXTRA_DEV_ADDR_2);
        String appLabel2 = intent.getStringExtra(EXTRA_APP_LABEL_2);
        String devLabel2 = intent.getStringExtra(EXTRA_DEV_LABEL_2);

        RoutingPlanner.EngineMode engineMode = RoutingPlanner.EngineMode.fromId(
                intent.getStringExtra(EXTRA_ENGINE_MODE));
        boolean disableOffload = intent.getBooleanExtra(EXTRA_DISABLE_OFFLOAD, true);

        if (pkg1 == null || pkg1.isEmpty() || dev1 < 0) {
            failAndStop("Select App 1 and its output source.", startId);
            return;
        }

        RoutingPlanner.RouteEntry entry1 = buildRouteEntry(
                pkg1, appLabel1, dev1, devType1, devAddr1, devLabel1);
        if (entry1 == null) {
            failAndStop("Output source for App 1 is no longer connected. Tap Refresh Devices.", startId);
            return;
        }

        RoutingPlanner.RouteEntry entry2 = null;
        if (pkg2 != null && !pkg2.isEmpty() && dev2 >= 0) {
            entry2 = buildRouteEntry(pkg2, appLabel2, dev2, devType2, devAddr2, devLabel2);
            if (entry2 == null) {
                failAndStop("Output source for App 2 is no longer connected. Tap Refresh Devices.", startId);
                return;
            }
        }

        RoutingPlanner.ValidationResult validation = RoutingPlanner.validateDualSelection(entry1, entry2);
        if (!validation.valid) {
            failAndStop(validation.message, startId);
            return;
        }

        if (opSeq.get() != seq) {
            return;
        }

        List<RoutingPlanner.RouteEntry> entries = new ArrayList<>(2);
        entries.add(entry1);
        if (entry2 != null) entries.add(entry2);

        boolean rootGranted = RootShellHelper.probeRoot().granted;
        boolean hasPrivPerm = AudioSystemHelper.hasRoutingPermission(this);
        boolean lspActive = XposedPrefsStore.isLspActive(this);

        // Always update / clear Xposed rules according to the active engine mode.
        long now = System.currentTimeMillis();
        String inactiveConfig = RoutingPlanner.serializeXposedConfig(
                false, engineMode, entries, disableOffload, false, now);
        String activeXposedConfig = RoutingPlanner.serializeXposedConfig(
                true, engineMode, entries, disableOffload, false, now);

        boolean policyOk = false;
        String policyBackend = "";
        String policyErrorDetail = "";

        if (engineMode.usesAudioPolicy) {
            if (rootGranted) {
                String daemonRes = RootShellHelper.daemonApply(this, entries);
                if (daemonRes.startsWith("OK")) {
                    policyOk = true;
                    policyBackend = "KernelSU/Root AudioPolicy";
                } else {
                    policyErrorDetail = daemonRes;
                }
            }
            if (!policyOk && hasPrivPerm) {
                List<RoutingPlanner.DeviceMixGroup> groups = RoutingPlanner.groupByDevice(entries);
                int result = registerPolicyWithRateFallback(groups);
                if (result == AUDIO_SUCCESS) {
                    policyOk = true;
                    policyBackend = "Priv-App AudioPolicy";
                } else {
                    unregisterCurrentPolicy();
                    policyErrorDetail = "registerAudioPolicy code=" + result;
                }
            }
        }

        boolean lspPublished = false;
        if (engineMode.usesLspHooks) {
            lspPublished = XposedPrefsStore.publishRules(this, activeXposedConfig, rootGranted);
            lastXposedSerialized = activeXposedConfig;
        } else {
            XposedPrefsStore.publishRules(this, inactiveConfig, rootGranted);
            lastXposedSerialized = inactiveConfig;
        }

        if (opSeq.get() != seq) {
            unregisterCurrentPolicy();
            RootShellHelper.daemonStop();
            XposedPrefsStore.publishRules(this, inactiveConfig, rootGranted);
            return;
        }

        // Validate outcome per chosen EngineMode
        if (engineMode == RoutingPlanner.EngineMode.ROOT_POLICY_ONLY && !policyOk) {
            String msg = !rootGranted && !hasPrivPerm
                    ? "Root (KernelSU su) and priv-app MODIFY_AUDIO_ROUTING are both unavailable. "
                            + "Open KernelSU Manager -> Superuser -> Grant root to Audio Router (or switch engine to LSPosed Hook Only)."
                    : "AudioPolicy registration failed (" + policyErrorDetail + "). "
                            + "Switch engine to LSPosed Hook Only or reconnect outputs and retry.";
            failAndStop(msg, startId);
            return;
        }

        if (engineMode == RoutingPlanner.EngineMode.HYBRID && !policyOk) {
            if (!lspActive && !lspPublished) {
                String msg = !rootGranted && !hasPrivPerm
                        ? "Root (KernelSU su) is not granted and LSPosed module is inactive.\n"
                                + "1) Open KernelSU -> Superuser -> Grant Audio Router.\n"
                                + "2) Open LSPosed -> Modules -> Enable Audio Router and select both target apps."
                        : "Could not register AudioPolicy (" + policyErrorDetail + ") and LSPosed is inactive.";
                failAndStop(msg, startId);
                return;
            }
        }

        if (engineMode == RoutingPlanner.EngineMode.LSP_ONLY && !lspActive && !lspPublished) {
            failAndStop("LSPosed XSharedPreferences is unavailable and Root is not granted. "
                    + "Enable Audio Router in LSPosed Manager and select both target apps in scope.", startId);
            return;
        }

        activeEntry1 = entry1;
        activeEntry2 = entry2;
        activeEngineMode = engineMode;
        active = true;
        lastError = false;

        String summary = formatRouteSummary(entry1, entry2);
        StringBuilder statusBuilder = new StringBuilder();
        statusBuilder.append("Routing active (").append(formatActiveLayerNote(
                engineMode, policyOk, policyBackend, lspActive, policyErrorDetail)).append("):\n");
        statusBuilder.append(summary);
        if (engineMode.usesLspHooks && !lspActive) {
            statusBuilder.append("\nNote: Enable Audio Router in LSPosed Manager and check BOTH target apps in Scope so compressed offload bypass & track pinning activate.");
        } else if (engineMode.usesLspHooks) {
            statusBuilder.append("\nTip: Ensure BOTH routed apps are ticked inside LSPosed -> Audio Router -> Scope. If an app was already playing, pause & tap Play once.");
        }
        if (validation.warning && !validation.message.isEmpty()) {
            statusBuilder.append('\n').append(validation.message);
        }

        lastStatus = statusBuilder.toString();

        String shortTitle = entry2 != null
                ? ("2 apps routed separately")
                : (entry1.appLabel + " -> " + entry1.target.deviceLabel);
        if (nm != null) {
            nm.notify(NOTIF_ID, buildNotification(shortTitle, summary, true));
        }
        broadcastStatus();
    }

    private String formatActiveLayerNote(
            RoutingPlanner.EngineMode mode,
            boolean policyOk,
            String policyBackend,
            boolean lspActive,
            String policyErr) {
        if (mode == RoutingPlanner.EngineMode.LSP_ONLY) {
            return lspActive ? "LSPosed Track Pin + Offload Bypass" : "LSPosed Config Synced";
        }
        if (mode == RoutingPlanner.EngineMode.ROOT_POLICY_ONLY) {
            return policyBackend;
        }
        if (policyOk && lspActive) {
            return policyBackend + " + LSPosed Pin";
        }
        if (policyOk) {
            return policyBackend + " (LSPosed unchecked)";
        }
        return "LSPosed Pin fallback" + (policyErr.isEmpty() ? "" : " — Root/PrivApp inactive");
    }

    private RoutingPlanner.RouteEntry buildRouteEntry(
            String pkg,
            String appLabel,
            int devId,
            int devType,
            String devAddr,
            String devLabel) throws PackageManager.NameNotFoundException {
        PackageManager pm = getPackageManager();
        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
        String resolvedAppLabel = (appLabel != null && !appLabel.isEmpty())
                ? appLabel
                : pm.getApplicationLabel(ai).toString();
        AudioDeviceInfo liveDev = AudioSystemHelper.findLiveDevice(am, devId, devType, devAddr);
        if (liveDev == null) return null;

        String resolvedDevLabel = (devLabel != null && !devLabel.isEmpty())
                ? devLabel
                : RoutingPlanner.formatDeviceLabel(liveDev.getType(), liveDev.getProductName());
        String addr = liveDev.getAddress() != null ? liveDev.getAddress() : "";
        RoutingPlanner.DeviceTarget target = new RoutingPlanner.DeviceTarget(
                liveDev.getId(), liveDev.getType(), addr, resolvedDevLabel);
        return new RoutingPlanner.RouteEntry(pkg, resolvedAppLabel, ai.uid, target);
    }

    private int registerPolicyWithRateFallback(List<RoutingPlanner.DeviceMixGroup> groups) throws Exception {
        int result = tryRegisterPolicy(groups, 48000);
        if (result == AUDIO_SUCCESS) return AUDIO_SUCCESS;

        unregisterCurrentPolicy();
        return tryRegisterPolicy(groups, 44100);
    }

    private int tryRegisterPolicy(List<RoutingPlanner.DeviceMixGroup> groups, int preferredRate) throws Exception {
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

        Object pb = polBC.getConstructor(android.content.Context.class).newInstance(this);
        for (RoutingPlanner.DeviceMixGroup group : groups) {
            AudioDeviceInfo liveDev = AudioSystemHelper.findLiveDevice(
                    am,
                    group.target.deviceId,
                    group.target.deviceType,
                    group.target.deviceAddress);
            if (liveDev == null) {
                throw new IllegalStateException("Device disappeared: " + group.target.deviceLabel);
            }

            Object rb = ruleBC.getConstructor().newInstance();
            for (RoutingPlanner.RouteEntry entry : group.entries) {
                addMixRule.invoke(rb, ruleUid, Integer.valueOf(entry.uid));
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
        Method reg = AudioManager.class.getMethod("registerAudioPolicy", polC);
        int code = (Integer) reg.invoke(am, candidatePolicy);
        if (code == AUDIO_SUCCESS) {
            policy = candidatePolicy;
        }
        return code;
    }

    private void handleException(Throwable t, int startId) {
        unregisterCurrentPolicy();
        RootShellHelper.daemonStop();
        if (t instanceof SecurityException) {
            failAndStop("Permission denied: MODIFY_AUDIO_ROUTING is missing. "
                    + "Grant Root access in KernelSU Manager (Superuser) OR flash the module (.zip) with overlayfs.",
                    startId);
        } else if (t instanceof PackageManager.NameNotFoundException) {
            failAndStop("One of the selected apps is no longer installed.", startId);
        } else {
            String msg = t.getMessage();
            failAndStop("Routing failed: " + (msg != null && !msg.isEmpty() ? msg : t.getClass().getSimpleName()),
                    startId);
        }
    }

    private void failAndStop(String message, int startId) {
        stopAndClear(message, true, startId);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) {
            Notification err = new Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("Audio Router Failed")
                    .setContentText(message)
                    .setStyle(new Notification.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .build();
            nm.notify(ERR_NOTIF_ID, err);
        }
    }

    private void stopAndClear(String message, boolean error, int startId) {
        unregisterCurrentPolicy();
        RootShellHelper.daemonStop();
        boolean rootGranted = RootShellHelper.probeRoot().granted;
        String inactive = RoutingPlanner.serializeXposedConfig(
                false, activeEngineMode, null, true, false, System.currentTimeMillis());
        XposedPrefsStore.publishRules(this, inactive, rootGranted);
        lastXposedSerialized = inactive;

        activeEntry1 = null;
        activeEntry2 = null;
        active = false;
        lastError = error;
        lastStatus = message;
        broadcastStatus();
        stopForeground(STOP_FOREGROUND_REMOVE);
        if (startId > 0) {
            stopSelf(startId);
        } else {
            stopSelf();
        }
    }

    private void unregisterCurrentPolicy() {
        Object existing = policy;
        policy = null;
        if (existing == null || am == null) return;
        try {
            Class<?> polC = Class.forName(P + "AudioPolicy");
            try {
                AudioManager.class.getMethod("unregisterAudioPolicy", polC).invoke(am, existing);
            } catch (NoSuchMethodException e) {
                AudioManager.class.getMethod("unregisterAudioPolicyAsync", polC).invoke(am, existing);
            }
        } catch (Throwable ignored) {}
    }

    private String formatRouteSummary(RoutingPlanner.RouteEntry e1, RoutingPlanner.RouteEntry e2) {
        if (e2 == null) {
            return "App 1: " + e1.appLabel + " -> " + e1.target.deviceLabel;
        }
        return "App 1: " + e1.appLabel + " -> " + e1.target.deviceLabel
                + "\nApp 2: " + e2.appLabel + " -> " + e2.target.deviceLabel;
    }

    private void ensureNotificationChannel() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "Audio routing", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("Keeps dual-app audio routing active");
        nm.createNotificationChannel(ch);
    }

    private Notification buildNotification(String titleText, String bigText, boolean includeStopAction) {
        Intent openIntent = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(
                this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setContentTitle("Audio Router — " + titleText)
                .setContentText(bigText != null ? bigText.replace("\n", " | ") : titleText)
                .setContentIntent(openPi)
                .setOngoing(includeStopAction);

        if (bigText != null) {
            b.setStyle(new Notification.BigTextStyle().bigText(bigText));
        }

        if (includeStopAction) {
            Intent stopIntent = new Intent(this, RouteService.class).setAction(ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getService(
                    this, 1, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Action stopAction = new Notification.Action.Builder(
                    null, "Stop Routing", stopPi).build();
            b.addAction(stopAction);
        }
        return b.build();
    }

    @Override
    public void onDestroy() {
        unregisterCurrentPolicy();
        serviceExecutor.execute(() -> {
            RootShellHelper.daemonStop();
            boolean rootGranted = RootShellHelper.probeRoot().granted;
            String inactive = RoutingPlanner.serializeXposedConfig(
                    false, activeEngineMode, null, true, false, System.currentTimeMillis());
            XposedPrefsStore.publishRules(this, inactive, rootGranted);
        });
        serviceExecutor.shutdown();
        if (active) {
            activeEntry1 = null;
            activeEntry2 = null;
            active = false;
            lastError = false;
            lastStatus = "Stopped.";
            broadcastStatus();
        }
        super.onDestroy();
    }

    private void broadcastStatus() {
        Intent statusIntent = new Intent(ACTION_STATUS)
                .setPackage(getPackageName())
                .putExtra(EXTRA_ACTIVE, active)
                .putExtra(EXTRA_ERROR, lastError)
                .putExtra(EXTRA_MESSAGE, lastStatus);
        sendBroadcast(statusIntent);
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }
}
