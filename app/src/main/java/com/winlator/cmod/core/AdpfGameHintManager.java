package com.winlator.cmod.core;

import android.app.GameManager;
import android.app.GameState;
import android.content.Context;
import android.os.Build;
import android.os.PerformanceHintManager;
import android.os.Process;
import android.util.Log;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Zero-root Android Dynamic Performance Framework (ADPF) + GameManager Hint Coordinator.
 *
 * Helps non-rooted users on Qualcomm Snapdragon (Adreno GMU DCVS / perf2-hal) and OEM GameOpt
 * devices (OnePlus OxygenOS, Samsung Game Booster, Xiaomi Game Turbo) avoid sleepy GPU / WALT
 * clocks during Winlator gameplay:
 *  - Android 13+ (API 33+): Signals GameManager.setGameState(GAME_STATE_GAMEPLAY_UNINTERRUPTIBLE)
 *    during active 3D rendering and drops back to GAME_STATE_NONE when paused/backgrounded.
 *  - Android 12+ (API 31+): Maintains an ADPF PerformanceHintManager.Session reporting live frame
 *    duration vs. target duration (e.g., 16.67 ms for uncapped 60 FPS, or 1/fpsLimit when capped),
 *    stopping reports automatically during menus/loading screens so clocks drop back to idle.
 */
public final class AdpfGameHintManager {
    private static final String TAG = "AdpfGameHintManager";

    static final long DEFAULT_UNCAPPED_TARGET_NS = 16_666_666L; // 60 FPS budget
    static final long MIN_WORK_DURATION_NS = 4_000_000L;        // 4 ms floor (250 FPS)
    static final long MAX_WORK_DURATION_NS = 120_000_000L;      // 120 ms cap (~8.3 FPS)

    public interface TelemetryProvider {
        float sampleLiveFps();
        int getTargetFpsLimit();
    }

    private final Context appContext;
    private final int uiThreadTid;
    private volatile TelemetryProvider telemetryProvider;
    private volatile boolean running;
    private volatile boolean paused;

    private ScheduledExecutorService executor;
    private PerformanceHintManager.Session hintSession;
    private long currentTargetNs = DEFAULT_UNCAPPED_TARGET_NS;
    private int idleTicks = 0;
    private int lastGameStateMode = -1;

    public AdpfGameHintManager(Context context) {
        this.appContext = context.getApplicationContext();
        this.uiThreadTid = Process.myTid();
    }

    public synchronized void start(TelemetryProvider provider) {
        this.telemetryProvider = provider;
        if (running) return;
        running = true;
        paused = false;
        idleTicks = 0;

        applyGameStateSafe(true, false);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            executor = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "AdpfGameHint");
                t.setDaemon(true);
                return t;
            });
            executor.scheduleWithFixedDelay(this::tickSafe, 500, 500, TimeUnit.MILLISECONDS);
        }
    }

    public synchronized void onResume() {
        paused = false;
        if (!running) return;
        idleTicks = 0;
        applyGameStateSafe(true, false);
    }

    public synchronized void onPause() {
        paused = true;
        if (!running) return;
        applyGameStateSafe(false, false);
        if (executor != null && !executor.isShutdown()) {
            executor.execute(this::closeHintSessionSafe);
        } else {
            closeHintSessionSafe();
        }
    }

    public synchronized void onFpsLimitChanged() {
        if (!running || paused || executor == null || executor.isShutdown()) return;
        executor.execute(this::tickSafe);
    }

    public synchronized void stop() {
        running = false;
        paused = true;
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
        closeHintSessionSafe();
        applyGameStateSafe(false, false);
    }

    static long computeTargetDurationNs(int fpsLimit) {
        if (fpsLimit <= 0) return DEFAULT_UNCAPPED_TARGET_NS;
        int clamped = Math.max(15, Math.min(144, fpsLimit));
        return 1_000_000_000L / clamped;
    }

    static long computeActualDurationNs(float liveFps) {
        if (!Float.isFinite(liveFps) || liveFps <= 0.5f) return 0L;
        long ns = (long) (1_000_000_000.0 / liveFps);
        return Math.max(MIN_WORK_DURATION_NS, Math.min(MAX_WORK_DURATION_NS, ns));
    }

    private void tickSafe() {
        try {
            if (!running || paused || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
            TelemetryProvider tp = this.telemetryProvider;
            if (tp == null) return;

            int fpsLimit = tp.getTargetFpsLimit();
            float liveFps = tp.sampleLiveFps();
            long targetNs = computeTargetDurationNs(fpsLimit);

            if (liveFps > 5.0f) {
                idleTicks = 0;
                applyGameStateSafe(true, false);
                ensureHintSession(targetNs);
                if (hintSession != null) {
                    if (targetNs != currentTargetNs) {
                        hintSession.updateTargetWorkDuration(targetNs);
                        currentTargetNs = targetNs;
                    }
                    long actualNs = computeActualDurationNs(liveFps);
                    if (actualNs > 0L) {
                        hintSession.reportActualWorkDuration(actualNs);
                    }
                }
            } else if (liveFps < 3.0f) {
                idleTicks++;
                if (idleTicks >= 3) {
                    // Menu / pause / loading screen -> stop boosting so clocks relax cleanly
                    closeHintSessionSafe();
                    applyGameStateSafe(true, true);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "ADPF tick error: " + t.getMessage());
        }
    }

    private void ensureHintSession(long targetNs) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hintSession != null) return;
        try {
            PerformanceHintManager mgr = appContext.getSystemService(PerformanceHintManager.class);
            if (mgr == null) return;
            int myTid = Process.myTid();
            int[] tids = (uiThreadTid > 0 && uiThreadTid != myTid)
                    ? new int[] { uiThreadTid, myTid }
                    : new int[] { myTid };
            hintSession = mgr.createHintSession(tids, targetNs);
            currentTargetNs = targetNs;
            if (hintSession != null) {
                Log.i(TAG, "ADPF PerformanceHintSession active (target=" + (targetNs / 1_000_000L) + "ms)");
            }
        } catch (Throwable t) {
            Log.w(TAG, "ADPF createHintSession unavailable: " + t.getMessage());
            hintSession = null;
        }
    }

    private void closeHintSessionSafe() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return;
        PerformanceHintManager.Session s = hintSession;
        hintSession = null;
        if (s != null) {
            try {
                s.close();
            } catch (Throwable ignored) {}
        }
    }

    private void applyGameStateSafe(boolean activeSession, boolean interruptibleIdle) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        int desiredMode;
        if (!activeSession) {
            desiredMode = GameState.MODE_NONE;
        } else if (interruptibleIdle) {
            desiredMode = GameState.MODE_GAMEPLAY_INTERRUPTIBLE;
        } else {
            desiredMode = GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE;
        }
        if (desiredMode == lastGameStateMode) return;
        try {
            GameManager gm = appContext.getSystemService(GameManager.class);
            if (gm != null) {
                gm.setGameState(new GameState(false, desiredMode));
                lastGameStateMode = desiredMode;
                Log.i(TAG, "GameManager state -> " + desiredMode);
            }
        } catch (Throwable t) {
            Log.w(TAG, "GameManager.setGameState skipped: " + t.getMessage());
        }
    }
}
