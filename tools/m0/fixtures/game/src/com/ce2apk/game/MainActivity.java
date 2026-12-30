package com.ce2apk.game;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.util.Log;
import android.view.Gravity;
import android.widget.TextView;

/**
 * 模拟测试用的「小游戏」：
 *   - gold 每 100ms +1（模拟每帧重算的数值）
 *   - hp 初始 1000，点一下屏幕 -10（模拟受伤）：用来测 搜索 → 改值 → 冻结
 * 界面上实时显示两个数，方便写值/冻结后肉眼确认。
 */
public class MainActivity extends Activity {
    static int gold = 100;
    static int hp = 1000;

    private TextView tv;
    private final Handler h = new Handler();
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            gold++;
            tv.setText("金币: " + gold + "\n生命: " + hp);
            h.postDelayed(this, 100);
        }
    };

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        tv = new TextView(this);
        tv.setTextSize(32);
        tv.setGravity(Gravity.CENTER);
        tv.setOnClickListener(new android.view.View.OnClickListener() {
            @Override public void onClick(android.view.View v) { hp -= 10; }   // 点一下屏幕 = 掉 10 血
        });
        setContentView(tv);
        Log.i("CE2APK-GAME", "[game] start gold=" + gold + " hp=" + hp);
        h.post(tick);
    }
}
