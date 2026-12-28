package com.example.audiorouter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

public class RoutingPlannerTest {

    private static RoutingPlanner.DeviceTarget dev(int id, int type, String addr, String label) {
        return new RoutingPlanner.DeviceTarget(id, type, addr, label);
    }

    private static RoutingPlanner.RouteEntry route(
            String pkg, String appLabel, int uid, RoutingPlanner.DeviceTarget target) {
        return new RoutingPlanner.RouteEntry(pkg, appLabel, uid, target);
    }

    @Test
    public void supportedOutputTypes_includesUsbBtSpeakerAndExcludesScoMicSubmix() {
        assertTrue(RoutingPlanner.isSupportedOutputType(RoutingPlanner.TYPE_BUILTIN_SPEAKER));
        assertTrue(RoutingPlanner.isSupportedOutputType(RoutingPlanner.TYPE_BLUETOOTH_A2DP));
        assertTrue(RoutingPlanner.isSupportedOutputType(RoutingPlanner.TYPE_USB_HEADSET));
        assertTrue(RoutingPlanner.isSupportedOutputType(RoutingPlanner.TYPE_USB_DEVICE));
        assertTrue(RoutingPlanner.isSupportedOutputType(RoutingPlanner.TYPE_BLE_HEADSET));
        assertTrue(RoutingPlanner.isSupportedOutputType(RoutingPlanner.TYPE_WIRED_HEADPHONES));

        // SCO (call mono), Built-in Mic (15), Telephony (18), Speaker Safe (24), Submix (25)
        assertFalse(RoutingPlanner.isSupportedOutputType(7));
        assertFalse(RoutingPlanner.isSupportedOutputType(15));
        assertFalse(RoutingPlanner.isSupportedOutputType(18));
        assertFalse(RoutingPlanner.isSupportedOutputType(24));
        assertFalse(RoutingPlanner.isSupportedOutputType(25));
    }

    @Test
    public void formatDeviceLabel_producesClearUnambiguousNames() {
        assertEquals("Phone Speaker",
                RoutingPlanner.formatDeviceLabel(RoutingPlanner.TYPE_BUILTIN_SPEAKER, "Pixel 7"));
        assertEquals("Phone Earpiece",
                RoutingPlanner.formatDeviceLabel(RoutingPlanner.TYPE_BUILTIN_EARPIECE, "Pixel 7"));
        assertEquals("Wired Headphones (3.5mm)",
                RoutingPlanner.formatDeviceLabel(RoutingPlanner.TYPE_WIRED_HEADPHONES, "Pixel 7"));
        assertEquals("Bluetooth — Sony WH-1000XM4",
                RoutingPlanner.formatDeviceLabel(RoutingPlanner.TYPE_BLUETOOTH_A2DP, "Sony WH-1000XM4"));
        assertEquals("USB / Type-C Headset — Apple USB-C",
                RoutingPlanner.formatDeviceLabel(RoutingPlanner.TYPE_USB_HEADSET, "Apple USB-C"));
        assertEquals("USB Audio / DAC",
                RoutingPlanner.formatDeviceLabel(RoutingPlanner.TYPE_USB_DEVICE, "USB"));
    }

    @Test
    public void disambiguateLabels_numbersIdenticalLabelsOnly() {
        List<String> out = RoutingPlanner.disambiguateLabels(Arrays.asList(
                "Phone Speaker",
                "Bluetooth — Buds",
                "Bluetooth — Buds"
        ));
        assertEquals(Arrays.asList(
                "Phone Speaker",
                "Bluetooth — Buds (#1)",
                "Bluetooth — Buds (#2)"
        ), out);
    }

    @Test
    public void validateDualSelection_acceptsTwoDifferentAppsAndIndependentOutputs() {
        RoutingPlanner.RouteEntry r1 = route(
                "com.spotify.music", "Spotify", 10201,
                dev(1, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB:CC", "Bluetooth — Sony"));
        RoutingPlanner.RouteEntry r2 = route(
                "com.google.android.youtube", "YouTube", 10202,
                dev(2, RoutingPlanner.TYPE_BUILTIN_SPEAKER, "", "Phone Speaker"));

        RoutingPlanner.ValidationResult res = RoutingPlanner.validateDualSelection(r1, r2);
        assertTrue(res.valid);
        assertFalse(res.warning);
    }

    @Test
    public void validateDualSelection_warnsWhenBothOutputsShareAnalogPath() {
        RoutingPlanner.RouteEntry r1 = route(
                "com.spotify.music", "Spotify", 10201,
                dev(1, RoutingPlanner.TYPE_BUILTIN_SPEAKER, "", "Phone Speaker"));
        RoutingPlanner.RouteEntry r2 = route(
                "com.google.android.youtube", "YouTube", 10202,
                dev(2, RoutingPlanner.TYPE_WIRED_HEADPHONES, "", "Wired Headphones (3.5mm)"));

        RoutingPlanner.ValidationResult res = RoutingPlanner.validateDualSelection(r1, r2);
        assertTrue(res.valid);
        assertTrue(res.warning);
        assertTrue(res.message.contains("share one phone audio chip"));
    }

    @Test
    public void validateDualSelection_rejectsSameAppSameUidOrSameDevice() {
        RoutingPlanner.DeviceTarget bt = dev(1, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB", "Bluetooth");
        RoutingPlanner.DeviceTarget spk = dev(2, RoutingPlanner.TYPE_BUILTIN_SPEAKER, "", "Phone Speaker");

        // Same package
        RoutingPlanner.ValidationResult samePkg = RoutingPlanner.validateDualSelection(
                route("com.app.a", "App A", 10100, bt),
                route("com.app.a", "App A", 10100, spk));
        assertFalse(samePkg.valid);

        // Shared Android UID
        RoutingPlanner.ValidationResult sameUid = RoutingPlanner.validateDualSelection(
                route("com.app.a", "App A", 10100, bt),
                route("com.app.b", "App B", 10100, spk));
        assertFalse(sameUid.valid);
        assertTrue(sameUid.message.contains("UID 10100"));

        // Same output ID
        RoutingPlanner.ValidationResult sameId = RoutingPlanner.validateDualSelection(
                route("com.app.a", "App A", 10100, bt),
                route("com.app.b", "App B", 10101, bt));
        assertFalse(sameId.valid);

        // Same (type, address) even with different transient ID
        RoutingPlanner.DeviceTarget btAltId = dev(99, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB", "Bluetooth");
        RoutingPlanner.ValidationResult sameTypeAddr = RoutingPlanner.validateDualSelection(
                route("com.app.a", "App A", 10100, bt),
                route("com.app.b", "App B", 10101, btAltId));
        assertFalse(sameTypeAddr.valid);
    }

    @Test
    public void validateDualSelection_supportsSingleRouteModeWhenSecondIsNull() {
        RoutingPlanner.RouteEntry r1 = route(
                "com.spotify.music", "Spotify", 10201,
                dev(1, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB", "Bluetooth"));

        RoutingPlanner.ValidationResult res = RoutingPlanner.validateDualSelection(r1, null);
        assertTrue(res.valid);
        assertFalse(res.warning);
    }

    @Test
    public void groupByDevice_keepsDistinctDevicesSeparateAndMergesDuplicateDeviceMixes() {
        RoutingPlanner.DeviceTarget bt = dev(1, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB", "Bluetooth");
        RoutingPlanner.DeviceTarget spk = dev(2, RoutingPlanner.TYPE_BUILTIN_SPEAKER, "", "Phone Speaker");

        List<RoutingPlanner.DeviceMixGroup> separate = RoutingPlanner.groupByDevice(Arrays.asList(
                route("com.app.a", "App A", 10101, bt),
                route("com.app.b", "App B", 10102, spk)
        ));
        assertEquals(2, separate.size());
        assertEquals(1, separate.get(0).entries.size());
        assertEquals(1, separate.get(1).entries.size());
        assertEquals(10101, separate.get(0).entries.get(0).uid);
        assertEquals(10102, separate.get(1).entries.get(0).uid);

        // Defensive grouping if duplicate (type, address) targets or duplicate UIDs arrive
        RoutingPlanner.DeviceTarget btSameAddr = dev(8, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB", "BT");
        List<RoutingPlanner.DeviceMixGroup> merged = RoutingPlanner.groupByDevice(Arrays.asList(
                route("com.app.a", "App A", 10101, bt),
                route("com.app.a.dup", "App A", 10101, bt),
                route("com.app.b", "App B", 10102, btSameAddr)
        ));
        assertEquals(1, merged.size());
        assertEquals(2, merged.get(0).entries.size());

        assertEquals(0, RoutingPlanner.groupByDevice(Collections.emptyList()).size());
    }

    @Test
    public void xposedConfig_roundTripsActiveAndStopsCleanly() {
        RoutingPlanner.DeviceTarget bt = dev(12, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB:CC|1\\2", "BT");
        RoutingPlanner.DeviceTarget spk = dev(3, RoutingPlanner.TYPE_BUILTIN_SPEAKER, "", "Speaker");
        List<RoutingPlanner.RouteEntry> entries = Arrays.asList(
                route("com.spotify.music", "Spotify", 10201, bt),
                route("com.google.android.youtube", "YouTube", 10202, spk)
        );

        String serialized = RoutingPlanner.serializeXposedConfig(
                true, RoutingPlanner.EngineMode.HYBRID, entries, true, false, 998877L);
        RoutingPlanner.XposedConfig parsed = RoutingPlanner.parseXposedConfig(serialized);
        assertTrue(parsed.active);
        assertEquals(RoutingPlanner.EngineMode.HYBRID, parsed.engineMode);
        assertEquals(998877L, parsed.timestampMs);
        assertEquals(2, parsed.rules.size());

        RoutingPlanner.XposedRouteRule r1 = parsed.findRule("com.spotify.music");
        assertEquals(12, r1.deviceId);
        assertEquals(RoutingPlanner.TYPE_BLUETOOTH_A2DP, r1.deviceType);
        assertEquals("AA:BB:CC|1\\2", r1.deviceAddress);
        assertTrue(r1.disableOffload);
        assertFalse(r1.forceUsageGame);

        // ROOT_POLICY_ONLY drops LSPosed rules cleanly
        String rootOnly = RoutingPlanner.serializeXposedConfig(
                true, RoutingPlanner.EngineMode.ROOT_POLICY_ONLY, entries, true, true, 123L);
        RoutingPlanner.XposedConfig parsedRoot = RoutingPlanner.parseXposedConfig(rootOnly);
        assertTrue(parsedRoot.active);
        assertEquals(RoutingPlanner.EngineMode.ROOT_POLICY_ONLY, parsedRoot.engineMode);
        assertEquals(0, parsedRoot.rules.size());

        // Inactive state disables lookup even if stale lines existed
        RoutingPlanner.XposedConfig stopped = RoutingPlanner.parseXposedConfig(
                RoutingPlanner.serializeXposedConfig(false, RoutingPlanner.EngineMode.LSP_ONLY, entries, true, false, 456L));
        assertFalse(stopped.active);
        assertEquals(null, stopped.findRule("com.spotify.music"));
    }

    @Test
    public void daemonApplyCommand_roundTripsAddressesAndUids() {
        RoutingPlanner.DeviceTarget bt = dev(12, RoutingPlanner.TYPE_BLUETOOTH_A2DP, "AA:BB:CC:DD:EE:FF", "BT");
        RoutingPlanner.DeviceTarget usb = dev(15, RoutingPlanner.TYPE_USB_HEADSET, "card=1;device=0;", "USB");
        List<RoutingPlanner.RouteEntry> entries = Arrays.asList(
                route("com.spotify.music", "Spotify", 10201, bt),
                route("com.google.android.youtube", "YouTube", 10202, usb)
        );
        String cmd = RoutingPlanner.buildDaemonApplyCommand(entries);
        List<RoutingPlanner.DaemonMixTarget> parsed = RoutingPlanner.parseDaemonApplyCommand(cmd);
        assertEquals(2, parsed.size());
        assertEquals(RoutingPlanner.TYPE_BLUETOOTH_A2DP, parsed.get(0).deviceType);
        assertEquals("AA:BB:CC:DD:EE:FF", parsed.get(0).deviceAddress);
        assertEquals(Collections.singletonList(10201), parsed.get(0).uids);
        assertEquals(RoutingPlanner.TYPE_USB_HEADSET, parsed.get(1).deviceType);
        assertEquals("card=1;device=0;", parsed.get(1).deviceAddress);
        assertEquals(Collections.singletonList(10202), parsed.get(1).uids);
        assertEquals(0, RoutingPlanner.parseDaemonApplyCommand(RoutingPlanner.buildDaemonApplyCommand(Collections.emptyList())).size());
    }

    @Test
    public void engineMode_fromIdDefaultsSafelyToHybrid() {
        assertEquals(RoutingPlanner.EngineMode.LSP_ONLY, RoutingPlanner.EngineMode.fromId("lsp_only"));
        assertEquals(RoutingPlanner.EngineMode.ROOT_POLICY_ONLY, RoutingPlanner.EngineMode.fromId("ROOT_POLICY_ONLY"));
        assertEquals(RoutingPlanner.EngineMode.HYBRID, RoutingPlanner.EngineMode.fromId("unknown_mode"));
        assertEquals(RoutingPlanner.EngineMode.HYBRID, RoutingPlanner.EngineMode.fromId(null));
    }
}
