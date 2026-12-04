package com.winlator.cmod.inputcontrols;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;

/**
 * DroidDeck-grade lock-free mmap ring buffer fake evdev writer for libfakeinput.so.
 *
 * Uses a 4096-event circular ring + seqlock live state snapshot + futex wake per slot
 * so Wine's winebus.sys / SDL / XInput / DInput receive instant, zero-drop input for
 * both physical and virtual controllers — even under heavy GPU/NPU upscaler load.
 */
public class FakeInputWriter {
    private static final String TAG = "FakeInputWriter";
    private static final int EVENT_SIZE = 24;
    private static final int MAX_EVENTS_PER_UPDATE = 32;
    private static final int BUFFER_SIZE = EVENT_SIZE * MAX_EVENTS_PER_UPDATE;
    private static final int MAX_FAKE_INPUT_SLOTS = 4;
    private static final String RING_DIR_NAME = "fakeinput-rings";

    // Event types
    public static final short EV_SYN = 0x00;
    public static final short EV_KEY = 0x01;
    public static final short EV_ABS = 0x03;
    public static final short EV_MSC = 0x04;

    // Event codes
    public static final short MSC_SCAN = 0x04;
    public static final short SYN_REPORT = 0x00;

    // Xbox 360 controller button codes
    public static final short BTN_A = 0x130;
    public static final short BTN_B = 0x131;
    public static final short BTN_X = 0x133;
    public static final short BTN_Y = 0x134;
    public static final short BTN_TL = 0x136;
    public static final short BTN_TR = 0x137;
    public static final short BTN_SELECT = 0x13A;
    public static final short BTN_START = 0x13B;
    public static final short BTN_MODE = 0x13C;
    public static final short BTN_THUMBL = 0x13D;
    public static final short BTN_THUMBR = 0x13E;

    // Absolute axis codes (libfakeinput.so maps ABS_BRAKE/ABS_GAS -> ABS_Z/ABS_RZ for Xbox 360)
    public static final short ABS_X = 0x00;
    public static final short ABS_Y = 0x01;
    public static final short ABS_RX = 0x03;
    public static final short ABS_RY = 0x04;
    public static final short ABS_GAS = 0x09;
    public static final short ABS_BRAKE = 0x0A;
    public static final short ABS_HAT0X = 0x10;
    public static final short ABS_HAT0Y = 0x11;

    private static final short[] BUTTON_MAP = {
            BTN_A, BTN_B, BTN_X, BTN_Y, BTN_TL, BTN_TR,
            BTN_SELECT, BTN_START, BTN_THUMBL, BTN_THUMBR,
            BTN_MODE
    };
    private static final int SNAPSHOT_IDX_MODE = 10;

    // ABI-exact FakeInputRingHeader (64 bytes) + 4096 * 24-byte events + 64-byte IMU/meta block
    private static final int RING_CAPACITY_EVENTS = 4096;
    private static final int RING_HEADER_SIZE = 64;
    private static final int RING_SIZE = RING_HEADER_SIZE + (RING_CAPACITY_EVENTS * EVENT_SIZE);
    private static final int RING_MAGIC = 0x46494252; // 'FIBR'
    private static final int RING_VERSION = 2;
    private static final int RING_MAGIC_OFFSET = 0;
    private static final int RING_VERSION_OFFSET = 4;
    private static final int RING_EVENT_SIZE_OFFSET = 8;
    private static final int RING_CAPACITY_OFFSET = 12;
    private static final int RING_WRITE_SEQ_OFFSET = 16;
    private static final int RING_GENERATION_OFFSET = 24;
    private static final int RING_SNAPSHOT_SEQ_OFFSET = 32;
    private static final int RING_SNAPSHOT_BUTTONS_OFFSET = 40;
    private static final int RING_SNAPSHOT_AXES_OFFSET = 44;
    private static final int RING_RESYNC_SEQ_OFFSET = 60;
    private static final int META_OFFSET = RING_SIZE;
    private static final int PAD_TYPE_OFFSET = META_OFFSET + 44;
    private static final int LATENCY_OFFSET = META_OFFSET + 48;
    private static final int PAD_TYPE_SET = 0x80000000;
    private static final int PAD_TYPE_XBOX = 2;
    private static final int LATENCY_CONTROLLER = 1;
    private static final int RING_FILE_SIZE = RING_SIZE + 64 + 256;

    private static final Object RING_LOCK = new Object();
    private static final RingSlot[] RING_SLOTS = new RingSlot[MAX_FAKE_INPUT_SLOTS];
    private static final long AXIS_REPORT_INTERVAL_MS = 4L;

    private static final boolean NATIVE_LOADED;
    static {
        boolean loaded = false;
        try {
            System.loadLibrary("winlator");
            loaded = true;
        } catch (Throwable t) {
            Log.w(TAG, "libwinlator JNI fence/wake unavailable: " + t.getMessage());
        }
        NATIVE_LOADED = loaded;
    }

    private static native void nativeStoreFence();
    private static native void nativeWake(ByteBuffer ring, int offset);

    private static void storeFence() {
        if (NATIVE_LOADED) nativeStoreFence();
    }

    private static void wakeRing(ByteBuffer ring) {
        if (NATIVE_LOADED && ring != null) nativeWake(ring, RING_WRITE_SEQ_OFFSET);
    }

    private static final class Pacing {
        static final Handler HANDLER;
        static {
            HandlerThread thread = new HandlerThread("winlator-pad-pacing", Process.THREAD_PRIORITY_DISPLAY);
            thread.start();
            HANDLER = new Handler(thread.getLooper());
        }
    }

    private static final class RingSlot {
        ByteBuffer data;
        File ringFile;
        FileChannel ringChannel;
        RandomAccessFile ringRaf;
        String exportPath;
        long generation;
        boolean active;
        boolean everActivated;
    }

    private final File eventFile;
    private final int slot;
    private final ByteBuffer buffer;
    private boolean isOpen = false;
    private volatile boolean destroyed = false;

    private final boolean[] prevButtonStates = new boolean[BUTTON_MAP.length];
    private int prevThumbLX, prevThumbLY, prevThumbRX, prevThumbRY;
    private int prevTriggerL, prevTriggerR;
    private int prevHatX, prevHatY;
    private boolean hasChanges = false;
    private boolean pendingFullResend = false;
    private boolean forceResend = false;

    private long lastWriteAt = 0L;
    private boolean hasWrittenOnce = false;
    private long heldUntil = Long.MIN_VALUE;
    private final GamepadState pacedState = new GamepadState();
    private final Runnable pacedWriteRunnable = this::writePacedState;

    public FakeInputWriter(String fakeInputPath, int slot) {
        this.slot = slot;
        this.eventFile = new File(fakeInputPath, "event" + slot);
        this.buffer = ByteBuffer.allocateDirect(BUFFER_SIZE);
        this.buffer.order(ByteOrder.LITTLE_ENDIAN);
    }

    private static File ringDirFor(File fakeInputDir) {
        if (fakeInputDir == null) return null;
        File abs = fakeInputDir.getAbsoluteFile();
        File parent = abs.getParentFile();
        return new File(parent != null ? parent : abs, RING_DIR_NAME);
    }

    private static File ringFileFor(File fakeInputDir, int slot) {
        File dir = ringDirFor(fakeInputDir);
        return dir != null ? new File(dir, "ring" + slot) : null;
    }

    public static void prepareRingSlots(File fakeInputDir, int slotCount) {
        int count = Math.max(0, Math.min(slotCount, MAX_FAKE_INPUT_SLOTS));
        synchronized (RING_LOCK) {
            for (int i = 0; i < count; i++) {
                ensureRingSlotLocked(i, fakeInputDir);
            }
        }
    }

    public static String getRingEnv(File fakeInputDir) {
        synchronized (RING_LOCK) {
            for (int i = 0; i < MAX_FAKE_INPUT_SLOTS; i++) {
                ensureRingSlotLocked(i, fakeInputDir);
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < RING_SLOTS.length; i++) {
                RingSlot rs = RING_SLOTS[i];
                if (rs == null || rs.data == null || rs.exportPath == null) continue;
                if (sb.length() > 0) sb.append(';');
                sb.append(i).append('=').append(rs.exportPath);
            }
            return sb.toString();
        }
    }

    public static void releaseAllRingSlots() {
        synchronized (RING_LOCK) {
            for (int i = 0; i < RING_SLOTS.length; i++) {
                releaseRingSlotLocked(i);
            }
        }
    }

    private static void initializeRingHeader(ByteBuffer data) {
        data.order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(RING_MAGIC_OFFSET, RING_MAGIC);
        data.putInt(RING_VERSION_OFFSET, RING_VERSION);
        data.putInt(RING_EVENT_SIZE_OFFSET, EVENT_SIZE);
        data.putInt(RING_CAPACITY_OFFSET, RING_CAPACITY_EVENTS);
        data.putLong(RING_WRITE_SEQ_OFFSET, 0L);
        data.putLong(RING_GENERATION_OFFSET, 0L);
        data.putLong(RING_SNAPSHOT_SEQ_OFFSET, 0L);
        data.putInt(RING_SNAPSHOT_BUTTONS_OFFSET, 0);
        for (int i = 0; i < 8; i++) {
            data.putShort(RING_SNAPSHOT_AXES_OFFSET + (i * 2), (short) 0);
        }
        data.putInt(RING_RESYNC_SEQ_OFFSET, 0);
        data.putInt(PAD_TYPE_OFFSET, PAD_TYPE_SET | PAD_TYPE_XBOX);
        data.putInt(LATENCY_OFFSET, LATENCY_CONTROLLER);
    }

    private static void releaseRingSlotLocked(int slot) {
        RingSlot rs = RING_SLOTS[slot];
        if (rs == null) return;
        synchronized (rs) {
            rs.data = null;
            if (rs.ringChannel != null) {
                try { rs.ringChannel.close(); } catch (IOException ignored) {}
                rs.ringChannel = null;
            }
            if (rs.ringRaf != null) {
                try { rs.ringRaf.close(); } catch (IOException ignored) {}
                rs.ringRaf = null;
            }
            if (rs.ringFile != null && rs.ringFile.exists()) {
                rs.ringFile.delete();
            }
        }
        RING_SLOTS[slot] = null;
    }

    private static RingSlot ensureRingSlotLocked(int slot, File fakeInputDir) {
        if (slot < 0 || slot >= MAX_FAKE_INPUT_SLOTS || fakeInputDir == null) return null;
        File desired = ringFileFor(fakeInputDir, slot);
        if (desired == null) return null;
        desired = desired.getAbsoluteFile();

        RingSlot existing = RING_SLOTS[slot];
        if (existing != null && existing.data != null) {
            if (existing.ringFile != null && existing.ringFile.equals(desired)) {
                return existing;
            }
            releaseRingSlotLocked(slot);
        }

        File dir = desired.getParentFile();
        if (dir == null || (!dir.exists() && !dir.mkdirs())) {
            Log.e(TAG, "Failed to create fakeinput ring directory for slot " + slot);
            return null;
        }

        RandomAccessFile raf = null;
        FileChannel ch = null;
        try {
            raf = new RandomAccessFile(desired, "rw");
            raf.setLength(RING_FILE_SIZE);
            ch = raf.getChannel();
            ByteBuffer mapped = ch.map(FileChannel.MapMode.READ_WRITE, 0, RING_FILE_SIZE);
            initializeRingHeader(mapped);

            RingSlot created = new RingSlot();
            created.data = mapped;
            created.ringFile = desired;
            created.ringRaf = raf;
            created.ringChannel = ch;
            created.exportPath = desired.getAbsolutePath();
            RING_SLOTS[slot] = created;
            Log.i(TAG, "Created mmap fakeinput ring slot " + slot + ": " + created.exportPath);
            return created;
        } catch (IOException e) {
            Log.e(TAG, "Failed to create mmap ring slot " + slot + ": " + e.getMessage());
            if (ch != null) try { ch.close(); } catch (IOException ignored) {}
            if (raf != null) try { raf.close(); } catch (IOException ignored) {}
            return null;
        }
    }

    private RingSlot ensureRingSlot() {
        synchronized (RING_LOCK) {
            return ensureRingSlotLocked(this.slot, this.eventFile.getParentFile());
        }
    }

    private boolean activateRingSlot() {
        RingSlot rs = ensureRingSlot();
        if (rs == null || rs.data == null) return false;
        synchronized (rs) {
            if (rs.data == null) return false;
            if (!rs.active) {
                if (rs.everActivated) {
                    rs.generation++;
                } else {
                    rs.everActivated = true;
                }
                rs.data.putLong(RING_WRITE_SEQ_OFFSET, 0L);
                clearSnapshotLocked(rs.data);
                storeFence();
                rs.data.putLong(RING_GENERATION_OFFSET, rs.generation);
                wakeRing(rs.data);
                rs.active = true;
                Log.d(TAG, "Activated fakeinput ring slot " + slot + " gen=" + rs.generation);
            }
        }
        return true;
    }

    private void deactivateRingSlot() {
        RingSlot rs;
        synchronized (RING_LOCK) {
            rs = (slot >= 0 && slot < RING_SLOTS.length) ? RING_SLOTS[slot] : null;
        }
        if (rs == null) return;
        synchronized (rs) {
            if (rs.active && rs.data != null) {
                rs.generation++;
                rs.data.putLong(RING_WRITE_SEQ_OFFSET, 0L);
                clearSnapshotLocked(rs.data);
                storeFence();
                rs.data.putLong(RING_GENERATION_OFFSET, rs.generation);
                wakeRing(rs.data);
            }
            rs.active = false;
        }
    }

    private static short clampShort(int value) {
        if (value > Short.MAX_VALUE) return Short.MAX_VALUE;
        if (value < Short.MIN_VALUE) return Short.MIN_VALUE;
        return (short) value;
    }

    private static void clearSnapshotLocked(ByteBuffer ring) {
        long seq = ring.getLong(RING_SNAPSHOT_SEQ_OFFSET);
        ring.putLong(RING_SNAPSHOT_SEQ_OFFSET, seq + 1);
        storeFence();
        ring.putInt(RING_SNAPSHOT_BUTTONS_OFFSET, 0);
        for (int i = 0; i < 8; i++) {
            ring.putShort(RING_SNAPSHOT_AXES_OFFSET + (i * 2), (short) 0);
        }
        storeFence();
        ring.putLong(RING_SNAPSHOT_SEQ_OFFSET, seq + 2);
    }

    private void writeSnapshotLocked(ByteBuffer ring) {
        int buttons = 0;
        for (int i = 0; i < BUTTON_MAP.length; i++) {
            if (prevButtonStates[i]) buttons |= (1 << i);
        }
        long seq = ring.getLong(RING_SNAPSHOT_SEQ_OFFSET);
        ring.putLong(RING_SNAPSHOT_SEQ_OFFSET, seq + 1);
        storeFence();
        ring.putInt(RING_SNAPSHOT_BUTTONS_OFFSET, buttons);
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET, clampShort(prevThumbLX));
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET + 2, clampShort(prevThumbLY));
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET + 4, clampShort(prevThumbRX));
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET + 6, clampShort(prevThumbRY));
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET + 8, clampShort(prevTriggerR));
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET + 10, clampShort(prevTriggerL));
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET + 12, clampShort(prevHatX));
        ring.putShort(RING_SNAPSHOT_AXES_OFFSET + 14, clampShort(prevHatY));
        storeFence();
        ring.putLong(RING_SNAPSHOT_SEQ_OFFSET, seq + 2);
    }

    private boolean flushBufferToRing() {
        RingSlot rs = ensureRingSlot();
        if (rs == null || rs.data == null) return false;
        ByteBuffer source = this.buffer.duplicate();
        synchronized (rs) {
            ByteBuffer ring = rs.data;
            if (ring == null) return false;
            long writeSeq = ring.getLong(RING_WRITE_SEQ_OFFSET);
            int sourceLimit = source.limit();
            while (source.remaining() >= EVENT_SIZE) {
                int eventIndex = (int) (writeSeq % RING_CAPACITY_EVENTS);
                int targetOffset = RING_HEADER_SIZE + (eventIndex * EVENT_SIZE);
                source.limit(source.position() + EVENT_SIZE);
                ring.position(targetOffset);
                ring.put(source);
                source.limit(sourceLimit);
                writeSeq++;
            }
            writeSnapshotLocked(ring);
            storeFence();
            ring.putLong(RING_WRITE_SEQ_OFFSET, writeSeq);
            wakeRing(ring);
        }
        return true;
    }

    public synchronized boolean open() {
        if (destroyed) return false;
        if (isOpen) return true;
        try {
            File parent = eventFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            if (!eventFile.exists()) eventFile.createNewFile();
            if (!activateRingSlot()) {
                Log.e(TAG, "Failed to activate mmap ring for " + eventFile.getAbsolutePath());
                return false;
            }
            isOpen = true;
            Log.i(TAG, "Opened ring-backed fakeinput: " + eventFile.getAbsolutePath());
            return true;
        } catch (IOException e) {
            Log.e(TAG, "Failed to open fakeinput: " + e.getMessage());
            return false;
        }
    }

    public synchronized void close() {
        cancelPacedWrite();
        isOpen = false;
    }

    public synchronized void reset() {
        cancelPacedWrite();
        if (!isOpen && !open()) return;

        buffer.clear();
        hasChanges = false;

        for (int i = 0; i < BUTTON_MAP.length; i++) {
            if (prevButtonStates[i]) {
                prevButtonStates[i] = false;
                writeEvent(EV_MSC, MSC_SCAN, BUTTON_MAP[i]);
                writeEvent(EV_KEY, BUTTON_MAP[i], 0);
            }
        }
        if (prevThumbLX != 0) { prevThumbLX = 0; writeEvent(EV_ABS, ABS_X, 0); }
        if (prevThumbLY != 0) { prevThumbLY = 0; writeEvent(EV_ABS, ABS_Y, 0); }
        if (prevThumbRX != 0) { prevThumbRX = 0; writeEvent(EV_ABS, ABS_RX, 0); }
        if (prevThumbRY != 0) { prevThumbRY = 0; writeEvent(EV_ABS, ABS_RY, 0); }
        if (prevTriggerL != 0) { prevTriggerL = 0; writeEvent(EV_ABS, ABS_BRAKE, 0); }
        if (prevTriggerR != 0) { prevTriggerR = 0; writeEvent(EV_ABS, ABS_GAS, 0); }
        if (prevHatX != 0) { prevHatX = 0; writeEvent(EV_ABS, ABS_HAT0X, 0); }
        if (prevHatY != 0) { prevHatY = 0; writeEvent(EV_ABS, ABS_HAT0Y, 0); }

        if (hasChanges) {
            writeEvent(EV_SYN, SYN_REPORT, 0);
            buffer.flip();
            flushBufferToRing();
        }
    }

    public synchronized void softRelease() {
        reset();
        close();
    }

    public synchronized void destroy() {
        destroyed = true;
        reset();
        close();
        deactivateRingSlot();
        if (eventFile != null && eventFile.exists()) {
            boolean deleted = eventFile.delete();
            Log.i(TAG, "Deleted fakeinput discovery node: " + eventFile.getAbsolutePath() + " (" + deleted + ")");
        }
    }

    private void writeEvent(short type, short code, int value) {
        if (buffer.remaining() < EVENT_SIZE) return;
        long timeMs = System.currentTimeMillis();
        buffer.putLong(timeMs / 1000L);
        buffer.putLong((timeMs % 1000L) * 1000L);
        buffer.putShort(type);
        buffer.putShort(code);
        buffer.putInt(value);
        hasChanges = true;
    }

    private void writeButton(int idx, boolean pressed) {
        if (idx < 0 || idx >= BUTTON_MAP.length) return;
        if (!forceResend && prevButtonStates[idx] == pressed) return;
        prevButtonStates[idx] = pressed;
        writeEvent(EV_MSC, MSC_SCAN, BUTTON_MAP[idx]);
        writeEvent(EV_KEY, BUTTON_MAP[idx], pressed ? 1 : 0);
    }

    private static int stickValue(float v) {
        float clamped = Math.max(-1.0f, Math.min(1.0f, v));
        return Math.round(clamped * 32767.0f);
    }

    private static int triggerValue(float v) {
        float clamped = Math.max(0.0f, Math.min(1.0f, v));
        return Math.round(clamped * 255.0f);
    }

    private static boolean keepsMoving(int before, int after) {
        return before == after || (before != 0 && after != 0);
    }

    private boolean onlyAxesMove(GamepadState state) {
        for (int i = 0; i < 10; i++) {
            if (prevButtonStates[i] != state.isPressed(i)) return false;
        }
        boolean guide = state.isPressed(ExternalController.IDX_BUTTON_GUIDE);
        if (prevButtonStates[SNAPSHOT_IDX_MODE] != guide) return false;
        int hatX = state.dpad[3] ? -1 : (state.dpad[1] ? 1 : 0);
        int hatY = state.dpad[0] ? -1 : (state.dpad[2] ? 1 : 0);
        return prevHatX == hatX && prevHatY == hatY
                && keepsMoving(prevThumbLX, stickValue(state.thumbLX))
                && keepsMoving(prevThumbLY, stickValue(state.thumbLY))
                && keepsMoving(prevThumbRX, stickValue(state.thumbRX))
                && keepsMoving(prevThumbRY, stickValue(state.thumbRY))
                && keepsMoving(prevTriggerL, triggerValue(state.triggerL))
                && keepsMoving(prevTriggerR, triggerValue(state.triggerR));
    }

    private void cancelPacedWrite() {
        if (heldUntil != Long.MIN_VALUE) {
            heldUntil = Long.MIN_VALUE;
            Pacing.HANDLER.removeCallbacks(pacedWriteRunnable);
        }
    }

    private synchronized void writePacedState() {
        if (heldUntil == Long.MIN_VALUE || SystemClock.uptimeMillis() < heldUntil) return;
        heldUntil = Long.MIN_VALUE;
        writeGamepadStateNow(pacedState);
    }

    public synchronized void writeGamepadState(GamepadState state) {
        if (state == null || destroyed) return;
        long now = SystemClock.uptimeMillis();
        boolean axesOnly = !pendingFullResend && onlyAxesMove(state);
        long due = (axesOnly && hasWrittenOnce && (now - lastWriteAt) < AXIS_REPORT_INTERVAL_MS)
                ? (lastWriteAt + AXIS_REPORT_INTERVAL_MS)
                : now;
        if (due > now) {
            pacedState.copy(state);
            if (heldUntil == Long.MIN_VALUE) {
                heldUntil = due;
                Pacing.HANDLER.postAtTime(pacedWriteRunnable, due);
            }
            return;
        }
        cancelPacedWrite();
        writeGamepadStateNow(state);
    }

    private void writeGamepadStateNow(GamepadState state) {
        if (!isOpen && !open()) return;

        forceResend = pendingFullResend;
        pendingFullResend = false;

        buffer.clear();
        hasChanges = false;

        for (int i = 0; i < 10; i++) {
            writeButton(i, state.isPressed(i));
        }
        writeButton(SNAPSHOT_IDX_MODE, state.isPressed(ExternalController.IDX_BUTTON_GUIDE));

        int lx = stickValue(state.thumbLX);
        int ly = stickValue(state.thumbLY);
        int rx = stickValue(state.thumbRX);
        int ry = stickValue(state.thumbRY);
        if (forceResend || lx != prevThumbLX) { prevThumbLX = lx; writeEvent(EV_ABS, ABS_X, lx); }
        if (forceResend || ly != prevThumbLY) { prevThumbLY = ly; writeEvent(EV_ABS, ABS_Y, ly); }
        if (forceResend || rx != prevThumbRX) { prevThumbRX = rx; writeEvent(EV_ABS, ABS_RX, rx); }
        if (forceResend || ry != prevThumbRY) { prevThumbRY = ry; writeEvent(EV_ABS, ABS_RY, ry); }

        int tl = triggerValue(state.triggerL);
        int tr = triggerValue(state.triggerR);
        if (forceResend || tl != prevTriggerL) { prevTriggerL = tl; writeEvent(EV_ABS, ABS_BRAKE, tl); }
        if (forceResend || tr != prevTriggerR) { prevTriggerR = tr; writeEvent(EV_ABS, ABS_GAS, tr); }

        int hatX = state.dpad[3] ? -1 : (state.dpad[1] ? 1 : 0);
        int hatY = state.dpad[0] ? -1 : (state.dpad[2] ? 1 : 0);
        if (forceResend || hatX != prevHatX) { prevHatX = hatX; writeEvent(EV_ABS, ABS_HAT0X, hatX); }
        if (forceResend || hatY != prevHatY) { prevHatY = hatY; writeEvent(EV_ABS, ABS_HAT0Y, hatY); }

        if (hasChanges) {
            writeEvent(EV_SYN, SYN_REPORT, 0);
            buffer.flip();
            if (!flushBufferToRing()) {
                Log.e(TAG, "Gamepad write error: mmap ring unavailable for slot " + slot);
                pendingFullResend = true;
            } else {
                lastWriteAt = SystemClock.uptimeMillis();
                hasWrittenOnce = true;
            }
        }
        forceResend = false;
    }

    public boolean isOpen() {
        return isOpen;
    }
}
