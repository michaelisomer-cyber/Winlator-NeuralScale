package com.winlator.cmod.inputcontrols;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * Physical game controller state & axis/trigger/button mapper.
 * Enhanced with DroidDeck PadBridge compatibility:
 *  - Filters OEM virtual uinput devices (uinput-*, ui-input-xiaomi)
 *  - Auto-detects right stick AXIS_RX/AXIS_RY vs AXIS_Z/AXIS_RZ (wired Xbox, DualSense, 8BitDo, USB-C pads)
 *  - Auto-detects signed -1..+1 Z/RZ triggers vs 0..1 LTRIGGER/RTRIGGER/BRAKE/GAS
 *  - Smooth digital/analog L2/R2 TriggerKey handoff (Switch Pro, Joy-Con, etc.)
 *  - Radial deadzone without rejecting combined SOURCE_JOYSTICK|SOURCE_GAMEPAD motion events
 *  - Independent D-pad (never blocked by left stick tilt)
 */
public class ExternalController {
    public static final String WILDCARD_ID = "*";
    public static final String WILDCARD_NAME = "Any External Controller";

    public static final byte IDX_BUTTON_A = 0;
    public static final byte IDX_BUTTON_B = 1;
    public static final byte IDX_BUTTON_X = 2;
    public static final byte IDX_BUTTON_Y = 3;
    public static final byte IDX_BUTTON_L1 = 4;
    public static final byte IDX_BUTTON_R1 = 5;
    public static final byte IDX_BUTTON_SELECT = 6;
    public static final byte IDX_BUTTON_START = 7;
    public static final byte IDX_BUTTON_L3 = 8;
    public static final byte IDX_BUTTON_R3 = 9;
    public static final byte IDX_BUTTON_L2 = 10;
    public static final byte IDX_BUTTON_R2 = 11;
    public static final byte IDX_BUTTON_GUIDE = 12;

    private static final float STICK_DEAD_ZONE = 0.12f;

    private static final int[] JOYSTICK_AXES = {
            MotionEvent.AXIS_X, MotionEvent.AXIS_Y, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
            MotionEvent.AXIS_RX, MotionEvent.AXIS_RY,
            MotionEvent.AXIS_HAT_X, MotionEvent.AXIS_HAT_Y, MotionEvent.AXIS_LTRIGGER,
            MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_BRAKE, MotionEvent.AXIS_GAS
    };
    private static final int[] CONTROLLER_BUTTONS = {
            KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1,
            KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_BUTTON_START,
            KeyEvent.KEYCODE_BUTTON_THUMBL, KeyEvent.KEYCODE_BUTTON_THUMBR,
            KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2
    };

    private static final class TriggerKey {
        static final float RELEASE_FROM_PEAK = 0.05f;
        boolean held;
        boolean handoff;
        boolean axisLive;
        boolean axisMovedWhilePressed;
        float peak;
        float axis;

        void reset() {
            held = false;
            handoff = false;
            axisLive = false;
            axisMovedWhilePressed = false;
            peak = 0f;
            axis = 0f;
        }
    }

    private String name;
    private String id;
    private int deviceId = -1;
    private final ArrayList<ExternalControllerBinding> controllerBindings = new ArrayList<>();
    public final GamepadState state = new GamepadState();
    public final GamepadState remappedState = new GamepadState();
    public static final HashMap<Byte, Byte> buttonMappings = new HashMap<>();

    private final TriggerKey[] triggerKeys = { new TriggerKey(), new TriggerKey() };
    private static final Map<Integer, Boolean> rightStickLayouts = new HashMap<>();

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public void setDeviceId(int deviceId) { this.deviceId = deviceId; }

    public int getDeviceId() {
        if (this.deviceId == -1 || InputDevice.getDevice(this.deviceId) == null) {
            this.deviceId = -1;
            for (int devId : InputDevice.getDeviceIds()) {
                InputDevice device = InputDevice.getDevice(devId);
                if (isGameController(device) && id != null && id.equals(device.getDescriptor())) {
                    this.deviceId = devId;
                    break;
                }
            }
        }
        return this.deviceId;
    }

    public boolean isWildcard() {
        return WILDCARD_ID.equals(id);
    }

    public static ExternalController createWildcard() {
        ExternalController controller = new ExternalController();
        controller.setId(WILDCARD_ID);
        controller.setName(WILDCARD_NAME);
        return controller;
    }

    public boolean isConnected() {
        if (isWildcard()) {
            return !getControllers().isEmpty();
        }
        for (int devId : InputDevice.getDeviceIds()) {
            InputDevice device = InputDevice.getDevice(devId);
            if (isGameController(device) && id != null && id.equals(device.getDescriptor())) return true;
        }
        return false;
    }

    public ExternalControllerBinding getControllerBinding(int keyCode) {
        for (ExternalControllerBinding controllerBinding : controllerBindings) {
            if (controllerBinding.getKeyCode() == keyCode) return controllerBinding;
        }
        return null;
    }

    public ExternalControllerBinding getControllerBindingAt(int index) {
        return controllerBindings.get(index);
    }

    public void addControllerBinding(ExternalControllerBinding controllerBinding) {
        if (getControllerBinding(controllerBinding.getKeyCode()) == null) controllerBindings.add(controllerBinding);
    }

    public int getPosition(ExternalControllerBinding controllerBinding) {
        return controllerBindings.indexOf(controllerBinding);
    }

    public void removeControllerBinding(ExternalControllerBinding controllerBinding) {
        controllerBindings.remove(controllerBinding);
    }

    public void setButtonMapping(byte originalButton, byte mappedButton) {
        buttonMappings.put(originalButton, mappedButton);
    }

    public byte getMappedButton(byte originalButton) {
        return buttonMappings.getOrDefault(originalButton, originalButton);
    }

    public int getControllerBindingCount() {
        return controllerBindings.size();
    }

    public void resetTriggerKeys() {
        triggerKeys[0].reset();
        triggerKeys[1].reset();
    }

    public JSONObject toJSONObject() {
        try {
            if (controllerBindings.isEmpty()) return null;
            JSONObject controllerJSONObject = new JSONObject();
            controllerJSONObject.put("id", id);
            controllerJSONObject.put("name", name);
            JSONArray controllerBindingsJSONArray = new JSONArray();
            for (ExternalControllerBinding controllerBinding : controllerBindings)
                controllerBindingsJSONArray.put(controllerBinding.toJSONObject());
            controllerJSONObject.put("controllerBindings", controllerBindingsJSONArray);
            return controllerJSONObject;
        } catch (JSONException e) {
            return null;
        }
    }

    @Override
    public boolean equals(@Nullable Object obj) {
        return obj instanceof ExternalController
                ? (this.id != null && this.id.equals(((ExternalController) obj).id))
                : super.equals(obj);
    }

    public boolean isXboxController() {
        InputDevice device = InputDevice.getDevice(getDeviceId());
        return device != null && device.getVendorId() == 0x045E;
    }

    // ---- DroidDeck PadBridge axis/trigger compatibility helpers ----

    static boolean isSystemVirtualInputName(String name) {
        if (name == null) return false;
        String lower = name.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("uinput-") || lower.startsWith("uinput_") || lower.equals("ui-input-xiaomi");
    }

    private static InputDevice.MotionRange findMotionRange(InputDevice device, int axis, int source) {
        if (device == null) return null;
        InputDevice.MotionRange range = device.getMotionRange(axis, source);
        if (range != null) return range;
        range = device.getMotionRange(axis, InputDevice.SOURCE_JOYSTICK);
        if (range != null) return range;
        return device.getMotionRange(axis);
    }

    private static boolean hasAxis(InputDevice device, int source, int... axes) {
        if (device == null) return false;
        for (int axis : axes) {
            if (findMotionRange(device, axis, source) != null) return true;
        }
        return false;
    }

    private static boolean wiredXboxLayout(InputDevice device, int source) {
        return device != null
                && ((device.getVendorId() == 0x20d6 && device.getProductId() == 0x2063)
                || (device.getVendorId() == 0x0e6f && device.getProductId() == 0x02f0))
                && hasAxis(device, source, MotionEvent.AXIS_RX)
                && hasAxis(device, source, MotionEvent.AXIS_RY)
                && hasAxis(device, source, MotionEvent.AXIS_Z)
                && hasAxis(device, source, MotionEvent.AXIS_RZ);
    }

    private static float restDistance(InputDevice.MotionRange range, float value) {
        if (range == null) return 1f;
        float span = range.getMax() - range.getMin();
        if (span <= 0f) return 1f;
        return Math.abs(value - (range.getMin() + range.getMax()) / 2f) / span;
    }

    private static boolean atMinimum(InputDevice.MotionRange range, float value) {
        if (range == null) return false;
        float span = range.getMax() - range.getMin();
        return span > 0f && (value - range.getMin()) <= span * 0.02f;
    }

    private static boolean atMinimumPair(InputDevice device, int source, MotionEvent event, int xAxis, int yAxis) {
        return atMinimum(findMotionRange(device, xAxis, source), event.getAxisValue(xAxis))
                && atMinimum(findMotionRange(device, yAxis, source), event.getAxisValue(yAxis));
    }

    private static boolean nearCentrePair(InputDevice device, int source, MotionEvent event, int xAxis, int yAxis) {
        return restDistance(findMotionRange(device, xAxis, source), event.getAxisValue(xAxis)) <= 0.1f
                && restDistance(findMotionRange(device, yAxis, source), event.getAxisValue(yAxis)) <= 0.1f;
    }

    private static boolean rightStickUsesRxRy(MotionEvent event, InputDevice device) {
        int source = event.getSource();
        if (wiredXboxLayout(device, source)) return true;
        boolean hasRxRy = hasAxis(device, source, MotionEvent.AXIS_RX) && hasAxis(device, source, MotionEvent.AXIS_RY);
        boolean hasZRz = hasAxis(device, source, MotionEvent.AXIS_Z) && hasAxis(device, source, MotionEvent.AXIS_RZ);
        if (!hasRxRy) return false;
        if (!hasZRz) return true;
        synchronized (rightStickLayouts) {
            Boolean cached = rightStickLayouts.get(event.getDeviceId());
            if (cached != null) return cached;
            boolean rxRyEvidence = atMinimumPair(device, source, event, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ)
                    && nearCentrePair(device, source, event, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY);
            boolean zRzEvidence = atMinimumPair(device, source, event, MotionEvent.AXIS_RX, MotionEvent.AXIS_RY)
                    && nearCentrePair(device, source, event, MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ);
            if (rxRyEvidence != zRzEvidence) {
                rightStickLayouts.put(event.getDeviceId(), rxRyEvidence);
                return rxRyEvidence;
            }
        }
        return false;
    }

    private static boolean signedZTriggers(MotionEvent event, InputDevice device, boolean wired, boolean rxRyStick, boolean left) {
        if (wired) return true;
        if (!rxRyStick) return false;
        int source = event.getSource();
        int signedAxis = left ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RZ;
        int dedicatedAxis = left ? MotionEvent.AXIS_LTRIGGER : MotionEvent.AXIS_RTRIGGER;
        int alternateAxis = left ? MotionEvent.AXIS_BRAKE : MotionEvent.AXIS_GAS;
        return hasAxis(device, source, signedAxis) && !hasAxis(device, source, dedicatedAxis, alternateAxis);
    }

    private static float readTriggerAxis(MotionEvent event, InputDevice device, boolean wired, boolean rxRyStick, boolean left) {
        int source = event.getSource();
        if (signedZTriggers(event, device, wired, rxRyStick, left)) {
            int axis = left ? MotionEvent.AXIS_Z : MotionEvent.AXIS_RZ;
            float value = event.getAxisValue(axis);
            if (!wired && device != null) {
                InputDevice.MotionRange range = findMotionRange(device, axis, source);
                if (range != null && range.getMax() > range.getMin()) {
                    return Math.max(0f, Math.min(1f, (value - range.getMin()) / (range.getMax() - range.getMin())));
                }
            }
            return Math.max(0f, Math.min(1f, (value + 1f) / 2f));
        }
        int axis = left ? MotionEvent.AXIS_LTRIGGER : MotionEvent.AXIS_RTRIGGER;
        int alternate = left ? MotionEvent.AXIS_BRAKE : MotionEvent.AXIS_GAS;
        float primary = event.getAxisValue(axis);
        if (primary != 0f) return Math.max(0f, Math.min(1f, primary));
        float alt = event.getAxisValue(alternate);
        return Math.max(0f, Math.min(1f, alt));
    }

    private static float applyAxisTrigger(float value, TriggerKey key) {
        key.axis = value;
        if (value != 0f) {
            key.axisLive = true;
            key.axisMovedWhilePressed = true;
        }
        if (key.held) {
            if (value == 0f) return 1f;
            key.held = false;
            key.handoff = true;
            key.peak = value;
            return 1f;
        }
        if (key.handoff) {
            key.peak = Math.max(key.peak, value);
            if (value > key.peak - TriggerKey.RELEASE_FROM_PEAK) return 1f;
            key.handoff = false;
        }
        return value;
    }

    private static float applyKeyTrigger(float current, boolean pressed, int repeatCount, boolean analog, TriggerKey key) {
        if (repeatCount > 0) return current;
        if (!analog) {
            key.held = pressed;
            return pressed ? 1f : 0f;
        }
        if (pressed) {
            key.axisMovedWhilePressed = false;
            if (key.axisLive || current != 0f) return current;
            key.held = true;
            return 1f;
        }
        if (!key.axisMovedWhilePressed) key.axisLive = false;
        if (key.handoff) {
            key.handoff = false;
            return key.axis;
        }
        if (!key.held) return current;
        key.held = false;
        return 0f;
    }

    private static boolean hasAnalogTrigger(InputDevice device, int... axes) {
        return wiredXboxLayout(device, InputDevice.SOURCE_JOYSTICK)
                || hasAxis(device, InputDevice.SOURCE_JOYSTICK, axes);
    }

    private static boolean inRadialDeadZone(float x, float y) {
        return (x * x + y * y) < (STICK_DEAD_ZONE * STICK_DEAD_ZONE);
    }

    private void processJoystickInput(MotionEvent event, int historyPos) {
        InputDevice device = event.getDevice();
        int source = event.getSource();
        boolean wired = wiredXboxLayout(device, source);
        boolean rxRyStick = rightStickUsesRxRy(event, device);

        float lx = historyPos < 0 ? event.getAxisValue(MotionEvent.AXIS_X) : event.getHistoricalAxisValue(MotionEvent.AXIS_X, historyPos);
        float ly = historyPos < 0 ? event.getAxisValue(MotionEvent.AXIS_Y) : event.getHistoricalAxisValue(MotionEvent.AXIS_Y, historyPos);
        int rxAxis = rxRyStick ? MotionEvent.AXIS_RX : MotionEvent.AXIS_Z;
        int ryAxis = rxRyStick ? MotionEvent.AXIS_RY : MotionEvent.AXIS_RZ;
        float rx = historyPos < 0 ? event.getAxisValue(rxAxis) : event.getHistoricalAxisValue(rxAxis, historyPos);
        float ry = historyPos < 0 ? event.getAxisValue(ryAxis) : event.getHistoricalAxisValue(ryAxis, historyPos);

        if (inRadialDeadZone(lx, ly)) {
            state.thumbLX = 0f;
            state.thumbLY = 0f;
        } else {
            state.thumbLX = Math.max(-1f, Math.min(1f, lx));
            state.thumbLY = Math.max(-1f, Math.min(1f, ly));
        }

        if (inRadialDeadZone(rx, ry)) {
            state.thumbRX = 0f;
            state.thumbRY = 0f;
        } else {
            state.thumbRX = Math.max(-1f, Math.min(1f, rx));
            state.thumbRY = Math.max(-1f, Math.min(1f, ry));
        }

        if (historyPos == -1) {
            boolean signedLeft = signedZTriggers(event, device, wired, rxRyStick, true);
            boolean signedRight = signedZTriggers(event, device, wired, rxRyStick, false);
            if (signedLeft || hasAxis(device, source, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE)) {
                float lt = applyAxisTrigger(readTriggerAxis(event, device, wired, rxRyStick, true), triggerKeys[0]);
                state.triggerL = lt;
                state.setPressed(IDX_BUTTON_L2, lt > 0.5f);
            }
            if (signedRight || hasAxis(device, source, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS)) {
                float rt = applyAxisTrigger(readTriggerAxis(event, device, wired, rxRyStick, false), triggerKeys[1]);
                state.triggerR = rt;
                state.setPressed(IDX_BUTTON_R2, rt > 0.5f);
            }

            if (hasAxis(device, source, MotionEvent.AXIS_HAT_X)) {
                float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
                state.dpad[1] = hatX > 0.5f;
                state.dpad[3] = hatX < -0.5f;
            }
            if (hasAxis(device, source, MotionEvent.AXIS_HAT_Y)) {
                float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
                state.dpad[0] = hatY < -0.5f;
                state.dpad[2] = hatY > 0.5f;
            }
        }
    }

    public boolean updateStateFromMotionEvent(MotionEvent event) {
        if (isJoystickDevice(event)) {
            int historySize = event.getHistorySize();
            for (int i = 0; i < historySize; i++) processJoystickInput(event, i);
            processJoystickInput(event, -1);
            return true;
        }
        return false;
    }

    public boolean updateStateFromKeyEvent(KeyEvent event) {
        boolean pressed = event.getAction() == KeyEvent.ACTION_DOWN;
        int keyCode = event.getKeyCode();
        InputDevice device = event.getDevice();

        int buttonIdx = getButtonIdxByKeyCode(keyCode);
        if (buttonIdx != -1) {
            if (buttonIdx == IDX_BUTTON_L2) {
                boolean analog = hasAnalogTrigger(device, MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_BRAKE);
                float lt = applyKeyTrigger(state.triggerL, pressed, event.getRepeatCount(), analog, triggerKeys[0]);
                state.triggerL = lt;
                state.setPressed(IDX_BUTTON_L2, lt > 0.5f);
                return true;
            } else if (buttonIdx == IDX_BUTTON_R2) {
                boolean analog = hasAnalogTrigger(device, MotionEvent.AXIS_RTRIGGER, MotionEvent.AXIS_GAS);
                float rt = applyKeyTrigger(state.triggerR, pressed, event.getRepeatCount(), analog, triggerKeys[1]);
                state.triggerR = rt;
                state.setPressed(IDX_BUTTON_R2, rt > 0.5f);
                return true;
            } else {
                state.setPressed(buttonIdx, pressed);
                return true;
            }
        }

        switch (keyCode) {
            case KeyEvent.KEYCODE_BACK:
                state.setPressed(IDX_BUTTON_SELECT, pressed);
                return true;
            case KeyEvent.KEYCODE_MENU:
                state.setPressed(IDX_BUTTON_START, pressed);
                return true;
            case KeyEvent.KEYCODE_BUTTON_MODE:
                state.setPressed(IDX_BUTTON_GUIDE, pressed);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
                state.dpad[0] = pressed;
                return true;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                state.dpad[1] = pressed;
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                state.dpad[2] = pressed;
                return true;
            case KeyEvent.KEYCODE_DPAD_LEFT:
                state.dpad[3] = pressed;
                return true;
            default:
                return false;
        }
    }

    // ---- Blocked device persistence & enumeration ----

    private static volatile SharedPreferences blockedPreferences;
    private static volatile java.util.Set<String> blockedDescriptors = java.util.Collections.emptySet();

    public static void initializeBlockedDevices(Context context) {
        blockedPreferences = context.getApplicationContext().getSharedPreferences("blocked_input_devices", Context.MODE_PRIVATE);
        blockedDescriptors = new java.util.HashSet<>(blockedPreferences.getStringSet("descriptors", java.util.Collections.emptySet()));
    }

    public static boolean isBlocked(String descriptor) {
        return descriptor != null && blockedDescriptors.contains(descriptor);
    }

    public static synchronized void setBlocked(String descriptor, boolean blocked) {
        java.util.Set<String> next = new java.util.HashSet<>(blockedDescriptors);
        if (blocked) next.add(descriptor); else next.remove(descriptor);
        blockedDescriptors = next;
        if (blockedPreferences != null) blockedPreferences.edit().putStringSet("descriptors", next).apply();
    }

    public static ArrayList<ExternalController> getControllers() {
        return getControllers(false);
    }

    public static ArrayList<ExternalController> getControllers(boolean includeBlocked) {
        int[] deviceIds = InputDevice.getDeviceIds();
        ArrayList<ExternalController> controllers = new ArrayList<>();
        for (int i = deviceIds.length - 1; i >= 0; i--) {
            InputDevice device = InputDevice.getDevice(deviceIds[i]);
            if (isControllerCandidate(device) && (includeBlocked || !isBlocked(device.getDescriptor()))) {
                ExternalController controller = new ExternalController();
                controller.setId(device.getDescriptor());
                controller.setName(device.getName());
                controller.deviceId = deviceIds[i];
                controllers.add(controller);
            }
        }
        return controllers;
    }

    public static ExternalController getController(String id) {
        for (ExternalController controller : getControllers()) {
            if (controller.getId() != null && controller.getId().equals(id)) return controller;
        }
        return null;
    }

    public static ExternalController getController(int deviceId) {
        InputDevice device = InputDevice.getDevice(deviceId);
        if (!isGameController(device)) return null;
        ExternalController controller = new ExternalController();
        controller.setId(device.getDescriptor());
        controller.setName(device.getName());
        controller.deviceId = deviceId;
        return controller;
    }

    public static boolean isGameController(InputDevice device) {
        return isControllerCandidate(device) && !isBlocked(device.getDescriptor());
    }

    private static boolean isControllerCandidate(InputDevice device) {
        if (device == null) return false;
        if (device.isVirtual() || isSystemVirtualInputName(device.getName())) return false;
        int sources = device.getSources();
        boolean gamepad = (sources & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
        boolean joystick = (sources & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
        if (!gamepad && !joystick) return false;

        boolean hasMouse = (sources & InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE;
        boolean alphabeticKeyboard = device.getKeyboardType() == InputDevice.KEYBOARD_TYPE_ALPHABETIC;

        // Standard dedicated gamepads / joysticks (no alphabetic keyboard, no mouse-only touchpad ambiguity)
        if (gamepad && !alphabeticKeyboard) return true;
        if (joystick && !hasMouse && !alphabeticKeyboard) return true;

        // Hybrid controllers (DualSense/PS4 touchpad reporting SOURCE_MOUSE, or Flydigi/8BitDo/GameSir
        // reporting keyboard+joystick): accept whenever real gamepad buttons or twin-axis joystick exist.
        for (boolean present : device.hasKeys(CONTROLLER_BUTTONS)) {
            if (present) return true;
        }
        boolean hasX = false;
        boolean hasY = false;
        for (int axis : JOYSTICK_AXES) {
            InputDevice.MotionRange range = findMotionRange(device, axis, InputDevice.SOURCE_JOYSTICK);
            if (range != null && range.getMax() > range.getMin()) {
                if (axis == MotionEvent.AXIS_X) hasX = true;
                else if (axis == MotionEvent.AXIS_Y) hasY = true;
                else if (!hasMouse) return true;
            }
        }
        return hasX && hasY;
    }

    public static boolean isControllerKeyEvent(KeyEvent event) {
        InputDevice sourceDevice = event.getDevice();
        if (sourceDevice == null || sourceDevice.isVirtual() || isSystemVirtualInputName(sourceDevice.getName())) {
            return false;
        }
        if (isBlocked(sourceDevice.getDescriptor())) return false;
        int key = event.getKeyCode();
        if (KeyEvent.isGamepadButton(key)) {
            return sourceDevice.supportsSource(InputDevice.SOURCE_GAMEPAD)
                    || sourceDevice.supportsSource(InputDevice.SOURCE_JOYSTICK);
        }
        boolean keyboard = event.isFromSource(InputDevice.SOURCE_KEYBOARD);
        if (!keyboard && (event.isFromSource(InputDevice.SOURCE_GAMEPAD)
                || event.isFromSource(InputDevice.SOURCE_JOYSTICK))) {
            return true;
        }
        if (key == KeyEvent.KEYCODE_BACK || key == KeyEvent.KEYCODE_MENU
                || key == KeyEvent.KEYCODE_HOME || key == KeyEvent.KEYCODE_MOVE_HOME
                || (key >= KeyEvent.KEYCODE_DPAD_UP && key <= KeyEvent.KEYCODE_DPAD_CENTER)) {
            return isGameController(sourceDevice) && (sourceDevice.supportsSource(InputDevice.SOURCE_GAMEPAD)
                    || sourceDevice.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC
                    || (!keyboard && event.isFromSource(InputDevice.SOURCE_DPAD)));
        }
        return false;
    }

    public float getCenteredAxis(MotionEvent event, int axis, int historyPos) {
        if (axis == MotionEvent.AXIS_HAT_X || axis == MotionEvent.AXIS_HAT_Y) {
            float value = event.getAxisValue(axis);
            return Math.abs(value) > 0.5f ? Math.signum(value) : 0.0f;
        }
        float value = historyPos < 0 ? event.getAxisValue(axis) : event.getHistoricalAxisValue(axis, historyPos);
        InputDevice device = event.getDevice();
        if (device != null) {
            InputDevice.MotionRange range = findMotionRange(device, axis, event.getSource());
            if (range != null && Math.abs(value) <= range.getFlat()) return 0.0f;
        }
        return Math.abs(value) >= STICK_DEAD_ZONE ? value : 0.0f;
    }

    public static boolean isJoystickDevice(MotionEvent event) {
        if (event == null || event.getAction() != MotionEvent.ACTION_MOVE) return false;
        if ((event.getSource() & InputDevice.SOURCE_JOYSTICK) != InputDevice.SOURCE_JOYSTICK) return false;
        InputDevice device = event.getDevice();
        return device != null && !device.isVirtual() && !isSystemVirtualInputName(device.getName())
                && !isBlocked(device.getDescriptor());
    }

    public static void clearCachedLayout(int deviceId) {
        synchronized (rightStickLayouts) {
            rightStickLayouts.remove(deviceId);
        }
    }

    public static int getButtonIdxByKeyCode(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_BUTTON_A: return IDX_BUTTON_A;
            case KeyEvent.KEYCODE_BUTTON_B: return IDX_BUTTON_B;
            case KeyEvent.KEYCODE_BUTTON_X: return IDX_BUTTON_X;
            case KeyEvent.KEYCODE_BUTTON_Y: return IDX_BUTTON_Y;
            case KeyEvent.KEYCODE_BUTTON_L1: return IDX_BUTTON_L1;
            case KeyEvent.KEYCODE_BUTTON_R1: return IDX_BUTTON_R1;
            case KeyEvent.KEYCODE_BUTTON_SELECT: return IDX_BUTTON_SELECT;
            case KeyEvent.KEYCODE_BUTTON_START: return IDX_BUTTON_START;
            case KeyEvent.KEYCODE_BUTTON_THUMBL: return IDX_BUTTON_L3;
            case KeyEvent.KEYCODE_BUTTON_THUMBR: return IDX_BUTTON_R3;
            case KeyEvent.KEYCODE_BUTTON_L2: return IDX_BUTTON_L2;
            case KeyEvent.KEYCODE_BUTTON_R2: return IDX_BUTTON_R2;
            case KeyEvent.KEYCODE_BUTTON_MODE: return IDX_BUTTON_GUIDE;
            default: return -1;
        }
    }

    public static int getButtonIdxByName(String name) {
        switch (name) {
            case "A": return IDX_BUTTON_A;
            case "B": return IDX_BUTTON_B;
            case "X": return IDX_BUTTON_X;
            case "Y": return IDX_BUTTON_Y;
            case "L1": return IDX_BUTTON_L1;
            case "R1": return IDX_BUTTON_R1;
            case "SELECT": return IDX_BUTTON_SELECT;
            case "START": return IDX_BUTTON_START;
            case "L3": return IDX_BUTTON_L3;
            case "R3": return IDX_BUTTON_R3;
            case "L2": return IDX_BUTTON_L2;
            case "R2": return IDX_BUTTON_R2;
            case "GUIDE": return IDX_BUTTON_GUIDE;
            default: return -1;
        }
    }
}
