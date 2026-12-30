package com.ce2apk.ui;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.animation.DecelerateInterpolator;

import java.util.Collections;
import java.util.List;

/**
 * Pure-code floating ball widget:
 * - Touch target >= 44dp (default 48dp).
 * - Draggable across the screen.
 * - Smoothly snaps to the nearest horizontal screen edge on release.
 * - Auto half-retracts into the edge and becomes semi-transparent after idle timeout.
 */
public class FloatingBall extends View {

    public static final int SIDE_LEFT = 0;
    public static final int SIDE_RIGHT = 1;

    private static final float MIN_SIZE_DP = 48f; // Strictly >= 44dp
    private static final float IDLE_ALPHA = 0.45f;
    private static final float ACTIVE_ALPHA = 0.96f;
    // Keep >= 75% visible so the ball stays easily grabbable outside full-screen edge back gestures
    private static final float RETRACT_RATIO = 0.25f;
    private static final long SNAP_DURATION_MS = 220L;
    private static final long RETRACT_DURATION_MS = 260L;
    private static final long IDLE_DELAY_MS = 2500L;

    public interface PositionHost {
        int getBallX();
        int getBallY();
        void setBallPosition(int x, int y);
        int getContainerWidth();
        int getContainerHeight();
        int getSafeTopInset();
        int getSafeBottomInset();
        int getSafeLeftInset();
        int getSafeRightInset();
    }

    public interface OnBallClickListener {
        void onBallClick(FloatingBall ball);
    }

    private final Paint bodyPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint innerRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF ringRect = new RectF();
    private final Rect gestureExclusionRect = new Rect();
    private final List<Rect> gestureExclusionList = Collections.singletonList(gestureExclusionRect);

    private final int ballSizePx;
    private final int touchSlop;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private PositionHost positionHost;
    private OnBallClickListener clickListener;

    private int dockedSide = SIDE_RIGHT;
    private boolean autoRetractEnabled = true;
    private boolean passthroughMode = false;
    private boolean retracted = false;
    private boolean dragging = false;
    private boolean pressed = false;
    private boolean nativeReady = false;

    private float downRawX;
    private float downRawY;
    private int startHostX;
    private int startHostY;

    private ValueAnimator moveAnimator;
    private ValueAnimator alphaAnimator;

    private final Runnable idleRunnable = this::enterIdleRetract;

    public FloatingBall(Context context) {
        super(context);
        this.ballSizePx = Math.max(UiStyle.dpInt(context, 44f), UiStyle.dpInt(context, MIN_SIZE_DP));
        this.touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();

        setClickable(true);
        setFocusable(false);
        setAlpha(ACTIVE_ALPHA);

        bodyPaint.setStyle(Paint.Style.FILL);
        bodyPaint.setColor(0xE6141B26);

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeWidth(UiStyle.dp(context, 2f));
        ringPaint.setColor(UiStyle.ACCENT);

        innerRingPaint.setStyle(Paint.Style.STROKE);
        innerRingPaint.setStrokeWidth(UiStyle.dp(context, 1f));
        innerRingPaint.setColor(0x44FFFFFF);

        textPaint.setColor(UiStyle.TEXT_PRIMARY);
        textPaint.setTextAlign(Paint.Align.CENTER);
        textPaint.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        textPaint.setTextSize(UiStyle.dp(context, 13.5f));

        dotPaint.setStyle(Paint.Style.FILL);
        dotPaint.setColor(UiStyle.SUCCESS);
    }

    public void setPositionHost(PositionHost host) {
        this.positionHost = host;
    }

    public void setOnBallClickListener(OnBallClickListener listener) {
        this.clickListener = listener;
    }

    public void setAutoRetractEnabled(boolean enabled) {
        this.autoRetractEnabled = enabled;
        if (!enabled) {
            wakeUpImmediate();
        } else {
            scheduleIdleRetract();
        }
    }

    public boolean isAutoRetractEnabled() {
        return autoRetractEnabled;
    }

    public void setPassthroughMode(boolean enabled) {
        if (this.passthroughMode == enabled) {
            return;
        }
        this.passthroughMode = enabled;
        cancelIdleTimer();
        cancelAnimators();
        if (enabled) {
            pressed = false;
            dragging = false;
            setClickable(false);
            setAlpha(0.32f);
        } else {
            setClickable(true);
            setAlpha(ACTIVE_ALPHA);
            scheduleIdleRetract();
        }
        invalidate();
    }

    public boolean isPassthroughMode() {
        return passthroughMode;
    }

    public void setNativeReady(boolean ready) {
        this.nativeReady = ready;
        invalidate();
    }

    public int getBallSizePx() {
        return ballSizePx;
    }

    public int getDockedSide() {
        return dockedSide;
    }

    public boolean isRetracted() {
        return retracted;
    }

    public void snapToInitialEdge() {
        int containerH = getHostHeight();
        retracted = false;
        int targetX = getEdgeX(dockedSide, false);
        int targetY = clampY(Math.round(containerH * 0.35f));
        setHostPos(targetX, targetY);
        setAlpha(ACTIVE_ALPHA);
        updateSystemGestureExclusion();
        scheduleIdleRetract();
    }

    public void pauseIdleRetract() {
        cancelIdleTimer();
        cancelAnimators();
    }

    public void wakeUp() {
        cancelIdleTimer();
        if (retracted) {
            retracted = false;
            int targetX = getEdgeX(dockedSide, false);
            int curY = clampY(getHostY());
            animatePosition(getHostX(), targetX, curY, RETRACT_DURATION_MS);
        }
        animateAlpha(ACTIVE_ALPHA, 160L);
        scheduleIdleRetract();
    }

    public void wakeUpImmediate() {
        cancelIdleTimer();
        cancelAnimators();
        if (retracted) {
            retracted = false;
            setHostPos(getEdgeX(dockedSide, false), clampY(getHostY()));
        }
        setAlpha(ACTIVE_ALPHA);
    }

    public void onBoundsChanged() {
        if (dragging) {
            return;
        }
        cancelAnimators();
        int bw = getMeasuredBallWidth();
        int containerW = getHostWidth();
        int clampedY = clampY(getHostY());
        int targetX = getEdgeX(dockedSide, retracted);
        int minX = -Math.round(bw * RETRACT_RATIO);
        int maxX = Math.max(0, containerW - bw) + Math.round(bw * RETRACT_RATIO);
        targetX = clamp(targetX, minX, maxX);
        setHostPos(targetX, clampedY);
        updateSystemGestureExclusion();
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        updateSystemGestureExclusion();
    }

    private void updateSystemGestureExclusion() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            int w = getWidth();
            int h = getHeight();
            if (w > 0 && h > 0) {
                gestureExclusionRect.set(0, 0, w, h);
                try {
                    setSystemGestureExclusionRects(gestureExclusionList);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = Math.max(UiStyle.dpInt(getContext(), 44f), ballSizePx);
        setMeasuredDimension(
                resolveSize(size, widthMeasureSpec),
                resolveSize(size, heightMeasureSpec)
        );
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float cx = w * 0.5f;
        float cy = h * 0.5f;
        float radius = Math.min(w, h) * 0.5f - UiStyle.dp(getContext(), 2f);

        bodyPaint.setColor(passthroughMode ? 0x99141B26 : (pressed ? 0xF21E293B : 0xE6141B26));
        canvas.drawCircle(cx, cy, radius, bodyPaint);

        ringPaint.setColor(passthroughMode ? UiStyle.PROBE_PURPLE : (dragging ? UiStyle.HEX_AMBER : UiStyle.ACCENT));
        ringRect.set(cx - radius, cy - radius, cx + radius, cy + radius);
        canvas.drawOval(ringRect, ringPaint);

        float innerR = radius - UiStyle.dp(getContext(), 3f);
        canvas.drawCircle(cx, cy, innerR, innerRingPaint);

        Paint.FontMetrics fm = textPaint.getFontMetrics();
        float textY = cy - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(passthroughMode ? "穿" : "CE", cx, textY, textPaint);

        // Status indicator dot (green when native so loaded, amber otherwise)
        dotPaint.setColor(nativeReady ? UiStyle.SUCCESS : UiStyle.HEX_AMBER);
        float dotR = UiStyle.dp(getContext(), 3f);
        canvas.drawCircle(cx + radius * 0.52f, cy - radius * 0.52f, dotR, dotPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (passthroughMode) {
            return false;
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                cancelIdleTimer();
                cancelAnimators();
                pressed = true;
                dragging = false;
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                if (retracted) {
                    retracted = false;
                    setHostPos(getEdgeX(dockedSide, false), clampY(getHostY()));
                }
                startHostX = getHostX();
                startHostY = getHostY();
                setAlpha(ACTIVE_ALPHA);
                invalidate();
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (!dragging && (dx * dx + dy * dy) > (touchSlop * touchSlop)) {
                    dragging = true;
                }
                if (dragging) {
                    int safeLeft = getSafeLeftInset();
                    int safeRight = getSafeRightInset();
                    int maxX = Math.max(safeLeft, getHostWidth() - safeRight - getMeasuredBallWidth());
                    int nx = clamp(Math.round(startHostX + dx), safeLeft, maxX);
                    int ny = clampY(Math.round(startHostY + dy));
                    setHostPos(nx, ny);
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                pressed = false;
                if (dragging) {
                    dragging = false;
                    snapToNearestEdge();
                } else {
                    performClick();
                }
                invalidate();
                return true;

            case MotionEvent.ACTION_CANCEL:
                pressed = false;
                if (dragging) {
                    dragging = false;
                    snapToNearestEdge();
                } else {
                    scheduleIdleRetract();
                }
                invalidate();
                return true;

            default:
                return super.onTouchEvent(event);
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        scheduleIdleRetract();
        if (clickListener != null) {
            clickListener.onBallClick(this);
        }
        return true;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cancelIdleTimer();
        cancelAnimators();
    }

    private void snapToNearestEdge() {
        int containerW = getHostWidth();
        int curX = getHostX();
        int curY = clampY(getHostY());
        int centerX = curX + getMeasuredBallWidth() / 2;
        dockedSide = (centerX < containerW / 2) ? SIDE_LEFT : SIDE_RIGHT;
        retracted = false;
        int targetX = getEdgeX(dockedSide, false);
        animatePosition(curX, targetX, curY, SNAP_DURATION_MS);
        scheduleIdleRetract();
    }

    private void enterIdleRetract() {
        if (!autoRetractEnabled || passthroughMode || dragging || pressed || !isShown()) {
            return;
        }
        retracted = true;
        int curX = getHostX();
        int curY = clampY(getHostY());
        int targetX = getEdgeX(dockedSide, true);
        animatePosition(curX, targetX, curY, RETRACT_DURATION_MS);
        animateAlpha(IDLE_ALPHA, RETRACT_DURATION_MS);
    }

    private void scheduleIdleRetract() {
        cancelIdleTimer();
        if (autoRetractEnabled) {
            mainHandler.postDelayed(idleRunnable, IDLE_DELAY_MS);
        }
    }

    private void cancelIdleTimer() {
        mainHandler.removeCallbacks(idleRunnable);
    }

    private void cancelAnimators() {
        if (moveAnimator != null) {
            moveAnimator.cancel();
            moveAnimator = null;
        }
        if (alphaAnimator != null) {
            alphaAnimator.cancel();
            alphaAnimator = null;
        }
    }

    private void animatePosition(int fromX, int toX, int y, long durationMs) {
        if (moveAnimator != null) {
            moveAnimator.cancel();
        }
        if (fromX == toX) {
            setHostPos(toX, y);
            return;
        }
        moveAnimator = ValueAnimator.ofInt(fromX, toX);
        moveAnimator.setDuration(durationMs);
        moveAnimator.setInterpolator(new DecelerateInterpolator());
        moveAnimator.addUpdateListener(anim -> {
            int val = (Integer) anim.getAnimatedValue();
            setHostPos(val, y);
        });
        moveAnimator.start();
    }

    private void animateAlpha(float targetAlpha, long durationMs) {
        if (alphaAnimator != null) {
            alphaAnimator.cancel();
        }
        alphaAnimator = ValueAnimator.ofFloat(getAlpha(), targetAlpha);
        alphaAnimator.setDuration(durationMs);
        alphaAnimator.addUpdateListener(anim -> setAlpha((Float) anim.getAnimatedValue()));
        alphaAnimator.start();
    }

    private int getEdgeX(int side, boolean isRetracted) {
        int bw = getMeasuredBallWidth();
        int containerW = getHostWidth();
        int safeLeft = getSafeLeftInset();
        int safeRight = getSafeRightInset();
        int retractOffset = isRetracted ? Math.round(bw * RETRACT_RATIO) : 0;
        if (side == SIDE_LEFT) {
            // Avoid retracting into a display cutout notch on the left edge
            return safeLeft > 0 ? safeLeft : -retractOffset;
        }
        int visibleRightX = Math.max(safeLeft, containerW - safeRight - bw);
        return safeRight > 0 ? visibleRightX : (visibleRightX + retractOffset);
    }

    private int getSafeLeftInset() {
        return positionHost != null ? Math.max(0, positionHost.getSafeLeftInset()) : 0;
    }

    private int getSafeRightInset() {
        return positionHost != null ? Math.max(0, positionHost.getSafeRightInset()) : 0;
    }

    private int getMeasuredBallWidth() {
        return getWidth() > 0 ? getWidth() : ballSizePx;
    }

    private int getMeasuredBallHeight() {
        return getHeight() > 0 ? getHeight() : ballSizePx;
    }

    private int getHostX() {
        return positionHost != null ? positionHost.getBallX() : Math.round(getTranslationX());
    }

    private int getHostY() {
        return positionHost != null ? positionHost.getBallY() : Math.round(getTranslationY());
    }

    private void setHostPos(int x, int y) {
        if (positionHost != null) {
            positionHost.setBallPosition(x, y);
        } else {
            setTranslationX(x);
            setTranslationY(y);
        }
    }

    private int getHostWidth() {
        if (positionHost != null && positionHost.getContainerWidth() > 0) {
            return positionHost.getContainerWidth();
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.widthPixels;
    }

    private int getHostHeight() {
        if (positionHost != null && positionHost.getContainerHeight() > 0) {
            return positionHost.getContainerHeight();
        }
        DisplayMetrics dm = getResources().getDisplayMetrics();
        return dm.heightPixels;
    }

    private int clampY(int y) {
        int topInset = positionHost != null ? positionHost.getSafeTopInset() : UiStyle.dpInt(getContext(), 28f);
        int bottomInset = positionHost != null ? positionHost.getSafeBottomInset() : UiStyle.dpInt(getContext(), 28f);
        int minY = Math.max(0, topInset);
        int maxY = Math.max(minY, getHostHeight() - bottomInset - getMeasuredBallHeight());
        return clamp(y, minY, maxY);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
