package com.example.audiorouter;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.example.audiorouter.xposed.XposedPrefsStore;
import com.example.audiorouter.xposed.XposedStatus;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final String PREFS = "audiorouter_prefs";
    private static final String KEY_PKG_1 = "pkg1";
    private static final String KEY_PKG_2 = "pkg2";
    private static final String KEY_ROUTE_2_ENABLED = "route2_enabled";
    private static final String KEY_DEV_ID_1 = "dev_id_1";
    private static final String KEY_DEV_TYPE_1 = "dev_type_1";
    private static final String KEY_DEV_ADDR_1 = "dev_addr_1";
    private static final String KEY_DEV_ID_2 = "dev_id_2";
    private static final String KEY_DEV_TYPE_2 = "dev_type_2";
    private static final String KEY_DEV_ADDR_2 = "dev_addr_2";
    private static final String KEY_ENGINE_MODE = "engine_mode";
    private static final String KEY_DISABLE_OFFLOAD = "disable_offload";

    private static final class AppEntry {
        final String packageName;
        final String label;
        final int uid;

        AppEntry(String packageName, String label, int uid) {
            this.packageName = packageName;
            this.label = label;
            this.uid = uid;
        }
    }

    private AudioManager audioManager;
    private SharedPreferences prefs;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService rootExecutor = Executors.newSingleThreadExecutor();
    private final Map<String, Drawable> iconCache = new HashMap<>();

    private final List<AppEntry> apps = new ArrayList<>();
    private final List<AudioSystemHelper.OutputDevice> devices = new ArrayList<>();

    private AppEntry selectedApp1;
    private AppEntry selectedApp2;
    private boolean route2Enabled = true;
    private RoutingPlanner.EngineMode selectedEngineMode = RoutingPlanner.EngineMode.HYBRID;
    private boolean disableOffload = true;
    private boolean suppressUiEvents = false;
    private boolean receiversRegistered = false;

    private TextView permissionBanner;
    private TextView rootBadge, lspBadge, privAppBadge, envHintText, engineHintText;
    private LinearLayout app1Row, app2Row, route2Content;
    private ImageView app1Icon, app2Icon;
    private TextView app1Name, app1Pkg, app2Name, app2Pkg, route2DisabledHint;
    private Spinner device1Spinner, device2Spinner, engineSpinner;
    private Switch route2Switch, multiFocusSwitch, disableOffloadSwitch;
    private Button testRootButton, swapOutputsButton, startButton, refreshButton, stopButton, copyDiagButton;
    private TextView validationBanner, multiFocusHint, statusBadge, statusText, livePlaybackText;

    private final BroadcastReceiver statusReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (RouteService.ACTION_STATUS.equals(intent.getAction())) {
                refreshServiceStatusViews();
                refreshLivePlaybackViews();
            }
        }
    };

    private final AudioDeviceCallback deviceCallback = new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
            loadDevices();
        }

        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) {
            loadDevices();
        }
    };

    private final AudioManager.AudioPlaybackCallback playbackCallback =
            new AudioManager.AudioPlaybackCallback() {
                @Override
                public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                    refreshLivePlaybackViews();
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        audioManager = getSystemService(AudioManager.class);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        route2Enabled = prefs.getBoolean(KEY_ROUTE_2_ENABLED, true);
        selectedEngineMode = RoutingPlanner.EngineMode.fromId(
                prefs.getString(KEY_ENGINE_MODE, RoutingPlanner.EngineMode.HYBRID.id));
        disableOffload = prefs.getBoolean(KEY_DISABLE_OFFLOAD, true);

        bindViews();
        setupEngineControls();
        wireInteractions();
        requestNeededRuntimePermissions();

        updateEnvironmentStatusAsync(false);
        applyRoute2ToggleState(route2Enabled);
        loadDevices();
        loadAppsAsync();
        refreshServiceStatusViews();
        refreshLivePlaybackViews();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (!receiversRegistered) {
            registerStatusReceiver();
            if (audioManager != null) {
                audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler);
                audioManager.registerAudioPlaybackCallback(playbackCallback, mainHandler);
            }
            receiversRegistered = true;
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private void registerStatusReceiver() {
        IntentFilter filter = new IntentFilter(RouteService.ACTION_STATUS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(statusReceiver, filter);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateEnvironmentStatusAsync(false);
        syncMultiFocusSwitch();
        loadDevices();
        refreshServiceStatusViews();
        refreshLivePlaybackViews();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (receiversRegistered) {
            try {
                unregisterReceiver(statusReceiver);
            } catch (IllegalArgumentException ignored) {}
            if (audioManager != null) {
                audioManager.unregisterAudioDeviceCallback(deviceCallback);
                audioManager.unregisterAudioPlaybackCallback(playbackCallback);
            }
            receiversRegistered = false;
        }
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        rootExecutor.shutdownNow();
        super.onDestroy();
    }

    private void bindViews() {
        permissionBanner = findViewById(R.id.permissionBanner);
        rootBadge = findViewById(R.id.rootBadge);
        lspBadge = findViewById(R.id.lspBadge);
        privAppBadge = findViewById(R.id.privAppBadge);
        envHintText = findViewById(R.id.envHintText);
        testRootButton = findViewById(R.id.testRootButton);

        app1Row = findViewById(R.id.app1Row);
        app1Icon = findViewById(R.id.app1Icon);
        app1Name = findViewById(R.id.app1Name);
        app1Pkg = findViewById(R.id.app1Pkg);
        device1Spinner = findViewById(R.id.device1Spinner);

        swapOutputsButton = findViewById(R.id.swapOutputsButton);

        route2Switch = findViewById(R.id.route2Switch);
        route2DisabledHint = findViewById(R.id.route2DisabledHint);
        route2Content = findViewById(R.id.route2Content);
        app2Row = findViewById(R.id.app2Row);
        app2Icon = findViewById(R.id.app2Icon);
        app2Name = findViewById(R.id.app2Name);
        app2Pkg = findViewById(R.id.app2Pkg);
        device2Spinner = findViewById(R.id.device2Spinner);

        validationBanner = findViewById(R.id.validationBanner);
        engineSpinner = findViewById(R.id.engineSpinner);
        engineHintText = findViewById(R.id.engineHintText);
        disableOffloadSwitch = findViewById(R.id.disableOffloadSwitch);
        startButton = findViewById(R.id.startButton);
        refreshButton = findViewById(R.id.refreshButton);
        stopButton = findViewById(R.id.stopButton);

        multiFocusSwitch = findViewById(R.id.multiFocusSwitch);
        multiFocusHint = findViewById(R.id.multiFocusHint);

        statusBadge = findViewById(R.id.statusBadge);
        statusText = findViewById(R.id.statusText);
        livePlaybackText = findViewById(R.id.livePlaybackText);
        copyDiagButton = findViewById(R.id.copyDiagButton);
    }

    private void setupEngineControls() {
        RoutingPlanner.EngineMode[] modes = RoutingPlanner.EngineMode.values();
        List<String> labels = new ArrayList<>(modes.length);
        int selectedIdx = 0;
        for (int i = 0; i < modes.length; i++) {
            labels.add(modes[i].label);
            if (modes[i] == selectedEngineMode) {
                selectedIdx = i;
            }
        }
        ArrayAdapter<String> engineAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, labels);
        engineAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        suppressUiEvents = true;
        engineSpinner.setAdapter(engineAdapter);
        engineSpinner.setSelection(selectedIdx, false);
        disableOffloadSwitch.setChecked(disableOffload);
        suppressUiEvents = false;
        updateEngineHintViews();
    }

    private void updateEngineHintViews() {
        boolean usesLsp = selectedEngineMode.usesLspHooks;
        disableOffloadSwitch.setEnabled(usesLsp);
        disableOffloadSwitch.setAlpha(usesLsp ? 1.0f : 0.45f);
        switch (selectedEngineMode) {
            case LSP_ONLY:
                engineHintText.setText("Pure LSPosed per-app pin (AudioTrack/MediaPlayer + offload bypass). Try this if OEM HAL mixes ignore AudioPolicy.");
                break;
            case ROOT_POLICY_ONLY:
                engineHintText.setText("Pure KernelSU/PrivApp UID AudioPolicy mix. Best for browsers, games, and native AAudio tracks without Xposed.");
                break;
            default:
                engineHintText.setText("Combines KernelSU UID-0 AudioPolicy + setUidDeviceAffinity with LSPosed track pin & offload bypass.");
                break;
        }
    }

    private void wireInteractions() {
        testRootButton.setOnClickListener(v -> updateEnvironmentStatusAsync(true));
        app1Row.setOnClickListener(v -> showAppPickerDialog(1));
        app2Row.setOnClickListener(v -> showAppPickerDialog(2));

        AdapterView.OnItemSelectedListener spinnerListener = new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (suppressUiEvents) return;
                persistDeviceSelections();
                updateValidationAndButtons();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
                if (!suppressUiEvents) updateValidationAndButtons();
            }
        };
        device1Spinner.setOnItemSelectedListener(spinnerListener);
        device2Spinner.setOnItemSelectedListener(spinnerListener);

        engineSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (suppressUiEvents) return;
                RoutingPlanner.EngineMode[] modes = RoutingPlanner.EngineMode.values();
                if (pos >= 0 && pos < modes.length) {
                    selectedEngineMode = modes[pos];
                    prefs.edit().putString(KEY_ENGINE_MODE, selectedEngineMode.id).apply();
                    updateEngineHintViews();
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {}
        });

        disableOffloadSwitch.setOnCheckedChangeListener((btn, isChecked) -> {
            if (suppressUiEvents) return;
            disableOffload = isChecked;
            prefs.edit().putBoolean(KEY_DISABLE_OFFLOAD, isChecked).apply();
        });

        swapOutputsButton.setOnClickListener(v -> swapOutputs());

        route2Switch.setOnCheckedChangeListener((btn, isChecked) -> {
            if (suppressUiEvents) return;
            route2Enabled = isChecked;
            prefs.edit().putBoolean(KEY_ROUTE_2_ENABLED, isChecked).apply();
            applyRoute2ToggleState(isChecked);
            updateValidationAndButtons();
        });

        refreshButton.setOnClickListener(v -> {
            loadDevices();
            refreshLivePlaybackViews();
            updateEnvironmentStatusAsync(false);
        });

        startButton.setOnClickListener(v -> startOrUpdateRouting());

        stopButton.setOnClickListener(v -> {
            Intent stopIntent = new Intent(this, RouteService.class).setAction(RouteService.ACTION_STOP);
            startService(stopIntent);
        });

        copyDiagButton.setOnClickListener(v -> collectAndShowDiagnostics());

        multiFocusSwitch.setOnCheckedChangeListener((btn, isChecked) -> {
            if (suppressUiEvents) return;
            multiFocusHint.setVisibility(View.VISIBLE);
            multiFocusHint.setText("Updating Multi-Audio Focus...");
            multiFocusSwitch.setEnabled(false);
            rootExecutor.execute(() -> {
                AudioSystemHelper.MultiFocusResult res =
                        AudioSystemHelper.setMultiAudioFocusWithRootFallback(MainActivity.this, isChecked);
                mainHandler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    multiFocusSwitch.setEnabled(true);
                    multiFocusHint.setVisibility(View.VISIBLE);
                    multiFocusHint.setText(res.message);
                    if (!res.success) {
                        suppressUiEvents = true;
                        multiFocusSwitch.setChecked(res.enabled);
                        suppressUiEvents = false;
                    }
                });
            });
        });
    }

    private void requestNeededRuntimePermissions() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
            needed.add("android.permission.POST_NOTIFICATIONS");
        }
        if (Build.VERSION.SDK_INT >= 31
                && checkSelfPermission("android.permission.BLUETOOTH_CONNECT") != PackageManager.PERMISSION_GRANTED) {
            needed.add("android.permission.BLUETOOTH_CONNECT");
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), 1);
        }
    }

    private void updateEnvironmentStatusAsync(boolean userTriggered) {
        if (userTriggered) {
            testRootButton.setEnabled(false);
            testRootButton.setText("Checking...");
        }
        rootExecutor.execute(() -> {
            RootShellHelper.RootStatus root = RootShellHelper.probeRoot();
            boolean privGranted = AudioSystemHelper.hasRoutingPermission(MainActivity.this);
            boolean xshared = XposedPrefsStore.isXSharedPrefsSupported(MainActivity.this);
            boolean selfHooked = XposedStatus.isSelfHooked();
            boolean lspActive = xshared || selfHooked;

            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                testRootButton.setEnabled(true);
                testRootButton.setText("Request / Check Root");

                if (root.granted) {
                    rootBadge.setText("Root: OK (su)");
                    rootBadge.setBackgroundResource(R.drawable.bg_banner_ok);
                    rootBadge.setTextColor(getColor(R.color.status_ok_text));
                } else {
                    rootBadge.setText("Root: Missing");
                    rootBadge.setBackgroundResource(R.drawable.bg_banner_err);
                    rootBadge.setTextColor(getColor(R.color.status_err_text));
                }

                if (lspActive) {
                    lspBadge.setText("LSPosed: Active");
                    lspBadge.setBackgroundResource(R.drawable.bg_banner_ok);
                    lspBadge.setTextColor(getColor(R.color.status_ok_text));
                } else {
                    lspBadge.setText("LSPosed: Off");
                    lspBadge.setBackgroundResource(R.drawable.bg_banner_warn);
                    lspBadge.setTextColor(getColor(R.color.status_warn_text));
                }

                if (privGranted) {
                    privAppBadge.setText("Policy: PrivApp");
                    privAppBadge.setBackgroundResource(R.drawable.bg_banner_ok);
                    privAppBadge.setTextColor(getColor(R.color.status_ok_text));
                } else if (root.granted) {
                    privAppBadge.setText("Policy: UID-0");
                    privAppBadge.setBackgroundResource(R.drawable.bg_banner_ok);
                    privAppBadge.setTextColor(getColor(R.color.status_ok_text));
                } else {
                    privAppBadge.setText("Policy: Off");
                    privAppBadge.setBackgroundResource(R.drawable.bg_pill_idle);
                    privAppBadge.setTextColor(getColor(R.color.status_idle_text));
                }

                boolean nothingAvailable = !root.granted && !privGranted && !lspActive;
                permissionBanner.setVisibility(nothingAvailable ? View.VISIBLE : View.GONE);

                if (root.granted && lspActive) {
                    envHintText.setText("Ready: KernelSU su + LSPosed active. Tick BOTH routed target apps in LSPosed -> Audio Router -> Scope.");
                } else if (root.granted) {
                    envHintText.setText("KernelSU su granted. For streaming apps with DSP offload (Spotify/YouTube), also enable Audio Router + both apps in LSPosed.");
                } else if (lspActive) {
                    envHintText.setText("LSPosed active. Grant Root in KernelSU -> Superuser -> Audio Router for Hybrid mode, or pick 'LSPosed Hook Only'.");
                } else {
                    envHintText.setText("Open KernelSU Manager -> Superuser -> Grant Audio Router, AND enable Audio Router + both apps in LSPosed.");
                }

                if (userTriggered) {
                    String msg = root.granted
                            ? "KernelSU/Magisk Root granted (" + root.summary + ")"
                            : "Root not granted (" + root.summary + "). Enable Audio Router in KernelSU -> Superuser.";
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_LONG).show();
                }
            });
        });
    }

    private void syncMultiFocusSwitch() {
        suppressUiEvents = true;
        multiFocusSwitch.setChecked(AudioSystemHelper.readMultiAudioFocusSetting(this));
        suppressUiEvents = false;
    }

    private void applyRoute2ToggleState(boolean enabled) {
        suppressUiEvents = true;
        route2Switch.setChecked(enabled);
        suppressUiEvents = false;
        route2Content.setVisibility(enabled ? View.VISIBLE : View.GONE);
        route2DisabledHint.setVisibility(enabled ? View.GONE : View.VISIBLE);
        swapOutputsButton.setEnabled(enabled && devices.size() >= 2);
        swapOutputsButton.setAlpha(enabled && devices.size() >= 2 ? 1.0f : 0.45f);
    }

    private void loadAppsAsync() {
        executor.execute(() -> {
            PackageManager pm = getPackageManager();
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(main, 0);
            Map<String, AppEntry> dedup = new LinkedHashMap<>();
            String selfPkg = getPackageName();
            for (ResolveInfo ri : resolved) {
                if (ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                String pkg = ri.activityInfo.packageName;
                if (pkg.equals(selfPkg) || dedup.containsKey(pkg)) continue;
                CharSequence rawLabel = ri.loadLabel(pm);
                String label = rawLabel != null ? rawLabel.toString().trim() : pkg;
                if (label.isEmpty()) label = pkg;
                int uid = -1;
                ApplicationInfo ai = ri.activityInfo.applicationInfo;
                if (ai != null) uid = ai.uid;
                dedup.put(pkg, new AppEntry(pkg, label, uid));
            }
            List<AppEntry> sorted = new ArrayList<>(dedup.values());
            sorted.sort(Comparator
                    .comparing((AppEntry a) -> a.label.toLowerCase(Locale.ROOT))
                    .thenComparing(a -> a.packageName));

            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                apps.clear();
                apps.addAll(sorted);
                applyInitialAppSelections();
                updateAppViews();
                updateValidationAndButtons();
            });
        });
    }

    private void applyInitialAppSelections() {
        if (apps.isEmpty()) {
            selectedApp1 = null;
            selectedApp2 = null;
            return;
        }
        RoutingPlanner.RouteEntry active1 = RouteService.getActiveEntry1();
        RoutingPlanner.RouteEntry active2 = RouteService.getActiveEntry2();

        String prefPkg1 = active1 != null ? active1.packageName : prefs.getString(KEY_PKG_1, null);
        String prefPkg2 = active2 != null ? active2.packageName : prefs.getString(KEY_PKG_2, null);

        selectedApp1 = findAppByPkg(prefPkg1);
        if (selectedApp1 == null) {
            selectedApp1 = apps.get(0);
        }

        selectedApp2 = findAppByPkg(prefPkg2);
        if (selectedApp2 == null && apps.size() >= 2) {
            for (AppEntry candidate : apps) {
                if (!candidate.packageName.equals(selectedApp1.packageName)
                        && candidate.uid != selectedApp1.uid) {
                    selectedApp2 = candidate;
                    break;
                }
            }
            if (selectedApp2 == null) {
                for (AppEntry candidate : apps) {
                    if (!candidate.packageName.equals(selectedApp1.packageName)) {
                        selectedApp2 = candidate;
                        break;
                    }
                }
            }
        }
    }

    private AppEntry findAppByPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        for (AppEntry entry : apps) {
            if (entry.packageName.equals(pkg)) return entry;
        }
        return null;
    }

    private void updateAppViews() {
        bindAppRow(selectedApp1, app1Icon, app1Name, app1Pkg, "Tap to choose App 1");
        bindAppRow(selectedApp2, app2Icon, app2Name, app2Pkg, "Tap to choose App 2");
    }

    private void bindAppRow(AppEntry app, ImageView iconView, TextView nameView, TextView pkgView, String placeholder) {
        if (app == null) {
            iconView.setImageResource(android.R.drawable.sym_def_app_icon);
            nameView.setText(apps.isEmpty() ? "No launchable apps found" : placeholder);
            pkgView.setText("");
            return;
        }
        iconView.setImageDrawable(loadCachedIcon(app.packageName));
        nameView.setText(app.label);
        pkgView.setText(app.packageName);
    }

    private Drawable loadCachedIcon(String pkg) {
        Drawable cached = iconCache.get(pkg);
        if (cached != null) return cached;
        try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            iconCache.put(pkg, d);
            return d;
        } catch (PackageManager.NameNotFoundException e) {
            return getDrawable(android.R.drawable.sym_def_app_icon);
        }
    }

    private void loadDevices() {
        AudioSystemHelper.OutputDevice prev1 = getSelectedDevice(1);
        AudioSystemHelper.OutputDevice prev2 = getSelectedDevice(2);

        List<AudioSystemHelper.OutputDevice> fresh = AudioSystemHelper.getOutputDevices(audioManager);
        devices.clear();
        devices.addAll(fresh);

        List<String> labels = new ArrayList<>(devices.size());
        for (AudioSystemHelper.OutputDevice d : devices) {
            labels.add(d.target.deviceLabel);
        }

        suppressUiEvents = true;
        try {
            ArrayAdapter<String> adapter1 = new ArrayAdapter<>(
                    this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>(labels));
            ArrayAdapter<String> adapter2 = new ArrayAdapter<>(
                    this, android.R.layout.simple_spinner_dropdown_item, new ArrayList<>(labels));
            device1Spinner.setAdapter(adapter1);
            device2Spinner.setAdapter(adapter2);

            if (!devices.isEmpty()) {
                int idx1 = resolveDeviceIndex(
                        prev1,
                        RouteService.getActiveEntry1(),
                        prefs.getInt(KEY_DEV_ID_1, -1),
                        prefs.getInt(KEY_DEV_TYPE_1, -1),
                        prefs.getString(KEY_DEV_ADDR_1, null),
                        -1);
                if (idx1 < 0) idx1 = 0;

                int idx2 = resolveDeviceIndex(
                        prev2,
                        RouteService.getActiveEntry2(),
                        prefs.getInt(KEY_DEV_ID_2, -1),
                        prefs.getInt(KEY_DEV_TYPE_2, -1),
                        prefs.getString(KEY_DEV_ADDR_2, null),
                        idx1);
                if (idx2 < 0) {
                    idx2 = pickBestSecondaryDeviceIndex(idx1);
                }

                device1Spinner.setSelection(idx1, false);
                device2Spinner.setSelection(idx2, false);
            }
        } finally {
            suppressUiEvents = false;
        }

        applyRoute2ToggleState(route2Enabled);
        updateValidationAndButtons();
    }

    private int resolveDeviceIndex(
            AudioSystemHelper.OutputDevice liveSelection,
            RoutingPlanner.RouteEntry activeEntry,
            int savedId,
            int savedType,
            String savedAddr,
            int avoidIdx) {
        if (liveSelection != null) {
            int idx = findDeviceIndex(
                    liveSelection.target.deviceId,
                    liveSelection.target.deviceType,
                    liveSelection.target.deviceAddress);
            if (idx >= 0 && idx != avoidIdx) return idx;
        }
        if (activeEntry != null && activeEntry.target != null) {
            int idx = findDeviceIndex(
                    activeEntry.target.deviceId,
                    activeEntry.target.deviceType,
                    activeEntry.target.deviceAddress);
            if (idx >= 0 && idx != avoidIdx) return idx;
        }
        if (savedId != -1 || savedType != -1) {
            int idx = findDeviceIndex(savedId, savedType, savedAddr);
            if (idx >= 0 && idx != avoidIdx) return idx;
        }
        return -1;
    }

    private int findDeviceIndex(int id, int type, String addr) {
        for (int i = 0; i < devices.size(); i++) {
            if (devices.get(i).target.deviceId == id && id != -1) return i;
        }
        if (type > 0) {
            String cleanAddr = addr == null ? "" : addr.trim();
            for (int i = 0; i < devices.size(); i++) {
                RoutingPlanner.DeviceTarget t = devices.get(i).target;
                if (t.deviceType == type && (cleanAddr.isEmpty() || cleanAddr.equals(t.deviceAddress))) {
                    return i;
                }
            }
        }
        return -1;
    }

    private int pickBestSecondaryDeviceIndex(int idx1) {
        if (devices.size() <= 1) return 0;
        // Prefer Bluetooth or USB device that uses an independent hardware path from idx1.
        for (int i = 0; i < devices.size(); i++) {
            if (i == idx1) continue;
            if (!RoutingPlanner.isPrimaryAnalogType(devices.get(i).target.deviceType)) {
                return i;
            }
        }
        for (int i = 0; i < devices.size(); i++) {
            if (i != idx1) return i;
        }
        return 0;
    }

    private AudioSystemHelper.OutputDevice getSelectedDevice(int slot) {
        Spinner spinner = slot == 1 ? device1Spinner : device2Spinner;
        int pos = spinner.getSelectedItemPosition();
        if (pos < 0 || pos >= devices.size()) return null;
        return devices.get(pos);
    }

    private void swapOutputs() {
        if (!route2Enabled || devices.size() < 2) return;
        int pos1 = device1Spinner.getSelectedItemPosition();
        int pos2 = device2Spinner.getSelectedItemPosition();
        if (pos1 < 0 || pos2 < 0 || pos1 >= devices.size() || pos2 >= devices.size()) return;

        suppressUiEvents = true;
        device1Spinner.setSelection(pos2, true);
        device2Spinner.setSelection(pos1, true);
        suppressUiEvents = false;

        persistDeviceSelections();
        updateValidationAndButtons();
    }

    private void persistDeviceSelections() {
        AudioSystemHelper.OutputDevice d1 = getSelectedDevice(1);
        AudioSystemHelper.OutputDevice d2 = getSelectedDevice(2);
        SharedPreferences.Editor ed = prefs.edit();
        if (d1 != null) {
            ed.putInt(KEY_DEV_ID_1, d1.target.deviceId)
                    .putInt(KEY_DEV_TYPE_1, d1.target.deviceType)
                    .putString(KEY_DEV_ADDR_1, d1.target.deviceAddress);
        }
        if (d2 != null) {
            ed.putInt(KEY_DEV_ID_2, d2.target.deviceId)
                    .putInt(KEY_DEV_TYPE_2, d2.target.deviceType)
                    .putString(KEY_DEV_ADDR_2, d2.target.deviceAddress);
        }
        ed.apply();
    }

    private void persistAllSelections() {
        SharedPreferences.Editor ed = prefs.edit();
        if (selectedApp1 != null) ed.putString(KEY_PKG_1, selectedApp1.packageName);
        if (selectedApp2 != null) ed.putString(KEY_PKG_2, selectedApp2.packageName);
        ed.putBoolean(KEY_ROUTE_2_ENABLED, route2Enabled);
        ed.putString(KEY_ENGINE_MODE, selectedEngineMode.id);
        ed.putBoolean(KEY_DISABLE_OFFLOAD, disableOffload);
        ed.apply();
        persistDeviceSelections();
    }

    private RoutingPlanner.ValidationResult validateCurrentInputs() {
        if (devices.isEmpty()) {
            return RoutingPlanner.ValidationResult.error(
                    "No audio output devices found. Connect an output and tap Refresh Devices.");
        }
        if (route2Enabled && devices.size() < 2) {
            return RoutingPlanner.ValidationResult.error(
                    "Only 1 output source detected (" + devices.get(0).target.deviceLabel
                            + "). Connect Bluetooth or USB/Type-C headphones and tap Refresh Devices to split 2 apps.");
        }
        RoutingPlanner.RouteEntry e1 = toRouteEntry(selectedApp1, getSelectedDevice(1));
        RoutingPlanner.RouteEntry e2 = route2Enabled
                ? toRouteEntry(selectedApp2, getSelectedDevice(2))
                : null;
        return RoutingPlanner.validateDualSelection(e1, e2);
    }

    private RoutingPlanner.RouteEntry toRouteEntry(AppEntry app, AudioSystemHelper.OutputDevice dev) {
        if (app == null || dev == null) return null;
        return new RoutingPlanner.RouteEntry(app.packageName, app.label, app.uid, dev.target);
    }

    private void updateValidationAndButtons() {
        if (apps.isEmpty()) {
            validationBanner.setVisibility(View.GONE);
            startButton.setEnabled(false);
            return;
        }
        RoutingPlanner.ValidationResult val = validateCurrentInputs();
        if (!val.valid) {
            validationBanner.setVisibility(View.VISIBLE);
            validationBanner.setBackgroundResource(R.drawable.bg_banner_err);
            validationBanner.setTextColor(getColor(R.color.status_err_text));
            validationBanner.setText(val.message);
            startButton.setEnabled(false);
        } else if (val.warning && !val.message.isEmpty()) {
            validationBanner.setVisibility(View.VISIBLE);
            validationBanner.setBackgroundResource(R.drawable.bg_banner_warn);
            validationBanner.setTextColor(getColor(R.color.status_warn_text));
            validationBanner.setText(val.message);
            startButton.setEnabled(true);
        } else {
            validationBanner.setVisibility(View.GONE);
            startButton.setEnabled(true);
        }

        boolean isRunning = RouteService.isRoutingActive();
        startButton.setText(isRunning
                ? (route2Enabled ? "Update Dual Routing" : "Update Single Routing")
                : (route2Enabled ? "Start Dual Routing" : "Start Routing"));
        stopButton.setEnabled(isRunning);
        stopButton.setAlpha(isRunning ? 1.0f : 0.45f);
    }

    private void startOrUpdateRouting() {
        RoutingPlanner.ValidationResult val = validateCurrentInputs();
        if (!val.valid) {
            updateValidationAndButtons();
            return;
        }
        AudioSystemHelper.OutputDevice d1 = getSelectedDevice(1);
        if (selectedApp1 == null || d1 == null) return;

        persistAllSelections();

        Intent i = new Intent(this, RouteService.class)
                .setAction(RouteService.ACTION_START)
                .putExtra(RouteService.EXTRA_ENGINE_MODE, selectedEngineMode.id)
                .putExtra(RouteService.EXTRA_DISABLE_OFFLOAD, disableOffload)
                .putExtra(RouteService.EXTRA_PKG_1, selectedApp1.packageName)
                .putExtra(RouteService.EXTRA_APP_LABEL_1, selectedApp1.label)
                .putExtra(RouteService.EXTRA_DEV_1, d1.target.deviceId)
                .putExtra(RouteService.EXTRA_DEV_TYPE_1, d1.target.deviceType)
                .putExtra(RouteService.EXTRA_DEV_ADDR_1, d1.target.deviceAddress)
                .putExtra(RouteService.EXTRA_DEV_LABEL_1, d1.target.deviceLabel);

        if (route2Enabled) {
            AudioSystemHelper.OutputDevice d2 = getSelectedDevice(2);
            if (selectedApp2 == null || d2 == null) return;
            i.putExtra(RouteService.EXTRA_PKG_2, selectedApp2.packageName)
                    .putExtra(RouteService.EXTRA_APP_LABEL_2, selectedApp2.label)
                    .putExtra(RouteService.EXTRA_DEV_2, d2.target.deviceId)
                    .putExtra(RouteService.EXTRA_DEV_TYPE_2, d2.target.deviceType)
                    .putExtra(RouteService.EXTRA_DEV_ADDR_2, d2.target.deviceAddress)
                    .putExtra(RouteService.EXTRA_DEV_LABEL_2, d2.target.deviceLabel);
        }

        statusBadge.setText("STARTING");
        statusBadge.setBackgroundResource(R.drawable.bg_pill_idle);
        statusBadge.setTextColor(getColor(R.color.status_idle_text));
        statusText.setText("Applying audio routing...");
        startForegroundService(i);
    }

    private void collectAndShowDiagnostics() {
        copyDiagButton.setEnabled(false);
        copyDiagButton.setText("Collecting diagnostics...");
        rootExecutor.execute(() -> {
            String diag = RootShellHelper.collectAudioDiagnostics(
                    MainActivity.this,
                    RouteService.getLastStatus(),
                    RouteService.getLastXposedSerialized());
            mainHandler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                copyDiagButton.setEnabled(true);
                copyDiagButton.setText("Copy & Inspect Audio Diagnostics");

                ClipboardManager cm = getSystemService(ClipboardManager.class);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("AudioRouter Diagnostics", diag));
                    Toast.makeText(MainActivity.this, "Diagnostics copied to clipboard.", Toast.LENGTH_SHORT).show();
                }

                new AlertDialog.Builder(MainActivity.this)
                        .setTitle("Audio Router Diagnostics")
                        .setMessage(diag)
                        .setPositiveButton("Close", null)
                        .show();
            });
        });
    }

    private void refreshServiceStatusViews() {
        boolean isRunning = RouteService.isRoutingActive();
        boolean isErr = RouteService.hasLastError();
        String msg = RouteService.getLastStatus();

        if (isRunning) {
            statusBadge.setText("ACTIVE");
            statusBadge.setBackgroundResource(R.drawable.bg_banner_ok);
            statusBadge.setTextColor(getColor(R.color.status_ok_text));
        } else if (isErr) {
            statusBadge.setText("FAILED");
            statusBadge.setBackgroundResource(R.drawable.bg_banner_err);
            statusBadge.setTextColor(getColor(R.color.status_err_text));
        } else {
            statusBadge.setText("IDLE");
            statusBadge.setBackgroundResource(R.drawable.bg_pill_idle);
            statusBadge.setTextColor(getColor(R.color.status_idle_text));
        }
        statusText.setText(msg != null ? msg : "");
        updateValidationAndButtons();
    }

    private void refreshLivePlaybackViews() {
        RoutingPlanner.RouteEntry e1 = RouteService.getActiveEntry1();
        RoutingPlanner.RouteEntry e2 = RouteService.getActiveEntry2();
        if (!RouteService.isRoutingActive() || e1 == null) {
            livePlaybackText.setText("Live output check will appear once routing is active.");
            return;
        }
        String live = AudioSystemHelper.describePlaybackSummary(audioManager, e1, e2);
        livePlaybackText.setText(live.isEmpty()
                ? "Waiting for playback from routed apps..."
                : live);
    }

    private void showAppPickerDialog(int slot) {
        if (apps.isEmpty()) return;

        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_app_picker, null);
        EditText searchInput = dialogView.findViewById(R.id.appSearchInput);
        TextView emptyView = dialogView.findViewById(R.id.appPickerEmpty);
        ListView listView = dialogView.findViewById(R.id.appPickerList);

        List<AppEntry> filtered = new ArrayList<>(apps);
        String otherPkg = (slot == 1 && selectedApp2 != null) ? selectedApp2.packageName
                : (slot == 2 && selectedApp1 != null) ? selectedApp1.packageName : null;

        ArrayAdapter<AppEntry> adapter = new ArrayAdapter<AppEntry>(this, R.layout.item_app_picker, filtered) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View row = convertView;
                if (row == null) {
                    row = LayoutInflater.from(getContext()).inflate(R.layout.item_app_picker, parent, false);
                }
                AppEntry item = getItem(position);
                if (item != null) {
                    ImageView icon = row.findViewById(R.id.itemAppIcon);
                    TextView name = row.findViewById(R.id.itemAppName);
                    TextView pkg = row.findViewById(R.id.itemAppPkg);
                    icon.setImageDrawable(loadCachedIcon(item.packageName));
                    boolean usedInOther = otherPkg != null && otherPkg.equals(item.packageName);
                    name.setText(usedInOther ? (item.label + " (selected in other slot)") : item.label);
                    pkg.setText(item.packageName);
                }
                return row;
            }
        };
        listView.setAdapter(adapter);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle(slot == 1 ? "Select App 1" : "Select App 2")
                .setView(dialogView)
                .setNegativeButton("Cancel", null)
                .create();

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                String q = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                filtered.clear();
                for (AppEntry entry : apps) {
                    if (q.isEmpty()
                            || entry.label.toLowerCase(Locale.ROOT).contains(q)
                            || entry.packageName.toLowerCase(Locale.ROOT).contains(q)) {
                        filtered.add(entry);
                    }
                }
                emptyView.setVisibility(filtered.isEmpty() ? View.VISIBLE : View.GONE);
                adapter.notifyDataSetChanged();
            }
        });

        listView.setOnItemClickListener((parent, view, pos, id) -> {
            AppEntry picked = filtered.get(pos);
            if (slot == 1) {
                selectedApp1 = picked;
                prefs.edit().putString(KEY_PKG_1, picked.packageName).apply();
            } else {
                selectedApp2 = picked;
                prefs.edit().putString(KEY_PKG_2, picked.packageName).apply();
            }
            updateAppViews();
            updateValidationAndButtons();
            dialog.dismiss();
        });

        dialog.show();
    }
}
