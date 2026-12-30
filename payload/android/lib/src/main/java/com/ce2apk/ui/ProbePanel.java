package com.ce2apk.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.ce2apk.core.HexCodec;
import com.ce2apk.core.ProbeResult;

/**
 * Pure-code probe progress & result card (zero XML resources, zero AndroidX).
 * Displays:
 * - Active probe progress bar + elapsed time + cancel button
 * - Completed probe conclusion: ProbeResult.describe(), raw verdict, samples/changes/periodMs/elapsedMs,
 *   orig/sentinel values, prominent RESTORE_FAILED warning banner, and suggestedAction() one-click CTA.
 */
final class ProbePanel extends LinearLayout {

    interface Host {
        void onCancelProbeRequested();
        void onProbeActionRequested(String actionId, long addr, int type, ProbeResult result);
        void onDismissProbePanel();
    }

    private final Host host;

    private final TextView titleTv;
    private final TextView targetTv;
    private final TextView closeBtn;

    // Progress mode views
    private final LinearLayout progressSection;
    private final TextView progressTextTv;
    private final View progressFillView;
    private final View progressRemainView;
    private final TextView cancelBtn;

    // Result mode views
    private final LinearLayout resultSection;
    private final TextView restoreWarnBanner;
    private final TextView extraNoteTv;
    private final TextView describeTv;
    private final TextView verdictBadgeTv;
    private final TextView metricsTv;
    private final TextView valuesTv;
    private final LinearLayout actionBar;
    private final TextView primaryActionBtn;
    private final TextView secondaryCloseBtn;

    private long boundAddr = 0L;
    private int boundType = 0;
    private ProbeResult boundResult = null;
    private String boundActionId = "none";
    private boolean compactLandscape = false;

    ProbePanel(Context context, Host host) {
        super(context);
        this.host = host;

        setOrientation(VERTICAL);
        setClickable(true);
        setFocusable(false);
        setVisibility(GONE);

        int padH = UiStyle.dpInt(context, 9f);
        int padV = UiStyle.dpInt(context, 7f);
        setPadding(padH, padV, padH, padV);

        int gap4 = UiStyle.dpInt(context, 4f);
        int gap6 = UiStyle.dpInt(context, 6f);

        // Header: [Title] [Target addr (type)] [×]
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        titleTv = new TextView(context);
        titleTv.setText("探针");
        titleTv.setTextColor(UiStyle.PROBE_PURPLE);
        titleTv.setTypeface(null, Typeface.BOLD);
        titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        titleTv.setSingleLine(true);
        header.addView(titleTv, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        targetTv = new TextView(context);
        targetTv.setTextColor(UiStyle.TEXT_SECONDARY);
        targetTv.setTypeface(Typeface.MONOSPACE);
        targetTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        targetTv.setSingleLine(true);
        LayoutParams targetLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        targetLp.leftMargin = gap6;
        header.addView(targetTv, targetLp);

        closeBtn = UiStyle.makeButton(
                context, "×", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 13f, 5f
        );
        closeBtn.setMinWidth(UiStyle.dpInt(context, 44f));
        closeBtn.setMinHeight(UiStyle.dpInt(context, 44f));
        closeBtn.setPadding(UiStyle.dpInt(context, 10f), UiStyle.dpInt(context, 6f),
                UiStyle.dpInt(context, 10f), UiStyle.dpInt(context, 6f));
        closeBtn.setOnClickListener(v -> {
            hide();
            if (this.host != null) {
                this.host.onDismissProbePanel();
            }
        });
        LayoutParams closeLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        closeLp.leftMargin = gap4;
        header.addView(closeBtn, closeLp);

        // Progress section
        progressSection = new LinearLayout(context);
        progressSection.setOrientation(VERTICAL);
        LayoutParams progSecLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        progSecLp.topMargin = gap4;
        addView(progressSection, progSecLp);

        LinearLayout progTop = new LinearLayout(context);
        progTop.setOrientation(HORIZONTAL);
        progTop.setGravity(Gravity.CENTER_VERTICAL);
        progressSection.addView(progTop, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        progressTextTv = new TextView(context);
        progressTextTv.setTextColor(UiStyle.TEXT_PRIMARY);
        progressTextTv.setTypeface(Typeface.MONOSPACE);
        progressTextTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        progressTextTv.setSingleLine(true);
        progTop.addView(progressTextTv, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));

        cancelBtn = UiStyle.makeButton(
                context, "取消探测", UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED,
                UiStyle.DANGER, UiStyle.TEXT_PRIMARY, 11f, 5f
        );
        cancelBtn.setMinHeight(UiStyle.dpInt(context, 44f));
        cancelBtn.setPadding(UiStyle.dpInt(context, 10f), UiStyle.dpInt(context, 6f),
                UiStyle.dpInt(context, 10f), UiStyle.dpInt(context, 6f));
        cancelBtn.setOnClickListener(v -> {
            if (this.host != null) {
                this.host.onCancelProbeRequested();
            }
        });
        LayoutParams canLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        canLp.leftMargin = gap6;
        progTop.addView(cancelBtn, canLp);

        // Pure-code horizontal progress bar track
        LinearLayout barTrack = new LinearLayout(context);
        barTrack.setOrientation(HORIZONTAL);
        barTrack.setBackground(UiStyle.roundedRect(context, UiStyle.BG_INPUT, UiStyle.BORDER_SUBTLE, 0.8f, 3f));
        int barPad = UiStyle.dpInt(context, 1f);
        barTrack.setPadding(barPad, barPad, barPad, barPad);

        progressFillView = new View(context);
        progressFillView.setBackground(UiStyle.roundedRect(context, UiStyle.PROBE_PURPLE, 0, 0f, 2f));
        barTrack.addView(progressFillView, new LayoutParams(0, LayoutParams.MATCH_PARENT, 0.05f));

        progressRemainView = new View(context);
        barTrack.addView(progressRemainView, new LayoutParams(0, LayoutParams.MATCH_PARENT, 0.95f));

        LayoutParams trackLp = new LayoutParams(LayoutParams.MATCH_PARENT, UiStyle.dpInt(context, 8f));
        trackLp.topMargin = UiStyle.dpInt(context, 5f);
        progressSection.addView(barTrack, trackLp);

        // Result section
        resultSection = new LinearLayout(context);
        resultSection.setOrientation(VERTICAL);
        LayoutParams resSecLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        resSecLp.topMargin = gap4;
        addView(resultSection, resSecLp);

        // Prominent RESTORE_FAILED warning banner
        restoreWarnBanner = new TextView(context);
        restoreWarnBanner.setText("⚠ 警告：原值没恢复回去！请手动检查或改回原值");
        restoreWarnBanner.setTextColor(UiStyle.TEXT_PRIMARY);
        restoreWarnBanner.setTypeface(null, Typeface.BOLD);
        restoreWarnBanner.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        restoreWarnBanner.setBackground(UiStyle.roundedRect(context, UiStyle.DANGER_BG, UiStyle.DANGER, 1.5f, 5f));
        restoreWarnBanner.setPadding(UiStyle.dpInt(context, 8f), UiStyle.dpInt(context, 5f),
                UiStyle.dpInt(context, 8f), UiStyle.dpInt(context, 5f));
        restoreWarnBanner.setVisibility(GONE);
        LayoutParams warnLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        warnLp.bottomMargin = gap4;
        resultSection.addView(restoreWarnBanner, warnLp);

        // Optional informational note (e.g. frozen address was paused during probe and restored)
        extraNoteTv = new TextView(context);
        extraNoteTv.setTextColor(UiStyle.HEX_AMBER);
        extraNoteTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        extraNoteTv.setBackground(UiStyle.roundedRect(context, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER, 0.9f, 4f));
        extraNoteTv.setPadding(UiStyle.dpInt(context, 7f), UiStyle.dpInt(context, 4f),
                UiStyle.dpInt(context, 7f), UiStyle.dpInt(context, 4f));
        extraNoteTv.setVisibility(GONE);
        LayoutParams noteLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        noteLp.bottomMargin = gap4;
        resultSection.addView(extraNoteTv, noteLp);

        // Conclusion text (ProbeResult.describe())
        describeTv = new TextView(context);
        describeTv.setTextColor(UiStyle.TEXT_PRIMARY);
        describeTv.setTypeface(null, Typeface.BOLD);
        describeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        resultSection.addView(describeTv, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        // Verdict + metrics row
        LinearLayout metaRow = new LinearLayout(context);
        metaRow.setOrientation(HORIZONTAL);
        metaRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams metaLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        metaLp.topMargin = gap4;
        resultSection.addView(metaRow, metaLp);

        verdictBadgeTv = new TextView(context);
        verdictBadgeTv.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        verdictBadgeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        verdictBadgeTv.setSingleLine(true);
        verdictBadgeTv.setPadding(UiStyle.dpInt(context, 6f), UiStyle.dpInt(context, 2f),
                UiStyle.dpInt(context, 6f), UiStyle.dpInt(context, 2f));
        metaRow.addView(verdictBadgeTv, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        metricsTv = new TextView(context);
        metricsTv.setTextColor(UiStyle.TEXT_SECONDARY);
        metricsTv.setTypeface(Typeface.MONOSPACE);
        metricsTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        metricsTv.setSingleLine(true);
        LayoutParams mLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        mLp.leftMargin = gap6;
        metaRow.addView(metricsTv, mLp);

        // Orig / sentinel / restore detail line
        valuesTv = new TextView(context);
        valuesTv.setTextColor(UiStyle.TEXT_MUTED);
        valuesTv.setTypeface(Typeface.MONOSPACE);
        valuesTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        valuesTv.setSingleLine(true);
        LayoutParams vLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        vLp.topMargin = UiStyle.dpInt(context, 2f);
        resultSection.addView(valuesTv, vLp);

        // One-click follow-up action bar
        actionBar = new LinearLayout(context);
        actionBar.setOrientation(HORIZONTAL);
        actionBar.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams actLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        actLp.topMargin = gap6;
        resultSection.addView(actionBar, actLp);

        primaryActionBtn = UiStyle.makeButton(
                context, "知道了", UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED,
                UiStyle.ACCENT, UiStyle.TEXT_PRIMARY, 11.5f, 5f
        );
        primaryActionBtn.setTypeface(null, Typeface.BOLD);
        primaryActionBtn.setMinHeight(UiStyle.dpInt(context, 44f));
        primaryActionBtn.setOnClickListener(v -> {
            if (this.host != null && boundResult != null) {
                this.host.onProbeActionRequested(boundActionId, boundAddr, boundType, boundResult);
            } else {
                hide();
            }
        });
        actionBar.addView(primaryActionBtn, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.4f));

        secondaryCloseBtn = UiStyle.makeButton(
                context, "关闭", UiStyle.BG_SURFACE, UiStyle.BG_SURFACE_PRESSED,
                UiStyle.BORDER_SUBTLE, UiStyle.TEXT_SECONDARY, 11f, 5f
        );
        secondaryCloseBtn.setMinHeight(UiStyle.dpInt(context, 44f));
        secondaryCloseBtn.setOnClickListener(v -> {
            hide();
            if (this.host != null) {
                this.host.onDismissProbePanel();
            }
        });
        LayoutParams secLp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.7f);
        secLp.leftMargin = gap6;
        actionBar.addView(secondaryCloseBtn, secLp);
    }

    void showProgress(long addr, String typeName, int elapsedMs, int durationMs) {
        Context ctx = getContext();
        this.boundAddr = addr;
        this.boundResult = null;
        this.boundActionId = "none";

        setBackground(UiStyle.roundedRect(ctx, UiStyle.BG_PROBE_ROW, UiStyle.PROBE_PURPLE, 1.3f, 7f));
        titleTv.setText("探针采样中…");
        titleTv.setTextColor(UiStyle.PROBE_PURPLE);
        targetTv.setText(HexCodec.formatAddr(addr) + " (" + typeName + ")");
        closeBtn.setVisibility(GONE);

        progressSection.setVisibility(VISIBLE);
        resultSection.setVisibility(GONE);

        int safeDur = Math.max(1, durationMs);
        int clampedElapsed = Math.max(0, Math.min(elapsedMs, safeDur));
        int pct = Math.min(100, (clampedElapsed * 100) / safeDur);
        progressTextTv.setText("探测中… " + clampedElapsed + " / " + safeDur + " ms (" + pct + "%)");

        float fillWeight = Math.max(0.04f, Math.min(1.0f, clampedElapsed / (float) safeDur));
        float remWeight = Math.max(0.001f, 1.0f - fillWeight);
        LayoutParams fLp = (LayoutParams) progressFillView.getLayoutParams();
        fLp.weight = fillWeight;
        progressFillView.setLayoutParams(fLp);
        LayoutParams rLp = (LayoutParams) progressRemainView.getLayoutParams();
        rLp.weight = remWeight;
        progressRemainView.setLayoutParams(rLp);

        setVisibility(VISIBLE);
    }

    void showResult(
            long addr,
            int type,
            String typeName,
            ProbeResult result,
            String origDisp,
            String sentinelDisp,
            String restoredDisp,
            String extraNote
    ) {
        if (result == null) {
            hide();
            return;
        }
        Context ctx = getContext();
        this.boundAddr = addr;
        this.boundType = type;
        this.boundResult = result;
        boolean restoreFailed = ProbeResult.V_RESTORE_FAILED.equals(result.verdict) || !result.restoreOk;
        String action = result.suggestedAction();
        if (restoreFailed) {
            // Never suggest removing an address that failed to restore; let user write back orig or open Hex
            this.boundActionId = "restore_manual";
        } else {
            this.boundActionId = (action != null && !action.isEmpty()) ? action : "none";
        }

        int accentColor = verdictAccentColor(result.verdict, restoreFailed);
        int panelBg = restoreFailed ? UiStyle.DANGER_BG : UiStyle.BG_SURFACE;

        setBackground(UiStyle.roundedRect(ctx, panelBg, accentColor, restoreFailed ? 1.6f : 1.3f, 7f));
        titleTv.setText(restoreFailed ? "⚠ 探针异常" : "探针结论");
        titleTv.setTextColor(accentColor);
        targetTv.setText(HexCodec.formatAddr(addr) + " (" + typeName + ")");
        closeBtn.setVisibility(VISIBLE);

        progressSection.setVisibility(GONE);
        resultSection.setVisibility(VISIBLE);

        restoreWarnBanner.setVisibility(restoreFailed ? VISIBLE : GONE);
        if (extraNote != null && !extraNote.isEmpty()) {
            extraNoteTv.setText(extraNote);
            extraNoteTv.setVisibility(VISIBLE);
        } else {
            extraNoteTv.setVisibility(GONE);
        }

        describeTv.setText(result.describe());
        describeTv.setTextColor(restoreFailed ? UiStyle.TEXT_PRIMARY : accentColor);

        verdictBadgeTv.setText(result.verdict);
        verdictBadgeTv.setTextColor(accentColor);
        verdictBadgeTv.setBackground(UiStyle.roundedRect(
                ctx, verdictBadgeBg(result.verdict, restoreFailed), accentColor, 0.9f, 4f
        ));

        metricsTv.setText("samples=" + result.samples
                + " · changes=" + result.changes
                + " · period=" + result.periodMs + "ms");

        valuesTv.setText("orig=" + origDisp
                + " · sentinel=" + sentinelDisp
                + " · elapsed=" + result.elapsedMs + "ms"
                + " · restore=" + (result.restoreOk ? "ok" : "FAIL"));

        configureActionButtons(ctx, this.boundActionId, restoredDisp);
        setVisibility(VISIBLE);
    }

    private void configureActionButtons(Context ctx, String actionId, String restoredDisp) {
        if ("restore_manual".equals(actionId)) {
            primaryActionBtn.setText("手动写回原值 / 跳 Hex");
            primaryActionBtn.setTextColor(UiStyle.TEXT_PRIMARY);
            primaryActionBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1.1f, 5f
            ));
            secondaryCloseBtn.setVisibility(VISIBLE);
        } else if ("freeze".equals(actionId)) {
            primaryActionBtn.setText("❄ 一键冻结当前值");
            primaryActionBtn.setTextColor(UiStyle.HEX_AMBER);
            primaryActionBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.HEX_AMBER_BG, UiStyle.HEX_AMBER_PRESSED, UiStyle.HEX_AMBER, 1.1f, 5f
            ));
            secondaryCloseBtn.setVisibility(VISIBLE);
        } else if ("search_restored".equals(actionId)) {
            String suffix = (restoredDisp != null && !restoredDisp.isEmpty() && !"—".equals(restoredDisp))
                    ? " (" + restoredDisp + ")" : "";
            primaryActionBtn.setText("用恢复值再搜" + suffix);
            primaryActionBtn.setTextColor(UiStyle.TEXT_PRIMARY);
            primaryActionBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.ACCENT_BG, UiStyle.ACCENT_BG_PRESSED, UiStyle.ACCENT, 1.1f, 5f
            ));
            secondaryCloseBtn.setVisibility(VISIBLE);
        } else if ("remove".equals(actionId)) {
            primaryActionBtn.setText("从地址表移除");
            primaryActionBtn.setTextColor(UiStyle.TEXT_PRIMARY);
            primaryActionBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.DANGER_BG, UiStyle.DANGER_PRESSED, UiStyle.DANGER, 1.1f, 5f
            ));
            secondaryCloseBtn.setVisibility(VISIBLE);
        } else {
            primaryActionBtn.setText("知道了");
            primaryActionBtn.setTextColor(UiStyle.TEXT_PRIMARY);
            primaryActionBtn.setBackground(UiStyle.selectableRounded(
                    ctx, UiStyle.BG_KEY, UiStyle.BG_KEY_PRESSED, UiStyle.BORDER_SUBTLE, 1f, 5f
            ));
            secondaryCloseBtn.setVisibility(GONE);
        }
    }

    void setCompactLandscape(boolean compact) {
        if (this.compactLandscape == compact) {
            return;
        }
        this.compactLandscape = compact;
        Context ctx = getContext();
        int padH = UiStyle.dpInt(ctx, compact ? 7f : 9f);
        int padV = UiStyle.dpInt(ctx, compact ? 4f : 7f);
        setPadding(padH, padV, padH, padV);

        int btnH = UiStyle.dpInt(ctx, compact ? 34f : 44f);
        int closeW = UiStyle.dpInt(ctx, compact ? 34f : 44f);
        int btnPadV = UiStyle.dpInt(ctx, compact ? 3f : 6f);
        int btnPadH = UiStyle.dpInt(ctx, compact ? 8f : 10f);

        closeBtn.setMinWidth(closeW);
        closeBtn.setMinHeight(btnH);
        closeBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);

        cancelBtn.setMinHeight(btnH);
        cancelBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);

        primaryActionBtn.setMinHeight(btnH);
        primaryActionBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);

        secondaryCloseBtn.setMinHeight(btnH);
        secondaryCloseBtn.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);

        describeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 11.5f : 12.5f);
        LayoutParams actLp = (LayoutParams) actionBar.getLayoutParams();
        if (actLp != null) {
            actLp.topMargin = UiStyle.dpInt(ctx, compact ? 4f : 6f);
            actionBar.setLayoutParams(actLp);
        }
        requestLayout();
    }

    void hide() {
        setVisibility(GONE);
    }

    private static int verdictAccentColor(String verdict, boolean restoreFailed) {
        if (restoreFailed || ProbeResult.V_RESTORE_FAILED.equals(verdict)) {
            return UiStyle.DANGER;
        }
        if (ProbeResult.V_STABLE.equals(verdict)) {
            return UiStyle.SUCCESS;
        }
        if (ProbeResult.V_REFILL_PER_FRAME.equals(verdict) || ProbeResult.V_REFILL_PERIODIC.equals(verdict)) {
            return UiStyle.HEX_AMBER;
        }
        if (ProbeResult.V_REFILL_OTHER.equals(verdict)) {
            return UiStyle.ACCENT;
        }
        return UiStyle.TEXT_SECONDARY;
    }

    private static int verdictBadgeBg(String verdict, boolean restoreFailed) {
        if (restoreFailed || ProbeResult.V_RESTORE_FAILED.equals(verdict)) {
            return UiStyle.DANGER_BG;
        }
        if (ProbeResult.V_STABLE.equals(verdict)) {
            return UiStyle.SUCCESS_BG;
        }
        if (ProbeResult.V_REFILL_PER_FRAME.equals(verdict) || ProbeResult.V_REFILL_PERIODIC.equals(verdict)) {
            return UiStyle.HEX_AMBER_BG;
        }
        if (ProbeResult.V_REFILL_OTHER.equals(verdict)) {
            return UiStyle.ACCENT_BG;
        }
        return UiStyle.BG_INPUT;
    }
}
