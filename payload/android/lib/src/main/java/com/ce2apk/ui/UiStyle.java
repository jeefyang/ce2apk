package com.ce2apk.ui;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.TextView;

/**
 * Pure-code visual tokens and drawable builders (zero XML resources).
 */
final class UiStyle {
    static final int BG_SCRIM = 0x7006090F;
    static final int BG_PANEL = 0xEE12161F;
    static final int BG_HEADER = 0xFF171D29;
    static final int BG_SURFACE = 0xFF1D2433;
    static final int BG_SURFACE_PRESSED = 0xFF2B354B;
    static final int BG_INPUT = 0xFF0E131C;
    static final int BG_KEY = 0xFF232B3D;
    static final int BG_KEY_PRESSED = 0xFF35435E;
    static final int BG_KEY_DISABLED = 0xFF171C28;

    static final int BORDER_SUBTLE = 0xFF2E384D;
    static final int BORDER_ACTIVE = 0xFF38BDF8;

    static final int ACCENT = 0xFF38BDF8;
    static final int ACCENT_BG = 0xFF163347;
    static final int ACCENT_BG_PRESSED = 0xFF1F4B69;

    static final int HEX_AMBER = 0xFFF59E0B;
    static final int HEX_AMBER_BG = 0xFF3D2C0F;
    static final int HEX_AMBER_PRESSED = 0xFF5A4015;
    static final int BG_FROZEN_ROW = 0xFF261E10;

    static final int PROBE_PURPLE = 0xFFA78BFA;
    static final int PROBE_BG = 0xFF281E47;
    static final int PROBE_PRESSED = 0xFF3C2D6B;
    static final int BG_PROBE_ROW = 0xFF1F1A33;

    static final int SMALL_INT_HIGHLIGHT = 0xFF4ADE80;
    static final int STEP_HINT_CYAN = 0xFF22D3EE;
    static final int STEP_HINT_BG = 0xFF0E3340;

    static final int XOR_CYAN = 0xFF22D3EE;
    static final int XOR_BG = 0xFF0E3340;
    static final int XOR_PRESSED = 0xFF154A5C;

    static final int SCOPE_EMERALD = 0xFF34D399;
    static final int SCOPE_BG = 0xFF0F352B;
    static final int SCOPE_PRESSED = 0xFF174F40;

    static final int INSPECTOR_BG = 0xFF111824;

    static final int SUCCESS = 0xFF10B981;
    static final int SUCCESS_BG = 0xFF0F3D2E;
    static final int SUCCESS_PRESSED = 0xFF165B44;

    static final int DANGER = 0xFFEF4444;
    static final int DANGER_BG = 0xFF421A1F;
    static final int DANGER_PRESSED = 0xFF61252C;

    static final int TEXT_PRIMARY = 0xFFF1F5F9;
    static final int TEXT_SECONDARY = 0xFF94A3B8;
    static final int TEXT_MUTED = 0xFF64748B;
    static final int TEXT_DISABLED = 0xFF475569;
    static final int BORDER_DISABLED = 0xFF202736;

    private UiStyle() {
    }

    static float dp(Context ctx, float value) {
        return value * ctx.getResources().getDisplayMetrics().density;
    }

    static int dpInt(Context ctx, float value) {
        return Math.round(dp(ctx, value));
    }

    static GradientDrawable roundedRect(Context ctx, int fillColor, int strokeColor, float strokeDp, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fillColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0f && strokeColor != 0) {
            d.setStroke(Math.max(1, dpInt(ctx, strokeDp)), strokeColor);
        }
        return d;
    }

    static StateListDrawable selectableRounded(
            Context ctx,
            int normalColor,
            int pressedColor,
            int strokeColor,
            float strokeDp,
            float radiusDp
    ) {
        StateListDrawable sld = new StateListDrawable();
        sld.addState(
                new int[]{android.R.attr.state_pressed},
                roundedRect(ctx, pressedColor, strokeColor, strokeDp, radiusDp)
        );
        sld.addState(
                new int[0],
                roundedRect(ctx, normalColor, strokeColor, strokeDp, radiusDp)
        );
        return sld;
    }

    static TextView makeButton(
            Context ctx,
            String text,
            int bgColor,
            int pressedColor,
            int strokeColor,
            int textColor,
            float textSizeSp,
            float radiusDp
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setFocusable(false);
        tv.setBackground(selectableRounded(ctx, bgColor, pressedColor, strokeColor, 1f, radiusDp));
        int hPad = dpInt(ctx, 10);
        int vPad = dpInt(ctx, 6);
        tv.setPadding(hPad, vPad, hPad, vPad);
        return tv;
    }
}
