package com.example.audiorouter;

import android.content.Context;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Manages KernelSU / Magisk root shell probes, syncing world-readable LSPosed rules,
 * and a persistent UID-0 {@link RootRouteDaemon} session over `su`.
 */
public final class RootShellHelper {
    public static final String XPOSED_FALLBACK_CONF_PATH = "/data/local/tmp/audiorouter_xposed.conf";

    private static final Object SESSION_LOCK = new Object();
    private static final ExecutorService IO_EXEC = Executors.newCachedThreadPool();

    private static Process daemonProc;
    private static BufferedWriter daemonIn;
    private static BufferedReader daemonOut;
    private static volatile String lastStderrLine = "";

    private RootShellHelper() {}

    public static final class RootStatus {
        public final boolean granted;
        public final String summary;

        public RootStatus(boolean granted, String summary) {
            this.granted = granted;
            this.summary = summary;
        }
    }

    public static final class CommandResult {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        public CommandResult(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }

        public boolean ok() {
            return exitCode == 0;
        }
    }

    public static RootStatus probeRoot() {
        CommandResult res = runSuCommand("id", 4000);
        if (res.ok() && res.stdout.contains("uid=0")) {
            return new RootStatus(true, res.stdout.trim());
        }
        String err = !res.stderr.isEmpty() ? res.stderr.trim() : res.stdout.trim();
        if (err.isEmpty()) {
            err = "su returned exit code " + res.exitCode;
        }
        return new RootStatus(false, err);
    }

    public static CommandResult runSuCommand(String shellCommand, long timeoutMs) {
        return runSuWithStdin(shellCommand, null, timeoutMs);
    }

    public static CommandResult runSuWithStdin(String shellCommand, String stdinText, long timeoutMs) {
        Process proc = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("su", "-c", shellCommand);
            proc = pb.start();
            if (stdinText != null) {
                try (BufferedWriter w = new BufferedWriter(
                        new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8))) {
                    w.write(stdinText);
                    w.flush();
                }
            } else {
                proc.getOutputStream().close();
            }

            final Process pRef = proc;
            Future<String> outF = IO_EXEC.submit(() -> readAll(pRef.getInputStream()));
            Future<String> errF = IO_EXEC.submit(() -> readAll(pRef.getErrorStream()));

            boolean finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new CommandResult(-1, "", "Command timed out after " + timeoutMs + "ms");
            }
            String out = safeFuture(outF);
            String err = safeFuture(errF);
            return new CommandResult(proc.exitValue(), out, err);
        } catch (Throwable t) {
            if (proc != null) proc.destroyForcibly();
            return new CommandResult(-1, "", t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName());
        }
    }

    /**
     * Writes serialized Xposed rules to a world-readable root-owned file as a fallback for ROMs
     * where XSharedPreferences is blocked by SELinux or LSPosed daemon scope edge cases.
     */
    public static boolean writeXposedFallbackConfig(String configText) {
        String cmd = "umask 022; cat > " + XPOSED_FALLBACK_CONF_PATH
                + " && chmod 0644 " + XPOSED_FALLBACK_CONF_PATH;
        CommandResult res = runSuWithStdin(cmd, configText != null ? configText : "", 3500);
        return res.ok();
    }

    public static String daemonApply(Context ctx, List<RoutingPlanner.RouteEntry> entries) {
        String cmd = RoutingPlanner.buildDaemonApplyCommand(entries);
        return sendDaemonCommand(ctx, cmd, 5000);
    }

    public static String daemonStop() {
        synchronized (SESSION_LOCK) {
            if (daemonProc == null || !daemonProc.isAlive()) {
                closeDaemonLocked();
                return "OK STOPPED";
            }
            String res = sendLineLocked("STOP", 3000);
            if (res == null || !res.startsWith("OK")) {
                closeDaemonLocked();
                return "OK STOPPED";
            }
            return res;
        }
    }

    public static void destroyDaemon() {
        synchronized (SESSION_LOCK) {
            if (daemonProc != null && daemonProc.isAlive()) {
                try {
                    if (daemonIn != null) {
                        daemonIn.write("EXIT\n");
                        daemonIn.flush();
                    }
                } catch (Throwable ignored) {}
            }
            closeDaemonLocked();
        }
    }

    public static String daemonSetMultiFocus(Context ctx, boolean enabled) {
        return sendDaemonCommand(ctx, "MULTIFOCUS " + (enabled ? "1" : "0"), 3500);
    }

    public static String sendDaemonCommand(Context ctx, String cmd, long timeoutMs) {
        synchronized (SESSION_LOCK) {
            String ensured = ensureDaemonLocked(ctx);
            if (ensured != null) {
                return "ERR " + ensured;
            }
            String resp = sendLineLocked(cmd, timeoutMs);
            if (resp != null) {
                return resp;
            }
            // Retry once cleanly in case the daemon had just died.
            closeDaemonLocked();
            String retryEnsure = ensureDaemonLocked(ctx);
            if (retryEnsure != null) {
                return "ERR " + retryEnsure;
            }
            String retryResp = sendLineLocked(cmd, timeoutMs);
            return retryResp != null ? retryResp : ("ERR Root daemon unresponsive (" + lastStderrLine + ")");
        }
    }

    private static String ensureDaemonLocked(Context ctx) {
        if (daemonProc != null && daemonProc.isAlive()) {
            String pong = sendLineLocked("PING", 1500);
            if (pong != null && pong.startsWith("OK PONG")) {
                return null;
            }
            closeDaemonLocked();
        }

        if (ctx == null) {
            return "Context required to locate APK classpath";
        }
        String apkPath = ctx.getApplicationInfo().sourceDir;
        if (apkPath == null || apkPath.isEmpty()) {
            return "APK path missing";
        }

        try {
            lastStderrLine = "";
            String shellCmd = "exec env CLASSPATH=" + shellQuote(apkPath)
                    + " /system/bin/app_process /system/bin " + RootRouteDaemon.class.getName();
            ProcessBuilder pb = new ProcessBuilder("su", "-c", shellCmd);
            daemonProc = pb.start();
            daemonIn = new BufferedWriter(new OutputStreamWriter(
                    daemonProc.getOutputStream(), StandardCharsets.UTF_8));
            daemonOut = new BufferedReader(new InputStreamReader(
                    daemonProc.getInputStream(), StandardCharsets.UTF_8));

            final InputStream errStream = daemonProc.getErrorStream();
            Thread errGobbler = new Thread(() -> {
                try (BufferedReader er = new BufferedReader(
                        new InputStreamReader(errStream, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = er.readLine()) != null) {
                        if (!line.trim().isEmpty()) {
                            lastStderrLine = line.trim();
                        }
                    }
                } catch (Throwable ignored) {}
            }, "ar-daemon-stderr");
            errGobbler.setDaemon(true);
            errGobbler.start();

            String pong = sendLineLocked("PING", 4000);
            if (pong == null || !pong.startsWith("OK PONG")) {
                closeDaemonLocked();
                String extra = !lastStderrLine.isEmpty() ? (" (" + lastStderrLine + ")") : "";
                return "Could not start RootRouteDaemon via su" + extra;
            }
            return null;
        } catch (Throwable t) {
            closeDaemonLocked();
            return t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
        }
    }

    private static String sendLineLocked(String line, long timeoutMs) {
        if (daemonIn == null || daemonOut == null || daemonProc == null || !daemonProc.isAlive()) {
            return null;
        }
        try {
            daemonIn.write(line);
            daemonIn.write('\n');
            daemonIn.flush();

            final BufferedReader outRef = daemonOut;
            Future<String> lineFuture = IO_EXEC.submit(new Callable<String>() {
                @Override
                public String call() throws Exception {
                    return outRef.readLine();
                }
            });
            return lineFuture.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void closeDaemonLocked() {
        try { if (daemonIn != null) daemonIn.close(); } catch (Throwable ignored) {}
        try { if (daemonOut != null) daemonOut.close(); } catch (Throwable ignored) {}
        if (daemonProc != null) {
            try { daemonProc.destroyForcibly(); } catch (Throwable ignored) {}
        }
        daemonIn = null;
        daemonOut = null;
        daemonProc = null;
    }

    public static String collectAudioDiagnostics(Context ctx, String appSummary, String lspConfig) {
        StringBuilder sb = new StringBuilder();
        String ver = "unknown";
        String apkPath = "";
        try {
            ver = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
            apkPath = ctx.getApplicationInfo().sourceDir;
        } catch (Throwable ignored) {}
        sb.append("=== AudioRouter v").append(ver).append(" Diagnostics ===\n");
        sb.append("APK Path: ").append(apkPath).append('\n');
        sb.append("Priv-App MODIFY_AUDIO_ROUTING: ").append(AudioSystemHelper.hasRoutingPermission(ctx)).append('\n');
        RootStatus root = probeRoot();
        sb.append("Root (su): ").append(root.granted).append(" (").append(root.summary).append(")\n");
        if (appSummary != null && !appSummary.isEmpty()) {
            sb.append("Service Status:\n").append(appSummary).append('\n');
        }
        if (lspConfig != null && !lspConfig.isEmpty()) {
            sb.append("\n--- Xposed Config ---\n").append(lspConfig.trim()).append('\n');
        }
        if (root.granted) {
            CommandResult policyDump = runSuCommand(
                    "dumpsys media.audio_policy | grep -E 'Mix |device type|device address|RULE_|Uid|Affinity|Output ' -C 1 | head -n 90",
                    5000);
            sb.append("\n--- dumpsys media.audio_policy (mixes & outputs) ---\n");
            sb.append(policyDump.stdout.isEmpty() ? "(none / empty)\n" : policyDump.stdout);

            CommandResult audioDump = runSuCommand(
                    "dumpsys audio | grep -E 'AudioPlaybackConfiguration|Player piid|u/pid|deviceId|multi_audio_focus' | head -n 60",
                    5000);
            sb.append("\n--- dumpsys audio (players & focus) ---\n");
            sb.append(audioDump.stdout.isEmpty() ? "(none / empty)\n" : audioDump.stdout);
        } else {
            sb.append("\n(Grant root in KernelSU Manager to capture dumpsys media.audio_policy)\n");
        }
        return sb.toString();
    }

    private static String shellQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    private static String readAll(InputStream is) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
        } catch (Throwable ignored) {}
        return sb.toString();
    }

    private static String safeFuture(Future<String> f) {
        try {
            return f.get(1000, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            return "";
        }
    }
}
