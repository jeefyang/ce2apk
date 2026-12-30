package com.ce2apk.custom;

import android.app.Application;
import android.util.Log;

public class MyApp extends Application {
    @Override public void onCreate() {
        super.onCreate();
        Log.i("CE2APK-CUSTOM", "[MyApp] onCreate 真的跑到了");
    }
}
