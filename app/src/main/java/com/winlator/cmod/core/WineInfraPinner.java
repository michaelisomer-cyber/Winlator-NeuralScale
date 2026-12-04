package com.winlator.cmod.core;

import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight non-root CPU affinity helper for Wine background infrastructure.
 *
 * Keeps background Wine services and store launchers off Prime CPU cores so the game's
 * own threads (left completely untouched for the OS scheduler) have uncontested Prime headroom:
 *  - `wineserver` -> non-Prime Performance / Big cores (low IPC latency, off Prime cores)
 *  - Background Wine services & store helpers (`services.exe`, `steamwebhelper.exe`,
 *    `RockstarService.exe`, `SocialClubHelper.exe`, `pulseaudio`, etc.) -> Little / non-Prime cores
 *
 * Restores all modified thread affinities cleanly on stop().
 */
public final class WineInfraPinner {
    private static final String TAG = "WineInfraPinner";

    private static final String[] BG_INFRA_NAMES = {
            "services.exe", "plugplay.exe", "svchost.exe", "rpcss.exe",
            "winedevice.exe", "conhost.exe", "wineboot.exe",
            "steamwebhelper.exe", "socialclubhelper.exe", "rockstarservice.exe",
            "uplaywebcore.exe", "pulseaudio"
    };

    private final int myPid;
    private final int myUid;

    private int cpuTiers;
    private int allMask;
    private int perfMask;
    private int bgMask;

    private final Map<Integer, Integer> pinnedTaskRoles = new HashMap<>();
    private ScheduledExecutorService executor;
    private volatile boolean started;

    public WineInfraPinner() {
        this.myPid = Process.myPid();
        this.myUid = Process.myUid();
    }

    public synchronized void start() {
        if (started) return;
        discoverCpuTopology();
        if (cpuTiers < 2) return;

        started = true;
        executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "WineInfraPinner");
            t.setDaemon(true);
            return t;
        });
        executor.scheduleWithFixedDelay(this::tickSafe, 2000, 3000, TimeUnit.MILLISECONDS);
        Log.i(TAG, String.format(Locale.ENGLISH,
                "Started (tiers=%d perfMask=0x%x bgMask=0x%x)", cpuTiers, perfMask, bgMask));
    }

    public synchronized void stop() {
        started = false;
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        restoreAllPins();
    }

    private void discoverCpuTopology() {
        int cpuCount = Math.min(Runtime.getRuntime().availableProcessors(), 31);
        long[] freqs = new long[cpuCount];
        Set<Long> unique = new HashSet<>();
        int all = 0;
        for (int i = 0; i < cpuCount; i++) {
            all |= (1 << i);
            long f = readCpuMaxFreqKhz(i);
            freqs[i] = f;
            if (f > 0) unique.add(f);
        }
        allMask = all;
        List<Long> tiers = new ArrayList<>(unique);
        Collections.sort(tiers, Collections.reverseOrder());
        cpuTiers = tiers.size();

        if (cpuTiers < 2 || cpuCount < 3) {
            perfMask = all;
            bgMask = all;
            return;
        }

        long secondFreq = tiers.get(1);
        long lowFreq = tiers.get(tiers.size() - 1);

        int midMask = 0, lMask = 0;
        for (int i = 0; i < cpuCount; i++) {
            if (freqs[i] == secondFreq) midMask |= (1 << i);
            if (freqs[i] == lowFreq) lMask |= (1 << i);
        }

        // 2-tier (e.g. 2 Prime + 6 Perf): wineserver & bg -> non-Prime Perf cores
        // 3-tier (e.g. 1 Prime + 3 Big + 4 Little): wineserver -> Big cores, bg -> Little cores
        perfMask = midMask != 0 ? midMask : all;
        bgMask = lMask != 0 ? lMask : perfMask;
    }

    private static long readCpuMaxFreqKhz(int cpu) {
        String[] paths = {
                "/sys/devices/system/cpu/cpu" + cpu + "/cpufreq/cpuinfo_max_freq",
                "/sys/devices/system/cpu/cpu" + cpu + "/cpufreq/scaling_max_freq"
        };
        for (String p : paths) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(p)))) {
                String line = br.readLine();
                if (line != null && !line.trim().isEmpty()) {
                    return Long.parseLong(line.trim());
                }
            } catch (Throwable ignored) {}
        }
        return 0L;
    }

    private void tickSafe() {
        try {
            if (!started) return;
            tickPinning();
        } catch (Throwable t) {
            Log.w(TAG, "Tick error: " + t.getMessage());
        }
    }

    private void tickPinning() {
        Set<Integer> aliveTids = new HashSet<>();
        File procDir = new File("/proc");
        String[] entries = procDir.list();
        if (entries == null) return;

        for (String name : entries) {
            if (name.isEmpty() || !Character.isDigit(name.charAt(0))) continue;
            int pid;
            try {
                pid = Integer.parseInt(name);
            } catch (NumberFormatException ignored) {
                continue;
            }
            if (pid <= 0 || pid == myPid) continue;
            if (!isOwnUid(pid)) continue;

            String cmd = readCmdlineLower(pid);
            if (cmd.isEmpty()) continue;

            boolean isWineserver = cmd.contains("wineserver");
            boolean isBgInfra = !isWineserver && matchesAny(cmd, BG_INFRA_NAMES);
            if (!isWineserver && !isBgInfra) continue;

            int targetMask = isWineserver ? perfMask : bgMask;
            int[] tids = listProcessTids(pid);
            for (int tid : tids) {
                aliveTids.add(tid);
                Integer prev = pinnedTaskRoles.get(tid);
                if (prev == null || prev != targetMask) {
                    if (ProcessHelper.setTaskAffinitySafe(tid, targetMask) == 0) {
                        pinnedTaskRoles.put(tid, targetMask);
                    }
                }
            }
        }
        pinnedTaskRoles.keySet().retainAll(aliveTids);
    }

    private void restoreAllPins() {
        if (pinnedTaskRoles.isEmpty()) return;
        for (Integer tid : new ArrayList<>(pinnedTaskRoles.keySet())) {
            ProcessHelper.setTaskAffinitySafe(tid, allMask);
        }
        pinnedTaskRoles.clear();
    }

    private boolean isOwnUid(int pid) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream("/proc/" + pid + "/status")))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith("Uid:")) {
                    String[] parts = line.substring(4).trim().split("\\s+");
                    return parts.length > 0 && Integer.parseInt(parts[0]) == myUid;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static String readCmdlineLower(int pid) {
        try (FileInputStream in = new FileInputStream("/proc/" + pid + "/cmdline")) {
            byte[] buf = new byte[512];
            int n = in.read(buf);
            if (n <= 0) return "";
            StringBuilder sb = new StringBuilder(n);
            for (int i = 0; i < n; i++) {
                sb.append(buf[i] == 0 ? ' ' : (char) (buf[i] & 0xFF));
            }
            return sb.toString().toLowerCase(Locale.ENGLISH);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int[] listProcessTids(int pid) {
        File taskDir = new File("/proc/" + pid + "/task");
        String[] list = taskDir.list();
        if (list == null || list.length == 0) return new int[] { pid };
        int[] out = new int[list.length];
        int count = 0;
        for (String s : list) {
            if (!s.isEmpty() && Character.isDigit(s.charAt(0))) {
                try {
                    out[count++] = Integer.parseInt(s);
                } catch (NumberFormatException ignored) {}
            }
        }
        return count == out.length ? out : Arrays.copyOf(out, count);
    }

    private static boolean matchesAny(String haystack, String[] needles) {
        for (String needle : needles) {
            if (haystack.contains(needle)) return true;
        }
        return false;
    }
}
