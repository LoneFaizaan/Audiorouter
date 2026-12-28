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
}
