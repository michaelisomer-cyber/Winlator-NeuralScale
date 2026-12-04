package com.winlator.cmod.core;

import android.content.Context;
import android.os.Process;
import android.util.Log;

import com.winlator.cmod.container.Container;
import com.winlator.cmod.container.Shortcut;
import com.winlator.cmod.xenvironment.ImageFs;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Safe Root FUSE Storage Bypass Manager for faster game loading & open-world asset streaming.
 *
 * LOCKED-BOOTLOADER SAFETY CONTRACT:
 *  - 100% runtime / RAM-only; NEVER touches /system, /vendor, /odm, /product, /boot,
 *    /init_boot, /vbmeta, /persist, or any block device.
 *  - Executes via librootlaunch.so inside a private mount namespace (unshare(CLONE_NEWNS) +
 *    MS_PRIVATE) so bind mounts vanish automatically on exit or crash (zero rm -rf risk).
 *  - Permanently drops privileges back to Winlator's app UID before execve().
 *  - Gracefully falls back to standard non-root launch if temp-root is not active after reboot.
 */
public final class RootPerfManager {
    private static final String TAG = "RootPerfManager";

    public static final String EXTRA_FUSE_BYPASS    = "rootPerfFuseBypass";
    public static final String EXTRA_FUSE_READ_ONLY = "rootPerfFuseReadOnly";

    public static final class Config {
        public final boolean fuseBypass;
        public final boolean fuseReadOnly;

        public Config(boolean fuseBypass, boolean fuseReadOnly) {
            this.fuseBypass = fuseBypass;
            this.fuseReadOnly = fuseReadOnly;
        }

        public boolean needsRootLauncher() {
            return fuseBypass;
        }
    }

    public static final class LaunchHandle {
        public final int processPid;
        public final File statusFile;

        public LaunchHandle(int processPid, File statusFile) {
            this.processPid = processPid;
            this.statusFile = statusFile;
        }

        public int readGuestPid() {
            if (statusFile == null || !statusFile.isFile()) return -1;
            String text = FileUtils.readString(statusFile);
            if (text == null || text.isEmpty()) return -1;
            for (String line : text.split("\n")) {
                if (line.startsWith("pid=")) {
                    try {
                        return Integer.parseInt(line.substring(4).trim());
                    } catch (NumberFormatException ignored) {}
                }
            }
            return -1;
        }

        public void cleanup() {
            if (statusFile != null && statusFile.exists()) {
                try { statusFile.delete(); } catch (Throwable ignored) {}
            }
        }
    }

    private RootPerfManager() {}

    private static boolean resolveBoolFlag(Container container, Shortcut shortcut, String key, boolean defVal) {
        if (shortcut != null) {
            String sv = shortcut.getExtra(key, null);
            if (sv != null && !sv.isEmpty()) {
                return "1".equals(sv) || "true".equalsIgnoreCase(sv);
            }
        }
        if (container != null) {
            String cv = container.getExtra(key, null);
            if (cv != null && !cv.isEmpty()) {
                return "1".equals(cv) || "true".equalsIgnoreCase(cv);
            }
        }
        return defVal;
    }

    public static Config resolveConfig(Container container, Shortcut shortcut) {
        return new Config(
                resolveBoolFlag(container, shortcut, EXTRA_FUSE_BYPASS, false),
                resolveBoolFlag(container, shortcut, EXTRA_FUSE_READ_ONLY, false)
        );
    }

    /**
     * Strictly allowlists storage paths eligible for private-namespace FUSE bypass.
     * Only paths at or beneath /storage/emulated/0 or /sdcard (with no traversal segments)
     * are accepted. Paths under /data, /system, /vendor, or /storage/emulated/0/Android
     * are never included.
     */
    public static List<String> collectSafeFuseBindPaths(String[] bindingPaths) {
        if (bindingPaths == null || bindingPaths.length == 0) return Collections.emptyList();
        Set<String> normalized = new LinkedHashSet<>();
        for (String raw : bindingPaths) {
            String norm = normalizeSafeStoragePath(raw);
            if (norm != null) {
                normalized.add(norm);
            }
        }
        if (normalized.isEmpty()) return Collections.emptyList();

        List<String> sorted = new ArrayList<>(normalized);
        sorted.sort(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()));

        List<String> collapsed = new ArrayList<>();
        for (String candidate : sorted) {
            boolean covered = false;
            for (String parent : collapsed) {
                if (candidate.equals(parent) || candidate.startsWith(parent + "/")) {
                    covered = true;
                    break;
                }
            }
            if (!covered) collapsed.add(candidate);
        }
        return collapsed;
    }

    public static String normalizeSafeStoragePath(String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || !trimmed.startsWith("/")) return null;
        if (containsDotDotSegment(trimmed)) return null;

        String rel;
        if (trimmed.equals("/storage/emulated/0")) {
            rel = "";
        } else if (trimmed.startsWith("/storage/emulated/0/")) {
            rel = trimmed.substring("/storage/emulated/0".length());
        } else if (trimmed.equals("/sdcard")) {
            rel = "";
        } else if (trimmed.startsWith("/sdcard/")) {
            rel = trimmed.substring("/sdcard".length());
        } else {
            return null;
        }

        StringBuilder sb = new StringBuilder("/storage/emulated/0");
        boolean prevSlash = false;
        for (int i = 0; i < rel.length(); i++) {
            char c = rel.charAt(i);
            if (c == '/') {
                if (!prevSlash) sb.append(c);
                prevSlash = true;
            } else {
                sb.append(c);
                prevSlash = false;
            }
        }
        while (sb.length() > 1 && sb.charAt(sb.length() - 1) == '/') {
            sb.setLength(sb.length() - 1);
        }
        String result = sb.toString();

        if (result.equals("/storage/emulated/0/Android")
                || result.startsWith("/storage/emulated/0/Android/")) {
            return null;
        }
        return result;
    }

    private static boolean containsDotDotSegment(String path) {
        String[] parts = path.split("/");
        for (String p : parts) {
            if ("..".equals(p)) return true;
        }
        return false;
    }

    public static byte[] buildLaunchSpecBytes(
            int appUid,
            int appGid,
            String workDir,
            String statusPath,
            boolean fuseReadOnly,
            List<String> safeBindPaths,
            String[] argv,
            List<String> envList) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        writeCString(out, "WLR1");
        writeCString(out, "UID=" + appUid);
        writeCString(out, "GID=" + appGid);
        if (workDir != null && !workDir.isEmpty()) {
            writeCString(out, "WORKDIR=" + workDir);
        }
        if (statusPath != null && !statusPath.isEmpty()) {
            writeCString(out, "STATUS=" + statusPath);
        }
        writeCString(out, "FUSE_RO=" + (fuseReadOnly ? "1" : "0"));
        if (safeBindPaths != null) {
            for (String p : safeBindPaths) {
                writeCString(out, "BIND=" + p);
            }
        }
        writeCString(out, "END_HDR");

        int argc = argv != null ? argv.length : 0;
        writeCString(out, "ARGC=" + argc);
        if (argv != null) {
            for (String a : argv) {
                writeCString(out, a != null ? a : "");
            }
        }

        int envc = envList != null ? envList.size() : 0;
        writeCString(out, "ENVC=" + envc);
        if (envList != null) {
            for (String e : envList) {
                writeCString(out, e != null ? e : "");
            }
        }
        return out.toByteArray();
    }

    private static void writeCString(ByteArrayOutputStream out, String s) throws IOException {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        out.write(bytes);
        out.write(0);
    }

    public static List<String> buildEffectiveEnvList(String[] envp) {
        Map<String, String> merged = new LinkedHashMap<>(System.getenv());
        if (envp != null) {
            for (String entry : envp) {
                if (entry == null) continue;
                int eq = entry.indexOf('=');
                if (eq > 0) {
                    merged.put(entry.substring(0, eq), entry.substring(eq + 1));
                }
            }
        }
        List<String> list = new ArrayList<>(merged.size());
        for (Map.Entry<String, String> e : merged.entrySet()) {
            list.add(e.getKey() + "=" + (e.getValue() != null ? e.getValue() : ""));
        }
        return list;
    }

    private static String shellSingleQuote(String s) {
        return "'" + s.replace("'", "'\"'\"'") + "'";
    }

    /**
     * Attempts to launch the guest command via librootlaunch.so under su with private mount
     * namespace FUSE bypass, permanently dropping back to appUid before execve().
     * Returns null if root isn't active or preconditions aren't met so the caller seamlessly
     * falls back to normal non-root ProcessHelper.exec().
     */
    public static LaunchHandle tryExecWithRootLaunch(
            Context context,
            ImageFs imageFs,
            Config config,
            String[] bindingPaths,
            String command,
            String[] envp,
            File workingDir,
            Callback<Integer> terminationCallback) {
        if (context == null || imageFs == null || config == null || !config.needsRootLauncher()) {
            return null;
        }
        if (!RootThermalManager.isRootConfirmedByUser(context)) {
            Log.i(TAG, "FUSE bypass configured but root not confirmed by user; using standard launch");
            return null;
        }

        String nativeLibDir = context.getApplicationInfo().nativeLibraryDir;
        File helper = new File(nativeLibDir, "librootlaunch.so");
        if (!helper.isFile()) {
            Log.w(TAG, "librootlaunch.so missing in " + nativeLibDir + "; falling back to standard launch");
            return null;
        }

        List<String> safeBinds = collectSafeFuseBindPaths(bindingPaths);
        if (safeBinds.isEmpty()) {
            Log.i(TAG, "No eligible /storage/emulated/0 drives for FUSE bypass; using standard launch");
            return null;
        }

        RootThermalManager.RootProbeResult probe = RootThermalManager.probeRoot(context);
        if (!probe.granted) {
            Log.w(TAG, "Root currently unavailable (" + probe.detail + "); gracefully falling back to standard launch");
            return null;
        }

        int appUid = Process.myUid();
        int appGid = appUid;
        if (appUid < 10000) {
            Log.w(TAG, "Unexpected appUid=" + appUid + "; skipping rootlaunch");
            return null;
        }

        File tmpDir = imageFs.getTmpDir();
        if (!tmpDir.isDirectory()) tmpDir.mkdirs();

        long stamp = System.nanoTime();
        File specFile = new File(tmpDir, "wl_rl_" + Process.myPid() + "_" + stamp + ".spec");
        File statusFile = new File(tmpDir, "wl_rl_" + Process.myPid() + "_" + stamp + ".status");

        try {
            String[] argv = ProcessHelper.splitCommand(command);
            if (argv.length == 0) return null;

            List<String> envList = buildEffectiveEnvList(envp);
            byte[] specBytes = buildLaunchSpecBytes(
                    appUid,
                    appGid,
                    workingDir != null ? workingDir.getAbsolutePath() : "",
                    statusFile.getAbsolutePath(),
                    config.fuseReadOnly,
                    safeBinds,
                    argv,
                    envList);

            try (FileOutputStream fos = new FileOutputStream(specFile)) {
                fos.write(specBytes);
                fos.getFD().sync();
            }
            FileUtils.chmod(specFile, 0600);

            String helperCmd = shellSingleQuote(helper.getAbsolutePath())
                    + " " + shellSingleQuote(specFile.getAbsolutePath())
                    + " " + appUid;
            String[] suCmd = new String[] { probe.suPath, "-c", helperCmd };

            Log.i(TAG, String.format(Locale.ENGLISH,
                    "Launching via librootlaunch.so (su=%s, fuseBypass=%d drives%s)",
                    probe.suPath,
                    safeBinds.size(),
                    config.fuseReadOnly ? " RO" : ""));

            int pid = ProcessHelper.exec(suCmd, null, workingDir, status -> {
                if (specFile.exists()) {
                    try { specFile.delete(); } catch (Throwable ignored) {}
                }
                if (terminationCallback != null) terminationCallback.call(status);
            });
            EnvironmentManager.setEnvVars(envp);

            if (pid <= 0) {
                specFile.delete();
                statusFile.delete();
                return null;
            }
            return new LaunchHandle(pid, statusFile);
        } catch (Throwable t) {
            Log.w(TAG, "Failed preparing librootlaunch.so launch: " + t.getMessage() + "; falling back");
            if (specFile.exists()) specFile.delete();
            if (statusFile.exists()) statusFile.delete();
            return null;
        }
    }
}
