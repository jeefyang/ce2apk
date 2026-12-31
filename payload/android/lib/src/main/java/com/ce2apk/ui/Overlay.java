package com.ce2apk.ui;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowMetrics;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;

import com.ce2apk.Boot;
import com.ce2apk.core.HexCodec;

import java.lang.ref.WeakReference;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Pure-code overlay host that assembles FloatingBall, Panel, and Keypad.
 * Never starts an Activity and uses zero XML resources or system IME.
 *
 * Mount modes:
 * 1) WindowManager TYPE_APPLICATION_OVERLAY (API 26+; TYPE_PHONE on API 24-25)
 *    when overlay permission is granted.
 * 2) Activity WindowManager / DecorView FrameLayout fallback (zero permission).
 *
 * Panel bounds guarantee:
 * - Panel never extends above the status bar / display cutout or below the navigation bar.
 * - Safe insets are derived dynamically from WindowInsets, getWindowVisibleDisplayFrame(),
 *   window screen location, and system bar dimen fallbacks.
 */
public class Overlay {

    public enum MountMode {
        NONE,
        WINDOW_MANAGER_OVERLAY,
        WINDOW_MANAGER_APP,
        DECOR_VIEW
    }

    private static final long DEFAULT_PASSTHROUGH_MS = 5000L;

    private final Context context;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final FloatingBall floatingBall;
    private final Keypad keypad;
    private final Panel panel;

    private WindowManager windowManager;
    private WindowManager.LayoutParams ballWindowLp;
    private WindowManager.LayoutParams panelWindowLp;
    private FrameLayout ballWindowHost;
    private FrameLayout panelWindowHost;

    private ViewGroup decorParent;
    private FrameLayout decorContainer;

    private MountMode mountMode = MountMode.NONE;
    private boolean panelVisible = false;
    private boolean passthroughMode = false;
    private boolean attached = false;
    private boolean appInForeground = true;
    private boolean configCallbacksRegistered = false;
    private boolean lifecycleCallbacksRegistered = false;

    private WeakReference<Activity> attachedActivityRef;
    private final Set<Activity> startedActivities = Collections.newSetFromMap(new WeakHashMap<Activity, Boolean>());

    private final Runnable passthroughExitRunnable = () -> exitPassthrough(true);
    private final Runnable delayedBoundsSyncRunnable = this::onScreenBoundsChanged;
    private Runnable pendingNativeUpgradeRunnable;

    private boolean hasWindowInsets = false;
    private int cachedInsetLeft = 0;
    private int cachedInsetTop = 0;
    private int cachedInsetRight = 0;
    private int cachedInsetBottom = 0;
    private int cachedCutoutLeft = 0;
    private int cachedCutoutTop = 0;
    private int cachedCutoutRight = 0;
    private int cachedCutoutBottom = 0;

    private final ComponentCallbacks configCallbacks = new ComponentCallbacks() {
        @Override
        public void onConfigurationChanged(Configuration newConfig) {
            onScreenBoundsChanged();
            mainHandler.removeCallbacks(delayedBoundsSyncRunnable);
            mainHandler.postDelayed(delayedBoundsSyncRunnable, 120L);
        }

        @Override
        public void onLowMemory() {
        }
    };

    private final Application.ActivityLifecycleCallbacks internalLifecycleCallbacks =
            new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                @Override
                public void onActivityStarted(Activity activity) {
                    startedActivities.add(activity);
                    setAppInForeground(true);
                }

                @Override
                public void onActivityResumed(Activity activity) {
                    startedActivities.add(activity);
                    setAppInForeground(true);
                    if (attached && mountMode != MountMode.WINDOW_MANAGER_OVERLAY) {
                        Activity cur = attachedActivityRef != null ? attachedActivityRef.get() : null;
                        if (cur != activity) {
                            attachToActivity(activity);
                        } else {
                            syncOverlayVisibilityState();
                            onScreenBoundsChanged();
                        }
                    } else if (attached) {
                        syncOverlayVisibilityState();
                        onScreenBoundsChanged();
                    }
                }

                @Override
                public void onActivityPaused(Activity activity) {
                    if (attached && mountMode != MountMode.WINDOW_MANAGER_OVERLAY) {
                        Activity cur = attachedActivityRef != null ? attachedActivityRef.get() : null;
                        if (cur == activity) {
                            floatingBall.pauseIdleRetract();
                            syncOverlayVisibilityState();
                        }
                    }
                }

                @Override
                public void onActivityStopped(Activity activity) {
                    startedActivities.remove(activity);
                    if (startedActivities.isEmpty()) {
                        setAppInForeground(false);
                    }
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                    startedActivities.remove(activity);
                    onActivityDestroyedInternal(activity);
                }
            };

    public Overlay(Context context) {
        // Always hold ApplicationContext to avoid leaking the first Activity across transitions
        Context appCtx = context != null ? context.getApplicationContext() : null;
        this.context = (appCtx != null) ? appCtx : context;
        this.floatingBall = new FloatingBall(this.context);
        this.keypad = new Keypad(this.context);
        this.panel = new Panel(this.context, keypad);

        this.floatingBall.setNativeReady(Boot.isNativeLoaded());
        this.floatingBall.setAutoRetractEnabled(this.panel.isAutoRetractEnabled());
        this.floatingBall.setOnBallClickListener(ball -> showPanel());

        this.panel.setCallbacks(new Panel.Callbacks() {
            @Override
            public void onMinimizeRequested() {
                showBall();
            }

            @Override
            public void onCloseRequested() {
                showBall();
            }

            @Override
            public void onFirstScan(String scanMode, String value, boolean isHex, String valueType, int align) {
                Log.i(Boot.TAG, "[ui] first_scan mode=" + scanMode
                        + " type=" + valueType + " align=" + align
                        + " hex=" + isHex + " val=" + value);
            }

            @Override
            public void onNextScan(String scanMode, String value, boolean isHex, String valueType, int align) {
                Log.i(Boot.TAG, "[ui] next_scan mode=" + scanMode
                        + " type=" + valueType + " align=existing next_first_align=" + align
                        + " hex=" + isHex + " val=" + value);
            }

            @Override
            public void onUndoScan() {
                Log.i(Boot.TAG, "[ui] undo_scan");
            }

            @Override
            public void onResetScan() {
                Log.i(Boot.TAG, "[ui] reset_scan");
            }

            @Override
            public void onWriteAddress(Panel.AddressEntry entry, String newValue, boolean isHex) {
                Log.i(Boot.TAG, "[ui] write addr=" + HexCodec.formatAddr(entry.address)
                        + " type=" + entry.type + " val=" + newValue + " hex=" + isHex);
            }

            @Override
            public void onFreezeToggled(Panel.AddressEntry entry, boolean frozen) {
                Log.i(Boot.TAG, "[ui] freeze addr=" + HexCodec.formatAddr(entry.address)
                        + " frozen=" + frozen);
            }

            @Override
            public void onAutoRetractSettingChanged(boolean enabled) {
                floatingBall.setAutoRetractEnabled(enabled);
            }

            @Override
            public void onPassthroughRequested(long durationMs) {
                enterPassthrough(durationMs > 0L ? durationMs : DEFAULT_PASSTHROUGH_MS);
            }

            @Override
            public void onTextInputFocusRequested(boolean focusable) {
                setPanelWindowFocusable(focusable);
            }
        });
    }

    private void setPanelWindowFocusable(boolean focusable) {
        if (!focusable && panelWindowHost != null) {
            try {
                InputMethodManager imm = (InputMethodManager) context.getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null && panelWindowHost.getWindowToken() != null) {
                    imm.hideSoftInputFromWindow(panelWindowHost.getWindowToken(), 0);
                }
            } catch (Throwable ignored) {
            }
        }
        if (windowManager == null || panelWindowHost == null || panelWindowLp == null) {
            return;
        }
        int newFlags = focusable
                ? (panelWindowLp.flags & ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
                : (panelWindowLp.flags | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        int newSoftInput = focusable
                ? (WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
                : WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        if (newFlags == panelWindowLp.flags && newSoftInput == panelWindowLp.softInputMode) {
            return;
        }
        panelWindowLp.flags = newFlags;
        panelWindowLp.softInputMode = newSoftInput;
        if (attached && panelWindowHost.isAttachedToWindow()) {
            try {
                windowManager.updateViewLayout(panelWindowHost, panelWindowLp);
                Log.i(Boot.TAG, "[overlay] panel_focusable=" + focusable);
            } catch (Throwable t) {
                Log.w(Boot.TAG, "[overlay] updateViewLayout focusable=" + focusable + " err=" + t.getMessage());
            }
        }
    }

    public FloatingBall getFloatingBall() {
        return floatingBall;
    }

    public Keypad getKeypad() {
        return keypad;
    }

    public Panel getPanel() {
        return panel;
    }

    public MountMode getMountMode() {
        return mountMode;
    }

    public boolean isAttached() {
        return attached;
    }

    public boolean isPanelVisible() {
        return panelVisible;
    }

    public boolean isPassthroughMode() {
        return passthroughMode;
    }

    /**
     * F-701 passthrough state: floating ball ignores touches (FLAG_NOT_TOUCHABLE)
     * and auto-recovers after durationMs.
     */
    public void enterPassthrough(long durationMs) {
        if (!attached) {
            return;
        }
        long dur = durationMs > 0L ? durationMs : DEFAULT_PASSTHROUGH_MS;
        mainHandler.removeCallbacks(passthroughExitRunnable);

        if (panelVisible) {
            showBallInternal(false);
        }
        passthroughMode = true;
        applyBallTouchableFlag(false);
        floatingBall.setPassthroughMode(true);
        panel.onPassthroughStateChanged(true, dur);
        Log.i(Boot.TAG, "[overlay] passthrough_enter durationMs=" + dur + " mode=" + mountMode.name());
        mainHandler.postDelayed(passthroughExitRunnable, dur);
    }

    public void exitPassthrough(boolean autoRecovered) {
        mainHandler.removeCallbacks(passthroughExitRunnable);
        if (!passthroughMode) {
            return;
        }
        passthroughMode = false;
        applyBallTouchableFlag(true);
        floatingBall.setPassthroughMode(false);
        floatingBall.wakeUp();
        panel.onPassthroughStateChanged(false, 0L);
        if (autoRecovered) {
            panel.onPassthroughAutoRecovered();
        }
        Log.i(Boot.TAG, "[overlay] passthrough_exit auto=" + autoRecovered);
    }

    private void applyBallTouchableFlag(boolean touchable) {
        if (ballWindowLp == null || windowManager == null || ballWindowHost == null) {
            return;
        }
        if (touchable) {
            ballWindowLp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            ballWindowLp.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        try {
            windowManager.updateViewLayout(ballWindowHost, ballWindowLp);
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[overlay] update FLAG_NOT_TOUCHABLE failed: " + t.getMessage());
        }
    }

    /**
     * Attaches using WindowManager TYPE_APPLICATION_OVERLAY (API 26+) or TYPE_PHONE (API 24-25).
     */
    public boolean attachWithWindowManager() {
        if (attached) {
            return true;
        }
        panel.ensureExecutors();
        registerSystemListeners();
        try {
            WindowManager wm = (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
            if (wm == null) {
                Log.e(Boot.TAG, "[overlay] WindowManager service unavailable");
                return false;
            }
            int windowType = getSystemOverlayWindowType();
            return attachToWindowManagerInternal(wm, windowType, MountMode.WINDOW_MANAGER_OVERLAY, null, null);
        } catch (Throwable t) {
            Log.e(Boot.TAG, "[overlay] TYPE_APPLICATION_OVERLAY attach failed: " + t.getMessage());
            detachViewsOnly();
            return false;
        }
    }

    /**
     * Attaches to an Activity without launching any Activity of our own:
     * tries TYPE_APPLICATION_OVERLAY when permitted, then falls back to Activity WindowManager
     * (TYPE_APPLICATION FrameLayout) and finally DecorView FrameLayout.
     * Supports live migration across Activity switches for non-system overlay modes.
     */
    public boolean attachToActivity(Activity activity) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return false;
        }
        startedActivities.add(activity);
        panel.ensureExecutors();
        registerSystemListeners();

        if (attached) {
            if (mountMode == MountMode.WINDOW_MANAGER_OVERLAY) {
                setAppInForeground(true);
                onScreenBoundsChanged();
                return true;
            }
            Activity cur = attachedActivityRef != null ? attachedActivityRef.get() : null;
            if (cur == activity) {
                setAppInForeground(true);
                onScreenBoundsChanged();
                return true;
            }
            // Migrate non-system overlay from previous Activity to newly resumed Activity
            Log.i(Boot.TAG, "[overlay] migrate_activity from=" + (cur != null ? cur.getClass().getSimpleName() : "none")
                    + " to=" + activity.getClass().getSimpleName());
            detachViewsOnly();
        }

        if (canDrawSystemOverlays(activity)) {
            if (attachWithWindowManager()) {
                setAppInForeground(true);
                return true;
            }
        }

        try {
            WindowManager activityWm = activity.getWindowManager();
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            android.os.IBinder winToken = decor != null ? decor.getWindowToken() : null;
            if (activityWm != null && winToken != null) {
                if (attachToWindowManagerInternal(
                        activityWm,
                        WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                        MountMode.WINDOW_MANAGER_APP,
                        activity,
                        winToken)) {
                    setAppInForeground(true);
                    return true;
                }
            }
        } catch (Throwable t) {
            Log.w(Boot.TAG, "[overlay] Activity WindowManager attach failed, trying DecorView: " + t.getMessage());
            detachViewsOnly();
        }

        boolean ok = attachToDecorView(activity);
        if (ok) {
            setAppInForeground(true);
            if (activity instanceof android.app.NativeActivity) {
                scheduleNativeActivityWindowUpgrade(activity);
            }
        }
        return ok;
    }

    /**
     * NativeActivity calls window.takeSurface(this), which bypasses DecorView Java rendering.
     * Once the host DecorView gets its window token (after onAttachedToWindow), upgrade from
     * DECOR_VIEW to a zero-permission TYPE_APPLICATION_PANEL sub-window above the native surface.
     */
    private void scheduleNativeActivityWindowUpgrade(Activity activity) {
        if (activity == null || activity.getWindow() == null) {
            return;
        }
        View decor = activity.getWindow().getDecorView();
        if (decor == null) {
            return;
        }
        cancelPendingNativeUpgrade();
        final WeakReference<Activity> ref = new WeakReference<>(activity);
        final int[] attempts = new int[]{0};
        pendingNativeUpgradeRunnable = new Runnable() {
            @Override
            public void run() {
                Activity act = ref.get();
                if (act == null || act.isFinishing() || act.isDestroyed()) {
                    pendingNativeUpgradeRunnable = null;
                    return;
                }
                Activity cur = attachedActivityRef != null ? attachedActivityRef.get() : null;
                if (!attached || mountMode != MountMode.DECOR_VIEW || cur != act) {
                    pendingNativeUpgradeRunnable = null;
                    return;
                }
                View d = act.getWindow() != null ? act.getWindow().getDecorView() : null;
                android.os.IBinder token = d != null ? d.getWindowToken() : null;
                if (token == null) {
                    if (attempts[0]++ < 15) {
                        mainHandler.postDelayed(this, 60L);
                    } else {
                        pendingNativeUpgradeRunnable = null;
                    }
                    return;
                }
                pendingNativeUpgradeRunnable = null;
                WindowManager actWm = act.getWindowManager();
                if (actWm == null) {
                    return;
                }
                boolean wasPanelVisible = panelVisible;
                detachViewsOnly();
                try {
                    if (attachToWindowManagerInternal(
                            actWm,
                            WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
                            MountMode.WINDOW_MANAGER_APP,
                            act,
                            token)) {
                        setAppInForeground(true);
                        if (wasPanelVisible) {
                            showPanel();
                        }
                        Log.i(Boot.TAG, "[overlay] upgraded NativeActivity -> WINDOW_MANAGER_APP");
                        return;
                    }
                } catch (Throwable t) {
                    Log.w(Boot.TAG, "[overlay] NativeActivity upgrade failed, keeping DecorView: " + t.getMessage());
                    detachViewsOnly();
                }
                attachToDecorView(act);
            }
        };
        decor.post(pendingNativeUpgradeRunnable);
    }

    private void cancelPendingNativeUpgrade() {
        if (pendingNativeUpgradeRunnable != null) {
            mainHandler.removeCallbacks(pendingNativeUpgradeRunnable);
            pendingNativeUpgradeRunnable = null;
        }
    }

    public void onActivityDestroyed(Activity activity) {
        startedActivities.remove(activity);
        onActivityDestroyedInternal(activity);
    }

    private void onActivityDestroyedInternal(Activity activity) {
        if (!attached || mountMode == MountMode.WINDOW_MANAGER_OVERLAY) {
            return;
        }
        Activity cur = attachedActivityRef != null ? attachedActivityRef.get() : null;
        if (cur == null || cur == activity) {
            detachViewsOnly();
        }
    }

    public void setAppInForeground(boolean foreground) {
        if (this.appInForeground == foreground) {
            if (foreground && attached) {
                syncOverlayVisibilityState();
            }
            return;
        }
        this.appInForeground = foreground;
        if (!attached) {
            return;
        }
        if (!foreground) {
            if (panelVisible) {
                panelVisible = false;
                panel.onPanelHidden();
            }
            floatingBall.pauseIdleRetract();
            if (panelWindowHost != null) {
                panelWindowHost.setVisibility(View.GONE);
            }
            if (mountMode == MountMode.WINDOW_MANAGER_OVERLAY) {
                if (ballWindowHost != null) {
                    ballWindowHost.setVisibility(View.GONE);
                }
            } else {
                // Non-system overlay modes (DECOR_VIEW / WINDOW_MANAGER_APP) stay attached to the
                // host Activity window; restore ball visibility so returning to foreground matches
                // panelVisible == false without leaving a stale panel view covering the screen.
                if (ballWindowHost != null) {
                    ballWindowHost.setVisibility(View.VISIBLE);
                } else {
                    floatingBall.setVisibility(View.VISIBLE);
                }
            }
        } else {
            syncOverlayVisibilityState();
            onScreenBoundsChanged();
        }
    }

    private void syncOverlayVisibilityState() {
        if (!attached || !appInForeground) {
            return;
        }
        if (panelWindowHost != null) {
            panelWindowHost.setVisibility(panelVisible ? View.VISIBLE : View.GONE);
        }
        if (ballWindowHost != null) {
            ballWindowHost.setVisibility(panelVisible ? View.GONE : View.VISIBLE);
        } else {
            floatingBall.setVisibility(panelVisible ? View.GONE : View.VISIBLE);
        }
        if (panelVisible) {
            panel.onPanelShown();
        } else if (!passthroughMode) {
            floatingBall.wakeUp();
        }
    }

    private void registerSystemListeners() {
        if (!configCallbacksRegistered) {
            try {
                context.registerComponentCallbacks(configCallbacks);
                configCallbacksRegistered = true;
            } catch (Throwable ignored) {
            }
        }
        if (!lifecycleCallbacksRegistered && context instanceof Application) {
            try {
                ((Application) context).registerActivityLifecycleCallbacks(internalLifecycleCallbacks);
                lifecycleCallbacksRegistered = true;
            } catch (Throwable ignored) {
            }
        }
    }

    private void unregisterSystemListeners() {
        if (configCallbacksRegistered) {
            try {
                context.unregisterComponentCallbacks(configCallbacks);
            } catch (Throwable ignored) {
            }
            configCallbacksRegistered = false;
        }
        if (lifecycleCallbacksRegistered && context instanceof Application) {
            try {
                ((Application) context).unregisterActivityLifecycleCallbacks(internalLifecycleCallbacks);
            } catch (Throwable ignored) {
            }
            lifecycleCallbacksRegistered = false;
        }
    }

    public void onScreenBoundsChanged() {
        if (!attached) {
            return;
        }
        refreshInsetsFromWindowMetrics();
        floatingBall.onBoundsChanged();
        if (panelVisible && panelWindowHost != null) {
            int[] size = getActivePanelBoundsPx();
            panel.updateOrientationLayout(size[0] > size[1]);
            panelWindowHost.requestApplyInsets();
            applySafePaddingToScrim(panelWindowHost, false);
        }
    }

    private void refreshInsetsFromWindowMetrics() {
        // In DECOR_VIEW mode, never pull physical full-screen WindowMetrics from the Application
        // WindowManager (which breaks split-screen and overwrites 0 insets in immersive fullscreen).
        if (mountMode == MountMode.DECOR_VIEW) {
            if (decorContainer != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    WindowInsets rootInsets = decorContainer.getRootWindowInsets();
                    if (rootInsets != null) {
                        extractSystemInsets(rootInsets);
                    }
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                WindowManager wm = windowManager != null
                        ? windowManager
                        : (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    WindowInsets wi = wm.getCurrentWindowMetrics().getWindowInsets();
                    if (wi != null) {
                        extractSystemInsets(wi);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private boolean attachToWindowManagerInternal(
            WindowManager wm,
            int windowType,
            MountMode mode,
            Activity hostActivity,
            android.os.IBinder windowToken
    ) {
        this.windowManager = wm;
        this.mountMode = mode;
        this.attachedActivityRef = hostActivity != null ? new WeakReference<>(hostActivity) : null;
        this.hasWindowInsets = false;

        // 1. Floating ball window: WRAP_CONTENT so touches outside pass straight through
        ballWindowHost = new FrameLayout(context);
        detachFromParent(floatingBall);
        floatingBall.setTranslationX(0f);
        floatingBall.setTranslationY(0f);
        ballWindowHost.addView(floatingBall, new FrameLayout.LayoutParams(
                floatingBall.getBallSizePx(),
                floatingBall.getBallSizePx()
        ));

        ballWindowLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT
        );
        ballWindowLp.gravity = Gravity.TOP | Gravity.START;
        ballWindowLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        if (windowToken != null) {
            ballWindowLp.token = windowToken;
        }

        // 2. Panel backdrop window: hidden until ball is clicked; FLAG_NOT_FOCUSABLE prevents IME popup.
        // Intentionally omit FLAG_LAYOUT_IN_SCREEN so WM keeps the window inside system bar bounds,
        // and also enforce safe insets dynamically inside panelWindowHost.
        panelWindowHost = createPanelBackdropContainer(context);
        panelWindowHost.setVisibility(View.GONE);

        panelWindowLp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                windowType,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
        );
        panelWindowLp.gravity = Gravity.TOP | Gravity.START;
        panelWindowLp.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN;
        if (windowToken != null) {
            panelWindowLp.token = windowToken;
        }

        floatingBall.setPositionHost(new FloatingBall.PositionHost() {
            @Override
            public int getBallX() {
                return ballWindowLp != null ? ballWindowLp.x : 0;
            }

            @Override
            public int getBallY() {
                return ballWindowLp != null ? ballWindowLp.y : 0;
            }

            @Override
            public void setBallPosition(int x, int y) {
                if (ballWindowLp == null || windowManager == null || ballWindowHost == null) {
                    return;
                }
                ballWindowLp.x = x;
                ballWindowLp.y = y;
                try {
                    windowManager.updateViewLayout(ballWindowHost, ballWindowLp);
                } catch (Throwable ignored) {
                }
            }

            @Override
            public int getContainerWidth() {
                return getCurrentScreenSizePx()[0];
            }

            @Override
            public int getContainerHeight() {
                return getCurrentScreenSizePx()[1];
            }

            @Override
            public int getSafeTopInset() {
                return Math.max(Math.max(cachedInsetTop, cachedCutoutTop),
                        Math.max(getStatusBarHeightPx(context), UiStyle.dpInt(context, 28f)));
            }

            @Override
            public int getSafeBottomInset() {
                return Math.max(Math.max(cachedInsetBottom, cachedCutoutBottom),
                        Math.max(getNavigationBarHeightPx(context), UiStyle.dpInt(context, 28f)));
            }

            @Override
            public int getSafeLeftInset() {
                return Math.max(cachedCutoutLeft, cachedInsetLeft);
            }

            @Override
            public int getSafeRightInset() {
                return Math.max(cachedCutoutRight, cachedInsetRight);
            }
        });

        wm.addView(panelWindowHost, panelWindowLp);
        wm.addView(ballWindowHost, ballWindowLp);

        attached = true;
        panelVisible = false;
        refreshInsetsFromWindowMetrics();
        panel.setDiagnostics(Boot.isNativeLoaded(), mode.name());
        floatingBall.snapToInitialEdge();
        Log.i(Boot.TAG, "[overlay] mounted mode=" + mode.name());
        return true;
    }

    private boolean attachToDecorView(Activity activity) {
        try {
            View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
            if (!(decor instanceof ViewGroup)) {
                return false;
            }
            this.attachedActivityRef = new WeakReference<>(activity);
            this.hasWindowInsets = false;
            decorParent = (ViewGroup) decor;
            decorContainer = new FrameLayout(context);
            decorContainer.setClipChildren(false);
            decorContainer.setClipToPadding(false);

            panelWindowHost = createPanelBackdropContainer(context);
            panelWindowHost.setVisibility(View.GONE);
            decorContainer.addView(panelWindowHost, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));

            detachFromParent(floatingBall);
            FrameLayout.LayoutParams ballLp = new FrameLayout.LayoutParams(
                    floatingBall.getBallSizePx(),
                    floatingBall.getBallSizePx(),
                    Gravity.TOP | Gravity.START
            );
            decorContainer.addView(floatingBall, ballLp);

            decorContainer.setOnApplyWindowInsetsListener((v, insets) -> {
                if (insets != null) {
                    extractSystemInsets(insets);
                    floatingBall.onBoundsChanged();
                }
                return insets;
            });

            decorContainer.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                    onScreenBoundsChanged();
                }
            });

            floatingBall.setPositionHost(new FloatingBall.PositionHost() {
                @Override
                public int getBallX() {
                    return Math.round(floatingBall.getTranslationX());
                }

                @Override
                public int getBallY() {
                    return Math.round(floatingBall.getTranslationY());
                }

                @Override
                public void setBallPosition(int x, int y) {
                    floatingBall.setTranslationX(x);
                    floatingBall.setTranslationY(y);
                }

                @Override
                public int getContainerWidth() {
                    int w = decorContainer != null ? decorContainer.getWidth() : 0;
                    return w > 0 ? w : getCurrentScreenSizePx()[0];
                }

                @Override
                public int getContainerHeight() {
                    int h = decorContainer != null ? decorContainer.getHeight() : 0;
                    return h > 0 ? h : getCurrentScreenSizePx()[1];
                }

                @Override
                public int getSafeTopInset() {
                    int vis = getDecorVisibleOverlap(1);
                    return Math.max(Math.max(cachedInsetTop, Math.max(cachedCutoutTop, vis)),
                            Math.max(getStatusBarHeightPx(context), UiStyle.dpInt(context, 28f)));
                }

                @Override
                public int getSafeBottomInset() {
                    int vis = getDecorVisibleOverlap(3);
                    int base = Math.max(cachedInsetBottom, Math.max(cachedCutoutBottom, vis));
                    if (!hasWindowInsets && vis == 0) {
                        base = Math.max(base, getNavigationBarHeightPx(context));
                    }
                    return Math.max(base, UiStyle.dpInt(context, 12f));
                }

                @Override
                public int getSafeLeftInset() {
                    int vis = getDecorVisibleOverlap(0);
                    return Math.max(Math.max(cachedCutoutLeft, cachedInsetLeft), vis);
                }

                @Override
                public int getSafeRightInset() {
                    int vis = getDecorVisibleOverlap(2);
                    return Math.max(Math.max(cachedCutoutRight, cachedInsetRight), vis);
                }
            });

            decorParent.addView(decorContainer, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
            ));

            mountMode = MountMode.DECOR_VIEW;
            attached = true;
            panelVisible = false;
            refreshInsetsFromWindowMetrics();
            panel.setDiagnostics(Boot.isNativeLoaded(), mountMode.name());
            decorContainer.requestApplyInsets();
            decorContainer.post(() -> {
                refreshInsetsFromWindowMetrics();
                floatingBall.snapToInitialEdge();
            });
            Log.i(Boot.TAG, "[overlay] mounted mode=DECOR_VIEW");
            return true;
        } catch (Throwable t) {
            Log.e(Boot.TAG, "[overlay] DecorView attach failed: " + t.getMessage());
            detachViewsOnly();
            return false;
        }
    }

    private FrameLayout createPanelBackdropContainer(Context ctx) {
        FrameLayout scrim = new FrameLayout(ctx);
        scrim.setBackgroundColor(UiStyle.BG_SCRIM);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setClipToPadding(true);
        scrim.setClipChildren(true);
        scrim.setOnClickListener(v -> showBall());

        // Safe initial padding before first WindowInsets / layout pass.
        int hMargin = UiStyle.dpInt(ctx, 10f);
        int vMargin = UiStyle.dpInt(ctx, 8f);
        int initTop = (mountMode == MountMode.DECOR_VIEW ? getStatusBarHeightPx(ctx) : 0) + vMargin;
        int initBottom = (mountMode == MountMode.DECOR_VIEW ? getNavigationBarHeightPx(ctx) : 0) + vMargin;
        scrim.setPadding(hMargin, initTop, hMargin, initBottom);

        scrim.setOnApplyWindowInsetsListener((v, insets) -> {
            if (insets != null) {
                extractSystemInsets(insets);
                applySafePaddingToScrim(scrim, false);
            }
            return insets;
        });

        scrim.addOnLayoutChangeListener((v, left, top, right, bottom, oldL, oldT, oldR, oldB) -> {
            boolean boundsChanged = (right - left) != (oldR - oldL) || (bottom - top) != (oldB - oldT)
                    || left != oldL || top != oldT;
            if (boundsChanged) {
                floatingBall.onBoundsChanged();
                if (v.getVisibility() == View.VISIBLE && (right - left > 0) && (bottom - top > 0)) {
                    applySafePaddingToScrim(scrim, false);
                }
            }
        });

        detachFromParent(panel);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL
        );
        scrim.addView(panel, panelLp);
        return scrim;
    }

    @SuppressWarnings("deprecation")
    private void extractSystemInsets(WindowInsets insets) {
        hasWindowInsets = true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Insets sys = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
            );
            Insets cut = insets.getInsets(WindowInsets.Type.displayCutout());
            cachedInsetLeft = Math.max(0, sys.left);
            cachedInsetTop = Math.max(0, sys.top);
            cachedInsetRight = Math.max(0, sys.right);
            cachedInsetBottom = Math.max(0, sys.bottom);
            cachedCutoutLeft = Math.max(0, cut.left);
            cachedCutoutTop = Math.max(0, cut.top);
            cachedCutoutRight = Math.max(0, cut.right);
            cachedCutoutBottom = Math.max(0, cut.bottom);
        } else {
            int l = Math.max(0, insets.getSystemWindowInsetLeft());
            int t = Math.max(0, insets.getSystemWindowInsetTop());
            int r = Math.max(0, insets.getSystemWindowInsetRight());
            int b = Math.max(0, insets.getSystemWindowInsetBottom());
            int cl = 0, ct = 0, cr = 0, cb = 0;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                DisplayCutout cutout = insets.getDisplayCutout();
                if (cutout != null) {
                    cl = Math.max(0, cutout.getSafeInsetLeft());
                    ct = Math.max(0, cutout.getSafeInsetTop());
                    cr = Math.max(0, cutout.getSafeInsetRight());
                    cb = Math.max(0, cutout.getSafeInsetBottom());
                    l = Math.max(l, cl);
                    t = Math.max(t, ct);
                    r = Math.max(r, cr);
                    b = Math.max(b, cb);
                }
            }
            cachedInsetLeft = l;
            cachedInsetTop = t;
            cachedInsetRight = r;
            cachedInsetBottom = b;
            cachedCutoutLeft = cl;
            cachedCutoutTop = ct;
            cachedCutoutRight = cr;
            cachedCutoutBottom = cb;
        }
    }

    private void applySafePaddingToScrim(FrameLayout scrim, boolean logBounds) {
        if (scrim == null) {
            return;
        }
        Context ctx = scrim.getContext();

        int[] loc = new int[2];
        scrim.getLocationOnScreen(loc);
        int scrimW = scrim.getWidth();
        int scrimH = scrim.getHeight();
        int[] winSize = getCurrentScreenSizePx();
        int screenW = winSize[0];
        int screenH = winSize[1];
        boolean isLandContainer = (scrimW > 0 && scrimH > 0) ? (scrimW > scrimH) : (screenW > screenH);
        int hMargin = UiStyle.dpInt(ctx, isLandContainer ? 6f : 10f);
        int vMargin = UiStyle.dpInt(ctx, isLandContainer ? 4f : 8f);

        Rect visible = new Rect();
        scrim.getWindowVisibleDisplayFrame(visible);

        int topOverlap = Math.max(cachedInsetTop, cachedCutoutTop);
        int bottomOverlap = Math.max(cachedInsetBottom, cachedCutoutBottom);
        int leftOverlap = Math.max(cachedInsetLeft, cachedCutoutLeft);
        int rightOverlap = Math.max(cachedInsetRight, cachedCutoutRight);

        // Compute actual screen overlap when WindowManager already shifted the window away
        // from system bars, preventing double padding on API 30+ overlay windows.
        if (visible.height() > 0 && visible.width() > 0) {
            int visTopOverlap = Math.max(0, visible.top - loc[1]);
            int visLeftOverlap = Math.max(0, visible.left - loc[0]);
            int visBottomOverlap = scrimH > 0 ? Math.max(0, (loc[1] + scrimH) - visible.bottom) : 0;
            int visRightOverlap = scrimW > 0 ? Math.max(0, (loc[0] + scrimW) - visible.right) : 0;

            if (mountMode == MountMode.WINDOW_MANAGER_OVERLAY || mountMode == MountMode.WINDOW_MANAGER_APP) {
                if (loc[1] > 0 && visible.top > 0 && loc[1] >= visible.top) {
                    // WM already positioned window below status bar: only pad remaining cutout overlap
                    topOverlap = Math.max(0, cachedCutoutTop - loc[1]);
                } else {
                    topOverlap = Math.max(topOverlap, visTopOverlap);
                }
                if (scrimH > 0 && (loc[1] + scrimH) <= visible.bottom) {
                    int bottomShift = Math.max(0, screenH - (loc[1] + scrimH));
                    bottomOverlap = Math.max(0, cachedCutoutBottom - bottomShift);
                } else {
                    bottomOverlap = Math.max(bottomOverlap, visBottomOverlap);
                }
                if (loc[0] > 0 && visible.left > 0 && loc[0] >= visible.left) {
                    leftOverlap = Math.max(0, cachedCutoutLeft - loc[0]);
                } else {
                    leftOverlap = Math.max(leftOverlap, visLeftOverlap);
                }
                if (scrimW > 0 && (loc[0] + scrimW) <= visible.right) {
                    int rightShift = Math.max(0, screenW - (loc[0] + scrimW));
                    rightOverlap = Math.max(0, cachedCutoutRight - rightShift);
                } else {
                    rightOverlap = Math.max(rightOverlap, visRightOverlap);
                }
            } else {
                // DECOR_VIEW: trust delivered WindowInsets (0 in immersive fullscreen) plus visible overlap
                topOverlap = Math.max(topOverlap, visTopOverlap);
                bottomOverlap = Math.max(bottomOverlap, visBottomOverlap);
                leftOverlap = Math.max(leftOverlap, visLeftOverlap);
                rightOverlap = Math.max(rightOverlap, visRightOverlap);
            }
        }

        // Only use dimen fallbacks before the first WindowInsets callback arrives
        if (!hasWindowInsets && loc[1] == 0) {
            int sbH = getStatusBarHeightPx(ctx);
            if (mountMode == MountMode.DECOR_VIEW || (visible.top > 0 && visible.top >= sbH)) {
                topOverlap = Math.max(topOverlap, sbH);
            }
            if (mountMode == MountMode.DECOR_VIEW && bottomOverlap == 0) {
                bottomOverlap = Math.max(bottomOverlap, getNavigationBarHeightPx(ctx));
            }
        }

        int padL = leftOverlap + hMargin;
        int padT = topOverlap + vMargin;
        int padR = rightOverlap + hMargin;
        int padB = bottomOverlap + vMargin;

        if (scrim.getPaddingLeft() != padL
                || scrim.getPaddingTop() != padT
                || scrim.getPaddingRight() != padR
                || scrim.getPaddingBottom() != padB) {
            scrim.setPadding(padL, padT, padR, padB);
        }

        applyPanelSizeConstraint(scrim, padL, padT, padR, padB);

        if (logBounds) {
            Log.i(Boot.TAG, "[overlay] panel_bounds mode=" + mountMode.name()
                    + " loc=(" + loc[0] + "," + loc[1] + ")"
                    + " scrim=" + scrimW + "x" + scrimH
                    + " visible=" + visible.toShortString()
                    + " insets=(" + cachedInsetLeft + "," + cachedInsetTop + "," + cachedInsetRight + "," + cachedInsetBottom + ")"
                    + " pad=(" + padL + "," + padT + "," + padR + "," + padB + ")");
        }
    }

    private void applyPanelSizeConstraint(FrameLayout scrim, int padL, int padT, int padR, int padB) {
        if (scrim == null || panel == null || !(panel.getLayoutParams() instanceof FrameLayout.LayoutParams)) {
            return;
        }
        Context ctx = scrim.getContext();
        int[] fallbackSize = getCurrentScreenSizePx();
        int containerW = scrim.getWidth() > 0 ? scrim.getWidth() : fallbackSize[0];
        int containerH = scrim.getHeight() > 0 ? scrim.getHeight() : fallbackSize[1];
        if (containerW <= 0 || containerH <= 0) {
            return;
        }
        int availW = Math.max(1, containerW - padL - padR);
        int availH = Math.max(1, containerH - padT - padB);
        float density = Math.max(1f, ctx.getResources().getDisplayMetrics().density);
        float minDimDp = Math.min(containerW, containerH) / density;
        boolean isLargeScreen = minDimDp >= 600f;
        boolean isLand = availW > availH;

        int targetW;
        int targetH;
        int targetGravity;
        if (isLargeScreen) {
            int maxW = UiStyle.dpInt(ctx, isLand ? 840f : 560f);
            int maxH = UiStyle.dpInt(ctx, isLand ? 580f : 680f);
            targetW = Math.min(availW, maxW);
            targetH = Math.min(availH, maxH);
            targetGravity = Gravity.CENTER;
        } else if (isLand) {
            int maxPhoneLandW = UiStyle.dpInt(ctx, 860f);
            if (availW > maxPhoneLandW) {
                targetW = maxPhoneLandW;
                targetH = ViewGroup.LayoutParams.MATCH_PARENT;
                targetGravity = Gravity.CENTER_HORIZONTAL | Gravity.TOP;
            } else {
                targetW = ViewGroup.LayoutParams.MATCH_PARENT;
                targetH = ViewGroup.LayoutParams.MATCH_PARENT;
                targetGravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            }
        } else {
            targetW = ViewGroup.LayoutParams.MATCH_PARENT;
            targetH = ViewGroup.LayoutParams.MATCH_PARENT;
            targetGravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) panel.getLayoutParams();
        if (lp.width != targetW || lp.height != targetH || lp.gravity != targetGravity) {
            lp.width = targetW;
            lp.height = targetH;
            lp.gravity = targetGravity;
            panel.setLayoutParams(lp);
        }
        if (panel.isLandscapeMode() != isLand) {
            panel.updateOrientationLayout(isLand);
        }
    }

    /**
     * Computes overlap between decorContainer bounds and window visible display frame
     * (side: 0=left, 1=top, 2=right, 3=bottom). Prevents FloatingBall from hiding behind
     * landscape navigation bars or display cutouts in DECOR_VIEW mode.
     */
    private int getDecorVisibleOverlap(int side) {
        if (decorContainer == null) {
            return 0;
        }
        int w = decorContainer.getWidth();
        int h = decorContainer.getHeight();
        if (w <= 0 || h <= 0) {
            return 0;
        }
        Rect visible = new Rect();
        decorContainer.getWindowVisibleDisplayFrame(visible);
        if (visible.width() <= 0 || visible.height() <= 0) {
            return 0;
        }
        int[] loc = new int[2];
        decorContainer.getLocationOnScreen(loc);
        switch (side) {
            case 0: return Math.max(0, visible.left - loc[0]);
            case 1: return Math.max(0, visible.top - loc[1]);
            case 2: return Math.max(0, (loc[0] + w) - visible.right);
            case 3: return Math.max(0, (loc[1] + h) - visible.bottom);
            default: return 0;
        }
    }

    public void showPanel() {
        if (!attached) {
            return;
        }
        if (passthroughMode) {
            exitPassthrough(false);
        }
        panelVisible = true;
        floatingBall.pauseIdleRetract();
        if (ballWindowHost != null) {
            ballWindowHost.setVisibility(View.GONE);
        } else {
            floatingBall.setVisibility(View.GONE);
        }
        if (panelWindowHost != null) {
            panelWindowHost.setVisibility(View.VISIBLE);
            panelWindowHost.requestApplyInsets();
            int[] size = getActivePanelBoundsPx();
            panel.updateOrientationLayout(size[0] > size[1]);
            panelWindowHost.post(() -> applySafePaddingToScrim(panelWindowHost, true));
        }
        panel.onPanelShown();
        Log.i(Boot.TAG, "[overlay] panel_shown");
    }

    public void showBall() {
        showBallInternal(true);
    }

    private void showBallInternal(boolean wakeBall) {
        if (!attached) {
            return;
        }
        panelVisible = false;
        setPanelWindowFocusable(false);
        panel.onPanelHidden();
        if (panelWindowHost != null) {
            panelWindowHost.setVisibility(View.GONE);
        }
        if (ballWindowHost != null) {
            ballWindowHost.setVisibility(View.VISIBLE);
        } else {
            floatingBall.setVisibility(View.VISIBLE);
        }
        if (wakeBall) {
            floatingBall.wakeUp();
        }
        Log.i(Boot.TAG, "[overlay] panel_hidden");
    }

    public void togglePanel() {
        if (panelVisible) {
            showBall();
        } else {
            showPanel();
        }
    }

    private void detachViewsOnly() {
        cancelPendingNativeUpgrade();
        setPanelWindowFocusable(false);
        mainHandler.removeCallbacks(passthroughExitRunnable);
        mainHandler.removeCallbacks(delayedBoundsSyncRunnable);
        passthroughMode = false;
        floatingBall.pauseIdleRetract();
        floatingBall.setPassthroughMode(false);
        panel.onPanelHidden();
        try {
            if (windowManager != null) {
                if (ballWindowHost != null) {
                    windowManager.removeViewImmediate(ballWindowHost);
                }
                if (panelWindowHost != null) {
                    windowManager.removeViewImmediate(panelWindowHost);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            if (decorParent != null && decorContainer != null) {
                decorParent.removeView(decorContainer);
            }
        } catch (Throwable ignored) {
        }
        detachFromParent(floatingBall);
        floatingBall.setTranslationX(0f);
        floatingBall.setTranslationY(0f);
        detachFromParent(panel);

        windowManager = null;
        ballWindowHost = null;
        panelWindowHost = null;
        ballWindowLp = null;
        panelWindowLp = null;
        decorParent = null;
        decorContainer = null;
        attachedActivityRef = null;
        attached = false;
        panelVisible = false;
        hasWindowInsets = false;
        mountMode = MountMode.NONE;
    }

    public void detach() {
        detachViewsOnly();
        unregisterSystemListeners();
        startedActivities.clear();
        panel.destroy();
    }

    public static boolean canDrawSystemOverlays(Context ctx) {
        try {
            return Settings.canDrawOverlays(ctx);
        } catch (Throwable t) {
            return false;
        }
    }

    @SuppressWarnings("deprecation")
    private static int getSystemOverlayWindowType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    private static int getStatusBarHeightPx(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) {
                int px = ctx.getResources().getDimensionPixelSize(id);
                if (px > 0) {
                    return px;
                }
            }
        } catch (Throwable ignored) {
        }
        return UiStyle.dpInt(ctx, 28f);
    }

    private static int getNavigationBarHeightPx(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("navigation_bar_height", "dimen", "android");
            if (id > 0) {
                int px = ctx.getResources().getDimensionPixelSize(id);
                if (px > 0) {
                    return px;
                }
            }
        } catch (Throwable ignored) {
        }
        return UiStyle.dpInt(ctx, 24f);
    }

    private int[] getActivePanelBoundsPx() {
        if (panelWindowHost != null && panelWindowHost.getWidth() > 0 && panelWindowHost.getHeight() > 0) {
            return new int[]{panelWindowHost.getWidth(), panelWindowHost.getHeight()};
        }
        return getCurrentScreenSizePx();
    }

    private int[] getCurrentScreenSizePx() {
        // DECOR_VIEW / split-screen: prefer the actual attached host container bounds over physical display
        if (mountMode == MountMode.DECOR_VIEW) {
            if (decorContainer != null && decorContainer.getWidth() > 0 && decorContainer.getHeight() > 0) {
                return new int[]{decorContainer.getWidth(), decorContainer.getHeight()};
            }
            if (decorParent != null && decorParent.getWidth() > 0 && decorParent.getHeight() > 0) {
                return new int[]{decorParent.getWidth(), decorParent.getHeight()};
            }
            Activity act = attachedActivityRef != null ? attachedActivityRef.get() : null;
            if (act != null && act.getWindow() != null) {
                View d = act.getWindow().getDecorView();
                if (d != null && d.getWidth() > 0 && d.getHeight() > 0) {
                    return new int[]{d.getWidth(), d.getHeight()};
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        WindowManager actWm = act.getWindowManager();
                        if (actWm != null) {
                            Rect b = actWm.getCurrentWindowMetrics().getBounds();
                            if (b.width() > 0 && b.height() > 0) {
                                return new int[]{b.width(), b.height()};
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } else if (mountMode == MountMode.WINDOW_MANAGER_APP) {
            if (panelWindowHost != null && panelWindowHost.getWidth() > 0 && panelWindowHost.getHeight() > 0) {
                return new int[]{panelWindowHost.getWidth(), panelWindowHost.getHeight()};
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                WindowManager wm = windowManager != null
                        ? windowManager
                        : (WindowManager) context.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) {
                    WindowMetrics metrics = wm.getCurrentWindowMetrics();
                    Rect bounds = metrics.getBounds();
                    if (bounds.width() > 0 && bounds.height() > 0) {
                        return new int[]{bounds.width(), bounds.height()};
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        DisplayMetrics dm = getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    private DisplayMetrics getDisplayMetrics() {
        return context.getResources().getDisplayMetrics();
    }

    private static void detachFromParent(View view) {
        if (view.getParent() instanceof ViewGroup) {
            ((ViewGroup) view.getParent()).removeView(view);
        }
    }
}
