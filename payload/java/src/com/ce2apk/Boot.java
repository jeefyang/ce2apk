package com.ce2apk;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import java.io.FileInputStream;

import com.ce2apk.core.Native;
import com.ce2apk.ui.Overlay;

/**
 * 载荷的 Bootstrap（android:name 指向的类；或由动态合成的 DynBoot 静态委托调用）。
 *
 * 启动链（docs/03 §2）：
 *   attachBaseContext → beforeAttach() → System.loadLibrary("util") → JNI_OnLoad 打 [boot] so_loaded
 *   → super.attachBaseContext → afterAttach() → [boot] attach_return
 *   → onCreate → super.onCreate() → afterCreate(this) → [boot] application_created
 *   → 注册 ActivityLifecycleCallbacks → onActivityResumed → Overlay.attachToActivity → [overlay] mounted
 *
 * 注意：`so_loaded` 只能由 native 的 JNI_OnLoad 打（M0b 验收要求，不能用 Java 日志替代）。
 */
public class Boot extends Application {
    public static final String TAG = "CE2APK";

    private static volatile boolean nativeLoaded = false;

    /** UI 用来显示「native 是否就绪」 */
    public static boolean isNativeLoaded() {
        return nativeLoaded;
    }

    /** DynBoot / Boot.attachBaseContext 调用 super.attachBaseContext 之前执行 */
    public static void beforeAttach() {
        Log.i(TAG, "[boot] attach_enter");
        try {
            System.loadLibrary("util");
            nativeLoaded = true;
            Log.i(TAG, "[boot] so_requested");
        } catch (Throwable t) {
            Log.e(TAG, "[boot] so_load_failed: " + t);
        }
    }

    /** DynBoot / Boot.attachBaseContext 调用 super.attachBaseContext 之后执行 */
    public static void afterAttach() {
        Log.i(TAG, "[boot] attach_return");
    }

    /** DynBoot / Boot.onCreate 调用 super.onCreate 之后执行 */
    public static void afterCreate(Application app) {
        if (app == null) return;
        Log.i(TAG, "[boot] application_created");
        String proc = currentProcessName();
        boolean main = proc == null || proc.equals(app.getPackageName());
        Log.i(TAG, "[boot] proc=" + (proc == null ? "?" : proc) + " main=" + main);
        if (!main) {
            Log.i(TAG, "[boot] panel_skipped_secondary=" + proc);
            return;                      // F-204：次进程不挂面板
        }
        installOverlayLifecycle(app);
        if (nativeLoaded) {
            try {
                new Thread(Boot::nativeSmoke, "ce2apk-selftest").start();
            } catch (Throwable t) {
                Log.e(TAG, "[boot] selftest_start_failed", t);
            }
        }
    }

    @Override
    public void attachBaseContext(Context base) {
        beforeAttach();
        super.attachBaseContext(base);
        afterAttach();
    }

    /** 当前进程名（/proc/self/cmdline 第一段）；读不到返回 null */
    public static String currentProcessName() {
        try (FileInputStream in = new FileInputStream("/proc/self/cmdline")) {
            byte[] buf = new byte[256];
            int n = in.read(buf);
            if (n <= 0) return null;
            int len = 0;
            while (len < n && buf[len] != 0) len++;
            if (len == 0) return null;
            return new String(buf, 0, len, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        afterCreate(this);
    }

    private static void nativeSmoke() {
        try {
            int ping = Native.ping();
            String[] maps = Native.scannableMaps();
            int hits = Native.selfTest();
            Log.i(TAG, "[boot] jni_ping=" + ping + " scannable=" + (maps == null ? -1 : maps.length)
                       + " selftest=" + hits);
        } catch (Throwable t) {
            Log.e(TAG, "[boot] jni_fail: " + t);
        }
    }

    private static void installOverlayLifecycle(final Application app) {
        try {
            app.registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                private Overlay overlay;
                private Activity owner;

                @Override public void onActivityCreated(Activity a, Bundle s) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity activity) {
                    try {
                        if (overlay == null) {
                            Context appCtx = app.getApplicationContext();
                            overlay = new Overlay(appCtx != null ? appCtx : app);
                        }
                        if (overlay.getMountMode() == Overlay.MountMode.WINDOW_MANAGER_OVERLAY
                                && overlay.isAttached()) return;
                        if (owner != activity || !overlay.isAttached()) {
                            if (overlay.isAttached()) overlay.detach();
                            owner = null;
                            if (overlay.attachToActivity(activity)
                                    && overlay.getMountMode() != Overlay.MountMode.WINDOW_MANAGER_OVERLAY)
                                owner = activity;
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "[overlay] resume attach error: " + t.getMessage(), t);
                    }
                }
                @Override public void onActivityPaused(Activity a) {}
                @Override public void onActivityStopped(Activity a) {}
                @Override public void onActivitySaveInstanceState(Activity a, Bundle s) {}
                @Override public void onActivityDestroyed(Activity activity) {
                    try {
                        if (owner == activity && overlay != null
                                && overlay.getMountMode() != Overlay.MountMode.WINDOW_MANAGER_OVERLAY) {
                            overlay.detach();
                            overlay = null;
                            owner = null;
                        }
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "[boot] registerActivityLifecycleCallbacks failed: " + t.getMessage(), t);
        }
    }
}
