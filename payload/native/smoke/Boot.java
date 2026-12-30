package com.ce2apk;

import android.app.Application;
import android.content.Context;
import android.util.Log;
import android.system.Os;
import com.ce2apk.core.Native;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

// Standalone hello fixture only. Never packaged by the normal payload build.
public final class Boot extends Application {
    private static native boolean guardTest();
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }
    @Override protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        Log.i("CE2APK", "[boot] attach_enter");
        System.loadLibrary("util");
    }
    @Override public void onCreate() {
        super.onCreate();
        Log.i("CE2APK", "[boot] application_created");
        File file = new File(getCacheDir(), "ce2apk_snap.bin");
        String path = file.getPath();
        try {
            boolean installed = Native.sigGuard();
            Log.i("CE2APK", "[boot] m9_sigguard=" + installed);
            check(installed && guardTest());
            Log.i("CE2APK", "[boot] m9_guard_fault=ok");
            String probe = Native.il2cppProbe();
            Log.i("CE2APK", "[boot] m8_il2cpp=" + probe);
            check(probe.isEmpty());
            ByteBuffer buf = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
            buf.putInt(0, 0x1234567);
            long n = Native.scanFirst(Native.T_I32, 4, Native.M_EXACT, buf.getInt(0), 0);
            check(n > 0 && n < 100000);
            long[] before = Native.resultAddrs(0, (int)n);
            long saved = Native.snapshotSave(path);
            Native.clear();
            check(Native.resultCount() == 0);
            long loaded = Native.snapshotLoad(path);
            check(n == saved && n == loaded && Arrays.equals(before, Native.resultAddrs(0, (int)n)));
            buf.putInt(0, 0x1234568);
            long changed = Native.scanNext(Native.M_INC_BY, 1);
            check(changed > 0 && buf.getInt(0) == 0x1234568);
            try (RandomAccessFile f = new RandomAccessFile(file, "rw")) {
                for (int pos : new int[]{0,4,8,12}) {
                    f.seek(pos);
                    int old = f.readInt();
                    f.seek(pos);
                    f.writeInt(-1);
                    check(Native.snapshotLoad(path) == -1 && Native.resultCount() == changed);
                    f.seek(pos);
                    f.writeInt(old);
                }
                f.setLength(1);
                check(Native.snapshotLoad(path) == -1 && Native.resultCount() == changed);
                // Valid synthetic column with 4096 zero values and sorted addresses.
                f.setLength(0);
                ByteBuffer b = ByteBuffer.allocate(36864).order(ByteOrder.LITTLE_ENDIAN);
                b.putInt(0x53324543).putInt(1).putInt(2).putInt(4).putLong(0).putLong(4096);
                for (int i = 0; i < 4096; ++i) b.putLong(65536 + i * 4);
                f.write(b.array());
                f.setLength(69632);
            }
            check(Native.snapshotLoad(path) == 4096 && Native.snapshotSave(path) == 4096);
            long bytes = Os.stat(path).st_blocks * 512L;
            check(bytes < file.length() && Native.snapshotLoad(path) == 4096);
            Log.i("CE2APK", "[boot] m8_snap=" + n + "/" + saved + "/" + loaded
                + " inc=" + changed + " sparse=" + bytes + "/" + file.length() + " PASS");
        } catch (Throwable t) {
            Log.e("CE2APK", "M8 failed", t);
        } finally {
            Native.clear();
            file.delete();
        }
    }
}

