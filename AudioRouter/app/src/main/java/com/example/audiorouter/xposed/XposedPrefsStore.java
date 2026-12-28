package com.example.audiorouter.xposed;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import com.example.audiorouter.RootShellHelper;

/**
 * Shares live routing rules from AudioRouter to hooked target apps via LSPosed New XSharedPreferences
 * (MODE_WORLD_READABLE enabled via `xposedsharedprefs=true`) plus a root-owned world-readable fallback file.
 */
public final class XposedPrefsStore {
    public static final String PREFS_NAME = "audiorouter_xposed";
    public static final String KEY_CONFIG = "rules_v1";

    private XposedPrefsStore() {}

    @SuppressWarnings("deprecation")
    @SuppressLint("WorldReadableFiles")
    public static boolean isXSharedPrefsSupported(Context ctx) {
        if (ctx == null) return false;
        try {
            ctx.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE);
            return true;
        } catch (SecurityException e) {
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isLspActive(Context ctx) {
        return XposedStatus.isSelfHooked() || isXSharedPrefsSupported(ctx);
    }

    /**
     * Persists active rules for hooked target processes.
     * Note: Uses ONLY MODE_WORLD_READABLE (when LSPosed enables it) so Android/LSPosed permissions
     * on `audiorouter_xposed.xml` are never overwritten back to private.
     */
    @SuppressWarnings("deprecation")
    @SuppressLint("WorldReadableFiles")
    public static boolean publishRules(Context ctx, String serializedConfig, boolean rootAvailable) {
        boolean sharedOk = false;
        if (ctx != null) {
            try {
                SharedPreferences prefs = ctx.getSharedPreferences(
                        PREFS_NAME, Context.MODE_WORLD_READABLE);
                sharedOk = prefs.edit().putString(KEY_CONFIG, serializedConfig).commit();
            } catch (SecurityException ignored) {
                // Expected when LSPosed module is disabled for this app.
            } catch (Throwable ignored) {}
        }
        boolean rootOk = false;
        if (rootAvailable) {
            rootOk = RootShellHelper.writeXposedFallbackConfig(serializedConfig);
        }
        return sharedOk || rootOk;
    }
}
