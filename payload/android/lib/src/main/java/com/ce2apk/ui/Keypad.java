package com.ce2apk.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * Embedded self-drawn keypad (pure Canvas keys + code layout).
 * Supports 0-9, A-F, Backspace, Confirm, 0x hex toggle, dot/minus/clear.
 * Never uses EditText or Android system InputMethodManager.
 */
public class Keypad extends LinearLayout {

    public interface Listener {
        void onCharInput(char ch);
        void onBackspace();
        void onClear();
        void onConfirm();
        void onHexModeChanged(boolean hexEnabled);
    }

    private final List<KeyCellView> hexKeys = new ArrayList<>();
    private final List<KeyCellView> allKeys = new ArrayList<>();
    private final List<LinearLayout> keyRows = new ArrayList<>();
    private final LinearLayout topBar;
    private KeyCellView dotKey;
    private KeyCellView minusKey;
    private KeyCellView wildcardKey;

    private final TextView hexToggleButton;
    private final TextView modeBadge;
    private final TextView clearButton;

    private boolean hexMode = false;
    private boolean bytesMode = false;
    private boolean hexToggleEnabled = true;
    private boolean decimalPointEnabled = true;
    private boolean compactMode = false;
    private boolean landscapeCompactChrome = false;
    private int overrideKeyHeightPx = 0;
    private Listener listener;

    public Keypad(Context context) {
        super(context);
        setOrientation(VERTICAL);
        setFocusable(false);
        setBackground(UiStyle.roundedRect(context, 0xFF151A25, UiStyle.BORDER_SUBTLE, 1f, 8f));
        int pad = UiStyle.dpInt(context, 6f);
        setPadding(pad, pad, pad, pad);

        // Top mode bar: [0x toggle]  [DEC / HEX]  [清空]
        topBar = new LinearLayout(context);
        topBar.setOrientation(HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams topLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        topLp.bottomMargin = UiStyle.dpInt(context, 5f);
        addView(topBar, topLp);

        hexToggleButton = UiStyle.makeButton(
                context,
                "0x 关",
                UiStyle.BG_SURFACE,
                UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE,
                UiStyle.TEXT_SECONDARY,
                12f,
                6f
        );
        hexToggleButton.setMinHeight(UiStyle.dpInt(context, 40f));
        hexToggleButton.setOnClickListener(v -> {
            if (bytesMode || !hexToggleEnabled) {
                return;
            }
            setHexMode(!hexMode, true);
        });
        topBar.addView(hexToggleButton, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        modeBadge = new TextView(context);
        modeBadge.setText("十进制输入 (DEC)");
        modeBadge.setTextColor(UiStyle.TEXT_MUTED);
        modeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        modeBadge.setGravity(Gravity.CENTER);
        modeBadge.setSingleLine(true);
        LayoutParams badgeLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        badgeLp.leftMargin = UiStyle.dpInt(context, 6f);
        badgeLp.rightMargin = UiStyle.dpInt(context, 6f);
        topBar.addView(modeBadge, badgeLp);

        clearButton = UiStyle.makeButton(
                context,
                "清空",
                UiStyle.BG_SURFACE,
                UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE,
                UiStyle.TEXT_SECONDARY,
                12f,
                6f
        );
        clearButton.setMinHeight(UiStyle.dpInt(context, 40f));
        clearButton.setOnClickListener(v -> {
            if (listener != null) {
                listener.onClear();
            }
        });
        topBar.addView(clearButton, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        // 5-row self-drawn key grid:
        // Row 1: 7 8 9 A
        // Row 2: 4 5 6 B
        // Row 3: 1 2 3 C
        // Row 4: 0 D E F
        // Row 5: . - ? 退格 确定
        addKeyRow(context, new KeySpec[]{
                KeySpec.digit('7'), KeySpec.digit('8'), KeySpec.digit('9'), KeySpec.hex('A')
        });
        addKeyRow(context, new KeySpec[]{
                KeySpec.digit('4'), KeySpec.digit('5'), KeySpec.digit('6'), KeySpec.hex('B')
        });
        addKeyRow(context, new KeySpec[]{
                KeySpec.digit('1'), KeySpec.digit('2'), KeySpec.digit('3'), KeySpec.hex('C')
        });
        addKeyRow(context, new KeySpec[]{
                KeySpec.digit('0'), KeySpec.hex('D'), KeySpec.hex('E'), KeySpec.hex('F')
        });
        addKeyRow(context, new KeySpec[]{
                KeySpec.decOnly('.', 0.75f),
                KeySpec.decOnly('-', 0.75f),
                KeySpec.wildcard('?', 0.85f),
                KeySpec.backspace(),
                KeySpec.confirm()
        });

        applyHexState();
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    public boolean isHexMode() {
        return hexMode || bytesMode;
    }

    public boolean isBytesMode() {
        return bytesMode;
    }

    /**
     * Enables/disables Bytes wildcard hex input mode (0-9, A-F, '?'; '.' and '-' disabled).
     */
    public void setBytesMode(boolean enabled) {
        if (this.bytesMode == enabled) {
            return;
        }
        this.bytesMode = enabled;
        if (enabled) {
            this.hexMode = true;
        }
        applyHexState();
    }

    public void setHexMode(boolean enabled) {
        setHexMode(enabled, false);
    }

    public boolean isHexToggleEnabled() {
        return hexToggleEnabled;
    }

    /**
     * Enables/disables the 0x hex toggle (disabled and forced to decimal for f32/f64).
     */
    public void setHexToggleEnabled(boolean enabled) {
        this.hexToggleEnabled = enabled;
        if (!enabled && this.hexMode) {
            this.hexMode = false;
        }
        applyHexState();
    }

    /**
     * Enables/disables the decimal point key (enabled for f32/f64, disabled for integers).
     */
    public void setDecimalPointEnabled(boolean enabled) {
        this.decimalPointEnabled = enabled;
        applyHexState();
    }

    private void setHexMode(boolean enabled, boolean notify) {
        boolean target = hexToggleEnabled && enabled;
        if (this.hexMode == target && !notify) {
            return;
        }
        this.hexMode = target;
        applyHexState();
        if (notify && listener != null) {
            listener.onHexModeChanged(target);
        }
    }

    public void setCompactMode(boolean compact) {
        configureLayout(compact, 0);
    }

    /**
     * Constrains keypad height to fit within maxHeightPx on small screens (< 5")
     * without clipping or crushing the search results list above it.
     */
    public void setMaxAvailableHeightPx(int maxHeightPx) {
        configureLayout(this.compactMode, maxHeightPx);
    }

    /**
     * Landscape layout configuration: compresses outer padding, top mode bar (28dp), and row gaps (2.5dp)
     * so all 5 key rows remain >= 44dp (up to 48dp) on 1080p landscape phones without clipping.
     */
    public void configureLandscapeLayout(int maxHeightPx) {
        Context ctx = getContext();
        int padH = UiStyle.dpInt(ctx, 4f);
        int padV = UiStyle.dpInt(ctx, 3f);
        int topBarH = UiStyle.dpInt(ctx, 28f);
        int rowGap = UiStyle.dpInt(ctx, 2.5f);
        int minPreferredKeyH = UiStyle.dpInt(ctx, 44f);
        int maxPreferredKeyH = UiStyle.dpInt(ctx, 48f);

        int newOverride;
        if (maxHeightPx <= 0) {
            newOverride = minPreferredKeyH;
        } else {
            int chromeH = padV * 2 + topBarH + rowGap + 5 * rowGap;
            int availForRows = maxHeightPx - chromeH;
            int perRow = availForRows / 5;
            if (perRow >= minPreferredKeyH) {
                newOverride = Math.min(maxPreferredKeyH, perRow);
            } else {
                // Only drop below 44dp on ultra-short (<340dp) viewports so keys never clip off-screen
                newOverride = Math.max(UiStyle.dpInt(ctx, 32f), perRow);
            }
        }

        boolean changed = !this.landscapeCompactChrome
                || this.compactMode
                || this.overrideKeyHeightPx != newOverride;
        this.landscapeCompactChrome = true;
        this.compactMode = false;
        this.overrideKeyHeightPx = newOverride;

        applyChromeDensity(ctx, padH, padV, topBarH, rowGap, true);
        if (changed) {
            applyKeyHeights();
        }
    }

    /**
     * Single-pass responsive layout update combining compact mode and max height constraint
     * to avoid double requestLayout() passes.
     */
    public void configureLayout(boolean compact, int maxHeightPx) {
        Context ctx = getContext();
        int newOverride;
        int desiredTopBarH;
        if (maxHeightPx <= 0) {
            newOverride = 0;
            desiredTopBarH = UiStyle.dpInt(ctx, compact ? 36f : 40f);
        } else {
            int padV = UiStyle.dpInt(ctx, 12f);
            int estTopBarH = UiStyle.dpInt(ctx, compact ? 38f : 42f);
            int rowGaps = UiStyle.dpInt(ctx, 5f) + 5 * UiStyle.dpInt(ctx, 4f);
            int availForRows = maxHeightPx - padV - estTopBarH - rowGaps;
            int defaultKeyH = UiStyle.dpInt(ctx, compact ? 38f : 44f);
            int minKeyH = UiStyle.dpInt(ctx, 26f);
            newOverride = Math.max(minKeyH, Math.min(defaultKeyH, availForRows / 5));
            desiredTopBarH = newOverride < UiStyle.dpInt(ctx, 34f)
                    ? UiStyle.dpInt(ctx, 30f)
                    : UiStyle.dpInt(ctx, compact ? 36f : 40f);
        }

        boolean changed = this.landscapeCompactChrome
                || (this.compactMode != compact)
                || (this.overrideKeyHeightPx != newOverride);
        this.landscapeCompactChrome = false;
        this.compactMode = compact;
        this.overrideKeyHeightPx = newOverride;

        int pad = UiStyle.dpInt(ctx, 6f);
        int rowGap = UiStyle.dpInt(ctx, 4f);
        applyChromeDensity(ctx, pad, pad, desiredTopBarH, rowGap, false);
        if (changed) {
            applyKeyHeights();
        }
    }

    private void applyChromeDensity(Context ctx, int padH, int padV, int desiredTopBarH, int rowGap, boolean landTight) {
        if (getPaddingLeft() != padH || getPaddingTop() != padV) {
            setPadding(padH, padV, padH, padV);
        }
        int topMarginBottom = landTight ? rowGap : UiStyle.dpInt(ctx, 5f);
        LayoutParams topLp = (LayoutParams) topBar.getLayoutParams();
        if (topLp != null && topLp.bottomMargin != topMarginBottom) {
            topLp.bottomMargin = topMarginBottom;
            topBar.setLayoutParams(topLp);
        }
        for (LinearLayout row : keyRows) {
            LayoutParams rLp = (LayoutParams) row.getLayoutParams();
            if (rLp != null && rLp.topMargin != rowGap) {
                rLp.topMargin = rowGap;
                row.setLayoutParams(rLp);
            }
        }
        int topBtnPadH = UiStyle.dpInt(ctx, landTight ? 8f : 10f);
        int topBtnPadV = (desiredTopBarH <= UiStyle.dpInt(ctx, 32f))
                ? UiStyle.dpInt(ctx, 2f)
                : UiStyle.dpInt(ctx, 6f);
        float topSp = landTight ? 11f : 12f;
        if (hexToggleButton.getMinHeight() != desiredTopBarH || hexToggleButton.getPaddingTop() != topBtnPadV) {
            hexToggleButton.setMinHeight(desiredTopBarH);
            hexToggleButton.setPadding(topBtnPadH, topBtnPadV, topBtnPadH, topBtnPadV);
            hexToggleButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, topSp);
            clearButton.setMinHeight(desiredTopBarH);
            clearButton.setPadding(topBtnPadH, topBtnPadV, topBtnPadH, topBtnPadV);
            clearButton.setTextSize(TypedValue.COMPLEX_UNIT_SP, topSp);
            modeBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, landTight ? 10f : 11f);
        }
    }

    private void applyKeyHeights() {
        int targetH = overrideKeyHeightPx > 0
                ? overrideKeyHeightPx
                : UiStyle.dpInt(getContext(), compactMode ? 38f : 44f);
        for (KeyCellView cell : allKeys) {
            cell.setPreferredHeightPx(targetH);
        }
        requestLayout();
    }

    private void applyHexState() {
        Context ctx = getContext();
        if (bytesMode) {
            hexToggleButton.setEnabled(false);
            hexToggleButton.setAlpha(1f);
            hexToggleButton.setText("HEX+?");
            hexToggleButton.setTextColor(UiStyle.HEX_AMBER);
            hexToggleButton.setBackground(UiStyle.roundedRect(
                    ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 1f, 6f));
            modeBadge.setText("字节模式 (HEX + 通配 ?)");
            modeBadge.setTextColor(UiStyle.HEX_AMBER);
        } else if (!hexToggleEnabled) {
            hexToggleButton.setEnabled(false);
            hexToggleButton.setAlpha(0.55f);
            hexToggleButton.setText("0x 禁用");
            hexToggleButton.setTextColor(UiStyle.TEXT_DISABLED);
            hexToggleButton.setBackground(UiStyle.roundedRect(
                    ctx, UiStyle.BG_KEY_DISABLED, UiStyle.BORDER_DISABLED, 1f, 6f));
            modeBadge.setText("浮点固定十进制 (DEC)");
            modeBadge.setTextColor(UiStyle.TEXT_MUTED);
        } else if (hexMode) {
            hexToggleButton.setEnabled(true);
            hexToggleButton.setAlpha(1f);
            hexToggleButton.setText("0x 开");
            hexToggleButton.setTextColor(UiStyle.HEX_AMBER);
            hexToggleButton.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1f, 6f));
            modeBadge.setText("十六进制输入 (0x HEX)");
            modeBadge.setTextColor(UiStyle.HEX_AMBER);
        } else {
            hexToggleButton.setEnabled(true);
            hexToggleButton.setAlpha(1f);
            hexToggleButton.setText("0x 关");
            hexToggleButton.setTextColor(UiStyle.TEXT_SECONDARY);
            hexToggleButton.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 6f));
            modeBadge.setText("十进制输入 (DEC)");
            modeBadge.setTextColor(UiStyle.TEXT_MUTED);
        }
        boolean allowHex = bytesMode || (hexMode && hexToggleEnabled);
        for (KeyCellView key : hexKeys) {
            key.setKeyEnabled(allowHex);
        }
        if (wildcardKey != null) {
            wildcardKey.setKeyEnabled(bytesMode);
        }
        if (dotKey != null) {
            dotKey.setKeyEnabled(!bytesMode && !hexMode && decimalPointEnabled);
        }
        if (minusKey != null) {
            minusKey.setKeyEnabled(!bytesMode && !hexMode);
        }
    }

    private void addKeyRow(Context ctx, KeySpec[] specs) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(HORIZONTAL);
        LayoutParams rowLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = UiStyle.dpInt(ctx, 4f);
        addView(row, rowLp);
        keyRows.add(row);

        int gap = UiStyle.dpInt(ctx, 4f);
        for (int i = 0; i < specs.length; i++) {
            KeySpec spec = specs[i];
            KeyCellView cell = new KeyCellView(ctx, spec);
            cell.setPreferredHeightPx(UiStyle.dpInt(ctx, compactMode ? 38f : 44f));
            cell.setOnKeyAction(() -> handleKey(spec), () -> {
                if (spec.kind == KeyKind.BACKSPACE && listener != null) {
                    listener.onClear();
                }
            });

            LayoutParams cellLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, spec.weight);
            if (i > 0) {
                cellLp.leftMargin = gap;
            }
            row.addView(cell, cellLp);
            allKeys.add(cell);
            if (spec.kind == KeyKind.HEX) {
                hexKeys.add(cell);
            } else if (spec.kind == KeyKind.WILDCARD) {
                wildcardKey = cell;
            } else if (spec.kind == KeyKind.DEC_ONLY) {
                if (spec.ch == '.') {
                    dotKey = cell;
                } else if (spec.ch == '-') {
                    minusKey = cell;
                }
            }
        }
    }

    private void handleKey(KeySpec spec) {
        if (listener == null) {
            return;
        }
        switch (spec.kind) {
            case DIGIT:
                listener.onCharInput(spec.ch);
                break;
            case HEX:
                if (bytesMode || (hexMode && hexToggleEnabled)) {
                    listener.onCharInput(spec.ch);
                }
                break;
            case WILDCARD:
                if (bytesMode) {
                    listener.onCharInput(spec.ch);
                }
                break;
            case DEC_ONLY:
                if (!bytesMode && !hexMode && (spec.ch != '.' || decimalPointEnabled)) {
                    listener.onCharInput(spec.ch);
                }
                break;
            case BACKSPACE:
                listener.onBackspace();
                break;
            case CONFIRM:
                listener.onConfirm();
                break;
        }
    }

    private enum KeyKind {
        DIGIT, HEX, WILDCARD, DEC_ONLY, BACKSPACE, CONFIRM
    }

    private static final class KeySpec {
        final String label;
        final char ch;
        final KeyKind kind;
        final float weight;

        private KeySpec(String label, char ch, KeyKind kind, float weight) {
            this.label = label;
            this.ch = ch;
            this.kind = kind;
            this.weight = weight;
        }

        static KeySpec digit(char c) {
            return new KeySpec(String.valueOf(c), c, KeyKind.DIGIT, 1f);
        }

        static KeySpec hex(char c) {
            return new KeySpec(String.valueOf(c), c, KeyKind.HEX, 1f);
        }

        static KeySpec wildcard(char c, float weight) {
            return new KeySpec(String.valueOf(c), c, KeyKind.WILDCARD, weight);
        }

        static KeySpec decOnly(char c, float weight) {
            return new KeySpec(String.valueOf(c), c, KeyKind.DEC_ONLY, weight);
        }

        static KeySpec backspace() {
            return new KeySpec("退格", '\b', KeyKind.BACKSPACE, 1f);
        }

        static KeySpec confirm() {
            return new KeySpec("确定", '\n', KeyKind.CONFIRM, 1.25f);
        }
    }

    /**
     * Self-drawn individual key cap view (zero XML, zero IME).
     */
    private static final class KeyCellView extends View {
        private final KeySpec spec;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final float cornerRadius;

        private boolean keyEnabled = true;
        private boolean pressed = false;
        private boolean longTriggered = false;
        private int preferredHeightPx;

        private Runnable onClickAction;
        private Runnable onLongClickAction;
        private final Runnable longPressChecker = () -> {
            if (pressed && keyEnabled && isAttachedToWindow() && isShown() && onLongClickAction != null) {
                longTriggered = true;
                onLongClickAction.run();
            }
        };

        private void cancelPendingLongPress() {
            removeCallbacks(longPressChecker);
            if (pressed || longTriggered) {
                pressed = false;
                longTriggered = false;
                invalidate();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            cancelPendingLongPress();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onVisibilityChanged(View changedView, int visibility) {
            super.onVisibilityChanged(changedView, visibility);
            if (visibility != VISIBLE) {
                cancelPendingLongPress();
            }
        }

        @Override
        protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            if (visibility != VISIBLE) {
                cancelPendingLongPress();
            }
        }

        KeyCellView(Context ctx, KeySpec spec) {
            super(ctx);
            this.spec = spec;
            this.cornerRadius = UiStyle.dp(ctx, 6f);
            this.preferredHeightPx = UiStyle.dpInt(ctx, 44f);

            setClickable(true);
            setFocusable(false);

            bgPaint.setStyle(Paint.Style.FILL);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(Math.max(1f, UiStyle.dp(ctx, 1f)));

            textPaint.setTextAlign(Paint.Align.CENTER);
            textPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
            textPaint.setTextSize(UiStyle.dp(ctx, spec.label.length() > 1 ? 13f : 16f));
        }

        void setPreferredHeightPx(int heightPx) {
            this.preferredHeightPx = heightPx;
        }

        void setKeyEnabled(boolean enabled) {
            this.keyEnabled = enabled;
            if (!enabled) {
                pressed = false;
            }
            invalidate();
        }

        void setOnKeyAction(Runnable onClick, Runnable onLongClick) {
            this.onClickAction = onClick;
            this.onLongClickAction = onLongClick;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int w = getDefaultSize(UiStyle.dpInt(getContext(), 44f), widthMeasureSpec);
            int h = resolveSize(preferredHeightPx, heightMeasureSpec);
            setMeasuredDimension(w, h);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float pad = UiStyle.dp(getContext(), 0.5f);
            rect.set(pad, pad, getWidth() - pad, getHeight() - pad);

            int fill;
            int stroke;
            int textColor;

            if (!keyEnabled) {
                fill = UiStyle.BG_KEY_DISABLED;
                stroke = 0xFF202736;
                textColor = 0xFF475569;
            } else if (spec.kind == KeyKind.CONFIRM) {
                fill = pressed ? UiStyle.SUCCESS_PRESSED : UiStyle.SUCCESS_BG;
                stroke = UiStyle.SUCCESS;
                textColor = UiStyle.TEXT_PRIMARY;
            } else if (spec.kind == KeyKind.BACKSPACE) {
                fill = pressed ? UiStyle.DANGER_PRESSED : UiStyle.DANGER_BG;
                stroke = UiStyle.DANGER;
                textColor = UiStyle.TEXT_PRIMARY;
            } else if (spec.kind == KeyKind.HEX) {
                fill = pressed ? UiStyle.HEX_AMBER_PRESSED : UiStyle.HEX_AMBER_BG;
                stroke = UiStyle.HEX_AMBER;
                textColor = UiStyle.HEX_AMBER;
            } else if (spec.kind == KeyKind.WILDCARD) {
                fill = pressed ? UiStyle.ACCENT_BG_PRESSED : UiStyle.ACCENT_BG;
                stroke = UiStyle.ACCENT;
                textColor = UiStyle.ACCENT;
            } else {
                fill = pressed ? UiStyle.BG_KEY_PRESSED : UiStyle.BG_KEY;
                stroke = pressed ? UiStyle.ACCENT : UiStyle.BORDER_SUBTLE;
                textColor = UiStyle.TEXT_PRIMARY;
            }

            bgPaint.setColor(fill);
            strokePaint.setColor(stroke);
            textPaint.setColor(textColor);

            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, bgPaint);
            canvas.drawRoundRect(rect, cornerRadius, cornerRadius, strokePaint);

            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float cy = getHeight() * 0.5f - (fm.ascent + fm.descent) * 0.5f;
            canvas.drawText(spec.label, getWidth() * 0.5f, cy, textPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (!keyEnabled) {
                return true;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    pressed = true;
                    longTriggered = false;
                    invalidate();
                    if (spec.kind == KeyKind.BACKSPACE) {
                        postDelayed(longPressChecker, 450L);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    removeCallbacks(longPressChecker);
                    boolean wasPressed = pressed;
                    pressed = false;
                    invalidate();
                    if (wasPressed && !longTriggered) {
                        performClick();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPressChecker);
                    pressed = false;
                    invalidate();
                    return true;
                default:
                    return super.onTouchEvent(event);
            }
        }

        @Override
        public boolean performClick() {
            super.performClick();
            if (keyEnabled && onClickAction != null) {
                onClickAction.run();
            }
            return true;
        }
    }
}
