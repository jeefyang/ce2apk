package com.ce2apk.patcher;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Insets;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.DisplayCutout;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewParent;
import android.view.Window;
import android.view.WindowInsets;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import com.ce2apk.patcher.app.ApkProvider;
import com.ce2apk.patcher.app.ErrorBridge;
import com.ce2apk.patcher.app.PatcherUiTheme;
import com.ce2apk.patcher.app.PayloadAssets;
import com.ce2apk.patcher.app.ShizukuInstaller;
import com.ce2apk.patcher.app.UpdateChecker;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import rikka.shizuku.Shizuku;

/**
 * M6 Android Patcher UI (100% pure-code Views, zero XML resources).
 *
 * Flow:
 *  1) SAF picker -> copy APK into cacheDir
 *  2) Patcher.inspect(inFile) -> show package/appName/minSdk/abis/injectable + red error advice
 *  3) Patcher.patch(inFile, outFile, payloadDex, payloadSos, keystoreFile, progress) -> progress + result
 *  4) Shizuku (F-115/F-116) install/launch/logcat + 4-stage self-check (F-801..F-804)
 */
public class MainActivity extends Activity {

    private static final int REQ_PICK_APK = 0x1001;
    private static final String TAG = "CE2APK-Patcher";
    private static final String CACHE_APK_PREFIX = "input_";
    private static final String CACHE_APK_SUFFIX = ".apk";

    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile boolean busy = false;

    private volatile File selectedApkFile;
    private volatile String selectedApkName;
    private volatile Patcher.Inspect lastInspect;
    private volatile File lastOutputApk;
    private volatile PayloadAssets.ResolvedPayload resolvedPayload;

    // Header views
    private TextView tvShizukuBadge;

    // Card 1: APK & Payload
    private TextView btnPickApk;
    private TextView btnInspect;
    private TextView tvSelectedApk;
    private TextView tvPayloadStatus;

    // Card 2: Inspect result
    private TextView tvInspectBadge;
    private TextView tvPkgVal;
    private TextView tvAppVal;
    private TextView tvMinSdkVal;
    private TextView tvAbiVal;
    private LinearLayout boxTamperWarn;
    private TextView tvTamperWarn;
    private LinearLayout boxInspectError;
    private TextView tvInspectErrorMsg;
    private TextView tvInspectErrorAdvice;

    // Card 3: Patch pipeline
    private TextView btnPatch;
    private ProgressBar progressBar;
    private TextView tvProgressStep;
    private LinearLayout boxPatchResult;
    private TextView tvPatchResultTitle;
    private TextView tvPatchResultBody;

    // Card 4: Shizuku & 4-stage self-check
    private TextView btnShizukuInstall;
    private TextView btnShizukuRefresh;
    private TextView tvShizukuDetail;
    private TextView tvStageStaticBadge;
    private TextView tvStageStaticDesc;
    private TextView tvStageInstallBadge;
    private TextView tvStageInstallDesc;
    private TextView tvStageLaunchBadge;
    private TextView tvStageLaunchDesc;
    private TextView tvStageFuncBadge;
    private TextView tvStageFuncDesc;
    private TextView tvConsoleLog;

    // Card 5: online update (GitHub Releases)
    private TextView tvUpdateBadge;
    private TextView tvUpdateStatus;
    private TextView tvUpdateNotes;
    private ProgressBar updateProgressBar;
    private TextView btnCheckUpdate;
    private TextView btnDownloadUpdate;
    private volatile boolean updateBusy = false;
    private volatile UpdateChecker.ReleaseInfo pendingUpdate;
    private volatile File downloadedUpdateApk;

    // Card 6: version history (CHANGELOG.json)
    private TextView tvVersionBadge;
    private TextView tvVersionSummary;
    private LinearLayout versionListBox;

    private final Shizuku.OnBinderReceivedListener binderReceivedListener =
            () -> runUiSafe(this::refreshShizukuStatus);
    private final Shizuku.OnBinderDeadListener binderDeadListener =
            () -> runUiSafe(this::refreshShizukuStatus);
    private final Shizuku.OnRequestPermissionResultListener permissionResultListener =
            (requestCode, grantResult) -> runUiSafe(() -> {
                if (requestCode == ShizukuInstaller.REQUEST_CODE_SHIZUKU) {
                    appendConsole(grantResult == PackageManager.PERMISSION_GRANTED
                            ? "[Shizuku] 权限已授予"
                            : "[Shizuku] 权限被拒绝");
                    refreshShizukuStatus();
                }
            });

    private void runUiSafe(Runnable action) {
        if (action == null || isFinishing() || isDestroyed()) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) {
                    action.run();
                }
            });
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        configureWindow();
        setContentView(buildRootView());
        registerShizukuListeners();
        refreshShizukuStatus();
        loadPayloadAsync(null);
        loadVersionHistoryAsync();
        checkUpdateAsync(false);
        handleLaunchIntent(getIntent());
    }

    private void handleLaunchIntent(Intent intent) {
        if (intent == null) return;
        String apkPath = intent.getStringExtra("apk_path");
        if (TextUtils.isEmpty(apkPath)) return;
        File f = new File(apkPath);
        if (!f.isFile() || !f.canRead()) {
            appendConsole("[启动参数] 无法读取 APK：" + apkPath);
            return;
        }
        selectedApkFile = f;
        selectedApkName = f.getName();
        lastInspect = null;
        lastOutputApk = null;
        tvSelectedApk.setTextColor(PatcherUiTheme.TEXT_PRIMARY);
        tvSelectedApk.setText("已选择：" + selectedApkName + "（" + formatSize(f.length()) + "）\n路径：" + f.getAbsolutePath());
        resetInspectAndPatchViews();
        appendConsole("[启动参数] 已载入 " + f.getAbsolutePath());
        if (intent.getBooleanExtra("auto_inspect", true)) {
            runInspect();
        }
    }

    @Override
    protected void onDestroy() {
        unregisterShizukuListeners();
        worker.shutdownNow();
        super.onDestroy();
    }

    private void configureWindow() {
        Window window = getWindow();
        if (window != null) {
            window.setStatusBarColor(PatcherUiTheme.BG_HEADER);
            window.setNavigationBarColor(PatcherUiTheme.BG_WINDOW);
        }
    }

    private View buildRootView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(PatcherUiTheme.BG_WINDOW);

        final int headerBaseHPad = PatcherUiTheme.dpInt(this, 16);
        final int headerBaseVPad = PatcherUiTheme.dpInt(this, 12);
        final View header = buildHeader(headerBaseHPad, headerBaseVPad);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        final int contentBasePad = PatcherUiTheme.dpInt(this, 14);
        final int contentBaseBottomPad = PatcherUiTheme.dpInt(this, 24);
        content.setPadding(contentBasePad, contentBasePad, contentBasePad, contentBaseBottomPad);

        content.addView(buildApkCard());
        content.addView(buildInspectCard());
        content.addView(buildPatchCard());
        content.addView(buildShizukuAndSelfCheckCard());
        content.addView(buildUpdateCard());
        content.addView(buildVersionCard());

        scroll.addView(content, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT
        ));
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
        ));

        // Android 15 (targetSdk 35) edge-to-edge WindowInsets: protect header & content from
        // status bar, navigation bar, and display cutout on all sides.
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            if (insets != null) {
                int inLeft;
                int inTop;
                int inRight;
                int inBottom;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Insets bars = insets.getInsets(
                            WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout()
                    );
                    inLeft = Math.max(0, bars.left);
                    inTop = Math.max(0, bars.top);
                    inRight = Math.max(0, bars.right);
                    inBottom = Math.max(0, bars.bottom);
                } else {
                    inLeft = Math.max(0, insets.getSystemWindowInsetLeft());
                    inTop = Math.max(0, insets.getSystemWindowInsetTop());
                    inRight = Math.max(0, insets.getSystemWindowInsetRight());
                    inBottom = Math.max(0, insets.getSystemWindowInsetBottom());
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        DisplayCutout cutout = insets.getDisplayCutout();
                        if (cutout != null) {
                            inLeft = Math.max(inLeft, cutout.getSafeInsetLeft());
                            inTop = Math.max(inTop, cutout.getSafeInsetTop());
                            inRight = Math.max(inRight, cutout.getSafeInsetRight());
                            inBottom = Math.max(inBottom, cutout.getSafeInsetBottom());
                        }
                    }
                }
                header.setPadding(
                        headerBaseHPad + inLeft,
                        headerBaseVPad + inTop,
                        headerBaseHPad + inRight,
                        headerBaseVPad
                );
                content.setPadding(
                        contentBasePad + inLeft,
                        contentBasePad,
                        contentBasePad + inRight,
                        contentBaseBottomPad + inBottom
                );
            }
            return insets;
        });
        root.post(root::requestApplyInsets);
        return root;
    }

    private View buildHeader(int hPad, int vPad) {
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(PatcherUiTheme.BG_HEADER);
        header.setPadding(hPad, vPad, hPad, vPad);

        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);

        TextView title = PatcherUiTheme.makeLabel(this, "CE2APK 注入打包器", PatcherUiTheme.TEXT_PRIMARY, 18f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView subtitle = PatcherUiTheme.makeLabel(this,
                "v" + currentVersionName() + " · M7 · 体检 / 反校验提示 / 注入 / 对齐签名 / Shizuku 自检",
                PatcherUiTheme.TEXT_SECONDARY, 11.5f);
        subtitle.setPadding(0, PatcherUiTheme.dpInt(this, 2), 0, 0);

        titleBox.addView(title);
        titleBox.addView(subtitle);

        header.addView(titleBox, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        tvShizukuBadge = PatcherUiTheme.makeBadge(
                this,
                "未连接 Shizuku",
                PatcherUiTheme.DANGER,
                PatcherUiTheme.DANGER_BG,
                PatcherUiTheme.DANGER
        );
        tvShizukuBadge.setMinHeight(PatcherUiTheme.dpInt(this, 44));
        tvShizukuBadge.setPadding(
                PatcherUiTheme.dpInt(this, 12),
                PatcherUiTheme.dpInt(this, 8),
                PatcherUiTheme.dpInt(this, 12),
                PatcherUiTheme.dpInt(this, 8)
        );
        tvShizukuBadge.setOnClickListener(v -> onShizukuRefreshOrRequest());
        header.addView(tvShizukuBadge);

        return header;
    }

    private View buildApkCard() {
        LinearLayout card = PatcherUiTheme.makeCard(this);
        card.addView(PatcherUiTheme.makeSectionTitle(this, "1. 选择目标 APK 与载荷"));

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.topMargin = PatcherUiTheme.dpInt(this, 10);

        btnPickApk = PatcherUiTheme.makeButton(
                this,
                "选择 APK",
                PatcherUiTheme.ACCENT_BG,
                PatcherUiTheme.ACCENT_PRESSED,
                PatcherUiTheme.ACCENT,
                PatcherUiTheme.TEXT_PRIMARY,
                13.5f
        );
        btnPickApk.setOnClickListener(v -> openApkPicker());

        btnInspect = PatcherUiTheme.makeButton(
                this,
                "体检",
                PatcherUiTheme.BG_SURFACE,
                PatcherUiTheme.BG_SURFACE_PRESSED,
                PatcherUiTheme.BORDER_SUBTLE,
                PatcherUiTheme.TEXT_PRIMARY,
                13.5f
        );
        btnInspect.setOnClickListener(v -> runInspect());

        LinearLayout.LayoutParams leftBtnLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f);
        leftBtnLp.rightMargin = PatcherUiTheme.dpInt(this, 8);
        LinearLayout.LayoutParams rightBtnLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);

        btnRow.addView(btnPickApk, leftBtnLp);
        btnRow.addView(btnInspect, rightBtnLp);
        card.addView(btnRow, rowLp);

        tvSelectedApk = PatcherUiTheme.makeLabel(
                this,
                "尚未选择 APK（点击“选择 APK”通过系统文件选择器选取 .apk）",
                PatcherUiTheme.TEXT_SECONDARY,
                12f
        );
        tvSelectedApk.setPadding(0, PatcherUiTheme.dpInt(this, 10), 0, 0);
        card.addView(tvSelectedApk);

        tvPayloadStatus = PatcherUiTheme.makeLabel(this, "正在检查载荷资源…", PatcherUiTheme.TEXT_MUTED, 11.5f);
        tvPayloadStatus.setPadding(0, PatcherUiTheme.dpInt(this, 6), 0, 0);
        card.addView(tvPayloadStatus);

        return card;
    }

    private View buildInspectCard() {
        LinearLayout card = PatcherUiTheme.makeCard(this);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(
                PatcherUiTheme.makeSectionTitle(this, "2. 体检结果（F-101..F-103）"),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        );
        tvInspectBadge = PatcherUiTheme.makeBadge(
                this,
                "待体检",
                PatcherUiTheme.TEXT_SECONDARY,
                PatcherUiTheme.BG_SURFACE,
                PatcherUiTheme.BORDER_SUBTLE
        );
        top.addView(tvInspectBadge);
        card.addView(top);

        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setBackground(PatcherUiTheme.roundedRect(this, PatcherUiTheme.BG_CODE, PatcherUiTheme.BORDER_SUBTLE, 1f, 8f));
        int gp = PatcherUiTheme.dpInt(this, 10);
        grid.setPadding(gp, gp, gp, gp);
        LinearLayout.LayoutParams gridLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        gridLp.topMargin = PatcherUiTheme.dpInt(this, 10);

        tvPkgVal = addKvRow(grid, "包名", "-");
        tvAppVal = addKvRow(grid, "Application", "-");
        tvMinSdkVal = addKvRow(grid, "minSdk", "-");
        tvAbiVal = addKvRow(grid, "ABIs", "-");
        card.addView(grid, gridLp);

        boxTamperWarn = new LinearLayout(this);
        boxTamperWarn.setOrientation(LinearLayout.VERTICAL);
        boxTamperWarn.setVisibility(View.GONE);
        boxTamperWarn.setBackground(PatcherUiTheme.roundedRect(
                this, PatcherUiTheme.WARN_BG, PatcherUiTheme.WARN, 1f, 8f));
        boxTamperWarn.setPadding(gp, gp, gp, gp);
        LinearLayout.LayoutParams tamperLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        tamperLp.topMargin = PatcherUiTheme.dpInt(this, 8);

        tvTamperWarn = PatcherUiTheme.makeLabel(this, "", PatcherUiTheme.WARN, 12.5f);
        tvTamperWarn.setTypeface(Typeface.DEFAULT_BOLD);
        boxTamperWarn.addView(tvTamperWarn);
        card.addView(boxTamperWarn, tamperLp);

        boxInspectError = new LinearLayout(this);
        boxInspectError.setOrientation(LinearLayout.VERTICAL);
        boxInspectError.setVisibility(View.GONE);
        boxInspectError.setBackground(PatcherUiTheme.roundedRect(
                this, PatcherUiTheme.DANGER_BG, PatcherUiTheme.DANGER, 1f, 8f));
        boxInspectError.setPadding(gp, gp, gp, gp);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        errLp.topMargin = PatcherUiTheme.dpInt(this, 10);

        tvInspectErrorMsg = PatcherUiTheme.makeLabel(this, "", PatcherUiTheme.DANGER, 13f);
        tvInspectErrorMsg.setTypeface(Typeface.DEFAULT_BOLD);
        tvInspectErrorAdvice = PatcherUiTheme.makeLabel(this, "", 0xFFFCA5A5, 12f);
        tvInspectErrorAdvice.setPadding(0, PatcherUiTheme.dpInt(this, 4), 0, 0);
        boxInspectError.addView(tvInspectErrorMsg);
        boxInspectError.addView(tvInspectErrorAdvice);
        card.addView(boxInspectError, errLp);

        return card;
    }

    private View buildPatchCard() {
        LinearLayout card = PatcherUiTheme.makeCard(this);
        card.addView(PatcherUiTheme.makeSectionTitle(this, "3. 注入打包（Patcher.patch）"));

        btnPatch = PatcherUiTheme.makeButton(
                this,
                "开始打包",
                PatcherUiTheme.SUCCESS_BG,
                PatcherUiTheme.SUCCESS_PRESSED,
                PatcherUiTheme.SUCCESS,
                PatcherUiTheme.TEXT_PRIMARY,
                14f
        );
        btnPatch.setOnClickListener(v -> runPatch());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        btnLp.topMargin = PatcherUiTheme.dpInt(this, 10);
        card.addView(btnPatch, btnLp);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        progressBar.setProgress(0);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                PatcherUiTheme.dpInt(this, 10)
        );
        pbLp.topMargin = PatcherUiTheme.dpInt(this, 12);
        card.addView(progressBar, pbLp);

        tvProgressStep = PatcherUiTheme.makeLabel(this, "等待开始打包", PatcherUiTheme.TEXT_SECONDARY, 12f);
        tvProgressStep.setPadding(0, PatcherUiTheme.dpInt(this, 6), 0, 0);
        card.addView(tvProgressStep);

        boxPatchResult = new LinearLayout(this);
        boxPatchResult.setOrientation(LinearLayout.VERTICAL);
        boxPatchResult.setVisibility(View.GONE);
        int pad = PatcherUiTheme.dpInt(this, 10);
        boxPatchResult.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams resLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        resLp.topMargin = PatcherUiTheme.dpInt(this, 10);

        tvPatchResultTitle = PatcherUiTheme.makeLabel(this, "", PatcherUiTheme.TEXT_PRIMARY, 13f);
        tvPatchResultTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvPatchResultBody = PatcherUiTheme.makeLabel(this, "", PatcherUiTheme.TEXT_SECONDARY, 12f);
        tvPatchResultBody.setPadding(0, PatcherUiTheme.dpInt(this, 4), 0, 0);
        boxPatchResult.addView(tvPatchResultTitle);
        boxPatchResult.addView(tvPatchResultBody);
        card.addView(boxPatchResult, resLp);

        return card;
    }

    private View buildShizukuAndSelfCheckCard() {
        LinearLayout card = PatcherUiTheme.makeCard(this);
        card.addView(PatcherUiTheme.makeSectionTitle(this, "4. Shizuku 安装与四级自检（F-115 / F-801）"));

        tvShizukuDetail = PatcherUiTheme.makeLabel(this, "正在检测 Shizuku 服务状态…", PatcherUiTheme.TEXT_SECONDARY, 12f);
        tvShizukuDetail.setPadding(0, PatcherUiTheme.dpInt(this, 6), 0, 0);
        card.addView(tvShizukuDetail);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.topMargin = PatcherUiTheme.dpInt(this, 10);

        btnShizukuInstall = PatcherUiTheme.makeButton(
                this,
                "Shizuku 安装并自检",
                PatcherUiTheme.ACCENT_BG,
                PatcherUiTheme.ACCENT_PRESSED,
                PatcherUiTheme.ACCENT,
                PatcherUiTheme.TEXT_PRIMARY,
                13f
        );
        btnShizukuInstall.setOnClickListener(v -> runShizukuInstallAndVerify());

        btnShizukuRefresh = PatcherUiTheme.makeButton(
                this,
                "刷新 / 授权",
                PatcherUiTheme.BG_SURFACE,
                PatcherUiTheme.BG_SURFACE_PRESSED,
                PatcherUiTheme.BORDER_SUBTLE,
                PatcherUiTheme.TEXT_PRIMARY,
                13f
        );
        btnShizukuRefresh.setOnClickListener(v -> onShizukuRefreshOrRequest());

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f);
        leftLp.rightMargin = PatcherUiTheme.dpInt(this, 8);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        btnRow.addView(btnShizukuInstall, leftLp);
        btnRow.addView(btnShizukuRefresh, rightLp);
        card.addView(btnRow, rowLp);

        LinearLayout stagesBox = new LinearLayout(this);
        stagesBox.setOrientation(LinearLayout.VERTICAL);
        stagesBox.setBackground(PatcherUiTheme.roundedRect(this, PatcherUiTheme.BG_CODE, PatcherUiTheme.BORDER_SUBTLE, 1f, 8f));
        int sp = PatcherUiTheme.dpInt(this, 10);
        stagesBox.setPadding(sp, sp, sp, sp);
        LinearLayout.LayoutParams stagesLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        stagesLp.topMargin = PatcherUiTheme.dpInt(this, 10);

        TextView[] s1 = addStageRow(stagesBox, "静态自检");
        tvStageStaticBadge = s1[0];
        tvStageStaticDesc = s1[1];

        TextView[] s2 = addStageRow(stagesBox, "安装自检");
        tvStageInstallBadge = s2[0];
        tvStageInstallDesc = s2[1];

        TextView[] s3 = addStageRow(stagesBox, "启动自检");
        tvStageLaunchBadge = s3[0];
        tvStageLaunchDesc = s3[1];

        TextView[] s4 = addStageRow(stagesBox, "功能自检");
        tvStageFuncBadge = s4[0];
        tvStageFuncDesc = s4[1];

        card.addView(stagesBox, stagesLp);

        tvConsoleLog = new TextView(this);
        tvConsoleLog.setTypeface(Typeface.MONOSPACE);
        tvConsoleLog.setTextColor(PatcherUiTheme.TEXT_SECONDARY);
        tvConsoleLog.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        tvConsoleLog.setText("[日志] 就绪。请选择 APK 开始体检与打包。");
        tvConsoleLog.setBackground(PatcherUiTheme.roundedRect(this, PatcherUiTheme.BG_CODE, PatcherUiTheme.BORDER_SUBTLE, 1f, 8f));
        tvConsoleLog.setPadding(sp, sp, sp, sp);
        LinearLayout.LayoutParams logLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        logLp.topMargin = PatcherUiTheme.dpInt(this, 10);
        card.addView(tvConsoleLog, logLp);

        return card;
    }

    private TextView addKvRow(LinearLayout parent, String key, String initValue) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, PatcherUiTheme.dpInt(this, 3), 0, PatcherUiTheme.dpInt(this, 3));

        TextView k = PatcherUiTheme.makeLabel(this, key, PatcherUiTheme.TEXT_MUTED, 12f);
        TextView v = PatcherUiTheme.makeLabel(this, initValue, PatcherUiTheme.TEXT_PRIMARY, 12f);
        v.setTypeface(Typeface.MONOSPACE);

        row.addView(k, new LinearLayout.LayoutParams(PatcherUiTheme.dpInt(this, 96), LinearLayout.LayoutParams.WRAP_CONTENT));
        row.addView(v, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        return v;
    }

    private TextView[] addStageRow(LinearLayout parent, String stageName) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, PatcherUiTheme.dpInt(this, 4), 0, PatcherUiTheme.dpInt(this, 4));

        TextView badge = PatcherUiTheme.makeBadge(
                this,
                "待执行",
                PatcherUiTheme.TEXT_MUTED,
                PatcherUiTheme.BG_SURFACE,
                PatcherUiTheme.BORDER_SUBTLE
        );
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                PatcherUiTheme.dpInt(this, 66),
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        badgeLp.rightMargin = PatcherUiTheme.dpInt(this, 8);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        TextView title = PatcherUiTheme.makeLabel(this, stageName, PatcherUiTheme.TEXT_PRIMARY, 12.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        TextView desc = PatcherUiTheme.makeLabel(this, "尚未执行", PatcherUiTheme.TEXT_MUTED, 11.5f);
        textCol.addView(title);
        textCol.addView(desc);

        row.addView(badge, badgeLp);
        row.addView(textCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        parent.addView(row);
        return new TextView[]{badge, desc};
    }

    private View buildVersionCard() {
        LinearLayout card = PatcherUiTheme.makeCard(this);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(
                PatcherUiTheme.makeSectionTitle(this, "6. 版本记录（更新日志）"),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        );
        tvVersionBadge = PatcherUiTheme.makeBadge(
                this,
                "v" + currentVersionName(),
                PatcherUiTheme.ACCENT,
                PatcherUiTheme.ACCENT_BG,
                PatcherUiTheme.ACCENT
        );
        top.addView(tvVersionBadge);
        card.addView(top);

        tvVersionSummary = PatcherUiTheme.makeLabel(this, "正在读取版本记录…", PatcherUiTheme.TEXT_SECONDARY, 12f);
        tvVersionSummary.setPadding(0, PatcherUiTheme.dpInt(this, 6), 0, 0);
        card.addView(tvVersionSummary);

        final int maxListHeightPx = PatcherUiTheme.dpInt(this, 260);
        ScrollView versionScroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
                int mode = MeasureSpec.getMode(heightMeasureSpec);
                int size = MeasureSpec.getSize(heightMeasureSpec);
                int clampedSpec = (mode == MeasureSpec.UNSPECIFIED)
                        ? MeasureSpec.makeMeasureSpec(maxListHeightPx, MeasureSpec.AT_MOST)
                        : MeasureSpec.makeMeasureSpec(Math.min(size, maxListHeightPx), MeasureSpec.AT_MOST);
                super.onMeasure(widthMeasureSpec, clampedSpec);
            }

            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                ViewParent parent = getParent();
                if (parent != null) {
                    int action = ev.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                        boolean canScroll = canScrollVertically(-1) || canScrollVertically(1);
                        parent.requestDisallowInterceptTouchEvent(canScroll);
                    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                        parent.requestDisallowInterceptTouchEvent(false);
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        versionScroll.setVerticalScrollBarEnabled(true);
        versionScroll.setScrollbarFadingEnabled(false);
        versionScroll.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        versionScroll.setNestedScrollingEnabled(true);

        versionListBox = new LinearLayout(this);
        versionListBox.setOrientation(LinearLayout.VERTICAL);
        versionListBox.setPadding(0, 0, PatcherUiTheme.dpInt(this, 6), 0);
        versionScroll.addView(versionListBox, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT,
                ScrollView.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        listLp.topMargin = PatcherUiTheme.dpInt(this, 8);
        card.addView(versionScroll, listLp);

        return card;
    }

    /** 当前安装包的 versionName（构建时由根目录 CHANGELOG.json 写入）。 */
    private String currentVersionName() {
        try {
            String v = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
            return TextUtils.isEmpty(v) ? "?" : v;
        } catch (Throwable t) {
            return "?";
        }
    }

    /** 后台读取 assets/changelog.json（由 CHANGELOG.json 在构建时同步），解析后按版本号倒序展示。 */
    private void loadVersionHistoryAsync() {
        boolean submitted = submitWorker(() -> {
            try (InputStream in = getAssets().open("changelog.json")) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bos.write(buf, 0, n);
                }
                final VersionHistory.Snapshot snap = VersionHistory.parse(new String(bos.toByteArray(), "UTF-8"));
                runUiSafe(() -> renderVersionHistory(snap));
            } catch (Throwable t) {
                runUiSafe(() -> renderVersionHistoryError(t));
            }
        }, "版本记录");
        if (!submitted) {
            renderVersionHistoryError(new IllegalStateException("后台任务已关闭"));
        }
    }

    private void renderVersionHistory(VersionHistory.Snapshot snap) {
        if (snap == null || versionListBox == null) {
            return;
        }
        final String installed = currentVersionName();
        PatcherUiTheme.styleBadge(this, tvVersionBadge, "v" + installed,
                PatcherUiTheme.ACCENT, PatcherUiTheme.ACCENT_BG, PatcherUiTheme.ACCENT);
        String summary = "共 " + snap.releases.size() + " 个版本 · 按版本号从新到旧排列 · 支持内部上下滚动";
        if (!snap.version.equals(installed)) {
            summary = summary + "\nCHANGELOG 最新版为 v" + snap.version + "，当前安装为 v" + installed;
        }
        tvVersionSummary.setTextColor(PatcherUiTheme.TEXT_SECONDARY);
        tvVersionSummary.setText(summary);

        versionListBox.removeAllViews();
        int pad = PatcherUiTheme.dpInt(this, 10);
        for (int i = 0; i < snap.releases.size(); i++) {
            VersionHistory.Release rel = snap.releases.get(i);
            boolean isCurrent = rel.version.equals(installed);

            if (i > 0) {
                View divider = new View(this);
                divider.setBackgroundColor(PatcherUiTheme.BORDER_SUBTLE);
                LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, PatcherUiTheme.dpInt(this, 1)));
                divLp.topMargin = PatcherUiTheme.dpInt(this, 8);
                divLp.bottomMargin = PatcherUiTheme.dpInt(this, 8);
                versionListBox.addView(divider, divLp);
            }

            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setBackground(PatcherUiTheme.roundedRect(
                    this, PatcherUiTheme.BG_CODE,
                    isCurrent ? PatcherUiTheme.ACCENT : PatcherUiTheme.BORDER_SUBTLE, 1f, 8f));
            item.setPadding(pad, pad, pad, pad);

            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView verBadge = PatcherUiTheme.makeBadge(
                    this,
                    "v" + rel.version + (isCurrent ? " · 当前" : ""),
                    isCurrent ? PatcherUiTheme.SUCCESS : PatcherUiTheme.ACCENT,
                    isCurrent ? PatcherUiTheme.SUCCESS_BG : PatcherUiTheme.ACCENT_BG,
                    isCurrent ? PatcherUiTheme.SUCCESS : PatcherUiTheme.ACCENT
            );
            head.addView(verBadge, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            if (!TextUtils.isEmpty(rel.date)) {
                TextView date = PatcherUiTheme.makeLabel(this, rel.date, PatcherUiTheme.TEXT_MUTED, 11.5f);
                date.setPadding(PatcherUiTheme.dpInt(this, 8), 0, 0, 0);
                head.addView(date, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }
            item.addView(head);

            if (!TextUtils.isEmpty(rel.title)) {
                TextView title = PatcherUiTheme.makeLabel(this, rel.title, PatcherUiTheme.TEXT_PRIMARY, 13f);
                title.setTypeface(Typeface.DEFAULT_BOLD);
                title.setPadding(0, PatcherUiTheme.dpInt(this, 6), 0, 0);
                item.addView(title);
            }

            for (String note : rel.notes) {
                TextView line = PatcherUiTheme.makeLabel(this, "• " + note, PatcherUiTheme.TEXT_SECONDARY, 12f);
                line.setLineSpacing(PatcherUiTheme.dp(this, 2f), 1f);
                line.setPadding(0, PatcherUiTheme.dpInt(this, 3), 0, 0);
                item.addView(line);
            }

            LinearLayout.LayoutParams itemLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            versionListBox.addView(item, itemLp);
        }
        appendConsole("[版本] 已加载 " + snap.releases.size() + " 条版本记录，当前 v" + installed);
    }

    private void renderVersionHistoryError(Throwable t) {
        if (tvVersionSummary == null) {
            return;
        }
        tvVersionSummary.setTextColor(PatcherUiTheme.DANGER);
        tvVersionSummary.setText("读取版本记录失败：" + (t == null ? "未知错误" : t.getMessage()));
        appendConsole("[版本] 读取失败：" + (t == null ? "" : t));
    }

    private View buildUpdateCard() {
        LinearLayout card = PatcherUiTheme.makeCard(this);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.addView(
                PatcherUiTheme.makeSectionTitle(this, "5. 在线更新（GitHub Releases）"),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        );
        tvUpdateBadge = PatcherUiTheme.makeBadge(
                this,
                "未检查",
                PatcherUiTheme.TEXT_SECONDARY,
                PatcherUiTheme.BG_SURFACE,
                PatcherUiTheme.BORDER_SUBTLE
        );
        top.addView(tvUpdateBadge);
        card.addView(top);

        tvUpdateStatus = PatcherUiTheme.makeLabel(this,
                "当前 v" + currentVersionName() + " · 自动检查 GitHub 最新 Release",
                PatcherUiTheme.TEXT_SECONDARY, 12f);
        tvUpdateStatus.setPadding(0, PatcherUiTheme.dpInt(this, 6), 0, 0);
        card.addView(tvUpdateStatus);

        updateProgressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        updateProgressBar.setMax(100);
        updateProgressBar.setProgress(0);
        updateProgressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                PatcherUiTheme.dpInt(this, 8)
        );
        pbLp.topMargin = PatcherUiTheme.dpInt(this, 8);
        card.addView(updateProgressBar, pbLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        rowLp.topMargin = PatcherUiTheme.dpInt(this, 10);

        btnCheckUpdate = PatcherUiTheme.makeButton(
                this,
                "检查更新",
                PatcherUiTheme.BG_SURFACE,
                PatcherUiTheme.BG_SURFACE_PRESSED,
                PatcherUiTheme.BORDER_SUBTLE,
                PatcherUiTheme.TEXT_PRIMARY,
                13.5f
        );
        btnCheckUpdate.setOnClickListener(v -> checkUpdateAsync(true));

        btnDownloadUpdate = PatcherUiTheme.makeButton(
                this,
                "下载并安装",
                PatcherUiTheme.ACCENT_BG,
                PatcherUiTheme.ACCENT_PRESSED,
                PatcherUiTheme.ACCENT,
                PatcherUiTheme.TEXT_PRIMARY,
                13.5f
        );
        btnDownloadUpdate.setVisibility(View.GONE);
        btnDownloadUpdate.setOnClickListener(v -> downloadAndInstallUpdate());

        LinearLayout.LayoutParams leftLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        leftLp.rightMargin = PatcherUiTheme.dpInt(this, 8);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.4f);
        btnRow.addView(btnCheckUpdate, leftLp);
        btnRow.addView(btnDownloadUpdate, rightLp);
        card.addView(btnRow, rowLp);

        tvUpdateNotes = PatcherUiTheme.makeLabel(this, "", PatcherUiTheme.TEXT_SECONDARY, 12f);
        tvUpdateNotes.setLineSpacing(PatcherUiTheme.dp(this, 2f), 1f);
        tvUpdateNotes.setBackground(PatcherUiTheme.roundedRect(
                this, PatcherUiTheme.BG_CODE, PatcherUiTheme.BORDER_SUBTLE, 1f, 8f));
        int np = PatcherUiTheme.dpInt(this, 10);
        tvUpdateNotes.setPadding(np, np, np, np);
        tvUpdateNotes.setVisibility(View.GONE);
        LinearLayout.LayoutParams notesLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        notesLp.topMargin = PatcherUiTheme.dpInt(this, 10);
        card.addView(tvUpdateNotes, notesLp);

        return card;
    }

    /** 检查 GitHub 最新 Release（manual=true 为手动点按钮，false 为启动自动检查）。 */
    private void checkUpdateAsync(boolean manual) {
        if (updateBusy) return;
        updateBusy = true;
        PatcherUiTheme.styleBadge(this, tvUpdateBadge, "检查中…",
                PatcherUiTheme.ACCENT, PatcherUiTheme.ACCENT_BG, PatcherUiTheme.ACCENT);
        tvUpdateStatus.setTextColor(PatcherUiTheme.TEXT_SECONDARY);
        tvUpdateStatus.setText("正在查询 GitHub 最新 Release…");
        btnCheckUpdate.setEnabled(false);
        btnDownloadUpdate.setEnabled(false);
        if (manual) {
            appendConsole("[更新] 检查 GitHub 最新 Release…");
        }
        boolean submitted = submitWorker(() -> {
            try {
                final String current = currentVersionName();
                final UpdateChecker.ReleaseInfo info = UpdateChecker.fetchLatest(current);
                pendingUpdate = info;
                runUiSafe(() -> renderUpdateInfo(info, current));
            } catch (Throwable t) {
                runUiSafe(() -> renderUpdateError(t));
            } finally {
                runUiSafe(() -> {
                    updateBusy = false;
                    btnCheckUpdate.setEnabled(true);
                    btnDownloadUpdate.setEnabled(true);
                });
            }
        }, "检查更新");
        if (!submitted) {
            updateBusy = false;
            btnCheckUpdate.setEnabled(true);
            btnDownloadUpdate.setEnabled(true);
            renderUpdateError(new IllegalStateException("后台任务已关闭"));
        }
    }

    private void renderUpdateInfo(UpdateChecker.ReleaseInfo info, String current) {
        if (info == null) {
            renderUpdateError(new IllegalStateException("空响应"));
            return;
        }
        if (info.updateAvailable) {
            PatcherUiTheme.styleBadge(this, tvUpdateBadge, "有新版本",
                    PatcherUiTheme.WARN, PatcherUiTheme.WARN_BG, PatcherUiTheme.WARN);
            String line = "发现新版本 v" + info.version + "（当前 v" + current + "）";
            if (!TextUtils.isEmpty(info.title)) {
                line = line + "\n" + info.title;
            }
            if (info.apkUrl.isEmpty()) {
                line = line + "\n该 Release 没有 Patcher APK 资产，可到 Release 页面手动下载";
                btnDownloadUpdate.setVisibility(View.GONE);
            } else {
                String sizeText = info.apkSize > 0 ? "（" + formatSize(info.apkSize) + "）" : "";
                btnDownloadUpdate.setText("下载并安装 v" + info.version + sizeText);
                btnDownloadUpdate.setVisibility(View.VISIBLE);
            }
            tvUpdateStatus.setTextColor(PatcherUiTheme.TEXT_PRIMARY);
            tvUpdateStatus.setText(line);

            if (!TextUtils.isEmpty(info.notes)) {
                String notes = info.notes.trim();
                if (notes.length() > 1200) {
                    notes = notes.substring(0, 1200) + "\n…（完整说明见 GitHub Release 页面）";
                }
                tvUpdateNotes.setText(notes);
                tvUpdateNotes.setVisibility(View.VISIBLE);
            } else {
                tvUpdateNotes.setVisibility(View.GONE);
            }
            appendConsole("[更新] 发现新版本 v" + info.version + "（当前 v" + current + "）"
                    + (info.apkName.isEmpty() ? "" : "，资产 " + info.apkName));
        } else {
            PatcherUiTheme.styleBadge(this, tvUpdateBadge, "已是最新",
                    PatcherUiTheme.SUCCESS, PatcherUiTheme.SUCCESS_BG, PatcherUiTheme.SUCCESS);
            tvUpdateStatus.setTextColor(PatcherUiTheme.TEXT_SECONDARY);
            tvUpdateStatus.setText("已是最新版本 v" + current + "（GitHub 最新 v" + info.version + "）");
            tvUpdateNotes.setVisibility(View.GONE);
            btnDownloadUpdate.setVisibility(View.GONE);
            appendConsole("[更新] 已是最新版本 v" + current);
        }
    }

    private void renderUpdateError(Throwable t) {
        PatcherUiTheme.styleBadge(this, tvUpdateBadge, "检查失败",
                PatcherUiTheme.DANGER, PatcherUiTheme.DANGER_BG, PatcherUiTheme.DANGER);
        tvUpdateStatus.setTextColor(PatcherUiTheme.DANGER);
        tvUpdateStatus.setText("检查更新失败：" + (t == null ? "未知错误" : t.getMessage())
                + "\n可点「检查更新」重试");
        tvUpdateNotes.setVisibility(View.GONE);
        btnDownloadUpdate.setVisibility(View.GONE);
        appendConsole("[更新] 检查失败：" + (t == null ? "" : t));
    }

    /** 从 GitHub Release 直接下载 APK，下完调起系统安装器安装。 */
    private void downloadAndInstallUpdate() {
        if (updateBusy) return;
        final UpdateChecker.ReleaseInfo info = pendingUpdate;
        if (info == null || info.apkUrl.isEmpty()) {
            tvUpdateStatus.setTextColor(PatcherUiTheme.DANGER);
            tvUpdateStatus.setText("没有可下载的更新包，请先检查更新");
            return;
        }
        updateBusy = true;
        btnCheckUpdate.setEnabled(false);
        btnDownloadUpdate.setEnabled(false);
        btnDownloadUpdate.setText("下载中…");
        updateProgressBar.setProgress(0);
        updateProgressBar.setVisibility(View.VISIBLE);
        tvUpdateStatus.setTextColor(PatcherUiTheme.TEXT_SECONDARY);
        tvUpdateStatus.setText("正在从 GitHub 下载 " + info.apkName + "…");
        appendConsole("[更新] 下载 " + info.apkUrl);

        String safeName = info.apkName.replaceAll("[^a-zA-Z0-9._-]", "_");
        if (!safeName.toLowerCase(Locale.US).endsWith(".apk")) {
            safeName = "CE2APK-Patcher-v" + info.version + ".apk";
        }
        final File destDir = ApkProvider.updatesDir(this);
        final File destFile = new File(destDir, safeName);

        boolean submitted = submitWorker(() -> {
            try {
                UpdateChecker.downloadApk(info, destFile, (read, total) -> {
                    final int pct = total > 0 ? (int) Math.min(100L, (read * 100L) / total) : -1;
                    runUiSafe(() -> {
                        if (pct >= 0) {
                            updateProgressBar.setProgress(pct);
                            tvUpdateStatus.setText("正在下载 " + info.apkName + "… " + pct + "%（"
                                    + formatSize(read) + " / " + formatSize(total) + "）");
                        } else {
                            tvUpdateStatus.setText("正在下载 " + info.apkName + "… " + formatSize(read));
                        }
                    });
                });
                downloadedUpdateApk = destFile;
                runUiSafe(() -> {
                    updateProgressBar.setProgress(100);
                    tvUpdateStatus.setTextColor(PatcherUiTheme.SUCCESS);
                    tvUpdateStatus.setText("下载完成（" + formatSize(destFile.length()) + "）："
                            + destFile.getName() + "\n" + destFile.getAbsolutePath());
                    appendConsole("[更新] 下载完成：" + destFile.getAbsolutePath());
                    installDownloadedApk(destFile);
                });
            } catch (Throwable t) {
                runUiSafe(() -> {
                    updateProgressBar.setVisibility(View.GONE);
                    tvUpdateStatus.setTextColor(PatcherUiTheme.DANGER);
                    tvUpdateStatus.setText("下载失败：" + t.getMessage() + "\n可点「下载并安装」重试");
                    appendConsole("[更新] 下载失败：" + t);
                });
            } finally {
                runUiSafe(() -> {
                    updateBusy = false;
                    btnCheckUpdate.setEnabled(true);
                    btnDownloadUpdate.setEnabled(true);
                    btnDownloadUpdate.setText("下载并安装 v" + info.version);
                });
            }
        }, "下载更新");
        if (!submitted) {
            updateBusy = false;
            btnCheckUpdate.setEnabled(true);
            btnDownloadUpdate.setEnabled(true);
            tvUpdateStatus.setText("后台任务已关闭，无法下载更新");
        }
    }

    /** 调起系统安装器安装已下载的 APK（content:// URI，经 ApkProvider 只读暴露）。 */
    private void installDownloadedApk(File apk) {
        if (apk == null || !apk.isFile()) {
            tvUpdateStatus.setTextColor(PatcherUiTheme.DANGER);
            tvUpdateStatus.setText("安装失败：更新包不存在");
            return;
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    && !getPackageManager().canRequestPackageInstalls()) {
                tvUpdateStatus.setTextColor(PatcherUiTheme.WARN);
                tvUpdateStatus.setText("需要允许「安装未知应用」：已打开系统设置，允许后回来再点「下载并安装」即可直接安装\n安装包位置："
                        + apk.getAbsolutePath());
                appendConsole("[更新] 未授权安装未知应用，跳转系统设置");
                Intent settings = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName()));
                startActivity(settings);
                return;
            }
            Uri uri = ApkProvider.uriFor(this, apk);
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.setDataAndType(uri, "application/vnd.android.package-archive");
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
            tvUpdateStatus.setTextColor(PatcherUiTheme.SUCCESS);
            tvUpdateStatus.setText("已调起系统安装器，请点「安装 / 更新」完成升级\n安装包：" + apk.getAbsolutePath());
            appendConsole("[更新] 已调起系统安装器：" + uri);
        } catch (Throwable t) {
            tvUpdateStatus.setTextColor(PatcherUiTheme.DANGER);
            tvUpdateStatus.setText("无法调起安装器：" + t.getMessage() + "\n请手动安装：" + apk.getAbsolutePath());
            appendConsole("[更新] 调起安装器失败：" + t);
        }
    }

    private void openApkPicker() {
        if (busy) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "application/vnd.android.package-archive",
                "application/octet-stream",
                "*/*"
        });
        try {
            startActivityForResult(intent, REQ_PICK_APK);
        } catch (Throwable t) {
            appendConsole("[SAF] 无法打开系统文件选择器：" + t.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_APK && resultCode == RESULT_OK && data != null && data.getData() != null) {
            copyPickedApkToCache(data.getData());
        }
    }

    private boolean submitWorker(Runnable task, String tag) {
        if (task == null || worker.isShutdown()) {
            Log.w(TAG, "[worker] rejected (" + tag + "): executor shut down");
            appendConsole("[" + tag + "] 后台任务已关闭，请重新打开页面");
            return false;
        }
        try {
            worker.execute(task);
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "[worker] execute failed (" + tag + "): " + t.getMessage());
            appendConsole("[" + tag + "] 提交后台任务失败：" + t.getMessage());
            return false;
        }
    }

    private void cleanupOldCachedApks(File keepFile) {
        File cacheDir = getCacheDir();
        if (cacheDir == null || !cacheDir.isDirectory()) {
            return;
        }
        File[] files = cacheDir.listFiles();
        if (files == null) {
            return;
        }
        String keepPath = keepFile != null ? keepFile.getAbsolutePath() : null;
        for (File f : files) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String name = f.getName();
            if (name.startsWith(CACHE_APK_PREFIX) && name.endsWith(CACHE_APK_SUFFIX)) {
                if (keepPath != null && keepPath.equals(f.getAbsolutePath())) {
                    continue;
                }
                if (!f.delete()) {
                    Log.w(TAG, "[cache] failed to delete old cached apk: " + f.getAbsolutePath());
                }
            }
        }
    }

    private void copyPickedApkToCache(Uri uri) {
        setBusy(true);
        tvSelectedApk.setText("正在复制所选 APK 到缓存目录…");
        boolean submitted = submitWorker(() -> {
            try {
                String displayName = queryDisplayName(uri);
                if (TextUtils.isEmpty(displayName)) {
                    displayName = "target.apk";
                }
                String safeName = displayName.replaceAll("[^a-zA-Z0-9._-]", "_");
                if (!safeName.toLowerCase(Locale.US).endsWith(CACHE_APK_SUFFIX)) {
                    safeName = safeName + CACHE_APK_SUFFIX;
                }
                File dst = new File(getCacheDir(), CACHE_APK_PREFIX + safeName);
                // Clean up historical SAF cache APKs before copying the newly selected APK
                cleanupOldCachedApks(dst);
                try (InputStream in = getContentResolver().openInputStream(uri);
                     FileOutputStream out = new FileOutputStream(dst)) {
                    if (in == null) {
                        throw new IllegalStateException("无法打开所选文件流");
                    }
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (Thread.currentThread().isInterrupted()) {
                            throw new InterruptedException("复制已中止");
                        }
                        out.write(buf, 0, n);
                    }
                }
                selectedApkFile = dst;
                selectedApkName = displayName;
                lastInspect = null;
                lastOutputApk = null;
                final String finalDisplayName = displayName;

                runUiSafe(() -> {
                    tvSelectedApk.setTextColor(PatcherUiTheme.TEXT_PRIMARY);
                    tvSelectedApk.setText("已选择：" + finalDisplayName + "（" + formatSize(dst.length()) + "）\n缓存路径：" + dst.getAbsolutePath());
                    resetInspectAndPatchViews();
                    appendConsole("[SAF] 已复制 " + finalDisplayName + " -> " + dst.getAbsolutePath());
                });
            } catch (Throwable t) {
                runUiSafe(() -> {
                    tvSelectedApk.setTextColor(PatcherUiTheme.DANGER);
                    tvSelectedApk.setText("读取 APK 失败：" + t.getMessage());
                    appendConsole("[SAF] 复制失败：" + t.getMessage());
                });
            } finally {
                runUiSafe(() -> setBusy(false));
            }
        }, "SAF");
        if (!submitted) {
            setBusy(false);
        }
    }

    private void runInspect() {
        if (busy) return;
        final File target = selectedApkFile;
        if (target == null || !target.isFile()) {
            showInspectError(PatcherErrors.ERR_NOT_APK, "请先点击“选择 APK”选取一个安装包", "通过 SAF 选择单体 APK 后再执行体检");
            return;
        }
        setBusy(true);
        PatcherUiTheme.styleBadge(this, tvInspectBadge, "体检中…", PatcherUiTheme.ACCENT, PatcherUiTheme.ACCENT_BG, PatcherUiTheme.ACCENT);
        boxTamperWarn.setVisibility(View.GONE);
        boxInspectError.setVisibility(View.GONE);
        appendConsole("[体检] Patcher.inspect(" + target.getName() + ")");

        boolean submitted = submitWorker(() -> {
            try {
                // Run TamperScan independently in background so anti-tamper hint is shown even if Patcher.inspect fails
                final String tamperSummary = scanApkTamperInBackground(target);
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
                try {
                    Patcher.Inspect base = Patcher.inspect(target);
                    PayloadAssets.ResolvedPayload payload = PayloadAssets.resolve(MainActivity.this, base != null ? base.abis : null);
                    resolvedPayload = payload;
                    Patcher.Inspect res = base;
                    String extraReason = null;
                    // 多 ABI 体检：把解出的全部 libscan-*.so 交给 core，让 libutil.so 的 ABI 覆盖校验说话
                    if (base != null && payload.ready && payload.soFiles != null && !payload.soFiles.isEmpty()) {
                        appendConsole("[体检] 载荷 ABI=" + payload.abiCount() + " 个，执行多 ABI 体检");
                        Patcher.Inspect withSo = Patcher.inspect(target, payload.soFiles);
                        if (base.injectable) {
                            res = withSo;
                        } else if (withSo != null && !withSo.injectable && withSo.code != null && !withSo.code.equals(base.code)) {
                            extraReason = "[" + withSo.code + "] " + ErrorBridge.safeMessage(withSo.code);
                        }
                    }
                    lastInspect = res;
                    final Patcher.Inspect finalRes = res;
                    final String finalExtraReason = extraReason;

                    runUiSafe(() -> {
                        applyPayloadUi(payload);
                        renderInspectResult(finalRes, finalExtraReason);
                        renderTamperHint(tamperSummary);
                    });
                } catch (UnsupportedOperationException uoe) {
                    runUiSafe(() -> {
                        showInspectError("UNIMPLEMENTED", "核心流水线 Patcher.inspect 尚未实现：" + uoe.getMessage(),
                                "等待 patcher/core 完成实现后重新打包即可直接使用");
                        renderTamperHint(tamperSummary);
                        appendConsole("[体检] Stub: " + uoe.getMessage());
                    });
                } catch (Throwable t) {
                    runUiSafe(() -> {
                        showInspectError(PatcherErrors.ERR_IO,
                                "体检异常：" + t.getClass().getSimpleName() + ": " + t.getMessage(),
                                ErrorBridge.safeAdvice(PatcherErrors.ERR_IO));
                        renderTamperHint(tamperSummary);
                        appendConsole("[体检] 异常：" + t);
                    });
                }
            } finally {
                runUiSafe(() -> setBusy(false));
            }
        }, "体检");
        if (!submitted) {
            setBusy(false);
        }
    }

    /**
     * Background anti-tamper fingerprint scan across classes*.dex (F-901: hint only, never patches).
     */
    private String scanApkTamperInBackground(File apkFile) {
        if (apkFile == null || !apkFile.isFile()) {
            return "";
        }
        try (ZipFile zip = new ZipFile(apkFile)) {
            Map<String, TamperScan.Hit> merged = new LinkedHashMap<>();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            byte[] buf = new byte[32768];
            while (entries.hasMoreElements()) {
                if (Thread.currentThread().isInterrupted()) {
                    return "";
                }
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name == null || !name.matches("classes[0-9]*\\.dex")) {
                    continue;
                }
                byte[] dexBytes = readZipEntryBytes(zip, entry, buf);
                if (dexBytes == null || dexBytes.length == 0) {
                    continue;
                }
                TamperScan.Hit[] hits = TamperScan.scan(dexBytes);
                if (hits != null) {
                    for (TamperScan.Hit h : hits) {
                        if (h == null || h.kind == null || h.keyword == null || h.count <= 0) {
                            continue;
                        }
                        String key = h.kind + "\0" + h.keyword;
                        TamperScan.Hit prev = merged.get(key);
                        if (prev == null) {
                            merged.put(key, h);
                        } else {
                            merged.put(key, new TamperScan.Hit(h.kind, h.keyword, prev.count + h.count));
                        }
                    }
                }
            }
            if (merged.isEmpty()) {
                return "";
            }
            List<TamperScan.Hit> sorted = new ArrayList<>(merged.values());
            Collections.sort(sorted, new Comparator<TamperScan.Hit>() {
                @Override
                public int compare(TamperScan.Hit a, TamperScan.Hit b) {
                    if (a.count != b.count) return Integer.compare(b.count, a.count);
                    return a.keyword.compareTo(b.keyword);
                }
            });
            String summary = TamperScan.summary(sorted.toArray(new TamperScan.Hit[0]));
            return summary == null ? "" : summary.trim();
        } catch (UnsupportedOperationException uoe) {
            appendConsole("[反校验] TamperScan 尚未实现（Stub）");
            return "";
        } catch (Throwable t) {
            appendConsole("[反校验] 扫描失败：" + t.getMessage());
            return "";
        }
    }

    /**
     * Reads a ZipEntry into a single exact-sized byte[] when its uncompressed size is known,
     * avoiding ByteArrayOutputStream.toByteArray()'s 2x peak memory spike on large dex files.
     */
    private static byte[] readZipEntryBytes(ZipFile zip, ZipEntry entry, byte[] scratch) throws Exception {
        long knownSize = entry.getSize();
        try (InputStream in = zip.getInputStream(entry)) {
            if (knownSize > 0L && knownSize <= 32L * 1024L * 1024L) {
                int expected = (int) knownSize;
                byte[] out = new byte[expected];
                int pos = 0;
                while (pos < expected) {
                    if (Thread.currentThread().isInterrupted()) {
                        return null;
                    }
                    int n = in.read(out, pos, expected - pos);
                    if (n < 0) {
                        break;
                    }
                    pos += n;
                }
                if (pos == expected && in.read() < 0) {
                    return out;
                }
                ByteArrayOutputStream bos = new ByteArrayOutputStream(Math.max(pos + 4096, 65536));
                bos.write(out, 0, pos);
                int n;
                while ((n = in.read(scratch)) > 0) {
                    if (Thread.currentThread().isInterrupted()) {
                        return null;
                    }
                    bos.write(scratch, 0, n);
                }
                return bos.toByteArray();
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream(65536);
            int n;
            while ((n = in.read(scratch)) > 0) {
                if (Thread.currentThread().isInterrupted()) {
                    return null;
                }
                bos.write(scratch, 0, n);
            }
            return bos.toByteArray();
        }
    }

    private void renderTamperHint(String tamperSummary) {
        if (!TextUtils.isEmpty(tamperSummary)) {
            String msg = "疑似有反校验：" + tamperSummary + "（仅提示，不会自动 patch）";
            tvTamperWarn.setText(msg);
            boxTamperWarn.setVisibility(View.VISIBLE);
            appendConsole("[反校验] " + msg);
        } else {
            boxTamperWarn.setVisibility(View.GONE);
        }
    }

    /**
     * android:name="android.app.Application" 就是系统默认 Application，不等于“自定义 Application”：
     * 这种情况打包时用静态 Boot，不合成 DynBoot，UI 也不得误标。
     */
    private static boolean isSystemApplication(String appName) {
        return "android.app.Application".equals(appName);
    }

    private void renderInspectResult(Patcher.Inspect res, String extraReason) {
        if (res == null) {
            showInspectError(PatcherErrors.ERR_IO, "Patcher.inspect 返回 null", "检查 core 实现");
            return;
        }
        tvPkgVal.setText(TextUtils.isEmpty(res.packageName) ? "未知" : res.packageName);
        if (TextUtils.isEmpty(res.appName)) {
            tvAppVal.setText("默认（无 android:name）");
        } else if (isSystemApplication(res.appName)) {
            tvAppVal.setText("默认（android:name=\"android.app.Application\"，用静态 Boot）");
        } else {
            // 自定义 Application 不再需要特定的动态 payload.dex：打包时会自动合成 com.ce2apk.DynBoot，
            // 遇 final 类还会同步去掉 dex 里的 ACC_FINAL 标志位。
            String note = res.finalApplication
                    ? "（final，打包时自动去 final + 合成 DynBoot）"
                    : "（打包时自动合成 DynBoot）";
            tvAppVal.setText(res.appName + note);
        }
        tvMinSdkVal.setText(res.minSdk > 0 ? String.valueOf(res.minSdk) : "未知");
        if (res.abis == null || res.abis.length == 0) {
            tvAbiVal.setText("无 native 库（纯 Java）");
        } else {
            tvAbiVal.setText(TextUtils.join(", ", res.abis));
        }

        if (res.injectable) {
            PatcherUiTheme.styleBadge(this, tvInspectBadge, "可注入", PatcherUiTheme.SUCCESS, PatcherUiTheme.SUCCESS_BG, PatcherUiTheme.SUCCESS);
            boxInspectError.setVisibility(View.GONE);
            appendConsole("[体检] 可注入 pkg=" + res.packageName + " minSdk=" + res.minSdk);
            if (!TextUtils.isEmpty(res.appName) && !isSystemApplication(res.appName)) {
                appendConsole("[体检] 自定义 Application(" + res.appName + ")"
                        + (res.finalApplication ? " 为 final 类，打包时自动去 final" : "")
                        + "；打包时自动合成 com.ce2apk.DynBoot 并改写 android:name");
            }
            PayloadAssets.ResolvedPayload curPayload = resolvedPayload;
            if (curPayload != null && curPayload.ready) {
                appendConsole("[体检] 载荷：" + curPayload.abiCount() + " ABI so + "
                        + (curPayload.hasKeystore() ? "签名密钥" : "缺签名密钥"));
            }
        } else {
            String msg = !TextUtils.isEmpty(res.message) ? res.message : ErrorBridge.safeMessage(res.code);
            String adv = !TextUtils.isEmpty(res.advice) ? res.advice : ErrorBridge.safeAdvice(res.code);
            if (!TextUtils.isEmpty(extraReason)) {
                msg = msg + "；另：" + extraReason;
            }
            showInspectError(res.code, msg, adv);
            appendConsole("[体检] 不可注入 code=" + res.code + " msg=" + msg);
        }
    }

    private void showInspectError(String code, String message, String advice) {
        PatcherUiTheme.styleBadge(this, tvInspectBadge, "不可注入", PatcherUiTheme.DANGER, PatcherUiTheme.DANGER_BG, PatcherUiTheme.DANGER);
        boxInspectError.setVisibility(View.VISIBLE);
        tvInspectErrorMsg.setText("[" + (code == null ? "ERR" : code) + "] " + message);
        tvInspectErrorAdvice.setText("建议：" + advice);
    }

    /** 外部载荷覆盖目录（/sdcard/Android/data/&lt;pkg&gt;/files/payload/），用于失败提示。 */
    private String describeOverrideDir() {
        File ext = getExternalFilesDir("payload");
        return (ext != null ? ext : new File(getFilesDir(), "payload")).getAbsolutePath();
    }

    private void runPatch() {
        if (busy) return;
        if (selectedApkFile == null || !selectedApkFile.isFile()) {
            showPatchFailure(PatcherErrors.ERR_NOT_APK,
                    ErrorBridge.safeMessage(PatcherErrors.ERR_NOT_APK),
                    "请先点击“选择 APK”选取要注入的目标包");
            return;
        }
        setBusy(true);
        progressBar.setProgress(0);
        tvProgressStep.setText("准备载荷与输出路径…");
        boxPatchResult.setVisibility(View.GONE);
        resetSelfCheckStages();

        final File inFile = selectedApkFile;
        final Patcher.Inspect curInspect = lastInspect;
        final String[] targetAbis = curInspect != null ? curInspect.abis : null;

        boolean submitted = submitWorker(() -> {
            try {
                PayloadAssets.ResolvedPayload payload = PayloadAssets.resolve(MainActivity.this, targetAbis);
                resolvedPayload = payload;
                runUiSafe(() -> applyPayloadUi(payload));

                if (!payload.ready) {
                    runUiSafe(() -> showPatchFailure(PatcherErrors.ERR_NO_PAYLOAD,
                            payload.statusText + "（" + ErrorBridge.safeMessage(PatcherErrors.ERR_NO_PAYLOAD) + "）",
                            ErrorBridge.safeAdvice(PatcherErrors.ERR_NO_PAYLOAD)));
                    return;
                }
                if (payload.soFiles == null || payload.soFiles.isEmpty()) {
                    runUiSafe(() -> showPatchFailure(PatcherErrors.ERR_NO_PAYLOAD,
                            "载荷里没有任何 libscan-*.so（需要至少一个可用的 ABI 原生库）",
                            ErrorBridge.safeAdvice(PatcherErrors.ERR_NO_PAYLOAD)));
                    return;
                }
                if (payload.keystoreFile == null || !payload.keystoreFile.isFile() || payload.keystoreFile.length() <= 0) {
                    runUiSafe(() -> showPatchFailure(PatcherErrors.ERR_SIGN_FAILED,
                            "缺少签名密钥 " + PayloadAssets.KEYSTORE_NAME
                                    + "（应位于 APK 内 " + PayloadAssets.ASSET_DIR + "/" + PayloadAssets.KEYSTORE_NAME + "）",
                            "重新构建/安装本工具；或把 " + PayloadAssets.KEYSTORE_NAME
                                    + " 放到外部覆盖目录 " + describeOverrideDir()));
                    return;
                }

                File outDir = getExternalFilesDir("out");
                if (outDir == null) {
                    outDir = new File(getFilesDir(), "out");
                }
                if (!outDir.exists()) {
                    outDir.mkdirs();
                }
                String pickedName = selectedApkName;
                String baseName = pickedName != null ? pickedName.replaceAll("(?i)\\.apk$", "") : "patched";
                baseName = baseName.replaceAll("[^a-zA-Z0-9._-]", "_");
                String stamp = new SimpleDateFormat("HHmmss", Locale.US).format(new Date());
                File outFile = new File(outDir, baseName + "-patched-v" + currentVersionName() + "-" + stamp + ".apk");

                appendConsole("[打包] 开始 Patcher.patch -> " + outFile.getAbsolutePath()
                        + "（" + payload.abiCount() + " ABI so，密钥 " + payload.keystoreFile.getName() + "）");

                Patcher.PatchResult result = Patcher.patch(
                        inFile,
                        outFile,
                        payload.dexFile,
                        payload.soFiles,
                        payload.keystoreFile,
                        (step, total, label) -> runUiSafe(() -> {
                            int pct = total > 0 ? Math.min(100, Math.max(0, (step * 100) / total)) : 0;
                            progressBar.setProgress(pct);
                            tvProgressStep.setText("[" + step + "/" + total + "] " + label + "（" + pct + "%）");
                        })
                );

                if (result != null && result.ok) {
                    lastOutputApk = result.outApk != null ? result.outApk : outFile;
                    // Ensure packageName is populated if user jumped straight to patch without inspect
                    if (lastInspect == null) {
                        try {
                            lastInspect = Patcher.inspect(inFile);
                        } catch (Throwable t) {
                            Log.w(TAG, "[patch] fallback Patcher.inspect failed: " + t.getMessage());
                            appendConsole("[打包] 补充读取包名失败：" + t.getClass().getSimpleName() + ": " + t.getMessage());
                        }
                    }

                    final File finalOut = lastOutputApk;
                    runUiSafe(() -> {
                        progressBar.setProgress(100);
                        tvProgressStep.setText("打包完成（静态自检已通过）");
                        showPatchSuccess(finalOut);
                        setStageUi(tvStageStaticBadge, tvStageStaticDesc, true, true,
                                "通过：Manifest / Dex / SO 对齐 / 签名静态自检通过");
                        appendConsole("[打包] 成功：" + finalOut.getAbsolutePath());
                    });

                    if (Thread.currentThread().isInterrupted()) {
                        return;
                    }
                    // Attempt Shizuku install + launch + function self-check (or degrade to manual install)
                    Patcher.Inspect insp = lastInspect;
                    String pkg = insp != null ? insp.packageName : null;
                    ShizukuInstaller.DeployReport deploy = ShizukuInstaller.installLaunchAndVerify(
                            pkg,
                            finalOut,
                            this::appendConsole
                    );
                    runUiSafe(() -> applyDeployReport(deploy));
                } else {
                    String code = result != null ? result.code : PatcherErrors.ERR_IO;
                    String msg = (result != null && !TextUtils.isEmpty(result.message))
                            ? result.message : ErrorBridge.safeMessage(code);
                    String adv = (result != null && !TextUtils.isEmpty(result.advice))
                            ? result.advice : ErrorBridge.safeAdvice(code);
                    final String finalCode = code;
                    final String finalMsg = msg;
                    final String finalAdv = adv;
                    runUiSafe(() -> {
                        tvProgressStep.setText("打包失败：" + finalCode);
                        showPatchFailure(finalCode, finalMsg, finalAdv);
                        setStageUi(tvStageStaticBadge, tvStageStaticDesc, true, false,
                                "未通过：" + finalMsg + "；建议：" + finalAdv);
                        appendConsole("[打包] 失败 code=" + finalCode + " msg=" + finalMsg);
                    });
                }
            } catch (UnsupportedOperationException uoe) {
                runUiSafe(() -> {
                    tvProgressStep.setText("核心流水线待实现（Stub）");
                    showPatchFailure("UNIMPLEMENTED",
                            "Patcher.patch 尚未实现：" + uoe.getMessage(),
                            "等待 patcher/core 完成实现后再重新构建运行");
                    setStageUi(tvStageStaticBadge, tvStageStaticDesc, true, false, "Patcher.patch 当前为桩实现");
                    appendConsole("[打包] Stub: " + uoe.getMessage());
                });
            } catch (Throwable t) {
                runUiSafe(() -> {
                    tvProgressStep.setText("打包过程出现异常");
                    showPatchFailure(PatcherErrors.ERR_IO,
                            t.getClass().getSimpleName() + ": " + t.getMessage(),
                            ErrorBridge.safeAdvice(PatcherErrors.ERR_IO));
                    appendConsole("[打包] 异常：" + t);
                });
            } finally {
                runUiSafe(() -> setBusy(false));
            }
        }, "打包");
        if (!submitted) {
            setBusy(false);
        }
    }

    private void runShizukuInstallAndVerify() {
        if (busy) return;
        File apkToInstall = lastOutputApk != null ? lastOutputApk : selectedApkFile;
        if (apkToInstall == null || !apkToInstall.isFile()) {
            appendConsole("[Shizuku] 没有可安装的 APK，请先打包或选择 APK");
            setStageUi(tvStageInstallBadge, tvStageInstallDesc, false, false, "请先打包生成输出 APK");
            return;
        }
        Patcher.Inspect insp = lastInspect;
        String pkg = insp != null ? insp.packageName : null;
        setBusy(true);
        boolean submitted = submitWorker(() -> {
            try {
                ShizukuInstaller.DeployReport report = ShizukuInstaller.installLaunchAndVerify(
                        pkg,
                        apkToInstall,
                        this::appendConsole
                );
                runUiSafe(() -> {
                    applyDeployReport(report);
                    refreshShizukuStatus();
                });
            } catch (Throwable t) {
                appendConsole("[Shizuku] 安装自检异常：" + t.getMessage());
            } finally {
                runUiSafe(() -> setBusy(false));
            }
        }, "Shizuku");
        if (!submitted) {
            setBusy(false);
        }
    }

    private void applyDeployReport(ShizukuInstaller.DeployReport report) {
        if (report == null) return;
        applyStageCheck(tvStageInstallBadge, tvStageInstallDesc, report.installCheck);
        applyStageCheck(tvStageLaunchBadge, tvStageLaunchDesc, report.launchCheck);
        applyStageCheck(tvStageFuncBadge, tvStageFuncDesc, report.functionCheck);
    }

    private void applyStageCheck(TextView badge, TextView desc, ShizukuInstaller.StageCheck check) {
        if (check == null) return;
        String text = check.detail;
        if (!TextUtils.isEmpty(check.advice)) {
            text = text + "\n建议：" + check.advice;
        }
        setStageUi(badge, desc, check.executed, check.passed, text);
    }

    private void setStageUi(TextView badge, TextView desc, boolean executed, boolean passed, String text) {
        if (!executed) {
            PatcherUiTheme.styleBadge(this, badge, "未执行", PatcherUiTheme.WARN, PatcherUiTheme.WARN_BG, PatcherUiTheme.WARN);
            desc.setTextColor(PatcherUiTheme.TEXT_SECONDARY);
        } else if (passed) {
            PatcherUiTheme.styleBadge(this, badge, "通过", PatcherUiTheme.SUCCESS, PatcherUiTheme.SUCCESS_BG, PatcherUiTheme.SUCCESS);
            desc.setTextColor(PatcherUiTheme.TEXT_PRIMARY);
        } else {
            PatcherUiTheme.styleBadge(this, badge, "失败", PatcherUiTheme.DANGER, PatcherUiTheme.DANGER_BG, PatcherUiTheme.DANGER);
            desc.setTextColor(0xFFFCA5A5);
        }
        desc.setText(text);
    }

    private void showPatchSuccess(File outFile) {
        boxPatchResult.setVisibility(View.VISIBLE);
        boxPatchResult.setBackground(PatcherUiTheme.roundedRect(
                this, PatcherUiTheme.SUCCESS_BG, PatcherUiTheme.SUCCESS, 1f, 8f));
        tvPatchResultTitle.setTextColor(PatcherUiTheme.SUCCESS);
        tvPatchResultTitle.setText("打包成功（" + formatSize(outFile.length()) + "）");
        tvPatchResultBody.setTextColor(PatcherUiTheme.TEXT_PRIMARY);
        tvPatchResultBody.setText("输出路径：\n" + outFile.getAbsolutePath());
    }

    private void showPatchFailure(String code, String message, String advice) {
        boxPatchResult.setVisibility(View.VISIBLE);
        boxPatchResult.setBackground(PatcherUiTheme.roundedRect(
                this, PatcherUiTheme.DANGER_BG, PatcherUiTheme.DANGER, 1f, 8f));
        tvPatchResultTitle.setTextColor(PatcherUiTheme.DANGER);
        tvPatchResultTitle.setText("打包失败 [" + (code == null ? "ERR" : code) + "]");
        tvPatchResultBody.setTextColor(0xFFFCA5A5);
        tvPatchResultBody.setText(message + "\n建议：" + advice);
    }

    private void resetInspectAndPatchViews() {
        PatcherUiTheme.styleBadge(this, tvInspectBadge, "待体检", PatcherUiTheme.TEXT_SECONDARY, PatcherUiTheme.BG_SURFACE, PatcherUiTheme.BORDER_SUBTLE);
        tvPkgVal.setText("-");
        tvAppVal.setText("-");
        tvMinSdkVal.setText("-");
        tvAbiVal.setText("-");
        boxTamperWarn.setVisibility(View.GONE);
        boxInspectError.setVisibility(View.GONE);
        progressBar.setProgress(0);
        tvProgressStep.setText("等待开始打包");
        boxPatchResult.setVisibility(View.GONE);
        resetSelfCheckStages();
    }

    private void resetSelfCheckStages() {
        PatcherUiTheme.styleBadge(this, tvStageStaticBadge, "待执行", PatcherUiTheme.TEXT_MUTED, PatcherUiTheme.BG_SURFACE, PatcherUiTheme.BORDER_SUBTLE);
        tvStageStaticDesc.setText("尚未执行");
        tvStageStaticDesc.setTextColor(PatcherUiTheme.TEXT_MUTED);

        PatcherUiTheme.styleBadge(this, tvStageInstallBadge, "待执行", PatcherUiTheme.TEXT_MUTED, PatcherUiTheme.BG_SURFACE, PatcherUiTheme.BORDER_SUBTLE);
        tvStageInstallDesc.setText("尚未执行");
        tvStageInstallDesc.setTextColor(PatcherUiTheme.TEXT_MUTED);

        PatcherUiTheme.styleBadge(this, tvStageLaunchBadge, "待执行", PatcherUiTheme.TEXT_MUTED, PatcherUiTheme.BG_SURFACE, PatcherUiTheme.BORDER_SUBTLE);
        tvStageLaunchDesc.setText("尚未执行");
        tvStageLaunchDesc.setTextColor(PatcherUiTheme.TEXT_MUTED);

        PatcherUiTheme.styleBadge(this, tvStageFuncBadge, "待执行", PatcherUiTheme.TEXT_MUTED, PatcherUiTheme.BG_SURFACE, PatcherUiTheme.BORDER_SUBTLE);
        tvStageFuncDesc.setText("尚未执行");
        tvStageFuncDesc.setTextColor(PatcherUiTheme.TEXT_MUTED);
    }

    private void loadPayloadAsync(String[] targetAbis) {
        submitWorker(() -> {
            PayloadAssets.ResolvedPayload payload = PayloadAssets.resolve(MainActivity.this, targetAbis);
            resolvedPayload = payload;
            runUiSafe(() -> applyPayloadUi(payload));
        }, "载荷");
    }

    private void applyPayloadUi(PayloadAssets.ResolvedPayload payload) {
        if (payload == null) return;
        if (payload.ready) {
            tvPayloadStatus.setTextColor(PatcherUiTheme.SUCCESS);
            tvPayloadStatus.setText(payload.statusText);
        } else {
            tvPayloadStatus.setTextColor(PatcherUiTheme.DANGER);
            tvPayloadStatus.setText(payload.statusText);
        }
    }

    private void registerShizukuListeners() {
        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
            Shizuku.addBinderDeadListener(binderDeadListener);
            Shizuku.addRequestPermissionResultListener(permissionResultListener);
        } catch (Throwable ignored) {
        }
    }

    private void unregisterShizukuListeners() {
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener);
            Shizuku.removeBinderDeadListener(binderDeadListener);
            Shizuku.removeRequestPermissionResultListener(permissionResultListener);
        } catch (Throwable ignored) {
        }
    }

    private void refreshShizukuStatus() {
        ShizukuInstaller.Status st = ShizukuInstaller.getStatus();
        switch (st.state) {
            case READY:
                PatcherUiTheme.styleBadge(this, tvShizukuBadge, "Shizuku 已连接",
                        PatcherUiTheme.SUCCESS, PatcherUiTheme.SUCCESS_BG, PatcherUiTheme.SUCCESS);
                tvShizukuDetail.setTextColor(PatcherUiTheme.SUCCESS);
                tvShizukuDetail.setText("Shizuku 已连接并授权：支持自动 pm uninstall → pm install → monkey → logcat 四级自检");
                break;
            case PERMISSION_REQUIRED:
                PatcherUiTheme.styleBadge(this, tvShizukuBadge, "Shizuku 未授权",
                        PatcherUiTheme.WARN, PatcherUiTheme.WARN_BG, PatcherUiTheme.WARN);
                tvShizukuDetail.setTextColor(PatcherUiTheme.WARN);
                tvShizukuDetail.setText("已检测到 Shizuku 服务，请点击“刷新 / 授权”申请权限");
                break;
            default:
                PatcherUiTheme.styleBadge(this, tvShizukuBadge, "未连接 Shizuku",
                        PatcherUiTheme.DANGER, PatcherUiTheme.DANGER_BG, PatcherUiTheme.DANGER);
                tvShizukuDetail.setTextColor(PatcherUiTheme.TEXT_SECONDARY);
                tvShizukuDetail.setText("未连接 Shizuku（降级模式：打包完成后请手动安装输出路径中的 APK）");
                break;
        }
    }

    private void onShizukuRefreshOrRequest() {
        ShizukuInstaller.Status st = ShizukuInstaller.getStatus();
        if (st.state == ShizukuInstaller.ConnectionState.PERMISSION_REQUIRED) {
            appendConsole("[Shizuku] 正在请求 Shizuku 权限…");
            ShizukuInstaller.requestPermissionIfNeeded();
        } else {
            refreshShizukuStatus();
            appendConsole("[Shizuku] 状态：" + st.summary);
        }
    }

    private void setBusy(boolean isBusy) {
        this.busy = isBusy;
        btnPickApk.setEnabled(!isBusy);
        btnInspect.setEnabled(!isBusy);
        btnPatch.setEnabled(!isBusy);
        btnShizukuInstall.setEnabled(!isBusy);
    }

    private void appendConsole(String line) {
        if (line == null) return;
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runUiSafe(() -> appendConsole(line));
            return;
        }
        if (isFinishing() || isDestroyed() || tvConsoleLog == null) {
            return;
        }
        CharSequence existing = tvConsoleLog.getText();
        String combined = (existing == null || existing.length() == 0) ? line : existing + "\n" + line;
        // Keep last ~24 lines so UI stays snappy
        String[] lines = combined.split("\\r?\\n");
        if (lines.length > 24) {
            StringBuilder trimmed = new StringBuilder();
            for (int i = lines.length - 24; i < lines.length; i++) {
                if (trimmed.length() > 0) trimmed.append('\n');
                trimmed.append(lines[i]);
            }
            tvConsoleLog.setText(trimmed.toString());
        } else {
            tvConsoleLog.setText(combined);
        }
    }

    private String queryDisplayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) {
                    return c.getString(idx);
                }
            }
        } catch (Throwable ignored) {
        }
        return uri.getLastPathSegment();
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
