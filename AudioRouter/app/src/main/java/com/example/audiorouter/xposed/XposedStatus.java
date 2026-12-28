package com.example.audiorouter.xposed;

/**
 * Self-hook marker checked by AudioRouter UI to report whether LSPosed has loaded this module.
 */
public final class XposedStatus {
    private XposedStatus() {}

    public static boolean isSelfHooked() {
        return false;
    }
}
