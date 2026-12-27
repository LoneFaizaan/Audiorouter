package com.example.audiorouter;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Bundle;
import android.widget.*;
import java.util.*;

public class MainActivity extends Activity {
    private final List<String> pkgs = new ArrayList<>();
    private final List<Integer> devIds = new ArrayList<>();
    private Spinner appSpinner, deviceSpinner;
    private TextView status;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.activity_main);
        appSpinner = findViewById(R.id.appSpinner);
        deviceSpinner = findViewById(R.id.deviceSpinner);
        status = findViewById(R.id.status);
        requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS",
                "android.permission.BLUETOOTH_CONNECT"}, 1);
        loadApps();
        loadDevices();
        findViewById(R.id.refresh).setOnClickListener(v -> loadDevices());
        findViewById(R.id.start).setOnClickListener(v -> {
            if (pkgs.isEmpty() || devIds.isEmpty()) return;
            Intent i = new Intent(this, RouteService.class)
                    .putExtra("pkg", pkgs.get(appSpinner.getSelectedItemPosition()))
                    .putExtra("dev", devIds.get(deviceSpinner.getSelectedItemPosition()));
            startForegroundService(i);
            status.setText("Routing requested. Check the notification for the result.");
        });
        findViewById(R.id.stop).setOnClickListener(v -> {
            stopService(new Intent(this, RouteService.class));
            status.setText("Stopped.");
        });
    }

    private void loadApps() {
        PackageManager pm = getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<String> labels = new ArrayList<>();
        TreeMap<String, String> sorted = new TreeMap<>();
        for (ResolveInfo ri : pm.queryIntentActivities(main, 0))
            sorted.put(ri.loadLabel(pm).toString() + "|" + ri.activityInfo.packageName, ri.activityInfo.packageName);
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            labels.add(e.getKey().split("\\|")[0]);
            pkgs.add(e.getValue());
        }
        appSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
    }

    private void loadDevices() {
        AudioManager am = getSystemService(AudioManager.class);
        List<String> labels = new ArrayList<>();
        devIds.clear();
        for (AudioDeviceInfo d : am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int t = d.getType();
            if (t == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                    || t == AudioDeviceInfo.TYPE_BLE_HEADSET || t == AudioDeviceInfo.TYPE_BLE_SPEAKER
                    || t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || t == AudioDeviceInfo.TYPE_WIRED_HEADSET
                    || t == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                labels.add(d.getProductName() + " (type " + t + ")");
                devIds.add(d.getId());
            }
        }
        deviceSpinner.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, labels));
    }
}
