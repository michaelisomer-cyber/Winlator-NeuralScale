package com.winlator.cmod.core;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Universal, 100% RAM-only Root Thermal & Power Balancer for Android gaming.
 *
 * SAFETY GUARANTEES (Locked-Bootloader Safe / Zero Brick Risk):
 *  - Writes ONLY to volatile kernel RAM paths strictly allowlisted under:
 *      /sys/devices/system/cpu/cpufreq/
 *      /sys/class/kgsl/kgsl-3d0/
 *      /sys/class/devfreq/
 *      /sys/class/power_supply/
 *      /sys/class/oplus_chg/
 *      /proc/sys/walt/
 *  - NEVER mounts partitions R/W, NEVER modifies /system, /vendor, /odm, /boot, /dtbo,
 *    /dev/block, /persist, or disables Qualcomm hardware silicon shutdown.
 *  - Saves original value of every touched sysfs node and restores 100% on stop() / JVM exit.
 *
 * CONTROL MECHANISM (NVIDIA GPU Boost / Steam Deck style):
 *  1. Auto-discovers CPU clusters (Prime + Perf + Little), GPU (Adreno KGSL or Mali devfreq),
 *     CPU/GPU/NPU thermal zones, cooling devices, WALT scheduler, and bypass charging node.
 *  2. Self-calibrates each device's real hardware/OEM thermal cliff live (watches cooling_device
 *     cur_state, external scaling_max_freq clamps, thermal_pwrlevel > 0, and LMH cur_freq drops)
 *     and rides smoothly at `learned_cliff - 3°C` (1 single OPP step at a time).
 *  3. Per-rail bottleneck balancing: trims CPU Prime first when GPU-bound, trims GPU first when
 *     CPU-bound, and recovers immediately with zero OEM sticky hysteresis.
 *  4. Anti-Sticky Release: clears latched OEM GPU thermal_pwrlevel / CPU caps once temps drop
 *     safely below target, with a hard safety ceiling (44.8°C battery / 98°C die).
 */
public final class RootThermalBalancer {
    private static final String TAG = "RootThermalBalancer";
    private static final String SENTINEL = "__WL_RT_EOF__";

    // Hard safety guardrails — NEVER bypassed (100% RAM-only; hardware thermal trips remain untouched)
    private static final float HARD_BATT_LIMIT_C = 44.8f;
    private static final int HARD_CPU_LIMIT_C = 99;
    private static final int HARD_GPU_LIMIT_C = 97;

    private static final String[] ALLOWED_WRITE_PREFIXES = {
            "/sys/devices/system/cpu/cpufreq/",
            "/sys/class/kgsl/kgsl-3d0/",
            "/sys/class/devfreq/",
            "/sys/class/power_supply/",
            "/sys/class/oplus_chg/",
            "/proc/sys/walt/"
    };

    public static final class LiveStatus {
        public final boolean active;
        public final boolean rootAvailable;
        public final String mode;
        public final String stateLabel;

        public final int cpuPrimeTempC;
        public final int cpuPerfTempC;
        public final int gpuTempC;
        public final int npuTempC;
        public final float battTempC;
        public final float powerWatts;

        public final int primeLoadPct;
        public final int perfLoadPct;
        public final int gpuBusyPct;

        public final int primeCurMhz;
        public final int primeCapMhz;
        public final int primeMaxMhz;
        public final int gpuCurMhz;
        public final int gpuCapMhz;
        public final int gpuMaxMhz;

        public final int effectiveCpuTargetC;
        public final float effectiveBattTargetC;
        public final int learnedCpuCliffC;
        public final int learnedGpuCliffC;
        public final float learnedBattCliffC;

        public final boolean bypassChargingActive;
        public final boolean waltActive;
        public final int antiStickyReleases;

        public LiveStatus(boolean active, boolean rootAvailable, String mode, String stateLabel,
                          int cpuPrimeTempC, int cpuPerfTempC, int gpuTempC, int npuTempC,
                          float battTempC, float powerWatts,
                          int primeLoadPct, int perfLoadPct, int gpuBusyPct,
                          int primeCurMhz, int primeCapMhz, int primeMaxMhz,
                          int gpuCurMhz, int gpuCapMhz, int gpuMaxMhz,
                          int effectiveCpuTargetC, float effectiveBattTargetC,
                          int learnedCpuCliffC, int learnedGpuCliffC, float learnedBattCliffC,
                          boolean bypassChargingActive, boolean waltActive, int antiStickyReleases) {
            this.active = active;
            this.rootAvailable = rootAvailable;
            this.mode = mode;
            this.stateLabel = stateLabel;
            this.cpuPrimeTempC = cpuPrimeTempC;
            this.cpuPerfTempC = cpuPerfTempC;
            this.gpuTempC = gpuTempC;
            this.npuTempC = npuTempC;
            this.battTempC = battTempC;
            this.powerWatts = powerWatts;
            this.primeLoadPct = primeLoadPct;
            this.perfLoadPct = perfLoadPct;
            this.gpuBusyPct = gpuBusyPct;
            this.primeCurMhz = primeCurMhz;
            this.primeCapMhz = primeCapMhz;
            this.primeMaxMhz = primeMaxMhz;
            this.gpuCurMhz = gpuCurMhz;
            this.gpuCapMhz = gpuCapMhz;
            this.gpuMaxMhz = gpuMaxMhz;
            this.effectiveCpuTargetC = effectiveCpuTargetC;
            this.effectiveBattTargetC = effectiveBattTargetC;
            this.learnedCpuCliffC = learnedCpuCliffC;
            this.learnedGpuCliffC = learnedGpuCliffC;
            this.learnedBattCliffC = learnedBattCliffC;
            this.bypassChargingActive = bypassChargingActive;
            this.waltActive = waltActive;
            this.antiStickyReleases = antiStickyReleases;
        }

        public static LiveStatus inactive(String mode, boolean rootAvailable, String label) {
            return new LiveStatus(false, rootAvailable, mode, label,
                    0, 0, 0, 0, 0f, 0f,
                    0, 0, 0,
                    0, 0, 0, 0, 0, 0,
                    0, 0f, 0, 0, 0f,
                    false, false, 0);
        }
    }

    private static final class CpuCluster {
        String policyPath;
        int[] cpus;
        long[] freqsKhz; // sorted ascending
        long origMaxKhz;
        int currentCapIdx; // index in freqsKhz
        boolean hasWaltHispeedLoad;
        boolean hasWaltHispeedFreq;
        long origWaltHispeedFreqKhz;
    }

    public static final class GameTelemetry {
        public final float fps;
        public final boolean npuActive;
        public final String npuBackend;
        public final String npuSync;
        public final float npuHtpMs;
        public final float npuGpuMs;
        public final long npuDispatches;
        public final String renderRes;
        public final String outputRes;

        public GameTelemetry(float fps, boolean npuActive, String npuBackend, String npuSync,
                             float npuHtpMs, float npuGpuMs, long npuDispatches,
                             String renderRes, String outputRes) {
            this.fps = fps;
            this.npuActive = npuActive;
            this.npuBackend = npuBackend != null ? npuBackend : "";
            this.npuSync = npuSync != null ? npuSync : "";
            this.npuHtpMs = npuHtpMs;
            this.npuGpuMs = npuGpuMs;
            this.npuDispatches = npuDispatches;
            this.renderRes = renderRes != null ? renderRes : "";
            this.outputRes = outputRes != null ? outputRes : "";
        }
    }

    public interface GameTelemetrySupplier {
        GameTelemetry sample();
    }

    private final Context appContext;
    private volatile RootThermalManager.Config config;
    private volatile GameTelemetrySupplier telemetrySupplier;
    private long prevNpuDispatches = -1L;
    private long prevNpuSampleMs = 0L;
    private float derivedDispatchFps = 0f;
    private volatile boolean started;
    private volatile boolean rootAvailable;

    private Process suProc;
    private BufferedWriter suIn;
    private BufferedReader suOut;
    private ScheduledExecutorService executor;
    private Thread shutdownHook;

    // Saved original sysfs values for guaranteed restoration
    private final Map<String, String> originalSysfs = new LinkedHashMap<>();

    // Discovered topology
    private CpuCluster primeCluster;
    private CpuCluster perfCluster;
    private final List<CpuCluster> allClusters = new ArrayList<>();

    private boolean gpuIsKgsl;
    private String gpuCurFreqPath;
    private String gpuMaxFreqPath;
    private String gpuBusyPath;
    private String gpuThermalPwrPath;
    private String gpuMaxPwrLevelPath;
    private String gpuMaxClockMhzPath;
    private String gpuMinClockMhzPath;
    private String gpuMinPwrLevelPath;
    private String gpuMinFreqPath;
    private long[] gpuFreqsHz; // sorted ascending
    private int gpuCapIdx = -1;
    private int gpuFloorIdx = 0;
    private int origGpuFloorIdx = 0;
    private int gpuFloorUpTicks = 0;
    private int gpuFloorDownTicks = 0;
    private boolean sawFpsTelemetry = false;

    private final List<String> primeTempPaths = new ArrayList<>();
    private final List<String> perfTempPaths = new ArrayList<>();
    private final List<String> gpuTempPaths = new ArrayList<>();
    private final List<String> npuTempPaths = new ArrayList<>();
    private String battTempPath;
    private String battCurrentPath;
    private String battVoltagePath;
    private String battStatusPath;

    private final List<String> cpuCoolingStatePaths = new ArrayList<>();
    private final List<String> gpuCoolingStatePaths = new ArrayList<>();

    private String bypassNodePath;
    private String bypassOnVal;
    private String bypassOffVal;
    private boolean bypassActive;

    private boolean waltApplied;
    private boolean waltHispeedApplied;
    private String waltHispeedMode = "";
    private long lastWaltRevertMs;

    // CPU load delta tracking (/proc/stat)
    private final Map<Integer, long[]> prevCpuTicks = new LinkedHashMap<>();

    // Self-calibrated cliffs & universal OEM quirk detection
    private int learnedCpuCliffC;
    private int learnedGpuCliffC;
    private float learnedBattCliffC;
    private int antiStickyReleases;
    private int stepCounter;
    private int cpuCooldownTicks;
    private int gpuCooldownTicks;
    private long lastGpuTrimMs;
    private long gpuOemOvershootHoldUntilMs;
    private int gpuFloorDriftTicks;
    private boolean oemDynamicCpuScaling;
    private boolean sawCpuThermalClamp;
    private boolean sawGpuThermalClamp;
    private int cpuCliffConfirmTicks;
    private int gpuCliffConfirmTicks;

    // PD derivative (dT/dt) & automatic cooler detection
    private long prevSlopeMs;
    private float prevCpuTempForSlope;
    private float prevGpuTempForSlope;
    private float prevBattTempForSlope;
    private float cpuSlopeCPerSec;
    private float gpuSlopeCPerSec;
    private float battSlopeCPerSec;
    private boolean coolerDetected;

    // Lightweight session telemetry log (pullable via adb without root)
    private File sessionLogFile;
    private long sessionStartMs;
    private int logTickCount;
    private String lastLoggedState = "";
    private int lastLoggedPrimeCapIdx = -1;
    private int lastLoggedGpuCapIdx = -1;
    private int lastLoggedGpuFloorIdx = -1;
    private int loggedBytes;
    private static final int MAX_LOG_BYTES = 512 * 1024;

    private volatile LiveStatus lastStatus = LiveStatus.inactive(RootThermalManager.MODE_OFF, false, "Off");

    public RootThermalBalancer(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void setTelemetrySupplier(GameTelemetrySupplier supplier) {
        this.telemetrySupplier = supplier;
    }

    public synchronized void start(RootThermalManager.Config initialConfig) {
        this.config = initialConfig;
        if (initialConfig == null || !initialConfig.isEnabled()) {
            lastStatus = LiveStatus.inactive(RootThermalManager.MODE_OFF, false, "Off");
            return;
        }
        if (started) return;
        started = true;

        RootThermalManager.Calibration cal = RootThermalManager.readCalibration(appContext);
        learnedCpuCliffC = cal.cpuCliffC;
        learnedGpuCliffC = cal.gpuCliffC;
        learnedBattCliffC = cal.battCliffC;

        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "RootThermalBalancer");
            t.setDaemon(true);
            return t;
        });
        executor.execute(this::initAndStartLoop);
    }

    public synchronized void updateConfig(RootThermalManager.Config newConfig) {
        this.config = newConfig;
        if (newConfig == null || !newConfig.isEnabled()) {
            stop();
            lastStatus = LiveStatus.inactive(RootThermalManager.MODE_OFF, rootAvailable, "Off");
            return;
        }
        if (!started) {
            start(newConfig);
            return;
        }
        if (executor != null && !executor.isShutdown()) {
            executor.execute(this::applyOptionalFeaturesSafe);
        }
    }

    public synchronized void stop() {
        started = false;
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        restoreAndCloseShell();
        if (shutdownHook != null) {
            try { Runtime.getRuntime().removeShutdownHook(shutdownHook); } catch (Throwable ignored) {}
            shutdownHook = null;
        }
        lastStatus = LiveStatus.inactive(
                config != null ? config.mode : RootThermalManager.MODE_OFF,
                rootAvailable,
                "Stopped"
        );
    }

    public LiveStatus getStatus() {
        return lastStatus;
    }

    private void initAndStartLoop() {
        if (!started) return;
        initSessionLog();

        // 1. Verify root strictly before touching anything
        RootThermalManager.RootProbeResult probe = RootThermalManager.probeRoot(appContext);
        if (!probe.granted) {
            rootAvailable = false;
            lastStatus = LiveStatus.inactive(config.mode, false, "Root unavailable");
            logEvent("STANDBY root unavailable: " + probe.detail);
            started = false;
            return;
        }
        rootAvailable = true;

        // 2. Open one persistent `su` shell session
        if (!openPersistentShell(probe.suPath)) {
            rootAvailable = false;
            lastStatus = LiveStatus.inactive(config.mode, false, "su shell failed");
            logEvent("STANDBY su shell failed (" + probe.suPath + ")");
            started = false;
            return;
        }

        // Register safety restoration hook in case process terminates unexpectedly
        shutdownHook = new Thread(this::restoreAndCloseShell, "RootThermalRestore");
        try { Runtime.getRuntime().addShutdownHook(shutdownHook); } catch (Throwable ignored) {}

        // 3. Auto-discover hardware topology (read-only)
        discoverHardware();

        // 4. Apply optional WALT Prime protection & Bypass Charging
        applyOptionalFeaturesSafe();

        logEvent(String.format(Locale.ENGLISH,
                "ACTIVE su=%s mode=%s antiSticky=%d walt=%d(%d,hs=%d) bypass=%s(%d) "
                        + "prime=%s(steps=%d,max=%dMHz) perf=%s(steps=%d,max=%dMHz) "
                        + "gpu=%s(steps=%d,max=%dMHz,busy=%s,tpwr=%s,flrNode=%s) "
                        + "zones[prime=%d,perf=%d,gpu=%d,npu=%d] cool[cpu=%d,gpu=%d] cal[c=%d,g=%d,b=%.1f]",
                probe.suPath, config.mode, config.antiSticky ? 1 : 0,
                config.waltPrime ? 1 : 0, waltApplied ? 1 : 0, waltHispeedApplied ? 1 : 0,
                bypassNodePath != null ? bypassNodePath : "none", bypassActive ? 1 : 0,
                primeCluster != null ? primeCluster.policyPath : "none",
                primeCluster != null ? primeCluster.freqsKhz.length : 0,
                primeCluster != null ? (int) (primeCluster.freqsKhz[primeCluster.freqsKhz.length - 1] / 1000L) : 0,
                perfCluster != null ? perfCluster.policyPath : "none",
                perfCluster != null ? perfCluster.freqsKhz.length : 0,
                perfCluster != null ? (int) (perfCluster.freqsKhz[perfCluster.freqsKhz.length - 1] / 1000L) : 0,
                gpuIsKgsl ? "kgsl" : (gpuCurFreqPath != null ? "devfreq" : "none"),
                gpuFreqsHz != null ? gpuFreqsHz.length : 0,
                (gpuFreqsHz != null && gpuFreqsHz.length > 0) ? hzToMhz(gpuFreqsHz[gpuFreqsHz.length - 1]) : 0,
                gpuBusyPath != null ? "1" : "0", gpuThermalPwrPath != null ? "1" : "0",
                gpuFloorNodeLabel(),
                primeTempPaths.size(), perfTempPaths.size(), gpuTempPaths.size(), npuTempPaths.size(),
                cpuCoolingStatePaths.size(), gpuCoolingStatePaths.size(),
                learnedCpuCliffC, learnedGpuCliffC, learnedBattCliffC));

        // 5. Schedule fast 750ms closed-loop control tick
        if (started && executor != null && !executor.isShutdown()) {
            executor.scheduleWithFixedDelay(this::tickSafe, 500, 750, TimeUnit.MILLISECONDS);
        }
    }

    private boolean openPersistentShell(String suBin) {
        try {
            suProc = new ProcessBuilder(suBin).redirectErrorStream(true).start();
            suIn = new BufferedWriter(new OutputStreamWriter(suProc.getOutputStream(), StandardCharsets.UTF_8));
            suOut = new BufferedReader(new InputStreamReader(suProc.getInputStream(), StandardCharsets.UTF_8));
            String id = execShell("id");
            return id != null && id.contains("uid=0");
        } catch (Throwable t) {
            Log.e(TAG, "Failed opening persistent su shell: " + t.getMessage());
            closeShellOnly();
            return false;
        }
    }

    private synchronized String execShell(String cmd) {
        if (suIn == null || suOut == null || suProc == null) return null;
        try {
            suIn.write(cmd);
            suIn.write("\necho " + SENTINEL + "\n");
            suIn.flush();
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = suOut.readLine()) != null) {
                if (SENTINEL.equals(line)) break;
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Throwable t) {
            Log.w(TAG, "Shell command failed: " + t.getMessage());
            return null;
        }
    }

    static boolean isAllowedWritePath(String path) {
        if (path == null || path.contains("..") || path.contains("\n") || path.contains(";") || path.contains(" ")) {
            return false;
        }
        for (String prefix : ALLOWED_WRITE_PREFIXES) {
            if (path.startsWith(prefix)) return true;
        }
        return false;
    }

    private boolean writeSysfsSafe(String path, String value) {
        if (!isAllowedWritePath(path) || value == null || value.isEmpty()) return false;
        if (!originalSysfs.containsKey(path)) {
            String orig = execShell("cat " + path + " 2>/dev/null");
            if (orig != null) {
                String trimmed = orig.trim();
                if (!trimmed.isEmpty()) {
                    originalSysfs.put(path, trimmed);
                }
            }
        }
        String safeVal = value.replace("'", "").replace("\n", "").trim();
        String res = execShell("chmod 644 " + path + " 2>/dev/null; printf '%s' '" + safeVal + "' > " + path + " 2>/dev/null && echo OK");
        boolean ok = res != null && res.contains("OK");
        if (!ok) {
            logEvent("WRITE_FAIL " + path + " val=" + safeVal);
        }
        return ok;
    }

    private synchronized void restoreAndCloseShell() {
        try {
            if (suIn != null && !originalSysfs.isEmpty()) {
                // Restore in reverse order (always re-enabling charging & stock max clocks)
                List<Map.Entry<String, String>> entries = new ArrayList<>(originalSysfs.entrySet());
                Collections.reverse(entries);
                StringBuilder sb = new StringBuilder();
                for (Map.Entry<String, String> e : entries) {
                    if (!isAllowedWritePath(e.getKey())) continue;
                    String safeVal = e.getValue().replace("'", "").replace("\n", "").trim();
                    sb.append("printf '%s' '").append(safeVal).append("' > ").append(e.getKey()).append(" 2>/dev/null\n");
                }
                if (bypassActive && bypassNodePath != null && bypassOffVal != null && isAllowedWritePath(bypassNodePath)) {
                    sb.append("printf '%s' '").append(bypassOffVal).append("' > ").append(bypassNodePath).append(" 2>/dev/null\n");
                }
                execShell(sb.toString());
                Log.i(TAG, "Restored " + entries.size() + " original RAM sysfs values cleanly");
            }
        } catch (Throwable ignored) {
        } finally {
            originalSysfs.clear();
            bypassActive = false;
            waltApplied = false;
            waltHispeedApplied = false;
            waltHispeedMode = "";
            gpuFloorIdx = origGpuFloorIdx;
            gpuFloorUpTicks = 0;
            gpuFloorDownTicks = 0;
            closeShellOnly();
        }
    }

    private void closeShellOnly() {
        try { if (suIn != null) { suIn.write("exit\n"); suIn.flush(); suIn.close(); } } catch (Throwable ignored) {}
        try { if (suOut != null) suOut.close(); } catch (Throwable ignored) {}
        try { if (suProc != null) suProc.destroy(); } catch (Throwable ignored) {}
        suIn = null;
        suOut = null;
        suProc = null;
    }

    private void discoverHardware() {
        String script = ""
                + "echo '@@POLICIES'\n"
                + "for p in /sys/devices/system/cpu/cpufreq/policy*; do\n"
                + "  [ -d \"$p\" ] || continue\n"
                + "  echo \"P|$p|$(cat $p/affected_cpus 2>/dev/null)|$(cat $p/cpuinfo_max_freq 2>/dev/null)|$(cat $p/scaling_max_freq 2>/dev/null)|$(cat $p/scaling_available_frequencies 2>/dev/null)|$( [ -f $p/walt/hispeed_load ] && echo 1 || echo 0 )@$( [ -f $p/walt/hispeed_freq ] && cat $p/walt/hispeed_freq 2>/dev/null || echo 0 )\"\n"
                + "done\n"
                + "echo '@@GPU'\n"
                + "if [ -d /sys/class/kgsl/kgsl-3d0 ]; then\n"
                + "  echo \"KGSL|$(cat /sys/class/kgsl/kgsl-3d0/gpu_available_frequencies 2>/dev/null)|$(cat /sys/class/kgsl/kgsl-3d0/devfreq/available_frequencies 2>/dev/null)|$( [ -f /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage ] && echo 1 || echo 0 )@$( [ -f /sys/class/kgsl/kgsl-3d0/max_gpuclk ] && echo 1 || echo 0 )@$( [ -f /sys/class/kgsl/kgsl-3d0/devfreq/max_freq ] && echo 1 || echo 0 )@$( [ -f /sys/class/kgsl/kgsl-3d0/thermal_pwrlevel ] && echo 1 || echo 0 )@$( [ -f /sys/class/kgsl/kgsl-3d0/max_pwrlevel ] && echo 1 || echo 0 )@$( [ -f /sys/class/kgsl/kgsl-3d0/min_clock_mhz ] && echo 1 || echo 0 )@$( [ -f /sys/class/kgsl/kgsl-3d0/min_pwrlevel ] && echo 1 || echo 0 )@$( [ -f /sys/class/kgsl/kgsl-3d0/devfreq/min_freq ] && echo 1 || echo 0 )@$(cat /sys/class/kgsl/kgsl-3d0/min_clock_mhz 2>/dev/null)@$( [ -f /sys/class/kgsl/kgsl-3d0/max_clock_mhz ] && echo 1 || echo 0 )\"\n"
                + "else\n"
                + "  for d in /sys/class/devfreq/*mali* /sys/class/devfreq/*gpu*; do\n"
                + "    [ -d \"$d\" ] || continue\n"
                + "    echo \"DEVFREQ|$d|$(cat $d/available_frequencies 2>/dev/null)|$( [ -f $d/min_freq ] && echo 1 || echo 0 )\"\n"
                + "    break\n"
                + "  done\n"
                + "fi\n"
                + "echo '@@ZONES'\n"
                + "for z in /sys/class/thermal/thermal_zone*; do\n"
                + "  [ -f \"$z/type\" ] && [ -f \"$z/temp\" ] && echo \"Z|$z/temp|$(cat $z/type 2>/dev/null)\"\n"
                + "done\n"
                + "echo '@@COOLING'\n"
                + "for c in /sys/class/thermal/cooling_device*; do\n"
                + "  [ -f \"$c/type\" ] && [ -f \"$c/cur_state\" ] && echo \"C|$c/cur_state|$(cat $c/type 2>/dev/null)\"\n"
                + "done\n"
                + "echo '@@BATT'\n"
                + "for f in /sys/class/power_supply/battery/temp /sys/class/power_supply/battery/current_now /sys/class/power_supply/battery/voltage_now /sys/class/power_supply/battery/status; do\n"
                + "  [ -f \"$f\" ] && echo \"B|$f\"\n"
                + "done\n"
                + "echo '@@BYPASS'\n"
                + "for f in /sys/class/oplus_chg/battery/mmi_charging_enable /sys/class/power_supply/battery/mmi_charging_enable /sys/class/power_supply/battery/input_suspend /sys/class/power_supply/battery/charging_enabled /sys/class/power_supply/battery/battery_charging_enabled /sys/class/power_supply/battery/batt_slate_mode /sys/class/power_supply/usb/input_suspend; do\n"
                + "  [ -f \"$f\" ] && echo \"BP|$f|$(cat $f 2>/dev/null)\"\n"
                + "done\n"
                + "echo '@@WALT'\n"
                + "[ -f /proc/sys/walt/sched_upmigrate ] && echo \"W|up|$(cat /proc/sys/walt/sched_upmigrate 2>/dev/null)\"\n"
                + "[ -f /proc/sys/walt/sched_downmigrate ] && echo \"W|down|$(cat /proc/sys/walt/sched_downmigrate 2>/dev/null)\"\n";

        String out = execShell(script);
        if (out == null) return;

        for (String line : out.split("\n")) {
            line = line.trim();
            if (line.startsWith("P|")) {
                parseCpuPolicy(line);
            } else if (line.startsWith("KGSL|")) {
                parseKgslGpu(line);
            } else if (line.startsWith("DEVFREQ|")) {
                parseDevfreqGpu(line);
            } else if (line.startsWith("Z|")) {
                parseThermalZone(line);
            } else if (line.startsWith("C|")) {
                parseCoolingDevice(line);
            } else if (line.startsWith("B|")) {
                String p = line.substring(2);
                if (p.endsWith("/temp")) battTempPath = p;
                else if (p.endsWith("/current_now")) battCurrentPath = p;
                else if (p.endsWith("/voltage_now")) battVoltagePath = p;
                else if (p.endsWith("/status")) battStatusPath = p;
            } else if (line.startsWith("BP|")) {
                parseBypassCandidate(line);
            }
        }

        // Classify CPU clusters by max frequency descending
        if (!allClusters.isEmpty()) {
            Collections.sort(allClusters, (a, b) -> Long.compare(
                    b.freqsKhz[b.freqsKhz.length - 1],
                    a.freqsKhz[a.freqsKhz.length - 1]));
            primeCluster = allClusters.get(0);
            if (allClusters.size() >= 2) {
                perfCluster = allClusters.get(1);
            }
        }
    }

    private void parseCpuPolicy(String line) {
        String[] parts = line.split("\\|", -1);
        if (parts.length < 6) return;
        CpuCluster c = new CpuCluster();
        c.policyPath = parts[1];
        c.cpus = parseIntList(parts[2]);
        long infoMax = parseLongSafe(parts[3], 0L);
        c.origMaxKhz = parseLongSafe(parts[4], infoMax);
        long[] avail = parseSortedLongList(parts[5]);
        if (avail.length == 0 && infoMax > 0) avail = new long[] { infoMax };
        if (avail.length == 0) return;
        // Include cpuinfo_max_freq if higher than listed scaling_available_frequencies (e.g. 4.61 GHz boost bin)
        if (infoMax > avail[avail.length - 1]) {
            avail = Arrays.copyOf(avail, avail.length + 1);
            avail[avail.length - 1] = infoMax;
        }
        c.freqsKhz = avail;
        c.currentCapIdx = avail.length - 1;
        if (parts.length >= 7) {
            String[] wf = parts[6].split("@", -1);
            if (wf.length >= 1 && "1".equals(wf[0].trim())) {
                c.hasWaltHispeedLoad = true;
            }
            if (wf.length >= 2) {
                long hf = parseLongSafe(wf[1], 0L);
                if (hf > 0L) {
                    c.hasWaltHispeedFreq = true;
                    c.origWaltHispeedFreqKhz = hf;
                }
            }
        }
        allClusters.add(c);
    }

    private void parseKgslGpu(String line) {
        String[] parts = line.split("\\|", -1);
        if (parts.length < 4) return;
        gpuIsKgsl = true;
        gpuCurFreqPath = "/sys/class/kgsl/kgsl-3d0/gpuclk";
        long[] avail = parseSortedLongList(parts[1]);
        if (avail.length == 0) avail = parseSortedLongList(parts[2]);
        gpuFreqsHz = avail;
        gpuCapIdx = avail.length - 1;
        origGpuFloorIdx = 0;
        gpuFloorIdx = 0;

        String[] flags = parts[3].split("@", -1);
        if (flags.length >= 5) {
            if ("1".equals(flags[0])) gpuBusyPath = "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage";
            if ("1".equals(flags[2])) gpuMaxFreqPath = "/sys/class/kgsl/kgsl-3d0/devfreq/max_freq";
            else if ("1".equals(flags[1])) gpuMaxFreqPath = "/sys/class/kgsl/kgsl-3d0/max_gpuclk";
            if ("1".equals(flags[3])) gpuThermalPwrPath = "/sys/class/kgsl/kgsl-3d0/thermal_pwrlevel";
            if ("1".equals(flags[4])) gpuMaxPwrLevelPath = "/sys/class/kgsl/kgsl-3d0/max_pwrlevel";
        }
        if (flags.length >= 8) {
            if ("1".equals(flags[5])) gpuMinClockMhzPath = "/sys/class/kgsl/kgsl-3d0/min_clock_mhz";
            if ("1".equals(flags[6])) gpuMinPwrLevelPath = "/sys/class/kgsl/kgsl-3d0/min_pwrlevel";
            if ("1".equals(flags[7])) gpuMinFreqPath = "/sys/class/kgsl/kgsl-3d0/devfreq/min_freq";
        }
        if (flags.length >= 9 && gpuFreqsHz.length > 0) {
            int origMinMhz = (int) parseLongSafe(flags[8], 0L);
            if (origMinMhz > 0) {
                origGpuFloorIdx = nearestGpuStepIdxForMhz(origMinMhz);
                gpuFloorIdx = origGpuFloorIdx;
            }
        }
        if (flags.length >= 10 && "1".equals(flags[9])) {
            gpuMaxClockMhzPath = "/sys/class/kgsl/kgsl-3d0/max_clock_mhz";
        }
    }

    private void parseDevfreqGpu(String line) {
        String[] parts = line.split("\\|", -1);
        if (parts.length < 3) return;
        String dir = parts[1];
        gpuIsKgsl = false;
        gpuCurFreqPath = dir + "/cur_freq";
        gpuMaxFreqPath = dir + "/max_freq";
        if (parts.length >= 4 && "1".equals(parts[3].trim())) {
            gpuMinFreqPath = dir + "/min_freq";
        }
        gpuFreqsHz = parseSortedLongList(parts[2]);
        gpuCapIdx = gpuFreqsHz.length - 1;
        origGpuFloorIdx = 0;
        gpuFloorIdx = 0;
    }

    private void parseThermalZone(String line) {
        String[] parts = line.split("\\|", -1);
        if (parts.length < 3) return;
        String path = parts[1];
        String type = parts[2].toLowerCase(Locale.ENGLISH);
        if (type.startsWith("cpu-1-") || type.contains("prime") || type.contains("big") || type.equals("cpuss-1")) {
            if (primeTempPaths.size() < 6) primeTempPaths.add(path);
        } else if (type.startsWith("cpu-0-") || type.startsWith("cpuss") || type.contains("little")) {
            if (perfTempPaths.size() < 4) perfTempPaths.add(path);
        } else if (type.startsWith("gpuss") || type.startsWith("gpu") || type.contains("mali")) {
            if (gpuTempPaths.size() < 4) gpuTempPaths.add(path);
        } else if (type.startsWith("nsphvx") || type.startsWith("nsphmx") || type.startsWith("nsp") || type.contains("cdsp") || type.contains("npu")) {
            if (npuTempPaths.size() < 4) npuTempPaths.add(path);
        }
    }

    private void parseCoolingDevice(String line) {
        String[] parts = line.split("\\|", -1);
        if (parts.length < 3) return;
        String path = parts[1];
        String type = parts[2].toLowerCase(Locale.ENGLISH);
        if (type.startsWith("cpufreq-cpu") || type.startsWith("cpu-cluster")) {
            cpuCoolingStatePaths.add(path);
        } else if (type.equals("kgsl") || type.equals("gpu")) {
            gpuCoolingStatePaths.add(path);
        }
    }

    private void parseBypassCandidate(String line) {
        if (bypassNodePath != null) return;
        String[] parts = line.split("\\|", -1);
        if (parts.length < 3) return;
        String path = parts[1];
        if (path.endsWith("input_suspend") || path.endsWith("batt_slate_mode")) {
            bypassNodePath = path;
            bypassOnVal = "1";
            bypassOffVal = "0";
        } else {
            // mmi_charging_enable, charging_enabled, battery_charging_enabled -> 0 suspends charging, 1 enables
            bypassNodePath = path;
            bypassOnVal = "0";
            bypassOffVal = "1";
        }
    }

    private void applyOptionalFeaturesSafe() {
        RootThermalManager.Config cfg = this.config;
        if (cfg == null || !started) return;

        // 1. WALT Prime-Core Shield (keeps medium background/Wine threads on Performance cores)
        if (cfg.waltPrime && !waltApplied) {
            String curUp = execShell("cat /proc/sys/walt/sched_upmigrate 2>/dev/null");
            String curDn = execShell("cat /proc/sys/walt/sched_downmigrate 2>/dev/null");
            if (curUp != null && !curUp.trim().isEmpty()) {
                String bumpedUp = bumpWaltMigration(curUp.trim(), 10, 95);
                if (bumpedUp != null && writeSysfsSafe("/proc/sys/walt/sched_upmigrate", bumpedUp)) {
                    waltApplied = true;
                }
            }
            if (curDn != null && !curDn.trim().isEmpty()) {
                String bumpedDn = bumpWaltMigration(curDn.trim(), 8, 85);
                if (bumpedDn != null) {
                    writeSysfsSafe("/proc/sys/walt/sched_downmigrate", bumpedDn);
                }
            }
        } else if (!cfg.waltPrime && waltApplied) {
            restoreSingleSysfs("/proc/sys/walt/sched_upmigrate");
            restoreSingleSysfs("/proc/sys/walt/sched_downmigrate");
            waltApplied = false;
        }

        // 1b. Pillar 2: WALT CPU Responsiveness Assist (hispeed_load / hispeed_freq)
        boolean wantWaltHispeed = cfg.waltPrime
                && (RootThermalManager.MODE_BALANCED.equals(cfg.mode) || RootThermalManager.MODE_MAX.equals(cfg.mode));
        if (wantWaltHispeed) {
            applyWaltHispeedAssist(cfg.mode);
        } else if (waltHispeedApplied) {
            revertWaltHispeedAssist("mode_or_toggle");
        }

        // Release GPU demand floor immediately if user switches to Cool preset
        if (RootThermalManager.MODE_COOL.equals(cfg.mode) && gpuFloorIdx > origGpuFloorIdx) {
            setGpuFloorIdx(origGpuFloorIdx);
            gpuFloorUpTicks = 0;
            gpuFloorDownTicks = 0;
        }

        // 2. Optional Bypass Charging (only active when opted in; always restored on stop)
        if (bypassNodePath != null) {
            if (cfg.bypassCharging && !bypassActive) {
                if (writeSysfsSafe(bypassNodePath, bypassOnVal)) {
                    bypassActive = true;
                }
            } else if (!cfg.bypassCharging && bypassActive) {
                writeSysfsSafe(bypassNodePath, bypassOffVal);
                bypassActive = false;
            }
        }
    }

    private void applyWaltHispeedAssist(String mode) {
        if (waltHispeedApplied && mode.equals(waltHispeedMode)) return;
        boolean anyOk = false;
        if (perfCluster != null) {
            if (perfCluster.hasWaltHispeedLoad) {
                anyOk |= writeSysfsSafe(perfCluster.policyPath + "/walt/hispeed_load", "75");
            }
            if (perfCluster.hasWaltHispeedFreq && perfCluster.freqsKhz.length > 0) {
                long perfMaxKhz = perfCluster.freqsKhz[perfCluster.freqsKhz.length - 1];
                // Balanced: ~46% of perf max (~1670 MHz on 3.63 GHz Oryon); Max: ~52.4% (~1900 MHz)
                long targetKhz = RootThermalManager.MODE_MAX.equals(mode)
                        ? nearestFreqKhz(perfCluster.freqsKhz, Math.min(perfMaxKhz, Math.round(perfMaxKhz * 0.524)))
                        : nearestFreqKhz(perfCluster.freqsKhz, Math.min(perfMaxKhz, Math.round(perfMaxKhz * 0.460)));
                if (targetKhz > perfCluster.origWaltHispeedFreqKhz) {
                    anyOk |= writeSysfsSafe(perfCluster.policyPath + "/walt/hispeed_freq", String.valueOf(targetKhz));
                }
            }
        }
        if (primeCluster != null && primeCluster.hasWaltHispeedLoad) {
            anyOk |= writeSysfsSafe(primeCluster.policyPath + "/walt/hispeed_load", "78");
        }
        if (anyOk) {
            waltHispeedApplied = true;
            waltHispeedMode = mode;
        }
    }

    private void revertWaltHispeedAssist(String reason) {
        if (!waltHispeedApplied) return;
        if (perfCluster != null) {
            if (perfCluster.hasWaltHispeedLoad) {
                restoreSingleSysfs(perfCluster.policyPath + "/walt/hispeed_load");
            }
            if (perfCluster.hasWaltHispeedFreq) {
                restoreSingleSysfs(perfCluster.policyPath + "/walt/hispeed_freq");
            }
        }
        if (primeCluster != null && primeCluster.hasWaltHispeedLoad) {
            restoreSingleSysfs(primeCluster.policyPath + "/walt/hispeed_load");
        }
        waltHispeedApplied = false;
        waltHispeedMode = "";
        logEvent("WALT hispeed assist reverted (" + reason + ")");
    }

    static long nearestFreqKhz(long[] sortedKhz, long targetKhz) {
        if (sortedKhz == null || sortedKhz.length == 0) return targetKhz;
        long best = sortedKhz[0];
        long bestDiff = Math.abs(best - targetKhz);
        for (int i = 1; i < sortedKhz.length; i++) {
            long d = Math.abs(sortedKhz[i] - targetKhz);
            if (d < bestDiff) {
                bestDiff = d;
                best = sortedKhz[i];
            }
        }
        return best;
    }

    private String gpuFloorNodeLabel() {
        if (gpuMinClockMhzPath != null) return "min_clock_mhz";
        if (gpuMinPwrLevelPath != null) return "min_pwrlevel";
        if (gpuMinFreqPath != null) return "min_freq";
        return "none";
    }

    private boolean hasGpuFloorControl() {
        return gpuFreqsHz != null && gpuFreqsHz.length >= 2
                && (gpuMinClockMhzPath != null || gpuMinPwrLevelPath != null || gpuMinFreqPath != null);
    }

    private int nearestGpuStepIdxForMhz(int mhz) {
        if (gpuFreqsHz == null || gpuFreqsHz.length == 0) return 0;
        int bestIdx = 0;
        int bestDiff = Math.abs(hzToMhz(gpuFreqsHz[0]) - mhz);
        for (int i = 1; i < gpuFreqsHz.length; i++) {
            int d = Math.abs(hzToMhz(gpuFreqsHz[i]) - mhz);
            if (d < bestDiff) {
                bestDiff = d;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    static int highestStepAtOrBelowHz(long[] sortedHz, long limitHz) {
        if (sortedHz == null || sortedHz.length == 0) return 0;
        int idx = 0;
        for (int i = 0; i < sortedHz.length; i++) {
            if (sortedHz[i] <= limitHz) idx = i;
            else break;
        }
        return idx;
    }

    static int nextStepAboveHz(long[] sortedHz, long curHz) {
        if (sortedHz == null || sortedHz.length == 0) return 0;
        for (int i = 0; i < sortedHz.length; i++) {
            if (sortedHz[i] > curHz + 1_000_000L) return i;
        }
        return sortedHz.length - 1;
    }

    private int highestGpuStepAtOrBelowHz(long limitHz) {
        return highestStepAtOrBelowHz(gpuFreqsHz, limitHz);
    }

    private int nextGpuStepAboveHz(long curHz) {
        return nextStepAboveHz(gpuFreqsHz, curHz);
    }

    private boolean setGpuFloorIdx(int targetIdx) {
        return setGpuFloorIdx(targetIdx, false);
    }

    private boolean setGpuFloorIdx(int targetIdx, boolean forceWrite) {
        if (!hasGpuFloorControl()) return false;
        int clamped = Math.max(origGpuFloorIdx, Math.min(gpuFreqsHz.length - 1, targetIdx));
        if (!forceWrite && clamped == gpuFloorIdx) return true;

        boolean ok = false;
        if (clamped == origGpuFloorIdx) {
            if (gpuMinClockMhzPath != null && originalSysfs.containsKey(gpuMinClockMhzPath)) {
                ok = writeSysfsSafe(gpuMinClockMhzPath, originalSysfs.get(gpuMinClockMhzPath));
            } else if (gpuMinPwrLevelPath != null && originalSysfs.containsKey(gpuMinPwrLevelPath)) {
                ok = writeSysfsSafe(gpuMinPwrLevelPath, originalSysfs.get(gpuMinPwrLevelPath));
            } else if (gpuMinFreqPath != null && originalSysfs.containsKey(gpuMinFreqPath)) {
                ok = writeSysfsSafe(gpuMinFreqPath, originalSysfs.get(gpuMinFreqPath));
            }
        }
        if (!ok && gpuMinClockMhzPath != null) {
            ok = writeSysfsSafe(gpuMinClockMhzPath, String.valueOf(hzToMhz(gpuFreqsHz[clamped])));
        }
        if (!ok && gpuMinPwrLevelPath != null) {
            int pwrLvl = (gpuFreqsHz.length - 1) - clamped;
            ok = writeSysfsSafe(gpuMinPwrLevelPath, String.valueOf(pwrLvl));
        }
        if (!ok && gpuMinFreqPath != null) {
            ok = writeSysfsSafe(gpuMinFreqPath, String.valueOf(gpuFreqsHz[clamped]));
        }
        if (ok) {
            gpuFloorIdx = clamped;
        }
        return ok;
    }

    private void restoreSingleSysfs(String path) {
        String orig = originalSysfs.get(path);
        if (orig != null) {
            writeSysfsSafe(path, orig);
        }
    }

    private static String bumpWaltMigration(String raw, int delta, int maxVal) {
        String[] toks = raw.trim().split("\\s+");
        if (toks.length == 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < toks.length; i++) {
            int v;
            try { v = Integer.parseInt(toks[i]); } catch (NumberFormatException e) { return null; }
            int nv = Math.min(maxVal, v + delta);
            if (i > 0) sb.append(' ');
            sb.append(nv);
        }
        return sb.toString();
    }

    private void tickSafe() {
        try {
            if (!started) return;
            tickControlLoop();
        } catch (Throwable t) {
            Log.w(TAG, "Control tick error: " + t.getMessage());
        }
    }

    private void tickControlLoop() {
        RootThermalManager.Config cfg = this.config;
        if (cfg == null || !cfg.isEnabled()) return;

        // Build one batched read command for zero-overhead sampling
        StringBuilder cmd = new StringBuilder();
        cmd.append("grep '^cpu[0-9]' /proc/stat 2>/dev/null\n");
        if (primeCluster != null) {
            cmd.append("echo \"PCUR|$(cat ").append(primeCluster.policyPath).append("/scaling_cur_freq 2>/dev/null)|$(cat ")
                    .append(primeCluster.policyPath).append("/scaling_max_freq 2>/dev/null)\"\n");
        }
        if (perfCluster != null) {
            cmd.append("echo \"ECUR|$(cat ").append(perfCluster.policyPath).append("/scaling_cur_freq 2>/dev/null)|$(cat ")
                    .append(perfCluster.policyPath).append("/scaling_max_freq 2>/dev/null)\"\n");
        }
        if (gpuCurFreqPath != null) {
            cmd.append("echo \"GCUR|$(cat ").append(gpuCurFreqPath).append(" 2>/dev/null)|")
                    .append(gpuMaxFreqPath != null ? "$(cat " + gpuMaxFreqPath + " 2>/dev/null)" : "").append("|")
                    .append(gpuBusyPath != null ? "$(cat " + gpuBusyPath + " 2>/dev/null)" : "").append("|")
                    .append(gpuThermalPwrPath != null ? "$(cat " + gpuThermalPwrPath + " 2>/dev/null)" : "").append("\"\n");
        }
        appendTempReads(cmd, "TP", primeTempPaths.isEmpty() ? perfTempPaths : primeTempPaths);
        appendTempReads(cmd, "TE", perfTempPaths);
        appendTempReads(cmd, "TG", gpuTempPaths);
        appendTempReads(cmd, "TN", npuTempPaths);
        if (battTempPath != null) {
            cmd.append("echo \"BT|$(cat ").append(battTempPath).append(" 2>/dev/null)|")
                    .append(battCurrentPath != null ? "$(cat " + battCurrentPath + " 2>/dev/null)" : "").append("|")
                    .append(battVoltagePath != null ? "$(cat " + battVoltagePath + " 2>/dev/null)" : "").append("\"\n");
        }
        for (String cp : cpuCoolingStatePaths) {
            cmd.append("echo \"CC|$(cat ").append(cp).append(" 2>/dev/null)\"\n");
        }
        for (String gp : gpuCoolingStatePaths) {
            cmd.append("echo \"GC|$(cat ").append(gp).append(" 2>/dev/null)\"\n");
        }

        String raw = execShell(cmd.toString());
        if (raw == null) return;

        Map<Integer, Integer> perCpuLoad = new LinkedHashMap<>();
        long primeCurKhz = 0, primeReadMaxKhz = 0;
        long perfReadMaxKhz = 0;
        long gpuCurHz = 0, gpuReadMaxHz = 0;
        int gpuBusyPct = 0, gpuThermalPwr = 0;
        int primeTempC = 0, perfTempC = 0, gpuTempC = 0, npuTempC = 0;
        float battTempC = 0f, powerWatts = 0f;
        int maxCpuCooling = 0, maxGpuCooling = 0;

        for (String line : raw.split("\n")) {
            line = line.trim();
            if (line.startsWith("cpu")) {
                parseCpuStatLine(line, perCpuLoad);
            } else if (line.startsWith("PCUR|")) {
                String[] p = line.split("\\|", -1);
                if (p.length >= 3) {
                    primeCurKhz = parseLongSafe(p[1], 0L);
                    primeReadMaxKhz = parseLongSafe(p[2], 0L);
                }
            } else if (line.startsWith("ECUR|")) {
                String[] p = line.split("\\|", -1);
                if (p.length >= 3) {
                    perfReadMaxKhz = parseLongSafe(p[2], 0L);
                }
            } else if (line.startsWith("GCUR|")) {
                String[] p = line.split("\\|", -1);
                if (p.length >= 5) {
                    gpuCurHz = parseLongSafe(p[1], 0L);
                    gpuReadMaxHz = parseLongSafe(p[2], 0L);
                    gpuBusyPct = parseIntPercent(p[3]);
                    gpuThermalPwr = (int) parseLongSafe(p[4], 0L);
                }
            } else if (line.startsWith("TP|")) {
                primeTempC = Math.max(primeTempC, parseTempC(line.substring(3)));
            } else if (line.startsWith("TE|")) {
                perfTempC = Math.max(perfTempC, parseTempC(line.substring(3)));
            } else if (line.startsWith("TG|")) {
                gpuTempC = Math.max(gpuTempC, parseTempC(line.substring(3)));
            } else if (line.startsWith("TN|")) {
                npuTempC = Math.max(npuTempC, parseTempC(line.substring(3)));
            } else if (line.startsWith("BT|")) {
                String[] p = line.split("\\|", -1);
                if (p.length >= 4) {
                    long bt = parseLongSafe(p[1], 0L);
                    battTempC = bt > 200 ? (bt / 10.0f) : bt;
                    powerWatts = computeWatts(parseLongSafe(p[2], 0L), parseLongSafe(p[3], 0L));
                }
            } else if (line.startsWith("CC|")) {
                maxCpuCooling = Math.max(maxCpuCooling, (int) parseLongSafe(line.substring(3), 0L));
            } else if (line.startsWith("GC|")) {
                maxGpuCooling = Math.max(maxGpuCooling, (int) parseLongSafe(line.substring(3), 0L));
            }
        }

        int primeLoadPct = averageClusterLoad(primeCluster, perCpuLoad);
        int perfLoadPct = averageClusterLoad(perfCluster, perCpuLoad);
        int cpuHotTempC = Math.max(primeTempC, perfTempC);

        // ---- 0. Temperature Slopes (dT/dt) & Automatic Cooler Detection ----
        long tickNowMs = System.currentTimeMillis();
        if (prevSlopeMs > 0 && tickNowMs > prevSlopeMs + 200) {
            float dtSec = (tickNowMs - prevSlopeMs) / 1000.0f;
            if (cpuHotTempC > 0 && prevCpuTempForSlope > 0f) {
                float inst = (cpuHotTempC - prevCpuTempForSlope) / dtSec;
                cpuSlopeCPerSec = 0.65f * cpuSlopeCPerSec + 0.35f * inst;
            }
            if (gpuTempC > 0 && prevGpuTempForSlope > 0f) {
                float inst = (gpuTempC - prevGpuTempForSlope) / dtSec;
                gpuSlopeCPerSec = 0.65f * gpuSlopeCPerSec + 0.35f * inst;
            }
            if (battTempC > 0f && prevBattTempForSlope > 0f) {
                float inst = (battTempC - prevBattTempForSlope) / dtSec;
                battSlopeCPerSec = 0.75f * battSlopeCPerSec + 0.25f * inst;
            }
        }
        prevSlopeMs = tickNowMs;
        if (cpuHotTempC > 0) prevCpuTempForSlope = cpuHotTempC;
        if (gpuTempC > 0) prevGpuTempForSlope = gpuTempC;
        if (battTempC > 0f) prevBattTempForSlope = battTempC;

        // Cooler / high-dissipation detection: sustaining >= 9W while battery stays cool (<37C) and flat
        coolerDetected = (powerWatts >= 9.0f && battTempC > 0f && battTempC < 37.0f && battSlopeCPerSec <= 0.05f)
                || (battTempC > 0f && battTempC < 32.0f && battSlopeCPerSec <= 0.02f);

        // ---- 0b. Auto-Detect OEM Dynamic PowerHAL Scaling Quirk (Universal) ----
        if (!oemDynamicCpuScaling && primeCluster != null && cpuHotTempC > 0 && cpuHotTempC < 72 && maxCpuCooling == 0) {
            long primeMaxKhz = primeCluster.freqsKhz[primeCluster.freqsKhz.length - 1];
            if (primeReadMaxKhz > 0 && primeReadMaxKhz < primeMaxKhz - 150000L) {
                oemDynamicCpuScaling = true;
                logEvent("QUIRK detected OEM dynamic CPU scaling_max_freq while cold ("
                        + (primeReadMaxKhz / 1000L) + "MHz @ " + cpuHotTempC + "C) — suppressing false CPU cliff/unstick");
            }
        }

        // ---- 1. Self-Calibrating Live Cliff Detection (2-tick confirmed, immune to self-feedback) ----
        if (primeCluster != null && cpuHotTempC >= 86 && cpuHotTempC <= 103) {
            long desiredPrimeKhz = primeCluster.freqsKhz[primeCluster.currentCapIdx];
            boolean extCpuClamp;
            if (oemDynamicCpuScaling) {
                // On OEMs whose PowerHAL moves scaling_max_freq dynamically, ONLY trust kernel
                // cooling_device or sustained high-load LMH cur_freq drop at >= 90C
                extCpuClamp = maxCpuCooling > 0
                        || (cpuHotTempC >= 90 && (primeLoadPct >= 80 || perfLoadPct >= 80)
                            && primeCurKhz > 0 && primeCurKhz < (long) (desiredPrimeKhz * 0.78));
            } else {
                extCpuClamp = maxCpuCooling > 0
                        || (primeReadMaxKhz > 0 && primeReadMaxKhz < desiredPrimeKhz - 150000L)
                        || (primeLoadPct >= 85 && primeCurKhz > 0 && primeCurKhz < (long) (desiredPrimeKhz * 0.80) && cpuHotTempC >= 88);
            }
            if (extCpuClamp) {
                cpuCliffConfirmTicks++;
                sawCpuThermalClamp = true;
                if (cpuCliffConfirmTicks >= 2 && (learnedCpuCliffC == 0 || cpuHotTempC < learnedCpuCliffC)) {
                    learnedCpuCliffC = cpuHotTempC;
                    RootThermalManager.saveLearnedCpuCliff(appContext, learnedCpuCliffC);
                    logEvent("LEARNED CPU cliff=" + learnedCpuCliffC + "C -> target=" + (learnedCpuCliffC - 3) + "C");
                }
            } else {
                cpuCliffConfirmTicks = 0;
            }
        } else {
            cpuCliffConfirmTicks = 0;
        }

        // GPU cliff: NEVER mistake our own devfreq/max_freq cap (which Adreno KGSL mirrors into
        // thermal_pwrlevel) for an external OEM throttle!
        boolean gpuAtFullCap = (gpuFreqsHz == null || gpuFreqsHz.length == 0 || gpuCapIdx >= gpuFreqsHz.length - 1);
        long ourGpuCapHz = (gpuFreqsHz != null && gpuCapIdx >= 0 && gpuCapIdx < gpuFreqsHz.length) ? gpuFreqsHz[gpuCapIdx] : 0L;
        boolean extGpuClamp = maxGpuCooling > 0
                || (gpuAtFullCap && gpuThermalPwr > 0)
                || (ourGpuCapHz > 0 && gpuReadMaxHz > 0 && gpuReadMaxHz < (long) (ourGpuCapHz * 0.92));
        if (extGpuClamp) {
            gpuCliffConfirmTicks++;
            sawGpuThermalClamp = true;
            if (gpuCliffConfirmTicks >= 2) {
                if (gpuTempC >= 80 && (learnedGpuCliffC == 0 || gpuTempC < learnedGpuCliffC)) {
                    learnedGpuCliffC = gpuTempC;
                    RootThermalManager.saveLearnedGpuCliff(appContext, learnedGpuCliffC);
                    logEvent("LEARNED GPU cliff=" + learnedGpuCliffC + "C -> target=" + (learnedGpuCliffC - 3) + "C");
                }
                if (battTempC >= 40.0f && (learnedBattCliffC <= 0f || battTempC < learnedBattCliffC)) {
                    learnedBattCliffC = battTempC;
                    RootThermalManager.saveLearnedBattCliff(appContext, learnedBattCliffC);
                    logEvent("LEARNED BATT cliff=" + String.format(Locale.ENGLISH, "%.1f", learnedBattCliffC) + "C");
                }
            }
        } else {
            gpuCliffConfirmTicks = 0;
        }

        // ---- 2. Compute Effective Targets ----
        int cpuTargetC;
        if (cfg.manualCpuTargetC >= 78 && cfg.manualCpuTargetC <= 98) {
            cpuTargetC = cfg.manualCpuTargetC;
        } else if (RootThermalManager.MODE_MAX.equals(cfg.mode) && learnedCpuCliffC == 0) {
            cpuTargetC = 97;
        } else {
            int base = cfg.defaultCpuTargetC();
            cpuTargetC = learnedCpuCliffC > 0 ? Math.min(base, learnedCpuCliffC - 2) : base;
            cpuTargetC = Math.max(84, Math.min(cpuTargetC, 97));
        }
        int gpuTargetC;
        if (RootThermalManager.MODE_MAX.equals(cfg.mode) && learnedGpuCliffC == 0) {
            gpuTargetC = 95;
        } else {
            gpuTargetC = learnedGpuCliffC > 0
                    ? Math.max(85, Math.min(cfg.defaultGpuTargetC(), learnedGpuCliffC - 2))
                    : cfg.defaultGpuTargetC();
        }
        float battTargetC = (cfg.manualBattTargetC >= 38 && cfg.manualBattTargetC <= 44)
                ? (float) cfg.manualBattTargetC
                : cfg.defaultBattTargetC();
        if (learnedBattCliffC >= 40.0f && cfg.manualBattTargetC == 0) {
            battTargetC = Math.min(battTargetC, Math.max(39.5f, learnedBattCliffC - 1.5f));
        }

        // ---- 3. Universal Cooler-Aware PD Per-Rail Control (Sole MHz Authority) ----
        long nowCtrlMs = System.currentTimeMillis();

        // Layer 2: Detect OEM upward cap overshoot (e.g., OnePlus daemon wiping devfreq/max_freq
        // back up from 726 -> 1100 MHz). Immediately re-lock our existing cap on all KGSL nodes
        // instead of letting our own balancer mis-blame our cap and ratchet it down to 500 MHz!
        boolean gpuOemOvershoot = ourGpuCapHz > 0L && gpuCapIdx >= 0
                && ((gpuReadMaxHz > ourGpuCapHz + 20_000_000L) || (gpuCurHz > ourGpuCapHz + 20_000_000L));
        if (gpuOemOvershoot) {
            applyGpuCapIdx(gpuCapIdx);
            gpuOemOvershootHoldUntilMs = nowCtrlMs + 2500L;
            logEvent("RE-LOCKED GPU cap=" + hzToMhz(ourGpuCapHz) + "MHz (OEM overshoot ext="
                    + hzToMhz(gpuReadMaxHz) + "MHz cur=" + hzToMhz(gpuCurHz) + "MHz @ " + gpuTempC + "C)");
        }
        boolean gpuInOvershootHold = nowCtrlMs < gpuOemOvershootHoldUntilMs;

        boolean hardDanger = battTempC >= HARD_BATT_LIMIT_C || cpuHotTempC >= HARD_CPU_LIMIT_C || gpuTempC >= HARD_GPU_LIMIT_C;
        boolean cpuOver = cpuHotTempC >= cpuTargetC;
        boolean gpuOver = gpuTempC >= gpuTargetC;
        boolean battOver = battTempC >= battTargetC;

        // Derivative (D-term) anticipation: catch rapid climbs 2C early, HOLD if already flat/falling!
        boolean cpuNeedTrim = (cpuOver && (cpuSlopeCPerSec > 0.05f || cpuHotTempC >= cpuTargetC + 2))
                || (cpuHotTempC >= cpuTargetC - 2 && cpuSlopeCPerSec >= 0.55f);
        boolean gpuNeedTrim = !gpuInOvershootHold
                && ((gpuOver && (gpuSlopeCPerSec > 0.05f || gpuTempC >= gpuTargetC + 2))
                    || (gpuTempC >= gpuTargetC - 2 && gpuSlopeCPerSec >= 0.55f));
        boolean battNeedTrim = battOver && (battSlopeCPerSec > 0.01f || battTempC >= battTargetC + 0.5f);

        String stateLabel = gpuOemOvershoot ? "RELOCK GPU" : "OPTIMAL";
        if (hardDanger) {
            stateLabel = "SAFETY GUARD";
            if (cpuHotTempC >= HARD_CPU_LIMIT_C || battTempC >= HARD_BATT_LIMIT_C) {
                stepPrimeCap(-2);
                if (perfTempC >= HARD_CPU_LIMIT_C) stepPerfCap(-1);
                cpuCooldownTicks = 0;
            }
            if ((gpuTempC >= HARD_GPU_LIMIT_C && (!gpuInOvershootHold || gpuTempC >= HARD_GPU_LIMIT_C + 2))
                    || battTempC >= HARD_BATT_LIMIT_C) {
                stepGpuCap(-2, true);
                gpuCooldownTicks = 0;
                lastGpuTrimMs = nowCtrlMs;
            }
        } else if (cpuNeedTrim || gpuNeedTrim || battNeedTrim) {
            if (cpuNeedTrim) {
                stepPrimeCap(-1);
                if (perfTempC >= cpuTargetC && perfTempC > primeTempC + 1) stepPerfCap(-1);
                cpuCooldownTicks = 0;
                stateLabel = cpuOver ? "CPU GUARD" : "CPU PREEMPT";
            }
            if (gpuNeedTrim) {
                stepGpuCap(-1, false);
                gpuCooldownTicks = 0;
                lastGpuTrimMs = nowCtrlMs;
                stateLabel = cpuNeedTrim ? "CPU+GPU GUARD" : (gpuOver ? "GPU GUARD" : "GPU PREEMPT");
            }
            if (battNeedTrim && !cpuNeedTrim && !gpuNeedTrim) {
                cpuCooldownTicks = 0;
                gpuCooldownTicks = 0;
                // Package heat limit: trim the NON-BOTTLENECK chip first!
                if (gpuBusyPct >= 88 && primeLoadPct < 78) {
                    stepPrimeCap(-1);
                    stateLabel = "BALANCING (CPU->GPU)";
                } else if (primeLoadPct >= 82 && gpuBusyPct > 0 && gpuBusyPct < 80) {
                    stepGpuCap(-1, false);
                    lastGpuTrimMs = nowCtrlMs;
                    stateLabel = "BALANCING (GPU->CPU)";
                } else {
                    if ((stepCounter++ & 1) == 0) stepPrimeCap(-1);
                    else {
                        stepGpuCap(-1, false);
                        lastGpuTrimMs = nowCtrlMs;
                    }
                    stateLabel = "BATT EQUILIBRIUM";
                }
            }
        } else if (cpuOver || gpuOver || battOver) {
            // Right at target with flat/falling slope (cooler or vapor chamber holding equilibrium) -> HOLD!
            stateLabel = coolerDetected ? "COOLER HOLD" : "HOLD EQUILIBRIUM";
        }

        // Layer 3: Decoupled per-rail recovery with adaptive equilibrium damping:
        // Hold 15s when hovering near target (prevents sawtooth), but recover swiftly (4s / 3 ticks)
        // whenever GPU has genuinely cooled >= 6C below target so it never stays trapped low!
        boolean battCool = (battTempC <= 0f || battTempC <= battTargetC - 0.6f);
        if (!hardDanger && battCool) {
            boolean cpuClearlyCool = !cpuNeedTrim && !cpuOver
                    && (cpuHotTempC == 0 || (cpuHotTempC <= cpuTargetC - 3 && cpuSlopeCPerSec <= 0.10f));
            if (cpuClearlyCool) {
                cpuCooldownTicks++;
                if (cpuCooldownTicks >= 3) {
                    stepPrimeCap(+1);
                    stepPerfCap(+1);
                    cpuCooldownTicks = 0;
                }
            } else {
                cpuCooldownTicks = 0;
            }

            boolean gpuVeryCool = (gpuTempC > 0 && gpuTempC <= gpuTargetC - 6 && gpuSlopeCPerSec <= 0.05f);
            long reqGpuDwellMs = gpuVeryCool ? 4_000L : 15_000L;
            int reqGpuTicks = gpuVeryCool ? 3 : 6;
            boolean gpuDwellClear = (lastGpuTrimMs == 0L) || ((nowCtrlMs - lastGpuTrimMs) >= reqGpuDwellMs);
            boolean gpuClearlyCool = !gpuNeedTrim && !gpuOver && !gpuInOvershootHold && gpuDwellClear
                    && (gpuTempC == 0 || (gpuTempC <= gpuTargetC - 4 && gpuSlopeCPerSec <= 0.05f));
            if (gpuClearlyCool) {
                gpuCooldownTicks++;
                if (gpuCooldownTicks >= reqGpuTicks) {
                    stepGpuCap(+1, false);
                    gpuCooldownTicks = 0;
                }
            } else {
                gpuCooldownTicks = 0;
            }
        }

        // ---- 4. Anti-Sticky OEM Release (Sole MHz Authority: clear OEM downward clamps below our cap) ----
        boolean safeGpuUnstick = cfg.antiSticky && !hardDanger
                && (battTempC <= 0f || battTempC < battTargetC - 0.5f)
                && (gpuTempC == 0 || gpuTempC < HARD_GPU_LIMIT_C - 1);
        if (safeGpuUnstick) {
            // Only unstick GPU if OEM actually clamped GPU lower than our cap (or stuck tpwr while we want full speed)
            boolean gpuStuck = (gpuAtFullCap && gpuIsKgsl && gpuThermalPwr > 0)
                    || (ourGpuCapHz > 0 && gpuReadMaxHz > 0 && gpuReadMaxHz < (long) (ourGpuCapHz * 0.90));
            if (gpuStuck) {
                boolean released = false;
                if (gpuIsKgsl && gpuThermalPwrPath != null && gpuThermalPwr > 0) {
                    released |= writeSysfsSafe(gpuThermalPwrPath, "0");
                }
                if (gpuCapIdx >= 0) {
                    released |= applyGpuCapIdx(gpuCapIdx);
                }
                if (released) {
                    antiStickyReleases++;
                    sawGpuThermalClamp = false;
                    stateLabel = "UNSTUCK GPU";
                    logEvent("UNSTUCK GPU tpwr=" + gpuThermalPwr + " ext=" + hzToMhz(gpuReadMaxHz)
                            + "MHz -> cap=" + hzToMhz(ourGpuCapHz) + "MHz @ " + gpuTempC + "C");
                }
            }
        }

        boolean safeCpuUnstick = cfg.antiSticky && !hardDanger
                && (!oemDynamicCpuScaling || sawCpuThermalClamp)
                && (battTempC <= 0f || battTempC < battTargetC - 0.5f)
                && (cpuHotTempC == 0 || cpuHotTempC <= cpuTargetC - 2);
        if (safeCpuUnstick) {
            if (primeCluster != null) {
                long wantPrimeKhz = primeCluster.freqsKhz[primeCluster.currentCapIdx];
                if (primeReadMaxKhz > 0 && primeReadMaxKhz < wantPrimeKhz - 150000L) {
                    if (writeSysfsSafe(primeCluster.policyPath + "/scaling_max_freq", String.valueOf(wantPrimeKhz))) {
                        antiStickyReleases++;
                        sawCpuThermalClamp = false;
                        stateLabel = "UNSTUCK CPU";
                    }
                }
            }
            if (perfCluster != null && perfCluster.freqsKhz.length > 0 && !oemDynamicCpuScaling) {
                long topPerfKhz = perfCluster.freqsKhz[perfCluster.freqsKhz.length - 1];
                if (perfReadMaxKhz > 0 && perfReadMaxKhz < topPerfKhz - 150000L) {
                    if (writeSysfsSafe(perfCluster.policyPath + "/scaling_max_freq", String.valueOf(topPerfKhz))) {
                        antiStickyReleases++;
                        stateLabel = "UNSTUCK CPU";
                    }
                }
            }
        }

        // ---- 4b. Pillar 2: WALT Hispeed Thermal Auto-Revert / Re-Enable (with wide hysteresis) ----
        boolean wantWaltHispeed = cfg.waltPrime
                && (RootThermalManager.MODE_BALANCED.equals(cfg.mode) || RootThermalManager.MODE_MAX.equals(cfg.mode));
        if (waltHispeedApplied && (!wantWaltHispeed || hardDanger || (cpuHotTempC > 0 && cpuHotTempC >= cpuTargetC - 2))) {
            revertWaltHispeedAssist("cpu=" + cpuHotTempC + "C_tgt=" + cpuTargetC + "C");
            lastWaltRevertMs = nowCtrlMs;
        } else if (wantWaltHispeed && (!waltHispeedApplied || !cfg.mode.equals(waltHispeedMode))
                && !hardDanger
                && (cpuHotTempC == 0 || cpuHotTempC <= cpuTargetC - 6)
                && (lastWaltRevertMs == 0L || (nowCtrlMs - lastWaltRevertMs) >= 15_000L)) {
            applyWaltHispeedAssist(cfg.mode);
        }

        // ---- 4c. Sample Live Game FPS & NPU Telemetry (used by Pillar 1 & session log) ----
        float liveFps = 0f;
        boolean npuUsed = false;
        String npuBackend = "off";
        String npuSync = "";
        float npuHtpMs = 0f;
        float npuGpuMs = 0f;
        String upRes = "";
        GameTelemetrySupplier sup = this.telemetrySupplier;
        if (sup != null) {
            try {
                GameTelemetry gt = sup.sample();
                if (gt != null) {
                    liveFps = gt.fps;
                    npuUsed = gt.npuActive;
                    if (!gt.npuBackend.isEmpty()) npuBackend = gt.npuBackend;
                    if (!gt.npuSync.isEmpty()) npuSync = gt.npuSync;
                    npuHtpMs = gt.npuHtpMs;
                    npuGpuMs = gt.npuGpuMs;
                    if (!gt.renderRes.isEmpty() && !gt.outputRes.isEmpty()) {
                        upRes = gt.renderRes + "->" + gt.outputRes;
                    }
                    long nowMs = System.currentTimeMillis();
                    if (gt.npuDispatches > 0) {
                        if (prevNpuDispatches >= 0 && gt.npuDispatches > prevNpuDispatches && nowMs > prevNpuSampleMs + 250) {
                            derivedDispatchFps = (float) ((gt.npuDispatches - prevNpuDispatches) * 1000.0 / (nowMs - prevNpuSampleMs));
                        }
                        prevNpuDispatches = gt.npuDispatches;
                        prevNpuSampleMs = nowMs;
                    }
                    if (liveFps <= 0.1f && derivedDispatchFps > 0.5f && derivedDispatchFps < 300f) {
                        liveFps = derivedDispatchFps;
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (liveFps > 0.5f) {
            sawFpsTelemetry = true;
        }

        // ---- 4d. Pillar 1: Closed-Loop GPU Demand Floor ("Anti-Laziness" GMU Assist) ----
        if (hasGpuFloorControl()) {
            boolean floorEnabledForMode = RootThermalManager.MODE_BALANCED.equals(cfg.mode)
                    || RootThermalManager.MODE_MAX.equals(cfg.mode);
            long gpuMaxHz = gpuFreqsHz[gpuFreqsHz.length - 1];
            double floorPct = RootThermalManager.MODE_MAX.equals(cfg.mode) ? 0.88 : 0.70;
            int modeMaxFloorIdx = highestGpuStepAtOrBelowHz((long) (gpuMaxHz * floorPct));
            // Never fight the thermal ceiling: floor must always remain <= gpuCapIdx - 1
            int allowedFloorMaxIdx = Math.max(origGpuFloorIdx, Math.min(modeMaxFloorIdx, Math.max(origGpuFloorIdx, gpuCapIdx - 1)));

            boolean instantRelease = !floorEnabledForMode
                    || hardDanger
                    || gpuBusyPct < 55
                    || (sawFpsTelemetry && liveFps < 3.0f)
                    || (gpuTempC > 0 && gpuTempC >= gpuTargetC - 1)
                    || (cpuHotTempC > 0 && cpuHotTempC >= cpuTargetC)
                    || (battTempC > 0f && battTempC >= battTargetC);

            if (instantRelease) {
                if (gpuFloorIdx > origGpuFloorIdx) {
                    setGpuFloorIdx(origGpuFloorIdx);
                }
                gpuFloorUpTicks = 0;
                gpuFloorDownTicks = 0;
                gpuFloorDriftTicks = 0;
            } else {
                // Clamp immediately if thermal ceiling stepped down
                if (gpuFloorIdx > allowedFloorMaxIdx) {
                    setGpuFloorIdx(allowedFloorMaxIdx);
                    gpuFloorUpTicks = 0;
                    gpuFloorDriftTicks = 0;
                }

                int busyStepUpThresh = RootThermalManager.MODE_MAX.equals(cfg.mode) ? 78 : 82;
                boolean atRefreshCap = sawFpsTelemetry
                        && (Math.abs(liveFps - 60.0f) <= 0.6f || Math.abs(liveFps - 120.0f) <= 0.6f)
                        && gpuBusyPct < 88;
                boolean active3d = !sawFpsTelemetry || (liveFps > 5.0f && !atRefreshCap);
                boolean coolEnoughForFloor = (gpuTempC == 0 || gpuTempC <= gpuTargetC - 4)
                        && (cpuHotTempC == 0 || cpuHotTempC <= cpuTargetC - 3)
                        && (battTempC <= 0f || battTempC <= battTargetC - 1.5f);
                long allowedFloorCapHz = gpuFreqsHz[allowedFloorMaxIdx];
                long curCapHz = (gpuCapIdx >= 0 && gpuCapIdx < gpuFreqsHz.length) ? gpuFreqsHz[gpuCapIdx] : gpuMaxHz;
                boolean gmuLeavingClocks = gpuCurHz > 0L
                        && gpuCurHz < allowedFloorCapHz - 1_000_000L
                        && gpuCurHz < curCapHz - 1_000_000L
                        && gpuFloorIdx < allowedFloorMaxIdx;

                // Re-assert min_clock_mhz if OEM daemon (e.g. OxygenOS gameopt-service) silently wiped it
                // while we are cool, actively rendering, and GPU clock dropped below our active floor!
                if (gpuFloorIdx > origGpuFloorIdx && active3d && gpuBusyPct >= busyStepUpThresh && coolEnoughForFloor
                        && gpuCurHz > 0L && gpuCurHz < gpuFreqsHz[gpuFloorIdx] - 20_000_000L) {
                    gpuFloorDriftTicks++;
                    if (gpuFloorDriftTicks >= 2) {
                        setGpuFloorIdx(gpuFloorIdx, true);
                        gpuFloorDriftTicks = 0;
                    }
                } else {
                    gpuFloorDriftTicks = 0;
                }

                if (active3d && gpuBusyPct >= busyStepUpThresh && gmuLeavingClocks && coolEnoughForFloor) {
                    gpuFloorUpTicks++;
                    gpuFloorDownTicks = 0;
                    if (gpuFloorUpTicks >= 2) {
                        int targetIdx;
                        if (gpuFloorIdx == origGpuFloorIdx) {
                            // Jump straight to the first step above current GPU clock (skip 160..578 MHz ramp)
                            targetIdx = Math.min(allowedFloorMaxIdx, Math.max(origGpuFloorIdx + 1, nextGpuStepAboveHz(gpuCurHz)));
                        } else {
                            targetIdx = Math.min(allowedFloorMaxIdx, gpuFloorIdx + 1);
                        }
                        if (targetIdx > gpuFloorIdx) {
                            setGpuFloorIdx(targetIdx);
                        }
                        gpuFloorUpTicks = 0;
                    }
                } else {
                    if (gpuBusyPct < 74 || !coolEnoughForFloor || !active3d) {
                        gpuFloorUpTicks = 0;
                    }
                    if (gpuFloorIdx > origGpuFloorIdx && gpuBusyPct < 68) {
                        gpuFloorDownTicks++;
                        if (gpuFloorDownTicks >= 3) {
                            setGpuFloorIdx(gpuFloorIdx - 1);
                            gpuFloorDownTicks = 0;
                        }
                    } else {
                        gpuFloorDownTicks = 0;
                    }
                }
            }
        }

        // ---- 5. Publish Live Telemetry ----
        int primeCapMhz = primeCluster != null ? (int) (primeCluster.freqsKhz[primeCluster.currentCapIdx] / 1000L) : 0;
        int primeMaxMhz = primeCluster != null ? (int) (primeCluster.freqsKhz[primeCluster.freqsKhz.length - 1] / 1000L) : 0;
        int gpuCapMhz = (gpuFreqsHz != null && gpuCapIdx >= 0) ? hzToMhz(gpuFreqsHz[gpuCapIdx]) : 0;
        int gpuFloorMhz = (gpuFreqsHz != null && gpuFloorIdx >= 0 && gpuFloorIdx < gpuFreqsHz.length) ? hzToMhz(gpuFreqsHz[gpuFloorIdx]) : 0;
        int gpuMaxMhz = (gpuFreqsHz != null && gpuFreqsHz.length > 0) ? hzToMhz(gpuFreqsHz[gpuFreqsHz.length - 1]) : 0;

        lastStatus = new LiveStatus(
                true, true, cfg.mode, stateLabel,
                primeTempC, perfTempC, gpuTempC, npuTempC,
                battTempC, powerWatts,
                primeLoadPct, perfLoadPct, gpuBusyPct,
                (int) (primeCurKhz / 1000L), primeCapMhz, primeMaxMhz,
                hzToMhz(gpuCurHz), gpuCapMhz, gpuMaxMhz,
                cpuTargetC, battTargetC,
                learnedCpuCliffC, learnedGpuCliffC, learnedBattCliffC,
                bypassActive, waltApplied || waltHispeedApplied, antiStickyReleases
        );

        // Only format & write diagnostic telemetry when explicitly enabled (OFF by default for end users!)
        if (sessionLogFile != null) {
            logTickCount++;
            int curPIdx = primeCluster != null ? primeCluster.currentCapIdx : -1;
            boolean changed = !stateLabel.equals(lastLoggedState)
                    || curPIdx != lastLoggedPrimeCapIdx
                    || gpuCapIdx != lastLoggedGpuCapIdx
                    || gpuFloorIdx != lastLoggedGpuFloorIdx;
            if (changed || (logTickCount % 4) == 1) {
                lastLoggedState = stateLabel;
                lastLoggedPrimeCapIdx = curPIdx;
                lastLoggedGpuCapIdx = gpuCapIdx;
                lastLoggedGpuFloorIdx = gpuFloorIdx;
                String syncTag = npuSync.isEmpty() ? "" : ("," + npuSync);
                String npuSummary = npuUsed
                        ? String.format(Locale.ENGLISH, "ON(%s%s,htp=%.2fms,gpuUp=%.2fms,%dC%s)",
                                npuBackend.replace(' ', '_'), syncTag, npuHtpMs, npuGpuMs, npuTempC,
                                upRes.isEmpty() ? "" : "," + upRes)
                        : String.format(Locale.ENGLISH, "OFF(%s%s,%dC)", npuBackend.replace(' ', '_'), syncTag, npuTempC);
                appendSessionLogLine(String.format(Locale.ENGLISH,
                        "t=%.1fs fps=%.1f state=%s prime=%dC(cur=%d,cap=%d,ext=%d,ld=%d%%) "
                                + "perf=%dC(ext=%d,ld=%d%%) gpu=%dC(cur=%d,flr=%d,cap=%d,ext=%d,busy=%d%%,tpwr=%d) "
                                + "npu=%s batt=%.1fC W=%.1f dT[c=%+.2f,g=%+.2f,b=%+.2f] cooler=%d "
                                + "cool[c=%d,g=%d] tgt[c=%d,g=%d,b=%.1f] cliff[c=%d,g=%d,b=%.1f] unstuck=%d",
                        (System.currentTimeMillis() - sessionStartMs) / 1000.0,
                        liveFps,
                        stateLabel.replace(' ', '_'),
                        primeTempC, (int) (primeCurKhz / 1000L), primeCapMhz, (int) (primeReadMaxKhz / 1000L), primeLoadPct,
                        perfTempC, (int) (perfReadMaxKhz / 1000L), perfLoadPct,
                        gpuTempC, hzToMhz(gpuCurHz), gpuFloorMhz, gpuCapMhz, hzToMhz(gpuReadMaxHz), gpuBusyPct, gpuThermalPwr,
                        npuSummary, battTempC, powerWatts, cpuSlopeCPerSec, gpuSlopeCPerSec, battSlopeCPerSec,
                        coolerDetected ? 1 : 0, maxCpuCooling, maxGpuCooling,
                        cpuTargetC, gpuTargetC, battTargetC,
                        learnedCpuCliffC, learnedGpuCliffC, learnedBattCliffC,
                        antiStickyReleases));
            }
        }
    }

    private void initSessionLog() {
        sessionStartMs = System.currentTimeMillis();
        logTickCount = 0;
        loggedBytes = 0;
        lastLoggedState = "";
        lastLoggedPrimeCapIdx = -1;
        lastLoggedGpuCapIdx = -1;
        lastLoggedGpuFloorIdx = -1;
        sawFpsTelemetry = false;
        sessionLogFile = null;
        if (!RootThermalManager.isDebugLogEnabled(appContext)) {
            RootThermalManager.deleteSessionLog(appContext);
            return;
        }
        try {
            File dir = appContext.getExternalFilesDir(null);
            if (dir == null) dir = appContext.getFilesDir();
            if (dir != null && !dir.exists()) dir.mkdirs();
            sessionLogFile = new File(dir, "root_thermal_session.log");
            String header = "=== Winlator RootThermalBalancer Session ===\n";
            try (FileOutputStream out = new FileOutputStream(sessionLogFile, false)) {
                byte[] b = header.getBytes(StandardCharsets.UTF_8);
                out.write(b);
                loggedBytes = b.length;
            }
        } catch (Throwable ignored) {
            sessionLogFile = null;
        }
    }

    private void logEvent(String msg) {
        if (sessionLogFile == null) return;
        Log.i(TAG, msg);
        appendSessionLogLine(String.format(Locale.ENGLISH,
                "t=%.1fs EVENT %s", (System.currentTimeMillis() - sessionStartMs) / 1000.0, msg));
    }

    private void appendSessionLogLine(String line) {
        if (sessionLogFile == null || loggedBytes >= MAX_LOG_BYTES) return;
        try (FileOutputStream out = new FileOutputStream(sessionLogFile, true)) {
            byte[] b = (line + "\n").getBytes(StandardCharsets.UTF_8);
            out.write(b);
            loggedBytes += b.length;
        } catch (Throwable ignored) {}
    }

    private void stepPrimeCap(int delta) {
        if (primeCluster == null || primeCluster.freqsKhz.length < 2) return;
        int minIdx = Math.max(0, (int) (primeCluster.freqsKhz.length * 0.50f));
        int maxIdx = primeCluster.freqsKhz.length - 1;
        int nextIdx = Math.max(minIdx, Math.min(maxIdx, primeCluster.currentCapIdx + delta));
        if (nextIdx == primeCluster.currentCapIdx) return;
        long khz = primeCluster.freqsKhz[nextIdx];
        if (writeSysfsSafe(primeCluster.policyPath + "/scaling_max_freq", String.valueOf(khz))) {
            primeCluster.currentCapIdx = nextIdx;
        }
    }

    private void stepPerfCap(int delta) {
        if (perfCluster == null || perfCluster.freqsKhz.length < 2) return;
        int minIdx = Math.max(0, (int) (perfCluster.freqsKhz.length * 0.65f));
        int maxIdx = perfCluster.freqsKhz.length - 1;
        int nextIdx = Math.max(minIdx, Math.min(maxIdx, perfCluster.currentCapIdx + delta));
        if (nextIdx == perfCluster.currentCapIdx) return;
        long khz = perfCluster.freqsKhz[nextIdx];
        if (writeSysfsSafe(perfCluster.policyPath + "/scaling_max_freq", String.valueOf(khz))) {
            perfCluster.currentCapIdx = nextIdx;
        }
    }

    private boolean applyGpuCapIdx(int idx) {
        if (gpuFreqsHz == null || idx < 0 || idx >= gpuFreqsHz.length) return false;
        long freq = gpuFreqsHz[idx];
        boolean ok = false;
        if (gpuMaxFreqPath != null) {
            ok |= writeSysfsSafe(gpuMaxFreqPath, String.valueOf(freq));
        }
        // Layer 1 (Adreno KGSL): lock BOTH max_clock_mhz and max_pwrlevel alongside devfreq/max_freq
        // so OEM daemons resetting devfreq/max_freq or thermal_pwrlevel CANNOT overshoot our ceiling!
        // All nodes are 100% RAM-only under /sys/class/kgsl/kgsl-3d0/ and auto-restored on exit.
        if (gpuIsKgsl) {
            if (gpuMaxClockMhzPath != null) {
                int mhz = hzToMhz(freq);
                if (mhz > 0) ok |= writeSysfsSafe(gpuMaxClockMhzPath, String.valueOf(mhz));
            }
            if (gpuMaxPwrLevelPath != null) {
                int pwrLevel = (gpuFreqsHz.length - 1) - idx;
                ok |= writeSysfsSafe(gpuMaxPwrLevelPath, String.valueOf(pwrLevel));
            }
        }
        if (ok) {
            gpuCapIdx = idx;
        }
        return ok;
    }

    private void stepGpuCap(int delta, boolean allowDeepFloor) {
        if (gpuFreqsHz == null || gpuFreqsHz.length < 2 || gpuMaxFreqPath == null) return;
        float floorRatio = allowDeepFloor ? 0.38f : 0.48f; // Normal balance stops at ~578 MHz; deep safety can go lower
        int minIdx = Math.max(0, (int) (gpuFreqsHz.length * floorRatio));
        int maxIdx = gpuFreqsHz.length - 1;
        int nextIdx = Math.max(minIdx, Math.min(maxIdx, gpuCapIdx + delta));
        if (nextIdx == gpuCapIdx) return;
        // Always ensure GPU demand floor stays strictly below the new thermal ceiling before lowering max_freq
        if (delta < 0 && gpuFloorIdx >= nextIdx) {
            setGpuFloorIdx(Math.max(origGpuFloorIdx, nextIdx - 1));
            gpuFloorUpTicks = 0;
        }
        applyGpuCapIdx(nextIdx);
    }

    private static void appendTempReads(StringBuilder cmd, String tag, List<String> paths) {
        for (String p : paths) {
            cmd.append("echo \"").append(tag).append("|$(cat ").append(p).append(" 2>/dev/null)\"\n");
        }
    }

    private void parseCpuStatLine(String line, Map<Integer, Integer> outLoad) {
        String[] toks = line.split("\\s+");
        if (toks.length < 5 || !toks[0].startsWith("cpu")) return;
        int cpuId;
        try { cpuId = Integer.parseInt(toks[0].substring(3)); } catch (NumberFormatException e) { return; }
        long user = parseLongSafe(toks[1], 0L);
        long nice = parseLongSafe(toks[2], 0L);
        long sys = parseLongSafe(toks[3], 0L);
        long idle = parseLongSafe(toks[4], 0L);
        long iowait = toks.length > 5 ? parseLongSafe(toks[5], 0L) : 0L;
        long irq = toks.length > 6 ? parseLongSafe(toks[6], 0L) : 0L;
        long softirq = toks.length > 7 ? parseLongSafe(toks[7], 0L) : 0L;
        long total = user + nice + sys + idle + iowait + irq + softirq;
        long busy = total - idle - iowait;

        long[] prev = prevCpuTicks.get(cpuId);
        prevCpuTicks.put(cpuId, new long[] { busy, total });
        if (prev != null && total > prev[1]) {
            int pct = (int) Math.max(0L, Math.min(100L, ((busy - prev[0]) * 100L) / (total - prev[1])));
            outLoad.put(cpuId, pct);
        }
    }

    private static int averageClusterLoad(CpuCluster cluster, Map<Integer, Integer> perCpuLoad) {
        if (cluster == null || cluster.cpus == null || cluster.cpus.length == 0) return 0;
        int sum = 0, cnt = 0;
        for (int cpu : cluster.cpus) {
            Integer v = perCpuLoad.get(cpu);
            if (v != null) { sum += v; cnt++; }
        }
        return cnt > 0 ? sum / cnt : 0;
    }

    private static int parseTempC(String raw) {
        long v = parseLongSafe(raw, 0L);
        if (v <= 0L) return 0;
        if (v > 1000L) return (int) (v / 1000L);
        if (v > 200L) return (int) (v / 10L);
        return (int) v;
    }

    private static float computeWatts(long currentRaw, long voltageRaw) {
        if (currentRaw == 0L || voltageRaw <= 0L) return 0f;
        double amps = Math.abs((double) currentRaw);
        // Normalize uA vs mA
        if (amps > 20000.0) amps /= 1_000_000.0;
        else if (amps > 20.0) amps /= 1_000.0;

        double volts = (double) voltageRaw;
        // Normalize uV vs mV
        if (volts > 100000.0) volts /= 1_000_000.0;
        else if (volts > 100.0) volts /= 1_000.0;

        float w = (float) (amps * volts);
        return (w > 0.1f && w < 60.0f) ? w : 0f;
    }

    private static int hzToMhz(long freq) {
        if (freq <= 0L) return 0;
        if (freq > 10_000_000L) return (int) (freq / 1_000_000L);
        if (freq > 10_000L) return (int) (freq / 1_000L);
        return (int) freq;
    }

    private static int parseIntPercent(String raw) {
        if (raw == null) return 0;
        String clean = raw.replace("%", "").trim();
        return (int) Math.max(0L, Math.min(100L, parseLongSafe(clean, 0L)));
    }

    private static int[] parseIntList(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new int[0];
        String[] toks = raw.trim().split("\\s+");
        int[] out = new int[toks.length];
        int n = 0;
        for (String t : toks) {
            try { out[n++] = Integer.parseInt(t); } catch (NumberFormatException ignored) {}
        }
        return n == out.length ? out : Arrays.copyOf(out, n);
    }

    private static long[] parseSortedLongList(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new long[0];
        String[] toks = raw.trim().split("\\s+");
        List<Long> list = new ArrayList<>();
        for (String t : toks) {
            long v = parseLongSafe(t, 0L);
            if (v > 0L && !list.contains(v)) list.add(v);
        }
        Collections.sort(list);
        long[] out = new long[list.size()];
        for (int i = 0; i < list.size(); i++) out[i] = list.get(i);
        return out;
    }

    private static long parseLongSafe(String raw, long defVal) {
        if (raw == null) return defVal;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return defVal;
        }
    }
}
