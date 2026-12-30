package com.ce2apk;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.Bundle;
import android.util.Log;

import com.ce2apk.ui.Overlay;

/**
 * Payload Bootstrap (Android library module copy).
 * Preserves Boot lifecycle log semantics (attach_enter / attach_return / application_created),
 * loads native library "ce2apk" with exception safety + so_loaded log,
 * and registers ActivityLifecycleCallbacks to mount the pure-code Overlay.
 */
public class Boot extends Application {

    public static final String TAG = "CE2APK";
    private static final String NATIVE_LIB_NAME = "ce2apk";

    private static volatile boolean nativeLoaded = false;
    private Overlay overlay;

    public static boolean isNativeLoaded() {
        return nativeLoaded;
    }

    public Overlay getOverlay() {
        return overlay;
    }

    @Override
    protected void attachBaseContext(Context base) {
        Log.i(TAG, "[boot] attach_enter");
        super.attachBaseContext(base);
        loadNativeLibrary();
        Log.i(TAG, "[boot] attach_return");
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.i(TAG, "[boot] application_created");
        installOverlayLifecycle();
    }

    private void loadNativeLibrary() {
        try {
            System.loadLibrary(NATIVE_LIB_NAME);
            nativeLoaded = true;
            Log.i(TAG, "[boot] so_loaded");
        } catch (Throwable t) {
            nativeLoaded = false;
            Log.e(TAG, "[boot] so_load_failed (" + NATIVE_LIB_NAME + "): " + t.getMessage(), t);
        }
    }

    private void installOverlayLifecycle() {
        try {
            registerActivityLifecycleCallbacks(new ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
                }

                @Override
                public void onActivityStarted(Activity activity) {
                }

                @Override
                public void onActivityResumed(Activity activity) {
                    try {
                        if (overlay == null) {
                            overlay = new Overlay(getApplicationContext());
                        }
                        overlay.attachToActivity(activity);
                    } catch (Throwable t) {
                        Log.e(Boot.TAG, "[overlay] resume attach error: " + t.getMessage(), t);
                    }
                }

                @Override
                public void onActivityPaused(Activity activity) {
                }

                @Override
                public void onActivityStopped(Activity activity) {
                }

                @Override
                public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(Activity activity) {
                    try {
                        if (overlay != null) {
                            overlay.onActivityDestroyed(activity);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable t) {
            Log.e(TAG, "[boot] registerActivityLifecycleCallbacks failed: " + t.getMessage(), t);
        }
    }
}
