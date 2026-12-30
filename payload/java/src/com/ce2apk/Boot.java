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
 * 载荷的 Bootstrap（android:name 指向的类）。
 *
 * 启动链（docs/03 §2）：
 *   attachBaseContext → System.loadLibrary("util") → JNI_OnLoad 打 [boot] so_loaded
 *   → super.attachBaseContext → [boot] attach_return
 *   → onCreate → [boot] application_created → 注册 ActivityLifecycleCallbacks
 *   → onActivityResumed → Overlay.attachToActivity → [overlay] mounted
 *
 * 注意：`so_loaded` 只能由 native 的 JNI_OnLoad 打（M0b 验收要求，不能用 Java 日志替代）。
 */
public class Boot extends Application {
    public static final String TAG = "CE2APK";

    private Overlay overlay;
    private Activity owner;
    private static volatile boolean nativeLoaded = false;

    /** UI 用来显示「native 是否就绪」 */
    public static boolean isNativeLoaded() {
        return nativeLoaded;
    }

    @Override
    protected void attachBaseContext(Context base) {
        Log.i(TAG, "[boot] attach_enter");
        try {
            System.loadLibrary("util");
            nativeLoaded = true;
            Log.i(TAG, "[boot] so_requested");
        } catch (Throwable t) {
            Log.e(TAG, "[boot] so_load_failed: " + t);
        }
        super.attachBaseContext(base);
        Log.i(TAG, "[boot] attach_return");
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

    /**
     * F-204 多进程判定：Application 会在每个进程实例化一遍。
     * 只有「主进程」（进程名 == 包名）才挂面板；次进程只保留后台能力并打诊断日志。
     * 读不到进程名时保守当成主进程。
     */
    private boolean mainProcessOrUnknown() {
        String p = currentProcessName();
        return p == null || p.equals(getPackageName());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "[boot] application_created");
        String proc = currentProcessName();
        boolean main = proc == null || proc.equals(getPackageName());
        Log.i(TAG, "[boot] proc=" + (proc == null ? "?" : proc) + " main=" + main);
        if (!main) {
            Log.i(TAG, "[boot] panel_skipped_secondary=" + proc);
            return;                      // F-204：次进程不挂面板
        }
        installOverlayLifecycle();
        if (nativeLoaded) {
            try {
                new Thread(Boot::nativeSmoke, "ce2apk-selftest").start();
            } catch (Throwable t) {
                Log.e(TAG, "[boot] selftest_start_failed", t);
            }
        }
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

    private void installOverlayLifecycle() {
        try {
            registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                @Override public void onActivityCreated(Activity a, Bundle s) {}
                @Override public void onActivityStarted(Activity a) {}
                @Override public void onActivityResumed(Activity activity) {
                    try {
                        if (overlay == null) overlay = new Overlay(getApplicationContext());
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
