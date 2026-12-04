package com.winlator.cmod.inputcontrols;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PointF;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.Rect;
import android.view.MotionEvent;

import androidx.core.graphics.ColorUtils;

import com.winlator.cmod.core.CubicBezierInterpolator;
import com.winlator.cmod.math.Mathf;
import com.winlator.cmod.widget.InputControlsView;
import com.winlator.cmod.widget.TouchpadView;
import com.winlator.cmod.winhandler.MouseEventFlags;
import com.winlator.cmod.winhandler.WinHandler;
import com.winlator.cmod.xserver.XServer;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;

public class ControlElement {
    public static final float STICK_DEAD_ZONE = 0.15f;
    public static final float DPAD_DEAD_ZONE = 0.3f;
    public static final float STICK_SENSITIVITY = 2.0f;
    public static final float STICK_CROSS_ZONE = 0.3f;
    public static final float TRACKPAD_MIN_SPEED = 0.8f;
    public static final float TRACKPAD_MAX_SPEED = 20.0f;
    public static final byte TRACKPAD_ACCELERATION_THRESHOLD = 4;
    public static final short BUTTON_MIN_TIME_TO_KEEP_PRESSED = 300;
    public enum Type {
        BUTTON, D_PAD, RANGE_BUTTON, STICK, TRACKPAD, DYNAMIC_STICK;

        public static String[] names() {
            Type[] types = values();
            String[] names = new String[types.length];
            for (int i = 0; i < types.length; i++) names[i] = types[i].name().replace("_", "-");
            return names;
        }
    }
    public enum Shape {
        CIRCLE, RECT, ROUND_RECT, SQUARE;

        public static String[] names() {
            Shape[] shapes = values();
            String[] names = new String[shapes.length];
            for (int i = 0; i < shapes.length; i++) names[i] = shapes[i].name().replace("_", " ");
            return names;
        }
    }
    public enum Range {
        FROM_A_TO_Z(26), FROM_0_TO_9(10), FROM_F1_TO_F12(12), FROM_NP0_TO_NP9(10);
        public final byte max;

        Range(int max) {
            this.max = (byte)max;
        }

        public static String[] names() {
            Range[] ranges = values();
            String[] names = new String[ranges.length];
            for (int i = 0; i < ranges.length; i++) names[i] = ranges[i].name().replace("_", " ");
            return names;
        }
    }
    private final InputControlsView inputControlsView;
    private Type type = Type.BUTTON;
    private Shape shape = Shape.CIRCLE;
    private Binding[] bindings = {Binding.NONE, Binding.NONE, Binding.NONE, Binding.NONE};
    private float scale = 1.0f;
    private float deadZone = STICK_DEAD_ZONE;
    private float areaWidthRatio = 0.38f;
    private float areaHeightRatio = 0.64f;
    private float stickRadiusRatio = 0.14f;
    private float dynamicThumbX;
    private float dynamicThumbY;
    // DroidDeck-style floating stick anchor + double-tap L3/R3 click state
    private boolean stickAnchored = false;
    private float stickAnchorX;
    private float stickAnchorY;
    private long stickDownMs = 0L;
    private long lastStickUpMs = 0L;
    private float stickDownX = 0f;
    private float stickDownY = 0f;
    private float stickMaxTravel = 0f;
    private boolean stickClickHeld = false;
    private static final long DROIDDECK_STICK_TAP_MS = 200L;
    private static final long DROIDDECK_STICK_CLICK_WINDOW_MS = 300L;
    private static final float DROIDDECK_FLOATING_CAPTURE_MULT = 2.15f;
    private short x;
    private short y;
    private boolean selected = false;
    private boolean toggleSwitch = false;
    private float opacity = 1.0f;
    private int customColor = 0; 
    private ColorFilter customColorFilter = null;
    private ColorFilter themeColorFilter = null;
    private int themeColorFilterColor = 1; 
    private boolean mouseMoveMode = false;
    private String customIconPath = null;
    private Bitmap customIconBitmap = null;
    private int currentPointerId = -1;
    private final Rect boundingBox = new Rect();
    private boolean[] states = new boolean[4];
    private boolean boundingBoxNeedsUpdate = true;
    private String text = "";
    private byte iconId;
    private Range range;
    private byte orientation;
    private PointF currentPosition;
    private RangeScroller scroller;
    private CubicBezierInterpolator interpolator;
    private Object touchTime;

    public ControlElement(InputControlsView inputControlsView) {
        this.inputControlsView = inputControlsView;
    }

    private void reset() {
        setBinding(Binding.NONE);
        scroller = null;

        if (type == Type.STICK || type == Type.DYNAMIC_STICK) {
            if (bindings.length < 4) setBindingCount(4);
            bindings[0] = Binding.KEY_W;
            bindings[1] = Binding.KEY_D;
            bindings[2] = Binding.KEY_S;
            bindings[3] = Binding.KEY_A;
        }
        else if(type == Type.D_PAD){
            bindings[0] = Binding.GAMEPAD_DPAD_UP;
            bindings[1] = Binding.GAMEPAD_DPAD_RIGHT;
            bindings[2] = Binding.GAMEPAD_DPAD_DOWN;
            bindings[3] = Binding.GAMEPAD_DPAD_LEFT;
        }
        else if (type == Type.TRACKPAD) {
            bindings[0] = Binding.GAMEPAD_RIGHT_THUMB_UP;
            bindings[1] = Binding.GAMEPAD_RIGHT_THUMB_RIGHT;
            bindings[2] = Binding.GAMEPAD_RIGHT_THUMB_DOWN;
            bindings[3] = Binding.GAMEPAD_RIGHT_THUMB_LEFT;
        }
        else if (type == Type.RANGE_BUTTON) {
            scroller = new RangeScroller(inputControlsView, this);
        }

        text = "";
        iconId = 0;
        range = null;
        boundingBoxNeedsUpdate = true;
    }

    public Type getType() {
        return type;
    }

    public void setType(Type type) {
        this.type = type;
        reset();
    }

    public int getBindingCount() {
        return bindings.length;
    }

    public int getFirstBindingIndex() {
        for (int i = 0; i < bindings.length; i++) if (bindings[i] != Binding.NONE) return i;
        return 0;
    }

    public int getLastBindingIndex() {
        int last = 0;
        for (int i = 0; i < bindings.length; i++) if (bindings[i] != Binding.NONE) last = i;
        return last;
    }

    public void setBindingCount(int bindingCount) {
        bindings = new Binding[bindingCount];
        setBinding(Binding.NONE);
        states = new boolean[bindingCount];
        boundingBoxNeedsUpdate = true;
    }

    public Shape getShape() {
        return shape;
    }

    public void setShape(Shape shape) {
        this.shape = shape;
        boundingBoxNeedsUpdate = true;
    }

    public Range getRange() {
        return range != null ? range : Range.FROM_A_TO_Z;
    }

    public void setRange(Range range) {
        this.range = range;
    }

    public byte getOrientation() {
        return orientation;
    }

    public void setOrientation(byte orientation) {
        this.orientation = orientation;
        boundingBoxNeedsUpdate = true;
    }

    public boolean isToggleSwitch() {
        return toggleSwitch;
    }

    public void setToggleSwitch(boolean toggleSwitch) {
        this.toggleSwitch = toggleSwitch;
    }

    public boolean isMouseMoveMode() {
        return mouseMoveMode;
    }

    public void setMouseMoveMode(boolean mouseMoveMode) {
        this.mouseMoveMode = mouseMoveMode;
    }

    public String getCustomIconPath() {
        return customIconPath;
    }

    public void setCustomIconPath(String path) {
        if (customIconBitmap != null) {
            customIconBitmap.recycle();
            customIconBitmap = null;
        }
        this.customIconPath = path;
    }

    public Binding getBindingAt(int index) {
        return index < bindings.length ? bindings[index] : Binding.NONE;
    }

    public void setBindingAt(int index, Binding binding) {
        if (index >= bindings.length) {
            int oldLength = bindings.length;
            bindings = Arrays.copyOf(bindings, index+1);
            Arrays.fill(bindings, oldLength, bindings.length, Binding.NONE);
            states = new boolean[bindings.length];
            boundingBoxNeedsUpdate = true;
        }
        bindings[index] = binding;
    }

    public void setBinding(Binding binding) {
        Arrays.fill(bindings, binding);
    }

    public float getScale() {
        return scale;
    }

    public void setScale(float scale) {
        this.scale = scale;
        boundingBoxNeedsUpdate = true;
    }

    public float getDeadZone() {
        return deadZone;
    }

    public void setDeadZone(float deadZone) {
        if (Float.isNaN(deadZone) || Float.isInfinite(deadZone)) return;
        this.deadZone = Math.max(0f, Math.min(0.5f, deadZone));
    }

    public float getAreaWidthRatio() { return areaWidthRatio; }
    public void setAreaWidthRatio(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return;
        areaWidthRatio = Math.max(0.15f, Math.min(1f, value));
        boundingBoxNeedsUpdate = true;
    }

    public float getAreaHeightRatio() { return areaHeightRatio; }
    public void setAreaHeightRatio(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return;
        areaHeightRatio = Math.max(0.15f, Math.min(1f, value));
        boundingBoxNeedsUpdate = true;
    }

    public float getStickRadiusRatio() { return stickRadiusRatio; }
    public void setStickRadiusRatio(float value) {
        if (Float.isNaN(value) || Float.isInfinite(value)) return;
        stickRadiusRatio = Math.max(0.05f, Math.min(0.3f, value));
    }

    public boolean isDynamicStickActive() {
        return type == Type.DYNAMIC_STICK && currentPointerId != -1;
    }

    public int getDynamicStickRadiusPixels() {
        return Math.max(1, (int)(Math.min(inputControlsView.getMaxWidth(),
                inputControlsView.getMaxHeight()) * stickRadiusRatio * scale));
    }

    public float getOpacity() {
        return opacity;
    }

    public void setOpacity(float opacity) {
        this.opacity = Math.max(0f, Math.min(1f, opacity));
    }

    public short getX() {
        return x;
    }

    public void setX(int x) {
        this.x = (short)x;
        boundingBoxNeedsUpdate = true;
    }

    public short getY() {
        return y;
    }

    public void setY(int y) {
        this.y = (short)y;
        boundingBoxNeedsUpdate = true;
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelected(boolean selected) {
        this.selected = selected;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text != null ? text : "";
    }

    public byte getIconId() {
        return iconId;
    }

    public void setIconId(int iconId) {
        this.iconId = (byte)iconId;
    }

    public int getCustomColor() {
        return customColor;
    }

    public void setCustomColor(int customColor) {
        this.customColor = customColor;
        this.customColorFilter = customColor != 0 ? new PorterDuffColorFilter(customColor, PorterDuff.Mode.SRC_IN) : null;
    }

    public boolean hasCustomColor() {
        return customColor != 0;
    }

    public Rect getBoundingBox() {
        if (boundingBoxNeedsUpdate) computeBoundingBox();
        return boundingBox;
    }

    private Rect computeBoundingBox() {
        int snappingSize = inputControlsView.getSnappingSize();
        int halfWidth = 0;
        int halfHeight = 0;

        switch (type) {
            case BUTTON:
                switch (shape) {
                    case RECT:
                    case ROUND_RECT:
                        halfWidth = snappingSize * 4;
                        halfHeight = snappingSize * 2;
                        break;
                    case SQUARE:
                        halfWidth = (int)(snappingSize * 2.5f);
                        halfHeight = (int)(snappingSize * 2.5f);
                        break;
                    case CIRCLE:
                        halfWidth = snappingSize * 3;
                        halfHeight = snappingSize * 3;
                        break;
                }
                break;
            case D_PAD: {
                halfWidth = snappingSize * 8;
                halfHeight = snappingSize * 8;
                break;
            }
            case DYNAMIC_STICK: {
                halfWidth = (int)(inputControlsView.getMaxWidth() * areaWidthRatio * 0.5f);
                halfHeight = (int)(inputControlsView.getMaxHeight() * areaHeightRatio * 0.5f);
                break;
            }
            case TRACKPAD:
            case STICK: {
                halfWidth = snappingSize * 6;
                halfHeight = snappingSize * 6;
                break;
            }
            case RANGE_BUTTON: {
                halfWidth = snappingSize * ((bindings.length * 4) / 2);
                halfHeight = snappingSize * 2;

                if (orientation == 1) {
                    int tmp = halfWidth;
                    halfWidth = halfHeight;
                    halfHeight = tmp;
                }
                break;
            }
        }

        if (type != Type.DYNAMIC_STICK) {
            halfWidth *= scale;
            halfHeight *= scale;
        }
        boundingBox.set(x - halfWidth, y - halfHeight, x + halfWidth, y + halfHeight);
        boundingBoxNeedsUpdate = false;
        return boundingBox;
    }

    private String getBindingTextAt(int index) {
        Binding binding = getBindingAt(index);
        String text = binding.toString().replace("NUMPAD ", "NP").replace("BUTTON ", "");
        if (text.length() > 7) {
            String[] parts = text.split(" ");
            StringBuilder sb = new StringBuilder();
            for (String part : parts) sb.append(part.charAt(0));
            return (binding.isMouse() ? "M" : "")+ sb;
        }
        else return text;
    }

    private String getDisplayText() {
        if (text != null && !text.isEmpty()) {
            return text;
        }
        else if (type == Type.BUTTON) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < bindings.length; i++) {
                if (bindings[i] != Binding.NONE) {
                    if (sb.length() > 0) sb.append("+");
                    sb.append(getBindingTextAt(i));
                }
            }
            return sb.length() > 0 ? sb.toString() : getBindingTextAt(0);
        }
        else return getBindingTextAt(0);
    }

    private static float getTextSizeForWidth(Paint paint, String text, float desiredWidth) {
        final byte testTextSize = 48;
        paint.setTextSize(testTextSize);
        return testTextSize * desiredWidth / paint.measureText(text);
    }

    private static String getRangeTextForIndex(Range range, int index) {
        String text = "";
        switch (range) {
            case FROM_A_TO_Z:
                text = String.valueOf((char)(65 + index));
                break;
            case FROM_0_TO_9:
                text = String.valueOf((index + 1) % 10);
                break;
            case FROM_F1_TO_F12:
                text = "F"+(index + 1);
                break;
            case FROM_NP0_TO_NP9:
                text = "NP"+((index + 1) % 10);
                break;
        }
        return text;
    }

    private static Binding getRangeBindingForIndex(Range range, int index) {
        switch (range) {
            case FROM_A_TO_Z:
                return Binding.valueOf("KEY_"+((char)(65 + index)));
            case FROM_0_TO_9:
                return Binding.valueOf("KEY_"+((index + 1) % 10));
            case FROM_F1_TO_F12:
                return Binding.valueOf("KEY_F"+(index + 1));
            case FROM_NP0_TO_NP9:
                return Binding.valueOf("KEY_KP_"+((index + 1) % 10));
            default:
                return Binding.NONE;
        }
    }

    private static int rgba(int a, int r, int g, int b) {
        return ((a & 0xff) << 24) | ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
    }

    
    
    
    private float getEffectiveOpacity() {
        float combined = opacity * inputControlsView.getOverlayOpacity();
        return inputControlsView.isEditMode() ? Math.max(0.35f, combined) : combined;
    }

    
    
    
    private int withAlpha(int color, int alpha) {
        int scaledAlpha = (int)(alpha * getEffectiveOpacity());
        if (scaledAlpha < 0) scaledAlpha = 0;
        if (scaledAlpha > 255) scaledAlpha = 255;
        return (color & 0x00ffffff) | ((scaledAlpha & 0xff) << 24);
    }

    // Keep only the live stick feedback legible with a translucent overlay.
    // The existing draw calls and dirty regions remain unchanged.
    private int withStickFeedbackAlpha(int color, int alpha) {
        float effectiveOpacity = getEffectiveOpacity();
        if (opacity > 0f && inputControlsView.getOverlayOpacity() > 0f)
            effectiveOpacity = Math.max(effectiveOpacity, 0.7f);
        int scaledAlpha = Math.min(255, (int)(alpha * effectiveOpacity));
        return (color & 0x00ffffff) | (scaledAlpha << 24);
    }

    private static final int WINLATOR_BLUE = 0xff1a9fff;
    private static final int DARK_SURFACE = 0xff0a0b0d;
    private static final int EDGE_SOFT = 0xff2c313a;
    private static final int DECK_KNOB = 0xff2a2d33;
    private static final int DECK_DPAD_BODY = 0xff15181e;
    private static final int DECK_TEXT = 0xfff2f4f7;

    private int getThemeColor() {
        if (customColor != 0) return customColor;
        ControlsProfile profile = inputControlsView.getProfile();
        int schemeColor = profile != null ? profile.getThemeColor() : 0;
        return schemeColor != 0 ? schemeColor : WINLATOR_BLUE;
    }

    private boolean isVisuallyPressed() {
        return selected || currentPointerId != -1;
    }

    private Rect expandedBounds(Rect rect, int padding) {
        return new Rect(rect.left - padding, rect.top - padding, rect.right + padding, rect.bottom + padding);
    }

    private void invalidateSelf() {
        Rect rect = getBoundingBox();
        int pad = Math.max(4, inputControlsView.getSnappingSize() * 2);
        if (type == Type.STICK) {
            pad = Math.max(pad, Math.max(rect.width(), rect.height()) * 2);
        }
        if (type == Type.DYNAMIC_STICK) pad = Math.max(pad, getDynamicStickRadiusPixels() * 2);
        inputControlsView.invalidateElement(expandedBounds(rect, pad));
    }

    private void invalidateDynamicThumb(float oldX, float oldY, float newX, float newY) {
        int pad = (int)(getDynamicStickRadiusPixels() * 0.5f) + 4;
        inputControlsView.invalidate((int)Math.floor(Math.min(oldX, newX)) - pad,
                (int)Math.floor(Math.min(oldY, newY)) - pad,
                (int)Math.ceil(Math.max(oldX, newX)) + pad,
                (int)Math.ceil(Math.max(oldY, newY)) + pad);
    }

    private void setupPaint(Paint paint, Paint.Style style, int color, float strokeWidth) {
        paint.setStyle(style);
        paint.setColor(color);
        paint.setStrokeWidth(strokeWidth);
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setColorFilter(null);
        paint.setAntiAlias(true);
    }

    private void drawCenteredText(Canvas canvas, String text, float cx, float cy, float maxWidth, float maxSize, int color) {
        Paint paint = inputControlsView.getPaint();
        int alpha = (color >>> 24) & 0xff;
        setupPaint(paint, Paint.Style.FILL, withAlpha(color, alpha), 0);
        paint.setTextSize(Math.min(getTextSizeForWidth(paint, text, maxWidth), maxSize));
        canvas.drawText(text, cx, cy - ((paint.descent() + paint.ascent()) * 0.5f), paint);
    }

    private int colorForText(String text) {
        if (customColor != 0) return customColor;
        if (text != null) {
            String t = text.trim();
            if ("A".equalsIgnoreCase(t)) return 0xff38d86b;
            if ("B".equalsIgnoreCase(t)) return 0xffff5c5c;
            if ("X".equalsIgnoreCase(t)) return 0xff38a8ff;
            if ("Y".equalsIgnoreCase(t)) return 0xffffd54f;
        }
        return getThemeColor();
    }

    private String formatDeckLabel(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if ("SELECT".equalsIgnoreCase(t) || "BACK".equalsIgnoreCase(t)) return "\u29c9";
        if ("START".equalsIgnoreCase(t)) return "\u2630";
        return raw;
    }

    private void drawSoftRoundRect(Canvas canvas, float left, float top, float right, float bottom, float radius, boolean active) {
        Paint paint = inputControlsView.getPaint();
        int accent = getThemeColor();

        // DroidDeck dark carbon surface + subtle active wash
        setupPaint(paint, Paint.Style.FILL, active ? withAlpha(accent, 148) : withAlpha(DARK_SURFACE, 152), 0);
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint);

        if (active) {
            setupPaint(paint, Paint.Style.STROKE, withAlpha(accent, 76), Math.max(1.5f, inputControlsView.getSnappingSize() * 0.48f * scale));
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint);
        }

        setupPaint(paint, Paint.Style.STROKE, active ? withAlpha(accent, 245) : withAlpha(EDGE_SOFT, 195),
                Math.max(1.5f, inputControlsView.getSnappingSize() * (active ? 0.24f : 0.16f) * scale));
        canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint);
    }

    private void drawSoftCircle(Canvas canvas, float cx, float cy, float radius, boolean active, int accentColor, boolean fillActive) {
        Paint paint = inputControlsView.getPaint();

        setupPaint(paint, Paint.Style.FILL, active && fillActive ? withAlpha(accentColor, 156) : withAlpha(DARK_SURFACE, 156), 0);
        canvas.drawCircle(cx, cy, radius, paint);

        if (active) {
            setupPaint(paint, Paint.Style.STROKE, withAlpha(accentColor, 82), Math.max(1.5f, inputControlsView.getSnappingSize() * 0.50f * scale));
            canvas.drawCircle(cx, cy, radius, paint);
        }

        setupPaint(paint, Paint.Style.STROKE, active ? withAlpha(accentColor, 248) : withAlpha(EDGE_SOFT, 200),
                Math.max(1.5f, inputControlsView.getSnappingSize() * (active ? 0.24f : 0.16f) * scale));
        canvas.drawCircle(cx, cy, radius, paint);
    }

    private void drawTriangle(Canvas canvas, float cx, float cy, float size, int direction, int color) {
        Paint paint = inputControlsView.getPaint();
        Path path = inputControlsView.getPath();
        path.reset();

        if (direction == 0) { 
            path.moveTo(cx, cy - size);
            path.lineTo(cx - size * 0.85f, cy + size * 0.65f);
            path.lineTo(cx + size * 0.85f, cy + size * 0.65f);
        }
        else if (direction == 1) { 
            path.moveTo(cx + size, cy);
            path.lineTo(cx - size * 0.65f, cy - size * 0.85f);
            path.lineTo(cx - size * 0.65f, cy + size * 0.85f);
        }
        else if (direction == 2) { 
            path.moveTo(cx, cy + size);
            path.lineTo(cx - size * 0.85f, cy - size * 0.65f);
            path.lineTo(cx + size * 0.85f, cy - size * 0.65f);
        }
        else { 
            path.moveTo(cx - size, cy);
            path.lineTo(cx + size * 0.65f, cy - size * 0.85f);
            path.lineTo(cx + size * 0.65f, cy + size * 0.85f);
        }
        path.close();

        setupPaint(paint, Paint.Style.FILL, color, 0);
        canvas.drawPath(path, paint);
    }

    private void drawDPadPiece(Canvas canvas, float cx, float cy, float size, int direction, boolean active) {
        float radius = size * 0.28f;
        drawSoftRoundRect(canvas, cx - size * 0.5f, cy - size * 0.5f, cx + size * 0.5f, cy + size * 0.5f, radius, active);
        drawTriangle(canvas, cx, cy, size * 0.22f, direction, active ? withAlpha(0xffffffff, 255) : withAlpha(getThemeColor(), 255));
    }

    private void drawMouseGlyph(Canvas canvas, float cx, float cy, float size, int color) {
        Paint paint = inputControlsView.getPaint();
        float w = size * 0.42f;
        float h = size * 0.62f;
        float r = w * 0.5f;
        setupPaint(paint, Paint.Style.STROKE, color, Math.max(1f, size * 0.035f));
        canvas.drawRoundRect(cx - w * 0.5f, cy - h * 0.5f, cx + w * 0.5f, cy + h * 0.5f, r, r, paint);
        canvas.drawLine(cx, cy - h * 0.48f, cx, cy - h * 0.15f, paint);
    }

    public void draw(Canvas canvas) {
        int snappingSize = inputControlsView.getSnappingSize();
        Paint paint = inputControlsView.getPaint();
        Rect boundingBox = getBoundingBox();
        float strokeWidth = Math.max(1f, snappingSize * 0.16f * scale);
        boolean active = isVisuallyPressed();

        switch (type) {
            case BUTTON: {
                float cx = boundingBox.centerX();
                float cy = boundingBox.centerY();
                float w = boundingBox.width();
                float h = boundingBox.height();

                String label = getDisplayText();
                int accent = colorForText(label);
                boolean faceButton = "A".equalsIgnoreCase(label) || "B".equalsIgnoreCase(label) || "X".equalsIgnoreCase(label) || "Y".equalsIgnoreCase(label);

                switch (shape) {
                    case CIRCLE: {
                        
                        drawSoftCircle(canvas, cx, cy, w * 0.5f, active, accent, true);
                        break;
                    }
                    case RECT:
                    case ROUND_RECT: {
                        float radius = h * 0.45f;
                        drawSoftRoundRect(canvas, boundingBox.left, boundingBox.top, boundingBox.right, boundingBox.bottom, radius, active);
                        break;
                    }
                    case SQUARE: {
                        float radius = snappingSize * 1.05f * scale;
                        drawSoftRoundRect(canvas, boundingBox.left, boundingBox.top, boundingBox.right, boundingBox.bottom, radius, active);
                        break;
                    }
                }

                if (iconId > 0 || customIconPath != null) {
                    drawIcon(canvas, cx, cy, w, h, iconId);
                }
                else {
                    String deckLabel = formatDeckLabel(label);
                    int textColor = active ? 0xffffffff : (faceButton ? accent : DECK_TEXT);
                    paint.setFakeBoldText(true);
                    drawCenteredText(canvas, deckLabel, cx, cy, w * 0.62f, snappingSize * 2.2f * scale, textColor);
                    paint.setFakeBoldText(false);
                }
                break;
            }

            case D_PAD: {
                // DroidDeck unified single-piece rounded cross D-Pad
                float cx = boundingBox.centerX();
                float cy = boundingBox.centerY();
                float size = Math.min(boundingBox.width(), boundingBox.height()) * 0.86f;
                float half = size * 0.5f;
                float thick = size / 6.0f;
                float armCorner = Math.max(4f, snappingSize * 0.85f * scale);
                int accent = getThemeColor();

                // Soft circular backdrop halo like Steam Deck pad well
                setupPaint(paint, Paint.Style.FILL, withAlpha(DARK_SURFACE, 115), 0);
                canvas.drawCircle(cx, cy, half * 1.06f, paint);
                setupPaint(paint, Paint.Style.STROKE, withAlpha(EDGE_SOFT, 145), Math.max(1f, snappingSize * 0.14f * scale));
                canvas.drawCircle(cx, cy, half * 1.06f, paint);

                boolean upOn = states.length > 0 && states[0];
                boolean rightOn = states.length > 1 && states[1];
                boolean downOn = states.length > 2 && states[2];
                boolean leftOn = states.length > 3 && states[3];

                // Vertical & horizontal cross body
                setupPaint(paint, Paint.Style.FILL, withAlpha(DECK_KNOB, 210), 0);
                canvas.drawRoundRect(cx - thick, cy - half, cx + thick, cy + half, armCorner, armCorner, paint);
                canvas.drawRoundRect(cx - half, cy - thick, cx + half, cy + thick, armCorner, armCorner, paint);

                // Active directional arm highlights
                if (upOn) {
                    setupPaint(paint, Paint.Style.FILL, withAlpha(accent, 225), 0);
                    canvas.drawRoundRect(cx - thick, cy - half, cx + thick, cy - thick * 0.4f, armCorner, armCorner, paint);
                }
                if (rightOn) {
                    setupPaint(paint, Paint.Style.FILL, withAlpha(accent, 225), 0);
                    canvas.drawRoundRect(cx + thick * 0.4f, cy - thick, cx + half, cy + thick, armCorner, armCorner, paint);
                }
                if (downOn) {
                    setupPaint(paint, Paint.Style.FILL, withAlpha(accent, 225), 0);
                    canvas.drawRoundRect(cx - thick, cy + thick * 0.4f, cx + thick, cy + half, armCorner, armCorner, paint);
                }
                if (leftOn) {
                    setupPaint(paint, Paint.Style.FILL, withAlpha(accent, 225), 0);
                    canvas.drawRoundRect(cx - half, cy - thick, cx - thick * 0.4f, cy + thick, armCorner, armCorner, paint);
                }

                // Center pivot depression
                setupPaint(paint, Paint.Style.FILL, withAlpha(DECK_DPAD_BODY, 185), 0);
                canvas.drawCircle(cx, cy, thick * 0.52f, paint);

                // Crisp directional chevrons
                float arrowDist = (half + thick) * 0.52f;
                float arrowSize = thick * 0.38f;
                drawTriangle(canvas, cx, cy - arrowDist, arrowSize, 0, upOn ? withAlpha(0xffffffff, 255) : withAlpha(DECK_TEXT, 210));
                drawTriangle(canvas, cx + arrowDist, cy, arrowSize, 1, rightOn ? withAlpha(0xffffffff, 255) : withAlpha(DECK_TEXT, 210));
                drawTriangle(canvas, cx, cy + arrowDist, arrowSize, 2, downOn ? withAlpha(0xffffffff, 255) : withAlpha(DECK_TEXT, 210));
                drawTriangle(canvas, cx - arrowDist, cy, arrowSize, 3, leftOn ? withAlpha(0xffffffff, 255) : withAlpha(DECK_TEXT, 210));
                break;
            }

            case RANGE_BUTTON: {
                Range range = getRange();
                float radius = snappingSize * 0.9f * scale;
                float elementSize = scroller.getElementSize();
                float minTextSize = snappingSize * 2 * scale;
                float scrollOffset = scroller.getScrollOffset();
                byte[] rangeIndex = scroller.getRangeIndex();
                Path path = inputControlsView.getPath();
                path.reset();

                drawSoftRoundRect(canvas, boundingBox.left, boundingBox.top, boundingBox.right, boundingBox.bottom, radius, active);

                canvas.save();
                path.addRoundRect(boundingBox.left, boundingBox.top, boundingBox.right, boundingBox.bottom, radius, radius, Path.Direction.CW);
                canvas.clipPath(path);

                
                
                boolean isPressingSegment = currentPointerId != -1 && !scroller.isScrolling();
                Binding pressedBinding = scroller.getBinding();

                if (orientation == 0) {
                    float startX = boundingBox.left - scrollOffset % elementSize;
                    for (byte i = rangeIndex[0]; i < rangeIndex[1]; i++) {
                        int index = i % range.max;
                        String text = getRangeTextForIndex(range, index);
                        boolean segmentPressed = isPressingSegment && pressedBinding == getRangeBindingForIndex(range, index);
                        if (startX < boundingBox.right && startX + elementSize > boundingBox.left) {
                            if (segmentPressed) {
                                setupPaint(paint, Paint.Style.FILL, withAlpha(getThemeColor(), 150), 0);
                                canvas.drawRect(startX, boundingBox.top, startX + elementSize, boundingBox.bottom, paint);
                            }
                            drawCenteredText(canvas, text, startX + elementSize * 0.5f, y, elementSize - strokeWidth * 2, minTextSize, segmentPressed ? 0xffffffff : getThemeColor());
                        }
                        startX += elementSize;
                    }
                }
                else {
                    float startY = boundingBox.top - scrollOffset % elementSize;
                    for (byte i = rangeIndex[0]; i < rangeIndex[1]; i++) {
                        String text = getRangeTextForIndex(range, i);
                        boolean segmentPressed = isPressingSegment && pressedBinding == getRangeBindingForIndex(range, i);
                        if (startY < boundingBox.bottom && startY + elementSize > boundingBox.top) {
                            if (segmentPressed) {
                                setupPaint(paint, Paint.Style.FILL, withAlpha(getThemeColor(), 150), 0);
                                canvas.drawRect(boundingBox.left, startY, boundingBox.right, startY + elementSize, paint);
                            }
                            drawCenteredText(canvas, text, x, startY + elementSize * 0.5f, boundingBox.width() - strokeWidth * 2, minTextSize, segmentPressed ? 0xffffffff : getThemeColor());
                        }
                        startY += elementSize;
                    }
                }
                canvas.restore();
                break;
            }

            case DYNAMIC_STICK: {
                if (inputControlsView.isEditMode()) {
                    float corner = snappingSize * 1.5f;
                    setupPaint(paint, Paint.Style.FILL, withAlpha(getThemeColor(), selected ? 48 : 24), 0);
                    canvas.drawRoundRect(boundingBox.left, boundingBox.top,
                            boundingBox.right, boundingBox.bottom, corner, corner, paint);
                    setupPaint(paint, Paint.Style.STROKE, withAlpha(getThemeColor(), selected ? 210 : 100),
                            Math.max(1f, snappingSize * 0.15f));
                    canvas.drawRoundRect(boundingBox.left, boundingBox.top,
                            boundingBox.right, boundingBox.bottom, corner, corner, paint);
                    drawCenteredText(canvas, "Dynamic Stick", boundingBox.centerX(),
                            boundingBox.centerY(), boundingBox.width() * 0.8f,
                            snappingSize * 1.8f, withAlpha(getThemeColor(), 210));
                }
                if (currentPointerId == -1 || currentPosition == null) break;
                float radius = getDynamicStickRadiusPixels();
                float cx = currentPosition.x;
                float cy = currentPosition.y;
                setupPaint(paint, Paint.Style.FILL, withAlpha(DARK_SURFACE, 118), 0);
                canvas.drawCircle(cx, cy, radius, paint);
                setupPaint(paint, Paint.Style.STROKE, withStickFeedbackAlpha(getThemeColor(), 225),
                        Math.max(1f, snappingSize * 0.22f * scale));
                canvas.drawCircle(cx, cy, radius, paint);
                setupPaint(paint, Paint.Style.FILL, withStickFeedbackAlpha(getThemeColor(), 180), 0);
                canvas.drawCircle(dynamicThumbX, dynamicThumbY, radius * 0.42f, paint);
                setupPaint(paint, Paint.Style.STROKE, withStickFeedbackAlpha(0xffffffff, 245),
                        Math.max(1f, snappingSize * 0.12f * scale));
                canvas.drawCircle(dynamicThumbX, dynamicThumbY, radius * 0.42f, paint);
                break;
            }

            case STICK: {
                float homeCx = boundingBox.centerX();
                float homeCy = boundingBox.centerY();
                float outer = boundingBox.height() * 0.5f;
                float thumbRadius = outer * 0.45f;
                int accent = getThemeColor();
                boolean touching = currentPointerId != -1;
                float cx = (touching && stickAnchored) ? stickAnchorX : homeCx;
                float cy = (touching && stickAnchored) ? stickAnchorY : homeCy;

                // Subtle ghost home ring when the floating stick is anchored away from home
                if (touching && stickAnchored && Math.hypot(cx - homeCx, cy - homeCy) > 6f) {
                    setupPaint(paint, Paint.Style.STROKE, withAlpha(EDGE_SOFT, 95), Math.max(1f, snappingSize * 0.12f * scale));
                    canvas.drawCircle(homeCx, homeCy, outer * 0.45f, paint);
                }

                // DroidDeck outer travel well
                setupPaint(paint, Paint.Style.FILL, withAlpha(DARK_SURFACE, touching ? 150 : 120), 0);
                canvas.drawCircle(cx, cy, outer, paint);

                setupPaint(paint, Paint.Style.STROKE, touching
                        ? withStickFeedbackAlpha(accent, 235)
                        : withAlpha(EDGE_SOFT, 200),
                        Math.max(1.5f, snappingSize * (touching ? 0.24f : 0.16f) * scale));
                canvas.drawCircle(cx, cy, outer * 0.98f, paint);

                float thumbstickX = touching ? getCurrentPosition().x : homeCx;
                float thumbstickY = touching ? getCurrentPosition().y : homeCy;

                // Radial tether line when deflected
                if (touching && Math.hypot(thumbstickX - cx, thumbstickY - cy) > 4f) {
                    setupPaint(paint, Paint.Style.STROKE, withStickFeedbackAlpha(accent, 120),
                            Math.max(1.5f, snappingSize * 0.14f * scale));
                    canvas.drawLine(cx, cy, thumbstickX, thumbstickY, paint);
                }

                // DroidDeck tactile thumb cap
                setupPaint(paint, Paint.Style.FILL, (touching || stickClickHeld)
                        ? withStickFeedbackAlpha(accent, stickClickHeld ? 235 : 185)
                        : withAlpha(DECK_KNOB, 215), 0);
                canvas.drawCircle(thumbstickX, thumbstickY, thumbRadius, paint);

                setupPaint(paint, Paint.Style.STROKE, touching
                        ? withStickFeedbackAlpha(0xffffffff, 240)
                        : withAlpha(EDGE_SOFT, 180),
                        Math.max(1.2f, snappingSize * 0.14f * scale));
                canvas.drawCircle(thumbstickX, thumbstickY, thumbRadius * 0.96f, paint);

                // Clean L / R center glyph like DroidDeck StickView
                Binding fb = getBindingAt(0);
                String stickGlyph = (fb == Binding.GAMEPAD_RIGHT_THUMB_UP || fb == Binding.GAMEPAD_RIGHT_THUMB_DOWN
                        || fb == Binding.GAMEPAD_RIGHT_THUMB_LEFT || fb == Binding.GAMEPAD_RIGHT_THUMB_RIGHT) ? "R"
                        : (fb.isGamepad() ? "L" : "");
                if (!stickGlyph.isEmpty()) {
                    paint.setFakeBoldText(true);
                    drawCenteredText(canvas, stickGlyph, thumbstickX, thumbstickY, thumbRadius * 0.9f,
                            thumbRadius * 0.72f, touching ? 0xffffffff : withAlpha(DECK_TEXT, 195));
                    paint.setFakeBoldText(false);
                }
                break;
            }

            case TRACKPAD: {
                
                float radius = boundingBox.height() * 0.18f;
                drawSoftRoundRect(canvas, boundingBox.left, boundingBox.top, boundingBox.right, boundingBox.bottom, radius, active);
                drawMouseGlyph(canvas, boundingBox.centerX(), boundingBox.centerY(), Math.min(boundingBox.width(), boundingBox.height()) * 0.45f, withAlpha(getThemeColor(), active ? 220 : 95));
                break;
            }
        }
    }

    private void drawIcon(Canvas canvas, float cx, float cy, float width, float height, int iconId) {
        Paint paint = inputControlsView.getPaint();

        Bitmap icon = null;
        boolean isCustom = false;
        if (customIconPath != null) {
            if (customIconBitmap == null || customIconBitmap.isRecycled()) {
                try {
                    customIconBitmap = android.graphics.BitmapFactory.decodeFile(customIconPath);
                } catch (Exception ignored) {}
            }
            if (customIconBitmap != null) {
                icon = customIconBitmap;
                isCustom = true;
            }
        }
        if (icon == null) {
            icon = inputControlsView.getIcon((byte)iconId);
        }
        if (icon == null) return;

        paint.setColor(0xffffffff);
        int iconAlpha = (int)(230 * getEffectiveOpacity());
        paint.setAlpha(Math.max(0, Math.min(255, iconAlpha)));

        if (!isCustom) {
            if (customColorFilter != null) {
                paint.setColorFilter(customColorFilter);
            } else {
                int themeColor = getThemeColor();
                if (themeColorFilter == null || themeColorFilterColor != themeColor) {
                    themeColorFilter = new PorterDuffColorFilter(themeColor, PorterDuff.Mode.SRC_IN);
                    themeColorFilterColor = themeColor;
                }
                paint.setColorFilter(themeColorFilter);
            }
        }

        int margin = (int)(inputControlsView.getSnappingSize() * (shape == Shape.CIRCLE || shape == Shape.SQUARE ? 1.65f : 0.85f) * scale);
        int halfSize = (int)((Math.min(width, height) - margin) * 0.5f);

        Rect srcRect = new Rect(0, 0, icon.getWidth(), icon.getHeight());
        Rect dstRect = new Rect((int)(cx - halfSize), (int)(cy - halfSize), (int)(cx + halfSize), (int)(cy + halfSize));
        canvas.drawBitmap(icon, srcRect, dstRect, paint);
        paint.setColorFilter(null);
        paint.setAlpha(255);
    }

    public JSONObject toJSONObject() {
        try {
            JSONObject elementJSONObject = new JSONObject();
            elementJSONObject.put("type", type.name());
            elementJSONObject.put("shape", shape.name());

            JSONArray bindingsJSONArray = new JSONArray();
            for (Binding binding : bindings) bindingsJSONArray.put(binding.name());

            elementJSONObject.put("bindings", bindingsJSONArray);
            elementJSONObject.put("scale", Float.valueOf(scale));
            if ((type == Type.STICK || type == Type.DYNAMIC_STICK) && deadZone != STICK_DEAD_ZONE)
                elementJSONObject.put("deadZone", deadZone);
            if (type == Type.DYNAMIC_STICK) {
                elementJSONObject.put("areaWidthRatio", areaWidthRatio);
                elementJSONObject.put("areaHeightRatio", areaHeightRatio);
                elementJSONObject.put("stickRadiusRatio", stickRadiusRatio);
            }
            elementJSONObject.put("x", (float)x / inputControlsView.getMaxWidth());
            elementJSONObject.put("y", (float)y / inputControlsView.getMaxHeight());
            elementJSONObject.put("toggleSwitch", toggleSwitch);
            elementJSONObject.put("text", text);
            elementJSONObject.put("iconId", iconId);
            if (opacity != 1.0f) elementJSONObject.put("opacity", opacity);
            if (customColor != 0) elementJSONObject.put("customColor", customColor);
            if (mouseMoveMode) elementJSONObject.put("mouseMoveMode", true);
            if (customIconPath != null) elementJSONObject.put("customIconPath", customIconPath);

            if (type == Type.RANGE_BUTTON && range != null) {
                elementJSONObject.put("range", range.name());
                if (orientation != 0) elementJSONObject.put("orientation", orientation);
            }
            return elementJSONObject;
        }
        catch (JSONException e) {
            return null;
        }
    }

    public boolean containsPoint(float x, float y) {
        return getBoundingBox().contains((int)(x + 0.5f), (int)(y + 0.5f));
    }

    /**
     * DroidDeck-style hit slack helper: returns center distance if (x, y) is within
     * boundingBox expanded by slackFraction * min(w, h) / 2, or -1f otherwise.
     */
    public float distanceIfWithinSlack(float x, float y, float slackFraction) {
        if (currentPointerId != -1) return -1f;
        Rect b = getBoundingBox();
        float cx = b.centerX();
        float cy = b.centerY();
        float slack = Math.min(b.width(), b.height()) * 0.5f * slackFraction;
        if (type == Type.BUTTON && shape == Shape.CIRCLE) {
            float reach = Math.min(b.width(), b.height()) * 0.5f + slack;
            float d = (float) Math.hypot(x - cx, y - cy);
            return d <= reach ? d : -1f;
        }
        if (x >= b.left - slack && x <= b.right + slack && y >= b.top - slack && y <= b.bottom + slack) {
            return (float) Math.hypot(x - cx, y - cy);
        }
        return -1f;
    }

    /**
     * DroidDeck-style adaptive floating stick capture: allows thumb placement anywhere near the
     * stick's natural resting zone (up to 2.15x radius on the same screen half) and anchors
     * (0, 0) neutral right where the thumb touches!
     */
    public float floatingStickCaptureDistance(float x, float y) {
        if (type != Type.STICK || currentPointerId != -1) return -1f;
        Rect b = getBoundingBox();
        float cx = b.centerX();
        float cy = b.centerY();
        int screenW = inputControlsView.getMaxWidth();
        if (screenW > 0) {
            boolean stickLeftHalf = cx < screenW * 0.5f;
            if (stickLeftHalf && x > screenW * 0.55f) return -1f;
            if (!stickLeftHalf && x < screenW * 0.45f) return -1f;
        }
        float radius = Math.max(b.width(), b.height()) * 0.5f;
        float limit = radius * DROIDDECK_FLOATING_CAPTURE_MULT;
        float dist = (float) Math.hypot(x - cx, y - cy);
        return dist <= limit ? dist : -1f;
    }

    private Binding stickClickBinding() {
        Binding fb = getBindingAt(0);
        if (fb == Binding.GAMEPAD_LEFT_THUMB_UP || fb == Binding.GAMEPAD_LEFT_THUMB_DOWN
                || fb == Binding.GAMEPAD_LEFT_THUMB_LEFT || fb == Binding.GAMEPAD_LEFT_THUMB_RIGHT) {
            return Binding.GAMEPAD_BUTTON_L3;
        }
        if (fb == Binding.GAMEPAD_RIGHT_THUMB_UP || fb == Binding.GAMEPAD_RIGHT_THUMB_DOWN
                || fb == Binding.GAMEPAD_RIGHT_THUMB_LEFT || fb == Binding.GAMEPAD_RIGHT_THUMB_RIGHT) {
            return Binding.GAMEPAD_BUTTON_R3;
        }
        return Binding.NONE;
    }

    private boolean isKeepButtonPressedAfterMinTime() {
        Binding binding = getBindingAt(0);
        return !toggleSwitch && (binding == Binding.GAMEPAD_BUTTON_L3 || binding == Binding.GAMEPAD_BUTTON_R3);
    }

    private void setButtonBindingsActive(boolean active) {
        for (int i = 0; i < bindings.length; i++) {
            if (bindings[i] != Binding.NONE) inputControlsView.handleInputEvent(bindings[i], active);
        }
    }

    public boolean handleTouchDown(int pointerId, float x, float y) {
        if (currentPointerId == -1 && containsPoint(x, y)) {
            return handleTouchDownForced(pointerId, x, y);
        }
        return false;
    }

    public boolean handleTouchDownForced(int pointerId, float x, float y) {
        if (currentPointerId != -1) return false;
        currentPointerId = pointerId;
        invalidateSelf();
        if (type == Type.BUTTON) {
            if (mouseMoveMode) {
                setButtonBindingsActive(true);
                inputControlsView.getTouchpadView().mouseMove(x, y, MotionEvent.ACTION_DOWN);
                invalidateSelf();
                return true;
            }
            if (isKeepButtonPressedAfterMinTime()) touchTime = System.currentTimeMillis();
            if (!toggleSwitch || !selected) {
                setButtonBindingsActive(true);
            }
            invalidateSelf();
            return true;
        }
        else if (type == Type.RANGE_BUTTON) {
            scroller.handleTouchDown(x, y);
            invalidateSelf();
            return true;
        }
        else {
            if (type == Type.STICK) {
                long now = System.currentTimeMillis();
                stickAnchored = !inputControlsView.isEditMode();
                stickAnchorX = stickAnchored ? x : getBoundingBox().centerX();
                stickAnchorY = stickAnchored ? y : getBoundingBox().centerY();
                stickDownMs = now;
                stickDownX = x;
                stickDownY = y;
                stickMaxTravel = 0f;
                if (currentPosition == null) currentPosition = new PointF();
                currentPosition.set(stickAnchorX, stickAnchorY);
                // DroidDeck double-tap & hold = L3 / R3 stick click
                Binding clickBind = stickClickBinding();
                if (clickBind != Binding.NONE && lastStickUpMs > 0L && (now - lastStickUpMs) < DROIDDECK_STICK_CLICK_WINDOW_MS) {
                    stickClickHeld = true;
                    inputControlsView.handleInputEvent(clickBind, true);
                }
                invalidateSelf();
            }
            else if (type == Type.TRACKPAD || type == Type.DYNAMIC_STICK) {
                if (currentPosition == null) currentPosition = new PointF();
                currentPosition.set(x, y);
            }
            if (type == Type.DYNAMIC_STICK) {
                dynamicThumbX = x;
                dynamicThumbY = y;
                invalidateSelf();
            }
            return handleTouchMove(pointerId, x, y);
        }
    }

    private boolean usesNativeGamepadDPad() {
        return type == Type.D_PAD &&
               getBindingAt(0) == Binding.GAMEPAD_DPAD_UP &&
               getBindingAt(1) == Binding.GAMEPAD_DPAD_RIGHT &&
               getBindingAt(2) == Binding.GAMEPAD_DPAD_DOWN &&
               getBindingAt(3) == Binding.GAMEPAD_DPAD_LEFT;
    }

    public boolean handleTouchMove(int pointerId, float x, float y) {
        if (pointerId == currentPointerId && type == Type.BUTTON && mouseMoveMode) {
            inputControlsView.getTouchpadView().mouseMove(x, y, MotionEvent.ACTION_MOVE);
            return true;
        }
        else if (pointerId == currentPointerId && (type == Type.D_PAD || type == Type.STICK || type == Type.TRACKPAD || type == Type.DYNAMIC_STICK)) {
            float deltaX, deltaY;
            Rect boundingBox = getBoundingBox();
            float radius = boundingBox.width() * 0.5f;
            if (type == Type.TRACKPAD) {
                TouchpadView touchpadView = inputControlsView.getTouchpadView();
                if (currentPosition == null) currentPosition = new PointF();
                float[] deltaPoint = touchpadView.computeDeltaPoint(currentPosition.x, currentPosition.y, x, y);
                deltaX = deltaPoint[0];
                deltaY = deltaPoint[1];
                currentPosition.set(x, y);
            }
            else {
                float offsetX;
                float offsetY;
                if (type == Type.DYNAMIC_STICK) {
                    radius = getDynamicStickRadiusPixels();
                    offsetX = x - currentPosition.x;
                    offsetY = y - currentPosition.y;
                } else if (type == Type.STICK && stickAnchored) {
                    offsetX = x - stickAnchorX;
                    offsetY = y - stickAnchorY;
                    stickMaxTravel = Math.max(stickMaxTravel, (float) Math.hypot(x - stickDownX, y - stickDownY));
                } else {
                    float localX = x - boundingBox.left;
                    float localY = y - boundingBox.top;
                    offsetX = localX - radius;
                    offsetY = localY - radius;
                }

                float distanceSquared = offsetX * offsetX + offsetY * offsetY;
                if (distanceSquared > radius * radius) {
                    float scaleFactor = radius / (float)Math.sqrt(distanceSquared);
                    offsetX *= scaleFactor;
                    offsetY *= scaleFactor;
                }

                deltaX = Mathf.clamp(offsetX / radius, -1, 1);
                deltaY = Mathf.clamp(offsetY / radius, -1, 1);
            }

            if (type == Type.STICK || type == Type.DYNAMIC_STICK) {
                if (currentPosition == null) currentPosition = new PointF();
                float visualX;
                float visualY;
                if (type == Type.DYNAMIC_STICK) {
                    visualX = currentPosition.x + deltaX * radius;
                    visualY = currentPosition.y + deltaY * radius;
                } else if (stickAnchored) {
                    visualX = stickAnchorX + deltaX * radius;
                    visualY = stickAnchorY + deltaY * radius;
                } else {
                    visualX = boundingBox.left + deltaX * radius + radius;
                    visualY = boundingBox.top + deltaY * radius + radius;
                }
                boolean redraw;
                if (type == Type.DYNAMIC_STICK) {
                    redraw = Math.abs(dynamicThumbX - visualX) >= 0.5f ||
                             Math.abs(dynamicThumbY - visualY) >= 0.5f;
                    if (redraw) {
                        invalidateDynamicThumb(dynamicThumbX, dynamicThumbY, visualX, visualY);
                        dynamicThumbX = visualX;
                        dynamicThumbY = visualY;
                    }
                } else {
                    redraw = Math.abs(currentPosition.x - visualX) >= 0.5f ||
                             Math.abs(currentPosition.y - visualY) >= 0.5f;
                    if (redraw) currentPosition.set(visualX, visualY);
                }

                Binding firstBinding = getBindingAt(0);
                if (firstBinding.isGamepad()) {
                    // DroidDeck smooth 360-degree radial response (zero axial snapping!)
                    float magnitude = (float) Math.sqrt(deltaX * deltaX + deltaY * deltaY);
                    float finalX = 0f;
                    float finalY = 0f;
                    float effDeadZone = Math.min(deadZone, 0.12f);

                    if (magnitude > effDeadZone) {
                        float normalizedX = deltaX / magnitude;
                        float normalizedY = deltaY / magnitude;
                        float scaledMagnitude = (magnitude - effDeadZone) / Math.max(0.01f, 1.0f - effDeadZone);
                        scaledMagnitude = Math.min(1.0f, Math.max(0f, scaledMagnitude));
                        finalX = normalizedX * scaledMagnitude;
                        finalY = normalizedY * scaledMagnitude;
                    }

                    inputControlsView.handleStickInput(firstBinding, finalX, finalY);
                    for (byte i = 0; i < 4; i++) {
                        this.states[i] = true;
                    }
                } else {
                    float adjDeltaX = (Math.abs(deltaX) < Math.abs(deltaY) * STICK_CROSS_ZONE) ? 0 : deltaX;
                    float adjDeltaY = (Math.abs(deltaY) < Math.abs(deltaX) * STICK_CROSS_ZONE) ? 0 : deltaY;
                    final boolean up = adjDeltaY <= -deadZone;
                    final boolean right = adjDeltaX >= deadZone;
                    final boolean down = adjDeltaY >= deadZone;
                    final boolean left = adjDeltaX <= -deadZone;
                    for (byte i = 0; i < 4; i++) {
                        float value = i == 1 || i == 3 ? adjDeltaX : adjDeltaY;
                        Binding binding = getBindingAt(i);
                        boolean direction = i == 0 ? up : i == 1 ? right : i == 2 ? down : left;
                        boolean opposite = i == 0 ? down : i == 1 ? left : i == 2 ? up : right;
                        boolean state = binding.isMouseMove() ? (direction || opposite) : direction;
                        if (binding.isMouseMove() || states[i] != state) {
                            inputControlsView.handleInputEvent(binding, state, value);
                        }
                        this.states[i] = state;
                    }
                }
                if (redraw && type == Type.STICK) invalidateSelf();
                return true;
            }
            else if (type == Type.TRACKPAD) {
                Binding firstBinding = getBindingAt(0);
                if (firstBinding.isGamepad()) {
                    if (interpolator == null) interpolator = new CubicBezierInterpolator();
                    interpolator.set(0.075f, 0.95f, 0.45f, 0.95f);

                    float valueX = deltaX;
                    float valueY = deltaY;
                    if (Math.abs(valueX) > TRACKPAD_ACCELERATION_THRESHOLD) valueX *= STICK_SENSITIVITY;
                    if (Math.abs(valueY) > TRACKPAD_ACCELERATION_THRESHOLD) valueY *= STICK_SENSITIVITY;

                    float interpX = interpolator.getInterpolation(Math.min(1.0f, Math.abs(valueX / TRACKPAD_MAX_SPEED)));
                    float interpY = interpolator.getInterpolation(Math.min(1.0f, Math.abs(valueY / TRACKPAD_MAX_SPEED)));

                    float finalX = Mathf.clamp(interpX * Mathf.sign(valueX), -1, 1);
                    float finalY = Mathf.clamp(interpY * Mathf.sign(valueY), -1, 1);

                    inputControlsView.handleStickInput(firstBinding, finalX, finalY);
                    for (byte i = 0; i < 4; i++) {
                        this.states[i] = true;
                    }
                } else {
                    final boolean[] states = {deltaY <= -TRACKPAD_MIN_SPEED, deltaX >= TRACKPAD_MIN_SPEED, deltaY >= TRACKPAD_MIN_SPEED, deltaX <= -TRACKPAD_MIN_SPEED};
                    int cursorDx = 0;
                    int cursorDy = 0;

                    for (byte i = 0; i < 4; i++) {
                        float value = (i == 1 || i == 3 ? deltaX : deltaY);
                        Binding binding = getBindingAt(i);
                        if (Math.abs(value) > TouchpadView.CURSOR_ACCELERATION_THRESHOLD) value *= TouchpadView.CURSOR_ACCELERATION;
                        if (binding == Binding.MOUSE_MOVE_LEFT || binding == Binding.MOUSE_MOVE_RIGHT) {
                            cursorDx = Mathf.roundPoint(value);
                        }
                        else if (binding == Binding.MOUSE_MOVE_UP || binding == Binding.MOUSE_MOVE_DOWN) {
                            cursorDy = Mathf.roundPoint(value);
                        }
                        else {
                            inputControlsView.handleInputEvent(binding, states[i], value);
                            this.states[i] = states[i];
                        }
                    }

                    if (cursorDx != 0 || cursorDy != 0)  {
                        XServer xServer = inputControlsView.getXServer();
                        if (xServer.isRelativeMouseMovement())
                            xServer.getWinHandler().mouseEvent(MouseEventFlags.MOVE, cursorDx, cursorDy, 0);
                        else
                            inputControlsView.getXServer().injectPointerMoveDelta(cursorDx, cursorDy);
                    }
                }
            }
            else {
                // DroidDeck 8-way radial sector D-Pad detection
                boolean dpadStateChanged = false;
                float mag = (float) Math.hypot(deltaX, deltaY);
                boolean up = false, right = false, down = false, left = false;
                if (mag >= 0.16f) {
                    int sector = (int) (((Math.toDegrees(Math.atan2(deltaY, deltaX)) + 360.0 + 22.5) % 360.0) / 45.0);
                    switch (sector) {
                        case 0: right = true; break;
                        case 1: right = true; down = true; break;
                        case 2: down = true; break;
                        case 3: down = true; left = true; break;
                        case 4: left = true; break;
                        case 5: left = true; up = true; break;
                        case 6: up = true; break;
                        default: up = true; right = true; break;
                    }
                }
                if (usesNativeGamepadDPad()) {
                    if (states[0] == up && states[1] == right &&
                        states[2] == down && states[3] == left) return true;
                    inputControlsView.handleDPadInput(up, right, down, left);
                    this.states[0] = up;
                    this.states[1] = right;
                    this.states[2] = down;
                    this.states[3] = left;
                    dpadStateChanged = true;
                }
                else {
                    for (byte i = 0; i < 4; i++) {
                        float value = i == 1 || i == 3 ? deltaX : deltaY;
                        Binding binding = getBindingAt(i);
                        boolean state;
                        switch (i) {
                            case 0: state = up; break;
                            case 1: state = right; break;
                            case 2: state = down; break;
                            default: state = left; break;
                        }
                        if (binding.isMouseMove()) {
                            boolean opposite;
                            switch ((i + 2) % 4) {
                                case 0: opposite = up; break;
                                case 1: opposite = right; break;
                                case 2: opposite = down; break;
                                default: opposite = left; break;
                            }
                            state = state || opposite;
                        }
                        inputControlsView.handleInputEvent(binding, state, value);
                        dpadStateChanged |= this.states[i] != state;
                        this.states[i] = state;
                    }
                }
                if (dpadStateChanged) invalidateSelf();
                return true;
            }

            return true;
        }
        else if (pointerId == currentPointerId && type == Type.RANGE_BUTTON) {
            scroller.handleTouchMove(x, y);
            invalidateSelf();
            return true;
        }
        else return false;
    }

    public boolean handleTouchUp(int pointerId) {
        if (pointerId == currentPointerId) {
            if (type == Type.BUTTON) {
                if (mouseMoveMode) {
                    inputControlsView.getTouchpadView().mouseMove(0, 0, MotionEvent.ACTION_UP);
                    setButtonBindingsActive(false);
                    invalidateSelf();
                }
                else if (isKeepButtonPressedAfterMinTime() && touchTime != null) {
                    selected = (System.currentTimeMillis() - (long)touchTime) > BUTTON_MIN_TIME_TO_KEEP_PRESSED;
                    if (!selected) {
                        setButtonBindingsActive(false);
                    }
                    touchTime = null;
                    invalidateSelf();
                }
                else if (!toggleSwitch || selected) {
                    setButtonBindingsActive(false);
                }

                if (!mouseMoveMode && toggleSwitch) {
                    selected = !selected;
                    invalidateSelf();
                }
            }
            else if (type == Type.RANGE_BUTTON || type == Type.D_PAD || type == Type.STICK || type == Type.TRACKPAD || type == Type.DYNAMIC_STICK) {
                if (type == Type.STICK) {
                    long now = System.currentTimeMillis();
                    float slop = Math.max(12f, inputControlsView.getSnappingSize() * 1.2f);
                    if (!stickClickHeld && (now - stickDownMs) <= DROIDDECK_STICK_TAP_MS && stickMaxTravel <= slop) {
                        lastStickUpMs = now;
                    } else {
                        lastStickUpMs = 0L;
                    }
                    if (stickClickHeld) {
                        Binding clickBind = stickClickBinding();
                        if (clickBind != Binding.NONE) {
                            inputControlsView.handleInputEvent(clickBind, false);
                        }
                        stickClickHeld = false;
                    }
                    stickAnchored = false;
                }
                if ((type == Type.STICK || type == Type.DYNAMIC_STICK || type == Type.TRACKPAD) && getBindingAt(0).isGamepad()) {
                    inputControlsView.handleStickInput(getBindingAt(0), 0f, 0f);
                    for (byte i = 0; i < states.length; i++) states[i] = false;
                }
                else if (usesNativeGamepadDPad()) {
                    inputControlsView.handleDPadInput(false, false, false, false);
                    for (byte i = 0; i < states.length; i++) states[i] = false;
                }
                else {
                    for (byte i = 0; i < states.length; i++) {
                        if (states[i]) inputControlsView.handleInputEvent(getBindingAt(i), false);
                        states[i] = false;
                    }
                }

                if (type == Type.RANGE_BUTTON) {
                    scroller.handleTouchUp();
                }
                else if (type == Type.STICK || type == Type.DYNAMIC_STICK) {
                    invalidateSelf();
                }

                if (currentPosition != null) currentPosition = null;
                if (type == Type.DYNAMIC_STICK) {
                    dynamicThumbX = 0;
                    dynamicThumbY = 0;
                }
            }
            currentPointerId = -1;
            invalidateSelf();
            return true;
        }
        return false;
    }

    public PointF getCurrentPosition() {
        if (currentPosition == null) {
            currentPosition = new PointF(x, y); 
        }
        return currentPosition;
    }

    
    public void setCurrentPosition(float x, float y) {
        if (currentPosition == null) {
            currentPosition = new PointF();
        }
        currentPosition.set(x, y);
        
        invalidateSelf();
    }
}
