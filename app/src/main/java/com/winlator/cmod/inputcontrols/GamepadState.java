package com.winlator.cmod.inputcontrols;

import java.nio.ByteBuffer;

public class GamepadState {
    public float thumbLX = 0;
    public float thumbLY = 0;
    public float thumbRX = 0;
    public float thumbRY = 0;
    public float triggerL = 0;
    public float triggerR = 0;
    public final boolean[] dpad = new boolean[4];
    public short buttons = 0;

    public byte getPovHat() {
        byte povHat = -1;
        if (dpad[0] && dpad[1]) povHat = 1;
        else if (dpad[1] && dpad[2]) povHat = 3;
        else if (dpad[2] && dpad[3]) povHat = 5;
        else if (dpad[3] && dpad[0]) povHat = 7;
        else if (dpad[0]) povHat = 0;
        else if (dpad[1]) povHat = 2;
        else if (dpad[2]) povHat = 4;
        else if (dpad[3]) povHat = 6;
        return povHat;
    }

    public void writeTo(ByteBuffer buffer) {
        buffer.putShort(buttons);
        buffer.put(getPovHat());
        buffer.putShort((short)(thumbLX * Short.MAX_VALUE));
        buffer.putShort((short)(thumbLY * Short.MAX_VALUE));
        buffer.putShort((short)(thumbRX * Short.MAX_VALUE));
        buffer.putShort((short)(thumbRY * Short.MAX_VALUE));
        buffer.put((byte)(triggerL * 255));
        buffer.put((byte)(triggerR * 255));
    }

    public void setPressed(int buttonIdx, boolean pressed) {
        int flag = 1<<buttonIdx;
        if (pressed) {
            buttons |= flag;
        }
        else buttons &= ~flag;
    }

    public boolean isPressed(int buttonIdx) {
        return (buttons & (1<<buttonIdx)) != 0;
    }

    public byte getDPadX() {
        return (byte)(dpad[1] ? 1 : (dpad[3] ? -1 : 0));
    }

    public byte getDPadY() {
        return (byte)(dpad[0] ? -1 : (dpad[2] ? 1 : 0));
    }

    public void copy(GamepadState other) {
        this.thumbLX = other.thumbLX;
        this.thumbLY = other.thumbLY;
        this.thumbRX = other.thumbRX;
        this.thumbRY = other.thumbRY;
        this.triggerL = other.triggerL;
        this.triggerR = other.triggerR;
        this.buttons = other.buttons;
        System.arraycopy(other.dpad, 0, this.dpad, 0, 4);
    }

    public void clear() {
        this.thumbLX = 0f;
        this.thumbLY = 0f;
        this.thumbRX = 0f;
        this.thumbRY = 0f;
        this.triggerL = 0f;
        this.triggerR = 0f;
        this.buttons = 0;
        this.dpad[0] = false;
        this.dpad[1] = false;
        this.dpad[2] = false;
        this.dpad[3] = false;
    }

    /** Merges another controller source (e.g., virtual on-screen controls) into this state. */
    public void merge(GamepadState other) {
        if (other == null) return;
        this.buttons |= other.buttons;
        for (int i = 0; i < 4; i++) {
            this.dpad[i] = this.dpad[i] || other.dpad[i];
        }
        if (other.triggerL > this.triggerL) this.triggerL = other.triggerL;
        if (other.triggerR > this.triggerR) this.triggerR = other.triggerR;
        if (other.thumbLX * other.thumbLX + other.thumbLY * other.thumbLY
                > this.thumbLX * this.thumbLX + this.thumbLY * this.thumbLY) {
            this.thumbLX = other.thumbLX;
            this.thumbLY = other.thumbLY;
        }
        if (other.thumbRX * other.thumbRX + other.thumbRY * other.thumbRY
                > this.thumbRX * this.thumbRX + this.thumbRY * this.thumbRY) {
            this.thumbRX = other.thumbRX;
            this.thumbRY = other.thumbRY;
        }
    }
}
