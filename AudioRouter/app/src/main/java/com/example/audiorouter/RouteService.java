package com.example.audiorouter;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.os.IBinder;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

public class RouteService extends Service {
    private static final String P = "android.media.audiopolicy.";
    private AudioManager am;
    private Object policy;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationChannel ch = new NotificationChannel("route", "Audio routing", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        startForeground(1, note("Starting..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        if (intent == null) return START_NOT_STICKY;
        String msg;
        try {
            msg = route(intent.getStringExtra("pkg"), intent.getIntExtra("dev", -1));
        } catch (InvocationTargetException e) {
            Throwable c = e.getCause() != null ? e.getCause() : e;
            msg = "Failed: " + c;
        } catch (Throwable t) {
            msg = "Failed: " + t;
        }
        getSystemService(NotificationManager.class).notify(1, note(msg));
        return START_NOT_STICKY;
    }

    private String route(String pkg, int devId) throws Exception {
        am = getSystemService(AudioManager.class);
        int uid = getPackageManager().getApplicationInfo(pkg, 0).uid;
        AudioDeviceInfo target = null;
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS))
            if (d.getId() == devId) target = d;
        if (target == null) return "Device not found";

        Class<?> ruleC = Class.forName(P + "AudioMixingRule");
        Class<?> ruleBC = Class.forName(P + "AudioMixingRule$Builder");
        Class<?> mixC = Class.forName(P + "AudioMix");
        Class<?> mixBC = Class.forName(P + "AudioMix$Builder");
        Class<?> polC = Class.forName(P + "AudioPolicy");
        Class<?> polBC = Class.forName(P + "AudioPolicy$Builder");

        Object rb = ruleBC.getConstructor().newInstance();
        int ruleUid = ruleC.getField("RULE_MATCH_UID").getInt(null);
        ruleBC.getMethod("addMixRule", int.class, Object.class).invoke(rb, ruleUid, Integer.valueOf(uid));
        Object rule = ruleBC.getMethod("build").invoke(rb);

        AudioFormat fmt = new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build();
        Object mb = mixBC.getConstructor(ruleC).newInstance(rule);
        mixBC.getMethod("setFormat", AudioFormat.class).invoke(mb, fmt);
        mixBC.getMethod("setRouteFlags", int.class).invoke(mb, mixC.getField("ROUTE_FLAG_RENDER").getInt(null));
        mixBC.getMethod("setDevice", AudioDeviceInfo.class).invoke(mb, target);
        Object mix = mixBC.getMethod("build").invoke(mb);

        Object pb = polBC.getConstructor(Context.class).newInstance(this);
        polBC.getMethod("addMix", mixC).invoke(pb, mix);
        policy = polBC.getMethod("build").invoke(pb);

        Method reg = AudioManager.class.getMethod("registerAudioPolicy", polC);
        int r = (Integer) reg.invoke(am, policy);
        return r == 0 ? pkg + " -> " + target.getProductName()
                : "registerAudioPolicy failed (" + r + "). Restart the routed app and retry.";
    }

    private Notification note(String text) {
        return new Notification.Builder(this, "route")
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setContentTitle("Audio Router").setContentText(text).build();
    }

    @Override public void onDestroy() {
        try {
            if (policy != null) {
                Class<?> polC = Class.forName(P + "AudioPolicy");
                try { AudioManager.class.getMethod("unregisterAudioPolicyAsync", polC).invoke(am, policy); }
                catch (NoSuchMethodException e) { AudioManager.class.getMethod("unregisterAudioPolicy", polC).invoke(am, policy); }
            }
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent i) { return null; }
}
