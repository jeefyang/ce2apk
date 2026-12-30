package com.ce2apk.patcher.app;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Pure-code visual tokens and view builders (zero XML resources).
 * Matches the dark slate/cyan palette used across ce2apk.
 */
public final class PatcherUiTheme {
    public static final int BG_WINDOW = 0xFF0B0F17;
    public static final int BG_HEADER = 0xFF131926;
    public static final int BG_CARD = 0xFF161D2B;
    public static final int BG_SURFACE = 0xFF1E2738;
    public static final int BG_SURFACE_PRESSED = 0xFF2B374E;
    public static final int BG_CODE = 0xFF0E131D;

    public static final int BORDER_SUBTLE = 0xFF2A3447;
    public static final int BORDER_ACTIVE = 0xFF38BDF8;

    public static final int ACCENT = 0xFF38BDF8;
    public static final int ACCENT_BG = 0xFF12324A;
    public static final int ACCENT_PRESSED = 0xFF1B4B6E;

    public static final int SUCCESS = 0xFF10B981;
    public static final int SUCCESS_BG = 0xFF0E3529;
    public static final int SUCCESS_PRESSED = 0xFF154F3D;

    public static final int WARN = 0xFFF59E0B;
    public static final int WARN_BG = 0xFF3B2A0E;
    public static final int WARN_PRESSED = 0xFF563D14;

    public static final int DANGER = 0xFFEF4444;
    public static final int DANGER_BG = 0xFF3D171C;
    public static final int DANGER_PRESSED = 0xFF5B2229;

    public static final int TEXT_PRIMARY = 0xFFF1F5F9;
    public static final int TEXT_SECONDARY = 0xFF94A3B8;
    public static final int TEXT_MUTED = 0xFF64748B;
    public static final int TEXT_DISABLED = 0xFF475569;

    private PatcherUiTheme() {}

    public static float dp(Context ctx, float value) {
        return value * ctx.getResources().getDisplayMetrics().density;
    }

    public static int dpInt(Context ctx, float value) {
        return Math.round(dp(ctx, value));
    }

    public static GradientDrawable roundedRect(
            Context ctx,
            int fillColor,
            int strokeColor,
            float strokeDp,
            float radiusDp
    ) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fillColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (strokeDp > 0f && strokeColor != 0) {
            d.setStroke(Math.max(1, dpInt(ctx, strokeDp)), strokeColor);
        }
        return d;
    }

    public static StateListDrawable selectableRounded(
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
                new int[]{-android.R.attr.state_enabled},
                roundedRect(ctx, BG_CODE, BORDER_SUBTLE, strokeDp, radiusDp)
        );
        sld.addState(
                new int[0],
                roundedRect(ctx, normalColor, strokeColor, strokeDp, radiusDp)
        );
        return sld;
    }

    public static TextView makeButton(
            Context ctx,
            String text,
            int bgColor,
            int pressedColor,
            int strokeColor,
            int textColor,
            float textSizeSp
    ) {
        TextView btn = new TextView(ctx);
        btn.setText(text);
        btn.setTextColor(textColor);
        btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setClickable(true);
        btn.setFocusable(true);
        btn.setMinHeight(dpInt(ctx, 44));
        btn.setBackground(selectableRounded(ctx, bgColor, pressedColor, strokeColor, 1f, 8f));
        int hPad = dpInt(ctx, 14);
        int vPad = dpInt(ctx, 10);
        btn.setPadding(hPad, vPad, hPad, vPad);
        return btn;
    }

    public static TextView makeBadge(Context ctx, String text, int textColor, int bgColor, int strokeColor) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setBackground(roundedRect(ctx, bgColor, strokeColor, 1f, 12f));
        tv.setPadding(dpInt(ctx, 9), dpInt(ctx, 4), dpInt(ctx, 9), dpInt(ctx, 4));
        return tv;
    }

    public static void styleBadge(Context ctx, TextView tv, String text, int textColor, int bgColor, int strokeColor) {
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setBackground(roundedRect(ctx, bgColor, strokeColor, 1f, 12f));
    }

    public static LinearLayout makeCard(Context ctx) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedRect(ctx, BG_CARD, BORDER_SUBTLE, 1f, 12f));
        int pad = dpInt(ctx, 14);
        card.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.bottomMargin = dpInt(ctx, 12);
        card.setLayoutParams(lp);
        return card;
    }

    public static TextView makeSectionTitle(Context ctx, String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(TEXT_PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    public static TextView makeLabel(Context ctx, String text, int color, float sizeSp) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        return tv;
    }
}
