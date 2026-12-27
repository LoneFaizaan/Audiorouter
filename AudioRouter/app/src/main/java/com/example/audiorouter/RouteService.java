package com.example.audiorouter;

import android.app.*;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.*;
import android.media.audiopolicy.*;
import android.os.IBinder;

public class RouteService extends Service {
    private AudioManager am;
    private AudioPolicy policy;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationChannel ch = new NotificationChannel("route", "Audio routing", NotificationManager.IMPORTANCE_LOW);
        getSystemService(NotificationManager.class).createNotificationChannel(ch);
        startForeground(1, note("Starting..."), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        if (intent == null) return START_NOT_STICKY;
        String msg;
        try { msg = route(intent.getStringExtra("pkg"), intent.getIntExtra("dev", -1)); }
        catch (Throwable t) { msg = "Failed: " + t; }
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

        AudioMixingRule rule = new AudioMixingRule.Builder()
                .addMixRule(AudioMixingRule.RULE_MATCH_UID, uid)
                .build();
        AudioMix mix = new AudioMix.Builder(rule)
                .setFormat(new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(48000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
                .setRouteFlags(AudioMix.ROUTE_FLAG_RENDER)
                .setDevice(target)
                .build();
        policy = new AudioPolicy.Builder(this).addMix(mix).build();
        int r = am.registerAudioPolicy(policy);
        return r == AudioManager.SUCCESS ? pkg + " -> " + target.getProductName()
                : "registerAudioPolicy failed (" + r + "). Restart the app being routed and retry.";
    }

    private Notification note(String text) {
        return new Notification.Builder(this, "route")
                .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
                .setContentTitle("Audio Router").setContentText(text).build();
    }

    @Override public void onDestroy() {
        try { if (policy != null) am.unregisterAudioPolicyAsync(policy); } catch (Throwable ignored) {}
        super.onDestroy();
    }
    @Override public IBinder onBind(Intent i) { return null; }
}
