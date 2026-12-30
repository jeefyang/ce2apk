package com.ce2apk.custom;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Log.i("CE2APK", "[hello] MainActivity onCreate");
        TextView tv = new TextView(this);
        tv.setText("Hello CE2APK");
        setContentView(tv);
    }
}
